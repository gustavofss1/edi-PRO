package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleAnchor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin math of the MediaPipe hand pipeline (palm detector + hand landmark model, Apache-2.0 models),
 * ported 1:1 from the reference implementation that was validated against MediaPipe itself:
 *
 * 1. [letterbox] + [fillPalmInput]: keep-aspect resize into 192x192 with a zero border (NHWC RGB 0..1),
 *    resampled exactly like PIL's antialiased bilinear filter.
 * 2. [decodePalms]: 2016 SSD anchors ([anchors]), sigmoid scores (logits clipped to ±100), boxes and 7 keypoints.
 * 3. [weightedNms] (IoU 0.3, score-weighted cluster average) and [unletterbox].
 * 4. [detectionToRoi]: rotation from keypoint 0 (wrist) to keypoint 2 (middle-finger MCP), target 90°, scale 2.6,
 *    shift_y -0.5, square on the long side.
 * 5. [sampleRotatedRoi]: bilinear crop of the rotated ROI into a 224x224x3 RGB 0..1 float buffer.
 * 6. [projectLandmarks]: 21 landmarks from the 224 crop back to the frame (normalised).
 * 7. [landmarksToRoi]: next-frame ROI from landmarks [LANDMARK_ROI_SUBSET], scale 2.0, shift_y -0.1.
 *
 * Plus hand-frame helpers used to stick an emitter to a spot on the hand ([handFrame], [toHandLocal],
 * [fromHandLocal], [nearestFingertip]).
 *
 * Coordinates: ROIs and landmarks are normalised to the frame (`x / W`, `y / H`) like MediaPipe; every
 * conversion takes the real frame W and H because normalised widths and heights use different scales.
 */
object HandTrackMath {

    const val PALM_INPUT_SIZE = 192
    const val LANDMARK_INPUT_SIZE = 224
    const val ANCHOR_COUNT = 2016
    /** Values per anchor in the raw box tensor: box (4) + 7 keypoints (14). */
    const val RAW_BOX_STRIDE = 18
    const val PALM_KEYPOINTS = 7
    const val LANDMARK_COUNT = 21
    const val DEFAULT_MIN_PALM_SCORE = 0.5f
    const val NMS_IOU_THRESHOLD = 0.3f
    /** Landmark model "presence" below this means the ROI lost the hand (run the palm detector again). */
    const val MIN_HAND_PRESENCE = 0.5f
    /** Fingertip snap distance, as a fraction of the hand size (see [nearestFingertip]). */
    const val DEFAULT_FINGERTIP_SNAP = 0.18f
    /**
     * A click on a hand that is not on a fingertip and lies within this fraction of the hand size from the palm centre
     * follows the palm centre ([ParticleAnchor.PALM_CENTER]); further out it follows the clicked spot on the hand. The
     * tracking job and the pick-mode hover ("palma") use this one value, so what the hover shows is what gets tracked.
     */
    const val PALM_CENTER_SNAP = 0.25f

    /**
     * A fingertip closer than this to the palm centre (fraction of the hand size) is curled into the palm, as in a
     * fist or a thumbs-up: a click there is on the fist, not on that hidden fingertip, so it is not snapped to it.
     * Measured on the reference photos: curled tips 0.02-0.21 of the hand size, extended fingers 0.58-0.66; the thumb
     * of an open hand is about 0.36.
     */
    const val MIN_EXTENDED_FINGERTIP = 0.25f

    /** Landmarks used to build the next frame's ROI. */
    val LANDMARK_ROI_SUBSET: IntArray = intArrayOf(0, 1, 2, 3, 5, 6, 9, 10, 13, 14, 17, 18)

    /** Wrist and the four finger MCP joints: their mean is the palm centre. */
    val PALM_CENTER_LANDMARKS: IntArray = intArrayOf(0, 5, 9, 13, 17)

    private val FINGERTIP_ANCHORS: List<ParticleAnchor> = listOf(
        ParticleAnchor.THUMB_TIP,
        ParticleAnchor.INDEX_TIP,
        ParticleAnchor.MIDDLE_TIP,
        ParticleAnchor.RING_TIP,
        ParticleAnchor.PINKY_TIP
    )

    /**
     * Palm width (index MCP to pinky MCP) over palm length (wrist to middle MCP) on a frontal hand; measured
     * 0.70-0.84 (median 0.80) with the reference pipeline on the test photos.
     */
    const val PALM_WIDTH_TO_LENGTH = 0.8f

    // ------------------------------------------------------------------------------------------------
    // Anchors
    // ------------------------------------------------------------------------------------------------

    /** SSD anchor centres, `x, y` interleaved, normalised to the 192 input: 24x24x2 + 12x12x6 = 2016. */
    val anchors: FloatArray by lazy { ssdAnchors() }

    /** Strides [8, 16, 16, 16], two anchors per layer of a stride group, fixed anchor size 1. */
    fun ssdAnchors(): FloatArray {
        val strides = intArrayOf(8, 16, 16, 16)
        val out = ArrayList<Float>(ANCHOR_COUNT * 2)
        var layer = 0
        while (layer < strides.size) {
            var last = layer
            var count = 0
            while (last < strides.size && strides[last] == strides[layer]) {
                count += 2
                last++
            }
            val fm = ceil(PALM_INPUT_SIZE.toDouble() / strides[layer]).toInt()
            for (y in 0 until fm) {
                for (x in 0 until fm) {
                    val ax = ((x + 0.5) / fm).toFloat()
                    val ay = ((y + 0.5) / fm).toFloat()
                    repeat(count) {
                        out.add(ax)
                        out.add(ay)
                    }
                }
            }
            layer = last
        }
        return out.toFloatArray()
    }

