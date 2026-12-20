package top.niunaijun.blackboxa.virtualshizuku.binder;

import android.content.ClipData;
import android.content.ClipDescription;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import dev.injectadb.api.Capability;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.android.binder.AidlParcelCodec;
import dev.injectadb.virtualshizuku.android.binder.AidlTransactionTable;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter.Descriptors;
import dev.injectadb.virtualshizuku.service.VirtualBinderOperations;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * TransactRemote handler that serves privileged Binder methods from the
 * virtual container state.
 *
 * <p>Two paths exist:</p>
 * <ul>
 *   <li><b>Direct</b> methods are handled by {@link VirtualBinderOperations}
 *   for any target IBinder whose interface descriptor matches a registered
 *   descriptor. The target binder is never invoked or forwarded to.</li>
 *   <li><b>Proxy read</b> methods keep the original PixelBox behavior: the
 *   target must be the exact Bcore system-service proxy class, the method
 *   must be allowlisted, and Bcore must have an enabled hook for it. The
 *   method is invoked on the proxy interface returned by
 *   {@code queryLocalInterface}, never on the base binder.</li>
 * </ul>
 *
 * <p>Any unknown descriptor, unresolved code, unsupported signature or
 * unhooked proxy method returns false so the service emits an explicit
 * Binder failure instead of touching the real system service.</p>
 */
public final class VirtualProxyTransactHandler implements RemoteTransactRouter.Handler {
    private static final String PACKAGE_MANAGER_CLASS =
            "top.niunaijun.blackbox.fake.service.IPackageManagerProxy";
    private static final String APP_OPS_CLASS =
            "top.niunaijun.blackbox.fake.service.IAppOpsManagerProxy";
    private static final String METHOD_HOOK_CLASS =
            "top.niunaijun.blackbox.fake.hook.MethodHook";
    private static final String CLIPBOARD_LABEL = "VirtualShizuku clipboard";

