package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.TreeSet;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Local PK economy. Call from the authenticated PK IO owner. */
final class Rm64PkWallet {
    private static final String PROFILE = "shared";
    private static final String NAMESPACE = "rm64-pk-wallet-v1";
    private static final String RULES = "original-pk-confirmed-20261103-v1";
    private static final String APPLIED = "applied";
    private static final String VOIDED = "voided";
    private static final String INSUFFICIENT = "insufficient_funds";
    private static final String[] STABLE_FIELDS = {
        "admissionAttemptId", "coinsDelta", "createdAt", "debitEventId", "decision", "entryId",
        "eventId", "eventKind", "instructionId", "matchId", "participantId", "pkPointsDelta",
        "queueId", "reason", "referenceId", "roomId", "rulesVersion", "wallet"
    };

    private final File root;
    private final String rootIdentity;
    private final String installationId;
    private final String walletInstanceId;
    private final String scope;

    static final class Failure extends IOException {
        final String code;

        Failure(String code) {
            super(code);
            this.code = code;
        }

        Failure(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }
    }

    final class Receipt {
        final String eventId, status, operationPayloadSha256;
        final String ledgerOperationId, ledgerPayloadSha256;

        private Receipt(Event event, String status, String ledgerOperationId, String ledgerPayloadSha256) {
            this.eventId = event.id;
            this.status = status;
            this.operationPayloadSha256 = event.hash;
            this.ledgerOperationId = ledgerOperationId;
            this.ledgerPayloadSha256 = ledgerPayloadSha256;
        }

        JSONObject ack() throws JSONException {
            return new JSONObject().put("wallet", identity()).put("status", status)
                .put("operationId", eventId).put("operationPayloadSha256", operationPayloadSha256);
        }
    }

    private Rm64PkWallet(File root, String rootIdentity, String installationId, String walletInstanceId) {
        this.root = root;
        this.rootIdentity = rootIdentity;
        this.installationId = installationId;
        this.walletInstanceId = walletInstanceId;
        this.scope = NAMESPACE + "/" + walletInstanceId;
    }

