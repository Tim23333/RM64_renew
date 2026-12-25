package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import static com.cocos.game.Rm64OnlineRequests.required;

/** Activity-scoped references and bounded cover transfers. No account credentials are stored here. */
final class Rm64OnlineCovers {
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), r -> {
                Thread t = new Thread(r, "RM64-online-cover"); t.setDaemon(true); return t;
            });
    private static final int COVER_REF_LIMIT = 256;
    // Platform objects only: JS receives opaque keys, never URLs or authorization descriptors.
    private final LinkedHashMap<String, CoverEntry> coverRefs = new LinkedHashMap<>(32, 0.75f, true);
    private String selectedDetailCoverKey;

    static final class CoverEntry {
        final Rm64OnlineHttp.CoverRef ref;
        final Rm64OnlineHttp transport;
        final Rm64OnlineHttp.Meta meta;
        final long epoch, generation;
        final boolean production;
        CoverEntry(Rm64OnlineHttp.CoverRef ref, Rm64OnlineHttp transport, Rm64OnlineHttp.Meta meta,
                   long epoch, long generation, boolean production) {
            this.epoch = epoch; this.generation = generation; this.production = production;
            this.ref = ref; this.transport = transport; this.meta = meta;
        }

        String fetch(String access, File cache, Rm64OnlineHttp.CoverTransfer transfer) throws IOException, JSONException {
            Rm64LibraryLocation.prepareMediaDirectory(cache.getParentFile());
            return transport.fetchCover(ref, access, meta, cache, transfer);
        }
    }

    CoverEntry lookup(String key) { return coverRefs.get(key); }

    void clear() {
        coverRefs.clear();
        selectedDetailCoverKey = null;
    }

    Runnable enqueue(Consumer<Rm64OnlineHttp.CoverTransfer> fetch) {
        Rm64OnlineHttp.CoverTransfer transfer = new Rm64OnlineHttp.CoverTransfer();
        FutureTask<Void> task = new FutureTask<>(() -> fetch.accept(transfer), null);
        workers.execute(task);
        return () -> {
            transfer.cancel();
            task.cancel(true);
            workers.remove(task);
        };
    }

    static File cache(File root, String origin, String installationId, String server, String user) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((origin + "\n" + installationId
                    + "\n" + server + "\n" + user).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            return new File(root, hex.toString());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    void remember(String op, JSONObject result,
            Map<String, Rm64OnlineHttp.CoverRef> returned, Rm64OnlineHttp transport,
            Rm64OnlineHttp.Meta capabilities, long epoch, long generation, boolean production) throws JSONException {
        if (!"catalog".equals(op) && !"detail".equals(op)) return;
        LinkedHashMap<String, CoverEntry> next = new LinkedHashMap<>(32, 0.75f, true);
        next.putAll(coverRefs);
        String detailKey = selectedDetailCoverKey;
        if ("catalog".equals(op)) {
            JSONArray songs = result.getJSONArray("items");
            for (int i = 0; i < songs.length(); i++)
                rememberCover(songs.getJSONObject(i), next, returned, transport, capabilities, epoch, generation, production);
        } else {
            detailKey = rememberCover(result.getJSONObject("song"), next, returned, transport, capabilities, epoch, generation, production);
        }
        Iterator<String> keys = next.keySet().iterator();
        while (next.size() > COVER_REF_LIMIT && keys.hasNext()) {
            String key = keys.next();
            if (!key.equals(detailKey)) keys.remove();
        }
        coverRefs.clear(); coverRefs.putAll(next); selectedDetailCoverKey = detailKey;
    }

    private static String rememberCover(JSONObject song, Map<String, CoverEntry> next,
            Map<String, Rm64OnlineHttp.CoverRef> returned, Rm64OnlineHttp transport,
            Rm64OnlineHttp.Meta capabilities, long epoch, long generation, boolean production) throws JSONException {
        if (!song.has("coverKey")) return null;
        String key = required(song, "coverKey");
        Rm64OnlineHttp.CoverRef ref = returned.get(key);
        if (ref == null || !key.equals(ref.key)) throw new JSONException("Unregistered cover reference");
        next.put(key, new CoverEntry(ref, transport, capabilities, epoch, generation, production));
        return key;
    }
}
