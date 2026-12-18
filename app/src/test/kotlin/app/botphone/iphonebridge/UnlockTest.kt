package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MapKv : PinKv {
    val m = mutableMapOf<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
}

/** Reversible, but not the plain text: stands in for the Keystore key. */
private class FakeCipher : PinCipher {
    var destroyed = 0
    override fun encrypt(plain: ByteArray) = "enc:" + plain.reversed().joinToString("") { "%02x".format(it.toInt() xor 0x5a) }
    override fun decrypt(blob: String): ByteArray {
        require(blob.startsWith("enc:"))
        return blob.removePrefix("enc:").chunked(2).map { (it.toInt(16) xor 0x5a).toByte() }.reversed().toByteArray()
    }
    override fun destroy() { destroyed++ }
}

class UnlockTest {
    private val PIN = "482915"
    private val kv = MapKv()
    private val cipher = FakeCipher()
    private var changes = 0
    private val pins = PinVault(kv, cipher) { changes++ }
    private val safety = SafetyPolicy()
    private val fake = FakeActions(Screen("com.android.systemui", locked = true, keyguard = true))
    private val handler = OpHandler(fake, safety, pins)
    private val session = LinkSession(handler)

    private fun send(op: String, args: String = "{}", id: Int = 1) = JSONObject(session.reply("""{"id":$id,"op":"$op","args":$args}""")!!)
    private fun unlock() = send("unlock")
    private fun woken() { send("wake") }
    private fun result(r: JSONObject) = r.getJSONObject("result")

    @Test fun offByDefaultAndRefusesWithNotEnabledAfterAWakeAndTypesNothing() {
        assertFalse(pins.enabled)
        woken()
        val r = result(unlock())
        assertFalse(r.getBoolean("unlocked")); assertEquals("not_enabled", r.getString("reason"))
        assertTrue(fake.typedPins.isEmpty())
    }

    @Test fun refusesWhenNoPinIsStoredEvenIfTheFlagSaysOn() {
        kv.put("enabled", "1")
        woken()
        assertEquals("not_enabled", result(unlock()).getString("reason"))
        assertTrue(fake.typedPins.isEmpty())
    }

    @Test fun refusesWithoutAWakeFirstAndAWakeIsUsedUpByOneUnlock() {
        pins.enable(PIN)
        assertEquals("needs_wake", result(unlock()).getString("reason"))
        woken()
        assertTrue(result(unlock()).getBoolean("unlocked"))
        assertEquals("needs_wake", result(unlock()).getString("reason"))
        assertEquals(listOf(PIN), fake.typedPins)
    }

    @Test fun aStaleWakeDoesNotCount() {
        var now = 1_000_000L
        val flow = UnlockFlow(fake, safety, pins, clock = { now }, sleep = {})
        pins.enable(PIN)
        flow.noteWake(); now += UnlockFlow.WAKE_WINDOW_MS + 1
        assertEquals("needs_wake", flow.run().getString("reason"))
        assertTrue(fake.typedPins.isEmpty())
    }

    @Test fun unlocksTypesThePinOnceAndDismissesTheSwipeScreen() {
        pins.enable(PIN)
        woken()
        val r = result(unlock())
        assertTrue(r.getBoolean("unlocked")); assertEquals("unlocked", r.getString("reason"))
        assertEquals(listOf("wake", "hold", "enterPin", "dismiss", "release"), fake.log.filter { it in setOf("wake", "enterPin", "dismiss", "hold", "release") })
        assertEquals(PinVault.MAX_ATTEMPTS, pins.attemptsLeft)
    }

    @Test fun anUnlockedPhoneWithOnlyASwipeScreenIsDismissedWithoutTypingAPin() {
        pins.enable(PIN)
        fake.screen = Screen("com.example.mail", locked = false, keyguard = true)
        woken()
        val r = result(unlock())
        assertTrue(r.getBoolean("unlocked")); assertEquals("already_unlocked", r.getString("reason"))
        assertTrue(fake.typedPins.isEmpty()); assertTrue("dismiss" in fake.log)
    }

    @Test fun threeWrongTriesSwitchItOffAndWipeThePinAndNothingTypesAFourth() {
        pins.enable(PIN)
        fake.unlockOnPin = false
        val reasons = (1..3).map { woken(); result(unlock()).getString("reason") }
        assertEquals(listOf("wrong_pin", "wrong_pin", "attempts_exhausted"), reasons)
        assertEquals(3, fake.typedPins.size)
        assertFalse(pins.enabled); assertFalse(pins.hasPin); assertTrue(pins.lockedOut)
        assertTrue(cipher.destroyed > 0)
        woken()
        assertEquals("attempts_exhausted", result(unlock()).getString("reason"))
        assertEquals(3, fake.typedPins.size)
    }

