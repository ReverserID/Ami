"""DynamicXposed host-side MCP server package."""

from .adb import AdbError, ensure_forward, list_devices, list_forwards
from .bridge_client import BridgeClient, BridgeError, normalize_target
from .compiler import CompileError, compile_source_to_dex, wrap_source

__version__ = "0.3.0"

__all__ = [
    "AdbError",
    "BridgeClient",
    "BridgeError",
    "CompileError",
    "__version__",
    "compile_source_to_dex",
    "ensure_forward",
    "list_devices",
    "list_forwards",
    "normalize_target",
    "wrap_source",
]
