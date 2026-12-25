package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;

import static com.cocos.game.HttpCoverTest.*;

public final class RememberedOnlineLoginTest {
    private static final String PASSWORD = "fixture-only-password";
    private static final String REENTERED_SESSION = "00000000-0000-0000-0000-000000000066";
    private static final String ROTATED_REFRESH = repeat('d', 43);
    private static final String REFRESH_PATH = "/api/v2/auth/refresh", ENTER_PATH = "/api/v2/auth/enter";
    private static final long EPOCH = 17;
    private static final Class<?> REMEMBERED;
    private static final Class<?> SESSION;
    private static final Method RECOVER;

    static {
        try {
            REMEMBERED = Class.forName("com.cocos.game.Rm64Online$Remembered");
            SESSION = Class.forName("com.cocos.game.Rm64Online$Session");
            RECOVER = Rm64Online.class.getDeclaredMethod("recoverSession", REMEMBERED, Rm64OnlineHttp.class,
                    String.class, JSONObject.class, boolean.class, Rm64OnlineAccount.class, long.class, long.class);
            RECOVER.setAccessible(true);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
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
        json("/api/v1/meta", meta());
        client.meta();

        JSONObject original = stored(newSession(session(), PASSWORD));
        check(PASSWORD.equals(original.getString("password")), "manual login records password in private native data");
        Object saved = read(original);
        setControllerField("remembered", saved);
        String exposed = Rm64Online.state();
        check("alice".equals(new JSONObject(exposed).getJSONObject("auth").getString("username")),
                "JS snapshot has current remembered account");
        check(!exposed.contains(PASSWORD) && !exposed.contains(REFRESH), "JS snapshot excludes secrets");

        test("cold refresh rotates token and preserves remembered password", () -> {
            ip();
            json(REFRESH_PATH, session().put("refreshToken", ROTATED_REFRESH));
            Object fresh = recover(saved, client, false, store);
            JSONObject rotated = stored(fresh);
            check(VERSION.equals(rotated.getString("sessionId")), "refresh keeps session Id");
            check(ROTATED_REFRESH.equals(rotated.getString("refresh")), "new refresh token persisted");
            check(PASSWORD.equals(rotated.getString("password")), "new record keeps credentials");
            check(!new JSONObject(last.sent.toString("UTF-8")).has("password"), "ordinary refresh sends no password");
        });

        test("old saved row continues refresh yet cannot invent missing password", () -> {
            JSONObject old = new JSONObject(original.toString());
            old.remove("password");
            Object legacy = read(old);
            ip();
            json(REFRESH_PATH, session().put("refreshToken", ROTATED_REFRESH));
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

    private static Object newSession(JSONObject reply, String password) throws Exception {
        Constructor<?> constructor = SESSION.getDeclaredConstructor(JSONObject.class, String.class, String.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(reply, "alice", password, "12345");
    }

    private static JSONObject stored(Object session) throws Exception {
        Constructor<?> constructor = REMEMBERED.getDeclaredConstructor(SESSION);
        constructor.setAccessible(true);
        Method record = REMEMBERED.getDeclaredMethod("record", String.class);
        record.setAccessible(true);
        Field refresh = SESSION.getDeclaredField("refresh");
        refresh.setAccessible(true);
        return (JSONObject) record.invoke(constructor.newInstance(session), refresh.get(session));
    }

    private static Object read(JSONObject record) throws Exception {
        Constructor<?> constructor = REMEMBERED.getDeclaredConstructor(JSONObject.class);
        constructor.setAccessible(true);
        return constructor.newInstance(new JSONObject(record.toString()));
    }

    private static Object recover(Object saved, Rm64OnlineHttp client, boolean relogin, Rm64OnlineAccount store) throws Exception {
        try {
            return RECOVER.invoke(null, saved, client, ID, installed(), relogin, store, EPOCH, 0L);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw e;
        }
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
        json(ENTER_PATH, response);
    }

    private static JSONObject reentered() throws Exception {
        return session().put("sessionId", REENTERED_SESSION).put("refreshToken", ROTATED_REFRESH).put("accessToken", repeat('e', 43));
    }
}
