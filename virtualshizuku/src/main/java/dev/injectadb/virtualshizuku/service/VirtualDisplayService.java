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

    public int rotation() { return state.userRotation(); }

    /** Set the user rotation (0..3); invalid values are ignored. */
    public void setRotation(int rotation) { state.setUserRotation(rotation); }

    /**
     * Freeze the display to {@code rotation} (0..3), or to the current user
     * rotation when {@code rotation == -1}.
     */
    public void freezeRotation(int rotation) {
        if (rotation != -1) {
            if (rotation < 0 || rotation > 3) {
                throw new IllegalArgumentException("Invalid rotation: " + rotation);
            }
            state.setUserRotation(rotation);
        }
        state.setRotationFrozen(true);
    }

    public void thawRotation() { state.setRotationFrozen(false); }

    public boolean isRotationFrozen() { return state.rotationFrozen(); }
}
