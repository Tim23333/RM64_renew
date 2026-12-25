package com.cocos.game;

import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetFileDescriptor;
import android.database.sqlite.SQLiteDatabase;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaTimestamp;
import android.media.SoundPool;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseIntArray;
import android.view.MotionEvent;
import android.view.View;

import com.cocos.lib.GlobalObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.UUID;

/** Android IO for the PaPa player. Rules and projections live in core/papa. */
public final class Rm64Papa {
    private static final String TAG = "RM64Papa";
    private static final int PRESENTATION_GATES = (1 << 2) | (1 << 3);
    private static final String[] SOUNDS = {
        "singlenote.wav", "doublesinglenote.wav", "longnote.wav",
        "longslidenote.wav", "slidenote.wav", "start_time.wav",
    };

    private static final ArrayList<Integer> pending = new ArrayList<>();
    private static final SparseIntArray heldSounds = new SparseIntArray();
    private static final AudioAttributes audioAttributes = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private static SoundPool sounds;
    private static int[] samples;
    private static MediaPlayer music;
    private static String musicSource;
    private static boolean musicStarted;
    private static JSONObject frame;
    private static boolean running;
    private static boolean automatic;
    private static boolean playInputOpen;
    private static boolean forcePause;
    private static boolean countdown;
    private static int noticeMs;
    private static int autoDowns;
    private static int autoUps;
    private static int lastAudioSample;
    private static String recordId, terminalRecordState;
    private static Rm64PapaLibrary.Chart selected;
    private static Rm64LocalRunOwner.Target localTarget;
    private static long started;
    private static Rm64PapaLibrary.Role activeRole;
    private static boolean restarting;
    private static RestartReceipt restartReceipt;

    private static final class RestartReceipt {
        final String chartId, revision, round, state;
        final boolean automatic;

        RestartReceipt(Rm64PapaLibrary.Chart chart, String round, boolean automatic, String state) {
            chartId = chart.id;
            revision = chart.revision;
            this.round = round;
            this.automatic = automatic;
            this.state = state;
        }
    }

    static {
        System.loadLibrary("rm64papa_bridge");
    }

    private Rm64Papa() {}

    static native String inspectNative(byte[] mde);
    private static native String startNative(byte[] mde, long round, boolean auto, int seconds,
                                              int difficulty, int rating, int role, int level,
                                              int[] properties, int offset);
    private static native String stepNative(int ms, int gates, int[] input);
    private static native String dispatchNative(int[] input);
    private static native String controlNative(int action);
    private static native String adjustPausedOffsetNative(int deltaMs) throws IOException;
    private static native String presentationNative();
    private static native void closeNative();

    public static String catalog() {
        try {
            JSONArray charts = Rm64PapaLibrary.catalog();
            Log.i(TAG, "RM64_PAPA_CATALOG charts=" + charts.length());
            return new JSONObject().put("value", charts).toString();
        } catch (IOException | JSONException | RuntimeException error) {
            return errorResponse("曲库读取失败", error);
        }
    }

    public static String detail(String id) {
        try {
            Rm64PapaLibrary.Chart chart = Rm64PapaLibrary.chart(id);
            JSONObject detail = new JSONObject(inspectNative(chart.verifiedMde()));
            detail.put("history", Rm64PapaLibrary.history(chart));
            Log.i(TAG, "RM64_PAPA_DETAIL chart=" + id + " difficulty=" + chart.difficulty +
                " seconds=" + detail.getInt("seconds") + " history=" + detail.getJSONObject("history"));
            return new JSONObject().put("value", detail).toString();
        } catch (IOException | JSONException | RuntimeException error) {
            return errorResponse("谱面读取失败", error);
        }
    }

    public static String selectedRole() {
        try {
            return new JSONObject().put("value", Rm64PapaLibrary.selectedRole().json()).toString();
        } catch (IOException | JSONException | RuntimeException error) {
            return errorResponse("星动角色读取失败", error);
        }
    }

    public static synchronized String start(String id, boolean auto) {
        return startRound(id, auto, null);
    }

    public static synchronized String startRestart(String id, boolean auto, String oldRound) {
        RestartReceipt receipt = restartReceipt;
        if (receipt == null || !receipt.round.equals(oldRound) ||
                !receipt.chartId.equals(id) || receipt.automatic != auto) {
            return errorResponse("重新开始失败", new IllegalStateException("星动重开请求已失效"));
        }
        return startRound(id, auto, receipt);
    }

    private static final java.util.concurrent.atomic.AtomicLong OWNERS =
            new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
    private static long menuAudioOwner;

