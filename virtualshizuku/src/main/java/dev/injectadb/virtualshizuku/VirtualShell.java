package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Virtual Shell: parses ADB-style command lines and routes them to the
 * container's virtual services. Never executes a host shell.
 *
 * Identity presented to callers is the virtual shell role (uid 2000),
 * matching what Shizuku-based apps expect from a shell-uid daemon.
 */
public final class VirtualShell {
    public static final int VIRTUAL_SHELL_UID = 2000;

    /** Sink for input/screenshot/UI-tree operations routed to injected clients. */
    public interface DeviceSink {
        ShellCommandHandler.ShellResult input(String[] args);
        ShellCommandHandler.ShellResult screencap(String[] args);
        ShellCommandHandler.ShellResult uiDump(String[] args);
    }

    private final VirtualContainer container;
    private final PolicyEngine policy;
    private final DeviceSink device;
    private final Map<String, String> settings = new HashMap<>();
    private final Map<String, String> properties = new HashMap<>();

    public VirtualShell(VirtualContainer container, PolicyEngine policy, DeviceSink device) {
        this.container = container;
        this.policy = policy;
        this.device = device;
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine) {
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        int exit = 0;
        for (String segment : ShellParser.splitSegments(commandLine)) {
            ShellCommandHandler.ShellResult r = executeSegment(requestingPackage, segment);
            stdout.append(r.stdout);
            stderr.append(r.stderr);
            if (r.exitCode != 0) {
                return new ShellCommandHandler.ShellResult(r.exitCode, stdout.toString(),
                        stderr.toString());
            }
            exit = r.exitCode;
        }
        return new ShellCommandHandler.ShellResult(exit, stdout.toString(), stderr.toString());
    }

    private ShellCommandHandler.ShellResult executeSegment(String pkg, String segment) {
        List<String> tokens = ShellParser.tokenize(segment);
        if (tokens.isEmpty()) return ShellCommandHandler.ShellResult.ok("");
        String cmd = tokens.get(0);
        String[] args = tokens.subList(1, tokens.size()).toArray(new String[0]);

        Capability cap = capabilityFor(cmd, args);
        PolicyEngine.Decision decision = policy.check(pkg, cap, segment);
        policy.audit(pkg, cap, segment, decision);
        if (decision == PolicyEngine.Decision.DENY) {
            return ShellCommandHandler.ShellResult.error("Permission denied: " + segment + "\n");
        }
        // CONFIRM_WITH_USER is resolved by the integration layer before
        // dispatch in production; the pure-Java core treats it as deny
        // until a confirmation callback is wired in.
        if (decision == PolicyEngine.Decision.CONFIRM_WITH_USER) {
            return ShellCommandHandler.ShellResult.error("Confirmation required: " + segment + "\n");
        }

        switch (cmd) {
            case "echo": return ok(dev.injectadb.api.Compat.join(" ", args) + "\n");
            case "whoami": return ok("shell\n");
            case "id": return ok("uid=" + VIRTUAL_SHELL_UID + "(shell) gid=" + VIRTUAL_SHELL_UID
                    + "(shell) groups=" + VIRTUAL_SHELL_UID + "(shell)\n");
            case "pm": return pm(pkg, args);
            case "am": return am(pkg, args);
            case "cmd": return cmd(pkg, args);
            case "settings": return settings(args);
            case "getprop": return ok(dev.injectadb.api.Compat.getOrDefault(properties, args.length > 0 ? args[0] : "", "") + "\n");
            case "setprop":
                if (args.length >= 2) properties.put(args[0], args[1]);
                return ok("");
            case "input": return device != null ? device.input(args) : unsupported(cmd);
            case "screencap": return device != null ? device.screencap(args) : unsupported(cmd);
            case "uiautomator": return device != null ? device.uiDump(args) : unsupported(cmd);
            case "dumpsys": return dumpsys(pkg, args);
            case "appops": return appops(pkg, args);
            case "dpm": return dpm(pkg, args);
            case "wm": return ok(args.length > 0 && args[0].equals("size")
                    ? "Physical size: 1080x2400\n" : "");
            case "svc": return unsupported("svc " + dev.injectadb.api.Compat.join(" ", args));
            case "service":
                return ok(args.length > 0 && args[0].equals("list")
                        ? "0\tpackage: [android.content.pm.IPackageManager]\n"
                          + "1\tactivity: [android.app.IActivityManager]\n"
                          + "2\tappops: [com.android.internal.app.IAppOpsService]\n"
                          + "3\twindow: [android.view.IWindowManager]\n"
                          + "4\tclipboard: [android.content.IClipboard]\n" : "");
            default: return unsupported(cmd);
        }
    }

