package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** {@code pm} and {@code cmd package} adapter over the container package store. */
public final class PackageCommand implements VirtualCommand {
    private final VirtualContainer container;
    private final Set<String> disabled = new HashSet<>();

    public PackageCommand(VirtualContainer container) {
        this.container = container;
    }

    @Override public String name() {
        return "pm";
    }

    @Override public Capability capability(CommandContext context) {
        String sub = subcommand(context.args);
        if (sub == null) return Capability.PACKAGE_VISIBILITY;
        if (sub.startsWith("install") || sub.startsWith("uninstall")) {
            return Capability.PACKAGE_INSTALL;
        }
        if (sub.equals("enable") || sub.equals("disable") || sub.equals("disable-user")
                || sub.equals("suspend") || sub.equals("unsuspend")
                || sub.equals("hide") || sub.equals("unhide")) {
            return Capability.PACKAGE_FREEZE;
        }
        return Capability.PACKAGE_VISIBILITY;
    }

    private static String subcommand(String[] args) {
        if (args == null) return null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null) continue;
            if (arg.equals("--user")) { i++; continue; }
            if (arg.startsWith("-")) continue;
            return arg;
        }
        return null;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        String sub = subcommand(context.args);
        if (sub == null) return error("pm: no subcommand\n");
        ParsedArgs parsed = parserFor(sub).parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("pm: no subcommand\n");
        if (!sub.equals(pos.get(0))) sub = pos.get(0);
        return dispatch(context.pkg, sub, parsed);
    }

    private static OptionParser parserFor(String sub) {
        if ("list".equals(sub)) {
            return new OptionParser()
                    .value("--user", "--filter", "--display")
                    .flag("-r", "-d", "-g", "-t", "-k", "-s", "-3", "-f", "-u",
                            "-l", "-i", "-e", "--show-versioncode");
        }
        if (sub.startsWith("install")) {
            return new OptionParser()
                    .value("--user", "-i", "-S", "--install-location", "--abi", "-p")
                    .flag("-r", "-d", "-g", "-t", "-k", "-f", "-u", "--instant",
                            "--full");
        }
        if ("uninstall".equals(sub)) {
            return new OptionParser()
                    .value("--user", "-p")
                    .flag("-k", "-r", "-d", "--full");
        }
        if ("resolve-activity".equals(sub)) {
            return new OptionParser()
                    .value("--user", "-n", "-a", "-d", "-t", "-c", "--display", "-p")
                    .flag("--brief", "--components", "--full");
        }
        return new OptionParser()
                .value("--user", "-n", "-p", "--display", "--uid", "--filter")
                .flag("-r", "-d", "-g", "-t", "-k", "-s", "-3", "-f", "-u",
                        "-l", "-e", "--instant", "--brief", "--components",
                        "--full", "--show-versioncode");
    }

    private ShellCommandHandler.ShellResult dispatch(String requestingPackage,
                                                      String sub, ParsedArgs parsed) {
        switch (sub) {
            case "list": return list(requestingPackage, parsed);
            case "path": return path(requestingPackage, parsed);
            case "enable": return freeze(requestingPackage, parsed, false);
            case "disable":
            case "disable-user":
            case "suspend": return freeze(requestingPackage, parsed, true);
            case "unsuspend": return freeze(requestingPackage, parsed, false);
            case "clear": return clear(requestingPackage, parsed);
            case "install": return install(requestingPackage, parsed);
            case "uninstall": return uninstall(requestingPackage, parsed);
            case "grant":
            case "revoke": return permission(requestingPackage, parsed, sub.equals("grant"));
            case "hide":
            case "unhide": return hidden(requestingPackage, parsed, sub.equals("hide"));
            case "dump": return dump(requestingPackage, parsed);
            case "resolve-activity": return resolveActivity(requestingPackage, parsed);
            case "get-install-location": return ok("0[auto]\n");
            case "set-install-location": return ok("Success\n");
            default: return unsupported("pm " + sub);
        }
    }

    private ShellCommandHandler.ShellResult list(String requestingPackage, ParsedArgs parsed) {
        List<String> pos = parsed.positionals();
        int start = 1;
        if (start < pos.size() && pos.get(start).equals("packages")) start++;
        String filter = start < pos.size() ? pos.get(start) : parsed.value("--filter");
        boolean systemOnly = parsed.has("-s");
        boolean thirdPartyOnly = parsed.has("-3");
        boolean showPath = parsed.has("-f");
        boolean showInstaller = parsed.has("-i");
        boolean disabledOnly = parsed.has("-d");
        boolean enabledOnly = parsed.has("-e");

        List<String> packages = new ArrayList<>(container.listVirtualPackages(requestingPackage));
        boolean hasAndroid = false;
        for (String pkg : packages) if ("android".equals(pkg)) hasAndroid = true;
        if (!hasAndroid) packages.add("android");
        if (packages.isEmpty()) packages.add("android");
        Collections.sort(packages);

        StringBuilder out = new StringBuilder();
        for (String pkg : packages) {
            boolean isSystem = "android".equals(pkg);
            if (systemOnly && !isSystem) continue;
            if (thirdPartyOnly && isSystem) continue;
            boolean isDisabled = disabled.contains(pkg);
            if (disabledOnly && !isDisabled) continue;
            if (enabledOnly && isDisabled) continue;
            if (filter != null && !filter.isEmpty() && !pkg.contains(filter)) continue;
            if (showPath) {
                out.append("package:").append(apkPath(requestingPackage, pkg)).append(" ");
            } else {
                out.append("package:").append(pkg);
            }
            if (showInstaller) out.append(" installer=null");
            out.append("\n");
        }
        return ok(out.toString());
    }

    private String apkPath(String requestingPackage, String pkg) {
        if ("android".equals(pkg)) return "/system/framework/framework-res.apk";
        String path = container.getPackageApkPath(requestingPackage, pkg);
        return path != null ? path : "/data/app/" + pkg + "/base.apk";
    }

    private ShellCommandHandler.ShellResult path(String requestingPackage, ParsedArgs parsed) {
        String target = lastPositional(parsed);
        if (target == null) return error("pm path: missing package\n");
        if (!container.listVirtualPackages(requestingPackage).contains(target)
                && !"android".equals(target)) {
            return error("Package " + target + " not found\n");
        }
        return ok("package:" + apkPath(requestingPackage, target) + "\n");
    }

    private ShellCommandHandler.ShellResult freeze(String requestingPackage,
                                                   ParsedArgs parsed, boolean frozen) {
        String target = lastPositional(parsed);
        if (target == null) return error("pm: missing package\n");
        boolean result = container.setPackageFrozen(requestingPackage, target, frozen);
        if (!result) return error("Failed to change state of " + target + "\n");
        if (frozen) disabled.add(target); else disabled.remove(target);
        return ok("Package " + target + " new state: "
                + (frozen ? "disabled" : "enabled") + "\n");
    }

    private ShellCommandHandler.ShellResult clear(String requestingPackage, ParsedArgs parsed) {
        String target = lastPositional(parsed);
        if (target == null) return error("pm clear: missing package\n");
        return container.clearPackageData(requestingPackage, target)
                ? ok("Success\n") : error("Failed\n");
    }

    private ShellCommandHandler.ShellResult install(String requestingPackage, ParsedArgs parsed) {
        String apk = lastPositional(parsed);
        if (apk == null) return error("pm install: missing apk\n");
        String resolved = container.resolveShellPath(requestingPackage, apk);
        return container.installPackage(requestingPackage, resolved)
                ? ok("Success\n") : error("Failure [INSTALL_FAILED]\n");
    }

    private ShellCommandHandler.ShellResult uninstall(String requestingPackage, ParsedArgs parsed) {
        String target = lastPositional(parsed);
        if (target == null) return error("pm uninstall: missing package\n");
        return container.uninstallPackage(requestingPackage, target)
                ? ok("Success\n") : error("Failure [DELETE_FAILED]\n");
    }

    private ShellCommandHandler.ShellResult permission(String requestingPackage,
                                                       ParsedArgs parsed, boolean grant) {
        List<String> pos = parsed.positionals();
        if (pos.size() < 3) return error("pm " + (grant ? "grant" : "revoke")
                + ": usage <package> <permission>\n");
        String target = pos.get(1);
        String permission = pos.get(2);
        return container.grantPermission(requestingPackage, target, permission, grant)
                ? ok("") : error("Failed to " + (grant ? "grant " : "revoke ")
                        + permission + "\n");
    }

    private ShellCommandHandler.ShellResult hidden(String requestingPackage,
                                                   ParsedArgs parsed, boolean hidden) {
        String target = lastPositional(parsed);
        if (target == null) return error("pm: missing package\n");
        return container.setPackageHidden(requestingPackage, target, hidden)
                ? ok("Package " + target + " new hidden state: " + hidden + "\n")
                : error("Failed to " + (hidden ? "hide " : "unhide ") + target + "\n");
    }

    private ShellCommandHandler.ShellResult dump(String requestingPackage, ParsedArgs parsed) {
        String target = lastPositional(parsed);
        if (target == null) return error("pm dump: missing package\n");
        if (!container.listVirtualPackages(requestingPackage).contains(target)
                && !"android".equals(target)) {
            return error("Package " + target + " not found\n");
        }
        return ok("Package [" + target + "]\n"
                + "  codePath=" + apkPath(requestingPackage, target) + "\n"
                + "  userId=0\n"
                + "  enabled=" + (disabled.contains(target) ? 0 : 1) + "\n");
    }

    private ShellCommandHandler.ShellResult resolveActivity(String requestingPackage,
                                                            ParsedArgs parsed) {
        String component = parsed.value("-n");
        if (component == null) {
            List<String> pos = parsed.positionals();
            for (int i = 1; i < pos.size(); i++) {
                if (pos.get(i).contains("/")) { component = pos.get(i); break; }
            }
        }
        if (component == null) return unsupported("pm resolve-activity (missing component)");
        String pkg = component.split("/", 2)[0];
        if (!container.listVirtualPackages(requestingPackage).contains(pkg)) {
            return error("No activity found\n");
        }
        if (parsed.has("--brief")) return ok(component + "\n");
        return ok("priority=0 preferredOrder=0 match=0x0 specificIndex=-1 isDefault=true\n"
                + "  " + component + "\n");
    }

    private static String lastPositional(ParsedArgs parsed) {
        List<String> pos = parsed.positionals();
        return pos.isEmpty() ? null : pos.get(pos.size() - 1);
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }

    private static ShellCommandHandler.ShellResult unsupported(String what) {
        return new ShellCommandHandler.ShellResult(127, "",
                "Unsupported in VirtualShizuku yet: " + what + "\n");
    }
}
