package android.content;

import android.content.res.AssetManager;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

public class Context {
    public static final int MODE_PRIVATE = 0;
    public static boolean failNextCommit;
    public File files;
    private final AssetManager assets = new AssetManager();

    public Context getApplicationContext() { return this; }
    public File getFilesDir() { return files; }
    public File getCacheDir() { return new File(files, "cache"); }
    public AssetManager getAssets() { return assets; }
    public int checkSelfPermission(String permission) { return android.os.Environment.allowed ? 0 : -1; }

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return new FilePreferences(new File(files, name + ".properties"));
    }

    private static final class FilePreferences implements SharedPreferences {
        private final File file;
        private final Properties values = new Properties();

        FilePreferences(File file) {
            this.file = file;
            if (file.isFile()) {
                try (InputStream input = Files.newInputStream(file.toPath())) { values.load(input); }
                catch (IOException error) { throw new AssertionError(error); }
            }
        }

        public String getString(String key, String fallback) { return values.getProperty(key, fallback); }
        public boolean contains(String key) { return values.containsKey(key); }
        public Map<String, ?> getAll() {
            Map<String, String> result = new LinkedHashMap<>();
            for (String key : values.stringPropertyNames()) result.put(key, values.getProperty(key));
            return result;
        }

        public Editor edit() {
            return new Editor() {
                private final Map<String, String> updates = new LinkedHashMap<>();
                public Editor putString(String key, String value) { updates.put(key, value); return this; }
                public Editor remove(String key) { return putString(key, null); }
                public boolean commit() {
                    for (Map.Entry<String, String> update : updates.entrySet()) {
                        if (update.getValue() == null) values.remove(update.getKey());
                        else values.setProperty(update.getKey(), update.getValue());
                    }
                    if (failNextCommit) { failNextCommit = false; return false; }
                    try (OutputStream output = Files.newOutputStream(file.toPath())) {
                        values.store(output, null);
                        return true;
                    } catch (IOException error) {
                        throw new AssertionError(error);
                    }
                }
            };
        }
    }
}
