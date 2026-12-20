package dev.injectadb.api;

import java.util.List;

/**
 * The slice of the container core (PixelBox/PixelBlackBox) that InjectADB
 * depends on. Implemented by the integration build; InjectADB itself never
 * modifies the container project.
 */
public interface VirtualContainer {

    /**
     * One consistent snapshot of the selected foreground debug agent.
     * Callers that need the package and PID together must use this rather
     * than calling {@link #topPackage()} and {@link #foregroundPid()}
     * separately, which can observe two different agents while focus moves.
     */
    final class ForegroundInfo {
        public final String packageName;
        public final int pid;
        public final boolean active;
        public final long updatedAt;

        public ForegroundInfo(String packageName, int pid, boolean active, long updatedAt) {
            this.packageName = packageName;
            this.pid = pid;
            this.active = active;
            this.updatedAt = updatedAt;
        }
    }

    /** Read-only package state exposed to shell and Binder command handlers. */
    final class PackageState {
        public final boolean installed;
        public final boolean enabled;
        public final boolean hidden;

        public PackageState(boolean installed, boolean enabled, boolean hidden) {
            this.installed = installed;
            this.enabled = enabled;
            this.hidden = hidden;
        }
    }

    /** Result of committing a staged install session. */
    final class InstallSessionResult {
        public final boolean success;
        public final String packageName;
        public final String errorCode;
        public final String message;

        private InstallSessionResult(boolean success, String packageName,
                                     String errorCode, String message) {
            this.success = success;
            this.packageName = packageName;
            this.errorCode = errorCode;
            this.message = message;
        }

        public static InstallSessionResult success(String packageName) {
            return new InstallSessionResult(true, packageName, null, null);
        }

        public static InstallSessionResult failure(String errorCode, String message) {
            String code = errorCode == null || errorCode.isEmpty()
                    ? "INSTALL_FAILED_INTERNAL_ERROR" : errorCode;
            return new InstallSessionResult(false, null, code, message);
        }
    }

    List<String> listVirtualPackages(String requestingPackage);

    boolean installPackage(String requestingPackage, String apkPath);

    boolean setPackageFrozen(String requestingPackage, String targetPackage, boolean frozen);

    boolean forceStop(String requestingPackage, String targetPackage);

    boolean startActivity(String requestingPackage, String targetPackage, String activityClass);

    /** Start with string extras (used by {@code am start --es ...}). */
    default boolean startActivity(String requestingPackage, String targetPackage,
                                  String activityClass,
                                  java.util.Map<String, String> extras) {
        return startActivity(requestingPackage, targetPackage, activityClass);
    }

    /** Package name of the foreground virtual app, or null if none. */
    String topPackage();

    /** PID of the foreground virtual app debug agent, or -1 if unknown. */
    default int foregroundPid() { return -1; }

    /**
     * Atomic view of the selected foreground agent. Implementations backed by
     * the debug-agent registry should return package, PID, active state and
     * update timestamp from the same entry. {@code null} means no agent.
     */
    default ForegroundInfo foregroundInfo() {
        String pkg = topPackage();
        if (pkg == null) return null;
        int pid = foregroundPid();
        return new ForegroundInfo(pkg, pid, pid > 0, 0L);
    }

    /** Virtual running processes as "pid uid processName package" lines. */
    default java.util.List<String> runningProcesses() { return java.util.Collections.emptyList(); }

    /** Virtual running services as "package/class pid processName" lines. */
    default java.util.List<String> runningServices() { return java.util.Collections.emptyList(); }

    /** Map a shell-visible path to the real container-private path. */
    String resolveShellPath(String requestingPackage, String shellPath);

    /**
     * Real APK path of an installed virtual package, for {@code pm path}.
     * Return null when unavailable instead of inventing a path.
     */
    default String getPackageApkPath(String requestingPackage, String targetPackage) {
        return null;
    }

    /**
     * All APK paths (base first, then split APKs) for pm path. The default
     * preserves legacy single-APK containers.
     */
    default java.util.List<String> getPackageApkPaths(String requestingPackage,
                                                      String targetPackage) {
        String base = getPackageApkPath(requestingPackage, targetPackage);
        if (base == null) return java.util.Collections.emptyList();
        java.util.List<String> paths = new java.util.ArrayList<>();
        paths.add(base);
        return paths;
    }

    // --- Extended surface (steps 5-9). Default: unsupported. ---

    default boolean uninstallPackage(String requestingPackage, String targetPackage) { return false; }

    /**
     * Uninstall a package. When {@code keepData} is true the app's private and
     * external data directories must survive so a later reinstall can read
     * them back.
     */
    default boolean uninstallPackage(String requestingPackage, String targetPackage,
                                     boolean keepData) {
        return !keepData && uninstallPackage(requestingPackage, targetPackage);
    }

    default boolean grantPermission(String requestingPackage, String targetPackage,
                                    String permission, boolean granted) { return false; }

    default boolean setAppOp(String requestingPackage, String targetPackage,
                             String op, String mode) { return false; }

