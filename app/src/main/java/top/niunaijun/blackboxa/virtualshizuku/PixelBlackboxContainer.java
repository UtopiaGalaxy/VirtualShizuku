package top.niunaijun.blackboxa.virtualshizuku;

import dev.injectadb.api.VirtualContainer;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Step 4 integration adapter: VirtualContainer backed by PixelBlackbox's
 * BlackBoxCore. Reflection is deliberate for bring-up so InjectADB builds
 * without a PixelBlackbox artifact; the integration build can replace this
 * with direct calls once the module is wired into the PixelBlackbox Gradle
 * build. Method names are from the Phase 0 audit of develop.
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

    @Override
    @SuppressWarnings("unchecked")
    public List<String> listVirtualPackages(String requestingPackage) {
        Object result = call("getInstalledPackages",
                new Class<?>[]{int.class, int.class}, 0, userId);
        List<String> out = new ArrayList<>();
        if (result instanceof List) {
            for (Object info : (List<Object>) result) {
                try {
                    out.add((String) info.getClass().getField("packageName").get(info));
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    @Override
    public boolean installPackage(String requestingPackage, String apkPath) {
        Object r = call("installPackageAsUser",
                new Class<?>[]{String.class, int.class}, apkPath, userId);
        return Boolean.TRUE.equals(r) || r != null;
    }

    @Override
    public boolean uninstallPackage(String requestingPackage, String targetPackage) {
        Object r = call("uninstallPackageAsUser",
                new Class<?>[]{String.class, int.class}, targetPackage, userId);
        return Boolean.TRUE.equals(r) || r != null;
    }

    @Override
    public boolean setPackageFrozen(String requestingPackage, String targetPackage, boolean frozen) {
        // Freeze = force-stop + hide from launcher; exact policy is the
        // integration build's call. Bring-up: force-stop when freezing.
        if (frozen) forceStop(requestingPackage, targetPackage);
        return true;
    }

    @Override
    public boolean forceStop(String requestingPackage, String targetPackage) {
        call("stopPackage", new Class<?>[]{String.class, int.class}, targetPackage, userId);
        return true;
    }

    @Override
    public boolean clearPackageData(String requestingPackage, String targetPackage) {
        call("clearPackage", new Class<?>[]{String.class, int.class}, targetPackage, userId);
        return true;
    }

    @Override
    public boolean startActivity(String requestingPackage, String targetPackage, String activityClass) {
        Object r = call("launchApk", new Class<?>[]{String.class, int.class}, targetPackage, userId);
        return r != null;
    }

    @Override
    public String topPackage() {
        // Needs a real-time foreground feed from ActivityStack; tracked as
        // an integration TODO in docs/INTEGRATION_PIXELBLACKBOX.md.
        return null;
    }

    @Override
    public String resolveShellPath(String requestingPackage, String shellPath) {
        return shellPath;
    }

    @Override public List<String> runningProcesses() {
        List<String> out = new ArrayList<>();
        try {
            Object am = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("getBActivityManager").invoke(null);
            Object info = am.getClass().getMethod("getRunningAppProcesses", String.class, int.class)
                    .invoke(am, "", userId);
            List<?> list = (List<?>) info.getClass().getField("mAppProcessInfoList").get(info);
            for (Object proc : list) {
                Class<?> c = proc.getClass();
                out.add(c.getField("pid").getInt(proc) + " " + c.getField("uid").getInt(proc)
                        + " " + c.getField("processName").get(proc));
            }
        } catch (Exception ignored) {}
        return out;
    }

    @Override public List<String> runningServices() {
        List<String> out = new ArrayList<>();
        try {
            Object am = Class.forName("top.niunaijun.blackbox.BlackBoxCore")
                    .getMethod("getBActivityManager").invoke(null);
            Object info = am.getClass().getMethod("getRunningServices", String.class, int.class)
                    .invoke(am, "", userId);
            List<?> list = (List<?>) info.getClass().getField("mRunningServiceInfoList").get(info);
            for (Object svc : list) {
                Class<?> c = svc.getClass();
                Object component = c.getField("service").get(svc);
                String flat = (String) component.getClass().getMethod("flattenToShortString").invoke(component);
                out.add(flat + " " + c.getField("pid").getInt(svc) + " " + c.getField("process").get(svc));
            }
        } catch (Exception ignored) {}
        return out;
    }
}
