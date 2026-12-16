package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.List;

/** {@code uiautomator dump} using the injected debug agent. */
public final class UiAutomatorCommand implements VirtualCommand {
    private final VirtualShell.DeviceSink device;
    private final VirtualContainer container;

    public UiAutomatorCommand(VirtualShell.DeviceSink device, VirtualContainer container) {
        this.device = device;
        this.container = container;
    }

    @Override public String name() {
        return "uiautomator";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.UI_TREE;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        if (device == null) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: uiautomator\n");
        }
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--display")
                .flag("-e", "--compressed", "-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return device.uiDump(context.pkg, context.args);
        String sub = pos.get(0);
        if ("dump".equals(sub)) {
            String path = pos.size() > 1 ? pos.get(1) : null;
            ShellCommandHandler.ShellResult result = device.uiDump(context.pkg, context.args);
            if (result.exitCode == 0 && path != null && !path.startsWith("-")) {
                String real = container.resolveShellPath(context.pkg, path);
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
        if ("help".equals(sub)) {
            return ShellCommandHandler.ShellResult.ok("Usage: uiautomator dump [path]\n");
        }
        return new ShellCommandHandler.ShellResult(127, "",
                "Unsupported in VirtualShizuku yet: uiautomator " + sub + "\n");
    }
}
