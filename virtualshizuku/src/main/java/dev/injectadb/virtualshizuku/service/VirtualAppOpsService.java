package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;

import java.util.Locale;

/** Container-backed AppOps queries and updates. */
public final class VirtualAppOpsService {
    private final VirtualContainer container;

    public VirtualAppOpsService(VirtualContainer container) {
        this.container = container;
    }

    /** Canonical CLI mode, or null when the value is not an AppOps mode. */
    public static String normalizeMode(String mode) {
        if (mode == null) return null;
        switch (mode.trim().toLowerCase(Locale.US)) {
            case "allow":
            case "allowed":
            case "0":
                return "allow";
            case "ignore":
            case "ignored":
            case "1":
                return "ignore";
            case "deny":
            case "denied":
            case "errored":
            case "2":
                return "deny";
            case "default":
            case "3":
                return "default";
            case "foreground":
            case "4":
                return "foreground";
            default:
                return null;
        }
    }

    public static String normalizeOp(String op) {
        if (op == null) return null;
        String value = op.trim().toUpperCase(Locale.US);
        int colon = value.lastIndexOf(':');
        if (colon >= 0) value = value.substring(colon + 1);
        if (value.startsWith("OP_")) value = value.substring(3);
        return value.isEmpty() ? null : value;
    }

    /** Raw get output, or null when the package/container is unavailable. */
    public String get(String requestingPackage, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) return null;
        // The container owns availability. Host/system packages such as
        // com.android.shell are outside the virtual package list but AppOps
        // queries for them must still succeed and report no virtual
        // overrides instead of looking like an unknown virtual package.
        return container.getAppOps(requestingPackage, targetPackage);
    }

    /** Get one op's mode line, or null when that op has no stored override. */
    public String get(String requestingPackage, String targetPackage, String op) {
        String all = get(requestingPackage, targetPackage);
        if (all == null) return null;
        String wanted = normalizeOp(op);
        if (wanted == null) return all;
        for (String line : all.split("\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            if (normalizeOp(trimmed.substring(0, colon)).equals(wanted)) {
                return trimmed + "\n";
            }
        }
        return "";
    }

    public boolean set(String requestingPackage, String targetPackage, String op, String mode) {
        String normalizedOp = normalizeOp(op);
        String normalizedMode = normalizeMode(mode);
        if (targetPackage == null || targetPackage.isEmpty()
                || normalizedOp == null || normalizedMode == null
                || !container.isPackageInstalled(requestingPackage, targetPackage)) {
            return false;
        }
        return container.setAppOp(requestingPackage, targetPackage,
                normalizedOp, normalizedMode);
    }

    public boolean reset(String requestingPackage, String targetPackage, String op) {
        if (targetPackage == null || targetPackage.isEmpty()
                || !container.isPackageInstalled(requestingPackage, targetPackage)) {
            return false;
        }
        String normalizedOp = op == null ? null : normalizeOp(op);
        if (op != null && normalizedOp == null) return false;
        return container.resetAppOp(requestingPackage, targetPackage, normalizedOp);
    }
}
