# Called by Cocos reflection and resolved by the exported JNI symbol.
-keep class com.cocos.game.Rm64ClassicProbe {
    *;
}
-keep class com.cocos.game.Rm64ClassicRound { *; }
-keep class com.cocos.game.Rm64Papa { *; }
-keep class com.cocos.game.Rm64LibraryImport { *; }
-keep class com.cocos.game.Rm64LibraryOverview { public static java.lang.String summary(); public static void authorizeDefaultStorage(); }
-keep class com.cocos.game.Rm64Online { *; }
-keep class com.cocos.game.Rm64MenuAudio { public static java.lang.String cue(int); }
# The Classic presentation bridge obtains the platform transport and frame types by JNI.
-keep class com.cocos.game.Rm64RoundMedia { public *; }
-keep class com.cocos.game.Rm64RoundMedia$* { public *; }
-keep class com.cocos.game.Rm64DisplayRate { public static int targetFps(); }
-keep class com.cocos.game.Rm64ConfigurationTools { public static void request(java.lang.String,java.lang.String,java.lang.String); }
