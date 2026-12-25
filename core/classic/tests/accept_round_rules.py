"""Compare Classic roles, score and SuperTime with the pinned original receipts."""

import argparse
from collections import Counter
import hashlib
from itertools import groupby
import json
from pathlib import Path
import struct
import subprocess
import tempfile

from accept_judgement import synthetic_imd
from replay_note import replay_commands


ROOT = Path(__file__).resolve().parents[3]
APK_SHA = "b46d981d54fa2cd60dcb3a37b81dc98f3baeb5a5a3cc0300780d6b9794cce795"
ELF_SHA = "db89529fc2b7ce86c24fbf43373943df3a37ab249c2af092f8c32844d52adcbb"
STATE_FIELDS = (
    "quota", "maximum_score", "score", "combo", "max_combo", "life", "max_life",
    "p0", "p1", "p2", "p3", "great", "miss", "miss_to_great", "grade_protection",
    "hold_repairs", "st_target", "st_charge", "st_remaining_us", "st_starts", "st_protections",
)


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def compare(name, actual, expected):
    if actual != expected:
        raise ValueError(f"{name}: host {actual!r} differs from {expected!r}")


def run(probe, args, commands):
    result = subprocess.run([str(probe), *map(str, args)], input="\n".join(commands) + "\n",
                            check=True, capture_output=True, text=True, timeout=25)
    return result.stdout.splitlines()


def values(lines):
    return [list(map(int, line.split())) for line in lines]


def verify_source(oracle, elf_field):
    compare("original APK", oracle["apk_sha256"], APK_SHA)
    compare("original ELF", oracle[elf_field], ELF_SHA)


def compare_roles(probe, source):
    roles = read(source)
    verify_source(roles, "elf_sha256")
    matched = []
    pending = []
    fields = ("miss8", "all17_or_custom19", "repair10_or_custom20", "repair_mirror_or_prop16",
              "miss_changes", "great_changes")
    for case in roles["cases"]:
        name = case["case"]
        cases = case.get("sequence", [case])
        if "raw" not in cases[0] or name == "1002-last-generic-1":
            pending.append(name)
            continue
        inputs = [f"{row['raw']} {row['subtype']} {int(row['before']['timer'] > 0)} "
                  f"{int(row['repair_consumption_injected'])}" for row in cases]
        role = case["role"]
        seed = roles["cache_seeds"][str(role)]
        start = cases[0]["before"]
        used_misses = seed["miss8"] - start["miss8"]
        used_grades = seed["all17_or_custom19"] - start["all17_or_custom19"]
        preparation = ["5 0 0 0"] * used_misses + ["1 0 0 0"] * used_grades
        expected = []
        for row in cases:
            end = row["after_raw_report"]
            expected.append([row["adjusted"], *(end[key] for key in fields),
                             end["st_protects"] - row["before"]["st_protects"]])
            expected[-1][5] += used_misses
        actual = values(run(probe, ["role", role], preparation + inputs)[len(preparation):])
        compare(name, actual, expected)
        matched.append({"case": name, "steps": len(expected)})
    return {"cases": matched, "outside_projection": pending}


