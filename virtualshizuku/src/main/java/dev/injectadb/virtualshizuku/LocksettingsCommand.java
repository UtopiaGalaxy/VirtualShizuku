package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.List;

/** {@code locksettings} state queries and safe toggles. */
public final class LocksettingsCommand implements VirtualCommand {
    private final VirtualDeviceState state;

    public LocksettingsCommand(VirtualDeviceState state) {
        this.state = state;
    }

    @Override public String name() {
        return "locksettings";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SETTINGS_WRITE;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--old", "--new", "--password", "--pattern",
                        "--lock-type", "--trust-agent")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("locksettings: no subcommand\n");
        String sub = pos.get(0);
        switch (sub) {
            case "get-disabled":
                return ok((state.lockscreenDisabled() ? "true" : "false") + "\n");
            case "set-disabled":
                if (pos.size() < 2) return error("locksettings set-disabled: missing value\n");
                state.setLockscreenDisabled(Boolean.parseBoolean(pos.get(1)));
                return ok("");
            case "clear":
                return ok("");
            case "verify":
                return ok("true\n");
            default:
                return unsupported("locksettings " + sub);
        }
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
