package com.cocos.game;

/** Pure transport policy. Its clock is a serialized snapshot from the Classic core. */
final class Rm64MediaSync {
    static final int PREPARED = 1, PLAYING = 2, PAUSED = 3, COMPLETED = 4, FAILED = 5, QUIT = 6, REVERSE = 7;
    private static final long SAMPLE_INTERVAL_US = 500_000;
    private static final long MIN_CHART_US = -30_000_000;
    private static final long MAX_CHART_US = Integer.MAX_VALUE * 1000L;

    enum AudioState { PREPARING, SYNCING, READY, WAITING_FOR_ZERO, STARTING, PLAYING, PAUSED, ENDED, FAILED }

    static final class Clock {
        final long round, generation, hostUs, chartUs;
        final int phase, rate;

        Clock(long round, long generation, long hostUs, long chartUs, int phase, int rate) {
            if (round <= 0 || generation <= 0 || hostUs < 0 || chartUs < MIN_CHART_US || chartUs > MAX_CHART_US || phase < PREPARED ||
                    phase > REVERSE || (rate != 1 && rate != 2 && rate != 4)) {
                throw new IllegalArgumentException("invalid Classic media clock snapshot");
            }
            this.round = round;
            this.generation = generation;
            this.hostUs = hostUs;
            this.chartUs = chartUs;
            this.phase = phase;
            this.rate = rate;
        }

        boolean terminal() { return phase == COMPLETED || phase == FAILED || phase == QUIT; }
    }

    static final class Clip {
        final long sourceStartUs, sourceEndUs, zeroChartUs;
        final boolean loop;

        Clip(long sourceStartUs, long sourceEndUs, long zeroChartUs, boolean loop) {
            if (sourceStartUs < 0 || sourceEndUs < 0 || (sourceEndUs != 0 && sourceEndUs <= sourceStartUs) ||
                    zeroChartUs < -MAX_CHART_US || zeroChartUs > MAX_CHART_US) {
                throw new IllegalArgumentException("invalid media clip bounds");
            }
            this.sourceStartUs = sourceStartUs;
            this.sourceEndUs = sourceEndUs;
            this.zeroChartUs = zeroChartUs;
            this.loop = loop;
        }

        long end(long durationUs) {
            if (sourceEndUs == 0) return durationUs;
            return durationUs > 0 ? Math.min(sourceEndUs, durationUs) : sourceEndUs;
        }

        Point at(long chartUs, long durationUs) {
            final long elapsed = chartUs - zeroChartUs;
            final long length = end(durationUs) - sourceStartUs;
            if (elapsed < 0) return Point.BEFORE;
            if (!loop && elapsed >= length) return Point.AFTER;
            return new Point(sourceStartUs + elapsed % length, elapsed / length);
        }
    }

    static final class Point {
        static final Point BEFORE = new Point(-1, 0);
        static final Point AFTER = new Point(-1, 0);
        final long pts, loop;
        Point(long pts, long loop) { this.pts = pts; this.loop = loop; }
    }

    static final class Command {
        final long id;
        final Clock clock;
        Command(long id, Clock clock) { this.id = id; this.clock = clock; }
    }

    interface Output {
        void seekAudio(Command command, long ptsUs);
        void playAudio(Command command);
        void pauseAudio(Command command);
        void sampleAudio(Command command, long targetPtsUs);
        void requestFrame(Command command, long ptsUs, boolean discontinuity);
        void hideVideo(Command command);
    }

    private final long round;
    private final Clip audio, video;
    private final Output output;
    private Clock clock;
    private long commandId, audioDuration, videoDuration;
    private long alignment, seekingAlignment, seekId, seekCount, lastAlignedSeek;
    private boolean needsAlignment = true, audioAtInitialZero = true, audioEnded;
    private boolean startingPlayback;
    private int playingRate;
    private long sampledHostUs = -1;
    private Point lastVideoPoint;
    private boolean videoDiscontinuity = true;
    private AudioState audioState = AudioState.PREPARING;
    private String audioError, videoError;

    Rm64MediaSync(long round, Clip audio, Clip video, Output output) {
        if (round <= 0 || audio.loop) throw new IllegalArgumentException("a round needs a non-looping song track");
        this.round = round;
        this.audio = audio;
        this.video = video;
        this.output = output;
    }

