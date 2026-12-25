package com.cocos.game;

import java.nio.ByteBuffer;

/** Converts packed I420 to a tightly packed, display-oriented RGBA8 image. */
final class Rm64VideoPixels {
    private static final int MAX_WIDTH = 960, MAX_HEIGHT = 640;

    final int width, height;
    private final byte[] rgba;

    private Rm64VideoPixels(int width, int height, byte[] rgba) {
        this.width = width;
        this.height = height;
        this.rgba = rgba;
    }

    ByteBuffer data() { return ByteBuffer.wrap(rgba).asReadOnlyBuffer(); }

    static Rm64VideoPixels convert(byte[] planes, int width, int height, int standard, int range, int rotationDegrees) {
        final int quarterTurns = ((rotationDegrees % 360) + 360) % 360 / 90;
        final boolean sideways = (quarterTurns & 1) != 0;
        final int displayWidth = sideways ? height : width, displayHeight = sideways ? width : height;
        final double scale = Math.min(1, Math.min((double) MAX_WIDTH / displayWidth, (double) MAX_HEIGHT / displayHeight));
        final int outputWidth = Math.max(1, (int) Math.round(displayWidth * scale));
        final int outputHeight = Math.max(1, (int) Math.round(displayHeight * scale));
        final int[] sourceX = positions(outputWidth, displayWidth);
        final int[] sourceY = positions(outputHeight, displayHeight);
        final int chromaWidth = (width + 1) / 2;
        final int uStart = width * height, vStart = uStart + chromaWidth * ((height + 1) / 2);

        final double kr = standard == 6 ? .2627 : standard == 2 || standard == 4 ? .299 : .2126;
        final double kb = standard == 6 ? .0593 : standard == 2 || standard == 4 ? .114 : .0722;
        final double kg = 1 - kr - kb;
        final boolean full = range == 1;
        final int yOffset = full ? 0 : 16;
        final double yScale = full ? 256 : 256 * 255.0 / 219;
        final double cScale = full ? 256 : 256 * 255.0 / 224;
        final int yFactor = (int) Math.round(yScale);
        final int redV = (int) Math.round(2 * (1 - kr) * cScale);
        final int blueU = (int) Math.round(2 * (1 - kb) * cScale);
        final int greenU = (int) Math.round(2 * kb * (1 - kb) * cScale / kg);
        final int greenV = (int) Math.round(2 * kr * (1 - kr) * cScale / kg);

        final byte[] output = new byte[outputWidth * outputHeight * 4];
        int target = 0;
        for (int y : sourceY) {
            for (int x : sourceX) {
                final int sx, sy;
                switch (quarterTurns) {
                    case 1: sx = y; sy = height - 1 - x; break;
                    case 2: sx = width - 1 - x; sy = height - 1 - y; break;
                    case 3: sx = width - 1 - y; sy = x; break;
                    default: sx = x; sy = y;
                }
                final int chroma = (sy / 2) * chromaWidth + sx / 2;
                final int luma = ((planes[sy * width + sx] & 255) - yOffset) * yFactor;
                final int u = (planes[uStart + chroma] & 255) - 128;
                final int v = (planes[vStart + chroma] & 255) - 128;
                output[target++] = channel(luma + redV * v);
                output[target++] = channel(luma - greenU * u - greenV * v);
                output[target++] = channel(luma + blueU * u);
                output[target++] = (byte) 255;
            }
        }
        return new Rm64VideoPixels(outputWidth, outputHeight, output);
    }

    private static int[] positions(int count, int source) {
        final int[] result = new int[count];
        for (int i = 0; i < count; i++) result[i] = (int) ((2L * i + 1) * source / (2L * count));
        return result;
    }

    private static byte channel(int fixed) {
        return (byte) Math.min(255, Math.max(0, (fixed + 128) >> 8));
    }
}
