package com.cocos.game;

import java.io.IOException;

public final class Rm64ClassicSpeedTest {
    public static void main(String[] args) throws IOException {
        int[] travelUs = {2200000, 1450000, 900000, 700000};
        if (Rm64ClassicLibrary.DEFAULT_SPEED != 4) throw new AssertionError("1.8.4 package default");
        for (int i = 0; i < travelUs.length; ++i) {
            int speed = i + 1;
            if (Rm64ClassicLibrary.travelUs(speed) != travelUs[i]) throw new AssertionError("travel X" + speed);
            for (String snapshot : new String[]{"1,1017,0,1,0,1,1," + speed,
                    "2,1003,0,1,0,1,1," + speed + ",-20"}) {
                if (Rm64ClassicLibrary.legacySnapshotSpeed(snapshot) != speed) throw new AssertionError(snapshot);
            }
        }
        for (int speed : new int[]{0, 5}) {
            try {
                Rm64ClassicLibrary.travelUs(speed);
                throw new AssertionError("accepted invalid speed " + speed);
            } catch (IllegalArgumentException expected) {
                // Range errors are reported to the caller.
            }
        }
        for (String snapshot : new String[]{"", "0,1003,0,1,0,1,1,4", "2,1003,0,1,0,1,1,5,0",
                "2,1003,0,1,0,1,1,4"}) {
            try {
                Rm64ClassicLibrary.legacySnapshotSpeed(snapshot);
                throw new AssertionError("accepted invalid snapshot " + snapshot);
            } catch (IOException expected) {
                // Unsupported snapshots stay intact and fail visibly.
            }
        }
        System.out.println("PASS_B02_CLASSIC_SPEED originalDefault=4 speedMap=4 legacySnapshots=8 invalid=6");
    }
}
