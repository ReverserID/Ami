package io.github.reverserid.ami.app.bridge

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Process
import android.util.Base64
import android.util.Log
import io.github.reverserid.ami.app.service.XposedRepo
import io.github.reverserid.ami.proto.BridgeState
import io.github.reverserid.ami.proto.DxEvent
import io.github.reverserid.ami.proto.DxProto
import io.github.reverserid.ami.proto.EngineReg
import io.github.reverserid.ami.proto.optNullableString
import io.github.libxposed.service.XposedService
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-side controller of the bridge (PROTOCOL.md v1.1).
 *
 * Owns:
 *  - local settings (HTTP token, port, enabled flag) and the embedded [HttpBridgeServer] (§5)
 *  - app -> engine commands: `dx_cmd` remote prefs (fast path) + in-memory pending list
 *    delivered through provider register/poll replies (§2.1/§2.2)
 *  - engine -> app ingress: [handleProviderCall], the single entry point for `DxStateProvider`
 *    (§2.2). Registrations, results and events live IN MEMORY here (remote prefs are read-only
 *    in hooked apps, v1.1).
 *
 * Threading: nothing here blocks the main thread. [handleProviderCall] runs on a binder thread
 * and only touches concurrent structures. The [sendCommand] callback is delivered on a
 * background thread; UI callers must hop to the main thread themselves.
 */
object BridgeController {
    private const val TAG = "DxBridge"

    private const val TOKEN_LENGTH = 24
    private const val SECRET_BYTES = 24 // 24 random bytes -> 32 url-safe base64 chars
    private const val HOUSEKEEP_MS = 10_000L
    private const val ERR_NOT_BOUND = "xposed service not bound"
    private const val MAX_EVENT_STRING = 16384 // per-string truncation budget inside oversized events

    private val _state = MutableStateFlow(BridgeState())

    /** Snapshot of the embedded bridge server state. */
    val state: StateFlow<BridgeState> get() = _state

    private val _events = MutableStateFlow<List<DxEvent>>(emptyList())

    /** Merged view: engine events + bridge-side system events, oldest first, capped at MAX_EVENTS. */
    val events: StateFlow<List<DxEvent>> get() = _events

    private val _engines = MutableStateFlow<List<EngineReg>>(emptyList())

    /** Current engine registrations, staleness-filtered (in-memory map fed by the provider). */
    val engines: StateFlow<List<EngineReg>> get() = _engines

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val started = AtomicBoolean(false)
    private val seqLock = Any()
    private val evtLock = Any()
    private val payloadCounter = AtomicLong(0)

    @Volatile private var localPrefs: SharedPreferences? = null
    @Volatile private var server: HttpBridgeServer? = null
    @Volatile private var observedService: XposedService? = null
    @Volatile private var prefsCmd: SharedPreferences? = null

    // ------------------------------------------------------------ in-memory engine state

    /** Registrations keyed by pid — single source of truth for engines (v1.1). */
    private val registrations = ConcurrentHashMap<Int, EngineReg>()

    /** Commands waiting for delivery through provider register/poll replies. */
    private val pendingCmds = CopyOnWriteArrayList<PendingCmd>()

    /** Commands waiting for their results (sendCommand waits on these futures). */
    private val pendingResults = CopyOnWriteArrayList<PendingResult>()

    private class PendingCmd(
        val seq: Long,
        val id: String,
        val ts: Long,
        val target: JSONObject,
        /** Serialized command JSON (includes seq). */
        val json: String,
    )

    private class PendingResult(val id: String, val expectedPids: Set<Int>) {
        val results = ConcurrentHashMap<Int, JSONObject>()
        val signal = Object()
        fun complete(result: JSONObject) {
            val pid = result.optInt("pid", Int.MIN_VALUE)
            if (results.putIfAbsent(pid, result) == null) {
                synchronized(signal) { signal.notifyAll() }
            }
        }

        fun isComplete(): Boolean = results.keys.containsAll(expectedPids)
    }

