package com.cocos.game;

import org.json.JSONObject;

final class Rm64PkRun {
    static Rm64PkRun last;
    final JSONObject rawMatch, wallet;
    boolean reserved, released;
    String cancelReason;

    Rm64PkRun(Rm64Online.PlayAccess owner, JSONObject rawMatch, JSONObject wallet) {
        this.rawMatch = rawMatch;
        this.wallet = wallet;
        last = this;
    }

    Rm64PkRun(Rm64Online.PlayAccess owner, JSONObject match, JSONObject wallet, int roleId, int roleLevel) {
        this(owner, match, wallet);
    }
    void reserve() { reserved = true; }

    void cancel(String reason) {
        if (!reserved || released || cancelReason != null) throw new AssertionError("invalid Run cancellation order");
        cancelReason = reason;
    }

    void released() { released = true; }
}
