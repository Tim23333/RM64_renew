package com.cocos.game;

import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.List;
import static com.cocos.game.Rm64OnlineRequests.json;

/** One captured account's result journal. Network IO stays outside the account lock. */
final class Rm64OnlineResults {
    private static final String TAG = "RM64Online";
    interface Session {
        Rm64OnlineResultOutbox.Owner owner(boolean claiming) throws IOException;
    }

    private final Object monitor;
    private final Rm64PkAccess play;
    private final String productIdentity;
    private final Rm64OnlineResultOutbox journal;
    private final Session session;

    Rm64OnlineResults(Object monitor, Rm64PkAccess play, String productIdentity,
                      Rm64OnlineResultOutbox journal, Session session) {
        this.monitor = monitor;
        this.play = play;
        this.productIdentity = productIdentity;
        this.journal = journal;
        this.session = session;
    }

    JSONObject pending(JSONObject request) throws IOException, JSONException {
        String after = request.getString("after");
        int limit = request.getInt("limit");
        if (limit < 1 || limit > 50) throw new JSONException("outbox page size");
        List<Rm64OnlineResultOutbox.Snapshot> rows = journal.pending(play.server, play.user, after, limit + 1);
        JSONArray items = new JSONArray();
        for (int i = 0; i < Math.min(limit, rows.size()); i++)
            items.put(Rm64OnlineResultOutbox.pendingSummary(rows.get(i)));
        return json("after", after, "limit", limit, "items", items, "hasMore", rows.size() > limit);
    }

    Rm64OnlineResultOutbox.Snapshot read(String run) throws IOException, JSONException {
        return journal.read(new Rm64OnlineResultOutbox.Key(play.server, play.user, run));
    }

    Rm64OnlineResultOutbox.Snapshot retry(Rm64OnlineResultOutbox.Snapshot row) throws IOException, JSONException {
        return Rm64OnlineResultOutbox.reconcile(row, this::deliver);
    }

    void sync() throws IOException, JSONException {
        String after = "";
        for (;;) {
            final List<Rm64OnlineResultOutbox.Snapshot> page = journal.pending(play.server, play.user, after, 25);
            if (page.isEmpty()) return;
            for (Rm64OnlineResultOutbox.Snapshot row : page) {
                after = row.key.runId;
                retry(row);
            }
        }
    }

    static Rm64OnlineResultOutbox.Admission admission(String intentBody, String digest, String originalIdentity,
            String productIdentity, Rm64OnlineHttp.ScorePolicy policy) throws JSONException {
        final JSONObject intent = new JSONObject(intentBody);
        final JSONObject original = new JSONObject(originalIdentity);
        final JSONObject current = new JSONObject(productIdentity);
        final boolean allowsScore = policy.permits(intent.getInt("nativeRoleId"), intent.getString("difficulty"),
                intent.getString("scoringProfile"), intent.getString("judgementMode"))
                && !policy.deniedRoleKeys.contains(intent.getString("roleKey"));
        final boolean admitted = "com.rmengine64.rm64".equals(current.getString("packageName"))
                && current.getString("packageName").equals(original.getString("packageName"))
                && current.getString("signingCertSha256").equals(original.getString("signingCertSha256"));
        return new Rm64OnlineResultOutbox.Admission(digest, originalIdentity, admitted, allowsScore, policy.policyRevision);
    }

    private Rm64OnlineResultOutbox.Snapshot deliver(Rm64OnlineResultOutbox.Snapshot row, boolean confirm)
            throws IOException, JSONException {
        final Rm64OnlineResultOutbox.Owner owner;
        final String access;
        final Rm64OnlineResultOutbox.Dispatch dispatch;
        synchronized (monitor) {
            owner = session.owner(true);
            access = play.access();
            if (confirm) {
                dispatch = journal.claimConfirm(row.key, row.revision, owner);
            } else {
                try {
                    dispatch = journal.claimPost(row.key, row.revision, owner,
                            admission(row.intentBody, row.bodySha256, row.productIdentity, productIdentity,
                                    play.capabilities.scorePolicy));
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
            synchronized (monitor) {
                if (!owner.sessionId.equals(session.owner(false).sessionId)) throw new IOException("在线成绩会话已更换");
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
}
