package io.github.reverserid.ami.app.bridge

import io.github.reverserid.ami.proto.EngineReg
import io.github.reverserid.ami.proto.optNullableString
import org.json.JSONObject

/**
 * Target matching and command envelope helpers for the app -> engine command path.
 *
 * Mirrors PROTOCOL.md §2.3:
 *  - `{"pid": N}`           -> engine pid == N
 *  - `{"process": "name"}`  -> engine process == name
 *  - `{"process": "*"}`     -> every live engine
 *  - `{"package": "pkg"}`   -> engine loaded package == pkg
 * Multiple keys are ANDed. A target without any of these keys matches every live engine
 * (same fallback the engine-side matcher uses).
 */
internal object CommandRouter {

    /** True when [reg] (a registration) satisfies [target]. */
    fun matches(reg: EngineReg, target: JSONObject?): Boolean {
        if (target == null) return true
        val pid = target.optInt("pid", Int.MIN_VALUE)
        if (pid != Int.MIN_VALUE && pid != reg.pid) return false
        val process = target.optNullableString("process")
        if (!process.isNullOrEmpty() && process != "*" && process != reg.process) return false
        val pkg = target.optNullableString("package")
        if (!pkg.isNullOrEmpty() && pkg != reg.packageName) return false
        return true
    }

    /** Registrations (caller supplies the non-stale ones) that [target] addresses. */
    fun matchingEngines(regs: List<EngineReg>, target: JSONObject?): List<EngineReg> =
        regs.filter { matches(it, target) }

    /**
     * Normalizes a caller-supplied target into the §2.3 JSON form. Shorthands are accepted so
     * both UI and HTTP callers can be lenient:
     *  - absent / null           -> `{"process":"*"}`
     *  - number                  -> `{"pid":N}`
     *  - "all" / "*"             -> `{"process":"*"}`
     *  - digits string           -> `{"pid":N}`
     *  - other string            -> `{"process":"<s>"}`
     *  - JSONObject              -> as is (empty object -> `{"process":"*"}`)
     */
    fun normalizeTarget(raw: Any?): JSONObject = when (raw) {
        null, JSONObject.NULL -> JSONObject().put("process", "*")
        is JSONObject -> if (raw.length() == 0) JSONObject().put("process", "*") else raw
        is Number -> JSONObject().put("pid", raw.toInt())
        is String -> when {
            raw.isBlank() || raw == "*" || raw.equals("all", ignoreCase = true) ->
                JSONObject().put("process", "*")
            raw.all { it.isDigit() } ->
                raw.toIntOrNull()?.let { JSONObject().put("pid", it) } ?: JSONObject().put("process", raw)
            else -> JSONObject().put("process", raw)
        }
        else -> JSONObject().put("process", "*")
    }

    /**
     * Builds the §2.1 command envelope (both transports): `{id, seq, ts, target, cmd, ...extra}`.
     * Extra fields are copied in but never overwrite `id`, `seq`, `ts`, `target` or `cmd`.
     * `seq` is inside the JSON body (v1.1) so prefs and provider delivery stay uniform.
     */
    fun buildEnvelope(
        id: String,
        seq: Long,
        now: Long,
        target: JSONObject,
        cmd: String,
        extra: JSONObject?,
    ): JSONObject {
        val o = JSONObject()
        if (extra != null) {
            val keys = extra.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k == "id" || k == "seq" || k == "ts" || k == "target" || k == "cmd") continue
                o.put(k, extra.get(k))
            }
        }
        o.put("id", id)
        o.put("seq", seq)
        o.put("ts", now)
        o.put("target", target)
        o.put("cmd", cmd)
        return o
    }

    /** Error result shaped like an engine result (§2.4) for app-side failures. */
    fun errorResult(cmdId: String?, message: String): JSONObject = JSONObject()
        .put("id", cmdId ?: JSONObject.NULL)
        .put("ts", System.currentTimeMillis())
        .put("pid", -1)
        .put("ok", false)
        .put("data", JSONObject.NULL)
        .put("error", message)
}
