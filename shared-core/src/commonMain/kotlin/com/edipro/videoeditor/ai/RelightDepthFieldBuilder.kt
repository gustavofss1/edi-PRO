package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Builds a [RelightDepthField] from a low-resolution AI depth grid and the image it belongs to.
 *
 * Pipeline (all at the working resolution, which is the image size capped by `maxWorkingLongSide`):
 * 1. Centre-aligned bilinear upsampling of the depth grid.
 * 2. Guided filter with the image luma as guide: the depth snaps to the real silhouettes of the picture instead of the
 *    staircase of the low-res grid. This crisp depth drives light distances and the foreground / blur masks.
 * 3. Edge-aware smoothing (domain-transform recursive filter guided by the crisp depth): removes model noise, ViT patch
 *    seams and 8-bit terraces from the interior relief without mixing the person with the background.
 * 4. Interior relief: robust slopes of the smoothed depth, lightly blurred, with the legacy per-axis gain (horizontal
 *    slopes per image width, vertical slopes per image height, like the original per-texel normals) and a soft limit,
 *    so only silhouettes can turn a normal sideways.
 * 5. Silhouettes: every pixel next to a depth step of at least [SILHOUETTE_STEP] on its far side is a seed; an exact
 *    Euclidean distance transform gives each pixel its nearest seed. On the near side the surface is rounded off with a
 *    quarter-circle bevel of radius [BEVEL_RADIUS] (in image heights), so rim and side lights wrap around the person in
 *    a thin line that fades inwards. On the far side (the background next to the person) the relief is flattened, so
 *    background and full-scene lights never paint a halo around the silhouette.
 *
 * Every size is resolution independent (texels of the AI map, or fractions of the image height), so a 560-px preview
 * and a 1080x1920 export look the same. The work can be spread over threads with a [RelightParallelFor]; the result is
 * identical with or without it.
 */
internal object RelightDepthFieldBuilder {

    /** Camera-facing mid depth used by flat fields. */
    const val FLAT_DEPTH = 0.5f

    private const val FLAT_FIELD_LONG_SIDE = 16
    private const val GUIDE_RADIUS_TEXELS = 1.0f
    private const val GUIDE_EPS = 1e-3f
    private const val RELIEF_SMOOTH_TEXELS = 2.0f
    private const val RELIEF_RANGE_SIGMA = 0.05f
    private const val RELIEF_SMOOTH_ITERATIONS = 3
    private const val GRADIENT_STEP_TAU = 0.02f
    private const val SLOPE_POST_SIGMA_PX = 1.2f

    /** Normal tilt per unit of depth slope (depth01 per image width / height). Matches the legacy relief gain. */
    const val RELIEF_GAIN = 0.30f

    /**
     * Interior slopes steeper than this (depth01 per image height) are softly limited: the AI relief of a face or a body
     * stays well below it, only the ramps the model leaves at silhouettes get there, and those are handled by the bevel.
     */
    private const val RELIEF_SLOPE_LIMIT = 3.5f

    /** Smallest depth step (depth01) treated as a silhouette: an occlusion edge, not relief. */
    const val SILHOUETTE_STEP = 0.08f

    /** A pixel is a far-side seed when a pixel this close (in depth texels) is at least [SILHOUETTE_STEP] nearer. */
    private const val SEED_RADIUS_TEXELS = 1.6f

    /** Radius of the rounded silhouette bevel, as a fraction of the image height. */
    const val BEVEL_RADIUS = 0.0065f

    /** Largest bevel tilt (|n_xy| / n_z) right at the silhouette. */
    private const val BEVEL_MAX_TILT = 6f

    /** The background keeps flat normals up to this distance (in depth texels) from the nearest silhouette seed. */
    private const val FAR_FLAT_TEXELS = 5f


    private const val CHUNKS = 16

    /** Depth differences below this are noise (16-bit depth steps are 1.5e-5); used to flush tiny floats. */
    private const val DEPTH_EPSILON = 1e-6f

    /** Tilts below this are treated as 0 (keeps subnormal floats out of the normals). */
    private const val TILT_EPSILON = 1e-6f
    private const val MIN_PARALLEL_PIXELS = 48 * 1024

    fun flat(width: Int, height: Int): RelightDepthField {
        val w = max(1, width)
        val h = max(1, height)
        val long = max(w, h)
        val s = min(1f, FLAT_FIELD_LONG_SIDE.toFloat() / long)
        val fw = max(1, (w * s).roundToInt())
        val fh = max(1, (h * s).roundToInt())
        val n = fw * fh
        val depth = FloatArray(n) { FLAT_DEPTH }
        val normals = FloatArray(n * 3)
        for (i in 0 until n) normals[i * 3 + 2] = 1f
        return RelightDepthField(fw, fh, depth, normals)
    }

