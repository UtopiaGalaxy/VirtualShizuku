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
                .handle((ctx, args) -> start(activities, ctx.pkg, ctx.args, args));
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
                                                          String[] rawArgs,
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
            // Capture the current foreground agent before force-stop so -W can
            // wait for the restarted target process instead of accepting the
            // dying process's stale registration.
            int previousPid = activities.foregroundPid();
            activities.forceStop(requestingPackage, packageName);
            // Bcore kills the old virtual process asynchronously. Launching
            // in the same instant can target the dying process and leave no
            // new process behind, so let the kill settle before restarting.
            sleepForRestart();
            boolean started = activities.start(requestingPackage, packageName,
                    activityClass, stringExtras(rawArgs));
            if (!started) return error("Error: Activity not started\n");
            boolean wait = args.has("-W") || args.has("--wait");
            if (wait) waitForForeground(activities, packageName, previousPid, true);
            return startOutput(args, component, wait);
        }
        boolean started = activities.start(requestingPackage, packageName,
                activityClass, stringExtras(rawArgs));
        if (!started) return error("Error: Activity not started\n");
        boolean wait = args.has("-W") || args.has("--wait");
        if (wait) waitForForeground(activities, packageName,
                activities.foregroundPid(), false);
        return startOutput(args, component, wait);
    }

    private static java.util.Map<String, String> stringExtras(String[] argv) {
        java.util.Map<String, String> extras = new java.util.LinkedHashMap<>();
        if (argv == null) return extras;
        for (int i = 0; i < argv.length; i++) {
            if (!"--es".equals(argv[i])) continue;
            if (i + 2 >= argv.length) break;
            extras.put(argv[i + 1], argv[i + 2]);
            i += 2;
        }
        return extras;
    }

    private static void waitForForeground(VirtualActivityService activities,
                                           String targetPackage, int previousPid,
                                           boolean restarted) {
        long deadline = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < deadline) {
            String top = activities.topPackage();
            if (targetPackage.equals(top)) {
                int pid = activities.foregroundPid();
                if (!restarted || pid <= 0 || previousPid <= 0 || pid != previousPid) {
                    return;
                }
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void sleepForRestart() {
        try {
            Thread.sleep(300L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ShellCommandHandler.ShellResult startOutput(ParsedArgs args,
                                                                String component,
                                                                boolean wait) {
        StringBuilder intent = new StringBuilder();
        if (args.value("-a") != null) intent.append("act=").append(args.value("-a")).append(" ");
        if (args.value("-d") != null) intent.append("dat=").append(args.value("-d")).append(" ");
        intent.append("cmp=").append(component);
        String output = "Starting: Intent { " + intent.toString().trim() + " }\n";
        if (wait) output += "Status: ok\n";
        return ok(output);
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