    @Test fun onlyThePersonCanReEnableAfterTheLimitAndThatResetsTheTries() {
        pins.enable(PIN); fake.unlockOnPin = false
        repeat(3) { woken(); unlock() }
        assertTrue(pins.lockedOut)
        pins.enable("1234")
        assertTrue(pins.enabled); assertFalse(pins.lockedOut); assertEquals(3, pins.attemptsLeft)
    }

    @Test fun aSuccessResetsTheCountOfWrongTries() {
        pins.enable(PIN); fake.unlockOnPin = false
        woken(); unlock(); woken(); unlock()
        assertEquals(1, pins.attemptsLeft)
        fake.unlockOnPin = true; fake.screen = Screen("com.android.systemui", locked = true, keyguard = true)
        woken(); assertTrue(result(unlock()).getBoolean("unlocked"))
        assertEquals(3, pins.attemptsLeft)
    }

    @Test fun noKeypadDoesNotCountAsATry() {
        pins.enable(PIN); fake.pinEntry = PinEntry.NO_KEYPAD
        woken()
        assertEquals("no_keypad", result(unlock()).getString("reason"))
        assertEquals(3, pins.attemptsLeft); assertTrue(pins.enabled)
    }

    @Test fun noKeypadCarriesCountsOnlyAndNeverThePin() {
        pins.enable(PIN); fake.pinEntry = PinEntry.NO_KEYPAD
        fake.diagOut = KeypadDiag(digitsBefore = 3, digitsAfter = 7, swipes = 2, dismissTried = true, keyguardPackage = "com.android.systemui")
        woken()
        val r = result(unlock())
        assertEquals("no_keypad", r.getString("reason"))
        val kp = r.getJSONObject("keypad")
        assertEquals(3, kp.getInt("digits_before")); assertEquals(7, kp.getInt("digits_after")); assertEquals(2, kp.getInt("swipes"))
        assertTrue(kp.getBoolean("dismiss_tried")); assertEquals("com.android.systemui", kp.getString("keyguard_package"))
        assertEquals(setOf("digits_before", "digits_after", "swipes", "first_swipe", "dismiss_tried", "keyguard_package", "entry_found"), kp.keys().asSequence().toSet())
        assertFalse(r.toString().contains(PIN))
        assertEquals(3, pins.attemptsLeft)
    }

    @Test fun otherAnswersCarryNoKeypadCounts() {
        pins.enable(PIN)
        fake.diagOut = KeypadDiag(1, 2, 1, false, "x")
        woken()
        assertFalse(result(unlock()).has("keypad"))
    }

    @Test fun thePadIsRevealedByDismissThenBottomEdgeSwipesAndTypedOnlyOnAReadyPadWithAFullEntry() {
        val svc = java.io.File("src/main/kotlin/app/botphone/iphonebridge", "CompanionAccessibilityService.kt").readText()
        val src = svc.substringAfter("override fun enterPin").substringBefore("private fun digitOf")
        assertTrue(src.contains("revealWithKeyguardDismiss()") && src.contains("DismissKeyguardActivity::class.java"))
        assertTrue(src.contains("h * 0.95") && src.contains("h * 0.30") && src.contains("swipes < 3"))
        // never a press before the pad is READY (waitOutProxCover, then readyPad), and Enter only after the entry length was checked
        assertTrue(src.indexOf("waitOutProxCover") in 1 until src.indexOf("press(k)"))
        assertTrue(src.indexOf("readyPad(") in 1 until src.indexOf("press(k)"))
        assertTrue(src.indexOf("PinTyping.onTrack") in src.indexOf("press(k)") until src.indexOf("PinTyping.needsEnter"))
        assertTrue(src.indexOf("PinTyping.needsEnter") in 1 until src.indexOf("enterKey()?.let { press(it) }"))
        // after the last digit the only answer is TYPED: no refund path past needsEnter
        assertFalse(src.substringAfter("PinTyping.needsEnter").contains("NOT_READY") || src.substringAfter("PinTyping.needsEnter").contains("NO_KEYPAD"))
        assertTrue(src.contains("return PinEntry.NO_KEYPAD") && src.contains("return PinEntry.NOT_READY"))
        assertTrue(src.contains("PadReadiness.STABLE_MS") && src.contains("PadReadiness.stable(a, b)"))
        assertTrue(svc.contains("ACQUIRE_CAUSES_WAKEUP, \"botphone:unlock\""))
        assertTrue(svc.contains("\"com.vivo.daemonService\""))
        for (bad in listOf("Log.", "CrashReport", "println")) assertFalse("pad code uses $bad", src.contains(bad))
        // the entry is only ever read for its length
        assertTrue(src.contains("typed.entryLength - pin.length") && !src.contains("entry.text") && !src.contains(".text.toString"))
    }

