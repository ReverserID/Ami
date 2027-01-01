# dynamicxposed-mcp (`dxmcp`)

Host-side Python MCP server (stdio transport) for **[Ami](https://github.com/ReverserID/Ami)** — Frida-style dynamic hooking for LSPosed, driven by MCP. Exposes hook install / replace / remove, in-memory DEX evaluation, Rhino `.js` recipe loading, event streaming, scope management, and libxposed API 102 hot reload. Talks to the Ami Android app over HTTP (default port `8791`).

## Install

From PyPI:

```bash
pip install dynamicxposed-mcp
```

From source:

```bash
cd mcp-server && pip install -e .
```

Requires Python >= 3.10.

## MCP client configuration

Add to your MCP client config (for example `claude_desktop_config.json` or any stdio MCP host):

```json
{
  "mcpServers": {
    "dynamicxposed": {
      "command": "dxmcp",
      "env": {
        "DX_TOKEN": "<token from Ami app UI>",
        "DX_HOST": "192.168.x.y",
        "DX_ADB": "/path/to/adb"
      }
    }
  }
}
```

Prefer `"command": "python", "args": ["-m", "dxmcp.server"]` if you don't want to rely on the `dxmcp` console-script shim.

### Environment variables

| Variable | Default | Description |
|---|---|---|
| `DX_TOKEN` | *(none)* | Bridge auth token shown in the Ami app UI (`X-DX-Token` header). If token auth is disabled in the app, leave empty. |
| `DX_HOST` | *(none)* | Device IP when the bridge is in "Listen on all interfaces" mode. When set, dxmcp connects to `http://$DX_HOST:$DX_PORT` directly — no `adb forward` needed. |
| `DX_SERIAL` | *(none)* | ADB device serial (`adb -s <serial>`); optional when one device is attached. Ignored if `DX_HOST` is set. |
| `DX_PORT` | `8791` | Device-side bridge port. |
| `DX_HOST_PORT` | `DX_PORT` | Host-side `adb forward` local TCP port. Ignored if `DX_HOST` is set. |
| `DX_ADB` | `adb` | Path to the `adb` executable. |
| `DX_ANDROID_JAR` | autodetect | Path to `android.jar` for compiling `dx_eval(source=...)` payloads. |
| `DX_D8` | autodetect | Path to Android `d8` for compiling `dx_eval(source=...)` payloads. |

When `DX_ANDROID_JAR` / `DX_D8` are unset, `dxmcp` picks the newest `$ANDROID_HOME/platforms/android-*/android.jar` and `$ANDROID_HOME/build-tools/*/d8`.

## Tools

| Tool | Purpose |
|---|---|
| `dx_status` | Framework info, LSPosed service binding, scope, bridge config, registered engines |
| `dx_targets` | Running LSPosed targets (`lspd`) and live hook engines (`alive` flag) |
| `dx_scope` | Manage LSPosed scope (`add`, `remove`, `list`). `mode=root` uses the Vector CLI for instant scope without the approval dialog. |
| `dx_hook` | Install or hot-replace a Java hook (`log`, `spoof`, `modify_args`, `throw`, `count`) |
| `dx_unhook` | Remove a specific hook by `hook_id`, or every hook on matching targets when `hook_id=None` |
| `dx_hooks` | List active hooks and hit counts on matching targets |
| `dx_eval` | Compile and execute a Java snippet / class or precompiled DEX in the target process |
| `dx_load` | Load a `.js` Rhino recipe (Frida-style `hook({…, before, after})` DSL) into one or more target processes |
| `dx_hot_reload` | Trigger libxposed API 102 module hot reload for one process or all live processes |
| `dx_events` | Read or clear buffered `hook_hit` / `log` / `error` / `eval` / `system` events |

Target selectors accept dicts (`{"pid": 1234}`, `{"process": "com.example.app"}`, `{"package": "com.example.app"}`, `{"process": "*"}`) or shorthands (`1234`, `"1234"`, `"all"`, `"*"`, `"com.example.app"`).

## Shipped recipes

See [the repo](https://github.com/ReverserID/Ami/tree/master/mcp-server/recipes) for:

- `dana_root_bypass.js` — 10+ hook DANA root bypass (Runtime/File/SystemProperties/Build/PackageManager + Alibaba ariver/griver + DANA obfuscated helpers).
- `gopay_root_bypass.js` — 19 hook GoPay root bypass (same shared cloak layer + GoPay WebKit protobuf + DeviceInfoUtils emulator checks).
- `root_bypass.js`, `log_crypto.json`, `trace_activities.json` — generic demos.

Load with:

```python
dx_load(path="recipes/dana_root_bypass.js", target={"process": "id.dana"})
```

## Device setup

1. Install LSPosed ≥ 2.1.0 (libxposed API 102). Recommended: JingMatrix Vector 2.2+.
2. Enable the Ami module in your Xposed manager and select target apps in scope.
3. Open the Ami app once so it binds to LSPosed and starts the embedded HTTP bridge on `127.0.0.1:8791` (or `0.0.0.0:8791` if "Listen on all interfaces" is on).
4. Copy the bridge token shown on the Ami Status page and set `DX_TOKEN`.
5. For LAN mode: set `DX_HOST` to the device's LAN IP. For USB mode: connect the device via ADB and rely on auto `adb forward`.
6. Call `dx_status` or `dx_targets` to confirm connectivity.

## Tests

Standard library test suite against the built-in mock bridge and fake ADB stub (no device required):

```bash
python mcp-server/tests/test_server.py
```

## License

MIT. Part of the [ReverserID/Ami](https://github.com/ReverserID/Ami) project.
