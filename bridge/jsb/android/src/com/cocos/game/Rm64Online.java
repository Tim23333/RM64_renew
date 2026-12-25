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

import com.cocos.game.Rm64OnlineCovers.CoverEntry;
import com.cocos.game.Rm64OnlineCredentials.Remembered;
import com.cocos.game.Rm64OnlineCredentials.Session;
import com.cocos.game.Rm64OnlineRequests.Ticket;
import static com.cocos.game.Rm64OnlineRequests.error;
import static com.cocos.game.Rm64OnlineRequests.failure;
import static com.cocos.game.Rm64OnlineRequests.json;
import static com.cocos.game.Rm64OnlineRequests.required;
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
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Collections;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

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
    private static final Rm64OnlineCovers covers = new Rm64OnlineCovers();
    private static final Rm64OnlineRequests requests = new Rm64OnlineRequests();
    private static Activity activity;
    private static boolean stateSubscribed;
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
    private static Session session;
    private static final Rm64OnlineCredentials credentials = new Rm64OnlineCredentials();
    private static Rm64OnlineAccount accountStore;
    private static Remembered remembered;
    private static JSONObject accountStorageError;
    private static JSONObject lastError;
    private static Ticket loginTicket;
    private static Dialog loginDialog;
    private static Rm64OnlineResultOutbox resultOutbox;

    private Rm64Online() {}

    static final class PlayAccess extends Rm64PkAccess {
        final String productIdentity;
        private final long authEpoch, activityGeneration;

        PlayAccess() throws JSONException {
            super(activity.getApplicationContext(), http, meta, session.server, session.user,
                    installed.getString("clientVersion"), Rm64Online.installationId);
            productIdentity = installed.toString();
            authEpoch = epoch;
            activityGeneration = generation;
        }

        @Override void reconcilePkWallet() {
            PK_WORKER.execute(() -> {
                try { Rm64PkAdmission.reconcile(this); }
                catch (IOException | JSONException failure) { Log.w(TAG, "PK 钱包有待确认回执"); }
            });
        }

        @Override String access() throws IOException {
            synchronized (Rm64Online.class) {
                if (activity == null || session == null || authEpoch != epoch || activityGeneration != generation
                        || !server.equals(session.server) || !user.equals(session.user)) {
                    throw new IOException("在线开局账号或连接已改变");
                }
                return session.access;
            }
        }

        Rm64OnlineResults results() {
            return new Rm64OnlineResults(Rm64Online.class, this, productIdentity, outbox(context), claiming -> {
                if (claiming && !"authenticated".equals(phase)) throw new IOException("在线成绩账号未就绪");
                access();
                return new Rm64OnlineResultOutbox.Owner(server, user, session.sessionId, authEpoch);
            });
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
        RESULT_WORKER.execute(() -> {
            try {
                play.access();
                play.results().sync();
            } catch (IOException | JSONException | RuntimeException failure) {
                Log.w(TAG, "RM64_ONLINE_RESULT sync=deferred kind=" + failure.getClass().getSimpleName());
            }
        });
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
        owner.reconcilePkWallet();
    }

    public static synchronized String state() {
        // NativeOnlinePort installs its listeners before this first read. A restore
        // under the same lock is either in this snapshot or in a later broadcast.
        stateSubscribed = activity != null;
        return snapshot().toString();
    }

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
        if (!stateSubscribed || activity == null) return;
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
            accountStorageError = credentials.storageError(accountStore);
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
        requests.cancelAll(); cancelLogin();
        epoch++; generation++;
        endpointReady = true;
        origin = endpoint.origin; serverHost = endpoint.host; serverPort = endpoint.port;
        session = null; meta = null; remembered = null; accountStorageError = null; lastError = null;
        http = new Rm64OnlineHttp(origin);
        accountStore = new Rm64OnlineAccount(activity.getNoBackupFilesDir(), origin, installationId);
        accountStorageError = credentials.storageError(accountStore);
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
        requests.cancelAll(); loginTicket = null; generation++;
        Dialog old = loginDialog; loginDialog = null;
        if (old != null) UI.post(old::dismiss);
        stateSubscribed = false;
        activity = null;
        // A rotating refresh can finish while the Activity is recreated.
        if (!"refreshing".equals(phase)) phase = session == null ? "guest" : "authenticated";
    }

    // Bind the confirmation to the selected server and installed APK only. No account or session needed.
    static synchronized Rm64DiagnosticUpload diagnosticTarget(Activity owner) throws IOException, JSONException {
        if (activity != owner || !endpointReady || installed == null) throw new IOException("请先检查联网服务器设置");
        return new Rm64DiagnosticUpload(origin, installed);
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
        final Ticket t = requests.register(op, payload, generation);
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
            try { credentials.clear(accountStore); }
            catch (IOException e) {
                fail(t, "local", "account_storage_failed", "无法删除本机保存的账号，请重试"); return;
            }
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
        Ticket t = requests.cancel(id);
        if (t == null) return;
        if (loginTicket == t) {
            cancelLogin(); phase = session == null ? "guest" : "authenticated"; broadcast();
        }
    }

    private static void cancelLogin() {
        if (loginTicket != null) {
            requests.cancel(loginTicket.id); loginTicket = null;
        }
        Dialog old = loginDialog; loginDialog = null;
        if (old != null) UI.post(old::dismiss);
    }

    private static boolean live(Ticket t) {
        return activity != null && requests.live(t, generation);
    }

    private static void clearCovers() {
        requests.cancelCovers();
        covers.clear();
    }

    private static void queueCover(Ticket t) {
        final String key;
        try { key = required(t.request, "coverKey"); }
        catch (JSONException e) { fail(t, "local", "invalid_cover_key", "缺少封面引用"); return; }
        CoverEntry entry = covers.lookup(key);
        if (entry == null || entry.epoch != epoch || entry.generation != generation) {
            fail(t, "local", "cover_ref_unavailable", "封面引用已失效，请重新读取曲目"); return;
        }
        try {
            t.cancelTransfer = covers.enqueue(transfer -> fetchCover(t, entry, transfer));
        } catch (RejectedExecutionException e) {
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
            cache = Rm64OnlineCovers.cache(cacheRoot, origin, installationId, session.server, session.user);
        }
        try {
            String cover = entry.fetch(access, cache, transfer);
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
            synchronized (Rm64Online.class) { t.cancelTransfer = null; }
        }
    }

    private static String coverLogKey(String key) {
        return key.matches("[A-Za-z0-9._:-]{1,160}") ? key : "opaque";
    }

    private static void reply(Ticket t, boolean ok, JSONObject data) {
        long replyEpoch = t.replyEpoch(epoch);
        String payload = json("op", t.op, "requestId", t.id, "epoch", replyEpoch,
                "ok", ok, ok ? "data" : "error", data).toString();
        CocosHelper.runOnGameThread(() -> {
            synchronized (Rm64Online.class) {
                if (activity == null || !requests.complete(t, generation, epoch, replyEpoch, ok)) return;
                JsbBridge.sendToScript("RM64_ONLINE_REPLY", payload);
            }
        });
    }

    private static void fail(Ticket t, String origin, String code, String message) {
        reply(t, false, error(origin, code, message));
    }
    private static void resultPage(Ticket t) {
        try {
            final PlayAccess play;
            synchronized (Rm64Online.class) {
                if (!live(t) || t.epoch != epoch) return;
                play = capturePlay(t.epoch);
            }
            final Rm64OnlineResults results = play.results();
            JSONObject payload;
            if ("outbox".equals(t.op)) {
                payload = results.pending(t.request);
            } else {
                String run = required(t.request, "runId");
                Rm64OnlineResultOutbox.Snapshot row = results.read(run);
                if (row == null || row.body.isEmpty()) {
                    synchronized (Rm64Online.class) {
                        if (live(t) && epoch == t.epoch) fail(t, "local", "result_unavailable", "本账号没有这条待上传成绩");
                    }
                    return;
                }
                synchronized (Rm64Online.class) { if (!live(t) || epoch != t.epoch) return; }
                if (row.revision == t.request.getLong("revision") && Rm64OnlineResultOutbox.manuallyRetryable(row)) {
                    row = results.retry(row);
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
                    covers.remember(t.op, result, returnedCovers, transport, capabilities, epoch, generation, PROD.equals(origin));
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
                            new PlayAccess().reconcilePkWallet();
                            break;
                        case "pkMatch":
                            JSONObject pkMatch = result.getJSONObject("match");
                            if (pkMatch.getString("state").matches("completed|cancelled|no_contest|timeout")) {
                                PlayAccess pkOwner = new PlayAccess();
                                Rm64PkRun.acknowledgeMatch(pkOwner, pkMatch.getString("id"));
                                pkOwner.reconcilePkWallet();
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

    private static synchronized boolean selected(Rm64OnlineAccount store, long expectedEpoch, long revision) {
        return accountStore == store && epoch == expectedEpoch && credentials.revision(store) == revision;
    }

    private static void queueRestore() {
        Rm64OnlineAccount store = accountStore;
        Rm64OnlineHttp transport = http;
        String install = installationId;
        JSONObject identity = installed;
        long expectedEpoch = epoch, expectedRevision = credentials.revision(store);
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
            Session next = Rm64OnlineCredentials.recover(saved, transport, install, identity, false,
                    () -> selected(store, expectedEpoch, expectedRevision));
            if (next == null) return;
            synchronized (Rm64Online.class) {
                if (credentials.revision(store) != expectedRevision) return;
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
                if (credentials.revision(store) != expectedRevision) return;
                if (e instanceof Rm64OnlineHttp.Failure && ((Rm64OnlineHttp.Failure) e).status == 401)
                    saveAccount(store, saved, "");
                if (accountStore != store || epoch != expectedEpoch) return;
                lastError = Rm64OnlineRequests.loginFailure("恢复登录", e); phase = "expired";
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
        credentials.save(store, account, refresh);
        if (accountStore != null && accountStore.scope.equals(store.scope))
            accountStorageError = credentials.storageError(store);
    }

    private static Session renew(Ticket t, Session old, Rm64OnlineHttp transport, boolean relogin)
            throws IOException, JSONException {
        String install; JSONObject identity; Rm64OnlineAccount store; long expectedRevision;
        synchronized (Rm64Online.class) {
            if (!live(t) || t.epoch != epoch || session != old) return null;
            phase = "refreshing"; broadcast(); install = installationId; identity = installed;
            store = accountStore; expectedRevision = credentials.revision(store);
        }
        final Session next;
        try {
            next = Rm64OnlineCredentials.recover(new Remembered(old), transport, install, identity, relogin,
                    () -> selected(store, t.epoch, expectedRevision));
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
            if (credentials.revision(store) != expectedRevision) return null;
            Remembered account = new Remembered(next);
            saveAccount(store, account, account.refresh);
            if (t.epoch != epoch || session != old) return null;
            remembered = account;
            session = next; phase = "authenticated"; lastError = null; broadcast();
            resumeResults();
            return live(t) ? next : null;
        }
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
                if (!q.matches("[1-9][0-9]{4,19}")) { status.setText("QQ 号须为 5 至 20 位数字，首位不能为 0"); return; }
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
        String step = "服务器信息";
        try {
            Rm64OnlineHttp.Meta nextMeta = transport.meta();
            synchronized (Rm64Online.class) {
                if (!live(t) || loginTicket != t) return;
            }
            step = "登录认证";
            JSONObject reply = transport.enter(username, password, qq, install, identity, () -> {
                synchronized (Rm64Online.class) { return live(t) && loginTicket == t; }
            });
            step = "会话校验";
            Session next = new Session(reply, username, password, qq);
            if (!next.server.equals(nextMeta.serverId)) throw new JSONException("server identity");
            synchronized (Rm64Online.class) {
                if (!live(t) || loginTicket != t) return;
                if (remembered != null && (!remembered.server.equals(next.server) || !remembered.user.equals(next.user))) {
                    accountStore.clear();
                    credentials.advance(accountStore);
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
                phase = session == null ? "guest" : "authenticated";
                lastError = Rm64OnlineRequests.loginFailure(step, e); broadcast();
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
