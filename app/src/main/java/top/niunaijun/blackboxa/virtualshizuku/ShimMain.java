package top.niunaijun.blackboxa.virtualshizuku;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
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
    private static final int MAX_STDIN_BYTES = 16 * 1024 * 1024;

    public static void main(String[] args) {
        String pkg = System.getenv("VSHIZUKU_PACKAGE");
        if (pkg == null || pkg.isEmpty()) pkg = "unknown";
        if (args.length > 0 && "logcat".equals(args[0])) {
            boolean clear = false;
            for (String a : args) if ("-c".equals(a)) clear = true;
            String logDir = System.getenv("VSHIZUKU_LOG_DIR");
            if (!clear && logDir != null && !logDir.isEmpty()) {
                // Policy/audit check through the normal broker path first.
                int auditExit = socketExecute(pkg, new String[]{"logcat", "--audit"}, null, false);
                if (auditExit == 0) {
                    System.exit(runLogcat(args, new File(logDir)));
                }
                System.exit(auditExit);
            }
        }
        if (args.length == 0) {
            System.err.println("virtualshizuku shim: missing command");
            System.exit(127);
        }
        byte[] stdin = commandReadsStdin(args) ? readStdin() : null;
        System.exit(socketExecute(pkg, args, stdin, true));
    }

    private static boolean commandReadsStdin(String[] args) {
        if (args == null || args.length == 0) return false;
        String cmd = args[0];
        if ("cat".equals(cmd)) {
            if (args.length == 1) return true;
            for (int i = 1; i < args.length; i++) if ("-".equals(args[i])) return true;
            return false;
        }
        if ("head".equals(cmd) || "tail".equals(cmd)) {
            int files = 0;
            for (int i = 1; i < args.length; i++) {
                String a = args[i];
                if (a == null) continue;
                if ("-n".equals(a) || "-c".equals(a)) { i++; continue; }
                if (a.startsWith("-") && a.length() > 1) continue;
                files++;
                if ("-".equals(a)) return true;
            }
            return files == 0;
        }
        if ("wc".equals(cmd)) {
            int files = 0;
            for (int i = 1; i < args.length; i++) {
                String a = args[i];
                if (a != null && a.startsWith("-")) continue;
                files++;
                if ("-".equals(a)) return true;
            }
            return files == 0;
        }
        if ("grep".equals(cmd)) {
            int files = 0;
            boolean patternSeen = false;
            for (int i = 1; i < args.length; i++) {
                String a = args[i];
                if (a == null) continue;
                if ("-m".equals(a) || "-e".equals(a) || "-A".equals(a)
                        || "-B".equals(a) || "-C".equals(a)) {
                    if ("-e".equals(a)) patternSeen = true;
                    i++;
                    continue;
                }
                if (a.startsWith("-") && a.length() > 1) {
                    if (a.startsWith("-e") && a.length() > 2) patternSeen = true;
                    continue;
                }
                if (!patternSeen) { patternSeen = true; continue; }
                files++;
                if ("-".equals(a)) return true;
            }
            return files == 0;
        }
        if ("pm".equals(cmd) || "package".equals(cmd)
                || ("cmd".equals(cmd) && args.length > 1 && "package".equals(args[1]))) {
            return packageCommandReadsStdin(args);
        }
        return false;
    }

    /**
     * pm install -S (no path) and pm install-write with '-' or an omitted
     * path stream the APK over stdin. Keep the whitelist narrow so ordinary
     * path-based installs never block waiting for stdin.
     */
    private static boolean packageCommandReadsStdin(String[] args) {
        int sub = -1;
        for (int i = 0; i < args.length; i++) {
            if ("install".equals(args[i]) || "install-write".equals(args[i])) {
                sub = i;
                break;
            }
        }
        if (sub < 0) return false;
        boolean installWrite = "install-write".equals(args[sub]);
        int positionals = 0;
        for (int i = sub + 1; i < args.length; i++) {
            String arg = args[i];
            if (arg == null) continue;
            if ("-".equals(arg)) return true;
            if ("-S".equals(arg) || "-p".equals(arg) || "-i".equals(arg)
                    || "--user".equals(arg) || "--install-location".equals(arg)
                    || "--abi".equals(arg)) {
                i++;
                continue;
            }
            if (arg.startsWith("-") && arg.length() > 1) continue;
            positionals++;
        }
        if (installWrite) return positionals <= 2;
        return positionals == 0;
    }

    private static byte[] readStdin() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            InputStream in = System.in;
            byte[] buf = new byte[8192];
            int n;
            while (out.size() < MAX_STDIN_BYTES && (n = in.read(buf)) > 0) {
                out.write(buf, 0, Math.min(n, MAX_STDIN_BYTES - out.size()));
            }
        } catch (Throwable ignored) {
        }
        return out.toByteArray();
    }

    private static void writeFrame(DataOutputStream out, byte[] data) throws java.io.IOException {
        out.writeInt(data.length);
        out.write(data);
    }

    private static byte[] readFrame(DataInputStream in, int max) throws java.io.IOException {
        int length = in.readInt();
        if (length < 0 || length > max) throw new java.io.IOException("bad frame length: " + length);
        byte[] data = new byte[length];
        in.readFully(data);
        return data;
    }

    private static int socketExecute(String pkg, String[] argv, byte[] stdin, boolean printOutput) {
        int exit = 127;
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(
                    VirtualShizukuProcessService.SOCKET_NAME,
                    LocalSocketAddress.Namespace.ABSTRACT));
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            writeFrame(out, pkg.getBytes(StandardCharsets.UTF_8));
            String cwd = System.getProperty("user.dir");
            if (cwd == null) cwd = new File("").getAbsolutePath();
            writeFrame(out, cwd.getBytes(StandardCharsets.UTF_8));
            out.writeInt(argv.length);
            for (String arg : argv) {
                writeFrame(out, (arg != null ? arg : "").getBytes(StandardCharsets.UTF_8));
            }
            writeFrame(out, stdin != null ? stdin : new byte[0]);
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            byte[] stdout = readFrame(in, 64 * 1024 * 1024);
            byte[] stderr = readFrame(in, 64 * 1024 * 1024);
            exit = in.readInt();
            if (printOutput) {
                if (stdout.length > 0) {
                    System.out.write(stdout, 0, stdout.length);
                    System.out.flush();
                }
                if (stderr.length > 0) {
                    System.err.write(stderr, 0, stderr.length);
                    System.err.flush();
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
        boolean brief = false;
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
                else if ("brief".equals(fmt)) brief = true;
                else if ("threadtime".equals(fmt)) {
                    withUid = false; withEpoch = false; brief = false;
                }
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
                    String out = formatLine(line, withUid, withEpoch, brief, startTime, tags,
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
                        emitCompleteLines(pending, withUid, withEpoch, brief, startTime, tags,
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
                                          boolean withEpoch, boolean brief, long startTime, Set<String> tags,
                                          String pidFilter, String packageFilter) {
        byte[] data = pending.toByteArray();
        int start = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != '\n') continue;
            String line = new String(data, start, i - start, StandardCharsets.UTF_8);
            start = i + 1;
            String out = formatLine(line, withUid, withEpoch, brief, startTime, tags,
                    pidFilter, packageFilter);
            if (out != null) System.out.println(out);
        }
        pending.reset();
        if (start < data.length) pending.write(data, start, data.length - start);
        System.out.flush();
    }

    private static String formatLine(String line, boolean withUid, boolean withEpoch, boolean brief,
                                     long startTime, Set<String> tags, String pidFilter,
                                     String packageFilter) {
        LogcatFormat.Entry entry = LogcatFormat.parseLine(line);
        if (entry == null) {
            if (withUid || withEpoch || brief) return null;
            return line;
        }
        if (startTime >= 0 && entry.epochMillis < startTime) return null;
        if (!tags.isEmpty() && !tags.contains(entry.tag)) return null;
        if (pidFilter != null && !pidFilter.equals(entry.pid)) return null;
        if (packageFilter != null && !packageFilter.equals(entry.pkg)) return null;
        return brief ? LogcatFormat.formatBrief(entry)
                : LogcatFormat.format(entry, withUid, withEpoch);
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