    @Test fun aPadNotReadyIsNoKeypadAndRefundsTheTry() {
        pins.enable(PIN); fake.pinEntry = PinEntry.NO_KEYPAD
        fake.diagOut = KeypadDiag(0, 4, 3, true, "com.android.systemui", stage = "not_ready", entryFound = false)
        woken()
        val r = result(unlock())
        assertEquals("no_keypad", r.getString("reason")); assertEquals("not_ready", r.getJSONObject("keypad").getString("stage"))
        assertEquals(3, pins.attemptsLeft); assertTrue(pins.enabled)
    }

    @Test fun aShortEntryIsKeypadNotReadyWithCountsAndNoTryIsUsed() {
        pins.enable(PIN); fake.pinEntry = PinEntry.NOT_READY
        fake.diagOut = KeypadDiag(10, 10, 0, false, "com.android.systemui", stage = "entry_mismatch", entryFound = true, entryDelta = -2)
        woken()
        val r = result(unlock())
        assertFalse(r.getBoolean("unlocked")); assertEquals("keypad_not_ready", r.getString("reason"))
        val kp = r.getJSONObject("keypad")
        assertEquals(-2, kp.getInt("entry_delta")); assertEquals("entry_mismatch", kp.getString("stage")); assertTrue(kp.getBoolean("entry_found"))
        assertFalse(r.toString().contains(PIN))
        assertEquals(3, pins.attemptsLeft); assertTrue(pins.enabled)
        repeat(5) { woken(); unlock() }
        assertEquals(3, pins.attemptsLeft); assertTrue(pins.enabled); assertFalse(pins.lockedOut)
    }

    @Test fun anAutoConfirmPadThatChangedAfterTheLastDigitStillCountsTheTry() {
        pins.enable(PIN); fake.unlockOnPin = false
        fake.diagOut = KeypadDiag(10, 4, 0, false, "com.android.systemui", stage = "pad_lost_end", entryFound = false, signals = listOf("pin_id"))
        woken()
        val r = result(unlock())
        assertEquals("wrong_pin", r.getString("reason"))
        assertEquals("pad_lost_end", r.getJSONObject("keypad").getString("stage"))
        assertEquals("the try was spent, not refunded", 2, pins.attemptsLeft)
    }

    @Test fun onlyAFullPinPlusEnterThatLeftTheKeyguardLockedCountsAndWrongPinCarriesCounts() {
        pins.enable(PIN); fake.unlockOnPin = false
        fake.diagOut = KeypadDiag(10, 10, 0, false, "com.android.systemui", stage = "submitted", entryFound = true, entryDelta = 0)
        woken()
        val r = result(unlock())
        assertEquals("wrong_pin", r.getString("reason"))
        assertEquals("submitted", r.getJSONObject("keypad").getString("stage")); assertEquals(0, r.getJSONObject("keypad").getInt("entry_delta"))
        assertFalse(r.toString().contains(PIN))
        assertEquals(2, pins.attemptsLeft)
    }

    @Test fun theWakelockIsHeldThroughTheUnlockAndReleasedEvenWhenItThrows() {
        pins.enable(PIN)
        val boom = object : PhoneActions by fake {
            override fun enterPin(pin: String): PinEntry = throw OpError("paused_by_owner", "paused")
        }
        val h = OpHandler(boom, safety, pins)
        h.handle("wake", JSONObject())
        try { h.handle("unlock", JSONObject()) } catch (e: OpError) { }
        assertEquals(listOf("hold", "release"), fake.log.filter { it == "hold" || it == "release" })
        assertEquals(3, pins.attemptsLeft)
    }

    @Test fun anUnreadablePinWipesAndReportsNoPinWithoutTyping() {
        pins.enable(PIN)
        kv.put("blob", "garbage")
        woken()
        assertEquals("no_pin", result(unlock()).getString("reason"))
        assertFalse(pins.hasPin); assertTrue(fake.typedPins.isEmpty())
    }

    @Test fun pausedAndTheHiddenNotificationStopItAndNothingIsTyped() {
        pins.enable(PIN); woken()
        safety.paused = true
        assertEquals("paused_by_owner", send("unlock").getJSONObject("error").getString("code"))
        safety.paused = false; safety.indicatorShown = { false }
        assertEquals("notification_hidden", send("unlock").getJSONObject("error").getString("code"))
        assertTrue(fake.typedPins.isEmpty())
    }

