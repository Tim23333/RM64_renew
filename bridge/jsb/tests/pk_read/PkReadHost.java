package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;

public final class PkReadHost {
    private static final String ROOMS = "/api/v2/pk/rooms";
    private static final String HISTORY = "/api/v2/pk/history?statisticsVersion=2&limit=20";
    private static final String ACTIVE = "/api/v2/pk/queue";
    private static final String OTHER = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String[] ENTRY_IDS = {"songId", "songVersionId", "chartId"};
    private static final String[] ENTRY_RULES = {"chartRevision", "scoringProfile", "judgementMode"};

    private final JSONObject wire;
    private final JSONObject statistics;
    private final String server;
    private final String user;
    private final String matchId;
    private int passed;
    private int failed;

    private interface Case {
        void run() throws Exception;
    }

    private PkReadHost(JSONObject wire, JSONObject statistics) throws JSONException {
        this.wire = wire;
        this.statistics = statistics;
        JSONObject receipt = statistics.getJSONObject("resultResponse");
        server = receipt.getString("serverId");
        user = participant(receipt, "human").getString("userId");
        matchId = receipt.getString("matchId");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("expected wire and statistics fixture paths");
        new PkReadHost(read(args[0]), read(args[1])).run();
    }

    private void run() {
        check("read operations and GET-only dispatch", this::dispatch);
        check("rooms projection, visibility, locked room and diamond amounts", this::rooms);
        check("history projection and encoded cursor", this::history);
        check("history bounds, response cursor and missing fields", this::badHistory);
        check("match request path and reply identity", this::matchIdentity);
        check("active queue and match wire shapes", this::active);
        check("frozen chart entry in detail, history, active and confirmed receipt", this::matchEntry);
        check("account and server binding on every match-returning operation", this::owner);
        check("outer/inner PK protocol and participant count", this::badProtocol);
        check("unconfirmed human score vs confirmed zero", this::unknownHuman);
        check("confirmed receipt agrees with current GET and history", this::confirmed);
        check("opt-in statistics responses require v2", this::statisticsVersion);
        check("active Bot target stays outside the result score", this::unconfirmedBot);
        check("admission projects the frozen preview role independently of battle role", this::previewRole);
        System.out.printf("PK_READ_HOST passed=%d failed=%d%n", passed, failed);
        if (failed != 0) throw new AssertionError("PK read host regressions failed");
    }

    private void dispatch() throws Exception {
        for (String op : new String[]{"pkRooms", "pkHistory", "pkMatch", "pkActive"}) {
            need(Rm64PkRead.supports(op), "lost supported operation " + op);
        }
        for (String op : new String[]{"pkQueue", "pkResult", "history", "/api/v2/pk/rooms"}) {
            need(!Rm64PkRead.supports(op), "unexpected supported operation " + op);
            rejectsBeforeGet(op, new JSONObject());
        }
        try {
            Rm64PkRead.fetch("pkRooms", new JSONObject(), server, user, path -> {
                eq(ROOMS, path, "transport failure path");
                throw new IOException("test transport");
            });
            throw new AssertionError("transport failure was swallowed");
        } catch (IOException failure) {
            eq("test transport", failure.getMessage(), "transport failure propagation");
        }
    }

