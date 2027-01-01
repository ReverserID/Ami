# Arunika · Reverser.ID

> **Arunika** — "first morning light". Frida-style dynamic hooking for LSPosed, driven by MCP.
> Made for the [Reverser.ID](https://reverser.id) community — Indonesian Reverse Engineering Community.
>
> Internal codename and protocol identifiers remain `DynamicXposed` / `dx_*`; the app is branded **Arunika**.

One APK = LSPosed module (libxposed API 102) + bridge app (MIUIX, HyperOS-style UI) + embedded HTTP bridge.
One host-side MCP server (`dxmcp`) = AI agents can hook, trace, spoof, eval code and hot-reload live processes.

```
AI agent ── MCP (stdio) ── dxmcp ── adb forward ── bridge HTTP :8791 ── LSPosed service ── target processes
                                                        │                                     │
                                                        └── MIUIX UI (status/targets/console) └── hook engine (hot swap, dex eval, events)
```

## Features

- **Hot-swap hooks** — install/replace/remove hooks live, no reinstall, no process restart. Built on API 102 `HookHandle.replaceHook()`.
- **Hook actions** — `log`, `spoof` (return-value override), `modify_args`, `throw`, `count`; overload filtering, once-hooks, stacktrace capture.
- **Live code eval** — Java snippet → host compiles (javac + d8) → dex pushed to device → `InMemoryDexClassLoader` inside the target process, with the app `Context`. Payloads log via `EvalLog.line()`.
- **Module generation hot reload** — API 102 `hotReloadModule()` across all hooked processes (LSPosed ≥ 2.1.0).
- **Dynamic scope** — add/remove scoped apps at runtime via `requestScope` (approved in LSPosed manager).
- **Live console** — hook hits, args, results, stacktraces streamed to the app UI and to `dx_events`.
- **MIUIX UI** — HyperOS design, light/dark, Status / Targets / Console / Settings tabs.
- **Direct LAN bridge** — optional "Listen On All Interfaces" mode: host connects straight to `http://<device-ip>:8791`, no `adb forward` needed (`DX_HOST` in dxmcp).
- **Instant scope on rooted devices** — scope add/remove uses the Vector root CLI (`su -c`) directly: no LSPosed approval dialog, works even when the service is unbound. Falls back to official `requestScope` on non-rooted devices.

## Requirements

- Android 8.0+ device with **LSPosed ≥ 2.1.0** implementing libxposed **API 102** (Zygisk or NOT_root variant).
- Host: Python ≥ 3.10, `adb`, Android SDK (for `dx_eval` source compilation: `android.jar` + `d8`; env `DX_ANDROID_JAR` / `DX_D8` or autodetected from `$ANDROID_HOME`).

## Build

```bash
./gradlew :app:assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

## Setup

1. Install the APK, enable **DynamicXposed** in LSPosed manager (≥ 2.1.0).
2. Open the DynamicXposed app once — binds the Xposed service, starts the bridge on `127.0.0.1:8791`, generates the auth token (Status page).
3. Scope target apps from the app (Status → Module Scope) or let the MCP tool `dx_scope` request it — approval dialog appears in LSPosed manager.
4. Host: either `adb forward tcp:8791 tcp:8791` (loopback mode), or enable Settings → Listen On All Interfaces and use `DX_HOST=<device-ip>` (direct LAN mode).
5. Host MCP server:
   ```bash
   pip install -e mcp-server
   ```
   MCP client config (e.g. Claude Desktop / omp):
   ```json
   {
     "mcpServers": {
       "dynamicxposed": {
         "command": "python",
         "args": ["-m", "dxmcp.server"],
         "env": { "DX_TOKEN": "<token from app UI>", "DX_SERIAL": "<optional device serial>" }
       }
     }
   }
   ```
   Env vars: `DX_TOKEN` (from app UI; empty/unset when Token Authentication is off), `DX_SERIAL` (adb device), `DX_HOST` (device IP for direct LAN mode — skips adb entirely), `DX_PORT` (default 8791).

## MCP tools

| Tool | Purpose |
|---|---|
| `dx_status` | framework, service, engines, bridge state |
| `dx_targets` | LSPosed running targets + live hook engines |
| `dx_scope` | `add` / `remove` / `list` scoped apps — `mode="root"` (instant, no dialog) or `"request"` (official API, device approval) |
| `dx_hook` | install/replace a hook (Frida-style target + spec) |
| `dx_unhook` | remove one hook or all |
| `dx_hooks` | list active hooks + hit counts |
| `dx_eval` | compile & run Java inside the target process |
| `dx_events` | hook hits / logs / errors stream |
| `dx_hot_reload` | API 102 module generation reload |

Target shapes: `{"pid": 1234}`, `{"process": "com.foo"}`, `{"package": "com.foo"}`, `{"process": "*"}` (all), shorthand `"all"`, `4242`, `"com.foo"`.

Example: spoof a method's return value in a running app:

```json
{ "tool": "dx_hook", "args": {
  "target": { "process": "com.foo" },
  "class_name": "com.foo.LicenseGate", "method": "isPremium",
  "action": "spoof", "return_json": "true"
}}
```

Re-send with the same `hook_id` → atomic `replaceHook`. `dx_unhook` → gone. Events land in `dx_events` and the in-app console.

## Architecture notes

- `PROTOCOL.md` is the master contract (transport, JSON schemas, HTTP API, internal interfaces).
- app → engine: LSPosed remote preferences group `dx_cmd` (the writable direction; hooked-side is read-only by API design — engine → app therefore flows through the exported `ContentProvider` at authority `com.dynamicxposed.state`, authenticated with a per-install secret).
- Engine exceptions are `PROTECTIVE` by default — a bad hook spec never crashes the host app.
- The bridge HTTP server binds `127.0.0.1` by default; Settings → Listen On All Interfaces binds `0.0.0.0` for direct LAN access (token auth `X-DX-Token` on by default, can be disabled in Settings).

## Verification status

- `./gradlew :app:assembleDebug` — green.
- MCP server: 18/18 tests (`python mcp-server/tests/test_server.py`) incl. real javac+d8 compilation and full stdio round-trips against a mock bridge.
- On-device (emulator, Android 11): app installs and launches, all four UI tabs render (light + dark), live bridge answers `/ping`, enforces token auth, returns correct `/status`, `/targets`, `/cmd` shapes, and the full MCP → adb → device chain works end to end.
- Real device (Infinix GT 30 Pro, KernelSU, JingMatrix Vector 2.2 / API 102, Android 16): **fully verified** — engine injection into live apps (DANA, Shopee, Settings), hook install + live hits, in-process dex eval, atomic replaceHook, direct-LAN bridge, root-CLI scope without approval dialog.
