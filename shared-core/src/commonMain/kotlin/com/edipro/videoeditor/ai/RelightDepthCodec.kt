package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 16-bit depth stored in an ordinary 8-bit RGB(A) PNG, so both platforms keep using their stock PNG encoders.
 *
 * Layout of every pixel: `R = high byte`, `G = low byte`, `B = high byte`, `A = 255`.
 * - New readers decode `(hi * 256 + lo) / 65535`.
 * - Legacy gray files (`R = G = B = v`) decode to `v * 257 / 65535`, which is exactly `v / 255`, so old projects keep
 *   their depth bit-for-bit.
 * - Old readers fed a new file still get the 8-bit high byte: the desktop reader used RED and the Android reader BLUE,
 *   and both channels hold the high byte.
 *
 * Never store depth as a real 16-bit PNG: Java's `TYPE_USHORT_GRAY` + `getRGB()` applies a gamma conversion and
 * Android may decode 16-bit PNGs as RGBA_F16.
 *
 * Readers of whole maps use the `...Grid` decoders: they judge the whole map, and a legacy 8-bit gray map (every pixel
 * has `R = G`) is rebuilt by [LegacyDepthReconstruction] before it reaches the field builder. Any other map decodes
 * exactly like [decodeArgb] / [decodePlanes].
 */
object RelightDepthCodec {

    /** Largest 16-bit code. 65535 = 255 * 257, which makes legacy gray decode exact. */
    const val MAX_CODE = 65535

    // Decoding divides (never multiplies by a rounded reciprocal): IEEE division is correctly rounded, so a legacy
    // gray value decodes to exactly the same Float as the old `v / 255f`.
    private const val MAX_CODE_F = 65535f

    /** Quantizes one normalized depth value (0..1, higher = closer) to a 16-bit code (round half up). */
    fun encode16(depth01: Float): Int {
        if (depth01.isNaN() || depth01 <= 0f) return 0
        if (depth01 >= 1f) return MAX_CODE
        return (depth01 * MAX_CODE + 0.5f).toInt().coerceIn(0, MAX_CODE)
    }

    /** Opaque ARGB pixel carrying [code] (0..65535) as `R = hi, G = lo, B = hi`. */
    fun codeToArgb(code: Int): Int {
        val c = code.coerceIn(0, MAX_CODE)
        val hi = c ushr 8
        val lo = c and 0xFF
        return (0xFF shl 24) or (hi shl 16) or (lo shl 8) or hi
    }

    /** Opaque ARGB pixel for one normalized depth value. */
    fun encodeArgbPixel(depth01: Float): Int = codeToArgb(encode16(depth01))

    /** Encodes a whole depth grid (row-major) into opaque ARGB pixels ready for an 8-bit RGBA PNG. */
    fun encodeToArgb(depth01: FloatArray): IntArray = IntArray(depth01.size) { encodeArgbPixel(depth01[it]) }

    /** 16-bit code stored in one pixel: high byte from RED, low byte from GREEN. */
    fun argbToCode(argb: Int): Int = (((argb ushr 16) and 0xFF) shl 8) or ((argb ushr 8) and 0xFF)

    /** Decodes one pixel to depth 0..1. A legacy gray pixel `v` decodes exactly to `v / 255`. */
    fun decodeArgbPixel(argb: Int): Float = argbToCode(argb) / MAX_CODE_F

    /** Decodes a whole ARGB grid (new 16-bit layout or legacy 8-bit gray) to depth 0..1. */
    fun decodeArgb(pixels: IntArray): FloatArray = FloatArray(pixels.size) { decodeArgbPixel(pixels[it]) }

    /**
     * Decodes separate channel planes, for readers that pull raster samples directly (no colour conversion).
     * [red] and [green] hold 0..255 samples; a missing [green] (true gray image) is treated as legacy gray.
     */
    fun decodePlanes(red: IntArray, green: IntArray?): FloatArray = FloatArray(red.size) { i ->
        val hi = red[i] and 0xFF
        val lo = if (green != null) green[i] and 0xFF else hi
        ((hi shl 8) or lo) / MAX_CODE_F
    }

    /** Depth from one 8-bit gray sample (legacy single-channel files). */
    fun decodeGray8(sample: Int): Float = ((sample and 0xFF) * 257) / MAX_CODE_F

    /** Depth from one true 16-bit gray sample, read straight from the raster (never through getRGB). */
    fun decodeGray16(sample: Int): Float = (sample and 0xFFFF) / MAX_CODE_F

    // ------------------------------------------------------------------ whole maps

