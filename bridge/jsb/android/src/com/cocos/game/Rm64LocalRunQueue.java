package com.cocos.game;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Durable LRQ1 spool for local v5 scores. */
final class Rm64LocalRunQueue {
    interface Delivery { boolean commit(Rm64LocalRun record) throws IOException; }
    static final class Pending {
        final File root;
        final Rm64LocalRun record;
        Pending(File root, Rm64LocalRun record) { this.root = root; this.record = record; }
    }
    final File directory, root;
    final String libraryId;

    Rm64LocalRunQueue(File directory, File root, String libraryId) throws IOException {
        this.directory = directory; this.root = root.getCanonicalFile(); this.libraryId = libraryId;
    }

    synchronized void enqueue(Rm64LocalRun record) throws IOException {
        if (!libraryId.equals(record.libraryId)) throw new IOException("待保存成绩曲库身份不匹配");
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) throw new IOException("无法建立本机待保存目录");
        File file = file(record.id); byte[] bytes = journal(record);
        if (file.exists()) {
            if (!Arrays.equals(read(file), bytes)) throw new IOException("同一单局的待保存成绩冲突");
            return;
        }
        File part = new File(directory, record.id + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) { out.write(bytes); out.getFD().sync(); }
        if (!part.renameTo(file)) throw new IOException("无法发布本机待保存成绩");
    }

    synchronized boolean deliver(Rm64LocalRun record, Delivery delivery) throws IOException {
        File file = file(record.id);
        if (!libraryId.equals(record.libraryId) || !Arrays.equals(read(file), journal(record))) throw new IOException("待保存记录与冻结成绩不匹配");
        boolean saved = delivery.commit(record);
        if (!file.delete()) throw new IOException("本机成绩已处理，队列清理需重试");
        return saved;
    }

    byte[] journal(Rm64LocalRun record) throws IOException {
        byte[] body = record.payload(); ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x4c525131); out.writeInt(1); // LRQ1, envelope version 1
            out.writeUTF(root.getPath()); out.writeUTF(record.libraryId);
            out.writeInt(body.length); out.write(body); out.writeLong(Rm64LocalRun.crc(bytes.toByteArray(), bytes.size()));
        }
        if (bytes.size() > Rm64LocalRun.MAX_BYTES) throw new IOException("本机待保存记录超过长度限制");
        return bytes.toByteArray();
    }

    static Pending decode(byte[] bytes) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 0x4c525131 || in.readInt() != 1) throw new IOException("未知的本机待保存格式");
            String path = in.readUTF(), library = in.readUTF();
            File root = new File(path).getCanonicalFile();
            if (!root.getPath().equals(path)) throw new IOException("待保存目标根目录不是冻结的规范路径");
            int length = in.readInt();
            if (length <= 8 || in.available() - 8 != length) throw new IOException("本机待保存长度无效");
            byte[] body = new byte[length]; in.readFully(body);
            if (in.readLong() != Rm64LocalRun.crc(bytes, bytes.length - 8)) throw new IOException("本机待保存校验失败");
            return new Pending(root, Rm64LocalRun.readPayload(library, body));
        }
    }

    static File[] files(File directory) throws IOException {
        if (!directory.exists()) return new File[0];
        File[] files = directory.listFiles((p, name) -> name.matches("[0-9a-f]{32}\\.run"));
        if (files == null) throw new IOException("无法读取本机待保存目录");
        Arrays.sort(files); return files;
    }
    static byte[] read(File file) throws IOException {
        long length = file.length();
        if (length <= 0 || length > Rm64LocalRun.MAX_BYTES) throw new IOException("本机待保存文件长度无效");
        byte[] bytes = new byte[(int) length];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(bytes); if (in.read() != -1) throw new IOException("待保存文件读取期间已变化");
        }
        return bytes;
    }
    private File file(String id) { return new File(directory, id + ".run"); }
}
