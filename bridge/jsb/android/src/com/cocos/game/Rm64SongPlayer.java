package com.cocos.game;

import android.annotation.TargetApi;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaTimestamp;
import android.media.PlaybackParams;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * One song, owned by the orchestrator's Looper HandlerThread. Construction, calls
 * and listener delivery all belong to that thread. Commands require ready(); the
 * orchestrator waits for seeked() before issuing another seek or play command.
 * Requires API 23; the app's API 21 minimum does not imply song-rate support.
 */
@TargetApi(23)
public final class Rm64SongPlayer implements AutoCloseable {
    public interface Listener {
        void ready(long durationUs);
        void seeked(long commandId);
        void completed();
        void failed(String detail);
    }

    public static final class Position {
        public final long ptsUs;
        public final long hostUs;
        public final float rate;
        public final boolean hasAnchor;

        public Position(long ptsUs, long hostUs, float rate, boolean hasAnchor) {
            this.ptsUs = ptsUs;
            this.hostUs = hostUs;
            this.rate = rate;
            this.hasAnchor = hasAnchor;
        }
    }

    private final MediaPlayer player;
    private final Listener listener;
    private boolean prepared;
    private boolean playing;
    private boolean closed;
    private boolean seekPending;
    private long seekCommandId;
    private long durationUs;
    private float playbackRate = 1.0f;

    public Rm64SongPlayer(File source, boolean muted, Listener listener) throws IOException {
        if (Build.VERSION.SDK_INT < 23) {
            throw new IOException("Song audio playback requires Android API 23 or newer");
        }
        this.listener = java.util.Objects.requireNonNull(listener, "listener");
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setOnPreparedListener(mp -> {
                if (closed) return;
                long duration;
                try {
                    duration = mp.getDuration() * 1000L;
                } catch (IllegalStateException e) {
                    fail("prepare duration", e);
                    return;
                }
                durationUs = duration;
                prepared = true;
                this.listener.ready(durationUs);
            });
            player.setOnSeekCompleteListener(mp -> {
                if (closed || !seekPending) return;
                long commandId = seekCommandId;
                seekPending = false;
                this.listener.seeked(commandId);
            });
            player.setOnCompletionListener(mp -> {
                if (closed) return;
                playing = false;
                this.listener.completed();
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (!closed) fail("MediaPlayer error what=" + what + " extra=" + extra);
                // Consume the error so Android does not also deliver completion.
                return true;
            });
            player.setVolume(muted ? 0.0f : 1.0f, muted ? 0.0f : 1.0f);
            // MediaPlayer duplicates the FD; the Java stream need not survive prepareAsync.
            try (FileInputStream input = new FileInputStream(source)) {
                player.setDataSource(input.getFD());
            }
            player.prepareAsync();
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
    }

    public void seek(long targetUs, long commandId) {
        requireReady();
        if (seekPending) throw new IllegalStateException("A song seek is already pending");
        if (targetUs < 0 || targetUs > durationUs) {
            throw new IllegalArgumentException("Song seek is outside the media duration: " + targetUs);
        }
        seekPending = true;
        seekCommandId = commandId;
        try {
            // Both Android overloads take milliseconds, including the long overload.
            long targetMs = targetUs / 1000L;
            if (Build.VERSION.SDK_INT >= 26) {
                player.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST);
            } else {
                player.seekTo((int) targetMs);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            fail("seek command=" + commandId, e);
        }
    }

    public void play(int rateNumerator) {
        requireReady();
        if (seekPending) throw new IllegalStateException("Wait for song seek completion before play");
        if (rateNumerator != 1 && rateNumerator != 2 && rateNumerator != 4) {
            throw new IllegalArgumentException("Song rate numerator must be 1, 2 or 4");
        }
        float rate = rateNumerator / 2.0f;
        try {
            PlaybackParams requested = new PlaybackParams()
                .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL)
                .setPitch(1.0f).setSpeed(rate);
            // On a prepared player nonzero speed is itself the start/resume command.
            player.setPlaybackParams(requested);
            PlaybackParams actual = player.getPlaybackParams();
            if (actual.getSpeed() != rate || actual.getPitch() != 1.0f) {
                fail("Unsupported song playback speed=" + rate + " pitch=1.0");
                return;
            }
            playbackRate = rate;
            playing = true;
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            fail("play speed=" + rate + " pitch=1.0", e);
        }
    }

    public void pause() {
        if (closed || !prepared || !playing) return;
        try {
            player.pause();
            playing = false;
        } catch (IllegalStateException e) {
            fail("pause", e);
        }
    }

    public Position position() {
        requireReady();
        try {
            MediaTimestamp timestamp = player.getTimestamp();
            if (timestamp != null && !seekPending) {
                return new Position(timestamp.getAnchorMediaTimeUs(),
                    timestamp.getAnchorSytemNanoTime() / 1000L,
                    timestamp.getMediaClockRate(), true);
            }
            long beforeNs = System.nanoTime();
            long ptsUs = player.getCurrentPosition() * 1000L;
            long afterNs = System.nanoTime();
            // Sample only: this is not an audio presentation clock anchor.
            return new Position(ptsUs, (beforeNs + (afterNs - beforeNs) / 2L) / 1000L,
                playing ? playbackRate : 0.0f, false);
        } catch (IllegalStateException e) {
            fail("position", e);
            throw e;
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        prepared = false;
        playing = false;
        seekPending = false;
        player.setOnPreparedListener(null);
        player.setOnSeekCompleteListener(null);
        player.setOnCompletionListener(null);
        player.setOnErrorListener(null);
        player.release();
    }

    private void requireReady() {
        if (closed || !prepared) throw new IllegalStateException("Song player is not ready or is closed");
    }

    private void fail(String operation, RuntimeException error) {
        fail(operation + ": " + error.getClass().getSimpleName() + ": " + error.getMessage());
    }

    private void fail(String detail) {
        if (closed) return;
        close();
        listener.failed(detail);
    }
}
