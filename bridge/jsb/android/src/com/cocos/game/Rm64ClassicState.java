package com.cocos.game;

import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

/** Per-session input timeline and transitions driven by Classic native snapshots.
 * The Android owner serializes entry points and owns native handles and teardown. */
abstract class Rm64ClassicState {
    private static final String TAG = "RM64Classic";
    static final int SNAPSHOT = 0, START = Rm64ClassicPlayback.START, STEP = 2, PAUSE = 3, RESUME = 4, ST = 5,
            FULL_COMBO = 6, QUIT = 7, MEDIA_FAILURE = 8;
    static final int DOWN = 0, MOVE = 1, UP = 2, CANCEL_ALL = 3;
    static final int PLAYING = 2, PAUSED = 3, COMPLETED = 4, FAILED = 5;
    static final int ST_MANUAL = 2;
    static final int[] NO_EDGES = new int[0];
    static final long[] NO_STAMPS = new long[0];

    final long id;
    final Rm64ClassicPlayback playback = new Rm64ClassicPlayback();
    final ArrayList<Edge> input = new ArrayList<>();
    final Touches touches = new Touches();
    final Touches resumeTouches = new Touches();
    long resumeDeadlineUs;
    int[] resumeContacts = NO_EDGES;
    Rm64ClassicLibrary.Chart chart;
    Rm64ClassicRecords records;
    Rm64RoundMedia media;
    Rm64ClassicCueAudio cues;
    Rm64ClassicFrame core;
    boolean nativeOpen, manualSuperTimeReady;
    String state = "loading";

    Rm64ClassicState(long id) { this.id = id; }

    abstract Rm64ClassicFrame step(int command, long hostUs, int[] edges, long[] stamps) throws JSONException;
    abstract void failed(String context, Throwable failure);
    abstract void stop(boolean keepResultCues);

    void trace(String message) { Log.i(TAG, message); }

    static long nowUs() { return System.nanoTime() / 1000; }

    // MotionEvent samples use uptime in milliseconds. Translate their age into
    // the host clock without rewinding the last native frame or queued input.
    final long sampleTimeUs(long eventMs, long uptimeMs, long receivedUs) {
        long floor = input.isEmpty() ? core.optLong("hostUs") : input.get(input.size() - 1).at;
        long sampled = receivedUs - Math.max(0, uptimeMs - eventMs) * 1000;
        return Math.max(floor, sampled);
    }

    final void startPlayback(int command) {
        state = "starting";
        try {
            playback.start(media, command, records);
        } catch (IOException | JSONException failure) {
            records.pkCancelReason = "native_failed";
            failed("PK 开始事实无法保存", failure);
        }
    }

    final void acceptPlaybackOrigin(long request, long originUs) throws JSONException {
        int command = playback.acceptOrigin(request, originUs);
        if (command == 0) return;
        if (command == START) records.started = System.currentTimeMillis();
        // Keep touches after real output began while its timestamp was settling.
        discardInputBefore(originUs, command == RESUME);
        apply(command, originUs);
    }

    static final class Edge {
        final int id, action, lane;
        final long at;
        Edge(int id, int action, int lane, long at) {
            this.id = id;
            this.action = action;
            this.lane = lane;
            this.at = at;
        }
    }

    /** Local input projection and the display state of edges accepted by this round. */
    static class Touches {
        // 1.8.4-personal old judgement rectangles (0x5088B8 / 0x508918 / 0x508978).
        private static final int[][] INNER_EDGES = {
            {260, 480, 703}, {206, 388, 570, 753}, {176, 327, 480, 629, 782},
        };
        private final HashMap<Integer, Integer> contacts = new HashMap<>();
        private final HashSet<Integer> uiContacts = new HashSet<>();

        static boolean controlHit(float left, float top, float right, float bottom, float x, float y) {
            return x >= 0 && x < 1 && y >= 0 && y <= 1 &&
                    x >= left && x < right && y >= top && y < bottom;
        }

        static boolean validRect(float left, float top, float right, float bottom) {
            return left < right && top < bottom && !Float.isInfinite(right - left) && !Float.isInfinite(bottom - top);
        }

