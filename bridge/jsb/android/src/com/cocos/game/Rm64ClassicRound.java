package com.cocos.game;

import android.content.SharedPreferences;
import android.database.sqlite.SQLiteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import com.cocos.lib.GlobalObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static com.cocos.game.Rm64ClassicState.*;

/** Android owner of one Classic handle, its media and its single record transaction. */
public final class Rm64ClassicRound {
    private static final String TAG = "RM64Classic";
    private static final AtomicLong ROUNDS = new AtomicLong(System.currentTimeMillis());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "rm64-classic-io"));
    private static Round active;

    // Non-consuming read of an existing local frame. Never step the engine from a second clock.
    static synchronized boolean localPlaying(long id, String chart) {
        return active != null && active.id == id && active.online == null && active.pk == null
                && active.chart != null && active.chart.id.equals(chart) && active.boardSet
                && active.core != null && "playing".equals(active.state);
    }

    static synchronized String localFrame(long id, String chart) throws org.json.JSONException {
        if (!localPlaying(id, chart)) return null;
        return active.core.pack(new JSONObject().put("keys", active.chart.keys)
                .put("left", active.left).put("top", active.top)
                .put("right", active.right).put("bottom", active.bottom));
    }

    static { System.loadLibrary("rm64classic_bridge"); }

    private static native String prepareNative(byte[] imd, long roundId, int keys, int difficulty, int role,
            int superTime, boolean mirror, int customTravelUs);
    private static native String startPrerollNative(long roundId, long hostUs, int delayMs);
    private static native String stepNative(long roundId, long hostUs, int command, int[] edges, long[] stamps);
    private static native String configureItemsNative(long roundId, int[] itemIds);
    private static native String setJudgeOffsetNative(long roundId, int judgeOffsetMs);
    private static native void closeNative(long roundId);

    static final class Touches extends Rm64ClassicState.Touches {}

    private static final class Round extends Rm64ClassicState {
        final String run;
        final Rm64Online.PlayAccess online;
        final Rm64PkRun pk;
        final Rm64ClassicOnlineMedia onlineMedia;
        final int scrollSpeed, travelUs;
        final boolean customScroll;
        final int roleId;
        final SongProgress songProgress;
        final Rm64ClassicLibrary.Options options;
        final Rm64ClassicLibrary.PanelSettings panel;
        final JSONObject panelWire;
        final int panelRoleId;
        final String localLibraryId;
        int judgeOffsetMs;
        String preparedCore;
        JSONObject entry;
        Rm64ClassicItemStore entryItems;
        boolean entryPurchasePending;
        final JSONObject selectedRole;
        String entryError;
        int loadingCompleted;
        Rm64RoundMedia.VideoFrame presentationVideo;
        boolean backgroundVideo;
        String error;
        long receipt;
        boolean boardSet, resultCuesStopped, resultRatingRequested;
        boolean touchStreamOpen;
        final int[] surfaceLocation = new int[2];
        float left, top, right, bottom, pauseLeft, pauseTop, pauseRight, pauseBottom, stLeft, stTop, stRight, stBottom;

        Round(Rm64ClassicLibrary.ClassicSettingsSnapshot settings, CustomSpeed speed,
                Rm64Online.PlayAccess online, Rm64PkRun pk) throws JSONException {
            super(ROUNDS.incrementAndGet());
            scrollSpeed = settings.speed;
            options = pk == null || pk.items ? settings.options : new Rm64ClassicLibrary.Options(0, 0, settings.options.mirror);
            this.pk = pk;
            panel = settings.panel;
            panelWire = panel.json();
            judgeOffsetMs = settings.judgeOffsetMs;
            roleId = pk == null ? settings.roleId : pk.roleId;
            localLibraryId = settings.libraryId;
            this.online = online;
            final String uuid = UUID.randomUUID().toString();
            this.run = pk != null ? pk.runId : online == null ? uuid.replace("-", "") : uuid;
            this.onlineMedia = online == null ? null : new Rm64ClassicOnlineMedia(run);
            this.panelRoleId = "role".equals(panel.skin) && roleId >= 1002 && roleId <= 1016 ? roleId : 0;
            selectedRole = roleId == 0 ? null : Rm64ClassicLibrary.classicRole(roleId);
            customScroll = speed.enabled;
            travelUs = customScroll ? speed.travelUs : Rm64ClassicLibrary.travelUs(scrollSpeed);
            songProgress = new SongProgress(travelUs);
            records = new Rm64ClassicRecords(id, run, online, pk, roleId, selectedRole, IO, Rm64ClassicRound.class);
        }

        @Override Rm64ClassicFrame step(int command, long hostUs, int[] edges, long[] stamps) throws JSONException {
            String snapshot = command == START && chart.startDelayMs != 0
                    ? startPrerollNative(id, hostUs, chart.startDelayMs)
                    : stepNative(id, hostUs, command, edges, stamps);
            return decodeCore(this, snapshot);
        }

        @Override void failed(String context, Throwable failure) {
            fail(this, context, failure);
        }

        @Override void stop(boolean keepResultCues) {
            if (keepResultCues) releaseGameplay(this);
            else release(this);
        }
    }

    static final class SongProgress {
        private final int travelUs;
        boolean visible;
        long numeratorUs;

        SongProgress(int travelUs) { this.travelUs = travelUs; }

        void update(String roundState, long judgeUs) {
            if (!"playing".equals(roundState)) return;
            visible = true;
            // Original Stage+30 starts T-35ms ahead of chart zero; Stage+40 is T.
            numeratorUs = (judgeUs + travelUs - 35_000L) / 1_000L * 1_000L;
        }

        long denominatorUs(long imdDurationUs) {
            return (long) ((float) (imdDurationUs / 1_000L) + travelUs / 1_000f) * 1_000L;
        }
    }

    private Rm64ClassicRound() {}

    public static String catalog(int keys) {
        try {
            final JSONArray charts = Rm64ClassicLibrary.catalog(keys);
            Log.i(TAG, "catalog keys=" + keys + " charts=" + charts.length());
            return charts.toString();
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("读取经典曲库失败", error);
        }
    }

    public static String catalogFilters(int keys) {
        try {
            return Rm64ClassicLibrary.catalogFilters(keys).toString();
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("读取经典曲库分类失败", error);
        }
    }

    public static synchronized String classicSettings() {
        try {
            return settingsPacket(Rm64ClassicLibrary.classicSpeed());
        } catch (IOException | SQLiteException error) {
            throw new IllegalStateException("读取经典调速失败", error);
        }
    }

    public static synchronized String setClassicSpeed(int speed) {
        try {
            Rm64ClassicLibrary.setClassicSpeed(speed);
            return settingsPacket(speed);
        } catch (IOException | SQLiteException error) {
            throw new IllegalStateException("保存经典调速失败", error);
        }
    }

    static final class CustomSpeed {
        final boolean enabled;
        final float speed;
        final int travelUs;

        CustomSpeed(boolean enabled, float speed) {
            travelUs = Rm64ClassicProbe.customTravelUs(speed);
            if (travelUs == 0) throw new IllegalArgumentException("速度必须在 0.5–10.0 之间");
            this.enabled = enabled;
            this.speed = speed;
        }

        static float parse(String text) {
            final String value = text.trim();
            if (value.length() > 32 || !value.matches("[0-9]+(?:\\.[0-9]+)?"))
                throw new IllegalArgumentException("请输入速度数值，例如 3.75");
            final BigDecimal decimal = new BigDecimal(value);
            if (decimal.compareTo(BigDecimal.valueOf(.5)) < 0 || decimal.compareTo(BigDecimal.TEN) > 0)
                throw new IllegalArgumentException("速度必须在 0.5–10.0 之间");
            return decimal.floatValue();
        }

        String packet(String error) {
            try {
                return new JSONObject().put("enabled", enabled).put("speed", speed).put("error", error).toString();
            } catch (JSONException failure) {
                throw new IllegalStateException("无法生成新版调速设置回执", failure);
            }
        }
    }

    private static SharedPreferences speedPreferences() {
        return GlobalObject.getActivity().getSharedPreferences("rm64-custom-speed", 0);
    }

    private static CustomSpeed readCustomSpeed(SharedPreferences preferences) {
        return new CustomSpeed(preferences.getBoolean("enabled", false), preferences.getFloat("speed", 2f));
    }

    public static synchronized String customSpeedSettings() { return readCustomSpeed(speedPreferences()).packet(null); }

    public static synchronized String setCustomSpeed(boolean enabled, String text) {
        final SharedPreferences preferences = speedPreferences();
        final CustomSpeed saved = readCustomSpeed(preferences);
        final CustomSpeed next;
        try {
            next = new CustomSpeed(enabled, enabled ? CustomSpeed.parse(text) : saved.speed);
        } catch (IllegalArgumentException error) {
            return saved.packet(error.getMessage());
        }
        if (!preferences.edit().putBoolean("enabled", next.enabled).putFloat("speed", next.speed).commit())
            return saved.packet("新版调速未能保存");
        return next.packet(null);
    }

    public static synchronized String classicRoles() {
        try {
            final int selected = Rm64ClassicLibrary.classicRoleId();
            final JSONObject roster = Rm64ClassicLibrary.classicRoles(selected);
            Log.i(TAG, "role roster count=" + roster.getJSONArray("roles").length() + " selected=" + selected);
            return roster.toString();
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("读取角色失败", error);
        }
    }

    public static synchronized String classicPanelSettings() {
        try {
            return Rm64ClassicLibrary.classicPanelSettings().json().toString();
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("读取打歌面板失败", error);
        }
    }

    public static synchronized String setClassicStageSettings(String layout) {
        try {
            final Rm64ClassicLibrary.PanelSettings panel = Rm64ClassicLibrary.PanelSettings.decode(layout);
            Rm64ClassicLibrary.savePanelSettings(panel);
            return panel.json().toString();
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("保存打歌面板失败", error);
        }
    }

    public static synchronized String setClassicRole(int role) {
        try {
            final String roster = Rm64ClassicLibrary.classicRoles(role).toString();
            Rm64ClassicLibrary.setClassicEntryRole(role);
            return roster;
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("保存角色失败", error);
        }
    }

    private static String settingsPacket(int speed) {
        try {
            return new JSONObject().put("speed", speed).put("travelUs", Rm64ClassicLibrary.travelUs(speed))
                    .put("judgement", Rm64ClassicLibrary.JUDGEMENT).toString();
        } catch (JSONException error) {
            throw new IllegalStateException("无法生成经典调速设置回执", error);
        }
    }

    public static synchronized String classicOptions() {
        try {
            Rm64ClassicLibrary.ClassicSettingsSnapshot settings = Rm64ClassicLibrary.readSettingsSnapshot();
            return settings.options.json(settings.judgeOffsetMs).toString();
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("读取经典效果设置失败", error);
        }
    }

    public static synchronized String setClassicOptions(int superTime, int gameEffect, boolean mirror) {
        final Rm64ClassicLibrary.Options options = new Rm64ClassicLibrary.Options(superTime, gameEffect, mirror);
        try {
            final String receipt = options.json(Rm64ClassicLibrary.classicJudgeOffsetMs()).toString();
            Rm64ClassicLibrary.setClassicOptions(options);
            return receipt;
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("保存经典效果设置失败", error);
        }
    }

    public static synchronized String setClassicJudgeOffset(int judgeOffsetMs) {
        Rm64ClassicLibrary.validateJudgeOffset(judgeOffsetMs);
        try {
            final String receipt = Rm64ClassicLibrary.classicOptions().json(judgeOffsetMs).toString();
            Rm64ClassicLibrary.setClassicJudgeOffsetMs(judgeOffsetMs);
            return receipt;
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("保存经典延迟失败", error);
        }
    }

    public static String detail(String id) {
        try {
            Rm64ClassicLibrary.Chart chart = Rm64ClassicLibrary.chart(id);
            final JSONObject history = Rm64ClassicLibrary.history(chart);
            Log.i(TAG, "detail chart=" + chart.id + " keys=" + chart.keys + " runs=" + history.getLong("runs")
                    + " best=" + history.get("best"));
            final JSONObject detail = chart.json().put("background", chart.background).put("history", history);
            if (chart.chart.isFile()) addImdMetrics(chart, detail);
            return detail.toString();
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("读取经典谱面详情失败", error);
        }
    }

    public static String historyPage(String chartId, String expectedRevision, String sort, int offset) {
        try {
            return Rm64ClassicLibrary.historyPage(Rm64ClassicLibrary.chart(chartId), expectedRevision, sort, offset).toString();
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("读取经典成绩明细失败 · " + error.getMessage(), error);
        }
    }

    private static void addImdMetrics(Rm64ClassicLibrary.Chart chart, JSONObject detail) throws JSONException {
        final long[] metrics;
        try {
            metrics = Rm64ClassicProbe.imdMetrics(chart.verifiedImd(), chart.keys, chart.difficulty);
        } catch (IOException error) {
            Log.w(TAG, "detail metrics unavailable chart=" + chart.id, error);
            return;
        }
        if (metrics == null) {
            Log.w(TAG, "detail metrics invalid IMD chart=" + chart.id);
            return;
        }
        detail.put("durationUs", metrics[0]).put("noteCount", metrics[1]);
    }

    public static synchronized String prepare(String chartId) {
        final Round round = openRound(null, null);
        IO.execute(() -> prepareRound(round, chartId));
        return packet(round);
    }

    public static synchronized String prepareOnline(String request) {
        if (active != null) throw new IllegalStateException("经典会话仍占用当前入口");
        Rm64PkRun pending = null;
        try {
            final JSONObject selection = new JSONObject(request);
            final Rm64Online.PlayAccess online = Rm64Online.capturePlay(selection.getLong("epoch"));
            final Rm64PkRun pk = selection.has("pkMatchId")
                    ? Rm64PkAdmission.claim(online, selection.getString("pkMatchId")) : null;
            pending = pk;
            final Round round = openRound(online, pk);
            IO.execute(() -> {
                try { prepareOnlineRound(round, selection); }
                finally {
                    synchronized (Rm64ClassicRound.class) {
                        round.records.preparationDone = true;
                        round.records.sealPkWhenDrained();
                    }
                }
            });
            return packet(round);
        } catch (IOException | JSONException | RuntimeException failure) {
            if (pending != null) {
                try { pending.cancel("native_failed"); }
                catch (IOException | JSONException local) { Log.w(TAG, "PK prepare cancel journal pending"); }
                finally { pending.released(); }
            }
            throw new IllegalStateException(failure.getMessage(), failure);
        }
    }

    private static Round openRound(Rm64Online.PlayAccess online, Rm64PkRun pk) {
        if (active != null) throw new IllegalStateException("经典会话仍占用当前入口");
        final Round round;
        try {
            round = new Round(Rm64ClassicLibrary.readSettingsSnapshot(), readCustomSpeed(speedPreferences()), online, pk);
        } catch (IOException | JSONException | SQLiteException error) {
            throw new IllegalStateException("无法冻结本局经典设置", error);
        }
        Rm64MenuAudio.claimGameplay(new Rm64GameplayOwner.Lease(Rm64GameplayOwner.Mode.CLASSIC, round.id,
                Rm64ClassicRound::capture, Rm64ClassicRound::requestPause), true);
        active = round;
        return round;
    }

    private static void prepareRound(Round round, String chartId) {
        try {
            final Rm64ClassicLibrary.Chart chart = Rm64ClassicLibrary.chart(chartId);
            if (!round.localLibraryId.equals(chart.libraryId)) throw new IOException("曲库已变化，请重新选择谱面");
            round.records.localTarget = Rm64LocalRunOwner.freeze(chart.audioRoot, chart.libraryId);
            String video = null;
            try {
                video = Rm64ClassicLibrary.backgroundVideo(chart);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "background video reference unavailable", error);
            }
            Log.i(TAG, "local media round=" + round.id + " chart=" + chart.id + " video=" + (video != null));
            prepareMedia(round, chart, video);
        } catch (IOException | JSONException | RuntimeException failure) {
            prepareFailure(round, "准备经典演奏失败", failure);
        }
    }

    private static void prepareOnlineRound(Round round, JSONObject request) {
        final Rm64Online.PlayAccess online = round.online;
        try {
            final Rm64OnlinePlayManifest.Selection selection = round.pk != null ? round.pk.selection :
                    new Rm64OnlinePlayManifest.Selection(online.server,
                    request.getString("songId"), request.getString("songVersionId"), request.getString("chartId"),
                    request.getString("chartRevision"), request.getInt("keys"), request.getString("difficulty"));
            final Rm64OnlinePlayManifest manifest = online.transport.manifest(online.access(), selection,
                    online.capabilities, round.onlineMedia.connection);
            if (round.pk != null && !round.pk.contentSha256.equals(manifest.contentSha256)) {
                throw new IOException("PK 指定媒体与服务器曲目清单不一致");
            }
            synchronized (Rm64ClassicRound.class) {
                if (active != round || !"loading".equals(round.state)) return;
            }
            final Rm64ClassicOnlineMedia.Prepared prepared = round.onlineMedia.prepare(online, manifest,
                    round.pk == null ? "" : round.pk.title, round.pk == null ? "" : round.pk.artist);
            Log.i(TAG, "RM64_ONLINE_PLAY verified round=" + round.id + " keys=" + selection.keys
                    + " difficulty=" + selection.difficulty + " checked=" + manifest.assets.size()
                    + " downloads=" + prepared.downloads);
            if (round.pk == null) {
                final Rm64OnlineResultOutbox.RunIntent intent = online.intent(selection, round.run, round.roleId,
                        round.selectedRole == null ? 0 : round.selectedRole.getInt("level"));
                Rm64Online.outbox(online.context).arm(intent);
                synchronized (Rm64ClassicRound.class) {
                    if (active != round || !"loading".equals(round.state)) {
                        Rm64Online.outbox(online.context).cancelBeforeBegin(intent.key, intent.sha256);
                        return;
                    }
                    round.records.onlineIntent = intent;
                }
            }
            prepareMedia(round, prepared.chart, prepared.video);
        } catch (IOException | JSONException | RuntimeException failure) {
            prepareFailure(round, "准备在线演奏失败", failure);
        }
    }

    private static void prepareMedia(Round round, Rm64ClassicLibrary.Chart chart, String video) throws IOException, JSONException {
        final byte[] imd = chart.verifiedImd();
        synchronized (Rm64ClassicRound.class) {
            if (active != round || !"loading".equals(round.state)) return;
            round.chart = chart;
            round.preparedCore = prepareNative(imd, round.id, chart.keys, chart.difficulty, round.roleId,
                    round.options.superTime, round.options.mirror, round.customScroll ? round.travelUs : 0);
            round.nativeOpen = true;
            round.loadingCompleted = 1;
        }
        chart.verifyAudio();
        Rm64ClassicItemStore localItems = null;
        JSONObject entry = null;
        if (round.pk == null) {
            try {
                if (!round.localLibraryId.isEmpty()) {
                    localItems = Rm64ClassicItemStore.openClassic(round.run, round.localLibraryId, round.online);
                    entry = localItems.choices(round.selectedRole);
                }
            } catch (IOException | JSONException | SQLiteException unavailable) {
                localItems = null;
                Log.w(TAG, "经典道具钱包暂不可用 round=" + round.id);
            }
            if (entry == null) entry = Rm64ClassicItemStore.unavailableChoices(round.selectedRole);
        } else if (round.pk.items) {
            localItems = Rm64ClassicItemStore.open(round.online, round.pk.wallet, round.pk.roomId, round.pk.matchId, round.run);
            entry = localItems.choices(round.selectedRole);
        }
        synchronized (Rm64ClassicRound.class) {
            if (active != round || !"loading".equals(round.state)) return;
            if (round.online != null) round.online.access();
            round.entry = entry;
            round.entryItems = localItems;
            round.backgroundVideo = video != null;
            round.media = new Rm64RoundMedia(chart.audioRoot, round.id,
                    new Rm64RoundMedia.Track(chart.audioRelativePath, 0, 0, 0, false),
                    video == null ? null : new Rm64RoundMedia.Track(video, 0, 0, 0, true), false);
        }
    }

    /** Cocos supplies a direct view of its reusable Uint8Array. Pixels belong to the last packet. */
    public static synchronized boolean copyBackgroundVideo(long roundId, long sequence, java.nio.ByteBuffer destination) {
        if (active == null || active.id != roundId || active.presentationVideo == null) return false;
        final Rm64RoundMedia.VideoFrame frame = active.presentationVideo;
        if (frame.command != sequence) return false;
        final java.nio.ByteBuffer source = frame.rgba();
        if (source.remaining() != destination.remaining()) return false;
        destination.put(source);
        return true;
    }

    public static void shareResult(String text) {
        final android.app.Activity activity = GlobalObject.getActivity();
        activity.runOnUiThread(() -> {
            final android.content.Intent share = new android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text);
            activity.startActivity(android.content.Intent.createChooser(share, "分享成绩"));
        });
    }

    private static void prepareFailure(Round round, String message, Throwable failure) {
        synchronized (Rm64ClassicRound.class) {
            if (active == round && "loading".equals(round.state)) {
                round.records.pkCancelReason = "resource_failed";
                fail(round, message, failure);
            }
        }
    }

    public static synchronized String purchaseEntryItem(long id, int buyId) {
        final Round round = current(id);
        requireState(round, "entry");
        if (round.entryItems == null || round.entryPurchasePending) return packet(round);
        round.entryPurchasePending = true;
        round.entryError = null;
        IO.execute(() -> {
            JSONObject choices = null;
            String error = null;
            try {
                if (round.online != null) round.online.access();
                choices = round.entryItems.buy(buyId);
                if ("insufficient_funds".equals(choices.optString("purchaseStatus"))) error = "余额不足";
                choices.remove("purchaseStatus");
            } catch (IOException | JSONException | RuntimeException failure) {
                error = failure.getMessage();
            }
            synchronized (Rm64ClassicRound.class) {
                round.entryPurchasePending = false;
                if (active != round || !"entry".equals(round.state)) return;
                if (choices != null) round.entry = choices;
                round.entryError = error;
            }
        });
        return packet(round);
    }

    public static synchronized String confirmEntry(long id, String selection, boolean usePurchasedItems) {
        final Round round = current(id);
        requireState(round, "entry");
        if (round.entryPurchasePending) return packet(round);
        round.entryError = null;
        try {
            if (new JSONArray(selection).length() != 0) throw new IllegalArgumentException("请使用本局已购买的道具");
            if (round.pk != null && round.pk.items && !usePurchasedItems)
                throw new IllegalArgumentException("请在道具页开始或返回房间");
            Rm64MenuAudio.classicButton(round.id, false); // ItemPageNew Start and X both use key 2.
            round.state = "confirming";
            IO.execute(() -> confirmRound(round, usePurchasedItems));
        } catch (JSONException | IllegalArgumentException error) {
            round.entryError = error.getMessage();
        }
        return packet(round);
    }

    private static void confirmRound(Round round, boolean usePurchasedItems) {
        synchronized (Rm64ClassicRound.class) {
            if (active != round || !"confirming".equals(round.state)) return;
            try {
                final Rm64ClassicLibrary.Chart chart = round.chart;
                if (round.entryItems != null && usePurchasedItems) {
                    int[] items = round.entryItems.finishedIds();
                    if (items.length != 0) round.preparedCore = configureItemsNative(round.id, items);
                    if (round.pk != null) round.pk.finalizeItems(items);
                }
                round.core = decodeCore(round, round.judgeOffsetMs == 0 ? round.preparedCore :
                        setJudgeOffsetNative(round.id, round.judgeOffsetMs));
                round.preparedCore = null;
                try {
                    round.cues = new Rm64ClassicCueAudio(GlobalObject.getActivity().getAssets(), round.id);
                } catch (IOException | RuntimeException failure) {
                    Log.w(TAG, "经典短音效不可用 round=" + round.id, failure);
                }
                round.playback.follow(round.media, round.id, round.core);
                Log.i(TAG, "prepared round=" + round.id + " chart=" + chart.id + " revision=" + chart.revision
                        + " keys=" + chart.keys + " scrollSpeed=" + round.scrollSpeed + " travelUs=" + round.travelUs
                        + " customScroll=" + round.customScroll
                        + " superTime=" + round.options.superTime + " gameEffect=" + round.options.gameEffect
                        + " mirror=" + round.options.mirror + " judgeOffsetMs=" + round.judgeOffsetMs
                        + " role=" + round.roleId + " panelWidth=" + round.panel.widthPercent
                        + " panelOffset=" + round.panel.verticalOffsetPercent + " panelSkin=" + round.panel.skin
                        + " panelRole=" + round.panelRoleId);
            } catch (IOException | JSONException | RuntimeException failure) {
                fail(round, "确认经典开局失败", failure);
            }
        }
    }

    private static Round current(long id) {
        if (active == null || active.id != id) throw new IllegalStateException("经典会话已结束或已被替换");
        return active;
    }

    public static synchronized String setJudgeOffset(long id, int judgeOffsetMs) {
        final Round round = current(id);
        requireState(round, "paused");
        Rm64ClassicLibrary.validateJudgeOffset(judgeOffsetMs);
        if (judgeOffsetMs == round.judgeOffsetMs) return packet(round);

        try {
            final Rm64ClassicFrame adjusted = decodeCore(round, setJudgeOffsetNative(id, judgeOffsetMs));
            try {
                Rm64ClassicLibrary.setClassicJudgeOffsetMs(judgeOffsetMs);
            } catch (IOException | SQLiteException writeFailure) {
                try {
                    round.core = decodeCore(round, setJudgeOffsetNative(id, round.judgeOffsetMs));
                } catch (JSONException | RuntimeException rollbackFailure) {
                    writeFailure.addSuppressed(rollbackFailure);
                    fail(round, "经典延迟设置回滚失败", writeFailure);
                    return packet(round);
                }
                throw new IllegalStateException("经典延迟保存失败，已恢复本局原值", writeFailure);
            }
            round.core = adjusted;
            round.judgeOffsetMs = judgeOffsetMs;
            Log.i(TAG, "judge-offset round=" + id + " valueMs=" + judgeOffsetMs);
            return packet(round);
        } catch (JSONException error) {
            fail(round, "经典延迟回执无效", error);
            return packet(round);
        }
    }

    public static synchronized String board(long id, float left, float top, float right, float bottom,
            float pauseLeft, float pauseTop, float pauseRight, float pauseBottom,
            float stLeft, float stTop, float stRight, float stBottom) {
        final Round round = current(id);
        if (!Touches.validRect(left, top, right, bottom) || !Touches.validRect(pauseLeft, pauseTop, pauseRight, pauseBottom)
                || !Touches.validRect(stLeft, stTop, stRight, stBottom)) {
            throw new IllegalArgumentException("经典打歌面板的 View 边界无效");
        }
        if ("playing".equals(round.state)) {
            if (round.boardSet && left == round.left && top == round.top && right == round.right && bottom == round.bottom
                    && pauseLeft == round.pauseLeft && pauseTop == round.pauseTop &&
                    pauseRight == round.pauseRight && pauseBottom == round.pauseBottom &&
                    stLeft == round.stLeft && stTop == round.stTop && stRight == round.stRight && stBottom == round.stBottom) {
                return packet(round);
            }
            throw new IllegalStateException("暂停后再更新打歌触控区域");
        }
        round.left = left;
        round.top = top;
        round.right = right;
        round.bottom = bottom;
        round.pauseLeft = pauseLeft;
        round.pauseTop = pauseTop;
        round.pauseRight = pauseRight;
        round.pauseBottom = pauseBottom;
        round.stLeft = stLeft;
        round.stTop = stTop;
        round.stRight = stRight;
        round.stBottom = stBottom;
        round.boardSet = true;
        return packet(round);
    }

    /** MotionEvent delivery and native ticks are serialized on the round owner. */
    static synchronized void capture(long owner, View view, MotionEvent event) {
        final Round round = active;
        if (round == null || round.id != owner) return;
        final boolean frozen = "paused".equals(round.state) || "pausing".equals(round.state);
        if (!(frozen || "playing".equals(round.state) || "starting".equals(round.state)) || view == null ||
                view.getWidth() == 0 || view.getHeight() == 0) return;
        final long uptimeMs = SystemClock.uptimeMillis();
        final long receivedUs = nowUs();
        final boolean regrip = frozen && (round.resumeDeadlineUs == 0 || receivedUs < round.resumeDeadlineUs);
        final int action = event.getActionMasked();
        // A new primary DOWN starts a fresh Android stream even if the previous
        // window never delivered its last UP. POINTER_DOWN always keeps siblings.
        if (action == MotionEvent.ACTION_CANCEL || (action == MotionEvent.ACTION_DOWN && round.touchStreamOpen)) {
            round.touchStreamOpen = false;
            round.touches.cancelUi();
            if (regrip) round.resumeTouches.clear();
            else round.input.add(new Edge(0, CANCEL_ALL, -1,
                    round.sampleTimeUs(event.getEventTime(), uptimeMs, receivedUs)));
            if (action == MotionEvent.ACTION_CANCEL) return;
        }
        view.getLocationInWindow(round.surfaceLocation);
        if (action == MotionEvent.ACTION_MOVE) {
            // Android batches intermediate moves. Replay by sample, then pointer,
            // so a rapid turn and return in one callback still traverse both lanes.
            final int history = event.getHistorySize();
            for (int h = 0; h <= history; h++) {
                final long eventMs = h == history ? event.getEventTime() : event.getHistoricalEventTime(h);
                final long at = round.sampleTimeUs(eventMs, uptimeMs, receivedUs);
                for (int index = 0; index < event.getPointerCount(); ++index) {
                    capture(round, view, event.getPointerId(index), MOVE, at, regrip,
                            h == history ? event.getX(index) : event.getHistoricalX(index, h),
                            h == history ? event.getY(index) : event.getHistoricalY(index, h));
                }
            }
        } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN ||
                action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            round.touchStreamOpen = action != MotionEvent.ACTION_UP;
            int index = event.getActionIndex();
            capture(round, view, event.getPointerId(index),
                    action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN ? DOWN : UP,
                    round.sampleTimeUs(event.getEventTime(), uptimeMs, receivedUs), regrip, event.getX(index), event.getY(index));
        }
    }

    private static void capture(Round round, View view, int id, int action, long at, boolean regrip,
            float windowX, float windowY) {
        final float x = (windowX - round.surfaceLocation[0]) / view.getWidth();
        final float y = (windowY - round.surfaceLocation[1]) / view.getHeight();
        final boolean pauseHit = Touches.controlHit(round.pauseLeft, round.pauseTop, round.pauseRight, round.pauseBottom, x, y);
        final boolean uiHit = action == DOWN && (pauseHit || (round.manualSuperTimeReady &&
                Touches.controlHit(round.stLeft, round.stTop, round.stRight, round.stBottom, x, y)));
        // Keep delivering MotionEvents to Cocos. UI-owned contacts never enter the judge.
        if (round.touches.belongsToUi(id, action, uiHit)) return;
        final int lane = Touches.laneAt(round.chart.keys, round.left, round.top, round.right, round.bottom, x, y);
        if (action == MOVE && lane < 0) return;
        if (regrip) round.resumeTouches.accept(id, action, lane);
        else round.input.add(new Edge(id, action, lane, at));
    }

    static synchronized void requestPause(long owner) {
        final Round round = active;
        if (round == null || round.id != owner) return;
        round.resumeTouches.clear();
        round.resumeDeadlineUs = 0;
        round.resumeContacts = NO_EDGES;
        if ("result".equals(round.state)) round.resultCuesStopped = true;
        if (round.cues != null) round.cues.stopAll();
        if ("starting".equals(round.state)) {
            if (round.playback.awaitingStart()) {
                release(round);
                round.state = "quit";
            } else {
                round.input.clear();
                round.state = "pausing";
                round.playback.cancel(round.media);
            }
            return;
        }
        if (!"playing".equals(round.state)) return;
        try {
            refreshMedia(round);
            if ("playing".equals(round.state)) round.pause(false);
        } catch (JSONException | RuntimeException failure) {
            fail(round, "经典会话暂停失败", failure);
        }
    }

    public static synchronized String poll(long id) {
        final Round round = current(id);
        try {
            refreshMedia(round);
            if ("starting".equals(round.state)) {
                final Rm64RoundMedia.Status media = round.media.status();
                round.acceptPlaybackOrigin(media.playbackRequest, media.playbackOriginUs);
            }
            if ("playing".equals(round.state)) round.advancePlaying();
            if (round.pk != null && round.core != null) {
                round.pk.pump(nowUs(), round.core, "playing".equals(round.state));
            }
        } catch (JSONException | RuntimeException failure) {
            fail(round, "经典会话推进失败", failure);
        }
        return packet(round);
    }

    public static synchronized String control(long id, String action) {
        final Round round = current(id);
        try {
            refreshMedia(round);
            switch (action) {
                case "start":
                    requireState(round, "ready");
                    if (!round.boardSet) throw new IllegalStateException("打歌画面还没有提供触控边界");
                    if (round.chart.startDelayMs == 0) round.startPlayback(START);
                    else {
                        round.records.started = System.currentTimeMillis();
                        round.apply(START);
                    }
                    break;
                case "pause":
                    requireState(round, "playing");
                    round.pause(true);
                    break;
                case "resumeCue":
                    if (!"pausing".equals(round.state)) requireState(round, "paused");
                    if (Rm64GameplayOwner.CURRENT.focused()) {
                        round.resumeDeadlineUs = nowUs() + 3_000_000L;
                        Rm64MenuAudio.classicButton(round.id, false);
                        if (round.cues != null) round.cues.playResume();
                    }
                    break;
                case "cancelResumeCue":
                    round.resumeDeadlineUs = 0;
                    round.resumeTouches.clear();
                    round.input.clear();
                    if (round.cues != null) round.cues.stopResume();
                    break;
                case "resume":
                    requireState(round, "paused");
                    // The focus event is queued on the game thread. A countdown finishing
                    // before that event is handled must still leave the transport paused.
                    if (round.resumeDeadlineUs != 0 && nowUs() >= round.resumeDeadlineUs &&
                            Rm64GameplayOwner.CURRENT.focused()) {
                        if (round.core.getLong("chartUs") < 0) {
                            final long resumeAt = nowUs();
                            round.discardInputBefore(resumeAt, true);
                            round.apply(RESUME, resumeAt);
                        } else round.startPlayback(RESUME);
                    }
                    break;
                case "confirmButton":
                case "backButton":
                    Rm64MenuAudio.classicButton(round.id, action.equals("backButton"));
                    break;
                case "st":
                case "fullCombo":
                    requireState(round, "playing");
                    round.advancePlaying();
                    if ("playing".equals(round.state)) round.apply(action.equals("st") ? ST : FULL_COMBO);
                    break;
                case "resultTickCue":
                case "resultRatingCue":
                    requireState(round, "result");
                    if (!Rm64GameplayOwner.CURRENT.focused() || round.resultCuesStopped || round.resultRatingRequested || round.cues == null) break;
                    if (action.equals("resultTickCue")) round.cues.playResultTick();
                    else {
                        round.resultRatingRequested = true;
                        round.cues.playResultRating();
                    }
                    break;
                case "stopResultCues":
                    requireState(round, "result");
                    round.resultCuesStopped = true;
                    if (round.cues != null) round.cues.stopResult();
                    break;
                case "quit":
                    if ("loading".equals(round.state) || "entry".equals(round.state) ||
                            "confirming".equals(round.state) || "ready".equals(round.state) ||
                            ("starting".equals(round.state) && round.playback.awaitingStart())) {
                        release(round);
                        round.state = "quit";
                    } else if ("playing".equals(round.state) || "paused".equals(round.state) ||
                            "pausing".equals(round.state) || "starting".equals(round.state)) {
                        round.apply(QUIT);
                    } else {
                        throw new IllegalStateException("当前状态无法退局");
                    }
                    break;
                case "retrySave":
                    if (!"save-failed".equals(round.records.record)) throw new IllegalStateException("当前没有可重试的保存");
                    round.records.save(round.core, round.chart);
                    break;
                case "close":
                    release(round);
                    round.state = "closed";
                    active = null;
                    Rm64MenuAudio.releaseGameplay(Rm64GameplayOwner.Mode.CLASSIC, round.id);
                    break;
                default:
                    throw new IllegalArgumentException("未知经典操作 " + action);
            }
        } catch (JSONException error) {
            fail(round, "经典操作回执无效", error);
        }
        return packet(round);
    }

    private static void requireState(Round round, String state) {
        if (!state.equals(round.state)) throw new IllegalStateException("经典会话当前状态为 " + round.state);
    }

    private static void refreshMedia(Round round) throws JSONException {
        if (round.media == null) return;
        final Rm64RoundMedia.Status media = round.media.status();
        round.playback.report(round.id, media);
        if ("FAILED".equals(media.audioState)) {
            round.error = media.audioError;
            if (round.core != null) round.apply(MEDIA_FAILURE);
            else fail(round, "经典音轨加载失败", new IOException(media.audioError));
            return;
        }
        if ("loading".equals(round.state) && Rm64ClassicPlayback.ready(media.audioState)) {
            round.loadingCompleted = 2;
            if (round.pk == null) {
                round.state = "entry";
                Log.i(TAG, "entry round=" + round.id + " role choices ready; audio idle");
                Log.i(TAG, "RM64_CLASSIC_ITEMS mode=" + (round.online == null ? "local" : "online")
                        + " count=" + round.entry.getJSONArray("items").length() + " wallet=" + (round.entryItems != null));
            } else {
                round.state = "confirming";
                round.records.pkAuthorizing = true;
                IO.execute(() -> authorizePk(round));
            }
        }
        if (round.core == null) return;
        if (media.generation != round.core.getLong("generation")) return;
        if ((round.pk == null || round.pk.items) && "confirming".equals(round.state) && Rm64ClassicPlayback.ready(media.audioState)) round.state = "ready";
        if ("pausing".equals(round.state) && round.playback.paused(media.playbackRequest, media.hostUs,
                round.core.getLong("hostUs"), media.audioState)) round.state = "paused";
    }

    private static void authorizePk(Round round) {
        try {
            synchronized (Rm64ClassicRound.class) {
                if (active != round || !"confirming".equals(round.state)) return;
            }
            round.pk.authorize();
            synchronized (Rm64ClassicRound.class) {
                if (active != round || !"confirming".equals(round.state)) return;
                if (round.pk.items) {
                    round.pk.entered();
                    round.state = "entry";
                } else {
                    confirmRound(round, false);
                    if ("confirming".equals(round.state)) {
                        round.pk.entered();
                        round.state = "ready";
                    }
                }
            }
        } catch (IOException | JSONException | RuntimeException failure) {
            synchronized (Rm64ClassicRound.class) {
                if (active == round && "confirming".equals(round.state)) {
                    round.records.pkCancelReason = "native_failed";
                    fail(round, "PK 开局未获确认", failure);
                }
            }
        } finally {
            synchronized (Rm64ClassicRound.class) {
                round.records.pkAuthorizing = false;
                round.records.sealPkWhenDrained();
            }
        }
    }

    private static Rm64ClassicFrame decodeCore(Round round, String json) throws JSONException {
        return Rm64ClassicFrame.decode(round.id, json);
    }

    private static Rm64ClassicFrame presentationCore(Round round) throws JSONException {
        final Rm64ClassicFrame core = round.core;
        final SongProgress progress = round.songProgress;
        progress.update(round.state, core.getLong("judgeUs"));
        core.put("songProgress", new JSONObject().put("visible", progress.visible)
                .put("numeratorUs", progress.numeratorUs)
                .put("denominatorUs", progress.denominatorUs(core.getLong("durationUs"))));
        return core;
    }

    private static void fail(Round round, String context, Throwable failure) {
        round.error = context + " · " + failure.getMessage();
        round.state = "failed";
        Log.e(TAG, "failed round=" + round.id + " reason=" + round.error);
        release(round);
    }

    private static void release(Round round) {
        if (round.cues != null) {
            round.cues.close();
            round.cues = null;
        }
        releaseGameplay(round);
    }

    private static void releaseGameplay(Round round) {
        if (round.onlineMedia != null) round.onlineMedia.cancel();
        round.records.cancelBeforeBegin();
        round.preparedCore = null;
        round.input.clear();
        round.resumeDeadlineUs = 0;
        round.resumeContacts = NO_EDGES;
        round.resumeTouches.clear();
        round.touches.clear();
        round.playback.close(round.media, round.records);
        round.presentationVideo = null;
        round.media = null;
        if (round.nativeOpen) {
            closeNative(round.id);
            round.nativeOpen = false;
        }
        round.records.release();
    }

    private static String packet(Round round) {
        try {
            final JSONArray heldLanes = new JSONArray();
            final int held = "playing".equals(round.state) ? round.touches.heldMask() : 0;
            for (int lane = 0; (held >>> lane) != 0; ++lane) {
                if ((held & (1 << lane)) != 0) heldLanes.put(lane);
            }
            final JSONObject result = new JSONObject().put("roundId", round.id).put("state", round.state)
                    .put("receipt", ++round.receipt)
                    .put("scrollSpeed", round.scrollSpeed).put("travelUs", round.travelUs)
                    .put("customScroll", round.customScroll)
                    .put("classicOptions", round.options.json(round.judgeOffsetMs))
                    .put("panel", round.panelWire)
                    .put("heldLanes", heldLanes)
                    .put("recordState", round.records.record).put("error", round.error).put("recordError", round.records.recordError);
            if (round.pk != null) result.put("pkOpponent", round.pk.opponent()).put("pkItems", round.pk.items);
            if (round.entryPurchasePending) result.put("entryPurchasePending", true);
            if (round.entryItems != null) result.put("entryPurchases", true);
            if (round.records.newLocalRecord) result.put("newLocalRecord", true);
            if (round.resumeDeadlineUs != 0) result.put("resumeCountdownUs",
                    Math.max(0L, round.resumeDeadlineUs - nowUs()));
            if (round.chart != null) result.put("background", round.chart.background).put("titleImage", round.chart.titleImage);
            if (round.panelRoleId != 0) result.put("panelRoleId", round.panelRoleId);
            if ("loading".equals(round.state) || "entry".equals(round.state) || "confirming".equals(round.state)) {
                if (round.online == null) {
                    final String phase = new String[]{"chart", "media", "complete"}[round.loadingCompleted];
                    result.put("loading", new JSONObject().put("phase", phase)
                            .put("completed", round.loadingCompleted).put("total", 2));
                } else {
                    result.put("loading", round.onlineMedia.progress(round.loadingCompleted == 2));
                }
            }
            if ("entry".equals(round.state) || ("confirming".equals(round.state) && !round.records.pkAuthorizing)) {
                result.put("entry", round.entry).put("entryError", round.entryError);
            }
            result.put("selectedRole", round.selectedRole);
            if (round.media != null) {
                final Rm64RoundMedia.Status media = round.media.status();
                result.put("audioState", media.audioState).put("audioSeeks", media.audioSeeks);
                if (media.audio != null) result.put("audioPtsUs", media.audio.actualPtsUs)
                        .put("audioDriftUs", media.audio.driftUs);
                if (round.backgroundVideo) {
                    result.put("backgroundVideo", true).put("videoError", media.videoError);
                    final Rm64RoundMedia.VideoFrame frame = media.video;
                    round.presentationVideo = frame;
                    if (frame != null) result.put("videoFrame", new JSONObject()
                        .put("sequence", frame.command).put("generation", frame.generation).put("ptsUs", frame.ptsUs)
                        .put("targetPtsUs", frame.targetPtsUs)
                        .put("width", frame.width).put("height", frame.height).put("rotation", frame.rotationDegrees)
                        .put("colorStandard", frame.colorStandard).put("colorRange", frame.colorRange));
                }
            }
            return round.core == null ? result.put("core", JSONObject.NULL).toString()
                    : presentationCore(round).pack(result);
        } catch (JSONException error) {
            throw new IllegalStateException("无法生成经典会话回执", error);
        }
    }
}
