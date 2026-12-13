package dev.injectadb.virtualshizuku.android;

import android.os.Binder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import dev.injectadb.api.ShellCommandHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * IRemoteProcess for Virtual Shell executions. The command has already run
 * synchronously in the Virtual Shell; this stub replays stdout/stderr
 * through pipes and reports the exit code. Streaming/interactive processes
 * arrive with the UserService phase.
 *
 * Transactions (AIDL order): getOutputStream=1 (stdin write end),
 * getInputStream=2 (stdout), getErrorStream=3, waitFor=4, exitValue=5,
 * destroy=6, alive=7, waitForTimeout=8.
 */
final class RemoteProcessStub extends Binder {
    private final ShellCommandHandler.ShellResult result;
    private boolean destroyed = false;

    RemoteProcessStub(ShellCommandHandler.ShellResult result) {
        this.result = result;
        attachInterface(null, "moe.shizuku.server.IRemoteProcess");
    }

    private ParcelFileDescriptor pipeWith(String content) throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        ParcelFileDescriptor.AutoCloseOutputStream out =
                new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
        new Thread(() -> {
            try {
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.close();
            } catch (IOException ignored) {
            }
        }).start();
        return pipe[0];
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        try {
            switch (code) {
                case 1: // getOutputStream: stdin, discard sink
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                    pipe[0].close();
                    reply.writeNoException();
                    reply.writeParcelable(pipe[1], 0);
                    return true;
                case 2:
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    reply.writeNoException();
                    reply.writeParcelable(pipeWith(result.stdout), 0);
                    return true;
                case 3:
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    reply.writeNoException();
                    reply.writeParcelable(pipeWith(result.stderr), 0);
                    return true;
                case 4: // waitFor
                case 5: // exitValue
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    reply.writeNoException();
                    reply.writeInt(result.exitCode);
                    return true;
                case 6: // destroy
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    destroyed = true;
                    reply.writeNoException();
                    return true;
                case 7: // alive
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    reply.writeNoException();
                    reply.writeInt(0);
                    return true;
                case 8: // waitForTimeout(long, String)
                    data.enforceInterface("moe.shizuku.server.IRemoteProcess");
                    reply.writeNoException();
                    reply.writeInt(1);
                    return true;
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        } catch (IOException e) {
            throw new RemoteException(e.getMessage());
        }
    }
}
