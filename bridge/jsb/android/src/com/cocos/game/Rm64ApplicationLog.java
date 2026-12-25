package com.cocos.game;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/** Application UID text records, kept in app-private storage across process launches. */
final class Rm64ApplicationLog implements AutoCloseable {
    private static final int HEADER_BYTES = 28; // Android logger_entry_v4
    private static final int MAX_PAYLOAD = 4068;
    private static final int FILES = 4;
    static final int SEGMENT_BYTES = 4 * 1024 * 1024;
    private static final String LEVELS = "VDIWEF";

    interface Record {
        void write(long millis, String text) throws IOException;
    }

    private final File directory;
    private final int segmentBytes;
    private long sinceMs;
    private long activeBytes;
    private OutputStream activeOutput;

    Rm64ApplicationLog(File directory, int segmentBytes) {
        this.directory = directory;
        this.segmentBytes = segmentBytes;
    }

    static void read(InputStream input, int uid, long since, Record accept) throws IOException {
        DataInputStream records = new DataInputStream(new BufferedInputStream(input));
        ByteBuffer fields = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        byte[] header = fields.array();
        byte[] payload = new byte[MAX_PAYLOAD];
        for (int first; (first = records.read()) != -1;) {
            header[0] = (byte) first;
            records.readFully(header, 1, 3);
            int length = Short.toUnsignedInt(fields.getShort(0));
            if (Short.toUnsignedInt(fields.getShort(2)) != HEADER_BYTES || length < 3 || length > payload.length) {
                throw new IOException("Invalid Android log record");
            }
            records.readFully(header, 4, HEADER_BYTES - 4);
            records.readFully(payload, 0, length);
            if (fields.getInt(24) != uid) continue;
            long millis = Integer.toUnsignedLong(fields.getInt(12)) * 1000 + fields.getInt(16) / 1_000_000;
            if (millis < since) continue;

            int tagEnd = 1;
            while (tagEnd < length && payload[tagEnd] != 0) tagEnd++;
            if (tagEnd + 1 >= length) continue;
            int end = length;
            while (end > tagEnd + 1 && payload[end - 1] == 0) end--;
            int levelIndex = Byte.toUnsignedInt(payload[0]) - 2;
            char level = levelIndex >= 0 && levelIndex < LEVELS.length() ? LEVELS.charAt(levelIndex) : '?';
            String tag = new String(payload, 1, tagEnd - 1, StandardCharsets.UTF_8);
            String body = new String(payload, tagEnd + 1, end - tagEnd - 1, StandardCharsets.UTF_8);
            accept.write(millis, Instant.ofEpochMilli(millis) + " " + fields.getInt(4) + "/" + fields.getInt(8)
                    + " " + level + " " + tag + ": " + body + "\n");
        }
    }

    synchronized void append(long millis, String text) throws IOException {
        if (millis < sinceMs) return;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        File active = file(0);
        if (activeOutput == null) activeBytes = active.length();
        if (activeBytes > 0 && activeBytes + bytes.length > segmentBytes) {
            close();
            for (int i = FILES - 1; i > 0; i--) {
                File earlier = file(i - 1);
                if (earlier.isFile()) Files.move(earlier.toPath(), file(i).toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            activeBytes = 0;
        }
        if (activeOutput == null) {
            Files.createDirectories(directory.toPath());
            activeOutput = new FileOutputStream(active, true);
        }
        activeOutput.write(bytes);
        activeBytes += bytes.length;
    }

    synchronized long bytes() {
        long total = 0;
        for (int i = 0; i < FILES; i++) total += file(i).length();
        return total;
    }

    synchronized String recent(int count) throws IOException {
        Deque<String> newest = new ArrayDeque<>(count);
        for (int i = 0; i < FILES && newest.size() < count; i++) {
            File file = file(i);
            if (!file.isFile()) continue;
            int remaining = count - newest.size();
            Deque<String> lines = new ArrayDeque<>(remaining);
            try (BufferedReader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                for (String line; (line = reader.readLine()) != null;) {
                    if (lines.size() == remaining) lines.removeFirst();
                    lines.addLast(line);
                }
            }
            while (!lines.isEmpty()) newest.addFirst(lines.removeLast());
        }
        return String.join("\n", newest);
    }

    synchronized void writeTo(OutputStream output) throws IOException {
        for (int i = FILES - 1; i >= 0; i--) {
            File file = file(i);
            if (file.isFile()) Files.copy(file.toPath(), output);
        }
    }

    synchronized void clear(long since) throws IOException {
        sinceMs = since;
        close();
        for (int i = 0; i < FILES; i++) Files.deleteIfExists(file(i).toPath());
    }

    @Override public synchronized void close() throws IOException {
        if (activeOutput != null) {
            OutputStream output = activeOutput;
            activeOutput = null;
            output.close();
        }
    }

    private File file(int generation) {
        return new File(directory, "rm64.log" + (generation == 0 ? "" : "." + generation));
    }
}
