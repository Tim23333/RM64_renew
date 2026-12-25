package com.cocos.game;

import java.nio.ByteBuffer;
import java.util.Arrays;

public final class Rm64VideoPixelsTest {
    public static void main(String[] args) {
        expect(color(63, 102, 240, 1, 2), 0, 255, 0, 0);
        expect(color(173, 42, 26, 1, 2), 0, 0, 255, 0);
        expect(color(32, 240, 118, 1, 2), 0, 0, 0, 255);
        expect(color(81, 90, 240, 2, 2), 0, 255, 0, 0);
        expect(color(74, 97, 240, 6, 2), 0, 255, 0, 0);
        expect(color(16, 128, 128, 1, 2), 0, 0, 0, 0);
        expect(color(126, 128, 128, 1, 2), 0, 128, 128, 128);
        expect(color(235, 128, 128, 1, 2), 0, 255, 255, 255);
        expect(color(16, 128, 128, 1, 1), 0, 16, 16, 16);
        expect(color(235, 128, 128, 1, 1), 0, 235, 235, 235);

        // Odd dimensions exercise both rows of U/V and their independent strides.
        byte[] planes = bytes(63, 63, 173, 63, 63, 173, 32, 32, 235,
                102, 42, 240, 128, 240, 26, 118, 128);
        Rm64VideoPixels normal = Rm64VideoPixels.convert(planes, 3, 3, 1, 2, 0);
        expect(normal, 0, 255, 0, 0);
        expect(normal, 2, 0, 255, 0);
        expect(normal, 6, 0, 0, 255);
        expect(normal, 8, 255, 255, 255);
        expect(Rm64VideoPixels.convert(planes, 3, 3, 1, 2, 90), 0, 0, 0, 255);
        expect(Rm64VideoPixels.convert(planes, 3, 3, 1, 2, 180), 0, 255, 255, 255);
        expect(Rm64VideoPixels.convert(planes, 3, 3, 1, 2, 270), 0, 0, 255, 0);

        byte[] landscape = new byte[1920 * 1080 * 3 / 2];
        Arrays.fill(landscape, 0, 1920 * 1080, (byte) 126);
        Arrays.fill(landscape, 1920 * 1080, landscape.length, (byte) 128);
        Rm64VideoPixels reduced = Rm64VideoPixels.convert(landscape, 1920, 1080, 1, 2, 0);
        require(reduced.width == 960 && reduced.height == 540, "landscape output size");
        expect(reduced, 960 * 540 - 1, 128, 128, 128);
        Rm64VideoPixels portrait = Rm64VideoPixels.convert(landscape, 1920, 1080, 1, 2, 90);
        require(portrait.width == 360 && portrait.height == 640, "rotated output size");
        require(reduced.data().isReadOnly() && reduced.data().remaining() == 960 * 540 * 4, "packed RGBA8");
        System.out.println("PASS_CLASSIC_VIDEO_PIXELS");
    }

    private static Rm64VideoPixels color(int y, int u, int v, int standard, int range) {
        return Rm64VideoPixels.convert(bytes(y, u, v), 1, 1, standard, range, 0);
    }

    private static void expect(Rm64VideoPixels frame, int index, int red, int green, int blue) {
        ByteBuffer pixels = frame.data();
        int base = index * 4;
        int[] expected = {red, green, blue};
        for (int channel = 0; channel < expected.length; channel++) {
            int actual = pixels.get(base + channel) & 255;
            require(Math.abs(actual - expected[channel]) <= 2,
                    "pixel " + index + " channel " + channel + ": " + actual + " != " + expected[channel]);
        }
        require((pixels.get(base + 3) & 255) == 255, "opaque alpha");
    }

    private static byte[] bytes(int... values) {
        byte[] result = new byte[values.length];
        for (int i = 0; i < result.length; i++) result[i] = (byte) values[i];
        return result;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