    @Test fun screenReadsAreHeldWhileTheUnlockRunsAndReleasedAfter() {
        pins.enable(PIN)
        var heldDuringTyping = false
        var readRefusal = ""
        val spy = object : PhoneActions by fake {
            override fun enterPin(pin: String): PinEntry {
                heldDuringTyping = safety.readsHeld
                readRefusal = JSONObject(LinkSession(OpHandler(fake, safety)).reply("""{"id":9,"op":"screenshot","args":{}}""")!!).getJSONObject("error").getString("code")
                return fake.enterPin(pin)
            }
        }
        val h = OpHandler(spy, safety, pins)
        h.handle("wake", JSONObject())
        assertTrue(h.handle("unlock", JSONObject()).getBoolean("unlocked"))
        assertTrue(heldDuringTyping); assertEquals("unlock_in_progress", readRefusal)
        assertFalse(safety.readsHeld)
    }

    @Test fun theResultHasOnlyUnlockedAndReasonAndNeverThePin() {
        pins.enable(PIN); woken()
        val raw = session.reply("""{"id":1,"op":"unlock","args":{}}""")!!
        assertEquals(setOf("unlocked", "reason"), JSONObject(raw).getJSONObject("result").keys().asSequence().toSet())  // keypad only on a refusal that has counts
        assertFalse(raw.contains(PIN))
        fake.unlockOnPin = false; fake.screen = Screen("com.android.systemui", locked = true, keyguard = true)
        for (i in 1..4) { woken(); assertFalse(session.reply("""{"id":$i,"op":"unlock","args":{"pin":"$PIN"}}""")!!.contains(PIN)) }
        assertFalse(pins.toString().contains(PIN))
    }

    @Test fun anArgumentCannotChooseThePinAndErrorsNeverCarryIt() {
        pins.enable(PIN); woken()
        fake.screen = Screen("com.android.systemui", locked = true, keyguard = true)
        val spy = object : PhoneActions by fake {
            override fun enterPin(pin: String): PinEntry = throw OpError("device_error", "boom")
        }
        val r = JSONObject(LinkSession(OpHandler(spy, safety, pins)).also { it.reply("""{"id":1,"op":"wake","args":{}}""") }
            .reply("""{"id":2,"op":"unlock","args":{"pin":"0000"}}""")!!)
        assertEquals("device_error", r.getJSONObject("error").getString("code"))
        assertFalse(r.toString().contains(PIN)); assertEquals(3, pins.attemptsLeft)
    }

    @Test fun theStoredValueIsEncryptedAndWipeRemovesItAndTheKey() {
        pins.enable(PIN)
        assertTrue(kv.m.values.none { it.contains(PIN) })
        val before = changes
        val r = result(send("unlock_wipe"))
        assertTrue(r.getBoolean("wiped")); assertEquals(setOf("wiped"), r.keys().asSequence().toSet())
        assertTrue(kv.m.isEmpty()); assertFalse(pins.enabled); assertTrue(cipher.destroyed > 0); assertTrue(changes > before)
        assertNull(pins.beginAttempt())
    }

    @Test fun wipeWorksWhilePausedAndWithNothingStored() {
        safety.paused = true
        assertTrue(result(send("unlock_wipe")).getBoolean("wiped"))
    }

    @Test fun onlyFourToSixteenDigitsAreAccepted() {
        for (bad in listOf("", "123", "12a45", "12345678901234567", "12 45")) {
            assertFalse(bad, PinVault.validPin(bad))
            try { pins.enable(bad); throw AssertionError("accepted $bad") } catch (e: IllegalArgumentException) { assertFalse(e.message!!.contains(bad.ifEmpty { "\u0000" })) }
        }
        assertTrue(PinVault.validPin("1234")); assertTrue(PinVault.validPin("1234567890123456"))
        assertFalse(pins.enabled)
    }

    @Test fun capsAdvertiseUnlockOnlyWhenItIsOn() {
        fun caps(on: Boolean) = JSONObject(LinkSession.hello("14", 1080, 2400, unlock = on)).getJSONArray("caps").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertFalse("unlock" in caps(false)); assertTrue("unlock" in caps(true))
        assertFalse("unlock" in JSONObject(LinkSession.hello("14", 1080, 2400)).getJSONArray("caps").toString())
    }

    @Test fun theLockCheckUsesIsDeviceLockedAndStatusStillAnswersWhenLocked() {
        val src = java.io.File("src/main/kotlin/app/botphone/iphonebridge/CompanionAccessibilityService.kt").readText()
        assertTrue(src.contains("isDeviceLocked")); assertFalse(src.contains("km?.isKeyguardLocked == true, pw"))
        fake.screen = Screen("com.example.mail", locked = true)
        assertTrue(send("status").getBoolean("ok"))
        assertEquals("locked", send("tap", """{"x":1,"y":1}""").getJSONObject("error").getString("code"))
    }

