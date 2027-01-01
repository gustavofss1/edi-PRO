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
 *    seams and 8-bit terraces from the relief without mixing the person with the background.
 * 4. Robust gradients (a depth step never counts as a slope) plus a rounded "bevel" on the near side of every depth
 *    edge, so rim and side lights wrap around the person while the background next to it stays flat (no halo).
 * 5. A light blur of the slope field, then normals with the relief measured in image-height units: the look does not
 *    depend on the depth-grid size (322 or 518) nor on the working resolution.
 *
 * Filter sizes are expressed in depth texels (the information scale of the AI map) and converted to working pixels.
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
    private const val BEVEL_TEXELS = 2.0f
    private const val BEVEL_ONSET = 0.03f
    private const val SLOPE_POST_SIGMA_PX = 1.2f

    /** Normal tilt per unit of depth slope (depth01 per image height). Matches the legacy vertical relief gain. */
    const val RELIEF_GAIN = 0.30f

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
        maxWorkingLongSide: Int
    ): RelightDepthField {
        val w = max(1, width)
        val h = max(1, height)
        val dW = max(1, depthW)
        val dH = max(1, depthH)
        if (depth01.size < dW * dH) return flat(w, h)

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
        val up = RelightDepthOps.resampleFloatGrid(safeDepth, dW, dH, fw, fh)

        // Working pixels per depth texel (geometric mean of both axes).
        val texel = sqrt((fw.toFloat() / dW) * (fh.toFloat() / dH)).coerceAtLeast(0.05f)

        // 2. Guided upsampling -> crisp depth.
        val guide = if (guidePixels != null && guidePixels.size >= w * h) workingLuma(guidePixels, w, h, fw, fh) else null
        val crisp: FloatArray = if (guide != null && n > 1) {
            val r = max(1, (GUIDE_RADIUS_TEXELS * texel).roundToInt())
            fastGuidedFilter(guide, up, fw, fh, r, GUIDE_EPS).also { q ->
                for (i in 0 until n) q[i] = q[i].coerceIn(0f, 1f)
            }
        } else {
            up
        }

        // 3. Edge-aware smoothing of the relief. When the working grid has at least two pixels per depth texel the
        //    smoothing runs at half resolution (no detail is lost: it is still finer than the AI map) and is upsampled.
        val relief: FloatArray = if (fw >= 2 * dW && fh >= 2 * dH && fw >= 64 && fh >= 64) {
            val hw = (fw + 1) / 2
            val hh = (fh + 1) / 2
            val half = RelightDepthOps.resampleFloatGrid(crisp, fw, fh, hw, hh)
            val smoothHalf = domainTransformSmooth(
                half, hw, hh, max(0.75f, RELIEF_SMOOTH_TEXELS * texel * 0.5f), RELIEF_RANGE_SIGMA, RELIEF_SMOOTH_ITERATIONS
            )
            RelightDepthOps.resampleFloatGrid(smoothHalf, hw, hh, fw, fh)
        } else {
            domainTransformSmooth(crisp, fw, fh, max(0.75f, RELIEF_SMOOTH_TEXELS * texel), RELIEF_RANGE_SIGMA, RELIEF_SMOOTH_ITERATIONS)
        }

        // 4. Robust slopes + near-side bevel.
        val gx = FloatArray(n)
        val gy = FloatArray(n)
        robustGradient(relief, fw, fh, GRADIENT_STEP_TAU, gx, gy)
        val bevel = gaussianBlur(crisp, fw, fh, max(0.75f, BEVEL_TEXELS * texel))
        addNearSideBevel(crisp, bevel, fw, fh, gx, gy)

        // 5. Light blur of the slopes, then normals in image-height units.
        val sgx = gaussianBlur(gx, fw, fh, SLOPE_POST_SIGMA_PX)
        val sgy = gaussianBlur(gy, fw, fh, SLOPE_POST_SIGMA_PX)
        val gain = RELIEF_GAIN * reliefStrength.coerceIn(0.15f, 3.0f) * fh
        val normals = FloatArray(n * 3)
        for (i in 0 until n) {
            val nx = -sgx[i] * gain
            val ny = -sgy[i] * gain
            val inv = 1f / sqrt(nx * nx + ny * ny + 1f)
            val b = i * 3
            normals[b] = nx * inv
            normals[b + 1] = ny * inv
            normals[b + 2] = inv
        }
        return RelightDepthField(fw, fh, crisp, normals)
    }

    /** Luma (0..1, attenuated by alpha so cutout edges act as edges) at the working size, area-averaged. */
    private fun workingLuma(pixels: IntArray, w: Int, h: Int, fw: Int, fh: Int): FloatArray {
        val luma = FloatArray(w * h)
        val k = 1f / (255f * 255f)
        for (i in 0 until w * h) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            val y = 0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)
            luma[i] = y * a * k
        }
        return if (fw == w && fh == h) luma else RelightDepthOps.resampleFloatGrid(luma, w, h, fw, fh)
    }

    /** Box mean with truncated windows (each output divides by the number of samples actually covered). */
    private fun boxMean(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val n = w * h
        if (r <= 0 || n <= 1) return src.copyOf(n)
        val tmp = FloatArray(n)
        val invCountX = FloatArray(w) { x -> 1f / (min(x + r, w - 1) - max(x - r, 0) + 1) }
        for (y in 0 until h) {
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
        val out = FloatArray(n)
        val col = FloatArray(w)
        val initEnd = min(r, h - 1)
        for (k in 0..initEnd) {
            val row = k * w
            for (x in 0 until w) col[x] += tmp[row + x]
        }
        for (y in 0 until h) {
            val inv = 1f / (min(y + r, h - 1) - max(y - r, 0) + 1)
            val row = y * w
            for (x in 0 until w) out[row + x] = col[x] * inv
            val add = y + r + 1
            val rem = y - r
            if (add < h && rem >= 0) {
                val ar = add * w
                val rr = rem * w
                for (x in 0 until w) col[x] += tmp[ar + x] - tmp[rr + x]
            } else if (add < h) {
                val ar = add * w
                for (x in 0 until w) col[x] += tmp[ar + x]
            } else if (rem >= 0) {
                val rr = rem * w
                for (x in 0 until w) col[x] -= tmp[rr + x]
            }
        }
        return out
    }

    /** Gaussian approximation by three box passes ("boxes for gauss"). */
    fun gaussianBlur(src: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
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
            out = boxMean(out, w, h, r)
        }
        return if (out === src) src.copyOf(w * h) else out
    }

    /** He et al. guided filter: q = mean(a) * I + mean(b). */
    private fun guidedFilter(guide: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = w * h
        val meanI = boxMean(guide, w, h, r)
        val meanP = boxMean(p, w, h, r)
        val prod = FloatArray(n)
        for (i in 0 until n) prod[i] = guide[i] * p[i]
        val meanIp = boxMean(prod, w, h, r)
        for (i in 0 until n) prod[i] = guide[i] * guide[i]
        val meanII = boxMean(prod, w, h, r)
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
        val meanA = boxMean(a, w, h, r)
        val meanB = boxMean(b, w, h, r)
        val q = FloatArray(n)
        for (i in 0 until n) q[i] = meanA[i] * guide[i] + meanB[i]
        return q
    }

    /**
     * Fast guided filter (He & Sun 2015): the linear coefficients are estimated at half resolution and upsampled,
     * which is ~4x cheaper and visually identical for the radii used here. Falls back to the full-resolution filter
     * for small images or radii.
     */
    private fun fastGuidedFilter(guide: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        if (r < 2 || w < 64 || h < 64) return guidedFilter(guide, p, w, h, r, eps)
        val lw = (w + 1) / 2
        val lh = (h + 1) / 2
        val lowI = RelightDepthOps.resampleFloatGrid(guide, w, h, lw, lh)
        val lowP = RelightDepthOps.resampleFloatGrid(p, w, h, lw, lh)
        val lr = max(1, (r + 1) / 2)
        val ln = lw * lh
        val meanI = boxMean(lowI, lw, lh, lr)
        val meanP = boxMean(lowP, lw, lh, lr)
        val prod = FloatArray(ln)
        for (i in 0 until ln) prod[i] = lowI[i] * lowP[i]
        val meanIp = boxMean(prod, lw, lh, lr)
        for (i in 0 until ln) prod[i] = lowI[i] * lowI[i]
        val meanII = boxMean(prod, lw, lh, lr)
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
        val meanA = RelightDepthOps.resampleFloatGrid(boxMean(a, lw, lh, lr), lw, lh, w, h)
        val meanB = RelightDepthOps.resampleFloatGrid(boxMean(b, lw, lh, lr), lw, lh, w, h)
        val n = w * h
        val q = FloatArray(n)
        for (i in 0 until n) q[i] = meanA[i] * guide[i] + meanB[i]
        return q
    }

    /**
     * Domain-transform recursive filter (Gastal & Oliveira 2011) of [src] guided by itself: smooths with spatial sigma
     * [sigmaS] (px) but stops at depth changes much larger than [sigmaR].
     */
    private fun domainTransformSmooth(src: FloatArray, w: Int, h: Int, sigmaS: Float, sigmaR: Float, iterations: Int): FloatArray {
        val n = w * h
        val j = src.copyOf(n)
        if (n <= 1) return j
        val ratio = sigmaS / sigmaR
        val lutSize = 4096
        val maxIdx = lutSize
        // Quantized |difference| to the previous sample along x / y (index 0 = first sample of the line).
        val idxH = IntArray(n)
        val idxV = IntArray(n)
        for (y in 0 until h) {
            val row = y * w
            for (x in 1 until w) {
                val i = row + x
                idxH[i] = min(maxIdx, (abs(src[i] - src[i - 1]) * lutSize + 0.5f).toInt())
            }
        }
        for (y in 1 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                idxV[i] = min(maxIdx, (abs(src[i] - src[i - w]) * lutSize + 0.5f).toInt())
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
                for (y in 0 until h) {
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
            if (h > 1) {
                for (y in 1 until h) {
                    val row = y * w
                    val prevRow = row - w
                    for (x in 0 until w) {
                        val i = row + x
                        j[i] += lut[idxV[i]] * (j[prevRow + x] - j[i])
                    }
                }
                for (y in h - 2 downTo 0) {
                    val row = y * w
                    val nextRow = row + w
                    for (x in 0 until w) {
                        val i = row + x
                        j[i] += lut[idxV[nextRow + x]] * (j[nextRow + x] - j[i])
                    }
                }
            }
        }
        return j
    }

    /** Central slopes, but a difference much larger than [tau] (a depth step) gets almost no weight. */
    private fun robustGradient(d: FloatArray, w: Int, h: Int, tau: Float, gx: FloatArray, gy: FloatArray) {
        val invTau2 = 1f / (tau * tau)
        // Along x: forward difference f[x] = d[x+1] - d[x] with robust weight wf[x], shared by pixels x and x+1.
        if (w > 1) {
            val f = FloatArray(w - 1)
            val wf = FloatArray(w - 1)
            for (y in 0 until h) {
                val row = y * w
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
            }
        } else {
            gx.fill(0f, 0, w * h)
        }
        // Along y, row by row.
        if (h > 1) {
            val fPrev = FloatArray(w)
            val wPrev = FloatArray(w)
            val fNext = FloatArray(w)
            val wNext = FloatArray(w)
            for (y in 0 until h) {
                val row = y * w
                if (y < h - 1) {
                    val nextRow = row + w
                    for (x in 0 until w) {
                        val diff = d[nextRow + x] - d[row + x]
                        val q = 1f / (1f + diff * diff * invTau2)
                        fNext[x] = diff
                        wNext[x] = q * q
                    }
                }
                when (y) {
                    0 -> for (x in 0 until w) gy[row + x] = fNext[x] * wNext[x]
                    h - 1 -> for (x in 0 until w) gy[row + x] = fPrev[x] * wPrev[x]
                    else -> for (x in 0 until w) {
                        val wm = wPrev[x]
                        val wp = wNext[x]
                        gy[row + x] = (wm * fPrev[x] + wp * fNext[x]) / (wm + wp)
                    }
                }
                fNext.copyInto(fPrev)
                wNext.copyInto(wPrev)
            }
        } else {
            gy.fill(0f, 0, w * h)
        }
    }

    /**
     * Adds the slope of the blurred depth on the NEAR side of depth edges only: silhouettes get a rounded rim while
     * the far side (the background next to the person) keeps its own flat relief.
     */
    private fun addNearSideBevel(crisp: FloatArray, blurred: FloatArray, w: Int, h: Int, gx: FloatArray, gy: FloatArray) {
        val invOnset = 1f / BEVEL_ONSET
        for (y in 0 until h) {
            val row = y * w
            val yUp = if (y > 0) row - w else row
            val yDn = if (y < h - 1) row + w else row
            val ySpan = if (y > 0 && y < h - 1) 0.5f else 1f
            for (x in 0 until w) {
                val i = row + x
                val near = (crisp[i] - blurred[i]) * invOnset
                if (near <= 0f) continue
                val t = if (near >= 1f) 1f else near * near * (3f - 2f * near)
                val xl = if (x > 0) i - 1 else i
                val xr = if (x < w - 1) i + 1 else i
                val xSpan = if (x > 0 && x < w - 1) 0.5f else 1f
                val sx = if (w > 1) (blurred[xr] - blurred[xl]) * xSpan else 0f
                val sy = if (h > 1) (blurred[yDn - row + i] - blurred[yUp - row + i]) * ySpan else 0f
                gx[i] += t * sx
                gy[i] += t * sy
            }
        }
    }
}
