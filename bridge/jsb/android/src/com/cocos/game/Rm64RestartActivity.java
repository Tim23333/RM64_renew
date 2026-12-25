package com.cocos.game;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.TextView;
import java.util.List;

/** Foreground helper in its own process, registered as a private Activity. */
public final class Rm64RestartActivity extends Activity {
    private static final String EXTRA_PID = "com.rmengine64.rm64.RESTART_PID";

    static Intent intent(Context context) {
        return new Intent(context, Rm64RestartActivity.class).putExtra(EXTRA_PID, Process.myPid());
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setText("正在重启 RM64");
        setContentView(status);
        int pid = getIntent().getIntExtra(EXTRA_PID, 0);
        new Thread(() -> {
            if (pid <= 0 || pid == Process.myPid() || !ownsMain(pid)) {
                runOnUiThread(() -> status.setText("无法确认 RM64 主进程，按返回键继续"));
                return;
            }
            Process.killProcess(pid);
            long deadline = SystemClock.uptimeMillis() + 3000;
            while (ownsMain(pid) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(40);
            runOnUiThread(() -> {
                if (ownsMain(pid)) {
                    status.setText("RM64 尚未退出，按返回键继续");
                    return;
                }
                try {
                    Intent main = getPackageManager().getLaunchIntentForPackage(getPackageName());
                    if (main == null) throw new IllegalStateException("missing launcher");
                    startActivity(main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    finish();
                } catch (RuntimeException error) {
                    status.setText("无法重新打开 RM64，请从桌面启动");
                }
            });
        }, "rm64-cold-restart").start();
    }

    private boolean ownsMain(int pid) {
        ActivityManager manager = getSystemService(ActivityManager.class);
        List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
        if (processes == null) return false;
        for (ActivityManager.RunningAppProcessInfo process : processes) {
            if (process.pid == pid && process.uid == Process.myUid() && getPackageName().equals(process.processName))
                return true;
        }
        return false;
    }
}
