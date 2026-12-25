package com.cocos.game;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class Rm64ApplicationLogTest {
    private static final int UID = 10394;

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory(new File(args[0]).toPath(), "test-").toFile();
        String whole;
        try (Rm64ApplicationLog log = new Rm64ApplicationLog(dir, 120)) {
            ByteArrayOutputStream records = new ByteArrayOutputStream();
            records.write(record(UID, 142, 10_001, "Cocos", "full route text"));
            records.write(record(UID + 1, 200, 10_002, "OtherApp", "should never leave the system log"));
            records.write(record(UID, 143, 10_003, "NativeVideo", "opaque message\n  at Video.java:50"));
            records.write(record(UID, 142, 9_999, "Old", "prelaunch"));
            Rm64ApplicationLog.read(new ByteArrayInputStream(records.toByteArray()), UID, 10_000, log::append);
            whole = dump(log);
            require(whole.contains("142/22 I Cocos: full route text"));
            require(whole.contains("143/22 I NativeVideo: opaque message\n  at Video.java:50"));
            require(!whole.contains("OtherApp") && !whole.contains("prelaunch"));
            require(log.recent(1).equals("  at Video.java:50"));
            require(log.recent(3).contains("Cocos"));
        }

        try (Rm64ApplicationLog reopened = new Rm64ApplicationLog(dir, 120)) {
            require(dump(reopened).equals(whole));
            for (int i = 1; i <= 5; i++) reopened.append(20_000 + i, i + "x".repeat(109) + "\n");
            String rotated = dump(reopened);
            require(rotated.startsWith("2x") && rotated.indexOf("4x") < rotated.indexOf("5x"));
            require(reopened.bytes() == 444 && !rotated.contains("Cocos"));
            reopened.clear(30_000);
            reopened.append(29_999, "late buffer\n");
            reopened.append(30_000, "new session text\n");
            require(dump(reopened).equals("new session text\n"));
        }
        System.out.println("PASS_APPLICATION_LOG same UID multi process, arbitrary module, stack, restart, rotation, clear");
    }

    private static String dump(Rm64ApplicationLog log) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        log.writeTo(data);
        return data.toString("UTF-8");
    }

    private static byte[] record(int uid, int pid, long ms, String tag, String text) {
        byte[] payload = (tag + "\0" + text + "\0").getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(29 + payload.length).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) (payload.length + 1)).putShort((short) 28)
                .putInt(pid).putInt(22).putInt((int) (ms / 1000)).putInt((int) (ms % 1000) * 1_000_000)
                .putInt(0).putInt(uid).put((byte) 4).put(payload).array();
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
