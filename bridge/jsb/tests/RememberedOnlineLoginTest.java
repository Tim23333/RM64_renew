package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import org.json.JSONArray;
import com.cocos.game.Rm64OnlineCredentials.Session;
import com.cocos.game.Rm64OnlineCredentials.Remembered;
import com.cocos.lib.CocosHelper;
import com.cocos.lib.JsbBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;

import static com.cocos.game.Rm64OnlineRequests.json;

public final class RememberedOnlineLoginTest {
    private static final String PASSWORD = "fixture-only-password";
    private static final String REENTERED_SESSION = "00000000-0000-0000-0000-000000000066";
    private static final String ROTATED_REFRESH = repeat('d', 43);
    private static final String REFRESH_PATH = "/api/v2/auth/refresh", ENTER_PATH = "/api/v2/auth/enter";
    private static final long EPOCH = 17;
    private static final String ROOT = "http://127.0.0.1:18762";
    private static final String ID = "00000000-0000-4000-8000-000000000001";
    private static final String VERSION = "00000000-0000-4000-8000-000000000002";
    private static final String SONG = "00000000-0000-4000-8000-000000000003";
    private static final String REFRESH = repeat('r', 43);
    private static final Queue<Response> responses = new ArrayDeque<>();
    private static Connection last;
    private static int passed;

    private interface Action { void run() throws Exception; }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void test(String label, Action action) throws Exception {
        action.run();
        check(responses.isEmpty(), "unused reply in " + label);
        passed++;
    }

    private static void fails(String code, Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("missing expected rejection");
        } catch (Rm64OnlineHttp.Failure expected) {
            check(code.equals(expected.code), "wrong failure code");
        }
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static final class Response {
        final String path, body;
        int status = 200;
        java.io.IOException connectionError;
        Response(String path, String body) { this.path = path; this.body = body; }
    }

    private static final class Connection extends HttpURLConnection {
        final Response reply = responses.remove();
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();

        Connection(URL url) {
            super(url);
            check(url.toString().equals(ROOT + reply.path), "unexpected request");
            last = this;
        }
        @Override public void disconnect() {}
        @Override public void connect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() throws java.io.IOException {
            if (reply.connectionError != null) throw reply.connectionError;
            check(!getInstanceFollowRedirects() && !getUseCaches(), "auth redirects and caching disabled");
            check(getRequestProperty("Authorization") == null, "no bearer on authentication");
            check("identity".equals(getRequestProperty("Accept-Encoding")), "wire encoding");
            return reply.status;
        }
        @Override public ByteArrayOutputStream getOutputStream() { return sent; }
        @Override public String getContentType() { return "application/json"; }
        @Override public ByteArrayInputStream getInputStream() {
            return new ByteArrayInputStream(reply.body.getBytes(StandardCharsets.UTF_8));
        }
        @Override public ByteArrayInputStream getErrorStream() { return getInputStream(); }
    }

    private static void response(String path, JSONObject body) {
        responses.add(new Response(path, body.toString()));
    }

    private static void ip() {
        response("/api/v2/auth/ip", json("serverId", ID, "observedIpSource", "peer", "observedIp", "127.0.0.1"));
    }

    private static JSONObject meta() {
        JSONObject policy = json("authProtocolVersion", 2, "protocolVersion", 1, "requireHttps", true,
                "allowInsecureTls", false, "qqRequiredForV2", true, "identityVerification", "client-reported",
                "gameOrigin", ROOT, "identityMode", "required", "qqMode", "required", "channel", "development",
                "mediaMode", "required", "policyRevision", 1, "mediaLeaseUrl", "/api/v2/media/leases");
        for (String path : new String[]{"ip", "enter", "refresh", "me"}) policy.put(path + "Url", "/api/v2/auth/" + path);
        return json("protocolVersion", 1, "supportedProtocolVersions", new JSONArray().put(1),
                "serverId", ID, "serverTime", "2026-01-01T00:00:00Z", "authV2", policy,
                "catalog", json("slots", new JSONArray()), "capabilities", new JSONArray(Arrays.asList(
                        "auth.enter", "auth.refresh", "auth.logout", "me", "auth.enter.v2", "auth.refresh.v2")));
    }

