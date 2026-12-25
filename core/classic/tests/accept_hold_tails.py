"""Compare real TNT 6K tail boundaries at explicit, shared Stage clocks."""

import argparse
import importlib.util
import json
from pathlib import Path
import struct
import subprocess
import sys
import zipfile


REPO = Path(__file__).resolve().parents[3]
REFERENCE = REPO / "reference/k02-a"
sys.path.insert(0, str(REFERENCE))
from inspect_static import APK, APK_SHA, ENGINE_SHA, require, sha


def load_original():
    spec = importlib.util.spec_from_file_location("original_c", REFERENCE / "k02-c-original-probe.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    require(sha(APK.read_bytes()) == APK_SHA, "original APK changed")
    with zipfile.ZipFile(APK) as package:
        engine = package.read("lib/armeabi/libRMEngine.so")
    require(sha(engine) == ENGINE_SHA, "original engine changed")
    return module, engine


def load_chart():
    index = json.loads((REFERENCE / "fixture-index.json").read_text(encoding="utf-8"))
    fixture = next(row for row in index["fixtures"] if row["id"] == "tnt-6ez")
    path = Path(fixture["imd"]["path"])
    data = path.read_bytes()
    digest = fixture["imd"]["sha256"]
    require(sha(data) == digest, "original chart changed")
    count, = struct.unpack_from("<I", data, 4)
    tempos = [struct.unpack_from("<Id", data, 8 + i * 12) for i in range(count)]
    first_note = 14 + count * 12

    def note(i):
        flag, tick, lane, param = struct.unpack_from("<HIBi", data, first_note + i * 11)
        return flag, tick, param, lane

    return path, digest, tempos, note


def quarter(tempos, note_tick):
    # Original 0x25FB88 scans to the first strictly later source row.
    return next(int((60000 / earlier[1]) * 0.25) for earlier, later in zip(tempos, tempos[1:])
                if later[0] > note_tick)


def oracle(original, engine, rows, q, due, advance_first):
    lane = rows[-1][3]
    clock = due if advance_first else due - 1
    case = original.Probe(engine, rows, clock=clock, matched=0, segment=8, quarter=q, lane=lane)
    case.w(original.S + 0xCC, 6)
    if len(rows) > 1:
        case.w(original.P + 24, original.L + 2 * 64 + 8)
    advance = case.run()["events"]
    case.events = []
    # The original UP reads segment progress left by the last Update.
    case.w(original.S + 0x30, due)
    up = case.run("up")["events"]
    return {"last_live_advance_ms": clock, "advance": advance, "up": up}


def host(probe, chart, raw_notes, q, due, advance_first):
    lane = raw_notes[-1][3]
    head = raw_notes[0]
    commands = [f"A {(head[1] - 1) * 1000}", f"I 0 0 {head[3]} {head[1] * 1000}"]
    commands.extend(f"A {tick * 1000}" for tick in range(head[1], min(due, head[1] + head[2] + 1), q))
    if len(raw_notes) > 1:
        bend = raw_notes[1]
        commands.extend([f"I 1 0 {lane} {bend[1] * 1000}", f"A {bend[1] * 1000}"])
        commands.extend(f"A {tick * 1000}" for tick in range(bend[1] + 1, due, q))
    commands.extend([f"A {(due - 1) * 1000}", "P"])
    up = f"I 2 0 {lane} {due * 1000}"
    advance = f"A {due * 1000}"
    commands.extend([advance, up, "P"] if advance_first else [up, advance, "P"])
    output = subprocess.run([str(probe), str(chart), "6", "0"],
                            input="\n".join(commands) + "\n", check=True, capture_output=True, text=True, timeout=15)
    batches = [[], []]
    batch = 0
    for line in output.stdout.splitlines():
        if line == "Z":
            batch += 1
        if line.startswith("E "):
            batches[batch].append(tuple(map(int, line.split()[1:])))
    require(batch == 2, "native outputs lack event batch boundaries")
    return batches


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    args = parser.parse_args()
    module, engine = load_original()
    chart, sha256, tempos, note = load_chart()
    report = {"apk_sha256": APK_SHA, "engine_sha256": ENGINE_SHA, "chart_sha256": sha256, "cases": []}
    for ids in [(45,), (28, 29, 30)]:
        notes = [note(index) for index in ids]
        target = ids[-1]
        tick, duration = notes[-1][1:3]
        q = quarter(tempos, tick)
        require(q == quarter(tempos, notes[0][1]) == 98 and duration // q == 8, "TNT tempo or tail changed")
        due = tick + duration // q * q
        for advance_first in (False, True):
            original_rows = [(*row, 1 if i == 1 else 0) for i, row in enumerate(notes)]
            observed = oracle(module, engine, original_rows, q, due, advance_first)
            expected = [(e["raw"], e["subtype"], e["segment_at_call"]) for e in observed["advance"] + observed["up"]
                        if e["port"] == "result"]
            before, changed = host(args.probe.resolve(), chart, notes, q, due, advance_first)
            initial = [e[11] for e in before if e[0] == target and e[1] == 1]
            actual = [(e[2], e[3], e[11]) for e in changed if e[0] == target]
            require(initial == list(range(8)), f"{target}: prior native segment count differs: {initial}")
            require(actual == expected == ([(0, 0, 8)] if advance_first else []),
                    f"{target}: boundary differs: native {actual}, original {expected}")
            report["cases"].append({"ids": ids, "due_stage_ms": due, "quarter_ms": q,
                                    "advance_before_up": advance_first, "original": observed, "native": actual})
    report["status"] = "PASS_6K_ORIGINAL_HOLD_TAIL_ORDER"
    args.receipt.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(report["status"], len(report["cases"]))


if __name__ == "__main__":
    main()
