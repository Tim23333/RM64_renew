package com.cocos.game;

import android.content.SharedPreferences;
import android.database.sqlite.SQLiteException;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import com.cocos.lib.GlobalObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Android owner of one Classic handle, its media and its single record transaction. */
public final class Rm64ClassicRound {
    private static final String TAG = "RM64Classic";
    private static final int SNAPSHOT = 0, START = 1, STEP = 2, PAUSE = 3, RESUME = 4, ST = 5,
            FULL_COMBO = 6, QUIT = 7, MEDIA_FAILURE = 8;
    private static final int DOWN = 0, MOVE = 1, UP = 2, CANCEL_ALL = 3;
    private static final int PLAYING = 2, PAUSED = 3, COMPLETED = 4, FAILED = 5;
    private static final int ST_MANUAL = 2;
    private static final List<String> ONLINE_LOAD_ORDER = Arrays.asList("cover", "background", "audio", "chart", "video");
    private static final int[] NO_EDGES = new int[0];
    private static final long[] NO_STAMPS = new long[0];
    private static final AtomicLong ROUNDS = new AtomicLong(System.currentTimeMillis());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "rm64-classic-io"));
    private static Round active;

    static { System.loadLibrary("rm64classic_bridge"); }

    private static native String prepareNative(byte[] imd, long roundId, int keys, int difficulty, int role,
            int superTime, boolean mirror, int customTravelUs);
    private static native String startPrerollNative(long roundId, long hostUs, int delayMs);
    private static native String stepNative(long roundId, long hostUs, int command, int[] edges, long[] stamps);
    private static native String configureItemsNative(long roundId, int[] itemIds);
    private static native String setJudgeOffsetNative(long roundId, int judgeOffsetMs);
    private static native void closeNative(long roundId);
    static native String roleDefinitionNative(int roleId);

    private static final class Edge {
        final int id, action, lane;
        final long at;
        Edge(int id, int action, int lane, long at) {
            this.id = id;
            this.action = action;
            this.lane = lane;
            this.at = at;
        }
    }

    /** Local input projection and the display state of edges accepted by this round. */
    static final class Touches {
        // 1.8.4-personal old judgement rectangles (0x5088B8 / 0x508918 / 0x508978).
        private static final int[][] INNER_EDGES = {
            {260, 480, 703}, {206, 388, 570, 753}, {176, 327, 480, 629, 782},
        };
        private final HashMap<Integer, Integer> contacts = new HashMap<>();
        private final HashSet<Integer> uiContacts = new HashSet<>();

        static boolean controlHit(float left, float top, float right, float bottom, float x, float y) {
            return x >= 0 && x < 1 && y >= 0 && y <= 1 &&
                    x >= left && x < right && y >= top && y < bottom;
        }

        static boolean validRect(float left, float top, float right, float bottom) {
            return left < right && top < bottom && !Float.isInfinite(right - left) && !Float.isInfinite(bottom - top);
        }

        boolean belongsToUi(int id, int action, boolean uiButtonHit) {
            if (action == DOWN && uiButtonHit) uiContacts.add(id);
            return action == UP ? uiContacts.remove(id) : uiContacts.contains(id);
        }

        void cancelUi() { uiContacts.clear(); }

        static int laneAt(int keys, float left, float top, float right, float bottom, float x, float y) {
            if (!(x >= left && x < right && x >= 0 && x < 1 && y >= top && y <= bottom && y >= 0 && y <= 1)) return -1;
            final int[] edges = INNER_EDGES[keys - 4];
            final float width = right - left;
            for (int lane = 0; lane < edges.length; ++lane) {
                if (x < left + width * (edges[lane] / 960f)) return lane;
            }
            return edges.length;
        }

        void accept(int[] edges) {
            for (int i = 0; i < edges.length; i += 3) {
                final int id = edges[i], action = edges[i + 1], lane = edges[i + 2];
                accept(id, action, lane);
            }
        }

        void accept(int id, int action, int lane) {
            switch (action) {
                case DOWN: contacts.putIfAbsent(id, lane); break;
                case MOVE: contacts.replace(id, lane); break;
                case UP: contacts.remove(id); break;
                case CANCEL_ALL: contacts.clear(); break;
            }
        }

        void copyFrom(Touches source) {
            clear();
            contacts.putAll(source.contacts);
        }

        void retainResumeContact(int id, int action, int lane) {
            if (action == UP || (action == MOVE && contacts.getOrDefault(id, -1) != lane)) contacts.remove(id);
        }

        int[] resumeEdges() {
            return contacts.entrySet().stream().filter(contact -> contact.getValue() >= 0)
                    .sorted(java.util.Map.Entry.comparingByKey())
                    .flatMapToInt(contact -> java.util.stream.IntStream.of(contact.getKey(), DOWN, contact.getValue()))
                    .toArray();
        }

        int heldMask() {
            int mask = 0;
            for (int lane : contacts.values()) if (lane >= 0) mask |= 1 << lane;
            return mask;
        }

        void clear() {
            contacts.clear();
            cancelUi();
        }
    }

    private static final class Round {
        final long id = ROUNDS.incrementAndGet();
        final String run;
        final Rm64Online.PlayAccess online;
        final Rm64PkRun pk;
        final Rm64OnlineHttp.CoverTransfer onlineTransfer;
        final ArrayList<Edge> input = new ArrayList<>();
        final Touches touches = new Touches();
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
        final Touches resumeTouches = new Touches();
        long resumeDeadlineUs;
        int[] resumeContacts = NO_EDGES;
        Rm64ClassicLibrary.Chart chart;
        Rm64LocalRunOwner.Target localTarget;
        Rm64LocalRun localResult;
        String preparedCore;
        JSONObject entry;
        Rm64ClassicItemStore entryItems;
        boolean entryPurchasePending;
        final JSONObject selectedRole;
        String entryError;
        int loadingCompleted;
        long onlineLoadingTotal;
        volatile long onlineLoadingBytes;
        volatile String onlineLoadingCover;
        Rm64RoundMedia media;
        Rm64RoundMedia.VideoFrame presentationVideo;
        boolean backgroundVideo;
        Rm64ClassicCueAudio cues;
        JSONObject core;
        String state = "loading", record = "none", error, recordError, reportedAudioState;
        long started, played, receipt, reportedAudioHost;
        long playbackRequest;
        int pendingPlayback;
        boolean nativeOpen, boardSet, manualSuperTimeReady;
        boolean preparationDone, pkAuthorizing, pkReleaseRequested, pkDrainDone = true, pkSealScheduled;
        volatile boolean pkMusicUncertain;
        String pkCancelReason = "user_cancel";
        Rm64OnlinePlayCache.Transfer cacheTransfer;
        Rm64OnlineResultOutbox.RunIntent onlineIntent;
        boolean resultCuesStopped, resultRatingRequested, newLocalRecord;
        float left, top, right, bottom, pauseLeft, pauseTop, pauseRight, pauseBottom, stLeft, stTop, stRight, stBottom;

        Round(Rm64ClassicLibrary.ClassicSettingsSnapshot settings, CustomSpeed speed,
                Rm64Online.PlayAccess online, Rm64PkRun pk) throws JSONException {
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
            this.onlineTransfer = online == null ? null : new Rm64OnlineHttp.CoverTransfer();
            this.panelRoleId = "role".equals(panel.skin) && roleId >= 1002 && roleId <= 1016 ? roleId : 0;
            selectedRole = roleId == 0 ? null : Rm64ClassicLibrary.classicRole(roleId);
            customScroll = speed.enabled;
            travelUs = customScroll ? speed.travelUs() : Rm64ClassicLibrary.travelUs(scrollSpeed);
            songProgress = new SongProgress(travelUs);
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

        CustomSpeed(boolean enabled, float speed) {
            if (!(speed >= .5f && speed <= 10f)) throw new IllegalArgumentException("速度必须在 0.5–10.0 之间");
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

        int travelUs() { return (int) Math.round((double) (float) (2500.0 / speed) * 1000.0); }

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
                        round.preparationDone = true;
                        sealPkWhenDrained(round);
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
        Rm64MenuAudio.claimGameplay("classic", round.id, true);
        active = round;
        return round;
    }

    private static void prepareRound(Round round, String chartId) {
        try {
            final Rm64ClassicLibrary.Chart chart = Rm64ClassicLibrary.chart(chartId);
            if (!round.localLibraryId.equals(chart.libraryId)) throw new IOException("曲库已变化，请重新选择谱面");
            round.localTarget = Rm64LocalRunOwner.freeze(chart.audioRoot, chart.libraryId);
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
            final int level;
            switch (selection.difficulty) {
                case "ez": level = 0; break;
                case "nm": level = 1; break;
                case "hd": level = 2; break;
                case "mx": level = 3; break;
                case "sp": level = 4; break;
                default: throw new IOException("当前经典核心暂不支持此谱面的难度");
            }
            final Rm64OnlinePlayManifest manifest = online.transport.manifest(online.access(), selection,
                    online.capabilities, round.onlineTransfer);
            if (round.pk != null && !round.pk.contentSha256.equals(manifest.contentSha256)) {
                throw new IOException("PK 指定媒体与服务器曲目清单不一致");
            }
            final File root = Rm64LibraryLocation.onlineRoot(online.context);
            final Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(root);
            final Rm64OnlinePlayCache.Transfer transfer = new Rm64OnlinePlayCache.Transfer(round.run,
                    round.onlineTransfer::cancel);
            synchronized (Rm64ClassicRound.class) {
                if (active != round || !"loading".equals(round.state)) return;
                round.cacheTransfer = transfer;
                round.onlineLoadingTotal = manifest.totalBytes;
            }
            final HashMap<String, Rm64OnlinePlayCache.Resolved> media = new HashMap<>();
            final ArrayList<Rm64OnlinePlayManifest.Asset> ordered = new ArrayList<>(manifest.assets);
            ordered.sort(Comparator.comparingInt(asset -> ONLINE_LOAD_ORDER.indexOf(asset.kind)));
            final HashSet<String> counted = new HashSet<>();
            long verifiedBytes = 0;
            int downloads = 0;
            for (Rm64OnlinePlayManifest.Asset ref : ordered) {
                final long priorBytes = verifiedBytes;
                final boolean unique = counted.add(ref.assetId);
                online.access();
                final Rm64OnlinePlayCache.Asset asset = new Rm64OnlinePlayCache.Asset(online.server, ref.assetId,
                        ref.sha256, ref.bytes, ref.kind, ref.mediaType);
                final boolean[] downloaded = {false};
                final Rm64OnlinePlayCache.Resolved resolved = cache.get(asset, round.run, transfer, (entry, output, owner) -> {
                    try {
                        online.transport.download(online.access(), manifest, ref, online.capabilities,
                                output, round.onlineTransfer);
                        downloaded[0] = true;
                    } catch (JSONException failure) {
                        throw new IOException("在线媒体回执无效", failure);
                    }
                }, bytes -> {
                    if (unique) round.onlineLoadingBytes = priorBytes + bytes;
                });
                if (downloaded[0]) downloads++;
                media.put(ref.kind, resolved);
                if ("cover".equals(ref.kind)) round.onlineLoadingCover = resolved.file.getPath();
                if (unique) verifiedBytes += resolved.bytes;
                round.onlineLoadingBytes = verifiedBytes;
            }
            if (!manifest.contentSha256.equals(cache.aggregate(media, round.run, transfer))) {
                throw new IOException("在线媒体整组校验不一致");
            }
            final Rm64OnlinePlayCache.Resolved chart = media.get("chart");
            final Rm64OnlinePlayCache.Resolved audio = media.get("audio");
            Log.i(TAG, "RM64_ONLINE_PLAY verified round=" + round.id + " keys=" + selection.keys
                    + " difficulty=" + selection.difficulty + " checked=" + media.size() + " downloads=" + downloads);
            if (round.pk == null) {
                final Rm64OnlineResultOutbox.RunIntent intent = online.intent(selection, round.run, round.roleId,
                        round.selectedRole == null ? 0 : round.selectedRole.getInt("level"));
                Rm64Online.outbox(online.context).arm(intent);
                synchronized (Rm64ClassicRound.class) {
                    if (active != round || !"loading".equals(round.state)) {
                        Rm64Online.outbox(online.context).cancelBeforeBegin(intent.key, intent.sha256);
                        return;
                    }
                    round.onlineIntent = intent;
                }
            }
            final Rm64OnlinePlayCache.Resolved video = media.get("video");
            prepareMedia(round, new Rm64ClassicLibrary.Chart(selection.songId, selection.chartId,
                    selection.chartRevision, chart.sha256, round.pk == null ? "" : round.pk.title,
                    round.pk == null ? "" : round.pk.artist, selection.keys, level, manifest.rating,
                    root, chart.file, audio.file, audio.sha256, media.get("background").file, media.get("cover").file),
                    video == null ? null : root.toPath().relativize(video.file.toPath()).toString());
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
                round.pkCancelReason = "resource_failed";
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
                follow(round);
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
            final JSONObject adjusted = decodeCore(round, setJudgeOffsetNative(id, judgeOffsetMs));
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
        final long at = nowUs();
        final boolean regrip = frozen && (round.resumeDeadlineUs == 0 || at < round.resumeDeadlineUs);
        final int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            round.touches.cancelUi();
            if (regrip) round.resumeTouches.clear();
            else round.input.add(new Edge(0, CANCEL_ALL, -1, at));
            return;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            for (int index = 0; index < event.getPointerCount(); ++index) capture(round, view, event, index, MOVE, at, regrip);
        } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN ||
                action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            capture(round, view, event, event.getActionIndex(),
                    action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN ? DOWN : UP, at, regrip);
        }
    }

    private static void capture(Round round, View view, MotionEvent event, int index, int action, long at, boolean regrip) {
        final int[] location = new int[2];
        view.getLocationInWindow(location);
        final float x = (event.getX(index) - location[0]) / view.getWidth();
        final float y = (event.getY(index) - location[1]) / view.getHeight();
        final int id = event.getPointerId(index);
        final boolean pauseHit = Touches.controlHit(round.pauseLeft, round.pauseTop, round.pauseRight, round.pauseBottom, x, y);
        final boolean uiHit = action == DOWN && (pauseHit || (round.manualSuperTimeReady &&
                Touches.controlHit(round.stLeft, round.stTop, round.stRight, round.stBottom, x, y)));
        // Keep delivering MotionEvents to Cocos. UI-owned contacts never enter the judge.
        if (round.touches.belongsToUi(id, action, uiHit)) return;
        final int lane = Touches.laneAt(round.chart.keys, round.left, round.top, round.right, round.bottom, x, y);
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
            if (round.pendingPlayback == START) {
                release(round);
                round.state = "quit";
            } else {
                round.pendingPlayback = 0;
                round.input.clear();
                round.state = "pausing";
                round.media.cancelPlayback(++round.playbackRequest);
            }
            return;
        }
        if (!"playing".equals(round.state)) return;
        try {
            refreshMedia(round);
            if ("playing".equals(round.state)) pause(round, false);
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
                if (media.playbackRequest == round.playbackRequest && media.playbackOriginUs >= 0) {
                    final int command = round.pendingPlayback;
                    round.pendingPlayback = 0;
                    if (command == START) round.started = System.currentTimeMillis();
                    // Keep touches after real output began while its timestamp was settling.
                    discardInputBefore(round, media.playbackOriginUs, command == RESUME);
                    apply(round, command, media.playbackOriginUs);
                }
            }
            if ("playing".equals(round.state)) advancePlaying(round);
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
                    if (round.chart.startDelayMs == 0) startPlayback(round, START);
                    else {
                        round.started = System.currentTimeMillis();
                        apply(round, START);
                    }
                    break;
                case "pause":
                    requireState(round, "playing");
                    pause(round, true);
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
                            discardInputBefore(round, resumeAt, true);
                            apply(round, RESUME, resumeAt);
                        } else startPlayback(round, RESUME);
                    }
                    break;
                case "confirmButton":
                case "backButton":
                    Rm64MenuAudio.classicButton(round.id, action.equals("backButton"));
                    break;
                case "st":
                case "fullCombo":
                    requireState(round, "playing");
                    advancePlaying(round);
                    if ("playing".equals(round.state)) apply(round, action.equals("st") ? ST : FULL_COMBO);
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
                            ("starting".equals(round.state) && round.pendingPlayback == START)) {
                        release(round);
                        round.state = "quit";
                    } else if ("playing".equals(round.state) || "paused".equals(round.state) ||
                            "pausing".equals(round.state) || "starting".equals(round.state)) {
                        apply(round, QUIT);
                    } else {
                        throw new IllegalStateException("当前状态无法退局");
                    }
                    break;
                case "retrySave":
                    if (!"save-failed".equals(round.record)) throw new IllegalStateException("当前没有可重试的保存");
                    save(round);
                    break;
                case "close":
                    release(round);
                    round.state = "closed";
                    active = null;
                    Rm64MenuAudio.releaseGameplay("classic", round.id);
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

    private static void discardInputBefore(Round round, long hostUs, boolean resuming) {
        int first = 0;
        while (first < round.input.size() && round.input.get(first).at < hostUs) {
            final Edge edge = round.input.get(first++);
            if (resuming) {
                // A held contact must survive the gap until the core actually resumes.
                if (edge.action == CANCEL_ALL) round.resumeTouches.clear();
                else round.resumeTouches.retainResumeContact(edge.id, edge.action, edge.lane);
            }
        }
        if (resuming) round.resumeContacts = round.resumeTouches.resumeEdges();
        round.input.subList(0, first).clear();
    }

    private static void advancePlaying(Round round) throws JSONException {
        final long now = nowUs();
        final long zero = prerollZeroHostUs(round);
        if (now < zero) {
            apply(round, STEP, now);
            return;
        }

        // Drain negative-time input, then freeze exactly at chart zero. Following a
        // playing snapshot at zero would start audio before its output anchor.
        apply(round, STEP, zero - 1);
        if (!"playing".equals(round.state)) return;
        final boolean focused = Rm64GameplayOwner.CURRENT.focused();
        freeze(round, zero, focused);
        if ("pausing".equals(round.state) && focused) startPlayback(round, RESUME);
        else round.input.clear();
    }

    private static long prerollZeroHostUs(Round round) throws JSONException {
        final long chartUs = round.core.getLong("chartUs");
        return chartUs < 0 ? round.core.getLong("hostUs") - chartUs : Long.MAX_VALUE;
    }

    private static void pause(Round round, boolean preserveContacts) throws JSONException {
        final long now = nowUs();
        final long zero = prerollZeroHostUs(round);
        apply(round, STEP, now >= zero ? zero - 1 : now);
        if (!"playing".equals(round.state)) return;
        if (round.cues != null) round.cues.stopAll();
        final boolean retain = preserveContacts && Rm64GameplayOwner.CURRENT.focused();
        freeze(round, zero == Long.MAX_VALUE ? nowUs() : Math.min(now, zero), retain);
        // A release queued after the zero boundary still cancels a saved regrip.
        discardInputBefore(round, Long.MAX_VALUE, now >= zero && retain);
    }

    private static void freeze(Round round, long hostUs, boolean preserveContacts) throws JSONException {
        if (preserveContacts) round.resumeTouches.copyFrom(round.touches);
        apply(round, PAUSE, hostUs);
    }

    private static void startPlayback(Round round, int command) {
        round.pendingPlayback = command;
        round.state = "starting";
        final long request = ++round.playbackRequest;
        if (round.pk == null || command != START) round.media.startPlayback(request);
        else {
            try { round.pk.requestingAudio(); }
            catch (IOException | JSONException local) {
                round.pkCancelReason = "native_failed";
                fail(round, "PK 开始事实无法保存", local);
                return;
            }
            round.media.startPlayback(request, chartUs -> {
                try { round.pk.music(System.currentTimeMillis(), chartUs); }
                catch (IOException | JSONException failure) {
                    round.pkMusicUncertain = true;
                    throw new IllegalStateException("PK 音轨事实未能写入", failure);
                }
            });
        }
    }

    private static long nowUs() { return System.nanoTime() / 1000; }

    private static void refreshMedia(Round round) throws JSONException {
        if (round.media == null) return;
        final Rm64RoundMedia.Status media = round.media.status();
        if (!media.audioState.equals(round.reportedAudioState) ||
                (media.audio != null && media.audio.hostUs - round.reportedAudioHost >= 5_000_000)) {
            round.reportedAudioState = media.audioState;
            if (media.audio != null) round.reportedAudioHost = media.audio.hostUs;
            Log.i(TAG, "audio round=" + round.id + " state=" + media.audioState + " seeks=" + media.audioSeeks
                    + (media.audio == null ? "" : " ptsUs=" + media.audio.actualPtsUs + " driftUs=" + media.audio.driftUs
                    + " anchor=" + media.audio.hasAnchor));
        }
        if ("FAILED".equals(media.audioState)) {
            round.error = media.audioError;
            if (round.core != null) apply(round, MEDIA_FAILURE);
            else fail(round, "经典音轨加载失败", new IOException(media.audioError));
            return;
        }
        if ("loading".equals(round.state) && ("READY".equals(media.audioState) ||
                "WAITING_FOR_ZERO".equals(media.audioState))) {
            round.loadingCompleted = 2;
            if (round.pk == null) {
                round.state = "entry";
                Log.i(TAG, "entry round=" + round.id + " role choices ready; audio idle");
                Log.i(TAG, "RM64_CLASSIC_ITEMS mode=" + (round.online == null ? "local" : "online")
                        + " count=" + round.entry.getJSONArray("items").length() + " wallet=" + (round.entryItems != null));
            } else {
                round.state = "confirming";
                round.pkAuthorizing = true;
                IO.execute(() -> authorizePk(round));
            }
        }
        if (round.core == null) return;
        if (media.generation != round.core.getLong("generation")) return;
        if ((round.pk == null || round.pk.items) && "confirming".equals(round.state) && ("READY".equals(media.audioState) ||
                "WAITING_FOR_ZERO".equals(media.audioState))) round.state = "ready";
        if ("pausing".equals(round.state) && media.playbackRequest == round.playbackRequest &&
                media.hostUs >= round.core.getLong("hostUs") &&
                ("PAUSED".equals(media.audioState) || "WAITING_FOR_ZERO".equals(media.audioState) ||
                "ENDED".equals(media.audioState))) round.state = "paused";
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
                    round.pkCancelReason = "native_failed";
                    fail(round, "PK 开局未获确认", failure);
                }
            }
        } finally {
            synchronized (Rm64ClassicRound.class) {
                round.pkAuthorizing = false;
                sealPkWhenDrained(round);
            }
        }
    }

    private static void apply(Round round, int command) throws JSONException {
        apply(round, command, nowUs());
    }

    private static void apply(Round round, int command, long hostUs) throws JSONException {
        if (!round.nativeOpen) throw new IllegalStateException("经典原生会话没有打开");
        final int priorHands = command == RESUME ? round.core.getJSONArray("holdEffects").length() : 0;
        final int priorRepairs = command == RESUME ? roleRepairRemaining(round.core) : 0;
        final int priorEnding = round.core.getInt("ending");
        final int priorSuperTimeStarts = round.core.getJSONObject("st").getInt("starts");
        int count = 0;
        if (command == STEP) {
            while (count < round.input.size() && round.input.get(count).at <= hostUs) ++count;
        }
        final int[] edges = command == RESUME ? round.resumeContacts : count == 0 ? NO_EDGES : new int[count * 3];
        final long[] stamps = edges.length == 0 ? NO_STAMPS : new long[edges.length / 3];
        if (command == RESUME) {
            java.util.Arrays.fill(stamps, hostUs);
            round.resumeContacts = NO_EDGES;
            round.resumeDeadlineUs = 0;
            round.resumeTouches.clear();
            round.touches.clear();
        }
        for (int i = 0; i < count; ++i) {
            final Edge edge = round.input.get(i);
            edges[i * 3] = edge.id;
            edges[i * 3 + 1] = edge.action;
            edges[i * 3 + 2] = edge.lane;
            stamps[i] = edge.at;
        }
        if (command == STEP) round.input.subList(0, count).clear();
        try {
            final String snapshot = command == START && round.chart.startDelayMs != 0
                    ? startPrerollNative(round.id, hostUs, round.chart.startDelayMs)
                    : stepNative(round.id, hostUs, command, edges, stamps);
            round.core = decodeCore(round, snapshot);
        } catch (RuntimeException failure) {
            fail(round, "经典原生操作失败", failure);
            return;
        }
        follow(round);
        final int phase = round.core.getInt("phase");
        final JSONObject superTime = round.core.getJSONObject("st");
        round.manualSuperTimeReady = phase == PLAYING && superTime.getInt("mode") == ST_MANUAL &&
                superTime.getBoolean("ready");
        if (phase != PLAYING) round.touches.clear();
        if (phase == PLAYING) {
            if (round.cues != null && superTime.getInt("starts") > priorSuperTimeStarts) round.cues.playSuperTime();
            if (round.cues != null && priorEnding == 0 && round.core.getInt("ending") == 1) round.cues.playAllCombo();
            if (command == STEP || command == RESUME) round.touches.accept(edges);
            round.state = "playing";
            if (command == START && round.onlineIntent != null) markOnlineBegin(round);
        } else if (phase == PAUSED) {
            round.state = "pausing";
        } else if (phase == COMPLETED) {
            round.state = "result";
            round.played = Math.max(round.started, System.currentTimeMillis());
            final JSONObject result = round.core.getJSONObject("result");
            Log.i(TAG, "result round=" + round.id + " run=" + round.run + " result=" + result);
            save(round);
            if (round.cues != null) round.cues.stopAll();
            releaseGameplay(round);
        } else if (phase == FAILED) {
            if (round.pk != null && round.started != 0) savePk(round);
            if (round.onlineIntent != null && round.started != 0) saveOnline(round);
            round.state = "failed";
            release(round);
        } else if (command == QUIT) {
            if (round.pk != null && round.started != 0) savePk(round);
            if (round.onlineIntent != null && round.started != 0) saveOnline(round);
            round.state = "quit";
            release(round);
        }
        if (command == PAUSE || command == RESUME) {
            Log.i(TAG, "hold round=" + round.id + " command=" + command
                    + " candidates=" + edges.length / 3 + " before=" + priorHands
                    + " active=" + round.core.getJSONArray("holdEffects")
                    + " repairsSpent=" + (command == RESUME ? priorRepairs - roleRepairRemaining(round.core) : 0));
        }
        if (command != STEP || phase != PLAYING) {
            Log.i(TAG, "transition round=" + round.id + " command=" + command + " state=" + round.state
                    + " chartUs=" + round.core.getLong("chartUs"));
        }
    }

    private static int roleRepairRemaining(JSONObject core) throws JSONException {
        final JSONArray skills = core.getJSONArray("roleSkills");
        for (int i = 0; i < skills.length(); ++i) {
            final JSONObject skill = skills.getJSONObject(i);
            final int id = skill.getInt("id");
            if (id == 10 || id == 20) return skill.getInt("remaining");
        }
        return 0;
    }

    private static JSONObject decodeCore(Round round, String json) throws JSONException {
        final JSONObject core = new JSONObject(json);
        if (core.getLong("roundId") != round.id) throw new JSONException("经典原生会话编号与宿主不一致");
        return core.put("roundId", round.id);
    }

    private static JSONObject presentationCore(Round round) throws JSONException {
        final JSONObject core = round.core;
        final SongProgress progress = round.songProgress;
        progress.update(round.state, core.getLong("judgeUs"));
        return core.put("songProgress", new JSONObject().put("visible", progress.visible)
                .put("numeratorUs", progress.numeratorUs)
                .put("denominatorUs", progress.denominatorUs(core.getLong("durationUs"))));
    }

    private static void follow(Round round) throws JSONException {
        final JSONObject core = round.core;
        if (round.media != null) round.media.follow(round.id, core.getLong("generation"), core.getLong("hostUs"),
                core.getLong("chartUs"), core.getInt("phase"), core.getInt("rateNumerator"));
    }

    private static void save(Round round) throws JSONException {
        if (round.pk != null) {
            savePk(round);
            return;
        }
        if (round.onlineIntent != null) {
            saveOnline(round);
            return;
        }
        final JSONObject result = round.core.getJSONObject("result");
        if (!result.getBoolean("eligible")) return;
        final int role = result.getInt("roleId");
        final int level = result.getInt("roleLevel");
        final long score = result.getLong("score");
        round.record = "saving";
        round.recordError = null;
        IO.execute(() -> {
            String error = null;
            String outcome = "save-failed";
            boolean newRecord = false;
            try {
                if (round.localResult == null) {
                    if (score < 0 || score > Integer.MAX_VALUE) throw new IOException("无效的完整成绩");
                    final String roleName = role == 0 ? "未使用角色" : Rm64ClassicLibrary.classicRole(role).getString("name");
                    final Rm64ClassicLibrary.Chart chart = round.chart;
                    round.localResult = new Rm64LocalRun(round.localTarget.libraryId, round.run,
                        chart.song, chart.id, chart.revision, chart.storedTitle, roleName,
                        0, chart.keys, chart.difficulty, role, level, (int) score, 0,
                        round.started, round.played);
                }
                final String saved = Rm64LocalRunOwner.save(GlobalObject.getActivity().getApplicationContext(),
                    round.localTarget, round.localResult);
                if ("pending".equals(saved)) throw new IOException("成绩已持久排队，提交未确认，请重试");
                outcome = saved;
                if ("saved".equals(saved)) {
                    try {
                        newRecord = Rm64ClassicLibrary.isNewLocalRecord(round.chart, round.run, score);
                    } catch (IOException | SQLiteException historyError) {
                        Log.w(TAG, "cannot determine local result record round=" + round.id, historyError);
                    }
                }
            } catch (IOException | JSONException | RuntimeException failure) {
                error = failure.getClass().getSimpleName() + " · " + failure.getMessage();
            }
            synchronized (Rm64ClassicRound.class) {
                round.newLocalRecord = newRecord;
                round.record = outcome;
                round.recordError = error;
                Log.i(TAG, "record round=" + round.id + " run=" + round.run + " state=" + round.record
                        + " score=" + score);
            }
        });
    }

    private static void markOnlineBegin(Round round) throws JSONException {
        final int role = round.core.getInt("roleId"), level = round.core.getInt("roleLevel");
        final long started = round.started;
        final Rm64OnlineResultOutbox.RunIntent intent = round.onlineIntent;
        IO.execute(() -> {
            try {
                Rm64Online.outbox(round.online.context).begin(intent.key, intent.sha256, started, role, level,
                        Rm64OnlineHttp.JUDGEMENT);
            } catch (RuntimeException failure) {
                Log.w(TAG, "在线开局记录失败 round=" + round.id, failure);
            }
        });
    }

    private static void saveOnline(Round round) throws JSONException {
        if ("saving".equals(round.record) || "saved".equals(round.record) || round.started == 0) return;
        final JSONObject result = round.core.getJSONObject("result");
        if (result.getInt("roleId") != round.roleId || result.getInt("roleLevel") !=
                (round.selectedRole == null ? 0 : round.selectedRole.getInt("level"))) {
            round.record = "save-failed";
            round.recordError = "终局角色与开始时不同";
            return;
        }
        final String outcome = new String[]{"completed", "failed", "quit"}[result.getInt("outcome")];
        final int score = result.getInt("score");
        final int role = result.getInt("roleId"), level = result.getInt("roleLevel");
        if (round.played == 0) round.played = Math.max(round.started, System.currentTimeMillis());
        final long played = round.played;
        final Rm64OnlineResultOutbox.RunIntent intent = round.onlineIntent;
        round.record = "saving";
        round.recordError = null;
        IO.execute(() -> {
            String error = null;
            try {
                final Rm64OnlineResultOutbox outbox = Rm64Online.outbox(round.online.context);
                outbox.begin(intent.key, intent.sha256, round.started, role, level, Rm64OnlineHttp.JUDGEMENT);
                outbox.freeze(intent.key, intent.sha256, score, outcome, played);
                Rm64Online.submitResults(round.online);
            } catch (RuntimeException failure) {
                error = failure.getMessage();
                Log.w(TAG, "在线成绩写入失败 round=" + round.id, failure);
            }
            synchronized (Rm64ClassicRound.class) {
                round.record = error == null ? "saved" : "save-failed";
                round.recordError = error;
            }
        });
    }

    private static void savePk(Round round) throws JSONException {
        try {
            if (round.played == 0) round.played = Math.max(round.started, System.currentTimeMillis());
            round.pk.finish(round.core.getJSONObject("result"), round.played);
            if (round.pkSealScheduled) round.pk.released();
            round.record = "saved";
            round.recordError = null;
        } catch (IOException failure) {
            round.record = "save-failed";
            round.recordError = failure.getMessage();
        }
    }

    private static void sealPkWhenDrained(Round round) {
        if (round.pk == null || !round.pkReleaseRequested || !round.preparationDone || !round.pkDrainDone
                || round.pkAuthorizing || round.pkSealScheduled) return;
        round.pkSealScheduled = true;
        if (round.pkMusicUncertain || "save-failed".equals(round.record)) return;
        try { round.pk.cancel(round.pkCancelReason); }
        catch (IOException | JSONException failure) { Log.w(TAG, "PK terminal journal pending", failure); }
        finally { round.pk.released(); }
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
        if (round.cacheTransfer != null) round.cacheTransfer.cancel();
        else if (round.onlineTransfer != null) round.onlineTransfer.cancel();
        if (round.onlineIntent != null && round.started == 0) {
            final Rm64OnlineResultOutbox.RunIntent intent = round.onlineIntent;
            round.onlineIntent = null;
            IO.execute(() -> {
                try {
                    Rm64Online.outbox(round.online.context).cancelBeforeBegin(intent.key, intent.sha256);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "在线局前取消记录失败 round=" + round.id, failure);
                }
            });
        }
        round.preparedCore = null;
        round.input.clear();
        round.resumeDeadlineUs = 0;
        round.resumeContacts = NO_EDGES;
        round.resumeTouches.clear();
        round.touches.clear();
        round.pendingPlayback = 0;
        if (round.media != null) {
            if (round.pk == null) round.media.close();
            else {
                round.pkDrainDone = false;
                round.media.close(() -> {
                    synchronized (Rm64ClassicRound.class) {
                        round.pkDrainDone = true;
                        sealPkWhenDrained(round);
                    }
                });
            }
            round.presentationVideo = null;
            round.media = null;
        }
        if (round.nativeOpen) {
            closeNative(round.id);
            round.nativeOpen = false;
        }
        round.pkReleaseRequested = true;
        sealPkWhenDrained(round);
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
                    .put("recordState", round.record).put("error", round.error).put("recordError", round.recordError)
                    .put("core", round.core == null ? JSONObject.NULL : presentationCore(round));
            if (round.pk != null) result.put("pkOpponent", round.pk.opponent()).put("pkItems", round.pk.items);
            if (round.entryPurchasePending) result.put("entryPurchasePending", true);
            if (round.entryItems != null) result.put("entryPurchases", true);
            if (round.newLocalRecord) result.put("newLocalRecord", true);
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
                    final String cover = round.onlineLoadingCover;
                    final long done = round.onlineLoadingBytes, total = round.onlineLoadingTotal;
                    final String phase = round.loadingCompleted == 2 ? "complete" : cover == null ? "cover" :
                            done < total ? "download" : "media";
                    result.put("loading", new JSONObject().put("phase", phase).put("online", true)
                            .put("completed", done).put("total", total).put("cover", cover));
                }
            }
            if ("entry".equals(round.state) || ("confirming".equals(round.state) && !round.pkAuthorizing)) {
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
            return result.toString();
        } catch (JSONException error) {
            throw new IllegalStateException("无法生成经典会话回执", error);
        }
    }
}
