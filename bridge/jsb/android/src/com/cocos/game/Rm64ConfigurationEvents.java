package com.cocos.game;

import com.cocos.lib.CocosHelper;
import com.cocos.lib.JsbBridge;
import org.json.JSONObject;

/** Deliver immutable receipts and invalidations to the configuration page on the game thread. */
final class Rm64ConfigurationEvents {
    private Rm64ConfigurationEvents() {}

    static void reply(JSONObject receipt) {
        send("RM64_CONFIGURATION_REPLY", receipt.toString());
    }

    static void changed() {
        changed("");
    }

    static void changed(String section) {
        send("RM64_CONFIGURATION_CHANGED", section);
    }

    private static void send(String event, String value) {
        CocosHelper.runOnGameThread(() -> JsbBridge.sendToScript(event, value));
    }
}
