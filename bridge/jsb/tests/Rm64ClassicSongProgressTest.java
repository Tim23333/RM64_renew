package com.cocos.game;

public final class Rm64ClassicSongProgressTest {
    private static void expect(boolean condition, String witness) {
        if (!condition) throw new AssertionError(witness);
    }

    public static void main(String[] args) {
        int[] nativeTravelMs = {2200, 1450, 900, 700};
        for (int speed = 1; speed <= nativeTravelMs.length; ++speed) {
            Rm64ClassicRound.SongProgress progress = new Rm64ClassicRound.SongProgress(
                    Rm64ClassicLibrary.travelUs(speed));
            long travelUs = nativeTravelMs[speed - 1] * 1000L;
            expect(progress.denominatorUs(327_123_000L) == 327_123_000L + travelUs, "IMD header scale");
            for (String state : new String[]{"loading", "entry", "confirming", "ready", "starting"}) {
                progress.update(state, 100_000L);
                expect(!progress.visible && progress.numeratorUs == 0, "first start still gated: " + state);
            }
            progress.update("playing", -25_000L);
            expect(progress.visible && progress.numeratorUs == travelUs - 60_000L,
                    "first advancing frame includes Stage lead and offset");
            long displayed = progress.numeratorUs;
            for (String state : new String[]{"pausing", "paused", "paused", "starting"}) {
                progress.update(state, 1_025_980L);
                expect(progress.visible && progress.numeratorUs == displayed, "last displayed frame froze: " + state);
            }
            progress.update("playing", 1_025_980L);
            expect(progress.numeratorUs == travelUs + 990_000L, "resumed Stage uses the current offset and whole ms");
        }
        System.out.println("PASS_CLASSIC_SONG_PROGRESS fourSpeeds=true startGate=true pauseFrozen=true");
    }
}