    // ------------------------------------------------------------------------------------------------
    // Letterbox (palm detector input)
    // ------------------------------------------------------------------------------------------------

    /**
     * Keep-aspect fit of a [srcW]x[srcH] frame into a [size]² square: the scaled image is [scaledW]x[scaledH]
     * pasted at ([padX], [padY]) on black.
     */
    class Letterbox(
        val srcW: Int,
        val srcH: Int,
        val size: Int,
        val scaledW: Int,
        val scaledH: Int,
        val padX: Int,
        val padY: Int
    ) {
        /** Normalised letterbox parameters `(scaledW/size, scaledH/size, padX/size, padY/size)`. */
        val scaleXNorm: Double get() = scaledW.toDouble() / size
        val scaleYNorm: Double get() = scaledH.toDouble() / size
        val padXNorm: Double get() = padX.toDouble() / size
        val padYNorm: Double get() = padY.toDouble() / size

        override fun toString(): String = "Letterbox(${srcW}x$srcH -> ${scaledW}x$scaledH at $padX,$padY in $size)"
    }

    fun letterbox(srcW: Int, srcH: Int, size: Int = PALM_INPUT_SIZE): Letterbox {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val scale = min(size.toDouble() / w, size.toDouble() / h)
        // Python round() = round half to even (kotlin.math.round).
        val nw = round(w * scale).toInt().coerceIn(1, size)
        val nh = round(h * scale).toInt().coerceIn(1, size)
        // int(round((size - n) / 2.0 - 0.0001)) == floor((size - n) / 2) for non-negative differences.
        val padX = (size - nw) / 2
        val padY = (size - nh) / 2
        return Letterbox(w, h, size, nw, nh, padX, padY)
    }

    /**
     * Fills [out] (`size*size*3`, NHWC, RGB 0..1, zero border) with the letterboxed frame. The resize is
     * PIL's antialiased bilinear filter in 8-bit fixed point, so the tensor equals the reference byte for byte.
     * [argb] is row-major `0xAARRGGBB` (alpha ignored).
     */
    fun fillPalmInput(argb: IntArray, srcW: Int, srcH: Int, lb: Letterbox, out: FloatArray) {
        val size = lb.size
        require(out.size >= size * size * 3) { "out deve ter ${size * size * 3} valores" }
        require(argb.size >= srcW * srcH) { "o quadro ARGB é menor que ${srcW}x$srcH" }
        out.fill(0f, 0, size * size * 3)
        val resized = resizeRgbBilinearPil(argb, srcW, srcH, lb.scaledW, lb.scaledH)
        for (y in 0 until lb.scaledH) {
            val ty = y + lb.padY
            if (ty < 0 || ty >= size) continue
            for (x in 0 until lb.scaledW) {
                val tx = x + lb.padX
                if (tx < 0 || tx >= size) continue
                val si = (y * lb.scaledW + x) * 3
                val o = (ty * size + tx) * 3
                out[o] = resized[si] / 255f
                out[o + 1] = resized[si + 1] / 255f
                out[o + 2] = resized[si + 2] / 255f
            }
        }
    }

    private const val PIL_PRECISION_BITS = 32 - 8 - 2

    private class PilCoeffs(val ksize: Int, val bounds: IntArray, val kk: IntArray)

    /** PIL `precompute_coeffs` (bilinear, support 1) followed by `normalize_coeffs_8bpc`. */
    private fun pilCoeffs(inSize: Int, outSize: Int): PilCoeffs {
        val scale = inSize.toDouble() / outSize
        val filterScale = max(scale, 1.0)
        val support = 1.0 * filterScale
        val ksize = ceil(support).toInt() * 2 + 1
        val bounds = IntArray(outSize * 2)
        val pre = DoubleArray(outSize * ksize)
        for (xx in 0 until outSize) {
            val center = (xx + 0.5) * scale
            var ww = 0.0
            val ss = 1.0 / filterScale
            var xmin = (center - support + 0.5).toInt()
            if (xmin < 0) xmin = 0
            var xmax = (center + support + 0.5).toInt()
            if (xmax > inSize) xmax = inSize
            xmax -= xmin
            val base = xx * ksize
            for (x in 0 until xmax) {
                var t = (x + xmin - center + 0.5) * ss
                if (t < 0.0) t = -t
                val wgt = if (t < 1.0) 1.0 - t else 0.0
                pre[base + x] = wgt
                ww += wgt
            }
            if (ww != 0.0) {
                for (x in 0 until xmax) pre[base + x] /= ww
            }
            bounds[xx * 2] = xmin
            bounds[xx * 2 + 1] = xmax
        }
        val one = (1 shl PIL_PRECISION_BITS).toDouble()
        val kk = IntArray(pre.size) { i ->
            val v = pre[i]
            if (v < 0) (-0.5 + v * one).toInt() else (0.5 + v * one).toInt()
        }
        return PilCoeffs(ksize, bounds, kk)
    }

