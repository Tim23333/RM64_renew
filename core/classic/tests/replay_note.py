"""Replay locked Note inputs with an explicit host Stage clock approximation."""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import subprocess


CAPTURES = ("target-taps", "pure-open", "tnt-calibrated", "tnt-chain-paired")
ACTION = {"down": 0, "move": 1, "up": 2}
FRAME_US = 8333
SCREEN_WIDTH = 2772


def replay_commands(fixture, run):
    keys = run["record"]["keys"]
    origin_wall_offset = run["audio_anchor"]["ms_after_start_down"]
    inputs = run["injection"]["edges"]
    start_uptime = inputs[0]["event_uptime_ms"]
    commands = []
    frame_at = -FRAME_US

    def advance_before(end):
        nonlocal frame_at
        while frame_at < end:
            commands.append(f"A {frame_at}")
            frame_at += FRAME_US

    for edge in inputs[run["injection"]["menu_edges"]:]:
        stamp = (edge["event_uptime_ms"] - start_uptime - origin_wall_offset) * 1000
        advance_before(stamp)
        lane = int(edge["x"] * keys / SCREEN_WIDTH)
        commands.append(f"I {ACTION[edge['action']]} {edge['finger']} {lane} {stamp}")
    advance_before((fixture["structure"]["duration_ms"] + 300) * 1000)
    return commands


def replay(probe, fixture, run):
    imd = Path(fixture["imd"]["path"])
    keys = run["record"]["keys"]
    if hashlib.sha256(imd.read_bytes()).hexdigest() != run["chart_sha256"]:
        raise ValueError(f"chart identity changed: {imd}")
    commands = replay_commands(fixture, run) + ["P"]

    result = subprocess.run([str(probe), str(imd), str(keys), "0"],
                            input="\n".join(commands) + "\n", text=True, capture_output=True, timeout=25)
    if result.returncode:
        raise RuntimeError(f"probe failed ({result.returncode}): {result.stderr.strip()}")
    events = [tuple(map(int, line.split()[1:])) for line in result.stdout.splitlines() if line.startswith("E ")]
    hits = [event for event in events if 0 <= event[2] <= 4]
    observed = run["result_ui"]
    result_counts = {"perfect": sum(event[2] < 4 for event in hits),
                     "great": sum(event[2] == 4 for event in hits),
                     "miss": sum(event[2] == 5 for event in events)}
    return {"chart_sha256": run["chart_sha256"], "keys": keys, "role_id_on_device": run["record"]["role_id"],
            "audio_resume_after_menu_down_ms": run["audio_anchor"]["ms_after_start_down"],
            "native_perfect_great_miss": result_counts,
            "observed_perfect_great_miss": {name: observed[name] for name in result_counts},
            "accepted_hits": [{"note": e[0], "phase": e[1], "raw": e[2], "stage_us": e[7],
                               "contact": e[8], "segment": e[11]} for e in hits],
            "native_hit_count_by_note": dict(Counter(e[0] for e in hits))}


def check_checkpoints(capture, data):
    hits = data["accepted_hits"]
    by_note = data["native_hit_count_by_note"]
    if capture == "target-taps":
        return ([e["note"] for e in hits] == list(range(8))
                and data["native_perfect_great_miss"] == data["observed_perfect_great_miss"])
    if capture == "pure-open":
        return ([(e["note"], e["phase"], e["contact"]) for e in hits[:2]] == [(0, 0, 2), (1, 1, 4)]
                and data["native_perfect_great_miss"]["perfect"] == data["observed_perfect_great_miss"]["perfect"])
    if capture == "tnt-calibrated":
        return ([(e["note"], e["phase"]) for e in hits[:6]] == [(i, 0) for i in range(6)]
                and set(by_note) == {*range(6), 45} and by_note[45] > 1)
    # Both bends transfer one physical contact to the successor hold.
    return (list(by_note) == [25, 27, 28, 30] and all(e["phase"] == 1 for e in hits)
            and by_note[25] + by_note[27] == 12
            and {e["contact"] for e in hits if e["note"] in (25, 27)} == {0}
            and {e["contact"] for e in hits if e["note"] in (28, 30)} == {5})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--reference", type=Path, default=Path(__file__).resolve().parents[3] / "reference/k02-a")
    parser.add_argument("--receipt", type=Path)
    args = parser.parse_args()
    fixtures = {row["id"]: row for row in json.loads((args.reference / "fixture-index.json").read_text(encoding="utf-8"))["fixtures"]}
    runs = {row["capture"]: row for row in json.loads((args.reference / "note-results.json").read_text(encoding="utf-8"))["runs"]}
    cases = []
    for capture in CAPTURES:
        run = runs[capture]
        data = replay(args.probe.resolve(), fixtures[run["id"]], run)
        checkpoints = check_checkpoints(capture, data)
        exact = data["native_perfect_great_miss"] == data["observed_perfect_great_miss"]
        cases.append({"capture": capture, "checkpoints": checkpoints, "terminal_bucket_match": exact, **data})
        print(f"{capture} checkpoints={checkpoints} terminal_buckets={exact} "
              f"host={data['native_perfect_great_miss']} device={data['observed_perfect_great_miss']}")
    passed = all(case["checkpoints"] for case in cases)
    report = {"status": "PASS_REPLAY_CHECKPOINTS" if passed else "FAIL_REPLAY_CHECKPOINTS",
              "frame_us": FRAME_US, "host_role": 0, "host_hold_offset_us": 0,
              "clock_scope": "Android event uptime relative to audio service resume; Stage frame cadence approximated",
              "checks": cases}
    if args.receipt:
        args.receipt.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(report["status"])
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
