package com.cocos.game;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.os.Environment;
import com.cocos.lib.GlobalObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;

public final class PkWalletHost {
    private static final String SERVER = "110c1e49-362f-411f-bdbf-b35ed625bfa2";
    private static final String USER = "ff000000-0000-4000-8000-000000000001";
    private static final String OTHER_USER = "ff000000-0000-4000-8000-000000000002";
    private static final String OTHER_SERVER = "ff000000-0000-4000-8000-000000000003";
    private static final String INSTALL = "ff000000-0000-4000-8000-000000000004";
    private static final String OTHER_INSTALL = "ff000000-0000-4000-8000-000000000005";
    private static File scratch;

    public static void main(String[] args) throws Exception {
        scratch = new File(args[0]);
        GlobalObject.activity = new Activity();
        GlobalObject.activity.getAssets().root = new File(args[1]);
        Environment.allowed = true;
        JSONObject fixture = new JSONObject(new String(Files.readAllBytes(new File(args[2]).toPath()),
            StandardCharsets.UTF_8));

        realWireAndRetry(fixture);
        refundBeforeDebit();
        diamondAndInsufficientFunds();
        rejectBadProofAndIdentity();
        noPayoutAndCommitRollback();
        concurrentDelivery();
        System.out.println("PASS_B25_PK_WALLET_SQLITE 6/6");
    }

