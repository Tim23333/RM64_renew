"""Compare host-round's complete event stream across host submission cadences.

The host-round implementation owns the deterministic chart Update schedule. This
driver varies only A commands: identical input edges retain their original order
and are submitted before the first inclusive host frame. K02's explicit Stage
replay remains a separate baseline, not an oracle for the new host cadence.
"""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess

from accept_session import FIELDS, ROOT, paired_chain, through_duration
from replay_note import replay_commands


HOST_ORIGIN_US = 875123000
CAPTURES = ("target-taps", "pure-open", "tnt-chain-paired")
CADENCES = ("60hz", "120hz", "irregular")
IRREGULAR_US = (1000, 41000, 7000, 83000, 2000, 17000, 137000, 5000)
CHART_PINS = {
    "target-4ez": "b27f9bb46bb79d19c43a24a55c3ca4345ef163c01742fd5967f15ce573e7630c",
    "pureruby-5ez": "28b422cc17aaea9fe80af53b51ef230ee061dc1cbaa00da4a7cce58cd5851fe8",
    "tnt-6ez": "39e2c5c3659fbd2e3c07b5b4471d70568209720008f91ea6941b7b20d80280c0",
}


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def stage_commands(fixture, run):
    duration = fixture["structure"]["duration_ms"] * 1000
    if run["capture"] == "tnt-chain-paired":
        return list(paired_chain(duration))
    return list(through_duration(replay_commands(fixture, run), duration))


def input_edges(commands):
    # Extract the controlled 6K timestamps from paired_chain itself. In particular
    # do not substitute the audio-anchored Note capture's 26,076 ms UP.
    edges = []
    for line in commands:
        if line.startswith("I "):
            action, contact, lane, stamp = map(int, line.split()[1:])
            edges.append((stamp, action, contact, lane))
    if any(left[0] > right[0] for left, right in zip(edges, edges[1:])):
        raise ValueError("fixture input edges are not in timestamp order")
    return edges


def frame_times(duration, cadence):
    # Integer rational 60/120 Hz host frames; 8,333 us is a chart policy,
    # not a rounded host-render frame duration.
    yield 0
    index, stamp = 1, 0
    while True:
        if cadence == "irregular":
            stamp += IRREGULAR_US[(index - 1) % len(IRREGULAR_US)]
        elif cadence in ("60hz", "120hz"):
            stamp = index * 1000000 // (60 if cadence == "60hz" else 120)
        else:
            raise ValueError(f"unknown cadence: {cadence}")
        if stamp >= duration:
            break
        yield stamp
        index += 1
    if duration:
        yield duration


def host_commands(edges, duration, cadence, origin=HOST_ORIGIN_US):
    if duration < 0 or any(stamp < 0 or stamp > duration for stamp, *_ in edges):
        raise ValueError("fixture input lies outside the host replay interval")
    commands = [f"S {origin}"]
    edge_index = 0
    for frame in frame_times(duration, cadence):
        # <= is intentional. Equal-time edges retain capture order and precede
        # A, including UP at a 6K tail boundary. Never advance past pending input.
        while edge_index < len(edges) and edges[edge_index][0] <= frame:
            stamp, action, contact, lane = edges[edge_index]
            commands.append(f"I {action} {contact} {lane} {origin + stamp}")
            edge_index += 1
        commands.append(f"A {origin + frame}")
    return commands


def invoke(probe, mode, path, keys, role, commands):
    try:
        process = subprocess.run(
            [str(probe), mode, str(path), str(keys), str(role)],
            input=("\n".join(commands) + "\n").encode("ascii"),
            capture_output=True, timeout=30,
        )
    except subprocess.TimeoutExpired as error:
        raise RuntimeError(f"{mode} timed out after 30 s; stdout={error.stdout!r}; stderr={error.stderr!r}") from error
    if process.returncode:
        raise RuntimeError(f"{mode} exit={process.returncode}; stderr={process.stderr!r}; stdout_tail={process.stdout[-2000:]!r}")
    return process.stdout


def result_fields(row):
    values = tuple(map(int, row.split()))
    if len(values) != len(FIELDS):
        raise ValueError(f"R field count {len(values)}, expected {len(FIELDS)}: {row!r}")
    return dict(zip(FIELDS, values))


def parse_host(output):
    rows = output.splitlines()
    if not rows or not rows[-1].startswith(b"R "):
        raise ValueError(f"missing final R row: {output[-2000:]!r}")
    events = rows[:-1]
    if any(not row.startswith(b"E ") or not row[2:].strip() for row in events):
        raise ValueError("expected only populated E rows before final R")
    result = result_fields(rows[-1][2:])
    if len(events) != result["events"]:
        raise ValueError(f"E rows={len(events)} but R.events={result['events']}")
    # Keep byte rows, including field order, whitespace, stamps and presence bits.
    # Only transport line endings are ignored; no sorting or numeric E projection.
    return events, rows[-1], result


def differences(actual, expected):
    return {key: {"actual": actual[key], "expected": value}
            for key, value in expected.items() if actual[key] != value}


def summary(result):
    return {**result, "perfect": sum(result[f"p{i}"] for i in range(4))}


