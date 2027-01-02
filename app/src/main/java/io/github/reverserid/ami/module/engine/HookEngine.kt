package io.github.reverserid.ami.module.engine

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.util.Log
import io.github.reverserid.ami.module.AmiModule
import io.github.reverserid.ami.proto.DxProto
import io.github.reverserid.ami.proto.optNullableString
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The DynamicXposed hook engine, running inside a target app process (PROTOCOL.md v1.1).
 *
 * Lifecycle:
 * - [start] runs from `onModuleLoaded`: command channels come up immediately (ping/status work
 *   before any package is loaded); class hooking needs the app classloader from `onPackageReady`.
 * - Command delivery is dual-path (§2.1): `dx_cmd` remote-prefs change listener (fast path) and
 *   the `cmds` arrays returned by provider `register`/`poll` calls (fallback + bootstrap). Both
 *   funnel into one single-threaded executor with uniform seq/TTL/target rules.
 * - Engine->app flows (registration, results, events, poll) go through [ProviderClient] —
 *   remote prefs are read-only in hooked apps (§2.2).
 * - Hot reload (API 102): [prepareHotReload] stops everything and serializes hook specs;
 *   [restoreAfterHotReload] atomically replaces or removes old hook handles and restarts.
 *
 * Every public entry point is exception-safe: this code runs inside arbitrary app processes and
 * must never crash the host app.
 */
