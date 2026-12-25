package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URLEncoder;

/** Page data only. Keep wallet instructions and session bindings in the Android owner. */
final class Rm64PkRead {
    static final String CAPABILITY = "pk.native-candidate.v2";
    private static final String PATH = "/api/v2/pk";
    private static final int PAGE_SIZE = 20;

    interface Get {
        JSONObject get(String path) throws IOException, JSONException;
    }

    static boolean supports(String operation) {
        return "pkRooms".equals(operation) || "pkHistory".equals(operation)
                || "pkMatch".equals(operation) || "pkActive".equals(operation);
    }

    static JSONObject fetch(String operation, JSONObject request, String serverId, String userId, Get get)
            throws IOException, JSONException {
        switch (operation) {
        case "pkRooms": {
            JSONObject body = get.get(PATH + "/rooms");
            protocol(body);
            JSONArray modes = body.getJSONArray("modes");
            JSONArray rooms = new JSONArray();
            for (int i = 0; i < modes.length(); i++) {
                JSONObject room = modes.getJSONObject(i);
                if (room.getBoolean("visible")) rooms.put(room(room));
            }
            return new JSONObject().put("rooms", rooms);
        }
        case "pkHistory": {
            String path = PATH + "/history?statisticsVersion=2&limit=" + PAGE_SIZE;
            if (request.has("before")) {
                String cursor = request.getString("before");
                if (cursor.length() > 100 || cursor.isEmpty()) throw new JSONException("pk_history_cursor");
                path += "&before=" + URLEncoder.encode(cursor, "UTF-8");
            }
            JSONObject body = get.get(path);
            protocol(body);
            statisticsProtocol(body);
            JSONArray raw = body.getJSONArray("items");
            if (raw.length() > PAGE_SIZE) throw new JSONException("pk_history_page");
            JSONArray matches = new JSONArray();
            for (int i = 0; i < raw.length(); i++) {
                JSONObject item = raw.getJSONObject(i);
                statisticsProtocol(item);
                matches.put(match(item, serverId, userId));
            }
            JSONObject result = new JSONObject().put("items", matches);
            if (body.getBoolean("hasMore")) result.put("next", body.getString("nextCursor"));
            return result;
        }
        case "pkMatch": {
            String id = uuid(request, "matchId");
            JSONObject body = get.get(PATH + "/matches/" + id + "?statisticsVersion=2");
            statisticsProtocol(body);
            if (!id.equals(uuid(body, "matchId"))) throw new JSONException("pk_match_identity");
            return new JSONObject().put("match", match(body, serverId, userId));
        }
        case "pkActive": {
            JSONObject body = get.get(PATH + "/queue");
            protocol(body);
            JSONObject result = new JSONObject().put("state", body.getString("state"));
            if (body.has("participants")) result.put("match", match(body, serverId, userId));
            return result;
        }
        default: throw new JSONException("pk_read_operation");
        }
    }

    private static JSONObject room(JSONObject source) throws JSONException {
        JSONObject result = new JSONObject().put("id", source.getInt("nativeRoomId"))
                .put("mode", source.getString("modeId")).put("label", source.getString("label"))
                .put("matching", source.getBoolean("matchingEnabled")).put("roles", source.optBoolean("roleEnabled"))
                .put("items", source.optBoolean("itemsEnabled")).put("superTime", source.optBoolean("stEnabled"));
        for (String field : new String[]{"ratingMin", "ratingMax", "entryCoins", "entryDiamonds", "winCoins", "winDiamonds"}) {
            optionalInt(result, field, source, field);
        }
        optionalInt(result, "winPoints", source, "winPkPoints");
        if (!source.isNull("reason")) result.put("reason", source.getString("reason"));
        return result;
    }

    static JSONObject match(JSONObject source, String serverId, String userId) throws JSONException {
        return match(source, serverId, userId, false);
    }

    static JSONObject admissionMatch(JSONObject source, String serverId, String userId) throws JSONException {
        return match(source, serverId, userId, true);
    }

    private static JSONObject match(JSONObject source, String serverId, String userId, boolean preview) throws JSONException {
        protocol(source);
        if (!serverId.equals(uuid(source, "serverId"))) throw new JSONException("pk_server_identity");
        JSONArray raw = source.getJSONArray("participants");
        if (raw.length() != 2) throw new JSONException("pk_participants");
        JSONArray players = new JSONArray();
        String matchState = source.getString("state");
        boolean terminal = matchState.matches("completed|cancelled|no_contest|timeout");
        int own = 0;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject p = raw.getJSONObject(i);
            boolean you = userId.equals(p.optString("userId", ""));
            if (you) own++;
            boolean bot = "bot".equals(p.getString("participantType"));
            boolean submitted = !p.isNull("resultId");
            JSONObject player = new JSONObject().put("id", uuid(p, "participantId")).put("you", you)
                    .put("bot", bot).put("submitted", submitted);
            if (!p.isNull("displayName")) player.put("name", p.getString("displayName"));
            if (preview) optionalInt(player, "roleId", p, "previewNativeRoleId");
            else {
                optionalInt(player, "roleId", p, "nativeRoleId");
                optionalInt(player, "roleLevel", p, "roleLevel");
            }
            boolean resultKnown = bot ? terminal : submitted;
            if (resultKnown) optionalInt(player, "score", p, "resultScore");
            JSONObject stats = resultKnown ? p.optJSONObject("statistics") : null;
            if (stats != null) for (String field : new String[]{"perfect", "great", "miss", "maxCombo"}) {
                optionalInt(player, field, stats, field);
            }
            players.put(player);
        }
        if (own != 1) throw new JSONException("pk_match_owner");
        JSONObject match = new JSONObject().put("id", uuid(source, "matchId")).put("state", source.getString("state"))
                .put("mode", source.getString("modeId")).put("title", source.getString("title"))
                .put("artist", source.optString("artist", "")).put("difficulty", source.getString("difficulty"))
                .put("keys", source.getInt("keys")).put("players", players);
        optionalInt(match, "rating", source, "rating");
        match.put("entry", new JSONObject().put("songId", uuid(source, "songId"))
                .put("songVersionId", uuid(source, "songVersionId")).put("chartId", uuid(source, "chartId"))
                .put("chartRevision", source.getString("chartRevision")).put("scoringProfile", source.getString("scoringProfile"))
                .put("judgementMode", source.getString("judgementMode")));
        if (!source.isNull("outcome")) match.put("outcome", source.getString("outcome"));
        if (!source.isNull("winnerParticipantId")) match.put("winner", uuid(source, "winnerParticipantId"));
        return match;
    }

    private static void optionalInt(JSONObject target, String key, JSONObject source, String field) throws JSONException {
        if (!source.isNull(field)) target.put(key, source.getInt(field));
    }

    private static String uuid(JSONObject body, String key) throws JSONException {
        String value = body.getString(key);
        if (!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw new JSONException(key);
        return value;
    }

    private static void statisticsProtocol(JSONObject body) throws JSONException {
        if (body.getInt("statisticsVersion") != 2) throw new JSONException("pk_statistics_version");
    }

    private static void protocol(JSONObject body) throws JSONException {
        if (body.getInt("protocolVersion") != 2) throw new JSONException("pk_protocol_version");
    }
}
