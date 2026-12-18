package app.botphone.iphonebridge

import android.content.Context
import java.security.SecureRandom

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    var absolute: Boolean
        get() = prefs.getBoolean("absolute", false)
        set(v) = prefs.edit().putBoolean("absolute", v).apply()

    var port: Int
        get() = prefs.getInt("port", 8765)
        set(v) = prefs.edit().putInt("port", v).apply()

    /** Random bearer token, generated on first run and shown only on this phone's screen. */
    val token: String
        get() = prefs.getString("token", null) ?: ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("token", it).apply() }

    fun regenerateToken() { prefs.edit().remove("token").apply() }

    var calibration: Calibration
        get() = prefs.getString("calibration", null)?.let { runCatching { Api.calibrationFromJson(it) }.getOrNull() } ?: Calibration()
        set(v) = prefs.edit().putString("calibration", Api.calibrationJson(v).toString()).apply()
}