    private void rooms() throws Exception {
        JSONObject response = copy(wire.getJSONObject("rooms"));
        JSONArray modes = response.getJSONArray("modes");
        // Current service rules add published rating bounds and diamond fields to the historical wire fixture.
        modes.getJSONObject(0).put("ratingMin", 10).put("ratingMax", 18);
        modes.put(new JSONObject().put("nativeRoomId", 4).put("visible", false));
        modes.put(new JSONObject().put("nativeRoomId", 3).put("visible", true).put("matchingEnabled", true)
                .put("modeId", "diamond_20").put("label", "20钻石道具场")
                .put("roleEnabled", true).put("itemsEnabled", true).put("stEnabled", true)
                .put("ratingMin", 13).put("ratingMax", 20).put("entryCoins", 0).put("entryDiamonds", 20)
                .put("winCoins", 0).put("winDiamonds", 30).put("winPkPoints", 100));

        JSONObject projection = get("pkRooms", new JSONObject(), ROOMS, response);
        eq(1, projection.length(), "room response boundary");
        JSONArray rooms = projection.getJSONArray("rooms");
        eq(4, rooms.length(), "only visible modes");
        JSONObject coin = rooms.getJSONObject(0);
        eq(2, coin.getInt("id"), "stable room order");
        eq(modes.getJSONObject(0).getString("modeId"), coin.getString("mode"), "mode ID");
        eq(modes.getJSONObject(0).getString("label"), coin.getString("label"), "room label");
        eq(true, coin.getBoolean("matching"), "matching enabled");
        eq(10, coin.getInt("ratingMin"), "published rating minimum");
        eq(18, coin.getInt("ratingMax"), "published rating maximum");
        eq(398, coin.getInt("entryCoins"), "coin admission");
        eq(700, coin.getInt("winCoins"), "coin reward");
        JSONObject noItems = rooms.getJSONObject(1);
        eq(6, noItems.getInt("id"), "competitive room ID");
        for (String option : new String[]{"roles", "items", "superTime"}) {
            eq(false, noItems.getBoolean(option), "competitive room " + option);
        }

        JSONObject closed = rooms.getJSONObject(2);
        eq(5, closed.getInt("id"), "closed room retained");
        eq(false, closed.getBoolean("matching"), "closed room disabled");
        eq(modes.getJSONObject(2).getString("reason"), closed.getString("reason"), "closed room reason");
        missing(closed, "entryCoins", "entryDiamonds", "winPoints");

        JSONObject diamond = rooms.getJSONObject(3);
        eq(3, diamond.getInt("id"), "hidden room filtered without reordering");
        eq(0, diamond.getInt("entryCoins"), "published zero coins");
        eq(20, diamond.getInt("entryDiamonds"), "diamond admission");
        eq(0, diamond.getInt("winCoins"), "published zero prize coins");
        eq(30, diamond.getInt("winDiamonds"), "diamond reward");
        eq(100, diamond.getInt("winPoints"), "PK points mapping");
        eq(true, diamond.getBoolean("superTime"), "ST mapping");
        missing(diamond, "winPkPoints", "nativeRoomId", "matchingEnabled");
    }

    private void history() throws Exception {
        String cursor = "2026-11-03T00:38:00.770392+00:00|" + matchId;
        String encoded = "2026-11-03T00%3A38%3A00.770392%2B00%3A00%7C" + matchId;
        JSONObject page = upgradedHistory().put("hasMore", true).put("nextCursor", cursor);
        JSONObject projection = get("pkHistory", new JSONObject(), HISTORY, page);
        eq(cursor, projection.getString("next"), "opaque cursor preserved");
        JSONArray items = projection.getJSONArray("items");
        eq(1, items.length(), "one history item");
        eq(matchId, items.getJSONObject(0).getString("id"), "history item identity");
        missing(projection, "hasMore", "nextCursor", "protocolVersion", "statisticsVersion");

        JSONObject tail = get("pkHistory", new JSONObject().put("before", cursor), HISTORY + "&before=" + encoded, historyOf());
        eq(0, tail.getJSONArray("items").length(), "confirmed empty last page");
        missing(tail, "next");
    }

    private void badHistory() throws Exception {
        rejectsBeforeGet("pkHistory", new JSONObject().put("before", ""));
        rejectsBeforeGet("pkHistory", new JSONObject().put("before", String.join("", Collections.nCopies(101, "x"))));
        JSONObject missingCursor = historyOf().put("hasMore", true);
        missingCursor.remove("nextCursor");
        rejects("pkHistory", new JSONObject(), HISTORY, missingCursor);

        JSONArray oversized = new JSONArray();
        JSONObject terminal = upgradedReceipt(statistics.getJSONObject("currentMatch"));
        for (int i = 0; i < 21; i++) oversized.put(terminal);
        rejects("pkHistory", new JSONObject(), HISTORY, historyOf().put("items", oversized));
    }

