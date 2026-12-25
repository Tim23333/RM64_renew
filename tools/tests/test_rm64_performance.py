"""Synthetic SurfaceFlinger and process dumps, no adb or attached device."""

import importlib.util
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("rm64_performance", Path(__file__).resolve().parents[1] / "rm64_performance.py")
perf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(perf)


def latency(*milliseconds):
    return "10000000\n" + "".join(f"42\t{ms * 1_000_000}\t999\n" for ms in milliseconds)


def stat(ticks, start=722):
    return f"123 (test game) S {'0 ' * 10}{ticks} 5 {'0 ' * 6}{start} 0"


class Metrics(unittest.TestCase):
    def test_actual_present_column_filters_pending_and_duplicates(self):
        data = latency(90, 0, 70, 90) + "51 9223372036854775807 53\nnoise\n"
        self.assertEqual(perf._latency(data), (10000000, [70000000, 90000000]))

    def test_percentiles_jank_and_overlap(self):
        # Ignore 900 ms before the first in-window frame. Count the interval
        # spanning the two overlapping dumps exactly once.
        dumps = [latency(100), latency(100, *range(1000, 1510, 10)),
                 latency(1500, *range(1510, 1960, 10), 1970, 1990, 2010, 2040, 2080)]
        result = perf._frames(list(map(perf._latency, dumps)), 2)
        self.assertEqual(result["frameCount"], 101)
        self.assertEqual(result["intervalCount"], 100)
        self.assertEqual((result["fps"], result["refreshHz"]), (50.5, 100))
        self.assertEqual([result[k] for k in ("p50Ms", "p95Ms", "p99Ms", "maxMs")], [10, 10, 30, 40])
        self.assertEqual((result["jankThresholdMs"], result["jankCount"]), (15, 5))

    def test_ring_overwrite_does_not_invent_a_stall(self):
        frames = perf._frames(list(map(perf._latency, [latency(1), latency(1, 11, 21), latency(2011, 2021)])), 2)
        self.assertEqual(frames["historyGaps"], 1)
        self.assertIsNone(frames["fps"])
        self.assertEqual(frames["maxMs"], 10)
        self.assertEqual(frames["jankCount"], 0)

    def test_unreadable_final_dump_keeps_intervals_without_guessing_fps(self):
        frames = perf._frames(list(map(perf._latency, [latency(1), latency(1, 11, 21), "denied"])), 2)
        self.assertIsNone(frames["fps"])
        self.assertEqual(frames["p50Ms"], 10)

    def test_missing_data_is_distinct_from_zero(self):
        for baseline, end, reason in [("", "permission denied", "latency_unavailable"),
                                      (latency(20), latency(20), "no_new_frames"),
                                      (latency(20), latency(20, 60), "insufficient_intervals"),
                                      ("", latency(20, 30, 40), "no_new_frames")]:
            result = perf._frames([perf._latency(baseline), perf._latency(end)], 1)
            self.assertFalse(result["available"])
            self.assertEqual(result["reason"], reason)
        self.assertFalse(perf._memory("No process")["available"])
        self.assertEqual(perf._memory(" TOTAL   0   10   20")["pssKiB"], 0)
        self.assertEqual(perf._memory(" TOTAL 12345 789")["pssKiB"], 12345)
        self.assertIsNone(perf._ticks(stat(5), 999))


