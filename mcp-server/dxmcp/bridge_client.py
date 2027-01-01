"""HTTP client for the DynamicXposed device bridge (PROTOCOL.md section 5)."""

from __future__ import annotations

import http.client
import json
import socket
import urllib.error
import urllib.parse
import urllib.request
from typing import Any

DEFAULT_TIMEOUT = 10.0
MAX_ERROR_BODY_CHARS = 500


class BridgeError(RuntimeError):
    """Error returned by or encountered while talking to the device bridge."""

    def __init__(
        self,
        message: str,
        *,
        status: int | None = None,
        body: str = "",
    ) -> None:
        super().__init__(message)
        self.status = status
        self.body = body


def normalize_target(target: Any) -> dict[str, Any]:
    """Normalize a target dict or shorthand into a section 2.2 target dict.

    Accepted forms:
      - dict: ``{"pid": 1234}``, ``{"process": "com.foo"}``,
        ``{"process": "*"}``, ``{"package": "com.foo"}``
      - int: pid (e.g. ``1234``)
      - str: ``"all"`` / ``"*"`` -> ``{"process": "*"}``,
        digits / ``"pid:1234"`` -> ``{"pid": 1234}``,
        any other non-empty string -> ``{"process": <name>}``
    """
    if isinstance(target, dict):
        if not target:
            raise ValueError(
                "target dict cannot be empty; use {'pid': 1234}, "
                "{'process': 'com.example'}, {'process': '*'}, or {'package': 'com.example'}."
            )
        if "pid" in target and target["pid"] is not None:
            raw_pid = target["pid"]
            if isinstance(raw_pid, bool):
                raise ValueError(f"Invalid target pid: {raw_pid!r}")
            try:
                pid = int(raw_pid)
            except (TypeError, ValueError) as exc:
                raise ValueError(f"Invalid target pid: {raw_pid!r}") from exc
            if pid <= 0:
                raise ValueError(f"target pid must be positive, got {pid}")
            return {"pid": pid}
        if "process" in target and target["process"] is not None:
            proc = str(target["process"]).strip()
            if not proc:
                raise ValueError("target 'process' cannot be empty")
            if proc.lower() == "all":
                proc = "*"
            return {"process": proc}
        if "package" in target and target["package"] is not None:
            pkg = str(target["package"]).strip()
            if not pkg:
                raise ValueError("target 'package' cannot be empty")
            return {"package": pkg}
        raise ValueError(
            f"Invalid target dict {target!r}; expected one of 'pid', 'process', or 'package' "
            "(e.g. {'pid': 1234}, {'process': 'com.example'}, {'process': '*'}, {'package': 'com.example'})."
        )

    if isinstance(target, bool):
        raise ValueError(
            f"Invalid target {target!r}; expected dict, pid int/str, 'all', or process name."
        )

    if isinstance(target, int):
        if target <= 0:
            raise ValueError(f"target pid must be positive, got {target}")
        return {"pid": target}

    if isinstance(target, str):
        text = target.strip()
        if not text:
            raise ValueError(
                "target string cannot be empty; use 'all', a process name, or a numeric pid."
            )
        lower = text.lower()
        if lower in ("all", "*"):
            return {"process": "*"}
        if lower.startswith("pid:"):
            raw_pid = text[4:].strip()
            try:
                pid = int(raw_pid)
            except ValueError as exc:
                raise ValueError(f"Invalid pid target {target!r}") from exc
            if pid <= 0:
                raise ValueError(f"target pid must be positive, got {pid}")
            return {"pid": pid}
        if text.isdigit():
            pid = int(text)
            if pid <= 0:
                raise ValueError(f"target pid must be positive, got {pid}")
            return {"pid": pid}
        return {"process": text}

    raise ValueError(
        f"Invalid target {target!r}; expected dict ({{'pid': 1234}}, {{'process': 'com.foo'}}, "
        "{{'process': '*'}}, {{'package': 'com.foo'}}), pid int/str, 'all', or process name."
    )