    private static String startRound(String id, boolean auto, RestartReceipt restart) {
        close();
        try {
            if (auto && (GlobalObject.getActivity().getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
                throw new IllegalStateException("自动演奏仅用于开发验收");
            }
            menuAudioOwner = OWNERS.incrementAndGet();
            Rm64MenuAudio.claimGameplay(new Rm64GameplayOwner.Lease(Rm64GameplayOwner.Mode.PAPA, menuAudioOwner,
                    Rm64Papa::capture, Rm64Papa::requestPause), false);
            activeRole = auto ? new Rm64PapaLibrary.Role(1004) : Rm64PapaLibrary.selectedRole();
            selected = Rm64PapaLibrary.chart(id);
            if (restart != null && !restart.revision.equals(selected.revision)) {
                throw new IOException("谱面已更新，请返回详情重新开始");
            }
            if (!auto) localTarget = Rm64LocalRunOwner.freeze(selected.audioRoot, selected.libraryId);
            byte[] mde = selected.verifiedMde();
            selected.verifyAudio();
            int offsetMs = Rm64PapaLibrary.loadOffsetMs();
            int seconds = new JSONObject(inspectNative(mde)).getInt("seconds");
            sounds = new SoundPool.Builder().setMaxStreams(16).setAudioAttributes(audioAttributes).build();
            samples = new int[SOUNDS.length];
            for (int i = 0; i < SOUNDS.length; i++) {
                try (AssetFileDescriptor file = sound(SOUNDS[i])) {
                    samples[i] = sounds.load(file, 1);
                }
                if (samples[i] == 0) throw new IOException("Cannot load " + SOUNDS[i]);
            }
            running = true;
            automatic = auto;
            started = System.currentTimeMillis();
            recordId = UUID.randomUUID().toString().replace("-", "");
            Log.i(TAG, "RM64_PAPA_SOURCE round=" + menuAudioOwner + " run=" + recordId + " song=" + selected.song + " chart=" + selected.id +
                " revision=" + selected.revision + " audio=" + selected.audioDigest);
            consume(startNative(mde, menuAudioOwner, auto, seconds, selected.difficulty,
                selected.rating, activeRole.id, activeRole.level, activeRole.properties, offsetMs));
            JSONObject entry = new JSONObject().put("role", activeRole.json()).put("items", new JSONArray());
            if (!auto && activeRole.id != 0) entry.put("roleIntro", activeRole.intro());
            if (restart != null) {
                frame.put("restartRecordState", restart.state);
            }
            return new JSONObject().put("value", frame.put("entry", entry)).toString();
        } catch (IOException | JSONException | RuntimeException error) {
            close();
            return errorResponse("开始游戏失败", error);
        }
    }

    private static String errorResponse(String message, Exception error) {
        Log.e(TAG, message, error);
        return "{\"error\":" + JSONObject.quote(message + " · " + error.getMessage()) + "}";
    }

    static synchronized void capture(long owner, View surface, MotionEvent event) {
        if (menuAudioOwner != owner || !playInputOpen || automatic || surface == null || surface.getWidth() <= 0 || surface.getHeight() <= 0) return;
        int[] location = new int[2];
        surface.getLocationInWindow(location);
        pending.add(event.getAction());
        pending.add(surface.getWidth());
        pending.add(surface.getHeight());
        pending.add(event.getPointerCount());
        for (int i = 0; i < event.getPointerCount(); i++) {
            pending.add(event.getPointerId(i));
            pending.add((int)(event.getX(i) - location[0]));
            pending.add((int)(event.getY(i) - location[1]));
        }
    }

    static synchronized void requestPause(long owner) {
        if (menuAudioOwner == owner && running && frame != null && frame.optInt("phase") < 3) {
            forcePause = true;
            if (music != null && music.isPlaying()) music.pause();
        }
    }

    private static int[] drainInput() {
        int[] batch = new int[pending.size()];
        for (int i = 0; i < batch.length; i++) batch[i] = pending.get(i);
        pending.clear();
        return batch;
    }

    private static void dispatchPending() throws IOException, JSONException {
        if (!pending.isEmpty()) consume(dispatchNative(drainInput()));
    }

    public static synchronized String tickWithPresentation(int ms, int presentationGates) {
        if ((presentationGates & ~PRESENTATION_GATES) != 0) {
            throw new IllegalArgumentException("Invalid PaPa presentation gates: " + presentationGates);
        }
        try {
            if (forcePause) {
                forcePause = false;
                dispatchPending();
                consume(controlNative(7));
            }
            int gates = presentationGates | (noticeMs > 0 ? 2 : 0) | (countdown ? 16 : 0);
            noticeMs = Math.max(0, noticeMs - ms);
            return consume(stepNative(ms, gates, drainInput()));
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("PaPa frame failed", error);
        }
    }

    public static synchronized String control(int action) {
        try {
            dispatchPending();
            return consume(controlNative(action));
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("PaPa control failed", error);
        }
    }

    public static synchronized String presentation() {
        return presentationNative();
    }

    public static synchronized String adjustPausedOffset(int deltaMs) {
        try {
            if (deltaMs != -10 && deltaMs != 10) throw new IllegalArgumentException("每次调整应为 ±10ms");
            dispatchPending();
            consume(adjustPausedOffsetNative(deltaMs));
            return new JSONObject().put("value", frame).toString();
        } catch (IOException | JSONException | RuntimeException error) {
            return errorResponse("星动延迟未调整", error);
        }
    }

    private static void savePausedOffset(int offsetMs) throws IOException {
        Rm64PapaLibrary.saveOffsetMs(offsetMs);
    }

    public static synchronized String restart() {
        restarting = true;
        try {
            String quit = control(4);
            closeRound();
            return quit;
        } finally {
            restarting = false;
        }
    }

    public static synchronized void close() {
        restartReceipt = null;
        closeRound();
    }

    private static void closeRound() {
        running = false;
        playInputOpen = false;
        closeNative();
        releaseMusic();
        if (sounds != null) sounds.release();
        sounds = null;
        pending.clear();
        heldSounds.clear();
        frame = null;
        forcePause = false;
        countdown = false;
        noticeMs = 0;
        autoDowns = 0;
        autoUps = 0;
        lastAudioSample = 0;
        terminalRecordState = recordId = null;
        selected = null;
        localTarget = null;
        activeRole = null;
        if (menuAudioOwner != 0) {
            Rm64MenuAudio.releaseGameplay(Rm64GameplayOwner.Mode.PAPA, menuAudioOwner);
            menuAudioOwner = 0;
        }
    }

    private static String consume(String json) throws JSONException, IOException {
        frame = new JSONObject(json);
        int stage = frame.getInt("stage");
        String round = frame.getString("round");
        if (frame.getInt("countdown") >= 0) countdown = true;
        if (frame.getInt("withdraw") != 0) countdown = false;
        float volume = .95f;
        JSONArray events = frame.getJSONArray("events");
        for (int i = 0; i < events.length(); i++) {
            JSONArray event = events.getJSONArray(i);
            int value = event.getInt(1);
            switch (event.getInt(0)) {
                case 1:
                    musicEvent(value, volume, round, stage);
                    break;
                case 3:
                    if (value == 1) autoDowns++;
                    if (value == 3) autoUps++;
                    break;
                case 4:
                    noticeMs = value == 1 ? 2730 : 0;
                    frame.put("notice", value);
                    Log.i(TAG, "RM64_PAPA_NOTICE round=" + round + " stage=" + stage + " action=" + value);
                    break;
                case 10:
                    Log.i(TAG, "RM64_PAPA_SUMMARY round=" + round + " bytes=40");
                    break;
                case 11:
                    Log.i(TAG, "RM64_PAPA_STAGE round=" + round + " id=0x" + Integer.toHexString(value));
                    break;
                case 15:
                    noteSound(value, event.getInt(2), event.getInt(3));
                    break;
                case 16:
                    volume = (float)event.getDouble(1);
                    break;
                case 18:
                    sounds.play(samples[5], 1, 1, 1, 0, 1);
                    break;
                default:
                    break;
            }
        }
        if (music != null && music.isPlaying() && stage - lastAudioSample >= 10000) {
            lastAudioSample = stage;
            MediaTimestamp timestamp = music.getTimestamp();
            Log.i(TAG, "RM64_PAPA_AUDIO_SAMPLE round=" + round + " stage=" + stage +
                " position=" + music.getCurrentPosition() + " duration=" + music.getDuration() +
                " clockNs=" + System.nanoTime() + " mediaUs=" + (timestamp == null ? -1 : timestamp.getAnchorMediaTimeUs()) +
                " mediaNs=" + (timestamp == null ? -1 : timestamp.getAnchorSytemNanoTime()) + " file=" + musicSource);
        }
        JSONObject result = frame.optJSONObject("result");
        if (frame.getInt("updated") != 0) playInputOpen = running && result == null;
        if (result != null) {
            if (terminalRecordState == null) {
                playInputOpen = false;
                if (noticeMs == 0) releaseMusic();
                running = false;
                int outcome = result.getInt("outcome"), score = result.getInt("recordScore");
                try {
                    terminalRecordState = saveResult(round, score, outcome);
                } catch (IOException | RuntimeException failure) {
                    terminalRecordState = "failed";
                    Log.e(TAG, "RM64_PAPA_SAVE_FAILED round=" + round, failure);
                }
                if (restarting && outcome == 2) {
                    restartReceipt = new RestartReceipt(selected, round, automatic, terminalRecordState);
                }
                Log.i(TAG, "RM64_PAPA_RESULT round=" + round + " state=" + terminalRecordState +
                    " stage=" + stage + " autoDown=" + autoDowns + " autoUp=" + autoUps + " " + result);
            }
            frame.put("recordId", recordId).put("recordState", terminalRecordState);
        }
        return frame.toString();
    }

    private static String saveResult(String round, int score, int outcome) throws IOException {
        if (automatic) {
            saveVerification(round, selected, outcome, score);
            return "verification";
        }
        Rm64LocalRun record = new Rm64LocalRun(localTarget.libraryId, recordId, selected.song,
            selected.id, selected.revision, selected.storedTitle, activeRole.name, 1, 0, selected.difficulty,
            activeRole.id, activeRole.level, score, outcome, started, Math.max(started, System.currentTimeMillis()));
        return Rm64LocalRunOwner.save(GlobalObject.getActivity().getApplicationContext(), localTarget, record);
    }

    private static void musicEvent(int action, float volume, String round, int stage) throws IOException {
        switch (action) {
            case 1:
            case 5:
                releaseMusic();
                musicSource = action == 1 ? selected.audio.getName() : "allcombo.wav";
                music = new MediaPlayer();
                music.setAudioAttributes(audioAttributes);
                if (action == 1) music.setDataSource(selected.audio.getAbsolutePath());
                else try (AssetFileDescriptor file = sound("allcombo.wav")) {
                    music.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
                }
                music.setVolume(volume, volume);
                music.prepare();
                // ENTER requests PLAY followed by PAUSE. Keep the chart track
                // prepared at position zero until the core sends RESUME.
                if (action == 5) {
                    music.start();
                    musicStarted = true;
                }
                break;
            case 2:
                if (musicStarted) music.pause();
                break;
            case 3:
                music.start();
                musicStarted = true;
                break;
            case 4:
                releaseMusic();
                break;
            default:
                throw new IllegalStateException("Unexpected PaPa music action " + action);
        }
        Log.i(TAG, "RM64_PAPA_MUSIC round=" + round + " action=" + action + " stage=" + stage +
            " uptime=" + SystemClock.uptimeMillis() + " file=" + musicSource +
            " playing=" + (music != null && music.isPlaying()) +
            " position=" + (music == null ? -1 : music.getCurrentPosition()));
    }

    private static void releaseMusic() {
        if (music != null) music.release();
        music = null;
        musicSource = null;
        musicStarted = false;
    }

    private static void noteSound(int action, int note, int soundId) {
        boolean held = soundId == 24 || soundId == 25;
        if (action == 1) {
            int stream = sounds.play(samples[soundId - 22], 1, 1, 1, 0, 1);
            if (held) heldSounds.put(note, stream);
        } else if (held) {
            sounds.stop(heldSounds.get(note));
            heldSounds.delete(note);
        }
    }

    private static AssetFileDescriptor sound(String file) throws IOException {
        return GlobalObject.getActivity().getAssets().openFd("rm64/papa/" + file);
    }

    private static SQLiteDatabase records() {
        Context context = GlobalObject.getActivity();
        SQLiteDatabase db = context.openOrCreateDatabase("papa-verification.sqlite", Context.MODE_PRIVATE, null);
        db.execSQL("CREATE TABLE IF NOT EXISTS runs (" +
            "round_id INTEGER PRIMARY KEY, song TEXT NOT NULL, revision TEXT NOT NULL, " +
            "play_mode INTEGER NOT NULL, keys INTEGER NOT NULL, difficulty INTEGER NOT NULL, " +
            "outcome INTEGER NOT NULL, score INTEGER NOT NULL, automatic INTEGER NOT NULL)");
        return db;
    }

    private static void saveVerification(String round, Rm64PapaLibrary.Chart chart, int outcome, int score) {
        ContentValues row = new ContentValues();
        row.put("round_id", Long.parseLong(round));
        row.put("song", chart.song);
        row.put("revision", chart.revision);
        row.put("play_mode", 1);
        row.put("keys", 0);
        row.put("difficulty", chart.difficulty);
        row.put("outcome", outcome);
        row.put("score", score);
        row.put("automatic", 1);
        try (SQLiteDatabase db = records()) {
            db.insertOrThrow("runs", null, row);
        }
        Log.i(TAG, "RM64_PAPA_VERIFY_SAVE round=" + round + " score=" + score +
            " mode=1 keys=0 difficulty=" + chart.difficulty);
    }
}
