package com.cocos.game;

import android.content.Context;
import java.io.IOException;

final class Rm64Online {
    static void reconcilePkWallet(PlayAccess owner) {}

    static final class PlayAccess {
        final Context context;
        final Rm64OnlineHttp transport;
        final Rm64OnlineHttp.Meta capabilities = new Rm64OnlineHttp.Meta();
        final String server, user, installationId;
        final String clientVersion = "0.509";
        boolean active = true;

        PlayAccess(Context context, Rm64OnlineHttp transport, String server, String user, String installationId) {
            this.context = context;
            this.transport = transport;
            this.server = server;
            this.user = user;
            this.installationId = installationId;
        }

        String access() throws IOException {
            if (!active) throw new IOException("owner_changed");
            return "host_access";
        }
    }
}
