package dev.injectadb.virtualshizuku.service;

import dev.injectadb.virtualshizuku.VirtualDeviceState;

/** Virtual display geometry with physical and optional override values. */
public final class VirtualDisplayService {
    private final VirtualDeviceState state;

    public VirtualDisplayService(VirtualDeviceState state) {
        this.state = state;
    }

    public String physicalSize() { return state.displaySize(); }
    public String overrideSize() { return state.overrideDisplaySize(); }
    public String effectiveSize() { return state.effectiveDisplaySize(); }
    public void setPhysicalSize(int width, int height) { state.setDisplaySize(width, height); }
    public void setOverrideSize(int width, int height) { state.setOverrideDisplaySize(width, height); }
    public void resetOverrideSize() { state.resetOverrideDisplaySize(); }
    public int physicalDensity() { return state.displayDensity(); }
    public Integer overrideDensity() { return state.overrideDisplayDensity(); }
    public int effectiveDensity() { return state.effectiveDisplayDensity(); }
    public void setPhysicalDensity(int density) { state.setDisplayDensity(density); }
    public void setOverrideDensity(int density) { state.setOverrideDisplayDensity(density); }
    public void resetOverrideDensity() { state.resetOverrideDisplayDensity(); }
}
