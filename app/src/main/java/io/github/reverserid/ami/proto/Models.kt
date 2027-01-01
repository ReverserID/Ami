package io.github.reverserid.ami.proto

import org.json.JSONArray
import org.json.JSONObject

/** One event emitted by a hook engine. Parsed form of the dx_evt ring entries. */
data class DxEvent(
    val ts: Long,
    val pid: Int,
    val process: String,
    val type: String,
    val hookId: String?,
    val msg: String?,
    /** Full raw JSON of the event, for detail views. */
    val raw: String,
) {
    companion object {
        fun fromJson(o: JSONObject): DxEvent = DxEvent(
            ts = o.optLong("ts"),
            pid = o.optInt("pid"),
            process = o.optString("process", "?"),
            type = o.optString("type", DxProto.EVT_SYSTEM),
            hookId = o.optNullableString("hookId"),
            msg = o.optNullableString("msg"),
            raw = o.toString(),
        )
    }
}

/** Engine registration parsed from dx_reg. */
data class EngineReg(
    val pid: Int,
    val process: String,
    val packageName: String,
    val ts: Long,
    val api: Int,
    val framework: String,
    val frameworkVersion: String,
    val moduleVersion: String,
) {
    fun isStale(now: Long = System.currentTimeMillis()): Boolean = now - ts > DxProto.REG_STALE_MS

    fun toJson(): JSONObject = JSONObject()
        .put("pid", pid)
        .put("process", process)
        .put("package", packageName)
        .put("ts", ts)
        .put("api", api)
        .put("framework", framework)
        .put("frameworkVersion", frameworkVersion)
        .put("moduleVersion", moduleVersion)

    companion object {
        fun fromJson(o: JSONObject): EngineReg = EngineReg(
            pid = o.optInt("pid"),
            process = o.optString("process", "?"),
            packageName = o.optString("package", "?"),
            ts = o.optLong("ts"),
            api = o.optInt("api"),
            framework = o.optString("framework", "?"),
            frameworkVersion = o.optString("frameworkVersion", "?"),
            moduleVersion = o.optString("moduleVersion", "?"),
        )
    }
}

/** LSPosed-reported running target (service side). */
data class TargetInfo(
    val pid: Int,
    val uid: Int,
    val processName: String,
    val versionCode: Long,
)

/** Outcome of one hot-reload request. */
data class HotReloadOutcome(
    val pid: Int,
    val processName: String,
    val status: String,
    val message: String?,
)

/** Framework details from XposedService. */
data class FrameworkInfo(
    val name: String,
    val version: String,
    val versionCode: Long,
    val api: Int,
    val props: List<String>,
)

/** Snapshot of the embedded bridge server state. */
data class BridgeState(
    val running: Boolean = false,
    val port: Int = DxProto.DEFAULT_PORT,
    val tokenEnabled: Boolean = true,
    val token: String? = null,
    val bindAll: Boolean = false,
    val hostAddress: String? = null,
    val lastError: String? = null,
)

/** Null when key missing or JSON null; otherwise the string value (may be empty). */
fun JSONObject.optNullableString(key: String): String? =
    if (has(key) && !isNull(key)) optString(key) else null

fun JSONArray.toStringList(): List<String> =
    (0 until length()).map { optString(it) }