    @Test fun noPinCodePathLogsOrPrintsAnything() {
        val root = java.io.File("src/main/kotlin/app/botphone/iphonebridge")
        for (name in listOf("PinVault.kt", "Unlock.kt", "UnlockSettingsActivity.kt")) {
            val src = java.io.File(root, name).readText()
            for (bad in listOf("Log.", "CrashReport", "println", "Toast", "printStackTrace")) assertFalse("$name uses $bad", src.contains(bad))
        }
        val a11y = java.io.File(root, "CompanionAccessibilityService.kt").readText().substringAfter("override fun enterPin").substringBefore("override fun dismissKeyguard")
        for (bad in listOf("Log.", "CrashReport", "println")) assertFalse("enterPin uses $bad", a11y.contains(bad))
    }

    @Test fun thePinScreenIsFlagSecureAndNoRemoteOpCanReadThePinBack() {
        val ui = java.io.File("src/main/kotlin/app/botphone/iphonebridge/UnlockSettingsActivity.kt").readText()
        assertTrue(ui.contains("FLAG_SECURE")); assertTrue(ui.indexOf("FLAG_SECURE") < ui.indexOf("super.onCreate"))
        val vault = java.io.File("src/main/kotlin/app/botphone/iphonebridge/PinVault.kt").readText()
        assertFalse(Regex("fun (get|read|show)Pin").containsMatchIn(vault))
        assertFalse(java.io.File("src/main/kotlin/app/botphone/iphonebridge/PhoneActions.kt").readText().contains("\"unlock_set\""))
    }

    @Test fun aKeyguardThatWentAwayByItselfIsUnlockedWithNoTryUsed() {
        pins.enable(PIN); fake.pinEntry = PinEntry.UNLOCKED_ELSEWHERE
        woken()
        val r = result(unlock())
        assertTrue(r.getBoolean("unlocked")); assertEquals("already_unlocked", r.getString("reason"))
        assertEquals(3, pins.attemptsLeft); assertTrue(pins.enabled)
        assertTrue(fake.log.contains("dismiss"))
    }

    @Test fun keepAliveWakesAScreenThatWentOffPokesEveryFiveSecondsAndOtherwiseLeavesItAlone() {
        assertEquals(KeepStep.REWAKE, KeepAlive.next(1_000, 1_000, interactive = false))
        assertEquals(KeepStep.NONE, KeepAlive.next(1_000, 1_000, interactive = true))
        assertEquals(KeepStep.NONE, KeepAlive.next(5_999, 1_000, interactive = true))
        assertEquals(KeepStep.POKE, KeepAlive.next(6_000, 1_000, interactive = true))
        assertEquals(5_000L, KeepAlive.POKE_MS); assertTrue(KeepAlive.MAX_REWAKES in 1..5)
    }

    @Test fun theUnlockKeepsTheScreenOnThroughTheWholeAttemptAndStartsDismissingBeforeAnyWait() {
        val root = java.io.File("src/main/kotlin/app/botphone/iphonebridge")
        val act = java.io.File(root, "DismissKeyguardActivity.kt").readText()
        for (needle in listOf("FLAG_KEEP_SCREEN_ON", "setTurnScreenOn(true)", "setShowWhenLocked(true)", "requestDismissKeyguard", "fun release", "fun poke")) assertTrue(needle, act.contains(needle))
        val svc = java.io.File(root, "CompanionAccessibilityService.kt").readText()
        val body = svc.substringAfter("private fun typePin").substringBefore("private fun digitOf")
        // the keep-awake window is asked for first, then every wait loop tends it; the window is let go when the attempt ends
        assertTrue(body.indexOf("startKeepAwake()") in 1 until body.indexOf("waitOutProxCover"))
        assertTrue(body.indexOf("startKeepAwake()") in 1 until body.indexOf("readyPad("))
        assertTrue(svc.substringAfter("private fun readyPad").substringBefore("private fun snapPad").contains("tend()"))
        assertTrue(svc.contains("DismissKeyguardActivity.release()"))
        assertTrue(svc.contains("KeepAlive.next(") && svc.contains("KeepStep.REWAKE") && svc.contains("wake()"))
        // 0.3.16's rules are still there: ready pad before typing, length checks, no refund once the last digit is pressed
        assertTrue(body.indexOf("readyPad(") in 1 until body.indexOf("press(k)"))
        assertTrue(body.indexOf("PinTyping.onTrack") in body.indexOf("press(k)") until body.indexOf("PinTyping.needsEnter"))
        assertFalse(body.substringAfter("PinTyping.needsEnter").let { it.contains("NOT_READY") || it.contains("NO_KEYPAD") || it.contains("UNLOCKED_ELSEWHERE") })
        // face unlock: the attempt ends with nothing typed, before the first digit
        assertTrue(body.indexOf("UNLOCKED_ELSEWHERE") in 1 until body.indexOf("press(k)"))
    }
}

