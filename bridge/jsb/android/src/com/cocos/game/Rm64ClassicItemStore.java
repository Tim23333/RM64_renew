package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Classic item purchases owned by one active run and its original v5 wallet. */
final class Rm64ClassicItemStore {
    private static final String PROFILE = "shared";
    private static final String PK_SCOPE = "rm64-pk-local-items-v1";
    private static final String PK_LEDGER_KIND = "rm64_pk_local_item";
    private static final String CLASSIC_SCOPE = "rm64-classic-local-items-v1";
    private static final String CLASSIC_LEDGER_KIND = "rm64_classic_local_item";
    private static final String WALLET_SCOPE = "rm64-pk-wallet-v1";
    private static final String UUID_PATTERN = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final String RECEIPT_COLUMNS = "l.operation_id,l.profile_id,l.kind,l.payload_hash,l.cost,l.reward,"
        + "l.before_stamina=l.after_stamina,l.before_coins-l.after_coins,l.before_diamonds-l.after_diamonds,"
        + "l.before_pk_points=l.after_pk_points";
    private static final String BALANCE_COLUMNS = "w.stamina,w.coins,w.diamonds,w.pk_points,w.revision";
    private static final String RUN_RECEIPTS = "l.operation_id IN (?,?,?,?)";

    private static final Product[] CATALOG = {
        new Product(7, 2, 2, 10, false, "血量回复", "血量低于20%时自动补满"),
        new Product(5, 1, 1, 15, false, "[漏击]消除", "使用后可抵消3次[漏击]判定"),
        new Product(9, 6, 6, 50, false, "抵消[很棒]", "将五个[很棒]修改为[完美]判定"),
        new Product(123, 10, 123, 6, true, "大[漏击]消除", "使用后可抵消9次[漏击]判定")
    };

    private final Rm64Online.PlayAccess owner;
    private final File root;
    private final String rootIdentity, walletId, scope, ledgerKind, runKey, runBinding;
    private JSONObject role;

    private Rm64ClassicItemStore(Rm64Online.PlayAccess owner, File root, String rootIdentity, String walletId,
            String runKey, String bindingSuffix) {
        this.owner = owner;
        this.root = root;
        this.rootIdentity = rootIdentity;
        this.walletId = walletId;
        this.scope = walletId == null ? CLASSIC_SCOPE : PK_SCOPE;
        this.ledgerKind = walletId == null ? CLASSIC_LEDGER_KIND : PK_LEDGER_KIND;
        this.runKey = runKey;
        this.runBinding = Rm64LocalRun.identityHash(scope + "\n" + rootIdentity + "\n" + bindingSuffix);
    }

