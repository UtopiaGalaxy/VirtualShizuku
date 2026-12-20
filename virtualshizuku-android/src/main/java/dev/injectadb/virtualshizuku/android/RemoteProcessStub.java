package dev.injectadb.virtualshizuku.android;

import android.os.Binder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Parcelable;
import android.os.RemoteException;

import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.VirtualShellProcess;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * IRemoteProcess backed by or a pure-Java {@link VirtualShellProcess}.
 *
 * <p>Unlike the old replay stub this is a real asynchronous process: stdin is
 * a pipe the client writes to, stdout/stderr are pipes the client reads while
 * the command runs, and wait/exit/destroy operations act on the live worker.
 * Because the server lives in the same virtual app process, the pipe file
 * descriptors are passed to the client through the reply Parcel.</p>
 *
 * <p>Transactions (AIDL order): getOutputStream=1 (stdin write end),
 * getInputStream=2 (stdout), getErrorStream=3, waitFor=4, exitValue=5,
 * destroy=6, alive=7, waitForTimeout=8.</p>
 */
final class RemoteProcessStub extends Binder {
    private static final String DESCRIPTOR = "moe.shizuku.server.IRemoteProcess";

    private final VirtualShellProcess process;
    // Owned by the stub until first handoff. ParcelFileDescriptor.writeToParcel
    // with PARCELABLE_WRITE_RETURN_VALUE dups the fd into the reply and closes
    // our copy, so the client closing its stream delivers a real EOF.
    private ParcelFileDescriptor stdinWrite;
    private ParcelFileDescriptor stdoutRead;
    private ParcelFileDescriptor stderrRead;

    private RemoteProcessStub(VirtualShellProcess process,
                              ParcelFileDescriptor stdinWrite,
                              ParcelFileDescriptor stdoutRead,
                              ParcelFileDescriptor stderrRead) {
        this.process = process;
        this.stdinWrite = stdinWrite;
        this.stdoutRead = stdoutRead;
        this.stderrRead = stderrRead;
        attachInterface(null, DESCRIPTOR);
    }

    /** Start an interactive process. Returns immediately; the worker runs async. */
    static RemoteProcessStub start(VirtualShell shell, String pkg, String[] cmd,
                                   String[] env, String dir) throws IOException {
        if (shell == null) throw new IOException("VirtualShell is not initialized");
        if (cmd == null || cmd.length == 0) {
            throw new IllegalArgumentException("newProcess: empty command");
        }
        String effectiveDir = dir;
        if (effectiveDir == null || effectiveDir.isEmpty()) {
            effectiveDir = VirtualShell.DEFAULT_CWD;
        }
        // Validate an explicit or default working directory before exposing a
        // process that could never resolve relative paths.
        File cwd = shell.services().files.resolve(pkg,
                effectiveDir.startsWith("/") ? effectiveDir : "/" + effectiveDir, null);
        if (cwd == null) {
            throw new IOException("newProcess: working directory is not accessible: "
                    + effectiveDir);
        }
        if (!cwd.exists() || !cwd.isDirectory()) {
            // The legacy default tmp directory may not have been created in
            // this process yet. Create only the standard container tmp path.
            if (VirtualShell.DEFAULT_CWD.equals(effectiveDir)) {
                cwd.mkdirs();
            }
            if (!cwd.exists() || !cwd.isDirectory()) {
                throw new IOException("newProcess: working directory does not exist: "
                        + effectiveDir);
            }
        }

        ParcelFileDescriptor[] stdinPipe = ParcelFileDescriptor.createPipe();
        ParcelFileDescriptor[] stdoutPipe = ParcelFileDescriptor.createPipe();
        ParcelFileDescriptor[] stderrPipe = ParcelFileDescriptor.createPipe();
        InputStream procIn = new ParcelFileDescriptor.AutoCloseInputStream(stdinPipe[0]);
        OutputStream procOut = new ParcelFileDescriptor.AutoCloseOutputStream(stdoutPipe[1]);
        OutputStream procErr = new ParcelFileDescriptor.AutoCloseOutputStream(stderrPipe[1]);
        try {
            VirtualShellProcess process = shell.startProcess(pkg, cmd, env, effectiveDir,
                    procIn, procOut, procErr);
            return new RemoteProcessStub(process, stdinPipe[1], stdoutPipe[0], stderrPipe[0]);
        } catch (Throwable t) {
            closeQuietly(stdinPipe[0]);
            closeQuietly(stdinPipe[1]);
            closeQuietly(stdoutPipe[0]);
            closeQuietly(stdoutPipe[1]);
            closeQuietly(stderrPipe[0]);
            closeQuietly(stderrPipe[1]);
            if (t instanceof IOException) throw (IOException) t;
            throw new IOException("newProcess failed: " + t.getMessage(), t);
        }
    }