class BlindPadSourceTest {
    private val svc = java.io.File("src/main/kotlin/app/botphone/iphonebridge/CompanionAccessibilityService.kt").readText()
    private val body = svc.substringAfter("private fun typePin").substringBefore("private fun readyPad")

    @Test fun theBlindPathKeepsEveryZeroThreeSixteenRule() {
        // never typed before a READY pad; the entry-less pad is re-checked between digits and given up on (nothing submitted) if it vanishes
        assertTrue(body.indexOf("readyPad(") in 1 until body.indexOf("press(k)"))
        assertTrue(body.indexOf("val blind = !snap.entryFound") in 1 until body.indexOf("press(k)"))
        val gone = body.substring(body.indexOf("\"pad_lost\"") - 300, body.indexOf("\"pad_lost\"") + 200)
        assertTrue("pad_lost is between digits", body.indexOf("\"pad_lost\"") in body.indexOf("press(k)") until body.indexOf("PinTyping.needsEnter"))
        assertFalse("nothing is deleted or pressed once the pad is gone", gone.contains("deleteKey") || gone.contains("press(") || gone.contains("clearEntry"))
        assertTrue(gone.contains("return PinEntry.NOT_READY"))
        assertTrue("first swipe only on a locked keyguard", svc.contains("isKeyguardLocked == true && runCatching { val (w, h) = screenSize(); swipe("))
        // with an entry view: after the last digit nothing but TYPED is returned, as in 0.3.16
        val after = body.substringAfter("PinTyping.needsEnter")
        assertFalse(after.contains("NOT_READY") || after.contains("NO_KEYPAD") || after.contains("UNLOCKED_ELSEWHERE"))
        assertTrue(after.contains("if (blind) return finishBlind(") || body.substringBefore("PinTyping.needsEnter").contains("if (blind) return finishBlind("))
        // the blind finish looks again, needs the same pad, presses nothing otherwise, and a keyguard that went away is TYPED
        val fin = svc.substringAfter("private fun finishBlind").substringBefore("\n    }\n")
        assertTrue(fin.contains("PinTyping.blindPadHolds(before, typed)") && fin.contains("\"pad_lost_end\""))
        assertFalse("after the last digit the try always counts", fin.contains("NOT_READY") || fin.contains("NO_KEYPAD") || fin.contains("UNLOCKED_ELSEWHERE"))
        assertTrue(fin.indexOf("\"pad_lost_end\"") < fin.indexOf("enterKey()"))
        assertTrue(fin.contains("isKeyguardLocked == false") && fin.contains("return PinEntry.TYPED"))
        assertFalse(fin.contains("deleteKey") || fin.contains("clearEntry"))
        // the keys that count are the keyguard window's own, clickable and visible; the entry rule is unchanged when an entry is found
        val snapSrc = svc.substringAfter("private fun snapPad").substringBefore("private fun keyguardOutline")
        assertTrue(snapSrc.contains("if (kg && n.isVisibleToUser && clickableUp(n)) kgKeys++") && snapSrc.contains("if (kg) signals += BouncerSignals.of"))
    }

    @Test fun deleteAndEnterKeysAreOnlyEverLookedForInTheKeyguardWindows() {
        for (fn in listOf("private fun deleteKey", "private fun enterKey")) {
            val f = svc.substringAfter(fn).substringBefore("\n    }\n")
            assertTrue(fn, f.contains("keyguardRoots().forEach") && !f.contains("windows.forEach") && !f.contains("windows."))
        }
        assertTrue(svc.contains("private fun isKeyguardWindow(pkg: String) = KeyguardPackages.matches(pkg)"))
        assertFalse("no lock/systemui/keyguard substring regex decides it", svc.substringAfter("private fun isKeyguardWindow").substringBefore("\n").contains("Regex"))
    }

