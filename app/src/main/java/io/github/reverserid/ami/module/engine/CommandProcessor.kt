package io.github.reverserid.ami.module.engine

import io.github.reverserid.ami.module.NativeHookBridge
import io.github.reverserid.ami.proto.DxProto
import org.json.JSONArray
import org.json.JSONObject

/**
 * Executes one command envelope (PROTOCOL.md §2.4) and returns the result `data` object.
 * Throws [CommandException] for expected failures; the engine wraps everything (including
 * unexpected throwables) into the §2.4 result envelope.
 */
class CommandProcessor(private val engine: HookEngine) {

    fun execute(cmd: JSONObject): JSONObject {
        return when (val name = cmd.optString("cmd")) {
            DxProto.CMD_PING, DxProto.CMD_STATUS -> engine.statusData()
            DxProto.CMD_HOOK -> hook(cmd)
            DxProto.CMD_UNHOOK -> unhook(cmd)
            DxProto.CMD_UNHOOK_ALL -> unhookAll()
            DxProto.CMD_LIST_HOOKS -> listHooks()
            DxProto.CMD_EVAL -> DexEvaluator.eval(engine, cmd)
            DxProto.CMD_LOAD_JS -> loadJs(cmd)
            "native_hook" -> nativeHook(cmd)
            "native_unhook" -> nativeUnhook(cmd)
            "native_hooks" -> nativeHooks()
            "native_libs" -> nativeLibs()
            "native_symbols" -> nativeSymbols(cmd)
            "native_read" -> nativeRead(cmd)
            else -> throw CommandException("unknown cmd: '$name'")
        }
    }

    private fun hook(cmd: JSONObject): JSONObject {
        val spec = cmd.optJSONObject("spec") ?: throw CommandException("hook: missing spec")
        return engine.installHook(spec)
    }

    private fun unhook(cmd: JSONObject): JSONObject {
        val hookId = cmd.optString("hookId")
        if (hookId.isEmpty()) throw CommandException("unhook: missing hookId")
        return JSONObject().put("removed", JSONArray(engine.unhook(hookId)))
    }

    private fun unhookAll(): JSONObject =
        JSONObject().put("removed", JSONArray(engine.unhookAll()))

    private fun listHooks(): JSONObject =
        JSONObject().put("hooks", JSONArray(engine.hookSummaries()))

    private fun loadJs(cmd: JSONObject): JSONObject {
        val source = cmd.optString("source")
        if (source.isEmpty()) throw CommandException("load_js: missing source")
        val prefix = cmd.optString("prefix", "")
        return engine.loadJsScript(source, prefix)
    }

    private fun nativeHook(cmd: JSONObject): JSONObject {
        val lib = cmd.optString("lib").ifEmpty { throw CommandException("native_hook: missing lib") }
        val symbol = cmd.optString("symbol").ifEmpty { throw CommandException("native_hook: missing symbol") }
        val hookId = cmd.optString("hookId").ifEmpty { "native_${lib}_${symbol}" }
        val logArgs = cmd.optBoolean("logArgs", true)
        NativeHookBridge.loadOnce()
        if (!NativeHookBridge.ready()) {
            throw CommandException("native bridge not ready: ${NativeHookBridge.lastLoadError() ?: "lib not loaded yet"}")
        }
        val slot = NativeHookBridge.installHook(lib, symbol, hookId, logArgs)
        return JSONObject()
            .put("slot", slot)
            .put("lib", lib)
            .put("symbol", symbol)
            .put("hookId", hookId)
            .put("installed", slot >= 0)
    }

    private fun nativeUnhook(cmd: JSONObject): JSONObject {
        val slot = cmd.optInt("slot", -1)
        if (slot < 0) throw CommandException("native_unhook: missing 'slot'")
        val ok = NativeHookBridge.uninstallHook(slot)
        return JSONObject().put("removed", ok).put("slot", slot)
    }

    private fun nativeHooks(): JSONObject {
        return JSONObject().put("hooks", NativeHookBridge.listHooks())
    }

    private fun nativeLibs(): JSONObject {
        NativeHookBridge.loadOnce()
        return try { JSONObject().put("libs", org.json.JSONArray(NativeHookBridge.libs())) }
        catch (_: Throwable) { JSONObject().put("libs", org.json.JSONArray()) }
    }

    private fun nativeSymbols(cmd: JSONObject): JSONObject {
        val lib = cmd.optString("lib").ifEmpty { throw CommandException("native_symbols: missing lib") }
        val needle = cmd.optString("needle", "")
        val limit = cmd.optInt("limit", 1000)
        NativeHookBridge.loadOnce()
        val raw = NativeHookBridge.symbols(lib, needle, limit)
        return try { JSONObject(raw) } catch (_: Throwable) { JSONObject().put("raw", raw) }
    }

    private fun nativeRead(cmd: JSONObject): JSONObject {
        val addr = cmd.optLong("addr", 0L)
        if (addr == 0L) throw CommandException("native_read: missing addr (long)")
        val len = cmd.optInt("len", 256)
        NativeHookBridge.loadOnce()
        val raw = NativeHookBridge.read(addr, len)
        return try { JSONObject(raw) } catch (_: Throwable) { JSONObject().put("raw", raw) }
    }
}
