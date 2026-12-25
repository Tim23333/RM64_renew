"""Replay the original Note capture's accepted contact events through the C++ bank."""

import argparse
import json
from pathlib import Path
import subprocess


CASES = {
    "dual-cat-zero": ((), (), 0),
    "dual-cat-full": ((7, 17), (7, 17), 6),
    "dual-cat-full-repeat": ((7, 17), (7, 17), 6),
    "dual-cat-early": ((7, 17), (7, 17), 3),
    "dual-cat-early-lower": ((7, 17), (17, 7), 3),
    "dual-cat-static": ((7, 17), (7, 17), 0),
    "dual-cat-swap-order": ((17, 7), (7, 17), 6),
    "dual-cat-delay-160": ((7, 17), (7, 17), 0),
    "dual-cat-delay-320": ((7, 17), (7, 17), 0),
}


def verify(binary, evidence, case, expected):
    path = evidence / case / "injection.jsonl"
    events = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
    if any(not event["accepted"] for event in events):
        raise ValueError(f"{path}: the injector rejected an event")
    if [(event["action"], event["finger"]) for event in events[:2]] != [("down", 0), ("up", 0)]:
        raise ValueError(f"{path}: missing item-confirm inputs")
    origin_ms = events[0]["event_uptime_ms"]
    play = events[2:]
    rows = []
    down_order = []
    up_order = []
    expected_steps = []
    live = []
    move_count = 0
    for i, event in enumerate(play, start=1):
        action = event["action"]
        contact = event["finger"]
        t_us = (event["event_uptime_ms"] - origin_ms) * 1000
        rows.append(f"{action} {contact} {t_us} {event['x']} {event['y']} {event['pointer_count']}")
        if action == "down":
            live.append(contact)
            down_order.append(contact)
        elif action == "up":
            live.remove(contact)
            up_order.append(contact)
        else:
            move_count += 1
        expected_steps.append(" ".join(map(str, [i, contact, *live])))
    if (tuple(down_order), tuple(up_order), move_count) != expected:
        raise ValueError(f"{path}: input differs from the named capture")

    result = subprocess.run(
        [str(binary), "--replay"], input="\n".join(rows), text=True,
        capture_output=True, check=True,
    ).stdout.splitlines()
    peak = len(expected[0])
    if result != [*expected_steps, f"PASS_PAPA_CONTACTS {len(play)} {peak}"]:
        raise ValueError(f"{path}: input order or membership diverged")
    print(f"{case}: events={len(play)} moves={move_count} peak={peak}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("evidence", type=Path)
    args = parser.parse_args()
    for case, expected in CASES.items():
        verify(args.binary.resolve(), args.evidence, case, expected)
    print(f"PASS_PAPA_NOTE_184_CONTACT_CAPTURE cases={len(CASES)}")


if __name__ == "__main__":
    main()
