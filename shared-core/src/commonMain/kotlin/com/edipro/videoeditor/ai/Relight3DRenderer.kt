package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.VirtualLight3D
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
object Relight3DRenderer {

    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * Computes aspect-preserving dimensions aligned to multiples of 14 (required by Depth Anything V2 ViT patch=14).
     */
    fun computeDepthInferenceSize(srcWidth: Int, srcHeight: Int, maxDim: Int): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(14)
        val safeH = srcHeight.coerceAtLeast(14)
        val scale = maxDim.toFloat() / max(safeW, safeH).toFloat()
        val rawW = (safeW * scale).roundToInt().coerceAtLeast(14)
        val rawH = (safeH * scale).roundToInt().coerceAtLeast(14)
        val alignedW = max(14, ((rawW + 7) / 14) * 14)
        val alignedH = max(14, ((rawH + 7) / 14) * 14)
        return alignedW to alignedH
    }

    /**
     * Converts ARGB pixels into ImageNet-normalized float32 NCHW [1, 3, H, W] expected by Depth Anything V2.
     */
    fun preprocessRgbToImageNetNchw(pixels: IntArray, width: Int, height: Int): FloatArray {
        val plane = width * height
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        val mR = IMAGENET_MEAN[0]
        val mG = IMAGENET_MEAN[1]
        val mB = IMAGENET_MEAN[2]
        val sR = 1f / IMAGENET_STD[0]
        val sG = 1f / IMAGENET_STD[1]
        val sB = 1f / IMAGENET_STD[2]
        for (i in 0 until plane) {
            val c = pixels[i]
            out[i] = (((c ushr 16) and 0xFF) * inv255 - mR) * sR
            out[plane + i] = (((c ushr 8) and 0xFF) * inv255 - mG) * sG
            out[2 * plane + i] = ((c and 0xFF) * inv255 - mB) * sB
        }
        return out
    }

    /** Robust depth range used to normalize one raw model output (see [robustDepthRange]). */
    data class DepthRange(val lo: Float, val hi: Float) {
        val span: Float get() = (hi - lo).takeIf { it > 1e-5f } ?: 1f
    }

    /** Fraction of raw samples clamped to 0 (far) by the robust normalization. */
    const val DEPTH_LOW_PERCENTILE = 0.02f

    /** Fraction of raw samples below the "closest" end: a soft 99.5% clamp keeps noses and hands from going flat. */
    const val DEPTH_HIGH_PERCENTILE = 0.995f

    /**
     * Robust low/high percentiles of a raw Depth Anything V2 output (non-finite values count as 0).
     *
     * Samples ~16k values with a stride coprime with [width], so the samples spread over every column instead of
     * lining up in a few vertical stripes (the old stride could alias with the row length).
     */
    fun robustDepthRange(
        rawDepth: FloatArray,
        width: Int,
        height: Int,
        lowPercentile: Float = DEPTH_LOW_PERCENTILE,
        highPercentile: Float = DEPTH_HIGH_PERCENTILE
    ): DepthRange {
        val n = min(rawDepth.size, max(0, width) * max(0, height))
        if (n <= 0) return DepthRange(0f, 1f)
        var step = max(1, n / 16384)
        if (width > 1) {
            while (step > 1 && gcd(step, width) != 1) step++
        }
        val sampleCount = (n + step - 1) / step
        val samples = FloatArray(sampleCount)
        var si = 0
        var idx = 0
        while (idx < n && si < sampleCount) {
            val v = rawDepth[idx]
            samples[si++] = if (v.isFinite()) v else 0f
            idx += step
        }
        samples.sort(0, si)
        val last = max(0, si - 1)
        val lo = samples[((last) * lowPercentile.coerceIn(0f, 1f)).roundToInt().coerceIn(0, last)]
        val hi = samples[((last) * highPercentile.coerceIn(0f, 1f)).roundToInt().coerceIn(0, last)]
        return DepthRange(lo, max(lo, hi))
    }

    /** Maps a raw model output to 0..1 (higher = closer) with a fixed [range]; non-finite values become 0. */
    fun normalizeDepth(rawDepth: FloatArray, width: Int, height: Int, range: DepthRange): FloatArray {
        val n = max(0, width) * max(0, height)
        val out = FloatArray(n)
        val lo = range.lo
        val inv = 1f / range.span
        val limit = min(n, rawDepth.size)
        for (i in 0 until limit) {
            val v = rawDepth[i]
            out[i] = if (v.isFinite()) ((v - lo) * inv).coerceIn(0f, 1f) else 0f
        }
        return out
    }

    /**
     * Normalizes a raw Depth Anything V2 output to 0..1 with robust percentiles ([robustDepthRange]) and a very light
     * 3x3 denoise. The heavy smoothing that used to happen here (a 5x5 box that rounded silhouettes into wide ramps)
     * now happens at render time in [prepareDepthField], edge-aware and at full image resolution.
     *
     * For video prefer [RelightDepthRangeStabilizer], which also keeps the range steady from frame to frame.
     */
    fun normalizeAndSmoothDepth(rawDepth: FloatArray, width: Int, height: Int): FloatArray {
        val n = width * height
        if (n <= 0 || rawDepth.isEmpty()) return FloatArray(max(0, n))
        val range = robustDepthRange(rawDepth, width, height)
        return denoiseDepth(normalizeDepth(rawDepth, width, height, range), width, height)
    }

    /**
     * Light denoise applied to every analysed depth grid before it is stored: a separable [1, 2, 1] / 4 filter that
     * removes the single-texel crinkle of quantized models without widening silhouettes by more than a texel.
     */
    fun denoiseDepth(depth01: FloatArray, width: Int, height: Int): FloatArray {
        val w = width
        val h = height
        val n = w * h
        if (n <= 0) return FloatArray(0)
        if (w < 3 || h < 3) return depth01.copyOf(n)
        val tmp = FloatArray(n)
        for (y in 0 until h) {
            val row = y * w
            tmp[row] = (3f * depth01[row] + depth01[row + 1]) * 0.25f
            for (x in 1 until w - 1) {
                tmp[row + x] = (depth01[row + x - 1] + 2f * depth01[row + x] + depth01[row + x + 1]) * 0.25f
            }
            tmp[row + w - 1] = (depth01[row + w - 2] + 3f * depth01[row + w - 1]) * 0.25f
        }
        val out = FloatArray(n)
        for (y in 0 until h) {
            val up = if (y > 0) (y - 1) * w else y * w
            val dn = if (y < h - 1) (y + 1) * w else y * w
            val row = y * w
            for (x in 0 until w) out[row + x] = (tmp[up + x] + 2f * tmp[row + x] + tmp[dn + x]) * 0.25f
        }
        return out
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = abs(a)
        var y = abs(b)
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x
    }

    /**
     * Fast separable box-blur smoothing for a 2D float grid.
     */
    fun smoothFloatGrid(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0 || w < 3 || h < 3) return src.copyOf()
        val temp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        val win = (2 * radius + 1).toFloat()

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (k in -radius..radius) {
                acc += src[row + k.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                temp[row + x] = acc / win
                val remX = (x - radius).coerceIn(0, w - 1)
                val addX = (x + radius + 1).coerceIn(0, w - 1)
                acc += src[row + addX] - src[row + remX]
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var acc = 0f
            for (k in -radius..radius) {
                acc += temp[k.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                dst[y * w + x] = acc / win
                val remY = (y - radius).coerceIn(0, h - 1)
                val addY = (y + radius + 1).coerceIn(0, h - 1)
                acc += temp[addY * w + x] - temp[remY * w + x]
            }
        }
        return dst
    }

    /**
     * Synthesizes a smooth pseudo-3D portrait depth proxy when the user adjusts lights BEFORE
     * running Depth Anything V2 ONNX, so lighting responds immediately in real time.
     */
    fun synthesizeFallbackDepth(pixels: IntArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val invW = 1f / max(1, w - 1).toFloat()
        val invH = 1f / max(1, h - 1).toFloat()
        for (y in 0 until h) {
            val ny = (y * invH - 0.52f) * 1.45f
            val row = y * w
            for (x in 0 until w) {
                val nx = (x * invW - 0.50f) * 1.75f
                val radial = (1f - sqrt(nx * nx + ny * ny)).coerceIn(0f, 1f)
                val c = pixels[row + x]
                val luma = (0.299f * ((c ushr 16) and 0xFF) +
                    0.587f * ((c ushr 8) and 0xFF) +
                    0.114f * (c and 0xFF)) / 255f
                out[row + x] = (radial * 0.65f + luma * 0.35f).coerceIn(0f, 1f)
            }
        }
        return smoothFloatGrid(out, w, h, radius = 2)
    }

    /**
     * Computes 3D surface normals (nx, ny, nz) per pixel from a depth map where higher z = closer to camera.
     * Returned as interleaved FloatArray of length 3 * w * h: [nx, ny, nz, ...].
     *
     * Plain Sobel normals on the raw grid. The renderer itself now uses [prepareDepthField], which builds smooth,
     * edge-aware normals at image resolution; this stays for callers that need normals of an arbitrary grid.
     */
    fun computeSurfaceNormals(
        depth01: FloatArray,
        w: Int,
        h: Int,
        reliefStrength: Float
    ): FloatArray {
        val normals = FloatArray(w * h * 3)
        // True normalized spatial derivative: dz/du = (sobelX / 8) * w, scaled by physical depth aspect (~0.30)
        val depthScale = reliefStrength.coerceIn(0.15f, 3.0f) * 0.30f
        val kx = (w.toFloat() / 8f) * depthScale
        val ky = (h.toFloat() / 8f) * depthScale

        for (y in 0 until h) {
            val ym = max(0, y - 1)
            val yp = min(h - 1, y + 1)
            val rowM = ym * w
            val rowC = y * w
            val rowP = yp * w
            for (x in 0 until w) {
                val xm = max(0, x - 1)
                val xp = min(w - 1, x + 1)

                // 3x3 Sobel gradients
                val dzdx = (depth01[rowM + xp] + 2f * depth01[rowC + xp] + depth01[rowP + xp]) -
                    (depth01[rowM + xm] + 2f * depth01[rowC + xm] + depth01[rowP + xm])
                val dzdy = (depth01[rowP + xm] + 2f * depth01[rowP + x] + depth01[rowP + xp]) -
                    (depth01[rowM + xm] + 2f * depth01[rowM + x] + depth01[rowM + xp])

                // Higher z = closer to camera (+Z), so surface normal tilts opposite to positive gradient
                val nx = -dzdx * kx
                val ny = -dzdy * ky
                val nz = 1.0f
                val invLen = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                val base = (rowC + x) * 3
                normals[base] = nx * invLen
                normals[base + 1] = ny * invLen
                normals[base + 2] = nz * invLen
            }
        }
        return normals
    }

    /** Default cap of the working depth-field resolution (long side, in pixels). */
    const val DEFAULT_MAX_WORKING_LONG_SIDE = 1280

    /**
     * Builds the depth field used to relight an image of [width] x [height] from a (usually much smaller) AI depth
     * grid: edge-aware upsampling guided by [guidePixels] (the image itself, ARGB, `width * height`) so silhouettes
     * follow the real picture, edge-aware smoothing of the relief, and smooth normals whose strength does not depend
     * on any resolution. The field is computed at the image size capped to [maxWorkingLongSide] on its long side and
     * resampled bilinearly (centre-aligned) at render time. Pass `null` as guide when the image is not available
     * (silhouettes then follow the upsampled grid).
     *
     * The result is immutable: cache it per (depth frame, orientation, size, relief) and share it across threads.
     * Pass a [parallel] runner (the platform's thread pool) to spread the work over several cores; the field is
     * identical with or without it.
     */
    fun prepareDepthField(
        depth01: FloatArray,
        depthW: Int,
        depthH: Int,
        guidePixels: IntArray?,
        width: Int,
        height: Int,
        reliefStrength: Float,
        maxWorkingLongSide: Int = DEFAULT_MAX_WORKING_LONG_SIDE,
        parallel: RelightParallelFor? = null
    ): RelightDepthField = RelightDepthFieldBuilder.build(
        depth01 = depth01,
        depthW = depthW,
        depthH = depthH,
        guidePixels = guidePixels,
        width = width,
        height = height,
        reliefStrength = reliefStrength,
        maxWorkingLongSide = maxWorkingLongSide,
        parallel = parallel
    )

    /**
     * A field without relief, for lights that have no depth map to work with (for example particle lights): depth
     * 0.5 everywhere and every normal facing the camera `(0, 0, 1)`. Zone masks are evaluated at depth 0.5.
     *
     * The field is stored at a tiny resolution (at most 16 px on its long side) because it is constant; the renderer
     * resamples any field to the image size, so it works for every [width] x [height].
     */
    fun flatDepthField(width: Int, height: Int): RelightDepthField = RelightDepthFieldBuilder.flat(width, height)

    /**
     * Renders physically-based 3D relighting (and optional 3D depth portrait blur) on an ARGB pixel array.
     * Preserves the original pixel alpha so transparent cutout layers stay cleanly masked.
     *
     * - [depth01] / [depthW] / [depthH]: raw AI depth grid (0..1, higher = closer). Ignored when [preparedField] is
     *   given. Otherwise a field is prepared on the fly from it, with the image itself as guide; callers that render
     *   many frames or bands should prepare (and cache) the field once with [prepareDepthField].
     * - [lightsOnly]: only ADDS light: no ambient change, no darkening, no tone-map dimming and no portrait blur.
     *   Every output channel is `>=` the source channel.
     * - [rowStart] / [rowEnd]: only rows in `[rowStart, rowEnd)` are relit (parallel bands); other rows are a copy of
     *   the source. Rendering the bands of a frame separately gives exactly the same pixels as rendering it whole.
     *
     * Any number of lights is supported.
     */
    fun relightPixels(
        srcPixels: IntArray,
        width: Int,
        height: Int,
        depth01: FloatArray,
        depthW: Int,
        depthH: Int,
        config: RelightData,
        localOutputTimeMs: Long,
        preparedField: RelightDepthField? = null,
        lightsOnly: Boolean = false,
        rowStart: Int = 0,
        rowEnd: Int = height
    ): IntArray {
        val n = width * height
        if (!config.enabled || width <= 0 || height <= 0 || srcPixels.size < n) return srcPixels.copyOf()
        val out = srcPixels.copyOf()
        val rs = rowStart.coerceIn(0, height)
        val re = rowEnd.coerceIn(rs, height)
        if (re <= rs) return out
        val field = preparedField ?: if (depthW > 0 && depthH > 0 && depth01.size >= depthW * depthH) {
            prepareDepthField(depth01, depthW, depthH, srcPixels, width, height, config.reliefStrength)
        } else {
            flatDepthField(width, height)
        }
        relightRowsInto(out, srcPixels, width, height, field, config, localOutputTimeMs, lightsOnly, rs, re)
        return out
    }

    /**
     * Band renderer behind [relightPixels]: writes the relit rows `[rowStart, rowEnd)` of [srcPixels] into the same
     * rows of [dst] and leaves every other row of [dst] untouched. Bands of one frame can run on different threads
     * with the same [dst], as long as [dst] is not [srcPixels] (the portrait blur reads rows around its band).
     */
    fun relightRowsInto(
        dst: IntArray,
        srcPixels: IntArray,
        width: Int,
        height: Int,
        field: RelightDepthField,
        config: RelightData,
        localOutputTimeMs: Long,
        lightsOnly: Boolean = false,
        rowStart: Int = 0,
        rowEnd: Int = height
    ) = relightRowsIntoImpl(dst, srcPixels, width, height, field, config, localOutputTimeMs, lightsOnly, rowStart, rowEnd, true)

    /** [relightRowsInto] with the light-bounds culling switchable ([cullLights] = false shades every pixel). */
    internal fun relightRowsIntoImpl(
        dst: IntArray,
        srcPixels: IntArray,
        width: Int,
        height: Int,
        field: RelightDepthField,
        config: RelightData,
        localOutputTimeMs: Long,
        lightsOnly: Boolean,
        rowStart: Int,
        rowEnd: Int,
        cullLights: Boolean
    ) {
        val n = width * height
        if (width <= 0 || height <= 0 || srcPixels.size < n || dst.size < n) return
        val rs = rowStart.coerceIn(0, height)
        val re = rowEnd.coerceIn(rs, height)
        if (re <= rs) return
        if (!config.enabled) {
            srcPixels.copyInto(dst, rs * width, rs * width, re * width)
            return
        }

        val fw = max(1, field.width)
        val fh = max(1, field.height)
        val fDepth = field.depth
        val fNormals = field.normals
        if (fDepth.size < fw * fh || fNormals.size < fw * fh * 3) {
            relightRowsIntoImpl(
                dst, srcPixels, width, height, flatDepthField(width, height), config, localOutputTimeMs, lightsOnly, rs, re, cullLights
            )
            return
        }

        // Pre-unpack enabled virtual lights into flat primitive arrays (no allocation in the pixel loop).
        val activeLights = config.lights.filter { it.enabled && it.intensity > 0.005f }
        val lightCount = activeLights.size
        if (lightsOnly && lightCount == 0) {
            srcPixels.copyInto(dst, rs * width, rs * width, re * width)
            return
        }
        val lType = IntArray(lightCount)
        val lZone = IntArray(lightCount)
        val lX = FloatArray(lightCount)
        val lY = FloatArray(lightCount)
        val lZ = FloatArray(lightCount)
        val lInt = FloatArray(lightCount)
        val lRad = FloatArray(lightCount)
        val lSoft = FloatArray(lightCount)
        val lR = FloatArray(lightCount)
        val lG = FloatArray(lightCount)
        val lB = FloatArray(lightCount)
        for (i in 0 until lightCount) {
            val l = activeLights[i]
            val pose = l.evaluateAt(localOutputTimeMs)
            lType[i] = l.type.ordinal
            lZone[i] = l.targetZone.ordinal
            lX[i] = pose.x
            lY[i] = pose.y
            lZ[i] = pose.z
            lInt[i] = pose.intensity.coerceIn(0f, 2.5f)
            lRad[i] = pose.radius.coerceIn(0.12f, 1.8f)
            lSoft[i] = l.softness.coerceIn(0.05f, 1.0f)
            val argb = l.colorArgb.toInt()
            lR[i] = ((argb ushr 16) and 0xFF) / 255f
            lG[i] = ((argb ushr 8) and 0xFF) / 255f
            lB[i] = (argb and 0xFF) / 255f
        }
        val near = NearFieldLights.unpack(
            activeLights, lType, lX, lY, width, height, fw, fh, fDepth, config.depthSplit.coerceIn(0.10f, 0.90f)
        )

        // Light bounds: the pixel rectangle outside which a light adds exactly nothing (its attenuation or beam edge
        // reaches zero at a 2D distance, and the 3D distance is never shorter). Pixels outside every rectangle skip the
        // light loop; in lights-only mode they are a plain copy of the source. The output is identical either way.
        val lX0 = IntArray(lightCount)
        val lX1 = IntArray(lightCount)
        val lY0 = IntArray(lightCount)
        val lY1 = IntArray(lightCount)
        val aspectForBounds = width.toFloat() / max(1, height).toFloat()
        val spanX = max(1, width - 1).toFloat()
        val spanY = max(1, height - 1).toFloat()
        for (i in 0 until lightCount) {
            val reach = if (cullLights) lightReach(lType[i], lRad[i]) else -1f
            if (reach < 0f) {
                lX0[i] = 0
                lX1[i] = width
                lY0[i] = 0
                lY1[i] = height
            } else {
                // One pixel of margin on each side keeps the test conservative under float rounding.
                val du = reach / aspectForBounds
                // A near-field light is a segment (its anchor to its position): the rectangle holds both ends.
                val minX = if (near != null && near.on[i]) min(lX[i], near.anchorU[i]) else lX[i]
                val maxX = if (near != null && near.on[i]) max(lX[i], near.anchorU[i]) else lX[i]
                val minY = if (near != null && near.on[i]) min(lY[i], near.anchorV[i]) else lY[i]
                val maxY = if (near != null && near.on[i]) max(lY[i], near.anchorV[i]) else lY[i]
                lX0[i] = (floor((minX - du) * spanX).toInt() - 1).coerceIn(0, width)
                lX1[i] = (ceil((maxX + du) * spanX).toInt() + 2).coerceIn(0, width)
                lY0[i] = (floor((minY - reach) * spanY).toInt() - 1).coerceIn(0, height)
                lY1[i] = (ceil((maxY + reach) * spanY).toInt() + 2).coerceIn(0, height)
            }
        }
        val rowLights = IntArray(lightCount)

        // Centre-aligned bilinear mapping image pixel -> field texel, per column and per row.
        val colX0 = IntArray(width)
        val colX1 = IntArray(width)
        val colWx = FloatArray(width)
        fillCentreAlignedTaps(width, fw, colX0, colX1, colWx)
        val rowCount = re - rs
        val rowY0 = IntArray(rowCount)
        val rowY1 = IntArray(rowCount)
        val rowWy = FloatArray(rowCount)
        fillCentreAlignedTaps(height, fh, rowY0, rowY1, rowWy, firstIndex = rs)

        val depthSplit = config.depthSplit.coerceIn(0.10f, 0.90f)
        val blurAmount = if (lightsOnly) 0f else config.portraitBlur.coerceIn(0f, 1f)
        val blurredRows: IntArray? = if (blurAmount > 0.02f) {
            val radius = (blurAmount * max(width, height) * 0.018f).roundToInt().coerceIn(2, 18)
            boxBlurArgbRows(srcPixels, width, height, radius, rs, re)
        } else {
            null
        }

        val ambient = if (lightsOnly) 1f else config.ambientLevel.coerceIn(0.15f, 1.45f)
        val aspect = width.toFloat() / max(1, height).toFloat()
        val invW = 1f / max(1, width - 1).toFloat()
        val invH = 1f / max(1, height - 1).toFloat()
        val inv255 = 1f / 255f

        val typeSpot = RelightLightType.SPOTLIGHT.ordinal
        val typeDir = RelightLightType.DIRECTIONAL.ordinal
        val typeRim = RelightLightType.RIM.ordinal
        val zoneFg = RelightTargetZone.FOREGROUND.ordinal
        val zoneBg = RelightTargetZone.BACKGROUND.ordinal
        val zoneFull = RelightTargetZone.FULL_SCENE.ordinal

        for (y in rs until re) {
            val ri = y - rs
            val v = y * invH
            val fRow0 = rowY0[ri] * fw
            val fRow1 = rowY1[ri] * fw
            val wy = rowWy[ri]
            val rowOff = y * width
            val blurRowOff = ri * width

            // Lights whose rectangle covers this row, and the columns they cover together.
            var rowLightCount = 0
            var rowX0 = width
            var rowX1 = 0
            for (li in 0 until lightCount) {
                if (y < lY0[li] || y >= lY1[li] || lX1[li] <= lX0[li]) continue
                rowLights[rowLightCount++] = li
                rowX0 = min(rowX0, lX0[li])
                rowX1 = max(rowX1, lX1[li])
            }
            if (lightsOnly && rowLightCount == 0) {
                srcPixels.copyInto(dst, rowOff, rowOff, rowOff + width)
                continue
            }

            for (x in 0 until width) {
                if (lightsOnly && (x < rowX0 || x >= rowX1)) {
                    dst[rowOff + x] = srcPixels[rowOff + x]
                    continue
                }
                val u = x * invW
                val fx0 = colX0[x]
                val fx1 = colX1[x]
                val wx = colWx[x]
                val i00 = fRow0 + fx0
                val i10 = fRow0 + fx1
                val i01 = fRow1 + fx0
                val i11 = fRow1 + fx1
                val w00 = (1f - wx) * (1f - wy)
                val w10 = wx * (1f - wy)
                val w01 = (1f - wx) * wy
                val w11 = wx * wy

                // Crisp (edge-aware) depth: light distances, zone masks and the portrait-blur mask.
                val pz = fDepth[i00] * w00 + fDepth[i10] * w10 + fDepth[i01] * w01 + fDepth[i11] * w11

                // Smooth normals, interpolated and renormalized (no texel-sized facets when zoomed in).
                val b00 = i00 * 3
                val b10 = i10 * 3
                val b01 = i01 * 3
                val b11 = i11 * 3
                var nx = fNormals[b00] * w00 + fNormals[b10] * w10 + fNormals[b01] * w01 + fNormals[b11] * w11
                var ny = fNormals[b00 + 1] * w00 + fNormals[b10 + 1] * w10 + fNormals[b01 + 1] * w01 + fNormals[b11 + 1] * w11
                var nz = fNormals[b00 + 2] * w00 + fNormals[b10 + 2] * w10 + fNormals[b01 + 2] * w01 + fNormals[b11 + 2] * w11
                val nLen2 = nx * nx + ny * ny + nz * nz
                if (nLen2 > 1e-12f) {
                    val invN = 1f / sqrt(nLen2)
                    nx *= invN
                    ny *= invN
                    nz *= invN
                } else {
                    nx = 0f
                    ny = 0f
                    nz = 1f
                }

                // Smoothstep foreground mask (1 = subject/closer, 0 = background/farther)
                val fgMask = smoothstep(depthSplit - 0.11f, depthSplit + 0.11f, pz)

                var diffR = ambient
                var diffG = ambient
                var diffB = ambient
                var addR = 0f
                var addG = 0f
                var addB = 0f

                for (k in 0 until rowLightCount) {
                    val li = rowLights[k]
                    if (x < lX0[li] || x >= lX1[li]) continue
                    val zoneMask = if (near != null && near.on[li] && lZone[li] != zoneFull) {
                        // A near-field light's subject starts at the surface it sits on when that surface is part of it.
                        val split = near.subjectSplit[li]
                        val fg = smoothstep(split - 0.11f, split + 0.11f, pz)
                        if (lZone[li] == zoneFg) fg else 1f - fg
                    } else when (lZone[li]) {
                        zoneFg -> fgMask
                        zoneBg -> 1f - fgMask
                        else -> 1f
                    }
                    if (zoneMask < 0.002f) continue

                    val lx = lX[li]
                    val ly = lY[li]
                    // Place virtual light slightly proud of foreground depth (0.30..1.75) in physical Z space
                    val lz = lZ[li] * 1.10f + 0.22f
                    val intensity = lInt[li]
                    val radius = lRad[li]
                    val soft = lSoft[li]

                    val diffuseFactor: Float
                    val specRimFactor: Float

                    if (near != null && near.on[li]) {
                        // Near field (a particle light, see RelightNearField): a small glowing body close to the
                        // surface, lit from the nearest point of the body (a segment from its anchor to the light).
                        val px = u * aspect
                        val sx = near.segX[li]
                        val sy = near.segY[li]
                        val ax = near.anchorX[li]
                        val ay = near.anchorY[li]
                        val t = (((px - ax) * sx + (v - ay) * sy) * near.invLen2[li]).coerceIn(0f, 1f)
                        val vx = ax + t * sx - px
                        val vy = ay + t * sy - v
                        // Height above the surface under the light; a surface farther back than that one (beyond the
                        // softness of a depth map: rounded edges, thin fingers) is farther from the light.
                        val vz = near.height[li] + max(0f, near.surfaceDepth[li] - pz - NearFieldLights.SURFACE_TOLERANCE) * near.behindScale[li]
                        val flat2 = vx * vx + vy * vy
                        val dist2 = flat2 + vz * vz
                        // Beyond the light's end it adds exactly nothing (the pixels between the light bounds and its
                        // round end skip the shading).
                        if (dist2 >= radius * radius) continue
                        val dist = sqrt(dist2).coerceAtLeast(0.001f)
                        val invD = 1f / dist
                        val dnx = vx * invD
                        val dny = vy * invD
                        val dnz = vz * invD

                        // Strongest right under the body, about 1/d² beyond it, ending smoothly at the radius; times the
                        // body's own strength (after the intensity limit).
                        val core2 = near.core2[li]
                        val ratio = (dist / radius).coerceIn(0f, 1f)
                        val window = 1f - ratio * ratio
                        val atten = near.strength[li] * core2 / (dist2 + core2) * window * window
                        // Relief: 3D shading close to the light, eased towards a flat surface with the same falloff.
                        val relief = core2 / (flat2 + core2)
                        val wrap = 0.18f + soft * 0.40f
                        val flatL = ((dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)
                        val reliefL = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)
                        val ndotl = flatL + (reliefL - flatL) * relief

                        val hz = dnz + 1f
                        val invHLen = 1f / sqrt(dnx * dnx + dny * dny + hz * hz)
                        val flatH = hz * invHLen
                        val reliefH = (nx * dnx + ny * dny + nz * hz).coerceAtLeast(0f) * invHLen
                        val ndoth = flatH + (reliefH - flatH) * relief
                        val h2 = ndoth * ndoth
                        val spec = h2 * h2 * h2 * (0.28f * (1.1f - soft * 0.45f))

                        val power = atten * intensity * zoneMask
                        diffuseFactor = ndotl * power
                        specRimFactor = spec * power
                    } else when (lType[li]) {
                        typeDir -> {
                            // Directional studio/sun light pointing from handle toward scene center
                            val dirX = (lx - 0.5f) * aspect
                            val dirY = (ly - 0.5f)
                            val dirZ = (lz - 0.45f).coerceAtLeast(0.18f)
                            val invL = 1f / sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ)
                            val dnx = dirX * invL
                            val dny = dirY * invL
                            val dnz = dirZ * invL

                            val wrap = 0.20f + soft * 0.40f
                            val ndotl = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)
                            // Gentle position falloff so dragging direction shifts beam center naturally
                            val gdx = (u - lx) * aspect
                            val gdy = (v - ly)
                            val gentleDist = 1f / (1f + (gdx * gdx + gdy * gdy) / max(0.35f, radius * radius * 2.2f))

                            // Half-vector Blinn-Phong specular
                            val hx = dnx
                            val hy = dny
                            val hz = dnz + 1f
                            val invHLen = 1f / sqrt(hx * hx + hy * hy + hz * hz)
                            val ndoth = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f) * invHLen
                            val spec = ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * (0.28f * (1.1f - soft * 0.5f))

                            diffuseFactor = ndotl * gentleDist * intensity * zoneMask
                            specRimFactor = spec * gentleDist * intensity * zoneMask
                        }

                        typeRim -> {
                            // Grazing-angle 3D rim/contour light hugging cheeks, hair & shoulders
                            val vx = (lx - u) * aspect
                            val vy = (ly - v)
                            val vz = (lz - pz) * 0.50f
                            val distSq = vx * vx + vy * vy + vz * vz
                            val dist = sqrt(distSq).coerceAtLeast(0.001f)
                            val invD = 1f / dist
                            val dnx = vx * invD
                            val dny = vy * invD
                            val dnz = vz * invD

                            val atten = smoothAttenuation(dist, radius * 1.15f)
                            val grazing = (1f - nz).coerceIn(0f, 1f)
                            val edgeFresnel = (grazing * 2.2f).coerceIn(0f, 1f).pow(1.30f)
                            val sideAlign = ((nx * dnx + ny * dny + 0.35f) / 1.35f).coerceIn(0f, 1f)
                            val frontWrap = ((nx * dnx + ny * dny + nz * dnz + 0.2f) / 1.2f).coerceIn(0f, 1f)

                            val rimTerm = (edgeFresnel * sideAlign * 1.45f + frontWrap * 0.35f) * atten * intensity * zoneMask
                            diffuseFactor = rimTerm * 0.85f
                            specRimFactor = rimTerm * 0.48f
                        }

                        typeSpot -> {
                            // Focused studio spotlight with dramatic contrast & crisp beam edge
                            val vx = (lx - u) * aspect
                            val vy = (ly - v)
                            val vz = (lz - pz) * 0.45f
                            val dist2D = sqrt(vx * vx + vy * vy)
                            val dist3D = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(0.001f)
                            val invD = 1f / dist3D
                            val dnx = vx * invD
                            val dny = vy * invD
                            val dnz = vz * invD

                            val spotEdge = 1f - smoothstep(radius * (0.35f + soft * 0.35f), radius * 1.05f, dist2D)
                            val zFalloff = 1f / (1f + vz * vz * 1.1f)
                            val wrap = 0.14f + soft * 0.28f
                            val ndotl = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)

                            val hx = dnx
                            val hy = dny
                            val hz = dnz + 1f
                            val invHLen = 1f / sqrt(hx * hx + hy * hy + hz * hz)
                            val ndoth = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f) * invHLen
                            val spec = ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * 0.35f

                            val beam = spotEdge * zFalloff * intensity * zoneMask
                            diffuseFactor = ndotl * beam * 1.20f
                            specRimFactor = spec * beam
                        }

                        else -> {
                            // POINT_3D: Realistic 3D virtual studio bulb with X, Y, Z distance & wrapped diffuse
                            val vx = (lx - u) * aspect
                            val vy = (ly - v)
                            val vz = (lz - pz) * 0.50f
                            val dist = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(0.001f)
                            val invD = 1f / dist
                            val dnx = vx * invD
                            val dny = vy * invD
                            val dnz = vz * invD

                            val atten = smoothAttenuation(dist, radius)
                            val wrap = 0.18f + soft * 0.40f
                            val ndotl = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)

                            // Soft Blinn-Phong specular highlight on skin/eyes/surfaces
                            val hx = dnx
                            val hy = dny
                            val hz = dnz + 1f
                            val invHLen = 1f / sqrt(hx * hx + hy * hy + hz * hz)
                            val ndoth = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f) * invHLen
                            val spec = ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * (0.28f * (1.1f - soft * 0.45f))

                            val power = atten * intensity * zoneMask
                            diffuseFactor = ndotl * power
                            specRimFactor = spec * power
                        }
                    }

                    val cr = lR[li]
                    val cg = lG[li]
                    val cb = lB[li]
                    diffR += cr * diffuseFactor
                    diffG += cg * diffuseFactor
                    diffB += cb * diffuseFactor
                    addR += cr * specRimFactor
                    addG += cg * specRimFactor
                    addB += cb * specRimFactor
                }

                val idx = rowOff + x
                val srcC = srcPixels[idx]
                val c = if (blurredRows != null) {
                    // 3D depth portrait blur: blend the blurred frame into the background only.
                    val bgMix = (1f - smoothstep(depthSplit - 0.10f, depthSplit + 0.08f, pz)) * blurAmount
                    if (bgMix < 0.01f) srcC else mixArgb(srcC, blurredRows[blurRowOff + x], bgMix)
                } else {
                    srcC
                }
                val a = c and (0xFF shl 24)
                val cR = (c ushr 16) and 0xFF
                val cG = (c ushr 8) and 0xFF
                val cB = c and 0xFF
                val sr = cR * inv255
                val sg = cG * inv255
                val sb = cB * inv255

                if (lightsOnly) {
                    // Additive only: never below the source, no dimming roll-off of colours that were already bright.
                    val ir = max(cR, (lightsOnlyToneMap(sr, sr * diffR + addR * 0.32f) * 255f + 0.5f).toInt().coerceIn(0, 255))
                    val ig = max(cG, (lightsOnlyToneMap(sg, sg * diffG + addG * 0.32f) * 255f + 0.5f).toInt().coerceIn(0, 255))
                    val ib = max(cB, (lightsOnlyToneMap(sb, sb * diffB + addB * 0.32f) * 255f + 0.5f).toInt().coerceIn(0, 255))
                    dst[idx] = a or (ir shl 16) or (ig shl 8) or ib
                } else {
                    // Linear-inspired multiplicative lighting + subtle specular/rim bloom + soft-shoulder filmic rolloff
                    val outR = softShoulderToneMap(sr * diffR + addR * 0.32f)
                    val outG = softShoulderToneMap(sg * diffG + addG * 0.32f)
                    val outB = softShoulderToneMap(sb * diffB + addB * 0.32f)
                    val ir = (outR * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val ig = (outG * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val ib = (outB * 255f + 0.5f).toInt().coerceIn(0, 255)
                    dst[idx] = a or (ir shl 16) or (ig shl 8) or ib
                }
            }
        }
    }

    /**
     * Tone map of the lights-only mode: identity up to a knee that is never below the source value, then a smooth
     * shoulder towards 1. The result is always `>= src` and `<= 1`, and continuous (C1) at the knee.
     */
    internal fun lightsOnlyToneMap(src: Float, x: Float): Float {
        val s = src.coerceIn(0f, 1f)
        if (x <= s) return s
        val knee = max(0.78f, s)
        if (x <= knee) return x
        val room = 1f - knee
        if (room <= 0f) return 1f
        val excess = x - knee
        return (knee + room * (excess / (excess + room))).coerceAtMost(1f)
    }

    /** Centre-aligned bilinear taps from [dstLen] image samples onto [srcLen] field samples. */
    private fun fillCentreAlignedTaps(
        dstLen: Int,
        srcLen: Int,
        i0: IntArray,
        i1: IntArray,
        wt: FloatArray,
        firstIndex: Int = 0
    ) {
        val maxI = srcLen - 1
        val scale = srcLen.toFloat() / dstLen.toFloat()
        for (k in i0.indices) {
            val p = firstIndex + k
            val f = ((p + 0.5f) * scale - 0.5f).coerceIn(0f, maxI.toFloat())
            val a = f.toInt().coerceIn(0, maxI)
            i0[k] = a
            i1[k] = if (a < maxI) a + 1 else a
            wt[k] = (f - a).coerceIn(0f, 1f)
        }
    }

    private fun mixArgb(s: Int, b: Int, mix: Float): Int {
        val a = s and (0xFF shl 24)
        val inv = 1f - mix
        val r = (((s ushr 16) and 0xFF) * inv + ((b ushr 16) and 0xFF) * mix).roundToInt().coerceIn(0, 255)
        val g = (((s ushr 8) and 0xFF) * inv + ((b ushr 8) and 0xFF) * mix).roundToInt().coerceIn(0, 255)
        val bl = ((s and 0xFF) * inv + (b and 0xFF) * mix).roundToInt().coerceIn(0, 255)
        return a or (r shl 16) or (g shl 8) or bl
    }

    /**
     * Smoothly compresses bright highlights above 0.80 so multiple overlapping 3D lights
     * produce cinematic luminous glow instead of harsh digital clipping.
     */
    fun softShoulderToneMap(x: Float): Float {
        if (x <= 0f) return 0f
        if (x <= 0.78f) return x
        val excess = x - 0.78f
        return (0.78f + 0.22f * (excess / (excess + 0.22f))).coerceAtMost(1f)
    }

    /**
     * Image-height distance (2D, in the renderer's aspect-corrected uv) beyond which a light of [type] and [radius]
     * adds exactly nothing, or -1 when it reaches the whole frame (directional light). Must match the shading models
     * in [relightRowsInto]: point = attenuation radius, rim = 1.15x attenuation radius, spot = outer beam edge.
     */
    internal fun lightReach(type: Int, radius: Float): Float = when (type) {
        RelightLightType.DIRECTIONAL.ordinal -> -1f
        RelightLightType.RIM.ordinal -> (radius * 1.15f).coerceAtLeast(0.10f)
        RelightLightType.SPOTLIGHT.ordinal -> radius * 1.05f
        else -> radius.coerceAtLeast(0.10f)
    }

    private fun smoothAttenuation(dist: Float, radius: Float): Float {
        val r = radius.coerceAtLeast(0.10f)
        val ratio = (dist / r).coerceIn(0f, 1f)
        val window = (1f - ratio * ratio)
        return (window * window) / (1f + 1.85f * dist * dist)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = (edge1 - edge0).takeIf { abs(it) > 1e-5f } ?: 1e-5f
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Separable box blur (edge pixels replicated) of the rows `[rowStart, rowEnd)` only, returned as a compact
     * `(rowEnd - rowStart) * w` array. Integer sums make a band bit-identical to the same rows of a full-frame blur.
     */
    private fun boxBlurArgbRows(src: IntArray, w: Int, h: Int, radius: Int, rowStart: Int, rowEnd: Int): IntArray {
        val win = 2 * radius + 1
        val hStart = max(0, rowStart - radius)
        val hEnd = min(h, rowEnd + radius)
        val tempRows = hEnd - hStart
        val temp = IntArray(tempRows * w)

        // Horizontal pass over every row the vertical window can touch.
        for (y in hStart until hEnd) {
            val row = y * w
            val tRow = (y - hStart) * w
            var sr = 0
            var sg = 0
            var sb = 0
            for (k in -radius..radius) {
                val p = src[row + k.coerceIn(0, w - 1)]
                sr += (p ushr 16) and 0xFF
                sg += (p ushr 8) and 0xFF
                sb += p and 0xFF
            }
            for (x in 0 until w) {
                temp[tRow + x] = ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                val pRem = src[row + (x - radius).coerceIn(0, w - 1)]
                val pAdd = src[row + (x + radius + 1).coerceIn(0, w - 1)]
                sr += ((pAdd ushr 16) and 0xFF) - ((pRem ushr 16) and 0xFF)
                sg += ((pAdd ushr 8) and 0xFF) - ((pRem ushr 8) and 0xFF)
                sb += (pAdd and 0xFF) - (pRem and 0xFF)
            }
        }

        // Vertical pass, row by row with per-column running sums.
        val outRows = rowEnd - rowStart
        val out = IntArray(outRows * w)
        val cr = IntArray(w)
        val cg = IntArray(w)
        val cb = IntArray(w)
        for (k in -radius..radius) {
            val tRow = ((rowStart + k).coerceIn(0, h - 1) - hStart) * w
            for (x in 0 until w) {
                val p = temp[tRow + x]
                cr[x] += (p ushr 16) and 0xFF
                cg[x] += (p ushr 8) and 0xFF
                cb[x] += p and 0xFF
            }
        }
        for (y in rowStart until rowEnd) {
            val oRow = (y - rowStart) * w
            val srcRow = y * w
            for (x in 0 until w) {
                val a = src[srcRow + x] and (0xFF shl 24)
                out[oRow + x] = a or ((cr[x] / win) shl 16) or ((cg[x] / win) shl 8) or (cb[x] / win)
            }
            if (y + 1 < rowEnd) {
                val remRow = ((y - radius).coerceIn(0, h - 1) - hStart) * w
                val addRow = ((y + radius + 1).coerceIn(0, h - 1) - hStart) * w
                for (x in 0 until w) {
                    val pRem = temp[remRow + x]
                    val pAdd = temp[addRow + x]
                    cr[x] += ((pAdd ushr 16) and 0xFF) - ((pRem ushr 16) and 0xFF)
                    cg[x] += ((pAdd ushr 8) and 0xFF) - ((pRem ushr 8) and 0xFF)
                    cb[x] += (pAdd and 0xFF) - (pRem and 0xFF)
                }
            }
        }
        return out
    }
}

