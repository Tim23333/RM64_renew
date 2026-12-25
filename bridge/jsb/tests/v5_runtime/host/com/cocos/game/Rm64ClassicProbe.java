package com.cocos.game;

public class Rm64ClassicProbe {
    static boolean testingSpeed;
    static int presetTravelUs(int speed) { if (!testingSpeed) throw new AssertionError("UI speed lookup during storage test"); return speed>=1 && speed<=4 ? 1 : 0; }
    static boolean admitsImd(byte[] b, int k, int d) { return true; }
    static String roleDefinitionNative(int id) { return "{\"level\":0,\"skills\":[]}"; }
}
