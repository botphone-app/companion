package app.botphone.iphonebridge

import android.content.Context

/** "Use this phone" mode state. The credential never leaves private app storage (backup is off in the manifest). */
class ByopSettings(context: Context) {
    private val p = context.getSharedPreferences("byop", Context.MODE_PRIVATE)
    var server: String
        get() = p.getString("server", BuildConfig.DEFAULT_SERVER_URL) ?: BuildConfig.DEFAULT_SERVER_URL
        set(v) = p.edit().putString("server", v).apply()
    var credential: String?
        get() = p.getString("credential", null)
        set(v) = p.edit().apply { if (v == null) remove("credential") else putString("credential", v) }.apply()
    var phoneName: String?
        get() = p.getString("phone_name", null)
        set(v) = p.edit().apply { if (v == null) remove("phone_name") else putString("phone_name", v) }.apply()
    /** Pause was removed in 0.3.22. A phone saved as paused by an older build comes back unpaused: nothing reads the key and the service deletes it. */
    fun dropLegacyPause() { if (p.contains("paused")) p.edit().remove("paused").apply() }
    /**
     * The person has not started the link (or pressed Stop or Unlink since): boot and update must not bring it back. True until a
     * Start, so an update from a build that never wrote this key (0.3.2 and older) never restarts a link the person had stopped.
     */
    var stopped: Boolean
        get() = p.getBoolean("stopped", AutoStart.STOPPED_DEFAULT)
        set(v) = p.edit().putBoolean("stopped", v).apply()
    /** The person pressed Stop (or Unlink wrote it): the key is present and true. An untouched default is not a decision. */
    val stoppedByPerson: Boolean
        get() = p.contains("stopped") && p.getBoolean("stopped", false)
    /** A browser sign-in in progress: the request id and the secret verifier (private storage only; never in a URL). */
    var pendingRequest: String?
        get() = p.getString("pending_request", null)
        set(v) = p.edit().apply { if (v == null) remove("pending_request") else putString("pending_request", v) }.apply()
    var pendingMatch: String
        get() = p.getString("pending_match", "") ?: ""
        set(v) = p.edit().putString("pending_match", v).apply()
    var pendingVerifier: String?
        get() = p.getString("pending_verifier", null)
        set(v) = p.edit().apply { if (v == null) remove("pending_verifier") else putString("pending_verifier", v) }.apply()
    var pendingSince: Long
        get() = p.getLong("pending_since", 0L)
        set(v) = p.edit().putLong("pending_since", v).apply()
    /** The guided walk through the setup steps is running (after linking, or after Fix). Off once everything is green. */
    var guided: Boolean
        get() = p.getBoolean("guided", false)
        set(v) = p.edit().putBoolean("guided", v).apply()
    var a11yTried: Boolean
        get() = p.getBoolean("a11y_tried", false)
        set(v) = p.edit().putBoolean("a11y_tried", v).apply()
    fun clearPending() { p.edit().remove("pending_request").remove("pending_match").remove("pending_verifier").remove("pending_since").apply() }
    val paired get() = credential != null
    fun clear() { p.edit().remove("credential").remove("phone_name").remove("paused").remove("stopped").putBoolean("guided", false).putBoolean("a11y_tried", false).apply(); clearPending() }
}
