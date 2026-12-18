package dev.injectadb.integration;

import dev.injectadb.api.VirtualContainer;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.debug.DebugAgentRegistry;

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
