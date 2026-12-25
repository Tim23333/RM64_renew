"""Check actual Android compilation and exercise the v5 transaction on host SQLite."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
JAVA = ROOT / "bridge/jsb/android/src"
GAME = JAVA / "com/cocos/game"
HOST = HERE.parent / "v5_runtime/host"
ASSETS = ROOT / "bridge/jsb/android/assets"
OUTPUT = ROOT / "work/pk-local-items-host"
PRODUCTION = [GAME / (name + ".java") for name in (
    "Rm64ClassicItemStore", "Rm64PkWallet", "Rm64LibraryLocation",
    "Rm64LibrarySchema", "Rm64LibrarySettings", "Rm64LocalRun",
)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host-only", action="store_true")
    args = parser.parse_args()
    sdk = Path(os.environ.get("RM64_ANDROID_JAR",
        "work/p0-tools/android-sdk/platforms/android-34/android.jar"))
    jars = Path(os.environ.get("RM64_HOST_JARS", "work/host-jars"))
    classpath = os.pathsep.join(map(str, sorted(jars.glob("*.jar"))))
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not ((args.host_only or sdk.is_file()) and classpath and javac and java):
        parser.error("需要 Android SDK、SQLite JDBC/JSON jars 和 JDK")
    base = [javac, "--release", "8", "-Xlint:-options", "-encoding", "UTF-8"]

    OUTPUT.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=OUTPUT) as directory:
        scratch = Path(directory)
        host_classes = scratch / "classes"
        subprocess.run([*base, "-cp", classpath, "-d", str(host_classes), *map(str, PRODUCTION),
                        *map(str, sorted((HOST / "android").rglob("*.java"))),
                        str(HOST / "com/cocos/lib/GlobalObject.java"),
                        str(HERE / "host/com/cocos/game/Rm64Online.java"), str(HERE / "PkLocalItemsHost.java")],
                       cwd=ROOT, check=True)
        subprocess.run([java, "-Djava.io.tmpdir=" + directory, "-cp", str(host_classes) + os.pathsep + classpath,
                        "com.cocos.game.PkLocalItemsHost", directory, str(ASSETS)], cwd=ROOT, check=True)

        if not args.host_only:
            stubs = scratch / "com/cocos/lib"
            stubs.mkdir(parents=True)
            bodies = {
                "GlobalObject": "public static android.app.Activity getActivity() { return null; }",
                "CocosHelper": "public static void runOnGameThread(Runnable task) {}",
                "JsbBridge": "public static void sendToScript(String name,String payload) {}",
            }
            paths = []
            for name, body in bodies.items():
                stub = stubs / (name + ".java")
                stub.write_text("package com.cocos.lib; public class " + name + " {" + body + "}", encoding="utf-8")
                paths.append(stub)
            subprocess.run([*base, "-cp", str(sdk), "-sourcepath", str(JAVA), "-d", str(scratch / "sdk"),
                            str(PRODUCTION[0]), *map(str, paths)], cwd=ROOT, check=True)
            print("PASS_PK_LOCAL_ITEMS_ANDROID_SDK_COMPILE", flush=True)


if __name__ == "__main__":
    main()
