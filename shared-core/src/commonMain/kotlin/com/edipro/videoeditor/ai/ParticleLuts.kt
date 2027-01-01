package com.edipro.videoeditor.ai

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Lookup tables used by the particle rasteriser. They are built once, when the object is first used
 * (thread-safe class initialisation), and never change afterwards, so concurrent renders can share them.
 * They are plain fields rather than lazy properties because inner loops read them for every pixel.
 */
internal object ParticleLuts {

    /** A sprite of "width" w is cut at [KERNEL] * w, where the falloff has reached ~0.2 %. */
    const val KERNEL = 2.5f

    private const val G_SIZE = 1024
    private const val ERF_SIZE = 2048
    private const val ERF_RANGE = 3.2f
    private const val SHOULDER_SIZE = 2048
    private const val SHOULDER_RANGE = 8f

    /** Knee of the soft shoulder: glow energy below it is added linearly, above it rolls off to 1. */
    const val SHOULDER_KNEE = 0.55f

    /**
     * Windowed gaussian indexed by t = d² / (KERNEL·w)² in [0, 1]:
     * exp(-KERNEL² t) · (1 - t²)², i.e. exp(-d²/w²) that reaches exactly 0 (with zero slope) at the cut.
     */
    private val gauss: FloatArray = run {
        val k2 = KERNEL * KERNEL
        FloatArray(G_SIZE + 2) { i ->
            val t = (i.toFloat() / G_SIZE).coerceAtMost(1f)
            val win = 1f - t * t
            exp(-k2 * t) * win * win
        }
    }

    private val erfTable: FloatArray = run {
        FloatArray(ERF_SIZE + 2) { i ->
            val x = -ERF_RANGE + 2f * ERF_RANGE * (i.toFloat() / ERF_SIZE)
            erfApprox(x.coerceIn(-ERF_RANGE, ERF_RANGE))
        }
    }

    private val shoulderTable: FloatArray = run {
        FloatArray(SHOULDER_SIZE + 2) { i ->
            val e = SHOULDER_RANGE * (i.toFloat() / SHOULDER_SIZE)
            shoulderExact(e.coerceAtMost(SHOULDER_RANGE))
        }
    }

    /** 8x8 Bayer matrix mapped to (-0.5, 0.5) quantisation steps. */
    val bayer: FloatArray = run {
        val m = intArrayOf(
            0, 32, 8, 40, 2, 34, 10, 42,
            48, 16, 56, 24, 50, 18, 58, 26,
            12, 44, 4, 36, 14, 46, 6, 38,
            60, 28, 52, 20, 62, 30, 54, 22,
            3, 35, 11, 43, 1, 33, 9, 41,
            51, 19, 59, 27, 49, 17, 57, 25,
            15, 47, 7, 39, 13, 45, 5, 37,
            63, 31, 55, 23, 61, 29, 53, 21
        )
        FloatArray(64) { (m[it] + 0.5f) / 64f - 0.5f }
    }

    /** Falloff for t = d²/R² (R = KERNEL·w); 0 for t >= 1. */
    fun g(t: Float): Float {
        if (t >= 1f) return 0f
        if (t <= 0f) return 1f
        val table = gauss
        val f = t * G_SIZE
        val i = f.toInt()
        val fr = f - i
        return table[i] + (table[i + 1] - table[i]) * fr
    }

    fun erf(x: Float): Float {
        if (x <= -ERF_RANGE) return -1f
        if (x >= ERF_RANGE) return 1f
        val table = erfTable
        val f = (x + ERF_RANGE) * (ERF_SIZE / (2f * ERF_RANGE))
        val i = f.toInt()
        val fr = f - i
        return table[i] + (table[i + 1] - table[i]) * fr
    }

    /** Soft shoulder for additive glow energy: linear up to the knee, then an exponential roll-off to 1. */
    fun shoulder(e: Float): Float {
        if (e <= SHOULDER_KNEE) return if (e > 0f) e else 0f
        if (e >= SHOULDER_RANGE) return 1f
        val table = shoulderTable
        val f = e * (SHOULDER_SIZE / SHOULDER_RANGE)
        val i = f.toInt()
        val fr = f - i
        return table[i] + (table[i + 1] - table[i]) * fr
    }

    fun shoulderExact(e: Float): Float {
        if (e <= SHOULDER_KNEE) return if (e > 0f) e else 0f
        val span = 1f - SHOULDER_KNEE
        return SHOULDER_KNEE + span * (1f - exp(-(e - SHOULDER_KNEE) / span))
    }

    /** Abramowitz-Stegun 7.1.26 style approximation (error < 1.5e-7), only used to build the table. */
    private fun erfApprox(x: Float): Float {
        val sign = if (x < 0f) -1.0 else 1.0
        val ax = kotlin.math.abs(x.toDouble())
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) *
            t * exp(-ax * ax)
        return (sign * y).toFloat()
    }

    fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun clamp01(x: Float): Float = if (x < 0f) 0f else if (x > 1f) 1f else x

    fun safeSqrt(x: Float): Float = if (x <= 0f) 0f else sqrt(x)
}
