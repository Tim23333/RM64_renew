package com.cocos.game;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import java.io.IOException;

/** App-local refresh vote for the existing native game surface. */
public final class Rm64DisplayRate {
    private static final String RATE = "maximum_hz";
    private static volatile int target = 60;

    private Rm64DisplayRate() {}

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("rm64-display", Context.MODE_PRIVATE);
    }

    static int rateLimit(SharedPreferences preferences) {
        return preferences.getInt(RATE, 0);
    }

    static void saveLimit(SharedPreferences preferences, int rate) throws IOException {
        if (rate < 0) throw new IllegalArgumentException("目标帧率不能为负数");
        if (!preferences.edit().putInt(RATE, rate).commit()) throw new IOException("保存刷新率设置失败");
    }

    // Called by Cocos reflection after the Activity has initialized the surface.
    public static int targetFps() { return target; }

    // Frame pacing is independent of the panel mode. A virtual display may offer only 15 and 240 Hz.
    static Display.Mode preferredMode(Display.Mode current, Display.Mode[] modes, int preference) {
        Display.Mode fastest = current;
        for (Display.Mode mode : modes) {
            if (mode.getPhysicalWidth() != current.getPhysicalWidth() ||
                    mode.getPhysicalHeight() != current.getPhysicalHeight()) continue;
            if (preference > 0 && Math.round(mode.getRefreshRate()) == preference) return mode;
            if (mode.getRefreshRate() > fastest.getRefreshRate()) fastest = mode;
        }
        return fastest;
    }

    static int gameFps(Display.Mode mode, int preference) {
        int refresh = Math.round(mode.getRefreshRate());
        return preference == 0 ? refresh : Math.min(preference, refresh);
    }

    static void attach(Activity activity, SurfaceView view) {
        final Display display = view.getDisplay() != null ? view.getDisplay() :
                activity.getWindowManager().getDefaultDisplay();
        final Display.Mode current = display.getMode();
        final int preference = rateLimit(preferences(activity));
        final Display.Mode preferred = preferredMode(current, display.getSupportedModes(), preference);
        target = gameFps(preferred, preference);
        final WindowManager.LayoutParams attributes = activity.getWindow().getAttributes();
        attributes.preferredDisplayModeId = preferred.getModeId();
        activity.getWindow().setAttributes(attributes);
        Log.i("RM64Display", "targetFps=" + target + " requestedMode=" + preferred.getModeId() +
                " initialHz=" + current.getRefreshRate() + " selectedHz=" + preferred.getRefreshRate()
                + " preference=" + preference);
        if (Build.VERSION.SDK_INT < 30) return;
        final SurfaceHolder holder = view.getHolder();
        holder.addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder source) { vote(source.getSurface()); }
            @Override public void surfaceChanged(SurfaceHolder source, int format, int width, int height) {}
            @Override public void surfaceDestroyed(SurfaceHolder source) {}
        });
        vote(holder.getSurface());
    }

    private static void vote(Surface surface) {
        if (surface.isValid()) surface.setFrameRate(target, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
    }
}
