package com.edipro.videoeditor.ai

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pixel helpers for animated overlays (text glow, blur in/out, RGB split, wipe reveal, rainbow hue).
 * All buffers are PREMULTIPLIED ARGB so blurring transparent sprites never produces dark fringes.
 */
object OverlayFxPixels {

    /**
     * Separable box blur repeated [passes] times (3 passes ~ gaussian). Pixels outside the buffer
     * count as transparent, which is what floating sprites want. O(w*h*passes), no per-pixel allocation.
     */
    fun boxBlurPremultiplied(px: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3, scratch: IntArray? = null) {
        if (radius <= 0 || w <= 0 || h <= 0) return
        val n = w * h
        val tmp = if (scratch != null && scratch.size >= n) scratch else IntArray(n)
        val r = min(radius, 254)
        repeat(passes.coerceIn(1, 4)) {
            blurRowsTransposed(px, tmp, w, h, r)
            blurRowsTransposed(tmp, px, h, w, r)
        }
    }

    /** Blurs every row of [src] (w x h) and writes the result transposed into [dst] (h x w). */
    private fun blurRowsTransposed(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        // 2^24 / div, rounded up: (sum * mul) ushr 24 == sum / div for every sum a channel can reach.
        val mul = ((1L shl 24) + div - 1) / div
        for (y in 0 until h) {
            val row = y * w
            var sa = 0L
            var sr = 0L
            var sg = 0L
            var sb = 0L
            val initEnd = min(r, w - 1)
            for (i in 0..initEnd) {
                val p = src[row + i]
                sa += (p ushr 24)
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
            }
            var out = y
            for (x in 0 until w) {
                val a = ((sa * mul) ushr 24).toInt()
                val rr = ((sr * mul) ushr 24).toInt()
                val gg = ((sg * mul) ushr 24).toInt()
                val bb = ((sb * mul) ushr 24).toInt()
                dst[out] = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
                out += h
                val addI = x + r + 1
                if (addI < w) {
                    val p = src[row + addI]
                    sa += (p ushr 24)
                    sr += (p shr 16) and 0xFF
                    sg += (p shr 8) and 0xFF
                    sb += p and 0xFF
                }
                val remI = x - r
                if (remI >= 0) {
                    val p = src[row + remI]
                    sa -= (p ushr 24)
                    sr -= (p shr 16) and 0xFF
                    sg -= (p shr 8) and 0xFF
                    sb -= p and 0xFF
                }
            }
        }
    }

    /** Multiplies every channel by [gain] (premultiplied-safe clamp), used to make glows punchier. */
    fun gainPremultiplied(px: IntArray, count: Int, gain: Float) {
        if (gain == 1f) return
        val g = (gain * 256f).roundToInt().coerceAtLeast(0)
        for (i in 0 until count) {
            val p = px[i]
            if (p == 0) continue
            val a = min(255, ((p ushr 24) * g) shr 8)
            val r = min(a, min(255, (((p shr 16) and 0xFF) * g) shr 8))
            val gg = min(a, min(255, (((p shr 8) and 0xFF) * g) shr 8))
            val b = min(a, min(255, ((p and 0xFF) * g) shr 8))
            px[i] = (a shl 24) or (r shl 16) or (gg shl 8) or b
        }
    }

