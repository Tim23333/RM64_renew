package com.cocos.game;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;

final class Rm64ConfigurationApply {
    private static final String PREFS = "rm64-display";
    private static final String RATE = "maximum_hz";
    private static final String RESTART_MARKER = "restart_pending_at";
    static final String EXTRA_PID = "com.rmengine64.rm64.RESTART_PID";

    private Rm64ConfigurationApply() {}

    static int rateLimit(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(RATE, 0);
    }

    static JSONObject handle(Activity activity, String action, JSONObject args) throws Exception {
        SharedPreferences preferences = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if ("apply.save".equals(action)) {
            int rate = args.getInt("rate");
            if (rate != 0 && rate != 120 && rate != 144 && rate != 165) throw new IllegalArgumentException("不支持该刷新率档位");
            if (!preferences.edit().putInt(RATE, rate).commit()) throw new IOException("保存刷新率设置失败");
        } else if ("apply.restart".equals(action)) {
            restart(activity, preferences);
            return new JSONObject().put("message", "正在重启");
        } else if (!"apply.get".equals(action)) {
            throw new IllegalArgumentException("未知应用操作");
        }
        JSONObject response = new JSONObject().put("preference", rateLimit(activity))
            .put("measuredHz", Math.round(activity.getWindowManager().getDefaultDisplay().getRefreshRate()))
            .put("targetFps", Rm64DisplayRate.targetFps()).put("ready", false);
        try {
            if (Rm64LibraryLocation.initialized()) {
                try (SQLiteDatabase db = Rm64LibrarySchema.open(false);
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
            activity.startActivity(new Intent(activity, Rm64RestartActivity.class).putExtra(EXTRA_PID, Process.myPid()));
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
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (preferences.getLong(RESTART_MARKER, 0) > 0) {
            preferences.edit().remove(RESTART_MARKER).putLong("restart_completed_at", System.currentTimeMillis()).apply();
        }
    }
}
