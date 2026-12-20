package top.niunaijun.blackbox.utils;

import android.content.pm.PackageManager;
import android.content.pm.PackageInfo;

import top.niunaijun.blackbox.BlackBoxCore;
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

    /**
     * Tri-state lookup: TRUE means an explicit grant exists, FALSE means an
     * explicit revoke exists, and null means the permission was never set.
     * Proxies use this to distinguish an explicit revoke from the absence of
     * a grant, so compatibility auto-grants cannot override pm revoke.
     */
    public static synchronized Boolean getExplicitState(String packageName, String permission) {
        if (packageName == null || permission == null) return null;
        String value = load().getProperty(key(packageName, permission));
        return value == null ? null : Boolean.parseBoolean(value);
    }

    public static boolean isExplicitlyDenied(String packageName, String permission) {
        return Boolean.FALSE.equals(getExplicitState(packageName, permission));
    }

    /** Drop all grants for an uninstalled package. */
    public static synchronized void removePackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        java.util.Properties props = load();
        String prefix = packageName + "|";
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        for (String name : props.stringPropertyNames()) {
            if (name.startsWith(prefix)) names.add(name);
        }
        if (names.isEmpty()) return;
        for (String name : names) props.remove(name);
        save(props);
    }

    public static int checkPermission(String packageName, String permission) {
        return isGranted(packageName, permission)
                ? PackageManager.PERMISSION_GRANTED
                : PackageManager.PERMISSION_DENIED;
    }

    /**
     * Whether the package requests a permission in its own namespace
     * (for example {@code <package>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION}).
     * Such a permission is declared and signature-protected by the package
     * itself, so a virtual app is entitled to it even though the host uid
     * does not own that signature permission.
     */
    public static boolean isOwnRequestedPermission(String packageName, String permission) {
        if (packageName == null || packageName.isEmpty()
                || permission == null || !permission.startsWith(packageName + ".")) {
            return false;
        }
        try {
            PackageInfo info = BlackBoxCore.getBPackageManager().getPackageInfo(
                    packageName, PackageManager.GET_PERMISSIONS, BlackBoxCore.getUserId());
            if (info != null && info.requestedPermissions != null) {
                for (String requested : info.requestedPermissions) {
                    if (permission.equals(requested)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
