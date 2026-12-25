package com.cocos.game;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;

/** Content-addressed playable files. Transport, manifest admission and active-owner retirement belong to the caller. */
final class Rm64OnlinePlayCache {
    private static final String[] ORDER = {"audio", "chart", "cover", "background", "video"};
    private static final long MAX_MANIFEST_BYTES = 1024L * 1024 * 1024;
    private final Path root;

    Rm64OnlinePlayCache(File root) throws IOException {
        this.root = root.toPath().toAbsolutePath();
        plain(this.root);
        Files.createDirectories(this.root);
        requireRoot();
    }

    static final class Asset {
        final String serverId, assetId, sha256, kind, mediaType, key;
        final long bytes;
        private final String extension;

        Asset(String serverId, String assetId, String sha256, long bytes, String kind, String mediaType)
                throws IOException {
            if (!uuid(serverId) || !uuid(assetId) || sha256 == null || !sha256.matches("[0-9a-f]{64}") || bytes < 1)
                throw failure("invalid_asset_descriptor");
            long limit;
            String extension;
            if ("audio".equals(kind) && "audio/mpeg".equals(mediaType)) {
                limit = 256L * 1024 * 1024; extension = ".mp3";
            } else if ("chart".equals(kind) && "application/octet-stream".equals(mediaType)) {
                limit = 64L * 1024 * 1024; extension = ".bin";
            } else if (("cover".equals(kind) || "background".equals(kind))
                    && ("image/png".equals(mediaType) || "image/jpeg".equals(mediaType) || "image/webp".equals(mediaType))) {
                limit = "cover".equals(kind) ? 8L * 1024 * 1024 : MAX_MANIFEST_BYTES;
                extension = "image/png".equals(mediaType) ? ".png" : "image/jpeg".equals(mediaType) ? ".jpg" : ".webp";
            } else if ("video".equals(kind) && "video/mp4".equals(mediaType)) {
                limit = 512L * 1024 * 1024; extension = ".mp4";
            } else throw failure("invalid_asset_type");
            if (bytes > limit) throw failure("invalid_asset_length");
            this.serverId = serverId; this.assetId = assetId; this.sha256 = sha256;
            this.bytes = bytes; this.kind = kind; this.mediaType = mediaType; this.extension = extension;
            key = hex(digest().digest((serverId + "\n" + assetId + "\n" + sha256).getBytes(StandardCharsets.UTF_8)));
        }
    }

    static final class Resolved {
        final Asset asset;
        final File file;
        final long bytes;
        final String sha256;
        private final String owner;

        private Resolved(Asset asset, File file, String owner) {
            this.asset = asset; this.file = file; this.owner = owner;
            bytes = asset.bytes; sha256 = asset.sha256;
        }
    }

    static final class Transfer {
        private final String owner;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final Runnable cancelDownload;

        Transfer(String owner) { this(owner, null); }

        Transfer(String owner, Runnable cancelDownload) {
            if (owner == null || owner.isEmpty()) throw new IllegalArgumentException("owner_required");
            this.owner = owner;
            this.cancelDownload = cancelDownload;
        }

        void cancel() {
            if (cancelled.compareAndSet(false, true) && cancelDownload != null) cancelDownload.run();
        }
        boolean isCancelled() { return cancelled.get(); }

        private void check(String owner) throws IOException {
            if (!this.owner.equals(owner)) throw failure("owner_mismatch");
            if (cancelled.get() || Thread.currentThread().isInterrupted()) throw failure("request_cancelled");
        }
    }

    interface Download {
        void write(Asset asset, OutputStream output, Transfer transfer) throws IOException;
    }

    Resolved get(Asset asset, String owner, Transfer transfer, Download download) throws IOException {
        return get(asset, owner, transfer, download, bytes -> {});
    }

