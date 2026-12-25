package com.cocos.game;

import java.io.IOException;

final class Rm64Online {
    static final class PlayAccess {
        final String server, user, installationId;
        private final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        volatile int revokeOn = Integer.MAX_VALUE;

        PlayAccess(String server, String user, String installationId) {
            this.server = server;
            this.user = user;
            this.installationId = installationId;
        }

        String access() throws IOException {
            if (calls.incrementAndGet() >= revokeOn) throw new IOException("owner_revoked");
            return "host_access";
        }

        void revokeAfter(int callsFromNow) {
            revokeOn = calls.get() + callsFromNow;
        }
    }
}
