package dev.injectadb.virtualshizuku;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Shared virtual device state used by shell commands. Keeping state in one
 * object lets pm/am/settings/appops/dumpsys/wm and future Binder proxies all
 * observe the same values.
 *
 * <p>When constructed with a file, every command transaction locks the file
 * cross-process, reloads the latest snapshot and persists mutations. This
 * lets the dedicated :vshizuku UserService host and the virtual app process
 * share settings/properties/display overrides instead of keeping separate
 * in-memory copies.</p>
 */
public final class VirtualDeviceState {
    /** File name under the container system dir shared by all VShizuku processes. */
    public static final String STATE_FILE_NAME = "vshizuku-device-state.properties";
    private static final ConcurrentHashMap<String, ReentrantLock> JVM_LOCKS =
            new ConcurrentHashMap<>();
    private final Map<String, String> properties = new LinkedHashMap<>();
    private final Map<String, String> settings = new LinkedHashMap<>();
    private final Map<String, String> deviceConfig = new LinkedHashMap<>();
    private final Set<String> features = new LinkedHashSet<>();
    private final File file;
    private RandomAccessFile lockFile;
    private FileChannel lockChannel;
    private FileLock fileLock;
    private ReentrantLock jvmLock;
    private boolean inTransaction;
    private boolean dirty;
    private int batteryLevel = 50;
    private String displaySize = "1080x2400";
    private String overrideDisplaySize;
    private int displayDensity = 420;
    private Integer overrideDisplayDensity;
    private int userRotation = 0;
    private boolean rotationFrozen;
    private boolean lockscreenDisabled;
    private boolean wifiEnabled = true;
    private boolean dataEnabled = true;
    private boolean bluetoothEnabled;
    private boolean nfcEnabled;
    private boolean airplaneMode;
    private boolean screenOn = true;
    private boolean stayOn;

    public VirtualDeviceState() {
        this.file = null;
    }

    public VirtualDeviceState(File file) {
        this.file = file;
    }

    public File file() {
        return file;
    }

    /** Start a command transaction: cross-process lock + reload latest state. */
    public synchronized void beginTransaction() {
        if (file == null || inTransaction) return;
        acquireLock();
        loadLocked();
        inTransaction = true;
        dirty = false;
    }

    /** Persist changes made during the transaction and release the lock. */
    public synchronized void endTransaction() {
        if (file == null || !inTransaction) return;
        try {
            if (dirty) saveLocked();
        } finally {
            releaseLock();
            inTransaction = false;
            dirty = false;
        }
    }

    /**
     * Reload the latest cross-process snapshot without holding the lock while
     * a command executes. Mutations still persist under the lock per setter.
     */
    public synchronized void reload() {
        if (file == null || inTransaction) return;
        acquireLock();
        try {
            loadLocked();
        } finally {
            releaseLock();
        }
    }

    private void mutate(Runnable mutation) {
        if (file == null) {
            mutation.run();
            return;
        }
        synchronized (this) {
            if (inTransaction) {
                mutation.run();
                dirty = true;
                return;
            }
            acquireLock();
            try {
                loadLocked();
                inTransaction = true;
                dirty = false;
                mutation.run();
                dirty = true;
                saveLocked();
            } finally {
                releaseLock();
                inTransaction = false;
                dirty = false;
            }
        }
    }

