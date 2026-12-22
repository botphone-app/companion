package app.botphone.iphonebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class SetupTest {
    private val none = SetupSnapshot(linked = false, notifications = false, accessibility = false, batteryUnrestricted = false, running = false)

    @Test fun theStartStepIsCalledStartConnection() {
        assertEquals("Start connection", SetupStep.START.title)
        val s = none.copy(linked = true, notifications = true, accessibility = true, batteryUnrestricted = true)
        assertEquals("Next: Start connection", SetupChecklist.summary(s))
    }

    @Test fun stepsComeInOrderAndOnlyTheFirstMissingOneIsNext() {
        assertEquals(SetupStep.LINK, SetupChecklist.next(none))
        var s = none.copy(linked = true)
        assertEquals(SetupStep.NOTIFICATIONS, SetupChecklist.next(s))
        s = s.copy(notifications = true); assertEquals(SetupStep.ACCESSIBILITY, SetupChecklist.next(s))
        s = s.copy(accessibility = true); assertEquals(SetupStep.BATTERY, SetupChecklist.next(s))
        s = s.copy(batteryUnrestricted = true); assertEquals(SetupStep.START, SetupChecklist.next(s))
        s = s.copy(running = true); assertNull(SetupChecklist.next(s)); assertTrue(SetupChecklist.ready(s))
        assertEquals("Ready", SetupChecklist.summary(s))
    }

    @Test fun anItemThatTurnsOffAgainIsTheNextStepAgain() {
        val ready = SetupSnapshot(true, true, true, true, true)
        assertTrue(SetupChecklist.ready(ready))
        val off = ready.copy(accessibility = false)
        assertEquals(SetupStep.ACCESSIBILITY, SetupChecklist.next(off))
        assertEquals(4, SetupChecklist.doneCount(off))
        assertEquals("Next: Turn on the accessibility service", SetupChecklist.summary(off))
    }

    @Test fun restrictedSettingsGuideComesOnlyAfterOneTryAndOnlyWhenRestricted() {
        val s = none.copy(linked = true, notifications = true)
        assertEquals(SetupChecklist.A11yHelp.CONFIRM_AND_WAIT, SetupChecklist.a11yHelp(s.copy(restricted = true, a11yTried = false)))
        assertEquals(SetupChecklist.A11yHelp.ALLOW_RESTRICTED, SetupChecklist.a11yHelp(s.copy(restricted = true, a11yTried = true)))
        assertEquals(SetupChecklist.A11yHelp.CONFIRM_AND_WAIT, SetupChecklist.a11yHelp(s.copy(restricted = false, a11yTried = true)))
        assertEquals(SetupChecklist.A11yHelp.NONE, SetupChecklist.a11yHelp(s.copy(accessibility = true, restricted = true, a11yTried = true)))
        assertTrue(SetupChecklist.a11yNote(s.copy(restricted = true, a11yTried = true)).contains("Allow restricted settings"))
    }

    @Test fun vivoNeverGetsTheRestrictedHintAndOtherPhonesKeepIt() {
        val r = none.copy(linked = true, notifications = true, restricted = true, a11yTried = true)
        val stock = SetupChecklist.a11yNote(r)
        assertTrue(stock.contains("Allow restricted settings") && stock.contains("near the bottom"))
        assertEquals("Allow restricted settings (App info)", SetupChecklist.a11yButton(r)); assertTrue(SetupChecklist.a11yOpensAppInfo(r))
        val v = r.copy(vivoFamily = true)
        val note = SetupChecklist.a11yNote(v)
        assertTrue(note.startsWith("Turn on the Bot Phone Companion switch."))
        for (gone in listOf("Lift restriction", "\u89E3\u9664\u9650\u5236", "App info", "\u5E94\u7528\u4FE1\u606F", "restricted", "\u22EE", "Allow restricted settings")) assertFalse(gone, note.contains(gone))
        assertEquals(SetupChecklist.A11yHelp.CONFIRM_AND_WAIT, SetupChecklist.a11yHelp(v))
        assertEquals("Open the accessibility page", SetupChecklist.a11yButton(v)); assertFalse(SetupChecklist.a11yOpensAppInfo(v))
        assertEquals("Open the accessibility page", SetupChecklist.a11yButton(v.copy(restricted = false)))
        assertFalse(SetupChecklist.a11yOpensAppInfo(v.copy(accessibility = true)))
    }

    @Test fun vivoNoteOnlyOnVivoFamily() {
        val s = none.copy(linked = true)
        assertTrue(SetupChecklist.a11yNote(s.copy(vivoFamily = true)).contains("wait a few seconds"))
        assertFalse(SetupChecklist.a11yNote(s).contains("vivo"))
        assertTrue(SetupChecklist.vivoFamily("vivo")); assertTrue(SetupChecklist.vivoFamily("BBK", "iQOO")); assertFalse(SetupChecklist.vivoFamily("samsung", "samsung"))
    }

    @Test fun restrictedDetection() {
        assertFalse(SetupChecklist.restricted(32, true, false))              // before Android 13: no such thing
        assertTrue(SetupChecklist.restricted(33, true, true))                // app-ops says restricted
        assertFalse(SetupChecklist.restricted(34, false, false))             // app-ops says allowed
        assertTrue(SetupChecklist.restricted(34, null, false))               // unknown: a sideload is assumed restricted
        assertFalse(SetupChecklist.restricted(34, null, true))               // unknown, from the Play Store: not restricted
        assertTrue(SetupChecklist.installedFromStore("com.android.vending")); assertFalse(SetupChecklist.installedFromStore(null))
    }

    @Test fun oemIntentsOnlyForVivoAndIqooAndNeverEmptyThere() {
        assertTrue(SetupIntents.oemBackground("samsung").isEmpty())
        assertTrue(SetupIntents.oemBackground("vivo").isNotEmpty())
        assertTrue(SetupIntents.oemBackground("BBK", "iqoo").any { it.first == "com.iqoo.secure" })
        assertEquals("app.botphone.iphonebridge/app.botphone.iphonebridge.CompanionAccessibilityService", SetupIntents.serviceComponent("app.botphone.iphonebridge"))
    }

    @Test fun verifierIsLongRandomAndChallengeIsItsSha256() {
        val v = LinkSignIn.newVerifier(SecureRandom())
        assertTrue(v.length >= 43 && Regex("^[A-Za-z0-9_-]+$").matches(v))
        assertNotEquals(v, LinkSignIn.newVerifier())
        assertEquals(43, LinkSignIn.challenge(v).length)
        // RFC 7636 appendix B example
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", LinkSignIn.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun theMatchCodeComesFromTheStartAnswer() {
        assertEquals("042", LinkSignIn.parseMatchCode("{\"request_id\":\"lr_x\",\"match_code\":\"042\"}"))
        assertEquals("", LinkSignIn.parseMatchCode("{\"request_id\":\"lr_x\"}"))
    }

    @Test fun theUrlAndTheDeepLinkCarryNoSecret() {
        val id = "lr_" + "a".repeat(24)
        assertEquals("https://botphone.app/link-phone/$id", LinkSignIn.approveUrl("botphone.app", id))
        assertEquals(id, LinkSignIn.requestFromLink("botphone-companion", "linked", id))
        assertNull(LinkSignIn.requestFromLink("https", "linked", id))
        assertNull(LinkSignIn.requestFromLink("botphone-companion", "evil", id))
        assertNull(LinkSignIn.requestFromLink("botphone-companion", "linked", "x; drop"))
        assertNull(LinkSignIn.requestFromLink("botphone-companion", "linked", null))
        val body = LinkSignIn.startBody(LinkSignIn.challenge("v".repeat(50)), " Pixel X ")
        assertTrue(body.contains("\"label\":\"Pixel X\"") && !body.contains("verifier"))
    }

    @Test fun claimAnswers() {
        val ok = """{"state":"approved","device_id":"dev_1","credential":"bpd_x","phone_name":"my-phone-1"}"""
        val l = LinkSignIn.classify(200, ok) as LinkSignIn.Claim.Linked
        assertEquals("bpd_x", l.credentials.credential); assertEquals("my-phone-1", l.credentials.phoneName)
        assertEquals(LinkSignIn.Claim.Pending, LinkSignIn.classify(202, """{"state":"pending"}"""))
        assertEquals(LinkSignIn.Claim.Denied, LinkSignIn.classify(403, """{"code":"denied"}"""))
        assertTrue(LinkSignIn.classify(403, """{"code":"bad_request"}""") is LinkSignIn.Claim.Failed)
        assertEquals(LinkSignIn.Claim.Expired, LinkSignIn.classify(410, ""))
        assertEquals(LinkSignIn.Claim.Used, LinkSignIn.classify(409, ""))
        assertEquals(LinkSignIn.Claim.Pending, LinkSignIn.classify(429, ""))
        assertTrue(LinkSignIn.classify(200, "junk") is LinkSignIn.Claim.Failed)
        assertTrue(LinkSignIn.message(LinkSignIn.Claim.Denied).contains("nothing was linked"))
    }
}

