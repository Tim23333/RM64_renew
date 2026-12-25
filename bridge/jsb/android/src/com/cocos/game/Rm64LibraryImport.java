package com.cocos.game;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import com.cocos.lib.GlobalObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Single-song native packages share the same storage, with per-format parser admission. */
public final class Rm64LibraryImport {
    private static final int REQUEST = 6402;
    private static final int DIRECTORY_REQUEST = 6403;
    private static final long MAX_AUDIO = 64L * 1024 * 1024;
    private static final long MAX_CHART = 8L * 1024 * 1024;
    private static final String TAG = "RM64LibraryImport";
    private static final String[] DIFFICULTIES = {"ez", "nm", "hd"};
    private static final Pattern MDE = Pattern.compile(".+_papa_(easy|normal|hard)\\.mde");
    private static final Pattern IMD = Pattern.compile(".+_([456])k_(ez|nm|hd)\\.imd");
    private static final String OFFICIAL_RATINGS = "rm64/ratings/official1760-anchors.properties";
    private static volatile String state = "idle";
    private static volatile String message = "";

    private Rm64LibraryImport() {}

    public static String status() {
        return state + "\n" + message;
    }

    static boolean busy() { return state.equals("picking") || state.equals("importing"); }

    public static synchronized void pick() {
        pick(REQUEST);
    }

    public static synchronized void pickDirectory() {
        pick(DIRECTORY_REQUEST);
    }

    private static void pick(int request) {
        if (busy()) return;
        try {
            Rm64LibraryLocation.root();
        } catch (IOException error) {
            failure(error);
            return;
        }
        message = "";
        state = "picking";
        Activity activity = GlobalObject.getActivity();
        activity.runOnUiThread(() -> {
            Intent intent;
            if (request == DIRECTORY_REQUEST) {
                intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:BlueCat3"));
            } else {
                intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");
            }
            try {
                activity.startActivityForResult(intent, request);
            } catch (android.content.ActivityNotFoundException error) {
                failure(error);
            }
        });
    }

