package com.cocos.game;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local-only durable owner. Call on an IO executor, independently of the upload outbox. */
final class Rm64LocalRunOwner {
    static final String DIRECTORY = "rm64-local-runs-v1";
    private static final AtomicBoolean RECOVERING = new AtomicBoolean();
    // A result stays here only while its private journal cannot be created.
    private static final Map<String, Rm64LocalRunQueue.Pending> UNPUBLISHED = new LinkedHashMap<>();
    static final class Target {
        final File root;
        final String libraryId;
        private Target(File root, String libraryId) { this.root = root; this.libraryId = libraryId; }
    }

    private Rm64LocalRunOwner() {}

    static Target freeze(File root, String expectedLibraryId) throws IOException {
        File canonical = root.getCanonicalFile();
        try (SQLiteDatabase db = open(canonical, false)) {
            String id = Rm64LocalRunSql.libraryId(db);
            if (!id.equals(expectedLibraryId)) throw new IOException("开局曲库身份不匹配");
            return new Target(canonical, id);
        } catch (RuntimeException error) { throw new IOException("无法冻结本机成绩库", error); }
    }

    /** Queue publication must succeed before DB delivery. pending means durable, not saved. */
    static synchronized String save(Context context, Target target, Rm64LocalRun record) throws IOException {
        if (!target.libraryId.equals(record.libraryId)) throw new IOException("成绩曲库身份不匹配");
        Rm64LocalRunQueue.Pending waiting = UNPUBLISHED.get(record.id);
        if (waiting != null && (!waiting.root.equals(target.root) || !waiting.record.libraryId.equals(record.libraryId)
                || !Arrays.equals(waiting.record.payload(), record.payload()))) {
            throw new IOException("同一本机单局的未发布成绩冲突");
        }
        final Rm64LocalRunQueue queue;
        try {
            queue = queue(context, target);
            queue.enqueue(record);
        } catch (IOException | RuntimeException failure) {
            if (waiting == null) UNPUBLISHED.put(record.id, new Rm64LocalRunQueue.Pending(target.root, record));
            throw failure;
        }
        UNPUBLISHED.remove(record.id);
        try {
            return queue.deliver(record, r -> commit(target.root, r)) ? "saved" : "deleted";
        } catch (IOException | RuntimeException failure) {
            Log.e("RM64LocalRun", "Local result queued run=" + record.id, failure);
            return "pending";
        }
    }

    static synchronized boolean canRestart() { return UNPUBLISHED.isEmpty(); }

    static void recoverAsync(Context context) {
        Context app = context.getApplicationContext();
        if (!RECOVERING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try { recover(app); }
            catch (IOException error) { Log.e("RM64LocalRun", "Local result recovery remains pending", error); }
            finally { RECOVERING.set(false); }
        }, "rm64-local-run-recovery").start();
    }

    static synchronized void recover(Context context) throws IOException {
        File directory = new File(context.getNoBackupFilesDir(), DIRECTORY);
        File[] partitions = directory.exists() ? directory.listFiles((parent, name) -> name.matches("[0-9a-f]{64}")) : new File[0];
        if (partitions == null) throw new IOException("无法扫描本机成绩队列");
        IOException failed = new IOException("本机成绩仍需恢复");
        for (File partition : partitions) {
            for (File file : Rm64LocalRunQueue.files(partition)) {
                try {
                    Rm64LocalRunQueue.Pending pending = Rm64LocalRunQueue.decode(Rm64LocalRunQueue.read(file));
                    Target target = new Target(pending.root, pending.record.libraryId);
                    Rm64LocalRunQueue queue = queue(context, target);
                    if (!partition.equals(queue.directory) || !file.getName().equals(pending.record.id + ".run")) {
                        throw new IOException("本机待保存文件与目标分区不匹配");
                    }
                    // Verify the original queue partition above, then deliver only to the current v5 library.
                    // The transaction checks its library ID even when the shared storage path was relocated.
                    queue.deliver(pending.record, r -> commit(Rm64LibraryLocation.root(), r));
                } catch (IOException | RuntimeException error) {
                    failed.addSuppressed(error);
                }
            }
        }
        for (Rm64LocalRunQueue.Pending pending : new ArrayList<>(UNPUBLISHED.values())) {
            try {
                save(context, new Target(pending.root, pending.record.libraryId), pending.record);
            } catch (IOException | RuntimeException error) {
                failed.addSuppressed(error);
            }
        }
        if (failed.getSuppressed().length != 0) throw failed;
    }

    static Rm64LocalRunQueue queue(Context context, Target target) throws IOException {
        String partition = Rm64LocalRun.identityHash(target.root.getPath() + "\n" + target.libraryId);
        return new Rm64LocalRunQueue(new File(new File(context.getNoBackupFilesDir(), DIRECTORY), partition),
            target.root, target.libraryId);
    }

    private static boolean commit(File root, Rm64LocalRun record) throws IOException {
        try (SQLiteDatabase db = open(root, true)) { return Rm64LocalRunSql.commit(db, record); }
    }

    private static SQLiteDatabase open(File root, boolean write) throws IOException {
        if (!root.equals(Rm64LibraryLocation.root())) throw new IOException("冻结的曲库根目录已改变");
        return Rm64LibrarySchema.open(root, write);
    }
}
