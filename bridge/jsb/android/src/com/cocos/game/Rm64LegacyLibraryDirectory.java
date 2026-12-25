package com.cocos.game;

import android.content.ContentResolver;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import static com.cocos.game.Rm64LegacyLibraryDatabase.require;

/** Explicit SAF import. The selected tree is read-only and never becomes a live library. */
final class Rm64LegacyLibraryDirectory {
    private static final String DATABASE = Rm64LibrarySchema.DATABASE;
    private static final String MEDIA = "SELECT audio,audio_digest,NULL,trashed=0 FROM songs"
        + " UNION ALL SELECT background,'',NULL,0 FROM songs"
        + " UNION ALL SELECT title_image,'',NULL,0 FROM songs"
        + " UNION ALL SELECT c.file,c.digest,NULL,EXISTS(SELECT 1 FROM default_charts d JOIN songs s ON s.song_id=d.song_id"
        + " WHERE d.chart_id=c.chart_id AND d.song_id=c.song_id AND s.trashed=0) FROM charts c"
        + " UNION ALL SELECT file,digest,NULL,0 FROM chart_revisions"
        + " UNION ALL SELECT relative_path,digest,byte_length,0 FROM media_refs";

    private Rm64LegacyLibraryDirectory() {}

    interface Source {
        Source child(String name, boolean fresh) throws IOException;
        boolean directory();
        InputStream open() throws IOException;
        long size() throws IOException;
    }

    static String importTree(ContentResolver resolver, Uri tree, Path cache, Path target, Consumer<String> progress) throws IOException {
        String root = DocumentsContract.getTreeDocumentId(tree);
        return importDirectory(new Document(resolver, tree, root, true, -1), cache, target, progress);
    }

    static synchronized String importDirectory(Source selected, Path cache, Path target, Consumer<String> progress) throws IOException {
        Path parent = target.getParent();
        require(parent.toFile().getCanonicalFile().equals(parent.toAbsolutePath().toFile()), "RM64 存储路径包含链接");
        Rm64LegacyImportStage.recover(cache, parent);
        require(!exists(target), "RM64 已有 v5 曲库，本次导入未修改现有歌曲、成绩或设置");
        Source library = selected;
        Source original = library.child(DATABASE, true);
        if (original == null) {
            Source rm64 = selected.child("RM64", false);
            library = rm64 != null && rm64.directory() ? rm64.child("local", false) : null;
            original = library != null && library.directory() ? library.child(DATABASE, true) : null;
        }
        require(original != null && !original.directory(), "所选目录没有旧版 RM-library.sqlite，请选择 BlueCat3 或其中的旧曲库目录");
        requireOffline(library);

        Files.createDirectories(parent);
        progress.accept("正在检查旧库快照空间");
        long size = measure(original);
        checkSpace(cache, size, "旧库快照");
        try (Rm64LegacyImportStage task = Rm64LegacyImportStage.create(cache, parent)) {
            progress.accept("正在复制旧库快照");
            String sourceHash = transfer(original, task.snapshot, size).hex();
            progress.accept("正在校验并转换旧曲库");
            checkSpace(parent, size, "v5 数据库");
            task.prepare();
            Rm64LegacyLibraryDatabase.convert(task.snapshot.toFile(), task.stage.resolve(DATABASE).toFile());
            String summary;
            try (SQLiteDatabase db = Rm64LibrarySchema.open(task.stage.toFile(), false)) {
                progress.accept("正在检查媒体文件和可用空间");
                Map<String, Media> inventory = inventory(db);
                int missing = planMedia(library, task.stage, inventory);
                inventory.values().removeIf(media -> media.source == null);
                task.recordMedia(inventory.keySet());
                int copied = 0;
                for (Map.Entry<String, Media> entry : inventory.entrySet()) {
                    Media media = entry.getValue();
                    if (copied % 16 == 0)
                        progress.accept("正在校验并复制曲库文件 " + copied + "/" + inventory.size());
                    copyMedia(task.stage, entry.getKey(), media);
                    copied++;
                }
                summary = "BlueCat3 · " + count(db, "songs WHERE trashed=0") + " 首歌曲 · "
                    + count(db, "runs") + " 条成绩 · " + count(db, "deletions") + " 条删除记录";
                if (missing > 0) summary += " · " + missing + " 个可选或历史文件未找到";
            }
            progress.accept("正在核对源库并发布 v5");
            requireOffline(library);
            Source latest = library.child(DATABASE, true);
            require(latest != null && sourceHash.equals(transfer(latest, null, -1).hex()), "旧曲库在导入期间发生变化，请关闭旧版应用后重试");
            requireOffline(library);
            require(!exists(target), "RM64 已有 v5 曲库，本次导入未修改现有数据");
            Files.move(task.stage, target);
            return summary;
        }
    }

