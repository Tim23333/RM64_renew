package com.cocos.game;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.CRC32;

/** Immutable v5 local result, shared by both modes. */
final class Rm64LocalRun {
    static final int MAX_BYTES = 65536;
    private static final int MAGIC = 0x4c525031; // LRP1.
    final String libraryId, id, song, chart, revision, title, roleName;
    final int mode, keys, difficulty, roleId, roleLevel, score, outcome;
    final long started, played;

    Rm64LocalRun(String libraryId, String id, String song, String chart, String revision, String title,
            String roleName, int mode, int keys, int difficulty,
            int roleId, int roleLevel, int score, int outcome, long started, long played) throws IOException {
        if (libraryId.isEmpty() || !id.matches("[0-9a-f]{32}") || song.isEmpty() || chart.isEmpty()
                || revision.isEmpty() || mode < 0 || mode > 1 || (mode == 0 ? keys < 4 || keys > 6 : keys != 0)
                || difficulty < 0 || difficulty > 2 || roleId < 0 || roleLevel < 0 || outcome < 0 || outcome > 2
                || started <= 0 || played < started || (mode == 0 && score < 0)) {
            throw new IOException("无效的本机成绩身份或时间");
        }
        for (String field : new String[]{song, chart, revision, title, roleName}) {
            if (field.length() > 2048 || field.indexOf('\n') >= 0 || field.indexOf('\r') >= 0) {
                throw new IOException("无效的本机成绩身份或文本");
            }
        }
        this.libraryId = libraryId; this.id = id; this.song = song; this.chart = chart;
        this.revision = revision; this.title = title; this.roleName = roleName;
        this.mode = mode; this.keys = keys; this.difficulty = difficulty;
        this.roleId = roleId; this.roleLevel = roleLevel; this.score = score; this.outcome = outcome;
        this.started = started; this.played = played;
    }

    byte[] payload() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            for (String field : new String[]{id, song, chart, revision, title, roleName}) out.writeUTF(field);
            for (int field : new int[]{mode, keys, difficulty, roleId, roleLevel, score, outcome}) out.writeInt(field);
            out.writeLong(started); out.writeLong(played);
            out.writeLong(crc(bytes.toByteArray(), bytes.size()));
        }
        return bytes.toByteArray();
    }

    static Rm64LocalRun readPayload(String libraryId, byte[] body) throws IOException {
        if (body.length < 8 || body.length > MAX_BYTES) throw new IOException("本机成绩载荷长度无效");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(body))) {
            if (in.readInt() != MAGIC) throw new IOException("本机成绩载荷版本无效");
            String id = in.readUTF(), song = in.readUTF(), chart = in.readUTF(), revision = in.readUTF();
            String title = in.readUTF(), roleName = in.readUTF();
            Rm64LocalRun result = new Rm64LocalRun(libraryId, id, song, chart, revision, title, roleName,
                in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
                in.readInt(), in.readInt(), in.readLong(), in.readLong());
            if (in.available() != 8 || in.readLong() != crc(body, body.length - 8)) throw new IOException("本机成绩载荷校验失败");
            return result;
        }
    }

    static long crc(byte[] bytes, int length) {
        CRC32 crc = new CRC32(); crc.update(bytes, 0, length); return crc.getValue();
    }

    static String identityHash(String value) { return sha256(value.getBytes(StandardCharsets.UTF_8)); }
    static String sha256(byte[] bytes) {
        try {
            StringBuilder out = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
