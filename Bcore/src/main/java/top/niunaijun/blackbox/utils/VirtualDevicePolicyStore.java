package top.niunaijun.blackbox.utils;

import android.content.ComponentName;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Container-local DevicePolicyManager state for {@code dpm set-device-owner}
 * / {@code set-profile-owner} / {@code set-active-admin} commands. This only
 * affects virtual apps' view of the policy manager; it never changes the
 * host device's real device owner or admin state.
 */
public final class VirtualDevicePolicyStore {
    private static final String FILE_NAME = "virtual_device_policy.properties";
    private static final String DEVICE_OWNER = "device_owner";
    private static final String PROFILE_OWNER = "profile_owner";
    private static final String ADMIN_PREFIX = "admin.";

    private VirtualDevicePolicyStore() {}

    private static synchronized Properties load() {
        Properties p = new Properties();
        try {
            java.io.File f = new java.io.File(BEnvironment.getSystemDir(), FILE_NAME);
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                p.load(in);
            }
        } catch (Throwable ignored) {
        }
        return p;
    }

    private static synchronized void save(Properties p) {
        try {
            java.io.File dir = BEnvironment.getSystemDir();
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, FILE_NAME);
            java.io.File tmp = new java.io.File(dir, FILE_NAME + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                p.store(out, "Virtual DevicePolicyManager state");
            }
            if (!tmp.renameTo(f)) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    p.store(out, "Virtual DevicePolicyManager state");
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String packageOf(String component) {
        if (component == null) return null;
        int slash = component.indexOf('/');
        return slash > 0 ? component.substring(0, slash) : component;
    }

    private static String canonical(String component) {
        if (component == null) return null;
        ComponentName c = ComponentName.unflattenFromString(component);
        return c != null ? c.flattenToString() : component;
    }

    public static ComponentName toComponentName(String component) {
        if (component == null || component.isEmpty()) return null;
        return ComponentName.unflattenFromString(component);
    }

    public static synchronized boolean setDeviceOwner(String component) {
        Properties p = load();
        if (component == null || component.isEmpty()) {
            p.remove(DEVICE_OWNER);
        } else {
            String key = canonical(component);
            p.setProperty(DEVICE_OWNER, key);
            p.setProperty(ADMIN_PREFIX + key, "true");
        }
        save(p);
        return true;
    }

    public static synchronized boolean setProfileOwner(String component) {
        Properties p = load();
        if (component == null || component.isEmpty()) {
            p.remove(PROFILE_OWNER);
        } else {
            String key = canonical(component);
            p.setProperty(PROFILE_OWNER, key);
            p.setProperty(ADMIN_PREFIX + key, "true");
        }
        save(p);
        return true;
    }

    public static synchronized boolean setAdminActive(String component, boolean active) {
        if (component == null || component.isEmpty()) return false;
        String key = canonical(component);
        Properties p = load();
        if (active) p.setProperty(ADMIN_PREFIX + key, "true");
        else p.remove(ADMIN_PREFIX + key);
        save(p);
        return true;
    }

    public static synchronized boolean isAdminActive(String component) {
        if (component == null || component.isEmpty()) return false;
        String key = canonical(component);
        return "true".equals(load().getProperty(ADMIN_PREFIX + key, "false"));
    }

    public static synchronized String getDeviceOwnerComponent() {
        return load().getProperty(DEVICE_OWNER);
    }

    public static synchronized String getProfileOwnerComponent() {
        return load().getProperty(PROFILE_OWNER);
    }

    public static synchronized boolean isDeviceOwnerPackage(String packageName) {
        return packageName != null && packageName.equals(packageOf(getDeviceOwnerComponent()));
    }

    public static synchronized boolean isProfileOwnerPackage(String packageName) {
        return packageName != null && packageName.equals(packageOf(getProfileOwnerComponent()));
    }

    public static synchronized List<String> getActiveAdmins() {
        List<String> out = new ArrayList<>();
        Properties p = load();
        for (String key : p.stringPropertyNames()) {
            if (key.startsWith(ADMIN_PREFIX) && "true".equals(p.getProperty(key))) {
                out.add(key.substring(ADMIN_PREFIX.length()));
            }
        }
        return out;
    }
}
