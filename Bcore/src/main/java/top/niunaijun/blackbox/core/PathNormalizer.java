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
        int userId = currentUserId();
        int hostUserId = hostUserId();
        String storage = "/storage/emulated/" + hostUserId;
        // First use the path layout itself. This works even if the activity thread has not been
        // fully initialised yet and avoids depending on package-name detection.
        String generic = normalizeEnginePath(path, storage, hostUserId);
        if (!generic.equals(path)) return generic;
        if (TextUtils.isEmpty(packageName)) return path;
        List<Rule> rules = new ArrayList<>();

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

    private static String normalizeEnginePath(String path, String storage, int hostUserId) {
        String marker = "/blackbox/";
        int index = path.indexOf(marker);
        if (index < 0) return path;
        String rest = path.substring(index + marker.length());

        if (rest.startsWith("scopes/storage/")) {
            String tail = rest.substring("scopes/storage/".length());
            int slash = tail.indexOf('/');
            // tail is <userId>/<package>[/...]; drop both ids, keep the suffix after package.
            if (slash > 0) {
                String afterUser = tail.substring(slash + 1);
                int next = afterUser.indexOf('/');
                return storage + (next < 0 ? "" : afterUser.substring(next));
            }
            return storage;
        }
        if (rest.startsWith("data/user/")) {
            String mapped = dataPath(rest.substring("data/user/".length()),
                    "/data/user/" + hostUserId + "/");
            return mapped == null ? path : mapped;
        }
        if (rest.startsWith("data/user_de/")) {
            String mapped = dataPath(rest.substring("data/user_de/".length()),
                    "/data/user_de/" + hostUserId + "/");
            return mapped == null ? path : mapped;
        }
        if (rest.startsWith("data/app/")) {
            String tail = rest.substring("data/app/".length());
            int slash = tail.indexOf('/');
            return "/data/app/" + (slash < 0 ? tail : tail.substring(0, slash))
                    + (slash < 0 ? "" : tail.substring(slash));
        }
        if (rest.startsWith("storage/emulated/")) {
            String tail = rest.substring("storage/emulated/".length());
            int slash = tail.indexOf('/');
            return storage + (slash < 0 ? "" : tail.substring(slash));
        }
        return path;
    }

    /** value is <userId>/<package>[/...] */
    private static String dataPath(String value, String targetPrefix) {
        int userSlash = value.indexOf('/');
        if (userSlash <= 0) return null;
        String afterUser = value.substring(userSlash + 1);
        int packageSlash = afterUser.indexOf('/');
        String packageName = packageSlash < 0 ? afterUser : afterUser.substring(0, packageSlash);
        if (TextUtils.isEmpty(packageName)) return null;
        String suffix = packageSlash < 0 ? "" : afterUser.substring(packageSlash);
        return targetPrefix + packageName + suffix;
    }

    private static void addVirtualRootRules(List<Rule> rules, String virtualRoot,
                                            String packageName, int userId, int hostUserId,
                                            String storage) {
        addRootRules(rules, virtualRoot, packageName, userId, hostUserId, storage);
        String alternate = alternateRoot(virtualRoot, hostUserId);
        if (alternate != null && !alternate.equals(virtualRoot)) {
            addRootRules(rules, alternate, packageName, userId, hostUserId, storage);
        }
    }

    private static void addRootRules(List<Rule> rules, String root, String packageName,
                                     int userId, int hostUserId, String storage) {
        // Storage scope: the virtual /sdcard is this per-app directory.
        add(rules, root + "/scopes/storage/" + userId + "/" + packageName, storage);
        // App data / DE data / installed code.
        add(rules, root + "/data/user/" + userId + "/" + packageName,
                "/data/user/" + hostUserId + "/" + packageName);
        add(rules, root + "/data/user_de/" + userId + "/" + packageName,
                "/data/user_de/" + hostUserId + "/" + packageName);
        add(rules, root + "/data/app/" + packageName, "/data/app/" + packageName);
        add(rules, root + "/storage/emulated/" + userId, storage);
    }

    /** /data/user/0/... and /data/data/... are the same directory on Android 10+. */
    private static String alternateRoot(String virtualRoot, int hostUserId) {
        String userPrefix = "/data/user/" + hostUserId + "/";
        if (virtualRoot.startsWith(userPrefix)) {
            return "/data/data/" + virtualRoot.substring(userPrefix.length());
        }
        if (virtualRoot.startsWith("/data/data/")) {
            return "/data/user/" + hostUserId + "/"
                    + virtualRoot.substring("/data/data/".length());
        }
        return null;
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
