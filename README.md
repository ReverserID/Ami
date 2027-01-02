<div align="center">

<img src="docs/screens/icon_source.png" width="140" alt="Ami icon"/>

# Ami — `網`

**Live dynamic hooking for LSPosed, driven by MCP.**

*Made for the [Reverser.ID](https://reverser.id) community.*

[![LSPosed](https://img.shields.io/badge/LSPosed-%E2%89%A5%202.1.0-5D6B3F?style=flat-square)](https://github.com/JingMatrix/LSPosed)
[![libxposed](https://img.shields.io/badge/libxposed-API%20102-5D6B3F?style=flat-square)](https://github.com/libxposed/api)
[![Android](https://img.shields.io/badge/Android-8.0%2B-5D6B3F?style=flat-square)](#requirements)
[![License](https://img.shields.io/badge/license-MIT-5D6B3F?style=flat-square)](LICENSE)
[![PyPI](https://img.shields.io/pypi/v/dynamicxposed-mcp?color=5D6B3F&style=flat-square&label=dxmcp)](https://pypi.org/project/dynamicxposed-mcp/)
[![npm](https://img.shields.io/npm/v/ami-setup?color=5D6B3F&style=flat-square&label=ami-setup)](https://www.npmjs.com/package/ami-setup)

</div>

---

## Why

Xposed-family hook frameworks ship as static APKs: you write a module, compile it, install it, reboot the target app. That is slow. `Ami` makes them dynamic.

One APK becomes a **live hook engine**. A host-side **MCP server** talks to it over HTTP. From any MCP client — an AI agent, a Claude Desktop, a shell — you can:

- install, replace and remove hooks live, no process restart
- run Java in the target's address space, see its return value on the host
- load a `.js` recipe that installs a whole bypass suite in one call
- hot-reload the module generation across every injected process
- watch hook hits, args, results and stacktraces stream into the UI

<br/>

<div align="center">

| Status | Targets | Console | Settings |
|:------:|:------:|:------:|:------:|
| <img src="docs/screens/01_status_top.png" width="200"/> | <img src="docs/screens/04_targets.png" width="200"/> | <img src="docs/screens/05_console.png" width="200"/> | <img src="docs/screens/06_settings_top.png" width="200"/> |

</div>

---

## Features

- **Hot-swap hooks.** `dx_hook`, `dx_unhook`, `dx_hooks`. Built on libxposed API 102 `HookHandle.replaceHook()` — the target never restarts.
- **Hook actions.** `log`, `spoof` (return override), `modify_args`, `throw`, `count`. Overload filtering, once-hooks, stacktrace capture, conditional gating on args or `this`.
- **Live code eval.** `dx_eval` — host compiles your Java snippet (`javac` + `d8`), pushes the dex, runs it inside the target process with the app `Context`. Payload return values and `EvalLog.line()` streams come back on the same call.
- **Live reverse engineering.** `dx_find_class`, `dx_dump_class`, `dx_list_classloaders`, `dx_resolve_class`, `dx_trace_class`. Find classes in the running app by name substring, dump their methods/fields, walk the loader graph, probe-hook every method of a class — no decompile, no rebuild. AI agents point `dx_find_class needle="root"` or `dx_find_method needle="isRooted"` at any app and get the hook point back in one call.
- **Native C/C++ hooks + introspection.** `dx_native_hook`, `dx_native_unhook`, `dx_native_hooks` install inline hooks on any exported C symbol in any library the target loaded. `dx_native_libs` lists every `.so` mapped in the process (from `/proc/self/maps`); `dx_native_symbols` enumerates the exported symbols of a library by parsing its ELF `.dynsym` on disk; `dx_native_read` reads memory at an address (turn a hex pointer arg from a `hook_hit` into the actual string / bytes). **No APK unpack, no `objdump`, no decompile.**
- **Rhino `.js` recipes.** `dx_load` — scriptable `.js` with a `hook({…, before, after})` DSL and `inv.replace / inv.throw / inv.throwAs` callbacks. Ship a whole bypass as one file. Shipped recipes listed below.
- **Module hot reload.** `dx_hot_reload` — libxposed API 102 `hotReloadModule()` across every hooked process.
- **Dynamic scope.** `dx_scope` — add / remove scoped apps live. On rooted devices it goes through the Vector CLI (`su -c`) for instant scope; otherwise it falls back to the official `requestScope` approval dialog.
- **Live console.** Hook hits, args, results, stacktraces, eval outputs and system events — streamed to the app UI and to `dx_events`.
- **Foreground-service bridge keep-alive.** Survives OEM hibernation on Infinix / Transsion, MIUI, ColorOS.
- **Direct LAN bridge.** `Listen On All Interfaces` mode: MCP client connects straight to `http://<device-ip>:8791`, no `adb forward` needed. Token auth is on by default.
- **Calm MIUIX UI.** Sage-on-ivory monochrome palette, 22dp cards, light / dark, four tabs: Status · Targets · Console · Settings.

---

## Quick start

One command installs the Python MCP server, wires the `dynamicxposed` entry into every AI-agent config on your machine (Claude Code, Codex, opencode, omp) and drops the Ami skill file so the AI knows exactly how to drive it:

```bash
npx ami-setup
```

Or, a single-prompt install for your AI agent:

> Install Ami: run `npx ami-setup` and follow the prompts.

After the command finishes: install the APK from [latest release](https://github.com/ReverserID/Ami/releases), enable the module in LSPosed Manager, open Ami once, copy `DX_TOKEN` from the Settings page, then re-run `npx ami-setup --token <DX_TOKEN> --host <device-IP>` so the MCP entry carries your device info.

Ask your agent `call dx_status` — it should show the bridge, framework and engines.

The skill that your AI loads lives at [`skills/ami/SKILL.md`](skills/ami/SKILL.md). It documents every tool, every hook action, every recipe shape and every known failure mode — so the AI never guesses.

---

## Shipped recipes

| Recipe | Target | What it does |
|---|---|---|
| [`dana_root_bypass.js`](mcp-server/recipes/dana_root_bypass.js) | `id.dana` | 10+ hooks. Runtime.exec cloak, File.exists path filter, SystemProperties spoof, Build.TAGS/TYPE rewrite, PackageManager filter, Alibaba ariver / griver `isSystemRoot`, DANA obfuscated `androidx.core.b` root check, and the `session.a.b` su-path helper. |
| [`gopay_root_bypass.js`](mcp-server/recipes/gopay_root_bypass.js) | `com.gojek.gopay` | 19 hooks. Same shared cloak layer plus GoPay WebKit protobuf `GetRootedDeviceInfoResponse.getIsRooted/setIsRooted` and every `DeviceInfoUtils.checkEmulator*` / `checkQEmuDrivers` / `isRunningOnEmulator`. |
| [`root_bypass.js`](mcp-server/recipes/root_bypass.js) | generic | Minimal demo: exec cloak + su path spoof. |
| [`log_crypto.json`](mcp-server/recipes/log_crypto.json) | generic | Log `Cipher / Mac / MessageDigest` calls with their args. |
| [`trace_activities.json`](mcp-server/recipes/trace_activities.json) | generic | Trace `Activity.onCreate` across the target app. |

---

## Architecture

```
MCP client ── stdio ── dxmcp ── LAN / adb forward ── bridge HTTP :8791 ── LSPosed service ── target processes
                                                           │                                      │
                                                           └── MIUIX UI (status/targets/console)  └── hook engine (hot swap, dex eval, events)
```

- **App** (`app/`). Kotlin + Jetpack Compose + MIUIX. Ships the libxposed **API 102** module, the embedded HTTP bridge, the MIUIX UI and the foreground-service keep-alive.
- **MCP server** (`mcp-server/`). Python. Twenty-six tools: `dx_status`, `dx_targets`, `dx_scope`, `dx_hook`, `dx_unhook`, `dx_hooks`, `dx_eval`, `dx_load`, `dx_hot_reload`, `dx_events`, plus ten live-RE tools — `dx_find_class`, `dx_find_method`, `dx_find_field`, `dx_find_caller`, `dx_grep_strings`, `dx_class_hierarchy`, `dx_dump_class`, `dx_list_classloaders`, `dx_resolve_class`, `dx_trace_class`, and six native C/C++ tools — `dx_native_hook`, `dx_native_unhook`, `dx_native_hooks`, `dx_native_libs`, `dx_native_symbols`, `dx_native_read`.
- **Wire protocol.** Internal identifiers remain `DynamicXposed` / `dx_*`; the app is branded **Ami (網)**.

---

## Requirements

- Android 8.0+ device with **LSPosed ≥ 2.1.0** implementing libxposed **API 102**. Recommended: JingMatrix Vector 2.2+ (Zygisk or Zygote64 variant).
- Host: Python ≥ 3.10, `adb`, Android SDK (for `dx_eval` source compilation: `android.jar` + `d8`; env `DX_ANDROID_JAR` / `DX_D8` or autodetected from `$ANDROID_HOME`).

---

## Build

```bash
./gradlew :app:assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

## Manual setup (if you skipped `npx ami-setup`)

1. Install the APK. Enable **DynamicXposed** in your Xposed manager (Vector / LSPosed ≥ 2.1.0 / libxposed API 102).
2. Open the **Ami** app once. It binds the Xposed service, starts the bridge on `127.0.0.1:8791` and generates the auth token (Settings page → Auth Token).
3. On host, install the MCP server:
   ```bash
   pip install --user dynamicxposed-mcp    # or: pipx install dynamicxposed-mcp
   ```
   This adds the `dxmcp` CLI to `~/.local/bin`. From a checkout, `cd mcp-server && pip install -e .` works too.
4. Connect your MCP client (Claude Desktop, Codex, any MCP-speaking agent) to `dxmcp`:
   ```json
   {
     "mcpServers": {
       "dynamicxposed": {
         "command": "dxmcp",
         "env": {
           "DX_TOKEN": "<paste token from app>",
           "DX_HOST": "192.168.x.y",
           "DX_ADB": "/path/to/adb"
         }
       }
     }
   }
   ```
5. Optionally install the [skill file](skills/ami/SKILL.md) under your agent's skills directory so the AI has the full `dx_*` playbook (`~/.claude/skills/ami/`, `~/.codex/skills/ami/`, `~/.config/opencode/skills/ami/`). The `ami-setup` installer does all of this automatically.

---

## MCP tools

| Tool | Purpose |
|---|---|
| `dx_status` | Device state, framework info, bridge config |
| `dx_targets` | List live hook engines and scoped packages |
| `dx_scope` | Add / remove scoped packages (`mode=root` for instant via Vector CLI) |
| `dx_hook` | Install a hook — action = `log` / `spoof` / `modify_args` / `throw` / `count` |
| `dx_unhook` | Remove a hook by id |
| `dx_hooks` | List active hooks per process |
| `dx_eval` | Compile + send a Java payload, run inside the target process |
| `dx_load` | Load a `.js` Rhino recipe into one or more target processes |
| `dx_hot_reload` | Trigger libxposed API 102 `hotReloadModule` across targets |
| `dx_events` | Drain recent events (hook hits, logs, errors, eval results) |

---

## Verified on

<details>
<summary>Reference device</summary>

- Infinix GT 30 Pro (X6873)
- KernelSU + SukiSU Nova
- JingMatrix Vector 2.2, libxposed API 102
- Android 16

**Live-hook targets tested:** Settings, DeskClock, DANA v2.156.1, Shopee v3.88.15, GoPay v2.26.1.

</details>

---

## More screens

<div align="center">

| Status (full) | Settings · Bridge | Settings · About |
|:------:|:------:|:------:|
| <img src="docs/screens/02_status_mid.png" width="200"/> | <img src="docs/screens/07_settings_bridge.png" width="200"/> | <img src="docs/screens/08_settings_about.png" width="200"/> |

| Dark · Status | Dark · Settings | Launcher |
|:------:|:------:|:------:|
| <img src="docs/screens/10_status_dark.png" width="200"/> | <img src="docs/screens/09_settings_dark.png" width="200"/> | <img src="docs/screens/00_launcher_strip.png" width="200"/> |

</div>

---

## License

MIT. Contributions welcome. This is an independent tool by the Reverser.ID community; it is not affiliated with LSPosed, JingMatrix Vector, or any of the targeted applications.
