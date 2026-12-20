package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Virtual Shell entry point.
 *
 * <p>Command lines are parsed and executed by the pure-Java
 * {@link ShellInterpreter} (quoting, variables, pipelines, redirections,
 * builtins, {@code ;}/{@code &&}/{@code ||}). Each command family is a
 * {@link VirtualCommand} registered in a {@link CommandRouter}, with state
 * shared through {@link VirtualDeviceState}. File utilities and unknown
 * fallbacks still go through {@link VirtualFileCommands}.</p>
 */
public final class VirtualShell {
    public static final int VIRTUAL_SHELL_UID = 2000;
    /** Default working directory for shell executions without an explicit cwd. */
    public static final String DEFAULT_CWD = ShellPaths.DEFAULT_CWD;

    /** Sink for input/screenshot/UI-tree operations routed to injected clients. */
    public interface DeviceSink {
        ShellCommandHandler.ShellResult input(String[] args);
        ShellCommandHandler.ShellResult screencap(String[] args);
        ShellCommandHandler.ShellResult uiDump(String[] args);

        default ShellCommandHandler.ShellResult input(String requestingPackage, String[] args) {
            return input(args);
        }
        default ShellCommandHandler.ShellResult input(String requestingPackage,
                                                      String targetPackage, String[] args) {
            return input(requestingPackage, args);
        }
        default ShellCommandHandler.ShellResult screencap(String requestingPackage, String[] args) {
            return screencap(args);
        }
        default ShellCommandHandler.ShellResult screencap(String requestingPackage,
                                                         String targetPackage, String[] args) {
            return screencap(requestingPackage, args);
        }
        default ShellCommandHandler.ShellResult uiDump(String requestingPackage, String[] args) {
            return uiDump(args);
        }
        default ShellCommandHandler.ShellResult uiDump(String requestingPackage,
                                                      String targetPackage, String[] args) {
            return uiDump(requestingPackage, args);
        }
        /** Raw PNG bytes for the current foreground window, or null. */
        default byte[] captureScreenshot(String requestingPackage) { return null; }
        /** Raw PNG bytes for a target virtual app (or the foreground one), or null. */
        default byte[] captureScreenshot(String requestingPackage, String targetPackage) {
            return captureScreenshot(requestingPackage);
        }
    }

    private final VirtualContainer container;
    private final PolicyEngine policy;
    private final DeviceSink device;
    private final VirtualDeviceState state;
    private final VirtualSystemServices services;
    private final VirtualFileCommands files;
    private final VirtualFileTransfer transfer;
    private final ShellInterpreter interpreter;
    private final CommandRouter router = new CommandRouter();

    public VirtualShell(VirtualContainer container, PolicyEngine policy, DeviceSink device) {
        this(container, policy, device, new VirtualDeviceState());
    }

    /**
     * Create a shell whose device state is shared across processes through
     * {@code stateFile} (for example the container's vshizuku state file).
     */
    public VirtualShell(VirtualContainer container, PolicyEngine policy, DeviceSink device,
                        File stateFile) {
        this(container, policy, device, new VirtualDeviceState(stateFile));
    }

    private VirtualShell(VirtualContainer container, PolicyEngine policy, DeviceSink device,
                         VirtualDeviceState state) {
        this.container = container;
        this.policy = policy;
        this.device = device;
        this.state = state;
        this.services = new VirtualSystemServices(container, state);
        this.files = new VirtualFileCommands(services.files, services.activities);
        this.transfer = new VirtualFileTransfer(container, services.files);
        this.interpreter = new ShellInterpreter(this);
        registerCommands();
    }