        boolean belongsToUi(int id, int action, boolean uiButtonHit) {
            if (action == DOWN && uiButtonHit) uiContacts.add(id);
            return action == UP ? uiContacts.remove(id) : uiContacts.contains(id);
        }

        void cancelUi() { uiContacts.clear(); }

        static int laneAt(int keys, float left, float top, float right, float bottom, float x, float y) {
            if (!(x >= left && x < right && x >= 0 && x < 1 && y >= top && y <= bottom && y >= 0 && y <= 1)) return -1;
            final int[] edges = INNER_EDGES[keys - 4];
            final float width = right - left;
            for (int lane = 0; lane < edges.length; ++lane) {
                if (x < left + width * (edges[lane] / 960f)) return lane;
            }
            return edges.length;
        }

        void accept(int[] edges) {
            for (int i = 0; i < edges.length; i += 3) {
                final int id = edges[i], action = edges[i + 1], lane = edges[i + 2];
                accept(id, action, lane);
            }
        }

        void accept(int id, int action, int lane) {
            switch (action) {
                case DOWN: contacts.putIfAbsent(id, lane); break;
                case MOVE: if (lane >= 0) contacts.replace(id, lane); break;
                case UP: contacts.remove(id); break;
                case CANCEL_ALL: contacts.clear(); break;
            }
        }

        void copyFrom(Touches source) {
            clear();
            contacts.putAll(source.contacts);
        }

        void retainResumeContact(int id, int action, int lane) {
            if (action == UP || (action == MOVE && lane >= 0 && contacts.getOrDefault(id, -1) != lane)) contacts.remove(id);
        }

        int[] resumeEdges() {
            return contacts.entrySet().stream().filter(contact -> contact.getValue() >= 0)
                    .sorted(java.util.Map.Entry.comparingByKey())
                    .flatMapToInt(contact -> java.util.stream.IntStream.of(contact.getKey(), DOWN, contact.getValue()))
                    .toArray();
        }

        int heldMask() {
            int mask = 0;
            for (int lane : contacts.values()) if (lane >= 0) mask |= 1 << lane;
            return mask;
        }

        void clear() {
            contacts.clear();
            cancelUi();
        }
    }

    final void discardInputBefore(long hostUs, boolean resuming) {
        int first = 0;
        while (first < input.size() && input.get(first).at < hostUs) {
            final Edge edge = input.get(first++);
            if (resuming) {
                // A held contact must survive the gap until the core actually resumes.
                if (edge.action == CANCEL_ALL) resumeTouches.clear();
                else resumeTouches.retainResumeContact(edge.id, edge.action, edge.lane);
            }
        }
        if (resuming) resumeContacts = resumeTouches.resumeEdges();
        input.subList(0, first).clear();
    }

    final void advancePlaying() throws JSONException {
        final long now = nowUs();
        final long zero = prerollZeroHostUs();
        if (now < zero) {
            apply(STEP, now);
            return;
        }

        // Drain negative-time input, then freeze exactly at chart zero. Following a
        // playing snapshot at zero would start audio before its output anchor.
        apply(STEP, zero - 1);
        if (!"playing".equals(state)) return;
        final boolean focused = Rm64GameplayOwner.CURRENT.focused();
        freeze(zero, focused);
        if ("pausing".equals(state) && focused) startPlayback(RESUME);
        else input.clear();
    }

    final long prerollZeroHostUs() throws JSONException {
        final long chartUs = core.getLong("chartUs");
        return chartUs < 0 ? core.getLong("hostUs") - chartUs : Long.MAX_VALUE;
    }

    final void pause(boolean preserveContacts) throws JSONException {
        final long now = nowUs();
        final long zero = prerollZeroHostUs();
        apply(STEP, now >= zero ? zero - 1 : now);
        if (!"playing".equals(state)) return;
        if (cues != null) cues.stopAll();
        final boolean retain = preserveContacts && Rm64GameplayOwner.CURRENT.focused();
        freeze(zero == Long.MAX_VALUE ? nowUs() : Math.min(now, zero), retain);
        // A release queued after the zero boundary still cancels a saved regrip.
        discardInputBefore(Long.MAX_VALUE, now >= zero && retain);
    }