class AutoStartTest {
    @Test fun restartsAfterBootOrUpdateOnlyWhenLinkedAndNotStopped() {
        for (a in listOf(AutoStart.BOOT, AutoStart.REPLACED)) {
            assertTrue(AutoStart.shouldStart(a, hasCredential = true, stopped = false))
            assertFalse(AutoStart.shouldStart(a, hasCredential = false, stopped = false))  // unlinked
            assertFalse(AutoStart.shouldStart(a, hasCredential = true, stopped = true))    // the person pressed Stop
        }
    }

    @Test fun anUpdateFromABuildThatNeverWroteTheFlagDoesNotRestartTheLink() {
        assertTrue(AutoStart.STOPPED_DEFAULT)
        for (a in listOf(AutoStart.BOOT, AutoStart.REPLACED)) assertFalse(AutoStart.shouldStart(a, hasCredential = true, stopped = AutoStart.STOPPED_DEFAULT))
    }

    @Test fun otherActionsNeverStartIt() {
        assertFalse(AutoStart.shouldStart(null, true, false))
        assertFalse(AutoStart.shouldStart("android.intent.action.USER_PRESENT", true, false))
        assertFalse(AutoStart.shouldStart("app.botphone.iphonebridge.BYOP_AUTOSTART", true, false))
    }

