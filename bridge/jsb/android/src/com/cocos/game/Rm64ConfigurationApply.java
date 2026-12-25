package com.cocos.game;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;

final class Rm64ConfigurationApply {
    private static final String RESTART_MARKER = "restart_pending_at";

    private Rm64ConfigurationApply() {}

    static JSONObject handle(Activity activity, String action, JSONObject args) throws Exception {
        SharedPreferences preferences = Rm64DisplayRate.preferences(activity);
        if ("apply.save".equals(action)) {
            Object rate = args.opt("rate");
            if (!(rate instanceof Integer)) throw new IllegalArgumentException("目标帧率必须是整数");
            Rm64DisplayRate.saveLimit(preferences, (int) rate);
        } else if ("apply.restart".equals(action)) {
            restart(activity, preferences);
            return new JSONObject().put("message", "正在重启");
        } else if (!"apply.get".equals(action)) {
            throw new IllegalArgumentException("未知应用操作");
        }
        JSONObject response = new JSONObject().put("preference", Rm64DisplayRate.rateLimit(preferences))
            .put("measuredHz", Math.round(activity.getWindowManager().getDefaultDisplay().getRefreshRate()))
            .put("targetFps", Rm64DisplayRate.targetFps()).put("ready", false);
        try {
            if (Rm64LibraryLocation.initialized()) {
                try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
                     Cursor metadata = db.rawQuery("SELECT catalog_revision FROM metadata WHERE id=1", null)) {
                    if (!metadata.moveToFirst()) throw new IOException("缺少曲库修订");
                    response.put("ready", true).put("catalogRevision", metadata.getLong(0));
                }
            }
        } catch (IOException | android.database.sqlite.SQLiteException error) {
            response.put("libraryError", "曲库状态读取失败");
        }
        long marker = preferences.getLong(RESTART_MARKER, 0);
        if (marker > 0) response.put("message", "重启尚未确认，请重新打开 RM64");
        else if (preferences.getLong("restart_completed_at", 0) > 0) response.put("message", "已重新启动");
        return response;
    }

    private static void restart(Activity activity, SharedPreferences preferences) throws IOException, InterruptedException {
        if (Rm64GameplayOwner.CURRENT.active() != null || Rm64LibraryImport.busy())
            throw new IOException("请先结束当前演奏或导入，再重启");
        if (!Rm64LocalRunOwner.canRestart()) throw new IOException("还有成绩尚未写入持久队列，请先重试保存");
        if (!preferences.edit().putLong(RESTART_MARKER, System.currentTimeMillis()).commit())
            throw new IOException("无法记录重启请求");
        FutureTask<Void> launch = new FutureTask<>(() -> {
            if (activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus())
                throw new IOException("请回到 RM64 后重试");
            activity.startActivity(Rm64RestartActivity.intent(activity));
            return null;
        });
        activity.runOnUiThread(launch);
        try {
            launch.get();
        } catch (ExecutionException error) {
            preferences.edit().remove(RESTART_MARKER).commit();
            throw new IOException("启动重启页面失败，设置已保留", error.getCause());
        }
    }

    static void onAppStarted(Context context) {
        Rm64ConfigurationDiagnostics.start(context);
        Rm64LibraryLocation.initializeMediaMarkers(context);
        SharedPreferences preferences = Rm64DisplayRate.preferences(context);
        if (preferences.getLong(RESTART_MARKER, 0) > 0) {
            preferences.edit().remove(RESTART_MARKER).putLong("restart_completed_at", System.currentTimeMillis()).apply();
        }
    }
}
