package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import com.cocos.lib.GlobalObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;

/** Canonical shared v5 library: playable charts and immutable local history. */
final class Rm64ClassicLibrary {
    private static final String PROFILE = "shared";
    private static final int MODE = 0;
    static final String JUDGEMENT = "full-screen";
    static final int DEFAULT_SPEED = 4;
    private static final String SETTINGS_SCOPE = "rm64.classic";
    private static final String SPEED_KEY = "scroll-speed";
    private static final String OPTIONS_KEY = "play-options";
    private static final String JUDGE_OFFSET_KEY = "judge-offset-ms";
    private static final String ENTRY_ROLE_KEY = "entry-role";
    private static final String PANEL_KEY = "play-panel";
    // Fixed personal Table 24 card copy, in role ID order from 1001.
    private static final String[] ROLE_CARD_DESCRIPTIONS = {
        "又萌又阔耐的小师妹，天生抵消[漏击]判定",
        "傲娇女王，能够自动复活哦",
        "会唱小星星的全能明星，对战中获得的奖励积分增加",
        "天神宠儿，能抵消[漏击]和[很棒]判定，还能补充遗漏判定",
        "冰雪女皇，能够补充遗漏判定，满血复活",
        "魔乐王子，抵消[漏击]、[很棒]和遗漏判定，对战积分加成",
        "弹钢琴的正太王子，抵消[漏击]和[很棒]，补齐[漏击]长条",
        "仙子落凡尘，抵消[漏击]、[很棒]，满血复活",
        "加勒比超新星，抵消[漏击]、[很棒]和遗漏判定",
        "天之娇女，防漏键补长条消除[很棒]样样精通",
        "夜幕之贵族，抵消[漏击]、[很棒]和遗漏判定，满血复活",
        "圣诞专享，抵消[漏击]、[很棒]和遗漏判定，最高等级120",
        "120级迎春吉祥物，抵消[漏击]和[很棒]，补齐[漏击]长条",
        "又萌又阔耐的羊年限定小师弟，天生抵消[漏击]判定",
        "端午节专享，抵消[漏击]、遗漏判定和补齐[漏击]长条",
        "电子音乐界的女王，抵消[漏击]、补齐[漏击]长条和积分加成",
        "梦游少女，拥有超级防漏与超级补长条"
    };
    private static final String SELECT =
        "SELECT s.song_id,c.chart_id,c.digest,s.title,coalesce(t.value,s.title),coalesce(a.value,'')," +
        " c.slot,c.rating,s.audio,s.audio_digest,c.file,s.background,s.title_image," +
        " (SELECT library_id FROM metadata WHERE id=1)," +
        " (SELECT value FROM song_attributes WHERE song_id=s.song_id AND key='play.startDelayMs')" +
        " FROM default_charts d JOIN songs s ON s.song_id=d.song_id" +
        " JOIN charts c ON c.chart_id=d.chart_id AND c.song_id=s.song_id AND c.slot=d.slot" +
        " JOIN chart_revisions r ON r.chart_id=c.chart_id AND r.digest=c.digest" +
        " LEFT JOIN song_attributes t ON t.song_id=s.song_id AND t.key='rm64.display.title'" +
        " LEFT JOIN song_attributes a ON a.song_id=s.song_id AND a.key='artist'" +
        " WHERE s.trashed=0 AND c.format='imd' AND c.slot IN ('4k/ez','4k/nm','4k/hd','5k/ez','5k/nm','5k/hd','6k/ez','6k/nm','6k/hd')" +
        " AND EXISTS (SELECT 1 FROM media_refs m WHERE m.song_id=s.song_id AND m.chart_id=c.chart_id" +
        " AND m.kind='chart' AND m.relative_path=c.file AND m.digest=c.digest)" +
        " AND EXISTS (SELECT 1 FROM media_refs m WHERE m.song_id=s.song_id AND m.kind='audio'" +
        " AND m.relative_path=s.audio AND m.digest=s.audio_digest)";
    private static final String KEY_SLOTS = " AND c.slot IN (?,?,?)";
    private static final int HISTORY_PAGE_SIZE = 25;
    private static final String HISTORY_SCOPE =
        " FROM runs r LEFT JOIN identity_aliases a ON a.run_id=r.run_id" +
        " WHERE r.profile_id=? AND ((a.run_id IS NULL AND r.song_id=? AND r.chart_id=?" +
        " AND r.chart_revision=? AND r.play_mode=0 AND r.keys=? AND r.difficulty=?) OR a.resolved_scope=?)" +
        Rm64RunHistory.NOT_DELETED;
    private static final String HISTORY_SCORE_ORDER = "outcome ASC,score DESC,played_at DESC,run_id ASC";
    private static final String HISTORY_TIME_ORDER = "played_at DESC,run_id ASC";
    private static final String FILTERS =
        "WITH eligible AS (SELECT DISTINCT song_id FROM (" + SELECT + KEY_SLOTS + "))," +
        " filters(id,title,slot) AS (" +
        " SELECT 'all','全部',-2 UNION ALL SELECT 'favorites','收藏',-1" +
        " UNION ALL SELECT p.playlist_id,p.name,ps.slot FROM playlists p" +
        " JOIN playlist_slots ps ON ps.playlist_id=p.playlist_id" +
        " WHERE ps.platform='android' AND ps.slot BETWEEN 1 AND 9 AND p.visible=1" +
        " AND p.playlist_id NOT IN ('all','favorites'))," +
        " members(playlist_id,song_id) AS (" +
        " SELECT playlist_id,song_id FROM playlist_members)" +
        " SELECT f.id,f.title,s.song_id FROM filters f LEFT JOIN songs s" +
        " ON s.song_id IN (SELECT e.song_id FROM eligible e WHERE f.id='all'" +
        " OR EXISTS (SELECT 1 FROM members m WHERE m.playlist_id=f.id AND m.song_id=e.song_id))" +
        " ORDER BY f.slot,f.id,s.position,s.song_id";

