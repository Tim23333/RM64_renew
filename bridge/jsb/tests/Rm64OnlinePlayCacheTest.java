package com.cocos.game;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.cocos.game.Rm64OnlinePlayCache.*;

/** Pure Java, filesystem-only tests. No sockets, Android runtime or product assets. */
public final class Rm64OnlinePlayCacheTest {
    private static final String SERVER = id(1), OWNER = "server/user/epoch-1/round-1";
    private static Path work;
    private static int passed, symlinkSkips;
    private static final byte[] IMAGE = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a3ioAAAAASUVORK5CYII=");
    private static final byte[] DATA = new byte[150003];
    static { for (int i = 0; i < DATA.length; ++i) DATA[i] = (byte) (i * 31); }

    interface Task { void run() throws Exception; }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void test(String name, Task task) throws Exception {
        int skipped = symlinkSkips;
        task.run();
        if (skipped != symlinkSkips) { System.out.println("NOT_RUN " + name); return; }
        passed++; System.out.println("PASS " + name);
    }
    private static void fails(String code, Task task) throws Exception {
        try { task.run(); throw new AssertionError("expected " + code); }
        catch (IOException failure) { check(code.equals(failure.getMessage()), failure.toString()); }
    }
    private static String id(int value) { return String.format("00000000-0000-0000-0000-%012d", value); }
    private static String sha(byte[] bytes) throws Exception {
        StringBuilder out = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) out.append(String.format("%02x", value & 255));
        return out.toString();
    }
    private static Asset asset(int n, byte[] data) throws Exception {
        return new Asset(SERVER, id(n), sha(data), data.length, "chart", "application/octet-stream");
    }
    private static Rm64OnlinePlayCache cache() throws Exception {
        return new Rm64OnlinePlayCache(Files.createTempDirectory(work, "cache-").toFile());
    }
    private static Download bytes(byte[] data, AtomicInteger calls) {
        return (asset, output, transfer) -> {
            calls.incrementAndGet();
            for (int at = 0; at < data.length; at += 7919) output.write(data, at, Math.min(7919, data.length - at));
        };
    }
    private static Download unexpected() { return (a, o, t) -> { throw new AssertionError("unexpected download"); }; }
    private static void noParts(File parent) {
        for (String name : parent.list()) check(!name.endsWith(".part"), "partial leaked: " + name);
    }

    public static void main(String[] args) throws Exception {
        work = new File(args.length == 0 ? "work/b10-play-cache" : args[0]).getCanonicalFile().toPath();
        Files.createDirectories(work);
        test("cold streamed bytes, exact key and extension", () -> {
            Rm64OnlinePlayCache cache = cache(); Asset a = asset(2, DATA); AtomicInteger calls = new AtomicInteger();
            Resolved result = cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, calls));
            check(calls.get() == 1 && Arrays.equals(DATA, Files.readAllBytes(result.file.toPath())), "cold content");
            check(result.bytes == DATA.length && result.sha256.equals(sha(DATA)), "measurement");
            check(a.key.equals(sha((SERVER + "\n" + a.assetId + "\n" + a.sha256).getBytes(StandardCharsets.UTF_8))), "key");
            check(result.file.getName().equals(a.key + ".bin"), "safe chart suffix"); noParts(result.file.getParentFile());
        });
        test("loading progress reports only staged chunks; verified hits add no transfer bytes", () -> {
            Rm64OnlinePlayCache cache = cache(); Asset a = asset(2, DATA);
            List<Long> progress = new ArrayList<>();
            Resolved result = cache.get(a, OWNER, new Transfer(OWNER), (descriptor, output, transfer) -> {
                output.write(DATA, 0, 60_000);
                check(progress.equals(Collections.singletonList(60_000L)), "first write not published live");
                output.write(DATA, 60_000, DATA.length - 60_000);
            }, progress::add);
            check(progress.equals(Arrays.asList(60_000L, (long) DATA.length)), "staged byte sequence");
            Resolved hit = cache.get(a, OWNER, new Transfer(OWNER), unexpected(), progress::add);
            check(hit.bytes == result.bytes && progress.size() == 2, "verified hit reported as new download");
        });
        test("cold reopen hot hit does not download", () -> {
            Rm64OnlinePlayCache cache = cache(); Asset a = asset(2, DATA);
            Resolved first = cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, new AtomicInteger()));
            Rm64OnlinePlayCache reopened = new Rm64OnlinePlayCache(first.file.getParentFile());
            Resolved hit = reopened.get(a, OWNER, new Transfer(OWNER), unexpected());
            check(hit.file.equals(first.file), "persistent hit");
        });
        test("same-size corruption rehashes, deletes exact object and refetches", () -> {
            Rm64OnlinePlayCache cache = cache(); Asset a = asset(2, DATA); AtomicInteger calls = new AtomicInteger();
            Resolved result = cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, calls));
            File unrelated = new File(result.file.getParentFile(), "unrelated.bin"); Files.write(unrelated.toPath(), new byte[]{77});
            Files.write(result.file.toPath(), new byte[DATA.length]);
            cache.get(a, OWNER, new Transfer(OWNER), (descriptor, output, transfer) -> {
                check(!result.file.exists() && unrelated.isFile(), "only exact corrupt object deleted");
                bytes(DATA, calls).write(descriptor, output, transfer);
            });
            check(calls.get() == 2 && Files.readAllBytes(unrelated.toPath())[0] == 77, "corrupt repair");
        });
        test("truncated and oversized cache objects refetch", () -> {
            Rm64OnlinePlayCache cache = cache(); Asset a = asset(2, DATA); AtomicInteger calls = new AtomicInteger();
            Resolved result = cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, calls));
            for (int size : new int[]{0, DATA.length - 1, DATA.length + 3}) {
                Files.write(result.file.toPath(), new byte[size]); cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, calls));
            }
            check(calls.get() == 4, "length mismatch re-download");
        });
        test("download IOException leaves no admitted file or part and retry works", () -> {
            File dir = Files.createTempDirectory(work, "error-").toFile(); Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(dir);
            Asset a = asset(2, DATA);
            fails("download_failed", () -> cache.get(a, OWNER, new Transfer(OWNER), (d, o, t) -> {
                o.write(DATA, 0, 99); throw new IOException("download_failed");
            }));
            check(dir.list().length == 0, "failed publication");
            cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, new AtomicInteger())); noParts(dir);
        });
        test("short, overlong and wrong-hash injected streams fail", () -> {
            File dir = Files.createTempDirectory(work, "integrity-").toFile(); Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(dir);
            Asset a = asset(2, DATA);
            fails("asset_integrity_failed", () -> cache.get(a, OWNER, new Transfer(OWNER), (d, o, t) -> o.write(DATA, 0, 3)));
            fails("asset_stream_too_long", () -> cache.get(a, OWNER, new Transfer(OWNER), (d, o, t) -> { o.write(DATA); o.write(1); }));
            fails("asset_integrity_failed", () -> cache.get(a, OWNER, new Transfer(OWNER), (d, o, t) -> o.write(new byte[DATA.length])));
            check(dir.list().length == 0, "unverified files retained");
        });
        test("actual staging tamper rejected despite correct injected stream", () -> {
            File dir = Files.createTempDirectory(work, "staging-tamper-").toFile();
            Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(dir);
            fails("asset_integrity_failed", () -> cache.get(asset(2, DATA), OWNER, new Transfer(OWNER), (d, o, t) -> {
                o.write(DATA);
                File[] parts = dir.listFiles((parent, name) -> name.endsWith(".part"));
                check(parts.length == 1, "exact staging file");
                Files.write(parts[0].toPath(), new byte[DATA.length]);
            }));
            check(dir.list().length == 0, "tampered staging retained");
        });
        test("owner mismatch denies cold and hot operations", () -> {
            Rm64OnlinePlayCache cache = cache(); Asset a = asset(2, DATA);
            fails("owner_mismatch", () -> cache.get(a, "other", new Transfer(OWNER), unexpected()));
            cache.get(a, OWNER, new Transfer(OWNER), bytes(DATA, new AtomicInteger()));
            fails("owner_mismatch", () -> cache.get(a, "other", new Transfer(OWNER), unexpected()));
        });
        test("cancel hook exactly once; pre-cancel cannot download", () -> {
            Rm64OnlinePlayCache cache = cache(); AtomicInteger hooks = new AtomicInteger(); Transfer t = new Transfer(OWNER, hooks::incrementAndGet);
            t.cancel(); t.cancel(); check(t.isCancelled() && hooks.get() == 1, "cancel hook");
            fails("request_cancelled", () -> cache.get(asset(2, DATA), OWNER, t, unexpected()));
        });
        test("cancel during stream and after final byte prevents publication", () -> {
            for (boolean afterFull : new boolean[]{false, true}) {
                File dir = Files.createTempDirectory(work, "cancel-").toFile(); Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(dir);
                Transfer t = new Transfer(OWNER);
                fails("request_cancelled", () -> cache.get(asset(2, DATA), OWNER, t, (d, o, token) -> {
                    o.write(DATA, 0, afterFull ? DATA.length : 10); token.cancel(); if (!afterFull) o.write(1);
                }));
                check(dir.list().length == 0, "cancel publication");
            }
        });
        test("retained output cannot write after callback; close is respected", () -> {
            Rm64OnlinePlayCache cache = cache(); AtomicReference<OutputStream> retained = new AtomicReference<>();
            Resolved result = cache.get(asset(2, DATA), OWNER, new Transfer(OWNER), (d, o, t) -> { retained.set(o); o.write(DATA); o.close(); });
            fails("asset_stream_closed", () -> retained.get().write(1));
            check(Arrays.equals(DATA, Files.readAllBytes(result.file.toPath())), "post-return mutation");
        });
        test("descriptor identities MIME kind and limits are strict", () -> {
            fails("invalid_asset_descriptor", () -> new Asset("../root", id(2), sha(DATA), 1, "chart", "application/octet-stream"));
            fails("invalid_asset_descriptor", () -> new Asset(SERVER, "../../escaped", sha(DATA), 1, "chart", "application/octet-stream"));
            fails("invalid_asset_descriptor", () -> new Asset(SERVER, id(2), "../sha", 1, "chart", "application/octet-stream"));
            fails("invalid_asset_descriptor", () -> new Asset(SERVER, id(2), sha(DATA), 0, "chart", "application/octet-stream"));
            fails("invalid_asset_type", () -> new Asset(SERVER, id(2), sha(DATA), 1, "audio", "application/octet-stream"));
            fails("invalid_asset_type", () -> new Asset(SERVER, id(2), sha(DATA), 1, "../chart", "application/octet-stream"));
            fails("invalid_asset_length", () -> new Asset(SERVER, id(2), sha(DATA), 64L * 1024 * 1024 + 1, "chart", "application/octet-stream"));
            fails("invalid_asset_length", () -> new Asset(SERVER, id(2), sha(DATA), 8L * 1024 * 1024 + 1, "cover", "image/png"));
        });
        test("key scopes server asset and content; extensions use MIME only", () -> {
            Asset a = asset(2, DATA);
            check(!a.key.equals(new Asset(id(9), a.assetId, a.sha256, a.bytes, a.kind, a.mediaType).key), "server isolation");
            check(!a.key.equals(asset(3, DATA).key) && !a.key.equals(asset(2, IMAGE).key), "asset/hash isolation");
            String[][] types = {{"audio", "audio/mpeg", ".mp3"}, {"cover", "image/jpeg", ".jpg"},
                {"background", "image/webp", ".webp"}, {"video", "video/mp4", ".mp4"}};
            Rm64OnlinePlayCache cache = cache();
            for (String[] type : types) {
                Asset d = new Asset(SERVER, id(2), sha(DATA), DATA.length, type[0], type[1]);
                check(cache.get(d, OWNER, new Transfer(OWNER), bytes(DATA, new AtomicInteger())).file.getName().endsWith(type[2]), "suffix");
            }
        });
        aggregateTests();
        pathTests();
        test("two independent owners cannot cancel or delete each other's partials", () -> {
            File dir = Files.createTempDirectory(work, "owners-").toFile(); Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(dir);
            CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1); Transfer first = new Transfer(OWNER);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try { cache.get(asset(2, DATA), OWNER, first, (d, o, t) -> {
                    o.write(DATA, 0, 10); started.countDown(); await(resume); o.write(DATA, 10, DATA.length - 10);
                }); } catch (Throwable error) { failure.set(error); }
            });
            worker.start(); check(started.await(2, TimeUnit.SECONDS), "first owner started");
            Resolved other = cache.get(asset(3, IMAGE), "other", new Transfer("other"), bytes(IMAGE, new AtomicInteger()));
            first.cancel(); resume.countDown(); worker.join(2000); check(!worker.isAlive(), "cancel ended");
            check(failure.get() instanceof IOException && "request_cancelled".equals(failure.get().getMessage()), "cancel result");
            check(Arrays.equals(IMAGE, Files.readAllBytes(other.file.toPath())), "other owner preserved"); noParts(dir);
        });
        System.out.println("PASS_B10_PLAY_CACHE checks=" + passed + " symlinkSkips=" + symlinkSkips + " network=false");
    }

    private static void await(CountDownLatch latch) throws IOException {
        try { if (!latch.await(2, TimeUnit.SECONDS)) throw new IOException("test_timeout"); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
    }

    private static void aggregateTests() throws Exception {
        Rm64OnlinePlayCache cache = cache(); Transfer transfer = new Transfer(OWNER);
        Map<String, Resolved> files = new LinkedHashMap<>();
        byte[][] contents = {"audio\r\n\u0000".getBytes(StandardCharsets.UTF_8), new byte[]{0, 1, -1, 13, 10}, IMAGE, IMAGE};
        String[] kinds = {"audio", "chart", "cover", "background"};
        String[] types = {"audio/mpeg", "application/octet-stream", "image/png", "image/png"};
        for (int i = 0; i < kinds.length; i++) {
            // Cover/background share one physical blob but require two canonical rows.
            Asset a = new Asset(SERVER, id(i == 3 ? 12 : 10 + i), sha(contents[i]), contents[i].length, kinds[i], types[i]);
            files.put(kinds[i], cache.get(a, OWNER, transfer, bytes(contents[i], new AtomicInteger())));
        }
        test("aggregate actual bytes fixed order and shared physical image", () -> {
            StringBuilder canonical = new StringBuilder("RM-SONG-FILES-SHA256-V1\n");
            for (int i = 0; i < kinds.length; i++) canonical.append(kinds[i]).append('\t').append(contents[i].length)
                    .append('\t').append(sha(contents[i])).append('\n');
            String actual = cache.aggregate(files, OWNER, transfer);
            check(actual.equals(sha(canonical.toString().getBytes(StandardCharsets.US_ASCII))), "canonical transcript");
            check(files.get("cover").file.equals(files.get("background").file), "physical sharing");
            writeOracle("oracle-four.tsv", files);
            System.out.println("AGGREGATE_FOUR=" + actual);
        });
        test("aggregate optional video and map order independence", () -> {
            byte[] data = new byte[]{1, 3, 5, 7}; Asset a = new Asset(SERVER, id(15), sha(data), data.length, "video", "video/mp4");
            files.put("video", cache.get(a, OWNER, transfer, bytes(data, new AtomicInteger())));
            List<String> keys = new ArrayList<>(files.keySet()); Collections.reverse(keys); Map<String, Resolved> reversed = new LinkedHashMap<>();
            for (String key : keys) reversed.put(key, files.get(key));
            check(cache.aggregate(files, OWNER, transfer).equals(cache.aggregate(reversed, OWNER, transfer)), "map order");
            writeOracle("oracle-five.tsv", files); System.out.println("AGGREGATE_FIVE=" + cache.aggregate(files, OWNER, transfer));
        });
        test("aggregate requires actual current files, not previous proof", () -> {
            Resolved r = files.get("chart"); byte[] original = Files.readAllBytes(r.file.toPath()); Files.write(r.file.toPath(), new byte[original.length]);
            fails("asset_integrity_failed", () -> cache.aggregate(files, OWNER, transfer)); Files.write(r.file.toPath(), original);
        });
        test("aggregate rejects foreign owner, missing kind and renamed kind", () -> {
            fails("owner_mismatch", () -> cache.aggregate(files, "other", new Transfer("other")));
            Map<String, Resolved> missing = new LinkedHashMap<>(files); missing.remove("chart");
            fails("invalid_manifest_assets", () -> cache.aggregate(missing, OWNER, transfer));
            Map<String, Resolved> wrong = new LinkedHashMap<>(files); wrong.put("other", wrong.remove("video"));
            fails("invalid_resolved_asset", () -> cache.aggregate(wrong, OWNER, transfer));
        });
        test("aggregate rejects other cache root", () -> fails("invalid_resolved_asset", () -> cache().aggregate(files, OWNER, transfer)));
        test("aggregate rejects different server and conflicting shared asset descriptors", () -> {
            Resolved previous = files.get("background");
            Asset otherServer = new Asset(id(99), id(12), sha(IMAGE), IMAGE.length, "background", "image/png");
            files.put("background", cache.get(otherServer, OWNER, transfer, bytes(IMAGE, new AtomicInteger())));
            fails("manifest_server_mismatch", () -> cache.aggregate(files, OWNER, transfer));
            byte[] different = new byte[]{7, 8, 9};
            Asset conflict = new Asset(SERVER, id(12), sha(different), different.length, "background", "image/png");
            files.put("background", cache.get(conflict, OWNER, transfer, bytes(different, new AtomicInteger())));
            fails("manifest_asset_conflict", () -> cache.aggregate(files, OWNER, transfer));
            files.put("background", previous);
        });
        test("aggregate cancel does not admit earlier resolved proofs", () -> {
            Transfer cancelled = new Transfer(OWNER); cancelled.cancel();
            fails("request_cancelled", () -> cache.aggregate(files, OWNER, cancelled));
        });
    }

    private static void writeOracle(String name, Map<String, Resolved> files) throws IOException {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Resolved> entry : files.entrySet()) out.append(entry.getKey()).append('\t')
                .append(entry.getValue().file.getAbsolutePath()).append('\n');
        Files.write(work.resolve(name), out.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void pathTests() throws Exception {
        test("dot path and directory object rejected without deleting contents", () -> {
            File parent = Files.createTempDirectory(work, "paths-").toFile();
            fails("cache_path_alias", () -> new Rm64OnlinePlayCache(new File(parent, "../escape")));
            Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(parent); Asset a = asset(2, DATA);
            Path directory = parent.toPath().resolve(a.key + ".bin"); Files.createDirectory(directory); Files.write(directory.resolve("keep"), IMAGE);
            fails("invalid_cache_file", () -> cache.get(a, OWNER, new Transfer(OWNER), unexpected()));
            check(Files.exists(directory.resolve("keep")), "directory contents retained");
        });
        test("symbolic root and object rejected; target bytes preserved", () -> {
            Path parent = Files.createTempDirectory(work, "links-"); Path outside = Files.createDirectory(parent.resolve("outside"));
            Path link = parent.resolve("root-link");
            try { Files.createSymbolicLink(link, outside); }
            catch (IOException | UnsupportedOperationException noPrivilege) {
                symlinkSkips++; System.out.println("SKIP native symbolic link creation unavailable on this host"); return;
            }
            fails("cache_path_alias", () -> new Rm64OnlinePlayCache(link.toFile()));
            Path real = Files.createDirectory(parent.resolve("real")); Rm64OnlinePlayCache cache = new Rm64OnlinePlayCache(real.toFile());
            Asset a = asset(2, DATA); Path target = outside.resolve("keep.bin"); Files.write(target, DATA);
            Files.createSymbolicLink(real.resolve(a.key + ".bin"), target);
            fails("cache_path_alias", () -> cache.get(a, OWNER, new Transfer(OWNER), unexpected()));
            check(Arrays.equals(DATA, Files.readAllBytes(target)), "linked target untouched");
        });
    }
}