    private void matchIdentity() throws Exception {
        for (String invalid : new String[]{"../rooms", matchId + "?other=1", matchId + "%2f", matchId.toUpperCase(), ""}) {
            rejectsBeforeGet("pkMatch", new JSONObject().put("matchId", invalid));
        }
        rejectsBeforeGet("pkMatch", new JSONObject());
        JSONObject response = upgradedReceipt(statistics.getJSONObject("currentMatch"));
        rejects("pkMatch", matchRequest(), matchPath(), copy(response).put("matchId", OTHER));
        JSONObject malformed = copy(response);
        participant(malformed, "human").put("participantId", "invalid-id");
        rejects("pkMatch", matchRequest(), matchPath(), malformed);
    }

    private void active() throws Exception {
        JSONObject idle = get("pkActive", new JSONObject(), ACTIVE,
                new JSONObject().put("protocolVersion", 2).put("state", "idle"));
        eq("idle", idle.getString("state"), "no active queue");
        missing(idle, "match");

        JSONObject queue = wire.getJSONObject("queueResponse");
        for (String state : new String[]{"awaiting_debit", "queued"}) {
            JSONObject projection = get("pkActive", new JSONObject(), ACTIVE, copy(queue).put("state", state));
            eq(state, projection.getString("state"), "pending queue state");
            missing(projection, "match", "wallet", "walletEvents", "queueId");
        }

        JSONObject live = wire.getJSONObject("match");
        JSONObject projected = get("pkActive", new JSONObject(), ACTIVE, live,
                participant(live, "human").getString("userId"));
        eq("playing", projected.getString("state"), "active match state");
        eq(live.getString("matchId"), projected.getJSONObject("match").getString("id"), "active match identity");
        missing(projected, "nativeOwner", "walletEvents");
    }

    private void matchEntry() throws Exception {
        JSONObject current = upgradedReceipt(statistics.getJSONObject("currentMatch"));
        JSONObject detail = get("pkMatch", matchRequest(), matchPath(), current).getJSONObject("match");
        assertEntry(current, detail);

        JSONObject history = upgradedHistory();
        JSONObject row = get("pkHistory", new JSONObject(), HISTORY, history).getJSONArray("items").getJSONObject(0);
        assertEntry(history.getJSONArray("items").getJSONObject(0), row);
        similar(detail.getJSONObject("entry"), row.getJSONObject("entry"), "detail and history entry");

        JSONObject active = wire.getJSONObject("match");
        String activeUser = participant(active, "human").getString("userId");
        JSONObject recovered = get("pkActive", new JSONObject(), ACTIVE, active, activeUser).getJSONObject("match");
        assertEntry(active, recovered);
        need(!detail.getJSONObject("entry").getString("chartId").equals(recovered.getJSONObject("entry").getString("chartId")),
                "fixtures must exercise different selected charts");

        JSONObject receipt = upgradedReceipt(statistics.getJSONObject("resultResponse"));
        JSONObject confirmed = get("pkMatch", matchRequest(), matchPath(), receipt).getJSONObject("match");
        assertEntry(receipt, confirmed);
        similar(detail.getJSONObject("entry"), confirmed.getJSONObject("entry"), "detail and confirmed entry");

        // The retained samples share a revision. Use a distinct hash to catch a copied default.
        String revision = current.getString("chartRevision");
        JSONObject otherRevision = copy(current).put("chartRevision", (revision.startsWith("0") ? "1" : "0") + revision.substring(1));
        assertEntry(otherRevision, get("pkMatch", matchRequest(), matchPath(), otherRevision).getJSONObject("match"));

        for (String field : ENTRY_IDS) {
            rejects("pkMatch", matchRequest(), matchPath(), copy(current).put(field, "invalid-id"));
            rejectsMatchReply("pkActive", without(current, field), user);
        }
        for (String field : ENTRY_RULES) {
            rejectsMatchReply("pkHistory", without(current, field), user);
        }
    }

