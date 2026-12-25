package com.cocos.game;

import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** Audio command ownership. Output timestamps apply only to the matching request. */
final class Rm64ClassicPlayback {
    private static final String TAG = "RM64Classic";
    static final int START = 1;
    private long playbackRequest;
    private int pendingPlayback;
    private String reportedAudioState;
    private long reportedAudioHost;

    long begin(int command) {
        pendingPlayback = command;
        return ++playbackRequest;
    }

    void start(Rm64RoundMedia media, int command, Rm64ClassicRecords records) throws IOException, JSONException {
        final long request = begin(command);
        if (records.pk == null || command != START) media.startPlayback(request);
        else {
            records.pk.requestingAudio();
            media.startPlayback(request, chartUs -> {
                try { records.pk.music(System.currentTimeMillis(), chartUs); }
                catch (IOException | JSONException failure) {
                    records.pkMusicUncertain = true;
                    throw new IllegalStateException("PK 音轨事实未能写入", failure);
                }
            });
        }
    }

    boolean awaitingStart() { return pendingPlayback == START; }

    void cancel(Rm64RoundMedia media) {
        pendingPlayback = 0;
        media.cancelPlayback(++playbackRequest);
    }

    int acceptOrigin(long request, long originUs) {
        if (request != playbackRequest || originUs < 0) return 0;
        int command = pendingPlayback;
        pendingPlayback = 0;
        return command;
    }

    boolean paused(long request, long hostUs, long clockUs, String audioState) {
        return request == playbackRequest && hostUs >= clockUs &&
                ("PAUSED".equals(audioState) || "WAITING_FOR_ZERO".equals(audioState) || "ENDED".equals(audioState));
    }

    static boolean ready(String audioState) {
        return "READY".equals(audioState) || "WAITING_FOR_ZERO".equals(audioState);
    }

    void follow(Rm64RoundMedia media, long id, JSONObject core) throws JSONException {
        if (media != null) media.follow(id, core.getLong("generation"), core.getLong("hostUs"),
                core.getLong("chartUs"), core.getInt("phase"), core.getInt("rateNumerator"));
    }

    void report(long id, Rm64RoundMedia.Status media) {
        if (!media.audioState.equals(reportedAudioState) ||
                (media.audio != null && media.audio.hostUs - reportedAudioHost >= 5_000_000)) {
            reportedAudioState = media.audioState;
            if (media.audio != null) reportedAudioHost = media.audio.hostUs;
            Log.i(TAG, "audio round=" + id + " state=" + media.audioState + " seeks=" + media.audioSeeks
                    + (media.audio == null ? "" : " ptsUs=" + media.audio.actualPtsUs + " driftUs=" + media.audio.driftUs
                    + " anchor=" + media.audio.hasAnchor));
        }
    }

    void close(Rm64RoundMedia media, Rm64ClassicRecords records) {
        pendingPlayback = 0;
        if (media != null) media.close(records.pk == null ? null : records.beginMediaDrain());
    }
}
