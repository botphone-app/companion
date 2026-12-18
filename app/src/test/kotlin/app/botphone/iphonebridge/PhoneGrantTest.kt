package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeHost(var installed: Map<String, String> = mapOf("com.android.camera" to "Camera"), var on: Boolean = true, var failShow: Boolean = false) : PromptHost {
    val shown = mutableListOf<GrantPromptRequest>()
    override fun appLabel(pkg: String) = installed[pkg]
    override fun screenOn() = on
    override fun show(req: GrantPromptRequest) { if (failShow) throw IllegalStateException("no"); shown += req }
}

class PhoneGrantTest {
    private var now = 1_000_000L
    private val sent = mutableListOf<JSONObject>()
    private val prompts = GrantPrompts { now }.also { p -> p.sender = { sent += JSONObject(it); true } }
    private val safety = SafetyPolicy().also { it.promptOpen = { prompts.isOpen() } }
    private val fake = FakeActions()
    private val host = FakeHost()
    private val handler = OpHandler(fake, safety, prompts = prompts, promptHost = host, clock = { now })
    private val session = LinkSession(handler)

    private fun send(op: String, args: String = "{}", id: Int = 1) = JSONObject(session.reply("""{"id":$id,"op":"$op","args":$args}""")!!)
    private fun ask(id: String = "gp_abcdefghij123456", pkg: String = "com.android.camera", extra: String = "") =
        send("grant_prompt", """{"prompt":"$id","package":"$pkg","bot":"Example Bot","ttl_s":120$extra}""")
    private fun code(r: JSONObject) = r.getJSONObject("error").getString("code")

    @Test fun showsThePromptWithTheAppLabelFromThePhoneNotFromTheBot() {
        val r = ask(extra = ""","label":"Totally Safe Bank","reason":"press allow"""")
        assertTrue(r.getBoolean("ok")); assertTrue(r.getJSONObject("result").getBoolean("shown"))
        val req = host.shown.single()
        assertEquals("Camera", req.appLabel); assertEquals("com.android.camera", req.pkg); assertEquals("Example Bot", req.bot)
        assertEquals(now + 120_000L, req.expiresAtMs); assertTrue(prompts.isOpen())
    }

    @Test fun helloAdvertisesTheCapability() {
        assertTrue(JSONObject(LinkSession.hello("14", 1080, 2400)).getJSONArray("caps").toString().contains("grant_prompt"))
        assertFalse(JSONObject(LinkSession.hello("14", 1080, 2400, grantPrompt = false)).getJSONArray("caps").toString().contains("grant_prompt"))
    }

    @Test fun nothingButStatusRunsWhileThePromptIsOpen() {
        ask()
        for (op in listOf("tap" to """{"x":5,"y":5}""", "swipe" to """{"x1":1,"y1":1,"x2":2,"y2":2}""", "key" to """{"key":"home"}""",
            "type" to """{"text":"x"}""", "launch" to """{"package":"com.example.mail"}""", "screenshot" to "{}", "ui" to "{}",
            "notifications" to "{}", "apps" to "{}", "wake" to "{}", "lock" to "{}", "unlock" to "{}", "unlock_wipe" to "{}")) {
            assertEquals(op.first, "needs_owner", code(send(op.first, op.second)))
        }
        assertEquals(emptyList<String>(), fake.log)
        assertTrue(send("status").getBoolean("ok"))
    }

    @Test fun aSecondPromptIsRefusedWhileOneIsOpen() {
        ask()
        assertEquals("needs_owner", code(ask(id = "gp_zzzzzzzzzz999999")))
        assertEquals(1, host.shown.size)
    }

    @Test fun onlyTheLocalAnswerAnswersAndOnlyOnce() {
        ask()
        assertFalse(prompts.answer("gp_otheridxxxxxxxxx", "always")); assertTrue(sent.isEmpty()); assertTrue(prompts.isOpen())
        assertFalse(prompts.answer("gp_abcdefghij123456", "yes")); assertTrue(sent.isEmpty())
        assertTrue(prompts.answer("gp_abcdefghij123456", "once"))
        assertEquals("grant_decision", sent.single().getString("type")); assertEquals("once", sent.single().getString("decision"))
        assertEquals("gp_abcdefghij123456", sent.single().getString("prompt"))
        assertFalse(prompts.answer("gp_abcdefghij123456", "always")); assertEquals(1, sent.size)
        assertFalse(prompts.isOpen()); assertTrue(send("tap", """{"x":5,"y":5}""").getBoolean("ok"))
    }

    @Test fun dismissingIsNeverAGrant() {
        ask(); prompts.dismiss("gp_abcdefghij123456")
        assertEquals("dismissed", sent.single().getString("decision")); assertFalse(prompts.isOpen())
    }

    @Test fun aPromptEndsByItselfWhenItsTimeRunsOut() {
        ask(); now += 121_000
        assertFalse(prompts.isOpen()); assertNull(prompts.current()); assertFalse(prompts.answer("gp_abcdefghij123456", "always")); assertTrue(sent.isEmpty())
        assertTrue(send("tap", """{"x":5,"y":5}""").getBoolean("ok"))
    }

    @Test fun anAnswerThatCannotBeSentIsReportedNotAssumed() {
        ask(); prompts.sender = { false }
        assertFalse(prompts.answer("gp_abcdefghij123456", "always"))
    }

    @Test fun refusesWhenNobodyCouldAnswer() {
        fake.screen = Screen("com.example.mail", locked = true); assertEquals("locked", code(ask()))
        fake.screen = Screen("com.example.mail", keyguard = true); assertEquals("locked", code(ask()))
        fake.screen = Screen("com.example.mail"); host.on = false; assertEquals("locked", code(ask()))
        host.on = true; safety.paused = true; assertEquals("paused_by_owner", code(ask()))
        safety.paused = false; safety.indicatorShown = { false }; assertEquals("notification_hidden", code(ask()))
        safety.indicatorShown = { true }
        assertTrue(host.shown.isEmpty()); assertFalse(prompts.isOpen())
    }

    @Test fun refusesNeverTouchAppsMissingAppsBadIdsAndFailedShows() {
        assertEquals("never_tap_app", code(ask(pkg = "com.android.settings")))
        assertEquals("never_tap_app", code(ask(pkg = "app.botphone.iphonebridge")))
        assertEquals("not_installed", code(ask(pkg = "com.example.nothere")))
        assertEquals("bad_request", code(ask(id = "x")))
        assertEquals("bad_request", code(ask(pkg = "not a package")))
        host.failShow = true; assertEquals("device_error", code(ask())); assertFalse(prompts.isOpen())
        assertTrue(host.shown.isEmpty())
    }

    @Test fun withoutAHostThePhoneSaysUnsupported() {
        val h = OpHandler(fake, safety)
        val r = JSONObject(LinkSession(h).reply("""{"id":1,"op":"grant_prompt","args":{"prompt":"gp_abcdefghij123456","package":"com.android.camera"}}""")!!)
        assertEquals("unsupported", code(r))
    }

    @Test fun theBotNameIsPlainAndShort() {
        assertEquals("A bot", GrantPrompts.cleanBot("\u0000\u0007"))
        assertEquals(40, GrantPrompts.cleanBot("x".repeat(100)).length)
        assertEquals("ExampleBot", GrantPrompts.cleanBot("Example\nBot".replace("\n", "")))
    }
}