    static Rm64PkWallet open(String installationId) throws IOException {
        requireUuid(installationId);
        File root = Rm64LibraryLocation.root();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                readBalance(db);
                String rootIdentity = rootIdentity(db);
                String key = identityKey(rootIdentity, installationId);
                String walletId = Rm64LibrarySettings.read(db, NAMESPACE, key);
                if (walletId == null) {
                    walletId = UUID.randomUUID().toString();
                    insertSetting(db, NAMESPACE, key, walletId, System.currentTimeMillis());
                }
                requireUuid(walletId);
                db.setTransactionSuccessful();
                return new Rm64PkWallet(root, rootIdentity, installationId, walletId);
            } finally {
                db.endTransaction();
            }
        }
    }

    JSONObject identity() throws JSONException {
        return new JSONObject().put("installationId", installationId).put("walletInstanceId", walletInstanceId);
    }

    /**
     * serverId/userId come from the authenticated request that delivered the event.
     * ACK only the returned receipt, after this transaction has committed.
     */
    Receipt apply(String serverId, String userId, JSONObject wireEvent) throws IOException, JSONException {
        requireUuid(serverId);
        requireUuid(userId);
        Event event = new Event(wireEvent);
        if (!installationId.equals(event.installationId) || !walletInstanceId.equals(event.walletId))
            throw new Failure("pk_wallet_binding_mismatch");
        if (!root.equals(Rm64LibraryLocation.root())) throw new Failure("pk_wallet_binding_mismatch");

        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                if (!rootIdentity.equals(rootIdentity(db)) || !walletInstanceId.equals(
                        Rm64LibrarySettings.read(db, NAMESPACE, identityKey(rootIdentity, installationId))))
                    throw new Failure("pk_wallet_binding_mismatch");

                Receipt receipt = applyInTransaction(db, serverId, userId, event);
                db.setTransactionSuccessful();
                return receipt;
            } finally {
                db.endTransaction();
            }
        }
    }

    private Receipt applyInTransaction(SQLiteDatabase db, String serverId, String userId, Event event)
            throws IOException, JSONException {
        // Both aliases must keep identifying the original admission, including after a process restart.
        String ownerKey = "entry/" + event.entryId;
        String attemptKey = "attempt/" + event.attemptId;
        String debitKey = "debit/" + event.debitId;
        String owner = serverId + "/" + userId + "/" + event.attemptId + "/" + event.roomId + "/" + event.debitId;
        String storedOwner = Rm64LibrarySettings.read(db, scope, ownerKey);
        String storedEntry = Rm64LibrarySettings.read(db, scope, attemptKey);
        String debitEntry = Rm64LibrarySettings.read(db, scope, debitKey);
        if (storedOwner != null || storedEntry != null || debitEntry != null) {
            if (!owner.equals(storedOwner) || !event.entryId.equals(storedEntry) || !event.entryId.equals(debitEntry))
                throw new Failure("pk_wallet_event_conflict");
        }

        JSONObject saved = storedReceipt(db, event.id);
        if (saved != null) {
            if (storedOwner == null || !event.hash.equals(saved.getString("hash"))
                    || !event.canonical.equals(saved.getString("canonical")))
                throw new Failure("pk_wallet_event_conflict");
            return restoreReceipt(db, event, saved);
        }

        // An acknowledged server event without a local receipt needs the original database.
        if (event.ackStatus != null) throw new Failure("pk_wallet_receipt_missing");
        String settlementKey = "settlement/" + event.entryId;
        String settlementId = Rm64LibrarySettings.read(db, scope, settlementKey);
        if (!event.isDebit() && settlementId != null) throw new Failure("pk_wallet_event_conflict");

        Balance before = readBalance(db);
        String status = status(db, event, settlementId, before);
        long now = System.currentTimeMillis();
        Receipt receipt = new Receipt(event, status, null, null);
        if (!INSUFFICIENT.equals(status)) {
            Balance after = APPLIED.equals(status) ? before.plus(event) : before;
            receipt = writeLedger(db, event, status, before, after, now);
        }
        if (storedOwner == null) {
            insertSetting(db, scope, ownerKey, owner, now);
            insertSetting(db, scope, attemptKey, event.entryId, now);
            insertSetting(db, scope, debitKey, event.entryId, now);
        }
        if (!event.isDebit()) insertSetting(db, scope, settlementKey, event.id, now);
        JSONObject record = new JSONObject().put("hash", event.hash).put("canonical", event.canonical)
            .put("status", status)
            .put("ledgerOperationId", nullable(receipt.ledgerOperationId))
            .put("ledgerPayloadSha256", nullable(receipt.ledgerPayloadSha256));
        insertSetting(db, scope, "event/" + event.id, record.toString(), now);
        return receipt;
    }

    private String status(SQLiteDatabase db, Event event, String settlementId, Balance before)
            throws IOException, JSONException {
        if (event.isDebit()) {
            if (settlementId != null) {
                Receipt settlement = linkedReceipt(db, settlementId, event, Decision.REFUND);
                if (settlement == null || !VOIDED.equals(settlement.status))
                    throw new Failure("pk_wallet_event_conflict");
                return VOIDED;
            }
            return before.coins < -event.coins || before.diamonds < -event.diamonds ? INSUFFICIENT : APPLIED;
        }
        Receipt debit = linkedReceipt(db, event.debitId, event, Decision.DEBIT);
        if (debit != null && APPLIED.equals(debit.status)) return APPLIED;
        if (event.decision == Decision.REFUND) return VOIDED;
        throw new Failure("pk_wallet_debit_required");
    }

    private JSONObject storedReceipt(SQLiteDatabase db, String id) throws IOException, JSONException {
        String text = Rm64LibrarySettings.read(db, scope, "event/" + id);
        return text == null ? null : new JSONObject(text);
    }

    private Receipt linkedReceipt(SQLiteDatabase db, String id, Event event, Decision decision)
            throws IOException, JSONException {
        JSONObject saved = storedReceipt(db, id);
        if (saved == null) return null;
        String canonical = saved.getString("canonical");
        Event linked = new Event(new JSONObject(canonical).put("operationCanonicalJson", canonical)
            .put("operationPayloadSha256", saved.getString("hash")).put("ackStatus", JSONObject.NULL));
        if (!id.equals(linked.id) || decision != linked.decision || !event.entryId.equals(linked.entryId)
                || !event.attemptId.equals(linked.attemptId) || !event.debitId.equals(linked.debitId)
                || event.roomId != linked.roomId || !installationId.equals(linked.installationId)
                || !walletInstanceId.equals(linked.walletId))
            throw new Failure("pk_wallet_event_conflict");
        return restoreReceipt(db, linked, saved);
    }

    private Receipt restoreReceipt(SQLiteDatabase db, Event event, JSONObject saved) throws IOException, JSONException {
        String status = saved.getString("status");
        if (!event.acceptsStatus(status) || (event.ackStatus != null && !event.ackStatus.equals(status)))
            throw new Failure("pk_wallet_event_conflict");
        String op = optionalText(saved, "ledgerOperationId");
        String hash = optionalText(saved, "ledgerPayloadSha256");
        if (INSUFFICIENT.equals(status)) {
            if (op != null || hash != null) throw new Failure("pk_wallet_event_conflict");
        } else {
            if (!operationId(event).equals(op) || hash == null) throw new Failure("pk_wallet_receipt_missing");
            try (Cursor row = db.rawQuery("SELECT 1 FROM wallet_ledger WHERE operation_id=? AND profile_id=?"
                    + " AND kind=? AND payload_hash=?", new String[]{op, PROFILE, ledgerKind(event, status), hash})) {
                if (!row.moveToFirst()) throw new Failure("pk_wallet_receipt_missing");
            }
        }
        return new Receipt(event, status, op, hash);
    }

    private Receipt writeLedger(SQLiteDatabase db, Event event, String status, Balance before, Balance after, long now)
            throws IOException {
        String operationId = operationId(event);
        String kind = ledgerKind(event, status);
        long delta = (after.coins - before.coins) + (after.diamonds - before.diamonds);
        long cost = Math.max(0, -delta);
        long reward = Math.max(0, delta);
        String hash = Rm64LocalRun.identityHash(operationId + "\n" + event.hash + "\n" + kind + "\n"
            + before.ledgerValues() + "\n" + after.ledgerValues() + "\n" + now);
        if (delta != 0 || after.points != before.points) {
            db.execSQL("UPDATE wallets SET coins=?,diamonds=?,pk_points=?,revision=? WHERE profile_id=?",
                new Object[]{after.coins, after.diamonds, after.points, increment(before.revision), PROFILE});
        }
        db.execSQL("INSERT INTO wallet_ledger(operation_id,profile_id,kind,cost,reward,before_stamina,after_stamina,"
                + "before_coins,after_coins,before_diamonds,after_diamonds,before_pk_points,after_pk_points,created_at,"
                + "payload_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            new Object[]{operationId, PROFILE, kind, cost, reward, before.stamina, after.stamina, before.coins,
                after.coins, before.diamonds, after.diamonds, before.points, after.points, now, hash});
        return new Receipt(event, status, operationId, hash);
    }

    private String operationId(Event event) { return scope + "/" + event.id; }

    private static String ledgerKind(Event event, String status) {
        return VOIDED.equals(status) ? "rm64_pk_void" : "rm64_pk_" + event.decision.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static long increment(long revision) throws IOException {
        if (revision == Long.MAX_VALUE) throw new Failure("pk_wallet_balance_overflow");
        return revision + 1;
    }

    private static Balance readBalance(SQLiteDatabase db) throws IOException {
        try (Cursor row = db.rawQuery("SELECT stamina,coins,diamonds,pk_points,revision FROM wallets WHERE profile_id=?",
                new String[]{PROFILE})) {
            if (!row.moveToFirst()) throw new Failure("pk_wallet_uninitialized");
            for (int column = 0; column < 5; column++) {
                if (row.getType(column) != Cursor.FIELD_TYPE_INTEGER || row.getLong(column) < 0)
                    throw new Failure("pk_wallet_balance_invalid");
            }
            return new Balance(row.getLong(0), row.getLong(1), row.getLong(2), row.getLong(3), row.getLong(4));
        }
    }

    private static final class Balance {
        final long stamina, coins, diamonds, points, revision;

        Balance(long stamina, long coins, long diamonds, long points, long revision) {
            this.stamina = stamina;
            this.coins = coins;
            this.diamonds = diamonds;
            this.points = points;
            this.revision = revision;
        }

        Balance plus(Event event) throws IOException {
            try {
                return new Balance(stamina, Math.addExact(coins, event.coins), Math.addExact(diamonds, event.diamonds),
                    Math.addExact(points, event.points), revision);
            } catch (ArithmeticException overflow) {
                throw new Failure("pk_wallet_balance_overflow", overflow);
            }
        }

        String ledgerValues() {
            return stamina + "/" + coins + "/" + diamonds + "/" + points;
        }
    }

    private static String identityKey(String rootIdentity, String installationId) {
        return "identity/" + rootIdentity + "/" + installationId;
    }

    private static String rootIdentity(SQLiteDatabase db) throws IOException {
        String libraryId = Rm64LibrarySchema.libraryId(db);
        try (Cursor row = db.rawQuery("SELECT profile_uuid FROM profiles WHERE profile_id=?", new String[]{PROFILE})) {
            if (!row.moveToFirst()) throw new Failure("pk_wallet_binding_mismatch");
            return Rm64LocalRun.identityHash(libraryId.length() + ":" + libraryId + row.getString(0));
        }
    }

    private static void insertSetting(SQLiteDatabase db, String scope, String key, String value, long now) {
        db.execSQL("INSERT INTO settings(profile_id,scope,key,value,value_type,updated_at,source_owner)"
                + " VALUES(?,?,?,?,'utf8',?,?)",
            new Object[]{PROFILE, scope, key, value.getBytes(StandardCharsets.UTF_8), now, NAMESPACE});
    }

    private enum Decision { DEBIT, REFUND, WIN_REWARD, NO_PAYOUT }

    private static final class Event {
        final String id, entryId, attemptId, debitId, installationId, walletId, canonical, hash, ackStatus;
        final int roomId, coins, diamonds, points;
        final Decision decision;

        Event(JSONObject wire) throws IOException, JSONException {
            id = uuid(wire, "eventId");
            entryId = uuid(wire, "entryId");
            attemptId = uuid(wire, "admissionAttemptId");
            JSONObject wallet = wire.getJSONObject("wallet");
            installationId = uuid(wallet, "installationId");
            walletId = uuid(wallet, "walletInstanceId");
            roomId = integer(wire, "roomId");
            String choice = string(wire, "decision");
            try {
                decision = Decision.valueOf(choice);
                Instant.parse(string(wire, "createdAt"));
            } catch (IllegalArgumentException | DateTimeParseException invalid) {
                throw new Failure("pk_wallet_event_invalid", invalid);
            }
            coins = integer(wire, "coinsDelta");
            points = integer(wire, "pkPointsDelta");
            boolean hasDiamonds = wire.has("diamondsDelta");
            diamonds = hasDiamonds ? integer(wire, "diamondsDelta") : 0;

            String matchId = optionalUuid(wire, "matchId");
            String participantId = optionalUuid(wire, "participantId");
            String reference = uuid(wire, "referenceId");
            String debit = optionalUuid(wire, "debitEventId");
            debitId = isDebit() ? id : debit;
            if (!id.equals(uuid(wire, "instructionId")) || !entryId.equals(uuid(wire, "queueId"))
                    || wallet.length() != 2 || !RULES.equals(string(wire, "rulesVersion"))
                    || !validReason(string(wire, "reason"))
                    || !(isDebit() ? "debit" : "settlement").equals(string(wire, "eventKind"))
                    || (isDebit() ? debit != null || !entryId.equals(reference) || matchId != null || participantId != null
                        : debit == null || id.equals(debit) || !debit.equals(reference)
                            || (decision != Decision.REFUND && (matchId == null || participantId == null))
                            || (participantId != null && matchId == null)))
                throw new Failure("pk_wallet_event_invalid");
            validateAmounts(hasDiamonds);

            ackStatus = optionalText(wire, "ackStatus");
            if (ackStatus != null && !acceptsStatus(ackStatus))
                throw new Failure("pk_wallet_event_invalid");
            canonical = string(wire, "operationCanonicalJson");
            hash = string(wire, "operationPayloadSha256");
            JSONObject payload = new JSONObject();
            for (String field : STABLE_FIELDS) payload.put(field, wire.get(field));
            if (hasDiamonds) payload.put("diamondsDelta", wire.get("diamondsDelta"));
            if (wire.length() != payload.length() + 3 || !canonical.equals(canonical(payload))
                    || !hash.equals(Rm64LocalRun.identityHash(canonical)))
                throw new Failure("pk_wallet_event_proof_invalid");
        }

        boolean isDebit() { return decision == Decision.DEBIT; }

        boolean acceptsStatus(String status) {
            return APPLIED.equals(status) || (VOIDED.equals(status) && (isDebit() || decision == Decision.REFUND))
                || (INSUFFICIENT.equals(status) && isDebit());
        }

        private boolean validReason(String reason) {
            switch (decision) {
                case DEBIT: return reason.equals("entry_fee");
                case REFUND: return reason.equals("draw") || reason.equals("pre_music_cancel")
                    || reason.equals("resource_failure") || reason.equals("result_deadline_timeout");
                case WIN_REWARD: return reason.equals("win");
                case NO_PAYOUT: return reason.equals("loss") || reason.equals("quit_after_music")
                    || reason.equals("result_deadline_timeout");
                default: throw new AssertionError(decision);
            }
        }

        private void validateAmounts(boolean hasDiamonds) throws IOException {
            // Native v2 freezes this room economy snapshot at admission.
            int fee, prize, pointsPrize;
            boolean diamondRoom = roomId == 3 || roomId == 7;
            switch (roomId) {
                case 1: case 6: fee = 88; prize = 150; pointsPrize = 5; break;
                case 2: fee = 398; prize = 700; pointsPrize = 20; break;
                case 3: case 7: fee = 20; prize = 30; pointsPrize = 100; break;
                default: throw new Failure("pk_wallet_event_invalid");
            }
            int delta;
            switch (decision) {
                case DEBIT: delta = -fee; break;
                case REFUND: delta = fee; break;
                case WIN_REWARD: delta = prize; break;
                default: delta = 0;
            }
            if (hasDiamonds != diamondRoom || coins != (diamondRoom ? 0 : delta)
                    || diamonds != (diamondRoom ? delta : 0) || points != (decision == Decision.WIN_REWARD ? pointsPrize : 0))
                throw new Failure("pk_wallet_event_invalid");
        }
    }

    private static Object nullable(String value) { return value == null ? JSONObject.NULL : value; }

    private static String string(JSONObject object, String key) throws IOException, JSONException {
        Object value = object.get(key);
        if (!(value instanceof String)) throw new Failure("pk_wallet_event_invalid");
        return (String) value;
    }

    private static String optionalText(JSONObject object, String key) throws IOException, JSONException {
        return object.get(key) == JSONObject.NULL ? null : string(object, key);
    }

    private static String optionalUuid(JSONObject object, String key) throws IOException, JSONException {
        return object.get(key) == JSONObject.NULL ? null : uuid(object, key);
    }

    private static String uuid(JSONObject object, String key) throws IOException, JSONException {
        return requireUuid(string(object, key));
    }

    private static String requireUuid(String value) throws IOException {
        if (value == null || !value.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new Failure("pk_wallet_event_invalid");
        return value;
    }

    private static int integer(JSONObject object, String key) throws IOException, JSONException {
        Object value = object.get(key);
        if (value instanceof Integer) return (Integer) value;
        if (value instanceof Long && (long) value >= Integer.MIN_VALUE && (long) value <= Integer.MAX_VALUE)
            return ((Long) value).intValue();
        throw new Failure("pk_wallet_event_invalid");
    }

    private static String canonical(JSONObject object) throws JSONException {
        TreeSet<String> keys = new TreeSet<>();
        for (Iterator<String> it = object.keys(); it.hasNext();) keys.add(it.next());
        StringBuilder result = new StringBuilder("{");
        for (String key : keys) {
            if (result.length() > 1) result.append(',');
            Object value = object.get(key);
            result.append(JSONObject.quote(key)).append(':');
            // The validated wire strings are UUIDs, ISO UTC time and fixed protocol literals.
            if (value instanceof String) result.append(JSONObject.quote((String) value));
            else if (value instanceof JSONObject) result.append(canonical((JSONObject) value));
            else result.append(value);
        }
        return result.append('}').toString();
    }
}
