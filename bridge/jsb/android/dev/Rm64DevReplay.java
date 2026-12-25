package com.cocos.game;

import android.app.Activity;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;

/** One bounded slice of local touch replay. The game remains the sole owner of time and scoring. */
final class Rm64DevReplay {
    private static long current = -1;
    private static final HashSet<Integer> sent = new HashSet<>();

    private static JSONObject point(int ms, double x, double y) throws JSONException {
        return new JSONObject().put("ms", ms).put("x", x).put("y", y);
    }

    static synchronized JSONObject drive(Activity activity, JSONObject args) throws Exception {
        long round = args.getLong("roundId");
        String id = args.getString("id");
        String packet = Rm64ClassicRound.localFrame(round, id);
        JSONObject result = new JSONObject().put("playing", packet != null).put("contacts", 0);
        if (packet == null) return result;
        if (current != round) {
            sent.clear();
            current = round;
        }
        JSONObject frame = new JSONObject(packet), core = frame.getJSONObject("core");
        View window = activity.getWindow().getDecorView();
        int width = window.getWidth(), height = window.getHeight();
        double left = frame.getDouble("left") * width, top = frame.getDouble("top") * height;
        int keys = frame.getInt("keys");
        double lane = (frame.getDouble("right") * width - left) / keys;
        double y = top + (frame.getDouble("bottom") * height - top) * 0.84;
        JSONArray rows = core.getJSONArray("notes"), contacts = new JSONArray();
        ArrayList<JSONArray> notes = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) notes.add(rows.getJSONArray(i));
        notes.sort(Comparator.comparingLong(row -> row.optLong(1)));
        int[] free = new int[10];
        int skipped = 0, truncated = 0;
        long judge = core.getLong("judgeUs") + Rm64ClassicState.nowUs() - core.getLong("hostUs");
        for (JSONArray note : notes) {
            long delta = (note.getLong(1) - judge) / 1000;
            if (delta > 1800) break;
            int index = note.getInt(0);
            if (!sent.add(index)) continue;
            int start = (int) Math.max(0, delta);
            int pointer = 0;
            while (pointer < free.length && free[pointer] > start) pointer++;
            if (delta < -80 || pointer == free.length || contacts.length() >= 256) {
                skipped++;
                continue;
            }
            int kind = note.getInt(3), from = note.getInt(5);
            int to = kind == 1 ? note.getInt(6) : from;
            if (to < 0 || to >= keys) to = from;
            int length = kind == 2 ? (int) Math.max(45, note.getLong(2) / 1000) : 48;
            if (length > 2000 - start) truncated++;
            int end = free[pointer] = Math.min(2000, start + length);
            JSONArray path = new JSONArray().put(point(start, left + (from + .5) * lane, y))
                    .put(point(end, left + (to + .5) * lane, y));
            contacts.put(new JSONObject().put("id", pointer).put("points", path));
        }
        if (contacts.length() > 0) {
            result = Rm64DevTouch.play(activity, new JSONObject().put("contacts", contacts),
                    () -> Rm64ClassicRound.localPlaying(round, id)
                            && window.getWidth() == width && window.getHeight() == height);
        }
        return result.put("playing", true).put("chartUs", core.getLong("chartUs"))
                .put("durationUs", core.getLong("durationUs")).put("skipped", skipped).put("truncated", truncated);
    }
}
