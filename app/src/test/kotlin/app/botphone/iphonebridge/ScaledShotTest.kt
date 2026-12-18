package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `screenshot` op with max_px (Companion 0.3.12, versionCode 19): the phone scales and encodes the picture itself. */
class ScaledShotTest {
    private class Shots(var maxPx: Int = 0, var format: String = "", var quality: Int = 0) : PhoneActions by FakeActions() {
        override fun screenshotScaled(maxPx: Int, format: String, quality: Int): ScaledShot {
            this.maxPx = maxPx; this.format = format; this.quality = quality
            val (iw, ih) = ShotSize.fit(1080, 2400, maxPx)
            return ScaledShot("SlBH", if (format == "webp") "image/webp" else "image/jpeg", 1080, 2400, iw, ih)
        }
    }

    private fun send(a: PhoneActions, args: String) =
        JSONObject(LinkSession(OpHandler(a, SafetyPolicy())).reply("""{"id":1,"op":"screenshot","args":$args}""")!!)

    @Test fun fitKeepsTheAspectAndNeverEnlarges() {
        assertEquals(346 to 768, ShotSize.fit(1080, 2400, 768))
        assertEquals(768 to 346, ShotSize.fit(2400, 1080, 768))
        assertEquals(540 to 1200, ShotSize.fit(1080, 2400, 1200))
        assertEquals(480 to 640, ShotSize.fit(480, 640, 768))
        assertEquals(1080 to 2400, ShotSize.fit(1080, 2400, 5000))
    }

    @Test fun maxPxAnswersTheScaledPictureAndTheSizesToMapBack() {
        val s = Shots()
        val r = send(s, """{"max_px":768}""")
        assertTrue(r.getBoolean("ok"))
        val res = r.getJSONObject("result")
        assertEquals("SlBH", res.getString("img_b64")); assertEquals("image/jpeg", res.getString("mime"))
        assertEquals(1080, res.getInt("width")); assertEquals(2400, res.getInt("height"))
        assertEquals(346, res.getInt("image_width")); assertEquals(768, res.getInt("image_height"))
        assertFalse(res.has("png_b64"))
        assertEquals("jpeg", s.format); assertEquals(72, s.quality); assertEquals(768, s.maxPx)
    }

    @Test fun webpAndQualityAreHonouredAndClamped() {
        val s = Shots()
        assertEquals("image/webp", send(s, """{"max_px":500,"format":"webp","quality":999}""").getJSONObject("result").getString("mime"))
        assertEquals(95, s.quality)
    }

    @Test fun withoutMaxPxTheOldPngAnswerIsUnchanged() {
        val r = send(FakeActions(), "{}").getJSONObject("result")
        assertEquals("UE5H", r.getString("png_b64")); assertFalse(r.has("img_b64"))
    }

    @Test fun badValuesAreRefused() {
        for (a in listOf("""{"max_px":10}""", """{"max_px":9999}""", """{"max_px":768,"format":"gif"}""")) {
            val r = send(Shots(), a)
            assertFalse(a, r.getBoolean("ok")); assertEquals("bad_request", r.getJSONObject("error").getString("code"))
        }
    }

    @Test fun anOlderImplementationAnswersUnsupported() {
        val r = send(FakeActions(), """{"max_px":768}""")
        assertFalse(r.getBoolean("ok")); assertEquals("unsupported", r.getJSONObject("error").getString("code"))
    }

    @Test fun theHelloAdvertisesScreenshotScaledAndVersionCode19() {
        val h = JSONObject(LinkSession.hello("14", 1080, 2400))
        val caps = (0 until h.getJSONArray("caps").length()).map { h.getJSONArray("caps").getString(it) }
        assertTrue("screenshot_scaled" in caps); assertTrue(h.getInt("vc") >= 19)
    }
}
