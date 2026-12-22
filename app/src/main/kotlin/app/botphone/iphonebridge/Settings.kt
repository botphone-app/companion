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

    /** "Drive my iPhone" link to Bot Phone (a Companion in iphone_bridge mode). Private app storage only. */
    var linkServer: String
        get() = prefs.getString("link_server", BuildConfig.DEFAULT_SERVER_URL) ?: BuildConfig.DEFAULT_SERVER_URL
        set(v) = prefs.edit().putString("link_server", v).apply()
    var linkCredential: String?
        get() = prefs.getString("link_credential", null)
        set(v) = prefs.edit().apply { if (v == null) remove("link_credential") else putString("link_credential", v) }.apply()

    /** A browser sign-in in progress for "Drive my iPhone": the request id, the match code it shows and the secret verifier (never in a URL). */
    var pendingRequest: String?
        get() = prefs.getString("pending_request", null)
        set(v) = prefs.edit().apply { if (v == null) remove("pending_request") else putString("pending_request", v) }.apply()
    var pendingMatch: String
        get() = prefs.getString("pending_match", "") ?: ""
        set(v) = prefs.edit().putString("pending_match", v).apply()
    var pendingVerifier: String?
        get() = prefs.getString("pending_verifier", null)
        set(v) = prefs.edit().apply { if (v == null) remove("pending_verifier") else putString("pending_verifier", v) }.apply()
    var pendingSince: Long
        get() = prefs.getLong("pending_since", 0L)
        set(v) = prefs.edit().putLong("pending_since", v).apply()
    fun clearPending() { prefs.edit().remove("pending_request").remove("pending_match").remove("pending_verifier").remove("pending_since").apply() }

    fun regenerateToken() { prefs.edit().remove("token").apply() }

    var calibration: Calibration
        get() = prefs.getString("calibration", null)?.let { runCatching { Api.calibrationFromJson(it) }.getOrNull() } ?: Calibration()
        set(v) = prefs.edit().putString("calibration", Api.calibrationJson(v).toString()).apply()
}
