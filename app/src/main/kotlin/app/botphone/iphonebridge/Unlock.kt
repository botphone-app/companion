package app.botphone.iphonebridge

import org.json.JSONObject

/**
 * Counts only, for a no_keypad, keypad_not_ready or wrong_pin answer: how many of the ten digit keys were found before and after
 * revealing the keypad, how many swipes it took, whether the system keyguard-dismiss was tried, the package that owns the lock screen,
 * the stage it stopped at, whether the PIN entry view was found, and how far the entry length was from the PIN's length (0 = the
 * same; -1 = one short; never the length itself). Never a PIN, a digit value, a screen text or a node id.
 */
data class KeypadDiag(val digitsBefore: Int, val digitsAfter: Int, val swipes: Int, val dismissTried: Boolean, val keyguardPackage: String,
                      val stage: String = "", val entryFound: Boolean = false, val entryDelta: Int? = null,
                      val signals: List<String> = emptyList(), val nodes: List<String> = emptyList(), val firstSwipe: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("digits_before", digitsBefore).put("digits_after", digitsAfter)
        .put("swipes", swipes).put("first_swipe", firstSwipe).put("dismiss_tried", dismissTried).put("keyguard_package", keyguardPackage.take(80))
        .also { j ->
            if (stage.isNotEmpty()) j.put("stage", stage.take(20))
            j.put("entry_found", entryFound)
            entryDelta?.let { j.put("entry_delta", it.coerceIn(-16, 16)) }
            if (signals.isNotEmpty()) j.put("signals", org.json.JSONArray(signals.take(8).map { it.take(24) }))
            // Only when the PIN entry view was not found: a redacted outline of the keyguard (see NodeSummary), never typed input.
            if (!entryFound && nodes.isNotEmpty()) j.put("nodes", org.json.JSONArray(nodes.take(NodeSummary.MAX_NODES).map { it.take(NodeSummary.MAX_LINE) }))
        }
}

/** What typing the PIN did, as far as the keypad goes (not whether the phone then unlocked). NOT_READY: a full entry was not on the field, nothing was submitted.
 *  UNLOCKED_ELSEWHERE: the keyguard went away on its own while waiting for the pad (face unlock or a trusted unlock): nothing was typed. */
enum class PinEntry { TYPED, NO_KEYPAD, NOT_READY, UNLOCKED_ELSEWHERE }

/** One look at the keyguard's PIN pad: how many digit keys, whether they are all visible, the PIN entry view (found, visible, focused, how long) and where things are. Counts and bounds only. */
data class PadSnap(val keys: Int, val allKeysVisible: Boolean, val entryFound: Boolean, val entryVisible: Boolean, val entryFocused: Boolean,
                   val entryLength: Int, val geometry: String, val keyguardKeys: Int = 0, val signals: Set<String> = emptySet()) {
    /**
     * The pad can take a PIN: all ten keys drawn and visible, and either
     *  - the PIN entry view (the password-flagged field) is found, visible and focused (0.3.16's rule), or
     *  - no entry view is found (OriginOS' bouncer shows dots we cannot see as a password field, Dec 18 2026) and the ten clickable keys are in the
     *    keyguard's own window ([KeyguardPackages]) together with a PIN-specific sign of the bouncer ([BouncerSignals.PIN_SPECIFIC]: a PIN entry
     *    class or id, or the prompt; a delete or Enter key alone is not enough). A SIM or PUK bouncer is never usable, with or without an entry view.
     *    An entry view that is found but not
     *    visible and focused is still "not ready": that is an animating bouncer, never a reason to fall back to the signals.
     */
    val usable get() = keys >= 10 && allKeysVisible && "sim_pin" !in signals &&
        (if (entryFound) entryVisible && entryFocused else keyguardKeys >= 10 && signals.any { it in BouncerSignals.PIN_SPECIFIC })
}

/** Which windows are the lock screen's own: exactly the system UI, or a package that names a keyguard. Not "lock" (deskclock, a lock-screen widget app, ...). */
object KeyguardPackages {
    fun matches(pkg: String) = pkg == "com.android.systemui" || pkg.contains("keyguard", ignoreCase = true)
}

/** What one accessibility node looks like, as plain values, so the bouncer and redaction rules can be tested without Android. */
data class NodeSketch(val cls: String, val viewId: String, val text: String, val desc: String, val bounds: String,
                      val clickable: Boolean, val visible: Boolean, val password: Boolean = false)