    fun build(
        depth01: FloatArray,
        depthW: Int,
        depthH: Int,
        guidePixels: IntArray?,
        width: Int,
        height: Int,
        reliefStrength: Float,
        maxWorkingLongSide: Int,
        parallel: RelightParallelFor? = null
    ): RelightDepthField {
        val w = max(1, width)
        val h = max(1, height)
        val dW = max(1, depthW)
        val dH = max(1, depthH)
        if (depth01.size < dW * dH) return flat(w, h)
        val par = parallel

        // 1. Working resolution.
        val cap = max(1, maxWorkingLongSide)
        val long = max(w, h)
        val fw: Int
        val fh: Int
        if (long <= cap) {
            fw = w
            fh = h
        } else {
            val s = cap.toFloat() / long
            fw = max(1, (w * s).roundToInt())
            fh = max(1, (h * s).roundToInt())
        }
        val n = fw * fh

        val safeDepth = FloatArray(dW * dH)
        for (i in 0 until dW * dH) {
            val v = depth01[i]
            safeDepth[i] = if (v.isNaN()) 0f else v.coerceIn(0f, 1f)
        }
        val up = resample(safeDepth, dW, dH, fw, fh, par)

        // Working pixels per depth texel (geometric mean of both axes).
        val texel = sqrt((fw.toFloat() / dW) * (fh.toFloat() / dH)).coerceAtLeast(0.05f)

        // 2. Guided upsampling -> crisp depth.
        val guide = if (guidePixels != null && guidePixels.size >= w * h) workingLuma(guidePixels, w, h, fw, fh, par) else null
        val crisp: FloatArray = if (guide != null && n > 1) {
            val r = max(1, (GUIDE_RADIUS_TEXELS * texel).roundToInt())
            fastGuidedFilter(guide, up, fw, fh, r, GUIDE_EPS, par).also { q ->
                // Clamp, and flush values below the 16-bit depth step to 0: long runs of tiny values would otherwise
                // decay into subnormal floats, which are ~100x slower on every later pass (and in the renderer).
                for (i in 0 until n) {
                    val v = q[i]
                    q[i] = if (v <= DEPTH_EPSILON) 0f else if (v >= 1f) 1f else v
                }
            }
        } else {
            up
        }

        // 3. Edge-aware smoothing of the relief. When the working grid has at least two pixels per depth texel the
        //    smoothing runs at half resolution (no detail is lost: it is still finer than the AI map) and is upsampled.
        val relief: FloatArray = if (fw >= 2 * dW && fh >= 2 * dH && fw >= 64 && fh >= 64) {
            val hw = (fw + 1) / 2
            val hh = (fh + 1) / 2
            val half = resample(crisp, fw, fh, hw, hh, par)
            val smoothHalf = domainTransformSmooth(
                half, hw, hh, max(0.75f, RELIEF_SMOOTH_TEXELS * texel * 0.5f), RELIEF_RANGE_SIGMA, RELIEF_SMOOTH_ITERATIONS, par
            )
            resample(smoothHalf, hw, hh, fw, fh, par)
        } else {
            domainTransformSmooth(crisp, fw, fh, max(0.75f, RELIEF_SMOOTH_TEXELS * texel), RELIEF_RANGE_SIGMA, RELIEF_SMOOTH_ITERATIONS, par)
        }

        // 4. Interior relief slopes.
        val gx = FloatArray(n)
        val gy = FloatArray(n)
        robustGradient(relief, fw, fh, GRADIENT_STEP_TAU, gx, gy, par)
        val sgx = gaussianBlur(gx, fw, fh, SLOPE_POST_SIGMA_PX, par)
        val sgy = gaussianBlur(gy, fw, fh, SLOPE_POST_SIGMA_PX, par)

        // 5. Silhouettes: far-side seeds and the nearest seed of every pixel.
        val seedRadius = max(1, (SEED_RADIUS_TEXELS * texel).roundToInt())
        val seeds = silhouetteSeeds(crisp, fw, fh, seedRadius, SILHOUETTE_STEP, par)
        val dist2 = FloatArray(n)
        val nearest = IntArray(n)
        nearestSeedTransform(seeds, fw, fh, dist2, nearest, par)

        // 6. Combine the interior relief with the silhouette bevel and the far-side cleanup.
        val relief01 = reliefStrength.coerceIn(0.15f, 3.0f)
        val gainX = RELIEF_GAIN * relief01 * fw
        val gainY = RELIEF_GAIN * relief01 * fh
        val tiltLimit = RELIEF_GAIN * relief01 * RELIEF_SLOPE_LIMIT
        val invLimit2 = 1f / (tiltLimit * tiltLimit)
        val reliefX = FloatArray(n)
        val reliefY = FloatArray(n)
        forRanges(fh, par, n) { y0, y1 ->
            for (i in y0 * fw until y1 * fw) {
                var rx = gainX * sgx[i]
                var ry = gainY * sgy[i]
                if (abs(rx) < TILT_EPSILON) rx = 0f
                if (abs(ry) < TILT_EPSILON) ry = 0f
                val m2 = rx * rx + ry * ry
                if (m2 > 0f) {
                    // Soft limit |t| -> tiltLimit: (1 + (|t| / limit)^4)^(-1/4), ~identity below the limit.
                    val q = m2 * invLimit2
                    val f = 1f / sqrt(sqrt(1f + q * q))
                    rx *= f
                    ry *= f
                }
                reliefX[i] = rx
                reliefY[i] = ry
            }
        }

        val bevelRadius = max(1.25f, BEVEL_RADIUS * fh)
        val farRadius = max(3f, FAR_FLAT_TEXELS * texel)
        val nearReach = max(bevelRadius, farRadius)
        val reach = max(nearReach, bevelRadius + 2f)
        val reach2 = reach * reach
        val bevelGain = sqrt(relief01)
        val halfStep = SILHOUETTE_STEP * 0.5f
        val tiltX = FloatArray(n)
        val tiltY = FloatArray(n)
        val bevelX = FloatArray(n)
        val bevelY = FloatArray(n)
        val nearMask = FloatArray(n)
        forRanges(fh, par, n) { y0, y1 ->
            for (y in y0 until y1) {
                val row = y * fw
                for (x in 0 until fw) {
                    val i = row + x
                    var rx = reliefX[i]
                    var ry = reliefY[i]
                    val d2 = dist2[i]
                    if (d2 < reach2) {
                        val s = nearest[i]
                        val sx = s % fw
                        val sy = s / fw
                        val d = sqrt(d2)
                        val step = crisp[i] - crisp[s]
                        if (step > halfStep) {
                            // Near side of a silhouette. The ramp the model leaves at the outline (and its smoothing)
                            // bent the first pixels inside it: continue the interior relief from a clean sample further
                            // in, then round the edge off with the bevel.
                            val edge = smoothstep(halfStep, SILHOUETTE_STEP * 1.5f, step)
                            val invD = 1f / max(d, 1e-3f)
                            val ux = (x - sx) * invD
                            val uy = (y - sy) * invD
                            if (d < nearReach) {
                                val qi = cleanSample(crisp, dist2, fw, fh, sx, sy, ux, uy, nearReach, crisp[s], halfStep, true)
                                val ex = if (qi >= 0) reliefX[qi] else 0f
                                val ey = if (qi >= 0) reliefY[qi] else 0f
                                val wOwn = smoothstep(0.5f * nearReach, nearReach, d)
                                val cx = ex + (rx - ex) * wOwn
                                val cy = ey + (ry - ey) * wOwn
                                rx += (cx - rx) * edge
                                ry += (cy - ry) * edge
                            }
                            if (d < bevelRadius + 0.5f) {
                                val t = ((d - 0.5f) / bevelRadius).coerceIn(0f, 1f)
                                val mag = min(BEVEL_MAX_TILT, bevelGain * quarterCircleTilt(t)) * edge
                                bevelX[i] = mag * ux
                                bevelY[i] = mag * uy
                            }
                            if (d < bevelRadius + 2f) nearMask[i] = 1f
                        } else if (d < farRadius) {
                            // Far side (or a seed): the ramp the model leaves at the outline bent the background next to
                            // the person. Continue the background's own relief from just outside that band instead.
                            var ux: Float
                            var uy: Float
                            if (d >= 0.5f) {
                                ux = (x - sx) / d
                                uy = (y - sy) / d
                            } else {
                                // A seed: head away from the near side (down the depth gradient).
                                val xl = if (x > 0) i - 1 else i
                                val xr = if (x < fw - 1) i + 1 else i
                                val yu = if (y > 0) i - fw else i
                                val yd = if (y < fh - 1) i + fw else i
                                ux = crisp[xl] - crisp[xr]
                                uy = crisp[yu] - crisp[yd]
                                val len = sqrt(ux * ux + uy * uy)
                                if (len > 1e-6f) {
                                    ux /= len
                                    uy /= len
                                } else {
                                    ux = 0f
                                    uy = 0f
                                }
                            }
                            var ex = 0f
                            var ey = 0f
                            if (ux != 0f || uy != 0f) {
                                val qi = cleanSample(crisp, dist2, fw, fh, sx, sy, ux, uy, farRadius, crisp[s], halfStep, false)
                                if (qi >= 0) {
                                    ex = reliefX[qi]
                                    ey = reliefY[qi]
                                }
                            }
                            val wOwn = smoothstep(0.5f * farRadius, farRadius, d)
                            rx = ex + (rx - ex) * wOwn
                            ry = ey + (ry - ey) * wOwn
                        }
                    }
                    tiltX[i] = rx
                    tiltY[i] = ry
                }
            }
        }

        // Smooth the bevel directions a little on the near side only (normalised convolution: no bleed outwards) and
        // add them to the relief tilt.
        addSmoothedBevel(bevelX, bevelY, nearMask, fw, fh, tiltX, tiltY, par)

        val normals = FloatArray(n * 3)
        forRanges(fh, par, n) { y0, y1 ->
            for (i in y0 * fw until y1 * fw) {
                var tx = tiltX[i]
                var ty = tiltY[i]
                if (abs(tx) < TILT_EPSILON) tx = 0f
                if (abs(ty) < TILT_EPSILON) ty = 0f
                val nx = -tx
                val ny = -ty
                val invLen = 1f / sqrt(nx * nx + ny * ny + 1f)
                val b = i * 3
                normals[b] = nx * invLen
                normals[b + 1] = ny * invLen
                normals[b + 2] = invLen
            }
        }
        return RelightDepthField(fw, fh, crisp, normals)
    }

