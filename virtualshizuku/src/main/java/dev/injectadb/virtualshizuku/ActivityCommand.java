package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.service.VirtualActivityService;

/** {@code am} and {@code cmd activity}: schema-routed activity manager CLI. */
public final class ActivityCommand extends SchemaCommand {
    /** Test hook: lower these in unit tests to exercise timeout paths quickly. */
    static volatile long startWaitTimeoutMs = 8000L;
    static volatile long focusSettleTimeoutMs = 6000L;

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
            VirtualContainer.ForegroundInfo before = activities.foregroundInfo();
            boolean targetWasForeground = before != null
                    && packageName.equals(before.packageName) && before.active;
            long stopAt = System.currentTimeMillis();
            activities.forceStop(requestingPackage, packageName);
            // Killing the top virtual activity makes Android tear down its
            // real host activity. Starting a new proxy before the host has a
            // resumed activity again can be dropped (and Bcore's foreground
            // registration still holds the dead process for a moment). Wait
            // for focus to return to another live agent, then launch.
            if (targetWasForeground) {
                waitForFocusReturn(activities, packageName, stopAt,
                        focusSettleTimeoutMs);
            }
            sleepForRestart();
            long launchAt = System.currentTimeMillis();
            boolean started = activities.start(requestingPackage, packageName,
                    activityClass, stringExtras(rawArgs));
            if (!started) return error("Error: Activity not started\n");
            boolean wait = args.has("-W") || args.has("--wait");
            if (wait && !waitForForeground(activities, packageName, launchAt, true)) {
                return timeout(component, packageName);
            }
            return startOutput(args, component, wait);
        }
        long launchAt = System.currentTimeMillis();
        boolean started = activities.start(requestingPackage, packageName,
                activityClass, stringExtras(rawArgs));
        if (!started) return error("Error: Activity not started\n");
        boolean wait = args.has("-W") || args.has("--wait");
        if (wait && !waitForForeground(activities, packageName, launchAt, false)) {
            return timeout(component, packageName);
        }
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

    /**
     * Wait until the target is a live, resumed agent. After a restart the
     * record must also have been written at/after {@code freshSince}; that
     * rejects the killed process's stale active entry even if its PID has
     * not been reaped yet. Package, PID and timestamp come from one snapshot
     * so an unrelated app becoming foreground cannot satisfy the check.
     */
    private static boolean waitForForeground(VirtualActivityService activities,
                                              String targetPackage, long freshSince,
                                              boolean requireFresh) {
        long deadline = System.currentTimeMillis() + startWaitTimeoutMs;
        while (System.currentTimeMillis() < deadline) {
            VirtualContainer.ForegroundInfo info = activities.foregroundInfo();
            if (info != null && targetPackage.equals(info.packageName)
                    && info.active && info.pid > 0) {
                if (!requireFresh || info.updatedAt == 0L
                        || info.updatedAt >= freshSince) {
                    return true;
                }
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** Wait for focus to move away from a stopped app to a freshly resumed one. */
    private static boolean waitForFocusReturn(VirtualActivityService activities,
                                               String stoppedPackage, long stopAt,
                                               long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            VirtualContainer.ForegroundInfo info = activities.foregroundInfo();
            if (info != null && info.active && info.pid > 0
                    && !stoppedPackage.equals(info.packageName)
                    && (info.updatedAt == 0L || info.updatedAt >= stopAt)) {
                return true;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static void sleepForRestart() {
        try {
            Thread.sleep(300L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ShellCommandHandler.ShellResult timeout(String component,
                                                            String packageName) {
        String output = "Starting: Intent { cmp=" + component + " }\nStatus: timeout\n";
        return new ShellCommandHandler.ShellResult(1, output,
                "Error: timeout waiting for " + packageName
                        + " to become the resumed foreground activity\n");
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