    private ShellCommandHandler.ShellResult dpm(String pkg, String[] args) {
        int i = 0;
        // dpm supports "--user N" before the subcommand.
        while (i < args.length && args[i].startsWith("--")) {
            if (args[i].equals("--user") || args[i].equals("-u")) i += 2;
            else i++;
        }
        if (i >= args.length) return error("Usage: dpm <command>\n");
        String sub = args[i];
        switch (sub) {
            case "set-device-owner":
            case "set-profile-owner": {
                if (i + 1 >= args.length) return error("Error: no component specified\n");
                String component = args[i + 1];
                String ownerPkg = componentOwnerPackage(component);
                if (ownerPkg == null || !container.listVirtualPackages(pkg).contains(ownerPkg)) {
                    return error("Error: package " + ownerPkg + " is not installed in container\n");
                }
                boolean ok = sub.equals("set-device-owner")
                        ? container.setDeviceOwner(pkg, component)
                        : container.setProfileOwner(pkg, component);
                return ok ? ok("Success: " + (sub.equals("set-device-owner")
                        ? "Device owner set to package " : "Profile owner set to package ")
                        + ownerPkg + "\nActive admin set to component " + component + "\n")
                        : error("Error: failed to set owner\n");
            }
            case "set-active-admin":
            case "remove-active-admin": {
                if (i + 1 >= args.length) return error("Error: no component specified\n");
                String component = args[i + 1];
                boolean ok = container.setAdminActive(pkg, component,
                        sub.equals("set-active-admin"));
                return ok ? ok("Success\n") : error("Error: failed to change admin\n");
            }
            default:
                return error("Error: dpm " + sub + " is not supported in VirtualShizuku\n");
        }
    }

    private static String componentOwnerPackage(String component) {
        if (component == null) return null;
        int slash = component.indexOf('/');
        return slash > 0 ? component.substring(0, slash) : null;
    }

    private Capability capabilityFor(String cmd, String[] args) {
        switch (cmd) {
            case "pm":
                if (args.length > 0 && (args[0].startsWith("install")
                        || args[0].startsWith("uninstall")))
                    return Capability.PACKAGE_INSTALL;
                if (args.length > 0 && (args[0].equals("enable") || args[0].equals("disable")
                        || args[0].equals("disable-user") || args[0].equals("suspend")))
                    return Capability.PACKAGE_FREEZE;
                return Capability.PACKAGE_VISIBILITY;
            case "am": return Capability.APP_SCHEDULING;
            case "cmd":
                if (args.length > 0) {
                    if (args[0].equals("package")) {
                        return capabilityFor("pm", java.util.Arrays.copyOfRange(args, 1, args.length));
                    }
                    if (args[0].equals("appops")) return Capability.APP_OPS_WRITE;
                    if (args[0].equals("activity")) return Capability.APP_SCHEDULING;
                    if (args[0].equals("input")) return Capability.INPUT_INJECTION;
                }
                return Capability.SHELL_COMMANDS;
            case "input": return Capability.INPUT_INJECTION;
            case "screencap": return Capability.SCREENSHOT;
            case "uiautomator": return Capability.UI_TREE;
            case "settings": return Capability.SETTINGS_WRITE;
            default: return Capability.SHELL_COMMANDS;
        }
    }

    private ShellCommandHandler.ShellResult pm(String pkg, String[] args) {
        if (args.length == 0) return error("pm: no subcommand\n");
        switch (args[0]) {
            case "list": {
                StringBuilder sb = new StringBuilder();
                for (String p : container.listVirtualPackages(pkg)) sb.append("package:").append(p).append("\n");
                return ok(sb.toString());
            }
            case "path": {
                if (args.length < 2) return error("pm path: missing package\n");
                if (!container.listVirtualPackages(pkg).contains(args[1])) {
                    return error("Package " + args[1] + " not found\n");
                }
                String path = container.getPackageApkPath(pkg, args[1]);
                return path != null && !path.isEmpty()
                        ? ok("package:" + path + "\n")
                        : error("Package " + args[1] + " not found\n");
            }
            case "enable": case "disable": case "disable-user": case "suspend": case "unsuspend": {
                String target = lastArg(args);
                boolean frozen = !args[0].equals("enable") && !args[0].equals("unsuspend");
                return container.setPackageFrozen(pkg, target, frozen)
                        ? ok("Package " + target + " new state: " + (frozen ? "disabled" : "enabled") + "\n")
                        : error("Failed to change state of " + target + "\n");
            }
            case "clear": {
                String target = lastArg(args);
                return container.clearPackageData(pkg, target) ? ok("Success\n") : error("Failed\n");
            }
            case "install": {
                String apk = lastArg(args);
                return container.installPackage(pkg, container.resolveShellPath(pkg, apk))
                        ? ok("Success\n") : error("Failure [INSTALL_FAILED]\n");
            }
            case "uninstall": {
                String target = lastArg(args);
                return container.uninstallPackage(pkg, target)
                        ? ok("Success\n") : error("Failure [DELETE_FAILED]\n");
            }
            case "grant": case "revoke": {
                if (args.length < 3) return error("pm " + args[0] + ": usage <package> <permission>\n");
                return container.grantPermission(pkg, args[1], args[2], args[0].equals("grant"))
                        ? ok("") : error("Failed to " + args[0] + " " + args[2] + "\n");
            }
            case "hide": case "unhide": {
                String target = lastArg(args);
                return container.setPackageHidden(pkg, target, args[0].equals("hide"))
                        ? ok("Package " + target + " new hidden state: " + args[0].equals("hide") + "\n")
                        : error("Failed to " + args[0] + " " + target + "\n");
            }
            case "dump": {
                String target = lastArg(args);
                return container.listVirtualPackages(pkg).contains(target)
                        ? ok("Package [" + target + "]\n  codePath=/data/app/" + target + "\n")
                        : error("Package " + target + " not found\n");
            }
            default: return unsupported("pm " + args[0]);
        }
    }

