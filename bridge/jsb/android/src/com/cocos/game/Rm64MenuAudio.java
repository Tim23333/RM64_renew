package com.cocos.game;

import android.app.Activity;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** App-owned menu audio only. No song, Classic cue or PaPa player references. */
public final class Rm64MenuAudio {
    private static final String ROOT = "rm64/menu-audio/", TAG = "RM64MenuAudio";
    private static final String MUSIC = "title_bgm.mp3";
    private static final HandlerThread THREAD = new HandlerThread(TAG);
    static { THREAD.start(); }
    private static final Handler WORKER = new Handler(THREAD.getLooper());
    private static final Rm64GameplayOwner GAMEPLAY = Rm64GameplayOwner.CURRENT;
    private static Backend backend;
    private static Rm64MenuAudioController controller;
    private static boolean resumed, focused, menuWanted, musicEnabled, effectsEnabled;
    private static String setupError;

    private Rm64MenuAudio() {}

    /** Called by the Activity after its assets are available. Permission/settings are supplied separately. */
    public static String attach(Activity activity) {
        final Context app = activity.getApplicationContext();
        return call(() -> {
            if (backend != null) throw new IllegalStateException("Menu audio already attached");
            resumed = focused = menuWanted = false; GAMEPLAY.reset();
            try {
                backend = new Backend(app);
                controller = new Rm64MenuAudioController(backend);
                backend.loadCues();
                setupError = null;
            } catch (IOException | RuntimeException error) {
                setupError = error.toString();
                Log.e(TAG, "attach: " + setupError);
                if (backend != null) backend.releaseCues();
                backend = null; controller = null;
            }
            return snapshot();
        });
    }

    public static String setEnabled(boolean music, boolean effects) {
        return call(() -> { musicEnabled = music; effectsEnabled = effects; reconcile(); return snapshot(); });
    }
    public static String setMenu(boolean menu) {
        return call(() -> { menuWanted = menu; reconcile(); return snapshot(); });
    }
    public static String onResume() { return call(() -> { resumed = true; reconcile(); return snapshot(); }); }
    public static String onPause() { return call(() -> { resumed = false; reconcile(); return snapshot(); }); }
    public static String onWindowFocusChanged(boolean value) {
        return call(() -> { focused = value; reconcile(); return snapshot(); });
    }
    public static String claimGameplay(String owner, long roundId) {
        return claimGameplay(owner, roundId, false);
    }
    public static String claimGameplay(String owner, long roundId, boolean playStartCue) {
        Rm64GameplayOwner.Mode mode = gameplayMode(owner, roundId);
        return call(() -> {
            if (GAMEPLAY.active() != null) throw new IllegalStateException("当前演奏会话尚未关闭");
            boolean allowed = playStartCue && controller != null && controller.audible() && controller.effectsEnabled;
            if (controller != null) controller.retireForGameplay(resumed, focused, musicEnabled, effectsEnabled);
            GAMEPLAY.claim(mode, roundId);
            boolean played = false;
            if (allowed) {
                try { backend.playCue(3, false); controller.cueError = null; played = true; }
                catch (IOException error) { controller.cueError = error.toString(); }
            }
            return json().put("startCuePlayed", played).toString();
        });
    }
    public static String releaseGameplay(String owner, long roundId) {
        Rm64GameplayOwner.Mode mode = gameplayMode(owner, roundId);
        return call(() -> {
            GAMEPLAY.release(mode, roundId);
            reconcile(); return snapshot();
        });
    }
    public static String cue(int clip) {
        return call(() -> {
            boolean played = controller != null && controller.cue(clip);
            return json().put("accepted", played).toString();
        });
    }
    static void classicButton(long id, boolean back) {
        WORKER.post(() -> {
            final Rm64GameplayOwner.Lease lease = GAMEPLAY.active();
            if (backend == null || !resumed || !focused || !effectsEnabled || lease == null ||
                    lease.mode != Rm64GameplayOwner.Mode.CLASSIC || lease.round != id) return;
            try {
                backend.playCue(back ? 2 : 1, false);
                Log.i(TAG, "classic button round=" + id + " key=" + (back ? 3 : 2));
            } catch (IOException error) {
                Log.w(TAG, "Classic button cue unavailable", error);
            }
        });
    }

    public static String state() { return call(Rm64MenuAudio::snapshot); }
    public static String onDestroy() {
        return call(() -> {
            menuWanted = resumed = focused = false;
            if (controller != null) controller.close();
            if (backend != null) backend.releaseCues();
            String receipt = snapshot();
            if (controller == null || !controller.blocked) { backend = null; controller = null; GAMEPLAY.reset(); }
            return receipt;
        });
    }

