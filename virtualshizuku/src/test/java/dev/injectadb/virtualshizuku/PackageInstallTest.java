package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualContainer;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java regression tests for phase 2.1 (package/AppOps writes) and phase
 * 2.2 (install sessions with base + split APKs). The fake container models
 * the persistent state contract the Bcore adapter implements so both shells
 * and multiple VirtualPackageService instances observe the same state.
 */
public final class PackageInstallTest {
    static int failures = 0;

    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    static final class Pkg {
        int version;
        final List<String> permissions = new ArrayList<>();
        final Set<String> splits = new HashSet<>();
    }

    static final class Session {
        final String packageName;
        final int userId;
        final boolean replace;
        final boolean downgrade;
        final boolean grantAll;
        final Map<String, byte[]> files = new LinkedHashMap<>();

        Session(String packageName, int userId, boolean replace, boolean downgrade,
                boolean grantAll) {
            this.packageName = packageName;
            this.userId = userId;
            this.replace = replace;
            this.downgrade = downgrade;
            this.grantAll = grantAll;
        }
    }

    static final class FakeContainer implements VirtualContainer {
        final Map<String, Pkg> packages = new LinkedHashMap<>();
        final Set<String> frozen = new HashSet<>();
        final Set<String> hidden = new HashSet<>();
        final Map<String, String> appOps = new HashMap<>();
        final Map<String, Boolean> grants = new HashMap<>();
        final Map<String, String> data = new HashMap<>();
        final Map<Integer, Session> sessions = new HashMap<>();
        final List<String> log = new ArrayList<>();
        int nextSession = 1;

        FakeContainer() {
            Pkg a = new Pkg();
            a.version = 1;
            a.permissions.add("android.permission.CAMERA");
            packages.put("com.example.a", a);
            Pkg b = new Pkg();
            b.version = 1;
            b.permissions.add("android.permission.CAMERA");
            packages.put("com.example.b", b);
            data.put("com.example.a", "a-data");
            data.put("com.example.b", "b-data");
        }

        @Override
        public List<String> listVirtualPackages(String requestingPackage) {
            return new ArrayList<>(packages.keySet());
        }

        @Override
        public boolean installPackage(String requestingPackage, String apkPath) {
            return false;
        }

        @Override
        public boolean setPackageFrozen(String requestingPackage, String targetPackage,
                                        boolean isFrozen) {
            if (!packages.containsKey(targetPackage)) return false;
            if (isFrozen) frozen.add(targetPackage); else frozen.remove(targetPackage);
            log.add("freeze:" + targetPackage + ":" + isFrozen);
            if (isFrozen) log.add("stop:" + targetPackage);
            return true;
        }

        @Override
        public boolean forceStop(String requestingPackage, String targetPackage) {
            log.add("stop:" + targetPackage);
            return packages.containsKey(targetPackage);
        }

        @Override
        public boolean startActivity(String requestingPackage, String targetPackage,
                                     String activityClass) {
            return packages.containsKey(targetPackage)
                    && !frozen.contains(targetPackage)
                    && !hidden.contains(targetPackage);
        }

        @Override
        public String topPackage() { return "com.example.a"; }

        @Override
        public String resolveShellPath(String requestingPackage, String shellPath) {
            return shellPath;
        }

        @Override
        public String getPackageApkPath(String requestingPackage, String targetPackage) {
            return packages.containsKey(targetPackage)
                    ? "/container/data/app/" + targetPackage + "/base.apk" : null;
        }

        @Override
        public List<String> getPackageApkPaths(String requestingPackage, String targetPackage) {
            Pkg pkg = packages.get(targetPackage);
            if (pkg == null) return Collections.emptyList();
            List<String> paths = new ArrayList<>();
            paths.add("/container/data/app/" + targetPackage + "/base.apk");
            for (String split : pkg.splits) {
                paths.add("/container/data/app/" + targetPackage + "/splits/" + split);
            }
            return paths;
        }

