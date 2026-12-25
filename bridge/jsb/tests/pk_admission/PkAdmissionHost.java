package com.cocos.game;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Environment;
import com.cocos.lib.GlobalObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class PkAdmissionHost {
    private static final String PK = "/api/v2/pk";
    private static final String QUEUE = PK + "/queue";
    private static final String RULES = "original-pk-confirmed-20261103-v1";
    private static final String ADAPTER = "android-original-pvp-v2-4kez-r1";
    private static final String SERVER = id(1);
    private static final String USER = id(2);
    private static final String INSTALL = id(3);
    private static final String QUEUE_ID = id(4);
    private static final String LOCAL_ADAPTER = "android-original-pvp-v2-local-items-v1";
    private static final String DEBIT = id(5);
    private static final String REFUND = id(6);
    private static final String MATCH = id(7);
    private static File scratch, assets;
    private static JSONObject wire;

    public static void main(String[] args) throws Exception {
        scratch = new File(args[0]);
        assets = new File(args[1]);
        wire = new JSONObject(new String(Files.readAllBytes(new File(args[2]).toPath()), StandardCharsets.UTF_8));
        Environment.allowed = true;
        explicitEntryAndWhitelist();
        postAndAckLoss();
        cancelledBeforeDebit();
        cancelVersionAndMatchRace();
        diamondInsufficient();
        staleAndForeignOwner();
        freshMatchLaunchGate();
        claimAndReconcile();
        terminalDecisions();
        localItemAdmission();
        System.out.println("PASS_B25_PK_ADMISSION_SQLITE 10/10");
    }

    private static void explicitEntryAndWhitelist() throws Exception {
        Fake server = setup("white-list", 500, 60);
        Rm64Online.PlayAccess owner = access(server, USER);
        check(state(Rm64PkAdmission.poll(owner)).equals("idle"), "idle poll");
        check(state(Rm64PkAdmission.cancel(owner)).equals("idle"), "idle cancel");
        for (int room : new int[]{4, 5, 8}) {
            fails("pk_room_unsupported", () -> Rm64PkAdmission.start(owner, room));
        }
        check(server.calls.isEmpty(), "unsupported and idle do not make requests");
        server.itemsEnabled = true;
        fails("pk_room_unsupported", () -> Rm64PkAdmission.start(owner, 6));
        server.itemsEnabled = false;
        server.falseFee = true;
        fails("pk_room_unsupported", () -> Rm64PkAdmission.start(owner, 6));
        server.falseFee = false;
        Context.failNextCommit = true;
        fails("pk_admission_journal_write", () -> Rm64PkAdmission.start(owner, 6));
        check(server.posts.isEmpty(), "failed intent commit does not POST");
        server.rejectPost = true;
        fails("pk_pool_empty", () -> Rm64PkAdmission.start(owner, 6));
        check(state(Rm64PkAdmission.poll(access(server, USER))).equals("idle"), "definitive server rejection clears intent");
        balance(500, 60, 0);
    }

    private static void localItemAdmission() throws Exception {
        Fake server = setup("local-items", 500, 60);
        server.rejectPost = true;
        for (int room : new int[]{1, 2, 3}) {
            fails("pk_pool_empty", () -> Rm64PkAdmission.start(access(server, USER), room));
            JSONObject posted = new JSONObject(server.posts.get(server.posts.size() - 1));
            check(posted.getInt("roomId") == room && LOCAL_ADAPTER.equals(posted.getString("nativeAdapterVersion"))
                && posted.getInt("previewNativeRoleId") == 1012, "original local item adapter and frozen role");
        }
        balance(500, 60, 0);
    }

    private static void postAndAckLoss() throws Exception {
        Fake server = setup("retry", 500, 60);
        server.dropPost = true;
        fails("lost_queue_reply", () -> Rm64PkAdmission.start(access(server, USER), 6));
        balance(500, 60, 0);
        server.dropAck = true;
        fails("lost_ack_request", () -> Rm64PkAdmission.poll(access(server, USER)));
        balance(412, 60, 1);
        JSONObject queued = Rm64PkAdmission.poll(access(server, USER));
        check(state(queued).equals("queued") && "applied".equals(queued.getString("walletStatus")), "recovered queue");
        check(server.posts.size() == 2 && server.posts.get(0).equals(server.posts.get(1)), "byte-identical retry body");
        check(server.acks.size() == 2 && server.acks.get(0).equals(server.acks.get(1)), "byte-identical debit ACK");
        balance(412, 60, 1);

        server.matched = true;
        JSONObject matched = Rm64PkAdmission.poll(access(server, USER));
        check(state(matched).equals("matched") && matched.getJSONObject("match").similar(server.match())
            && matched.getBoolean("launchable"), "raw match handoff");
        fails("pk_match_identity", () -> Rm64PkAdmission.handoff(access(server, USER), id(50)));
        check(state(Rm64PkAdmission.poll(access(server, USER))).equals("matched"), "handoff can be repeated before accept");
        Rm64PkAdmission.handoff(access(server, USER), MATCH);
        check(state(Rm64PkAdmission.poll(access(server, USER))).equals("idle"), "journal cleared after handoff");
    }

    private static void cancelledBeforeDebit() throws Exception {
        Fake server = setup("cancel-early", 500, 60);
        server.dropPost = true;
        fails("lost_queue_reply", () -> Rm64PkAdmission.start(access(server, USER), 6));
        server.dropDelete = true;
        fails("lost_cancel_request", () -> Rm64PkAdmission.cancel(access(server, USER)));
        balance(500, 60, 0);
        server.dropAckReply = true;
        fails("lost_ack_reply", () -> Rm64PkAdmission.poll(access(server, USER)));
        balance(500, 60, 1);
        JSONObject cancelled = Rm64PkAdmission.poll(access(server, USER));
        check(state(cancelled).equals("cancelled") && cancelled.getBoolean("cancelRequested"), "durable cancel");
        check("voided".equals(cancelled.getString("walletStatus")), "late debit voided");
        check(server.posts.size() == 2 && server.posts.get(0).equals(server.posts.get(1)), "same admission after lost POST");
        check(server.deletes.size() == 2 && server.deletes.get(0).equals(server.deletes.get(1)), "same versioned cancel body");
        check(server.ackIds.equals(list(REFUND, DEBIT)), "refund preceded debit, acknowledged refund not resent");
        balance(500, 60, 2);
        check(state(Rm64PkAdmission.poll(access(server, USER))).equals("idle"), "cancelled admission released");

        Fake expired = setup("expired-after-post", 500, 60);
        expired.dropPost = true;
        fails("lost_queue_reply", () -> Rm64PkAdmission.start(access(expired, USER), 6));
        expired.state = "expired";
        expired.version++;
        check(state(Rm64PkAdmission.poll(access(expired, USER))).equals("expired"), "authoritative expiry after stale POST replay");
        check(expired.ackIds.equals(list(REFUND, DEBIT)), "stale POST payload cannot authorize a debit");
        balance(500, 60, 2);
    }

    private static void cancelVersionAndMatchRace() throws Exception {
        Fake server = setup("cancel-version", 500, 60);
        check(state(Rm64PkAdmission.start(access(server, USER), 6)).equals("queued"), "queued first");
        server.versionConflict = true;
        JSONObject result = Rm64PkAdmission.cancel(access(server, USER));
        check(state(result).equals("cancelled"), "cancel after refreshing version");
        JSONObject old = new JSONObject(server.deletes.get(0));
        JSONObject current = new JSONObject(server.deletes.get(1));
        check(current.getInt("stateVersion") == old.getInt("stateVersion") + 1
            && !current.getString("idempotencyKey").equals(old.getString("idempotencyKey")), "new key only for new version");
        balance(500, 60, 2);

        Fake race = setup("cancel-match", 500, 60);
        Rm64PkAdmission.start(access(race, USER), 6);
        race.matchOnDelete = true;
        result = Rm64PkAdmission.cancel(access(race, USER));
        check(state(result).equals("released") && result.getBoolean("cancelRequested") && !result.getBoolean("launchable")
            && result.getJSONObject("match").similar(race.match()), "matched cancellation transfers original match");
        check(Rm64PkRun.last.reserved && Rm64PkRun.last.released && "user_cancel".equals(Rm64PkRun.last.cancelReason),
            "matched cancellation reserves, queues the cancel, and releases");
        check(state(Rm64PkAdmission.poll(access(race, USER))).equals("idle"), "cancelled match removed from active admission");
        fails("pk_match_identity", () -> Rm64PkAdmission.claim(access(race, USER), MATCH));
        check(Rm64PkAdmission.reconcile(access(race, USER)).getInt("pending") == 1, "cancelled match remains for settlement");
        balance(412, 60, 1);
    }

    private static void diamondInsufficient() throws Exception {
        Fake yes = setup("diamond", 88, 60);
        check(state(Rm64PkAdmission.start(access(yes, USER), 7)).equals("queued"), "room 7");
        balance(88, 40, 1);
        Rm64PkAdmission.cancel(access(yes, USER));
        balance(88, 60, 2);

        Fake no = setup("poor", 500, 19);
        JSONObject failure = Rm64PkAdmission.start(access(no, USER), 7);
        check(state(failure).equals("cancelled") && "insufficient_funds".equals(failure.getString("walletStatus")),
            "remote state after insufficient ACK");
        check(no.ackIds.equals(list(DEBIT, REFUND)), "insufficient debit then server compensation");
        balance(500, 19, 1);
    }

    private static void staleAndForeignOwner() throws Exception {
        Fake server = setup("owners", 500, 60);
        Rm64Online.PlayAccess original = access(server, USER);
        server.afterQueueRead = () -> original.active = false;
        fails("owner_changed", () -> Rm64PkAdmission.start(original, 6));
        balance(500, 60, 0);
        check(server.acks.isEmpty(), "no ACK after owner invalidation");

        int before = server.calls.size();
        check(state(Rm64PkAdmission.poll(access(server, id(101)))).equals("idle"), "other account cannot recover admission");
        check(server.calls.size() == before, "different account made no request");
        server.foreignEvent = true;
        fails("pk_wallet_event_binding", () -> Rm64PkAdmission.poll(access(server, USER)));
        balance(500, 60, 0);
        server.foreignEvent = false;
        Rm64PkAdmission.poll(access(server, USER));
        server.matched = true;
        server.foreignMatch = true;
        fails("pk_match_identity", () -> Rm64PkAdmission.poll(access(server, USER)));
        server.foreignMatch = false;
        check(state(Rm64PkAdmission.poll(access(server, USER))).equals("matched"), "valid owner can resume");
        balance(412, 60, 1);
    }

    private static void freshMatchLaunchGate() throws Exception {
        Fake server = setup("fresh-match", 500, 60);
        Rm64Online.PlayAccess owner = access(server, USER);
        Rm64PkAdmission.start(owner, 6);
        server.matched = true;
        check(Rm64PkAdmission.poll(owner).getBoolean("launchable"), "production fresh unknown music is launchable");
        server.musicState = "started";
        check(!Rm64PkAdmission.poll(owner).getBoolean("launchable"), "started music cannot launch again");
        server.musicState = "unknown";
        server.eventSeq = 1;
        check(!Rm64PkAdmission.poll(owner).getBoolean("launchable"), "unknown music with a physical event cannot launch");
        server.eventSeq = 0;
        server.sealed = true;
        check(!Rm64PkAdmission.poll(owner).getBoolean("launchable"), "sealed journal cannot launch");
        server.sealed = false;
        server.requiresReview = true;
        check(!Rm64PkAdmission.poll(owner).getBoolean("launchable"), "disputed journal cannot launch");
        server.requiresReview = false;
        Rm64PkAdmission.poll(owner);
        int requests = server.calls.size();
        check(Rm64PkAdmission.claim(owner, MATCH).reserved && server.calls.size() == requests,
            "the fresh production snapshot reserves exactly once without a new admission");
        fails("pk_match_identity", () -> Rm64PkAdmission.claim(owner, MATCH));
    }

    private static void claimAndReconcile() throws Exception {
        Fake archiveFailure = setup("claim-archive-failure", 500, 60);
        Rm64PkAdmission.start(access(archiveFailure, USER), 6);
        archiveFailure.matched = true;
        Rm64PkAdmission.poll(access(archiveFailure, USER));
        Context.failNextCommit = true;
        fails("pk_admission_journal_write", () -> Rm64PkAdmission.claim(access(archiveFailure, USER), MATCH));
        check(Rm64PkRun.last.reserved && Rm64PkRun.last.released, "archive failure releases durable reservation");

        Fake server = setup("claim-reconcile", 500, 60);
        Rm64PkAdmission.start(access(server, USER), 6);
        server.matched = true;
        Rm64PkAdmission.poll(access(server, USER));

        Rm64Online.PlayAccess original = access(server, USER);
        SharedPreferences preferences = original.context.getSharedPreferences("rm64-pk-admission-v1", Context.MODE_PRIVATE);
        String key = preferences.getAll().keySet().iterator().next();
        JSONObject expired = new JSONObject(preferences.getString(key, null)).put("matchReceivedAt", 1);
        check(preferences.edit().putString(key, expired.toString()).commit(), "stale host snapshot");
        int requests = server.calls.size();
        fails("pk_match_snapshot_stale", () -> Rm64PkAdmission.claim(access(server, USER), MATCH));
        check(server.calls.size() == requests, "stale claim does no HTTP");

        Rm64PkAdmission.poll(access(server, USER));
        requests = server.calls.size();
        Rm64PkRun run = Rm64PkAdmission.claim(access(server, USER), MATCH);
        check(run.rawMatch.similar(server.match()) && run.wallet.similar(server.request.getJSONObject("wallet"))
            && run.reserved && !run.released,
            "reflection receives the exact persisted raw match and wallet");
        fails("pk_match_identity", () -> Rm64PkAdmission.claim(access(server, USER), MATCH));
        check(state(Rm64PkAdmission.cancel(access(server, USER))).equals("idle"), "admission no longer owns cancellation");
        check(server.calls.size() == requests, "claim and duplicate cancellation do no HTTP");

        JSONObject pending = Rm64PkAdmission.reconcile(access(server, USER));
        check(pending.getInt("pending") == 1 && pending.getInt("settled") == 0, "archive waits for settlement");
        server.matchDecision = "REFUND";
        server.dropAck = true;
        fails("lost_ack_request", () -> Rm64PkAdmission.reconcile(access(server, USER)));
        balance(500, 60, 2);
        JSONObject done = Rm64PkAdmission.reconcile(access(server, USER));
        check(done.getInt("pending") == 0 && done.getInt("settled") == 1, "archive retires after refund ACK");
        check(server.ackIds.equals(java.util.Arrays.asList(DEBIT, REFUND, REFUND)), "refund retry is idempotent");
        balance(500, 60, 2);
        requests = server.calls.size();
        check(Rm64PkAdmission.reconcile(access(server, USER)).getInt("pending") == 0, "settled archive is gone");
        check(server.calls.size() == requests, "no GET for settled archive");
    }

    private static void terminalDecisions() throws Exception {
        for (String decision : new String[]{"NO_PAYOUT", "WIN_REWARD"}) {
            Fake server = setup("settled-" + decision, 500, 60);
            Rm64PkAdmission.start(access(server, USER), 6);
            server.matched = true;
            Rm64PkAdmission.poll(access(server, USER));
            Rm64PkAdmission.claim(access(server, USER), MATCH);
            server.matchDecision = decision;
            server.earlySettlement = true;
            fails("pk_wallet_event_binding", () -> Rm64PkAdmission.reconcile(access(server, USER)));
            balance(412, 60, 1);
            server.earlySettlement = false;
            check(Rm64PkAdmission.reconcile(access(server, USER)).getInt("settled") == 1, "terminal " + decision);
            boolean win = decision.equals("WIN_REWARD");
            balance(win ? 562 : 412, 60, 2);
            try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
                 Cursor row = db.rawQuery("SELECT pk_points FROM wallets", null)) {
                check(row.moveToFirst() && row.getInt(0) == (win ? 8 : 3), "terminal points " + decision);
            }
        }
    }

    private static Fake setup(String name, int coins, int diamonds) throws Exception {
        File task = new File(scratch, name);
        Environment.external = new File(task, "external");
        File root = Rm64LibraryLocation.defaultRoot();
        Files.createDirectories(root.toPath());
        File privateFiles = new File(task, "private");
        Files.createDirectories(privateFiles.toPath());
        Activity context = makeContext(privateFiles);
        GlobalObject.activity = context;
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(new File(root, Rm64LibrarySchema.DATABASE), null, null)) {
            Rm64LibrarySchema.create(db);
            db.execSQL("INSERT INTO metadata VALUES(1,5,?,'android',0,'READY',1,1)", new Object[]{name});
            db.execSQL("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','host-profile')");
            db.execSQL("INSERT INTO wallets VALUES('shared',12,?,?,3,0)", new Object[]{coins, diamonds});
        }
        return new Fake(privateFiles);
    }

    private static Activity makeContext(File files) {
        Activity context = new Activity();
        context.files = files;
        context.getAssets().root = assets;
        return context;
    }

    private static Rm64Online.PlayAccess access(Fake transport, String user) {
        return new Rm64Online.PlayAccess(makeContext(transport.privateFiles), transport, SERVER, user, INSTALL);
    }

    private static final class Fake extends Rm64OnlineHttp {
        final File privateFiles;
        final List<String> calls = new ArrayList<>();
        final List<String> posts = new ArrayList<>();
        final List<String> deletes = new ArrayList<>();
        final List<String> acks = new ArrayList<>();
        final List<String> ackIds = new ArrayList<>();
        boolean itemsEnabled, falseFee, rejectPost, dropPost, dropAck, dropAckReply, dropDelete;
        boolean versionConflict, matchOnDelete, matched, foreignEvent, foreignMatch, earlySettlement;
        boolean sealed, requiresReview;
        int eventSeq;
        String musicState = "unknown";
        String matchDecision;
        Runnable afterQueueRead;
        JSONObject request;
        String state = "awaiting_debit";
        String debitAck, refundAck;
        int version = 1;

        Fake(File privateFiles) { this.privateFiles = privateFiles; }

        @Override JSONObject pkCall(String method, String path, JSONObject body, String access, Meta meta)
                throws IOException, JSONException {
            check("host_access".equals(access) && meta != null, "authenticated transport");
            calls.add(method + " " + path);
            if ("GET".equals(method) && path.equals(PK + "/rooms")) return rooms();
            if ("POST".equals(method) && path.equals(QUEUE)) {
                check(new File(privateFiles, "rm64-pk-admission-v1.properties").isFile(), "intent durable before POST");
                posts.add(body.toString());
                if (rejectPost) throw new Failure(409, "pk_pool_empty");
                if (request == null) request = body;
                else check(request.similar(body), "retry preserves frozen POST");
                if (dropPost) { dropPost = false; throw new IOException("lost_queue_reply"); }
                return queue(true);
            }
            if ("GET".equals(method) && path.equals(QUEUE + "/" + QUEUE_ID)) {
                if (afterQueueRead != null) { afterQueueRead.run(); afterQueueRead = null; }
                return matched ? match() : queue(false);
            }
            if ("GET".equals(method) && path.equals(PK + "/matches/" + MATCH + "?statisticsVersion=2"))
                return match();
            if ("DELETE".equals(method) && path.equals(QUEUE)) {
                check(body.getInt("stateVersion") == version && body.getString("queueId").equals(QUEUE_ID)
                    && body.getJSONObject("wallet").similar(request.getJSONObject("wallet")), "cancel bindings");
                deletes.add(body.toString());
                if (dropDelete) { dropDelete = false; throw new IOException("lost_cancel_request"); }
                if (versionConflict) { versionConflict = false; version++; throw new Failure(409, "match_state_conflict"); }
                if (matchOnDelete) { matched = true; throw new Failure(409, "pk_queue_matched"); }
                state = "cancelled";
                version++;
                return queue(false);
            }
            if ("POST".equals(method) && path.equals(PK + "/economy/" + body.getString("operationId") + "/ack")) {
                check(body.length() == 4 && body.getJSONObject("wallet").similar(request.getJSONObject("wallet")), "ACK scope");
                String eventId = body.getString("operationId");
                String status = body.getString("status");
                acks.add(body.toString());
                ackIds.add(eventId);
                if (dropAck) { dropAck = false; throw new IOException("lost_ack_request"); }
                if (DEBIT.equals(eventId)) {
                    check(event(false, null).getString("operationPayloadSha256").equals(
                        body.getString("operationPayloadSha256")), "ACK uses original hash");
                    debitAck = status;
                    if (state.equals("awaiting_debit")) {
                        state = "applied".equals(status) ? "queued" : "cancelled";
                        version++;
                    }
                } else {
                    check(REFUND.equals(eventId), "refund event id");
                    refundAck = status;
                }
                if (dropAckReply) { dropAckReply = false; throw new IOException("lost_ack_reply"); }
                return new JSONObject().put("eventId", eventId).put("acknowledged", true);
            }
            throw new AssertionError("unexpected HTTP " + method + " " + path);
        }

        JSONObject rooms() throws JSONException {
            JSONArray modes = new JSONArray();
            for (int room : new int[]{6, 7}) {
                modes.put(economy(room).put("nativeRoomId", room).put("modeId", mode(room))
                    .put("visible", true).put("matchingEnabled", true).put("clickAction", "native_enter")
                    .put("roleEnabled", false).put("itemsEnabled", itemsEnabled).put("stEnabled", false)
                    .put("finalLoadoutRequired", false).put("economyStatus", "confirmed")
                    .put("requiredNativeAdapterVersion", ADAPTER).put("noteMappingVersion", "original-arm-notetype-15-v1")
                    .put("supportedNoteTypes", wire.getJSONObject("queueRequest").getJSONArray("supportedNoteTypes")));
            }
            for (int room : new int[]{1, 2, 3}) {
                boolean diamond = room == 3;
                JSONObject itemRoom = new JSONObject().put("nativeRoomId", room)
                    .put("modeId", room == 1 ? "coin_88" : room == 2 ? "coin_398" : "diamond_20")
                    .put("visible", true).put("matchingEnabled", true).put("clickAction", "native_enter")
                    .put("roleEnabled", true).put("itemsEnabled", true).put("stEnabled", true)
                    .put("finalLoadoutRequired", true).put("economyStatus", "confirmed")
                    .put("requiredNativeAdapterVersion", room == 2 ? "different-legacy-adapter" : LOCAL_ADAPTER)
                    .put("localItemAdapterVersion", LOCAL_ADAPTER).put("localItemProtocol", "pk-items-local-v1")
                    .put("entryCoins", diamond ? 0 : room == 2 ? 398 : 88)
                    .put("winCoins", diamond ? 0 : room == 2 ? 700 : 150)
                    .put("winPkPoints", diamond ? 100 : room == 2 ? 20 : 5)
                    .put("noteMappingVersion", "original-arm-notetype-15-v1")
                    .put("supportedNoteTypes", wire.getJSONObject("queueRequest").getJSONArray("supportedNoteTypes"));
                if (diamond) itemRoom.put("entryDiamonds", 20).put("winDiamonds", 30);
                modes.put(itemRoom);
            }
            if (falseFee) modes.getJSONObject(0).put("entryCoins", 89);
            return new JSONObject().put("protocolVersion", 2).put("rulesVersion", RULES)
                .put("walletAuthority", "client_offline_wallet").put("modes", modes);
        }

        JSONObject queue(boolean original) throws JSONException {
            int room = request.getInt("roomId");
            String stage = original ? "awaiting_debit" : state;
            JSONArray events = new JSONArray().put(event(false, original ? null : debitAck));
            if ((state.equals("cancelled") || state.equals("expired")) && !original) events.put(event(true, refundAck));
            return new JSONObject().put("protocolVersion", 2).put("queueId", QUEUE_ID).put("state", stage)
                .put("roomId", room).put("rulesVersion", RULES).put("economyRules", economy(room))
                .put("nativeAdapterVersion", ADAPTER).put("supportedNoteTypes", request.getJSONArray("supportedNoteTypes"))
                .put("admissionAttemptId", request.getString("admissionAttemptId")).put("wallet", request.getJSONObject("wallet"))
                .put("stateVersion", original ? 1 : version).put("matchId", JSONObject.NULL).put("botFallbackAfterMs", 10000)
                .put("queuedAt", stage.equals("queued") ? "2026-12-03T10:00:01.000000Z" : JSONObject.NULL).put("walletEvents", events);
        }

        JSONObject match() throws JSONException {
            JSONObject match = new JSONObject(wire.getJSONObject("match").toString());
            match.getJSONObject("nativeOwner").put("queueId", QUEUE_ID).put("wallet", request.getJSONObject("wallet"))
                .put("loadout", JSONObject.NULL).put("eventSeq", eventSeq).put("journalSealed", sealed)
                .put("requiresReview", requiresReview).put("musicState", musicState);
            match.getJSONArray("participants").getJSONObject(1).put("userId", USER)
                .put("state", "awaiting_ready").put("startAuthorizedAt", JSONObject.NULL);
            String state = matchDecision == null || earlySettlement ? "awaiting_ready"
                : "REFUND".equals(matchDecision) ? "cancelled" : "completed";
            return match.put("matchId", MATCH).put("serverId", foreignMatch ? id(14) : SERVER)
                .put("state", state)
                .put("walletEvents", matchDecision == null ? new JSONArray() : new JSONArray().put(matchEvent()))
                .put("opaqueMatchField", "preserve on return");
        }

        JSONObject matchEvent() throws JSONException {
            JSONObject event = event(true, refundAck, true);
            if ("REFUND".equals(matchDecision)) return event;
            boolean win = "WIN_REWARD".equals(matchDecision);
            return proof(event.put("decision", matchDecision).put("reason", win ? "win" : "loss")
                .put("coinsDelta", win ? 150 : 0).put("pkPointsDelta", win ? 5 : 0), refundAck);
        }

        JSONObject event(boolean refund, String ack) throws JSONException {
            return event(refund, ack, false);
        }

        JSONObject event(boolean refund, String ack, boolean inMatch) throws JSONException {
            int room = request.getInt("roomId");
            String eventId = refund ? REFUND : DEBIT;
            String attempt = foreignEvent ? id(15) : request.getString("admissionAttemptId");
            JSONObject event = new JSONObject().put("eventId", eventId).put("instructionId", eventId)
                .put("entryId", QUEUE_ID).put("queueId", QUEUE_ID).put("admissionAttemptId", attempt)
                .put("roomId", room).put("matchId", inMatch ? MATCH : JSONObject.NULL)
                .put("participantId", inMatch ? wire.getJSONObject("match").getJSONArray("participants")
                    .getJSONObject(1).getString("participantId") : JSONObject.NULL)
                .put("reason", refund ? "pre_music_cancel" : "entry_fee").put("eventKind", refund ? "settlement" : "debit")
                .put("decision", refund ? "REFUND" : "DEBIT").put("coinsDelta", room == 7 ? 0 : (refund ? 88 : -88))
                .put("pkPointsDelta", 0).put("debitEventId", refund ? DEBIT : JSONObject.NULL)
                .put("referenceId", refund ? DEBIT : QUEUE_ID).put("rulesVersion", RULES)
                .put("createdAt", "2026-12-03T10:00:00.000000Z").put("wallet", request.getJSONObject("wallet"));
            if (room == 7) event.put("diamondsDelta", refund ? 20 : -20);
            return proof(event, ack);
        }

        private JSONObject proof(JSONObject event, String ack) throws JSONException {
            event.remove("ackStatus");
            event.remove("operationCanonicalJson");
            event.remove("operationPayloadSha256");
            String canonical = canonical(event);
            return event.put("operationCanonicalJson", canonical).put("operationPayloadSha256", Rm64LocalRun.identityHash(canonical))
                .put("ackStatus", ack == null ? JSONObject.NULL : ack);
        }
    }

    private static JSONObject economy(int room) throws JSONException {
        JSONObject economy = new JSONObject().put("rulesVersion", RULES).put("entryCoins", room == 7 ? 0 : 88)
            .put("winCoins", room == 7 ? 0 : 150).put("winPkPoints", room == 7 ? 100 : 5);
        if (room == 7) economy.put("entryDiamonds", 20).put("winDiamonds", 30);
        return economy;
    }

    private static String canonical(JSONObject object) throws JSONException {
        TreeSet<String> keys = new TreeSet<>();
        for (Iterator<String> iter = object.keys(); iter.hasNext();) keys.add(iter.next());
        List<String> fields = new ArrayList<>();
        for (String key : keys) {
            Object value = object.get(key);
            fields.add(JSONObject.quote(key) + ":" + (value instanceof JSONObject
                ? canonical((JSONObject) value) : JSONObject.valueToString(value)));
        }
        return "{" + String.join(",", fields) + "}";
    }

    private static void balance(int coins, int diamonds, int count) throws Exception {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor row = db.rawQuery("SELECT coins,diamonds,(SELECT count(*) FROM wallet_ledger) FROM wallets", null)) {
            check(row.moveToFirst() && row.getInt(0) == coins && row.getInt(1) == diamonds && row.getInt(2) == count,
                "actual SQLite wallet: " + coins + "/" + diamonds + " ledger=" + count);
        }
    }

    private static String id(int number) { return String.format("f9000000-0000-4000-8000-%012d", number); }
    private static String mode(int room) { return room == 7 ? "diamond_20_no_items" : "no_items"; }
    private static String state(JSONObject result) throws JSONException { return result.getString("state"); }

    private static List<String> list(String a, String b) {
        return java.util.Arrays.asList(a, b);
    }

    private interface Action { void run() throws Exception; }

    private static void fails(String message, Action action) throws Exception {
        try { action.run(); }
        catch (IOException error) {
            check(message.equals(error.getMessage()), "expected " + message + ", got " + error.getMessage());
            return;
        }
        throw new AssertionError("expected " + message);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
