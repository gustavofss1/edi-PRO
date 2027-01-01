package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.VideoEffectType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Special effects pack (Cor & Estilo, Distorção, Artístico, Luz & Partículas, Tela CRT, Tilt-Shift).
 *
 * Contract shared by every effect:
 *  - output has the same size as the input and keeps each pixel's original alpha;
 *  - intensity 0 returns the input unchanged, 1 is the full look;
 *  - animated effects depend only on `localTimeMs * speed`, so preview and export are identical;
 *  - sizes are expressed relative to the frame, so a 540 px preview matches a 1080 px export;
 *  - O(w*h) with lookup tables instead of per-pixel trig, no per-pixel allocation.
 */
object VisualFxExtraEffects {

    val supportedTypes: Set<VideoEffectType> = setOf(
        VideoEffectType.NOIR_BW,
        VideoEffectType.SEPIA_VINTAGE,
        VideoEffectType.DUOTONE,
        VideoEffectType.POP_ART,
        VideoEffectType.NEGATIVE,
        VideoEffectType.THERMAL_VISION,
        VideoEffectType.NIGHT_VISION,
        VideoEffectType.FISHEYE,
        VideoEffectType.SWIRL,
        VideoEffectType.WAVE_RIPPLE,
        VideoEffectType.KALEIDOSCOPE,
        VideoEffectType.ZOOM_BLUR,
        VideoEffectType.MOTION_BLUR,
        VideoEffectType.PENCIL_SKETCH,
        VideoEffectType.COMIC_HALFTONE,
        VideoEffectType.EMBOSS_RELIEF,
        VideoEffectType.PIXEL_ART,
        VideoEffectType.LIGHT_LEAK,
        VideoEffectType.RAIN,
        VideoEffectType.SNOW,
        VideoEffectType.BOKEH_LIGHTS,
        VideoEffectType.CRT_SCREEN,
        VideoEffectType.TILT_SHIFT
    )

    fun apply(
        type: VideoEffectType,
        src: IntArray,
        width: Int,
        height: Int,
        intensity: Float,
        speed: Float,
        localTimeMs: Long
    ): IntArray {
        val w = width
        val h = height
        if (w < 2 || h < 2 || src.size < w * h) return src.copyOf()
        val amt = intensity.coerceIn(0f, 1f)
        if (amt <= 0.0005f) return src.copyOf()
        val t = localTimeMs.coerceAtLeast(0L) / 1000.0 * speed.coerceIn(0.25f, 3.0f)
        return when (type) {
            VideoEffectType.NOIR_BW -> noir(src, w, h, amt)
            VideoEffectType.SEPIA_VINTAGE -> sepia(src, w, h, amt)
            VideoEffectType.DUOTONE -> duotone(src, w, h, amt)
            VideoEffectType.POP_ART -> popArt(src, w, h, amt)
            VideoEffectType.NEGATIVE -> negative(src, w, h, amt)
            VideoEffectType.THERMAL_VISION -> thermal(src, w, h, amt)
            VideoEffectType.NIGHT_VISION -> nightVision(src, w, h, amt, t)
            VideoEffectType.FISHEYE -> fisheye(src, w, h, amt)
            VideoEffectType.SWIRL -> swirl(src, w, h, amt, t)
            VideoEffectType.WAVE_RIPPLE -> wave(src, w, h, amt, t)
            VideoEffectType.KALEIDOSCOPE -> kaleidoscope(src, w, h, amt, t)
            VideoEffectType.ZOOM_BLUR -> zoomBlur(src, w, h, amt)
            VideoEffectType.MOTION_BLUR -> motionBlur(src, w, h, amt)
            VideoEffectType.PENCIL_SKETCH -> pencilSketch(src, w, h, amt)
            VideoEffectType.COMIC_HALFTONE -> comicHalftone(src, w, h, amt)
            VideoEffectType.EMBOSS_RELIEF -> emboss(src, w, h, amt)
            VideoEffectType.PIXEL_ART -> pixelArt(src, w, h, amt)
            VideoEffectType.LIGHT_LEAK -> lightLeak(src, w, h, amt, t)
            VideoEffectType.RAIN -> rain(src, w, h, amt, t)
            VideoEffectType.SNOW -> snow(src, w, h, amt, t)
            VideoEffectType.BOKEH_LIGHTS -> bokeh(src, w, h, amt, t)
            VideoEffectType.CRT_SCREEN -> crt(src, w, h, amt, t)
            VideoEffectType.TILT_SHIFT -> tiltShift(src, w, h, amt)
            else -> src.copyOf()
        }
    }

    // =========================================================================
    // Shared helpers
    // =========================================================================

    private const val ALPHA = -0x1000000
    private const val RGB = 0x00FFFFFF
    private const val MASK_FE = -0x1010102 // 0xFEFEFEFE
    private const val TWO_PI = (2.0 * PI).toFloat()

