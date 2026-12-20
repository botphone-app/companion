package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakeActions(var screen: Screen = Screen("com.example.mail")) : PhoneActions {
    val log = mutableListOf<String>()
    override fun screen() = screen
    override fun tap(x: Int, y: Int, count: Int) { log += "tap $x $y $count" }
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) { log += "swipe $x1 $y1 $x2 $y2 $ms" }
    override fun key(key: String) { log += "key $key" }
    override fun type(text: String) { log += "type ${text.length}" }
    override fun launch(pkg: String): String { log += "launch $pkg"; return ".Main" }
    override fun screenshotPngBase64() = "UE5H"
    override fun uiTree() = UiNode("android.widget.TextView", "com.x:id/t", "a < b & \"c\"", pkg = "com.example.mail", clickable = true, right = 100, bottom = 50)
    override fun notifications() = listOf(JSONObject().put("title", "hi"))
    override fun screenSize() = 1080 to 2400
    override fun apps() = listOf("com.example.mail", "com.google.android.apps.photos")
    var wakeResult = WakeResult(screenOn = true, locked = false)
    override fun wake(): WakeResult { log += "wake"; return wakeResult }
    var lockAccepted = true
    override fun lockScreen(): Boolean { log += "lock"; return lockAccepted }
    var pinEntry = PinEntry.TYPED
    var unlockOnPin = true
    val typedPins = mutableListOf<String>()
    var held = 0
    var releasedAt = -1
    override fun holdAwake(): AutoCloseable { held++; log += "hold"; return AutoCloseable { log += "release" } }
    override fun enterPin(pin: String): PinEntry { log += "enterPin"; typedPins += pin; if (pinEntry == PinEntry.TYPED && unlockOnPin) screen = screen.copy(locked = false, keyguard = true); return pinEntry }
    override fun dismissKeyguard() { log += "dismiss"; screen = screen.copy(keyguard = false) }
    var diagOut: KeypadDiag? = null
    override fun keypadDiag() = diagOut
}

class ByopTest {
    private val safety = SafetyPolicy()
    private val fake = FakeActions()
    private val handler = OpHandler(fake, safety)
    private val session = LinkSession(handler)

    private fun send(op: String, args: String = "{}", id: Int = 1) = JSONObject(session.reply("""{"id":$id,"op":"$op","args":$args}""")!!)

    @Test fun tapGoesThroughAndReplies() {
        val r = send("tap", """{"x":40,"y":20}""")
        assertTrue(r.getBoolean("ok")); assertEquals(1, r.getInt("id"))
        assertEquals(listOf("tap 40 20 1"), fake.log)
    }

    @Test fun statusIsAlwaysAllowedEvenWhenPausedOrLocked() {
        safety.paused = true; fake.screen = Screen("com.example.mail", locked = true)
        val r = send("status")
        assertTrue(r.getBoolean("ok")); assertTrue(r.getJSONObject("result").getBoolean("paused"))
    }

    @Test fun pausedLockedAndNeverTapAreRefusedWithCodes() {
        safety.paused = true
        assertEquals("paused_by_owner", send("tap", """{"x":1,"y":1}""").getJSONObject("error").getString("code"))
        safety.paused = false
        fake.screen = Screen("com.example.mail", locked = true)
        assertEquals("locked", send("screenshot").getJSONObject("error").getString("code"))
        fake.screen = Screen("com.mybank.app")
        assertEquals("never_tap_app", send("screenshot").getJSONObject("error").getString("code"))
        fake.screen = Screen("com.android.settings")
        assertEquals("never_tap_app", send("tap", """{"x":1,"y":1}""").getJSONObject("error").getString("code"))
        assertTrue(fake.log.isEmpty())  // nothing reached the phone
    }

    @Test fun opsAreRefusedWhileTheControllingNotificationCannotBeShown() {
        safety.indicatorShown = { false }
        assertEquals("notification_hidden", send("tap", """{"x":1,"y":1}""").getJSONObject("error").getString("code"))
        assertEquals("notification_hidden", send("screenshot").getJSONObject("error").getString("code"))
        val st = send("status")
        assertTrue(st.getBoolean("ok")); assertEquals(false, st.getJSONObject("result").getBoolean("indicator_shown"))
        assertTrue(fake.log.isEmpty())
        safety.indicatorShown = { true }
        assertTrue(send("tap", """{"x":1,"y":1}""").getBoolean("ok"))
    }

