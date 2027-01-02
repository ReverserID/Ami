package io.github.reverserid.ami.module

import android.util.Log
import io.github.reverserid.ami.module.AmiModule
import org.json.JSONArray
import org.json.JSONObject

/**
 * JNI bridge to `libami_native.so`.
 *
 * Usage flow in each target process:
 *   1. [AmiModule] calls [loadOnce] from `onPackageLoaded`.
 *      - `System.loadLibrary("ami_native")` loads the .so.
 *      - LSPosed's native-hook bridge calls `native_init(entries)` automatically
 *        because `assets/native_init` lists our library.
 *      - After load, we call [init] to cache the onHit callback MID on the native side.
 *   2. Host MCP calls [install] with a library suffix + symbol → slot index (or -1).
 *   3. Every time the hook fires, native code posts [onHit] to us with 4 args + ret.
 *      We emit a `hook_hit` event via the same [EventRing] the Java hooks use.
 */
object NativeHookBridge {

    private const val TAG = "AmiNative"
    private const val LIB = "ami_native"

    @Volatile private var loaded = false
    @Volatile private var loadError: String? = null

    // slot → (hookId, lib, symbol)
    private data class SlotInfo(val hookId: String, val lib: String, val symbol: String)
    private val slots = HashMap<Int, SlotInfo>()

    /** Load the native library once per process and init the native-side callback cache. */
    @Synchronized
    fun loadOnce(): Boolean {
        if (loaded) return true
        try {
            System.loadLibrary(LIB)
            init()
            loaded = true
            Log.i(TAG, "lib$LIB.so loaded")
        } catch (t: Throwable) {
            loadError = t.toString()
            Log.w(TAG, "native library load failed: ${t.message}")
            return false
        }
        return loaded
    }

    /** true once the native library is loaded AND `native_init` fired. */
    fun ready(): Boolean = loaded

    fun lastLoadError(): String? = loadError

    /**
     * Install a native hook.
     *
     * @param libSuffix  library name / path suffix, e.g. `"libnative.so"`, `"libc.so"`.
     *                   Resolution order: libraries seen via the `on_library_loaded`
     *                   callback (suffix match), then fall through to `RTLD_DEFAULT`.
     * @param symbol     exported C symbol, e.g. `"fopen"`, `"open"`, `"connect"`.
     * @param hookId     stable id; re-installing with the same id is a no-op.
     * @param logArgs    true → each hit emits a hook_hit event with first 4 args + return.
     * @return slot index (0..63) on success, -1 on failure.
     */
    fun installHook(libSuffix: String, symbol: String, hookId: String, logArgs: Boolean): Int {
        if (!loadOnce()) return -1
        val slot = install(libSuffix, symbol, hookId, logArgs)
        if (slot >= 0) {
            synchronized(slots) { slots[slot] = SlotInfo(hookId, libSuffix, symbol) }
        }
        return slot
    }

    /** Remove a hook by slot index. Returns true on success. */
    fun uninstallHook(slot: Int): Boolean {
        if (!loaded) return false
        val ok = uninstall(slot)
        if (ok) synchronized(slots) { slots.remove(slot) }
        return ok
    }

    /** Return the active hooks as a JSONArray of `{slot, lib, symbol, hook_id}`. */
    fun listHooks(): JSONArray {
        if (!loaded) return JSONArray()
        return try { JSONArray(list()) } catch (_: Throwable) { JSONArray() }
    }

    // ---------------------------------------------------------------------- invoked from native

    /**
     * Called from the slot_fn trampoline on every hit. Posts a `hook_hit` event
     * to the engine's event ring so it flows out via `dx_events` like Java hooks.
     */
    @JvmStatic
    fun onHit(slot: Int, a: Long, b: Long, c: Long, d: Long, ret: Long) {
        val info = synchronized(slots) { slots[slot] } ?: return
        val engine = AmiModule.activeEngine() ?: return
        if (!engine.eventRingPub().tryAcquirePermit()) return
        try {
            val event = JSONObject()
                .put("type", "hook_hit")
                .put("hookId", info.hookId)
                .put("native", true)
                .put("slot", slot)
                .put("lib", info.lib)
                .put("symbol", info.symbol)
                .put("args", JSONArray().apply {
                    put("0x${java.lang.Long.toHexString(a)}")
                    put("0x${java.lang.Long.toHexString(b)}")
                    put("0x${java.lang.Long.toHexString(c)}")
                    put("0x${java.lang.Long.toHexString(d)}")
                })
                .put("result", "0x${java.lang.Long.toHexString(ret)}")
                .put("ts", System.currentTimeMillis())
            engine.eventRingPub().offer(event)
        } catch (_: Throwable) {
            // never propagate back into native — would crash the trampoline.
        }
    }

    // ---------------------------------------------------------------------- JNI

    @JvmStatic private external fun init()
    @JvmStatic private external fun install(libSuffix: String, symbol: String, hookId: String, logArgs: Boolean): Int
    @JvmStatic private external fun uninstall(slot: Int): Boolean
    @JvmStatic private external fun list(): String

    @JvmStatic private external fun listLibs(): String
    @JvmStatic private external fun listSymbols(libSuffix: String, needle: String, limit: Int): String
    @JvmStatic private external fun readMem(addr: Long, len: Int): String

    /** JSON array of every loaded `.so` in this process. */
    fun libs(): String {
        if (!loadOnce()) return "[]"
        return listLibs()
    }

    /** JSON object with exported symbols of `libSuffix` matching `needle`. */
    fun symbols(libSuffix: String, needle: String, limit: Int): String {
        if (!loadOnce()) return "{\"error\":\"native not loaded\"}"
        return listSymbols(libSuffix, needle, limit)
    }

    /** JSON object with `hex` + `as_string` for `len` bytes at `addr`. */
    fun read(addr: Long, len: Int): String {
        if (!loadOnce()) return "{\"error\":\"native not loaded\"}"
        return readMem(addr, len)
    }
}