        @Override
        public boolean setPackageHidden(String requestingPackage, String targetPackage,
                                        boolean isHidden) {
            if (!packages.containsKey(targetPackage)) return false;
            if (isHidden) hidden.add(targetPackage); else hidden.remove(targetPackage);
            log.add("hide:" + targetPackage + ":" + isHidden);
            if (isHidden) log.add("stop:" + targetPackage);
            return true;
        }

        @Override
        public PackageState packageState(String requestingPackage, String targetPackage) {
            boolean installed = packages.containsKey(targetPackage);
            return new PackageState(installed,
                    installed && !frozen.contains(targetPackage),
                    installed && hidden.contains(targetPackage));
        }

        @Override
        public boolean isPackageInstalled(String requestingPackage, String targetPackage) {
            return packages.containsKey(targetPackage);
        }

        @Override
        public boolean isPackageFrozen(String requestingPackage, String targetPackage) {
            return frozen.contains(targetPackage);
        }

        @Override
        public boolean isPackageHidden(String requestingPackage, String targetPackage) {
            return hidden.contains(targetPackage);
        }

        @Override
        public List<String> requestedPermissions(String requestingPackage, String targetPackage) {
            Pkg pkg = packages.get(targetPackage);
            return pkg == null ? Collections.emptyList()
                    : new ArrayList<>(pkg.permissions);
        }

        @Override
        public boolean grantPermission(String requestingPackage, String targetPackage,
                                       String permission, boolean granted) {
            Pkg pkg = packages.get(targetPackage);
            if (pkg == null || !pkg.permissions.contains(permission)) return false;
            grants.put(targetPackage + "|" + permission, granted);
            log.add("grant:" + targetPackage + "|" + permission + ":" + granted);
            return true;
        }

        @Override
        public boolean setAppOp(String requestingPackage, String targetPackage,
                                String op, String mode) {
            if (!packages.containsKey(targetPackage)) return false;
            appOps.put(targetPackage + "|" + op, mode);
            log.add("appop:" + targetPackage + "|" + op + ":" + mode);
            return true;
        }

        @Override
        public String getAppOps(String requestingPackage, String targetPackage) {
            TreeMap<String, String> sorted = new TreeMap<>();
            String prefix = targetPackage + "|";
            for (Map.Entry<String, String> entry : appOps.entrySet()) {
                if (entry.getKey().startsWith(prefix)) {
                    sorted.put(entry.getKey().substring(prefix.length()), entry.getValue());
                }
            }
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> entry : sorted.entrySet()) {
                out.append(entry.getKey()).append(": ").append(entry.getValue()).append("\n");
            }
            return out.toString();
        }

        @Override
        public boolean resetAppOp(String requestingPackage, String targetPackage, String op) {
            if (!packages.containsKey(targetPackage)) return false;
            if (op == null) {
                appOps.keySet().removeIf(key -> key.startsWith(targetPackage + "|"));
            } else {
                appOps.remove(targetPackage + "|" + op);
            }
            return true;
        }

        @Override
        public boolean uninstallPackage(String requestingPackage, String targetPackage) {
            return uninstallPackage(requestingPackage, targetPackage, false);
        }

        @Override
        public boolean uninstallPackage(String requestingPackage, String targetPackage,
                                        boolean keepData) {
            if (!packages.containsKey(targetPackage)) return false;
            packages.remove(targetPackage);
            frozen.remove(targetPackage);
            hidden.remove(targetPackage);
            if (!keepData) data.remove(targetPackage);
            log.add("uninstall:" + targetPackage + ":" + keepData);
            return true;
        }

        @Override
        public boolean supportsInstallSessions() { return true; }

        @Override
        public int createInstallSession(String requestingPackage, String packageName,
                                        boolean replace, boolean downgrade,
                                        boolean grantAll, int userId) {
            if (userId < 0) return -1;
            int id = nextSession++;
            sessions.put(id, new Session(packageName, userId, replace, downgrade, grantAll));
            return id;
        }

