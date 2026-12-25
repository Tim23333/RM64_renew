package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One frozen online Classic file set. No credentials, cache files or catalog-head gate. */
public final class Rm64OnlinePlayManifest {
    public static final long MAX_TOTAL_BYTES = 1024L * 1024 * 1024;
    private static final String WHITE_SHA = "36c907715b80d7cdad0e196256966a3353b771387aefb1116d8769dacc81b675";
    private static final String[] KINDS = {"audio", "chart", "cover", "background", "video"};

    public static final class Selection {
        public final String serverId, songId, songVersionId, chartId, chartRevision, difficulty;
        public final int keys;
        public Selection(String serverId, String songId, String songVersionId, String chartId,
                String chartRevision, int keys, String difficulty) throws IOException {
            this.serverId = id(serverId); this.songId = id(songId); this.songVersionId = id(songVersionId);
            this.chartId = id(chartId); this.chartRevision = digest(chartRevision);
            if ((keys != 4 && keys != 5 && keys != 6) || difficulty == null
                    || !difficulty.matches("ez|nm|hd|mx|sp")) throw bad("invalid_play_selection");
            this.keys = keys; this.difficulty = difficulty;
        }
    }

    public static final class Asset {
        public final String kind, assetId, sha256, mediaType, url, fallbackSource;
        public final long bytes;
        private Asset(JSONObject d) throws IOException, JSONException {
            kind = text(d, "kind"); assetId = id(text(d, "assetId")); sha256 = digest(text(d, "sha256"));
            bytes = integer(d, "bytes", 1, MAX_TOTAL_BYTES); mediaType = text(d, "mediaType"); url = text(d, "url");
            fallbackSource = d.isNull("fallbackSource") ? null : text(d, "fallbackSource");
            if (!url.equals("/api/v1/assets/" + assetId)) throw bad("invalid_play_asset_origin");
            long limit;
            boolean mime;
            switch (kind) {
            case "audio": limit = 256L * 1024 * 1024; mime = mediaType.equals("audio/mpeg"); break;
            case "chart": limit = 64L * 1024 * 1024; mime = mediaType.equals("application/octet-stream"); break;
            case "cover": limit = 8L * 1024 * 1024; mime = imageType(mediaType); break;
            case "background": limit = MAX_TOTAL_BYTES; mime = imageType(mediaType); break;
            case "video": limit = 512L * 1024 * 1024; mime = mediaType.equals("video/mp4"); break;
            default: throw bad("invalid_play_asset_kind");
            }
            if (!mime || bytes > limit) throw bad("invalid_play_asset_type_or_size");
            if (fallbackSource != null && (!fallbackSource.equals("server-white-png-v1")
                    || !(kind.equals("cover") || kind.equals("background")) || !mediaType.equals("image/png")
                    || bytes != 68 || !sha256.equals(WHITE_SHA))) throw bad("invalid_play_fallback");
        }
    }

    /** Produced only after the injected stream has received a complete verified asset.
     * The caller must discard partial staging output on failure. */
    public static final class Downloaded {
        public final String assetId, sha256;
        public final long bytes;
        private final Rm64OnlinePlayManifest owner;
        private Downloaded(Rm64OnlinePlayManifest owner, Asset asset, long bytes, String sha256) {
            this.owner = owner; this.assetId = asset.assetId; this.bytes = bytes; this.sha256 = sha256;
        }
    }

    public final Selection selection;
    public final List<Asset> assets;
    public final String contentSha256, difficultyLabel, creator, sourceLevel, ratingSource;
    public final int rating;
    public final long durationMs, noteCount, totalBytes;
    public final boolean defaultChart;
    final String origin;

