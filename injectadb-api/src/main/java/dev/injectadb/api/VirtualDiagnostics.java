package dev.injectadb.api;

/**
 * Optional diagnostic sink shared by the pure-Java command layer and the
 * Android integration. The Android app installs a Logcat-backed sink; tests
 * and library consumers simply leave it unset.
 */
public final class VirtualDiagnostics {
    public interface Sink {
        void log(String message);
    }

    private static volatile Sink sSink;

    private VirtualDiagnostics() {}

    public static void setSink(Sink sink) {
        sSink = sink;
    }

    public static boolean enabled() {
        return sSink != null;
    }

    public static void log(String message) {
        Sink sink = sSink;
        if (sink == null || message == null) return;
        try {
            sink.log(message);
        } catch (Throwable ignored) {
        }
    }
}
