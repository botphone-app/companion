package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BridgeOpsTest {
    private class Rec : ReportSink {
        val sent = ArrayList<Pair<Int, List<Byte>>>()
        var up = true
        override fun send(reportId: Int, data: ByteArray): Boolean { if (up) sent.add(reportId to data.toList()); return up }
    }

    private var now = 1_000_000L

    private fun ops(r: Rec, connected: () -> Boolean = { r.up }): Pair<BridgeOps, Controller> {
        val c = Controller(r, { }, Calibration(screen = ScreenSize(100, 200)), absoluteMode = true)
        return BridgeOps(c, { now }, connected) to c
    }

    private fun args(s: String) = JSONObject(s)

    private fun code(f: () -> Unit): String = try { f(); "" } catch (e: OpError) { e.code }

    @Test fun pixelsBecomePoints() {
        val p = FrameMap.toPoints(300.0, 600.0, 600, 1200, 100, 200)!!
        assertEquals(50.0, p.first, 1e-9); assertEquals(100.0, p.second, 1e-9)
    }

    @Test fun badPicturesAreRefused() {
        assertNull(FrameMap.toPoints(1.0, 1.0, 0, 0, 100, 200))
        assertNull(FrameMap.toPoints(-1.0, 1.0, 600, 1200, 100, 200))
        assertNull(FrameMap.toPoints(601.0, 1.0, 600, 1200, 100, 200))
        assertNull(FrameMap.toPoints(Double.NaN, 1.0, 600, 1200, 100, 200))
        assertNull("rotated picture", FrameMap.toPoints(1.0, 1.0, 1200, 600, 100, 200))
        assertNull("other aspect", FrameMap.toPoints(1.0, 1.0, 720, 1280, 100, 200))
    }

    @Test fun tapMovesToTheMappedPointAndClicks() {
        val r = Rec(); val (o, c) = ops(r)
        o.handle("hid_tap", args("""{"x":300,"y":600,"fw":600,"fh":1200,"deadline_ms":1005000}"""))
        assertEquals(50.0, c.pointer.x, 1e-6); assertEquals(100.0, c.pointer.y, 1e-6)
        assertTrue(r.sent.isNotEmpty())
    }

    @Test fun doubleTapClicksTwice() {
        val r = Rec(); val (o, _) = ops(r)
        o.handle("hid_tap", args("""{"x":300,"y":600,"fw":600,"fh":1200,"count":2,"deadline_ms":1005000}"""))
        val presses = r.sent.count { it.first == HidReports.ID_ABSOLUTE && it.second[0].toInt() == HidReports.BTN_LEFT }
        assertEquals(2, presses)
    }

    @Test fun typeSendsKeysAndReportsWhatItSkipped() {
        val r = Rec(); val (o, _) = ops(r)
        val res = o.handle("hid_type", args("""{"text":"Hé","deadline_ms":1005000}"""))
        assertEquals("é", res.getString("skipped"))
        assertTrue(r.sent.any { it.first == HidReports.ID_KEYBOARD })
    }

    @Test fun homeSendsTheConsumerKey() {
        val r = Rec(); val (o, _) = ops(r)
        o.handle("hid_home", args("""{"deadline_ms":1005000}"""))
        assertTrue(r.sent.any { it.first == HidReports.ID_CONSUMER })
    }

    @Test fun noIphoneConnectedIsNoHost() {
        val r = Rec(); r.up = false
        val (o, _) = ops(r)
        assertEquals("no_host", code { o.handle("hid_tap", args("""{"x":1,"y":1,"fw":600,"fh":1200,"deadline_ms":1005000}""")) })
        assertEquals("no_host", code { BridgeOps(Controller(r, { }, Calibration(screen = ScreenSize(100, 200)), true), connected = { true }).handle("hid_home", args("""{"deadline_ms":9999999999999}""")) })
    }

    @Test fun nothingElseIsRelayed() {
        val r = Rec(); val (o, _) = ops(r)
        for (op in listOf("tap", "screenshot", "launch", "unlock", "hid_format")) assertEquals(op, "unsupported", code { o.handle(op, args("{}")) })
        assertTrue(r.sent.isEmpty())
    }

    @Test fun mismatchedPicturesAndLongTextAreRefusedBeforeAnyReport() {
        val r = Rec(); val (o, _) = ops(r)
        assertEquals("screen_mismatch", code { o.handle("hid_tap", args("""{"x":10,"y":10,"fw":720,"fh":1280,"deadline_ms":1005000}""")) })
        assertEquals("bad_request", code { o.handle("hid_tap", args("""{"x":10,"fw":600,"fh":1200,"deadline_ms":1005000}""")) })
        assertEquals("bad_request", code { o.handle("hid_type", args("""{"text":"${"a".repeat(501)}","deadline_ms":1005000}""")) })
        assertTrue(r.sent.isEmpty())
    }

    @Test fun linkSessionAnswersRelayedOpsAndErrors() {
        val r = Rec(); val (o, _) = ops(r)
        val s = LinkSession(o)
        val ok = JSONObject(s.reply("""{"id":4,"op":"hid_home","args":{"deadline_ms":1005000}}""")!!)
        assertTrue(ok.getBoolean("ok"))
        r.up = false
        val bad = JSONObject(s.reply("""{"id":5,"op":"hid_home","args":{"deadline_ms":1005000}}""")!!)
        assertEquals("no_host", bad.getJSONObject("error").getString("code"))
    }

    @Test fun helloListsHidCapsOnlyWhileTheIphoneIsConnected() {
        val on = JSONObject(LinkSession.helloBridge("14", 100, 200, true))
        val off = JSONObject(LinkSession.helloBridge("14", 100, 200, false))
        assertEquals("iphone_bridge", on.getString("mode"))
        assertTrue(on.getJSONArray("caps").toString().contains("hid_tap"))
        assertEquals("""["hid_status"]""", off.getJSONArray("caps").toString())
    }

    @Test fun theLinkRequestCarriesTheMode() {
        val bridge = JSONObject(LinkSignIn.startBody("c".repeat(43), "Bridge", null, LinkSignIn.MODE_IPHONE_BRIDGE))
        assertEquals("iphone_bridge", bridge.getString("mode")); assertEquals("android", bridge.getString("platform"))
        assertEquals("use_this_phone", JSONObject(LinkSignIn.startBody("c".repeat(43), "Phone")).getString("mode"))
    }

    @Test fun bothModesLinkOnlyByBrowserSignInWithTheMatchCode() {
        val dir = "src/main/kotlin/app/botphone/iphonebridge/"
        val bridge = java.io.File(dir + "MainActivity.kt").readText()
        val phone = java.io.File(dir + "UseThisPhoneActivity.kt").readText()
        assertTrue(bridge.contains("Pairing.startLink(") && bridge.contains("LinkSignIn.MODE_IPHONE_BRIDGE") && bridge.contains("settings.pendingMatch"))
        assertTrue(phone.contains("Pairing.startLink(") && phone.contains("st.pendingMatch"))
        for (f in java.io.File(dir).listFiles()!!.filter { it.name.endsWith(".kt") }) {
            val t = f.readText()
            assertFalse(f.name, t.contains("devices/pair\"") || t.contains("Use a code instead") || t.contains("Pairing.pair(") || t.contains("pairBody") || t.contains("pairMessage"))
        }
    }

    @Test fun anOpPastItsDeadlineIsDroppedAndSendsNothing() {
        val r = Rec(); val (o, _) = ops(r)
        for ((op, a) in listOf("hid_tap" to """{"x":1,"y":1,"fw":600,"fh":1200,"deadline_ms":999999}""",
                               "hid_type" to """{"text":"x","deadline_ms":999999}""",
                               "hid_home" to """{"deadline_ms":999999}""", "hid_swipe" to """{"x1":1,"y1":1,"x2":2,"y2":2,"fw":600,"fh":1200,"deadline_ms":999999}""")) {
            assertEquals(op, "expired", code { o.handle(op, args(a)) })
        }
        assertTrue(r.sent.isEmpty())
    }

    @Test fun anOpExactlyAtItsDeadlineStillRuns() {
        val r = Rec(); val (o, _) = ops(r)
        o.handle("hid_home", args("""{"deadline_ms":1000000}"""))
        assertTrue(r.sent.isNotEmpty())
    }

    @Test fun aMissingOrUnusableDeadlineIsDropped() {
        val r = Rec(); val (o, _) = ops(r)
        for (a in listOf("{}", """{"deadline_ms":"soon"}""", """{"deadline_ms":0}""", """{"deadline_ms":-5}""")) {
            assertEquals(a, "expired", code { o.handle("hid_home", args(a)) })
        }
        assertTrue(r.sent.isEmpty())
    }

    @Test fun anOpThatWaitedForThePointerPastItsDeadlineIsDroppedWhenItsTurnComes() {
        val r = Rec(); val (o, c) = ops(r)
        var result = ""
        val t = Thread { result = code { o.handle("hid_tap", args("""{"x":300,"y":600,"fw":600,"fh":1200,"deadline_ms":1000500}""")) } }
        synchronized(c) {            // another input holds the pointer
            t.start()
            Thread.sleep(100)
            now = 1_001_000L          // the deadline passes while it waits
        }
        t.join(5000)
        assertEquals("expired", result)
        assertTrue(r.sent.isEmpty())
    }

    @Test fun onlyOneClaimRunsAtATime() {
        val g = ClaimGate()
        assertFalse(g.busy)
        assertTrue(g.tryStart()); assertTrue(g.busy)
        assertFalse(g.tryStart())   // a return link arriving mid-claim is skipped, not run a second time
        g.finish(); assertFalse(g.busy)
        assertTrue(g.tryStart())
    }

    @Test fun manyCallersAtOnceGetTheGateExactlyOnce() {
        val g = ClaimGate(); val won = java.util.concurrent.atomic.AtomicInteger()
        val go = java.util.concurrent.CountDownLatch(1)
        val ts = (1..16).map { Thread { go.await(); if (g.tryStart()) won.incrementAndGet() }.also { it.start() } }
        go.countDown(); ts.forEach { it.join() }
        assertEquals(1, won.get())
    }

    @Test fun bothScreensTakeTheGateBeforeTheyCallTheServerAndReleaseItWhenTheAnswerIsIn() {
        val dir = "src/main/kotlin/app/botphone/iphonebridge/"
        for (f in listOf("MainActivity.kt", "UseThisPhoneActivity.kt")) {
            val poll = java.io.File(dir + f).readText().substringAfter("private fun poll(").substringBefore("private fun ")
            assertTrue(f, poll.indexOf("claim.tryStart()") in 0 until poll.indexOf("Pairing.claimLink("))
            assertTrue(f, poll.contains("claim.finish()") && poll.indexOf("claim.finish()") > poll.indexOf("Pairing.claimLink("))
        }
    }
}
