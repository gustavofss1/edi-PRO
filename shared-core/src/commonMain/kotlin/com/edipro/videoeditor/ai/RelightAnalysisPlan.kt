package com.edipro.videoeditor.ai

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How a video clip is sampled for the 3D relight depth analysis, shared by desktop and Android so both cover the
 * whole trimmed clip the same way.
 *
 * Analysed frame `k` is sampled at `trimStart + k / fps` seconds (see [com.edipro.videoeditor.model.RelightData]).
 */
object RelightAnalysisPlan {

    /** Stored `RelightData.frameFps` stays inside 12..30 (projects and the desktop worker clamp it there). */
    const val MIN_FPS = 12
    const val MAX_FPS = 30

    /** Frames the analysis aims for; longer clips get a lower fps (never below [MIN_FPS]) instead of losing the end. */
    const val TARGET_MAX_FRAMES = 900

    /** Half-width of the temporal window that stabilises the depth range ([RelightDepthRangeStabilizer]). */
    const val RANGE_STABILIZE_SECONDS = 0.5f

    /** Analysis fps for a clip of [durationMs]: the selected fps, lowered for long clips towards [targetMaxFrames]. */
    fun fps(selectedFps: Int, durationMs: Long, targetMaxFrames: Int = TARGET_MAX_FRAMES): Int {
        val selected = selectedFps.coerceIn(MIN_FPS, MAX_FPS)
        val dur = durationMs.coerceAtLeast(1L)
        val budgetFps = (max(1, targetMaxFrames).toLong() * 1000L / dur).coerceAtMost(MAX_FPS.toLong()).toInt()
        return min(selected, budgetFps).coerceIn(MIN_FPS, selected)
    }

    /** Frames needed to cover [durationMs] at [fps] (one extra for the last instant), capped at [hardMaxFrames]. */
    fun frameCount(fps: Int, durationMs: Long, hardMaxFrames: Int): Int =
        (ceil(durationMs.coerceAtLeast(1L) * max(1, fps) / 1000.0).toInt() + 1).coerceIn(2, max(2, hardMaxFrames))

    /** Radius (in frames) of the range stabiliser for an analysis at [fps]. */
    fun stabilizerRadius(fps: Int): Int = max(1, (max(1, fps) * RANGE_STABILIZE_SECONDS).roundToInt())
}
