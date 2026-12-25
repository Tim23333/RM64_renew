"""Compile the production PK read projector and replay the RM_Server wire fixtures offline."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
PROJECTOR = ROOT / "bridge/jsb/android/src/com/cocos/game/Rm64PkRead.java"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--contracts", type=Path,
                        default=Path(os.environ.get("RM64_SERVER_CONTRACTS", "work/contracts")))
    parser.add_argument("--android-jar", type=Path, default=Path(os.environ.get(
        "RM64_ANDROID_JAR", "work/p0-tools/android-sdk/platforms/android-34/android.jar")))
    parser.add_argument("--json-jar", type=Path, default=Path(os.environ.get(
        "RM64_HOST_JSON_JAR", "work/host-jars/json-20240303.jar")))
    args = parser.parse_args()

    wire = args.contracts / "native-pk-wire-fixture.json"
    statistics = args.contracts / "native-pk-statistics-fixture.json"
    for path in (PROJECTOR, wire, statistics, args.android_jar, args.json_jar):
        if not path.is_file():
            parser.error(f"required local file missing: {path}")
    javac, java = shutil.which("javac"), shutil.which("java")
    if not (javac and java):
        parser.error("javac and java are required on PATH")

    source = PROJECTOR.read_bytes()
    print(f"Rm64PkRead.java sha256={hashlib.sha256(source).hexdigest()}", flush=True)
    with TemporaryDirectory(prefix="rm64-pk-read-") as name:
        temp = Path(name)
        # Use the same projector bytes for SDK and host compilation while the shared worktree is active.
        projector = temp / PROJECTOR.name
        projector.write_bytes(source)
        base = [javac, "--release", "8", "-Xlint:-options", "-encoding", "UTF-8"]
        subprocess.run([*base, "-cp", str(args.android_jar), "-d", str(temp / "sdk"), str(projector)],
                       cwd=ROOT, check=True)
        print("PASS_B25_PK_READ_ANDROID_SDK_COMPILE", flush=True)

        classes = temp / "classes"
        subprocess.run([*base, "-cp", str(args.json_jar), "-d", str(classes),
                        str(projector), str(HERE / "PkReadHost.java")], cwd=ROOT, check=True)
        classpath = os.pathsep.join(map(str, (classes, args.json_jar)))
        result = subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", classpath, "com.cocos.game.PkReadHost",
                                 str(wire.resolve()), str(statistics.resolve())], cwd=ROOT)
        return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
