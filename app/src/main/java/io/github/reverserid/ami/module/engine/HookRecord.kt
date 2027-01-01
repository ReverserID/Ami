package io.github.reverserid.ami.module.engine

import io.github.reverserid.ami.proto.DxProto
import io.github.libxposed.api.XposedInterface
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/** Expected command failure; the message goes into the result's `error` field (§2.4). */
class CommandException(message: String) : Exception(message)

/** Invalid hook spec (§3); reported as a failed `hook` command. */
class HookSpecException(message: String) : Exception(message)

/**
 * Parsed, immutable hook spec (PROTOCOL.md §3). Classloader-neutral: only strings and
 * primitives, so records built from specs survive hot reload via JSON serialization.
 */
class HookSpec(
    val id: String,
    val className: String,
    val methodName: String,
    val kind: String,
    /** Declared parameter type names; null = all overloads. */
    val params: List<String>?,
    val action: String,
    /** Raw JSON literal for the spoofed return value / throw message. */
    val returnJson: String?,
    /** Argument index -> JSON literal (modify_args). */
    val argMods: Map<Int, String>,
    val logArgs: Boolean,
    val logStack: Boolean,
    val logResult: Boolean,
    val once: Boolean,
    /** Optional: require `this.toString()` to contain any of these substrings for spoof/modify_args/throw to fire. */
    val whenThisContains: List<String>,
    /** Optional: require arg at this index's `toString()` to contain any listed substring. Key = arg index. */
    val whenArgContains: Map<Int, List<String>>,
    val priority: Int,
) {
    /** Message for action=throw: unquotes a JSON string literal, otherwise uses the raw text. */
    fun throwMessage(): String {
        val raw = returnJson ?: return "dx throw"
        val parsed = try {
            org.json.JSONArray("[$raw]").opt(0)
        } catch (t: Throwable) {
            null
        }
        return if (parsed is String) parsed else raw
    }

    companion object {
        private val ID_REGEX = Regex(DxProto.HOOK_ID_PATTERN)
        private val ACTIONS = setOf(
            DxProto.ACTION_LOG,
            DxProto.ACTION_SPOOF,
            DxProto.ACTION_MODIFY_ARGS,
            DxProto.ACTION_THROW,
            DxProto.ACTION_COUNT,
            DxProto.ACTION_CALLBACK,
        )

        /** Parses and validates a spec; throws [HookSpecException] with a user-facing message. */
        fun parse(o: JSONObject): HookSpec {
            val id = o.optString("id")
            if (!ID_REGEX.matches(id)) {
                throw HookSpecException("invalid hook id '$id' (allowed: ${DxProto.HOOK_ID_PATTERN})")
            }
            val className = o.optString("class")
            if (className.isEmpty()) throw HookSpecException("spec.class is required")

            val kind = o.optString("kind", DxProto.KIND_METHOD)
            if (kind != DxProto.KIND_METHOD && kind != DxProto.KIND_CTOR) {
                throw HookSpecException("invalid kind '$kind' (expected method|ctor)")
            }
            val methodName = o.optString("method")
            if (kind == DxProto.KIND_METHOD && methodName.isEmpty()) {
                throw HookSpecException("spec.method is required for kind=method")
            }

            val params: List<String>? = if (o.has("params") && !o.isNull("params")) {
                val arr = o.optJSONArray("params")
                    ?: throw HookSpecException("spec.params must be an array of type names")
                (0 until arr.length()).map { i ->
                    arr.opt(i) as? String
                        ?: throw HookSpecException("spec.params[$i] must be a type name string")
                }
            } else {
                null
            }

            val action = o.optString("action", DxProto.ACTION_LOG)
            if (action !in ACTIONS) {
                throw HookSpecException("invalid action '$action' (expected log|spoof|modify_args|throw|count|callback)")
            }
            if (action == DxProto.ACTION_SPOOF && kind == DxProto.KIND_CTOR) {
                throw HookSpecException("spoof on a constructor is not supported")
            }

            val argMods = LinkedHashMap<Int, String>()
            if (o.has("argMods") && !o.isNull("argMods")) {
                val mods = o.optJSONObject("argMods")
                    ?: throw HookSpecException("spec.argMods must be an object")
                val keys = mods.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val index = key.toIntOrNull()
                        ?: throw HookSpecException("argMods key '$key' is not an argument index")
                    val value = mods.opt(key)
                    argMods[index] = when (value) {
                        is String -> value
                        null, JSONObject.NULL -> "null"
                        else -> value.toString()
                    }
                }
            }

            val whenThisContains: List<String> = if (o.has("whenThisContains") && !o.isNull("whenThisContains")) {
                val arr = o.optJSONArray("whenThisContains")
                    ?: throw HookSpecException("spec.whenThisContains must be an array of substrings")
                (0 until arr.length()).map { i ->
                    arr.opt(i) as? String
                        ?: throw HookSpecException("spec.whenThisContains[$i] must be a string")
                }
            } else emptyList()
            val whenArgContains = LinkedHashMap<Int, List<String>>()
            if (o.has("whenArgContains") && !o.isNull("whenArgContains")) {
                val mods = o.optJSONObject("whenArgContains")
                    ?: throw HookSpecException("spec.whenArgContains must be an object")
                val keys = mods.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val index = key.toIntOrNull()
                        ?: throw HookSpecException("whenArgContains key '$key' is not an argument index")
                    val arr = mods.optJSONArray(key)
                        ?: throw HookSpecException("whenArgContains[$key] must be an array of substrings")
                    whenArgContains[index] = (0 until arr.length()).map { i ->
                        arr.opt(i) as? String
                            ?: throw HookSpecException("whenArgContains[$key][$i] must be a string")
                    }
                }
            }

            val defaultLogArgs = action == DxProto.ACTION_LOG
            val priority = if (o.has("priority") && !o.isNull("priority")) {
                o.optInt("priority", XposedInterface.PRIORITY_DEFAULT).coerceIn(0, 100)
            } else {
                XposedInterface.PRIORITY_DEFAULT
            }

            return HookSpec(
                id = id,
                className = className,
                methodName = methodName,
                kind = kind,
                params = params,
                action = action,
                returnJson = if (o.has("returnJson") && !o.isNull("returnJson")) o.optString("returnJson") else null,
                argMods = argMods,
                logArgs = o.optBoolean("logArgs", defaultLogArgs),
                logStack = o.optBoolean("logStack", false),
                logResult = o.optBoolean("logResult", true),
                once = o.optBoolean("once", false),
                whenThisContains = whenThisContains,
                whenArgContains = whenArgContains,
                priority = priority,
            )
        }
    }
}

/**
 * A hook installed in this process: the spec, its original JSON (classloader-neutral, used
 * for hot-reload state) and the live framework handles. Hit counters are updated from hook
 * threads and read from the command thread.
 */
class HookRecord(
    val spec: HookSpec,
    val specJson: String,
) {
    val hits = AtomicLong(0L)

    @Volatile
    var lastHitTs: Long = 0L

    /** Guarded by the engine's hook lock. */
    val handles: MutableList<XposedInterface.HookHandle> = ArrayList()
}
