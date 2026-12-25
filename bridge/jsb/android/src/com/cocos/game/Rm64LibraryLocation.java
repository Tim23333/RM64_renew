package com.cocos.game;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.util.Log;
import com.cocos.lib.GlobalObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** One runtime authority; no legacy selectors, discovery, copying or fallback. */
final class Rm64LibraryLocation {
    private static final String SHARED_DIRECTORY = "RM64";
    private static final String LOCAL_DIRECTORY = "local-v5";
    private static final String ONLINE_DIRECTORY = "online";

    private Rm64LibraryLocation() {}
    static File defaultRoot() {
        return new File(new File(Environment.getExternalStorageDirectory(), SHARED_DIRECTORY), LOCAL_DIRECTORY);
    }
    static boolean canAccessDefault(Context context) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return Build.VERSION.SDK_INT < 23 || context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED;
    }
    static File root() throws IOException { return resolve(GlobalObject.getActivity()); }

    static boolean initialized() throws IOException {
        return canAccessDefault(GlobalObject.getActivity()) && new File(root(), Rm64LibrarySchema.DATABASE).isFile();
    }

    static File media(File root, String relative) throws IOException {
        File file = new File(root, relative).getCanonicalFile();
        if (!relative.startsWith("res/") || !file.getPath().startsWith(new File(root, "res").getPath() + File.separator)) {
            throw new IOException("曲库媒体引用越界");
        }
        return file;
    }
    static File resolve(Context context) throws IOException {
        if (!canAccessDefault(context))
            throw new Rm64LibrarySchema.Failure("storage_permission_required", "请先授权访问 " + SHARED_DIRECTORY + "/" + LOCAL_DIRECTORY);
        File root = new File(sharedBase(), LOCAL_DIRECTORY);
        File db = new File(root, Rm64LibrarySchema.DATABASE);
        if (!root.getCanonicalFile().equals(root) || root.exists() && !root.isDirectory()
                || !db.getCanonicalFile().equals(db) || db.exists() && !db.isFile())
            throw new Rm64LibrarySchema.Failure("library_path_invalid", "RM64 v5 曲库目录或数据库路径无效");
        excludeFromMediaScan(root);
        excludeFromMediaScan(new File(root.getParentFile(), ONLINE_DIRECTORY));
        return root;
    }

    static File onlineRoot(Context context) throws IOException {
        File root = canAccessDefault(context) ? new File(sharedBase(), ONLINE_DIRECTORY) : privateOnlineRoot(context);
        if (!root.getCanonicalFile().equals(root) || root.exists() && !root.isDirectory())
            throw new IOException("在线曲库缓存目录无效");
        prepareMediaDirectory(root);
        return root;
    }

    static File coverCacheRoot(Context context) throws IOException {
        return new File(context.getCacheDir().getCanonicalFile(), "b09-covers");
    }

    static void initializeMediaMarkers(Context context) {
        if (canAccessDefault(context)) {
            try { excludeFromMediaScan(new File(sharedBase(), LOCAL_DIRECTORY)); }
            catch (IOException failure) { Log.w("RM64Library", "无法定位本机曲库媒体标记", failure); }
        }
        try { onlineRoot(context); }
        catch (IOException failure) { Log.w("RM64Library", "无法初始化在线曲库媒体标记", failure); }
        try { excludeFromMediaScan(privateOnlineRoot(context)); }
        catch (IOException failure) { Log.w("RM64Library", "无法定位应用内在线缓存媒体标记", failure); }
        try { prepareMediaDirectory(coverCacheRoot(context)); }
        catch (IOException failure) { Log.w("RM64Library", "无法初始化在线封面媒体标记", failure); }
    }

    static void prepareMediaDirectory(File root) throws IOException {
        if (!root.getCanonicalFile().equals(root.getAbsoluteFile())) {
            throw new IOException("媒体目录路径无效：" + root);
        }
        Files.createDirectories(root.toPath());
        excludeFromMediaScan(root);
    }

    static void excludeFromMediaScan(File root) {
        if (!root.isDirectory()) return;
        File marker = new File(root, ".nomedia");
        if (Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        try {
            if (!root.getCanonicalFile().equals(root.getAbsoluteFile())) {
                throw new IOException("媒体目录路径无效：" + root);
            }
            if (marker.createNewFile()) {
                Log.i("RM64Library", "媒体扫描标记已创建 " + root);
            } else if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("媒体标记路径被占用：" + marker);
            }
        } catch (IOException | SecurityException failure) {
            // This directory marker is independent from playable data and must not block library access.
            Log.w("RM64Library", "无法设置媒体扫描标记", failure);
        }
    }

    private static File privateOnlineRoot(Context context) throws IOException {
        return new File(new File(context.getFilesDir().getCanonicalFile(), SHARED_DIRECTORY), ONLINE_DIRECTORY);
    }
    private static File sharedBase() throws IOException {
        return new File(Environment.getExternalStorageDirectory().getCanonicalFile(), SHARED_DIRECTORY);
    }
}
