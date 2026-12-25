package com.cocos.game;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Dev-only replay in one focused game window. Only the API worker waits for completion. */
final class Rm64DevTouch implements Runnable, ViewTreeObserver.OnWindowFocusChangeListener {
    private static final int LIMIT_MS = 15000;

    private static int integer(JSONObject obj, String key, int max) throws JSONException {
        Object value = obj.get(key);
        if (!(value instanceof Number)) throw new IllegalArgumentException("Invalid " + key);
        double number = ((Number) value).doubleValue();
        if (number != (int) number || number < 0 || number > max) throw new IllegalArgumentException("Invalid " + key);
        return (int) number;
    }

    private static final class Point {
        final int ms;
        final float x, y;

        Point(JSONObject obj) throws JSONException {
            ms = integer(obj, "ms", LIMIT_MS);
            if (!(obj.get("x") instanceof Number && obj.get("y") instanceof Number))
                throw new IllegalArgumentException("Expected numeric window coordinates");
            x = (float) obj.getDouble("x");
            y = (float) obj.getDouble("y");
        }
    }

    private static final class Contact {
        final int id;
        final Point[] path;
        final MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        final MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        int segment;

        Contact(JSONObject obj, JSONArray points, TreeSet<Integer> times) throws JSONException {
            props.id = id = integer(obj, "id", 31);
            props.toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords.size = coords.pressure = 1;
            path = new Point[points.length()];
            for (int i = 0; i < path.length; i++) {
                Point point = path[i] = new Point(points.getJSONObject(i));
                if (i > 0 && point.ms <= path[i - 1].ms) throw new IllegalArgumentException("Expected increasing ms");
                times.add(point.ms);
            }
            coords.x = path[0].x;
            coords.y = path[0].y;
        }

        int start() { return path[0].ms; }
        int end() { return path[path.length - 1].ms; }

        boolean move(int ms) {
            while (path[segment + 1].ms < ms) segment++;
            Point a = path[segment], b = path[segment + 1];
            float t = (ms - a.ms) / (float) (b.ms - a.ms);
            float x = ms == b.ms ? b.x : a.x + (b.x - a.x) * t;
            float y = ms == b.ms ? b.y : a.y + (b.y - a.y) * t;
            boolean changed = x != coords.x || y != coords.y;
            coords.x = x;
            coords.y = y;
            return changed;
        }
    }

    private final Activity activity;
    private final BooleanSupplier stillCurrent;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final CompletableFuture<Void> done = new CompletableFuture<>();
    private final ArrayList<Contact> contacts = new ArrayList<>(), active = new ArrayList<>();
    private final TreeSet<Integer> times = new TreeSet<>();
    private final MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[10];
    private final MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[10];
    private final int duration;
    private View window;
    private int width, height, next, maxPointers, events;
    private long start, downTime;

    private Rm64DevTouch(Activity activity, JSONArray input, BooleanSupplier stillCurrent) throws JSONException {
        this.activity = activity;
        this.stillCurrent = stillCurrent;
        if (input.length() < 1 || input.length() > 256) throw new IllegalArgumentException("Expected 1..256 contacts");
        int count = 0;
        for (int i = 0; i < input.length(); i++) {
            JSONObject obj = input.getJSONObject(i);
            JSONArray points = obj.getJSONArray("points");
            count += points.length();
            if (points.length() < 2 || count > 1024) throw new IllegalArgumentException("Expected 2+ points each, 1024 total maximum");
            contacts.add(new Contact(obj, points, times));
        }
        contacts.sort(Comparator.comparingInt(Contact::start));
        int[] free = new int[32];
        for (Contact c : contacts) {
            if (free[c.id] > c.start()) throw new IllegalArgumentException("Overlapping pointer id");
            free[c.id] = c.end();
            int pointers = 0;
            for (int end : free) if (end > c.start()) pointers++;
            if (pointers > 10) throw new IllegalArgumentException("More than 10 simultaneous pointers");
            maxPointers = Math.max(pointers, maxPointers);
        }
        duration = times.last();
        for (int ms = times.first() + 16; ms < duration; ms += 16) times.add(ms);
    }