class HookEngine(
    private val module: AmiModule,
    private val loadedProcessName: String?,
) {
    private val iface: XposedInterface get() = module

    @Volatile private var packageNameRef: String? = null
    @Volatile private var appClassLoaderRef: ClassLoader? = null
    @Volatile private var cachedProcessName: String? = null
    @Volatile private var lastSeq: Long = 0L
    @Volatile private var running = false
    @Volatile private var callbackHandler: CallbackHandler? = null

    private val hooks = ConcurrentHashMap<String, HookRecord>()
    private val hookLock = Any()

    private var cmdExecutor: ExecutorService? = null
    private var scheduler: ScheduledExecutorService? = null
    private var cmdPrefs: SharedPreferences? = null

    private val events = EventRing(this)
    private val provider = ProviderClient(this)
    private val commands = CommandProcessor(this)
    private val registerRetryPending = AtomicBoolean(false)

    /** Recently processed command ids, guarding against duplicate delivery across transports. */
    private val processedIds = LinkedHashSet<String>()

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        onCmdPrefsChanged(key)
    }

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (running) return
        running = true
        cmdExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "dx-cmd").apply { isDaemon = true }
        }
        scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "dx-sched").apply { isDaemon = true }
        }
        val sched = scheduler ?: return
        try {
            sched.execute {
                initCmdPrefs()
                scanCmdPrefs()
                registerNow()
            }
            sched.scheduleWithFixedDelay(
                { pollTick() }, DxProto.CMD_POLL_MS, DxProto.CMD_POLL_MS, TimeUnit.MILLISECONDS
            )
            sched.scheduleWithFixedDelay(
                { heartbeatTick() }, DxProto.HEARTBEAT_MS, DxProto.HEARTBEAT_MS, TimeUnit.MILLISECONDS
            )
        } catch (t: Throwable) {
            rawLog(Log.ERROR, "cannot start engine loops: ${t.message}", t)
        }
        logI(
            "engine started: pid=${Process.myPid()} process=${currentProcessName()} " +
                "framework=${frameworkNameSafe()} ${frameworkVersionSafe()} api=${apiSafe()}"
        )
    }

    fun onPackageReady(packageName: String, classLoader: ClassLoader, isFirstPackage: Boolean) {
        if (!isFirstPackage) {
            rawLog(Log.INFO, "ignoring non-first package '$packageName' in ${currentProcessName()}")
            return
        }
        packageNameRef = packageName
        appClassLoaderRef = classLoader
        logI("package ready: $packageName")
        // Commands targeting this package may have been deferred before the classloader existed.
        submitPrefsScan()
        scheduleRegister()
    }

    // ------------------------------------------------------------------ command intake

    private fun initCmdPrefs() {
        try {
            val prefs = iface.getRemotePreferences(DxProto.PREFS_CMD)
            cmdPrefs = prefs
            prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        } catch (t: Throwable) {
            // Framework without remote prefs support: commands still arrive via register/poll.
            cmdPrefs = null
            rawLog(Log.ERROR, "remote prefs '${DxProto.PREFS_CMD}' unavailable: ${t.message}")
        }
    }

    private fun onCmdPrefsChanged(key: String?) {
        if (!running) return
        submitPrefsScan()
        if (key == DxProto.CMD_SECRET_KEY) scheduleRegister()
    }

    private fun submitPrefsScan() {
        if (!running) return
        val exec = cmdExecutor ?: return
        try {
            exec.execute { scanCmdPrefs() }
        } catch (t: Throwable) {
            // Executor shut down during hot reload.
        }
    }

    /** Reads every `q_*` key from dx_cmd and ingests them in seq order. Runs on cmdExecutor. */
    private fun scanCmdPrefs() {
        val prefs = cmdPrefs ?: return
        try {
            val all = prefs.all ?: return
            val cmds = ArrayList<Pair<Long, String>>()
            for ((key, value) in all) {
                if (key.startsWith(DxProto.CMD_PREFIX) && value is String) {
                    val keySeq = key.removePrefix(DxProto.CMD_PREFIX).toLongOrNull() ?: Long.MAX_VALUE
                    cmds.add(keySeq to value)
                }
            }
            cmds.sortBy { it.first }
            cmds.forEach { ingestCommandJson(it.second) }
        } catch (t: Throwable) {
            rawLog(Log.ERROR, "command prefs scan failed: ${t.message}", t)
        }
    }

    /** Entry for `cmds` arrays returned by provider register/poll (§2.2). */
    fun submitCommandJsons(jsons: List<String>) {
        if (!running || jsons.isEmpty()) return
        val exec = cmdExecutor ?: return
        try {
            exec.execute { jsons.forEach { ingestCommandJson(it) } }
        } catch (t: Throwable) {
            // Executor shut down during hot reload.
        }
    }

    /**
     * Uniform command intake (§2.1): envelope validation, TTL replay guard, target matching
     * (§2.3), seq watermark + id dedupe. Runs on cmdExecutor (single thread), so all
     * command state is serialized here. Malformed JSON is ignored, never crashes.
     */
    private fun ingestCommandJson(json: String) {
        try {
            val cmd = JSONObject(json)
            val id = cmd.optString("id")
            val name = cmd.optString("cmd")
            val seq = cmd.optLong("seq", -1L)
            if (id.isEmpty() || name.isEmpty() || seq < 0L) {
                rawLog(Log.WARN, "ignoring malformed command: ${json.take(200)}")
                return
            }
            synchronized(processedIds) {
                if (processedIds.contains(id)) return
            }
            val ts = cmd.optLong("ts", 0L)
            val now = System.currentTimeMillis()
            if (ts > 0L && now - ts > DxProto.CMD_TTL_MS) {
                // Stale everywhere: never process, but let the watermark advance past it.
                if (seq > lastSeq) lastSeq = seq
                return
            }
            if (!targetMatches(cmd.optJSONObject("target"))) {
                // Not (yet) for us: do not advance the watermark — the target may match once
                // the package classloader is ready.
                return
            }
            if (seq > lastSeq) lastSeq = seq
            rememberProcessed(id)
            processCommand(cmd)
        } catch (t: Throwable) {
            rawLog(Log.ERROR, "command ingest failed: ${t.message}", t)
        }
    }

    private fun rememberProcessed(id: String) {
        synchronized(processedIds) {
            processedIds.add(id)
            while (processedIds.size > MAX_PROCESSED_IDS) {
                val it = processedIds.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
        }
    }

    private fun targetMatches(target: JSONObject?): Boolean {
        if (target == null) return false
        if (target.has("pid") && !target.isNull("pid")) {
            return target.optInt("pid", -1) == Process.myPid()
        }
        if (target.has("process") && !target.isNull("process")) {
            val wanted = target.optString("process")
            if (wanted == "*") return true
            return wanted == currentProcessName()
        }
        if (target.has("package") && !target.isNull("package")) {
            val pkg = packageNameRef ?: return false
            return pkg == target.optString("package")
        }
        return false
    }

    // ------------------------------------------------------------------ command execution

    private fun processCommand(cmd: JSONObject) {
        val id = cmd.optString("id")
        val name = cmd.optString("cmd")
        var ok = true
        var data: JSONObject? = null
        var error: String? = null
        try {
            data = commands.execute(cmd)
        } catch (ce: CommandException) {
            ok = false
            error = ce.message ?: "command failed"
        } catch (t: Throwable) {
            ok = false
            error = "internal error: ${t.javaClass.simpleName}: ${t.message}"
            logE("command '$name' ($id) crashed", t)
        }
        val suffix = if (error != null) " error=$error" else ""
        logI("cmd '$name' ($id) ok=$ok$suffix")

        val result = JSONObject()
            .put("id", id)
            .put("ts", System.currentTimeMillis())
            .put("pid", Process.myPid())
            .put("ok", ok)
            .put("data", data ?: JSONObject.NULL)
            .put("error", error ?: JSONObject.NULL)
        sendResult(result)
        // §2.5: re-register after every processed command.
        scheduleRegister()
    }

    private fun sendResult(result: JSONObject) {
        val json = result.toString()
        var response = provider.result(json)
        if (!ProviderClient.ok(response)) {
            rawLog(Log.WARN, "result delivery failed (${ProviderClient.errorOf(response) ?: "app unreachable"}), retrying once")
            response = provider.result(json)
            if (!ProviderClient.ok(response)) {
                rawLog(Log.ERROR, "result delivery failed: ${ProviderClient.errorOf(response) ?: "app unreachable"}")
            }
        }
    }

    // ------------------------------------------------------------------ registration / loops

    private fun registrationJson(): String = JSONObject()
        .put("pid", Process.myPid())
        .put("process", currentProcessName())
        .put("package", packageNameRef ?: "")
        .put("ts", System.currentTimeMillis())
        .put("api", apiSafe())
        .put("framework", frameworkNameSafe())
        .put("frameworkVersion", frameworkVersionSafe())
        .put("moduleVersion", DxProto.VERSION)
        .toString()

    /** Sends the registration (§2.5) and ingests any pending commands returned with it. */
    private fun registerNow() {
        if (!running) return
        val response = provider.register(registrationJson(), cmdSecret())
        if (ProviderClient.ok(response)) {
            registerRetryPending.set(false)
            submitCommandJsons(ProviderClient.cmdsOf(response))
        } else {
            rawLog(Log.WARN, "register failed: ${ProviderClient.errorOf(response) ?: "app unreachable"}")
            scheduleRegisterRetry()
        }
    }

    /** Register every 2 s after a failure (secret not mirrored yet / app cold start, §2.2). */
    private fun scheduleRegisterRetry() {
        if (!running) return
        if (!registerRetryPending.compareAndSet(false, true)) return
        try {
            scheduler?.schedule({
                registerRetryPending.set(false)
                registerNow()
            }, REGISTER_RETRY_MS, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            registerRetryPending.set(false)
        }
    }

    private fun scheduleRegister() {
        if (!running) return
        try {
            scheduler?.execute { registerNow() }
        } catch (t: Throwable) {
            // Scheduler shut down during hot reload.
        }
    }

    private fun heartbeatTick() {
        registerNow()
    }

    private fun pollTick() {
        if (!running) return
        // Without the auth secret only register is accepted (§2.2); the register retry loop
        // covers that bootstrap case, so stay quiet here.
        if (cmdSecret() == null) return
        val response = provider.poll()
        if (ProviderClient.ok(response)) {
            submitCommandJsons(ProviderClient.cmdsOf(response))
        }
        // Poll failures are covered by the register heartbeat/retry loop; stay quiet.
    }

    fun sendEvents(eventsJson: String): Boolean {
        val response = provider.events(eventsJson)
        if (!ProviderClient.ok(response)) {
            rawLog(Log.WARN, "event delivery failed: ${ProviderClient.errorOf(response) ?: "app unreachable"}")
            return false
        }
        return true
    }

    // ------------------------------------------------------------------ hook install / unhook

    /**
     * Installs (or atomically replaces, API 102) a hook spec (§3). Returns the §2.4 `hook`
     * result data: installed/replaced ids plus the resolved class and executable count.
     */
    fun installHook(specJson: JSONObject): JSONObject {
        val spec = try {
            HookSpec.parse(specJson)
        } catch (e: HookSpecException) {
            throw CommandException(e.message ?: "invalid hook spec")
        }
        val appClassLoader = requireAppClassLoader()
        val cls = ClassResolver.resolveClass(spec.className, appClassLoader)
        val executables = ClassResolver.findExecutables(cls, spec)
        if (executables.isEmpty()) {
            val target = if (spec.kind == DxProto.KIND_CTOR) "constructors" else "methods"
            val suffix = if (spec.kind == DxProto.KIND_METHOD) ".${spec.methodName}" else ""
            val sameName = if (spec.kind == DxProto.KIND_METHOD) cls.declaredMethods.filter { it.name == spec.methodName } else cls.declaredConstructors.toList()
            val desc = sameName.joinToString("; ") { exe -> exe.parameterTypes.joinToString(",") { it.name } }
            throw CommandException("no matching $target in ${spec.className}$suffix (wanted params=${spec.params}; found overloads=[${desc.ifEmpty { "none" }}]; classloader=${cls.classLoader})")
        }

        var replaced = false
        synchronized(hookLock) {
            if (!running) throw CommandException("engine is shutting down")
            val record = HookRecord(spec, specJson.toString())
            val old = hooks.remove(spec.id)
            try {
                if (old != null) {
                    replaced = true
                    if (!replaceHookInPlace(old, record, executables)) {
                        unhookHandles(old)
                        installFresh(record, executables)
                    }
                } else {
                    installFresh(record, executables)
                }
                hooks[spec.id] = record
            } catch (t: Throwable) {
                // Never leak half-installed hooks: tear down whatever this call created.
                unhookHandles(record)
                throw CommandException("hook install failed for '${spec.id}': ${t.message}")
            }
        }
        val methodLabel = if (spec.kind == DxProto.KIND_CTOR) "<init>" else spec.methodName
        logI("hook '${spec.id}' ${if (replaced) "replaced" else "installed"}: " +
            "${spec.className}.$methodLabel x${executables.size} action=${spec.action}")
        return JSONObject()
            .put("installed", JSONArray(if (replaced) emptyList<String>() else listOf(spec.id)))
            .put("replaced", JSONArray(if (replaced) listOf(spec.id) else emptyList<String>()))
            .put("resolved", JSONObject().put("class", cls.name).put("executables", executables.size))
    }

    /**
     * Atomic replacement via `HookHandle.replaceHook` (API 102) when the new spec targets the
     * same executables with the same priority and exception mode. Returns false when the
     * caller must unhook + rehook instead.
     */
    private fun replaceHookInPlace(
        old: HookRecord,
        newRecord: HookRecord,
        executables: List<Executable>,
    ): Boolean {
        val sameTargets = old.handles.size == executables.size &&
            old.handles.map { it.executable }.toSet() == executables.toSet()
        val sameConfig = old.spec.priority == newRecord.spec.priority &&
            exceptionModeFor(old.spec) == exceptionModeFor(newRecord.spec)
        if (!sameTargets || !sameConfig) return false
        return try {
            val byExecutable = old.handles.associateBy { it.executable }
            for (executable in executables) {
                val oldHandle = byExecutable[executable] ?: return false
                val newHandle = oldHandle.replaceHook(buildHooker(newRecord))
                newRecord.handles.add(newHandle)
            }
            true
        } catch (t: Throwable) {
            rawLog(Log.WARN, "replaceHook failed for '${newRecord.spec.id}', falling back to rehook: ${t.message}")
            newRecord.handles.clear()
            false
        }
    }

    private fun installFresh(record: HookRecord, executables: List<Executable>) {
        val mode = exceptionModeFor(record.spec)
        for (executable in executables) {
            val handle = iface.hook(executable)
                .setPriority(record.spec.priority)
                .setExceptionMode(mode)
                .setId(record.spec.id)
                .intercept(buildHooker(record))
            record.handles.add(handle)
        }
    }

    fun unhook(id: String): List<String> {
        val record = synchronized(hookLock) { hooks.remove(id) } ?: return emptyList()
        unhookHandles(record)
        logI("hook '$id' removed")
        return listOf(id)
    }

    fun unhookAll(): List<String> {
        val ids = ArrayList<String>()
        synchronized(hookLock) {
            for (id in hooks.keys.toList()) {
                hooks.remove(id)?.let {
                    unhookHandles(it)
                    ids.add(id)
                }
            }
        }
        if (ids.isNotEmpty()) logI("removed ${ids.size} hooks")
        return ids
    }

    private fun unhookHandles(record: HookRecord) {
        for (handle in record.handles) {
            try {
                handle.unhook()
            } catch (t: Throwable) {
                rawLog(Log.WARN, "unhook failed for '${record.spec.id}': ${t.message}")
            }
        }
        record.handles.clear()
    }

    private fun exceptionModeFor(spec: HookSpec): XposedInterface.ExceptionMode =
        // Deliberate throws (throw action, callback inv.throw) must propagate to the caller.
        // PROTECTIVE would swallow them; only read-only actions stay protective.
        if (spec.action == DxProto.ACTION_THROW || spec.action == DxProto.ACTION_CALLBACK) {
            XposedInterface.ExceptionMode.PASSTHROUGH
        } else {
            XposedInterface.ExceptionMode.PROTECTIVE
        }

    // ------------------------------------------------------------------ interceptors

    private fun buildHooker(record: HookRecord): XposedInterface.Hooker =
        XposedInterface.Hooker { chain -> intercept(record, chain) }

    /**
     * Hook-thread entry point. Must stay light: no I/O, no blocking — hit bookkeeping, event
     * enqueue and (for `once`) a posted unhook only. With ExceptionMode.PROTECTIVE the
     * framework additionally shields the host app from any residual exception here; the
     * `throw` action is the single deliberate exception.
     */
    private fun intercept(record: HookRecord, chain: XposedInterface.Chain): Any? {
        val spec = record.spec
        record.hits.incrementAndGet()
        record.lastHitTs = System.currentTimeMillis()
        if (spec.once) {
            val exec = cmdExecutor
            if (running && exec != null) {
                try {
                    exec.execute { unhook(spec.id) }
                } catch (t: Throwable) {
                    // Executor shut down during hot reload.
                }
            }
        }
        if (spec.action != DxProto.ACTION_LOG && spec.action != DxProto.ACTION_COUNT) {
            if (!gateMatches(spec, chain)) {
                return chain.proceed()
            }
        }
        return when (spec.action) {
            DxProto.ACTION_COUNT -> {
                if (spec.logArgs) emitHookHit(record, chain, null, null, force = false)
                chain.proceed()
            }
            DxProto.ACTION_SPOOF -> interceptSpoof(record, chain)
            DxProto.ACTION_MODIFY_ARGS -> interceptModifyArgs(record, chain)
            DxProto.ACTION_THROW -> interceptThrow(record, chain)
            DxProto.ACTION_CALLBACK -> interceptCallback(record, chain)
            else -> interceptLog(record, chain)
        }
    }

    private fun gateMatches(spec: HookSpec, chain: XposedInterface.Chain): Boolean {
        if (spec.whenThisContains.isEmpty() && spec.whenArgContains.isEmpty()) return true
        if (spec.whenThisContains.isNotEmpty()) {
            val thisStr = try { chain.thisObject?.toString() ?: "" } catch (_: Throwable) { "" }
            if (spec.whenThisContains.none { thisStr.contains(it) }) return false
        }
        for ((idx, needles) in spec.whenArgContains) {
            if (idx < 0 || idx >= chain.args.size) return false
            val arg = chain.args[idx]
            val s = try { arg?.toString() ?: "" } catch (_: Throwable) { "" }
            if (needles.none { s.contains(it) }) return false
        }
        return true
    }

    private fun interceptLog(record: HookRecord, chain: XposedInterface.Chain): Any? {
        var result: Any? = null
        var thrown: Throwable? = null
        try {
            result = chain.proceed()
        } catch (t: Throwable) {
            thrown = t
        }
        emitHookHit(record, chain, result, thrown?.toString(), force = true)
        if (thrown != null) throw thrown
        return result
    }

    /** Returns the coerced spoofed value WITHOUT proceeding (§3). void -> warn + proceed. */
    private fun interceptSpoof(record: HookRecord, chain: XposedInterface.Chain): Any? {
        val spec = record.spec
        val executable = chain.executable
        if (executable !is Method) {
            emitHookHit(record, chain, null, "spoof on constructor ignored", force = true)
            return chain.proceed()
        }
        if (executable.returnType == Void.TYPE) {
            emitHookHit(record, chain, null, "spoof on void method ignored", force = true)
            return chain.proceed()
        }
        val value = try {
            ClassResolver.coerceLiteral(spec.returnJson ?: "null", executable.returnType)
        } catch (t: Throwable) {
            emitErrorEvent("hook ${spec.id}: cannot coerce '${spec.returnJson}' to ${executable.returnType.name}: ${t.message}", false)
            return chain.proceed()
        }
        emitHookHit(record, chain, value, null, force = spec.logArgs)
        return value
    }

    private fun interceptModifyArgs(record: HookRecord, chain: XposedInterface.Chain): Any? {
        val spec = record.spec
        val params = chain.executable.parameterTypes
        val argCount = chain.args.size
        val newArgs = Array<Any?>(argCount) { i -> chain.args[i] }
        for ((index, literal) in spec.argMods) {
            if (index < 0 || index >= argCount) {
                emitErrorEvent("hook ${spec.id}: argMods index $index out of bounds ($argCount args)", false)
                continue
            }
            try {
                newArgs[index] = ClassResolver.coerceLiteral(literal, params[index])
            } catch (t: Throwable) {
                emitErrorEvent("hook ${spec.id}: cannot coerce argMods[$index]='$literal' to ${params[index].name}: ${t.message}", false)
            }
        }
        val result = chain.proceed(newArgs)
        emitHookHit(record, chain, result, null, force = spec.logArgs)
        return result
    }

    private fun interceptThrow(record: HookRecord, chain: XposedInterface.Chain): Any? {
        val message = record.spec.throwMessage()
        emitHookHit(record, chain, null, "throwing: $message", force = record.spec.logArgs)
        throw RuntimeException(message)
    }

    // ------------------------------------------------------------------ events (§2.6)

    /** Base event with every schema field present (nulls for absent ones). */
    fun baseEvent(type: String): JSONObject = JSONObject()
        .put("ts", System.currentTimeMillis())
        .put("pid", Process.myPid())
        .put("process", currentProcessName())
        .put("type", type)
        .put("hookId", JSONObject.NULL)
        .put("class", JSONObject.NULL)
        .put("method", JSONObject.NULL)
        .put("this", JSONObject.NULL)
        .put("args", JSONObject.NULL)
        .put("result", JSONObject.NULL)
        .put("stack", JSONObject.NULL)
        .put("msg", JSONObject.NULL)

    /**
     * Enqueues a hook_hit event. The `log` action always emits (honoring logArgs/logResult/
     * logStack for the fields); other actions emit only when logArgs is true (§3).
     */
    private fun emitHookHit(
        record: HookRecord,
        chain: XposedInterface.Chain,
        result: Any?,
        msg: String?,
        force: Boolean,
    ) {
        val spec = record.spec
        if (!force && !spec.logArgs) return
        if (!events.tryAcquirePermit()) return
        try {
            val event = baseEvent(DxProto.EVT_HOOK_HIT)
            event.put("hookId", spec.id)
            event.put("class", spec.className)
            event.put("method", if (spec.kind == DxProto.KIND_CTOR) "<init>" else spec.methodName)
            event.put("this", thisString(chain.thisObject))
            event.put("args", if (spec.logArgs) argsToJson(chain.args) else JSONObject.NULL)
            event.put("result", if (spec.logResult) valueToString(result) else JSONObject.NULL)
            event.put("stack", if (spec.logStack) currentStackString() else JSONObject.NULL)
            event.put("msg", msg ?: JSONObject.NULL)
            events.offer(event)
        } catch (t: Throwable) {
            rawLog(Log.ERROR, "hook_hit event failed: ${t.message}")
        }
    }

    fun emitErrorEvent(msg: String, includeStack: Boolean) {
        if (!events.tryAcquirePermit()) return
        try {
            val event = baseEvent(DxProto.EVT_ERROR)
            event.put("msg", msg)
            event.put("stack", if (includeStack) currentStackString() else JSONObject.NULL)
            events.offer(event)
        } catch (t: Throwable) {
            rawLog(Log.ERROR, "error event failed: ${t.message}")
        }
    }

    private fun thisString(thisObject: Any?): Any {
        if (thisObject == null) return JSONObject.NULL
        return try {
            "${thisObject.javaClass.name}@${Integer.toHexString(System.identityHashCode(thisObject))}"
        } catch (t: Throwable) {
            JSONObject.NULL
        }
    }

    private fun argsToJson(args: List<Any?>): Any {
        return try {
            val arr = JSONArray()
            for (arg in args) arr.put(valueToString(arg))
            arr
        } catch (t: Throwable) {
            JSONObject.NULL
        }
    }

    private fun valueToString(value: Any?): Any {
        if (value == null) return JSONObject.NULL
        return try {
            truncate(value.toString(), MAX_RESULT_CHARS)
        } catch (t: Throwable) {
            "<toString failed: ${t.javaClass.simpleName}>"
        }
    }

    private fun currentStackString(): String {
        val sb = StringBuilder()
        try {
            val frames = Thread.currentThread().stackTrace
            var added = 0
            for (frame in frames) {
                if (frame.className.startsWith("io.github.reverserid.ami.")) continue
                sb.append(frame.toString()).append('\n')
                if (++added >= MAX_STACK_FRAMES) break
            }
        } catch (t: Throwable) {
            // Leave whatever was collected.
        }
        return truncate(sb.toString(), MAX_STACK_CHARS)
    }

    private fun truncate(s: String, max: Int): String =
        if (s.length <= max) s else s.substring(0, max) + "...(truncated)"

    // ------------------------------------------------------------------ status data (§2.4)

    fun statusData(): JSONObject = JSONObject()
        .put("pid", Process.myPid())
        .put("process", currentProcessName())
        .put("package", packageNameRef ?: "")
        .put("api", apiSafe())
        .put("framework", frameworkNameSafe())
        .put("frameworkVersion", frameworkVersionSafe())
        .put("hooks", JSONArray(hookSummaries()))
        .put("eventCount", events.emittedCount())

    fun hookSummaries(): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        for (record in hooks.values) {
            try {
                list.add(hookSummary(record))
            } catch (t: Throwable) {
                rawLog(Log.WARN, "hook summary failed: ${t.message}")
            }
        }
        return list
    }

    private fun hookSummary(record: HookRecord): JSONObject {
        val spec = record.spec
        val params: Any = when {
            spec.params != null -> JSONArray(spec.params)
            record.handles.size == 1 ->
                JSONArray(record.handles[0].executable.parameterTypes.map { it.name })
            else -> JSONArray()
        }
        return JSONObject()
            .put("id", spec.id)
            .put("class", spec.className)
            .put("method", if (spec.kind == DxProto.KIND_CTOR) "<init>" else spec.methodName)
            .put("params", params)
            .put("kind", spec.kind)
            .put("action", spec.action)
            .put("hits", record.hits.get())
            .put("lastHitTs", record.lastHitTs)
            .put("once", spec.once)
    }

    // ------------------------------------------------------------------ eval support (§4)

    fun requireAppClassLoader(): ClassLoader =
        appClassLoaderRef ?: throw CommandException("no package loaded yet")

    fun readRemoteFile(name: String): ByteArray {
        try {
            iface.openRemoteFile(name).use { pfd ->
                return java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
            }
        } catch (t: Throwable) {
            throw CommandException("cannot read remote file '$name': ${t.message}")
        }
    }

    fun currentApplicationContext(): Context? = try {
        val activityThread = Class.forName("android.app.ActivityThread")
        activityThread.getMethod("currentApplication").invoke(null) as? Context
    } catch (t: Throwable) {
        null
    }

    // ------------------------------------------------------------------ transport helpers

    /** Context for provider calls: the app context once it exists, else the system context. */
    fun providerContext(): Context? {
        currentApplicationContext()?.let { return it }
        return try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val thread = activityThread.getMethod("currentActivityThread").invoke(null)
            activityThread.getMethod("getSystemContext").invoke(thread) as? Context
        } catch (t: Throwable) {
            null
        }
    }

    /** The cmd_secret mirrored into dx_cmd by the module app (§2.2), or null. */
    fun cmdSecret(): String? = try {
        cmdPrefs?.getString(DxProto.CMD_SECRET_KEY, null)
    } catch (t: Throwable) {
        null
    }

    fun currentProcessName(): String {
        cachedProcessName?.let { return it }
        val reflected = try {
            val activityThread = Class.forName("android.app.ActivityThread")
            activityThread.getMethod("currentProcessName").invoke(null) as? String
        } catch (t: Throwable) {
            null
        }
        val name = reflected ?: loadedProcessName ?: packageNameRef ?: "unknown"
        if (reflected != null) cachedProcessName = reflected
        return name
    }

    fun currentPackageName(): String = packageNameRef ?: ""

    fun lastSeq(): Long = lastSeq

    fun apiSafe(): Int = try { iface.apiVersion } catch (t: Throwable) { 0 }

    fun frameworkNameSafe(): String = try { iface.frameworkName } catch (t: Throwable) { "unknown" }

    fun frameworkVersionSafe(): String = try { iface.frameworkVersion } catch (t: Throwable) { "unknown" }

    // ------------------------------------------------------------------ scheduling helpers

    fun scheduleFlush(task: Runnable) {
        try {
            scheduler?.schedule(task, DxProto.EVT_FLUSH_MS, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            // Scheduler shut down during hot reload.
        }
    }

    fun scheduleFlushImmediately(task: Runnable) {
        try {
            scheduler?.execute(task)
        } catch (t: Throwable) {
            // Scheduler shut down during hot reload.
        }
    }

    // ------------------------------------------------------------------ hot reload (API 102)

    /**
     * Old-generation teardown (`onHotReloading`): stop all threads, unregister listeners,
     * best-effort final event flush, then serialize the hook specs (classloader-neutral JSON
     * strings only) via `setSavedInstanceState`. Returns false when the state cannot be saved,
     * which rejects the reload.
     */
    fun prepareHotReload(param: HotReloadingParam): Boolean {
        running = false
        try {
            cmdPrefs?.unregisterOnSharedPreferenceChangeListener(prefsListener)
        } catch (t: Throwable) {
            // Listener may already be gone.
        }
        cmdPrefs = null
        try {
            events.flushNow()
        } catch (t: Throwable) {
            // Best effort; pending events die with this generation.
        }
        try {
            scheduler?.shutdownNow()
        } catch (t: Throwable) {
        }
        try {
            cmdExecutor?.shutdownNow()
        } catch (t: Throwable) {
        }
        scheduler = null
        cmdExecutor = null

        val specJsons = synchronized(hookLock) { hooks.values.map { it.specJson } }
        val state = JSONObject()
            .put("process", loadedProcessName ?: currentProcessName())
            .put("package", packageNameRef ?: "")
            .put("lastSeq", lastSeq)
            .put("hooks", JSONArray(specJsons))
            .toString()
        return try {
            param.setSavedInstanceState(state)
            true
        } catch (t: Throwable) {
            rawLog(Log.ERROR, "cannot save hot-reload state: ${t.message}", t)
            false
        }
    }

    /**
     * New-generation restore (`onHotReloaded`): rebuild hook records from the saved specs and
     * the old hook handles — same id -> `replaceHook`, otherwise `unhook` — then restart the
     * loops, the prefs listener and the registration. The app classloader is re-obtained from
     * the running Application (package lifecycle callbacks are not replayed after hot reload).
     */
    fun restoreAfterHotReload(param: HotReloadedParam) {
        val oldHandles: List<XposedInterface.HookHandle> = try {
            param.oldHookHandles
        } catch (t: Throwable) {
            emptyList()
        }
        appClassLoaderRef = currentApplicationContext()?.classLoader
            ?: oldHandles.firstNotNullOfOrNull { handle ->
                try {
                    handle.executable.declaringClass?.classLoader
                } catch (t: Throwable) {
                    null
                }
            }

        var specJsons: List<String> = emptyList()
        val savedState = param.savedInstanceState
        if (savedState is String) {
            try {
                val saved = JSONObject(savedState)
                saved.optNullableString("package")?.takeIf { it.isNotEmpty() }?.let { packageNameRef = it }
                lastSeq = saved.optLong("lastSeq", 0L)
                val arr = saved.optJSONArray("hooks")
                if (arr != null) {
                    specJsons = (0 until arr.length()).mapNotNull { i ->
                        arr.optString(i).takeIf { it.isNotEmpty() }
                    }
                }
            } catch (t: Throwable) {
                // Saved by an older module version or corrupted: keep going without hooks.
                rawLog(Log.ERROR, "hot-reload state unreadable: ${t.message}", t)
            }
        }

        val recordsById = LinkedHashMap<String, HookRecord>()
        for (specJson in specJsons) {
            try {
                val spec = HookSpec.parse(JSONObject(specJson))
                recordsById[spec.id] = HookRecord(spec, specJson)
            } catch (t: Throwable) {
                rawLog(Log.ERROR, "cannot restore hook spec: ${t.message}", t)
            }
        }

        for (handle in oldHandles) {
            try {
                val id = try {
                    handle.id
                } catch (t: Throwable) {
                    null
                }
                val record = if (id != null) recordsById[id] else null
                var replaced = false
                if (record != null) {
                    try {
                        val newHandle = handle.replaceHook(buildHooker(record))
                        record.handles.add(newHandle)
                        replaced = true
                    } catch (t: Throwable) {
                        rawLog(Log.WARN, "replaceHook failed for '$id' during hot reload: ${t.message}")
                    }
                }
                if (!replaced) handle.unhook()
            } catch (t: Throwable) {
                rawLog(Log.WARN, "old hook handle handling failed: ${t.message}", t)
            }
        }

        for (record in recordsById.values) {
            synchronized(hookLock) { hooks[record.spec.id] = record }
            if (record.handles.isEmpty()) {
                // No surviving handle for this spec (replaceHook failed or handle missing):
                // hook it fresh with the new generation's hooker.
                try {
                    val classLoader = requireAppClassLoader()
                    val cls = ClassResolver.resolveClass(record.spec.className, classLoader)
                    val executables = ClassResolver.findExecutables(cls, record.spec)
                    if (executables.isEmpty()) throw CommandException("no matching executables")
                    synchronized(hookLock) { installFresh(record, executables) }
                } catch (t: Throwable) {
                    rawLog(Log.ERROR, "cannot rehook '${record.spec.id}' after hot reload: ${t.message}", t)
                    emitErrorEvent("hook '${record.spec.id}' lost after hot reload: ${t.message}", false)
                }
            }
        }

        logI("hot reloaded: ${oldHandles.size} old handles, ${recordsById.size} hook specs restored")
        start()
    }

    // ------------------------------------------------------------------ logging

    /** Significant info message: Xposed log + `type=log` event (§2.6). */
    fun logI(msg: String) {
        rawLog(Log.INFO, msg)
        if (events.tryAcquirePermit()) {
            try {
                val event = baseEvent(DxProto.EVT_LOG)
                event.put("msg", msg)
                events.offer(event)
            } catch (t: Throwable) {
                // Never let event emission break logging.
            }
        }
    }

    /** Significant error: Xposed log + `type=error` event (§2.6). */
    fun logE(msg: String, t: Throwable?) {
        rawLog(Log.ERROR, if (t != null) "$msg: ${t.message}" else msg, t)
        if (events.tryAcquirePermit()) {
            try {
                val event = baseEvent(DxProto.EVT_ERROR)
                event.put("msg", if (t != null) "$msg: ${t.javaClass.simpleName}: ${t.message}" else msg)
                if (t != null) {
                    event.put("stack", truncate(DexEvaluator.describeThrowable(t), MAX_STACK_CHARS))
                }
                events.offer(event)
            } catch (x: Throwable) {
                // Never let event emission break logging.
            }
        }
    }

    /**
     * Xposed log only — no event. Used by transport/event internals so a failing provider can
     * never trigger recursive event emission.
     */
    fun rawLog(priority: Int, msg: String, t: Throwable? = null) {
        try {
            if (t != null) {
                iface.log(priority, TAG, msg, t)
            } else {
                iface.log(priority, TAG, msg)
            }
        } catch (x: Throwable) {
            try {
                Log.println(priority, TAG, msg)
            } catch (y: Throwable) {
                // Nothing more we can do.
            }
        }
    }

    /** Result of a JS (or future) callback — engine interprets this to shape the call. */
    sealed class CallbackOutcome {
        object None : CallbackOutcome()
        data class Replace(val value: Any?) : CallbackOutcome()
        data class Throw(val message: String, val exc: Throwable? = null) : CallbackOutcome()
        companion object {
            val NONE: CallbackOutcome = None
            fun replace(v: Any?): CallbackOutcome = Replace(v)
            fun throwMsg(m: String): CallbackOutcome = Throw(m)
            fun throwExc(e: Throwable): CallbackOutcome = Throw(e.message ?: "dx throw", e)
        }
    }

    /** Implemented by an embedded script runtime that wants per-hit callbacks. */
    interface CallbackHandler {
        fun hasCallbacks(hookId: String): Boolean
        fun onBefore(hookId: String, args: Array<Any?>, thisObj: Any?): CallbackOutcome
        fun onAfter(hookId: String, args: Array<Any?>, thisObj: Any?, returnValue: Any?, throwable: Throwable?): CallbackOutcome
    }

    fun setCallbackHandler(h: CallbackHandler?) { callbackHandler = h }
    @Volatile private var jsEngineRef: JsEngine? = null
    private val jsLock = Any()
    fun loadJsScript(source: String, prefix: String): JSONObject {
        val js = synchronized(jsLock) {
            val existing = jsEngineRef
            if (existing != null) existing else {
                val created = JsEngine(this)
                jsEngineRef = created
                setCallbackHandler(created)
                created
            }
        }
        return js.loadScript(source, prefix)
    }
    fun eventRingPub(): EventRing = events
    fun appClassLoaderRef(): ClassLoader = requireAppClassLoader()
    fun packageNamePub(): String? = packageNameRef
    fun processNamePub(): String = currentProcessName()
    fun emitJsLog(msg: String) {
        if (!events.tryAcquirePermit()) return
        try {
            events.offer(baseEvent(DxProto.EVT_LOG).put("msg", msg).put("src", "js"))
        } catch (_: Throwable) { }
    }
    fun emitJsError(hookId: String, phase: String, msg: String) {
        if (!events.tryAcquirePermit()) return
        try {
            events.offer(baseEvent(DxProto.EVT_ERROR)
                .put("hookId", hookId)
                .put("msg", "js " + phase + ": " + msg))
        } catch (_: Throwable) { }
    }

    private fun interceptCallback(record: HookRecord, chain: XposedInterface.Chain): Any? {
        val spec = record.spec
        val handler = callbackHandler
        if (handler == null || !handler.hasCallbacks(spec.id)) {
            return interceptLog(record, chain)
        }
        val argsArr: Array<Any?> = Array(chain.args.size) { i -> chain.args[i] }
        val before = try {
            handler.onBefore(spec.id, argsArr, chain.thisObject)
        } catch (t: Throwable) {
            emitErrorEvent("hook " + spec.id + " before callback crashed: " + t.javaClass.simpleName + ": " + t.message, false)
            CallbackOutcome.NONE
        }
        if (before is CallbackOutcome.Throw) {
            emitHookHit(record, chain, null, "js throw: " + before.message, force = spec.logArgs)
            throw (before.exc ?: RuntimeException(before.message))
        }
        if (before is CallbackOutcome.Replace) {
            val replaced = before.value
            emitHookHit(record, chain, replaced, "js skip", force = spec.logArgs)
            try { handler.onAfter(spec.id, argsArr, chain.thisObject, replaced, null) } catch (_: Throwable) { }
            return replaced
        }
        var result: Any? = null
        var thrown: Throwable? = null
        try { result = chain.proceed(argsArr) } catch (t: Throwable) { thrown = t }
        val after = try {
            handler.onAfter(spec.id, argsArr, chain.thisObject, result, thrown)
        } catch (t: Throwable) {
            emitErrorEvent("hook " + spec.id + " after callback crashed: " + t.javaClass.simpleName + ": " + t.message, false)
            CallbackOutcome.NONE
        }
        if (after is CallbackOutcome.Throw) {
            emitHookHit(record, chain, null, "js throw(after): " + after.message, force = spec.logArgs)
            throw (after.exc ?: RuntimeException(after.message))
        }
        if (after is CallbackOutcome.Replace) {
            emitHookHit(record, chain, after.value, "js replace(after)", force = spec.logArgs)
            return after.value
        }
        if (thrown != null) throw thrown
        if (spec.logArgs) emitHookHit(record, chain, result, null, force = true)
        return result
    }

    companion object {
        const val TAG = "DynamicXposed"
        private const val REGISTER_RETRY_MS = 2_000L
        private const val MAX_PROCESSED_IDS = 128
        private const val MAX_RESULT_CHARS = 16384
        private const val MAX_STACK_FRAMES = 8
        private const val MAX_STACK_CHARS = 6000
    }
}
