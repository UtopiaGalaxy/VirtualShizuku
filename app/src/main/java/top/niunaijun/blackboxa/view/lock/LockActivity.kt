package top.niunaijun.blackboxa.view.lock

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import top.niunaijun.blackbox.privacy.PrivacyWiper
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.AppLockManager
import top.niunaijun.blackboxa.view.launcher.LaunchLoadingActivity
import top.niunaijun.blackboxa.view.launcher.LauncherActivity
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Full screen lock / disguise. With the calculator disguise selected the activity renders a
 * working calculator; entering the password followed by "=" unlocks the sandbox. The duress
 * password looks like a normal unlock from the outside but destroys every virtual space instead.
 */
class LockActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var failures = 0
    private var blockedUntil = 0L
    private var busy = false

    private var calcDisplay: TextView? = null
    private var expression: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AppLockManager.isEnabled(this)) {
            goToLauncher()
            return
        }
        if (AppLockManager.isUnlocked()) {
            goToLauncher()
            return
        }
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE)
        if (AppLockManager.disguise(this) == AppLockManager.DISGUISE_CALCULATOR) {
            showCalculator()
        } else {
            showPasswordScreen()
        }
    }

    override fun onBackPressed() {
        // The lock screen must be left through the password (or by going home) only.
        moveTaskToBack(true)
    }

    // ------------------------------------------------------------------
    // Standard password screen
    // ------------------------------------------------------------------

    private fun showPasswordScreen() {
        val root = columnRoot()
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_lock_outline)
            setBackgroundResource(R.drawable.bg_lock_icon_badge)
            imageTintList = ColorStateList.valueOf(
                    themeColor(com.google.android.material.R.attr.colorOnPrimary, Color.WHITE))
            setPadding(dp(14), dp(14), dp(14), dp(14))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(icon, LinearLayout.LayoutParams(dp(64), dp(64)).apply {
            bottomMargin = dp(20)
        })
        root.addView(title(getString(R.string.lock_title)))
        root.addView(subtitle(getString(R.string.lock_subtitle)))

        val input = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            textSize = 18f
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val inputLayout = TextInputLayout(this, null,
                com.google.android.material.R.style.Widget_Material3_TextInputLayout_OutlinedBox).apply {
            hint = getString(R.string.lock_password_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(input)
        }
        root.addView(inputLayout, matchWidth())
        val unlock = MaterialButton(this).apply {
            text = getString(R.string.lock_unlock)
            isAllCaps = false
        }
        unlock.setOnClickListener { attempt(input.text.toString()) }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attempt(input.text.toString())
                true
            } else {
                false
            }
        }
        root.addView(unlock, matchWidth())
        setContentView(root)
        input.requestFocus()
    }

    // ------------------------------------------------------------------
    // Calculator disguise
    // ------------------------------------------------------------------

    private fun showCalculator() {
        val root = columnRoot()
        calcDisplay = TextView(this).apply {
            text = "0"
            textSize = 34f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(24, 32, 24, 32)
            setTextColor(Color.DKGRAY)
            maxLines = 2
        }
        root.addView(calcDisplay!!, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.2f))

        val grid = GridLayout(this).apply {
            columnCount = 4
            rowCount = 5
            setPadding(8, 8, 8, 24)
        }
        val labels = listOf(
                "C", "⌫", "÷", "×",
                "7", "8", "9", "−",
                "4", "5", "6", "+",
                "1", "2", "3", "=",
                "0", ".", "", ""
        )
        for ((index, label) in labels.withIndex()) {
            if (label.isEmpty()) {
                grid.addView(View(this), cellParams(index))
                continue
            }
            val button = Button(this).apply {
                text = label
                textSize = 22f
                isAllCaps = false
                setOnClickListener { onCalculatorKey(label) }
            }
            grid.addView(button, cellParams(index))
        }
        root.addView(grid, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 3.5f))
        setContentView(root)
    }

    private fun cellParams(index: Int): GridLayout.LayoutParams {
        val params = GridLayout.LayoutParams()
        params.width = 0
        params.height = 0
        params.rowSpec = GridLayout.spec(index / 4, 1, 1f)
        params.columnSpec = GridLayout.spec(index % 4, 1, 1f)
        params.setMargins(6, 6, 6, 6)
        return params
    }

    private fun onCalculatorKey(key: String) {
        if (busy) return
        when (key) {
            "C" -> {
                expression = ""
                calcDisplay?.text = "0"
            }
            "⌫" -> {
                if (expression.isNotEmpty()) {
                    expression = expression.substring(0, expression.length - 1)
                }
                calcDisplay?.text = if (expression.isEmpty()) "0" else expression
            }
            "=" -> {
                if (expression.isEmpty()) return
                // Password first: the calculation result must never reveal it.
                if (AppLockManager.isDuress(this, expression)) {
                    runDuress()
                    return
                }
                if (AppLockManager.verify(this, expression)) {
                    unlock()
                    return
                }
                val result = evaluate(expression)
                expression = if (result == null) "" else format(result)
                calcDisplay?.text = if (result == null) getString(R.string.lock_calc_error)
                else format(result)
            }
            else -> {
                expression += key
                calcDisplay?.text = expression
            }
        }
    }

    private fun evaluate(raw: String): Double? {
        val text = raw.replace("×", "*").replace("÷", "/").replace("−", "-")
        var operatorIndex = -1
        var operator = ' '
        for (i in 1 until text.length) {
            val c = text[i]
            if ((c == '+' || c == '-' || c == '*' || c == '/')
                    && text[i - 1] != 'E') {
                operatorIndex = i
                operator = c
                break
            }
        }
        return try {
            if (operatorIndex < 0) {
                text.toDoubleOrNull()
            } else {
                val left = text.substring(0, operatorIndex).toDoubleOrNull() ?: return null
                val right = text.substring(operatorIndex + 1).toDoubleOrNull() ?: return null
                when (operator) {
                    '+' -> left + right
                    '-' -> left - right
                    '*' -> left * right
                    '/' -> if (right == 0.0) null else left / right
                    else -> null
                }
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun format(value: Double): String {
        if (value == value.roundToLong().toDouble() && Math.abs(value) < 1e12) {
            return value.roundToLong().toString()
        }
        return value.toString()
    }

    // ------------------------------------------------------------------
    // Unlock / duress
    // ------------------------------------------------------------------

    private fun attempt(password: String) {
        if (busy) return
        val now = System.currentTimeMillis()
        if (now < blockedUntil) {
            val seconds = ((blockedUntil - now) / 1000L + 1).toInt()
            Toast.makeText(this, getString(R.string.lock_cooldown, seconds),
                    Toast.LENGTH_SHORT).show()
            return
        }
        if (AppLockManager.isDuress(this, password)) {
            runDuress()
            return
        }
        if (AppLockManager.verify(this, password)) {
            unlock()
            return
        }
        failures++
        if (failures >= 5) {
            failures = 0
            blockedUntil = now + 30_000L
            Toast.makeText(this, getString(R.string.lock_cooldown, 30),
                    Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, R.string.lock_wrong, Toast.LENGTH_SHORT).show()
        }
    }

    private fun unlock() {
        if (busy) return
        busy = true
        AppLockManager.markUnlocked()
        val nextPackage = intent.getStringExtra(EXTRA_NEXT_PACKAGE)
        if (!nextPackage.isNullOrEmpty()) {
            LaunchLoadingActivity.start(this, nextPackage,
                    intent.getIntExtra(EXTRA_NEXT_USER, 0),
                    intent.getStringExtra(EXTRA_NEXT_LABEL) ?: nextPackage, null)
        } else {
            startActivity(Intent(this, LauncherActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }

    private fun runDuress() {
        if (busy) return
        busy = true
        // Same visual as a normal unlock, but the sandbox is destroyed in the background.
        val root = columnRoot()
        val progress = TextView(this).apply {
            text = getString(R.string.lock_unlocking)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        root.addView(progress)
        setContentView(root)
        Thread {
            try {
                PrivacyWiper.wipeEverything()
                AppLockManager.clearAll(this)
            } catch (t: Throwable) {
                // Ignore: the wipe is best effort, but never reveal what happened.
            }
            handler.postDelayed({
                finishAffinity()
                Process.killProcess(Process.myPid())
            }, 600)
        }.start()
    }

    private fun goToLauncher() {
        startActivity(Intent(this, LauncherActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    // ------------------------------------------------------------------
    // Layout helpers
    // ------------------------------------------------------------------

    private fun columnRoot(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 96, 48, 48)
            setBackgroundColor(themeColor(android.R.attr.colorBackground, Color.WHITE))
        }
    }

    private fun themeColor(attr: Int, fallback: Int): Int {
        val typed = obtainStyledAttributes(intArrayOf(attr))
        val color = typed.getColor(0, fallback)
        typed.recycle()
        return color
    }

    private fun title(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 12)
            setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun subtitle(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 32)
        }
    }

    private fun matchWidth(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        const val EXTRA_NEXT_PACKAGE = "next_package"
        const val EXTRA_NEXT_USER = "next_user"
        const val EXTRA_NEXT_LABEL = "next_label"
    }
}