    private Rm64OnlinePlayManifest(String origin, Selection expected, JSONObject d) throws IOException, JSONException {
        if (integer(d, "schema", 1, 1) != 1 || !expected.serverId.equals(id(text(d, "serverId")))
                || !expected.songId.equals(id(text(d, "songId")))
                || !expected.songVersionId.equals(id(text(d, "songVersionId")))) throw bad("play_identity_mismatch");
        JSONObject chart = d.getJSONObject("chart");
        if (!expected.chartId.equals(id(text(chart, "chartId")))
                || !expected.chartRevision.equals(digest(text(chart, "chartRevision")))
                || expected.keys != integer(chart, "keys", 4, 6)
                || !expected.difficulty.equals(text(chart, "difficulty"))
                || !text(chart, "mode").equals("classic") || !text(chart, "format").equals("imd"))
            throw bad("play_chart_mismatch");
        rating = (int) integer(chart, "rating", 0, 65535);
        durationMs = integer(chart, "durationMs", 1, Long.MAX_VALUE);
        noteCount = integer(chart, "noteCount", 0, Long.MAX_VALUE);
        Object flag = chart.get("default");
        if (!(flag instanceof Boolean)) throw bad("invalid_play_chart");
        defaultChart = (Boolean) flag;
        difficultyLabel = optional(chart, "difficultyLabel", 256); creator = optional(chart, "creator", 256);
        sourceLevel = optional(chart, "sourceLevel", 32); ratingSource = optional(chart, "ratingSource", 128);
        JSONArray raw = d.getJSONArray("assets");
        if (raw.length() < 4 || raw.length() > 5) throw bad("invalid_play_asset_set");
        List<Asset> files = new ArrayList<>(); Set<String> kinds = new HashSet<>();
        Map<String, Asset> identities = new HashMap<>();
        long total = 0;
        for (int i = 0; i < raw.length(); i++) {
            Asset asset = new Asset(raw.getJSONObject(i));
            if (!kinds.add(asset.kind)) throw bad("duplicate_play_asset_kind");
            Asset previous = identities.put(asset.assetId, asset);
            if (previous != null && (!previous.sha256.equals(asset.sha256) || previous.bytes != asset.bytes
                    || !previous.mediaType.equals(asset.mediaType) || !previous.url.equals(asset.url)))
                throw bad("conflicting_play_asset_identity");
            if (previous == null) {
                if (asset.bytes > MAX_TOTAL_BYTES - total) throw bad("play_assets_too_large");
                total += asset.bytes;
            }
            files.add(asset);
        }
        for (int i = 0; i < 4; i++) if (!kinds.contains(KINDS[i])) throw bad("missing_play_asset_kind");
        contentSha256 = digest(text(d, "contentSha256"));
        selection = expected; this.origin = origin; assets = Collections.unmodifiableList(files);
        totalBytes = total;
        // This proves descriptor coherence only. verifyAggregate below requires actual transfer results.
        if (!contentSha256.equals(aggregate(null))) throw bad("invalid_content_sha256");
    }

    static Rm64OnlinePlayManifest parse(String origin, Selection expected, JSONObject d) throws IOException, JSONException {
        if (expected == null) throw bad("invalid_play_selection");
        return new Rm64OnlinePlayManifest(origin, expected, d);
    }

    boolean owns(Asset asset) { return asset != null && assets.contains(asset); }

    Downloaded downloaded(Asset asset, long bytes, String actualSha256) throws IOException {
        if (!owns(asset) || bytes != asset.bytes || !asset.sha256.equals(actualSha256)) throw bad("invalid_play_integrity");
        return new Downloaded(this, asset, bytes, actualSha256);
    }

    /** Keys are unique assetId, not kind: shared cover/background are downloaded once. */
    public void verifyAggregate(Map<String, Downloaded> resultsByAssetId) throws IOException {
        if (resultsByAssetId == null) throw bad("incomplete_play_download");
        Set<String> ids = new HashSet<>();
        for (Asset a : assets) {
            ids.add(a.assetId);
            Downloaded result = resultsByAssetId.get(a.assetId);
            if (result == null || result.owner != this || !a.assetId.equals(result.assetId)
                    || a.bytes != result.bytes || !a.sha256.equals(result.sha256)) throw bad("incomplete_play_download");
        }
        if (resultsByAssetId.size() != ids.size() || !contentSha256.equals(aggregate(resultsByAssetId)))
            throw bad("invalid_content_sha256");
    }

