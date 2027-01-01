package io.github.reverserid.ami.module.engine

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
}
