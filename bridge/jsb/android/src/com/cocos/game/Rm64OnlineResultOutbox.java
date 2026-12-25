package com.cocos.game;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.UUID;

/** B10 worker-only durable journal. No HTTP, credentials, local scores or automatic retries.
 * One process owner serializes calls; SQLite transactions also arbitrate separate connections.
 */
public final class Rm64OnlineResultOutbox implements AutoCloseable {
    public static final String DATABASE = "rm64-online-results-v1.sqlite";
    private static final String WHERE = "server_id=? AND user_id=? AND run_id=?";
    private static final String[] FIELDS = {"catalogRevision", "songId", "songVersionId", "chartId",
        "chartRevision", "keys", "difficulty", "platform", "clientVersion", "scoringProfile",
        "judgementMode", "roleKey", "nativeRoleId", "roleLevel"};
    private final SQLiteOpenHelper helper;
    private final SQLiteDatabase db;

    public static final class Fault extends IllegalStateException {
        public final String code;
        Fault(String code) { super(code); this.code = code; }
    }
    public static final class Key {
        public final String serverId, userId, runId;
        public Key(String server, String user, String run) {
            serverId = uuid(server); userId = uuid(user); runId = uuid(run);
        }
        String[] args() { return new String[]{serverId, userId, runId}; }
    }
    public static final class Owner {
        public final String serverId, userId, sessionId;
        public final long epoch;
        public Owner(String server, String user, String session, long epoch) {
            serverId = uuid(server); userId = uuid(user); sessionId = uuid(session);
            require(epoch >= 0, "invalid_epoch"); this.epoch = epoch;
        }
        void check(Key key) {
            require(serverId.equals(key.serverId) && userId.equals(key.userId), "owner_mismatch");
        }
    }
    public static final class RunIntent {
        public final Key key;
        public final String productIdentity, canonicalBody, sha256;
        /** fields are the exact selected online identity/rules, not display labels or inferred roles.
         * productIdentity is the platform's actual installed package/version/signature identity.
         */
        public RunIntent(Key key, JSONObject fields, String productIdentity) {
            this.key = key; this.productIdentity = text(productIdentity, 1024);
            require(fields.length() == FIELDS.length, "invalid_intent_fields");
            TreeMap<String, Object> values = new TreeMap<>();
            for (String name : FIELDS) values.put(name, fields.opt(name));
            for (String name : new String[]{"songId", "songVersionId", "chartId"})
                values.put(name, uuid(string(fields, name)));
            require(string(fields, "chartRevision").matches("[0-9a-f]{64}"), "invalid_chart_revision");
            integer(fields, "catalogRevision", 0, Long.MAX_VALUE);
            integer(fields, "keys", 4, 6);
            require(Arrays.asList("ez", "nm", "hd", "mx", "sp").contains(string(fields, "difficulty")), "invalid_difficulty");
            require("android".equals(string(fields, "platform")), "invalid_platform");
            text(string(fields, "clientVersion"), 64); text(string(fields, "scoringProfile"), 64);
            text(string(fields, "judgementMode"), 40); text(string(fields, "roleKey"), 40);
            integer(fields, "nativeRoleId", 0, 65535); integer(fields, "roleLevel", 0, 65535);
            values.put("serverId", key.serverId); values.put("runId", key.runId);
            canonicalBody = canonical(values); sha256 = digest(canonicalBody);
        }
    }
    public static final class Snapshot {
        public final Key key;
        public final String intentBody, intentSha256, productIdentity, body, bodySha256, state, resultId, errorCode;
        public final long revision, startedAtMs, attempts;
        public final boolean retryAllowed;
        private final String claim, session;
        private final long epoch;
        Snapshot(Key key, Cursor c) {
            this.key = key;
            intentBody = value(c, "intent"); intentSha256 = value(c, "intent_sha");
            productIdentity = value(c, "product_identity"); body = value(c, "body"); bodySha256 = value(c, "body_sha");
            state = value(c, "state"); resultId = value(c, "result_id"); errorCode = value(c, "error_code");
            revision = number(c, "revision"); startedAtMs = number(c, "started_at"); attempts = number(c, "attempts");
            retryAllowed = number(c, "retry_allowed") != 0; claim = value(c, "claim");
            session = value(c, "session_id"); epoch = number(c, "epoch");
            require(digest(intentBody).equals(intentSha256), "corrupt_intent");
            JSONObject intent = json(intentBody);
            require(key.serverId.equals(string(intent, "serverId")) && key.runId.equals(string(intent, "runId")), "corrupt_owner");
            if (!body.isEmpty()) {
                require(digest(body).equals(bodySha256), "corrupt_body");
                JSONObject frozen = json(body);
                require(body.equals(frozenBody(intentBody, startedAtMs,
                    (int) integer(frozen, "score", 0, Integer.MAX_VALUE), string(frozen, "outcome"),
                    timestamp(string(frozen, "playedAt")))), "corrupt_frozen_result");
            }
        }
    }
    interface ResultAttempt {
        Snapshot deliver(Snapshot row, boolean confirm) throws IOException, JSONException;
    }