    private static void realWireAndRetry(JSONObject fixture) throws Exception {
        useRoot("wire", "wire-library", 500L, 60);
        JSONObject event = fixture.getJSONObject("queueResponse").getJSONArray("walletEvents").getJSONObject(0);
        JSONObject wireWallet = event.getJSONObject("wallet");
        String install = wireWallet.getString("installationId");
        Rm64PkWallet.open(install);
        // Pin the fixture's exact wallet UUID so its published proof is consumed without re-encoding.
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE settings SET value=? WHERE scope='rm64-pk-wallet-v1'",
                new Object[]{wireWallet.getString("walletInstanceId").getBytes(StandardCharsets.UTF_8)});
        }
        Rm64PkWallet wallet = Rm64PkWallet.open(install);
        Rm64PkWallet.Receipt debit = wallet.apply(SERVER, USER, event);
        ack(debit, "applied");
        check(debit.ack().similar(fixture.getJSONObject("debitAckRequest")), "exact server ACK fixture");
        check(!debit.eventId.equals(debit.ledgerOperationId), "separate local operation id");
        check(!debit.operationPayloadSha256.equals(debit.ledgerPayloadSha256), "separate local receipt hash");
        balance(412, 60, 3, 1, 1);
        ledger(debit, 88, 0, 500, 412);

        Rm64PkWallet restarted = Rm64PkWallet.open(install);
        check(wallet.identity().similar(restarted.identity()), "cold open identity");
        Rm64PkWallet.Receipt replay = restarted.apply(SERVER, USER, copy(event).put("ackStatus", "applied"));
        check(debit.ack().similar(replay.ack()) && debit.ledgerOperationId.equals(replay.ledgerOperationId),
            "durable replay");
        JSONObject win = fixture.getJSONObject("resultResponse").getJSONArray("walletEvents").getJSONObject(0);
        ack(restarted.apply(SERVER, USER, win), "applied");
        ack(restarted.apply(SERVER, USER, win), "applied");
        balance(562, 60, 8, 2, 2);
    }

    private static void refundBeforeDebit() throws Exception {
        useRoot("refund", "refund-library", 500L, 60);
        Rm64PkWallet wallet = Rm64PkWallet.open(INSTALL);
        JSONObject debit = debit(wallet, 10, 6);
        JSONObject refund = refund(debit, "pre_music_cancel");
        ack(wallet.apply(SERVER, USER, refund), "voided");
        balance(500, 60, 3, 0, 1);

        Rm64PkWallet restarted = Rm64PkWallet.open(INSTALL);
        JSONObject aliasedDebit = copy(debit).put("entryId", id(999)).put("queueId", id(999))
            .put("referenceId", id(999)).put("admissionAttemptId", id(998));
        rejected("pk_wallet_event_conflict", () -> restarted.apply(SERVER, USER, sign(aliasedDebit)));
        ack(restarted.apply(SERVER, USER, debit), "voided");
        ack(restarted.apply(SERVER, USER, debit), "voided");
        ack(restarted.apply(SERVER, USER, refund), "voided");
        rejected("pk_wallet_event_conflict", () -> restarted.apply(SERVER, USER,
            sign(copy(refund).put("eventId", id(997)).put("instructionId", id(997)))));
        balance(500, 60, 3, 0, 2);

        JSONObject paid = debit(wallet, 20, 2);
        ack(wallet.apply(SERVER, USER, paid), "applied");
        balance(102, 60, 3, 1, 3);
        JSONObject paidRefund = refund(paid, "resource_failure");
        ack(wallet.apply(SERVER, USER, paidRefund), "applied");
        ack(wallet.apply(SERVER, USER, paidRefund), "applied");
        ack(wallet.apply(SERVER, USER, paid), "applied");
        balance(500, 60, 3, 2, 4);
    }

    private static void diamondAndInsufficientFunds() throws Exception {
        useRoot("diamond", "diamond-library", 500L, 19);
        Rm64PkWallet wallet = Rm64PkWallet.open(INSTALL);
        JSONObject poor = debit(wallet, 30, 7);
        Rm64PkWallet.Receipt denied = wallet.apply(SERVER, USER, poor);
        ack(denied, "insufficient_funds");
        check(denied.ledgerOperationId == null && denied.ledgerPayloadSha256 == null, "insufficient has no money ledger");
        balance(500, 19, 3, 0, 0);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE wallets SET diamonds=45,coins=coins+27,stamina=stamina+1,revision=revision+1");
        }
        Rm64PkWallet restarted = Rm64PkWallet.open(INSTALL);
        ack(restarted.apply(SERVER, USER, poor), "insufficient_funds");
        ack(restarted.apply(SERVER, USER, refund(poor, "pre_music_cancel")), "voided");
        balance(527, 45, 3, 1, 1);

        JSONObject paid = debit(restarted, 40, 3);
        ack(restarted.apply(SERVER, USER, paid), "applied");
        balance(527, 25, 3, 2, 2);
        JSONObject win = settlement(paid, "WIN_REWARD", "win", 0, 30, 100);
        ack(restarted.apply(SERVER, USER, win), "applied");
        ack(restarted.apply(SERVER, USER, win), "applied");
        balance(527, 55, 103, 3, 3);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)) {
            check(scalar(db, "SELECT stamina FROM wallets") == 13, "preserve external stamina credit");
        }
    }

    private static void rejectBadProofAndIdentity() throws Exception {
        File oldRoot = useRoot("owner", "owner-library", 500L, 60);
        Rm64PkWallet wallet = Rm64PkWallet.open(INSTALL);
        JSONObject debit = debit(wallet, 50, 6);
        JSONObject refund = refund(debit, "pre_music_cancel");
        rejected("pk_wallet_event_proof_invalid", () -> wallet.apply(SERVER, USER,
            copy(debit).put("operationPayloadSha256",
                "0000000000000000000000000000000000000000000000000000000000000000")));
        rejected("pk_wallet_event_proof_invalid", () -> wallet.apply(SERVER, USER,
            copy(refund).put("reason", "resource_failure")));
        rejected("pk_wallet_event_invalid", () -> wallet.apply(SERVER, USER, sign(copy(debit).put("coinsDelta", -87))));
        rejected("pk_wallet_event_invalid", () -> wallet.apply(SERVER, USER,
            sign(copy(debit).put("instructionId", id(999)))));
        rejected("pk_wallet_receipt_missing", () -> wallet.apply(SERVER, USER, copy(debit).put("ackStatus", "applied")));
        Rm64PkWallet otherInstall = Rm64PkWallet.open(OTHER_INSTALL);
        check(!wallet.identity().similar(otherInstall.identity()), "new installation gets distinct wallet");
        rejected("pk_wallet_binding_mismatch", () -> otherInstall.apply(SERVER, USER, debit));
        rejected("pk_wallet_binding_mismatch", () -> wallet.apply(SERVER, USER,
            sign(copy(debit).put("wallet", otherInstall.identity()))));
        balance(500, 60, 3, 0, 0);

        ack(wallet.apply(SERVER, USER, refund), "voided");
        rejected("pk_wallet_event_conflict", () -> wallet.apply(SERVER, OTHER_USER, debit));
        rejected("pk_wallet_event_conflict", () -> wallet.apply(OTHER_SERVER, USER, debit));
        rejected("pk_wallet_event_conflict", () -> wallet.apply(SERVER, USER, copy(refund).put("ackStatus", "applied")));
        rejected("pk_wallet_event_conflict", () -> wallet.apply(SERVER, USER,
            sign(copy(refund).put("reason", "resource_failure"))));

        useRoot("new-owner", "different-library", 500L, 60);
        Rm64PkWallet newRoot = Rm64PkWallet.open(INSTALL);
        rejected("pk_wallet_binding_mismatch", () -> wallet.apply(SERVER, USER, debit));
        rejected("pk_wallet_binding_mismatch", () -> newRoot.apply(SERVER, USER, debit));
        balance(500, 60, 3, 0, 0);

        Environment.external = oldRoot;
        Rm64PkWallet original = Rm64PkWallet.open(INSTALL);
        check(wallet.identity().similar(original.identity()), "reopening the original v5 root restores the wallet");
        ack(original.apply(SERVER, USER, refund), "voided");
        // Changing the library ID at the same path invalidates the captured handle and its UUID.
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE metadata SET library_id='replaced-owner-library' WHERE id=1");
        }
        Rm64PkWallet replacement = Rm64PkWallet.open(INSTALL);
        check(!wallet.identity().similar(replacement.identity()), "same path new owner has a new wallet");
        rejected("pk_wallet_binding_mismatch", () -> wallet.apply(SERVER, USER, debit));
        rejected("pk_wallet_binding_mismatch", () -> replacement.apply(SERVER, USER, debit));
        balance(500, 60, 3, 0, 1);
    }

    private static void noPayoutAndCommitRollback() throws Exception {
        useRoot("uninitialized", "empty-wallet-library", null, 0);
        rejected("pk_wallet_uninitialized", () -> Rm64PkWallet.open(INSTALL));
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)) {
            check(scalar(db, "SELECT count(*) FROM wallets") == 0, "do not manufacture balance");
            check(scalar(db, "SELECT count(*) FROM settings") == 0, "do not mint wallet UUID for an absent balance");
        }

        useRoot("rollback", "rollback-library", 500L, 60);
        Rm64PkWallet wallet = Rm64PkWallet.open(INSTALL);
        JSONObject debit = debit(wallet, 60, 6);
        JSONObject loss = settlement(debit, "NO_PAYOUT", "result_deadline_timeout", 0, null, 0);
        rejected("pk_wallet_debit_required", () -> wallet.apply(SERVER, USER, loss));
        String op = "rm64-pk-wallet-v1/" + wallet.identity().getString("walletInstanceId") + "/" + debit.getString("eventId");
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("INSERT INTO wallet_ledger VALUES(?,'shared','host_collision',0,0,12,12,500,500,"
                + "60,60,3,3,1,'host_collision')", new Object[]{op});
        }
        try {
            wallet.apply(SERVER, USER, debit);
            throw new AssertionError("duplicate SQL operation should fail");
        } catch (SQLiteException expected) {
            balance(500, 60, 3, 0, 1);
        }
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            check(scalar(db, "SELECT count(*) FROM settings") == 1, "ledger failure rolls back journal");
            db.execSQL("DELETE FROM wallet_ledger WHERE operation_id=?", new Object[]{op});
        }
        ack(wallet.apply(SERVER, USER, debit), "applied");
        ack(wallet.apply(SERVER, USER, loss), "applied");
        ack(wallet.apply(SERVER, USER, loss), "applied");
        balance(412, 60, 3, 1, 2);
    }

    private static void concurrentDelivery() throws Exception {
        useRoot("concurrent", "concurrent-library", 500L, 60);
        Rm64PkWallet left = Rm64PkWallet.open(INSTALL);
        Rm64PkWallet right = Rm64PkWallet.open(INSTALL);
        JSONObject event = debit(left, 70, 6);
        JSONObject other = copy(event);
        CountDownLatch go = new CountDownLatch(1);
        FutureTask<Rm64PkWallet.Receipt> a = new FutureTask<>(() -> { go.await(); return left.apply(SERVER, USER, event); });
        FutureTask<Rm64PkWallet.Receipt> b = new FutureTask<>(() -> { go.await(); return right.apply(SERVER, USER, other); });
        new Thread(a).start();
        new Thread(b).start();
        go.countDown();
        check(a.get().ack().similar(b.get().ack()), "concurrent duplicate returns same ack");
        balance(412, 60, 3, 1, 1);
    }

    private static File useRoot(String directory, String libraryId, Long coins, long diamonds) throws Exception {
        File external = new File(scratch, directory).getCanonicalFile();
        Environment.external = external;
        File root = Rm64LibraryLocation.root();
        Files.createDirectories(root.toPath());
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(new File(root, Rm64LibrarySchema.DATABASE), null, null)) {
            Rm64LibrarySchema.create(db);
            db.execSQL("INSERT INTO metadata VALUES(1,5,?,'android',0,'READY',1,1)", new Object[]{libraryId});
            db.execSQL("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','host-profile')");
            if (coins != null) db.execSQL("INSERT INTO wallets VALUES('shared',12,?,?,3,0)", new Object[]{coins, diamonds});
        }
        return external;
    }

    private static void ack(Rm64PkWallet.Receipt receipt, String status) throws Exception {
        JSONObject ack = receipt.ack();
        check(ack.length() == 4 && status.equals(ack.getString("status"))
            && receipt.eventId.equals(ack.getString("operationId"))
            && receipt.operationPayloadSha256.equals(ack.getString("operationPayloadSha256"))
            && ack.getJSONObject("wallet").length() == 2, "ACK binding/body " + status);
    }

    private static void balance(long coins, long diamonds, long points, long revision, long ledgerCount) throws Exception {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor row = db.rawQuery("SELECT coins,diamonds,pk_points,revision FROM wallets", null)) {
            check(row.moveToFirst() && row.getLong(0) == coins && row.getLong(1) == diamonds
                && row.getLong(2) == points && row.getLong(3) == revision, "wallet balances/revision");
            check(scalar(db, "SELECT count(*) FROM wallet_ledger") == ledgerCount, "ledger count " + ledgerCount);
        }
    }

    private static void ledger(Rm64PkWallet.Receipt receipt, int cost, int reward, int before, int after) throws Exception {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor row = db.rawQuery("SELECT cost,reward,before_coins,after_coins,payload_hash FROM wallet_ledger"
                 + " WHERE operation_id=?", new String[]{receipt.ledgerOperationId})) {
            check(row.moveToFirst() && row.getInt(0) == cost && row.getInt(1) == reward && row.getInt(2) == before
                && row.getInt(3) == after && receipt.ledgerPayloadSha256.equals(row.getString(4)), "actual SQL receipt");
        }
    }

    private static long scalar(SQLiteDatabase db, String query) {
        try (Cursor row = db.rawQuery(query, null)) {
            check(row.moveToFirst(), query);
            return row.getLong(0);
        }
    }

    private static JSONObject debit(Rm64PkWallet wallet, int base, int room) throws Exception {
        boolean diamond = room == 3 || room == 7;
        JSONObject event = new JSONObject().put("wallet", wallet.identity()).put("roomId", room)
            .put("eventId", id(base)).put("instructionId", id(base)).put("entryId", id(base + 1))
            .put("queueId", id(base + 1)).put("admissionAttemptId", id(base + 2)).put("referenceId", id(base + 1))
            .put("decision", "DEBIT").put("eventKind", "debit").put("reason", "entry_fee")
            .put("matchId", JSONObject.NULL).put("participantId", JSONObject.NULL).put("debitEventId", JSONObject.NULL)
            .put("coinsDelta", diamond ? 0 : room == 2 ? -398 : -88).put("pkPointsDelta", 0)
            .put("rulesVersion", "original-pk-confirmed-20261103-v1").put("createdAt", "2026-12-03T10:00:00.123456Z");
        if (diamond) event.put("diamondsDelta", -20);
        return sign(event);
    }

    private static JSONObject refund(JSONObject debit, String reason) throws Exception {
        Integer diamonds = debit.has("diamondsDelta") ? -debit.getInt("diamondsDelta") : null;
        return settlement(debit, "REFUND", reason, -debit.getInt("coinsDelta"), diamonds, 0);
    }

    private static JSONObject settlement(JSONObject debit, String decision, String reason, int coins, Integer diamonds,
            int points) throws Exception {
        String original = debit.getString("eventId");
        String id = id(1000 + Integer.parseInt(original.substring(24)));
        return sign(copy(debit).put("eventId", id).put("instructionId", id)
            .put("eventKind", "settlement").put("decision", decision).put("reason", reason)
            .put("coinsDelta", coins).put("diamondsDelta", diamonds).put("pkPointsDelta", points)
            .put("debitEventId", original).put("referenceId", original).put("matchId", id(901))
            .put("participantId", id(902)).put("createdAt", "2026-12-03T10:00:01.123456Z"));
    }

    private static JSONObject sign(JSONObject event) throws Exception {
        event.remove("ackStatus");
        event.remove("operationCanonicalJson");
        event.remove("operationPayloadSha256");
        String payload = sorted(event);
        return event.put("ackStatus", JSONObject.NULL).put("operationCanonicalJson", payload)
            .put("operationPayloadSha256", Rm64LocalRun.identityHash(payload));
    }

    private static String sorted(JSONObject object) throws Exception {
        Map<String, String> fields = new TreeMap<>();
        for (Iterator<String> keys = object.keys(); keys.hasNext();) {
            String key = keys.next();
            Object value = object.get(key);
            fields.put(JSONObject.quote(key), value instanceof JSONObject ? sorted((JSONObject) value) : JSONObject.valueToString(value));
        }
        StringBuilder result = new StringBuilder("{");
        for (Map.Entry<String, String> field : fields.entrySet()) {
            if (result.length() > 1) result.append(',');
            result.append(field.getKey()).append(':').append(field.getValue());
        }
        return result.append('}').toString();
    }

    private static JSONObject copy(JSONObject object) { return new JSONObject(object.toString()); }
    private static String id(int index) { return String.format("99000000-0000-4000-8000-%012d", index); }

    private interface Action { void run() throws Exception; }

    private static void rejected(String reason, Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected rejection " + reason);
        } catch (Rm64PkWallet.Failure error) {
            check(reason.equals(error.code), "wanted " + reason + " but got " + error.code);
        }
    }

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
