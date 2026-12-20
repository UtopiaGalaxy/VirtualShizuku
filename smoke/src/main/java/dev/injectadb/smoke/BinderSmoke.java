package dev.injectadb.smoke;

import android.os.Binder;
import android.os.Parcel;
import android.content.pm.PackageInfo;
import android.util.Log;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.virtualshizuku.android.ShizukuProtocol;
import dev.injectadb.virtualshizuku.android.VirtualShizukuService;
import dev.injectadb.virtualshizuku.android.binder.AidlParcelCodec;
import dev.injectadb.virtualshizuku.android.binder.AidlTransactionTable;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;

import java.lang.reflect.Method;

/**
 * On-device checks for the AIDL transaction table, Parcel codec, and the
 * target-aware transactRemote route. These run without PixelBox/Bcore and
 * therefore focus on the wire/routing contract; the Bcore proxy allowlist is
 * verified separately on the container device.
 */
public final class BinderSmoke {
    private static final String TAG = "VirtualShizukuSmoke";

    private BinderSmoke() {}

    interface EchoApi {
        String echo(String text, int number, boolean flag);
        PackageInfo info(PackageInfo value);
        String[] names();
        Object unsupported();
    }

    interface TableApi {
        void foo(int value);

        final class Stub {
            public static final int TRANSACTION_foo = 3;
        }
    }

    static boolean run(VirtualShizukuService service) throws Exception {
        boolean ok = codec() && table() && route(service);
        Log.i(TAG, "VIRTUALSHIZUKU_BINDER_SMOKE " + (ok ? "PASS" : "FAIL"));
        return ok;
    }

    private static boolean codec() throws Exception {
        Method echo = EchoApi.class.getMethod("echo", String.class, int.class, boolean.class);
        Parcel in = Parcel.obtain();
        try {
            in.writeString("hello");
            in.writeInt(7);
            in.writeInt(1);
            in.setDataPosition(0);
            Object[] args = AidlParcelCodec.readArguments(in, echo,
                    BinderSmoke.class.getClassLoader());
            if (!"hello".equals(args[0]) || !(args[1] instanceof Integer)
                    || ((Integer) args[1]) != 7 || !(args[2] instanceof Boolean)
                    || !((Boolean) args[2])) {
                Log.e(TAG, "echo args mismatch");
                return false;
            }
        } finally {
            in.recycle();
        }
        Method info = EchoApi.class.getMethod("info", PackageInfo.class);
        Method names = EchoApi.class.getMethod("names");
        Method unsupported = EchoApi.class.getMethod("unsupported");
        if (AidlParcelCodec.supports(unsupported)) return false;
        PackageInfo argValue = new PackageInfo();
        argValue.packageName = "com.example.arg";
        Parcel argParcel = Parcel.obtain();
        try {
            // AIDL marshals Parcelable arguments with writeTypedObject:
            // presence int followed by the Parcelable body (no class name).
            argParcel.writeInt(1);
            argValue.writeToParcel(argParcel, 0);
            argParcel.setDataPosition(0);
            Object[] arg = AidlParcelCodec.readArguments(argParcel, info,
                    BinderSmoke.class.getClassLoader());
            if (!(arg[0] instanceof PackageInfo)
                    || !"com.example.arg".equals(((PackageInfo) arg[0]).packageName)) {
                return false;
            }
        } finally {
            argParcel.recycle();
        }
        Parcel reply = Parcel.obtain();
        try {
            PackageInfo value = new PackageInfo();
            value.packageName = "com.example.a";
            AidlParcelCodec.writeReply(reply, info, value);
            reply.setDataPosition(0);
            reply.readException();
            // Reply Parcelable must use typed-object wire: presence int then
            // the body, which readTypedObject(CREATOR) understands.
            int present = reply.readInt();
            PackageInfo read = present == 0 ? null : PackageInfo.CREATOR.createFromParcel(reply);
            if (read == null || !"com.example.a".equals(read.packageName)) return false;
        } finally {
            reply.recycle();
        }
        // Null Parcelable arguments/returns must be encoded as presence 0.
        Parcel nullArgParcel = Parcel.obtain();
        try {
            nullArgParcel.writeInt(0);
            nullArgParcel.setDataPosition(0);
            Object[] arg = AidlParcelCodec.readArguments(nullArgParcel, info,
                    BinderSmoke.class.getClassLoader());
            if (arg[0] != null) return false;
        } finally {
            nullArgParcel.recycle();
        }
        Parcel nullReply = Parcel.obtain();
        try {
            AidlParcelCodec.writeReply(nullReply, info, null);
            nullReply.setDataPosition(0);
            nullReply.readException();
            if (nullReply.readInt() != 0) return false;
        } finally {
            nullReply.recycle();
        }
        Parcel arrayReply = Parcel.obtain();
        try {
            AidlParcelCodec.writeReply(arrayReply, names, new String[]{"a", "b"});
            arrayReply.setDataPosition(0);
            arrayReply.readException();
            String[] values = arrayReply.createStringArray();
            if (values == null || values.length != 2 || !"b".equals(values[1])) return false;
        } finally {
            arrayReply.recycle();
        }
        return true;
    }