    static Snapshot reconcile(Snapshot row, ResultAttempt attempt) throws IOException, JSONException {
        if ("unknown".equals(row.state)) row = attempt.deliver(row, true);
        if (postAvailable(row)) row = attempt.deliver(row, false);
        return row;
    }

    private static boolean postAvailable(Snapshot row) {
        return ("pending".equals(row.state) || "blocked".equals(row.state)) &&
                (row.attempts == 0 || row.retryAllowed);
    }

    static boolean manuallyRetryable(Snapshot row) {
        return "unknown".equals(row.state) || ("pending".equals(row.state) && postAvailable(row));
    }

    static JSONObject pendingSummary(Snapshot row) throws JSONException {
        JSONObject body = new JSONObject(row.body);
        return new JSONObject().put("runId", row.key.runId).put("revision", row.revision)
                .put("songId", body.getString("songId")).put("keys", body.getInt("keys"))
                .put("difficulty", body.getString("difficulty")).put("score", body.getInt("score"))
                .put("outcome", body.getString("outcome")).put("playedAt", body.getString("playedAt"))
                .put("state", row.state).put("attempts", row.attempts).put("errorCode", row.errorCode)
                .put("canRetry", manuallyRetryable(row));
    }

    /** Verified caller evidence for THIS body and its source product. No default admission.
     * The caller must derive both booleans from the actual session/product admission and
     * current server policy/role registry. Merely matching a profile string is insufficient.
     * productIdentity is the original frozen source identity; productAdmitted must reflect
     * the CURRENT authenticated installed product/session. Upgrading never rewrites the body.
     */
    public static final class Admission {
        final String bodySha256, productIdentity;
        final boolean productAdmitted, scorePolicyAllows;
        final long policyRevision;
        public Admission(String bodySha256, String productIdentity, boolean productAdmitted,
                         boolean scorePolicyAllows, long policyRevision) {
            require(bodySha256.matches("[0-9a-f]{64}") && policyRevision >= 0, "invalid_admission");
            this.bodySha256 = bodySha256; this.productIdentity = text(productIdentity, 1024);
            this.productAdmitted = productAdmitted; this.scorePolicyAllows = scorePolicyAllows;
            this.policyRevision = policyRevision;
        }
    }
    public static final class Dispatch {
        public final Key key;
        public final String method, path, body, bodySha256, claimId;
        public final long revision;
        private final Owner owner;
        Dispatch(Snapshot row, Owner owner, boolean post) {
            key = row.key; this.owner = owner; method = post ? "POST" : "GET";
            path = post ? "/api/v1/play-results" : "/api/v1/me/play-results/" + key.runId;
            body = post ? row.body : ""; bodySha256 = row.bodySha256;
            claimId = row.claim; revision = row.revision;
        }
    }

