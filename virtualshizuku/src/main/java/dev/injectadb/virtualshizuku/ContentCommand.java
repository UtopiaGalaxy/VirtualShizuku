package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@code content} query/insert/update/delete against the virtual settings store. */
public final class ContentCommand implements VirtualCommand {
    private final VirtualDeviceState state;

    public ContentCommand(VirtualDeviceState state) {
        this.state = state;
    }

    @Override public String name() {
        return "content";
    }

    @Override public Capability capability(CommandContext context) {
        String sub = context.arg(0);
        return sub != null && "query".equals(sub)
                ? Capability.SHELL_COMMANDS : Capability.SETTINGS_WRITE;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("--uri", "--where", "--bind", "--user", "--display",
                        "--table", "--projection", "--sort", "--type", "--extra",
                        "--grant-uri-permission", "--mode")
                .flag("-h", "--help", "--no-write")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("content: no subcommand\n");
        String sub = pos.get(0);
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
                String value = state.getSetting(namespace, name, null);
                if (value != null) {
                    out.append("Row: ").append(row++).append(" name=").append(name)
                            .append(", value=").append(value).append("\n");
                }
            } else {
                String prefix = namespace + "/";
                for (Map.Entry<String, String> entry : state.settings().entrySet()) {
                    if (!entry.getKey().startsWith(prefix)) continue;
                    out.append("Row: ").append(row++).append(" name=")
                            .append(entry.getKey().substring(prefix.length()))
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
            state.putSetting(namespace, key, value);
            return ok(("insert".equals(sub) ? "Inserted" : "Updated") + " 1 row\n");
        }
        if ("delete".equals(sub)) {
            if (name != null) {
                state.removeSetting(namespace, name);
            } else {
                String prefix = namespace + "/";
                java.util.Iterator<String> it = state.settings().keySet().iterator();
                while (it.hasNext()) if (it.next().startsWith(prefix)) it.remove();
            }
            return ok("Deleted 1 row\n");
        }
        if ("call".equals(sub) || "read".equals(sub) || "write".equals(sub)) {
            return unsupported("content " + sub);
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
