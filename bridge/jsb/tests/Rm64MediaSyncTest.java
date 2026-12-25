package com.cocos.game;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.cocos.game.Rm64MediaSync.*;

public final class Rm64MediaSyncTest {
    private static final long ROUND = 1;
    private static final long DURATION = 60_000_000;
    private static final long ORIGIN = 10_000_000;

    private static void expect(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }

    private static Clock clock(long generation, long host, long chart, int phase, int rate) {
        return new Clock(ROUND, generation, ORIGIN + host, chart, phase, rate);
    }

    private static final class Fake implements Output {
        final List<Long> audioSeeks = new ArrayList<>();
        final List<Long> videoTargets = new ArrayList<>();
        final List<Integer> rates = new ArrayList<>();
        final List<Long> videoResets = new ArrayList<>();
        final List<Long> seekCommands = new ArrayList<>();
        int audioPauses, videoClears, samples;
        Command lastSample;
        long lastTarget;

        @Override public void seekAudio(Command command, long ptsUs) {
            seekCommands.add(command.id);
            audioSeeks.add(ptsUs);
        }
        @Override public void playAudio(Command command) { rates.add(command.clock.rate); }
        @Override public void pauseAudio(Command command) { ++audioPauses; }
        @Override public void sampleAudio(Command command, long targetPtsUs) {
            ++samples;
            lastSample = command;
            lastTarget = targetPtsUs;
        }
        @Override public void requestFrame(Command command, long ptsUs, boolean discontinuity) {
            videoTargets.add(ptsUs);
            if (discontinuity) videoResets.add(ptsUs);
        }
        @Override public void hideVideo(Command command) { ++videoClears; }

        long lastSeek() { return seekCommands.get(seekCommands.size() - 1); }
    }

    private static Rm64MediaSync ready(Clip audio, Clip video, Fake out) {
        final Rm64MediaSync sync = new Rm64MediaSync(ROUND, audio, video, out);
        sync.audioPrepared(DURATION);
        if (video != null) sync.videoPrepared(DURATION);
        return sync;
    }

    private static void thirtySeconds(boolean sixtyHz) {
        final Fake out = new Fake();
        final Rm64MediaSync sync = ready(new Clip(100_000, 0, 50_000, false),
                new Clip(200_000, 50_000_000, 0, false), out);
        sync.follow(clock(1, 0, 0, PREPARED, 2));
        expect(sync.audioState() == AudioState.WAITING_FOR_ZERO && out.audioSeeks.isEmpty() &&
                out.videoTargets.get(0) == 200_000, "independent audio and video first PTS");
        sync.follow(clock(1, 0, 0, PLAYING, 2));
        sync.follow(clock(1, 50_000, 50_000, PLAYING, 2));
        expect(sync.audioState() == AudioState.SYNCING && out.audioSeeks.size() == 1 &&
                out.audioSeeks.get(0) == 100_000 && out.rates.isEmpty(), "positive audio zero and first seek gate");
        sync.audioSeeked(out.lastSeek());
        expect(sync.audioState() == AudioState.PLAYING && out.rates.size() == 1, "one start after seek completion");
        final int hz = sixtyHz ? 60 : 120;
        for (int i = 1; i <= hz * 30; i++) {
            final long time = 50_000 + i * 1_000_000L / hz;
            sync.follow(clock(1, time, time, PLAYING, 2));
        }
        expect(out.audioSeeks.size() == 1 && sync.audioSeekCount() == 1 && out.rates.size() == 1 &&
                out.audioPauses == 0 && out.samples == 61 && out.videoResets.size() == 1,
                "30 seconds has zero repeated seeks, 2 Hz observations and no video resets");
        expect(out.lastTarget == 30_100_000 &&
                Rm64MediaSync.audioDriftUs(out.lastSample, out.lastTarget,
                        out.lastSample.clock.hostUs + 4_000, out.lastTarget + 11_000) == 7_000,
                "observation drift uses media anchor host time");
    }

