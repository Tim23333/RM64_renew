package com.cocos.game;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.cocos.game.Rm64OnlineRequests.json;

/** Synthetic values, no Android lifecycle, storage or external requests. */
public final class OnlineControllerHost {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static String payload(String id) {
        return json("requestId", id, "epoch", 7).toString();
    }

    private static void tickets() {
        Rm64OnlineRequests requests = new Rm64OnlineRequests();
        Rm64OnlineRequests.Ticket list = requests.register("catalog", payload("1"), 3);
        Rm64OnlineRequests.Ticket cover = requests.register("cover", payload("2"), 3);
        int[] cancelled = {0};
        cover.cancelTransfer = () -> cancelled[0]++;
        requests.cancelCovers();
        requests.cancelCovers();
        check(cancelled[0] == 1 && !requests.live(cover, 3), "cancel only active covers");
        check(requests.live(list, 3) && !requests.live(list, 4), "activity generations");
        check(!requests.complete(list, 3, 8, list.replyEpoch(8), true), "stale successful response");
        check(!requests.live(list, 3), "drop stale ticket");
        try {
            requests.register("detail", payload("2"), 4);
            throw new AssertionError("reused ticket");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("Reused"), "monotonic ID");
        }
        Rm64OnlineRequests.Ticket login = requests.register("openLogin", payload("9007199254740993"), 4);
        check(login.replyEpoch(8) == 8, "authentication publishes current epoch");
        check(requests.complete(login, 4, 8, 8, true), "current login response");
        check(!requests.complete(login, 4, 8, 8, true), "no duplicate reply");
        Rm64OnlineRequests.Ticket logout = requests.register("logout", payload("9007199254740994"), 4);
        check(!requests.complete(logout, 4, 9, 8, false), "stale logout error");
    }

    private static void credentials() throws Exception {
        JSONObject data = json("serverId", "s", "sessionId", "sess", "accessToken", "temporary",
                "refreshToken", "refresh", "user", json("id", "u", "displayName", "player"));
        Rm64OnlineCredentials.Session session = new Rm64OnlineCredentials.Session(data, "user", "fixture", "q");
        JSONObject record = new Rm64OnlineCredentials.Remembered(session).record("rotated");
        check(!record.has("accessToken") && !record.has("access"), "remembered record excludes access token");
        Rm64OnlineCredentials.Remembered remembered = new Rm64OnlineCredentials.Remembered(record);
        check("rotated".equals(remembered.refresh) && session.user.equals(remembered.user), "rotation identity");
        check(Rm64OnlineCredentials.recover(remembered, null, "install", new JSONObject(), true, () -> false) == null,
                "stale scope stops relogin before using the transport");
        check(!Rm64OnlineRequests.failure(new IOException("private material")).toString().contains("private"),
                "no raw exception message leaves the controller");
    }

    private static void covers() throws Exception {
        File root = new File("fixture");
        File one = Rm64OnlineCovers.cache(root, "origin", "install", "server", "user");
        check(!one.equals(Rm64OnlineCovers.cache(root, "origin", "install", "server", "other")), "user isolation");
        check(!one.equals(Rm64OnlineCovers.cache(root, "other", "install", "server", "user")), "origin isolation");
        CountDownLatch started = new CountDownLatch(1), stopped = new CountDownLatch(1);
        Rm64OnlineCovers covers = new Rm64OnlineCovers();
        Runnable cancel = covers.enqueue(transfer -> {
            started.countDown();
            try { new CountDownLatch(1).await(5, TimeUnit.SECONDS); }
            catch (InterruptedException expected) { stopped.countDown(); }
        });
        check(started.await(3, TimeUnit.SECONDS), "cover task started");
        cancel.run();
        check(stopped.await(3, TimeUnit.SECONDS), "cancel interrupts transfer");
    }

    private static void admission() throws Exception {
        JSONObject current = json("packageName", "com.rmengine64.rm64", "signingCertSha256", "fixture");
        String original = current.toString(), digest = String.format("%064x", 0);
        JSONObject intent = json("nativeRoleId", 0, "roleKey", "none", "difficulty", "hd",
                "scoringProfile", Rm64OnlineHttp.PROFILE, "judgementMode", Rm64OnlineHttp.JUDGEMENT);
        JSONObject wire = json("policyRevision", 2, "verification", "client-reported",
                "scoringProfiles", new JSONArray().put(Rm64OnlineHttp.PROFILE),
                "acceptedDifficulties", new JSONArray().put("hd"), "deniedRoles", new JSONArray());
        Method parse = Rm64OnlineHttp.ScorePolicy.class.getDeclaredMethod("parse", Object.class, Set.class);
        parse.setAccessible(true);
        Rm64OnlineHttp.ScorePolicy policy = (Rm64OnlineHttp.ScorePolicy)
                parse.invoke(null, wire, Collections.singleton("play-results"));
        Rm64OnlineResultOutbox.Admission allowed = Rm64OnlineResults.admission(
                intent.toString(), digest, original, original, policy);
        check(allowed.productAdmitted && allowed.scorePolicyAllows && allowed.policyRevision == 2, "matching policy");
        current.put("signingCertSha256", "different");
        check(!Rm64OnlineResults.admission(intent.toString(), digest, original, current.toString(), policy)
                .productAdmitted, "mismatched signing identity");
        intent.put("nativeRoleId", 1017);
        check(!Rm64OnlineResults.admission(intent.toString(), digest, original, original, policy)
                .scorePolicyAllows, "denied native role");
        intent.put("nativeRoleId", 0).put("roleKey", "dream_girl");
        check(!Rm64OnlineResults.admission(intent.toString(), digest, original, original, policy)
                .scorePolicyAllows, "denied role key");
    }

    public static void main(String[] args) throws Exception {
        tickets();
        credentials();
        covers();
        admission();
        System.out.println("PASS online ticket lifecycle, credential scope, cover cancellation and result admission");
    }
}
