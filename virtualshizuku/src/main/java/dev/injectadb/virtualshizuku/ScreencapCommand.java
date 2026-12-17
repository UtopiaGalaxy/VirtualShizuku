package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualFileService;

/** {@code screencap} with path output and PNG bytes from the device bridge. */
public final class ScreencapCommand extends SchemaCommand {
    public ScreencapCommand(VirtualShell.DeviceSink device, VirtualFileService files) {
        super(buildSchema(device, files));
    }

    private static CommandSchema buildSchema(VirtualShell.DeviceSink device,
                                              VirtualFileService files) {
        CommandSchema.Builder root = CommandSchema.builder("screencap")
                .capability(Capability.SCREENSHOT)
                .value("-d", "--display", "--target")
                .flag("-p", "-h", "--help")
                .handle((ctx, args) -> {
                    if (device == null) {
                        return new ShellCommandHandler.ShellResult(127, "",
                                "Unsupported in VirtualShizuku yet: screencap\n");
                    }
                    String target = args.value("--target");
                    byte[] png = device.captureScreenshot(ctx.pkg, target);
                    if (png == null) return device.screencap(ctx.pkg, target, ctx.args);
                    String path = args.positional(0);
                    if (path != null && !path.equals("-")) {
                        String real = files.resolveShellPath(ctx.pkg, path);
                        if (real == null) {
                            return ShellCommandHandler.ShellResult.error(
                                    "screencap: path is not accessible\n");
                        }
                        try (java.io.FileOutputStream out = new java.io.FileOutputStream(real)) {
                            out.write(png);
                        } catch (java.io.IOException e) {
                            return ShellCommandHandler.ShellResult.error(
                                    "screencap: " + e.getMessage() + "\n");
                        }
                    }
                    return ShellCommandHandler.ShellResult.ok(
                            "screencap: " + png.length + " bytes\n");
                });
        return root.build();
    }
}
