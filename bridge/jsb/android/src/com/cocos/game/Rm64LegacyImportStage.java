package com.cocos.game;

import android.util.Log;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** A private receipt owns one unpublished directory. The live library is never a cleanup candidate. */
final class Rm64LegacyImportStage implements AutoCloseable {
    private static final String PREFIX = "rm64-bluecat-v1-";
    private static final String DATABASE = Rm64LibrarySchema.DATABASE;
    private final Path receipt, plan, container, marker;
    final Path snapshot, stage;

    private Rm64LegacyImportStage(Path cache, Path parent, String id) {
        receipt = cache.resolve(PREFIX + id);
        snapshot = receipt.resolve(DATABASE);
        plan = receipt.resolve("files");
        container = parent.resolve(".local-v5-import-" + id);
        marker = container.resolve("pending-" + id);
        stage = container.resolve("library");
    }

    static Rm64LegacyImportStage create(Path cache, Path parent) throws IOException {
        Rm64LegacyImportStage task = new Rm64LegacyImportStage(cache, parent, UUID.randomUUID().toString());
        Files.createDirectory(task.receipt);
        Files.createFile(task.plan);
        return task;
    }

    void prepare() throws IOException {
        Files.createDirectory(container);
        Files.createFile(marker);
        Files.createDirectory(stage);
        Rm64LibraryLocation.excludeFromMediaScan(stage.toFile());
    }

    void recordMedia(Set<String> paths) throws IOException {
        Files.write(plan, paths);
    }

    static void recover(Path cache, Path parent) throws IOException {
        // Never discover candidates by enumerating shared storage. Old versions'
        // unmarked folders and imports from another installation are left alone.
        try (DirectoryStream<Path> receipts = Files.newDirectoryStream(cache, PREFIX + "*")) {
            for (Path path : receipts) {
                String id = path.getFileName().toString().substring(PREFIX.length());
                if (id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
                    new Rm64LegacyImportStage(cache, parent, id).close();
            }
        }
    }

    private static boolean regular(Path path) {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    private void cleanup() throws IOException {
        if (!Files.isDirectory(receipt, LinkOption.NOFOLLOW_LINKS) || !regular(plan)) return;
        if (!Files.notExists(container, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(container, LinkOption.NOFOLLOW_LINKS) || !regular(marker)) return;
            Set<Path> files = new HashSet<>(), folders = new HashSet<>();
            Collections.addAll(folders, container, stage);
            Collections.addAll(files, marker, stage.resolve(".nomedia"),
                    stage.resolve(DATABASE), stage.resolve(DATABASE + "-journal"),
                    stage.resolve(DATABASE + "-wal"), stage.resolve(DATABASE + "-shm"));
            if (Files.isDirectory(stage, LinkOption.NOFOLLOW_LINKS)) {
                for (String relative : Files.readAllLines(plan)) {
                    Path item = stage.resolve(relative).normalize();
                    if (!item.startsWith(stage.resolve("res"))) return;
                    files.add(item);
                    while (folders.add(item.getParent())) item = item.getParent();
                }
            }
            // Check the complete tree before deleting anything. Files.walk does
            // not follow links. An unexpected object preserves the entire task.
            ArrayList<Path> owned = new ArrayList<>();
            try (Stream<Path> paths = Files.walk(container)) {
                for (Path path : (Iterable<Path>) paths::iterator) {
                    if (!(files.contains(path) && regular(path))
                            && !(folders.contains(path) && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))) {
                        Log.w("RM64LibraryImport", "暂存区含有未知文件或链接，已保留");
                        return;
                    }
                    owned.add(path);
                }
            }
            Collections.reverse(owned);
            for (Path path : owned) if (!path.equals(marker) && !path.equals(container)) Files.delete(path);
            Files.delete(marker);
            Files.delete(container);
        }
        if (regular(snapshot)) Files.delete(snapshot);
        Files.delete(plan);
        Files.delete(receipt);
    }

    @Override public void close() {
        try { cleanup(); }
        catch (IOException | UncheckedIOException | SecurityException error) {
            Log.w("RM64LibraryImport", "旧曲库临时副本清理未完成", error);
        }
    }
}