    private void registerCommands() {
        router.register(new PackageCommand(services.packages));
        router.alias("package", "pm");
        router.register(new ActivityCommand(services.activities));
        router.alias("activity", "am");
        router.register(new SettingsCommand(services.settings));
        router.register(new AppOpsCommand(services.appOps));
        router.register(new DumpsysCommand(services));
        for (VirtualCommand command : SystemCommand.create(services)) router.register(command);
        for (VirtualCommand command : AndroidServiceCommand.create(services)) router.register(command);
        router.register(new ContentCommand(services.settings));
        router.register(new DeviceConfigCommand(services.settings));
        router.register(new LocksettingsCommand(services.device));
        router.register(new ImeCommand(services.device));
        router.register(new LogcatCommand(container));
        router.register(new DpmCommand(container));
        router.register(new InputCommand(device));
        router.register(new ScreencapCommand(device, services.files));
        router.register(new UiAutomatorCommand(device, services.files));
        for (VirtualCommand command : files.commands()) router.register(command);
        for (VirtualCommand command : FileTransferCommands.create(this)) router.register(command);
        router.register(new ClipboardCommand(services.clipboard));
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

    public void setFeatures(List<String> features) {
        state.setFeatures(features);
    }

    /** Shared virtual service instances (same objects used by command handlers). */
    public VirtualSystemServices services() {
        return services;
    }

    /** Commands implemented by this shell (excluding pure file utilities). */
    public List<String> supportedCommands() {
        return router.allNames();
    }

    /** Sink for input/screenshot/UI-tree operations routed to injected clients. */
    public DeviceSink deviceSink() {
        return device;
    }

    /** Shared chunked transfer helper (sessions + recursive listing). */
    public VirtualFileTransfer fileTransfer() {
        return transfer;
    }

    /**
     * Run the policy check and audit for one operation and return the raw
     * decision (so callers can distinguish DENY from CONFIRM_WITH_USER).
     */
    PolicyEngine.Decision decide(String pkg, Capability capability, String detail) {
        PolicyEngine.Decision decision = policy.check(pkg, capability, detail);
        policy.audit(pkg, capability, detail, decision);
        return decision;
    }

    /**
     * Policy check + audit. Returns true iff the decision is ALLOW; DENY and
     * CONFIRM_WITH_USER both return false.
     */
    public boolean checkPolicy(String pkg, Capability capability, String detail) {
        return decide(pkg, capability, detail) == PolicyEngine.Decision.ALLOW;
    }

    /** Owning container (used by Binder file-transfer transactions). */
    public VirtualContainer container() {
        return container;
    }

    ShellInterpreter interpreter() {
        return interpreter;
    }

    /**
     * Construct and start a virtual process running the shell interpreter.
     * Returns immediately; the command runs on a worker thread. The caller
     * owns stdin/stdout/stderr; the process closes them when it finishes.
     *
     * <p>{@code cmd} forms: {@code {"sh","-c","<script>"}} runs a script,
     * {@code {"sh"}} (or a first token ending in {@code /sh} with no
     * {@code -c}) runs an interactive line-by-line shell, and any other argv
     * runs that command once. {@code env} is an array of {@code K=V} strings
     * merged over the shell defaults; {@code dir} null/empty means
     * {@link #DEFAULT_CWD}.</p>
     */
    public VirtualShellProcess startProcess(String pkg, String[] cmd, String[] env, String dir,
                                            InputStream stdin, OutputStream stdout,
                                            OutputStream stderr) {
        VirtualShellProcess process = new VirtualShellProcess(this, pkg, cmd, env, dir,
                stdin, stdout, stderr);
        process.start();
        return process;
    }

    /**
     * Execute a command line with full shell semantics (quotes, variables,
     * {@code ;} / {@code &&} / {@code ||}, pipelines, redirections, builtins).
     * A null/empty {@code cwd} defaults to {@link #DEFAULT_CWD} so relative
     * paths work; a null/empty environment receives the default shell env.
     */
    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine) {
        return execute(requestingPackage, commandLine, null, null, null);
    }

