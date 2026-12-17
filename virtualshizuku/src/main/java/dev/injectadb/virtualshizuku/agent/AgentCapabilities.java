package dev.injectadb.virtualshizuku.agent;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.VirtualShell;

/**
 * Step 8: agent capabilities (input injection, screenshot, UI tree).
 *
 * The actual device work happens in an injected client inside the target
 * virtual process (Instrumentation / input injection, window screenshot,
 * accessibility-style view traversal including dialogs and popups).
 * This facade is the policy gate in front of it: every operation is
 * checked and audited, coordinates are validated, and screenshot/UI-tree
 * results pass through a redactor so privacy-profile rules (FLAG_SECURE
 * apps, hidden packages) cannot be bypassed through the agent surface.
 */
public final class AgentCapabilities implements VirtualShell.DeviceSink {

    /** Implemented by the injected client bridge. */
    public interface DeviceBridge {
        boolean injectTap(int x, int y);
        boolean injectSwipe(int x1, int y1, int x2, int y2, int durationMs);
        boolean injectKey(int keyCode);
        boolean injectText(String text);
        /** Target-aware variants: null target means the foreground app. */
        default boolean injectTap(String targetPackage, int x, int y) {
            return injectTap(x, y);
        }
        default boolean injectSwipe(String targetPackage,
                                    int x1, int y1, int x2, int y2, int durationMs) {
            return injectSwipe(x1, y1, x2, y2, durationMs);
        }
        default boolean injectKey(String targetPackage, int keyCode) {
            return injectKey(keyCode);
        }
        default boolean injectText(String targetPackage, String text) {
            return injectText(text);
        }
        /** PNG bytes, or null. */
        byte[] screenshot();
        default byte[] screenshot(String targetPackage) { return screenshot(); }
        /** UI hierarchy XML, or null. */
        String uiTree();
        default String uiTree(String targetPackage) { return uiTree(); }
        int displayWidth();
        int displayHeight();
    }

    /** Redacts screenshot/UI-tree output per privacy profile. */
    public interface Redactor {
        byte[] redactScreenshot(String requestingPackage, byte[] png);
        String redactUiTree(String requestingPackage, String xml);
    }

    private final DeviceBridge bridge;
    private final PolicyEngine policy;
    private final Redactor redactor;
    private volatile String currentPackage = "unknown";

    public AgentCapabilities(DeviceBridge bridge, PolicyEngine policy, Redactor redactor) {
        this.bridge = bridge;
        this.policy = policy;
        this.redactor = redactor;
    }

    public void setCurrentPackage(String pkg) {
        this.currentPackage = pkg;
    }

    private boolean allowed(Capability cap, String detail) {
        PolicyEngine.Decision d = policy.check(currentPackage, cap, detail);
        policy.audit(currentPackage, cap, detail, d);
        return d == PolicyEngine.Decision.ALLOW;
    }

    private boolean inBounds(int x, int y) {
        int width = bridge.displayWidth();
        int height = bridge.displayHeight();
        boolean ok = x >= 0 && y >= 0 && x < width && y < height;
        if (!ok) {
            VirtualDiagnostics.log("agent bounds fail x=" + x + " y=" + y
                    + " width=" + width + " height=" + height
                    + " package=" + currentPackage);
        }
        return ok;
    }

    @Override
    public ShellCommandHandler.ShellResult input(String requestingPackage, String[] args) {
        setCurrentPackage(requestingPackage);
        return inputForTarget(null, args);
    }

    @Override
    public ShellCommandHandler.ShellResult input(String requestingPackage,
                                                 String targetPackage, String[] args) {
        setCurrentPackage(requestingPackage);
        return inputForTarget(targetPackage, args);
    }

    @Override
    public ShellCommandHandler.ShellResult screencap(String requestingPackage, String[] args) {
        setCurrentPackage(requestingPackage);
        return screencapForTarget(null, args);
    }

    @Override
    public ShellCommandHandler.ShellResult screencap(String requestingPackage,
                                                     String targetPackage, String[] args) {
        setCurrentPackage(requestingPackage);
        return screencapForTarget(targetPackage, args);
    }

    @Override
    public ShellCommandHandler.ShellResult uiDump(String requestingPackage, String[] args) {
        setCurrentPackage(requestingPackage);
        return uiDumpForTarget(null, args);
    }

    @Override
    public ShellCommandHandler.ShellResult uiDump(String requestingPackage,
                                                  String targetPackage, String[] args) {
        setCurrentPackage(requestingPackage);
        return uiDumpForTarget(targetPackage, args);
    }

    @Override
    public byte[] captureScreenshot(String requestingPackage) {
        return captureScreenshot(requestingPackage, null);
    }

    @Override
    public byte[] captureScreenshot(String requestingPackage, String targetPackage) {
        setCurrentPackage(requestingPackage);
        if (!allowed(Capability.SCREENSHOT, "screencap")) {
            return null;
        }
        byte[] png = bridge.screenshot(targetPackage);
        if (png == null) {
            VirtualDiagnostics.log("agent captureScreenshot null package=" + currentPackage
                    + " target=" + targetPackage);
        }
        if (png != null && redactor != null) {
            png = redactor.redactScreenshot(currentPackage, png);
        }
        return png;
    }