    private static void silentPreroll() {
        final Fake out = new Fake();
        final Rm64MediaSync sync = ready(new Clip(0, 0, 0, false), new Clip(0, 0, 0, true), out);
        sync.follow(clock(1, 0, 0, PREPARED, 2));
        expect(out.videoTargets.equals(Arrays.asList(0L)) && out.rates.isEmpty(), "prepare can warm only frame zero");
        sync.follow(clock(1, 0, -30_000_000, PLAYING, 2));
        sync.follow(clock(1, 5_000_000, -25_000_000, PAUSED, 2));
        sync.follow(clock(1, 8_000_000, -25_000_000, PLAYING, 2));
        sync.follow(clock(1, 32_999_999, -1, PLAYING, 2));
        expect(out.videoTargets.equals(Arrays.asList(0L)) && out.videoClears == 1 &&
                sync.audioState() == AudioState.WAITING_FOR_ZERO && out.rates.isEmpty() && out.audioSeeks.isEmpty(),
                "negative-time playback and pause never advance the media");
        sync.follow(clock(1, 33_000_000, 0, PAUSED, 2));
        expect(sync.audioState() == AudioState.PAUSED && out.rates.isEmpty() &&
                out.videoTargets.equals(Arrays.asList(0L, 0L)), "boundary freezes exact zero of both media");
        expect(sync.beginPlayback() == 0 && out.rates.size() == 1 && out.audioSeeks.isEmpty(),
                "track starts at source zero without a seek");
        sync.follow(clock(1, 33_200_000, 0, PLAYING, 2));
        sync.follow(clock(1, 33_217_000, 17_000, PLAYING, 2));
        expect(out.rates.size() == 1 && out.videoTargets.equals(Arrays.asList(0L, 0L, 17_000L)),
                "video advances from the confirmed audio origin");
        try {
            clock(1, 0, -30_000_001, PLAYING, 2);
            throw new AssertionError("clock accepted more than 30 seconds of preroll");
        } catch (IllegalArgumentException expected) {
            // Same lower bound as the Classic timeline.
        }
    }

    private static void anchoredPlayback() {
        final Fake out = new Fake();
        final Rm64MediaSync sync = ready(new Clip(0, 0, 0, false), null, out);
        final Clock prepared = clock(1, 0, 0, PREPARED, 2);
        sync.follow(prepared);
        expect(sync.beginPlayback() == 0 && sync.audioState() == AudioState.STARTING && out.rates.size() == 1 &&
                sync.clock().chartUs == 0 && out.audioSeeks.isEmpty(), "transport starts while the core stays at zero");
        final long issued = ORIGIN + 3_000_000;
        final long origin = issued + 276_000;
        expect(playbackOriginUs(0, issued, prepared, origin - 1, 0, 1, origin) == -1 &&
                playbackOriginUs(0, issued, prepared, issued - 1, 12_000, 1, origin) == -1 &&
                playbackOriginUs(0, issued, prepared, origin + 16_000, 16_000, 0, origin + 16_000) == -1 &&
                playbackOriginUs(0, issued, prepared, origin + 16_000, 16_000, 1, origin - 1) == -1,
                "stationary, stale, stopped and future anchors do not launch the core");
        expect(playbackOriginUs(0, issued, prepared, origin + 16_000, 16_000, 1, origin + 16_000) == origin,
                "project the first advancing audio sample back to song zero");
        sync.follow(clock(1, origin - ORIGIN, 0, PLAYING, 2));
        expect(sync.audioState() == AudioState.PLAYING && out.rates.size() == 1 && out.samples == 1,
                "core start adopts the active player without starting it again");
        final Clock paused = clock(1, origin - ORIGIN + 950_000, 950_000, PAUSED, 2);
        sync.follow(paused);
        sync.audioSeeked(out.lastSeek());
        expect(sync.beginPlayback() == 950_000 && out.audioSeeks.size() == 1, "resume uses the frozen target");
        sync.cancelPlayback();
        expect(sync.audioState() == AudioState.SYNCING && out.audioPauses == 2 && out.audioSeeks.size() == 2,
                "cancelling an in-flight resume stops the player and realigns the frozen playhead");
        sync.audioSeeked(out.lastSeek());
        expect(sync.beginPlayback() == 950_000, "cancelled resume can be requested again");
        final long resumed = paused.hostUs + 190_000;
        expect(playbackOriginUs(950_000, resumed - 100_000, paused, resumed + 20_000, 970_000, 1,
                resumed + 20_000) == resumed, "resume maps the frozen chart point to its output timestamp");
        sync.follow(clock(1, resumed - ORIGIN, 950_000, PLAYING, 2));
        expect(out.rates.size() == 3 && sync.audioState() == AudioState.PLAYING && out.audioSeeks.size() == 2,
                "resuming after cancel does not replay start or seek on handoff");
    }

