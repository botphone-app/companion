package app.botphone.iphonebridge

import org.json.JSONObject
import kotlin.math.abs

/**
 * The operations the control plane relays to a Companion in "Drive my iPhone" mode, and nothing else: it sends them as Bluetooth
 * mouse and keyboard through [Controller]. A tap or swipe arrives in pixels of the iPhone screen picture (fw x fh) the bot looked
 * at; [FrameMap] turns that into iPhone points, which the controller turns into pointer moves. The control plane has already
 * refused to relay while the picture is withheld (lock, passcode, password), so nothing here decides what is secret.
 */
class BridgeOps(private val controller: Controller, private val clock: () -> Long = System::currentTimeMillis,
                private val connected: () -> Boolean) : OpRunner {
    /**
     * Each relayed op says when it stops being worth doing (`deadline_ms`, wall-clock milliseconds, set by the control plane a little
     * under its own timeout). Past it the control plane has given up on the op and already told the iPhone's screen reader about
     * later inputs, so carrying it out now would land after them: it is dropped ("expired"), here and again after waiting for the
     * pointer. An op without a usable deadline is dropped too.
     */
    private fun checkDeadline(args: JSONObject) {
        val d = args.optLong("deadline_ms", -1)
        if (d <= 0 || clock() > d) throw OpError("expired", "the control plane's deadline for this input has passed; it was not sent")
    }

    override fun handle(op: String, args: JSONObject): JSONObject {
        if (op !in OPS) throw OpError("unsupported", "this phone only relays input to an iPhone")
        checkDeadline(args)
        if (!connected()) throw OpError("no_host", "no iPhone is connected over Bluetooth HID")
        try {
            synchronized(controller) {
                checkDeadline(args)
                when (op) {
                    "hid_tap" -> {
                        val (x, y) = point(args, "x", "y")
                        repeat(args.optInt("count", 1).coerceIn(1, 2)) { controller.tapAt(x, y) }
                    }
                    "hid_swipe" -> {
                        val (x1, y1) = point(args, "x1", "y1")
                        val (x2, y2) = point(args, "x2", "y2")
                        controller.swipe(x1, y1, x2, y2, args.optLong("ms", 300).coerceIn(100, 5000))
                    }
                    "hid_type" -> {
                        val text = args.optString("text", "")
                        if (text.length > MAX_TEXT) throw OpError("bad_request", "text is at most $MAX_TEXT characters")
                        return JSONObject().put("skipped", controller.type(text))
                    }
                    "hid_home" -> controller.home()
                    "hid_scroll" -> controller.scroll(args.optInt("clicks", 0).coerceIn(-MAX_SCROLL, MAX_SCROLL))
                }
            }
        } catch (e: NotConnectedException) {
            throw OpError("no_host", "no iPhone is connected over Bluetooth HID")
        }
        return JSONObject()
    }

    private fun point(a: JSONObject, kx: String, ky: String): Pair<Double, Double> {
        if (!a.has(kx) || !a.has(ky)) throw OpError("bad_request", "$kx and $ky are needed")
        val s = controller.calibration.screen
        return FrameMap.toPoints(a.optDouble(kx), a.optDouble(ky), a.optInt("fw", 0), a.optInt("fh", 0), s.width, s.height)
            ?: throw OpError("screen_mismatch", "the picture does not fit the iPhone screen size set in the Companion (${s.width} x ${s.height} points)")
    }

    companion object {
        val CAPS = listOf("hid_tap", "hid_swipe", "hid_type", "hid_home", "hid_scroll")
        private val OPS = CAPS.toSet()
        const val MAX_TEXT = 500
        const val MAX_SCROLL = 20
    }
}

/** Screen picture pixels to iPhone points. Null when the numbers cannot be right (bad sizes, outside the picture, other aspect: rotated or a different phone). */
object FrameMap {
    private const val ASPECT_TOLERANCE = 0.03

    fun toPoints(x: Double, y: Double, fw: Int, fh: Int, sw: Int, sh: Int): Pair<Double, Double>? {
        if (fw !in 1..4096 || fh !in 1..4096 || sw <= 0 || sh <= 0 || x.isNaN() || y.isNaN()) return null
        if (x < 0 || y < 0 || x > fw || y > fh) return null
        val frameAspect = fw.toDouble() / fh
        val screenAspect = sw.toDouble() / sh
        if (abs(frameAspect - screenAspect) / screenAspect > ASPECT_TOLERANCE) return null
        return Pair(x * sw / fw, y * sh / fh)
    }
}
