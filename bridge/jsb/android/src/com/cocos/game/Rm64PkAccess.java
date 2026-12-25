package com.cocos.game;

import android.content.Context;
import java.io.IOException;

/** Identity is fixed for a match. Credentials remain with the session that issued it. */
abstract class Rm64PkAccess {
    final Context context;
    final Rm64OnlineHttp transport;
    final Rm64OnlineHttp.Meta capabilities;
    final String server, user, clientVersion, installationId;

    Rm64PkAccess(Context context, Rm64OnlineHttp transport, Rm64OnlineHttp.Meta capabilities,
                 String server, String user, String clientVersion, String installationId) {
        this.context = context;
        this.transport = transport;
        this.capabilities = capabilities;
        this.server = server;
        this.user = user;
        this.clientVersion = clientVersion;
        this.installationId = installationId;
    }

    abstract String access() throws IOException;
    abstract void reconcilePkWallet();
}
