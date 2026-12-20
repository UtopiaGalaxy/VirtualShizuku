package top.niunaijun.blackbox.core;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.Process;
import android.text.TextUtils;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;

import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.TrieTree;


@SuppressLint("SdCardPath")
public class IOCore {
    public static final String TAG = "IOCore";

    private static final IOCore sIOCore = new IOCore();
    private static final TrieTree mTrieTree = new TrieTree();
    private static final TrieTree sBlackTree = new TrieTree();
    private final Map<String, String> mRedirectMap = new java.util.concurrent.ConcurrentHashMap<>();

    private static final Map<String, Map<String, String>> sCachePackageRedirect = new HashMap<>();

    public static IOCore get() {
        return sIOCore;
    }

    
    public void addRedirect(String origPath, String redirectPath) {
        if (TextUtils.isEmpty(origPath) || TextUtils.isEmpty(redirectPath) || mRedirectMap.get(origPath) != null)
            return;
        
        mTrieTree.add(origPath);
        mRedirectMap.put(origPath, redirectPath);
        File redirectFile = new File(redirectPath);
        if (!redirectFile.exists()) {
            FileUtils.mkdirs(redirectPath);
        }
        NativeCore.addIORule(origPath, redirectPath);
    }

    public void addBlackRedirect(String path) {
        if (TextUtils.isEmpty(path))
            return;
        sBlackTree.add(path);
    }

    public String redirectPath(String path) {
        if (TextUtils.isEmpty(path))
            return path;
        if (isEnginePath(path)) {
            // Already a real engine-private path. This includes paths that
            // contain several /blackbox/ segments because a library joined
            // another already-redirected absolute path under its cache dir
            // (e.g. AndroidX ProcessLock). Do not redirect or shorten them
            // again; the real path must stay identical for write+mount+rename.
            return path;
        }
        String search = sBlackTree.search(path);
        if (!TextUtils.isEmpty(search))
            return search;

        // Replace only the first matching prefix occurrence. Replacing every
        // occurrence corrupts paths that legitimately contain the same virtual
        // path again later (nested file layout).
        String key = mTrieTree.search(path);
        if (!TextUtils.isEmpty(key)) {
            int pos = path.indexOf(key);
            if (pos >= 0) {
                String replacement = Objects.requireNonNull(mRedirectMap.get(key));
                path = path.substring(0, pos) + replacement
                        + path.substring(pos + key.length());
            }
        }

        return path;
    }

    private boolean isEnginePath(String path) {
        // Do NOT call BEnvironment here. Its static initializer asks the
        // framework for cacheDir, which performs File.exists -> OsStub ->
        // redirectPath while BEnvironment is still initializing, creating a
        // recursive ExceptionInInitializerError on process startup. The
        // redirect map already contains every real engine root once
        // enableRedirect has run; before that it is empty and no path can
        // have been redirected yet.
        for (String redirected : mRedirectMap.values()) {
            if (redirected == null || redirected.isEmpty()) continue;
            if (path.equals(redirected) || path.startsWith(redirected + "/")) return true;
        }
        return false;
    }

    public File redirectPath(File path) {
        if (path == null)
            return null;
        String pathStr = path.getAbsolutePath();
        return new File(redirectPath(pathStr));
    }

    public String redirectPath(String path, Map<String, String> rule) {
        if (TextUtils.isEmpty(path))
            return path;

        
        String key = mTrieTree.search(path);
        if (!TextUtils.isEmpty(key))
            path = path.replace(key, Objects.requireNonNull(rule.get(key)));

        return path;
    }

    public File redirectPath(File path, Map<String, String> rule) {
        if (path == null)
            return null;
        String pathStr = path.getAbsolutePath();
        return new File(redirectPath(pathStr, rule));
    }

    

