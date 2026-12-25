package com.cocos.game;

public final class Rm64ClassicSpeedTest {
    public static void main(String[] args) {
        int[] travelUs = {2200000, 1450000, 900000, 700000};
        if (Rm64ClassicLibrary.DEFAULT_SPEED != 4) throw new AssertionError("1.8.4 package default");
        for (int i = 0; i < travelUs.length; ++i) {
            int speed = i + 1;
            if (Rm64ClassicLibrary.travelUs(speed) != travelUs[i]) throw new AssertionError("travel X" + speed);
        }
        for (int speed : new int[]{0, 5}) {
            try {
                Rm64ClassicLibrary.travelUs(speed);
                throw new AssertionError("accepted invalid speed " + speed);
            } catch (IllegalArgumentException expected) {
                // Range errors are reported to the caller.
            }
        }
        for (int hundredths = 50; hundredths <= 1000; ++hundredths) {
            float speed = hundredths / 100f;
            int expected = (int) Math.round((double) (float) (2500.0 / speed) * 1000.0);
            if (Rm64ClassicProbe.customTravelUs(speed) != expected) throw new AssertionError("custom " + speed);
        }
        for (float speed : new float[]{0, .49f, 10.01f, Float.NaN, Float.POSITIVE_INFINITY}) {
            if (Rm64ClassicProbe.customTravelUs(speed) != 0) throw new AssertionError("out of range " + speed);
        }
        System.out.println("PASS_CLASSIC_SPEED presets=4 custom=951 invalid=7");
    }
}
