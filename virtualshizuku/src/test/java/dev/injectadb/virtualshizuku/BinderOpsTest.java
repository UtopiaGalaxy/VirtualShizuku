package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter.Descriptors;
import dev.injectadb.virtualshizuku.service.VirtualBinderOperations;
import dev.injectadb.virtualshizuku.service.VirtualBinderOperations.Result;
import dev.injectadb.virtualshizuku.service.VirtualClipboardService;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure-Java tests for phase 2.3 Binder operations: package manager writes,
 * activity scheduling, display/rotation settings, AppOps writes, clipboard,
 * input injection and capability mapping. No Android SDK required.
 */
public final class BinderOpsTest {
    static int failures = 0;

    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    static class FakeContainer implements VirtualContainer {
        final List<String> packages = new ArrayList<>(
                Arrays.asList("com.example.a", "com.example.b"));
        final Set<String> frozen = new HashSet<>();
        final Set<String> hidden = new HashSet<>();
        final List<String> forceStopped = new ArrayList<>();
        final Map<String, List<String>> requested = new HashMap<>();
        final Set<String> grants = new HashSet<>();
        final Map<String, Map<String, String>> appOps = new HashMap<>();
        final Map<String, Integer> uids = new HashMap<>();
        final List<String> log = new ArrayList<>();

        FakeContainer() {
            requested.put("com.example.a",
                    Collections.singletonList("android.permission.CAMERA"));
            requested.put("com.example.b", new ArrayList<>());
            uids.put("com.example.a", 10001);
            uids.put("com.example.b", 10002);
        }

        public List<String> listVirtualPackages(String p) {
            return new ArrayList<>(packages);
        }

        public boolean installPackage(String p, String apk) {
            return false;
        }

        public boolean setPackageFrozen(String p, String t, boolean f) {
            if (!packages.contains(t)) return false;
            if (f) frozen.add(t); else frozen.remove(t);
            log.add("frozen:" + t + ":" + f);
            return true;
        }

        public boolean forceStop(String p, String t) {
            if (!packages.contains(t)) return false;
            forceStopped.add(t);
            log.add("forceStop:" + t);
            return true;
        }

        public boolean startActivity(String p, String t, String a) {
            log.add("start:" + t + ":" + a);
            return packages.contains(t);
        }

        public String topPackage() {
            return null;
        }

        public String resolveShellPath(String p, String path) {
            return path;
        }

        public boolean isPackageInstalled(String p, String t) {
            return packages.contains(t);
        }

        public PackageState packageState(String p, String t) {
            if (!packages.contains(t)) return new PackageState(false, false, false);
            return new PackageState(true, !frozen.contains(t), hidden.contains(t));
        }

        public boolean setPackageHidden(String p, String t, boolean h) {
            if (!packages.contains(t)) return false;
            if (h) hidden.add(t); else hidden.remove(t);
            log.add("hidden:" + t + ":" + h);
            return true;
        }

        public List<String> requestedPermissions(String p, String t) {
            return requested.get(t);
        }

        public boolean grantPermission(String p, String t, String perm, boolean granted) {
            if (!packages.contains(t)) return false;
            List<String> list = requested.get(t);
            if (list != null && !list.contains(perm)) return false;
            if (granted) grants.add(t + "|" + perm); else grants.remove(t + "|" + perm);
            log.add("grant:" + t + ":" + perm + ":" + granted);
            return true;
        }

        public boolean setAppOp(String p, String t, String op, String mode) {
            if (!packages.contains(t)) return false;
            Map<String, String> ops = appOps.get(t);
            if (ops == null) {
                ops = new TreeMap<>();
                appOps.put(t, ops);
            }
            ops.put(op, mode);
            log.add("appop:" + t + ":" + op + ":" + mode);
            return true;
        }

        public String getAppOps(String p, String t) {
            if (!packages.contains(t)) return null;
            Map<String, String> ops = appOps.get(t);
            if (ops == null || ops.isEmpty()) return "";
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> e : ops.entrySet()) {
                out.append(e.getKey()).append(": ").append(e.getValue()).append("\n");
            }
            return out.toString();
        }

        public boolean resetAppOp(String p, String t, String op) {
            if (!packages.contains(t)) return false;
            Map<String, String> ops = appOps.get(t);
            if (ops == null) return true;
            if (op == null) {
                ops.clear();
            } else {
                ops.remove(op);
            }
            log.add("appop-reset:" + t + ":" + op);
            return true;
        }

