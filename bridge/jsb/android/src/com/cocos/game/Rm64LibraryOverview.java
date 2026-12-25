package com.cocos.game;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import com.cocos.lib.GlobalObject;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/** Read model for the configuration center. Import and editing keep their own operation receipts. */
public final class Rm64LibraryOverview {
    private static final String TAG = "RM64Library";
    private static final String COUNTS =
            "SELECT (SELECT count(*) FROM songs WHERE trashed=0),"
            + " (SELECT count(*) FROM charts c JOIN songs s ON s.song_id=c.song_id WHERE s.trashed=0),"
            + " (SELECT count(*) FROM runs), (SELECT count(*) FROM songs WHERE trashed=1),"
            + " (SELECT count(*) FROM charts c JOIN songs s ON s.song_id=c.song_id"
            + " WHERE s.trashed=0 AND c.format='imd' AND c.slot GLOB '4k/*'),"
            + " (SELECT count(*) FROM charts c JOIN songs s ON s.song_id=c.song_id"
            + " WHERE s.trashed=0 AND c.format='imd' AND c.slot GLOB '5k/*'),"
            + " (SELECT count(*) FROM charts c JOIN songs s ON s.song_id=c.song_id"
            + " WHERE s.trashed=0 AND c.format='imd' AND c.slot GLOB '6k/*')";

    private Rm64LibraryOverview() {}

    public static void authorizeDefaultStorage() {
        Activity activity = GlobalObject.getActivity();
        activity.runOnUiThread(() -> {
            if (Rm64LibraryLocation.canAccessDefault(activity)) return;
            if (Build.VERSION.SDK_INT >= 30) {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.fromParts("package", activity.getPackageName(), null)));
            } else if (Build.VERSION.SDK_INT >= 23) {
                activity.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 6403);
            }
        });
    }

    public static String summary() {
        JSONObject result = new JSONObject();
        try {
            Activity activity = GlobalObject.getActivity();
            boolean authorized = Rm64LibraryLocation.canAccessDefault(activity);
            result.put("defaultPath", Rm64LibraryLocation.defaultRoot().getPath())
                .put("path", Rm64LibraryLocation.defaultRoot().getPath())
                .put("storagePermissionRequired", !authorized)
                .put("schemaVersion", Rm64LibrarySchema.VERSION).put("applicationId", Rm64LibrarySchema.APPLICATION_ID);
            if (!authorized) return empty(result).toString();
            File root = Rm64LibraryLocation.root();
            result.put("path", root.getPath());
            if (!new File(root, Rm64LibrarySchema.DATABASE).isFile()) return empty(result).toString();
            try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
                 Cursor counts = db.rawQuery(COUNTS, null)) {
                if (!counts.moveToFirst()) throw new IOException("曲库统计未返回");
                return result.put("status", counts.getLong(0) == 0 ? "empty" : "ready")
                    .put("initialized", true).put("libraryId", Rm64LibrarySchema.libraryId(db)).put("songs", counts.getLong(0))
                    .put("charts", counts.getLong(1)).put("runs", counts.getLong(2))
                    .put("recycled", counts.getLong(3)).put("keys", new JSONObject()
                        .put("4", counts.getLong(4)).put("5", counts.getLong(5)).put("6", counts.getLong(6))).toString();
            }
        } catch (IOException | SQLiteException error) {
            try {
                String code = error instanceof Rm64LibrarySchema.Failure
                    ? ((Rm64LibrarySchema.Failure) error).code : "library_read_failed";
                Log.w(TAG, code, error);
                return result.put("status", "error").put("errorCode", code).put("error", error.getMessage()).toString();
            } catch (JSONException encoding) { throw new IllegalStateException(encoding); }
        } catch (JSONException error) { throw new IllegalStateException(error); }
    }

    private static JSONObject empty(JSONObject result) throws JSONException {
        return result.put("status", "empty").put("initialized", false).put("libraryId", "").put("songs", 0).put("charts", 0)
            .put("runs", 0).put("recycled", 0).put("keys", new JSONObject().put("4", 0).put("5", 0).put("6", 0));
    }
}
