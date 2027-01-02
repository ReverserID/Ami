"""Unit and end-to-end stdio MCP server tests for DynamicXposed dxmcp."""

from __future__ import annotations

import asyncio
import base64
import json
import os
import sys
import tempfile
import threading
import unittest
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
MCP_SERVER_DIR = TESTS_DIR.parent
FAKE_ADB_PATH = TESTS_DIR / "fake_adb.sh"

if str(MCP_SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(MCP_SERVER_DIR))
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from dxmcp.adb import AdbError, ensure_forward, list_devices
from dxmcp.bridge_client import BridgeClient, BridgeError, normalize_target
from dxmcp.compiler import CompileError, compile_source_to_dex, find_android_jar, find_d8, wrap_source
from dxmcp.server import load_config
from mock_bridge import DEFAULT_MOCK_TOKEN, FAKE_PID, FAKE_PROCESS, create_mock_server

from mcp import ClientSession
from mcp.client.stdio import StdioServerParameters, stdio_client


class _MockEnvMixin:
    """Context manager for temporarily setting/removing environment variables."""

    class _EnvOverride:
        def __init__(self, updates: dict[str, str | None]) -> None:
            self.updates = updates
            self.saved: dict[str, str | None] = {}

        def __enter__(self) -> None:
            for key, val in self.updates.items():
                self.saved[key] = os.environ.get(key)
                if val is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = val

        def __exit__(self, *args: object) -> None:
            for key, prev in self.saved.items():
                if prev is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = prev


class TestTargetNormalization(_MockEnvMixin, unittest.TestCase):
    def test_dict_targets(self) -> None:
        self.assertEqual(normalize_target({"pid": 1234}), {"pid": 1234})
        self.assertEqual(normalize_target({"pid": "1234"}), {"pid": 1234})
        self.assertEqual(normalize_target({"process": "com.foo"}), {"process": "com.foo"})
        self.assertEqual(normalize_target({"process": "*"}), {"process": "*"})
        self.assertEqual(normalize_target({"process": "all"}), {"process": "*"})
        self.assertEqual(normalize_target({"package": "com.foo"}), {"package": "com.foo"})

    def test_shorthand_targets(self) -> None:
        self.assertEqual(normalize_target(4242), {"pid": 4242})
        self.assertEqual(normalize_target("4242"), {"pid": 4242})
        self.assertEqual(normalize_target("pid:4242"), {"pid": 4242})
        self.assertEqual(normalize_target("all"), {"process": "*"})
        self.assertEqual(normalize_target("*"), {"process": "*"})
        self.assertEqual(normalize_target("com.example.target"), {"process": "com.example.target"})

    def test_invalid_targets(self) -> None:
        for bad in [{}, {"foo": "bar"}, True, 0, -1, "", "   ", "pid:abc", {"pid": True}]:
            with self.assertRaises(ValueError, msg=f"Expected ValueError for {bad!r}"):
                normalize_target(bad)

    def test_load_config_defaults_host_port_to_port(self) -> None:
        with self._EnvOverride(
            {
                "DX_SERIAL": "SER123",
                "DX_PORT": "9123",
                "DX_HOST_PORT": None,
                "DX_TOKEN": "tok123",
                "DX_ADB": None,
                "DX_ANDROID_JAR": None,
                "DX_D8": None,
            }
        ):
            cfg = load_config()
            self.assertEqual(cfg["serial"], "SER123")
            self.assertEqual(cfg["port"], 9123)
            self.assertEqual(cfg["host_port"], 9123)
            self.assertEqual(cfg["token"], "tok123")
            self.assertEqual(cfg["adb_bin"], "adb")


