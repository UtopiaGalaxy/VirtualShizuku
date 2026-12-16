package dev.injectadb.virtualshizuku.service;

import dev.injectadb.virtualshizuku.VirtualDeviceState;

/** Virtual power/battery/screen state. */
public final class VirtualPowerService {
    private final VirtualDeviceState state;

    public VirtualPowerService(VirtualDeviceState state) {
        this.state = state;
    }

    public int batteryLevel() { return state.batteryLevel(); }
    public void setBatteryLevel(int level) { state.setBatteryLevel(level); }
    public boolean screenOn() { return state.screenOn(); }
    public void setScreenOn(boolean on) { state.setScreenOn(on); }
    public boolean stayOn() { return state.stayOn(); }
    public void setStayOn(boolean on) { state.setStayOn(on); }
}
