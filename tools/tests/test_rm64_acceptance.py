"""Safety, report and scenario contract tests. Device rendering requires live acceptance."""
from pathlib import Path
import sys
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rm64_acceptance import execute, Suite


class Acceptance(unittest.TestCase):
    def test_invalid_arguments_before_any_game_call(self):
        client = Mock()
        for args in ({"retry": True}, {"charts": [{"mode": "online", "id": "bad"}]},
                     {"charts": [{"mode": "classic", "id": "ok"}, {"mode": "pk", "id": "bad"}]},
                     {"sampleMs": 1}, {"timeoutSeconds": -1}, {"unknown": True}):
            with self.assertRaises(ValueError):
                execute(client, args)
        client.call.assert_not_called()

    def test_cancelled_client_does_not_issue_requests(self):
        client = Mock()
        report = execute(client, {}, cancelled=lambda: True)
        self.assertFalse(report["ok"])
        client.call.assert_not_called()

    def test_preflight_rejects_busy_or_unfocused(self):
        for state in ({"page": "lobby", "foreground": False}, {"page": "lobby", "foreground": True, "busy": True},
                      {"page": "round", "foreground": True}):
            client = Mock()
            client.call.side_effect = [{"package": "com.rmengine64.dev"}, state]
            report = execute(client, {})
            self.assertFalse(report["ok"])
            self.assertEqual(report["results"][0]["mode"], "preflight")
            self.assertEqual(client.call.call_count, 2)

    def test_import_in_progress_blocks_navigation(self):
        client = Mock()
        client.call.side_effect = [{"package": "com.rmengine64.dev"}, {"page": "lobby", "foreground": True},
                                   {"active": False}, "importing\nprogress"]
        report = execute(client, {})
        self.assertEqual(report["failed"], 1)
        self.assertEqual(client.call.call_count, 4)

    def test_no_authenticated_page_is_opened(self):
        client = Mock()
        client.call.return_value = {"enabled": True, "phase": "authenticated"}
        suite = Suite(client, None, None)
        suite.guest("pk", "lobby", "rooms", "PkSignIn")
        self.assertEqual(suite.rows[0]["status"], "skipped")
        client.call.assert_called_once_with("pk.state", {})

    def test_wrong_control_fails_even_when_page_matches(self):
        client = Mock()
        client.call.side_effect = [{"page": "notice", "foreground": True}, {"controls": [{"name": "button"}]}]
        suite = Suite(client, None, None)
        with self.assertRaisesRegex(RuntimeError, "Missing controls"):
            suite.check("btnClose", page="notice")

    def test_retry_rejects_reused_round_id(self):
        suite = Suite(Mock(), None, None)
        suite.wait = Mock(return_value={"roundId": 123})
        with self.assertRaisesRegex(RuntimeError, "reused"):
            suite.retry({"mode": "classic", "keys": 4, "id": "local"})
        self.assertEqual([c.args[1]["action"] for c in suite.client.call.call_args_list[1:]],
                         ["start", "confirm", "pause", "retry"])

    def test_default_audit_never_starts_a_round(self):
        lib = dict(status="ready", libraryId="test", songs=1, charts=1, runs=0, recycled=0)
        data = {"system.info": {"package": "com.rmengine64.dev", "targetFps": 240},
                "scene.state": {"page": "lobby", "foreground": True}, "round.state": {"active": False},
                "library.importStatus": "ready", "library.summary": lib, "library.charts": [],
                "library.scan": {"ok": True, "changedCharts": [], "chartsChecked": 1}}
        client = Mock()
        client.call.side_effect = lambda method, params: data[method]
        events = []
        with patch.object(Suite, "navigation"), patch.object(Suite, "browse"), patch("rm64_acceptance.play") as play:
            play.return_value = {"failed": 0, "remaining": 0, "passed": 1}
            report = execute(client, {}, progress=events.append)
            self.assertTrue(report["ok"])
            self.assertEqual(events, report["results"])
            self.assertEqual(report["completedRounds"], 0)
            play.assert_called_once_with(client, "play.verify", {}, cancelled=None)


if __name__ == "__main__":
    unittest.main()
