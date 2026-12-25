package com.cocos.game;

import android.view.MotionEvent;
import android.view.View;

/** Single in-process owner of Android input and focus events. */
final class Rm64GameplayOwner {
    static final Rm64GameplayOwner CURRENT = new Rm64GameplayOwner();

    enum Mode { CLASSIC, PAPA }

    static final class Lease {
        final Mode mode;
        final long round;

        Lease(Mode mode, long round) {
            this.mode = mode;
            this.round = round;
        }
    }

    private volatile Lease active;
    private volatile boolean windowFocused;

    Lease active() { return active; }

    synchronized void claim(Mode mode, long round) {
        if (active != null) throw new IllegalStateException("当前演奏会话尚未关闭");
        active = new Lease(mode, round);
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
        if (owner == null) return;
        if (owner.mode == Mode.CLASSIC) Rm64ClassicRound.capture(owner.round, view, event);
        else Rm64Papa.capture(owner.round, view, event);
    }

    void requestPause() {
        Lease owner = active;
        if (owner == null) return;
        if (owner.mode == Mode.CLASSIC) Rm64ClassicRound.requestPause(owner.round);
        else Rm64Papa.requestPause(owner.round);
    }

    void windowFocusChanged(boolean focused) {
        windowFocused = focused;
        if (!focused) requestPause();
    }
}
