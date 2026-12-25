package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONObject;

/** Read the C++ roster through the query bridge without opening a gameplay handle. */
public final class Rm64ClassicRoleTest {
    public static void main(String[] args) throws Exception {
        for (int id = 1001; id <= 1017; id++) {
            JSONObject role = Rm64ClassicLibrary.classicRole(id);
            JSONArray skills = role.getJSONArray("skills");
            if (role.getInt("id") != id || role.getInt("level") <= 0 || skills.length() == 0) {
                throw new AssertionError("Missing role definition " + id);
            }
            if (id == 1017 && (role.getInt("level") != 999 || skills.getJSONObject(1).getInt("id") != 19
                    || skills.getJSONObject(2).getInt("id") != 20)) {
                throw new AssertionError("Wrong skill mapping for 1017");
            }
        }
        for (int id : new int[]{0, 1000, 1018}) {
            try {
                Rm64ClassicLibrary.classicRole(id);
                throw new AssertionError("Unknown role admitted " + id);
            } catch (IllegalArgumentException expected) {
                // Invalid roles are rejected by the native query before UI lookup.
            }
        }
        System.out.println("PASS Classic role queries via JNI");
    }
}
