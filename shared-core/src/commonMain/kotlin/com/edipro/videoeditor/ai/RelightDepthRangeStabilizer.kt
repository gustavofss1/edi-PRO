package com.edipro.videoeditor.ai

import kotlin.math.exp
import kotlin.math.max

/**
 * Normalizes the raw depth maps of a video with a range (low / high percentile) that is smoothed over time, so the
 * relief does not "breathe" when the model rescales its output from one frame to the next.
 *
 * Each frame's robust range is averaged with a Gaussian window of `radiusFrames` frames on each side (a centred
 * window, no lag). Only `radiusFrames + 1` raw grids are kept in memory: a frame is emitted as soon as the frames it
 * needs have been pushed, and [finish] flushes the tail.
 *
 * Frames must be pushed in order, one per analysed frame. When a frame cannot be read, push the previous raw grid
 * again ([pushRepeat]) so indices stay aligned with time. Not thread-safe.
 */
class RelightDepthRangeStabilizer(radiusFrames: Int) {

    /** One normalized depth frame ready to be stored. */
    class Frame(val index: Int, val width: Int, val height: Int, val depth01: FloatArray)

    private class Pending(val index: Int, val width: Int, val height: Int, val raw: FloatArray)

    private val radius = radiusFrames.coerceIn(0, 240)
    private val sigma = max(0.5f, radius / 2f)
    private val los = ArrayList<Float>()
    private val his = ArrayList<Float>()
    private val pending = ArrayDeque<Pending>()
    private var lastRaw: Pending? = null

    /** Number of frames pushed so far. */
    val pushedCount: Int get() = los.size

    /** Whether at least one frame has been pushed (so [pushRepeat] has something to repeat). */
    val hasFrame: Boolean get() = lastRaw != null

    /**
     * Adds the next raw model output (`width * height`, any scale) and returns the frames that became ready, in
     * index order.
     */
    fun push(raw: FloatArray, width: Int, height: Int): List<Frame> {
        require(width > 0 && height > 0 && raw.size >= width * height) { "Invalid raw depth frame" }
        val range = Relight3DRenderer.robustDepthRange(raw, width, height)
        val index = los.size
        los.add(range.lo)
        his.add(range.hi)
        val p = Pending(index, width, height, raw)
        pending.addLast(p)
        lastRaw = p
        return drain(final = false)
    }

    /** Repeats the previous raw frame (read failure). Returns the frames that became ready. */
    fun pushRepeat(): List<Frame> {
        val last = lastRaw ?: throw IllegalStateException("No frame to repeat")
        return push(last.raw, last.width, last.height)
    }

    /** Flushes every frame still waiting for future context. */
    fun finish(): List<Frame> = drain(final = true)

    private fun drain(final: Boolean): List<Frame> {
        if (pending.isEmpty()) return emptyList()
        val out = ArrayList<Frame>(2)
        val count = los.size
        while (pending.isNotEmpty()) {
            val head = pending.first()
            if (!final && head.index + radius >= count) break
            pending.removeFirst()
            val range = smoothedRange(head.index, count)
            val normalized = Relight3DRenderer.normalizeDepth(head.raw, head.width, head.height, range)
            out.add(Frame(head.index, head.width, head.height, Relight3DRenderer.denoiseDepth(normalized, head.width, head.height)))
        }
        return out
    }

    private fun smoothedRange(index: Int, count: Int): Relight3DRenderer.DepthRange {
        var wSum = 0.0
        var loSum = 0.0
        var hiSum = 0.0
        val from = max(0, index - radius)
        val to = minOf(count - 1, index + radius)
        val inv2s2 = 1.0 / (2.0 * sigma * sigma)
        for (j in from..to) {
            val d = (j - index).toDouble()
            val w = exp(-d * d * inv2s2)
            wSum += w
            loSum += w * los[j]
            hiSum += w * his[j]
        }
        if (wSum <= 0.0) return Relight3DRenderer.DepthRange(los[index], his[index])
        val lo = (loSum / wSum).toFloat()
        val hi = (hiSum / wSum).toFloat()
        return Relight3DRenderer.DepthRange(lo, max(lo, hi))
    }
}
