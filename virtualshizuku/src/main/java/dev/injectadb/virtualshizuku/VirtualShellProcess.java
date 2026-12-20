package dev.injectadb.virtualshizuku;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One virtual process running on the {@link ShellInterpreter}. Created and
 * started by {@link VirtualShell#startProcess}; may also be constructed
 * directly and started with {@link #start()}.
 *
 * <p>The command runs on a daemon worker thread. Stdout/stderr are streamed to
 * the caller-provided streams (flushed after every write) and closed when the
 * process finishes; stdin is consumed lazily and closed when finished or
 * destroyed. Supported command forms:</p>
 * <ul>
 *   <li>{@code {"sh","-c","<script>"}}: run the script once.</li>
 *   <li>{@code {"sh"}} or a first token ending in {@code /sh} without
 *       {@code -c}: interactive shell reading command lines from stdin,
 *       preserving cwd/env/{@code $?} until EOF or {@code exit N}.</li>
 *   <li>any other argv: run that command once.</li>
 * </ul>
 *
 * <p>No Android imports; pure Java 17/21 (Java 8 source style).</p>
 */
public final class VirtualShellProcess {
    private static final InputStream EMPTY_IN = new ByteArrayInputStream(new byte[0]);
    private static final OutputStream DISCARD_OUT = new OutputStream() {
        @Override public void write(int b) {}
        @Override public void write(byte[] b, int off, int len) {}
    };

    private final VirtualShell shell;
    private final String pkg;
    private final String[] cmd;
    private final Map<String, String> env;
    private final String dir;
    private final InputStream stdin;
    private final OutputStream stdout;
    private final OutputStream stderr;

    private final Object lock = new Object();
    private Thread worker;
    private boolean started;
    private boolean finished;
    private boolean destroyed;
    private volatile boolean destroyRequested;
    private int exitCode;

    /**
     * Public constructor. The process is not started until {@link #start()} or
     * {@link VirtualShell#startProcess} is called.
     */
    public VirtualShellProcess(VirtualShell shell, String pkg, String[] cmd, String[] env,
                               String dir, InputStream stdin, OutputStream stdout,
                               OutputStream stderr) {
        this.shell = shell;
        this.pkg = pkg;
        this.cmd = cmd != null ? cmd.clone() : new String[0];
        this.env = parseEnv(env);
        this.dir = dir;
        this.stdin = stdin;
        this.stdout = stdout;
        this.stderr = stderr;
    }

    private static Map<String, String> parseEnv(String[] entries) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (entries != null) {
            for (String entry : entries) {
                if (entry == null) continue;
                int eq = entry.indexOf('=');
                if (eq <= 0) continue;
                map.put(entry.substring(0, eq), entry.substring(eq + 1));
            }
        }
        return map;
    }

    /** Start the worker thread. Idempotent; returns immediately. */
    public void start() {
        synchronized (lock) {
            if (started || finished) return;
            started = true;
            worker = new Thread(new Runnable() {
                @Override public void run() {
                    runWorker();
                }
            }, "vshizuku-shell-process");
            worker.setDaemon(true);
            worker.start();
        }
    }

    /**
     * Wait for the process to finish and return its exit code. The worker is
     * started automatically if {@link #start()} has not been called yet.
     */
    public int waitFor() {
        startIfNeeded();
        boolean interrupted = false;
        synchronized (lock) {
            while (!finished) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            return exitCode;
        }
    }

    /**
     * Wait at most {@code timeout} for the process to finish. Returns true if
     * it finished, false on timeout. No checked exception is thrown; a waiter
     * interrupt is restored and reported as a timeout unless already finished.
     */
    public boolean waitFor(long timeout, TimeUnit unit) {
        startIfNeeded();
        long nanos = timeout <= 0 ? 0L : unit.toNanos(timeout);
        long deadline = System.nanoTime() + nanos;
        boolean interrupted = false;
        synchronized (lock) {
            while (!finished) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) break;
                long millis = remaining / 1000000L;
                int extraNanos = (int) (remaining % 1000000L);
                try {
                    lock.wait(millis, extraNanos);
                } catch (InterruptedException e) {
                    interrupted = true;
                    break;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            return finished;
        }
    }

    /** Exit code. Throws IllegalThreadStateException while the process is alive. */
    public int exitValue() {
        synchronized (lock) {
            if (!finished) {
                throw new IllegalThreadStateException("process hasn't exited");
            }
            return exitCode;
        }
    }

    /** Whether the worker is running (false before start and after exit). */
    public boolean alive() {
        synchronized (lock) {
            return started && !finished;
        }
    }

    /**
     * Terminate the process: mark destroyed, interrupt the worker, close the
     * streams to unblock reads/writes, and cause {@link #waitFor()} to return
     * 137 (128 + SIGKILL). Idempotent; never blocks.
     */
    public void destroy() {
        Thread target;
        synchronized (lock) {
            if (finished || destroyed) return;
            destroyed = true;
            destroyRequested = true;
            target = worker;
            // Report death immediately so waitFor()/exitValue() never block
            // on a worker stuck in an uninterruptible write or read.
            exitCode = 137;
            finished = true;
            lock.notifyAll();
        }
        closeQuietly(stdin);
        closeQuietly(stdout);
        closeQuietly(stderr);
        if (target != null) target.interrupt();
    }

    private void startIfNeeded() {
        synchronized (lock) {
            if (started) return;
        }
        start();
    }

    private void runWorker() {
        int code = 0;
        try {
            if (destroyRequested) {
                code = 137;
            } else {
                ShellInterpreter interpreter = shell.interpreter();
                ShellInterpreter.Session session = new ShellInterpreter.Session(dir, env);
                InputStream in = stdin != null ? stdin : EMPTY_IN;
                OutputStream out = stdout != null ? stdout : DISCARD_OUT;
                OutputStream err = stderr != null ? stderr : DISCARD_OUT;
                if (cmd.length == 0) {
                    err.write(utf8("sh: empty command\n"));
                    err.flush();
                    code = 127;
                } else if (isSh(cmd[0])) {
                    if (cmd.length >= 2 && "-c".equals(cmd[1])) {
                        if (cmd.length < 3) {
                            err.write(utf8("sh: -c requires an argument\n"));
                            err.flush();
                            code = 2;
                        } else {
                            code = interpreter.run(pkg, cmd[2] != null ? cmd[2] : "",
                                    in, out, err, session);
                        }
                    } else {
                        code = runInteractive(interpreter, session, in, out, err);
                    }
                } else {
                    code = interpreter.runArgv(pkg, cmd, in, out, err, session);
                }
                if (destroyRequested) code = 137;
            }
        } catch (Throwable t) {
            if (!destroyRequested) {
                try {
                    OutputStream err = stderr != null ? stderr : DISCARD_OUT;
                    err.write(utf8("sh: internal error: " + t.getMessage() + "\n"));
                    err.flush();
                } catch (Throwable ignored) {
                }
                code = 1;
            } else {
                code = 137;
            }
        } finally {
            if (destroyRequested) code = 137;
            flushQuietly(stdout);
            flushQuietly(stderr);
            closeQuietly(stdin);
            closeQuietly(stdout);
            closeQuietly(stderr);
            synchronized (lock) {
                if (!finished) {
                    exitCode = code;
                    finished = true;
                }
                lock.notifyAll();
            }
        }
    }

    private int runInteractive(ShellInterpreter interpreter, ShellInterpreter.Session session,
                               InputStream in, OutputStream out, OutputStream err) {
        LineReader reader = new LineReader(in);
        while (!destroyRequested && !session.exitRequested()) {
            String line;
            try {
                line = reader.readLine();
            } catch (IOException e) {
                return destroyRequested ? 137 : session.lastExit();
            }
            if (line == null) break;
            if (line.isEmpty()) continue;
            interpreter.run(pkg, line, in, out, err, session);
            if (destroyRequested) return 137;
            if (session.exitRequested()) return session.exitCode();
        }
        if (destroyRequested) return 137;
        return session.exitRequested() ? session.exitCode() : session.lastExit();
    }

    private static boolean isSh(String token) {
        if (token == null) return false;
        return "sh".equals(token) || token.endsWith("/sh");
    }

    /**
     * Reads one line at a time without over-reading, so a subsequent command
     * that consumes stdin (e.g. {@code cat}) still sees the remaining stream.
     */
    private static final class LineReader {
        private final InputStream in;

        LineReader(InputStream in) {
            this.in = in;
        }

        String readLine() throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            while (true) {
                int b = in.read();
                if (b == -1) {
                    if (buffer.size() == 0) return null;
                    break;
                }
                if (b == '\n') break;
                buffer.write(b);
            }
            byte[] bytes = buffer.toByteArray();
            int length = bytes.length;
            if (length > 0 && bytes[length - 1] == '\r') length--;
            return new String(bytes, 0, length, StandardCharsets.UTF_8);
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Throwable ignored) {
        }
    }

    private static void flushQuietly(OutputStream out) {
        if (out == null) return;
        try {
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