    /**
     * Execute an already-parsed argv (PATH shims send exact arguments so
     * quotes and regexes survive).
     */
    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv) {
        return executeArgs(requestingPackage, argv, null, null, null);
    }

    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv,
                                                       byte[] stdin, String cwd) {
        return executeArgs(requestingPackage, argv, stdin, cwd, null);
    }

    public ShellCommandHandler.ShellResult executeArgs(String requestingPackage, String[] argv,
                                                       byte[] stdin, String cwd,
                                                       Map<String, String> env) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        InputStream in = stdin != null ? new ByteArrayInputStream(stdin) : null;
        ShellInterpreter.Session session = new ShellInterpreter.Session(cwd, env);
        int code = interpreter.runArgv(requestingPackage, argv, in, stdout, stderr, session);
        return ShellCommandHandler.ShellResult.fromBytes(code,
                stdout.toByteArray(), stderr.toByteArray());
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine,
                                                   byte[] stdin, String cwd) {
        return execute(requestingPackage, commandLine, stdin, cwd, null);
    }

    public ShellCommandHandler.ShellResult execute(String requestingPackage, String commandLine,
                                                   byte[] stdin, String cwd,
                                                   Map<String, String> env) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        InputStream in = stdin != null ? new ByteArrayInputStream(stdin) : null;
        ShellInterpreter.Session session = new ShellInterpreter.Session(cwd, env);
        int code = interpreter.run(requestingPackage,
                commandLine != null ? commandLine : "", in, stdout, stderr, session);
        return ShellCommandHandler.ShellResult.fromBytes(code,
                stdout.toByteArray(), stderr.toByteArray());
    }

    /**
     * Execute one non-builtin command through the command router / file
     * utilities with the standard policy check and device-state lock. The
     * interpreter calls this after resolving builtins and redirections.
     */
    ShellCommandHandler.ShellResult executeSimpleCommand(String pkg, String[] argv,
                                                        byte[] stdin, InputStream stdinStream,
                                                        String cwd, Map<String, String> env) {
        if (argv == null || argv.length == 0) return ShellCommandHandler.ShellResult.ok("");
        String cmd = argv[0];
        String[] args = argv.length > 1
                ? Arrays.copyOfRange(argv, 1, argv.length) : new String[0];
        CommandContext context = new CommandContext(cmd, pkg, args, stdin, stdinStream,
                cwd, env);
        VirtualCommand command = router.find(cmd);
        Capability capability = command != null
                ? command.capability(context) : capabilityFor(cmd, args);
        String segment = dev.injectadb.api.Compat.join(" ", argv);
        PolicyEngine.Decision decision = policy.check(pkg, capability, segment);
        policy.audit(pkg, capability, segment, decision);
        if (decision == PolicyEngine.Decision.DENY) {
            return ShellCommandHandler.ShellResult.error("Permission denied: " + segment + "\n");
        }
        if (decision == PolicyEngine.Decision.CONFIRM_WITH_USER) {
            return ShellCommandHandler.ShellResult.error(
                    "Confirmation required: " + segment + "\n");
        }
        state.reload();
        if (command != null && "sleep".equals(cmd)) {
            // sleep never touches device state; don't hold the shared state
            // monitor while it blocks, so other virtual processes stay live.
            return command.execute(context);
        }
        synchronized (state) {
            if (command != null) return command.execute(context);
            ShellCommandHandler.ShellResult fileResult =
                    files.run(pkg, cmd, args, context::readStdin, cwd);
            if (fileResult != null) return fileResult;
            return new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: " + cmd + "\n");
        }
    }

    private static Capability capabilityFor(String cmd, String[] args) {
        switch (cmd) {
            case "ls": case "cat": case "stat": case "mkdir": case "rm": case "rmdir":
            case "mv": case "cp": case "chmod": case "readlink": case "realpath":
            case "find": case "grep": case "head": case "tail": case "wc": case "df":
            case "du": case "printf": case "test": case "[": case "true": case "false":
            case "push": case "pull": case "sync": case "external-root":
                return Capability.FILE_ACCESS;
            case "screenrecord":
                return Capability.SCREENSHOT;
            default:
                return Capability.SHELL_COMMANDS;
        }
    }
}
