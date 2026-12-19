package top.niunaijun.blackbox.utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.Properties;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Persistent, cross-process freeze/hide state used by VirtualShizuku.
 *
 * <p>The shell runs in {@code :vshizuku}, the Bcore package manager runs in
 * {@code :black}, and virtual apps run in their own processes. A properties
 * file under the shared container system directory is therefore the only
 * state every process can observe. Reads only see complete snapshots because
 * writes go through a temporary file and an atomic rename.</p>
 */
public final class VirtualPackageStateStore {
    private static final String FILE_NAME = "virtual_package_state.properties";
    private static final String FROZEN = "frozen";
    private static final String HIDDEN = "hidden";

    private VirtualPackageStateStore() {}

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
                props.store(out, "VirtualShizuku package state");
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    props.store(out, "VirtualShizuku package state");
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
            // Keep the operation useful even if the lock file cannot be
            // created (for example on a read-only test filesystem).
            Properties props = load();
            T result = mutation.apply(props);
            save(props);
            return result;
        }
    }

    private static String key(String packageName, int userId, String state) {
        return packageName + "|" + userId + "|" + state;
    }

    private static boolean get(String packageName, int userId, String state) {
        if (packageName == null || packageName.isEmpty()) return false;
        synchronized (VirtualPackageStateStore.class) {
            return Boolean.parseBoolean(load().getProperty(key(packageName, userId, state), "false"));
        }
    }

    private static boolean set(final String packageName, final int userId,
                               final String state, final boolean value) {
        if (packageName == null || packageName.isEmpty()) return false;
        return mutate(props -> {
            String storageKey = key(packageName, userId, state);
            if (value) {
                props.setProperty(storageKey, "true");
            } else {
                props.remove(storageKey);
            }
            return true;
        });
    }

    public static boolean setFrozen(String packageName, int userId, boolean frozen) {
        return set(packageName, userId, FROZEN, frozen);
    }

    public static boolean isFrozen(String packageName, int userId) {
        return get(packageName, userId, FROZEN);
    }

    public static boolean setHidden(String packageName, int userId, boolean hidden) {
        return set(packageName, userId, HIDDEN, hidden);
    }

    public static boolean isHidden(String packageName, int userId) {
        return get(packageName, userId, HIDDEN);
    }

    /** Remove every state entry for a package after it was uninstalled. */
    public static boolean removePackage(final String packageName, final int userId) {
        if (packageName == null || packageName.isEmpty()) return false;
        return mutate(props -> {
            String prefix = packageName + "|" + userId + "|";
            java.util.ArrayList<String> keys = new java.util.ArrayList<>();
            for (String name : props.stringPropertyNames()) {
                if (name.startsWith(prefix)) keys.add(name);
            }
            for (String name : keys) props.remove(name);
            return true;
        });
    }
}
