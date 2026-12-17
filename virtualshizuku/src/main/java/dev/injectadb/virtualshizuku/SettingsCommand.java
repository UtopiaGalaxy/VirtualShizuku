package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualSettingsService;

/** {@code settings} schema: subcommands, --user isolation and get/put/delete/list. */
public final class SettingsCommand extends SchemaCommand {
    public SettingsCommand(VirtualSettingsService settings) {
        super(buildSchema(settings));
    }

    private static CommandSchema buildSchema(VirtualSettingsService settings) {
        CommandSchema.Builder root = CommandSchema.builder("settings")
                .value("--user", "--display", "--cmd")
                .flag("-h", "--help")
                .capability(Capability.SETTINGS_WRITE)
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("settings: no subcommand\n");
                    return unsupported("settings " + first);
                });
        root.node("list")
                .handle((ctx, args) -> list(settings, args));
        root.node("get").handle((ctx, args) -> get(settings, args));
        root.node("put").handle((ctx, args) -> put(settings, args));
        root.node("delete").handle((ctx, args) -> delete(settings, args));
        root.node("reset").handle((ctx, args) -> delete(settings, args));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult list(VirtualSettingsService settings,
                                                         ParsedArgs args) {
        String namespace = args.positional(0);
        if (namespace == null) return error("settings list: missing namespace\n");
        int userId = args.userId();
        if (userId < 0) return error("settings: invalid --user value\n");
        StringBuilder out = new StringBuilder();
        for (String key : settings.list(userId, namespace).keySet()) {
            out.append(key).append("=")
                    .append(settings.get(userId, namespace, key, "")).append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult get(VirtualSettingsService settings,
                                                        ParsedArgs args) {
        String namespace = args.positional(0);
        String key = args.positional(1);
        if (namespace == null || key == null) {
            return error("settings: usage get|put|delete|list <namespace> <key> [value]\n");
        }
        int userId = args.userId();
        if (userId < 0) return error("settings: invalid --user value\n");
        return ok(settings.get(userId, namespace, key, "null") + "\n");
    }

    private static ShellCommandHandler.ShellResult put(VirtualSettingsService settings,
                                                        ParsedArgs args) {
        String namespace = args.positional(0);
        String key = args.positional(1);
        String value = args.positional(2);
        if (namespace == null || key == null || value == null) {
            return error("settings put: missing value\n");
        }
        int userId = args.userId();
        if (userId < 0) return error("settings: invalid --user value\n");
        settings.put(userId, namespace, key, value);
        return ok("");
    }

    private static ShellCommandHandler.ShellResult delete(VirtualSettingsService settings,
                                                           ParsedArgs args) {
        String namespace = args.positional(0);
        String key = args.positional(1);
        if (namespace == null || key == null) {
            return error("settings: usage delete <namespace> <key>\n");
        }
        int userId = args.userId();
        if (userId < 0) return error("settings: invalid --user value\n");
        settings.delete(userId, namespace, key);
        return ok("");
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
