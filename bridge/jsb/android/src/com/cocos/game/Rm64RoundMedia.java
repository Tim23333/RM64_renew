package com.cocos.game;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Android transport for one Classic round. Follow it with ABI 3 snapshots in command order. */
public final class Rm64RoundMedia implements AutoCloseable {
    private static final String TAG = "RM64RoundMedia";
    private static final long PLAYBACK_ANCHOR_TIMEOUT_US = 2_000_000;
    public static final class Track {
        final String relativePath;
        final Rm64MediaSync.Clip clip;

        public Track(String relativePath, long sourceStartUs, long sourceEndUs, long zeroChartUs, boolean loop) {
            if (relativePath == null || relativePath.isEmpty()) throw new IllegalArgumentException("missing media reference");
            this.relativePath = relativePath;
            this.clip = new Rm64MediaSync.Clip(sourceStartUs, sourceEndUs, zeroChartUs, loop);
        }
    }

    public static final class AudioObservation {
        public final long generation, command, hostUs, targetPtsUs, actualPtsUs, driftUs;
        public final float actualRate;
        public final boolean hasAnchor;

        AudioObservation(Rm64MediaSync.Command sample, long targetPtsUs, Rm64SongPlayer.Position position) {
            generation = sample.clock.generation;
            command = sample.id;
            hostUs = position.hostUs;
            this.targetPtsUs = targetPtsUs;
            actualPtsUs = position.ptsUs;
            driftUs = Rm64MediaSync.audioDriftUs(sample, targetPtsUs, hostUs, actualPtsUs);
            actualRate = position.rate;
            hasAnchor = position.hasAnchor;
        }
    }

    public static final class AudioAlignment {
        public final long generation, command, hostUs, targetPtsUs, actualPtsUs;
        public final boolean hasAnchor;

        AudioAlignment(Rm64MediaSync.Command seek, long targetPtsUs, Rm64SongPlayer.Position position) {
            generation = seek.clock.generation;
            command = seek.id;
            hostUs = position.hostUs;
            this.targetPtsUs = targetPtsUs;
            actualPtsUs = position.ptsUs;
            hasAnchor = position.hasAnchor;
        }
    }

    public static final class VideoFrame {
        public final long generation, command, targetPtsUs, ptsUs, readyHostUs;
        public final int width, height, rotationDegrees, colorStandard, colorRange, colorTransfer;
        private final ByteBuffer image;

        VideoFrame(Request request, Rm64VideoDecoder.Frame frame, Rm64VideoPixels pixels, long readyHostUs) {
            generation = request.command.clock.generation;
            command = request.command.id;
            targetPtsUs = request.ptsUs;
            ptsUs = frame.ptsUs;
            this.readyHostUs = readyHostUs;
            width = pixels.width;
            height = pixels.height;
            rotationDegrees = frame.rotationDegrees;
            colorStandard = frame.colorStandard;
            colorRange = frame.colorRange;
            colorTransfer = frame.colorTransfer;
            image = pixels.data();
        }

        /** Packed display-oriented RGBA8. This read-only buffer outlives the codec buffer. */
        public ByteBuffer rgba() { return image.asReadOnlyBuffer(); }
    }

    public static final class Status {
        public final long round, generation, hostUs, chartUs, audioDurationUs, videoDurationUs;
        public final long audioSeeks, videoSeeks;
        public final long playbackRequest, playbackOriginUs;
        public final boolean closed;
        public final String audioState, audioError, videoError;
        public final AudioObservation audio;
        public final AudioAlignment alignment;
        public final VideoFrame video;