    static JSONObject play(Activity activity, JSONObject args) throws Exception {
        return play(activity, args, () -> true);
    }

    static JSONObject play(Activity activity, JSONObject args, BooleanSupplier stillCurrent) throws Exception {
        Rm64DevTouch replay = new Rm64DevTouch(activity, args.getJSONArray("contacts"), stillCurrent);
        replay.ui.post(replay);
        try {
            replay.done.get(replay.duration + 3000L, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e.getCause().getMessage(), e.getCause());
        } finally {
            if (replay.done.cancel(false)) replay.ui.post(() -> replay.stop(null));
        }
        return new JSONObject().put("dispatched", true).put("contacts", replay.contacts.size())
                .put("events", replay.events).put("maxPointers", replay.maxPointers).put("durationMs", replay.duration);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        if (!focused) stop(new IllegalStateException("Game lost focus"));
    }

    @Override public void run() {
        if (done.isDone()) return;
        try {
            if (window == null) {
                window = activity.getWindow().getDecorView();
                width = window.getWidth();
                height = window.getHeight();
                for (Contact c : contacts) for (Point p : c.path)
                    if (!(p.x >= 0 && p.x < width && p.y >= 0 && p.y < height))
                        throw new IllegalArgumentException("Point outside game window");
                window.getViewTreeObserver().addOnWindowFocusChangeListener(this);
                start = SystemClock.uptimeMillis();
            }
            requireCurrent();
            if (SystemClock.uptimeMillis() >= start + times.first()) frame(times.pollFirst());
            if (done.isDone()) return;
            if (times.isEmpty()) stop(null);
            else ui.postAtTime(this, start + times.first());
        } catch (RuntimeException error) {
            stop(error);
        }
    }

    private void requireCurrent() {
        if (done.isDone() || !activity.hasWindowFocus() || activity.isFinishing() || activity.isDestroyed()
                || !window.isAttachedToWindow() || window != activity.getWindow().getDecorView()
                || width != window.getWidth() || height != window.getHeight() || !stillCurrent.getAsBoolean())
            throw new IllegalStateException("Game window or session changed or lost focus");
    }

    private void frame(int ms) {
        boolean moved = false;
        for (Contact c : active) moved |= c.move(ms);
        if (moved) send(MotionEvent.ACTION_MOVE);
        // Remove after dispatch. The pointer being lifted is still present in its UP event.
        for (int i = active.size() - 1; i >= 0; i--) {
            if (active.get(i).end() != ms) continue;
            requireCurrent();
            send(active.size() == 1 ? MotionEvent.ACTION_UP :
                    MotionEvent.ACTION_POINTER_UP | (i << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
            active.remove(i);
        }
        while (next < contacts.size() && contacts.get(next).start() == ms) {
            requireCurrent();
            int index = active.size();
            if (index == 0) downTime = SystemClock.uptimeMillis();
            active.add(contacts.get(next++));
            send(index == 0 ? MotionEvent.ACTION_DOWN :
                    MotionEvent.ACTION_POINTER_DOWN | (index << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
        }
    }

    private void send(int action) {
        for (int i = 0; i < active.size(); i++) {
            props[i] = active.get(i).props;
            coords[i] = active.get(i).coords;
        }
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, active.size(),
                props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { activity.dispatchTouchEvent(event); events++; }
        finally { event.recycle(); }
    }

    private void stop(RuntimeException error) {
        ui.removeCallbacks(this);
        if (window != null) window.getViewTreeObserver().removeOnWindowFocusChangeListener(this);
        try {
            if (!active.isEmpty()) send(MotionEvent.ACTION_CANCEL);
        } catch (RuntimeException failure) {
            if (error == null) error = failure;
        }
        active.clear();
        if (error == null) done.complete(null);
        else done.completeExceptionally(error);
    }
}
