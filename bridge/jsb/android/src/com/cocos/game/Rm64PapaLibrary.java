package com.cocos.game;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.cocos.lib.GlobalObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Canonical shared v5 library: playable charts and immutable local history. */
final class Rm64PapaLibrary {
    private static final String PROFILE = "shared";
    private static final String SETTINGS_SCOPE = "rm64.papa";
    private static final String OFFSET_KEY = "judge-offset-ms";
    private static final int OFFSET_LIMIT = 3600000;
    private static final String SELECT =
        "SELECT s.song_id,c.chart_id,c.digest,s.title,coalesce(t.value,s.title),coalesce(a.value,'')," +
        " c.slot,c.rating,s.audio,s.audio_digest,c.file,s.background,s.title_image," +
        " (SELECT library_id FROM metadata WHERE id=1)" +
        " FROM default_charts d JOIN songs s ON s.song_id=d.song_id" +
        " JOIN charts c ON c.chart_id=d.chart_id AND c.song_id=s.song_id AND c.slot=d.slot" +
        " JOIN chart_revisions r ON r.chart_id=c.chart_id AND r.digest=c.digest" +
        " LEFT JOIN song_attributes t ON t.song_id=s.song_id AND t.key='rm64.display.title'" +
        " LEFT JOIN song_attributes a ON a.song_id=s.song_id AND a.key='artist'" +
        " WHERE s.trashed=0 AND c.format='mde' AND c.slot IN ('papa/ez','papa/nm','papa/hd')" +
        " AND EXISTS (SELECT 1 FROM media_refs m WHERE m.song_id=s.song_id AND m.chart_id=c.chart_id" +
        " AND m.kind='chart' AND m.relative_path=c.file AND m.digest=c.digest)" +
        " AND EXISTS (SELECT 1 FROM media_refs m WHERE m.song_id=s.song_id AND m.kind='audio'" +
        " AND m.relative_path=s.audio AND m.digest=s.audio_digest)";

    static final class Chart {
        final String song, id, revision, storedTitle, title, artist, audioDigest, libraryId;
        final int difficulty, rating;
        final File chart, audio, audioRoot;
        final String cover;

        Chart(File root, Cursor r) throws IOException {
            audioRoot = root.getCanonicalFile();
            song = r.getString(0);
            id = r.getString(1);
            revision = r.getString(2);
            storedTitle = r.getString(3);
            title = r.getString(4);
            artist = r.getString(5);
            String slot = r.getString(6);
            difficulty = slot.equals("papa/ez") ? 0 : slot.equals("papa/nm") ? 1 : 2;
            rating = Math.max(1, Math.min(255, r.getInt(7)));
            audio = Rm64LibraryLocation.media(root, r.getString(8));
            audioDigest = r.getString(9);
            chart = Rm64LibraryLocation.media(root, r.getString(10));
            String background = r.getString(11);
            String titleImage = r.getString(12);
            // The title art is optional. The registered background supplies cover art when present.
            File art = background.isEmpty() ? null : Rm64LibraryLocation.media(root, background);
            if ((art == null || !art.isFile()) && !titleImage.isEmpty()) art = Rm64LibraryLocation.media(root, titleImage);
            cover = art != null && art.isFile() ? art.getPath() : "";
            libraryId = r.getString(13);
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("id", id).put("song", song).put("revision", revision)
                .put("title", title).put("artist", artist).put("difficulty", difficulty)
                .put("rating", rating).put("cover", cover)
                .put("available", chart.isFile() && audio.isFile());
        }

