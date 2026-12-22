package app.botphone.iphonebridge

import android.content.Context
import android.widget.LinearLayout

/** Release builds: no brand override exists. The debug build's version (src/debug) is never compiled into a release APK. */
object DebugBrand {
    fun vivoFamily(c: Context, real: Boolean): Boolean = real
    fun controls(c: Context, into: LinearLayout, changed: () -> Unit) {}
}
