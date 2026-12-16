package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.List;

/** {@code ime} list/enable/disable/set/reset over virtual input-method state. */
public final class ImeCommand implements VirtualCommand {
    private final VirtualDeviceState state;

    public ImeCommand(VirtualDeviceState state) {
        this.state = state;
    }

    @Override public String name() {
        return "ime";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SHELL_COMMANDS;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--display")
                .flag("-s", "-a", "-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("ime: no subcommand\n");
        String sub = pos.get(0);
        switch (sub) {
            case "list":
                return ok("");
            case "enable":
            case "disable":
                if (pos.size() < 2) return error("ime " + sub + ": missing id\n");
                return ok("");
            case "set":
                if (pos.size() < 2) return error("ime set: missing id\n");
                state.setProperty("persist.sys.ime.current", pos.get(1));
                return ok("");
            case "reset":
                state.setProperty("persist.sys.ime.current", "");
                return ok("");
            case "help":
                return ok("ime list|enable|disable|set|reset\n");
            default:
                return new ShellCommandHandler.ShellResult(127, "",
                        "Unsupported in VirtualShizuku yet: ime " + sub + "\n");
        }
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
}