    /**
     * True when the whole map is a legacy 8-bit gray map: every pixel has the same byte in RED and GREEN.
     *
     * The map is judged as a whole, never pixel by pixel: a new 16-bit map has many pixels whose two bytes match (flat
     * areas at code 0, or simply 1 in 256 of the others), but never all of them unless it is made only of codes
     * `v * 257`. Such a map is byte for byte a legacy file, and the reconstruction returns flat areas and 1-texel steps
     * unchanged, so it still decodes exactly.
     */
    fun isLegacyGray(pixels: IntArray, count: Int = pixels.size): Boolean {
        for (i in 0 until count) {
            val p = pixels[i]
            if (((p ushr 16) xor (p ushr 8)) and 0xFF != 0) return false
        }
        return true
    }

    /** [isLegacyGray] for separate RED / GREEN sample planes; a missing [green] plane is a gray image. */
    fun isLegacyGray(red: IntArray, green: IntArray?, count: Int = red.size): Boolean {
        if (green == null) return true
        for (i in 0 until count) if ((red[i] xor green[i]) and 0xFF != 0) return false
        return true
    }

    /**
     * Decodes a whole `width x height` ARGB depth map. New 16-bit maps decode exactly like [decodeArgb]; legacy 8-bit
     * gray maps ([isLegacyGray]) are rebuilt by [LegacyDepthReconstruction].
     */
    fun decodeArgbGrid(pixels: IntArray, width: Int, height: Int): FloatArray {
        val n = width * height
        require(width > 0 && height > 0 && pixels.size >= n) { "Invalid depth grid" }
        if (!isLegacyGray(pixels, n)) return decodeArgb(pixels)
        return LegacyDepthReconstruction.reconstruct(FloatArray(n) { ((pixels[it] ushr 16) and 0xFF).toFloat() }, width, height)
    }

    /** [decodeArgbGrid] for separate RED / GREEN sample planes (see [decodePlanes]). */
    fun decodePlanesGrid(red: IntArray, green: IntArray?, width: Int, height: Int): FloatArray {
        val n = width * height
        require(width > 0 && height > 0 && red.size >= n && (green == null || green.size >= n)) { "Invalid depth grid" }
        if (!isLegacyGray(red, green, n)) return decodePlanes(red, green)
        return LegacyDepthReconstruction.reconstruct(FloatArray(n) { (red[it] and 0xFF).toFloat() }, width, height)
    }

    /** Whole map of 8-bit gray samples: always a legacy map, rebuilt by [LegacyDepthReconstruction]. */
    fun decodeGray8Grid(samples: IntArray, width: Int, height: Int): FloatArray {
        val n = width * height
        require(width > 0 && height > 0 && samples.size >= n) { "Invalid depth grid" }
        return LegacyDepthReconstruction.reconstruct(FloatArray(n) { (samples[it] and 0xFF).toFloat() }, width, height)
    }
}

/**
 * Rebuilds a legacy 8-bit gray depth map (analyses made before the 16-bit layout) so it renders smooth up close.
 *
 * The old analysis ran the depth model at a low resolution (322 px on the long side for video), box-blurred the
 * normalized depth with a 5x5 window and stored it in 8 bits. Both leave marks that the field builder turns into
 * visible faults up close:
 * - the blur turned every silhouette into a linear ramp about 5 texels wide; the builder spreads its silhouette seeds
 *   over the whole ramp and misplaces the near-side relief and the bevel: flat facets on the skin and a dark line
 *   inside the outline. This is the main cause (the same map without the blur renders clean, at 8 or 16 bits);
 * - the 8-bit steps leave terraces on smooth surfaces.
 *
 * Two steps, in 8-bit code units:
 * 1. Dequantization: edge-aware recursive smoothing (a domain-transform filter that only couples neighbours whose
 *    codes differ by less than 3) whose result is put back inside each pixel's quantization bin (±0.5 code) after
 *    every pass. Smooth surfaces become smooth ramps; no value moves by more than half a code.
 * 2. Ramp compression: a pixel on a blurred silhouette walks along its gradient in both directions until the slope
 *    falls away (a soft stop), which gives the plateau values on each side, and is remapped to a 1-texel antialiased
 *    step at the middle of the ramp, the position of the edge before the blur. Only ramps with the blur's signature are
 *    touched: a rise of 12..24 codes or more, 3..8.5 texels from plateau to plateau, and no step between 4-neighbours
 *    on the way above 28..35% of the rise (the 5x5 box bounds every such step to a fifth of the local range, so a
 *    larger one is a crisp edge). Long slopes, crisp steps and small relief are left alone.
 *
 * Every decision is a smoothstep, so the result is continuous in the input: the frames of a video, analysed one by
 * one, do not shimmer. Flat maps and maps of flat areas with crisp steps (3 codes or more) between them come back
 * unchanged, bit for bit.
 * About 10 ms for a 182x322 video frame and 30-35 ms for a 392x518 photo on one core; each map is rebuilt once when
 * it is read and then cached with its grid.
 */
