package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.VirtualContainer;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Tests for stage 3 debug/file shell commands. */
public final class DebugCommandsTest {
    static int failures = 0;
    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("vshizuku-fs").toFile();
        final String[] startedExtras = new String[2];
        List<String> logs = new ArrayList<>(Arrays.asList(
                "12-16 20:00:00.000 100 101 D/Target: hello",
                "12-16 20:00:01.000 100 102 E/Other: error",
                "1797424817981\t10230\t100\t101\tD\tTarget\tcom.example.a\thello2"));
        final AtomicReference<VirtualContainer.ForegroundInfo> foreground =
                new AtomicReference<>(new VirtualContainer.ForegroundInfo(
                        "com.example.a", 111, true, 1000L));

        VirtualContainer container = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) { return Arrays.asList("com.example.a"); }
            public boolean installPackage(String p, String apk) { return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { return true; }
            public boolean forceStop(String p, String t) {
                foreground.set(new VirtualContainer.ForegroundInfo(
                        "com.example.probe", 300, true, System.currentTimeMillis()));
                return true;
            }
            public boolean startActivity(String p, String t, String a) { return true; }
            @Override public boolean startActivity(String p, String t, String a,
                                                   java.util.Map<String, String> extras) {
                startedExtras[0] = t;
                startedExtras[1] = extras != null ? extras.get("mode") : null;
                foreground.set(new VirtualContainer.ForegroundInfo(
                        "com.example.a", 222, true, System.currentTimeMillis()));
                return true;
            }
            public String topPackage() { return "com.example.a"; }
            public String resolveShellPath(String p, String path) {
                return path.startsWith("/virt") ? root.getAbsolutePath() + path : path;
            }
            public String displayShellPath(String p, String real) {
                String prefix = root.getAbsolutePath();
                return real.startsWith(prefix) ? real.substring(prefix.length()) : real;
            }
            public String foregroundPackage() { return "com.example.a"; }
            public VirtualContainer.ForegroundInfo foregroundInfo() { return foreground.get(); }
            public List<String> readVirtualLogs(String req, String target, int max) {
                return new ArrayList<>(logs);
            }
        };
        PolicyEngine allowAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        VirtualShell shell = new VirtualShell(container, allowAll, null);
        shell.setFeatures(Arrays.asList("android.hardware.camera", "android.hardware.wifi"));

        check("mkdir -p", shell.execute("x", "mkdir -p /virt/a/b").exitCode == 0);
        File virtRoot = new File(root, "virt");
        File a = new File(virtRoot, "a/b/hello.txt");
        try (FileOutputStream out = new FileOutputStream(a)) {
            out.write("line one\nline two\n".getBytes(StandardCharsets.UTF_8));
        }
        check("ls", shell.execute("x", "ls /virt/a/b").stdout.contains("hello.txt"));
        check("cat", shell.execute("x", "cat /virt/a/b/hello.txt").stdout.contains("line two"));
        check("stat", shell.execute("x", "stat /virt/a/b/hello.txt").stdout.toLowerCase().contains("size"));
        check("cp", shell.execute("x", "cp /virt/a/b/hello.txt /virt/a/b/copy.txt").exitCode == 0
                && new File(virtRoot, "a/b/copy.txt").isFile());
        check("mv", shell.execute("x", "mv /virt/a/b/copy.txt /virt/a/b/moved.txt").exitCode == 0
                && new File(virtRoot, "a/b/moved.txt").isFile());
        check("head", shell.execute("x", "head -n 1 /virt/a/b/hello.txt").stdout.trim().equals("line one"));
        check("tail", shell.execute("x", "tail -n 1 /virt/a/b/hello.txt").stdout.trim().equals("line two"));
        check("wc -c", shell.execute("x", "wc -c /virt/a/b/hello.txt").stdout.startsWith("18 "));
        check("grep -n -i", shell.execute("x", "grep -n -i LINE /virt/a/b/hello.txt").stdout.contains("1:line one"));
        check("find -name", shell.execute("x", "find /virt -name hello.txt").stdout.contains("/virt/a/b/hello.txt"));
        check("test -f", shell.execute("x", "test -f /virt/a/b/hello.txt").exitCode == 0);
        check("test -d", shell.execute("x", "[ -d /virt/a/b ]").exitCode == 0);
        check("chmod", shell.execute("x", "chmod 600 /virt/a/b/hello.txt").exitCode == 0);
        check("printf", shell.execute("x", "printf '%s-%d\\n' x 7").stdout.equals("x-7\n"));
        check("head -c raw bytes",
                shell.execute("x", "head -c 4 /virt/a/b/hello.txt").stdoutBytes.length == 4);
        check("grep -m -E",
                shell.execute("x", "grep -m 1 -E 'line one|line two' /virt/a/b/hello.txt")
                        .stdout.trim().equals("line one"));
        check("grep -o -c",
                shell.execute("x", "grep -o 'line [a-z]*' /virt/a/b/hello.txt")
                        .stdout.contains("line two")
                        && shell.execute("x", "grep -c line /virt/a/b/hello.txt")
                        .stdout.trim().equals("2"));
        check("wc stdin",
                shell.execute("x", "wc -l", "one\ntwo\n".getBytes(StandardCharsets.UTF_8), null)
                        .stdout.trim().equals("2"));
        check("cat stdin",
                shell.execute("x", "cat", "pipe-data\n".getBytes(StandardCharsets.UTF_8), null)
                        .stdout.trim().equals("pipe-data"));
        check("rm", shell.execute("x", "rm /virt/a/b/moved.txt").exitCode == 0
                && !new File(virtRoot, "a/b/moved.txt").exists());

        String logOut = shell.execute("x", "logcat -s Target").stdout;
        check("logcat tag", logOut.contains("hello") && !logOut.contains("Other"));
        check("logcat brief",
                shell.execute("x", "logcat -d -t 5 -v brief").stdout.contains("D/Target("));
        check("logcat buffer option",
                shell.execute("x", "logcat -d -b main -s Target").stdout.contains("hello")
                        && !shell.execute("x", "logcat -d -b main -s Target").stdout
                        .contains("Other"));
        String logFoxFormat = shell.execute("x",
                "logcat -v uid -v epoch -T 1797424817.000").stdout;
        check("logcat uid/epoch format", logFoxFormat.contains(
                "1797424817.981 10230 100 101 D Target: hello2"));
        check("content insert/query",
                shell.execute("x", "content insert --uri content://settings/system --bind name:s:foo --bind value:s:bar").exitCode == 0
                        && shell.execute("x", "content query --uri content://settings/system --where \"name='foo'\"").stdout.contains("value=bar"));
        check("device_config roundtrip",
                shell.execute("x", "device_config put ns key value").exitCode == 0
                        && shell.execute("x", "device_config get ns key").stdout.trim().equals("value"));
        check("locksettings roundtrip",
                shell.execute("x", "locksettings set-disabled true").exitCode == 0
                        && shell.execute("x", "locksettings get-disabled").stdout.trim().equals("true"));
        check("ime list", shell.execute("x", "ime list -s").exitCode == 0);
        check("screenrecord explicit unsupported",
                shell.execute("x", "screenrecord /sdcard/x.mp4").exitCode == 127);
        check("cmd wifi explicit unsupported",
                shell.execute("x", "cmd wifi status").exitCode == 127);
        check("ps uses container", shell.execute("x", "ps").stdout.contains("NAME"));
        check("id includes context",
                shell.execute("x", "id").stdout.contains("uid=2000(shell)")
                        && shell.execute("x", "id").stdout.contains("context=u:r:shell:s0"));
        check("am get-current-user",
                shell.execute("x", "am get-current-user").stdout.trim().equals("0"));
        shell.setBatteryLevel(73);
        check("dumpsys battery",
                shell.execute("x", "dumpsys battery").stdout.contains("level: 73"));
        check("dumpsys battery golden output",
                shell.execute("x", "dumpsys battery").stdout.equals(
                        "Current Battery Service state:\n"
                        + "  AC powered: true\n  USB powered: false\n"
                        + "  Wireless powered: false\n  status: 2\n  health: 2\n"
                        + "  present: true\n  level: 73\n  scale: 100\n"
                        + "  voltage: 4000\n  temperature: 300\n"));
        check("dumpsys alarm golden output",
                shell.execute("x", "dumpsys alarm").stdout.equals(
                        "Virtual alarm manager:\n  pending alarms: 0\n"
                        + "  next wakeup: none\n"));
        shell.setProperty("ro.build.version.sdk", "29");
        check("getprop seeded",
                shell.execute("x", "getprop ro.build.version.sdk").stdout.trim().equals("29"));
        check("getprop list", shell.execute("x", "getprop").stdout
                .contains("[ro.build.version.sdk]: [29]"));
        check("pm option ordering",
                shell.execute("x", "pm list --user 0 packages -f")
                        .stdout.startsWith("package:"));
        check("am start-activity options",
                shell.execute("x", "am start-activity --user 0 -n com.example.a/.Main "
                        + "-a android.intent.action.VIEW").exitCode == 0);
        check("am start -W waits and reports Status ok",
                shell.execute("x", "am start -W -S -n com.example.a/.Main "
                        + "--es mode text").stdout.contains("Status: ok")
                        && "text".equals(startedExtras[1]));

        // A killed app's agent record may still say active=true and carry the
        // old PID. -W must not accept it as the fresh target.
        final AtomicReference<VirtualContainer.ForegroundInfo> staleForeground =
                new AtomicReference<>(new VirtualContainer.ForegroundInfo(
                        "com.example.a", 111, true, 1000L));
        VirtualContainer staleContainer = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) { return Arrays.asList("com.example.a"); }
            public boolean installPackage(String p, String apk) { return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { return true; }
            public boolean forceStop(String p, String t) {
                staleForeground.set(new VirtualContainer.ForegroundInfo(
                        "com.example.probe", 300, true, System.currentTimeMillis()));
                return true;
            }
            public boolean startActivity(String p, String t, String a) {
                staleForeground.set(new VirtualContainer.ForegroundInfo(
                        "com.example.a", 111, true, 1000L));
                return true;
            }
            public String topPackage() { return staleForeground.get().packageName; }
            public String resolveShellPath(String p, String path) { return path; }
            public VirtualContainer.ForegroundInfo foregroundInfo() {
                return staleForeground.get();
            }
        };
        long oldWait = ActivityCommand.startWaitTimeoutMs;
        ActivityCommand.startWaitTimeoutMs = 400L;
        try {
            dev.injectadb.api.ShellCommandHandler.ShellResult timedOut =
                    new VirtualShell(staleContainer, allowAll, null)
                            .execute("x", "am start -W -S -n com.example.a/.Main");
            check("am start -W rejects stale foreground agent",
                    timedOut.exitCode != 0
                            && timedOut.stdout.contains("Status: timeout")
                            && timedOut.stderr.contains("timeout"));
        } finally {
            ActivityCommand.startWaitTimeoutMs = oldWait;
        }

        // The same stale record followed by the restarted process's fresh
        // record must succeed only after the fresh one appears.
        final AtomicReference<VirtualContainer.ForegroundInfo> delayedForeground =
                new AtomicReference<>(new VirtualContainer.ForegroundInfo(
                        "com.example.a", 111, true, 1000L));
        final long[] startedAt = {0L};
        VirtualContainer delayedContainer = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) { return Arrays.asList("com.example.a"); }
            public boolean installPackage(String p, String apk) { return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { return true; }
            public boolean forceStop(String p, String t) {
                delayedForeground.set(new VirtualContainer.ForegroundInfo(
                        "com.example.probe", 300, true, System.currentTimeMillis()));
                return true;
            }
            public boolean startActivity(String p, String t, String a) {
                startedAt[0] = System.currentTimeMillis();
                return true;
            }
            public String topPackage() { return delayedForeground.get().packageName; }
            public String resolveShellPath(String p, String path) { return path; }
            public VirtualContainer.ForegroundInfo foregroundInfo() {
                if (startedAt[0] > 0
                        && System.currentTimeMillis() - startedAt[0] >= 200L) {
                    return new VirtualContainer.ForegroundInfo(
                            "com.example.a", 222, true, System.currentTimeMillis());
                }
                return delayedForeground.get();
            }
        };
        try {
            ActivityCommand.startWaitTimeoutMs = 2000L;
            long began = System.currentTimeMillis();
            dev.injectadb.api.ShellCommandHandler.ShellResult fresh =
                    new VirtualShell(delayedContainer, allowAll, null)
                            .execute("x", "am start -W -S -n com.example.a/.Main");
            check("am start -W waits for fresh target agent",
                    fresh.exitCode == 0 && fresh.stdout.contains("Status: ok")
                            && System.currentTimeMillis() - began >= 150L);
        } finally {
            ActivityCommand.startWaitTimeoutMs = oldWait;
        }
        check("settings option ordering",
                shell.execute("x", "settings --user 0 put global optkey optval").exitCode == 0
                        && shell.execute("x", "settings get global optkey").stdout.trim()
                        .equals("optval"));
        check("wm density option", shell.execute("x", "wm density 480").stdout
                .contains("480"));
        check("cmd -l lists services", shell.execute("x", "cmd -l").stdout
                .contains("package") && shell.execute("x", "cmd -l").stdout.contains("input"));
        check("dumpsys -l lists services", shell.execute("x", "dumpsys -l").stdout
                .contains("battery"));
        check("pm feature queries",
                shell.execute("x", "pm list features").stdout
                        .contains("feature:android.hardware.camera")
                        && shell.execute("x", "pm has-feature android.hardware.wifi").exitCode == 0
                        && shell.execute("x", "pm has-feature missing.feature").exitCode != 0);
        check("wm size override/reset",
                shell.execute("x", "wm size 720x1280").stdout
                        .contains("Override size: 720x1280")
                        && shell.execute("x", "wm size reset").stdout
                        .contains("Physical size:"));
        check("wm density reset",
                shell.execute("x", "wm density 480").exitCode == 0
                        && shell.execute("x", "wm density reset").stdout
                        .contains("Physical density:"));
        check("dumpsys display override",
                shell.execute("x", "wm size 720x1280").exitCode == 0
                        && shell.execute("x", "dumpsys display").stdout.contains("720x1280"));
        check("svc toggle state",
                shell.execute("x", "svc wifi disable").exitCode == 0
                        && shell.execute("x", "dumpsys wifi").stdout.contains("disabled")
                        && shell.execute("x", "svc wifi enable").exitCode == 0
                        && shell.execute("x", "dumpsys wifi").stdout.contains("enabled"));
        check("cmd window service",
                shell.execute("x", "cmd window size").stdout.contains("Physical size:"));
        check("cmd user service",
                shell.execute("x", "cmd user current").stdout.contains("Current user: 0"));
        check("cmd connectivity service",
                shell.execute("x", "cmd connectivity airplane-mode enable").exitCode == 0
                        && shell.execute("x", "dumpsys connectivity").stdout
                        .contains("Airplane mode: true")
                        && shell.execute("x", "cmd connectivity airplane-mode disable").exitCode == 0);
        check("cmd power/notification services",
                shell.execute("x", "cmd power sleep").exitCode == 0
                        && shell.execute("x", "cmd power is-interactive").stdout.trim()
                        .equals("false")
                        && shell.execute("x", "cmd power wakeup").exitCode == 0
                        && shell.execute("x", "cmd notification list").stdout
                        .contains("No notifications"));
        File sharedState = new File(root, "device-state.properties");
        VirtualShell shellA = new VirtualShell(container, allowAll, null, sharedState);
        VirtualShell shellB = new VirtualShell(container, allowAll, null, sharedState);
        shellA.setFeatures(Arrays.asList("android.hardware.camera"));
        check("cross-process device state",
                shellA.execute("x", "settings put global shared_key 42").exitCode == 0
                        && shellB.execute("x", "settings get global shared_key").stdout.trim()
                        .equals("42")
                        && shellB.execute("x", "pm has-feature android.hardware.camera")
                        .exitCode == 0
                        && shellA.execute("x", "setprop persist.shared value").exitCode == 0
                        && shellB.execute("x", "getprop persist.shared").stdout.trim()
                        .equals("value")
                        && shellA.execute("x", "wm size 600x900").exitCode == 0
                        && shellB.execute("x", "dumpsys display").stdout
                        .contains("Override size: 600x900")
                        && shellA.execute("x", "svc wifi disable").exitCode == 0
                        && shellB.execute("x", "dumpsys wifi").stdout.contains("disabled"));
        check("settings per-user isolation",
                shell.execute("x", "settings --user 10 put global user_key ten").exitCode == 0
                        && shell.execute("x", "settings --user 10 get global user_key")
                        .stdout.trim().equals("ten")
                        && shell.execute("x", "settings get global user_key").stdout.trim()
                        .equals("null")
                        && shell.execute("x", "settings --user 10 list global").stdout
                        .contains("user_key=ten")
                        && shell.execute("x", "settings --user 10 delete global user_key")
                        .exitCode == 0
                        && shell.execute("x", "settings --user 10 get global user_key")
                        .stdout.trim().equals("null"));
        check("device service toggles",
                shell.execute("x", "svc bluetooth enable").exitCode == 0
                        && shell.execute("x", "dumpsys bluetooth_manager").stdout
                        .contains("enabled")
                        && shell.execute("x", "svc bluetooth disable").exitCode == 0);
        check("schema rejects unknown option",
                shell.execute("x", "settings --bogus get global x").exitCode != 0
                        && shell.execute("x", "settings --bogus get global x").stderr
                        .contains("Unknown option: --bogus"));
        check("schema rejects unknown subcommand",
                shell.execute("x", "settings frobnicate").exitCode == 127
                        && shell.execute("x", "settings frobnicate").stderr
                        .contains("Unsupported in VirtualShizuku yet: settings frobnicate"));
        check("schema scopes subcommand options",
                shell.execute("x", "pm path -f com.example.a").exitCode != 0
                        && shell.execute("x", "pm path -f com.example.a").stderr
                        .contains("Unknown option: -f"));
        check("dumpsys schema rejects unknown option",
                shell.execute("x", "dumpsys package --bogus com.example.a").exitCode != 0
                        && shell.execute("x", "dumpsys package --bogus com.example.a").stderr
                        .contains("Unknown option: --bogus"));
        check("system schema rejects unknown option",
                shell.execute("x", "wm size --bogus").exitCode != 0
                        && shell.execute("x", "wm size --bogus").stderr
                        .contains("Unknown option: --bogus"));
        check("file schema rejects unknown option",
                shell.execute("x", "ls --bogus").exitCode != 0
                        && shell.execute("x", "ls --bogus").stderr
                        .contains("Unknown option: --bogus"));
        check("cmd delegates child schema validation",
                shell.execute("x", "cmd package list packages").stdout
                        .contains("package:com.example.a")
                        && shell.execute("x", "cmd package list --bogus packages")
                        .exitCode == 1
                        && shell.execute("x", "cmd package list --bogus packages").stderr
                        .contains("Unknown option: --bogus"));
        check("content --user isolation",
                shell.execute("x", "content insert --user 10 --uri "
                        + "content://settings/global --bind name:s:content_key "
                        + "--bind value:s:content_value").exitCode == 0
                        && shell.execute("x", "content query --user 10 --uri "
                        + "content://settings/global --where \"name='content_key'\"").stdout
                        .contains("value=content_value")
                        && shell.execute("x", "content query --uri "
                        + "content://settings/global --where \"name='content_key'\"").stdout
                        .equals(""));

        VirtualShell.DeviceSink device = new VirtualShell.DeviceSink() {
            public dev.injectadb.api.ShellCommandHandler.ShellResult input(String[] a) {
                return dev.injectadb.api.ShellCommandHandler.ShellResult.ok("");
            }
            public dev.injectadb.api.ShellCommandHandler.ShellResult screencap(String[] a) {
                return dev.injectadb.api.ShellCommandHandler.ShellResult.ok("fallback\n");
            }
            public dev.injectadb.api.ShellCommandHandler.ShellResult uiDump(String[] a) {
                return dev.injectadb.api.ShellCommandHandler.ShellResult.ok("<hierarchy/>\n");
            }
            @Override public byte[] captureScreenshot(String pkg) {
                return new byte[]{1, 2, 3, 4};
            }
        };
        VirtualShell debugShell = new VirtualShell(container, allowAll, device);
        check("screencap writes file", debugShell.execute("x", "screencap /virt/shot.png").exitCode == 0
                && new File(root, "virt/shot.png").length() == 4);
        check("uiautomator dump writes file", debugShell.execute("x", "uiautomator dump /virt/ui.xml").exitCode == 0
                && new File(root, "virt/ui.xml").isFile());

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
