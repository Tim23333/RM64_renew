"""Exercise the Android gameplay dispatcher without creating a player or device window."""
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
OWNER = ROOT / "bridge/jsb/android/src/com/cocos/game/Rm64GameplayOwner.java"
NATIVE = """package com.cocos.game;
import android.view.MotionEvent;
import android.view.View;
final class CLASS {
    static long captured, paused;
    static void capture(long round, View view, MotionEvent motion) { captured = round; }
    static void requestPause(long round) { paused = round; }
}
"""
HOST = """package com.cocos.game;
final class GameplayOwnerHost {
    static void require(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        var owner = new Rm64GameplayOwner();
        var classic = Rm64GameplayOwner.Mode.CLASSIC;
        var papa = Rm64GameplayOwner.Mode.PAPA;
        owner.windowFocusChanged(true);
        owner.capture(null, null);
        require(owner.focused() && Rm64ClassicRound.captured == 0 && Rm64Papa.captured == 0);
        owner.claim(classic, 10);
        try {
            owner.claim(papa, 12);
            throw new AssertionError("concurrent round accepted");
        } catch (IllegalStateException expected) {}
        owner.capture(null, null);
        require(Rm64ClassicRound.captured == 10 && Rm64Papa.captured == 0);
        owner.windowFocusChanged(false);
        require(!owner.focused() && Rm64ClassicRound.paused == 10 && Rm64Papa.paused == 0);
        owner.release(papa, 10);
        owner.release(classic, 11);
        require(owner.active().round == 10);
        owner.release(classic, 10);
        owner.claim(papa, 12);
        owner.release(classic, 10);
        owner.capture(null, null);
        owner.requestPause();
        require(Rm64Papa.captured == 12 && Rm64Papa.paused == 12 && Rm64ClassicRound.captured == 10);
        owner.reset();
        require(owner.active() == null && !owner.focused());
    }
}
"""


class GameplayOwnerTest(unittest.TestCase):
    def test_platform_events_follow_one_round(self):
        with tempfile.TemporaryDirectory(prefix="rm64-gameplay-owner-") as directory:
            base = Path(directory)
            sources = [OWNER]
            stubs = {
                "View": "package android.view; public class View {}",
                "MotionEvent": "package android.view; public class MotionEvent {}",
                "Rm64ClassicRound": NATIVE.replace("CLASS", "Rm64ClassicRound"),
                "Rm64Papa": NATIVE.replace("CLASS", "Rm64Papa"),
                "GameplayOwnerHost": HOST,
            }
            for name, content in stubs.items():
                path = base / f"{name}.java"
                path.write_text(content, encoding="utf-8")
                sources.append(path)
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(base), *map(str, sources)], check=True)
            subprocess.run(["java", "-cp", str(base), "com.cocos.game.GameplayOwnerHost"], check=True)


if __name__ == "__main__":
    unittest.main()
