"""Offline MCP protocol and operation coverage tests. Install tools/requirements-mcp.txt."""
from pathlib import Path
import json
import re
import sys
import tempfile
import unittest
from unittest.mock import Mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
try:
    from mcp.shared.memory import create_connected_server_and_client_session
except ModuleNotFoundError as exc:
    if exc.name != "mcp":
        raise
    raise unittest.SkipTest("Optional MCP SDK not installed") from exc

from rm64_api import HOST_METHODS
from rm64_mcp import create_server, registry, tool_name


class Protocol(unittest.IsolatedAsyncioTestCase):
    async def test_default_read_only_and_validation(self):
        client = Mock()
        client.call.return_value = {"charts": 12}
        async with create_connected_server_and_client_session(create_server(client)) as session:
            tools = (await session.list_tools()).tools
            self.assertTrue(all(t.annotations.readOnlyHint for t in tools))
            self.assertNotIn("rm64_scene_activate", {t.name for t in tools})
            for method, args in (("library.importZip", {"path": "write.zip"}), ("classic.catalog", {"keys": 7}),
                                 ("system.info", {"serial": "other"}), ("scene.open", {"page": "pk"})):
                self.assertTrue((await session.call_tool(tool_name(method), args)).isError)
            client.call.assert_not_called()
            r = await session.call_tool("rm64_classic_catalog", {"keys": 5})
            self.assertFalse(r.isError)
            self.assertEqual(json.loads(r.content[0].text), {"charts": 12})
            client.call.assert_called_once_with("classic.catalog", {"keys": 5})

    async def test_control_is_separate_from_import(self):
        client = Mock()
        client.call.return_value = {"page": "modes"}
        async with create_connected_server_and_client_session(create_server(client, True)) as session:
            methods = {t.name for t in (await session.list_tools()).tools}
            self.assertNotIn("rm64_library_importZip", methods)
            self.assertTrue((await session.call_tool("rm64_scene_open", {"page": "unknown"})).isError)
            client.call.assert_not_called()
            self.assertFalse((await session.call_tool("rm64_scene_open", {"page": "modes"})).isError)
            client.call.assert_called_once_with("scene.open", {"page": "modes"})

    async def test_import_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve() / "allowed"
            root.mkdir()
            (root.parent / "outside.zip").touch()
            (root / "inside.zip").touch()
            client = Mock()
            client.call.return_value = "ok"
            async with create_connected_server_and_client_session(create_server(client, import_root=root)) as session:
                self.assertNotIn("rm64_scene_activate", {t.name for t in (await session.list_tools()).tools})
                denied = await session.call_tool("rm64_library_importZip", {"path": "../outside.zip"})
                self.assertTrue(denied.isError)
                client.call.assert_not_called()
                allowed = await session.call_tool("rm64_library_importZip", {"path": "inside.zip"})
                self.assertFalse(allowed.isError)
                client.call.assert_called_once_with("library.importZip", {"path": str(root / "inside.zip")})

    async def test_replay_and_removal_are_separately_gated(self):
        reads = registry()
        control = registry(True)
        self.assertTrue({"rm64_play_verify", "rm64_performance_sample"} <= reads.keys())
        self.assertFalse({"rm64_play_run", "rm64_play_batch", "rm64_input_multiTouch"} & reads.keys())
        self.assertNotIn("rm64_song_purge", control)
        self.assertNotIn("rm64_class_delete", registry(destructive=True))
        client = Mock()
        client.call.return_value = {}
        async with create_connected_server_and_client_session(create_server(client, True, destructive=True)) as session:
            for method, args in (("song.purge", {"songId": "s", "confirm": False}),
                                 ("class.delete", {"playlistId": "p"}),
                                 ("play.run", {"mode": "online", "id": "c"}),
                                 ("play.batch", {"charts": []}),
                                 ("input.multiTouch", {"contacts": [{"id": 2, "points": []}]})):
                self.assertTrue((await session.call_tool(tool_name(method), args)).isError)
            client.call.assert_not_called()
            args = {"charts": [{"mode": "classic", "id": "c", "keys": 6}], "sampleMs": 500}
            self.assertFalse((await session.call_tool("rm64_play_batch", args)).isError)
            self.assertEqual(client.call.call_args.args, ("play.batch", args))
            self.assertTrue(client.call.call_args.kwargs["cancelled"]())

    async def test_scene_acceptance_and_custom_fps(self):
        self.assertNotIn("rm64_acceptance_run", registry())
        client = Mock()
        client.call.return_value = {"ok": True}
        async with create_connected_server_and_client_session(create_server(client, True)) as session:
            for rate in (0, 120, 137, 240, 360):
                result = await session.call_tool("rm64_display_setLimit", {"rate": rate})
                self.assertFalse(result.isError)
            for rate in (-1, 1.5, "120"):
                result = await session.call_tool("rm64_display_setLimit", {"rate": rate})
                self.assertTrue(result.isError)
            result = await session.call_tool("rm64_acceptance_run", {})
            self.assertFalse(result.isError)
            self.assertEqual(client.call.call_args.args, ("acceptance.run", {}))

    async def test_progress(self):
        client = Mock()
        def batch(method, arguments, *, progress, cancelled):
            self.assertFalse(cancelled())
            progress({"mode": "papa", "ok": True})
            return {"passed": 1}

        messages = []
        async def receive(n, total, status):
            messages.append((n, total, status))

        client.call.side_effect = batch
        async with create_connected_server_and_client_session(create_server(client, True)) as session:
            result = await session.call_tool("rm64_play_batch", {"charts": [{"mode": "papa", "id": "c"}]},
                                             progress_callback=receive)
            self.assertFalse(result.isError)
            self.assertEqual(messages, [(1, 1, "papa passed")])

    def test_registry_matches_game_methods(self):
        java = (ROOT / "bridge/jsb/android/dev/Rm64DevApi.java").read_text("utf-8")
        ts = (ROOT / "app/assets/scripts/pages/game-api.ts").read_text("utf-8")
        actual = set(re.findall(r'case "([\w.]+)":', java))
        actual.update(re.findall(r"'(scene\.\w+)'", ts))
        self.assertEqual(actual | HOST_METHODS, {method for method, tool in registry(True, True, True).values()})


if __name__ == "__main__":
    unittest.main()
