package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.agent.AgentCapabilities;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;
import dev.injectadb.virtualshizuku.userservice.UserServiceRegistry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class Steps5To8Test {
    static int failures = 0;
    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        List<String> log = new ArrayList<>();
        VirtualContainer container = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) { return Arrays.asList("com.example.a"); }
            public boolean installPackage(String p, String apk) { return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { return true; }
            public boolean forceStop(String p, String t) { return true; }
            public boolean startActivity(String p, String t, String a) { return true; }
            public String topPackage() { return "com.example.a"; }
            public String resolveShellPath(String p, String path) { return path; }
            public boolean grantPermission(String p, String t, String perm, boolean g) {
                log.add("grant:" + t + ":" + perm + ":" + g); return true;
            }
            public boolean setAppOp(String p, String t, String op, String mode) {
                log.add("appop:" + t + ":" + op + ":" + mode); return true;
            }
            public String getAppOps(String p, String t) { return "CAMERA: allow\n"; }
            public boolean uninstallPackage(String p, String t) { log.add("uninstall:" + t); return true; }
            public boolean clearPackageData(String p, String t) { log.add("clear:" + t); return false; }
            public boolean setDeviceOwner(String p, String c) { log.add("deviceOwner:" + c); return true; }
            public boolean setProfileOwner(String p, String c) { log.add("profileOwner:" + c); return true; }
            public boolean setAdminActive(String p, String c, boolean a) { log.add("admin:" + c + ":" + a); return true; }
        };
        PolicyEngine allowAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };

        // Step 8 agent facade as device sink
        AgentCapabilities agent = new AgentCapabilities(new AgentCapabilities.DeviceBridge() {
            public boolean injectTap(int x, int y) { log.add("tap:" + x + "," + y); return true; }
            public boolean injectSwipe(int a, int b, int c, int d, int dur) { return true; }
            public boolean injectKey(int code) { log.add("key:" + code); return true; }
            public boolean injectText(String t) { log.add("text:" + t); return true; }
            public byte[] screenshot() { return new byte[]{1, 2, 3}; }
            public String uiTree() { return "<hierarchy><node text=\"hi\"/></hierarchy>"; }
            public int displayWidth() { return 1080; }
            public int displayHeight() { return 2400; }
            @Override public boolean injectTap(String target, int x, int y) {
                log.add("tap-target:" + target);
                return injectTap(x, y);
            }
            @Override public boolean injectSwipe(String target,
                                                 int a, int b, int c, int d, int dur) {
                log.add("swipe-target:" + target);
                return true;
            }
            @Override public boolean injectKey(String target, int code) {
                log.add("key-target:" + target);
                return injectKey(code);
            }
            @Override public boolean injectText(String target, String t) {
                log.add("text-target:" + target);
                return injectText(t);
            }
            @Override public byte[] screenshot(String target) {
                log.add("screenshot-target:" + target);
                return screenshot();
            }
            @Override public String uiTree(String target) {
                log.add("ui-target:" + target);
                return uiTree();
            }
        }, allowAll, null);
        agent.setCurrentPackage("com.agent");

        VirtualShell shell = new VirtualShell(container, allowAll, agent);
        check("pm grant", shell.execute("x", "pm grant com.example.a android.permission.CAMERA").exitCode == 0
                && log.contains("grant:com.example.a:android.permission.CAMERA:true"));
        check("cmd appops set", shell.execute("x", "cmd appops set com.example.a CAMERA ignore").exitCode == 0
                && log.contains("appop:com.example.a:CAMERA:ignore"));
        check("appops get", shell.execute("x", "appops get com.example.a").stdout.contains("CAMERA"));
        check("pm uninstall", shell.execute("x", "pm uninstall com.example.a").stdout.contains("Success"));
        check("pm clear does not fake success via force-stop",
                shell.execute("x", "pm clear com.example.a").exitCode != 0);
        check("dpm set-device-owner virtual",
                shell.execute("x", "dpm set-device-owner com.example.a/.Admin")
                        .stdout.contains("Device owner set")
                        && log.contains("deviceOwner:com.example.a/.Admin"));
        check("dpm unsupported reports error",
                shell.execute("x", "dpm get-device-owner").exitCode != 0);
        check("settings list", shell.execute("x", "settings put secure foo bar").exitCode == 0
                && shell.execute("x", "settings list secure").stdout.contains("foo=bar"));
        check("input tap bounds ok", shell.execute("x", "input tap 10 20").exitCode == 0);
        check("input explicit target",
                shell.execute("x", "input --target com.other tap 10 20").exitCode == 0
                        && log.contains("tap-target:com.other"));
        check("input target after subcommand",
                shell.execute("x", "input tap 10 20 --target com.other").exitCode == 0);
        check("input rejects unknown option",
                shell.execute("x", "input tap --bogus 10 20").exitCode != 0
                        && shell.execute("x", "input tap --bogus 10 20").stderr
                        .contains("Unknown option: --bogus"));
        check("input tap out of bounds", shell.execute("x", "input tap 9999 20").exitCode != 0);
        check("input keyevent name", shell.execute("x", "input keyevent KEYCODE_BACK").exitCode == 0
                && log.contains("key:4"));
        check("screencap via agent", shell.execute("x", "screencap").stdout.contains("3 bytes"));
        check("screencap explicit target",
                shell.execute("x", "screencap --target com.other").stdout.contains("3 bytes")
                        && log.contains("screenshot-target:com.other"));
        check("uiautomator via agent", shell.execute("x", "uiautomator dump").stdout.contains("hierarchy"));
        check("uiautomator explicit target",
                shell.execute("x", "uiautomator dump --target com.other")
                        .stdout.contains("hierarchy")
                        && log.contains("ui-target:com.other"));

        // Step 6 router
        RemoteTransactRouter router = new RemoteTransactRouter(allowAll);
        router.register(RemoteTransactRouter.Descriptors.PACKAGE_MANAGER,
                Capability.PACKAGE_VISIBILITY, (pkg, code, data, reply, flags) -> code == 1);
        check("router handled", router.route("x",
                RemoteTransactRouter.Descriptors.PACKAGE_MANAGER, 1, null, null, 0)
                == RemoteTransactRouter.Outcome.HANDLED);
        check("router unknown denied", router.route("x", "com.unknown.IFoo", 1, null, null, 0)
                == RemoteTransactRouter.Outcome.NO_HANDLER);
        Object fakeTarget = new Object();
        RemoteTransactRouter targetRouter = new RemoteTransactRouter(allowAll);
        targetRouter.register(RemoteTransactRouter.Descriptors.PACKAGE_MANAGER,
                Capability.PACKAGE_VISIBILITY, new RemoteTransactRouter.Handler() {
                    @Override public boolean transact(String pkg, int code, Object data,
                                                      Object reply, int flags) {
                        return false;
                    }
                    @Override public boolean transact(String pkg, Object target, int code,
                                                      Object data, Object reply, int flags) {
                        return target == fakeTarget && code == 7;
                    }
                });
        check("router target-aware handled", targetRouter.route("x", fakeTarget,
                RemoteTransactRouter.Descriptors.PACKAGE_MANAGER, 7, null, null, 0)
                == RemoteTransactRouter.Outcome.HANDLED);
        PolicyEngine denyFreeze = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) {
                return c == Capability.PACKAGE_FREEZE ? Decision.DENY : Decision.ALLOW;
            }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        RemoteTransactRouter capabilityRouter = new RemoteTransactRouter(denyFreeze);
        capabilityRouter.register(RemoteTransactRouter.Descriptors.PACKAGE_MANAGER,
                Capability.PACKAGE_VISIBILITY, new RemoteTransactRouter.Handler() {
                    @Override public boolean transact(String pkg, int code, Object data,
                                                      Object reply, int flags) {
                        return false;
                    }
                    @Override public Capability capability(String pkg, Object target,
                                                           int code, Object data) {
                        return Capability.PACKAGE_FREEZE;
                    }
                });
        check("router handler capability checked", capabilityRouter.route("x", fakeTarget,
                RemoteTransactRouter.Descriptors.PACKAGE_MANAGER, 8, null, null, 0)
                == RemoteTransactRouter.Outcome.DENIED_BY_POLICY);

        // Step 7 user service registry
        UserServiceRegistry registry = new UserServiceRegistry(new UserServiceRegistry.Host() {
            public Object start(UserServiceRegistry.Args a) { return "binder:" + a.className; }
            public void destroy(UserServiceRegistry.Args a, Object b) { log.add("destroy:" + a.className); }
        });
        UserServiceRegistry.Args ua = new UserServiceRegistry.Args();
        ua.packageName = "com.example.a"; ua.className = "com.example.a.MyService"; ua.versionCode = 3;
        check("userservice add", registry.add(ua) == 3 && registry.binderFor(ua) != null);
        UserServiceRegistry.Args peek = new UserServiceRegistry.Args();
        peek.packageName = "com.example.a"; peek.className = "com.example.a.Other"; peek.noCreate = true;
        check("userservice peek missing", registry.add(peek) == -1);
        ua.remove = true;
        check("userservice remove destroys", registry.remove(ua) == 3
                && log.contains("destroy:com.example.a.MyService"));
        UserServiceRegistry.Args service = new UserServiceRegistry.Args();
        service.packageName = "com.example.a"; service.className = "com.example.a.MyService";
        service.versionCode = 3;
        UserServiceRegistry.Args unbind = new UserServiceRegistry.Args();
        unbind.packageName = "com.example.a"; unbind.className = "com.example.a.MyService";
        unbind.remove = false;
        int logBeforeUnbind = log.size();
        check("userservice unbind keeps service", registry.add(service) == 3
                && registry.remove(unbind) == 3
                && registry.binderFor(service) != null && log.size() == logBeforeUnbind);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
