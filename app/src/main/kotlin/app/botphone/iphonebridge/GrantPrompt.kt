package app.botphone.iphonebridge

import org.json.JSONObject

/** What the person is asked: [bot] is the connection's label as the control plane sent it (shown as plain text), [appLabel] comes from this phone's own app list. */
data class GrantPromptRequest(val id: String, val pkg: String, val bot: String, val appLabel: String, val expiresAtMs: Long)

/** The pieces of Android the prompt needs; faked in unit tests. */
interface PromptHost {
    /** The launcher label of an installed app, or null when it is not installed (or not launchable). */
    fun appLabel(pkg: String): String?
    fun screenOn(): Boolean
    /** Opens [GrantPromptActivity]; throws when it cannot. */
    fun show(req: GrantPromptRequest)
}

/**
 * The one open "Allow this app for a bot?" question of the control plane (on-phone app grant, Companion 0.3.13). Only the
 * person's tap in [GrantPromptActivity] calls [answer]; there is no op that does, so no bot, token, screen text or
 * control-plane message can answer it. While a prompt is open [isOpen] is true and SafetyPolicy refuses every op but `status`.
 * The answer goes back as one `grant_decision` frame on the credentialed link.
 */
class GrantPrompts(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var current: GrantPromptRequest? = null
    /** Sends one text frame on the control link; false when it is not connected. Set by ByopService. */
    @Volatile var sender: ((String) -> Boolean)? = null

    fun current(): GrantPromptRequest? = current?.takeIf { clock() < it.expiresAtMs }

    fun isOpen(): Boolean = current() != null

    /** False when another prompt is still open. */
    @Synchronized fun begin(req: GrantPromptRequest): Boolean {
        if (current() != null) return false
        current = req
        return true
    }

    /** The person's tap: "once", "always" or "deny". True when the answer left the phone. Answers once; a late or foreign id does nothing. */
    @Synchronized fun answer(id: String, choice: String): Boolean {
        val c = current() ?: return false
        if (c.id != id || choice !in CHOICES) return false
        current = null
        return send(id, choice)
    }

    /** The prompt went away without an answer (Back, Home, another app, time ran out): tells the control plane, which treats it as a timeout. Never a grant. */
    @Synchronized fun dismiss(id: String) {
        val c = current ?: return
        if (c.id != id) return
        current = null
        send(id, "dismissed")
    }

    /** The link dropped or the service stopped: forget the prompt (the control plane times it out). */
    @Synchronized fun clear() { current = null }

    private fun send(id: String, decision: String): Boolean =
        sender?.invoke(JSONObject().put("type", "grant_decision").put("prompt", id).put("decision", decision).toString()) == true

    companion object {
        val CHOICES = setOf("once", "always", "deny")
        val ID_RE = Regex("^gp_[A-Za-z0-9_-]{10,40}$")
        const val MAX_TTL_S = 180
        /** Taps in the first moments are ignored, so a tap that was aimed at something else never answers. */
        const val IGNORE_TAPS_MS = 700L
        val shared = GrantPrompts()

        /** The bot's name as shown: printable characters only, at most 40. */
        fun cleanBot(s: String): String = s.filter { it.code in 32..126 || it.code > 160 }.trim().take(40).ifEmpty { "A bot" }
    }
}
