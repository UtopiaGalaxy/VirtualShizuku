package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;

/** Container-backed activity/process operations shared by am and cmd activity. */
public final class VirtualActivityService {
    public static final int CURRENT_USER_ID = 0;
    private final VirtualContainer container;

    public VirtualActivityService(VirtualContainer container) {
        this.container = container;
    }

    public int currentUserId() {
        return CURRENT_USER_ID;
    }

    public boolean start(String requestingPackage, String targetPackage, String activityClass) {
        return start(requestingPackage, targetPackage, activityClass,
                java.util.Collections.emptyMap());
    }

    public boolean start(String requestingPackage, String targetPackage, String activityClass,
                         java.util.Map<String, String> extras) {
        return container.startActivity(requestingPackage, targetPackage, activityClass, extras);
    }

    public boolean forceStop(String requestingPackage, String targetPackage) {
        return container.forceStop(requestingPackage, targetPackage);
    }

    public boolean startService(String requestingPackage, String targetPackage,
                                String serviceClass) {
        return container.startService(requestingPackage, targetPackage, serviceClass);
    }

    public boolean broadcast(String requestingPackage, String action) {
        return container.sendBroadcast(requestingPackage, action);
    }

    public String topPackage() {
        return container.topPackage();
    }

    public int foregroundPid() {
        return container.foregroundPid();
    }

    public VirtualContainer.ForegroundInfo foregroundInfo() {
        return container.foregroundInfo();
    }

    public java.util.List<String> runningProcesses() {
        return container.runningProcesses();
    }

    public java.util.List<String> runningServices() {
        return container.runningServices();
    }
}
