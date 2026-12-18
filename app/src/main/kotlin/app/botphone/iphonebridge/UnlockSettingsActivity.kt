package app.botphone.iphonebridge

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The only place the phone's PIN is ever typed for Bot Phone: opt-in, on this phone, in this screen. FLAG_SECURE keeps it out of
 * screenshots, screen recording and the recents thumbnail; the PIN is not logged and the fields are cleared as soon as it is saved.
 * Bots cannot reach this screen (this app is on the never-touch list) and botphone.app has no way to enter or read a PIN.
 */
class UnlockSettingsActivity : Activity() {
    private lateinit var vault: PinVault
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
        vault = PinVault.forContext(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    override fun onResume() { super.onResume(); render("") }

    private fun text(t: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setPadding(0, 12, 0, 12); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun pinField(hint: String) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        filters = arrayOf(android.text.InputFilter.LengthFilter(16))
    }

    private fun render(message: String) {
        content.removeAllViews()
        content.addView(text("Unlock after a remote wake", 22f, true))
        content.addView(text("Optional and off by default. When it is on, and a bot or you wake this phone from Bot Phone, the app can type your " +
            "phone PIN on the lock screen so the phone opens by itself. The PIN stays on this phone, encrypted with a key that never leaves it, " +
            "and is never sent to Bot Phone. Anyone who can wake this phone through your Bot Phone account can then open it, so turn it on only if you accept that. " +
            "Three wrong tries and it switches itself off and wipes the PIN."))
        if (message.isNotEmpty()) content.addView(text(message).apply { setTextColor(0xFF1A5FB4.toInt()) })
        when {
            vault.enabled -> {
                content.addView(text("On. ${vault.attemptsLeft} tries left.", 18f, true))
                val raised = vault.capRemainingS()
                if (raised > 0) content.addView(text("The limit is raised to ${vault.maxAttempts()} tries for ${(raised + 59) / 60} more minutes (you turned that on at botphone.app). It ends by itself.", 14f).apply { setTextColor(0xFF1A5FB4.toInt()) })
                content.addView(Button(this).apply { text = "Turn off and wipe the PIN"; isAllCaps = false; setOnClickListener { vault.wipe(); render("Turned off. The PIN is wiped from this phone.") } })
                content.addView(text("To change the PIN, turn this off and on again.", 13f))
            }
            else -> {
                if (vault.lockedOut) content.addView(text("It switched itself off after three wrong tries and the PIN was wiped. Enter the PIN again to turn it back on.").apply { setTextColor(0xFFB00020.toInt()) })
                val a = pinField("Phone PIN (4 to 16 digits)")
                val b = pinField("Type it again")
                content.addView(a); content.addView(b)
                content.addView(Button(this).apply {
                    text = "Turn on"; isAllCaps = false
                    setOnClickListener {
                        val p1 = a.text.toString(); val p2 = b.text.toString()
                        a.text.clear(); b.text.clear()
                        when {
                            !PinVault.validPin(p1) -> render("The PIN must be 4 to 16 digits. Pattern and password locks are not supported.")
                            p1 != p2 -> render("The two entries differ. Nothing was saved.")
                            else -> { vault.enable(p1); render("Turned on.") }
                        }
                    }
                })
            }
        }
    }
}
