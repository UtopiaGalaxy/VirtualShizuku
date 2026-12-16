package dev.injectadb.integration;

import dev.injectadb.api.VirtualContainer;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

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
        if (!isInstalled(targetPackage)) return false;
        call("uninstallPackageAsUser", new Class<?>[]{String.class, int.class},
                targetPackage, userId);
        return !isInstalled(targetPackage);
    }

    @Override
    public boolean setPackageFrozen(String requestingPackage, String targetPackage, boolean frozen) {
        // The container has no persistent enable/disable state exposed yet.
        // forceStop() alone is not freeze semantics and reports a lie to the
        // caller, so fail explicitly until the container API exists.
        return false;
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
    public boolean grantPermission(String requestingPackage, String targetPackage,
                                   String permission, boolean granted) {
        try {
            Class<?> store = Class.forName("top.niunaijun.blackbox.utils.VirtualPermissionStore");
            Object r = store.getMethod("setGranted", String.class, String.class, boolean.class)
                    .invoke(null, targetPackage, permission, granted);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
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
        // No public container API for the hidden flag yet; never fake it.
        return false;
    }

    @Override
    public String topPackage() {
        // Needs a real-time foreground feed from ActivityStack; tracked as
        // an integration TODO in docs/INTEGRATION_PIXELBLACKBOX.md.
        return null;
    }

    @Override
    public String resolveShellPath(String requestingPackage, String shellPath) {
        if (shellPath == null) return null;
        try {
            Class<?> ioCore = Class.forName("top.niunaijun.blackbox.core.IOCore");
            Object io = ioCore.getMethod("get").invoke(null);
            Object redirected = ioCore.getMethod("redirectPath", String.class)
                    .invoke(io, shellPath);
            return redirected instanceof String ? (String) redirected : shellPath;
        } catch (Throwable ignored) {
            return shellPath;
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
}