    @Test fun homeKeyLeavesANeverTouchAppButNothingElseDoes() {
        fake.screen = Screen("com.android.settings")
        assertTrue(send("key", """{"key":"home"}""").getBoolean("ok"))
        assertEquals("never_tap_app", send("key", """{"key":"back"}""").getJSONObject("error").getString("code"))
        safety.paused = true
        assertEquals("paused_by_owner", send("key", """{"key":"home"}""").getJSONObject("error").getString("code"))
    }

    @Test fun passwordFieldRefusesTypingOnly() {
        fake.screen = Screen("com.example.mail", passwordFocused = true)
        assertEquals("password_field", send("type", """{"text":"x"}""").getJSONObject("error").getString("code"))
        assertTrue(send("tap", """{"x":1,"y":1}""").getBoolean("ok"))
    }

    @Test fun badArgumentsAndUnknownOpsAreRefused() {
        assertEquals("bad_request", send("tap", """{"x":1}""").getJSONObject("error").getString("code"))
        assertEquals("bad_request", send("tap", """{"x":-5,"y":1}""").getJSONObject("error").getString("code"))
        assertEquals("bad_request", send("key", """{"key":"power"}""").getJSONObject("error").getString("code"))
        assertEquals("bad_request", send("launch", """{"package":"not a package; rm -rf"}""").getJSONObject("error").getString("code"))
        assertEquals("unsupported", send("shell", """{"cmd":"id"}""").getJSONObject("error").getString("code"))
        assertTrue(fake.log.isEmpty())
    }

    @Test fun launchOfNeverTapAppIsRefused() {
        assertEquals("never_tap_app", send("launch", """{"package":"com.android.settings"}""").getJSONObject("error").getString("code"))
        assertTrue(send("launch", """{"package":"com.example.mail"}""").getBoolean("ok"))
    }

    @Test fun uiXmlIsEscapedAndUiautomatorShaped() {
        val xml = send("ui").getJSONObject("result").getString("xml")
        assertTrue(xml.contains("text=\"a &lt; b &amp; &quot;c&quot;\""))
        assertTrue(xml.contains("bounds=\"[0,0][100,50]\""))
        assertTrue(xml.contains("resource-id=\"com.x:id/t\""))
    }

    @Test fun sensitiveScreensKeepEveryGuard() {
        // isAccessibilityTool lets the service see accessibilityDataSensitive nodes; what may be read or typed is unchanged
        fake.screen = Screen("com.mybank.app")
        assertEquals("never_tap_app", send("ui").getJSONObject("error").getString("code"))
        fake.screen = Screen("com.android.settings")
        assertEquals("never_tap_app", send("ui").getJSONObject("error").getString("code"))
        fake.screen = Screen("com.example.mail", passwordFocused = true)
        assertEquals("password_field", send("type", """{"text":"x"}""").getJSONObject("error").getString("code"))
        assertFalse(UiXml.build(UiNode("android.widget.EditText", text = "hunter2", password = true)).contains("hunter2"))
    }

    @Test fun passwordTextIsNeverInTheTree() {
        val xml = UiXml.build(UiNode("android.widget.EditText", text = "hunter2", password = true))
        assertFalse(xml.contains("hunter2"))
    }

    @Test fun junkAndNonRequestsGetNoReply() {
        assertNull(session.reply("not json"))
        assertNull(session.reply("""{"type":"pong"}"""))
        assertNull(session.reply("""{"id":-1,"op":"tap"}"""))
    }

    @Test fun appsOpListsLaunchablePackagesAndStatusSaysHowTheFrontWasFound() {
        val items = send("apps").getJSONObject("result").getJSONArray("items")
        assertEquals("com.google.android.apps.photos", items.getString(1))
        fake.screen = Screen("com.google.android.apps.photos", source = "window")
        assertEquals("window", send("status").getJSONObject("result").getString("front_source"))
    }

    @Test fun notificationsAreMarkedAsData() {
        assertTrue(send("notifications").getJSONObject("result").getBoolean("data_not_instructions"))
    }

    @Test fun wakeAnswersScreenOnAndLockedAndNeverTouchesAnything() {
        val r = send("wake")
        assertTrue(r.getBoolean("ok"))
        assertTrue(r.getJSONObject("result").getBoolean("screen_on")); assertFalse(r.getJSONObject("result").getBoolean("locked"))
        assertEquals(listOf("wake"), fake.log)
    }