        @Override
        public boolean writeInstallSession(String requestingPackage, int sessionId,
                                           String splitName, String apkPath) {
            Session session = sessions.get(sessionId);
            if (session == null) return false;
            try {
                session.files.put(normalizeSplit(splitName),
                        Files.readAllBytes(new File(apkPath).toPath()));
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public boolean writeInstallSession(String requestingPackage, int sessionId,
                                           String splitName, byte[] apkData) {
            Session session = sessions.get(sessionId);
            if (session == null || apkData == null) return false;
            session.files.put(normalizeSplit(splitName), apkData);
            return true;
        }

        private static String normalizeSplit(String splitName) {
            String name = splitName == null || splitName.trim().isEmpty()
                    ? "base.apk" : splitName.trim();
            return name.endsWith(".apk") ? name : name + ".apk";
        }

        @Override
        public InstallSessionResult commitInstallSession(String requestingPackage,
                                                         int sessionId) {
            Session session = sessions.remove(sessionId);
            if (session == null) {
                return InstallSessionResult.failure("INSTALL_FAILED_INTERNAL_ERROR",
                        "unknown session");
            }
            byte[] baseData = session.files.get("base.apk");
            if (baseData == null && session.files.size() == 1) {
                baseData = session.files.values().iterator().next();
            }
            if (baseData == null) {
                return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                        "missing base.apk");
            }
            String[] base = new String(baseData, StandardCharsets.UTF_8).split(":", 4);
            if (base.length < 3 || !"APK".equals(base[0])) {
                return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                        "bad base apk");
            }
            String pkg = base[1];
            int version;
            try {
                version = Integer.parseInt(base[2]);
            } catch (NumberFormatException e) {
                return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                        "bad version");
            }
            if (session.packageName != null && !session.packageName.equals(pkg)) {
                return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                        "package mismatch");
            }
            Pkg existing = packages.get(pkg);
            if (existing != null) {
                if (!session.replace) {
                    return InstallSessionResult.failure("INSTALL_FAILED_ALREADY_EXISTS", pkg);
                }
                if (!session.downgrade && version < existing.version) {
                    return InstallSessionResult.failure("INSTALL_FAILED_VERSION_DOWNGRADE",
                            "new " + version + " < old " + existing.version);
                }
            }
            List<String> permissions = new ArrayList<>();
            if (base.length >= 4 && !base[3].isEmpty()) {
                permissions.addAll(Arrays.asList(base[3].split(",")));
            }
            Set<String> splits = new HashSet<>();
            for (Map.Entry<String, byte[]> entry : session.files.entrySet()) {
                if ("base.apk".equals(entry.getKey())) continue;
                String[] split = new String(entry.getValue(), StandardCharsets.UTF_8).split(":", 4);
                if (split.length < 3 || !"SPLIT".equals(split[0])
                        || !pkg.equals(split[1]) || !String.valueOf(version).equals(split[2])) {
                    return InstallSessionResult.failure("INSTALL_FAILED_INVALID_APK",
                            "invalid split " + entry.getKey());
                }
                splits.add(entry.getKey());
            }
            Pkg target = existing != null ? existing : new Pkg();
            target.version = version;
            target.permissions.clear();
            target.permissions.addAll(permissions);
            target.splits.clear();
            target.splits.addAll(splits);
            packages.put(pkg, target);
            if (!data.containsKey(pkg)) data.put(pkg, "data:" + pkg);
            if (session.grantAll) {
                for (String permission : permissions) {
                    grants.put(pkg + "|" + permission, true);
                }
            }
            log.add("install:" + pkg + ":" + version + ":user=" + session.userId);
            return InstallSessionResult.success(pkg);
        }

        @Override
        public boolean abandonInstallSession(String requestingPackage, int sessionId) {
            return sessions.remove(sessionId) != null;
        }
    }

    static PolicyEngine allowAll() {
        return new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
    }

    static PolicyEngine denyAppOpsWrite() {
        return new PolicyEngine() {
            public Decision check(String p, Capability c, String d) {
                return c == Capability.APP_OPS_WRITE ? Decision.DENY : Decision.ALLOW;
            }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
    }

    static long sessionId(String stdout) {
        Matcher matcher = Pattern.compile("\\[(\\d+)]").matcher(stdout);
        return matcher.find() ? Long.parseLong(matcher.group(1)) : -1;
    }

    public static void main(String[] args) throws Exception {
        FakeContainer container = new FakeContainer();
        PolicyEngine allow = allowAll();
        VirtualShell shell = new VirtualShell(container, allow, null);

        // ---- Phase 2.1: real package state ----
        check("baseline list", shell.execute("x", "pm list packages")
                .stdout.contains("package:com.example.a"));
        check("pm disable succeeds", shell.execute("x", "pm disable com.example.b").exitCode == 0
                && container.frozen.contains("com.example.b")
                && container.log.contains("stop:com.example.b"));
        check("disabled package is listed with -d",
                shell.execute("x", "pm list packages -d").stdout.contains("com.example.b")
                        && !shell.execute("x", "pm list packages -d").stdout
                        .contains("com.example.a"));
        check("pm dump reports disabled", shell.execute("x", "pm dump com.example.b")
                .stdout.contains("enabled=0"));
        VirtualShell secondProcess = new VirtualShell(container, allow, null);
        check("package state shared across shells",
                secondProcess.execute("x", "pm dump com.example.b")
                        .stdout.contains("enabled=0"));
        check("pm enable clears freeze", shell.execute("x", "pm enable com.example.b").exitCode == 0
                && !container.frozen.contains("com.example.b"));
        check("pm suspend/unsuspend are real",
                shell.execute("x", "pm suspend com.example.b").exitCode == 0
                        && container.frozen.contains("com.example.b")
                        && shell.execute("x", "pm unsuspend com.example.b").exitCode == 0
                        && !container.frozen.contains("com.example.b"));
        check("freeze unknown package fails",
                shell.execute("x", "pm disable com.example.nope").exitCode != 0);

        check("pm hide succeeds", shell.execute("x", "pm hide com.example.a").exitCode == 0
                && container.hidden.contains("com.example.a")
                && container.log.contains("stop:com.example.a"));
        check("hidden package absent from list",
                !shell.execute("x", "pm list packages").stdout.contains("com.example.a")
                        && !secondProcess.execute("x", "pm list packages").stdout
                        .contains("com.example.a"));
        check("pm unhide restores listing",
                shell.execute("x", "pm unhide com.example.a").exitCode == 0
                        && !container.hidden.contains("com.example.a")
                        && shell.execute("x", "pm list packages").stdout
                        .contains("com.example.a"));
        check("hide unknown package fails",
                shell.execute("x", "pm hide com.example.nope").exitCode != 0);

        check("pm grant validates installed target",
                shell.execute("x", "pm grant com.example.nope android.permission.CAMERA").exitCode != 0
                        && !container.grants.containsKey("com.example.nope|android.permission.CAMERA"));
        check("pm grant rejects unrequested permission",
                shell.execute("x", "pm grant com.example.a android.permission.RECORD_AUDIO").exitCode != 0
                        && !container.grants.containsKey("com.example.a|android.permission.RECORD_AUDIO"));
        check("pm grant requested permission",
                shell.execute("x", "pm grant com.example.a android.permission.CAMERA").exitCode == 0
                        && Boolean.TRUE.equals(container.grants
                        .get("com.example.a|android.permission.CAMERA")));
        check("pm revoke recorded explicitly",
                shell.execute("x", "pm revoke com.example.a android.permission.CAMERA").exitCode == 0
                        && Boolean.FALSE.equals(container.grants
                        .get("com.example.a|android.permission.CAMERA")));

        check("appops set/get roundtrip",
                shell.execute("x", "appops set com.example.a CAMERA ignore").exitCode == 0
                        && shell.execute("x", "appops get com.example.a").stdout
                        .contains("CAMERA: ignore"));
        check("cmd appops shares the same state",
                shell.execute("x", "cmd appops get com.example.a CAMERA").stdout
                        .contains("CAMERA: ignore"));
        check("appops get succeeds for host/system package",
                shell.execute("x", "cmd appops get com.android.shell").exitCode == 0
                        && shell.execute("x", "cmd appops get com.android.shell").stdout
                        .contains("No operations."));
        check("appops get --op succeeds for host/system package",
                shell.execute("x", "cmd appops get com.android.shell CAMERA").exitCode == 0
                        && shell.execute("x", "cmd appops get com.android.shell CAMERA").stdout
                        .contains("No operations."));
        check("appops named options",
                shell.execute("x", "appops set --package com.example.a --op CAMERA --mode allow")
                        .exitCode == 0
                        && shell.execute("x", "appops get --package com.example.a --op CAMERA")
                        .stdout.contains("CAMERA: allow"));
        check("appops set rejects unknown package",
                shell.execute("x", "appops set com.example.nope CAMERA allow").exitCode != 0);
        check("appops set rejects invalid mode",
                shell.execute("x", "appops set com.example.a CAMERA nonsense").exitCode != 0);
        check("appops read capability is enough for get",
                new VirtualShell(container, denyAppOpsWrite(), null)
                        .execute("x", "appops get com.example.a").exitCode == 0);
        check("appops get still respects write denial for set",
                new VirtualShell(container, denyAppOpsWrite(), null)
                        .execute("x", "appops set com.example.a CAMERA allow").exitCode != 0);
        check("appops reset clears stored op",
                shell.execute("x", "appops reset com.example.a CAMERA").exitCode == 0
                        && !shell.execute("x", "appops get com.example.a").stdout
                        .contains("CAMERA"));
        check("appops get reports no operations for known empty package",
                shell.execute("x", "appops get com.example.b").stdout
                        .contains("No operations."));
        check("appops write does not fake success",
                shell.execute("x", "appops write com.example.a CAMERA allow").exitCode != 0);

        // ---- Phase 2.2: install sessions, split APKs, failure reasons ----
        File dir = Files.createTempDirectory("vshizuku-install-test").toFile();
        File baseV1 = write(dir, "base-v1.apk",
                "APK:com.example.new:1:android.permission.CAMERA");
        File baseV2 = write(dir, "base-v2.apk", "APK:com.example.new:2:android.permission.CAMERA");
        File splitEn = write(dir, "split-en.apk", "SPLIT:com.example.new:1:config.en");
        File splitHdpiV2 = write(dir, "split-hdpi-v2.apk", "SPLIT:com.example.new:2:config.hdpi");
        File splitWrongPkg = write(dir, "split-bad.apk", "SPLIT:com.other:1:config.en");
        File invalid = write(dir, "bad.apk", "not-an-apk");

        ShellCommandHandler.ShellResult create = shell.execute("x",
                "pm install-create -S 1200 -g -p com.example.new");
        long session = sessionId(create.stdout);
        check("install-create reports a session id", create.exitCode == 0 && session > 0
                && create.stdout.contains("Success: created install session"));
        check("install-write base and split",
                shell.execute("x", "pm install-write -S " + baseV1.length() + " "
                        + session + " base.apk " + baseV1.getAbsolutePath()).exitCode == 0
                        && shell.execute("x", "pm install-write " + session
                        + " config.en " + splitEn.getAbsolutePath()).exitCode == 0);
        ShellCommandHandler.ShellResult commit = shell.execute("x",
                "pm install-commit " + session);
        check("install-commit succeeds", commit.exitCode == 0
                && commit.stdout.contains("Success"));
        check("base + split package installed",
                container.packages.containsKey("com.example.new")
                        && container.packages.get("com.example.new").splits
                        .contains("config.en.apk")
                        && container.packages.get("com.example.new").version == 1);
        check("pm path reports base and split APKs",
                shell.execute("x", "pm path com.example.new").stdout
                        .contains("base.apk")
                        && shell.execute("x", "pm path com.example.new").stdout
                        .contains("splits/config.en.apk"));
        check("install -g granted runtime permission",
                Boolean.TRUE.equals(container.grants
                        .get("com.example.new|android.permission.CAMERA")));

        // Upgrade with -r keeps data and replaces the split set.
        long upgrade = sessionId(shell.execute("x", "pm install-create -r").stdout);
        shell.execute("x", "pm install-write " + upgrade + " base.apk "
                + baseV2.getAbsolutePath());
        shell.execute("x", "pm install-write " + upgrade + " config.hdpi "
                + splitHdpiV2.getAbsolutePath());
        ShellCommandHandler.ShellResult upgradeCommit = shell.execute("x",
                "pm install-commit " + upgrade);
        check("replace upgrade succeeds and keeps data",
                upgradeCommit.exitCode == 0
                        && container.packages.get("com.example.new").version == 2
                        && "data:com.example.new".equals(container.data.get("com.example.new"))
                        && container.packages.get("com.example.new").splits
                        .contains("config.hdpi.apk")
                        && !container.packages.get("com.example.new").splits
                        .contains("config.en.apk"));

        // Reinstall without -r must fail with an adb-style reason.
        long noReplace = sessionId(shell.execute("x", "pm install-create").stdout);
        shell.execute("x", "pm install-write " + noReplace + " base.apk "
                + baseV2.getAbsolutePath());
        ShellCommandHandler.ShellResult noReplaceCommit = shell.execute("x",
                "pm install-commit " + noReplace);
        check("existing package without -r reports ALREADY_EXISTS",
                noReplaceCommit.exitCode != 0
                        && noReplaceCommit.stderr.contains("INSTALL_FAILED_ALREADY_EXISTS"));

        // Downgrade requires -d.
        long downgrade = sessionId(shell.execute("x", "pm install-create -r").stdout);
        shell.execute("x", "pm install-write " + downgrade + " base.apk "
                + baseV1.getAbsolutePath());
        ShellCommandHandler.ShellResult downgradeCommit = shell.execute("x",
                "pm install-commit " + downgrade);
        check("downgrade without -d reports VERSION_DOWNGRADE",
                downgradeCommit.exitCode != 0
                        && downgradeCommit.stderr
                        .contains("INSTALL_FAILED_VERSION_DOWNGRADE"));
        long allowDowngrade = sessionId(shell.execute("x", "pm install-create -r -d").stdout);
        shell.execute("x", "pm install-write " + allowDowngrade + " base.apk "
                + baseV1.getAbsolutePath());
        ShellCommandHandler.ShellResult allowDowngradeCommit = shell.execute("x",
                "pm install-commit " + allowDowngrade);
        check("downgrade with -d succeeds",
                allowDowngradeCommit.exitCode == 0
                        && container.packages.get("com.example.new").version == 1);

        // Invalid base and mismatched split return precise errors.
        long invalidSession = sessionId(shell.execute("x", "pm install-create -r").stdout);
        shell.execute("x", "pm install-write " + invalidSession + " base.apk "
                + invalid.getAbsolutePath());
        ShellCommandHandler.ShellResult invalidCommit = shell.execute("x",
                "pm install-commit " + invalidSession);
        check("invalid base reports INSTALL_FAILED_INVALID_APK",
                invalidCommit.exitCode != 0
                        && invalidCommit.stderr.contains("INSTALL_FAILED_INVALID_APK"));
        long badSplit = sessionId(shell.execute("x", "pm install-create -r").stdout);
        shell.execute("x", "pm install-write " + badSplit + " base.apk "
                + baseV2.getAbsolutePath());
        shell.execute("x", "pm install-write " + badSplit + " config.en "
                + splitWrongPkg.getAbsolutePath());
        ShellCommandHandler.ShellResult badSplitCommit = shell.execute("x",
                "pm install-commit " + badSplit);
        check("mismatched split reports INSTALL_FAILED_INVALID_APK",
                badSplitCommit.exitCode != 0
                        && badSplitCommit.stderr.contains("INSTALL_FAILED_INVALID_APK"));

        // install-write from stdin (the adb '-') path.
        long stdinSession = sessionId(shell.execute("x", "pm install-create -r").stdout);
        byte[] baseBytes = Files.readAllBytes(baseV2.toPath());
        check("install-write accepts stdin",
                shell.execute("x", "pm install-write " + stdinSession
                        + " base.apk -", baseBytes, "/").exitCode == 0);
        check("stdin install commits",
                shell.execute("x", "pm install-commit " + stdinSession).exitCode == 0);

        // --user is carried into the session.
        long userSession = sessionId(shell.execute("x",
                "pm install-create -r --user 10").stdout);
        shell.execute("x", "pm install-write " + userSession + " base.apk "
                + baseV2.getAbsolutePath());
        shell.execute("x", "pm install-commit " + userSession);
        check("install --user reaches the session",
                container.log.contains("install:com.example.new:2:user=10"));

        // Abandon removes staged files without installing.
        long abandoned = sessionId(shell.execute("x", "pm install-create -r").stdout);
        shell.execute("x", "pm install-write " + abandoned + " base.apk "
                + baseV2.getAbsolutePath());
        check("install-abandon succeeds",
                shell.execute("x", "pm install-abandon " + abandoned).exitCode == 0);
        check("abandoned session cannot be committed",
                shell.execute("x", "pm install-commit " + abandoned).exitCode != 0
                        && shell.execute("x", "pm install-commit " + abandoned).stderr
                        .contains("INSTALL_FAILED_INTERNAL_ERROR"));

        // uninstall -k keeps data; a normal uninstall removes it.
        check("uninstall -k keeps data",
                shell.execute("x", "pm uninstall -k com.example.new").exitCode == 0
                        && !container.packages.containsKey("com.example.new")
                        && "data:com.example.new".equals(container.data.get("com.example.new"))
                        && container.log.contains("uninstall:com.example.new:true"));
        check("reinstall after -k sees retained data",
                installDirect(shell, container, baseV1, false)
                        && "data:com.example.new".equals(container.data.get("com.example.new")));
        check("uninstall without -k removes data",
                shell.execute("x", "pm uninstall com.example.new").exitCode == 0
                        && !container.data.containsKey("com.example.new"));

        // Direct pm install routes through the session API and reports failures.
        check("pm install succeeds",
                shell.execute("x", "pm install " + baseV1.getAbsolutePath()).exitCode == 0
                        && container.packages.containsKey("com.example.new"));
        check("pm install -S streams stdin",
                shell.execute("x", "pm install -r -S 100",
                        Files.readAllBytes(baseV2.toPath()), "/").exitCode == 0
                        && container.packages.get("com.example.new").version == 2);
        check("pm install failure includes INSTALL_FAILED reason",
                shell.execute("x", "pm install " + invalid.getAbsolutePath()).stderr
                        .contains("Failure [INSTALL_FAILED_INVALID_APK"));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }

    static boolean installDirect(VirtualShell shell, FakeContainer container, File base,
                                 boolean replace) {
        ShellCommandHandler.ShellResult create = shell.execute("x",
                "pm install-create" + (replace ? " -r" : ""));
        long id = sessionId(create.stdout);
        if (id <= 0) return false;
        if (shell.execute("x", "pm install-write " + id + " base.apk "
                + base.getAbsolutePath()).exitCode != 0) return false;
        return shell.execute("x", "pm install-commit " + id).exitCode == 0;
    }

    static File write(File dir, String name, String content) throws Exception {
        Path path = new File(dir, name).toPath();
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
        return path.toFile();
    }
}
