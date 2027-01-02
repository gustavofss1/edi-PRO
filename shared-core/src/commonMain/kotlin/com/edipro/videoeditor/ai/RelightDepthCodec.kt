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

    private const val VIDEO_FRAME_PREFIX = "depth_"
    private const val VIDEO_FRAME_SUFFIX = ".png"

    /**
     * The map of the next analysed frame of a video (`.../depth_00041.png` -> `.../depth_00042.png`), or null for any
     * other name (a photo's `depth_photo.png`) or when the number would need another digit. The platforms use it to
     * rebuild legacy maps ahead while a video plays.
     */
    fun nextVideoFramePath(path: String): String? {
        val slash = max(path.lastIndexOf('/'), path.lastIndexOf('\\'))
        val name = path.substring(slash + 1)
        if (!name.startsWith(VIDEO_FRAME_PREFIX) || !name.endsWith(VIDEO_FRAME_SUFFIX)) return null
        val digits = name.substring(VIDEO_FRAME_PREFIX.length, name.length - VIDEO_FRAME_SUFFIX.length)
        if (digits.isEmpty() || digits.length > 9 || digits.any { it !in '0'..'9' }) return null
        val next = (digits.toInt() + 1).toString().padStart(digits.length, '0')
        if (next.length != digits.length) return null
        return path.substring(0, slash + 1) + VIDEO_FRAME_PREFIX + next + VIDEO_FRAME_SUFFIX
    }
}

/**
 * Rebuilds a legacy 8-bit gray depth map (analyses made before the 16-bit layout) so it renders smooth up close.
 *
 * The old analysis ran the depth model at a low resolution (322 px on the long side for video), box-blurred the
 * normalized depth with a 5x5 window and stored it in 8 bits. Both leave marks that the field builder turns into
 * visible faults up close:
 * - the 8-bit steps leave terraces on smooth surfaces: flat facets and hard lines on the skin;
 * - the blur turned every silhouette into a linear ramp about 5 texels wide; the builder spreads its silhouette seeds
 *   over the whole ramp and misplaces the near-side relief and the bevel.
 *
 * Two steps, in 8-bit code units:
 * 1. Dequantization: edge-aware recursive smoothing (a domain-transform filter that only couples neighbours whose
 *    codes differ by less than 3) whose result is put back inside each pixel's quantization bin (±0.5 code) after
 *    every pass. Smooth surfaces become smooth ramps; no value moves by more than half a code.
 * 2. Edge restoration, for large depth steps only (silhouettes). A pixel walks along its gradient in both directions
 *    until the profile levels off (a soft stop where a step falls below 25..12% of the steepest one) and measures the
 *    rise, the centroid and the variance of the gradient profile it crossed. A 5x5 box keeps the centroid of an edge
 *    and adds exactly 2 texel² to that variance in any direction, so the edge before the blur is known: same centre,
 *    variance minus 2. The profile is redrawn as a smoothstep of that variance plus the 0.5 texel² of the new
 *    analysis' [1,2,1] denoise, so a rebuilt silhouette is as crisp as a new one, not a 1-texel cliff. It is only
 *    done where the blur is the likely cause:
 *    - rises from 45 codes (fully from 75): the silhouettes the old render already treated as depth edges. Smaller
 *      steps (a thumb over the palm, folds) are left as they were, so no new outline appears inside the subject;
 *    - profiles at least as wide as the box (variance 1.5..1.9 and up: a narrower one cannot come from it), and less
 *      and less for wider ones (3..6: soft edges and rounded relief are not steepened);
 *    - profiles that level off on both sides within 9..11 texels (long slopes are left alone) and whose steps between
 *      4-neighbours all stay below 28..35% of the rise (a 5x5 box bounds every such step to a fifth of the local
 *      range, so a larger one is a crisp edge, which is kept).
 *
 * Every decision is a smoothstep, so the result is continuous in the input: the frames of a video, analysed one by
 * one, do not shimmer. Flat maps and maps of flat areas with crisp steps (3 codes or more) between them come back
 * unchanged, bit for bit. About 6-12 ms for a 182x322 video frame and 20-35 ms for a photo map of 518 texels on one
 * desktop core; each map is rebuilt once when it is read, then cached with its grid (the apps rebuild the next video
 * frame ahead, off the render thread).
 */
internal object LegacyDepthReconstruction {

