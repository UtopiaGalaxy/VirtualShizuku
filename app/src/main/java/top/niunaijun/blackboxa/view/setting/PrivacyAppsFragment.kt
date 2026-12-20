package top.niunaijun.blackboxa.view.setting

import android.os.Bundle
import android.util.Log
import android.graphics.drawable.Drawable
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.fake.frameworks.BUserManager
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.AppIcons

/**
 * Lists every app installed in the sandbox (across spaces) so the privacy profile of an app can be
 * opened directly from the settings screen instead of only from the app manager's long press menu.
 */
class PrivacyAppsFragment : PreferenceFragmentCompat() {

    companion object {
        private const val TAG = "PrivacyAppsFragment"
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        val screen = preferenceManager.createPreferenceScreen(context)

        screen.addPreference(Preference(context).apply {
            isPersistent = false
            title = getString(R.string.privacy_choose_app)
            isEnabled = false
        })
        val loading = Preference(context).apply {
            isPersistent = false
            title = getString(R.string.loading)
            isEnabled = false
        }
        screen.addPreference(loading)
        preferenceScreen = screen

        val appContext = context.applicationContext
        Thread {
            val apps = loadApps(appContext)
            activity?.runOnUiThread {
                if (!isAdded || activity == null) return@runOnUiThread
                screen.removePreference(loading)
                if (apps.isEmpty()) {
                    screen.addPreference(Preference(requireContext()).apply {
                        isPersistent = false
                        title = getString(R.string.privacy_no_apps)
                        isEnabled = false
                    })
                    return@runOnUiThread
                }
                val multipleSpaces = apps.map { it.userId }.distinct().size > 1
                for (app in apps) {
                    val preference = Preference(requireContext()).apply {
                        isPersistent = false
                        key = "privacy_app_${app.userId}_${app.packageName}"
                        title = app.label
                        icon = app.icon
                        summary = if (multipleSpaces) {
                            getString(R.string.privacy_space, app.userId) + " · " + app.packageName
                        } else {
                            app.packageName
                        }
                        setOnPreferenceClickListener {
                            PrivacyActivity.start(requireContext(), app.packageName,
                                    app.userId, app.label)
                            true
                        }
                    }
                    screen.addPreference(preference)
                }
            }
        }.start()
    }

    private data class AppEntry(
            val packageName: String,
            val userId: Int,
            val label: String,
            val icon: Drawable? = null)

    private fun loadApps(context: android.content.Context): List<AppEntry> {
        val result = ArrayList<AppEntry>()
        val seen = HashSet<String>()
        try {
            val userIds: List<Int> = try {
                val users = BUserManager.get().getUsers()
                users.map { it.id }.ifEmpty { listOf(0) }
            } catch (t: Throwable) {
                Log.w(TAG, "getUsers failed: ${t.message}")
                listOf(0)
            }
            val hostPm = BlackBoxCore.getPackageManager()
            for (userId in userIds) {
                val packages = try {
                    BlackBoxCore.getBPackageManager().getInstalledPackages(0, userId)
                } catch (t: Throwable) {
                    Log.w(TAG, "getInstalledPackages($userId) failed: ${t.message}")
                    emptyList()
                }
                for (info in packages) {
                    val packageName = info.packageName ?: continue
                    if (!seen.add("$userId:$packageName")) continue
                    val label = try {
                        info.applicationInfo?.loadLabel(hostPm)?.toString()
                                ?.takeIf { it.isNotBlank() } ?: packageName
                    } catch (t: Throwable) {
                        packageName
                    }
                    val icon = AppIcons.load(context, info.applicationInfo)
                    result.add(AppEntry(packageName, userId, label, icon))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "loadApps failed: ${t.message}")
        }
        result.sortWith(compareBy<AppEntry>({ it.label.lowercase() }, { it.packageName }))
        return result
    }
}
