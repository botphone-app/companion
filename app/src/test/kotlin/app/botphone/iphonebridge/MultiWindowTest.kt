package app.botphone.iphonebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiWindowTest {
    private fun win(kind: WinInfo.Kind, pkg: String, layer: Int = 0) = WinInfo(kind, pkg, layer = layer)
    private val photos = "com.google.android.apps.photos"

    @Test fun topmostWindowComesFirst() {
        val w = listOf(win(WinInfo.Kind.APP, photos, layer = 1), win(WinInfo.Kind.APP, photos, layer = 3), win(WinInfo.Kind.APP, photos, layer = 2))
        assertEquals(listOf(1, 2, 0), WindowPick.order(w, photos))
    }

    @Test fun equalLayersKeepAndroidsOrder() {
        val w = listOf(win(WinInfo.Kind.APP, "a"), win(WinInfo.Kind.OTHER, "a"))
        assertEquals(listOf(0, 1), WindowPick.order(w, "a"))
    }

    @Test fun keyboardsOverlaysSystemBarsAndUnreadableWindowsAreLeftOut() {
        val w = listOf(win(WinInfo.Kind.IME, "com.vivo.ime", 9), win(WinInfo.Kind.OVERLAY, photos, 8), win(WinInfo.Kind.SYSTEM, "com.android.systemui", 7),
            win(WinInfo.Kind.APP, "", 6), win(WinInfo.Kind.APP, photos, 1))
        assertEquals(listOf(4), WindowPick.order(w, photos))
    }

    @Test fun anUntypedWindowOfTheFrontAppIsReadButNotOfAnotherApp() {
        val w = listOf(win(WinInfo.Kind.OTHER, photos, 5), win(WinInfo.Kind.OTHER, "com.other", 4), win(WinInfo.Kind.APP, photos, 1))
        assertEquals(listOf(0, 2), WindowPick.order(w, photos))
    }

    @Test fun splitScreenFloatingAndPipWindowsOfOtherAppsAreNeverRead() {
        val bank = "com.example.bank"
        val w = listOf(win(WinInfo.Kind.APP, bank, 9), win(WinInfo.Kind.APP, photos, 2), win(WinInfo.Kind.APP, "com.google.android.youtube", 8))
        assertEquals(listOf(1), WindowPick.order(w, photos))
    }

    @Test fun ownerOnlyPromptsAndPermissionDialogsAreNotReadWhileAnotherAppIsInFront() {
        val w = listOf(win(WinInfo.Kind.APP, "com.vivo.appfilter", 9), win(WinInfo.Kind.APP, "com.android.permissioncontroller", 8), win(WinInfo.Kind.APP, photos, 1))
        assertEquals(listOf(2), WindowPick.order(w, photos))
    }

    @Test fun anUnknownFrontAppPicksNothing() = assertTrue(WindowPick.order(listOf(win(WinInfo.Kind.APP, photos)), "").isEmpty())

    @Test fun noWindowsReadsNothingSoTheServiceFallsBackToTheActiveRoot() = assertTrue(WindowPick.order(emptyList(), photos).isEmpty())

    @Test fun oneXmlCarriesEveryWindowTopmostFirstAndSharesTheBudget() {
        val sheet = UiNode("android.widget.TextView", "com.g:id/menu_backup", "备份", pkg = photos, clickable = true, right = 10, bottom = 10)
        val behind = UiNode("android.widget.FrameLayout", "com.g:id/content", pkg = photos, right = 100, bottom = 100)
        val xml = UiXml.build(listOf(sheet, behind))
        assertTrue(xml.indexOf("备份") in 0 until xml.indexOf("com.g:id/content"))
        assertEquals(2, Regex("<node ").findAll(xml).count())
        val big = UiNode("x", children = List(UiXml.MAX_NODES) { UiNode("y") })
        assertEquals(UiXml.MAX_NODES, Regex("<node ").findAll(UiXml.build(listOf(big, big))).count())
    }

    @Test fun aSingleRootBuildsAsBefore() = assertEquals(UiXml.build(UiNode("a")), UiXml.build(listOf(UiNode("a"))))

    @Test fun onlyClassesThatCanBeActivitiesAreRemembered() {
        assertTrue(ScreenName.plausible("gu"))
        assertTrue(ScreenName.plausible("com.bbk.launcher2.Launcher"))
        assertTrue(!ScreenName.plausible("android.widget.FrameLayout") && !ScreenName.plausible("android.view.View") && !ScreenName.plausible(""))
    }

    @Test fun theScreenIsTheSeenActivityOfTheFrontAppElseItsWindowTitle() {
        val seen = mapOf(photos to "gu")
        assertEquals("gu", ScreenName.resolve(photos, seen, "Photos"))
        assertEquals("Home screen", ScreenName.resolve("com.bbk.launcher2", seen, " Home screen "))
        assertEquals("", ScreenName.resolve("com.bbk.launcher2", seen, ""))
        assertEquals("", ScreenName.resolve("", seen, "x"))
    }

    @Test fun aMenuShapedTreeOfOver100NodesSurvivesTheXmlWithItsIdsAndTexts() {
        // action_bar_root > content > og_bento_menu_content_container > ... 21 deep, 112 nodes, as SRE's uiautomator dump of Photos' menu
        fun branch(depth: Int, leaves: Int): UiNode =
            if (depth == 0) UiNode("android.widget.TextView", "com.google.android.apps.photos:id/og_bento_card_title", "t$leaves", pkg = photos, clickable = true, right = 10, bottom = 10)
            else UiNode("android.view.ViewGroup", "com.google.android.apps.photos:id/og_bento_container_$depth", pkg = photos, right = 10, bottom = 10,
                children = if (depth == 12) List(8) { branch(0, it) } + branch(depth - 1, 0) else listOf(branch(depth - 1, 0)))
        val menu = UiNode("android.widget.FrameLayout", "com.google.android.apps.photos:id/action_bar_root", pkg = photos, right = 10, bottom = 10, children =
            listOf(UiNode("android.widget.FrameLayout", "android:id/content", pkg = photos, right = 10, bottom = 10, children = listOf(branch(21, 0)))))
        val xml = UiXml.build(menu)
        assertEquals(1 + 1 + 21 + 8 + 1, Regex("<node ").findAll(xml).count())
        assertTrue(xml.contains("og_bento_container_1\"") && xml.contains("text=\"t7\""))
    }
}