    private String aggregate(Map<String, Downloaded> actual) {
        StringBuilder transcript = new StringBuilder("RM-SONG-FILES-SHA256-V1\n");
        for (String kind : KINDS) for (Asset a : assets) if (a.kind.equals(kind)) {
            Downloaded result = actual == null ? null : actual.get(a.assetId);
            transcript.append(kind).append('\t').append(result == null ? a.bytes : result.bytes).append('\t')
                    .append(result == null ? a.sha256 : result.sha256).append('\n');
        }
        return hex(sha256().digest(transcript.toString().getBytes(StandardCharsets.US_ASCII)));
    }

    static Rm64OnlineHttp.Failure bad(String code) { return new Rm64OnlineHttp.Failure(0, code); }
    static String id(String v) throws IOException {
        if (v == null || !v.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw bad("invalid_play_uuid");
        return v;
    }
    static String digest(String v) throws IOException {
        if (v == null || !v.matches("[0-9a-f]{64}")) throw bad("invalid_play_sha256");
        return v;
    }
    static String text(JSONObject d, String key) throws IOException, JSONException {
        Object v = d.get(key);
        if (!(v instanceof String)) throw bad("invalid_play_field");
        return (String) v;
    }
    static long integer(JSONObject d, String key, long min, long max) throws IOException, JSONException {
        Object v = d.get(key);
        if (!(v instanceof Integer || v instanceof Long || v instanceof BigInteger)) throw bad("invalid_play_integer");
        BigInteger n = new BigInteger(v.toString());
        if (n.compareTo(BigInteger.valueOf(min)) < 0 || n.compareTo(BigInteger.valueOf(max)) > 0) throw bad("invalid_play_integer");
        return n.longValue();
    }
    private static String optional(JSONObject d, String key, int max) throws IOException, JSONException {
        if (d.isNull(key)) return null;
        String value = text(d, key);
        if (value.length() > max) throw bad("invalid_play_text");
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) throw bad("invalid_play_text");
        return value;
    }
    private static boolean imageType(String type) {
        return type.equals("image/png") || type.equals("image/jpeg") || type.equals("image/webp");
    }
    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(64);
        for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    /** Bounded streaming envelope checks, not an audio/video decoder. IMD follows the
     * current core reader's structural rules, including legal suffixes and positive infinity BPM. */
    static final class FormatCheck {
        private final Asset asset;
        private final int keys;
        private final Mp4Envelope video;
        private final byte[] head = new byte[32], tail = new byte[12], record = new byte[12], audioFrame = new byte[4];
        private int headUsed, tailUsed, recordUsed, stage, audioUsed;
        private long seen, position, tempoRemaining, notesRemaining, frameOffset = -1;
        private int heads, tails;
        private boolean hasMiddle;
        FormatCheck(Asset asset, int keys) {
            this.asset = asset; this.keys = keys;
            video = asset.kind.equals("video") ? new Mp4Envelope(asset.bytes) : null;
        }

        void update(byte[] bytes, int offset, int length) throws IOException {
            int prefix = Math.min(length, head.length - headUsed);
            System.arraycopy(bytes, offset, head, headUsed, prefix); headUsed += prefix;
            if (length >= tail.length) {
                System.arraycopy(bytes, offset + length - tail.length, tail, 0, tail.length); tailUsed = tail.length;
            } else {
                int keep = Math.min(tailUsed, tail.length - length);
                System.arraycopy(tail, tailUsed - keep, tail, 0, keep);
                System.arraycopy(bytes, offset, tail, keep, length); tailUsed = keep + length;
            }
            if (asset.kind.equals("audio")) audio(bytes, offset, length);
            if (video != null) video.update(bytes, offset, length);
            if (asset.kind.equals("chart")) {
                int end = offset + length;
                while (offset < end && stage < 4) {
                    int width = stage == 0 ? 8 : stage == 1 ? 12 : stage == 2 ? 6 : 11;
                    int count = Math.min(end - offset, width - recordUsed);
                    System.arraycopy(bytes, offset, record, recordUsed, count);
                    recordUsed += count; position += count; offset += count;
                    if (recordUsed == width) { imdRecord(); recordUsed = 0; }
                }
            }
            seen += length;
        }

