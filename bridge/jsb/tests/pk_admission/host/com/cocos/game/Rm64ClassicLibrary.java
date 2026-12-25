package com.cocos.game;
import org.json.JSONObject;
final class Rm64ClassicLibrary {
    static int classicRoleId() { return 1012; }
    static JSONObject classicRole(int id) { return new JSONObject().put("level", 120); }
}
