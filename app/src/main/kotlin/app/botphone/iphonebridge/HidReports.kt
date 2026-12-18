package app.botphone.iphonebridge

import kotlin.math.abs

/**
 * HID report descriptor and report encoders. Pure Kotlin so it is unit-testable on the JVM.
 *
 * Own implementation written for this prototype against the USB HID usage tables; no third-party code is copied.
 * Report data passed to BluetoothHidDevice.sendReport() excludes the report-ID byte.
 */
object HidReports {
    const val ID_KEYBOARD = 1
    const val ID_MOUSE = 2
    const val ID_ABSOLUTE = 3
    const val ID_CONSUMER = 4

    const val KEYBOARD_LEN = 8
    const val MOUSE_LEN = 4
    const val ABSOLUTE_LEN = 5
    const val CONSUMER_LEN = 2

    const val ABS_MAX = 32767
    const val MAX_STEP = 127

    const val BTN_LEFT = 1
    const val BTN_RIGHT = 2
    const val BTN_MIDDLE = 4

    const val MOD_LCTRL = 0x01
    const val MOD_LSHIFT = 0x02
    const val MOD_LALT = 0x04
    const val MOD_LGUI = 0x08

    /** Consumer usage "AC Home". Whether iOS honours it over Bluetooth varies by version; see README. */
    const val CONSUMER_HOME = 0x0223

    private val KEYBOARD = intArrayOf(
        0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, ID_KEYBOARD,
        0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
        0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x95, 0x05, 0x75, 0x01, 0x91, 0x02,
        0x95, 0x01, 0x75, 0x03, 0x91, 0x01,
        0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x15, 0x00, 0x25, 0x65, 0x95, 0x06, 0x75, 0x08, 0x81, 0x00,
        0xC0,
    )

    private val MOUSE = intArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, ID_MOUSE, 0x09, 0x01, 0xA1, 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
        0xC0, 0xC0,
    )

    // Experimental: absolute X/Y 0..32767 on a second mouse-usage collection. Behind a flag; iOS support unverified.
    private val ABSOLUTE = intArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, ID_ABSOLUTE, 0x09, 0x01, 0xA1, 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x26, 0xFF, 0x7F, 0x75, 0x10, 0x95, 0x02, 0x81, 0x02,
        0xC0, 0xC0,
    )

    private val CONSUMER = intArrayOf(
        0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, ID_CONSUMER,
        0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00,
        0xC0,
    )

    fun descriptor(absolute: Boolean): ByteArray {
        val all = KEYBOARD + MOUSE + (if (absolute) ABSOLUTE else IntArray(0)) + CONSUMER
        return ByteArray(all.size) { all[it].toByte() }
    }

    fun keyboard(modifiers: Int, vararg keys: Int): ByteArray {
        require(keys.size <= 6) { "at most 6 simultaneous keys" }
        val out = ByteArray(KEYBOARD_LEN)
        out[0] = modifiers.toByte()
        keys.forEachIndexed { i, k -> out[2 + i] = k.toByte() }
        return out
    }

    fun keyboardRelease(): ByteArray = ByteArray(KEYBOARD_LEN)

    /** dx, dy, wheel are clamped to the signed-byte range the descriptor declares (-127..127). */
    fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int = 0): ByteArray =
        byteArrayOf((buttons and 7).toByte(), clampStep(dx).toByte(), clampStep(dy).toByte(), clampStep(wheel).toByte())

    fun absolute(buttons: Int, x: Int, y: Int): ByteArray {
        val cx = x.coerceIn(0, ABS_MAX)
        val cy = y.coerceIn(0, ABS_MAX)
        return byteArrayOf(
            (buttons and 7).toByte(),
            (cx and 0xFF).toByte(), ((cx shr 8) and 0x7F).toByte(),
            (cy and 0xFF).toByte(), ((cy shr 8) and 0x7F).toByte(),
        )
    }

    fun consumer(usage: Int): ByteArray = byteArrayOf((usage and 0xFF).toByte(), ((usage shr 8) and 0xFF).toByte())

    fun clampStep(v: Int): Int = v.coerceIn(-MAX_STEP, MAX_STEP)

    /** Splits a large move into per-report chunks within +-127, preserving the sum. */
    fun splitMove(dx: Int, dy: Int): List<Pair<Int, Int>> {
        val n = maxOf(ceilDiv(abs(dx), MAX_STEP), ceilDiv(abs(dy), MAX_STEP))
        if (n == 0) return emptyList()
        val out = ArrayList<Pair<Int, Int>>(n)
        var rx = dx
        var ry = dy
        for (i in 0 until n) {
            val left = n - i
            val sx = rx / left
            val sy = ry / left
            out.add(sx to sy)
            rx -= sx
            ry -= sy
        }
        return out
    }

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b

    /** Keycode plus whether shift is needed, for printable ASCII. Null for anything else (typing is ASCII-only). */
    fun asciiKey(c: Char): Pair<Int, Boolean>? {
        return when (c) {
            in 'a'..'z' -> (0x04 + (c - 'a')) to false
            in 'A'..'Z' -> (0x04 + (c - 'A')) to true
            in '1'..'9' -> (0x1E + (c - '1')) to false
            '0' -> 0x27 to false
            '\n' -> 0x28 to false
            '\t' -> 0x2B to false
            ' ' -> 0x2C to false
            else -> SYMBOLS[c]
        }
    }

    private val SYMBOLS: Map<Char, Pair<Int, Boolean>> = buildMap {
        "!@#$%^&*()".forEachIndexed { i, ch -> put(ch, (if (i == 9) 0x27 else 0x1E + i) to true) }
        val plain = "-=[]\\;'`,./"
        val plainCodes = intArrayOf(0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38)
        val shifted = "_+{}|:\"~<>?"
        plain.forEachIndexed { i, ch -> put(ch, plainCodes[i] to false) }
        shifted.forEachIndexed { i, ch -> put(ch, plainCodes[i] to true) }
    }
}