internal object LegacyDepthReconstruction {

    // Dequantization.
    private val SCHEDULE = floatArrayOf(3f, 1.5f)
    private const val ITERATIONS = 2
    private const val BIN_HALF = 0.5f
    private const val LINK_FULL = 1f
    private const val LINK_ZERO = 3f

    // Ramp compression.
    private const val SLOPE_MIN = 1f
    private const val SLOPE_FULL = 2f
    private const val WALK_STEPS = 7
    private const val END_START = 0.45f
    private const val END_FULL = 0.2f
    private const val RISE_MIN = 12f
    private const val RISE_FULL = 24f
    private const val LENGTH_MIN = 3f
    private const val LENGTH_FULL = 4f
    private const val LENGTH_LONG = 6.5f
    private const val LENGTH_MAX = 8.5f
    private const val STEP_FULL = 0.28f
    private const val STEP_MAX = 0.35f

    /** [codes] are the 8-bit samples (0..255) of a `width x height` map; returns depth 0..1. */
    fun reconstruct(codes: FloatArray, width: Int, height: Int): FloatArray {
        val n = width * height
        require(width > 0 && height > 0 && codes.size >= n) { "Invalid depth grid" }
        val out = if (width < 3 || height < 3) {
            codes.copyOf(n)
        } else {
            compressRamps(dequantize(codes, width, height), width, height)
        }
        for (i in 0 until n) out[i] = (out[i] / 255f).coerceIn(0f, 1f)
        return out
    }

    // ------------------------------------------------------------------ dequantization

    internal fun dequantize(q: FloatArray, w: Int, h: Int): FloatArray {
        val n = w * h
        val linkH = FloatArray(n) // (x - 1, y) -> (x, y); column 0 unused
        val linkV = FloatArray(n) // (x, y - 1) -> (x, y); row 0 unused
        for (y in 0 until h) {
            val row = y * w
            for (x in 1 until w) linkH[row + x] = link(q[row + x] - q[row + x - 1])
            if (y > 0) for (x in 0 until w) linkV[row + x] = link(q[row + x] - q[row - w + x])
        }
        val u = q.copyOf(n)
        val denom = sqrt(4.0.pow(ITERATIONS) - 1.0)
        for (sigma in SCHEDULE) {
            for (it in 0 until ITERATIONS) {
                val s = sigma * sqrt(3.0) * 2.0.pow(ITERATIONS - it - 1) / denom
                val a = exp(-sqrt(2.0) / s).toFloat()
                smoothRows(u, linkH, a, w, h)
                smoothColumns(u, linkV, a, w, h)
            }
            for (i in 0 until n) u[i] = u[i].coerceIn(q[i] - BIN_HALF, q[i] + BIN_HALF)
        }
        return u
    }

    /** 1 for codes up to one apart (quantization steps), exactly 0 from [LINK_ZERO] codes on (real relief, edges). */
    private fun link(delta: Float): Float = 1f - smoothstep(LINK_FULL, LINK_ZERO, if (delta < 0f) -delta else delta)

    private fun smoothRows(u: FloatArray, link: FloatArray, a: Float, w: Int, h: Int) {
        for (y in 0 until h) {
            val row = y * w
            for (x in 1 until w) {
                val i = row + x
                u[i] += a * link[i] * (u[i - 1] - u[i])
            }
            for (x in w - 2 downTo 0) {
                val i = row + x
                u[i] += a * link[i + 1] * (u[i + 1] - u[i])
            }
        }
    }

