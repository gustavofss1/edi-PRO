package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Flat list of draw primitives produced by one simulation step (structure of arrays, no per-particle
 * objects). Coordinates and sizes are canvas pixels. Each primitive also stores its bounding box,
 * which drives the dirty bounds and lets the rasteriser skip bands quickly.
 *
 * Layers:
 * - [FINE_ADD], [SOFT_ADD]: glow energy. The renderer draws each primitive at the coarsest resolution that
 *   still gives its narrowest feature a few texels, so the two only differ for fire, whose [SOFT_ADD] layer
 *   is the flame's density field (turned into colour by its temperature ramp).
 * - [FINE_NORMAL]: normal-blended colour (snow, confetti, bubbles), drawn in order; bigger, softer
 *   primitives may go to coarser targets, which are composited over the finer ones (bigger = nearer).
 * - [SOFT_NORMAL]: normal-blended colour at a budgeted reduced resolution (smoke puffs), under the rest.
 */
internal class ParticleDrawList(initialCapacity: Int = 256) {

    var size: Int = 0
        private set
    var f: FloatArray = FloatArray(initialCapacity * STRIDE)
        private set
    var meta: IntArray = IntArray(initialCapacity)
        private set

    /** Union of all primitive boxes per layer group (canvas px). */
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var layerMask: Int = 0
        private set

    fun kind(i: Int): Int = meta[i] and 0xF
    fun layer(i: Int): Int = (meta[i] ushr 4) and 0xF
    fun variant(i: Int): Int = (meta[i] ushr 8) and 0xFF

    private fun begin(kind: Int, layer: Int, variant: Int = 0): Int {
        if (size == meta.size) {
            val cap = meta.size * 2
            f = f.copyOf(cap * STRIDE)
            meta = meta.copyOf(cap)
        }
        val i = size++
        meta[i] = (kind and 0xF) or ((layer and 0xF) shl 4) or ((variant and 0xFF) shl 8)
        layerMask = layerMask or (1 shl layer)
        return i * STRIDE
    }

    private fun box(o: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        f[o + B_MINX] = x0
        f[o + B_MINY] = y0
        f[o + B_MAXX] = x1
        f[o + B_MAXY] = y1
        if (x0 < minX) minX = x0
        if (y0 < minY) minY = y0
        if (x1 > maxX) maxX = x1
        if (y1 > maxY) maxY = y1
    }

    // NaN and infinities propagate through a sum, so one add chain checks many values without allocating.
    private fun finite(a: Float, b: Float, c: Float, d: Float, e: Float = 0f, f0: Float = 0f, g: Float = 0f, h: Float = 0f): Boolean =
        (a + b + c + d + e + f0 + g + h).isFinite()

    /**
     * Soft dot. Additive layers use a gaussian of 1/e radius [w] and peak [amount];
     * normal layers use a disc of radius [w] with edge [softness] (0 = crisp, 1 = very soft) and alpha [amount].
     */
    fun dot(layer: Int, x: Float, y: Float, w: Float, r: Float, g: Float, b: Float, amount: Float, softness: Float = 0f) {
        if (amount <= 0f || w <= 0f || !finite(x, y, w, r, g, b, amount, softness)) return
        val o = begin(DOT, layer)
        f[o + 4] = x; f[o + 5] = y; f[o + 6] = w
        f[o + 7] = r; f[o + 8] = g; f[o + 9] = b
        f[o + 10] = amount; f[o + 11] = softness
        val ext = if (isAdd(layer)) w * ParticleLuts.KERNEL else w * (1f + 0.6f * softness) + 1.5f
        box(o, x - ext, y - ext, x + ext, y + ext)
    }

    /**
     * Motion-blurred gaussian along the segment p0 -> p1 (an exact "exposure" of a moving dot), with
     * width, colour and intensity interpolated along it. With [normalized] the streak keeps its peak
     * brightness even when it is shorter than it is wide (single sparks); without it, consecutive
     * segments of a polyline add up seamlessly (no bright beads at the joints).
     */
    fun streak(
        layer: Int,
        x0: Float, y0: Float, x1: Float, y1: Float,
        w0: Float, w1: Float,
        r0: Float, g0: Float, b0: Float,
        r1: Float, g1: Float, b1: Float,
        i0: Float, i1: Float,
        normalized: Boolean
    ) {
        if ((i0 <= 0f && i1 <= 0f) || (w0 <= 0f && w1 <= 0f)) return
        if (!finite(x0, y0, x1, y1, w0, w1, i0, i1) || !finite(r0, g0, b0, r1, g1, b1)) return
        val o = begin(STREAK, layer)
        f[o + 4] = x0; f[o + 5] = y0; f[o + 6] = x1; f[o + 7] = y1
        f[o + 8] = max(w0, 1e-3f); f[o + 9] = max(w1, 1e-3f)
        f[o + 10] = r0; f[o + 11] = g0; f[o + 12] = b0
        f[o + 13] = r1; f[o + 14] = g1; f[o + 15] = b1
        f[o + 16] = max(i0, 0f); f[o + 17] = max(i1, 0f)
        f[o + 18] = if (normalized) 1f else 0f
        val ext = max(w0, w1) * ParticleLuts.KERNEL
        box(o, min(x0, x1) - ext, min(y0, y1) - ext, max(x0, x1) + ext, max(y0, y1) + ext)
    }

