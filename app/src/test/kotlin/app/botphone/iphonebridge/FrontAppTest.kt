package app.botphone.iphonebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontAppTest {
    private val photos = "com.google.android.apps.photos"
    private fun win(kind: WinInfo.Kind, pkg: String, active: Boolean = false, focused: Boolean = false, layer: Int = 0) = WinInfo(kind, pkg, active, focused, layer)

    @Test fun rootWins() = assertEquals(Front("com.grok", "root"), FrontApp.resolve("com.grok", listOf(win(WinInfo.Kind.APP, photos, active = true)), photos))

    @Test fun nullRootFallsBackToTheActiveApplicationWindow() {
        val w = listOf(win(WinInfo.Kind.IME, "com.vivo.ime", layer = 9), win(WinInfo.Kind.APP, "com.grok", layer = 1), win(WinInfo.Kind.APP, photos, active = true, layer = 2))
        assertEquals(Front(photos, "window"), FrontApp.resolve("", w, ""))
    }

    @Test fun thenFocusedThenTopMostApplicationWindow() {
        assertEquals(Front("b", "window"), FrontApp.resolve("", listOf(win(WinInfo.Kind.APP, "a", layer = 5), win(WinInfo.Kind.APP, "b", focused = true)), ""))
        assertEquals(Front("a", "window"), FrontApp.resolve("", listOf(win(WinInfo.Kind.APP, "a", layer = 5), win(WinInfo.Kind.APP, "b", layer = 1)), ""))
    }

    @Test fun keyboardsOverlaysAndSystemBarsAreNeverTheApp() {
        val w = listOf(win(WinInfo.Kind.IME, "com.vivo.ime", active = true), win(WinInfo.Kind.OVERLAY, "com.vivo.float", focused = true), win(WinInfo.Kind.SYSTEM, "com.android.systemui", layer = 99))
        assertEquals(Front(photos, "event"), FrontApp.resolve("", w, photos))
    }

    @Test fun emptyApplicationPackageIsSkipped() = assertEquals(Front("b", "window"), FrontApp.resolve("", listOf(win(WinInfo.Kind.APP, "", active = true), win(WinInfo.Kind.APP, "b")), ""))

    @Test fun nothingKnownStaysUnknown() = assertEquals(Front("", "none"), FrontApp.resolve("", emptyList(), ""))
}

class FrontAppWaitTest {
    @Test fun onlyApplicationWindowsMoveTheLastSeenPackage() {
        assertEquals(true, FrontApp.tracks(WinInfo.Kind.APP)); assertEquals(true, FrontApp.tracks(null))
        for (k in listOf(WinInfo.Kind.IME, WinInfo.Kind.SYSTEM, WinInfo.Kind.OVERLAY, WinInfo.Kind.OTHER)) assertEquals(false, FrontApp.tracks(k))
    }

    @Test fun waitForSeesTheAppComeToTheFrontOrGivesUp() {
        var polls = 0; var slept = 0L
        assertEquals(true, FrontApp.waitFor("p", 2000, 250, { if (++polls >= 3) "p" else "launcher" }, { slept += it }))
        assertEquals(500L, slept)
        slept = 0
        assertEquals(false, FrontApp.waitFor("p", 2000, 250, { "ai.x.grok.bot" }, { slept += it }))
        assertEquals(2000L, slept)
    }

    private val photos = "com.google.android.apps.photos"

    @Test fun aKnownOemLaunchPromptInFrontIsNeedsOwner() {
        val m = FrontApp.needsOwner(photos, "com.vivo.appfilter")!!
        assertTrue(m.startsWith("com.vivo.appfilter is in front") && "live_link" in m && "始终打开" in m && m.contains(photos))
    }

    @Test fun anyOtherFrontAppStaysLaunchBlocked() {
        assertEquals(null, FrontApp.needsOwner(photos, "com.vivo.appfilter.evil"))
        assertEquals(null, FrontApp.needsOwner(photos, "com.bbk.launcher2"))
        assertEquals(null, FrontApp.needsOwner(photos, ""))
    }
}