    @Test fun theOutlineIsBuiltFromTheRedactorAndNeverReadsTheEntryText() {
        val outline = svc.substringAfter("private fun keyguardOutline").substringBefore("/** Vivo's")
        assertTrue(outline.contains("NodeSummary.line(sk)") && outline.contains("digitOf(n) == null"))
        assertFalse(outline.contains("entryLength") || outline.contains(".text?.length"))
        assertTrue(body.contains("nodes = if (last.entryFound) emptyList() else keyguardOutline()"))
        assertTrue("no all-windows fallback", outline.contains("keyguardRoots()") && !outline.contains("windows.") && !outline.contains("ifEmpty"))
        for (bad in listOf("Log.", "println", "printStackTrace")) assertFalse(bad, outline.contains(bad))
    }
}

class TryCapOverrideTest {
    private val PIN = "482915"
    private val kv = MapKv()
    private val cipher = FakeCipher()
    private var now = 1_000_000_000L
    private var changes = 0
    private val pins = PinVault(kv, cipher, { now }) { changes++ }

    private fun wrongTries(n: Int): Boolean { var exhausted = false; repeat(n) { pins.beginAttempt(); exhausted = pins.failed() }; return exhausted }

    @Test fun theCapIsThreeUntilARaiseAndThenSixAndItEndsByItself() {
        pins.enable(PIN)
        assertEquals(3, pins.maxAttempts()); assertEquals(0L, pins.capRemainingS())
        assertTrue(pins.raiseCap(60))
        assertEquals(PinVault.OVERRIDE_MAX_ATTEMPTS, pins.maxAttempts()); assertEquals(3600L, pins.capRemainingS())
        now += 30 * 60_000L
        assertEquals(1800L, pins.capRemainingS()); assertEquals(6, pins.attemptsLeft)
        now += 30 * 60_000L
        assertEquals(3, pins.maxAttempts()); assertEquals(0L, pins.capRemainingS()); assertEquals(3, pins.attemptsLeft)
        assertTrue("the PIN is still there: nothing was wrong", pins.enabled)
    }

    @Test fun aRaiseIsLimitedToADayAndOnlyWorksWhileThePinIsOn() {
        assertFalse("no PIN stored", pins.raiseCap(60))
        pins.enable(PIN)
        for (bad in listOf(0, -5, PinVault.OVERRIDE_MAX_MINUTES + 1)) assertFalse(bad.toString(), pins.raiseCap(bad))
        assertEquals(3, pins.maxAttempts())
        assertTrue(pins.raiseCap(PinVault.OVERRIDE_MAX_MINUTES)); assertEquals(24 * 3600L, pins.capRemainingS())
    }

    @Test fun wrongTriesCountToTheRaisedCapAndTheSixthWipesAsTheThirdUsedTo() {
        pins.enable(PIN); pins.raiseCap(600)
        assertFalse(wrongTries(5)); assertEquals(1, pins.attemptsLeft); assertTrue(pins.enabled)
        assertTrue("the sixth wrong try is the last", wrongTries(1)); assertFalse(pins.enabled); assertTrue(pins.lockedOut); assertNull(pins.beginAttempt())
        assertEquals(0L, pins.capRemainingS())
    }

    @Test fun aRaiseThatEndsAfterMoreThanThreeWrongTriesWipesThePinLikeThreeWould() {
        pins.enable(PIN); pins.raiseCap(10)
        assertFalse(wrongTries(4))
        now += 11 * 60_000L
        assertFalse("ending the raise wiped it", pins.enabled); assertTrue(pins.lockedOut); assertNull(pins.beginAttempt())
    }

    @Test fun aRaiseThatEndsWithThreeOrFewerWrongTriesKeepsThePinAndTheCountsOnTheOldCap() {
        pins.enable(PIN); pins.raiseCap(10)
        wrongTries(2)
        now += 11 * 60_000L
        assertTrue(pins.enabled); assertEquals(1, pins.attemptsLeft)
        assertTrue("the third wrong try wipes again", wrongTries(1))
    }

    @Test fun endingTurnsItOffAtOnceAndAWipeOrANewPinClearsIt() {
        pins.enable(PIN); pins.raiseCap(60); pins.endCap()
        assertEquals(3, pins.maxAttempts())
        pins.raiseCap(60); pins.wipe(); assertEquals(3, pins.maxAttempts()); assertEquals(0L, pins.capRemainingS())
        pins.enable(PIN); pins.raiseCap(60); pins.enable(PIN); assertEquals(3, pins.maxAttempts())
    }

    @Test fun aClockThatWentBackOrAnImpossibleExpiryEndsTheRaise() {
        pins.enable(PIN); pins.raiseCap(60)
        now -= 5 * 60_000L
        assertEquals("the phone's clock went back since it was set", 3, pins.maxAttempts())
        pins.raiseCap(60)
        kv.put("cap_until", (now + 3 * 24 * 3600_000L).toString())
        assertEquals("more than a day ahead is never honoured", 3, pins.maxAttempts())
    }

