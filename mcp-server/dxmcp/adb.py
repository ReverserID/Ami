"""ADB device and port-forward helpers for DynamicXposed."""

from __future__ import annotations

import subprocess
from typing import Any


class AdbError(RuntimeError):
    """Raised when an adb command fails or a forward cannot be created."""


def _run_adb(args: list[str], adb_bin: str, timeout: float = 15.0) -> subprocess.CompletedProcess[str]:
    cmd_display = " ".join([adb_bin, *args])
    try:
        return subprocess.run(
            [adb_bin, *args],
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
    except FileNotFoundError as exc:
        raise AdbError(
            f"adb executable not found ({adb_bin!r}). Install Android platform-tools or set DX_ADB."
        ) from exc
    except subprocess.TimeoutExpired as exc:
        raise AdbError(f"adb command timed out after {timeout:.1f}s: {cmd_display}") from exc
    except OSError as exc:
        raise AdbError(f"Failed to execute adb ({adb_bin!r}): {exc}") from exc


def _format_output(proc: subprocess.CompletedProcess[str]) -> str:
    text = proc.stderr.strip() or proc.stdout.strip()
    return text or "no output"


def list_forwards(adb_bin: str = "adb") -> list[tuple[str, str, str]]:
    """Return active forwards as (serial, local_spec, remote_spec) tuples."""
    proc = _run_adb(["forward", "--list"], adb_bin)
    if proc.returncode != 0:
        raise AdbError(f"adb forward --list failed (exit {proc.returncode}): {_format_output(proc)}")

    forwards: list[tuple[str, str, str]] = []
    for line in proc.stdout.splitlines():
        parts = line.strip().split()
        if len(parts) >= 3:
            forwards.append((parts[0], parts[1], parts[2]))
    return forwards


def list_devices(adb_bin: str = "adb") -> list[dict[str, Any]]:
    """Return attached ADB devices parsed from ``adb devices -l``."""
    proc = _run_adb(["devices", "-l"], adb_bin)
    if proc.returncode != 0:
        raise AdbError(f"adb devices -l failed (exit {proc.returncode}): {_format_output(proc)}")

    devices: list[dict[str, Any]] = []
    for raw_line in proc.stdout.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("List of devices attached") or line.startswith("*"):
            continue
        parts = line.split()
        if len(parts) < 2:
            continue
        serial, state = parts[0], parts[1]
        props: dict[str, str] = {}
        for tok in parts[2:]:
            if ":" in tok:
                key, val = tok.split(":", 1)
                props[key] = val
        devices.append({"serial": serial, "state": state, "props": props})
    return devices


def ensure_forward(
    serial: str | None,
    host_port: int,
    device_port: int,
    adb_bin: str = "adb",
) -> bool:
    """Ensure ``adb [-s serial] forward tcp:<host_port> tcp:<device_port>`` is active.

    Idempotent: checks ``adb forward --list`` first and skips re-creating an already
    matching forward. Returns True if a new forward was created, False if already present.
    """
    clean_serial = serial.strip() if isinstance(serial, str) and serial.strip() else None
    local_spec = f"tcp:{int(host_port)}"
    remote_spec = f"tcp:{int(device_port)}"

    for dev_serial, existing_local, existing_remote in list_forwards(adb_bin):
        if existing_local == local_spec and existing_remote == remote_spec:
            if clean_serial is None or dev_serial == clean_serial:
                return False

    args: list[str] = []
    if clean_serial is not None:
        args.extend(["-s", clean_serial])
    args.extend(["forward", local_spec, remote_spec])

    proc = _run_adb(args, adb_bin)
    if proc.returncode != 0:
        detail = _format_output(proc)
        hint = _diagnose_device_hint(clean_serial, adb_bin)
        cmd_str = " ".join([adb_bin, *args])
        msg = f"adb forward failed ({cmd_str}, exit {proc.returncode}): {detail}"
        if hint:
            msg = f"{msg} {hint}"
        raise AdbError(msg)

    return True


def _diagnose_device_hint(serial: str | None, adb_bin: str) -> str:
    try:
        devices = list_devices(adb_bin)
    except AdbError:
        return ""
    if not devices:
        return (
            "Hint: no ADB devices detected; check USB debugging / ADB over Wi-Fi "
            "or verify DX_ADB points to a working adb binary."
        )
    desc = ", ".join(f"{d['serial']} ({d['state']})" for d in devices)
    if serial is not None:
        known = {d["serial"] for d in devices}
        if serial not in known:
            return f"Hint: DX_SERIAL={serial!r} not found; attached devices: {desc}."
        return ""
    if len(devices) > 1:
        return f"Hint: multiple devices attached ({desc}); set DX_SERIAL to choose one."
    return ""


def _with_serial(serial: str | None, args: list[str]) -> list[str]:
    """Prefix adb args with -s <serial>; when serial is None, autoselect the single online device."""
    if serial:
        return ["-s", serial, *args]
    try:
        online = [d for d in list_devices() if d.get("state") == "device"]
    except AdbError:
        online = []
    if len(online) == 1:
        return ["-s", str(online[0]["serial"]), *args]
    return args


# Vector (JingMatrix) ships a root CLI that manages injection scopes directly, bypassing the
# requestScope user-approval dialog. Used by dx_scope when mode is "root" or "auto".
VECTOR_CLI_PATHS = (
    "/data/adb/modules/zygisk_vector/cli",
    "/data/adb/modules/lspd/cli",
)


def vector_scope(
    action: str,
    packages: list[str] | None,
    module_pkg: str,
    serial: str | None = None,
    adb_bin: str = "adb",
    cli_path: str | None = None,
    user_id: int = 0,
) -> dict[str, Any]:
    """Manage module scope through the Vector root CLI (`adb shell su -c ...`).

    action: 'add' | 'remove' | 'list'. Raises AdbError when adb, root or the CLI is unavailable.
    """
    candidates = [cli_path] if cli_path else list(VECTOR_CLI_PATHS)
    cli = None
    for cand in candidates:
        proc = _run_adb(_with_serial(serial, ["shell", "su", "-c", f"ls {cand}"]), adb_bin)
        if proc.returncode == 0:
            cli = cand
            break
    if cli is None:
        raise AdbError(
            "Vector CLI not found on device (tried: " + ", ".join(candidates) + "). "
            "Requires a rooted device with JingMatrix Vector (or set DX_VECTOR_CLI)."
        )

    if action == "list":
        proc = _run_adb(_with_serial(serial, ["shell", "su", "-c", f"{cli} scope ls {module_pkg}"]), adb_bin)
        if proc.returncode != 0:
            raise AdbError(f"vector-cli scope ls failed: {_format_output(proc)}")
        scope: list[str] = []
        for line in proc.stdout.splitlines():
            line = line.strip()
            if not line or line.startswith("APP_PACKAGE") or set(line) <= {"-"}:
                continue
            parts = line.split()
            if parts:
                scope.append(parts[0])
        return {"ok": True, "scope": scope, "via": "vector-cli"}

    pkgs = [p.strip() for p in (packages or []) if p.strip()]
    if not pkgs:
        raise AdbError(f"action {action!r} requires at least one package")
    verbed = "add" if action == "add" else "rm"
    args = " ".join(f"{p}/{user_id}" for p in pkgs)
    proc = _run_adb(
        _with_serial(serial, ["shell", "su", "-c", f"{cli} scope {verbed} {module_pkg} {args}"]),
        adb_bin,
    )
    if proc.returncode != 0 or "Successfully" not in proc.stdout:
        raise AdbError(f"vector-cli scope {verbed} failed: {_format_output(proc)}")
    # Return the fresh scope list so callers see the resulting state.
    listed = vector_scope("list", None, module_pkg, serial=serial, adb_bin=adb_bin, cli_path=cli)
    return {"ok": True, "scope": listed["scope"], "via": "vector-cli", "output": proc.stdout.strip()}

