package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import static com.cocos.game.Rm64OnlineRequests.error;
import static com.cocos.game.Rm64OnlineRequests.json;
import static com.cocos.game.Rm64OnlineRequests.required;

/** Origin-scoped account records. The controller owns lifecycle and serializes local mutations. */
final class Rm64OnlineCredentials {
    private final Map<String, Long> accountRevisions = new HashMap<>();
    private final Map<String, JSONObject> storageErrors = new HashMap<>();

    static final class Session {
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

    static final class Remembered {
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

    long revision(Rm64OnlineAccount store) {
        return accountRevisions.getOrDefault(store.scope, 0L);
    }

    void advance(Rm64OnlineAccount store) {
        accountRevisions.put(store.scope, revision(store) + 1);
    }

    void clear(Rm64OnlineAccount store) throws IOException {
        store.clear();
        advance(store);
        storageErrors.remove(store.scope);
    }

    JSONObject storageError(Rm64OnlineAccount store) {
        return storageErrors.get(store.scope);
    }

    void save(Rm64OnlineAccount store, Remembered account, String refresh) {
        try {
            store.write(account.record(refresh));
            storageErrors.remove(store.scope);
        } catch (IOException | GeneralSecurityException e) {
            storageErrors.put(store.scope, error("local", "account_storage_failed", "本机账号保存失败，下次启动可能需要重新登录"));
        }
    }

    static Session recover(Remembered saved, Rm64OnlineHttp transport, String install,
            JSONObject identity, boolean relogin, BooleanSupplier stillSelected)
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
        if (!stillSelected.getAsBoolean()) return null;
        JSONObject result = transport.enter(saved.username, saved.password, saved.qq, install, identity);
        Session next = new Session(result, saved.username, saved.password, saved.qq);
        if (!next.server.equals(saved.server) || !next.user.equals(saved.user) || result.getBoolean("created"))
            throw new JSONException("relogged account");
        return next;
    }
}
