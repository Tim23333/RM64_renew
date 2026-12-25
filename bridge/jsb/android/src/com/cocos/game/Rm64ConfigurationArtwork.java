package com.cocos.game;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;

final class Rm64ConfigurationArtwork {
    private static final int REQUEST = 0x524B;
    private static volatile Selection pending;
    private Rm64ConfigurationArtwork() {}

    private static final class Selection {
        final Activity activity;
        final String songId, libraryId;
        final boolean title;

        Selection(Activity activity, String songId, String libraryId, boolean title) {
            this.activity = activity;
            this.songId = songId;
            this.libraryId = libraryId;
            this.title = title;
        }

        String column() { return title ? "title_image" : "background"; }
        String kind() { return title ? "title_image" : "background"; }
    }

    static JSONObject pick(Activity activity, JSONObject args) throws Exception {
        if (pending != null) throw new IOException("请先完成当前图片选择");
        String kind = args.getString("kind");
        if (!"title".equals(kind) && !"background".equals(kind)) throw new IllegalArgumentException("图片类型无效");
        String songId = args.getString("songId");
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)) {
            Selection selected = new Selection(activity, songId, Rm64LibrarySchema.libraryId(db), "title".equals(kind));
            current(db, selected);
            pending = selected;
        }
        FutureTask<Void> picker = new FutureTask<>(() -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivityForResult(intent, REQUEST);
            return null;
        });
        activity.runOnUiThread(picker);
        try {
            picker.get();
        } catch (ExecutionException error) {
            pending = null;
            throw new IOException("无法打开图片选择器", error.getCause());
        }
        return new JSONObject().put("pending", true);
    }

    static void onActivityResult(int request, int result, Intent data, Executor io) {
        Selection selected = pending;
        if (request != REQUEST || selected == null) return;
        Uri uri = result == Activity.RESULT_OK && data != null ? data.getData() : null;
        if (uri == null) {
            finish(selected, "已取消选择", false);
            return;
        }
        Rm64ConfigurationProfile.showImageCrop(selected.activity, uri, selected.title ? 140 : 480,
            selected.title ? 60 : 320, selected.title ? "裁切题图" : "裁切演奏背景", (png, failure) -> {
                if (failure != null) finish(selected, "无法裁切该图片", false);
                else if (png == null) finish(selected, "已取消裁切", false);
                else io.execute(() -> {
                    try {
                        save(selected, png);
                        finish(selected, "图片已保存", true);
                    } catch (Exception error) {
                        finish(selected, "保存图片失败，原有图片已保留", false);
                    }
                });
            });
    }

    private static void finish(Selection selected, String message, boolean changed) {
        if (pending != selected) return;
        pending = null;
        selected.activity.runOnUiThread(() -> Toast.makeText(selected.activity, message, Toast.LENGTH_SHORT).show());
        Rm64ConfigurationEvents.changed(changed ? "songs-updated" : "songs");
    }

    private static String current(SQLiteDatabase db, Selection selected) throws IOException {
        if (!selected.libraryId.equals(Rm64LibrarySchema.libraryId(db))) throw new IOException("曲库身份已经变更");
        try (Cursor row = db.rawQuery("SELECT " + selected.column() + " FROM songs WHERE song_id=? AND trashed=0",
                new String[]{selected.songId})) {
            if (!row.moveToFirst()) throw new IOException("这首歌已不在曲库中");
            return row.getString(0);
        }
    }

    private static void save(Selection selected, byte[] png) throws Exception {
        if (Rm64LibraryImport.busy()) throw new IOException("请等待曲包导入结束");
        final MessageDigest sha = MessageDigest.getInstance("SHA-256");
        StringBuilder hash = new StringBuilder();
        for (byte value : sha.digest(png)) hash.append(Character.forDigit((value & 255) >> 4, 16))
            .append(Character.forDigit(value & 15, 16));
        String digest = hash.toString();
        File root = Rm64LibraryLocation.root();
        String path = "res/config-art/" + digest + ".png";
        File destination = Rm64LibraryLocation.media(root, path);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                String previous = current(db, selected);
                publish(destination.toPath(), png);
                if (!previous.equals(path)) {
                    db.execSQL("UPDATE songs SET " + selected.column() + "=?,revision=revision+1 WHERE song_id=?",
                        new Object[]{path, selected.songId});
                    db.execSQL("DELETE FROM media_refs WHERE song_id=? AND chart_id IS NULL AND kind=? AND relative_path=?",
                        new Object[]{selected.songId, selected.kind(), previous});
                    db.execSQL("INSERT OR IGNORE INTO media_refs(media_id,song_id,relative_path,original_name,digest,byte_length,kind)"
                        + " VALUES(?,?,?,?,?,?,?)",
                        new Object[]{"config-art-" + selected.songId + "-" + selected.kind() + "-" + digest, selected.songId,
                            path, digest + ".png", digest, png.length, selected.kind()});
                    db.execSQL("UPDATE metadata SET catalog_revision=catalog_revision+1,updated_at=? WHERE id=1",
                        new Object[]{System.currentTimeMillis()});
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    private static void publish(Path target, byte[] png) throws IOException {
        if (Files.isRegularFile(target) && Files.size(target) == png.length &&
                java.util.Arrays.equals(Files.readAllBytes(target), png)) return;
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), "artwork-", ".part");
        try {
            try (FileOutputStream stream = new FileOutputStream(temporary.toFile())) {
                stream.write(png);
                stream.getFD().sync();
            }
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