    // Dequantization.
    private val SCHEDULE = floatArrayOf(3f, 1.5f)
    private const val ITERATIONS = 2
    private const val BIN_HALF = 0.5f
    private const val LINK_FULL = 1f
    private const val LINK_ZERO = 3f

    // Edge restoration.
    private const val SLOPE_MIN = 1f // codes per texel
    private const val SLOPE_FULL = 2f
    private const val WALK_STEPS = 7
    private const val TAIL_START = 0.25f // a walk ends where a step falls below 25..12% of the steepest one met
    private const val TAIL_FULL = 0.12f
    private const val TAIL_FLOOR = 0.3f // ... or below 0.4..0.3 codes
    private const val RISE_MIN = 45f
    private const val RISE_FULL = 75f
    private const val BOX_VARIANCE = 2f // texel², added by the old 5x5 box to any edge profile
    private const val TARGET_VARIANCE = 0.5f // texel², added by the new analysis' [1,2,1] denoise
    private const val NARROW_MIN = 1.5f
    private const val NARROW_FULL = 1.9f
    private const val WIDE_FULL = 3f
    private const val WIDE_MAX = 6f
    private const val LENGTH_FULL = 9f
    private const val LENGTH_MAX = 11f
    private const val STEP_FULL = 0.28f // a 4-neighbour step above 28..35% of the rise cannot come from the box
    private const val STEP_MAX = 0.35f
    private const val STRENGTH_FULL = 0.3f
    private const val MIN_VARIANCE = 1f / 12f // a 1-texel antialiased step
    private const val SMOOTHSTEP_VARIANCE = 20f // a smoothstep over width W has variance W² / 20

    /** [codes] are the 8-bit samples (0..255) of a `width x height` map; returns depth 0..1. */
    fun reconstruct(codes: FloatArray, width: Int, height: Int): FloatArray {
        val n = width * height
        require(width > 0 && height > 0 && codes.size >= n) { "Invalid depth grid" }
        val out = if (width < 3 || height < 3) {
            codes.copyOf(n)
        } else {
            restoreEdges(dequantize(codes, width, height), width, height)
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

    // ------------------------------------------------------------------ edge restoration

    internal fun restoreEdges(u: FloatArray, w: Int, h: Int, prune: Boolean = true): FloatArray {
        val n = w * h
        val out = u.copyOf(n)
        // A walk only counts rising steps and stays within WALK_STEPS texels, so its rise is at most the span of the
        // codes around the texel: where that span is below RISE_MIN the texel is left as it is, with no walk (the
        // same result, fewer walks).
        val spans = if (prune) blockSpans(u, w, h) else null
        val blocksPerRow = (w + SPAN_BLOCK - 1) / SPAN_BLOCK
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
        val up = FloatArray(WALK_RESULTS)
        val down = FloatArray(WALK_RESULTS)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (spans != null && spans[(y / SPAN_BLOCK) * blocksPerRow + x / SPAN_BLOCK] < RISE_MIN - SPAN_MARGIN) continue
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
                walk(u, step, w, h, x, y, nx, ny, -1f, g, down)
                val rise = up[RISE] + down[RISE]
                if (rise <= RISE_MIN) continue
                // A walk that never levels off is on a long slope, not on a blurred edge.
                val levelled = 1f - max(up[ALIVE], down[ALIVE])
                if (levelled <= 0f) continue
                val mean = (up[MOMENT1] + down[MOMENT1]) / rise
                val variance = (up[MOMENT2] + down[MOMENT2]) / rise - mean * mean
                val strength = smoothstep(RISE_MIN, RISE_FULL, rise) * smoothstep(WIDE_MAX, WIDE_FULL, variance)
                val crisp = max(step[i], max(up[CRISP], down[CRISP]))
                val weight = smoothstep(SLOPE_MIN, SLOPE_FULL, g) *
                    smoothstep(NARROW_MIN, NARROW_FULL, variance) *
                    smoothstep(LENGTH_MAX, LENGTH_FULL, up[EXTENT] + down[EXTENT]) *
                    smoothstep(STEP_MAX, STEP_FULL, crisp / rise) *
                    smoothstep(0f, STRENGTH_FULL, strength) *
                    levelled
                if (weight <= 0f) continue
                // The edge before the blur (variance minus the box's), drawn as the new analysis would have it.
                val target = max(variance - (BOX_VARIANCE - TARGET_VARIANCE) * strength, MIN_VARIANCE)
                val width = sqrt(SMOOTHSTEP_VARIANCE * target)
                val t = (0.5f - mean / width).coerceIn(0f, 1f)
                val v = u[i]
                val profile = v - down[RISE] + rise * t * t * (3f - 2f * t)
                out[i] = v + weight * (profile - v)
            }
        }
        return out
    }

