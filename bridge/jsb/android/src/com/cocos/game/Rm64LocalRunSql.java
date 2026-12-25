package com.cocos.game;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.IOException;
import java.util.Arrays;

/** Idempotent commit of the immutable local result into its frozen v5 library. */
final class Rm64LocalRunSql {
    private static final String PROFILE = "shared";

    private Rm64LocalRunSql() {}

    static String libraryId(SQLiteDatabase db) throws IOException {
        try (Cursor version = db.rawQuery("PRAGMA user_version", null)) {
            if (!version.moveToFirst() || version.getInt(0) != 5) throw new IOException("本机成绩要求 v5 曲库");
        }
        try (Cursor row = db.rawQuery("SELECT library_id FROM metadata WHERE id=1 AND schema_version=5 AND storage_state='READY'", null)) {
            if (!row.moveToFirst() || row.isNull(0) || row.getString(0).isEmpty()) {
                throw new IOException("无法确认本机成绩库身份");
            }
            return row.getString(0);
        }
    }

    static boolean commit(SQLiteDatabase db, Rm64LocalRun record) throws IOException {
        ContentValues row = values(record);
        db.setForeignKeyConstraintsEnabled(true);
        try (Cursor journal = db.rawQuery("PRAGMA journal_mode=DELETE", null)) {
            if (!journal.moveToFirst() || !"delete".equalsIgnoreCase(journal.getString(0))) {
                throw new IOException("曲库无法使用 DELETE journal");
            }
        }
        try (Cursor timeout = db.rawQuery("PRAGMA busy_timeout=10000", null)) {
            if (!timeout.moveToFirst() || timeout.getInt(0) != 10000) throw new IOException("无法设置曲库事务等待时间");
        }
        db.execSQL("PRAGMA synchronous=FULL");
        db.beginTransaction();
        try {
            if (!record.libraryId.equals(libraryId(db))) throw new IOException("本机待保存记录属于另一曲库");
            boolean saved = insertOrConfirm(db, record, row);
            db.setTransactionSuccessful();
            return saved;
        } finally {
            db.endTransaction();
        }
    }

    private static boolean insertOrConfirm(SQLiteDatabase db, Rm64LocalRun record, ContentValues row)
            throws IOException {
        try (Cursor deleted = db.rawQuery(
                "SELECT 1 FROM deletions WHERE (profile_id IS NULL OR profile_id=?)" +
                " AND ((entity_kind='run' AND (entity_id=? OR identity_hash=?))" +
                " OR (entity_kind='song' AND (entity_id=? OR identity_hash=?))" +
                " OR (entity_kind='chart' AND (entity_id=? OR identity_hash=?)))",
                new String[]{PROFILE, record.id, Rm64LocalRun.identityHash(record.id), record.song, Rm64LocalRun.identityHash(record.song),
                    record.chart, Rm64LocalRun.identityHash(record.chart)})) {
            if (deleted.moveToFirst()) return false;
        }
        try (Cursor existing = db.rawQuery("SELECT * FROM runs WHERE run_id=?", new String[]{record.id})) {
            if (existing.moveToFirst()) {
                for (String column : row.keySet()) {
                    int index = existing.getColumnIndexOrThrow(column);
                    Object expected = row.get(column);
                    boolean same;
                    if (expected instanceof byte[]) same = Arrays.equals((byte[]) expected, existing.getBlob(index));
                    else if (expected instanceof Number) same = !existing.isNull(index)
                        && ((Number) expected).longValue() == existing.getLong(index);
                    else same = expected.equals(existing.getString(index));
                    if (!same) throw new IOException("同一本机单局的已保存成绩冲突：" + record.id);
                }
                return true;
            }
        }
        db.insertOrThrow("runs", null, row);
        return true;
    }

    private static ContentValues values(Rm64LocalRun record) throws IOException {
        byte[] body = record.payload();
        ContentValues row = new ContentValues();
        row.put("run_id", record.id);
        row.put("profile_id", PROFILE);
        row.put("song_id", record.song);
        row.put("chart_id", record.chart);
        row.put("chart_revision", record.revision);
        row.put("run_identity_hash", Rm64LocalRun.identityHash(record.id));
        row.put("song_identity_hash", Rm64LocalRun.identityHash(record.song));
        row.put("chart_identity_hash", Rm64LocalRun.identityHash(record.chart));
        row.put("title", record.title);
        row.put("play_mode", record.mode);
        row.put("judgement_mode", "full-screen");
        row.put("keys", record.keys);
        row.put("difficulty", record.difficulty);
        row.put("role_id", record.roleId);
        row.put("role_level", record.roleLevel);
        row.put("role_name", record.roleName);
        row.put("started_at", record.started);
        row.put("played_at", record.played);
        row.put("score", record.score);
        row.put("outcome", record.outcome);
        row.put("payload_hash", Rm64LocalRun.sha256(body));
        row.put("original_payload", body);
        return row;
    }

}
