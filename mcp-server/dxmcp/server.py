"""DynamicXposed host-side MCP server (stdio transport, PROTOCOL.md section 7)."""

import base64
import json
import os
import pathlib
from typing import Any, Literal, NoReturn

from .adb import AdbError, ensure_forward, vector_scope
from .bridge_client import BridgeClient, BridgeError, normalize_target
from .compiler import CompileError, compile_source_to_dex
from .re_probes import (
    FIND_CLASS_SOURCE,
    DUMP_CLASS_SOURCE,
    LIST_LOADERS_SOURCE,
    RESOLVE_CLASS_SOURCE,
    LIST_METHODS_SOURCE,
    FIND_METHOD_SOURCE,
    FIND_FIELD_SOURCE,
    GREP_STRINGS_SOURCE,
    CLASS_HIERARCHY_SOURCE,
)
from . import __version__

try:
    from mcp.server.mcpserver import MCPServer as _FastMCPLike
    from mcp.server.mcpserver.exceptions import ToolError
    _MCP_V2 = True
except ImportError:  # pragma: no cover - compatibility with mcp 1.x
    from mcp.server.fastmcp import FastMCP as _FastMCPLike
    from mcp.server.fastmcp.exceptions import ToolError
    _MCP_V2 = False

DEFAULT_PORT = 8791


