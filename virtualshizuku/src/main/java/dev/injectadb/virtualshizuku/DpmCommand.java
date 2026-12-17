package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

/** {@code dpm} device/profile owner and active-admin commands. */
public final class DpmCommand extends SchemaCommand {
    public DpmCommand(VirtualContainer container) {
        super(buildSchema(container));
    }

    private static CommandSchema buildSchema(VirtualContainer container) {
        CommandSchema.Builder root = CommandSchema.builder("dpm")
                .capability(Capability.SHELL_COMMANDS)
                .value("--user", "-u", "--name")
                .flag("-h", "--help")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("Usage: dpm <command>\n");
                    return error("Error: dpm " + first
                            + " is not supported in VirtualShizuku\n");
                });
        root.node("set-device-owner").handle((ctx, args) ->
                setOwner(container, ctx, args, true));
        root.node("set-profile-owner").handle((ctx, args) ->
                setOwner(container, ctx, args, false));
        root.node("set-active-admin").handle((ctx, args) ->
                setAdmin(container, ctx, args, true));
        root.node("remove-active-admin").handle((ctx, args) ->
                setAdmin(container, ctx, args, false));
        for (String name : new String[]{"get-device-owner", "get-profile-owner",
                "list-bugreporting-info"}) {
            root.node(name).handle((ctx, args) ->
                    error("Error: " + name + " is not supported in VirtualShizuku\n"));
        }
        return root.build();
    }

    private static ShellCommandHandler.ShellResult setOwner(VirtualContainer container,
                                                             CommandContext context,
                                                             ParsedArgs args, boolean deviceOwner) {
        String component = args.positional(0);
        if (component == null) return error("Error: no component specified\n");
        String ownerPkg = componentOwnerPackage(component);
        if (ownerPkg == null
                || !container.listVirtualPackages(context.pkg).contains(ownerPkg)) {
            return error("Error: package " + ownerPkg
                    + " is not installed in container\n");
        }
        boolean success = deviceOwner
                ? container.setDeviceOwner(context.pkg, component)
                : container.setProfileOwner(context.pkg, component);
        return success ? ok("Success: " + (deviceOwner
                ? "Device owner set to package " : "Profile owner set to package ")
                + ownerPkg + "\nActive admin set to component " + component + "\n")
                : error("Error: failed to set owner\n");
    }

    private static ShellCommandHandler.ShellResult setAdmin(VirtualContainer container,
                                                            CommandContext context,
                                                            ParsedArgs args, boolean active) {
        String component = args.positional(0);
        if (component == null) return error("Error: no component specified\n");
        boolean success = container.setAdminActive(context.pkg, component, active);
        return success ? ok("Success\n") : error("Error: failed to change admin\n");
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