    private void acquireLock() {
        if (file == null) return;
        jvmLock = JVM_LOCKS.computeIfAbsent(file.getAbsolutePath(),
                key -> new ReentrantLock());
        jvmLock.lock();
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            File lockPath = new File(file.getPath() + ".lock");
            lockFile = new RandomAccessFile(lockPath, "rw");
            lockChannel = lockFile.getChannel();
            fileLock = lockChannel.lock();
        } catch (Throwable t) {
            closeLockQuietly();
        }
    }

    private void releaseLock() {
        try {
            if (fileLock != null) fileLock.release();
        } catch (Throwable ignored) {
        }
        fileLock = null;
        closeLockQuietly();
        if (jvmLock != null) {
            jvmLock.unlock();
            jvmLock = null;
        }
    }

    private void closeLockQuietly() {
        try {
            if (lockChannel != null) lockChannel.close();
        } catch (Throwable ignored) {
        }
        lockChannel = null;
        try {
            if (lockFile != null) lockFile.close();
        } catch (Throwable ignored) {
        }
        lockFile = null;
    }

    private void loadLocked() {
        if (file == null || !file.isFile()) return;
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            p.load(in);
        } catch (Throwable t) {
            return;
        }
        properties.clear();
        settings.clear();
        deviceConfig.clear();
        features.clear();
        for (String name : p.stringPropertyNames()) {
            String value = p.getProperty(name, "");
            if (name.startsWith("prop.")) {
                properties.put(name.substring(5), value);
            } else if (name.startsWith("setting.")) {
                settings.put(name.substring(8), value);
            } else if (name.startsWith("config.")) {
                deviceConfig.put(name.substring(7), value);
            } else if (name.startsWith("feature.")) {
                features.add(name.substring(8));
            } else if ("batteryLevel".equals(name)) {
                batteryLevel = clampInt(intValue(value, batteryLevel), 0, 100);
            } else if ("displaySize".equals(name)) {
                if (!value.isEmpty()) displaySize = value;
            } else if ("overrideDisplaySize".equals(name)) {
                overrideDisplaySize = value.isEmpty() ? null : value;
            } else if ("displayDensity".equals(name)) {
                int v = intValue(value, displayDensity);
                if (v > 0) displayDensity = v;
            } else if ("overrideDisplayDensity".equals(name)) {
                if (value.isEmpty()) {
                    overrideDisplayDensity = null;
                } else {
                    int v = intValue(value, -1);
                    if (v > 0) overrideDisplayDensity = v;
                }
            } else if ("userRotation".equals(name)) {
                userRotation = clampInt(intValue(value, userRotation), 0, 3);
            } else if ("rotationFrozen".equals(name)) {
                rotationFrozen = Boolean.parseBoolean(value);
            } else if ("lockscreenDisabled".equals(name)) {
                lockscreenDisabled = Boolean.parseBoolean(value);
            } else if ("wifiEnabled".equals(name)) {
                wifiEnabled = Boolean.parseBoolean(value);
            } else if ("dataEnabled".equals(name)) {
                dataEnabled = Boolean.parseBoolean(value);
            } else if ("bluetoothEnabled".equals(name)) {
                bluetoothEnabled = Boolean.parseBoolean(value);
            } else if ("nfcEnabled".equals(name)) {
                nfcEnabled = Boolean.parseBoolean(value);
            } else if ("airplaneMode".equals(name)) {
                airplaneMode = Boolean.parseBoolean(value);
            } else if ("screenOn".equals(name)) {
                screenOn = Boolean.parseBoolean(value);
            } else if ("stayOn".equals(name)) {
                stayOn = Boolean.parseBoolean(value);
            }
        }
    }

    private void saveLocked() {
        if (file == null) return;
        Properties p = new Properties();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            p.setProperty("prop." + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, String> entry : settings.entrySet()) {
            p.setProperty("setting." + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, String> entry : deviceConfig.entrySet()) {
            p.setProperty("config." + entry.getKey(), entry.getValue());
        }
        for (String feature : features) p.setProperty("feature." + feature, "true");
        p.setProperty("batteryLevel", String.valueOf(batteryLevel));
        p.setProperty("displaySize", displaySize);
        p.setProperty("overrideDisplaySize",
                overrideDisplaySize != null ? overrideDisplaySize : "");
        p.setProperty("displayDensity", String.valueOf(displayDensity));
        p.setProperty("overrideDisplayDensity",
                overrideDisplayDensity != null ? String.valueOf(overrideDisplayDensity) : "");
        p.setProperty("userRotation", String.valueOf(userRotation));
        p.setProperty("rotationFrozen", String.valueOf(rotationFrozen));
        p.setProperty("lockscreenDisabled", String.valueOf(lockscreenDisabled));
        p.setProperty("wifiEnabled", String.valueOf(wifiEnabled));
        p.setProperty("dataEnabled", String.valueOf(dataEnabled));
        p.setProperty("bluetoothEnabled", String.valueOf(bluetoothEnabled));
        p.setProperty("nfcEnabled", String.valueOf(nfcEnabled));
        p.setProperty("airplaneMode", String.valueOf(airplaneMode));
        p.setProperty("screenOn", String.valueOf(screenOn));
        p.setProperty("stayOn", String.valueOf(stayOn));
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(file.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            p.store(out, "VirtualShizuku device state");
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Throwable ignored) {}
            return;
        }
        if (!tmp.renameTo(file)) {
            try {
                try (InputStream in = new FileInputStream(tmp);
                     OutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            } catch (Throwable ignored) {
            }
            try { tmp.delete(); } catch (Throwable ignored) {}
        }
    }

    private static int intValue(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int clampInt(int value, int min, int max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }

    public void setProperty(final String name, final String value) {
        if (name == null || value == null) return;
        mutate(() -> properties.put(name, value));
    }

    public String getProperty(String name, String fallback) {
        String value = properties.get(name);
        return value != null ? value : fallback;
    }

    public Map<String, String> properties() {
        return properties;
    }

    public void setBatteryLevel(final int level) {
        final int clamped = clampInt(level, 0, 100);
        mutate(() -> batteryLevel = clamped);
    }

    public int batteryLevel() {
        return batteryLevel;
    }

    public void setDisplaySize(final int width, final int height) {
        if (width <= 0 || height <= 0) return;
        mutate(() -> displaySize = width + "x" + height);
    }

    public String displaySize() {
        return displaySize;
    }

    public void setOverrideDisplaySize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        final String value = width + "x" + height;
        mutate(() -> overrideDisplaySize = value);
    }

    public void resetOverrideDisplaySize() {
        mutate(() -> overrideDisplaySize = null);
    }

    public String overrideDisplaySize() {
        return overrideDisplaySize;
    }

    public String effectiveDisplaySize() {
        return overrideDisplaySize != null ? overrideDisplaySize : displaySize;
    }

    public void setDisplayDensity(final int density) {
        if (density <= 0) return;
        mutate(() -> displayDensity = density);
    }

    public int displayDensity() {
        return displayDensity;
    }

    public void setOverrideDisplayDensity(int density) {
        if (density <= 0) return;
        mutate(() -> overrideDisplayDensity = density);
    }

    public void resetOverrideDisplayDensity() {
        mutate(() -> overrideDisplayDensity = null);
    }

    public Integer overrideDisplayDensity() {
        return overrideDisplayDensity;
    }

    public int effectiveDisplayDensity() {
        return overrideDisplayDensity != null ? overrideDisplayDensity : displayDensity;
    }

    public int userRotation() {
        return userRotation;
    }

    public void setUserRotation(final int rotation) {
        if (rotation < 0 || rotation > 3) return;
        mutate(() -> userRotation = rotation);
    }

    public boolean rotationFrozen() {
        return rotationFrozen;
    }

    public void setRotationFrozen(final boolean frozen) {
        mutate(() -> rotationFrozen = frozen);
    }

    public void setFeatures(final List<String> names) {
        mutate(() -> {
            features.clear();
            if (names == null) return;
            for (String name : names) {
                if (name != null && !name.isEmpty()) features.add(name);
            }
        });
    }

    public boolean hasFeature(String name) {
        return name != null && features.contains(name);
    }

    public Set<String> features() {
        return features;
    }

    public boolean wifiEnabled() { return wifiEnabled; }
    public void setWifiEnabled(final boolean enabled) { mutate(() -> wifiEnabled = enabled); }
    public boolean dataEnabled() { return dataEnabled; }
    public void setDataEnabled(final boolean enabled) { mutate(() -> dataEnabled = enabled); }
    public boolean bluetoothEnabled() { return bluetoothEnabled; }
    public void setBluetoothEnabled(final boolean enabled) { mutate(() -> bluetoothEnabled = enabled); }
    public boolean nfcEnabled() { return nfcEnabled; }
    public void setNfcEnabled(final boolean enabled) { mutate(() -> nfcEnabled = enabled); }
    public boolean airplaneMode() { return airplaneMode; }
    public void setAirplaneMode(final boolean enabled) { mutate(() -> airplaneMode = enabled); }
    public boolean screenOn() { return screenOn; }
    public void setScreenOn(final boolean on) { mutate(() -> screenOn = on); }
    public boolean stayOn() { return stayOn; }
    public void setStayOn(final boolean on) { mutate(() -> stayOn = on); }

    private static String settingKey(int userId, String namespace, String key) {
        if (userId <= 0) return namespace + "/" + key;
        return "@" + userId + "/" + namespace + "/" + key;
    }

    public void putSetting(final int userId, final String namespace, final String key,
                           final String value) {
        if (namespace == null || key == null || value == null) return;
        final String storageKey = settingKey(userId, namespace, key);
        mutate(() -> settings.put(storageKey, value));
    }

    public void putSetting(final String namespace, final String key, final String value) {
        putSetting(0, namespace, key, value);
    }

    public String getSetting(String namespace, String key, String fallback) {
        return getSetting(0, namespace, key, fallback);
    }

    public String getSetting(int userId, String namespace, String key, String fallback) {
        String value = settings.get(settingKey(userId, namespace, key));
        return value != null ? value : fallback;
    }

    public void removeSetting(final int userId, final String namespace, final String key) {
        final String storageKey = settingKey(userId, namespace, key);
        mutate(() -> settings.remove(storageKey));
    }

    public void removeSetting(final String namespace, final String key) {
        removeSetting(0, namespace, key);
    }

    public Map<String, String> settings() {
        return settings;
    }

    public void putDeviceConfig(final String namespace, final String key, final String value) {
        if (namespace == null || key == null || value == null) return;
        mutate(() -> deviceConfig.put(namespace + "/" + key, value));
    }

    public String getDeviceConfig(String namespace, String key, String fallback) {
        String value = deviceConfig.get(namespace + "/" + key);
        return value != null ? value : fallback;
    }

    public void removeDeviceConfig(final String namespace, final String key) {
        mutate(() -> deviceConfig.remove(namespace + "/" + key));
    }

    public Map<String, String> deviceConfig() {
        return deviceConfig;
    }

    public boolean lockscreenDisabled() {
        return lockscreenDisabled;
    }

    public void setLockscreenDisabled(final boolean disabled) {
        mutate(() -> lockscreenDisabled = disabled);
    }
}
