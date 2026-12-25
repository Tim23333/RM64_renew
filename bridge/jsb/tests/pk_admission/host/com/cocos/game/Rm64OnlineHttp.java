package com.cocos.game;

import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

abstract class Rm64OnlineHttp {
    static final String PROFILE = "android-classic-client-v1";
    static final String JUDGEMENT = "native-default";
    static final class Meta {}
    static final class Failure extends IOException {
        final int status;
        final String code;
        Failure(int status, String code) { super(code); this.status = status; this.code = code; }
    }

    abstract JSONObject pkCall(String method, String path, JSONObject body, String access, Meta meta)
        throws IOException, JSONException;

    JSONObject pkBytes(String method, String path, String body, String access, Meta meta)
            throws IOException, JSONException {
        return pkCall(method, path, body == null ? null : new JSONObject(body), access, meta);
    }
}
