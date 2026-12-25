"""Replay remembered login and token rotation using a local in-process HTTP fixture."""
from pathlib import Path
import os
import subprocess
from tempfile import TemporaryDirectory

from local_runs.compile_android import compile_android

HERE = Path(__file__).resolve().parent
STUBS = {
    "android.os.Looper": "public static Looper getMainLooper() { return new Looper(); }",
    "android.os.Handler": "public Handler(Looper looper) {}",
    "android.util.AtomicFile": "public AtomicFile(java.io.File file) {}",
    "android.content.Context": "",
    "android.app.Activity": "",
    "com.cocos.lib.CocosHelper": """
        public static final java.util.Queue<Runnable> tasks = new java.util.ArrayDeque<>();
        public static void runOnGameThread(Runnable task) { tasks.add(task); }
    """,
    "com.cocos.lib.JsbBridge": """
        public static final java.util.Queue<String> events = new java.util.ArrayDeque<>();
        public static void sendToScript(String name, String payload) {
            if (!"RM64_ONLINE_STATE".equals(name)) throw new AssertionError(name);
            events.add(payload);
        }
    """,
}


def main():
    sdk = Path(os.environ.get("RM64_ANDROID_JAR", "work/p0-tools/android-sdk/platforms/android-36/android.jar")).resolve()
    json = Path(os.environ.get("RM64_HOST_JARS", "work/host-jars")).resolve() / "json-20240303.jar"
    if not (sdk.is_file() and json.is_file()):
        raise SystemExit("Set RM64_ANDROID_JAR and RM64_HOST_JARS (json-20240303.jar)")
    with TemporaryDirectory() as directory:
        root = Path(directory)
        classes = compile_android(root, sdk)
        sources = [HERE / "RememberedOnlineLoginTest.java"]
        for path, body in STUBS.items():
            package, name = path.rsplit(".", 1)
            parent = " extends android.content.Context" if name == "Activity" else ""
            source = root / (name + ".java")
            source.write_text(f"package {package}; public class {name}{parent} {{ {body} }}", encoding="utf8")
            sources.append(source)
        cp = os.pathsep.join(map(str, (classes, json, sdk)))
        subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-cp", cp,
                        "-d", classes, *sources], check=True)
        subprocess.run(["java", "-cp", cp, "com.cocos.game.RememberedOnlineLoginTest", root],
                       cwd=root, check=True, timeout=20)


if __name__ == "__main__":
    main()
