package top.niunaijun.blackboxa.virtualshizuku.debug;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Base64;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.agent.AgentCapabilities;
import dev.injectadb.virtualshizuku.debug.DebugAgentRegistry;
import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * :vshizuku-side bridge to injected debug agents.
 *
 * <p>Every virtual app process registers itself in
 * {@code vshizuku-debug/agents/<pid>.agent}. A command without a target
 * prefers the most recently resumed agent; {@code --target <package>}
 * selects an agent belonging to that package even when a different app is
 * currently in the foreground. A socket connect failure removes the stale
 * record and retries the next candidate, so dead processes do not keep
 * blocking automation.</p>
 */
public final class RemoteDebugDeviceBridge implements AgentCapabilities.DeviceBridge {
    private static final String DIR_NAME = "vshizuku-debug";
    private static final String AGENTS_DIR = "agents";
    private static final String AGENT_SUFFIX = ".agent";

    private static final class Size {
        final int w, h;
        Size(int w, int h) { this.w = w; this.h = h; }
    }

    private volatile Size cachedSize;
    private volatile long cachedSizeAt;

    private static File agentsDir() {
        return new File(new File(BEnvironment.getSystemDir(), DIR_NAME), AGENTS_DIR);
    }

    private static List<DebugAgentRegistry.Entry> scanEntries() {
        List<DebugAgentRegistry.Entry> entries = new ArrayList<>();
        File dir = agentsDir();
        File[] files = dir.listFiles();
        if (files == null) return entries;
        for (File file : files) {
            if (!file.isFile() || !file.getName().endsWith(AGENT_SUFFIX)) continue;
            try {
                byte[] buf = new byte[512];
                int n;
                try (FileInputStream in = new FileInputStream(file)) {
                    n = in.read(buf);
                }
                if (n <= 0) {
                    file.delete();
                    continue;
                }
                String line = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                DebugAgentRegistry.Entry entry = DebugAgentRegistry.parse(line);
                if (entry == null) {
                    VirtualDiagnostics.log("bridge parse failed file=" + file.getName()
                            + " content=" + line);
                    file.delete();
                    continue;
                }
                if (!DebugAgentRegistry.isProcessAlive(entry.pid)) {
                    VirtualDiagnostics.log("bridge drop dead agent pkg=" + entry.packageName
                            + " pid=" + entry.pid);
                    file.delete();
                    continue;
                }
                entries.add(entry);
            } catch (Throwable t) {
                VirtualDiagnostics.log("bridge scan failed file=" + file.getName()
                        + " error=" + t);
            }
        }
        VirtualDiagnostics.log("bridge scanned agents count=" + entries.size()
                + " dir=" + dir.getAbsolutePath());
        return entries;
    }

    private static void removeEntry(DebugAgentRegistry.Entry entry) {
        try {
            File file = new File(agentsDir(), entry.pid + AGENT_SUFFIX);
            if (file.exists() && !file.delete()) {
                VirtualDiagnostics.log("bridge stale agent delete failed pid=" + entry.pid);
            }
        } catch (Throwable t) {
            VirtualDiagnostics.log("bridge stale agent delete error pid=" + entry.pid
                    + " error=" + t);
        }
    }

