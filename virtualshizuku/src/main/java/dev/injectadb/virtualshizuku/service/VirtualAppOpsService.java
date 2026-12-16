package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;

/** Container-backed AppOps queries and updates. */
public final class VirtualAppOpsService {
    private final VirtualContainer container;

    public VirtualAppOpsService(VirtualContainer container) {
        this.container = container;
    }

    public String get(String requestingPackage, String targetPackage) {
        String ops = container.getAppOps(requestingPackage, targetPackage);
        return ops != null ? ops : "No operations.\n";
    }

    public boolean set(String requestingPackage, String targetPackage, String op, String mode) {
        return container.setAppOp(requestingPackage, targetPackage, op, mode);
    }
}
