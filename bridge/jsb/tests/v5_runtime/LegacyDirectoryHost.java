package com.cocos.game;

import android.app.Activity;
import android.os.Environment;
import com.cocos.lib.GlobalObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class LegacyDirectoryHost {
    private static String mode;
    private static final class Folder implements Rm64LegacyLibraryDirectory.Source {
        private final Path path;
        Folder(Path path) { this.path = path; }
        public Folder child(String name, boolean fresh) {
            Path child = path.resolve(name);
            return Files.exists(child) ? new Folder(child) : null;
        }
        public boolean directory() { return Files.isDirectory(path); }
        public long size() throws IOException {
            if ("unknown".equals(mode)) return -1;
            String name = path.getFileName().toString();
            if ("db-full".equals(mode) && name.endsWith(".sqlite")) return Long.MAX_VALUE;
            if ("media-full".equals(mode) && name.endsWith(".mp3")) return Long.MAX_VALUE / 2;
            return Files.size(path);
        }
        public InputStream open() throws IOException { return Files.newInputStream(path); }
    }

    public static void main(String[] args) throws Exception {
        mode = args[4];
        Activity activity = new Activity();
        GlobalObject.activity = activity;
        activity.assets.root = Paths.get(args[0]).toFile();
        Path source = Paths.get(args[1]), cache = Paths.get(args[2]), target = Paths.get(args[3]);
        if ("picker".equals(args[4])) {
            Environment.allowed = true;
            Environment.external = source.toFile();
            Rm64LibraryImport.pickDirectory();
            if (!android.content.Intent.ACTION_OPEN_DOCUMENT_TREE.equals(activity.lastIntent.action)
                    || !Rm64LibraryImport.busy()) throw new AssertionError("directory picker");
            int tree = activity.lastRequest;
            Rm64LibraryImport.onActivityResult(tree, 0, null);
            if (!"cancelled".equals(Rm64LibraryImport.status().trim())) throw new AssertionError("cancelled");
            Rm64LibraryImport.pick();
            if (!android.content.Intent.ACTION_OPEN_DOCUMENT.equals(activity.lastIntent.action)
                    || tree == activity.lastRequest) throw new AssertionError("existing ZIP picker");
            Rm64LibraryImport.onActivityResult(activity.lastRequest, 0, null);
            System.out.println("PASS_PICKERS");
            return;
        }
        try {
            String summary = Rm64LegacyLibraryDirectory.importDirectory(new Folder(source), cache, target, phase -> {
                if ("halt".equals(mode) && phase.equals("正在核对源库并发布 v5")) Runtime.getRuntime().halt(0);
                if ("change".equals(args[4]) && phase.equals("正在核对源库并发布 v5")) {
                    try {
                        Files.write(source.resolve(Rm64LibrarySchema.DATABASE), new byte[]{1}, java.nio.file.StandardOpenOption.APPEND);
                    } catch (IOException error) {
                        throw new java.io.UncheckedIOException(error);
                    }
                }
            });
            if (!"success".equals(mode) && !"unknown".equals(mode)) throw new AssertionError("unexpected publication");
            System.out.println("PASS_DIRECTORY " + summary);
        } catch (IOException error) {
            if (!"failure".equals(mode) && !"change".equals(mode) && !mode.endsWith("-full")) throw error;
            System.out.println("PASS_REJECTED " + error.getMessage());
        }
    }
}
