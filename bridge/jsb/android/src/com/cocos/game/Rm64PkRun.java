package com.cocos.game;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.UUID;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** An arena run has its own server-assigned identity and ordered physical journal. */
final class Rm64PkRun {
    private static final String TAG = "RM64-PK";
    private static final ScheduledExecutorService JOURNAL = Executors.newSingleThreadScheduledExecutor();
    private static final ExecutorService PROGRESS = Executors.newSingleThreadExecutor();
    private static final Set<String> LIVE = new HashSet<>();
    private static final String MATCH = "/api/v2/pk/matches/";

    final Rm64Online.PlayAccess online;
    final Rm64OnlinePlayManifest.Selection selection;
    final String matchId, runId, playerId, opponentId, contentSha256, title, artist;
    private final String path, key;
    final boolean items;
    final int roleId, roleLevel, roomId;
    private final String roleKey, ownerEpoch;
    final JSONObject wallet;
    private final SharedPreferences store;
    private final int durationMs;
    private final AtomicBoolean syncing = new AtomicBoolean(), polling = new AtomicBoolean();
    private String loadoutSha256, finalLoadoutSha256;
    private int seq, anchorMs;
    private long startedAt, progressSeq, nextPollUs, nextSyncUs;
    private boolean terminal;
    private volatile JSONObject opponent;
    private long checkpointVersion = -1;

    Rm64PkRun(Rm64Online.PlayAccess online, JSONObject match, JSONObject ownWallet) throws IOException, JSONException {
        this(online, match, ownWallet, 0, 0);
    }

    Rm64PkRun(Rm64Online.PlayAccess online, JSONObject match, JSONObject ownWallet, int roleId, int roleLevel)
            throws IOException, JSONException {
        this.online = online;
        final String mode = match.getString("modeId");
        items = mode.matches("coin_88|coin_398|diamond_20");
        roomId = mode.equals("coin_88") ? 1 : mode.equals("coin_398") ? 2 : mode.equals("diamond_20") ? 3 : 0;
        this.roleId = roleId;
        this.roleLevel = roleLevel;
        roleKey = roleId == 0 ? "none" : "role_" + roleId;
        ownerEpoch = items ? UUID.randomUUID().toString() : null;
        if (!online.server.equals(match.getString("serverId")) || match.getInt("protocolVersion") != 2
                || (!items && !mode.matches("no_items|diamond_20_no_items"))
                || (items && (roleId != 0 && (roleId < 1001 || roleId > 1016) || roleLevel < 0))
                || (!items && (roleId != 0 || roleLevel != 0))
                || !Rm64OnlineHttp.PROFILE.equals(match.getString("scoringProfile"))
                || !Rm64OnlineHttp.JUDGEMENT.equals(match.getString("judgementMode"))) throw new IOException("PK 比赛规则不匹配");
        matchId = id(match, "matchId");
        wallet = match.getJSONObject("nativeOwner").getJSONObject("wallet");
        if (!online.installationId.equals(id(wallet, "installationId")) || !sameWallet(wallet, ownWallet))
            throw new IOException("PK 比赛不属于当前钱包");
        JSONObject self = localPlayer(match, online.user);
        runId = id(self, "runId");
        playerId = id(self, "participantId");
        JSONObject rival = rival(match, playerId);
        opponentId = id(rival, "participantId");
        opponent = new JSONObject().put("name", rival.optString("displayName", "")).put("stale", false);
        selection = new Rm64OnlinePlayManifest.Selection(online.server, match.getString("songId"),
                match.getString("songVersionId"), match.getString("chartId"), match.getString("chartRevision"),
                match.getInt("keys"), match.getString("difficulty"));
        contentSha256 = digest(match, "contentSha256");
        title = match.getString("title");
        artist = match.optString("artist");
        durationMs = match.getInt("durationMs");
        if (durationMs <= 0 || match.getJSONObject("nativeOwner").getInt("eventSeq") != 0
                || !self.isNull("startAuthorizedAt")) throw new IOException("该 PK 对局已进入，无法重新开局");
        path = MATCH + matchId;
        key = ownerPrefix(online) + matchId;
        store = store(online.context);
        if (store.contains(key)) throw new IOException("该 PK 对局已有本机事件");
    }

