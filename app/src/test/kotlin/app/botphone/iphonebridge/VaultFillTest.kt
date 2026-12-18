package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val USER = "user@example.com"
private const val PASS = "hunter2-correct-horse"
private const val PKG = "com.example.mail"
private val CERT = "ab".repeat(32)

private class VaultActions(var screen: Screen = Screen(PKG), var verdict: String = "signed_in") : PhoneActions {
    var asked: VaultRequest? = null
    var seenUser = ""; var seenPass = ""
    override fun screen() = screen
    override fun tap(x: Int, y: Int, count: Int) {}
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) {}
    override fun key(key: String) {}
    override fun type(text: String) {}
    override fun launch(pkg: String) = ".Main"
    override fun screenshotPngBase64() = ""
    override fun uiTree(): UiNode? = null
    override fun notifications() = emptyList<JSONObject>()
    override fun screenSize() = 1080 to 2400
    override fun apps() = listOf(PKG)
    override fun wake() = WakeResult(true, false)
    override fun vaultFill(req: VaultRequest): String { asked = req; seenUser = String(req.username); seenPass = String(req.password); return verdict }
    override fun appCert(pkg: String) = CERT
}

class VaultFillTest {
    private val safety = SafetyPolicy()
    private val fake = VaultActions()
    private val session = LinkSession(OpHandler(fake, safety))
    private fun args(pkg: String = PKG, cert: String = CERT, u: String = USER, p: String = PASS) =
        JSONObject().put("package", pkg).put("cert_sha256", cert).put("username", u).put("password", p).toString()
    private fun send(op: String, a: String, h: LinkSession = session) = JSONObject(h.reply("""{"id":1,"op":"$op","args":$a}""")!!)
    private fun code(r: JSONObject) = r.getJSONObject("error").getString("code")

    // ---- the plan: which fields may be filled --------------------------------------------------------------------------
    private fun f(i: Int, pw: Boolean = false, focused: Boolean = false, web: Boolean = false, visiblePw: Boolean = false, editable: Boolean = true) =
        FieldNode(i, editable, pw, visiblePw, focused, web)

    @Test fun aNativeLoginScreenFillsUsernameAndPasswordFromEitherFocusedField() {
        val onUser = FillPlanner.plan(listOf(f(0, focused = true), f(1, pw = true)))
        assertTrue(onUser.ok); assertEquals(0, onUser.username); assertEquals(1, onUser.password)
        val onPass = FillPlanner.plan(listOf(f(0), f(1, pw = true, focused = true)))
        assertTrue(onPass.ok); assertEquals(0, onPass.username); assertEquals(1, onPass.password)
        val passOnly = FillPlanner.plan(listOf(f(0, pw = true, focused = true)))
        assertTrue(passOnly.ok); assertEquals(-1, passOnly.username)
    }

    @Test fun webViewFieldsAreRefused() {
        assertEquals("webview", FillPlanner.plan(listOf(f(0, focused = true, web = true), f(1, pw = true, web = true))).reason)
        assertEquals("webview", FillPlanner.plan(listOf(f(0, focused = true), f(1, pw = true, web = true))).reason)
    }

    @Test fun otherScreensAreRefusedWithFixedReasons() {
        assertEquals("multiple_password_fields", FillPlanner.plan(listOf(f(0, pw = true, focused = true), f(1, pw = true))).reason)
        assertEquals("not_a_login_screen", FillPlanner.plan(listOf(f(0, focused = true), f(1))).reason)
        assertEquals("no_focused_field", FillPlanner.plan(listOf(f(0), f(1, pw = true))).reason)
        assertEquals("no_focused_field", FillPlanner.plan(listOf(f(0, focused = true), f(1), f(2, pw = true))).reason)  // focus on some other field
        assertEquals("revealed", FillPlanner.plan(listOf(f(0, focused = true), f(1, pw = true, visiblePw = true))).reason)
        assertEquals("no_focused_field", FillPlanner.plan(emptyList()).reason)
    }

    // ---- signing certificate -------------------------------------------------------------------------------------------
    @Test fun onlyTheSavedKeyMatches() {
        val der = byteArrayOf(1, 2, 3, 4)
        val hex = CertCheck.sha256Hex(der)
        assertEquals(64, hex.length)
        assertTrue(CertCheck.matches(hex, listOf(der)))
        assertTrue(CertCheck.matches(hex.uppercase(), listOf(der)))
        assertFalse(CertCheck.matches(hex, listOf(byteArrayOf(9))))
        assertFalse(CertCheck.matches(hex, emptyList()))
        assertFalse(CertCheck.matches(hex, listOf(der, byteArrayOf(9))))   // several signers: refused
    }

