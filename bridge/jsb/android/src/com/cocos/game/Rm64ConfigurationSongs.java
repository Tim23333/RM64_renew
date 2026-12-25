package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Local v5 catalog maintenance, dispatched on the configuration worker. */
public final class Rm64ConfigurationSongs {
    static final String START_DELAY_KEY = "play.startDelayMs";
    private static final String DISPLAY_TITLE = "rm64.display.title";
    private static final int MAX_START_DELAY_MS = 30000;
    private static final int SONG_PAGE = 20;
    private static final int CHART_PAGE = 30;
    private static final int MAX_CHART_BYTES = 8 * 1024 * 1024;
    private static final String DISPLAY_FIELDS = "s.song_id,COALESCE(t.value,s.title),COALESCE(a.value,'')";
    private static final String DISPLAY_FROM = " FROM songs s"
        + " LEFT JOIN song_attributes t ON t.song_id=s.song_id AND t.key='" + DISPLAY_TITLE + "'"
        + " LEFT JOIN song_attributes a ON a.song_id=s.song_id AND a.key='artist'";

    private Rm64ConfigurationSongs() {}

    public static JSONObject handle(String action, JSONObject args) throws Exception {
        try {
            switch (action) {
                case "song.list":
                    return list(args);
                case "song.detail":
                    return detail(text(args, "songId", "曲目 ID", false), offset(args));
                case "song.verify":
                    return inspect(text(args, "songId", "曲目 ID", false));
                case "library.scan":
                    return inspect(null);
                case "library.applyScan":
                    return applyScan(args);
                case "song.edit":
                case "song.trash":
                case "song.restore":
                case "song.purge":
                case "song.default":
                case "song.rating":
                    return mutate(action, text(args, "songId", "曲目 ID", false), args);
                default:
                    throw new IOException("未知的曲库管理操作");
            }
        } catch (SQLiteException error) {
            throw new IOException("曲库操作失败，请刷新后重试", error);
        }
    }

    private static JSONObject list(JSONObject args) throws IOException, JSONException {
        String query = text(args, "q", "搜索词", true).trim().toLowerCase(Locale.ROOT);
        Object trash = args.opt("trash");
        if (!(trash instanceof Boolean)) throw new IOException("请选择歌曲库或回收区");
        int offset = offset(args);
        List<SongRow> matches = new ArrayList<>();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor rows = db.rawQuery("SELECT " + DISPLAY_FIELDS
                 + ",(SELECT count(*) FROM charts c WHERE c.song_id=s.song_id)" + DISPLAY_FROM
                 + " WHERE s.trashed=?", new String[]{Boolean.TRUE.equals(trash) ? "1" : "0"})) {
            while (rows.moveToNext()) {
                String id = rows.getString(0);
                String title = rows.getString(1);
                if (title.toLowerCase(Locale.ROOT).contains(query) || id.toLowerCase(Locale.ROOT).contains(query))
                    matches.add(new SongRow(id, title, rows.getString(2), rows.getLong(3)));
            }
        }
        matches.sort(Comparator.comparing((SongRow song) -> song.title, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(song -> song.id));
        JSONArray entries = new JSONArray();
        for (int i = offset; i < matches.size() && entries.length() < SONG_PAGE; i++) {
            SongRow song = matches.get(i);
            entries.put(new JSONObject().put("songId", song.id).put("title", song.title)
                .put("artist", song.artist).put("chartCount", song.chartCount));
        }
        return new JSONObject().put("total", matches.size()).put("offset", offset).put("entries", entries);
    }