    private byte[] send(String command, String targetPackage) {
        List<DebugAgentRegistry.Entry> entries = scanEntries();
        while (true) {
            DebugAgentRegistry.Entry agent =
                    DebugAgentRegistry.select(entries, targetPackage);
            if (agent == null) {
                VirtualDiagnostics.log("bridge send no agent cmd=" + command
                        + " target=" + targetPackage + " candidates=" + entries.size());
                return null;
            }
            VirtualDiagnostics.log("bridge send cmdsize=" + command.length()
                    + " prefix=" + command.substring(0, Math.min(24, command.length()))
                    + " pkg=" + agent.packageName + " pid=" + agent.pid
                    + " socket=" + agent.socketName
                    + " target=" + targetPackage);
            LocalSocket socket = new LocalSocket();
            try {
                socket.connect(new LocalSocketAddress(agent.socketName,
                        LocalSocketAddress.Namespace.ABSTRACT));
            } catch (Throwable t) {
                VirtualDiagnostics.log("bridge connect failed pkg=" + agent.packageName
                        + " pid=" + agent.pid + " socket=" + agent.socketName
                        + " error=" + t);
                try { socket.close(); } catch (Throwable ignored) {}
                removeEntry(agent);
                entries.remove(agent);
                continue;
            }
            try (LocalSocket connected = socket) {
                VirtualDiagnostics.log("bridge connected socket=" + agent.socketName
                        + " pkg=" + agent.packageName + " pid=" + agent.pid);
                connected.setSoTimeout(3000);
                DataOutputStream out = new DataOutputStream(connected.getOutputStream());
                DataInputStream in = new DataInputStream(connected.getInputStream());
                out.writeUTF(command);
                out.flush();
                boolean ok = in.readBoolean();
                int length = in.readInt();
                if (!ok || length < 0 || length > 16 * 1024 * 1024) return null;
                byte[] data = new byte[length];
                in.readFully(data);
                VirtualDiagnostics.log("bridge response ok=" + ok + " length=" + length
                        + " pkg=" + agent.packageName
                        + " cmd=" + command.substring(0, Math.min(24, command.length())));
                return data;
            } catch (Throwable t) {
                VirtualDiagnostics.log("bridge send failed socket=" + agent.socketName
                        + " pkg=" + agent.packageName
                        + " cmdPrefix=" + command.substring(0, Math.min(24, command.length()))
                        + " error=" + t);
                return null;
            }
        }
    }

    private Size size() {
        long now = android.os.SystemClock.elapsedRealtime();
        Size cached = cachedSize;
        if (cached != null && now - cachedSizeAt < 5000) return cached;
        byte[] data = send("SIZE", null);
        if (data == null) return null;
        String[] parts = new String(data, StandardCharsets.UTF_8).trim().split("\\s+");
        if (parts.length < 2) return null;
        try {
            Size size = new Size(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
            cachedSize = size;
            cachedSizeAt = now;
            return size;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public int displayWidth() {
        Size s = size();
        return s != null ? s.w : 0;
    }

    @Override
    public int displayHeight() {
        Size s = size();
        return s != null ? s.h : 0;
    }

    @Override
    public boolean injectTap(int x, int y) {
        return injectTap(null, x, y);
    }

    @Override
    public boolean injectTap(String targetPackage, int x, int y) {
        return send("TAP " + x + " " + y, targetPackage) != null;
    }

    @Override
    public boolean injectSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        return injectSwipe(null, x1, y1, x2, y2, durationMs);
    }

    @Override
    public boolean injectSwipe(String targetPackage,
                               int x1, int y1, int x2, int y2, int durationMs) {
        return send("SWIPE " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + durationMs,
                targetPackage) != null;
    }

    @Override
    public boolean injectKey(int keyCode) {
        return injectKey(null, keyCode);
    }

    @Override
    public boolean injectKey(String targetPackage, int keyCode) {
        return send("KEY " + keyCode, targetPackage) != null;
    }

    @Override
    public boolean injectText(String text) {
        return injectText(null, text);
    }

    @Override
    public boolean injectText(String targetPackage, String text) {
        String encoded = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8),
                Base64.NO_WRAP);
        return send("TEXT " + encoded, targetPackage) != null;
    }

    @Override
    public byte[] screenshot() {
        return screenshot(null);
    }

    @Override
    public byte[] screenshot(String targetPackage) {
        return send("SCREEN", targetPackage);
    }

    @Override
    public String uiTree() {
        return uiTree(null);
    }

    @Override
    public String uiTree(String targetPackage) {
        byte[] data = send("UI", targetPackage);
        return data != null ? new String(data, StandardCharsets.UTF_8) : null;
    }
}
