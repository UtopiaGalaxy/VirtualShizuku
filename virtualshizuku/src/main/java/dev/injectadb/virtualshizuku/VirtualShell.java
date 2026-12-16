package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.io.ByteArrayOutputStream;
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

        default ShellCommandHandler.ShellResult input(String requestingPackage, String[] args) {
            return input(args);
        }
        default ShellCommandHandler.ShellResult screencap(String requestingPackage, String[] args) {
            return screencap(args);
        }
        default ShellCommandHandler.ShellResult uiDump(String requestingPackage, String[] args) {
            return uiDump(args);
        }
        /** Raw PNG bytes for the current foreground window, or null. */
        default byte[] captureScreenshot(String requestingPackage) { return null; }
    }

    private final VirtualContainer container;
    private final PolicyEngine policy;
    private final DeviceSink device;
    private final Map<String, String> settings = new HashMap<>();
    private final Map<String, String> properties = new HashMap<>();
    private final Map<String, String> deviceConfig = new HashMap<>();
    private final VirtualFileCommands files;
    private boolean lockscreenDisabled;
    private int batteryLevel = 50;
    private String displaySize = "1080x2400";

    public VirtualShell(VirtualContainer container, PolicyEngine policy, DeviceSink device) {
        this.container = container;
        this.policy = policy;
        this.device = device;
        this.files = new VirtualFileCommands(container);
    }

    /** Seed device/system properties reported by getprop and the identity commands. */
    public void setProperty(String name, String value) {
        if (name != null && value != null) properties.put(name, value);
    }

    /** Battery level returned by dumpsys battery, clamped to 0..100. */
    public void setBatteryLevel(int level) {
        if (level < 0) level = 0;
        if (level > 100) level = 100;
        this.batteryLevel = level;
    }

    /** Physical display size returned by wm size. */
    public void setDisplaySize(int width, int height) {
        if (width > 0 && height > 0) this.displaySize = width + "x" + height;
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine) {
        return execute(requestingPackage, commandLine, null, null);
    }

    /**
     * Execute a parsed argv directly (used by UserService PATH shims so
     * quotes and regex arguments survive intact), with stdin bytes and the
     * caller's working directory for pipelines/file-relative commands.
     */
    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv) {
        return executeArgs(requestingPackage, argv, null, null);
    }

    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv,
                                                       byte[] stdin, String cwd) {
        if (argv == null || argv.length == 0) return ShellCommandHandler.ShellResult.ok("");
        List<String> tokens = new java.util.ArrayList<>();
        for (String arg : argv) if (arg != null) tokens.add(arg);
        if (tokens.isEmpty()) return ShellCommandHandler.ShellResult.ok("");
        return executeTokens(requestingPackage, tokens, stdin, cwd);
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine,
                                                   byte[] stdin, String cwd) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = 0;
        for (String segment : ShellParser.splitSegments(commandLine)) {
            List<String> tokens = ShellParser.tokenize(segment);
            if (tokens.isEmpty()) continue;
            ShellCommandHandler.ShellResult r =
                    executeTokens(requestingPackage, tokens, stdin, cwd);
            writeAll(stdout, r.stdoutBytes);
            writeAll(stderr, r.stderrBytes);
            if (r.exitCode != 0) {
                return ShellCommandHandler.ShellResult.fromBytes(r.exitCode,
                        stdout.toByteArray(), stderr.toByteArray());
            }
            exit = r.exitCode;
        }
        return ShellCommandHandler.ShellResult.fromBytes(exit,
                stdout.toByteArray(), stderr.toByteArray());
    }

    private static void writeAll(ByteArrayOutputStream out, byte[] data) {
        if (data != null && data.length > 0) out.write(data, 0, data.length);
    }

    private ShellCommandHandler.ShellResult executeTokens(String pkg, List<String> tokens,
                                                           byte[] stdin, String cwd) {
        String cmd = tokens.get(0);
        String[] args = tokens.subList(1, tokens.size()).toArray(new String[0]);
        String segment = dev.injectadb.api.Compat.join(" ", tokens.toArray(new String[0]));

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
                    + "(shell) groups=" + VIRTUAL_SHELL_UID
                    + "(shell) context=u:r:shell:s0\n");
            case "pwd": return ok((cwd != null && !cwd.isEmpty() ? cwd : "/") + "\n");
            case "pm": return pm(pkg, args);
            case "am": return am(pkg, args);
            case "cmd": return cmd(pkg, args);
            case "settings": return settings(args);
            case "getprop": return ok(dev.injectadb.api.Compat.getOrDefault(properties, args.length > 0 ? args[0] : "", "") + "\n");
            case "setprop":
                if (args.length >= 2) properties.put(args[0], args[1]);
                return ok("");
            case "input": return device != null ? device.input(pkg, args) : unsupported(cmd);
            case "screencap": return screencap(pkg, args);
            case "uiautomator": return uiDump(pkg, args);
            case "dumpsys": return dumpsys(pkg, args);
            case "appops": return appops(pkg, args);
            case "dpm": return dpm(pkg, args);
            case "logcat": return logcat(pkg, args);
            case "content": return content(pkg, args);
            case "device_config": return deviceConfig(args);
            case "locksettings": return lockSettings(args);
            case "ime": return ime(args);
            case "screenrecord": return unsupported("screenrecord");
            case "wm": return ok(args.length > 0 && args[0].equals("size")
                    ? "Physical size: " + displaySize + "\n" : "");
            case "svc": return unsupported("svc " + dev.injectadb.api.Compat.join(" ", args));
            case "service":
                return ok(args.length > 0 && args[0].equals("list")
                        ? "0\tpackage: [android.content.pm.IPackageManager]\n"
                          + "1\tactivity: [android.app.IActivityManager]\n"
                          + "2\tappops: [com.android.internal.app.IAppOpsService]\n"
                          + "3\twindow: [android.view.IWindowManager]\n"
                          + "4\tclipboard: [android.content.IClipboard]\n" : "");
            default: {
                ShellCommandHandler.ShellResult fileResult = files.run(pkg, cmd, args, stdin, cwd);
                if (fileResult != null) return fileResult;
                return unsupported(cmd);
            }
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

    private ShellCommandHandler.ShellResult uiDump(String pkg, String[] args) {
        if (device == null) return unsupported("uiautomator");
        ShellCommandHandler.ShellResult result = device.uiDump(pkg, args);
        if (result.exitCode == 0 && args.length >= 2 && args[0].equals("dump")
                && !args[1].startsWith("-")) {
            String path = args[1];
            String real = container.resolveShellPath(pkg, path);
            if (real == null) return error("uiautomator: path is not accessible\n");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(real)) {
                out.write(result.stdout.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
                return error("uiautomator: " + e.getMessage() + "\n");
            }
            return ok("UI hierchary dumped to: " + path + "\n");
        }
        return result;
    }

    private ShellCommandHandler.ShellResult screencap(String pkg, String[] args) {
        if (device == null) return unsupported("screencap");
        byte[] png = device.captureScreenshot(pkg);
        if (png == null) return device.screencap(pkg, args);
        String path = null;
        for (String a : args) {
            if (a.equals("-p") || a.equals("-d")) continue;
            if (!a.startsWith("-")) path = a;
        }
        if (path != null && !path.equals("-")) {
            String real = container.resolveShellPath(pkg, path);
            if (real == null) return error("screencap: path is not accessible\n");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(real)) {
                out.write(png);
            } catch (java.io.IOException e) {
                return error("screencap: " + e.getMessage() + "\n");
            }
        }
        return ok("screencap: " + png.length + " bytes\n");
    }

    private ShellCommandHandler.ShellResult logcat(String pkg, String[] args) {
        if (args.length > 0 && args[0].equals("--audit")) return ok("");
        int tail = 0;
        boolean clear = false;
        boolean formatUid = false;
        boolean formatEpoch = false;
        boolean formatBrief = false;
        long startTime = -1;
        java.util.Set<String> tags = new java.util.HashSet<>();
        String pidFilter = null;
        String target = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("-c")) { clear = true; continue; }
            if (a.equals("-t") && i + 1 < args.length) {
                try { tail = Integer.parseInt(args[++i]); } catch (NumberFormatException ignored) {}
                continue;
            }
            if (a.equals("-T") && i + 1 < args.length) {
                startTime = parseLogcatEpoch(args[++i]); continue;
            }
            if (a.equals("-s") && i + 1 < args.length) {
                tags.add(args[++i]); continue;
            }
            if (a.equals("--pid") && i + 1 < args.length) { pidFilter = args[++i]; continue; }
            if (a.startsWith("--pid=")) { pidFilter = a.substring("--pid=".length()); continue; }
            if (a.equals("--package") && i + 1 < args.length) { target = args[++i]; continue; }
            if (a.equals("-v") && i + 1 < args.length) {
                String fmt = args[++i];
                if (fmt.equals("uid")) formatUid = true;
                else if (fmt.equals("epoch")) formatEpoch = true;
                else if (fmt.equals("brief")) formatBrief = true;
                else if (fmt.equals("threadtime")) {
                    formatUid = false; formatEpoch = false; formatBrief = false;
                }
                continue;
            }
        }
        if (clear) {
            return container.clearVirtualLogs(pkg, target) ? ok("") : error("logcat: cannot clear logs\n");
        }
        java.util.List<String> lines = container.readVirtualLogs(pkg, target, tail > 0 ? tail : 2000);
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            LogcatFormat.Entry entry = LogcatFormat.parseLine(line);
            if (entry != null) {
                if (pidFilter != null && !pidFilter.equals(entry.pid)) continue;
                if (startTime >= 0 && entry.epochMillis < startTime) continue;
                if (!tags.isEmpty() && !tags.contains(entry.tag)) continue;
                out.append(formatBrief ? LogcatFormat.formatBrief(entry)
                        : LogcatFormat.format(entry, formatUid, formatEpoch)).append("\n");
                continue;
            }
            // Legacy threadtime line (written by older builds).
            if (pidFilter != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 3 || !parts[2].equals(pidFilter)) continue;
            }
            if (startTime >= 0) continue;
            if (!tags.isEmpty()) {
                boolean match = false;
                for (String t : tags) if (line.contains("/" + t + ":")) { match = true; break; }
                if (!match) continue;
            }
            out.append(line);
            if (!line.endsWith("\n")) out.append("\n");
        }
        return ok(out.toString());
    }

    private static long parseLogcatEpoch(String value) {
        try {
            int dot = value.indexOf('.');
            long seconds = Long.parseLong(dot < 0 ? value : value.substring(0, dot));
            long millis = 0;
            if (dot >= 0) {
                String fraction = value.substring(dot + 1);
                while (fraction.length() < 3) fraction += "0";
                if (fraction.length() > 3) fraction = fraction.substring(0, 3);
                millis = Long.parseLong(fraction);
            }
            return seconds * 1000 + millis;
        } catch (Exception e) {
            return -1;
        }
    }

    private ShellCommandHandler.ShellResult content(String pkg, String[] args) {
        if (args.length == 0) return error("content: no subcommand\n");
        String sub = args[0];
        String uri = valueAfter(args, "--uri");
        if (uri == null || !uri.startsWith("content://settings/")) {
            return unsupported("content " + sub + " (only settings URIs)");
        }
        String ns = uri.substring("content://settings/".length());
        if (ns.contains("/")) ns = ns.substring(0, ns.indexOf('/'));
        if (!ns.equals("system") && !ns.equals("secure") && !ns.equals("global")) {
            return unsupported("content URI " + uri);
        }
        String where = valueAfter(args, "--where");
        String name = null;
        if (where != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("name\\s*=\\s*['\"]([^'\"]+)['\"]").matcher(where);
            if (m.find()) name = m.group(1);
        }
        if (sub.equals("query")) {
            StringBuilder out = new StringBuilder();
            int row = 0;
            if (name != null) {
                String v = dev.injectadb.api.Compat.getOrDefault(settings, ns + "/" + name, null);
                if (v != null) out.append("Row: ").append(row++).append(" name=").append(name)
                        .append(", value=").append(v).append("\n");
            } else {
                String prefix = ns + "/";
                for (java.util.Map.Entry<String, String> e : settings.entrySet()) {
                    if (!e.getKey().startsWith(prefix)) continue;
                    out.append("Row: ").append(row++).append(" name=")
                            .append(e.getKey().substring(prefix.length())).append(", value=")
                            .append(e.getValue()).append("\n");
                }
            }
            return ok(out.toString());
        }
        String bindName = valueAfter(args, "--bind");
        if (sub.equals("insert") || sub.equals("update")) {
            if (bindName == null) return error("content " + sub + ": missing --bind name\n");
            String key = null, value = null;
            for (int i = 0; i < args.length; i++) {
                if (!args[i].equals("--bind") || i + 1 >= args.length) continue;
                String spec = args[++i];
                String[] parts = spec.split(":", 3);
                if (parts.length >= 3 && parts[0].equals("name")) key = parts[2];
                if (parts.length >= 3 && parts[0].equals("value")) value = parts[2];
            }
            if (key == null || value == null) return error("content " + sub + ": missing name/value\n");
            settings.put(ns + "/" + key, value);
            return ok("Inserted 1 row\n");
        }
        if (sub.equals("delete")) {
            if (name != null) settings.remove(ns + "/" + name);
            else {
                String prefix = ns + "/";
                java.util.Iterator<String> it = settings.keySet().iterator();
                while (it.hasNext()) if (it.next().startsWith(prefix)) it.remove();
            }
            return ok("Deleted 1 row\n");
        }
        return unsupported("content " + sub);
    }

    private ShellCommandHandler.ShellResult deviceConfig(String[] args) {
        if (args.length == 0) return error("device_config: no subcommand\n");
        String sub = args[0];
        if (args.length < 2) return error("device_config: missing namespace\n");
        String ns = args[1];
        if (args.length >= 3) {
            String key = ns + "/" + args[2];
            if (sub.equals("get")) {
                return ok(dev.injectadb.api.Compat.getOrDefault(deviceConfig, key,
                        args.length > 3 ? args[3] : "null") + "\n");
            }
            if (sub.equals("put")) {
                if (args.length < 4) return error("device_config put: missing value\n");
                deviceConfig.put(key, args[3]);
                return ok("");
            }
            if (sub.equals("delete")) { deviceConfig.remove(key); return ok(""); }
        }
        if (sub.equals("list")) {
            String prefix = ns + "/";
            StringBuilder out = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : deviceConfig.entrySet()) {
                if (e.getKey().startsWith(prefix)) {
                    out.append(e.getKey().substring(prefix.length())).append("=")
                            .append(e.getValue()).append("\n");
                }
            }
            return ok(out.toString());
        }
        return unsupported("device_config " + sub);
    }

    private ShellCommandHandler.ShellResult lockSettings(String[] args) {
        if (args.length == 0) return error("locksettings: no subcommand\n");
        if (args[0].equals("get-disabled")) {
            return ok((lockscreenDisabled ? "true" : "false") + "\n");
        }
        if (args[0].equals("set-disabled")) {
            if (args.length < 2) return error("locksettings set-disabled: missing value\n");
            lockscreenDisabled = Boolean.parseBoolean(args[1]);
            return ok("");
        }
        return unsupported("locksettings " + args[0]);
    }

    private ShellCommandHandler.ShellResult ime(String[] args) {
        if (args.length > 0 && args[0].equals("list")) return ok("");
        return unsupported("ime " + dev.injectadb.api.Compat.join(" ", args));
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
            case "screenrecord": return Capability.SCREENSHOT;
            case "settings": return Capability.SETTINGS_WRITE;
            case "logcat": return Capability.LOG_READ;
            case "content":
                if (args.length > 0 && !args[0].equals("query"))
                    return Capability.SETTINGS_WRITE;
                return Capability.SHELL_COMMANDS;
            case "device_config":
                if (args.length > 0 && (args[0].equals("put") || args[0].equals("delete")))
                    return Capability.SETTINGS_WRITE;
                return Capability.SHELL_COMMANDS;
            case "locksettings": return Capability.SETTINGS_WRITE;
            case "ls": case "cat": case "stat": case "mkdir": case "rm": case "rmdir":
            case "mv": case "cp": case "chmod": case "readlink": case "realpath":
            case "find": case "grep": case "head": case "tail": case "wc": case "df":
            case "du": return Capability.FILE_ACCESS;
            default: return Capability.SHELL_COMMANDS;
        }
    }

    private ShellCommandHandler.ShellResult pm(String pkg, String[] args) {
        if (args.length == 0) return error("pm: no subcommand\n");
        switch (args[0]) {
            case "list": {
                StringBuilder sb = new StringBuilder();
                boolean hasAndroid = false;
                for (String p : container.listVirtualPackages(pkg)) {
                    if (p == null || p.isEmpty()) continue;
                    if (p.equals("android")) hasAndroid = true;
                    sb.append("package:").append(p).append("\n");
                }
                // The framework package always exists on a real device shell;
                // agents routinely use it as a sanity check for pm.
                if (!hasAndroid) sb.append("package:android\n");
                return ok(sb.toString());
            }
            case "path": {
                if (args.length < 2) return error("pm path: missing package\n");
                if (!container.listVirtualPackages(pkg).contains(args[1])) {
                    if (args[1].equals("android")) {
                        return ok("package:/system/framework/framework-res.apk\n");
                    }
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
            case "get-current-user": return ok("0\n");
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
        if (args.length > 0 && args[0].equals("battery")) {
            StringBuilder sb = new StringBuilder();
            sb.append("Current Battery Service state:\n")
              .append("  AC powered: true\n")
              .append("  USB powered: false\n")
              .append("  Wireless powered: false\n")
              .append("  status: 2\n")
              .append("  health: 2\n")
              .append("  present: true\n")
              .append("  level: ").append(batteryLevel).append("\n")
              .append("  scale: 100\n")
              .append("  voltage: 4000\n")
              .append("  temperature: 300\n");
            return ok(sb.toString());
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
