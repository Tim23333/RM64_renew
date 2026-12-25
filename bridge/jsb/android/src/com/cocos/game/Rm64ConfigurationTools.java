package com.cocos.game;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;
import com.cocos.lib.CocosHelper;
import com.cocos.lib.GlobalObject;
import com.cocos.lib.JsbBridge;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Runs configuration IO independently of the render thread. */
public final class Rm64ConfigurationTools {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> new Thread(task, "rm64-configuration"));
    private Rm64ConfigurationTools() {}

    public static void request(String id, String action, String json) {
        execute(() -> {
            JSONObject reply = new JSONObject();
            try {
                reply.put("id", id);
                try {
                    reply.put("data", handle(action, new JSONObject(json)));
                } catch (Exception error) {
                    Log.w("RM64Configuration", "Configuration action failed: " + action + " / " + error.getClass().getSimpleName());
                    String message = error instanceof IOException || error instanceof IllegalArgumentException
                        ? error.getMessage() : "配置操作失败，请重试";
                    reply.put("error", message == null || message.isEmpty() ? "配置操作失败" : message);
                }
            } catch (org.json.JSONException error) {
                throw new IllegalStateException(error);
            }
            send("RM64_CONFIGURATION_REPLY", reply.toString());
        });
    }

    private static JSONObject handle(String action, JSONObject args) throws Exception {
        Activity activity = GlobalObject.getActivity();
        switch (action.split("\\.", 2)[0]) {
            case "profile": return Rm64ConfigurationProfile.handle(action, args);
            case "system": return Rm64ConfigurationDiagnostics.handle(action, args);
            case "apply": return Rm64ConfigurationApply.handle(activity, action, args);
            case "song":
                if ("song.artwork".equals(action)) return Rm64ConfigurationArtwork.pick(activity, args);
                return Rm64ConfigurationSongs.handle(action, args);
            case "library": return Rm64ConfigurationSongs.handle(action, args);
            case "class": return Rm64ConfigurationClasses.handle(action, args);
            default: throw new IllegalArgumentException("未知配置操作");
        }
    }

    static void onActivityResult(int request, int result, Intent data) {
        if (Rm64ConfigurationProfile.onActivityResult(request, result, data)) return;
        if (Rm64ConfigurationDiagnostics.onActivityResult(request, result, data)) return;
        Rm64ConfigurationArtwork.onActivityResult(request, result, data);
    }

    static void execute(Runnable action) { IO.execute(action); }
    static void notifyChanged() { notifyChanged(""); }
    static void notifyChanged(String section) { send("RM64_CONFIGURATION_CHANGED", section); }

    private static void send(String event, String value) {
        CocosHelper.runOnGameThread(() -> JsbBridge.sendToScript(event, value));
    }
}
