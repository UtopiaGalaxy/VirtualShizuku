package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.VirtualDeviceState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Container-backed virtual package manager shared by pm, cmd package and
 * future Binder wrappers. Command handlers only format results and parse
 * options; state and mutations live here.
 */
public final class VirtualPackageService {
    public static final String ANDROID_PACKAGE = "android";
    public static final String ANDROID_APK = "/system/framework/framework-res.apk";

    public static final class Entry {
        public final String packageName;
        public final boolean system;
        public final String apkPath;
        public final boolean enabled;
        public final boolean hidden;

        Entry(String packageName, boolean system, String apkPath,
              boolean enabled, boolean hidden) {
            this.packageName = packageName;
            this.system = system;
            this.apkPath = apkPath;
            this.enabled = enabled;
            this.hidden = hidden;
        }
    }

    private final VirtualContainer container;
    private final VirtualDeviceState state;
    private final Set<String> disabled = new HashSet<>();
    private final Set<String> hidden = new HashSet<>();

    public VirtualPackageService(VirtualContainer container, VirtualDeviceState state) {
        this.container = container;
        this.state = state;
    }

    public List<Entry> packages(String requestingPackage) {
        List<String> names = new ArrayList<>(container.listVirtualPackages(requestingPackage));
        boolean hasAndroid = false;
        for (String name : names) if (ANDROID_PACKAGE.equals(name)) hasAndroid = true;
        if (!hasAndroid) names.add(ANDROID_PACKAGE);
        Collections.sort(names);
        List<Entry> entries = new ArrayList<>();
        for (String name : names) {
            boolean system = ANDROID_PACKAGE.equals(name);
            entries.add(new Entry(name, system, apkPath(requestingPackage, name),
                    !disabled.contains(name), hidden.contains(name)));
        }
        return entries;
    }

    public Entry entry(String requestingPackage, String targetPackage) {
        if (targetPackage == null) return null;
        for (Entry entry : packages(requestingPackage)) {
            if (entry.packageName.equals(targetPackage)) return entry;
        }
        return null;
    }

    public boolean contains(String requestingPackage, String targetPackage) {
        return entry(requestingPackage, targetPackage) != null;
    }

    public String apkPath(String requestingPackage, String targetPackage) {
        if (ANDROID_PACKAGE.equals(targetPackage)) return ANDROID_APK;
        String path = container.getPackageApkPath(requestingPackage, targetPackage);
        return path != null ? path : "/data/app/" + targetPackage + "/base.apk";
    }

    public boolean install(String requestingPackage, String apkPath) {
        if (apkPath == null) return false;
        return container.installPackage(requestingPackage,
                container.resolveShellPath(requestingPackage, apkPath));
    }

    public boolean uninstall(String requestingPackage, String targetPackage) {
        return container.uninstallPackage(requestingPackage, targetPackage);
    }

    public boolean setEnabled(String requestingPackage, String targetPackage, boolean enabled) {
        if (!container.setPackageFrozen(requestingPackage, targetPackage, !enabled)) return false;
        if (enabled) disabled.remove(targetPackage); else disabled.add(targetPackage);
        return true;
    }

    public boolean isEnabled(String targetPackage) {
        return !disabled.contains(targetPackage);
    }

    public boolean setHidden(String requestingPackage, String targetPackage, boolean hide) {
        if (!container.setPackageHidden(requestingPackage, targetPackage, hide)) return false;
        if (hide) hidden.add(targetPackage); else hidden.remove(targetPackage);
        return true;
    }

    public boolean clearData(String requestingPackage, String targetPackage) {
        return container.clearPackageData(requestingPackage, targetPackage);
    }

    public boolean grantPermission(String requestingPackage, String targetPackage,
                                   String permission, boolean granted) {
        return container.grantPermission(requestingPackage, targetPackage, permission, granted);
    }

    public List<String> features() {
        return new ArrayList<>(state.features());
    }

    public boolean hasFeature(String name) {
        return state.hasFeature(name);
    }
}