        private void imdRecord() throws IOException {
            if (stage == 0) {
                tempoRemaining = le(record, 4, 4);
                if (asset.bytes < 14 || tempoRemaining > (asset.bytes - 14) / 12) throw bad("invalid_play_imd");
                stage = tempoRemaining == 0 ? 2 : 1;
            } else if (stage == 1) {
                if (!(Double.longBitsToDouble(le(record, 4, 8)) > 0.0)) throw bad("invalid_play_imd");
                if (--tempoRemaining == 0) stage = 2;
            } else if (stage == 2) {
                if (le(record, 0, 2) != 0x0303) throw bad("invalid_play_imd");
                notesRemaining = le(record, 2, 4);
                if (notesRemaining > (asset.bytes - position) / 11) throw bad("invalid_play_imd");
                stage = notesRemaining == 0 ? 4 : 3;
            } else {
                int flag = (int) le(record, 0, 2), type = flag & 0x1f, chain = flag & ~0x1f;
                int lane = record[6] & 255, param = (int) le(record, 7, 4);
                // Legacy composite Holds store a duration, even with the Slide bit set.
                if (flag == 0x03 || flag == 0xa3) type = 2;
                if (type > 2 || (chain != 0 && chain != 0x20 && chain != 0x60 && chain != 0xa0)
                        || (type == 0 && chain != 0) || lane >= keys
                        || (type == 1 && (param < -lane || param >= keys - lane))
                        || (type == 2 && param < 0)) throw bad("invalid_play_imd");
                // The native reader resolves interleaved gestures by lane and time.
                // File adjacency is not a streaming invariant.
                if (chain == 0x60) heads++;
                if (chain == 0xa0) tails++;
                if (chain == 0x20) hasMiddle = true;
                if (--notesRemaining == 0) {
                    if (heads != tails || (hasMiddle && heads == 0)) throw bad("invalid_play_imd_link");
                    stage = 4;
                }
            }
        }

        private void audio(byte[] bytes, int offset, int length) throws IOException {
            if (frameOffset < 0 && headUsed >= 4) {
                if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                    if (headUsed < 10) return;
                    int version = head[3] & 255;
                    if (version < 2 || version > 4 || (head[4] & 255) == 255) throw bad("invalid_play_mp3");
                    long size = 0;
                    for (int i = 6; i < 10; i++) {
                        if ((head[i] & 128) != 0) throw bad("invalid_play_mp3");
                        size = (size << 7) | (head[i] & 127);
                    }
                    frameOffset = 10 + size + (version == 4 && (head[5] & 16) != 0 ? 10 : 0);
                } else frameOffset = 0;
                if (frameOffset > asset.bytes - 4) throw bad("invalid_play_mp3");
                int available = (int) Math.max(0, Math.min(4L, headUsed - frameOffset));
                if (available > 0) { System.arraycopy(head, (int) frameOffset, audioFrame, 0, available); audioUsed = available; }
            }
            if (frameOffset >= 0 && audioUsed < 4) {
                long next = frameOffset + audioUsed;
                if (next >= seen && next < seen + length) {
                    int start = (int) (next - seen), count = Math.min(4 - audioUsed, length - start);
                    System.arraycopy(bytes, offset + start, audioFrame, audioUsed, count); audioUsed += count;
                }
            }
        }

