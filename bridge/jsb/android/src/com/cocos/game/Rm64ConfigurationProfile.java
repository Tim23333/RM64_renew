package com.cocos.game;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Toast;
import com.cocos.lib.GlobalObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** C60–63. The v5 shared row owns profile data; app-private PNGs are display projections. */
public final class Rm64ConfigurationProfile {
    private static final String TAG = "RM64ConfigurationProfile";
    private static final String DEFAULT_NAME = "玩家";
    private static final int REQUEST_CODE = 0x5249;
    private static final int AVATAR_EDGE = 64;
    private static final int MAX_AVATAR_BYTES = 512 * 1024;
    private static final int MAX_SOURCE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_PREVIEW_EDGE = 2048;
    private static final ExecutorService CROP_WORKER = Executors.newSingleThreadExecutor(
        job -> new Thread(job, "rm64-image-crop"));

    private static volatile Pick activePick;

    private static final class Ui {
        static final Handler MAIN = new Handler(Looper.getMainLooper());
    }

    private Rm64ConfigurationProfile() {}

    public static synchronized JSONObject handle(String action, JSONObject args) throws Exception {
        Activity activity = GlobalObject.getActivity();
        if (activity == null) throw new IOException("玩家资料界面尚未就绪");
        Context context = activity.getApplicationContext();
        try {
            switch (action) {
                case "profile.preview":
                    // The lobby works before storage consent or the first library import.
                    try {
                        return new JSONObject().put("profile", read(context).json);
                    } catch (Rm64LibrarySchema.Failure failure) {
                        if ("storage_permission_required".equals(failure.code)
                                || "library_not_initialized".equals(failure.code)) return new JSONObject();
                        throw failure;
                    }
                case "profile.get":
                    return read(context).json;
                case "profile.name":
                    Object name = args.opt("nickname");
                    if (!(name instanceof String)) throw new IllegalArgumentException("请输入玩家名称");
                    return update(context, "nickname", normalizeName((String) name), null);
                case "profile.resetName":
                    return update(context, "nickname", DEFAULT_NAME, null);
                case "profile.resetAvatar":
                    JSONObject reset = update(context, "avatar", null, null);
                    if (activePick != null) activePick.discard = true;
                    return reset;
                case "profile.pick":
                    if (activePick != null) throw new IOException("请先完成当前头像选择");
                    Profile profile = read(context);
                    Pick pick = new Pick(profile.libraryId, profile.profileId);
                    activePick = pick;
                    Ui.MAIN.post(() -> launchPicker(activity, pick));
                    return profile.json;
                default:
                    throw new IllegalArgumentException("不支持的玩家资料操作");
            }
        } catch (SQLiteException error) {
            throw new IOException("无法读写 v5 玩家资料，请检查曲库是否可用", error);
        }
    }

    static String normalizeName(String value) {
        String nickname = value.trim();
        if (nickname.isEmpty()) throw new IllegalArgumentException("名称不能为空");
        for (int i = 0; i < nickname.length(); i++) {
            char c = nickname.charAt(i);
            if (Character.isISOControl(c)) throw new IllegalArgumentException("名称不能包含控制字符");
            if (Character.isSurrogate(c)) throw new IllegalArgumentException("名称暂不支持表情等扩展字符");
        }
        if (nickname.getBytes(StandardCharsets.UTF_8).length > 36)
            throw new IllegalArgumentException("名称最多占用 36 个 UTF-8 字节（中文通常每字 3 字节）");
        return nickname;
    }

    private static final class Profile {
        final JSONObject json;
        final String libraryId;
        final String profileId;
        final File avatar;

        Profile(JSONObject json, String libraryId, String profileId, File avatar) {
            this.json = json;
            this.libraryId = libraryId;
            this.profileId = profileId;
            this.avatar = avatar;
        }
    }

    private static final class Pick {
        final String libraryId;
        final String profileId;
        boolean awaitingResult = true;
        boolean discard;

