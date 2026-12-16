package dev.injectadb.virtualshizuku;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared virtual device state used by shell commands. Keeping state in one
 * object lets pm/am/settings/appops/dumpsys/wm and future Binder proxies all
 * observe the same values.
 */
public final class VirtualDeviceState {
    private final Map<String, String> properties = new LinkedHashMap<>();
    private final Map<String, String> settings = new LinkedHashMap<>();
    private final Map<String, String> deviceConfig = new LinkedHashMap<>();
    private int batteryLevel = 50;
    private String displaySize = "1080x2400";
    private int displayDensity = 420;
    private boolean lockscreenDisabled;

    public void setProperty(String name, String value) {
        if (name != null && value != null) properties.put(name, value);
    }

    public String getProperty(String name, String fallback) {
        String value = properties.get(name);
        return value != null ? value : fallback;
    }

    public Map<String, String> properties() {
        return properties;
    }

    public void setBatteryLevel(int level) {
        if (level < 0) level = 0;
        if (level > 100) level = 100;
        batteryLevel = level;
    }

    public int batteryLevel() {
        return batteryLevel;
    }

    public void setDisplaySize(int width, int height) {
        if (width > 0 && height > 0) displaySize = width + "x" + height;
    }

    public String displaySize() {
        return displaySize;
    }

    public void setDisplayDensity(int density) {
        if (density > 0) displayDensity = density;
    }

    public int displayDensity() {
        return displayDensity;
    }

    public void putSetting(String namespace, String key, String value) {
        if (namespace != null && key != null && value != null) {
            settings.put(namespace + "/" + key, value);
        }
    }

    public String getSetting(String namespace, String key, String fallback) {
        String value = settings.get(namespace + "/" + key);
        return value != null ? value : fallback;
    }

    public void removeSetting(String namespace, String key) {
        settings.remove(namespace + "/" + key);
    }

    public Map<String, String> settings() {
        return settings;
    }

    public void putDeviceConfig(String namespace, String key, String value) {
        if (namespace != null && key != null && value != null) {
            deviceConfig.put(namespace + "/" + key, value);
        }
    }

    public String getDeviceConfig(String namespace, String key, String fallback) {
        String value = deviceConfig.get(namespace + "/" + key);
        return value != null ? value : fallback;
    }

    public void removeDeviceConfig(String namespace, String key) {
        deviceConfig.remove(namespace + "/" + key);
    }

    public Map<String, String> deviceConfig() {
        return deviceConfig;
    }

    public boolean lockscreenDisabled() {
        return lockscreenDisabled;
    }

    public void setLockscreenDisabled(boolean disabled) {
        lockscreenDisabled = disabled;
    }
}
