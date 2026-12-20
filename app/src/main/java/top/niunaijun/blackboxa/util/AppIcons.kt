package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import top.niunaijun.blackbox.BlackBoxCore

/**
 * Loads an icon for an app installed inside the sandbox.
 *
 * The virtual app is normally not installed on the host, so the icon has to
 * come from its sandbox [ApplicationInfo] first. A host lookup is kept as a
 * last resort for packages whose resources cannot be opened in the container.
 */
object AppIcons {

    fun load(context: Context, info: ApplicationInfo?): Drawable? {
        if (info == null) return null
        val packageName = info.packageName
        try {
            BlackBoxCore.getPackageManager().getApplicationIcon(info)?.let { return it }
        } catch (_: Throwable) {
        }
        return loadFromHost(context, packageName)
    }

    fun load(context: Context, packageName: String?, info: ApplicationInfo? = null): Drawable? {
        if (info != null) {
            try {
                BlackBoxCore.getPackageManager().getApplicationIcon(info)?.let { return it }
            } catch (_: Throwable) {
            }
        }
        return loadFromHost(context, packageName)
    }

    private fun loadFromHost(context: Context, packageName: String?): Drawable? {
        if (packageName.isNullOrEmpty()) return null
        return try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: Throwable) {
            null
        }
    }
}