def _parse_int_env(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if raw is None or not raw.strip():
        return default
    try:
        return int(raw.strip())
    except ValueError as exc:
        raise ValueError(f"Invalid integer env {name}={raw!r}") from exc


def _parse_optional_str_env(name: str) -> str | None:
    raw = os.environ.get(name)
    if raw is None or not raw.strip():
        return None
    return raw.strip()


def load_config() -> dict[str, Any]:
    """Read DynamicXposed MCP configuration from environment variables."""
    port = _parse_int_env("DX_PORT", DEFAULT_PORT)
    host_port = _parse_int_env("DX_HOST_PORT", port)
    return {
        "host": _parse_optional_str_env("DX_HOST"),
        "serial": _parse_optional_str_env("DX_SERIAL"),
        "port": port,
        "host_port": host_port,
        "token": _parse_optional_str_env("DX_TOKEN"),
        "adb_bin": (os.environ.get("DX_ADB") or "adb").strip(),
        "android_jar": _parse_optional_str_env("DX_ANDROID_JAR"),
        "d8_path": _parse_optional_str_env("DX_D8"),
    }


# Module-level config populated from environment at import time.
DX_SERIAL: str | None = _parse_optional_str_env("DX_SERIAL")
DX_HOST: str | None = _parse_optional_str_env("DX_HOST")
DX_PORT: int = _parse_int_env("DX_PORT", DEFAULT_PORT)
DX_HOST_PORT: int = _parse_int_env("DX_HOST_PORT", DX_PORT)
DX_TOKEN: str | None = _parse_optional_str_env("DX_TOKEN")
DX_ADB: str = (os.environ.get("DX_ADB") or "adb").strip()
DX_ANDROID_JAR: str | None = _parse_optional_str_env("DX_ANDROID_JAR")
DX_D8: str | None = _parse_optional_str_env("DX_D8")

_INSTRUCTIONS = (
    "DynamicXposed MCP server for Ami (live Android dynamic hooking over LSPosed API 102). "
    "Target selectors accept dicts like {\"pid\": 1234}, {\"process\": \"com.example.app\"}, "
    "{\"package\": \"com.example.app\"}, or {\"process\": \"*\"} (all live engines), plus "
    "shorthands: numeric pid (int or string), \"all\", or a process name string."
)

if _MCP_V2:
    mcp = _FastMCPLike("dynamicxposed", instructions=_INSTRUCTIONS, version=__version__)
else:  # pragma: no cover
    mcp = _FastMCPLike("dynamicxposed", instructions=_INSTRUCTIONS)

_bridge_ok: bool = False
_bridge_client: BridgeClient | None = None
_bridge_config_key: tuple[Any, ...] | None = None


def reset_bridge() -> None:
    """Reset cached bridge connection state (used when config changes or after errors)."""
    global _bridge_ok, _bridge_client, _bridge_config_key
    _bridge_ok = False
    _bridge_client = None
    _bridge_config_key = None


def ensure_bridge() -> tuple[BridgeClient, dict[str, Any]]:
    """Lazily establish adb port forward and verify GET /ping; cache success."""
    global _bridge_ok, _bridge_client, _bridge_config_key

    cfg = load_config()
    key = (cfg["host"], cfg["serial"], cfg["port"], cfg["host_port"], cfg["token"], cfg["adb_bin"])
    if _bridge_ok and _bridge_client is not None and _bridge_config_key == key:
        return _bridge_client, cfg

    if cfg["host"]:
        # Direct connection to the device bridge over the network (bind-all mode); no adb needed.
        base_url = f"http://{cfg['host']}:{cfg['port']}"
    else:
        try:
            ensure_forward(cfg["serial"], cfg["host_port"], cfg["port"], cfg["adb_bin"])
        except AdbError as exc:
            raise ToolError(f"ADB port forward failed: {exc}") from exc
        base_url = f"http://127.0.0.1:{cfg['host_port']}"

    client = BridgeClient(base_url, cfg["token"])
    try:
        pong = client.ping()
    except BridgeError as exc:
        reset_bridge()
        raise ToolError(
            f"Device bridge ping failed: {exc}. "
            + "Ensure the DynamicXposed app is open on the device and the HTTP bridge is enabled "
            + (
                f"(direct http://{cfg['host']}:{cfg['port']}, bind-all mode)"
                if cfg["host"]
                else f"(device port {cfg['port']}, adb forward mode)"
            )
            + ", and DX_TOKEN/DX_SERIAL/DX_HOST are configured."
        ) from exc

    if isinstance(pong, dict) and pong.get("pong") is False:
        reset_bridge()
        raise ToolError(f"Device bridge responded to /ping without pong=true: {json.dumps(pong)}")

    _bridge_client = client
    _bridge_config_key = key
    _bridge_ok = True
    return client, cfg


def _fmt_json(data: Any) -> str:
    return json.dumps(data, indent=1, ensure_ascii=False)


def _bridge_error_to_tool_error(context: str, exc: Exception) -> NoReturn:
    if isinstance(exc, BridgeError):
        if exc.status is None:
            reset_bridge()
            hint = (
                " (check that DynamicXposed app is running on the device, bridge is enabled, "
                "and adb forward is active)"
            )
        elif exc.status == 401:
            hint = " (unauthorized: verify DX_TOKEN matches the token shown in the DynamicXposed app UI)"
        elif exc.status == 503:
            hint = " (LSPosed service not bound: open DynamicXposed app and confirm the module is enabled in LSPosed)"
        else:
            hint = ""
        raise ToolError(f"{context}: {exc}{hint}") from exc
    if isinstance(exc, AdbError):
        reset_bridge()
        raise ToolError(f"{context}: {exc}") from exc
    if isinstance(exc, CompileError):
        raise ToolError(f"{context}: {exc}") from exc
    raise ToolError(f"{context}: {exc}") from exc


def _register_tool(fn: Any) -> Any:
    if _MCP_V2:
        return mcp.tool(structured_output=False)(fn)
    return mcp.tool()(fn)


@_register_tool
def dx_status() -> str:
    """Get DynamicXposed bridge status: LSPosed framework info, service binding state, configured scope, bridge settings, and registered live hook engines. Call this first to verify device connectivity and attached processes."""
    try:
        client, _ = ensure_bridge()
        return _fmt_json(client.status())
    except Exception as exc:
        _bridge_error_to_tool_error("dx_status failed", exc)


@_register_tool
def dx_targets() -> str:
    """List running target apps reported by LSPosed (`lspd`) and all registered DynamicXposed hook engines with `pid`, `process`, `package`, and `alive` flag. Use returned pids/process names as target selectors in other tools."""
    try:
        client, _ = ensure_bridge()
        return _fmt_json(client.targets())
    except Exception as exc:
        _bridge_error_to_tool_error("dx_targets failed", exc)


@_register_tool
def dx_scope(
    action: Literal["add", "remove", "list"],
    packages: list[str] | None = None,
    mode: Literal["auto", "root", "request"] = "auto",
) -> str:
    """Manage the LSPosed module scope (target packages hooked by DynamicXposed).

    mode="root" edits the scope directly through the Vector root CLI on a rooted device — instant,
    no on-device approval dialog. mode="request" uses the official libxposed requestScope API, which
    shows an approval dialog on the device (may take up to 30s; the user must tap allow).
    mode="auto" (default) tries the root CLI first and falls back to requestScope.
    action="list" returns the current scope; "add"/"remove" require `packages` like ['com.example.target'].
    Note: newly added apps get injected on their next process start — force-stop and relaunch the app."""
    act = str(action).strip().lower()
    pkgs = [p.strip() for p in (packages or []) if isinstance(p, str) and p.strip()]
    if act not in ("add", "remove", "list"):
        raise ToolError(f"dx_scope failed: invalid action {action!r}; expected 'add', 'remove', or 'list'.")
    if act in ("add", "remove") and not pkgs:
        raise ToolError(f"dx_scope failed: action={act!r} requires a non-empty 'packages' list.")

    cfg = load_config()
    module_pkg = os.environ.get("DX_MODULE_PKG", "io.github.reverserid.ami").strip() or "io.github.reverserid.ami"
    cli_path = _parse_optional_str_env("DX_VECTOR_CLI")

    def _root() -> dict[str, Any]:
        return vector_scope(
            "remove" if act == "remove" else act,
            pkgs,
            module_pkg,
            serial=cfg["serial"],
            adb_bin=cfg["adb_bin"],
            cli_path=cli_path,
        )

    root_error: Exception | None = None
    if mode in ("root", "auto"):
        try:
            return _fmt_json(_root())
        except AdbError as exc:
            root_error = exc
            if mode == "root":
                raise ToolError(f"dx_scope (root) failed: {exc}") from exc

    try:
        client, _ = ensure_bridge()
        if act == "list":
            resp = client.scope()
        elif act == "add":
            resp = client.scope(add=pkgs)
        else:
            resp = client.scope(remove=pkgs)
        if root_error is not None and isinstance(resp, dict):
            resp = {**resp, "note": f"root CLI unavailable ({root_error}); used official requestScope API"}
        return _fmt_json(resp)
    except Exception as exc:
        _bridge_error_to_tool_error("dx_scope failed", exc)


@_register_tool
def dx_hook(
    target: dict[str, Any] | int | str,
    class_name: str,
    method: str = "",
    kind: Literal["method", "ctor"] = "method",
    params: list[str] | None = None,
    action: Literal["log", "spoof", "modify_args", "throw", "count"] = "log",
    return_json: str | None = None,
    arg_mods: dict[str, Any] | None = None,
    log_args: bool = True,
    log_stack: bool = False,
    once: bool = False,
    priority: int | None = None,
    hook_id: str | None = None,
    when_this_contains: list[str] | None = None,
    when_arg_contains: dict[str, list[str]] | None = None,
) -> str:
    """Install or hot-replace a Java method/constructor hook in target processes. Target accepts dicts like `{"pid": 1234}`, `{"process": "com.example.target"}`, `{"package": "com.example.target"}`, `{"process": "*"}`, or shorthands (`4242`, `"all"`, `"com.example.target"`). Reusing an existing `hook_id` atomically replaces the old hook; `action` is one of `log`, `spoof` (requires JSON literal `return_json` such as `'true'` or `'"val"'`), `modify_args` (requires `arg_mods` such as `{"0": "hacked"}`), `throw`, or `count`; `params=None` hooks all overloads."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        cls = class_name.strip()
        if not cls:
            raise ValueError("class_name cannot be empty.")

        norm_kind = str(kind).strip().lower()
        if norm_kind not in ("method", "ctor"):
            raise ValueError(f"Invalid kind {kind!r}; expected 'method' or 'ctor'.")

        meth = method.strip() if isinstance(method, str) else ""
        if norm_kind == "method" and not meth:
            raise ValueError("method name is required when kind='method' (use kind='ctor' for constructors).")

        norm_action = str(action).strip().lower()
        if norm_action not in ("log", "spoof", "modify_args", "throw", "count"):
            raise ValueError(
                f"Invalid action {action!r}; expected one of 'log', 'spoof', 'modify_args', 'throw', 'count'."
            )

        spec: dict[str, Any] = {
            "class": cls,
            "kind": norm_kind,
            "action": norm_action,
            "logArgs": bool(log_args),
            "logStack": bool(log_stack),
            "logResult": True,
            "once": bool(once),
        }
        if norm_kind == "method":
            spec["method"] = meth
        elif meth:
            spec["method"] = meth

        if hook_id is not None and str(hook_id).strip():
            spec["id"] = str(hook_id).strip()
        if params is not None:
            spec["params"] = [str(p).strip() for p in params if str(p).strip()]

        if return_json is not None:
            if norm_action == "spoof":
                try:
                    json.loads(return_json)
                except json.JSONDecodeError as exc:
                    raise ValueError(
                        f"return_json must be a valid JSON literal when action='spoof' "
                        f"(e.g. 'true', '42', '\"text\"', 'null'), got {return_json!r}"
                    ) from exc
            spec["returnJson"] = return_json
        elif norm_action == "spoof":
            raise ValueError("action='spoof' requires return_json (a JSON literal such as 'true' or '\"val\"').")

        if arg_mods is not None:
            if not isinstance(arg_mods, dict):
                raise ValueError("arg_mods must be a dict mapping argument index strings to replacement values.")
            spec["argMods"] = {str(k): v for k, v in arg_mods.items()}
        elif norm_action == "modify_args":
            raise ValueError("action='modify_args' requires a non-empty arg_mods dict, e.g. {'0': 'newValue'}.")

        if priority is not None:
            if isinstance(priority, bool) or not isinstance(priority, int):
                raise ValueError(f"priority must be an integer 0..100, got {priority!r}")
            if not (0 <= priority <= 100):
                raise ValueError(f"priority must be between 0 and 100, got {priority}")
            spec["priority"] = priority

        if when_this_contains is not None:
            if not isinstance(when_this_contains, list) or not all(isinstance(s, str) for s in when_this_contains):
                raise ValueError("when_this_contains must be a list of strings")
            spec["whenThisContains"] = list(when_this_contains)
        if when_arg_contains is not None:
            if not isinstance(when_arg_contains, dict):
                raise ValueError("when_arg_contains must be a dict mapping arg-index strings to list of substrings")
            clean: dict[str, list[str]] = {}
            for k, v in when_arg_contains.items():
                if not isinstance(v, list) or not all(isinstance(s, str) for s in v):
                    raise ValueError(f"when_arg_contains[{k}] must be a list of strings")
                clean[str(k)] = list(v)
            spec["whenArgContains"] = clean

        return _fmt_json(client.hook(norm_target, spec))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_hook failed", exc)


@_register_tool
def dx_unhook(
    target: dict[str, Any] | int | str,
    hook_id: str | None = None,
) -> str:
    """Remove a hook by `hook_id` (or remove all hooks on matching engines when `hook_id` is null/omitted) from target processes. Target accepts dicts like `{"pid": 1234}`, `{"process": "com.example.target"}`, `{"process": "*"}`, `{"package": "com.example.target"}`, or shorthands (`4242`, `"all"`, `"com.example.target"`)."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        hid = hook_id.strip() if isinstance(hook_id, str) and hook_id.strip() else None
        if hid is None:
            return _fmt_json(client.cmd(norm_target, "unhook_all"))
        return _fmt_json(client.unhook(norm_target, hid))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_unhook failed", exc)


@_register_tool
def dx_hooks(
    target: dict[str, Any] | int | str = "all",
) -> str:
    """List active hooks and their hit counts on matching target engines. Target accepts dicts like `{"pid": 1234}`, `{"process": "com.example.target"}`, `{"process": "*"}`, `{"package": "com.example.target"}`, or shorthands (`4242`, `"all"`, `"com.example.target"`)."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        return _fmt_json(client.hooks(norm_target))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_hooks failed", exc)


@_register_tool
def dx_eval(
    target: dict[str, Any] | int | str,
    source: str | None = None,
    dex_base64: str | None = None,
    class_name: str = "DxPayload",
    args_json: str = "[]",
    timeout_ms: int = 15000,
) -> str:
    """Load and run Java code inside target app processes (in-memory DEX eval). Pass either `source` (Java statements snippet auto-wrapped into `public class DxPayload { public static String run(Context ctx, String argsJson) throws Exception { ... } }`, or a full `DxPayload` class, compiled on host via javac+d8) or precompiled `dex_base64`. Target accepts dicts like `{"pid": 1234}`, `{"process": "com.example.target"}`, `{"process": "*"}`, or shorthands (`4242`, `"all"`, `"com.example.target"`)."""
    try:
        client, cfg = ensure_bridge()
        norm_target = normalize_target(target)

        has_source = source is not None
        has_dex = dex_base64 is not None
        if not has_source and not has_dex:
            raise ValueError("Provide either 'source' (Java code/snippet) or 'dex_base64'.")
        if has_source and has_dex:
            raise ValueError("Provide only one of 'source' or 'dex_base64', not both.")

        if not isinstance(args_json, str):
            raise ValueError("args_json must be a JSON-encoded string (default '[]').")
        try:
            json.loads(args_json)
        except json.JSONDecodeError as exc:
            raise ValueError(f"args_json must be valid JSON text, got {args_json!r}") from exc

        if isinstance(timeout_ms, bool) or not isinstance(timeout_ms, int) or timeout_ms <= 0:
            raise ValueError(f"timeout_ms must be a positive integer, got {timeout_ms!r}")

        cls_name = class_name.strip() if isinstance(class_name, str) else ""
        if not cls_name:
            raise ValueError("class_name cannot be empty.")

        if has_source:
            compiled_b64 = compile_source_to_dex(
                source,
                android_jar=cfg["android_jar"],
                d8_path=cfg["d8_path"],
                class_name=cls_name,
            )
        else:
            assert dex_base64 is not None
            compiled_b64 = dex_base64.strip()
            if not compiled_b64:
                raise ValueError("dex_base64 cannot be empty.")

        return _fmt_json(
            client.eval(
                norm_target,
                compiled_b64,
                class_name=cls_name,
                method="run",
                args_json=args_json,
                timeout_ms=timeout_ms,
            )
        )
    except Exception as exc:
        _bridge_error_to_tool_error("dx_eval failed", exc)


@_register_tool
def dx_load(
    path: str,
    target: dict[str, Any] | int | str = "*",
    id_prefix: str | None = None,
    args_json: str = "[]",
    timeout_ms: int = 15000,
) -> str:
    """Load a script/recipe file into target processes. One file = one call.

    Supported file types (by extension):
      - `.json`: Recipe with `{"name": "...", "hooks": [spec, ...], "eval": "optional java"}`.
        Each hook spec matches dx_hook fields (class, method, action, whenThisContains, whenArgContains, etc.).
        Hook ids are auto-prefixed with the recipe name (or `id_prefix`) to avoid collisions
        across recipes, so `{"id": "file_exists"}` in `root_bypass.json` installs as
        `root_bypass.file_exists`. Partial failures do not abort: each hook result is reported
        individually. After hooks install, the optional top-level `eval` field (Java source) is
        compiled on-host and run in-process.
      - `.java`: Pure Java source, compiled+evaluated the same way as dx_eval (returns a String).
      - `.js`: JavaScript with `hook(...)` and `before/after` callbacks, runs embedded via Rhino.
      - `.dex`: Pre-compiled DEX whose first class defines `static String run(Context, String)`.
        Use `--class_name` via dx_eval for anything more exotic.

    Example recipes ship under `mcp-server/recipes/` (e.g. `root_bypass.json`). Target accepts
    dicts like `{"pid": 1234}`, `{"process": "com.example.target"}`, `{"process": "*"}`, or
    shorthands (`4242`, `"all"`, `"com.example.target"`)."""
    try:
        client, cfg = ensure_bridge()
        norm_target = normalize_target(target)

        file = pathlib.Path(path).expanduser()
        if not file.is_absolute():
            file = (pathlib.Path.cwd() / file).resolve()
        if not file.is_file():
            raise ValueError(f"file not found: {file}")
        ext = file.suffix.lower()

        if ext == ".json":
            try:
                recipe = json.loads(file.read_text())
            except json.JSONDecodeError as exc:
                raise ValueError(f"recipe {file.name} is not valid JSON: {exc}") from exc
            if not isinstance(recipe, dict):
                raise ValueError("recipe root must be a JSON object")
            name = str(recipe.get("name") or file.stem).strip() or file.stem
            hooks = recipe.get("hooks", [])
            if not isinstance(hooks, list):
                raise ValueError("recipe.hooks must be a JSON array")
            prefix_raw = id_prefix if id_prefix is not None else name
            prefix = str(prefix_raw).strip()
            report: dict[str, Any] = {
                "recipe": name,
                "file": str(file),
                "target": norm_target,
                "hooks": [],
                "eval": None,
            }
            for idx, spec in enumerate(hooks):
                if not isinstance(spec, dict):
                    report["hooks"].append({
                        "index": idx,
                        "ok": False,
                        "error": "hook spec must be a JSON object",
                    })
                    continue
                spec_out = dict(spec)
                base_id = str(spec_out.get("id") or f"h{idx}").strip()
                spec_out["id"] = f"{prefix}.{base_id}" if prefix else base_id
                try:
                    r = client.hook(norm_target, spec_out)
                except Exception as exc:
                    report["hooks"].append({
                        "id": spec_out["id"],
                        "ok": False,
                        "error": str(exc),
                    })
                    continue
                report["hooks"].append({"id": spec_out["id"], "result": r})

            eval_src = recipe.get("eval")
            if isinstance(eval_src, str) and eval_src.strip():
                try:
                    compiled_b64 = compile_source_to_dex(
                        eval_src,
                        android_jar=cfg["android_jar"],
                        d8_path=cfg["d8_path"],
                        class_name="DxPayload",
                    )
                    report["eval"] = client.eval(
                        norm_target,
                        compiled_b64,
                        class_name="DxPayload",
                        method="run",
                        args_json=args_json,
                        timeout_ms=timeout_ms,
                    )
                except Exception as exc:
                    report["eval"] = {"ok": False, "error": str(exc)}
            return _fmt_json(report)

        if ext == ".java":
            source = file.read_text()
            if not source.strip():
                raise ValueError(f"java script {file.name} is empty")
            compiled_b64 = compile_source_to_dex(
                source,
                android_jar=cfg["android_jar"],
                d8_path=cfg["d8_path"],
                class_name="DxPayload",
            )
            return _fmt_json(
                client.eval(
                    norm_target,
                    compiled_b64,
                    class_name="DxPayload",
                    method="run",
                    args_json=args_json,
                    timeout_ms=timeout_ms,
                )
            )

        if ext == ".js":
            source = file.read_text()
            if not source.strip():
                raise ValueError(f"js script {file.name} is empty")
            prefix_raw = id_prefix if id_prefix is not None else file.stem
            prefix = str(prefix_raw).strip()
            return _fmt_json(
                client.load_js(
                    norm_target,
                    source,
                    prefix=prefix,
                    timeout_ms=timeout_ms,
                )
            )

        if ext == ".dex":
            raw = file.read_bytes()
            if not raw:
                raise ValueError(f"dex file {file.name} is empty")
            return _fmt_json(
                client.eval(
                    norm_target,
                    base64.b64encode(raw).decode("ascii"),
                    class_name="DxPayload",
                    method="run",
                    args_json=args_json,
                    timeout_ms=timeout_ms,
                )
            )

        raise ValueError(
            f"unsupported file extension {ext!r}; "
            "use .json (recipe), .js (JS recipe), .java (eval source), or .dex (precompiled)"
        )
    except Exception as exc:
        _bridge_error_to_tool_error("dx_load failed", exc)


@_register_tool
def dx_events(
    since_ts: int = 0,
    limit: int = 100,
    clear: bool = False,
) -> str:
    """Read buffered hook_hit/log/error/eval/system events from the bridge ring buffer (`since_ts` is exclusive event timestamp ms, default last `limit` events), or clear all buffered events when `clear=True`."""
    try:
        client, _ = ensure_bridge()
        if clear:
            return _fmt_json(client.clear_events())
        if isinstance(since_ts, bool) or not isinstance(since_ts, int) or since_ts < 0:
            raise ValueError(f"since_ts must be a non-negative integer, got {since_ts!r}")
        if isinstance(limit, bool) or not isinstance(limit, int) or limit <= 0:
            raise ValueError(f"limit must be a positive integer, got {limit!r}")
        return _fmt_json(client.events(since=since_ts, limit=limit))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_events failed", exc)


@_register_tool
def dx_hot_reload(pid: int | None = None) -> str:
    """Trigger LSPosed API 102 module hot-reload for a single target process (`pid=1234`) or all live target processes (`pid=None`). Returns per-process reload status (`SUCCEEDED`, `FAILED`, `UNSUPPORTED`, `IN_PROGRESS`, or `PROCESS_DIED`)."""
    try:
        client, _ = ensure_bridge()
        if pid is not None:
            if isinstance(pid, bool) or not isinstance(pid, int) or pid <= 0:
                raise ValueError(f"pid must be a positive integer or None, got {pid!r}")
        return _fmt_json(client.hot_reload(pid=pid))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_hot_reload failed", exc)




def _run_probe(target: Any, source: str, args: dict[str, Any]) -> Any:
    """Compile a probe-Java `DxPayload` class on the host, run it inside the target, parse result JSON."""
    client, cfg = ensure_bridge()
    norm_target = normalize_target(target)
    dex_b64 = compile_source_to_dex(
        source,
        android_jar=cfg["android_jar"],
        d8_path=cfg["d8_path"],
        class_name="DxPayload",
    )
    raw = client.eval(
        norm_target,
        dex_b64,
        class_name="DxPayload",
        method="run",
        args_json=json.dumps(args, ensure_ascii=False),
        timeout_ms=30000,
    )
    return raw


def _parse_probe_result(resp: Any) -> Any:
    """Normalise eval/cmd responses so tools above see a uniform per-engine dict.

    The device returns one of:
      - `{"results": [{pid, ok, data: {result, logs}}, ...]}` (fan-out from /eval).
      - `{engine_key: {result, error, elapsed_ms}, ...}` (legacy shape).

    In both cases `result` is a JSON string that the DxPayload emitted; parse it to
    an object. Returns `{engine_key: {...parsed body}}` keyed by pid (new) or by
    the original key (legacy). Non-dict responses pass through.
    """
    if not isinstance(resp, dict):
        return resp

    # New cmd/eval shape: {"results": [{pid, ok, data, error}, ...]}
    if "results" in resp and isinstance(resp["results"], list):
        out: dict[str, Any] = {}
        for entry in resp["results"]:
            if not isinstance(entry, dict):
                continue
            pid = entry.get("pid")
            key = f"pid:{pid}" if pid is not None else entry.get("id", f"idx{len(out)}")
            body: dict[str, Any] = {}
            data = entry.get("data") if isinstance(entry.get("data"), dict) else {}
            r = data.get("result") if isinstance(data, dict) else None
            if isinstance(r, str) and r.strip():
                try:
                    body["result"] = json.loads(r)
                except (json.JSONDecodeError, TypeError):
                    body["result"] = r
            elif r is not None:
                body["result"] = r
            # Copy common fields for caller visibility.
            for k in ("ok", "error", "elapsed_ms", "ts"):
                if k in entry and entry[k] is not None:
                    body[k] = entry[k]
            if "logs" in data and data["logs"]:
                body["logs"] = data["logs"]
            out[key] = body
        return out

    # Legacy shape: direct engine-keyed dict.
    out = {}
    for engine_key, body in resp.items():
        if not isinstance(body, dict):
            out[engine_key] = body
            continue
        parsed = dict(body)
        r = body.get("result")
        if isinstance(r, str) and r.strip():
            try:
                parsed["result"] = json.loads(r)
            except (json.JSONDecodeError, TypeError):
                pass
        out[engine_key] = parsed
    return out


@_register_tool
def dx_find_class(
    target: dict[str, Any] | int | str,
    needle: str,
    limit: int = 50,
    dex: bool = True,
) -> str:
    """Search every ClassLoader inside the target process for classes whose FQN contains `needle` (case-insensitive substring). Set `dex=True` (default) to scan every DEX file in the app (complete, slightly slower); `dex=False` only returns already-loaded classes (faster, but misses unused code). Returns per-engine `{loaders_seen, classes:[...], truncated}`. Use this FIRST when the user says "hook the root check" but you don't know the class name — search for `root`, `isRooted`, `jailbreak`, `security`, etc."""
    try:
        resp = _run_probe(target, FIND_CLASS_SOURCE, {
            "needle": str(needle),
            "limit": int(limit),
            "dex": bool(dex),
        })
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_find_class failed", exc)


@_register_tool
def dx_find_method(
    target: dict[str, Any] | int | str,
    needle: str,
    class_filter: str = "",
    limit: int = 100,
    inherited: bool = False,
    include_ctors: bool = False,
    scan_cap: int = 20000,
) -> str:
    """Search EVERY class in the target app for methods whose name contains `needle` (case-insensitive substring). Optional `class_filter` narrows the class FQNs scanned (also a case-insensitive substring) — use it when the needle is common (like "check" or "get") to avoid scanning everything. Safe against static-init side effects: classes are loaded with `Class.forName(…, initialize=false, loader)` so `<clinit>` never runs. `scan_cap` (default 20000) caps the number of classes inspected so a huge app does not time out; raise it for monsters. Returns per-engine `{classes_scanned, classes_loaded, classes_failed, hits_count, truncated, hits:[{class, method, returns, params, modifiers, ...}, ...]}`. Ideal when you know a method name like `isRooted` or `checkIntegrity` but have no idea which class owns it. `include_ctors=True` also reports constructors whose owning class name matches the needle."""
    try:
        resp = _run_probe(target, FIND_METHOD_SOURCE, {
            "methodNeedle": str(needle),
            "classFilter": str(class_filter or ""),
            "limit": int(limit),
            "scanCap": int(scan_cap),
            "inherited": bool(inherited),
            "includeCtors": bool(include_ctors),
        })
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_find_method failed", exc)


@_register_tool
def dx_dump_class(
    target: dict[str, Any] | int | str,
    class_name: str,
    inherited: bool = False,
) -> str:
    """Reflectively dump a class inside the target: modifiers, superclass, interfaces, every constructor, every method (with parameter types), every declared field. The output is everything you need to build subsequent `dx_hook` calls: the FQN, the exact `method`, and the `params` list. Set `inherited=True` to include methods inherited from superclasses (uses `getMethods()` instead of `getDeclaredMethods()`)."""
    try:
        resp = _run_probe(target, DUMP_CLASS_SOURCE, {
            "class": str(class_name),
            "inherited": bool(inherited),
        })
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_dump_class failed", exc)


@_register_tool
def dx_list_classloaders(target: dict[str, Any] | int | str) -> str:
    """List every ClassLoader visible from the target process's application context, walking up the parent chain. For each loader: its Java class, identity repr, and (for BaseDexClassLoader subclasses) the DEX file paths it covers. Use to debug plugin/split-APK class loading, to pick the right loader when a class is not found on the primary one, or to confirm dynamic code was actually loaded."""
    try:
        resp = _run_probe(target, LIST_LOADERS_SOURCE, {})
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_list_classloaders failed", exc)


@_register_tool
def dx_resolve_class(
    target: dict[str, Any] | int | str,
    class_name: str,
) -> str:
    """Find which ClassLoader in the target can load the given FQN and report basic metadata (its `actual_loader` — useful when the class itself lives under a loader different from the one that resolved it, which is common for plugin systems). Call before a `dx_hook` that is failing with ClassNotFoundException."""
    try:
        resp = _run_probe(target, RESOLVE_CLASS_SOURCE, {"class": str(class_name)})
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_resolve_class failed", exc)


@_register_tool
def dx_trace_class(
    target: dict[str, Any] | int | str,
    class_name: str,
    inherited: bool = False,
    log_stack: bool = False,
    include_constructors: bool = True,
    id_prefix: str = "trace",
) -> str:
    """Install a probe hook on every method (and optionally every constructor) of `class_name` in the target: `action=log, log_args=True`. Every call produces a `hook_hit` event in `dx_events` with the invoked method, arg repr, return repr, and (if `log_stack=True`) the full Java stack. Use to learn what a class does at runtime without touching source: load the app, trigger the flow, read `dx_events`. Remove all later with `dx_unhook` (leave `hook_id` empty). `inherited=True` also hooks methods the class inherits from its superclasses. Returns `{class, installed, failed, hook_ids}` per engine."""
    try:
        client, cfg = ensure_bridge()
        norm_target = normalize_target(target)
        # Step 1: enumerate methods + constructors via probe.
        list_resp = _run_probe(target, LIST_METHODS_SOURCE, {
            "class": str(class_name),
            "inherited": bool(inherited),
            "skipBridge": True,
        })
        list_parsed = _parse_probe_result(list_resp)

        outcomes: dict[str, Any] = {}
        for engine_key, body in (list_parsed or {}).items():
            engine_out: dict[str, Any] = {"class": class_name}
            res = body.get("result") if isinstance(body, dict) else None
            if not isinstance(res, dict) or "methods" not in res:
                engine_out["error"] = res if res else body.get("error", "probe failed")
                outcomes[engine_key] = engine_out
                continue

            installed: list[dict[str, Any]] = []
            failed: list[dict[str, Any]] = []
            resolved_class = res.get("class", class_name)

            methods_list = res.get("methods", []) or []
            ctor_list = res.get("constructors", []) if include_constructors else []

            # Target selector for THIS engine only.
            engine_target: dict[str, Any] | str
            if isinstance(norm_target, dict) and norm_target.get("process") == "*":
                # Fan-out probe returns a result per engine, but hook still needs a per-pid selector.
                try:
                    pid = int(engine_key.split(":")[-1])
                    engine_target = {"pid": pid}
                except (ValueError, IndexError):
                    engine_target = engine_key
            else:
                engine_target = norm_target

            def _build_spec(
                kind_: str,
                method_name: str,
                ptypes: list[str],
                hook_id_str: str,
            ) -> dict[str, Any]:
                return {
                    "class": resolved_class,
                    "kind": kind_,
                    "method": method_name,
                    "params": ptypes,
                    "action": "log",
                    "logArgs": True,
                    "logStack": bool(log_stack),
                    "logResult": True,
                    "once": False,
                    "id": hook_id_str,
                }

            for m in methods_list:
                name = m.get("name")
                params = m.get("params") or []
                if not name:
                    continue
                safe_params = "_".join(params).replace(".", "_").replace("$", "_")[:64]
                hook_id = f"{id_prefix}_{resolved_class}_{name}_{safe_params}"
                spec = _build_spec("method", name, list(params), hook_id)
                try:
                    client.hook(engine_target, spec)
                    installed.append({"method": name, "params": params, "hook_id": hook_id})
                except Exception as exc:
                    failed.append({"method": name, "params": params, "error": str(exc)})

            for cparams in ctor_list:
                safe_params = "_".join(cparams).replace(".", "_").replace("$", "_")[:64]
                hook_id = f"{id_prefix}_{resolved_class}_ctor_{safe_params}"
                spec = _build_spec("ctor", "<init>", list(cparams), hook_id)
                try:
                    client.hook(engine_target, spec)
                    installed.append({"ctor": True, "params": cparams, "hook_id": hook_id})
                except Exception as exc:
                    failed.append({"ctor": True, "params": cparams, "error": str(exc)})

            engine_out["installed"] = installed
            engine_out["failed"] = failed
            outcomes[engine_key] = engine_out
        return _fmt_json(outcomes)
    except Exception as exc:
        _bridge_error_to_tool_error("dx_trace_class failed", exc)



import time as _time_mod


@_register_tool
def dx_find_field(
    target: dict[str, Any] | int | str,
    needle: str,
    class_filter: str = "",
    limit: int = 100,
    scan_cap: int = 20000,
) -> str:
    """Search EVERY class in the target app for fields whose name contains `needle` (case-insensitive substring). Same safe `Class.forName(…, initialize=false)` pattern as `dx_find_method`. Use when you have to track a value like `authToken`, `sessionId`, `isRooted`, `encryptionKey` across the app. Returns per-engine `{classes_scanned, classes_loaded, classes_failed, hits_count, truncated, hits:[{class, field, type, modifiers}, ...]}`. Use `class_filter` to narrow a common needle."""
    try:
        resp = _run_probe(target, FIND_FIELD_SOURCE, {
            "fieldNeedle": str(needle),
            "classFilter": str(class_filter or ""),
            "limit": int(limit),
            "scanCap": int(scan_cap),
        })
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_find_field failed", exc)


@_register_tool
def dx_grep_strings(
    target: dict[str, Any] | int | str,
    needle: str,
    case_sensitive: bool = False,
    limit: int = 200,
    min_len: int = 1,
    max_len: int = 4096,
) -> str:
    """Grep every `public static final String` constant loaded by the target app for `needle` (substring; case-insensitive by default). Fast — no class initialization. Ideal for finding URLs, error messages, obfuscated tag literals, hardcoded keys, reflection-target names, feature flags. Returns per-engine `{needle, case_sensitive, strings_scanned, hits_count, truncated, hits:[{class, field, value}, ...]}`. Narrow false-positives with `min_len` / `max_len` — crypto keys usually 16..64, URLs 10..200, etc."""
    try:
        if not needle or not str(needle).strip():
            raise ValueError("needle cannot be empty")
        resp = _run_probe(target, GREP_STRINGS_SOURCE, {
            "needle": str(needle),
            "caseSensitive": bool(case_sensitive),
            "limit": int(limit),
            "minLen": int(min_len),
            "maxLen": int(max_len),
        })
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_grep_strings failed", exc)


@_register_tool
def dx_class_hierarchy(
    target: dict[str, Any] | int | str,
    class_name: str,
) -> str:
    """Full inheritance tree of a class: super-chain up to `java.lang.Object` (each level with its directly-implemented interfaces), plus a flat list of all interfaces transitively implemented, plus booleans `is_interface`, `is_abstract`, `is_final`. Use to pick a better hook point (often a base class hook covers many subclasses), or to find the interface the target app actually programs against."""
    try:
        resp = _run_probe(target, CLASS_HIERARCHY_SOURCE, {"class": str(class_name)})
        return _fmt_json(_parse_probe_result(resp))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_class_hierarchy failed", exc)


@_register_tool
def dx_find_caller(
    target: dict[str, Any] | int | str,
    class_name: str,
    method: str,
    params: list[str] | None = None,
    wait_ms: int = 5000,
    hook_id: str | None = None,
    keep_hook: bool = False,
    max_callers: int = 50,
) -> str:
    """Find who calls a given method. Installs a probe hook with `log_stack=True` on `class_name.method`, waits `wait_ms` milliseconds for the user to trigger the flow, reads the event ring buffer, and returns every unique top-of-stack caller frame. Use when you know a method fires but not who calls it (typical: "bypass every root check" — find the invocation point). If `keep_hook=False` (default) the probe is removed before returning, so the target stays clean. `params` disambiguates overloads; leave None to hook all. Returns per-engine `{hook_id, hits, unique_callers:[{frame, count}, ...]}`. Pair with `dx_find_method` to build the (class, method) tuple first."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)

        hid = (hook_id.strip() if isinstance(hook_id, str) and hook_id.strip()
               else f"findcaller_{class_name}_{method}_{int(_time_mod.time() * 1000)}")
        spec: dict[str, Any] = {
            "class": str(class_name),
            "kind": "method",
            "method": str(method),
            "action": "log",
            "logArgs": True,
            "logStack": True,
            "logResult": True,
            "once": False,
            "id": hid,
        }
        if params is not None:
            spec["params"] = [str(p).strip() for p in params if str(p).strip()]

        since_ts = int(_time_mod.time() * 1000)
        try:
            client.hook(norm_target, spec)
        except Exception as exc:
            raise ToolError(f"dx_find_caller failed: hook install errored: {exc}") from exc

        if isinstance(wait_ms, bool) or not isinstance(wait_ms, int) or wait_ms <= 0:
            raise ValueError(f"wait_ms must be a positive int, got {wait_ms!r}")
        _time_mod.sleep(wait_ms / 1000.0)

        events_resp = client.events(since=since_ts, limit=500)

        try:
            if not keep_hook:
                try:
                    client.unhook(norm_target, hid)
                except Exception:
                    pass
        finally:
            pass

        # events_resp: usually a dict with 'events': [...], or engine-keyed.
        out: dict[str, Any] = {"hook_id": hid, "wait_ms": wait_ms, "kept": keep_hook}

        def _extract_events(node: Any) -> list[dict[str, Any]]:
            if isinstance(node, list):
                return [e for e in node if isinstance(e, dict)]
            if isinstance(node, dict):
                if "events" in node and isinstance(node["events"], list):
                    return [e for e in node["events"] if isinstance(e, dict)]
                return []
            return []

        raw_events = _extract_events(events_resp)
        # Filter: only hook_hit events for our hook_id, only for matching method
        my_hits = [
            e for e in raw_events
            if e.get("kind") == "hook_hit" and e.get("hookId") == hid
        ]

        caller_counts: dict[str, int] = {}
        for e in my_hits:
            stack = e.get("stack") or []
            if not isinstance(stack, list) or not stack:
                continue
            # Top frame is the invoker. The first few frames are often the hook
            # machinery / bridge itself — skip those by taking the first frame
            # NOT inside io.github.reverserid.ami.* and NOT inside java.lang.reflect.
            for frame in stack:
                if not isinstance(frame, str):
                    continue
                low = frame
                if (low.startswith("io.github.reverserid.ami.")
                        or low.startswith("java.lang.reflect.")
                        or low.startswith("sun.reflect.")
                        or low.startswith("dalvik.system.")):
                    continue
                # Skip the invocation of the hooked method itself.
                target_name = f"{class_name}.{method}"
                if low.startswith(target_name):
                    continue
                caller_counts[frame] = caller_counts.get(frame, 0) + 1
                break

        unique = sorted(
            [{"frame": f, "count": c} for f, c in caller_counts.items()],
            key=lambda x: (-x["count"], x["frame"]),
        )[:max_callers]

        out["hits"] = len(my_hits)
        out["unique_callers"] = unique
        return _fmt_json(out)
    except Exception as exc:
        _bridge_error_to_tool_error("dx_find_caller failed", exc)



@_register_tool
def dx_native_hook(
    target: dict[str, Any] | int | str,
    lib: str,
    symbol: str,
    hook_id: str | None = None,
    log_args: bool = True,
) -> str:
    """Install a **native** (C/C++) function hook inside the target process via Ami's `libami_native.so` bridge. `lib` is a library name suffix match (e.g. `"libnative-lib.so"`, `"libssl.so"`, `"libc.so"`); resolution falls back to `RTLD_DEFAULT` so symbols in already-loaded system libs (`fopen`, `open`, `connect`, `read`, `strstr`, `access`) resolve without specifying the exact path. Once installed, every call hits the Ami trampoline → a `hook_hit` event lands in `dx_events` with `"native": true`, slot index, lib, symbol, first 4 args as hex, return value as hex. No arg-type inference (user reads hex). Up to 64 concurrent native hooks per process. Returns per-engine `{slot, lib, symbol, hookId, installed}`; `slot = -1 + installed = False` on failure (symbol not found, no free slot, or hook_func rejected)."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        hid = (hook_id.strip() if isinstance(hook_id, str) and hook_id.strip()
               else f"native_{lib}_{symbol}")
        extra = {
            "lib": str(lib),
            "symbol": str(symbol),
            "hookId": hid,
            "logArgs": bool(log_args),
        }
        return _fmt_json(client.cmd(norm_target, "native_hook", extra=extra))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_native_hook failed", exc)


