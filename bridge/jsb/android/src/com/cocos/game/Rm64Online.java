package com.cocos.game;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.sqlite.SQLiteException;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.util.Log;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.cocos.lib.CocosHelper;
import com.cocos.lib.JsbBridge;
import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Collections;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** B09 controller. Remembered credentials use Android Keystore and stay on the native side.
 * HTTP and verified cover materialization belong to Rm64OnlineHttp. */
public final class Rm64Online {
    private static final String TAG = "RM64Online";
    private static final String PROD = "https://www.tim321346659.cn";
    private static final String DEV = "http://127.0.0.1:18762";
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RM64-online"); t.setDaemon(true); return t;
    });
    private static final ExecutorService PK_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rm64-pk-admission");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService RESULT_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RM64-online-results"); t.setDaemon(true); return t;
    });
    private static final ThreadPoolExecutor COVER_WORKERS = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), r -> {
                Thread t = new Thread(r, "RM64-online-cover"); t.setDaemon(true); return t;
            });
    private static final int COVER_REF_LIMIT = 256;
    // Platform objects only: JS receives opaque keys, never URLs or authorization descriptors.
    private static final LinkedHashMap<String, CoverEntry> coverRefs = new LinkedHashMap<>(32, 0.75f, true);
    private static String selectedDetailCoverKey;
    private static final Map<String, Ticket> tickets = new HashMap<>();
    private static Activity activity;
    private static Rm64OnlineHttp http;
    private static Rm64OnlineHttp.Meta meta;
    private static JSONObject installed;
    private static File cacheRoot;
    private static SharedPreferences favoriteStore;
    private static File endpointFile;
    private static boolean endpointReady;
    private static String serverHost = "www.tim321346659.cn";
    private static int serverPort = 443;
    private static String installationId, origin = PROD, phase = "guest";
    private static long epoch, generation;
    private static BigInteger lastTicket = BigInteger.ZERO;
    private static Session session;
    private static Rm64OnlineAccount accountStore;
    private static final Map<String, Long> accountRevisions = new HashMap<>();
    private static final Map<String, JSONObject> storageErrors = new HashMap<>();
    private static Remembered remembered;
    private static JSONObject accountStorageError;
    private static JSONObject lastError;
    private static Ticket loginTicket;
    private static Dialog loginDialog;
    private static Rm64OnlineResultOutbox resultOutbox;

    private Rm64Online() {}

    private static final class Ticket {
        final String id, op;
        final long epoch, generation;
        final JSONObject request;
        boolean cancelled, delivered;
        long actionEpoch;
        Rm64OnlineHttp.CoverTransfer coverTransfer;
        FutureTask<Void> coverTask;
        Ticket(String op, JSONObject request) throws JSONException {
            this.id = request.getString("requestId");
            if (!id.matches("[1-9][0-9]*")) throw new JSONException("requestId");
            this.op = op; this.request = request; this.epoch = request.getLong("epoch");
            this.generation = Rm64Online.generation;
        }
    }

    private static final class CoverEntry {
        final Rm64OnlineHttp.CoverRef ref;
        final Rm64OnlineHttp transport;
        final Rm64OnlineHttp.Meta meta;
        final long epoch = Rm64Online.epoch, generation = Rm64Online.generation;
        final boolean production = PROD.equals(origin);
        CoverEntry(Rm64OnlineHttp.CoverRef ref, Rm64OnlineHttp transport, Rm64OnlineHttp.Meta meta) {
            this.ref = ref; this.transport = transport; this.meta = meta;
        }
    }

    private static final class Session {
        final String server, user, sessionId, access, refresh, display;
        final String username, password, qq;
        Session(JSONObject data, String username, String password, String qq) throws JSONException {
            server = required(data, "serverId"); sessionId = required(data, "sessionId");
            JSONObject account = data.getJSONObject("user");
            user = required(account, "id"); display = required(account, "displayName");
            access = required(data, "accessToken"); refresh = required(data, "refreshToken");
            this.username = username; this.password = password; this.qq = qq;
        }
    }

    static final class PlayAccess {
        final Context context;
        final Rm64OnlineHttp transport;
        final Rm64OnlineHttp.Meta capabilities;
        final String server, user, clientVersion, productIdentity, installationId;
        private final long authEpoch, activityGeneration;

        PlayAccess() throws JSONException {
            context = activity.getApplicationContext();
            transport = http;
            capabilities = meta;
            server = session.server;
            user = session.user;
            clientVersion = installed.getString("clientVersion");
            productIdentity = installed.toString();
            installationId = Rm64Online.installationId;
            authEpoch = epoch;
            activityGeneration = generation;
        }

        String access() throws IOException {
            synchronized (Rm64Online.class) {
                if (activity == null || session == null || authEpoch != epoch || activityGeneration != generation
                        || !server.equals(session.server) || !user.equals(session.user)) {
                    throw new IOException("在线开局账号或连接已改变");
                }
                return session.access;
            }
        }

        Rm64OnlineResultOutbox.Owner owner() throws IOException {
            synchronized (Rm64Online.class) {
                access();
                return new Rm64OnlineResultOutbox.Owner(server, user, session.sessionId, authEpoch);
            }
        }

        Rm64OnlineResultOutbox.RunIntent intent(Rm64OnlinePlayManifest.Selection selected, String runId,
                int roleId, int level) throws JSONException {
            final String key = roleId == 0 ? "none" : roleId == 1017 ? "dream_girl" : "role_" + roleId;
            return new Rm64OnlineResultOutbox.RunIntent(new Rm64OnlineResultOutbox.Key(server, user, runId),
                    new JSONObject().put("catalogRevision", 0)
                        .put("songId", selected.songId).put("songVersionId", selected.songVersionId)
                        .put("chartId", selected.chartId).put("chartRevision", selected.chartRevision)
                        .put("keys", selected.keys).put("difficulty", selected.difficulty)
                        .put("platform", "android").put("clientVersion", clientVersion)
                        .put("scoringProfile", Rm64OnlineHttp.PROFILE).put("judgementMode", Rm64OnlineHttp.JUDGEMENT)
                        .put("roleKey", key).put("nativeRoleId", roleId).put("roleLevel", level), productIdentity);
        }
    }

    static synchronized PlayAccess capturePlay(long requestedEpoch) throws IOException, JSONException {
        if (activity == null || !endpointReady || session == null || meta == null ||
                !"authenticated".equals(phase) || requestedEpoch != epoch) {
            throw new IOException("请先登录并重新选择在线谱面");
        }
        return new PlayAccess();
    }

    static synchronized Rm64OnlineResultOutbox outbox(Context context) {
        if (resultOutbox == null) {
            Rm64OnlineResultOutbox created = new Rm64OnlineResultOutbox(context);
            created.recoverInterrupted();
            resultOutbox = created;
        }
        return resultOutbox;
    }

    static void submitResults(PlayAccess play) {
        RESULT_WORKER.execute(() -> syncResults(play));
    }

    private static void resumeResults() throws JSONException {
        if (session != null && meta != null && "authenticated".equals(phase)) {
            PlayAccess owner = new PlayAccess();
            submitResults(owner);
            if (owner.capabilities.supportsPk()) recoverPk(owner);
        }
    }

    private static void recoverPk(PlayAccess owner) {
        Rm64PkRun.recover(owner);
        reconcilePkWallet(owner);
    }

    static void reconcilePkWallet(PlayAccess owner) {
        PK_WORKER.execute(() -> {
            try { Rm64PkAdmission.reconcile(owner); }
            catch (IOException | JSONException failure) { Log.w(TAG, "PK 钱包有待确认回执"); }
        });
    }

    private static void syncResults(PlayAccess play) {
        try {
            play.access();
            final Rm64OnlineResultOutbox journal = outbox(play.context);
            String after = "";
            for (;;) {
                final List<Rm64OnlineResultOutbox.Snapshot> page = journal.pending(play.server, play.user, after, 25);
                if (page.isEmpty()) return;
                for (Rm64OnlineResultOutbox.Snapshot row : page) {
                    after = row.key.runId;
                    Rm64OnlineResultOutbox.reconcile(row, (next, confirm) -> deliverResult(play, journal, next, confirm));
                }
            }
        } catch (IOException | JSONException | RuntimeException failure) {
            Log.w(TAG, "RM64_ONLINE_RESULT sync=deferred kind=" + failure.getClass().getSimpleName());
        }
    }

    private static Rm64OnlineResultOutbox.Snapshot deliverResult(PlayAccess play, Rm64OnlineResultOutbox journal,
            Rm64OnlineResultOutbox.Snapshot row, boolean confirm) throws IOException, JSONException {
        final Rm64OnlineResultOutbox.Owner owner;
        final String access;
        final Rm64OnlineResultOutbox.Dispatch dispatch;
        synchronized (Rm64Online.class) {
            if (!"authenticated".equals(phase)) throw new IOException("在线成绩账号未就绪");
            owner = play.owner();
            access = play.access();
            if (confirm) {
                dispatch = journal.claimConfirm(row.key, row.revision, owner);
            } else {
                final JSONObject intent = new JSONObject(row.intentBody);
                final JSONObject original = new JSONObject(row.productIdentity);
                final JSONObject current = new JSONObject(play.productIdentity);
                final Rm64OnlineHttp.ScorePolicy policy = play.capabilities.scorePolicy;
                final boolean allowsScore = policy.permits(intent.getInt("nativeRoleId"), intent.getString("difficulty"),
                        intent.getString("scoringProfile"), intent.getString("judgementMode"))
                        && !policy.deniedRoleKeys.contains(intent.getString("roleKey"));
                final boolean admitted = "com.rmengine64.rm64".equals(current.getString("packageName"))
                        && current.getString("packageName").equals(original.getString("packageName"))
                        && current.getString("signingCertSha256").equals(original.getString("signingCertSha256"));
                try {
                    dispatch = journal.claimPost(row.key, row.revision, owner,
                            new Rm64OnlineResultOutbox.Admission(row.bodySha256, row.productIdentity, admitted,
                                    allowsScore, policy.policyRevision));
                } catch (Rm64OnlineResultOutbox.Fault failure) {
                    if ("role_not_allowed".equals(failure.code) || "product_not_admitted".equals(failure.code)
                            || "scoring_policy_unsupported".equals(failure.code)) return journal.read(row.key);
                    throw failure;
                }
            }
        }
        try {
            JSONObject receipt;
            int status;
            try {
                receipt = play.transport.result(access, dispatch);
                status = 200;
            } catch (Rm64OnlineHttp.Failure failure) {
                receipt = json("code", failure.code);
                status = failure.status;
            }
            final Rm64OnlineResultOutbox.Snapshot updated;
            synchronized (Rm64Online.class) {
                if (!owner.sessionId.equals(play.owner().sessionId)) throw new IOException("在线成绩会话已更换");
                updated = journal.complete(dispatch, owner, status, receipt);
            }
            Log.i(TAG, "RM64_ONLINE_RESULT method=" + dispatch.method + " run=" + dispatch.key.runId
                    + " http=" + status + " state=" + updated.state);
            return updated;
        } catch (IOException | JSONException | RuntimeException failure) {
            journal.unknown(dispatch, owner, "result_response_unknown");
            return journal.read(row.key);
        }
    }

    private static final class Remembered {
        final String server, user, sessionId, username, display, qq, refresh, password;
        Remembered(Session session) {
            server = session.server; user = session.user; sessionId = session.sessionId;
            username = session.username; display = session.display; qq = session.qq;
            refresh = session.refresh; password = session.password;
        }
        Remembered(JSONObject record) throws JSONException {
            server = required(record, "serverId"); user = required(record, "userId");
            sessionId = required(record, "sessionId"); username = required(record, "username");
            display = required(record, "displayName"); qq = required(record, "qq");
            refresh = record.getString("refresh");
            password = record.optString("password", null);
        }
        JSONObject record(String token) {
            return json("serverId", server, "userId", user, "sessionId", sessionId, "username", username,
                    "displayName", display, "qq", qq, "refresh", token, "password", password);
        }
    }

    private static String required(JSONObject data, String key) throws JSONException {
        String value = data.getString(key);
        if (value.isEmpty()) throw new JSONException(key);
        return value;
    }

    private static JSONObject json(Object... fields) {
        JSONObject value = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) value.put((String) fields[i], fields[i + 1]);
        } catch (JSONException e) { throw new IllegalStateException("Invalid internal JSON", e); }
        return value;
    }

    public static synchronized String state() { return snapshot().toString(); }

    private static JSONObject snapshot() {
        JSONObject auth = json("phase", phase, "epoch", epoch);
        if (session != null || remembered != null) {
            try {
                auth.put("displayName", session != null ? session.display : remembered.display);
                auth.put("username", session != null ? session.username : remembered.username);
            }
            catch (JSONException e) { throw new IllegalStateException(e); }
        }
        JSONObject caps = json("catalog", session != null && meta != null && meta.catalog,
                "rank", session != null && meta != null && meta.rank,
                "history", session != null && meta != null && meta.results,
                "tags", session != null && meta != null && meta.tags,
                "rating", session != null && meta != null && meta.rating,
                "favorites", session != null && meta != null && meta.favorites,
                "pk", session != null && meta != null && meta.supportsPk());
        if (session != null && meta != null) {
            try { caps.put("slots", new JSONArray(meta.slots.toString())); }
            catch (JSONException e) { throw new IllegalStateException(e); }
        }
        JSONObject result = json("enabled", activity != null && installed != null && endpointReady, "auth", auth,
                "authenticatedCaps", caps, "serviceOrigin", origin,
                "serverHost", serverHost, "serverPort", serverPort);
        if (lastError != null) {
            try { result.put("error", lastError); }
            catch (JSONException e) { throw new IllegalStateException(e); }
        }
        if (accountStorageError != null) {
            try { result.put("accountStorageError", accountStorageError); }
            catch (JSONException e) { throw new IllegalStateException(e); }
        }
        return result;
    }

    private static void broadcast() {
        if (activity == null) return;
        final String payload = snapshot().toString();
        final long expectedGeneration = generation, expectedEpoch = epoch;
        CocosHelper.runOnGameThread(() -> {
            synchronized (Rm64Online.class) {
                if (generation == expectedGeneration && epoch == expectedEpoch && activity != null)
                    JsbBridge.sendToScript("RM64_ONLINE_STATE", payload);
            }
        });
    }

    /** Called by generated AppActivity. This method never performs network IO. */
    public static synchronized void attach(Activity owner, boolean dev) {
        if (activity == owner) return;
        if (activity != null) detach(activity);
        clearCovers();
        endpointFile = new File(owner.getNoBackupFilesDir(), "rm64-online-endpoint-v1");
        Rm64OnlineHttp.Endpoint endpoint;
        JSONObject endpointLoadError = null;
        try {
            String saved = readEndpoint(endpointFile);
            endpoint = saved != null ? Rm64OnlineHttp.endpoint(saved, 443)
                    : dev ? new Rm64OnlineHttp.Endpoint("127.0.0.1", 18762, DEV)
                    : Rm64OnlineHttp.endpoint(PROD, 443);
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            endpoint = new Rm64OnlineHttp.Endpoint(serverHost, serverPort, origin);
            session = null; meta = null; remembered = null; accountStore = null; epoch++; phase = "guest";
            endpointLoadError = error("local", "endpoint_storage_failed", "无法读取已保存的服务器设置，请重新保存");
        }
        endpointReady = endpointLoadError == null;
        String nextOrigin = endpoint.origin;
        if (origin != null && !origin.equals(nextOrigin)) {
            session = null; meta = null; remembered = null; accountStore = null; epoch++; phase = "guest";
        }
        if (http == null || !nextOrigin.equals(origin)) http = new Rm64OnlineHttp(nextOrigin);
        activity = owner; origin = nextOrigin; generation++;
        serverHost = endpoint.host; serverPort = endpoint.port;
        try {
            installed = identity(owner);
            installationId = owner.getPreferences(0).getString("rm64OnlineInstallationId", null);
            if (installationId == null) {
                installationId = UUID.randomUUID().toString();
                if (!owner.getPreferences(0).edit().putString("rm64OnlineInstallationId", installationId).commit())
                    throw new IOException("installation storage");
            }
            cacheRoot = Rm64LibraryLocation.coverCacheRoot(owner);
            favoriteStore = owner.getSharedPreferences("rm64-online-favorites", 0);
            if (accountStore == null) {
                accountStore = new Rm64OnlineAccount(owner.getNoBackupFilesDir(), origin, installationId);
            }
            accountStorageError = storageErrors.get(accountStore.scope);
            if (!endpointReady) {
                phase = "guest"; lastError = endpointLoadError;
            } else if (!"refreshing".equals(phase)) {
                lastError = null;
                if (session != null) {
                    phase = "authenticated";
                    resumeResults();
                }
                else {
                    phase = "refreshing";
                    queueRestore();
                }
            }
        } catch (PackageManager.NameNotFoundException | IOException | NoSuchAlgorithmException | JSONException e) {
            if (session != null) epoch++;
            installed = null; session = null; phase = "guest";
            lastError = error("local", "installed_identity_unavailable", "无法读取当前安装身份，请重新打开应用");
        }
        // Cocos subscribes after Activity creation and obtains this initial snapshot via state().
    }

    /** Synchronous edit result. A failed edit adds endpointError only to this returned snapshot;
     * it never changes the effective endpoint, session, tickets or saved endpoint. */
    public static synchronized String setEndpoint(String address, int port) {
        final Rm64OnlineHttp.Endpoint endpoint;
        try { endpoint = Rm64OnlineHttp.endpoint(address, port); }
        catch (IllegalArgumentException e) {
            return endpointFailure("请输入有效的 HTTPS 主机和 1–65535 端口，不得包含账号、路径、查询或片段");
        }
        if (activity == null || endpointFile == null || installationId == null || installed == null)
            return endpointFailure("联网服务尚未就绪，无法保存服务器设置");
        // Canonical equality preserves live authentication and outstanding work.
        if (endpoint.origin.equals(origin) && endpointReady) return snapshot().toString();
        try { writeEndpoint(endpointFile, endpoint.origin); }
        catch (IOException | SecurityException e) { return endpointFailure("服务器设置保存失败，请重试"); }

        clearCovers();
        for (Ticket ticket : tickets.values()) ticket.cancelled = true;
        tickets.clear(); cancelLogin();
        epoch++; generation++;
        endpointReady = true;
        origin = endpoint.origin; serverHost = endpoint.host; serverPort = endpoint.port;
        session = null; meta = null; remembered = null; accountStorageError = null; lastError = null;
        http = new Rm64OnlineHttp(origin);
        accountStore = new Rm64OnlineAccount(activity.getNoBackupFilesDir(), origin, installationId);
        accountStorageError = storageErrors.get(accountStore.scope);
        phase = "refreshing";
        queueRestore();
        broadcast();
        return snapshot().toString();
    }

    private static String endpointFailure(String message) {
        JSONObject result = snapshot();
        try { result.put("endpointError", message); }
        catch (JSONException e) { throw new IllegalStateException(e); }
        return result.toString();
    }

    private static String readEndpoint(File file) throws IOException {
        if (!file.exists()) return null;
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[4096];
            int count = 0, n;
            while (count < bytes.length && (n = input.read(bytes, count, bytes.length - count)) != -1) count += n;
            if (count == 0 || count == bytes.length) throw new IOException("endpoint size");
            return new String(bytes, 0, count, StandardCharsets.UTF_8);
        }
    }

    private static void writeEndpoint(File file, String value) throws IOException {
        // Same-directory rename is the commit point on Android. Failed open/write/sync/rename
        // leaves the previous config in place; the .new scratch file is never read as config.
        File pending = new File(file.getPath() + ".new");
        try (FileOutputStream output = new FileOutputStream(pending)) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        if (!pending.renameTo(file)) throw new IOException("endpoint commit");
    }

    public static synchronized void detach(Activity owner) {
        if (activity != owner) return;
        clearCovers();
        for (Ticket t : tickets.values()) t.cancelled = true;
        tickets.clear(); loginTicket = null; generation++;
        Dialog old = loginDialog; loginDialog = null;
        if (old != null) UI.post(old::dismiss);
        activity = null;
        // A rotating refresh can finish while the Activity is recreated.
        if (!"refreshing".equals(phase)) phase = session == null ? "guest" : "authenticated";
    }

    @SuppressWarnings("deprecation")
    private static JSONObject identity(Activity owner)
            throws PackageManager.NameNotFoundException, NoSuchAlgorithmException, JSONException, IOException {
        PackageManager pm = owner.getPackageManager();
        PackageInfo p = pm.getPackageInfo(owner.getPackageName(), Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES);
        Signature[] certs = Build.VERSION.SDK_INT >= 28 ? p.signingInfo.getApkContentsSigners() : p.signatures;
        if (certs == null || certs.length != 1 || p.versionName == null) throw new IOException("APK identity");
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certs[0].toByteArray());
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return json("packageName", p.packageName, "clientVersion", p.versionName,
                "clientVersionCode", Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode,
                "signingCertSha256", hex.toString());
    }

    public static synchronized void request(String op, String payload) {
        final Ticket t;
        try { t = new Ticket(op, new JSONObject(payload)); }
        catch (JSONException e) { throw new IllegalArgumentException("Invalid online ticket"); }
        if (tickets.containsKey(t.id)) throw new IllegalArgumentException("Duplicate online ticket");
        BigInteger number = new BigInteger(t.id);
        if (number.compareTo(lastTicket) <= 0) throw new IllegalArgumentException("Reused online ticket");
        lastTicket = number;
        tickets.put(t.id, t);
        if (activity == null || installed == null || !endpointReady) {
            fail(t, "local", "unavailable", "联网服务尚未就绪"); return;
        }
        if (t.epoch != epoch) { fail(t, "local", "stale_epoch", "会话已改变，请重新读取"); return; }
        if ("openLogin".equals(op)) {
            if (loginTicket != null || "refreshing".equals(phase)) {
                fail(t, "local", "auth_busy", "认证正在进行，请稍候"); return;
            }
            loginTicket = t;
            UI.post(() -> showLogin(t));
        } else if ("logout".equals(op)) {
            Session old = session;
            Rm64OnlineHttp transport = http;
            try { accountStore.clear(); }
            catch (IOException e) {
                fail(t, "local", "account_storage_failed", "无法删除本机保存的账号，请重试"); return;
            }
            accountRevisions.put(accountStore.scope, accountRevision(accountStore) + 1);
            storageErrors.remove(accountStore.scope);
            clearCovers();
            cancelLogin(); session = null; epoch++; phase = "guest"; lastError = null;
            remembered = null; accountStorageError = null;
            t.actionEpoch = epoch;
            broadcast();
            WORKER.execute(() -> logout(t, old, transport));
        } else if ("cover".equals(op)) {
            if (session == null) { fail(t, "local", "login_required", "请先登录"); return; }
            queueCover(t);
        } else if ("outbox".equals(op) || "retryResult".equals(op)) {
            if (!"authenticated".equals(phase)) { fail(t, "local", "login_required", "请先登录"); return; }
            ("outbox".equals(op) ? WORKER : RESULT_WORKER).execute(() -> resultPage(t));
        } else if ("pkEnter".equals(op) || "pkPoll".equals(op) || "pkCancel".equals(op) || "pkActive".equals(op)) {
            if (!"authenticated".equals(phase)) { fail(t, "local", "login_required", "请先登录"); return; }
            PK_WORKER.execute(() -> pkAdmission(t));
        } else if ("catalog".equals(op) || "detail".equals(op) || "rank".equals(op) || "history".equals(op)
                || "tags".equals(op) || "favorite".equals(op) || Rm64PkRead.supports(op)) {
            if (session == null) { fail(t, "local", "login_required", "请先登录"); return; }
            WORKER.execute(() -> browse(t));
        } else fail(t, "local", "unsupported_operation", "不支持的联网操作");
    }

    public static synchronized void cancel(String id) {
        Ticket t = tickets.remove(id);
        if (t == null) return;
        t.cancelled = true;
        cancelCover(t);
        if (loginTicket == t) {
            cancelLogin(); phase = session == null ? "guest" : "authenticated"; broadcast();
        }
    }

    private static void cancelLogin() {
        if (loginTicket != null) {
            loginTicket.cancelled = true; tickets.remove(loginTicket.id); loginTicket = null;
        }
        Dialog old = loginDialog; loginDialog = null;
        if (old != null) UI.post(old::dismiss);
    }

    private static boolean live(Ticket t) {
        return !t.cancelled && !t.delivered && tickets.get(t.id) == t
                && t.generation == generation && activity != null;
    }

    private static void cancelCover(Ticket t) {
        if (t.coverTransfer != null) t.coverTransfer.cancel();
        if (t.coverTask != null) {
            t.coverTask.cancel(true);
            COVER_WORKERS.remove(t.coverTask);
        }
    }

    private static void clearCovers() {
        Iterator<Ticket> pending = tickets.values().iterator();
        while (pending.hasNext()) {
            Ticket t = pending.next();
            if (!"cover".equals(t.op)) continue;
            t.cancelled = true; cancelCover(t); pending.remove();
        }
        coverRefs.clear(); selectedDetailCoverKey = null;
    }

    private static void queueCover(Ticket t) {
        final String key;
        try { key = required(t.request, "coverKey"); }
        catch (JSONException e) { fail(t, "local", "invalid_cover_key", "缺少封面引用"); return; }
        CoverEntry entry = coverRefs.get(key);
        if (entry == null || entry.epoch != epoch || entry.generation != generation) {
            fail(t, "local", "cover_ref_unavailable", "封面引用已失效，请重新读取曲目"); return;
        }
        Rm64OnlineHttp.CoverTransfer transfer = new Rm64OnlineHttp.CoverTransfer();
        t.coverTransfer = transfer;
        t.coverTask = new FutureTask<>(() -> { fetchCover(t, entry, transfer); return null; });
        try { COVER_WORKERS.execute(t.coverTask); }
        catch (RejectedExecutionException e) {
            cancelCover(t);
            fail(t, "local", "cover_busy", "封面读取队列已满，请稍后重试");
        }
    }

    private static void fetchCover(Ticket t, CoverEntry entry, Rm64OnlineHttp.CoverTransfer transfer) {
        final String access;
        final File cache;
        final long startedNanos = System.nanoTime();
        synchronized (Rm64Online.class) {
            if (!live(t) || t.epoch != epoch || entry.epoch != epoch || entry.generation != generation
                    || session == null) return;
            access = session.access;
            cache = new File(cacheRoot, coverCacheScope(session));
        }
        try {
            Rm64LibraryLocation.prepareMediaDirectory(cache.getParentFile());
            String cover = entry.transport.fetchCover(entry.ref, access, entry.meta, cache, transfer);
            synchronized (Rm64Online.class) {
                if (!live(t) || t.epoch != epoch || entry.generation != generation) return;
                reply(t, true, json("coverKey", entry.ref.key, "cover", cover));
                if (entry.production) Log.i(TAG, "RM64_ONLINE_COVER status=success code=ok coverKey="
                        + coverLogKey(entry.ref.key) + " elapsedMs=" + (System.nanoTime() - startedNanos) / 1000000);
            }
        } catch (IOException | JSONException e) {
            synchronized (Rm64Online.class) {
                if (!live(t) || t.epoch != epoch || entry.generation != generation) return;
                JSONObject problem = failure(e);
                // Media errors are local to this ticket, including 404 and 401. Auth renewal
                // remains on the serialized metadata path; a missing asset cannot expire it.
                reply(t, false, problem);
                if (entry.production) {
                    int status = e instanceof Rm64OnlineHttp.Failure ? ((Rm64OnlineHttp.Failure) e).status : 0;
                    Log.i(TAG, "RM64_ONLINE_COVER status=" + status + " code=" + problem.optString("code")
                            + " coverKey=" + coverLogKey(entry.ref.key)
                            + " elapsedMs=" + (System.nanoTime() - startedNanos) / 1000000);
                }
            }
        } finally {
            synchronized (Rm64Online.class) { t.coverTransfer = null; t.coverTask = null; }
        }
    }

    private static String coverLogKey(String key) {
        return key.matches("[A-Za-z0-9._:-]{1,160}") ? key : "opaque";
    }

    private static String coverCacheScope(Session current) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((origin + "\n" + installationId
                    + "\n" + current.server + "\n" + current.user).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    private static void rememberCovers(String op, JSONObject result,
            Map<String, Rm64OnlineHttp.CoverRef> returned, Rm64OnlineHttp transport,
            Rm64OnlineHttp.Meta capabilities) throws JSONException {
        if (!"catalog".equals(op) && !"detail".equals(op)) return;
        LinkedHashMap<String, CoverEntry> next = new LinkedHashMap<>(32, 0.75f, true);
        next.putAll(coverRefs);
        String detailKey = selectedDetailCoverKey;
        if ("catalog".equals(op)) {
            JSONArray songs = result.getJSONArray("items");
            for (int i = 0; i < songs.length(); i++)
                rememberCover(songs.getJSONObject(i), next, returned, transport, capabilities);
        } else {
            detailKey = rememberCover(result.getJSONObject("song"), next, returned, transport, capabilities);
        }
        Iterator<String> keys = next.keySet().iterator();
        while (next.size() > COVER_REF_LIMIT && keys.hasNext()) {
            String key = keys.next();
            if (!key.equals(detailKey)) keys.remove();
        }
        coverRefs.clear(); coverRefs.putAll(next); selectedDetailCoverKey = detailKey;
    }

    private static String rememberCover(JSONObject song, Map<String, CoverEntry> next,
            Map<String, Rm64OnlineHttp.CoverRef> returned, Rm64OnlineHttp transport,
            Rm64OnlineHttp.Meta capabilities) throws JSONException {
        if (!song.has("coverKey")) return null;
        String key = required(song, "coverKey");
        Rm64OnlineHttp.CoverRef ref = returned.get(key);
        if (ref == null || !key.equals(ref.key)) throw new JSONException("Unregistered cover reference");
        next.put(key, new CoverEntry(ref, transport, capabilities));
        return key;
    }

    private static void reply(Ticket t, boolean ok, JSONObject data) {
        long replyEpoch = "openLogin".equals(t.op) || "logout".equals(t.op) ? epoch : t.epoch;
        String payload = json("op", t.op, "requestId", t.id, "epoch", replyEpoch,
                "ok", ok, ok ? "data" : "error", data).toString();
        CocosHelper.runOnGameThread(() -> {
            synchronized (Rm64Online.class) {
                if (!live(t)) return;
                if (replyEpoch != epoch && (ok || "openLogin".equals(t.op) || "logout".equals(t.op))) {
                    tickets.remove(t.id); return;
                }
                t.delivered = true; tickets.remove(t.id);
                JsbBridge.sendToScript("RM64_ONLINE_REPLY", payload);
            }
        });
    }

    private static JSONObject error(String origin, String code, String message) {
        return json("origin", origin, "code", code, "message", message);
    }
    private static void fail(Ticket t, String origin, String code, String message) {
        reply(t, false, error(origin, code, message));
    }
    // Never forward exception messages, response bodies, input text or tokens into JS/logs.
    private static JSONObject failure(Exception e) {
        if (e instanceof Rm64OnlineHttp.Failure) {
            Rm64OnlineHttp.Failure f = (Rm64OnlineHttp.Failure) e;
            String code = f.code != null && f.code.matches("[a-z][a-z0-9_]{0,95}") ? f.code : "server_error";
            String message;
            if ("session_relogin_required".equals(code)) message = "会话需要重新登录";
            else if ("app_version_not_allowed".equals(code)) message = "当前安装版本尚未获准联网";
            else if ("app_certificate_mismatch".equals(code)) message = "当前安装签名未通过服务校验";
            else if ("invalid_credentials".equals(code) || "username_taken_password_incorrect".equals(code))
                message = "登录信息不正确，请核对后重试";
            else if ("access_token_expired".equals(code) || f.status == 401) message = "登录已失效，请重新登录";
            else if (f.status == 403) message = "当前安装版本或账号未获准访问";
            else message = "服务请求未成功，请稍后重试";
            return error(f.status == 0 ? "transport" : "server", code, message);
        }
        return e instanceof JSONException ? error("transport", "invalid_response", "服务返回的数据不符合约定")
                : error("transport", "network_error", "连接失败，请检查网络后重试");
    }

    private static void resultPage(Ticket t) {
        try {
            final PlayAccess play;
            synchronized (Rm64Online.class) {
                if (!live(t) || t.epoch != epoch) return;
                play = capturePlay(t.epoch);
            }
            final Rm64OnlineResultOutbox journal = outbox(play.context);
            JSONObject payload;
            if ("outbox".equals(t.op)) {
                String after = t.request.getString("after");
                int limit = t.request.getInt("limit");
                if (limit < 1 || limit > 50) throw new JSONException("outbox page size");
                List<Rm64OnlineResultOutbox.Snapshot> rows = journal.pending(play.server, play.user, after, limit + 1);
                JSONArray items = new JSONArray();
                for (int i = 0; i < Math.min(limit, rows.size()); i++)
                    items.put(Rm64OnlineResultOutbox.pendingSummary(rows.get(i)));
                payload = json("after", after, "limit", limit, "items", items, "hasMore", rows.size() > limit);
            } else {
                String run = required(t.request, "runId");
                Rm64OnlineResultOutbox.Key key = new Rm64OnlineResultOutbox.Key(play.server, play.user, run);
                Rm64OnlineResultOutbox.Snapshot row = journal.read(key);
                if (row == null || row.body.isEmpty()) {
                    synchronized (Rm64Online.class) {
                        if (live(t) && epoch == t.epoch) fail(t, "local", "result_unavailable", "本账号没有这条待上传成绩");
                    }
                    return;
                }
                synchronized (Rm64Online.class) { if (!live(t) || epoch != t.epoch) return; }
                if (row.revision == t.request.getLong("revision") && Rm64OnlineResultOutbox.manuallyRetryable(row)) {
                    row = Rm64OnlineResultOutbox.reconcile(row, (next, confirm) -> deliverResult(play, journal, next, confirm));
                }
                payload = Rm64OnlineResultOutbox.pendingSummary(row);
            }
            synchronized (Rm64Online.class) {
                if (live(t) && epoch == t.epoch) reply(t, true, payload);
            }
        } catch (IOException | JSONException | RuntimeException failure) {
            synchronized (Rm64Online.class) {
                if (live(t) && epoch == t.epoch) fail(t, "local", "outbox_unavailable", "读取或处理本机待上传成绩失败");
            }
        }
    }

    private static void pkAdmission(Ticket t) {
        try {
            PlayAccess owner = capturePlay(t.epoch);
            JSONObject admission;
            try { admission = pkAdmission(t, owner); }
            catch (Rm64OnlineHttp.Failure e) {
                if (e.status != 401 || !("access_token_expired".equals(e.code)
                        || "session_relogin_required".equals(e.code))) throw e;
                Session current;
                synchronized (Rm64Online.class) { current = session; }
                if (current == null || renew(t, current, owner.transport, "session_relogin_required".equals(e.code)) == null) return;
                owner = capturePlay(t.epoch);
                admission = pkAdmission(t, owner);
            }
            synchronized (Rm64Online.class) {
                if (live(t) && t.epoch == epoch) reply(t, true, admission);
            }
        } catch (IOException | JSONException | RuntimeException e) {
            synchronized (Rm64Online.class) {
                if (!live(t) || t.epoch != epoch) return;
                if (e instanceof Rm64OnlineHttp.Failure) reply(t, false, failure(e));
                else if ("pk_dream_girl_not_allowed".equals(e.getMessage()))
                    fail(t, "local", "pk_dream_girl_not_allowed", "梦游少女无法参加道具场，请先在大厅更换角色");
                else fail(t, "local", "pk_admission_failed", "对战入场处理失败，请重试");
            }
        }
    }

    private static JSONObject pkAdmission(Ticket t, PlayAccess owner) throws IOException, JSONException {
        final JSONObject attempt;
        switch (t.op) {
        case "pkEnter": attempt = Rm64PkAdmission.start(owner, t.request.getInt("roomId")); break;
        case "pkCancel": attempt = Rm64PkAdmission.cancel(owner); break;
        default: attempt = Rm64PkAdmission.poll(owner); break;
        }
        String state = attempt.getString("state");
        if ("idle".equals(state) && "pkActive".equals(t.op)) {
            return owner.transport.pk(t.op, t.request, owner.access(), owner.capabilities, owner.user);
        }
        if ("insufficient_funds".equals(attempt.optString("walletStatus"))) state = "declined";
        else if (state.matches("cancelled|released")) state = "released";
        JSONObject result = new JSONObject().put("state", state).put("owned", !state.equals("idle"));
        if (attempt.has("roomId")) result.put("roomId", attempt.getInt("roomId"));
        if (attempt.has("roleId")) result.put("self", new JSONObject()
                .put("roleId", attempt.getInt("roleId")).put("roleLevel", attempt.getInt("roleLevel")));
        final JSONObject match = attempt.optJSONObject("match");
        if (match != null) {
            result.put("match", Rm64PkRead.admissionMatch(match, owner.server, owner.user));
            result.put("launchable", attempt.optBoolean("launchable") && !attempt.optBoolean("cancelRequested"));
        }
        return result;
    }

    private static void browse(Ticket t) {
        final long startedNanos = System.nanoTime();
        Session current; Rm64OnlineHttp transport; Rm64OnlineHttp.Meta capabilities;
        Map<String, Rm64OnlineHttp.CoverRef> returnedCovers = new HashMap<>();
        SharedPreferences favorites;
        synchronized (Rm64Online.class) {
            if (!live(t)) return;
            if (t.epoch != epoch) { fail(t, "local", "stale_epoch", "会话已改变，请重新读取"); return; }
            current = session; transport = http; capabilities = meta;
            favorites = favoriteStore;
        }
        try {
            if ("favorite".equals(t.op)) {
                synchronized (Rm64Online.class) {
                    if (!live(t) || t.epoch != epoch || session != current) return;
                    if (!capabilities.favorites) { fail(t, "local", "unsupported_capability", "当前服务尚未支持收藏分类"); return; }
                    String id = required(t.request, "songId");
                    Object desired = t.request.get("favorite");
                    if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                            || !(desired instanceof Boolean)) { fail(t, "local", "invalid_favorite", "收藏参数无效"); return; }
                    Set<String> previous = favoriteIds(favorites, current.server);
                    Set<String> ids = new HashSet<>(previous);
                    if ((Boolean) desired) ids.add(id); else ids.remove(id);
                    if (ids.size() > 5000) { fail(t, "local", "favorites_limit", "本机收藏最多支持5000首歌曲"); return; }
                    if (!favorites.edit().putStringSet(current.server, ids).commit()) {
                        // Android updates its in-memory map even when disk commit fails. Restore
                        // the prior set so a failed write cannot appear as a successful projection.
                        boolean restored = favorites.edit().putStringSet(current.server, previous).commit();
                        fail(t, "local", restored ? "favorite_storage_failed" : "favorite_storage_uncertain",
                                "收藏保存失败，请重试"); return;
                    }
                    reply(t, true, json("songId", id, "favorite", desired));
                }
                return;
            }
            JSONObject request = new JSONObject(t.request.toString());
            if ("catalog".equals(t.op) && "favorites".equals(request.optString("category"))) {
                request.put("favoriteSongIds", new JSONArray(favoriteIds(favorites, current.server)));
            }
            JSONObject result;
            try { result = browseRequest(t.op, request, current, transport, capabilities, returnedCovers); }
            catch (Rm64OnlineHttp.Failure e) {
                if (e.status != 401 || !("access_token_expired".equals(e.code)
                        || "session_relogin_required".equals(e.code))) throw e;
                current = renew(t, current, transport, "session_relogin_required".equals(e.code));
                if (current == null) return;
                returnedCovers.clear();
                result = browseRequest(t.op, request, current, transport, capabilities, returnedCovers);
            }
            synchronized (Rm64Online.class) {
                if (live(t) && t.epoch == epoch) {
                    Set<String> ids = favoriteIds(favorites, current.server);
                    if ("catalog".equals(t.op)) {
                        JSONArray items = result.getJSONArray("items");
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject song = items.getJSONObject(i);
                            song.put("favorite", ids.contains(required(song, "songId")));
                        }
                    } else if ("detail".equals(t.op)) {
                        JSONObject song = result.getJSONObject("song");
                        song.put("favorite", ids.contains(required(song, "songId")));
                    }
                    rememberCovers(t.op, result, returnedCovers, transport, capabilities);
                    reply(t, true, result);
                    if (PROD.equals(origin)) {
                        switch (t.op) {
                        case "catalog":
                            Log.i(TAG, "RM64_ONLINE_CATALOG origin=production keys=" + request.optInt("keys")
                                    + " difficulty=" + request.optString("difficulty")
                                    + " revision=" + result.optString("catalogRevision")
                                    + " total=" + result.optInt("total")
                                    + " elapsedMs=" + (System.nanoTime() - startedNanos) / 1000000);
                            break;
                        case "detail":
                            Log.i(TAG, "RM64_ONLINE_DETAIL origin=production variants="
                                    + result.getJSONArray("charts").length());
                            break;
                        case "rank":
                            Log.i(TAG, "RM64_ONLINE_RANK origin=production total=" + result.optInt("total"));
                            break;
                        case "pkRooms":
                            Log.i(TAG, "RM64_PK_ROOMS origin=production count=" + result.getJSONArray("rooms").length());
                            break;
                        case "pkHistory":
                            Log.i(TAG, "RM64_PK_HISTORY origin=production count=" + result.getJSONArray("items").length());
                            reconcilePkWallet(new PlayAccess());
                            break;
                        case "pkMatch":
                            JSONObject pkMatch = result.getJSONObject("match");
                            if (pkMatch.getString("state").matches("completed|cancelled|no_contest|timeout")) {
                                PlayAccess pkOwner = new PlayAccess();
                                Rm64PkRun.acknowledgeMatch(pkOwner, pkMatch.getString("id"));
                                reconcilePkWallet(pkOwner);
                            }
                            break;
                        default:
                            break;
                        }
                    }
                }
            }
        } catch (IOException | JSONException e) {
            synchronized (Rm64Online.class) {
                if (!live(t)) return;
                if (t.epoch != epoch && !"expired".equals(phase)) return;
                if (t.epoch == epoch && e instanceof Rm64OnlineHttp.Failure
                        && ((Rm64OnlineHttp.Failure) e).status == 401) {
                    lastError = failure(e); expire();
                }
                reply(t, false, failure(e));
            }
        }
    }

    private static JSONObject browseRequest(String op, JSONObject request, Session owner, Rm64OnlineHttp transport,
            Rm64OnlineHttp.Meta capabilities, Map<String, Rm64OnlineHttp.CoverRef> covers) throws IOException, JSONException {
        if (Rm64PkRead.supports(op)) {
            JSONObject result = transport.pk(op, request, owner.access, capabilities, owner.user);
            if ("pkRooms".equals(op)) {
                try { result.put("profile", Rm64ClassicLibrary.playerHeaderProfile()); }
                catch (IOException | JSONException | SQLiteException error) {
                    Log.w(TAG, "RM64_PK_ROOM_PROFILE unavailable " + error.getClass().getSimpleName());
                }
            }
            return result;
        }
        return "history".equals(op) ? transport.history(request, owner.access, capabilities, owner.user)
                : transport.browse(op, request, owner.access, capabilities, covers);
    }

    private static Set<String> favoriteIds(SharedPreferences store, String server) {
        // SharedPreferences owns its returned set; copy before changing it or crossing a request.
        return new HashSet<>(store.getStringSet(server, Collections.emptySet()));
    }

    private static long accountRevision(Rm64OnlineAccount store) {
        return accountRevisions.getOrDefault(store.scope, 0L);
    }

    private static void queueRestore() {
        Rm64OnlineAccount store = accountStore;
        Rm64OnlineHttp transport = http;
        String install = installationId;
        JSONObject identity = installed;
        long expectedEpoch = epoch, expectedRevision = accountRevision(store);
        WORKER.execute(() -> restore(store, transport, install, identity, expectedEpoch, expectedRevision));
    }

    private static void restore(Rm64OnlineAccount store, Rm64OnlineHttp transport, String install,
            JSONObject identity, long expectedEpoch, long expectedRevision) {
        synchronized (Rm64Online.class) {
            if (accountStore != store || epoch != expectedEpoch) return;
        }
        Remembered saved = null;
        try {
            JSONObject record = store.read();
            if (record != null) saved = new Remembered(record);
        } catch (IOException | GeneralSecurityException | JSONException e) {
            synchronized (Rm64Online.class) {
                if (accountStore != store || epoch != expectedEpoch) return;
                accountStorageError = error("local", "account_storage_failed", "无法读取本机保存的账号，请重新登录");
                phase = "guest"; broadcast();
            }
            return;
        }
        synchronized (Rm64Online.class) {
            if (accountStore != store || epoch != expectedEpoch) return;
            remembered = saved;
            if (saved == null || saved.refresh.isEmpty()) {
                phase = saved == null ? "guest" : "expired"; broadcast(); return;
            }
            broadcast();
        }
        try {
            Rm64OnlineHttp.Meta capabilities = transport.meta();
            if (!saved.server.equals(capabilities.serverId)) throw new JSONException("remembered server");
            synchronized (Rm64Online.class) {
                if (accountStore != store || epoch != expectedEpoch) return;
            }
            Session next = recoverSession(saved, transport, install, identity, false,
                    store, expectedEpoch, expectedRevision);
            if (next == null) return;
            synchronized (Rm64Online.class) {
                if (accountRevision(store) != expectedRevision) return;
                // The remote refresh can rotate while the user switches endpoints. Save
                // that result only to its captured origin, so switching back remains usable.
                Remembered account = new Remembered(next);
                saveAccount(store, account, account.refresh);
                if (accountStore != store || epoch != expectedEpoch) return;
                clearCovers();
                session = next; meta = capabilities; epoch++; phase = "authenticated"; lastError = null;
                remembered = account; broadcast();
                resumeResults();
                if (PROD.equals(origin)) Log.i(TAG, "RM64_ONLINE_AUTH origin=production outcome=restored");
            }
        } catch (IOException | JSONException e) {
            synchronized (Rm64Online.class) {
                if (accountRevision(store) != expectedRevision) return;
                if (e instanceof Rm64OnlineHttp.Failure && ((Rm64OnlineHttp.Failure) e).status == 401)
                    saveAccount(store, saved, "");
                if (accountStore != store || epoch != expectedEpoch) return;
                lastError = failure(e); phase = "expired";
                broadcast();
            }
        }
    }

    private static void remember(Session next) {
        Remembered account = new Remembered(next);
        remembered = account;
        saveRemembered(account, account.refresh);
    }

    private static void saveRemembered(Remembered account, String refresh) {
        saveAccount(accountStore, account, refresh);
    }

    private static void saveAccount(Rm64OnlineAccount store, Remembered account, String refresh) {
        try {
            store.write(account.record(refresh));
            storageErrors.remove(store.scope);
        } catch (IOException | GeneralSecurityException e) {
            storageErrors.put(store.scope, error("local", "account_storage_failed", "本机账号保存失败，下次启动可能需要重新登录"));
        }
        if (accountStore != null && accountStore.scope.equals(store.scope))
            accountStorageError = storageErrors.get(store.scope);
    }

    private static Session renew(Ticket t, Session old, Rm64OnlineHttp transport, boolean relogin)
            throws IOException, JSONException {
        String install; JSONObject identity; Rm64OnlineAccount store; long expectedRevision;
        synchronized (Rm64Online.class) {
            if (!live(t) || t.epoch != epoch || session != old) return null;
            phase = "refreshing"; broadcast(); install = installationId; identity = installed;
            store = accountStore; expectedRevision = accountRevision(store);
        }
        final Session next;
        try {
            next = recoverSession(new Remembered(old), transport, install, identity, relogin,
                    store, t.epoch, expectedRevision);
            if (next == null) return null;
            if (next.access.equals(old.access)) throw new JSONException("renewed access token");
        } catch (IOException | JSONException e) {
            synchronized (Rm64Online.class) {
                if (session == old && t.epoch == epoch) {
                    if (e instanceof Rm64OnlineHttp.Failure && ((Rm64OnlineHttp.Failure) e).status == 401)
                        saveAccount(store, new Remembered(old), "");
                    lastError = failure(e); expire();
                }
            }
            throw e;
        }
        synchronized (Rm64Online.class) {
            // A cancelled read still consumes a rotating refresh token: retain the new session,
            // but never publish its cancelled browse reply. Account changes cannot be overwritten.
            if (accountRevision(store) != expectedRevision) return null;
            Remembered account = new Remembered(next);
            saveAccount(store, account, account.refresh);
            if (t.epoch != epoch || session != old) return null;
            remembered = account;
            session = next; phase = "authenticated"; lastError = null; broadcast();
            resumeResults();
            return live(t) ? next : null;
        }
    }

    private static Session recoverSession(Remembered saved, Rm64OnlineHttp transport, String install,
            JSONObject identity, boolean relogin, Rm64OnlineAccount store, long expectedEpoch, long expectedRevision)
            throws IOException, JSONException {
        if (!relogin || saved.password == null) {
            try {
                Session next = new Session(transport.refresh(saved.refresh, install, identity),
                        saved.username, saved.password, saved.qq);
                if (!next.server.equals(saved.server) || !next.user.equals(saved.user)
                        || !next.sessionId.equals(saved.sessionId)) throw new JSONException("refreshed account");
                return next;
            } catch (Rm64OnlineHttp.Failure e) {
                if (saved.password == null || e.status != 401 || !("session_relogin_required".equals(e.code)
                        || "refresh_token_expired".equals(e.code))) throw e;
            }
        }
        // Re-check the selected account after the refresh request, before using the password.
        synchronized (Rm64Online.class) {
            if (accountStore != store || epoch != expectedEpoch || accountRevision(store) != expectedRevision)
                return null;
        }
        JSONObject result = transport.enter(saved.username, saved.password, saved.qq, install, identity);
        Session next = new Session(result, saved.username, saved.password, saved.qq);
        if (!next.server.equals(saved.server) || !next.user.equals(saved.user) || result.getBoolean("created"))
            throw new JSONException("relogged account");
        return next;
    }

    private static void expire() { clearCovers(); session = null; phase = "expired"; epoch++; broadcast(); }

    private static void logout(Ticket t, Session old, Rm64OnlineHttp transport) {
        // Logout is accepted locally before it is queued. Cancelling delivery must not
        // cancel revocation of the captured session or target a later account/origin.
        try {
            if (old != null) transport.logout(old.access);
            synchronized (Rm64Online.class) { if (live(t) && t.actionEpoch == epoch) reply(t, true, snapshot()); }
        } catch (IOException | JSONException e) {
            synchronized (Rm64Online.class) { if (live(t) && t.actionEpoch == epoch) reply(t, false, failure(e)); }
        }
    }

    private static void showLogin(Ticket t) {
        synchronized (Rm64Online.class) {
            if (!live(t) || loginTicket != t) return;
            Activity owner = activity;
            Dialog dialog = new Dialog(owner); loginDialog = dialog;
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout body = new LinearLayout(owner);
            body.setOrientation(LinearLayout.VERTICAL);
            int pad = (int) (24 * owner.getResources().getDisplayMetrics().density);
            body.setPadding(pad, pad, pad, pad);
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.rgb(12, 27, 48)); background.setCornerRadius(pad / 2f);
            background.setStroke(2, Color.rgb(194, 157, 76)); body.setBackground(background);
            TextView title = new TextView(owner); title.setText("RM64 · 在线登录");
            title.setTextColor(Color.rgb(234, 205, 139)); title.setTextSize(22); body.addView(title);
            EditText username = field(owner, body, "用户名", InputType.TYPE_CLASS_TEXT);
            EditText password = field(owner, body, "密码", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            password.setTransformationMethod(PasswordTransformationMethod.getInstance());
            password.setImeOptions(password.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
            EditText qq = field(owner, body, "QQ 号", InputType.TYPE_CLASS_NUMBER);
            if (remembered != null) { username.setText(remembered.username); qq.setText(remembered.qq); }
            TextView status = new TextView(owner); status.setTextColor(Color.rgb(234, 205, 139));
            status.setText("登录成功后，本机加密保存登录凭据"); body.addView(status);
            Button submit = new Button(owner); submit.setText("登录"); body.addView(submit);
            Button close = new Button(owner); close.setText("返回"); body.addView(close);
            for (Button button : new Button[]{submit, close}) {
                button.setTextColor(Color.rgb(234, 205, 139));
                GradientDrawable face = new GradientDrawable();
                face.setColor(Color.rgb(23, 45, 71)); face.setCornerRadius(pad / 3f);
                face.setStroke(1, Color.rgb(194, 157, 76)); button.setBackground(face);
            }
            close.setOnClickListener(v -> dialog.cancel());
            submit.setOnClickListener(v -> {
                String u = username.getText().toString().trim(), p = password.getText().toString();
                String q = qq.getText().toString().trim();
                if (u.isEmpty() || p.isEmpty() || q.isEmpty()) { status.setText("请填写用户名、密码和 QQ 号"); return; }
                synchronized (Rm64Online.class) {
                    if (!live(t) || loginTicket != t || "signing-in".equals(phase)) return;
                    phase = "signing-in"; lastError = null; broadcast();
                }
                password.setText(""); submit.setEnabled(false); status.setText("正在安全登录…");
                WORKER.execute(() -> signIn(t, u, p, q, dialog, submit, status));
            });
            // Standard Dialog/EditText dispatch lets the IME consume the first BACK;
            // the next BACK cancels this window without reaching the Cocos Activity.
            dialog.setOnCancelListener(d -> {
                synchronized (Rm64Online.class) {
                    if (!live(t) || loginTicket != t) return;
                    loginTicket = null; loginDialog = null;
                    phase = session == null ? "guest" : "authenticated"; broadcast();
                    reply(t, true, json("outcome", "cancelled"));
                }
            });
            ScrollView scroll = new ScrollView(owner); scroll.addView(body);
            dialog.setCanceledOnTouchOutside(false); dialog.setContentView(scroll);
            Window window = dialog.getWindow();
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.show();
            window.setLayout(Math.min(owner.getResources().getDisplayMetrics().widthPixels - 2 * pad,
                    (int) (480 * owner.getResources().getDisplayMetrics().density)), WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private static EditText field(Activity owner, LinearLayout body, String hint, int type) {
        EditText field = new EditText(owner); field.setSingleLine(true); field.setHint(hint);
        field.setInputType(type); field.setTextColor(Color.BLACK); field.setHintTextColor(Color.rgb(70, 80, 94));
        field.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        body.addView(field); return field;
    }

    private static void signIn(Ticket t, String username, String password, String qq,
            Dialog dialog, Button submit, TextView status) {
        Rm64OnlineHttp transport; String install; JSONObject identity;
        synchronized (Rm64Online.class) {
            if (!live(t) || loginTicket != t) return;
            // A failed/cancelled sign-in must not replace the live transport's verified Meta.
            transport = new Rm64OnlineHttp(origin); install = installationId; identity = installed;
        }
        try {
            Rm64OnlineHttp.Meta nextMeta = transport.meta();
            synchronized (Rm64Online.class) {
                if (!live(t) || loginTicket != t) return;
            }
            Session next = new Session(transport.enter(username, password, qq, install, identity), username, password, qq);
            if (!next.server.equals(nextMeta.serverId)) throw new JSONException("server identity");
            synchronized (Rm64Online.class) {
                if (!live(t) || loginTicket != t) return;
                if (remembered != null && (!remembered.server.equals(next.server) || !remembered.user.equals(next.user))) {
                    accountStore.clear();
                    accountRevisions.put(accountStore.scope, accountRevision(accountStore) + 1);
                    remembered = null;
                }
                clearCovers();
                session = next; http = transport; meta = nextMeta; epoch++; phase = "authenticated"; lastError = null;
                remember(next);
                if (PROD.equals(origin)) Log.i(TAG, "RM64_ONLINE_AUTH origin=production outcome=authenticated");
                loginTicket = null; loginDialog = null; broadcast();
                resumeResults();
                reply(t, true, json("outcome", "authenticated", "state", snapshot()));
            }
            UI.post(dialog::dismiss);
        } catch (IOException | JSONException e) {
            synchronized (Rm64Online.class) {
                if (!live(t) || loginTicket != t) return;
                phase = session == null ? "guest" : "authenticated"; lastError = failure(e); broadcast();
                final String message = lastError.optString("message");
                UI.post(() -> {
                    synchronized (Rm64Online.class) {
                        if (!live(t) || loginTicket != t) return;
                        submit.setEnabled(true); status.setText(message);
                    }
                });
            }
        }
    }
}
