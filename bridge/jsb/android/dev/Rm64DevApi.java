package com.cocos.game;

import android.app.Activity;
import android.os.FileObserver;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.util.Log;
import com.cocos.lib.CocosHelper;
import com.cocos.lib.GlobalObject;
import com.cocos.lib.JsbBridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Dev builds only. No exported component, network listener or caller-supplied device paths. */
public final class Rm64DevApi {
    private static final String TAG = "RM64DevApi";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final ConcurrentHashMap<String, CompletableFuture<String>> replies = new ConcurrentHashMap<>();
    private static volatile FileObserver watcher;

    private Rm64DevApi() {}

    // Called by the owning scene after its request listener has been installed.
    public static synchronized void ready() {
        closed();
        File dir = new File(GlobalObject.getActivity().getCacheDir(), "rm64-api");
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IllegalStateException("API cache unavailable");
        watcher = new FileObserver(dir.getPath(), FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String name) {
                if (name != null && name.matches("[0-9a-f]{32}\\.req")) {
                    IO.execute(() -> handle(this, dir, name.substring(0, 32)));
                }
            }
        };
        watcher.startWatching();
        Log.i(TAG, "Local dev API ready");
    }

    public static synchronized void closed() {
        if (watcher != null) watcher.stopWatching();
        watcher = null;
        for (CompletableFuture<String> pending : replies.values()) pending.cancel(false);
    }

    public static void respond(String id, String json) {
        CompletableFuture<String> reply = replies.get(id);
        if (reply != null) reply.complete(json);
    }

    private static JSONObject scene(FileObserver owner, String id, JSONObject request) throws Exception {
        CompletableFuture<String> reply = new CompletableFuture<>();
        replies.put(id, reply);
        try {
            CocosHelper.runOnGameThread(() -> {
                if (watcher == owner && replies.get(id) == reply) {
                    JsbBridge.sendToScript("RM64_API_REQUEST", request.toString());
                }
            });
            return new JSONObject(reply.get(6, TimeUnit.SECONDS));
        } finally {
            replies.remove(id);
        }
    }

    private static void handle(FileObserver owner, File dir, String id) {
        File req = new File(dir, id + ".req"), zip = new File(dir, id + ".zip");
        JSONObject response;
        try {
            if (owner != watcher) throw new IllegalStateException("Scene changed");
            if (req.length() > 65536) throw new IllegalArgumentException("Request too large");
            JSONObject request = new JSONObject(new String(Files.readAllBytes(req.toPath()), StandardCharsets.UTF_8));
            if (!id.equals(request.getString("id"))) throw new IllegalArgumentException("Request ID mismatch");
            String method = request.getString("method");
            JSONObject args = request.getJSONObject("params");
            if (method.startsWith("scene.")) {
                response = scene(owner, id, request);
            } else {
                Object value = invoke(method, args, zip);
                response = new JSONObject().put("id", id).put("ok", true).put("result", value);
            }
        } catch (Exception error) {
            String reason = error.getMessage();
            if (reason == null || reason.isEmpty()) reason = error.getClass().getSimpleName();
            response = new JSONObject();
            try { response.put("id", id).put("ok", false).put("error", reason); }
            catch (org.json.JSONException impossible) { throw new AssertionError(impossible); }
        } finally {
            req.delete();
            zip.delete();
        }
        try {
            File tmp = new File(dir, id + ".writing");
            Files.write(tmp.toPath(), response.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), new File(dir, id + ".res").toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException error) {
            Log.e(TAG, "Unable to publish dev API response", error);
        }
    }

    private static Object papa(String raw) throws Exception {
        JSONObject response = new JSONObject(raw);
        if (response.has("error")) throw new IOException(response.getString("error"));
        return response.get("value");
    }

    private static int keys(JSONObject args) throws Exception {
        int keys = args.getInt("keys");
        if (keys < 4 || keys > 6) throw new IllegalArgumentException("Expected 4, 5 or 6 keys");
        return keys;
    }

    private static void requireIdle() {
        if (Rm64GameplayOwner.CURRENT.active() != null || Rm64LibraryImport.busy())
            throw new IllegalStateException("Return to the lobby and finish any current import first");
    }

    // Dispatch only through this Activity. Never inject into a system picker or another app.
    private static JSONObject gesture(Activity activity, JSONObject args) throws Exception {
        int x = args.getInt("x"), y = args.getInt("y");
        int endX = args.optInt("endX", x), endY = args.optInt("endY", y);
        int duration = args.optInt("durationMs", 60);
        if (duration < 16 || duration > 3000) throw new IllegalArgumentException("durationMs outside 16..3000");
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        activity.runOnUiThread(new Runnable() {
            final View window = activity.getWindow().getDecorView();
            long start;

            @Override public void run() {
                if (done.isDone()) return;
                long now = SystemClock.uptimeMillis();
                boolean focused = activity.hasWindowFocus() && !activity.isFinishing();
                if (start == 0 && (!focused || Math.min(x, endX) < 0 || Math.min(y, endY) < 0
                        || Math.max(x, endX) >= window.getWidth() || Math.max(y, endY) >= window.getHeight())) {
                    done.complete(false);
                    return;
                }
                int action = !focused ? MotionEvent.ACTION_CANCEL : start == 0 ? MotionEvent.ACTION_DOWN :
                        now - start >= duration ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                if (start == 0) start = now;
                float fraction = Math.min(1f, (now - start) / (float) duration);
                MotionEvent event = MotionEvent.obtain(start, now, action, x + (endX - x) * fraction,
                        y + (endY - y) * fraction, 0);
                event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                try { activity.dispatchTouchEvent(event); }
                finally { event.recycle(); }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) done.complete(focused);
                else window.postDelayed(this, 16);
            }
        });
        try {
            if (!done.get(5, TimeUnit.SECONDS)) throw new IllegalStateException("Game not focused or invalid coordinates");
            return new JSONObject().put("dispatched", true);
        } finally { done.cancel(false); }
    }

    private static Object invoke(String method, JSONObject args, File zip) throws Exception {
        Activity activity = GlobalObject.getActivity();
        switch (method) {
            case "input.gesture": return gesture(activity, args);
            case "input.multiTouch": {
                Rm64GameplayOwner.Lease lease = Rm64GameplayOwner.CURRENT.active();
                return Rm64DevTouch.play(activity, args, () -> Rm64GameplayOwner.CURRENT.active() == lease);
            }
            case "classic.drive": return Rm64DevReplay.drive(activity, args);
            case "audio.state": {
                JSONObject audio = new JSONObject(Rm64MenuAudio.state());
                audio.remove("error");
                audio.remove("cueError");
                audio.remove("sourceError");
                return audio;
            }
            case "display.settings": return Rm64ConfigurationApply.handle(activity, "apply.get", args);
            case "display.setLimit":
                requireIdle();
                return Rm64ConfigurationApply.handle(activity, "apply.save", args);
            case "system.diagnostics": {
                JSONObject report = Rm64ConfigurationDiagnostics.handle("system.get", args);
                return new JSONObject(report, new String[]{"version", "versionCode", "android", "refreshRate",
                        "targetFps", "logLines", "archiveBytes"});
            }
            case "profile.get": case "profile.name": case "profile.resetName": case "profile.resetAvatar": {
                if (!"profile.get".equals(method)) requireIdle();
                JSONObject profile = Rm64ConfigurationProfile.handle(method, args);
                return new JSONObject(profile, new String[]{"nickname", "revision"}).put("hasAvatar", profile.has("avatarPath"));
            }
            case "classic.setPanel":
                requireIdle();
                return new JSONObject(Rm64ClassicRound.setClassicStageSettings(args.getJSONObject("panel").toString()));
            case "system.info":
                return new JSONObject().put("apiVersion", 1).put("package", activity.getPackageName())
                    .put("version", activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName)
                    .put("targetFps", Rm64DisplayRate.targetFps())
                    .put("androidApi", android.os.Build.VERSION.SDK_INT).put("focused", Rm64GameplayOwner.CURRENT.focused());
            case "library.summary": return new JSONObject(Rm64LibraryOverview.summary());
            case "library.importStatus": return Rm64LibraryImport.status();
            case "library.importZip":
                requireIdle();
                if (!zip.isFile()) throw new IllegalArgumentException("Missing staged ZIP");
                return Rm64LibraryImport.importStagedZip(activity, zip);
            case "song.list": case "song.detail": case "song.verify": case "library.scan":
                return Rm64ConfigurationSongs.handle(method, args);
            case "class.list": case "class.members": return Rm64ConfigurationClasses.handle(method, args);
            case "song.purge": case "class.delete":
                requireIdle();
                if (!Boolean.TRUE.equals(args.opt("confirm"))) throw new IllegalArgumentException("confirm=true required");
                return method.equals("song.purge") ? Rm64ConfigurationSongs.handle(method, args)
                        : Rm64ConfigurationClasses.handle(method, args);
            case "library.applyScan": case "song.trash": case "song.restore":
            case "song.edit": case "song.default": case "song.rating":
                requireIdle();
                return Rm64ConfigurationSongs.handle(method, args);
            case "class.create": case "class.rename": case "class.move": case "class.publish": case "class.saveMembers":
                requireIdle();
                return Rm64ConfigurationClasses.handle(method, args);
            case "classic.catalog": return new JSONArray(Rm64ClassicRound.catalog(keys(args)));
            case "classic.filters": return new JSONObject(Rm64ClassicRound.catalogFilters(keys(args)));
            case "classic.detail": return new JSONObject(Rm64ClassicRound.detail(args.getString("id")));
            case "classic.history": return new JSONObject(Rm64ClassicRound.historyPage(args.getString("id"),
                    args.getString("revision"), args.getString("sort"), args.getInt("offset")));
            case "classic.settings": return new JSONObject(Rm64ClassicRound.classicSettings())
                    .put("custom", new JSONObject(Rm64ClassicRound.customSpeedSettings()))
                    .put("options", new JSONObject(Rm64ClassicRound.classicOptions()))
                    .put("panel", new JSONObject(Rm64ClassicRound.classicPanelSettings()));
            case "classic.roles": return new JSONObject(Rm64ClassicRound.classicRoles());
            case "classic.setSpeed":
                requireIdle();
                return new JSONObject(Rm64ClassicRound.setClassicSpeed(args.getInt("speed")));
            case "classic.setCustomSpeed":
                requireIdle();
                return new JSONObject(Rm64ClassicRound.setCustomSpeed(args.getBoolean("enabled"), args.getString("text")));
            case "classic.setRole":
                requireIdle();
                return new JSONObject(Rm64ClassicRound.setClassicRole(args.getInt("roleId")));
            case "classic.setOffset":
                requireIdle();
                return new JSONObject(Rm64ClassicRound.setClassicJudgeOffset(args.getInt("ms")));
            case "classic.setOptions":
                requireIdle();
                return new JSONObject(Rm64ClassicRound.setClassicOptions(args.getInt("superTime"),
                        args.getInt("gameEffect"), args.getBoolean("mirror")));
            case "papa.catalog": return papa(Rm64Papa.catalog());
            case "papa.detail": return papa(Rm64Papa.detail(args.getString("id")));
            case "papa.role": return papa(Rm64Papa.selectedRole());
            case "round.state": {
                Rm64GameplayOwner.Lease lease = Rm64GameplayOwner.CURRENT.active();
                return new JSONObject().put("active", lease != null).put("mode", lease == null ? null : lease.mode.name())
                    .put("roundId", lease == null ? null : String.valueOf(lease.round));
            }
            case "online.state": case "pk.state": {
                JSONObject state = new JSONObject(Rm64Online.state());
                JSONObject caps = state.getJSONObject("authenticatedCaps");
                return new JSONObject().put("enabled", state.getBoolean("enabled"))
                    .put("phase", state.getJSONObject("auth").getString("phase"))
                    .put("capabilities", method.equals("pk.state") ? new JSONObject().put("pk", caps.getBoolean("pk")) : caps);
            }
            default: throw new IllegalArgumentException("Unknown game API operation");
        }
    }
}
