package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;

/** Only the trusted native packet uses this layout. Network JSON is always parsed separately. */
final class Rm64ClassicFrame extends JSONObject {
    private static final String VISUALS = ",\n\"notes\":[";
    private final String nativePacket;
    private final int visuals;

    static Rm64ClassicFrame decode(long roundId, String packet) throws JSONException {
        int start = packet.indexOf(VISUALS);
        if (start < 0 || !packet.endsWith("}")) throw new JSONException("经典原生帧结构不匹配");
        return new Rm64ClassicFrame(roundId, packet, start);
    }

    private Rm64ClassicFrame(long roundId, String packet, int start) throws JSONException {
        super(packet.substring(0, start) + "}");
        if (getLong("roundId") != roundId) throw new JSONException("经典原生会话编号与宿主不一致");
        put("roundId", roundId);
        nativePacket = packet;
        visuals = start;
    }

    // Metadata includes host-side progress. Notes and events are already JSON,
    // so the Android host does not allocate a JSONArray and numbers for each row.
    String pack(JSONObject envelope) {
        String outer = envelope.toString();
        String state = toString();
        return new StringBuilder(outer.length() + state.length() + nativePacket.length() - visuals + 8)
                .append(outer, 0, outer.length() - 1).append(",\"core\":")
                .append(state, 0, state.length() - 1)
                .append(nativePacket, visuals, nativePacket.length()).append('}').toString();
    }
}
