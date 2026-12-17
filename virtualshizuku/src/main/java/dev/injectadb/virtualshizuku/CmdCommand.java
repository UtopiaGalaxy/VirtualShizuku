package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

/**
 * {@code cmd <service> ...} dynamic dispatcher. The selected service reuses
 * its schema-routed top-level handler, so option validation is done by that
 * child command after dispatch.
 */
public final class CmdCommand extends SchemaCommand {
    private static final String[] SERVICES = {
            "package", "activity", "appops", "input",
            "window", "user", "connectivity", "notification", "power",
            "bluetooth_manager"
    };

    private final CommandRouter router;

    public CmdCommand(CommandRouter router) {
        super(buildSchema(router));
        this.router = router;
    }

    private static CommandSchema buildSchema(CommandRouter router) {
        return CommandSchema.builder("cmd")
                .capability(Capability.SHELL_COMMANDS)
                .flag("-l", "--list")
                .allowUnknownOptions(true)
                .handle((ctx, args) -> dispatch(router, ctx))
                .build();
    }

    @Override public Capability capability(CommandContext context) {
        if (context.args.length == 0) return Capability.SHELL_COMMANDS;
        String service = context.args[0];
        if (service == null || service.startsWith("-")) return Capability.SHELL_COMMANDS;
        VirtualCommand target = isService(service) ? router.find(service) : null;
        if (target == null) return Capability.SHELL_COMMANDS;
        return target.capability(context.shift(1, service));
    }

    private static ShellCommandHandler.ShellResult dispatch(CommandRouter router,
                                                            CommandContext context) {
        if (context.args.length == 0) return error("cmd: no service\n");
        String service = context.args[0];
        if ("-l".equals(service) || "--list".equals(service) || "list".equals(service)) {
            StringBuilder out = new StringBuilder();
            for (String name : SERVICES) out.append(name).append("\n");
            return ok(out.toString());
        }
        if (service.startsWith("-")) {
            return error("cmd: usage cmd <service> [args]\n");
        }
        VirtualCommand target = isService(service) ? router.find(service) : null;
        if (target == null) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported cmd service in VirtualShizuku yet: " + service
                            + "\nSupported: " + supportedServices() + "\n");
        }
        return target.execute(context.shift(1, service));
    }

    private static boolean isService(String name) {
        for (String service : SERVICES) {
            if (service.equals(name)) return true;
        }
        return false;
    }

    private static String supportedServices() {
        StringBuilder out = new StringBuilder();
        for (String name : SERVICES) {
            if (out.length() > 0) out.append(", ");
            out.append(name);
        }
        return out.toString();
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
}
