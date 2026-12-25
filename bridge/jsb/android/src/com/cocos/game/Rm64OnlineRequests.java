package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Ticket ownership and wire replies. The controller serializes access with its activity lifecycle. */
final class Rm64OnlineRequests {
    private final Map<String, Ticket> tickets = new HashMap<>();
    private BigInteger lastTicket = BigInteger.ZERO;

    static final class Ticket {
        final String id, op;
        final long epoch, generation;
        final JSONObject request;
        private boolean cancelled, delivered;
        long actionEpoch;
        Runnable cancelTransfer;
        Ticket(String op, JSONObject request, long generation) throws JSONException {
            this.id = request.getString("requestId");
            if (!id.matches("[1-9][0-9]*")) throw new JSONException("requestId");
            this.op = op; this.request = request; this.epoch = request.getLong("epoch");
            this.generation = generation;
        }

        private void cancel() {
            cancelled = true;
            if (cancelTransfer != null) cancelTransfer.run();
        }

        long replyEpoch(long current) {
            return changesIdentity() ? current : epoch;
        }

        private boolean changesIdentity() {
            return "openLogin".equals(op) || "logout".equals(op);
        }
    }

    Ticket register(String op, String payload, long generation) {
        final Ticket t;
        try { t = new Ticket(op, new JSONObject(payload), generation); }
        catch (JSONException e) { throw new IllegalArgumentException("Invalid online ticket"); }
        if (tickets.containsKey(t.id)) throw new IllegalArgumentException("Duplicate online ticket");
        BigInteger number = new BigInteger(t.id);
        if (number.compareTo(lastTicket) <= 0) throw new IllegalArgumentException("Reused online ticket");
        lastTicket = number;
        tickets.put(t.id, t);
        return t;
    }

    boolean live(Ticket t, long generation) {
        return !t.cancelled && !t.delivered && t.generation == generation && tickets.get(t.id) == t;
    }

    boolean complete(Ticket t, long generation, long epoch, long replyEpoch, boolean ok) {
        if (!live(t, generation)) return false;
        tickets.remove(t.id);
        if (replyEpoch != epoch && (ok || t.changesIdentity())) return false;
        t.delivered = true;
        return true;
    }

    Ticket cancel(String id) {
        Ticket t = tickets.remove(id);
        if (t != null) t.cancel();
        return t;
    }

    void cancelAll() {
        for (Ticket t : tickets.values()) t.cancel();
        tickets.clear();
    }

    void cancelCovers() {
        Iterator<Ticket> pending = tickets.values().iterator();
        while (pending.hasNext()) {
            Ticket t = pending.next();
            if (!"cover".equals(t.op)) continue;
            t.cancel();
            pending.remove();
        }
    }

    static String required(JSONObject data, String key) throws JSONException {
        String value = data.getString(key);
        if (value.isEmpty()) throw new JSONException(key);
        return value;
    }

    static JSONObject json(Object... fields) {
        JSONObject value = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) value.put((String) fields[i], fields[i + 1]);
        } catch (JSONException e) { throw new IllegalStateException("Invalid internal JSON", e); }
        return value;
    }

    static JSONObject error(String origin, String code, String message) {
        return json("origin", origin, "code", code, "message", message);
    }
    // Never forward exception messages, response bodies, input text or tokens into JS/logs.
    static JSONObject failure(Exception e) {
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
}
