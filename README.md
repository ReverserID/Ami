# Ami (網) · Reverser.ID

> **Ami** — 網, "net" in Japanese. Frida-style dynamic hooking for LSPosed, driven by MCP.
> Made for the [Reverser.ID](https://reverser.id) community — Indonesian Reverse Engineering Community.
>
> Internal codename and protocol identifiers remain `DynamicXposed` / `dx_*`; the app is branded **Ami**.

One APK = LSPosed module (libxposed API 102) + bridge app (MIUIX) + embedded HTTP bridge.
One host-side MCP server (`dxmcp`) = AI agents or any MCP client can hook, trace, spoof, eval code and hot-reload live processes.

```
MCP client ── stdio ── dxmcp ── LAN / adb forward ── bridge HTTP :8791 ── LSPosed service ── target processes
                                                           │                                      │
                                                           └── MIUIX UI (status/targets/console)  └── hook engine (hot swap, dex eval, events)
```

## Features

- **Hot-swap hooks** — install / replace / remove hooks live, no reinstall, no process restart. Built on libxposed API 102 `HookHandle.replaceHook()`.
- **Hook actions** — `log`, `spoof` (return override), `modify_args`, `throw`, `count`; overload filtering, once-hooks, stacktrace capture, conditional gating on args or `this`.
- **Live code eval** — Java snippet → host compiles (`javac` + `d8`) → dex pushed to device → `InMemoryDexClassLoader` inside the target process with the app `Context`. Payloads log via `EvalLog.line()`.
- **Rhino JS recipes (`dx_load`)** — Frida-style `.js` script with `hook({…, before, after})` DSL and `inv.replace / inv.throw / inv.throwAs` callbacks, runs inside the hooked process. Ship bypasses as one file.
- **Module hot reload** — API 102 `hotReloadModule()` across all hooked processes (LSPosed ≥ 2.1.0).
- **Dynamic scope** — add / remove scoped apps at runtime via `requestScope` (approved in LSPosed manager) or via the Vector root CLI (`su -c`) for instant scope on rooted devices.
- **Live console** — hook hits, args, results, stacktraces streamed to the app UI and to `dx_events`.
- **Foreground-service bridge keep-alive** — survives OEM hibernation (Infinix / Transsion, MIUI, ColorOS).
- **Direct LAN bridge** — optional "Listen On All Interfaces" mode: MCP client connects straight to `http://<device-ip>:8791`, no `adb forward` needed (`DX_HOST` in dxmcp).
- **MIUIX calm UI** — modern sage / ivory palette, light / dark, Status · Targets · Console · Settings.

## Shipped recipes

| Recipe | Target | Notes |
|---|---|---|
| `recipes/dana_root_bypass.js` | `id.dana` | 10+ hooks, includes Alibaba ariver/griver `isSystemRoot` and DANA-obfuscated path checks |
| `recipes/gopay_root_bypass.js` | `com.gojek.gopay` | 19 hooks, includes GoPay WebKit protobuf `GetRootedDeviceInfoResponse` + DeviceInfoUtils emulator checks |
| `recipes/root_bypass.js` | generic | Minimal demo |
| `recipes/log_crypto.json` | generic | Log Cipher / Mac / MessageDigest calls |
| `recipes/trace_activities.json` | generic | Trace Activity.onCreate across the app |

## Requirements

- Android 8.0+ device with **LSPosed ≥ 2.1.0** implementing libxposed **API 102** (JingMatrix Vector, Zygisk / Zygote64 variant).
- Host: Python ≥ 3.10, `adb`, Android SDK (for `dx_eval` source compilation: `android.jar` + `d8`; env `DX_ANDROID_JAR` / `DX_D8` or autodetected from `$ANDROID_HOME`).

## Build

```bash
./gradlew :app:assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

## Setup

1. Install the APK, enable **DynamicXposed** in your Xposed manager (Vector / LSPosed ≥ 2.1.0 / libxposed API 102).
2. Open the Ami app once — binds the Xposed service, starts the bridge on `127.0.0.1:8791`, generates the auth token (Status page).
3. On host, install the MCP server:
   ```bash
   cd mcp-server && pip install -e .
   ```
4. Connect your MCP client (Claude Desktop, Codex, any MCP-speaking agent) to `dxmcp`:
   ```json
   {
     "mcpServers": {
       "dynamicxposed": {
         "command": "python",
         "args": ["-m", "dxmcp.server"],
         "env": {
           "DX_TOKEN": "<paste token from app>",
           "DX_HOST": "192.168.x.y",
           "DX_ADB": "/path/to/adb"
         }
       }
     }
   }
   ```

## MCP tools

| Tool | What it does |
|---|---|
| `dx_status` | Device state, framework info, bridge config |
| `dx_targets` | List live hook engines and scoped packages |
| `dx_scope` | Add / remove scoped packages (`mode=root` for instant via Vector CLI) |
| `dx_hook` | Install a hook (action = log / spoof / modify_args / throw / count) |
| `dx_unhook` | Remove a hook by id |
| `dx_hooks` | List active hooks per process |
| `dx_eval` | Compile + send a Java payload, run inside the target process |
| `dx_load` | Load a `.js` Rhino recipe into one or more target processes |
| `dx_hot_reload` | Trigger libxposed API 102 `hotReloadModule` across targets |
| `dx_events` | Drain recent events (hook hits, logs, errors, eval results) |

## Verified on

- Infinix GT 30 Pro (X6873), KernelSU + SukiSU Nova
- JingMatrix Vector 2.2, libxposed API 102
- Android 16
- Targets tested live: Settings, DeskClock, DANA v2.156.1, Shopee v3.88.15, GoPay v2.26.1

## License

MIT. Contributions welcome. This is an independent tool by the Reverser.ID community; it is not affiliated with LSPosed, JingMatrix Vector, or any of the targeted applications.