    /**
     * AIDL return values of type ParcelFileDescriptor use writeTypedObject:
     * a presence int followed by ParcelFileDescriptor.writeToParcel. Using
     * Parcel.writeParcelable writes the class name instead, so the client
     * reads a corrupt ParcelFileDescriptor and fails with
     * "FileDescriptor must not be null". Do not call the API 29+
     * writeTypedObject method directly because the runtime floor is API 23.
     */
    private static void writeTypedFd(Parcel reply, ParcelFileDescriptor pfd) {
        if (pfd == null) {
            reply.writeInt(0);
        } else {
            reply.writeInt(1);
            pfd.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
        }
    }

    private synchronized ParcelFileDescriptor takeStdin() {
        ParcelFileDescriptor p = stdinWrite;
        stdinWrite = null;
        return p;
    }

    private synchronized ParcelFileDescriptor takeStdout() {
        ParcelFileDescriptor p = stdoutRead;
        stdoutRead = null;
        return p;
    }

    private synchronized ParcelFileDescriptor takeStderr() {
        ParcelFileDescriptor p = stderrRead;
        stderrRead = null;
        return p;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        try {
            switch (code) {
                case 1: // getOutputStream: stdin write end
                    data.enforceInterface(DESCRIPTOR);
                    reply.writeNoException();
                    writeTypedFd(reply, takeStdin());
                    return true;
                case 2: // getInputStream: stdout read end
                    data.enforceInterface(DESCRIPTOR);
                    reply.writeNoException();
                    writeTypedFd(reply, takeStdout());
                    return true;
                case 3: // getErrorStream: stderr read end
                    data.enforceInterface(DESCRIPTOR);
                    reply.writeNoException();
                    writeTypedFd(reply, takeStderr());
                    return true;
                case 4: { // waitFor
                    data.enforceInterface(DESCRIPTOR);
                    int exit = process.waitFor();
                    reply.writeNoException();
                    reply.writeInt(exit);
                    return true;
                }
                case 5: { // exitValue
                    data.enforceInterface(DESCRIPTOR);
                    int exit = process.exitValue();
                    reply.writeNoException();
                    reply.writeInt(exit);
                    return true;
                }
                case 6: // destroy
                    data.enforceInterface(DESCRIPTOR);
                    process.destroy();
                    reply.writeNoException();
                    return true;
                case 7: // alive
                    data.enforceInterface(DESCRIPTOR);
                    reply.writeNoException();
                    reply.writeInt(process.alive() ? 1 : 0);
                    return true;
                case 8: { // waitForTimeout(long, String)
                    data.enforceInterface(DESCRIPTOR);
                    long timeout = data.readLong();
                    String unit = data.readString();
                    boolean finished = process.waitFor(timeout, parseUnit(unit));
                    reply.writeNoException();
                    reply.writeInt(finished ? 1 : 0);
                    return true;
                }
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        } catch (IllegalThreadStateException e) {
            reply.writeException(new IllegalStateException(e.getMessage()));
            return true;
        } catch (IllegalArgumentException e) {
            reply.writeException(e);
            return true;
        } catch (Throwable e) {
            reply.writeException(e instanceof Exception
                    ? (Exception) e : new RemoteException(String.valueOf(e.getMessage())));
            return true;
        }
    }

    private static TimeUnit parseUnit(String unit) {
        if (unit == null || unit.trim().isEmpty()) return TimeUnit.MILLISECONDS;
        String value = unit.trim().toLowerCase(Locale.US);
        switch (value) {
            case "ms":
            case "milli":
            case "millis":
            case "millisecond":
            case "milliseconds":
                return TimeUnit.MILLISECONDS;
            case "s":
            case "sec":
            case "secs":
            case "second":
            case "seconds":
                return TimeUnit.SECONDS;
            case "us":
            case "micros":
            case "microsecond":
            case "microseconds":
                return TimeUnit.MICROSECONDS;
            case "ns":
            case "nanos":
            case "nanosecond":
            case "nanoseconds":
                return TimeUnit.NANOSECONDS;
            case "min":
            case "mins":
            case "minute":
            case "minutes":
                return TimeUnit.MINUTES;
            case "h":
            case "hour":
            case "hours":
                return TimeUnit.HOURS;
            default:
                try {
                    return TimeUnit.valueOf(unit.trim().toUpperCase(Locale.US));
                } catch (Throwable ignored) {
                    return TimeUnit.MILLISECONDS;
                }
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd == null) return;
        try {
            pfd.close();
        } catch (Throwable ignored) {
        }
    }
}