    private static JSONObject installed() {
        return json("packageName", "com.rmengine64.dev", "clientVersion", "0.029", "clientVersionCode", 29,
                "signingCertSha256", repeat('a', 64));
    }

    private static JSONObject session() {
        return json("serverId", ID, "sessionId", VERSION, "accessToken", repeat('a', 43), "refreshToken", REFRESH,
                "user", json("id", ID, "displayName", "Alice", "username", "alice"),
                "accessExpiresAt", "2026-01-01T01:00:00Z", "refreshExpiresAt", "2026-02-01T00:00:00Z",
                "tokenType", "Bearer", "authProtocolVersion", 2, "clientReportedIp", "127.0.0.1",
                "clientIdentity", installed().put("verification", "client-reported"),
                "qqBinding", json("status", "bound", "qqNumber", "12345", "verificationMethod", "self_declared"),
                "accountAction", "logged_in", "created", false);
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "http".equals(protocol) ? new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) { return new Connection(url); }
            @Override protected URLConnection openConnection(URL url, Proxy proxy) { return openConnection(url); }
        } : null);

        Rm64OnlineAccount store = new Rm64OnlineAccount(new File(args[0]), ROOT, ID);
        setControllerField("accountStore", store);
        setControllerField("epoch", EPOCH);
        Rm64OnlineHttp client = new Rm64OnlineHttp(ROOT);
        response("/api/v1/meta", meta());
        client.meta();

        test("optional IP observation timeout sends explicit null in login", () -> {
            Response offline = new Response("/api/v2/auth/ip", "");
            offline.connectionError = new java.net.SocketTimeoutException();
            responses.add(offline);
            response(ENTER_PATH, session().put("clientReportedIp", JSONObject.NULL));
            client.enter("alice", PASSWORD, "12345", ID, installed());
            check(new JSONObject(last.sent.toString("UTF-8")).get("clientReportedIp") == JSONObject.NULL,
                    "missing observation must be a JSON null, not an omitted field");
        });
        test("optional IP upstream error on refresh still requires a matching echo", () -> {
            error("/api/v2/auth/ip", 503, "temporarily_unavailable");
            response(REFRESH_PATH, session().put("refreshToken", ROTATED_REFRESH).put("clientReportedIp", JSONObject.NULL));
            client.refresh(REFRESH, ID, installed());
            check(new JSONObject(last.sent.toString("UTF-8")).isNull("clientReportedIp"), "refresh sent null");
            error("/api/v2/auth/ip", 502, "bad_gateway");
            response(ENTER_PATH, session());
            fails("invalid_session", () -> client.enter("alice", PASSWORD, "12345", ID, installed()));
        });
        test("IP observation cannot mask identity, TLS, admission or cancellation failures", () -> {
            response("/api/v2/auth/ip", json("serverId", REENTERED_SESSION));
            fails("server_identity_changed", () -> client.enter("alice", PASSWORD, "12345", ID, installed()));
            error("/api/v2/auth/ip", 403, "app_certificate_mismatch");
            fails("app_certificate_mismatch", () -> client.enter("alice", PASSWORD, "12345", ID, installed()));
            Response tls = new Response("/api/v2/auth/ip", "");
            tls.connectionError = new javax.net.ssl.SSLHandshakeException("secret");
            responses.add(tls);
            try {
                client.enter("alice", PASSWORD, "12345", ID, installed());
                throw new AssertionError("TLS error accepted");
            } catch (javax.net.ssl.SSLHandshakeException expected) {
                JSONObject problem = Rm64OnlineRequests.loginFailure("登录认证", expected);
                check("tls_failed".equals(problem.getString("code")) && !problem.toString().contains("secret"), "TLS detail leaked");
            }
            ip();
            fails("request_cancelled", () -> client.enter("alice", PASSWORD, "12345", ID, installed(), () -> false));
        });
        test("login feedback includes stage and sanitized error code", () -> {
            JSONObject issue = Rm64OnlineRequests.loginFailure("登录认证", new Rm64OnlineHttp.Failure(409, "account_qq_mismatch"));
            String message = issue.getString("message");
            check(message.contains("409") && message.contains("登录认证") && message.contains("QQ")
                    && message.contains("account_qq_mismatch"), "login error context");
            check(!Rm64OnlineRequests.loginFailure("登录认证", new Rm64OnlineHttp.Failure(400, "secret=value"))
                    .toString().contains("secret"), "untrusted code leaked");
        });

        JSONObject original = stored(new Session(session(), "alice", PASSWORD, "12345"));
        check(PASSWORD.equals(original.getString("password")), "manual login records password in private native data");
        Remembered saved = new Remembered(original);
        test("guest restore before script subscription", () -> startup(null));
        test("remembered account restoring during subscription", () -> startup(saved));
        setControllerField("remembered", saved);
        String exposed = Rm64Online.state();
        check("alice".equals(new JSONObject(exposed).getJSONObject("auth").getString("username")),
                "JS snapshot has current remembered account");
        check(!exposed.contains(PASSWORD) && !exposed.contains(REFRESH), "JS snapshot excludes secrets");

        test("cold refresh rotates token and preserves remembered password", () -> {
            ip();
            response(REFRESH_PATH, session().put("refreshToken", ROTATED_REFRESH));
            Session fresh = recover(saved, client, false, store);
            JSONObject rotated = stored(fresh);
            check(VERSION.equals(rotated.getString("sessionId")), "refresh keeps session Id");
            check(ROTATED_REFRESH.equals(rotated.getString("refresh")), "new refresh token persisted");
            check(PASSWORD.equals(rotated.getString("password")), "new record keeps credentials");
            check(!new JSONObject(last.sent.toString("UTF-8")).has("password"), "ordinary refresh sends no password");
        });

        test("old saved row continues refresh yet cannot invent missing password", () -> {
            JSONObject old = new JSONObject(original.toString());
            old.remove("password");
            Remembered legacy = new Remembered(old);
            ip();
            response(REFRESH_PATH, session().put("refreshToken", ROTATED_REFRESH));
            check(!stored(recover(legacy, client, false, store)).has("password"), "old record remains readable");
            refreshError(401, "session_relogin_required");
            fails("session_relogin_required", () -> recover(legacy, client, false, store));
        });

        for (String code : new String[]{"session_relogin_required", "refresh_token_expired"}) {
            test("cold exact reason " + code + " reenters same account", () -> {
                refreshError(401, code);
                enter(reentered());
                JSONObject rotated = stored(recover(saved, client, false, store));
                check(REENTERED_SESSION.equals(rotated.getString("sessionId")), "new same-account session");
                JSONObject sent = new JSONObject(last.sent.toString("UTF-8"));
                check(PASSWORD.equals(sent.getString("password")) && "alice".equals(sent.getString("username"))
                        && "12345".equals(sent.getString("qqNumber")), "captured local credentials used once");
                check(sent.getInt("clientVersionCode") == 29, "relogin reports current installed identity");
            });
        }

        test("live explicit relogin issues enter directly", () -> {
            enter(reentered());
            check(REENTERED_SESSION.equals(stored(recover(saved, client, true, store)).getString("sessionId")),
                    "runtime reuses the saved password");
        });

        test("revoked token, conflict, access denial and transient failure never submit password", () -> {
            for (String code : new String[]{"session_revoked", "invalid_refresh_token", "refresh_token_reused", "installation_mismatch"}) {
                refreshError(401, code);
                fails(code, () -> recover(saved, client, false, store));
            }
            refreshError(403, "app_version_not_allowed");
            fails("app_version_not_allowed", () -> recover(saved, client, false, store));
            refreshError(503, "temporarily_unavailable");
            fails("temporarily_unavailable", () -> recover(saved, client, false, store));
        });

        test("wrong password does not loop or fall back again", () -> {
            refreshError(401, "session_relogin_required");
            ip();
            error(ENTER_PATH, 401, "username_taken_password_incorrect");
            fails("username_taken_password_incorrect", () -> recover(saved, client, false, store));
        });

        test("relogin rejects a different user on the same service", () -> {
            JSONObject replacement = reentered();
            replacement.getJSONObject("user").put("id", SONG);
            enter(replacement);
            try {
                recover(saved, client, true, store);
                throw new AssertionError("different account returned from automatic login");
            } catch (JSONException expected) {
                check("relogged account".equals(expected.getMessage()), "owner must match saved account");
            }
        });

        test("account or origin changed before fallback blocks password request", () -> {
            setControllerField("epoch", EPOCH + 1);
            refreshError(401, "session_relogin_required");
            check(recover(saved, client, false, store) == null, "stale account epoch aborts after refresh");
            setControllerField("epoch", EPOCH);
            setControllerField("accountStore", new Rm64OnlineAccount(new File(args[0]), "https://test.invalid", ID));
            check(recover(saved, client, true, store) == null, "stale origin aborts before direct enter");
            setControllerField("accountStore", store);
        });

        System.out.println("PASS_RM64_REMEMBERED_ONLINE_LOGIN " + passed);
    }

    private static JSONObject stored(Session session) {
        return new Remembered(session).record(session.refresh);
    }

    private static void startup(Remembered saved) throws Exception {
        android.app.Activity owner = new android.app.Activity();
        setControllerField("activity", owner);
        setControllerField("remembered", saved);
        String initial = saved == null ? "guest" : "refreshing";
        setControllerField("phase", initial);
        Method broadcast = Rm64Online.class.getDeclaredMethod("broadcast");
        broadcast.setAccessible(true);
        broadcast.invoke(null);
        check(CocosHelper.tasks.isEmpty(), "no events queued before listeners exist");
        JSONObject first = new JSONObject(Rm64Online.state()).getJSONObject("auth");
        check(initial.equals(first.getString("phase")), "first read captures pre-bind state");
        check(first.has("username") == (saved != null), "initial account identity");

        String next = saved == null ? "signing-in" : "authenticated";
        setControllerField("phase", next);
        setControllerField("epoch", EPOCH + 1);
        broadcast.invoke(null);
        CocosHelper.tasks.remove().run();
        JSONObject event = new JSONObject(JsbBridge.events.remove()).getJSONObject("auth");
        check(next.equals(event.getString("phase")), "subsequent updates reach the script");
        broadcast.invoke(null);
        Rm64Online.detach(owner);
        CocosHelper.tasks.remove().run();
        check(JsbBridge.events.isEmpty(), "queued event from detached activity discarded");
        setControllerField("epoch", EPOCH);
    }

    private static Session recover(Remembered saved, Rm64OnlineHttp client, boolean relogin, Rm64OnlineAccount store)
            throws Exception {
        Method selected = Rm64Online.class.getDeclaredMethod("selected", Rm64OnlineAccount.class, long.class, long.class);
        selected.setAccessible(true);
        return Rm64OnlineCredentials.recover(saved, client, ID, installed(), relogin, () -> {
            try { return (Boolean) selected.invoke(null, store, EPOCH, 0L); }
            catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        });
    }

    private static void setControllerField(String name, Object value) throws Exception {
        Field field = Rm64Online.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    private static void refreshError(int status, String code) throws Exception {
        ip();
        error(REFRESH_PATH, status, code);
    }

    private static void error(String path, int status, String code) {
        Response reply = new Response(path, new JSONObject().put("error", new JSONObject().put("code", code)).toString());
        reply.status = status;
        responses.add(reply);
    }

    private static void enter(JSONObject response) throws Exception {
        ip();
        response(ENTER_PATH, response);
    }

    private static JSONObject reentered() throws Exception {
        return session().put("sessionId", REENTERED_SESSION).put("refreshToken", ROTATED_REFRESH).put("accessToken", repeat('e', 43));
    }
}
