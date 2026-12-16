package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Context;

import java.lang.reflect.Method;

import black.android.app.admin.BRIDevicePolicyManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;


public class IDevicePolicyManagerProxy extends BinderInvocationStub {
    public IDevicePolicyManagerProxy() {
        super(BRServiceManager.get().getService(Context.DEVICE_POLICY_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIDevicePolicyManagerStub.get().asInterface(BRServiceManager.get().getService(Context.DEVICE_POLICY_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getStorageEncryptionStatus")
    public static class GetStorageEncryptionStatus extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getDeviceOwnerComponent")
    public static class GetDeviceOwnerComponent extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName c = top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                    .toComponentName(top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                            .getDeviceOwnerComponent());
            return c != null ? c : new ComponentName("", "");
        }
    }

    @ProxyMethod("getDeviceOwnerName")
    public static class getDeviceOwnerName extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String owner = top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                    .getDeviceOwnerComponent();
            return owner != null
                    ? top.niunaijun.blackbox.utils.VirtualDevicePolicyStore.packageOf(owner)
                    : "BlackBox";
        }
    }

    @ProxyMethod("getProfileOwnerName")
    public static class getProfileOwnerName extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String owner = top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                    .getProfileOwnerComponent();
            return owner != null
                    ? top.niunaijun.blackbox.utils.VirtualDevicePolicyStore.packageOf(owner)
                    : "BlackBox";
        }
    }

    @ProxyMethod("isDeviceOwnerApp")
    public static class isDeviceOwnerApp extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String pkg = args.length > 0 && args[0] instanceof String ? (String) args[0] : null;
            return top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                    .isDeviceOwnerPackage(pkg);
        }
    }

    @ProxyMethod("isProfileOwnerApp")
    public static class isProfileOwnerApp extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String pkg = args.length > 0 && args[0] instanceof String ? (String) args[0] : null;
            return top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                    .isProfileOwnerPackage(pkg);
        }
    }

    @ProxyMethod("isAdminActive")
    public static class isAdminActive extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args.length > 0 && args[0] instanceof ComponentName) {
                ComponentName c = (ComponentName) args[0];
                return top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                        .isAdminActive(c.flattenToString());
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getActiveAdmins")
    public static class getActiveAdmins extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            java.util.List<ComponentName> list = new java.util.ArrayList<>();
            for (String owner : top.niunaijun.blackbox.utils.VirtualDevicePolicyStore
                    .getActiveAdmins()) {
                ComponentName c = ComponentName.unflattenFromString(owner);
                if (c != null) list.add(c);
            }
            return list;
        }
    }

    @ProxyMethod("isProvisioningAllowed")
    public static class isProvisioningAllowed extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // The caller package is often the virtual package name; the real
            // DevicePolicyManager rejects it with "Invalid package provided".
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("isDeviceProvisioned")
    public static class isDeviceProvisioned extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return true;
        }
    }
}
