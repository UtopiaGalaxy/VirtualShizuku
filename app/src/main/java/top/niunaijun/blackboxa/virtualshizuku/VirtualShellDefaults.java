package top.niunaijun.blackboxa.virtualshizuku;

import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Build;
import android.util.DisplayMetrics;

import dev.injectadb.virtualshizuku.VirtualShell;

/** Seeds the Virtual Shell with the host device's expected system values. */
final class VirtualShellDefaults {
    private VirtualShellDefaults() {}

    static void seed(VirtualShell shell, Context context) {
        if (shell == null) return;
        try {
            shell.setProperty("ro.build.version.sdk", String.valueOf(Build.VERSION.SDK_INT));
            shell.setProperty("ro.build.version.release", Build.VERSION.RELEASE);
            shell.setProperty("ro.product.model", Build.MODEL);
            shell.setProperty("ro.product.manufacturer", Build.MANUFACTURER);
            shell.setProperty("ro.product.brand", Build.BRAND);
            shell.setProperty("ro.product.device", Build.DEVICE);
        } catch (Throwable ignored) {
        }
        try {
            if (context != null) {
                BatteryManager bm = (BatteryManager) context.getSystemService(
                        Context.BATTERY_SERVICE);
                if (bm != null) {
                    int level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    if (level >= 0 && level <= 100) shell.setBatteryLevel(level);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (context != null) {
                DisplayMetrics dm = context.getResources().getDisplayMetrics();
                if (dm != null) {
                    shell.setDisplaySize(dm.widthPixels, dm.heightPixels);
                    shell.setDisplayDensity(dm.densityDpi);
                }
                PackageManager pm = context.getPackageManager();
                if (pm != null) {
                    java.util.List<String> features = new java.util.ArrayList<>();
                    FeatureInfo[] infos = pm.getSystemAvailableFeatures();
                    if (infos != null) {
                        for (FeatureInfo info : infos) {
                            if (info != null && info.name != null && !info.name.isEmpty()) {
                                features.add(info.name);
                            }
                        }
                    }
                    shell.setFeatures(features);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