def expected_record(run, duration):
    record, ui = run["record"], run["result_ui"]
    return {"chart_us": duration, "score": record["score"], "maximum": ui["max_score"],
            "quota": ui["reference_keys"], "max_combo": ui["max_combo"],
            "perfect": ui["perfect"], "great": ui["great"], "miss": ui["miss"],
            "rating": {"D": 1}[ui["rating"]]}


def compare_streams(reference, observed, name):
    expected_events, expected_row, expected_result = reference
    events, row, result = observed
    for index in range(max(len(expected_events), len(events))):
        expected = expected_events[index] if index < len(expected_events) else None
        actual = events[index] if index < len(events) else None
        if actual != expected:
            raise ValueError(
                f"{name}: first E difference at index {index}; expected={expected!r}, actual={actual!r}; "
                f"counts={len(expected_events)}/{len(events)}; "
                f"previous_expected={expected_events[max(0, index - 2):index]!r}; "
                f"previous_actual={events[max(0, index - 2):index]!r}"
            )
    if row != expected_row:
        raise ValueError(f"{name}: R differs: {differences(result, expected_result)!r}; "
                         f"expected_bytes={expected_row!r}; actual_bytes={row!r}")


def verify_fixture(probe, fixture, run):
    path = Path(fixture["imd"]["path"])
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if (digest != CHART_PINS[fixture["id"]] or digest != fixture["imd"]["sha256"]
            or digest != run["chart_sha256"]):
        raise ValueError(f"pinned chart identity changed: {path}; actual={digest}")
    keys, role = run["record"]["keys"], run["record"]["role_id"]
    if keys != fixture["selection_keys"]:
        raise ValueError("fixture selection and captured key count differ")
    duration = fixture["structure"]["duration_ms"] * 1000
    stage = stage_commands(fixture, run)
    edges = input_edges(stage)
    expected = expected_record(run, duration)
    baseline = result_fields(invoke(probe, "round", path, keys, role, stage).strip())
    baseline_differences = differences(summary(baseline), expected)
    # This audio-anchored capture has matching buckets but no exact original Stage timestamps.
    known_difference = {"score": {"actual": 1600, "expected": 1549}} if run["capture"] == "target-taps" else {}
    if baseline_differences != known_difference:
        raise ValueError(f"K02 explicit Stage baseline disagrees with existing Note record: {baseline_differences!r}")
    reference = None
    cadences = {}
    for cadence in CADENCES:
        try:
            commands = host_commands(edges, duration, cadence)
            observed = parse_host(invoke(probe, "host-round", path, keys, role, commands))
            result = observed[2]
            identity = {"round_id": 1, "generation": 1, "keys": keys, "role": role,
                        "outcome": 0, "eligible": 1}
            identity_differences = differences(result, identity)
            if identity_differences:
                raise ValueError(f"host result identity/terminal status: {identity_differences!r}")
            if reference is None:
                reference = observed
            else:
                compare_streams(reference, observed, cadence)
            cadences[cadence] = {
                "commands": len(commands), "events": len(observed[0]),
                "event_rows_sha256": hashlib.sha256(b"\n".join(observed[0])).hexdigest(),
                "result": result,
            }
        except (OSError, ValueError, RuntimeError) as error:
            raise RuntimeError(f"{run['capture']} / {cadence} / origin={HOST_ORIGIN_US}: {error}") from error
    return {
        "fixture": fixture["id"], "chart_sha256": digest, "keys": keys, "role": role,
        "input_edges": edges, "duration_us": duration,
        "stage_baseline": {"result": baseline, "note_differences": baseline_differences},
        "host_vs_note_differences": differences(summary(reference[2]), expected),
        "host_vs_stage_differences": differences(reference[2], baseline),
        "cadences": cadences,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--reference", type=Path, default=ROOT / "reference/k02-a")
    parser.add_argument("--receipt", type=Path)
    parser.add_argument("--include-target-zero", action="store_true")
    args = parser.parse_args()
    fixtures = {row["id"]: row for row in read(args.reference / "fixture-index.json")["fixtures"]}
    runs = {row["capture"]: row for row in read(args.reference / "note-results.json")["runs"]}
    captures = CAPTURES + (("target-zero",) if args.include_target_zero else ())
    report = {"status": "FAIL_HOST_CADENCE", "host_origin_us": HOST_ORIGIN_US,
              "comparison": "all ordered E byte rows and complete R byte row; transport line endings ignored",
              "original_scope": "Stage baseline totals only; original full event sequence is not captured",
              "checks": {}}
    try:
        for capture in captures:
            try:
                run = runs[capture]
                check = verify_fixture(args.probe.resolve(), fixtures[run["id"]], run)
                report["checks"][capture] = check
                print(f"{capture}: E/R identical across {', '.join(CADENCES)}; "
                      f"host_vs_note={check['host_vs_note_differences']}")
            except (OSError, ValueError, RuntimeError) as error:
                raise RuntimeError(f"fixture {capture}: {error}") from error
        changed = any(check["host_vs_stage_differences"] for check in report["checks"].values())
        report["status"] = ("PASS_HOST_CADENCE_WITH_STAGE_DIFFERENCES" if changed else "PASS_HOST_CADENCE")
    except (OSError, ValueError, RuntimeError) as error:
        report["error"] = str(error)
    if args.receipt:
        args.receipt.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(report["status"])
    if "error" in report:
        print(report["error"])
    return 1 if "error" in report else 0


if __name__ == "__main__":
    raise SystemExit(main())
