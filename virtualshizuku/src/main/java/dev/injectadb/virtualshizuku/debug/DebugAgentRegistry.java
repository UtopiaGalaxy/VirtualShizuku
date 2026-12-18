package dev.injectadb.virtualshizuku.debug;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java registry record shared by the per-virtual-process debug agent and
 * the {@code :vshizuku} bridge.
 *
 * <p>Every virtual app process writes its own entry to
 * {@code vshizuku-debug/agents/<pid>.agent}. Keeping one record per process
 * (instead of a single overwritten "foreground" file) lets the bridge address
 * a specific target package while still preferring the most recently active
 * process when no target is specified.</p>
 */
public final class DebugAgentRegistry {
    private DebugAgentRegistry() {}

    public static final class Entry {
        public final String packageName;
        public final int pid;
        public final String socketName;
        public final boolean active;
        public final long updatedAt;

        public Entry(String packageName, int pid, String socketName,
                     boolean active, long updatedAt) {
            this.packageName = packageName;
            this.pid = pid;
            this.socketName = socketName;
            this.active = active;
            this.updatedAt = updatedAt;
        }
    }

    public static String format(Entry entry) {
        return entry.packageName + " " + entry.pid + " " + entry.socketName
                + " " + (entry.active ? "1" : "0") + " " + entry.updatedAt;
    }

    public static Entry parse(String line) {
        if (line == null) return null;
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 5) return null;
        try {
            int pid = Integer.parseInt(parts[1]);
            if (pid <= 0) return null;
            boolean active = "1".equals(parts[3]) || "true".equalsIgnoreCase(parts[3]);
            long updatedAt = Long.parseLong(parts[4]);
            return new Entry(parts[0], pid, parts[2], active, updatedAt);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Whether the virtual process that owns an entry still exists. Virtual
     * app processes run under the host app's uid, so /proc/&lt;pid&gt; is
     * visible from the bridge/daemon. Stale entries left behind by killed
     * processes must not be treated as the current foreground app.
     */
    public static boolean isProcessAlive(int pid) {
        if (pid <= 0) return false;
        try {
            if (!new File("/proc").isDirectory()) return true;
            return new File("/proc/" + pid).exists();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Select the agent to address.
     *
     * <p>With a target package only entries of that package are considered;
     * without one every registered agent is considered. Among candidates an
     * active (resumed) process wins, then the most recently updated one.</p>
     */
    public static Entry select(List<Entry> entries, String targetPackage) {
        if (entries == null || entries.isEmpty()) return null;
        boolean hasTarget = targetPackage != null && !targetPackage.isEmpty();
        List<Entry> candidates = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry == null) continue;
            if (!hasTarget || targetPackage.equals(entry.packageName)) {
                candidates.add(entry);
            }
        }
        if (candidates.isEmpty()) return null;

        Entry bestActive = null;
        Entry bestAny = null;
        for (Entry entry : candidates) {
            if (bestAny == null || entry.updatedAt > bestAny.updatedAt) {
                bestAny = entry;
            }
            if (entry.active
                    && (bestActive == null || entry.updatedAt > bestActive.updatedAt)) {
                bestActive = entry;
            }
        }
        return bestActive != null ? bestActive : bestAny;
    }
}
