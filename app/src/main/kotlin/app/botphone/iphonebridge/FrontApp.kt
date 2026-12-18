package app.botphone.iphonebridge

/** One window the accessibility service can see, reduced to what picking the app in front needs. */
data class WinInfo(val kind: Kind, val pkg: String, val active: Boolean = false, val focused: Boolean = false, val layer: Int = 0) {
    enum class Kind { APP, IME, SYSTEM, OVERLAY, OTHER }
}

/** The app in front and how it was found: root | window | event | none. Pure Kotlin, unit tested. */
data class Front(val pkg: String, val source: String)

object FrontApp {
    /**
     * rootInActiveWindow is null or empty on some phones (vivo's Photos), so the answer falls back, in order, to the active, then
     * focused, then top-most application window, then the package of the last window-state event. Keyboards, system bars and
     * overlays are never taken for the app. An unknown front stays unknown: the control plane then refuses (fail closed).
     */
    fun resolve(rootPkg: String, windows: List<WinInfo>, lastEventPkg: String): Front {
        if (rootPkg.isNotEmpty()) return Front(rootPkg, "root")
        val apps = windows.filter { it.kind == WinInfo.Kind.APP && it.pkg.isNotEmpty() }
        val w = apps.firstOrNull { it.active } ?: apps.firstOrNull { it.focused } ?: apps.maxByOrNull { it.layer }
        if (w != null) return Front(w.pkg, "window")
        if (lastEventPkg.isNotEmpty()) return Front(lastEventPkg, "event")
        return Front("", "none")
    }

    /** Only application windows say which app is in front: a keyboard, system bar or overlay never moves the last-seen package. */
    fun tracks(kind: WinInfo.Kind?) = kind == null || kind == WinInfo.Kind.APP

    /** Poll `front` until it names `pkg` (true) or `timeoutMs` passes (false). */
    fun waitFor(pkg: String, timeoutMs: Long, stepMs: Long, front: () -> String, sleep: (Long) -> Unit): Boolean {
        var waited = 0L
        while (true) {
            if (front() == pkg) return true
            if (waited >= timeoutMs) return false
            sleep(stepMs); waited += stepMs
        }
    }

    /** OEM prompts that stand between an app launch and the app; only the owner answers them. Never read, tapped or answered by the Companion. */
    val OWNER_ONLY_PROMPTS = mapOf("com.vivo.appfilter" to "vivo's associated-launch confirmation (关联启动)")

    /** The needs_owner message when a launch of `target` was held by a known OEM prompt in front, else null (the caller answers launch_blocked). */
    fun needsOwner(target: String, front: String): String? {
        val what = OWNER_ONLY_PROMPTS[front] ?: return null
        return "$front is in front: $what is asking the owner to allow Bot Phone Companion to open $target. " +
            "Ask the owner to choose Always open (始终打开) on the phone or on its live page (live_link, mode control); it is asked once per app. " +
            "Then try again. Do not try to read or tap that prompt."
    }
}

/** Which windows a screen read covers. A bottom sheet or dialog is a window of its own, so the active root alone misses it. */
object WindowPick {
    /**
     * Indexes into [wins] of the windows to dump, topmost first: only windows of the app in front (a bottom sheet or dialog, even one
     * Android types as something other than an application window). Windows of any other app (split-screen, floating, picture-in-picture),
     * keyboards, accessibility overlays, system bars and unreadable windows are left out: the control plane's grant check looks at the
     * front app only, so a bot must not be handed another app's text. System prompts only the owner answers (FrontApp.OWNER_ONLY_PROMPTS,
     * permission dialogs) are never read by the Companion. With no known front app nothing is picked and the caller reads the active root.
     */
    fun order(wins: List<WinInfo>, frontPkg: String): List<Int> =
        if (frontPkg.isEmpty()) emptyList() else
            wins.indices.filter { i ->
                val w = wins[i]
                w.pkg == frontPkg && w.kind != WinInfo.Kind.IME && w.kind != WinInfo.Kind.OVERLAY
            }.sortedByDescending { wins[it].layer }
}

/** The name of the screen (activity) in front, which Android only reports through window-state events. */
object ScreenName {
    private val notAnActivity = listOf("android.widget.", "android.view.", "android.app.", "androidx.")

    /** Window-state events also name plain views and dialogs; only a class that can be an activity is remembered. */
    fun plausible(cls: String) = cls.isNotEmpty() && cls.length <= 200 && notAnActivity.none { cls.startsWith(it) }

    /** The activity seen for [pkg], else the title of its window (a launcher names no activity on some phones), else "". */
    fun resolve(pkg: String, seen: Map<String, String>, windowTitle: String): String =
        if (pkg.isEmpty()) "" else seen[pkg]?.takeIf { it.isNotEmpty() } ?: windowTitle.trim().take(100)
}
