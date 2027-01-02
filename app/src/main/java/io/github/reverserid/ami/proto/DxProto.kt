package io.github.reverserid.ami.proto

/**
 * Shared protocol constants for DynamicXposed.
 * Single source of truth for the app <-> engine transport and limits.
 * See PROTOCOL.md at repo root (v1.1).
 */
object DxProto {
    /** Remote-preferences group: command queue, app -> engine (writable app-side, read-only hooked-side). */
    const val PREFS_CMD = "dx_cmd"

    /**
     * RETIRED in v1.1 — remote prefs are read-only in hooked apps (libxposed 102 javadoc), so
     * engine->app cannot use prefs. Engine->app flows through [PROVIDER_AUTHORITY] instead.
     * Names kept for reference only; nothing reads/writes these groups.
     */
    const val PREFS_RES = "dx_res"
    const val PREFS_REG = "dx_reg"
    const val PREFS_EVT = "dx_evt"

    /** Exported ContentProvider authority for engine -> app ingress (v1.1). */
    const val PROVIDER_AUTHORITY = "io.github.reverserid.ami.state"
    /** Provider methods. */
    const val PROVIDER_METHOD_REGISTER = "register"
    const val PROVIDER_METHOD_RESULT = "result"
    const val PROVIDER_METHOD_EVENTS = "events"
    const val PROVIDER_METHOD_POLL = "poll"

    /** Command queue key prefix in [PREFS_CMD]: q_<seq> = command JSON. */
    const val CMD_PREFIX = "q_"
    /** Key in [PREFS_CMD] holding the engine-auth secret (mirrored app -> engine). */
    const val CMD_SECRET_KEY = "secret"

    /** Remote file name prefix for eval payloads: payload_<n>.dex (app writes, engine reads). */
    const val PAYLOAD_PREFIX = "payload_"
    const val PAYLOAD_SUFFIX = ".dex"

    /** App-local SharedPreferences (normal, not remote). */
    const val LOCAL_PREFS = "dx_bridge"
    /** Key inside [LOCAL_PREFS]: last command sequence number. */
    const val KEY_CMD_SEQ = "cmd_seq"
    /** Key inside [LOCAL_PREFS]: HTTP bridge auth token. */
    const val KEY_TOKEN = "token"
    /** Key inside [LOCAL_PREFS]: HTTP token auth enabled (default true). */
    const val KEY_TOKEN_ENABLED = "token_enabled"
    /** Key inside [LOCAL_PREFS]: engine-auth secret for provider calls (v1.1). */
    const val KEY_CMD_SECRET = "cmd_secret"
    /** Key inside [LOCAL_PREFS]: bridge theme mode ("system"|"light"|"dark"). */
    const val KEY_THEME = "theme"
    /** Key inside [LOCAL_PREFS]: bridge enabled flag (default true). */
    const val KEY_BRIDGE_ENABLED = "bridge_enabled"
        /** Key inside [LOCAL_PREFS]: bind HTTP bridge to all interfaces (0.0.0.0) instead of loopback. */
        const val KEY_BIND_ALL = "bind_all"

    /** Default device-side bridge HTTP port. */
    const val DEFAULT_PORT = 8791

    /** Max events kept in the app-side ring. */
    const val MAX_EVENTS = 200
    /** Max serialized size of a single event, chars (enforced app-side). */
    const val EVENT_MAX_CHARS = 32768
    /** Max serialized size of the whole ring, chars (enforced app-side). */
    const val RING_MAX_CHARS = 2 * 1024 * 1024
    /** Event rate limit per second in the engine; above this events are dropped and counted. */
    const val EVENT_RATE_LIMIT = 100

    /** Engine ignores commands older than this (ms) — guards against replay after restart. */
    const val CMD_TTL_MS = 30_000L
    /** App deletes queued command entries older than this (ms). */
    const val CMD_GC_MS = 60_000L
    /** Registration entries older than this (ms) are considered stale by the app. */
    const val REG_STALE_MS = 45_000L
    /** Engine heartbeat / re-register interval (ms). */
    const val HEARTBEAT_MS = 15_000L
    /** Engine command poll fallback interval (ms). */
    const val CMD_POLL_MS = 2_000L
    /** Engine event batch flush debounce (ms). */
    const val EVT_FLUSH_MS = 250L

    /** Default command result timeout (ms). */
    const val CMD_TIMEOUT_MS = 5_000L
    /** Eval command result timeout (ms). */
    const val EVAL_TIMEOUT_MS = 15_000L
    /** Default scope request timeout (ms). */
    const val SCOPE_TIMEOUT_MS = 30_000L

    /** Command names. */
    const val CMD_PING = "ping"
    const val CMD_HOOK = "hook"
    const val CMD_UNHOOK = "unhook"
    const val CMD_UNHOOK_ALL = "unhook_all"
    const val CMD_LIST_HOOKS = "list_hooks"
    const val CMD_EVAL = "eval"
    const val CMD_LOAD_JS = "load_js"
    const val CMD_STATUS = "status"

    /** Event types. */
    const val EVT_HOOK_HIT = "hook_hit"
    const val EVT_LOG = "log"
    const val EVT_ERROR = "error"
    const val EVT_EVAL = "eval"
    const val EVT_SYSTEM = "system"

    /** Hook actions. */
    const val ACTION_LOG = "log"
    const val ACTION_SPOOF = "spoof"
    const val ACTION_MODIFY_ARGS = "modify_args"
    const val ACTION_THROW = "throw"
    const val ACTION_COUNT = "count"
    const val ACTION_CALLBACK = "callback"

    /** Hook kinds. */
    const val KIND_METHOD = "method"
    const val KIND_CTOR = "ctor"

    /** Hook id constraint. */
    const val HOOK_ID_PATTERN = "[A-Za-z0-9_.-]{1,64}"

    /** Current module version reported in registrations and /ping. */
    const val VERSION = "1.0"
}