    private void owner() throws Exception {
        JSONObject terminal = upgradedReceipt(statistics.getJSONObject("currentMatch"));
        for (String op : new String[]{"pkMatch", "pkHistory", "pkActive"}) {
            JSONObject foreignServer = copy(terminal).put("serverId", OTHER);
            rejectsMatchReply(op, foreignServer, user);
            rejectsMatchReply(op, terminal, OTHER);

            JSONObject nobody = copy(terminal);
            participant(nobody, "human").put("userId", JSONObject.NULL);
            rejectsMatchReply(op, nobody, user);

            JSONObject duplicate = copy(terminal);
            participant(duplicate, "bot").put("participantType", "human").put("userId", user);
            rejectsMatchReply(op, duplicate, user);
        }
    }

    private void badProtocol() throws Exception {
        rejects("pkRooms", new JSONObject(), ROOMS, copy(wire.getJSONObject("rooms")).put("protocolVersion", 1));
        rejects("pkHistory", new JSONObject(), HISTORY, historyOf().put("protocolVersion", 1));
        rejects("pkActive", new JSONObject(), ACTIVE,
                new JSONObject().put("protocolVersion", 1).put("state", "queued"));
        JSONObject terminal = upgradedReceipt(statistics.getJSONObject("currentMatch"));
        JSONObject nested = copy(terminal).put("protocolVersion", 1);
        rejects("pkHistory", new JSONObject(), HISTORY, historyOf(nested));
        rejects("pkMatch", matchRequest(), matchPath(), nested);
        JSONObject single = copy(terminal).put("participants", new JSONArray().put(participant(terminal, "human")));
        rejects("pkMatch", matchRequest(), matchPath(), single);
    }

    private void unknownHuman() throws Exception {
        JSONObject live = upgradedReceipt(statistics.getJSONObject("beforeResult"));
        JSONObject pending = get("pkMatch", matchRequest(), matchPath(), live).getJSONObject("match");
        JSONObject mine = player(pending, true);
        missing(mine, "score", "perfect", "great", "miss", "maxCombo");
        missing(pending, "outcome", "winner");
        missing(pending, "botTargetScore", "botScore", "musicClock");

        JSONObject partial = upgradedReceipt(statistics.getJSONObject("resultResponse"));
        partial.put("state", "settling").put("outcome", JSONObject.NULL).put("winnerParticipantId", JSONObject.NULL);
        JSONObject submitted = participant(partial, "human").put("resultScore", 0);
        submitted.getJSONObject("statistics").put("perfect", 0).put("great", 0)
                .put("miss", partial.getInt("noteCount")).put("maxCombo", 0);
        JSONObject rival = participant(partial, "bot");
        rival.put("participantType", "human").put("userId", OTHER).put("runId", OTHER)
                .put("state", "playing").put("resultSource", "native").put("resultOutcome", JSONObject.NULL)
                .put("resultScore", JSONObject.NULL).put("displayName", JSONObject.NULL)
                .put("nativeRoleId", JSONObject.NULL).put("roleLevel", JSONObject.NULL)
                .put("statistics", JSONObject.NULL);
        JSONObject pair = get("pkMatch", matchRequest(), matchPath(), partial).getJSONObject("match");
        eq(0, player(pair, true).getInt("score"), "stored zero is a real score");
        eq(false, player(pair, false).getBoolean("bot"), "human opponent kind");
        missing(player(pair, false), "score", "name", "roleId", "roleLevel", "perfect", "great", "miss", "maxCombo");
        missing(pair, "outcome", "winner");

        rival.remove("resultScore");
        missing(player(get("pkMatch", matchRequest(), matchPath(), partial).getJSONObject("match"), false), "score");
    }

