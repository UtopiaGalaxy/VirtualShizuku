package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Virtual {@code logcat} over container-local structured logs. */
public final class LogcatCommand extends SchemaCommand {
    public LogcatCommand(VirtualContainer container) {
        super(buildSchema(container));
    }

    private static CommandSchema buildSchema(VirtualContainer container) {
        CommandSchema.Builder root = CommandSchema.builder("logcat")
                .capability(Capability.LOG_READ)
                .value("-t", "-T", "-s", "-v", "--pid", "--package", "-e", "-f",
                        "--user", "--tail", "-b")
                .flag("-d", "-c", "-q", "-D", "--audit")
                .handle((ctx, args) -> execute(container, ctx, args));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult execute(VirtualContainer container,
                                                           CommandContext context,
                                                           ParsedArgs parsed) {
        if (parsed.has("--audit")) return ShellCommandHandler.ShellResult.ok("");
        int tail = parseInt(parsed.value("-t"), 0);
        boolean clear = parsed.has("-c");
        boolean formatUid = false;
        boolean formatEpoch = false;
        boolean formatBrief = false;
        long startTime = parsed.hasValue("-T")
                ? parseEpoch(parsed.value("-T")) : -1;
        Set<String> tags = new HashSet<>();
        for (String tag : parsed.values("-s")) tags.add(tag);
        for (String tag : parsed.positionals()) {
            if (!tag.startsWith("-")) tags.add(tag);
        }
        String pidFilter = parsed.value("--pid");
        String target = parsed.value("--package");
        for (String format : parsed.values("-v")) {
            if ("uid".equals(format)) formatUid = true;
            else if ("epoch".equals(format)) formatEpoch = true;
            else if ("brief".equals(format)) formatBrief = true;
            else if ("threadtime".equals(format)) {
                formatUid = false;
                formatEpoch = false;
                formatBrief = false;
            }
        }
        if (clear) {
            return container.clearVirtualLogs(context.pkg, target)
                    ? ShellCommandHandler.ShellResult.ok("")
                    : ShellCommandHandler.ShellResult.error("logcat: cannot clear logs\n");
        }
        List<String> lines = container.readVirtualLogs(context.pkg, target,
                tail > 0 ? tail : 2000);
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            LogcatFormat.Entry entry = LogcatFormat.parseLine(line);
            if (entry != null) {
                if (pidFilter != null && !pidFilter.equals(entry.pid)) continue;
                if (startTime >= 0 && entry.epochMillis < startTime) continue;
                if (!tags.isEmpty() && !tags.contains(entry.tag)) continue;
                out.append(formatBrief ? LogcatFormat.formatBrief(entry)
                        : LogcatFormat.format(entry, formatUid, formatEpoch)).append("\n");
                continue;
            }
            if (pidFilter != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 3 || !parts[2].equals(pidFilter)) continue;
            }
            if (startTime >= 0) continue;
            if (!tags.isEmpty()) {
                boolean match = false;
                for (String tag : tags) {
                    if (line.contains("/" + tag + ":")) { match = true; break; }
                }
                if (!match) continue;
            }
            out.append(line);
            if (!line.endsWith("\n")) out.append("\n");
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private static int parseInt(String value, int fallback) {
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseEpoch(String value) {
        if (value == null) return -1;
        try {
            int dot = value.indexOf('.');
            long seconds = Long.parseLong(dot < 0 ? value : value.substring(0, dot));
            long millis = 0;
            if (dot >= 0) {
                String fraction = value.substring(dot + 1);
                while (fraction.length() < 3) fraction += "0";
                if (fraction.length() > 3) fraction = fraction.substring(0, 3);
                millis = Long.parseLong(fraction);
            }
            return seconds * 1000 + millis;
        } catch (Exception e) {
            return -1;
        }
    }
}