    /**
     * Adds the bevel tilt ([bx], [by]), smoothed with a 5-tap binomial kernel (sigma 1 px) as a normalised convolution
     * over the near-side [mask], to [tiltX] / [tiltY] at the masked pixels. Only rows and columns around the mask are
     * touched, so the cost follows the length of the silhouettes, not the frame size.
     */
    private fun addSmoothedBevel(
        bx: FloatArray,
        by: FloatArray,
        mask: FloatArray,
        w: Int,
        h: Int,
        tiltX: FloatArray,
        tiltY: FloatArray,
        par: RelightParallelFor?
    ) {
        val n = w * h
        val hx = FloatArray(n)
        val hy = FloatArray(n)
        val hm = FloatArray(n)
        // Horizontal pass, only inside the masked extent of each row (plus the kernel reach).
        forRanges(h, par, n) { y0, y1 ->
            for (y in y0 until y1) {
                val row = y * w
                var first = -1
                var last = -1
                for (x in 0 until w) {
                    if (mask[row + x] > 0f) {
                        if (first < 0) first = x
                        last = x
                    }
                }
                if (first < 0) continue
                for (x in max(0, first - 2)..min(w - 1, last + 2)) {
                    var sx = 0f
                    var sy = 0f
                    var sm = 0f
                    for (k in -2..2) {
                        val xx = x + k
                        if (xx < 0 || xx >= w) continue
                        val j = row + xx
                        val m = mask[j]
                        if (m <= 0f) continue
                        val wt = BINOMIAL5[k + 2] * m
                        sx += wt * bx[j]
                        sy += wt * by[j]
                        sm += wt
                    }
                    hx[row + x] = sx
                    hy[row + x] = sy
                    hm[row + x] = sm
                }
            }
        }
        // Vertical pass at the masked pixels only.
        forRanges(h, par, n) { y0, y1 ->
            for (y in y0 until y1) {
                val row = y * w
                for (x in 0 until w) {
                    val i = row + x
                    if (mask[i] <= 0f) continue
                    var sx = 0f
                    var sy = 0f
                    var sm = 0f
                    for (k in -2..2) {
                        val yy = y + k
                        if (yy < 0 || yy >= h) continue
                        val j = yy * w + x
                        val wt = BINOMIAL5[k + 2]
                        sx += wt * hx[j]
                        sy += wt * hy[j]
                        sm += wt * hm[j]
                    }
                    if (sm > 1e-4f) {
                        val inv = 1f / sm
                        tiltX[i] += sx * inv
                        tiltY[i] += sy * inv
                    }
                }
            }
        }
    }

