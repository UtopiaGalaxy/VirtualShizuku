package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.List;

/** {@code dpm} device/profile owner and active-admin commands. */
public final class DpmCommand implements VirtualCommand {
    private final VirtualContainer container;

    public DpmCommand(VirtualContainer container) {
        this.container = container;
    }

    @Override public String name() {
        return "dpm";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SHELL_COMMANDS;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "-u", "--name")
                .flag("-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("Usage: dpm <command>\n");
        String sub = pos.get(0);
        switch (sub) {
            case "set-device-owner":
            case "set-profile-owner": {
                if (pos.size() < 2) return error("Error: no component specified\n");
                String component = pos.get(1);
                String ownerPkg = componentOwnerPackage(component);
                if (ownerPkg == null
                        || !container.listVirtualPackages(context.pkg).contains(ownerPkg)) {
                    return error("Error: package " + ownerPkg
                            + " is not installed in container\n");
                }
                boolean success = sub.equals("set-device-owner")
                        ? container.setDeviceOwner(context.pkg, component)
                        : container.setProfileOwner(context.pkg, component);
                return success ? ok("Success: " + (sub.equals("set-device-owner")
                        ? "Device owner set to package " : "Profile owner set to package ")
                        + ownerPkg + "\nActive admin set to component " + component + "\n")
                        : error("Error: failed to set owner\n");
            }
            case "set-active-admin":
            case "remove-active-admin": {
                if (pos.size() < 2) return error("Error: no component specified\n");
                String component = pos.get(1);
                boolean success = container.setAdminActive(context.pkg, component,
                        sub.equals("set-active-admin"));
                return success ? ok("Success\n") : error("Error: failed to change admin\n");
            }
            case "get-device-owner":
            case "get-profile-owner":
            case "list-bugreporting-info":
                return error("Error: " + sub + " is not supported in VirtualShizuku\n");
            default:
                return error("Error: dpm " + sub + " is not supported in VirtualShizuku\n");
        }
    }

    private static String componentOwnerPackage(String component) {
        if (component == null) return null;
        int slash = component.indexOf('/');
        return slash > 0 ? component.substring(0, slash) : null;
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
}