    // ---- the armed login: once, short, wiped ---------------------------------------------------------------------------
    @Test fun theLoginIsTakenOnceAndWipedAndNeverPrinted() {
        var t = 0L
        val st = VaultFillState { t }
        val req = VaultRequest(PKG, CERT, USER.toCharArray(), PASS.toCharArray())
        st.arm(req)
        assertFalse(req.toString().contains(USER) || req.toString().contains(PASS))
        assertEquals(PKG to CERT, st.peek())
        assertEquals(USER to PASS, st.take())
        assertNull(st.take())
        assertTrue(req.password.all { it == '\u0000' } && req.username.all { it == '\u0000' })
        st.done()
        assertEquals("signed_in", st.await(10))
    }

    @Test fun anExpiredLoginIsGoneAndWiped() {
        var t = 0L
        val st = VaultFillState { t }
        val req = VaultRequest(PKG, CERT, USER.toCharArray(), PASS.toCharArray())
        st.arm(req)
        t += VaultFillState.TTL_MS + 1
        assertNull(st.peek()); assertNull(st.take())
        assertTrue(req.password.all { it == '\u0000' })
    }

    @Test fun aFinalRefusalEndsTheWaitAtOnceAndLeavesNothingArmed() {
        val st = VaultFillState()
        st.arm(VaultRequest(PKG, CERT, USER.toCharArray(), PASS.toCharArray()))
        st.refuse("webview", true)
        assertEquals("webview", st.await(2000))
        assertNull(st.peek())
    }

    @Test fun aSoftRefusalIsReportedOnTimeoutAndNothingIsFilledIsTheDefault() {
        val st = VaultFillState()
        st.arm(VaultRequest(PKG, CERT, USER.toCharArray(), PASS.toCharArray()))
        st.refuse("no_focused_field", false)
        assertEquals("no_focused_field", st.await(50))
        st.arm(VaultRequest(PKG, CERT, USER.toCharArray(), PASS.toCharArray()))
        assertEquals("field_not_filled", st.await(50))
    }

    // ---- the ops ---------------------------------------------------------------------------------------------------------
    @Test fun aFillReachesThePhoneAndRepliesOnlySignedIn() {
        val raw = session.reply("""{"id":7,"op":"vault_fill","args":${args()}}""")!!
        val r = JSONObject(raw)
        assertTrue(r.getBoolean("ok")); assertEquals("signed_in", r.getJSONObject("result").getString("status"))
        assertEquals(setOf("status"), r.getJSONObject("result").keys().asSequence().toSet())
        assertFalse(raw.contains(USER) || raw.contains(PASS))
        assertEquals(USER to PASS, fake.seenUser to fake.seenPass)
        assertTrue(fake.asked!!.password.all { it == '\u0000' })   // wiped after the op
    }

    @Test fun theAppInFrontMustBeTheSavedApp() {
        fake.screen = Screen("com.evil.app")
        val raw = session.reply("""{"id":1,"op":"vault_fill","args":${args()}}""")!!
        assertEquals("wrong_app", code(JSONObject(raw)))
        assertNull(fake.asked); assertFalse(raw.contains(PASS))
    }

    @Test fun pausedLockedAndNeverTouchAppsAreRefusedBeforeAnythingIsArmed() {
        safety.paused = true
        assertEquals("paused_by_owner", code(send("vault_fill", args())))
        safety.paused = false
        fake.screen = Screen(PKG, locked = true)
        assertEquals("locked", code(send("vault_fill", args())))
        fake.screen = Screen("com.mybank.app")
        assertEquals("app_blocked", code(send("vault_fill", args(pkg = "com.mybank.app"))).let { if (it == "never_tap_app") "app_blocked" else it })
        assertNull(fake.asked)
    }

    @Test fun nothingIsSentOverAnInsecureLink() {
        val s = LinkSession(OpHandler(fake, safety, secureLink = false))
        val raw = s.reply("""{"id":1,"op":"vault_fill","args":${args()}}""")!!
        assertEquals("insecure_link", code(JSONObject(raw)))
        assertNull(fake.asked)
    }

    @Test fun aRefusalFromThePhoneIsAFixedCodeNeverAValue() {
        for (v in listOf("cert_mismatch", "webview", "autofill_off", "field_not_filled")) {
            fake.verdict = v
            val raw = session.reply("""{"id":1,"op":"vault_fill","args":${args()}}""")!!
            assertEquals(v, code(JSONObject(raw)))
            assertFalse(raw.contains(USER) || raw.contains(PASS))
        }
        fake.verdict = "something made up"
        assertEquals("field_not_filled", code(send("vault_fill", args())))
    }

