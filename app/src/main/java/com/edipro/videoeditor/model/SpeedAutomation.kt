package com.edipro.videoeditor.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Single speed keyframe anchored in source clip time (0..sourceDurationMs).
 * [speed] is playback rate where 0.1f = 10% ultra slow-mo, 1.0f = normal, 4.0f = 4x fast.
 */
data class SpeedKeyframe(
    val sourceTimeMs: Long,
    val speed: Float
)

enum class SpeedScope(val label: String) {
    PROJECT("Geral"),
    OBJECT("Clipe")
}

/**
 * Keyframe-capable speed automation (constant speed OR smooth linear speed ramps).
 * Provides exact numerical time-warping between source media timestamps and output timeline timestamps.
 */
data class SpeedAutomation(
    val baseSpeed: Float = 1.0f,
    val keyframes: List<SpeedKeyframe> = emptyList()
) {
    fun isIdentity(): Boolean = keyframes.isEmpty() && abs(baseSpeed - 1.0f) < 0.005f

    fun hasSlowMotion(): Boolean {
        return if (keyframes.isEmpty()) {
            baseSpeed < 0.99f
        } else {
            keyframes.any { it.speed < 0.99f }
        }
    }

    /**
     * Evaluates speed multiplier at a given [sourceTimeMs] within the clip's untimed source range.
     */
    fun evaluateSpeedAtSource(sourceTimeMs: Long): Float {
        if (keyframes.isEmpty()) return baseSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
        if (keyframes.size == 1) return keyframes.first().speed.coerceIn(MIN_SPEED, MAX_SPEED)

        val sorted = keyframes
        if (sourceTimeMs <= sorted.first().sourceTimeMs) {
            return sorted.first().speed.coerceIn(MIN_SPEED, MAX_SPEED)
        }
        if (sourceTimeMs >= sorted.last().sourceTimeMs) {
            return sorted.last().speed.coerceIn(MIN_SPEED, MAX_SPEED)
        }

        var low = 0
        var high = sorted.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val mt = sorted[mid].sourceTimeMs
            when {
                mt == sourceTimeMs -> return sorted[mid].speed.coerceIn(MIN_SPEED, MAX_SPEED)
                mt < sourceTimeMs -> low = mid + 1
                else -> high = mid - 1
            }
        }
        val left = sorted[high]
        val right = sorted[low]
        val span = (right.sourceTimeMs - left.sourceTimeMs).coerceAtLeast(1L)
        val frac = ((sourceTimeMs - left.sourceTimeMs).toDouble() / span.toDouble()).toFloat().coerceIn(0f, 1f)
        return (left.speed + (right.speed - left.speed) * frac).coerceIn(MIN_SPEED, MAX_SPEED)
    }

    /**
     * Integrates dt_out = dt_src / speed(t_src) over [0..sourceDurationMs] to compute the clip's
     * exact output duration on the timeline.
     */
    fun computeOutputDurationMs(sourceDurationMs: Long, multiplier: Float = 1.0f): Long {
        val safeSrc = sourceDurationMs.coerceAtLeast(100L)
        val mult = multiplier.coerceIn(MIN_SPEED, MAX_SPEED)
        if (keyframes.isEmpty()) {
            val s = (baseSpeed * mult).coerceIn(MIN_SPEED, MAX_SPEED)
            return (safeSrc.toDouble() / s.toDouble()).roundToLong().coerceAtLeast(200L)
        }
        val steps = 120
        val stepSrc = safeSrc.toDouble() / steps.toDouble()
        var outMs = 0.0
        for (i in 0 until steps) {
            val midSrc = ((i + 0.5) * stepSrc).roundToLong()
            val s = (evaluateSpeedAtSource(midSrc) * mult).coerceIn(MIN_SPEED, MAX_SPEED)
            outMs += stepSrc / s.toDouble()
        }
        return outMs.roundToLong().coerceAtLeast(200L)
    }

    /**
     * Maps a timeline timestamp [outputTimeMs] within this clip back to its exact continuous
     * source media timestamp (in ms, relative to trimStartMs).
     */
    fun mapOutputToSourceMs(outputTimeMs: Long, sourceDurationMs: Long, multiplier: Float = 1.0f): Long {
        val safeSrc = sourceDurationMs.coerceAtLeast(100L)
        val safeOut = outputTimeMs.coerceAtLeast(0L)
        val mult = multiplier.coerceIn(MIN_SPEED, MAX_SPEED)
        if (keyframes.isEmpty()) {
            val s = (baseSpeed * mult).coerceIn(MIN_SPEED, MAX_SPEED)
            return (safeOut.toDouble() * s.toDouble()).roundToLong().coerceIn(0L, safeSrc)
        }

        val steps = 120
        val stepSrc = safeSrc.toDouble() / steps.toDouble()
        var accOut = 0.0
        for (i in 0 until steps) {
            val midSrc = ((i + 0.5) * stepSrc).roundToLong()
            val s = (evaluateSpeedAtSource(midSrc) * mult).coerceIn(MIN_SPEED, MAX_SPEED)
            val segOut = stepSrc / s.toDouble()
            if (accOut + segOut >= safeOut) {
                val frac = ((safeOut - accOut) / segOut).coerceIn(0.0, 1.0)
                return ((i + frac) * stepSrc).roundToLong().coerceIn(0L, safeSrc)
            }
            accOut += segOut
        }
        return safeSrc
    }

    /**
     * Maps a source timestamp [sourceTimeMs] forward to its output timeline timestamp.
     */
    fun mapSourceToOutputMs(sourceTimeMs: Long, sourceDurationMs: Long, multiplier: Float = 1.0f): Long {
        val safeSrc = sourceDurationMs.coerceAtLeast(100L)
        val targetSrc = sourceTimeMs.coerceIn(0L, safeSrc)
        val mult = multiplier.coerceIn(MIN_SPEED, MAX_SPEED)
        if (keyframes.isEmpty()) {
            val s = (baseSpeed * mult).coerceIn(MIN_SPEED, MAX_SPEED)
            return (targetSrc.toDouble() / s.toDouble()).roundToLong()
        }
        val steps = 100
        val stepSrc = targetSrc.toDouble() / steps.toDouble()
        if (stepSrc <= 0.0) return 0L
        var accOut = 0.0
        for (i in 0 until steps) {
            val midSrc = ((i + 0.5) * stepSrc).roundToLong()
            val s = (evaluateSpeedAtSource(midSrc) * mult).coerceIn(MIN_SPEED, MAX_SPEED)
            accOut += stepSrc / s.toDouble()
        }
        return accOut.roundToLong()
    }

    fun evaluateSpeedAtOutput(outputTimeMs: Long, sourceDurationMs: Long, multiplier: Float = 1.0f): Float {
        val srcT = mapOutputToSourceMs(outputTimeMs, sourceDurationMs, multiplier)
        return (evaluateSpeedAtSource(srcT) * multiplier).coerceIn(MIN_SPEED, MAX_SPEED)
    }

    fun upsertKeyframe(
        sourceTimeMs: Long,
        speed: Float,
        toleranceMs: Long = DEFAULT_TOLERANCE_MS
    ): SpeedAutomation {
        val clampedT = sourceTimeMs.coerceAtLeast(0L)
        val clampedS = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val existingIdx = keyframes.indexOfFirst { abs(it.sourceTimeMs - clampedT) <= toleranceMs }
        val updated = if (existingIdx >= 0) {
            keyframes.toMutableList().apply {
                this[existingIdx] = SpeedKeyframe(this[existingIdx].sourceTimeMs, clampedS)
            }
        } else {
            (keyframes + SpeedKeyframe(clampedT, clampedS)).sortedBy { it.sourceTimeMs }
        }
        return copy(keyframes = updated)
    }

    fun removeKeyframeAt(sourceTimeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): SpeedAutomation {
        val idx = keyframes.indexOfFirst { abs(it.sourceTimeMs - sourceTimeMs) <= toleranceMs }
        if (idx < 0) return this
        return copy(keyframes = keyframes.toMutableList().apply { removeAt(idx) })
    }

    fun clearKeyframes(): SpeedAutomation = copy(keyframes = emptyList())

    fun hasKeyframeAt(sourceTimeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): Boolean =
        keyframes.any { abs(it.sourceTimeMs - sourceTimeMs) <= toleranceMs }

    fun previousKeyframe(sourceTimeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): SpeedKeyframe? =
        keyframes.lastOrNull { it.sourceTimeMs < sourceTimeMs - toleranceMs }

    fun nextKeyframe(sourceTimeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): SpeedKeyframe? =
        keyframes.firstOrNull { it.sourceTimeMs > sourceTimeMs + toleranceMs }

    fun sliceForSourceRange(offsetSourceMs: Long, sliceSourceDurationMs: Long): SpeedAutomation {
        if (keyframes.isEmpty()) return this
        val end = offsetSourceMs + sliceSourceDurationMs
        val inside = keyframes
            .filter { it.sourceTimeMs in offsetSourceMs..end }
            .map { SpeedKeyframe(it.sourceTimeMs - offsetSourceMs, it.speed) }
            .toMutableList()
        if (inside.none { it.sourceTimeMs == 0L }) {
            inside.add(0, SpeedKeyframe(0L, evaluateSpeedAtSource(offsetSourceMs)))
        }
        if (inside.none { it.sourceTimeMs == sliceSourceDurationMs }) {
            inside.add(SpeedKeyframe(sliceSourceDurationMs, evaluateSpeedAtSource(end)))
        }
        return copy(keyframes = inside.sortedBy { it.sourceTimeMs })
    }

    companion object {
        const val MIN_SPEED = 0.1f
        const val MAX_SPEED = 4.0f
        const val DEFAULT_TOLERANCE_MS = 140L
    }
}
