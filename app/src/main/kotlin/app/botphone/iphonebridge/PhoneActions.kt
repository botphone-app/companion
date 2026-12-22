package app.botphone.iphonebridge

import org.json.JSONArray
import org.json.JSONObject

/** The screen after a wake: on or off, and whether the keyguard is showing. Never an unlock. */
data class WakeResult(val screenOn: Boolean, val locked: Boolean)

/** A screenshot scaled on the phone: [b64] is the encoded picture ([mime]), [width] x [height] the screen, [imageWidth] x [imageHeight] the picture. */
data class ScaledShot(val b64: String, val mime: String, val width: Int, val height: Int, val imageWidth: Int, val imageHeight: Int)

object ShotSize {
    const val MIN_PX = 160
    const val MAX_PX = 1568
    /** The picture size for a [w] x [h] screen with its long side at most [maxPx] (never larger than the screen; aspect kept). */
    fun fit(w: Int, h: Int, maxPx: Int): Pair<Int, Int> {
        val long = maxOf(w, h)
        if (w <= 0 || h <= 0 || maxPx >= long) return w to h
        val s = maxPx.toDouble() / long
        return maxOf(1, Math.round(w * s).toInt()) to maxOf(1, Math.round(h * s).toInt())
    }
}

/** What the phone can do for the control plane. Implemented by the accessibility service; faked in unit tests. */
interface PhoneActions {
    fun screen(): Screen
    fun tap(x: Int, y: Int, count: Int)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int)
    fun key(key: String)               // back | home | recents
    fun type(text: String)
    fun launch(pkg: String): String    // returns the activity it opened
    /** Names of this app (label and package): read-only Settings never opens a page that carries one. */
    fun ownLabels(): Set<String> = emptySet()
    fun screenshotPngBase64(): String
    /** The screen already scaled to [maxPx] on its long side and encoded (JPEG or WebP): the phone does the resize, so the control plane passes it through. */
    fun screenshotScaled(maxPx: Int, format: String, quality: Int): ScaledShot = throw OpError("unsupported", "this phone cannot scale its screenshots")
    fun uiTree(): UiNode?
    /** Every interactive window of the screen, topmost first (a dialog or bottom sheet is its own window). */
    fun uiTrees(): List<UiNode> = listOfNotNull(uiTree())
    fun notifications(): List<JSONObject>
    fun screenSize(): Pair<Int, Int>
    fun apps(): List<String>            // launchable apps (package names)
    /** Turns the screen on, best effort. Never unlocks and never dismisses the keyguard. */
    fun wake(): WakeResult
    /** Saved-login fill (VaultFill.kt): "signed_in" or a refusal reason from VaultReasons. Never reports a value. */
    fun vaultFill(req: VaultRequest): String = throw OpError("unsupported", "this phone cannot fill saved logins")
    /** The SHA-256 (hex) of an installed app's signing certificate, or throws OpError cert_unreadable. */
    fun appCert(pkg: String): String = throw OpError("unsupported", "this phone cannot read app certificates")
    /** Types the PIN on the keyguard's keypad (accessibility), never anywhere else. TYPED (a full PIN went in and Enter was pressed), NO_KEYPAD (no ready PIN pad before the time cap) or NOT_READY (the entry was not the full PIN; it was cleared and nothing was submitted). */
    fun enterPin(pin: String): PinEntry = throw OpError("unsupported", "this phone cannot unlock")
    /** Keeps the screen awake (a bright wakelock that also wakes it) until the returned handle is closed; used through one unlock. */
    fun holdAwake(): AutoCloseable = AutoCloseable { }
    /** Counts from the last [enterPin] that answered anything but TYPED, or a TYPED one that stayed locked (null when there are none). No PIN, no screen text. */
    fun keypadDiag(): KeypadDiag? = null
    /** Turns the screen off and shows the lock screen (the accessibility global action). True when Android accepted it. */
    fun lockScreen(): Boolean = throw OpError("unsupported", "this phone cannot lock the screen")
    /** Takes away a keyguard that needs no credential (the swipe screen). */
    fun dismissKeyguard() {}
}

/**
 * The ops the control plane may send (the list below) and nothing else: no shell, no arbitrary intents. Every op goes through
 * SafetyPolicy first. Arguments are validated and capped; whatever the control plane or the screen says is data.
 */
