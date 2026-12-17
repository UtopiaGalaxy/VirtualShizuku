package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.util.List;
import java.util.Map;

/** Small, state-only system commands plus wm/getprop/setprop/service. */
public final class SystemCommand implements VirtualCommand {
    private final VirtualSystemServices services;

    public SystemCommand(VirtualSystemServices services) {
        this.services = services;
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
        if ("svc".equals(cmd)) return svc(context);
        return unsupported(cmd);
    }

    private ShellCommandHandler.ShellResult getprop(CommandContext context) {
        ParsedArgs parsed = new OptionParser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) {
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> entry : services.device.properties().entrySet()) {
                out.append("[").append(entry.getKey()).append("]: [")
                        .append(entry.getValue()).append("]\n");
            }
            return ok(out.toString());
        }
        return ok(services.device.property(pos.get(0), "") + "\n");
    }

    private ShellCommandHandler.ShellResult setprop(CommandContext context) {
        ParsedArgs parsed = new OptionParser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.size() < 2) return error("setprop: usage <name> <value>\n");
        String value = pos.size() == 2 ? pos.get(1)
                : dev.injectadb.api.Compat.join(" ", pos.subList(1, pos.size()).toArray(new String[0]));
        services.device.setProperty(pos.get(0), value);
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
            case "size": {
                if (pos.size() > 1) {
                    String value = pos.get(1);
                    if ("reset".equals(value)) {
                        services.display.resetOverrideSize();
                    } else {
                        String[] parts = value.toLowerCase().split("x", 2);
                        try {
                            services.display.setOverrideSize(Integer.parseInt(parts[0]),
                                    Integer.parseInt(parts[1]));
                        } catch (Exception e) {
                            return error("wm size: invalid size " + value + "\n");
                        }
                    }
                }
                StringBuilder out = new StringBuilder("Physical size: ")
                        .append(services.display.physicalSize()).append("\n");
                if (services.display.overrideSize() != null) {
                    out.append("Override size: ").append(services.display.overrideSize())
                            .append("\n");
                }
                return ok(out.toString());
            }
            case "density": {
                if (pos.size() > 1) {
                    String value = pos.get(1);
                    if ("reset".equals(value)) {
                        services.display.resetOverrideDensity();
                    } else {
                        try {
                            services.display.setOverrideDensity(Integer.parseInt(value));
                        } catch (NumberFormatException e) {
                            return error("wm density: invalid density " + value + "\n");
                        }
                    }
                }
                StringBuilder out = new StringBuilder("Physical density: ")
                        .append(services.display.physicalDensity()).append("\n");
                if (services.display.overrideDensity() != null) {
                    out.append("Override density: ").append(services.display.overrideDensity())
                            .append("\n");
                }
                return ok(out.toString());
            }
            case "dismiss-keyguard":
                return ok("");
            case "fix-to-user-rotation":
            case "set-user-rotation":
                return ok("");
            default:
                return unsupported("wm " + sub);
        }
    }

    private ShellCommandHandler.ShellResult svc(CommandContext context) {
        ParsedArgs parsed = new OptionParser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty() || "help".equals(pos.get(0))) {
            return ok("svc usage: svc power stayon [true|false]\n"
                    + "  svc wifi enable|disable\n"
                    + "  svc data enable|disable\n"
                    + "  svc bluetooth enable|disable\n"
                    + "  svc nfc enable|disable\n");
        }
        String service = pos.get(0);
        String action = pos.size() > 1 ? pos.get(1) : null;
        if ("power".equals(service)) {
            if ("stayon".equals(action)) {
                if (pos.size() > 2) {
                    String value = pos.get(2);
                    if ("true".equals(value)) services.power.setStayOn(true);
                    else if ("false".equals(value)) services.power.setStayOn(false);
                    else if (!"usb".equals(value) && !"ac".equals(value)) {
                        return error("svc power stayon: expected true|false|usb|ac\n");
                    }
                }
                return ok("StayOn is: " + (services.power.stayOn() ? "true" : "false") + "\n");
            }
            if ("reboot".equals(action) || "shutdown".equals(action)) {
                return unsupported("svc power " + action);
            }
        }
        if ("wifi".equals(service)) return toggle("wifi", action, services.device.wifiEnabled(),
                enabled -> services.device.setWifiEnabled(enabled));
        if ("data".equals(service)) return toggle("data", action, services.device.dataEnabled(),
                enabled -> services.device.setDataEnabled(enabled));
        if ("bluetooth".equals(service)) return toggle("bluetooth", action,
                services.device.bluetoothEnabled(),
                enabled -> services.device.setBluetoothEnabled(enabled));
        if ("nfc".equals(service)) return toggle("nfc", action, services.device.nfcEnabled(),
                enabled -> services.device.setNfcEnabled(enabled));
        return unsupported("svc " + dev.injectadb.api.Compat.join(" ", context.args));
    }

    private interface BoolSetter {
        void set(boolean value);
    }

    private static ShellCommandHandler.ShellResult toggle(String service, String action,
                                                          boolean current, BoolSetter setter) {
        if ("enable".equals(action)) {
            setter.set(true);
            return ok("");
        }
        if ("disable".equals(action)) {
            setter.set(false);
            return ok("");
        }
        if (action == null) {
            return ok(service + " is " + (current ? "enabled" : "disabled") + "\n");
        }
        return error("svc " + service + ": expected enable|disable\n");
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
