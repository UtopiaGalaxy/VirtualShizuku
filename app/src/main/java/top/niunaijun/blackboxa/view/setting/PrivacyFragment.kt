package top.niunaijun.blackboxa.view.setting

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.privacy.PrivacyConfig
import top.niunaijun.blackbox.privacy.PrivacyStore
import top.niunaijun.blackboxa.R
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Per app privacy settings. The screen is built in code so every switch is wired directly to the
 * [PrivacyConfig] that the engine reads inside the virtual app process.
 */
class PrivacyFragment : PreferenceFragmentCompat() {

    companion object {
        private const val TAG = "PrivacyFragment"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_USER = "userId"
        private const val EXTRA_LABEL = "label"
        private const val REQUEST_PICK_FILES = 2001
        private const val REQUEST_CONTACTS_PERMISSION = 2002

        fun newInstance(packageName: String, userId: Int, label: String): PrivacyFragment {
            val fragment = PrivacyFragment()
            fragment.arguments = Bundle().apply {
                putString(EXTRA_PACKAGE, packageName)
                putInt(EXTRA_USER, userId)
                putString(EXTRA_LABEL, label)
            }
            return fragment
        }
    }

    private lateinit var packageName: String
    private var userId: Int = 0
    private lateinit var config: PrivacyConfig
    private var progressDialog: AlertDialog? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        packageName = arguments?.getString(EXTRA_PACKAGE).orEmpty()
        userId = arguments?.getInt(EXTRA_USER, 0) ?: 0
        if (packageName.isEmpty()) return
        config = PrivacyStore.get(packageName, userId)
        PrivacyStore.ensureFingerprint(packageName, userId, config)

        val context = requireContext()
        val screen = preferenceManager.createPreferenceScreen(context)

        screen.addPreference(Preference(context).apply {
            isPersistent = false
            title = getString(R.string.privacy_note)
            isEnabled = false
        })

        buildStorage(screen)
        buildContacts(screen)
        buildClipboard(screen)
        buildBlankData(screen)
        buildSensors(screen)
        buildFingerprint(screen)
        buildNetwork(screen)
        buildIsolation(screen)
        buildWindows(screen)

