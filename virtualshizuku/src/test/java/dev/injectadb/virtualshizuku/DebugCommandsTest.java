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

/** Tests for stage 3 debug/file shell commands. */
public final class DebugCommandsTest {
    static int failures = 0;
    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("vshizuku-fs").toFile();
        List<String> logs = new ArrayList<>(Arrays.asList(
                "12-16 20:00:00.000 100 101 D/Target: hello",
                "12-16 20:00:01.000 100 102 E/Other: error",
                "1797424817981\t10230\t100\t101\tD\tTarget\tcom.example.a\thello2"));

        VirtualContainer container = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) { return Arrays.asList("com.example.a"); }
            public boolean installPackage(String p, String apk) { return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { return true; }
            public boolean forceStop(String p, String t) { return true; }
            public boolean startActivity(String p, String t, String a) { return true; }
            public String topPackage() { return "com.example.a"; }
            public String resolveShellPath(String p, String path) {
                return path.startsWith("/virt") ? root.getAbsolutePath() + path : path;
            }
            public String displayShellPath(String p, String real) {
                String prefix = root.getAbsolutePath();
                return real.startsWith(prefix) ? real.substring(prefix.length()) : real;
            }
            public String foregroundPackage() { return "com.example.a"; }
            public List<String> readVirtualLogs(String req, String target, int max) {
                return new ArrayList<>(logs);
            }
        };
        PolicyEngine allowAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        VirtualShell shell = new VirtualShell(container, allowAll, null);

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
