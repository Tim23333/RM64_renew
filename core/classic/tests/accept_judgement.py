"""K02-C original-instruction differential driver (Python stdlib, silent host).

Compile interface: the C++17 probe links the Classic IMD reader, judgement and
PlaySession; this driver never compiles it. Executable protocol (integer us):
  probe windows: stdin `noteUs observedUs`; stdout `raw distanceMs` per line.
  probe IMD keys holdOffsetUs: stdin A stageUs / I action id lane stampUs /
    P / S noteId / C contactId. Actions: 0 down, 1 move, 2 up, 3 cancel_all.
    P drains events, including an empty batch, terminated by Z. Each event is
    E note phase raw subtype distanceMs lane carrierFlag stageUs contactId
      reportedStampUs reportedOrdinal segment. Absent optional fields are -1.
    S id state; C id matched working segment lane. No startup banners on stdout.
    Nonzero exit, malformed/missing/extra output and timeout fail acceptance.

Oracle: only actual_* scalar fields and observed result/state fields from the
two original receipts. No production module or historical RM64 is imported.
Phase is the adapter's name for an original caller address, not an extra oracle.
Stage/contact provenance absent from original evidence is a host contract.
Original effect/ACK bodies and UP pending removal did not execute; their final
side effects cannot be compared. Synthetic list order is not real activation
order evidence. Reconstructed prefixes and deferred dimensions are in receipts.

Run with -B; --self-test writes nothing. Runtime IMDs use a private temporary
directory under repo work/, removed on exit. Only --receipt persists a report.
Exit 0 means compared projections/host contracts passed, NOT all K02 accepted.
"""

import argparse
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile


REPO = Path(__file__).resolve().parents[3]
APK_SHA = "b46d981d54fa2cd60dcb3a37b81dc98f3baeb5a5a3cc0300780d6b9794cce795"
ENGINE_SHA = "db89529fc2b7ce86c24fbf43373943df3a37ab249c2af092f8c32844d52adcbb"
EVENT_FIELDS = ("note", "phase", "raw", "subtype", "distance", "lane", "flag",
                "stage_us", "contact", "reported_stamp_us", "reported_ordinal", "segment")
CALLER_PHASE = {"0x1b58d0": 0, "0x1b52f0": 1, "0x1b22c4": 2,
                "0x1b1908": 3, "0x1b1ab8": 3, "0x1b1974": 3,
                "0x1b3748": 4, "0x1b3010": 5}
