# Changelog

## v0.1.0 — 2027-01-01

First public release.

### App (`io.github.reverserid.ami`)

- libxposed **API 102** module targeting LSPosed ≥ 2.1.0 (JingMatrix Vector 2.2+ recommended).
- Embedded HTTP bridge on `127.0.0.1:8791` with bearer-token auth (rotatable from the UI).
- Foreground-service keep-alive so the bridge survives OEM hibernation on Infinix, Transsion, MIUI and ColorOS.
- MIUIX UI — sage-on-ivory monochrome palette, 22dp cards, adaptive light/dark. Four tabs:
  - **Status** — device role, framework version, bridge health, quick actions.
  - **Targets** — live engines per target process.
  - **Console** — streamed hook hits, logs, errors, eval results.
  - **Settings** — bridge config, scope, token rotation, about.
- In-module engine (`io.github.reverserid.ami.module.engine`):
  - Live hook install / replace / remove via libxposed `HookHandle`.
  - Rhino `.js` recipe runner with `hook({…, before, after})` DSL and `inv.replace`/`inv.throw`/`inv.throwAs` callbacks.
  - In-process Java eval (`.java` → host-side `javac`+`d8` → push → run inside target).
  - Module hot-reload via libxposed `hotReloadModule` across every hooked process.
- Dynamic scope via the Vector CLI on rooted devices; graceful fallback to `requestScope` on non-root.

### MCP server (`dynamicxposed-mcp` 0.1.0, PyPI)

- Eleven tools exposed over stdio MCP: `dx_status`, `dx_targets`, `dx_scope`, `dx_hook`, `dx_unhook`, `dx_hooks`, `dx_eval`, `dx_load`, `dx_hot_reload`, `dx_events`.
- Automatic `adb forward` fallback when `DX_HOST` points at a loopback but the device is only reachable over USB.
- Strict JSON schemas + descriptive tool prompts so agents don't have to guess the wire format.
- Ships `recipes/` with reference bypasses: `root_bypass.js`, `dana_root_bypass.js`, `gopay_root_bypass.js`, `log_crypto.json`, `trace_activities.json`.

### Agent integration

- New `ami-setup` npm installer (`npx ami-setup`) — one command installs the Python MCP server, wires the `dynamicxposed` MCP entry into every local AI agent (Claude Code, Codex, opencode, omp) and drops the Ami skill into each agent's skills dir.
- New skill at `skills/ami/` documenting every `dx_*` tool, every hook action, every recipe shape, and every known failure mode, in English. References live at `skills/ami/reference/`.

### Live-hook verified on

- Infinix GT 30 Pro (X6873), Android 16, KernelSU + SukiSU Nova, JingMatrix Vector 2.2.
- Target apps: Android Settings, DeskClock, DANA 2.156.1, Shopee 3.88.15, GoPay 2.26.1.
