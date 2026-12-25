package com.cocos.game;

import android.app.Activity;
import android.os.Build;
import android.util.Log;
import android.window.OnBackInvokedDispatcher;

import com.cocos.lib.CocosHelper;
import com.cocos.lib.JsbBridge;

/** Delivers Android navigation and window events to the scene. */
final class Rm64PlatformBack {
    private Rm64PlatformBack() {}

    static void register(Activity activity) {
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, activity::onBackPressed);
        }
    }

    static void dispatch() {
        Log.i("RM64Navigation", "system back");
        CocosHelper.runOnGameThread(() -> JsbBridge.sendToScript("RM64_PLATFORM_BACK", ""));
    }

    static void dispatchFocusLost() {
        CocosHelper.runOnGameThread(() -> JsbBridge.sendToScript("RM64_PLATFORM_FOCUS_LOST", ""));
    }
}
