package top.niunaijun.blackboxa.virtualshizuku;

import android.app.Application;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.util.Log;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.integration.PixelBlackboxContainer;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.agent.AgentCapabilities;
import dev.injectadb.virtualshizuku.android.BinderDelivery;
import dev.injectadb.virtualshizuku.android.VirtualShizukuService;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;
import dev.injectadb.virtualshizuku.userservice.UserServiceRegistry;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackboxa.virtualshizuku.binder.VirtualProxyTransactHandler;
import top.niunaijun.blackboxa.virtualshizuku.debug.RemoteDebugDeviceBridge;
import top.niunaijun.blackboxa.virtualshizuku.debug.VirtualDebugAgent;

import java.io.File;

/**
 * Wiring between PixelBox (develop / privacy branch) and VirtualShizuku.
 *
 * - One VirtualShizukuService binder for the container, delivered to each
 *   virtual app after its Application.onCreate via its ShizukuProvider.
 * - Permission grants persisted in a cross-process file in the container
 *   system dir; ungranted packages get a host-UI prompt
 *   (VirtualShizukuPermissionActivity).
 * - Policy: a package must hold the VirtualShizuku grant for any
 *   privileged capability; every decision is audited to logcat under
 *   tag VirtualShizukuAudit (privacy panel integration point).
 */
public final class VirtualShizukuManager {
    private static final String TAG = "VirtualShizuku";

    private static volatile VirtualShizukuManager instance;

    private final Context appContext;
    private final VirtualShizukuService service;
    private final java.util.Map<String, Application> applications =
            new java.util.concurrent.ConcurrentHashMap<>();

