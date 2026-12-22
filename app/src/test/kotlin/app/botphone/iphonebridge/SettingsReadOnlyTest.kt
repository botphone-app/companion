package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val S = SettingsReadOnly.PKG

private fun node(cls: String, top: Int, text: String = "", id: String = "", clickable: Boolean = false, kids: List<UiNode> = emptyList(),
                 checkable: Boolean = false, checked: Boolean = false, editable: Boolean = false, progress: Boolean = false,
                 password: Boolean = false, desc: String = "", pkg: String = S) =
    UiNode(cls, id, text, desc, pkg, clickable, checked, false, password, 0, top, 1000, top + 100, kids, checkable, editable, progress)

private fun title(t: String) = node("android.widget.TextView", 100, t)
private fun row(t: String, top: Int, vararg extra: UiNode) =
    node("android.widget.LinearLayout", top, clickable = true, kids = listOf(node("android.widget.TextView", top, t)) + extra)
private fun page(vararg kids: UiNode) = UiNode("android.widget.FrameLayout", "", pkg = S, right = 1000, bottom = 2400, children = kids.toList())

private class RoActions(var trees: List<UiNode>, activity: String = ".Settings") : PhoneActions by FakeActions(Screen(S, activity)) {
    var activity = activity
    val log = mutableListOf<String>()
    override fun screen() = Screen(S, activity)
    override fun uiTrees() = trees
    override fun uiTree() = trees.firstOrNull()
    override fun screenSize() = 1000 to 2400
    override fun tap(x: Int, y: Int, count: Int) { log += "tap $x $y" }
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) { log += "swipe" }
    override fun key(key: String) { log += "key $key" }
    override fun type(text: String) { log += "type" }
    override fun launch(pkg: String): String { log += "launch $pkg"; return ".Settings" }
    override fun ownLabels() = setOf("app.botphone.iphonebridge", "Bot Phone Companion")
}

class SettingsReadOnlyTest {
    private val plainRow = row("Notifications", 400)
    private val switchRow = row("Wi-Fi", 600, node("android.widget.Switch", 600, checkable = true))
    private val checkRow = row("Boxes", 700, node("android.widget.CheckBox", 700, checkable = true))
    private val sliderRow = row("Volume", 800, node("android.widget.SeekBar", 800, progress = true))
    private val unknownRow = row("Odd", 900, node("com.vivo.common.widget.VivoToggle", 900))
    private val editRow = row("Name", 1000, node("android.widget.EditText", 1000, editable = true))

    private fun scroll(vararg rows: UiNode, x1: Int = 500, y1: Int = 450, x2: Int = 500, y2: Int = 0, ms: Int = 300) =
        SettingsReadOnly.checkScroll(listOf(page(title("Settings"), *rows)), x1, y1, x2, y2, ms, 2400)

    @Test fun aVerticalSwipeOnPlainRowsIsAScroll() = assertNull(scroll(plainRow))

    @Test fun aSwipeOnASwitchCheckboxSliderOrEditorIsRefusedWhateverTheWidgetIsCalled() {
        for ((top, r) in listOf(600 to switchRow, 700 to checkRow, 800 to sliderRow, 1000 to editRow))
            assertNotNull("swipe at $top", scroll(r, y1 = top + 50, y2 = top - 400))
        assertNull("an unknown widget class on its own is only a scroll start", scroll(unknownRow, y1 = 950, y2 = 500))
        assertNotNull(scroll(row("A", 400, node("android.widget.ImageView", 400, checked = true))))
    }

    @Test fun onlyMostlyVerticalSwipesAreScrolls() {
        assertNotNull("horizontal drag", scroll(plainRow, x1 = 100, y1 = 450, x2 = 900, y2 = 450))
        assertNotNull("diagonal drag", scroll(plainRow, x1 = 100, y1 = 450, x2 = 600, y2 = 150))
        assertNotNull("no movement", scroll(plainRow, y1 = 450, y2 = 450))
        assertNotNull("missing end", scroll(plainRow, x2 = -1))
        assertNotNull("nothing under the start", SettingsReadOnly.checkScroll(listOf(page(plainRow)), 500, 2500, 500, 2000))
        val other = UiNode("android.widget.FrameLayout", pkg = "com.example", right = 1000, bottom = 2400)
        assertNotNull("not Settings", SettingsReadOnly.checkScroll(listOf(other), 5, 5, 5, 500))
    }

