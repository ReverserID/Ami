package io.github.reverserid.ami.app.bridge

import android.util.Base64
import io.github.reverserid.ami.app.service.XposedRepo
import io.github.reverserid.ami.proto.DxEvent
import io.github.reverserid.ami.proto.DxProto
import io.github.reverserid.ami.proto.HotReloadOutcome
import io.github.reverserid.ami.proto.optNullableString
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/**
 * HTTP API of the bridge (PROTOCOL.md §5). One entry point: [handle].
 *
 * Auth: GET /ping is open; every other endpoint requires `X-DX-Token` when the token is
 * enabled (constant-time compare). Status codes follow §5: 200 ok, 400 bad request,
 * 401 unauthorized, 503 when the xposed service is required but unbound.
 * Command fan-out goes through [BridgeController.sendCommand]/[BridgeController.sendEval];
 * registrations and events are read from the in-memory state fed by DxStateProvider (§2.2).
 */
internal object BridgeApi {
    private const val ERR_NOT_BOUND = "xposed service not bound"
    private const val ERR_UNAUTH = "unauthorized"
    private const val MAX_TIMEOUT_MS = 120_000L

    fun handle(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val path = req.path
        // /ping is the only unauthenticated endpoint.
        if (path == "/ping") {
            return if (req.method == "GET") ping() else methodNotAllowed()
        }
        val state = BridgeController.state.value
        if (state.tokenEnabled) {
            val presented = req.header("x-dx-token")
            val expected = state.token
            if (expected.isNullOrEmpty() || presented == null || !constantTimeEquals(presented, expected)) {
                return HttpBridgeServer.Response.error(401, ERR_UNAUTH)
            }
        }
        return when (path) {
            "/status" -> if (req.method == "GET") status() else methodNotAllowed()
            "/targets" -> if (req.method == "GET") targets() else methodNotAllowed()
            "/cmd" -> if (req.method == "POST") cmd(req) else methodNotAllowed()
            "/hook" -> if (req.method == "POST") hook(req) else methodNotAllowed()
            "/unhook" -> if (req.method == "POST") unhook(req) else methodNotAllowed()
            "/hooks" -> if (req.method == "GET") hooks(req) else methodNotAllowed()
            "/eval" -> if (req.method == "POST") eval(req) else methodNotAllowed()
            "/loadjs" -> if (req.method == "POST") loadJs(req) else methodNotAllowed()
            "/events" -> when (req.method) {
                "GET" -> events(req)
                "DELETE" -> deleteEvents()
                else -> methodNotAllowed()
            }
            "/scope" -> if (req.method == "POST") scope(req) else methodNotAllowed()
            "/hotreload" -> if (req.method == "POST") hotReload(req) else methodNotAllowed()
            "/logcat" -> if (req.method == "GET") logcat(req) else methodNotAllowed()
            else -> HttpBridgeServer.Response.error(404, "not found: $path")
        }
    }

    // ---------------------------------------------------------------- endpoints

    private fun ping(): HttpBridgeServer.Response =
        ok(
            JSONObject()
                .put("pong", true)
                .put("app", "DynamicXposed")
                .put("version", DxProto.VERSION),
        )

    private fun status(): HttpBridgeServer.Response {
        val state = BridgeController.state.value
        val bound = XposedRepo.service.value != null
        val fwInfo = XposedRepo.frameworkInfo()
        val framework: Any = if (fwInfo == null) {
            JSONObject.NULL
        } else {
            JSONObject()
                .put("name", fwInfo.name)
                .put("version", fwInfo.version)
                .put("versionCode", fwInfo.versionCode)
                .put("api", fwInfo.api)
                .put("props", JSONArray(fwInfo.props))
        }
        val engines = JSONArray()
        BridgeController.engines.value.forEach { engines.put(it.toJson()) }
        return ok(
            JSONObject()
                .put("serviceBound", bound)
                .put("framework", framework)
                .put("scope", JSONArray(XposedRepo.currentScope()))
                .put(
                    "bridge",
                    JSONObject()
                        .put("port", state.port)
                        .put("tokenEnabled", state.tokenEnabled)
                        .put("bindAll", state.bindAll)
                        .put("host", state.hostAddress ?: "127.0.0.1"),
                )
                .put("engines", engines),
        )
    }