    static synchronized void onActivityResult(int request, int result, Intent data) {
        if ((request != REQUEST && request != DIRECTORY_REQUEST) || !state.equals("picking")) return;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) {
            state = "cancelled";
            return;
        }
        state = "importing";
        Uri uri = data.getData();
        Activity activity = GlobalObject.getActivity();
        new Thread(() -> {
            try { finishImport(activity, uri, request == DIRECTORY_REQUEST); }
            catch (IOException | RuntimeException error) { failure(error); }
        }, "rm64-library-import").start();
    }

    /** Caller owns the local staging file and runs on a worker thread. */
    static String importStagedZip(Activity activity, File zip) throws IOException {
        synchronized (Rm64LibraryImport.class) {
            if (busy()) throw new IOException("已有导入任务");
            Rm64LibraryLocation.root();
            message = "";
            state = "importing";
        }
        try { return finishImport(activity, Uri.fromFile(zip), false); }
        catch (IOException | RuntimeException error) { failure(error); throw error; }
    }

    private static String finishImport(Activity activity, Uri uri, boolean directory) throws IOException {
        if (directory) message = "正在检查旧库目录和未完成的导入";
        String summary = directory
            ? Rm64LegacyLibraryDirectory.importTree(activity.getContentResolver(), uri, activity.getCacheDir().toPath(),
                Rm64LibraryLocation.root().toPath(), progress -> message = progress)
            : importSong(activity, uri);
        message = "导入完成 · " + summary;
        Log.i(TAG, "RM64_LIBRARY_IMPORT_READY " + message);
        state = "ready";
        return summary;
    }

    private static void failure(Exception error) {
        String phase = state.equals("importing") && message.startsWith("正在") ? message + " · " : "";
        String reason = error.getMessage();
        message = phase + (reason == null || reason.isEmpty() ? error.getClass().getSimpleName() : reason);
        Log.e(TAG, "RM64_LIBRARY_IMPORT_FAILED", error);
        state = "failed";
    }

    private static final class Media implements AutoCloseable {
        final Path path;
        final String name, digest;
        final long bytes;

        Media(Path path, String name, String digest, long bytes) {
            this.path = path;
            this.name = name;
            this.digest = digest;
            this.bytes = bytes;
        }

        @Override public void close() throws IOException { Files.deleteIfExists(path); }
    }

    private static Media stage(ZipInputStream zip, Path scratch, String name, long limit) throws IOException {
        Path file = Files.createTempFile(scratch, "rm64-import-", ".part");
        MessageDigest digest = Rm64PapaLibrary.digest();
        long size = 0;
        try (DigestOutputStream out = new DigestOutputStream(Files.newOutputStream(file), digest)) {
            byte[] bytes = new byte[65536];
            for (int count; (count = zip.read(bytes)) != -1;) {
                size += count;
                if (size > limit) throw new IOException("导入文件过大：" + name);
                out.write(bytes, 0, count);
            }
        } catch (IOException error) {
            Files.deleteIfExists(file);
            throw error;
        }
        return new Media(file, name, Rm64PapaLibrary.hex(digest.digest()), size);
    }

    private static String importSong(Activity activity, Uri uri) throws IOException {
        Path scratch = Files.createTempDirectory(activity.getCacheDir().toPath(), "rm64-song-");
        Map<String, Media> media = new LinkedHashMap<>();
        try {
            try (ZipInputStream zip = new ZipInputStream(activity.getContentResolver().openInputStream(uri))) {
                long budget = MAX_AUDIO + 12 * MAX_CHART;
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                    if (entry.isDirectory()) continue;
                    // ZIP paths are only used to obtain logical basenames. They are never written.
                    String name = new File(entry.getName().replace('\\', '/')).getName();
                    String lower = name.toLowerCase(Locale.ROOT);
                    Matcher mde = MDE.matcher(lower);
                    Matcher imd = IMD.matcher(lower);
                    String slot;
                    if (lower.endsWith(".mp3")) slot = "audio";
                    else if (lower.equals("cover.png") || lower.equals("cover.jpg")) slot = "title";
                    else if (lower.equals("background.png") || lower.equals("background.jpg")) slot = "background";
                    else if (mde.matches()) slot = "papa/" + DIFFICULTIES[
                        mde.group(1).equals("easy") ? 0 : mde.group(1).equals("normal") ? 1 : 2];
                    else if (imd.matches()) slot = imd.group(1) + "k/" + imd.group(2);
                    else {
                        byte[] ignored = new byte[65536];
                        for (int n; (n = zip.read(ignored)) != -1;) {
                            if ((budget -= n) < 0) throw new IOException("曲包展开后过大");
                        }
                        continue;
                    }
                    if (media.containsKey(slot)) throw new IOException("曲包有多个同类文件：" + slot);
                    Media file = stage(zip, scratch, name, slot.equals("audio") ? MAX_AUDIO : MAX_CHART);
                    media.put(slot, file);
                    if ((budget -= file.bytes) < 0) throw new IOException("曲包展开后过大");
                    if (mde.matches()) {
                        try {
                            Rm64Papa.inspectNative(Files.readAllBytes(file.path));
                        } catch (IllegalStateException error) {
                            throw new IOException("星动谱面解析失败：" + name, error);
                        }
                    }
                    if (imd.matches()) {
                        int difficulty = java.util.Arrays.asList(DIFFICULTIES).indexOf(imd.group(2));
                        if (!Rm64ClassicProbe.admitsImd(Files.readAllBytes(file.path),
                                Integer.parseInt(imd.group(1)), difficulty)) {
                            throw new IOException("经典谱面解析失败：" + name);
                        }
                    }
                }
            }
            Media audio = media.get("audio");
            if (audio == null || media.keySet().stream().noneMatch(slot -> slot.contains("/"))) {
                throw new IOException("曲包需要一首 MP3 和至少一个 IMD 或 MDE 谱面");
            }
            MediaMetadataRetriever metadata = new MediaMetadataRetriever();
            try {
                metadata.setDataSource(audio.path.toString());
                if (metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) == null) {
                    throw new IOException("MP3 音轨无法读取");
                }
            } finally {
                metadata.release();
            }
            return writeLibrary(activity, media, audio);
        } finally {
            for (Media staged : media.values()) staged.close();
            Files.deleteIfExists(scratch);
        }
    }

    private static String writeLibrary(Activity activity, Map<String, Media> media, Media audio) throws IOException {
        Properties officialRatings = new Properties();
        if (media.keySet().stream().anyMatch(slot -> slot.contains("k/"))) {
            try (InputStream input = activity.getAssets().open(OFFICIAL_RATINGS)) {
                officialRatings.load(input);
            }
        }
        File root = Rm64LibraryLocation.root();
        Rm64LibraryLocation.prepareMediaDirectory(root);
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(new File(root, Rm64LibrarySchema.DATABASE).getPath(), null,
                damaged -> { throw new android.database.sqlite.SQLiteException("曲库损坏，保留原件"); })) {
            if (!Rm64LibrarySchema.isEmpty(db)) Rm64LibrarySchema.validate(db);
            db.disableWriteAheadLogging();
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                long now = System.currentTimeMillis();
                if (Rm64LibrarySchema.isEmpty(db)) {
                    Rm64LibrarySchema.create(db);
                    db.execSQL("INSERT INTO metadata(id,schema_version,library_id,storage_state,created_at,updated_at)" +
                        " VALUES(1,5,?,'READY',?,?)", new Object[]{UUID.randomUUID().toString(), now, now});
                    db.execSQL("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared',?)",
                        new Object[]{UUID.randomUUID().toString()});
                }
                Rm64LibrarySchema.validate(db);
                String song = first(db, "SELECT song_id FROM songs WHERE audio_digest=? ORDER BY trashed,position,song_id LIMIT 1",
                    audio.digest);
                String title = audio.name.substring(0, audio.name.length() - 4);
                int added = 0;
                int restored = 0;
                int unrated = 0;
                boolean changed = false;
                if (song == null) {
                    song = "s_" + UUID.randomUUID().toString().replace("-", "");
                    String audioPath = publish(root, song, audio, ".mp3");
                    db.execSQL("INSERT INTO songs(song_id,storage_key,title,audio,audio_digest,position)" +
                        " VALUES(?,?,?,?,?,(SELECT coalesce(max(position),-1)+1 FROM songs))",
                        new Object[]{song, song, title, audioPath, audio.digest});
                    ref(db, song, null, "audio", audioPath, audio);
                    for (String kind : new String[]{"background", "title"}) {
                        Media image = media.get(kind);
                        if (image == null) continue;
                        String path = publish(root, song, image, image.name.toLowerCase(Locale.ROOT).endsWith(".png") ? ".png" : ".jpg");
                        db.execSQL("UPDATE songs SET " + (kind.equals("title") ? "title_image" : "background") +
                            "=? WHERE song_id=?", new Object[]{path, song});
                        ref(db, song, null, kind, path, image);
                    }
                    changed = true;
                } else {
                    String visible = first(db, "SELECT song_id FROM songs WHERE song_id=? AND trashed=0", song);
                    if (visible == null) throw new IOException("同音轨歌曲在回收区，请先恢复后导入");
                    title = first(db, "SELECT title FROM songs WHERE song_id=?", song);
                    String audioPath = first(db, "SELECT audio FROM songs WHERE song_id=?", song);
                    if (restore(root, audioPath, audio)) ++restored;
                }
                for (Map.Entry<String, Media> entry : media.entrySet()) {
                    String slot = entry.getKey();
                    if (!slot.contains("/")) continue;
                    Media chart = entry.getValue();
                    String chartPath = first(db, "SELECT file FROM charts WHERE song_id=? AND slot=? AND digest=?",
                        song, slot, chart.digest);
                    if (chartPath != null) {
                        if (restore(root, chartPath, chart)) ++restored;
                        continue;
                    }
                    String format = slot.startsWith("papa/") ? "mde" : "imd";
                    boolean classic = format.equals("imd");
                    int rating = classic ? officialRating(officialRatings, slot, chart.digest) : 1;
                    String ratingSource = classic ? (rating > 0 ? "official-anchor" : "unknown") : "import";
                    if (classic && rating == 0) ++unrated;
                    String path = publish(root, song, chart, "." + format);
                    String id = "c_" + UUID.randomUUID().toString().replace("-", "");
                    db.execSQL("INSERT INTO charts(chart_id,song_id,file,digest,slot,format,rating,rating_source,source_name)" +
                        " VALUES(?,?,?,?,?,?,?,?,?)", new Object[]{id,song,path,chart.digest,slot,format,rating,ratingSource,chart.name});
                    db.execSQL("INSERT INTO chart_revisions(chart_id,digest,file) VALUES(?,?,?)", new Object[]{id,chart.digest,path});
                    db.execSQL("INSERT OR IGNORE INTO default_charts(song_id,slot,chart_id) VALUES(?,?,?)", new Object[]{song,slot,id});
                    ref(db, song, id, "chart", path, chart);
                    ++added;
                }
                if (changed || added != 0) db.execSQL(
                    "UPDATE metadata SET catalog_revision=catalog_revision+1, updated_at=? WHERE id=1", new Object[]{now});
                db.setTransactionSuccessful();
                String result = added == 0 ? title + " · 已在曲库" : title + " · 已导入 " + added + " 张谱面";
                if (unrated != 0) result += " · " + unrated + " 张谱面未定级";
                return restored == 0 ? result : result + " · 已补齐 " + restored + " 个媒体文件";
            } finally {
                db.endTransaction();
            }
        }
    }

    static int officialRating(Properties ratings, String slot, String imdSha256) {
        String rating = ratings.getProperty(slot.substring(0, 1) + "." + imdSha256);
        return rating == null ? 0 : Integer.parseInt(rating);
    }

    private static String first(SQLiteDatabase db, String sql, String... args) {
        try (Cursor cursor = db.rawQuery(sql, args)) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    private static String publish(File root, String song, Media media, String extension) throws IOException {
        String relative = "res/song/" + song + "/" + media.digest + extension;
        File target = new File(root, relative);
        if (!target.getCanonicalFile().equals(target)) throw new IOException("曲库媒体目录包含不受支持的路径别名");
        publishMedia(target.toPath(), media);
        return relative;
    }

    private static boolean restore(File root, String relative, Media media) throws IOException {
        File target = new File(root, relative).getCanonicalFile();
        if (!relative.startsWith("res/") || !target.getPath().startsWith(new File(root.getCanonicalFile(), "res").getPath() + File.separator))
            throw new IOException("曲库媒体引用越界");
        return publishMedia(target.toPath(), media);
    }

    private static boolean publishMedia(Path path, Media media) throws IOException {
        if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("曲库媒体不是普通文件：" + path.getFileName());
            MessageDigest hash = Rm64PapaLibrary.digest();
            try (InputStream input = Files.newInputStream(path)) {
                byte[] bytes = new byte[65536];
                for (int n; (n = input.read(bytes)) != -1;) hash.update(bytes, 0, n);
            }
            if (Files.size(path) != media.bytes || !media.digest.equals(Rm64PapaLibrary.hex(hash.digest())))
                throw new IOException("曲库已有文件与登记摘要不符，原文件保留：" + path.getFileName());
            return false;
        }
        Files.createDirectories(path.getParent());
        // Private cache and the shared library can live on different mounts.
        Path staged = Files.createTempFile(path.getParent(), ".rm64-import-", ".part");
        try {
            Files.copy(media.path, staged, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.move(staged, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
        return true;
    }

    private static void ref(SQLiteDatabase db, String song, String chart, String kind, String path, Media media) {
        db.execSQL("INSERT INTO media_refs(media_id,song_id,chart_id,relative_path,original_name,digest,byte_length,kind)" +
            " VALUES(?,?,?,?,?,?,?,?)", new Object[]{UUID.randomUUID().toString(), song, chart, path, media.name,
                media.digest, media.bytes, kind});
    }
}
