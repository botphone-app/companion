package app.botphone.iphonebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PadReadinessTest {
    private fun snap(keys: Int = 10, visible: Boolean = true, entry: Boolean = true, entryVisible: Boolean = true, focused: Boolean = true, geo: String = "0[1,2][3,4]") =
        PadSnap(keys, visible, entry, entryVisible, focused, 0, geo)

    @Test fun aPadIsUsableOnlyWithAllTenVisibleKeysAndAVisibleFocusedEntry() {
        assertTrue(snap().usable)
        assertFalse(snap(keys = 9).usable)
        assertFalse(snap(visible = false).usable)
        assertFalse(snap(entry = false).usable)
        assertFalse(snap(entryVisible = false).usable)
        assertFalse(snap(focused = false).usable)
    }

    @Test fun readyNeedsTwoUsableLooksWithTheSamePositions() {
        assertTrue(PadReadiness.stable(snap(), snap()))
        assertFalse("still animating", PadReadiness.stable(snap(geo = "0[1,2][3,4]"), snap(geo = "0[1,40][3,44]")))
        assertFalse("not usable on the second look", PadReadiness.stable(snap(), snap(focused = false)))
        assertFalse("not usable on the first look", PadReadiness.stable(snap(keys = 8), snap()))
    }

    @Test fun diagnosticsCarryCountsAndAnEntryDeltaNeverALength() {
        val j = KeypadDiag(10, 10, 1, true, "com.android.systemui", stage = "entry_mismatch", entryFound = true, entryDelta = -3).toJson()
        assertTrue(j.getInt("entry_delta") == -3 && j.getString("stage") == "entry_mismatch" && j.getBoolean("entry_found"))
        assertFalse(j.has("entry_length"))
        assertTrue(KeypadDiag(1, 1, 0, false, "x", entryDelta = 99).toJson().getInt("entry_delta") == 16)
    }
}

class BouncerSignalsTest {
    private fun node(cls: String = "android.view.View", id: String = "", text: String = "", desc: String = "", clickable: Boolean = false,
                     visible: Boolean = true, password: Boolean = false) = NodeSketch(cls, id, text, desc, "[0,0][10,10]", clickable, visible, password)
    private fun snap(keys: Int = 10, kg: Int = 10, entry: Boolean = false, entryVisible: Boolean = true, focused: Boolean = true,
                     signals: Set<String> = setOf("delete_key", "pin_id"), geo: String = "0[1,2][3,4]") =
        PadSnap(keys, true, entry, entryVisible, focused, 0, geo, kg, signals)

    @Test fun aPadWithNoEntryViewNeedsTenClickableKeysInTheKeyguardWindowAndAnotherBouncerSign() {
        assertTrue(snap().usable)
        assertFalse("no sign of the bouncer besides the keys", snap(signals = emptySet()).usable)
        assertFalse("a delete key alone is on other screens too", snap(signals = setOf("delete_key")).usable)
        assertFalse("so are Enter and emergency", snap(signals = setOf("delete_key", "enter_key", "emergency")).usable)
        for (pin in listOf("pin_id", "pin_class", "prompt")) assertTrue(pin, snap(signals = setOf(pin)).usable)
        assertFalse("a SIM or PUK bouncer is never usable", snap(signals = setOf("pin_id", "sim_pin")).usable)
        assertFalse("not even with an entry view", snap(entry = true, signals = setOf("sim_pin")).usable)
        assertFalse("the keys are not in the keyguard's own window", snap(kg = 0).usable)
        assertFalse("nine keys", snap(keys = 9, kg = 9).usable)
        assertFalse("ten keys but only nine are clickable in the keyguard", snap(kg = 9).usable)
    }

    @Test fun anEntryViewThatIsFoundStaysTheOldStrictRuleAndSignalsNeverOverrideIt() {
        assertTrue(snap(entry = true, signals = emptySet(), kg = 0).usable)
        assertFalse("found but still animating: signals do not rescue it", snap(entry = true, entryVisible = false).usable)
        assertFalse(snap(entry = true, focused = false).usable)
    }