@_register_tool
def dx_native_unhook(
    target: dict[str, Any] | int | str,
    slot: int,
) -> str:
    """Remove the native hook at `slot` (returned by `dx_native_hook`). Returns per-engine `{removed, slot}`."""
    try:
        if isinstance(slot, bool) or not isinstance(slot, int) or slot < 0 or slot > 63:
            raise ValueError(f"slot must be an int in 0..63, got {slot!r}")
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        return _fmt_json(client.cmd(norm_target, "native_unhook", extra={"slot": int(slot)}))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_native_unhook failed", exc)


@_register_tool
def dx_native_hooks(target: dict[str, Any] | int | str) -> str:
    """List every active native hook on matching engines. Returns per-engine `{hooks:[{slot, lib, symbol, hook_id}, ...]}`."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        return _fmt_json(client.cmd(norm_target, "native_hooks"))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_native_hooks failed", exc)



@_register_tool
def dx_native_libs(target: dict[str, Any] | int | str) -> str:
    """List every `.so` library currently mapped into the target process (parsed from `/proc/self/maps`). Returns per-engine `{libs: [{path, start, end, perms}, ...]}`. Use FIRST when the user says "hook native X" but you don't know which `.so` owns the symbol — this tells you every library loaded, including dynamic splits / plugin .so files. No APK unpack required."""
    try:
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        return _fmt_json(client.cmd(norm_target, "native_libs"))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_native_libs failed", exc)


