package com.cocos.game;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Durable admission owner. Only claim runs outside the PK worker. */
final class Rm64PkAdmission {
    private static final String STORE = "rm64-pk-admission-v1";
    private static final String PK = "/api/v2/pk";
    private static final String QUEUE = PK + "/queue";
    private static final String ADAPTER = "android-original-pvp-v2-4kez-r1";
    private static final String ITEMS_ADAPTER = "android-original-pvp-v2-local-items-v1";
    static final String ITEMS_PROTOCOL = "pk-items-local-v1";
    private static final String RULES = "original-pk-confirmed-20261103-v1";
    private static final String NOTE_MAPPING = "original-arm-notetype-15-v1";
    private static final long CLAIM_SNAPSHOT_MS = 30_000;
    // Coordinate claim with journal transitions, never with network or wallet work.
    private static final Object JOURNAL = new Object();

    private final Rm64Online.PlayAccess owner;
    private final SharedPreferences preferences;
    private final String key;

    private Rm64PkAdmission(Rm64Online.PlayAccess owner) throws IOException {
        owner.access();
        this.owner = owner;
        this.preferences = owner.context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        this.key = Rm64LocalRun.identityHash(owner.server + "\n" + owner.user + "\n" + owner.installationId);
    }

    static JSONObject start(Rm64Online.PlayAccess owner, int roomId) throws IOException, JSONException {
        if (!supportedRoom(roomId)) throw error("pk_room_unsupported");
        Rm64PkAdmission admission = new Rm64PkAdmission(owner);
        JSONObject journal = admission.read();
        if (journal != null) {
            if (roomId != number(journal.getJSONObject("queueRequest"), "roomId"))
                throw error("pk_admission_pending");
            return admission.advance(journal);
        }

        JSONArray supported = admission.verifyRoom(roomId);
        Rm64PkWallet wallet = admission.openWallet();
        JSONObject request = new JSONObject().put("roomId", roomId).put("admissionAttemptId", newId())
            .put("wallet", wallet.identity()).put("nativeAdapterVersion", adapter(roomId))
            .put("supportedNoteTypes", supported).put("idempotencyKey", newId());
        final int roleId = itemsRoom(roomId) ? Rm64ClassicLibrary.classicRoleId() : 0;
        if (roleId == 1017) throw error("pk_dream_girl_not_allowed");
        final int roleLevel = roleId == 0 ? 0 : Rm64ClassicLibrary.classicRole(roleId).getInt("level");
        request.put("previewNativeRoleId", roleId);
        journal = new JSONObject().put("queueRequest", request).put("cancelRequested", false)
            .put("roleId", roleId).put("roleLevel", roleLevel);
        admission.create(journal);
        return admission.advance(journal, wallet);
    }

    static JSONObject poll(Rm64Online.PlayAccess owner) throws IOException, JSONException {
        Rm64PkAdmission admission = new Rm64PkAdmission(owner);
        JSONObject journal = admission.read();
        return journal == null ? idle() : admission.advance(journal);
    }

    static JSONObject cancel(Rm64Online.PlayAccess owner) throws IOException, JSONException {
        Rm64PkAdmission admission = new Rm64PkAdmission(owner);
        JSONObject journal;
        synchronized (JOURNAL) {
            journal = admission.read();
            if (journal == null) return idle();
            admission.save(journal.put("cancelRequested", true));
        }
        return admission.advance(journal);
    }

    /** Claim an unopened, recently received match without making any network request. */
    static Rm64PkRun claim(Rm64Online.PlayAccess owner, String matchId) throws IOException, JSONException {
        Rm64PkAdmission admission = new Rm64PkAdmission(owner);
        synchronized (JOURNAL) {
            JSONObject journal = admission.read();
            if (journal == null || matchId == null || !matchId.equals(optionalId(journal, "matchId")))
                throw error("pk_match_identity");
            if (journal.getBoolean("cancelRequested")) throw error("pk_match_cancel_requested");
            JSONObject match = journal.getJSONObject("rawMatch");
            long age = System.currentTimeMillis() - number(journal, "matchReceivedAt");
            JSONObject participant = admission.checkMatch(journal, match, uuid(journal, "queueId"));
            if (age < 0 || age > CLAIM_SNAPSHOT_MS || !launchable(match, participant))
                throw error("pk_match_snapshot_stale");
            owner.access();
            Rm64PkRun run = new Rm64PkRun(owner, match, journal.getJSONObject("queueRequest").getJSONObject("wallet"),
                    journal.optInt("roleId"), journal.optInt("roleLevel"));
            run.reserve();
            boolean archived = false;
            try {
                admission.archive(journal, matchId);
                archived = true;
            } finally {
                if (!archived) run.released();
            }
            return run;
        }
    }