/**
 * Near-field data of the point lights of one render call that have a [com.edipro.videoeditor.model.RelightNearField]
 * (particle lights), in the renderer's aspect-corrected image-height units. Everything is derived from the lights and
 * the whole depth field only, never from the rows being rendered, so the bands of a frame stay identical to a full
 * render.
 */
internal class NearFieldLights private constructor(n: Int) {
    val on = BooleanArray(n)
    /** Anchor in the light's x / y coordinates (0..1 across the picture), for the light bounds. */
    val anchorU = FloatArray(n)
    val anchorV = FloatArray(n)
    /** Anchor, aspect-corrected (x times the aspect, y): image heights. */
    val anchorX = FloatArray(n)
    val anchorY = FloatArray(n)
    /** Anchor to light, aspect-corrected, and 1 / its squared length (0 for a round body). */
    val segX = FloatArray(n)
    val segY = FloatArray(n)
    val invLen2 = FloatArray(n)
    val core2 = FloatArray(n)
    val height = FloatArray(n)
    /** [com.edipro.videoeditor.model.RelightNearField.strength]. */
    val strength = FloatArray(n)
    /** [com.edipro.videoeditor.model.RelightNearField.behindScale]. */
    val behindScale = FloatArray(n)
    /** Depth of the surface under the light: the closest surface around the body (both ends). */
    val surfaceDepth = FloatArray(n)
    /**
     * Depth split of the light's foreground / background zones: the render's split, moved back to just behind the
     * surface the light sits on when that surface is part of the subject. A thin part of the subject next to the
     * effect (a finger under a flame) often has a softer, farther depth than the split in the depth map; it is still
     * the subject for this light. An effect that floats over the far background keeps the render's split, so the
     * person next to it takes the light and the far background only its share.
     */
    val subjectSplit = FloatArray(n)

