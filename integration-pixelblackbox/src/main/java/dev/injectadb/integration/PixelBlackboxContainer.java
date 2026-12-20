package dev.injectadb.integration;

import dev.injectadb.api.VirtualContainer;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.debug.DebugAgentRegistry;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Step 4 integration adapter: VirtualContainer backed by PixelBlackbox's
 * BlackBoxCore. Reflection is deliberate so InjectADB builds without a
 * PixelBlackbox artifact; the integration build can replace this with
 * direct calls once the module is wired into the PixelBlackbox Gradle
 * build. Method names are from the Phase 0 audit of develop.
 *
 * Containers report failure instead of faking success when an operation is
 * unsupported or the core returned false.
 */
public final class PixelBlackboxContainer implements VirtualContainer {
    private final Object core; // top.niunaijun.blackbox.BlackBoxCore
    private final int userId;
    private final AtomicInteger nextSessionId = new AtomicInteger(1);
    private final Map<Integer, InstallSession> sessions = new ConcurrentHashMap<>();

    private static final class InstallSession {
        final int id;
        final String packageName;
        final int userId;
        final boolean replace;
        final boolean downgrade;
        final boolean grantAll;
        final File dir;
        final Map<String, File> files = new LinkedHashMap<>();

        InstallSession(int id, String packageName, int userId,
                       boolean replace, boolean downgrade, boolean grantAll, File dir) {
            this.id = id;
            this.packageName = packageName;
            this.userId = userId;
            this.replace = replace;
            this.downgrade = downgrade;
            this.grantAll = grantAll;
            this.dir = dir;
        }
    }

    public PixelBlackboxContainer(Object blackBoxCore, int userId) {
        this.core = blackBoxCore;
        this.userId = userId;
    }

    private Object call(String name, Class<?>[] types, Object... args) {
        try {
            Method m = core.getClass().getMethod(name, types);
            return m.invoke(core, args);
        } catch (Exception e) {
            return null;
        }
    }

    private static Object staticCall(String className, String name,
                                     Class<?>[] types, Object... args) {
        try {
            Class<?> type = Class.forName(className);
            Method method = type.getMethod(name, types);
            return method.invoke(null, args);
        } catch (Throwable t) {
            VirtualDiagnostics.log("staticCall " + className + "." + name + " failed: " + t);
            return null;
        }
    }

    private static boolean staticBoolean(String className, String name,
                                         Class<?>[] types, Object... args) {
        return Boolean.TRUE.equals(staticCall(className, name, types, args));
    }

    private static File staticFile(String className, String name,
                                   Class<?>[] types, Object... args) {
        Object result = staticCall(className, name, types, args);
        return result instanceof File ? (File) result : null;
    }

    private static final String PACKAGE_STATE_STORE =
            "top.niunaijun.blackbox.utils.VirtualPackageStateStore";
    private static final String APP_OPS_STORE =
            "top.niunaijun.blackbox.utils.VirtualAppOpsStore";
    private static final String PERMISSION_STORE =
            "top.niunaijun.blackbox.utils.VirtualPermissionStore";
    private static final String ENVIRONMENT =
            "top.niunaijun.blackbox.core.env.BEnvironment";
    private static final String VIRTUAL_CLIPBOARD =
            "top.niunaijun.blackbox.privacy.VirtualClipboard";
    private static final String TRANSFER_DIR = "vshizuku-transfer";
    private static final String TRANSFER_SHELL_ROOT = "/sdcard/vshizuku-transfer";

    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            Field f = target.getClass().getField(name);
            return f.get(target);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isInstalled(String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        Object r = call("isInstalled", new Class<?>[]{String.class, int.class},
                packageName, userId);
        return Boolean.TRUE.equals(r);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> listVirtualPackages(String requestingPackage) {
        Object result = call("getInstalledPackages",
                new Class<?>[]{int.class, int.class}, 0, userId);
        List<String> out = new ArrayList<>();
        if (result instanceof List) {
            for (Object info : (List<Object>) result) {
                Object name = field(info, "packageName");
                if (name instanceof String) out.add((String) name);
            }
        }
        return out;
    }

    @Override
    public boolean installPackage(String requestingPackage, String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) return false;
        // installPackageAsUser(String, int) treats its argument as an
        // installed package name, not a path. Use the File overload and
        // inspect InstallResult.success instead of assuming the call worked.
        Object r = call("installPackageAsUser",
                new Class<?>[]{File.class, int.class}, new File(apkPath), userId);
        if (r == null) return false;
        Object success = field(r, "success");
        return Boolean.TRUE.equals(success);
    }

    @Override
    public boolean uninstallPackage(String requestingPackage, String targetPackage) {
        return uninstallPackage(requestingPackage, targetPackage, false);
    }

    @Override
    public boolean uninstallPackage(String requestingPackage, String targetPackage,
                                    boolean keepData) {
        if (!isInstalled(targetPackage)) return false;
        List<File[]> backups = new ArrayList<>();
        if (keepData) {
            for (File dir : packageDataDirs(targetPackage)) {
                File backup = new File(dir.getParentFile(),
                        "." + dir.getName() + ".keep." + System.nanoTime());
                try {
                    if (!moveFile(dir, backup)) {
                        throw new IOException("rename failed for " + dir);
                    }
                    backups.add(new File[]{dir, backup});
                } catch (Throwable t) {
                    VirtualDiagnostics.log("uninstall -k backup failed: " + t);
                    restoreBackups(backups);
                    return false;
                }
            }
        }
        boolean success = false;
        try {
            call("uninstallPackageAsUser", new Class<?>[]{String.class, int.class},
                    targetPackage, userId);
            success = !isInstalled(targetPackage);
        } finally {
            restoreBackups(backups);
        }
        if (success) cleanupPackageState(targetPackage);
        return success;
    }

