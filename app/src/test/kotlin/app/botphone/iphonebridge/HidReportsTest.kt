package app.botphone.iphonebridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class HidReportsTest {
    @Test fun keyboardReport() {
        assertArrayEquals(byteArrayOf(2, 0, 4, 0, 0, 0, 0, 0), HidReports.keyboard(HidReports.MOD_LSHIFT, 0x04))
        assertArrayEquals(ByteArray(8), HidReports.keyboardRelease())
        assertThrows(IllegalArgumentException::class.java) { HidReports.keyboard(0, 1, 2, 3, 4, 5, 6, 7) }
    }

    @Test fun mouseReportClampsAndEncodesNegatives() {
        assertArrayEquals(byteArrayOf(1, 10, -5, 0), HidReports.mouse(1, 10, -5))
        assertArrayEquals(byteArrayOf(0, 127, -127, 3), HidReports.mouse(0, 500, -500, 3))
        assertEquals(0x80.toByte(), HidReports.mouse(0, -1, 0)[1] and 0x80.toByte())
    }

    private infix fun Byte.and(o: Byte): Byte = (toInt() and o.toInt()).toByte()

    @Test fun absoluteReportLittleEndianAndClamped() {
        assertArrayEquals(byteArrayOf(1, 0x34, 0x12, 0xFF.toByte(), 0x7F), HidReports.absolute(1, 0x1234, 99999))
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 0), HidReports.absolute(0, -5, -5))
    }

    @Test fun consumerHome() {
        assertArrayEquals(byteArrayOf(0x23, 0x02), HidReports.consumer(HidReports.CONSUMER_HOME))
    }

    @Test fun splitMovePreservesSumAndLimits() {
        for ((dx, dy) in listOf(300 to -45, -1000 to 1000, 0 to 0, 5 to 0, 127 to 128, -255 to 3)) {
            val parts = HidReports.splitMove(dx, dy)
            assertEquals(dx, parts.sumOf { it.first })
            assertEquals(dy, parts.sumOf { it.second })
            assertTrue(parts.all { it.first in -127..127 && it.second in -127..127 })
        }
        assertTrue(HidReports.splitMove(0, 0).isEmpty())
    }

    @Test fun asciiKeys() {
        assertEquals(0x04 to false, HidReports.asciiKey('a'))
        assertEquals(0x04 to true, HidReports.asciiKey('A'))
        assertEquals(0x27 to false, HidReports.asciiKey('0'))
        assertEquals(0x1E to false, HidReports.asciiKey('1'))
        assertEquals(0x1E to true, HidReports.asciiKey('!'))
        assertEquals(0x27 to true, HidReports.asciiKey(')'))
        assertEquals(0x2D to true, HidReports.asciiKey('_'))
        assertEquals(0x38 to true, HidReports.asciiKey('?'))
        assertEquals(0x28 to false, HidReports.asciiKey('\n'))
        assertNull(HidReports.asciiKey('é'))
        for (c in 32..126) assertTrue("char $c", HidReports.asciiKey(c.toChar()) != null)
    }

    @Test fun descriptorStructure() {
        val d = HidReports.descriptor(false)
        val withAbs = HidReports.descriptor(true)
        assertTrue(withAbs.size > d.size)
        // Report IDs 1, 2, 4 present without the flag; 3 only with it. Pattern: 0x85 <id>.
        fun ids(b: ByteArray) = (0 until b.size - 1).filter { b[it] == 0x85.toByte() }.map { b[it + 1].toInt() }
        assertEquals(listOf(1, 2, 4), ids(d))
        assertEquals(listOf(1, 2, 3, 4), ids(withAbs))
        // Collections balance: every Application/Physical collection (A1) is closed (C0).
        fun balanced(b: ByteArray): Boolean {
            var open = 0; var i = 0
            while (i < b.size) {
                val prefix = b[i].toInt() and 0xFF
                val size = when (prefix and 3) { 3 -> 4; else -> prefix and 3 }
                if (prefix == 0xA1) open++
                if (prefix == 0xC0) open--
                i += 1 + size
            }
            return open == 0
        }
        assertTrue(balanced(d)); assertTrue(balanced(withAbs))
    }

    @Test fun descriptorReportSizesMatchConstants() {
        // Mouse: 3 button bits + 5 pad + 3 x 8 bits = 4 bytes.
        assertEquals(4, HidReports.MOUSE_LEN)
        assertEquals(4, HidReports.mouse(0, 0, 0).size)
        assertEquals(HidReports.ABSOLUTE_LEN, HidReports.absolute(0, 0, 0).size)
        assertEquals(HidReports.CONSUMER_LEN, HidReports.consumer(1).size)
    }
}