    @Test fun diagnosticVersionIsTheBuildsNotAHardcodedOne() {
        assertEquals(BuildConfig.VERSION_NAME, BuildInfo.VERSION)
        assertFalse(BuildInfo.VERSION.contains("0.2.4"))
    }
}


class SmokeStartTest {
    @Test fun itIsGuardedByTheDumpPermissionAndLogsOnlyACleanNonce() {
        assertEquals("android.permission.DUMP", SmokeStart.PERMISSION)
        assertEquals("ab12", SmokeStart.cleanNonce("ab12"))
        assertEquals("none", SmokeStart.cleanNonce("a b; rm -rf"))
        assertEquals("none", SmokeStart.cleanNonce(null))
        assertEquals("none", SmokeStart.cleanNonce("x".repeat(33)))
        assertEquals("smoke start nonce=ab12 result=1", SmokeStart.logLine("ab12", SmokeStart.STARTED))
    }

    @Test fun itStartsOnlyALinkedPhoneAndRespectsAnExplicitStop() {
        assertEquals(SmokeStart.STARTED, SmokeStart.decide(hasCredential = true, stoppedByPerson = false))
        assertEquals(SmokeStart.NO_CREDENTIAL, SmokeStart.decide(hasCredential = false, stoppedByPerson = false))
        assertEquals(SmokeStart.NO_CREDENTIAL, SmokeStart.decide(hasCredential = false, stoppedByPerson = true))
        assertEquals(SmokeStart.STOPPED_BY_PERSON, SmokeStart.decide(hasCredential = true, stoppedByPerson = true))
    }
}