    private List<File> packageDataDirs(String packageName) {
        List<File> dirs = new ArrayList<>();
        File data = staticFile(ENVIRONMENT, "getDataDir",
                new Class<?>[]{String.class, int.class}, packageName, userId);
        File de = staticFile(ENVIRONMENT, "getDeDataDir",
                new Class<?>[]{String.class, int.class}, packageName, userId);
        File external = staticFile(ENVIRONMENT, "getExternalDataDir",
                new Class<?>[]{String.class, int.class}, packageName, userId);
        for (File dir : new File[]{data, de, external}) {
            if (dir != null && dir.exists()) dirs.add(dir);
        }
        return dirs;
    }

    private static void restoreBackups(List<File[]> backups) {
        for (int i = backups.size() - 1; i >= 0; i--) {
            File original = backups.get(i)[0];
            File backup = backups.get(i)[1];
            if (!backup.exists()) continue;
            try {
                if (original.exists()) {
                    // The uninstall did not remove the original; keep it and
                    // discard the duplicate backup.
                    deleteRecursively(backup);
                } else {
                    if (!moveFile(backup, original)) {
                        VirtualDiagnostics.log("uninstall -k restore failed for " + original);
                    }
                }
            } catch (Throwable t) {
                VirtualDiagnostics.log("uninstall -k restore failed: " + t);
            }
        }
    }

    private void cleanupPackageState(String packageName) {
        staticCall(PACKAGE_STATE_STORE, "removePackage",
                new Class<?>[]{String.class, int.class}, packageName, userId);
        staticCall(APP_OPS_STORE, "removePackage",
                new Class<?>[]{String.class, int.class}, packageName, userId);
        staticCall(PERMISSION_STORE, "removePackage",
                new Class<?>[]{String.class}, packageName);
    }

    @Override
    public boolean setPackageFrozen(String requestingPackage, String targetPackage, boolean frozen) {
        if (!isInstalled(targetPackage)) return false;
        boolean written = staticBoolean(PACKAGE_STATE_STORE, "setFrozen",
                new Class<?>[]{String.class, int.class, boolean.class},
                targetPackage, userId, frozen);
        if (!written) return false;
        if (frozen) {
            call("stopPackage", new Class<?>[]{String.class, int.class},
                    targetPackage, userId);
        }
        return true;
    }

    @Override
    public boolean forceStop(String requestingPackage, String targetPackage) {
        if (!isInstalled(targetPackage)) return false;
        call("stopPackage", new Class<?>[]{String.class, int.class}, targetPackage, userId);
        return true;
    }

    @Override
    public boolean clearPackageData(String requestingPackage, String targetPackage) {
        if (!isInstalled(targetPackage)) return false;
        call("clearPackage", new Class<?>[]{String.class, int.class}, targetPackage, userId);
        return true;
    }

    @Override
    public boolean startActivity(String requestingPackage, String targetPackage, String activityClass) {
        Object r = call("launchApk", new Class<?>[]{String.class, int.class},
                targetPackage, userId);
        return Boolean.TRUE.equals(r);
    }

    @Override
    public boolean startActivity(String requestingPackage, String targetPackage,
                                 String activityClass,
                                 java.util.Map<String, String> extras) {
        if (activityClass == null || activityClass.isEmpty()) {
            // Preserve default-launcher behavior when no component was given.
            return startActivity(requestingPackage, targetPackage, activityClass);
        }
        try {
            Class<?> intentClass = Class.forName("android.content.Intent");
            Object intent = intentClass.getConstructor().newInstance();
            String className = activityClass.startsWith(".")
                    ? targetPackage + activityClass
                    : (!activityClass.contains(".") ? targetPackage + "." + activityClass
                    : activityClass);
            Class<?> componentClass = Class.forName("android.content.ComponentName");
            Object component = componentClass.getConstructor(String.class, String.class)
                    .newInstance(targetPackage, className);
            intentClass.getMethod("setComponent", componentClass).invoke(intent, component);
            if (extras != null) {
                java.lang.reflect.Method putExtra =
                        intentClass.getMethod("putExtra", String.class, String.class);
                for (java.util.Map.Entry<String, String> extra : extras.entrySet()) {
                    putExtra.invoke(intent, extra.getKey(), extra.getValue());
                }
            }
            java.lang.reflect.Method start = core.getClass()
                    .getMethod("startActivity", intentClass, int.class);
            start.invoke(core, intent, userId);
            return true;
        } catch (Throwable t) {
            VirtualDiagnostics.log("container startActivity failed: " + t);
            return false;
        }
    }

    @Override
    public boolean grantPermission(String requestingPackage, String targetPackage,
                                   String permission, boolean granted) {
        if (!isInstalled(targetPackage) || permission == null || permission.isEmpty()) {
            return false;
        }
        List<String> requested = requestedPermissions(requestingPackage, targetPackage);
        if (requested != null && !requested.contains(permission)) return false;
        return staticBoolean(PERMISSION_STORE, "setGranted",
                new Class<?>[]{String.class, String.class, boolean.class},
                targetPackage, permission, granted);
    }

