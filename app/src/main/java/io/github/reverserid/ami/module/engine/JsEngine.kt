package io.github.reverserid.ami.module.engine

import android.os.Process
import io.github.reverserid.ami.proto.DxProto
import io.github.libxposed.api.XposedInterface
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper
import java.util.concurrent.ConcurrentHashMap

/**
 * Embedded JavaScript runtime (Mozilla Rhino) that loads Ami `.js` recipes
 * into the hooked process. Each loaded script evaluates once against a shared global
 * scope and registers hooks through the `hook(...)` DSL. Before/after callbacks are
 * invoked on the hook thread, so they must stay short and non-blocking.
 *
 * Rhino runs in interpreted mode (optimization level -1) to avoid bytecode generation
 * that Android's class loader rejects.
 */
class JsEngine(private val engine: HookEngine) : HookEngine.CallbackHandler {

    /** Callbacks for a single hook id: stored as Rhino Function references. */
    private class Callbacks(val before: Function?, val after: Function?)

    private val callbacks = ConcurrentHashMap<String, Callbacks>()
    @Volatile private var globalScope: ScriptableObject? = null

    /**
     * Evaluates one script source. First call lazily builds the shared global scope and
     * installs the DSL bindings. Returns a result JSON with `hooks`, `logs`, `script`, etc.
     */
    fun loadScript(source: String, idPrefix: String): JSONObject {
        val cx = Context.enter()
        try {
            cx.languageVersion = Context.VERSION_ES6
            cx.optimizationLevel = -1
            val scope = ensureGlobalScope(cx)
            val scriptScope = cx.newObject(scope) as ScriptableObject
            scriptScope.parentScope = scope
            scriptScope.prototype = scope
            ScriptableObject.putProperty(scriptScope, "__dx_prefix__", idPrefix)
            val loadedHooks = JSONArray()
            ScriptableObject.putProperty(scriptScope, "__dx_installed__", cx.newArray(scriptScope, 0))
            val name = if (idPrefix.isBlank()) "dx.js" else "$idPrefix.js"
            cx.evaluateString(scriptScope, source, name, 1, null)
            val installed = ScriptableObject.getProperty(scriptScope, "__dx_installed__")
            if (installed is NativeArray) {
                for (i in 0 until installed.length) {
                    val v = installed[i.toInt()]
                    if (v is String) loadedHooks.put(v)
                }
            }
            return JSONObject()
                .put("ok", true)
                .put("hooks", loadedHooks)
                .put("prefix", idPrefix)
        } finally {
            Context.exit()
        }
    }

    private fun ensureGlobalScope(cx: Context): ScriptableObject {
        var scope = globalScope
        if (scope != null) return scope
        synchronized(this) {
            scope = globalScope
            if (scope != null) return scope!!
            val newScope = cx.initStandardObjects()
            defineFunctions(newScope)
            definePrimitives(newScope)
            globalScope = newScope
            return newScope
        }
    }

