"""Compile production Android sources, then run the admission against mock HTTP and SQLite."""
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
ANDROID_HOST = HERE.parent / "v5_runtime/host"
ASSETS = ROOT / "bridge/jsb/android/assets"
OUTPUT = ROOT / "work/rm64-pk-b25/pk-admission-host"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture", type=Path, default=Path("work/contracts/native-pk-wire-fixture.json"))
    parser.add_argument("--host-only", action="store_true", help="跳过共享生产源码的 Android SDK 联编")
    args = parser.parse_args()
    sdk = Path(os.environ.get("RM64_ANDROID_JAR",
        "work/p0-tools/android-sdk/platforms/android-34/android.jar"))
    jars = Path(os.environ.get("RM64_HOST_JARS", "work/host-jars"))
    classpath = os.pathsep.join(map(str, sorted(jars.glob("*.jar"))))
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not (args.fixture.is_file() and (args.host_only or sdk.is_file()) and classpath and javac and java):
        parser.error("需要服务端 wire fixture、Android SDK、SQLite JDBC/JSON jars 和 JDK")

    OUTPUT.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=OUTPUT) as directory:
        scratch = Path(directory)
        sdk_stubs = scratch / "com/cocos/lib"
        sdk_stubs.mkdir(parents=True)
        bodies = {
            "GlobalObject": "public static android.app.Activity getActivity() { return null; }",
            "CocosHelper": "public static void runOnGameThread(Runnable task) {}",
            "JsbBridge": "public static void sendToScript(String name,String payload) {}",
        }
        stubs = []
        for name, body in bodies.items():
            stub = sdk_stubs / (name + ".java")
            stub.write_text("package com.cocos.lib; public class " + name + " {" + body + "}", encoding="utf-8")
            stubs.append(stub)

        base = [javac, "--release", "8", "-Xlint:-options", "-encoding", "UTF-8"]
        if not args.host_only:
            subprocess.run([*base, "-cp", str(sdk), "-sourcepath", str(JAVA), "-d", str(scratch / "sdk"),
                            str(GAME / "Rm64PkAdmission.java"), *map(str, stubs)], cwd=ROOT, check=True)
            print("PASS_B25_PK_ADMISSION_ANDROID_SDK_COMPILE", flush=True)

        host_sources = sorted(path for path in (ANDROID_HOST / "android").rglob("*.java") if path.name != "Context.java")
        production = [GAME / (name + ".java") for name in (
            "Rm64PkAccess", "Rm64PkAdmission", "Rm64PkWallet", "Rm64LibraryLocation", "Rm64LibrarySchema", "Rm64LibrarySettings", "Rm64LocalRun",
        )]
        host_classes = scratch / "classes"
        subprocess.run([*base, "-cp", classpath, "-d", str(host_classes), *map(str, production),
                        *map(str, host_sources), str(ANDROID_HOST / "com/cocos/lib/GlobalObject.java"),
                        *map(str, sorted((HERE / "host").rglob("*.java"))), str(HERE / "PkAdmissionHost.java")],
                       cwd=ROOT, check=True)
        subprocess.run([java, "-Djava.io.tmpdir=" + directory, "-cp", str(host_classes) + os.pathsep + classpath,
                        "com.cocos.game.PkAdmissionHost", directory, str(ASSETS), str(args.fixture.resolve())],
                       cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