    private fun clamp255(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

    private fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

    /** Ease-out so the default intensity (0.65) already reads as a clear look (~88 %). */
    private fun ease(i: Float): Float = 1f - (1f - i) * (1f - i)

    private fun w256(f: Float): Int {
        val v = (f * 256f + 0.5f).toInt()
        return if (v < 0) 0 else if (v > 256) 256 else v
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        if (e1 <= e0) return if (x >= e1) 1f else 0f
        val k = clamp01((x - e0) / (e1 - e0))
        return k * k * (3f - 2f * k)
    }

    private fun luma(p: Int): Int =
        (77 * ((p ushr 16) and 0xFF) + 150 * ((p ushr 8) and 0xFF) + 29 * (p and 0xFF)) ushr 8

    private fun lumaArray(src: IntArray, total: Int): IntArray {
        val out = IntArray(total)
        for (i in 0 until total) out[i] = luma(src[i])
        return out
    }

    /** Blends [p]'s RGB toward (r, g, b) by m/256 and keeps p's alpha. */
    private fun mixPx(p: Int, r: Int, g: Int, b: Int, m: Int): Int {
        val inv = 256 - m
        val nr = (((p ushr 16) and 0xFF) * inv + r * m) ushr 8
        val ng = (((p ushr 8) and 0xFF) * inv + g * m) ushr 8
        val nb = ((p and 0xFF) * inv + b * m) ushr 8
        return (p and ALPHA) or (nr shl 16) or (ng shl 8) or nb
    }

    private fun scaleRgb(rgb: Int, s: Int): Int {
        val r = clamp255((((rgb ushr 16) and 0xFF) * s) shr 8)
        val g = clamp255((((rgb ushr 8) and 0xFF) * s) shr 8)
        val b = clamp255(((rgb and 0xFF) * s) shr 8)
        return (r shl 16) or (g shl 8) or b
    }

    private fun avg2(a: Int, b: Int): Int = (((a xor b) and MASK_FE) ushr 1) + (a and b)

    private fun hash01(seed: Int): Float {
        var x = seed * -0x61c88647
        x = x xor (x ushr 16)
        x *= 0x45d9f3b
        x = x xor (x ushr 16)
        x *= 0x45d9f3b
        x = x xor (x ushr 16)
        return (x ushr 8) / 16777216f
    }

    private fun hashInt(a: Int, b: Int): Int {
        var x = a * -0x61c88647 + b * 0x27d4eb2d
        x = x xor (x ushr 15)
        x *= 0x2c1b3c6d
        x = x xor (x ushr 12)
        x *= 0x297a2d39
        return x xor (x ushr 15)
    }

    /** RGB-only bilinear sample with edge clamping, 8-bit fixed-point weights. */
    private fun bilinear(src: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
        val maxX = w - 1
        val maxY = h - 1
        val x = if (fx > 0f) (if (fx < maxX) fx else maxX.toFloat()) else 0f
        val y = if (fy > 0f) (if (fy < maxY) fy else maxY.toFloat()) else 0f
        val x0 = x.toInt()
        val y0 = y.toInt()
        val ax = ((x - x0) * 256f).toInt()
        val ay = ((y - y0) * 256f).toInt()
        val x1 = if (x0 < maxX) x0 + 1 else x0
        val r0 = y0 * w
        val r1 = (if (y0 < maxY) y0 + 1 else y0) * w
        val p00 = src[r0 + x0]
        val p10 = src[r0 + x1]
        val p01 = src[r1 + x0]
        val p11 = src[r1 + x1]
        // R and B share one multiply in separate 16-bit lanes; 255 * 256 never crosses a lane.
        val ix = 256 - ax
        val rbTop = (((p00 and 0xFF00FF) * ix + (p10 and 0xFF00FF) * ax) ushr 8) and 0xFF00FF
        val gTop = (((p00 and 0x00FF00) * ix + (p10 and 0x00FF00) * ax) ushr 8) and 0x00FF00
        val rbBot = (((p01 and 0xFF00FF) * ix + (p11 and 0xFF00FF) * ax) ushr 8) and 0xFF00FF
        val gBot = (((p01 and 0x00FF00) * ix + (p11 and 0x00FF00) * ax) ushr 8) and 0x00FF00
        val iy = 256 - ay
        val rb = ((rbTop * iy + rbBot * ay) ushr 8) and 0xFF00FF
        val g = ((gTop * iy + gBot * ay) ushr 8) and 0x00FF00
        return rb or g
    }

    private fun reflect(v: Float, max: Float): Float {
        if (max <= 0f) return 0f
        var x = v
        var guard = 0
        while ((x < 0f || x > max) && guard < 8) {
            x = if (x < 0f) -x else 2f * max - x
            guard++
        }
        return if (x < 0f) 0f else if (x > max) max else x
    }

    /** 256-entry packed-RGB gradient through the given stops (positions in 0..1). */
    private fun gradientLut(stops: FloatArray, colors: IntArray, curve: ((Float) -> Float)? = null): IntArray {
        val out = IntArray(256)
        for (i in 0 until 256) {
            var x = i / 255f
            if (curve != null) x = clamp01(curve(x))
            var k = 0
            while (k < stops.size - 2 && x > stops[k + 1]) k++
            val span = (stops[k + 1] - stops[k]).coerceAtLeast(1e-5f)
            val f = clamp01((x - stops[k]) / span)
            val c0 = colors[k]
            val c1 = colors[k + 1]
            val r = (((c0 ushr 16) and 0xFF) + (((c1 ushr 16) and 0xFF) - ((c0 ushr 16) and 0xFF)) * f + 0.5f).toInt()
            val g = (((c0 ushr 8) and 0xFF) + (((c1 ushr 8) and 0xFF) - ((c0 ushr 8) and 0xFF)) * f + 0.5f).toInt()
            val b = ((c0 and 0xFF) + ((c1 and 0xFF) - (c0 and 0xFF)) * f + 0.5f).toInt()
            out[i] = (clamp255(r) shl 16) or (clamp255(g) shl 8) or clamp255(b)
        }
        return out
    }

    private fun sigmoid01(x: Float, k: Float): Float {
        val s0 = 1f / (1f + exp(k * 0.5f))
        val s1 = 1f / (1f + exp(-k * 0.5f))
        val s = 1f / (1f + exp(-k * (x - 0.5f)))
        return (s - s0) / (s1 - s0)
    }

    /** Squared distance to the frame center per column/row, scaled so the corners sum to [scale]. */
    private fun radialSq(n: Int, norm: Float, scale: Float): FloatArray {
        val c = (n - 1) * 0.5f
        val inv = 1f / norm.coerceAtLeast(1f)
        return FloatArray(n) { i ->
            val d = (i - c) * inv
            d * d * scale
        }
    }

    /** 1024-entry vignette indexed by normalized squared radius; 256 = untouched. */
    private fun vignetteLut(strength: Float, start: Float): IntArray = IntArray(1024) { i ->
        val q = i / 1023f
        (256f * (1f - strength * smooth(start, 1f, q)) + 0.5f).toInt()
    }

    private fun boxBlurGray(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, 96)
        val win = 2 * r + 1
        val inv = 65536 / win
        val tmp = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var sum = 0
            for (d in -r..r) sum += src[row + d.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = (sum * inv) ushr 16
                sum += src[row + min(x + r + 1, w - 1)] - src[row + max(x - r, 0)]
            }
        }
        val out = IntArray(w * h)
        val sums = IntArray(w)
        for (d in -r..r) {
            val rr = d.coerceIn(0, h - 1) * w
            for (x in 0 until w) sums[x] += tmp[rr + x]
        }
        for (y in 0 until h) {
            val row = y * w
            val inRow = min(y + r + 1, h - 1) * w
            val outRow = max(y - r, 0) * w
            for (x in 0 until w) {
                out[row + x] = (sums[x] * inv) ushr 16
                sums[x] += tmp[inRow + x] - tmp[outRow + x]
            }
        }
        return out
    }

    /** Separable box blur on RGB (row-major vertical pass); alpha is copied from [src]. */
    private fun boxBlurRgb(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, 96)
        val win = 2 * r + 1
        val inv = 65536 / win
        val tmp = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var sr = 0
            var sg = 0
            var sb = 0
            for (d in -r..r) {
                val p = src[row + d.coerceIn(0, w - 1)]
                sr += (p ushr 16) and 0xFF
                sg += (p ushr 8) and 0xFF
                sb += p and 0xFF
            }
            for (x in 0 until w) {
                tmp[row + x] = (((sr * inv) ushr 16) shl 16) or (((sg * inv) ushr 16) shl 8) or ((sb * inv) ushr 16)
                val pi = src[row + min(x + r + 1, w - 1)]
                val po = src[row + max(x - r, 0)]
                sr += ((pi ushr 16) and 0xFF) - ((po ushr 16) and 0xFF)
                sg += ((pi ushr 8) and 0xFF) - ((po ushr 8) and 0xFF)
                sb += (pi and 0xFF) - (po and 0xFF)
            }
        }
        val out = IntArray(w * h)
        val sR = IntArray(w)
        val sG = IntArray(w)
        val sB = IntArray(w)
        for (d in -r..r) {
            val rr = d.coerceIn(0, h - 1) * w
            for (x in 0 until w) {
                val p = tmp[rr + x]
                sR[x] += (p ushr 16) and 0xFF
                sG[x] += (p ushr 8) and 0xFF
                sB[x] += p and 0xFF
            }
        }
        for (y in 0 until h) {
            val row = y * w
            val inRow = min(y + r + 1, h - 1) * w
            val outRow = max(y - r, 0) * w
            for (x in 0 until w) {
                out[row + x] = (src[row + x] and ALPHA) or (((sR[x] * inv) ushr 16) shl 16) or
                    (((sG[x] * inv) ushr 16) shl 8) or ((sB[x] * inv) ushr 16)
                val pi = tmp[inRow + x]
                val po = tmp[outRow + x]
                sR[x] += ((pi ushr 16) and 0xFF) - ((po ushr 16) and 0xFF)
                sG[x] += ((pi ushr 8) and 0xFF) - ((po ushr 8) and 0xFF)
                sB[x] += (pi and 0xFF) - (po and 0xFF)
            }
        }
        return out
    }

    private fun horizontalBoxBlur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, 256)
        val win = 2 * r + 1
        val inv = 65536 / win
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var sr = 0
            var sg = 0
            var sb = 0
            for (d in -r..r) {
                val p = src[row + d.coerceIn(0, w - 1)]
                sr += (p ushr 16) and 0xFF
                sg += (p ushr 8) and 0xFF
                sb += p and 0xFF
            }
            for (x in 0 until w) {
                out[row + x] = (src[row + x] and ALPHA) or (((sr * inv) ushr 16) shl 16) or
                    (((sg * inv) ushr 16) shl 8) or ((sb * inv) ushr 16)
                val pi = src[row + min(x + r + 1, w - 1)]
                val po = src[row + max(x - r, 0)]
                sr += ((pi ushr 16) and 0xFF) - ((po ushr 16) and 0xFF)
                sg += ((pi ushr 8) and 0xFF) - ((po ushr 8) and 0xFF)
                sb += (pi and 0xFF) - (po and 0xFF)
            }
        }
        return out
    }

    /** Blends (r, g, b) into out[idx] by a/256, keeping the pixel's alpha. */
    private fun blendInto(out: IntArray, idx: Int, r: Int, g: Int, b: Int, a: Int) {
        if (a <= 0) return
        val m = if (a > 256) 256 else a
        out[idx] = mixPx(out[idx], r, g, b, m)
    }

    /** Screen-adds a colored light of strength a/256 into out[idx]. */
    private fun screenInto(out: IntArray, idx: Int, r: Int, g: Int, b: Int, a: Int) {
        if (a <= 0) return
        val p = out[idx]
        val lr = (r * a) ushr 8
        val lg = (g * a) ushr 8
        val lb = (b * a) ushr 8
        val pr = (p ushr 16) and 0xFF
        val pg = (p ushr 8) and 0xFF
        val pb = p and 0xFF
        val nr = pr + ((min(255, lr) * (255 - pr) * 257) ushr 16)
        val ng = pg + ((min(255, lg) * (255 - pg) * 257) ushr 16)
        val nb = pb + ((min(255, lb) * (255 - pb) * 257) ushr 16)
        out[idx] = (p and ALPHA) or (clamp255(nr) shl 16) or (clamp255(ng) shl 8) or clamp255(nb)
    }

    // =========================================================================
    // Cor & Estilo
    // =========================================================================

    private val noirCurve: IntArray by lazy {
        IntArray(256) { i ->
            val s = sigmoid01(i / 255f, 7.5f)
            val crushed = clamp01((s - 0.03f) / 0.97f)
            (crushed * 255f + 0.5f).toInt()
        }
    }

    private fun noir(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val curve = noirCurve
        val vig = vignetteLut(0.62f, 0.12f)
        val norm = hypot((w - 1) * 0.5f, (h - 1) * 0.5f)
        val qx = radialSq(w, norm, 1023f)
        val qy = radialSq(h, norm, 1023f)
        val m = w256(ease(amt))
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            val qyv = qy[y]
            for (x in 0 until w) {
                val p = src[row + x]
                // Red-filter mix: darker skies, brighter skin, the classic noir separation.
                val l = (110 * ((p ushr 16) and 0xFF) + 118 * ((p ushr 8) and 0xFF) + 28 * (p and 0xFF)) ushr 8
                var qi = (qx[x] + qyv).toInt()
                if (qi > 1023) qi = 1023
                val v = (curve[l] * vig[qi]) ushr 8
                out[row + x] = mixPx(p, v, v, v, m)
            }
        }
        return out
    }

    private val sepiaLut: IntArray by lazy {
        gradientLut(
            floatArrayOf(0f, 0.42f, 0.78f, 1f),
            intArrayOf(0x26180F, 0x946A40, 0xE0C396, 0xF6EAD0)
        ) { x -> 0.5f * x + 0.5f * sigmoid01(x, 4.5f) }
    }

    private fun sepia(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val lut = sepiaLut
        val vig = vignetteLut(0.55f, 0.08f)
        val norm = hypot((w - 1) * 0.5f, (h - 1) * 0.5f)
        val qx = radialSq(w, norm, 1023f)
        val qy = radialSq(h, norm, 1023f)
        val m = w256(ease(amt))
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            val qyv = qy[y]
            for (x in 0 until w) {
                val p = src[row + x]
                val c = lut[luma(p)]
                var qi = (qx[x] + qyv).toInt()
                if (qi > 1023) qi = 1023
                val v = vig[qi]
                out[row + x] = mixPx(
                    p,
                    (((c ushr 16) and 0xFF) * v) ushr 8,
                    (((c ushr 8) and 0xFF) * v) ushr 8,
                    ((c and 0xFF) * v) ushr 8,
                    m
                )
            }
        }
        return out
    }

    private val duotoneLut: IntArray by lazy {
        gradientLut(
            floatArrayOf(0f, 0.52f, 1f),
            intArrayOf(0x1A0B3D, 0xD6366E, 0xFFD46B)
        ) { x -> 0.4f * x + 0.6f * sigmoid01(x, 5f) }
    }

    private fun duotone(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val lut = duotoneLut
        val m = w256(ease(amt))
        val total = w * h
        val out = IntArray(total)
        for (i in 0 until total) {
            val p = src[i]
            val c = lut[luma(p)]
            out[i] = mixPx(p, (c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, m)
        }
        return out
    }

    private val popPosterize: IntArray by lazy {
        val levels = intArrayOf(14, 92, 178, 252)
        IntArray(256) { v ->
            val c = clamp255(((v - 128) * 1.18f + 128f).toInt())
            levels[min(3, (c * 4) shr 8)]
        }
    }

    private fun popArt(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val post = popPosterize
        val satK = 480 // 1.875x saturation
        val m = w256(ease(amt))
        val total = w * h
        val out = IntArray(total)
        for (i in 0 until total) {
            val p = src[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            val l = (77 * r + 150 * g + 29 * b) ushr 8
            val nr = post[clamp255(l + (((r - l) * satK) shr 8))]
            val ng = post[clamp255(l + (((g - l) * satK) shr 8))]
            val nb = post[clamp255(l + (((b - l) * satK) shr 8))]
            out[i] = mixPx(p, nr, ng, nb, m)
        }
        return out
    }

    private fun negative(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        // A half-blended negative is just flat gray, so the inversion completes early on the slider.
        val m = w256(smooth(0f, 0.6f, amt))
        val total = w * h
        val out = IntArray(total)
        for (i in 0 until total) {
            val p = src[i]
            out[i] = mixPx(p, 255 - ((p ushr 16) and 0xFF), 255 - ((p ushr 8) and 0xFF), 255 - (p and 0xFF), m)
        }
        return out
    }

    private val thermalLut: IntArray by lazy {
        gradientLut(
            floatArrayOf(0f, 0.16f, 0.34f, 0.52f, 0.67f, 0.83f, 1f),
            intArrayOf(0x02000C, 0x1C0070, 0x8200A8, 0xD8205A, 0xFA6A0A, 0xFFCC24, 0xFFFFE6)
        ) { x -> x.pow(1.3f) }
    }

    private fun thermal(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val total = w * h
        val lum = lumaArray(src, total)
        // Thermal sensors are soft: a light blur sells the look and hides texture noise.
        val rb = max(1, (min(w, h) * 0.005f + 0.5f).toInt())
        val heat = boxBlurGray(lum, w, h, rb)
        val lut = thermalLut
        val m = w256(ease(amt))
        val out = IntArray(total)
        for (i in 0 until total) {
            val c = lut[heat[i]]
            out[i] = mixPx(src[i], (c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, m)
        }
        return out
    }

    private val nightGain: IntArray by lazy {
        IntArray(256) { v ->
            val x = v / 255f
            val y = 1f - (1f - x).pow(2.6f)
            (y * 232f + 12f + 0.5f).toInt()
        }
    }

    private fun nightVision(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val gain = nightGain
        val frame = floor(t * 24.0).toInt()
        val lineH = max(1, h / 420)
        val flick = 1f + 0.035f * sin(t * 19.0).toFloat()
        val rowF = IntArray(h) { y ->
            val scan = if (((y / lineH) and 1) == 1) 0.82f else 1f
            (256f * scan * flick).toInt()
        }
        val vig = vignetteLut(0.9f, 0.16f)
        val norm = hypot((w - 1) * 0.5f, (h - 1) * 0.5f)
        val qx = radialSq(w, norm, 1023f)
        val qy = radialSq(h, norm, 1023f)
        val m = w256(ease(amt))
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            val rf = rowF[y]
            val qyv = qy[y]
            for (x in 0 until w) {
                val idx = row + x
                val p = src[idx]
                var qi = (qx[x] + qyv).toInt()
                if (qi > 1023) qi = 1023
                val noise = (hashInt(idx, frame) and 63) - 32
                val v = clamp255(((((gain[luma(p)] * rf) ushr 8) * vig[qi]) ushr 8) + noise)
                val hl = if (v > 190) (v - 190) * 3 / 2 else 0
                out[idx] = mixPx(p, clamp255(((v * 70) ushr 8) + hl), v, clamp255(((v * 56) ushr 8) + hl), m)
            }
        }
        return out
    }

    // =========================================================================
    // Distorção
    // =========================================================================

    private fun fisheye(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val k = 0.6f * amt
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val inv = 1f / (cx * cx + cy * cy)
        val qx = FloatArray(w) { val d = it - cx; d * d * inv }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val dy = y - cy
            val qyv = dy * dy * inv
            val row = y * w
            for (x in 0 until w) {
                val dx = x - cx
                val q = qx[x] + qyv
                // Corners stay put (q = 1) while the center is magnified by 1 / (1 - k).
                val f = (1f - k) + k * q
                val rgb = bilinear(src, w, h, cx + dx * f, cy + dy * f)
                val shade = 256 - (k * q * q * 120f).toInt()
                out[row + x] = (src[row + x] and ALPHA) or scaleRgb(rgb, shade)
            }
        }
        return out
    }

    private fun swirl(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val radius = 0.8f * hypot(cx, cy)
        val invR2 = 1f / (radius * radius)
        val maxAngle = amt * 3.8f * (1f + 0.22f * sin(t * 1.15).toFloat())
        val n = 1024
        val cosT = FloatArray(n)
        val sinT = FloatArray(n)
        for (i in 0 until n) {
            val f = 1f - sqrt(i / (n - 1f))
            val a = maxAngle * f * f
            cosT[i] = cos(a)
            sinT[i] = sin(a)
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val dy = y - cy
            val dy2 = dy * dy
            val row = y * w
            for (x in 0 until w) {
                val dx = x - cx
                val q = (dx * dx + dy2) * invR2
                val idx = row + x
                if (q >= 1f) {
                    out[idx] = src[idx]
                    continue
                }
                val li = (q * (n - 1)).toInt()
                val c = cosT[li]
                val s = sinT[li]
                val rgb = bilinear(src, w, h, cx + dx * c - dy * s, cy + dx * s + dy * c)
                out[idx] = (src[idx] and ALPHA) or rgb
            }
        }
        return out
    }

    private fun wave(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val minDim = min(w, h).toFloat()
        val amp = minDim * 0.022f * amt
        val lam = minDim * 0.30f
        val kyA = TWO_PI / lam
        val kxA = TWO_PI / (lam * 3.2f)
        val kxB = TWO_PI / (lam * 0.9f)
        val kyB = TWO_PI / (lam * 2.6f)
        val phA = (t * 2.6).toFloat()
        val phB = (t * 3.4 + 1.3).toFloat()
        // sin(a + b) = sin a cos b + cos a sin b keeps the per-pixel work to table lookups.
        val sAy = FloatArray(h) { sin(kyA * it + phA) }
        val cAy = FloatArray(h) { cos(kyA * it + phA) }
        val sAx = FloatArray(w) { sin(kxA * it) }
        val cAx = FloatArray(w) { cos(kxA * it) }
        val sBx = FloatArray(w) { sin(kxB * it + phB) }
        val cBx = FloatArray(w) { cos(kxB * it + phB) }
        val sBy = FloatArray(h) { sin(kyB * it) }
        val cBy = FloatArray(h) { cos(kyB * it) }
        val ampY = amp * 0.6f
        val shimmer = 16f * amt
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            val say = sAy[y]
            val cay = cAy[y]
            val sby = sBy[y]
            val cby = cBy[y]
            for (x in 0 until w) {
                val sinA = say * cAx[x] + cay * sAx[x]
                val sinB = sBx[x] * cby + cBx[x] * sby
                val rgb = bilinear(src, w, h, x + amp * sinA, y + ampY * sinB)
                out[row + x] = (src[row + x] and ALPHA) or scaleRgb(rgb, 256 + (sinA * shimmer).toInt())
            }
        }
        return out
    }

    private fun kaleidoscope(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        // Six mirrored segments (dihedral D6, mirrors every 30 degrees), folded with reflections
        // instead of atan2 so the inner loop has no trig or square roots.
        val rot = (t * 0.32 % (2.0 * PI)).toFloat()
        val cr = cos(rot)
        val sr = sin(rot)
        val n60x = -sin(PI / 3.0).toFloat()
        val n60y = cos(PI / 3.0).toFloat()
        val n30x = -sin(PI / 6.0).toFloat()
        val n30y = cos(PI / 6.0).toFloat()
        // Sample the wedge that points up: on vertical video that is the longest, richest axis.
        val zoom = 0.72f * (1f + 0.08f * sin(t * 0.7).toFloat())
        val base = (-PI / 2.0 - PI / 12.0).toFloat()
        val bc = cos(base) * zoom
        val bs = sin(base) * zoom
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val maxX = (w - 1).toFloat()
        val maxY = (h - 1).toFloat()
        val m = w256(min(1f, amt * 1.6f))
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val dy = y - cy
            val row = y * w
            for (x in 0 until w) {
                val dx = x - cx
                var px = dx * cr - dy * sr
                var py = dx * sr + dy * cr
                if (px < 0f) px = -px
                if (py < 0f) py = -py
                var d = px * n60x + py * n60y
                if (d > 0f) {
                    px -= 2f * d * n60x
                    py -= 2f * d * n60y
                }
                d = px * n30x + py * n30y
                if (d > 0f) {
                    px -= 2f * d * n30x
                    py -= 2f * d * n30y
                }
                val sx = reflect(cx + px * bc - py * bs, maxX)
                val sy = reflect(cy + px * bs + py * bc, maxY)
                val rgb = bilinear(src, w, h, sx, sy)
                val p = src[row + x]
                out[row + x] = mixPx(p, (rgb ushr 16) and 0xFF, (rgb ushr 8) and 0xFF, rgb and 0xFF, m)
            }
        }
        return out
    }

    private fun zoomBlur(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val strength = 0.24f * amt
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val sxT = IntArray(w)
        val syT = IntArray(h)
        var cur = src
        // Five averaging passes with doubling zoom steps = 32 evenly spaced samples along each ray.
        val passes = 5
        val denom = ((1 shl passes) - 1).toFloat()
        for (k in 0 until passes) {
            val f = 1f - strength * (1 shl k) / denom
            for (x in 0 until w) sxT[x] = (cx + (x - cx) * f + 0.5f).toInt().coerceIn(0, w - 1)
            for (y in 0 until h) syT[y] = (cy + (y - cy) * f + 0.5f).toInt().coerceIn(0, h - 1)
            val next = IntArray(w * h)
            for (y in 0 until h) {
                val row = y * w
                val srow = syT[y] * w
                for (x in 0 until w) {
                    next[row + x] = avg2(cur[row + x], cur[srow + sxT[x]])
                }
            }
            cur = next
        }
        for (i in 0 until w * h) cur[i] = (src[i] and ALPHA) or (cur[i] and RGB)
        return cur
    }

    private fun motionBlur(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val r = max(1, (w * 0.032f * amt + 0.5f).toInt())
        // Two box passes give a smooth triangular streak instead of a hard-edged smear.
        return horizontalBoxBlur(horizontalBoxBlur(src, w, h, r), w, h, r)
    }

    // =========================================================================
    // Artístico
    // =========================================================================

    private val sketchTone: IntArray by lazy {
        IntArray(256) { v -> ((v / 255f).pow(2.2f) * 255f + 0.5f).toInt() }
    }

    private fun pencilSketch(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val total = w * h
        val lum = lumaArray(src, total)
        val inv = IntArray(total) { 255 - lum[it] }
        val rb = max(1, (min(w, h) * 0.005f + 0.5f).toInt())
        val blur = boxBlurGray(boxBlurGray(inv, w, h, rb), w, h, rb)
        // Color dodge of the gray image with its blurred negative leaves only the strokes.
        val recip = IntArray(251) { b -> (255 * 65536) / (255 - b) }
        val tone = sketchTone
        val m = w256(ease(amt))
        val out = IntArray(total)
        for (i in 0 until total) {
            val b = blur[i]
            val g = lum[i]
            val dodge = if (b > 250) 255 else min(255, (g * recip[b]) ushr 16)
            val grain = (hashInt(i, 7) and 7) - 4
            val v = clamp255(tone[dodge] + grain)
            out[i] = mixPx(src[i], (v * 253) ushr 8, (v * 248) ushr 8, (v * 236) ushr 8, m)
        }
        return out
    }

    private val comicPosterize: IntArray by lazy {
        IntArray(256) { v -> ((v * 4 + 127) / 255) * 255 / 4 }
    }

    private fun comicHalftone(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val total = w * h
        val lum = lumaArray(src, total)
        val minDim = min(w, h)
        val s = max(1, (minDim / 540f + 0.5f).toInt())
        val cell = max(4f, minDim * 0.018f)
        val invC = 1f / (cell * 1.4142135f)
        val aaK = cell * 0.5f
        val post = comicPosterize
        val satK = 410
        val inkR = 24
        val inkG = 18
        val inkB = 38
        val m = w256(ease(amt))
        val out = IntArray(total)
        for (y in 0 until h) {
            val row = y * w
            val ym = max(0, y - s) * w
            val yp = min(h - 1, y + s) * w
            for (x in 0 until w) {
                val xm = max(0, x - s)
                val xp = min(w - 1, x + s)
                val gx = -lum[ym + xm] + lum[ym + xp] - 2 * lum[row + xm] + 2 * lum[row + xp] - lum[yp + xm] + lum[yp + xp]
                val gy = -lum[ym + xm] - 2 * lum[ym + x] - lum[ym + xp] + lum[yp + xm] + 2 * lum[yp + x] + lum[yp + xp]
                val line = smooth(200f, 460f, (abs(gx) + abs(gy)).toFloat())

                val idx = row + x
                val p = src[idx]
                val l = lum[idx]
                var br = post[clamp255(l + (((((p ushr 16) and 0xFF) - l) * satK) shr 8))]
                var bg = post[clamp255(l + (((((p ushr 8) and 0xFF) - l) * satK) shr 8))]
                var bb = post[clamp255(l + ((((p and 0xFF) - l) * satK) shr 8))]
                if (l > 215) {
                    val k = min(256, (l - 215) * 7)
                    br += ((255 - br) * k) shr 8
                    bg += ((250 - bg) * k) shr 8
                    bb += ((238 - bb) * k) shr 8
                }

                // 45-degree dot screen: the darker the area, the larger the ink dot.
                val cover = smooth(0.30f, 1f, 1f - l / 255f) * 0.92f
                var dotA = 0f
                if (cover > 0.001f) {
                    val u = (x + y) * invC
                    val v = (x - y + h) * invC
                    val fu = u - u.toInt() - 0.5f
                    val fv = v - v.toInt() - 0.5f
                    dotA = clamp01((cover - (fu * fu + fv * fv) * 2f) * aaK + 0.5f)
                }
                val ink = (max(dotA, line) * 256f).toInt()
                val inv = 256 - ink
                val fr = (br * inv + inkR * ink) ushr 8
                val fg = (bg * inv + inkG * ink) ushr 8
                val fb = (bb * inv + inkB * ink) ushr 8
                out[idx] = mixPx(p, clamp255(fr), clamp255(fg), clamp255(fb), m)
            }
        }
        return out
    }

    private fun emboss(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val total = w * h
        val lum = lumaArray(src, total)
        val s = max(1, (min(w, h) / 720f + 0.5f).toInt())
        val m = w256(ease(amt))
        val out = IntArray(total)
        for (y in 0 until h) {
            val row = y * w
            val ym = max(0, y - s) * w
            val yp = min(h - 1, y + s) * w
            for (x in 0 until w) {
                val xm = max(0, x - s)
                val xp = min(w - 1, x + s)
                val relief = 128 + (lum[yp + xp] - lum[ym + xm]) * 2 + (lum[row + xp] - lum[row + xm])
                val idx = row + x
                val p = src[idx]
                val l = lum[idx]
                // Keep ~25 % of the original chroma so the relief reads as tinted metal, not flat gray.
                val r = clamp255(relief + (((((p ushr 16) and 0xFF) - l) * 64) shr 8))
                val g = clamp255(relief + (((((p ushr 8) and 0xFF) - l) * 64) shr 8))
                val b = clamp255(relief + ((((p and 0xFF) - l) * 64) shr 8))
                out[idx] = mixPx(p, r, g, b, m)
            }
        }
        return out
    }

    private fun pixelArt(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val block = max(2, (min(w, h) * (0.006f + 0.03f * amt) + 0.5f).toInt())
        val out = IntArray(w * h)
        val satK = 330
        var by = 0
        while (by < h) {
            val bh = min(block, h - by)
            var bx = 0
            while (bx < w) {
                val bw = min(block, w - bx)
                var sr = 0L
                var sg = 0L
                var sb = 0L
                for (yy in by until by + bh) {
                    val row = yy * w
                    for (xx in bx until bx + bw) {
                        val p = src[row + xx]
                        sr += (p ushr 16) and 0xFF
                        sg += (p ushr 8) and 0xFF
                        sb += p and 0xFF
                    }
                }
                val cnt = (bw * bh).toLong()
                val r = (sr / cnt).toInt()
                val g = (sg / cnt).toInt()
                val b = (sb / cnt).toInt()
                val l = (77 * r + 150 * g + 29 * b) ushr 8
                // Six levels per channel: the classic 216-color "web" palette.
                val qr = ((clamp255(l + (((r - l) * satK) shr 8)) + 25) / 51) * 51
                val qg = ((clamp255(l + (((g - l) * satK) shr 8)) + 25) / 51) * 51
                val qb = ((clamp255(l + (((b - l) * satK) shr 8)) + 25) / 51) * 51
                val rgb = (qr shl 16) or (qg shl 8) or qb
                for (yy in by until by + bh) {
                    val row = yy * w
                    for (xx in bx until bx + bw) {
                        out[row + xx] = (src[row + xx] and ALPHA) or rgb
                    }
                }
                bx += block
            }
            by += block
        }
        return out
    }

    // =========================================================================
    // Luz & Partículas
    // =========================================================================

    private val streakLut: FloatArray by lazy { FloatArray(513) { exp(-it / 64f) } }

    private fun lightLeak(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val maxDim = max(w, h).toFloat()
        fun osc(speed: Double, phase: Double): Float = (0.5 + 0.5 * sin(t * speed + phase)).toFloat()

        val bx = floatArrayOf(
            w * (-0.08f + 0.20f * osc(0.31, 0.0)),
            w * (1.06f - 0.18f * osc(0.23, 2.1)),
            w * (0.20f + 0.60f * osc(0.13, 4.0))
        )
        val by = floatArrayOf(
            h * (0.22f + 0.50f * osc(0.17, 1.3)),
            h * (0.60f + 0.30f * osc(0.27, 0.4)),
            h * (-0.08f + 0.14f * osc(0.37, 5.2))
        )
        val sig = floatArrayOf(0.36f * maxDim, 0.30f * maxDim, 0.26f * maxDim)
        val gain = floatArrayOf(
            amt * 1.35f * (0.75f + 0.25f * osc(0.9, 0.0)),
            amt * 1.15f * (0.75f + 0.25f * osc(0.7, 1.7)),
            amt * 1.00f * (0.75f + 0.25f * osc(1.1, 3.3))
        )
        val colR = floatArrayOf(255f, 255f, 255f)
        val colG = floatArrayOf(118f, 48f, 196f)
        val colB = floatArrayOf(28f, 92f, 86f)

        // Gaussians are separable: exp(-(dx²+dy²)/s²) = gx[x] * gy[y].
        val gx = Array(3) { i -> val inv = 1f / (sig[i] * sig[i]); FloatArray(w) { x -> val d = x - bx[i]; exp(-d * d * inv) } }
        val gy = Array(3) { i -> val inv = 1f / (sig[i] * sig[i]); FloatArray(h) { y -> val d = y - by[i]; exp(-d * d * inv) } }
        val gx0 = gx[0]
        val gx1 = gx[1]
        val gx2 = gx[2]

        val ang = 0.5f
        val ca = cos(ang) / maxDim
        val sa = sin(ang) / maxDim
        val pos = ((t * 0.08) % 1.7 - 0.3).toFloat()
        val bandW = 0.09f
        val bandScale = 64f / (bandW * bandW)
        val streakGain = amt * 150f * (0.6f + 0.4f * osc(0.7, 0.9))
        val lut = streakLut

        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            val g0 = gy[0][y] * gain[0]
            val g1 = gy[1][y] * gain[1]
            val g2 = gy[2][y] * gain[2]
            val r0 = colR[0] * g0
            val r1 = colR[1] * g1
            val r2 = colR[2] * g2
            val q0 = colG[0] * g0
            val q1 = colG[1] * g1
            val q2 = colG[2] * g2
            val b0 = colB[0] * g0
            val b1 = colB[1] * g1
            val b2 = colB[2] * g2
            val projRow = y * sa - pos
            for (x in 0 until w) {
                val a0 = gx0[x]
                val a1 = gx1[x]
                val a2 = gx2[x]
                var lr = r0 * a0 + r1 * a1 + r2 * a2
                var lg = q0 * a0 + q1 * a1 + q2 * a2
                var lb = b0 * a0 + b1 * a1 + b2 * a2
                val d = projRow + x * ca
                val qi = (d * d * bandScale).toInt()
                if (qi < 512) {
                    val s = lut[qi] * streakGain
                    lr += s
                    lg += s * 0.88f
                    lb += s * 0.70f
                }
                val idx = row + x
                val p = src[idx]
                val pr = (p ushr 16) and 0xFF
                val pg = (p ushr 8) and 0xFF
                val pb = p and 0xFF
                val li = min(255, lr.toInt())
                val lgi = min(255, lg.toInt())
                val lbi = min(255, lb.toInt())
                val nr = pr + ((li * (255 - pr) * 257) ushr 16)
                val ng = pg + ((lgi * (255 - pg) * 257) ushr 16)
                val nb = pb + ((lbi * (255 - pb) * 257) ushr 16)
                out[idx] = (p and ALPHA) or (clamp255(nr) shl 16) or (clamp255(ng) shl 8) or clamp255(nb)
            }
        }
        return out
    }

    /** Particle count scaled by frame aspect so a 9:16 frame gets proportionally more than 1:1. */
    private fun aspectArea(w: Int, h: Int): Float {
        val minDim = min(w, h).toFloat()
        return (w / minDim) * (h / minDim)
    }

    private fun rain(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val total = w * h
        val out = IntArray(total)
        // Overcast grade: a little desaturated, darker and cooler.
        val desat = w256(0.32f * amt)
        val dark = 256 - (amt * 34f).toInt()
        val coolB = (amt * 12f).toInt()
        val coolR = (amt * 6f).toInt()
        for (i in 0 until total) {
            val p = src[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            val l = (77 * r + 150 * g + 29 * b) ushr 8
            val nr = clamp255(((((r shl 8) + (l - r) * desat) shr 8) * dark shr 8) - coolR)
            val ng = clamp255((((g shl 8) + (l - g) * desat) shr 8) * dark shr 8)
            val nb = clamp255(((((b shl 8) + (l - b) * desat) shr 8) * dark shr 8) + coolB)
            out[i] = (p and ALPHA) or (nr shl 16) or (ng shl 8) or nb
        }

        val minDim = min(w, h).toFloat()
        val count = ((180f + 520f * amt) * aspectArea(w, h)).toInt()
        val slant = 0.16f
        val thickBase = max(1f, minDim / 720f)
        val strength = 0.55f + 0.45f * amt
        for (i in 0 until count) {
            val z = hash01(i * 7919 + 17)
            val speedPx = minDim * (1.6f + 2.4f * z)
            val len = minDim * (0.03f + 0.07f * z) * (0.6f + 0.4f * amt)
            val span = h + len
            val y0 = hash01(i * 104729 + 3) * span
            val headY = ((y0 + t * speedPx) % span).toFloat()
            val tail = headY - len
            val x0 = hash01(i * 15485863 + 5) * (w + h * slant) - h * slant
            val a0 = (0.24f + 0.50f * z) * strength
            val thick = max(1, (thickBase * (0.8f + 1.2f * z) + 0.35f).toInt())
            val yStart = max(0, tail.toInt())
            val yEnd = min(h - 1, headY.toInt())
            if (yEnd < yStart) continue
            val invLen = 1f / len
            for (yy in yStart..yEnd) {
                val along = (yy - tail) * invLen
                if (along <= 0f) continue
                val a = a0 * along * along
                val xf = x0 + yy * slant
                val xi = floor(xf).toInt()
                val fx = xf - xi
                val aLeft = (a * (1f - fx) * 256f).toInt()
                val aRight = (a * fx * 256f).toInt()
                val row = yy * w
                if (xi >= 0 && xi < w) blendInto(out, row + xi, 206, 220, 240, aLeft)
                for (k in 1 until thick) {
                    val xk = xi + k
                    if (xk >= 0 && xk < w) blendInto(out, row + xk, 206, 220, 240, (a * 256f).toInt())
                }
                val xr = xi + thick
                if (xr >= 0 && xr < w) blendInto(out, row + xr, 206, 220, 240, aRight)
            }
        }
        return out
    }

    private val flakeLut: IntArray by lazy {
        IntArray(65) { i -> ((1f - i / 64f).pow(1.4f) * 256f).toInt() }
    }

    private fun snow(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val total = w * h
        val out = IntArray(total)
        // Winter haze: lifted, slightly cooler and less saturated.
        val lift = w256(0.08f * amt)
        val desat = w256(0.14f * amt)
        val coolB = (amt * 8f).toInt()
        for (i in 0 until total) {
            val p = src[i]
            var r = (p ushr 16) and 0xFF
            var g = (p ushr 8) and 0xFF
            var b = p and 0xFF
            val l = (77 * r + 150 * g + 29 * b) ushr 8
            r += ((l - r) * desat) shr 8
            g += ((l - g) * desat) shr 8
            b += ((l - b) * desat) shr 8
            r += ((236 - r) * lift) shr 8
            g += ((242 - g) * lift) shr 8
            b += ((252 - b) * lift) shr 8
            out[i] = (p and ALPHA) or (clamp255(r) shl 16) or (clamp255(g) shl 8) or clamp255(b + coolB)
        }

        val minDim = min(w, h).toFloat()
        val count = ((90f + 260f * amt) * aspectArea(w, h)).toInt()
        val lut = flakeLut
        val strength = 0.6f + 0.4f * amt
        for (i in 0 until count) {
            val z = hash01(i * 7919 + 11)
            val radius = max(1.1f, minDim * (0.002f + 0.011f * z * z))
            val fall = minDim * (0.05f + 0.17f * z)
            val swayA = minDim * (0.008f + 0.025f * z)
            val swayF = 0.6 + 0.9 * hash01(i * 31337 + 2)
            val phase = hash01(i * 92821 + 9) * 6.2831855
            val span = h + 2f * radius
            val cy = ((hash01(i * 104729 + 7) * span + t * fall) % span).toFloat() - radius
            var cx = (hash01(i * 15485863 + 1) * w + swayA * sin(t * swayF + phase)).toFloat()
            cx = ((cx % w) + w) % w
            val a0 = (0.35f + 0.6f * z) * strength
            val invR2 = 64f / (radius * radius)
            val x0 = max(0, floor(cx - radius).toInt())
            val x1 = min(w - 1, (cx + radius).toInt() + 1)
            val y0 = max(0, floor(cy - radius).toInt())
            val y1 = min(h - 1, (cy + radius).toInt() + 1)
            for (yy in y0..y1) {
                val dy = yy - cy
                val dy2 = dy * dy
                val row = yy * w
                for (xx in x0..x1) {
                    val dx = xx - cx
                    val qi = ((dx * dx + dy2) * invR2).toInt()
                    if (qi >= 64) continue
                    blendInto(out, row + xx, 248, 250, 255, (lut[qi] * a0).toInt())
                }
            }
        }
        return out
    }

    private val bokehLut: FloatArray by lazy {
        FloatArray(129) { i ->
            val q = i / 128f
            // Flat disc with a slightly brighter rim and a soft anti-aliased edge, like lens bokeh.
            val body = 0.72f + 0.28f * smooth(0.55f, 0.92f, q)
            body * (1f - smooth(0.86f, 1f, q))
        }
    }

    private fun bokeh(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val total = w * h
        val out = IntArray(total)
        val dim = 256 - (amt * 30f).toInt()
        for (i in 0 until total) {
            val p = src[i]
            out[i] = (p and ALPHA) or scaleRgb(p and RGB, dim)
        }
        val palette = intArrayOf(0xFFB450, 0xFF6E8C, 0xFFDC8C, 0x7CDCD2, 0xFFF0DC)
        val minDim = min(w, h).toFloat()
        val count = ((10f + 26f * amt) * aspectArea(w, h)).toInt()
        val lut = bokehLut
        for (i in 0 until count) {
            val hr = hash01(i * 7919 + 23)
            val radius = minDim * (0.025f + 0.055f * hr)
            val rise = minDim * (0.02f + 0.05f * hash01(i * 31337 + 4))
            val span = h + 2f * radius
            var cy = ((hash01(i * 104729 + 13) * span - t * rise) % span).toFloat()
            if (cy < 0f) cy += span
            cy -= radius
            val ph = hash01(i * 92821 + 5) * 6.2831855
            var cx = (hash01(i * 15485863 + 3) * w + minDim * 0.03f * sin(t * 0.5 + ph)).toFloat()
            cx = ((cx % w) + w) % w
            val twinkle = (0.65 + 0.35 * sin(t * (0.8 + hash01(i * 613 + 1)) + ph)).toFloat()
            val a0 = (0.22f + 0.26f * hash01(i * 7727 + 8)) * (0.5f + 0.5f * amt) * twinkle
            val c = palette[(hash01(i * 4099 + 6) * palette.size).toInt().coerceIn(0, palette.size - 1)]
            val cr = (c ushr 16) and 0xFF
            val cg = (c ushr 8) and 0xFF
            val cb = c and 0xFF
            val invR2 = 128f / (radius * radius)
            val x0 = max(0, floor(cx - radius).toInt())
            val x1 = min(w - 1, (cx + radius).toInt() + 1)
            val y0 = max(0, floor(cy - radius).toInt())
            val y1 = min(h - 1, (cy + radius).toInt() + 1)
            for (yy in y0..y1) {
                val dy = yy - cy
                val dy2 = dy * dy
                val row = yy * w
                for (xx in x0..x1) {
                    val dx = xx - cx
                    val qi = ((dx * dx + dy2) * invR2).toInt()
                    if (qi >= 128) continue
                    screenInto(out, row + xx, cr, cg, cb, (lut[qi] * a0 * 256f).toInt())
                }
            }
        }
        return out
    }

    private fun crt(src: IntArray, w: Int, h: Int, amt: Float, t: Double): IntArray {
        val k = 0.14f * amt
        val maxX = (w - 1).toFloat()
        val maxY = (h - 1).toFloat()
        val uT = FloatArray(w) { it / maxX * 2f - 1f }
        val vT = FloatArray(h) { it / maxY * 2f - 1f }
        // ~300 scanlines whatever the resolution, so preview and export share the same texture.
        val period = max(2f, h / 300f)
        val depth = 0.40f * amt
        val boost = 1f + 0.22f * amt
        val flick = 1f + 0.02f * amt * sin(t * 12.0).toFloat()
        val bandPos = ((t * 0.11) % 1.0 * 1.4 - 0.2).toFloat()
        val rowF = IntArray(h) { y ->
            val scan = 1f - depth * (0.5f + 0.5f * cos(TWO_PI * y / period))
            val d = (y / maxY - bandPos) / 0.06f
            val band = 0.10f * amt * exp(-d * d)
            (256f * scan * boost * flick * (1f + band)).toInt()
        }
        val maskLow = 256 - (70f * amt).toInt()
        val maskR = IntArray(w)
        val maskG = IntArray(w)
        val maskB = IntArray(w)
        for (x in 0 until w) {
            when ((x * 360 / w) % 3) {
                0 -> { maskR[x] = 256; maskG[x] = maskLow; maskB[x] = maskLow }
                1 -> { maskR[x] = maskLow; maskG[x] = 256; maskB[x] = maskLow }
                else -> { maskR[x] = maskLow; maskG[x] = maskLow; maskB[x] = 256 }
            }
        }
        val off = max(1, (w / 540f * 1.6f * amt + 0.5f).toInt())
        val halfX = maxX * 0.5f
        val halfY = maxY * 0.5f
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            val v = vT[y]
            val v2 = v * v
            val rf = rowF[y]
            for (x in 0 until w) {
                val idx = row + x
                val u = uT[x]
                val cu = u * (1f + k * v2)
                val cv = v * (1f + k * u * u)
                if (cu <= -1f || cu >= 1f || cv <= -1f || cv >= 1f) {
                    out[idx] = src[idx] and ALPHA
                    continue
                }
                val sx = (cu + 1f) * halfX
                val sy = (cv + 1f) * halfY
                val base = bilinear(src, w, h, sx, sy)
                val syi = (sy + 0.5f).toInt().coerceIn(0, h - 1) * w
                val sxi = (sx + 0.5f).toInt()
                val rr = (src[syi + (sxi - off).coerceIn(0, w - 1)] ushr 16) and 0xFF
                val bb = src[syi + (sxi + off).coerceIn(0, w - 1)] and 0xFF
                val gg = (base ushr 8) and 0xFF
                val mr = ((((rr + ((base ushr 16) and 0xFF)) shr 1) * maskR[x]) shr 8)
                val mg = ((gg * maskG[x]) shr 8)
                val mb = ((((bb + (base and 0xFF)) shr 1) * maskB[x]) shr 8)
                // Soft dark rim and rounded corners from the curved tube.
                val edge = (1f - cu * cu) * (1f - cv * cv) * 7f
                val ef = if (edge < 1f) (edge * 256f).toInt() else 256
                val s = (rf * ef) shr 8
                out[idx] = (src[idx] and ALPHA) or (clamp255((mr * s) shr 8) shl 16) or
                    (clamp255((mg * s) shr 8) shl 8) or clamp255((mb * s) shr 8)
            }
        }
        return out
    }

    private fun tiltShift(src: IntArray, w: Int, h: Int, amt: Float): IntArray {
        val minDim = min(w, h)
        val r = max(2, (minDim * 0.014f * (0.4f + 0.6f * amt) + 0.5f).toInt())
        val blur = boxBlurRgb(boxBlurRgb(src, w, h, r), w, h, r)
        val blurAmt = min(1f, amt * 1.5f)
        val maxY = (h - 1).coerceAtLeast(1).toFloat()
        val rowM = IntArray(h) { y ->
            val d = abs(y / maxY - 0.52f)
            w256(smooth(0.09f, 0.34f, d) * blurAmt)
        }
        // Toy look: punchier contrast and saturation.
        val contrast = IntArray(256) { v -> clamp255(((v - 128) * (1f + 0.18f * amt) + 128f).toInt()) }
        val satK = 256 + (140f * amt).toInt()
        val total = w * h
        val out = IntArray(total)
        for (y in 0 until h) {
            val row = y * w
            val mm = rowM[y]
            val inv = 256 - mm
            for (x in 0 until w) {
                val idx = row + x
                val p = src[idx]
                val q = blur[idx]
                val r0 = ((((p ushr 16) and 0xFF) * inv + ((q ushr 16) and 0xFF) * mm) ushr 8)
                val g0 = ((((p ushr 8) and 0xFF) * inv + ((q ushr 8) and 0xFF) * mm) ushr 8)
                val b0 = (((p and 0xFF) * inv + (q and 0xFF) * mm) ushr 8)
                val l = (77 * r0 + 150 * g0 + 29 * b0) ushr 8
                val nr = contrast[clamp255(l + (((r0 - l) * satK) shr 8))]
                val ng = contrast[clamp255(l + (((g0 - l) * satK) shr 8))]
                val nb = contrast[clamp255(l + (((b0 - l) * satK) shr 8))]
                out[idx] = (p and ALPHA) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        return out
    }
}