    AudioState audioState() { return audioState; }
    String audioError() { return audioError; }
    String videoError() { return videoError; }
    long audioDurationUs() { return audioDuration; }
    long videoDurationUs() { return videoDuration; }
    long audioSeekCount() { return seekCount; }
    long lastAlignedSeek() { return lastAlignedSeek; }
    Clock clock() { return clock; }

    private Command command() { return new Command(++commandId, clock); }

    boolean follow(Clock next) {
        if (next.round != round || (clock != null &&
                (next.generation < clock.generation || next.hostUs < clock.hostUs))) return false;

        final boolean generationChanged = clock != null && next.generation != clock.generation;
        final boolean directionChanged = clock != null && (next.phase == REVERSE) != (clock.phase == REVERSE);
        final boolean enteredPause = clock != null && clock.phase == PLAYING && next.phase == PAUSED;
        clock = next;
        if (startingPlayback && (generationChanged || directionChanged || next.terminal())) {
            startingPlayback = false;
            stopAudioMotion();
        }
        if (next.phase == PLAYING) startingPlayback = false;
        if (generationChanged || directionChanged || enteredPause) invalidateAudioAlignment();
        if (generationChanged || directionChanged) videoDiscontinuity = true;
        driveAudio();
        driveVideo();
        return true;
    }

    void audioPrepared(long durationUs) {
        if (durationUs <= 0 || audio.end(durationUs) <= audio.sourceStartUs) {
            audioFailed("song clip is outside the audio duration");
            return;
        }
        audioDuration = durationUs;
        audioState = AudioState.READY;
        if (clock != null) driveAudio();
    }

    void videoPrepared(long durationUs) {
        if (video == null) throw new IllegalStateException("no background video was declared");
        if (video.end(durationUs) <= video.sourceStartUs) {
            videoFailed("video clip is outside the video duration");
            return;
        }
        videoDuration = durationUs > 0 ? durationUs : video.end(durationUs);
        if (clock != null) driveVideo();
    }

    boolean isCurrentSeek(long candidateId) {
        return seekId != 0 && candidateId == seekId && seekingAlignment == alignment &&
                !clock.terminal() && clock.phase != REVERSE;
    }

    void audioSeeked(long completedId) {
        if (completedId != seekId || seekId == 0) return;
        if (isCurrentSeek(completedId)) {
            needsAlignment = false;
            lastAlignedSeek = completedId;
        }
        seekId = 0;
        driveAudio();
    }

    void audioCompleted() {
        startingPlayback = false;
        audioEnded = true;
        playingRate = 0;
        driveAudio();
    }

    void audioFailed(String detail) {
        audioError = detail;
        audioState = AudioState.FAILED;
        seekId = 0;
        lastAlignedSeek = 0;
        playingRate = 0;
        startingPlayback = false;
    }

    /** Start the prepared transport while the core's playhead is still frozen. */
    long beginPlayback() {
        if (audioState == AudioState.WAITING_FOR_ZERO || audioState == AudioState.ENDED) return -1;
        if (audioState != AudioState.READY && audioState != AudioState.PAUSED) {
            throw new IllegalStateException("song is not aligned for playback");
        }
        final long target = audio.at(clock.chartUs, audioDuration).pts;
        startingPlayback = true;
        audioAtInitialZero = false;
        playingRate = clock.rate;
        sampledHostUs = -1;
        audioState = AudioState.STARTING;
        output.playAudio(command());
        return target;
    }

    void cancelPlayback() {
        if (!startingPlayback) return;
        startingPlayback = false;
        invalidateAudioAlignment();
        driveAudio();
    }

    void videoFailed(String detail) {
        videoError = detail;
        if (clock != null) hideVideo();
    }

    private void invalidateAudioAlignment() {
        ++alignment;
        lastAlignedSeek = 0;
        needsAlignment = true;
        audioEnded = false;
        sampledHostUs = -1;
    }

    private void stopAudioMotion() {
        if (playingRate == 0) return;
        playingRate = 0;
        output.pauseAudio(command());
    }

