package top.niunaijun.blackboxa.view.launcher

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import java.text.Normalizer
import java.util.Locale

/**
 * Lists the applications installed inside the BlackBox sandbox.
 *
 * Every sandbox space (BlackBox user) is scanned. An app installed in several spaces is listed
 * once per space so the launcher can show a space badge on each icon and start the right one.
 * Only apps with a launch intent are listed, because those are the only ones the launcher can
 * actually start.
 *
 * All methods block (they talk to the BlackBox service) and must be called off the main thread.
 */
object SandboxAppRepository {

    private const val TAG = "SandboxApps"
    private const val QUERY_ATTEMPTS = 2
    private val WHITESPACE = Regex("\\s+")

    fun loadApps(context: Context): List<LauncherApp> {
        val core = try {
            BlackBoxCore.get()
        } catch (t: Throwable) {
            Log.e(TAG, "BlackBoxCore is not available: ${t.message}")
            return emptyList()
        }

        val hostPackage = context.packageName
        val userIds = loadUserIds(core)
        val apps = ArrayList<LauncherApp>(32)

        for (userId in userIds) {
            val installed = queryInstalledApplications(core, userId) ?: continue
            for (info in installed) {
                val packageName = info.packageName?.trim().orEmpty()
                if (packageName.isEmpty() || packageName == hostPackage) continue
                if (!isLaunchable(core, packageName, userId)) continue

                apps.add(
                        LauncherApp(
                                key = LauncherApp.keyOf(packageName, userId),
                                packageName = packageName,
                                label = loadLabel(info) ?: packageName,
                                userId = userId,
                                applicationInfo = info
                        )
                )
            }
        }

        apps.sortWith(comparator())
        return apps
    }

    /**
     * Locale-aware, case-insensitive natural ordering for launcher icons.
     *
     * Uses ICU collation on Android 7+ (Chinese labels follow pinyin and case is
     * ignored), then falls back to deterministic tie-breakers so the order is
     * stable across reloads and spaces.
     */
    fun comparator(): Comparator<LauncherApp> {
        val locale = Locale.getDefault()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val collator = android.icu.text.Collator.getInstance(locale)
                collator.strength = android.icu.text.Collator.SECONDARY
                return comparatorWith { left, right -> collator.compare(left, right) }
            } catch (_: Throwable) {
                // Fall through to java.text.Collator.
            }
        }
        val collator = java.text.Collator.getInstance(locale)
        collator.strength = java.text.Collator.SECONDARY
        return comparatorWith { left, right -> collator.compare(left, right) }
    }

    fun sorted(apps: List<LauncherApp>): List<LauncherApp> = apps.sortedWith(comparator())

    private fun comparatorWith(collate: (String, String) -> Int): Comparator<LauncherApp> {
        return Comparator { left, right ->
            val leftLabel = normalizeLabel(left.label)
            val rightLabel = normalizeLabel(right.label)
            val byLabel = collate(leftLabel, rightLabel)
            if (byLabel != 0) return@Comparator byLabel
            val byLower = leftLabel.lowercase(Locale.ROOT)
                    .compareTo(rightLabel.lowercase(Locale.ROOT))
            if (byLower != 0) return@Comparator byLower
            val byPackage = left.packageName.compareTo(right.packageName)
            if (byPackage != 0) return@Comparator byPackage
            left.userId.compareTo(right.userId)
        }
    }

    private fun normalizeLabel(label: String): String {
        val collapsed = WHITESPACE.replace(label.trim(), " ")
        return try {
            Normalizer.normalize(collapsed, Normalizer.Form.NFKC)
        } catch (_: Throwable) {
            collapsed
        }
    }

    fun settingsApp(context: Context): LauncherApp {
        return LauncherApp(
                key = LauncherApp.SETTINGS_KEY,
                packageName = context.packageName,
                label = context.getString(R.string.launcher_settings_label),
                isSettings = true
        )
    }

    private fun loadUserIds(core: BlackBoxCore): List<Int> {
        val ids = try {
            core.users?.map { it.id } ?: emptyList()
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to read sandbox spaces: ${t.message}")
            emptyList()
        }
        return ids.distinct().sorted().ifEmpty { listOf(0) }
    }

    private fun queryInstalledApplications(
            core: BlackBoxCore,
            userId: Int
    ): List<ApplicationInfo>? {
        for (attempt in 0 until QUERY_ATTEMPTS) {
            val apps: List<ApplicationInfo>? = try {
                core.getInstalledApplications(0, userId)
            } catch (t: Throwable) {
                Log.w(TAG, "Space $userId query failed (attempt ${attempt + 1}): ${t.message}")
                null
            }
            if (apps != null) return apps
            if (attempt + 1 < QUERY_ATTEMPTS) {
                try {
                    Thread.sleep(150L)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
        return null
    }

    private fun isLaunchable(core: BlackBoxCore, packageName: String, userId: Int): Boolean {
        return try {
            BlackBoxCore.getBPackageManager()
                    .getLaunchIntentForPackage(packageName, userId) != null
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to resolve launch intent for $packageName: ${t.message}")
            // Keep the icon: launching will surface the real error with a toast.
            true
        }
    }

    private fun loadLabel(info: ApplicationInfo): String? {
        return try {
            val label = BlackBoxCore.getPackageManager()
                    .getApplicationLabel(info)
                    ?.toString()
                    ?.trim()
            if (label.isNullOrEmpty()) null else label
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to load label for ${info.packageName}: ${t.message}")
            null
        }
    }
}