/**
 * Signs that a lock screen window is the PIN bouncer, beyond the ten digit keys (which the caller also needs, clickable, in the keyguard's
 * own package window). Names only. The OriginOS ids and texts are the AOSP/vivo ones we expect; [NodeSummary] tells us the real ones when a run still fails.
 */
object BouncerSignals {
    /** The signs that say "this is the PIN bouncer" by themselves; delete, Enter and emergency are on other screens too. */
    val PIN_SPECIFIC = setOf("pin_id", "pin_class", "prompt")
    private val SIM = Regex("(?<![a-z])sim(?![a-z])|sim_?pin|sim_?puk|puk|SIM卡", RegexOption.IGNORE_CASE)
    private val PIN_ID = Regex("pin_?entry|pinview|pin_view|password_?entry|passwordtextview|pass_?word_?view|pin_text|keyguard_pin|bouncer", RegexOption.IGNORE_CASE)
    private val PIN_CLASS = Regex("PinEntry|PasswordTextView|PinView|PassWordView|PasswordEntry|KeyguardPin|PwdView|PasswordView", RegexOption.IGNORE_CASE)
    private val DELETE_ID = Regex("delete_button|key_delete|backspace|delete_key", RegexOption.IGNORE_CASE)
    private val DELETE_LABEL = Regex("^(delete|backspace)$|删除|退格", RegexOption.IGNORE_CASE)
    private val ENTER_ID = Regex("key_enter|enter_key|ok_button|confirm_button", RegexOption.IGNORE_CASE)
    private val ENTER_LABEL = Regex("^(enter|ok)$|确定|确认", RegexOption.IGNORE_CASE)
    private val EMERGENCY_ID = Regex("emergency|ecall", RegexOption.IGNORE_CASE)
    private val EMERGENCY_LABEL = Regex("emergency call|紧急呼叫|紧急电话|紧急拨号|紧急通话", RegexOption.IGNORE_CASE)
    private val PROMPT = Regex("enter (your )?(pin|password)|输入(密码|pin)|请输入(密码|pin)", RegexOption.IGNORE_CASE)

    fun of(n: NodeSketch): Set<String> {
        if (!n.visible) return emptySet()
        val id = n.viewId.substringAfterLast('/')
        val label = n.text.ifEmpty { n.desc }.trim()
        val out = linkedSetOf<String>()
        if (n.password) out += "entry_view"
        if (PIN_CLASS.containsMatchIn(n.cls)) out += "pin_class"
        if (PIN_ID.containsMatchIn(id)) out += "pin_id"
        if (DELETE_ID.containsMatchIn(id) || DELETE_LABEL.containsMatchIn(n.desc.trim()) || DELETE_LABEL.containsMatchIn(label)) out += "delete_key"
        if (ENTER_ID.containsMatchIn(id) || ENTER_LABEL.containsMatchIn(n.desc.trim())) out += "enter_key"
        if (EMERGENCY_ID.containsMatchIn(id) || EMERGENCY_LABEL.containsMatchIn(label)) out += "emergency"
        if (PROMPT.containsMatchIn(n.text) || PROMPT.containsMatchIn(n.desc)) out += "prompt"
        if (SIM.containsMatchIn(id) || SIM.containsMatchIn(n.text) || SIM.containsMatchIn(n.desc)) out += "sim_pin"     // a SIM or PUK bouncer: never type the phone's PIN there
        out.remove("entry_view")      // the entry view has its own rule in PadSnap
        return out
    }
}

/**
 * The redacted outline of the keyguard's nodes sent with a no_keypad whose entry view was not found, so one more run can fix the rule without
 * uiautomator: class, view id, bounds and, only for the few words a bouncer uses, the label. Any other text or description is replaced by
 * "#<length>" (a notification title, a clock, a name); a password-like node never shows a label; digit keys are left out; nothing typed is read.
 */
