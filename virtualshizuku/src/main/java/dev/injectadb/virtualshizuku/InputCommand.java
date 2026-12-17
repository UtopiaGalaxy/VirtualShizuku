package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

/** {@code input} subcommands routed through the policy-gated device bridge. */
public final class InputCommand extends SchemaCommand {
    public InputCommand(VirtualShell.DeviceSink device) {
        super(buildSchema(device));
    }

    private static CommandSchema buildSchema(VirtualShell.DeviceSink device) {
        CommandSchema.Builder root = CommandSchema.builder("input")
                .capability(Capability.INPUT_INJECTION)
                .handle((ctx, args) -> input(device, ctx));
        for (String sub : new String[]{"tap", "swipe", "keyevent", "text"}) {
            root.node(sub).handle((ctx, args) -> input(device, ctx));
        }
        return root.build();
    }

    private static ShellCommandHandler.ShellResult input(VirtualShell.DeviceSink device,
                                                          CommandContext context) {
        return device != null ? device.input(context.pkg, context.args)
                : new ShellCommandHandler.ShellResult(127, "",
                        "Unsupported in VirtualShizuku yet: input\n");
    }
}
