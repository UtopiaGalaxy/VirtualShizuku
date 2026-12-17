package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.virtualshizuku.service.VirtualActivityService;

/** {@code am} and {@code cmd activity}: schema-routed activity manager CLI. */
public final class ActivityCommand extends SchemaCommand {
    public ActivityCommand(VirtualActivityService activities) {
        super(buildSchema(activities));
    }

    private static CommandSchema buildSchema(VirtualActivityService activities) {
        CommandSchema.Builder root = CommandSchema.builder("am")
                .capability(Capability.APP_SCHEDULING)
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
                        "-P", "-r")
                .handle((ctx, args) -> {
                    String first = args.positional(0);
                    if (first == null) return error("am: no subcommand\n");
                    return unsupported("am " + first);
                });
        root.node("get-current-user").handle((ctx, args) ->
                ok(activities.currentUserId() + "\n"));
        root.node("get-current-user-id").handle((ctx, args) ->
                ok(activities.currentUserId() + "\n"));
        root.node("start", "start-activity")
                .handle((ctx, args) -> start(activities, ctx.pkg, args));
        root.node("force-stop").handle((ctx, args) ->
                forceStop(activities, ctx.pkg, args));
        root.node("kill").handle((ctx, args) -> ok(""));
        root.node("kill-all").handle((ctx, args) -> ok(""));
        root.node("startservice", "start-service", "start-foreground-service")
                .handle((ctx, args) -> startService(activities, ctx.pkg, args));
        root.node("broadcast").handle((ctx, args) -> broadcast(activities, ctx.pkg, args));
        root.node("get-config").handle((ctx, args) ->
                ok("config: {0 1.0 0 1.0 mcc0 mnc0}\n"));
        root.node("set-debug-app").handle((ctx, args) -> ok(""));
        root.node("clear-debug-app").handle((ctx, args) -> ok(""));
        return root.build();
    }

    private static ShellCommandHandler.ShellResult start(VirtualActivityService activities,
                                                          String requestingPackage,
                                                          ParsedArgs args) {
        String component = args.value("-n");
        String packageName = args.value("-p");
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
        if (args.has("-S") || args.has("--stop")) {
            activities.forceStop(requestingPackage, packageName);
        }
        boolean started = activities.start(requestingPackage, packageName, activityClass);
        if (!started) return error("Error: Activity not started\n");
        StringBuilder intent = new StringBuilder();
        if (args.value("-a") != null) intent.append("act=").append(args.value("-a")).append(" ");
        if (args.value("-d") != null) intent.append("dat=").append(args.value("-d")).append(" ");
        intent.append("cmp=").append(component);
        return ok("Starting: Intent { " + intent.toString().trim() + " }\n");
    }

    private static ShellCommandHandler.ShellResult forceStop(VirtualActivityService activities,
                                                              String requestingPackage,
                                                              ParsedArgs args) {
        String target = lastPositional(args);
        if (target == null) return error("am force-stop: missing package\n");
        boolean success = activities.forceStop(requestingPackage, target);
        return success ? ok("") : error("Error: force-stop failed for " + target + "\n");
    }

    private static ShellCommandHandler.ShellResult startService(
            VirtualActivityService activities, String requestingPackage, ParsedArgs args) {
        String component = args.value("-n");
        if (component == null) return unsupported("am startservice (missing -n component)");
        String[] parts = component.split("/", 2);
        return activities.startService(requestingPackage, parts[0],
                parts.length > 1 ? parts[1] : null)
                ? ok("Starting service: Intent { cmp=" + component + " }\n")
                : error("Error: Service not started\n");
    }

    private static ShellCommandHandler.ShellResult broadcast(
            VirtualActivityService activities, String requestingPackage, ParsedArgs args) {
        String action = args.value("-a");
        if (action == null) return unsupported("am broadcast (missing -a action)");
        boolean ok = activities.broadcast(requestingPackage, action);
        return ok ? ok("Broadcasting: Intent { act=" + action + " }\n")
                : error("Error: Broadcast failed\n");
    }

    private static String lastPositional(ParsedArgs parsed) {
        java.util.List<String> pos = parsed.positionals();
        return pos.isEmpty() ? null : pos.get(pos.size() - 1);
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
