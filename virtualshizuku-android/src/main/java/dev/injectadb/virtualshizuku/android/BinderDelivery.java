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
}
