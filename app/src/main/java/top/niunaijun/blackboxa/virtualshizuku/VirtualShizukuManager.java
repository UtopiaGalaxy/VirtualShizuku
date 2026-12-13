package top.niunaijun.blackboxa.virtualshizuku;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import dev.injectadb.api.Capability;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.virtualshizuku.VirtualShell;
import dev.injectadb.virtualshizuku.android.BinderDelivery;
import dev.injectadb.virtualshizuku.android.VirtualShizukuService;
import dev.injectadb.virtualshizuku.router.RemoteTransactRouter;
import dev.injectadb.virtualshizuku.userservice.UserServiceRegistry;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;

/**
 * Wiring between PixelBox (develop / privacy branch) and VirtualShizuku.
 *
 * - One VirtualShizukuService binder for the container, delivered to each
 *   virtual app after its Application.onCreate via its ShizukuProvider.
 * - Permission grants persisted in SharedPreferences; ungranted packages
 *   get a host-UI prompt (VirtualShizukuPermissionActivity).
 * - Policy: a package must hold the VirtualShizuku grant for any
 *   privileged capability; every decision is audited to logcat under
 *   tag VirtualShizukuAudit (privacy panel integration point).
 */
public final class VirtualShizukuManager {
    private static final String TAG = "VirtualShizuku";
    private static final String PREFS = "virtual_shizuku_permissions";

    private static volatile VirtualShizukuManager instance;

    private final Context appContext;
    private final VirtualShizukuService service;
    private final SharedPreferences prefs;

    private VirtualShizukuManager(Context context) {
        // During Application.attachBaseContext in virtual processes,
        // getApplicationContext() is still null; the base context works.
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
        this.prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        VirtualShizukuService.PermissionStore store = new VirtualShizukuService.PermissionStore() {
            @Override public boolean isGranted(String packageName) {
                return prefs.getBoolean(packageName, false);
            }
            @Override public void setGranted(String packageName, boolean granted) {
                prefs.edit().putBoolean(packageName, granted).apply();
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
        VirtualShell shell = new VirtualShell(container, policy, null);
        this.service = new VirtualShizukuService(shell, store, this::promptPermission, null);
        this.service.setRouter(new RemoteTransactRouter(policy));
        // UserService host (loading service classes in container processes)
        // is the next integration step; registry stays unset until then,
        // so addUserService honestly reports not-running.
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
                    Log.i(TAG, "VirtualShizuku initialized");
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

    public boolean isGranted(String packageName) {
        return prefs.getBoolean(packageName, false);
    }

    public void setGranted(String packageName, boolean granted) {
        prefs.edit().putBoolean(packageName, granted).apply();
        Log.i("VirtualShizukuAudit", packageName + " grant set to " + granted + " via manager UI");
    }

    public java.util.Set<String> grantedPackages() {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (Boolean.TRUE.equals(e.getValue())) out.add(e.getKey());
        }
        return out;
    }

    /** A virtual app that can use Shizuku: declares ShizukuProvider or the API permission. */
    public static final class ShizukuApp {
        public final String packageName;
        public final String label;
        public final int userId;
        ShizukuApp(String p, String l, int u) { packageName = p; label = l; userId = u; }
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
                out.add(new ShizukuApp(pi.packageName, label, userId));
            }
        }
        // Granted packages that detection missed still show up for revoking.
        for (String pkg : grantedPackages()) {
            if (seen.add(pkg)) out.add(new ShizukuApp(pkg, pkg, 0));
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

            private void deliver(String packageName, String processName, Application application) {
                if (packageName == null || application == null) return;
                boolean delivered = BinderDelivery.deliver(application, packageName, service);
                Log.d(TAG, "binder delivery to " + packageName + " (" + processName + "): " + delivered);
            }
        };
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
