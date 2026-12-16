package dev.injectadb.api;

import java.util.List;

/**
 * The slice of the container core (PixelBox/PixelBlackBox) that InjectADB
 * depends on. Implemented by the integration build; InjectADB itself never
 * modifies the container project.
 */
public interface VirtualContainer {

    List<String> listVirtualPackages(String requestingPackage);

    boolean installPackage(String requestingPackage, String apkPath);

    boolean setPackageFrozen(String requestingPackage, String targetPackage, boolean frozen);

    boolean forceStop(String requestingPackage, String targetPackage);

    boolean startActivity(String requestingPackage, String targetPackage, String activityClass);

    /** Package name of the foreground virtual app, or null if none. */
    String topPackage();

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

    // --- Extended surface (steps 5-9). Default: unsupported. ---

    default boolean uninstallPackage(String requestingPackage, String targetPackage) { return false; }

    default boolean grantPermission(String requestingPackage, String targetPackage,
                                    String permission, boolean granted) { return false; }

    default boolean setAppOp(String requestingPackage, String targetPackage,
                             String op, String mode) { return false; }

    default String getAppOps(String requestingPackage, String targetPackage) { return null; }

    default boolean clearPackageData(String requestingPackage, String targetPackage) { return false; }

    default boolean setPackageHidden(String requestingPackage, String targetPackage,
                                     boolean hidden) { return false; }

    default boolean startService(String requestingPackage, String targetPackage,
                                 String serviceClass) { return false; }

    default boolean sendBroadcast(String requestingPackage, String action) { return false; }

    /** Virtual device-policy state used by the dpm shell command. */
    default boolean setDeviceOwner(String requestingPackage, String component) { return false; }

    default boolean setProfileOwner(String requestingPackage, String component) { return false; }

    default boolean setAdminActive(String requestingPackage, String component, boolean active) {
        return false;
    }
}
