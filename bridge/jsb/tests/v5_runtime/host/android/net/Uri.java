package android.net;

public class Uri {
    public String path;
    public static Uri fromParts(String scheme, String part, String fragment) { return new Uri(); }
    public static Uri fromFile(java.io.File file) {
        Uri uri = new Uri();
        uri.path = file.getAbsolutePath();
        return uri;
    }
}