    Resolved get(Asset asset, String owner, Transfer transfer, Download download, LongConsumer stagedBytes) throws IOException {
        transfer.check(owner);
        Path target = object(asset);
        synchronized (this) {
            if (cached(target, asset, owner, transfer)) return new Resolved(asset, target.toFile(), owner);
        }
        // Staging shares the destination filesystem. No cross-volume move or copy fallback.
        Path temporary = Files.createTempFile(root, "." + asset.key + "-", ".part");
        try {
            plain(temporary);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                MeasuredOutput output = new MeasuredOutput(channel, asset, owner, transfer, stagedBytes);
                try { download.write(asset, output, transfer); }
                finally { output.stop(); }
                output.verify();
                channel.force(true);
            }
            transfer.check(owner);
            requireMatch(measure(temporary, owner, transfer), asset);
            synchronized (this) {
                transfer.check(owner);
                requireRoot();
                if (cached(target, asset, owner, transfer)) return new Resolved(asset, target.toFile(), owner);
                plain(temporary);
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
                transfer.check(owner);
                requireMatch(measure(target, owner, transfer), asset);
                return new Resolved(asset, target.toFile(), owner);
            }
        } catch (IOException error) {
            transfer.check(owner);
            throw error;
        } finally {
            // Delete only this call's exact staging file, never another owner's partials.
            plain(root);
            Files.deleteIfExists(temporary);
        }
    }

    /** Re-measure actual cache bytes; descriptor hashes alone are never aggregate proof. */
    String aggregate(Map<String, Resolved> files, String owner, Transfer transfer) throws IOException {
        transfer.check(owner);
        if (files == null || files.size() < 4 || files.size() > 5) throw failure("invalid_manifest_assets");
        List<Asset> assets = new ArrayList<>();
        for (Map.Entry<String, Resolved> entry : files.entrySet()) {
            Resolved resolved = entry.getValue();
            if (resolved == null || !owner.equals(resolved.owner)) throw failure("owner_mismatch");
            if (!resolved.asset.kind.equals(entry.getKey()) || !object(resolved.asset).toFile().equals(resolved.file))
                throw failure("invalid_resolved_asset");
            assets.add(resolved.asset);
        }
        Map<String, Asset> kinds = new HashMap<>(), identities = new HashMap<>();
        String server = null;
        long total = 0;
        for (Asset asset : assets) {
            if (asset == null || kinds.put(asset.kind, asset) != null) throw failure("invalid_manifest_assets");
            if (server == null) server = asset.serverId;
            if (!server.equals(asset.serverId)) throw failure("manifest_server_mismatch");
            Asset prior = identities.put(asset.assetId, asset);
            if (prior != null && (!prior.sha256.equals(asset.sha256) || prior.bytes != asset.bytes
                    || !prior.mediaType.equals(asset.mediaType))) throw failure("manifest_asset_conflict");
            if (prior == null) total += asset.bytes;
            if (total > MAX_MANIFEST_BYTES) throw failure("invalid_manifest_length");
        }
        Map<String, Measurement> actual = new HashMap<>();
        StringBuilder canonical = new StringBuilder("RM-SONG-FILES-SHA256-V1\n");
        for (String kind : ORDER) {
            Asset asset = kinds.get(kind);
            if (asset == null) {
                if ("video".equals(kind)) continue;
                throw failure("invalid_manifest_assets");
            }
            Measurement measured = actual.get(asset.key);
            if (measured == null) {
                measured = measure(object(asset), owner, transfer);
                actual.put(asset.key, measured);
            }
            requireMatch(measured, asset);
            canonical.append(kind).append('\t').append(measured.bytes).append('\t').append(measured.sha256).append('\n');
        }
        transfer.check(owner);
        return hex(digest().digest(canonical.toString().getBytes(StandardCharsets.US_ASCII)));
    }

    private boolean cached(Path target, Asset asset, String owner, Transfer transfer) throws IOException {
        requireRoot();
        plain(target);
        BasicFileAttributes attributes;
        try { attributes = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException absent) { return false; }
        if (!attributes.isRegularFile()) throw failure("invalid_cache_file");
        Measurement measured = measure(target, owner, transfer);
        transfer.check(owner);
        if (measured.bytes == asset.bytes && measured.sha256.equals(asset.sha256)) return true;
        plain(target);
        Files.delete(target);
        return false;
    }

    private Path object(Asset asset) throws IOException {
        requireRoot();
        Path file = root.resolve(asset.key + asset.extension);
        plain(file);
        return file;
    }

    private void requireRoot() throws IOException {
        plain(root);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw failure("cache_root_unavailable");
    }

    private static void plain(Path path) throws IOException {
        if (!path.isAbsolute() || !path.normalize().equals(path)
                || !path.toFile().getCanonicalFile().toPath().equals(path)) throw failure("cache_path_alias");
        Path current = path.getRoot();
        for (Path component : path) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) throw failure("cache_symlink_rejected");
            // Windows directory junctions are not reported by isSymbolicLink/canonicalFile.
            try {
                if (!current.toRealPath().equals(current)) throw failure("cache_path_alias");
            } catch (NoSuchFileException absent) {
                break; // A new cache path may have missing trailing components.
            }
        }
    }

    private static final class Measurement {
        final long bytes;
        final String sha256;
        Measurement(long bytes, String sha256) { this.bytes = bytes; this.sha256 = sha256; }
    }

    private static Measurement measure(Path file, String owner, Transfer transfer) throws IOException {
        transfer.check(owner);
        plain(file);
        BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile()) throw failure("invalid_cache_file");
        MessageDigest digest = digest();
        long count = 0;
        try (FileChannel input = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.allocate(65536);
            for (int n; (n = input.read(buffer)) != -1;) {
                transfer.check(owner);
                if (count > Long.MAX_VALUE - n) throw failure("invalid_cache_length");
                count += n;
                buffer.flip();
                digest.update(buffer);
                buffer.clear();
            }
        }
        plain(file);
        BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() || count != before.size() || count != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !Objects.equals(before.fileKey(), after.fileKey())) throw failure("cache_file_changed");
        return new Measurement(count, hex(digest.digest()));
    }

    private static void requireMatch(Measurement measured, Asset asset) throws IOException {
        if (measured.bytes != asset.bytes || !measured.sha256.equals(asset.sha256)) throw failure("asset_integrity_failed");
    }

    private static final class MeasuredOutput extends OutputStream {
        private final FileChannel channel;
        private final Asset asset;
        private final String owner;
        private final Transfer transfer;
        private final LongConsumer stagedBytes;
        private final MessageDigest digest = digest();
        private long count;
        private boolean stopped;

        MeasuredOutput(FileChannel channel, Asset asset, String owner, Transfer transfer, LongConsumer stagedBytes) {
            this.channel = channel; this.asset = asset; this.owner = owner; this.transfer = transfer;
            this.stagedBytes = stagedBytes;
        }
        @Override public void write(int value) throws IOException { write(new byte[]{(byte) value}, 0, 1); }
        @Override public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
            transfer.check(owner);
            if (stopped) throw failure("asset_stream_closed");
            if (offset < 0 || length < 0 || offset > bytes.length - length) throw new IndexOutOfBoundsException();
            if (count > asset.bytes - length) throw failure("asset_stream_too_long");
            ByteBuffer buffer = ByteBuffer.wrap(bytes, offset, length);
            while (buffer.hasRemaining()) { transfer.check(owner); channel.write(buffer); }
            digest.update(bytes, offset, length);
            count += length;
            stagedBytes.accept(count);
        }
        @Override public synchronized void close() { stop(); }
        synchronized void stop() { stopped = true; }
        synchronized void verify() throws IOException {
            transfer.check(owner);
            requireMatch(new Measurement(count, hex(digest.digest())), asset);
        }
    }

    private static boolean uuid(String value) {
        return value != null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(64);
        for (byte value : bytes) out.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
        return out.toString();
    }
    private static IOException failure(String code) { return new IOException(code); }
}
