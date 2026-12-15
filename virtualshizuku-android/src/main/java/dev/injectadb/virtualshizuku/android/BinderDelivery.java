package dev.injectadb.virtualshizuku.android;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

/**
 * Delivers the VirtualShizuku binder to a virtual app the same way the real
 * Shizuku server does: a ContentProvider.call("sendBinder") to the app's
 * {@code <package>.shizuku} authority, with the binder wrapped in the app's
 * own BinderContainer parcelable. Inside PixelBox we are injected into the
 * app process, so the provider is instantiated and called in-process first.
 *
 * Apps that do not declare ShizukuProvider simply fail delivery, which is
 * the correct outcome: they cannot use Shizuku anyway.
 */
public final class BinderDelivery {
    private BinderDelivery() {}

    private static ClassLoader cachedContainerLoader;
    private static Class<?> cachedContainerClass;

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
        Parcelable container = makeAppBinderContainer(context, serviceBinder);
        if (container != null
                && deliverViaProviderInstance(context, virtualPackage, container)) {
            android.util.Log.d("VirtualShizuku", "delivered via provider instance to " + virtualPackage);
            return true;
        }
        // Cross-provider fallback. Never treat a non-null (usually empty)
        // reply as success: ContentProviderStub turns provider exceptions
        // into an empty Bundle, which previously made failed deliveries
        // look successful. The app's own container class must be used and
        // the binder must be observable in the client afterwards.
        if (container == null) container = makeAppBinderContainer(context, serviceBinder);
        if (container != null) {
            Bundle extras = new Bundle();
            extras.putParcelable(ShizukuProtocol.EXTRA_BINDER, container);
            try {
                Bundle reply = context.getContentResolver().call(
                        Uri.parse("content://" + virtualPackage + ".shizuku"),
                        ShizukuProtocol.PROVIDER_METHOD_SEND_BINDER, null, extras);
                boolean delivered = isBinderDelivered(context);
                android.util.Log.d("VirtualShizuku", "provider call reply=" + reply
                        + " delivered=" + delivered + " for " + virtualPackage);
                if (reply != null && delivered) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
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
        Parcelable container = makeAppBinderContainer(context, serviceBinder);
        return container != null
                && deliverViaProviderInstance(context, virtualPackage, container);
    }

    private static boolean deliverViaProviderInstance(Context context, String virtualPackage,
                                                      Parcelable container) {
        try {
            android.content.pm.ProviderInfo info = context.getPackageManager()
                    .resolveContentProvider(virtualPackage + ".shizuku", 0);
            if (info == null || info.name == null) return false;
            Class<?> clazz = Class.forName(info.name, true, context.getClassLoader());
            Object provider = clazz.getDeclaredConstructor().newInstance();
            clazz.getMethod("attachInfo", Context.class, android.content.pm.ProviderInfo.class)
                    .invoke(provider, context, info);
            Bundle extras = new Bundle();
            extras.putParcelable(ShizukuProtocol.EXTRA_BINDER, container);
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
     * R8 can rename BinderContainer (e.g. p5.a) and can also strip its
     * IBinder/no-arg constructors on the client side: the provider only
     * needs the Parcel constructor/CREATOR. Find the app's class and build
     * it through CREATOR/Parcel, then IBinder/no-arg constructors, so the
     * object has the exact class expected by the provider's cast.
     */
    private static Parcelable makeAppBinderContainer(Context context, IBinder serviceBinder) {
        try {
            ClassLoader loader = context.getClassLoader();
            if (cachedContainerClass != null && cachedContainerLoader == loader) {
                Parcelable p = createBinderContainer(cachedContainerClass, serviceBinder);
                if (p != null) return p;
            }
            // Exact name only when defined by the app's own class loader.
            // Resolving it through the parent loader returns the engine's
            // own copy, which the app's provider cannot cast to its class.
            try {
                Class<?> exact = Class.forName("moe.shizuku.api.BinderContainer",
                        false, loader);
                if (exact.getClassLoader() == loader) {
                    Parcelable instance = createBinderContainer(exact, serviceBinder);
                    if (instance != null) {
                        cachedContainerLoader = loader;
                        cachedContainerClass = exact;
                        android.util.Log.d("VirtualShizuku",
                                "app BinderContainer class: moe.shizuku.api.BinderContainer (exact)");
                        return instance;
                    }
                }
            } catch (Throwable t) {
                android.util.Log.d("VirtualShizuku", "exact BinderContainer lookup: " + t);
            }
            java.util.List<String> classNames = listAppDexClasses(context);
            int scanned = 0;
            for (String name : classNames) {
                scanned++;
                if (name.startsWith("android.") || name.startsWith("java.")
                        || name.startsWith("kotlin.") || name.startsWith("androidx.")) continue;
                Class<?> clazz;
                try {
                    clazz = Class.forName(name, false, loader);
                } catch (Throwable t) {
                    continue;
                }
                if (clazz.getClassLoader() != loader) continue;
                if (!Parcelable.class.isAssignableFrom(clazz)) continue;
                int fieldCount = 0;
                boolean hasBinderField = false;
                for (java.lang.reflect.Field f : clazz.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    fieldCount++;
                    if (IBinder.class.isAssignableFrom(f.getType())) hasBinderField = true;
                }
                if (!hasBinderField || fieldCount > 3) continue;
                Parcelable instance = createBinderContainer(clazz, serviceBinder);
                if (instance != null) {
                    cachedContainerLoader = loader;
                    cachedContainerClass = clazz;
                    android.util.Log.d("VirtualShizuku", "app BinderContainer class: " + name);
                    return instance;
                }
            }
            android.util.Log.d("VirtualShizuku", "BinderContainer scan found none, scanned="
                    + scanned);
        } catch (Throwable t) {
            android.util.Log.d("VirtualShizuku", "BinderContainer scan failed: " + t);
        }
        return null;
    }

    /**
     * Instantiate a BinderContainer-shaped Parcelable. The Parcel-based
     * paths match the wire format the provider expects and survive R8
     * removing the convenience constructors.
     */
    private static Parcelable createBinderContainer(Class<?> clazz, IBinder serviceBinder) {
        if (clazz == null || !Parcelable.class.isAssignableFrom(clazz)) return null;
        // 1. CREATOR.createFromParcel(Parcel): the same path a provider uses.
        try {
            java.lang.reflect.Field creatorField = findDeclaredField(clazz, "CREATOR");
            if (creatorField != null) {
                creatorField.setAccessible(true);
                Object creator = creatorField.get(null);
                if (creator instanceof Parcelable.Creator) {
                    Parcel p = Parcel.obtain();
                    try {
                        p.writeStrongBinder(serviceBinder);
                        p.setDataPosition(0);
                        Object obj = ((Parcelable.Creator<?>) creator).createFromParcel(p);
                        if (obj instanceof Parcelable) {
                            setBinderField(clazz, obj, serviceBinder);
                            return (Parcelable) obj;
                        }
                    } finally {
                        p.recycle();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 2. Parcel constructor.
        try {
            java.lang.reflect.Constructor<?> ctor = clazz.getDeclaredConstructor(Parcel.class);
            ctor.setAccessible(true);
            Parcel p = Parcel.obtain();
            try {
                p.writeStrongBinder(serviceBinder);
                p.setDataPosition(0);
                Object obj = ctor.newInstance(p);
                if (obj instanceof Parcelable) {
                    setBinderField(clazz, obj, serviceBinder);
                    return (Parcelable) obj;
                }
            } finally {
                p.recycle();
            }
        } catch (Throwable ignored) {
        }
        // 3. IBinder constructor.
        try {
            java.lang.reflect.Constructor<?> ctor = clazz.getDeclaredConstructor(IBinder.class);
            ctor.setAccessible(true);
            Object obj = ctor.newInstance(serviceBinder);
            if (obj instanceof Parcelable) {
                setBinderField(clazz, obj, serviceBinder);
                return (Parcelable) obj;
            }
        } catch (Throwable ignored) {
        }
        // 4. No-arg constructor plus direct field assignment.
        try {
            java.lang.reflect.Constructor<?> ctor = clazz.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object obj = ctor.newInstance();
            if (obj instanceof Parcelable) {
                setBinderField(clazz, obj, serviceBinder);
                return (Parcelable) obj;
            }
        } catch (Throwable ignored) {
        }
        android.util.Log.d("VirtualShizuku", "cannot construct BinderContainer " + clazz.getName());
        return null;
    }

    private static java.lang.reflect.Field findDeclaredField(Class<?> clazz, String name) {
        while (clazz != null) {
            try {
                return clazz.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        return null;
    }

    private static void setBinderField(Class<?> clazz, Object instance, IBinder serviceBinder) {
        try {
            Class<?> c = clazz;
            while (c != null) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (!IBinder.class.isAssignableFrom(f.getType())) continue;
                    try {
                        f.setAccessible(true);
                        if (f.get(instance) != serviceBinder) f.set(instance, serviceBinder);
                    } catch (Throwable ignored) {
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isBinderDelivered(Context context) {
        try {
            Class<?> shizuku = Class.forName("rikka.shizuku.Shizuku", false,
                    context.getClassLoader());
            Object ping = shizuku.getMethod("pingBinder").invoke(null);
            return Boolean.TRUE.equals(ping);
        } catch (Throwable ignored) {
            return false;
        }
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
