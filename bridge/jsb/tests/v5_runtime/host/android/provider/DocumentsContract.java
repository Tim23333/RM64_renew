package android.provider;
import android.net.Uri;
public final class DocumentsContract {
    public static final String EXTRA_INITIAL_URI = "initial";
    public static String getTreeDocumentId(Uri tree) { return tree.path; }
    public static Uri buildDocumentUri(String authority, String id) { return buildDocumentUriUsingTree(null, id); }
    public static Uri buildChildDocumentsUriUsingTree(Uri tree, String id) { return buildDocumentUriUsingTree(tree, id); }
    public static Uri buildDocumentUriUsingTree(Uri tree, String id) { Uri uri = new Uri(); uri.path = id; return uri; }
    public static final class Document {
        public static final String COLUMN_DOCUMENT_ID = "id", COLUMN_DISPLAY_NAME = "name", COLUMN_MIME_TYPE = "mime", MIME_TYPE_DIR = "dir", COLUMN_SIZE = "size";
    }
}