    /** The active Round supplies the identities already verified against the matched native owner. */
    static Rm64ClassicItemStore open(Rm64Online.PlayAccess owner, JSONObject wallet, int roomId, String matchId, String runId)
            throws IOException, JSONException {
        if (roomId < 1 || roomId > 3) throw new IOException("pk_local_items_room_unsupported");
        requireUuid(owner.server);
        requireUuid(owner.user);
        requireUuid(matchId);
        requireUuid(runId);
        String installationId = requireUuid(owner.installationId);
        String walletId = requireUuid(wallet.getString("walletInstanceId"));
        if (wallet.length() != 2 || !installationId.equals(wallet.getString("installationId")))
            throw new IOException("pk_local_items_binding_mismatch");

        owner.access();
        File root = Rm64LibraryLocation.root();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                String rootIdentity = rootIdentity(db);
                String runKey = Rm64LocalRun.identityHash(owner.server + "\n" + runId);
                String bindingSuffix = walletId + "\n" + owner.installationId + "\n" + owner.server + "\n"
                    + owner.user + "\n" + matchId + "\n" + runId + "\n" + roomId;
                Rm64ClassicItemStore items = new Rm64ClassicItemStore(owner, root, rootIdentity, walletId, runKey, bindingSuffix);
                items.verifyWallet(db);
                balance(db);
                String existing = Rm64LibrarySettings.read(db, PK_SCOPE, runKey);
                if (existing == null) {
                    owner.access();
                    db.execSQL("INSERT INTO settings(profile_id,scope,key,value,value_type,updated_at,source_owner)"
                            + " VALUES(?,?,?,?,'utf8',?,?)",
                        new Object[]{PROFILE, PK_SCOPE, runKey, items.runBinding.getBytes(StandardCharsets.UTF_8),
                            System.currentTimeMillis(), PK_SCOPE});
                } else if (!existing.equals(items.runBinding)) {
                    throw new IOException("pk_local_items_binding_mismatch");
                }
                owner.access();
                db.setTransactionSuccessful();
                return items;
            } finally {
                db.endTransaction();
            }
        }
    }

    static Rm64ClassicItemStore openClassic(String runId, String libraryId) throws IOException, JSONException {
        return openClassic(runId, libraryId, null);
    }

    /** Binds to the Classic Round's frozen v5 library, independently of the online account. */
    static Rm64ClassicItemStore openClassic(String runId, String libraryId, Rm64Online.PlayAccess online)
            throws IOException, JSONException {
        if (runId == null || !runId.matches("[0-9a-f]{32}|" + UUID_PATTERN)
                || libraryId == null || libraryId.isEmpty()) {
            throw new IOException("classic_local_items_binding_invalid");
        }
        if (online != null) online.access();
        File root = Rm64LibraryLocation.root();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false)) {
            if (!libraryId.equals(Rm64LibrarySchema.libraryId(db)))
                throw new IOException("classic_local_items_binding_mismatch");
            Rm64ClassicItemStore items = new Rm64ClassicItemStore(online, root, rootIdentity(db, libraryId), null,
                Rm64LocalRun.identityHash(runId), runId);
            balance(db);
            items.checkOwner();
            return items;
        }
    }

    static JSONObject unavailableChoices(JSONObject role) throws JSONException {
        return entry(null, new boolean[CATALOG.length], role);
    }

    synchronized JSONObject choices(JSONObject role) throws IOException, JSONException {
        JSONObject frozenRole = role == null ? null : new JSONObject(role.toString());
        JSONObject current = read(db -> {
            Cart cart = cart(db);
            return entry(cart.balance, cart.active, frozenRole);
        });
        this.role = frozenRole;
        return current;
    }

    synchronized JSONObject buy(int buyId) throws IOException, JSONException {
        int selected = 0;
        while (selected < CATALOG.length && CATALOG[selected].buyId != buyId) selected++;
        if (selected == CATALOG.length) throw new IOException("pk_local_item_unsupported");
        final int slot = selected;
        final Product product = CATALOG[slot];
        return transaction(db -> {
            Cart cart = cart(db);
            Balance before = cart.balance;
            boolean[] active = cart.active;
            if (active[slot]) return entry(before, active, role).put("purchaseStatus", "already_purchased");
            if (!before.canAfford(product)) return entry(before, active, role).put("purchaseStatus", "insufficient_funds");

            Balance after = before.pay(product);
            checkOwner();
            db.execSQL("UPDATE wallets SET coins=?,diamonds=?,revision=? WHERE profile_id=?",
                new Object[]{after.coins, after.diamonds, after.revision, PROFILE});
            db.execSQL("INSERT INTO wallet_ledger(operation_id,profile_id,kind,cost,reward,before_stamina,after_stamina,"
                    + "before_coins,after_coins,before_diamonds,after_diamonds,before_pk_points,after_pk_points,"
                    + "created_at,payload_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                new Object[]{operation(product), PROFILE, ledgerKind, product.price, 0, before.stamina, after.stamina,
                    before.coins, after.coins, before.diamonds, after.diamonds, before.points, after.points,
                    System.currentTimeMillis(), proof(product)});
            active[slot] = true;
            return entry(after, active, role).put("purchaseStatus", "applied");
        });
    }

    /** Complement to the Round's entry gate: read the committed loadout in display order. */
    int[] finishedIds() throws IOException, JSONException {
        return read(db -> {
            boolean[] active = purchases(db);
            int[] ids = new int[CATALOG.length];
            int count = 0;
            for (int i = 0; i < CATALOG.length; i++) {
                if (active[i]) ids[count++] = CATALOG[i].thingId;
            }
            return Arrays.copyOf(ids, count);
        });
    }

    private interface Work<T> {
        T run(SQLiteDatabase db) throws IOException, JSONException;
    }

    private <T> T read(Work<T> work) throws IOException, JSONException {
        if (walletId != null) return transaction(work);
        checkRoot();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false)) {
            verifyBinding(db);
            T result = work.run(db);
            checkOwner();
            return result;
        }
    }

    private <T> T transaction(Work<T> work) throws IOException, JSONException {
        checkRoot();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, true)) {
            db.setForeignKeyConstraintsEnabled(true);
            db.beginTransaction();
            try {
                verifyBinding(db);
                T result = work.run(db);
                checkOwner();
                db.setTransactionSuccessful();
                return result;
            } finally {
                db.endTransaction();
            }
        }
    }

    private void checkOwner() throws IOException {
        if (owner != null) owner.access();
    }

    private void checkRoot() throws IOException {
        checkOwner();
        if (!root.equals(Rm64LibraryLocation.root())) throw bindingMismatch();
    }

    private void verifyBinding(SQLiteDatabase db) throws IOException {
        if (!rootIdentity.equals(rootIdentity(db))) throw bindingMismatch();
        if (walletId != null) {
            if (!runBinding.equals(Rm64LibrarySettings.read(db, PK_SCOPE, runKey))) throw bindingMismatch();
            verifyWallet(db);
        }
    }

    private IOException bindingMismatch() {
        return new IOException(walletId == null ? "classic_local_items_binding_mismatch" : "pk_local_items_binding_mismatch");
    }

    private String[] operations() {
        String[] ids = new String[CATALOG.length];
        for (int i = 0; i < CATALOG.length; i++) ids[i] = operation(CATALOG[i]);
        return ids;
    }

    private Cart cart(SQLiteDatabase db) throws IOException {
        String[] args = Arrays.copyOf(operations(), CATALOG.length + 1);
        args[CATALOG.length] = PROFILE;
        // A single statement keeps balances and item receipts on the same SQLite read snapshot.
        try (Cursor row = db.rawQuery("SELECT " + BALANCE_COLUMNS + "," + RECEIPT_COLUMNS
                + " FROM wallets w LEFT JOIN wallet_ledger l ON " + RUN_RECEIPTS + " WHERE w.profile_id=?", args)) {
            if (!row.moveToFirst()) throw new IOException("pk_wallet_uninitialized");
            Balance balance = balance(row);
            boolean[] active = new boolean[CATALOG.length];
            do {
                if (!row.isNull(5)) acceptPurchase(row, 5, active);
            } while (row.moveToNext());
            return new Cart(balance, active);
        }
    }

    private boolean[] purchases(SQLiteDatabase db) throws IOException {
        boolean[] bought = new boolean[CATALOG.length];
        try (Cursor row = db.rawQuery("SELECT " + RECEIPT_COLUMNS + " FROM wallet_ledger l WHERE " + RUN_RECEIPTS,
                operations())) {
            while (row.moveToNext()) acceptPurchase(row, 0, bought);
        }
        return bought;
    }

    private void acceptPurchase(Cursor row, int start, boolean[] active) throws IOException {
        String id = row.getString(start);
        for (int i = 0; i < CATALOG.length; i++) {
            Product product = CATALOG[i];
            if (!operation(product).equals(id)) continue;
            if (!PROFILE.equals(row.getString(start + 1)) || !ledgerKind.equals(row.getString(start + 2))
                    || !proof(product).equals(row.getString(start + 3))
                    || row.getType(start + 4) != Cursor.FIELD_TYPE_INTEGER || row.getLong(start + 4) != product.price
                    || row.getLong(start + 5) != 0 || row.getInt(start + 6) != 1 || row.getInt(start + 9) != 1
                    || row.getType(start + 7) != Cursor.FIELD_TYPE_INTEGER || row.getType(start + 8) != Cursor.FIELD_TYPE_INTEGER
                    || row.getLong(start + 7) != (product.diamond ? 0 : product.price)
                    || row.getLong(start + 8) != (product.diamond ? product.price : 0))
                throw new IOException("pk_local_item_receipt_conflict");
            active[i] = true;
            return;
        }
        throw new IOException("pk_local_item_receipt_conflict");
    }

    private String operation(Product product) {
        return scope + "/" + runKey + "/" + product.buyId;
    }

    private String proof(Product product) {
        return Rm64LocalRun.identityHash(runBinding + "\n" + product.buyId + "\n" + product.thingId + "\n"
            + product.currency() + "\n" + product.price);
    }

    private static String rootIdentity(SQLiteDatabase db) throws IOException {
        return rootIdentity(db, Rm64LibrarySchema.libraryId(db));
    }

    private static String rootIdentity(SQLiteDatabase db, String libraryId) throws IOException {
        try (Cursor row = db.rawQuery("SELECT profile_uuid FROM profiles WHERE profile_id=?", new String[]{PROFILE})) {
            if (!row.moveToFirst()) throw new IOException("pk_local_items_binding_mismatch");
            return Rm64LocalRun.identityHash(libraryId.length() + ":" + libraryId + row.getString(0));
        }
    }

    private void verifyWallet(SQLiteDatabase db) throws IOException {
        // Read the binding published by Rm64PkWallet in the same transaction as the item debit.
        String key = "identity/" + rootIdentity + "/" + owner.installationId;
        if (!walletId.equals(Rm64LibrarySettings.read(db, WALLET_SCOPE, key)))
            throw new IOException("pk_local_items_binding_mismatch");
    }

    private static String requireUuid(String value) throws IOException {
        if (value == null || !value.matches(UUID_PATTERN))
            throw new IOException("pk_local_items_binding_invalid");
        return value;
    }

    private static JSONObject entry(Balance balance, boolean[] active, JSONObject role) throws JSONException {
        JSONArray items = new JSONArray();
        for (int i = 0; i < CATALOG.length; i++) {
            Product product = CATALOG[i];
            items.put(new JSONObject().put("id", product.thingId).put("buyId", product.buyId)
                .put("iconId", product.iconId).put("name", product.name).put("description", product.description)
                .put("currency", product.currency()).put("price", product.price).put("quantity", 1)
                .put("count", active[i] ? 1 : 0).put("active", active[i])
                .put("enabled", !active[i] && balance != null && balance.canAfford(product)));
        }
        JSONObject entry = new JSONObject().put("items", items);
        if (balance != null) entry.put("wallet", new JSONObject().put("coins", balance.coins).put("diamonds", balance.diamonds));
        if (role != null) entry.put("role", new JSONObject(role.toString()));
        return entry;
    }

    private static Balance balance(SQLiteDatabase db) throws IOException {
        try (Cursor row = db.rawQuery("SELECT " + BALANCE_COLUMNS + " FROM wallets w WHERE w.profile_id=?",
                new String[]{PROFILE})) {
            if (!row.moveToFirst()) throw new IOException("pk_wallet_uninitialized");
            return balance(row);
        }
    }

    private static Balance balance(Cursor row) throws IOException {
        for (int column = 0; column < 5; column++) {
            if (row.getType(column) != Cursor.FIELD_TYPE_INTEGER || row.getLong(column) < 0)
                throw new IOException("pk_wallet_balance_invalid");
        }
        return new Balance(row.getLong(0), row.getLong(1), row.getLong(2), row.getLong(3), row.getLong(4));
    }

    private static final class Cart {
        final Balance balance;
        final boolean[] active;

        Cart(Balance balance, boolean[] active) {
            this.balance = balance;
            this.active = active;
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

        boolean canAfford(Product product) {
            return (product.diamond ? diamonds : coins) >= product.price;
        }

        Balance pay(Product product) throws IOException {
            if (revision == Long.MAX_VALUE) throw new IOException("pk_wallet_balance_overflow");
            return new Balance(stamina, coins - (product.diamond ? 0 : product.price),
                diamonds - (product.diamond ? product.price : 0), points, revision + 1);
        }
    }

    private static final class Product {
        final int buyId, thingId, iconId, price;
        final boolean diamond;
        final String name, description;

        Product(int buyId, int thingId, int iconId, int price, boolean diamond, String name, String description) {
            this.buyId = buyId;
            this.thingId = thingId;
            this.iconId = iconId;
            this.price = price;
            this.diamond = diamond;
            this.name = name;
            this.description = description;
        }

        String currency() {
            return diamond ? "diamonds" : "coins";
        }
    }
}