    private VirtualShizukuManager(Context context) {
        // During Application.attachBaseContext in virtual processes,
        // getApplicationContext() is still null; the base context works.
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
        VirtualDiagnostics.setSink(message ->
                Log.i("VShizukuDiag", "proc app " + message));
        try {
            VirtualDiagnostics.log("managerInit pkg=" + appContext.getPackageName()
                    + " hostPkg=" + BlackBoxCore.getHostPkg()
                    + " appPkg=" + BlackBoxCore.getAppPackageName()
                    + " pid=" + android.os.Process.myPid()
                    + " uid=" + android.os.Process.myUid()
                    + " debuggable=" + ((context.getApplicationInfo().flags
                            & ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                    + " apk=" + context.getApplicationInfo().sourceDir
                    + " cacheDir=" + appContext.getCacheDir()
                    + " filesDir=" + appContext.getFilesDir());
        } catch (Throwable t) {
            VirtualDiagnostics.log("managerInit log failed: " + t);
        }

        VirtualShizukuService.PermissionStore store = new VirtualShizukuService.PermissionStore() {
            @Override public boolean isGranted(String packageName) {
                return VirtualShizukuManager.this.isGranted(packageName);
            }
            @Override public void setGranted(String packageName, boolean granted) {
                VirtualShizukuManager.this.setGranted(packageName, granted);
            }
        };

        PolicyEngine policy = new PolicyEngine() {
            @Override public Decision check(String pkg, Capability cap, String detail) {
                return store.isGranted(pkg) ? Decision.ALLOW : Decision.DENY;
            }
            @Override public void audit(String pkg, Capability cap, String detail, Decision d) {
                Log.i("VirtualShizukuAudit", pkg + " " + cap + " " + d + " " + detail);
            }
        };

        PixelBlackboxContainer container = new PixelBlackboxContainer(BlackBoxCore.get(), 0);
        AgentCapabilities agent = new AgentCapabilities(
                new RemoteDebugDeviceBridge(), policy, null);
        VirtualShell shell = new VirtualShell(container, policy, agent,
                new File(top.niunaijun.blackbox.core.env.BEnvironment.getSystemDir(),
                        dev.injectadb.virtualshizuku.VirtualDeviceState.STATE_FILE_NAME));
        VirtualShellDefaults.seed(shell, appContext);
        this.service = new VirtualShizukuService(shell, store, this::promptPermission, null);
        RemoteTransactRouter router = new RemoteTransactRouter(policy);
        VirtualProxyTransactHandler proxyHandler =
                new VirtualProxyTransactHandler(shell);
        router.register(RemoteTransactRouter.Descriptors.PACKAGE_MANAGER,
                Capability.PACKAGE_VISIBILITY, proxyHandler);
        router.register(RemoteTransactRouter.Descriptors.APP_OPS,
                Capability.APP_OPS_READ, proxyHandler);
        router.register(RemoteTransactRouter.Descriptors.ACTIVITY_MANAGER,
                Capability.APP_SCHEDULING, proxyHandler);
        router.register(RemoteTransactRouter.Descriptors.WINDOW_MANAGER,
                Capability.SETTINGS_WRITE, proxyHandler);
        router.register(RemoteTransactRouter.Descriptors.INPUT_MANAGER,
                Capability.INPUT_INJECTION, proxyHandler);
        router.register(RemoteTransactRouter.Descriptors.CLIPBOARD,
                Capability.CLIPBOARD, proxyHandler);
        this.service.setRouter(router);
        this.service.setUserServiceRegistry(new UserServiceRegistry(userServiceHost()));
        // Warm the dedicated :vshizuku process in the background so the
        // first bindUserService from a virtual app does not pay the full
        // cold-start latency.
        try {
            Thread prewarm = new Thread(this::bindProcessService, "vshizuku-prewarm");
            prewarm.setDaemon(true);
            prewarm.start();
        } catch (Throwable ignored) {
        }
        // The service object lives in each virtual app's own process. Use
        // the container's real process package instead of the package name
        // supplied by attachApplication, so an app cannot attach under (and
        // inherit the grant of) another virtual app.
        this.service.setPackageIdentity(() -> {
            String pkg = BlackBoxCore.getAppPackageName();
            if (pkg == null || pkg.isEmpty()) return null;
            if (pkg.equals(BlackBoxCore.getHostPkg())) return null;
            return pkg;
        });
    }

    public static VirtualShizukuManager init(Context context) {
        if (android.os.Build.VERSION.SDK_INT < 23) {
            Log.i(TAG, "VirtualShizuku requires API 23+ (Android 6), skipping on "
                    + android.os.Build.VERSION.SDK_INT);
            return null;
        }
        if (instance == null) {
            synchronized (VirtualShizukuManager.class) {
                if (instance == null) {
                    instance = new VirtualShizukuManager(context);
                    BlackBoxCore.get().addAppLifecycleCallback(instance.lifecycleCallback());
                    String hostVersion = "?";
                    try {
                        android.content.pm.PackageInfo hostInfo =
                                instance.appContext.getPackageManager()
                                        .getPackageInfo(BlackBoxCore.getHostPkg(), 0);
                        if (hostInfo.versionName != null) {
                            hostVersion = hostInfo.versionName;
                        }
                    } catch (Throwable ignored) {
                    }
                    Log.i(TAG, "VirtualShizuku " + hostVersion + " initialized");
                }
            }
        }
        return instance;
    }

    public static VirtualShizukuManager get() {
        return instance;
    }

    public VirtualShizukuService service() {
        return service;
    }

    // ---- Shizuku-manager functionality (grant management UI) ----

    // Grants live in a file under the virtual system dir, not
    // SharedPreferences: in a virtual app process the host data dir is
    // redirected, so prefs written by the manager UI (host process) are
    // invisible to the service running in the app process. The file is
    // re-read on every check so grant/revoke applies cross-process.
    private static java.io.File grantsFile() {
        return new java.io.File(
                top.niunaijun.blackbox.core.env.BEnvironment.getSystemDir(),
                "virtual_shizuku_permissions.properties");
    }

    private static synchronized java.util.Properties loadGrants() {
        java.util.Properties props = new java.util.Properties();
        java.io.File file = grantsFile();
        if (file.isFile()) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                props.load(in);
            } catch (Throwable t) {
                Log.w(TAG, "load grants failed: " + t.getMessage());
            }
        }
        return props;
    }

    public boolean isGranted(String packageName) {
        return "true".equals(loadGrants().getProperty(packageName));
    }