        void finish() throws IOException {
            if (seen != asset.bytes) throw bad("invalid_play_asset_length");
            if (asset.kind.equals("chart")) {
                if (stage != 4) throw bad("invalid_play_imd");
            } else if (asset.kind.equals("audio")) {
                if (audioUsed != 4 || (audioFrame[0] & 255) != 255 || (audioFrame[1] & 224) != 224
                        || ((audioFrame[1] >>> 3) & 3) == 1 || ((audioFrame[1] >>> 1) & 3) != 1
                        || ((audioFrame[2] >>> 4) & 15) == 0 || ((audioFrame[2] >>> 4) & 15) == 15
                        || ((audioFrame[2] >>> 2) & 3) == 3) throw bad("invalid_play_mp3");
            } else if (asset.kind.equals("video")) {
                video.finish();
            } else if (asset.mediaType.equals("image/png")) {
                if (headUsed < 24 || (head[0] & 255) != 137 || !ascii(head, 1, "PNG\r\n\032\n")
                        || be(head, 8, 4) != 13 || !ascii(head, 12, "IHDR")
                        || be(head, 16, 4) == 0 || be(head, 20, 4) == 0
                        || tailUsed != 12 || be(tail, 0, 4) != 0 || !ascii(tail, 4, "IEND")
                        || be(tail, 8, 4) != 0xae426082L) throw bad("invalid_play_image");
            } else if (asset.mediaType.equals("image/jpeg")) {
                if (headUsed < 4 || (head[0] & 255) != 255 || (head[1] & 255) != 216 || (head[2] & 255) != 255
                        || tailUsed < 2 || (tail[tailUsed - 2] & 255) != 255 || (tail[tailUsed - 1] & 255) != 217)
                    throw bad("invalid_play_image");
            } else if (headUsed < 16 || !ascii(head, 0, "RIFF") || le(head, 4, 4) + 8 != asset.bytes
                    || !ascii(head, 8, "WEBP") || !(ascii(head, 12, "VP8 ") || ascii(head, 12, "VP8L")
                    || ascii(head, 12, "VP8X"))) throw bad("invalid_play_image");
        }

        private static boolean ascii(byte[] bytes, int offset, String text) {
            for (int i = 0; i < text.length(); i++) if ((bytes[offset + i] & 255) != text.charAt(i)) return false;
            return true;
        }
        private static long le(byte[] b, int offset, int count) {
            long value = 0;
            for (int i = 0; i < count; i++) value |= (b[offset + i] & 255L) << (8 * i);
            return value;
        }
        private static long be(byte[] b, int offset, int count) {
            long value = 0;
            for (int i = 0; i < count; i++) value = (value << 8) | (b[offset + i] & 255L);
            return value;
        }

        private static final class Mp4Envelope {
            final long bytes;
            final byte[] header = new byte[16];
            long offset, remaining;
            int used, width = 8;
            boolean ftyp, moov, mdat;
            Mp4Envelope(long bytes) { this.bytes = bytes; }
            void update(byte[] data, int begin, int length) throws IOException {
                int end = begin + length;
                while (begin < end) {
                    if (remaining > 0) {
                        int count = (int) Math.min(remaining, end - begin);
                        begin += count; offset += count; remaining -= count;
                        continue;
                    }
                    int count = Math.min(width - used, end - begin);
                    System.arraycopy(data, begin, header, used, count);
                    used += count; offset += count; begin += count;
                    if (used != width) continue;
                    long size = be(header, 0, 4);
                    if (size == 1 && width == 8) { width = 16; continue; }
                    if (size == 1) size = be(header, 8, 8);
                    if (size == 0) size = bytes - (offset - width);
                    if (size < width || size > bytes - (offset - width)) throw bad("invalid_play_mp4");
                    if (ascii(header, 4, "ftyp")) {
                        if (size < width + 8) throw bad("invalid_play_mp4");
                        ftyp = true;
                    }
                    moov |= ascii(header, 4, "moov"); mdat |= ascii(header, 4, "mdat");
                    remaining = size - width; used = 0; width = 8;
                }
            }
            void finish() throws IOException {
                if (offset != bytes || used != 0 || remaining != 0 || !ftyp || !moov || !mdat)
                    throw bad("invalid_play_mp4");
            }
        }
    }
}
