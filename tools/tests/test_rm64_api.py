"""Dev transport contract with a fake adb process. No SDK or device required."""

from contextlib import redirect_stderr, redirect_stdout
import importlib.util
from io import StringIO
import json
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import zipfile


spec = importlib.util.spec_from_file_location("rm64_api", Path(__file__).resolve().parents[1] / "rm64_api.py")
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)


class Transport(unittest.TestCase):
    def test_scene_state_uses_one_authoritative_snapshot(self):
        client = api.Client("serial")
        state = {"page": "papa", "foreground": True, "phase": "items"}
        with patch.object(client, "_exchange", return_value=state) as exchange:
            self.assertEqual(client.call("scene.state"), state)
            exchange.assert_called_once()

    def setUp(self):
        self.client = api.Client("127.0.0.1:16384", "dev tools/adb")
        self.root = b"/data/user/0/com.rmengine64.dev/cache/rm64-api\n"
        self.reply = {"ok": True, "result": {"data": ["guest", None]}}
        self.calls = []
        self.uploads = {}
        self.queued = False
        self.sent = False
        self.pending = False
        self.key = None
        self.run = self.enterContext(patch.object(api.subprocess, "run", side_effect=self.fake_adb))

    def fake_adb(self, command, **kwargs):
        self.assertGreater(kwargs["timeout"], 0)
        self.assertLessEqual(kwargs["timeout"], 30)
        self.assertFalse(kwargs.get("shell"))
        self.assertEqual(command[:3], ["dev tools/adb", "-s", "127.0.0.1:16384"])
        self.assertEqual(command[4:-1], ["run-as", "com.rmengine64.dev", "sh", "-c"])
        self.assertTrue(command[-1].startswith(api._ENTER))
        script = command[-1][len(api._ENTER):]
        self.calls.append(script)
        if command[3] == "exec-in":
            name = re.fullmatch(r"set -C; cat > ([a-f0-9]{32}\.(?:tmp|zip))", script).group(1)
            self.assertNotIn(name, self.uploads)
            self.uploads[name] = kwargs["stdin"].read() if kwargs["stdin"] else kwargs["input"]
            if name.endswith(".tmp"):
                self.request = json.loads(self.uploads[name])
                self.key = self.request["id"]
                self.assertEqual(name, self.key + ".tmp")
            output = b""
        else:
            self.assertEqual(command[3], "exec-out")
            if script == "pwd":
                output = self.root
            elif "wc -c" in script:
                for name, content in self.uploads.items():
                    self.assertIn(f'$(wc -c < {name})" -eq {len(content)}', script)
                output = b"READY" if self.queued else b"WAIT"
                self.queued = True
            elif script.startswith("mv "):
                self.assertTrue(self.queued)
                self.assertFalse(self.sent)
                self.assertEqual(script, f"mv {self.key}.tmp {self.key}.req && printf SENT")
                self.sent = True
                output = b"SENT"
            else:
                self.assertTrue(self.sent)
                self.assertIn(f"cat {self.key}.res && rm {self.key}.res", script)
                if not self.pending:
                    self.pending = True
                    output = b"WAIT"
                elif isinstance(self.reply, BaseException):
                    raise self.reply
                elif isinstance(self.reply, bytes):
                    output = self.reply
                else:
                    output = json.dumps({"id": self.key, **self.reply}).encode() + b"DONE"
        return subprocess.CompletedProcess(command, 0, output, b"")

    def test_json_is_data_not_command_arguments(self):
        params = {"title": "曲名'\n$(echo test)", "serial": "other", "adb": "other",
                  "path": "../../a", "keys": 4}
        self.assertEqual(self.client.call("classic.catalog", params), self.reply["result"])
        self.assertEqual(self.request, {"id": self.key, "method": "classic.catalog", "params": params})
        self.assertNotIn("echo", "".join(self.calls))
        self.assertNotIn("..", "".join(self.calls))
        self.assertEqual(len(self.uploads), 1)

    def test_zip_stream_stays_binary_and_private(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "test game '曲库'.zip"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("test.txt", bytes(range(256)))
            self.reply = {"ok": True, "result": None}
            self.assertIsNone(self.client.call("library.importZip", {"path": path}))
            self.assertEqual(self.uploads[self.key + ".zip"], path.read_bytes())
            self.assertEqual(self.request["params"], {})
            self.assertNotIn("test game", "".join(self.calls))

    def test_local_validation(self):
        for serial in ["", " ", None, "-s"]:
            with self.assertRaises(ValueError):
                api.Client(serial)
        for method, params in [("../run", {}), ("a; echo", {}), ("system.info", []),
                               ("system.info", {"n": float("nan")}), ("library.importZip", {}),
                               ("library.importZip", {"path": __file__})]:
            with self.assertRaises(ValueError):
                self.client.call(method, params)
        self.run.assert_not_called()

    def test_wrong_sandbox_aborts_before_upload(self):
        for root in [b"run-as: package not debuggable", b"/data/user/0/com.rmengine64.rm64/cache/rm64-api"]:
            self.root = root
            with self.assertRaisesRegex(api.APIError, "run-as"):
                self.client.call("scene.state")
        self.assertEqual(self.calls, ["pwd", "pwd"])

    def test_game_error(self):
        self.reply = {"ok": False, "error": "not_ready"}
        with self.assertRaisesRegex(api.APIError, "not_ready"):
            self.client.call("library.summary")

    def test_mismatched_reply(self):
        self.reply["id"] = "unknown"
        with self.assertRaisesRegex(api.APIError, "mismatch"):
            self.client.call("scene.state")

    def test_malformed_reply(self):
        self.reply = b"not jsonDONE"
        with self.assertRaisesRegex(api.APIError, "Invalid JSON"):
            self.client.call("system.info")

    def test_timeout_does_not_resubmit(self):
        self.reply = subprocess.TimeoutExpired("adb", 30)
        with self.assertRaisesRegex(TimeoutError, "Check game state"):
            self.client.call("scene.state")
        self.assertEqual(sum(c.startswith("mv ") for c in self.calls), 1)
        self.assertEqual(len(self.uploads), 1)

    def test_cli(self):
        with redirect_stdout(StringIO()) as output, redirect_stderr(StringIO()) as errors:
            self.assertEqual(api.main(["--serial", "127.0.0.1:16384", "--adb", "dev tools/adb",
                                       "classic.catalog", '{"keys":4}']), 0)
        self.assertEqual(json.loads(output.getvalue()), self.reply["result"])
        self.assertEqual(errors.getvalue(), "")
        self.assertEqual(self.request["params"], {"keys": 4})


if __name__ == "__main__":
    unittest.main()
