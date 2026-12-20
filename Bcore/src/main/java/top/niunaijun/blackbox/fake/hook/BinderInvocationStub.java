package top.niunaijun.blackbox.fake.hook;

import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.FileDescriptor;
import java.util.Map;

import black.android.os.BRServiceManager;


public abstract class BinderInvocationStub extends ClassInvocationStub {
    private IBinder mBaseBinder;

    public BinderInvocationStub(IBinder baseBinder) {
        mBaseBinder = baseBinder;
    }

    @Override
    protected void onBindMethod() {
    }

    @Nullable
    @Override
    public String getInterfaceDescriptor() {
        try {
            return mBaseBinder.getInterfaceDescriptor();
        } catch (RemoteException e) {
            throw BinderInvocationStub.<RuntimeException>sneakyThrow(e);
        }
    }

    @Override
    public boolean pingBinder() {
        return mBaseBinder.pingBinder();
    }

    @Override
    public boolean isBinderAlive() {
        return mBaseBinder.isBinderAlive();
    }

    @Nullable
    @Override
    public IInterface queryLocalInterface(@NonNull String descriptor) {
        return (IInterface) getProxyInvocation();
    }

    @Override
    public void dump(@NonNull FileDescriptor fd, @Nullable String[] args) {
        try {
            mBaseBinder.dump(fd, args);
        } catch (RemoteException e) {
            throw BinderInvocationStub.<RuntimeException>sneakyThrow(e);
        }
    }

    @Override
    public void dumpAsync(@NonNull FileDescriptor fd, @Nullable String[] args) {
        try {
            mBaseBinder.dumpAsync(fd, args);
        } catch (RemoteException e) {
            throw BinderInvocationStub.<RuntimeException>sneakyThrow(e);
        }
    }

    /**
     * Binder.transact is final on android.os.Binder. Because ClassInvocationStub
     * extends Binder (so this proxy can be marshalled through Parcel.writeStrongBinder
     * by ShizukuBinderWrapper), remote transactions reach us through onTransact.
     * Delegate them to the real base binder exactly like the old transact override.
     */
    @Override
    protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply,
                                 int flags) throws RemoteException {
        return mBaseBinder.transact(code, data, reply, flags);
    }

    @Override
    public void linkToDeath(@NonNull DeathRecipient recipient, int flags) {
        try {
            mBaseBinder.linkToDeath(recipient, flags);
        } catch (RemoteException e) {
            throw BinderInvocationStub.<RuntimeException>sneakyThrow(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    @Override
    public boolean unlinkToDeath(@NonNull DeathRecipient recipient, int flags) {
        return mBaseBinder.unlinkToDeath(recipient, flags);
    }


    protected void replaceSystemService(String name) {
        Map<String, IBinder> services = BRServiceManager.get().sCache();
        services.put(name, this);
    }
}
