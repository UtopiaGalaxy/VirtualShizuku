package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Factory for small schema-routed system commands and their shim names. */
public final class SystemCommand {
    private SystemCommand() {}

    public static List<VirtualCommand> create(VirtualSystemServices services) {
        return Arrays.asList(
                new SchemaCommand(id()),
                new SchemaCommand(whoami()),
                new SchemaCommand(pwd()),
                new SchemaCommand(echo()),
                new SchemaCommand(wm(services)),
                new SchemaCommand(getprop(services)),
                new SchemaCommand(setprop(services)),
                new SchemaCommand(service()),
                new SchemaCommand(svc(services)));
    }

    private static CommandSchema id() {
        return CommandSchema.builder("id")
                .capability(Capability.SHELL_COMMANDS)
                .handle((ctx, args) -> ok("uid=" + VirtualShell.VIRTUAL_SHELL_UID
                        + "(shell) gid=" + VirtualShell.VIRTUAL_SHELL_UID
                        + "(shell) groups=" + VirtualShell.VIRTUAL_SHELL_UID
                        + "(shell) context=u:r:shell:s0\n"))
                .build();
    }

    private static CommandSchema whoami() {
        return CommandSchema.builder("whoami")
                .capability(Capability.SHELL_COMMANDS)
                .handle((ctx, args) -> ok("shell\n"))
                .build();
    }

    private static CommandSchema pwd() {
        return CommandSchema.builder("pwd")
                .capability(Capability.SHELL_COMMANDS)
                .flag("-L", "-P")
                .handle((ctx, args) -> ok((ctx.cwd != null && !ctx.cwd.isEmpty()
                        ? ctx.cwd : "/") + "\n"))
                .build();
    }

    private static CommandSchema echo() {
        return CommandSchema.builder("echo")
                .capability(Capability.SHELL_COMMANDS)
                .flag("-n", "-e", "-E")
                .handle((ctx, args) -> ok(
                        dev.injectadb.api.Compat.join(" ", ctx.args) + "\n"))
                .build();
    }