    @Test fun sensitivePagesAreFoundByActivityAndByTitleInBothLanguages() {
        for (a in listOf(".password.ChooseLockPassword", ".biometrics.fingerprint.FingerprintSettings", ".DevelopmentSettingsDashboardActivity", ".accounts.AccountDashboard", ".SubSettings\$AccessibilitySettingsActivity"))
            assertNotNull(a, SettingsReadOnly.sensitive(a, emptyList(), 2400))
        for (t in listOf("Security & privacy", "Developer options", "Reset options", "Wallet", "Accessibility", "Passwords & accounts", "锁屏密码", "指纹与密码", "开发者选项", "恢复出厂设置", "无障碍"))
            assertNotNull(t, SettingsReadOnly.sensitive(".SubSettings", listOf(page(title(t))), 2400))
        assertNotNull(SettingsReadOnly.sensitive(".SubSettings", listOf(page(title("Bot Phone Companion"))), 2400, setOf("Bot Phone Companion")))
        assertNull(SettingsReadOnly.sensitive(".SubSettings", listOf(page(title("Notifications"))), 2400))
        assertNull(SettingsReadOnly.sensitive(".SubSettings", listOf(page(title("通知类短信"))), 2400))
        val low = node("android.widget.TextView", 2000, "Security")
        assertNull("only the title band counts", SettingsReadOnly.sensitive(".SubSettings", listOf(page(title("Apps"), low)), 2400))
    }

    private fun handler(a: RoActions) = OpHandler(a, SafetyPolicy())
    private fun call(h: OpHandler, op: String, args: String = "{}") =
        JSONObject(LinkSession(h).reply("""{"id":1,"op":"$op","args":$args}""")!!)
    private fun code(r: JSONObject) = r.getJSONObject("error").getString("code")

    @Test fun withoutTheOwnersSwitchSettingsStaysNeverTouch() {
        val a = RoActions(listOf(page(title("Settings"), plainRow)))
        val h = handler(a)
        assertEquals("never_tap_app", code(call(h, "tap", """{"x":500,"y":450}""")))
        assertEquals("never_tap_app", code(call(h, "launch", """{"package":"com.android.settings"}""")))
        assertTrue(a.log.isEmpty())
    }

    @Test fun withTheSwitchTheBotReadsAndScrollsButEveryTapAndKeystrokeIsRefused() {
        val a = RoActions(listOf(page(title("Settings"), plainRow, switchRow)))
        val h = handler(a)
        assertTrue(call(h, "ui", """{"settings_ro":true}""").getBoolean("ok"))
        assertTrue(call(h, "screenshot", """{"settings_ro":true}""").getBoolean("ok"))
        assertTrue(call(h, "swipe", """{"x1":500,"y1":450,"x2":500,"y2":0,"settings_ro":true}""").getBoolean("ok"))
        for (xy in listOf(450 to 500, 650 to 500)) assertEquals(SettingsReadOnly.REFUSED, code(call(h, "tap", """{"x":${xy.second},"y":${xy.first},"settings_ro":true}""")))
        assertEquals(SettingsReadOnly.REFUSED, code(call(h, "tap", """{"x":500,"y":450,"count":2,"settings_ro":true}""")))
        assertEquals(SettingsReadOnly.REFUSED, code(call(h, "type", """{"text":"wifi","settings_ro":true}""")))
        assertEquals(SettingsReadOnly.REFUSED, code(call(h, "swipe", """{"x1":500,"y1":650,"x2":500,"y2":350,"settings_ro":true}""")))
        assertEquals(SettingsReadOnly.REFUSED, code(call(h, "swipe", """{"x1":100,"y1":450,"x2":900,"y2":450,"settings_ro":true}""")))
        assertTrue("nothing was tapped, typed or swiped on a control: ${a.log}", a.log.none { it.startsWith("tap") || it == "type" } && a.log == listOf("swipe"))
    }

    @Test fun aSwipeMustBeLongAndQuickEnoughToBeAScrollNotATapOrALongPress() {
        assertNull("a normal scroll", scroll(plainRow, y1 = 450, y2 = 0, ms = 300))
        assertNull("a quick fling", scroll(plainRow, y1 = 450, y2 = 0, ms = 50))
        assertNull("the slowest allowed", scroll(plainRow, y1 = 450, y2 = 0, ms = SettingsReadOnly.MAX_SCROLL_MS))
        assertNotNull("3 px straight down is a tap", scroll(plainRow, y1 = 450, y2 = 453))
        assertNotNull("199 px", scroll(plainRow, y1 = 450, y2 = 251))
        assertNotNull("under 15% of a tall screen", scroll(plainRow, y1 = 450, y2 = 100))
        assertNull("just over 15% of the screen", scroll(plainRow, y1 = 450, y2 = 89))
        assertNotNull("slow and short is a long press", scroll(plainRow, y1 = 450, y2 = 430, ms = 2000))
        assertNotNull("slow and long is still refused", scroll(plainRow, y1 = 450, y2 = 0, ms = SettingsReadOnly.MAX_SCROLL_MS + 1))
        assertNotNull("a very slow one", scroll(plainRow, y1 = 450, y2 = 0, ms = 10_000))
        val small = SettingsReadOnly.checkScroll(listOf(page(title("Settings"), plainRow)), 500, 450, 500, 240, 300, 800)
        assertNull("on a small screen 200 px is the floor", small)
        assertNotNull(SettingsReadOnly.checkScroll(listOf(page(title("Settings"), plainRow)), 500, 450, 500, 260, 300, 800))
    }