    private val BINOMIAL5 = floatArrayOf(1f / 16f, 4f / 16f, 6f / 16f, 4f / 16f, 1f / 16f)

    /**
     * Index of the pixel [dist] px from the seed ([sx], [sy]) along the unit direction ([ux], [uy]) when it is a clean
     * sample of the same side of that silhouette (far enough from every seed, and on the near side when [near], on the
     * far side otherwise), or -1.
     */
    private fun cleanSample(
        crisp: FloatArray,
        dist2: FloatArray,
        fw: Int,
        fh: Int,
        sx: Int,
        sy: Int,
        ux: Float,
        uy: Float,
        dist: Float,
        seedDepth: Float,
        halfStep: Float,
        near: Boolean
    ): Int {
        val qx = (sx + ux * dist).roundToInt()
        val qy = (sy + uy * dist).roundToInt()
        if (qx < 0 || qx >= fw || qy < 0 || qy >= fh) return -1
        val qi = qy * fw + qx
        if (dist2[qi] < 0.5625f * dist * dist) return -1
        val above = crisp[qi] - seedDepth > halfStep
        return if (above == near) qi else -1
    }

    /**
     * Tilt |n_xy| / n_z of a quarter-circle rounded edge at normalised distance [t] from the silhouette (0 = on the
     * silhouette, 1 = one bevel radius inside, where the surface faces the camera again).
     */
    internal fun quarterCircleTilt(t: Float): Float {
        if (t >= 1f) return 0f
        val u = 1f - t.coerceAtLeast(0f)
        val nz2 = 1f - u * u
        return if (nz2 <= 1e-6f) BEVEL_MAX_TILT else u / sqrt(nz2)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = edge1 - edge0
        if (abs(span) < 1e-6f) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // ------------------------------------------------------------------------------------------------ parallel helpers

    /** Splits `0 until count` into contiguous ranges and runs them on [par] (inline when there is little [work]). */
    private inline fun forRanges(count: Int, par: RelightParallelFor?, work: Int, crossinline body: (Int, Int) -> Unit) {
        if (count <= 0) return
        if (par == null || work < MIN_PARALLEL_PIXELS || count < 2) {
            body(0, count)
            return
        }
        // About one task per 24k pixels (task hand-off costs more than it saves on small frames), at most [CHUNKS].
        val tasks = min(min(CHUNKS, count), max(2, work / (MIN_PARALLEL_PIXELS / 2)))
        par.run(tasks) { t ->
            val a = (count.toLong() * t / tasks).toInt()
            val b = (count.toLong() * (t + 1) / tasks).toInt()
            if (b > a) body(a, b)
        }
    }

    // ------------------------------------------------------------------------------------------------ resampling

    /** Centre-aligned resample (bilinear when enlarging an axis, area average when shrinking it). */
    private fun resample(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int, par: RelightParallelFor?): FloatArray {
        if (dw == sw && dh == sh) return src.copyOf(sw * sh)
        val rows: FloatArray = if (dw == sw) {
            src
        } else {
            val out = FloatArray(dw * sh)
            val taps = RelightDepthOps.AxisTaps.build(sw, dw)
            forRanges(sh, par, dw * sh) { y0, y1 ->
                for (y in y0 until y1) {
                    val sRow = y * sw
                    val dRow = y * dw
                    for (x in 0 until dw) {
                        var acc = 0f
                        for (k in taps.start[x] until taps.start[x + 1]) acc += src[sRow + taps.index[k]] * taps.weight[k]
                        out[dRow + x] = acc
                    }
                }
            }
            out
        }
        if (dh == sh) return if (rows === src) src.copyOf(sw * sh) else rows
        val out = FloatArray(dw * dh)
        val taps = RelightDepthOps.AxisTaps.build(sh, dh)
        forRanges(dh, par, dw * dh) { y0, y1 ->
            for (y in y0 until y1) {
                val dRow = y * dw
                for (k in taps.start[y] until taps.start[y + 1]) {
                    val sRow = taps.index[k] * dw
                    val wt = taps.weight[k]
                    for (x in 0 until dw) out[dRow + x] += rows[sRow + x] * wt
                }
            }
        }
        return out
    }

    /** Luma (0..1, attenuated by alpha so cutout edges act as edges) at the working size, area-averaged. */
    private fun workingLuma(pixels: IntArray, w: Int, h: Int, fw: Int, fh: Int, par: RelightParallelFor?): FloatArray {
        val luma = FloatArray(w * h)
        val k = 1f / (255f * 255f)
        forRanges(h, par, w * h) { y0, y1 ->
            for (i in y0 * w until y1 * w) {
                val c = pixels[i]
                val a = (c ushr 24) and 0xFF
                val y = 0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)
                luma[i] = y * a * k
            }
        }
        return if (fw == w && fh == h) luma else resample(luma, w, h, fw, fh, par)
    }