    private fun pilClip8(v: Int): Int = when {
        v >= (1 shl PIL_PRECISION_BITS shl 8) -> 255
        v <= 0 -> 0
        else -> v shr PIL_PRECISION_BITS
    }

    /** PIL `Image.resize(..., BILINEAR)` for RGB: horizontal pass, then vertical pass, 8-bit fixed point. */
    private fun resizeRgbBilinearPil(argb: IntArray, srcW: Int, srcH: Int, outW: Int, outH: Int): IntArray {
        // Unpack to 3 channels.
        var cur = IntArray(srcW * srcH * 3)
        for (i in 0 until srcW * srcH) {
            val p = argb[i]
            cur[i * 3] = (p ushr 16) and 0xFF
            cur[i * 3 + 1] = (p ushr 8) and 0xFF
            cur[i * 3 + 2] = p and 0xFF
        }
        var curW = srcW
        var curH = srcH
        val needH = outW != srcW
        val needV = outH != srcH
        if (!needH && !needV) return cur
        val horiz = pilCoeffs(srcW, outW)
        val vert = pilCoeffs(srcH, outH)
        val yFirst = vert.bounds[0]
        val yLast = vert.bounds[outH * 2 - 2] + vert.bounds[outH * 2 - 1]
        val vBounds = vert.bounds.copyOf()
        val half = 1 shl (PIL_PRECISION_BITS - 1)
        if (needH) {
            for (i in 0 until outH) vBounds[i * 2] -= yFirst
            val tmpH = yLast - yFirst
            val tmp = IntArray(outW * tmpH * 3)
            for (yy in 0 until tmpH) {
                val srcRow = (yy + yFirst) * curW
                for (xx in 0 until outW) {
                    val xmin = horiz.bounds[xx * 2]
                    val xmax = horiz.bounds[xx * 2 + 1]
                    val kb = xx * horiz.ksize
                    var s0 = half
                    var s1 = half
                    var s2 = half
                    for (x in 0 until xmax) {
                        val k = horiz.kk[kb + x]
                        val si = (srcRow + x + xmin) * 3
                        s0 += cur[si] * k
                        s1 += cur[si + 1] * k
                        s2 += cur[si + 2] * k
                    }
                    val o = (yy * outW + xx) * 3
                    tmp[o] = pilClip8(s0)
                    tmp[o + 1] = pilClip8(s1)
                    tmp[o + 2] = pilClip8(s2)
                }
            }
            cur = tmp
            curW = outW
            curH = tmpH
        }
        if (needV) {
            val res = IntArray(curW * outH * 3)
            for (yy in 0 until outH) {
                val ymin = vBounds[yy * 2]
                val ymax = vBounds[yy * 2 + 1]
                val kb = yy * vert.ksize
                for (xx in 0 until curW) {
                    var s0 = half
                    var s1 = half
                    var s2 = half
                    for (y in 0 until ymax) {
                        val k = vert.kk[kb + y]
                        val si = ((y + ymin) * curW + xx) * 3
                        s0 += cur[si] * k
                        s1 += cur[si + 1] * k
                        s2 += cur[si + 2] * k
                    }
                    val o = (yy * curW + xx) * 3
                    res[o] = pilClip8(s0)
                    res[o + 1] = pilClip8(s1)
                    res[o + 2] = pilClip8(s2)
                }
            }
            cur = res
            curH = outH
        }
        check(curW == outW && curH == outH)
        return cur
    }

    // ------------------------------------------------------------------------------------------------
    // Palm decode + NMS
    // ------------------------------------------------------------------------------------------------

    /**
     * One palm: box and 7 keypoints (`x, y` interleaved; 0 = wrist, 2 = middle-finger MCP), normalised to
     * the letterboxed 192 input (or to the frame after [unletterbox]).
     */
    class PalmDetection(
        val score: Float,
        val xMin: Float,
        val yMin: Float,
        val xMax: Float,
        val yMax: Float,
        val keypoints: FloatArray
    ) {
        val centerX: Float get() = (xMin + xMax) / 2f
        val centerY: Float get() = (yMin + yMax) / 2f

        fun keypointX(k: Int): Float = keypoints[2 * k]
        fun keypointY(k: Int): Float = keypoints[2 * k + 1]

        override fun toString(): String = "PalmDetection(score=$score, box=[$xMin, $yMin, $xMax, $yMax])"
    }

    fun sigmoidClipped(logit: Float): Double = 1.0 / (1.0 + exp(-logit.toDouble().coerceIn(-100.0, 100.0)))

