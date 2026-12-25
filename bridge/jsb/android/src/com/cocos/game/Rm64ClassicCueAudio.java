package com.cocos.game;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.util.Log;

import java.io.IOException;

/** Short cues owned by one Classic round. The song transport is independent. */
final class Rm64ClassicCueAudio {
    private static final String TAG = "RM64ClassicCue";
    private enum Cue {
        RESUME(12, "start_time.wav"), SUPER_TIME(39, "supertime.wav"),
        ALL_COMBO(21, "allcombo.wav"), RESULT_TICK(11, "result_score.wav"), RESULT_RATING(9, "result_appraisal.wav");

        final int key;
        final String file;
        Cue(int key, String file) { this.key = key; this.file = file; }
    }
    private static final Cue[] CLIPS = Cue.values();
    private final SoundPool pool;
    private final long round;
    private final int[] samples = new int[CLIPS.length], streams = new int[CLIPS.length];
    private final boolean[] ready = new boolean[CLIPS.length];
    private boolean closed;

    Rm64ClassicCueAudio(AssetManager assets, long round) throws IOException {
        this.round = round;
        final AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        pool = new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build();
        pool.setOnLoadCompleteListener((soundPool, sample, status) -> loaded(sample, status));
        try {
            synchronized (this) {
                for (Cue cue : CLIPS) samples[cue.ordinal()] = load(assets, "rm64/classic-sound/" + cue.file);
            }
        } catch (IOException | RuntimeException error) {
            close();
            throw error;
        }
    }

    private int load(AssetManager assets, String path) throws IOException {
        try (AssetFileDescriptor file = assets.openFd(path)) {
            final int sample = pool.load(file, 1);
            if (sample == 0) throw new IOException("不能加载经典音效 " + path);
            return sample;
        }
    }

    private synchronized void loaded(int sample, int status) {
        if (closed) return;
        if (status != 0) {
            Log.w(TAG, "load failed round=" + round + " sample=" + sample + " status=" + status);
            return;
        }
        for (int i = 0; i < samples.length; ++i) if (sample == samples[i]) ready[i] = true;
    }

    private void play(Cue cue) {
        stop(cue);
        final int index = cue.ordinal();
        final int stream = ready[index] ? pool.play(samples[index], 1f, 1f, 1, 0, 1f) : 0;
        streams[index] = stream;
        if (stream == 0) Log.w(TAG, "cue unavailable round=" + round + " key=" + cue.key + " loaded=" + ready[index]);
        else if (cue != Cue.RESULT_TICK) Log.i(TAG, "play round=" + round + " key=" + cue.key + " stream=" + stream);
    }

    private void stop(Cue cue) {
        final int index = cue.ordinal();
        if (streams[index] != 0) pool.stop(streams[index]);
        streams[index] = 0;
    }

    synchronized void playResume() { play(Cue.RESUME); }
    synchronized void playSuperTime() { play(Cue.SUPER_TIME); }
    synchronized void playAllCombo() { play(Cue.ALL_COMBO); }
    synchronized void playResultTick() { play(Cue.RESULT_TICK); }

    synchronized void playResultRating() {
        stop(Cue.RESULT_TICK);
        play(Cue.RESULT_RATING);
    }

    synchronized void stopResume() { stop(Cue.RESUME); }

    synchronized void stopResult() {
        stop(Cue.RESULT_TICK);
        stop(Cue.RESULT_RATING);
    }

    synchronized void stopAll() {
        for (Cue cue : CLIPS) stop(cue);
    }

    synchronized void close() {
        closed = true;
        pool.release();
    }
}
