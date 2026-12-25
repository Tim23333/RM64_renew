package com.cocos.game;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Environment;
import com.cocos.lib.GlobalObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.json.JSONArray;
import org.json.JSONObject;

public final class PkLocalItemsHost {
    private static final String SERVER = id(1);
    private static final String USER = id(2);
    private static final String INSTALL = id(3);
    private static final String MATCH = id(4);
    private static final String RUN = id(5);
    private static final String CLASSIC_RUN = "ee000000000040008000000000000005";
    private static File scratch;

    public static void main(String[] args) throws Exception {
        scratch = new File(args[0]);
        GlobalObject.activity = new Activity();
        GlobalObject.activity.getAssets().root = new File(args[1]);
        Environment.allowed = true;
        catalogAndReceipts();
        insufficientThenRetry();
        sameRunOwnership();
        cancellationKeepsSpentFees();
        concurrentPurchase();
        receiptProofAndRollback();
        classicReadOnlyAndUnavailable();
        classicAtomicPurchases();
        classicRootFence();
        existingPkReceiptBytes();
        System.out.println("PASS_PK_LOCAL_ITEMS_SQLITE 10/10");
    }

    private static void catalogAndReceipts() throws Exception {
        useRoot("catalog", 100L, 9);
        JSONObject wallet = wallet(INSTALL);
        Rm64ClassicItemStore owner = open(wallet, RUN);
        JSONObject role = new JSONObject().put("id", 1002).put("name", "fixture");
        JSONObject opened = owner.choices(role);
        JSONArray rows = opened.getJSONArray("items");
        check(rows.length() == 4, "only four proven products");
        int[][] expected = {{7, 2, 2, 10}, {5, 1, 1, 15}, {9, 6, 6, 50}, {123, 10, 123, 6}};
        for (int i = 0; i < expected.length; i++) {
            JSONObject row = rows.getJSONObject(i);
            int[] product = expected[i];
            check(row.getInt("buyId") == product[0] && row.getInt("id") == product[1]
                && row.getInt("iconId") == product[2] && row.getInt("price") == product[3]
                && row.getString("currency").equals(i == 3 ? "diamonds" : "coins")
                && !row.getBoolean("active") && row.getBoolean("enabled") && row.getInt("count") == 0,
                "display and actual currency " + i);
        }
        check(owner.finishedIds().length == 0, "empty paid set");
        role.put("name", "caller-mutated");
        opened.getJSONObject("role").put("name", "response-mutated");
        JSONObject diamond = owner.buy(123);
        status(diamond, "applied");
        check(diamond.getJSONObject("role").getString("name").equals("fixture"), "buy keeps the page role snapshot");
        walletAmounts(diamond, 100, 3);
        active(diamond, 123);
        status(owner.buy(5), "applied");
        status(owner.buy(9), "applied");
        status(owner.buy(7), "applied");
        Rm64ClassicItemStore restarted = open(wallet, RUN);
        JSONObject duplicate = restarted.buy(123);
        status(duplicate, "already_purchased");
        walletAmounts(duplicate, 25, 3);
        check(java.util.Arrays.equals(restarted.finishedIds(), new int[]{2, 1, 6, 10}), "paid set follows display order");
        for (int buy : new int[]{1, 2, 6, 10, 11, 12, 122, 124}) {
            fails("pk_local_item_unsupported", () -> restarted.buy(buy));
        }
        funds(25, 3, 4, 4);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor rowsInLedger = db.rawQuery("SELECT cost,before_coins-after_coins,before_diamonds-after_diamonds,"
                 + "reward FROM wallet_ledger WHERE kind='rm64_pk_local_item' ORDER BY cost", null)) {
            int[][] costs = {{6, 0, 6}, {10, 10, 0}, {15, 15, 0}, {50, 50, 0}};
            for (int[] cost : costs) {
                check(rowsInLedger.moveToNext() && rowsInLedger.getInt(0) == cost[0]
                    && rowsInLedger.getInt(1) == cost[1] && rowsInLedger.getInt(2) == cost[2]
                    && rowsInLedger.getLong(3) == 0, "wallet ledger actual debit");
            }
        }
    }

    private static void insufficientThenRetry() throws Exception {
        useRoot("insufficient", 9L, 5);
        Rm64ClassicItemStore owner = open(wallet(INSTALL), RUN);
        JSONObject coins = owner.buy(7);
        JSONObject diamonds = owner.buy(123);
        status(coins, "insufficient_funds");
        status(diamonds, "insufficient_funds");
        JSONObject disabled = item(coins, 7);
        check(!disabled.getBoolean("active") && !disabled.getBoolean("enabled"), "insufficient has no activation");
        check(owner.finishedIds().length == 0, "no successful purchase from a rejection");
        funds(9, 5, 0, 0);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE wallets SET coins=coins+1,diamonds=diamonds+1,revision=revision+1");
        }
        status(owner.buy(7), "applied");
        status(owner.buy(123), "applied");
        funds(0, 0, 3, 2);
    }

    private static void sameRunOwnership() throws Exception {
        File original = useRoot("owner", 100L, 6);
        JSONObject wallet = wallet(INSTALL);
        Rm64ClassicItemStore owner = open(wallet, RUN);
        fails("pk_local_items_binding_mismatch", () -> Rm64ClassicItemStore.open(
            access(id(20), INSTALL), wallet, 2, MATCH, RUN));
        fails("pk_local_items_binding_mismatch", () -> Rm64ClassicItemStore.open(
            access(USER, INSTALL), wallet, 2, id(21), RUN));
        fails("pk_local_items_binding_mismatch", () -> Rm64ClassicItemStore.open(
            access(USER, INSTALL), wallet, 3, MATCH, RUN));
        fails("pk_local_items_room_unsupported", () -> Rm64ClassicItemStore.open(
            access(USER, INSTALL), wallet, 6, MATCH, RUN));
        fails("pk_local_items_binding_mismatch", () -> open(
            new JSONObject(wallet.toString()).put("walletInstanceId", id(22)), RUN));
        fails("pk_local_items_binding_mismatch", () -> Rm64ClassicItemStore.open(
            access(USER, id(23)), wallet, 2, MATCH, RUN));
        JSONObject anotherInstallation = wallet(id(23));
        fails("pk_local_items_binding_mismatch", () -> Rm64ClassicItemStore.open(
            access(USER, id(23)), anotherInstallation, 2, MATCH, RUN));

        useRoot("replacement", 300L, 30);
        wallet(INSTALL);
        fails("pk_local_items_binding_mismatch", () -> owner.buy(7));
        fails("pk_local_items_binding_mismatch", () -> open(wallet, RUN));
        funds(300, 30, 0, 0);

        Environment.external = original;
        status(owner.buy(7), "applied");
        funds(90, 6, 1, 1);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE metadata SET library_id='new-library-same-path' WHERE id=1");
        }
        fails("pk_local_items_binding_mismatch", () -> owner.choices(null));
        fails("pk_local_items_binding_mismatch", () -> owner.finishedIds());
        fails("pk_local_items_binding_mismatch", () -> open(wallet, RUN));
        funds(90, 6, 1, 1);
    }

    private static void cancellationKeepsSpentFees() throws Exception {
        useRoot("no-refund", 100L, 6);
        JSONObject wallet = wallet(INSTALL);
        Rm64ClassicItemStore first = open(wallet, RUN);
        status(first.buy(7), "applied");
        // Discard the first active owner as on cancellation; the following run has a different server run ID.
        Rm64ClassicItemStore next = Rm64ClassicItemStore.open(access(USER, INSTALL), wallet, 2, id(30), id(31));
        check(next.finishedIds().length == 0, "purchases never transfer into another run");
        walletAmounts(next.choices(null), 90, 6);
        status(next.buy(7), "applied");
        funds(80, 6, 2, 2);
    }

    private static void concurrentPurchase() throws Exception {
        useRoot("concurrent", 100L, 6);
        JSONObject wallet = wallet(INSTALL);
        Rm64ClassicItemStore first = open(wallet, RUN);
        Rm64ClassicItemStore second = open(wallet, RUN);
        CountDownLatch go = new CountDownLatch(1);
        FutureTask<String> a = new FutureTask<>(() -> { go.await(); return first.buy(9).getString("purchaseStatus"); });
        FutureTask<String> b = new FutureTask<>(() -> { go.await(); return second.buy(9).getString("purchaseStatus"); });
        new Thread(a).start();
        new Thread(b).start();
        go.countDown();
        java.util.Set<String> outcomes = new java.util.HashSet<>(java.util.Arrays.asList(a.get(), b.get()));
        check(outcomes.contains("applied") && outcomes.contains("already_purchased"), "one debit and one replay");
        funds(50, 6, 1, 1);
    }

    private static void receiptProofAndRollback() throws Exception {
        useRoot("rollback", 100L, 6);
        JSONObject wallet = wallet(INSTALL);
        Rm64Online.PlayAccess session = access(USER, INSTALL);
        Rm64ClassicItemStore owner = Rm64ClassicItemStore.open(session, wallet, 2, MATCH, RUN);
        session.revokeAfter(3); // After both SQL writes, before commit.
        fails("owner_revoked", () -> owner.buy(7));
        funds(100, 6, 0, 0);

        Rm64ClassicItemStore valid = open(wallet, RUN);
        status(valid.buy(7), "applied");
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE wallet_ledger SET after_coins=after_coins+1");
        }
        fails("pk_local_item_receipt_conflict", () -> valid.finishedIds());
        fails("pk_local_item_receipt_conflict", () -> valid.buy(7));
        funds(90, 6, 1, 1);
    }

    private static void classicReadOnlyAndUnavailable() throws Exception {
        JSONObject role = new JSONObject().put("id", 1002);
        Environment.forbidRoot = true;
        JSONObject unavailable;
        try {
            unavailable = Rm64ClassicItemStore.unavailableChoices(role);
        } finally {
            Environment.forbidRoot = false;
        }
        check(!unavailable.has("wallet") && unavailable.getJSONObject("role").similar(role), "walletless choices");
        JSONArray disabled = unavailable.getJSONArray("items");
        int[] order = {7, 5, 9, 123};
        check(disabled.length() == order.length, "walletless catalog size");
        for (int i = 0; i < order.length; i++) {
            JSONObject row = disabled.getJSONObject(i);
            check(row.getInt("buyId") == order[i] && !row.getBoolean("enabled")
                    && !row.getBoolean("active") && row.getInt("count") == 0, "walletless row " + i);
        }

        useRoot("classic-no-wallet", null, 0);
        fails("pk_wallet_uninitialized", () -> Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-no-wallet"));
        noSettings();
        useRoot("classic-read", 100L, 6);
        File database = new File(Rm64LibraryLocation.root(), Rm64LibrarySchema.DATABASE);
        byte[] before = Files.readAllBytes(database.toPath());
        fails("classic_local_items_binding_invalid", () -> Rm64ClassicItemStore.openClassic("not-a-run", "classic-read"));
        Rm64ClassicItemStore classic = Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-read");
        JSONObject offered = classic.choices(role);
        walletAmounts(offered, 100, 6);
        for (int i = 0; i < order.length; i++) {
            JSONObject actual = offered.getJSONArray("items").getJSONObject(i);
            check(new JSONObject(actual.toString()).put("enabled", false).similar(disabled.getJSONObject(i)),
                "walletless and wallet-backed entries use one catalog");
        }
        check(classic.finishedIds().length == 0, "initial Classic loadout");
        check(Arrays.equals(before, Files.readAllBytes(database.toPath())), "opening and reading Classic never changes v5 bytes");
        noSettings();
    }

    private static void classicAtomicPurchases() throws Exception {
        useRoot("classic-atomic", 100L, 6);
        Rm64ClassicItemStore first = Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-atomic");
        Rm64ClassicItemStore second = Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-atomic");
        CountDownLatch go = new CountDownLatch(1);
        FutureTask<String> a = new FutureTask<>(() -> { go.await(); return first.buy(9).getString("purchaseStatus"); });
        FutureTask<String> b = new FutureTask<>(() -> { go.await(); return second.buy(9).getString("purchaseStatus"); });
        new Thread(a).start();
        new Thread(b).start();
        go.countDown();
        java.util.Set<String> statuses = new java.util.HashSet<>(Arrays.asList(a.get(), b.get()));
        check(statuses.contains("applied") && statuses.contains("already_purchased"), "local Classic atomic purchase and replay");
        status(first.buy(7), "applied");
        check(Arrays.equals(first.finishedIds(), new int[]{2, 6}), "ordinary loadout follows catalog order");
        funds(40, 6, 2, 2);

        Rm64Online.PlayAccess online = access(USER, INSTALL);
        Rm64ClassicItemStore onlineItems = Rm64ClassicItemStore.openClassic(RUN, "classic-atomic", online);
        online.revokeAfter(3); // Both SQL writes precede the final owner check.
        fails("owner_revoked", () -> onlineItems.buy(123));
        funds(40, 6, 2, 2);
        Rm64ClassicItemStore resumed = Rm64ClassicItemStore.openClassic(RUN, "classic-atomic", access(USER, INSTALL));
        check(resumed.finishedIds().length == 0, "ordinary online rollback leaves no paid receipt");
        status(resumed.buy(123), "applied");
        Rm64ClassicItemStore sameRun = Rm64ClassicItemStore.openClassic(RUN, "classic-atomic", access(id(25), INSTALL));
        status(sameRun.buy(123), "already_purchased");
        check(Arrays.equals(sameRun.finishedIds(), new int[]{10}), "ordinary online UUID has no account partition");
        funds(40, 0, 3, 3);
        noSettings();
    }

    private static void classicRootFence() throws Exception {
        File original = useRoot("classic-root", 90L, 6);
        Rm64ClassicItemStore first = Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-root");
        status(first.buy(5), "applied");
        useRoot("classic-replacement", 200L, 20);
        fails("classic_local_items_binding_mismatch", () -> Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-root"));
        fails("classic_local_items_binding_mismatch", () -> first.choices(null));
        fails("classic_local_items_binding_mismatch", () -> first.buy(7));
        fails("classic_local_items_binding_mismatch", first::finishedIds);
        funds(200, 20, 0, 0);
        noSettings();

        Environment.external = original;
        check(Arrays.equals(first.finishedIds(), new int[]{1}), "original root restores its paid item");
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.execSQL("UPDATE metadata SET library_id='changed-at-same-root' WHERE id=1");
        }
        fails("classic_local_items_binding_mismatch", () -> first.buy(7));
        fails("classic_local_items_binding_mismatch", () -> Rm64ClassicItemStore.openClassic(CLASSIC_RUN, "classic-root"));
        funds(75, 6, 1, 1);
        noSettings();
    }

    private static void existingPkReceiptBytes() throws Exception {
        useRoot("pk-byte-compat", 100L, 6);
        String pkScope = "rm64-pk-local-items-v1";
        String key = "e4df75b433d301f78ed1d01e3f58534e35cc89bbef4e930eb2af85dfeeb41ba9";
        String binding = "809b3a4dfd69fe3e6da2ed70bf12d7623ea95403f060e8ff9e3e578515703427";
        String walletScope = "rm64-pk-wallet-v1";
        String walletKey = "identity/ae0d54d1f908a6be621f5e0e17236b3db76322a4ad8e7ae67f9b310f40b7bc1b/" + INSTALL;
        String existingProof = "e8156df37a76601eb27040c8e7a94d66980d922149b70e62d0447ef4c7f8dd70";
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            // Fixed operation and hash for the original implementation on base 84fb71c.
            setting(db, walletScope, walletKey, id(60));
            setting(db, pkScope, key, binding);
            db.execSQL("UPDATE wallets SET coins=90,revision=1");
            db.execSQL("INSERT INTO wallet_ledger VALUES(?,'shared','rm64_pk_local_item',10,0,"
                + "12,12,100,90,6,6,3,3,1,?)", new Object[]{pkScope + "/" + key + "/7", existingProof});
        }
        JSONObject wallet = new JSONObject().put("installationId", INSTALL).put("walletInstanceId", id(60));
        Rm64ClassicItemStore pk = open(wallet, RUN);
        status(pk.buy(7), "already_purchased");
        check(Arrays.equals(pk.finishedIds(), new int[]{2}), "older PK receipt reads without rewrite");
        funds(90, 6, 1, 1);
        status(pk.buy(5), "applied");
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor row = db.rawQuery("SELECT kind,payload_hash FROM wallet_ledger WHERE operation_id=?",
                 new String[]{pkScope + "/" + key + "/5"})) {
            check(row.moveToFirst() && "rm64_pk_local_item".equals(row.getString(0))
                && "cc3996595814ad1aaef48e087314b8112b64154c470748b06765b2694c38fa13".equals(row.getString(1)),
                "new PK receipts use the exact original operation and proof");
            check(binding.equals(Rm64LibrarySettings.read(db, pkScope, key)), "original run binding bytes preserved");
        }
        Rm64ClassicItemStore classic = Rm64ClassicItemStore.openClassic(RUN, "pk-byte-compat");
        check(classic.finishedIds().length == 0, "ordinary and PK run IDs can share the wallet independently");
        status(classic.buy(7), "applied");
        status(pk.buy(7), "already_purchased");
        funds(65, 6, 3, 3);
    }

    private static void setting(SQLiteDatabase db, String scope, String key, String value) {
        db.execSQL("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared',?,?,?,'utf8')",
            new Object[]{scope, key, value.getBytes(StandardCharsets.UTF_8)});
    }

    private static void noSettings() throws Exception {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor row = db.rawQuery("SELECT count(*) FROM settings", null)) {
            check(row.moveToFirst() && row.getLong(0) == 0, "ordinary items never create settings or PK identities");
        }
    }

    private static Rm64ClassicItemStore open(JSONObject wallet, String runId) throws Exception {
        return Rm64ClassicItemStore.open(access(USER, INSTALL), wallet, 2, MATCH, runId);
    }

    private static JSONObject wallet(String install) throws Exception {
        return Rm64PkWallet.open(install).identity();
    }

    private static Rm64Online.PlayAccess access(String user, String install) {
        return new Rm64Online.PlayAccess(SERVER, user, install);
    }

    private static File useRoot(String name, Long coins, int diamonds) throws Exception {
        File external = new File(scratch, name).getCanonicalFile();
        Environment.external = external;
        File root = Rm64LibraryLocation.root();
        Files.createDirectories(root.toPath());
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(new File(root, Rm64LibrarySchema.DATABASE), null, null)) {
            Rm64LibrarySchema.create(db);
            db.execSQL("INSERT INTO metadata VALUES(1,5,?,'android',0,'READY',1,1)", new Object[]{name});
            db.execSQL("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','host-profile')");
            if (coins != null) db.execSQL("INSERT INTO wallets VALUES('shared',12,?,?,3,0)", new Object[]{coins, diamonds});
        }
        return external;
    }

    private static void funds(int coins, int diamonds, int revision, int operations) throws Exception {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false);
             Cursor row = db.rawQuery("SELECT coins,diamonds,revision,stamina,pk_points,"
                     + "(SELECT count(*) FROM wallet_ledger) FROM wallets", null)) {
            check(row.moveToFirst() && row.getInt(0) == coins && row.getInt(1) == diamonds
                && row.getInt(2) == revision && row.getInt(3) == 12 && row.getInt(4) == 3 && row.getInt(5) == operations,
                "persisted balances and ledger count " + coins + "/" + diamonds + "/" + revision + "/" + operations);
        }
    }

    private static void walletAmounts(JSONObject result, int coins, int diamonds) throws Exception {
        JSONObject wallet = result.getJSONObject("wallet");
        check(wallet.getInt("coins") == coins && wallet.getInt("diamonds") == diamonds, "reply balances");
    }

    private static void active(JSONObject result, int buyId) throws Exception {
        JSONObject row = item(result, buyId);
        check(row.getBoolean("active") && !row.getBoolean("enabled") && row.getInt("count") == 1, "active SKU");
    }

    private static JSONObject item(JSONObject result, int buyId) throws Exception {
        JSONArray items = result.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.getJSONObject(i);
            if (row.getInt("buyId") == buyId) return row;
        }
        throw new AssertionError("missing item " + buyId);
    }

    private static void status(JSONObject receipt, String expected) throws Exception {
        check(receipt.getString("purchaseStatus").equals(expected), "status " + expected);
    }

    private static String id(int number) { return String.format("ee000000-0000-4000-8000-%012d", number); }

    private interface Action { void run() throws Exception; }

    private static void fails(String message, Action action) throws Exception {
        try { action.run(); }
        catch (IOException expected) {
            check(message.equals(expected.getMessage()), "wanted " + message + ", got " + expected.getMessage());
            return;
        }
        throw new AssertionError("expected " + message);
    }

    private static void check(boolean pass, String label) {
        if (!pass) throw new AssertionError(label);
    }
}