    /**
     * Decodes the raw palm tensors: [rawBoxes] `[2016 * 18]` (Identity) and [rawScores] `[2016]` logits
     * (Identity_1). Keeps anchors with `sigmoid(clip(logit, ±100)) >= minScore`, in anchor order.
     */
    fun decodePalms(rawBoxes: FloatArray, rawScores: FloatArray, minScore: Float = DEFAULT_MIN_PALM_SCORE): List<PalmDetection> {
        require(rawBoxes.size >= ANCHOR_COUNT * RAW_BOX_STRIDE) { "rawBoxes deve ter ${ANCHOR_COUNT * RAW_BOX_STRIDE} valores" }
        require(rawScores.size >= ANCHOR_COUNT) { "rawScores deve ter $ANCHOR_COUNT valores" }
        val a = anchors
        val p = PALM_INPUT_SIZE.toFloat()
        val out = ArrayList<PalmDetection>()
        for (i in 0 until ANCHOR_COUNT) {
            val score = sigmoidClipped(rawScores[i])
            if (score < minScore) continue
            val r = i * RAW_BOX_STRIDE
            val ax = a[2 * i]
            val ay = a[2 * i + 1]
            val xc = rawBoxes[r] / p + ax
            val yc = rawBoxes[r + 1] / p + ay
            val w = rawBoxes[r + 2] / p
            val h = rawBoxes[r + 3] / p
            val kps = FloatArray(PALM_KEYPOINTS * 2)
            for (k in 0 until PALM_KEYPOINTS) {
                kps[2 * k] = rawBoxes[r + 4 + 2 * k] / p + ax
                kps[2 * k + 1] = rawBoxes[r + 5 + 2 * k] / p + ay
            }
            out.add(PalmDetection(score.toFloat(), xc - w / 2f, yc - h / 2f, xc + w / 2f, yc + h / 2f, kps))
        }
        return out
    }

    fun iou(a: PalmDetection, b: PalmDetection): Double {
        val ix = max(0.0, min(a.xMax, b.xMax).toDouble() - max(a.xMin, b.xMin).toDouble())
        val iy = max(0.0, min(a.yMax, b.yMax).toDouble() - max(a.yMin, b.yMin).toDouble())
        val inter = ix * iy
        val ua = (a.xMax - a.xMin).toDouble() * (a.yMax - a.yMin) + (b.xMax - b.xMin).toDouble() * (b.yMax - b.yMin) - inter
        return if (ua > 0) inter / ua else 0.0
    }

    /** MediaPipe weighted NMS: each cluster (IoU > threshold with its best box) becomes its score-weighted average. */
    fun weightedNms(dets: List<PalmDetection>, iouThreshold: Float = NMS_IOU_THRESHOLD): List<PalmDetection> {
        var remaining = dets.sortedByDescending { it.score }
        val out = ArrayList<PalmDetection>()
        while (remaining.isNotEmpty()) {
            val top = remaining[0]
            val cluster = ArrayList<PalmDetection>()
            val rest = ArrayList<PalmDetection>()
            for (d in remaining) {
                if (iou(d, top) > iouThreshold) cluster.add(d) else rest.add(d)
            }
            if (cluster.isEmpty()) {
                // Degenerate (zero-area) top box: keep it alone instead of dividing by zero.
                cluster.add(top)
                rest.remove(top)
            }
            var wsum = 0.0
            for (d in cluster) wsum += d.score
            if (wsum <= 0.0) wsum = 1.0
            var x0 = 0.0
            var y0 = 0.0
            var x1 = 0.0
            var y1 = 0.0
            val kps = DoubleArray(PALM_KEYPOINTS * 2)
            for (d in cluster) {
                val s = d.score.toDouble()
                x0 += d.xMin * s
                y0 += d.yMin * s
                x1 += d.xMax * s
                y1 += d.yMax * s
                for (j in kps.indices) kps[j] += d.keypoints[j] * s
            }
            out.add(
                PalmDetection(
                    score = top.score,
                    xMin = (x0 / wsum).toFloat(),
                    yMin = (y0 / wsum).toFloat(),
                    xMax = (x1 / wsum).toFloat(),
                    yMax = (y1 / wsum).toFloat(),
                    keypoints = FloatArray(kps.size) { (kps[it] / wsum).toFloat() }
                )
            )
            remaining = rest
        }
        return out
    }

    /** Letterboxed-input coordinates -> frame-normalised coordinates. */
    fun unletterbox(det: PalmDetection, lb: Letterbox): PalmDetection {
        val sx = lb.scaleXNorm.toFloat()
        val sy = lb.scaleYNorm.toFloat()
        val px = lb.padXNorm.toFloat()
        val py = lb.padYNorm.toFloat()
        val kps = FloatArray(det.keypoints.size)
        for (k in 0 until det.keypoints.size / 2) {
            kps[2 * k] = (det.keypoints[2 * k] - px) / sx
            kps[2 * k + 1] = (det.keypoints[2 * k + 1] - py) / sy
        }
        return PalmDetection(
            det.score,
            (det.xMin - px) / sx,
            (det.yMin - py) / sy,
            (det.xMax - px) / sx,
            (det.yMax - py) / sy,
            kps
        )
    }

    /** Decode + weighted NMS + unletterbox: palms in frame-normalised coordinates, best first. */
    fun detectPalms(
        rawBoxes: FloatArray,
        rawScores: FloatArray,
        lb: Letterbox,
        minScore: Float = DEFAULT_MIN_PALM_SCORE
    ): List<PalmDetection> = weightedNms(decodePalms(rawBoxes, rawScores, minScore)).map { unletterbox(it, lb) }

    // ------------------------------------------------------------------------------------------------
    // ROIs
    // ------------------------------------------------------------------------------------------------