        preferenceScreen = screen
    }

    // ------------------------------------------------------------------
    // Sections
    // ------------------------------------------------------------------

    private fun buildStorage(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_storage)
        category.addPreference(switch(
                "storage_scope",
                R.string.privacy_storage_scope,
                R.string.privacy_storage_scope_desc,
                config.storageScope
        ) {
            config.storageScope = it
            save()
        })
        val map = Preference(requireContext()).apply {
            isPersistent = false
            key = "storage_map"
            title = getString(R.string.privacy_storage_map, config.storageMappings.size)
            summary = if (config.storageMappings.isEmpty()) {
                getString(R.string.privacy_storage_map_desc)
            } else {
                config.storageMappings.joinToString("\n")
            }
        }
        map.setOnPreferenceClickListener {
            showStoragePicker()
            true
        }
        category.addPreference(map)
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            title = getString(R.string.privacy_storage_clear)
            setOnPreferenceClickListener {
                config.storageMappings.clear()
                BEnvironment.getStorageScopeDir(packageName, userId).deleteRecursively()
                save()
                refreshMappingSummary()
                toast(R.string.privacy_storage_clear_ok)
                true
            }
        })
    }

    private fun buildContacts(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_contacts)
        category.addPreference(switch(
                "contact_scope",
                R.string.privacy_contact_scope,
                R.string.privacy_contact_scope_desc,
                config.contactScope
        ) {
            config.contactScope = it
            save()
            refreshContactSummary()
        })
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            key = "contact_pick"
            title = getString(R.string.privacy_contact_pick, config.contactIds.size)
            setOnPreferenceClickListener {
                ensureContactsPermission()
                true
            }
        })
    }

    private fun buildClipboard(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_clipboard)
        val mode = Preference(requireContext()).apply {
            isPersistent = false
            key = "clipboard_mode"
            title = getString(R.string.privacy_clipboard_mode)
            summary = clipboardLabel(config.clipboardMode)
        }
        mode.setOnPreferenceClickListener {
            val labels = arrayOf(
                    getString(R.string.privacy_clipboard_isolated),
                    getString(R.string.privacy_clipboard_empty),
                    getString(R.string.privacy_clipboard_pass)
            )
            MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.privacy_clipboard_mode)
                    .setSingleChoiceItems(labels, config.clipboardMode) { dialog, which ->
                        config.clipboardMode = which
                        save()
                        mode.summary = clipboardLabel(which)
                        dialog.dismiss()
                    }
                    .show()
            true
        }
        category.addPreference(mode)
        category.addPreference(switch(
                "clipboard_audit",
                R.string.privacy_clipboard_audit,
                0,
                config.clipboardAudit
        ) {
            config.clipboardAudit = it
            save()
        })
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            title = getString(R.string.privacy_clipboard_audit_view)
            setOnPreferenceClickListener {
                showAudit()
                true
            }
        })
    }

    private fun buildBlankData(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_data)
        category.addPreference(switch(
                "silent_grant",
                R.string.privacy_silent_grant,
                R.string.privacy_silent_grant_desc,
                config.silentGrant
        ) {
            config.silentGrant = it
            save()
        })
        category.addPreference(switch("blank_calllog", R.string.privacy_blank_calllog, 0,
                config.blankCallLog) {
            config.blankCallLog = it
            save()
        })
        category.addPreference(switch("blank_sms", R.string.privacy_blank_sms, 0,
                config.blankSms) {
            config.blankSms = it
            save()
        })
        category.addPreference(switch("blank_calendar", R.string.privacy_blank_calendar, 0,
                config.blankCalendar) {
            config.blankCalendar = it
            save()
        })
        val location = Preference(requireContext()).apply {
            isPersistent = false
            key = "location_mode"
            title = getString(R.string.privacy_location)
            summary = locationLabel(config.locationMode)
        }
        location.setOnPreferenceClickListener {
            val labels = arrayOf(
                    getString(R.string.privacy_location_real),
                    getString(R.string.privacy_location_empty),
                    getString(R.string.privacy_location_fake)
            )
            MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.privacy_location)
                    .setSingleChoiceItems(labels, config.locationMode) { dialog, which ->
                        config.locationMode = which
                        save()
                        location.summary = locationLabel(which)
                        dialog.dismiss()
                        if (which == 2) showCoordinatesDialog()
                    }
                    .show()
            true
        }
        category.addPreference(location)
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            title = getString(R.string.privacy_location_set)
            summary = String.format("%.5f, %.5f", config.fakeLatitude, config.fakeLongitude)
            key = "location_coordinates"
            setOnPreferenceClickListener {
                showCoordinatesDialog()
                true
            }
        })
    }

    private fun buildSensors(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_sensors)
        category.addPreference(switch(
                "sensors_disabled",
                R.string.privacy_sensors_disable,
                R.string.privacy_sensors_desc,
                config.sensorsDisabled
        ) {
            config.sensorsDisabled = it
            save()
        })
    }

    private fun buildFingerprint(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_fingerprint)
        category.addPreference(switch(
                "fingerprint_spoof",
                R.string.privacy_fingerprint_spoof,
                R.string.privacy_fingerprint_desc,
                config.fingerprintSpoof
        ) {
            config.fingerprintSpoof = it
            if (it) PrivacyStore.ensureFingerprint(packageName, userId, config)
            save()
            refreshFingerprintSummary()
        })
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            key = "fingerprint_device"
            title = getString(R.string.privacy_fingerprint_device,
                    "${config.buildManufacturer} ${config.buildModel}")
            summary = "Android ID ${mask(config.androidId)}   IMEI ${mask(config.imei)}\n" +
                    "OAID ${mask(config.oaid)}   Wi-Fi ${config.wifiMac}"
        })
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            title = getString(R.string.privacy_fingerprint_reset)
            setOnPreferenceClickListener {
                MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.privacy_reset_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            PrivacyStore.resetFingerprint(packageName, userId)
                            refreshFingerprintSummary()
                            toast(R.string.privacy_fingerprint_reset_ok)
                        }
                        .show()
                true
            }
        })
    }

    private fun buildNetwork(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_network)
        category.addPreference(switch("network_blocked", R.string.privacy_network_block, 0,
                config.networkBlocked) {
            config.networkBlocked = it
            save()
        })
        category.addPreference(switch("lan_blocked", R.string.privacy_network_lan, 0,
                config.lanBlocked) {
            config.lanBlocked = it
            save()
        })
        category.addPreference(switch("trackers_blocked", R.string.privacy_network_trackers, 0,
                config.trackersBlocked) {
            config.trackersBlocked = it
            save()
        })
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            key = "proxy"
            title = getString(R.string.privacy_proxy)
            summary = proxyLabel()
            setOnPreferenceClickListener {
                showProxyDialog()
                true
            }
        })
    }

    private fun buildIsolation(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_isolation)
        category.addPreference(switch(
                "app_list_hidden",
                R.string.privacy_applist_hide,
                R.string.privacy_applist_hide_desc,
                config.appListHidden
        ) {
            config.appListHidden = it
            save()
        })
        category.addPreference(Preference(requireContext()).apply {
            isPersistent = false
            key = "visible_packages"
            title = getString(R.string.privacy_visible_apps, config.visiblePackages.size)
            setOnPreferenceClickListener {
                showVisibleApps()
                true
            }
        })
        category.addPreference(switch("intent_isolation", R.string.privacy_intent_isolation, 0,
                config.intentIsolation) {
            config.intentIsolation = it
            save()
        })
    }

    private fun buildWindows(screen: PreferenceScreen) {
        val category = category(screen, R.string.privacy_windows)
        category.addPreference(switch("force_flag_secure", R.string.privacy_flag_secure, 0,
                config.forceFlagSecure) {
            config.forceFlagSecure = it
            save()
        })
        category.addPreference(switch(
                "ephemeral",
                R.string.privacy_ephemeral,
                R.string.privacy_ephemeral_desc,
                config.ephemeral
        ) {
            config.ephemeral = it
            save()
        })
        category.addPreference(switch(
                "mic_muted",
                R.string.privacy_mic,
                R.string.privacy_mic_desc,
                config.micMuted
        ) {
            config.micMuted = it
            save()
        })
    }

    // ------------------------------------------------------------------
    // Dialog / picker helpers
    // ------------------------------------------------------------------

    private fun showStoragePicker() {
        val options = arrayOf(
                getString(R.string.privacy_storage_pick_gallery),
                getString(R.string.privacy_storage_pick_file)
        )
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.privacy_storage_pick)
                .setItems(options) { _, which ->
                    val intent = if (which == 0) {
                        Intent(Intent.ACTION_GET_CONTENT).apply {
                            type = "image/*"
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                            addCategory(Intent.CATEGORY_OPENABLE)
                        }
                    } else {
                        Intent(Intent.ACTION_GET_CONTENT).apply {
                            type = "*/*"
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                            addCategory(Intent.CATEGORY_OPENABLE)
                        }
                    }
                    try {
                        startActivityForResult(Intent.createChooser(intent,
                                getString(R.string.privacy_storage_pick)), REQUEST_PICK_FILES)
                    } catch (t: Throwable) {
                        toast(R.string.privacy_mapping_failed)
                    }
                }
                .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK_FILES || resultCode != Activity.RESULT_OK || data == null) {
            return
        }
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        if (uris.isEmpty()) return
        val targetDir = BEnvironment.getStorageScopeDir(packageName, userId)
        Thread {
            val imported = ArrayList<String>()
            for (uri in uris) {
                try {
                    val path = importUri(uri, targetDir)
                    if (path != null) imported.add(path)
                } catch (t: Throwable) {
                    Log.w(TAG, "import failed: ${t.message}")
                }
            }
            activity?.runOnUiThread {
                if (imported.isEmpty()) {
                    toast(R.string.privacy_mapping_failed)
                } else {
                    for (path in imported) {
                        if (!config.storageMappings.contains(path)) {
                            config.storageMappings.add(path)
                        }
                    }
                    save()
                    refreshMappingSummary()
                    toast(getString(R.string.privacy_mapping_ok, imported.size))
                }
            }
        }.start()
    }

    private fun importUri(uri: Uri, targetDir: File): String? {
        val resolver = requireContext().contentResolver
        val name = displayName(uri) ?: "file_${System.currentTimeMillis()}"
        val mediaPath = mediaRelativePath(uri)
        val relative = mediaPath ?: defaultRelativePath(name, resolver.getType(uri))
        val safeRelative = relative.replace("..", "_")
        val target = File(targetDir, safeRelative)
        target.parentFile?.mkdirs()
        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, 64 * 1024)
            }
        } ?: return null
        return safeRelative
    }

    private fun displayName(uri: Uri): String? {
        try {
            requireContext().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) return cursor.getString(0)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "displayName failed: ${t.message}")
        }
        return null
    }

    private fun mediaRelativePath(uri: Uri): String? {
        try {
            requireContext().contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA),
                    null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val data = cursor.getString(0) ?: return null
                    for (prefix in arrayOf("/storage/emulated/0/", "/sdcard/",
                            "/storage/self/primary/")) {
                        if (data.startsWith(prefix)) {
                            return data.substring(prefix.length)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "media path failed: ${t.message}")
        }
        return null
    }

    private fun defaultRelativePath(name: String, mime: String?): String {
        val dir = when {
            mime == null -> "Download"
            mime.startsWith("image/") -> "Pictures"
            mime.startsWith("video/") -> "Movies"
            mime.startsWith("audio/") -> "Music"
            else -> "Download"
        }
        val safe = name.replace('/', '_').replace('\\', '_')
        return "$dir/$safe"
    }

    private fun ensureContactsPermission() {
        if (ContextCompat.checkSelfPermission(requireContext(),
                        android.Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED) {
            pickContacts()
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS),
                    REQUEST_CONTACTS_PERMISSION)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>,
                                            grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CONTACTS_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                pickContacts()
            } else {
                toast(R.string.privacy_contact_permission)
            }
        }
    }

    private fun pickContacts() {
        progressDialog = MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.loading)
                .setCancelable(false)
                .show()
        Thread {
            val ids = ArrayList<Long>()
            val names = ArrayList<String>()
            try {
                val projection = arrayOf(ContactsContract.Contacts._ID,
                        ContactsContract.Contacts.DISPLAY_NAME)
                requireContext().contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                        projection, null, null,
                        ContactsContract.Contacts.DISPLAY_NAME + " ASC")?.use { cursor ->
                    while (cursor.moveToNext() && ids.size < 500) {
                        ids.add(cursor.getLong(0))
                        names.add(cursor.getString(1) ?: "")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "contacts query failed: ${t.message}")
            }
            activity?.runOnUiThread {
                progressDialog?.dismiss()
                progressDialog = null
                if (ids.isEmpty()) {
                    toast(R.string.privacy_contacts_empty)
                    return@runOnUiThread
                }
                val checked = BooleanArray(ids.size) { config.contactIds.contains(ids[it]) }
                MaterialAlertDialogBuilder(requireContext())
                        .setTitle(getString(R.string.privacy_contact_pick, config.contactIds.size))
                        .setMultiChoiceItems(names.toTypedArray(), checked) { _, which, isChecked ->
                            checked[which] = isChecked
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            config.contactIds.clear()
                            config.contactNames.clear()
                            for (i in ids.indices) {
                                if (checked[i]) {
                                    config.contactIds.add(ids[i])
                                    config.contactNames.add(names[i])
                                }
                            }
                            save()
                            refreshContactSummary()
                            toast(getString(R.string.privacy_contact_pick_ok,
                                    config.contactIds.size))
                        }
                        .show()
            }
        }.start()
    }

    private fun showCoordinatesDialog() {
        val context = requireContext()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val lat = textField(context, R.string.privacy_location_lat,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        or InputType.TYPE_NUMBER_FLAG_SIGNED,
                config.fakeLatitude.toString())
        val lng = textField(context, R.string.privacy_location_lng,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        or InputType.TYPE_NUMBER_FLAG_SIGNED,
                config.fakeLongitude.toString())
        layout.addView(lat)
        layout.addView(lng)
        MaterialAlertDialogBuilder(context)
                .setTitle(R.string.privacy_location_set)
                .setView(layout)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val latitude = fieldText(lat).toDoubleOrNull() ?: config.fakeLatitude
                    val longitude = fieldText(lng).toDoubleOrNull() ?: config.fakeLongitude
                    if (latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                        config.fakeLatitude = latitude
                        config.fakeLongitude = longitude
                        config.locationMode = 2
                        save()
                        findPreference<Preference>("location_mode")?.summary =
                                locationLabel(2)
                        findPreference<Preference>("location_coordinates")?.summary =
                                String.format("%.5f, %.5f", latitude, longitude)
                    } else {
                        toast(R.string.privacy_mapping_failed)
                    }
                }
                .show()
    }

    private fun showProxyDialog() {
        val context = requireContext()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val typeLabels = arrayOf(getString(R.string.privacy_proxy_none),
                getString(R.string.privacy_proxy_socks), getString(R.string.privacy_proxy_http))
        val radioGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val radioIds = IntArray(typeLabels.size)
        for (i in typeLabels.indices) {
            val id = View.generateViewId()
            radioIds[i] = id
            radioGroup.addView(MaterialRadioButton(context).apply {
                this.id = id
                text = typeLabels[i]
                isChecked = i == config.proxyType
            })
        }
        layout.addView(radioGroup)
        val host = textField(context, R.string.privacy_proxy_host,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
                config.proxyHost)
        val port = textField(context, R.string.privacy_proxy_port,
                InputType.TYPE_CLASS_NUMBER,
                if (config.proxyPort > 0) config.proxyPort.toString() else "")
        val user = textField(context, R.string.privacy_proxy_user,
                InputType.TYPE_CLASS_TEXT,
                config.proxyUser)
        val pass = textField(context, R.string.privacy_proxy_pass,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                config.proxyPass)
        layout.addView(host)
        layout.addView(port)
        layout.addView(user)
        layout.addView(pass)

        MaterialAlertDialogBuilder(context)
                .setTitle(R.string.privacy_proxy_configure)
                .setView(ScrollView(context).apply { addView(layout) })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val portValue = fieldText(port).toIntOrNull() ?: 0
                    config.proxyType = when (radioGroup.checkedRadioButtonId) {
                        radioIds[1] -> PrivacyConfig.PROXY_SOCKS5
                        radioIds[2] -> PrivacyConfig.PROXY_HTTP
                        else -> PrivacyConfig.PROXY_NONE
                    }
                    config.proxyHost = fieldText(host).trim()
                    config.proxyPort = portValue
                    config.proxyUser = fieldText(user)
                    config.proxyPass = fieldText(pass)
                    if (config.proxyType != PrivacyConfig.PROXY_NONE
                            && (config.proxyHost.isEmpty() || portValue !in 1..65535)) {
                        config.proxyType = PrivacyConfig.PROXY_NONE
                        toast(R.string.privacy_mapping_failed)
                    }
                    save()
                    findPreference<Preference>("proxy")?.summary = proxyLabel()
                }
                .show()
    }

    private fun showVisibleApps() {
        Thread {
            val packages = ArrayList<String>()
            val labels = ArrayList<String>()
            try {
                val installed = BlackBoxCore.getBPackageManager()
                        .getInstalledPackages(0, userId)
                val hostPm = BlackBoxCore.getPackageManager()
                for (info in installed) {
                    if (info.packageName == packageName) continue
                    packages.add(info.packageName)
                    labels.add(try {
                        info.applicationInfo?.loadLabel(hostPm)?.toString()
                                ?: info.packageName
                    } catch (t: Throwable) {
                        info.packageName
                    })
                    if (packages.size >= 300) break
                }
            } catch (t: Throwable) {
                Log.w(TAG, "visible apps query failed: ${t.message}")
            }
            activity?.runOnUiThread {
                if (packages.isEmpty()) {
                    toast(R.string.privacy_visible_none)
                    return@runOnUiThread
                }
                val checked = BooleanArray(packages.size) {
                    config.visiblePackages.contains(packages[it])
                }
                MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.privacy_pick_apps)
                        .setMultiChoiceItems(labels.toTypedArray(), checked) { _, which, isChecked ->
                            checked[which] = isChecked
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            config.visiblePackages.clear()
                            for (i in packages.indices) {
                                if (checked[i]) config.visiblePackages.add(packages[i])
                            }
                            save()
                            findPreference<Preference>("visible_packages")?.title =
                                    getString(R.string.privacy_visible_apps,
                                            config.visiblePackages.size)
                        }
                        .show()
            }
        }.start()
    }

    private fun showAudit() {
        val text = PrivacyStore.readClipboardAudit(30000)
        val view = TextView(requireContext()).apply {
            setTextIsSelectable(true)
            textSize = 12f
            setPadding(48, 24, 48, 24)
            this.text = if (text.isBlank()) getString(R.string.privacy_audit_empty) else text
        }
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.privacy_clipboard_audit_view)
                .setView(ScrollView(requireContext()).apply { addView(view) })
                .setPositiveButton(android.R.string.ok, null)
                .show()
    }

    // ------------------------------------------------------------------
    // Small utilities
    // ------------------------------------------------------------------

    private fun textField(context: Context, hintRes: Int, inputType: Int,
                          value: String): TextInputLayout {
        val input = TextInputEditText(context).apply {
            this.inputType = inputType
            setText(value)
            setSingleLine(true)
        }
        return TextInputLayout(context, null,
                com.google.android.material.R.style.Widget_Material3_TextInputLayout_OutlinedBox).apply {
            hint = context.getString(hintRes)
            addView(input)
            layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
    }

    private fun fieldText(field: TextInputLayout): String {
        return field.editText?.text?.toString().orEmpty()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun category(screen: PreferenceScreen, title: Int): PreferenceCategory {
        return PreferenceCategory(requireContext()).apply {
            this.title = getString(title)
            isPersistent = false
            screen.addPreference(this)
        }
    }

    private fun switch(key: String, title: Int, summary: Int, checked: Boolean,
                       onChanged: (Boolean) -> Unit): SwitchPreferenceCompat {
        return SwitchPreferenceCompat(requireContext()).apply {
            this.key = key
            this.title = getString(title)
            if (summary != 0) this.summary = getString(summary)
            isChecked = checked
            isPersistent = false
            setOnPreferenceChangeListener { preference, newValue ->
                val value = newValue as? Boolean ?: return@setOnPreferenceChangeListener false
                onChanged(value)
                isChecked = value
                true
            }
        }
    }

    private fun save() {
        PrivacyStore.save(packageName, userId, config)
    }

    private fun refreshMappingSummary() {
        findPreference<Preference>("storage_map")?.apply {
            title = getString(R.string.privacy_storage_map, config.storageMappings.size)
            summary = if (config.storageMappings.isEmpty()) {
                getString(R.string.privacy_storage_map_desc)
            } else {
                config.storageMappings.joinToString("\n")
            }
        }
    }

    private fun refreshContactSummary() {
        findPreference<Preference>("contact_pick")?.title =
                getString(R.string.privacy_contact_pick, config.contactIds.size)
    }

    private fun refreshFingerprintSummary() {
        findPreference<Preference>("fingerprint_device")?.apply {
            title = getString(R.string.privacy_fingerprint_device,
                    "${config.buildManufacturer} ${config.buildModel}")
            summary = "Android ID ${mask(config.androidId)}   IMEI ${mask(config.imei)}\n" +
                    "OAID ${mask(config.oaid)}   Wi-Fi ${config.wifiMac}"
        }
    }

    private fun clipboardLabel(mode: Int): String {
        return when (mode) {
            PrivacyConfig.CLIPBOARD_EMPTY -> getString(R.string.privacy_clipboard_empty)
            PrivacyConfig.CLIPBOARD_PASSTHROUGH -> getString(R.string.privacy_clipboard_pass)
            else -> getString(R.string.privacy_clipboard_isolated)
        }
    }

    private fun locationLabel(mode: Int): String {
        return when (mode) {
            1 -> getString(R.string.privacy_location_empty)
            2 -> getString(R.string.privacy_location_fake)
            else -> getString(R.string.privacy_location_real)
        }
    }

    private fun proxyLabel(): String {
        if (config.proxyType == PrivacyConfig.PROXY_NONE || config.proxyHost.isEmpty()) {
            return getString(R.string.privacy_proxy_none)
        }
        val type = if (config.proxyType == PrivacyConfig.PROXY_SOCKS5) {
            getString(R.string.privacy_proxy_socks)
        } else {
            getString(R.string.privacy_proxy_http)
        }
        return "$type ${config.proxyHost}:${config.proxyPort}"
    }

    private fun mask(value: String?): String {
        if (value.isNullOrEmpty()) return "-"
        if (value.length <= 6) return value
        return value.substring(0, 3) + "…" + value.substring(value.length - 3)
    }

    private fun toast(resId: Int) {
        Toast.makeText(requireContext(), resId, Toast.LENGTH_SHORT).show()
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

}
