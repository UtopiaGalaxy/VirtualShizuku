package top.niunaijun.blackboxa.virtualshizuku;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.injectadb.virtualshizuku.LogcatFormat;

/**
 * Entry point of PATH shims in the dedicated VirtualShizuku process.
 * Forwards argv to the VirtualShell over a unix socket and replays
 * stdout/exit code, so exec("pm ...") inside a UserService gets virtual,
 * policy-checked output instead of real system data.
 */
public final class ShimMain {
    public static void main(String[] args) {
        String pkg = System.getenv("VSHIZUKU_PACKAGE");
        if (pkg == null || pkg.isEmpty()) pkg = "unknown";
        if (args.length > 0 && "logcat".equals(args[0])) {
            boolean clear = false;
            for (String a : args) if ("-c".equals(a)) clear = true;
            String logDir = System.getenv("VSHIZUKU_LOG_DIR");
            if (!clear && logDir != null && !logDir.isEmpty()) {
                // Policy/audit check through the normal broker path first.
                int auditExit = socketExecute(pkg, "logcat --audit", false);
                if (auditExit == 0) {
                    System.exit(runLogcat(args, new File(logDir)));
                }
                System.exit(auditExit);
            }
        }
        System.exit(socketExecute(pkg, buildCommand(args), true));
    }

    private static String buildCommand(String[] args) {
        StringBuilder command = new StringBuilder();
        for (String arg : args) {
            if (command.length() > 0) command.append(' ');
            command.append(arg.contains(" ") ? "'" + arg + "'" : arg);
        }
        return command.toString();
    }

    private static int socketExecute(String pkg, String command, boolean printOutput) {
        int exit = 127;
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(
                    VirtualShizukuProcessService.SOCKET_NAME,
                    LocalSocketAddress.Namespace.ABSTRACT));
            OutputStream out = socket.getOutputStream();
            out.write((pkg + "\n").getBytes(StandardCharsets.UTF_8));
            out.write((command + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("__VSHIZUKU_EXIT__")) {
                    exit = Integer.parseInt(line.substring("__VSHIZUKU_EXIT__".length()));
                } else if (printOutput) {
                    System.out.println(line);
                }
            }
        } catch (Throwable t) {
            if (printOutput) System.err.println("virtualshizuku shim: " + t.getMessage());
        }
        return exit;
    }

    private static int runLogcat(String[] args, File dir) {
        boolean dump = false;
        boolean withUid = false, withEpoch = false;
        int tail = -1;
        long startTime = -1;
        Set<String> tags = new HashSet<>();
        String pidFilter = null;
        String packageFilter = null;
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if ("-d".equals(a)) { dump = true; continue; }
            if ("-t".equals(a) && i + 1 < args.length) {
                try { tail = Integer.parseInt(args[++i]); } catch (NumberFormatException ignored) {}
                continue;
            }
            if ("-T".equals(a) && i + 1 < args.length) {
                startTime = parseEpoch(args[++i]); continue;
            }
            if ("-s".equals(a) && i + 1 < args.length) {
                tags.add(args[++i]); continue;
            }
            if ("--pid".equals(a) && i + 1 < args.length) { pidFilter = args[++i]; continue; }
            if (a.startsWith("--pid=")) { pidFilter = a.substring("--pid=".length()); continue; }
            if ("--package".equals(a) && i + 1 < args.length) { packageFilter = args[++i]; continue; }
            if ("-v".equals(a) && i + 1 < args.length) {
                String fmt = args[++i];
                if ("uid".equals(fmt)) withUid = true;
                else if ("epoch".equals(fmt)) withEpoch = true;
                else if ("threadtime".equals(fmt)) { withUid = false; withEpoch = false; }
                continue;
            }
        }
        File all = new File(dir, "all.log");
        if (!all.exists()) {
            if (dump || tail >= 0) return 0;
        }
        if (dump || tail >= 0) {
            ArrayDeque<String> ring = tail >= 0 ? new ArrayDeque<String>() : null;
            try (FileInputStream in = new FileInputStream(all);
                 ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
                for (String line : new String(buf.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
                    if (line.isEmpty()) continue;
                    String out = formatLine(line, withUid, withEpoch, startTime, tags,
                            pidFilter, packageFilter);
                    if (out == null) continue;
                    if (ring == null) {
                        System.out.println(out);
                    } else {
                        ring.addLast(out);
                        while (ring.size() > tail) ring.removeFirst();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (ring != null) for (String line : ring) System.out.println(line);
            System.out.flush();
            return 0;
        }
        // Streaming follow, matching logcat's default behavior when no -d/-t.
        RandomAccessFile raf = null;
        try {
            if (!dir.exists()) dir.mkdirs();
            if (!all.exists()) all.createNewFile();
            raf = new RandomAccessFile(all, "r");
            long pos = 0;
            ByteArrayOutputStream pending = new ByteArrayOutputStream();
            while (true) {
                long len = raf.length();
                if (len < pos) {
                    pos = 0;
                    pending.reset();
                }
                if (len > pos) {
                    raf.seek(pos);
                    int want = (int) Math.min(8192, len - pos);
                    byte[] chunk = new byte[want];
                    int n = raf.read(chunk);
                    if (n > 0) {
                        pos += n;
                        pending.write(chunk, 0, n);
                        emitCompleteLines(pending, withUid, withEpoch, startTime, tags,
                                pidFilter, packageFilter);
                    }
                    continue;
                }
                Thread.sleep(150);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (Throwable t) {
            System.err.println("virtualshizuku logcat: " + t.getMessage());
            return 1;
        } finally {
            if (raf != null) try { raf.close(); } catch (Throwable ignored) {}
        }
    }

    private static void emitCompleteLines(ByteArrayOutputStream pending, boolean withUid,
                                          boolean withEpoch, long startTime, Set<String> tags,
                                          String pidFilter, String packageFilter) {
        byte[] data = pending.toByteArray();
        int start = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != '\n') continue;
            String line = new String(data, start, i - start, StandardCharsets.UTF_8);
            start = i + 1;
            String out = formatLine(line, withUid, withEpoch, startTime, tags,
                    pidFilter, packageFilter);
            if (out != null) System.out.println(out);
        }
        pending.reset();
        if (start < data.length) pending.write(data, start, data.length - start);
        System.out.flush();
    }

    private static String formatLine(String line, boolean withUid, boolean withEpoch,
                                     long startTime, Set<String> tags, String pidFilter,
                                     String packageFilter) {
        LogcatFormat.Entry entry = LogcatFormat.parseLine(line);
        if (entry == null) {
            if (withUid || withEpoch) return null;
            return line;
        }
        if (startTime >= 0 && entry.epochMillis < startTime) return null;
        if (!tags.isEmpty() && !tags.contains(entry.tag)) return null;
        if (pidFilter != null && !pidFilter.equals(entry.pid)) return null;
        if (packageFilter != null && !packageFilter.equals(entry.pkg)) return null;
        return LogcatFormat.format(entry, withUid, withEpoch);
    }

    private static long parseEpoch(String value) {
        try {
            int dot = value.indexOf('.');
            long seconds = Long.parseLong(dot < 0 ? value : value.substring(0, dot));
            long millis = 0;
            if (dot >= 0) {
                String fraction = value.substring(dot + 1);
                while (fraction.length() < 3) fraction += "0";
                if (fraction.length() > 3) fraction = fraction.substring(0, 3);
                millis = Long.parseLong(fraction);
            }
            return seconds * 1000 + millis;
        } catch (Exception e) {
            return -1;
        }
    }
}
