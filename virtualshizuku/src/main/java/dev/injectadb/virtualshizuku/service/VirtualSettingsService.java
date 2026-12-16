package dev.injectadb.virtualshizuku.service;

import dev.injectadb.virtualshizuku.VirtualDeviceState;

import java.util.LinkedHashMap;
import java.util.Map;

/** Virtual settings/device_config store shared by settings, content and dumpsys. */
public final class VirtualSettingsService {
    private final VirtualDeviceState state;

    public VirtualSettingsService(VirtualDeviceState state) {
        this.state = state;
    }

    public String get(String namespace, String key, String fallback) {
        return state.getSetting(namespace, key, fallback);
    }

    public void put(String namespace, String key, String value) {
        state.putSetting(namespace, key, value);
    }

    public void delete(String namespace, String key) {
        state.removeSetting(namespace, key);
    }

    public void deleteNamespace(String namespace) {
        String prefix = namespace + "/";
        java.util.Iterator<String> it = state.settings().keySet().iterator();
        while (it.hasNext()) if (it.next().startsWith(prefix)) it.remove();
    }

    public Map<String, String> list(String namespace) {
        Map<String, String> result = new LinkedHashMap<>();
        String prefix = namespace + "/";
        for (Map.Entry<String, String> entry : state.settings().entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                result.put(entry.getKey().substring(prefix.length()), entry.getValue());
            }
        }
        return result;
    }

    public Map<String, String> all() {
        return new LinkedHashMap<>(state.settings());
    }

    public String getDeviceConfig(String namespace, String key, String fallback) {
        return state.getDeviceConfig(namespace, key, fallback);
    }

    public void putDeviceConfig(String namespace, String key, String value) {
        state.putDeviceConfig(namespace, key, value);
    }

    public void deleteDeviceConfig(String namespace, String key) {
        state.removeDeviceConfig(namespace, key);
    }

    public void clearDeviceConfig(String namespace) {
        String prefix = namespace + "/";
        java.util.Iterator<String> it = state.deviceConfig().keySet().iterator();
        while (it.hasNext()) if (it.next().startsWith(prefix)) it.remove();
    }

    public Map<String, String> listDeviceConfig(String namespace) {
        Map<String, String> result = new LinkedHashMap<>();
        String prefix = namespace + "/";
        for (Map.Entry<String, String> entry : state.deviceConfig().entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                result.put(entry.getKey().substring(prefix.length()), entry.getValue());
            }
        }
        return result;
    }
}
