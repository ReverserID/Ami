# DynamicXposed MCP Server (`dxmcp`)

Host-side Python MCP server (stdio transport) for DynamicXposed. Exposes Frida-style dynamic hooking, in-memory DEX evaluation, event streaming, scope management, and LSPosed API 102 hot-reload tools backed by the DynamicXposed Android HTTP bridge (default port `8791`).

## Install

```bash
cd mcp-server
python3 -m venv .venv
source .venv/bin/activate
pip install -e .
```

Requires Python >= 3.10 and the official `mcp` Python SDK.

## MCP Client Configuration

Add to your MCP client config (for example `claude_desktop_config.json` or another stdio MCP host):

```json
{
  "mcpServers": {
    "dynamicxposed": {
      "command": "python",
      "args": ["-m", "dxmcp.server"],
      "env": {
        "DX_TOKEN": "<token from DynamicXposed app UI>",
        "DX_SERIAL": "",
        "DX_PORT": "8791",
        "DX_HOST_PORT": "8791",
        "DX_ADB": "adb"
      }
    }
  }
}
```

If you installed into a dedicated virtualenv, set `"command"` to the absolute path of its `python` binary (e.g. `/path/to/mcp-server/.venv/bin/python`).

### Environment Variables

| Variable | Default | Description |
|---|---|---|
| `DX_TOKEN` | _(none)_ | Bridge auth token displayed in the DynamicXposed app UI (`X-DX-Token` header) |
| `DX_SERIAL` | _(none)_ | ADB device serial (`adb -s <serial>`); optional when one device is attached |
| `DX_PORT` | `8791` | Device-side DynamicXposed HTTP bridge port |
| `DX_HOST_PORT` | `DX_PORT` | Host-side `adb forward` local TCP port |
| `DX_ADB` | `adb` | Path to the `adb` executable |
| `DX_ANDROID_JAR` | autodetect | Path to `android.jar` for compiling `dx_eval(source=...)` payloads |
| `DX_D8` | autodetect | Path to Android `d8` executable for compiling `dx_eval(source=...)` payloads |

When `DX_ANDROID_JAR` / `DX_D8` are unset, `dxmcp` automatically picks the newest `$ANDROID_HOME/platforms/android-*/android.jar` and `$ANDROID_HOME/build-tools/*/d8`.

## Tools

| Tool | Signature / Purpose |
|---|---|
| `dx_status` | `dx_status()` — Framework info, LSPosed service binding, scope, bridge config, and registered engines |
| `dx_targets` | `dx_targets()` — Running LSPosed targets (`lspd`) and live hook engines (`alive` flag) |
| `dx_scope` | `dx_scope(action, packages=None)` — Manage LSPosed scope (`add`, `remove`, `list`); `add` triggers on-device LSPosed approval |
| `dx_hook` | `dx_hook(target, class_name, method="", kind="method", params=None, action="log", return_json=None, arg_mods=None, log_args=True, log_stack=False, once=False, priority=None, hook_id=None)` — Install or hot-replace a Java hook |
| `dx_unhook` | `dx_unhook(target, hook_id=None)` — Remove a specific hook by `hook_id`, or all hooks on matching targets when `hook_id=None` |
| `dx_hooks` | `dx_hooks(target="all")` — List active hooks and hit counts on matching targets |
| `dx_eval` | `dx_eval(target, source=None, dex_base64=None, class_name="DxPayload", args_json="[]", timeout_ms=15000)` — Compile and execute a Java snippet/class or precompiled DEX in target processes |
| `dx_events` | `dx_events(since_ts=0, limit=100, clear=False)` — Read or clear buffered `hook_hit`/`log`/`error`/`eval`/`system` events |
| `dx_hot_reload` | `dx_hot_reload(pid=None)` — Trigger LSPosed API 102 module hot-reload for one process or all live processes |

Target selectors accept dicts (`{"pid": 1234}`, `{"process": "com.example.app"}`, `{"package": "com.example.app"}`, `{"process": "*"}`) or shorthands (`1234`, `"1234"`, `"all"`, `"*"`, `"com.example.app"`).

## Device Setup

1. Install LSPosed >= 2.1.0 (API 102), enable the `DynamicXposed` module, and select target apps in scope.
2. Open the `DynamicXposed` app on the device so it binds to LSPosed and starts the embedded HTTP bridge on `127.0.0.1:8791`.
3. Copy the bridge token shown in the `DynamicXposed` app UI and set `DX_TOKEN` in your MCP server configuration.
4. Connect the device over USB debugging (or ADB over Wi-Fi) and verify `adb devices`. The server runs `adb [-s $DX_SERIAL] forward tcp:$DX_HOST_PORT tcp:$DX_PORT` automatically on the first tool call (you may also run `adb forward tcp:8791 tcp:8791` manually).
5. Call `dx_status` or `dx_targets` to confirm connectivity.

## Tests

Run the stdlib test suite against the built-in mock bridge and fake ADB stub (no physical device required):

```bash
python mcp-server/tests/test_server.py
```
