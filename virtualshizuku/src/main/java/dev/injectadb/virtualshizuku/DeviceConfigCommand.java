package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualSettingsService;

import java.util.Map;

/** {@code device_config}: schema-routed get/put/delete/list over virtual state. */
public final class DeviceConfigCommand extends SchemaCommand {
    public DeviceConfigCommand(VirtualSettingsService settings) {
        super(buildSchema(settings));
    }

    private static CommandSchema buildSchema(VirtualSettingsService settings) {
        CommandSchema.Builder root = CommandSchema.builder("device_config")
                .capability(Capability.SHELL_COMMANDS)
                .value("--user", "--namespace")
                .flag("-h", "--help")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("device_config: no subcommand\n");
                    return unsupported("device_config " + first);
                });
        root.node("list").handle((ctx, args) -> list(settings, args));
        root.node("get").handle((ctx, args) -> get(settings, args));
        root.node("put").capability(Capability.SETTINGS_WRITE)
                .handle((ctx, args) -> put(settings, args));
        root.node("delete").capability(Capability.SETTINGS_WRITE)
                .handle((ctx, args) -> delete(settings, args));
        root.node("clear").handle((ctx, args) -> clear(settings, args));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult list(VirtualSettingsService settings,
                                                        ParsedArgs args) {
        String namespace = args.positional(0);
        if (namespace == null) namespace = args.value("--namespace");
        if (namespace == null) return error("device_config: missing namespace\n");
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : settings.listDeviceConfig(namespace).entrySet()) {
            out.append(entry.getKey()).append("=").append(entry.getValue()).append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult get(VirtualSettingsService settings,
                                                       ParsedArgs args) {
        String namespace = args.positional(0);
        String key = args.positional(1);
        if (namespace == null || key == null) return error("device_config get: missing key\n");
        String fallback = args.positional(2) != null ? args.positional(2) : "null";
        return ok(settings.getDeviceConfig(namespace, key, fallback) + "\n");
    }

    private static ShellCommandHandler.ShellResult put(VirtualSettingsService settings,
                                                       ParsedArgs args) {
        String namespace = args.positional(0);
        String key = args.positional(1);
        String value = args.positional(2);
        if (namespace == null || key == null || value == null) {
            return error("device_config put: missing value\n");
        }
        settings.putDeviceConfig(namespace, key, value);
        return ok("");
    }

    private static ShellCommandHandler.ShellResult delete(VirtualSettingsService settings,
                                                          ParsedArgs args) {
        String namespace = args.positional(0);
        String key = args.positional(1);
        if (namespace == null || key == null) return error("device_config delete: missing key\n");
        settings.deleteDeviceConfig(namespace, key);
        return ok("");
    }

    private static ShellCommandHandler.ShellResult clear(VirtualSettingsService settings,
                                                         ParsedArgs args) {
        String namespace = args.positional(0);
        if (namespace == null) namespace = args.value("--namespace");
        if (namespace == null) return error("device_config: missing namespace\n");
        settings.clearDeviceConfig(namespace);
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