    /** After owning a matched cancellation durably, retain its admission only for wallet reconciliation. */
    static void handoff(Rm64Online.PlayAccess owner, String matchId) throws IOException, JSONException {
        Rm64PkAdmission admission = new Rm64PkAdmission(owner);
        synchronized (JOURNAL) {
            if (matchId == null) throw error("pk_match_identity");
            if (admission.preferences.getString(admission.archivedKey(matchId), null) != null) return;
            JSONObject journal = admission.read();
            if (journal == null) return;
            if (!matchId.equals(optionalId(journal, "matchId"))) throw error("pk_match_identity");
            admission.archive(journal, matchId);
        }
    }

    /** Reconcile settlements for the original wallets of matches handed to another owner. */
    static JSONObject reconcile(Rm64Online.PlayAccess owner) throws IOException, JSONException {
        Rm64PkAdmission admission = new Rm64PkAdmission(owner);
        String prefix = admission.archivedKey("");
        List<String> records = new ArrayList<>();
        for (Map.Entry<String, ?> entry : admission.preferences.getAll().entrySet()) {
            if (entry.getKey().startsWith(prefix)) records.add(entry.getKey());
        }
        if (records.isEmpty()) return new JSONObject().put("settled", 0).put("pending", 0);
        Rm64PkWallet wallet = admission.openWallet();
        JSONObject localWallet = wallet.identity();
        int settled = 0;
        Exception unconfirmed = null;
        for (String record : records) {
            try {
                JSONObject journal = admission.read(record);
                if (journal == null) continue;
                JSONObject boundWallet = journal.getJSONObject("queueRequest").getJSONObject("wallet");
                if (!uuid(localWallet, "walletInstanceId").equals(uuid(boundWallet, "walletInstanceId"))) continue;
                String matchId = uuid(journal, "matchId");
                if (!record.equals(admission.archivedKey(matchId))) throw error("pk_match_identity");
                JSONObject match = admission.call("GET", PK + "/matches/" + matchId + "?statisticsVersion=2", null);
                String queueId = uuid(journal, "queueId");
                JSONObject participant = admission.checkMatch(journal, match, queueId);
                Applied applied = admission.deliverWallet(journal, wallet, match, queueId, participant);
                if (applied.settlementConfirmed) {
                    admission.remove(record);
                    settled++;
                }
            } catch (IOException | JSONException failure) {
                if (unconfirmed == null) unconfirmed = failure;
                else unconfirmed.addSuppressed(failure);
            }
        }
        if (unconfirmed instanceof IOException) throw (IOException) unconfirmed;
        if (unconfirmed != null) throw (JSONException) unconfirmed;
        return new JSONObject().put("settled", settled).put("pending", records.size() - settled);
    }

    private JSONObject advance(JSONObject journal) throws IOException, JSONException {
        return advance(journal, openWallet());
    }

