package top.niunaijun.blackboxa.virtualshizuku;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Restarts the persistent VirtualShizuku foreground service after a reboot
 * or an app update. The host main process starts {@code :black} through its
 * normal Application startup path.
 */
public final class VirtualShizukuBootReceiver extends BroadcastReceiver {
    private static final String TAG = "VirtualShizukuBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (action == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        Log.i(TAG, "restarting VirtualShizuku service after " + action);
        VirtualShizukuProcessService.start(context);
    }
}
