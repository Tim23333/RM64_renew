package com.cocos.game;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Filesystem and actual HTTP cache-hit entry only; no sockets, accounts or Android runtime calls. */
public final class CoverCacheHost {
    static final byte[] PNG = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a3ioAAAAASUVORK5CYII=");
    static final Rm64OnlineCoverCache.Check LIVE = () -> {};
    static Path work;
    static int passed;
    static final AtomicInteger networkAttempts = new AtomicInteger();
    interface Task { void run() throws Exception; }
    static void test(String name, Task task) throws Exception { task.run(); passed++; System.out.println("PASS " + name); }
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static void fails(String code, Task task) throws Exception {
        try { task.run(); throw new AssertionError("expected " + code); }
        catch (Rm64OnlineCoverCache.Failure error) { check(code.equals(error.code), "wrong cache error " + error.code); }
    }
    static String sha(byte[] data) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) hex.append(String.format("%02x", b & 255));
        return hex.toString();
    }
    static String key(int number) { return String.format("%064x", number); }
    static Rm64OnlineCoverCache cache(Path parent, String key, byte[] data, String type) throws Exception {
        return new Rm64OnlineCoverCache(parent.toFile(), key, sha(data), type, data.length);
    }
    static Path parent(String name) throws Exception { Path p = work.resolve(name); Files.createDirectories(p); return p; }
    static Path disk(Path parent, String key, String suffix) { return parent.resolve("verified-covers-v1").resolve(key + suffix); }
    static void noParts(Path parent) {
        String[] names = parent.resolve("verified-covers-v1").toFile().list((d, n) -> n.endsWith(".part"));
        check(names != null && names.length == 0, "temporary leak");
    }
    static void cancelled(Task task) throws Exception {
        try { task.run(); throw new AssertionError("expected cancellation"); }
        catch (IOException error) { check(error.getMessage().equals("request_cancelled"), "cancellation changed"); }
    }
    static Object privateNew(Class<?> type, Object... values) throws Exception {
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (constructor.isSynthetic() || constructor.getParameterCount() != values.length) continue;
            constructor.setAccessible(true); return constructor.newInstance(values);
        }
        throw new AssertionError("Missing actual constructor " + type);
    }
    public static void main(String[] args) throws Exception {
        work = new File(args[0]).toPath(); Files.createDirectories(work);
        java.net.URL.setURLStreamHandlerFactory(protocol -> {
            if (!protocol.equals("http") && !protocol.equals("https")) return null;
            return new java.net.URLStreamHandler() {
                @Override protected java.net.URLConnection openConnection(java.net.URL url) {
                    networkAttempts.incrementAndGet(); throw new AssertionError("HTTP forbidden in cover-cache host");
                }
                @Override protected java.net.URLConnection openConnection(java.net.URL url, java.net.Proxy proxy) {
                    return openConnection(url);
                }
            };
        });
        test("miss_publish_hit_and_touch", () -> {
            Path p = parent("hit"); Rm64OnlineCoverCache c = cache(p, key(1), PNG, "image/png");
            check(c.find(LIVE) == null, "initial miss"); c.verify(PNG);
            String path = c.publish(PNG, LIVE); check(path.equals(disk(p,key(1),".png").toFile().getAbsolutePath()), "directory drift");
            new File(path).setLastModified(1000); check(c.find(LIVE).equals(path), "hit");
            check(new File(path).lastModified() > 1000, "LRU touch lost"); noParts(p);
        });
        test("corruption_deleted_before_fetch", () -> {
            Path p = parent("corrupt"); Rm64OnlineCoverCache c = cache(p, key(2), PNG, "image/png");
            byte[] corrupt = PNG.clone(); corrupt[20] ^= 1; Files.write(disk(p,key(2),".png"), corrupt);
            check(c.find(LIVE) == null && !Files.exists(disk(p,key(2),".png")), "corrupt hit admitted");
            Files.write(disk(p,key(2),".png"), new byte[1]); check(c.find(LIVE) == null, "length admitted");
        });
        test("integrity_and_image_type_checks", () -> {
            Path p=parent("formats"); byte[] bad=PNG.clone();bad[0]=0;
            fails("invalid_cover_integrity", () -> cache(p,key(3),bad,"image/png").verify(bad));
            fails("invalid_cover_integrity", () -> cache(p,key(4),PNG,"image/png").verify(bad));
            byte[] jpg={(byte)255,(byte)216,(byte)255,1,(byte)255,(byte)217};
            Rm64OnlineCoverCache j=cache(p,key(5),jpg,"image/jpeg");j.verify(jpg);check(j.publish(jpg,LIVE).endsWith(".jpg"),"jpeg suffix");
            byte[] webp={'R','I','F','F',8,0,0,0,'W','E','B','P','V','P','8',' '};
            Rm64OnlineCoverCache w=cache(p,key(6),webp,"image/webp");w.verify(webp);check(w.publish(webp,LIVE).endsWith(".webp"),"webp suffix");
        });
        test("bounded_read_short_long_and_cancel", () -> {
            check(Arrays.equals(PNG,Rm64OnlineCoverCache.read(new ByteArrayInputStream(PNG),PNG.length,LIVE)),"read bytes");
            fails("invalid_cover_length", () -> Rm64OnlineCoverCache.read(new ByteArrayInputStream(PNG),PNG.length+1,LIVE));
            fails("invalid_cover_length", () -> Rm64OnlineCoverCache.read(new ByteArrayInputStream(PNG),PNG.length-1,LIVE));
            cancelled(() -> Rm64OnlineCoverCache.read(new ByteArrayInputStream(PNG),PNG.length,() -> {throw new IOException("request_cancelled");}));
        });
        test("cancel_before_commit_cleans_temp", () -> {
            Path p=parent("cancel");Rm64OnlineCoverCache c=cache(p,key(7),PNG,"image/png");AtomicInteger n=new AtomicInteger();
            cancelled(() -> c.publish(PNG,() -> {if(n.incrementAndGet()==2)throw new IOException("request_cancelled");}));
            check(!Files.exists(disk(p,key(7),".png")),"cancel published");noParts(p);
        });
        test("post_rename_cancel_keeps_valid_cache_as_before", () -> {
            Path p=parent("late-cancel");Rm64OnlineCoverCache c=cache(p,key(8),PNG,"image/png");AtomicInteger n=new AtomicInteger();
            cancelled(() -> c.publish(PNG,() -> {if(n.incrementAndGet()==3)throw new IOException("request_cancelled");}));
            check(c.find(LIVE)!=null,"published cache unexpectedly rolled back");noParts(p);
        });
        test("same_key_publishers_share_global_disk_lock", () -> {
            Path p=parent("race");Rm64OnlineCoverCache a=cache(p,key(9),PNG,"image/png"),b=cache(p,key(9),PNG,"image/png");
            CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),secondReady=new CountDownLatch(1);
            AtomicReference<Throwable> failure=new AtomicReference<>();AtomicReference<String> first=new AtomicReference<>(),second=new AtomicReference<>();
            Thread t1=new Thread(() -> {try {AtomicInteger n=new AtomicInteger();first.set(a.publish(PNG,() -> {
                if(n.incrementAndGet()==2){entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException("timeout");}catch(InterruptedException e){throw new IOException(e);}}
            }));}catch(Throwable e){failure.set(e);}});
            Thread t2=new Thread(() -> {try {second.set(b.publish(PNG,() -> secondReady.countDown()));}catch(Throwable e){failure.set(e);}});
            t1.start();check(entered.await(5,TimeUnit.SECONDS),"first publisher did not lock");t2.start();
            check(secondReady.await(5,TimeUnit.SECONDS),"second publisher did not start");release.countDown();t1.join(6000);t2.join(6000);
            check(!t1.isAlive()&&!t2.isAlive()&&failure.get()==null,"publisher failure "+failure.get());
            check(first.get().equals(second.get()),"different winner path");check(Arrays.equals(Files.readAllBytes(java.nio.file.Paths.get(first.get())),PNG),"incomplete final");noParts(p);
        });
        test("count_lru_256_and_unrelated_files_untouched", () -> {
            Path p=parent("count");cache(p,key(1000),PNG,"image/png");
            for(int i=0;i<256;i++){Path f=disk(p,key(i),".png");Files.write(f,PNG);check(f.toFile().setLastModified(1000L+i*2000),"mtime");}
            cache(p,key(0),PNG,"image/png").find(LIVE);
            Path part=p.resolve("verified-covers-v1/.cover-active.part");Files.write(part,new byte[1]);
            Path unrelated=p.resolve("verified-covers-v1/keep.txt");Files.write(unrelated,new byte[1]);
            cache(p,key(1000),PNG,"image/png").publish(PNG,LIVE);
            check(Files.exists(disk(p,key(0),".png"))&&!Files.exists(disk(p,key(1),".png")),"not least recently used");
            check(p.resolve("verified-covers-v1").toFile().list((d,n)->n.endsWith(".png")).length==256,"count cap");
            check(Files.exists(part)&&Files.exists(unrelated),"unrelated files swept");
        });
        test("byte_lru_64_mib", () -> {
            Path p=parent("bytes");cache(p,key(1000),PNG,"image/png");
            for(int i=0;i<2;i++){File f=disk(p,key(i),".png").toFile();try(RandomAccessFile sparse=new RandomAccessFile(f,"rw")){sparse.setLength(32L*1024*1024);}check(f.setLastModified(1000+i*2000),"mtime");}
            cache(p,key(1000),PNG,"image/png").publish(PNG,LIVE);
            check(!Files.exists(disk(p,key(0),".png"))&&Files.exists(disk(p,key(1),".png")),"byte cap eviction");
        });
        test("scope_isolation_and_path_failures", () -> {
            Path a=parent("account-a"),b=parent("account-b");cache(a,key(10),PNG,"image/png").publish(PNG,LIVE);
            check(cache(b,key(10),PNG,"image/png").find(LIVE)==null,"scope leak");
            fails("invalid_cover_cache_path", () -> cache(a,"../escape",PNG,"image/png"));
            Path blocked=parent("blocked");Files.write(blocked.resolve("verified-covers-v1"),new byte[1]);
            fails("cover_cache_unavailable", () -> cache(blocked,key(1),PNG,"image/png"));
        });
        test("actual_http_cache_hit_and_unchanged_failures_without_network", () -> {
            String server="00000000-0000-0000-0000-000000000001",asset="00000000-0000-0000-0000-000000000002",origin="http://127.0.0.1:18762";
            Rm64OnlineHttp http=new Rm64OnlineHttp(origin);
            Set<String> empty=Collections.emptySet();
            Rm64OnlineHttp.Meta meta=(Rm64OnlineHttp.Meta)privateNew(Rm64OnlineHttp.Meta.class,server,true,true,empty,empty,null,false,0L,null);
            Field verified=Rm64OnlineHttp.class.getDeclaredField("verified");verified.setAccessible(true);verified.set(http,meta);
            Rm64OnlineHttp.CoverRef ref=(Rm64OnlineHttp.CoverRef)privateNew(Rm64OnlineHttp.CoverRef.class,server,origin,asset,sha(PNG),"image/png","/api/v1/assets/"+asset,(long)PNG.length);
            Path p=parent("http-hit");String expected=cache(p,ref.key,PNG,"image/png").publish(PNG,LIVE);
            String access=String.join("",Collections.nCopies(43,"a"));
            check(expected.equals(http.fetchCover(ref,access,meta,p.toFile(),new Rm64OnlineHttp.CoverTransfer())),"HTTP no longer hits existing cache");
            Rm64OnlineHttp.CoverTransfer cancelled=new Rm64OnlineHttp.CoverTransfer();cancelled.cancel();
            try{http.fetchCover(ref,access,meta,p.toFile(),cancelled);throw new AssertionError("cancel admitted");}
            catch(Rm64OnlineHttp.Failure failure){check(failure.status==0&&failure.code.equals("request_cancelled"),"cancel error changed");}
            Path blocked=parent("http-path-error");Files.write(blocked.resolve("verified-covers-v1"),new byte[1]);
            try{http.fetchCover(ref,access,meta,blocked.toFile(),new Rm64OnlineHttp.CoverTransfer());throw new AssertionError("path admitted");}
            catch(Rm64OnlineHttp.Failure failure){check(failure.status==0&&failure.code.equals("cover_cache_unavailable"),"disk error mapping changed");}
        });
        check(networkAttempts.get()==0,"HTTP entry attempted a connection");
        System.out.println("PASS_ONLINE_COVER_CACHE cases="+passed+" network=false sdkRuntimeStubsOnly=true");
    }
}
