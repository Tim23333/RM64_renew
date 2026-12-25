"""Exercise the actual Classic JNI library, using synthetic inputs and no Android device."""
import argparse
from graphlib import TopologicalSorter
import os
from pathlib import Path
import re
import struct
import subprocess
from tempfile import TemporaryDirectory

from local_runs.compile_android import compile_android

HERE = Path(__file__).resolve().parent
TESTS = (
    "DiagnosticUploadHost", "ClassicPacketHost", "ClassicLifecycleHost", "OnlineControllerHost", "OnlineImdHost",
    "ClassicOnlineMediaHost", "Rm64ClassicMetricsTest", "Rm64ClassicRoleTest",
    "Rm64ClassicSpeedTest", "Rm64ClassicSongProgressTest", "Rm64ClassicTouchTest", "Rm64OnlinePlayCacheTest",
)


def check_dependencies(classes):
    # Group nested classes with their owner. Check product bytecode before adding test classes.
    output = subprocess.check_output(["jdeps", "-verbose:class", "-filter:none", classes], encoding="locale")
    names = {p.stem for p in (classes / "com/cocos/game").glob("Rm64*.class") if "$" not in p.stem}
    graph = {name: set() for name in names}
    owner = r"com\.cocos\.game\.(Rm64\w+)"
    for source, target in re.findall(owner + r"\S*\s+->\s+" + owner, output):
        if source in names and target in names and source != target:
            graph[source].add(target)
    if not any(graph.values()):
        raise RuntimeError("No product dependencies found in jdeps output")
    TopologicalSorter(graph).prepare()
    print(f"PASS {len(names)} Android classes, {sum(map(len, graph.values()))} dependencies, no cycles")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("android-jar", "json-jar", "native-dir"):
        parser.add_argument("--" + option, type=Path, required=True)
    parser.add_argument("--benchmark", action="store_true", help="measure Classic Java frame processing on this host")
    args = parser.parse_args()
    with TemporaryDirectory() as scratch:
        root = Path(scratch)
        classes = compile_android(root, args.android_jar)
        check_dependencies(classes)
        cp = os.pathsep.join(map(str, [classes, args.json_jar.resolve(), args.android_jar.resolve()]))
        subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8",
                        "-cp", cp, "-d", classes, *(HERE / (name + ".java") for name in TESTS)], check=True)
        sample = root / "interleaved.imd"
        rows = [(0x62, 1000, 0, 250), (0, 1100, 3, 0), (0xa1, 1250, 0, 1)]
        sample.write_bytes(struct.pack("<IIIdHI", 3000, 1, 0, 120., 0x0303, len(rows))
                           + b"".join(struct.pack("<HIBi", *row) for row in rows))
        packet = root / "packet.json"
        parameters = {"DiagnosticUploadHost": [root], "ClassicPacketHost": [sample, packet],
                      "Rm64ClassicMetricsTest": [sample, "4", "0", "3000000", "3"],
                      "Rm64OnlinePlayCacheTest": [root / "cache"]}
        if args.benchmark:
            parameters["ClassicPacketHost"].append(root / "native-frame.json")
        for test in TESTS:
            subprocess.run(["java", "-Djava.library.path=" + str(args.native_dir.resolve()), "-cp", cp,
                            "com.cocos.game." + test, *parameters.get(test, [])], cwd=root, check=True, timeout=60)
        subprocess.run(["node", "--experimental-transform-types", HERE / "classic-packet.mjs", packet],
                       check=True, timeout=30)
        if args.benchmark:
            subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", classes,
                            HERE / "ClassicFrameBenchmark.java"], check=True)
            subprocess.run(["java", "-Xms128m", "-Xmx256m", "-cp", cp, "com.cocos.game.ClassicFrameBenchmark",
                            root / "native-frame.json"], check=True, timeout=120)


if __name__ == "__main__":
    main()
