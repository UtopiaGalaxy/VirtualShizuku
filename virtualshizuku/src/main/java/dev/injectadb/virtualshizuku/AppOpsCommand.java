package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualAppOpsService;

import java.util.List;

/** {@code appops} and {@code cmd appops}: schema-routed AppOps CLI. */
public final class AppOpsCommand extends SchemaCommand {
    public AppOpsCommand(VirtualAppOpsService appOps) {
        super(buildSchema(appOps));
    }

    private static CommandSchema buildSchema(VirtualAppOpsService appOps) {
        CommandSchema.Builder root = CommandSchema.builder("appops")
                .capability(Capability.APP_OPS_WRITE)
                .value("--user", "--uid", "--package", "--attribution", "--mode", "--op")
                .flag("-h", "--help")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("appops: no subcommand\n");
                    return unsupported("appops " + first);
                });
        root.node("get").handle((ctx, args) -> get(appOps, ctx.pkg, args));
        root.node("set").handle((ctx, args) -> set(appOps, ctx.pkg, args));
        root.node("reset").handle((ctx, args) -> reset(ctx.pkg, args));
        root.node("write").handle((ctx, args) -> ok("Success\n"));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult get(VirtualAppOpsService appOps,
                                                       String requestingPackage, ParsedArgs args) {
        String target = args.value("--package");
        if (target == null) target = args.positional(0);
        if (target == null) return error("appops get: missing package\n");
        return ok(appOps.get(requestingPackage, target));
    }

    private static ShellCommandHandler.ShellResult set(VirtualAppOpsService appOps,
                                                       String requestingPackage, ParsedArgs args) {
        List<String> pos = args.positionals();
        String target = args.value("--package");
        String op = args.value("--op");
        String mode = args.value("--mode");
        if (target == null && pos.size() > 0) target = pos.get(0);
        if (op == null && pos.size() > 1) op = pos.get(1);
        if (mode == null && pos.size() > 2) mode = pos.get(2);
        if (target == null || op == null || mode == null) {
            return error("appops set: usage <package> <op> <mode>\n");
        }
        return appOps.set(requestingPackage, target, op, mode)
                ? ok("") : error("Failed to set appop\n");
    }

    private static ShellCommandHandler.ShellResult reset(String requestingPackage,
                                                         ParsedArgs args) {
        return ok("");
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
