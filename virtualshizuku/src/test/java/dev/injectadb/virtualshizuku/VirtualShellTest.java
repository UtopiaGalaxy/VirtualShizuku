package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Plain-main test runner: no JUnit dependency, runs on any JDK 17+. */
public final class VirtualShellTest {
    static int failures = 0;

    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        List<String> packages = new ArrayList<>(Arrays.asList("com.example.a", "com.example.b"));
        List<String> frozen = new ArrayList<>();
        VirtualContainer container = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) { return packages; }
            public boolean installPackage(String p, String apk) { packages.add("com.example.new"); return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { if (f) frozen.add(t); return packages.contains(t); }
            public boolean forceStop(String p, String t) { return packages.contains(t); }
            public boolean startActivity(String p, String t, String a) { return packages.contains(t); }
            public String topPackage() { return "com.example.a"; }
            public String resolveShellPath(String p, String path) { return "/container" + path; }
            public String getPackageApkPath(String p, String t) {
                return packages.contains(t) ? "/container/data/user/0/" + t + "/base.apk" : null;
            }
        };
        PolicyEngine allowAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        PolicyEngine denyScreenshot = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) {
                return c == Capability.SCREENSHOT ? Decision.DENY : Decision.ALLOW;
            }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        VirtualShell.DeviceSink device = new VirtualShell.DeviceSink() {
            public ShellCommandHandler.ShellResult input(String[] a) { return ShellCommandHandler.ShellResult.ok("input:" + String.join(",", a) + "\n"); }
            public ShellCommandHandler.ShellResult screencap(String[] a) { return ShellCommandHandler.ShellResult.ok("png\n"); }
            public ShellCommandHandler.ShellResult uiDump(String[] a) { return ShellCommandHandler.ShellResult.ok("<hierarchy/>\n"); }
        };

        VirtualShell shell = new VirtualShell(container, allowAll, device);
        check("id is shell uid", shell.execute("x", "id").stdout.contains("uid=2000(shell)"));
        check("pm list", shell.execute("x", "pm list packages").stdout.contains("package:com.example.a"));
        check("pm disable freezes", shell.execute("x", "pm disable com.example.b").exitCode == 0 && frozen.contains("com.example.b"));
        check("pm path missing", shell.execute("x", "pm path com.nope").exitCode != 0);
        check("pm unknown long option rejected",
                shell.execute("x", "pm list --bogus packages").exitCode == 1
                        && shell.execute("x", "pm list --bogus packages").stderr
                                .contains("Unknown option: --bogus"));
        check("pm unknown short option rejected",
                shell.execute("x", "pm list -z packages").exitCode == 1);
        check("pm central --user still accepted",
                shell.execute("x", "pm list --user 0 packages").exitCode == 0);
        check("pm dump unknown option rejected",
                shell.execute("x", "pm dump --bogus com.example.a").exitCode == 1
                        && shell.execute("x", "pm dump --bogus com.example.a").stderr
                                .contains("Unknown option: --bogus"));
        check("pm path uses container path",
                shell.execute("x", "pm path com.example.a").stdout
                        .contains("/container/data/user/0/com.example.a/base.apk"));
        check("am start -n", shell.execute("x", "am start -n com.example.a/.MainActivity").exitCode == 0);
        check("settings roundtrip", shell.execute("x", "settings put global foo bar").exitCode == 0
                && shell.execute("x", "settings get global foo").stdout.trim().equals("bar"));
        check("quoted echo", shell.execute("x", "echo 'a b' \"c d\"").stdout.trim().equals("a b c d"));
        check("segment chaining", shell.execute("x", "echo one; echo two").stdout.equals("one\ntwo\n"));
        check("input routed", shell.execute("x", "input tap 100 200").stdout.contains("input:tap,100,200"));
        check("dumpsys activity top", shell.execute("x", "dumpsys activity").stdout.contains("com.example.a"));
        check("unknown is 127", shell.execute("x", "frobnicate").exitCode == 127);
        check("failed segment keeps earlier stderr",
                shell.execute("x", "frobnicate; echo after").stderr.contains("Unsupported"));

        VirtualShell guarded = new VirtualShell(container, denyScreenshot, device);
        check("policy denies screenshot", guarded.execute("x", "screencap /sdcard/a.png").exitCode != 0);
        check("policy allows pm list", guarded.execute("x", "pm list packages").exitCode == 0);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
