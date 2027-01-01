package io.github.reverserid.ami.app.service

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.reverserid.ami.proto.DxProto
import io.github.reverserid.ami.proto.FrameworkInfo
import io.github.reverserid.ami.proto.HotReloadOutcome
import io.github.reverserid.ami.proto.TargetInfo
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.HotReloadResult
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * App-side repository for the libxposed [XposedService].
 *
 * Binds once from [start] (Application.onCreate) and exposes the live binder via [service].
 * Every accessor tolerates an unbound service and never throws to callers: the libxposed
 * service throws [XposedService.ServiceException] when the remote binder dies mid-call.
 * Result callbacks are always delivered on the main thread, exactly once.
 *
 * Note: `proto.TargetInfo` carries no HookedTarget handle (Models.kt is fixed), so the
 * framework handles returned by the last [runningTargets] call are cached here (pid ->
 * handle) and used by [hotReload]. Each call refreshes the cache first.
 */
object XposedRepo {
    private const val TAG = "DxXposedRepo"
    private const val STATUS_FAILED = "FAILED"
    private const val STATUS_UNSUPPORTED = "UNSUPPORTED"
    /** Upper bound for the aggregated hot-reload wait; framework answers arrive asynchronously. */
    private const val HOT_RELOAD_TIMEOUT_MS = 15_000L

    private val _service = MutableStateFlow<XposedService?>(null)

    /** Current service binder; null = unbound. Updated from libxposed binder callbacks. */
    val service: StateFlow<XposedService?> get() = _service