    /** Engine-reported events (bounded ring, §2.6) and bridge-side system events. */
    private val engineEvents = ArrayDeque<DxEvent>()
    private val systemEvents = ArrayDeque<DxEvent>()
    private var engineEventChars = 0

    private val worker: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "dx-bridge-worker").apply { isDaemon = true }
    }
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "dx-bridge-scheduler").apply { isDaemon = true }
    }
    private var housekeepTask: ScheduledFuture<*>? = null

    // ---------------------------------------------------------------- lifecycle

    /** Starts the bridge: loads settings, generates secrets, starts the HTTP server (if enabled). Idempotent. */
    fun start(app: Application) {
        if (!started.compareAndSet(false, true)) {
            // Repeated start() (e.g. UI re-enable after stop) restarts the server if enabled.
            if (localPrefs != null) {
                startServerIfEnabled()
                scheduleHousekeeping()
            }
            return
        }
        val prefs = app.applicationContext.getSharedPreferences(DxProto.LOCAL_PREFS, Context.MODE_PRIVATE)
        localPrefs = prefs
        var token = prefs.getString(DxProto.KEY_TOKEN, null)
        if (token.isNullOrEmpty()) {
            token = generateUrlSafeToken()
            prefs.edit().putString(DxProto.KEY_TOKEN, token).apply()
        }
        if (prefs.getString(DxProto.KEY_CMD_SECRET, null).isNullOrEmpty()) {
            val secret = generateCmdSecret()
            prefs.edit().putString(DxProto.KEY_CMD_SECRET, secret).apply()
        }
        val tokenEnabled = prefs.getBoolean(DxProto.KEY_TOKEN_ENABLED, true)
        val bindAll = prefs.getBoolean(DxProto.KEY_BIND_ALL, false)
        _state.value = BridgeState(
            running = false,
            port = DxProto.DEFAULT_PORT,
            tokenEnabled = tokenEnabled,
            bindAll = bindAll,
            token = token,
            lastError = null,
        )
        observeService()
        if (prefs.getBoolean(DxProto.KEY_BRIDGE_ENABLED, true)) {
            startServerLocked()
        } else {
            setState { copy(running = false, lastError = null) }
        }
        scheduleHousekeeping()
    }

    /** Stops the HTTP server and housekeeping. The enabled preference is not changed (use [setBridgeEnabled]). */
    fun stop() {
        started.set(false)
        try {
            server?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "server stop: ${t.message}")
        }
        server = null
        housekeepTask?.cancel(false)
        housekeepTask = null
        setState { copy(running = false) }
    }

    /** Persists the bridge-enabled flag and starts/stops the HTTP server accordingly. */
    fun setBridgeEnabled(enabled: Boolean) {
        localPrefs?.edit()?.putBoolean(DxProto.KEY_BRIDGE_ENABLED, enabled)?.apply()
        if (enabled) {
            started.set(true)
            startServerIfEnabled()
            scheduleHousekeeping()
        } else {
            stop()
        }
    }

    /** Enables/disables X-DX-Token enforcement and persists the choice. */
    fun setTokenEnabled(enabled: Boolean) {
        localPrefs?.edit()?.putBoolean(DxProto.KEY_TOKEN_ENABLED, enabled)?.apply()
        setState { copy(tokenEnabled = enabled) }
    }

    /** Enables/disables binding the HTTP bridge to all interfaces (0.0.0.0) and restarts the server. */
    fun setBindAll(enabled: Boolean) {
        localPrefs?.edit()?.putBoolean(DxProto.KEY_BIND_ALL, enabled)?.apply()
        setState { copy(bindAll = enabled) }
        // Restart the server so the new bind address takes effect immediately.
        try {
            server?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "server stop: ${t.message}")
        }
        server = null
        if (started.get() && localPrefs?.getBoolean(DxProto.KEY_BRIDGE_ENABLED, true) == true) {
            startServerLocked()
        }
    }

    /** Generates and persists a new HTTP auth token; returns it. */
    fun regenerateToken(): String {
        val token = generateUrlSafeToken()
        localPrefs?.edit()?.putString(DxProto.KEY_TOKEN, token)?.apply()
        setState { copy(token = token) }
        return token
    }

    // ---------------------------------------------------------------- server control

    private fun startServerIfEnabled() {
        if (localPrefs?.getBoolean(DxProto.KEY_BRIDGE_ENABLED, true) != true) return
        startServerLocked()
    }

    @Synchronized
    private fun startServerLocked() {
        if (server?.isRunning == true) return
        val srv = HttpBridgeServer(
            port = _state.value.port,
            handler = { req -> BridgeApi.handle(req) },
            bindAll = _state.value.bindAll,
        )
        try {
            srv.start()
            server = srv
            val host = if (_state.value.bindAll) (localIpv4Address() ?: "0.0.0.0") else "127.0.0.1"
            setState { copy(running = true, lastError = null, hostAddress = host) }
            Log.i(TAG, "HTTP bridge listening on $host:${_state.value.port}")
            addSystemEvent("bridge server started on $host:${_state.value.port}")
        } catch (t: Throwable) {
            server = null
            val msg = t.message ?: t.javaClass.simpleName
            setState { copy(running = false, lastError = msg) }
            Log.e(TAG, "HTTP bridge bind failed: $msg", t)
            addSystemEvent("bridge server failed to start: $msg")
        }
    }

    private fun scheduleHousekeeping() {
        if (housekeepTask != null) return
        housekeepTask = scheduler.scheduleWithFixedDelay({
            try {
                housekeeping()
            } catch (t: Throwable) {
                Log.w(TAG, "housekeeping: ${t.message}")
            }
        }, HOUSEKEEP_MS, HOUSEKEEP_MS, TimeUnit.MILLISECONDS)
    }

    // ---------------------------------------------------------------- service binding

    private fun observeService() {
        scope.launch {
            XposedRepo.service.collect { svc ->
                // Binder callbacks can arrive on arbitrary threads; prefs work goes to the worker.
                worker.execute { onServiceChanged(svc) }
            }
        }
    }

    private fun onServiceChanged(svc: XposedService?) {
        if (svc == null) {
            val wasBound = observedService != null
            prefsCmd = null
            observedService = null
            if (wasBound) addSystemEvent("xposed service disconnected")
            return
        }
        if (svc === observedService) return
        observedService = svc
        try {
            val cmd = svc.getRemotePreferences(DxProto.PREFS_CMD)
            prefsCmd = cmd
            // Mirror the engine-auth secret app -> engine (only the module app can write here).
            val secret = cmdSecret()
            if (secret != null) {
                cmd.edit().putString(DxProto.CMD_SECRET_KEY, secret).commit()
            }
            Log.i(TAG, "dx_cmd attached")
            addSystemEvent("xposed service bound: ${runCatching { svc.frameworkName }.getOrNull() ?: "?"}")
        } catch (t: Throwable) {
            prefsCmd = null
            Log.e(TAG, "dx_cmd attach failed: ${t.message}", t)
            addSystemEvent("remote preferences unavailable: ${t.message}")
        }
    }

    /** The stored engine-auth secret, or null when not generated yet (cold-start ordering edge). */
    private fun cmdSecret(): String? = try {
        localPrefs?.getString(DxProto.KEY_CMD_SECRET, null)
    } catch (t: Throwable) {
        null
    }

    // ---------------------------------------------------------------- provider ingress (§2.2)

    /**
     * Single ingress for `DxStateProvider.call` (§2.2). Called on a binder thread; must stay
     * fast and exception-safe. Validates `extras["secret"]` constant-time against the stored
     * secret; when no secret is stored yet, only `register` is accepted (bootstrap).
     */
    fun handleProviderCall(method: String, extras: Bundle): Bundle {
        val res = Bundle()
        try {
            val stored = cmdSecret()
            val provided = extras.getString("secret")
            val authorized = when {
                stored != null -> provided != null && constantTimeEquals(provided, stored)
                // Bootstrap: secret not generated yet; only registration is allowed through.
                else -> method == DxProto.PROVIDER_METHOD_REGISTER
            }
            if (!authorized) {
                res.putBoolean("ok", false)
                res.putString("error", "unauthorized")
                return res
            }
            val pid = extras.getInt("pid", -1)
            val process = extras.getString("process")
            val pkg = extras.getString("package")
            when (method) {
                DxProto.PROVIDER_METHOD_REGISTER -> {
                    val reg = parseRegistration(extras.getString("json"), pid, process, pkg)
                    if (reg == null) {
                        res.putBoolean("ok", false)
                        res.putString("error", "invalid registration")
                        return res
                    }
                    registrations[reg.pid] = reg.copy(ts = System.currentTimeMillis())
                    publishEngines()
                    val lastSeq = readLastSeq(extras)
                    res.putBoolean("ok", true)
                    res.putString("cmds", JSONArray(pendingCmdsFor(reg, lastSeq)).toString())
                }
                DxProto.PROVIDER_METHOD_RESULT -> {
                    val json = extras.getString("json")
                    val obj = if (json.isNullOrEmpty()) {
                        null
                    } else {
                        try {
                            JSONObject(json)
                        } catch (t: Throwable) {
                            null
                        }
                    }
                    if (obj == null) {
                        res.putBoolean("ok", false)
                        res.putString("error", "invalid result json")
                        return res
                    }
                    val id = obj.optNullableString("id")
                    // Unknown/late/duplicate ids are dropped but still acknowledged (§2.2).
                    if (id != null) pendingResults.forEach { if (it.id == id) it.complete(obj) }
                    touchRegistration(pid, process, pkg)
                    res.putBoolean("ok", true)
                }
                DxProto.PROVIDER_METHOD_EVENTS -> {
                    val json = extras.getString("json")
                    val arr = if (json.isNullOrEmpty()) {
                        null
                    } else {
                        try {
                            JSONArray(json)
                        } catch (t: Throwable) {
                            null
                        }
                    }
                    if (arr == null) {
                        res.putBoolean("ok", false)
                        res.putString("error", "invalid events json")
                        return res
                    }
                    appendEngineEvents(arr)
                    touchRegistration(pid, process, pkg)
                    res.putBoolean("ok", true)
                }
                DxProto.PROVIDER_METHOD_POLL -> {
                    if (pid <= 0) {
                        res.putBoolean("ok", false)
                        res.putString("error", "missing pid")
                        return res
                    }
                    val reg = touchRegistration(pid, process, pkg)
                    if (reg == null) {
                        res.putBoolean("ok", false)
                        res.putString("error", "missing process/package")
                        return res
                    }
                    val lastSeq = readLastSeq(extras)
                    res.putBoolean("ok", true)
                    res.putString("cmds", JSONArray(pendingCmdsFor(reg, lastSeq)).toString())
                }
                else -> {
                    res.putBoolean("ok", false)
                    res.putString("error", "unknown method: $method")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "handleProviderCall($method) failed", t)
            res.putBoolean("ok", false)
            res.putString("error", t.message ?: "internal error")
        }
        return res
    }

    /** `lastSeq` arrives as int or long depending on the engine; read both safely. */
    private fun readLastSeq(extras: Bundle): Long = when (val v = extras.get("lastSeq")) {
        is Long -> v
        is Int -> v.toLong()
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: 0L
        else -> 0L
    }

    /**
     * Upserts/refreshes the registration heartbeat for [pid] on every provider method (§2.2).
     * Creates a minimal entry from the call extras when the engine has no registration yet
     * (poll) or returns null when there is not enough data to identify the process.
     */
    private fun touchRegistration(pid: Int, process: String?, pkg: String?): EngineReg? {
        if (pid <= 0) return null
        val now = System.currentTimeMillis()
        var updated: EngineReg? = null
        registrations.compute(pid) { _, existing ->
            updated = when {
                existing != null -> existing.copy(
                    ts = now,
                    process = if (!process.isNullOrEmpty()) process else existing.process,
                    packageName = if (!pkg.isNullOrEmpty()) pkg else existing.packageName,
                )
                !process.isNullOrEmpty() || !pkg.isNullOrEmpty() -> EngineReg(
                    pid = pid,
                    process = process ?: pkg ?: "?",
                    packageName = pkg ?: process ?: "?",
                    ts = now,
                    api = 0,
                    framework = "?",
                    frameworkVersion = "?",
                    moduleVersion = "?",
                )
                else -> null
            }
            updated
        }
        if (updated != null) publishEngines()
        return updated
    }

    /** Parses a registration JSON (§2.5) with extras as fallback; null when unidentifiable. */
    private fun parseRegistration(json: String?, pid: Int, process: String?, pkg: String?): EngineReg? {
        val fromJson = if (json.isNullOrEmpty()) {
            null
        } else {
            try {
                EngineReg.fromJson(JSONObject(json))
            } catch (t: Throwable) {
                null
            }
        }
        val regPid = when {
            fromJson != null && fromJson.pid > 0 -> fromJson.pid
            pid > 0 -> pid
            else -> return null
        }
        val regProcess = when {
            fromJson != null && fromJson.process != "?" -> fromJson.process
            !process.isNullOrEmpty() -> process
            else -> pkg ?: "?"
        }
        val regPkg = when {
            fromJson != null && fromJson.packageName != "?" -> fromJson.packageName
            !pkg.isNullOrEmpty() -> pkg
            else -> process ?: "?"
        }
        return (fromJson ?: EngineReg(regPid, regProcess, regPkg, 0L, 0, "?", "?", "?")).copy(
            pid = regPid,
            process = regProcess,
            packageName = regPkg,
        )
    }

    /**
     * Pending command JSONs deliverable to [reg]: target matches (§2.3), seq > lastSeq and ts
     * within CMD_TTL_MS (engine replay guard).
     */
    private fun pendingCmdsFor(reg: EngineReg, lastSeq: Long): List<String> {
        val now = System.currentTimeMillis()
        return pendingCmds
            .filter { cmd ->
                cmd.seq > lastSeq &&
                    now - cmd.ts <= DxProto.CMD_TTL_MS &&
                    CommandRouter.matches(reg, cmd.target)
            }
            .sortedBy { it.seq }
            .map { it.json }
    }

    // ---------------------------------------------------------------- engines

    /** All registrations incl. stale ones, paired with the alive flag (!isStale). */
    fun engineEntries(): List<Pair<EngineReg, Boolean>> {
        val now = System.currentTimeMillis()
        return registrations.values.map { it to !it.isStale(now) }.sortedBy { it.first.pid }
    }

    private fun liveEngines(): List<EngineReg> {
        val now = System.currentTimeMillis()
        return registrations.values.filter { !it.isStale(now) }.sortedBy { it.pid }
    }

    private fun publishEngines() {
        _engines.value = liveEngines()
    }

    // ---------------------------------------------------------------- command path

    /**
     * Fans a command out to every live engine matching [targetJson] and collects the results.
     * See PROTOCOL.md §2.1-§2.4 and §6. [cb] is invoked exactly once, on a background thread,
     * with one result JSON per answering engine, or a single `{ok:false,error}` result for
     * app-side failures (service unbound, remote prefs unavailable, command write failed).
     * Zero matching engines -> cb(emptyList()).
     */
    fun sendCommand(
        targetJson: JSONObject,
        cmd: String,
        extra: JSONObject,
        timeoutMs: Long,
        cb: (List<JSONObject>) -> Unit,
    ) {
        worker.execute {
            val results = try {
                runCommand(targetJson, cmd, extra, timeoutMs.coerceAtLeast(500L))
            } catch (t: Throwable) {
                Log.e(TAG, "sendCommand($cmd) failed", t)
                listOf(CommandRouter.errorResult(null, t.message ?: "internal error"))
            }
            try {
                cb(results)
            } catch (t: Throwable) {
                Log.e(TAG, "sendCommand callback failed", t)
            }
        }
    }

    private fun runCommand(
        targetJson: JSONObject,
        cmd: String,
        extra: JSONObject,
        timeoutMs: Long,
    ): List<JSONObject> {
        val svc = XposedRepo.service.value
        val cmdPrefs = prefsCmd
        if (svc == null || cmdPrefs == null) {
            return listOf(CommandRouter.errorResult(null, ERR_NOT_BOUND))
        }
        val target = CommandRouter.normalizeTarget(targetJson)
        val expected = CommandRouter.matchingEngines(liveEngines(), target)
        if (expected.isEmpty()) return emptyList()

        val id = "c_" + UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val seq = nextSeq()
        val envelope = CommandRouter.buildEnvelope(id, seq, now, target, cmd, extra)
        val envelopeJson = envelope.toString()

        // Fast path: dx_cmd remote prefs write (engine listens hooked-side).
        try {
            val ok = cmdPrefs.edit().putString(DxProto.CMD_PREFIX + seq, envelopeJson).commit()
            if (!ok) Log.w(TAG, "command write not confirmed by framework (continuing): $id")
        } catch (t: Throwable) {
            Log.e(TAG, "command write failed: ${t.message}", t)
            return listOf(CommandRouter.errorResult(id, "command write failed: ${t.message}"))
        }

        // Reliable path: in-memory pending list, delivered via provider register/poll replies.
        val pendingCmd = PendingCmd(seq, id, now, target, envelopeJson)
        pendingCmds.add(pendingCmd)
        val future = PendingResult(id, expected.map { it.pid }.toSet())
        pendingResults.add(future)

        val deadline = now + timeoutMs
        try {
            synchronized(future.signal) {
                while (!future.isComplete()) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    future.signal.wait(remaining)
                }
            }
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            Log.w(TAG, "result wait: ${t.message}")
        } finally {
            pendingResults.remove(future)
        }
        val completed = future.isComplete()
        if (completed) {
            // Every addressed engine answered: no redelivery needed.
            pendingCmds.remove(pendingCmd)
            try {
                prefsCmd?.edit()?.remove(DxProto.CMD_PREFIX + seq)?.apply()
            } catch (t: Throwable) {
                Log.w(TAG, "cmd key cleanup: ${t.message}")
            }
        }
        // On timeout the command stays in the pending list until GC: a slow engine can still
        // pick it up via poll within the ts freshness window.
        return future.results.values.toList()
    }

    private fun nextSeq(): Long = synchronized(seqLock) {
        val prefs = localPrefs ?: return System.currentTimeMillis()
        var seq = prefs.getLong(DxProto.KEY_CMD_SEQ, 0L)
        if (seq < 0) seq = 0
        seq += 1
        prefs.edit().putLong(DxProto.KEY_CMD_SEQ, seq).apply()
        seq
    }

    // ---------------------------------------------------------------- eval (§2.7)

    /**
     * Eval helper for the /eval path: writes [dexBytes] to the remote file `payload_<n>.dex`
     * (app-side read-write, verified), sends cmd=eval and always deletes the file afterwards.
     */
    fun sendEval(
        targetJson: JSONObject,
        dexBytes: ByteArray,
        className: String,
        method: String,
        argsJson: String,
        timeoutMs: Long,
        cb: (List<JSONObject>) -> Unit,
    ) {
        worker.execute {
            val results = try {
                runEval(targetJson, dexBytes, className, method, argsJson, timeoutMs.coerceAtLeast(500L))
            } catch (t: Throwable) {
                Log.e(TAG, "sendEval failed", t)
                listOf(CommandRouter.errorResult(null, t.message ?: "internal error"))
            }
            try {
                cb(results)
            } catch (t: Throwable) {
                Log.e(TAG, "sendEval callback failed", t)
            }
        }
    }

    private fun runEval(
        targetJson: JSONObject,
        dexBytes: ByteArray,
        className: String,
        method: String,
        argsJson: String,
        timeoutMs: Long,
    ): List<JSONObject> {
        val svc = XposedRepo.service.value
            ?: return listOf(CommandRouter.errorResult(null, ERR_NOT_BOUND))
        val target = CommandRouter.normalizeTarget(targetJson)
        val expected = CommandRouter.matchingEngines(liveEngines(), target)
        if (expected.isEmpty()) return emptyList()

        val fileName = DxProto.PAYLOAD_PREFIX + payloadCounter.incrementAndGet() + DxProto.PAYLOAD_SUFFIX
        try {
            svc.openRemoteFile(fileName).use { pfd ->
                FileOutputStream(pfd.fileDescriptor).use { out ->
                    out.write(dexBytes)
                    out.flush()
                    runCatching { pfd.fileDescriptor.sync() }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "payload write failed: ${t.message}", t)
            runCatching { svc.deleteRemoteFile(fileName) }
            return listOf(CommandRouter.errorResult(null, "payload write failed: ${t.message}"))
        }
        val extra = JSONObject()
            .put("dexFile", fileName)
            .put("className", className)
            .put("method", method)
            .put("argsJson", argsJson)
        return try {
            runCommand(target, DxProto.CMD_EVAL, extra, timeoutMs)
        } finally {
            try {
                svc.deleteRemoteFile(fileName)
            } catch (t: Throwable) {
                Log.w(TAG, "payload delete failed: ${t.message}")
            }
        }
    }

    // ---------------------------------------------------------------- events (§2.6)

    /** No-op refresh trigger retained for UI/API stability (events are pushed via the provider). */
    fun refreshEvents() {
        publishEvents()
    }

    /**
     * Appends a batch of engine-reported events to the in-memory ring, enforcing §2.6 limits
     * app-side: max [DxProto.MAX_EVENTS] events, each <= [DxProto.EVENT_MAX_CHARS] serialized,
     * whole engine ring <= [DxProto.RING_MAX_CHARS] (drop oldest).
     */
    private fun appendEngineEvents(arr: JSONArray) {
        val accepted = ArrayList<Pair<DxEvent, Int>>(arr.length())
        for (i in 0 until arr.length()) {
            try {
                val limited = limitEvent(arr.getJSONObject(i))
                val raw = limited.toString()
                accepted.add(DxEvent.fromJson(limited) to raw.length)
            } catch (t: Throwable) {
                Log.w(TAG, "event $i dropped: ${t.message}")
            }
        }
        if (accepted.isEmpty()) return
        synchronized(evtLock) {
            for ((event, chars) in accepted) {
                engineEvents.addLast(event)
                engineEventChars += chars
            }
            while (engineEvents.size > DxProto.MAX_EVENTS || engineEventChars > DxProto.RING_MAX_CHARS) {
                val removed = engineEvents.removeFirstOrNull() ?: break
                engineEventChars -= removed.raw.length
            }
            if (engineEventChars < 0) engineEventChars = 0
        }
        publishEvents()
    }

    /**
     * Enforces [DxProto.EVENT_MAX_CHARS] on a single event JSON by truncating the long string
     * fields (§2.6: "truncate long args/stack/result strings"); falls back to a minimal event.
     */
    private fun limitEvent(o: JSONObject): JSONObject {
        if (o.toString().length <= DxProto.EVENT_MAX_CHARS) return o
        for (f in listOf("result", "stack", "msg", "this", "class", "method", "hookId")) {
            val v = o.opt(f)
            if (v is String && v.length > MAX_EVENT_STRING) o.put(f, v.take(MAX_EVENT_STRING))
        }
        val args = o.optJSONArray("args")
        if (args != null) {
            for (i in 0 until args.length()) {
                val v = args.opt(i)
                if (v is String && v.length > MAX_EVENT_STRING) args.put(i, v.take(MAX_EVENT_STRING))
            }
            o.put("args", args)
        }
        if (o.toString().length <= DxProto.EVENT_MAX_CHARS) return o
        val minimal = JSONObject()
            .put("ts", o.optLong("ts"))
            .put("pid", o.optInt("pid"))
            .put("process", o.optString("process", "?"))
            .put("type", o.optString("type", DxProto.EVT_SYSTEM))
        o.optNullableString("hookId")?.let { minimal.put("hookId", it) }
        minimal.put("msg", "event truncated")
        return minimal
    }

    /**
     * Appends a bridge-side `system` event so the console shows HTTP/command activity.
     * process = "bridge", pid = this app process.
     */
    fun addSystemEvent(msg: String) {
        val ts = System.currentTimeMillis()
        val raw = JSONObject()
            .put("ts", ts)
            .put("pid", Process.myPid())
            .put("process", "bridge")
            .put("type", DxProto.EVT_SYSTEM)
            .put("msg", msg)
            .toString()
        val event = DxEvent(
            ts = ts,
            pid = Process.myPid(),
            process = "bridge",
            type = DxProto.EVT_SYSTEM,
            hookId = null,
            msg = msg,
            raw = raw,
        )
        synchronized(evtLock) {
            systemEvents.addLast(event)
            while (systemEvents.size > DxProto.MAX_EVENTS) systemEvents.removeFirst()
        }
        publishEvents()
    }

    /** Clears the in-memory event ring (engine events and bridge system events). */
    fun clearEvents() {
        synchronized(evtLock) {
            engineEvents.clear()
            systemEvents.clear()
            engineEventChars = 0
        }
        _events.value = emptyList()
        addSystemEvent("events cleared")
    }

    private fun publishEvents() {
        val merged = synchronized(evtLock) {
            (engineEvents + systemEvents).sortedBy { it.ts }
        }
        val capped = if (merged.size > DxProto.MAX_EVENTS) merged.takeLast(DxProto.MAX_EVENTS) else merged
        if (_events.value != capped) _events.value = capped
    }

    // ---------------------------------------------------------------- housekeeping

    private fun housekeeping() {
        val now = System.currentTimeMillis()
        // 1. Expire in-memory pending commands older than CMD_GC_MS.
        pendingCmds.removeAll { now - it.ts > DxProto.CMD_GC_MS }
        // 2. Delete q_* prefs keys older than CMD_GC_MS (ts parsed from the command JSON).
        try {
            val cmd = prefsCmd
            if (cmd != null) {
                val editor = cmd.edit()
                var dirty = false
                for ((k, v) in cmd.all) {
                    if (!k.startsWith(DxProto.CMD_PREFIX) || v !is String) continue
                    val ts = try {
                        JSONObject(v).optLong("ts", 0L)
                    } catch (t: Throwable) {
                        0L
                    }
                    if (now - ts > DxProto.CMD_GC_MS) {
                        editor.remove(k)
                        dirty = true
                    }
                }
                if (dirty) editor.apply()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "cmd GC: ${t.message}")
        }
        // 3. GC stale registrations from the in-memory map (§2.5: ts older than 45 s),
        //    and republish so entries that turned stale disappear from [engines].
        for ((pid, reg) in registrations) {
            if (reg.isStale(now)) {
                registrations.remove(pid, reg)
            }
        }
        publishEngines()
    }

    // ---------------------------------------------------------------- helpers

    private inline fun setState(block: BridgeState.() -> BridgeState) {
        while (true) {
            val old = _state.value
            val new = old.block()
            if (_state.compareAndSet(old, new)) return
        }
    }

    /** 24 url-safe chars from 18 SecureRandom bytes. */
    private fun generateUrlSafeToken(): String {
        val bytes = ByteArray(18)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        ).take(TOKEN_LENGTH)
    }

    /** 32 url-safe chars from 24 SecureRandom bytes (cmd_secret, §2.2). */
    private fun generateCmdSecret(): String {
        val bytes = ByteArray(SECRET_BYTES)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    /** Best-effort non-loopback IPv4 address of this device, or null. */
    private fun localIpv4Address(): String? = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
            ?.hostAddress
    } catch (t: Throwable) {
        null
    }
}