    private ShellCommandHandler.ShellResult am(String pkg, String[] args) {
        if (args.length == 0) return error("am: no subcommand\n");
        switch (args[0]) {
            case "start": {
                String component = valueAfter(args, "-n");
                if (component == null) return unsupported("am start (only -n component so far)");
                String[] parts = component.split("/", 2);
                boolean started = container.startActivity(pkg, parts[0], parts.length > 1 ? parts[1] : null);
                return started ? ok("Starting: Intent { cmp=" + component + " }\n")
                               : error("Error: Activity not started\n");
            }
            case "force-stop": {
                String target = lastArg(args);
                container.forceStop(pkg, target);
                return ok("");
            }
            case "kill": case "kill-all": return ok("");
            case "startservice": case "start-service": {
                String component = valueAfter(args, "-n");
                if (component == null) return unsupported("am startservice (only -n so far)");
                String[] parts = component.split("/", 2);
                return container.startService(pkg, parts[0], parts.length > 1 ? parts[1] : null)
                        ? ok("Starting service: Intent { cmp=" + component + " }\n")
                        : error("Error: Service not started\n");
            }
            case "broadcast": {
                String action = valueAfter(args, "-a");
                if (action == null) return unsupported("am broadcast (only -a so far)");
                container.sendBroadcast(pkg, action);
                return ok("Broadcasting: Intent { act=" + action + " }\n");
            }
            default: return unsupported("am " + args[0]);
        }
    }

    private ShellCommandHandler.ShellResult cmd(String pkg, String[] args) {
        if (args.length >= 2 && args[0].equals("package")) {
            return pm(pkg, java.util.Arrays.copyOfRange(args, 1, args.length));
        }
        if (args.length >= 1 && args[0].equals("appops"))
            return appops(pkg, java.util.Arrays.copyOfRange(args, 1, args.length));
        if (args.length >= 1 && args[0].equals("activity"))
            return am(pkg, java.util.Arrays.copyOfRange(args, 1, args.length));
        if (args.length >= 1 && args[0].equals("input"))
            return device != null ? device.input(java.util.Arrays.copyOfRange(args, 1, args.length))
                                  : unsupported("cmd input");
        if (args.length >= 1 && args[0].equals("-l"))
            return ok("package\nactivity\nappops\nwindow\nclipboard\ninput\n");
        return unsupported("cmd " + dev.injectadb.api.Compat.join(" ", args));
    }

    private ShellCommandHandler.ShellResult appops(String pkg, String[] args) {
        if (args.length == 0) return error("appops: no subcommand\n");
        switch (args[0]) {
            case "get": {
                String target = lastArg(args);
                String ops = container.getAppOps(pkg, target);
                return ok(ops != null ? ops : "No operations.\n");
            }
            case "set": {
                // appops set [--uid] <package> <op> <mode>
                String[] a = args;
                if (a.length >= 2 && a[1].equals("--uid"))
                    a = java.util.Arrays.copyOfRange(a, 1, a.length);
                if (a.length < 4) return error("appops set: usage <package> <op> <mode>\n");
                return container.setAppOp(pkg, a[1], a[2], a[3])
                        ? ok("") : error("Failed to set appop\n");
            }
            case "reset": return ok("");
            default: return unsupported("appops " + args[0]);
        }
    }