    private static long measure(Source entry) throws IOException {
        long bytes = entry.size();
        return bytes >= 0 ? bytes : transfer(entry, null, -1).bytes;
    }

    // Keep room for both games' SQLite journals and for allocation overhead.
    private static void checkSpace(Path folder, long bytes, String phase) throws IOException {
        long available = folder.toFile().getUsableSpace();
        long mib = 1024 * 1024;
        if (bytes > available - 32 * mib) {
            long estimate = bytes / mib + (bytes % mib == 0 ? 0 : 1);
            throw new IOException(phase + "空间不足，预计需要 " + estimate
                + " MiB，当前可用 " + (available / mib) + " MiB，另需保留 32 MiB");
        }
    }

    private static void requireOffline(Source library) throws IOException {
        for (String suffix : new String[]{"-wal", "-journal"}) {
            Source sidecar = library.child(DATABASE + suffix, true);
            if (sidecar == null) continue;
            try (InputStream input = sidecar.open()) {
                require(input.read() == -1, "旧曲库仍有活动日志，请关闭旧版应用后重试");
            }
        }
    }

    private static Map<String, Media> inventory(SQLiteDatabase db) throws IOException {
        Map<String, Media> entries = new TreeMap<>();
        Map<String, String> folded = new HashMap<>();
        try (Cursor rows = db.rawQuery(MEDIA, null)) {
            while (rows.moveToNext()) {
                String path = rows.getString(0);
                boolean required = rows.getInt(3) != 0;
                if (path == null || path.isEmpty()) {
                    require(!required, "旧曲库有歌曲缺少音轨或默认谱面引用");
                    continue;
                }
                validatePath(path);
                String prior = folded.putIfAbsent(path.toLowerCase(Locale.ROOT), path);
                require(prior == null || prior.equals(path), "旧曲库有大小写冲突的媒体路径：" + path);
                Media media = entries.computeIfAbsent(path, ignored -> new Media());
                media.required |= required;
                String digest = rows.getString(1);
                if (digest != null && !digest.isEmpty()) {
                    require(digest.matches("[0-9a-fA-F]{64}") && (media.sha == null || media.sha.equalsIgnoreCase(digest)),
                        "媒体 SHA-256 声明无效或冲突：" + path);
                    media.sha = digest.toLowerCase(Locale.ROOT);
                }
                if (!rows.isNull(2)) {
                    long bytes = rows.getLong(2);
                    require(rows.getType(2) == Cursor.FIELD_TYPE_INTEGER && bytes >= 0 && (media.bytes < 0 || media.bytes == bytes),
                        "媒体长度声明无效或冲突：" + path);
                    media.bytes = bytes;
                }
            }
        }
        return entries;
    }

    private static void validatePath(String path) throws IOException {
        String[] parts = path.split("/", -1);
        require(parts.length >= 2 && "res".equals(parts[0]), "媒体路径超出旧曲库 res 目录：" + path);
        for (String part : parts) {
            require(!part.isEmpty() && !part.endsWith(".") && !part.endsWith(" ")
                && !part.matches(".*[\\\\:*?\"<>|\\p{Cntrl}].*")
                && !part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?"),
                "旧曲库媒体路径无效：" + path);
        }
    }

    private static int planMedia(Source library, Path stage, Map<String, Media> inventory) throws IOException {
        int missing = 0;
        long required = 0;
        for (Map.Entry<String, Media> item : inventory.entrySet()) {
            String path = item.getKey();
            Media media = item.getValue();
            Source entry = library;
            for (String part : path.split("/")) {
                if (entry == null) break;
                require(entry.directory(), "媒体父目录无效：" + path);
                entry = entry.child(part, false);
            }
            if (entry == null) {
                require(!media.required, "缺少旧曲库的音轨或默认谱面：" + path);
                missing++;
                continue;
            }
            require(!entry.directory(), "媒体引用不是文件：" + path);
            long size = measure(entry);
            require(media.bytes < 0 || media.bytes == size, "媒体长度校验失败：" + path);
            require(size <= Long.MAX_VALUE - required, "曲库媒体大小超出范围");
            required += size;
            media.bytes = size;
            media.source = entry;
        }
        checkSpace(stage, required, "曲库媒体");
        return missing;
    }

