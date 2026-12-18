package app.botphone.iphonebridge

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * "Allow this app for a bot?": the question of the on-phone app grant (GrantPrompts). It is this app's own screen, so SafetyPolicy
 * already refuses every bot read and tap on it (OWN_PACKAGE is never-touch), and while it is open every op but `status` is refused.
 * FLAG_SECURE keeps it out of screenshots, touches that pass through another window are dropped, and taps in the first moments are
 * ignored. Leaving it (Back, Home, another app, time) is a dismissal, never a grant. The bot's name and the app's label are plain text.
 */
class GrantPromptActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var req: GrantPromptRequest? = null
    private var finished = false
    private lateinit var clock: TextView
    private val buttons = mutableListOf<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setFinishOnTouchOutside(false)
        val r = GrantPrompts.shared.current()
        if (r == null || r.id != intent.getStringExtra(EXTRA_ID)) { finished = true; finish(); return }
        req = r
        setContentView(content(r))
        ui.postDelayed({ buttons.forEach { it.isEnabled = true } }, GrantPrompts.IGNORE_TAPS_MS)
        tick()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun content(r: GrantPromptRequest): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(40), dp(24), dp(24)); setBackgroundColor(Color.WHITE)
        }
        fun text(s: String, sp: Float, bold: Boolean = false, color: Int = 0xFF202124.toInt(), top: Int = 0) = TextView(this).apply {
            text = s; textSize = sp; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(top), 0, 0)
        }
        col.addView(text("Bot Phone", 13f, true, 0xFF5F6368.toInt()))
        col.addView(text("Allow this app for a bot?", 24f, true, top = 8))
        col.addView(text("${r.bot} wants to open", 16f, color = 0xFF3C4043.toInt(), top = 24))
        col.addView(text(r.appLabel, 28f, true, 0xFF1A73E8.toInt(), top = 4))
        col.addView(text(r.pkg, 13f, color = 0xFF5F6368.toInt(), top = 2))
        col.addView(text("It could then see and use only this app on this phone. You can remove it later in Bot Phone. If you do nothing, nothing is allowed.", 14f, color = 0xFF3C4043.toInt(), top = 20))
        clock = text("", 13f, color = 0xFF5F6368.toInt(), top = 12)
        col.addView(clock)
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        fun button(label: String, primary: Boolean, choice: String) = Button(this).apply {
            text = label; isAllCaps = false; textSize = 16f; isEnabled = false; filterTouchesWhenObscured = true
            setTextColor(if (primary) Color.WHITE else 0xFF1A73E8.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                if (primary) setColor(0xFF1A73E8.toInt()) else { setColor(Color.WHITE); setStroke(dp(1), 0xFFDADCE0.toInt()) }
            }
            setOnClickListener { answer(choice) }
            buttons += this
        }
        val lp = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(10) } }
        col.addView(button("Always allow", true, "always"), lp())
        col.addView(button("Allow once (30 minutes)", false, "once"), lp())
        col.addView(button("Deny", false, "deny"), lp())
        return ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Color.WHITE); addView(col) }
    }

    private fun tick() {
        val r = req ?: return
        val left = ((r.expiresAtMs - System.currentTimeMillis()) / 1000).toInt()
        if (left <= 0) { dismiss(); return }
        clock.text = "Closes in $left s"
        ui.postDelayed({ tick() }, 1000)
    }

    private fun answer(choice: String) {
        val r = req ?: return
        if (finished) return
        finished = true
        if (!GrantPrompts.shared.answer(r.id, choice)) {
            android.widget.Toast.makeText(this, "Could not reach Bot Phone. Nothing was changed.", android.widget.Toast.LENGTH_LONG).show()
        }
        finish()
    }

    private fun dismiss() {
        if (finished) return
        finished = true
        req?.let { GrantPrompts.shared.dismiss(it.id) }
        finish()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.flags and android.view.MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0) return true
        return super.dispatchTouchEvent(ev)
    }

    @Deprecated("Back dismisses the question: nothing is allowed")
    override fun onBackPressed() { dismiss() }

    override fun onStop() { super.onStop(); dismiss() }

    override fun onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy() }

    companion object { const val EXTRA_ID = "app.botphone.iphonebridge.PROMPT_ID" }
}
