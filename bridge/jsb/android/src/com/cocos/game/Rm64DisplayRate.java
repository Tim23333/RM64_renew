package com.cocos.game;

import android.app.Activity;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;

/** App-local refresh vote for the existing native game surface. */
public final class Rm64DisplayRate {
    private static final int LIMIT = 165;
    private static volatile int target = 60;

    private Rm64DisplayRate() {}

    // Called by Cocos reflection after the Activity has initialized the surface.
    public static int targetFps() { return target; }

    static void attach(Activity activity, SurfaceView view) {
        final Display display = view.getDisplay() != null ? view.getDisplay() :
                activity.getWindowManager().getDefaultDisplay();
        final Display.Mode current = display.getMode();
        final int preference = Rm64ConfigurationApply.rateLimit(activity);
        final int limit = preference == 0 ? LIMIT : preference;
        Display.Mode preferred = null, lowest = current;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() != current.getPhysicalWidth() ||
                    mode.getPhysicalHeight() != current.getPhysicalHeight()) continue;
            if (mode.getRefreshRate() < lowest.getRefreshRate()) lowest = mode;
            if (Math.round(mode.getRefreshRate()) <= limit &&
                    (preferred == null || mode.getRefreshRate() > preferred.getRefreshRate())) preferred = mode;
        }
        if (preferred == null) preferred = lowest;
        target = Math.min(limit, Math.round(preferred.getRefreshRate()));
        final WindowManager.LayoutParams attributes = activity.getWindow().getAttributes();
        attributes.preferredDisplayModeId = preferred.getModeId();
        activity.getWindow().setAttributes(attributes);
        Log.i("RM64Display", "targetFps=" + target + " requestedMode=" + preferred.getModeId() +
                " initialHz=" + current.getRefreshRate());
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