    static final class Chart {
        private static final List<String> DIFFICULTIES = Arrays.asList("ez", "nm", "hd", "mx", "sp");
        final String song, id, revision, chartDigest, slot, storedTitle, title, artist, audioDigest, libraryId;
        final int keys, difficulty, rating, startDelayMs;
        final String audioRelativePath;
        final File chart, audio, audioRoot;
        final String titleImage, background;

        Chart(File sourceRoot, Cursor r) throws IOException {
            song = r.getString(0);
            id = r.getString(1);
            revision = r.getString(2);
            chartDigest = revision;
            storedTitle = r.getString(3);
            title = r.getString(4);
            artist = r.getString(5);
            slot = r.getString(6);
            keys = slot.charAt(0) - '0';
            difficulty = slot.endsWith("/ez") ? 0 : slot.endsWith("/nm") ? 1 : 2;
            if (!revision.matches("[0-9a-f]{64}")) throw new IOException("经典谱面修订摘要无效");
            rating = r.getInt(7);
            audioRelativePath = r.getString(8);
            audioRoot = sourceRoot.getCanonicalFile();
            libraryId = r.getString(13);
            startDelayMs = readStartDelayMs(r.getString(14));
            audio = Rm64LibraryLocation.media(audioRoot, audioRelativePath);
            audioDigest = r.getString(9);
            if (!audioDigest.matches("[0-9a-f]{64}")) throw new IOException("音轨摘要无效");
            chart = Rm64LibraryLocation.media(audioRoot, r.getString(10));
            background = artwork(audioRoot, r.getString(11));
            titleImage = artwork(audioRoot, r.getString(12));
        }

        Chart(String song, String id, String revision, String chartDigest, String title, String artist,
                int keys, String difficulty, int rating, File mediaRoot, File chart, File audio,
                String audioDigest, File background, File titleImage) throws IOException {
            this.song = song;
            this.id = id;
            this.revision = revision;
            this.chartDigest = chartDigest;
            this.storedTitle = title;
            this.title = title;
            this.artist = artist;
            this.keys = keys;
            this.difficulty = DIFFICULTIES.indexOf(difficulty);
            if (this.difficulty < 0) throw new IOException("当前经典核心暂不支持此谱面的难度");
            this.rating = rating;
            this.slot = keys + "k/" + difficulty;
            this.audioRoot = mediaRoot;
            this.libraryId = "";
            this.startDelayMs = 0;
            this.chart = chart;
            this.audio = audio;
            this.audioRelativePath = mediaRoot.toPath().relativize(audio.toPath()).toString();
            this.audioDigest = audioDigest;
            this.background = background.getPath();
            this.titleImage = titleImage.getPath();
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("id", id).put("song", song).put("revision", revision)
                .put("title", title).put("artist", artist).put("difficulty", difficulty)
                .put("rating", rating).put("keys", keys).put("titleImage", titleImage)
                .put("audioRelativePath", audioRelativePath)
                .put("available", chart.isFile() && audio.isFile());
        }

        byte[] verifiedImd() throws IOException {
            byte[] bytes = Files.readAllBytes(chart.toPath());
            if (!chartDigest.equals(hex(digest().digest(bytes)))) {
                throw new IOException("经典谱面与曲库修订不一致");
            }
            return bytes;
        }