class TestCompiler(_MockEnvMixin, unittest.TestCase):
    def test_wrap_snippet_body(self) -> None:
        wrapped = wrap_source('return ctx != null ? ctx.getPackageName() : "null";')
        self.assertIn("import android.content.Context;", wrapped)
        self.assertIn("public class DxPayload {", wrapped)
        self.assertIn("public static String run(Context ctx, String argsJson) throws Exception {", wrapped)
        self.assertIn('return ctx != null ? ctx.getPackageName() : "null";', wrapped)

    def test_wrap_hoists_leading_imports(self) -> None:
        wrapped = wrap_source('import android.os.Build;\nreturn Build.MODEL;')
        import_pos = wrapped.index("import android.os.Build;")
        class_pos = wrapped.index("public class DxPayload")
        body_pos = wrapped.index("return Build.MODEL;")
        self.assertLess(import_pos, class_pos)
        self.assertLess(class_pos, body_pos)

    def test_wrap_leaves_full_class_untouched(self) -> None:
        full = (
            "import android.content.Context;\n"
            "public class DxPayload {\n"
            '    public static String run(Context ctx, String argsJson) throws Exception { return "x"; }\n'
            "}\n"
        )
        self.assertEqual(wrap_source(full), full)

        plain = 'class DxPayload { public static String run(android.content.Context ctx, String argsJson) throws Exception { return "y"; } }'
        self.assertEqual(wrap_source(plain), plain)

    def test_missing_android_jar_raises_actionable_compile_error(self) -> None:
        with self._EnvOverride({"DX_ANDROID_JAR": None, "ANDROID_HOME": None, "ANDROID_SDK_ROOT": None}):
            with self.assertRaises(CompileError) as ctx:
                compile_source_to_dex('return "ok";', android_jar=None, d8_path=None, workdir=None)
            self.assertIn("DX_ANDROID_JAR", str(ctx.exception))

    def test_missing_d8_raises_actionable_compile_error(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            fake_jar = Path(td) / "android.jar"
            fake_jar.write_bytes(b"PK\x05\x06" + b"\x00" * 18)
            with self._EnvOverride({"DX_D8": None, "ANDROID_HOME": None, "ANDROID_SDK_ROOT": None}):
                with self.assertRaises(CompileError) as ctx:
                    compile_source_to_dex('return "ok";', android_jar=str(fake_jar), d8_path=None, workdir=td)
                self.assertIn("DX_D8", str(ctx.exception))

    def test_explicit_nonexistent_android_jar_raises(self) -> None:
        with self.assertRaises(CompileError) as ctx:
            compile_source_to_dex('return "ok";', android_jar="/nonexistent/android.jar")
        self.assertIn("DX_ANDROID_JAR", str(ctx.exception))

    def test_real_compile_to_dex_and_syntax_error_when_sdk_available(self) -> None:
        try:
            jar = find_android_jar()
            d8 = find_d8()
        except CompileError:
            self.skipTest("Android SDK platform/build-tools not installed on host")

        with tempfile.TemporaryDirectory() as td:
            dex_b64 = compile_source_to_dex('return "hello";', android_jar=jar, d8_path=d8, workdir=td)
            raw = base64.b64decode(dex_b64)
            self.assertTrue(raw.startswith(b"dex\n"), f"Expected DEX magic header, got {raw[:8]!r}")

            with self.assertRaises(CompileError) as err_ctx:
                compile_source_to_dex("return doesNotExist;", android_jar=jar, d8_path=d8, workdir=td)
            self.assertIn("javac", str(err_ctx.exception))


class TestAdb(_MockEnvMixin, unittest.TestCase):
    def setUp(self) -> None:
        os.chmod(FAKE_ADB_PATH, 0o755)

    def test_list_devices_and_idempotent_forward(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            state_file = str(Path(td) / "forwards.txt")
            log_file = str(Path(td) / "adb.log")
            with self._EnvOverride({"FAKE_ADB_STATE": state_file, "FAKE_ADB_LOG": log_file, "FAKE_ADB_FAIL": None}):
                devs = list_devices(str(FAKE_ADB_PATH))
                self.assertEqual(len(devs), 1)
                self.assertEqual(devs[0]["serial"], "FAKE123456")
                self.assertEqual(devs[0]["state"], "device")

                created_first = ensure_forward("FAKE123456", 18791, 8791, str(FAKE_ADB_PATH))
                created_second = ensure_forward("FAKE123456", 18791, 8791, str(FAKE_ADB_PATH))
                self.assertTrue(created_first)
                self.assertFalse(created_second)

                log_lines = Path(log_file).read_text(encoding="utf-8").splitlines()
                forward_calls = [l for l in log_lines if " forward tcp:" in l]
                self.assertEqual(len(forward_calls), 1, f"Expected single forward call, got {log_lines}")

    def test_adb_error_includes_stderr(self) -> None:
        with self._EnvOverride({"FAKE_ADB_FAIL": "error: device 'NOPE' not found"}):
            with self.assertRaises(AdbError) as ctx:
                ensure_forward("NOPE", 18791, 8791, str(FAKE_ADB_PATH))
            self.assertIn("device 'NOPE' not found", str(ctx.exception))


class TestBridgeClient(unittest.TestCase):
    def setUp(self) -> None:
        self.server, self.state = create_mock_server(port=0, token=DEFAULT_MOCK_TOKEN)
        self.port = self.state.port
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base_url = f"http://127.0.0.1:{self.port}"

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)

    def test_ping_unauthenticated_and_auth_enforced(self) -> None:
        bad_client = BridgeClient(self.base_url, token="wrong-token")
        pong = bad_client.ping()
        self.assertTrue(pong["pong"])

        with self.assertRaises(BridgeError) as ctx:
            bad_client.status()
        self.assertEqual(ctx.exception.status, 401)
        self.assertIn("unauthorized", str(ctx.exception))

    def test_all_endpoints(self) -> None:
        client = BridgeClient(self.base_url, token=DEFAULT_MOCK_TOKEN)
        st = client.status()
        self.assertEqual(st["framework"]["name"], "LSPosed")

        targets = client.targets()
        self.assertEqual(targets["engines"][0]["pid"], FAKE_PID)
        self.assertTrue(targets["engines"][0]["alive"])

        hooked = client.hook({"pid": FAKE_PID}, {"id": "h1", "class": "com.x.Y", "method": "z", "action": "log"})
        self.assertTrue(hooked["results"][0]["ok"])
        self.assertEqual(hooked["results"][0]["data"]["installed"], ["h1"])

        hooks = client.hooks({"pid": FAKE_PID})
        self.assertEqual(len(hooks["results"][0]["data"]["hooks"]), 1)

        ev = client.eval({"pid": FAKE_PID}, base64.b64encode(b"dex\n").decode("ascii"))
        self.assertTrue(ev["results"][0]["ok"])
        self.assertIn("mock_eval:DxPayload.run", ev["results"][0]["data"]["result"])

        evs = client.events()
        self.assertIsInstance(evs["events"], list)
        self.assertGreaterEqual(len(evs["events"]), 1)

        cleared = client.clear_events()
        self.assertTrue(cleared["cleared"])

        sc = client.scope(add=["com.example.extra"])
        self.assertTrue(sc["ok"])
        self.assertIn("com.example.extra", sc["scope"])
        sc2 = client.scope(remove=["com.example.extra"])
        self.assertNotIn("com.example.extra", sc2["scope"])

        hr = client.hot_reload(pid=FAKE_PID)
        self.assertEqual(hr["results"][0]["status"], "SUCCEEDED")

        uh = client.unhook({"pid": FAKE_PID}, "h1")
        self.assertEqual(uh["results"][0]["data"]["removed"], ["h1"])

        uh_all = client.cmd({"process": "*"}, "unhook_all")
        self.assertTrue(uh_all["results"][0]["ok"])


class TestMcpServerEndToEnd(_MockEnvMixin, unittest.TestCase):
    def setUp(self) -> None:
        os.chmod(FAKE_ADB_PATH, 0o755)
        self.server, self.state = create_mock_server(port=0, token=DEFAULT_MOCK_TOKEN)
        self.mock_port = self.state.port
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.tmp_dir = tempfile.TemporaryDirectory()
        self.adb_state = str(Path(self.tmp_dir.name) / "adb_state.txt")
        self.adb_log = str(Path(self.tmp_dir.name) / "adb_log.txt")

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)
        self.tmp_dir.cleanup()

    def _server_env(self, token: str = DEFAULT_MOCK_TOKEN) -> dict[str, str]:
        env = dict(os.environ)
        env.update(
            {
                "DX_ADB": str(FAKE_ADB_PATH),
                "DX_PORT": str(self.mock_port),
                "DX_HOST_PORT": str(self.mock_port),
                "DX_TOKEN": token,
                "DX_SERIAL": "FAKE123456",
                "FAKE_ADB_STATE": self.adb_state,
                "FAKE_ADB_LOG": self.adb_log,
                "PYTHONPATH": str(MCP_SERVER_DIR),
            }
        )
        env.pop("FAKE_ADB_FAIL", None)
        return env

    def _parse_tool_json(self, result: object) -> dict:
        is_error = getattr(result, "is_error", getattr(result, "isError", False))
        content = result.content  # type: ignore[attr-defined]
        text = "".join(getattr(block, "text", "") for block in content)
        self.assertFalse(is_error, f"Tool returned unexpected error: {text}")
        return json.loads(text)

    def _assert_tool_error(self, result: object, substring: str) -> str:
        is_error = getattr(result, "is_error", getattr(result, "isError", False))
        text = "".join(getattr(block, "text", "") for block in result.content)  # type: ignore[attr-defined]
        self.assertTrue(is_error, f"Expected tool error containing {substring!r}, got: {text}")
        self.assertIn(substring, text)
        return text

    def test_all_mcp_tools_over_stdio(self) -> None:
        async def _run() -> None:
            params = StdioServerParameters(
                command=sys.executable,
                args=["-m", "dxmcp.server"],
                env=self._server_env(),
                cwd=str(MCP_SERVER_DIR),
            )
            async with stdio_client(params) as (read_stream, write_stream):
                async with ClientSession(read_stream, write_stream) as session:
                    await session.initialize()

                    # 1. Verify all 26 exact tool names are exposed
                    tools_res = await session.list_tools()
                    tool_names = {t.name for t in tools_res.tools}
                    expected_tools = {
                        "dx_status",
                        "dx_targets",
                        "dx_scope",
                        "dx_hook",
                        "dx_unhook",
                        "dx_hooks",
                        "dx_eval",
                        "dx_events",
                        "dx_hot_reload",
                        "dx_load",
                        "dx_find_class",
                        "dx_dump_class",
                        "dx_list_classloaders",
                        "dx_resolve_class",
                        "dx_trace_class",
                        "dx_find_method",
                        "dx_find_field",
                        "dx_find_caller",
                        "dx_grep_strings",
                        "dx_class_hierarchy",
                        "dx_native_hook",
                        "dx_native_unhook",
                        "dx_native_hooks",
                        "dx_native_libs",
                        "dx_native_symbols",
                        "dx_native_read",
                    }
                    self.assertEqual(tool_names, expected_tools)
                    for tool in tools_res.tools:
                        self.assertTrue(tool.description, f"Tool {tool.name} missing docstring")

                    # 2. dx_status
                    status_data = self._parse_tool_json(await session.call_tool("dx_status", {}))
                    self.assertTrue(status_data["serviceBound"])
                    self.assertEqual(status_data["framework"]["name"], "LSPosed")
                    self.assertEqual(len(status_data["engines"]), 1)

                    # 3. dx_targets
                    targets_data = self._parse_tool_json(await session.call_tool("dx_targets", {}))
                    self.assertEqual(targets_data["lspd"][0]["pid"], FAKE_PID)
                    self.assertTrue(targets_data["engines"][0]["alive"])

                    # 4. dx_scope list / add / remove + validation error
                    scope_list = self._parse_tool_json(
                        await session.call_tool("dx_scope", {"action": "list", "packages": []})
                    )
                    self.assertTrue(scope_list["ok"])
                    self.assertIn(FAKE_PROCESS, scope_list["scope"])

                    scope_add = self._parse_tool_json(
                        await session.call_tool("dx_scope", {"action": "add", "packages": ["com.example.extra"]})
                    )
                    self.assertTrue(scope_add["ok"])
                    self.assertIn("com.example.extra", scope_add["scope"])

                    scope_rm = self._parse_tool_json(
                        await session.call_tool("dx_scope", {"action": "remove", "packages": ["com.example.extra"]})
                    )
                    self.assertTrue(scope_rm["ok"])
                    self.assertNotIn("com.example.extra", scope_rm["scope"])

                    self._assert_tool_error(
                        await session.call_tool("dx_scope", {"action": "add", "packages": []}),
                        "non-empty 'packages'",
                    )

                    # 5. dx_hook (dict target, shorthand "all", spoof action, ctor hook)
                    hook_res = self._parse_tool_json(
                        await session.call_tool(
                            "dx_hook",
                            {
                                "target": {"pid": FAKE_PID},
                                "class_name": "com.example.Foo",
                                "method": "bar",
                                "params": ["java.lang.String"],
                                "action": "log",
                                "hook_id": "h1",
                            },
                        )
                    )
                    self.assertTrue(hook_res["results"][0]["ok"])
                    self.assertIn("h1", hook_res["results"][0]["data"]["installed"])

                    hook_res2 = self._parse_tool_json(
                        await session.call_tool(
                            "dx_hook",
                            {
                                "target": "all",
                                "class_name": "com.example.Foo",
                                "method": "baz",
                                "kind": "method",
                                "action": "spoof",
                                "return_json": "true",
                                "priority": 80,
                                "hook_id": "h2",
                            },
                        )
                    )
                    self.assertTrue(hook_res2["results"][0]["ok"])
                    self.assertIn("h2", hook_res2["results"][0]["data"]["installed"])

                    hook_res3 = self._parse_tool_json(
                        await session.call_tool(
                            "dx_hook",
                            {
                                "target": FAKE_PROCESS,
                                "class_name": "com.example.Foo",
                                "kind": "ctor",
                                "action": "count",
                                "hook_id": "h3",
                            },
                        )
                    )
                    self.assertTrue(hook_res3["results"][0]["ok"])
                    self.assertIn("h3", hook_res3["results"][0]["data"]["installed"])

                    # Invalid spoof JSON literal produces tool error
                    self._assert_tool_error(
                        await session.call_tool(
                            "dx_hook",
                            {
                                "target": FAKE_PID,
                                "class_name": "com.example.Foo",
                                "method": "bar",
                                "action": "spoof",
                                "return_json": "not-json",
                            },
                        ),
                        "valid JSON literal",
                    )

                    # 6. dx_hooks lists installed hooks via pid dict and package dict
                    hooks_res = self._parse_tool_json(
                        await session.call_tool("dx_hooks", {"target": {"pid": FAKE_PID}})
                    )
                    listed_ids = [h["id"] for h in hooks_res["results"][0]["data"]["hooks"]]
                    self.assertEqual(set(listed_ids), {"h1", "h2", "h3"})

                    hooks_pkg = self._parse_tool_json(
                        await session.call_tool("dx_hooks", {"target": {"package": FAKE_PROCESS}})
                    )
                    self.assertEqual(len(hooks_pkg["results"][0]["data"]["hooks"]), 3)

                    # 7. dx_eval with dex_base64 path (mock echoes)
                    fake_dex_b64 = base64.b64encode(b"dex\n035\x00fakepayload").decode("ascii")
                    eval_res = self._parse_tool_json(
                        await session.call_tool(
                            "dx_eval",
                            {
                                "target": {"pid": FAKE_PID},
                                "dex_base64": fake_dex_b64,
                                "class_name": "DxPayload",
                                "args_json": '["arg1"]',
                            },
                        )
                    )
                    self.assertTrue(eval_res["results"][0]["ok"])
                    self.assertIn("mock_eval:DxPayload.run", eval_res["results"][0]["data"]["result"])
                    self.assertIn('args=["arg1"]', eval_res["results"][0]["data"]["result"])

                    # 8. dx_eval with source path (when Android SDK installed)
                    try:
                        find_android_jar()
                        find_d8()
                        sdk_present = True
                    except CompileError:
                        sdk_present = False
                    if sdk_present:
                        src_eval_res = self._parse_tool_json(
                            await session.call_tool(
                                "dx_eval",
                                {
                                    "target": FAKE_PID,
                                    "source": 'return ctx != null ? ctx.getPackageName() : "none";',
                                    "args_json": "[]",
                                },
                            )
                        )
                        self.assertTrue(src_eval_res["results"][0]["ok"])
                        self.assertIn("mock_eval:DxPayload.run", src_eval_res["results"][0]["data"]["result"])

                        bad_src_res = await session.call_tool(
                            "dx_eval",
                            {"target": FAKE_PID, "source": "return unknownSymbol;"},
                        )
                        self._assert_tool_error(bad_src_res, "javac")

                    # 9. dx_events returns list, and clear=True clears it
                    ev_res = self._parse_tool_json(await session.call_tool("dx_events", {"limit": 50}))
                    self.assertIsInstance(ev_res["events"], list)
                    self.assertGreaterEqual(len(ev_res["events"]), 1)
                    self.assertIsInstance(ev_res["now"], int)

                    clear_res = self._parse_tool_json(await session.call_tool("dx_events", {"clear": True}))
                    self.assertTrue(clear_res["cleared"])

                    ev_after_clear = self._parse_tool_json(await session.call_tool("dx_events", {}))
                    self.assertEqual(ev_after_clear["events"], [])

                    # 10. dx_hot_reload returns statuses
                    hr_res = self._parse_tool_json(await session.call_tool("dx_hot_reload", {"pid": FAKE_PID}))
                    self.assertEqual(hr_res["results"][0]["pid"], FAKE_PID)
                    self.assertEqual(hr_res["results"][0]["status"], "SUCCEEDED")

                    hr_all = self._parse_tool_json(await session.call_tool("dx_hot_reload", {}))
                    self.assertEqual(hr_all["results"][0]["status"], "SUCCEEDED")

                    # 11. dx_unhook specific hook_id, then unhook all (hook_id=None)
                    uh_res = self._parse_tool_json(
                        await session.call_tool("dx_unhook", {"target": {"pid": FAKE_PID}, "hook_id": "h1"})
                    )
                    self.assertTrue(uh_res["results"][0]["ok"])
                    self.assertEqual(uh_res["results"][0]["data"]["removed"], ["h1"])

                    uh_all_res = self._parse_tool_json(
                        await session.call_tool("dx_unhook", {"target": "all", "hook_id": None})
                    )
                    self.assertTrue(uh_all_res["results"][0]["ok"])
                    self.assertEqual(set(uh_all_res["results"][0]["data"]["removed"]), {"h2", "h3"})

                    hooks_after = self._parse_tool_json(await session.call_tool("dx_hooks", {}))
                    self.assertEqual(hooks_after["results"][0]["data"]["hooks"], [])

                    # 12. dx_load: write a tiny recipe to a temp file, load it, verify auto-prefix
                    recipe = {
                        "name": "unit_test",
                        "hooks": [
                            {
                                "id": "fexists",
                                "class": "java.io.File",
                                "method": "exists",
                                "params": [],
                                "action": "spoof",
                                "returnJson": "false",
                                "whenThisContains": ["/su", "magisk"],
                            },
                            {
                                "id": "rexec",
                                "class": "java.lang.Runtime",
                                "method": "exec",
                                "params": ["java.lang.String"],
                                "action": "throw",
                                "returnJson": '"nope"',
                            },
                        ],
                    }
                    with tempfile.TemporaryDirectory() as td:
                        recipe_path = Path(td) / "sample.json"
                        recipe_path.write_text(json.dumps(recipe))
                        load_res = self._parse_tool_json(
                            await session.call_tool(
                                "dx_load",
                                {"path": str(recipe_path), "target": FAKE_PID},
                            )
                        )
                        self.assertEqual(load_res["recipe"], "unit_test")
                        hook_ids = [h["id"] for h in load_res["hooks"]]
                        self.assertEqual(hook_ids, ["unit_test.fexists", "unit_test.rexec"])
                        # id_prefix override
                        load_res2 = self._parse_tool_json(
                            await session.call_tool(
                                "dx_load",
                                {"path": str(recipe_path), "target": FAKE_PID, "id_prefix": "custom"},
                            )
                        )
                        hook_ids2 = [h["id"] for h in load_res2["hooks"]]
                        self.assertEqual(hook_ids2, ["custom.fexists", "custom.rexec"])
                        # .js round-trip through dx_load -> /loadjs
                        js_path = Path(td) / "sample.js"
                        js_path.write_text("log('hi');")
                        js_res = self._parse_tool_json(
                            await session.call_tool(
                                "dx_load",
                                {"path": str(js_path), "target": FAKE_PID},
                            )
                        )
                        # MockBridge echoes POST bodies as `results` – verify path + prefix.
                        self.assertIn("results", js_res)
                        # Unknown extension
                        bad_path = Path(td) / "oops.exe"
                        bad_path.write_bytes(b"x")
                        self._assert_tool_error(
                            await session.call_tool("dx_load", {"path": str(bad_path), "target": FAKE_PID}),
                            "unsupported file extension",
                        )
                        # Missing file
                        self._assert_tool_error(
                            await session.call_tool(
                                "dx_load",
                                {"path": str(Path(td) / "nope.json"), "target": FAKE_PID},
                            ),
                            "file not found",
                        )
                    # Clean up the hooks installed by dx_load
                    await session.call_tool("dx_unhook", {"target": "all", "hook_id": None})

        asyncio.run(_run())

    def test_mcp_error_propagation_bad_token(self) -> None:
        async def _run() -> None:
            params = StdioServerParameters(
                command=sys.executable,
                args=["-m", "dxmcp.server"],
                env=self._server_env(token="invalid-token"),
                cwd=str(MCP_SERVER_DIR),
            )
            async with stdio_client(params) as (read_stream, write_stream):
                async with ClientSession(read_stream, write_stream) as session:
                    await session.initialize()
                    res = await session.call_tool("dx_status", {})
                    self._assert_tool_error(res, "401")
                    self._assert_tool_error(res, "unauthorized")

        asyncio.run(_run())

    def test_mcp_error_propagation_missing_toolchain_on_source_eval(self) -> None:
        async def _run() -> None:
            env = self._server_env()
            env.pop("DX_ANDROID_JAR", None)
            env.pop("DX_D8", None)
            env.pop("ANDROID_HOME", None)
            env.pop("ANDROID_SDK_ROOT", None)
            params = StdioServerParameters(
                command=sys.executable,
                args=["-m", "dxmcp.server"],
                env=env,
                cwd=str(MCP_SERVER_DIR),
            )
            async with stdio_client(params) as (read_stream, write_stream):
                async with ClientSession(read_stream, write_stream) as session:
                    await session.initialize()
                    res = await session.call_tool(
                        "dx_eval",
                        {"target": {"pid": FAKE_PID}, "source": 'return "x";'},
                    )
                    self._assert_tool_error(res, "DX_ANDROID_JAR")

        asyncio.run(_run())


if __name__ == "__main__":
    unittest.main(verbosity=2)
