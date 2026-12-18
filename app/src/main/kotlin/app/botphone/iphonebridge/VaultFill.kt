package app.botphone.iphonebridge

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Saved-login fills on a linked phone. The control plane sends one login for one fill (`vault_fill`);
 * it is held here in memory for a few seconds, handed to Android's autofill framework only when the screen in front is the
 * saved app signed by the saved key, and wiped at once. Nothing is written to disk or to a log, and no op, reply or error
 * ever carries a username or a password: the reply is `signed_in` or a refusal with a fixed reason code.
 *
 * Everything here is plain Kotlin so it is unit tested on the JVM; the Android parts are VaultAutofillService,
 * VaultAuthActivity and the accessibility service's drive of the autofill suggestion.
 */

/** The fixed reason codes of a refusal (the same words as the control plane's vault.REASONS). */
object VaultReasons {
    const val WRONG_APP = "wrong_app"
    const val CERT_UNREADABLE = "cert_unreadable"
    const val CERT_MISMATCH = "cert_mismatch"
    const val WEBVIEW = "webview"
    const val NO_FOCUSED_FIELD = "no_focused_field"
    const val NOT_A_LOGIN_SCREEN = "not_a_login_screen"
    const val MULTIPLE_PASSWORD_FIELDS = "multiple_password_fields"
    const val REVEALED = "revealed"
    const val AUTOFILL_OFF = "autofill_off"
    const val APP_BLOCKED = "app_blocked"
    const val INSECURE_LINK = "insecure_link"
    const val FIELD_NOT_FILLED = "field_not_filled"
    val ALL = setOf(WRONG_APP, CERT_UNREADABLE, CERT_MISMATCH, WEBVIEW, NO_FOCUSED_FIELD, NOT_A_LOGIN_SCREEN,
        MULTIPLE_PASSWORD_FIELDS, REVEALED, AUTOFILL_OFF, APP_BLOCKED, INSECURE_LINK, FIELD_NOT_FILLED)
}

/** What the control plane asked for. toString never shows the values. */
class VaultRequest(val pkg: String, val cert: String, val username: CharArray, val password: CharArray) {
    fun wipe() { username.fill('\u0000'); password.fill('\u0000') }
    override fun toString() = "VaultRequest($pkg)"
}

object VaultArgs {
    private val pkgRe = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val certRe = Regex("^[0-9a-f]{64}$")
    const val MAX_VALUE = 500

    /** Validates `vault_fill` arguments. The OpError text never repeats a value. */
    fun parse(a: JSONObject): VaultRequest {
        val pkg = a.optString("package")
        if (!pkgRe.matches(pkg) || pkg.length > 200) throw OpError("bad_request", "package must be an Android package name")
        val cert = a.optString("cert_sha256").lowercase()
        if (!certRe.matches(cert)) throw OpError("bad_request", "cert_sha256 must be 64 hex characters")
        val u = a.optString("username"); val p = a.optString("password")
        if (u.isEmpty() || u.length > MAX_VALUE || p.isEmpty() || p.length > MAX_VALUE) throw OpError("bad_request", "username and password must be 1-$MAX_VALUE characters")
        if (u.any { it.isISOControl() } || p.any { it.isISOControl() }) throw OpError("bad_request", "username and password must not hold control characters")
        return VaultRequest(pkg, cert, u.toCharArray(), p.toCharArray())
    }

    fun parsePackage(a: JSONObject): String {
        val pkg = a.optString("package")
        if (!pkgRe.matches(pkg) || pkg.length > 200) throw OpError("bad_request", "package must be an Android package name")
        return pkg
    }
}

