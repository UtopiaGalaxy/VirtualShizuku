package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualSettingsService;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@code content}: schema-routed query/insert/update/delete over virtual settings. */
public final class ContentCommand extends SchemaCommand {
    public ContentCommand(VirtualSettingsService settings) {
        super(buildSchema(settings));
    }

    private static CommandSchema buildSchema(VirtualSettingsService settings) {
        CommandSchema.Builder root = CommandSchema.builder("content")
                .capability(Capability.SETTINGS_WRITE)
                .value("--uri", "--where", "--bind", "--user", "--display",
                        "--table", "--projection", "--sort", "--type", "--extra",
                        "--grant-uri-permission", "--mode")
                .flag("-h", "--help", "--no-write")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("content: no subcommand\n");
                    return unsupported("content " + first);
                });
        for (String sub : new String[]{"query", "insert", "update", "delete",
                "call", "read", "write"}) {
            root.node(sub)
                    .capability("query".equals(sub)
                            ? Capability.SHELL_COMMANDS : Capability.SETTINGS_WRITE)
                    .handle((ctx, args) -> executeSub(settings, ctx, args, sub));
        }
        return root.build();
    }

    private static ShellCommandHandler.ShellResult executeSub(VirtualSettingsService settings,
                                                               CommandContext context,
                                                               ParsedArgs parsed, String sub) {
        int userId = parsed.userId();
        if (userId < 0) return error("content: invalid --user value\n");
        String uri = parsed.value("--uri");
        if (uri == null || !uri.startsWith("content://settings/")) {
            return unsupported("content " + sub + " (only settings URIs)");
        }
        String path = uri.substring("content://settings/".length());
        String namespace = path;
        String uriKey = null;
        int slash = path.indexOf('/');
        if (slash >= 0) {
            namespace = path.substring(0, slash);
            if (slash + 1 < path.length()) uriKey = path.substring(slash + 1);
        }
        if (!namespace.equals("system") && !namespace.equals("secure")
                && !namespace.equals("global")) {
            return unsupported("content URI " + uri);
        }
        String name = uriKey;
        String where = parsed.value("--where");
        if (name == null && where != null) {
            Matcher matcher = Pattern.compile(
                    "name\\s*=\\s*['\"]([^'\"]+)['\"]").matcher(where);
            if (matcher.find()) name = matcher.group(1);
        }
        if ("query".equals(sub)) {
            StringBuilder out = new StringBuilder();
            int row = 0;
            if (name != null) {
                String value = settings.get(userId, namespace, name, null);
                if (value != null) {
                    out.append("Row: ").append(row++).append(" name=").append(name)
                            .append(", value=").append(value).append("\n");
                }
            } else {
                for (Map.Entry<String, String> entry
                        : settings.list(userId, namespace).entrySet()) {
                    out.append("Row: ").append(row++).append(" name=")
                            .append(entry.getKey())
                            .append(", value=").append(entry.getValue()).append("\n");
                }
            }
            return ok(out.toString());
        }
        if ("insert".equals(sub) || "update".equals(sub)) {
            String key = null, value = null;
            for (String bind : parsed.values("--bind")) {
                String[] parts = bind.split(":", 3);
                if (parts.length >= 3 && parts[0].equals("name")) key = parts[2];
                if (parts.length >= 3 && parts[0].equals("value")) value = parts[2];
            }
            if (key == null || value == null) {
                return error("content " + sub + ": missing name/value\n");
            }
            settings.put(userId, namespace, key, value);
            return ok(("insert".equals(sub) ? "Inserted" : "Updated") + " 1 row\n");
        }
        if ("delete".equals(sub)) {
            if (name != null) settings.delete(userId, namespace, name);
            else settings.deleteNamespace(userId, namespace);
            return ok("Deleted 1 row\n");
        }
        return unsupported("content " + sub);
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