class AdbSample(unittest.TestCase):
    def setUp(self):
        self.clock = 100.0
        self.dumps = iter([latency(10), latency(10, 20, 30), latency(20, 30, 50)])
        self.stats = iter([stat(10), stat(110)])
        self.focus = "123\nmCurrentFocus=Window{533ff u0 com.rmengine64.dev/com.cocos.game.AppActivity}"
        self.ticks = "100"
        self.cpuinfo = " 12.2% 123/com.rmengine64.dev: 10% user + 2.2% kernel"
        self.commands = []
        self.enterContext(patch.object(perf.time, "monotonic", side_effect=lambda: self.clock))
        self.enterContext(patch.object(perf.time, "sleep", side_effect=self.advance))
        self.run = self.enterContext(patch.object(perf.subprocess, "run", side_effect=self.adb))

    def advance(self, seconds):
        self.clock += seconds

    def adb(self, command, **options):
        self.assertEqual(command[:-1], ["adb", "-s", "device", "exec-out", "sh", "-c"])
        self.assertFalse(options.get("shell"))
        self.assertGreater(options["timeout"], 0)
        script = command[-1]
        self.commands.append(script)
        if script.startswith("pidof com.rmengine64.dev;"):
            reply = self.focus
        elif script == "getconf CLK_TCK":
            reply = self.ticks
        elif script == "run-as com.rmengine64.dev cat /proc/123/stat":
            reply = next(self.stats)
        elif script == "dumpsys SurfaceFlinger --latency 'SurfaceView[com.rmengine64.dev/com.cocos.game.AppActivity](BLAST)#0'":
            reply = next(self.dumps)
        elif script.startswith("dumpsys cpuinfo"):
            reply = self.cpuinfo
        elif script == "dumpsys meminfo 123":
            reply = "TOTAL PSS: 20,142     TOTAL RSS: 24,333    TOTAL SWAP PSS: 0"
        else:
            self.fail(script)
        return subprocess.CompletedProcess(command, 0, (reply + "\r\n").encode())

    def test_full_call(self):
        result = perf.sample("device", duration_ms=800)
        self.assertEqual(result["package"], "com.rmengine64.dev")
        self.assertEqual(result["durationMs"], 800)
        self.assertEqual(result["frames"]["jankCount"], 1)
        self.assertEqual(result["cpu"], {"available": True, "source": "proc", "percent": 125, "durationMs": 800})
        self.assertEqual(result["memory"], {"available": True, "pssKiB": 20142, "rssKiB": 24333})

    def test_cpu_fallback_identifies_different_window(self):
        self.ticks = "unsupported option"
        cpu = perf.sample("device", duration_ms=800)["cpu"]
        self.assertEqual(cpu["percent"], 12.2)
        self.assertIsNone(cpu["durationMs"])
        self.assertEqual(cpu["source"], "dumpsys cpuinfo")

    def test_no_other_process_cpu(self):
        self.stats = iter(["permission denied", "permission denied"])
        self.cpuinfo = "9% 9123/com.rmengine64.dev: 9% user"
        result = perf.sample("device", duration_ms=800)
        self.assertFalse(result["cpu"]["available"])
        self.assertIsNone(result["cpu"]["percent"])

    def test_background_rejected_before_collecting(self):
        self.focus = self.focus.replace(".dev/", ".rm64/")
        with self.assertRaisesRegex(RuntimeError, "foreground"):
            perf.sample("device")
        self.assertEqual(len(self.commands), 1)

    def test_loss_of_focus(self):
        def lose_focus(seconds):
            self.advance(seconds)
            self.focus = "123\nmCurrentFocus=null"
        with patch.object(perf.time, "sleep", side_effect=lose_focus), self.assertRaisesRegex(RuntimeError, "foreground"):
            perf.sample("device")

    def test_pid_reuse_rejected(self):
        self.stats = iter([stat(10), stat(15, start=888)])
        with self.assertRaisesRegex(RuntimeError, "restarted"):
            perf.sample("device", duration_ms=800)

    def test_timeouts(self):
        with self.assertRaises(TimeoutError):
            perf.sample("device", timeout=0.05)
        self.run.side_effect = subprocess.TimeoutExpired("adb", 1)
        with self.assertRaises(TimeoutError):
            perf.sample("device")

    def test_invalid_arguments(self):
        for args in [("", 250), ("-d", 250), ("device", False), ("device", 60001), ("device", 250.1)]:
            with self.assertRaises(ValueError):
                perf.sample(args[0], duration_ms=args[1])
        self.run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
