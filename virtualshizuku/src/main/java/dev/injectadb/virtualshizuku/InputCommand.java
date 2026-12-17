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
                .value("--target")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) {
                        return ShellCommandHandler.ShellResult.error("input: no subcommand\n");
                    }
                    return new ShellCommandHandler.ShellResult(127, "",
                            "Unsupported input subcommand: " + first + "\n");
                });
        for (String sub : new String[]{"tap", "swipe", "keyevent", "text"}) {
            root.node(sub).handle((ctx, args) -> input(device, ctx, args, sub));
        }
        return root.build();
    }

    private static ShellCommandHandler.ShellResult input(VirtualShell.DeviceSink device,
                                                          CommandContext context,
                                                          ParsedArgs args, String sub) {
        if (device == null) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: input\n");
        }
        String target = args.value("--target");
        String[] operands = args.positionalArray();
        String[] inputArgs = new String[operands.length + 1];
        inputArgs[0] = sub;
        System.arraycopy(operands, 0, inputArgs, 1, operands.length);
        return device.input(context.pkg, target, inputArgs);
    }
}