    private void confirmed() throws Exception {
        JSONObject posted = upgradedReceipt(statistics.getJSONObject("resultResponse"));
        JSONObject current = upgradedReceipt(statistics.getJSONObject("currentMatch"));
        JSONObject recorded = participant(posted, "human");
        // The fixture is anchored to the same persisted human receipt and run as the input journal.
        eq(statistics.getJSONObject("request").getString("runId"), recorded.getString("runId"), "confirmed run");
        need(!recorded.isNull("resultId"), "server confirms persisted result ID");
        eq(recorded.getString("resultId"), participant(current, "human").getString("resultId"), "persistent result ID");
        eq("completed", posted.getString("state"), "wire terminal state");
        eq("completed", recorded.getString("resultOutcome"), "wire accepted result state");

        JSONObject score = get("pkMatch", matchRequest(), matchPath(), current).getJSONObject("match");
        JSONObject receipt = get("pkMatch", matchRequest(), matchPath(), posted).getJSONObject("match");
        similar(receipt, score, "confirmed response and match GET agree");
        JSONObject row = get("pkHistory", new JSONObject(), HISTORY, upgradedHistory())
                .getJSONArray("items").getJSONObject(0);
        similar(score, row, "history and match GET agree");
        eq("completed", score.getString("state"), "projected state");
        eq("decisive", score.getString("outcome"), "frozen outcome");
        eq(recorded.getString("participantId"), score.getString("winner"), "winner is a participant, not an account");
        eq(current.getString("title"), score.getString("title"), "chart title");
        eq(current.getString("artist"), score.getString("artist"), "chart artist");
        eq(current.getString("modeId"), score.getString("mode"), "room mode");
        eq(current.getString("difficulty"), score.getString("difficulty"), "chart difficulty");
        eq(current.getInt("keys"), score.getInt("keys"), "chart keys");
        eq(current.getInt("rating"), score.getInt("rating"), "chart rating");

        JSONObject mine = player(score, true);
        eq(200, mine.getInt("score"), "confirmed human score");
        eq(1, mine.getInt("perfect"), "human perfect");
        eq(1, mine.getInt("great"), "human great");
        eq(0, mine.getInt("miss"), "human zero miss retained");
        eq(2, mine.getInt("maxCombo"), "confirmed human combo");
        eq(0, mine.getInt("roleId"), "known no-role ID");
        eq(0, mine.getInt("roleLevel"), "known zero role level");
        missing(score, "serverId", "winnerUserId", "nativeOwner", "walletEvents");
        missing(mine, "userId", "runId", "resultId");

        JSONObject bot = player(score, false);
        eq(true, bot.getBoolean("bot"), "Bot participant type");
        eq(160, bot.getInt("score"), "confirmed historical Bot score");
        missing(bot, "perfect", "great", "miss", "maxCombo");

        JSONObject v2 = copy(current);
        int notes = v2.getInt("noteCount");
        participant(v2, "bot").put("statistics", new JSONObject().put("protocolVersion", 1)
                .put("source", "server_bot_distribution_v2").put("perfect", 0)
                .put("great", 0).put("miss", notes).put("maxCombo", JSONObject.NULL));
        JSONObject currentBot = player(get("pkMatch", matchRequest(), matchPath(), v2).getJSONObject("match"), false);
        eq(0, currentBot.getInt("perfect"), "v2 Bot zero perfect retained");
        eq(0, currentBot.getInt("great"), "v2 Bot zero great retained");
        eq(notes, currentBot.getInt("miss"), "v2 Bot distribution");
        missing(currentBot, "maxCombo");
    }

