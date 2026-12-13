package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.text.TextUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.privacy.PrivacyConfig;
import top.niunaijun.blackbox.privacy.PrivacyRuntime;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Per-app Bluetooth name/address.
 *
 * <p>On Android 10+ {@code BluetoothAdapter.getName()/getAddress()} call
 * {@code IBluetoothManager} directly, so the system property / Build spoof is not enough. This
 * binder proxy answers with the app's fingerprint and also replaces the manager reference cached
 * in an already-created BluetoothAdapter.</p>
 */
public class IBluetoothManagerProxy extends BinderInvocationStub {

    public static final String TAG = "IBluetoothManagerProxy";
    private static final String SERVICE = "bluetooth_manager";

    public IBluetoothManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected Object getWho() {
        IBinder binder = BRServiceManager.get().getService(SERVICE);
        if (binder == null) return null;
        try {
            Class<?> stub = Class.forName("android.bluetooth.IBluetoothManager$Stub");
            Method asInterface = stub.getDeclaredMethod("asInterface", IBinder.class);
            asInterface.setAccessible(true);
            return asInterface.invoke(null, binder);
        } catch (Throwable t) {
            Slog.d(TAG, "Unable to obtain IBluetoothManager: " + t.getMessage());
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        if (proxyInvocation == null) return;
        replaceSystemService(SERVICE);
        patchCachedAdapter(proxyInvocation);
    }

    private static void patchCachedAdapter(Object managerProxy) {
        try {
            Class<?> adapterClass = Class.forName("android.bluetooth.BluetoothAdapter");
            Field adapterField = adapterClass.getDeclaredField("sAdapter");
            adapterField.setAccessible(true);
            Object adapter = adapterField.get(null);
            if (adapter == null) return;
            Field managerField = adapterClass.getDeclaredField("mManagerService");
            managerField.setAccessible(true);
            try {
                managerField.set(adapter, managerProxy);
            } catch (Throwable ignored) {
                Field modifiers = Field.class.getDeclaredField("modifiers");
                modifiers.setAccessible(true);
                modifiers.setInt(managerField,
                        managerField.getModifiers() & ~java.lang.reflect.Modifier.FINAL);
                managerField.set(adapter, managerProxy);
            }
        } catch (Throwable t) {
            Slog.d(TAG, "Unable to patch cached BluetoothAdapter: " + t.getMessage());
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getAddress")
    public static class GetAddress extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            PrivacyConfig config = PrivacyRuntime.policy();
            if (config.fingerprintSpoof && !TextUtils.isEmpty(config.btMac)) {
                return config.btMac;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getName")
    public static class GetName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            PrivacyConfig config = PrivacyRuntime.policy();
            if (config.fingerprintSpoof && !TextUtils.isEmpty(config.buildModel)) {
                return config.buildModel;
            }
            return method.invoke(who, args);
        }
    }
}
