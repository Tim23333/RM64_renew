package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import com.cocos.lib.GlobalObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/** Canonical v5 only. The explicit importer publishes v5 before runtime opens it. */
final class Rm64LibrarySchema {
    static final int APPLICATION_ID = 1380791860;
    static final int VERSION = 5;
    static final String DATABASE = "RM-library.sqlite";
    static final String ASSET = "rm64/library-v5.sql";
    private static Map<String, String> expected;
    private Rm64LibrarySchema() {}

    static final class Failure extends IOException {
        final String code;
        Failure(String code, String message) { super(message); this.code = code; }
    }

    static SQLiteDatabase open(boolean write) throws IOException {
        return open(Rm64LibraryLocation.root(), write);
    }

    static SQLiteDatabase open(File root, boolean write) throws IOException {
        File database = new File(root, DATABASE);
        if (!root.equals(root.getCanonicalFile()) || !database.equals(database.getCanonicalFile()))
            throw new Failure("library_path_invalid", "曲库路径不能含别名");
        if (!database.isFile()) throw new Failure("library_not_initialized", "请先导入 v5 曲库");
        SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null,
            write ? SQLiteDatabase.OPEN_READWRITE : SQLiteDatabase.OPEN_READONLY,
            damaged -> { throw new SQLiteException("曲库损坏，保留原件"); });
        try {
            validate(db);
            return db;
        } catch (IOException | RuntimeException error) {
            db.close();
            throw error;
        }
    }

    static String libraryId(SQLiteDatabase db) throws IOException {
        try (Cursor row = db.rawQuery("SELECT library_id FROM metadata WHERE id=1", null)) {
            if (!row.moveToFirst() || row.isNull(0) || row.getString(0).isEmpty()) throw new IOException("曲库缺少身份");
            return row.getString(0);
        }
    }

    static void validate(SQLiteDatabase db) throws IOException {
        try (Cursor header = db.rawQuery("PRAGMA application_id", null)) {
            if (!header.moveToFirst() || header.getInt(0) != APPLICATION_ID || db.getVersion() != VERSION)
                throw new Failure("library_v5_required", "仅支持 RM64 v5 曲库，请先在配置中心导入旧版曲库或使用电脑转换工具");
        }
        if (!objects(db).equals(expected()))
            throw new Failure("library_schema_mismatch", "RM64 v5 曲库结构不匹配");
        try (Cursor state = db.rawQuery("SELECT schema_version,origin_platform,storage_state,library_id FROM metadata WHERE id=1", null)) {
            if (!state.moveToFirst() || state.getInt(0) != VERSION || !"android".equals(state.getString(1))
                    || !"READY".equals(state.getString(2)) || state.isNull(3) || state.getString(3).isEmpty())
                throw new Failure("library_not_ready", "RM64 v5 曲库尚未就绪或缺少身份");
        }
        try (Cursor row = db.rawQuery("SELECT 1 FROM profiles WHERE profile_id='shared'", null)) {
            if (!row.moveToFirst()) throw new Failure("library_profile_missing", "RM64 v5 曲库缺少 shared 玩家");
        }
    }

    static boolean isEmpty(SQLiteDatabase db) {
        try (Cursor version = db.rawQuery("PRAGMA application_id", null);
             Cursor row = db.rawQuery("SELECT 1 FROM sqlite_master WHERE name NOT GLOB 'sqlite_*' AND NOT (type='table' AND name='android_metadata') LIMIT 1", null)) {
            return version.moveToFirst() && version.getInt(0) == 0 && db.getVersion() == 0 && !row.moveToFirst();
        }
    }

    static void create(SQLiteDatabase db) throws IOException {
        if (!isEmpty(db)) throw new Failure("library_not_empty", "不能覆盖已有曲库");
        for (String statement : canonicalSql().replaceAll("(?m)^--.*$", "").split(";")) {
            if (!statement.trim().isEmpty()) db.execSQL(statement);
        }
    }

    private static String canonicalSql() throws IOException {
        try (InputStream input = GlobalObject.getActivity().getAssets().open(ASSET);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096];
            for (int n; (n = input.read(bytes)) != -1;) out.write(bytes, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static synchronized Map<String, String> expected() throws IOException {
        if (expected == null) {
            try (SQLiteDatabase reference = SQLiteDatabase.create(null)) {
                create(reference);
                expected = objects(reference);
            }
        }
        return expected;
    }

    private static Map<String, String> objects(SQLiteDatabase db) {
        Map<String, String> result = new HashMap<>();
        try (Cursor rows = db.rawQuery("SELECT type,name,sql FROM sqlite_master WHERE name NOT GLOB 'sqlite_*' AND NOT (type='table' AND name='android_metadata')", null)) {
            while (rows.moveToNext()) result.put(rows.getString(0) + ":" + rows.getString(1), normalize(rows.getString(2)));
        }
        return result;
    }

    // Token boundaries matter: a quoted column containing spaces must not match another column.
    static String normalize(String sql) {
        java.util.regex.Matcher tokens = java.util.regex.Pattern.compile(
            "'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|[A-Za-z_][A-Za-z0-9_]*|[0-9]+|[^\\s]").matcher(sql);
        StringBuilder result = new StringBuilder();
        while (tokens.find()) {
            String token = tokens.group();
            if (token.equals(";")) continue;
            if (token.charAt(0) == '"' && token.charAt(token.length() - 1) == '"'
                    && token.substring(1, token.length() - 1).matches("[A-Za-z_][A-Za-z0-9_]*"))
                token = token.substring(1, token.length() - 1);
            if (!token.startsWith("'")) token = token.toLowerCase(java.util.Locale.ROOT);
            result.append(token).append('\n');
        }
        return result.toString();
    }
}
