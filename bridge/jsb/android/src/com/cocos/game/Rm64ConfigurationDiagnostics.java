package com.cocos.game;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import com.cocos.lib.GlobalObject;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/** Application-process diagnostics for the configuration center. */
public final class Rm64ConfigurationDiagnostics {
    private static final int EXPORT_REQUEST = 0x524A;
    private static final int PREVIEW_LINES = 40;
    private static final int CLIPBOARD_BYTES = 384 * 1024;
    private static final String TAG = "RM64Diagnostics";
    private static final Object LOCK = new Object();
    private static Rm64ApplicationLog archive;
    private static volatile String captureError;
    // Copy, export and confirmed uploads share a single snapshot owner.
    private static boolean pending;
    private static Export pendingPicker;
    private static String message;
    private static String error;
    private static String uploadStatus;
    private static java.lang.ref.WeakReference<AlertDialog> prompt; // UI thread only

    private Rm64ConfigurationDiagnostics() {}

    /** Called once per app process, even when the configuration center has never been opened. */
    static void start(Context context) {
        synchronized (LOCK) {
            if (archive != null) return;
            archive = new Rm64ApplicationLog(new File(context.getNoBackupFilesDir(), "rm64-diagnostics"),
                    Rm64ApplicationLog.SEGMENT_BYTES);
            final long since = System.currentTimeMillis()
                    - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime());
            final Rm64ApplicationLog target = archive;
            new Thread(() -> collect(target, since), "rm64-diagnostics-logcat").start();
        }
    }

    private static void collect(Rm64ApplicationLog target, long since) {
        java.lang.Process reader = null;
        try {
            String startTime = String.format(Locale.ROOT, "%d.%03d", since / 1000, since % 1000);
            reader = new ProcessBuilder("/system/bin/logcat", "-B", "-b", "main", "-b", "system", "-b", "crash",
                    "-T", startTime, "*:V").start();
            Log.i(TAG, "application log capture started");
            try (InputStream input = reader.getInputStream()) {
                Rm64ApplicationLog.read(input, Process.myUid(), since, target::append);
            }
            captureError = "系统日志采集已结束";
        } catch (IOException | RuntimeException failure) {
            captureError = "无法持续记录本应用日志";
            Log.w(TAG, "capture stopped", failure);
        } finally {
            if (reader != null) reader.destroyForcibly();
            try { target.close(); }
            catch (IOException failure) { Log.w(TAG, "cannot close application log", failure); }
        }
    }

    public static JSONObject handle(String action, JSONObject args) throws Exception {
        Activity activity = GlobalObject.getActivity();
        if (activity == null || activity.isDestroyed() || activity.isFinishing()) {
            throw new IOException("应用页面暂不可用，请返回后重试");
        }
        start(activity);
        switch (action) {
            case "system.get":
                return get(activity);
            case "system.copy":
                return copy(activity);
            case "system.export":
                return export(activity);
            case "system.upload":
                return confirmUpload(activity);
            case "system.clear":
                synchronized (LOCK) {
                    requireIdle();
                    archive.clear(System.currentTimeMillis() + 1);
                    message = "已清理 RM64 本机日志";
                    error = null;
                    return receipt(message);
                }
            default:
                throw new IllegalArgumentException("不支持的诊断操作");
        }
    }

    private static JSONObject get(Activity activity) throws Exception {
        PackageInfo info;
        try {
            info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException failure) {
            throw new IOException("无法读取应用版本");
        }
        JSONObject state = new JSONObject()
                .put("version", info.versionName == null ? "" : info.versionName)
                .put("versionCode", info.versionCode)
                .put("android", "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
                .put("device", Build.MANUFACTURER + " " + Build.MODEL)
                .put("refreshRate", activity.getWindowManager().getDefaultDisplay().getRefreshRate())
                .put("targetFps", Rm64DisplayRate.targetFps());
        String readError = captureError;
        try {
            String preview = archive.recent(PREVIEW_LINES);
            long bytes = archive.bytes();
            int lines = preview.isEmpty() ? 0 : preview.split("\n", -1).length;
            state.put("log", preview).put("logLines", lines).put("archiveBytes", bytes);
            Log.i(TAG, "preview lines=" + lines + " archiveBytes=" + bytes);
        } catch (IOException failure) {
            state.put("log", "").put("logLines", 0).put("archiveBytes", 0);
            readError = "无法读取本机日志";
        }
        synchronized (LOCK) {
            state.put("pending", pending);
            if (uploadStatus != null) state.put("uploadStatus", uploadStatus);
            if (message != null) state.put("message", message);
            if (error != null || readError != null) {
                state.put("error", readError == null ? error
                        : error == null ? readError : error + "；" + readError);
            }
        }
        return state;
    }

    // The game bridge may only request the native prompt. No bridge method accepts consent.
    private static JSONObject confirmUpload(Activity activity) throws Exception {
        synchronized (LOCK) { requireIdle(); }
        long size = archive.bytes();
        if (size == 0) throw new IOException("当前没有可上传的日志");
        Rm64DiagnosticUpload target = Rm64Online.diagnosticTarget(activity);
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed() || GlobalObject.getActivity() != activity) return;
            AlertDialog existing = prompt == null ? null : prompt.get();
            if (existing != null && existing.isShowing() && existing.getOwnerActivity() == activity) return;
            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle("上传完整日志？")
                    .setMessage("接收服务器\n" + target.origin + "\n\n上传本应用当前留存的全部日志（约 "
                            + ((size + 1023) / 1024) + " KiB）及应用版本、包名和签名指纹。日志可能包含设备信息、歌曲名、文件路径和账号相关信息。"
                            + "\n\n仅本次上传，服务器默认保留 7 天。可先取消并导出日志查看。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("上传日志", (window, which) -> startUpload(activity, target))
                    .create();
            dialog.setOwnerActivity(activity);
            try {
                dialog.show();
                prompt = new java.lang.ref.WeakReference<>(dialog);
            } catch (android.view.WindowManager.BadTokenException lostWindow) {
                synchronized (LOCK) { uploadStatus = "页面已关闭，未上传日志"; }
                Rm64ConfigurationEvents.changed();
            }
        });
        return receipt("");
    }

    private static void startUpload(Activity activity, Rm64DiagnosticUpload target) {
        if (activity.isFinishing() || activity.isDestroyed() || GlobalObject.getActivity() != activity) return;
        File cache = activity.getCacheDir();
        synchronized (LOCK) {
            if (pending) return;
            pending = true;
            uploadStatus = "正在打包并上传日志…";
        }
        Rm64ConfigurationEvents.changed();
        new Thread(() -> {
            String status;
            try {
                status = target.send(archive, cache);
            } catch (Rm64DiagnosticUpload.Rejected rejected) {
                status = rejected.getMessage();
            } catch (IOException | RuntimeException failure) {
                // Transport errors may contain the host, body or private paths.
                status = "未能确认上传，请检查网络和存储空间。不会自动重试";
            }
            synchronized (LOCK) {
                uploadStatus = status;
                pending = false;
            }
            Rm64ConfigurationEvents.changed();
        }, "rm64-diagnostics-upload").start();
    }

    private static JSONObject copy(Activity activity) throws Exception {
        final String text;
        synchronized (archive) {
            long bytes = archive.bytes();
            if (bytes == 0) throw new IOException("当前没有可用的诊断日志");
            if (bytes > CLIPBOARD_BYTES) throw new IOException("日志较大，请使用导出全部日志");
            ByteArrayOutputStream output = new ByteArrayOutputStream((int) bytes);
            archive.writeTo(output);
            text = output.toString(StandardCharsets.UTF_8.name());
        }
        String waiting = "正在复制 RM64 日志";
        JSONObject receipt = receipt(waiting);
        begin(waiting, null);
        try {
            activity.runOnUiThread(() -> copyOnUi(activity, text));
        } catch (RuntimeException failure) {
            finish(null, "无法打开剪贴板，请返回应用后重试");
        }
        return receipt;
    }

    private static void copyOnUi(Activity activity, String text) {
        String failureMessage = "无法确认剪贴板内容，请返回应用后重试";
        try {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            ClipData clip = ClipData.newPlainText("RM64 诊断日志", text);
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
            ClipData readback = clipboard.getPrimaryClip();
            if (readback != null && readback.getItemCount() == 1
                    && text.contentEquals(readback.getItemAt(0).getText())) {
                failureMessage = null;
            }
        } catch (RuntimeException ignored) {
            // Clipboard access/readback depends on whether this app has focus.
        }
        finish(failureMessage == null ? "已复制 RM64 日志" : null, failureMessage);
    }

    private static JSONObject export(Activity activity) throws Exception {
        File snapshot = File.createTempFile("rm64-diagnostics-", ".txt", activity.getCacheDir());
        Export job = new Export(activity.getContentResolver(), snapshot);
        String waiting = "请选择诊断日志的保存位置";
        JSONObject receipt = receipt(waiting);
        try {
            try (OutputStream output = Files.newOutputStream(snapshot.toPath())) {
                archive.writeTo(output);
            }
            if (snapshot.length() == 0) throw new IOException("当前没有可用的诊断日志");
            begin(waiting, job);
        } catch (IOException | RuntimeException failure) {
            job.remove();
            throw failure;
        }
        try {
            activity.runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TITLE, "RM64-diagnostics.txt");
                try {
                    activity.startActivityForResult(intent, EXPORT_REQUEST);
                } catch (RuntimeException failure) {
                    job.remove();
                    finish(null, "无法打开系统文件选择器，请重试");
                }
            });
        } catch (RuntimeException failure) {
            job.remove();
            finish(null, "无法打开系统文件选择器，请重试");
        }
        return receipt;
    }

    public static boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != EXPORT_REQUEST) return false;
        Export job;
        synchronized (LOCK) {
            job = pendingPicker;
            if (job == null) return true;
            pendingPicker = null;
            message = "正在写入 RM64 日志";
        }
        if (resultCode != Activity.RESULT_OK) {
            job.remove();
            finish("已取消导出诊断日志", null);
        } else {
            Uri uri = data == null ? null : data.getData();
            if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
                job.remove();
                finish(null, "未取得有效保存位置，请重新选择");
            } else {
                // Activity results are delivered on the UI thread. A single pending export owns the writer.
                new Thread(() -> writeExport(job, uri), "rm64-diagnostics-export").start();
            }
        }
        return true;
    }

    private static void writeExport(Export job, Uri uri) {
        try (OutputStream output = job.resolver.openOutputStream(uri, "wt")) {
            if (output == null) throw new IOException();
            Files.copy(job.snapshot.toPath(), output);
        } catch (IOException | RuntimeException failure) {
            finish(null, "诊断日志写入失败，请检查保存位置后重试");
            return;
        } finally {
            job.remove();
        }
        finish("已导出全部留存日志", null);
    }

    private static void requireIdle() throws IOException {
        if (pending) throw new IOException("请等待当前诊断操作完成");
    }

    private static void begin(String waiting, Export job) throws IOException {
        synchronized (LOCK) {
            requireIdle();
            pending = true;
            pendingPicker = job;
            message = waiting;
            error = null;
        }
    }

    private static void finish(String completed, String failure) {
        synchronized (LOCK) {
            pending = false;
            pendingPicker = null;
            message = completed;
            error = failure;
        }
        Rm64ConfigurationEvents.changed();
    }

    private static JSONObject receipt(String message) throws Exception {
        return new JSONObject().put("message", message);
    }

    private static final class Export {
        final ContentResolver resolver;
        final File snapshot;

        Export(ContentResolver resolver, File snapshot) {
            this.resolver = resolver;
            this.snapshot = snapshot;
        }

        void remove() {
            try { Files.deleteIfExists(snapshot.toPath()); }
            catch (IOException failure) { Log.w(TAG, "cannot remove export snapshot", failure); }
        }
    }
}
