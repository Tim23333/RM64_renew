"""Compile the real Android refresh selector against synthetic panel capabilities."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

DISPLAY = """
package android.view;
public class Display {
    public static final class Mode {
        public final int width, height;
        public final float hz;
        public Mode(int w, int h, float hz) { width = w; height = h; this.hz = hz; }
        public int getPhysicalWidth() { return width; }
        public int getPhysicalHeight() { return height; }
        public float getRefreshRate() { return hz; }
        public int getModeId() { return 0; }
    }
    public Mode getMode() { throw new AssertionError(); }
    public Mode[] getSupportedModes() { throw new AssertionError(); }
}
"""

TEST = """
package com.cocos.game;
import android.view.Display.Mode;
public final class DisplayRateHost {
    static Mode mode(float hz) { return new Mode(1440, 2560, hz); }
    static void check(int preference, int expected, int panel, Mode current, Mode... modes) {
        Mode selected = Rm64DisplayRate.preferredMode(current, modes, preference);
        if (Math.round(selected.getRefreshRate()) != panel ||
                Rm64DisplayRate.gameFps(selected, preference) != expected) throw new AssertionError(preference);
    }
    public static void main(String[] args) {
        Mode high = mode(240.00005f), low = mode(15);
        check(0, 240, 240, high, high, low);
        check(0, 240, 240, low, low, high);
        check(120, 120, 240, high, high, low);
        check(137, 137, 240, low, low, high);
        check(144, 144, 144, high, high, mode(143.98f), low);
        check(0, 120, 120, mode(60), mode(119.98f), new Mode(1080, 1920, 240));
        check(0, 360, 360, mode(90), mode(360), high);
        check(0, 90, 90, mode(60), mode(90));
        check(0, 60, 60, mode(59.94f));
        check(165, 120, 120, mode(120), mode(90));
        System.out.println("PASS display rate selection: 10 checks");
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-jar", type=Path, required=True)
    sdk = parser.parse_args().android_jar.resolve()
    source = Path(__file__).resolve().parents[1] / "android/src/com/cocos/game/Rm64DisplayRate.java"
    with tempfile.TemporaryDirectory() as directory:
        work = Path(directory)
        (work / "Display.java").write_text(DISPLAY, encoding="utf8")
        (work / "DisplayRateHost.java").write_text(TEST, encoding="utf8")
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-cp", sdk, "-d", work,
                        "Display.java", source, "DisplayRateHost.java"], cwd=work, check=True)
        subprocess.run(["java", "-cp", os.pathsep.join([directory, str(sdk)]),
                        "com.cocos.game.DisplayRateHost"], cwd=work, check=True)


if __name__ == "__main__":
    main()
