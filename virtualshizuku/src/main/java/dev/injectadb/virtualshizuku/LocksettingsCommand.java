package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualDeviceService;

/** {@code locksettings}: schema-routed state queries and safe toggles. */
public final class LocksettingsCommand extends SchemaCommand {
    public LocksettingsCommand(VirtualDeviceService device) {
        super(buildSchema(device));
    }

    private static CommandSchema buildSchema(VirtualDeviceService device) {
        CommandSchema.Builder root = CommandSchema.builder("locksettings")
                .capability(Capability.SETTINGS_WRITE)
                .value("--user", "--old", "--new", "--password", "--pattern",
                        "--lock-type", "--trust-agent")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("locksettings: no subcommand\n");
                    return unsupported("locksettings " + first);
                });
        root.node("get-disabled").handle((ctx, args) ->
                ok((device.lockscreenDisabled() ? "true" : "false") + "\n"));
        root.node("set-disabled").handle((ctx, args) -> {
            String value = args.positional(0);
            if (value == null) return error("locksettings set-disabled: missing value\n");
            device.setLockscreenDisabled(Boolean.parseBoolean(value));
            return ok("");
        });
        root.node("clear").handle((ctx, args) -> ok(""));
        root.node("verify").handle((ctx, args) -> ok("true\n"));
        return root.build();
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
