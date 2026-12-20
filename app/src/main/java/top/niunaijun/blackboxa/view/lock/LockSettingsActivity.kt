package top.niunaijun.blackboxa.view.lock

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.AppLockManager
import top.niunaijun.blackboxa.view.base.BaseActivity
import kotlin.math.roundToInt

/**
 * Material 3 settings screen for the app lock, duress password and icon/lock screen disguise.
 */
class LockSettingsActivity : BaseActivity() {

    private lateinit var enableSwitch: MaterialSwitch
    private lateinit var heroSubtitle: TextView
    private lateinit var passwordTitle: TextView
    private lateinit var passwordSummary: TextView
    private lateinit var duressSummary: TextView
    private lateinit var disguiseSummary: TextView
    private lateinit var lockNowButton: MaterialButton

    private var updatingSwitch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lock_settings)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar_layout)
                ?: findViewById(R.id.toolbar)
        if (toolbar != null) {
            initToolbar(toolbar, R.string.app_lock, true)
        }
        bindViews()
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        if (::enableSwitch.isInitialized) refreshUi()
    }

    private fun bindViews() {
        enableSwitch = findViewById(R.id.lockEnableSwitch)
        heroSubtitle = findViewById(R.id.lockHeroSubtitle)
        passwordTitle = findViewById(R.id.lockPasswordTitle)
        passwordSummary = findViewById(R.id.lockPasswordSummary)
        duressSummary = findViewById(R.id.lockDuressSummary)
        disguiseSummary = findViewById(R.id.lockDisguiseSummary)
        lockNowButton = findViewById(R.id.lockNowButton)

        enableSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitch) return@setOnCheckedChangeListener
            if (isChecked && !AppLockManager.hasPassword(this)) {
                promptNewPassword {
                    AppLockManager.setEnabled(this, true)
                    AppLockManager.markUnlocked()
                    refreshUi()
                }
                refreshUi()
            } else {
                AppLockManager.setEnabled(this, isChecked)
                if (isChecked) AppLockManager.markUnlocked() else AppLockManager.lock()
                refreshUi()
            }
        }

        findViewById<android.view.View>(R.id.lockPasswordRow).setOnClickListener {
            if (AppLockManager.hasPassword(this)) changePassword() else promptNewPassword { refreshUi() }
        }
        findViewById<android.view.View>(R.id.lockDuressRow).setOnClickListener {
            if (!AppLockManager.hasPassword(this)) {
                toast(R.string.lock_password_required)
            } else {
                promptDuress()
            }
        }
        findViewById<android.view.View>(R.id.lockDisguiseRow).setOnClickListener {
            if (!AppLockManager.isEnabled(this)) {
                toast(R.string.lock_password_required)
            } else {
                promptDisguise()
            }
        }
        lockNowButton.setOnClickListener {
            if (AppLockManager.isEnabled(this)) {
                AppLockManager.lock()
                startActivity(Intent(this, LockActivity::class.java))
                try {
                    finishAffinity()
                } catch (_: Throwable) {
                }
            } else {
                toast(R.string.lock_password_required)
            }
        }
    }

    private fun refreshUi() {
        val enabled = AppLockManager.isEnabled(this)
        val hasPassword = AppLockManager.hasPassword(this)

        updatingSwitch = true
        enableSwitch.isChecked = enabled
        updatingSwitch = false

        heroSubtitle.setText(if (enabled) R.string.lock_hero_active else R.string.lock_hero_inactive)
        passwordTitle.setText(if (hasPassword) R.string.lock_change_password
                else R.string.lock_set_password)
        passwordSummary.text = if (hasPassword) getString(R.string.lock_password_set) else ""

        duressSummary.setText(if (AppLockManager.hasDuress(this)) R.string.lock_duress_set
                else R.string.lock_duress_unset)
        disguiseSummary.setText(if (AppLockManager.disguise(this)
                        == AppLockManager.DISGUISE_CALCULATOR) {
            R.string.lock_disguise_calculator
        } else {
            R.string.lock_disguise_none
        })
        lockNowButton.isEnabled = enabled
    }

    // ------------------------------------------------------------------
    // Password dialogs
    // ------------------------------------------------------------------

    private fun promptNewPassword(onDone: () -> Unit) {
        val layout = passwordLayout(confirm = true)
        val newInput = layout.getChildAt(0) as TextInputLayout
        val confirmInput = layout.getChildAt(1) as TextInputLayout
        val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.lock_set_password)
                .setView(layout)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val password = text(newInput)
                if (password.isEmpty()) {
                    toast(R.string.lock_password_empty)
                    return@setOnClickListener
                }
                if (password != text(confirmInput)) {
                    toast(R.string.lock_password_mismatch)
                    return@setOnClickListener
                }
                AppLockManager.setPassword(this, password)
                AppLockManager.setNumericPassword(this, password.all { it.isDigit() })
                dialog.dismiss()
                onDone()
                refreshUi()
            }
        }
        dialog.show()
    }

    private fun changePassword() {
        val layout = passwordLayout(confirm = true, withOld = true)
        val oldInput = layout.getChildAt(0) as TextInputLayout
        val newInput = layout.getChildAt(1) as TextInputLayout
        val confirmInput = layout.getChildAt(2) as TextInputLayout
        val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.lock_change_password)
                .setView(layout)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val old = text(oldInput)
                val password = text(newInput)
                if (!AppLockManager.verify(this, old)) {
                    toast(R.string.lock_wrong_old_password)
                    return@setOnClickListener
                }
                if (password.isEmpty()) {
                    toast(R.string.lock_password_empty)
                    return@setOnClickListener
                }
                if (password != text(confirmInput)) {
                    toast(R.string.lock_password_mismatch)
                    return@setOnClickListener
                }
                val numeric = password.all { it.isDigit() }
                if (!numeric && AppLockManager.disguise(this)
                        == AppLockManager.DISGUISE_CALCULATOR) {
                    AppLockManager.setDisguise(this, AppLockManager.DISGUISE_NONE)
                }
                AppLockManager.setPassword(this, password)
                AppLockManager.setNumericPassword(this, numeric)
                dialog.dismiss()
                refreshUi()
                toast(R.string.lock_password_set)
            }
        }
        dialog.show()
    }

    private fun promptDuress() {
        val builder = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.lock_duress)
                .setMessage(R.string.lock_duress_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.lock_set_password, null)
        if (AppLockManager.hasDuress(this)) {
            builder.setNeutralButton(R.string.lock_duress_remove) { _, _ ->
                AppLockManager.setDuress(this, null)
                AppLockManager.setNumericDuress(this, false)
                refreshUi()
            }
        }
        val warningDialog = builder.create()
        warningDialog.setOnShowListener {
            warningDialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                warningDialog.dismiss()
                promptNewDuress()
            }
        }
        warningDialog.show()
    }

    private fun promptNewDuress() {
        val layout = passwordLayout(confirm = true)
        val first = layout.getChildAt(0) as TextInputLayout
        val second = layout.getChildAt(1) as TextInputLayout
        val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.lock_duress)
                .setView(layout)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val password = text(first)
                if (password.isEmpty()) {
                    toast(R.string.lock_password_empty)
                    return@setOnClickListener
                }
                if (password != text(second)) {
                    toast(R.string.lock_password_mismatch)
                    return@setOnClickListener
                }
                if (AppLockManager.disguise(this) == AppLockManager.DISGUISE_CALCULATOR
                        && !password.all { it.isDigit() }) {
                    toast(R.string.lock_disguise_numeric_required)
                    return@setOnClickListener
                }
                AppLockManager.setDuress(this, password)
                AppLockManager.setNumericDuress(this, password.all { it.isDigit() })
                dialog.dismiss()
                refreshUi()
            }
        }
        dialog.show()
    }

    private fun promptDisguise() {
        val labels = arrayOf(
                getString(R.string.lock_disguise_none),
                getString(R.string.lock_disguise_calculator)
        )
        MaterialAlertDialogBuilder(this)
                .setTitle(R.string.lock_disguise)
                .setSingleChoiceItems(labels, AppLockManager.disguise(this)) { dialog, which ->
                    if (which == AppLockManager.DISGUISE_CALCULATOR
                            && (!AppLockManager.isNumericPassword(this)
                            || (AppLockManager.hasDuress(this)
                            && !AppLockManager.isNumericDuress(this)))) {
                        toast(R.string.lock_disguise_numeric_required)
                    } else {
                        AppLockManager.setDisguise(this, which)
                        refreshUi()
                    }
                    dialog.dismiss()
                }
                .show()
    }

    private fun passwordLayout(confirm: Boolean, withOld: Boolean = false): LinearLayout {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        if (withOld) layout.addView(passwordField(R.string.lock_old_password))
        layout.addView(passwordField(R.string.lock_new_password))
        if (confirm) layout.addView(passwordField(R.string.lock_confirm_password))
        return layout
    }

    private fun passwordField(hintRes: Int): TextInputLayout {
        val input = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        return TextInputLayout(this, null,
                com.google.android.material.R.style.Widget_Material3_TextInputLayout_OutlinedBox).apply {
            hint = getString(hintRes)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(input)
            layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
    }

    private fun text(layout: TextInputLayout): String {
        return layout.editText?.text?.toString().orEmpty()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }
}