    /** Rotated rectangle normalised to the frame (centre and size over W/H), rotation in radians (clockwise). */
    data class HandRoi(
        val xCenter: Double,
        val yCenter: Double,
        val width: Double,
        val height: Double,
        val rotation: Double
    ) {
        /** The 4 corners in frame pixels (`x, y` interleaved: top-left, top-right, bottom-right, bottom-left). */
        fun cornersPx(frameW: Int, frameH: Int): DoubleArray {
            val cx = xCenter * frameW
            val cy = yCenter * frameH
            val hw = width * frameW / 2.0
            val hh = height * frameH / 2.0
            val c = cos(rotation)
            val s = sin(rotation)
            val out = DoubleArray(8)
            val sx = doubleArrayOf(-hw, hw, hw, -hw)
            val sy = doubleArrayOf(-hh, -hh, hh, hh)
            for (i in 0 until 4) {
                out[2 * i] = cx + sx[i] * c - sy[i] * s
                out[2 * i + 1] = cy + sx[i] * s + sy[i] * c
            }
            return out
        }

        /** True when frame pixel ([x], [y]) lies inside the rotated rectangle. */
        fun containsPx(x: Double, y: Double, frameW: Int, frameH: Int): Boolean {
            val dx = x - xCenter * frameW
            val dy = y - yCenter * frameH
            val c = cos(rotation)
            val s = sin(rotation)
            val lx = dx * c + dy * s
            val ly = -dx * s + dy * c
            return abs(lx) <= width * frameW / 2.0 && abs(ly) <= height * frameH / 2.0
        }
    }

    /** Wraps an angle into [-π, π). */
    fun normRad(a: Double): Double = a - 2.0 * PI * floor((a + PI) / (2.0 * PI))

    /** MediaPipe RectTransformationCalculator (shift_x = 0, square_long = true). */
    fun transformRect(rect: HandRoi, frameW: Int, frameH: Int, scale: Double, shiftY: Double): HandRoi {
        val w = frameW.toDouble()
        val h = frameH.toDouble()
        val xShift = (-h * rect.height * shiftY * sin(rect.rotation)) / w
        val yShift = (h * rect.height * shiftY * cos(rect.rotation)) / h
        val longSide = max(rect.width * w, rect.height * h)
        return HandRoi(
            xCenter = rect.xCenter + xShift,
            yCenter = rect.yCenter + yShift,
            width = longSide / w * scale,
            height = longSide / h * scale,
            rotation = rect.rotation
        )
    }

    /** Palm detection (frame-normalised) -> landmark ROI: rotation wrist→middle MCP to 90°, scale 2.6, shift -0.5. */
    fun detectionToRoi(det: PalmDetection, frameW: Int, frameH: Int): HandRoi {
        val xc = (det.xMin + det.xMax) / 2.0
        val yc = (det.yMin + det.yMax) / 2.0
        val bw = (det.xMax - det.xMin).toDouble()
        val bh = (det.yMax - det.yMin).toDouble()
        val x0 = det.keypointX(0).toDouble() * frameW
        val y0 = det.keypointY(0).toDouble() * frameH
        val x1 = det.keypointX(2).toDouble() * frameW
        val y1 = det.keypointY(2).toDouble() * frameH
        val rot = normRad(PI / 2.0 - atan2(-(y1 - y0), x1 - x0))
        return transformRect(HandRoi(xc, yc, bw, bh, rot), frameW, frameH, 2.6, -0.5)
    }

    /**
     * Bilinear sample of the rotated [roi] into [out] (`size*size*3`, NHWC RGB 0..1); pixels outside the
     * frame are black. [argb] is the frame, row-major `0xAARRGGBB`, [frameW]x[frameH].
     */
    fun sampleRotatedRoi(
        argb: IntArray,
        frameW: Int,
        frameH: Int,
        roi: HandRoi,
        out: FloatArray,
        size: Int = LANDMARK_INPUT_SIZE
    ) {
        require(out.size >= size * size * 3) { "out deve ter ${size * size * 3} valores" }
        require(argb.size >= frameW * frameH) { "o quadro ARGB é menor que ${frameW}x$frameH" }
        val cx = roi.xCenter * frameW
        val cy = roi.yCenter * frameH
        val rw = roi.width * frameW
        val rh = roi.height * frameH
        val c = cos(roi.rotation)
        val s = sin(roi.rotation)
        val uCol = DoubleArray(size) { ((it + 0.5) / size - 0.5) * rw }
        val uRow = DoubleArray(size) { ((it + 0.5) / size - 0.5) * rh }
        for (row in 0 until size) {
            val dv = uRow[row]
            for (col in 0 until size) {
                val du = uCol[col]
                val x = cx + du * c - dv * s - 0.5
                val y = cy + du * s + dv * c - 0.5
                val x0 = floor(x)
                val y0 = floor(y)
                val fx = x - x0
                val fy = y - y0
                val ix = x0.toInt()
                val iy = y0.toInt()
                val w00 = (1 - fx) * (1 - fy)
                val w01 = fx * (1 - fy)
                val w10 = (1 - fx) * fy
                val w11 = fx * fy
                val o = (row * size + col) * 3
                for (ch in 0 until 3) {
                    val shift = 16 - 8 * ch
                    val p00 = channel(argb, frameW, frameH, ix, iy, shift)
                    val p01 = channel(argb, frameW, frameH, ix + 1, iy, shift)
                    val p10 = channel(argb, frameW, frameH, ix, iy + 1, shift)
                    val p11 = channel(argb, frameW, frameH, ix + 1, iy + 1, shift)
                    out[o + ch] = (p00 * w00 + p01 * w01 + p10 * w10 + p11 * w11).toFloat()
                }
            }
        }
    }