    public Rm64OnlineResultOutbox(Context context) {
        // Absolute noBackup path stays app-private and out of shared library/importer migration.
        String path = new File(context.getNoBackupFilesDir(), DATABASE).getAbsolutePath();
        helper = new SQLiteOpenHelper(context, path, null, 1, database -> {
            throw new Fault("outbox_corrupt_preserved");
        }) {
            @Override public void onConfigure(SQLiteDatabase database) { database.setForeignKeyConstraintsEnabled(true); }
            @Override public void onCreate(SQLiteDatabase database) {
                database.execSQL("CREATE TABLE runs(server_id TEXT NOT NULL,user_id TEXT NOT NULL,run_id TEXT NOT NULL,"
                    + "intent TEXT NOT NULL,intent_sha TEXT NOT NULL,product_identity TEXT NOT NULL,started_at INTEGER NOT NULL DEFAULT 0,"
                    + "body TEXT NOT NULL DEFAULT '',body_sha TEXT NOT NULL DEFAULT '',state TEXT NOT NULL DEFAULT 'armed',"
                    + "revision INTEGER NOT NULL DEFAULT 1,attempts INTEGER NOT NULL DEFAULT 0,retry_allowed INTEGER NOT NULL DEFAULT 0,"
                    + "claim TEXT NOT NULL DEFAULT '',session_id TEXT NOT NULL DEFAULT '',epoch INTEGER NOT NULL DEFAULT 0,"
                    + "result_id TEXT NOT NULL DEFAULT '',error_code TEXT NOT NULL DEFAULT '',policy_revision INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(server_id,user_id,run_id))");
            }
            @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
                throw new Fault("outbox_schema_unsupported");
            }
        };
        db = helper.getWritableDatabase();
    }

    public synchronized Snapshot read(Key key) {
        try (Cursor c = db.rawQuery("SELECT * FROM runs WHERE " + WHERE, key.args())) {
            return c.moveToFirst() ? new Snapshot(key, c) : null;
        }
    }
    /** Account-scoped cold-start queue, including blocked/conflict for truthful UI status.
     * Empty afterRunId starts the scan; use the last runId for the next page.
     */
    public synchronized List<Snapshot> pending(String serverId, String userId, String afterRunId, int limit) {
        String server = uuid(serverId), user = uuid(userId);
        String after = afterRunId.isEmpty() ? "" : uuid(afterRunId);
        require(limit >= 1 && limit <= 100, "invalid_page");
        List<Snapshot> rows = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT * FROM runs WHERE server_id=? AND user_id=? AND run_id>? "
                + "AND body<>'' AND state NOT IN ('confirmed','deleted') ORDER BY run_id LIMIT ?",
                new String[]{server, user, after, Integer.toString(limit)})) {
            while (c.moveToNext()) rows.add(new Snapshot(new Key(server, user, value(c, "run_id")), c));
        }
        return rows;
    }
    /** Arm only after real selection/media/rules are fixed; never creates a begin or score. */
    public synchronized Snapshot arm(RunIntent intent) {
        db.beginTransaction();
        try {
            Snapshot old = read(intent.key);
            if (old == null) db.execSQL("INSERT INTO runs(server_id,user_id,run_id,intent,intent_sha,product_identity) VALUES(?,?,?,?,?,?)",
                new Object[]{intent.key.serverId, intent.key.userId, intent.key.runId, intent.canonicalBody, intent.sha256, intent.productIdentity});
            else require(old.intentBody.equals(intent.canonicalBody) && old.productIdentity.equals(intent.productIdentity), "run_conflict");
            Snapshot row = read(intent.key); db.setTransactionSuccessful(); return row;
        } finally { db.endTransaction(); }
    }
    /** Actual gameplay-entered UTC only. Selection, download and countdown are not begins. */
    public synchronized Snapshot begin(Key key, String intentSha256, long actualStartedAtMs,
                                       int actualRoleId, int actualRoleLevel, String actualJudgement) {
        validTime(actualStartedAtMs);
        db.beginTransaction();
        try {
            Snapshot row = required(key); require(row.intentSha256.equals(intentSha256), "run_conflict");
            JSONObject intent = json(row.intentBody);
            require(integer(intent, "nativeRoleId", 0, 65535) == actualRoleId
                && integer(intent, "roleLevel", 0, 65535) == actualRoleLevel
                && string(intent, "judgementMode").equals(actualJudgement), "runtime_rules_changed");
            if (row.startedAtMs != 0) require(row.startedAtMs == actualStartedAtMs, "begin_conflict");
            else {
                require("armed".equals(row.state), "run_closed");
                update(key, "started_at=?,state='begun',revision=revision+1", actualStartedAtMs);
            }
            Snapshot result = required(key); db.setTransactionSuccessful(); return result;
        } finally { db.endTransaction(); }
    }
    /** Real frozen core score/outcome only, including zero/failed/quit; no rating/max-score estimates. */
    public synchronized Snapshot freeze(Key key, String intentSha256, int score, String outcome, long actualPlayedAtMs) {
        db.beginTransaction();
        try {
            Snapshot row = required(key);
            require(row.intentSha256.equals(intentSha256) && row.startedAtMs > 0, "run_not_started");
            String body = frozenBody(row.intentBody, row.startedAtMs, score, outcome, actualPlayedAtMs);
            if (!row.body.isEmpty()) require(row.body.equals(body), "result_conflict");
            else {
                require("begun".equals(row.state), "run_closed");
                update(key, "body=?,body_sha=?,state='pending',revision=revision+1", body, digest(body));
            }
            Snapshot result = required(key); db.setTransactionSuccessful(); return result;
        } finally { db.endTransaction(); }
    }
    public synchronized Snapshot cancelBeforeBegin(Key key, String intentSha256) {
        db.beginTransaction();
        try {
            Snapshot row = required(key); require(row.intentSha256.equals(intentSha256), "run_conflict");
            require(row.startedAtMs == 0 && ("armed".equals(row.state) || "cancelled".equals(row.state)), "already_began");
            if (!"cancelled".equals(row.state)) update(key, "state='cancelled',revision=revision+1");
            Snapshot result = required(key); db.setTransactionSuccessful(); return result;
        } finally { db.endTransaction(); }
    }
    public synchronized Dispatch claimPost(Key key, long expectedRevision, Owner owner, Admission admission) {
        return claim(key, expectedRevision, owner, admission, true);
    }
    public synchronized Dispatch claimConfirm(Key key, long expectedRevision, Owner owner) {
        return claim(key, expectedRevision, owner, null, false);
    }
    private Dispatch claim(Key key, long revision, Owner owner, Admission admission, boolean post) {
        owner.check(key); db.beginTransaction();
        try {
            Snapshot row = required(key); require(row.revision == revision, "stale_revision");
            require(!row.body.isEmpty() && row.resultId.isEmpty(), "result_closed");
            if (post) {
                require(postAvailable(row), "confirm_required");
                require(row.bodySha256.equals(admission.bodySha256)
                    && row.productIdentity.equals(admission.productIdentity), "admission_mismatch");
                JSONObject body = json(row.body);
                String denial = !admission.productAdmitted ? "product_not_admitted"
                    : !admission.scorePolicyAllows ? "scoring_policy_unsupported"
                    : !"android-classic-client-v1".equals(string(body, "scoringProfile"))
                        || !"native-default".equals(string(body, "judgementMode")) ? "scoring_policy_unsupported"
                    : integer(body, "nativeRoleId", 0, 65535) == 1017 || "dream_girl".equals(string(body, "roleKey")) ? "role_not_allowed" : "";
                if (!denial.isEmpty()) {
                    update(key, "state='blocked',error_code=?,revision=revision+1", denial);
                    db.setTransactionSuccessful(); throw new Fault(denial);
                }
            } else require("unknown".equals(row.state), "confirm_not_available");
            update(key, "state=?,claim=?,session_id=?,epoch=?,revision=revision+1,error_code='',retry_allowed=0"
                + (post ? ",attempts=attempts+1,policy_revision=?" : ""),
                post ? new Object[]{"submitting", UUID.randomUUID().toString(), owner.sessionId, owner.epoch, admission.policyRevision}
                     : new Object[]{"confirming", UUID.randomUUID().toString(), owner.sessionId, owner.epoch});
            Dispatch work = new Dispatch(required(key), owner, post); db.setTransactionSuccessful(); return work;
        } finally { db.endTransaction(); }
    }
    /** Call with verified same-instance/same-Bearer response, including structured error bodies.
     * Only confirm's exact 404/result_not_found permits another POST of the original body.
     */
    public synchronized Snapshot complete(Dispatch work, Owner currentOwner, int httpStatus, JSONObject payload) {
        currentOwner.check(work.key); db.beginTransaction();
        try {
            Snapshot row = owned(work, currentOwner);
            if (httpStatus == 200 && Boolean.TRUE.equals(payload.opt("accepted"))
                && payload.opt("deleted") instanceof Boolean
                && (!"POST".equals(work.method) || payload.opt("replayed") instanceof Boolean)) {
                String resultId = uuid(string(payload, "resultId"));
                require(!payload.has("serverId") || row.key.serverId.equals(uuid(string(payload, "serverId"))), "response_owner_mismatch");
                require(!payload.has("runId") || row.key.runId.equals(uuid(string(payload, "runId"))), "response_owner_mismatch");
                require(!payload.has("userId") || row.key.userId.equals(uuid(string(payload, "userId"))), "response_owner_mismatch");
                update(work.key, "state=?,result_id=?,claim='',session_id='',error_code='',revision=revision+1",
                    Boolean.TRUE.equals(payload.opt("deleted")) ? "deleted" : "confirmed", resultId);
            } else {
                // Caller supplies the structured API error code, never a code inferred from status alone.
                String code = payload.optString("code", "result_unknown");
                boolean absent = "GET".equals(work.method) && httpStatus == 404 && "result_not_found".equals(code);
                boolean conflict = httpStatus == 409 && "run_id_conflict".equals(code);
                boolean denied = "POST".equals(work.method) && httpStatus == 422 &&
                    Arrays.asList("role_not_allowed", "role_identity_mismatch", "scoring_policy_unsupported",
                        "chart_identity_mismatch", "song_identity_mismatch", "invalid_result_time", "invalid_result").contains(code);
                update(work.key, "state=?,retry_allowed=?,error_code=?,claim='',session_id='',revision=revision+1",
                    absent ? "pending" : conflict ? "conflict" : denied ? "blocked" : "unknown", absent ? 1 : 0, code);
            }
            Snapshot result = required(work.key); db.setTransactionSuccessful(); return result;
        } finally { db.endTransaction(); }
    }
    /** Includes timeout/cancel/malformed response/connection loss, even if a POST may have succeeded. */
    public synchronized Snapshot unknown(Dispatch work, Owner currentOwner, String errorCode) {
        text(errorCode, 128); db.beginTransaction();
        try {
            owned(work, currentOwner);
            update(work.key, "state='unknown',retry_allowed=0,error_code=?,claim='',session_id='',revision=revision+1", errorCode);
            Snapshot result = required(work.key); db.setTransactionSuccessful(); return result;
        } finally { db.endTransaction(); }
    }
    /** Call at account/epoch invalidation before delivering old callbacks. Frozen bytes remain. */
    public synchronized void invalidateOwner(Owner owner) {
        db.execSQL("UPDATE runs SET state='unknown',retry_allowed=0,claim='',session_id='',error_code='owner_changed',revision=revision+1 "
            + "WHERE server_id=? AND user_id=? AND session_id=? AND epoch=? AND state IN ('submitting','confirming')",
            new Object[]{owner.serverId, owner.userId, owner.sessionId, owner.epoch});
    }
    /** Process-start recovery only, once before dispatch; never call while another worker is live. */
    public synchronized void recoverInterrupted() {
        db.execSQL("UPDATE runs SET state='unknown',retry_allowed=0,claim='',session_id='',error_code='process_interrupted',revision=revision+1 "
            + "WHERE state IN ('submitting','confirming')");
    }
    private Snapshot owned(Dispatch work, Owner current) {
        Snapshot row = required(work.key); current.check(work.key);
        require(current.sessionId.equals(work.owner.sessionId) && current.epoch == work.owner.epoch
            && row.session.equals(current.sessionId) && row.epoch == current.epoch
            && row.claim.equals(work.claimId) && row.revision == work.revision
            && row.bodySha256.equals(work.bodySha256)
            && ("POST".equals(work.method) ? "submitting" : "confirming").equals(row.state), "stale_dispatch");
        return row;
    }
    private Snapshot required(Key key) {
        Snapshot row = read(key); require(row != null, "run_not_armed"); return row;
    }
    private void update(Key key, String set, Object... args) {
        Object[] all = Arrays.copyOf(args, args.length + 3);
        System.arraycopy(key.args(), 0, all, args.length, 3);
        db.execSQL("UPDATE runs SET " + set + " WHERE " + WHERE, all);
    }
    @Override public synchronized void close() { helper.close(); }

    private static String frozenBody(String intentBody, long started, int score, String outcome, long played) {
        validTime(started); validTime(played);
        require(score >= 0 && started <= played && Arrays.asList("completed", "failed", "quit").contains(outcome), "invalid_terminal");
        JSONObject intent = json(intentBody);
        TreeMap<String, Object> body = new TreeMap<>();
        for (Iterator<String> it = intent.keys(); it.hasNext();) { String name = it.next(); body.put(name, intent.opt(name)); }
        body.put("score", score); body.put("outcome", outcome); body.put("startedAt", utc(started)); body.put("playedAt", utc(played));
        return canonical(body);
    }
    private static String canonical(TreeMap<String, Object> values) {
        StringBuilder out = new StringBuilder("{");
        for (java.util.Map.Entry<String, Object> entry : values.entrySet()) {
            if (out.length() > 1) out.append(',');
            out.append(quote(entry.getKey())).append(':');
            Object value = entry.getValue(); out.append(value instanceof String ? quote((String) value) : value.toString());
        }
        return out.append('}').toString();
    }
    private static String quote(String value) { return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    private static String utc(long millis) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC")); return format.format(new Date(millis)) + "000Z";
    }
    private static long timestamp(String value) {
        try {
            require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}000Z"), "invalid_timestamp");
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC")); f.setLenient(false);
            long millis = f.parse(value.substring(0, 23)).getTime();
            require(utc(millis).equals(value), "invalid_timestamp"); return millis;
        } catch (java.text.ParseException e) { throw new Fault("invalid_timestamp"); }
    }
    private static void validTime(long value) { require(value > 0 && value <= 253402300799999L, "invalid_timestamp"); }
    private static String uuid(String value) {
        require(value != null && value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"), "invalid_uuid");
        return UUID.fromString(value).toString();
    }
    private static String text(String value, int max) {
        require(value != null && !value.isEmpty() && value.codePointCount(0, value.length()) <= max, "invalid_text");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i); require(!Character.isISOControl(c), "invalid_text");
            if (Character.isHighSurrogate(c)) require(++i < value.length() && Character.isLowSurrogate(value.charAt(i)), "invalid_text");
            else require(!Character.isLowSurrogate(c), "invalid_text");
        }
        return value;
    }
    private static JSONObject json(String value) {
        try { return new JSONObject(value); }
        catch (org.json.JSONException e) { throw new IllegalStateException("invalid_outbox_json", e); }
    }
    private static String string(JSONObject object, String key) {
        Object value = object.opt(key); require(value instanceof String, "invalid_" + key); return (String) value;
    }
    private static long integer(JSONObject object, String key, long min, long max) {
        Object value = object.opt(key);
        require(value instanceof Integer || value instanceof Long, "invalid_" + key);
        long number = ((Number) value).longValue(); require(number >= min && number <= max, "invalid_" + key); return number;
    }
    private static String digest(String body) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte b : hash) out.append(String.format(Locale.ROOT, "%02x", b & 255)); return out.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
    private static String value(Cursor c, String name) { return c.getString(c.getColumnIndexOrThrow(name)); }
    private static long number(Cursor c, String name) { return c.getLong(c.getColumnIndexOrThrow(name)); }
    private static void require(boolean condition, String code) { if (!condition) throw new Fault(code); }
}