    private static boolean table() {
        String descriptor = TableApi.class.getName();
        AidlTransactionTable.Entry entry = AidlTransactionTable.resolve(descriptor, 3);
        return entry != null && "foo".equals(entry.methodName)
                && entry.method != null && AidlTransactionTable.resolve(descriptor, 4) == null;
    }

    private static boolean route(VirtualShizukuService service) throws Exception {
        String descriptor = "dev.injectadb.smoke.IFake";
        final FakeTarget target = new FakeTarget(descriptor);
        PolicyEngine allowAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        RemoteTransactRouter router = new RemoteTransactRouter(allowAll);
        router.register(descriptor, Capability.SHELL_COMMANDS,
                new RemoteTransactRouter.Handler() {
                    @Override public boolean transact(String pkg, int code, Object data,
                                                      Object reply, int flags) {
                        return false;
                    }
                    @Override public boolean transact(String pkg, Object candidate, int code,
                                                      Object data, Object reply, int flags) {
                        if (candidate != target || code != 42) return false;
                        ((Parcel) reply).writeNoException();
                        ((Parcel) reply).writeInt(77);
                        return true;
                    }
                });
        service.setRouter(router);
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        Parcel inner = Parcel.obtain();
        try {
            data.writeInterfaceToken(ShizukuProtocol.DESCRIPTOR);
            data.writeStrongBinder(target);
            data.writeInt(42);
            data.writeInt(0);
            inner.writeInterfaceToken(descriptor);
            inner.writeInt(1);
            data.appendFrom(inner, 0, inner.dataSize());
            service.transact(ShizukuProtocol.TX_TRANSACT_REMOTE, data, reply, 0);
            reply.readException();
            if (reply.readInt() != 77) return false;
        } finally {
            inner.recycle();
            data.recycle();
            reply.recycle();
        }
        // A denied route must not fall through or return stale reply data.
        PolicyEngine denyAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.DENY; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        service.setRouter(new RemoteTransactRouter(denyAll));
        Parcel deniedData = Parcel.obtain();
        Parcel deniedReply = Parcel.obtain();
        try {
            deniedData.writeInterfaceToken(ShizukuProtocol.DESCRIPTOR);
            deniedData.writeStrongBinder(target);
            deniedData.writeInt(42);
            deniedData.writeInt(0);
            service.transact(ShizukuProtocol.TX_TRANSACT_REMOTE, deniedData, deniedReply, 0);
            try {
                deniedReply.readException();
                return false;
            } catch (SecurityException expected) {
                return true;
            }
        } finally {
            deniedData.recycle();
            deniedReply.recycle();
        }
    }

    private static final class FakeTarget extends Binder {
        private final String descriptor;

        FakeTarget(String descriptor) {
            this.descriptor = descriptor;
        }

        @Override public String getInterfaceDescriptor() {
            return descriptor;
        }
    }
}
