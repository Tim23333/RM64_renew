"""Compare fixed-head Hold host output with observed 1.8.4 HUD values.

The host uses explicit stage-clock test vectors. Captured wall time is not
treated as the original internal judgement clock.
"""

import argparse
from collections import defaultdict
import csv
import io
import json
from pathlib import Path
import subprocess


GRADES = {"AMAZING": "0", "PERFECT": "1", "GREAT": "2", "MISS": "3"}


def read_tsv(path):
    with path.open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream, delimiter="\t"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("evidence", type=Path)
    args = parser.parse_args()
    root = args.evidence.resolve()
    proc = subprocess.run(
        [str(args.binary.resolve()), "--hold-score-trace", str(root / "normal-184.mde")],
        check=True, capture_output=True, text=True,
    )
    (root / "host-hold-score-trace.tsv").write_text(proc.stdout, encoding="utf-8")
    host = defaultdict(list)
    for event in csv.DictReader(io.StringIO(proc.stdout), delimiter="\t"):
        host[event["case"]].append(event)

    def label(case, note, grade, combo):
        row = by_combo[case][str(combo)]
        if row["note"] != str(note) or row["grade"] != GRADES[grade]:
            raise ValueError(f"{case} combo {combo}: {row['note']}/{row['grade']} != {note}/{grade}")

    by_combo = {case: {event["combo"]: event for event in rows} for case, rows in host.items()}
    labels = read_tsv(root / "dual-paired-judge-feedback.tsv")
    for row in labels:
        for note, side in enumerate(("upper", "lower")):
            label(row["case"], note, row[f"{side}_grade_display"], row[f"{side}_combo_display"])

    observations = read_tsv(root / "dual-hold-hud-timeline.tsv")
    visible = defaultdict(list)
    for row in observations:
        visible[row["case"]].append(row["hud_score"])
    for case, scores in visible.items():
        source = "dual-cat-static" if case in ("dual-cat-full", "dual-cat-full-repeat") else case
        # A video frame can skip submissions, including the middle of a pair.
        emitted = ["0", *(row["score"] for row in host[source])]
        cursor = 0
        for value in scores:
            cursor = emitted.index(value, cursor) + 1
        if scores[-1] != emitted[-1]:
            raise ValueError(f"{case}: host and capture finishes differ")

    protection = read_tsv(root / "dual-hold-compensation-observations.tsv")
    for row in protection:
        case = row["case"]
        for note, side in enumerate(("upper", "lower")):
            label(case, note, row[f"{side}_grade"], row[f"{side}_combo"])
        changed = [e for e in host[case] if e["protection"] != e["protection_before"]]
        if (changed[0]["score_before"], changed[-1]["score"], changed[0]["protection_before"],
                changed[-1]["protection"]) != (row["score_before"], row["score_after"],
                                                row["recovery_count_before"], row["recovery_count_after"]):
            raise ValueError(f"{case}: recovery score or count differs")

    early_delay = json.loads((root / "dual-cat-delay-160/late-160-receipt.json").read_text(encoding="utf-8"))
    delay_host = host["dual-cat-delay-160"]
    for note, side in enumerate(("upper", "lower")):
        result = early_delay["tail_visible_grades"][side]
        label("dual-cat-delay-160", note, result["grade"], result["combo"])
    if (int(delay_host[-1]["score"]), int(delay_host[-1]["protection"])) != (
            early_delay["tail_visible_score"], early_delay["tail_visible_miss_corrections_remaining"]):
        raise ValueError("160 ms control: tail differs")

    late_delay = json.loads((root / "dual-cat-delay-320/late-320-receipt.json").read_text(encoding="utf-8"))
    late_host = host["dual-cat-delay-320"]
    for frame in late_delay["frames"].values():
        score = str(frame["score"])
        matching = next(row for row in late_host if row["score"] == score)
        remaining = frame["miss_corrections_remaining"]
        if remaining is not None and int(matching["protection"]) != remaining:
            raise ValueError(f"320 ms control: protection differs at score {score}")
    label("dual-cat-delay-320", 1, "GREAT", 5)

    print(f"PASS_PAPA_184_CAPTURE_SCORES hud_samples={len(observations)} pair_labels={2*len(labels)} "
          f"protection_cases={len(protection)} late_controls=2")


if __name__ == "__main__":
    main()