        byte[] verifiedMde() throws IOException {
            byte[] bytes = Files.readAllBytes(chart.toPath());
            if (!revision.equals(hex(digest().digest(bytes)))) {
                throw new IOException("星动谱面与曲库修订不一致");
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

    private Rm64PapaLibrary() {}

    static int loadOffsetMs() throws IOException {
        try (SQLiteDatabase db = Rm64LibrarySchema.open(false)) {
            String raw = Rm64LibrarySettings.read(db, SETTINGS_SCOPE, OFFSET_KEY);
            if (raw == null) return 0;
            try {
                return validOffset(Integer.parseInt(raw));
            } catch (IllegalArgumentException error) {
                throw new IOException("星动延迟记录无效", error);
            }
        }
    }

    static void saveOffsetMs(int ms) throws IOException {
        Rm64LibrarySettings.write(OFFSET_KEY, Integer.toString(validOffset(ms)).getBytes(StandardCharsets.UTF_8), SETTINGS_SCOPE);
    }

    private static int validOffset(int ms) {
        if (ms < -OFFSET_LIMIT || ms > OFFSET_LIMIT) throw new IllegalArgumentException("星动延迟超出支持范围");
        return ms;
    }

    static final class Role {
        private static final int[] INTRO_PRIORITY = {17, 13, 10, 8, 9, 18, 16, 7};
        private static final int[] DREAM_INTRO = {19, 20};
        final int id, level;
        final String name;
        final int[] properties = new int[21];

        Role(int id) throws JSONException {
            this.id = id;
            if (id == 0) {
                level = 0;
                name = "未使用角色";
                return;
            }
            JSONObject definition = Rm64ClassicLibrary.classicRole(id);
            level = definition.getInt("level");
            name = definition.getString("name");
            JSONArray skills = definition.getJSONArray("skills");
            for (int i = 0; i < skills.length(); ++i) {
                JSONObject skill = skills.getJSONObject(i);
                properties[skill.getInt("id")] = skill.getInt("value");
            }
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("id", id).put("level", level).put("name", name);
        }

        JSONArray intro() throws JSONException {
            return intro(id, properties);
        }

        static JSONArray intro(int role, int[] properties) throws JSONException {
            JSONArray rows = new JSONArray();
            if (role == 0) return rows;
            for (int property : role == 1017 ? DREAM_INTRO : INTRO_PRIORITY) {
                int value = properties[property];
                if (value <= 0) continue;
                rows.put(new JSONObject().put("id", property).put("title", introTitle(property))
                    .put("valueText", introValue(property, value)));
                if (rows.length() == 2) break;
            }
            return rows;
        }

        private static String introTitle(int property) {
            // Table 25 name as loaded into the property object at +0x20.
            switch (property) {
                case 7: return "游戏加速";
                case 8: return "消除[漏击]";
                case 9: return "消除[很棒]";
                case 10: return "补全长条";
                case 13: return "防漏键";
                case 16: return "复活冷却";
                case 17: return "高级防漏";
                case 18: return "分数加成";
                case 19: return "超级防漏";
                case 20: return "超级补长条";
                default: throw new IllegalArgumentException("未知星动入场属性 " + property);
            }
        }

        private static String introValue(int property, int value) {
            // The original 0x3F07D4 formatter uses text IDs 710 and 511.
            switch (property) {
                case 7: return String.format(Locale.ROOT, "%.1f", Math.rint((value / 100.0f) * 10.0) / 10.0);
                case 8: case 9: case 10: case 13: case 17: return value + "个";
                case 16: return value + "秒";
                default: return value + "%";
            }
        }
    }

    static Role selectedRole() throws IOException, JSONException {
        if (!Rm64LibraryLocation.initialized()) return new Role(0);
        try (SQLiteDatabase db = Rm64LibrarySchema.open(false)) {
            String raw = Rm64LibrarySettings.read(db, SETTINGS_SCOPE, "entry-role");
            if (raw == null) return new Role(0);
            try {
                int id = Integer.parseInt(raw);
                if (!Rm64ClassicLibrary.supportsClassicRole(id)) throw new IOException("已选星动角色不可用");
                return new Role(id);
            } catch (IllegalArgumentException error) {
                throw new IOException("星动角色设置无效", error);
            }
        }
    }

    static JSONArray catalog() throws IOException, JSONException {
        if (!Rm64LibraryLocation.initialized()) return new JSONArray();
        File root = Rm64LibraryLocation.root();
        if (!new File(root, "RM-library.sqlite").isFile()) return new JSONArray();
        JSONArray charts = new JSONArray();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
             Cursor rows = db.rawQuery(SELECT + " ORDER BY s.position,c.slot,c.position,c.chart_id", null)) {
            while (rows.moveToNext()) charts.put(new Chart(root, rows).json());
        }
        return charts;
    }

    static Chart chart(String id) throws IOException {
        File root = Rm64LibraryLocation.root();
        try (SQLiteDatabase db = Rm64LibrarySchema.open(root, false);
             Cursor row = db.rawQuery(SELECT + " AND c.chart_id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new IOException("该星动谱面已离开曲库");
            return new Chart(root, row);
        }
    }

    private static final String HISTORY_SCOPE =
        " FROM runs r LEFT JOIN identity_aliases a ON a.run_id=r.run_id" +
        " WHERE r.profile_id=? AND ((a.run_id IS NULL AND r.song_id=? AND r.chart_id=?" +
        " AND r.chart_revision=? AND r.play_mode=1 AND r.keys=0 AND r.difficulty=?) OR a.resolved_scope=?)" +
        Rm64RunHistory.NOT_DELETED;

    static JSONObject history(Chart chart) throws JSONException {
        String scope = chart.song + "\n" + chart.id + "\n" + chart.revision + "\n1/0/" + chart.difficulty;
        String sql = "SELECT count(*),max(CASE WHEN r.outcome=0 THEN r.score END)" + HISTORY_SCOPE;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(chart.audioRoot, false)) {
            if (!chart.libraryId.equals(Rm64LibrarySchema.libraryId(db))) throw new IOException("曲库身份已变化");
            db.beginTransactionNonExclusive();
            try (Cursor r = db.rawQuery(sql, new String[]{
                PROFILE, chart.song, chart.id, chart.revision, Integer.toString(chart.difficulty), scope,
                chart.song, identityHash(chart.song), chart.id, identityHash(chart.id),
            })) {
                r.moveToFirst();
                return new JSONObject().put("runs", r.getLong(0))
                    .put("best", r.isNull(1) ? JSONObject.NULL : r.getInt(1));
            } finally {
                db.endTransaction();
            }
        } catch (IOException error) {
            JSONException failure = new JSONException("星动成绩读取失败：" + error.getMessage());
            failure.initCause(error);
            throw failure;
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