    @Test fun readyNeedsTheSameSignsAndEntryStateOnBothLooks() {
        assertTrue(PadReadiness.stable(snap(), snap()))
        assertFalse(PadReadiness.stable(snap(), snap(signals = setOf("pin_id", "emergency"))))
        assertFalse(PadReadiness.stable(snap(), snap(entry = true)))
        assertFalse(PadReadiness.stable(snap(), snap(geo = "0[1,40][3,44]")))
    }

    @Test fun eachBouncerSignIsRecognisedOnlyOnAVisibleNode() {
        assertEquals(setOf("delete_key"), BouncerSignals.of(node(id = "com.android.systemui:id/delete_button")))
        assertEquals(setOf("delete_key"), BouncerSignals.of(node(desc = "删除")))
        assertEquals(setOf("enter_key"), BouncerSignals.of(node(id = "com.android.systemui:id/key_enter")))
        assertEquals(setOf("enter_key"), BouncerSignals.of(node(desc = "确定")))
        assertEquals(setOf("emergency"), BouncerSignals.of(node(text = "紧急呼叫")))
        assertEquals(setOf("emergency"), BouncerSignals.of(node(id = "x:id/emergency_call_button")))
        assertEquals(setOf("prompt"), BouncerSignals.of(node(text = "输入密码")))
        assertEquals(setOf("prompt"), BouncerSignals.of(node(desc = "Enter PIN")))
        assertEquals(setOf("pin_class"), BouncerSignals.of(node(cls = "com.android.keyguard.PasswordTextView")))
        assertEquals(setOf("pin_id"), BouncerSignals.of(node(id = "com.android.systemui:id/pinEntry")))
        assertTrue(BouncerSignals.of(node(id = "x:id/delete_button", visible = false)).isEmpty())
        assertTrue("the entry view has its own rule", BouncerSignals.of(node(password = true)).isEmpty())
    }

    @Test fun ordinaryLockScreenNodesAreNoSign() {
        for (n in listOf(node(text = "07:56"), node(id = "x:id/clock"), node(text = "Messages", clickable = true), node(text = "Swipe up to unlock"),
                         node(cls = "android.widget.TextView", id = "x:id/keyguard_status_area"), node(desc = "Camera"), node(desc = "Delete this notification", id = "x:id/n")))
            assertTrue(n.toString(), BouncerSignals.of(n).isEmpty())
    }

    @Test fun theOutlineKeepsClassIdAndBoundsAndOnlyTheWordsABouncerUses() {
        assertEquals("View|delete_button||[0,0][10,10]|c", NodeSummary.line(node(id = "com.android.systemui:id/delete_button", clickable = true)))
        assertTrue(NodeSummary.line(node(text = "输入密码")).contains("|输入密码|"))
        assertTrue(NodeSummary.line(node(text = "紧急呼叫", clickable = true)).contains("|紧急呼叫|"))
        assertTrue("a notification title is redacted to its length", NodeSummary.line(node(text = "Mum: dinner at 7?", clickable = true)).contains("|#17|"))
        assertTrue("a clock is redacted", NodeSummary.line(node(text = "07:56")).contains("|#5|"))
        assertTrue(NodeSummary.line(node(desc = "Alice")).contains("|#5|"))
    }

    @Test fun theOutlineAllowListIsExactPhrasesOnlyNoWildcardMatchesNotificationText() {
        for (leak in listOf("Your PIN was reset by the bank", "Reset your password now", "Forgot password?", "忘记密码", "你的密码已更改", "Enter PIN to see notification content",
                            "PIN", "password", "forgot your pin", "输入密码以查看通知", "Back up your photos", "OK, see you at 7")) {
            val l = NodeSummary.line(node(text = leak, clickable = true))
            assertTrue(leak + " -> " + l, l.contains("|#" + leak.length + "|") && !l.contains(leak))
        }
        for (ok in listOf("Enter PIN", "enter your password", "输入密码", "请输入PIN", "Emergency call", "紧急呼叫", "Delete", "OK", "确定", "Cancel", "返回", "Try again", "重试"))
            assertTrue(ok, NodeSummary.line(node(text = ok)).contains("|$ok|"))
    }