object NodeSummary {
    const val MAX_NODES = 40
    const val MAX_LINE = 120
    /** Exact phrases only, anchored and without wildcards: a lock-screen notification must never match ("Your PIN was reset", "Forgot password?" are redacted). */
    private val VOCAB = Regex("^(enter pin|enter your pin|enter password|enter your password|输入密码|输入pin|请输入密码|请输入pin|emergency call|紧急呼叫|紧急电话|紧急拨号|紧急通话|delete|backspace|删除|退格|ok|enter|确定|确认|cancel|取消|back|返回|try again|重试)$", RegexOption.IGNORE_CASE)
    private val DIGIT_RUN = Regex("[0-9]{2,}")
    private val SECRETISH = Regex("PinEntry|PasswordTextView|PinView|PassWordView|PasswordEntry|Pwd|Password|EditText|TextInput", RegexOption.IGNORE_CASE)

    fun label(n: NodeSketch): String {
        val raw = n.text.ifEmpty { n.desc }.trim()
        if (raw.isEmpty()) return ""
        if (n.password || SECRETISH.containsMatchIn(n.cls) || DIGIT_RUN.containsMatchIn(raw) || raw.length > 30 || !VOCAB.matches(raw)) return "#" + raw.length
        return raw
    }

    fun line(n: NodeSketch): String =
        (n.cls.substringAfterLast('.') + "|" + n.viewId.substringAfterLast('/') + "|" + label(n) + "|" + n.bounds + if (n.clickable) "|c" else "")
            .replace(Regex("[\\u0000-\\u001f]"), " ").take(MAX_LINE)
}

/**
 * What the entry view's length means while the PIN is typed. Before the last digit it must equal the digits pressed so far (else a key was
 * dropped: nothing can have been submitted). Once every digit is pressed the try is spent either way: on a pad that needs Enter the
 * entry still shows the full length and Enter is pressed; on an auto-confirm pad Android has already checked the PIN and, if it was
 * wrong, cleared the entry, so a short or empty entry then means "submitted", never "not submitted".
 */
object PinTyping {
    /** After pressing digit number [pressed] (1-based, not the last): the entry is as long as expected, or the view was not found (null). */
    fun onTrack(pressed: Int, entryLength: Int?) = entryLength == null || entryLength == pressed
    /** After the last digit: press Enter only when the entry still shows the whole PIN. */
    fun needsEnter(entryLength: Int?, pinLength: Int) = entryLength == pinLength
    /**
     * After the last digit on a pad with no entry view we cannot see the length. The screen is looked at again first: Enter is pressed only when
     * the pad still shows ten keys, ten of them in the keyguard's own window, with at least the bouncer signs it had before, and a visible Enter key.
     * On an auto-confirm pad that has already checked the PIN Enter does nothing. A key that was dropped cannot be seen without the entry view, so
     * Enter then submits a short PIN and that costs one try (the cost of typing blind). Pad gone but the keyguard still up: nothing is pressed, NOT_READY.
     */
    fun blindPadHolds(before: Set<String>, now: PadSnap) = now.keys >= 10 && now.keyguardKeys >= 10 && now.signals.containsAll(before) && "sim_pin" !in now.signals
    fun blindEnter(padHolds: Boolean, enterKeyVisible: Boolean) = padHolds && enterKeyVisible
}

enum class KeepStep { NONE, POKE, REWAKE }

/**
 * Keeping the lock screen alive through one unlock attempt (Dec 18 2026: a vivo/OriginOS lock screen times out about 7.6 s after a wake and an app's
 * screen wakelock does not stop that). Every [POKE_MS] the attempt asks again for the bouncer (a visible keep-screen-on window and a dismiss
 * request count as activity); if the screen went off meanwhile it is woken again, at most [MAX_REWAKES] times, instead of failing.
 */
object KeepAlive {
    const val POKE_MS = 5_000L
    const val MAX_REWAKES = 3
    fun next(now: Long, lastPoke: Long, interactive: Boolean) = when {
        !interactive -> KeepStep.REWAKE
        now - lastPoke >= POKE_MS -> KeepStep.POKE
        else -> KeepStep.NONE
    }
}

/** Ready means usable on two looks about 300 ms apart that show the same positions: the bouncer has stopped animating. */
object PadReadiness {
    const val STABLE_MS = 300L
    fun stable(a: PadSnap, b: PadSnap) = a.usable && b.usable && a.geometry == b.geometry && a.keys == b.keys && a.signals == b.signals && a.entryFound == b.entryFound
}