    private fun targets(): HttpBridgeServer.Response {
        val lspd = JSONArray()
        XposedRepo.runningTargets().forEach { t ->
            lspd.put(
                JSONObject()
                    .put("pid", t.pid)
                    .put("uid", t.uid)
                    .put("processName", t.processName)
                    .put("versionCode", t.versionCode),
            )
        }
        val engines = JSONArray()
        BridgeController.engineEntries().forEach { (reg, alive) ->
            engines.put(reg.toJson().put("alive", alive))
        }
        return ok(JSONObject().put("lspd", lspd).put("engines", engines))
    }

    private fun cmd(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val body = req.bodyJson() ?: return badRequest("invalid JSON body")
        val cmdName = body.optNullableString("cmd")
        if (cmdName.isNullOrEmpty()) return badRequest("missing cmd")
        val target = CommandRouter.normalizeTarget(body.opt("target"))
        val timeout = timeoutOf(body, req, DxProto.CMD_TIMEOUT_MS)
        val extra = JSONObject()
        val keys = body.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "target" || k == "cmd" || k == "timeoutMs") continue
            extra.put(k, body.get(k))
        }
        BridgeController.addSystemEvent("cmd $cmdName -> $target")
        val results = awaitCommand(target, cmdName, extra, timeout)
        return ok(JSONObject().put("results", JSONArray(results)))
    }

    private fun hook(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val body = req.bodyJson() ?: return badRequest("invalid JSON body")
        val spec = body.optJSONObject("spec") ?: return badRequest("missing spec")
        val cls = spec.optNullableString("class")
        if (cls.isNullOrEmpty()) return badRequest("spec.class required")
        val target = CommandRouter.normalizeTarget(body.opt("target"))
        val timeout = timeoutOf(body, req, DxProto.CMD_TIMEOUT_MS)
        val desc = buildString {
            append("cmd hook -> ").append(target).append(' ')
            append(cls)
            val kind = spec.optNullableString("kind") ?: DxProto.KIND_METHOD
            append(if (kind == DxProto.KIND_CTOR) ".<init>" else "." + (spec.optNullableString("method") ?: ""))
            append(" (").append(spec.optNullableString("action") ?: DxProto.ACTION_LOG).append(')')
            val id = spec.optNullableString("id")
            if (!id.isNullOrEmpty()) append(" id=").append(id)
        }
        BridgeController.addSystemEvent(desc)
        val extra = JSONObject().put("spec", spec)
        val results = awaitCommand(target, DxProto.CMD_HOOK, extra, timeout)
        return ok(JSONObject().put("results", JSONArray(results)))
    }

    private fun unhook(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val body = req.bodyJson() ?: return badRequest("invalid JSON body")
        val hookId = body.optNullableString("hookId")
        if (hookId.isNullOrEmpty()) return badRequest("missing hookId")
        val target = CommandRouter.normalizeTarget(body.opt("target"))
        val timeout = timeoutOf(body, req, DxProto.CMD_TIMEOUT_MS)
        BridgeController.addSystemEvent("cmd unhook -> $target $hookId")
        val extra = JSONObject().put("hookId", hookId)
        val results = awaitCommand(target, DxProto.CMD_UNHOOK, extra, timeout)
        return ok(JSONObject().put("results", JSONArray(results)))
    }

    private fun hooks(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val target = targetFromQuery(req) ?: return badRequest("invalid target")
        val timeout = timeoutOf(null, req, DxProto.CMD_TIMEOUT_MS)
        val results = awaitCommand(target, DxProto.CMD_LIST_HOOKS, JSONObject(), timeout)
        return ok(JSONObject().put("results", JSONArray(results)))
    }

    private fun eval(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val body = req.bodyJson() ?: return badRequest("invalid JSON body")
        val dexBase64 = body.optNullableString("dexBase64")
        if (dexBase64.isNullOrEmpty()) return badRequest("missing dexBase64")
        val dexBytes = try {
            Base64.decode(dexBase64, Base64.DEFAULT)
        } catch (t: Throwable) {
            return badRequest("invalid dexBase64")
        }
        if (dexBytes.isEmpty()) return badRequest("empty dex payload")
        val className = body.optNullableString("className")?.ifEmpty { null } ?: "DxPayload"
        val method = body.optNullableString("method")?.ifEmpty { null } ?: "run"
        val argsJson = when (val raw = body.opt("argsJson")) {
            null, JSONObject.NULL -> "[]"
            is JSONArray -> raw.toString()
            else -> raw.toString()
        }
        val target = CommandRouter.normalizeTarget(body.opt("target"))
        val timeout = timeoutOf(body, req, DxProto.EVAL_TIMEOUT_MS)
        BridgeController.addSystemEvent("cmd eval -> $target $className#$method (${dexBytes.size} bytes)")
        val results = awaitEval(target, dexBytes, className, method, argsJson, timeout)
        return ok(JSONObject().put("results", JSONArray(results)))
    }

    private fun loadJs(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val body = req.bodyJson() ?: return badRequest("invalid JSON body")
        val source = body.optNullableString("source")
        if (source.isNullOrEmpty()) return badRequest("missing source")
        val prefix = body.optNullableString("prefix") ?: ""
        val target = CommandRouter.normalizeTarget(body.opt("target"))
        val timeout = timeoutOf(body, req, DxProto.EVAL_TIMEOUT_MS)
        BridgeController.addSystemEvent("cmd load_js -> $target (${source.length} chars prefix='$prefix')")
        val extra = JSONObject().put("source", source).put("prefix", prefix)
        val results = awaitCommand(target, DxProto.CMD_LOAD_JS, extra, timeout)
        return ok(JSONObject().put("results", JSONArray(results)))
    }

    private fun events(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val since = req.queryParam("since")?.toLongOrNull() ?: 0L
        val limit = (req.queryParam("limit")?.toIntOrNull() ?: 100).coerceIn(1, DxProto.MAX_EVENTS)
        val snapshot = BridgeController.events.value
        val filtered = if (since > 0) snapshot.filter { it.ts > since } else snapshot
        val page = if (filtered.size > limit) filtered.takeLast(limit) else filtered
        val arr = JSONArray()
        page.forEach { arr.put(eventJson(it)) }
        return ok(JSONObject().put("events", arr).put("now", System.currentTimeMillis()))
    }

    private fun deleteEvents(): HttpBridgeServer.Response {
        BridgeController.clearEvents()
        return ok(JSONObject().put("cleared", true))
    }

    private fun scope(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        if (XposedRepo.service.value == null) return HttpBridgeServer.Response.error(503, ERR_NOT_BOUND)
        val body = req.bodyJson() ?: JSONObject()
        val add = stringList(body.optJSONArray("add"))
        val remove = stringList(body.optJSONArray("remove"))
        if (add.isNotEmpty()) {
            val latch = CountDownLatch(1)
            val approved = AtomicReference(false)
            XposedRepo.addScope(add) { okResult, _ ->
                approved.set(okResult)
                latch.countDown()
            }
            // XposedRepo guards the callback with SCOPE_TIMEOUT_MS; wait slightly longer.
            val completed = latch.await(DxProto.SCOPE_TIMEOUT_MS + 2_000L, TimeUnit.MILLISECONDS)
            if (!completed || !approved.get()) {
                BridgeController.addSystemEvent("scope add not approved: ${add.joinToString(",")}")
                return ok(
                    JSONObject()
                        .put("ok", false)
                        .put("error", "scope request not approved/timeout"),
                )
            }
            BridgeController.addSystemEvent("scope approved: ${add.joinToString(",")}")
        }
        if (remove.isNotEmpty()) {
            XposedRepo.removeScope(remove)
            BridgeController.addSystemEvent("scope removed: ${remove.joinToString(",")}")
        }
        return ok(JSONObject().put("ok", true).put("scope", JSONArray(XposedRepo.currentScope())))
    }

    private fun hotReload(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        if (XposedRepo.service.value == null) return HttpBridgeServer.Response.error(503, ERR_NOT_BOUND)
        val body = req.bodyJson() ?: JSONObject()
        val pid: Int? = when {
            body.has("pid") && !body.isNull("pid") -> body.optInt("pid")
            req.queryParam("pid") != null -> req.queryParam("pid")?.toIntOrNull()
            else -> null
        }
        val latch = CountDownLatch(1)
        val outcomes = AtomicReference<List<HotReloadOutcome>>(emptyList())
        XposedRepo.hotReload(pid) { list ->
            outcomes.set(list)
            latch.countDown()
        }
        // XposedRepo has its own 15 s watchdog on top of framework answers; wait a bit longer.
        if (!latch.await(20_000L, TimeUnit.MILLISECONDS)) {
            return ok(JSONObject().put("results", JSONArray()))
        }
        val arr = JSONArray()
        outcomes.get().forEach { o ->
            arr.put(
                JSONObject()
                    .put("pid", o.pid)
                    .put("processName", o.processName)
                    .put("status", o.status)
                    .put("message", o.message ?: JSONObject.NULL),
            )
        }
        BridgeController.addSystemEvent("hotreload pid=${pid ?: "all"}: ${arr.length()} result(s)")
        return ok(JSONObject().put("results", arr))
    }

    private fun logcat(req: HttpBridgeServer.Request): HttpBridgeServer.Response {
        val lines = (req.queryParam("lines")?.toIntOrNull() ?: 200).coerceIn(1, DxProto.MAX_EVENTS)
        val logs = BridgeController.events.value.filter { it.type == DxProto.EVT_LOG }
        val page = if (logs.size > lines) logs.takeLast(lines) else logs
        val arr = JSONArray()
        page.forEach { e -> arr.put("${e.ts} ${e.pid}/${e.process}: ${e.msg ?: ""}") }
        return ok(JSONObject().put("lines", arr))
    }

    // ---------------------------------------------------------------- helpers

    /** Blocks this HTTP worker thread until the command fan-out completed or timed out. */
    private fun awaitCommand(target: JSONObject, cmd: String, extra: JSONObject, timeoutMs: Long): List<JSONObject> {
        val latch = CountDownLatch(1)
        val results = AtomicReference<List<JSONObject>>(emptyList())
        BridgeController.sendCommand(target, cmd, extra, timeoutMs) { list ->
            results.set(list)
            latch.countDown()
        }
        // sendCommand honours timeoutMs; wait slightly longer as a hard stop.
        latch.await(timeoutMs + 3_000L, TimeUnit.MILLISECONDS)
        return results.get()
    }

    private fun awaitEval(
        target: JSONObject,
        dexBytes: ByteArray,
        className: String,
        method: String,
        argsJson: String,
        timeoutMs: Long,
    ): List<JSONObject> {
        val latch = CountDownLatch(1)
        val results = AtomicReference<List<JSONObject>>(emptyList())
        BridgeController.sendEval(target, dexBytes, className, method, argsJson, timeoutMs) { list ->
            results.set(list)
            latch.countDown()
        }
        latch.await(timeoutMs + 3_000L, TimeUnit.MILLISECONDS)
        return results.get()
    }

    /** Builds the target for GET /hooks from ?pid / ?process / ?package / ?target (JSON). */
    private fun targetFromQuery(req: HttpBridgeServer.Request): JSONObject? {
        val raw = req.queryParam("target")
        if (!raw.isNullOrEmpty()) {
            return try {
                CommandRouter.normalizeTarget(JSONObject(raw))
            } catch (t: Throwable) {
                null
            }
        }
        val pid = req.queryParam("pid")?.toIntOrNull()
        if (pid != null) return JSONObject().put("pid", pid)
        val process = req.queryParam("process")
        if (!process.isNullOrEmpty()) return CommandRouter.normalizeTarget(process)
        val pkg = req.queryParam("package")
        if (!pkg.isNullOrEmpty()) return JSONObject().put("package", pkg)
        return JSONObject().put("process", "*")
    }

    private fun timeoutOf(body: JSONObject?, req: HttpBridgeServer.Request, default: Long): Long {
        val fromBody = body?.optLong("timeoutMs", -1L) ?: -1L
        val fromQuery = req.queryParam("timeoutMs")?.toLongOrNull() ?: -1L
        val chosen = when {
            fromBody > 0 -> fromBody
            fromQuery > 0 -> fromQuery
            else -> default
        }
        return chosen.coerceIn(500L, MAX_TIMEOUT_MS)
    }

    private fun eventJson(e: DxEvent): JSONObject = try {
        JSONObject(e.raw)
    } catch (t: Throwable) {
        JSONObject()
            .put("ts", e.ts)
            .put("pid", e.pid)
            .put("process", e.process)
            .put("type", e.type)
            .put("hookId", e.hookId ?: JSONObject.NULL)
            .put("msg", e.msg ?: JSONObject.NULL)
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val s = arr.optString(i).trim()
            s.ifEmpty { null }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun ok(body: JSONObject): HttpBridgeServer.Response = HttpBridgeServer.Response.json(200, body)

    private fun badRequest(message: String): HttpBridgeServer.Response =
        HttpBridgeServer.Response.error(400, message)

    private fun methodNotAllowed(): HttpBridgeServer.Response =
        HttpBridgeServer.Response.error(405, "method not allowed")
}
