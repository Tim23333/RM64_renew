"""Exercise the production Classic replay planner against a recording touch sink and fixed game clock."""
import argparse
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[3]
SOURCE = ROOT / "bridge/jsb/android/dev/Rm64DevReplay.java"
STUBS = {
    "android.view.View": """
        public int width = 1000, height = 2000;
        public int getWidth() { return width; }
        public int getHeight() { return height; }
    """,
    "android.view.Window": """
        private final View view = new View();
        public View getDecorView() { return view; }
    """,
    "android.app.Activity": """
        private final android.view.Window window = new android.view.Window();
        public android.view.Window getWindow() { return window; }
    """,
}

HOST = """
package com.cocos.game;

import android.app.Activity;
import android.view.View;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

final class Rm64ClassicState {
    static long nowUs() { return 5_025_000L; }
}

final class Rm64ClassicRound {
    static long round;
    static String packet;
    static boolean playing;
    static boolean localPlaying(long id, String chart) {
        return playing && round == id && "local-chart".equals(chart);
    }
    static String localFrame(long id, String chart) {
        return localPlaying(id, chart) ? packet : null;
    }
}

final class Rm64DevTouch {
    static JSONArray received;
    static int calls;
    static BooleanSupplier current;

    static JSONObject play(Activity activity, JSONObject args, BooleanSupplier stillCurrent) {
        if (!stillCurrent.getAsBoolean()) throw new AssertionError("stale dispatch");
        current = stillCurrent;
        calls++;
        received = args.getJSONArray("contacts");
        return new JSONObject().put("dispatched", true).put("contacts", received.length());
    }
}

public final class ReplayHost {
    private static final Activity GAME = new Activity();
    private static final long JUDGE = 3_025_000L;

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static void start(long id) {
        Rm64ClassicRound.round = id;
        Rm64ClassicRound.playing = true;
    }

    // Native rows use note ID order, which need not match chart time.
    private static JSONArray note(int id, int relativeMs, int kind, int from, int to, int lengthMs) {
        return new JSONArray().put(id).put(JUDGE + relativeMs * 1000L).put(lengthMs * 1000L)
                .put(kind).put(0).put(from).put(to).put(0).put(0).put(-1).put(-1)
                .put(false).put(false).put(false).put(false);
    }

    private static JSONArray tap(int id, int relativeMs, int lane) {
        return note(id, relativeMs, 0, lane, -1, 0);
    }

    private static JSONObject drive(long id, String chart) throws Exception {
        return Rm64DevReplay.drive(GAME, new JSONObject().put("roundId", id).put("id", chart));
    }

    private static JSONObject frame(JSONArray notes) throws Exception {
        JSONObject core = new JSONObject().put("judgeUs", 3_000_000L).put("hostUs", 5_000_000L)
                .put("chartUs", 2_950_000L).put("durationUs", 120_000_000L).put("notes", notes);
        Rm64ClassicRound.packet = new JSONObject().put("keys", 4).put("left", .1).put("right", .9)
                .put("top", .25).put("bottom", .75).put("core", core).toString();
        return drive(Rm64ClassicRound.round, "local-chart");
    }

    private static void path(int row, int pointer, int down, int up, int from, int to) {
        JSONObject contact = Rm64DevTouch.received.getJSONObject(row);
        JSONArray points = contact.getJSONArray("points");
        JSONObject a = points.getJSONObject(0), b = points.getJSONObject(1);
        check(contact.getInt("id") == pointer && points.length() == 2, "pointer assignment " + row);
        check(a.getInt("ms") == down && b.getInt("ms") == up, "slice time " + row);
        check(a.getDouble("x") == from && b.getDouble("x") == to
                && a.getDouble("y") == 1340 && b.getDouble("y") == 1340, "lane projection " + row);
    }

    private static void sessionAndOrder() throws Exception {
        start(10);
        Rm64ClassicRound.playing = false;
        check(!frame(new JSONArray().put(tap(0, 0, 0))).getBoolean("playing"), "paused round");
        Rm64ClassicRound.playing = true;
        check(!drive(9, "local-chart").getBoolean("playing"), "stale round");
        check(!drive(10, "foreign-chart").getBoolean("playing"), "wrong chart");
        check(Rm64DevTouch.calls == 0, "invalid sessions cannot inject");

        JSONArray notes = new JSONArray()
                .put(tap(0, 1801, 3))
                .put(note(1, 100, 1, 3, 1, 0))
                .put(note(2, 0, 2, 0, -1, 180))
                .put(tap(3, 0, 1))
                .put(tap(4, 48, 2))
                .put(note(5, 180, 1, 1, 4, 0))
                .put(tap(3, 400, 2));
        JSONObject result = frame(notes);
        check(result.getBoolean("playing") && result.getBoolean("dispatched")
                && result.getInt("contacts") == 5 && Rm64DevTouch.calls == 1, "one ordered batch");
        check(result.getLong("chartUs") == 2_950_000L && result.getLong("durationUs") == 120_000_000L,
                "preserve game clock metadata");
        path(0, 0, 0, 180, 200, 200);
        path(1, 1, 0, 48, 400, 400);
        path(2, 1, 48, 96, 600, 600);
        path(3, 1, 100, 148, 800, 400);
        path(4, 0, 180, 228, 400, 400);
        check(!drive(99, "local-chart").getBoolean("playing"), "stale query rejected");
        result = frame(notes);
        check(result.getInt("contacts") == 0 && result.getInt("skipped") == 0 && Rm64DevTouch.calls == 1,
                "duplicate snapshot must not inject, even after a stale query");
        result = frame(new JSONArray().put(tap(0, 1800, 3)).put(tap(1, 0, 0)));
        check(result.getInt("contacts") == 1 && Rm64DevTouch.calls == 2, "future ID deferred, sent ID ignored");
        path(0, 0, 1800, 1848, 800, 800);

        BooleanSupplier current = Rm64DevTouch.current;
        View view = GAME.getWindow().getDecorView();
        view.height--;
        check(!current.getAsBoolean(), "changed height");
        view.height++;
        view.width--;
        check(!current.getAsBoolean(), "changed width");
        view.width++;
        Rm64ClassicRound.playing = false;
        check(!current.getAsBoolean(), "left local gameplay");
        start(11);
        check(!current.getAsBoolean(), "old session stays invalid in new round");
        check(frame(new JSONArray().put(tap(1, 0, 0))).getInt("contacts") == 1, "new round resets sent IDs");
    }

    private static void boundaries() throws Exception {
        start(20);
        JSONArray rows = new JSONArray().put(tap(1, -81, 0)).put(tap(2, -80, 1))
                .put(note(3, 100, 2, 2, -1, 10))
                .put(note(4, 1800, 2, 3, -1, 201))
                .put(note(5, 1800, 2, 0, -1, 200));
        JSONObject result = frame(rows);
        check(result.getInt("contacts") == 4 && result.getInt("skipped") == 1
                && result.getInt("truncated") == 1, "late and long note counters");
        path(0, 0, 0, 48, 400, 400);
        path(1, 0, 100, 145, 600, 600);
        path(2, 0, 1800, 2000, 800, 800);
        path(3, 1, 1800, 2000, 200, 200);
        int before = Rm64DevTouch.calls;
        result = frame(rows);
        check(result.getInt("skipped") == 0 && result.getInt("truncated") == 0
                && Rm64DevTouch.calls == before, "skip and truncation counted only once");
    }

    private static void capacity() throws Exception {
        start(30);
        JSONArray simultaneous = new JSONArray();
        for (int i = 0; i < 11; i++) simultaneous.put(tap(i, 10, i % 4));
        simultaneous.put(tap(11, 58, 2));
        JSONObject result = frame(simultaneous);
        check(result.getInt("contacts") == 11 && result.getInt("skipped") == 1, "ten active contacts maximum");
        for (int i = 0; i < 10; i++) path(i, i, 10, 58, 200 + 200 * (i % 4), 200 + 200 * (i % 4));
        path(10, 0, 58, 106, 600, 600);
        start(31);
        JSONArray dense = new JSONArray();
        for (int i = 0; i < 259; i++) dense.put(tap(i, (i / 10) * 60, i % 4));
        result = frame(dense);
        check(result.getInt("contacts") == 256 && result.getInt("skipped") == 3, "per-request contact cap");
        check(frame(dense).getInt("contacts") == 0, "capacity skips do not leak into repeated frames");
    }

    public static void main(String[] ignored) throws Exception {
        sessionAndOrder();
        boundaries();
        capacity();
        System.out.println("PASS dev replay sessions, time order, pointer reuse, deduplication, skips and truncation");
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--json-jar", type=Path, required=True)
    args = parser.parse_args()
    work = ROOT / "work"
    work.mkdir(exist_ok=True)
    with TemporaryDirectory(dir=work) as scratch:
        out = Path(scratch)
        sources = [SOURCE, out / "ReplayHost.java"]
        sources[1].write_text(HOST, encoding="utf-8")
        for qualified, body in STUBS.items():
            package, name = qualified.rsplit(".", 1)
            stub = out / (name + ".java")
            stub.write_text(f"package {package}; public class {name} {{ {body} }}", encoding="utf-8")
            sources.append(stub)
        subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8",
                        "-cp", args.json_jar, "-d", out, *sources], check=True)
        subprocess.run(["java", "-cp", os.pathsep.join(map(str, [out, args.json_jar])),
                        "com.cocos.game.ReplayHost"], check=True, timeout=10)


if __name__ == "__main__":
    main()
