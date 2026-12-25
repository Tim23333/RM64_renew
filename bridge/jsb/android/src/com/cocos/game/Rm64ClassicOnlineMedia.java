package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** Per-run transfer and cache verification. Only the round can arm a result or open playback. */
final class Rm64ClassicOnlineMedia {
    private static final List<String> ORDER = Arrays.asList("cover", "background", "audio", "chart", "video");

    static final class Prepared {
        final Rm64ClassicLibrary.Chart chart;
        final String video;
        final int downloads;

        Prepared(Rm64ClassicLibrary.Chart chart, String video, int downloads) {
            this.chart = chart;
            this.video = video;
            this.downloads = downloads;
        }
    }

    /** Recheck the account even on cache hits. Only a miss invokes the returned download. */
    interface Source {
        Rm64OnlinePlayCache.Download authorize(Rm64OnlinePlayManifest.Asset asset) throws IOException;
    }

    final Rm64OnlineHttp.CoverTransfer connection = new Rm64OnlineHttp.CoverTransfer();
    private final String run;
    private final Rm64OnlinePlayCache.Transfer transfer;
    private int downloads;
    private volatile long total, completed;
    private volatile String cover;

    Rm64ClassicOnlineMedia(String run) {
        this.run = run;
        transfer = new Rm64OnlinePlayCache.Transfer(run, connection::cancel);
    }

    void cancel() {
        transfer.cancel();
    }

    JSONObject progress(boolean ready) throws JSONException {
        String image = cover;
        long done = completed, size = total;
        String phase = ready ? "complete" : image == null ? "cover" : done < size ? "download" : "media";
        return new JSONObject().put("phase", phase).put("online", true)
                .put("completed", done).put("total", size).put("cover", image);
    }

    Prepared prepare(Rm64Online.PlayAccess online, Rm64OnlinePlayManifest manifest, String title, String artist)
            throws IOException {
        return resolve(Rm64LibraryLocation.onlineRoot(online.context), manifest, title, artist, ref -> {
            online.access();
            return (entry, output, owner) -> {
                try {
                    online.transport.download(online.access(), manifest, ref, online.capabilities, output, connection);
                } catch (JSONException failure) {
                    throw new IOException("在线媒体回执无效", failure);
                }
            };
        });
    }

    Prepared resolve(File root, Rm64OnlinePlayManifest manifest, String title, String artist, Source source)
            throws IOException {
        Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(root);
        Rm64OnlinePlayManifest.Selection selection = manifest.selection;
        total = manifest.totalBytes;
        ArrayList<Rm64OnlinePlayManifest.Asset> ordered = new ArrayList<>(manifest.assets);
        ordered.sort(Comparator.comparingInt(asset -> ORDER.indexOf(asset.kind)));
        HashMap<String, Rm64OnlinePlayCache.Resolved> media = new HashMap<>();
        HashSet<String> counted = new HashSet<>();
        long verified = 0;
        for (Rm64OnlinePlayManifest.Asset ref : ordered) {
            Rm64OnlinePlayCache.Download download = source.authorize(ref);
            Rm64OnlinePlayCache.Asset asset = new Rm64OnlinePlayCache.Asset(selection.serverId, ref.assetId,
                    ref.sha256, ref.bytes, ref.kind, ref.mediaType);
            final long prior = verified;
            final boolean unique = counted.add(ref.assetId);
            Rm64OnlinePlayCache.Resolved resolved = cache.get(asset, run, transfer, (entry, output, owner) -> {
                download.write(entry, output, owner);
                downloads++;
            }, bytes -> {
                if (unique) completed = prior + bytes;
            });
            media.put(ref.kind, resolved);
            if ("cover".equals(ref.kind)) cover = resolved.file.getPath();
            if (unique) verified += resolved.bytes;
            completed = verified;
        }
        if (!manifest.contentSha256.equals(cache.aggregate(media, run, transfer))) {
            throw new IOException("在线媒体整组校验不一致");
        }
        Rm64OnlinePlayCache.Resolved chart = media.get("chart");
        Rm64OnlinePlayCache.Resolved audio = media.get("audio");
        Rm64OnlinePlayCache.Resolved video = media.get("video");
        return new Prepared(new Rm64ClassicLibrary.Chart(selection.songId, selection.chartId,
                selection.chartRevision, chart.sha256, title, artist, selection.keys, selection.difficulty,
                manifest.rating, root, chart.file, audio.file, audio.sha256, media.get("background").file,
                media.get("cover").file),
                video == null ? null : root.toPath().relativize(video.file.toPath()).toString(), downloads);
    }
}