    private static JSONObject detail(String id, int offset) throws IOException, JSONException {
        String sql = "WITH details(id,title,artist,delay,trashed,chart_total) AS ("
            + "SELECT " + DISPLAY_FIELDS + ",p.value,s.trashed,"
            + "(SELECT count(*) FROM charts c WHERE c.song_id=s.song_id)" + DISPLAY_FROM
            + " LEFT JOIN song_attributes p ON p.song_id=s.song_id AND p.key='" + START_DELAY_KEY + "'"
            + " WHERE s.song_id=?),"
            + " page AS (SELECT c.chart_id,c.slot,c.format,c.rating,c.source_name,c.position,"
            + " EXISTS(SELECT 1 FROM default_charts d WHERE d.song_id=c.song_id AND d.slot=c.slot"
            + " AND d.chart_id=c.chart_id) AS selected FROM charts c JOIN details s ON c.song_id=s.id"
            + " ORDER BY c.position,c.chart_id LIMIT " + CHART_PAGE + " OFFSET ?)"
            + " SELECT s.*,c.chart_id,c.slot,c.format,c.rating,c.source_name,c.selected"
            + " FROM details s LEFT JOIN page c ON 1=1 ORDER BY c.position,c.chart_id";
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor rows = db.rawQuery(sql, new String[]{id, Integer.toString(offset)})) {
            if (!rows.moveToFirst()) throw songMissing();
            JSONArray charts = new JSONArray();
            JSONObject result = new JSONObject().put("songId", id).put("title", rows.getString(1))
                .put("artist", rows.getString(2)).put("delayMs", storedDelay(rows.getString(3)))
                .put("trashed", rows.getInt(4) != 0).put("chartTotal", rows.getLong(5))
                .put("offset", offset).put("charts", charts);
            do {
                if (!rows.isNull(6)) {
                    charts.put(new JSONObject().put("chartId", rows.getString(6)).put("slot", rows.getString(7))
                        .put("format", rows.getString(8)).put("rating", rows.getInt(9))
                        .put("sourceName", rows.getString(10)).put("selected", rows.getInt(11) != 0));
                }
            } while (rows.moveToNext());
            return result;
        }
    }

    private static JSONObject mutate(String action, String id, JSONObject args) throws IOException, JSONException {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                JSONObject result = mutateSong(db, action, id, args);
                if (result.optBoolean("changed")) {
                    if (!"song.purge".equals(action))
                        db.execSQL("UPDATE songs SET revision=revision+1 WHERE song_id=?", new Object[]{id});
                    db.execSQL("UPDATE metadata SET catalog_revision=catalog_revision+1,updated_at=? WHERE id=1",
                        new Object[]{System.currentTimeMillis()});
                }
                result.put("songId", id).put("catalogRevision",
                    count(db, "SELECT catalog_revision FROM metadata WHERE id=1"));
                db.setTransactionSuccessful();
                return result;
            } finally {
                db.endTransaction();
            }
        }
    }

    private static JSONObject mutateSong(SQLiteDatabase db, String action, String id, JSONObject args)
            throws IOException, JSONException {
        String state = first(db, "SELECT trashed FROM songs WHERE song_id=?", id);
        if (state == null) {
            if ("song.purge".equals(action) && first(db, "SELECT deletion_id FROM deletions"
                    + " WHERE profile_id IS NULL AND entity_kind='song' AND permanent=1 AND entity_id=?", id) != null) {
                return new JSONObject().put("changed", false).put("alreadyPurged", true)
                    .put("purged", true).put("mediaFilesDeleted", 0).put("mediaCleanupDeferred", true);
            }
            throw songMissing();
        }
        boolean trashed = "1".equals(state);
        switch (action) {
            case "song.trash":
            case "song.restore": {
                boolean target = "song.trash".equals(action);
                if (target != trashed)
                    db.execSQL("UPDATE songs SET trashed=? WHERE song_id=?", new Object[]{target ? 1 : 0, id});
                return new JSONObject().put("changed", target != trashed).put("trashed", target);
            }
            case "song.purge":
                if (!trashed) throw new IOException("请先将曲目移入回收区");
                return purge(db, id);
            case "song.edit": {
                requireActive(trashed);
                String title = editableText(args, "title", "曲名", false);
                String artist = editableText(args, "artist", "作者", true);
                int delay = integer(args, "delayMs", "开局延迟", MAX_START_DELAY_MS);
                boolean changed = attribute(db, id, DISPLAY_TITLE, title);
                changed |= attribute(db, id, "artist", artist);
                changed |= attribute(db, id, "metadata.artist.source", "manual");
                if (delay == 0) {
                    if (songAttribute(db, id, START_DELAY_KEY) != null) {
                        db.execSQL("DELETE FROM song_attributes WHERE song_id=? AND key=?", new Object[]{id, START_DELAY_KEY});
                        changed = true;
                    }
                } else changed |= attribute(db, id, START_DELAY_KEY, Integer.toString(delay));
                return new JSONObject().put("changed", changed).put("title", title).put("artist", artist).put("delayMs", delay);
            }
            default: {
                requireActive(trashed);
                String chart = text(args, "chartId", "谱面 ID", false);
                String slot = first(db, "SELECT slot FROM charts WHERE chart_id=? AND song_id=?", chart, id);
                if (slot == null) throw new IOException("此曲目没有该谱面，请刷新后重试");
                if ("song.default".equals(action)) {
                    boolean changed = !chart.equals(first(db,
                        "SELECT chart_id FROM default_charts WHERE song_id=? AND slot=?", id, slot));
                    if (changed) db.execSQL("INSERT OR REPLACE INTO default_charts(song_id,slot,chart_id) VALUES(?,?,?)",
                        new Object[]{id, slot, chart});
                    return new JSONObject().put("changed", changed).put("chartId", chart).put("slot", slot);
                }
                int rating = integer(args, "rating", "谱面评级", 65535);
                boolean changed = first(db, "SELECT 1 FROM charts WHERE chart_id=? AND rating=? AND rating_source='manual'",
                    chart, Integer.toString(rating)) == null;
                if (changed) db.execSQL("UPDATE charts SET rating=?,rating_source='manual' WHERE chart_id=?",
                    new Object[]{rating, chart});
                return new JSONObject().put("changed", changed).put("chartId", chart).put("rating", rating);
            }
        }
    }

    private static JSONObject purge(SQLiteDatabase db, String id) throws JSONException {
        String op = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        tombstone(db, op, now, "song", id);
        try (Cursor charts = db.rawQuery("SELECT chart_id FROM charts WHERE song_id=?", new String[]{id})) {
            while (charts.moveToNext()) tombstone(db, op, now, "chart", charts.getString(0));
        }
        String chartIds = "SELECT chart_id FROM charts WHERE song_id=?";
        String owned = " WHERE song_id=? OR chart_id IN (" + chartIds + ")";
        String mediaOwner = " WHERE song_id=? OR (song_id IS NULL AND chart_id IN (" + chartIds + "))";
        long mediaRefs = count(db, "SELECT count(*) FROM media_refs" + mediaOwner, id, id);
        long charts = count(db, "SELECT count(*) FROM charts WHERE song_id=?", id);
        long runs = count(db, "SELECT count(*) FROM runs" + owned, id, id);
        // Imported runs, aliases and historical revisions remain available for audit and export.
        // The song/chart tombstones hide these runs and fence late local saves.
        db.execSQL("DELETE FROM default_charts" + owned, new Object[]{id, id});
        db.execSQL("DELETE FROM media_refs" + mediaOwner, new Object[]{id, id});
        db.execSQL("UPDATE media_refs SET chart_id=NULL WHERE chart_id IN (" + chartIds + ")", new Object[]{id});
        db.execSQL("DELETE FROM platform_bindings" + owned, new Object[]{id, id});
        for (String table : new String[]{"playlist_members", "retained_ratings", "song_attributes", "charts", "songs"})
            db.execSQL("DELETE FROM " + table + " WHERE song_id=?", new Object[]{id});
        // External storage reclamation needs a separate durable reference check. This transaction owns only SQLite.
        return new JSONObject().put("changed", true).put("purged", true).put("alreadyPurged", false)
            .put("operationId", op).put("tombstones", charts + 1).put("chartsRemoved", charts)
            .put("retainedRuns", runs).put("mediaRefsRemoved", mediaRefs)
            .put("mediaFilesDeleted", 0).put("mediaCleanupDeferred", true);
    }

    private static void tombstone(SQLiteDatabase db, String op, long now, String kind, String id) {
        db.execSQL("INSERT INTO deletions(deletion_id,entity_kind,entity_id,identity_hash,permanent,deleted_at,operation_id)"
            + " VALUES(?,?,?,?,1,?,?)", new Object[]{UUID.randomUUID().toString(), kind, id,
                Rm64LocalRun.identityHash(id), now, op});
    }

    private static JSONObject applyScan(JSONObject args) throws IOException, JSONException {
        String libraryId = text(args, "libraryId", "曲库 ID", false);
        long expectedRevision = scanRevision(args.opt("catalogRevision"));
        String policy = text(args, "recordPolicy", "成绩处理方式", false);
        if ("delete".equals(policy)) throw new IOException("暂不支持删除指定旧修订的成绩，请选择保留成绩");
        if (!"keep".equals(policy)) throw new IOException("未知的成绩处理方式");
        List<ScanChange> changes = scanChanges(args.optJSONArray("changedCharts"));
        File root = Rm64LibraryLocation.root();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                long revision;
                try (Cursor row = db.rawQuery("SELECT library_id,catalog_revision FROM metadata"
                        + " WHERE id=1 AND storage_state='READY'", null)) {
                    if (!row.moveToFirst()) throw new IOException("曲库尚未就绪，请重新扫描");
                    if (!libraryId.equals(row.getString(0))) throw new IOException("曲库已切换，请重新扫描");
                    revision = row.getLong(1);
                }
                if (revision != expectedRevision) throw new IOException("曲库版本已变化，请重新扫描");
                Set<String> songs = new HashSet<>();
                for (ScanChange change : changes) {
                    registerScanChange(db, root, change);
                    songs.add(change.songId);
                }
                if (!changes.isEmpty()) {
                    for (String song : songs)
                        db.execSQL("UPDATE songs SET revision=revision+1 WHERE song_id=?", new Object[]{song});
                    db.execSQL("UPDATE metadata SET catalog_revision=catalog_revision+1,updated_at=? WHERE id=1",
                        new Object[]{System.currentTimeMillis()});
                    // Shared files can be edited while the worker checks other charts in this batch.
                    for (ScanChange change : changes) verifiedScanFile(root, change, false);
                    revision++;
                }
                JSONObject result = new JSONObject().put("libraryId", libraryId).put("catalogRevision", revision)
                    .put("changed", !changes.isEmpty()).put("appliedCharts", changes.size())
                    .put("recordPolicy", policy).put("recordsDeleted", 0);
                db.setTransactionSuccessful();
                return result;
            } finally {
                db.endTransaction();
            }
        }
    }

    private static long scanRevision(Object value) throws IOException {
        if (value instanceof Number) {
            try {
                long revision = new BigDecimal(value.toString()).longValueExact();
                if (revision >= 0 && revision < Long.MAX_VALUE) return revision;
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                throw new IOException("扫描回执的曲库版本无效，请重新扫描", invalid);
            }
        }
        throw new IOException("扫描回执的曲库版本无效，请重新扫描");
    }

    private static List<ScanChange> scanChanges(JSONArray rows) throws IOException {
        if (rows == null) throw new IOException("缺少扫描变更清单，请重新扫描");
        List<ScanChange> changes = new ArrayList<>();
        Set<String> charts = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) throw new IOException("扫描变更清单格式无效，请重新扫描");
            ScanChange change = new ScanChange(row);
            if (!charts.add(change.chartId)) throw new IOException("扫描变更清单包含重复谱面：" + change.chartId);
            changes.add(change);
        }
        return changes;
    }

    private static void registerScanChange(SQLiteDatabase db, File root, ScanChange change) throws IOException {
        String slot, format, sourceName;
        long nextRevision;
        try (Cursor row = db.rawQuery("SELECT c.file,c.digest,c.slot,c.format,c.source_name,c.revision"
                + " FROM charts c JOIN songs s ON s.song_id=c.song_id"
                + " JOIN chart_revisions r ON r.chart_id=c.chart_id AND r.digest=c.digest"
                + " WHERE s.trashed=0 AND c.song_id=? AND c.chart_id=?",
                new String[]{change.songId, change.chartId})) {
            if (!row.moveToFirst() || !change.path.equals(row.getString(0)) || !change.oldDigest.equals(row.getString(1)))
                throw new IOException("谱面登记已变化，请重新扫描：" + change.chartId);
            slot = row.getString(2);
            format = row.getString(3);
            sourceName = row.getString(4);
            nextRevision = row.getLong(5) + 1;
            if (nextRevision < 0) throw new IOException("谱面修订号超出范围：" + change.chartId);
        }
        byte[] bytes = verifiedScanFile(root, change, true).data;
        validateScannedChart(change.chartId, slot, format, bytes);
        db.execSQL("UPDATE charts SET digest=?,revision=? WHERE chart_id=?",
            new Object[]{change.newDigest, nextRevision, change.chartId});
        db.execSQL("INSERT OR IGNORE INTO chart_revisions(chart_id,digest,file,revision) VALUES(?,?,?,?)",
            new Object[]{change.chartId, change.newDigest, change.path, nextRevision});
        db.execSQL("UPDATE media_refs SET digest=?,byte_length=?"
                + " WHERE song_id=? AND chart_id=? AND kind='chart' AND relative_path=? AND digest=?",
            new Object[]{change.newDigest, bytes.length, change.songId, change.chartId, change.path, change.oldDigest});
        db.execSQL("INSERT INTO media_refs(media_id,song_id,chart_id,relative_path,original_name,digest,byte_length,kind)"
                + " SELECT ?,?,?,?,?,?,?,'chart' WHERE NOT EXISTS(SELECT 1 FROM media_refs"
                + " WHERE song_id=? AND chart_id=? AND kind='chart' AND relative_path=? AND digest=?)",
            new Object[]{UUID.randomUUID().toString(), change.songId, change.chartId, change.path,
                sourceName, change.newDigest, bytes.length, change.songId, change.chartId, change.path, change.newDigest});
    }

    private static FileCheck verifiedScanFile(File root, ScanChange change, boolean capture) throws IOException {
        FileCheck file = checkFile(root, change.path, true, MAX_CHART_BYTES, capture);
        if ("too_large".equals(file.status)) throw new IOException("谱面超过 8 MiB：" + change.chartId);
        if (!"ok".equals(file.status) || !change.newDigest.equals(file.digest))
            throw new IOException("扫描后谱面文件已变化或无法安全读取，请重新扫描：" + change.chartId);
        return file;
    }

    private static void validateScannedChart(String chartId, String slot, String format, byte[] bytes) throws IOException {
        if ("imd".equals(format) && slot.matches("[456]k/(ez|nm|hd)")) {
            int difficulty = slot.endsWith("/ez") ? 0 : slot.endsWith("/nm") ? 1 : 2;
            if (!Rm64ClassicProbe.admitsImd(bytes, slot.charAt(0) - '0', difficulty))
                throw new IOException("经典谱面解析失败：" + chartId);
        } else if ("mde".equals(format) && slot.matches("papa/(ez|nm|hd)")) {
            try {
                Rm64Papa.inspectNative(bytes);
            } catch (IllegalStateException error) {
                throw new IOException("星动谱面解析失败：" + chartId, error);
            }
        } else {
            throw new IOException("谱面格式或槽位不受支持：" + chartId);
        }
    }

    private static JSONObject inspect(String songId) throws IOException, JSONException {
        // A single statement pins the catalog revision to the rows inspected. Hash files after reading metadata.
        String sql = "WITH scope AS (SELECT * FROM songs WHERE "
            + (songId == null ? "trashed=0" : "song_id=?") + "), objects(kind,song_id,chart_id,path,digest) AS ("
            + " SELECT 'audio',song_id,'',audio,audio_digest FROM scope"
            + " UNION ALL SELECT 'chart',c.song_id,c.chart_id,c.file,c.digest FROM charts c JOIN scope s ON c.song_id=s.song_id"
            + " UNION ALL SELECT 'media',song_id,'',title_image,'' FROM scope WHERE title_image<>''"
            + " UNION SELECT 'media',song_id,'',background,'' FROM scope WHERE background<>''"
            + " UNION SELECT 'media',m.song_id,'',m.relative_path,'' FROM media_refs m JOIN scope s ON m.song_id=s.song_id"
            + " WHERE m.kind IN ('video','attachment'))"
            + " SELECT m.library_id,m.catalog_revision,(SELECT count(*) FROM scope),o.*"
            + " FROM metadata m LEFT JOIN objects o ON 1=1 WHERE m.id=1 ORDER BY o.kind,o.song_id,o.chart_id,o.path";
        File root = Rm64LibraryLocation.root();
        List<MediaRow> items = new ArrayList<>();
        JSONObject result;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
             Cursor rows = db.rawQuery(sql, songId == null ? null : new String[]{songId})) {
            if (!rows.moveToFirst()) throw new IOException("曲库缺少扫描版本");
            if (songId != null && rows.getLong(2) == 0) throw songMissing();
            result = new JSONObject().put("libraryId", rows.getString(0))
                .put("catalogRevision", rows.getLong(1)).put("songsChecked", rows.getLong(2));
            do {
                if (!rows.isNull(3)) items.add(new MediaRow(rows.getString(3), rows.getString(4), rows.getString(5),
                    rows.getString(6), rows.getString(7)));
            } while (rows.moveToNext());
        }
        return inspectFiles(root, items, result, songId);
    }

    private static JSONObject inspectFiles(File root, List<MediaRow> items, JSONObject result, String songId)
            throws JSONException {
        int missingAudio = 0;
        int missingCharts = 0;
        int missingMedia = 0;
        int chartsChecked = 0;
        JSONArray issues = new JSONArray();
        JSONArray changed = new JSONArray();
        Map<String, FileCheck> checked = new HashMap<>();
        for (MediaRow row : items) {
            boolean chart = "chart".equals(row.kind);
            boolean audio = "audio".equals(row.kind);
            if (chart) chartsChecked++;
            // Optional artwork/attachments only need an existence check; never open images or videos.
            boolean hash = chart || audio;
            FileCheck file = checked.computeIfAbsent(row.kind + '\n' + row.path, key -> checkFile(root, row.path, hash));
            if ("missing".equals(file.status)) {
                if (chart) missingCharts++;
                else if (audio) missingAudio++;
                else missingMedia++;
                issues.put(issue(row, file.status, "缺少资源"));
            } else if (!"ok".equals(file.status)) {
                issues.put(issue(row, file.status, "无法安全读取资源"));
            } else if (hash && !row.digest.matches("[0-9a-f]{64}")) {
                issues.put(issue(row, "invalid_digest", "登记的资源摘要无效"));
            } else if (hash && !row.digest.equals(file.digest)) {
                issues.put(issue(row, "digest_mismatch", "资源内容与登记摘要不符"));
                if (chart) changed.put(new JSONObject().put("songId", row.songId).put("chartId", row.chartId)
                    .put("path", row.path).put("oldDigest", row.digest).put("newDigest", file.digest));
            }
        }
        if (songId != null) result.put("songId", songId);
        return result.put("ok", issues.length() == 0).put("issues", issues).put("changedCharts", changed)
            .put("chartsChecked", chartsChecked).put("missingAudio", missingAudio)
            .put("missingCharts", missingCharts).put("missingMedia", missingMedia);
    }

    private static String issue(MediaRow row, String status, String message) {
        return message + "（" + status + "，曲目 " + row.songId
            + (row.chartId.isEmpty() ? "" : "，谱面 " + row.chartId) + "）：" + row.path;
    }

    private static FileCheck checkFile(File root, String relative, boolean hash) {
        return checkFile(root, relative, hash, Long.MAX_VALUE, false);
    }

    private static FileCheck checkFile(File root, String relative, boolean hash, long limit, boolean capture) {
        if (relative.isEmpty()) return new FileCheck("missing", "");
        File file;
        try {
            file = Rm64LibraryLocation.media(root, relative);
            if (!file.equals(new File(root, relative)) || relative.indexOf('\\') >= 0)
                return new FileCheck("invalid_path", "");
        } catch (IOException | SecurityException error) {
            return new FileCheck("invalid_path", "");
        }
        try {
            BasicFileAttributes before = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile()) return new FileCheck("invalid_path", "");
            if (!hash) return new FileCheck("ok", "");
            if (before.size() > limit) return new FileCheck("too_large", "");
            ByteArrayOutputStream captured = capture ? new ByteArrayOutputStream((int) before.size()) : null;
            MessageDigest digest = Rm64PapaLibrary.digest();
            long bytes = 0;
            try (InputStream in = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                byte[] block = new byte[65536];
                for (int n; (n = in.read(block)) != -1;) {
                    digest.update(block, 0, n);
                    bytes += n;
                    if (bytes > limit) return new FileCheck("too_large", "");
                    if (captured != null) captured.write(block, 0, n);
                }
            }
            BasicFileAttributes after = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (bytes != before.size() || bytes != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey()))
                return new FileCheck("file_changed", "");
            return new FileCheck("ok", Rm64PapaLibrary.hex(digest.digest()), captured == null ? null : captured.toByteArray());
        } catch (NoSuchFileException error) {
            return new FileCheck("missing", "");
        } catch (IOException | SecurityException error) {
            return new FileCheck("unreadable", "");
        }
    }

    private static boolean attribute(SQLiteDatabase db, String id, String key, String value) {
        if (value.equals(songAttribute(db, id, key))) return false;
        db.execSQL("INSERT OR REPLACE INTO song_attributes(song_id,key,value) VALUES(?,?,?)",
            new Object[]{id, key, value});
        return true;
    }

    private static String songAttribute(SQLiteDatabase db, String id, String key) {
        return first(db, "SELECT value FROM song_attributes WHERE song_id=? AND key=?", id, key);
    }

    private static String first(SQLiteDatabase db, String sql, String... args) {
        try (Cursor row = db.rawQuery(sql, args)) {
            return row.moveToFirst() ? row.getString(0) : null;
        }
    }

    private static long count(SQLiteDatabase db, String sql, String... args) {
        return Long.parseLong(first(db, sql, args));
    }

    private static int storedDelay(String value) {
        if (value == null) return 0;
        try {
            int delay = Integer.parseInt(value);
            return delay >= 0 && delay <= MAX_START_DELAY_MS ? delay : 0;
        } catch (NumberFormatException invalid) {
            // The old reader uses a disabled delay for invalid stored metadata.
            return 0;
        }
    }

    private static int offset(JSONObject args) throws IOException {
        return args.has("offset") ? integer(args, "offset", "分页偏移", Integer.MAX_VALUE) : 0;
    }

    private static int integer(JSONObject args, String key, String label, int max) throws IOException {
        Object value = args.opt(key);
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            if (number >= 0 && number <= max && number == Math.floor(number)) return (int) number;
        }
        throw new IOException(label + "必须是 0～" + max + " 的整数");
    }

    private static String text(JSONObject args, String key, String label, boolean empty) throws IOException {
        Object value = args.opt(key);
        if (!(value instanceof String) || (!empty && ((String) value).trim().isEmpty()))
            throw new IOException(label + (empty ? "必须为文本" : "不能为空"));
        return (String) value;
    }

    private static String editableText(JSONObject args, String key, String label, boolean empty) throws IOException {
        String value = text(args, key, label, empty);
        if (value.length() > 4096 || value.chars().anyMatch(Character::isISOControl))
            throw new IOException(label + "最多 4096 个字符，且不能包含换行或控制字符");
        return value.trim();
    }

    private static void requireActive(boolean trashed) throws IOException {
        if (trashed) throw new IOException("请先从回收区恢复曲目");
    }

    private static IOException songMissing() {
        return new IOException("曲目不存在或已彻底删除，请刷新曲库");
    }

    private static final class ScanChange {
        final String songId, chartId, path, oldDigest, newDigest;

        ScanChange(JSONObject row) throws IOException {
            songId = text(row, "songId", "曲目 ID", false);
            chartId = text(row, "chartId", "谱面 ID", false);
            path = text(row, "path", "谱面路径", false);
            oldDigest = text(row, "oldDigest", "旧谱面摘要", false);
            newDigest = text(row, "newDigest", "新谱面摘要", false);
            if (!oldDigest.matches("[0-9a-f]{64}") || !newDigest.matches("[0-9a-f]{64}") || oldDigest.equals(newDigest))
                throw new IOException("扫描变更的谱面摘要无效：" + chartId);
        }
    }

    private static final class SongRow {
        final String id, title, artist;
        final long chartCount;

        SongRow(String id, String title, String artist, long chartCount) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.chartCount = chartCount;
        }
    }

    private static final class MediaRow {
        final String kind, songId, chartId, path, digest;

        MediaRow(String kind, String songId, String chartId, String path, String digest) {
            this.kind = kind;
            this.songId = songId;
            this.chartId = chartId;
            this.path = path;
            this.digest = digest;
        }
    }

    private static final class FileCheck {
        final String status, digest;
        final byte[] data;

        FileCheck(String status, String digest) {
            this(status, digest, null);
        }

        FileCheck(String status, String digest, byte[] data) {
            this.status = status;
            this.digest = digest;
            this.data = data;
        }
    }
}
