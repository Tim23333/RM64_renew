package android.content;
import java.io.*;
import android.net.Uri;
import android.database.Cursor;
public class ContentResolver {
    public InputStream openInputStream(Uri uri) throws IOException { return new FileInputStream(uri.path); }
    public Cursor query(Uri uri, String[] fields, String where, String[] args, String order) {
        throw new UnsupportedOperationException("Use the host directory fixture");
    }
}