        Pick(String libraryId, String profileId) {
            this.libraryId = libraryId;
            this.profileId = profileId;
        }
    }

    private static Profile read(Context context) throws Exception {
        Profile profile;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)) {
            profile = snapshot(context, db);
        }
        pruneProjection(context, profile.avatar);
        return profile;
    }

    // Only the fixed column names at the call sites are accepted, never input from the bridge.
    private static JSONObject update(Context context, String column, Object value, Pick owner) throws Exception {
        Profile saved;
        try (SQLiteDatabase db = Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
            db.beginTransaction();
            try {
                if (owner != null) {
                    if (!owner.libraryId.equals(Rm64LibrarySchema.libraryId(db)))
                        throw new IOException("曲库已更换，请重新选择头像");
                    try (Cursor row = db.rawQuery("SELECT profile_uuid FROM profiles WHERE profile_id='shared'", null)) {
                        if (!row.moveToFirst() || !owner.profileId.equals(row.getString(0)))
                            throw new IOException("玩家资料已更换，请重新选择头像");
                    }
                }
                db.execSQL("UPDATE profiles SET " + column + "=?, revision=revision+1"
                    + " WHERE profile_id='shared' AND " + column + " IS NOT ?", new Object[]{value, value});
                saved = snapshot(context, db);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        pruneProjection(context, saved.avatar);
        return saved.json;
    }

    private static Profile snapshot(Context context, SQLiteDatabase db) throws Exception {
        String sql = "SELECT profile_uuid,nickname,revision,length(avatar),"
            + "CASE WHEN length(avatar) BETWEEN 24 AND " + MAX_AVATAR_BYTES + " THEN avatar END,library_id "
            + "FROM profiles CROSS JOIN metadata WHERE profile_id='shared' AND metadata.id=1";
        try (Cursor row = db.rawQuery(sql, null)) {
            if (!row.moveToFirst()) throw new IOException("v5 曲库缺少玩家资料");
            String nickname = row.getString(1);
            JSONObject json = new JSONObject().put("nickname", nickname.isEmpty() ? DEFAULT_NAME : nickname)
                .put("revision", row.getLong(2));
            File avatar = null;
            if (!row.isNull(3)) {
                if (row.isNull(4)) throw new IOException("已保存的头像大小无效，可以恢复默认头像");
                avatar = projectAvatar(context, row.getBlob(4));
                json.put("avatarPath", avatar.getAbsolutePath());
            }
            return new Profile(json, row.getString(5), row.getString(0), avatar);
        }
    }

    private static File projectionDirectory(Context context) {
        return new File(context.getCacheDir(), "rm64-profile");
    }

    private static File projectAvatar(Context context, byte[] png) throws IOException {
        BitmapFactory.Options info = new BitmapFactory.Options();
        info.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(png, 0, png.length, info);
        if (!"image/png".equals(info.outMimeType) || info.outWidth < 1 || info.outHeight < 1
                || info.outWidth > MAX_PREVIEW_EDGE || info.outHeight > MAX_PREVIEW_EDGE)
            throw new IOException("已保存的头像格式无效，可以恢复默认头像");

        File directory = projectionDirectory(context);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法准备头像显示缓存");
        File file = new File(directory, "avatar-" + Rm64LocalRun.sha256(png) + ".png");
        if (file.length() == png.length && Arrays.equals(png, Files.readAllBytes(file.toPath()))) return file;
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream output = atomic.startWrite();
        try {
            output.write(png);
            atomic.finishWrite(output);
        } catch (IOException error) {
            atomic.failWrite(output);
            throw new IOException("无法写入头像显示缓存", error);
        }
        // AtomicFile can report a failed rename only to the Android log.
        if (file.length() != png.length || !Arrays.equals(png, Files.readAllBytes(file.toPath())))
            throw new IOException("无法发布头像显示缓存");
        return file;
    }

    private static void pruneProjection(Context context, File current) {
        File[] old = projectionDirectory(context).listFiles();
        if (old == null) return;
        for (File file : old) {
            if (!file.equals(current) && file.getName().matches("avatar-[0-9a-f]{64}\\.png(?:\\.(?:new|bak))?")
                    && !file.delete())
                Log.w(TAG, "Could not remove old avatar projection");
        }
    }

    private static void launchPicker(Activity activity, Pick pick) {
        try {
            if (!canShow(activity)) throw new IOException("玩家资料界面已关闭，请重试");
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivityForResult(intent, REQUEST_CODE);
        } catch (Exception error) {
            CROP_WORKER.execute(() -> finishPick(activity, pick, new IOException("无法打开系统照片选择器", error)));
        }
    }

    /** Forward from the owning Activity. Returns true for the reserved request code. */
    public static boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_CODE) return false;
        Activity activity = GlobalObject.getActivity();
        Pick pick = activePick;
        CROP_WORKER.execute(() -> acceptPickerResult(activity, pick, resultCode, data));
        return true;
    }

    private static void acceptPickerResult(Activity activity, Pick pick, int resultCode, Intent data) {
        synchronized (Rm64ConfigurationProfile.class) {
            if (activePick != pick) return;
            if (pick != null) {
                if (!pick.awaitingResult) return;
                pick.awaitingResult = false;
            }
        }
        if (pick == null || activity == null || resultCode != Activity.RESULT_OK) {
            finishPick(activity, pick, null);
        } else if (data == null || data.getData() == null) {
            finishPick(activity, pick, new IOException("系统照片选择器未返回图片"));
        } else {
            Context context = activity.getApplicationContext();
            showImageCrop(activity, data.getData(), AVATAR_EDGE, AVATAR_EDGE, "裁切玩家头像", (png, error) -> {
                Exception failure = error;
                if (png != null) {
                    try {
                        synchronized (Rm64ConfigurationProfile.class) {
                            if (activePick == pick && !pick.discard) update(context, "avatar", png, pick);
                        }
                    } catch (SQLiteException invalid) {
                        failure = new IOException("无法保存 v5 玩家头像，请检查曲库是否可用", invalid);
                    } catch (Exception invalid) {
                        failure = invalid;
                    }
                }
                finishPick(activity, pick, failure);
            });
        }
    }

    private static void finishPick(Activity activity, Pick pick, Exception error) {
        synchronized (Rm64ConfigurationProfile.class) {
            if (activePick != pick) return;
            activePick = null;
        }
        if (error != null) {
            Log.w(TAG, "Avatar selection failed", error);
            if (activity != null) Ui.MAIN.post(() -> {
                if (canShow(activity)) Toast.makeText(activity, "头像处理失败：" + error.getMessage(),
                    Toast.LENGTH_LONG).show();
            });
        }
        // Always delivered through the UI looper, including picker and crop cancellation.
        Ui.MAIN.post(Rm64ConfigurationEvents::changed);
    }

    private static boolean canShow(Activity activity) {
        return !activity.isFinishing() && !activity.isDestroyed();
    }

    public interface CropCallback {
        /** Called on the crop worker. Cancellation is (null, null). PNG belongs to the caller. */
        void complete(byte[] png, Exception error);
    }

    /** Opens a fixed-aspect crop editor for a picker URI. The caller owns selection and persistence. */
    public static void showImageCrop(Activity activity, Uri uri, int width, int height, String title,
                                     CropCallback callback) {
        Context context = activity.getApplicationContext();
        CROP_WORKER.execute(() -> {
            Bitmap bitmap;
            try {
                if (width < 1 || height < 1 || width > MAX_PREVIEW_EDGE || height > MAX_PREVIEW_EDGE)
                    throw new IOException("裁切输出尺寸无效");
                bitmap = decode(context, uri);
            } catch (Exception error) {
                callback.complete(null, new IOException("无法读取所选图片：" + error.getMessage(), error));
                return;
            }
            Ui.MAIN.post(() -> {
                if (!canShow(activity)) {
                    CROP_WORKER.execute(() -> callback.complete(null, null));
                    return;
                }
                try {
                    showCropDialog(activity, bitmap, width, height, title, callback);
                } catch (RuntimeException error) {
                    CROP_WORKER.execute(() -> callback.complete(null, new IOException("无法打开图片裁切界面", error)));
                }
            });
        });
    }

    private static Bitmap decode(Context context, Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme())) throw new IOException("请选择系统提供的图片文件");
        File source = new File(context.getCacheDir(), "rm64-crop-input.tmp");
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream target = new FileOutputStream(source)) {
                if (input == null) throw new IOException("无法打开图片");
                byte[] buffer = new byte[16384];
                int total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_SOURCE_BYTES) throw new IOException("所选图片不能超过 32 MiB");
                    target.write(buffer, 0, count);
                }
            }

            BitmapFactory.Options info = new BitmapFactory.Options();
            info.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(source.getPath(), info);
            int edge = Math.max(info.outWidth, info.outHeight);
            if (info.outWidth < 1 || info.outHeight < 1 || edge > 32768)
                throw new IOException("图片格式或尺寸不受支持");
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 1;
            while ((edge + options.inSampleSize - 1) / options.inSampleSize > MAX_PREVIEW_EDGE)
                options.inSampleSize *= 2;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bitmap = BitmapFactory.decodeFile(source.getPath(), options);
            if (bitmap == null) throw new IOException("图片无法解码");

            int orientation = ExifInterface.ORIENTATION_NORMAL;
            try {
                orientation = new ExifInterface(source.getPath()).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } catch (IOException unsupportedMetadata) {
                // BitmapFactory accepts formats with no readable EXIF container.
                Log.d(TAG, "Image has no readable EXIF orientation");
            }
            Matrix matrix = new Matrix();
            switch (orientation) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
                case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
                case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(270); matrix.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(270); break;
                default: return bitmap;
            }
            Bitmap upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            if (upright != bitmap) bitmap.recycle();
            return upright;
        } finally {
            if (source.exists() && !source.delete()) Log.w(TAG, "Could not delete temporary crop input");
        }
    }

    private static void showCropDialog(Activity activity, Bitmap bitmap, int width, int height, String title,
                                       CropCallback callback) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 14);
        body.setPadding(pad, 0, pad, 0);
        CropView view = new CropView(activity, bitmap, width / (float) height);
        int screenHeight = activity.getResources().getConfiguration().screenHeightDp;
        int previewHeight = Math.max(96, Math.min(420, screenHeight - 190));
        body.addView(view, new LinearLayout.LayoutParams(-1, dp(activity, previewHeight)));

        SeekBar zoom = new SeekBar(activity);
        zoom.setMax(100);
        zoom.setContentDescription("裁切缩放");
        zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                view.zoomTo(1 + 7 * progress / 100f);
            }
        });
        body.addView(zoom, new LinearLayout.LayoutParams(-1, -2));

        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title).setView(body)
            .setNegativeButton("取消", null).setPositiveButton("保存裁切", null).create();
        AtomicBoolean completed = new AtomicBoolean();
        Runnable cancel = () -> {
            if (completed.compareAndSet(false, true))
                CROP_WORKER.execute(() -> callback.complete(null, null));
        };
        dialog.setOnDismissListener(ignored -> cancel.run());
        body.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View attached) {}
            @Override public void onViewDetachedFromWindow(View detached) { cancel.run(); }
        });
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            if (!view.ready() || !completed.compareAndSet(false, true)) return;
            RectF source = view.sourceRect();
            dialog.dismiss();
            CROP_WORKER.execute(() -> {
                byte[] png;
                try {
                    png = encodeCrop(bitmap, source, width, height);
                } catch (Exception error) {
                    callback.complete(null, new IOException("无法保存裁切图片", error));
                    return;
                }
                callback.complete(png, null);
            });
        }));
        try {
            dialog.show();
        } catch (RuntimeException error) {
            if (completed.compareAndSet(false, true)) throw error;
        }
    }

    private static byte[] encodeCrop(Bitmap bitmap, RectF source, int width, int height) throws IOException {
        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(output);
            canvas.scale(width / source.width(), height / source.height());
            canvas.translate(-source.left, -source.top);
            canvas.drawBitmap(bitmap, null, new RectF(0, 0, bitmap.getWidth(), bitmap.getHeight()),
                new Paint(Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            if (!output.compress(Bitmap.CompressFormat.PNG, 100, png)) throw new IOException("PNG 编码失败");
            return png.toByteArray();
        } finally {
            output.recycle();
        }
    }

    private static int dp(Context context, int n) {
        return Math.round(n * context.getResources().getDisplayMetrics().density);
    }

    static float cropPosition(float proposed, float start, float end, float imageSize) {
        return Math.min(start, Math.max(end - imageSize, proposed));
    }

    private static final class CropView extends View {
        private final Bitmap bitmap;
        private final float aspect;
        private final RectF frame = new RectF();
        private final RectF image = new RectF();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float x, y, scale, minimum, zoom = 1, lastX, lastY;
        private int pointer = MotionEvent.INVALID_POINTER_ID;

        CropView(Context context, Bitmap bitmap, float aspect) {
            super(context);
            this.bitmap = bitmap;
            this.aspect = aspect;
            setBackgroundColor(0xff101827);
            setContentDescription("拖动图片调整裁切位置");
            guide.setStrokeWidth(dp(context, 2));
        }

        @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
            int margin = dp(getContext(), 8);
            float availableWidth = Math.max(1, w - margin * 2);
            float availableHeight = Math.max(1, h - margin * 2);
            float width = Math.min(availableWidth, availableHeight * aspect);
            float height = width / aspect;
            frame.set((w - width) / 2, (h - height) / 2, (w + width) / 2, (h + height) / 2);
            minimum = Math.max(width / bitmap.getWidth(), height / bitmap.getHeight());
            scale = minimum * zoom;
            x = frame.centerX() - bitmap.getWidth() * scale / 2;
            y = frame.centerY() - bitmap.getHeight() * scale / 2;
            clamp();
        }

        boolean ready() { return scale > 0; }

        void zoomTo(float next) {
            zoom = next;
            if (!ready()) return;
            float factor = minimum * zoom / scale;
            x = frame.centerX() + (x - frame.centerX()) * factor;
            y = frame.centerY() + (y - frame.centerY()) * factor;
            scale = minimum * zoom;
            clamp();
            invalidate();
        }

        private void clamp() {
            x = cropPosition(x, frame.left, frame.right, bitmap.getWidth() * scale);
            y = cropPosition(y, frame.top, frame.bottom, bitmap.getHeight() * scale);
        }

        RectF sourceRect() {
            return new RectF((frame.left - x) / scale, (frame.top - y) / scale,
                (frame.right - x) / scale, (frame.bottom - y) / scale);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            image.set(x, y, x + bitmap.getWidth() * scale, y + bitmap.getHeight() * scale);
            canvas.drawBitmap(bitmap, null, image, paint);
            canvas.save();
            canvas.clipOutRect(frame);
            canvas.drawColor(0x99000000);
            canvas.restore();
            guide.setColor(0xff90c7ff);
            guide.setStyle(Paint.Style.STROKE);
            canvas.drawRect(frame, guide);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pointer = event.getPointerId(0);
                lastX = event.getX();
                lastY = event.getY();
            } else if (action == MotionEvent.ACTION_MOVE) {
                int index = event.findPointerIndex(pointer);
                if (index >= 0 && ready()) {
                    float nextX = event.getX(index);
                    float nextY = event.getY(index);
                    x += nextX - lastX;
                    y += nextY - lastY;
                    lastX = nextX;
                    lastY = nextY;
                    clamp();
                    invalidate();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer) {
                pointer = MotionEvent.INVALID_POINTER_ID;
            }
            return true;
        }
    }
}