    // ------------------------------------------------------------------------------------------------ filters

    /** Box mean with truncated windows (each output divides by the number of samples actually covered). */
    private fun boxMean(src: FloatArray, w: Int, h: Int, r: Int, par: RelightParallelFor?): FloatArray {
        val n = w * h
        if (r <= 0 || n <= 1) return src.copyOf(n)
        val tmp = FloatArray(n)
        val invCountX = FloatArray(w) { x -> 1f / (min(x + r, w - 1) - max(x - r, 0) + 1) }
        forRanges(h, par, n) { y0, y1 ->
            for (y in y0 until y1) {
                val row = y * w
                var acc = 0f
                val initEnd = min(r, w - 1)
                for (k in 0..initEnd) acc += src[row + k]
                for (x in 0 until w) {
                    tmp[row + x] = acc * invCountX[x]
                    val add = x + r + 1
                    if (add < w) acc += src[row + add]
                    val rem = x - r
                    if (rem >= 0) acc -= src[row + rem]
                }
            }
        }
        val out = FloatArray(n)
        forRanges(w, par, n) { x0, x1 ->
            val col = FloatArray(x1 - x0)
            val initEnd = min(r, h - 1)
            for (k in 0..initEnd) {
                val row = k * w
                for (x in x0 until x1) col[x - x0] += tmp[row + x]
            }
            for (y in 0 until h) {
                val inv = 1f / (min(y + r, h - 1) - max(y - r, 0) + 1)
                val row = y * w
                for (x in x0 until x1) out[row + x] = col[x - x0] * inv
                val add = y + r + 1
                val rem = y - r
                if (add < h && rem >= 0) {
                    val ar = add * w
                    val rr = rem * w
                    for (x in x0 until x1) col[x - x0] += tmp[ar + x] - tmp[rr + x]
                } else if (add < h) {
                    val ar = add * w
                    for (x in x0 until x1) col[x - x0] += tmp[ar + x]
                } else if (rem >= 0) {
                    val rr = rem * w
                    for (x in x0 until x1) col[x - x0] -= tmp[rr + x]
                }
            }
        }
        return out
    }

    /** Gaussian approximation by three box passes ("boxes for gauss"). */
    fun gaussianBlur(src: FloatArray, w: Int, h: Int, sigma: Float, par: RelightParallelFor? = null): FloatArray {
        if (sigma < 0.5f || w * h <= 1) return src.copyOf(w * h)
        val nBoxes = 3
        val wIdeal = sqrt(12.0 * sigma * sigma / nBoxes + 1.0)
        var wl = floor(wIdeal).toInt()
        if (wl % 2 == 0) wl--
        wl = max(1, wl)
        val wu = wl + 2
        val mIdeal = (12.0 * sigma * sigma - nBoxes * wl * wl - 4.0 * nBoxes * wl - 3.0 * nBoxes) / (-4.0 * wl - 4.0)
        val m = mIdeal.roundToInt()
        var out = src
        for (i in 0 until nBoxes) {
            val r = if (i < m) (wl - 1) / 2 else (wu - 1) / 2
            if (r > 0) out = boxMean(out, w, h, r, par)
        }
        return if (out === src) src.copyOf(w * h) else out
    }

