package dev.injectadb.virtualshizuku.service;

import dev.injectadb.virtualshizuku.VirtualDeviceState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Virtual device identity and connectivity state: properties, features and
 * the network/radio toggles exposed by svc, cmd connectivity and dumpsys.
 */
public final class VirtualDeviceService {
    private final VirtualDeviceState state;

    public VirtualDeviceService(VirtualDeviceState state) {
        this.state = state;
    }

    public Map<String, String> properties() {
        return state.properties();
    }

    public String property(String name, String fallback) {
        return state.getProperty(name, fallback);
    }

    public void setProperty(String name, String value) {
        state.setProperty(name, value);
    }

    public List<String> features() {
        return new ArrayList<>(state.features());
    }

    public boolean hasFeature(String name) {
        return state.hasFeature(name);
    }

    public boolean wifiEnabled() { return state.wifiEnabled(); }
    public void setWifiEnabled(boolean enabled) { state.setWifiEnabled(enabled); }
    public boolean dataEnabled() { return state.dataEnabled(); }
    public void setDataEnabled(boolean enabled) { state.setDataEnabled(enabled); }
    public boolean bluetoothEnabled() { return state.bluetoothEnabled(); }
    public void setBluetoothEnabled(boolean enabled) { state.setBluetoothEnabled(enabled); }
    public boolean nfcEnabled() { return state.nfcEnabled(); }
    public void setNfcEnabled(boolean enabled) { state.setNfcEnabled(enabled); }
    public boolean airplaneMode() { return state.airplaneMode(); }
    public void setAirplaneMode(boolean enabled) { state.setAirplaneMode(enabled); }
    public boolean lockscreenDisabled() { return state.lockscreenDisabled(); }
    public void setLockscreenDisabled(boolean disabled) { state.setLockscreenDisabled(disabled); }
}
