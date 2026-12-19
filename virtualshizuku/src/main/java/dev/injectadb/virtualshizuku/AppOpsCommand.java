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
        root.node("get").capability(Capability.APP_OPS_READ)
                .handle((ctx, args) -> get(appOps, ctx.pkg, args));
        root.node("set").handle((ctx, args) -> set(appOps, ctx.pkg, args));
        root.node("reset").handle((ctx, args) -> reset(appOps, ctx.pkg, args));
        root.node("write").handle((ctx, args) -> unsupported("appops write"));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult get(VirtualAppOpsService appOps,
                                                       String requestingPackage, ParsedArgs args) {
        List<String> pos = args.positionals();
        int index = 0;
        String target = args.value("--package");
        if (target == null && index < pos.size()) target = pos.get(index++);
        if (target == null) return error("appops get: missing package\n");
        String op = args.value("--op");
        if (op == null && index < pos.size()) op = pos.get(index);
        String result = op == null
                ? appOps.get(requestingPackage, target)
                : appOps.get(requestingPackage, target, op);
        if (result == null) {
            return error("appops get: package " + target + " not found or unavailable\n");
        }
        return ok(result.isEmpty() ? "No operations.\n" : result);
    }

    private static ShellCommandHandler.ShellResult set(VirtualAppOpsService appOps,
                                                       String requestingPackage, ParsedArgs args) {
        List<String> pos = args.positionals();
        String target = args.value("--package");
        String op = args.value("--op");
        String mode = args.value("--mode");
        int index = 0;
        if (target == null && index < pos.size()) target = pos.get(index++);
        if (op == null && index < pos.size()) op = pos.get(index++);
        if (mode == null && index < pos.size()) mode = pos.get(index);
        if (target == null || op == null || mode == null) {
            return error("appops set: usage <package> <op> <mode>\n");
        }
        if (VirtualAppOpsService.normalizeOp(op) == null
                || VirtualAppOpsService.normalizeMode(mode) == null) {
            return error("appops set: invalid op or mode\n");
        }
        return appOps.set(requestingPackage, target, op, mode)
                ? ok("") : error("appops set: package " + target
                        + " not found or failed to set appop\n");
    }

    private static ShellCommandHandler.ShellResult reset(VirtualAppOpsService appOps,
                                                         String requestingPackage,
                                                         ParsedArgs args) {
        String target = args.value("--package");
        String op = args.value("--op");
        List<String> pos = args.positionals();
        int index = 0;
        if (target == null && index < pos.size()) target = pos.get(index++);
        if (target == null) return error("appops reset: missing package\n");
        if (op == null && index < pos.size()) op = pos.get(index);
        if (op != null && VirtualAppOpsService.normalizeOp(op) == null) {
            return error("appops reset: invalid op\n");
        }
        return appOps.reset(requestingPackage, target, op)
                ? ok("") : error("appops reset: package " + target
                        + " not found or failed to reset appops\n");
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