    default String getAppOps(String requestingPackage, String targetPackage) { return null; }

    default boolean clearPackageData(String requestingPackage, String targetPackage) { return false; }

    default boolean setPackageHidden(String requestingPackage, String targetPackage,
                                     boolean hidden) { return false; }

    /**
     * Authoritative package state when the container can provide it. Returning
     * null means the container only implements the legacy list/mutation API
     * and callers should fall back to their in-process view.
     */
    default PackageState packageState(String requestingPackage, String targetPackage) {
        return null;
    }

    /** Whether a package is installed, including packages hidden from normal lists. */
    default boolean isPackageInstalled(String requestingPackage, String targetPackage) {
        return targetPackage != null
                && listVirtualPackages(requestingPackage).contains(targetPackage);
    }

    default boolean isPackageFrozen(String requestingPackage, String targetPackage) {
        return false;
    }

    default boolean isPackageHidden(String requestingPackage, String targetPackage) {
        return false;
    }

    /**
     * Permissions requested by the APK manifest, or null when the container
     * cannot report them. The shell uses this to reject pm grant/revoke for a
     * permission the target did not ask for.
     */
    default java.util.List<String> requestedPermissions(String requestingPackage,
                                                        String targetPackage) {
        return null;
    }

    default boolean startService(String requestingPackage, String targetPackage,
                                 String serviceClass) { return false; }

    default boolean sendBroadcast(String requestingPackage, String action) { return false; }

    /** Virtual device-policy state used by the dpm shell command. */
    default boolean setDeviceOwner(String requestingPackage, String component) { return false; }

    default boolean setProfileOwner(String requestingPackage, String component) { return false; }

    default boolean setAdminActive(String requestingPackage, String component, boolean active) {
        return false;
    }

    // --- Install sessions (phase 2.2). Default: unsupported. ---

    default boolean supportsInstallSessions() { return false; }

    /**
     * Create a staged install session. Returns a positive session id, or -1
     * when sessions are unsupported or creation failed.
     */
    default int createInstallSession(String requestingPackage, String packageName,
                                     boolean replace, boolean downgrade,
                                     boolean grantAll, int userId) {
        return -1;
    }

    /**
     * Stage one APK (base or split) for a session. {@code apkPath} is already
     * resolved to a container-visible path and {@code splitName} is the adb
     * split name (for example {@code base.apk} or {@code config.arm64_v8a}).
     */
    default boolean writeInstallSession(String requestingPackage, int sessionId,
                                        String splitName, String apkPath) {
        return false;
    }

    /** Stage one APK supplied on stdin (for example {@code pm install-write ... -}). */
    default boolean writeInstallSession(String requestingPackage, int sessionId,
                                        String splitName, byte[] apkData) {
        return false;
    }

    /** Validate and install all APKs staged in the session, then clean it up. */
    default InstallSessionResult commitInstallSession(String requestingPackage, int sessionId) {
        return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                "install sessions are not supported by this container");
    }

    default boolean abandonInstallSession(String requestingPackage, int sessionId) {
        return false;
    }

    /** Remove one or all stored AppOps modes for a package. */
    default boolean resetAppOp(String requestingPackage, String targetPackage, String op) {
        return false;
    }

    /** Foreground virtual app package reported by the injected debug agents, or null. */
    default String foregroundPackage() { return null; }

    /** Container-local virtual log lines for a virtual package (newest last). */
    default java.util.List<String> readVirtualLogs(String requestingPackage, String targetPackage,
                                                   int maxLines) {
        return java.util.Collections.emptyList();
    }

    default boolean clearVirtualLogs(String requestingPackage, String targetPackage) {
        return false;
    }

    /** Convert a container-private path back to the shell-visible path. */
    default String displayShellPath(String requestingPackage, String containerPath) {
        return containerPath;
    }

    /** Whether a resolved path is inside the container's virtual filesystem. */
    default boolean isFileCommandAllowed(String requestingPackage, String containerPath) {
        return containerPath != null;
    }

    // --- External transfer, clipboard and uid bridge (phase 2.3). ---

    /**
     * Resolve a transfer path (relative, {@code external:...}, a
     * {@code /sdcard/vshizuku-transfer/...} shell path, or the real transfer
     * root) to the container's private absolute path. Returns null when the
     * path escapes the transfer root or the container cannot expose one.
     */
    default String resolveExternalPath(String requestingPackage, String path) { return null; }

    /** Map a container-private transfer path back to {@code /sdcard/...}. */
    default String displayExternalPath(String requestingPackage, String containerPath) {
        return containerPath;
    }

    /** Per-package clipboard text, or null when the container has no clipboard. */
    default String getClipboardText(String requestingPackage) { return null; }

    /** Store per-package clipboard text (empty clears). False when unsupported. */
    default boolean setClipboardText(String requestingPackage, String text) { return false; }

    /**
     * Container appId/uid for a virtual package, used by Binder uid-based
     * operations. Returns -1 when unknown.
     */
    default int getPackageUid(String requestingPackage, String targetPackage) { return -1; }
}
