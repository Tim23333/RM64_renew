package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Settings stored in the active v5 library and shared by the two mode adapters. */
final class Rm64LibrarySettings {
    private static final String PROFILE = "shared";
    private static final String READ_SETTING = "SELECT value,value_type FROM settings WHERE profile_id=? AND scope=? AND key=?";
    private static final String INSERT_SETTING = "INSERT OR IGNORE INTO settings(profile_id,scope,key,value,value_type,source_owner)"
        + " VALUES(?,?,?,?,'utf8','rm64')";
    private static final String UPDATE_SETTING = "UPDATE settings SET value=?,value_type='utf8',revision=revision+1"
        + " WHERE profile_id=? AND scope=? AND key=? AND (value<>? OR value_type<>'utf8')";

    private Rm64LibrarySettings() {}

    static String read(SQLiteDatabase db, String scope, String key) throws IOException {
        try (Cursor row = db.rawQuery(READ_SETTING, new String[]{PROFILE, scope, key})) {
            if (!row.moveToFirst()) return null;
            return decode(row, 0, key);
        }
    }

    static String decode(Cursor row, int valueColumn, String key) throws IOException {
        if (!"utf8".equals(row.getString(valueColumn + 1))) throw new IOException("不支持的曲库设置编码：" + key);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(row.getBlob(valueColumn))).toString();
    }

    static void write(String key, byte[] value, String... scopes) throws IOException {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                for (String scope : scopes) {
                    db.execSQL(INSERT_SETTING, new Object[]{PROFILE, scope, key, value});
                    db.execSQL(UPDATE_SETTING, new Object[]{value, PROFILE, scope, key, value});
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }
}
