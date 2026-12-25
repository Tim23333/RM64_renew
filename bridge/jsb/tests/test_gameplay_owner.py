"""Exercise the Android gameplay dispatcher without creating a player or device window."""
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
OWNER = ROOT / "bridge/jsb/android/src/com/cocos/game/Rm64GameplayOwner.java"
HOST = """package com.cocos.game;
final class GameplayOwnerHost {
    static final class Player {
        final Rm64GameplayOwner owner;
        final Thread inputThread = Thread.currentThread();
        long captured, paused;

        Player(Rm64GameplayOwner owner) { this.owner = owner; }

        Rm64GameplayOwner.Lease lease(Rm64GameplayOwner.Mode mode, long round) {
            return new Rm64GameplayOwner.Lease(mode, round, (id, view, event) -> {
                require(!Thread.holdsLock(owner) && Thread.currentThread() == inputThread);
                captured = id;
            }, id -> {
                require(!Thread.holdsLock(owner) && Thread.currentThread() == inputThread);
                paused = id;
            });
        }
    }
    static void require(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        Rm64GameplayOwner owner = new Rm64GameplayOwner();
        Player first = new Player(owner);
        Player second = new Player(owner);
        Rm64GameplayOwner.Mode classic = Rm64GameplayOwner.Mode.CLASSIC;
        Rm64GameplayOwner.Mode papa = Rm64GameplayOwner.Mode.PAPA;
        owner.windowFocusChanged(true);
        owner.capture(null, null);
        require(owner.focused() && first.captured == 0 && second.captured == 0);
        owner.claim(first.lease(classic, 10));
        try {
            owner.claim(second.lease(papa, 12));
            throw new AssertionError("concurrent round accepted");
        } catch (IllegalStateException expected) {}
        owner.capture(null, null);
        require(first.captured == 10 && second.captured == 0);
        owner.windowFocusChanged(false);
        require(!owner.focused() && first.paused == 10 && second.paused == 0);
        owner.release(papa, 10);
        owner.release(classic, 11);
        require(owner.active().round == 10);
        owner.release(classic, 10);
        owner.claim(second.lease(papa, 12));
        owner.release(classic, 10);
        owner.capture(null, null);
        owner.requestPause();
        require(second.captured == 12 && second.paused == 12 && first.captured == 10);
        owner.reset();
        require(owner.active() == null && !owner.focused());
        owner.capture(null, null);
        owner.requestPause();
        require(second.captured == 12 && second.paused == 12);
        owner.claim(first.lease(classic, 13));
        owner.release(classic, 10);
        owner.capture(null, null);
        require(first.captured == 13 && second.captured == 12);
        try {
            first.lease(classic, 0);
            throw new AssertionError("zero id accepted");
        } catch (IllegalArgumentException expected) {}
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