def compare_role_roster(probe, source):
    oracle = read(source)
    compare("roster APK identity", oracle["apkSha256"], APK_SHA)
    compare("roster ELF identity", oracle["members"]["lib/armeabi/libRMEngine.so"], ELF_SHA)
    compare("fixed roster IDs", [r["id"] for r in oracle["roles"]], list(range(1001, 1018)))
    comparisons = 0
    for role in oracle["roles"]:
        role_id = role["id"]
        dream = role_id == 1017
        props = {row["id"]: row["value"] for row in role["properties"]}
        if role_id == 1012:
            props = {1: role["ordinaryClassicNativeEffectiveP1"], **props}
        (profile,) = values(run(probe, ["role-profile", role_id], []))
        compare((role_id, "level"), profile[0], role["level"])
        compare((role_id, "properties"), dict(zip(profile[1::2], profile[2::2])), props)
        life = role["ordinaryClassicLifeSeed"]
        first, second = values(run(probe, ["score", role_id], ["5 0", "0 0"]))
        compare((role_id, "HP profile"), [first[4], first[6], second[5]],
                [life["maxLife"], life["missDamage"], life["hitHeal"]])
        quotas = {"miss8": props.get(8, 0), "all17_or_custom19": props.get(19 if dream else 17, 0),
                  "repair10_or_custom20": props.get(20 if dream else 10, 0),
                  "repair_mirror_or_prop16": props.get(20 if dream else 16, 0),
                  "miss_changes": 0, "great_changes": 0, "miss13": props.get(13, 0),
                  "great9": props.get(9, 0)}

        def verify(sequence, active):
            nonlocal comparisons
            inputs = [f"{raw} {raw} {int(active)} 0" for raw, _ in sequence]
            actual = values(run(probe, ["role-full", role_id], inputs))
            state = quotas.copy()
            expected = []
            for raw, result in sequence:
                for name, delta in result["deltas"].items():
                    if name in state:
                        state[name] += delta
                expected.append([result["adjusted"], *list(state.values())[:6],
                                 int(active and raw >= 0 and result["adjusted"] == 0),
                                 *list(state.values())[6:]])
            compare((role_id, "adjusted grades and quota sequence", inputs[:2]), actual, expected)
            comparisons += len(expected)

        for phase, samples in role["ordinaryClassicFreshJudgements"].items():
            for raw, result in samples.items():
                verify([(int(raw), result)], phase == "stActive")
        for raw, runs in role["ordinaryClassic73RepeatedRawJudgements"].items():
            verify([(int(raw), item["outcome"]) for item in runs for _ in range(item["from"], item["to"] + 1)], False)
    return {"roles": 17, "judgementComparisons": comparisons}


def compare_role_windows_and_hold(probe, source):
    oracle = read(source)
    report = {}
    for case in oracle["windows"]:
        if "primary_pairs" not in case:
            continue
        role = case["role"]
        for name, args in (("primary_pairs", ["role-windows", role]), ("secondary_pairs", ["windows"])):
            commands = []
            expected = []
            for lower, upper in case[name][:5]:
                lower, upper = int(lower), int(upper)
                for delta in (lower, lower + 1, upper, upper + 1):
                    raw = next((i for i, (lo, hi) in enumerate(case[name][:5]) if lo < delta <= hi),
                               -1 if delta < 0 else 5)
                    commands.append(f"1000000 {(1000 + delta) * 1000}")
                    expected.append([raw, abs(delta) if raw in range(5) else -1])
            compare((role, name), values(run(probe, args, commands)), expected)
        report[str(role)] = {"window_boundaries": 40}

    with tempfile.TemporaryDirectory(prefix="rule-hold-", dir=ROOT / "work") as directory:
        chart = Path(directory) / "hold.imd"
        chart.write_bytes(synthetic_imd([[2, 1000, 500, 0, 2]]))
        for role, expiry in ((1002, 1216000), (1017, 1390000)):
            expected = next(x for x in oracle["cases"] if x["case"] == f"{role}-native-late-hold-repair-None")
            rows = run(probe, [chart, 4, 0, role, 2], [f"A {expiry}", "D", "V"])
            event = next(x for x in rows if x.startswith("E ")).split()[1:]
            state = dict(zip(STATE_FIELDS, map(int, next(x for x in rows if x.startswith("V ")).split()[1:])))
            compare((role, "first original late-Hold result"), [int(event[2]), int(event[12])],
                    [expected["raw_r4"], expected["adjusted_r5"]])
            for native, host in (("miss8", "miss_to_great"), ("all17_or_custom19", "grade_protection"),
                                 ("repair10_or_custom20", "hold_repairs"), ("charge", "st_charge")):
                compare((role, native), state[host], expected["after"][native])
            report[str(role)]["native_late_hold_first_result"] = True
    return report


