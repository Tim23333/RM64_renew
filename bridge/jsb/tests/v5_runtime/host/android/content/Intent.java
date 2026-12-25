package android.content;
import android.net.Uri;
public class Intent {
    public static final String ACTION_OPEN_DOCUMENT = "open", ACTION_OPEN_DOCUMENT_TREE = "tree", CATEGORY_OPENABLE = "openable";
    public static final int FLAG_GRANT_READ_URI_PERMISSION = 1;
    public final String action;
    public Intent(String action) { this.action = action; }
    public Intent(String action, Uri uri) { this(action); }
    public Intent addCategory(String value) { return this; }
    public Intent setType(String value) { return this; }
    public Intent addFlags(int flags) { return this; }
    public Intent putExtra(String key, Uri value) { return this; }
    public Uri getData() { return null; }
}
