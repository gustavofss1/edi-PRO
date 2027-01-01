package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Helper curves for the extended overlay animations (heartbeat, wiggle, glitch, bounce, letter pop).
 * Everything is a pure function of time so preview and export always produce the same frame.
 */
object OverlayAnimFxMath {

    /** Fractional position `0f until 1f` inside the current loop cycle. */
    fun cycle(localMs: Long, cyclesPerSecond: Float): Float {
        val c = (localMs / 1000.0) * cyclesPerSecond
        return (c - floor(c)).toFloat()
    }

    /** Index of the discrete time step (for stepped noise such as glitch / hard shake). */
    fun step(localMs: Long, stepsPerSecond: Float): Int =
        floor((localMs / 1000.0) * stepsPerSecond).toInt()

    /** Deterministic integer hash mapped to `0f until 1f`. */
    fun hash01(n: Int): Float {
        var x = n * 374761393 + 668265263
        x = (x xor (x ushr 13)) * 1274126177
        x = x xor (x ushr 16)
        return (x and 0x00FFFFFF) / 16777216f
    }

    fun signedNoise(n: Int): Float = hash01(n) * 2f - 1f

    /** Smooth bump that is 1 at [center] and 0 outside `center ± halfWidth`. */
    fun bump(x: Float, center: Float, halfWidth: Float): Float {
        val d = (x - center) / halfWidth
        if (d <= -1f || d >= 1f) return 0f
        val k = 1f - d * d
        return k * k
    }

    /** Two quick beats (lub-dub) followed by a rest. */
    fun heartbeat(c: Float): Float = bump(c, 0.12f, 0.1f) + 0.6f * bump(c, 0.34f, 0.1f)

    /**
     * Attention wiggle: a decaying shake in the first 40% of each cycle, then a rest.
     * Returns (rotation factor -1..1, scale bump 0..1).
     */
    fun wiggle(c: Float): Pair<Float, Float> {
        if (c >= 0.4f) return 0f to 0f
        val u = c / 0.4f
        val env = 1f - u
        return (sin(u * 4f * PI.toFloat()) * env) to sin(u * PI.toFloat())
    }

    fun easeOutBounce(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val n1 = 7.5625f
        val d1 = 2.75f
        return when {
            x < 1f / d1 -> n1 * x * x
            x < 2f / d1 -> {
                val u = x - 1.5f / d1
                n1 * u * u + 0.75f
            }
            x < 2.5f / d1 -> {
                val u = x - 2.25f / d1
                n1 * u * u + 0.9375f
            }
            else -> {
                val u = x - 2.625f / d1
                n1 * u * u + 0.984375f
            }
        }
    }

    /**
     * Progress `0..1` of letter [index] (out of [count]) when the whole text is at [ratio].
     * Letters start one after another and each one takes [window] letter-slots to settle, so
     * ratio 0 shows nothing and ratio 1 shows every letter fully settled.
     */
    fun letterPopProgress(ratio: Float, index: Int, count: Int, window: Float = 3f): Float {
        if (count <= 0) return 1f
        val r = ratio.coerceIn(0f, 1f)
        if (r >= 1f) return 1f
        val w = max(0.5f, window)
        return ((r * (count + w) - index) / w).coerceIn(0f, 1f)
    }

    /** Scale for a popping letter: grows with a small overshoot, exactly 1 when settled. */
    fun letterPopScale(progress: Float): Float {
        if (progress <= 0f) return 0f
        if (progress >= 1f) return 1f
        return MotionMath.easeOutBack(progress)
    }

    fun letterPopAlpha(progress: Float): Float = min(1f, progress * 3f).coerceAtLeast(0f)
}

/** True when the renderer has to rasterize the overlay off-screen (blur, RGB split or wipe). */
val EvaluatedOverlayAnim.needsPixelFx: Boolean
    get() = blurAmount > 0.003f || rgbSplit > 0.003f || revealFraction < 0.999f