    private val mainHandler = Handler(Looper.getMainLooper())
    private val started = AtomicBoolean(false)
    private val rootExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "dx-root-scope").apply { isDaemon = true }
    }

    /** HookedTarget handles from the most recent [runningTargets] snapshot, keyed by pid. */
    @Volatile private var targetHandles: Map<Int, HookedTarget> = emptyMap()

    /**
     * Registers the libxposed service listener. Must be called once from Application.onCreate;
     * later calls are no-ops (libxposed requires registerListener to be called a single time).
     */
    fun start(app: Application) {
        if (!started.compareAndSet(false, true)) return
        try {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    Log.i(TAG, "service bound: ${runCatching { service.frameworkName }.getOrNull()}")
                    _service.value = service
                }

                override fun onServiceDied(service: XposedService) {
                    Log.w(TAG, "service died")
                    targetHandles = emptyMap()
                    // Only clear if the dead binder is the current one (a newer bind may have won).
                    if (_service.value === service) _service.value = null
                }
            })
        } catch (t: Throwable) {
            Log.e(TAG, "registerListener failed", t)
        }
    }

    /** Framework details decoded from the service; null when unbound. */
    fun frameworkInfo(): FrameworkInfo? {
        val svc = _service.value ?: return null
        return try {
            val props = svc.frameworkProperties
            FrameworkInfo(
                name = svc.frameworkName,
                version = svc.frameworkVersion,
                versionCode = svc.frameworkVersionCode,
                api = svc.apiVersion,
                props = decodeProps(props),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "frameworkInfo failed: ${t.message}")
            null
        }
    }

    /** Current module scope; empty when unbound. */
    fun currentScope(): List<String> {
        val svc = _service.value ?: return emptyList()
        return try {
            svc.scope.toList()
        } catch (t: Throwable) {
            Log.w(TAG, "scope failed: ${t.message}")
            emptyList()
        }
    }

    /**
     * Adds [pkgs] to the module scope. Tries the Vector root CLI first (instant, no dialog,
     * works even when the libxposed service is unbound); falls back to the official
     * `requestScope` API, which shows an approval dialog on the device. [onResult] is invoked
     * exactly once on the main thread; the message is non-null when the root CLI handled it.
     */
    fun addScope(pkgs: List<String>, onResult: (Boolean, String?) -> Unit) {
        val clean = pkgs.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) {
            mainHandler.post { onResult(false, "no packages requested") }
            return
        }
        rootExecutor.execute {
            val root = RootScopeCli.add(clean)
            if (root.ok) {
                Log.i(TAG, "scope added via root CLI: $clean")
                mainHandler.post { onResult(true, "added via root CLI") }
            } else {
                Log.i(TAG, "root CLI unavailable (${root.output}); falling back to requestScope")
                mainHandler.post { requestScopeOfficial(clean, root.output, onResult) }
            }
        }
    }

    private fun requestScopeOfficial(clean: List<String>, rootError: String, onResult: (Boolean, String?) -> Unit) {
        val svc = _service.value
        if (svc == null) {
            onResult(false, "$rootError; and the LSPosed service is not bound")
            return
        }
        val done = AtomicBoolean(false)
        val timeout = Runnable {
            if (done.compareAndSet(false, true)) {
                Log.w(TAG, "scope request timed out")
                onResult(false, "no approval received — tap Allow on the Vector dialog, or $rootError")
            }
        }
        mainHandler.postDelayed(timeout, DxProto.SCOPE_TIMEOUT_MS)

        val listener = object : XposedService.OnScopeEventListener {
            override fun onScopeRequestApproved(approved: List<String>) {
                Log.i(TAG, "scope approved: $approved")
                mainHandler.removeCallbacks(timeout)
                if (done.compareAndSet(false, true)) mainHandler.post { onResult(true, null) }
            }

            override fun onScopeRequestFailed(message: String) {
                Log.w(TAG, "scope request failed: $message")
                mainHandler.removeCallbacks(timeout)
                if (done.compareAndSet(false, true)) {
                    mainHandler.post { onResult(false, (message.ifEmpty { "scope request denied" }) + " — or $rootError") }
                }
            }
        }
        try {
            svc.requestScope(clean, listener)
        } catch (t: Throwable) {
            mainHandler.removeCallbacks(timeout)
            if (done.compareAndSet(false, true)) {
                mainHandler.post { onResult(false, (t.message ?: "scope request failed") + " — or $rootError") }
            }
        }
    }

    /** Removes [pkgs] from the module scope. Tries the root CLI first, falls back to the service. Errors are logged. */
    fun removeScope(pkgs: List<String>) {
        val clean = pkgs.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        rootExecutor.execute {
            val root = RootScopeCli.remove(clean)
            if (root.ok) {
                Log.i(TAG, "scope removed via root CLI: $clean")
                return@execute
            }
            val svc = _service.value
            if (svc == null) {
                Log.w(TAG, "removeScope: root CLI unavailable and service not bound")
                return@execute
            }
            try {
                svc.removeScope(clean)
            } catch (t: Throwable) {
                Log.w(TAG, "removeScope failed: ${t.message}")
            }
        }
    }

    /**
     * Hooked processes reported by the framework. Empty when unbound or framework API < 102.
     * Refreshes the internal HookedTarget handle cache used by [hotReload].
     */
    fun runningTargets(): List<TargetInfo> {
        val svc = _service.value ?: return emptyList()
        return try {
            if (svc.apiVersion < XposedService.API_102) {
                targetHandles = emptyMap()
                return emptyList()
            }
            val handles = svc.runningTargets
            targetHandles = handles.associateBy({ it.pid }, { it })
            handles.map { t ->
                TargetInfo(
                    pid = t.pid,
                    uid = t.uid,
                    processName = t.processName ?: "?",
                    versionCode = t.loadedVersionCode,
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "runningTargets failed: ${t.message}")
            emptyList()
        }
    }

    /**
     * Hot-reloads the module generation in every hooked process matching [pid] (all when null).
     * [onResult] is invoked exactly once on the main thread after every requested target reported
     * back, or immediately with an empty list when nothing matches or the service is unbound.
     */
    fun hotReload(pid: Int?, onResult: (List<HotReloadOutcome>) -> Unit) {
        val svc = _service.value
        val infos = runningTargets().filter { pid == null || it.pid == pid }
        if (svc == null || infos.isEmpty()) {
            mainHandler.post { onResult(emptyList()) }
            return
        }
        val handles = targetHandles
        val total = infos.size
        val outcomes = arrayOfNulls<HotReloadOutcome>(total)
        val remaining = AtomicInteger(total)
        val finished = AtomicBoolean(false)

        fun complete() {
            if (!finished.compareAndSet(false, true)) return
            val snapshot = outcomes.filterNotNull()
            mainHandler.post { onResult(snapshot) }
        }

        // Safety net: a framework may never answer; do not hang the caller forever.
        val watchdog = Runnable {
            for (i in 0 until total) {
                if (outcomes[i] == null) {
                    val t = infos[i]
                    outcomes[i] = HotReloadOutcome(t.pid, t.processName, STATUS_FAILED, "hot reload timed out")
                }
            }
            complete()
        }
        mainHandler.postDelayed(watchdog, HOT_RELOAD_TIMEOUT_MS)

        infos.forEachIndexed { index, info ->
            val handle = handles[info.pid]
            if (handle == null) {
                outcomes[index] = HotReloadOutcome(info.pid, info.processName, STATUS_UNSUPPORTED, "no target handle")
                if (remaining.decrementAndGet() == 0) {
                    mainHandler.removeCallbacks(watchdog)
                    complete()
                }
                return@forEachIndexed
            }
            val answered = AtomicBoolean(false)
            fun record(outcome: HotReloadOutcome) {
                if (!answered.compareAndSet(false, true)) return
                outcomes[index] = outcome
                if (remaining.decrementAndGet() == 0) {
                    mainHandler.removeCallbacks(watchdog)
                    complete()
                }
            }
            try {
                svc.hotReloadModule(handle, null) { p, r ->
                    val result: HotReloadResult? = r
                    val status = result?.status()?.name ?: STATUS_FAILED
                    record(
                        HotReloadOutcome(
                            pid = runCatching { p.pid }.getOrDefault(info.pid),
                            processName = runCatching { p.processName }.getOrNull() ?: info.processName,
                            status = status,
                            message = result?.message(),
                        ),
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "hotReloadModule failed for ${info.processName}: ${t.message}")
                record(
                    HotReloadOutcome(
                        pid = info.pid,
                        processName = info.processName,
                        status = if (t is UnsupportedOperationException) STATUS_UNSUPPORTED else STATUS_FAILED,
                        message = t.message,
                    ),
                )
            }
        }
    }

    private fun decodeProps(props: Long): List<String> {
        val list = mutableListOf<String>()
        if (props and XposedService.PROP_CAP_SYSTEM != 0L) list += "PROP_CAP_SYSTEM"
        if (props and XposedService.PROP_CAP_REMOTE != 0L) list += "PROP_CAP_REMOTE"
        if (props and XposedService.PROP_RT_API_PROTECTION != 0L) list += "PROP_RT_API_PROTECTION"
        return list
    }
}
