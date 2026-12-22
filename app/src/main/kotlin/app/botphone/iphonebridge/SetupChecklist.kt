package app.botphone.iphonebridge

/** One live reading of everything the setup needs. Built from the system on every return to the app; never cached. */
data class SetupSnapshot(
    val linked: Boolean,
    val notifications: Boolean,
    val accessibility: Boolean,
    val batteryUnrestricted: Boolean,
    val running: Boolean,
    /** Android 13+ sideload: the accessibility switch is greyed out until "Allow restricted settings" is chosen in app info. */
    val restricted: Boolean = false,
    /** The person already opened the accessibility page once (the "Allow restricted settings" menu only exists after that). */
    val a11yTried: Boolean = false,
    val vivoFamily: Boolean = false,
)

enum class SetupStep(val title: String) {
    LINK("Link this phone"),
    NOTIFICATIONS("Allow notifications"),
    ACCESSIBILITY("Turn on the accessibility service"),
    BATTERY("Keep it running in the background"),
    START("Start connection"),
}

object SetupChecklist {
    fun done(s: SetupSnapshot, step: SetupStep): Boolean = when (step) {
        SetupStep.LINK -> s.linked
        SetupStep.NOTIFICATIONS -> s.notifications
        SetupStep.ACCESSIBILITY -> s.accessibility
        SetupStep.BATTERY -> s.batteryUnrestricted
        SetupStep.START -> s.running
    }

    /** The first step that is not done, in order; null when everything is green. */
    fun next(s: SetupSnapshot): SetupStep? = SetupStep.values().firstOrNull { !done(s, it) }

    fun ready(s: SetupSnapshot) = next(s) == null

    /** The checklist ticks only up to and including the next missing step; later steps stay open until reached. */
    fun doneCount(s: SetupSnapshot) = SetupStep.values().count { done(s, it) }

    enum class A11yHelp { NONE, ALLOW_RESTRICTED, CONFIRM_AND_WAIT }

    /**
     * What to tell the person about the accessibility step. Restricted settings only after they tried once and it is still off
     * (the app-info menu entry does not exist before that); never on vivo/iQOO, which has no such menu or row (reported on a vivo, Dec 2026)
     * and shows its own prompt when the switch is tapped; there the step only says to turn the switch on.
     */
    fun a11yHelp(s: SetupSnapshot): A11yHelp = when {
        s.accessibility -> A11yHelp.NONE
        s.restricted && s.a11yTried && !s.vivoFamily -> A11yHelp.ALLOW_RESTRICTED
        else -> A11yHelp.CONFIRM_AND_WAIT
    }

    fun a11yNote(s: SetupSnapshot, h: A11yHelp = a11yHelp(s)): String = when (h) {
        A11yHelp.ALLOW_RESTRICTED ->
            "Android blocks this switch for apps installed outside the Play Store. Tap the button, then in App info look for \"Allow restricted settings\": it is in the \u22EE menu at the top right, or a row near the bottom of App info on some phones. Then come back here."
        A11yHelp.CONFIRM_AND_WAIT -> (if (s.vivoFamily) "Turn on the Bot Phone Companion switch." else "Switch Bot Phone Companion on and confirm the prompt.") +
            if (s.vivoFamily) " On vivo/OriginOS, wait a few seconds on that page before going back: leaving too early switches it off again." else ""
        A11yHelp.NONE -> ""
    }

    /** The step button: the accessibility page, or App info once the restricted-settings hint applies (never on vivo). */
    fun a11yButton(s: SetupSnapshot): String =
        if (a11yHelp(s) == A11yHelp.ALLOW_RESTRICTED) "Allow restricted settings (App info)" else "Open the accessibility page"

    /** True when the step button should open App info rather than the accessibility page. */
    fun a11yOpensAppInfo(s: SetupSnapshot): Boolean = a11yHelp(s) == A11yHelp.ALLOW_RESTRICTED

    /** vivo blocks apps from starting other apps from the background unless this is on; the phone cannot read the switch, so it is a note, not a step. */
    const val VIVO_POPUP_NOTE = "Also allow \"Display pop-up windows while running in the background\" (后台弹出界面) for Bot Phone Companion, or vivo silently stops the app a bot opens (app_open then answers launch_blocked)."

    fun summary(s: SetupSnapshot): String = if (ready(s)) "Ready" else "Next: " + next(s)!!.title

    /** Android 13+ restricted-settings check. appOpRestricted: true/false from the app-ops mode, null when it cannot be read. */
    fun restricted(sdk: Int, appOpRestricted: Boolean?, installedFromStore: Boolean): Boolean =
        sdk >= 33 && (appOpRestricted ?: !installedFromStore)

    fun installedFromStore(installer: String?): Boolean =
        installer == "com.android.vending"

    private val VIVO = setOf("vivo", "iqoo")
    fun vivoFamily(manufacturer: String?, brand: String? = null) =
        manufacturer.orEmpty().lowercase() in VIVO || brand.orEmpty().lowercase() in VIVO
}

/** Best-effort settings screens, tried in order; the last resort is always this app's own info page. */
object SetupIntents {
    const val A11Y_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    /** vivo/iQOO auto-start and background-power screens as (package, class); they differ between OriginOS/Funtouch versions. */
    fun oemBackground(manufacturer: String?, brand: String? = null): List<Pair<String, String>> =
        if (!SetupChecklist.vivoFamily(manufacturer, brand)) emptyList() else listOf(
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
            "com.vivo.abe" to "com.vivo.abe.unifiedpower.UnifiedPowerManagerActivity",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.PurviewTabActivity",
        )

    /** vivo/iQOO per-app "display pop-up windows while running in the background" screens (the app's own detail page first). */
    fun vivoPopups(manufacturer: String?, brand: String? = null): List<Pair<String, String>> =
        if (!SetupChecklist.vivoFamily(manufacturer, brand)) emptyList() else listOf(
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.PurviewTabActivity",
        )

    fun serviceComponent(pkg: String) = pkg + "/" + pkg + ".CompanionAccessibilityService"
}