COMMON_PENDING = [
    "result/effect/link/ACK receivers, original states_at_call ordering and full Android dispatch",
    "stageUs/contactId provenance and working-contact identity absent from original result ports",
    "companion libRMSpeed, roles/ST/statistics, complete linked MOVE and device/whole-song acceptance",
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def us(milliseconds):
    # Preserve Python round's ties-to-even conversion; do not truncate or add
    # judgement compensation. These original operands are exact quarter-ms.
    return round(milliseconds * 1000)


def synthetic_imd(notes):
    """Original ordinal order; notes are flag,tickMs,param,lane,state."""
    end = max([9000] + [row[1] + (row[2] if row[0] & 0x1f == 2 else 0) + 1
                        for row in notes])
    return (struct.pack("<II", end + 1000, 2)
            + struct.pack("<IdId", 0, 120.0, end, 120.0)
            + struct.pack("<HI", 0x0303, len(notes))
            + b"".join(struct.pack("<HIBi", flag, tick, lane, param)
                       for flag, tick, param, lane, _ in notes))


def read_reference(reference):
    sources = []
    documents = []
    for name, count in (("original-window-probe-receipt.json", 105),
                        ("k02-c-original-probe-receipt.json", 39)):
        path = reference / name
        data = path.read_bytes()
        doc = json.loads(data)
        require(doc["apk_sha256"] == APK_SHA and doc["engine_sha256"] == ENGINE_SHA,
                f"wrong original APK/ELF identity: {path}")
        require(len(doc["cases"]) == count, f"expected {count} original cases: {path}")
        sources.append({"path": str(path), "sha256": digest(data), "cases": count})
        documents.append(doc)
    require(len({c["case"] for c in documents[1]["cases"]}) == 39,
            "duplicate original caller case ID")
    return sources, documents[0]["cases"], documents[1]["cases"]


def invoke(command, stdin):
    completed = subprocess.run(command, input=stdin, text=True, encoding="ascii",
                               capture_output=True, timeout=30)
    require(completed.returncode == 0,
            f"probe exit {completed.returncode}: {completed.stderr}; stdout={completed.stdout}")
    return completed.stdout.splitlines(), completed.stderr


def parse_session(lines, commands):
    """Consume exactly one response per P/S/C, retaining every empty P batch."""
    cursor = 0
    responses = []
    for command in commands:
        parts = command.split()
        tag = parts[0]
        if tag not in ("P", "S", "C"):
            continue
        if tag == "P":
            events = []
            while cursor < len(lines) and lines[cursor] != "Z":
                row = lines[cursor].split()
                require(len(row) == 13 and row[0] == "E", f"invalid event: {lines[cursor]}")
                events.append(dict(zip(EVENT_FIELDS, map(int, row[1:]))))
                cursor += 1
            require(cursor < len(lines), "missing Z at end of P batch")
            responses.append((tag, events))
        else:
            require(cursor < len(lines), f"missing response to {command}")
            row = lines[cursor].split()
            require(len(row) == (3 if tag == "S" else 6) and row[0] == tag,
                    f"invalid response to {command}: {lines[cursor]}")
            values = list(map(int, row[1:]))
            require(values[0] == int(parts[1]), f"wrong response ID to {command}")
            responses.append((tag, values))
        cursor += 1
    require(cursor == len(lines), f"extra probe output: {lines[cursor:]}")
    return responses


def first_difference(expected, actual, path=""):
    """Expected dictionaries are explicit projections, lists compare full order/count."""
    if isinstance(expected, dict):
        for key, value in expected.items():
            if key not in actual:
                return {"field": f"{path}.{key}", "expected": value, "actual": "<missing>"}
            diff = first_difference(value, actual[key], f"{path}.{key}")
            if diff:
                return diff
    elif isinstance(expected, list):
        if len(expected) != len(actual):
            return {"field": path + ".length", "expected": len(expected), "actual": len(actual)}
        for i, (left, right) in enumerate(zip(expected, actual)):
            diff = first_difference(left, right, f"{path}[{i}]")
            if diff:
                return diff
    elif expected != actual:
        return {"field": path, "expected": expected, "actual": actual}
    return None


def projection(observed):
    events = []
    for event in observed["events"]:
        if event["port"] != "result":
            continue
        ordinal = event["ordinal"]
        events.append({**{key: event[key] for key in ("note", "raw", "subtype", "distance", "lane", "flag")},
                       "phase": CALLER_PHASE[event["caller_va"]],
                       "reported_stamp_us": -1 if ordinal == 0xffffffff else us(event["clock"]),
                       "reported_ordinal": -1 if ordinal == 0xffffffff else ordinal,
                       "segment": event["segment_at_call"]})
    return {"events": events, "states": observed["states"]}


def caller_plan(case):
    """Legal inputs only. Missing input records are recovered from oracle SOURCE,
    k02-c-original-probe.py main(), not inferred from new core output.
    """
    name = case["case"]
    pending = []
    if name == "candidate-skip-chain-middle":
        return {"id": name, "pending_only": True, "reason":
                "Injected orphan 0x22 has no predecessor/successor: not a valid IMD chain. "
                "Adding a head/tail changes active-list shape and note ordinals; no equivalent oracle."}
    if name in ("slide-move-delta--201", "slide-move-delta--200"):
        return {"id": name, "pending_only": True, "reason":
                "Original prebinds Slide then MOVEs at 799/800ms; earliest legal binding is >800ms. "
                "Cannot retreat global input/Stage clocks or weaken core interface for this fixture."}

    spec = dict(case.get("input", {}))
    if name.startswith("hold-move-lane1-segment-"):
        spec = {"notes": [[2, 1000, 500, 0, 0]], "op": "move",
                "segment": int(name.rsplit("-", 1)[1]), "lane": 1, "matched": 0}
    elif name.startswith("slide-move-delta-"):
        spec = {"notes": [[1, 1000, 1, 0, 0]], "op": "move", "matched": 0,
                "clock": 1000 + int(name[len("slide-move-delta-"):]), "lane": 1}
    elif name.startswith("slide-wrong-destination-"):
        spec = {"notes": [[1, 1000, 1, 0, 0]], "op": "move", "matched": 0,
                "lane": int(name[len("slide-wrong-destination-"):])}
    notes, op = spec["notes"], spec["op"]
    clock, offset = spec.get("clock", 1000), spec.get("offset", 0)
    commands, checks, checkpoint_sources = [], [], []

    def checkpoint(observed, states=True, contact_segment=False):
        expected = projection(observed)
        commands.append("P")
        if states:
            commands.extend(f"S {i}" for i in range(len(notes)))
        else:
            del expected["states"]
        if contact_segment:
            commands.append("C 1")
            expected["contact_segment"] = observed["segment"]
        checks.append(expected)
        checkpoint_sources.append("original observed result/state projection")

    if op == "late":
        commands.append(f"A {us(clock)}")
        checkpoint(case["observed"])
        if name == "late-chain-head-middle-tail":
            pending.append("Synthetic chain active-list shape and trace-only chain_visibility; full chain propagation unproven.")
    elif "matched" not in spec:
        stamp = spec.get("input_clock", 1000)
        commands.append(f"I 0 1 0 {us(stamp)}")
        if name == "two-pending-same-tick":
            commands.append(f"I 0 2 0 {us(stamp)}")
        commands.append(f"A {us(max(clock, stamp))}")
        checkpoint(case["observed"])
        if stamp > clock:
            pending.append("Original injects a future pending timestamp; legal frame moved to timestamp. Only result/state projection compared.")
        if name.startswith("candidate-"):
            pending.append("IMD source order reproduces injected list for this scan only; real activation-list construction is unproven.")
    else:
        # Bind a Hold strictly before its first due time, avoiding a head report.
        # Slide has no head judgement; bind at 801ms to allow early legal MOVE.
        bind = 1000 + offset - 1 if notes[0][0] == 2 else 801
        commands.extend([f"I 0 1 0 {us(bind)}", f"A {us(bind)}", "P", "S 0", "C 1"])
        # Prefix assertions come from the original injected input (state0,
        # matched0, segment0), not an observed production-core output. The
        # prefix itself is a host-contract precondition to the differential.
        checks.append({"events": [], "states": [0], "contact_segment": 0,
                       "contact_matched": 0})
        checkpoint_sources.append("host-contract prefix reconstructing original injected input; not an original observed prefix")
        if op == "update":
            repeats = case.get("repeated_same_clock", [case["observed"]])
            for i, observed in enumerate(repeats):
                commands.append(f"A {us(clock)}")
                cleanup = i == 5 and name == "hold-far-advance-one-step"
                # Original ACK is trace-only: final state0/matched are stale
                # beyond that frontier. Compare empty sixth batch and index5.
                checkpoint(observed, states=not cleanup, contact_segment=True)
            if len(repeats) > 1:
                pending.append("Sixth frame original ACK/link bodies not executed: final note state/working removal excluded, segment and empty result batch compared.")
        else:
            segment = spec.get("segment", 0)
            for i in range(segment):
                commands.append(f"A {us(1000 + offset + i * 125)}")
            if segment:
                # Setup reports have no separate original receipt at these
                # clocks. Drain without turning them into a fabricated oracle.
                commands.append("P")
                checks.append(None)
                checkpoint_sources.append("unverified setup events; recorded only")
                pending.append("Injected segment rebuilt with legal quarter125 frames; setup events are recorded, not original-verified. Original clock1000 with advanced segment remains unproven.")
            stamp = max(clock, 1000 + offset + (segment - 1) * 125 if segment else bind)
            commands.append(f"I {2 if op == 'up' else 1} 1 {spec.get('lane', 0)} {us(stamp)}")
            checkpoint(case["observed"], contact_segment=op != "up")
            if op == "up":
                pending.append("Original stops before pending-remove; post-UP C identity cannot be compared.")

    return {"id": name, "notes": notes, "offset_us": us(offset), "commands": commands,
            "checks": checks, "pending_dimensions": pending,
            "checkpoint_sources": checkpoint_sources,
            "equivalence": "partial" if pending else "direct"}


def compare_checkpoints(responses, checks):
    actual = []
    for tag, value in responses:
        if tag == "P":
            actual.append({"events": value, "states": []})
        elif tag == "S":
            require(value[0] == len(actual[-1]["states"]), "nonsequential state response")
            actual[-1]["states"].append(value[1])
        else:
            actual[-1].update(contact_matched=value[1], contact_working=value[2],
                              contact_segment=value[3], contact_lane=value[4])
    require(len(actual) == len(checks), "wrong checkpoint count")
    differences = []
    for i, (expected, observed) in enumerate(zip(checks, actual)):
        if expected is not None:
            diff = first_difference(expected, observed, f"checkpoint[{i}]")
            if diff:
                differences.append(diff)
    return actual, differences


def host_plans():
    # Hand-written public lifecycle contracts, explicitly NOT original oracles.
    notes = [[1, 1000, 1, 0, 2], [1, 1000, 1, 0, 2]]
    return [
        {"id": "host-cancel-all", "commands": ["I 0 1 0 900000", "I 0 2 0 900000",
         "A 900000", "I 3 0 -1 900000", "P", "S 0", "S 1", "C 1", "P", "C 2"],
         "checks": [{"events": [], "states": [1, 1], "contact_matched": -1,
                     "contact_working": -1, "contact_lane": -1},
                    {"events": [], "contact_matched": -1,
                     "contact_working": -1, "contact_lane": -1}]},
        {"id": "host-multifinger-same-lane-independent", "commands": [
         "I 0 1 0 900000", "I 0 2 0 900000", "A 900000", "P", "S 0", "S 1", "C 2",
         "I 2 1 0 950000", "P", "S 0", "S 1", "C 2", "P", "C 1"],
         "checks": [{"events": [], "states": [0, 0], "contact_matched": 1,
                     "contact_working": 1, "contact_lane": 0},
                    {"events": [{"note": 0, "phase": 4, "contact": 1}],
                     "states": [1, 0], "contact_matched": 1, "contact_working": 1,
                     "contact_lane": 0},
                    {"events": [], "contact_matched": -1,
                     "contact_working": -1, "contact_lane": -1}]},
        {"id": "host-same-id-down-move-up", "commands": [
         "I 0 7 0 900000", "A 900000", "I 1 7 1 1000000", "P", "S 0", "C 7",
         "I 2 7 1 1000000", "P", "S 0", "C 7"],
         "checks": [{"events": [{"note": 0, "phase": 2, "raw": 0, "subtype": 0,
                                  "distance": 0, "contact": 7, "stage_us": 1000000}],
                     "states": [3], "contact_working": -1, "contact_lane": 1},
                    {"events": [], "states": [3], "contact_matched": -1,
                     "contact_working": -1, "contact_lane": -1}]},
    ], notes


def run_plan(probe, directory, plan, keys):
    data = synthetic_imd(plan["notes"])
    path = directory / f"{plan['id']}-{keys}k.imd"
    path.write_bytes(data)
    command = [str(probe), str(path), str(keys), str(plan["offset_us"])]
    result = {"id": plan["id"], "keys": keys, "equivalence": plan["equivalence"],
              "pending_dimensions": plan["pending_dimensions"], "command": command,
              "imd_sha256": digest(data), "imd_hex": data.hex(),
              "stdin": "\n".join(plan["commands"]) + "\n", "expected": plan["checks"],
              "checkpoint_sources": plan["checkpoint_sources"]}
    try:
        lines, stderr = invoke(command, result["stdin"])
        result.update(stdout=lines, stderr=stderr)
        responses = parse_session(lines, plan["commands"])
        actual, differences = compare_checkpoints(responses, plan["checks"])
        result.update(actual=actual, differences=differences, passed=not differences)
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        result.update(passed=False, error=str(error))
    print(f"{'PASS' if result['passed'] else 'FAIL'} {plan['equivalence']} {plan['id']} {keys}K")
    if not result["passed"]:
        print(json.dumps({k: result[k] for k in ("id", "differences", "error") if k in result}))
    return result


def accept(probe, reference):
    sources, scalars, callers = read_reference(reference)
    receipt = {"schema": "k02-c-judgement-acceptance-v1", "probe": str(probe),
               "probe_sha256": digest(probe.read_bytes()), "sources": sources,
               "scope": "host original-result/state projections; not full original/device acceptance",
               "pending_dimensions": COMMON_PENDING, "scalar": [], "direct_comparisons": [],
               "pending_only": [], "host_contracts": []}
    # One host process at a time, below parallel=2.
    stdin = "".join(f"{us(c['tick_ms'])} {us(c['observed_ms'])}\n" for c in scalars)
    try:
        lines, stderr = invoke([str(probe), "windows"], stdin)
        require(len(lines) == 105, f"scalar expected105 lines, got{len(lines)}")
        for i, (case, line) in enumerate(zip(scalars, lines)):
            require(len(line.split()) == 2, f"invalid scalar row: {line}")
            actual = list(map(int, line.split()))
            expected = [case["actual_primary_grade"], case["actual_distance"]]
            receipt["scalar"].append({"id": i, "note_us": us(case["tick_ms"]),
                "observed_us": us(case["observed_ms"]), "expected": expected,
                "actual": actual, "passed": actual == expected})
        receipt["scalar_stderr"] = stderr
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        receipt["scalar_error"] = str(error)
    plans = [caller_plan(case) for case in callers]
    receipt["pending_only"] = [p for p in plans if p.get("pending_only")]
    receipt["caller_coverage"] = [
        {"id": p["id"], "equivalence": "pending_only" if p.get("pending_only") else p["equivalence"],
         "pending_dimensions": [p["reason"]] if p.get("pending_only") else p["pending_dimensions"]}
        for p in plans]
    work = REPO / "work"
    work.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="k02-c-diff-", dir=work) as temporary:
        directory = Path(temporary).resolve()
        require(directory.is_relative_to(work.resolve()), "temporary directory outside work")
        for plan in plans:
            if not plan.get("pending_only"):
                for keys in (4, 5, 6):
                    receipt["direct_comparisons"].append(run_plan(probe, directory, plan, keys))
        hosts, notes = host_plans()
        for host in hosts:
            plan = {**host, "notes": notes, "offset_us": 0, "equivalence": "host_contract",
                    "checkpoint_sources": ["host lifecycle contract; no original oracle"] * len(host["checks"]),
                    "pending_dimensions": ["No original execution evidence for this lifecycle contract."]}
            for keys in (4, 5, 6):
                receipt["host_contracts"].append(run_plan(probe, directory, plan, keys))
    scalar_passed = sum(r["passed"] for r in receipt["scalar"])
    all_runs = receipt["direct_comparisons"] + receipt["host_contracts"]
    receipt.update(passed=scalar_passed == 105 and "scalar_error" not in receipt
                   and all(r["passed"] for r in all_runs), full_original_acceptance=False,
                   scalar_passed=scalar_passed, scalar_total=105, caller_total=39,
                   caller_compared=len(plans) - len(receipt["pending_only"]),
                   caller_direct=sum(p.get("equivalence") == "direct" for p in plans),
                   caller_partial=sum(p.get("equivalence") == "partial" for p in plans),
                   caller_pending_only=len(receipt["pending_only"]))
    receipt["status"] = "PASS_COMPARED_PROJECTIONS_WITH_PENDING" if receipt["passed"] else "FAIL"
    print(f"SUMMARY {receipt['status']}: scalar {scalar_passed}/105; "
          f"caller {receipt['caller_compared']}/39 compared x4/5/6K; "
          f"direct {receipt['caller_direct']}, partial {receipt['caller_partial']}; "
          f"pending-only {receipt['caller_pending_only']}; "
          f"host {sum(r['passed'] for r in receipt['host_contracts'])}/9")
    for case in receipt["pending_only"]:
        print(f"PENDING {case['id']}: {case['reason']}")
    for case in receipt["caller_coverage"]:
        if case["equivalence"] == "partial":
            print(f"PARTIAL {case['id']}: {'; '.join(case['pending_dimensions'])}")
    if "scalar_error" in receipt:
        print("FAIL scalar: " + receipt["scalar_error"])
    for result in receipt["scalar"]:
        if not result["passed"]:
            print("FAIL scalar: " + json.dumps(result))
    return receipt


