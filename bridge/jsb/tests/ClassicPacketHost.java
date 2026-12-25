package com.cocos.game;

import java.lang.reflect.Method;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;

/** Drive the real Classic JNI boundary without a device, media player or network. */
public final class ClassicPacketHost {
    private static Method method(String name, Class<?>... signature) throws Exception {
        Method method = Rm64ClassicRound.class.getDeclaredMethod(name, signature);
        method.setAccessible(true);
        return method;
    }

    private static String pack(long round, String json) throws Exception {
        Rm64ClassicFrame frame = Rm64ClassicFrame.decode(round, json);
        frame.getJSONArray("holdEffects");
        if (frame.has("notes") || frame.has("events")) throw new AssertionError("parsed presentation data");
        frame.put("songProgress", new JSONObject().put("visible", true));
        return frame.pack(new JSONObject().put("roundId", round).put("error", "test \n\"notes\":["));
    }

    private static void reject(long id, String json) throws Exception {
        try {
            Rm64ClassicFrame.decode(id, json);
            throw new AssertionError("accepted invalid frame");
        } catch (JSONException expected) {}
    }

    // Cross the 128-row JNI page boundary twice. Deliberately invert chart time
    // to check that the display sees stable file IDs even when timestamps are unsorted.
    private static void dense(Method prepare, Method step, Method close, int keys) throws Exception {
        int count = 257;
        ByteBuffer chart = ByteBuffer.allocate(26 + count * 11).order(ByteOrder.LITTLE_ENDIAN);
        chart.putInt(5000).putInt(1).putInt(0).putDouble(120).putShort((short) 0x303).putInt(count);
        for (int i = 0; i < count; ++i) {
            chart.putShort((short) 0).putInt(2000 - i * 5).put((byte) (i % keys)).putInt(0);
        }
        long id = 100 + keys;
        String first = (String) prepare.invoke(null, chart.array(), id, keys, 0, 0, 0, false, 0);
        try {
            JSONObject core = new JSONObject(pack(id, first)).getJSONObject("core");
            if (core.getJSONArray("notes").length() != count) throw new AssertionError("native paging");
            for (int i = 0; i < count; ++i) {
                JSONArray note = core.getJSONArray("notes").getJSONArray(i);
                if (note.getInt(0) != i || note.getInt(5) != i % keys || note.length() != 15)
                    throw new AssertionError("unstable note " + i);
            }
            step.invoke(null, id, 0L, 1, new int[0], new long[0]);
            String hit = (String) step.invoke(null, id, 730000L, 2, new int[]{3, 0, 256 % keys}, new long[]{720000L});
            JSONObject played = new JSONObject(pack(id, hit)).getJSONObject("core");
            if (played.getJSONArray("events").length() == 0) throw new AssertionError("missing tap");
            String again = (String) step.invoke(null, id, 730000L, 0, new int[0], new long[0]);
            JSONObject snapshot = new JSONObject(pack(id, again)).getJSONObject("core");
            if (snapshot.getJSONArray("events").length() != 0 ||
                    snapshot.getLong("eventCursor") != played.getLong("eventCursor"))
                throw new AssertionError("duplicate event");
        } finally {
            close.invoke(null, id);
        }
    }

    // A hook's terminal Slide records its source lane but lights the destination.
    // Read the event after the original note has scrolled out of the visible window.
    private static void slide(Method prepare, Method step, Method close, int keys, boolean mirror, boolean hook)
            throws Exception {
        int source = 1, target = keys - 1;
        int count = hook ? 4 : 2;
        ByteBuffer chart = ByteBuffer.allocate(38 + count * 11).order(ByteOrder.LITTLE_ENDIAN);
        chart.putInt(5000).putInt(2).putInt(0).putDouble(120).putInt(6000).putDouble(120)
                .putShort((short) 0x303).putInt(count);
        if (hook) {
            chart.putShort((short) 0x61).putInt(1000).put((byte) target).putInt(source - target);
            chart.putShort((short) 0x22).putInt(1000).put((byte) source).putInt(250);
        }
        chart.putShort((short) (hook ? 0xa1 : 1)).putInt(1250).put((byte) source).putInt(target - source);
        chart.putShort((short) 0).putInt(3500).put((byte) 0).putInt(0);
        if (mirror) {
            source = keys - 1 - source;
            target = keys - 1 - target;
        }
        long id = 200 + keys;
        prepare.invoke(null, chart.array(), id, keys, 0, 0, 0, mirror, 0);
        try {
            step.invoke(null, id, 0L, 1, new int[0], new long[0]);
            if (hook) {
                step.invoke(null, id, 1000000L, 2, new int[]{7, 0, target, 7, 1, source},
                        new long[]{1000000L, 1000000L});
                step.invoke(null, id, 1250000L, 2, new int[0], new long[0]);
            }
            int[] inputs = hook ? new int[]{7, 1, target} : new int[]{7, 0, source, 7, 1, target};
            long[] times = hook ? new long[]{1250000L} : new long[]{1250000L, 1250000L};
            String receipt = (String) step.invoke(null, id, 1900000L, 2, inputs, times);
            JSONObject core = new JSONObject(pack(id, receipt)).getJSONObject("core");
            JSONArray notes = core.getJSONArray("notes");
            for (int i = 0; i < notes.length(); ++i) {
                if (notes.getJSONArray(i).getInt(0) == count - 2)
                    throw new AssertionError("slide target still visible");
            }
            JSONArray events = core.getJSONArray("events");
            int slides = 0;
            for (int i = 0; i < events.length(); ++i) {
                JSONArray event = events.getJSONArray(i);
                if (event.getInt(3) != 2) continue;
                ++slides;
                if (event.getInt(4) != 0 || event.getInt(8) != (hook ? source : target)
                        || event.getInt(16) != target)
                    throw new AssertionError("wrong scoring or hit lane " + event);
            }
            if (slides != 1) throw new AssertionError("missing slide " + events);
        } finally {
            close.invoke(null, id);
        }
    }

    public static void main(String[] args) throws Exception {
        Method prepare = method("prepareNative", byte[].class, long.class, int.class, int.class, int.class,
                int.class, boolean.class, int.class);
        Method step = method("stepNative", long.class, long.class, int.class, int[].class, long[].class);
        Method close = method("closeNative", long.class);
        long round = 9007199254740993L;
        String initial = (String) prepare.invoke(null, Files.readAllBytes(Paths.get(args[0])), round,
                4, 0, 0, 0, false, 0);
        try {
            step.invoke(null, round, 0L, 1, new int[0], new long[0]);
            String played = (String) step.invoke(null, round, 1120000L, 2, new int[]{17, 0, 3},
                    new long[]{1100000L});
            if (args.length == 3) Files.write(Paths.get(args[2]), played.getBytes(StandardCharsets.UTF_8));
            reject(round + 1, initial);
            reject(round, "{}");
            reject(round, played.substring(0, played.length() - 1));
            Files.write(Paths.get(args[1]), ("[" + initial + "," + played + "," + pack(round, initial)
                    + "," + pack(round, played) + "]").getBytes(StandardCharsets.UTF_8));
        } finally {
            close.invoke(null, round);
        }
        for (int keys = 4; keys <= 6; ++keys) {
            dense(prepare, step, close, keys);
            for (boolean mirror : new boolean[]{false, true}) {
                slide(prepare, step, close, keys, mirror, false);
                slide(prepare, step, close, keys, mirror, true);
            }
        }
        System.out.println("PASS JNI 4/5/6K dense frames, stable IDs, mirrored slide and hook lanes");
    }
}