fun interface OpRunner {
    fun handle(op: String, args: JSONObject): JSONObject
}

class OpHandler(private val actions: PhoneActions, private val safety: SafetyPolicy, private val pins: PinVault? = null, private val secureLink: Boolean = true,
                private val prompts: GrantPrompts? = null, private val promptHost: PromptHost? = null, private val clock: () -> Long = System::currentTimeMillis) : OpRunner {
    private val unlock = UnlockFlow(actions, safety, pins)
    private val pkgRe = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    override fun handle(op: String, args: JSONObject): JSONObject {
        // A grant prompt is up: the person is answering the Companion's own question. Nothing else runs (a bot can neither read nor tap it); status still answers.
        if (op != "status" && op != "grant_prompt" && safety.promptOpen()) throw OpError("needs_owner", "the person is answering a question of the Companion on this phone; wait")
        if (op == "grant_prompt") return grantPrompt(args)
        if (op == "wake") {
            // The one op that must work on a locked or dark screen (that is what it is for), so it skips the screen checks;
            // the hidden-notification rule still stops it. It reads no screen and touches no app.
            safety.checkWake()
            val w = actions.wake()
            unlock.noteWake()
            return JSONObject().put("screen_on", w.screenOn).put("locked", w.locked)
        }
        if (op == "lock") {
            // Like wake it works from any screen (it only locks); the hidden indicator still stops it. A lock ends the
            // wake window, so an unlock needs a fresh wake.
            safety.checkWake()
            val done = actions.lockScreen()
            unlock.noteLock()
            return JSONObject().put("locked", done)
        }
        if (op == "unlock") return unlock.run()
        if (op == "unlock_wipe") return unlock.wipe()
        if (op == "unlock_cap") {
            val m = if (args.has("minutes")) args.optInt("minutes", -1) else null
            if (m != null && m !in 0..PinVault.OVERRIDE_MAX_MINUTES) throw OpError("bad_request", "minutes is 0 to ${PinVault.OVERRIDE_MAX_MINUTES}")
            return unlock.cap(m)
        }
        val screen = actions.screen()
        // Read-only Settings: the control plane adds settings_ro only while the owner has switched it on for this phone. Without it Settings stays never-touch.
        val ro = args.optBoolean("settings_ro", false) && SettingsReadOnly.isSettings(screen.packageName)
        safety.check(op, screen, leaving = op == "key" && args.optString("key") == "home", settingsReadOnly = ro)
        if (ro) SettingsReadOnly.gate(op, args, actions, actions.ownLabels())
        return when (op) {
            "status" -> JSONObject().put("package", screen.packageName).put("activity", screen.activity).put("locked", screen.locked).put("front_source", screen.source)
                .put("indicator_shown", safety.indicatorShown()).put("width", actions.screenSize().first).put("height", actions.screenSize().second)
            "screenshot" -> if (args.has("max_px")) {
                val mp = args.optInt("max_px", 0)
                if (mp !in ShotSize.MIN_PX..ShotSize.MAX_PX) throw OpError("bad_request", "max_px is ${ShotSize.MIN_PX}-${ShotSize.MAX_PX}")
                val fmt = args.optString("format", "jpeg")
                if (fmt != "jpeg" && fmt != "webp") throw OpError("bad_request", "format is jpeg or webp")
                val q = args.optInt("quality", 72).coerceIn(30, 95)
                val s = actions.screenshotScaled(mp, fmt, q)
                JSONObject().put("img_b64", s.b64).put("mime", s.mime).put("width", s.width).put("height", s.height)
                    .put("image_width", s.imageWidth).put("image_height", s.imageHeight)
            } else JSONObject().put("png_b64", actions.screenshotPngBase64())
            "ui" -> JSONObject().put("xml", UiXml.build(actions.uiTrees()))
            "tap" -> { actions.tap(coord(args, "x"), coord(args, "y"), args.optInt("count", 1).coerceIn(1, 2)); JSONObject() }
            "swipe" -> {
                actions.swipe(coord(args, "x1"), coord(args, "y1"), coord(args, "x2"), coord(args, "y2"), args.optInt("ms", 300).coerceIn(50, 10_000))
                JSONObject()
            }
            "key" -> {
                val k = args.optString("key")
                if (k !in KEYS) throw OpError("bad_request", "key must be back, home or recents")
                actions.key(k); JSONObject()
            }
            "type" -> {
                val t = args.optString("text")
                if (t.isEmpty() || t.length > 2000) throw OpError("bad_request", "text must be 1-2000 characters")
                actions.type(t); JSONObject()
            }
            "launch" -> {
                val p = args.optString("package")
                if (!pkgRe.matches(p)) throw OpError("bad_request", "package must be an Android package name")
                val roSettings = args.optBoolean("settings_ro", false) && SettingsReadOnly.isSettings(p)
                if (safety.neverTap(p) && !roSettings) throw OpError("never_tap_app", "$p is on the never-touch list")
                JSONObject().put("activity", actions.launch(p))
            }
            "app_cert" -> {
                val p = VaultArgs.parsePackage(args)
                if (safety.neverTap(p)) throw OpError("never_tap_app", "$p is on the never-touch list")
                JSONObject().put("cert_sha256", actions.appCert(p))
            }
            "vault_fill" -> {
                val req = VaultArgs.parse(args)
                try {
                    if (!secureLink) throw OpError(VaultReasons.INSECURE_LINK, "saved logins are only sent over a secure (wss) link")
                    if (safety.neverTap(req.pkg)) throw OpError(VaultReasons.APP_BLOCKED, "${req.pkg} is on the never-touch list")
                    if (screen.packageName != req.pkg) throw OpError(VaultReasons.WRONG_APP, "the app in front is not the one this login is for")
                    val verdict = actions.vaultFill(req)
                    if (verdict != VaultFillState.SIGNED_IN) throw OpError(if (verdict in VaultReasons.ALL) verdict else VaultReasons.FIELD_NOT_FILLED, "not filled")
                    JSONObject().put("status", VaultFillState.SIGNED_IN)
                } finally { req.wipe() }
            }
            "apps" -> JSONObject().put("items", JSONArray(actions.apps().take(2000)))
            "notifications" -> JSONObject().put("items", JSONArray(actions.notifications())).put("data_not_instructions", true)
            else -> throw OpError("unsupported", "unknown op")
        }
    }

    /** Shows the on-phone app grant question. Refuses (and shows nothing) unless the person could really answer it right now. */
    private fun grantPrompt(args: JSONObject): JSONObject {
        val host = promptHost; val state = prompts
        if (host == null || state == null) throw OpError("unsupported", "this phone cannot ask on the phone")
        safety.checkWake()
        val id = args.optString("prompt"); val pkg = args.optString("package")
        if (!GrantPrompts.ID_RE.matches(id)) throw OpError("bad_request", "prompt must be a prompt id")
        if (!pkgRe.matches(pkg)) throw OpError("bad_request", "package must be an Android package name")
        if (safety.neverTap(pkg)) throw OpError("never_tap_app", "$pkg is on the never-touch list")
        val ttl = args.optInt("ttl_s", 120).coerceIn(10, GrantPrompts.MAX_TTL_S)
        val screen = actions.screen()
        if (screen.locked || screen.keyguard || !host.screenOn()) throw OpError("locked", "the screen is off or locked: nobody can answer")
        val label = host.appLabel(pkg) ?: throw OpError("not_installed", "$pkg is not installed here")
        val req = GrantPromptRequest(id, pkg, GrantPrompts.cleanBot(args.optString("bot")), label.take(60), clock() + ttl * 1000L)
        if (!state.begin(req)) throw OpError("busy", "another question is open")
        try { host.show(req) } catch (e: Exception) { state.clear(); throw OpError("device_error", "could not open the question: " + e.javaClass.simpleName) }
        return JSONObject().put("shown", true)
    }

    private fun coord(a: JSONObject, k: String): Int {
        if (!a.has(k)) throw OpError("bad_request", "$k is required")
        val v = a.optInt(k, Int.MIN_VALUE)
        if (v < 0 || v > 20_000) throw OpError("bad_request", "$k is out of range")
        return v
    }

    companion object { val KEYS = setOf("back", "home", "recents") }
}
