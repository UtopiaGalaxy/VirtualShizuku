package dev.injectadb.virtualshizuku;

import dev.injectadb.virtualshizuku.debug.DebugAgentRegistry;

import java.util.Arrays;
import java.util.List;

/** Pure-Java coverage for multi-process agent registry selection. */
public final class DebugAgentRegistryTest {
    private static int failures;

    public static void main(String[] args) {
        DebugAgentRegistry.Entry oldActive = new DebugAgentRegistry.Entry(
                "com.a", 100, "sock-a-100", true, 1000L);
        DebugAgentRegistry.Entry newInactive = new DebugAgentRegistry.Entry(
                "com.a", 101, "sock-a-101", false, 2000L);
        DebugAgentRegistry.Entry otherActive = new DebugAgentRegistry.Entry(
                "com.b", 200, "sock-b-200", true, 3000L);
        List<DebugAgentRegistry.Entry> entries =
                Arrays.asList(oldActive, newInactive, otherActive);

        String line = DebugAgentRegistry.format(otherActive);
        DebugAgentRegistry.Entry parsed = DebugAgentRegistry.parse(line);
        check("registry parse roundtrip", parsed != null
                && "com.b".equals(parsed.packageName)
                && parsed.pid == 200
                && "sock-b-200".equals(parsed.socketName)
                && parsed.active
                && parsed.updatedAt == 3000L);
        check("registry parse rejects malformed", DebugAgentRegistry.parse("bad line") == null
                && DebugAgentRegistry.parse("") == null);

        check("target prefers its own active agent",
                DebugAgentRegistry.select(entries, "com.a") == oldActive);
        check("target falls back to its latest inactive agent",
                DebugAgentRegistry.select(Arrays.asList(newInactive, otherActive), "com.a")
                        == newInactive);
        check("missing target returns null",
                DebugAgentRegistry.select(entries, "com.missing") == null);
        check("no target prefers active latest",
                DebugAgentRegistry.select(entries, null) == otherActive);
        DebugAgentRegistry.Entry olderInactive = new DebugAgentRegistry.Entry(
                "com.a", 102, "sock-a-102", false, 500L);
        check("no target falls back to latest",
                DebugAgentRegistry.select(Arrays.asList(olderInactive, newInactive), "")
                        == newInactive);
        check("live process accepted",
                DebugAgentRegistry.isProcessAlive((int) ProcessHandle.current().pid()));
        check("dead pid rejected",
                !DebugAgentRegistry.isProcessAlive(Integer.MAX_VALUE));

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("DEBUG AGENT REGISTRY ALL PASS");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }
}