    private fun defineFunctions(scope: ScriptableObject) {
        ScriptableObject.defineProperty(
            scope, "log",
            object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, s: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val msg = args.joinToString(" ") { stringify(it) }
                    engine.emitJsLog(msg)
                    return Undefined.instance
                }
            },
            ScriptableObject.DONTENUM,
        )
        ScriptableObject.defineProperty(
            scope, "hook",
            object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, s: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val arg = args.getOrNull(0)
                        ?: throw ScriptRuntime.typeError("hook() requires a spec object")
                    if (arg !is Scriptable) throw ScriptRuntime.typeError("hook() spec must be an object")
                    val prefix = currentPrefix(thisObj)
                    val (spec, beforeFn, afterFn) = buildSpec(arg, prefix)
                    val resp = try {
                        engine.installHook(spec)
                    } catch (e: org.mozilla.javascript.RhinoException) {
                        throw e
                    } catch (e: Throwable) {
                        throw ScriptRuntime.typeError("hook() failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                    val id = resp.optJSONArray("installed")?.optString(0)?.takeIf { it.isNotEmpty() }
                        ?: resp.optJSONArray("replaced")?.optString(0)?.takeIf { it.isNotEmpty() }
                    if (id != null) {
                        if (beforeFn != null || afterFn != null) {
                            callbacks[id] = Callbacks(beforeFn, afterFn)
                        }
                        recordInstalled(thisObj, id)
                    }
                    return id ?: Undefined.instance
                }
            },
            ScriptableObject.DONTENUM,
        )
        ScriptableObject.defineProperty(
            scope, "unhook",
            object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, s: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val id = args.getOrNull(0) as? String
                        ?: throw ScriptRuntime.typeError("unhook(id): id must be a string")
                    callbacks.remove(id)
                    val removed = try {
                        engine.unhook(id)
                    } catch (e: org.mozilla.javascript.RhinoException) {
                        throw e
                    } catch (e: Throwable) {
                        throw ScriptRuntime.typeError("unhook('$id') failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                    return removed.isNotEmpty()
                }
            },
            ScriptableObject.DONTENUM,
        )
        ScriptableObject.defineProperty(
            scope, "loadClass",
            object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, s: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val name = args.getOrNull(0) as? String
                        ?: throw ScriptRuntime.typeError("loadClass(name): name must be a string")
                    val cls = try {
                        ClassResolver.resolveClass(name, engine.appClassLoaderRef())
                    } catch (e: org.mozilla.javascript.RhinoException) {
                        throw e
                    } catch (e: Throwable) {
                        throw ScriptRuntime.typeError("loadClass('$name') failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                    return Context.javaToJS(cls, s)
                }
            },
            ScriptableObject.DONTENUM,
        )
    }

    private fun definePrimitives(scope: ScriptableObject) {
        ScriptableObject.putProperty(scope, "\$pid", Process.myPid())
        ScriptableObject.putProperty(scope, "\$pkg", engine.packageNamePub() ?: "")
        ScriptableObject.putProperty(scope, "\$proc", engine.processNamePub())
    }

    private fun currentPrefix(scope: Scriptable): String {
        val v = ScriptableObject.getProperty(scope, "__dx_prefix__")
        return (v as? String) ?: ""
    }

    private fun recordInstalled(scope: Scriptable, id: String) {
        val arr = ScriptableObject.getProperty(scope, "__dx_installed__")
        if (arr is NativeArray) {
            arr.put(arr.length.toInt(), arr, id)
        }
    }

    /** Builds a HookSpec JSON from a JS object. */
    private fun buildSpec(
        o: Scriptable,
        prefix: String,
    ): Triple<JSONObject, Function?, Function?> {
        val spec = JSONObject()
        val cls = requireString(o, "class", "hook.class")
        spec.put("class", cls)
        val method = optString(o, "method")
        val kind = optString(o, "kind") ?: DxProto.KIND_METHOD
        if (kind == DxProto.KIND_METHOD && method.isNullOrEmpty()) {
            throw ScriptRuntime.typeError("hook.method is required for kind=method")
        }
        if (method != null) spec.put("method", method)
        spec.put("kind", kind)

        val params = optArray(o, "params")
        if (params != null) {
            val arr = JSONArray()
            for (i in 0 until params.length) arr.put(params[i.toInt()]?.toString() ?: "")
            spec.put("params", arr)
        }

        val before = optFunction(o, "before")
        val after = optFunction(o, "after")

        val explicitAction = optString(o, "action")
        val action = when {
            explicitAction != null -> explicitAction
            before != null || after != null -> DxProto.ACTION_CALLBACK
            else -> DxProto.ACTION_LOG
        }
        spec.put("action", action)

        val id = optString(o, "id") ?: autoId(prefix, cls, method, action)
        spec.put("id", id)

        if (hasProp(o, "return")) {
            spec.put("returnJson", toJsonLiteral(ScriptableObject.getProperty(o, "return")))
        }
        if (hasProp(o, "throw")) {
            spec.put("action", DxProto.ACTION_THROW)
            spec.put("returnJson", toJsonLiteral(ScriptableObject.getProperty(o, "throw")))
        }
        val argMods = optObject(o, "argMods")
        if (argMods != null) {
            val obj = JSONObject()
            for (k in argMods.getIds()) {
                val key = k.toString()
                obj.put(key, toJsonLiteral(ScriptableObject.getProperty(argMods, key)))
            }
            spec.put("argMods", obj)
        }
        val whenThis = optArray(o, "when_this_contains") ?: optArray(o, "whenThisContains")
        if (whenThis != null) {
            val arr = JSONArray()
            for (i in 0 until whenThis.length) arr.put(whenThis[i.toInt()]?.toString() ?: "")
            spec.put("whenThisContains", arr)
        }
        val whenArg = optObject(o, "when_arg_contains") ?: optObject(o, "whenArgContains")
        if (whenArg != null) {
            val obj = JSONObject()
            for (k in whenArg.getIds()) {
                val key = k.toString()
                val list = ScriptableObject.getProperty(whenArg, key)
                val arr = JSONArray()
                if (list is NativeArray) {
                    for (i in 0 until list.length) arr.put(list[i.toInt()]?.toString() ?: "")
                }
                obj.put(key, arr)
            }
            spec.put("whenArgContains", obj)
        }

        val once = optBoolean(o, "once")
        if (once != null) spec.put("once", once)
        val logArgs = optBoolean(o, "logArgs")
        if (logArgs != null) spec.put("logArgs", logArgs)

        return Triple(spec, before, after)
    }

    private fun autoId(prefix: String, cls: String, method: String?, action: String): String {
        val base = cls.substringAfterLast('.') + if (!method.isNullOrEmpty()) "_$method" else "_init"
        val sanitized = base.replace(Regex("[^A-Za-z0-9_]"), "_")
        val actionSuffix = action.take(3)
        val core = sanitized.take(32) + "_" + actionSuffix
        return if (prefix.isBlank()) core else "${prefix}.$core"
    }

    // ------------------------------------------------------------ CallbackHandler

    override fun hasCallbacks(hookId: String): Boolean = callbacks.containsKey(hookId)

    override fun onBefore(hookId: String, args: Array<Any?>, thisObj: Any?): HookEngine.CallbackOutcome {
        val cbs = callbacks[hookId] ?: return HookEngine.CallbackOutcome.NONE
        val fn = cbs.before ?: return HookEngine.CallbackOutcome.NONE
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope = globalScope ?: return HookEngine.CallbackOutcome.NONE
            val inv = buildInvocation(cx, scope, args, thisObj, null, null)
            fn.call(cx, scope, scope, arrayOf(inv))
            // Mirror any JS-level arg mutations back into the shared array so the
            // engine can call chain.proceed(*args) with the updated values.
            val jsArgs = ScriptableObject.getProperty(inv, "args")
            if (jsArgs is NativeArray) {
                val n = jsArgs.length.toInt()
                val take = if (n < args.size) n else args.size
                for (i in 0 until take) args[i] = unwrap(jsArgs[i.toInt()])
            }
            return readOutcome(inv)
        } catch (t: Throwable) {
            emitJsError(hookId, "before", t)
            return HookEngine.CallbackOutcome.NONE
        } finally {
            Context.exit()
        }
    }

    override fun onAfter(
        hookId: String,
        args: Array<Any?>,
        thisObj: Any?,
        returnValue: Any?,
        throwable: Throwable?,
    ): HookEngine.CallbackOutcome {
        val cbs = callbacks[hookId] ?: return HookEngine.CallbackOutcome.NONE
        val fn = cbs.after ?: return HookEngine.CallbackOutcome.NONE
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope = globalScope ?: return HookEngine.CallbackOutcome.NONE
            val inv = buildInvocation(cx, scope, args, thisObj, returnValue, throwable)
            fn.call(cx, scope, scope, arrayOf(inv))
            // Mirror any JS-level arg mutations back into the shared array so the
            // engine can call chain.proceed(*args) with the updated values.
            val jsArgs = ScriptableObject.getProperty(inv, "args")
            if (jsArgs is NativeArray) {
                val n = jsArgs.length.toInt()
                val take = if (n < args.size) n else args.size
                for (i in 0 until take) args[i] = unwrap(jsArgs[i.toInt()])
            }
            return readOutcome(inv)
        } catch (t: Throwable) {
            emitJsError(hookId, "after", t)
            return HookEngine.CallbackOutcome.NONE
        } finally {
            Context.exit()
        }
    }

    private fun buildInvocation(
        cx: Context,
        scope: Scriptable,
        args: Array<Any?>,
        thisObj: Any?,
        returnValue: Any?,
        throwable: Throwable?,
    ): Scriptable {
        val inv = cx.newObject(scope) as ScriptableObject
        val jsArgs = cx.newArray(scope, args.size)
        for (i in args.indices) (jsArgs as NativeArray).put(i, jsArgs, Context.javaToJS(args[i], scope))
        ScriptableObject.putProperty(inv, "args", jsArgs)
        ScriptableObject.putProperty(inv, "self", Context.javaToJS(thisObj, scope))
        if (returnValue != null || throwable == null) {
            ScriptableObject.putProperty(inv, "result", Context.javaToJS(returnValue, scope))
        }
        if (throwable != null) {
            ScriptableObject.putProperty(inv, "error", throwable.toString())
        }
        ScriptableObject.putProperty(inv, "__dx_skip__", false)
        ScriptableObject.putProperty(inv, "__dx_replace__", Undefined.instance)
        ScriptableObject.putProperty(inv, "__dx_throw__", Undefined.instance)
        ScriptableObject.putProperty(inv, "__dx_throw_exc__", Undefined.instance)
        val skip = object : org.mozilla.javascript.BaseFunction() {
            override fun call(cx2: Context, s: Scriptable, t: Scriptable, a: Array<out Any?>): Any? {
                ScriptableObject.putProperty(inv, "__dx_skip__", true)
                if (a.isNotEmpty()) ScriptableObject.putProperty(inv, "__dx_replace__", a[0])
                return Undefined.instance
            }
        }
        val replace = object : org.mozilla.javascript.BaseFunction() {
            override fun call(cx2: Context, s: Scriptable, t: Scriptable, a: Array<out Any?>): Any? {
                ScriptableObject.putProperty(inv, "__dx_skip__", true)
                ScriptableObject.putProperty(inv, "__dx_replace__", if (a.isNotEmpty()) a[0] else Undefined.instance)
                return Undefined.instance
            }
        }
        val throwFn = object : org.mozilla.javascript.BaseFunction() {
            override fun call(cx2: Context, s: Scriptable, t: Scriptable, a: Array<out Any?>): Any? {
                val arg0 = a.getOrNull(0)
                val unwrapped = unwrap(arg0)
                if (unwrapped is Throwable) {
                    ScriptableObject.putProperty(inv, "__dx_throw_exc__", unwrapped)
                } else {
                    val msg = unwrapped?.toString() ?: "dx throw"
                    ScriptableObject.putProperty(inv, "__dx_throw__", msg)
                }
                return Undefined.instance
            }
        }
        val throwAsFn = object : org.mozilla.javascript.BaseFunction() {
            override fun call(cx2: Context, s: Scriptable, t: Scriptable, a: Array<out Any?>): Any? {
                val cn = (a.getOrNull(0) as? CharSequence)?.toString()
                    ?: throw ScriptRuntime.typeError("throwAs(className, msg): className required")
                val msg = (a.getOrNull(1))?.let { unwrap(it)?.toString() } ?: "dx throw"
                try {
                    val cls = ClassResolver.resolveClass(cn, engine.appClassLoaderRef())
                    val ctor = cls.getConstructor(String::class.java)
                    val exc = ctor.newInstance(msg) as Throwable
                    ScriptableObject.putProperty(inv, "__dx_throw_exc__", exc)
                } catch (e: Throwable) {
                    ScriptableObject.putProperty(inv, "__dx_throw__", "throwAs('$cn') failed: ${e.javaClass.simpleName}: ${e.message}")
                }
                return Undefined.instance
            }
        }
        ScriptableObject.putProperty(inv, "skip", skip)
        ScriptableObject.putProperty(inv, "replace", replace)
        ScriptableObject.putProperty(inv, "throw", throwFn)
        ScriptableObject.putProperty(inv, "throwAs", throwAsFn)
        return inv
    }

    private fun readOutcome(inv: Scriptable): HookEngine.CallbackOutcome {
        val throwExc = ScriptableObject.getProperty(inv, "__dx_throw_exc__")
        if (throwExc is Throwable) return HookEngine.CallbackOutcome.throwExc(throwExc)
        val throwMsg = ScriptableObject.getProperty(inv, "__dx_throw__") as? String
        if (throwMsg != null) return HookEngine.CallbackOutcome.throwMsg(throwMsg)
        val skip = ScriptableObject.getProperty(inv, "__dx_skip__") as? Boolean ?: false
        if (!skip) return HookEngine.CallbackOutcome.NONE
        val replace = ScriptableObject.getProperty(inv, "__dx_replace__")
        val replaceJava = if (replace is Undefined) null else unwrap(replace)
        return HookEngine.CallbackOutcome.replace(replaceJava)
    }

    private fun emitJsError(hookId: String, phase: String, t: Throwable) {
        engine.emitJsError(hookId, phase, t.javaClass.simpleName + ": " + t.message)
    }

    private fun unwrap(v: Any?): Any? = when (v) {
        is Wrapper -> v.unwrap()
        is Undefined -> null
        else -> v
    }

    // ------------------------------------------------------------ JSON literal coercion

    private fun toJsonLiteral(v: Any?): String {
        return when (val u = unwrap(v)) {
            null -> "null"
            is Boolean -> if (u) "true" else "false"
            is Number -> u.toString()
            is String -> org.json.JSONObject.quote(u)
            else -> org.json.JSONObject.quote(u.toString())
        }
    }

    // ------------------------------------------------------------ JS object accessors

    private fun hasProp(o: Scriptable, key: String): Boolean {
        val v = ScriptableObject.getProperty(o, key)
        return v != null && v !is Undefined && v !== ScriptableObject.NOT_FOUND
    }

    private fun optString(o: Scriptable, key: String): String? {
        val v = ScriptableObject.getProperty(o, key)
        return when (v) {
            is String -> v
            is CharSequence -> v.toString()
            else -> null
        }
    }

    private fun requireString(o: Scriptable, key: String, what: String): String {
        return optString(o, key) ?: throw ScriptRuntime.typeError("$what must be a string")
    }

    private fun optBoolean(o: Scriptable, key: String): Boolean? {
        val v = ScriptableObject.getProperty(o, key)
        return v as? Boolean
    }

    private fun optArray(o: Scriptable, key: String): NativeArray? {
        val v = ScriptableObject.getProperty(o, key)
        return v as? NativeArray
    }

    private fun optObject(o: Scriptable, key: String): Scriptable? {
        val v = ScriptableObject.getProperty(o, key)
        if (v !is Scriptable || v is NativeArray || v is Function) return null
        return v
    }

    private fun optFunction(o: Scriptable, key: String): Function? {
        val v = ScriptableObject.getProperty(o, key)
        return v as? Function
    }

    private fun stringify(v: Any?): String = when (val u = unwrap(v)) {
        null -> "null"
        is String -> u
        else -> u.toString()
    }
}
