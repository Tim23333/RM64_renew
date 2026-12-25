"""K02-B independent byte oracle and line-by-line probe acceptance (stdlib only).

Format evidence: reference/k02-a/inspect_static.py and fixture-index.json;
no old core or production reader is imported or executed. IMD is little-endian:
<II duration_ms, tempo_count>, tempo_count * <Id time_ms, bpm>,
<HI marker=0x0303, action_count>, action_count * <HIBi flag,time_ms,lane,param>.
BPM TSV bits are the original binary64 payload interpreted as uint64 decimal.
All actions retain source ordinal order, including equal/regressing timestamps.
Chain links are adjacent source ordinals, not chronological/lane neighbours.

Run with -B to avoid bytecode output. --self-test requires no probe and writes
nothing. A receipt is written only when explicitly requested with --receipt.
"""

import argparse
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import sys


FIXTURES = (
    ("target-4ez", 4, 0),
    ("pureruby-5ez", 5, 0),
    ("tnt-6ez", 6, 0),
    ("tnt-4ez", 4, 0),
    ("wulinmengzhu-5hd", 5, 2),
    ("faraway-4ez", 4, 0),
)
KINDS = {0: 0, 1: 1, 2: 2}
CHAINS = {0: 0, 0x60: 1, 0x20: 2, 0xA0: 3}
FIELDS = {
    "C": ("tag", "keys", "difficulty", "duration_us"),
    "T": ("tag", "time_us", "bpmBitsUnsigned"),
    "N": ("tag", "ordinal", "sourceOffset", "flag", "kind", "chain",
          "time_us", "lane", "param_i32", "hold_us", "slide_target", "prev", "next"),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def decode_imd(data, keys, difficulty, mirror):
    """Decode every tempo/action independently; return exact TSV rows."""
    require(keys in (4, 5, 6), "keys must be 4, 5 or 6")
    require(difficulty in (0, 1, 2), "difficulty must be 0, 1 or 2")
    require(mirror in (0, 1), "mirror must be 0 or 1")
    require(len(data) >= 14, "truncated IMD header")
    duration, tempo_count = struct.unpack_from("<II", data)
    note_header = 8 + 12 * tempo_count
    require(note_header + 6 <= len(data), "truncated tempo table/note header")
    marker, note_count = struct.unpack_from("<HI", data, note_header)
    require(marker == 0x0303, f"bad note marker at offset {note_header}")
    start = note_header + 6
    require(start + 11 * note_count <= len(data), "declared actions exceed input")
    rows = [("C", keys, difficulty, duration * 1000)]
    for i in range(tempo_count):
        # <IQ preserves all 64 BPM bits, with no float round-trip or rounding.
        tick, bits = struct.unpack_from("<IQ", data, 8 + 12 * i)
        rows.append(("T", tick * 1000, bits))
    notes = []
    for i in range(note_count):
        offset = start + 11 * i
        flag, tick, lane, param = struct.unpack_from("<HIBi", data, offset)
        kind_bits, chain_bits = flag & 0x1F, flag & ~0x1F
        require(kind_bits in KINDS and chain_bits in CHAINS
                and (chain_bits == 0 or kind_bits in (1, 2)),
                f"unsupported flag {flag:#x} at offset {offset}")
        kind, chain = KINDS[kind_bits], CHAINS[chain_bits]
        require(lane < keys, f"lane outside {keys}K at offset {offset}")
        require(kind != 2 or param >= 0, f"negative hold at offset {offset}")
        if mirror:
            lane = keys - 1 - lane
            if kind == 1:
                param = -param
        target = lane + param if kind == 1 else -1
        require(kind != 1 or 0 <= target < keys,
                f"slide target outside {keys}K at offset {offset}")
        prev = i - 1 if chain in (2, 3) else -1
        following = i + 1 if chain in (1, 2) else -1
        notes.append(("N", i, offset, flag, kind, chain, tick * 1000,
                      lane, param, param * 1000 if kind == 2 else 0,
                      target, prev, following))
    for i, note in enumerate(notes):
        if note[11] != -1:
            require(i > 0 and notes[i - 1][5] in (1, 2),
                    f"orphan chain predecessor at offset {note[2]}")
        if note[12] != -1:
            require(i + 1 < note_count and notes[i + 1][5] in (2, 3),
                    f"orphan chain successor at offset {note[2]}")
    return ["\t".join(map(str, row)) for row in rows + notes]


def first_difference(expected, actual):
    """Exact lines, not just totals or numeric equivalence; line is one-based."""
    for i in range(max(len(expected), len(actual))):
        left = expected[i] if i < len(expected) else None
        right = actual[i] if i < len(actual) else None
        if left == right:
            continue
        result = {"line": i + 1, "expected": left, "actual": right}
        if left is not None and right is not None:
            a, b = left.split("\t"), right.split("\t")
            names = FIELDS[a[0]]
            for column in range(max(len(a), len(b))):
                av = a[column] if column < len(a) else None
                bv = b[column] if column < len(b) else None
                if av != bv:
                    result.update(column=column + 1,
                                  field=names[column] if column < len(names) else "extra",
                                  expected_value=av, actual_value=bv)
                    break
        return result
    return None


def load_fixtures(index_path):
    index = json.loads(index_path.read_text(encoding="utf-8"))
    selected = []
    for fixture_id, keys, difficulty in FIXTURES:
        matches = [f for f in index["fixtures"] if f["id"] == fixture_id]
        require(len(matches) == 1, f"index must contain exactly one {fixture_id}")
        fixture = matches[0]
        require(fixture["selection_keys"] == keys, f"key selection differs: {fixture_id}")
        slot = f"{keys}k/{('ez', 'nm', 'hd')[difficulty]}"
        require(fixture["catalog"]["slot"] == slot, f"difficulty differs: {fixture_id}")
        path = Path(fixture["imd"]["path"])
        if not path.is_absolute():
            path = index_path.parent / path
        path = path.resolve()
        data = path.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        require(digest == fixture["imd"]["sha256"], f"SHA-256 mismatch: {fixture_id}")
        require(len(data) == fixture["imd"]["bytes"], f"byte length mismatch: {fixture_id}")
        selected.append((fixture_id, keys, difficulty, path, data, digest))
    return selected


def accept(probe, index_path):
    # Verify all six identities before invoking any probe. Sequential: one host
    # subprocess at a time, below the task's two-host concurrency limit.
    fixtures = load_fixtures(index_path)
    results = []
    for fixture_id, keys, difficulty, path, data, digest in fixtures:
        for mirror in (0, 1):
            expected = decode_imd(data, keys, difficulty, mirror)
            command = [str(probe), str(path), str(keys), str(difficulty), str(mirror)]
            result = {"id": fixture_id, "mirror": mirror, "keys": keys,
                      "difficulty": difficulty, "path": str(path), "sha256": digest,
                      "bytes": len(data), "command": command,
                      "tempos": sum(row.startswith("T\t") for row in expected),
                      "notes": sum(row.startswith("N\t") for row in expected),
                      "expected_lines": len(expected)}
            try:
                completed = subprocess.run(command, capture_output=True, timeout=60)
                result.update(returncode=completed.returncode,
                              stderr=completed.stderr.decode("utf-8", errors="replace"))
                actual = completed.stdout.decode("ascii").splitlines()
                result["actual_lines"] = len(actual)
                result["first_difference"] = first_difference(expected, actual)
                result["passed"] = completed.returncode == 0 and result["first_difference"] is None
            except (OSError, subprocess.TimeoutExpired, UnicodeDecodeError) as error:
                result.update(passed=False, error=str(error))
            results.append(result)
            print(f"{'PASS' if result['passed'] else 'FAIL'} {fixture_id} mirror={mirror} "
                  f"SHA={digest} T={result['tempos']} N={result['notes']}")
            if not result["passed"]:
                print(json.dumps(result, ensure_ascii=True, sort_keys=True))
    passed = sum(result["passed"] for result in results)
    print(f"SUMMARY {passed}/{len(results)} passed; {len(fixtures)} SHA-verified fixtures")
    return {"schema": "k02-b-imd-acceptance-v1", "index": str(index_path),
            "index_sha256": hashlib.sha256(index_path.read_bytes()).hexdigest(),
            "probe": str(probe), "passed": passed == len(results),
            "cases_passed": passed, "cases_total": len(results), "results": results}


def self_test():
    # Hand-written expected rows cover all nine supported flags, signed slides,
    # linked holds, equal/regressing time, and full-width raw binary64 bits.
    actions = [(0, 9, 0, 7), (1, 8, 2, -1), (2, 10, 3, 12),
               (0x61, 20, 0, 1), (0x22, 20, 1, 5), (0xA1, 25, 1, -1),
               (0x62, 30, 2, 5), (0x21, 35, 2, -1), (0xA2, 35, 1, 8)]
    data = (struct.pack("<II", 100, 2)
            + struct.pack("<Id", 0, 120.0) + struct.pack("<Id", 11, 240.0)
            + struct.pack("<HI", 0x0303, len(actions))
            + b"".join(struct.pack("<HIBi", *action) for action in actions))
    expected = ["C\t4\t2\t100000", "T\t0\t4638144666238189568",
                "T\t11000\t4642648265865560064",
                "N\t0\t38\t0\t0\t0\t9000\t0\t7\t0\t-1\t-1\t-1",
                "N\t1\t49\t1\t1\t0\t8000\t2\t-1\t0\t1\t-1\t-1",
                "N\t2\t60\t2\t2\t0\t10000\t3\t12\t12000\t-1\t-1\t-1",
                "N\t3\t71\t97\t1\t1\t20000\t0\t1\t0\t1\t-1\t4",
                "N\t4\t82\t34\t2\t2\t20000\t1\t5\t5000\t-1\t3\t5",
                "N\t5\t93\t161\t1\t3\t25000\t1\t-1\t0\t0\t4\t-1",
                "N\t6\t104\t98\t2\t1\t30000\t2\t5\t5000\t-1\t-1\t7",
                "N\t7\t115\t33\t1\t2\t35000\t2\t-1\t0\t1\t6\t8",
                "N\t8\t126\t162\t2\t3\t35000\t1\t8\t8000\t-1\t7\t-1"]
    require(decode_imd(data, 4, 2, 0) == expected, "hand-authored normal oracle differs")
    mirrored = decode_imd(data, 4, 2, 1)
    require(mirrored[4] == "N\t1\t49\t1\t1\t0\t8000\t1\t1\t0\t2\t-1\t-1",
            "mirrored signed slide differs")
    require(mirrored[5] == "N\t2\t60\t2\t2\t0\t10000\t0\t12\t12000\t-1\t-1\t-1",
            "mirrored hold differs")
    require(first_difference(expected, expected) is None, "equal lines rejected")
    diff = first_difference(expected, mirrored)
    require(diff["line"] == 4 and diff["field"] == "lane", "first field difference differs")
    require(first_difference(expected, expected[:-1])["actual"] is None, "missing row not detected")
    require(first_difference(expected, expected + ["extra"])["expected"] is None,
            "extra row not detected")
    require(decode_imd(data + b"\0" * 11, 4, 2, 0) == expected, "undeclared suffix reached note list")
    mutations = [data[:7], data[:-1],
                 data[:32] + b"\0\0" + data[34:],
                 data[:38] + struct.pack("<H", 0xA1) + data[40:]]
    for malformed in mutations:
        try:
            decode_imd(malformed, 4, 2, 0)
        except ValueError:
            pass
        else:
            raise ValueError("malformed self-test input accepted")
    print("SELF-TEST PASS: nine flags, raw BPM bits, source order/offsets, chains, "
          "mirror, first difference, missing/extra rows, five malformed inputs")


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--probe", type=Path, help="C++ probe executable: file keys difficulty mirror")
    parser.add_argument("--index", type=Path, help="reference/k02-a/fixture-index.json")
    parser.add_argument("--receipt", type=Path, help="optional JSON acceptance receipt (overwritten)")
    parser.add_argument("--self-test", action="store_true", help="run in-memory oracle self-checks only")
    args = parser.parse_args()
    if args.self_test:
        if args.probe or args.index or args.receipt:
            parser.error("--self-test cannot be combined with --probe, --index or --receipt")
        self_test()
        return 0
    if args.probe is None or args.index is None:
        parser.error("--probe and --index are required unless --self-test is used")
    try:
        receipt = accept(args.probe.resolve(), args.index.resolve())
    except (OSError, ValueError, KeyError, TypeError) as error:
        receipt = {"schema": "k02-b-imd-acceptance-v1", "passed": False, "error": str(error)}
        print(f"FAIL: {error}", file=sys.stderr)
    if args.receipt is not None:
        args.receipt.write_text(json.dumps(receipt, indent=2, ensure_ascii=True) + "\n",
                                encoding="utf-8")
    return 0 if receipt["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
