package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.util.List;

/**
 * Read-mostly virtual implementations of {@code cmd <service>} namespaces
 * that are commonly used by automation apps. State is shared with the other
 * shell commands; unsupported mutating operations fail explicitly.
 */
public final class AndroidServiceCommand implements VirtualCommand {
    private final VirtualSystemServices services;

    public AndroidServiceCommand(VirtualSystemServices services) {
        this.services = services;
    }

    @Override public String name() {
        return "window";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SHELL_COMMANDS;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        String service = context.command;
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--display", "--mode", "--reason")
                .flag("-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        switch (service) {
            case "window":
                return window(pos);
            case "display":
                return display();
            case "user":
                return user(pos);
            case "connectivity":
                return connectivity(pos);
            case "notification":
                return notification(pos);
            case "power":
                return power(pos);
            case "bluetooth_manager":
                return bluetooth(pos);
            default:
                return unsupported("cmd " + service);
        }
    }

    private ShellCommandHandler.ShellResult window(List<String> pos) {
        if (pos.isEmpty()) return error("cmd window: missing subcommand\n");
        String sub = pos.get(0);
        if ("size".equals(sub)) {
            String[] parts = pos.size() > 1 ? pos.get(1).split("x") : null;
            if (parts != null && parts.length == 2) {
                try {
                    services.display.setOverrideSize(Integer.parseInt(parts[0]),
                            Integer.parseInt(parts[1]));
                } catch (NumberFormatException e) {
                    return error("cmd window size: invalid size\n");
                }
            } else if (pos.size() > 1 && "reset".equals(pos.get(1))) {
                services.display.resetOverrideSize();
            }
            StringBuilder out = new StringBuilder("Physical size: ")
                    .append(services.display.physicalSize()).append("\n");
            if (services.display.overrideSize() != null) {
                out.append("Override size: ").append(services.display.overrideSize())
                        .append("\n");
            }
            return ok(out.toString());
        }
        if ("density".equals(sub)) {
            if (pos.size() > 1 && "reset".equals(pos.get(1))) {
                services.display.resetOverrideDensity();
            } else if (pos.size() > 1) {
                try {
                    services.display.setOverrideDensity(Integer.parseInt(pos.get(1)));
                } catch (NumberFormatException e) {
                    return error("cmd window density: invalid density\n");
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
        return unsupported("cmd window " + sub);
    }

    private ShellCommandHandler.ShellResult display() {
        return ok("DISPLAY MANAGER (virtual)\n"
                + "  mDisplayId=0\n"
                + "  Physical size: " + services.display.physicalSize() + "\n"
                + "  Physical density: " + services.display.physicalDensity() + "\n"
                + "  Override size: " + services.display.overrideSize() + "\n"
                + "  Override density: " + services.display.overrideDensity() + "\n");
    }

    private ShellCommandHandler.ShellResult user(List<String> pos) {
        String sub = pos.isEmpty() ? "current" : pos.get(0);
        if ("list".equals(sub)) {
            return ok("Users:\n  UserInfo{0:Owner:13} c13\n");
        }
        if ("current".equals(sub) || "get-current-user".equals(sub)) {
            return ok("Current user: " + services.activities.currentUserId() + "\n");
        }
        if ("get-user-info".equals(sub)) {
            return ok("UserInfo{0:Owner:13} c13\n");
        }
        return unsupported("cmd user " + sub);
    }

    private ShellCommandHandler.ShellResult connectivity(List<String> pos) {
        String sub = pos.isEmpty() ? "airplane-mode" : pos.get(0);
        if ("airplane-mode".equals(sub)) {
            if (pos.size() > 1) {
                String action = pos.get(1);
                if ("enable".equals(action)) services.device.setAirplaneMode(true);
                else if ("disable".equals(action)) services.device.setAirplaneMode(false);
                else return error("cmd connectivity airplane-mode: expected enable|disable\n");
            }
            return ok("Airplane mode: " + services.device.airplaneMode() + "\n");
        }
        if ("get-active-network".equals(sub)) {
            return ok("Active default network: "
                    + (services.device.airplaneMode() || !services.device.dataEnabled()
                    ? "none" : "1") + "\n");
        }
        return unsupported("cmd connectivity " + sub);
    }

    private ShellCommandHandler.ShellResult notification(List<String> pos) {
        String sub = pos.isEmpty() ? "list" : pos.get(0);
        if ("list".equals(sub)) return ok("No notifications.\n");
        return unsupported("cmd notification " + sub);
    }

    private ShellCommandHandler.ShellResult power(List<String> pos) {
        String sub = pos.isEmpty() ? "get-mode" : pos.get(0);
        switch (sub) {
            case "wakeup":
                services.power.setScreenOn(true);
                return ok("");
            case "sleep":
                services.power.setScreenOn(false);
                return ok("");
            case "is-interactive":
                return ok((services.power.screenOn() ? "true" : "false") + "\n");
            case "get-mode":
                return ok("NORMAL\n");
            case "set-mode":
                if (pos.size() < 2) return error("cmd power set-mode: missing mode\n");
                return ok("");
            default:
                return unsupported("cmd power " + sub);
        }
    }

    private ShellCommandHandler.ShellResult bluetooth(List<String> pos) {
        String sub = pos.isEmpty() ? "status" : pos.get(0);
        if ("enable".equals(sub)) {
            services.device.setBluetoothEnabled(true);
            return ok("");
        }
        if ("disable".equals(sub)) {
            services.device.setBluetoothEnabled(false);
            return ok("");
        }
        if ("status".equals(sub)) {
            return ok("Bluetooth status: "
                    + (services.device.bluetoothEnabled() ? "enabled" : "disabled") + "\n");
        }
        return unsupported("cmd bluetooth_manager " + sub);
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