def self_test(reference):
    _, scalars, callers = read_reference(reference)
    plans = [caller_plan(c) for c in callers]
    require(sum(bool(p.get("pending_only")) for p in plans) == 3, "deferred case inventory differs")
    for plan in plans:
        if plan.get("pending_only"):
            continue
        require(len(plan["checks"]) == len(plan["checkpoint_sources"]), "missing checkpoint evidence label")
        last_a = last_i = None
        for command in plan["commands"]:
            parts = command.split()
            if parts[0] == "A":
                value = int(parts[1])
                require(last_a is None or value >= last_a, f"Stage retreat: {plan['id']}")
                last_a = value
            elif parts[0] == "I":
                value = int(parts[4])
                require(last_i is None or value >= last_i, f"input retreat: {plan['id']}")
                last_i = value
        data = synthetic_imd(plan["notes"])
        require(struct.unpack_from("<Id", data, 8) == (0, 120.0), "first tempo differs")
        require(struct.unpack_from("<Id", data, 20)[0] > max(n[1] for n in plan["notes"]),
                "missing later tempo row for quarter125")
    row = "E 0 0 1 1 34 0 0 -1000 7 -1000 0 0"
    parsed = parse_session([row, "Z", "Z", "S 0 1", "C 7 0 -1 0 0"],
                           ["P", "P", "S 0", "C 7"])
    require(parsed[0][1][0]["reported_stamp_us"] == -1000 and parsed[1][1] == [],
            "signed time or empty batch lost")
    for bad in ([row], [row, "Z", "extra"], ["Z", "Z"], ["E 0", "Z"]):
        try:
            parse_session(bad, ["P"])
        except ValueError:
            pass
        else:
            raise ValueError("malformed output accepted")
    require(first_difference([{"raw": 0}], [{"raw": 1}])["field"] == "[0].raw",
            "field-level difference lost")
    require(first_difference([], [{}])["field"] == ".length", "extra event accepted")
    require(us(-0.0005) == 0 and us(0.0015) == 2, "round semantics changed")
    require(len(scalars) == 105, "scalar inventory differs")
    print("SELF-TEST PASS: 105 scalar / 39 caller inventory; 36 legal plans, 3 deferred; "
          "monotonic clocks, quarter125 IMD, strict protocol, signed time, round, differences")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--probe", type=Path, help="precompiled C++ host executable")
    parser.add_argument("--reference", type=Path, default=REPO / "reference/k02-a",
                        help="original receipts directory (default inferred from repo)")
    parser.add_argument("--receipt", type=Path, help="optional JSON report; overwritten")
    parser.add_argument("--self-test", action="store_true", help="in-memory driver checks; no probe/files")
    args = parser.parse_args()
    if args.self_test:
        if args.probe or args.receipt:
            parser.error("--self-test cannot combine with --probe or --receipt")
        self_test(args.reference.resolve())
        return 0
    if args.probe is None:
        parser.error("--probe is required unless --self-test is used")
    if args.receipt:
        target = args.receipt.resolve()
        protected = [Path(__file__).resolve(), args.probe.resolve()]
        protected.extend((args.reference / name).resolve() for name in
                         ("original-window-probe-receipt.json", "k02-c-original-probe-receipt.json"))
        require(target not in protected, "receipt must not overwrite driver, probe or original oracle")
    try:
        receipt = accept(args.probe.resolve(), args.reference.resolve())
    except (OSError, ValueError, KeyError, TypeError, struct.error) as error:
        receipt = {"schema": "k02-c-judgement-acceptance-v1", "passed": False, "error": str(error)}
        print(f"FAIL: {error}", file=sys.stderr)
    if args.receipt:
        args.receipt.write_text(json.dumps(receipt, indent=2, ensure_ascii=True) + "\n", encoding="utf-8")
    return 0 if receipt["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
