package top.niunaijun.blackbox.utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Persistent per-package AppOps modes shared by the shell command and the
 * injected AppOps service proxy.
 */
public final class VirtualAppOpsStore {
    private static final String FILE_NAME = "virtual_appops.properties";

    private VirtualAppOpsStore() {}

    private static File file() {
        return new File(BEnvironment.getSystemDir(), FILE_NAME);
    }

    private static Properties load() {
        Properties props = new Properties();
        try (FileInputStream in = new FileInputStream(file())) {
            props.load(in);
        } catch (Throwable ignored) {
        }
        return props;
    }

    private static void save(Properties props) {
        try {
            File dir = BEnvironment.getSystemDir();
            if (!dir.exists()) dir.mkdirs();
            File target = file();
            File tmp = new File(target.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                props.store(out, "VirtualShizuku AppOps modes");
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    props.store(out, "VirtualShizuku AppOps modes");
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private interface Mutation<T> {
        T apply(Properties props);
    }

    private static synchronized <T> T mutate(Mutation<T> mutation) {
        File lockFile = new File(BEnvironment.getSystemDir(), FILE_NAME + ".lock");
        try {
            File parent = lockFile.getParentFile();
            if (parent != null) parent.mkdirs();
            try (RandomAccessFile raf = new RandomAccessFile(lockFile, "rw");
                 FileChannel channel = raf.getChannel();
                 FileLock ignored = channel.lock()) {
                Properties props = load();
                T result = mutation.apply(props);
                save(props);
                return result;
            }
        } catch (Throwable ignored) {
            Properties props = load();
            T result = mutation.apply(props);
            save(props);
            return result;
        }
    }

    private static String key(String packageName, int userId, String op) {
        return packageName + "|" + userId + "|" + op;
    }

    public static String normalizeOp(String op) {
        if (op == null) return null;
        String value = op.trim().toUpperCase(Locale.US);
        int colon = value.lastIndexOf(':');
        if (colon >= 0) value = value.substring(colon + 1);
        if (value.startsWith("OP_")) value = value.substring(3);
        return value.isEmpty() ? null : value;
    }

    /**
     * Canonicalize a CLI/AppOps mode. Returns null for an unknown mode.
     */
    public static String normalizeMode(String mode) {
        if (mode == null) return null;
        String value = mode.trim().toLowerCase(Locale.US);
        switch (value) {
            case "allow":
            case "allowed":
            case "0":
                return "allow";
            case "ignore":
            case "ignored":
            case "1":
                return "ignore";
            case "deny":
            case "denied":
            case "errored":
            case "2":
                return "deny";
            case "default":
            case "3":
                return "default";
            case "foreground":
            case "4":
                return "foreground";
            default:
                return null;
        }
    }

    public static boolean setMode(final String packageName, final String op,
                                  final String mode, final int userId) {
        final String normalizedOp = normalizeOp(op);
        final String normalizedMode = normalizeMode(mode);
        if (packageName == null || packageName.isEmpty()
                || normalizedOp == null || normalizedMode == null) {
            return false;
        }
        return mutate(props -> {
            props.setProperty(key(packageName, userId, normalizedOp), normalizedMode);
            return true;
        });
    }

    public static String getMode(String packageName, String op, int userId) {
        String normalizedOp = normalizeOp(op);
        if (packageName == null || normalizedOp == null) return null;
        synchronized (VirtualAppOpsStore.class) {
            return load().getProperty(key(packageName, userId, normalizedOp));
        }
    }

    public static Map<String, String> getOps(String packageName, int userId) {
        if (packageName == null) return Collections.emptyMap();
        String prefix = packageName + "|" + userId + "|";
        Map<String, String> out = new TreeMap<>();
        synchronized (VirtualAppOpsStore.class) {
            Properties props = load();
            for (String name : props.stringPropertyNames()) {
                if (name.startsWith(prefix)) {
                    out.put(name.substring(prefix.length()), props.getProperty(name));
                }
            }
        }
        return out;
    }

    public static boolean reset(String packageName, String op, int userId) {
        String normalizedOp = normalizeOp(op);
        if (packageName == null || normalizedOp == null) return false;
        return mutate(props -> {
            props.remove(key(packageName, userId, normalizedOp));
            return true;
        });
    }

    public static boolean resetAll(String packageName, int userId) {
        if (packageName == null) return false;
        final String prefix = packageName + "|" + userId + "|";
        return mutate(props -> {
            ArrayList<String> names = new ArrayList<>();
            for (String name : props.stringPropertyNames()) {
                if (name.startsWith(prefix)) names.add(name);
            }
            for (String name : names) props.remove(name);
            return true;
        });
    }

    public static boolean removePackage(String packageName, int userId) {
        return resetAll(packageName, userId);
    }
}
