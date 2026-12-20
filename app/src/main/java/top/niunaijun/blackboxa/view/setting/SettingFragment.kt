package top.niunaijun.blackboxa.view.setting

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.util.toast
import top.niunaijun.blackboxa.view.fake.FakeManagerActivity
import top.niunaijun.blackboxa.view.gms.GmsManagerActivity
import top.niunaijun.blackboxa.view.main.WelcomeActivity

class SettingFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.setting, rootKey)

        initAppManager()
        initTools()

        initGms()

        invalidHideState {
            val rootHidePreference: Preference = (findPreference("root_hide")!!)
            val hideRoot = AppManager.mBlackBoxLoader.hideRoot()
            rootHidePreference.setDefaultValue(hideRoot)
            rootHidePreference
        }

        invalidHideState {
            val daemonPreference: Preference = (findPreference("daemon_enable")!!)
            val mDaemonEnable = AppManager.mBlackBoxLoader.daemonEnable()
            daemonPreference.setDefaultValue(mDaemonEnable)
            daemonPreference
        }

        invalidHideState {
            val vpnPreference: Preference = (findPreference("use_vpn_network")!!)
            val mUseVpnNetwork = AppManager.mBlackBoxLoader.useVpnNetwork()
            vpnPreference.setDefaultValue(mUseVpnNetwork)
            vpnPreference
        }

        invalidHideState {
            val disableFlagSecurePreference: Preference = (findPreference("disable_flag_secure")!!)
            val mDisableFlagSecure = AppManager.mBlackBoxLoader.disableFlagSecure()
            disableFlagSecurePreference.setDefaultValue(mDisableFlagSecure)
            disableFlagSecurePreference
        }

        invalidHideState {
            val noLogPreference: Preference = (findPreference("no_log")!!)
            val noLog = AppManager.mBlackBoxLoader.noLog()
            noLogPreference.setDefaultValue(noLog)
            (noLogPreference as? SwitchPreferenceCompat)?.isChecked = noLog
            noLogPreference
        }

    }

    private fun initAppManager() {
        val appManagerPreference: Preference = (findPreference("app_manager")!!)
        appManagerPreference.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), WelcomeActivity::class.java))
            true
        }
    }

    private fun initTools() {
        findPreference<Preference>("fake_location")?.setOnPreferenceClickListener {
            startActivity(
                    Intent(requireContext(), FakeManagerActivity::class.java)
                            .putExtra("userID", 0)
            )
            true
        }
        findPreference<Preference>("virtual_shizuku")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(),
                    top.niunaijun.blackboxa.virtualshizuku.VirtualShizukuManagerActivity::class.java))
            true
        }
        findPreference<Preference>("privacy_sandbox")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(),
                    top.niunaijun.blackboxa.view.setting.PrivacyAppsActivity::class.java))
            true
        }
        findPreference<Preference>("app_lock")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(),
                    top.niunaijun.blackboxa.view.lock.LockSettingsActivity::class.java))
            true
        }
        findPreference<Preference>("open_source")?.setOnPreferenceClickListener {
            openUrl("https://github.com/UtopiaGalaxy/VirtualShizuku")
            true
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (t: Throwable) {
            toast(R.string.start_fail)
        }
    }

    private fun initGms() {
        val gmsManagerPreference: Preference = (findPreference("gms_manager")!!)

        if (BlackBoxCore.get().isSupportGms) {

            gmsManagerPreference.setOnPreferenceClickListener {
                GmsManagerActivity.start(requireContext())
                true
            }
        } else {
            gmsManagerPreference.summary = getString(R.string.no_gms)
            gmsManagerPreference.isEnabled = false
        }
    }

    private fun invalidHideState(block: () -> Preference) {
        val pref = block()
        pref.setOnPreferenceChangeListener { preference, newValue ->
            val tmpHide = (newValue == true)
            when (preference.key) {
                "root_hide" -> {

                    AppManager.mBlackBoxLoader.invalidHideRoot(tmpHide)
                }
                "daemon_enable" -> {
                    AppManager.mBlackBoxLoader.invalidDaemonEnable(tmpHide)
                }
                "use_vpn_network" -> {
                    AppManager.mBlackBoxLoader.invalidUseVpnNetwork(tmpHide)
                }
                "disable_flag_secure" -> {
                    AppManager.mBlackBoxLoader.invalidDisableFlagSecure(tmpHide)
                }
                "no_log" -> {
                    AppManager.mBlackBoxLoader.invalidNoLog(tmpHide)
                }
            }

            toast(R.string.restart_module)
            return@setOnPreferenceChangeListener true
        }
    }

}