    private ShellCommandHandler.ShellResult settings(String[] args) {
        // settings get|put|delete <namespace> <key> [value]
        if (args.length >= 1 && args[0].equals("list")) {
            String ns = args.length > 1 ? args[1] : "";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : settings.entrySet()) {
                String k = e.getKey();
                if (k.startsWith(ns + "/")) sb.append(k.substring(ns.length() + 1)).append("=").append(e.getValue()).append("\n");
            }
            return ok(sb.toString());
        }
        if (args.length < 3) return error("settings: usage get|put|delete <namespace> <key> [value]\n");
        String key = args[1] + "/" + args[2];
        switch (args[0]) {
            case "get": return ok(dev.injectadb.api.Compat.getOrDefault(settings, key, "null") + "\n");
            case "put":
                if (args.length < 4) return error("settings put: missing value\n");
                settings.put(key, args[3]);
                return ok("");
            case "delete": settings.remove(key); return ok("");
            default: return unsupported("settings " + args[0]);
        }
    }

    private ShellCommandHandler.ShellResult dumpsys(String pkg, String[] args) {
        // Strip dumpsys global flags: -t <seconds>, --proto, etc.
        java.util.List<String> filtered = new java.util.ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("-t") && i + 1 < args.length) { i++; continue; }
            if (args[i].startsWith("-")) continue;
            filtered.add(args[i]);
        }
        args = filtered.toArray(new String[0]);
        if (args.length > 0 && args[0].equals("package")) {
            StringBuilder sb = new StringBuilder();
            for (String p : container.listVirtualPackages(pkg)) sb.append("Package [").append(p).append("]\n");
            return ok(sb.toString());
        }
        if (args.length > 0 && args[0].equals("activity")) {
            String sub = args.length > 1 ? args[1] : "";
            if (sub.equals("services")) {
                StringBuilder sb = new StringBuilder("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n");
                int i = 0;
                for (String svc : container.runningServices()) {
                    String[] parts = svc.split(" ");
                    sb.append("  * ServiceRecord{").append(Integer.toHexString(svc.hashCode()))
                      .append(" u0 ").append(parts[0]).append("}\n")
                      .append("    intent={act=android.intent.action.MAIN cmp=").append(parts[0]).append("}\n")
                      .append("    packageName=").append(parts[0].split("/")[0])
                      .append(" processName=").append(parts.length > 2 ? parts[2] : parts[0].split("/")[0])
                      .append("\n    app=ProcessRecord{").append(Integer.toHexString(i++))
                      .append(" ").append(parts.length > 1 ? parts[1] : "0").append(":")
                      .append(parts.length > 2 ? parts[2] : "").append("/u0a0}\n");
                }
                return ok(sb.toString());
            }
            if (sub.equals("lru") || sub.equals("processes")) {
                StringBuilder sb = new StringBuilder("ACTIVITY MANAGER LRU PROCESSES (dumpsys activity lru)\n");
                int i = 0;
                for (String proc : container.runningProcesses()) {
                    String[] parts = proc.split(" ");
                    sb.append("  #").append(i++).append(": fg  TOP  ")
                      .append(parts.length > 2 ? parts[2] : "").append(" pid=")
                      .append(parts.length > 0 ? parts[0] : "0")
                      .append(" uid=").append(parts.length > 1 ? parts[1] : "0").append("\n");
                }
                return ok(sb.toString());
            }
            String top = container.topPackage();
            return ok("topResumedActivity=" + (top == null ? "null" : top) + "\n");
        }
        if (args.length > 0 && args[0].equals("meminfo")) {
            String target = args.length > 1 ? args[1] : null;
            StringBuilder sb = new StringBuilder();
            for (String proc : container.runningProcesses()) {
                String[] parts = proc.split(" ");
                String name = parts.length > 2 ? parts[2] : "";
                if (target != null && !name.startsWith(target)) continue;
                sb.append("** MEMINFO in pid ").append(parts.length > 0 ? parts[0] : "0")
                  .append(" [").append(name).append("] **\n")
                  .append("                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap\n")
                  .append("                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free\n")
                  .append("                ------   ------   ------   ------   ------   ------   ------   ------\n")
                  .append("  Native Heap        0        0        0        0        0        0        0        0\n")
                  .append("  Dalvik Heap        0        0        0        0        0        0        0        0\n")
                  .append("        TOTAL        0        0        0        0        0        0        0        0\n");
            }
            return ok(sb.toString());
        }
        return unsupported("dumpsys " + dev.injectadb.api.Compat.join(" ", args));
    }

    private static String lastArg(String[] args) { return args.length == 0 ? "" : args[args.length - 1]; }

    private static String valueAfter(String[] args, String flag) {
        for (int i = 0; i + 1 < args.length; i++) if (args[i].equals(flag)) return args[i + 1];
        return null;
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }
    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
    private static ShellCommandHandler.ShellResult unsupported(String what) {
        return new ShellCommandHandler.ShellResult(127, "", "Unsupported in VirtualShizuku yet: " + what + "\n");
    }
}
