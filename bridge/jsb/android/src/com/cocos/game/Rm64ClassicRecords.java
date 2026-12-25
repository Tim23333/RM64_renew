package com.cocos.game;

import android.database.sqlite.SQLiteException;
import android.util.Log;
import com.cocos.lib.GlobalObject;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.Executor;

/** One run's immutable identity, durable submission and PK release ordering. */
final class Rm64ClassicRecords {
    private static final String TAG = "RM64Classic";
    private final Executor io;
    private final Object monitor;
    private final long id;
    final String run;
    private final Rm64Online.PlayAccess online;
    final Rm64PkRun pk;
    private final int roleId;
    private final JSONObject selectedRole;

    Rm64LocalRunOwner.Target localTarget;
    private Rm64LocalRun localResult;
    Rm64OnlineResultOutbox.RunIntent onlineIntent;
    long started, played;
    String record = "none", recordError;
    boolean newLocalRecord;
    boolean preparationDone, pkAuthorizing;
    private boolean pkReleaseRequested, pkDrainDone = true, pkSealScheduled;
    volatile boolean pkMusicUncertain;
    String pkCancelReason = "user_cancel";

    Rm64ClassicRecords(long id, String run, Rm64Online.PlayAccess online, Rm64PkRun pk,
            int roleId, JSONObject selectedRole, Executor io, Object monitor) {
        this.id = id;
        this.run = run;
        this.online = online;
        this.pk = pk;
        this.roleId = roleId;
        this.selectedRole = selectedRole;
        this.io = io;
        this.monitor = monitor;
    }

    private boolean submitted() {
        return "saving".equals(record) || "saved".equals(record);
    }

    void saveInterrupted(JSONObject core) throws JSONException {
        if (started == 0 || submitted()) return;
        if (pk != null) savePk(core);
        else if (onlineIntent != null) saveOnline(core);
    }

    void cancelBeforeBegin() {
        if (onlineIntent != null && started == 0) {
            final Rm64OnlineResultOutbox.RunIntent intent = onlineIntent;
            onlineIntent = null;
            io.execute(() -> {
                try {
                    Rm64Online.outbox(online.context).cancelBeforeBegin(intent.key, intent.sha256);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "在线局前取消记录失败 round=" + id, failure);
                }
            });
        }
    }

    Runnable beginMediaDrain() {
        pkDrainDone = false;
        return () -> {
            synchronized (monitor) {
                pkDrainDone = true;
                sealPkWhenDrained();
            }
        };
    }

    void release() {
        pkReleaseRequested = true;
        sealPkWhenDrained();
    }

    void save(JSONObject core, Rm64ClassicLibrary.Chart chart) throws JSONException {
        if (submitted()) return;
        if (pk != null) {
            savePk(core);
            return;
        }
        if (onlineIntent != null) {
            saveOnline(core);
            return;
        }
        final JSONObject result = core.getJSONObject("result");
        if (!result.getBoolean("eligible")) return;
        final int role = result.getInt("roleId");
        final int level = result.getInt("roleLevel");
        final long score = result.getLong("score");
        record = "saving";
        recordError = null;
        io.execute(() -> {
            String error = null;
            String outcome = "save-failed";
            boolean newRecord = false;
            try {
                if (localResult == null) {
                    if (score < 0 || score > Integer.MAX_VALUE) throw new IOException("无效的完整成绩");
                    final String roleName = role == 0 ? "未使用角色" : Rm64ClassicLibrary.classicRole(role).getString("name");
                    localResult = new Rm64LocalRun(localTarget.libraryId, run,
                        chart.song, chart.id, chart.revision, chart.storedTitle, roleName,
                        0, chart.keys, chart.difficulty, role, level, (int) score, 0,
                        started, played);
                }
                final String saved = Rm64LocalRunOwner.save(GlobalObject.getActivity().getApplicationContext(),
                    localTarget, localResult);
                if ("pending".equals(saved)) throw new IOException("成绩已持久排队，提交未确认，请重试");
                outcome = saved;
                if ("saved".equals(saved)) {
                    try {
                        newRecord = Rm64ClassicLibrary.isNewLocalRecord(chart, run, score);
                    } catch (IOException | SQLiteException historyError) {
                        Log.w(TAG, "cannot determine local result record round=" + id, historyError);
                    }
                }
            } catch (IOException | JSONException | RuntimeException failure) {
                error = failure.getClass().getSimpleName() + " · " + failure.getMessage();
            }
            synchronized (monitor) {
                newLocalRecord = newRecord;
                record = outcome;
                recordError = error;
                Log.i(TAG, "record round=" + id + " run=" + run + " state=" + record
                        + " score=" + score);
            }
        });
    }

    void markOnlineBegin(JSONObject core) throws JSONException {
        final int role = core.getInt("roleId"), level = core.getInt("roleLevel");
        final long started = this.started;
        final Rm64OnlineResultOutbox.RunIntent intent = onlineIntent;
        io.execute(() -> {
            try {
                Rm64Online.outbox(online.context).begin(intent.key, intent.sha256, started, role, level,
                        Rm64OnlineHttp.JUDGEMENT);
            } catch (RuntimeException failure) {
                Log.w(TAG, "在线开局记录失败 round=" + id, failure);
            }
        });
    }

    private void saveOnline(JSONObject core) throws JSONException {
        if (started == 0) return;
        final JSONObject result = core.getJSONObject("result");
        if (result.getInt("roleId") != roleId || result.getInt("roleLevel") !=
                (selectedRole == null ? 0 : selectedRole.getInt("level"))) {
            record = "save-failed";
            recordError = "终局角色与开始时不同";
            return;
        }
        final String outcome = new String[]{"completed", "failed", "quit"}[result.getInt("outcome")];
        final int score = result.getInt("score");
        final int role = result.getInt("roleId"), level = result.getInt("roleLevel");
        if (played == 0) played = Math.max(started, System.currentTimeMillis());
        final long completedAt = played;
        final Rm64OnlineResultOutbox.RunIntent intent = onlineIntent;
        record = "saving";
        recordError = null;
        io.execute(() -> {
            String error = null;
            try {
                final Rm64OnlineResultOutbox outbox = Rm64Online.outbox(online.context);
                outbox.begin(intent.key, intent.sha256, started, role, level, Rm64OnlineHttp.JUDGEMENT);
                outbox.freeze(intent.key, intent.sha256, score, outcome, completedAt);
                Rm64Online.submitResults(online);
            } catch (RuntimeException failure) {
                error = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                Log.w(TAG, "在线成绩写入失败 round=" + id, failure);
            }
            synchronized (monitor) {
                record = error == null ? "saved" : "save-failed";
                recordError = error;
            }
        });
    }

    private void savePk(JSONObject core) throws JSONException {
        try {
            if (played == 0) played = Math.max(started, System.currentTimeMillis());
            pk.finish(core.getJSONObject("result"), played);
            if (pkSealScheduled) pk.released();
            record = "saved";
            recordError = null;
        } catch (IOException failure) {
            record = "save-failed";
            recordError = failure.getMessage();
        }
    }

    void sealPkWhenDrained() {
        if (pk == null || !pkReleaseRequested || !preparationDone || !pkDrainDone
                || pkAuthorizing || pkSealScheduled) return;
        pkSealScheduled = true;
        if (pkMusicUncertain || "save-failed".equals(record)) return;
        try { pk.cancel(pkCancelReason); }
        catch (IOException | JSONException failure) { Log.w(TAG, "PK terminal journal pending", failure); }
        finally { pk.released(); }
    }
}
