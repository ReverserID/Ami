# DynamicXposed — Master Protocol Contract (v1.1)

Single APK = LSPosed module (libxposed API 102) + bridge app (MIUIX Compose UI) + embedded HTTP bridge.
Host side = Python MCP server (stdio) that talks to the bridge over `adb forward`.

Package / applicationId: `io.github.reverserid.ami`

> **v1.1 change (verified against libxposed 102 javadoc):** remote preferences are READ-ONLY in hooked
> apps (`XposedInterface.getRemotePreferences`: "Note that those are read-only in hooked apps") and
> remote files open read-only hooked-side. Therefore the engine→app direction CANNOT use remote prefs.
> It now uses an exported ContentProvider in the module app (classic Xposed pattern). Remote prefs are
> used only app→engine (`dx_cmd`), which is the officially supported direction.

## 1. Components & packages (Kotlin root: `io.github.reverserid.ami`)

| Piece | Package | Runs in |
|---|---|---|
| Xposed entry (single class!) + hook engine | `io.github.reverserid.ami.module`, `io.github.reverserid.ami.module.engine` | target app processes (injected by LSPosed) |
| State provider (engine→app ingress) | `io.github.reverserid.ami.provider` | module app process |
| Shared protocol constants + JSON helpers | `io.github.reverserid.ami.proto` | both |
| Bridge HTTP server + command router | `io.github.reverserid.ami.app.bridge` | module app process |
| XposedService repository | `io.github.reverserid.ami.app.service` | module app process |
| MIUIX UI | `io.github.reverserid.ami.app`, `io.github.reverserid.ami.app.ui` | module app process |
| MCP server | `mcp-server/dxmcp` (Python) | host |

**Single-entry rule:** `java_init.list` contains exactly ONE class: `io.github.reverserid.ami.module.DynamicXposedModule`. Required for API 102 hot reload.

## 2. Cross-process transport (app ↔ hooked processes)

### 2.1 app → engine: remote preferences group `dx_cmd` (official, writable app-side)

- App writes: key `q_<seq>` (long increasing seq, persisted in app-local SharedPreferences `dx_bridge` under key `cmd_seq`), value = command JSON (string). The app ALSO keeps every pending command in an in-memory pending list (for §2.2 delivery).
- Command JSON envelope (both transports): `{ "id": "c_<uuid>", "seq": <long>, "ts": <epochMs>, "target": { … }, "cmd": "<name>", ... }` — `seq` is INSIDE the JSON body (added in v1.1) so both delivery paths are uniform.
- Engine consumes commands via: (a) `OnSharedPreferenceChangeListener` on `dx_cmd` (fast path), (b) the `cmds` array returned by provider `register`/`poll` calls (§2.2, fallback + bootstrap path).
- Engine holds `lastSeq` (in-memory, per process); processes only commands with `seq > lastSeq` AND target match (§2.3); ignores commands with `ts` older than 30 s (replay guard); updates `lastSeq`.
- Housekeeping (app): deletes `q_*` prefs keys and in-memory pending commands older than 60 s.

### 2.2 engine → app: exported ContentProvider `DxStateProvider` (v1.1)

Authority: `io.github.reverserid.ami.state`, class `io.github.reverserid.ami.provider.DxStateProvider`, `android:exported="true"`, no permission required (the engine runs under arbitrary target-app UIDs, so no permission can gate it — see auth below). Provider is a THIN shell: parse `call(method, arg, extras)`, delegate to `BridgeController.handleProviderCall(method, extras): Bundle`, return its result.

Engine calls it via `context.contentResolver.call(Uri.parse("content://io.github.reverserid.ami.state"), method, null, extras)`. All extras keys below are Strings unless noted.

