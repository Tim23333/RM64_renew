package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/** Offline host check of the real manifest, cache and per-round loader with synthetic payloads. */
public final class ClassicOnlineMediaHost {
    private static String id(int value) { return new UUID(0, value).toString(); }

    private static byte[] payload(String kind) {
        return ("background".equals(kind) ? "cover" : kind).getBytes(StandardCharsets.US_ASCII);
    }

    private static String digest(byte[] data) {
        return Rm64OnlinePlayManifest.hex(Rm64OnlinePlayManifest.sha256().digest(data));
    }

    private static Rm64OnlinePlayManifest manifest(String difficulty, boolean video) throws Exception {
        String revision = digest(payload("chart"));
        Rm64OnlinePlayManifest.Selection selection = new Rm64OnlinePlayManifest.Selection(
                id(1), id(2), id(3), id(4), revision, 6, difficulty);
        JSONObject chart = new JSONObject().put("chartId", id(4)).put("chartRevision", revision)
                .put("keys", 6).put("difficulty", difficulty).put("mode", "classic").put("format", "imd")
                .put("rating", 8).put("durationMs", 1000).put("noteCount", 1).put("default", false);
        JSONArray assets = new JSONArray();
        StringBuilder hashes = new StringBuilder("RM-SONG-FILES-SHA256-V1\n");
        String[] kinds = {"audio", "chart", "cover", "background", "video"};
        String[] mime = {"audio/mpeg", "application/octet-stream", "image/png", "image/png", "video/mp4"};
        for (int i = 0; i < (video ? 5 : 4); i++) {
            String assetId = id(i == 3 ? 12 : 10 + i);
            byte[] bytes = payload(kinds[i]);
            String sha = digest(bytes);
            assets.put(new JSONObject().put("assetId", assetId).put("kind", kinds[i]).put("mediaType", mime[i])
                    .put("bytes", bytes.length).put("sha256", sha).put("url", "/api/v1/assets/" + assetId));
            hashes.append(kinds[i]).append('\t').append(bytes.length).append('\t').append(sha).append('\n');
        }
        JSONObject descriptor = new JSONObject().put("schema", 1).put("serverId", id(1))
                .put("songId", id(2)).put("songVersionId", id(3)).put("chart", chart).put("assets", assets)
                .put("contentSha256", digest(hashes.toString().getBytes(StandardCharsets.US_ASCII)));
        return Rm64OnlinePlayManifest.parse("offline", selection, descriptor);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void check(File root) throws Exception {
        Rm64OnlinePlayManifest full = manifest("mx", true);
        Rm64ClassicOnlineMedia first = new Rm64ClassicOnlineMedia("first");
        List<String> order = new ArrayList<>();
        require("cover".equals(first.progress(false).getString("phase")));
        Rm64ClassicOnlineMedia.Prepared result = first.resolve(root, full, "title", "artist", ref -> {
            order.add(ref.kind);
            return (asset, output, owner) -> output.write(payload(ref.kind));
        });
        require(order.equals(Arrays.asList("cover", "background", "audio", "chart", "video")));
        require(result.downloads == 4 && result.chart.difficulty == 3 && result.chart.slot.equals("6k/mx"));
        require(result.chart.title.equals("title") && result.chart.artist.equals("artist"));
        require(result.chart.background.equals(result.chart.titleImage) && new File(root, result.video).isFile());
        require(Arrays.equals(result.chart.verifiedImd(), payload("chart")));
        result.chart.verifyAudio();
        JSONObject progress = first.progress(false);
        require(progress.getString("phase").equals("media") && progress.getLong("total") == 20
                && progress.getLong("completed") == 20 && progress.getString("cover").equals(result.chart.titleImage));
        require(first.progress(true).getString("phase").equals("complete"));

        Rm64ClassicOnlineMedia replay = new Rm64ClassicOnlineMedia("replay");
        order.clear();
        result = replay.resolve(root, manifest("sp", false), "", "", ref -> {
            order.add(ref.kind);
            return (asset, output, owner) -> { throw new AssertionError("unexpected download"); };
        });
        require(order.size() == 4 && result.downloads == 0 && result.video == null && result.chart.difficulty == 4);
        require(replay.progress(false).getLong("completed") == 15);

        try {
            new Rm64ClassicOnlineMedia("expired").resolve(root, full, "", "", ref -> {
                throw new IOException("account_changed");
            });
            throw new AssertionError("cached media bypassed account check");
        } catch (IOException failure) {
            require("account_changed".equals(failure.getMessage()));
        }

        Rm64ClassicOnlineMedia cancelled = new Rm64ClassicOnlineMedia("cancelled");
        File empty = new File(root, "cancelled");
        try {
            cancelled.resolve(empty, full, "", "", ref -> (asset, output, owner) -> {
                output.write(1);
                cancelled.cancel();
                output.write(2);
            });
            throw new AssertionError("cancelled write accepted");
        } catch (IOException failure) {
            require("request_cancelled".equals(failure.getMessage()));
            try (Stream<Path> files = Files.list(empty.toPath())) { require(files.count() == 0); }
        }
        Files.delete(empty.toPath());

        // The final aggregate must re-measure files verified earlier in the loop.
        Path chart = result.chart.chart.toPath();
        try {
            new Rm64ClassicOnlineMedia("changed").resolve(root, full, "", "", ref -> {
                if ("video".equals(ref.kind)) Files.write(chart, payload("other"));
                return (asset, output, owner) -> { throw new AssertionError("unexpected download"); };
            });
            throw new AssertionError("changed chart accepted");
        } catch (IOException failure) {
            require("asset_integrity_failed".equals(failure.getMessage()));
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("rm64-media-").toRealPath();
        try {
            check(dir.toFile());
            System.out.println("PASS Classic online media preparation");
        } finally {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : (Iterable<Path>) files::iterator) Files.delete(file);
            }
            Files.delete(dir);
        }
    }
}
