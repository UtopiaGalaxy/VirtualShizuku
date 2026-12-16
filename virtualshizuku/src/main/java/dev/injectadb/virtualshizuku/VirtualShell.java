package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Virtual Shell entry point.
 *
 * <p>Shell syntax is intentionally delegated to the real {@code sh} by the
 * UserService exec hook; this class only interprets parsed argv. Each command
 * family is a {@link VirtualCommand} registered in a {@link CommandRouter},
 * with state shared through {@link VirtualDeviceState}. File utilities and
 * unknown fallbacks still go through {@link VirtualFileCommands}.</p>
 */
public final class VirtualShell {
    public static final int VIRTUAL_SHELL_UID = 2000;

    /** Sink for input/screenshot/UI-tree operations routed to injected clients. */
    public interface DeviceSink {
        ShellCommandHandler.ShellResult input(String[] args);
        ShellCommandHandler.ShellResult screencap(String[] args);
        ShellCommandHandler.ShellResult uiDump(String[] args);

        default ShellCommandHandler.ShellResult input(String requestingPackage, String[] args) {
            return input(args);
        }
        default ShellCommandHandler.ShellResult screencap(String requestingPackage, String[] args) {
            return screencap(args);
        }
        default ShellCommandHandler.ShellResult uiDump(String requestingPackage, String[] args) {
            return uiDump(args);
        }
        /** Raw PNG bytes for the current foreground window, or null. */
        default byte[] captureScreenshot(String requestingPackage) { return null; }
    }

    private final VirtualContainer container;
    private final PolicyEngine policy;
    private final DeviceSink device;
    private final VirtualDeviceState state = new VirtualDeviceState();
    private final VirtualFileCommands files;
    private final CommandRouter router = new CommandRouter();

    public VirtualShell(VirtualContainer container, PolicyEngine policy, DeviceSink device) {
        this.container = container;
        this.policy = policy;
        this.device = device;
        this.files = new VirtualFileCommands(container);
        registerCommands();
    }

    private void registerCommands() {
        router.register(new PackageCommand(container));
        router.alias("package", "pm");
        router.register(new ActivityCommand(container));
        router.alias("activity", "am");
        router.register(new SettingsCommand(state));
        router.register(new AppOpsCommand(container));
        router.register(new DumpsysCommand(container, state));
        SystemCommand system = new SystemCommand(state);
        router.register(system);
        for (String alias : new String[]{"whoami", "pwd", "echo", "wm", "getprop",
                "setprop", "service", "svc"}) {
            router.alias(alias, "id");
        }
        router.register(new ContentCommand(state));
        router.register(new DeviceConfigCommand(state));
        router.register(new LocksettingsCommand(state));
        router.register(new ImeCommand(state));
        router.register(new LogcatCommand(container));
        router.register(new DpmCommand(container));
        router.register(new InputCommand(device));
        router.register(new ScreencapCommand(device, container));
        router.register(new UiAutomatorCommand(device, container));
        router.register(new CmdCommand(router));
    }

    /** Seed device/system properties reported by getprop and the identity commands. */
    public void setProperty(String name, String value) {
        state.setProperty(name, value);
    }

    /** Battery level returned by dumpsys battery, clamped to 0..100. */
    public void setBatteryLevel(int level) {
        state.setBatteryLevel(level);
    }

    /** Physical display size returned by wm size. */
    public void setDisplaySize(int width, int height) {
        state.setDisplaySize(width, height);
    }

    public void setDisplayDensity(int density) {
        state.setDisplayDensity(density);
    }

    /** Commands implemented by this shell (excluding pure file utilities). */
    public List<String> supportedCommands() {
        return router.allNames();
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine) {
        return execute(requestingPackage, commandLine, null, null);
    }

    /**
     * Execute an already-parsed argv (PATH shims send exact arguments so
     * quotes and regexes survive).
     */
    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv) {
        return executeArgs(requestingPackage, argv, null, null);
    }

    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv,
                                                       byte[] stdin, String cwd) {
        if (argv == null || argv.length == 0) return ShellCommandHandler.ShellResult.ok("");
        List<String> tokens = new ArrayList<>();
        for (String arg : argv) if (arg != null) tokens.add(arg);
        if (tokens.isEmpty()) return ShellCommandHandler.ShellResult.ok("");
        return executeTokens(requestingPackage, tokens, stdin, cwd);
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine,
                                                   byte[] stdin, String cwd) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = 0;
        for (String segment : ShellParser.splitSegments(commandLine)) {
            List<String> tokens = ShellParser.tokenize(segment);
            if (tokens.isEmpty()) continue;
            ShellCommandHandler.ShellResult result =
                    executeTokens(requestingPackage, tokens, stdin, cwd);
            writeAll(stdout, result.stdoutBytes);
            writeAll(stderr, result.stderrBytes);
            if (result.exitCode != 0) {
                return ShellCommandHandler.ShellResult.fromBytes(result.exitCode,
                        stdout.toByteArray(), stderr.toByteArray());
            }
            exit = result.exitCode;
        }
        return ShellCommandHandler.ShellResult.fromBytes(exit,
                stdout.toByteArray(), stderr.toByteArray());
    }

    private static void writeAll(ByteArrayOutputStream out, byte[] data) {
        if (data != null && data.length > 0) out.write(data, 0, data.length);
    }

    private ShellCommandHandler.ShellResult executeTokens(String pkg, List<String> tokens,
                                                           byte[] stdin, String cwd) {
        String cmd = tokens.get(0);
        String[] args = tokens.subList(1, tokens.size()).toArray(new String[0]);
        CommandContext context = new CommandContext(cmd, pkg, args, stdin, cwd);
        VirtualCommand command = router.find(cmd);
        Capability capability = command != null
                ? command.capability(context) : capabilityFor(cmd, args);
        String segment = dev.injectadb.api.Compat.join(" ", tokens.toArray(new String[0]));
        PolicyEngine.Decision decision = policy.check(pkg, capability, segment);
        policy.audit(pkg, capability, segment, decision);
        if (decision == PolicyEngine.Decision.DENY) {
            return ShellCommandHandler.ShellResult.error("Permission denied: " + segment + "\n");
        }
        if (decision == PolicyEngine.Decision.CONFIRM_WITH_USER) {
            return ShellCommandHandler.ShellResult.error(
                    "Confirmation required: " + segment + "\n");
        }
        if (command != null) return command.execute(context);
        ShellCommandHandler.ShellResult fileResult = files.run(pkg, cmd, args, stdin, cwd);
        if (fileResult != null) return fileResult;
        return new ShellCommandHandler.ShellResult(127, "",
                "Unsupported in VirtualShizuku yet: " + cmd + "\n");
    }

    private static Capability capabilityFor(String cmd, String[] args) {
        switch (cmd) {
            case "ls": case "cat": case "stat": case "mkdir": case "rm": case "rmdir":
            case "mv": case "cp": case "chmod": case "readlink": case "realpath":
            case "find": case "grep": case "head": case "tail": case "wc": case "df":
            case "du": case "printf": case "test": case "[": case "true": case "false":
                return Capability.FILE_ACCESS;
            case "screenrecord":
                return Capability.SCREENSHOT;
            default:
                return Capability.SHELL_COMMANDS;
        }
    }
}