    companion object {
        /** Body radius and height limits, image heights (a tiny body would only make a hot pixel). */
        const val MIN_CORE = 0.004f
        const val MAX_CORE = 0.6f
        const val MIN_HEIGHT = 0.002f
        const val MAX_HEIGHT = 0.6f

        /**
         * Depth differences from the surface under the light up to this much are the same surface: an analysed depth is
         * soft (the rounded edges of a finger or an arm fall off towards the background over a few pixels, a thin part
         * is farther than the rest of the hand), while a real gap (the wall behind the hand) is larger.
         */
        const val SURFACE_TOLERANCE = 0.25f

        /** Upper limits of [strength] and [behindScale] (a broken value must not blow the picture out). */
        const val MAX_STRENGTH = 8f
        const val MAX_BEHIND_SCALE = 8f

        /** The subject of a light starts this far (depth) behind the surface it sits on, see [subjectSplit]. */
        const val SUBJECT_MARGIN = 0.15f

        /** The light's surface counts as part of the subject from this far (depth) in front of the split. */
        const val SUBJECT_REACH = 0.22f

        /** Grid around each end of the body where the surface depth is looked up: 5 x 5 points, core / 4 apart. */
        private const val SURFACE_TAPS = 2
        private const val SURFACE_STEP = 0.25f

        /** Near-field data of [lights] (unpacked in the same order as [type] / [lx] / [ly]); null when none has one. */
        fun unpack(
            lights: List<VirtualLight3D>,
            type: IntArray,
            lx: FloatArray,
            ly: FloatArray,
            width: Int,
            height: Int,
            fw: Int,
            fh: Int,
            depth: FloatArray,
            depthSplit: Float
        ): NearFieldLights? {
            var out: NearFieldLights? = null
            val point = RelightLightType.POINT_3D.ordinal
            val aspect = width.toFloat() / max(1, height).toFloat()
            for (i in lights.indices) {
                val nf = lights[i].nearField ?: continue
                if (type[i] != point) continue
                val o = out ?: NearFieldLights(lights.size).also { out = it }
                val core = (if (nf.coreRadius.isFinite()) nf.coreRadius else MIN_CORE).coerceIn(MIN_CORE, MAX_CORE)
                val h = (if (nf.height.isFinite()) nf.height else core).coerceIn(MIN_HEIGHT, MAX_HEIGHT)
                val au = if (nf.anchorX.isFinite()) nf.anchorX.coerceIn(-2f, 3f) else lx[i]
                val av = if (nf.anchorY.isFinite()) nf.anchorY.coerceIn(-2f, 3f) else ly[i]
                o.on[i] = true
                o.anchorU[i] = au
                o.anchorV[i] = av
                o.anchorX[i] = au * aspect
                o.anchorY[i] = av
                val sx = (lx[i] - au) * aspect
                val sy = ly[i] - av
                o.segX[i] = sx
                o.segY[i] = sy
                val len2 = sx * sx + sy * sy
                o.invLen2[i] = if (len2 > 1e-10f) 1f / len2 else 0f
                o.core2[i] = core * core
                o.height[i] = h
                o.strength[i] = if (nf.strength.isFinite()) nf.strength.coerceIn(0f, MAX_STRENGTH) else 1f
                o.behindScale[i] = if (nf.behindScale.isFinite()) nf.behindScale.coerceIn(0f, MAX_BEHIND_SCALE) else 0.5f
                val surface = max(
                    closestDepth(au, av, core, aspect, width, height, fw, fh, depth),
                    closestDepth(lx[i], ly[i], core, aspect, width, height, fw, fh, depth)
                )
                o.surfaceDepth[i] = surface
                // 0 when the surface is clearly background (the effect floats over it), 1 from the split on.
                val e = ((surface - (depthSplit - SUBJECT_REACH)) / SUBJECT_REACH).coerceIn(0f, 1f)
                val onSubject = e * e * (3f - 2f * e)
                o.subjectSplit[i] = depthSplit - onSubject * max(0f, depthSplit - (surface - SUBJECT_MARGIN))
            }
            return out
        }

        /** Largest depth (closest surface) on a small grid around ([u], [v]); points outside the picture use its edge. */
        private fun closestDepth(
            u: Float,
            v: Float,
            core: Float,
            aspect: Float,
            width: Int,
            height: Int,
            fw: Int,
            fh: Int,
            depth: FloatArray
        ): Float {
            val stepV = core * SURFACE_STEP
            val stepU = stepV / aspect
            val spanX = max(1, width - 1).toFloat()
            val spanY = max(1, height - 1).toFloat()
            val toFx = fw.toFloat() / max(1, width).toFloat()
            val toFy = fh.toFloat() / max(1, height).toFloat()
            var best = 0f
            for (j in -SURFACE_TAPS..SURFACE_TAPS) {
                val sv = (v + j * stepV).coerceIn(0f, 1f)
                val fy = ((sv * spanY + 0.5f) * toFy - 0.5f).roundToInt().coerceIn(0, fh - 1)
                for (k in -SURFACE_TAPS..SURFACE_TAPS) {
                    val su = (u + k * stepU).coerceIn(0f, 1f)
                    val fx = ((su * spanX + 0.5f) * toFx - 0.5f).roundToInt().coerceIn(0, fw - 1)
                    val d = depth[fy * fw + fx]
                    if (d > best) best = d
                }
            }
            return best.coerceIn(0f, 1f)
        }
    }
}
