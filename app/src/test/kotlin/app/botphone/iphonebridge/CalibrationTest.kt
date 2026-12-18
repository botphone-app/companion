package app.botphone.iphonebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CalibrationTest {
    private val gains = GainTable(mapOf(4 to 1.5, 32 to 1.0, 127 to 0.5))

    @Test fun interpolatesAndClamps() {
        assertEquals(1.5, gains.pointsPerCount(1), 1e-9)
        assertEquals(1.25, gains.pointsPerCount(18), 1e-9)
        assertEquals(0.5, gains.pointsPerCount(127), 1e-9)
        assertEquals(32.0, gains.pointsPerReport(32), 1e-9)
    }

    @Test fun fitLeastSquaresThroughOrigin() {
        val t = GainTable.fit(listOf(GainSample(32, 10, 256.0), GainSample(32, 20, 520.0)))
        // counts 320 -> 256 (0.8), 640 -> 520 (0.8125): k = (320*256 + 640*520) / (320^2 + 640^2)
        val k = (320.0 * 256 + 640.0 * 520) / (320.0 * 320 + 640.0 * 640)
        assertEquals(k, t.pointsPerCount(32), 1e-9)
        assertEquals(1.0, t.pointsPerCount(127), 1e-9)
    }

    @Test fun fitIgnoresBadSamples() {
        val t = GainTable.fit(listOf(GainSample(32, 0, 10.0), GainSample(32, 5, 0.0)))
        assertEquals(1.0, t.pointsPerCount(32), 1e-9)
    }

    @Test fun planLandsNearTarget() {
        val cal = Calibration(GainTable(mapOf(4 to 1.2, 32 to 0.9, 127 to 0.6)), ScreenSize(390, 844))
        for ((dx, dy) in listOf(200.0 to 400.0, -150.0 to 37.0, 3.0 to -5.0)) {
            val p = cal.plan(dx, dy)
            val fine = cal.gains.pointsPerReport(cal.fineStep)
            assertTrue("x ${p.expectedDx} vs $dx", abs(p.expectedDx - dx) <= fine / 2 + 1e-9)
            assertTrue("y ${p.expectedDy} vs $dy", abs(p.expectedDy - dy) <= fine / 2 + 1e-9)
            assertTrue(p.reports.all { abs(it.first) <= 127 && abs(it.second) <= 127 })
        }
    }

    @Test fun planUsesEqualSizedCoarseSteps() {
        val p = Calibration().plan(300.0, 0.0)
        val coarse = p.reports.filter { it.first != 0 }.map { abs(it.first) }.toSet()
        assertTrue(coarse.all { it == 32 || it == 4 })
        assertEquals(setOf<Int>(), p.reports.filter { it.second != 0 }.toSet().map { it.second }.toSet())
    }

    @Test fun planZeroIsEmpty() = assertTrue(Calibration().plan(0.0, 0.0).reports.isEmpty())

    @Test fun openLoopStopsShort() {
        val cal = Calibration()
        assertTrue(cal.planOpenLoop(100.0, 0.0).expectedDx < 100.0)
        assertEquals(80.0, cal.planOpenLoop(100.0, 0.0).expectedDx, cal.gains.pointsPerReport(cal.fineStep))
    }

    @Test fun parkOvershootsTheScreen() {
        val cal = Calibration(GainTable(mapOf(127 to 0.5)), ScreenSize(430, 932))
        val n = cal.parkReports()
        assertTrue(n * cal.gains.pointsPerReport(127) >= 932 * 1.5 - 1e-9)
        assertEquals(n, cal.parkPlan().size)
        assertTrue(cal.parkPlan().all { it == -127 to -127 })
        assertTrue(Calibration().parkReports() >= 8)
    }

    @Test fun pointerStateClampsAndTracks() {
        val p = PointerState(ScreenSize(100, 200))
        p.advance(5.0, 5.0)
        assertFalse(p.known)
        p.park()
        p.advance(30.0, 50.0)
        assertEquals(30.0, p.x, 1e-9); assertEquals(50.0, p.y, 1e-9)
        p.advance(500.0, -500.0)
        assertEquals(99.0, p.x, 1e-9); assertEquals(0.0, p.y, 1e-9)
    }

    @Test fun closedLoopHelpers() {
        val e = ClosedLoop.error(100.0, 200.0, 110.0, 195.0)
        assertEquals(10.0, e.dx, 1e-9); assertEquals(-5.0, e.dy, 1e-9)
        assertTrue(e.within(10.0)); assertFalse(e.within(6.0))
        val (x, y) = ClosedLoop.framePxToPoints(150.0, 300.0, FrameRect(50.0, 100.0, 200.0, 400.0), ScreenSize(390, 844))
        assertEquals(195.0, x, 1e-9); assertEquals(422.0, y, 1e-9)
    }
}