    private void driveAudio() {
        if (audioError != null || audioDuration == 0) return;
        if (startingPlayback) return;
        if (clock.terminal() || clock.phase == REVERSE) {
            audioState = clock.terminal() ? AudioState.ENDED : AudioState.PAUSED;
            stopAudioMotion();
            return;
        }
        final Point target = audio.at(clock.chartUs, audioDuration);
        if (target == Point.BEFORE) {
            audioState = AudioState.WAITING_FOR_ZERO;
            stopAudioMotion();
            return;
        }
        if (target == Point.AFTER || audioEnded) {
            audioState = AudioState.ENDED;
            stopAudioMotion();
            return;
        }
        if (seekId != 0) {
            audioState = AudioState.SYNCING;
            return;
        }
        if (needsAlignment) {
            stopAudioMotion();
            if (audioError != null) return;
            if (!audioAtInitialZero || target.pts != 0) {
                final Command seek = command();
                seekId = seek.id;
                seekingAlignment = alignment;
                audioAtInitialZero = false;
                ++seekCount;
                audioState = AudioState.SYNCING;
                output.seekAudio(seek, target.pts);
                return;
            }
            needsAlignment = false;
        }
        if (clock.phase != PLAYING) {
            audioState = clock.phase == PREPARED ? AudioState.READY : AudioState.PAUSED;
            stopAudioMotion();
            return;
        }
        audioState = AudioState.PLAYING;
        if (playingRate != clock.rate) {
            audioAtInitialZero = false;
            playingRate = clock.rate;
            sampledHostUs = -1;
            output.playAudio(command());
        }
        if (audioState == AudioState.PLAYING && (sampledHostUs < 0 || clock.hostUs - sampledHostUs >= SAMPLE_INTERVAL_US)) {
            sampledHostUs = clock.hostUs;
            output.sampleAudio(command(), target.pts);
        }
    }

    private void hideVideo() {
        if (lastVideoPoint != null) {
            lastVideoPoint = null;
            videoDiscontinuity = true;
            output.hideVideo(command());
        }
    }

    private void driveVideo() {
        if (videoError != null || videoDuration == 0) return;
        final Point target = video.at(clock.chartUs, videoDuration);
        if (target.pts < 0 || clock.terminal()) {
            hideVideo();
            return;
        }
        final boolean discontinuity = videoDiscontinuity ||
                (lastVideoPoint != null && lastVideoPoint.loop != target.loop);
        if (discontinuity || lastVideoPoint == null || lastVideoPoint.pts != target.pts) {
            videoDiscontinuity = false;
            lastVideoPoint = target;
            output.requestFrame(command(), target.pts, discontinuity);
        }
    }

    static long audioDriftUs(Command sample, long targetPtsUs, long observedHostUs, long observedPtsUs) {
        final long sinceSnapshot = observedHostUs - sample.clock.hostUs;
        final long expectedPts = targetPtsUs + sinceSnapshot * sample.clock.rate / 2;
        return observedPtsUs - expectedPts;
    }

    static long playbackOriginUs(long targetPtsUs, long issuedHostUs, Clock frozen,
            long anchorHostUs, long anchorPtsUs, float anchorRate, long nowUs) {
        if (anchorHostUs < issuedHostUs || anchorPtsUs <= targetPtsUs || anchorRate != frozen.rate / 2.0f) return -1;
        final long origin = anchorHostUs - Math.round((anchorPtsUs - targetPtsUs) * 2.0 / frozen.rate);
        return origin >= frozen.hostUs && origin <= nowUs ? origin : -1;
    }

    /** The platform may replace its first advancing timestamp when the output clock takes over. */
    static final class PlaybackProbe {
        private static final long STABLE_US = 160_000;
        private static final long ORIGIN_TOLERANCE_US = 4_000;
        private long referenceUs = -1, sinceUs;
        long firstOriginUs = -1;

        long observe(long originUs, long anchorHostUs) {
            if (originUs < 0) {
                referenceUs = -1;
                return -1;
            }
            if (firstOriginUs < 0) firstOriginUs = originUs;
            if (referenceUs < 0 || Math.abs(originUs - referenceUs) > ORIGIN_TOLERANCE_US) {
                referenceUs = originUs;
                sinceUs = anchorHostUs;
                return -1;
            }
            return anchorHostUs - sinceUs >= STABLE_US ? originUs : -1;
        }
    }
}
