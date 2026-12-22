package app.botphone.iphonebridge

/** A refusal or failure an op reports to the control plane: `code` maps to an HTTP status there. */
class OpError(val code: String, message: String) : Exception(message)

/** What the phone is showing right now, as far as the safety checks need. `locked` means a credential is needed (KeyguardManager.isDeviceLocked); `keyguard` is any keyguard at all, including a plain swipe screen. */
data class Screen(val packageName: String, val activity: String = "", val locked: Boolean = false, val passwordFocused: Boolean = false, val source: String = "", val keyguard: Boolean = false)

/**
 * Checked on the phone before every action and screenshot. The control plane applies its own gates too, but
 * only this runs where the foreground app is known for sure. Pure Kotlin so it is unit tested on the JVM.
 */
class SafetyPolicy(private val extraNever: () -> Set<String> = { emptySet() }) {

    /** True while an `unlock` is typing the PIN: no bot may read the screen (or the keypad taps) meanwhile. */
    @Volatile var readsHeld = false

    /** True while the Companion's own app grant question is up (GrantPrompts.isOpen, set by ByopService): every op but `status` is refused, on top of the never-touch rule for this app's own screens. */
    @Volatile var promptOpen: () -> Boolean = { false }

    /** False when Android is hiding the "Bot Phone is controlling this phone" notification: then no op may run. */
    @Volatile var indicatorShown: () -> Boolean = { true }

    /** `wake` only turns the screen on, so a locked screen or a never-touch app in front does not stop it; the hidden indicator still does. */
    fun checkWake() {
        if (promptOpen()) throw OpError("needs_owner", "the person is answering a question of the Companion on this phone; wait")
        if (!indicatorShown()) throw OpError("notification_hidden", "the 'Bot Phone is controlling this phone' notification cannot be shown (notifications are off for the Companion); the owner has to allow them")
    }

    fun neverTap(pkg: String): Boolean {
        val p = pkg.lowercase()
        if (p.isEmpty()) return false
        if (p in EXACT || p in extraNever()) return true
        return PREFIXES.any { p.startsWith(it) } || WORDS.any { p.contains(it) }
    }

    /** `leaving` is the Home key: always allowed out of a never-touch app (it only leaves it). Throws OpError when the op must not run now. `status` is always allowed so the control plane can see why. */
    fun check(op: String, screen: Screen, leaving: Boolean = false, settingsReadOnly: Boolean = false) {
        if (op == "status") return
        if (promptOpen()) throw OpError("needs_owner", "the person is answering a question of the Companion on this phone; wait")
        if (!indicatorShown()) throw OpError("notification_hidden", "the 'Bot Phone is controlling this phone' notification cannot be shown (notifications are off for the Companion); the owner has to allow them")
        if (readsHeld && op in READS) throw OpError("unlock_in_progress", "the phone is being unlocked: screen reads wait until it is done")
        if (screen.locked) throw OpError("locked", "the screen is locked: the owner has to unlock it")
        if (!leaving && neverTap(screen.packageName)) {
            // The one opening: Settings while the owner has switched on read-only Settings (SettingsReadOnly judges every op in it).
            if (!(settingsReadOnly && SettingsReadOnly.isSettings(screen.packageName)))
                throw OpError("never_tap_app", "${screen.packageName} is on the never-touch list (banking, passwords, system settings)")
        }
        if (op == "type" && screen.passwordFocused) throw OpError("password_field", "a password field is focused: bots never type passwords")
    }

    companion object {
        val OWN_PACKAGE = "app.botphone.iphonebridge"
        val READS = setOf("screenshot", "ui", "notifications")
        val EXACT = setOf(
            "com.android.settings", "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.vending",
            "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user", "com.android.systemui",
            "com.lastpass.lpandroid", "com.onepassword.android", "com.agilebits.onepassword", "com.bitwarden.mobile",
            "com.x8bit.bitwarden", "com.keepass2android.keepass2android", "org.keepassdroid", "com.google.android.apps.authenticator2",
            "com.authy.authy", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.coinbase.android",
            OWN_PACKAGE,
        )
        val PREFIXES = listOf("com.android.settings.", "com.samsung.android.samsungpass", "com.samsung.android.spay", "com.miui.securitycenter")
        val WORDS = listOf("bank", "passwordmanager", "banking", "mobilebanking", "wallet", "credit", "paynow", "dbs.", "ocbc", "uob")
    }
}
