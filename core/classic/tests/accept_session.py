"""Compare the Classic C session and terminal rules against pinned 1.8.4 evidence."""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from accept_judgement import synthetic_imd
from accept_round_rules import compare, read, verify_source
from replay_note import FRAME_US, replay_commands


ROOT = Path(__file__).resolve().parents[3]
FIELDS = (
    "round_id", "generation", "chart_us", "keys", "role", "outcome", "eligible",
    "score", "maximum", "quota", "max_combo", "p0", "p1", "p2", "p3", "great", "miss",
    "accuracy_word", "quality", "rating", "ending", "events",
)


def probe_rows(probe, args, lines=()):
    result = subprocess.run([str(probe), *map(str, args)], input="".join(f"{row}\n" for row in lines),
                            capture_output=True, text=True, timeout=25)
    if result.returncode:
        raise RuntimeError(f"{args}: {result.stderr.strip()}")
    return [tuple(map(int, line.split())) for line in result.stdout.splitlines()]


def verify_result_rules(probe, evidence):
    verify_source(evidence, "engine_sha256")
    rating, summary = [], []
    for case in evidence["cases"]:
        args, out = case["inputs"], case["outputs"]
        if "tier" in out:
            words = (args["score_word"], args["maximum_word"]) if "score_word" in args else (
                args["numerator_word"], args["denominator_word"])
            rating.append((" ".join(map(str, words)), (out["tier"],)))
        if args.get("tap_quota") and "grades" in args:
            grades = Counter(args["grades"])
            fields = [args["tap_quota"], len(args["grades"]), *(grades[i] for i in range(6))]
            summary.append((" ".join(map(str, fields)), (out["accuracy_word"], out["quality"])))

    for mode, rows in (("rating", rating), ("summary", summary)):
        compare(mode, probe_rows(probe, [mode], (line for line, _ in rows)), [expected for _, expected in rows])
    return {"score_tiers": len(rating), "summary_accuracy_and_quality": len(summary)}


def verify_final_note_end(probe, evidence, temporary):
    verify_source(evidence, "elf_sha256")
    path = temporary / "original-final-note-end.imd"
    matched = []
    outside = {
        "linked_head_middle_tail": "original seed uses a chained Tap rejected by the IMD reader",
        "single_linked_hold": "original seed has a link to a missing successor",
        "tap_tick_overflow": "original seed exercises signed 32-bit overflow outside the Stage domain",
    }
    for case in evidence["final_note_cases"]:
        if case["name"] in outside:
            continue
        path.write_bytes(synthetic_imd([(flag, ms, param, 0, 2) for flag, ms, param in case["notes"]]))
        compare(case["name"], probe_rows(probe, ["end", path, 4, 0]),
                [(case["finalNoteEnd_signed"] * 1000,)])
        matched.append(case["name"])
    return {"matched": matched, "outside_playable_chart_domain": outside}


def through_duration(lines, duration):
    for line in lines:
        if line.startswith("A "):
            stamp = int(line[2:])
            if stamp < 0:
                continue
            if stamp >= duration:
                yield f"A {duration}"
                return
        yield line
    raise ValueError("missing duration boundary")


def paired_chain(duration):
    # These stamps are chart time. The last UP precedes Update at the very same stamp.
    edges = (
        (23684000, 0, 0, 0), (24275000, 1, 0, 1), (24705000, 2, 0, 1),
        (24868000, 0, 5, 5), (25263000, 1, 5, 4), (26047000, 2, 5, 4),
    )
    clock = 0
    for stamp, action, contact, lane in edges:
        while clock < stamp:
            yield f"A {clock}"
            clock += FRAME_US
        yield f"I {action} {contact} {lane} {stamp}"
        yield f"A {stamp}"
    yield from (f"A {at}" for at in range(clock, duration, FRAME_US))
    yield f"A {duration}"


