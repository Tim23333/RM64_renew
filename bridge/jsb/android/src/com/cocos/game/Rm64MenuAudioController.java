package com.cocos.game;

/** Menu-only policy. Called on one audio worker; never owns a round's player or cues. */
final class Rm64MenuAudioController {
    interface Output {
        void prepare(long generation) throws Exception;
        void start(long generation) throws Exception;
        void stop() throws Exception;
        void cue(int key) throws Exception;
        void stopCues();
        void abandonFocus();
    }
    final Output output;
    boolean menu, foreground, windowFocus, musicEnabled, effectsEnabled;
    boolean audioFocus = true, blocked, closed;
    long generation;
    String music = "stopped", error;
    String cueError;
    int starts;

    Rm64MenuAudioController(Output output) { this.output = output; }

    boolean audible() { return !closed && menu && foreground && windowFocus && audioFocus; }

    void sync(boolean menu, boolean foreground, boolean windowFocus, boolean music, boolean effects) {
        if (closed) throw new IllegalStateException("Menu audio is closed");
        boolean changed = this.menu != menu || this.foreground != foreground || this.windowFocus != windowFocus
                || musicEnabled != music || effectsEnabled != effects;
        this.menu = menu; this.foreground = foreground; this.windowFocus = windowFocus;
        musicEnabled = music; effectsEnabled = effects;
        if (!menu || !foreground || !windowFocus) {
            retire(); output.abandonFocus(); audioFocus = true;
        } else {
            if (!effects || !audioFocus) output.stopCues();
            if (!music || !audioFocus) retireMusic();
            else if (changed && !blocked && (this.music.equals("stopped") || this.music.equals("error"))) prepare();
        }
    }

    void retireForGameplay(boolean foreground, boolean windowFocus, boolean music, boolean effects) {
        sync(false, foreground, windowFocus, music, effects);
        if (blocked) throw new IllegalStateException("菜单音轨未释放：" + error);
    }

    private void prepare() {
        error = null; music = "preparing"; long token = ++generation;
        try { output.prepare(token); }
        catch (Exception failure) { failed(token, failure.toString()); }
    }

    void prepared(long token) {
        if (token != generation || !audible() || !musicEnabled || !music.equals("preparing")) return;
        try { output.start(token); music = "playing"; ++starts; }
        catch (Exception failure) { failed(token, failure.toString()); }
    }

    void failed(long token, String reason) {
        if (token != generation) return;
        error = reason;
        retireMusic();
        music = "error";
    }

    void focus(boolean granted) {
        if (closed || audioFocus == granted) return;
        audioFocus = granted;
        if (!granted) retire();
        else if (audible() && musicEnabled && !blocked && music.equals("stopped")) prepare();
    }

    boolean cue(int key) {
        if (key < 1 || key > 3) throw new IllegalArgumentException("Only menu cue 1/2/3");
        if (!audible() || !effectsEnabled) return false;
        try { output.cue(key); cueError = null; return true; }
        catch (Exception failure) { cueError = failure.toString(); return false; }
    }

    private void retireMusic() {
        if (music.equals("stopped") && !blocked) return;
        ++generation; // Revoke a pending prepared callback before releasing its player.
        try { output.stop(); blocked = false; music = "stopped"; }
        catch (Exception failure) { blocked = true; music = "error"; error = failure.toString(); }
    }

    private void retire() { output.stopCues(); retireMusic(); }

    void close() { retire(); output.abandonFocus(); closed = true; }
}
