package top.niunaijun.blackboxa.virtualshizuku.debug;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Base64;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

import dev.injectadb.virtualshizuku.agent.AgentCapabilities;
import dev.injectadb.api.VirtualDiagnostics;
import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * :vshizuku-side bridge to the foreground virtual app's injected debug agent.
 * It reads the agent's foreground registration file and speaks the small
 * length-prefixed protocol implemented in VirtualDebugAgent.
 */
public final class RemoteDebugDeviceBridge implements AgentCapabilities.DeviceBridge {
    private static final String DIR_NAME = "vshizuku-debug";
    private static final String FOREGROUND_FILE = "foreground";

    private static final class Agent {
        final String packageName;
        final int pid;
        final String socketName;
        Agent(String p, int pid, String s) { packageName = p; this.pid = pid; socketName = s; }
    }

    private static final class Size {
        final int w, h;
        Size(int w, int h) { this.w = w; this.h = h; }
    }

    private volatile Size cachedSize;
    private volatile long cachedSizeAt;

    private static Agent currentAgent() {
        try {
            File base = new File(BEnvironment.getSystemDir(), DIR_NAME);
            File file = new File(base, FOREGROUND_FILE);
            VirtualDiagnostics.log("bridge currentAgent systemDir="
                    + BEnvironment.getSystemDir()
                    + " dir=" + base.getAbsolutePath()
                    + " path=" + file.getAbsolutePath()
                    + " isFile=" + file.isFile()
                    + " length=" + file.length());
            if (!file.isFile()) return null;
            FileInputStream in = new FileInputStream(file);
            byte[] buf = new byte[512];
            int n = in.read(buf);
            in.close();
            if (n <= 0) {
                VirtualDiagnostics.log("bridge foreground empty length=" + file.length());
                return null;
            }
            String line = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
            VirtualDiagnostics.log("bridge foreground content=" + line);
            String[] parts = line.split("\\s+");
            if (parts.length < 3) {
                VirtualDiagnostics.log("bridge foreground parse failed parts=" + line);
                return null;
            }
            int pid = Integer.parseInt(parts[1]);
            // /proc/<pid> is hidden for non-dumpable release processes even
            // within the same app uid, so it is not a usable liveness test.
            // Socket connect below is the authoritative check.
            boolean procExists = new File("/proc/" + pid).exists();
            VirtualDiagnostics.log("bridge agent pkg=" + parts[0] + " pid=" + pid
                    + " procVisible=" + procExists + " socket=" + parts[2]);
            if (pid <= 0) return null;
            return new Agent(parts[0], pid, parts[2]);
        } catch (Throwable t) {
            VirtualDiagnostics.log("bridge currentAgent failed error=" + t);
            return null;
        }
    }

    private byte[] send(String command) {
        Agent agent = currentAgent();
        if (agent == null) {
            VirtualDiagnostics.log("bridge send no agent cmd=" + command);
            return null;
        }
        VirtualDiagnostics.log("bridge send cmdsize=" + command.length()
                + " prefix=" + command.substring(0, Math.min(24, command.length()))
                + " pkg=" + agent.packageName + " pid=" + agent.pid
                + " socket=" + agent.socketName);
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(agent.socketName,
                    LocalSocketAddress.Namespace.ABSTRACT));
            VirtualDiagnostics.log("bridge connected socket=" + agent.socketName);
            socket.setSoTimeout(3000);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out.writeUTF(command);
            out.flush();
            boolean ok = in.readBoolean();
            int length = in.readInt();
            if (!ok || length < 0 || length > 16 * 1024 * 1024) return null;
            byte[] data = new byte[length];
            in.readFully(data);
            VirtualDiagnostics.log("bridge response ok=" + ok + " length=" + length
                    + " cmd=" + command.substring(0, Math.min(24, command.length())));
            return data;
        } catch (Throwable t) {
            VirtualDiagnostics.log("bridge send failed socket=" + agent.socketName
                    + " cmdPrefix=" + command.substring(0, Math.min(24, command.length()))
                    + " error=" + t);
            return null;
        }
    }

    private Size size() {
        long now = android.os.SystemClock.elapsedRealtime();
        Size cached = cachedSize;
        if (cached != null && now - cachedSizeAt < 5000) return cached;
        byte[] data = send("SIZE");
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
        return send("TAP " + x + " " + y) != null;
    }

    @Override
    public boolean injectSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        return send("SWIPE " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + durationMs) != null;
    }

    @Override
    public boolean injectKey(int keyCode) {
        return send("KEY " + keyCode) != null;
    }

    @Override
    public boolean injectText(String text) {
        String encoded = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8),
                Base64.NO_WRAP);
        return send("TEXT " + encoded) != null;
    }

    @Override
    public byte[] screenshot() {
        return send("SCREEN");
    }

    @Override
    public String uiTree() {
        byte[] data = send("UI");
        return data != null ? new String(data, StandardCharsets.UTF_8) : null;
    }
}