    @Test fun onlyTheSystemUiOrAKeyguardPackageIsTheLockScreen() {
        for (yes in listOf("com.android.systemui", "com.vivo.keyguard", "com.android.keyguard", "com.oem.KeyGuard.service")) assertTrue(yes, KeyguardPackages.matches(yes))
        for (no in listOf("com.android.deskclock", "com.google.android.deskclock", "com.example.lockscreenwidget", "com.android.systemui.plugin", "com.vivo.lockbox", "com.example.mail", ""))
            assertFalse(no, KeyguardPackages.matches(no))
    }

    @Test fun aSimOrPukPromptIsRecognisedWhateverTheBouncerCallsItself() {
        assertTrue("sim_pin" in BouncerSignals.of(node(text = "Enter SIM PIN")))
        assertTrue("sim_pin" in BouncerSignals.of(node(text = "Enter PUK code")))
        assertTrue("sim_pin" in BouncerSignals.of(node(id = "com.android.systemui:id/keyguard_sim_pin_view")))
        assertTrue("sim_pin" in BouncerSignals.of(node(id = "com.android.systemui:id/keyguard_sim_puk_view")))
        assertTrue("sim_pin" in BouncerSignals.of(node(desc = "输入SIM卡PIN码")))
        assertFalse("sim_pin" in BouncerSignals.of(node(text = "Enter PIN")))
        assertFalse("sim_pin" in BouncerSignals.of(node(text = "Simple", id = "x:id/similar")))
    }

    @Test fun blindEnterNeedsThePadStillThereWithTheSameSignsAndAVisibleEnterKey() {
        val before = setOf("pin_id", "delete_key")
        fun now(keys: Int = 10, kg: Int = 10, signals: Set<String> = before) = PadSnap(keys, true, false, false, false, 0, "g", kg, signals)
        assertTrue(PinTyping.blindPadHolds(before, now()))
        assertTrue("more signs are fine", PinTyping.blindPadHolds(before, now(signals = before + "enter_key")))
        assertFalse(PinTyping.blindPadHolds(before, now(keys = 9)))
        assertFalse(PinTyping.blindPadHolds(before, now(kg = 9)))
        assertFalse("a sign is gone", PinTyping.blindPadHolds(before, now(signals = setOf("delete_key"))))
        assertFalse("a SIM prompt appeared", PinTyping.blindPadHolds(before, now(signals = before + "sim_pin")))
        assertTrue(PinTyping.blindEnter(true, true)); assertFalse(PinTyping.blindEnter(true, false)); assertFalse(PinTyping.blindEnter(false, true))
    }

    @Test fun nothingTypedOrPasswordLikeIsEverInTheOutline() {
        val typed = "482915"
        val pw = NodeSummary.line(node(cls = "android.widget.EditText", text = typed, password = true))
        val dots = NodeSummary.line(node(cls = "com.android.keyguard.PasswordTextView", desc = "Enter PIN, 6 digits entered: $typed"))
        val digits = NodeSummary.line(node(text = typed))
        for (l in listOf(pw, dots, digits)) assertFalse(l, l.contains(typed) || l.contains("482"))
        assertTrue(pw.contains("|#6|") && dots.contains("|#"))
        assertEquals("a password-like node never shows a label", "|#", Regex("\\|#").find(dots)!!.value)
    }

    @Test fun theDiagnosticsCarryTheOutlineOnlyWhenTheEntryViewWasNotFoundAndItIsBounded() {
        val lines = (1..80).map { "View|id$it||[0,0][1,1]" }
        val j = KeypadDiag(0, 10, 2, true, "com.android.systemui", stage = "not_ready", entryFound = false, signals = listOf("delete_key"), nodes = lines).toJson()
        assertEquals(NodeSummary.MAX_NODES, j.getJSONArray("nodes").length())
        assertEquals("delete_key", j.getJSONArray("signals").getString(0))
        val found = KeypadDiag(10, 10, 0, false, "com.android.systemui", stage = "entry_mismatch", entryFound = true, nodes = lines).toJson()
        assertFalse(found.has("nodes"))
        assertTrue(KeypadDiag(0, 0, 0, false, "x", nodes = listOf("a".repeat(500))).toJson().getJSONArray("nodes").getString(0).length <= NodeSummary.MAX_LINE)
    }

}
