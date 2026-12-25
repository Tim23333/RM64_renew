"""Replay the production PK run journal with file-backed preferences and a deterministic wire."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from run_host import GAME, HERE, OUTPUT, ANDROID_HOST, ROOT


def main():
    jars = Path(os.environ.get("RM64_HOST_JARS", "work/host-jars"))
    cp = os.pathsep.join(map(str, sorted(jars.glob("*.jar"))))
    if not cp:
        raise SystemExit("RM64_HOST_JARS must contain the json fixture dependency")
    sources = [GAME / "Rm64ClassicProbe.java", GAME / "Rm64PkAccess.java", GAME / "Rm64PkRun.java", GAME / "Rm64OnlinePlayManifest.java", HERE / "PkRunHost.java"]
    sources += sorted(path for path in (HERE / "host").rglob("*.java") if path.name != "Rm64PkRun.java")
    sources += sorted(path for path in (ANDROID_HOST / "android").rglob("*.java") if path.name != "Context.java")
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=OUTPUT) as directory:
        classes = str(Path(directory) / "classes")
        subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8",
                        "-cp", cp, "-d", classes, *map(str, sources)], cwd=ROOT, check=True)
        subprocess.run(["java", "-cp", classes + os.pathsep + cp, "com.cocos.game.PkRunHost", directory],
                       cwd=ROOT, check=True, timeout=25)


if __name__ == "__main__":
    main()
