package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.VirtualDeviceState;

/**
 * One shared instance of every virtual system service. Command handlers and
 * future transactRemote/Binder proxies must use these instances so they
 * observe the same container and virtual state.
 */
public final class VirtualSystemServices {
    public final VirtualPackageService packages;
    public final VirtualActivityService activities;
    public final VirtualSettingsService settings;
    public final VirtualAppOpsService appOps;
    public final VirtualDisplayService display;
    public final VirtualPowerService power;
    public final VirtualDeviceService device;
    public final VirtualFileService files;
    public final VirtualClipboardService clipboard;

    public VirtualSystemServices(VirtualContainer container, VirtualDeviceState state) {
        this.packages = new VirtualPackageService(container, state);
        this.activities = new VirtualActivityService(container);
        this.settings = new VirtualSettingsService(state);
        this.appOps = new VirtualAppOpsService(container);
        this.display = new VirtualDisplayService(state);
        this.power = new VirtualPowerService(state);
        this.device = new VirtualDeviceService(state);
        this.files = new VirtualFileService(container);
        this.clipboard = new VirtualClipboardService(container);
    }
}