def chart_path(fixture):
    path = Path(fixture["imd"]["path"])
    compare(f"{fixture['id']} SHA-256", hashlib.sha256(path.read_bytes()).hexdigest(), fixture["imd"]["sha256"])
    return path


def round_result(probe, path, keys, role, commands):
    values, = probe_rows(probe, ["round", path, keys, role], commands)
    compare("C result field count", len(values), len(FIELDS))
    result = dict(zip(FIELDS, values))
    compare("C result identity and eligibility",
            [result[k] for k in ("round_id", "generation", "keys", "role", "outcome", "eligible")],
            [1, 1, keys, role, 0, 1])
    return result


def verify_rounds(probe, source):
    fixtures = {row["id"]: row for row in read(source / "fixture-index.json")["fixtures"]}
    runs = {row["capture"]: row for row in read(source / "note-results.json")["runs"]}
    results = {}
    for name in ("target-zero", "pure-open", "tnt-chain-paired"):
        run = runs[name]
        fixture = fixtures[run["id"]]
        compare(name + " device chart revision", run["chart_sha256"], fixture["imd"]["sha256"])
        record, ui = run["record"], run["result_ui"]
        duration = fixture["structure"]["duration_ms"] * 1000
        if name == "tnt-chain-paired":
            commands = paired_chain(duration)
            clock = "controlled chart-time replay; UP before same-time Update at 26,047 ms"
        else:
            commands = through_duration(replay_commands(fixture, run), duration)
            clock = "captured touch uptime relative to audio service resume; 8,333 us Update steps"
        result = round_result(probe, chart_path(fixture), record["keys"], record["role_id"], commands)
        actual = {**result, "perfect": sum(result[f"p{i}"] for i in range(4))}
        expected = {"chart_us": duration, "score": record["score"], "maximum": ui["max_score"],
                    "quota": ui["reference_keys"], "rating": {"D": 1}[ui["rating"]],
                    **{k: ui[k] for k in ("max_combo", "perfect", "great", "miss")}}
        compare(name, {k: actual[k] for k in expected}, expected)
        results[name] = {"clock": clock, "observed_on_original_device": expected, "new_host": result}

    fixture = fixtures["faraway-4ez"]
    path = chart_path(fixture)
    (final_note_end,), = probe_rows(probe, ["end", path, 4, 1017])
    duration = fixture["structure"]["duration_ms"] * 1000
    end = max(duration, final_note_end)
    commands = [*(f"A {stamp}" for stamp in range(0, end, FRAME_US)), f"A {end}", "F"]
    faraway = round_result(probe, path, 4, 1017, commands)
    expected = {"chart_us": end, "score": 3928260, "maximum": 3928260, "quota": 6585, "max_combo": 6585,
                "p0": 6585, "great": 0, "miss": 0, "accuracy_word": 1065353216, "quality": 0,
                "rating": 7, "ending": 2}
    compare("Faraway full combo", {k: faraway[k] for k in expected}, expected)
    results["faraway-1017"] = {"clock": "host only with explicit full-combo acknowledgement", "new_host": faraway}
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    args = parser.parse_args()
    probe, source = args.probe.resolve(), ROOT / "reference/k02-e"
    rules = verify_result_rules(probe, read(source / "result-receipt.json"))
    with TemporaryDirectory() as folder:
        final = verify_final_note_end(probe, read(source / "stage-receipt.json"), Path(folder))
    rounds = verify_rounds(probe, ROOT / "reference/k02-a")
    report = {"status": "PASS_K02_E_SESSION", "result_rules": rules, "final_note_end": final, "rounds": rounds}
    args.receipt.parent.mkdir(parents=True, exist_ok=True)
    args.receipt.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{report['status']} rating={rules['score_tiers']} summary={rules['summary_accuracy_and_quality']} "
          f"final_note_end={len(final['matched'])} complete_rounds={len(rounds)}")


if __name__ == "__main__":
    main()
