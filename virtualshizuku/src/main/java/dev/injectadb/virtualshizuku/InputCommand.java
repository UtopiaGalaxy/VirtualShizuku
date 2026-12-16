package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

/** {@code input} routed through the policy-gated device bridge. */
public final class InputCommand implements VirtualCommand {
    private final VirtualShell.DeviceSink device;

    public InputCommand(VirtualShell.DeviceSink device) {
        this.device = device;
    }

    @Override public String name() {
        return "input";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.INPUT_INJECTION;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        return device != null ? device.input(context.pkg, context.args)
                : new ShellCommandHandler.ShellResult(127, "",
                        "Unsupported in VirtualShizuku yet: input\n");
    }
}
