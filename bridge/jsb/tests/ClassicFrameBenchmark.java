package com.cocos.game;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;
import org.json.JSONObject;

/** Optional HotSpot measurements of just the Java receipt step, excluding JNI, TS and rendering. */
public final class ClassicFrameBenchmark {
    private static final long ROUND = 42;
    private static volatile String sink;

    private static String receipt(String source, boolean forward) throws Exception {
        JSONObject core = forward ? Rm64ClassicFrame.decode(ROUND, source) : new JSONObject(source);
        if (!forward) {
            if (core.getLong("roundId") != ROUND) throw new AssertionError();
            core.put("roundId", ROUND);
        }
        core.put("songProgress", new JSONObject().put("visible", true).put("numeratorUs", 1120000)
                .put("denominatorUs", 3000000));
        JSONObject envelope = new JSONObject().put("roundId", ROUND).put("state", "playing");
        return forward ? ((Rm64ClassicFrame) core).pack(envelope) : envelope.put("core", core).toString();
    }

    private static void measure(String source, int notes) throws Exception {
        if (!new JSONObject(receipt(source, false)).similar(new JSONObject(receipt(source, true))))
            throw new AssertionError("frame content changed");
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        long thread = Thread.currentThread().getId();
        int count = Math.max(60, 6000 / notes);
        double[][] time = new double[2][7], bytes = new double[2][7];
        for (int round = -3; round < 7; ++round) {
            for (int order = 0; order < 2; ++order) {
                int mode = (round + order) & 1;
                long allocated = bean.getThreadAllocatedBytes(thread);
                long start = System.nanoTime();
                for (int i = 0; i < count; ++i) sink = receipt(source, mode == 1);
                long elapsed = System.nanoTime() - start;
                long delta = bean.getThreadAllocatedBytes(thread) - allocated;
                if (round < 0) continue;
                time[mode][round] = elapsed / (1000.0 * count);
                bytes[mode][round] = delta / (double) count;
            }
        }
        for (int mode = 0; mode < 2; ++mode) {
            Arrays.sort(time[mode]);
            Arrays.sort(bytes[mode]);
            System.out.printf(Locale.ROOT, "BENCH notes=%d mode=%s us/frame=%.2f bytes/frame=%.0f%n",
                    notes, mode == 0 ? "parse" : "forward", time[mode][3], bytes[mode][3]);
        }
    }

    public static void main(String[] args) throws Exception {
        String source = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
        source = source.replace("\"9007199254740993\"", "\"42\"");
        String marker = "\"notes\":[";
        int start = source.indexOf(marker) + marker.length();
        int end = source.indexOf("]]", start) + 1;
        String rows = source.substring(start, end);
        for (int copies : new int[]{1, 10, 100}) {
            StringBuilder data = new StringBuilder(source.substring(0, start));
            for (int i = 0; i < copies; ++i) {
                if (i != 0) data.append(',');
                data.append(rows);
            }
            measure(data.append(source.substring(end)).toString(), copies * 3);
        }
    }
}
