package top.niunaijun.blackboxa.virtualshizuku.binder;

import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import dev.injectadb.api.Capability;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.android.binder.AidlParcelCodec;
import dev.injectadb.virtualshizuku.android.binder.AidlTransactionTable;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TransactRemote handler that reuses PixelBox's existing virtual system-service
 * proxies. It only calls a proxy method when:
 * - the target is the exact known Bcore proxy class for the descriptor;
 * - the AIDL transaction code resolves to an explicitly allowlisted method;
 * - Bcore actually has an enabled hook for that method.
 *
 * A raw binder, a custom binder subclass, an unknown code, or an unhooked
 * method is never forwarded to the real system service.
 */
public final class VirtualProxyTransactHandler implements RemoteTransactRouter.Handler {
    private static final String PACKAGE_MANAGER_CLASS =
            "top.niunaijun.blackbox.fake.service.IPackageManagerProxy";
    private static final String METHOD_HOOK_CLASS =
            "top.niunaijun.blackbox.fake.hook.MethodHook";

    private static final class Config {
        final String proxyClass;
        final Map<String, Capability> methods;

        Config(String proxyClass, Map<String, Capability> methods) {
            this.proxyClass = proxyClass;
            this.methods = Collections.unmodifiableMap(methods);
        }
    }

    private static final Map<String, Config> CONFIGS;

    static {
        Map<String, Config> configs = new LinkedHashMap<>();
        Map<String, Capability> packageMethods = new LinkedHashMap<>();
        for (String method : new String[]{
                "getPackageInfo", "getApplicationInfo",
                "getInstalledPackages", "getInstalledApplications",
                "getPackagesForUid"}) {
            packageMethods.put(method, Capability.PACKAGE_VISIBILITY);
        }
        configs.put(RemoteTransactRouter.Descriptors.PACKAGE_MANAGER,
                new Config(PACKAGE_MANAGER_CLASS, packageMethods));
        CONFIGS = Collections.unmodifiableMap(configs);
    }

    @Override
    public boolean transact(String requestingPackage, int code,
                            Object data, Object reply, int flags) throws Exception {
        // Legacy descriptor-only route cannot identify the container proxy.
        return false;
    }

    @Override
    public Capability capability(String requestingPackage, Object target,
                                 int code, Object data) {
        Config config = configFor(target);
        if (config == null) return null;
        AidlTransactionTable.Entry entry = resolve(config, target, code);
        if (entry == null) return null;
        return config.methods.get(entry.methodName);
    }

    @Override
    public boolean transact(String requestingPackage, Object target, int code,
                            Object data, Object reply, int flags) throws Exception {
        if (!(target instanceof IBinder) || !(data instanceof Parcel)
                || !(reply instanceof Parcel)) {
            return false;
        }
        IBinder binder = (IBinder) target;
        String descriptor;
        try {
            descriptor = binder.getInterfaceDescriptor();
        } catch (RemoteException | RuntimeException e) {
            return false;
        }
        Config config = descriptor != null ? CONFIGS.get(descriptor) : null;
        if (config == null) return false;
        if (!config.proxyClass.equals(binder.getClass().getName())) {
            log("reject target class=" + binder.getClass().getName()
                    + " descriptor=" + descriptor);
            return false;
        }
        AidlTransactionTable.Entry entry = resolve(config, target, code);
        if (entry == null) {
            log("reject unresolved descriptor=" + descriptor + " code=" + code);
            return false;
        }
        if (!config.methods.containsKey(entry.methodName)) {
            log("reject method=" + entry.methodName + " code=" + code);
            return false;
        }
        Method method = entry.method;
        if (!AidlParcelCodec.supports(method)) {
            log("reject unsupported signature method=" + entry.methodName);
            return false;
        }
        if (!hasEnabledHook(binder, entry.methodName)) {
            log("reject no enabled hook method=" + entry.methodName);
            return false;
        }
        IInterface proxy;
        try {
            proxy = binder.queryLocalInterface(descriptor);
        } catch (RuntimeException e) {
            return false;
        }
        if (proxy == null || !entry.interfaceClass.isInstance(proxy)) {
            log("reject missing proxy interface method=" + entry.methodName);
            return false;
        }
        Parcel input = (Parcel) data;
        Parcel output = Parcel.obtain();
        try {
            input.enforceInterface(descriptor);
            Object[] args = AidlParcelCodec.readArguments(input, method,
                    VirtualProxyTransactHandler.class.getClassLoader());
            Object result;
            try {
                result = method.invoke(proxy, args);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                AidlParcelCodec.writeException(output, cause != null ? cause : e);
                append(reply, output);
                log("method threw method=" + entry.methodName
                        + " error=" + (cause != null ? cause.getClass().getName() : "null"));
                return true;
            } catch (Throwable e) {
                log("invoke failed method=" + entry.methodName
                        + " error=" + e.getClass().getName());
                return false;
            }
            AidlParcelCodec.writeReply(output, method, result);
            append(reply, output);
            log("handled descriptor=" + descriptor + " method=" + entry.methodName
                    + " code=" + code);
            return true;
        } catch (Throwable e) {
            log("codec failed method=" + entry.methodName
                    + " error=" + e.getClass().getName());
            return false;
        } finally {
            output.recycle();
        }
    }

    private static Config configFor(Object target) {
        if (!(target instanceof IBinder)) return null;
        IBinder binder = (IBinder) target;
        try {
            String descriptor = binder.getInterfaceDescriptor();
            Config config = descriptor != null ? CONFIGS.get(descriptor) : null;
            if (config == null || !config.proxyClass.equals(binder.getClass().getName())) {
                return null;
            }
            return config;
        } catch (Throwable t) {
            return null;
        }
    }

    private static AidlTransactionTable.Entry resolve(Config config, Object target, int code) {
        if (!(target instanceof IBinder)) return null;
        IBinder binder = (IBinder) target;
        try {
            String descriptor = binder.getInterfaceDescriptor();
            if (descriptor == null || !CONFIGS.containsKey(descriptor)) return null;
            AidlTransactionTable.Entry entry =
                    AidlTransactionTable.resolve(descriptor, code);
            if (entry == null || !config.methods.containsKey(entry.methodName)) return null;
            return entry;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasEnabledHook(Object target, String methodName) {
        try {
            Map<?, ?> hooks = hookMap(target);
            if (hooks == null) return false;
            Object hook = hooks.get(methodName);
            if (hook == null) return false;
            Class<?> hookClass = Class.forName(METHOD_HOOK_CLASS);
            Method isEnable = hookClass.getDeclaredMethod("isEnable");
            isEnable.setAccessible(true);
            Object enabled = isEnable.invoke(hook);
            return Boolean.TRUE.equals(enabled);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Map<?, ?> hookMap(Object target) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField("mMethodHookMap");
                field.setAccessible(true);
                Object value = field.get(target);
                return value instanceof Map ? (Map<?, ?>) value : null;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static void append(Object reply, Parcel output) {
        ((Parcel) reply).appendFrom(output, 0, output.dataSize());
    }

    private static void log(String message) {
        VirtualDiagnostics.log("binder " + message);
    }
}