    void reserve() throws IOException, JSONException {
        online.access();
        synchronized (Rm64PkRun.class) {
            if (store.contains(key) || LIVE.contains(key)) throw new IOException("PK 局已登记");
            write(store, key, new JSONObject().put("runId", runId).put("wallet", wallet)
                    .put("seq", 0).put("audioRequested", false).put("music", false).put("sealed", false)
                    .put("pending", new JSONArray()).put("nativeOwnerEpoch", ownerEpoch));
            LIVE.add(key);
        }
    }

    void requestingAudio() throws IOException, JSONException {
        synchronized (Rm64PkRun.class) {
            JSONObject journal = journal(store, key);
            write(store, key, journal.put("audioRequested", true));
        }
    }

    void released() {
        synchronized (Rm64PkRun.class) { LIVE.remove(key); }
    }

    void authorize() throws IOException, JSONException {
        JSONObject snapshot = call("GET", path + "?statisticsVersion=2", null);
        JSONObject self = localPlayer(snapshot, online.user);
        if (!runId.equals(id(self, "runId")) || !contentSha256.equals(digest(snapshot, "contentSha256"))
                || !sameWallet(snapshot.getJSONObject("nativeOwner").getJSONObject("wallet"), wallet)
                || !self.isNull("startAuthorizedAt")) throw new IOException("PK 对局已变化");
        JSONObject loadout = loadout(new int[0]);
        JSONObject ready = call("POST", path + "/ready", bound("ready").put("stateVersion", snapshot.getLong("stateVersion"))
                .put("contentSha256", contentSha256).put("loadout", loadout));
        loadoutSha256 = digest(ready.getJSONObject("nativeOwner"), "loadoutSha256");
        JSONObject started = call("POST", path + "/start", bindRun(bound("grant")));
        if (!runId.equals(id(localPlayer(started, online.user), "runId"))
                || localPlayer(started, online.user).isNull("startAuthorizedAt"))
            throw new IOException("PK 开局授权回执无效");
    }

    private JSONObject loadout(int[] itemIds) throws JSONException {
        JSONArray ids = new JSONArray();
        for (int id : itemIds) ids.put(id);
        return new JSONObject().put("itemIds", ids).put("itemsEnabled", items)
                .put("nativeRoleId", roleId).put("roleEnabled", items).put("roleKey", roleKey).put("roleLevel", roleLevel);
    }

    synchronized void finalizeItems(int[] itemIds) throws IOException, JSONException {
        if (!items || seq != 1 || terminal || loadoutSha256 == null) throw new IOException("PK 道具页顺序无效");
        JSONObject loadout = loadout(itemIds);
        final String sha = loadoutSha(loadout);
        append("loadout-finalize", event("item-start").put("sourceEvent", "original_item_page_start")
                .put("provisionalLoadoutSha256", loadoutSha256).put("loadout", loadout));
        finalLoadoutSha256 = sha;
    }

    private static String loadoutSha(JSONObject body) throws JSONException {
        return sha256("{\"itemIds\":" + body.getJSONArray("itemIds")
                + ",\"itemsEnabled\":" + body.getBoolean("itemsEnabled")
                + ",\"nativeRoleId\":" + body.getInt("nativeRoleId")
                + ",\"roleEnabled\":" + body.getBoolean("roleEnabled")
                + ",\"roleKey\":" + JSONObject.quote(body.getString("roleKey"))
                + ",\"roleLevel\":" + body.getInt("roleLevel") + "}");
    }

