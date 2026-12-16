package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.List;
import java.util.Map;

/** {@code device_config} get/put/delete/list over virtual state. */
public final class DeviceConfigCommand implements VirtualCommand {
    private final VirtualDeviceState state;

    public DeviceConfigCommand(VirtualDeviceState state) {
        this.state = state;
    }

    @Override public String name() {
        return "device_config";
    }

    @Override public Capability capability(CommandContext context) {
        String sub = context.arg(0);
        return sub != null && (sub.equals("put") || sub.equals("delete"))
                ? Capability.SETTINGS_WRITE : Capability.SHELL_COMMANDS;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--namespace")
                .flag("-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("device_config: no subcommand\n");
        String sub = pos.get(0);
        if ("list".equals(sub)) {
            if (pos.size() < 2) return error("device_config: missing namespace\n");
            String prefix = pos.get(1) + "/";
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> entry : state.deviceConfig().entrySet()) {
                if (entry.getKey().startsWith(prefix)) {
                    out.append(entry.getKey().substring(prefix.length())).append("=")
                            .append(entry.getValue()).append("\n");
                }
            }
            return ok(out.toString());
        }
        if (pos.size() < 2) return error("device_config: missing namespace\n");
        if (pos.size() < 3) {
            if ("get".equals(sub) || "put".equals(sub) || "delete".equals(sub)) {
                return error("device_config " + sub + ": missing key\n");
            }
            return unsupported("device_config " + sub);
        }
        String namespace = pos.get(1);
        String key = pos.get(2);
        switch (sub) {
            case "get":
                return ok(state.getDeviceConfig(namespace, key,
                        pos.size() > 3 ? pos.get(3) : "null") + "\n");
            case "put":
                if (pos.size() < 4) return error("device_config put: missing value\n");
                state.putDeviceConfig(namespace, key, pos.get(3));
                return ok("");
            case "delete":
                state.removeDeviceConfig(namespace, key);
                return ok("");
            case "clear":
                String prefix = namespace + "/";
                java.util.Iterator<String> it = state.deviceConfig().keySet().iterator();
                while (it.hasNext()) if (it.next().startsWith(prefix)) it.remove();
                return ok("");
            default:
                return unsupported("device_config " + sub);
        }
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