@_register_tool
def dx_native_symbols(
    target: dict[str, Any] | int | str,
    lib: str,
    needle: str = "",
    limit: int = 1000,
) -> str:
    """Enumerate the exported `FUNC`-type symbols of a `.so` in the target process by parsing its `.dynsym` ELF section directly on-disk (resolved via `/proc/self/maps` to the actual path, including Google Play split apks + extracted plugin .so). `lib` is a name suffix match. `needle` (optional, case-sensitive; ELF symbols are case-sensitive) filters symbol names. Returns per-engine `{path, symbols_scanned, hits_count, truncated, symbols:[{name, addr, size}, ...]}`. Use after `dx_native_libs` to narrow a target lib, then before `dx_native_hook` to pick the exact symbol. Replaces the "pull APK + objdump" workflow."""
    try:
        if not lib or not str(lib).strip():
            raise ValueError("lib (library name suffix) is required")
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        return _fmt_json(client.cmd(norm_target, "native_symbols", extra={
            "lib": str(lib),
            "needle": str(needle or ""),
            "limit": int(limit),
        }))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_native_symbols failed", exc)


@_register_tool
def dx_native_read(
    target: dict[str, Any] | int | str,
    addr: int,
    len: int = 256,
) -> str:
    """Read bytes from virtual memory of the target process. Use to resolve pointers that show up as hex in native `hook_hit` events — a `const char *path` argument to `fopen` becomes `"0x7fa2b3001200"`, feed that to `dx_native_read` and get the actual string back. The read is range-checked against `/proc/self/maps` (r-mapped ranges only; unreadable addr → error). `addr` is a decimal or hex int; use the value as emitted by `dx_events` (strip `0x`, parse as int). Returns per-engine `{addr, len, hex, as_string}` — `as_string` is present (and JSON-encoded) only when the bytes form a printable null-terminated UTF-8 string, otherwise `null`. `len` 1..4096."""
    try:
        if isinstance(addr, str):
            addr_int = int(addr, 0)
        else:
            addr_int = int(addr)
        if addr_int <= 0:
            raise ValueError(f"addr must be > 0, got {addr}")
        if not isinstance(len, int) or len <= 0 or len > 4096:
            raise ValueError("len must be in 1..4096")
        client, _ = ensure_bridge()
        norm_target = normalize_target(target)
        return _fmt_json(client.cmd(norm_target, "native_read", extra={
            "addr": int(addr_int),
            "len": int(len),
        }))
    except Exception as exc:
        _bridge_error_to_tool_error("dx_native_read failed", exc)


def main() -> None:
    """Run the DynamicXposed MCP server over stdio."""
    mcp.run(transport="stdio")


if __name__ == "__main__":
    main()