    private fun smoothColumns(u: FloatArray, link: FloatArray, a: Float, w: Int, h: Int) {
        for (y in 1 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                u[i] += a * link[i] * (u[i - w] - u[i])
            }
        }
        for (y in h - 2 downTo 0) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                u[i] += a * link[i + w] * (u[i + w] - u[i])
            }
        }
    }

    // ------------------------------------------------------------------ ramp compression

    internal fun compressRamps(u: FloatArray, w: Int, h: Int): FloatArray {
        val n = w * h
        val out = u.copyOf(n)
        // Largest step between each texel and its 4-neighbours.
        val step = FloatArray(n)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val v = u[i]
                var s = 0f
                if (x > 0) s = max(s, abs(v - u[i - 1]))
                if (x < w - 1) s = max(s, abs(v - u[i + 1]))
                if (y > 0) s = max(s, abs(v - u[i - w]))
                if (y < h - 1) s = max(s, abs(v - u[i + w]))
                step[i] = s
            }
        }
        val up = FloatArray(4)
        val down = FloatArray(4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val gx = when (x) {
                    0 -> u[i + 1] - u[i]
                    w - 1 -> u[i] - u[i - 1]
                    else -> 0.5f * (u[i + 1] - u[i - 1])
                }
                val gy = when (y) {
                    0 -> u[i + w] - u[i]
                    h - 1 -> u[i] - u[i - w]
                    else -> 0.5f * (u[i + w] - u[i - w])
                }
                val g = sqrt(gx * gx + gy * gy)
                if (g <= SLOPE_MIN) continue
                val nx = gx / g
                val ny = gy / g
                walk(u, step, w, h, x, y, nx, ny, 1f, g, up)
                if (up[1] >= LENGTH_MAX) continue // a slope, not a blurred step: the weight below would be 0
                walk(u, step, w, h, x, y, nx, ny, -1f, g, down)
                val high = up[0]
                val low = down[0]
                val rise = high - low
                if (rise <= RISE_MIN) continue
                val length = up[1] + down[1]
                val steepest = max(up[2], down[2])
                val crisp = max(step[i], max(up[3], down[3]))
                val weight = smoothstep(SLOPE_MIN, SLOPE_FULL, g) *
                    smoothstep(RISE_MIN, RISE_FULL, rise) *
                    smoothstep(LENGTH_MIN, LENGTH_FULL, length) *
                    smoothstep(LENGTH_MAX, LENGTH_LONG, length) *
                    smoothstep(STEP_MAX, STEP_FULL, crisp / rise)
                if (weight <= 0f) continue
                val v = u[i]
                // Signed distance (texels) from the middle of the ramp, then the area of the pixel past the edge.
                val t = (0.5f + (v - 0.5f * (low + high)) / steepest).coerceIn(0f, 1f)
                val sharp = low + (high - low) * t
                out[i] = v + weight * (sharp - v)
            }
        }
        return out
    }

    /**
     * Soft walk from (x, y) along `sign * n`, one texel per step. Each step may be where the ramp ends (its rise falls
     * below 45..20% of the steepest step met so far); writes the expected plateau value past the end, the expected
     * ramp extent in texels (a walk that never ends counts as [WALK_STEPS] + 2), the steepest step and the largest
     * 4-neighbour [step] met before the end. The last two are weighted by the share of the walk still on the ramp, so
     * that a walk that only just ends does not jump to a steeper step further on.
     */
    private fun walk(
        u: FloatArray, step: FloatArray, w: Int, h: Int, x: Int, y: Int, nx: Float, ny: Float, sign: Float, g: Float,
        res: FloatArray
    ) {
        var prev = u[y * w + x]
        var alive = 1f
        var value = 0f
        var extent = 0f
        var steepest = g // drives the end test
        var reach = g // steepest step on the ramp
        var crisp = 0f
        val sx = sign * nx
        val sy = sign * ny
        for (k in 1..WALK_STEPS) {
            val px = x + sx * k
            val py = y + sy * k
            val v = bilinear(u, w, h, px, py)
            crisp = max(crisp, alive * bilinear(step, w, h, px, py))
            val d = sign * (v - prev)
            if (d > steepest) steepest = d
            reach = max(reach, alive * d)
            val p = alive * smoothstep(END_START * steepest, END_FULL * steepest, d)
            value += p * v
            extent += p * (k - 1)
            alive -= p
            prev = v
            if (alive <= 0f) break
        }
        if (alive > 0f) {
            value += alive * prev
            extent += alive * (WALK_STEPS + 2)
        }
        res[0] = value
        res[1] = extent
        res[2] = reach
        res[3] = crisp
    }

    private fun bilinear(u: FloatArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val x = fx.coerceIn(0f, (w - 1).toFloat())
        val y = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = min(x.toInt(), w - 2)
        val y0 = min(y.toInt(), h - 2)
        val tx = x - x0
        val ty = y - y0
        val i = y0 * w + x0
        val top = u[i] + tx * (u[i + 1] - u[i])
        val bottom = u[i + w] + tx * (u[i + w + 1] - u[i + w])
        return top + ty * (bottom - top)
    }

    /** Hermite smoothstep from [e0] to [e1]; [e1] may be below [e0] for a falling step. */
    private fun smoothstep(e0: Float, e1: Float, v: Float): Float {
        val t = ((v - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
