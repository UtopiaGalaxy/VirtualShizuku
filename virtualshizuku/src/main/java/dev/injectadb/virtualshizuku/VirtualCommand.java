package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

/**
 * One registered virtual shell command family. Adding a command should mean
 * adding a handler here (or one service method), not editing a giant switch.
 */
public interface VirtualCommand {
    String name();

    default Capability capability(CommandContext context) {
        return Capability.SHELL_COMMANDS;
    }

    ShellCommandHandler.ShellResult execute(CommandContext context);
}