    @Override
    public ShellCommandHandler.ShellResult input(String[] args) {
        return inputForTarget(null, args);
    }

    private ShellCommandHandler.ShellResult inputForTarget(String targetPackage,
                                                           String[] args) {
        if (args.length == 0) return ShellCommandHandler.ShellResult.error("input: no subcommand\n");
        if (!allowed(Capability.INPUT_INJECTION, "input "
                + dev.injectadb.api.Compat.join(" ", args)
                + (targetPackage != null ? " target=" + targetPackage : ""))) {
            return ShellCommandHandler.ShellResult.error("Permission denied: input\n");
        }
        try {
            switch (args[0]) {
                case "tap": {
                    int x = Integer.parseInt(args[1]), y = Integer.parseInt(args[2]);
                    if (!inBounds(x, y)) return ShellCommandHandler.ShellResult.error("input tap: out of bounds\n");
                    return bridge.injectTap(targetPackage, x, y) ? ok() : err("tap failed", targetPackage);
                }
                case "swipe": {
                    int x1 = Integer.parseInt(args[1]), y1 = Integer.parseInt(args[2]);
                    int x2 = Integer.parseInt(args[3]), y2 = Integer.parseInt(args[4]);
                    int dur = args.length > 5 ? Integer.parseInt(args[5]) : 300;
                    if (!inBounds(x1, y1) || !inBounds(x2, y2))
                        return ShellCommandHandler.ShellResult.error("input swipe: out of bounds\n");
                    return bridge.injectSwipe(targetPackage, x1, y1, x2, y2, dur) ? ok()
                            : err("swipe failed", targetPackage);
                }
                case "keyevent": {
                    int code = parseKeyCode(args[1]);
                    return bridge.injectKey(targetPackage, code) ? ok()
                            : err("keyevent failed", targetPackage);
                }
                case "text": {
                    String text = dev.injectadb.api.Compat.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length))
                            .replace("%s", " ");
                    return bridge.injectText(targetPackage, text) ? ok()
                            : err("text failed", targetPackage);
                }
                default:
                    return new ShellCommandHandler.ShellResult(127, "",
                            "Unsupported input subcommand: " + args[0] + "\n");
            }
        } catch (Exception e) {
            return ShellCommandHandler.ShellResult.error("input: " + e.getMessage() + "\n");
        }
    }

    @Override
    public ShellCommandHandler.ShellResult screencap(String[] args) {
        return screencapForTarget(null, args);
    }

    private ShellCommandHandler.ShellResult screencapForTarget(String targetPackage,
                                                               String[] args) {
        if (!allowed(Capability.SCREENSHOT, "screencap")) {
            return ShellCommandHandler.ShellResult.error("Permission denied: screencap\n");
        }
        byte[] png = bridge.screenshot(targetPackage);
        if (png == null) {
            VirtualDiagnostics.log("agent screenshot null package=" + currentPackage
                    + " target=" + targetPackage);
            return err("screencap failed", targetPackage);
        }
        if (redactor != null) png = redactor.redactScreenshot(currentPackage, png);
        // Path form (screencap /sdcard/x.png) is written by the integration
        // layer; the core reports size so callers can verify capture worked.
        return ShellCommandHandler.ShellResult.ok("screencap: " + png.length + " bytes\n");
    }

    @Override
    public ShellCommandHandler.ShellResult uiDump(String[] args) {
        return uiDumpForTarget(null, args);
    }

    private ShellCommandHandler.ShellResult uiDumpForTarget(String targetPackage,
                                                            String[] args) {
        if (!allowed(Capability.UI_TREE, "uiautomator dump")) {
            return ShellCommandHandler.ShellResult.error("Permission denied: uiautomator\n");
        }
        String xml = bridge.uiTree(targetPackage);
        if (xml == null) {
            VirtualDiagnostics.log("agent uiTree null package=" + currentPackage
                    + " target=" + targetPackage);
            return err("uiautomator dump failed", targetPackage);
        }
        if (redactor != null) xml = redactor.redactUiTree(currentPackage, xml);
        return ShellCommandHandler.ShellResult.ok(xml + "\n");
    }

    static int parseKeyCode(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            switch (s.toUpperCase()) {
                case "KEYCODE_BACK": case "BACK": return 4;
                case "KEYCODE_HOME": case "HOME": return 3;
                case "KEYCODE_ENTER": case "ENTER": return 66;
                case "KEYCODE_DEL": case "DEL": return 67;
                case "KEYCODE_APP_SWITCH": return 187;
                default: throw new IllegalArgumentException("unknown keycode " + s);
            }
        }
    }

    private static ShellCommandHandler.ShellResult ok() {
        return ShellCommandHandler.ShellResult.ok("");
    }
    private static ShellCommandHandler.ShellResult err(String m) {
        return ShellCommandHandler.ShellResult.error(m + "\n");
    }
    private static ShellCommandHandler.ShellResult err(String m, String targetPackage) {
        return ShellCommandHandler.ShellResult.error(m
                + (targetPackage != null ? " (target " + targetPackage + ")" : "") + "\n");
    }
}
