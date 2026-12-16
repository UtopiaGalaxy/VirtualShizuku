package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.List;

/** {@code appops} and {@code cmd appops}. */
public final class AppOpsCommand implements VirtualCommand {
    private final VirtualContainer container;

    public AppOpsCommand(VirtualContainer container) {
        this.container = container;
    }

    @Override public String name() {
        return "appops";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.APP_OPS_WRITE;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--uid", "--package", "--attribution", "--mode",
                        "--op")
                .flag("-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("appops: no subcommand\n");
        String sub = pos.get(0);
        switch (sub) {
            case "get": {
                String target = parsed.value("--package");
                if (target == null && pos.size() > 1) target = pos.get(1);
                if (target == null) return error("appops get: missing package\n");
                String ops = container.getAppOps(context.pkg, target);
                return ok(ops != null ? ops : "No operations.\n");
            }
            case "set": {
                String target = parsed.value("--package");
                String op = parsed.value("--op");
                String mode = parsed.value("--mode");
                if (pos.size() > 1 && target == null) target = pos.get(1);
                if (pos.size() > 2 && op == null) op = pos.get(2);
                if (pos.size() > 3 && mode == null) mode = pos.get(3);
                if (target == null || op == null || mode == null) {
                    return error("appops set: usage <package> <op> <mode>\n");
                }
                return container.setAppOp(context.pkg, target, op, mode)
                        ? ok("") : error("Failed to set appop\n");
            }
            case "reset": {
                String target = parsed.value("--package");
                if (target == null && pos.size() > 1) target = pos.get(1);
                return ok("");
            }
            case "write":
                return ok("Success\n");
            default:
                return unsupported("appops " + sub);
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
