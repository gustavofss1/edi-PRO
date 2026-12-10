package com.edipro.videoeditor.model

import kotlin.math.abs

/**
 * Single volume keyframe placed at a timestamp (in milliseconds).
 * [gain] is linear amplitude where 0.0f = mute (0%), 1.0f = nominal (100%), 2.0f = boost (200%).
 */
data class VolumeKeyframe(
    val timeMs: Long,
    val gain: Float
)

/**
 * Keyframe-capable volume envelope used across all three levels:
 * 1. Geral (Project Master)
 * 2. Faixa (Main Track, Audio Track, or any Layer Track)
 * 3. Objeto Selecionado (Individual Video, Audio, or Layer Video Clip)
 *
 * When multiple keyframes exist, volume smoothly interpolates linearly from each
 * keyframe to the next.
 */
data class VolumeAutomation(
    val baseGain: Float = 1.0f,
    val isMuted: Boolean = false,
    val keyframes: List<VolumeKeyframe> = emptyList()
) {
    /**
     * Evaluates the effective linear volume gain at [timeMs].
     */
    fun evaluateGain(timeMs: Long): Float {
        if (isMuted) return 0f
        if (keyframes.isEmpty()) return baseGain.coerceIn(MIN_GAIN, MAX_GAIN)
        if (keyframes.size == 1) return keyframes.first().gain.coerceIn(MIN_GAIN, MAX_GAIN)

        val sorted = keyframes // Maintained sorted by upsertKeyframe
        if (timeMs <= sorted.first().timeMs) {
            return sorted.first().gain.coerceIn(MIN_GAIN, MAX_GAIN)
        }
        if (timeMs >= sorted.last().timeMs) {
            return sorted.last().gain.coerceIn(MIN_GAIN, MAX_GAIN)
        }

        // Binary search for surrounding keyframes
        var low = 0
        var high = sorted.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midTime = sorted[mid].timeMs
            when {
                midTime == timeMs -> return sorted[mid].gain.coerceIn(MIN_GAIN, MAX_GAIN)
                midTime < timeMs -> low = mid + 1
                else -> high = mid - 1
            }
        }
        val left = sorted[high]
        val right = sorted[low]
        val span = (right.timeMs - left.timeMs).coerceAtLeast(1L)
        val fraction = ((timeMs - left.timeMs).toDouble() / span.toDouble()).toFloat().coerceIn(0f, 1f)
        val interpolated = left.gain + (right.gain - left.gain) * fraction
        return interpolated.coerceIn(MIN_GAIN, MAX_GAIN)
    }

    /**
     * Inserts a new keyframe or updates an existing keyframe within [toleranceMs] of [timeMs].
     */
    fun upsertKeyframe(
        timeMs: Long,
        gain: Float,
        toleranceMs: Long = DEFAULT_TOLERANCE_MS
    ): VolumeAutomation {
        val clampedTime = timeMs.coerceAtLeast(0L)
        val clampedGain = gain.coerceIn(MIN_GAIN, MAX_GAIN)
        val existingIdx = keyframes.indexOfFirst { abs(it.timeMs - clampedTime) <= toleranceMs }
        val updated = if (existingIdx >= 0) {
            keyframes.toMutableList().apply {
                this[existingIdx] = VolumeKeyframe(this[existingIdx].timeMs, clampedGain)
            }
        } else {
            (keyframes + VolumeKeyframe(clampedTime, clampedGain)).sortedBy { it.timeMs }
        }
        return copy(keyframes = updated, isMuted = if (clampedGain > 0f) false else isMuted)
    }

    /**
     * Removes a keyframe near [timeMs] if one exists.
     */
    fun removeKeyframeAt(
        timeMs: Long,
        toleranceMs: Long = DEFAULT_TOLERANCE_MS
    ): VolumeAutomation {
        val existingIdx = keyframes.indexOfFirst { abs(it.timeMs - timeMs) <= toleranceMs }
        if (existingIdx < 0) return this
        val remaining = keyframes.toMutableList().apply { removeAt(existingIdx) }
        return copy(keyframes = remaining)
    }

    fun clearKeyframes(): VolumeAutomation = copy(keyframes = emptyList())

    fun hasKeyframeAt(timeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): Boolean =
        keyframes.any { abs(it.timeMs - timeMs) <= toleranceMs }

    fun previousKeyframe(timeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): VolumeKeyframe? =
        keyframes.lastOrNull { it.timeMs < timeMs - toleranceMs }

    fun nextKeyframe(timeMs: Long, toleranceMs: Long = DEFAULT_TOLERANCE_MS): VolumeKeyframe? =
        keyframes.firstOrNull { it.timeMs > timeMs + toleranceMs }

    /**
     * Produces a shifted copy of this automation for a sliced sub-clip starting at [sliceOffsetMs]
     * with length [sliceDurationMs], preserving exact interpolated boundary gains when splitting.
     */
    fun sliceForClip(sliceOffsetMs: Long, sliceDurationMs: Long): VolumeAutomation {
        if (keyframes.isEmpty()) return this
        val sliceEnd = sliceOffsetMs + sliceDurationMs
        val inside = keyframes
            .filter { it.timeMs in sliceOffsetMs..sliceEnd }
            .map { VolumeKeyframe(it.timeMs - sliceOffsetMs, it.gain) }
            .toMutableList()

        if (inside.none { it.timeMs == 0L }) {
            inside.add(0, VolumeKeyframe(0L, evaluateGain(sliceOffsetMs)))
        }
        if (inside.none { it.timeMs == sliceDurationMs }) {
            inside.add(VolumeKeyframe(sliceDurationMs, evaluateGain(sliceEnd)))
        }
        return copy(keyframes = inside.sortedBy { it.timeMs })
    }

    companion object {
        const val MIN_GAIN = 0.0f
        const val MAX_GAIN = 2.0f
        const val DEFAULT_TOLERANCE_MS = 120L

        /**
         * Combines Master (Geral) x Track (Faixa) x Clip (Objeto) volume envelopes
         * at a given [projectTimeMs].
         */
        fun evaluateCompositeGain(
            master: VolumeAutomation,
            track: VolumeAutomation,
            clip: VolumeAutomation,
            projectTimeMs: Long,
            clipStartMs: Long
        ): Float {
            val masterGain = master.evaluateGain(projectTimeMs)
            val trackGain = track.evaluateGain(projectTimeMs)
            val clipLocalTimeMs = (projectTimeMs - clipStartMs).coerceAtLeast(0L)
            val clipGain = clip.evaluateGain(clipLocalTimeMs)
            return (masterGain * trackGain * clipGain).coerceIn(0f, 3.0f)
        }
    }
}

enum class VolumeScope(val label: String) {
    PROJECT("Geral"),
    TRACK("Faixa"),
    OBJECT("Objeto")
}
