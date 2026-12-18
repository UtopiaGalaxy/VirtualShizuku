package top.niunaijun.blackboxa.virtualshizuku

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.appbar.MaterialToolbar
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.view.base.BaseActivity

/** Built-in Shizuku manager, styled like the rest of PixelBox settings. */
class VirtualShizukuManagerActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setting)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar_layout)
            ?: findViewById(R.id.toolbar)
        if (toolbar != null) initToolbar(toolbar, R.string.virtual_shizuku_manager, true)
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment, VirtualShizukuManagerFragment())
            .commit()
    }
}

class VirtualShizukuManagerFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        preferenceScreen = screen
        val manager = VirtualShizukuManager.init(requireContext())

        val status = Preference(requireContext()).apply {
            isSelectable = false
            if (manager == null) {
                title = getString(R.string.virtual_shizuku_not_running)
                summary = getString(R.string.virtual_shizuku_requires_android6)
            } else {
                title = getString(R.string.virtual_shizuku_running)
                summary = getString(R.string.virtual_shizuku_status_summary,
                    manager.grantedPackages().size)
            }
        }
        screen.addPreference(status)
        if (manager == null) return

        val category = PreferenceCategory(requireContext()).apply {
            title = getString(R.string.virtual_shizuku_authorized_apps)
        }
        screen.addPreference(category)

        val apps = manager.listShizukuApps()
        if (apps.isEmpty()) {
            category.addPreference(Preference(requireContext()).apply {
                isSelectable = false
                title = getString(R.string.virtual_shizuku_no_apps)
                summary = getString(R.string.virtual_shizuku_no_apps_summary)
            })
            return
        }
        for (app in apps) {
            category.addPreference(SwitchPreferenceCompat(requireContext()).apply {
                key = "vshizuku_" + app.packageName
                title = app.label
                icon = loadAppIcon(app)
                summary = app.packageName +
                    if (app.userId > 0) " · " + getString(R.string.virtual_shizuku_space, app.userId) else ""
                isPersistent = false
                isChecked = manager.isGranted(app.packageName)
                setOnPreferenceChangeListener { _, newValue ->
                    manager.setGranted(app.packageName, newValue == true)
                    status.summary = getString(R.string.virtual_shizuku_status_summary,
                        manager.grantedPackages().size)
                    true
                }
            })
        }
    }

    private fun loadAppIcon(app: VirtualShizukuManager.ShizukuApp): android.graphics.drawable.Drawable? {
        val info = app.applicationInfo ?: return null
        return try {
            top.niunaijun.blackbox.BlackBoxCore.getPackageManager().getApplicationIcon(info)
        } catch (t: Throwable) {
            null
        }
    }
}