    private void statisticsVersion() throws Exception {
        JSONObject legacy = statistics.getJSONObject("currentMatch");
        JSONObject absent = copy(legacy);
        absent.remove("statisticsVersion");
        JSONObject migrated = upgradedReceipt(legacy);
        int failures = 0;
        for (JSONObject bad : new JSONObject[]{legacy, absent}) {
            JSONObject page = historyOf(migrated);
            if (bad.has("statisticsVersion")) page.put("statisticsVersion", bad.get("statisticsVersion"));
            else page.remove("statisticsVersion");
            failures += accepted("pkMatch", matchRequest(), matchPath(), bad);
            failures += accepted("pkHistory", new JSONObject(), HISTORY, page);
            failures += accepted("pkHistory", new JSONObject(), HISTORY, historyOf(bad));
        }
        eq(0, failures, "accepted stale/missing statisticsVersion in match, history envelope or history item");
    }

    private void unconfirmedBot() throws Exception {
        JSONObject live = upgradedReceipt(statistics.getJSONObject("beforeResult"));
        JSONObject target = participant(live, "bot");
        need(!target.isNull("resultScore"), "fixture must carry the precomputed target in the participant");
        JSONObject browse = get("pkMatch", matchRequest(), matchPath(), live).getJSONObject("match");
        JSONObject active = get("pkActive", new JSONObject(), ACTIVE, compatibleActive(live)).getJSONObject("match");
        need(!player(browse, false).has("score") && !player(active, false).has("score"),
                "precomputed Bot target projected as a known result in match or active");
    }

    private void previewRole() throws Exception {
        JSONObject live = compatibleActive(upgradedReceipt(statistics.getJSONObject("beforeResult")));
        JSONObject rival = participant(live, "bot");
        rival.put("nativeRoleId", 0).put("roleLevel", 0).put("previewNativeRoleId", 1017);
        JSONObject preview = Rm64PkRead.admissionMatch(live, server, user);
        eq(1017, player(preview, false).getInt("roleId"), "frozen Bot appearance");
        missing(player(preview, false), "roleLevel");
        JSONObject battle = Rm64PkRead.match(live, server, user);
        eq(0, player(battle, false).getInt("roleId"), "battle role remains independent");
        rival.remove("previewNativeRoleId");
        missing(player(Rm64PkRead.admissionMatch(live, server, user), false), "roleId", "roleLevel");
    }

    private static JSONObject compatibleActive(JSONObject match) throws JSONException {
        // GET /queue does not opt in to the separate judgement-statistics protocol.
        JSONObject active = copy(match);
        active.remove("statisticsVersion");
        JSONArray players = active.getJSONArray("participants");
        for (int i = 0; i < players.length(); i++) players.getJSONObject(i).remove("statistics");
        return active;
    }

    private static JSONObject upgradedReceipt(JSONObject source) throws JSONException {
        // Server current_receipt keeps human journal stats and clears old Bot estimates on v1 replay.
        JSONObject reply = copy(source).put("statisticsVersion", 2);
        participant(reply, "bot").put("statistics", JSONObject.NULL);
        return reply;
    }