    private fun channel(argb: IntArray, w: Int, h: Int, x: Int, y: Int, shift: Int): Double {
        if (x < 0 || x >= w || y < 0 || y >= h) return 0.0
        val v = (argb[y * w + x] ushr shift) and 0xFF
        return (v.toFloat() / 255f).toDouble()
    }

    /**
     * Landmark model output (`[63]`: x, y, z per landmark in 224-crop px) -> 21 frame-normalised points
     * (`x, y` interleaved, 42 floats).
     */
    fun projectLandmarks(lm224: FloatArray, roi: HandRoi, size: Int = LANDMARK_INPUT_SIZE): FloatArray {
        require(lm224.size >= LANDMARK_COUNT * 3) { "lm224 deve ter ${LANDMARK_COUNT * 3} valores" }
        val c = cos(roi.rotation)
        val s = sin(roi.rotation)
        val out = FloatArray(LANDMARK_COUNT * 2)
        for (k in 0 until LANDMARK_COUNT) {
            val x = lm224[3 * k] / size.toDouble() - 0.5
            val y = lm224[3 * k + 1] / size.toDouble() - 0.5
            out[2 * k] = ((c * x - s * y) * roi.width + roi.xCenter).toFloat()
            out[2 * k + 1] = ((s * x + c * y) * roi.height + roi.yCenter).toFloat()
        }
        return out
    }