Auth: the app generates `cmd_secret` (32 url-safe chars, SecureRandom) on first start, stores it in app-local prefs `dx_bridge`/`cmd_secret`, and mirrors it into remote prefs `dx_cmd` key `secret` (app→engine direction is secure: only the module app can write its own remote prefs, and only the module's hooked processes can read them). Every provider call carries `extras["secret"]`. The provider validates it constant-time against the stored secret. Bootstrap: if the app has no stored secret yet (provider call itself cold-starts the app process → secret gets generated in `App.onCreate` before `handleProviderCall` runs), `register` is accepted without secret; all other methods require it. Engine reads `secret` from `dx_cmd` prefs at call time (they are readable hooked-side); if it has no secret, it sends `register` without one and retries every 2 s on failure.

Methods:

| method | extras | result Bundle |
|---|---|---|
| `register` | `json` = registration JSON (§2.5), `pid` (int), `process`, `package`, `lastSeq` (int/long), `secret?` | `ok` (bool), `cmds` = JSON array of pending command JSONs for this engine with seq > lastSeq (may be `[]`), `error?` |
| `result` | `json` = result JSON (§2.4), `pid`, `process`, `secret` | `ok` (bool), `error?` |
| `events` | `json` = JSON array of event JSONs (§2.6), `pid`, `process`, `secret` | `ok` (bool), `error?` |
| `poll` | `pid` (int), `process`, `package`, `lastSeq` (long), `secret` | `ok` (bool), `cmds` = JSON array (same rule as register), `error?` |

`handleProviderCall` semantics (Bridge slice):
- `register`: upsert in-memory registration map (keyed by pid) from `json`; respond with pending `cmds` matching this engine (target match §2.3, seq > lastSeq, ts fresh).
- `result`: complete the pending command future for `id` (sendCommand waits on these); unknown id → still `ok:true` (late/duplicate result), drop.
- `events`: append parsed events to the in-memory ring (bounded, §2.6 limits enforced HERE app-side); update `events` StateFlow.
- `poll`: respond with pending `cmds` (no state change besides refreshing the registration heartbeat ts).
- All methods refresh the registration heartbeat ts for that pid (in-memory map is the single source of truth for `engines`, `engineEntries()`, `/status`, `/targets`).

The engine does NOT write `dx_res`/`dx_reg`/`dx_evt` remote prefs (impossible, read-only). Those group names in `DxProto` remain but are unused in v1.1 — app-side state is in-memory in BridgeController.

### 2.3 Target matching

Every command JSON has `"target"`:
```json
"target": { "pid": 1234 }            // exact pid
"target": { "process": "com.foo" }   // exact process name
"target": { "process": "*" }         // all processes with a live engine
"target": { "package": "com.foo" }   // every engine whose loaded package == com.foo
```
Engine matches itself: `pid == Process.myPid()`, `process == currentProcessName` (from `ActivityThread.currentProcessName` via reflection, fallback: packageName), package = the package it was loaded for (first package).

### 2.4 Command JSON

| cmd | fields | effect |
|---|---|---|
| `ping` | — | liveness + state |
| `hook` | `spec` (see §3) | install hook(s); if `spec.id` exists → replaceHook |
| `unhook` | `hookId` | remove hook(s) by id |
| `unhook_all` | — | remove all hooks of this engine |
| `list_hooks` | — | active hooks + hit counts |
| `eval` | `dexFile`, `className`, `method` (default `run`), `argsJson` (string, default `"[]"`) | load dex payload, invoke static method |
| `status` | — | pid, process, package, api, hookCount, eventCount |

Result JSON (engine → app via provider `result`):
```json
{ "id": "c_<uuid>", "ts": 1735500000123, "pid": 1234, "ok": true, "data": { ... }, "error": null }
```
`data` per cmd:
- `ping`/`status`: `{ "pid":…, "process":"…", "package":"…", "api":102, "framework":"LSPosed", "frameworkVersion":"…", "hooks":[<hookSummary>], "eventCount":N }`
- `hook`: `{ "installed": ["h1"], "replaced": [], "resolved": { "class": "…", "executables": 2 } }`
- `unhook`/`unhook_all`: `{ "removed": ["h1"] }`
- `list_hooks`: `{ "hooks": [<hookSummary>...] }`
- `eval`: `{ "result": "<string returned by payload>", "logs": ["…"] }`
- on failure: `ok:false`, `error:"<message>"`.

App side: `sendCommand` completes futures fed by provider `result`; default timeout 5 s (eval 15 s). `<hookSummary>` = `{ "id":"h1", "class":"com.x.Y", "method":"z", "params":["java.lang.String"], "kind":"method", "action":"log", "hits":12, "lastHitTs":…, "once":false }`

### 2.5 Registration JSON (engine → app via provider `register`)

```json
{ "pid": 1234, "process": "com.foo", "package": "com.foo", "ts": 1735500000000,
  "api": 102, "framework": "LSPosed", "frameworkVersion": "2.1.0", "moduleVersion": "1.0" }
```
Engine sends on load, after every processed command, and as heartbeat every 15 s (via `register`). App marks entries with `ts` older than 45 s stale and GCs them from the in-memory map.

### 2.6 Events (engine → app via provider `events`)

Engine batches events (debounced 250 ms, immediate flush for `error`/`eval` types) and sends them as a JSON array via the `events` provider method. Engine-side rate limit: >100 events/s → drop + count, then one `type:"system"` event `{"dropped":N}`. App-side (BridgeController) owns the ring: max 200 events, each ≤ 2 KB serialized (truncate long args/stack/result strings), whole ring ≤ 256 KB (drop oldest). These limits live app-side in v1.1.

Event JSON:
```json
{ "ts": 1735500000456, "pid": 1234, "process": "com.foo", "type": "hook_hit",
  "hookId": "h1", "class": "com.x.Y", "method": "z",
  "this": "com.x.Y@1a2b", "args": ["str", "42"], "result": "true", "stack": null, "msg": null }
```
`type` ∈ `hook_hit | log | error | eval | system`.

### 2.7 Eval payload transport

Unchanged mechanics, remote file direction check: app WRITES `payload_<n>.dex` via `XposedService.openRemoteFile` (app-side is read-write — verified), engine READS it via `XposedInterface.openRemoteFile` (hooked-side read-only — verified, sufficient). App deletes after result/timeout (`deleteRemoteFile`).

## 3. Hook spec

```json
{
  "id": "h1",
  "class": "com.x.Y",
  "method": "z",
  "kind": "method",              // "method" | "ctor"  (ctor: method field ignored)
  "params": ["java.lang.String", "int"],  // optional; omit or null → ALL overloads; type names: FQCN, primitives ("int","boolean",...), "java.lang.String"
  "action": "log",               // "log" | "spoof" | "modify_args" | "throw" | "count"
  "returnJson": "true",          // action=spoof: JSON literal → coerced to declared return type (null/boolean/number/string)
  "argMods": { "0": "hacked" },  // action=modify_args: index → JSON literal coercion (String/boxed primitives only)
  "logArgs": true,               // emit hook_hit event with args (default true for log action)
  "logStack": false,             // include stacktrace in event
  "logResult": true,             // include result in event
  "once": false,                 // auto-unhook after first hit
  "priority": 50                 // optional; default PRIORITY_DEFAULT (50). 0..100
}
```
- Class resolution order: app classloader → default classloader → `Class.forName(name, false, cl)`.
- `action:"count"` only increments hit counter (no event unless `logArgs`).
- Spoof on `void` method → ignored + warning event. Spoof on constructor → not supported (error result).
- Hook ids are engine-scoped strings `[A-Za-z0-9_.-]{1,64}`. Duplicate id → atomic `replaceHook` (API 102), spec fully replaces old.

## 4. Eval payload contract

Host compiles Java → dex. Payload class MUST be:
```java
public class DxPayload {
    public static String run(android.content.Context ctx, String argsJson) throws Exception { … }
}
```
Engine loads with `InMemoryDexClassLoader(bytes, appClassLoader)`, invokes `run` with the target app `Context` (via `ActivityThread.currentApplication()` reflection, may be null → payload must tolerate) and `argsJson` from the command. Return value → `data.result`. Payload `System.out` not captured; engine exposes `io.github.reverserid.ami.module.engine.EvalLog.line(String)` static — payload may call it; lines → `data.logs`.

## 5. Bridge HTTP API (device, `127.0.0.1`, default port **8791**)

All responses JSON. Auth: if token enabled, header `X-DX-Token: <token>` required (else 401 `{"error":"unauthorized"}`). Token: generated on first run (24 url-safe chars), stored in app prefs `dx_bridge`/`token`, surfaced in UI, regenerable. Default: enabled. (This HTTP token is separate from `cmd_secret` in §2.2.)

| Method Path | Body | Returns |
|---|---|---|
| `GET /ping` | — | `{"pong":true,"app":"DynamicXposed","version":"1.0"}` (no auth) |
| `GET /status` | — | `{ "serviceBound":bool, "framework":{"name","version","versionCode","api","props":[…]}, "scope":[…], "bridge":{"port","tokenEnabled"}, "engines":[<reg>…] }` |
| `GET /targets` | — | `{ "lspd":[{"pid","uid","processName","versionCode"}…], "engines":[<reg + "alive":bool>…] }` |
| `POST /cmd` | `{"target":{…},"cmd":"…", …extra fields} ` | `{"results":[<result>…]}` — fans out to matching live engines, waits (≤timeout param, default 5 s), aggregates |
| `POST /hook` | `{"target":{…},"spec":{…},"timeoutMs":5000}` | `{"results":[<result>…]}` (sugar over /cmd cmd=hook) |
| `POST /unhook` | `{"target":{…},"hookId":"h1"}` | `{"results":[…]}` |
| `GET /hooks?pid=N` | — | `{"results":[…]}` (fans out list_hooks) |
| `POST /eval` | `{"target":{…},"dexBase64":"…","className":"DxPayload","method":"run","argsJson":"[]","timeoutMs":15000}` | `{"results":[…]}` |
| `GET /events?since=TS&limit=N` | — | `{"events":[…],"now":TS}` (since = event ts exclusive; default last 100) |
| `DELETE /events` | — | `{"cleared":true}` |
| `POST /scope` | `{"add":["com.x"],"remove":["com.y"]}` | `{"ok":true,"scope":[…]}` — requestScope (add) / removeScope; **add triggers LSPosed user approval dialog on device** → responds after callback or 30 s timeout `{"ok":false,"error":"scope request not approved/timeout"}` |
| `POST /hotreload` | `{"pid":N}` optional | `{"results":[{"pid":N,"status":"SUCCEEDED|FAILED|UNSUPPORTED|IN_PROGRESS|PROCESS_DIED","message":…}]}` — API 102 generation reload via `hotReloadModule` |
| `GET /logcat?lines=200` | — | `{"lines":[…]}` — engine `log()` messages mirrored into event ring (type=log) last N |

HTTP status: 200 ok, 400 bad request `{"error"}`, 401 unauthorized, 503 `{"error":"xposed service not bound"}` where service needed.

Server: `ServerSocket` based minimal HTTP/1.1 (dependency-free), thread pool 4, localhost only. Runs while app process alive: started in `App.onCreate`, restarted by UI toggle; UI shows warning that bridge lives while the app process is alive.

## 6. Android app internal contracts (UI ↔ bridge ↔ service)

```kotlin
// app/service/XposedRepo.kt — implemented by bridge slice, used by UI slice
object XposedRepo {
    val service: StateFlow<XposedService?>          // null = unbound
    fun start(app: Application)                     // called from App.onCreate; registers XposedServiceHelper listener
    fun addScope(pkgs: List<String>, onResult: (Boolean, String?) -> Unit)
    fun removeScope(pkgs: List<String>)
    fun runningTargets(): List<TargetInfo>          // data class TargetInfo(pid:Int, uid:Int, processName:String, versionCode:Long)
    fun hotReload(pid: Int?, onResult: (List<HotReloadOutcome>) -> Unit) // data class HotReloadOutcome(pid:Int, processName:String, status:String, message:String?)
    fun frameworkInfo(): FrameworkInfo?             // data class FrameworkInfo(name, version, versionCode, api, props:List<String>)
    fun currentScope(): List<String>
}
// app/bridge/BridgeController.kt — implemented by bridge slice, used by UI slice AND DxStateProvider
object BridgeController {
    val state: StateFlow<BridgeState>               // data class BridgeState(running:Boolean, port:Int, tokenEnabled:Boolean, token:String?, lastError:String?)
    val events: StateFlow<List<DxEvent>>            // parsed ring, newest last, max 200
    val engines: StateFlow<List<EngineReg>>         // non-stale registrations, from in-memory map fed by provider
    fun start(app: Application); fun stop()
    fun setBridgeEnabled(enabled: Boolean)          // persists KEY_BRIDGE_ENABLED + start/stop
    fun setTokenEnabled(enabled: Boolean); fun regenerateToken()
    fun sendCommand(targetJson: JSONObject, cmd: String, extra: JSONObject, timeoutMs: Long, cb: (List<JSONObject>) -> Unit)
    fun refreshEvents()                             // no-op refresh trigger retained for UI (events are pushed; kept for API stability)
    fun clearEvents()                               // clears the in-memory ring
    fun engineEntries(): List<Pair<EngineReg, Boolean>>  // all registrations incl. stale, second = alive (!isStale)
    fun handleProviderCall(method: String, extras: android.os.Bundle): android.os.Bundle  // single ingress for DxStateProvider (§2.2)
}
```
`DxEvent`/`TargetInfo`/`EngineReg`/etc. live in `proto/Models.kt` (written, shared).

## 7. MCP server (host, Python ≥3.10, package `dxmcp`)

- `pyproject.toml`, entry `dxmcp = dxmcp.server:main`, dependency: `mcp` (official SDK, FastMCP), stdlib otherwise. `pip install -e mcp-server`.
- Env: `DX_SERIAL` (adb device serial, optional), `DX_PORT` (device bridge port, default 8791), `DX_HOST_PORT` (host forward port, default same), `DX_TOKEN`, `DX_ADB` (adb path, default `adb`), `DX_ANDROID_JAR`, `DX_D8` (paths for source eval; autodetect from `$ANDROID_HOME` latest platform/build-tools if unset).
- On first tool call: ensure `adb [-s serial] forward tcp:HOSTPORT tcp:PORT` (idempotent), verify `GET /ping`.
- Tools (names exact):
  - `dx_status()` → framework/service/engines/bridge JSON
  - `dx_targets()` → lspd targets + live engines (alive flag)
  - `dx_scope(action: "add"|"remove"|"list", packages: list[str])`
  - `dx_hook(target: dict, class_name: str, method: str = "", kind: "method"|"ctor" = "method", params: list[str] | None = None, action: "log"|"spoof"|"modify_args"|"throw"|"count" = "log", return_json: str | None = None, arg_mods: dict | None = None, log_args: bool = True, log_stack: bool = False, once: bool = False, priority: int | None = None, hook_id: str | None = None)` — target dict per §2.3 (accept also shorthand: string pid / process / "all")
  - `dx_unhook(target, hook_id: str | None = None)` (None → all)
  - `dx_hooks(target)` → list_hooks
  - `dx_eval(target, source: str | None = None, dex_base64: str | None = None, class_name: str = "DxPayload", args_json: str = "[]", timeout_ms: int = 15000)` — source path: write temp .java (wrapped per §4 if no `class DxPayload` present → wrap body snippet into template), javac → d8 → dex → POST /eval. Clear error if toolchain missing.
  - `dx_events(since_ts: int = 0, limit: int = 100, clear: bool = False)`
  - `dx_hot_reload(pid: int | None = None)`
- Errors: raise tool errors including bridge/adb stderr context.
- `tests/mock_bridge.py`: threaded HTTP server implementing §5 with in-memory fake engine; `tests/test_server.py`: spins mock bridge, runs MCP client in-process (mcp SDK client over stdio to `python -m dxmcp.server`) and calls every tool. Runnable via `python mcp-server/tests/test_server.py` (stdlib unittest).

## 8. Gradle / build

- AGP 9.5.3 (built-in Kotlin — do NOT apply `org.jetbrains.kotlin.android`), Kotlin 2.5.0 + `org.jetbrains.kotlin.plugin.compose`, Gradle 9.6.0 wrapper, compileSdk 37, buildTools 37.0.0, minSdk 26, targetSdk 37, Java 17 source/target, JDK 25 runtime OK. (Verified: dependency resolution green with miuix 0.9.5-rc08 + libxposed 102.0.0.)
- Deps: `compileOnly(libs.libxposed.api)`, `implementation(libs.libxposed.service)`, `implementation(libs.miuix.ui.android)`, `implementation(libs.miuix.preference.android)`, `implementation(libs.miuix.icons.symbol.android)`, `implementation(libs.androidx.activity.compose)`, `implementation(libs.androidx.core.ktx)`. Bridge server is dependency-free ServerSocket. `org.json` from Android SDK.
- `packaging { resources { merges += "META-INF/xposed/*" } }`.
- Release: `isMinifyEnabled = false` (v1; engine classes must not be stripped/renamed — referenced reflectively by LSPosed). Signed with debug config for sideload.
- Manifest: INTERNET permission, `android:label`, `android:description`, launcher activity `.app.MainActivity` exported, `android:theme="@style/Theme.DynamicXposed"`, application class `.app.App`, and (v1.1): `<provider android:name=".provider.DxStateProvider" android:authorities="io.github.reverserid.ami.state" android:exported="true"/>`.
- module app is NOT hooked by itself (modern API) — no special handling.

## 9. UI (MIUIX 0.9.5-rc08, HyperOS style) — slice contract

Unchanged from v1. Theme: `MiuixTheme(controller = remember { ThemeController(ColorSchemeMode.System) })` user-overridable; keyColor HyperOS blue `Color(0xFF3482FF)`. 4 tabs Status/Targets/Console/Settings per previous spec; UI consumes only §6.

## 10. Setup flow (README documents this)

1. Install LSPosed ≥ 2.1.0 (Zygisk/NOT_root variant implementing API 102), enable module DynamicXposed, scope = target apps (via our UI/MCP requestScope or LSPosed manager).
2. Open DynamicXposed app once (binds service, starts bridge, generates tokens).
3. `adb forward tcp:8791 tcp:8791`; MCP server env `DX_TOKEN` from app UI.
4. Hook away: `dx_hook`, hot swap `dx_hook` same id → replaceHook, `dx_eval` for real code, `dx_hot_reload` for generation swap after APK update.