    private JSONObject upgradedHistory() throws JSONException {
        JSONObject page = copy(statistics.getJSONObject("history")).put("statisticsVersion", 2);
        JSONArray items = page.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) items.put(i, upgradedReceipt(items.getJSONObject(i)));
        return page;
    }

    private static JSONObject historyOf(JSONObject... rows) throws JSONException {
        JSONArray items = new JSONArray();
        for (JSONObject row : rows) items.put(row);
        return new JSONObject().put("protocolVersion", 2).put("statisticsVersion", 2)
                .put("hasMore", false).put("nextCursor", JSONObject.NULL).put("items", items);
    }

    private void rejectsMatchReply(String op, JSONObject match, String owner) throws Exception {
        switch (op) {
        case "pkMatch":
            rejects(() -> get(op, matchRequest(), matchPath(), match, owner));
            break;
        case "pkHistory":
            rejects(() -> get(op, new JSONObject(), HISTORY, historyOf(match), owner));
            break;
        case "pkActive":
            rejects(() -> get(op, new JSONObject(), ACTIVE, compatibleActive(match), owner));
            break;
        default: throw new AssertionError(op);
        }
    }

    private JSONObject matchRequest() throws JSONException {
        return new JSONObject().put("matchId", matchId);
    }

    private String matchPath() {
        return "/api/v2/pk/matches/" + matchId + "?statisticsVersion=2";
    }

    private JSONObject get(String op, JSONObject request, String expectedPath, JSONObject response) throws Exception {
        return get(op, request, expectedPath, response, user);
    }

    private JSONObject get(String op, JSONObject request, String expectedPath, JSONObject response, String owner) throws Exception {
        int[] calls = {0};
        try {
            return Rm64PkRead.fetch(op, request, server, owner, path -> {
                eq(expectedPath, path, op + " GET path");
                calls[0]++;
                return copy(response);
            });
        } finally {
            eq(1, calls[0], op + " GET count");
        }
    }

    private void rejectsBeforeGet(String op, JSONObject request) throws Exception {
        rejects(() -> Rm64PkRead.fetch(op, request, server, user, path -> {
            throw new AssertionError("invalid request reached transport: " + path);
        }));
    }

    private void rejects(String op, JSONObject request, String path, JSONObject response) throws Exception {
        rejects(() -> get(op, request, path, response));
    }

    private int accepted(String op, JSONObject request, String path, JSONObject response) throws Exception {
        try {
            get(op, request, path, response);
            return 1;
        } catch (JSONException expected) {
            return 0;
        }
    }

    private static void rejects(Case test) throws Exception {
        try {
            test.run();
        } catch (JSONException expected) {
            return;
        }
        throw new AssertionError("expected JSON contract rejection");
    }

    private static JSONObject participant(JSONObject match, String type) throws JSONException {
        JSONArray participants = match.getJSONArray("participants");
        for (int i = 0; i < participants.length(); i++) {
            JSONObject entry = participants.getJSONObject(i);
            if (entry.getString("participantType").equals(type)) return entry;
        }
        throw new AssertionError("fixture missing participant " + type);
    }

    private static JSONObject player(JSONObject match, boolean you) throws JSONException {
        JSONArray players = match.getJSONArray("players");
        eq(2, players.length(), "participant count");
        for (int i = 0; i < players.length(); i++) {
            JSONObject entry = players.getJSONObject(i);
            if (entry.getBoolean("you") == you) return entry;
        }
        throw new AssertionError("projection missing participant flag " + you);
    }

    private void check(String name, Case test) {
        try {
            test.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Exception | AssertionError failure) {
            failed++;
            System.err.println("FAIL " + name + " (" + failure.getMessage() + ")");
            failure.printStackTrace(System.err);
        }
    }

    private static JSONObject read(String path) throws IOException, JSONException {
        return new JSONObject(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
    }

    private static JSONObject copy(JSONObject obj) throws JSONException {
        return new JSONObject(obj.toString());
    }

    private static JSONObject without(JSONObject object, String field) throws JSONException {
        JSONObject result = copy(object);
        result.remove(field);
        return result;
    }

    private static void assertEntry(JSONObject wire, JSONObject match) throws JSONException {
        JSONObject entry = match.getJSONObject("entry");
        for (String field : ENTRY_IDS) eq(wire.getString(field), entry.get(field), "entry " + field);
        for (String field : ENTRY_RULES) eq(wire.getString(field), entry.get(field), "entry " + field);
        missing(match, "songId", "songVersionId", "chartId", "chartRevision", "scoringProfile", "judgementMode");
        missing(entry, "revision", "contentSha256", "nativeOwner", "walletEvents");
    }

    private static void missing(JSONObject obj, String... keys) {
        for (String key : keys) need(!obj.has(key), "unexpected field " + key);
    }

    private static void similar(JSONObject expected, JSONObject actual, String label) {
        need(expected.similar(actual), label + " differs");
    }

    private static void eq(Object expected, Object actual, String label) {
        need(expected.equals(actual), label + ": expected " + expected + ", got " + actual);
    }

    private static void need(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