    private static void outputClockReanchors() {
        final PlaybackProbe probe = new PlaybackProbe();
        final long first = ORIGIN + 200_000;
        final long output = first + 105_000;
        expect(probe.observe(first, first + 10_000) == -1 &&
                probe.observe(first + 500, first + 103_000) == -1 &&
                probe.observe(output, output + 12_000) == -1 &&
                probe.observe(output + 300, output + 171_000) == -1,
                "an advancing provisional clock and its discontinuity both wait for stabilization");
        expect(probe.observe(output - 400, output + 172_000) == output - 400 && probe.firstOriginUs == first,
                "release only after the re-anchored clock advances for the whole window");
        expect(probe.observe(-1, output + 173_000) == -1 && probe.observe(output, output + 335_000) == -1,
                "an unavailable timestamp breaks the continuity observation");
    }

    private static void staleSeekAndErrors() {
        final Fake out = new Fake();
        final Rm64MediaSync sync = ready(new Clip(0, 0, 0, false),
                new Clip(0, 0, 0, false), out);
        sync.follow(clock(1, 0, 0, PLAYING, 2));
        sync.follow(clock(1, 950_000, 950_000, PAUSED, 2));
        final long oldSeek = out.lastSeek();
        expect(sync.audioState() == AudioState.SYNCING && out.audioPauses == 1, "pause re-aligns once");
        sync.follow(clock(2, 1_100_000, 1_600_000, PAUSED, 2));
        expect(out.audioSeeks.size() == 1 && !sync.isCurrentSeek(oldSeek) &&
                !sync.follow(clock(1, 1_200_000, 1_700_000, PLAYING, 2)),
                "old generation is discarded while first seek completes");
        sync.audioSeeked(oldSeek);
        final long currentSeek = out.lastSeek();
        expect(out.audioSeeks.size() == 2 && out.audioSeeks.get(1) == 1_600_000 &&
                out.rates.size() == 1 && oldSeek != currentSeek, "new seek waits for stale callback and realigns");
        sync.audioSeeked(oldSeek);
        expect(sync.audioState() == AudioState.SYNCING, "duplicate stale reply cannot unlock audio");
        sync.audioSeeked(currentSeek);
        expect(sync.audioState() == AudioState.PAUSED && sync.lastAlignedSeek() == currentSeek,
                "wait paused after current sync and publish only the current seek acknowledgement");
        sync.follow(clock(2, 1_300_000, 1_600_000, PLAYING, 4));
        final long sampleBeforeRateChange = out.lastTarget;
        expect(Rm64MediaSync.audioDriftUs(out.lastSample, sampleBeforeRateChange,
                out.lastSample.clock.hostUs + 20_000, sampleBeforeRateChange + 44_000) == 4_000,
                "2x observation extrapolation");
        sync.follow(clock(2, 1_300_000, 1_600_000, PLAYING, 1));
        expect(out.rates.toString().equals("[2, 4, 1]") && out.audioSeeks.size() == 2,
                "rate transitions apply without repeat seek");
        sync.videoFailed("fixture bad codec");
        final int videoRequests = out.videoTargets.size();
        sync.follow(clock(2, 2_000_000, 1_950_000, PLAYING, 1));
        expect(out.videoClears == 1 && out.videoTargets.size() == videoRequests &&
                sync.videoError().equals("fixture bad codec") && sync.audioState() == AudioState.PLAYING,
                "optional video failure visibly clears only the video");
        sync.audioFailed("fixture unusable audio");
        sync.audioSeeked(currentSeek);
        sync.follow(clock(2, 3_000_000, 2_450_000, PLAYING, 1));
        expect(sync.audioState() == AudioState.FAILED && sync.audioError().equals("fixture unusable audio") &&
                out.rates.size() == 3, "required audio failure remains visible and cannot restart");
    }

