package io.github.reverserid.ami.module.engine

import android.content.Context
import dalvik.system.InMemoryDexClassLoader
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer

/**
 * Dex eval payloads (PROTOCOL.md §4): the app writes `payload_<n>.dex` via the service
 * (read-write app-side), the engine reads it via `openRemoteFile` (read-only hooked-side,
 * §2.7), loads it with [InMemoryDexClassLoader] and invokes the static entry point with the
 * target app `Context` and the args JSON string.
 */
object DexEvaluator {

    private const val DEFAULT_CLASS_NAME = "DxPayload"
    private const val DEFAULT_METHOD_NAME = "run"
    private const val DEFAULT_ARGS_JSON = "[]"
    private const val MAX_ERROR_FRAMES = 5

    fun eval(engine: HookEngine, cmd: JSONObject): JSONObject {
        val dexFile = cmd.optString("dexFile")
        if (dexFile.isEmpty()) throw CommandException("eval: missing dexFile")
        val className = cmd.optString("className").ifEmpty { DEFAULT_CLASS_NAME }
        val methodName = cmd.optString("method").ifEmpty { DEFAULT_METHOD_NAME }
        val argsJson = cmd.optString("argsJson").ifEmpty { DEFAULT_ARGS_JSON }

        val appClassLoader = engine.requireAppClassLoader()
        val bytes = engine.readRemoteFile(dexFile)

        val loader = try {
            InMemoryDexClassLoader(ByteBuffer.wrap(bytes), EvalParentClassLoader(appClassLoader))
        } catch (t: Throwable) {
            throw CommandException("eval: cannot load dex: ${t.javaClass.simpleName}: ${t.message}")
        }
        val payloadClass = try {
            Class.forName(className, true, loader)
        } catch (t: Throwable) {
            throw CommandException("eval: cannot load payload class $className: ${t.javaClass.simpleName}: ${t.message}")
        }
        val entryPoint = findEntryPoint(payloadClass, methodName)
            ?: throw CommandException(
                "eval: no static method '$methodName' with signature (Context,String), (Object,String), (String) or () in $className"
            )
        entryPoint.isAccessible = true

        EvalLog.clear()
        val appContext = engine.currentApplicationContext()
        val result: Any? = try {
            when {
                acceptsContextAndString(entryPoint) -> entryPoint.invoke(null, appContext, argsJson)
                acceptsObjectAndString(entryPoint) -> entryPoint.invoke(null, appContext, argsJson)
                acceptsString(entryPoint) -> entryPoint.invoke(null, argsJson)
                acceptsNothing(entryPoint) -> entryPoint.invoke(null)
                else -> throw CommandException("eval: unsupported signature of $className.$methodName")
            }
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            throw CommandException("eval: payload threw ${describeThrowable(cause)}")
        } catch (t: Throwable) {
            throw CommandException("eval: invocation failed: ${describeThrowable(t)}")
        }

        val resultStr = when (result) {
            null -> ""
            is String -> result
            else -> result.toString()
        }
        return JSONObject()
            .put("result", resultStr)
            .put("logs", JSONArray(EvalLog.snapshot()))
    }

    /**
     * Preferred order per §4: (Context,String), then (Object,String), (String), ().
     * All candidates must be static and named `methodName`.
     */
    private fun findEntryPoint(cls: Class<*>, methodName: String): Method? {
        val named = cls.declaredMethods.filter { it.name == methodName && Modifier.isStatic(it.modifiers) }
        if (named.isEmpty()) return null
        return named.firstOrNull { acceptsContextAndString(it) }
            ?: named.firstOrNull { acceptsObjectAndString(it) }
            ?: named.firstOrNull { acceptsString(it) }
            ?: named.firstOrNull { acceptsNothing(it) }
    }

    private fun acceptsContextAndString(m: Method): Boolean =
        m.parameterTypes.size == 2 &&
            m.parameterTypes[0] == Context::class.java &&
            m.parameterTypes[1] == String::class.java

    private fun acceptsObjectAndString(m: Method): Boolean =
        m.parameterTypes.size == 2 &&
            m.parameterTypes[0] == Any::class.java &&
            m.parameterTypes[1] == String::class.java

    private fun acceptsString(m: Method): Boolean =
        m.parameterTypes.size == 1 && m.parameterTypes[0] == String::class.java

    private fun acceptsNothing(m: Method): Boolean = m.parameterTypes.isEmpty()

    /** Exception summary with the first [MAX_ERROR_FRAMES] stack frames (§4). */
    fun describeThrowable(t: Throwable): String {
        val sb = StringBuilder()
        sb.append(t.javaClass.name).append(": ").append(t.message ?: "")
        val frames = t.stackTrace
        for (i in 0 until minOf(MAX_ERROR_FRAMES, frames.size)) {
            sb.append(" at ").append(frames[i].toString())
        }
        return sb.toString()
    }

    /**
     * Parent classloader for eval payloads: delegates to the app classloader (so payload code
     * can use app/framework classes) but resolves [EvalLog] into the current module generation,
     * which the app classloader cannot see in LSPosed's classloader topology.
     */
    private class EvalParentClassLoader(appClassLoader: ClassLoader) : ClassLoader(appClassLoader) {
        override fun loadClass(name: String?): Class<*> {
            if (name == EvalLog::class.java.name) return EvalLog::class.java
            return super.loadClass(name)
        }
    }
}
