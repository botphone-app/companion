package app.botphone.iphonebridge

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout

/**
 * DEBUG BUILDS ONLY (this file lives in src/debug; src/release has a version that does nothing). Lets a test phone that is not a vivo show
 * the vivo-family setup copy, for screenshots and manual checks: a button on the setup screens cycles "as the phone is" -> "pretend vivo" ->
 * "pretend not vivo". It only changes what the setup screen believes; no intent, op or server ever reads it.
 */
object DebugBrand {
    private const val KEY = "debug_brand"
    private fun p(c: Context) = c.getSharedPreferences("debug_brand", Context.MODE_PRIVATE)

    /** The real answer, unless the tester has chosen to pretend. */
    fun vivoFamily(c: Context, real: Boolean): Boolean = when (p(c).getString(KEY, "")) { "vivo" -> true; "other" -> false; else -> real }

    fun controls(c: Context, into: LinearLayout, changed: () -> Unit) {
        val mode = p(c).getString(KEY, "") ?: ""
        val label = when (mode) { "vivo" -> "Debug build: pretending this is a vivo"; "other" -> "Debug build: pretending this is not a vivo"; else -> "Debug build: brand as the phone reports it" }
        into.addView(Button(c).apply {
            text = label; isAllCaps = false
            setOnClickListener { p(c).edit().putString(KEY, when (mode) { "" -> "vivo"; "vivo" -> "other"; else -> "" }).apply(); changed() }
        })
    }
}