    private JSONObject advance(JSONObject journal, Rm64PkWallet wallet) throws IOException, JSONException {
        JSONObject request = journal.getJSONObject("queueRequest");
        checkWallet(request.getJSONObject("wallet"), wallet.identity());
        String queueId = optionalId(journal, "queueId");

        // Recommit before side effects so a previous SharedPreferences commit failure cannot promote memory-only state.
        save(journal);
        if (queueId == null) {
            JSONObject reply;
            try {
                reply = call("POST", QUEUE, request);
            } catch (Rm64OnlineHttp.Failure failure) {
                if (failure.status >= 400 && failure.status < 500 && rejectedBeforeQueue(failure.code))
                    clear(journal);
                throw failure;
            }
            queueId = checkQueue(journal, reply, null);
            save(journal.put("queueId", queueId));
        }

        JSONObject current = call("GET", QUEUE + "/" + queueId, null);
        if (journal.getBoolean("cancelRequested"))
            current = cancelQueue(journal, queueId, current);

        String walletStatus = null;
        // ACK can advance awaiting_debit to queued, matched or cancelled. Publish that next snapshot when available.
        for (int pass = 0; pass < 2; pass++) {
            long receivedAt = System.currentTimeMillis();
            boolean match = current.has("participants");
            JSONObject participant = match ? checkMatch(journal, current, queueId) : null;
            if (!match) checkQueue(journal, current, queueId);
            Applied applied = deliverWallet(journal, wallet, current, queueId, participant);
            if (applied.debitStatus != null) walletStatus = applied.debitStatus;
            if (!match && openQueue(current.getString("state")) && applied.acknowledged && pass == 0) {
                current = call("GET", QUEUE + "/" + queueId, null);
                continue;
            }

            String state = match ? "matched" : current.getString("state");
            JSONObject result = new JSONObject().put("state", state).put("queueId", queueId)
                .put("admissionAttemptId", request.getString("admissionAttemptId"))
                .put("roomId", number(request, "roomId")).put("cancelRequested", journal.getBoolean("cancelRequested"))
                .put("roleId", journal.optInt("roleId")).put("roleLevel", journal.optInt("roleLevel"));
            if (walletStatus != null) result.put("walletStatus", walletStatus);
            if (match) {
                String matchId = uuid(current, "matchId");
                save(journal.put("matchId", matchId).put("rawMatch", current).put("matchReceivedAt", receivedAt));
                result.put("match", current);
                boolean cancelled = journal.getBoolean("cancelRequested");
                result.put("launchable", !cancelled && launchable(current, participant));
                if (cancelled && applied.settlementConfirmed) {
                    clear(journal);
                    result.put("state", "released");
                } else if (cancelled && preStart(current, participant)) {
                    cancelMatched(journal, current, matchId);
                    result.put("state", "released");
                }
            } else {
                result.put("stateVersion", number(current, "stateVersion"));
                result.put("queuedAt", current.get("queuedAt"));
                result.put("botFallbackAfterMs", number(current, "botFallbackAfterMs"));
                if (!openQueue(state)) clear(journal);
            }
            return result;
        }
        throw new AssertionError("PK poll produced no snapshot");
    }

    private void cancelMatched(JSONObject journal, JSONObject match, String matchId)
            throws IOException, JSONException {
        synchronized (JOURNAL) {
            assertActive(journal);
            owner.access();
            Rm64PkRun run = new Rm64PkRun(owner, match, journal.getJSONObject("queueRequest").getJSONObject("wallet"),
                    journal.optInt("roleId"), journal.optInt("roleLevel"));
            run.reserve();
            try {
                owner.access();
                run.cancel("user_cancel");
                archive(journal, matchId);
            } finally {
                run.released();
            }
        }
    }

    private static boolean launchable(JSONObject match, JSONObject participant) throws IOException, JSONException {
        return "awaiting_ready".equals(match.getString("state"))
            && "awaiting_ready".equals(participant.getString("state")) && preStart(match, participant)
            && match.getJSONArray("walletEvents").length() == 0;
    }

    private static boolean preStart(JSONObject match, JSONObject participant) throws IOException, JSONException {
        JSONObject nativeOwner = match.getJSONObject("nativeOwner");
        String state = participant.getString("state");
        String music = nativeOwner.getString("musicState");
        // A newly matched owner starts unknown on the server until it records a physical event.
        return !terminalMatch(match.getString("state")) && ("awaiting_ready".equals(state) || "ready".equals(state))
            && participant.isNull("startAuthorizedAt") && number(nativeOwner, "eventSeq") == 0
            && flag(nativeOwner, "journalSealed", false) && !nativeOwner.optBoolean("requiresReview")
            && ("unknown".equals(music) || "not_started".equals(music));
    }

