"""Mock DynamicXposed device bridge implementing every PROTOCOL.md section 5 endpoint."""

from __future__ import annotations

import argparse
import base64
import json
import os
import signal
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlparse

DEFAULT_MOCK_TOKEN = "test-token-1234567890123456"
FAKE_PID = 4242
FAKE_UID = 10123
FAKE_PROCESS = "com.example.target"
FAKE_FRAMEWORK = {
    "name": "LSPosed",
    "version": "2.1.0",
    "versionCode": 2100,
    "api": 102,
    "props": ["zygisk", "api102"],
}


class MockBridgeState:
    """In-memory fake state for the DynamicXposed device bridge."""

    def __init__(self, port: int, token: str = DEFAULT_MOCK_TOKEN) -> None:
        self.lock = threading.Lock()
        self.port = port
        self.token = token
        self.token_enabled = True
        self.service_bound = True
        self.scope: list[str] = [FAKE_PROCESS]
        self.hooks: dict[str, dict[str, Any]] = {}
        now_ms = int(time.time() * 1000)
        self.events: list[dict[str, Any]] = [
            {
                "ts": now_ms - 100,
                "pid": FAKE_PID,
                "process": FAKE_PROCESS,
                "type": "system",
                "hookId": None,
                "class": None,
                "method": None,
                "this": None,
                "args": None,
                "result": None,
                "stack": None,
                "msg": "Engine attached",
            }
        ]
        self.log_lines: list[str] = [
            f"DynamicXposed engine loaded pid={FAKE_PID} process={FAKE_PROCESS}",
            f"Bridge HTTP server listening on 127.0.0.1:{port}",
        ]
        self.reload_generation = 1

    def engine_reg(self) -> dict[str, Any]:
        return {
            "pid": FAKE_PID,
            "process": FAKE_PROCESS,
            "package": FAKE_PROCESS,
            "ts": int(time.time() * 1000),
            "api": 102,
            "framework": FAKE_FRAMEWORK["name"],
            "frameworkVersion": FAKE_FRAMEWORK["version"],
            "moduleVersion": "1.0",
        }

    def lspd_targets(self) -> list[dict[str, Any]]:
        return [
            {
                "pid": FAKE_PID,
                "uid": FAKE_UID,
                "processName": FAKE_PROCESS,
                "versionCode": 42,
            }
        ]

    def matches_engine(self, target: Any) -> bool:
        if target is None:
            return True
        if isinstance(target, int) and not isinstance(target, bool):
            return target == FAKE_PID
        if isinstance(target, str):
            t = target.strip()
            if t.lower() in ("all", "*"):
                return True
            if t.isdigit():
                return int(t) == FAKE_PID
            return t == FAKE_PROCESS
        if isinstance(target, dict):
            if not target:
                return True
            if "pid" in target and target["pid"] is not None:
                return int(target["pid"]) == FAKE_PID
            if "process" in target and target["process"] is not None:
                proc = str(target["process"])
                return proc in ("*", "all") or proc == FAKE_PROCESS
            if "package" in target and target["package"] is not None:
                return str(target["package"]) == FAKE_PROCESS
        return False

    def append_event(self, ev_type: str, msg: str, hook_id: str | None = None) -> None:
        self.events.append(
            {
                "ts": int(time.time() * 1000),
                "pid": FAKE_PID,
                "process": FAKE_PROCESS,
                "type": ev_type,
                "hookId": hook_id,
                "class": None,
                "method": None,
                "this": None,
                "args": None,
                "result": None,
                "stack": None,
                "msg": msg,
            }
        )
        if len(self.events) > 200:
            self.events = self.events[-200:]

    def install_hook(self, spec: dict[str, Any]) -> dict[str, Any]:
        hid = str(spec.get("id") or f"h{len(self.hooks) + 1}")
        cls_name = str(spec.get("class", ""))
        method = str(spec.get("method", "<init>" if spec.get("kind") == "ctor" else ""))
        kind = str(spec.get("kind", "method"))
        action = str(spec.get("action", "log"))
        replaced = hid in self.hooks
        summary = {
            "id": hid,
            "class": cls_name,
            "method": method,
            "params": spec.get("params"),
            "kind": kind,
            "action": action,
            "hits": 0 if not replaced else self.hooks[hid]["hits"],
            "lastHitTs": None if not replaced else self.hooks[hid]["lastHitTs"],
            "once": bool(spec.get("once", False)),
        }
        self.hooks[hid] = summary
        self.append_event("system", f"hook installed {hid} {cls_name}.{method}", hook_id=hid)
        return {
            "id": f"c_{uuid.uuid4().hex[:8]}",
            "ts": int(time.time() * 1000),
            "pid": FAKE_PID,
            "ok": True,
            "data": {
                "installed": [] if replaced else [hid],
                "replaced": [hid] if replaced else [],
                "resolved": {"class": cls_name, "executables": 1},
            },
            "error": None,
        }

    def unhook_one(self, hook_id: str | None) -> dict[str, Any]:
        removed: list[str] = []
        if hook_id is None:
            removed = sorted(self.hooks.keys())
            self.hooks.clear()
        else:
            if hook_id in self.hooks:
                del self.hooks[hook_id]
                removed.append(hook_id)
        self.append_event("system", f"unhook removed={removed}")
        return {
            "id": f"c_{uuid.uuid4().hex[:8]}",
            "ts": int(time.time() * 1000),
            "pid": FAKE_PID,
            "ok": True,
            "data": {"removed": removed},
            "error": None,
        }


class MockBridgeHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    @property
    def state(self) -> MockBridgeState:
        return self.server.state  # type: ignore[attr-defined]

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        if os.environ.get("MOCK_BRIDGE_VERBOSE"):
            super().log_message(format, *args)

    def _send_json(self, status: int, payload: dict[str, Any]) -> None:
        self.close_connection = True
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def _read_json_body(self) -> dict[str, Any] | None:
        length = int(self.headers.get("Content-Length", "0") or "0")
        if length <= 0:
            return {}
        raw = self.rfile.read(length)
        if not raw.strip():
            return {}
        try:
            parsed = json.loads(raw.decode("utf-8"))
            if not isinstance(parsed, dict):
                return None
            return parsed
        except json.JSONDecodeError:
            return None

    def _check_auth(self) -> bool:
        st = self.state
        if not st.token_enabled:
            return True
        provided = self.headers.get("X-DX-Token")
        return provided == st.token

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path
        qs = parse_qs(parsed.query)

        if path == "/ping":
            self._send_json(200, {"pong": True, "app": "DynamicXposed", "version": "1.0"})
            return

        if not self._check_auth():
            self._send_json(401, {"error": "unauthorized"})
            return

        st = self.state
        with st.lock:
            if path == "/status":
                framework = dict(FAKE_FRAMEWORK) if st.service_bound else None
                self._send_json(
                    200,
                    {
                        "serviceBound": st.service_bound,
                        "framework": framework,
                        "scope": list(st.scope),
                        "bridge": {"port": st.port, "tokenEnabled": st.token_enabled},
                        "engines": [st.engine_reg()],
                    },
                )
                return

            if path == "/targets":
                eng = st.engine_reg()
                eng["alive"] = True
                self._send_json(
                    200,
                    {
                        "lspd": st.lspd_targets() if st.service_bound else [],
                        "engines": [eng],
                    },
                )
                return

            if path == "/hooks":
                target: Any = {"process": "*"}
                if "pid" in qs:
                    try:
                        target = {"pid": int(qs["pid"][0])}
                    except ValueError:
                        self._send_json(400, {"error": "invalid pid"})
                        return
                elif "process" in qs:
                    target = {"process": qs["process"][0]}
                elif "package" in qs:
                    target = {"package": qs["package"][0]}
                elif "target" in qs:
                    try:
                        target = json.loads(qs["target"][0])
                    except json.JSONDecodeError:
                        self._send_json(400, {"error": "invalid target JSON"})
                        return

                results: list[dict[str, Any]] = []
                if not st.service_bound:
                    results.append(
                        {
                            "id": None,
                            "ts": int(time.time() * 1000),
                            "pid": -1,
                            "ok": False,
                            "data": None,
                            "error": "xposed service not bound",
                        }
                    )
                elif st.matches_engine(target):
                    results.append(
                        {
                            "id": f"c_{uuid.uuid4().hex[:8]}",
                            "ts": int(time.time() * 1000),
                            "pid": FAKE_PID,
                            "ok": True,
                            "data": {"hooks": list(st.hooks.values())},
                            "error": None,
                        }
                    )
                self._send_json(200, {"results": results})
                return

            if path == "/events":
                try:
                    since = int(qs.get("since", ["0"])[0])
                    limit = int(qs.get("limit", ["100"])[0])
                except ValueError:
                    self._send_json(400, {"error": "invalid since/limit"})
                    return
                if limit <= 0:
                    self._send_json(400, {"error": "limit must be positive"})
                    return
                filtered = [e for e in st.events if e["ts"] > since] if since > 0 else list(st.events)
                selected = filtered[-limit:]
                self._send_json(200, {"events": selected, "now": int(time.time() * 1000)})
                return

            if path == "/logcat":
                try:
                    lines = int(qs.get("lines", ["200"])[0])
                except ValueError:
                    self._send_json(400, {"error": "invalid lines"})
                    return
                self._send_json(200, {"lines": st.log_lines[-max(0, lines):]})
                return

        self._send_json(404, {"error": f"unknown path {path}"})

    def do_DELETE(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path

        if not self._check_auth():
            self._send_json(401, {"error": "unauthorized"})
            return

        st = self.state
        if path == "/events":
            with st.lock:
                st.events.clear()
            self._send_json(200, {"cleared": True})
            return

        self._send_json(404, {"error": f"unknown path {path}"})

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path

        if not self._check_auth():
            self._send_json(401, {"error": "unauthorized"})
            return

        body = self._read_json_body()
        if body is None:
            self._send_json(400, {"error": "invalid JSON body"})
            return

        st = self.state
        with st.lock:
            if path == "/cmd":
                target = body.get("target", {"process": "*"})
                cmd = body.get("cmd")
                if not cmd or not isinstance(cmd, str):
                    self._send_json(400, {"error": "missing cmd"})
                    return
                if not st.service_bound:
                    self._send_json(
                        200,
                        {
                            "results": [
                                {
                                    "id": None,
                                    "ts": int(time.time() * 1000),
                                    "pid": -1,
                                    "ok": False,
                                    "data": None,
                                    "error": "xposed service not bound",
                                }
                            ]
                        },
                    )
                    return
                if not st.matches_engine(target):
                    self._send_json(200, {"results": []})
                    return

                cmd_id = f"c_{uuid.uuid4().hex[:8]}"
                now_ms = int(time.time() * 1000)
                if cmd in ("ping", "status"):
                    data: dict[str, Any] = {
                        "pid": FAKE_PID,
                        "process": FAKE_PROCESS,
                        "package": FAKE_PROCESS,
                        "api": 102,
                        "framework": FAKE_FRAMEWORK["name"],
                        "frameworkVersion": FAKE_FRAMEWORK["version"],
                        "hooks": list(st.hooks.values()),
                        "eventCount": len(st.events),
                    }
                    if cmd == "status":
                        data["hookCount"] = len(st.hooks)
                    results = [{"id": cmd_id, "ts": now_ms, "pid": FAKE_PID, "ok": True, "data": data, "error": None}]
                elif cmd == "hook":
                    spec = body.get("spec")
                    if not isinstance(spec, dict):
                        self._send_json(400, {"error": "missing spec"})
                        return
                    results = [st.install_hook(spec)]
                elif cmd == "unhook":
                    hid = body.get("hookId")
                    if not hid or not isinstance(hid, str):
                        self._send_json(400, {"error": "missing hookId"})
                        return
                    results = [st.unhook_one(hid)]
                elif cmd == "unhook_all":
                    results = [st.unhook_one(None)]
                elif cmd == "list_hooks":
                    results = [
                        {
                            "id": cmd_id,
                            "ts": now_ms,
                            "pid": FAKE_PID,
                            "ok": True,
                            "data": {"hooks": list(st.hooks.values())},
                            "error": None,
                        }
                    ]
                elif cmd == "eval":
                    dex_b64 = body.get("dexBase64", "")
                    cls_name = body.get("className", "DxPayload")
                    method = body.get("method", "run")
                    args_json = body.get("argsJson", "[]")
                    try:
                        dex_bytes = base64.b64decode(dex_b64, validate=True)
                    except Exception:
                        self._send_json(400, {"error": "invalid dexBase64"})
                        return
                    st.append_event("eval", f"eval {cls_name}.{method}")
                    results = [
                        {
                            "id": cmd_id,
                            "ts": now_ms,
                            "pid": FAKE_PID,
                            "ok": True,
                            "data": {
                                "result": f"mock_eval:{cls_name}.{method}:bytes={len(dex_bytes)}:args={args_json}",
                                "logs": ["mock eval executed"],
                            },
                            "error": None,
                        }
                    ]
                else:
                    results = [
                        {
                            "id": cmd_id,
                            "ts": now_ms,
                            "pid": FAKE_PID,
                            "ok": False,
                            "data": None,
                            "error": f"unknown cmd {cmd}",
                        }
                    ]
                self._send_json(200, {"results": results})
                return

            if path == "/hook":
                target = body.get("target", {"process": "*"})
                spec = body.get("spec")
                if not isinstance(spec, dict) or not spec.get("class"):
                    self._send_json(400, {"error": "missing spec or spec.class"})
                    return
                if not st.service_bound:
                    self._send_json(
                        200,
                        {
                            "results": [
                                {
                                    "id": None,
                                    "ts": int(time.time() * 1000),
                                    "pid": -1,
                                    "ok": False,
                                    "data": None,
                                    "error": "xposed service not bound",
                                }
                            ]
                        },
                    )
                    return
                results = [st.install_hook(spec)] if st.matches_engine(target) else []
                self._send_json(200, {"results": results})
                return

            if path == "/unhook":
                target = body.get("target", {"process": "*"})
                hook_id = body.get("hookId")
                if not hook_id or not isinstance(hook_id, str):
                    self._send_json(400, {"error": "missing hookId"})
                    return
                if not st.service_bound:
                    self._send_json(
                        200,
                        {
                            "results": [
                                {
                                    "id": None,
                                    "ts": int(time.time() * 1000),
                                    "pid": -1,
                                    "ok": False,
                                    "data": None,
                                    "error": "xposed service not bound",
                                }
                            ]
                        },
                    )
                    return
                results = [st.unhook_one(hook_id)] if st.matches_engine(target) else []
                self._send_json(200, {"results": results})
                return

            if path == "/eval":
                target = body.get("target", {"process": "*"})
                dex_b64 = body.get("dexBase64")
                if not dex_b64 or not isinstance(dex_b64, str):
                    self._send_json(400, {"error": "missing dexBase64"})
                    return
                cls_name = str(body.get("className", "DxPayload"))
                method = str(body.get("method", "run"))
                args_json = str(body.get("argsJson", "[]"))
                if not st.service_bound:
                    self._send_json(
                        200,
                        {
                            "results": [
                                {
                                    "id": None,
                                    "ts": int(time.time() * 1000),
                                    "pid": -1,
                                    "ok": False,
                                    "data": None,
                                    "error": "xposed service not bound",
                                }
                            ]
                        },
                    )
                    return
                if not st.matches_engine(target):
                    self._send_json(200, {"results": []})
                    return
                try:
                    dex_bytes = base64.b64decode(dex_b64, validate=True)
                except Exception:
                    self._send_json(400, {"error": "invalid dexBase64"})
                    return
                st.append_event("eval", f"eval {cls_name}.{method} ({len(dex_bytes)} bytes)")
                self._send_json(
                    200,
                    {
                        "results": [
                            {
                                "id": f"c_{uuid.uuid4().hex[:8]}",
                                "ts": int(time.time() * 1000),
                                "pid": FAKE_PID,
                                "ok": True,
                                "data": {
                                    "result": f"mock_eval:{cls_name}.{method}:bytes={len(dex_bytes)}:args={args_json}",
                                    "logs": ["mock eval executed"],
                                },
                                "error": None,
                            }
                        ]
                    },
                )
                return

            if path == "/loadjs":
                target = body.get("target", {"process": "*"})
                source = body.get("source")
                prefix = body.get("prefix", "")
                if not source or not isinstance(source, str):
                    self._send_json(400, {"error": "missing source"})
                    return
                if not st.service_bound:
                    self._send_json(
                        200,
                        {
                            "results": [
                                {
                                    "id": None,
                                    "ts": int(time.time() * 1000),
                                    "pid": -1,
                                    "ok": False,
                                    "data": None,
                                    "error": "xposed service not bound",
                                }
                            ]
                        },
                    )
                    return
                if not st.matches_engine(target):
                    self._send_json(200, {"results": []})
                    return
                st.append_event("system", f"load_js ({len(source)} chars prefix='{prefix}')")
                self._send_json(
                    200,
                    {
                        "results": [
                            {
                                "id": f"c_{uuid.uuid4().hex[:8]}",
                                "ts": int(time.time() * 1000),
                                "pid": FAKE_PID,
                                "ok": True,
                                "data": {
                                    "ok": True,
                                    "hooks": [],
                                    "prefix": prefix,
                                    "sourceChars": len(source),
                                },
                                "error": None,
                            }
                        ]
                    },
                )
                return

            if path == "/scope":
                if not st.service_bound:
                    self._send_json(503, {"error": "xposed service not bound"})
                    return
                add_pkgs = body.get("add") or []
                remove_pkgs = body.get("remove") or []
                if not isinstance(add_pkgs, list) or not isinstance(remove_pkgs, list):
                    self._send_json(400, {"error": "add/remove must be lists"})
                    return
                for pkg in add_pkgs:
                    p = str(pkg).strip()
                    if p and p not in st.scope:
                        st.scope.append(p)
                remove_set = {str(p).strip() for p in remove_pkgs if str(p).strip()}
                if remove_set:
                    st.scope = [p for p in st.scope if p not in remove_set]
                self._send_json(200, {"ok": True, "scope": list(st.scope)})
                return

            if path == "/hotreload":
                if not st.service_bound:
                    self._send_json(503, {"error": "xposed service not bound"})
                    return
                pid = body.get("pid")
                if pid is not None:
                    try:
                        pid_int = int(pid)
                    except (TypeError, ValueError):
                        self._send_json(400, {"error": "invalid pid"})
                        return
                    if pid_int != FAKE_PID:
                        self._send_json(200, {"results": []})
                        return
                st.reload_generation += 1
                self._send_json(
                    200,
                    {
                        "results": [
                            {
                                "pid": FAKE_PID,
                                "processName": FAKE_PROCESS,
                                "status": "SUCCEEDED",
                                "message": f"reloaded generation {st.reload_generation}",
                            }
                        ]
                    },
                )
                return

        self._send_json(404, {"error": f"unknown path {path}"})


class MockBridgeServer(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(self, server_address: tuple[str, int], state: MockBridgeState) -> None:
        self.state = state
        super().__init__(server_address, MockBridgeHandler)


def create_mock_server(
    port: int = 0,
    host: str = "127.0.0.1",
    token: str = DEFAULT_MOCK_TOKEN,
) -> tuple[MockBridgeServer, MockBridgeState]:
    """Create a bound MockBridgeServer (not yet serving) and its state."""
    state = MockBridgeState(port=port, token=token)
    server = MockBridgeServer((host, port), state)
    actual_port = server.server_address[1]
    state.port = actual_port
    return server, state


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Mock DynamicXposed HTTP bridge server")
    parser.add_argument("--port", type=int, default=8791, help="Listen port (default: 8791; 0 = ephemeral)")
    parser.add_argument("--host", default="127.0.0.1", help="Bind host (default: 127.0.0.1)")
    parser.add_argument(
        "--token",
        default=os.environ.get("MOCK_BRIDGE_TOKEN", DEFAULT_MOCK_TOKEN),
        help="Expected X-DX-Token header value",
    )
    args = parser.parse_args(argv)

    server, state = create_mock_server(port=args.port, host=args.host, token=args.token)

    def _shutdown(_signum: int, _frame: Any) -> None:
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGINT, _shutdown)
    signal.signal(signal.SIGTERM, _shutdown)

    print(f"Mock DynamicXposed bridge listening on http://{args.host}:{state.port} (token={state.token})", flush=True)
    try:
        server.serve_forever()
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
