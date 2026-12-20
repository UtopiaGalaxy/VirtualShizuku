package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.service.VirtualPackageService;

import java.util.List;

/** {@code pm} and {@code cmd package}: schema-routed package manager CLI. */
public final class PackageCommand extends SchemaCommand {
    public PackageCommand(VirtualPackageService packages) {
        super(buildSchema(packages));
    }

    private static CommandSchema buildSchema(VirtualPackageService packages) {
        CommandSchema.Builder root = CommandSchema.builder("pm")
                .value("--user", "--display")
                .capability(Capability.PACKAGE_VISIBILITY)
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("pm: no subcommand\n");
                    return unsupported("pm " + first);
                });

        CommandSchema.Builder list = root.node("list")
                .value("--filter")
                .flag("-r", "-d", "-g", "-t", "-k", "-s", "-3", "-f", "-u",
                        "-l", "-i", "-e", "--show-versioncode")
                .handle((ctx, args) -> listPackages(packages, ctx.pkg, args));
        list.node("packages").handle((ctx, args) -> listPackages(packages, ctx.pkg, args));
        list.node("features").handle((ctx, args) -> listFeatures(packages));

        root.node("path").handle((ctx, args) -> path(packages, ctx.pkg, args));
        root.node("enable").capability(Capability.PACKAGE_FREEZE)
                .handle((ctx, args) -> freeze(packages, ctx.pkg, args, false));
        for (String name : new String[]{"disable", "disable-user", "suspend"}) {
            root.node(name).capability(Capability.PACKAGE_FREEZE)
                    .handle((ctx, args) -> freeze(packages, ctx.pkg, args, true));
        }
        root.node("unsuspend").capability(Capability.PACKAGE_FREEZE)
                .handle((ctx, args) -> freeze(packages, ctx.pkg, args, false));
        root.node("clear").handle((ctx, args) -> clear(packages, ctx.pkg, args));
        root.node("install").capability(Capability.PACKAGE_INSTALL)
                .value("-i", "-S", "--install-location", "--abi", "-p")
                .flag("-r", "-d", "-g", "-t", "-k", "-f", "-u", "--instant", "--full")
                .handle((ctx, args) -> install(packages, ctx, args));
        root.node("install-create").capability(Capability.PACKAGE_INSTALL)
                .value("-S", "-p", "-i", "--install-location", "--abi")
                .flag("-r", "-d", "-g", "-t", "--instant", "--full")
                .handle((ctx, args) -> installCreate(packages, ctx.pkg, args));
        root.node("install-write").capability(Capability.PACKAGE_INSTALL)
                .value("-S", "-p")
                .handle((ctx, args) -> installWrite(packages, ctx.pkg, args, ctx));
        root.node("install-commit").capability(Capability.PACKAGE_INSTALL)
                .handle((ctx, args) -> installCommit(packages, ctx.pkg, args));
        root.node("install-abandon").capability(Capability.PACKAGE_INSTALL)
                .handle((ctx, args) -> installAbandon(packages, ctx.pkg, args));
        root.node("uninstall").capability(Capability.PACKAGE_INSTALL)
                .value("-p")
                .flag("-k", "-r", "-d", "--full")
                .handle((ctx, args) -> uninstall(packages, ctx.pkg, args));
        root.node("grant").handle((ctx, args) -> permission(packages, ctx.pkg, args, true));
        root.node("revoke").handle((ctx, args) -> permission(packages, ctx.pkg, args, false));
        root.node("hide").capability(Capability.PACKAGE_FREEZE)
                .handle((ctx, args) -> hidden(packages, ctx.pkg, args, true));
        root.node("unhide").capability(Capability.PACKAGE_FREEZE)
                .handle((ctx, args) -> hidden(packages, ctx.pkg, args, false));
        root.node("dump").handle((ctx, args) -> dump(packages, ctx.pkg, args));
        root.node("resolve-activity")
                .value("-n", "-a", "-d", "-t", "-c", "--display", "-p")
                .flag("--brief", "--components", "--full")
                .handle((ctx, args) -> resolveActivity(packages, ctx.pkg, args));
        root.node("get-install-location").handle((ctx, args) -> ok("0[auto]\n"));
        root.node("set-install-location").handle((ctx, args) -> ok("Success\n"));
        root.node("has-feature").value("--name")
                .handle((ctx, args) -> hasFeature(packages, args));
        root.node("list-features").handle((ctx, args) -> listFeatures(packages));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult listPackages(VirtualPackageService packages,
                                                                String requestingPackage,
                                                                ParsedArgs args) {
        String filter = args.positional(0);
        if (filter == null) filter = args.value("--filter");
        boolean systemOnly = args.has("-s");
        boolean thirdPartyOnly = args.has("-3");
        boolean showPath = args.has("-f");
        boolean showInstaller = args.has("-i");
        boolean disabledOnly = args.has("-d");
        boolean enabledOnly = args.has("-e");

        StringBuilder out = new StringBuilder();
        for (VirtualPackageService.Entry entry : packages.packages(requestingPackage)) {
            String pkg = entry.packageName;
            // Hidden packages are intentionally absent from pm listings even
            // when the container's legacy list still includes them.
            if (entry.hidden) continue;
            if (systemOnly && !entry.system) continue;
            if (thirdPartyOnly && entry.system) continue;
            boolean isDisabled = !entry.enabled;
            if (disabledOnly && !isDisabled) continue;
            if (enabledOnly && isDisabled) continue;
            if (filter != null && !filter.isEmpty() && !pkg.contains(filter)) continue;
            if (showPath) {
                out.append("package:").append(entry.apkPath).append(" ");
            } else {
                out.append("package:").append(pkg);
            }
            if (showInstaller) out.append(" installer=null");
            out.append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult path(VirtualPackageService packages,
                                                         String requestingPackage, ParsedArgs args) {
        String target = lastPositional(args);
        if (target == null) return error("pm path: missing package\n");
        if (!packages.contains(requestingPackage, target)) {
            return error("Package " + target + " not found\n");
        }
        StringBuilder out = new StringBuilder();
        for (String path : packages.apkPaths(requestingPackage, target)) {
            out.append("package:").append(path).append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult freeze(VirtualPackageService packages,
                                                           String requestingPackage,
                                                           ParsedArgs args, boolean frozen) {
        String target = lastPositional(args);
        if (target == null) return error("pm: missing package\n");
        boolean result = packages.setEnabled(requestingPackage, target, !frozen);
        if (!result) return error("Failed to change state of " + target + "\n");
        return ok("Package " + target + " new state: "
                + (frozen ? "disabled" : "enabled") + "\n");
    }

    private static ShellCommandHandler.ShellResult clear(VirtualPackageService packages,
                                                          String requestingPackage, ParsedArgs args) {
        String target = lastPositional(args);
        if (target == null) return error("pm clear: missing package\n");
        return packages.clearData(requestingPackage, target)
                ? ok("Success\n") : error("Failed\n");
    }

    private static ShellCommandHandler.ShellResult install(VirtualPackageService packages,
                                                            CommandContext context,
                                                            ParsedArgs args) {
        String requestingPackage = context.pkg;
        String apk = lastPositional(args);
        int userId = args.userId();
        if (userId < 0) return error("pm install: invalid --user\n");
        if (apk == null || "-".equals(apk)) {
            byte[] stdin = context.readStdin();
            if (stdin == null) return error("pm install: missing apk\n");
            return installResult(packages.installStreaming(requestingPackage,
                    stdin, args.has("-r"), args.has("-d"),
                    args.has("-g"), userId));
        }
        VirtualContainer.InstallSessionResult result = packages.install(
                requestingPackage, apk, args.has("-r"), args.has("-d"),
                args.has("-g"), userId);
        return installResult(result);
    }

    private static ShellCommandHandler.ShellResult installCreate(VirtualPackageService packages,
                                                                 String requestingPackage,
                                                                 ParsedArgs args) {
        int userId = args.userId();
        if (userId < 0) return error("pm install-create: invalid --user\n");
        String packageName = args.value("-p");
        int sessionId = packages.createInstallSession(requestingPackage, packageName,
                args.has("-r"), args.has("-d"), args.has("-g"), userId);
        if (sessionId < 0) {
            return new ShellCommandHandler.ShellResult(1, "",
                    "Failure [INSTALL_FAILED_INTERNAL_ERROR: install session creation failed]\n");
        }
        return ok("Success: created install session [" + sessionId + "]\n");
    }

    private static ShellCommandHandler.ShellResult installWrite(VirtualPackageService packages,
                                                                String requestingPackage,
                                                                ParsedArgs args,
                                                                CommandContext context) {
        List<String> pos = args.positionals();
        if (pos.size() < 2) {
            return error("pm install-write: usage <sessionId> <splitName> [path]\n");
        }
        int sessionId;
        try {
            sessionId = Integer.parseInt(pos.get(0));
        } catch (NumberFormatException e) {
            return error("pm install-write: invalid session id " + pos.get(0) + "\n");
        }
        String splitName = pos.get(1);
        String path = pos.size() >= 3 ? pos.get(2) : null;
        boolean written;
        if (path == null || "-".equals(path)) {
            byte[] stdin = context.readStdin();
            if (stdin == null || stdin.length == 0) {
                return new ShellCommandHandler.ShellResult(1, "",
                        "Failure [INSTALL_FAILED_INVALID_APK: no apk path or stdin]\n");
            }
            written = packages.writeInstallSession(requestingPackage, sessionId,
                    splitName, stdin);
        } else {
            written = packages.writeInstallSession(requestingPackage, sessionId,
                    splitName, path);
        }
        if (!written) {
            return new ShellCommandHandler.ShellResult(1, "",
                    "Failure [INSTALL_FAILED_INVALID_APK: failed to write "
                            + splitName + "]\n");
        }
        return ok("Success: streamed " + splitName + "\n");
    }

    private static ShellCommandHandler.ShellResult installCommit(VirtualPackageService packages,
                                                                 String requestingPackage,
                                                                 ParsedArgs args) {
        Integer sessionId = sessionId(args, "install-commit");
        if (sessionId == null) return error("pm install-commit: invalid session id\n");
        return installResult(packages.commitInstallSession(requestingPackage, sessionId));
    }

    private static ShellCommandHandler.ShellResult installAbandon(VirtualPackageService packages,
                                                                  String requestingPackage,
                                                                  ParsedArgs args) {
        Integer sessionId = sessionId(args, "install-abandon");
        if (sessionId == null) return error("pm install-abandon: invalid session id\n");
        if (!packages.abandonInstallSession(requestingPackage, sessionId)) {
            return new ShellCommandHandler.ShellResult(1, "",
                    "Failure [INSTALL_FAILED_INTERNAL_ERROR: failed to abandon session]\n");
        }
        return ok("Success\n");
    }

    private static Integer sessionId(ParsedArgs args, String command) {
        String value = args.positional(0);
        if (value == null) return null;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static ShellCommandHandler.ShellResult installResult(
            VirtualContainer.InstallSessionResult result) {
        if (result == null) {
            return new ShellCommandHandler.ShellResult(1, "",
                    "Failure [INSTALL_FAILED_INTERNAL_ERROR]\n");
        }
        if (result.success) return ok("Success\n");
        StringBuilder out = new StringBuilder("Failure [");
        out.append(result.errorCode != null
                ? result.errorCode : "INSTALL_FAILED_INTERNAL_ERROR");
        if (result.message != null && !result.message.isEmpty()) {
            out.append(": ").append(result.message);
        }
        out.append("]\n");
        return new ShellCommandHandler.ShellResult(1, "", out.toString());
    }

    private static ShellCommandHandler.ShellResult uninstall(VirtualPackageService packages,
                                                              String requestingPackage, ParsedArgs args) {
        String target = lastPositional(args);
        if (target == null) return error("pm uninstall: missing package\n");
        return packages.uninstall(requestingPackage, target, args.has("-k"))
                ? ok("Success\n") : error("Failure [DELETE_FAILED_INTERNAL_ERROR]\n");
    }

    private static ShellCommandHandler.ShellResult permission(VirtualPackageService packages,
                                                               String requestingPackage,
                                                               ParsedArgs args, boolean grant) {
        List<String> pos = args.positionals();
        if (pos.size() < 2) return error("pm " + (grant ? "grant" : "revoke")
                + ": usage <package> <permission>\n");
        String target = pos.get(0);
        String permission = pos.get(1);
        if (!packages.isInstalled(requestingPackage, target)) {
            return error("Error: package " + target + " is not installed\n");
        }
        if (!packages.hasRequestedPermission(requestingPackage, target, permission)) {
            return error("Package " + target + " has not requested permission "
                    + permission + "\n");
        }
        return packages.grantPermission(requestingPackage, target, permission, grant)
                ? ok("") : error("Error: failed to " + (grant ? "grant " : "revoke ")
                        + permission + " for " + target + "\n");
    }

    private static ShellCommandHandler.ShellResult hidden(VirtualPackageService packages,
                                                           String requestingPackage,
                                                           ParsedArgs args, boolean hidden) {
        String target = lastPositional(args);
        if (target == null) return error("pm: missing package\n");
        return packages.setHidden(requestingPackage, target, hidden)
                ? ok("Package " + target + " new hidden state: " + hidden + "\n")
                : error("Failed to " + (hidden ? "hide " : "unhide ") + target + "\n");
    }

    private static ShellCommandHandler.ShellResult dump(VirtualPackageService packages,
                                                         String requestingPackage, ParsedArgs args) {
        String target = lastPositional(args);
        if (target == null) return error("pm dump: missing package\n");
        if (!packages.contains(requestingPackage, target)) {
            return error("Package " + target + " not found\n");
        }
        return ok("Package [" + target + "]\n"
                + "  codePath=" + packages.apkPath(requestingPackage, target) + "\n"
                + "  userId=0\n"
                + "  enabled=" + (packages.isEnabled(requestingPackage, target) ? 1 : 0) + "\n");
    }

    private static ShellCommandHandler.ShellResult resolveActivity(VirtualPackageService packages,
                                                                    String requestingPackage,
                                                                    ParsedArgs args) {
        String component = args.value("-n");
        if (component == null) {
            for (String positional : args.positionals()) {
                if (positional.contains("/")) { component = positional; break; }
            }
        }
        if (component == null) return unsupported("pm resolve-activity (missing component)");
        String pkg = component.split("/", 2)[0];
        if (!packages.contains(requestingPackage, pkg)) {
            return error("No activity found\n");
        }
        if (args.has("--brief")) return ok(component + "\n");
        return ok("priority=0 preferredOrder=0 match=0x0 specificIndex=-1 isDefault=true\n"
                + "  " + component + "\n");
    }

    private static ShellCommandHandler.ShellResult listFeatures(VirtualPackageService packages) {
        StringBuilder out = new StringBuilder();
        for (String feature : packages.features()) {
            out.append("feature:").append(feature).append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult hasFeature(VirtualPackageService packages,
                                                               ParsedArgs args) {
        String name = args.positional(0);
        if (name == null) name = args.value("--name");
        if (name == null) return error("pm has-feature: missing feature name\n");
        return packages.hasFeature(name) ? ok("") : new ShellCommandHandler.ShellResult(1, "", "");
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
