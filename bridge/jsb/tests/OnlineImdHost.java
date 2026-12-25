package com.cocos.game;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.json.JSONObject;

/** Host regression for the chart download gate. Requires a JVM implementation of org.json. */
public final class OnlineImdHost {
    private static void check(int[][] rows, String expected) throws Exception {
        ByteBuffer buffer = ByteBuffer.allocate(26 + 11 * rows.length).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(3000).putInt(1).putInt(0).putDouble(120).putShort((short) 0x0303).putInt(rows.length);
        for (int[] row : rows) {
            buffer.putShort((short) row[0]).putInt(row[1]).put((byte) row[2]).putInt(row[3]);
        }
        String id = "00000000-0000-0000-0000-000000000001";
        JSONObject descriptor = new JSONObject().put("assetId", id).put("kind", "chart")
                .put("sha256", String.format("%064x", 0)).put("bytes", buffer.capacity())
                .put("mediaType", "application/octet-stream").put("url", "/api/v1/assets/" + id);
        Constructor<Rm64OnlinePlayManifest.Asset> ctor =
                Rm64OnlinePlayManifest.Asset.class.getDeclaredConstructor(JSONObject.class);
        ctor.setAccessible(true);
        Rm64OnlinePlayManifest.Asset asset = ctor.newInstance(descriptor);
        for (int chunk : new int[]{1, 7, 11, buffer.capacity()}) {
            Rm64OnlinePlayManifest.FormatCheck check = new Rm64OnlinePlayManifest.FormatCheck(asset, 4);
            try {
                for (int i = 0; i < buffer.capacity(); i += chunk) {
                    check.update(buffer.array(), i, Math.min(chunk, buffer.capacity() - i));
                }
                check.finish();
                if (expected != null) throw new AssertionError("missing " + expected);
            } catch (IOException failure) {
                if (!failure.getMessage().equals(expected)) throw failure;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        check(new int[][]{{0x62, 1000, 0, 250}, {0, 1100, 1, 0}, {0xa1, 1252, 0, 1}}, null);
        check(new int[][]{{0x62, 1000, 0, 250}, {0x62, 1100, 3, 250},
                {0xa1, 1250, 0, 1}, {0xa1, 1350, 3, -1}}, null);
        check(new int[][]{{3, 1000, 1, 112}, {0x61, 1500, 1, 1}, {0xa3, 1500, 2, 500}}, null);
        check(new int[][]{{0x62, 1000, 1, 250}}, "invalid_play_imd_link");
        check(new int[][]{{0xa1, 1000, 1, 1}}, "invalid_play_imd_link");
        check(new int[][]{{0x21, 1000, 1, 1}}, "invalid_play_imd_link");
        check(new int[][]{{3, 1000, 1, -1}}, "invalid_play_imd");
        check(new int[][]{{1, 1000, 3, 1}}, "invalid_play_imd");
        check(new int[][]{{0xa0, 1000, 1, 0}}, "invalid_play_imd");
        int[][] split = new int[513][4];
        split[0] = new int[]{0x62, 1000, 0, 250};
        split[512] = new int[]{0xa1, 1250, 0, 1};
        check(split, null);
        split[512] = new int[]{0, 1250, 0, 0};
        check(split, "invalid_play_imd_link");
        split[512] = new int[]{3, 1250, 0, -1};
        check(split, "invalid_play_imd");
        System.out.println("PASS online IMD streaming, 12 charts x 4 chunk sizes");
    }
}
