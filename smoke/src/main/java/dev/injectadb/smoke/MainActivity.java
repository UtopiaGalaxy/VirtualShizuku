package dev.injectadb.smoke;

import android.app.Activity;
import android.os.Bundle;
import android.os.Parcel;
import android.util.Log;
import android.widget.TextView;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.android.ShizukuProtocol;
import dev.injectadb.virtualshizuku.android.VirtualShizukuService;

import java.util.Arrays;
import java.util.List;

/**
 * On-device smoke test: instantiates VirtualShizukuService in-process and
 * speaks the Shizuku wire protocol to it over real Binder Parcels.
 * Logs VIRTUALSHIZUKU_SMOKE PASS/FAIL for CI to grep from logcat.
 */
public class MainActivity extends Activity {
    private static final String TAG = "VirtualShizukuSmoke";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String result;
        try {
            result = runSmoke() ? "PASS" : "FAIL";
        } catch (Throwable t) {
            Log.e(TAG, "smoke crashed", t);
            result = "FAIL";
        }
        Log.i(TAG, "VIRTUALSHIZUKU_SMOKE " + result);
        TextView tv = new TextView(this);
        tv.setText("VirtualShizuku smoke: " + result);
        tv.setTextSize(24);
        setContentView(tv);
    }

    private boolean runSmoke() throws Exception {
        VirtualContainer container = new VirtualContainer() {
            public List<String> listVirtualPackages(String p) {
                return Arrays.asList("com.example.a", "com.example.b");
            }
            public boolean installPackage(String p, String apk) { return true; }
            public boolean setPackageFrozen(String p, String t, boolean f) { return true; }
            public boolean forceStop(String p, String t) { return true; }
            public boolean startActivity(String p, String t, String a) { return true; }
            public String topPackage() { return "com.example.a"; }
            public String resolveShellPath(String p, String path) { return path; }
        };
        PolicyEngine allowAll = new PolicyEngine() {
            public Decision check(String p, Capability c, String d) { return Decision.ALLOW; }
            public void audit(String p, Capability c, String d, Decision dec) {}
        };
        VirtualShell shell = new VirtualShell(container, allowAll, null);
        VirtualShizukuService.InMemoryPermissionStore store =
                new VirtualShizukuService.InMemoryPermissionStore();
        store.setGranted("dev.injectadb.smoke", true);
        VirtualShizukuService service = new VirtualShizukuService(shell, store, null, null);
        // Integration supplies the real process package. A spoofed
        // attachApplication package must not change grant identity.
        service.setPackageIdentity(() -> "dev.injectadb.smoke");

        attach(service, "com.example.spoofed");
        int version = transactInt(service, ShizukuProtocol.TX_GET_VERSION);
        int uid = transactInt(service, ShizukuProtocol.TX_GET_UID);
        Log.i(TAG, "getVersion=" + version + " getUid=" + uid);
        if (version != 13 || uid != 2000) return false;
        if (!BinderSmoke.run(service)) return false;

        // newProcess: pm list packages through the Virtual Shell
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ShizukuProtocol.DESCRIPTOR);
            data.writeStringArray(new String[]{"pm", "list", "packages"});
            data.writeStringArray(null);
            data.writeString(null);
            service.transact(ShizukuProtocol.TX_NEW_PROCESS, data, reply, 0);
            reply.readException();
            android.os.IBinder process = reply.readStrongBinder();
            if (process == null) return false;
            Parcel d2 = Parcel.obtain();
            Parcel r2 = Parcel.obtain();
            try {
                d2.writeInterfaceToken("moe.shizuku.server.IRemoteProcess");
                process.transact(4, d2, r2, 0); // waitFor
                r2.readException();
                int exit = r2.readInt();
                Log.i(TAG, "newProcess exit=" + exit);
                if (exit != 0) return false;
                // getInputStream must return a valid ParcelFileDescriptor in
                // AIDL writeTypedObject format (presence int + writeToParcel).
                Parcel d3 = Parcel.obtain();
                Parcel r3 = Parcel.obtain();
                try {
                    d3.writeInterfaceToken("moe.shizuku.server.IRemoteProcess");
                    process.transact(2, d3, r3, 0);
                    r3.readException();
                    android.os.ParcelFileDescriptor pfd = null;
                    if (r3.readInt() != 0) {
                        pfd = android.os.ParcelFileDescriptor.CREATOR.createFromParcel(r3);
                    }
                    if (pfd == null) {
                        Log.e(TAG, "newProcess getInputStream returned null PFD");
                        return false;
                    }
                    StringBuilder stdout = new StringBuilder();
                    try (java.io.InputStream in =
                                 new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
                        byte[] buf = new byte[256];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            stdout.append(new String(buf, 0, n, "UTF-8"));
                        }
                    }
                    Log.i(TAG, "newProcess stdout=" + stdout);
                    return stdout.toString().contains("package:com.example.a");
                } finally {
                    d3.recycle();
                    r3.recycle();
                }
            } finally {
                d2.recycle(); r2.recycle();
            }
        } finally {
            data.recycle(); reply.recycle();
        }
    }

    private void attach(VirtualShizukuService service, String claimedPackage) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ShizukuProtocol.DESCRIPTOR);
            data.writeStrongBinder(new android.os.Binder());
            Bundle args = new Bundle();
            args.putString(ShizukuProtocol.KEY_ATTACH_PACKAGE, claimedPackage);
            args.putInt(ShizukuProtocol.KEY_ATTACH_API_VERSION, 13);
            data.writeInt(1);
            args.writeToParcel(data, 0);
            service.transact(ShizukuProtocol.TX_ATTACH_APPLICATION, data, reply, 0);
            reply.readException();
        } finally {
            data.recycle(); reply.recycle();
        }
    }

    private int transactInt(VirtualShizukuService service, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ShizukuProtocol.DESCRIPTOR);
            service.transact(code, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } finally {
            data.recycle(); reply.recycle();
        }
    }
}
