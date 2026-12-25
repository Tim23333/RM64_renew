"""Run the dev-only multitouch dispatcher against a deterministic UI clock and recording Activity."""
import argparse
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[3]
SOURCE = ROOT / "bridge/jsb/android/dev/Rm64DevTouch.java"
STUBS = {
    "os.Looper": "public static Looper getMainLooper() { return new Looper(); }",
    "os.SystemClock": "public static long now; public static long uptimeMillis(){ return now; }",
    "os.Handler": """
        public Handler(Looper loop) {}
        public static Runnable beforeTick;
        private Runnable next;
        public void post(Runnable task) {
            SystemClock.now = 100;
            next = task;
            while (next != null) {
                Runnable tick = next;
                next = null;
                tick.run();
                if (next != null && beforeTick != null) {
                    Runnable hook = beforeTick;
                    beforeTick = null;
                    hook.run();
                }
            }
        }
        public void postAtTime(Runnable task, long at) { SystemClock.now = at; next = task; }
        public void removeCallbacks(Runnable task) { if (next == task) next = null; }
    """,
    "view.InputDevice": "public static final int SOURCE_TOUCHSCREEN = 4098;",
    "view.ViewTreeObserver": """
        public interface OnWindowFocusChangeListener { void onWindowFocusChanged(boolean focused); }
        public OnWindowFocusChangeListener listener;
        public void addOnWindowFocusChangeListener(OnWindowFocusChangeListener l) { listener = l; }
        public void removeOnWindowFocusChangeListener(OnWindowFocusChangeListener l) { if (listener == l) listener = null; }
    """,
    "view.View": """
        public int width = 1000;
        public int getWidth() { return width; }
        public int getHeight() { return 1500; }
        public boolean isAttachedToWindow() { return true; }
        public final ViewTreeObserver observer = new ViewTreeObserver();
        public ViewTreeObserver getViewTreeObserver() { return observer; }
    """,
    "view.Window": """
        public final View view = new View();
        public View getDecorView() { return view; }
    """,
    "view.MotionEvent": """
        public static final int TOOL_TYPE_FINGER=1, ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2,
                ACTION_CANCEL=3, ACTION_POINTER_DOWN=5, ACTION_POINTER_UP=6, ACTION_POINTER_INDEX_SHIFT=8;
        public static class PointerProperties { public int id, toolType; }
        public static class PointerCoords { public float x, y, pressure, size; }
        public static int outstanding;
        public String description;
        public static MotionEvent obtain(long down, long at, int action, int count, PointerProperties[] pp,
                PointerCoords[] pc, int meta, int buttons, float dx, float dy, int device, int edges, int source, int flags) {
            if (source != InputDevice.SOURCE_TOUCHSCREEN || count == 0 || count > 10) throw new AssertionError();
            MotionEvent event = new MotionEvent();
            event.description = down + ":" + at + ":" + (action & 255) + "/" + (action >> 8);
            for (int i = 0; i < count; i++) {
                if (pp[i].toolType != TOOL_TYPE_FINGER) throw new AssertionError();
                event.description += " " + pp[i].id + "@" + (int)pc[i].x;
            }
            outstanding++;
            return event;
        }
        public void recycle() { outstanding--; }
    """,
    "app.Activity": """
        public final android.view.Window window = new android.view.Window();
        public android.view.Window getWindow() { return window; }
        public boolean focused = true;
        public boolean hasWindowFocus() { return focused; }
        public boolean isFinishing() { return false; }
        public boolean isDestroyed() { return false; }
        public final java.util.List<String> events = new java.util.ArrayList<>();
        public boolean dispatchTouchEvent(android.view.MotionEvent event) { events.add(event.description); return true; }
    """,
}
HOST = """
package com.cocos.game;
import android.app.Activity;
import android.os.Handler;
import android.view.MotionEvent;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

public class TouchHost {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    static JSONObject contact(int id, int start, int end, int from, int to) {
        return new JSONObject().put("id", id).put("points", new JSONArray()
            .put(new JSONObject().put("ms", start).put("x", from).put("y", 1200))
            .put(new JSONObject().put("ms", end).put("x", to).put("y", 1200)));
    }
    static JSONObject args(JSONObject... contacts) {
        return new JSONObject().put("contacts", new JSONArray(Arrays.asList(contacts)));
    }
    static void expect(Activity a, String... events) {
        if (!a.events.equals(Arrays.asList(events))) throw new AssertionError(a.events);
        check(MotionEvent.outstanding == 0 && a.window.view.observer.listener == null);
    }
    static void blocked(JSONObject args) throws Exception {
        Activity a = new Activity();
        try { Rm64DevTouch.play(a,args); throw new AssertionError("accepted invalid gesture"); }
        catch (IllegalArgumentException | IllegalStateException expected) { expect(a); }
    }
    public static void main(String[] ignored) throws Exception {
        Activity a = new Activity();
        JSONObject result = Rm64DevTouch.play(a, args(contact(9,0,16,8,8), contact(9,16,32,6,6),
                contact(1,0,48,2,2), contact(31,64,96,4,8)));
        check(result.getInt("maxPointers") == 2 && result.getInt("events") == 10);
        expect(a,"100:100:0/0 9@8", "100:100:5/1 9@8 1@2", "100:116:6/0 9@8 1@2",
                "100:116:5/1 1@2 9@6", "100:132:6/1 1@2 9@6", "100:148:1/0 1@2",
                "164:164:0/0 31@4", "164:180:2/0 31@6", "164:196:2/0 31@8", "164:196:1/0 31@8");
        JSONObject[] ten = new JSONObject[10];
        for (int i=0; i<10; i++) ten[i] = contact(i,0,30,1,1);
        check(Rm64DevTouch.play(new Activity(),args(ten)).getInt("maxPointers") == 10);
        JSONObject[] eleven = Arrays.copyOf(ten,11);
        eleven[10] = contact(10,10,50,1,1);
        blocked(args(eleven));
        blocked(args(ten[0], contact(0,29,80,1,1)));
        blocked(args(ten[0], contact(1,60,80,1,1000)));
        blocked(args(contact(0,10,10,1,1)));
        blocked(args(contact(0,0,15001,1,1)));
        blocked(args(contact(32,0,50,1,1)));
        Activity loss = new Activity();
        Handler.beforeTick = () -> loss.window.view.observer.listener.onWindowFocusChanged(false);
        try { Rm64DevTouch.play(loss,args(ten[0],ten[1])); throw new AssertionError(); }
        catch (IllegalStateException expected) {
            expect(loss,"100:100:0/0 0@1","100:100:5/1 0@1 1@1","100:116:3/0 0@1 1@1");
        }
        Activity resize = new Activity();
        Handler.beforeTick = () -> resize.window.view.width--;
        try { Rm64DevTouch.play(resize,args(ten[0])); throw new AssertionError(); }
        catch (IllegalStateException expected) { expect(resize,"100:100:0/0 0@1","100:116:3/0 0@1"); }
        Activity stale = new Activity();
        try {
            Rm64DevTouch.play(stale,args(ten[0],ten[1]),() -> stale.events.isEmpty());
            throw new AssertionError();
        } catch (IllegalStateException expected) { expect(stale,"100:100:0/0 0@1","100:100:3/0 0@1"); }
        System.out.println("PASS dev multiTouch pointer order, ID reuse, limits, movement, focus, window and session cancellation");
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
        sources = [SOURCE, out / "TouchHost.java"]
        sources[1].write_text(HOST, encoding="utf-8")
        for qualified, body in STUBS.items():
            package, name = qualified.split(".")
            stub = out / (name + ".java")
            stub.write_text(f"package android.{package}; public class {name} {{ {body} }}", encoding="utf-8")
            sources.append(stub)
        subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8",
                        "-cp", args.json_jar, "-d", out, *sources], check=True)
        subprocess.run(["java", "-cp", os.pathsep.join(map(str, [out, args.json_jar])),
                        "com.cocos.game.TouchHost"], check=True, timeout=10)


if __name__ == "__main__":
    main()
