package com.cocos.game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

public final class Rm64ClassicMetricsTest {
    public static void main(String[] args) throws IOException {
        if (args.length == 0 || args.length % 5 != 0) throw new IllegalArgumentException("IMD keys difficulty us count");
        if (Rm64ClassicProbe.abiVersion() != 3) throw new AssertionError("ABI version changed");
        for (int i = 0; i < args.length; i += 5) {
            byte[] imd = Files.readAllBytes(Paths.get(args[i]));
            int keys = Integer.parseInt(args[i + 1]);
            int difficulty = Integer.parseInt(args[i + 2]);
            long[] expected = {Long.parseLong(args[i + 3]), Long.parseLong(args[i + 4])};
            assertMetrics(imd, keys, difficulty, expected);
            // Records after the declared playable slice do not count.
            assertMetrics(Arrays.copyOf(imd, imd.length + 11), keys, difficulty, expected);
            if (Rm64ClassicProbe.imdMetrics(Arrays.copyOf(imd, 13), keys, difficulty) != null
                    || Rm64ClassicProbe.admitsImd(Arrays.copyOf(imd, 13), keys, difficulty)) {
                throw new AssertionError("truncated IMD admitted");
            }
            System.out.printf("keys=%d difficulty=%d durationUs=%d noteCount=%d%n",
                    keys, difficulty, expected[0], expected[1]);
        }
        System.out.println("PASS_B03_IMD_METRICS charts=" + args.length / 5);
    }

    private static void assertMetrics(byte[] imd, int keys, int difficulty, long[] expected) {
        long[] metrics = Rm64ClassicProbe.imdMetrics(imd, keys, difficulty);
        if (!Arrays.equals(metrics, expected) || !Rm64ClassicProbe.admitsImd(imd, keys, difficulty)) {
            throw new AssertionError("expected " + Arrays.toString(expected) + ", received " + Arrays.toString(metrics));
        }
    }
}