    /**
     * Next-frame ROI from frame-normalised landmarks ([points], 42 floats): rotation from the wrist toward
     * the middle of the index/ring MCPs and the middle MCP, axis-aligned bounds of [LANDMARK_ROI_SUBSET] in
     * the hand-aligned frame, then scale 2.0 and shift_y -0.1.
     */
    fun landmarksToRoi(points: FloatArray, frameW: Int, frameH: Int): HandRoi {
        require(points.size >= LANDMARK_COUNT * 2) { "points deve ter ${LANDMARK_COUNT * 2} valores" }
        val w = frameW.toDouble()
        val h = frameH.toDouble()
        val n = LANDMARK_ROI_SUBSET.size
        val px = DoubleArray(n) { points[2 * LANDMARK_ROI_SUBSET[it]].toDouble() }
        val py = DoubleArray(n) { points[2 * LANDMARK_ROI_SUBSET[it] + 1].toDouble() }
        val x0 = px[0] * w
        val y0 = py[0] * h
        val x1 = ((px[4] + px[8]) / 2.0 + px[6]) / 2.0 * w
        val y1 = ((py[4] + py[8]) / 2.0 + py[6]) / 2.0 * h
        val rot = normRad(PI / 2.0 - atan2(-(y1 - y0), x1 - x0))
        val rev = normRad(-rot)
        val acx = (px.max() + px.min()) / 2.0
        val acy = (py.max() + py.min()) / 2.0
        val cr = cos(rev)
        val sr = sin(rev)
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val ox = (px[i] - acx) * w
            val oy = (py[i] - acy) * h
            val qx = ox * cr - oy * sr
            val qy = ox * sr + oy * cr
            minX = min(minX, qx)
            maxX = max(maxX, qx)
            minY = min(minY, qy)
            maxY = max(maxY, qy)
        }
        val pcx = (maxX + minX) / 2.0
        val pcy = (maxY + minY) / 2.0
        val cx = pcx * cos(rot) - pcy * sin(rot) + w * acx
        val cy = pcx * sin(rot) + pcy * cos(rot) + h * acy
        val rect = HandRoi(cx / w, cy / h, (maxX - minX) / w, (maxY - minY) / h, rot)
        return transformRect(rect, frameW, frameH, 2.0, -0.1)
    }

    /** Frame-normalised points (`x, y` interleaved) -> frame pixels. */
    fun landmarksToPixels(points: FloatArray, frameW: Int, frameH: Int): FloatArray =
        FloatArray(points.size) { i -> if (i % 2 == 0) points[i] * frameW else points[i] * frameH }

    /**
     * Index of the palm that best matches a click at frame pixel ([x], [y]): a palm whose landmark ROI
     * contains the click, or whose box centre is within [maxDistanceNorm] of the frame's short side; ties go to
     * the nearest, then the highest score. -1 when no palm is near.
     */
    fun pickPalmNearPoint(
        palms: List<PalmDetection>,
        frameW: Int,
        frameH: Int,
        x: Float,
        y: Float,
        maxDistanceNorm: Float = 0.12f
    ): Int {
        var best = -1
        var bestCost = Double.POSITIVE_INFINITY
        val shortSide = min(frameW, frameH).coerceAtLeast(1).toDouble()
        for ((i, p) in palms.withIndex()) {
            val dist = hypot(p.centerX.toDouble() * frameW - x, p.centerY.toDouble() * frameH - y) / shortSide
            val inside = detectionToRoi(p, frameW, frameH).containsPx(x.toDouble(), y.toDouble(), frameW, frameH)
            if (!inside && dist > maxDistanceNorm) continue
            // Containing palms always beat merely-near ones; then distance, then score.
            val cost = (if (inside) 0.0 else 10.0) + dist - p.score * 1e-3
            if (cost < bestCost) {
                bestCost = cost
                best = i
            }
        }
        return best
    }

    // ------------------------------------------------------------------------------------------------
    // Hand frame (emitter anchoring)
    // ------------------------------------------------------------------------------------------------

    /**
     * A similarity frame attached to the hand, in frame pixels: origin = palm centre (mean of the wrist and
     * the four MCPs), x axis = wrist → middle-finger MCP direction ([angleRad], screen convention: 0 = right,
     * clockwise positive), unit = [size].
     *
     * [size] is the hand length, about 2 × the palm length. To stay stable when the palm turns (foreshortening),
     * it is `2 × max(|wrist − middle MCP|, |index MCP − pinky MCP| / 0.8)`: a palm seen edge-on keeps its
     * length, a hand pointing at the camera keeps its width, and on a frontal hand both agree.
     */
    class HandFrame(val centerX: Float, val centerY: Float, val size: Float, val angleRad: Float) {
        val angleDeg: Float get() = (angleRad * 180.0 / PI).toFloat()

        override fun toString(): String = "HandFrame(c=($centerX, $centerY), size=$size, angle=${angleDeg}°)"
    }

    private fun lmX(lm: FloatArray, i: Int): Float = lm[2 * i]
    private fun lmY(lm: FloatArray, i: Int): Float = lm[2 * i + 1]

    /** A tracked point this close to the frame border (hand sizes) is not trusted ([anchorClippedAtBorder]). */
    const val BORDER_ANCHOR_MARGIN = 0.1f
    /** A hand reaching past the border this far (hand sizes)... */
    const val BORDER_PAST_FRACTION = 0.05f
    /** ...makes the points within this many hand sizes of that side untrusted too. */
    const val BORDER_REACH_MARGIN = 0.5f

    /**
     * True when landmarks ([landmarksPx], 42 floats, frame pixels) cannot place the tracked point ([anchorX],
     * [anchorY]) at the border of a [frameW] × [frameH] frame: the point is within [BORDER_ANCHOR_MARGIN] hand sizes of
     * the border (or past it), or the hand reaches more than [BORDER_PAST_FRACTION] past a border and the point is
     * within [BORDER_REACH_MARGIN] of that side. The landmark model keeps a confident hand while it leaves the picture,
     * extrapolating it (66 px of drift out of the frame on a real clip), so such a frame counts as lost. A hand cut by
     * the border far from the point (a wrist below the frame, the tip well inside) is still trusted.
     */
    fun anchorClippedAtBorder(
        landmarksPx: FloatArray,
        frameW: Int,
        frameH: Int,
        anchorX: Float,
        anchorY: Float,
        handSize: Float
    ): Boolean {
        if (!anchorX.isFinite() || !anchorY.isFinite()) return true
        val w = frameW.toFloat()
        val h = frameH.toFloat()
        val size = if (handSize.isFinite()) handSize.coerceAtLeast(1f) else 1f
        val m = max(2f, BORDER_ANCHOR_MARGIN * size)
        if (anchorX < m || anchorX > w - m || anchorY < m || anchorY > h - m) return true
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until min(LANDMARK_COUNT, landmarksPx.size / 2)) {
            val x = landmarksPx[2 * i]
            val y = landmarksPx[2 * i + 1]
            if (!x.isFinite() || !y.isFinite()) continue
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        if (minX > maxX) return false
        val past = BORDER_PAST_FRACTION * size
        val reach = BORDER_REACH_MARGIN * size
        return (minX < -past && anchorX < reach) || (maxX > w + past && anchorX > w - reach) ||
            (minY < -past && anchorY < reach) || (maxY > h + past && anchorY > h - reach)
    }

    /** Hand frame of 21 landmarks in pixels (`x, y` interleaved, 42 floats). */
    fun handFrame(landmarksPx: FloatArray): HandFrame {
        require(landmarksPx.size >= LANDMARK_COUNT * 2) { "landmarks deve ter ${LANDMARK_COUNT * 2} valores (x, y de cada ponto)" }
        var sx = 0.0
        var sy = 0.0
        for (i in PALM_CENTER_LANDMARKS) {
            sx += lmX(landmarksPx, i)
            sy += lmY(landmarksPx, i)
        }
        val cx = (sx / PALM_CENTER_LANDMARKS.size).toFloat()
        val cy = (sy / PALM_CENTER_LANDMARKS.size).toFloat()
        val dx = (lmX(landmarksPx, 9) - lmX(landmarksPx, 0)).toDouble()
        val dy = (lmY(landmarksPx, 9) - lmY(landmarksPx, 0)).toDouble()
        val palmLength = hypot(dx, dy)
        val palmWidth = hypot(
            (lmX(landmarksPx, 17) - lmX(landmarksPx, 5)).toDouble(),
            (lmY(landmarksPx, 17) - lmY(landmarksPx, 5)).toDouble()
        )
        val size = (2.0 * max(palmLength, palmWidth / PALM_WIDTH_TO_LENGTH)).toFloat().coerceAtLeast(1e-3f)
        val angle = if (palmLength > 1e-9) atan2(dy, dx).toFloat() else 0f
        return HandFrame(cx, cy, size, angle)
    }

    /** Pixel -> hand-local coordinates (origin palm centre, axes turned with the hand, unit = hand size). */
    fun toHandLocal(frame: HandFrame, x: Float, y: Float): Pair<Float, Float> {
        val dx = (x - frame.centerX).toDouble()
        val dy = (y - frame.centerY).toDouble()
        val c = cos(frame.angleRad.toDouble())
        val s = sin(frame.angleRad.toDouble())
        val inv = 1.0 / frame.size.coerceAtLeast(1e-3f)
        return Pair(((dx * c + dy * s) * inv).toFloat(), ((-dx * s + dy * c) * inv).toFloat())
    }

    /** Hand-local coordinates -> pixel (inverse of [toHandLocal]). */
    fun fromHandLocal(frame: HandFrame, localX: Float, localY: Float): Pair<Float, Float> {
        val c = cos(frame.angleRad.toDouble())
        val s = sin(frame.angleRad.toDouble())
        val size = frame.size.toDouble()
        val x = frame.centerX + (localX * c - localY * s) * size
        val y = frame.centerY + (localX * s + localY * c) * size
        return Pair(x.toFloat(), y.toFloat())
    }

    /**
     * Anchor for a click at ([x], [y]) on a hand ([landmarks] in the same pixel units, 42 floats): the nearest
     * extended fingertip when it is within [snapFraction] × hand size, otherwise [ParticleAnchor.POINT] (the clicked
     * spot itself, to be stored with [toHandLocal]). Fingertips curled into the palm ([MIN_EXTENDED_FINGERTIP]) are
     * never snapped to.
     */
    fun nearestFingertip(
        landmarks: FloatArray,
        x: Float,
        y: Float,
        snapFraction: Float = DEFAULT_FINGERTIP_SNAP
    ): ParticleAnchor {
        val frame = handFrame(landmarks)
        val minExtended = MIN_EXTENDED_FINGERTIP.toDouble() * frame.size
        var best: ParticleAnchor = ParticleAnchor.POINT
        var bestDist = Double.POSITIVE_INFINITY
        var indexDist = Double.POSITIVE_INFINITY
        for (anchor in FINGERTIP_ANCHORS) {
            val i = anchor.landmarkIndex
            val fromPalm = hypot((lmX(landmarks, i) - frame.centerX).toDouble(), (lmY(landmarks, i) - frame.centerY).toDouble())
            if (fromPalm < minExtended) continue
            val d = hypot((lmX(landmarks, i) - x).toDouble(), (lmY(landmarks, i) - y).toDouble())
            if (anchor == ParticleAnchor.INDEX_TIP) indexDist = d
            if (d < bestDist) {
                bestDist = d
                best = anchor
            }
        }
        // Fingertips that (almost) coincide, as on a small flat hand: the index is what people point with.
        if (best != ParticleAnchor.INDEX_TIP && indexDist - bestDist <= FINGERTIP_TIE_FRACTION.toDouble() * frame.size) {
            best = ParticleAnchor.INDEX_TIP
            bestDist = indexDist
        }
        return if (bestDist <= snapFraction.toDouble() * frame.size) best else ParticleAnchor.POINT
    }

    /**
     * Fingertips closer to the click than the index by at most this much (hand sizes) count as a tie: only tips that
     * practically coincide, where following either is the same. Not wider: on the small flat hand of pose_kb2 the model's
     * index tip sits 0.04-0.06 hand sizes further from a click on the real index tip than its ring tip, and a tie of 0.07
     * moved the fire 16 px (1080p) off the clicked fingertip (mean error 1.6 -> 15.7 px).
     */
    const val FINGERTIP_TIE_FRACTION = 0.03f

    /**
     * Pixel position of [anchor] on a hand: palm centre, a landmark (wrist, fingertips) or, for
     * [ParticleAnchor.POINT], the hand-local spot ([localX], [localY]).
     */
    fun anchorPosition(landmarks: FloatArray, anchor: ParticleAnchor, localX: Float = 0f, localY: Float = 0f): Pair<Float, Float> {
        val frame = handFrame(landmarks)
        return when {
            anchor == ParticleAnchor.POINT -> fromHandLocal(frame, localX, localY)
            anchor.landmarkIndex in 0 until LANDMARK_COUNT ->
                Pair(lmX(landmarks, anchor.landmarkIndex), lmY(landmarks, anchor.landmarkIndex))
            else -> Pair(frame.centerX, frame.centerY)
        }
    }

    /** Mean squared distance between two landmark sets (pixels), e.g. to check that a new ROI still holds the hand. */
    fun landmarkRmsDistance(a: FloatArray, b: FloatArray): Double {
        val n = min(a.size, b.size) / 2
        if (n == 0) return 0.0
        var sum = 0.0
        for (i in 0 until n) {
            val dx = (a[2 * i] - b[2 * i]).toDouble()
            val dy = (a[2 * i + 1] - b[2 * i + 1]).toDouble()
            sum += dx * dx + dy * dy
        }
        return sqrt(sum / n)
    }
}