    public synchronized void setGranted(String packageName, boolean granted) {
        java.util.Properties props = loadGrants();
        props.setProperty(packageName, Boolean.toString(granted));
        java.io.File file = grantsFile();
        try {
            java.io.File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            java.io.File tmp = new java.io.File(parent, file.getName() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                props.store(out, "VirtualShizuku grants");
            }
            if (!tmp.renameTo(file)) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                    props.store(out, "VirtualShizuku grants");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "save grants failed: " + t.getMessage());
        }
        Log.i("VirtualShizukuAudit", packageName + " grant set to " + granted);
    }

    public java.util.Set<String> grantedPackages() {
        java.util.Set<String> out = new java.util.HashSet<>();
        java.util.Properties props = loadGrants();
        for (String name : props.stringPropertyNames()) {
            if ("true".equals(props.getProperty(name))) out.add(name);
        }
        return out;
    }

    /** A virtual app that can use Shizuku: declares ShizukuProvider or the API permission. */
    public static final class ShizukuApp {
        public final String packageName;
        public final String label;
        public final int userId;
        public final android.content.pm.ApplicationInfo applicationInfo;
        ShizukuApp(String p, String l, int u,
                   android.content.pm.ApplicationInfo info) {
            packageName = p; label = l; userId = u; applicationInfo = info;
        }
    }

    public java.util.List<ShizukuApp> listShizukuApps() {
        java.util.List<ShizukuApp> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int flags = android.content.pm.PackageManager.GET_PROVIDERS
                | android.content.pm.PackageManager.GET_PERMISSIONS;
        for (int userId = 0; userId < 10; userId++) {
            java.util.List<android.content.pm.PackageInfo> packages;
            try {
                packages = BlackBoxCore.getBPackageManager().getInstalledPackages(flags, userId);
            } catch (Throwable t) {
                break;
            }
            if (packages == null || packages.isEmpty()) {
                if (userId > 0) break; else continue;
            }
            for (android.content.pm.PackageInfo pi : packages) {
                if (!usesShizuku(pi) || !seen.add(pi.packageName)) continue;
                String label = pi.packageName;
                try {
                    if (pi.applicationInfo != null) {
                        label = String.valueOf(pi.applicationInfo.loadLabel(appContext.getPackageManager()));
                    }
                } catch (Throwable ignored) {}
                out.add(new ShizukuApp(pi.packageName, label, userId, pi.applicationInfo));
            }
        }
        // Granted packages that detection missed still show up for revoking.
        for (String pkg : grantedPackages()) {
            if (seen.add(pkg)) out.add(new ShizukuApp(pkg, pkg, 0, null));
        }
        java.util.Collections.sort(out, (a, b) -> a.label.compareToIgnoreCase(b.label));
        return out;
    }

    private static boolean usesShizuku(android.content.pm.PackageInfo pi) {
        if (pi.providers != null) {
            for (android.content.pm.ProviderInfo provider : pi.providers) {
                if (provider.authority != null
                        && provider.authority.equals(pi.packageName + ".shizuku")) return true;
                if ("rikka.shizuku.ShizukuProvider".equals(provider.name)) return true;
            }
        }
        if (pi.requestedPermissions != null) {
            for (String perm : pi.requestedPermissions) {
                if ("moe.shizuku.manager.permission.API_V23".equals(perm)) return true;
            }
        }
        return false;
    }

    private AppLifecycleCallback lifecycleCallback() {
        return new AppLifecycleCallback() {
            @Override
            public void beforeApplicationOnCreate(String packageName, String processName,
                                                  Application application, int userId) {
                // Real Shizuku delivers as the process starts; apps often
                // check pingBinder() in Application.onCreate, so deliver
                // before it runs.
                deliver(packageName, processName, application);
            }

            @Override
            public void afterApplicationOnCreate(String packageName, String processName,
                                                 Application application, int userId) {
                // Retry in case the client library was not ready earlier.
                deliver(packageName, processName, application);
            }

            @Override
            public void onActivityResumed(Activity activity) {
                try {
                    VirtualDebugAgent.onActivityResumed(activity);
                } catch (Throwable t) {
                    Log.w(TAG, "debug agent resume failed: " + t.getMessage());
                }
            }

            private void deliver(String packageName, String processName, Application application) {
                if (packageName == null || application == null) return;
                applications.put(packageName, application);
                try {
                    if (!packageName.equals(BlackBoxCore.getHostPkg())) {
                        VirtualDebugAgent.start(packageName, processName, application);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "debug agent start failed: " + t.getMessage());
                }
                boolean delivered = BinderDelivery.deliver(application, packageName, service);
                Log.d(TAG, "binder delivery to " + packageName + " (" + processName + "): " + delivered);
            }
        };
    }

    /**
     * Option 5: UserService runs in the dedicated :vshizuku process
     * (VirtualShizukuProcessService), reached over Binder from here.
     */
    private volatile android.os.IBinder processBinder;

    private android.os.IBinder bindProcessService() {
        if (processBinder != null && processBinder.isBinderAlive()) return processBinder;
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        android.content.ServiceConnection connection = new android.content.ServiceConnection() {
            @Override public void onServiceConnected(android.content.ComponentName name,
                                                     android.os.IBinder service) {
                processBinder = service;
                latch.countDown();
            }
            @Override public void onServiceDisconnected(android.content.ComponentName name) {
                processBinder = null;
            }
        };
        Context host = BlackBoxCore.getContext();
        Intent intent = new Intent(host, VirtualShizukuProcessService.class);
        boolean bound = host.bindService(intent, connection, Context.BIND_AUTO_CREATE);
        if (!bound) {
            Log.w(TAG, "bind :vshizuku process service failed");
            return null;
        }
        try {
            // Cold start of the dedicated process can take well over 10s
              // on older devices (Bcore + shim installation). Blocking here
              // is safe: the client's own bindUserService timeout starts only
              // after this binder call returns.
            latch.await(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {}
        return processBinder;
    }

    private UserServiceRegistry.Host userServiceHost() {
        return new UserServiceRegistry.Host() {
            @Override public Object start(UserServiceRegistry.Args args) throws Exception {
                android.os.IBinder process = bindProcessService();
                if (process == null) return null;
                android.os.Parcel data = android.os.Parcel.obtain();
                android.os.Parcel reply = android.os.Parcel.obtain();
                try {
                    data.writeInterfaceToken("dev.injectadb.VirtualShizukuProcess");
                    Bundle bundle = userServiceBundle(args);
                    data.writeInt(1);
                    bundle.writeToParcel(data, 0);
                    process.transact(VirtualShizukuProcessService.TX_START_USER_SERVICE,
                            data, reply, 0);
                    reply.readException();
                    if (reply.readInt() == 0) return null;
                    return reply.readStrongBinder();
                } finally {
                    data.recycle();
                    reply.recycle();
                }
            }

            @Override public void destroy(UserServiceRegistry.Args args, Object binder) {
                Log.i(TAG, "removeUserService " + args.packageName + " " + args.className);
                android.os.IBinder process = processBinder;
                if (process == null || !process.isBinderAlive()) {
                    // Process already died (for example because another
                    // UserService called exitProcess). Do not cold-start a
                    // new dedicated process just to destroy a dead service.
                    return;
                }
                android.os.Parcel data = android.os.Parcel.obtain();
                android.os.Parcel reply = android.os.Parcel.obtain();
                try {
                    data.writeInterfaceToken("dev.injectadb.VirtualShizukuProcess");
                    Bundle bundle = userServiceBundle(args);
                    data.writeInt(1);
                    bundle.writeToParcel(data, 0);
                    process.transact(VirtualShizukuProcessService.TX_DESTROY_USER_SERVICE,
                            data, reply, 0);
                    reply.readException();
                } catch (Throwable t) {
                    Log.w(TAG, "destroy user service failed: " + t.getMessage());
                } finally {
                    data.recycle();
                    reply.recycle();
                }
            }
        };
    }

    private static Bundle userServiceBundle(UserServiceRegistry.Args args) {
        Bundle bundle = new Bundle();
        bundle.putString("package", args.packageName);
        bundle.putString("class", args.className);
        bundle.putString("tag", args.tag);
        bundle.putInt("version", args.versionCode);
        bundle.putBoolean("daemon", args.daemon);
        return bundle;
    }

    private void promptPermission(String packageName, int requestCode) {
        Intent intent = new Intent(appContext, VirtualShizukuPermissionActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(VirtualShizukuPermissionActivity.EXTRA_PACKAGE, packageName);
        intent.putExtra(VirtualShizukuPermissionActivity.EXTRA_REQUEST_CODE, requestCode);
        appContext.startActivity(intent);
    }

    /** Called by the permission activity with the user's decision. */
    public void onPermissionDecision(String packageName, int requestCode, boolean allowed) {
        service.onPermissionDecision(packageName, requestCode, allowed);
    }
}