/**
 * The `unlock` op (the person's opt-in exception to "bots never type PINs"). Only runs when: the person enabled it in this app, a `wake`
 * op from the authenticated control plane came in the last [WAKE_WINDOW_MS] (one unlock per wake), the phone is paused-free and the
 * indicator is shown, and the person has tries left. It answers {unlocked, reason} (plus count-only `keypad` diagnostics for no_keypad, keypad_not_ready and wrong_pin); the PIN is never part of a result, an error
 * or a log line. Bot screen reads are held while it runs.
 */
class UnlockFlow(
    private val actions: PhoneActions,
    private val safety: SafetyPolicy,
    private val pins: PinVault?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    @Volatile private var wokeAt = 0L

    fun noteWake() { wokeAt = clock() }

    fun noteLock() { wokeAt = 0L }

    fun run(): JSONObject {
        safety.checkWake()
        val p = pins
        if (p == null || !p.hasPin && !p.lockedOut) return result(false, "not_enabled")
        if (p.lockedOut) return result(false, "attempts_exhausted")
        if (!p.enabled) return result(false, "not_enabled")
        val t = clock()
        if (wokeAt == 0L || t - wokeAt > WAKE_WINDOW_MS || t < wokeAt) return result(false, "needs_wake")
        wokeAt = 0L
        safety.readsHeld = true
        val hold = actions.holdAwake()
        try {
            val s = actions.screen()
            if (!s.locked) {
                if (s.keyguard) actions.dismissKeyguard()
                return result(true, "already_unlocked")
            }
            val pin = p.beginAttempt() ?: return result(false, if (p.lockedOut) "attempts_exhausted" else "no_pin")
            val typed = try { actions.enterPin(pin) } catch (e: OpError) { p.refund(); throw OpError(e.code, e.message ?: "") }
            if (typed == PinEntry.UNLOCKED_ELSEWHERE) {
                p.refund()
                if (actions.screen().keyguard) actions.dismissKeyguard()
                return result(true, "already_unlocked")
            }
            if (typed != PinEntry.TYPED) {
                // Nothing was submitted (no pad, or the pad was not ready, or the entry was not the full PIN): no try is used up.
                p.refund()
                val r = result(false, if (typed == PinEntry.NO_KEYPAD) "no_keypad" else "keypad_not_ready")
                actions.keypadDiag()?.let { r.put("keypad", it.toJson()) }
                return r
            }
            var tries = 0
            while (actions.screen().locked && tries++ < SETTLE_POLLS) sleep(SETTLE_MS)
            if (actions.screen().locked) {
                // A full PIN plus Enter went in and the keyguard stayed locked: this one counts.
                val r = result(false, if (p.failed()) "attempts_exhausted" else "wrong_pin")
                actions.keypadDiag()?.let { r.put("keypad", it.toJson()) }
                return r
            }
            p.succeeded()
            actions.dismissKeyguard()
            return result(true, "unlocked")
        } finally {
            safety.readsHeld = false
            hold.close()
        }
    }

    /**
     * The temporary try-cap raise (see [PinVault.raiseCap]). [minutes] null reads the state; 0 ends a raise; 1 to 1440 starts one (only while a PIN is stored and on).
     * Answers {enabled, tries_cap, tries_left, expires_in_s} and never anything of the PIN. Ending is always allowed, also while paused.
     */
    fun cap(minutes: Int?): JSONObject {
        val p = pins ?: return JSONObject().put("enabled", false).put("tries_cap", PinVault.MAX_ATTEMPTS).put("tries_left", 0).put("expires_in_s", 0)
        if (minutes != null) {
            if (minutes == 0) p.endCap()
            else {
                safety.checkWake()
                if (!p.raiseCap(minutes)) throw OpError("not_enabled", "unlock after a remote wake is off on this phone, or the time is not 1 to ${PinVault.OVERRIDE_MAX_MINUTES} minutes")
            }
        }
        return JSONObject().put("enabled", p.enabled).put("tries_cap", p.maxAttempts()).put("tries_left", p.attemptsLeft).put("expires_in_s", p.capRemainingS())
    }

    /** Removes the PIN and turns the feature off. Allowed even while paused: wiping is always the safe direction. */
    fun wipe(): JSONObject { pins?.wipe(); return JSONObject().put("wiped", true) }

    private fun result(ok: Boolean, reason: String) = JSONObject().put("unlocked", ok).put("reason", reason)

    companion object {
        const val WAKE_WINDOW_MS = 120_000L
        private const val SETTLE_POLLS = 8
        private const val SETTLE_MS = 400L
    }
}
