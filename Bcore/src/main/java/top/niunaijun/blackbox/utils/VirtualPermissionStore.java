package top.niunaijun.blackbox.utils;

import android.content.pm.PackageManager;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Persistent Android-permission grants made through VirtualShell
 * ("pm grant"/"pm revoke"). The container has no real shell uid, so it
 * cannot call the host PackageManager; proxy checks consult this store.
 */
public final class VirtualPermissionStore {
    private static final String FILE_NAME = "virtual_permissions.properties";

    private VirtualPermissionStore() {}

    private static synchronized java.util.Properties load() {
        java.util.Properties props = new java.util.Properties();
        try {
            java.io.File f = new java.io.File(BEnvironment.getSystemDir(), FILE_NAME);
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                props.load(in);
            }
        } catch (Throwable ignored) {
        }
        return props;
    }

    private static synchronized void save(java.util.Properties props) {
        try {
            java.io.File dir = BEnvironment.getSystemDir();
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, FILE_NAME);
            java.io.File tmp = new java.io.File(dir, FILE_NAME + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                props.store(out, "VirtualShizuku/container permission grants");
            }
            if (!tmp.renameTo(f)) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    props.store(out, "VirtualShizuku/container permission grants");
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String key(String packageName, String permission) {
        return packageName + "|" + permission;
    }

    public static synchronized boolean setGranted(String packageName, String permission,
                                                  boolean granted) {
        if (packageName == null || packageName.isEmpty()
                || permission == null || permission.isEmpty()) return false;
        java.util.Properties props = load();
        props.setProperty(key(packageName, permission), Boolean.toString(granted));
        save(props);
        return true;
    }

    public static synchronized boolean isGranted(String packageName, String permission) {
        if (packageName == null || permission == null) return false;
        return Boolean.parseBoolean(load().getProperty(key(packageName, permission), "false"));
    }

    public static int checkPermission(String packageName, String permission) {
        return isGranted(packageName, permission)
                ? PackageManager.PERMISSION_GRANTED
                : PackageManager.PERMISSION_DENIED;
    }
}
