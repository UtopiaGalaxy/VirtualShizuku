package dev.injectadb.virtualshizuku.android;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

import moe.shizuku.api.BinderContainer;

/**
 * Delivers the VirtualShizuku binder to a virtual app the same way the real
 * Shizuku server does: a ContentProvider.call("sendBinder") to the app's
 * {@code <package>.shizuku} authority, with the binder wrapped in a
 * BinderContainer parcelable. Inside PixelBox this call must be routed by
 * the container's provider proxy to the virtual app's provider.
 *
 * Apps that do not declare ShizukuProvider simply fail delivery, which is
 * the correct outcome: they cannot use Shizuku anyway.
 */
public final class BinderDelivery {
    private BinderDelivery() {}

    public static boolean deliver(Context context, String virtualPackage, IBinder serviceBinder) {
        // Direct in-process delivery first: we are injected into the app
        // process, and the provider-call path can return a non-null reply
        // without the binder ever reaching the client library.
        if (deliverDirect(context, virtualPackage, serviceBinder)) {
            android.util.Log.d("VirtualShizuku", "delivered direct to " + virtualPackage);
            return true;
        }
        if (deliverViaDexScan(context, virtualPackage, serviceBinder)) {
            android.util.Log.d("VirtualShizuku", "delivered via dex scan to " + virtualPackage);
            return true;
        }
        if (deliverViaProviderInstance(context, virtualPackage, serviceBinder)) {
            android.util.Log.d("VirtualShizuku", "delivered via provider instance to " + virtualPackage);
            return true;
        }
        Bundle extras = new Bundle();
        extras.putParcelable(ShizukuProtocol.EXTRA_BINDER, new BinderContainer(serviceBinder));
        try {
            Bundle reply = context.getContentResolver().call(
                    Uri.parse("content://" + virtualPackage + ".shizuku"),
                    ShizukuProtocol.PROVIDER_METHOD_SEND_BINDER, null, extras);
            android.util.Log.d("VirtualShizuku", "provider call reply=" + reply + " for " + virtualPackage);
            if (reply != null) return true;
        } catch (Throwable ignored) {
        }
        return deliverDirect(context, virtualPackage, serviceBinder);
    }

    /**
     * In-process fallback. PixelBox's provider proxy returns null when the
     * provider lives in the caller's own process (the normal case: the
     * ShizukuProvider is in the app's main process and so are we), so the
     * ContentResolver.call path can never deliver there. We are injected
     * into that same process, so hand the binder to the Shizuku client
     * library directly, exactly as ShizukuProvider.handleSendBinder would.
     */
    public static boolean deliverDirect(Context context, String virtualPackage, IBinder serviceBinder) {
        try {
            Class<?> shizuku = Class.forName("rikka.shizuku.Shizuku", true,
                    context.getClassLoader());
            java.lang.reflect.Method ping = shizuku.getMethod("pingBinder");
            if (Boolean.TRUE.equals(ping.invoke(null))) return true;
            shizuku.getMethod("onBinderReceived", IBinder.class, String.class)
                    .invoke(null, serviceBinder, virtualPackage);
            return Boolean.TRUE.equals(ping.invoke(null));
        } catch (Throwable t) {
            android.util.Log.d("VirtualShizuku", "direct delivery failed for "
                    + virtualPackage + ": " + t);
            return false;
        }
    }

    /**
     * Some apps obfuscate/rename the Shizuku client class, so reflective
     * onBinderReceived fails. Their ShizukuProvider class name is in the
     * manifest though: instantiate it and call sendBinder directly, which
     * is exactly what the real server triggers cross-process.
     */
    public static boolean deliverViaProviderInstance(Context context, String virtualPackage,
                                                     IBinder serviceBinder) {
        try {
            android.content.pm.ProviderInfo info = context.getPackageManager()
                    .resolveContentProvider(virtualPackage + ".shizuku", 0);
            if (info == null || info.name == null) return false;
            Class<?> clazz = Class.forName(info.name, true, context.getClassLoader());
            Object provider = clazz.getDeclaredConstructor().newInstance();
            clazz.getMethod("attachInfo", Context.class, android.content.pm.ProviderInfo.class)
                    .invoke(provider, context, info);
            Bundle extras = new Bundle();
            extras.putParcelable(ShizukuProtocol.EXTRA_BINDER, new BinderContainer(serviceBinder));
            Object reply = clazz.getMethod("call", String.class, String.class, Bundle.class)
                    .invoke(provider, ShizukuProtocol.PROVIDER_METHOD_SEND_BINDER, null, extras);
            return reply != null;
        } catch (Throwable t) {
            Throwable cause = t;
            while (cause.getCause() != null) cause = cause.getCause();
            android.util.Log.d("VirtualShizuku", "provider-instance delivery failed for "
                    + virtualPackage + ": " + cause);
            return false;
        }
    }

    /**
     * Last resort for R8-obfuscated clients: scan the app dex for the
     * class declaring static onBinderReceived(IBinder, String) — the
     * Shizuku client entry point — whatever it was renamed to.
     */
    public static boolean deliverViaDexScan(Context context, String virtualPackage,
                                            IBinder serviceBinder) {
        try {
            String sourceDir = context.getApplicationInfo().sourceDir;
            dalvik.system.DexFile dex = new dalvik.system.DexFile(sourceDir);
            java.util.Enumeration<String> entries = dex.entries();
            int scanned = 0;
            while (entries.hasMoreElements() && scanned < 30000) {
                String name = entries.nextElement();
                scanned++;
                if (name.startsWith("android.") || name.startsWith("java.")
                        || name.startsWith("kotlin.") || name.startsWith("androidx.")) continue;
                Class<?> clazz;
                try {
                    clazz = Class.forName(name, false, context.getClassLoader());
                } catch (Throwable t) {
                    continue;
                }
                try {
                    java.lang.reflect.Method m = clazz.getDeclaredMethod(
                            "onBinderReceived", IBinder.class, String.class);
                    if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                    m.setAccessible(true);
                    m.invoke(null, serviceBinder, virtualPackage);
                    android.util.Log.d("VirtualShizuku", "dex scan found client class "
                            + name + " for " + virtualPackage);
                    return true;
                } catch (NoSuchMethodException ignored) {
                }
            }
            dex.close();
        } catch (Throwable t) {
            android.util.Log.d("VirtualShizuku", "dex scan failed for " + virtualPackage + ": " + t);
        }
        return false;
    }
}