    @Test fun badArgumentsNeverEchoTheValues() {
        for (a in listOf(args(pkg = "not a package"), args(cert = "zz"), args(u = ""), args(p = "bad\u0007pass-$PASS"), args(p = "x".repeat(501)))) {
            val raw = session.reply("""{"id":1,"op":"vault_fill","args":$a}""")!!
            assertEquals("bad_request", code(JSONObject(raw)))
            assertFalse(raw.contains(PASS) || raw.contains(USER))
        }
        assertNull(fake.asked)
    }

    @Test fun thereIsNoOpThatReadsALoginBack() {
        for (op in listOf("vault_read", "vault_list", "vault_get", "vault_show", "login", "autofill")) {
            assertEquals("unsupported", code(send(op, "{}")))
        }
        val src = java.io.File("src/main/kotlin/app/botphone/iphonebridge/PhoneActions.kt").readText()
        val ops = Regex("\"(vault_[a-z_]+|app_cert)\" ->").findAll(src).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("vault_fill", "app_cert"), ops)
    }

    @Test fun appCertReturnsOnlyTheHashAndRefusesNeverTouchApps() {
        assertEquals(CERT, send("app_cert", """{"package":"$PKG"}""").getJSONObject("result").getString("cert_sha256"))
        assertEquals("never_tap_app", code(send("app_cert", """{"package":"com.mybank.app"}""")))
        assertEquals("bad_request", code(send("app_cert", """{"package":"x"}""")))
    }

    @Test fun anOlderActionsImplementationAnswersUnsupported() {
        val plain = object : PhoneActions by VaultActions() {
            override fun vaultFill(req: VaultRequest): String = throw OpError("unsupported", "no")
        }
        val raw = LinkSession(OpHandler(plain, safety)).reply("""{"id":1,"op":"vault_fill","args":${args()}}""")!!
        assertEquals("unsupported", code(JSONObject(raw)))
        assertFalse(raw.contains(PASS))
    }

    // ---- what the phone stores and says ----------------------------------------------------------------------------------
    private fun caps(h: JSONObject) = (0 until h.getJSONArray("caps").length()).map { h.getJSONArray("caps").getString(it) }

    @Test fun helloAdvertisesVaultFillOnlyWhenTheCompanionIsTheSelectedAutofillService() {
        val off = JSONObject(LinkSession.hello("14", 1080, 2400))
        assertFalse("vault_fill" in caps(off)); assertTrue("wake" in caps(off)); assertTrue(off.getInt("vc") >= 16)
        assertTrue("vault_fill" in caps(JSONObject(LinkSession.hello("14", 1080, 2400, vaultFill = true))))
    }

    @Test fun aNewHelloIsSentWhenTheSelectionChangesAndOnlyThen() {
        var on = false; var sent = 0
        val w = CapsWatcher({ on }) { sent++ }
        w.poll(); assertEquals(0, sent)
        on = true; w.poll(); w.poll(); assertEquals(1, sent)
        on = false; w.poll(); assertEquals(2, sent)
    }

    @Test fun theVaultCodeNeverLogsStoresOrPersistsAValue() {
        val root = java.io.File("src/main/kotlin/app/botphone/iphonebridge")
        for (n in listOf("VaultFill.kt", "VaultAutofillService.kt", "VaultAuthActivity.kt", "VaultSetup.kt")) {
            val src = java.io.File(root, n).readText()
            for (banned in listOf("Log.", "println", "SharedPreferences", "openFileOutput", "getSharedPreferences", "CrashReport.note", "Toast")) {
                assertFalse("$n must not use $banned", src.contains(banned))
            }
        }
        assertFalse(java.io.File(root, "Safety.kt").readText().contains("vault"))   // Safety.kt belongs to the PIN-unlock work
    }

    @Test fun theManifestBindsTheAutofillServiceToTheSystemOnly() {
        val m = java.io.File("src/main/AndroidManifest.xml").readText()
        val svc = m.substring(m.indexOf("android:name=\".VaultAutofillService\""))
        val head = svc.substring(0, svc.indexOf("</service>"))
        assertTrue(head.contains("android.permission.BIND_AUTOFILL_SERVICE"))
        val act = m.substring(m.indexOf("android:name=\".VaultAuthActivity\""))
        assertTrue(act.substring(0, act.indexOf("/>")).contains("android:exported=\"false\""))
    }
}
