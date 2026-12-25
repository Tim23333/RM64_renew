package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Local v5 song categories, called on the configuration worker. */
public final class Rm64ConfigurationClasses {
    private static final String ALL = "all";
    private static final String FAVORITES = "favorites";
    private static final int PAGE_SIZE = 20;
    private static final int LAST_GAME_SLOT = 9;

    // Same effective filter slots as Rm64ClassicLibrary; hidden mappings still occupy their slots.
    private static final String GAME_SLOTS =
        "SELECT ps.slot,p.playlist_id FROM playlist_slots ps JOIN playlists p USING(playlist_id)"
        + " WHERE ps.platform='android' AND ps.slot BETWEEN 1 AND " + LAST_GAME_SLOT;
    private static final String EFFECTIVE = "p.visible=1 AND p.playlist_id NOT IN ('all','favorites')";
    private static final String CLASS_LIST =
        "WITH categories(id,name,sort_group,position) AS ("
        + " SELECT 'all','全部',0,0 UNION ALL SELECT 'favorites','收藏',1,0"
        + " UNION ALL SELECT p.playlist_id,p.name,"
        + " CASE WHEN ps.slot IS NULL THEN 3 ELSE 2 END,coalesce(ps.slot,p.position)"
        + " FROM playlists p LEFT JOIN playlist_slots ps ON ps.playlist_id=p.playlist_id"
        + " AND ps.platform='android' AND ps.slot BETWEEN 1 AND " + LAST_GAME_SLOT
        + " AND " + EFFECTIVE + " WHERE p.playlist_id NOT IN ('all','favorites')),"
        + " counts AS (SELECT m.playlist_id,count(*) AS n FROM playlist_members m"
        + " JOIN songs s USING(song_id) WHERE s.trashed=0 GROUP BY m.playlist_id)"
        + " SELECT c.id,c.name,CASE WHEN c.id='all' THEN (SELECT count(*) FROM songs WHERE trashed=0)"
        + " ELSE coalesce(counts.n,0) END,c.sort_group<>3"
        + " FROM categories c LEFT JOIN counts ON counts.playlist_id=c.id"
        + " ORDER BY c.sort_group,c.position,c.id";
    private static final String MEMBER_LIST =
        "WITH chosen(id) AS (SELECT ?), active AS ("
        + " SELECT s.song_id,coalesce(t.value,s.title) AS title FROM songs s"
        + " LEFT JOIN song_attributes t ON t.song_id=s.song_id AND t.key='rm64.display.title'"
        + " WHERE s.trashed=0)"
        + " SELECT a.song_id,a.title,CASE WHEN c.id='all' OR m.song_id IS NOT NULL THEN 1 ELSE 0 END"
        + " FROM chosen c LEFT JOIN active a ON 1=1"
        + " LEFT JOIN playlist_members m ON m.playlist_id=c.id AND m.song_id=a.song_id"
        + " WHERE c.id IN ('all','favorites') OR EXISTS(SELECT 1 FROM playlists p WHERE p.playlist_id=c.id)"
        + " ORDER BY a.title COLLATE NOCASE,a.title,a.song_id";

    private Rm64ConfigurationClasses() {}

