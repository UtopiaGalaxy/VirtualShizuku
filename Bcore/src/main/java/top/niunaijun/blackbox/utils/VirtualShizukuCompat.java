package top.niunaijun.blackbox.utils;

import android.content.pm.PackageManager;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Legacy (pre-v11) Shizuku clients ask for the Android permission
 * moe.shizuku.manager.permission.API_V23 through ContextCompat /
 * ActivityCompat instead of Shizuku.checkSelfPermission(). Both
 * PackageManager.checkPermission and ActivityManager.checkPermission
 * must answer from the same VirtualShizuku grant store.
 */
public final class VirtualShizukuCompat {
    public static final String PERMISSION_PREFIX = "moe.shizuku.manager.permission.";

    private VirtualShizukuCompat() {}

    public static boolean isShizukuPermission(String permission) {
        return permission != null && permission.startsWith(PERMISSION_PREFIX);
    }

    public static boolean isGranted(String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        try {
            java.io.File f = new java.io.File(BEnvironment.getSystemDir(),
                    "virtual_shizuku_permissions.properties");
            java.util.Properties props = new java.util.Properties();
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                props.load(in);
            }
            return Boolean.parseBoolean(props.getProperty(packageName, "false"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int checkPermission(String permission, String packageName) {
        if (!isShizukuPermission(permission)) {
            return PackageManager.PERMISSION_DENIED;
        }
        return isGranted(packageName)
                ? PackageManager.PERMISSION_GRANTED
                : PackageManager.PERMISSION_DENIED;
    }
}