    /** He et al. guided filter: q = mean(a) * I + mean(b). */
    private fun guidedFilter(guide: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float, par: RelightParallelFor?): FloatArray {
        val n = w * h
        val meanI = boxMean(guide, w, h, r, par)
        val meanP = boxMean(p, w, h, r, par)
        val prod = FloatArray(n)
        for (i in 0 until n) prod[i] = guide[i] * p[i]
        val meanIp = boxMean(prod, w, h, r, par)
        for (i in 0 until n) prod[i] = guide[i] * guide[i]
        val meanII = boxMean(prod, w, h, r, par)
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val mi = meanI[i]
            val cov = meanIp[i] - mi * meanP[i]
            val varI = (meanII[i] - mi * mi).coerceAtLeast(0f)
            val ai = cov / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * mi
        }
        val meanA = boxMean(a, w, h, r, par)
        val meanB = boxMean(b, w, h, r, par)
        val q = FloatArray(n)
        for (i in 0 until n) q[i] = meanA[i] * guide[i] + meanB[i]
        return q
    }

    /**
     * Fast guided filter (He & Sun 2015): the linear coefficients are estimated at half resolution and upsampled,
     * which is ~4x cheaper and visually identical for the radii used here. Falls back to the full-resolution filter
     * for small images or radii.
     */
    private fun fastGuidedFilter(guide: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float, par: RelightParallelFor?): FloatArray {
        if (r < 2 || w < 64 || h < 64) return guidedFilter(guide, p, w, h, r, eps, par)
        val lw = (w + 1) / 2
        val lh = (h + 1) / 2
        val lowI = resample(guide, w, h, lw, lh, par)
        val lowP = resample(p, w, h, lw, lh, par)
        val lr = max(1, (r + 1) / 2)
        val ln = lw * lh
        val meanI = boxMean(lowI, lw, lh, lr, par)
        val meanP = boxMean(lowP, lw, lh, lr, par)
        val prod = FloatArray(ln)
        for (i in 0 until ln) prod[i] = lowI[i] * lowP[i]
        val meanIp = boxMean(prod, lw, lh, lr, par)
        for (i in 0 until ln) prod[i] = lowI[i] * lowI[i]
        val meanII = boxMean(prod, lw, lh, lr, par)
        val a = FloatArray(ln)
        val b = FloatArray(ln)
        for (i in 0 until ln) {
            val mi = meanI[i]
            val cov = meanIp[i] - mi * meanP[i]
            val varI = (meanII[i] - mi * mi).coerceAtLeast(0f)
            val ai = cov / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * mi
        }
        val meanA = resample(boxMean(a, lw, lh, lr, par), lw, lh, w, h, par)
        val meanB = resample(boxMean(b, lw, lh, lr, par), lw, lh, w, h, par)
        val n = w * h
        val q = FloatArray(n)
        forRanges(h, par, n) { y0, y1 ->
            for (i in y0 * w until y1 * w) q[i] = meanA[i] * guide[i] + meanB[i]
        }
        return q
    }

    /**
     * Domain-transform recursive filter (Gastal & Oliveira 2011) of [src] guided by itself: smooths with spatial sigma
     * [sigmaS] (px) but stops at depth changes much larger than [sigmaR].
     */
    private fun domainTransformSmooth(
        src: FloatArray,
        w: Int,
        h: Int,
        sigmaS: Float,
        sigmaR: Float,
        iterations: Int,
        par: RelightParallelFor?
    ): FloatArray {
        val n = w * h
        // Filter (value + 1) and subtract it at the end: the recursive decay towards 0 over long flat runs (the sky is
        // often exactly 0) would otherwise produce subnormal floats, which are very slow. Depth keeps ~1e-7 precision.
        val j = FloatArray(n)
        for (i in 0 until n) j[i] = src[i] + 1f
        if (n <= 1) {
            for (i in 0 until n) j[i] -= 1f
            return j
        }
        val ratio = sigmaS / sigmaR
        val lutSize = 4096
        val maxIdx = lutSize
        // Quantized |difference| to the previous sample along x / y (index 0 = first sample of the line).
        val idxH = IntArray(n)
        val idxV = IntArray(n)
        forRanges(h, par, n) { y0, y1 ->
            for (y in y0 until y1) {
                val row = y * w
                for (x in 1 until w) {
                    val i = row + x
                    idxH[i] = min(maxIdx, (abs(src[i] - src[i - 1]) * lutSize + 0.5f).toInt())
                }
                if (y > 0) {
                    for (x in 0 until w) {
                        val i = row + x
                        idxV[i] = min(maxIdx, (abs(src[i] - src[i - w]) * lutSize + 0.5f).toInt())
                    }
                }
            }
        }
        val lut = FloatArray(lutSize + 1)
        val denom = sqrt(4.0.pow(iterations) - 1.0)
        for (it in 0 until iterations) {
            val sigmaH = sigmaS * sqrt(3.0) * 2.0.pow(iterations - it - 1) / denom
            val lnA = -sqrt(2.0) / sigmaH
            for (k in 0..lutSize) {
                lut[k] = exp(lnA * (1.0 + ratio * (k.toDouble() / lutSize))).toFloat()
            }
            if (w > 1) {
                forRanges(h, par, n) { y0, y1 ->
                    for (y in y0 until y1) {
                        val row = y * w
                        var prev = j[row]
                        for (x in 1 until w) {
                            val i = row + x
                            val cur = j[i]
                            val v = cur + lut[idxH[i]] * (prev - cur)
                            j[i] = v
                            prev = v
                        }
                        var next = j[row + w - 1]
                        for (x in w - 2 downTo 0) {
                            val i = row + x
                            val cur = j[i]
                            val v = cur + lut[idxH[i + 1]] * (next - cur)
                            j[i] = v
                            next = v
                        }
                    }
                }
            }
            if (h > 1) {
                forRanges(w, par, n) { x0, x1 ->
                    for (y in 1 until h) {
                        val row = y * w
                        val prevRow = row - w
                        for (x in x0 until x1) {
                            val i = row + x
                            j[i] += lut[idxV[i]] * (j[prevRow + x] - j[i])
                        }
                    }
                    for (y in h - 2 downTo 0) {
                        val row = y * w
                        val nextRow = row + w
                        for (x in x0 until x1) {
                            val i = row + x
                            j[i] += lut[idxV[nextRow + x]] * (j[nextRow + x] - j[i])
                        }
                    }
                }
            }
        }
        forRanges(h, par, n) { y0, y1 ->
            for (i in y0 * w until y1 * w) j[i] -= 1f
        }
        return j
    }

    /** Central slopes, but a difference much larger than [tau] (a depth step) gets almost no weight. */
    private fun robustGradient(d: FloatArray, w: Int, h: Int, tau: Float, gx: FloatArray, gy: FloatArray, par: RelightParallelFor?) {
        val invTau2 = 1f / (tau * tau)
        forRanges(h, par, w * h) { y0, y1 ->
            val f = FloatArray(max(1, w - 1))
            val wf = FloatArray(max(1, w - 1))
            for (y in y0 until y1) {
                val row = y * w
                // Along x: forward difference f[x] = d[x+1] - d[x] with robust weight wf[x], shared by x and x+1.
                if (w > 1) {
                    for (x in 0 until w - 1) {
                        val diff = d[row + x + 1] - d[row + x]
                        val q = 1f / (1f + diff * diff * invTau2)
                        f[x] = diff
                        wf[x] = q * q
                    }
                    gx[row] = f[0] * wf[0]
                    for (x in 1 until w - 1) {
                        val wm = wf[x - 1]
                        val wp = wf[x]
                        gx[row + x] = (wm * f[x - 1] + wp * f[x]) / (wm + wp)
                    }
                    gx[row + w - 1] = f[w - 2] * wf[w - 2]
                } else {
                    gx[row] = 0f
                }
                // Along y: the same with the rows above and below.
                if (h > 1) {
                    for (x in 0 until w) {
                        val i = row + x
                        var sum = 0f
                        var wsum = 0f
                        var single = 0f
                        if (y > 0) {
                            val diff = d[i] - d[i - w]
                            val q = 1f / (1f + diff * diff * invTau2)
                            val wt = q * q
                            sum += wt * diff
                            wsum += wt
                            single = diff * wt
                        }
                        if (y < h - 1) {
                            val diff = d[i + w] - d[i]
                            val q = 1f / (1f + diff * diff * invTau2)
                            val wt = q * q
                            sum += wt * diff
                            wsum += wt
                            single = diff * wt
                        }
                        gy[i] = if (y > 0 && y < h - 1) sum / wsum else single
                    }
                } else {
                    for (x in 0 until w) gy[row + x] = 0f
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ silhouettes

    /**
     * Far-side seeds: pixels that have a pixel at least [step] nearer within a square of radius [radius] and lie on the
     * lower half of that local depth range. Those are the background side of occlusion edges (the person's outline, an
     * arm over the body), never smooth relief; on the soft ramps the model leaves where the picture has little
     * contrast, only the far half of the ramp becomes a seed, so the silhouette sits in the middle of the ramp.
     */
    private fun silhouetteSeeds(d: FloatArray, w: Int, h: Int, radius: Int, step: Float, par: RelightParallelFor?): BooleanArray {
        val n = w * h
        val window = 2 * radius + 1
        var span = 1
        while (span * 2 <= window) span *= 2
        // Local max / min over the (2r+1)^2 square, separably. Each axis uses a sparse table: after the doubling passes
        // t[i] covers [i, i + span - 1], and two overlapping spans cover any window of at least `span` samples (shorter,
        // border-truncated windows are scanned directly).
        val rowMax = FloatArray(n)
        val rowMin = FloatArray(n)
        forRanges(h, par, n) { y0, y1 ->
            val tMax = FloatArray(w)
            val tMin = FloatArray(w)
            for (y in y0 until y1) {
                val row = y * w
                d.copyInto(tMax, 0, row, row + w)
                d.copyInto(tMin, 0, row, row + w)
                var s = 1
                while (s < span) {
                    for (x in 0 until w) {
                        val j = min(x + s, w - 1)
                        if (tMax[j] > tMax[x]) tMax[x] = tMax[j]
                        if (tMin[j] < tMin[x]) tMin[x] = tMin[j]
                    }
                    s *= 2
                }
                for (x in 0 until w) {
                    val a = max(0, x - radius)
                    val b = min(w - 1, x + radius)
                    var hi: Float
                    var lo: Float
                    if (b - a + 1 >= span) {
                        val c = b - span + 1
                        hi = if (tMax[c] > tMax[a]) tMax[c] else tMax[a]
                        lo = if (tMin[c] < tMin[a]) tMin[c] else tMin[a]
                    } else {
                        hi = d[row + a]
                        lo = hi
                        for (k in a + 1..b) {
                            val v = d[row + k]
                            if (v > hi) hi = v
                            if (v < lo) lo = v
                        }
                    }
                    rowMax[row + x] = hi
                    rowMin[row + x] = lo
                }
            }
        }
        val colMax = rowMax.copyOf()
        val colMin = rowMin.copyOf()
        forRanges(w, par, n) { x0, x1 ->
            var s = 1
            while (s < span) {
                for (y in 0 until h) {
                    val row = y * w
                    val next = min(y + s, h - 1) * w
                    for (x in x0 until x1) {
                        val i = row + x
                        val vMax = colMax[next + x]
                        if (vMax > colMax[i]) colMax[i] = vMax
                        val vMin = colMin[next + x]
                        if (vMin < colMin[i]) colMin[i] = vMin
                    }
                }
                s *= 2
            }
        }
        val seeds = BooleanArray(n)
        forRanges(h, par, n) { y0, y1 ->
            for (y in y0 until y1) {
                val a = max(0, y - radius)
                val b = min(h - 1, y + radius)
                val row = y * w
                val full = b - a + 1 >= span
                val ra = a * w
                val rc = (b - span + 1) * w
                for (x in 0 until w) {
                    var hi: Float
                    var lo: Float
                    if (full) {
                        hi = colMax[ra + x]
                        val h2 = colMax[rc + x]
                        if (h2 > hi) hi = h2
                        lo = colMin[ra + x]
                        val l2 = colMin[rc + x]
                        if (l2 < lo) lo = l2
                    } else {
                        hi = rowMax[ra + x]
                        lo = rowMin[ra + x]
                        for (k in a + 1..b) {
                            val vh = rowMax[k * w + x]
                            val vl = rowMin[k * w + x]
                            if (vh > hi) hi = vh
                            if (vl < lo) lo = vl
                        }
                    }
                    val v = d[row + x]
                    seeds[row + x] = hi - v > step && v <= 0.5f * (hi + lo)
                }
            }
        }
        return seeds
    }

    /**
     * Exact Euclidean distance transform (Felzenszwalb & Huttenlocher) to the nearest `true` of [seeds]: writes the
     * squared distance to [dist2] and the index of that seed to [nearest] (`+inf` / -1 when there is no seed at all).
     */
    private fun nearestSeedTransform(
        seeds: BooleanArray,
        w: Int,
        h: Int,
        dist2: FloatArray,
        nearest: IntArray,
        par: RelightParallelFor?
    ) {
        val n = w * h
        val inf = Float.POSITIVE_INFINITY
        // Pass 1, per column (processed row by row in column strips): squared distance to the nearest seed above or
        // below, and the row of that seed.
        val g = FloatArray(n)
        val gRow = IntArray(n)
        forRanges(w, par, n) { x0, x1 ->
            val last = IntArray(x1 - x0) { -1 }
            for (y in 0 until h) {
                val row = y * w
                for (x in x0 until x1) {
                    val i = row + x
                    if (seeds[i]) last[x - x0] = y
                    val l = last[x - x0]
                    if (l >= 0) {
                        val dy = (y - l).toFloat()
                        g[i] = dy * dy
                        gRow[i] = l
                    } else {
                        g[i] = inf
                        gRow[i] = -1
                    }
                }
            }
            last.fill(-1)
            for (y in h - 1 downTo 0) {
                val row = y * w
                for (x in x0 until x1) {
                    val i = row + x
                    if (seeds[i]) last[x - x0] = y
                    val l = last[x - x0]
                    if (l >= 0) {
                        val dy = (l - y).toFloat()
                        val dd = dy * dy
                        if (dd < g[i]) {
                            g[i] = dd
                            gRow[i] = l
                        }
                    }
                }
            }
        }
        // Pass 2, per row: lower envelope of the parabolas (x - p)^2 + g[p].
        forRanges(h, par, n) { y0, y1 ->
            val v = IntArray(w)
            val z = FloatArray(w + 1)
            for (y in y0 until y1) {
                val row = y * w
                var k = -1
                for (q in 0 until w) {
                    val fq = g[row + q]
                    if (fq == inf) continue
                    val qf = q.toFloat()
                    if (k < 0) {
                        k = 0
                        v[0] = q
                        z[0] = -inf
                        z[1] = inf
                        continue
                    }
                    var s: Float
                    while (true) {
                        val p = v[k]
                        val pf = p.toFloat()
                        s = ((fq + qf * qf) - (g[row + p] + pf * pf)) / (2f * (qf - pf))
                        if (s <= z[k]) k-- else break
                    }
                    k++
                    v[k] = q
                    z[k] = s
                    z[k + 1] = inf
                }
                if (k < 0) {
                    for (q in 0 until w) {
                        dist2[row + q] = inf
                        nearest[row + q] = -1
                    }
                    continue
                }
                var j = 0
                for (q in 0 until w) {
                    val qf = q.toFloat()
                    while (z[j + 1] < qf) j++
                    val p = v[j]
                    val dx = (q - p).toFloat()
                    dist2[row + q] = dx * dx + g[row + p]
                    nearest[row + q] = gRow[row + p] * w + p
                }
            }
        }
    }
}
