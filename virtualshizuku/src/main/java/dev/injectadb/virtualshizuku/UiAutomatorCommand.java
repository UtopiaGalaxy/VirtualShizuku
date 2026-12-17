package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualFileService;

/** {@code uiautomator dump} using the injected debug agent. */
public final class UiAutomatorCommand extends SchemaCommand {
    public UiAutomatorCommand(VirtualShell.DeviceSink device, VirtualFileService files) {
        super(buildSchema(device, files));
    }

    private static CommandSchema buildSchema(VirtualShell.DeviceSink device,
                                              VirtualFileService files) {
        CommandSchema.Builder root = CommandSchema.builder("uiautomator")
                .capability(Capability.UI_TREE)
                .value("--user", "--display", "--target")
                .flag("-e", "--compressed", "-h", "--help")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return dump(device, files, ctx, args);
                    return new ShellCommandHandler.ShellResult(127, "",
                            "Unsupported in VirtualShizuku yet: uiautomator " + first + "\n");
                });
        root.node("dump").handle((ctx, args) -> dump(device, files, ctx, args));
        root.node("help").handle((ctx, args) ->
                ShellCommandHandler.ShellResult.ok("Usage: uiautomator dump [path]\n"));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult dump(VirtualShell.DeviceSink device,
                                                        VirtualFileService files,
                                                        CommandContext context, ParsedArgs args) {
        if (device == null) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: uiautomator\n");
        }
        String path = args.positional(0);
        String target = args.value("--target");
        ShellCommandHandler.ShellResult result =
                device.uiDump(context.pkg, target, context.args);
        if (result.exitCode == 0 && path != null && !path.startsWith("-")) {
            String real = files.resolveShellPath(context.pkg, path);
            if (real == null) {
                return ShellCommandHandler.ShellResult.error(
                        "uiautomator: path is not accessible\n");
            }
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(real)) {
                out.write(result.stdoutBytes);
            } catch (java.io.IOException e) {
                return ShellCommandHandler.ShellResult.error(
                        "uiautomator: " + e.getMessage() + "\n");
            }
            return ShellCommandHandler.ShellResult.ok(
                    "UI hierchary dumped to: " + path + "\n");
        }
        return result;
    }
}