        void verifyAudio() throws IOException {
            MessageDigest hash = digest();
            try (InputStream in = Files.newInputStream(audio.toPath())) {
                byte[] block = new byte[65536];
                for (int n; (n = in.read(block)) != -1;) hash.update(block, 0, n);
            }
            if (!audioDigest.equals(hex(hash.digest()))) throw new IOException("音轨与曲库登记不一致");
        }
    }

    private static int readStartDelayMs(String value) {
        if (value == null || !value.matches("[0-9]{1,5}")) return 0;
        final int delay = Integer.parseInt(value);
        return delay <= 30_000 ? delay : 0;
    }

    static String backgroundVideo(Chart chart) throws IOException {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(chart.audioRoot, false);
             Cursor rows = db.rawQuery("SELECT m.relative_path,m.digest,m.byte_length,"
                 + " CASE WHEN m.relative_path=a.value THEN 2 WHEN m.kind='video' THEN 1 ELSE 0 END AS priority"
                 + " FROM media_refs m LEFT JOIN song_attributes a"
                 + " ON a.song_id=m.song_id AND a.key='storage.attachment.file.video'"
                 + " WHERE m.song_id=? AND (m.chart_id IS NULL OR m.chart_id='')"
                 + " AND m.kind IN ('video','attachment') AND lower(m.relative_path) LIKE '%.mp4'"
                 + " ORDER BY priority DESC,m.relative_path", new String[]{chart.song})) {
            if (!chart.libraryId.equals(Rm64LibrarySchema.libraryId(db))) throw new IOException("曲库已变化");
            String candidate = null;
            int priority = -1;
            while (rows.moveToNext()) {
                final int rank = rows.getInt(3);
                if (candidate != null && rank < priority) break;
                final String relative = rows.getString(0);
                final File file = Rm64LibraryLocation.media(chart.audioRoot, relative);
                if (!file.isFile() || file.length() == 0 || !rows.isNull(2) && file.length() != rows.getLong(2)) continue;
                final String expected = rows.getString(1);
                if (!expected.isEmpty()) {
                    MessageDigest hash = digest();
                    try (InputStream in = Files.newInputStream(file.toPath())) {
                        byte[] block = new byte[65536];
                        for (int n; (n = in.read(block)) != -1;) hash.update(block, 0, n);
                    }
                    if (!expected.equals(hex(hash.digest()))) continue;
                }
                if (candidate != null && !candidate.equals(relative)) return null;
                candidate = relative;
                priority = rank;
            }
            return candidate;
        }
    }

    static final class Options {
        static final Options DEFAULT = new Options(2, 0, false);
        final int superTime, gameEffect;
        final boolean mirror;

        Options(int superTime, int gameEffect, boolean mirror) {
            if (superTime < 0 || superTime > 2 || gameEffect < 0 || gameEffect > 3) {
                throw new IllegalArgumentException("经典效果设置档位无效");
            }
            this.superTime = superTime;
            this.gameEffect = gameEffect;
            this.mirror = mirror;
        }

        JSONObject effectsJson() throws JSONException {
            return new JSONObject().put("superTime", superTime).put("gameEffect", gameEffect).put("mirror", mirror);
        }

        JSONObject json(int judgeOffsetMs) throws JSONException {
            return effectsJson().put("judgeOffsetMs", judgeOffsetMs);
        }

        static Options decode(String saved) throws JSONException {
            JSONObject options = new JSONObject(saved);
            return new Options(options.getInt("superTime"), options.getInt("gameEffect"), options.getBoolean("mirror"));
        }
    }

    static final class PanelSettings {
        static final PanelSettings DEFAULT = new PanelSettings(100, 0, "classic");
        private static final String[] LAYERS = {"st", "judgement", "combo", "board", "role", "background", "pause"};
        final int widthPercent, verticalOffsetPercent;
        final String skin;
        private final JSONObject layers;

        PanelSettings(int widthPercent, int verticalOffsetPercent, String skin) {
            this(widthPercent, verticalOffsetPercent, skin, null);
        }

        private PanelSettings(int widthPercent, int verticalOffsetPercent, String skin, JSONObject layers) {
            if (widthPercent < 50 || widthPercent > 100 || verticalOffsetPercent < -5 || verticalOffsetPercent > 5
                    || !("classic".equals(skin) || "role".equals(skin))) {
                throw new IllegalArgumentException("经典打歌面板设置无效");
            }
            this.widthPercent = widthPercent;
            this.verticalOffsetPercent = verticalOffsetPercent;
            this.skin = skin;
            this.layers = layers;
        }

        static PanelSettings decode(String raw) throws JSONException {
            JSONObject value = new JSONObject(raw);
            JSONObject layers = value.has("layers") ? value.getJSONObject("layers") : null;
            if (layers != null) {
                if (layers.length() != LAYERS.length) throw new JSONException("打歌布局图层无效");
                for (String name : LAYERS) {
                    JSONObject actor = layers.getJSONObject(name);
                    double x = scalar(actor, "x"), y = scalar(actor, "y");
                    double size = scalar(actor, "size"), opacity = scalar(actor, "opacity");
                    if (actor.length() != 4 || !(Math.abs(x) <= Float.MAX_VALUE && Math.abs(y) <= Float.MAX_VALUE
                            && size >= 10 && size <= 1000 && opacity >= 0 && opacity <= 100)) {
                        throw new JSONException("打歌布局参数无效：" + name);
                    }
                }
            }
            return new PanelSettings(value.getInt("widthPercent"), value.getInt("verticalOffsetPercent"),
                    value.getString("skin"), layers);
        }

        private static double scalar(JSONObject actor, String key) throws JSONException {
            Object value = actor.get(key);
            if (!(value instanceof Number)) throw new JSONException("打歌布局参数必须为数字：" + key);
            return ((Number) value).doubleValue();
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("widthPercent", widthPercent)
                    .put("verticalOffsetPercent", verticalOffsetPercent).put("skin", skin).put("layers", layers);
        }
    }

    static PanelSettings classicPanelSettings() throws IOException, JSONException {
        return readSettingsSnapshot().panel;
    }

    static void savePanelSettings(PanelSettings panel) throws IOException, JSONException {
        storeSetting(PANEL_KEY, panel.json().toString().getBytes(StandardCharsets.UTF_8));
    }

    static final class ClassicSettingsSnapshot {
        final File root; // null only while shared storage is unauthorized
        final String libraryId;
        final boolean initialized;
        final int speed, judgeOffsetMs, roleId;
        final Options options;
        final PanelSettings panel;
        ClassicSettingsSnapshot(File root, String libraryId, boolean initialized, int speed,
                Options options, PanelSettings panel, int judgeOffsetMs, int roleId) {
            this.root = root; this.libraryId = libraryId; this.initialized = initialized;
            this.speed = speed; this.options = options; this.panel = panel;
            this.judgeOffsetMs = judgeOffsetMs; this.roleId = roleId;
        }
    }

    private static ClassicSettingsSnapshot emptySettings(File root) {
        int speed = standaloneSpeed().getInt(SPEED_KEY, DEFAULT_SPEED);
        return new ClassicSettingsSnapshot(root, "", false, speed, Options.DEFAULT, PanelSettings.DEFAULT, 0, 0);
    }

    static ClassicSettingsSnapshot readSettingsSnapshot() throws IOException, JSONException {
        if (!Rm64LibraryLocation.canAccessDefault(GlobalObject.getActivity())) return emptySettings(null);
        File root = Rm64LibraryLocation.root();
        if (!new File(root, Rm64LibrarySchema.DATABASE).isFile()) return emptySettings(root);
        // Android can promote even BEGIN DEFERRED to a write transaction. One SELECT pins the snapshot.
        String sql = "SELECT m.library_id,s.key,s.value,s.value_type FROM metadata m"
                + " LEFT JOIN settings s ON s.profile_id=? AND s.scope=? AND s.key IN (?,?,?,?,?)"
                + " WHERE m.id=1";
        String[] args = {PROFILE, SETTINGS_SCOPE, SPEED_KEY, OPTIONS_KEY, PANEL_KEY, JUDGE_OFFSET_KEY, ENTRY_ROLE_KEY};
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
             Cursor row = db.rawQuery(sql, args)) {
            if (!row.moveToFirst() || row.isNull(0) || row.getString(0).isEmpty()) throw new IOException("曲库缺少身份");
            String id = row.getString(0);
            String speed = null, options = null, panel = null, offset = null, role = null;
            do {
                if (row.isNull(1)) break; // Metadata exists without any Classic settings.
                String key = row.getString(1);
                String value = Rm64LibrarySettings.decode(row, 2, key);
                switch (key) {
                    case SPEED_KEY: speed = value; break;
                    case OPTIONS_KEY: options = value; break;
                    case PANEL_KEY: panel = value; break;
                    case JUDGE_OFFSET_KEY: offset = value; break;
                    case ENTRY_ROLE_KEY: role = value; break;
                }
            } while (row.moveToNext());
            int roleId = role == null ? 0 : Integer.parseInt(role);
            if (!supportsClassicRole(roleId)) throw new IOException("已选经典角色不可用");
            return new ClassicSettingsSnapshot(root, id, true, speed == null ? DEFAULT_SPEED : decodeSpeed(speed),
                options == null ? Options.DEFAULT : Options.decode(options),
                panel == null ? PanelSettings.DEFAULT : PanelSettings.decode(panel),
                offset == null ? 0 : decodeJudgeOffset(offset), roleId);
        } catch (IllegalArgumentException error) {
            throw new IOException("经典设置格式无效", error);
        }
    }

    private Rm64ClassicLibrary() {}

    private static String artwork(File root, String relative) throws IOException {
        if (relative.isEmpty()) return null;
        File file = Rm64LibraryLocation.media(root, relative);
        return file.isFile() ? file.getPath() : null;
    }

    static int travelUs(int speed) {
        int travel = Rm64ClassicProbe.presetTravelUs(speed);
        if (travel == 0) throw new IllegalArgumentException("旧版调速档位应为 1 至 4");
        return travel;
    }

    private static int decodeSpeed(String value) throws IOException {
        if (value.length() != 1 || value.charAt(0) < '1' || value.charAt(0) > '4') {
            throw new IOException("已保存的旧版调速档位无效");
        }
        return value.charAt(0) - '0';
    }

    static int classicSpeed() throws IOException {
        try { return readSettingsSnapshot().speed; }
        catch (JSONException error) { throw new IOException("经典设置格式无效", error); }
    }

    // Online and PK can run without storage permission or a local library.
    // A mounted v5 library always owns its own preset, including its default.
    private static android.content.SharedPreferences standaloneSpeed() {
        return GlobalObject.getActivity().getSharedPreferences("rm64-online-speed", 0);
    }

    static void setClassicSpeed(int speed) throws IOException {
        byte[] value = speedBytes(speed);
        if (Rm64LibraryLocation.initialized()) {
            storeSetting(SPEED_KEY, value);
        } else if (!standaloneSpeed().edit().putInt(SPEED_KEY, speed).commit()) {
            throw new IOException("在线调速未能保存");
        }
    }

    static Options classicOptions() throws IOException, JSONException {
        return readSettingsSnapshot().options;
    }

    static void setClassicOptions(Options options) throws IOException, JSONException {
        storeSetting(OPTIONS_KEY, options.effectsJson().toString().getBytes(StandardCharsets.UTF_8));
    }

    static int classicJudgeOffsetMs() throws IOException {
        try { return readSettingsSnapshot().judgeOffsetMs; }
        catch (JSONException error) { throw new IOException("经典设置格式无效", error); }
    }

    private static int decodeJudgeOffset(String value) throws IOException {
        try {
            int ms = Integer.parseInt(value);
            validateJudgeOffset(ms);
            return ms;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("已保存的经典延迟调整无效", invalid);
        }
    }

    static void validateJudgeOffset(int ms) {
        if (ms < -200 || ms > 200) throw new IllegalArgumentException("经典延迟调整范围为 −200 至 +200ms");
    }

    static void setClassicJudgeOffsetMs(int ms) throws IOException {
        validateJudgeOffset(ms);
        storeSetting(JUDGE_OFFSET_KEY, Integer.toString(ms).getBytes(StandardCharsets.UTF_8));
    }

    static boolean supportsClassicRole(int id) {
        return id == 0 || (id >= 1001 && id <= 1017);
    }

    // Personal 1.8.4 character table, GameSpeaking field, indexed by stable role ID.
    private static final String[] ROLE_INTRO_LINES = {
        "激萌小师妹为你加油哦",
        "信我满血满状态复活",
        "天外来客都教授出现啦",
        "有了我，SSS不是梦想",
        "女王的光辉照耀着你",
        "进退自如，难歌都不怕",
        "攻守有据，全无死角",
        "星桥鹊驾，经年才见",
        "我为自由而战，你呢",
        "我的信条是极致完美",
        "永夜将至，王者降临",
        "大师姐圣诞来送礼",
        "史上最强，为你而战",
        "激萌小师弟为你加油",
        "萌萌哒船长来啦",
        "让我们High爆全场",
        "梦境与节拍，由我掌控",
    };

    static JSONObject classicRole(int id) throws JSONException {
        JSONObject role = new JSONObject(Rm64ClassicProbe.roleDefinitionNative(id));
        JSONArray skills = role.getJSONArray("skills");
        for (int i = 0; i < skills.length(); ++i) {
            JSONObject skill = skills.getJSONObject(i);
            int property = skill.getInt("id");
            skill.put("name", roleSkillName(property));
            skill.put("effect", roleSkillEffect(property));
            // Table 25 groups supported base properties 1–5 and special properties 8–20.
            skill.put("type", property <= 5 ? 1 : 2);
            skill.put("unit", roleSkillUnit(property));
            if (property == 3) skill.put("scope", "有经验奖励时");
            if (property == 14) skill.put("scope", "对战积分奖励");
            if (property == 16) skill.put("scope", "普通离线局未启用复活");
        }
        return role.put("id", id).put("name", roleName(id)).put("introLine", ROLE_INTRO_LINES[id - 1001]);
    }

    private static String roleSkillName(int property) {
        switch (property) {
            case 1: return "命中提升";
            case 2: return "血量增加";
            case 3: return "经验加成";
            case 4: return "扣血减少";
            case 5: return "快速回血";
            case 8: return "消除漏击";
            case 9: return "消除很棒";
            case 10: return "补全长条";
            case 13: return "防漏键";
            case 14: return "对战积分加成";
            case 16: return "复活冷却";
            case 17: return "高级防漏";
            case 19: return "超级防漏";
            case 20: return "超级补长条";
            default: throw new IllegalArgumentException("未知角色属性 " + property);
        }
    }

    private static String roleSkillUnit(int property) {
        if (property == 1) return null;
        if (property <= 5 || property == 14) return "%";
        if (property == 16) return "秒";
        return "次";
    }

    private static String roleSkillEffect(int property) {
        // Fixed personal Table 25: labels consumed by the RoleInfo effects column.
        switch (property) {
            case 1: return "更易打出好成绩";
            case 2: return "生命值";
            case 3: return "经验";
            case 4: return "防御";
            case 5: return "回血速度";
            case 8: return "[漏击]数";
            case 9: return "[很棒]数";
            case 13: return "遗漏判定";
            case 14: return "对战积分";
            case 17: return "M/G/漏键";
            case 19: return "全判定转大P";
            case 20: return "补长条并转大P";
            default: return roleSkillName(property);
        }
    }

    static int classicRoleId() throws IOException {
        try { return readSettingsSnapshot().roleId; }
        catch (JSONException error) { throw new IOException("经典设置格式无效", error); }
    }

    static JSONObject classicRoles(int selected) throws IOException, JSONException {
        JSONArray roles = new JSONArray();
        for (int id = 1001; id <= 1017; ++id) {
            JSONObject role = classicRole(id);
            // The fixed personal roster seeds all 17 owned roles at their actual level cap.
            roles.put(role.put("maxLevel", role.getInt("level"))
                    .put("description", ROLE_CARD_DESCRIPTIONS[id - 1001])
                    .put("noteDescription", classicRolePanelDescription(id)).put("selectable", true));
        }
        return new JSONObject().put("roles", roles).put("selectedRoleId", selected).put("profile", playerHeaderProfile());
    }

    static JSONObject playerHeaderProfile() throws IOException, JSONException {
        if (!Rm64LibraryLocation.initialized()) return null;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false); Cursor row = db.rawQuery(
                "SELECT p.nickname,w.stamina,w.coins,w.diamonds,w.pk_points FROM profiles p"
                    + " LEFT JOIN wallets w ON w.profile_id=p.profile_id WHERE p.profile_id=?", new String[]{PROFILE})) {
            if (!row.moveToFirst()) return null;
            JSONObject profile = new JSONObject().put("name", row.getString(0));
            if (!row.isNull(1)) profile.put("energy", row.getLong(1)).put("coin", row.getLong(2))
                    .put("diamond", row.getLong(3)).put("pkPoints", row.getLong(4));
            return profile;
        }
    }

    private static String classicRolePanelDescription(int id) {
        // Table 24 names the skins. 1014 has a complete original skin but no name in the table.
        switch (id) {
            case 1001: case 1017: return "使用默认打歌面板";
            case 1002: return "打歌面板 · 甜蜜桃心";
            case 1003: return "打歌面板 · 星语心愿";
            case 1004: return "打歌面板 · 魔法世界";
            case 1005: return "打歌面板 · 爱琴王国";
            case 1006: return "打歌面板 · 魔灵之翼";
            case 1007: return "打歌面板 · 钢琴之心";
            case 1008: return "打歌面板 · 鹊之心";
            case 1009: return "打歌面板 · 黑珍珠号";
            case 1010: return "打歌面板 · 刺金贵胄";
            case 1011: return "打歌面板 · 该隐迷雾";
            case 1012: return "打歌面板 · 圣诞精灵";
            case 1013: return "打歌面板 · 吉祥如意";
            case 1014: return "支持角色打歌面板";
            case 1015: return "打歌面板 · 龙舟竞渡";
            case 1016: return "打歌面板 · 电音时刻";
            default: throw new IllegalArgumentException("未知经典角色 " + id);
        }
    }

    static void setClassicEntryRole(int id) throws IOException {
        if (!supportsClassicRole(id)) throw new IllegalArgumentException("该角色尚无经典规则");
        byte[] value = Integer.toString(id).getBytes(StandardCharsets.UTF_8);
        Rm64LibrarySettings.write(ENTRY_ROLE_KEY, value, SETTINGS_SCOPE, "rm64.papa");
    }

    private static void storeSetting(String key, byte[] value) throws IOException {
        Rm64LibrarySettings.write(key, value, SETTINGS_SCOPE);
    }

    private static byte[] speedBytes(int speed) {
        travelUs(speed);
        return Integer.toString(speed).getBytes(StandardCharsets.UTF_8);
    }

    static JSONArray catalog(int keys) throws IOException, JSONException {
        String[] slots = slots(keys);
        if (!Rm64LibraryLocation.initialized()) return new JSONArray();
        File root = Rm64LibraryLocation.root();
        JSONArray charts = new JSONArray();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
             Cursor rows = db.rawQuery(SELECT + KEY_SLOTS + " ORDER BY s.position,c.slot,c.position,c.chart_id", slots)) {
            while (rows.moveToNext()) charts.put(new Chart(root, rows).json());
        } catch (SQLiteException error) {
            throw new IOException("经典曲库读取失败", error);
        }
        return charts;
    }

    static JSONObject catalogFilters(int keys) throws IOException, JSONException {
        String[] slots = slots(keys);
        JSONArray filters = new JSONArray();
        JSONObject result = new JSONObject().put("filters", filters);
        if (!Rm64LibraryLocation.initialized()) return result;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false); Cursor rows = db.rawQuery(FILTERS, slots)) {
            String previous = null;
            JSONArray songIds = null;
            while (rows.moveToNext()) {
                String id = rows.getString(0);
                if (!id.equals(previous)) {
                    previous = id;
                    songIds = new JSONArray();
                    filters.put(new JSONObject().put("id", id).put("title", rows.getString(1)).put("songIds", songIds));
                }
                if (!rows.isNull(2)) songIds.put(rows.getString(2));
            }
        } catch (SQLiteException error) {
            throw new IOException("经典曲库分类读取失败", error);
        }
        return result;
    }

    private static String[] slots(int keys) throws IOException {
        if (keys < 4 || keys > 6) throw new IOException("不支持的经典键型");
        return new String[]{keys + "k/ez", keys + "k/nm", keys + "k/hd"};
    }

    static Chart chart(String id) throws IOException {
        File root = Rm64LibraryLocation.root();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
             Cursor row = db.rawQuery(SELECT + " AND c.chart_id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new IOException("该经典谱面已离开曲库");
            return new Chart(root, row);
        } catch (SQLiteException error) {
            throw new IOException("经典谱面读取失败", error);
        }
    }

    private static String[] historyScopeArgs(Chart chart) {
        String scope = chart.song + "\n" + chart.id + "\n" + chart.revision + "\n0/" + chart.keys + "/" + chart.difficulty;
        return new String[]{
            PROFILE, chart.song, chart.id, chart.revision, Integer.toString(chart.keys),
            Integer.toString(chart.difficulty), scope,
            chart.song, identityHash(chart.song), chart.id, identityHash(chart.id),
        };
    }

    static JSONObject history(Chart chart) throws JSONException {
        String sql = "SELECT count(*),max(CASE WHEN r.outcome=0 THEN r.score END)" + HISTORY_SCOPE;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(chart.audioRoot, false)) {
            if (!chart.libraryId.equals(Rm64LibrarySchema.libraryId(db))) throw new IOException("曲库身份已变化");
            try (Cursor r = db.rawQuery(sql, historyScopeArgs(chart))) {
                r.moveToFirst();
                return new JSONObject().put("runs", r.getLong(0))
                    .put("best", r.isNull(1) ? JSONObject.NULL : r.getLong(1));
            }
        } catch (IOException | SQLiteException error) {
            JSONException failure = new JSONException("经典成绩读取失败：" + error.getMessage());
            failure.initCause(error);
            throw failure;
        }
    }

    static boolean isNewLocalRecord(Chart chart, String runId, long score) throws IOException {
        if (score <= 0) return false;
        String[] scope = historyScopeArgs(chart);
        String[] args = Arrays.copyOf(scope, scope.length + 1);
        args[scope.length] = runId;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(chart.audioRoot, false);
             Cursor row = db.rawQuery("SELECT max(r.score)" + HISTORY_SCOPE + " AND r.outcome=0 AND r.run_id<>?", args)) {
            if (!chart.libraryId.equals(Rm64LibrarySchema.libraryId(db))) throw new IOException("曲库身份已变化");
            return row.moveToFirst() && (row.isNull(0) || score > row.getLong(0));
        }
    }

    static String historyPageQuery(String sort) {
        final String order;
        switch (sort) {
            case "score": order = HISTORY_SCORE_ORDER; break;
            case "time": order = HISTORY_TIME_ORDER; break;
            default: throw new IllegalArgumentException("未知的经典成绩排序 " + sort);
        }
        return "WITH matched AS (SELECT r.run_id,r.score,r.played_at,r.role_id,r.role_level,r.role_name,r.outcome"
            + HISTORY_SCOPE + "), page AS (SELECT * FROM matched ORDER BY " + order + " LIMIT ? OFFSET ?)"
            + " SELECT total,best,is_current,p.run_id,p.score,p.played_at,p.role_id,p.role_level,p.role_name,p.outcome,"
            + " CASE WHEN p.outcome=0 THEN (SELECT count(*)+1 FROM matched m WHERE m.outcome=0 AND"
            + " (m.score>p.score OR (m.score=p.score AND (m.played_at>p.played_at OR"
            + " (m.played_at=p.played_at AND m.run_id<p.run_id))))) END"
            + " FROM (SELECT count(*) AS total,max(CASE WHEN outcome=0 THEN score END) AS best,"
            + " EXISTS(SELECT 1 FROM (" + SELECT
            + " AND c.chart_id=? AND c.digest=? AND s.song_id=? AND c.slot=?)) AS is_current FROM matched)"
            + " LEFT JOIN page p ON 1 ORDER BY " + order;
    }

    static JSONObject historyPage(Chart chart, String expectedRevision, String sort, int offset)
            throws IOException, JSONException {
        if (offset < 0) throw new IllegalArgumentException("经典成绩偏移不能为负数");
        if (!chart.revision.equals(expectedRevision)) throw new IOException("谱面修订已更换，请返回选曲重新打开");
        final String sql = historyPageQuery(sort);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(chart.audioRoot, false)) {
            if (!chart.libraryId.equals(Rm64LibrarySchema.libraryId(db))) throw new IOException("曲库身份已变化");
            final String[] scope = historyScopeArgs(chart);
            final String[] args = Arrays.copyOf(scope, scope.length + 6);
            args[scope.length] = Integer.toString(HISTORY_PAGE_SIZE);
            args[scope.length + 1] = Integer.toString(offset);
            args[scope.length + 2] = chart.id;
            args[scope.length + 3] = expectedRevision;
            args[scope.length + 4] = chart.song;
            args[scope.length + 5] = chart.slot;
            try (Cursor row = db.rawQuery(sql, args)) {
                row.moveToFirst(); // The summary emits one row even when the page is empty.
                if (row.getInt(2) != 1) throw new IOException("谱面已离开当前曲库或修订已更换");
                final JSONObject identity = new JSONObject().put("song", chart.song).put("chart", chart.id)
                    .put("revision", chart.revision).put("mode", MODE).put("keys", chart.keys)
                    .put("difficulty", chart.difficulty);
                final JSONArray items = new JSONArray();
                final JSONObject page = new JSONObject().put("scope", identity).put("sort", sort).put("offset", offset)
                    .put("total", row.getLong(0)).put("best", row.isNull(1) ? JSONObject.NULL : row.getLong(1))
                    .put("items", items);
                do {
                    if (row.isNull(3)) break;
                    items.put(new JSONObject().put("runId", row.getString(3)).put("score", row.getLong(4))
                        .put("playedAt", row.getLong(5)).put("roleId", row.getInt(6)).put("roleLevel", row.getInt(7))
                        .put("roleName", row.getString(8)).put("outcome", row.getInt(9))
                        .put("rank", row.isNull(10) ? JSONObject.NULL : row.getLong(10)));
                } while (row.moveToNext());
                return page;
            }
        }
    }

    private static String roleName(int id) {
        switch(id) {
            case 0:return "未使用角色";
            case 1001:return "小师妹";
            case 1002:return "喵美眉";
            case 1003:return "都教授";
            case 1004:return "魔乐师";
            case 1005:return "爱琴女王";
            case 1006:return "暗夜王子";
            case 1007:return "钢琴王子";
            case 1008:return "鹊桥仙子";
            case 1009:return "魔音海盗";
            case 1010:return "大小姐";
            case 1011:return "暮光伯爵";
            case 1012:return "圣诞大师姐";
            case 1013:return "吉娃娃";
            case 1014:return "小师弟";
            case 1015:return "糯米船长";
            case 1016:return "电音女王";
            case 1017:return "梦游少女";
            default:return "角色 "+id;
        }
    }


    private static String identityHash(String identity) {
        return hex(digest().digest(identity.getBytes(StandardCharsets.UTF_8)));
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) text.append(Character.forDigit((b >>> 4) & 15, 16))
            .append(Character.forDigit(b & 15, 16));
        return text.toString();
    }
}