object CertCheck {
    fun sha256Hex(der: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

    /** The app is signed by exactly the saved key: one current signer, whose certificate hash is the saved one. */
    fun matches(expected: String, signers: List<ByteArray>): Boolean =
        signers.size == 1 && sha256Hex(signers[0]) == expected.lowercase()
}

/** One input field of the screen as the autofill structure shows it. */
data class FieldNode(
    val index: Int,
    val editable: Boolean,
    val password: Boolean,
    val visiblePassword: Boolean = false,
    val focused: Boolean = false,
    val web: Boolean = false,
    val visible: Boolean = true,
)

data class FillPlan(val ok: Boolean, val reason: String = "", val username: Int = -1, val password: Int = -1)

/**
 * Which fields may be filled. A login screen shows exactly one password field; the focused field must be that field or the
 * text field just before it (the username). Web content (a WebView or an HTML field) and a visible-text "password" are refused.
 */
object FillPlanner {
    fun plan(fields: List<FieldNode>): FillPlan {
        val inputs = fields.filter { it.editable && it.visible }
        if (inputs.any { it.web }) return FillPlan(false, VaultReasons.WEBVIEW)
        if (inputs.any { it.visiblePassword }) return FillPlan(false, VaultReasons.REVEALED)
        val passwords = inputs.filter { it.password }
        if (passwords.size > 1) return FillPlan(false, VaultReasons.MULTIPLE_PASSWORD_FIELDS)
        val focused = inputs.firstOrNull { it.focused } ?: return FillPlan(false, VaultReasons.NO_FOCUSED_FIELD)
        val pw = passwords.firstOrNull() ?: return FillPlan(false, VaultReasons.NOT_A_LOGIN_SCREEN)
        val user = inputs.lastOrNull { !it.password && it.index < pw.index }
        if (focused.index != pw.index && focused.index != user?.index) return FillPlan(false, VaultReasons.NO_FOCUSED_FIELD)
        return FillPlan(true, "", user?.index ?: -1, pw.index)
    }
}

/**
 * The one armed fill. arm() holds the login for TTL_MS; the autofill service takes it at most once (take()), and whatever
 * happens it is wiped on finish, expiry or the next arm. The op waits on await() for the verdict.
 */
class VaultFillState(private val now: () -> Long = System::currentTimeMillis) {
    private var req: VaultRequest? = null
    private var until = 0L
    private var verdict: String? = null   // "signed_in" or a reason
    private var lastRefusal: String? = null
    private val lock = Object()

    fun arm(r: VaultRequest) = synchronized(lock) {
        req?.wipe()
        req = r; until = now() + TTL_MS; verdict = null; lastRefusal = null
    }

    /** The armed request's package and cert, never its values; null when nothing is armed or it expired. */
    fun peek(): Pair<String, String>? = synchronized(lock) { live()?.let { it.pkg to it.cert } }

    /** The login for one autofill answer. A second take() answers null. The caller wipes the copies it makes. */
    fun take(): Pair<String, String>? = synchronized(lock) {
        val r = live() ?: return null
        val out = String(r.username) to String(r.password)
        r.wipe(); req = null
        out
    }

    /** A refusal that cannot get better (wrong key, web content) ends the fill; others wait for a better screen. */
    fun refuse(reason: String, final: Boolean) = synchronized(lock) {
        if (live() == null || verdict != null) return
        lastRefusal = reason
        if (final) { verdict = reason; req?.wipe(); req = null; lock.notifyAll() }
    }

    fun done() = synchronized(lock) { if (verdict == null) verdict = SIGNED_IN; req?.wipe(); req = null; lock.notifyAll() }

    fun isDone(): Boolean = synchronized(lock) { verdict != null }

    fun cancel() = synchronized(lock) { req?.wipe(); req = null; until = 0; lock.notifyAll() }

    /** Blocks up to timeoutMs; returns "signed_in" or the reason. Always leaves nothing armed. */
    fun await(timeoutMs: Long): String = synchronized(lock) {
        val end = now() + timeoutMs
        while (verdict == null && now() < end) {
            lock.wait(minOf(200L, (end - now()).coerceAtLeast(1)))
        }
        val v = verdict ?: lastRefusal ?: VaultReasons.FIELD_NOT_FILLED
        req?.wipe(); req = null
        verdict = null; lastRefusal = null
        v
    }

    private fun live(): VaultRequest? {
        val r = req ?: return null
        if (now() >= until) { r.wipe(); req = null; return null }
        return r
    }

    companion object {
        const val TTL_MS = 20_000L
        const val SIGNED_IN = "signed_in"
        /** The label on the autofill suggestion the Companion taps (strings.xml vault_chip). */
        const val CHIP_TEXT = "Bot Phone login"
        val shared = VaultFillState()
    }
}

/** Watches whether the Companion is the selected autofill service and calls [resend] (a new hello) when that changes. */
class CapsWatcher(private val read: () -> Boolean, private val resend: () -> Unit) {
    private var last = read()
    fun poll() { val now = read(); if (now != last) { last = now; resend() } }
}
