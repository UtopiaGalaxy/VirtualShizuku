package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.List;
import java.util.Map;

/** Small, state-only system commands plus wm/getprop/setprop/service. */
public final class SystemCommand implements VirtualCommand {
    private final VirtualDeviceState state;

    public SystemCommand(VirtualDeviceState state) {
        this.state = state;
    }

    @Override public String name() {
        return "id";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SHELL_COMMANDS;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        String cmd = context.command;
        if ("id".equals(cmd)) {
            return ok("uid=" + VirtualShell.VIRTUAL_SHELL_UID
                    + "(shell) gid=" + VirtualShell.VIRTUAL_SHELL_UID
                    + "(shell) groups=" + VirtualShell.VIRTUAL_SHELL_UID
                    + "(shell) context=u:r:shell:s0\n");
        }
        if ("whoami".equals(cmd)) return ok("shell\n");
        if ("pwd".equals(cmd)) {
            return ok((context.cwd != null && !context.cwd.isEmpty()
                    ? context.cwd : "/") + "\n");
        }
        if ("echo".equals(cmd)) {
            return ok(dev.injectadb.api.Compat.join(" ", context.args) + "\n");
        }
        if ("getprop".equals(cmd)) return getprop(context);
        if ("setprop".equals(cmd)) return setprop(context);
        if ("wm".equals(cmd)) return wm(context);
        if ("service".equals(cmd)) return service(context);
        if ("svc".equals(cmd)) {
            return unsupported("svc " + dev.injectadb.api.Compat.join(" ", context.args));
        }
        return unsupported(cmd);
    }

    private ShellCommandHandler.ShellResult getprop(CommandContext context) {
        ParsedArgs parsed = new OptionParser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) {
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> entry : state.properties().entrySet()) {
                out.append("[").append(entry.getKey()).append("]: [")
                        .append(entry.getValue()).append("]\n");
            }
            return ok(out.toString());
        }
        return ok(state.getProperty(pos.get(0), "") + "\n");
    }

    private ShellCommandHandler.ShellResult setprop(CommandContext context) {
        ParsedArgs parsed = new OptionParser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.size() < 2) return error("setprop: usage <name> <value>\n");
        String value = pos.size() == 2 ? pos.get(1)
                : dev.injectadb.api.Compat.join(" ", pos.subList(1, pos.size()).toArray(new String[0]));
        state.setProperty(pos.get(0), value);
        return ok("");
    }

    private ShellCommandHandler.ShellResult wm(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--display", "-d")
                .flag("-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("wm: no subcommand\n");
        String sub = pos.get(0);
        switch (sub) {
            case "size":
                return ok("Physical size: " + state.displaySize() + "\n");
            case "density":
                if (pos.size() > 1) {
                    try {
                        state.setDisplayDensity(Integer.parseInt(pos.get(1)));
                    } catch (NumberFormatException ignored) {
                    }
                }
                return ok("Physical density: " + state.displayDensity() + "\n");
            case "dismiss-keyguard":
                return ok("");
            case "fix-to-user-rotation":
            case "set-user-rotation":
                return ok("");
            default:
                return unsupported("wm " + sub);
        }
    }

    private ShellCommandHandler.ShellResult service(CommandContext context) {
        ParsedArgs parsed = new OptionParser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (!pos.isEmpty() && pos.get(0).equals("list")) {
            return ok("0\tpackage: [android.content.pm.IPackageManager]\n"
                    + "1\tactivity: [android.app.IActivityManager]\n"
                    + "2\tappops: [com.android.internal.app.IAppOpsService]\n"
                    + "3\twindow: [android.view.IWindowManager]\n"
                    + "4\tclipboard: [android.content.IClipboard]\n"
                    + "5\tsettings: [android.provider.ISettingsProvider]\n"
                    + "6\tdisplay: [android.hardware.display.IDisplayManager]\n"
                    + "7\tpower: [android.os.IPowerManager]\n");
        }
        return unsupported("service " + dev.injectadb.api.Compat.join(" ", context.args));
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