    private static void copyMedia(Path stage, String path, Media media) throws IOException {
        Path dest = stage.resolve(path);
        require(dest.toFile().getCanonicalFile().equals(dest.toAbsolutePath().toFile()), "媒体暂存路径包含链接");
        Files.createDirectories(dest.getParent());
        Copy copy = transfer(media.source, dest, media.bytes);
        require(media.sha == null || media.sha.equals(copy.hex()), "媒体 SHA-256 校验失败：" + path);
    }

    private static int count(SQLiteDatabase db, String table) {
        try (Cursor row = db.rawQuery("SELECT count(*) FROM " + table, null)) {
            row.moveToFirst();
            return row.getInt(0);
        }
    }

    private static boolean exists(Path path) { return Files.exists(path, LinkOption.NOFOLLOW_LINKS); }

    private static Copy transfer(Source source, Path path, long expected) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
        long bytes = 0;
        try (InputStream input = source.open();
             FileChannel channel = path == null ? null : FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            OutputStream output = channel == null ? null : Channels.newOutputStream(channel);
            long checked = 0;
            byte[] buffer = new byte[256 * 1024];
            for (int length; (length = input.read(buffer)) != -1;) {
                if (output != null) {
                    require(bytes <= expected - length, "复制时源文件长度发生变化：" + path.getFileName());
                    if (bytes >= checked) {
                        checkSpace(path.getParent(), expected - bytes, "复制文件");
                        checked = bytes + 4 * 1024 * 1024;
                    }
                    output.write(buffer, 0, length);
                }
                digest.update(buffer, 0, length);
                bytes += length;
            }
            if (channel != null) {
                require(bytes == expected, "复制时源文件长度发生变化：" + path.getFileName());
                channel.force(true);
            }
        }
        return new Copy(bytes, digest.digest());
    }

    private static final class Media {
        Source source;
        String sha;
        long bytes = -1;
        boolean required;
    }

    private static final class Copy {
        final long bytes;
        final byte[] digest;
        Copy(long bytes, byte[] digest) { this.bytes = bytes; this.digest = digest; }
        String hex() {
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        }
    }

    private static final class Document implements Source {
        final ContentResolver resolver;
        final Uri tree;
        final String id;
        final boolean directory;
        final long bytes;
        Map<String, Document> children;
        Document(ContentResolver resolver, Uri tree, String id, boolean directory, long bytes) {
            this.bytes = bytes;
            this.resolver = resolver;
            this.tree = tree;
            this.id = id;
            this.directory = directory;
        }
        public long size() { return bytes; }
        public boolean directory() { return directory; }
        public Source child(String name, boolean fresh) throws IOException {
            require(directory, "所选 BlueCat3 来源不是目录");
            if (children == null || fresh) {
                String[] fields = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
                Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
                Map<String, Document> listed = new HashMap<>();
                try (Cursor rows = resolver.query(uri, fields, null, null, null)) {
                    require(rows != null, "无法读取所选 BlueCat3 目录");
                    while (rows.moveToNext()) {
                        String childName = rows.getString(1);
                        Document child = new Document(resolver, tree, rows.getString(0),
                            DocumentsContract.Document.MIME_TYPE_DIR.equals(rows.getString(2)), rows.isNull(3) ? -1 : rows.getLong(3));
                        require(listed.put(childName, child) == null, "所选目录存在同名文件：" + childName);
                    }
                }
                if (children != null) {
                    for (Map.Entry<String, Document> item : listed.entrySet()) {
                        Document old = children.get(item.getKey());
                        if (old != null && old.id.equals(item.getValue().id) && old.directory == item.getValue().directory)
                            item.setValue(old);
                    }
                }
                children = listed;
            }
            return children.get(name);
        }
        public InputStream open() throws IOException {
            require(!directory, "旧曲库引用指向目录");
            InputStream input = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id));
            require(input != null, "无法读取所选目录中的文件");
            return input;
        }
    }
}
