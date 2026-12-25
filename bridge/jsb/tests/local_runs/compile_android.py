"""Compile the changed Android boundary against android.jar, without Gradle, APK or device."""
from pathlib import Path
import json
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[4]
JAVA = ROOT / 'bridge/jsb/android/src'
INPUTS = ROOT / 'bridge/jsb/build-inputs.json'
STUBS = {
    'GlobalObject': 'public static android.app.Activity getActivity() { throw new UnsupportedOperationException(); }',
    'CocosHelper': 'public static void runOnGameThread(Runnable task) { throw new UnsupportedOperationException(); }',
    'JsbBridge': 'public static void sendToScript(String name,String payload) { throw new UnsupportedOperationException(); }',
}

def compile_android(work: Path, android_jar: Path):
    sources = []
    for name, body in STUBS.items():
        path = work / 'com/cocos/lib' / (name + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('package com.cocos.lib; public class ' + name + ' {' + body + '}', encoding='utf8')
        sources.append(path)
    registered = json.loads(INPUTS.read_text(encoding='utf8'))['files']
    sources.extend(ROOT / name for name in registered
                   if name.startswith('bridge/jsb/android/src/') and name.endswith('.java'))
    subprocess.run([shutil.which('javac'), '--release', '8', '-encoding', 'UTF-8',
                    '-classpath', str(android_jar), '-sourcepath', str(JAVA), '-d', str(work / 'classes'),
                    *map(str, sources)], check=True)
    return work / 'classes'


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as scratch:
        compile_android(Path(scratch), Path(sys.argv[1]))
        print('PASS_LOCAL_RUNS_ANDROID_SDK_COMPILE')
