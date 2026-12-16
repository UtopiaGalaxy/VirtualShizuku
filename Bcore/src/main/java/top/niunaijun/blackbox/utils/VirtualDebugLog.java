package top.niunaijun.blackbox.utils;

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
            if (sOut != null && (sPackage == null || !sPackage.equals(packageName))) {
                try { sOut.close(); } catch (Throwable ignored) {}
                sOut = null;
            }
            sPackage = packageName;
            sDir = dir;
        }
    }

    public static String packageName() {
        return sPackage;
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
                char level = "VDIWEF".charAt(Math.max(0, Math.min(5, priority)));
                long now = System.currentTimeMillis();
                int pid = android.os.Process.myPid();
                int tid = android.os.Process.myTid();
                String line = FORMAT.get().format(new Date(now)) + " " + pid + " " + tid
                        + " " + level + "/" + (tag != null ? tag : "")
                        + ": " + (msg != null ? msg : "") + "\n";
                sOut.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
            synchronized (LOCK) {
                if (sOut != null) {
                    try { sOut.close(); } catch (Throwable ignored2) {}
                    sOut = null;
                }
            }
        } finally {
            IN_APPEND.set(Boolean.FALSE);
        }
    }
}