    private JSONObject cancelQueue(JSONObject journal, String queueId, JSONObject current)
            throws IOException, JSONException {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (current.has("participants")) return current;
            checkQueue(journal, current, queueId);
            if (!openQueue(current.getString("state"))) return current;
            long version = number(current, "stateVersion");
            JSONObject cancellation = journal.optJSONObject("cancelRequest");
            if (cancellation == null || number(cancellation, "stateVersion") != version) {
                cancellation = new JSONObject().put("queueId", queueId).put("stateVersion", version)
                    .put("wallet", journal.getJSONObject("queueRequest").getJSONObject("wallet"))
                    .put("idempotencyKey", newId());
                save(journal.put("cancelRequest", cancellation));
            }
            if (!queueId.equals(uuid(cancellation, "queueId"))) throw error("pk_queue_identity");
            checkWallet(journal.getJSONObject("queueRequest").getJSONObject("wallet"),
                cancellation.getJSONObject("wallet"));
            uuid(cancellation, "idempotencyKey");
            try {
                JSONObject cancelled = call("DELETE", QUEUE, cancellation);
                checkQueue(journal, cancelled, queueId);
                if (openQueue(cancelled.getString("state"))) throw error("pk_cancel_not_confirmed");
                return cancelled;
            } catch (Rm64OnlineHttp.Failure failure) {
                if (!"pk_queue_matched".equals(failure.code) && !"match_state_conflict".equals(failure.code))
                    throw failure;
                current = call("GET", QUEUE + "/" + queueId, null);
                if (current.has("participants")) return current;
                checkQueue(journal, current, queueId);
                if (!openQueue(current.getString("state"))) return current;
                if (attempt == 1 || version == number(current, "stateVersion")) throw failure;
            }
        }
        throw new AssertionError("PK cancellation produced no snapshot");
    }

    private Applied deliverWallet(JSONObject journal, Rm64PkWallet wallet, JSONObject reply, String queueId,
            JSONObject participant) throws IOException, JSONException {
        JSONArray events = reply.getJSONArray("walletEvents");
        if (events.length() > 2) throw error("pk_wallet_event_binding");
        JSONObject request = journal.getJSONObject("queueRequest");
        JSONObject expectedWallet = request.getJSONObject("wallet");
        String attemptId = uuid(request, "admissionAttemptId");
        String matchId = participant == null ? null : uuid(reply, "matchId");
        String participantId = participant == null ? null : uuid(participant, "participantId");
        long room = number(request, "roomId");
        List<JSONObject> ordered = new ArrayList<>();
        JSONObject debit = null;
        JSONObject settlement = null;
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            checkWallet(expectedWallet, event.getJSONObject("wallet"));
            if (!queueId.equals(uuid(event, "entryId")) || !queueId.equals(uuid(event, "queueId"))
                    || !attemptId.equals(uuid(event, "admissionAttemptId")) || room != number(event, "roomId")
                    || !same(matchId, optionalId(event, "matchId"))
                    || !same(participantId, optionalId(event, "participantId")))
                throw error("pk_wallet_event_binding");
            String decision = event.getString("decision");
            if ("DEBIT".equals(decision)) {
                if (debit != null || matchId != null) throw error("pk_wallet_event_binding");
                debit = event;
            } else {
                if (settlement != null || !validSettlement(reply, participant, decision))
                    throw error("pk_wallet_event_binding");
                settlement = event;
            }
        }
        if (matchId == null) {
            boolean terminal = !openQueue(reply.getString("state"));
            if (debit == null || terminal != (settlement != null)) throw error("pk_wallet_event_binding");
        }
        if (debit != null && settlement != null
                && !uuid(debit, "eventId").equals(uuid(settlement, "debitEventId")))
            throw error("pk_wallet_event_binding");
        // A terminal queue sends both events even when the debit ACK was lost.
        if (settlement != null) ordered.add(settlement);
        if (debit != null) ordered.add(debit);

        Applied applied = new Applied();
        for (JSONObject event : ordered) {
            owner.access();
            Rm64PkWallet.Receipt receipt = wallet.apply(owner.server, owner.user, event);
            owner.access();
            if (event == debit) applied.debitStatus = receipt.status;
            if (event.isNull("ackStatus")) {
                JSONObject ack = call("POST", PK + "/economy/" + receipt.eventId + "/ack", receipt.ack());
                if (!receipt.eventId.equals(uuid(ack, "eventId")) || !flag(ack, "acknowledged", true))
                    throw error("pk_wallet_ack_unconfirmed");
                applied.acknowledged = true;
            }
            if (event == settlement) applied.settlementConfirmed = true;
        }
        return applied;
    }

    private static boolean validSettlement(JSONObject match, JSONObject participant, String decision)
            throws JSONException {
        boolean refund = "REFUND".equals(decision);
        if (participant == null) return refund;
        if (terminalMatch(match.getString("state")))
            return refund || "NO_PAYOUT".equals(decision) || "WIN_REWARD".equals(decision);
        // The server can refund this participant before the other side reaches a terminal state.
        String state = participant.getString("state");
        return refund && ("quit".equals(state) || "timeout".equals(state));
    }

    private static boolean terminalMatch(String state) {
        return "completed".equals(state) || "no_contest".equals(state) || "cancelled".equals(state)
            || "timeout".equals(state);
    }

    private static final class Applied {
        boolean acknowledged, settlementConfirmed;
        String debitStatus;
    }

    private String checkQueue(JSONObject journal, JSONObject reply, String expectedQueue)
            throws IOException, JSONException {
        protocol(reply);
        JSONObject request = journal.getJSONObject("queueRequest");
        checkWallet(request.getJSONObject("wallet"), reply.getJSONObject("wallet"));
        String queueId = uuid(reply, "queueId");
        String state = reply.getString("state");
        if ((expectedQueue != null && !expectedQueue.equals(queueId))
                || !journal.isNull("matchId")
                || !uuid(request, "admissionAttemptId").equals(uuid(reply, "admissionAttemptId"))
                || number(request, "roomId") != number(reply, "roomId")
                || !RULES.equals(reply.getString("rulesVersion")) || !adapter(number(request, "roomId")).equals(reply.getString("nativeAdapterVersion"))
                || !economy(reply.getJSONObject("economyRules"), number(request, "roomId"))
                || !RULES.equals(reply.getJSONObject("economyRules").getString("rulesVersion"))
                || !request.getJSONArray("supportedNoteTypes").toString().equals(
                    noteTypes(reply.getJSONArray("supportedNoteTypes")).toString())
                || number(reply, "stateVersion") < 1
                || !(openQueue(state) || "cancelled".equals(state) || "expired".equals(state)
                    || (expectedQueue == null && "matched".equals(state))))
            throw error("pk_queue_identity");
        return queueId;
    }

    private JSONObject checkMatch(JSONObject journal, JSONObject reply, String queueId) throws IOException, JSONException {
        protocol(reply);
        JSONObject request = journal.getJSONObject("queueRequest");
        JSONObject nativeOwner = reply.getJSONObject("nativeOwner");
        checkWallet(request.getJSONObject("wallet"), nativeOwner.getJSONObject("wallet"));
        JSONObject mode = reply.getJSONObject("mode");
        long room = number(request, "roomId");
        boolean items = itemsRoom(room);
        String matchId = uuid(reply, "matchId");
        String previous = optionalId(journal, "matchId");
        if (!owner.server.equals(uuid(reply, "serverId")) || (previous != null && !previous.equals(matchId))
                || !queueId.equals(uuid(nativeOwner, "queueId"))
                || !RULES.equals(reply.getString("rulesVersion")) || room != number(mode, "nativeRoomId")
                || !modeId(room).equals(reply.getString("modeId")) || !modeId(room).equals(mode.getString("modeId"))
                || !flag(mode, "roleEnabled", items) || !flag(mode, "itemsEnabled", items)
                || ((mode.has("stEnabled") || items) && !flag(mode, "stEnabled", items))
                || (items && (!flag(nativeOwner, "finalLoadoutRequired", true)
                    || !ITEMS_PROTOCOL.equals(nativeOwner.getString("itemProtocol"))))
                || (!items && nativeOwner.optBoolean("finalLoadoutRequired"))
                || !reply.getString("nativePvpId").matches("[0-9a-f]{16}"))
            throw error("pk_match_identity");
        if (!nativeOwner.isNull("loadout")) {
            JSONObject loadout = nativeOwner.getJSONObject("loadout");
            int role = journal.optInt("roleId");
            if (!(role == 0 ? "none" : "role_" + role).equals(loadout.getString("roleKey"))
                    || number(loadout, "nativeRoleId") != role || number(loadout, "roleLevel") != journal.optInt("roleLevel")
                    || !flag(loadout, "roleEnabled", items) || !flag(loadout, "itemsEnabled", items)
                    || loadout.getJSONArray("itemIds").length() != 0)
                throw error("pk_match_identity");
        }
        JSONArray players = reply.getJSONArray("participants");
        if (players.length() != 2) throw error("pk_match_identity");
        JSONObject participant = null;
        for (int i = 0; i < players.length(); i++) {
            JSONObject player = players.getJSONObject(i);
            if (!owner.user.equals(optionalId(player, "userId"))) continue;
            if (participant != null || !"human".equals(player.getString("participantType")))
                throw error("pk_match_identity");
            uuid(player, "runId");
            uuid(player, "participantId");
            participant = player;
        }
        if (participant == null) throw error("pk_match_identity");
        return participant;
    }

    private JSONArray verifyRoom(int roomId) throws IOException, JSONException {
        JSONObject rooms = call("GET", PK + "/rooms", null);
        protocol(rooms);
        if (!RULES.equals(rooms.getString("rulesVersion"))
                || !"client_offline_wallet".equals(rooms.getString("walletAuthority")))
            throw error("pk_room_unsupported");
        JSONArray modes = rooms.getJSONArray("modes");
        JSONObject selected = null;
        for (int i = 0; i < modes.length(); i++) {
            JSONObject room = modes.getJSONObject(i);
            if (number(room, "nativeRoomId") != roomId) continue;
            if (selected != null) throw error("pk_room_unsupported");
            selected = room;
        }
        boolean items = itemsRoom(roomId);
        if (selected == null || !modeId(roomId).equals(selected.getString("modeId"))
                || !flag(selected, "visible", true) || !flag(selected, "matchingEnabled", true)
                || !flag(selected, "roleEnabled", items) || !flag(selected, "itemsEnabled", items)
                || !flag(selected, "stEnabled", items) || !flag(selected, "finalLoadoutRequired", items)
                || !"native_enter".equals(selected.getString("clickAction"))
                || !"confirmed".equals(selected.getString("economyStatus"))
                || (items && (!ITEMS_ADAPTER.equals(selected.getString("localItemAdapterVersion"))
                    || !ITEMS_PROTOCOL.equals(selected.getString("localItemProtocol"))))
                || (!items && !ADAPTER.equals(selected.getString("requiredNativeAdapterVersion")))
                || !NOTE_MAPPING.equals(selected.getString("noteMappingVersion"))
                || !economy(selected, roomId))
            throw error("pk_room_unsupported");
        return noteTypes(selected.getJSONArray("supportedNoteTypes"));
    }

    private static boolean economy(JSONObject source, long room) throws IOException, JSONException {
        if (room == 3 || room == 7) return number(source, "entryCoins") == 0 && number(source, "winCoins") == 0
            && number(source, "entryDiamonds") == 20 && number(source, "winDiamonds") == 30
            && number(source, "winPkPoints") == 100;
        return number(source, "entryCoins") == (room == 2 ? 398 : 88)
            && number(source, "winCoins") == (room == 2 ? 700 : 150)
            && number(source, "winPkPoints") == (room == 2 ? 20 : 5)
            && !source.has("entryDiamonds") && !source.has("winDiamonds");
    }

    private Rm64PkWallet openWallet() throws IOException {
        owner.access();
        Rm64PkWallet wallet = Rm64PkWallet.open(owner.installationId);
        owner.access();
        return wallet;
    }

    private JSONObject call(String method, String path, JSONObject body) throws IOException, JSONException {
        String token = owner.access();
        try {
            return owner.transport.pkCall(method, path, body == null ? null : new JSONObject(body.toString()),
                token, owner.capabilities);
        } finally {
            owner.access();
        }
    }

    private JSONObject read() throws IOException, JSONException { return read(key); }

    private JSONObject read(String recordKey) throws IOException, JSONException {
        String raw = preferences.getString(recordKey, null);
        if (raw == null) return null;
        JSONObject journal = new JSONObject(raw);
        JSONObject request = journal.getJSONObject("queueRequest");
        JSONObject wallet = request.getJSONObject("wallet");
        if (!supportedRoom(number(request, "roomId"))
                || !adapter(number(request, "roomId")).equals(request.getString("nativeAdapterVersion"))
                || !owner.installationId.equals(uuid(wallet, "installationId"))
                || !(journal.opt("cancelRequested") instanceof Boolean))
            throw error("pk_admission_journal_invalid");
        uuid(wallet, "walletInstanceId");
        uuid(request, "admissionAttemptId");
        uuid(request, "idempotencyKey");
        noteTypes(request.getJSONArray("supportedNoteTypes"));
        if (optionalId(journal, "queueId") == null && optionalId(journal, "matchId") != null)
            throw error("pk_admission_journal_invalid");
        return journal;
    }

    private void create(JSONObject record) throws IOException {
        synchronized (JOURNAL) {
            if (preferences.getString(key, null) != null) throw error("pk_admission_pending");
            commit(preferences.edit().putString(key, record.toString()));
        }
    }

    private void save(JSONObject record) throws IOException, JSONException {
        synchronized (JOURNAL) {
            assertActive(record);
            commit(preferences.edit().putString(key, record.toString()));
        }
    }

    private void archive(JSONObject record, String matchId) throws IOException, JSONException {
        assertActive(record);
        commit(preferences.edit().putString(archivedKey(matchId), record.toString()).remove(key));
    }

    private void assertActive(JSONObject record) throws IOException, JSONException {
        JSONObject active = read();
        if (active == null || !uuid(record.getJSONObject("queueRequest"), "admissionAttemptId").equals(
                uuid(active.getJSONObject("queueRequest"), "admissionAttemptId")))
            throw error("pk_admission_handed_off");
    }

    private String archivedKey(String matchId) { return key + "/match/" + matchId; }

    private void clear(JSONObject record) throws IOException, JSONException {
        synchronized (JOURNAL) {
            assertActive(record);
            commit(preferences.edit().remove(key));
        }
    }

    private void remove(String recordKey) throws IOException {
        synchronized (JOURNAL) {
            commit(preferences.edit().remove(recordKey));
        }
    }

    private void commit(SharedPreferences.Editor edit) throws IOException {
        owner.access();
        if (!edit.commit()) throw error("pk_admission_journal_write");
        owner.access();
    }

    private static void protocol(JSONObject value) throws IOException, JSONException {
        if (number(value, "protocolVersion") != 2) throw error("pk_protocol_version");
    }

    private static void checkWallet(JSONObject expected, JSONObject actual) throws IOException, JSONException {
        if (!uuid(expected, "installationId").equals(uuid(actual, "installationId"))
                || !uuid(expected, "walletInstanceId").equals(uuid(actual, "walletInstanceId")))
            throw error("pk_wallet_binding_mismatch");
    }

    private static boolean rejectedBeforeQueue(String code) {
        return "pk_pool_empty".equals(code) || "pk_mode_not_open".equals(code) || "pk_room_not_found".equals(code)
            || "pk_active_match".equals(code) || "pk_adapter_not_supported".equals(code)
            || "pk_adapter_identity_mismatch".equals(code) || "pk_adapter_mode_unsupported".equals(code);
    }

    private static boolean openQueue(String state) {
        return "awaiting_debit".equals(state) || "queued".equals(state);
    }

    private static boolean itemsRoom(long room) { return room == 1 || room == 2 || room == 3; }
    private static boolean supportedRoom(long room) { return itemsRoom(room) || room == 6 || room == 7; }
    private static String adapter(long room) { return itemsRoom(room) ? ITEMS_ADAPTER : ADAPTER; }

    private static String modeId(long room) {
        if (room == 1) return "coin_88";
        if (room == 2) return "coin_398";
        if (room == 3) return "diamond_20";
        return room == 6 ? "no_items" : "diamond_20_no_items";
    }
    private static String newId() { return UUID.randomUUID().toString(); }
    private static IOException error(String code) { return new IOException(code); }
    private static JSONObject idle() throws JSONException { return new JSONObject().put("state", "idle"); }

    private static JSONArray noteTypes(JSONArray declared) throws IOException, JSONException {
        if (declared.length() == 0 || declared.length() > 15) throw error("pk_note_types");
        boolean[] allowed = new boolean[16];
        for (int i = 0; i < declared.length(); i++) {
            Object value = declared.get(i);
            if (!(value instanceof Integer)) throw error("pk_note_types");
            int note = (Integer) value;
            if (note < 1 || note > 15 || allowed[note]) throw error("pk_note_types");
            allowed[note] = true;
        }
        JSONArray types = new JSONArray();
        for (int i = 1; i <= 15; i++) if (allowed[i]) types.put(i);
        return types;
    }

    private static boolean same(String expected, String actual) {
        return expected == null ? actual == null : expected.equals(actual);
    }

    private static String optionalId(JSONObject object, String field) throws IOException, JSONException {
        return object.isNull(field) ? null : uuid(object, field);
    }

    private static String uuid(JSONObject object, String field) throws IOException, JSONException {
        Object value = object.get(field);
        if (!(value instanceof String) || !((String) value).matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw error("pk_invalid_" + field);
        return (String) value;
    }

    private static long number(JSONObject object, String field) throws IOException, JSONException {
        Object value = object.get(field);
        if (!(value instanceof Integer) && !(value instanceof Long)) throw error("pk_invalid_" + field);
        return ((Number) value).longValue();
    }

    private static boolean flag(JSONObject object, String field, boolean expected) {
        return Boolean.valueOf(expected).equals(object.opt(field));
    }
}