        Status(Rm64RoundMedia owner) {
            final Rm64MediaSync sync = owner.sync;
            final Rm64MediaSync.Clock clock = sync.clock();
            round = owner.round;
            generation = clock == null ? 0 : clock.generation;
            hostUs = clock == null ? 0 : clock.hostUs;
            chartUs = clock == null ? 0 : clock.chartUs;
            audioDurationUs = sync.audioDurationUs();
            videoDurationUs = sync.videoDurationUs();
            audioSeeks = sync.audioSeekCount();
            videoSeeks = owner.videoSeekCount;
            playbackRequest = owner.playbackRequest;
            playbackOriginUs = owner.playbackOriginUs;
            closed = owner.closed.get();
            audioState = closed ? "CLOSED" : sync.audioState().name();
            audioError = sync.audioError();
            videoError = sync.videoError();
            audio = !closed && sync.audioState() == Rm64MediaSync.AudioState.PLAYING && owner.audioObservation != null &&
                    owner.audioObservation.generation == generation ? owner.audioObservation : null;
            alignment = !closed && owner.audioAlignment != null && owner.audioAlignment.command == sync.lastAlignedSeek() ?
                    owner.audioAlignment : null;
            video = closed ? null : owner.videoFrame;
        }
    }

    private static final class Request {
        final Rm64MediaSync.Command command;
        final long ptsUs, stream;
        final boolean reset;

        Request(Rm64MediaSync.Command command, long ptsUs, long stream, boolean reset) {
            this.command = command;
            this.ptsUs = ptsUs;
            this.stream = stream;
            this.reset = reset;
        }
    }

    private final long round;
    private final HandlerThread transportThread;
    private final Handler owner;
    private final ExecutorService decoderThread;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Rm64MediaSync sync;
    private volatile Status status;
    // Decoder members are accessed on its executor. Transport and published state belong to owner.
    private Rm64VideoDecoder decoder;
    private Rm64VideoDecoder.Frame convertedFrame;
    private Rm64VideoPixels convertedPixels;
    private Rm64SongPlayer song;
    private AudioObservation audioObservation;
    private AudioAlignment audioAlignment;
    private Rm64MediaSync.Command requestedAudioSeek;
    private long requestedAudioPtsUs;
    private long playbackRequest, playbackOriginUs = -1;
    private VideoFrame videoFrame;
    private long videoStream, videoSeekCount;
    private boolean videoBusy;
    private Request pending;

    public Rm64RoundMedia(Context context, long round, Track audio, Track video, boolean muted) {
        this(new File(context.getFilesDir(), "library"), round, audio, video, muted);
    }

    Rm64RoundMedia(File root, long round, Track audio, Track video, boolean muted) {
        this.round = round;
        sync = new Rm64MediaSync(round, audio.clip, video == null ? null : video.clip, new Ports());
        transportThread = new HandlerThread("rm64-media");
        transportThread.start();
        owner = new Handler(transportThread.getLooper());
        decoderThread = video == null ? null : Executors.newSingleThreadExecutor(
                task -> new Thread(task, "rm64-video-decode"));
        status = new Status(this);
        owner.post(() -> openAudio(root, audio, muted));
        if (video != null) decoderThread.execute(() -> openVideo(root, video));
    }

    /** Uses the same monotonic epoch as System.nanoTime(), in microseconds. */
    public void follow(long round, long generation, long hostUs, long chartUs, int phase, int rate) {
        final Rm64MediaSync.Clock clock = new Rm64MediaSync.Clock(round, generation, hostUs, chartUs, phase, rate);
        post(() -> {
            if (sync.follow(clock)) publish();
        });
    }

    public Status status() { return status; }

    public void startPlayback(long request) { startPlayback(request, null); }

    void startPlayback(long request, java.util.function.LongConsumer onPlaying) {
        post(() -> {
            playbackRequest = request;
            playbackOriginUs = -1;
            audioObservation = null;
            final long issuedHostUs = System.nanoTime() / 1000;
            try {
                final long targetPtsUs = sync.beginPlayback();
                if (targetPtsUs < 0) {
                    playbackOriginUs = issuedHostUs;
                    publish();
                } else {
                    if (onPlaying != null && sync.audioError() == null && song != null) {
                        onPlaying.accept(sync.clock().chartUs);
                    }
                    publish();
                    probePlayback(request, sync.clock(), targetPtsUs, issuedHostUs, new Rm64MediaSync.PlaybackProbe());
                }
            } catch (RuntimeException error) {
                failAudio("audio start: " + error.getMessage());
            }
        });
    }