    private static final Set<String> DIRECT_DESCRIPTORS =
            Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
                    Descriptors.PACKAGE_MANAGER,
                    Descriptors.ACTIVITY_MANAGER,
                    Descriptors.WINDOW_MANAGER,
                    Descriptors.INPUT_MANAGER,
                    Descriptors.CLIPBOARD,
                    Descriptors.APP_OPS)));

    private static final class Config {
        final String proxyClass;
        final Map<String, Capability> methods;

        Config(String proxyClass, Map<String, Capability> methods) {
            this.proxyClass = proxyClass;
            this.methods = Collections.unmodifiableMap(methods);
        }
    }

    /** Only existing Bcore-proxied read paths keep the exact-class requirement. */
    private static final Map<String, Config> PROXY_CONFIGS;

    static {
        Map<String, Config> configs = new LinkedHashMap<>();
        Map<String, Capability> packageMethods = new LinkedHashMap<>();
        for (String method : new String[]{
                "getPackageInfo", "getApplicationInfo",
                "getInstalledPackages", "getInstalledApplications",
                "getPackagesForUid"}) {
            packageMethods.put(method, Capability.PACKAGE_VISIBILITY);
        }
        configs.put(Descriptors.PACKAGE_MANAGER,
                new Config(PACKAGE_MANAGER_CLASS, packageMethods));
        // AppOps read checks stay on the Bcore proxy path. noteOperation and
        // the write methods are served directly by VirtualBinderOperations.
        Map<String, Capability> appOpsMethods = new LinkedHashMap<>();
        for (String method : new String[]{
                "checkPackage", "checkOperation", "checkOpNoThrow"}) {
            appOpsMethods.put(method, Capability.APP_OPS_READ);
        }
        configs.put(Descriptors.APP_OPS,
                new Config(APP_OPS_CLASS, appOpsMethods));
        PROXY_CONFIGS = Collections.unmodifiableMap(configs);
    }

    private final VirtualBinderOperations operations;

    public VirtualProxyTransactHandler(VirtualShell shell) {
        VirtualSystemServices services = shell != null ? shell.services() : null;
        VirtualShell.DeviceSink device = shell != null ? shell.deviceSink() : null;
        this.operations = new VirtualBinderOperations(services, device, opNameResolver());
    }

    /** Shared operations layer (exposed for diagnostics/tests). */
    public VirtualBinderOperations operations() {
        return operations;
    }

    private static VirtualBinderOperations.OpNameResolver opNameResolver() {
        try {
            final Method opToPublicName = Class.forName("android.app.AppOpsManager")
                    .getMethod("opToPublicName", int.class);
            return code -> {
                try {
                    Object name = opToPublicName.invoke(null, code);
                    return name instanceof String ? (String) name : null;
                } catch (Throwable t) {
                    return null;
                }
            };
        } catch (Throwable t) {
            VirtualDiagnostics.log("binder op name resolver unavailable: " + t);
            return code -> null;
        }
    }

    @Override
    public boolean transact(String requestingPackage, int code,
                            Object data, Object reply, int flags) throws Exception {
        // Legacy descriptor-only route cannot identify the target binder.
        return false;
    }

    @Override
    public Capability capability(String requestingPackage, Object target,
                                 int code, Object data) {
        if (!(target instanceof IBinder)) return null;
        String descriptor = descriptorOf((IBinder) target);
        if (descriptor == null || !DIRECT_DESCRIPTORS.contains(descriptor)) return null;
        AidlTransactionTable.Entry entry = AidlTransactionTable.resolve(descriptor, code);
        if (entry == null || entry.methodName == null) return null;
        Capability direct = operations.capabilityFor(descriptor, entry.methodName);
        if (direct != null) return direct;
        Config config = PROXY_CONFIGS.get(descriptor);
        return config != null ? config.methods.get(entry.methodName) : null;
    }

    @Override
    public boolean transact(String requestingPackage, Object target, int code,
                            Object data, Object reply, int flags) throws Exception {
        if (!(target instanceof IBinder) || !(data instanceof Parcel)
                || !(reply instanceof Parcel)) {
            return false;
        }
        IBinder binder = (IBinder) target;
        String descriptor = descriptorOf(binder);
        if (descriptor == null || !DIRECT_DESCRIPTORS.contains(descriptor)) return false;
        AidlTransactionTable.Entry entry = AidlTransactionTable.resolve(descriptor, code);
        if (entry == null || entry.methodName == null) {
            log("reject unresolved descriptor=" + descriptor + " code=" + code);
            return false;
        }
        String methodName = entry.methodName;
        if (operations.capabilityFor(descriptor, methodName) != null) {
            return handleDirect(requestingPackage, descriptor, code, entry, data, reply);
        }
        Config config = PROXY_CONFIGS.get(descriptor);
        if (config == null || !config.methods.containsKey(methodName)) {
            log("reject method=" + methodName + " code=" + code + " descriptor=" + descriptor);
            return false;
        }
        return handleProxy(requestingPackage, descriptor, code, entry, config,
                binder, data, reply, flags);
    }

    private boolean handleDirect(String requestingPackage, String descriptor, int code,
                                 AidlTransactionTable.Entry entry, Object data,
                                 Object reply) {
        Method method = entry.method;
        if (!AidlParcelCodec.supports(method)) {
            log("reject unsupported direct signature method=" + entry.methodName);
            return false;
        }
        Parcel input = (Parcel) data;
        Parcel output = Parcel.obtain();
        try {
            input.enforceInterface(descriptor);
            Object[] args = AidlParcelCodec.readArguments(input, method,
                    VirtualProxyTransactHandler.class.getClassLoader());
            VirtualBinderOperations.Result result = operations.handle(
                    requestingPackage, descriptor, entry.methodName, args);
            if (!result.handled) {
                log("reject unhandled method=" + entry.methodName);
                return false;
            }
            if (result.error != null) {
                AidlParcelCodec.writeException(output, result.error);
                append(reply, output);
                log("method threw method=" + entry.methodName + " code=" + code
                        + " error=" + result.error.getClass().getName());
                return true;
            }
            Object value = adaptResult(descriptor, entry.methodName, result.value);
            AidlParcelCodec.writeReply(output, method, value);
            append(reply, output);
            log("handled descriptor=" + descriptor + " method=" + entry.methodName
                    + " code=" + code);
            return true;
        } catch (Throwable e) {
            log("direct failed method=" + entry.methodName
                    + " error=" + e.getClass().getName());
            return false;
        } finally {
            output.recycle();
        }
    }

    /**
     * Pure operations return clipboard text; the Android handler wraps it into
     * the Parcelable types AIDL clients expect.
     */
    private static Object adaptResult(String descriptor, String methodName, Object value) {
        if (Descriptors.CLIPBOARD.equals(descriptor)) {
            String text = value instanceof String ? (String) value : null;
            if ("getPrimaryClip".equals(methodName)) {
                return text == null || text.isEmpty()
                        ? null : ClipData.newPlainText(CLIPBOARD_LABEL, text);
            }
            if ("getPrimaryClipDescription".equals(methodName)) {
                return text == null || text.isEmpty() ? null
                        : new ClipDescription(CLIPBOARD_LABEL,
                                new String[]{"text/plain"});
            }
        }
        return value;
    }

    private boolean handleProxy(String requestingPackage, String descriptor, int code,
                                AidlTransactionTable.Entry entry, Config config,
                                IBinder binder, Object data, Object reply, int flags) {
        if (!config.proxyClass.equals(binder.getClass().getName())) {
            log("reject target class=" + binder.getClass().getName()
                    + " descriptor=" + descriptor);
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
            log("proxy codec failed method=" + entry.methodName
                    + " error=" + e.getClass().getName());
            return false;
        } finally {
            output.recycle();
        }
    }

    private static String descriptorOf(IBinder binder) {
        try {
            return binder.getInterfaceDescriptor();
        } catch (RemoteException | RuntimeException e) {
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
