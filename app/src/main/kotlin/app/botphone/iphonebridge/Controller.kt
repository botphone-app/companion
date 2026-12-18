package app.botphone.iphonebridge

import kotlin.math.max

fun interface ReportSink {
    /** Sends one HID report (data excludes the report id). Returns false when no host is connected or the send failed. */
    fun send(reportId: Int, data: ByteArray): Boolean
}

fun interface Sleeper {
    fun sleep(ms: Long)
}

class NotConnectedException : RuntimeException("no iPhone connected over Bluetooth HID")

/** High-level input actions on top of a ReportSink. All methods block and are not thread-safe; call from one thread. */
class Controller(
    private val sink: ReportSink,
    private val sleeper: Sleeper = Sleeper { Thread.sleep(it) },
    calibration: Calibration = Calibration(),
    /** Use the experimental absolute-pointer report for positioning instead of relative moves. */
    var absoluteMode: Boolean = false,
) {
    @Volatile var calibration: Calibration = calibration
        private set
    val pointer = PointerState(calibration.screen)
    private var buttons = 0

    fun setCalibration(c: Calibration) {
        calibration = c
        pointer.setScreen(c.screen)
    }

    private fun emit(id: Int, data: ByteArray) {
        if (!sink.send(id, data)) throw NotConnectedException()
    }

    private fun mouse(dx: Int, dy: Int, wheel: Int = 0) = emit(HidReports.ID_MOUSE, HidReports.mouse(buttons, dx, dy, wheel))

    /** Moves the pointer to the top-left corner, where it clamps, so its position is known without vision. */
    fun park() {
        buttons = 0
        if (absoluteMode) {
            emit(HidReports.ID_ABSOLUTE, HidReports.absolute(0, 0, 0))
        } else {
            for ((dx, dy) in calibration.parkPlan()) {
                mouse(dx, dy)
                sleeper.sleep(calibration.spacingMs)
            }
        }
        pointer.park()
    }

    /** Raw relative counts, no model. Splits into +-127 reports. */
    fun moveCounts(dx: Int, dy: Int) {
        for ((sx, sy) in HidReports.splitMove(dx, dy)) {
            mouse(sx, sy)
            sleeper.sleep(calibration.spacingMs)
        }
    }

    /** Move by points using the calibrated gain table, tracking the dead-reckoned position. */
    fun moveBy(dxPts: Double, dyPts: Double) {
        if (absoluteMode) {
            moveToAbsolute(pointer.x + dxPts, pointer.y + dyPts)
            return
        }
        val plan = calibration.plan(dxPts, dyPts)
        for ((dx, dy) in plan.reports) {
            mouse(dx, dy)
            sleeper.sleep(calibration.spacingMs)
        }
        pointer.advance(plan.expectedDx, plan.expectedDy)
    }

    /** Move to an absolute point on the screen. Parks first if the position is unknown. */
    fun moveTo(xPts: Double, yPts: Double) {
        if (absoluteMode) { moveToAbsolute(xPts, yPts); return }
        if (!pointer.known) park()
        moveBy(xPts - pointer.x, yPts - pointer.y)
    }

    private fun moveToAbsolute(xPts: Double, yPts: Double) {
        val s = calibration.screen
        val ax = (xPts / s.width * HidReports.ABS_MAX).toInt()
        val ay = (yPts / s.height * HidReports.ABS_MAX).toInt()
        emit(HidReports.ID_ABSOLUTE, HidReports.absolute(buttons, ax, ay))
        pointer.set(xPts, yPts)
        sleeper.sleep(calibration.spacingMs)
    }

    private fun buttonReport() {
        if (absoluteMode) {
            val s = calibration.screen
            emit(
                HidReports.ID_ABSOLUTE,
                HidReports.absolute(buttons, (pointer.x / s.width * HidReports.ABS_MAX).toInt(), (pointer.y / s.height * HidReports.ABS_MAX).toInt()),
            )
        } else {
            mouse(0, 0)
        }
    }

    fun click(button: Int = HidReports.BTN_LEFT, holdMs: Long = 50) {
        buttons = button
        buttonReport()
        sleeper.sleep(holdMs)
        buttons = 0
        buttonReport()
        sleeper.sleep(calibration.spacingMs)
    }

    fun tapAt(xPts: Double, yPts: Double) {
        moveTo(xPts, yPts)
        click()
    }

    fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Long = 300) {
        moveTo(x1, y1)
        buttons = HidReports.BTN_LEFT
        buttonReport()
        sleeper.sleep(60)
        val slices = max(1L, durationMs / max(1L, calibration.spacingMs * 2)).toInt()
        for (i in 1..slices) {
            val tx = x1 + (x2 - x1) * i / slices
            val ty = y1 + (y2 - y1) * i / slices
            moveBy(tx - pointer.x, ty - pointer.y)
            sleeper.sleep(calibration.spacingMs)
        }
        sleeper.sleep(60)
        buttons = 0
        buttonReport()
    }

    /** Mouse wheel; positive scrolls content up (finger-down direction is OS dependent, check on device). */
    fun scroll(clicks: Int) {
        var left = clicks
        while (left != 0) {
            val s = left.coerceIn(-HidReports.MAX_STEP, HidReports.MAX_STEP)
            mouse(0, 0, s)
            left -= s
            sleeper.sleep(calibration.spacingMs)
        }
    }

    /** Types printable ASCII. Returns the characters skipped because they have no keycode. */
    fun type(text: String, keyDelayMs: Long = 20): String {
        val skipped = StringBuilder()
        for (c in text) {
            val key = HidReports.asciiKey(c)
            if (key == null) { skipped.append(c); continue }
            val mods = if (key.second) HidReports.MOD_LSHIFT else 0
            emit(HidReports.ID_KEYBOARD, HidReports.keyboard(mods, key.first))
            sleeper.sleep(keyDelayMs)
            emit(HidReports.ID_KEYBOARD, HidReports.keyboardRelease())
            sleeper.sleep(keyDelayMs)
        }
        return skipped.toString()
    }

    fun keyCombo(modifiers: Int, key: Int, holdMs: Long = 60) {
        emit(HidReports.ID_KEYBOARD, HidReports.keyboard(modifiers, key))
        sleeper.sleep(holdMs)
        emit(HidReports.ID_KEYBOARD, HidReports.keyboardRelease())
        sleeper.sleep(holdMs)
    }

    /** method "consumer" sends the AC Home usage; "cmdh" sends Cmd+H. Home over Bluetooth varies by iOS version. */
    fun home(method: String = "consumer") {
        when (method) {
            "consumer" -> {
                emit(HidReports.ID_CONSUMER, HidReports.consumer(HidReports.CONSUMER_HOME))
                sleeper.sleep(60)
                emit(HidReports.ID_CONSUMER, HidReports.consumer(0))
            }
            "cmdh" -> keyCombo(HidReports.MOD_LGUI, 0x0B)
            else -> throw IllegalArgumentException("unknown home method: $method")
        }
    }
}
