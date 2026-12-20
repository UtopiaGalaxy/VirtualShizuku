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
    // Fallback state for containers that only implement the legacy
    // list/mutation contract. Modern containers expose packageState() and are
    // always the source of truth.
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
            VirtualContainer.PackageState packageState =
                    system ? null : container.packageState(requestingPackage, name);
            boolean enabled;
            boolean isHidden;
            if (packageState != null) {
                enabled = packageState.enabled;
                isHidden = packageState.hidden;
            } else {
                enabled = !disabled.contains(name);
                isHidden = hidden.contains(name);
            }
            entries.add(new Entry(name, system, apkPath(requestingPackage, name),
                    enabled, isHidden));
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

    /** Whether the package is installed, even if hidden from normal listings. */
    public boolean isInstalled(String requestingPackage, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) return false;
        if (ANDROID_PACKAGE.equals(targetPackage)) return true;
        return container.isPackageInstalled(requestingPackage, targetPackage);
    }

    public String apkPath(String requestingPackage, String targetPackage) {
        if (ANDROID_PACKAGE.equals(targetPackage)) return ANDROID_APK;
        String path = container.getPackageApkPath(requestingPackage, targetPackage);
        return path != null ? path : "/data/app/" + targetPackage + "/base.apk";
    }

    public List<String> apkPaths(String requestingPackage, String targetPackage) {
        if (ANDROID_PACKAGE.equals(targetPackage)) {
            return Collections.singletonList(ANDROID_APK);
        }
        List<String> paths = container.getPackageApkPaths(requestingPackage, targetPackage);
        if (paths != null && !paths.isEmpty()) return paths;
        return Collections.singletonList("/data/app/" + targetPackage + "/base.apk");
    }

    public boolean install(String requestingPackage, String apkPath) {
        if (apkPath == null) return false;
        return container.installPackage(requestingPackage,
                container.resolveShellPath(requestingPackage, apkPath));
    }

    /** Direct install used by pm install; routes through sessions when available. */
    public VirtualContainer.InstallSessionResult install(String requestingPackage, String apkPath,
                                                        boolean replace, boolean downgrade,
                                                        boolean grantAll, int userId) {
        if (apkPath == null || apkPath.isEmpty()) {
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INVALID_APK", "missing apk path");
        }
        if (!container.supportsInstallSessions()) {
            return install(requestingPackage, apkPath)
                    ? VirtualContainer.InstallSessionResult.success(null)
                    : VirtualContainer.InstallSessionResult.failure(
                            "INSTALL_FAILED_INTERNAL_ERROR", "container install failed");
        }
        int sessionId = createInstallSession(requestingPackage, null,
                replace, downgrade, grantAll, userId);
        if (sessionId < 0) {
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INTERNAL_ERROR", "could not create install session");
        }
        boolean written = writeInstallSession(requestingPackage, sessionId, "base.apk", apkPath);
        if (!written) {
            abandonInstallSession(requestingPackage, sessionId);
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INVALID_APK", "could not read apk");
        }
        return commitInstallSession(requestingPackage, sessionId);
    }

    /** Direct install from a streamed APK (pm install -S / 'pm install -'). */
    public VirtualContainer.InstallSessionResult installStreaming(
            String requestingPackage, byte[] apkData, boolean replace,
            boolean downgrade, boolean grantAll, int userId) {
        if (apkData == null || apkData.length == 0) {
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INVALID_APK", "missing apk data");
        }
        if (!container.supportsInstallSessions()) {
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INTERNAL_ERROR",
                    "container does not support streamed installs");
        }
        int sessionId = createInstallSession(requestingPackage, null,
                replace, downgrade, grantAll, userId);
        if (sessionId < 0) {
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INTERNAL_ERROR", "could not create install session");
        }
        if (!writeInstallSession(requestingPackage, sessionId, "base.apk", apkData)) {
            abandonInstallSession(requestingPackage, sessionId);
            return VirtualContainer.InstallSessionResult.failure(
                    "INSTALL_FAILED_INVALID_APK", "could not stage apk data");
        }
        return commitInstallSession(requestingPackage, sessionId);
    }

    public boolean uninstall(String requestingPackage, String targetPackage) {
        return container.uninstallPackage(requestingPackage, targetPackage);
    }

    public boolean uninstall(String requestingPackage, String targetPackage, boolean keepData) {
        return container.uninstallPackage(requestingPackage, targetPackage, keepData);
    }

    public boolean setEnabled(String requestingPackage, String targetPackage, boolean enabled) {
        if (targetPackage == null || ANDROID_PACKAGE.equals(targetPackage)
                || !isInstalled(requestingPackage, targetPackage)) return false;
        if (!container.setPackageFrozen(requestingPackage, targetPackage, !enabled)) return false;
        if (enabled) disabled.remove(targetPackage); else disabled.add(targetPackage);
        return true;
    }

    public boolean isEnabled(String targetPackage) {
        return isEnabled(null, targetPackage);
    }

    public boolean isEnabled(String requestingPackage, String targetPackage) {
        VirtualContainer.PackageState packageState =
                container.packageState(requestingPackage, targetPackage);
        if (packageState != null) return packageState.enabled;
        return !disabled.contains(targetPackage);
    }

    /**
     * Virtual packages whose container uid matches {@code uid}. Used by
     * uid-based Binder operations (AppOps setUidMode, ActivityManager killUid).
     * Returns an empty list when the container cannot report package uids.
     */
    public List<String> packagesForUid(String requestingPackage, int uid) {
        if (uid < 0) return Collections.emptyList();
        List<String> installed = container.listVirtualPackages(requestingPackage);
        if (installed == null || installed.isEmpty()) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for (String name : installed) {
            if (name == null || ANDROID_PACKAGE.equals(name)) continue;
            if (container.getPackageUid(requestingPackage, name) == uid) {
                result.add(name);
            }
        }
        Collections.sort(result);
        return result;
    }

    public boolean setHidden(String requestingPackage, String targetPackage, boolean hide) {
        if (targetPackage == null || ANDROID_PACKAGE.equals(targetPackage)
                || !isInstalled(requestingPackage, targetPackage)) return false;
        if (!container.setPackageHidden(requestingPackage, targetPackage, hide)) return false;
        if (hide) hidden.add(targetPackage); else hidden.remove(targetPackage);
        return true;
    }

    public boolean isHidden(String requestingPackage, String targetPackage) {
        VirtualContainer.PackageState packageState =
                container.packageState(requestingPackage, targetPackage);
        if (packageState != null) return packageState.hidden;
        return hidden.contains(targetPackage);
    }

    public boolean clearData(String requestingPackage, String targetPackage) {
        return container.clearPackageData(requestingPackage, targetPackage);
    }

    public boolean grantPermission(String requestingPackage, String targetPackage,
                                   String permission, boolean granted) {
        return container.grantPermission(requestingPackage, targetPackage, permission, granted);
    }

    public boolean hasRequestedPermission(String requestingPackage, String targetPackage,
                                          String permission) {
        if (permission == null || permission.isEmpty()) return false;
        List<String> requested = container.requestedPermissions(requestingPackage, targetPackage);
        // Legacy containers cannot report the manifest permission list; let
        // their grantPermission() implementation decide.
        return requested == null || requested.contains(permission);
    }

    public boolean supportsInstallSessions() {
        return container.supportsInstallSessions();
    }

    public int createInstallSession(String requestingPackage, String packageName,
                                    boolean replace, boolean downgrade,
                                    boolean grantAll, int userId) {
        return container.createInstallSession(requestingPackage, packageName,
                replace, downgrade, grantAll, userId);
    }

    public boolean writeInstallSession(String requestingPackage, int sessionId,
                                       String splitName, String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) return false;
        return container.writeInstallSession(requestingPackage, sessionId, splitName,
                container.resolveShellPath(requestingPackage, apkPath));
    }

    public boolean writeInstallSession(String requestingPackage, int sessionId,
                                       String splitName, byte[] apkData) {
        if (apkData == null) return false;
        return container.writeInstallSession(requestingPackage, sessionId, splitName, apkData);
    }

    public VirtualContainer.InstallSessionResult commitInstallSession(String requestingPackage,
                                                                       int sessionId) {
        return container.commitInstallSession(requestingPackage, sessionId);
    }

    public boolean abandonInstallSession(String requestingPackage, int sessionId) {
        return container.abandonInstallSession(requestingPackage, sessionId);
    }

    public List<String> features() {
        return new ArrayList<>(state.features());
    }

    public boolean hasFeature(String name) {
        return state.hasFeature(name);
    }
}