    /**
     * Textured smoke puff of radius [radius] (sprite [variant]), rotated by [angleRad], optionally mirrored,
     * and stretched by [stretch] (>= 1) along its rotated x axis, which turns old puffs into wisps.
     */
    fun puff(layer: Int, x: Float, y: Float, radius: Float, r: Float, g: Float, b: Float, alpha: Float,
             angleRad: Float, mirror: Boolean, variant: Int, stretch: Float = 1f) {
        if (alpha <= 0f || radius <= 0.5f || !finite(x, y, radius, r, g, b, alpha, angleRad) || !stretch.isFinite()) return
        val o = begin(PUFF, layer, variant)
        val c = cos(angleRad)
        val s = sin(angleRad)
        val st = stretch.coerceIn(1f, 4f)
        f[o + 4] = x; f[o + 5] = y; f[o + 6] = radius
        f[o + 7] = r; f[o + 8] = g; f[o + 9] = b; f[o + 10] = alpha
        f[o + 11] = c; f[o + 12] = s; f[o + 13] = if (mirror) -1f else 1f
        f[o + 14] = st
        val ra = radius * st
        val ex = kotlin.math.sqrt(ra * ra * c * c + radius * radius * s * s) + 1f
        val ey = kotlin.math.sqrt(ra * ra * s * s + radius * radius * c * c) + 1f
        box(o, x - ex, y - ey, x + ex, y + ey)
    }

    /**
     * Anti-aliased rotated rectangle with half sizes [hx], [hy], motion-blurred along ([blurX], [blurY]) (the
     * distance it moves while the shutter is open, centred on (x, y)).
     */
    fun rect(layer: Int, x: Float, y: Float, hx: Float, hy: Float, r: Float, g: Float, b: Float, alpha: Float, angleRad: Float,
             blurX: Float = 0f, blurY: Float = 0f) {
        if (alpha <= 0f || !finite(x, y, hx, hy, r, g, b, alpha) || !(angleRad + blurX + blurY).isFinite()) return
        val o = begin(RECT, layer)
        val c = cos(angleRad)
        val s = sin(angleRad)
        f[o + 4] = x; f[o + 5] = y; f[o + 6] = max(hx, 0.05f); f[o + 7] = max(hy, 0.05f)
        f[o + 8] = r; f[o + 9] = g; f[o + 10] = b; f[o + 11] = alpha
        f[o + 12] = c; f[o + 13] = s
        f[o + 14] = blurX; f[o + 15] = blurY
        val ex = abs(c) * hx + abs(s) * hy + 0.5f * abs(blurX) + 1.5f
        val ey = abs(s) * hx + abs(c) * hy + 0.5f * abs(blurY) + 1.5f
        box(o, x - ex, y - ey, x + ex, y + ey)
    }

    /**
     * Soap bubble: a thin iridescent rim of radius [radius] and width [rimW], a faint film, and a
     * specular highlight. [hue] shifts the thin-film colours; [pop] in 0..1 is the popping ring.
     */
    fun ring(layer: Int, x: Float, y: Float, radius: Float, rimW: Float, r: Float, g: Float, b: Float,
             rimAlpha: Float, filmAlpha: Float, highlightAlpha: Float, hue: Float, iridescence: Float,
             hr: Float, hg: Float, hb: Float) {
        if (radius <= 0.3f || rimAlpha <= 0f || !finite(x, y, radius, rimW, rimAlpha, filmAlpha, highlightAlpha, hue) ||
            !finite(r, g, b, iridescence, hr, hg, hb)) return
        val o = begin(RING, layer)
        f[o + 4] = x; f[o + 5] = y; f[o + 6] = radius; f[o + 7] = max(rimW, 0.35f)
        f[o + 8] = r; f[o + 9] = g; f[o + 10] = b
        f[o + 11] = rimAlpha; f[o + 12] = filmAlpha; f[o + 13] = highlightAlpha
        f[o + 14] = hue; f[o + 15] = iridescence
        f[o + 16] = hr; f[o + 17] = hg; f[o + 18] = hb
        val ext = radius + max(rimW, 0.35f) * ParticleLuts.KERNEL + 1f
        box(o, x - ext, y - ext, x + ext, y + ext)
    }

    /** Four-point star glint: two thin arms of half length [arm] and width [armW] plus a soft core of width [coreW]. */
    fun glint(layer: Int, x: Float, y: Float, arm: Float, armW: Float, coreW: Float, r: Float, g: Float, b: Float,
              intensity: Float, angleRad: Float) {
        if (intensity <= 0f || !finite(x, y, arm, armW, coreW, r, g, b) || !(intensity + angleRad).isFinite()) return
        val o = begin(GLINT, layer)
        f[o + 4] = x; f[o + 5] = y; f[o + 6] = max(arm, 0.5f); f[o + 7] = max(armW, 0.3f); f[o + 8] = max(coreW, 0.3f)
        f[o + 9] = r; f[o + 10] = g; f[o + 11] = b; f[o + 12] = intensity
        f[o + 13] = cos(angleRad); f[o + 14] = sin(angleRad)
        val ext = max(arm + armW * ParticleLuts.KERNEL, coreW * ParticleLuts.KERNEL) + 1f
        box(o, x - ext, y - ext, x + ext, y + ext)
    }

    fun isEmpty(): Boolean = size == 0

    companion object {
        const val STRIDE = 20
        const val B_MINX = 0
        const val B_MINY = 1
        const val B_MAXX = 2
        const val B_MAXY = 3

        const val DOT = 0
        const val STREAK = 1
        const val PUFF = 2
        const val RECT = 3
        const val RING = 4
        const val GLINT = 5

        const val FINE_ADD = 0
        const val SOFT_ADD = 1
        const val FINE_NORMAL = 2
        const val SOFT_NORMAL = 3

        fun isAdd(layer: Int): Boolean = layer == FINE_ADD || layer == SOFT_ADD
    }
}