    public void cancelPlayback(long request) {
        post(() -> {
            playbackRequest = request;
            playbackOriginUs = -1;
            sync.cancelPlayback();
            publish();
        });
    }

    private void probePlayback(long request, Rm64MediaSync.Clock frozen, long targetPtsUs, long issuedHostUs,
            Rm64MediaSync.PlaybackProbe probe) {
        if (closed.get() || playbackRequest != request || sync.clock() != frozen || sync.audioError() != null) return;
        audioOperation(() -> {
            final Rm64SongPlayer.Position position = song.position();
            final long nowUs = System.nanoTime() / 1000;
            final long origin = position.hasAnchor ? Rm64MediaSync.playbackOriginUs(targetPtsUs, issuedHostUs, frozen,
                    position.hostUs, position.ptsUs, position.rate, nowUs) : -1;
            playbackOriginUs = probe.observe(origin, position.hostUs);
            if (playbackOriginUs >= 0) {
                Log.i(TAG, "audio anchor round=" + round + " request=" + request + " targetPtsUs=" + targetPtsUs
                        + " ptsUs=" + position.ptsUs + " hostUs=" + position.hostUs + " originUs=" + playbackOriginUs
                        + " firstOriginUs=" + probe.firstOriginUs + " issuedUs=" + issuedHostUs
                        + " waitUs=" + (nowUs - issuedHostUs));
                publish();
            } else if (nowUs - issuedHostUs >= PLAYBACK_ANCHOR_TIMEOUT_US) {
                failAudio("no stable audio presentation timestamp");
            } else {
                owner.postDelayed(() -> probePlayback(request, frozen, targetPtsUs, issuedHostUs, probe), 10);
            }
        });
    }

    private void publish() { status = new Status(this); }

    private void post(Runnable action) {
        if (!closed.get()) owner.post(() -> {
            if (!closed.get()) action.run();
        });
    }

    private static File resolve(File root, String relativePath) throws IOException {
        final File relative = new File(relativePath);
        if (relative.isAbsolute()) throw new IOException("expected a library-relative media reference");
        final File canonicalRoot = root.getCanonicalFile();
        final File file = new File(canonicalRoot, relativePath).getCanonicalFile();
        if (!file.getPath().startsWith(canonicalRoot.getPath() + File.separator) || !file.isFile()) {
            throw new IOException("library media reference unavailable");
        }
        return file;
    }

    private void openAudio(File root, Track track, boolean muted) {
        if (closed.get()) return;
        try {
            song = new Rm64SongPlayer(resolve(root, track.relativePath), muted, new Rm64SongPlayer.Listener() {
                @Override public void ready(long durationUs) {
                    post(() -> {
                        sync.audioPrepared(durationUs);
                        if (sync.audioError() != null) releaseAudio();
                        publish();
                    });
                }
                @Override public void seeked(long command) { post(() -> onAudioSeeked(command)); }
                @Override public void completed() { post(() -> { sync.audioCompleted(); publish(); }); }
                @Override public void failed(String detail) { post(() -> failAudio(detail)); }
            });
        } catch (IOException | RuntimeException error) {
            failAudio("audio preparation: " + error.getMessage());
        }
    }

    private void failAudio(String detail) {
        sync.audioFailed(detail);
        releaseAudio();
        publish();
    }

    private void releaseAudio() {
        final Rm64SongPlayer readySong = song;
        song = null;
        if (readySong == null) return;
        try {
            readySong.close();
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot release song player", error);
        }
    }

    private void onAudioSeeked(long command) {
        if (sync.isCurrentSeek(command)) {
            audioOperation(() -> audioAlignment = new AudioAlignment(requestedAudioSeek, requestedAudioPtsUs, song.position()));
        }
        sync.audioSeeked(command);
        publish();
    }

    private void audioOperation(Runnable action) {
        if (song == null) return;
        try {
            action.run();
        } catch (RuntimeException error) {
            failAudio("audio transport: " + error.getMessage());
        }
    }

