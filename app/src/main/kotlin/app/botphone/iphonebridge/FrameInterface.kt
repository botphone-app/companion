package app.botphone.iphonebridge

/**
 * Seam for the later video path. The separate iOS broadcast app (or any frame source) produces frames; a PointerObserver
 * finds the AssistiveTouch pointer in them. Nothing implements these yet; the control API accepts an externally observed pointer
 * position via POST /v1/pointer, which is the minimum needed to close the loop from outside.
 */
data class Frame(
    val timestampMs: Long,
    val widthPx: Int,
    val heightPx: Int,
    val format: String,
    val data: ByteArray,
)

fun interface FrameSink {
    fun onFrame(frame: Frame)
}

/** Returns the pointer position in iPhone points from the latest frame, or null if not found. */
fun interface PointerObserver {
    fun observe(): Pair<Double, Double>?
}
