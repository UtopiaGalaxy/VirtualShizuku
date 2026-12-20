package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualClipboardService;

/**
 * {@code clipboard get|set|clear}: the shell view of the same per-package
 * clipboard backed by {@link VirtualClipboardService} that the
 * IClipboard transactRemote handler uses.
 */
public final class ClipboardCommand extends SchemaCommand {
    public ClipboardCommand(VirtualClipboardService clipboard) {
        super(buildSchema(clipboard));
    }

    private static CommandSchema buildSchema(VirtualClipboardService clipboard) {
        CommandSchema.Builder root = CommandSchema.builder("clipboard")
                .capability(Capability.CLIPBOARD)
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("clipboard: usage get|set|clear\n");
                    return new ShellCommandHandler.ShellResult(127, "",
                            "Unsupported clipboard subcommand: " + first + "\n");
                });
        root.node("get").handle((ctx, args) -> {
            String text = clipboard.get(ctx.pkg);
            return ShellCommandHandler.ShellResult.ok(text != null ? text : "");
        });
        root.node("set").handle((ctx, args) -> {
            java.util.List<String> parts = args.positionals();
            if (parts.isEmpty()) {
                return error("clipboard set: missing text\n");
            }
            String text = dev.injectadb.api.Compat.join(" ",
                    parts.toArray(new String[0]));
            return clipboard.set(ctx.pkg, text)
                    ? ShellCommandHandler.ShellResult.ok("")
                    : error("clipboard set: failed\n");
        });
        root.node("clear").handle((ctx, args) -> {
            clipboard.clear(ctx.pkg);
            return ShellCommandHandler.ShellResult.ok("");
        });
        return root.build();
    }

    private static ShellCommandHandler.ShellResult error(String text) {
        return ShellCommandHandler.ShellResult.error(text);
    }
}
