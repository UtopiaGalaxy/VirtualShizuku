package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.List;
import java.util.Map;

/** {@code settings} with generic option/namespace parsing. */
public final class SettingsCommand implements VirtualCommand {
    private final VirtualDeviceState state;

    public SettingsCommand(VirtualDeviceState state) {
        this.state = state;
    }

    @Override public String name() {
        return "settings";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SETTINGS_WRITE;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--user", "--display", "--cmd")
                .flag("-h", "--help")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("settings: no subcommand\n");
        String sub = pos.get(0);
        if ("list".equals(sub)) {
            if (pos.size() < 2) return error("settings list: missing namespace\n");
            String namespace = pos.get(1);
            StringBuilder out = new StringBuilder();
            String prefix = namespace + "/";
            for (Map.Entry<String, String> entry : state.settings().entrySet()) {
                if (!entry.getKey().startsWith(prefix)) continue;
                out.append(entry.getKey().substring(prefix.length()))
                        .append("=").append(entry.getValue()).append("\n");
            }
            return ok(out.toString());
        }
        if (pos.size() < 3) {
            return error("settings: usage get|put|delete|list <namespace> <key> [value]\n");
        }
        String namespace = pos.get(1);
        String key = pos.get(2);
        switch (sub) {
            case "get":
                return ok(state.getSetting(namespace, key, "null") + "\n");
            case "put":
                if (pos.size() < 4) return error("settings put: missing value\n");
                state.putSetting(namespace, key, pos.get(3));
                return ok("");
            case "delete":
                state.removeSetting(namespace, key);
                return ok("");
            case "reset":
                state.removeSetting(namespace, key);
                return ok("");
            default:
                return unsupported("settings " + sub);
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