    /**
     * Chromatic split: red is sampled [dx] pixels to the right (ghost moves left), green/blue
     * [dx] pixels to the left (ghost moves right). Alpha is the max of both samples.
     */
    fun rgbSplitPremultiplied(src: IntArray, dst: IntArray, w: Int, h: Int, dx: Int) {
        if (dx == 0) {
            src.copyInto(dst, 0, 0, w * h)
            return
        }
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val xr = x + dx
                val xc = x - dx
                val pr = if (xr in 0 until w) src[row + xr] else 0
                val pc = if (xc in 0 until w) src[row + xc] else 0
                val ar = pr ushr 24
                val ac = pc ushr 24
                val a = max(ar, ac)
                dst[row + x] = if (a == 0) 0 else
                    (a shl 24) or (pr and 0x00FF0000) or (pc and 0x0000FFFF)
            }
        }
    }

    /**
     * Wipe reveal from the left: columns right of the moving edge become transparent, with a soft
     * [featherPx] ramp. fraction 0 hides everything, 1 shows everything. The edge travels across
     * the content columns `[x0, x1)`; margins outside it follow the nearest content column.
     */
    fun revealFromLeftPremultiplied(
        px: IntArray,
        w: Int,
        h: Int,
        fraction: Float,
        featherPx: Int,
        x0: Int = 0,
        x1: Int = w
    ) {
        val f = fraction.coerceIn(0f, 1f)
        if (f >= 1f) return
        val feather = max(1, featherPx)
        val start = x0.coerceIn(0, w)
        val end = x1.coerceIn(start, w)
        val edge = start + f * ((end - start) + feather)
        val weights = IntArray(w) { x ->
            val cx = x.coerceIn(start, end)
            (((edge - cx) / feather).coerceIn(0f, 1f) * 256f).roundToInt()
        }
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val k = weights[x]
                if (k >= 256) continue
                val i = row + x
                if (k <= 0) {
                    px[i] = 0
                    continue
                }
                val p = px[i]
                val a = ((p ushr 24) * k) shr 8
                val r = (((p shr 16) and 0xFF) * k) shr 8
                val g = (((p shr 8) and 0xFF) * k) shr 8
                val b = ((p and 0xFF) * k) shr 8
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /**
     * The same luminance-preserving hue rotation as [hueRotateInPlace], as a 4x5 row-major colour
     * matrix (the layout of android.graphics.ColorMatrix and Compose ColorMatrix), for GPU paths.
     */
    fun hueRotationColorMatrix(degrees: Float): FloatArray {
        val rad = (degrees % 360f) * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        return floatArrayOf(
            0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f, 0f, 0f,
            0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f, 0f, 0f,
            0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    }

    /** Luminance-preserving hue rotation (works on premultiplied or straight ARGB). */
    fun hueRotateInPlace(px: IntArray, count: Int, degrees: Float) {
        val deg = degrees % 360f
        if (deg == 0f) return
        val rad = deg * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        fun fx(v: Float) = (v * 1024f).roundToInt()
        val m00 = fx(0.213f + c * 0.787f - s * 0.213f)
        val m01 = fx(0.715f - c * 0.715f - s * 0.715f)
        val m02 = fx(0.072f - c * 0.072f + s * 0.928f)
        val m10 = fx(0.213f - c * 0.213f + s * 0.143f)
        val m11 = fx(0.715f + c * 0.285f + s * 0.140f)
        val m12 = fx(0.072f - c * 0.072f - s * 0.283f)
        val m20 = fx(0.213f - c * 0.213f - s * 0.787f)
        val m21 = fx(0.715f - c * 0.715f + s * 0.715f)
        val m22 = fx(0.072f + c * 0.928f + s * 0.072f)
        for (i in 0 until count) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) continue
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val nr = ((m00 * r + m01 * g + m02 * b) shr 10).coerceIn(0, a)
            val ng = ((m10 * r + m11 * g + m12 * b) shr 10).coerceIn(0, a)
            val nb = ((m20 * r + m21 * g + m22 * b) shr 10).coerceIn(0, a)
            px[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }

    /**
     * Rainbow color for text: rotates the hue by [shiftDeg] and forces a vivid saturation/value so
     * white or black text also cycles through the rainbow. Alpha is preserved.
     */
    fun rainbowizeArgb(argb: Long, shiftDeg: Float): Long {
        val a = (argb ushr 24) and 0xFF
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val delta = mx - mn
        val sat = if (mx <= 0f) 0f else delta / mx
        var hue = when {
            delta <= 1e-5f -> 0f
            mx == r -> 60f * (((g - b) / delta) % 6f)
            mx == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        if (sat < 0.25f) hue = 0f
        hue = ((hue + shiftDeg) % 360f + 360f) % 360f
        val s = max(sat, 0.75f)
        val v = max(mx, 0.9f)
        val cc = v * s
        val hp = hue / 60f
        val xx = cc * (1f - kotlin.math.abs(hp % 2f - 1f))
        val (r1, g1, b1) = when {
            hp < 1f -> Triple(cc, xx, 0f)
            hp < 2f -> Triple(xx, cc, 0f)
            hp < 3f -> Triple(0f, cc, xx)
            hp < 4f -> Triple(0f, xx, cc)
            hp < 5f -> Triple(xx, 0f, cc)
            else -> Triple(cc, 0f, xx)
        }
        val m = v - cc
        val nr = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255).toLong()
        val ng = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255).toLong()
        val nb = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255).toLong()
        return (a shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
}