    private void openVideo(File root, Track track) {
        if (closed.get()) return;
        try {
            decoder = new Rm64VideoDecoder(resolve(root, track.relativePath));
            final long duration = decoder.durationUs();
            Log.i(TAG, "video prepared round=" + round + " durationUs=" + duration);
            post(() -> {
                sync.videoPrepared(duration);
                if (sync.videoError() != null) decoderThread.execute(this::releaseVideo);
                publish();
            });
        } catch (IOException | RuntimeException error) {
            post(() -> { sync.videoFailed("video preparation: " + error.getMessage()); publish(); });
        }
    }

    private void invalidateVideo() {
        ++videoStream;
        pending = null;
        videoFrame = null;
    }

    private void releaseVideo() {
        final Rm64VideoDecoder readyDecoder = decoder;
        decoder = null;
        convertedFrame = null;
        convertedPixels = null;
        if (readyDecoder == null) return;
        try {
            readyDecoder.close();
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot release video decoder", error);
        }
    }

    private void launchVideo() {
        if (videoBusy || pending == null) return;
        final Request request = pending;
        pending = null;
        videoBusy = true;
        decoderThread.execute(() -> {
            try {
                final Rm64VideoDecoder.Frame frame = decoder.frameAt(request.ptsUs, request.reset);
                final long seekCount = decoder.seekCount();
                if (frame != null && frame != convertedFrame) {
                    convertedPixels = frame.displayPixels();
                    convertedFrame = frame;
                }
                final Rm64VideoPixels pixels = convertedPixels;
                final long readyHostUs = System.nanoTime() / 1000;
                post(() -> {
                    videoBusy = false;
                    videoSeekCount = seekCount;
                    if (request.stream == videoStream) {
                        if (frame == null) videoFrame = null;
                        else if (videoFrame == null || frame.ptsUs != videoFrame.ptsUs) {
                            videoFrame = new VideoFrame(request, frame, pixels, readyHostUs);
                        }
                    }
                    publish();
                    launchVideo();
                });
            } catch (IOException | RuntimeException error) {
                releaseVideo();
                post(() -> {
                    videoBusy = false;
                    sync.videoFailed("video decode: " + error.getMessage());
                    publish();
                });
            }
        });
    }

    private final class Ports implements Rm64MediaSync.Output {
        @Override public void seekAudio(Rm64MediaSync.Command command, long ptsUs) {
            requestedAudioSeek = command;
            requestedAudioPtsUs = ptsUs;
            audioOperation(() -> song.seek(ptsUs, command.id));
        }

        @Override public void playAudio(Rm64MediaSync.Command command) {
            audioOperation(() -> song.play(command.clock.rate));
        }

        @Override public void pauseAudio(Rm64MediaSync.Command command) {
            audioOperation(() -> song.pause());
        }

        @Override public void sampleAudio(Rm64MediaSync.Command command, long targetPtsUs) {
            audioOperation(() -> audioObservation = new AudioObservation(command, targetPtsUs, song.position()));
        }

        @Override public void requestFrame(Rm64MediaSync.Command command, long ptsUs, boolean discontinuity) {
            if (discontinuity) invalidateVideo();
            final boolean reset = discontinuity || (pending != null && pending.reset);
            pending = new Request(command, ptsUs, videoStream, reset);
            launchVideo();
        }

        @Override public void hideVideo(Rm64MediaSync.Command command) { invalidateVideo(); }
    }

    @Override public void close() { close(null); }

    void close(Runnable drained) {
        if (!closed.compareAndSet(false, true)) return;
        owner.post(() -> {
            invalidateVideo();
            releaseAudio();
            if (decoderThread != null) {
                decoderThread.execute(() -> {
                    try { releaseVideo(); }
                    finally { if (drained != null) drained.run(); }
                });
                decoderThread.shutdown();
            } else if (drained != null) drained.run();
            publish();
            transportThread.quitSafely();
        });
    }
}
