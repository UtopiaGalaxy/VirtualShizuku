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
        Bundle extras = new Bundle();
        extras.putParcelable(ShizukuProtocol.EXTRA_BINDER, new BinderContainer(serviceBinder));
        try {
            Bundle reply = context.getContentResolver().call(
                    Uri.parse("content://" + virtualPackage + ".shizuku"),
                    ShizukuProtocol.PROVIDER_METHOD_SEND_BINDER, null, extras);
            return reply != null;
        } catch (Throwable t) {
            return false;
        }
    }
}