        public int getPackageUid(String p, String t) {
            Integer uid = uids.get(t);
            return uid != null ? uid : -1;
        }
    }

    /** Adds the container-backed clipboard methods (PixelBox/Bcore behavior). */
    static final class BackedContainer extends FakeContainer {
        final Map<String, String> clipboard = new HashMap<>();

        @Override
        public String getClipboardText(String requestingPackage) {
            return clipboard.getOrDefault(requestingPackage, "");
        }

        @Override
        public boolean setClipboardText(String requestingPackage, String text) {
            clipboard.put(requestingPackage, text);
            return true;
        }
    }

    static final class FakeDevice implements VirtualShell.DeviceSink {
        final List<String> inputCalls = new ArrayList<>();
        boolean fail;

        @Override
        public ShellCommandHandler.ShellResult input(String[] args) {
            inputCalls.add(String.join(",", args));
            return fail ? ShellCommandHandler.ShellResult.error("inject failed\n")
                    : ShellCommandHandler.ShellResult.ok("");
        }

        @Override
        public ShellCommandHandler.ShellResult screencap(String[] args) {
            return ShellCommandHandler.ShellResult.error("unsupported\n");
        }

        @Override
        public ShellCommandHandler.ShellResult uiDump(String[] args) {
            return ShellCommandHandler.ShellResult.error("unsupported\n");
        }
    }

    static final PolicyEngine ALLOW_ALL = new PolicyEngine() {
        @Override public Decision check(String p, Capability c, String d) {
            return Decision.ALLOW;
        }
        @Override public void audit(String p, Capability c, String d, Decision dec) {}
    };

    static final VirtualBinderOperations.OpNameResolver RESOLVER = code -> {
        switch (code) {
            case 1: return "android:camera";
            case 2: return "android:record_audio";
            default: return null;
        }
    };

    static final String REQ = "com.example.a";

    static final class FakeItem {
        final String text;
        final String uri;
        final String html;

        FakeItem(String text, String uri, String html) {
            this.text = text;
            this.uri = uri;
            this.html = html;
        }

        public CharSequence getText() { return text; }
        public Object getUri() { return uri; }
        public String getHtmlText() { return html; }
    }

    static final class FakeClip {
        final List<FakeItem> items = new ArrayList<>();

        FakeClip(FakeItem... values) {
            items.addAll(Arrays.asList(values));
        }

        public int getItemCount() { return items.size(); }
        public FakeItem getItemAt(int index) { return items.get(index); }
    }

    static final class FakeKeyEvent {
        final int action;
        final int keyCode;

        FakeKeyEvent(int action, int keyCode) {
            this.action = action;
            this.keyCode = keyCode;
        }

        public int getAction() { return action; }
        public int getKeyCode() { return keyCode; }
    }

    static final class FakeMotionEvent {
        final int action;
        final int x;
        final int y;

        FakeMotionEvent(int action, int x, int y) {
            this.action = action;
            this.x = x;
            this.y = y;
        }

        public int getActionMasked() { return action; }
        public int getX() { return x; }
        public int getY() { return y; }
    }

    public static final class FakeComponent {
        final String pkg;
        final String cls;

        public FakeComponent(String pkg, String cls) {
            this.pkg = pkg;
            this.cls = cls;
        }

        public String getPackageName() { return pkg; }
        public String getClassName() { return cls; }
    }

    public static final class FakeIntent {
        final String pkg;
        final FakeComponent component;

        public FakeIntent(String pkg, String cls) {
            this.pkg = pkg;
            this.component = new FakeComponent(pkg, cls);
        }

        public FakeComponent getComponent() { return component; }
        public String getPackage() { return pkg; }
    }

    static boolean ok(Result r) {
        return r != null && r.handled && r.error == null;
    }

    static boolean failed(Result r) {
        return r != null && r.handled && r.error != null;
    }

    static void okCase(String name, Result r, Object expected) {
        boolean pass = ok(r) && (expected == null
                ? r.value == null : expected.equals(r.value));
        check(name, pass);
        if (!pass && r != null) {
            System.out.println("    handled=" + r.handled + " value=" + r.value
                    + " error=" + r.error);
        }
    }

    static void errorCase(String name, Result r) {
        check(name, failed(r));
        if (r != null && r.error == null) {
            System.out.println("    expected error, got value=" + r.value);
        }
    }

    static void unhandledCase(String name, Result r) {
        check(name, r != null && !r.handled);
    }

    public static void main(String[] args) {
        capabilities();
        packageManager();
        activityManager();
        windowManager();
        appOps();
        clipboard();
        input();
        unknownMethods();
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }

    static void capabilities() {
        BackedContainer container = new BackedContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);

        check("cap pms set enabled -> PACKAGE_FREEZE",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER,
                        "setApplicationEnabledSetting") == Capability.PACKAGE_FREEZE);
        check("cap pms get enabled -> PACKAGE_VISIBILITY",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER,
                        "getApplicationEnabledSetting") == Capability.PACKAGE_VISIBILITY);
        check("cap pms set hidden -> PACKAGE_FREEZE",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER,
                        "setApplicationHiddenSettingAsUser") == Capability.PACKAGE_FREEZE);
        check("cap pms suspend -> PACKAGE_FREEZE",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER,
                        "setPackagesSuspendedAsUser") == Capability.PACKAGE_FREEZE);
        check("cap pms grant -> PACKAGE_FREEZE",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER,
                        "grantRuntimePermission") == Capability.PACKAGE_FREEZE);
        check("cap pms proxy read not intercepted",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER, "getPackageInfo") == null);
        check("cap ams forceStop -> APP_SCHEDULING",
                ops.capabilityFor(Descriptors.ACTIVITY_MANAGER, "forceStopPackage")
                        == Capability.APP_SCHEDULING);
        check("cap ams startActivityAsUser -> APP_SCHEDULING",
                ops.capabilityFor(Descriptors.ACTIVITY_MANAGER,
                        "startActivityAsUser") == Capability.APP_SCHEDULING);
        check("cap wms display -> SETTINGS_WRITE",
                ops.capabilityFor(Descriptors.WINDOW_MANAGER, "setForcedDisplaySize")
                        == Capability.SETTINGS_WRITE);
        check("cap input -> INPUT_INJECTION",
                ops.capabilityFor(Descriptors.INPUT_MANAGER, "injectInputEvent")
                        == Capability.INPUT_INJECTION);
        check("cap clipboard -> CLIPBOARD",
                ops.capabilityFor(Descriptors.CLIPBOARD, "setPrimaryClip")
                        == Capability.CLIPBOARD);
        check("cap appops write -> APP_OPS_WRITE",
                ops.capabilityFor(Descriptors.APP_OPS, "setMode")
                        == Capability.APP_OPS_WRITE);
        check("cap appops proxy read not intercepted",
                ops.capabilityFor(Descriptors.APP_OPS, "checkOperation") == null);
        check("cap unknown method null",
                ops.capabilityFor(Descriptors.PACKAGE_MANAGER, "noSuchMethod") == null);
        check("cap unknown descriptor null",
                ops.capabilityFor("android.os.IPowerManager", "reboot") == null);
    }

    static void packageManager() {
        FakeContainer container = new FakeContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);
        String d = Descriptors.PACKAGE_MANAGER;

        okCase("pm set enabled state=2 disables",
                ops.handle(REQ, d, "setApplicationEnabledSetting",
                        new Object[]{"com.example.a", 2, 0, 0, "com.caller"}),
                null);
        check("pm set enabled froze package", container.frozen.contains("com.example.a"));
        okCase("pm get enabled returns disabled-user",
                ops.handle(REQ, d, "getApplicationEnabledSetting",
                        new Object[]{"com.example.a", 0}),
                3);
        okCase("pm set enabled state=1 enables",
                ops.handle(REQ, d, "setApplicationEnabledSetting",
                        new Object[]{"com.example.a", 1, 0, 0, "com.caller"}),
                null);
        check("pm set enabled unfroze package", !container.frozen.contains("com.example.a"));
        okCase("pm get enabled returns enabled",
                ops.handle(REQ, d, "getApplicationEnabledSetting",
                        new Object[]{"com.example.a", 0}),
                1);
        okCase("pm get enabled android returns enabled",
                ops.handle(REQ, d, "getApplicationEnabledSetting",
                        new Object[]{"android", 0}),
                1);

        errorCase("pm set enabled unknown rejected",
                ops.handle(REQ, d, "setApplicationEnabledSetting",
                        new Object[]{"com.nope", 2, 0, 0, "c"}));
        errorCase("pm set enabled android rejected",
                ops.handle(REQ, d, "setApplicationEnabledSetting",
                        new Object[]{"android", 2, 0, 0, "c"}));
        errorCase("pm set enabled bad state rejected",
                ops.handle(REQ, d, "setApplicationEnabledSetting",
                        new Object[]{"com.example.a", 9, 0, 0, "c"}));
        errorCase("pm set enabled bad user rejected",
                ops.handle(REQ, d, "setApplicationEnabledSetting",
                        new Object[]{"com.example.a", 2, 0, 5, "c"}));
        errorCase("pm get enabled unknown rejected",
                ops.handle(REQ, d, "getApplicationEnabledSetting",
                        new Object[]{"com.nope", 0}));

        okCase("pm hide package returns true",
                ops.handle(REQ, d, "setApplicationHiddenSettingAsUser",
                        new Object[]{"com.example.a", true, 0}),
                Boolean.TRUE);
        check("pm hide stored", container.hidden.contains("com.example.a"));
        okCase("pm get hidden returns true",
                ops.handle(REQ, d, "getApplicationHiddenSettingAsUser",
                        new Object[]{"com.example.a", 0}),
                Boolean.TRUE);
        okCase("pm unhide package",
                ops.handle(REQ, d, "setApplicationHiddenSettingAsUser",
                        new Object[]{"com.example.a", false, 0}),
                Boolean.TRUE);
        okCase("pm get hidden returns false",
                ops.handle(REQ, d, "getApplicationHiddenSettingAsUser",
                        new Object[]{"com.example.a", 0}),
                Boolean.FALSE);
        errorCase("pm hide unknown rejected",
                ops.handle(REQ, d, "setApplicationHiddenSettingAsUser",
                        new Object[]{"com.nope", true, 0}));
        errorCase("pm hide android rejected",
                ops.handle(REQ, d, "setApplicationHiddenSettingAsUser",
                        new Object[]{"android", true, 0}));
        errorCase("pm get hidden unknown rejected",
                ops.handle(REQ, d, "getApplicationHiddenSettingAsUser",
                        new Object[]{"com.nope", 0}));

        Result suspend = ops.handle(REQ, d, "setPackagesSuspendedAsUser",
                new Object[]{new String[]{"com.example.a", "com.example.b",
                        "com.nope", "android"}, true, null, null, null,
                        "com.caller", 0});
        check("pm suspend returns failed array",
                ok(suspend) && suspend.value instanceof String[]
                        && Arrays.equals((String[]) suspend.value,
                        new String[]{"com.nope", "android"}));
        check("pm suspend freezes valid packages",
                container.frozen.contains("com.example.a")
                        && container.frozen.contains("com.example.b"));
        okCase("pm is suspended a true",
                ops.handle(REQ, d, "isPackageSuspendedForUser",
                        new Object[]{"com.example.a", 0}),
                Boolean.TRUE);
        okCase("pm is suspended b true",
                ops.handle(REQ, d, "isPackageSuspendedForUser",
                        new Object[]{"com.example.b", 0}),
                Boolean.TRUE);
        okCase("pm is suspended unknown false",
                ops.handle(REQ, d, "isPackageSuspendedForUser",
                        new Object[]{"com.nope", 0}),
                Boolean.FALSE);
        okCase("pm is suspended android false",
                ops.handle(REQ, d, "isPackageSuspendedForUser",
                        new Object[]{"android", 0}),
                Boolean.FALSE);
        Result unsuspend = ops.handle(REQ, d, "setPackagesSuspendedAsUser",
                new Object[]{new String[]{"com.example.a", "com.example.b"},
                        false, null, null, null, "com.caller", 0});
        check("pm unsuspend returns empty failed array",
                ok(unsuspend) && unsuspend.value instanceof String[]
                        && ((String[]) unsuspend.value).length == 0);
        check("pm unsuspend clears frozen",
                !container.frozen.contains("com.example.a")
                        && !container.frozen.contains("com.example.b"));
        okCase("pm is suspended after unsuspend false",
                ops.handle(REQ, d, "isPackageSuspendedForUser",
                        new Object[]{"com.example.a", 0}),
                Boolean.FALSE);

        container.forceStopped.clear();
        okCase("pm stopped true forceStops",
                ops.handle(REQ, d, "setPackageStoppedState",
                        new Object[]{"com.example.a", true, 0}),
                null);
        check("pm stopped invoked forceStop",
                container.forceStopped.contains("com.example.a"));
        container.forceStopped.clear();
        okCase("pm stopped false is no-op",
                ops.handle(REQ, d, "setPackageStoppedState",
                        new Object[]{"com.example.a", false, 0}),
                null);
        check("pm stopped false did not forceStop", container.forceStopped.isEmpty());
        errorCase("pm stopped unknown rejected",
                ops.handle(REQ, d, "setPackageStoppedState",
                        new Object[]{"com.nope", true, 0}));
        errorCase("pm stopped android rejected",
                ops.handle(REQ, d, "setPackageStoppedState",
                        new Object[]{"android", true, 0}));

        okCase("pm grant requested permission",
                ops.handle(REQ, d, "grantRuntimePermission",
                        new Object[]{"com.example.a", "android.permission.CAMERA", 0}),
                null);
        check("pm grant recorded",
                container.grants.contains("com.example.a|android.permission.CAMERA"));
        errorCase("pm grant unrequested permission rejected",
                ops.handle(REQ, d, "grantRuntimePermission",
                        new Object[]{"com.example.a", "android.permission.RECORD_AUDIO", 0}));
        errorCase("pm grant unknown package rejected",
                ops.handle(REQ, d, "grantRuntimePermission",
                        new Object[]{"com.nope", "android.permission.CAMERA", 0}));
        errorCase("pm grant android rejected",
                ops.handle(REQ, d, "grantRuntimePermission",
                        new Object[]{"android", "android.permission.CAMERA", 0}));
        okCase("pm revoke 3 args",
                ops.handle(REQ, d, "revokeRuntimePermission",
                        new Object[]{"com.example.a", "android.permission.CAMERA", 0}),
                null);
        check("pm revoke cleared",
                !container.grants.contains("com.example.a|android.permission.CAMERA"));
        okCase("pm grant again",
                ops.handle(REQ, d, "grantRuntimePermission",
                        new Object[]{"com.example.a", "android.permission.CAMERA", 0}),
                null);
        okCase("pm revoke 4 args with reason",
                ops.handle(REQ, d, "revokeRuntimePermission",
                        new Object[]{"com.example.a", "android.permission.CAMERA", 0,
                                "policy"}),
                null);
        check("pm revoke 4 args cleared",
                !container.grants.contains("com.example.a|android.permission.CAMERA"));
    }

    static void activityManager() {
        FakeContainer container = new FakeContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);
        String d = Descriptors.ACTIVITY_MANAGER;

        okCase("am forceStopPackage",
                ops.handle(REQ, d, "forceStopPackage",
                        new Object[]{"com.example.a", 0}),
                null);
        check("am forceStopPackage invoked", container.forceStopped.contains("com.example.a"));
        errorCase("am forceStopPackage unknown rejected",
                ops.handle(REQ, d, "forceStopPackage", new Object[]{"com.nope", 0}));
        errorCase("am forceStopPackage android rejected",
                ops.handle(REQ, d, "forceStopPackage", new Object[]{"android", 0}));

        container.forceStopped.clear();
        okCase("am forceStopPackageEvenWhenStopping",
                ops.handle(REQ, d, "forceStopPackageEvenWhenStopping",
                        new Object[]{"com.example.b", 0}),
                null);
        check("am forceStopPackageEvenWhenStopping invoked",
                container.forceStopped.contains("com.example.b"));

        container.forceStopped.clear();
        okCase("am killBackgroundProcesses",
                ops.handle(REQ, d, "killBackgroundProcesses",
                        new Object[]{"com.example.a", 0}),
                null);
        check("am killBackgroundProcesses invoked",
                container.forceStopped.contains("com.example.a"));
        errorCase("am killBackgroundProcesses unknown rejected",
                ops.handle(REQ, d, "killBackgroundProcesses", new Object[]{"com.nope", 0}));

        container.forceStopped.clear();
        okCase("am killApplicationProcess strips process suffix",
                ops.handle(REQ, d, "killApplicationProcess",
                        new Object[]{"com.example.a:remote", 10001}),
                null);
        check("am killApplicationProcess invoked base",
                container.forceStopped.contains("com.example.a"));
        errorCase("am killApplicationProcess unknown rejected",
                ops.handle(REQ, d, "killApplicationProcess",
                        new Object[]{"com.nope:remote", 10009}));

        container.forceStopped.clear();
        okCase("am killApplication 4 args",
                ops.handle(REQ, d, "killApplication",
                        new Object[]{"com.example.b", 10002, 0, "reason"}),
                null);
        check("am killApplication 4 args invoked", container.forceStopped.contains("com.example.b"));
        container.forceStopped.clear();
        okCase("am killApplication 5 args",
                ops.handle(REQ, d, "killApplication",
                        new Object[]{"com.example.b", 10002, 0, "reason", 1}),
                null);
        check("am killApplication 5 args invoked", container.forceStopped.contains("com.example.b"));
        errorCase("am killApplication unknown rejected",
                ops.handle(REQ, d, "killApplication",
                        new Object[]{"com.nope", 10099, 0, "reason"}));

        container.forceStopped.clear();
        okCase("am killUid resolves packages",
                ops.handle(REQ, d, "killUid", new Object[]{10001, 0, "reason"}),
                null);
        check("am killUid invoked package", container.forceStopped.contains("com.example.a"));
        errorCase("am killUid unknown rejected",
                ops.handle(REQ, d, "killUid", new Object[]{555, 0, "reason"}));

        container.forceStopped.clear();
        okCase("am killAllBackgroundProcesses",
                ops.handle(REQ, d, "killAllBackgroundProcesses", new Object[0]),
                null);
        check("am killAllBackgroundProcesses stopped all non-system",
                container.forceStopped.contains("com.example.a")
                        && container.forceStopped.contains("com.example.b")
                        && !container.forceStopped.contains("android"));

        container.log.clear();
        okCase("am startActivityAsUser launches component",
                ops.handle(REQ, d, "startActivityAsUser",
                        new Object[]{null, "com.android.shell",
                                new FakeIntent("com.example.a", "com.example.a.Main"),
                                "com.example.a", null, null, 0, 0, null, null, 0}),
                0);
        check("am startActivityAsUser invoked container",
                container.log.contains("start:com.example.a:com.example.a.Main"));
        errorCase("am startActivityAsUser unknown package rejected",
                ops.handle(REQ, d, "startActivityAsUser",
                        new Object[]{null, "com.android.shell",
                                new FakeIntent("com.nope", "com.nope.Main"),
                                "com.nope", null, null, 0, 0, null, null, 0}));
        errorCase("am startActivityAsUser missing intent rejected",
                ops.handle(REQ, d, "startActivityAsUser",
                        new Object[]{null, "com.android.shell"}));

        check("packagesForUid a",
                services.packages.packagesForUid(REQ, 10001)
                        .equals(Collections.singletonList("com.example.a")));
        check("packagesForUid b",
                services.packages.packagesForUid(REQ, 10002)
                        .equals(Collections.singletonList("com.example.b")));
        check("packagesForUid unknown empty",
                services.packages.packagesForUid(REQ, 555).isEmpty());
    }

    static void windowManager() {
        BackedContainer container = new BackedContainer();
        FakeDevice device = new FakeDevice();
        VirtualShell shell = new VirtualShell(container, ALLOW_ALL, device);
        VirtualSystemServices services = shell.services();
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);
        String d = Descriptors.WINDOW_MANAGER;

        okCase("wms setForcedDisplaySize",
                ops.handle(REQ, d, "setForcedDisplaySize", new Object[]{0, 720, 1280}),
                null);
        check("wms override size stored",
                "720x1280".equals(services.display.overrideSize()));
        errorCase("wms setForcedDisplaySize non-zero display rejected",
                ops.handle(REQ, d, "setForcedDisplaySize", new Object[]{1, 720, 1280}));
        errorCase("wms setForcedDisplaySize zero rejected",
                ops.handle(REQ, d, "setForcedDisplaySize", new Object[]{0, 0, 1280}));
        okCase("wms clearForcedDisplaySize",
                ops.handle(REQ, d, "clearForcedDisplaySize", new Object[]{0}), null);
        check("wms override size cleared", services.display.overrideSize() == null);
        errorCase("wms clearForcedDisplaySize non-zero rejected",
                ops.handle(REQ, d, "clearForcedDisplaySize", new Object[]{2}));

        okCase("wms setForcedDisplayDensityForUser",
                ops.handle(REQ, d, "setForcedDisplayDensityForUser",
                        new Object[]{0, 320, 0}),
                null);
        check("wms override density stored",
                Integer.valueOf(320).equals(services.display.overrideDensity()));
        errorCase("wms setForcedDisplayDensityForUser zero density rejected",
                ops.handle(REQ, d, "setForcedDisplayDensityForUser",
                        new Object[]{0, 0, 0}));
        errorCase("wms setForcedDisplayDensityForUser display rejected",
                ops.handle(REQ, d, "setForcedDisplayDensityForUser",
                        new Object[]{3, 320, 0}));
        okCase("wms clearForcedDisplayDensityForUser",
                ops.handle(REQ, d, "clearForcedDisplayDensityForUser",
                        new Object[]{0, 0}),
                null);
        check("wms override density cleared", services.display.overrideDensity() == null);
        okCase("wms getBaseDisplayDensity",
                ops.handle(REQ, d, "getBaseDisplayDensity", new Object[]{0}),
                services.display.physicalDensity());
        errorCase("wms getBaseDisplayDensity non-zero rejected",
                ops.handle(REQ, d, "getBaseDisplayDensity", new Object[]{1}));

        okCase("wms freezeRotation 1",
                ops.handle(REQ, d, "freezeRotation", new Object[]{1}), null);
        check("wms freezeRotation stored rotation/frozen",
                services.display.rotation() == 1 && services.display.isRotationFrozen());
        okCase("wms getDefaultDisplayRotation returns frozen rotation",
                ops.handle(REQ, d, "getDefaultDisplayRotation", new Object[0]), 1);
        okCase("wms isRotationFrozen true",
                ops.handle(REQ, d, "isRotationFrozen", new Object[0]), Boolean.TRUE);
        okCase("wms isDisplayRotationFrozen 0 true",
                ops.handle(REQ, d, "isDisplayRotationFrozen", new Object[]{0}),
                Boolean.TRUE);
        errorCase("wms isDisplayRotationFrozen non-zero rejected",
                ops.handle(REQ, d, "isDisplayRotationFrozen", new Object[]{1}));
        okCase("wms freezeRotation -1 keeps current",
                ops.handle(REQ, d, "freezeRotation", new Object[]{-1}), null);
        check("wms rotation unchanged after -1",
                services.display.rotation() == 1 && services.display.isRotationFrozen());
        errorCase("wms freezeRotation invalid rejected",
                ops.handle(REQ, d, "freezeRotation", new Object[]{4}));
        okCase("wms thawRotation",
                ops.handle(REQ, d, "thawRotation", new Object[0]), null);
        check("wms thaw cleared frozen",
                !services.display.isRotationFrozen() && services.display.rotation() == 1);
        okCase("wms isRotationFrozen false",
                ops.handle(REQ, d, "isRotationFrozen", new Object[0]), Boolean.FALSE);
        okCase("wms freezeDisplayRotation 0,2",
                ops.handle(REQ, d, "freezeDisplayRotation", new Object[]{0, 2}), null);
        check("wms freezeDisplayRotation stored",
                services.display.rotation() == 2 && services.display.isRotationFrozen());
        errorCase("wms freezeDisplayRotation display 1 rejected",
                ops.handle(REQ, d, "freezeDisplayRotation", new Object[]{1, 2}));
        errorCase("wms freezeDisplayRotation bad rotation rejected",
                ops.handle(REQ, d, "freezeDisplayRotation", new Object[]{0, 9}));
        okCase("wms thawDisplayRotation 0",
                ops.handle(REQ, d, "thawDisplayRotation", new Object[]{0}), null);
        check("wms thawDisplayRotation cleared", !services.display.isRotationFrozen());
        errorCase("wms thawDisplayRotation display 1 rejected",
                ops.handle(REQ, d, "thawDisplayRotation", new Object[]{1}));

        // Shell wm rotation observes the same state mutated through Binder.
        ops.handle(REQ, d, "freezeRotation", new Object[]{1});
        ShellCommandHandler.ShellResult wm = shell.execute(REQ, "wm rotation");
        check("wm rotation shell reflects frozen Binder state",
                wm.exitCode == 0 && "rotation=1 frozen=true\n".equals(wm.stdout));
        ops.handle(REQ, d, "thawRotation", new Object[0]);
        wm = shell.execute(REQ, "wm rotation");
        check("wm rotation shell reflects thawed Binder state",
                wm.exitCode == 0 && "rotation=1 frozen=false\n".equals(wm.stdout));
        check("wm set-user-rotation updates state",
                shell.execute(REQ, "wm set-user-rotation 3").exitCode == 0
                        && services.display.rotation() == 3);
        check("wm fix-to-user-rotation enabled freezes",
                shell.execute(REQ, "wm fix-to-user-rotation enabled").exitCode == 0
                        && services.display.isRotationFrozen());
        check("wm fix-to-user-rotation disabled thaws",
                shell.execute(REQ, "wm fix-to-user-rotation disabled").exitCode == 0
                        && !services.display.isRotationFrozen());
    }

    static void appOps() {
        FakeContainer container = new FakeContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);
        String d = Descriptors.APP_OPS;

        okCase("appops setMode ignore",
                ops.handle(REQ, d, "setMode",
                        new Object[]{1, 10001, "com.example.a", 1}),
                null);
        check("appops setMode stored normalized",
                "CAMERA: ignore\n".equals(services.appOps.get(REQ, "com.example.a")));
        okCase("appops setMode deny",
                ops.handle(REQ, d, "setMode",
                        new Object[]{1, 10001, "com.example.a", 2}),
                null);
        check("appops setMode deny stored",
                "CAMERA: deny\n".equals(services.appOps.get(REQ, "com.example.a")));
        errorCase("appops setMode invalid mode rejected",
                ops.handle(REQ, d, "setMode",
                        new Object[]{1, 10001, "com.example.a", 9}));
        errorCase("appops setMode unknown op rejected",
                ops.handle(REQ, d, "setMode",
                        new Object[]{99, 10001, "com.example.a", 1}));
        errorCase("appops setMode unknown package rejected",
                ops.handle(REQ, d, "setMode",
                        new Object[]{1, 10001, "com.nope", 1}));

        okCase("appops setUidMode applies to uid package",
                ops.handle(REQ, d, "setUidMode", new Object[]{2, 10002, 2}),
                null);
        check("appops setUidMode stored",
                "RECORD_AUDIO: deny\n".equals(services.appOps.get(REQ, "com.example.b")));
        errorCase("appops setUidMode unknown uid rejected",
                ops.handle(REQ, d, "setUidMode", new Object[]{2, 555, 2}));
        errorCase("appops setUidMode bad mode rejected",
                ops.handle(REQ, d, "setUidMode", new Object[]{2, 10002, 7}));

        okCase("appops resetAllModes one package",
                ops.handle(REQ, d, "resetAllModes", new Object[]{0, "com.example.a"}),
                null);
        check("appops resetAllModes cleared a",
                "".equals(services.appOps.get(REQ, "com.example.a")));
        check("appops resetAllModes left b",
                services.appOps.get(REQ, "com.example.b").contains("RECORD_AUDIO"));
        okCase("appops resetAllModes all packages",
                ops.handle(REQ, d, "resetAllModes", new Object[]{0, null}),
                null);
        check("appops resetAllModes cleared all",
                "".equals(services.appOps.get(REQ, "com.example.a"))
                        && "".equals(services.appOps.get(REQ, "com.example.b")));
        errorCase("appops resetAllModes unknown rejected",
                ops.handle(REQ, d, "resetAllModes", new Object[]{0, "com.nope"}));

        ops.handle(REQ, d, "setMode",
                new Object[]{1, 10001, "com.example.a", 0});
        okCase("appops resetPackageOpsNoHistory",
                ops.handle(REQ, d, "resetPackageOpsNoHistory",
                        new Object[]{"com.example.a"}),
                null);
        check("appops resetPackageOpsNoHistory cleared a",
                "".equals(services.appOps.get(REQ, "com.example.a")));
        errorCase("appops resetPackageOpsNoHistory unknown rejected",
                ops.handle(REQ, d, "resetPackageOpsNoHistory",
                        new Object[]{"com.nope"}));
    }

    static void clipboard() {
        // Container-backed clipboard (PixelBox/Bcore VirtualClipboard path).
        BackedContainer container = new BackedContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);
        String d = Descriptors.CLIPBOARD;

        okCase("clipboard starts empty",
                ops.handle(REQ, d, "hasPrimaryClip", new Object[0]), Boolean.FALSE);
        okCase("clipboard get empty returns null",
                ops.handle(REQ, d, "getPrimaryClip", new Object[0]), null);
        okCase("clipboard setPrimaryClip extracts text",
                ops.handle(REQ, d, "setPrimaryClip",
                        new Object[]{new FakeClip(new FakeItem("secret", null, null)),
                                "com.claimed.caller", null, 0, 0}),
                null);
        check("clipboard stored under verified requesting package",
                "secret".equals(container.clipboard.get(REQ))
                        && !container.clipboard.containsKey("com.claimed.caller"));
        okCase("clipboard hasPrimaryClip true",
                ops.handle(REQ, d, "hasPrimaryClip", new Object[0]), Boolean.TRUE);
        okCase("clipboard hasClipboardText true",
                ops.handle(REQ, d, "hasClipboardText", new Object[0]), Boolean.TRUE);
        okCase("clipboard getPrimaryClip returns text",
                ops.handle(REQ, d, "getPrimaryClip", new Object[0]), "secret");
        okCase("clipboard getPrimaryClipDescription returns text",
                ops.handle(REQ, d, "getPrimaryClipDescription", new Object[0]), "secret");
        okCase("clipboard clearPrimaryClip",
                ops.handle(REQ, d, "clearPrimaryClip", new Object[0]), null);
        check("clipboard cleared in container",
                "".equals(container.clipboard.get(REQ)));
        okCase("clipboard hasPrimaryClip false after clear",
                ops.handle(REQ, d, "hasPrimaryClip", new Object[0]), Boolean.FALSE);
        okCase("clipboard getPrimaryClip null after clear",
                ops.handle(REQ, d, "getPrimaryClip", new Object[0]), null);

        // URI and HTML extraction fallbacks.
        ops.handle(REQ, d, "setPrimaryClip",
                new Object[]{new FakeClip(new FakeItem(null, "content://example/1", null))});
        okCase("clipboard extracts URI",
                ops.handle(REQ, d, "getPrimaryClip", new Object[0]), "content://example/1");
        ops.handle(REQ, d, "setPrimaryClip",
                new Object[]{new FakeClip(new FakeItem(null, null, "<b>html</b>"))});
        okCase("clipboard extracts HTML",
                ops.handle(REQ, d, "getPrimaryClip", new Object[0]), "<b>html</b>");
        check("clipboard textOf null is empty",
                "".equals(VirtualClipboardService.textOf(null)));
        check("clipboard textOf plain string",
                "plain".equals(VirtualClipboardService.textOf("plain")));

        // Pure-Java container without clipboard support uses the in-memory
        // fallback.
        FakeContainer plain = new FakeContainer();
        VirtualSystemServices fallbackServices = new VirtualSystemServices(
                plain, new VirtualDeviceState());
        VirtualBinderOperations fallbackOps = new VirtualBinderOperations(
                fallbackServices, device, RESOLVER);
        check("fallback clipboard starts empty",
                ok(fallbackOps.handle(REQ, d, "hasPrimaryClip", new Object[0]))
                        && Boolean.FALSE.equals(fallbackOps.handle(
                        REQ, d, "hasPrimaryClip", new Object[0]).value));
        okCase("fallback clipboard set",
                fallbackOps.handle(REQ, d, "setPrimaryClip",
                        new Object[]{new FakeClip(new FakeItem("fallback-text", null, null))}),
                null);
        okCase("fallback clipboard get",
                fallbackOps.handle(REQ, d, "getPrimaryClip", new Object[0]),
                "fallback-text");
        okCase("fallback clipboard has",
                fallbackOps.handle(REQ, d, "hasClipboardText", new Object[0]),
                Boolean.TRUE);
        okCase("fallback clipboard clear",
                fallbackOps.handle(REQ, d, "clearPrimaryClip", new Object[0]), null);
        okCase("fallback clipboard empty after clear",
                fallbackOps.handle(REQ, d, "hasPrimaryClip", new Object[0]),
                Boolean.FALSE);
        // Isolation between requesting packages.
        fallbackOps.handle(REQ, d, "setPrimaryClip",
                new Object[]{new FakeClip(new FakeItem("only-a", null, null))});
        okCase("fallback clipboard isolated by package",
                fallbackOps.handle("com.example.b", d, "getPrimaryClip", new Object[0]),
                null);
    }

    static void input() {
        FakeContainer container = new FakeContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);
        String d = Descriptors.INPUT_MANAGER;

        okCase("input tryPointerSpeed valid",
                ops.handle(REQ, d, "tryPointerSpeed", new Object[]{3}), null);
        check("input tryPointerSpeed stored", ops.lastPointerSpeed() == 3);
        errorCase("input tryPointerSpeed high rejected",
                ops.handle(REQ, d, "tryPointerSpeed", new Object[]{8}));
        errorCase("input tryPointerSpeed low rejected",
                ops.handle(REQ, d, "tryPointerSpeed", new Object[]{-8}));
        check("input tryPointerSpeed unchanged after rejects",
                ops.lastPointerSpeed() == 3);

        device.inputCalls.clear();
        okCase("input key event DOWN injects",
                ops.handle(REQ, d, "injectInputEvent",
                        new Object[]{new FakeKeyEvent(0, 66), 0}),
                Boolean.TRUE);
        check("input key DOWN called keyevent",
                device.inputCalls.equals(Collections.singletonList("keyevent,66")));
        okCase("input key event UP is no-op true",
                ops.handle(REQ, d, "injectInputEvent",
                        new Object[]{new FakeKeyEvent(1, 66), 0}),
                Boolean.TRUE);
        check("input key UP did not inject twice",
                device.inputCalls.equals(Collections.singletonList("keyevent,66")));

        device.fail = true;
        okCase("input key DOWN reports device failure",
                ops.handle(REQ, d, "injectInputEvent",
                        new Object[]{new FakeKeyEvent(0, 4), 0}),
                Boolean.FALSE);
        device.fail = false;

        device.inputCalls.clear();
        okCase("input motion DOWN records",
                ops.handle(REQ, d, "injectInputEvent",
                        new Object[]{new FakeMotionEvent(0, 10, 20), 0}),
                Boolean.TRUE);
        check("input motion DOWN does not inject yet", device.inputCalls.isEmpty());
        okCase("input motion UP same point taps",
                ops.handle(REQ, d, "injectInputEvent",
                        new Object[]{new FakeMotionEvent(1, 10, 20), 0}),
                Boolean.TRUE);
        check("input motion same point called tap",
                device.inputCalls.equals(Collections.singletonList("tap,10,20")));

        device.inputCalls.clear();
        ops.handle(REQ, d, "injectInputEvent",
                new Object[]{new FakeMotionEvent(0, 10, 20), 0});
        okCase("input motion UP different point swipes",
                ops.handle(REQ, d, "injectInputEvent",
                        new Object[]{new FakeMotionEvent(1, 30, 40), 0}),
                Boolean.TRUE);
        check("input motion different point called swipe",
                device.inputCalls.equals(
                        Collections.singletonList("swipe,10,20,30,40,300")));

        // Per-package gesture state does not leak across requesting packages.
        device.inputCalls.clear();
        ops.handle(REQ, d, "injectInputEvent",
                new Object[]{new FakeMotionEvent(0, 1, 1), 0});
        ops.handle("com.example.b", d, "injectInputEvent",
                new Object[]{new FakeMotionEvent(1, 2, 2), 0});
        check("input motion state is per-package",
                device.inputCalls.equals(Collections.singletonList("tap,2,2")));
    }

    static void unknownMethods() {
        FakeContainer container = new FakeContainer();
        FakeDevice device = new FakeDevice();
        VirtualSystemServices services = new VirtualSystemServices(
                container, new VirtualDeviceState());
        VirtualBinderOperations ops = new VirtualBinderOperations(services, device, RESOLVER);

        unhandledCase("unknown pms method unhandled",
                ops.handle(REQ, Descriptors.PACKAGE_MANAGER, "getPackageInfo",
                        new Object[]{"com.example.a", 0, 0}));
        unhandledCase("unknown ams method unhandled",
                ops.handle(REQ, Descriptors.ACTIVITY_MANAGER, "startActivity",
                        new Object[0]));
        unhandledCase("wms out-param getBaseDisplaySize unhandled",
                ops.handle(REQ, Descriptors.WINDOW_MANAGER, "getBaseDisplaySize",
                        new Object[]{0, null}));
        unhandledCase("unknown wms method unhandled",
                ops.handle(REQ, Descriptors.WINDOW_MANAGER, "noSuchMethod",
                        new Object[0]));
        unhandledCase("unknown input method unhandled",
                ops.handle(REQ, Descriptors.INPUT_MANAGER, "getInputDeviceIds",
                        new Object[0]));
        unhandledCase("unknown clipboard listener unhandled",
                ops.handle(REQ, Descriptors.CLIPBOARD, "addPrimaryClipChangedListener",
                        new Object[]{null, REQ, 0}));
        unhandledCase("clipboard setPrimaryClipAsPackage unhandled",
                ops.handle(REQ, Descriptors.CLIPBOARD, "setPrimaryClipAsPackage",
                        new Object[]{null, REQ, null, 0, 0, "x"}));
        unhandledCase("appops getOpsForPackage unhandled",
                ops.handle(REQ, Descriptors.APP_OPS, "getOpsForPackage",
                        new Object[]{10001, "com.example.a", new int[]{1}}));
        unhandledCase("unknown descriptor unhandled",
                ops.handle(REQ, "android.os.IPowerManager", "shutdown", new Object[]{0}));
        unhandledCase("null arguments handled as unhandled for unknown",
                ops.handle(REQ, Descriptors.WINDOW_MANAGER, "nope", null));

        // Built-in method with missing/invalid arguments yields handled error,
        // never an exception escaping into the router.
        errorCase("wms missing args yields explicit error",
                ops.handle(REQ, Descriptors.WINDOW_MANAGER, "setForcedDisplaySize",
                        new Object[0]));
        // Missing args to setPrimaryClip stores empty text rather than throwing.
        okCase("clipboard set with no args clears",
                ops.handle(REQ, Descriptors.CLIPBOARD, "setPrimaryClip", new Object[0]),
                null);
    }
}
