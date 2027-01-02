package io.github.reverserid.ami.module

import android.util.Log
import io.github.reverserid.ami.module.engine.HookEngine
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/**
 * Single Xposed entry class (required for API 102 hot reload; see `java_init.list`).
 * One instance is created per module generation per process; all engine state lives in
 * [HookEngine], which is (re)created for each generation and handed over across hot reloads.
 *
 * Every callback is exception-safe: this code runs inside arbitrary app processes and must
 * never crash the host app.
 */
class AmiModule : XposedModule() {

    @Volatile
    private var engine: HookEngine? = null

    init {
        ACTIVE = this
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        try {
            val eng = HookEngine(this, param.processName)
            engine = eng
            eng.start()
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "engine start failed in ${param.processName}", t)
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        try {
            val eng = engine ?: HookEngine(this, null).also {
                engine = it
                it.start()
            }
            eng.onPackageReady(param.packageName, param.classLoader, param.isFirstPackage)
            // Boot native-hook bridge on first package — safe to call repeatedly.
            runCatching { NativeHookBridge.loadOnce() }
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "onPackageReady failed for ${param.packageName}", t)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val eng = engine ?: return true
        return try {
            eng.prepareHotReload(param)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "onHotReloading failed", t)
            false
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        try {
            val eng = HookEngine(this, param.processName)
            engine = eng
            eng.restoreAfterHotReload(param)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "onHotReloaded failed in ${param.processName}", t)
        }
    }

    companion object {
        const val TAG = "DynamicXposed"

        /** Snapshot of the active module, used by [NativeHookBridge] to route hits. */
        @JvmStatic @Volatile
        var ACTIVE: AmiModule? = null

        fun activeEngine(): HookEngine? = ACTIVE?.engine
    }
}