    @Test fun theRaiseDoesNotChangeTheWrongPinRulesInTheUnlockFlow() {
        val safety = SafetyPolicy()
        val fake = FakeActions(Screen("com.android.systemui", locked = true, keyguard = true))
        fake.unlockOnPin = false
        val flow = UnlockFlow(fake, safety, pins, clock = { now }, sleep = {})
        pins.enable(PIN); pins.raiseCap(60)
        flow.noteWake()
        val r = flow.run()
        assertEquals("wrong_pin", r.getString("reason")); assertEquals(1, fake.typedPins.size)       // one try, no retry inside the flow
        assertEquals("needs_wake", flow.run().getString("reason"))                                  // a wrong PIN ends the wake window
        assertEquals(5, pins.attemptsLeft)
        flow.noteWake(); fake.pinEntry = PinEntry.NO_KEYPAD
        assertEquals("no_keypad", flow.run().getString("reason")); assertEquals("refunded before the first digit", 5, pins.attemptsLeft)
    }

    @Test fun theCapOpIsBoundedAndTellsTheStateWithoutThePin() {
        val safety = SafetyPolicy()
        val h = OpHandler(FakeActions(), safety, pins, clock = { now })
        pins.enable(PIN)
        val off = h.handle("unlock_cap", JSONObject())
        assertEquals(3, off.getInt("tries_cap")); assertEquals(0L, off.getLong("expires_in_s")); assertTrue(off.getBoolean("enabled"))
        val on = h.handle("unlock_cap", JSONObject().put("minutes", 90))
        assertEquals(6, on.getInt("tries_cap")); assertEquals(5400L, on.getLong("expires_in_s")); assertEquals(6, on.getInt("tries_left"))
        assertFalse(on.toString().contains(PIN)); assertEquals(setOf("enabled", "tries_cap", "tries_left", "expires_in_s"), on.keys().asSequence().toSet())
        for (bad in listOf(-1, 1441, 100000)) assertEquals("bad_request", try { h.handle("unlock_cap", JSONObject().put("minutes", bad)); "" } catch (e: OpError) { e.code })
        safety.paused = true
        assertEquals("paused_by_owner", try { h.handle("unlock_cap", JSONObject().put("minutes", 60)); "" } catch (e: OpError) { e.code })
        assertEquals("ending is allowed while paused", 3, h.handle("unlock_cap", JSONObject().put("minutes", 0)).getInt("tries_cap"))
        pins.wipe(); safety.paused = false
        assertEquals("not_enabled", try { h.handle("unlock_cap", JSONObject().put("minutes", 60)); "" } catch (e: OpError) { e.code })
    }

    @Test fun nothingOnThePhoneCanRaiseTheCapExceptTheControlPlanesOp() {
        val root = java.io.File("src/main/kotlin/app/botphone/iphonebridge")
        val users = root.listFiles()!!.filter { it.name.endsWith(".kt") && it.readText().contains("raiseCap(") }.map { it.name }.toSet()
        assertEquals(setOf("PinVault.kt", "Unlock.kt"), users)
        assertFalse(java.io.File(root, "UnlockSettingsActivity.kt").readText().contains("raiseCap"))
    }
}

class FirstSwipeSourceTest {
    private val svc = java.io.File("src/main/kotlin/app/botphone/iphonebridge/CompanionAccessibilityService.kt").readText()
    private val body = svc.substringAfter("private fun typePin").substringBefore("private fun readyPad")

    @Test fun anUpwardSwipeFromTheLowerScreenIsDoneStraightAfterTheWakeBeforeAnyLookAtThePad() {
        val swipe = body.indexOf("val firstSwipe = ")
        assertTrue(swipe > body.indexOf("startKeepAwake()"))
        for (look in listOf("val before = snapPad()", "waitOutProxCover(", "readyPad(")) assertTrue(look, swipe in 1 until body.indexOf(look))
        assertTrue(body.substring(swipe, body.indexOf("val before")).contains("h * 0.95") && body.substring(swipe).contains("h * 0.30"))
        assertTrue("every diagnostics answer carries it", Regex("KeypadDiag\\(").findAll(body).count() == Regex("firstSwipe = firstSwipe").findAll(body).count())
    }

    @Test fun theDiagnosticsRecordIt() {
        assertTrue(KeypadDiag(0, 10, 2, true, "x", firstSwipe = true).toJson().getBoolean("first_swipe"))
        assertFalse(KeypadDiag(0, 10, 2, true, "x").toJson().getBoolean("first_swipe"))
    }
}
