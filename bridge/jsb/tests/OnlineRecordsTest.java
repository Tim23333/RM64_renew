package com.cocos.game;

import android.content.Context;
import com.cocos.game.Rm64OnlineResultOutbox.*;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public final class OnlineRecordsTest {
    private static final String POST_PATH = "/api/v1/play-results";
    private static final String HISTORY_PATH = "/api/v1/me/play-results";
    private static final String ORIGIN = "http://127.0.0.1:18762";
    private static final String ACCESS = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String SERVER = "10000000-0000-4000-8000-000000000001";
    private static final String OTHER_SERVER = "10000000-0000-4000-8000-000000000002";
    private static final String USER = "20000000-0000-4000-8000-000000000001";
    private static final String USER2 = "20000000-0000-4000-8000-000000000002";
    private static final String PRODUCT = "fixture product";
    private static final long STARTED_AT = 1796083200000L;
    private static final int SCORE = 1200;
    private static final String RESULT = "80000000-0000-4000-8000-000000000001";
    private static final Map<String, byte[]> accepted = new HashMap<>();
    private static byte[] submitted;
    private static int posts, confirms;
    private static boolean corruptAck, losePostBeforeCommit, genericNotFound, denyPost, foreignHistory, duplicateHistory;

    public static void main(String[] args) throws Exception {
        JSONObject meta = new JSONObject(new String(Files.readAllBytes(Paths.get(args[1])), StandardCharsets.UTF_8));
        meta.put("serverId", SERVER);
        meta.getJSONObject("authV2").put("gameOrigin", ORIGIN).put("mediaMode", "legacy");
        URL.setURLStreamHandlerFactory(protocol -> "http".equals(protocol) ? new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                check(url.toString().startsWith(ORIGIN + "/"), "HTTP must use the fixture origin");
                return new Connection(url, meta);
            }

            @Override protected URLConnection openConnection(URL url, Proxy proxy) {
                return openConnection(url);
            }
        } : null);
        verify(new Context(new File(args[0])), new Rm64OnlineHttp(ORIGIN));
        System.out.println("PASS_ONLINE_RECORDS_SQLITE_AND_HTTP");
    }

    private static void verify(Context context, Rm64OnlineHttp http) throws Exception {
        MetaAccess wire = new MetaAccess(http);
        check(wire.meta.results, "server metadata advertises play-results");
        Owner first = owner(USER, 1), next = owner(USER, 3);
        Key lost = key(USER, 1), absent = key(USER, 2);
        Key blocked = key(USER, 3), late = key(USER, 4);
        Key deleted = key(USER, 5), privateRun = key(USER2, 6);
        try (Rm64OnlineResultOutbox box = new Rm64OnlineResultOutbox(context)) {
            Snapshot row = save(box, lost);
            corruptAck = true;
            Dispatch interrupted = box.claimPost(lost, row.revision, first, allow(row));
            httpFailure("invalid_json_response", () -> http.result(ACCESS, interrupted));
            equal(posts, 1, "POST sent once and accepted before ACK loss");
            equal(accepted.size(), 1, "server has one accepted run");
            // Model process loss immediately after the response is unreadable.
        }

        try (Rm64OnlineResultOutbox box = new Rm64OnlineResultOutbox(context)) {
            box.recoverInterrupted();
            Snapshot recovered = box.read(lost);
            equal(recovered.state, "unknown", "interrupted POST at cold start");
            check(Rm64OnlineResultOutbox.manuallyRetryable(recovered), "unknown row is manually confirmable");
            JSONObject summary = Rm64OnlineResultOutbox.pendingSummary(recovered);
            equal(summary.getString("runId"), lost.runId, "projected selected run");
            check(!summary.has("body") && !summary.has("bodySha256") && !summary.has("userId"), "minimal JS data");
            Snapshot confirmed = reconcile(box, wire.http, next, recovered);
            equal(confirmed.state, "confirmed", "recover by GET");
            equal(posts, 1, "the accepted POST is never resent");
            equal(confirms, 1, "one run confirmation");
            equal(box.pending(SERVER, USER, "", 25).size(), 0, "confirmed is absent from queue");

            losePostBeforeCommit = true;
            Snapshot firstAttempt = reconcile(box, wire.http, next, save(box, absent));
            equal(firstAttempt.state, "unknown", "unavailable response has no ACK");
            byte[] firstBody = submitted.clone();
            equal(posts, 2, "first attempt reached transport");
            equal(accepted.size(), 1, "unavailable response wrote no second record");
            genericNotFound = true;
            Snapshot unknown = reconcile(box, wire.http, next, firstAttempt);
            equal(unknown.state, "unknown", "generic 404 cannot authorize POST");
            equal(posts, 2, "generic 404 leaves POST count");
            genericNotFound = false;
            Snapshot resent = reconcile(box, wire.http, next, unknown);
            equal(resent.state, "confirmed", "exact absent allows POST and ACK");
            check(Arrays.equals(submitted, firstBody), "retry body is the frozen byte stream");
            equal(posts, 3, "only a proven absent run is resent");
            equal(accepted.size(), 2, "two accepted records after three wire attempts");

            denyPost = true;
            Snapshot denied = reconcile(box, wire.http, next, save(box, blocked));
            equal(denied.state, "blocked", "definite policy rejection retained");
            check(!Rm64OnlineResultOutbox.manuallyRetryable(denied), "policy rejection is not actionable");
            denyPost = false;

            Snapshot lateRow = save(box, late);
            Dispatch old = box.claimPost(late, lateRow.revision, next, allow(lateRow));
            JSONObject ack = http.result(ACCESS, old);
            box.invalidateOwner(next);
            Owner other = owner(USER2, 4);
            outboxFault("owner_mismatch", () -> box.complete(old, other, 200, ack));
            outboxFault("stale_dispatch", () -> box.complete(old, next, 200, ack));
            save(box, privateRun);
            equal(box.pending(SERVER, USER2, "", 25).get(0).key.runId, privateRun.runId, "only second owner row");
            check(box.pending(SERVER, USER, "", 25).stream().noneMatch(r -> r.key.runId.equals(privateRun.runId)),
                    "second owner never appears in first owner queue");
            equal(box.pending(OTHER_SERVER, USER, "", 25).size(), 0, "other server queue isolated too");
            int before = posts;
            equal(reconcile(box, wire.http, owner(USER, 5), box.read(late)).state, "confirmed", "same owner may reconcile late receipt");
            equal(posts, before, "account change never causes another accepted POST");

            Snapshot removed = save(box, deleted);
            Dispatch started = box.claimPost(deleted, removed.revision, next, allow(removed));
            box.unknown(started, next, "transport_error");
            equal(reconcile(box, wire.http, next, box.read(deleted)).state, "deleted", "server tombstone is durable");
            equal(posts, before, "tombstone cannot be recreated");
        }

        JSONObject page = wire.history(USER);
        equal(page.getInt("total"), 1, "history metadata");
        JSONObject row = page.getJSONArray("items").getJSONObject(0);
        equal(row.getString("title"), "真实服务器曲名", "server title through the HTTP adapter");
        equal(row.getInt("score"), SCORE, "server score");
        check(!row.has("userId"), "history projection has no account identifiers");
        foreignHistory = true;
        httpFailure("invalid_history_row", () -> wire.history(USER));
        foreignHistory = false;
        duplicateHistory = true;
        httpFailure("invalid_history_row", () -> wire.history(USER));
        System.out.println("PASS history projection, owner isolation, duplicate row gate");
        System.out.println("PASS lost ACK, cold recovery, exact absence, frozen-byte retry, late owner ACK and tombstone");
    }

    private static final class MetaAccess {
        final Rm64OnlineHttp http;
        final Rm64OnlineHttp.Meta meta;

        MetaAccess(Rm64OnlineHttp http) throws Exception {
            this.http = http;
            this.meta = http.meta();
        }

        JSONObject history(String user) throws Exception {
            return http.history(new JSONObject().put("offset", 0).put("limit", 25), ACCESS, meta, user);
        }
    }

    private static Key key(String user, int run) {
        return new Key(SERVER, user, String.format("30000000-0000-4000-8000-%012d", run));
    }

    private static Owner owner(String user, long epoch) {
        return new Owner(SERVER, user, "40000000-0000-4000-8000-000000000001", epoch);
    }

    private static Snapshot save(Rm64OnlineResultOutbox box, Key key) {
        JSONObject fields = new JSONObject().put("catalogRevision", 7)
                .put("songId", "50000000-0000-4000-8000-000000000001")
                .put("songVersionId", "60000000-0000-4000-8000-000000000001")
                .put("chartId", "70000000-0000-4000-8000-000000000001")
                .put("chartRevision", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .put("keys", 4).put("difficulty", "ez").put("platform", "android").put("clientVersion", "fixture")
                .put("scoringProfile", Rm64OnlineHttp.PROFILE).put("judgementMode", Rm64OnlineHttp.JUDGEMENT)
                .put("roleKey", "none").put("nativeRoleId", 0).put("roleLevel", 0);
        RunIntent intent = new RunIntent(key, fields, PRODUCT);
        box.arm(intent);
        box.begin(key, intent.sha256, STARTED_AT, 0, 0, Rm64OnlineHttp.JUDGEMENT);
        return box.freeze(key, intent.sha256, SCORE, "completed", STARTED_AT + 30000);
    }

    private static Admission allow(Snapshot row) {
        return new Admission(row.bodySha256, row.productIdentity, true, true, 3);
    }

    private static Snapshot reconcile(Rm64OnlineResultOutbox box, Rm64OnlineHttp http, Owner owner, Snapshot row)
            throws Exception {
        return Rm64OnlineResultOutbox.reconcile(row, (next, confirm) -> {
            Dispatch work = confirm ? box.claimConfirm(next.key, next.revision, owner)
                    : box.claimPost(next.key, next.revision, owner, allow(next));
            try {
                return box.complete(work, owner, 200, http.result(ACCESS, work));
            } catch (Rm64OnlineHttp.Failure failure) {
                return box.complete(work, owner, failure.status, new JSONObject().put("code", failure.code));
            } catch (IOException failure) {
                return box.unknown(work, owner, "transport_error");
            }
        });
    }

    private static final class Connection extends HttpURLConnection {
        private final JSONObject meta;
        private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        private byte[] response;
        private int status;

        Connection(URL url, JSONObject meta) {
            super(url);
            this.meta = meta;
        }

        @Override public int getResponseCode() {
            if (response == null) handle();
            return status;
        }
        @Override public String getContentType() { return "application/json"; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(response); }
        @Override public InputStream getErrorStream() { return getInputStream(); }
        @Override public OutputStream getOutputStream() { return sent; }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }

        private void handle() {
                String path = url.getPath(), method = getRequestMethod();
                if (path.equals("/api/v1/meta")) {
                    respond(200, meta.toString());
                } else {
                    equal(getRequestProperty("Authorization"), "Bearer " + ACCESS, "authenticated API");
                    if (path.equals(POST_PATH) && method.equals("POST")) {
                        ++posts;
                        submitted = sent.toByteArray();
                        String run = new JSONObject(new String(submitted, StandardCharsets.UTF_8)).getString("runId");
                        if (denyPost) error(422, "role_not_allowed");
                        else if (losePostBeforeCommit) {
                            losePostBeforeCommit = false;
                            error(503, "temporarily_unavailable");
                        } else {
                            byte[] prior = accepted.putIfAbsent(run, submitted);
                            check(prior == null || Arrays.equals(prior, submitted), "same run cannot change request bytes");
                            if (corruptAck) {
                                corruptAck = false;
                                respond(200, "{");
                            } else respond(200, ack(false).put("replayed", prior != null).toString());
                        }
                    } else if (path.startsWith(HISTORY_PATH + "/") && method.equals("GET")) {
                        ++confirms;
                        String run = path.substring(HISTORY_PATH.length() + 1);
                        if (run.equals(key(USER, 5).runId))
                            respond(200, ack(true).toString());
                        else if (accepted.containsKey(run))
                            respond(200, ack(false).toString());
                        else error(404, genericNotFound ? "not_found" : "result_not_found");
                    } else if (path.equals(HISTORY_PATH) && method.equals("GET")) {
                        equal(url.getQuery(), "offset=0&limit=25", "history request paging");
                        JSONObject row = new JSONObject().put("resultId", RESULT).put("runId", key(USER, 1).runId)
                                .put("userId", foreignHistory ? USER2 : USER).put("songId", new JSONObject(new String(
                                    accepted.get(key(USER, 1).runId), StandardCharsets.UTF_8)).getString("songId"))
                                .put("songTitle", "真实服务器曲名").put("keys", 4).put("difficulty", "ez").put("score", SCORE)
                                .put("outcome", "completed").put("playedAt", "2026-12-02T00:00:00Z");
                        JSONArray rows = new JSONArray().put(row);
                        if (duplicateHistory) rows.put(row);
                        respond(200, new JSONObject().put("offset", 0).put("limit", 25)
                                .put("total", rows.length()).put("items", rows).toString());
                    } else throw new AssertionError("unexpected request " + method + " " + path);
                }
        }

        private void respond(int status, String body) {
            this.status = status;
            this.response = body.getBytes(StandardCharsets.UTF_8);
        }

        private void error(int status, String code) {
            respond(status, new JSONObject().put("error", new JSONObject().put("code", code)).toString());
        }
    }

    private static JSONObject ack(boolean deleted) {
        return new JSONObject().put("resultId", RESULT).put("accepted", true)
            .put("deleted", deleted).put("replayed", false);
    }

    private interface Action { void run() throws Exception; }

    private static void outboxFault(String expected, Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected fault " + expected);
        } catch (Rm64OnlineResultOutbox.Fault fault) {
            equal(fault.code, expected, "outbox owner and dispatch");
        }
    }

    private static void httpFailure(String expected, Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected failure " + expected);
        } catch (Rm64OnlineHttp.Failure failure) {
            equal(failure.code, expected, "HTTP failure mapping");
        }
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    private static void equal(Object actual, Object expected, String name) {
        check(expected.equals(actual), name + ": " + actual + " != " + expected);
    }
}