    public static JSONObject handle(String action, JSONObject args) throws Exception {
        boolean write;
        switch (action) {
            case "class.list":
            case "class.members":
                write = false;
                break;
            case "class.create":
            case "class.rename":
            case "class.move":
            case "class.publish":
            case "class.delete":
            case "class.saveMembers":
                write = true;
                break;
            default:
                throw new IOException("未知的分类操作");
        }
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), write)) {
            if (!write) return action.equals("class.list") ? list(db) : members(db, args);
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                JSONObject result = mutate(db, action, args);
                db.setTransactionSuccessful();
                return result;
            } finally {
                db.endTransaction();
            }
        } catch (SQLiteException error) {
            throw new IOException(write ? "分类保存失败，请检查曲库状态后重试" : "分类读取失败，请检查曲库状态后重试", error);
        }
    }

    private static JSONObject list(SQLiteDatabase db) throws Exception {
        JSONArray entries = new JSONArray();
        try (Cursor row = db.rawQuery(CLASS_LIST, null)) {
            while (row.moveToNext()) {
                String id = row.getString(0);
                entries.put(new JSONObject().put("playlistId", id).put("name", row.getString(1))
                    .put("system", isSystem(id)).put("count", row.getLong(2)).put("inGame", row.getInt(3) != 0));
            }
        }
        return new JSONObject().put("entries", entries);
    }

    private static JSONObject members(SQLiteDatabase db, JSONObject args) throws Exception {
        String id = text(args.opt("playlistId"), "请选择分类");
        long requested = integer(args.opt("offset"), "成员分页位置无效");
        if (requested < 0) throw new IOException("成员分页位置无效");
        String query = args.has("q") ? textOrEmpty(args.opt("q"), "无效的成员搜索词") : "";
        query = query.trim().toLowerCase(Locale.ROOT);
        // Derive the rows and count in one scan. Java case folding handles
        // non-ASCII titles; only the requested page and the last matched page are buffered.
        JSONArray entries = new JSONArray();
        JSONArray lastPage = new JSONArray();
        long total = 0;
        try (Cursor row = db.rawQuery(MEMBER_LIST, new String[]{id})) {
            if (!row.moveToFirst()) throw new IOException("分类已不存在，请刷新");
            do {
                if (row.isNull(0)) break;
                String song = row.getString(0);
                String title = row.getString(1);
                if (!query.isEmpty() && !title.toLowerCase(Locale.ROOT).contains(query)
                        && !song.toLowerCase(Locale.ROOT).contains(query)) continue;
                if (total % PAGE_SIZE == 0) lastPage = new JSONArray();
                JSONObject entry = new JSONObject().put("songId", song).put("title", title)
                    .put("member", row.getInt(2) != 0);
                lastPage.put(entry);
                if (total >= requested && total - requested < PAGE_SIZE) entries.put(entry);
                total++;
            } while (row.moveToNext());
        }
        long offset = requested;
        if (requested >= total) {
            offset = total == 0 ? 0 : (total - 1) / PAGE_SIZE * PAGE_SIZE;
            entries = lastPage;
        }
        return new JSONObject().put("entries", entries).put("total", total).put("offset", offset);
    }

    private static JSONObject mutate(SQLiteDatabase db, String action, JSONObject args) throws Exception {
        if (action.equals("class.create")) {
            return new JSONObject().put("playlistId", create(db, name(args)));
        }
        String id = text(args.opt("playlistId"), "请选择分类");
        switch (action) {
            case "class.rename":
                requireCustom(id);
                rename(db, id, name(args));
                break;
            case "class.move":
                requireCustom(id);
                requirePlaylist(db, id);
                long delta = integer(args.opt("delta"), "分类移动方向必须为 -1 或 1");
                if (delta != -1 && delta != 1) throw new IOException("分类移动方向必须为 -1 或 1");
                move(db, id, (int) delta);
                break;
            case "class.publish":
                if (isSystem(id)) throw new IOException("系统分类固定显示，不能加入或移出");
                Object enabled = args.opt("enabled");
                if (!(enabled instanceof Boolean)) throw new IOException("请选择加入或移出游戏分类");
                setInGame(db, id, (Boolean) enabled);
                break;
            case "class.delete":
                requireCustom(id);
                requirePlaylist(db, id);
                db.execSQL("DELETE FROM playlist_members WHERE playlist_id=?", new Object[]{id});
                db.execSQL("DELETE FROM playlist_slots WHERE playlist_id=?", new Object[]{id});
                db.execSQL("DELETE FROM playlists WHERE playlist_id=?", new Object[]{id});
                publish(db);
                break;
            case "class.saveMembers":
                if (ALL.equals(id)) throw new IOException("“全部”自动包含当前曲库，不能编辑成员");
                saveMembers(db, id, songIds(args.opt("add")), songIds(args.opt("remove")));
                break;
            default:
                throw new IOException("未知的分类操作");
        }
        return new JSONObject();
    }

    private static String create(SQLiteDatabase db, String name) throws Exception {
        requireUniqueName(db, name, null);
        String id = "folder-" + UUID.randomUUID();
        db.execSQL("INSERT INTO playlists(playlist_id,name,position,revision)"
            + " SELECT ?,?,max(0,coalesce(max(position),0))+1,1 FROM playlists", new Object[]{id, name});
        int slot = appendSlot(db);
        if (slot != 0) insertSlot(db, id, slot);
        publish(db);
        return id;
    }

    private static void setInGame(SQLiteDatabase db, String id, boolean enabled) throws IOException {
        boolean hasSlot;
        boolean gameSlot;
        boolean visible;
        try (Cursor row = db.rawQuery("SELECT p.visible,ps.slot FROM playlists p"
                + " LEFT JOIN playlist_slots ps ON ps.playlist_id=p.playlist_id AND ps.platform='android'"
                + " WHERE p.playlist_id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new IOException("分类已不存在，请刷新");
            visible = row.getInt(0) != 0;
            hasSlot = !row.isNull(1);
            long slot = hasSlot ? row.getLong(1) : 0;
            gameSlot = slot >= 1 && slot <= LAST_GAME_SLOT;
        }
        if (enabled == (visible && gameSlot)) return;
        if (!enabled) {
            db.execSQL("DELETE FROM playlist_slots WHERE platform='android' AND playlist_id=?", new Object[]{id});
        } else if (!gameSlot) {
            int slot = appendSlot(db);
            if (slot == 0) throw new IOException("游戏分类槽已满，请先移出一个分类");
            if (hasSlot) {
                db.execSQL("UPDATE playlist_slots SET slot=? WHERE platform='android' AND playlist_id=?",
                    new Object[]{slot, id});
            } else {
                insertSlot(db, id, slot);
            }
        }
        db.execSQL("UPDATE playlists SET visible=1,revision=revision+1 WHERE playlist_id=?", new Object[]{id});
        publish(db);
    }

    private static void insertSlot(SQLiteDatabase db, String id, int slot) {
        db.execSQL("INSERT INTO playlist_slots(platform,slot,playlist_id) VALUES('android',?,?)",
            new Object[]{slot, id});
    }

    private static int appendSlot(SQLiteDatabase db) {
        boolean[] occupied = new boolean[LAST_GAME_SLOT + 1];
        try (Cursor row = db.rawQuery(GAME_SLOTS, null)) {
            while (row.moveToNext()) occupied[row.getInt(0)] = true;
        }
        int free = LAST_GAME_SLOT;
        while (free > 0 && occupied[free]) free--;
        if (free == 0) return 0;
        // If the free slot is below existing categories, slide only the effective suffix left.
        for (int slot : effectiveSlots(db)) {
            if (slot <= free) continue;
            db.execSQL("UPDATE playlists SET revision=revision+1 WHERE playlist_id="
                + " (SELECT playlist_id FROM playlist_slots WHERE platform='android' AND slot=?)", new Object[]{slot});
            db.execSQL("UPDATE playlist_slots SET slot=? WHERE platform='android' AND slot=?",
                new Object[]{free, slot});
            free = slot;
        }
        return free;
    }

    private static List<Integer> effectiveSlots(SQLiteDatabase db) {
        List<Integer> slots = new ArrayList<>();
        try (Cursor row = db.rawQuery(GAME_SLOTS + " AND " + EFFECTIVE + " ORDER BY ps.slot", null)) {
            while (row.moveToNext()) slots.add(row.getInt(0));
        }
        return slots;
    }

    private static void rename(SQLiteDatabase db, String id, String name) throws Exception {
        if (name.equals(requirePlaylist(db, id))) return;
        requireUniqueName(db, name, id);
        db.execSQL("UPDATE playlists SET name=?,revision=revision+1 WHERE playlist_id=?", new Object[]{name, id});
        publish(db);
    }

    private static void move(SQLiteDatabase db, String id, int delta) throws IOException {
        int from;
        try (Cursor row = db.rawQuery(GAME_SLOTS + " AND " + EFFECTIVE + " AND p.playlist_id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new IOException("该分类未加入游戏分类，无法移动");
            from = row.getInt(0);
        }
        List<Integer> slots = effectiveSlots(db);
        int index = slots.indexOf(from) + delta;
        if (index < 0 || index >= slots.size()) return;
        int to = slots.get(index);
        db.execSQL("DELETE FROM playlist_slots WHERE platform='android' AND slot=?", new Object[]{from});
        db.execSQL("UPDATE playlist_slots SET slot=? WHERE platform='android' AND slot=?", new Object[]{from, to});
        insertSlot(db, id, to);
        db.execSQL("UPDATE playlists SET revision=revision+1 WHERE playlist_id IN"
            + " (SELECT playlist_id FROM playlist_slots WHERE platform='android' AND slot IN (?,?))",
            new Object[]{from, to});
        publish(db);
    }

    private static void saveMembers(SQLiteDatabase db, String id, Set<String> add, Set<String> remove) throws IOException {
        if (!FAVORITES.equals(id)) requirePlaylist(db, id);
        for (String song : add) {
            if (remove.contains(song)) throw new IOException("同一首歌不能同时加入和移出");
            requireActiveSong(db, song);
        }
        for (String song : remove) requireActiveSong(db, song);
        boolean changed = false;
        for (String song : remove) {
            db.execSQL("DELETE FROM playlist_members WHERE playlist_id=? AND song_id=?", new Object[]{id, song});
            changed |= changedRows(db);
        }
        if (FAVORITES.equals(id) && !add.isEmpty()) {
            db.execSQL("INSERT OR IGNORE INTO playlists(playlist_id,name,position) VALUES('favorites','收藏',-1)");
        }
        for (String song : add) {
            db.execSQL("INSERT OR IGNORE INTO playlist_members(playlist_id,song_id,position)"
                + " SELECT ?,?,max(-1,coalesce(max(position),-1))+1 FROM playlist_members WHERE playlist_id=?",
                new Object[]{id, song, id});
            changed |= changedRows(db);
        }
        if (changed) {
            db.execSQL("UPDATE playlists SET revision=revision+1 WHERE playlist_id=?", new Object[]{id});
            publish(db);
        }
    }

    private static void requireActiveSong(SQLiteDatabase db, String song) throws IOException {
        try (Cursor row = db.rawQuery("SELECT 1 FROM songs WHERE song_id=? AND trashed=0", new String[]{song})) {
            if (!row.moveToFirst()) throw new IOException("有歌曲已移出曲库，请刷新后重新选择");
        }
    }

    private static boolean changedRows(SQLiteDatabase db) {
        try (Cursor row = db.rawQuery("SELECT changes()", null)) {
            return row.moveToFirst() && row.getInt(0) != 0;
        }
    }

    private static void publish(SQLiteDatabase db) {
        db.execSQL("UPDATE metadata SET catalog_revision=catalog_revision+1,updated_at=? WHERE id=1",
            new Object[]{System.currentTimeMillis()});
    }

    private static boolean isSystem(String id) {
        return ALL.equals(id) || FAVORITES.equals(id);
    }

    private static void requireCustom(String id) throws IOException {
        if (isSystem(id)) throw new IOException("系统分类不能重命名、移动或删除");
    }

    private static String requirePlaylist(SQLiteDatabase db, String id) throws IOException {
        try (Cursor row = db.rawQuery("SELECT name FROM playlists WHERE playlist_id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new IOException("分类已不存在，请刷新");
            return row.getString(0);
        }
    }

    private static void requireUniqueName(SQLiteDatabase db, String name, String except) throws IOException {
        try (Cursor row = db.rawQuery("SELECT playlist_id,name FROM playlists WHERE playlist_id NOT IN ('all','favorites')", null)) {
            while (row.moveToNext()) {
                if (!row.getString(0).equals(except) && name.equalsIgnoreCase(row.getString(1).trim()))
                    throw new IOException("已存在同名分类");
            }
        }
    }

    private static String name(JSONObject args) throws IOException {
        String name = text(args.opt("name"), "请输入分类名称").trim();
        if (name.isEmpty()) throw new IOException("请输入分类名称");
        if (name.codePoints().anyMatch(c -> Character.isISOControl(c) || c >= 0xd800 && c <= 0xdfff))
            throw new IOException("分类名称含无效字符");
        if (name.getBytes(StandardCharsets.UTF_8).length > 255) throw new IOException("分类名称不能超过 255 个 UTF-8 字节");
        return name;
    }

    private static Set<String> songIds(Object value) throws IOException {
        if (!(value instanceof JSONArray)) throw new IOException("无效的分类成员列表");
        JSONArray array = (JSONArray) value;
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < array.length(); i++) ids.add(text(array.opt(i), "无效的歌曲 ID"));
        return ids;
    }

    private static String text(Object value, String message) throws IOException {
        String result = textOrEmpty(value, message);
        if (result.trim().isEmpty()) throw new IOException(message);
        return result;
    }

    private static String textOrEmpty(Object value, String message) throws IOException {
        if (!(value instanceof String) || ((String) value).indexOf(0) >= 0) throw new IOException(message);
        return (String) value;
    }

    private static long integer(Object value, String message) throws IOException {
        if (!(value instanceof Number)) throw new IOException(message);
        Number number = (Number) value;
        double numeric = number.doubleValue();
        if (numeric != Math.rint(numeric) || numeric < -0x1p53 || numeric > 0x1p53) throw new IOException(message);
        return number.longValue();
    }
}