    @Override
    public boolean setDeviceOwner(String requestingPackage, String component) {
        try {
            Class<?> store = Class.forName(
                    "top.niunaijun.blackbox.utils.VirtualDevicePolicyStore");
            Object r = store.getMethod("setDeviceOwner", String.class)
                    .invoke(null, component);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean setProfileOwner(String requestingPackage, String component) {
        try {
            Class<?> store = Class.forName(
                    "top.niunaijun.blackbox.utils.VirtualDevicePolicyStore");
            Object r = store.getMethod("setProfileOwner", String.class)
                    .invoke(null, component);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean setAdminActive(String requestingPackage, String component, boolean active) {
        try {
            Class<?> store = Class.forName(
                    "top.niunaijun.blackbox.utils.VirtualDevicePolicyStore");
            Object r = store.getMethod("setAdminActive", String.class, boolean.class)
                    .invoke(null, component, active);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean setPackageHidden(String requestingPackage, String targetPackage, boolean hidden) {
        if (!isInstalled(targetPackage)) return false;
        boolean written = staticBoolean(PACKAGE_STATE_STORE, "setHidden",
                new Class<?>[]{String.class, int.class, boolean.class},
                targetPackage, userId, hidden);
        if (!written) return false;
        if (hidden) {
            call("stopPackage", new Class<?>[]{String.class, int.class},
                    targetPackage, userId);
        }
        return true;
    }

    @Override
    public PackageState packageState(String requestingPackage, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) {
            return new PackageState(false, false, false);
        }
        boolean installed = isInstalled(targetPackage);
        if (!installed) return new PackageState(false, false, false);
        return new PackageState(true, !isPackageFrozen(requestingPackage, targetPackage),
                isPackageHidden(requestingPackage, targetPackage));
    }

    @Override
    public boolean isPackageInstalled(String requestingPackage, String targetPackage) {
        return isInstalled(targetPackage);
    }

    @Override
    public boolean isPackageFrozen(String requestingPackage, String targetPackage) {
        return staticBoolean(PACKAGE_STATE_STORE, "isFrozen",
                new Class<?>[]{String.class, int.class}, targetPackage, userId);
    }

    @Override
    public boolean isPackageHidden(String requestingPackage, String targetPackage) {
        return staticBoolean(PACKAGE_STATE_STORE, "isHidden",
                new Class<?>[]{String.class, int.class}, targetPackage, userId);
    }

    @Override
    public List<String> requestedPermissions(String requestingPackage, String targetPackage) {
        Object pm = call("getBPackageManager", new Class<?>[0]);
        if (pm == null) return null;
        try {
            Method getInfo = pm.getClass().getMethod("getPackageInfo",
                    String.class, int.class, int.class);
            Object info = getInfo.invoke(pm, targetPackage, 0x00001000, userId);
            if (info == null) return Collections.emptyList();
            Object requested = field(info, "requestedPermissions");
            if (requested instanceof String[]) {
                List<String> out = new ArrayList<>();
                for (String permission : (String[]) requested) {
                    if (permission != null) out.add(permission);
                }
                return out;
            }
            return Collections.emptyList();
        } catch (Throwable t) {
            VirtualDiagnostics.log("requestedPermissions failed: " + t);
            return null;
        }
    }

    @Override
    public boolean setAppOp(String requestingPackage, String targetPackage,
                            String op, String mode) {
        if (!isInstalled(targetPackage)) return false;
        return staticBoolean(APP_OPS_STORE, "setMode",
                new Class<?>[]{String.class, String.class, String.class, int.class},
                targetPackage, op, mode, userId);
    }

    @Override
    public String getAppOps(String requestingPackage, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) return null;
        // Do not require a virtual installed package here: host/system
        // packages (com.android.shell, android, ...) are valid AppOps query
        // targets and simply have no virtual overrides unless written.
        Object result = staticCall(APP_OPS_STORE, "getOps",
                new Class<?>[]{String.class, int.class}, targetPackage, userId);
        if (!(result instanceof Map)) return null;
        Map<?, ?> ops = (Map<?, ?>) result;
        if (ops.isEmpty()) return "";
        List<String> names = new ArrayList<>();
        for (Object key : ops.keySet()) names.add(String.valueOf(key));
        Collections.sort(names);
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            out.append(name).append(": ").append(ops.get(name)).append("\n");
        }
        return out.toString();
    }

    @Override
    public boolean resetAppOp(String requestingPackage, String targetPackage, String op) {
        if (!isInstalled(targetPackage)) return false;
        if (op == null) {
            return staticBoolean(APP_OPS_STORE, "resetAll",
                    new Class<?>[]{String.class, int.class}, targetPackage, userId);
        }
        return staticBoolean(APP_OPS_STORE, "reset",
                new Class<?>[]{String.class, String.class, int.class},
                targetPackage, op, userId);
    }

    @Override
    public boolean supportsInstallSessions() {
        return true;
    }

    @Override
    public int createInstallSession(String requestingPackage, String packageName,
                                    boolean replace, boolean downgrade,
                                    boolean grantAll, int userId) {
        if (userId < 0) return -1;
        File root = installSessionRoot();
        if (root == null) return -1;
        if (!root.exists() && !root.mkdirs()) return -1;
        int id = nextSessionId.getAndIncrement();
        File dir = new File(root, "session-" + id + "-" + System.nanoTime());
        if (!dir.mkdirs()) return -1;
        sessions.put(id, new InstallSession(id, packageName, userId,
                replace, downgrade, grantAll, dir));
        return id;
    }

    @Override
    public boolean writeInstallSession(String requestingPackage, int sessionId,
                                       String splitName, String apkPath) {
        InstallSession session = sessions.get(sessionId);
        if (session == null || apkPath == null || apkPath.isEmpty()) return false;
        String name = sanitizeSplitName(splitName);
        if (name == null) return false;
        File source = new File(apkPath);
        if (!source.isFile()) return false;
        File target = new File(session.dir, name);
        try {
            //noinspection ResultOfMethodCallIgnored
            if (target.exists()) target.delete();
            copyFile(source, target);
            //noinspection ResultOfMethodCallIgnored
            target.setReadOnly();
            session.files.put(name, target);
            return true;
        } catch (Throwable t) {
            VirtualDiagnostics.log("writeInstallSession failed: " + t);
            return false;
        }
    }

    @Override
    public boolean writeInstallSession(String requestingPackage, int sessionId,
                                       String splitName, byte[] apkData) {
        InstallSession session = sessions.get(sessionId);
        if (session == null || apkData == null) return false;
        String name = sanitizeSplitName(splitName);
        if (name == null) return false;
        File target = new File(session.dir, name);
        try {
            //noinspection ResultOfMethodCallIgnored
            if (target.exists()) target.delete();
            writeBytes(target, apkData);
            //noinspection ResultOfMethodCallIgnored
            target.setReadOnly();
            session.files.put(name, target);
            return true;
        } catch (Throwable t) {
            VirtualDiagnostics.log("writeInstallSession bytes failed: " + t);
            return false;
        }
    }

    @Override
    public InstallSessionResult commitInstallSession(String requestingPackage, int sessionId) {
        InstallSession session = sessions.get(sessionId);
        if (session == null) {
            return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                    "unknown install session");
        }
        try {
            return commitSessionInternal(session);
        } catch (Throwable t) {
            VirtualDiagnostics.log("commitInstallSession failed: " + t);
            return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                    String.valueOf(t));
        } finally {
            sessions.remove(sessionId, session);
            deleteRecursively(session.dir);
        }
    }

    @Override
    public boolean abandonInstallSession(String requestingPackage, int sessionId) {
        InstallSession session = sessions.remove(sessionId);
        if (session == null) return false;
        deleteRecursively(session.dir);
        return true;
    }

    private File installSessionRoot() {
        File systemDir = staticFile(ENVIRONMENT, "getSystemDir", new Class<?>[0]);
        if (systemDir == null) return null;
        return new File(systemDir, "install_sessions");
    }

    private static String sanitizeSplitName(String splitName) {
        String name = splitName == null ? "" : splitName.trim();
        if (name.isEmpty()) name = "base.apk";
        if (name.contains("/") || name.contains("\\") || name.contains("..")
                || name.startsWith(".")) {
            return null;
        }
        if (!name.endsWith(".apk")) name += ".apk";
        return name;
    }

    private InstallSessionResult commitSessionInternal(InstallSession session) {
        File base = session.files.get("base.apk");
        if (base == null && session.files.size() == 1) {
            base = session.files.values().iterator().next();
        }
        if (base == null || !base.isFile()) {
            return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                    "missing base.apk");
        }
        Object baseInfo = archiveInfo(base.getAbsolutePath());
        String packageName = archiveString(baseInfo, "packageName");
        if (packageName == null || packageName.isEmpty()) {
            return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                    "cannot parse base.apk");
        }
        if (session.packageName != null && !session.packageName.isEmpty()
                && !session.packageName.equals(packageName)) {
            return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                    "package name mismatch: expected " + session.packageName
                            + ", got " + packageName);
        }
        int newVersion = archiveInt(baseInfo, "versionCode");
        boolean installed = isInstalled(packageName);
        if (installed) {
            if (!session.replace) {
                return InstallSessionResult.failure("INSTALL_FAILED_ALREADY_EXISTS",
                        packageName);
            }
            int oldVersion = installedVersion(packageName);
            if (!session.downgrade && newVersion < oldVersion) {
                return InstallSessionResult.failure("INSTALL_FAILED_VERSION_DOWNGRADE",
                        "new " + newVersion + " < old " + oldVersion);
            }
        }
        for (Map.Entry<String, File> entry : session.files.entrySet()) {
            File file = entry.getValue();
            if (file.equals(base)) continue;
            Object splitInfo = archiveInfo(file.getAbsolutePath());
            // Host PackageManager cannot always describe a split APK in
            // isolation (older releases expect the cluster directory). Only
            // reject metadata that contradicts the base APK; the base parse
            // remains the authoritative gate.
            if (splitInfo != null) {
                String splitPackage = archiveString(splitInfo, "packageName");
                if (splitPackage != null && !packageName.equals(splitPackage)) {
                    return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                            "invalid split " + entry.getKey());
                }
                int splitVersion = archiveInt(splitInfo, "versionCode");
                if (splitVersion > 0 && newVersion > 0 && splitVersion != newVersion) {
                    return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                            "split version mismatch: " + entry.getKey());
                }
            }
        }
        if (!installed) cleanupPackageState(packageName);
        Object result = call("installPackageAsUser",
                new Class<?>[]{File.class, int.class}, base, userId);
        boolean success = result != null
                && Boolean.TRUE.equals(field(result, "success"));
        if (!success) {
            String message = result == null ? "install returned null"
                    : String.valueOf(field(result, "msg"));
            return InstallSessionResult.failure(installErrorCode(message), message);
        }
        if (session.files.size() > 1) {
            File appDir = staticFile(ENVIRONMENT, "getAppDir",
                    new Class<?>[]{String.class}, packageName);
            if (appDir == null) {
                return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                        "app directory unavailable");
            }
            File splitDir = new File(appDir, "splits");
            deleteRecursively(splitDir);
            if (!splitDir.exists() && !splitDir.mkdirs()) {
                return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                        "cannot create split directory");
            }
            File libDir = staticFile(ENVIRONMENT, "getAppLibDir",
                    new Class<?>[]{String.class}, packageName);
            for (Map.Entry<String, File> entry : session.files.entrySet()) {
                File file = entry.getValue();
                if (file.equals(base)) continue;
                File target = new File(splitDir, entry.getKey());
                try {
                    copyFile(file, target);
                    //noinspection ResultOfMethodCallIgnored
                    target.setReadOnly();
                    if (libDir != null) {
                        staticCall("top.niunaijun.blackbox.utils.NativeUtils",
                                "copyNativeLib",
                                new Class<?>[]{File.class, File.class},
                                file, libDir);
                    }
                } catch (Throwable t) {
                    VirtualDiagnostics.log("split copy failed: " + t);
                    return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                            "could not install split " + entry.getKey());
                }
            }
        }
        if (session.grantAll) {
            Object requested = field(baseInfo, "requestedPermissions");
            if (requested instanceof String[]) {
                for (String permission : (String[]) requested) {
                    if (permission == null || permission.isEmpty()) continue;
                    if (!isRuntimePermission(permission)) continue;
                    staticBoolean(PERMISSION_STORE, "setGranted",
                            new Class<?>[]{String.class, String.class, boolean.class},
                            packageName, permission, true);
                }
            }
        }
        return InstallSessionResult.success(packageName);
    }

    private Object archiveInfo(String apkPath) {
        Object pm = call("getPackageManager", new Class<?>[0]);
        if (pm == null) return null;
        try {
            Method method = pm.getClass().getMethod("getPackageArchiveInfo",
                    String.class, int.class);
            // PackageManager.GET_PERMISSIONS makes requestedPermissions
            // available for the -g runtime-permission grant below.
            return method.invoke(pm, apkPath, 0x00001000);
        } catch (Throwable t) {
            VirtualDiagnostics.log("getPackageArchiveInfo failed: " + t);
            return null;
        }
    }

    private static String archiveString(Object info, String name) {
        Object value = field(info, name);
        return value instanceof String ? (String) value : null;
    }

    private static int archiveInt(Object info, String name) {
        Object value = field(info, name);
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private int installedVersion(String packageName) {
        Object list = call("getInstalledPackages",
                new Class<?>[]{int.class, int.class}, 0, userId);
        if (!(list instanceof List)) return 0;
        for (Object item : (List<?>) list) {
            if (packageName.equals(field(item, "packageName"))) {
                return archiveInt(item, "versionCode");
            }
        }
        return 0;
    }

    private static String installErrorCode(String message) {
        String msg = message == null ? "" : message.toLowerCase(java.util.Locale.US);
        if (msg.contains("32-bit") || msg.contains("64-bit")
                || msg.contains("does not support")) {
            return "INSTALL_FAILED_NO_MATCHING_ABIS";
        }
        if (msg.contains("getpackagearchiveinfo") || msg.contains("parser apk")) {
            return "INSTALL_FAILED_INVALID_APK";
        }
        return "INSTALL_FAILED_INTERNAL_ERROR";
    }

    /**
     * -g mirrors adb/PackageManager: only dangerous (runtime) permissions are
     * granted. Normal permissions are implicit and signature permissions must
     * not be spoofed by a shell grant.
     */
    private boolean isRuntimePermission(String permission) {
        Object pm = call("getPackageManager", new Class<?>[0]);
        if (pm == null) return false;
        try {
            Method getInfo = pm.getClass().getMethod("getPermissionInfo",
                    String.class, int.class);
            Object info = getInfo.invoke(pm, permission, 0);
            Object level = field(info, "protectionLevel");
            return level instanceof Integer
                    && (((Integer) level) & 0x0f) == 1; // PROTECTION_DANGEROUS
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void copyFile(File source, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("cannot create directory " + parent);
        }
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        }
    }

    private static boolean moveFile(File source, File target) {
        if (source.renameTo(target)) return true;
        try {
            copyFile(source, target);
            return deleteRecursivelyChecked(source);
        } catch (IOException e) {
            VirtualDiagnostics.log("moveFile failed: " + e);
            return false;
        }
    }

    private static boolean deleteRecursivelyChecked(File file) {
        if (file == null || !file.exists()) return true;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                if (!deleteRecursivelyChecked(child)) return false;
            }
        }
        return file.delete();
    }

    private static void writeBytes(File target, byte[] data) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("cannot create directory " + parent);
        }
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(data);
        }
    }

    @Override
    public String topPackage() {
        // The injected debug agent updates the foreground registration when
        // a virtual Activity resumes. Until an ActivityStack extraction is
        // available this is the authoritative live feed for the broker.
        return foregroundPackage();
    }

    @Override
    public String resolveShellPath(String requestingPackage, String shellPath) {
        if (shellPath == null) return null;
        // Paths handed to the UserService shell shims are already mapped to
        // real container directories. Keep them as-is; otherwise the external
        // root itself (/storage/emulated/0/Android/data/<host>/...) matches
        // the /storage/emulated/0 rule and gets redirected a second time.
        String guestRoot = virtualRootPath();
        if (guestRoot != null && (shellPath.equals(guestRoot)
                || shellPath.startsWith(guestRoot + "/"))) {
            return shellPath;
        }
        String guestExternal = externalVirtualRootPath();
        if (guestExternal != null && (shellPath.equals(guestExternal)
                || shellPath.startsWith(guestExternal + "/"))) {
            return shellPath;
        }
        try {
            Class<?> ioCore = Class.forName("top.niunaijun.blackbox.core.IOCore");
            Object io = ioCore.getMethod("get").invoke(null);
            Object redirected = ioCore.getMethod("redirectPath", String.class)
                    .invoke(io, shellPath);
            if (redirected instanceof String && !redirected.equals(shellPath)) {
                return (String) redirected;
            }
        } catch (Throwable ignored) {
        }
        // The broker process has no per-virtual-app IOCore rules (those are
        // installed in the target app process). Map the requesting app's
        // standard roots explicitly so file commands never touch host paths.
        String mapped = mapVirtualPath(requestingPackage, shellPath);
        return mapped != null ? mapped : shellPath;
    }

    private static String systemDirPath() {
        try {
            Object dir = Class.forName("top.niunaijun.blackbox.core.env.BEnvironment")
                    .getMethod("getSystemDir").invoke(null);
            return dir instanceof File ? ((File) dir).getAbsolutePath() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String virtualRootPath() {
        try {
            Object dir = Class.forName("top.niunaijun.blackbox.core.env.BEnvironment")
                    .getMethod("getVirtualRoot").invoke(null);
            return dir instanceof File ? ((File) dir).getAbsolutePath() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String externalVirtualRootPath() {
        try {
            Object dir = Class.forName("top.niunaijun.blackbox.core.env.BEnvironment")
                    .getMethod("getExternalVirtualRoot").invoke(null);
            return dir instanceof File ? ((File) dir).getAbsolutePath() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String packageDataDir(String packageName) {
        try {
            Object core = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("get").invoke(null);
            Object pm = core.getClass().getMethod("getBPackageManager").invoke(core);
            Object info = pm.getClass().getMethod("getApplicationInfo",
                    String.class, int.class, int.class).invoke(pm, packageName, 0, 0);
            Object dataDir = field(info, "dataDir");
            return dataDir instanceof String ? (String) dataDir : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String externalDir() {
        try {
            Object core = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("get").invoke(null);
            int userId = ((Number) core.getClass().getMethod("getUserId")
                    .invoke(core)).intValue();
            Object dir = Class.forName("top.niunaijun.blackbox.core.env.BEnvironment")
                    .getMethod("getExternalUserDir", int.class).invoke(null, userId);
            return dir instanceof File ? ((File) dir).getAbsolutePath() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String mapVirtualPath(String pkg, String path) {
        if (path == null) return null;
        String trunk = path.startsWith("/data/data/") ? "/data/data/"
                : path.startsWith("/data/user/0/") ? "/data/user/0/" : null;
        if (trunk != null) {
            String rest = path.substring(trunk.length());
            int slash = rest.indexOf('/');
            String owner = slash >= 0 ? rest.substring(0, slash) : rest;
            String suffix = slash >= 0 ? rest.substring(slash) : "";
            String targetPkg = owner;
            String dataDir = packageDataDir(targetPkg);
            if (dataDir != null) return dataDir + suffix;
        }
        String suffix = null;
        if (path.equals("/data/local/tmp") || path.startsWith("/data/local/tmp/")) {
            String sys = systemDirPath();
            if (sys != null) {
                return sys + "/debug_tmp" + path.substring("/data/local/tmp".length());
            }
        }
        if (path.equals("/sdcard") || path.startsWith("/sdcard/")) suffix = path.substring("/sdcard".length());
        else if (path.equals("/mnt/sdcard") || path.startsWith("/mnt/sdcard/")) suffix = path.substring("/mnt/sdcard".length());
        else if (path.equals("/storage/emulated/0") || path.startsWith("/storage/emulated/0/")) suffix = path.substring("/storage/emulated/0".length());
        else if (path.equals("/storage/self/primary") || path.startsWith("/storage/self/primary/")) suffix = path.substring("/storage/self/primary".length());
        if (suffix != null) {
            String ext = externalDir();
            if (ext != null) return ext + suffix;
        }
        return null;
    }

    @Override
    public String displayShellPath(String requestingPackage, String containerPath) {
        if (containerPath == null) return null;
        int marker = containerPath.indexOf("/blackbox/data/user/");
        if (marker >= 0) {
            return "/data/user/" + containerPath.substring(
                    marker + "/blackbox/data/user/".length());
        }
        String dataDir = packageDataDir(requestingPackage);
        if (dataDir != null && (containerPath.equals(dataDir)
                || containerPath.startsWith(dataDir + "/"))) {
            return "/data/user/0/" + requestingPackage + containerPath.substring(dataDir.length());
        }
        String ext = externalDir();
        if (ext != null && (containerPath.equals(ext) || containerPath.startsWith(ext + "/"))) {
            return "/sdcard" + containerPath.substring(ext.length());
        }
        String sys = systemDirPath();
        if (sys != null) {
            String tmp = sys + "/debug_tmp";
            if (containerPath.equals(tmp) || containerPath.startsWith(tmp + "/")) {
                return "/data/local/tmp" + containerPath.substring(tmp.length());
            }
        }
        return containerPath;
    }

    @Override
    public boolean isFileCommandAllowed(String requestingPackage, String containerPath) {
        if (containerPath == null) return false;
        try {
            Object core = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("get").invoke(null);
            Class<?> env = Class.forName("top.niunaijun.blackbox.core.env.BEnvironment");
            Object virtualRootObj = env.getMethod("getVirtualRoot").invoke(null);
            Object externalRootObj = env.getMethod("getExternalVirtualRoot").invoke(null);
            String virtualRoot = virtualRootObj instanceof File
                    ? ((File) virtualRootObj).getAbsolutePath() : null;
            String externalRoot = externalRootObj instanceof File
                    ? ((File) externalRootObj).getAbsolutePath() : null;
            if (virtualRoot != null && (containerPath.equals(virtualRoot)
                    || containerPath.startsWith(virtualRoot + "/"))) return true;
            if (externalRoot != null && (containerPath.equals(externalRoot)
                    || containerPath.startsWith(externalRoot + "/"))) return true;
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public String foregroundPackage() {
        DebugAgentRegistry.Entry selected = registryForegroundEntry();
        if (selected != null) {
            VirtualDiagnostics.log("container foreground registry pkg="
                    + selected.packageName + " pid=" + selected.pid
                    + " active=" + selected.active);
            return selected.packageName;
        }
        // Compatibility fallback for agents from older builds that still
        // write the single foreground file.
        try {
            String systemDir = systemDirPath();
            File dir = new File(systemDir, "vshizuku-debug");
            File file = new File(dir, "foreground");
            VirtualDiagnostics.log("container foreground systemDir=" + systemDir
                    + " path=" + file.getAbsolutePath()
                    + " isFile=" + file.isFile()
                    + " length=" + file.length());
            if (!file.isFile()) return null;
            String content = readSmall(file).trim();
            VirtualDiagnostics.log("container foreground content=" + content);
            String[] parts = content.split("\\s+");
            if (parts.length < 2) {
                VirtualDiagnostics.log("container foreground parse failed: " + content);
                return null;
            }
            int pid = Integer.parseInt(parts[1]);
            boolean procExists = DebugAgentRegistry.isProcessAlive(pid);
            VirtualDiagnostics.log("container foreground pkg=" + parts[0]
                    + " pid=" + pid + " procVisible=" + procExists);
            if (pid <= 0 || !procExists) return null;
            return parts[0];
        } catch (Throwable t) {
            VirtualDiagnostics.log("container foreground failed: " + t);
            return null;
        }
    }

    @Override
    public int foregroundPid() {
        ForegroundInfo info = foregroundInfo();
        return info != null ? info.pid : -1;
    }

    @Override
    public ForegroundInfo foregroundInfo() {
        DebugAgentRegistry.Entry selected = registryForegroundEntry();
        if (selected == null) return null;
        return new ForegroundInfo(selected.packageName, selected.pid,
                selected.active, selected.updatedAt);
    }

    private DebugAgentRegistry.Entry registryForegroundEntry() {
        try {
            String systemDir = systemDirPath();
            File agents = new File(new File(systemDir, "vshizuku-debug"), "agents");
            File[] files = agents.listFiles();
            List<DebugAgentRegistry.Entry> entries = new ArrayList<>();
            if (files != null) {
                for (File file : files) {
                    if (!file.isFile() || !file.getName().endsWith(".agent")) continue;
                    DebugAgentRegistry.Entry entry =
                            DebugAgentRegistry.parse(readSmall(file));
                    if (entry == null) continue;
                    if (!DebugAgentRegistry.isProcessAlive(entry.pid)) {
                        // The process died without removing its record; a
                        // stale active entry must not win foreground lookup.
                        VirtualDiagnostics.log("container foreground drop dead agent pkg="
                                + entry.packageName + " pid=" + entry.pid);
                        //noinspection ResultOfMethodCallIgnored
                        file.delete();
                        continue;
                    }
                    entries.add(entry);
                }
            }
            return DebugAgentRegistry.select(entries, null);
        } catch (Throwable t) {
            VirtualDiagnostics.log("container foreground registry failed: " + t);
            return null;
        }
    }

    @Override
    public List<String> readVirtualLogs(String requestingPackage, String targetPackage,
                                        int maxLines) {
        List<String> out = new ArrayList<>();
        String systemDir = systemDirPath();
        if (systemDir == null) return out;
        File dir = new File(systemDir, "debug_logs");
        List<File> files = new ArrayList<>();
        if (targetPackage == null || targetPackage.isEmpty()) {
            File all = new File(dir, "all.log");
            if (all.isFile()) files.add(all);
        } else {
            File old = new File(dir, targetPackage + ".log.1");
            File cur = new File(dir, targetPackage + ".log");
            if (old.isFile()) files.add(old);
            if (cur.isFile()) files.add(cur);
        }
        int limit = maxLines > 0 ? maxLines : 2000;
        for (File f : files) {
            try {
                String text = readText(f);
                String[] lines = text.split("\\n");
                for (String line : lines) {
                    if (line.isEmpty()) continue;
                    out.add(line);
                    if (out.size() > limit) out.remove(0);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    @Override
    public boolean clearVirtualLogs(String requestingPackage, String targetPackage) {
        String systemDir = systemDirPath();
        if (systemDir == null) return false;
        File dir = new File(systemDir, "debug_logs");
        File[] files = dir.listFiles();
        boolean ok = true;
        if (files == null) return true;
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".log")) continue;
            try (java.io.FileOutputStream ignored = new java.io.FileOutputStream(f, false)) {
                // truncate while the app's append stream stays valid (O_APPEND)
            } catch (Throwable t) {
                ok = false;
            }
        }
        return ok;
    }

    private static String readText(File file) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(file);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readSmall(File file) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[512];
            int n = in.read(buf);
            return n > 0 ? new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    @Override
    public String getPackageApkPath(String requestingPackage, String targetPackage) {
        try {
            Class<?> coreClass = Class.forName("top.niunaijun.blackbox.BlackBoxCore");
            Object packageManager = coreClass.getMethod("getBPackageManager").invoke(null);
            Object info = packageManager.getClass()
                    .getMethod("getApplicationInfo", String.class, int.class, int.class)
                    .invoke(packageManager, targetPackage, 0, userId);
            Object sourceDir = field(info, "sourceDir");
            return sourceDir instanceof String ? (String) sourceDir : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public List<String> getPackageApkPaths(String requestingPackage, String targetPackage) {
        List<String> out = new ArrayList<>();
        try {
            Object packageManager = call("getBPackageManager", new Class<?>[0]);
            if (packageManager == null) return out;
            Object info = packageManager.getClass()
                    .getMethod("getApplicationInfo", String.class, int.class, int.class)
                    .invoke(packageManager, targetPackage, 0, userId);
            Object sourceDir = field(info, "sourceDir");
            if (sourceDir instanceof String) out.add((String) sourceDir);
            Object splitDirs = field(info, "splitSourceDirs");
            if (splitDirs instanceof String[]) {
                for (String split : (String[]) splitDirs) {
                    if (split != null && !split.isEmpty()) out.add(split);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    @Override
    public List<String> runningProcesses() {
        List<String> out = new ArrayList<>();
        try {
            Object am = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("getBActivityManager").invoke(null);
            Object info = am.getClass().getMethod("getRunningAppProcesses", String.class, int.class)
                    .invoke(am, "", userId);
            Object list = field(info, "mAppProcessInfoList");
            if (!(list instanceof List)) return out;
            for (Object proc : (List<?>) list) {
                Object pid = field(proc, "pid");
                Object uid = field(proc, "uid");
                Object name = field(proc, "processName");
                if (pid instanceof Integer && uid instanceof Integer && name instanceof String) {
                    out.add(pid + " " + uid + " " + name);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @Override
    public List<String> runningServices() {
        List<String> out = new ArrayList<>();
        try {
            Object am = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("getBActivityManager").invoke(null);
            Object info = am.getClass().getMethod("getRunningServices", String.class, int.class)
                    .invoke(am, "", userId);
            Object list = field(info, "mRunningServiceInfoList");
            if (!(list instanceof List)) return out;
            for (Object svc : (List<?>) list) {
                Object component = field(svc, "service");
                Object pid = field(svc, "pid");
                Object process = field(svc, "process");
                if (component == null) continue;
                String flat = String.valueOf(component.getClass()
                        .getMethod("flattenToShortString").invoke(component));
                out.add(flat + " " + (pid != null ? pid : 0) + " "
                        + (process != null ? process : ""));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    // ---- Phase 2.3: external transfer paths, clipboard, package uid ----

    /**
     * Host-visible transfer directory: the host app's external files dir plus
     * {@code /vshizuku-transfer}. The external files dir is the one location
     * an adb host can reach without container-private storage permissions.
     */
    private static File externalTransferRoot() {
        try {
            Class<?> core = Class.forName("top.niunaijun.blackbox.BlackBoxCore");
            Object context = core.getMethod("getContext").invoke(null);
            if (context == null) return null;
            // Resolve the method on the public Context type: runtime classes
            // such as ContextImpl may not be public, which would make a
            // reflective invoke on context.getClass() fail access checks.
            Object dir = Class.forName("android.content.Context")
                    .getMethod("getExternalFilesDir", String.class)
                    .invoke(context, new Object[]{null});
            if (!(dir instanceof File)) return null;
            return new File((File) dir, TRANSFER_DIR);
        } catch (Throwable t) {
            VirtualDiagnostics.log("external transfer root unavailable: " + t);
            return null;
        }
    }

    private static String stripShellTransferPrefix(String path, String prefix) {
        if (path.equals(prefix)) return "";
        if (path.startsWith(prefix + "/")) return path.substring(prefix.length() + 1);
        return null;
    }

    @Override
    public String resolveExternalPath(String requestingPackage, String path) {
        if (path == null || path.isEmpty()) return null;
        File root = externalTransferRoot();
        if (root == null) return null;
        try {
            File canonicalRoot = root.getCanonicalFile();
            String value = path;
            File candidate = null;
            if (value.startsWith("external:")) {
                String rest = value.substring("external:".length());
                if (rest.isEmpty()) return null;
                if (rest.startsWith("/")) {
                    value = rest;
                } else {
                    candidate = new File(canonicalRoot, rest);
                }
            }
            if (candidate == null) {
                String rest = stripShellTransferPrefix(value, TRANSFER_SHELL_ROOT);
                if (rest == null) {
                    rest = stripShellTransferPrefix(value,
                            "/storage/emulated/0/vshizuku-transfer");
                }
                if (rest == null) {
                    rest = stripShellTransferPrefix(value,
                            "/mnt/sdcard/vshizuku-transfer");
                }
                if (rest == null) {
                    rest = stripShellTransferPrefix(value,
                            "/storage/self/primary/vshizuku-transfer");
                }
                if (rest != null) {
                    candidate = rest.isEmpty()
                            ? canonicalRoot : new File(canonicalRoot, rest);
                } else if (value.startsWith("/")) {
                    // Absolute real path (the actual transfer root prefix) or
                    // an unrelated absolute path, rejected by containment.
                    candidate = new File(value);
                } else {
                    candidate = new File(canonicalRoot, value);
                }
            }
            File canonicalTarget = candidate.getCanonicalFile();
            String rootPath = canonicalRoot.getPath();
            String targetPath = canonicalTarget.getPath();
            if (!(targetPath.equals(rootPath)
                    || targetPath.startsWith(rootPath + File.separator))) {
                return null;
            }
            return canonicalTarget.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public String displayExternalPath(String requestingPackage, String containerPath) {
        if (containerPath == null || containerPath.isEmpty()) return containerPath;
        File root = externalTransferRoot();
        if (root == null) return containerPath;
        try {
            File canonicalRoot = root.getCanonicalFile();
            File canonicalTarget = new File(containerPath).getCanonicalFile();
            String rootPath = canonicalRoot.getPath();
            String targetPath = canonicalTarget.getPath();
            if (targetPath.equals(rootPath)) return TRANSFER_SHELL_ROOT;
            String prefix = rootPath + File.separator;
            if (targetPath.startsWith(prefix)) {
                String relative = targetPath.substring(prefix.length())
                        .replace(File.separatorChar, '/');
                return TRANSFER_SHELL_ROOT + "/" + relative;
            }
        } catch (Throwable ignored) {
        }
        return containerPath;
    }

    @Override
    public String getClipboardText(String requestingPackage) {
        if (requestingPackage == null || requestingPackage.isEmpty()) return null;
        Object result = staticCall(VIRTUAL_CLIPBOARD, "read",
                new Class<?>[]{String.class, int.class},
                requestingPackage, userId);
        return result instanceof String ? (String) result : null;
    }

    @Override
    public boolean setClipboardText(String requestingPackage, String text) {
        if (requestingPackage == null || requestingPackage.isEmpty()) return false;
        String value = text == null ? "" : text;
        if (value.isEmpty()) {
            staticCall(VIRTUAL_CLIPBOARD, "clear",
                    new Class<?>[]{String.class, int.class},
                    requestingPackage, userId);
        } else {
            staticCall(VIRTUAL_CLIPBOARD, "write",
                    new Class<?>[]{String.class, int.class, String.class},
                    requestingPackage, userId, value);
        }
        // VirtualClipboard.write/clear swallow I/O errors; verify the result
        // through the same read path the getter uses.
        Object read = staticCall(VIRTUAL_CLIPBOARD, "read",
                new Class<?>[]{String.class, int.class},
                requestingPackage, userId);
        return read instanceof String && value.equals(read);
    }

    @Override
    public int getPackageUid(String requestingPackage, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) return -1;
        try {
            Object pm = call("getBPackageManager", new Class<?>[0]);
            if (pm == null) return -1;
            Object uid = pm.getClass().getMethod("getAppId", String.class)
                    .invoke(pm, targetPackage);
            return uid instanceof Number ? ((Number) uid).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }
}