    private const val SPAN_BLOCK = WALK_STEPS + 1 // texels: a walk stays within this block and its 8 neighbours
    private const val SPAN_MARGIN = 0.01f // codes, far above the rounding of a walk's sums

    /**
     * For each block of `SPAN_BLOCK²` texels, max minus min of [u] over the block and its 8 neighbours: never below
     * the span of the codes within SPAN_BLOCK texels of any texel of the block, where its walks sample.
     */
    private fun blockSpans(u: FloatArray, w: Int, h: Int): FloatArray {
        val bw = (w + SPAN_BLOCK - 1) / SPAN_BLOCK
        val bh = (h + SPAN_BLOCK - 1) / SPAN_BLOCK
        val hi = FloatArray(bw * bh) { Float.NEGATIVE_INFINITY }
        val lo = FloatArray(bw * bh) { Float.POSITIVE_INFINITY }
        for (y in 0 until h) {
            val row = (y / SPAN_BLOCK) * bw
            for (x in 0 until w) {
                val v = u[y * w + x]
                val k = row + x / SPAN_BLOCK
                if (v > hi[k]) hi[k] = v
                if (v < lo[k]) lo[k] = v
            }
        }
        val spans = FloatArray(bw * bh)
        for (by in 0 until bh) {
            for (bx in 0 until bw) {
                var top = Float.NEGATIVE_INFINITY
                var bottom = Float.POSITIVE_INFINITY
                for (yy in max(by - 1, 0)..min(by + 1, bh - 1)) {
                    for (xx in max(bx - 1, 0)..min(bx + 1, bw - 1)) {
                        top = max(top, hi[yy * bw + xx])
                        bottom = min(bottom, lo[yy * bw + xx])
                    }
                }
                spans[by * bw + bx] = top - bottom
            }
        }
        return spans
    }

    private const val RISE = 0
    private const val EXTENT = 1
    private const val MOMENT1 = 2
    private const val MOMENT2 = 3
    private const val ALIVE = 4
    private const val CRISP = 5
    private const val WALK_RESULTS = 6

    /**
     * Soft walk from (x, y) along `sign * n`, one texel per step, while the profile keeps rising: each step may be the
     * end (its rise falls below 25..12% of the steepest step met so far). Writes the rise met before the end, the
     * extent in texels, the first and second moments of the rise about (x, y) (each step counted at its middle,
     * signed along the gradient), the share of the walk still going after [WALK_STEPS] steps and the largest
     * 4-neighbour [step] met on the way (weighted by the share of the walk still going).
     */
    private fun walk(
        u: FloatArray, step: FloatArray, w: Int, h: Int, x: Int, y: Int, nx: Float, ny: Float, sign: Float, g: Float,
        res: FloatArray
    ) {
        var prev = u[y * w + x]
        var alive = 1f
        var rise = 0f
        var extent = 0f
        var m1 = 0f
        var m2 = 0f
        var crisp = 0f
        var steepest = g
        val sx = sign * nx
        val sy = sign * ny
        for (k in 1..WALK_STEPS) {
            val px = x + sx * k
            val py = y + sy * k
            val v = bilinear(u, w, h, px, py)
            val d = sign * (v - prev)
            if (d > steepest) steepest = d
            alive *= 1f - smoothstep(max(TAIL_START * steepest, TAIL_FLOOR + 0.1f), max(TAIL_FULL * steepest, TAIL_FLOOR), d)
            if (alive <= 0f) break
            crisp = max(crisp, alive * bilinear(step, w, h, px, py))
            val rising = alive * max(d, 0f)
            val s = sign * (k - 0.5f)
            rise += rising
            m1 += rising * s
            m2 += rising * s * s
            extent += alive
            prev = v
        }
        res[RISE] = rise
        res[EXTENT] = extent
        res[MOMENT1] = m1
        res[MOMENT2] = m2
        res[ALIVE] = max(alive, 0f)
        res[CRISP] = crisp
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
