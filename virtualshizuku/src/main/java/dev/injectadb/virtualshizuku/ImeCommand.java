package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualDeviceService;

/** {@code ime} list/enable/disable/set/reset over virtual property state. */
public final class ImeCommand extends SchemaCommand {
    public ImeCommand(VirtualDeviceService device) {
        super(buildSchema(device));
    }

    private static CommandSchema buildSchema(VirtualDeviceService device) {
        CommandSchema.Builder root = CommandSchema.builder("ime")
                .capability(Capability.SHELL_COMMANDS)
                .value("--user", "--display")
                .flag("-s", "-a", "-h", "--help")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("ime: no subcommand\n");
                    return new ShellCommandHandler.ShellResult(127, "",
                            "Unsupported in VirtualShizuku yet: ime " + first + "\n");
                });
        root.node("list").handle((ctx, args) -> ok(""));
        root.node("enable").handle((ctx, args) -> {
            if (args.positional(0) == null) return error("ime enable: missing id\n");
            return ok("");
        });
        root.node("disable").handle((ctx, args) -> {
            if (args.positional(0) == null) return error("ime disable: missing id\n");
            return ok("");
        });
        root.node("set").handle((ctx, args) -> {
            String id = args.positional(0);
            if (id == null) return error("ime set: missing id\n");
            device.setProperty("persist.sys.ime.current", id);
            return ok("");
        });
        root.node("reset").handle((ctx, args) -> {
            device.setProperty("persist.sys.ime.current", "");
            return ok("");
        });
        root.node("help").handle((ctx, args) -> ok("ime list|enable|disable|set|reset\n"));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
}