    public void enableRedirect(Context context) {
        Map<String, String> rule = new LinkedHashMap<>();
        Set<String> blackRule = new HashSet<>();
        String packageName = context.getPackageName();

        try {
            ApplicationInfo packageInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, PackageManager.GET_META_DATA, BlackBoxCore.getUserId());
            int systemUserId = BlackBoxCore.getHostUserId();
            rule.put(String.format("/data/data/%s/lib", packageName), packageInfo.nativeLibraryDir);
            rule.put(String.format("/data/user/%d/%s/lib", systemUserId, packageName), packageInfo.nativeLibraryDir);

            // Native code can derive an APK path from the package name (for
            // example AppOps' signature check). Keep the package-local APK
            // spelling pointed at the real virtual base.apk; these more
            // specific rules must precede the generic data-directory rules
            // because native IO rules are matched in insertion order.
            String baseApkPath = BEnvironment.getBaseApkDir(packageName).getAbsolutePath();
            rule.put(String.format("/data/data/%s/base.apk", packageName), baseApkPath);
            rule.put(String.format("/data/user/%d/%s/base.apk", systemUserId, packageName), baseApkPath);
            rule.put(String.format("/data/app/%s/base.apk", packageName), baseApkPath);
            // Some native integrity checks scan /proc/self/maps and pick the
            // first base.apk mapping, which in a virtual process belongs to
            // the host app. A virtual app must only ever verify its own APK.
            try {
                String hostApkPath = BlackBoxCore.getContext().getApplicationInfo().sourceDir;
                if (!TextUtils.isEmpty(hostApkPath) && !hostApkPath.equals(baseApkPath)) {
                    rule.put(hostApkPath, baseApkPath);
                }
            } catch (Throwable ignored) {
            }

            rule.put(String.format("/data/data/%s", packageName), packageInfo.dataDir);
            rule.put(String.format("/data/user/%d/%s", systemUserId, packageName), packageInfo.dataDir);

            
            File profilesRoot = new File(BEnvironment.getVirtualRoot(), "profiles");
            FileUtils.mkdirs(profilesRoot.getAbsolutePath());
            
            rule.put("/data/misc/profiles", profilesRoot.getAbsolutePath());

            File profilesCurDir = new File(profilesRoot, String.format("cur/%d/%s", BlackBoxCore.getUserId(), packageName));
            File profilesRefDir = new File(profilesRoot, String.format("ref/%d/%s", BlackBoxCore.getUserId(), packageName));
            FileUtils.mkdirs(profilesCurDir.getAbsolutePath());
            FileUtils.mkdirs(profilesRefDir.getAbsolutePath());
            rule.put(String.format("/data/misc/profiles/cur/%d/%s", BlackBoxCore.getUserId(), packageName), profilesCurDir.getAbsolutePath());
            rule.put(String.format("/data/misc/profiles/ref/%d/%s", BlackBoxCore.getUserId(), packageName), profilesRefDir.getAbsolutePath());

            // Pre-create standard data subdirs; some apps (DataStore etc.)
            // fail hard when files/ does not exist yet.
            for (String sub : new String[]{"files", "cache", "no_backup", "databases",
                    "shared_prefs", "code_cache"}) {
                FileUtils.mkdirs(new File(packageInfo.dataDir, sub).getAbsolutePath());
            }

            if (BlackBoxCore.getContext().getExternalCacheDir() != null && context.getExternalCacheDir() != null) {
                File external = BEnvironment.getExternalUserDir(BlackBoxCore.getUserId());
                top.niunaijun.blackbox.privacy.PrivacyConfig privacy =
                        top.niunaijun.blackbox.privacy.PrivacyRuntime.policyOrNull();

                if (privacy != null && privacy.storageScope) {
                    // Storage scope: the app sees an empty virtual /sdcard that only contains the
                    // files the user explicitly mapped into it.
                    File scope = BEnvironment.getStorageScopeDir(packageName, BlackBoxCore.getUserId());
                    FileUtils.mkdirs(scope.getAbsolutePath());
                    // Create the standard top level directories so a file manager sees an
                    // empty, normal-looking storage instead of a missing Download/Pictures.
                    for (String dir : new String[]{"Download", "Pictures", "DCIM", "Movies",
                            "Music", "Documents", "Android/data", "Android/media"}) {
                        FileUtils.mkdirs(new File(scope, dir).getAbsolutePath());
                    }
                    for (String sub : new String[]{"files", "cache"}) {
                        FileUtils.mkdirs(new File(scope,
                                "Android/data/" + packageName + "/" + sub).getAbsolutePath());
                    }
                    rule.put("/sdcard", scope.getAbsolutePath());
                    rule.put("/mnt/sdcard", scope.getAbsolutePath());
                    rule.put(String.format("/storage/emulated/%d", systemUserId), scope.getAbsolutePath());
                    rule.put("/storage/emulated/0", scope.getAbsolutePath());
                    rule.put("/storage/self/primary", scope.getAbsolutePath());
                } else {
                    // Pre-create Android/data/<pkg>/{files,cache}: apps that
                    // inspect their external data dir crash when it is missing.
                    for (String sub : new String[]{"files", "cache"}) {
                        FileUtils.mkdirs(new File(external,
                                "Android/data/" + packageName + "/" + sub).getAbsolutePath());
                        FileUtils.mkdirs(new File(external,
                                "Android/media/" + packageName).getAbsolutePath());
                    }
                    rule.put("/sdcard", external.getAbsolutePath());
                    rule.put("/mnt/sdcard", external.getAbsolutePath());
                    rule.put("/storage/emulated/0", external.getAbsolutePath());
                    rule.put("/storage/self/primary", external.getAbsolutePath());
                    rule.put(String.format("/storage/emulated/%d", systemUserId), external.getAbsolutePath());

                    blackRule.add("/sdcard/Pictures");
                    blackRule.add(String.format("/storage/emulated/%d/Pictures", systemUserId));
                }

                if (privacy != null && privacy.fingerprintSpoof) {
                    File fingerprintDir = BEnvironment.getFingerprintDir(packageName, BlackBoxCore.getUserId());
                    File cpuInfo = new File(fingerprintDir, "cpuinfo");
                    if (cpuInfo.exists()) {
                        rule.put("/proc/cpuinfo", cpuInfo.getAbsolutePath());
                    }
                }
            }

            if (BlackBoxCore.get().isHideRoot()) {
                hideRoot(rule);
            }
            proc(rule);
        } catch (Exception e) {
            e.printStackTrace();
        }
        for (String key : rule.keySet()) {
            get().addRedirect(key, rule.get(key));
        }
        for (String s : blackRule) {
            get().addBlackRedirect(s);
        }
        NativeCore.enableIO();
    }

    private void hideRoot(Map<String, String> rule) {
        rule.put("/system/app/Superuser.apk", "/system/app/Superuser.apk-fake");
        rule.put("/sbin/su", "/sbin/su-fake");
        rule.put("/system/bin/su", "/system/bin/su-fake");
        rule.put("/system/xbin/su", "/system/xbin/su-fake");
        rule.put("/data/local/xbin/su", "/data/local/xbin/su-fake");
        rule.put("/data/local/bin/su", "/data/local/bin/su-fake");
        rule.put("/system/sd/xbin/su", "/system/sd/xbin/su-fake");
        rule.put("/system/bin/failsafe/su", "/system/bin/failsafe/su-fake");
        rule.put("/data/local/su", "/data/local/su-fake");
        rule.put("/su/bin/su", "/su/bin/su-fake");
    }

    private void proc(Map<String, String> rule) {
        int appPid = BlackBoxCore.getAppPid();
        int pid = Process.myPid();
        String selfProc = "/proc/self/";
        String proc = "/proc/" + pid + "/";

        String cmdline = new File(BEnvironment.getProcDir(appPid), "cmdline").getAbsolutePath();
        rule.put(proc + "cmdline", cmdline);
        rule.put(selfProc + "cmdline", cmdline);
    }
}
