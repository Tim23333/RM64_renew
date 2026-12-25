"""Round automation tests. Live scoring and input require the Android dev build."""
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rm64_api import APIError, Client
from rm64_play import execute


class Game:
    def __init__(self, mode="classic", bad=None):
        self.mode = mode
        self.bad = bad or {}
        self.actions = []
        self.phase = "catalog"
        self.runs = 0

    def call(self, method, args=None):
        if method.endswith(".detail"):
            if args["id"] == "missing":
                raise APIError("not found")
            return {"keys": 4, "history": {"runs": self.runs}, "noteCount": 3}
        if method == "scene.selectChart":
            self.phase = "detail"
        elif method == "scene.roundAction":
            action = args["action"]
            self.actions.append(action)
            self.phase = {"start": "items", "autoStart": "items", "confirm": "playing", "pause": "paused",
                          "resume": "playing", "return": "catalog"}[action]
            if action == "return" and self.mode == "classic":
                self.runs += 1
        elif method == "scene.state":
            state = dict(mode=self.mode, foreground=True, phase=self.phase, chartId="c", roundId=11,
                         automatic=self.mode == "papa", score=123, outcome=0)
            state.update(self.bad.get(self.phase, {}))
            if self.phase == "playing" and self.mode == "papa":
                self.phase = "result"
            return state
        elif method == "classic.drive":
            if args != {"roundId": 11, "id": "c"}:
                raise AssertionError("Unbound drive")
            if self.phase == "result":
                return {"playing": False}
            self.phase = "result"
            return dict(playing=True, contacts=3, events=6, maxPointers=2)
        elif method == "performance.sample":
            return {"frames": {"fps": 55}}
        else:
            raise AssertionError(method)


class Play(unittest.TestCase):
    def test_round_trip(self):
        game = Game()
        report = execute(game, "play.run", dict(mode="classic", id="c", keys=4, pause=True, sampleMs=500))
        self.assertTrue(report["ok"], report)
        self.assertEqual(report["savedRuns"], 1)
        self.assertEqual(report["input"]["maxPointers"], 2)
        self.assertEqual(report["performance"]["frames"]["fps"], 55)
        self.assertEqual(game.actions, ["start", "confirm", "pause", "resume", "return"])

    def test_papa_auto(self):
        game = Game("papa")
        report = execute(game, "play.run", dict(mode="papa", id="c"))
        self.assertTrue(report["ok"], report)
        self.assertEqual(report["savedRuns"], 0)
        self.assertEqual(game.actions, ["autoStart", "confirm", "return"])

    def test_fail_closed_on_change(self):
        for bad in ({"items": {"mode": "online"}}, {"items": {"chartId": "wrong"}},
                    {"items": {"foreground": False}}, {"playing": {"roundId": 12}},
                    {"result": {"recordState": "save-failed"}}):
            game = Game(bad=bad)
            log = []
            report = execute(game, "play.batch", {"charts": [dict(mode="classic", id="c")] * 3}, log.append)
            self.assertEqual((report["attempted"], report["failed"], report["remaining"]), (1, 1, 2))
            self.assertEqual(log, report["results"])
            self.assertNotIn("return", game.actions)
            self.assertEqual(game.actions.count("start"), 1)

    def test_invalid_batch_rejected_before_start(self):
        game = Game()
        for bad in ({"mode": "pk", "id": "c"}, {"mode": "papa", "id": "c", "keys": 4},
                    {"mode": "classic", "id": ""}):
            with self.assertRaises(ValueError):
                execute(game, "play.batch", {"charts": [dict(mode="classic", id="c"), bad]})
        self.assertFalse(game.actions)

    def test_cancellation_does_not_start_a_second_chart(self):
        game = Game()
        rows = []
        report = execute(game, "play.batch", {"charts": [dict(mode="classic", id="c")] * 2},
                         rows.append, lambda: bool(rows))
        self.assertEqual(report["remaining"], 1)
        self.assertEqual(game.actions.count("start"), 1)

    def test_incomplete_input_is_not_a_pass(self):
        game = Game()
        original = game.call
        def partial(method, args=None):
            value = original(method, args)
            if method == "classic.drive" and value["playing"]:
                value["truncated"] = 1
            return value

        game.call = partial
        row = execute(game, "play.run", dict(mode="classic", id="c"))
        self.assertTrue(row["completed"])
        self.assertFalse(row["ok"])
        self.assertFalse(row["input"]["complete"])

    def test_verify_continues_and_does_not_play(self):
        game = Game()
        report = execute(game, "play.verify", {"charts": [dict(mode="classic", id=i) for i in ("missing", "c")]})
        self.assertEqual((report["passed"], report["failed"]), (1, 1))
        self.assertFalse(game.actions)

    def test_unique_control(self):
        client = Client("device")
        control = {"name": "Button", "id": "only"}
        with patch.object(client, "_exchange", return_value={"controls": [control] * 2}) as call:
            with self.assertRaises(APIError):
                client.call("scene.activateNamed", {"name": "Button"})
            self.assertEqual(call.call_count, 1)
        with patch.object(client, "_exchange", side_effect=[{"controls": [control]}, {}]) as call:
            client.call("scene.activateNamed", {"name": "Button"})
            self.assertEqual(call.call_args.args[:2], ("scene.activate", {"id": "only"}))

    def test_wait_matches_one_snapshot(self):
        client = Client("device")
        with patch.object(client, "_exchange", side_effect=[{"mode": "classic"}, {"phase": "detail"},
                {"phase": "detail", "mode": "classic"}]) as call:
            client.call("scene.wait", {"mode": "classic", "phase": "detail"})
            self.assertEqual(call.call_count, 3)


if __name__ == "__main__":
    unittest.main()