    private static String sha256(String body) {
        final byte[] hash;
        try { hash = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        StringBuilder output = new StringBuilder(64);
        for (byte value : hash) output.append(String.format(Locale.ROOT, "%02x", value & 255));
        return output.toString();
    }

    synchronized void entered() throws IOException, JSONException {
        if (seq != 0) return;
        append("entered", event("entered"));
    }

    synchronized void music(long started, long chartUs) throws IOException, JSONException {
        if (seq != (items ? 2 : 1) || terminal || startedAt != 0) throw new IOException("PK 音轨事件顺序无效");
        anchorMs = Math.toIntExact(chartUs / 1000L);
        JSONObject event = event("music").put("chartClockAnchorMs", anchorMs);
        if (items) event.put("finalLoadoutSha256", finalLoadoutSha256);
        append("music-started", event);
        startedAt = started;
    }

    synchronized void finish(JSONObject result, long playedAt) throws IOException, JSONException {
        if (terminal) return;
        if (seq != (items ? 3 : 2) || startedAt == 0 || result.getInt("roleId") != roleId
                || result.getInt("roleLevel") != roleLevel) throw new IOException("无法核对 PK 终局的开局与角色");
        final int score = result.getInt("score");
        final String outcome = new String[]{"completed", "failed", "quit"}[result.getInt("outcome")];
        JSONObject scoreBody = new JSONObject().put("runId", runId).put("serverId", selection.serverId)
                .put("songId", selection.songId).put("songVersionId", selection.songVersionId).put("chartId", selection.chartId)
                .put("chartRevision", selection.chartRevision).put("keys", selection.keys).put("difficulty", selection.difficulty)
                .put("score", score).put("outcome", outcome).put("startedAt", Instant.ofEpochMilli(startedAt).toString())
                .put("playedAt", Instant.ofEpochMilli(Math.max(startedAt, playedAt)).toString())
                .put("platform", "android").put("clientVersion", online.clientVersion)
                .put("scoringProfile", Rm64OnlineHttp.PROFILE).put("judgementMode", Rm64OnlineHttp.JUDGEMENT)
                .put("roleKey", roleKey).put("nativeRoleId", roleId).put("roleLevel", roleLevel);
        JSONArray grades = result.getJSONArray("grades");
        JSONObject stats = new JSONObject().put("protocolVersion", 1).put("source", "native_result")
                .put("perfect", grades.getInt(0) + grades.getInt(1) + grades.getInt(2) + grades.getInt(3))
                .put("great", grades.getInt(4)).put("miss", grades.getInt(5)).put("maxCombo", result.getInt("maxCombo"));
        append("results-with-statistics", event("terminal").put("participantId", playerId).put("terminalJournalSealed", true)
                .put("loadoutSha256", items ? finalLoadoutSha256 : loadoutSha256).put("result", scoreBody).put("statistics", stats));
        terminal = true;
    }

    synchronized void cancel(String reason) throws IOException, JSONException {
        if (terminal) return;
        append("cancel", event("cancel").put("reason", reason).put("terminalJournalSealed", true)
                .put("musicState", startedAt == 0 ? "not_started" : "started"));
        terminal = true;
    }

    JSONObject opponent() { return opponent; }

    synchronized void pump(long hostUs, JSONObject core, boolean playing) throws JSONException {
        if (hostUs >= nextSyncUs && seq > 0) {
            nextSyncUs = hostUs + 2_000_000;
            sync();
        }
        if (terminal || startedAt == 0 || hostUs < nextPollUs || !polling.compareAndSet(false, true)) return;
        nextPollUs = hostUs + 1_000_000;
        final JSONObject frame = playing ? new JSONObject().put("runId", runId).put("seq", ++progressSeq)
                .put("score", core.getJSONObject("stats").getInt("score"))
                .put("songElapsedMs", Math.max(0, Math.min(durationMs, core.getLong("chartUs") / 1000L - anchorMs))) : null;
        PROGRESS.execute(() -> {
            try {
                JSONObject packet = call(frame == null ? "GET" : "POST",
                        path + (frame == null ? "/progress" : "/progress?includeLatest=1"), frame);
                if (!matchId.equals(id(packet, "matchId")) || packet.getInt("protocolVersion") != 2) return;
                long version = packet.getLong("checkpointVersion");
                if (version < checkpointVersion) return;
                checkpointVersion = version;
                JSONObject update = new JSONObject().put("name", opponent.optString("name")).put("stale", false);
                JSONArray frames = packet.getJSONArray("frames");
                for (int i = 0; i < frames.length(); i++) copyScore(update, frames.getJSONObject(i));
                JSONObject bot = packet.optJSONObject("bot");
                if (bot != null && !bot.isNull("displayScore")) update.put("score", bot.getInt("displayScore"));
                opponent = update;
            } catch (IOException | JSONException failure) {
                JSONObject previous = opponent;
                try { opponent = new JSONObject(previous.toString()).put("stale", true); }
                catch (JSONException invalid) { Log.w(TAG, "PK progress record rejected"); }
            } finally { polling.set(false); }
        });
    }

    private void copyScore(JSONObject update, JSONObject source) throws JSONException {
        if (opponentId.equals(source.optString("participantId")) && !source.isNull("score")) {
            update.put("score", source.getInt("score")).put("stale", source.optBoolean("stale"));
        }
    }

    private JSONObject event(String action) throws JSONException {
        return bindRun(bound(action)).put("eventSeq", seq + 1);
    }

    private JSONObject bindRun(JSONObject body) throws JSONException {
        return body.put("runId", runId).put("nativeOwnerEpoch", ownerEpoch);
    }

    private JSONObject bound(String action) throws JSONException {
        return new JSONObject().put("wallet", wallet).put("idempotencyKey", runId + "/" + action);
    }

    private void append(String operation, JSONObject body) throws IOException, JSONException {
        final String payload = body.toString();
        synchronized (Rm64PkRun.class) {
            JSONObject journal = journal(store, key);
            if (journal.getInt("seq") != seq || journal.getBoolean("sealed")) throw new IOException("PK 本机事件序号冲突");
            if ("music-started".equals(operation)) journal.put("music", true);
            if ("cancel".equals(operation) || "results-with-statistics".equals(operation)) journal.put("sealed", true);
            add(journal, operation, payload);
            write(store, key, journal);
        }
        seq++;
        sync();
    }

    private static void add(JSONObject journal, String action, String payload) throws JSONException {
        journal.getJSONArray("pending").put(new JSONObject().put("action", action).put("payload", payload));
        journal.put("seq", journal.getInt("seq") + 1);
    }

    private void sync() {
        if (!syncing.compareAndSet(false, true)) return;
        JOURNAL.execute(() -> {
            boolean drained = false;
            try {
                flush(online, store, key, matchId);
                drained = true;
            } catch (IOException | JSONException failure) {
                Log.w(TAG, "PK journal pending " + matchId);
                if (transientError(failure)) JOURNAL.schedule(() -> {
                    try { online.access(); sync(); }
                    catch (IOException staleOwner) { /* Resume under the verified account. */ }
                }, 5, TimeUnit.SECONDS);
            } finally {
                syncing.set(false);
                if (drained) {
                    try { if (journal(store, key).getJSONArray("pending").length() != 0) sync(); }
                    catch (JSONException failure) { Log.w(TAG, "PK journal could not be read after flush"); }
                }
            }
        });
    }

    static void recover(Rm64Online.PlayAccess online) {
        JOURNAL.execute(() -> {
            SharedPreferences store = store(online.context);
            String prefix = ownerPrefix(online);
            for (Map.Entry<String, ?> entry : store.getAll().entrySet()) {
                String key = entry.getKey();
                if (!key.startsWith(prefix)) continue;
                try {
                    recoverStopped(online, store, key);
                    flush(online, store, key, key.substring(prefix.length()));
                } catch (IOException | JSONException failure) { Log.w(TAG, "PK journal recovery pending"); }
            }
        });
    }

    private static boolean transientError(Exception failure) {
        if (failure instanceof Rm64OnlineHttp.Failure) {
            int status = ((Rm64OnlineHttp.Failure) failure).status;
            return status >= 500 || status == 429 || status == 408;
        }
        return failure instanceof IOException;
    }

    private static void recoverStopped(Rm64Online.PlayAccess online, SharedPreferences store, String key)
            throws IOException, JSONException {
        synchronized (Rm64PkRun.class) {
            if (LIVE.contains(key)) return;
            JSONObject journal = journal(store, key);
            if (journal.getBoolean("sealed")) return;
            boolean music = journal.getBoolean("music");
            if (!music && journal.getBoolean("audioRequested")) return; // Music state unknown at process death.
            JSONObject wallet = journal.getJSONObject("wallet");
            if (!online.installationId.equals(id(wallet, "installationId"))) throw new IOException("PK journal wallet");
            String runId = id(journal, "runId");
            JSONObject cancelled = new JSONObject().put("wallet", wallet).put("idempotencyKey", runId + "/cancel")
                    .put("runId", runId).put("eventSeq", journal.getInt("seq") + 1)
                    .put("reason", "native_failed").put("terminalJournalSealed", true)
                    .put("musicState", music ? "started" : "not_started");
            if (!journal.isNull("nativeOwnerEpoch")) cancelled.put("nativeOwnerEpoch", id(journal, "nativeOwnerEpoch"));
            add(journal, "cancel", cancelled.toString());
            write(store, key, journal.put("sealed", true));
        }
    }

    private static void flush(Rm64Online.PlayAccess online, SharedPreferences store, String key, String matchId)
            throws IOException, JSONException {
        while (true) {
            JSONArray queue = journal(store, key).getJSONArray("pending");
            if (queue.length() == 0) return;
            JSONObject first = queue.getJSONObject(0);
            String action = first.getString("action"), payload = first.getString("payload");
            if (!action.matches("entered|loadout-finalize|music-started|cancel|results-with-statistics")) throw new IOException("PK journal action");
            String path = MATCH + matchId;
            JSONObject body = new JSONObject(payload);
            if ("results-with-statistics".equals(action)) {
                JSONObject snapshot = raw(online, "GET", path + "?statisticsVersion=2", null);
                if (!received(snapshot, online.user, body))
                    snapshot = raw(online, "POST", path + "/" + action, payload);
                if (!received(snapshot, online.user, body)) throw new IOException("PK 终局回执待确认");
                if (terminalView(snapshot)) over(online, path, snapshot, body);
            } else if ("loadout-finalize".equals(action)) {
                JSONObject reply = raw(online, "POST", path + "/" + action, payload);
                if (!matchId.equals(id(reply, "matchId")) || !id(body, "runId").equals(id(reply, "runId"))
                        || !id(body, "nativeOwnerEpoch").equals(id(reply, "nativeOwnerEpoch"))
                        || reply.getInt("eventSeq") != body.getInt("eventSeq") || reply.getBoolean("begin108Authorized")
                        || !loadoutSha(body.getJSONObject("loadout")).equals(digest(reply, "finalLoadoutSha256")))
                    throw new IOException("PK 道具确认回执不属于本局");
            } else {
                JSONObject reply = raw(online, "POST", path + "/" + action, payload);
                if (!matchId.equals(id(reply, "matchId"))) throw new IOException("PK 事件回执不属于本局");
                JSONObject local = localPlayer(reply, online.user);
                JSONObject owner = reply.getJSONObject("nativeOwner");
                if (!id(local, "runId").equals(id(body, "runId"))) throw new IOException("PK 事件回执不属于本次游玩");
                if (!"cancel".equals(action) && (owner.getInt("eventSeq") < body.getInt("eventSeq") || owner.optBoolean("requiresReview")))
                    throw new IOException("PK 事件未得到可靠确认");
                if ("cancel".equals(action) && terminalView(reply)) over(online, path, reply, body);
            }
            synchronized (Rm64PkRun.class) {
                JSONObject current = journal(store, key);
                JSONArray pending = current.getJSONArray("pending");
                if (!first.toString().equals(pending.getJSONObject(0).toString())) throw new IOException("PK journal order");
                pending.remove(0);
                write(store, key, current);
            }
        }
    }

    static void acknowledgeMatch(Rm64Online.PlayAccess online, String matchId) {
        JOURNAL.execute(() -> {
            SharedPreferences store = store(online.context);
            String key = ownerPrefix(online) + matchId;
            if (!store.contains(key)) return;
            try {
                JSONObject record = journal(store, key);
                if (!record.getBoolean("sealed") || record.getJSONArray("pending").length() != 0
                        || record.optBoolean("overAcknowledged")) return;
                String path = MATCH + matchId;
                JSONObject match = raw(online, "GET", path + "?statisticsVersion=2", null);
                if (!terminalView(match)) return;
                JSONObject player = localPlayer(match, online.user);
                if (!id(record, "runId").equals(id(player, "runId"))) throw new IOException("PK result identity");
                over(online, path, match, record);
                synchronized (Rm64PkRun.class) {
                    write(store, key, journal(store, key).put("overAcknowledged", true));
                }
            } catch (IOException | JSONException failure) {
                Log.w(TAG, "PK 终态确认待下次恢复");
            }
        });
    }

    private static boolean terminalView(JSONObject reply) {
        return reply.optString("state").matches("completed|cancelled|no_contest|timeout");
    }

    private static void over(Rm64Online.PlayAccess online, String path, JSONObject match, JSONObject terminalBody)
            throws IOException, JSONException {
        if (!match.getJSONObject("nativeOwner").optBoolean("overAcknowledged")) {
            raw(online, "POST", path + "/over", new JSONObject().put("wallet", terminalBody.getJSONObject("wallet"))
                    .put("idempotencyKey", terminalBody.getString("runId") + "/over").toString());
        }
        Rm64Online.reconcilePkWallet(online);
    }

    private static boolean received(JSONObject snapshot, String user, JSONObject body) throws JSONException, IOException {
        JSONObject p = localPlayer(snapshot, user), result = body.getJSONObject("result");
        if (!id(p, "participantId").equals(id(body, "participantId")) || !id(p, "runId").equals(id(body, "runId")))
            throw new IOException("PK 终局回执身份无效");
        if (p.isNull("resultId")) return false;
        if (p.getInt("resultScore") != result.getInt("score") || !p.getString("resultOutcome").equals(result.getString("outcome")))
            throw new IOException("PK 终局已存在不同成绩");
        JSONObject actual = p.getJSONObject("statistics"), expected = body.getJSONObject("statistics");
        for (String field : new String[]{"perfect", "great", "miss", "maxCombo"}) {
            if (actual.getInt(field) != expected.getInt(field)) throw new IOException("PK 终局判定回执不同");
        }
        return true;
    }

    private JSONObject call(String method, String path, JSONObject body) throws IOException, JSONException {
        return raw(online, method, path, body == null ? null : body.toString());
    }

    private static JSONObject raw(Rm64Online.PlayAccess online, String method, String path, String body)
            throws IOException, JSONException {
        return online.transport.pkBytes(method, path, body, online.access(), online.capabilities);
    }

    private static SharedPreferences store(Context context) { return context.getSharedPreferences("rm64-pk-journal", Context.MODE_PRIVATE); }
    private static String ownerPrefix(Rm64Online.PlayAccess online) { return online.server + "/" + online.user + "/" + online.installationId + "/"; }
    private static JSONObject journal(SharedPreferences store, String key) throws JSONException {
        return new JSONObject(store.getString(key, "{}"));
    }
    private static void write(SharedPreferences store, String key, JSONObject journal) throws IOException {
        String previous = store.getString(key, null);
        if (store.edit().putString(key, journal.toString()).commit()) return;
        SharedPreferences.Editor rollback = store.edit();
        if (previous == null) rollback.remove(key);
        else rollback.putString(key, previous);
        rollback.commit();
        throw new IOException("本机 PK 事件写入失败");
    }

    private static JSONObject localPlayer(JSONObject match, String user) throws JSONException, IOException {
        JSONArray players = match.getJSONArray("participants");
        if (players.length() == 2) for (int i = 0; i < 2; i++) {
            JSONObject p = players.getJSONObject(i);
            if (user.equals(p.optString("userId")) && "human".equals(p.getString("participantType"))) return p;
        }
        throw new IOException("PK 比赛不属于当前账号");
    }

    private static JSONObject rival(JSONObject match, String own) throws JSONException, IOException {
        JSONArray players = match.getJSONArray("participants");
        for (int i = 0; i < players.length(); i++) {
            JSONObject p = players.getJSONObject(i);
            if (!own.equals(id(p, "participantId"))) return p;
        }
        throw new IOException("PK 对手缺失");
    }

    private static boolean sameWallet(JSONObject a, JSONObject b) throws JSONException {
        return id(a, "installationId").equals(id(b, "installationId")) && id(a, "walletInstanceId").equals(id(b, "walletInstanceId"));
    }
    private static String digest(JSONObject source, String field) throws JSONException {
        String value = source.getString(field);
        if (!value.matches("[0-9a-f]{64}")) throw new JSONException(field);
        return value;
    }
    private static String id(JSONObject source, String field) throws JSONException {
        String value = source.getString(field);
        if (!value.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw new JSONException(field);
        return value;
    }
}
