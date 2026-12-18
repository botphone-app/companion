package app.botphone.iphonebridge

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** One measurement: from the parked corner, `reports` reports of `step` counts each moved the pointer `pointsMoved` points. */
data class GainSample(val step: Int, val reports: Int, val pointsMoved: Double) {
    val counts: Double get() = step.toDouble() * reports
}

/**
 * iOS applies pointer acceleration, so points-per-count depends on the report size. The table maps a report step size (counts)
 * to a measured points-per-count factor. Moves use one fixed step size at a fixed rate so the factor stays valid.
 * Approach (corner park, per-gain table, small fixed steps) follows the plan and public write-ups such as
 * ghbhiee/iphone-hil (MIT) and onehumanbeing/esp32-iphone-agent (MIT); the code here is original.
 */
class GainTable(entries: Map<Int, Double>) {
    private val sorted: List<Pair<Int, Double>> = entries.toSortedMap().map { it.key to it.value }

    init {
        require(sorted.isNotEmpty()) { "gain table needs at least one entry" }
        require(sorted.all { it.first in 1..HidReports.MAX_STEP && it.second > 0.0 }) { "bad gain entry" }
    }

    val entries: Map<Int, Double> get() = sorted.toMap()

    /** Points per count for a step size, linearly interpolated, clamped at the ends. */
    fun pointsPerCount(step: Int): Double {
        if (step <= sorted.first().first) return sorted.first().second
        if (step >= sorted.last().first) return sorted.last().second
        for (i in 1 until sorted.size) {
            val (s1, g1) = sorted[i]
            if (step <= s1) {
                val (s0, g0) = sorted[i - 1]
                return g0 + (g1 - g0) * (step - s0).toDouble() / (s1 - s0)
            }
        }
        return sorted.last().second
    }

    fun pointsPerReport(step: Int): Double = step * pointsPerCount(step)

    companion object {
        /** Uncalibrated nominal table: 1 point per count. Real iOS values differ; calibrate before trusting positions. */
        fun nominal() = GainTable(mapOf(4 to 1.0, 12 to 1.0, 32 to 1.0, 64 to 1.0, 127 to 1.0))

        /** Least-squares fit through the origin per step size: k = sum(c*p) / sum(c*c). */
        fun fit(samples: List<GainSample>, base: GainTable = nominal()): GainTable {
            val merged = base.entries.toMutableMap()
            samples.filter { it.counts > 0 && it.pointsMoved > 0 }.groupBy { it.step }.forEach { (step, list) ->
                val num = list.sumOf { it.counts * it.pointsMoved }
                val den = list.sumOf { it.counts * it.counts }
                merged[step] = num / den
            }
            return GainTable(merged)
        }
    }
}

/** A planned open-loop move: report list of (dx, dy) counts and the points the model expects it to travel. */
data class MovePlan(val reports: List<Pair<Int, Int>>, val expectedDx: Double, val expectedDy: Double)

data class ScreenSize(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }
}

class Calibration(
    val gains: GainTable = GainTable.nominal(),
    val screen: ScreenSize = ScreenSize(390, 844),
    /** Step size used for coarse moves. */
    val coarseStep: Int = 32,
    /** Step size used for the final residual. */
    val fineStep: Int = 4,
    /** Spacing between reports in ms; BLE merges reports sent faster than about this. */
    val spacingMs: Long = 15,
) {
    /** Number of full-size reports of negative counts that guarantees the pointer is clamped at the top-left corner. */
    fun parkReports(): Int {
        val perReport = gains.pointsPerReport(HidReports.MAX_STEP)
        val extent = maxOf(screen.width, screen.height).toDouble()
        return maxOf(8, ceil(extent * 1.5 / perReport).toInt())
    }

    fun parkPlan(): List<Pair<Int, Int>> =
        List(parkReports()) { -HidReports.MAX_STEP to -HidReports.MAX_STEP }

    /** Plans a relative move of (dxPts, dyPts) points: coarse equal-size steps per axis, then a fine residual. */
    fun plan(dxPts: Double, dyPts: Double): MovePlan {
        val out = ArrayList<Pair<Int, Int>>()
        var ex = 0.0
        var ey = 0.0
        val (cx, rx) = axis(dxPts)
        val (cy, ry) = axis(dyPts)
        cx.forEach { out.add(it to 0); ex += it * gains.pointsPerCount(abs(it)) }
        cy.forEach { out.add(0 to it); ey += it * gains.pointsPerCount(abs(it)) }
        rx.forEach { out.add(it to 0); ex += it * gains.pointsPerCount(abs(it)) }
        ry.forEach { out.add(0 to it); ey += it * gains.pointsPerCount(abs(it)) }
        return MovePlan(out, ex, ey)
    }

    private fun axis(distPts: Double): Pair<List<Int>, List<Int>> {
        if (distPts == 0.0) return emptyList<Int>() to emptyList()
        val sign = if (distPts < 0) -1 else 1
        val d = abs(distPts)
        val perCoarse = gains.pointsPerReport(coarseStep)
        val n = (d / perCoarse).toInt()
        val coarse = List(n) { sign * coarseStep }
        val residual = d - n * perCoarse
        val perFine = gains.pointsPerReport(fineStep)
        val m = (residual / perFine).roundToInt()
        val fine = List(m) { sign * fineStep }
        return coarse to fine
    }

    /** Open-loop move to about `fraction` of the way, leaving the rest for visual correction. */
    fun planOpenLoop(dxPts: Double, dyPts: Double, fraction: Double = 0.8) = plan(dxPts * fraction, dyPts * fraction)

    fun withScreen(s: ScreenSize) = Calibration(gains, s, coarseStep, fineStep, spacingMs)
    fun withGains(g: GainTable) = Calibration(g, screen, coarseStep, fineStep, spacingMs)
}

/** Dead-reckoned pointer position in iPhone points, clamped to the screen. Unknown until parked or externally observed. */
class PointerState(private var screen: ScreenSize) {
    var x = 0.0
        private set
    var y = 0.0
        private set
    var known = false
        private set

    fun setScreen(s: ScreenSize) { screen = s; if (known) set(x, y) }

    fun park() { x = 0.0; y = 0.0; known = true }
    fun forget() { known = false }

    fun set(nx: Double, ny: Double) {
        x = nx.coerceIn(0.0, (screen.width - 1).toDouble())
        y = ny.coerceIn(0.0, (screen.height - 1).toDouble())
        known = true
    }

    fun advance(dx: Double, dy: Double) { if (known) set(x + dx, y + dy) }
}

/** Closed-loop helper for the later video path: error between observed pointer and target, in points. */
object ClosedLoop {
    data class Error(val dx: Double, val dy: Double) {
        fun within(tolerance: Double) = abs(dx) <= tolerance && abs(dy) <= tolerance
    }

    fun error(observedX: Double, observedY: Double, targetX: Double, targetY: Double) =
        Error(targetX - observedX, targetY - observedY)

    /** Maps a point seen in a video frame (pixels) to iPhone points, given the screen rectangle found in the frame. */
    fun framePxToPoints(px: Double, py: Double, rect: FrameRect, screen: ScreenSize): Pair<Double, Double> =
        ((px - rect.left) / rect.width * screen.width) to ((py - rect.top) / rect.height * screen.height)
}

data class FrameRect(val left: Double, val top: Double, val width: Double, val height: Double)
