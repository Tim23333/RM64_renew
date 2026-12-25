package com.cocos.game;

import android.content.Context;
import java.io.IOException;

final class Rm64Online {
    static final class PlayAccess extends Rm64PkAccess {
        final java.util.concurrent.CountDownLatch reconciled = new java.util.concurrent.CountDownLatch(1);
        boolean active = true;

        PlayAccess(Context context, Rm64OnlineHttp transport, String server, String user, String installationId) {
            super(context, transport, new Rm64OnlineHttp.Meta(), server, user, "0.509", installationId);
        }

        @Override void reconcilePkWallet() { reconciled.countDown(); }

        @Override String access() throws IOException {
            if (!active) throw new IOException("owner_changed");
            return "host_access";
        }
    }
}
