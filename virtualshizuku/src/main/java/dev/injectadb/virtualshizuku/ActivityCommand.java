package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualActivityService;

import java.util.List;

/** {@code am} and {@code cmd activity} adapter. */
public final class ActivityCommand implements VirtualCommand {
    private final VirtualActivityService activities;

    public ActivityCommand(VirtualActivityService activities) {
        this.activities = activities;
    }

    @Override public String name() {
        return "am";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.APP_SCHEDULING;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = parser().parse(context.args);
        List<String> pos = parsed.positionals();
        if (pos.isEmpty()) return error("am: no subcommand\n");
        String sub = pos.get(0);
        switch (sub) {
            case "get-current-user":
            case "get-current-user-id":
                return ok(activities.currentUserId() + "\n");
            case "start":
            case "start-activity":
                return start(context.pkg, parsed);
            case "force-stop":
                return forceStop(context.pkg, parsed);
            case "kill":
            case "kill-all":
                return ok("");
            case "startservice":
            case "start-service":
            case "start-foreground-service":
                return startService(context.pkg, parsed);
            case "broadcast":
                return broadcast(context.pkg, parsed);
            case "get-config":
                return ok("config: {0 1.0 0 1.0 " + "mcc0 mnc0}" + "\n");
            case "set-debug-app":
            case "clear-debug-app":
                return ok("");
            default:
                return unsupported("am " + sub);
        }
    }

    private static OptionParser parser() {
        return new OptionParser()
                .value("-n", "-a", "-d", "-t", "-c", "-p", "-e", "--es", "--ei",
                        "--ez", "--el", "--ef", "--eu", "--esa", "--esn", "--ecn",
                        "--eia", "--eial", "--efg", "--esl", "--efl", "--user",
                        "--display", "--task", "--activity-task",
                        "--receiver-permission", "--receiver-registered-only",
                        "--receiver-foreground", "--receiver-package",
                        "--include-stopped-packages", "--selector", "-f")
                .flag("-W", "-S", "-N", "--wait", "--stop", "-D", "--no-display",
                        "--cold", "--track-all", "--all-users", "--async",
                        "--receiver-exclude-stopped-packages", "--dump-heap", "-R",
                        "-P", "-r");
    }

    private ShellCommandHandler.ShellResult start(String requestingPackage, ParsedArgs parsed) {
        String component = parsed.value("-n");
        String packageName = parsed.value("-p");
        String activityClass = null;
        if (component != null) {
            String[] parts = component.split("/", 2);
            packageName = parts[0];
            activityClass = parts.length > 1 ? parts[1] : null;
        } else if (packageName != null) {
            component = packageName + "/";
        } else {
            return unsupported("am start (missing -n component or -p package)");
        }
        if (parsed.has("-S") || parsed.has("--stop")) {
            activities.forceStop(requestingPackage, packageName);
        }
        boolean started = activities.start(requestingPackage, packageName,
                activityClass);
        if (!started) return error("Error: Activity not started\n");
        StringBuilder intent = new StringBuilder();
        if (parsed.value("-a") != null) intent.append("act=").append(parsed.value("-a")).append(" ");
        if (parsed.value("-d") != null) intent.append("dat=").append(parsed.value("-d")).append(" ");
        intent.append("cmp=").append(component);
        return ok("Starting: Intent { " + intent.toString().trim() + " }\n");
    }

    private ShellCommandHandler.ShellResult forceStop(String requestingPackage, ParsedArgs parsed) {
        List<String> pos = parsed.positionals();
        String target = pos.size() > 1 ? pos.get(pos.size() - 1) : null;
        if (target == null) return error("am force-stop: missing package\n");
        boolean success = activities.forceStop(requestingPackage, target);
        return success ? ok("") : error("Error: force-stop failed for " + target + "\n");
    }

    private ShellCommandHandler.ShellResult startService(String requestingPackage, ParsedArgs parsed) {
        String component = parsed.value("-n");
        if (component == null) return unsupported("am startservice (missing -n component)");
        String[] parts = component.split("/", 2);
        return activities.startService(requestingPackage, parts[0],
                parts.length > 1 ? parts[1] : null)
                ? ok("Starting service: Intent { cmp=" + component + " }\n")
                : error("Error: Service not started\n");
    }

    private ShellCommandHandler.ShellResult broadcast(String requestingPackage, ParsedArgs parsed) {
        String action = parsed.value("-a");
        if (action == null) return unsupported("am broadcast (missing -a action)");
        boolean ok = activities.broadcast(requestingPackage, action);
        return ok ? ok("Broadcasting: Intent { act=" + action + " }\n")
                : error("Error: Broadcast failed\n");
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