    private static Rm64GameplayOwner.Mode gameplayMode(String owner, long id) {
        if (id > 0) {
            if ("classic".equals(owner)) return Rm64GameplayOwner.Mode.CLASSIC;
            if ("papa".equals(owner)) return Rm64GameplayOwner.Mode.PAPA;
        }
        throw new IllegalArgumentException("Invalid gameplay owner/id");
    }
    private static void reconcile() {
        if (controller != null) controller.sync(menuWanted && GAMEPLAY.active() == null, resumed, focused, musicEnabled, effectsEnabled);
    }
    private static String snapshot() throws JSONException { return json().toString(); }
    private static JSONObject json() throws JSONException {
        final Rm64GameplayOwner.Lease lease = GAMEPLAY.active();
        final JSONObject gameplay = new JSONObject();
        if (lease != null)
            gameplay.put(lease.mode == Rm64GameplayOwner.Mode.CLASSIC ? "classic" : "papa", lease.round);
        JSONObject value = new JSONObject().put("attached", controller != null).put("menu", menuWanted)
                .put("foreground", resumed).put("windowFocus", focused).put("musicEnabled", musicEnabled)
                .put("effectsEnabled", effectsEnabled).put("gameplay", gameplay);
        if (controller != null) {
            value.put("music", controller.music).put("generation", controller.generation).put("starts", controller.starts)
                    .put("audioFocus", controller.audioFocus).put("retirementPending", controller.blocked)
                    .put("closed", controller.closed).put("error", controller.error).put("cueError", controller.cueError)
                    .put("cue1Ready", backend.ready[0]).put("cue2Ready", backend.ready[1])
                    .put("cue3Ready", backend.ready[2]);
        } else value.put("music", "unavailable");
        if (setupError != null) value.put("sourceError", setupError);
        return value;
    }
    private static String call(Callable<String> action) {
        if (Looper.myLooper() == THREAD.getLooper()) {
            try { return action.call(); } catch (Exception error) { throw new IllegalStateException(error); }
        }
        FutureTask<String> task = new FutureTask<>(action);
        if (!WORKER.post(task)) throw new IllegalStateException("Menu audio worker rejected action");
        try { return task.get(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
        catch (ExecutionException error) { throw new IllegalStateException(error.getCause()); }
    }

    private static final class Backend implements Rm64MenuAudioController.Output {
        private final AssetManager assets;
        private final AudioManager manager;
        private final SoundPool cues;
        private final int[] samples = new int[3], streams = new int[3];
        final boolean[] ready = new boolean[3];
        private MediaPlayer player;
        private long playerGeneration;
        private boolean focusHeld, cuesReleased;
        private long focusSerial;
        private AudioManager.OnAudioFocusChangeListener focusListener;

        Backend(Context context) {
            assets = context.getAssets(); manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            AudioAttributes attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            cues = new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build();
            cues.setOnLoadCompleteListener((pool, sample, status) -> WORKER.post(() -> {
                if (cuesReleased || backend != this) return;
                for (int i = 0; i < samples.length; ++i) if (samples[i] == sample) ready[i] = status == 0;
                if (status != 0 && controller != null) controller.cueError = "SoundPool load failed: " + status;
            }));
        }
        void loadCues() throws IOException {
            String[] files = {"button_01.wav", "button_02.wav", "music_start.wav"};
            for (int i = 0; i < files.length; ++i) try (AssetFileDescriptor fd = assets.openFd(ROOT + files[i])) {
                samples[i] = cues.load(fd, 1);
                if (samples[i] == 0) throw new IOException("Cannot load menu cue " + (i + 1));
            }
        }
        private void focus() throws IOException {
            if (focusHeld) return;
            final long token = ++focusSerial;
            focusListener = change -> WORKER.post(() -> {
                // Ignore queued changes from an abandoned focus request, including after a round starts.
                if (backend == this && focusHeld && token == focusSerial && controller != null)
                    controller.focus(change == AudioManager.AUDIOFOCUS_GAIN);
            });
            if (manager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                    != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw new IOException("Menu audio focus denied");
            focusHeld = true;
        }
        @Override public void prepare(long generation) throws IOException {
            if (player != null) throw new IllegalStateException("Previous menu player still owned");
            focus(); playerGeneration = generation;
            MediaPlayer next = new MediaPlayer(); player = next;
            next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            next.setLooping(true); next.setVolume(.5f, .5f);
            next.setOnPreparedListener(value -> { if (backend == this) controller.prepared(generation); });
            next.setOnErrorListener((value, what, extra) -> {
                if (backend == this) controller.failed(generation, "MediaPlayer " + what + "/" + extra);
                return true;
            });
            try (AssetFileDescriptor fd = assets.openFd(ROOT + MUSIC)) {
                next.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            }
            next.prepareAsync();
        }
        @Override public void start(long generation) {
            if (player == null || playerGeneration != generation) throw new IllegalStateException("Retired menu generation");
            player.start(); Log.i(TAG, "menu started generation=" + generation + " asset=" + MUSIC);
        }
        @Override public void stop() {
            if (player != null) { player.release(); player = null; }
        }
        @Override public void cue(int key) throws IOException {
            playCue(key, true);
        }
        void playCue(int key, boolean requestFocus) throws IOException {
            int index = key - 1;
            if (!ready[index]) throw new IOException("Menu cue is not ready: " + key);
            if (requestFocus) focus();
            if (streams[index] != 0) cues.stop(streams[index]);
            streams[index] = cues.play(samples[index], 1f, 1f, 1, 0, 1f);
            if (streams[index] == 0) throw new IOException("Menu cue play rejected: " + key);
        }
        @Override public void stopCues() {
            if (cuesReleased) return;
            for (int i = 0; i < streams.length; ++i) { if (streams[i] != 0) cues.stop(streams[i]); streams[i] = 0; }
        }
        @Override public void abandonFocus() {
            if (focusHeld) {
                ++focusSerial; focusHeld = false;
                manager.abandonAudioFocus(focusListener);
            }
        }
        void releaseCues() { if (!cuesReleased) { cues.release(); cuesReleased = true; } }
    }
}