    @Test fun throughTheHandlerTinySlowAndLongPressSwipesAreRefusedAndNothingIsDispatched() {
        val a = RoActions(listOf(page(title("Settings"), plainRow, row("Odd", 900, node("com.vivo.common.widget.VivoToggle", 900)))))
        val h = handler(a)
        for (args in listOf(
            """{"x1":500,"y1":450,"x2":500,"y2":453,"ms":50}""",
            """{"x1":500,"y1":950,"x2":500,"y2":953,"ms":50}""",
            """{"x1":500,"y1":450,"x2":500,"y2":470,"ms":10000}""",
            """{"x1":500,"y1":450,"x2":500,"y2":0,"ms":10000}""",
            """{"x1":500,"y1":450,"x2":500,"y2":0,"ms":1500}""",
            """{"x1":500,"y1":450,"x2":500,"y2":300}""",
            """{"x1":500,"y1":450,"x2":500,"y2":450,"ms":5000}""",
        )) assertEquals(args, SettingsReadOnly.REFUSED, code(call(h, "swipe", args.dropLast(1) + ""","settings_ro":true}""")))
        assertTrue("nothing reached the screen: ${a.log}", a.log.isEmpty())
        assertTrue(call(h, "swipe", """{"x1":500,"y1":450,"x2":500,"y2":0,"ms":1000,"settings_ro":true}""").getBoolean("ok"))
        assertEquals(listOf("swipe"), a.log)
    }

    @Test fun launchOpensSettingsOnlyWithTheSwitch() {
        val a = RoActions(emptyList())
        val h = handler(a)
        assertTrue(call(h, "launch", """{"package":"com.android.settings","settings_ro":true}""").getBoolean("ok"))
        assertEquals(listOf("launch com.android.settings"), a.log)
        assertEquals("never_tap_app", code(call(h, "launch", """{"package":"com.android.settings"}""")))
        assertEquals("never_tap_app", code(call(h, "launch", """{"package":"com.android.settings.intelligence","settings_ro":true}""")))
    }

    @Test fun otherOpsAndKeysAreRefusedInSettings() {
        val a = RoActions(listOf(page(title("Settings"), plainRow)))
        val h = handler(a)
        assertEquals(SettingsReadOnly.REFUSED, code(call(h, "key", """{"key":"recents","settings_ro":true}""")))
        assertEquals(SettingsReadOnly.REFUSED, code(call(h, "vault_fill", """{"settings_ro":true}""")))
        assertTrue(call(h, "key", """{"key":"back","settings_ro":true}""").getBoolean("ok"))
    }

    @Test fun aSensitivePageRefusesEverythingButBackAndHome() {
        val a = RoActions(listOf(page(title("Security"), plainRow)))
        val h = handler(a)
        for (op in listOf("tap" to """{"x":500,"y":450,"settings_ro":true}""", "screenshot" to """{"settings_ro":true}""", "ui" to """{"settings_ro":true}""",
            "swipe" to """{"x1":5,"y1":450,"x2":5,"y2":100,"settings_ro":true}"""))
            assertEquals(op.first, SettingsReadOnly.SENSITIVE, code(call(h, op.first, op.second)))
        assertTrue(call(h, "key", """{"key":"back","settings_ro":true}""").getBoolean("ok"))
        a.activity = ".password.ChooseLockPassword"; a.trees = listOf(page(title("Hello"), plainRow))
        assertEquals(SettingsReadOnly.SENSITIVE, code(call(h, "ui", """{"settings_ro":true}""")))
    }

    @Test fun theFlagDoesNothingOutsideSettings() {
        val a = FakeActions(Screen("com.example.mail"))
        val r = call(OpHandler(a, SafetyPolicy()), "tap", """{"x":4,"y":4,"settings_ro":true}""")
        assertTrue(r.getBoolean("ok")); assertEquals(listOf("tap 4 4 1"), a.log)
    }
}