class BridgeClient:
    """Stdlib HTTP client for the DynamicXposed device bridge."""

    def __init__(
        self,
        base_url: str,
        token: str | None = None,
        *,
        default_timeout: float = DEFAULT_TIMEOUT,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.token = token or None
        self.default_timeout = float(default_timeout)

    def _request(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        *,
        auth: bool = True,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        url = f"{self.base_url}{path}"
        headers: dict[str, str] = {"Accept": "application/json"}
        data: bytes | None = None
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        if auth and self.token:
            headers["X-DX-Token"] = self.token

        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        req_timeout = self.default_timeout if timeout is None else float(timeout)

        try:
            with urllib.request.urlopen(req, timeout=req_timeout) as resp:
                raw_bytes = resp.read()
                raw_text = raw_bytes.decode("utf-8", errors="replace")
                if not raw_text.strip():
                    return {}
                try:
                    parsed = json.loads(raw_text)
                except json.JSONDecodeError as exc:
                    excerpt = raw_text[:MAX_ERROR_BODY_CHARS]
                    raise BridgeError(
                        f"Bridge returned non-JSON response for {method} {path} (status {resp.status}): {excerpt}",
                        status=resp.status,
                        body=excerpt,
                    ) from exc
                if not isinstance(parsed, dict):
                    return {"data": parsed}
                return parsed
        except urllib.error.HTTPError as exc:
            try:
                err_bytes = exc.read()
                err_text = err_bytes.decode("utf-8", errors="replace").strip()
            except Exception:
                err_text = ""
            finally:
                exc.close()
            excerpt = err_text[:MAX_ERROR_BODY_CHARS]
            detail = excerpt
            if err_text:
                try:
                    err_obj = json.loads(err_text)
                    if isinstance(err_obj, dict) and err_obj.get("error"):
                        detail = str(err_obj["error"])
                except json.JSONDecodeError:
                    pass
            msg = f"Bridge HTTP {exc.code} for {method} {path}: {detail or exc.reason}"
            raise BridgeError(msg, status=exc.code, body=excerpt) from exc
        except urllib.error.URLError as exc:
            reason = exc.reason
            raise BridgeError(
                f"Bridge unreachable at {self.base_url} for {method} {path}: {reason}",
                status=None,
                body="",
            ) from exc
        except (TimeoutError, socket.timeout) as exc:
            raise BridgeError(
                f"Bridge request timed out after {req_timeout:.1f}s for {method} {path}",
                status=None,
                body="",
            ) from exc
        except (http.client.HTTPException, OSError) as exc:
            raise BridgeError(
                f"Bridge transport error for {method} {path}: {exc}",
                status=None,
                body="",
            ) from exc

    def ping(self, timeout: float = 3.0) -> dict[str, Any]:
        """GET /ping (unauthenticated liveness check)."""
        return self._request("GET", "/ping", auth=False, timeout=timeout)

    def status(self, timeout: float = DEFAULT_TIMEOUT) -> dict[str, Any]:
        """GET /status."""
        return self._request("GET", "/status", timeout=timeout)

    def targets(self, timeout: float = DEFAULT_TIMEOUT) -> dict[str, Any]:
        """GET /targets."""
        return self._request("GET", "/targets", timeout=timeout)

    def cmd(
        self,
        target: Any,
        cmd: str,
        extra: dict[str, Any] | None = None,
        timeout_ms: int = 5000,
    ) -> dict[str, Any]:
        """POST /cmd."""
        target_dict = normalize_target(target)
        payload: dict[str, Any] = {}
        if extra:
            payload.update(extra)
        payload["target"] = target_dict
        payload["cmd"] = str(cmd)
        payload["timeoutMs"] = int(timeout_ms)
        http_timeout = max(10.0, int(timeout_ms) / 1000.0 + 5.0)
        return self._request("POST", "/cmd", body=payload, timeout=http_timeout)

    def hook(
        self,
        target: Any,
        spec: dict[str, Any],
        timeout_ms: int = 5000,
    ) -> dict[str, Any]:
        """POST /hook."""
        target_dict = normalize_target(target)
        payload = {
            "target": target_dict,
            "spec": spec,
            "timeoutMs": int(timeout_ms),
        }
        http_timeout = max(10.0, int(timeout_ms) / 1000.0 + 5.0)
        return self._request("POST", "/hook", body=payload, timeout=http_timeout)

    def unhook(
        self,
        target: Any,
        hook_id: str,
        timeout_ms: int = 5000,
    ) -> dict[str, Any]:
        """POST /unhook for a specific hook id."""
        target_dict = normalize_target(target)
        payload = {
            "target": target_dict,
            "hookId": str(hook_id),
            "timeoutMs": int(timeout_ms),
        }
        http_timeout = max(10.0, int(timeout_ms) / 1000.0 + 5.0)
        return self._request("POST", "/unhook", body=payload, timeout=http_timeout)

    def hooks(
        self,
        target: Any | None = None,
        timeout_ms: int = 5000,
    ) -> dict[str, Any]:
        """GET /hooks with optional target query parameters."""
        params: dict[str, str] = {}
        if target is not None:
            target_dict = normalize_target(target)
            if "pid" in target_dict:
                params["pid"] = str(target_dict["pid"])
            elif "process" in target_dict:
                params["process"] = str(target_dict["process"])
            elif "package" in target_dict:
                params["package"] = str(target_dict["package"])
        if timeout_ms is not None:
            params["timeoutMs"] = str(int(timeout_ms))
        query = urllib.parse.urlencode(params)
        path = f"/hooks?{query}" if query else "/hooks"
        http_timeout = max(10.0, int(timeout_ms) / 1000.0 + 5.0)
        return self._request("GET", path, timeout=http_timeout)

    def eval(
        self,
        target: Any,
        dex_base64: str,
        class_name: str = "DxPayload",
        method: str = "run",
        args_json: str = "[]",
        timeout_ms: int = 15000,
    ) -> dict[str, Any]:
        """POST /eval."""
        target_dict = normalize_target(target)
        payload = {
            "target": target_dict,
            "dexBase64": dex_base64,
            "className": class_name,
            "method": method,
            "argsJson": args_json,
            "timeoutMs": int(timeout_ms),
        }
        http_timeout = max(20.0, int(timeout_ms) / 1000.0 + 5.0)
        return self._request("POST", "/eval", body=payload, timeout=http_timeout)

    def load_js(
        self,
        target: Any,
        source: str,
        prefix: str = "",
        timeout_ms: int = 15000,
    ) -> dict[str, Any]:
        """POST /loadjs."""
        target_dict = normalize_target(target)
        payload = {
            "target": target_dict,
            "source": source,
            "prefix": prefix,
            "timeoutMs": int(timeout_ms),
        }
        http_timeout = max(20.0, int(timeout_ms) / 1000.0 + 5.0)
        return self._request("POST", "/loadjs", body=payload, timeout=http_timeout)

    def events(self, since: int = 0, limit: int = 100) -> dict[str, Any]:
        """GET /events?since=TS&limit=N."""
        query = urllib.parse.urlencode({"since": int(since), "limit": int(limit)})
        return self._request("GET", f"/events?{query}")

    def clear_events(self) -> dict[str, Any]:
        """DELETE /events."""
        return self._request("DELETE", "/events")

    def scope(
        self,
        add: list[str] | None = None,
        remove: list[str] | None = None,
        timeout: float = 45.0,
    ) -> dict[str, Any]:
        """POST /scope. Note: adding packages may block up to 30s awaiting LSPosed approval."""
        add_list = [str(p) for p in (add or []) if str(p).strip()]
        remove_list = [str(p) for p in (remove or []) if str(p).strip()]
        payload: dict[str, Any] = {}
        if add_list:
            payload["add"] = add_list
        if remove_list:
            payload["remove"] = remove_list
        http_timeout = max(float(timeout), 50.0 if add_list else float(timeout))
        return self._request("POST", "/scope", body=payload, timeout=http_timeout)

    def hot_reload(self, pid: int | None = None, timeout: float = 15.0) -> dict[str, Any]:
        """POST /hotreload."""
        payload: dict[str, Any] = {"pid": int(pid)} if pid is not None else {}
        return self._request("POST", "/hotreload", body=payload, timeout=timeout)

    def logcat(self, lines: int = 200) -> dict[str, Any]:
        """GET /logcat?lines=N."""
        query = urllib.parse.urlencode({"lines": int(lines)})
        return self._request("GET", f"/logcat?{query}")
