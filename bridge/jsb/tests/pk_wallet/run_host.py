"""Compile against Android and run the PK wallet against real host SQLite."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
JAVA = ROOT / "bridge/jsb/android/src/com/cocos/game"
HOST = HERE.parent / "v5_runtime/host"
ASSETS = ROOT / "bridge/jsb/android/assets"
OUTPUT = ROOT / "work/rm64-pk-b25/pk-wallet-host"
SOURCES = [JAVA / (name + ".java") for name in (
    "Rm64PkWallet", "Rm64LibraryLocation", "Rm64LibrarySchema", "Rm64LibrarySettings", "Rm64LocalRun",
)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture", type=Path, default=Path("work/contracts/native-pk-wire-fixture.json"))
    args = parser.parse_args()
    sdk = Path(os.environ.get("RM64_ANDROID_JAR",
        "work/p0-tools/android-sdk/platforms/android-34/android.jar"))
    jars = Path(os.environ.get("RM64_HOST_JARS", "work/host-jars"))
    classpath = os.pathsep.join(map(str, sorted(jars.glob("*.jar"))))
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not (args.fixture.is_file() and sdk.is_file() and classpath and javac and java):
        parser.error("需要服务端 wire fixture、Android SDK、SQLite JDBC/JSON jars 和 JDK")

    OUTPUT.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=OUTPUT) as directory:
        scratch = Path(directory)
        sdk_classes = scratch / "sdk"
        host_classes = scratch / "classes"
        base = [javac, "--release", "8", "-encoding", "UTF-8"]
        subprocess.run([*base, "-cp", str(sdk), "-d", str(sdk_classes), *map(str, SOURCES),
                        str(HOST / "com/cocos/lib/GlobalObject.java")], cwd=ROOT, check=True)
        print("PASS_B25_PK_WALLET_ANDROID_SDK_COMPILE", flush=True)
        host_sources = sorted((HOST / "android").rglob("*.java"))
        subprocess.run([*base, "-cp", classpath, "-d", str(host_classes), *map(str, SOURCES),
                        *map(str, host_sources), str(HOST / "com/cocos/lib/GlobalObject.java"),
                        str(HERE / "PkWalletHost.java")], cwd=ROOT, check=True)
        subprocess.run([java, "-Djava.io.tmpdir=" + directory, "-cp", str(host_classes) + os.pathsep + classpath,
                        "com.cocos.game.PkWalletHost", directory, str(ASSETS), str(args.fixture.resolve())],
                       cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
