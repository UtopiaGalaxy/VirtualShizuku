package top.niunaijun.blackbox.core;

import android.text.TextUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Converts engine-private paths back into the paths a normal Android app would see.
 *
 * <p>IO redirection makes a virtual app's files live under
 * {@code /data/data/<host>/cache/blackbox/...}. If the app calls
 * {@link File#getCanonicalPath()} it would otherwise learn the host package name and the engine
 * layout. This class maps those canonical paths back to normal virtual-app paths, for example:
 * {@code .../blackbox/data/user/0/com.example} -> {@code /data/user/0/com.example} and
 * {@code .../blackbox/scopes/storage/0/com.example} -> {@code /storage/emulated/0}.</p>
 */
public final class PathNormalizer {

    private PathNormalizer() {
    }

    public static String normalize(String path) {
        if (TextUtils.isEmpty(path)) return path;
        String packageName = currentPackageName();
        if (TextUtils.isEmpty(packageName)) return path;
        int userId = currentUserId();
        int hostUserId = hostUserId();
        List<Rule> rules = new ArrayList<>();
        String storage = "/storage/emulated/" + hostUserId;

        String virtualRoot = absolute(BEnvironment.getVirtualRoot());
        if (virtualRoot != null) {
            addVirtualRootRules(rules, virtualRoot, packageName, userId, hostUserId, storage);
        }
        String externalRoot = absolute(BEnvironment.getExternalVirtualRoot());
        if (externalRoot != null) {
            // The engine's share of the real external storage.
            add(rules, externalRoot + "/storage/emulated/" + userId, storage);
            add(rules, externalRoot + "/storage/emulated/" + hostUserId, storage);
        }

        add(rules, absolute(BEnvironment.getDataDir(packageName, userId)),
                "/data/user/" + hostUserId + "/" + packageName);
        add(rules, absolute(BEnvironment.getDeDataDir(packageName, userId)),
                "/data/user_de/" + hostUserId + "/" + packageName);
        add(rules, absolute(BEnvironment.getAppDir(packageName)), "/data/app/" + packageName);
        add(rules, absolute(BEnvironment.getExternalDataDir(packageName, userId)),
                storage + "/Android/data/" + packageName);
        add(rules, absolute(BEnvironment.getExternalObbDir(packageName, userId)),
                storage + "/Android/obb/" + packageName);
        add(rules, absolute(BEnvironment.getExternalUserDir(userId)), storage);

        Collections.sort(rules, new Comparator<Rule>() {
            @Override
            public int compare(Rule left, Rule right) {
                return right.oldPrefix.length() - left.oldPrefix.length();
            }
        });
        for (Rule rule : rules) {
            if (path.equals(rule.oldPrefix)) {
                return rule.newPrefix;
            }
            if (path.startsWith(rule.oldPrefix + "/")) {
                return rule.newPrefix + path.substring(rule.oldPrefix.length());
            }
        }
        return path;
    }

    private static void addVirtualRootRules(List<Rule> rules, String virtualRoot,
                                            String packageName, int userId, int hostUserId,
                                            String storage) {
        // Storage scope: the virtual /sdcard is this per-app directory.
        add(rules, virtualRoot + "/scopes/storage/" + userId + "/" + packageName, storage);
        // App data / DE data / installed code.
        add(rules, virtualRoot + "/data/user/" + userId + "/" + packageName,
                "/data/user/" + hostUserId + "/" + packageName);
        add(rules, virtualRoot + "/data/user_de/" + userId + "/" + packageName,
                "/data/user_de/" + hostUserId + "/" + packageName);
        add(rules, virtualRoot + "/data/app/" + packageName, "/data/app/" + packageName);
        add(rules, virtualRoot + "/storage/emulated/" + userId, storage);

        // On some devices getCacheDir() returns /data/user/0/... while the canonical path is
        // /data/data/...; register both spellings.
        if (virtualRoot.startsWith("/data/user/")) {
            add(rules, "/data/data/" + virtualRoot.substring("/data/user/".length()) +
                    "/scopes/storage/" + userId + "/" + packageName, storage);
            add(rules, "/data/data/" + virtualRoot.substring("/data/user/".length()) +
                    "/data/user/" + userId + "/" + packageName,
                    "/data/user/" + hostUserId + "/" + packageName);
            add(rules, "/data/data/" + virtualRoot.substring("/data/user/".length()) +
                    "/data/user_de/" + userId + "/" + packageName,
                    "/data/user_de/" + hostUserId + "/" + packageName);
            add(rules, "/data/data/" + virtualRoot.substring("/data/user/".length()) +
                    "/data/app/" + packageName, "/data/app/" + packageName);
            add(rules, "/data/data/" + virtualRoot.substring("/data/user/".length()) +
                    "/storage/emulated/" + userId, storage);
        } else if (virtualRoot.startsWith("/data/data/")) {
            add(rules, "/data/user/0/" + virtualRoot.substring("/data/data/".length()) +
                    "/scopes/storage/" + userId + "/" + packageName, storage);
            add(rules, "/data/user/0/" + virtualRoot.substring("/data/data/".length()) +
                    "/data/user/" + userId + "/" + packageName,
                    "/data/user/" + hostUserId + "/" + packageName);
            add(rules, "/data/user/0/" + virtualRoot.substring("/data/data/".length()) +
                    "/data/user_de/" + userId + "/" + packageName,
                    "/data/user_de/" + hostUserId + "/" + packageName);
            add(rules, "/data/user/0/" + virtualRoot.substring("/data/data/".length()) +
                    "/data/app/" + packageName, "/data/app/" + packageName);
            add(rules, "/data/user/0/" + virtualRoot.substring("/data/data/".length()) +
                    "/storage/emulated/" + userId, storage);
        }
    }

    private static void add(List<Rule> rules, String oldPrefix, String newPrefix) {
        if (TextUtils.isEmpty(oldPrefix) || TextUtils.isEmpty(newPrefix)) return;
        while (oldPrefix.endsWith("/")) {
            oldPrefix = oldPrefix.substring(0, oldPrefix.length() - 1);
        }
        if (!oldPrefix.isEmpty()) {
            rules.add(new Rule(oldPrefix, newPrefix));
        }
    }

    private static String absolute(File file) {
        if (file == null) return null;
        try {
            return file.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String currentPackageName() {
        try {
            String packageName = BlackBoxCore.getAppPackageName();
            if (!TextUtils.isEmpty(packageName)) return packageName;
        } catch (Throwable ignored) {
        }
        try {
            return BActivityThread.getAppPackageName();
        } catch (Throwable t) {
            return null;
        }
    }

    private static int currentUserId() {
        try {
            return BlackBoxCore.getUserId();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int hostUserId() {
        try {
            int userId = BlackBoxCore.getHostUserId();
            return userId >= 0 ? userId : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static final class Rule {
        final String oldPrefix;
        final String newPrefix;

        Rule(String oldPrefix, String newPrefix) {
            this.oldPrefix = oldPrefix;
            this.newPrefix = newPrefix;
        }
    }
}