    final void freeze(long hostUs, boolean preserveContacts) throws JSONException {
        if (preserveContacts) resumeTouches.copyFrom(touches);
        apply(PAUSE, hostUs);
    }

    final void apply(int command) throws JSONException {
        apply(command, nowUs());
    }

    final void apply(int command, long hostUs) throws JSONException {
        if (!nativeOpen) throw new IllegalStateException("经典原生会话没有打开");
        final int priorHands = command == RESUME ? core.getJSONArray("holdEffects").length() : 0;
        final int priorRepairs = command == RESUME ? roleRepairRemaining(core) : 0;
        final int priorEnding = core.getInt("ending");
        final int priorSuperTimeStarts = core.getJSONObject("st").getInt("starts");
        int count = 0;
        if (command == STEP) {
            while (count < input.size() && input.get(count).at <= hostUs) ++count;
        }
        final int[] edges = command == RESUME ? resumeContacts : count == 0 ? NO_EDGES : new int[count * 3];
        final long[] stamps = edges.length == 0 ? NO_STAMPS : new long[edges.length / 3];
        if (command == RESUME) {
            java.util.Arrays.fill(stamps, hostUs);
            resumeContacts = NO_EDGES;
            resumeDeadlineUs = 0;
            resumeTouches.clear();
            touches.clear();
        }
        for (int i = 0; i < count; ++i) {
            final Edge edge = input.get(i);
            edges[i * 3] = edge.id;
            edges[i * 3 + 1] = edge.action;
            edges[i * 3 + 2] = edge.lane;
            stamps[i] = edge.at;
        }
        if (command == STEP) input.subList(0, count).clear();
        try {
            core = step(command, hostUs, edges, stamps);
        } catch (RuntimeException failure) {
            failed("经典原生操作失败", failure);
            return;
        }
        playback.follow(media, id, core);
        final int phase = core.getInt("phase");
        final JSONObject superTime = core.getJSONObject("st");
        manualSuperTimeReady = phase == PLAYING && superTime.getInt("mode") == ST_MANUAL &&
                superTime.getBoolean("ready");
        if (phase != PLAYING) touches.clear();
        if (phase == PLAYING) {
            if (cues != null && superTime.getInt("starts") > priorSuperTimeStarts) cues.playSuperTime();
            if (cues != null && priorEnding == 0 && core.getInt("ending") == 1) cues.playAllCombo();
            if (command == STEP || command == RESUME) touches.accept(edges);
            state = "playing";
            if (command == START && records.onlineIntent != null) records.markOnlineBegin(core);
        } else if (phase == PAUSED) {
            state = "pausing";
        } else if (phase == COMPLETED) {
            state = "result";
            records.played = Math.max(records.started, System.currentTimeMillis());
            final JSONObject result = core.getJSONObject("result");
            trace("result round=" + id + " score=" + result.getLong("score"));
            records.save(core, chart);
            if (cues != null) cues.stopAll();
            stop(true);
        } else if (phase == FAILED) {
            records.saveInterrupted(core);
            state = "failed";
            stop(false);
        } else if (command == QUIT) {
            records.saveInterrupted(core);
            state = "quit";
            stop(false);
        }
        if (command == PAUSE || command == RESUME) {
            trace("hold round=" + id + " command=" + command
                    + " candidates=" + edges.length / 3 + " before=" + priorHands
                    + " active=" + core.getJSONArray("holdEffects")
                    + " repairsSpent=" + (command == RESUME ? priorRepairs - roleRepairRemaining(core) : 0));
        }
        if (command != STEP || phase != PLAYING) {
            trace("transition round=" + id + " command=" + command + " state=" + state
                    + " chartUs=" + core.getLong("chartUs"));
        }
    }

    private static int roleRepairRemaining(JSONObject core) throws JSONException {
        final JSONArray skills = core.getJSONArray("roleSkills");
        for (int i = 0; i < skills.length(); ++i) {
            final JSONObject skill = skills.getJSONObject(i);
            final int id = skill.getInt("id");
            if (id == 10 || id == 20) return skill.getInt("remaining");
        }
        return 0;
    }
}