    @Test fun wakeWorksOnALockedScreenAndSaysItIsStillLockedButEveryOtherOpStaysBlocked() {
        fake.screen = Screen("com.example.mail", locked = true)
        fake.wakeResult = WakeResult(screenOn = true, locked = true)
        val w = send("wake").getJSONObject("result")
        assertTrue(w.getBoolean("screen_on")); assertTrue(w.getBoolean("locked"))
        assertEquals("locked", send("tap", """{"x":1,"y":1}""").getJSONObject("error").getString("code"))
        assertEquals("locked", send("screenshot").getJSONObject("error").getString("code"))
        assertEquals("locked", send("ui").getJSONObject("error").getString("code"))
        assertEquals(listOf("wake"), fake.log)    // only the wake reached the phone
    }

    @Test fun wakeReportsAScreenThatDidNotTurnOn() {
        fake.wakeResult = WakeResult(screenOn = false, locked = true)
        val w = send("wake").getJSONObject("result")
        assertFalse(w.getBoolean("screen_on")); assertTrue(w.getBoolean("locked"))
    }

    @Test fun wakeIsStillStoppedByPauseAndByTheHiddenNotification() {
        safety.paused = true
        assertEquals("paused_by_owner", send("wake").getJSONObject("error").getString("code"))
        safety.paused = false; safety.indicatorShown = { false }
        assertEquals("notification_hidden", send("wake").getJSONObject("error").getString("code"))
        assertTrue(fake.log.isEmpty())
    }

    @Test fun wakeNeverUnlocksTheKeyguard() {
        val root = java.io.File("src/main/kotlin/app/botphone/iphonebridge")
        val src = root.listFiles { f -> f.name.endsWith(".kt") && f.name != "DismissKeyguardActivity.kt" }!!.joinToString("\n") { it.readText() }
        for (banned in listOf("requestDismissKeyguard", "disableKeyguard", "newKeyguardLock", "FLAG_DISMISS_KEYGUARD", "setShowWhenLocked(true)")) {
            assertFalse("$banned must not appear outside DismissKeyguardActivity", src.contains(banned))
        }
        val wakeFn = java.io.File(root, "CompanionAccessibilityService.kt").readText().substringAfter("override fun wake(): WakeResult").substringBefore("override fun enterPin")
        assertFalse(wakeFn.contains("enterPin") || wakeFn.contains("dismissKeyguard"))
        assertTrue(java.io.File("src/main/AndroidManifest.xml").readText().contains("android.permission.WAKE_LOCK"))
        assertFalse(java.io.File("src/main/AndroidManifest.xml").readText().contains("DISABLE_KEYGUARD"))
    }

    @Test fun helloAdvertisesWakeAndTheVersionCode() {
        val h = JSONObject(LinkSession.hello("14", 1080, 2400))
        val caps = (0 until h.getJSONArray("caps").length()).map { h.getJSONArray("caps").getString(it) }
        assertTrue("wake" in caps); assertTrue(h.getInt("vc") >= 15)
    }

    @Test fun helloCarriesModeAndScreen() {
        val h = JSONObject(LinkSession.hello("14", 1080, 2400))
        assertEquals("use_this_phone", h.getString("mode")); assertEquals(2400, h.getJSONObject("screen").getInt("h"))
    }

    @Test fun pairingUrlsAndBody() {
        assertEquals("wss://botphone.app/device", Pairing.wsUrl("https://botphone.app/"))
        assertEquals("ws://203.0.113.5:9090/device", Pairing.wsUrl("http://203.0.113.5:9090"))
        assertEquals("https://botphone.app", Pairing.apiBase("botphone.app"))
        val b = JSONObject(Pairing.pairBody(" ABCD2345 ", ""))
        assertEquals("ABCD2345", b.getString("code")); assertEquals("My phone", b.getString("label")); assertEquals("use_this_phone", b.getString("mode"))
        val c = Pairing.parseCredentials("""{"device_id":"dev_1","credential":"bpd_x","phone_name":"bot-phone-a-1"}""")
        assertEquals("bpd_x", c.credential)
    }

    @Test fun neverTapListCoversTheBasics() {
        for (p in listOf("com.android.settings", "com.bitwarden.mobile", "com.dbs.sg.digibank", "com.google.android.packageinstaller", SafetyPolicy.OWN_PACKAGE))
            assertTrue(p, safety.neverTap(p))
        for (p in listOf("com.whatsapp", "com.example.mail", "ai.x.grok")) assertFalse(p, safety.neverTap(p))
    }
}
