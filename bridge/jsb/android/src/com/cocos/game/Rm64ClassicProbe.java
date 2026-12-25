package com.cocos.game;

/** Minimal ABI connection. Does not create a gameplay session. */
public final class Rm64ClassicProbe {
    static {
        System.loadLibrary("rm64classic_bridge");
    }

    private Rm64ClassicProbe() {}

    public static native int abiVersion();
    static native boolean admitsImd(byte[] data, int keys, int difficulty);
    /** Parsed chart duration in microseconds and declared record count, or null for invalid IMD. */
    static native long[] imdMetrics(byte[] data, int keys, int difficulty);
}
