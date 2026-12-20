package top.niunaijun.blackbox.utils;

import top.niunaijun.blackbox.BlackBoxCore;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Container-local log sink, fed by the hooked android.util.Log.println_native.
 * Each virtual app writes to its own file under the container system dir; the
 * host logd permission is never needed.
 */
public final class VirtualDebugLog {
    private static final long MAX_BYTES = 2L * 1024L * 1024L;
    private static volatile File sDir;
    private static volatile String sPackage;
    private static final Object LOCK = new Object();
    private static FileOutputStream sOut;
    private static FileOutputStream sOutAll;
    private static final ThreadLocal<Boolean> IN_APPEND = new ThreadLocal<>();
    private static final ThreadLocal<SimpleDateFormat> FORMAT =
            new ThreadLocal<SimpleDateFormat>() {
                @Override protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
                }
            };

    private VirtualDebugLog() {}

    public static void configure(String packageName, File dir) {
        if (packageName == null || dir == null) return;
        synchronized (LOCK) {
            if (BlackBoxCore.get().isNoLog()) {
                if (sOut != null) {
                    try { sOut.close(); } catch (Throwable ignored) {}
                    sOut = null;
                }
                if (sOutAll != null) {
                    try { sOutAll.close(); } catch (Throwable ignored) {}
                    sOutAll = null;
                }
                sPackage = null;
                sDir = null;
                return;
            }
            if (sOut != null && (sPackage == null || !sPackage.equals(packageName))) {
                try { sOut.close(); } catch (Throwable ignored) {}
                sOut = null;
            }
            if (sOutAll == null) {
                // lazily opened in append; close if configure changes package
            }
            sPackage = packageName;
            sDir = dir;
        }
    }

    public static String packageName() {
        return sPackage;
    }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    public static File logFile(String packageName) {
        File dir = sDir;
        if (dir == null || packageName == null) return null;
        return new File(dir, packageName + ".log");
    }

    /** Called from native Log.println_native hook. Must never log or throw. */
    public static void append(int buf, int priority, String tag, String msg) {
        String pkg = sPackage;
        File dir = sDir;
        if (pkg == null || dir == null) return;
        if (Boolean.TRUE.equals(IN_APPEND.get())) return;
        IN_APPEND.set(Boolean.TRUE);
        try {
            synchronized (LOCK) {
                if (!dir.exists()) dir.mkdirs();
                File file = new File(dir, pkg + ".log");
                if (file.length() > MAX_BYTES) {
                    if (sOut != null) {
                        try { sOut.close(); } catch (Throwable ignored) {}
                        sOut = null;
                    }
                    File old = new File(dir, pkg + ".log.1");
                    if (old.exists()) old.delete();
                    file.renameTo(old);
                }
                if (sOut == null) sOut = new FileOutputStream(file, true);
                File allFile = new File(dir, "all.log");
                if (sOutAll == null) sOutAll = new FileOutputStream(allFile, true);
                char level = "VDIWEF".charAt(Math.max(0, Math.min(5, priority)));
                long now = System.currentTimeMillis();
                int uid = android.os.Process.myUid();
                int pid = android.os.Process.myPid();
                int tid = android.os.Process.myTid();
                // Structured record (tab separated, 8 columns):
                // epochMillis, uid, pid, tid, level, tag, package, message
                String line = now + "\t" + uid + "\t" + pid + "\t" + tid + "\t"
                        + level + "\t" + clean(tag) + "\t" + clean(pkg) + "\t"
                        + clean(msg) + "\n";
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                sOut.write(bytes);
                sOutAll.write(bytes);
            }
        } catch (Throwable ignored) {
            synchronized (LOCK) {
                if (sOut != null) {
                    try { sOut.close(); } catch (Throwable ignored2) {}
                    sOut = null;
                }
                if (sOutAll != null) {
                    try { sOutAll.close(); } catch (Throwable ignored2) {}
                    sOutAll = null;
                }
            }
        } finally {
            IN_APPEND.set(Boolean.FALSE);
        }
    }
}
