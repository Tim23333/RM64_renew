package com.cocos.game;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;

/** Verified image disk storage only; no HTTP, credentials, leases or account policy. */
final class Rm64OnlineCoverCache {
    interface Check { void check() throws IOException; }
    static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        final String code;
        Failure(String code) { super(code); this.code = code; }
    }
    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 64L * 1024 * 1024;
    private final File root, file;
    private final String hash, type;
    private final long size;

    Rm64OnlineCoverCache(File cache, String key, String hash, String type, long size) throws IOException {
        this.hash = hash; this.type = type; this.size = size;
        root = new File(cache.getCanonicalFile(), "verified-covers-v1");
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) throw bad("cover_cache_unavailable");
        if (!root.getCanonicalFile().equals(root.getAbsoluteFile())) throw bad("invalid_cover_cache_path");
        String suffix = type.equals("image/png") ? ".png" : type.equals("image/jpeg") ? ".jpg" : ".webp";
        file = new File(root, key + suffix);
        if (!file.getCanonicalFile().equals(file.getAbsoluteFile())) throw bad("invalid_cover_cache_path");
    }

    String find(Check transfer) throws IOException {
        synchronized (LOCK) {
            if (file.exists()) {
                if (validCachedCover(transfer)) {
                    transfer.check();
                    file.setLastModified(System.currentTimeMillis());
                    return file.getAbsolutePath();
                }
                if (!file.delete()) throw bad("cover_cache_cleanup_failed");
            }
        }
        return null;
    }

    void verify(byte[] data) throws Failure {
        if (!hash.equals(sha256(data)) || !imageSignature(data, type)) throw bad("invalid_cover_integrity");
    }

    /** Only bytes already verified at the HTTP response boundary are published. */
    String publish(byte[] data, Check transfer) throws IOException {
        transfer.check();
        File temporary = File.createTempFile(".cover-", ".part", root);
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(data);
                output.getFD().sync();
            }
            synchronized (LOCK) {
                transfer.check();
                if (file.exists()) {
                    if (validCachedCover(transfer)) return file.getAbsolutePath();
                    if (!file.delete()) throw bad("cover_cache_cleanup_failed");
                }
                trimCoverCache(root, file, data.length);
                if (!temporary.renameTo(file)) throw bad("cover_cache_publish_failed");
            }
            transfer.check();
            return file.getAbsolutePath();
        } finally {
            if (temporary.exists() && !temporary.delete()) throw bad("cover_cache_cleanup_failed");
        }
    }

    static byte[] read(InputStream input, long size, Check transfer) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        for (int n; (n = input.read(block)) != -1;) {
            transfer.check();
            if (bytes.size() + n > size) throw bad("invalid_cover_length");
            bytes.write(block, 0, n);
        }
        transfer.check();
        if (bytes.size() != size) throw bad("invalid_cover_length");
        return bytes.toByteArray();
    }

    private boolean validCachedCover(Check transfer) throws IOException {
        if (!file.isFile() || file.length() != size) return false;
        try (InputStream input = new FileInputStream(file)) {
            byte[] bytes = read(input, size, transfer);
            return hash.equals(sha256(bytes)) && imageSignature(bytes, type);
        }
    }

    private static void trimCoverCache(File root, File destination, long incoming) throws IOException {
        File[] entries = root.listFiles((dir, name) -> name.matches("[0-9a-f]{64}\\.(png|jpg|webp)"));
        if (entries == null) throw bad("cover_cache_unavailable");
        Arrays.sort(entries, Comparator.comparingLong(File::lastModified));
        long total = incoming;
        int count = 1;
        for (File entry : entries) if (!entry.equals(destination)) { total += entry.length(); count++; }
        for (File entry : entries) {
            if (entry.equals(destination) || (total <= MAX_BYTES && count <= 256)) continue;
            long size = entry.length();
            if (!entry.delete()) throw bad("cover_cache_cleanup_failed");
            total -= size;
            count--;
        }
    }

    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static boolean imageSignature(byte[] b, String type) {
        if (type.equals("image/png")) return b.length >= 24 && (b[0] & 255) == 137 && b[1] == 80 && b[2] == 78
                && b[3] == 71 && b[4] == 13 && b[5] == 10 && b[6] == 26 && b[7] == 10
                && b[12] == 73 && b[13] == 72 && b[14] == 68 && b[15] == 82;
        if (type.equals("image/jpeg")) return b.length >= 4 && (b[0] & 255) == 255 && (b[1] & 255) == 216
                && (b[2] & 255) == 255 && (b[b.length - 2] & 255) == 255 && (b[b.length - 1] & 255) == 217;
        if (b.length < 16) return false;
        long length = (b[4] & 255L) | ((b[5] & 255L) << 8) | ((b[6] & 255L) << 16) | ((b[7] & 255L) << 24);
        return length + 8 == b.length && b[0] == 82 && b[1] == 73 && b[2] == 70 && b[3] == 70
                && b[8] == 87 && b[9] == 69 && b[10] == 66 && b[11] == 80
                && b[12] == 86 && b[13] == 80 && b[14] == 56 && (b[15] == 32 || b[15] == 76 || b[15] == 88);
    }

    private static Failure bad(String code) { return new Failure(code); }
}
