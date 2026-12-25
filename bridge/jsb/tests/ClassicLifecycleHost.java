package com.cocos.game;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Synthetic native replies exercise Android orchestration without a media device or network. */
public final class ClassicLifecycleHost {
    private static void check(boolean value, String operation) {
        if (!value) throw new AssertionError(operation);
    }

    private static final class State extends Rm64ClassicState {
        final ArrayDeque<Runnable> writes = new ArrayDeque<>();
        int phase = PLAYING;
        int[] sent;
        long[] times;
        boolean stopped, keepCues;

        State() throws JSONException {
            super(17);
            nativeOpen = true;
            records = new Rm64ClassicRecords(id, new UUID(0, id).toString(), null, null, 0, null, writes::add, this);
            core = frame(0);
        }

        Rm64ClassicFrame frame(long time) throws JSONException {
            return Rm64ClassicFrame.decode(id, "{\"roundId\":\"17\",\"st\":{\"mode\":2,\"ready\":true,\"starts\":0},"
                    + "\"ending\":0,\"holdEffects\":[],\"roleSkills\":[],\"chartUs\":" + time
                    + ",\"phase\":" + phase + ",\"result\":{\"eligible\":true,\"score\":600,\"roleId\":0,"
                    + "\"roleLevel\":0,\"outcome\":0},\n\"notes\":[]}");
        }

        @Override Rm64ClassicFrame step(int command, long hostUs, int[] edges, long[] stamps) throws JSONException {
            sent = edges;
            times = stamps;
            return frame(hostUs);
        }

        @Override void stop(boolean retain) { stopped = true; keepCues = retain; }
        @Override void failed(String context, Throwable failure) { throw new AssertionError(context, failure); }
        @Override void trace(String message) {}
    }

    private static void samples() throws Exception {
        State s = new State();
        s.core.put("hostUs", 50_000L);
        check(s.sampleTimeUs(72, 100, 100_750) == 72_750, "preserve batched sample age");
        check(s.sampleTimeUs(45, 100, 100_750) == 50_000, "cannot rewind a committed frame");
        s.input.add(new State.Edge(5, State.DOWN, 1, 73_500));
        check(s.sampleTimeUs(72, 100, 100_750) == 73_500, "cannot precede a queued pointer");
        check(s.sampleTimeUs(101, 100, 100_750) == 100_750, "cannot project into the future");
        s.input.add(new State.Edge(5, State.MOVE, 2, s.sampleTimeUs(80, 100, 100_750)));
        s.input.add(new State.Edge(5, State.MOVE, 1, s.sampleTimeUs(95, 100, 100_750)));
        s.apply(State.STEP, 100_750);
        check(Arrays.equals(s.times, new long[]{73_500, 80_750, 95_750})
                && Arrays.equals(s.sent, new int[]{5, State.DOWN, 1, 5, State.MOVE, 2, 5, State.MOVE, 1}),
                "both legs of a batched turn reach the native step");
    }

    private static void playback() throws Exception {
        State s = new State();
        long request = s.playback.begin(State.START);
        s.input.add(new State.Edge(1, State.DOWN, 0, 9));
        s.input.add(new State.Edge(2, State.DOWN, 1, 10));
        s.input.add(new State.Edge(3, State.DOWN, 2, 11));
        s.acceptPlaybackOrigin(request - 1, 10);
        s.acceptPlaybackOrigin(request, -1);
        check(s.records.started == 0 && s.input.size() == 3, "ignore stale and unsettled anchors");
        s.acceptPlaybackOrigin(request, 10);
        check(s.records.started > 0 && s.input.size() == 2, "keep input from actual output start");
        s.acceptPlaybackOrigin(request, 12);
        check(s.input.size() == 2, "consume an anchor only once");
        s.apply(State.STEP, 10);
        check(Arrays.equals(s.sent, new int[]{2, State.DOWN, 1}) && s.times[0] == 10, "step inclusive boundary");
        check(s.input.size() == 1 && s.touches.heldMask() == 2, "defer future edge");
        s.phase = State.PAUSED;
        s.freeze(10, true);
        check(s.state.equals("pausing") && s.touches.heldMask() == 0, "pause clears live touches");
        check(!s.playback.paused(request - 1, 10, 10, "PAUSED") && !s.playback.paused(request, 9, 10, "PAUSED")
                && s.playback.paused(request, 10, 10, "WAITING_FOR_ZERO"), "pause request and clock");
        s.phase = State.PLAYING;
        request = s.playback.begin(State.RESUME);
        s.resumeDeadlineUs = 25;
        s.acceptPlaybackOrigin(request, 25);
        check(s.resumeDeadlineUs == 0 && s.times[0] == 25 && s.touches.heldMask() == 2, "restore only held input");
        s.phase = State.COMPLETED;
        s.apply(State.STEP, 50);
        check(s.stopped && s.keepCues && "result".equals(s.state) && s.writes.size() == 1, "local completion");
        s.records.save(s.core, null);
        check(s.writes.size() == 1, "no duplicate pending submission");

        s = new State();
        request = s.playback.begin(State.START);
        s.playback.close(null, s.records);
        s.nativeOpen = false;
        s.acceptPlaybackOrigin(request, 20);
        check(s.records.started == 0 && s.writes.isEmpty(), "late audio callback after close");
    }

    private static Rm64OnlineResultOutbox.RunIntent intent(String run) throws Exception {
        String id = new UUID(0, 22).toString();
        JSONObject selected = new JSONObject().put("catalogRevision", 0).put("songId", id)
                .put("songVersionId", id).put("chartId", id).put("chartRevision", String.format("%064x", 0))
                .put("keys", 4).put("difficulty", "ez").put("platform", "android").put("clientVersion", "test")
                .put("scoringProfile", "test").put("judgementMode", "test").put("roleKey", "none")
                .put("nativeRoleId", 0).put("roleLevel", 0);
        return new Rm64OnlineResultOutbox.RunIntent(new Rm64OnlineResultOutbox.Key(id, id, run), selected, "host");
    }

    private static void results() throws Exception {
        State s = new State();
        s.records.onlineIntent = intent(s.records.run);
        s.records.saveInterrupted(s.core);
        check(s.writes.isEmpty(), "cancel before start cannot freeze result");
        s.records.cancelBeforeBegin();
        s.records.cancelBeforeBegin();
        check(s.writes.size() == 1 && s.records.onlineIntent == null, "cancel exactly once");

        s = new State();
        s.records.started = 25;
        s.records.onlineIntent = intent(s.records.run);
        s.core.getJSONObject("result").put("roleId", 1017);
        s.records.saveInterrupted(s.core);
        check(s.writes.isEmpty() && "save-failed".equals(s.records.record), "reject role mismatch");
        s.core.getJSONObject("result").put("roleId", 0);
        s.records.saveInterrupted(s.core);
        s.records.saveInterrupted(s.core);
        check(s.writes.size() == 1 && "saving".equals(s.records.record), "single online retry");

        s = new State();
        s.phase = State.FAILED;
        s.apply(State.MEDIA_FAILURE, 50);
        check(s.stopped && !s.keepCues && "failed".equals(s.state) && s.writes.isEmpty(), "pre-start media failure");
    }

    public static void main(String[] args) throws Exception {
        samples();
        playback();
        results();
        System.out.println("PASS Classic playback, input timing and result coordination");
    }
}