    private static void trimLoopAndBoundaries() {
        final Fake out = new Fake();
        final Rm64MediaSync sync = new Rm64MediaSync(ROUND, new Clip(0, 800_000, 0, false),
                new Clip(200_000, 1_200_000, 100_000, true), out);
        sync.audioPrepared(DURATION);
        sync.videoPrepared(-1);
        sync.follow(clock(1, 0, 0, PLAYING, 2));
        expect(out.videoTargets.isEmpty(), "before the independent video zero");
        sync.follow(clock(1, 100_000, 100_000, PLAYING, 2));
        sync.follow(clock(1, 1_100_000, 1_100_000, PLAYING, 2));
        expect(out.videoTargets.toString().equals("[200000, 200000]") &&
                out.videoResets.size() == 2 && sync.audioState() == AudioState.ENDED && out.audioPauses == 1,
                "exact loop boundary resets once and nonlooping audio stays stopped after trim");
        sync.follow(clock(1, 1_200_000, 1_100_000, REVERSE, 2));
        sync.follow(clock(1, 1_200_001, 1_099_999, REVERSE, 2));
        expect(out.videoResets.toString().equals("[200000, 200000, 200000, 1199999]") &&
                out.rates.size() == 1, "reverse across loop joins previous video cycle with no sound");
        sync.follow(clock(1, 2_300_000, 0, REVERSE, 2));
        expect(out.videoClears == 1, "rewind before video zero reveals still background");

        final Rm64MediaSync failed = new Rm64MediaSync(ROUND, new Clip(500_000, 0, 0, false), null, new Fake());
        failed.audioPrepared(300_000);
        expect(failed.audioState() == AudioState.FAILED, "required clip outside source fails before playback");
    }

    private static void nativeTimeline(String path) throws Exception {
        final Fake out = new Fake();
        final Rm64MediaSync sync = ready(new Clip(0, 0, 0, false),
                new Clip(200_000, 0, 0, false), out);
        int seenSeeks = 0, snapshots = 0;
        for (String row : Files.readAllLines(Paths.get(path))) {
            final String[] fields = row.trim().split(" +");
            final Clock clock = new Clock(Long.parseLong(fields[0]), Long.parseLong(fields[1]),
                    Long.parseLong(fields[2]), Long.parseLong(fields[3]),
                    Integer.parseInt(fields[4]), Integer.parseInt(fields[5]));
            expect(sync.follow(clock), "valid Classic ABI 3 snapshot");
            if (out.audioSeeks.size() != seenSeeks) {
                seenSeeks = out.audioSeeks.size();
                sync.audioSeeked(out.lastSeek());
            }
            ++snapshots;
        }
        expect(snapshots == 12 && out.rates.toString().equals("[2, 4, 4]") &&
                out.audioSeeks.toString().equals("[1200000, 1000000]") && out.audioPauses == 2 &&
                out.videoTargets.toString().equals("[200000, 600000, 1400000, 1400000, 1200000, 1200000, 1300000]") &&
                out.videoResets.toString().equals("[200000, 1400000, 1200000]") && out.videoClears == 1,
                "actual K03 snapshots drive expected PTS across pause, reverse, resume and quit");
        System.out.println("PASS_K04_ABI3_CLOCK snapshots=" + snapshots + " audioSeeks=" + out.audioSeeks +
                " videoTargets=" + out.videoTargets);
    }

    private static void videoPlanes() throws IOException {
        final byte[] data = new byte[24];
        for (byte i = 0; i < data.length; ++i) data[i] = i;
        final ByteBuffer luma = ByteBuffer.wrap(data);
        final ByteBuffer packed = ByteBuffer.allocate(8);
        Rm64VideoDecoder.copyPlane(luma, packed, 2, 2, 6, 1, 1, 1);
        expect(luma.position() == 0 && packed.position() == 4 && Arrays.equals(
                Arrays.copyOf(packed.array(), 4), new byte[] {7, 8, 13, 14}), "cropped luma with row padding");
        final ByteBuffer interleaved = ByteBuffer.wrap(data);
        interleaved.position(1);
        Rm64VideoDecoder.copyPlane(interleaved, packed, 2, 2, 6, 2, 1, 1);
        expect(interleaved.position() == 1 && Arrays.equals(packed.array(),
                new byte[] {7, 8, 13, 14, 9, 11, 15, 17}), "pixel-stride chroma packing");
        try {
            Rm64VideoDecoder.copyPlane(interleaved, packed, 2, 4, 6, 2, 1, 1);
            throw new AssertionError("out-of-range plane must fail before copying");
        } catch (IOException expected) {
            expect(packed.position() == 8, "invalid crop leaves destination intact");
        }
    }

    public static void main(String[] args) throws Exception {
        thirtySeconds(true);
        thirtySeconds(false);
        anchoredPlayback();
        silentPreroll();
        outputClockReanchors();
        staleSeekAndErrors();
        trimLoopAndBoundaries();
        videoPlanes();
        nativeTimeline(args[0]);
        System.out.println("PASS_K04_MEDIA_POLICY host=muted 30s@60/120Hz repeatSeeks=0 staleSeek=PASS clipLoop=PASS playbackAnchor=PASS");
    }
}
