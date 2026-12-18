package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `lock` op (Companion 0.3.11, versionCode 18): turns the screen off and shows the lock screen. */
class LockTest {
    private val safety = SafetyPolicy()
    private val fake = FakeActions(Screen("com.example.mail"))
    private val session = LinkSession(OpHandler(fake, safety))

    private fun send(op: String, args: String = "{}") = JSONObject(session.reply("""{"id":1,"op":"$op","args":$args}""")!!)

    @Test fun lockAsksTheAccessibilityServiceOnceAndAnswersOnlyLocked() {
        val r = send("lock")
        assertTrue(r.getBoolean("ok")); assertTrue(r.getJSONObject("result").getBoolean("locked"))
        assertEquals(1, fake.log.count { it == "lock" })
        assertEquals(setOf("locked"), r.getJSONObject("result").keys().asSequence().toSet())
    }

    @Test fun lockWorksFromALockedOrNeverTouchScreenButNotWhilePausedOrWithoutTheIndicator() {
        fake.screen = Screen("com.android.settings", locked = true)
        assertTrue(send("lock").getBoolean("ok"))
        safety.paused = true
        assertEquals("paused_by_owner", send("lock").getJSONObject("error").getString("code"))
        safety.paused = false
        safety.indicatorShown = { false }
        assertEquals("notification_hidden", send("lock").getJSONObject("error").getString("code"))
        assertEquals(1, fake.log.count { it == "lock" })
    }

    @Test fun androidRefusingTheLockIsReportedNotHidden() {
        fake.lockAccepted = false
        assertFalse(send("lock").getJSONObject("result").getBoolean("locked"))
    }

    @Test fun aPhoneThatCannotLockAnswersUnsupported() {
        val plain = object : PhoneActions by FakeActions() { override fun lockScreen(): Boolean = super<PhoneActions>.lockScreen() }
        val r = JSONObject(LinkSession(OpHandler(plain, SafetyPolicy())).reply("""{"id":1,"op":"lock","args":{}}""")!!)
        assertFalse(r.getBoolean("ok")); assertEquals("unsupported", r.getJSONObject("error").getString("code"))
    }

    @Test fun capsAdvertiseLockOnlyWhenAsked() {
        fun caps(vararg a: Boolean) = JSONObject(LinkSession.hello("14", 1080, 2400, lock = a[0])).getJSONArray("caps").let { c -> (0 until c.length()).map { c.getString(it) } }
        assertTrue("lock" in caps(true)); assertFalse("lock" in caps(false))
        val src = java.io.File("src/main/kotlin/app/botphone/iphonebridge/ByopService.kt").readText()
        assertTrue(src.contains("lock = true"))
    }

    @Test fun lockEndsTheWakeWindowSoUnlockNeedsAFreshWake() {
        val kv = object : PinKv {
            val m = mutableMapOf<String, String>()
            override fun get(key: String) = m[key]
            override fun put(key: String, value: String) { m[key] = value }
            override fun remove(key: String) { m.remove(key) }
        }
        val cipher = object : PinCipher {
            override fun encrypt(plain: ByteArray) = "enc:" + String(plain)
            override fun decrypt(blob: String) = blob.removePrefix("enc:").toByteArray()
            override fun destroy() {}
        }
        val pins = PinVault(kv, cipher) {}
        pins.enable("482915")
        val f = FakeActions(Screen("com.android.systemui", locked = true, keyguard = true))
        val s = LinkSession(OpHandler(f, SafetyPolicy(), pins))
        fun op(o: String) = JSONObject(s.reply("""{"id":1,"op":"$o","args":{}}""")!!)
        op("wake"); op("lock")
        val r = op("unlock").getJSONObject("result")
        assertEquals("needs_wake", r.getString("reason")); assertFalse(f.log.contains("enterPin"))
    }

    @Test fun theLockSourceNeverTouchesThePinOrTheKeyguard() {
        val src = java.io.File("src/main/kotlin/app/botphone/iphonebridge/CompanionAccessibilityService.kt").readText()
        val fn = src.substringAfter("override fun lockScreen()").substringBefore("override fun wake()")
        assertTrue(fn.contains("GLOBAL_ACTION_LOCK_SCREEN")); assertFalse(fn.contains("enterPin") || fn.contains("dismiss"))
        assertTrue(Regex("versionCode = (\\d+)").find(java.io.File("build.gradle.kts").readText())!!.groupValues[1].toInt() >= 18)
    }
}
