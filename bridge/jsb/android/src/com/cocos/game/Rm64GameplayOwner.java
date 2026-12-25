package com.cocos.game;

import android.view.MotionEvent;
import android.view.View;

import java.util.function.LongConsumer;

/** Single in-process owner of Android input and focus events. */
final class Rm64GameplayOwner {
    static final Rm64GameplayOwner CURRENT = new Rm64GameplayOwner();

    enum Mode { CLASSIC, PAPA }

    interface Capture {
        void accept(long round, View view, MotionEvent event);
    }

    /** Publish both callbacks and their round identity as one snapshot. */
    static final class Lease {
        final Mode mode;
        final long round;

        private final Capture capture;
        private final LongConsumer pause;

        Lease(Mode mode, long round, Capture capture, LongConsumer pause) {
            if (mode == null || round <= 0) throw new IllegalArgumentException("Invalid gameplay owner/id");
            this.mode = mode;
            this.round = round;
            this.capture = capture;
            this.pause = pause;
        }
    }

    private volatile Lease active;
    private volatile boolean windowFocused;

    Lease active() { return active; }

    synchronized void claim(Lease next) {
        if (active != null) throw new IllegalStateException("当前演奏会话尚未关闭");
        active = next;
    }

    synchronized void release(Mode mode, long round) {
        Lease previous = active;
        if (previous != null && previous.mode == mode && previous.round == round) active = null;
    }

    synchronized void reset() {
        active = null;
        windowFocused = false;
    }

    boolean focused() { return windowFocused; }

    void capture(View view, MotionEvent event) {
        Lease owner = active;
        // Call the player on the input thread without holding the owner monitor.
        if (owner != null) owner.capture.accept(owner.round, view, event);
    }

    void requestPause() {
        Lease owner = active;
        if (owner != null) owner.pause.accept(owner.round);
    }

    void windowFocusChanged(boolean focused) {
        windowFocused = focused;
        if (!focused) requestPause();
    }
}