    private static CommandSchema wm(VirtualSystemServices services) {
        CommandSchema.Builder root = CommandSchema.builder("wm")
                .capability(Capability.SHELL_COMMANDS)
                .value("--user", "--display", "-d")
                .flag("-h", "--help")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("wm: no subcommand\n");
                    return unsupported("wm " + first);
                });
        root.node("size").handle((ctx, args) -> wmSize(services, args));
        root.node("density").handle((ctx, args) -> wmDensity(services, args));
        root.node("dismiss-keyguard").handle((ctx, args) -> ok(""));
        root.node("rotation").handle((ctx, args) -> wmRotation(services, args));
        root.node("fix-to-user-rotation").handle((ctx, args) ->
                wmFixToUserRotation(services, args));
        root.node("set-user-rotation").handle((ctx, args) ->
                wmSetUserRotation(services, args));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult wmSize(VirtualSystemServices services,
                                                           ParsedArgs args) {
        String value = args.positional(0);
        if (value != null) {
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
            out.append("Override size: ").append(services.display.overrideSize()).append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult wmDensity(VirtualSystemServices services,
                                                              ParsedArgs args) {
        String value = args.positional(0);
        if (value != null) {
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

    private static ShellCommandHandler.ShellResult wmRotation(VirtualSystemServices services,
                                                              ParsedArgs args) {
        String value = args.positional(0);
        if (value != null) {
            try {
                int rotation = Integer.parseInt(value);
                if (rotation < 0 || rotation > 3) {
                    return error("wm rotation: expected 0..3\n");
                }
                services.display.setRotation(rotation);
            } catch (NumberFormatException e) {
                return error("wm rotation: invalid rotation " + value + "\n");
            }
        }
        return ok("rotation=" + services.display.rotation()
                + " frozen=" + services.display.isRotationFrozen() + "\n");
    }

    private static ShellCommandHandler.ShellResult wmFixToUserRotation(
            VirtualSystemServices services, ParsedArgs args) {
        String value = args.positional(0);
        if (value == null || "enabled".equals(value) || "true".equals(value)
                || "1".equals(value)) {
            services.display.freezeRotation(-1);
            return ok("");
        }
        if ("disabled".equals(value) || "false".equals(value) || "0".equals(value)) {
            services.display.thawRotation();
            return ok("");
        }
        return error("wm fix-to-user-rotation: expected enabled|disabled\n");
    }

    private static ShellCommandHandler.ShellResult wmSetUserRotation(
            VirtualSystemServices services, ParsedArgs args) {
        String first = args.positional(0);
        if (first == null) {
            return ok("rotation=" + services.display.rotation()
                    + " frozen=" + services.display.isRotationFrozen() + "\n");
        }
        if ("lock".equals(first)) {
            String second = args.positional(1);
            int rotation = -1;
            if (second != null) {
                try {
                    rotation = Integer.parseInt(second);
                } catch (NumberFormatException e) {
                    return error("wm set-user-rotation: invalid rotation " + second + "\n");
                }
                if (rotation < 0 || rotation > 3) {
                    return error("wm set-user-rotation: expected 0..3\n");
                }
            }
            services.display.freezeRotation(rotation);
            return ok("");
        }
        if ("free".equals(first)) {
            services.display.thawRotation();
            return ok("");
        }
        try {
            int rotation = Integer.parseInt(first);
            if (rotation < 0 || rotation > 3) {
                return error("wm set-user-rotation: expected 0..3\n");
            }
            services.display.setRotation(rotation);
            return ok("");
        } catch (NumberFormatException e) {
            return error("wm set-user-rotation: invalid rotation " + first + "\n");
        }
    }

    private static CommandSchema getprop(VirtualSystemServices services) {
        return CommandSchema.builder("getprop")
                .capability(Capability.SHELL_COMMANDS)
                .flag("-h", "--help")
                .handle((ctx, args) -> {
                    List<String> pos = args.positionals();
                    if (pos.isEmpty()) {
                        StringBuilder out = new StringBuilder();
                        for (Map.Entry<String, String> entry
                                : services.device.properties().entrySet()) {
                            out.append("[").append(entry.getKey()).append("]: [")
                                    .append(entry.getValue()).append("]\n");
                        }
                        return ok(out.toString());
                    }
                    return ok(services.device.property(pos.get(0), "") + "\n");
                })
                .build();
    }

    private static CommandSchema setprop(VirtualSystemServices services) {
        return CommandSchema.builder("setprop")
                .capability(Capability.SHELL_COMMANDS)
                .handle((ctx, args) -> {
                    List<String> pos = args.positionals();
                    if (pos.size() < 2) return error("setprop: usage <name> <value>\n");
                    String value = pos.size() == 2 ? pos.get(1)
                            : dev.injectadb.api.Compat.join(" ",
                            pos.subList(1, pos.size()).toArray(new String[0]));
                    services.device.setProperty(pos.get(0), value);
                    return ok("");
                })
                .build();
    }

    private static CommandSchema service() {
        return CommandSchema.builder("service")
                .capability(Capability.SHELL_COMMANDS)
                .handle((ctx, args) -> {
                    List<String> pos = args.positionals();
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
                    return unsupported("service " + dev.injectadb.api.Compat.join(" ",
                            ctx.args));
                })
                .build();
    }

    private static CommandSchema svc(VirtualSystemServices services) {
        return CommandSchema.builder("svc")
                .capability(Capability.SHELL_COMMANDS)
                .handle((ctx, args) -> {
                    List<String> pos = args.positionals();
                    if (pos.isEmpty() || "help".equals(pos.get(0))) {
                        return ok("svc usage: svc power stayon [true|false]\n"
                                + "  svc wifi enable|disable\n"
                                + "  svc data enable|disable\n"
                                + "  svc bluetooth enable|disable\n"
                                + "  svc nfc enable|disable\n");
                    }
                    String action = pos.size() > 1 ? pos.get(1) : null;
                    if ("power".equals(pos.get(0))) {
                        if ("stayon".equals(action)) {
                            if (pos.size() > 2) {
                                String value = pos.get(2);
                                if ("true".equals(value)) services.power.setStayOn(true);
                                else if ("false".equals(value)) services.power.setStayOn(false);
                                else if (!"usb".equals(value) && !"ac".equals(value)) {
                                    return error(
                                            "svc power stayon: expected true|false|usb|ac\n");
                                }
                            }
                            return ok("StayOn is: "
                                    + (services.power.stayOn() ? "true" : "false") + "\n");
                        }
                        if ("reboot".equals(action) || "shutdown".equals(action)) {
                            return unsupported("svc power " + action);
                        }
                    }
                    if ("wifi".equals(pos.get(0))) {
                        return toggle("wifi", action, services.device.wifiEnabled(),
                                enabled -> services.device.setWifiEnabled(enabled));
                    }
                    if ("data".equals(pos.get(0))) {
                        return toggle("data", action, services.device.dataEnabled(),
                                enabled -> services.device.setDataEnabled(enabled));
                    }
                    if ("bluetooth".equals(pos.get(0))) {
                        return toggle("bluetooth", action, services.device.bluetoothEnabled(),
                                enabled -> services.device.setBluetoothEnabled(enabled));
                    }
                    if ("nfc".equals(pos.get(0))) {
                        return toggle("nfc", action, services.device.nfcEnabled(),
                                enabled -> services.device.setNfcEnabled(enabled));
                    }
                    return unsupported("svc " + dev.injectadb.api.Compat.join(" ", ctx.args));
                })
                .build();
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
