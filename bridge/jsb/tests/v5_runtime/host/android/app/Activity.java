package android.app;
import android.content.*;
public class Activity extends Context {
    public static final int RESULT_OK = -1;
    public Intent lastIntent;
    public int lastRequest;
    public void runOnUiThread(Runnable task) { task.run(); }
    public void startActivityForResult(Intent intent, int request) { lastIntent = intent; lastRequest = request; }
    public void startActivity(Intent intent) {}
    public void requestPermissions(String[] permissions, int request) {}
    public String getPackageName() { return "host.rm64"; }
}
