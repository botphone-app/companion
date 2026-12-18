package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerApiTest {
    private class Rec : ReportSink {
        val sent = ArrayList<Pair<Int, List<Byte>>>()
        var up = true
        override fun send(reportId: Int, data: ByteArray): Boolean { if (up) sent.add(reportId to data.toList()); return up }
    }

    private val sleeps = ArrayList<Long>()
    private fun controller(r: Rec) = Controller(r, { sleeps.add(it) })

    @Test fun parkMarksPointerKnown() {
        val r = Rec(); val c = controller(r)
        c.park()
        assertTrue(c.pointer.known)
        assertTrue(r.sent.all { it.first == HidReports.ID_MOUSE && it.second[1].toInt() == -127 })
    }

    @Test fun tapParksThenMovesThenClicks() {
        val r = Rec(); val c = controller(r)
        c.tapAt(100.0, 0.0)
        val mouse = r.sent.filter { it.first == HidReports.ID_MOUSE }.map { it.second }
        assertEquals(0, mouse.last()[0].toInt())
        assertTrue(mouse.any { it[0].toInt() == 1 })
        assertEquals(100.0, c.pointer.x, c.calibration.gains.pointsPerReport(c.calibration.fineStep))
    }

    @Test fun absoluteModeUsesAbsoluteReports() {
        val r = Rec(); val c = Controller(r, { }, Calibration(screen = ScreenSize(100, 200)), absoluteMode = true)
        c.tapAt(50.0, 100.0)
        assertTrue(r.sent.all { it.first == HidReports.ID_ABSOLUTE })
        assertEquals(listOf<Byte>(0, 0xFF.toByte(), 0x3F, 0xFF.toByte(), 0x3F), r.sent[0].second)
    }

    @Test fun typeReportsSkippedAndShifts() {
        val r = Rec(); val c = controller(r)
        assertEquals("é", c.type("Hé"))
        assertEquals(listOf<Byte>(2, 0, 0x0B, 0, 0, 0, 0, 0), r.sent[0].second)
        assertEquals(ByteArray(8).toList(), r.sent[1].second)
    }

    @Test fun homeMethods() {
        val r = Rec(); val c = controller(r)
        c.home()
        assertEquals(HidReports.ID_CONSUMER, r.sent[0].first)
        assertEquals(listOf<Byte>(0x23, 0x02), r.sent[0].second)
        r.sent.clear(); c.home("cmdh")
        assertEquals(HidReports.MOD_LGUI.toByte(), r.sent[0].second[0])
    }

    @Test fun notConnectedThrows() {
        val r = Rec(); r.up = false
        try { controller(r).click(); throw AssertionError("expected") } catch (_: NotConnectedException) {}
    }

    @Test fun apiAuthAndRoutes() {
        val r = Rec(); val c = controller(r)
        val api = Api(c, "tok", { true })
        assertEquals(401, api.handle("GET", "/v1/status", "", null).status)
        assertEquals(401, api.handle("GET", "/v1/status", "", "Bearer nope").status)
        assertEquals(200, api.handle("GET", "/v1/status", "", "Bearer tok").status)
        assertEquals(404, api.handle("GET", "/v1/zzz", "", "Bearer tok").status)
        assertEquals(400, api.handle("POST", "/v1/tap", "{}", "Bearer tok").status)
        assertEquals(400, api.handle("POST", "/v1/tap", "{bad", "Bearer tok").status)
        assertEquals(200, api.handle("POST", "/v1/tap", """{"x":10,"y":10}""", "Bearer tok").status)
        val t = api.handle("POST", "/v1/type", """{"text":"hi"}""", "Bearer tok")
        assertEquals("", t.body.getString("skipped"))
        r.up = false
        assertEquals(409, api.handle("POST", "/v1/click", "{}", "Bearer tok").status)
    }

    @Test fun apiCalibrationRoundTrip() {
        val c = controller(Rec())
        var saved: Calibration? = null
        val api = Api(c, "t", { true }) { saved = it }
        val body = """{"screenWidth":430,"screenHeight":932,"samples":[{"step":32,"reports":10,"pointsMoved":256}]}"""
        val res = api.handle("POST", "/v1/calibration", body, "Bearer t")
        assertEquals(200, res.status)
        assertEquals(430, c.calibration.screen.width)
        assertEquals(0.8, c.calibration.gains.pointsPerCount(32), 1e-9)
        val back = Api.calibrationFromJson(Api.calibrationJson(saved!!).toString())
        assertEquals(saved!!.gains.entries, back.gains.entries)
        assertEquals(JSONObject(Api.calibrationJson(back).toString()).getInt("screenHeight"), 932)
    }

    @Test fun apiPointerOverride() {
        val c = controller(Rec())
        Api(c, "t", { true }).handle("POST", "/v1/pointer", """{"x":50,"y":60}""", "Bearer t")
        assertTrue(c.pointer.known); assertEquals(50.0, c.pointer.x, 1e-9)
    }
}
