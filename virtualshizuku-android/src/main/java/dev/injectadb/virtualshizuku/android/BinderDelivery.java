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
            android.os.Parcelable container = makeAppBinderContainer(context, serviceBinder);
            extras.putParcelable(ShizukuProtocol.EXTRA_BINDER,
                    container != null ? container : new BinderContainer(serviceBinder));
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
            java.util.List<String> classNames = listAppDexClasses(context);
            int scanned = 0;
            for (String name : classNames) {
                if (scanned >= 30000) break;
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
        } catch (Throwable t) {
            android.util.Log.d("VirtualShizuku", "dex scan failed for " + virtualPackage + ": " + t);
        }
        return false;
    }

    /**
     * R8 renames BinderContainer too (e.g. p5.a), so handing the provider
     * our own BinderContainer class fails its cast. Find the app's own
     * container class in its dex — a Parcelable with a single IBinder
     * field — instantiate it and set the binder.
     */
    private static android.os.Parcelable makeAppBinderContainer(Context context,
                                                                IBinder serviceBinder) {
        try {
            java.util.List<String> classNames = listAppDexClasses(context);
            // Exact name via the app's own classloader first, but only when
            // the app itself actually ships moe.shizuku.api.BinderContainer.
            // Resolving the name through a parent class loader can return
            // the engine's own copy; passing that instance to the app's
            // provider then fails its cast to the app's (possibly renamed)
            // class. In that case fall through to the scan below.
            try {
                if (classNames.contains("moe.shizuku.api.BinderContainer")) {
                    Class<?> exact = Class.forName("moe.shizuku.api.BinderContainer",
                            false, context.getClassLoader());
                    Object instance;
                    try {
                        instance = exact.getDeclaredConstructor(IBinder.class)
                                .newInstance(serviceBinder);
                    } catch (NoSuchMethodException e) {
                        instance = exact.getDeclaredConstructor().newInstance();
                        for (java.lang.reflect.Field f : exact.getDeclaredFields()) {
                            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                            if (IBinder.class.isAssignableFrom(f.getType())) {
                                f.setAccessible(true);
                                f.set(instance, serviceBinder);
                            }
                        }
                    }
                    android.util.Log.d("VirtualShizuku",
                            "app BinderContainer class: moe.shizuku.api.BinderContainer (exact)");
                    return (android.os.Parcelable) instance;
                }
            } catch (Throwable t) {
                android.util.Log.d("VirtualShizuku", "exact BinderContainer lookup: " + t);
            }
            int scanned = 0;
            for (String name : classNames) {
                scanned++;
                if (name.startsWith("android.") || name.startsWith("java.")
                        || name.startsWith("kotlin.") || name.startsWith("androidx.")) continue;
                Class<?> clazz;
                try {
                    clazz = Class.forName(name, false, context.getClassLoader());
                } catch (Throwable t) {
                    continue;
                }
                if (!android.os.Parcelable.class.isAssignableFrom(clazz)) continue;
                java.lang.reflect.Field binderField = null;
                int fieldCount = 0;
                for (java.lang.reflect.Field f : clazz.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    fieldCount++;
                    if (IBinder.class.isAssignableFrom(f.getType())) binderField = f;
                }
                if (binderField == null) continue;
                if (fieldCount > 2) {
                    android.util.Log.d("VirtualShizuku", "BinderContainer candidate "
                            + name + " fields=" + fieldCount);
                    continue;
                }
                try {
                    Object instance;
                    try {
                        instance = clazz.getDeclaredConstructor().newInstance();
                    } catch (NoSuchMethodException e) {
                        instance = clazz.getDeclaredConstructor(IBinder.class)
                                .newInstance(serviceBinder);
                    }
                    binderField.setAccessible(true);
                    binderField.set(instance, serviceBinder);
                    android.util.Log.d("VirtualShizuku", "app BinderContainer class: " + name);
                    return (android.os.Parcelable) instance;
                } catch (Throwable ignored) {
                }
            }
            android.util.Log.d("VirtualShizuku", "BinderContainer scan found none, scanned="
                    + scanned);
            // Diagnostic: inspect the class named in the cast error.
            try {
                Class<?> c = Class.forName("p5.a", false, context.getClassLoader());
                StringBuilder sb = new StringBuilder("p5.a fields:");
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    sb.append(' ').append(f.getType().getName()).append(' ').append(f.getName());
                }
                sb.append(" parcelable=").append(
                        android.os.Parcelable.class.isAssignableFrom(c));
                android.util.Log.d("VirtualShizuku", sb.toString());
            } catch (Throwable t) {
                android.util.Log.d("VirtualShizuku", "p5.a lookup: " + t);
            }
        } catch (Throwable t) {
            android.util.Log.d("VirtualShizuku", "BinderContainer scan failed: " + t);
        }
        return null;
    }

    /**
     * All class names in the app's dex files. DexFile.entries() only sees
     * the first dex, so walk the class loader's dex elements to cover
     * multidex apps; fall back to the APK path if the internal layout is
     * unavailable.
     */
    private static java.util.List<String> listAppDexClasses(Context context) {
        java.util.List<String> classNames = new java.util.ArrayList<>();
        try {
            Object pathList = getField(context.getClassLoader(), "pathList");
            Object[] elements = (Object[]) getField(pathList, "dexElements");
            for (Object element : elements) {
                Object dexFile = getField(element, "dexFile");
                if (dexFile == null) continue;
                java.util.Enumeration<String> entries =
                        ((dalvik.system.DexFile) dexFile).entries();
                while (entries.hasMoreElements()) classNames.add(entries.nextElement());
            }
        } catch (Throwable t) {
            android.util.Log.d("VirtualShizuku", "dexElements walk failed: " + t);
        }
        if (classNames.isEmpty()) {
            try {
                dalvik.system.DexFile dex = new dalvik.system.DexFile(
                        context.getApplicationInfo().sourceDir);
                try {
                    java.util.Enumeration<String> entries = dex.entries();
                    while (entries.hasMoreElements()) classNames.add(entries.nextElement());
                } finally {
                    dex.close();
                }
            } catch (Throwable t) {
                android.util.Log.d("VirtualShizuku", "dex fallback failed: " + t);
            }
        }
        return classNames;
    }

    private static Object getField(Object target, String name) throws Exception {
        Class<?> clazz = target.getClass();
        while (clazz != null) {
            try {
                java.lang.reflect.Field f = clazz.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }
}
