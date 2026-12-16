package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

/** {@code screencap} with path output and PNG bytes from the device bridge. */
public final class ScreencapCommand implements VirtualCommand {
    private final VirtualShell.DeviceSink device;
    private final VirtualContainer container;

    public ScreencapCommand(VirtualShell.DeviceSink device, VirtualContainer container) {
        this.device = device;
        this.container = container;
    }

    @Override public String name() {
        return "screencap";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SCREENSHOT;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        if (device == null) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: screencap\n");
        }
        ParsedArgs parsed = new OptionParser()
                .value("-d", "--display")
                .flag("-p", "-h", "--help")
                .parse(context.args);
        byte[] png = device.captureScreenshot(context.pkg);
        if (png == null) return device.screencap(context.pkg, context.args);
        java.util.List<String> pos = parsed.positionals();
        String path = pos.isEmpty() ? null : pos.get(0);
        if (path != null && !path.equals("-")) {
            String real = container.resolveShellPath(context.pkg, path);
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
        return ShellCommandHandler.ShellResult.ok("screencap: " + png.length + " bytes\n");
    }
}