def compare_st(probe, oracle):
    cases = oracle["cases"]
    report = []

    def st(mode, quota, threshold, duration_ms, commands):
        return values(run(probe, ["st", mode, quota, threshold, duration_ms * 1000], commands))

    for row in cases:
        tag, item, expected = row["name"], row["inputs"], row["outputs"]
        if tag == "start-threshold":
            last = st(2, 103, 25, 10000, ["R 0 0"] * item["streak"] + ["M"])[-1]
            compare((tag, item), [last[6], last[2] // 1000, last[1], last[3]],
                    [expected["returned"], expected["timer"], expected["streak"], expected["starts"] - 2])
        elif tag == "start-duration":
            last = st(2, 100, 30, item["duration"], ["R 0 0"] * 100 + ["M"])[-1]
            compare((tag, item), [last[6], last[2] // 1000, last[1], last[3]],
                    [expected[0], expected[1], expected[2], expected[3] - 2])
        elif tag == "tick" and item["timer"] >= 0 and item["delta"] >= 0:
            last = st(2, 100, 30, item["timer"], ["R 0 0"] * 30 + ["M", f"A {item['delta'] * 1000}"])[-1]
            compare((tag, item), last[2] // 1000, expected[0])
        elif tag == "raw-report":
            last = st(2, 100, 30, 10000, ["R 0 0"] * item["streak"] + [f"R {item['raw']} 0"])[-1]
            compare((tag, item), last[1], expected)
        else:
            continue
        report.append({"case": tag, "inputs": item})

    commands = ["R 0 0"] * 24 + ["R 5 0", "R -1 0", "M", "R 3 0", "M", "R 0 1",
                              "A 9999000", "M", "A 1000"] + ["R 4 0"] * 25 + ["M"]
    rows = st(2, 103, 25, 10000, commands)
    compare("manual before threshold", rows[26], [25, 24, 0, 0, 0, 0, 0])
    compare("manual ready", rows[27], [25, 25, 0, 0, 0, 1, 0])
    compare("manual start", rows[28], [25, 0, 10000000, 1, 0, 0, 1])
    compare("manual active rejects restart", rows[31], [25, 0, 1000, 1, 1, 0, 0])
    compare("manual active expires", rows[32], [25, 0, 0, 1, 1, 0, 0])
    compare("manual second start", rows[-1], [25, 0, 10000000, 2, 1, 0, 1])
    compare("automatic start", st(1, 103, 25, 10000, ["R 0 0"] * 25 + ["T"])[-1],
            [25, 0, 10000000, 1, 0, 0, 0])
    compare("disabled charge/start", st(0, 103, 25, 10000, ["R 0 0"] * 25 + ["T", "M"])[-1],
            [25, 0, 0, 0, 0, 0, 0])
    return {"original_projections": report, "manual_automatic_disabled": True}


def compare_score(probe, oracle):
    matched = []
    maximums = []
    for row in oracle["cases"]:
        if row["name"] == "grouped-maximum":
            quota = row["inputs"]["quota"]
            compare((quota, "original maximum"), values(run(probe, ["maximum", quota], [])),
                    [[row["outputs"]["maximum"]]])
            maximums.append(quota)
        if row["name"] != "positive":
            continue
        item, expected = row["inputs"], row["outputs"]
        n = item["combo_before"]
        rows = values(run(probe, ["score", 0], ["0 0"] * n + [f"{item['grade']} 0"]))
        before = rows[-2][0] if n else 0
        compare(item, [rows[-1][0] - before, rows[-1][1]],
                [expected["score"] - item["score_before"], expected["combo"]])
        matched.append(item)

    healed = values(run(probe, ["score", 1002], ["5 0", "0 0"] + ["0 0"] * 35 + ["5 1"]))
    compare("1002 true miss", healed[0][3:7], [9050, 10000, 0, 950])
    compare("1002 property 5 heal", healed[1][3:7], [9077, 10000, 27, 950])
    compare("1002 heal cap", healed[-2][3:7], [10000, 10000, 950, 950])
    compare("ST unadjusted Miss preserves life and combo", healed[-1][:-1], healed[-2][:-1])
    compare("ST unadjusted Miss still counts", healed[-1][-1] - healed[-2][-1], 1)
    return {"original_positive_cases": matched, "original_grouped_maximums": maximums, "host_life_contract": True}


def chart_run(probe, fixture, keys, role, commands, st_mode=2):
    path = Path(fixture["imd"]["path"])
    compare("chart sha256", hashlib.sha256(path.read_bytes()).hexdigest(), fixture["imd"]["sha256"])
    rows = run(probe, [path, keys, 0, role, st_mode], commands + ["D", "V"])
    states = [line.split()[1:] for line in rows if line.startswith("V ")]
    events = [tuple(map(int, line.split()[1:])) for line in rows if line.startswith("E ")]
    compare("round state row", (len(states), len(states[0])), (1, len(STATE_FIELDS)))
    state = dict(zip(STATE_FIELDS, map(int, states[0])))
    return state, events


def verify_charts(probe):
    reference = ROOT / "reference/k02-a"
    index = {item["id"]: item for item in read(reference / "fixture-index.json")["fixtures"]}
    runs = {item["capture"]: item for item in read(reference / "note-results.json")["runs"]}
    result = {}
    for capture in ("target-zero", "pure-open"):
        baseline = runs[capture]
        fixture = index[baseline["id"]]
        state, events = chart_run(probe, fixture, baseline["record"]["keys"], 1002,
                                  replay_commands(fixture, baseline))
        ui = baseline["result_ui"]
        compare(capture, [state["score"], state["max_combo"], sum(state[f"p{i}"] for i in range(4)),
                          state["great"], state["miss"]],
                [baseline["record"]["score"], ui["max_combo"], ui["perfect"], ui["great"], ui["miss"]])
        compare(f"{capture} role debits", sum(e[13] for e in events), 12)
        result[capture] = state

    faraway = index["faraway-4ez"]
    end = (faraway["structure"]["duration_ms"] + 1500) * 1000
    commands = [f"A {stamp}" for stamp in range(0, end, 8333)]
    state, events = chart_run(probe, faraway, 4, 1017, commands)
    # Aggregate composes the original quota, raw adjustment and score rules.
    compare("Faraway score, grades and raw charge", [state[k] for k in (
        "quota", "maximum_score", "score", "p0", "miss", "max_combo", "st_target", "st_charge", "st_starts")],
        [6585, 3928260, 3928260, 6585, 0, 6585, 1975, 951, 0])
    compare("Faraway raw buckets", dict(Counter(e[2] for e in events)), {3: 951, 5: 5634})
    compare("Faraway repair charges", sum(e[14] for e in events), 242)
    compare("Faraway no extra grade debit on first repair", 99999 - state["grade_protection"], len(events) - 242)
    result["faraway-dream-girl"] = state

    target = index["target-4ez"]
    data = Path(target["imd"]["path"]).read_bytes()
    tempos, = struct.unpack_from("<I", data, 4)
    taps = [(tick, lane) for flag, tick, lane, _ in
            (struct.unpack_from("<HIBi", data, 14 + 12 * tempos + 11 * n) for n in range(100)) if flag == 0]
    commands = []
    for tick, group in groupby(taps, key=lambda item: item[0]):
        stage = tick * 1000
        lanes = [lane for _, lane in group]
        commands.extend(f"I 0 {i} {lane} {stage}" for i, lane in enumerate(lanes))
        commands.append(f"A {stage}")
        commands.extend(f"I 2 {i} {lane} {stage}" for i, lane in enumerate(lanes))
    state, events = chart_run(probe, target, 4, 1017, commands, st_mode=1)
    compare("auto ST real chart", [state["p0"], state["st_starts"], state["st_protections"]], [100, 1, 22])
    compare("same event earns raw charge before next event protection", [events[77][15], events[78][15]], [0, 1])
    result["target-auto-st-dream-girl"] = state

    tnt, _ = chart_run(probe, index["tnt-6ez"], 6, 0, ["A 0"])
    compare("TNT original quota", (tnt["quota"], tnt["maximum_score"]), (219, 108660))
    result["tnt-quota"] = {"quota": tnt["quota"], "maximum_score": tnt["maximum_score"]}
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    parser.add_argument("--roster-oracle", type=Path)
    args = parser.parse_args()
    probe = args.probe.resolve()
    ref = ROOT / "reference/k02-d"
    st_score = read(ref / "st-score-receipt.json")
    verify_source(st_score, "engine_sha256")
    role_source = ref / "role-receipt.json"
    result = {"apk_sha256": APK_SHA, "engine_sha256": ELF_SHA,
              "role": compare_roles(probe, role_source),
              "role_windows_and_hold": compare_role_windows_and_hold(probe, role_source),
              "super_time": compare_st(probe, st_score), "scoring": compare_score(probe, st_score),
              "rounds": verify_charts(probe)}
    if args.roster_oracle:
        result["role_roster"] = compare_role_roster(probe, args.roster_oracle)
    result["status"] = "PASS_K02_D_RULE_PROJECTIONS"
    args.receipt.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(result["status"], len(result["role"]["cases"]), len(result["super_time"]["original_projections"]),
          len(result["scoring"]["original_positive_cases"]))


if __name__ == "__main__":
    main()
