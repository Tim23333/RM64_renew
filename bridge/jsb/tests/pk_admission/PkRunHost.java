package com.cocos.game;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class PkRunHost {
    private static final String SERVER = "11111111-1111-4111-8111-111111111111";
    private static final String USER = "22222222-2222-4222-8222-222222222222";
    private static final String INSTALL = "33333333-3333-4333-8333-333333333333";
    private static final String WALLET = "44444444-4444-4444-8444-444444444444";
    private static final String DIGEST = String.format("%064d", 0);

    private static final class Wire extends Rm64OnlineHttp {
        final String matchId = uuid(), runId = uuid(), player = uuid();
        final JSONObject wallet, match;
        final List<String> sent = new ArrayList<>();
        int results;
        int[] expectedItems;
        boolean loseReceipt;

        Wire() throws JSONException {
            wallet = new JSONObject().put("installationId", INSTALL).put("walletInstanceId", WALLET);
            JSONObject owner = new JSONObject().put("wallet", wallet).put("eventSeq", 0)
                    .put("loadoutSha256", DIGEST).put("journalSealed", false);
            JSONObject self = new JSONObject().put("participantId", player).put("runId", runId)
                    .put("participantType", "human").put("userId", USER).put("startAuthorizedAt", JSONObject.NULL)
                    .put("resultId", JSONObject.NULL);
            JSONObject opponent = new JSONObject().put("participantId", uuid()).put("participantType", "bot");
            match = new JSONObject().put("serverId", SERVER).put("protocolVersion", 2).put("modeId", "no_items")
                    .put("scoringProfile", PROFILE).put("judgementMode", JUDGEMENT).put("title", "Fixture")
                    .put("nativeOwner", owner).put("matchId", matchId).put("durationMs", 60000)
                    .put("participants", new JSONArray().put(self).put(opponent))
                    .put("songId", uuid()).put("songVersionId", uuid()).put("chartId", uuid())
                    .put("chartRevision", DIGEST).put("contentSha256", DIGEST).put("keys", 6).put("difficulty", "sp")
                    .put("stateVersion", 3).put("state", "awaiting_ready");
        }

        @Override synchronized JSONObject pkCall(String method, String path, JSONObject body, String access, Meta meta)
                throws IOException, JSONException {
            expect(path.startsWith("/api/v2/pk/matches/" + matchId), "no generic online result API");
            JSONObject owner = match.getJSONObject("nativeOwner");
            JSONObject self = match.getJSONArray("participants").getJSONObject(0);
            if ("POST".equals(method)) {
                String action = path.substring(path.lastIndexOf('/') + 1);
                sent.add(action);
                if (body.has("eventSeq")) {
                    int seq = body.getInt("eventSeq");
                    expect(seq == owner.getInt("eventSeq") + 1, "physical event order");
                    owner.put("eventSeq", seq);
                }
                switch (action) {
                case "ready":
                    expect(DIGEST.equals(body.getString("contentSha256")), "match aggregate binding");
                    expect(body.getJSONObject("loadout").getBoolean("roleEnabled") == (expectedItems != null), "room role policy");
                    break;
                case "start":
                    self.put("startAuthorizedAt", "2026-01-01T00:00:00Z");
                    if (expectedItems != null) owner.put("ownerEpoch", body.getString("nativeOwnerEpoch"));
                    break;
                case "loadout-finalize":
                    expect(body.getString("nativeOwnerEpoch").equals(owner.getString("ownerEpoch")), "frozen start owner");
                    expect("original_item_page_start".equals(body.getString("sourceEvent")), "actual start action");
                    expect(DIGEST.equals(body.getString("provisionalLoadoutSha256")), "Ready remains provisional");
                    JSONObject frozen = body.getJSONObject("loadout");
                    JSONArray ids = frozen.getJSONArray("itemIds");
                    expect(ids.length() == expectedItems.length, "purchased loadout size");
                    for (int i = 0; i < ids.length(); i++) expect(ids.getInt(i) == expectedItems[i], "actual item order");
                    expect(frozen.getInt("nativeRoleId") == 1012 && frozen.getInt("roleLevel") == 120, "matching original role");
                    String finalHash = "d4a4b1469fbf31cacfce4076044cd4ec0d0b49be042a22e1440f8b9c51922a56";
                    owner.put("expectedFinalHash", finalHash);
                    return new JSONObject().put("matchId", matchId).put("runId", runId).put("participantId", player)
                        .put("eventSeq", body.getInt("eventSeq")).put("nativeOwnerEpoch", owner.getString("ownerEpoch"))
                        .put("finalLoadoutSha256", finalHash).put("begin108Authorized", false);
                case "music-started":
                    if (expectedItems != null) expect(owner.getString("expectedFinalHash").equals(body.getString("finalLoadoutSha256")), "music frozen loadout");
                    break;
                case "results-with-statistics":
                    results++;
                    JSONObject result = body.getJSONObject("result");
                    JSONObject stats = body.getJSONObject("statistics");
                    if (expectedItems != null) expect(owner.getString("expectedFinalHash").equals(body.getString("loadoutSha256")), "result frozen loadout");
                    expect(stats.getInt("perfect") == 3 && stats.getInt("great") == 1 &&
                            stats.getInt("miss") == 1 && stats.getInt("maxCombo") == 4, "frozen native judgement");
                    self.put("resultId", uuid()).put("resultScore", result.getInt("score"))
                        .put("resultOutcome", result.getString("outcome")).put("statistics", stats);
                    match.put("state", "completed");
                    if (loseReceipt) { loseReceipt = false; throw new IOException("response lost after commit"); }
                    break;
                case "cancel": match.put("state", "cancelled"); break;
                case "over": owner.put("overAcknowledged", true); notifyAll(); break;
                default: break;
                }
            }
            return new JSONObject(match.toString());
        }

        synchronized void awaitOver() throws InterruptedException, JSONException, IOException {
            long deadline = System.currentTimeMillis() + 5000;
            while (!match.getJSONObject("nativeOwner").optBoolean("overAcknowledged") && System.currentTimeMillis() < deadline)
                wait(50);
            expect(match.getJSONObject("nativeOwner").optBoolean("overAcknowledged"), "server terminal acknowledgement");
        }
    }

    public static void main(String[] args) {
        try {
            Context context = new Context();
            context.files = new File(args[0]);
            terminal(context);
            staleOwner(context);
            coldCancel(context);
            unknownMusic(context);
            itemRoom(context);
            System.out.println("PASS_B25_PK_RUN_HOST 5/5");
            System.exit(0);
        } catch (Exception failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void terminal(Context context) throws Exception {
        Wire wire = new Wire();
        wire.loseReceipt = true;
        Rm64Online.PlayAccess online = access(context, wire, USER);
        Rm64PkRun run = new Rm64PkRun(online, wire.match, wire.wallet);
        run.reserve();
        run.authorize();
        run.entered();
        run.requestingAudio();
        run.music(1767225600000L, 0);
        run.finish(new JSONObject().put("roleId", 0).put("roleLevel", 0).put("score", 910)
            .put("outcome", 0).put("grades", new JSONArray("[2,0,1,0,1,1]")).put("maxCombo", 4), 1767225660000L);
        run.released();
        Rm64PkRun.recover(online);
        wire.awaitOver();
        expect(online.reconciled.await(5, java.util.concurrent.TimeUnit.SECONDS), "terminal receipt triggers owner reconciliation");
        expect(wire.results == 1 && wire.sent.equals(java.util.Arrays.asList("ready", "start", "entered",
                "music-started", "results-with-statistics", "over")), "lost reply resolves by lookup without second write");
    }

    private static void staleOwner(Context context) throws Exception {
        Wire wire = new Wire();
        Rm64Online.PlayAccess online = access(context, wire, USER);
        Rm64PkRun run = new Rm64PkRun(online, wire.match, wire.wallet);
        online.active = false;
        try {
            run.reserve();
            throw new AssertionError("stale owner reserved a match");
        } catch (IOException expected) {
            expect("owner_changed".equals(expected.getMessage()), "stale owner rejected before writing");
        }
        expect(wire.sent.isEmpty() && online.reconciled.getCount() == 1, "stale reservation has no network effects");
        new Rm64PkRun(access(context, wire, USER), wire.match, wire.wallet); // No stale journal was published.
    }

    private static void coldCancel(Context context) throws Exception {
        Wire wire = new Wire();
        Rm64Online.PlayAccess online = access(context, wire, USER);
        Rm64PkRun run = new Rm64PkRun(online, wire.match, wire.wallet);
        run.reserve();
        run.released();
        Rm64PkRun.recover(access(context, wire, uuid()));
        Thread.sleep(100);
        expect(wire.sent.isEmpty(), "different account cannot drain this run");
        Rm64PkRun.recover(online);
        wire.awaitOver();
        expect(wire.sent.equals(java.util.Arrays.asList("cancel", "over")), "cold start closes pre-audio run");
    }

    private static void unknownMusic(Context context) throws Exception {
        Wire wire = new Wire();
        Rm64Online.PlayAccess online = access(context, wire, USER);
        Rm64PkRun run = new Rm64PkRun(online, wire.match, wire.wallet);
        run.reserve();
        run.requestingAudio();
        run.released();
        Rm64PkRun.recover(online);
        Thread.sleep(150);
        expect(wire.sent.isEmpty(), "unknown audio cannot be marked unplayed");
        SharedPreferences prefs = context.getSharedPreferences("rm64-pk-journal", Context.MODE_PRIVATE);
        expect(prefs.getAll().keySet().stream().anyMatch(key -> key.endsWith(wire.matchId)), "unknown owned run remains durable");
    }

    private static void itemRoom(Context context) throws Exception {
        Wire wire = new Wire();
        wire.expectedItems = new int[]{2, 1, 10};
        wire.match.put("modeId", "coin_88");
        Rm64Online.PlayAccess online = access(context, wire, USER);
        Rm64PkRun run = new Rm64PkRun(online, wire.match, wire.wallet, 1012, 120);
        run.reserve();
        run.authorize();
        run.entered();
        run.finalizeItems(wire.expectedItems);
        run.requestingAudio();
        run.music(1767225600000L, 0);
        run.finish(new JSONObject().put("roleId", 1012).put("roleLevel", 120).put("score", 910)
            .put("outcome", 0).put("grades", new JSONArray("[2,0,1,0,1,1]")).put("maxCombo", 4), 1767225660000L);
        run.released();
        wire.awaitOver();
        expect(wire.sent.equals(java.util.Arrays.asList("ready", "start", "entered", "loadout-finalize", "music-started",
                "results-with-statistics", "over")), "paid room physical event order");
    }

    private static Rm64Online.PlayAccess access(Context context, Wire wire, String user) {
        return new Rm64Online.PlayAccess(context, wire, SERVER, user, INSTALL);
    }

    private static String uuid() { return UUID.randomUUID().toString(); }
    private static void expect(boolean value, String description) throws IOException {
        if (!value) throw new IOException(description);
    }
}
