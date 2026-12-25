package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One-shot BlueCat3 conversion. Neither gameplay nor the v5 readers call this class. */
final class Rm64LegacyLibraryDatabase {
    private static final Set<String> HISTORICAL = new HashSet<>(Arrays.asList(
        "legacy_sources", "migration_items", "projection_jobs", "playlist_quick_slots",
        "playlist_engine_bindings", "playlist_legacy_members", "migration_receipts",
        "migration_log", "cache_state", "run_intents", "result_outbox",
        "song_display_titles", "online_installation", "online_session", "android_metadata"));
    private static final Map<String, String> RUN_HASHES = new HashMap<>();
    static {
        RUN_HASHES.put("run_identity_hash", "run_id");
        RUN_HASHES.put("song_identity_hash", "song_id");
        RUN_HASHES.put("chart_identity_hash", "chart_id");
    }

    private Rm64LegacyLibraryDatabase() {}

    static void convert(File snapshot, File destination) throws IOException {
        try (SQLiteDatabase source = SQLiteDatabase.openDatabase(snapshot.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             SQLiteDatabase target = SQLiteDatabase.openOrCreateDatabase(destination.getPath(), null, null)) {
            sourceHeader(source);
            checkIntegrity(source);
            Rm64LibrarySchema.create(target);
            target.setForeignKeyConstraintsEnabled(true);
            List<String> sourceTables = names(source, tableQuery(), 0);
            List<String> targetTables = names(target, tableQuery(), 0);
            Set<String> allowed = new HashSet<>(targetTables);
            allowed.addAll(HISTORICAL);
            require(sourceTables.containsAll(targetTables) && allowed.containsAll(sourceTables), "旧曲库表结构与支持的 BlueCat3 版本不符");

            target.beginTransaction();
            try {
                for (String table : targetTables) copyTable(source, target, table);
                for (String profile : names(target, "SELECT profile_id FROM profiles", 0))
                    new Settings(target, profile).convert();
                mapLegacy(source, target, sourceTables);
                checkIntegrity(target);
                Rm64LibrarySchema.validate(target);
                target.setTransactionSuccessful();
            } finally {
                target.endTransaction();
            }
        }
    }

    private static void sourceHeader(SQLiteDatabase source) throws IOException {
        require(source.getVersion() >= 2 && source.getVersion() <= 4, "请选择 v2、v3 或 v4 的 BlueCat3 曲库");
        try (Cursor row = source.rawQuery("PRAGMA application_id", null)) {
            require(row.moveToFirst() && (row.getInt(0) == 0 || row.getInt(0) == Rm64LibrarySchema.APPLICATION_ID),
                "选中的数据库不是受支持的 BlueCat3 曲库");
        }
        try (Cursor row = source.rawQuery("SELECT schema_version,origin_platform,storage_state FROM metadata", null)) {
            require(row.moveToFirst() && row.getInt(0) == 2 && "android".equals(row.getString(1))
                && "READY".equals(row.getString(2)) && !row.moveToNext(), "旧曲库尚未就绪或来源不是 Android");
        }
        try (Cursor row = source.rawQuery("SELECT 1 FROM sqlite_master WHERE type IN ('view','trigger') LIMIT 1", null)) {
            require(!row.moveToFirst(), "旧曲库包含未知的视图或触发器");
        }
    }

    private static void checkIntegrity(SQLiteDatabase db) throws IOException {
        try (Cursor result = db.rawQuery("PRAGMA integrity_check", null);
             Cursor keys = db.rawQuery("PRAGMA foreign_key_check", null)) {
            require(result.moveToFirst() && "ok".equals(result.getString(0)) && !result.moveToNext(),
                "曲库数据库完整性检查失败");
            require(!keys.moveToFirst(), "曲库数据库关联记录不完整");
        }
    }

    private static void copyTable(SQLiteDatabase source, SQLiteDatabase target, String table) throws IOException {
        List<String> saved = names(source, "PRAGMA table_info(" + quote(table) + ")", 1);
        List<String> current = names(target, "PRAGMA table_info(" + quote(table) + ")", 1);
        List<String> insert = new ArrayList<>(saved);
        require(current.containsAll(saved), "旧曲库表包含未知字段：" + table);
        for (String column : current) {
            if (saved.contains(column)) continue;
            require("runs".equals(table) && RUN_HASHES.containsKey(column)
                    || "settings".equals(table) && "updated_at".equals(column),
                "旧曲库表缺少必要字段：" + table + "." + column);
            insert.add(column);
        }
        String statement = "INSERT INTO " + quote(table) + "(" + quoted(insert) + ") VALUES("
            + String.join(",", Collections.nCopies(insert.size(), "?")) + ")";
        try (Cursor rows = source.rawQuery("SELECT " + quoted(saved) + " FROM " + quote(table), null)) {
            while (rows.moveToNext()) {
                Object[] values = new Object[insert.size()];
                for (int i = 0; i < insert.size(); i++) {
                    String column = insert.get(i);
                    if ("metadata".equals(table) && "schema_version".equals(column)) {
                        values[i] = Rm64LibrarySchema.VERSION;
                    } else if (i < saved.size()) {
                        values[i] = value(rows, i);
                    } else if ("settings".equals(table)) {
                        values[i] = 0;
                    } else {
                        values[i] = Rm64LocalRun.identityHash(rows.getString(saved.indexOf(RUN_HASHES.get(column))));
                    }
                }
                target.execSQL(statement, values);
            }
        }
    }

    private static Object value(Cursor rows, int i) {
        switch (rows.getType(i)) {
            case Cursor.FIELD_TYPE_INTEGER: return rows.getLong(i);
            case Cursor.FIELD_TYPE_FLOAT: return rows.getDouble(i);
            case Cursor.FIELD_TYPE_STRING: return rows.getString(i);
            case Cursor.FIELD_TYPE_BLOB: return rows.getBlob(i);
            default: return null;
        }
    }

    private static void mapLegacy(SQLiteDatabase source, SQLiteDatabase target, List<String> tables) {
        if (tables.contains("song_display_titles")) {
            try (Cursor rows = source.rawQuery("SELECT song_id,title,artist,audio_digest FROM song_display_titles", null)) {
                while (rows.moveToNext()) {
                    for (int i = 1; i <= 2; i++) {
                        target.execSQL("INSERT OR IGNORE INTO song_attributes SELECT song_id,?,? FROM songs WHERE song_id=? AND audio_digest=?",
                            new Object[]{i == 1 ? "rm64.display.title" : "artist", rows.getString(i), rows.getString(0), rows.getString(3)});
                    }
                }
            }
        }
        if (tables.contains("playlist_legacy_members")) {
            try (Cursor rows = source.rawQuery("SELECT playlist_id,position,value FROM playlist_legacy_members ORDER BY playlist_id,position", null)) {
                while (rows.moveToNext()) {
                    target.execSQL("INSERT OR IGNORE INTO playlist_members SELECT ?,song_id,? FROM songs WHERE storage_key=?",
                        new Object[]{rows.getString(0), rows.getLong(1), rows.getString(2)});
                }
            }
        }
    }

    private static String tableQuery() {
        return "SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*' AND name!='android_metadata' ORDER BY rowid";
    }
    private static List<String> names(SQLiteDatabase db, String sql, int column) {
        List<String> result = new ArrayList<>();
        try (Cursor rows = db.rawQuery(sql, null)) {
            while (rows.moveToNext()) result.add(rows.getString(column));
        }
        return result;
    }
    private static String quote(String name) { return "\"" + name.replace("\"", "\"\"") + "\""; }
    private static String quoted(List<String> names) {
        List<String> escaped = new ArrayList<>();
        for (String name : names) escaped.add(quote(name));
        return String.join(",", escaped);
    }
    static void require(boolean valid, String message) throws IOException {
        if (!valid) throw new IOException(message);
    }

    private static final class Settings {
        private static final String CLASSIC = "rm64.classic";
        private static final String PAPA = "rm64.papa";
        private static final String ROLE = "entry-role";
        private static final String OFFSET = "judge-offset-ms";
        private static final String SPEED = "scroll-speed";
        private final SQLiteDatabase db;
        private final String profile;

        Settings(SQLiteDatabase db, String profile) { this.db = db; this.profile = profile; }

        void convert() throws IOException {
            String speed = read(CLASSIC, SPEED);
            if (speed == null) {
                speed = read(CLASSIC, "legacy-scroll-speed");
                if (speed != null) copy(CLASSIC, "legacy-scroll-speed", CLASSIC, SPEED, speed);
            }
            delete(CLASSIC, "legacy-scroll-speed");

            String papaOffset = read(PAPA, OFFSET);
            if (papaOffset == null) {
                try (Cursor row = setting("native", "papa-delay.bin")) {
                    if (row.moveToFirst()) {
                        require("blob".equals(row.getString(1)) && row.getType(0) == Cursor.FIELD_TYPE_BLOB
                            && row.getBlob(0).length == 16, "旧星动延迟设置无效");
                        ByteBuffer data = ByteBuffer.wrap(row.getBlob(0)).order(ByteOrder.LITTLE_ENDIAN);
                        int magic = data.getInt(), version = data.getInt(), ms = data.getInt(), check = data.getInt();
                        require(magic == 0x31445050 && version == 1 && check == (magic ^ version ^ ms ^ 0x7e2a51c3), "旧星动延迟设置无效");
                        papaOffset = Integer.toString(ms);
                        copy("native", "papa-delay.bin", PAPA, OFFSET, papaOffset);
                    }
                }
            }
            if (papaOffset != null) number(papaOffset, -3600000, 3600000, "星动延迟");
            delete("native", "papa-delay.bin");

            String classicRole = read(CLASSIC, ROLE);
            String classicOffset = read(CLASSIC, OFFSET);
            String snapshot = classicRole == null || speed == null || classicOffset == null ? read("game", "snapshot") : null;
            if (snapshot != null) {
                String[] fields = snapshot.split(",", -1);
                require(fields.length == 8 && "1".equals(fields[0]) || fields.length == 9 && "2".equals(fields[0]), "旧设置快照无效");
                if (classicRole == null) {
                    String selected = Integer.toString(role(fields[1]));
                    copy("game", "snapshot", CLASSIC, ROLE, "1".equals(fields[6]) ? selected : "0");
                    if (read(PAPA, ROLE) == null) copy("game", "snapshot", PAPA, ROLE, selected);
                }
                if (speed == null) {
                    speed = Integer.toString(number(fields[7], 1, 4, "调速档位"));
                    copy("game", "snapshot", CLASSIC, SPEED, speed);
                }
                if (classicOffset == null) {
                    classicOffset = fields.length == 9 ? Integer.toString(number(fields[8], -200, 200, "经典延迟")) : "0";
                    copy("game", "snapshot", CLASSIC, OFFSET, classicOffset);
                }
            }
            if (classicRole != null) {
                role(classicRole);
                copy(CLASSIC, ROLE, PAPA, ROLE, classicRole);
            }
            String papaRole = read(PAPA, ROLE);
            if (papaRole != null) role(papaRole);
            if (speed != null) require(speed.matches("[1-4]"), "旧调速档位无效");
            if (classicOffset != null) number(classicOffset, -200, 200, "经典延迟");
            delete("game", "snapshot");
            delete("native", "custom-speed.bin");
            delete("native", "touch-mode.bin");
        }

        private Cursor setting(String scope, String key) {
            return db.rawQuery("SELECT value,value_type FROM settings WHERE profile_id=? AND scope=? AND key=?", new String[]{profile, scope, key});
        }
        private String read(String scope, String key) throws IOException {
            try (Cursor row = setting(scope, key)) {
                if (!row.moveToFirst()) return null;
                require("utf8".equals(row.getString(1)) && row.getType(0) == Cursor.FIELD_TYPE_BLOB, "旧设置格式无效：" + key);
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(row.getBlob(0))).toString();
            }
        }
        private void copy(String fromScope, String fromKey, String toScope, String toKey, String text) {
            db.execSQL("INSERT OR REPLACE INTO settings(profile_id,scope,key,value,value_type,revision,updated_at,source_owner)"
                + " SELECT profile_id,?,?,?,'utf8',revision,updated_at,source_owner FROM settings WHERE profile_id=? AND scope=? AND key=?",
                new Object[]{toScope, toKey, text.getBytes(StandardCharsets.UTF_8), profile, fromScope, fromKey});
        }
        private void delete(String scope, String key) {
            db.execSQL("DELETE FROM settings WHERE profile_id=? AND scope=? AND key=?", new Object[]{profile, scope, key});
        }
        private static int role(String text) throws IOException {
            int value = number(text, 0, 1017, "角色");
            require(value == 0 || value >= 1001, "旧角色设置无效");
            return value;
        }
        private static int number(String text, int min, int max, String label) throws IOException {
            if (text.matches("-?[0-9]+")) {
                try {
                    int value = Integer.parseInt(text);
                    if (value >= min && value <= max) return value;
                } catch (NumberFormatException error) {
                    throw new IOException("旧" + label + "设置超出范围", error);
                }
            }
            throw new IOException("旧" + label + "设置无效");
        }
    }
}
