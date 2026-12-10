package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
/**
 * Normalized `[0..1]` detected face bounding box in source image coordinates.
 */
data class DetectedFaceBox(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val score: Float
) {
    val cx: Float get() = (x1 + x2) * 0.5f
    val cy: Float get() = (y1 + y2) * 0.5f
    val width: Float get() = (x2 - x1).coerceAtLeast(0f)
    val height: Float get() = (y2 - y1).coerceAtLeast(0f)
    val area: Float get() = width * height
}

/**
 * Unified destination draw rectangle for rendering a cropped & zoomed source frame focused at `(focusX, focusY)`.
 */
data class FocusDrawBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/**
 * Pure Kotlin/JVM math for OpenCV YuNet face decoding, IoU NMS, primary speaker tracking,
 * motion-centroid fallback, zero-phase bidirectional gimbal smoothing, and focus crop geometry.
 */
object AutoReframeMath {

    /**
     * Decodes multi-scale YuNet (`stride = 8, 16, 32`) output tensors into NMS-filtered normalized
     * [DetectedFaceBox]es in source image `[0..1]` coordinates, compensating for square letterbox padding.
     */
    fun decodeYuNetOutputs(
        clsByStride: Map<Int, FloatArray>,
        objByStride: Map<Int, FloatArray>,
        bboxByStride: Map<Int, FloatArray>,
        inputSize: Int = 640,
        padX: Float = 0f,
        padY: Float = 0f,
        scaledSrcW: Float = inputSize.toFloat(),
        scaledSrcH: Float = inputSize.toFloat(),
        scoreThreshold: Float = 0.52f,
        nmsIouThreshold: Float = 0.35f
    ): List<DetectedFaceBox> {
        val candidates = ArrayList<DetectedFaceBox>(16)
        val safeScaledW = scaledSrcW.coerceAtLeast(1f)
        val safeScaledH = scaledSrcH.coerceAtLeast(1f)

        for (stride in intArrayOf(8, 16, 32)) {
            val cls = clsByStride[stride] ?: continue
            val obj = objByStride[stride] ?: continue
            val bbox = bboxByStride[stride] ?: continue
            val gridW = inputSize / stride
            val gridH = inputSize / stride
            val cells = gridW * gridH
            if (cls.size < cells || obj.size < cells || bbox.size < cells * 4) continue

            for (idx in 0 until cells) {
                val cScore = cls[idx].coerceIn(0f, 1f)
                val oScore = obj[idx].coerceIn(0f, 1f)
                val score = sqrt(cScore * oScore)
                if (score < scoreThreshold) continue

                val row = idx / gridW
                val col = idx % gridW
                val bOff = idx * 4
                val dx = bbox[bOff]
                val dy = bbox[bOff + 1]
                val dw = bbox[bOff + 2].coerceIn(-6f, 6f)
                val dh = bbox[bOff + 3].coerceIn(-6f, 6f)

                val cxPx = (col + dx) * stride
                val cyPx = (row + dy) * stride
                val wPx = exp(dw.toDouble()).toFloat() * stride
                val hPx = exp(dh.toDouble()).toFloat() * stride

                // Un-letterbox from 640x640 padded canvas back into original image [0..1]
                val x1 = ((cxPx - wPx * 0.5f - padX) / safeScaledW).coerceIn(0f, 1f)
                val y1 = ((cyPx - hPx * 0.5f - padY) / safeScaledH).coerceIn(0f, 1f)
                val x2 = ((cxPx + wPx * 0.5f - padX) / safeScaledW).coerceIn(0f, 1f)
                val y2 = ((cyPx + hPx * 0.5f - padY) / safeScaledH).coerceIn(0f, 1f)
                if (x2 - x1 >= 0.015f && y2 - y1 >= 0.015f) {
                    candidates.add(DetectedFaceBox(x1, y1, x2, y2, score))
                }
            }
        }
        return applyNms(candidates, nmsIouThreshold)
    }

    fun applyNms(boxes: List<DetectedFaceBox>, iouThreshold: Float): List<DetectedFaceBox> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.score }
        val kept = ArrayList<DetectedFaceBox>(sorted.size)
        val suppressed = BooleanArray(sorted.size)

        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                if (computeIou(a, sorted[j]) > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    fun computeIou(a: DetectedFaceBox, b: DetectedFaceBox): Float {
        val ix1 = max(a.x1, b.x1)
        val iy1 = max(a.y1, b.y1)
        val ix2 = min(a.x2, b.x2)
        val iy2 = min(a.y2, b.y2)
        val inter = max(0f, ix2 - ix1) * max(0f, iy2 - iy1)
        if (inter <= 0f) return 0f
        val union = a.area + b.area - inter
        return if (union > 1e-6f) inter / union else 0f
    }

    /**
     * Selects the primary tracked face using size × confidence × spatial proximity to the
     * previous focus point so the virtual camera stays locked onto the main speaker.
     */
    fun pickPrimaryTrackedFace(
        faces: List<DetectedFaceBox>,
        prevFocusX: Float,
        prevFocusY: Float
    ): DetectedFaceBox? {
        if (faces.isEmpty()) return null
        if (faces.size == 1) return faces.first()
        return faces.maxByOrNull { f ->
            val dx = f.cx - prevFocusX
            val dy = f.cy - prevFocusY
            val dist = sqrt(dx * dx + dy * dy)
            val proximityBonus = 1f / (1f + dist * 2.2f)
            val sizeWeight = sqrt(f.area.coerceAtLeast(0.001f))
            f.score * sizeWeight * (0.55f + 0.45f * proximityBonus)
        }
    }

    /**
     * Fallback moving-subject centroid when no human face is visible in a frame (e.g., pets, cars, products).
     * Returns `null` if frame motion is below noise floor.
     */
    fun computeMotionCentroid(
        prevLuma: ByteArray,
        curLuma: ByteArray,
        w: Int,
        h: Int
    ): Pair<Float, Float>? {
        if (prevLuma.size != curLuma.size || prevLuma.size < w * h) return null
        var sumW = 0.0
        var sumX = 0.0
        var sumY = 0.0
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val diff = abs((curLuma[row + x].toInt() and 0xFF) - (prevLuma[row + x].toInt() and 0xFF))
                if (diff > 20) {
                    val weight = (diff - 20).toDouble()
                    sumW += weight
                    sumX += x * weight
                    sumY += y * weight
                }
            }
        }
        val minMotionMass = (w * h) * 0.45
        if (sumW < minMotionMass) return null
        val nx = (sumX / sumW / (w - 1).coerceAtLeast(1)).toFloat().coerceIn(0.12f, 0.88f)
        val ny = (sumY / sumW / (h - 1).coerceAtLeast(1)).toFloat().coerceIn(0.12f, 0.88f)
        return nx to ny
    }

    /**
     * Applies zero-phase bidirectional exponential smoothing (forward + backward EMA) with a subtle
     * micro-jitter deadzone so virtual camera pans feel like a stabilized cinema gimbal with ZERO lag!
     */
    fun smoothCameraTrajectory(
        rawKeyframes: List<ReframeKeyframe>,
        smoothness: ReframeSmoothness
    ): List<ReframeKeyframe> {
        if (rawKeyframes.size <= 1) return rawKeyframes
        val n = rawKeyframes.size
        val alpha = smoothness.emaAlpha.coerceIn(0.05f, 0.85f)

        val fx = FloatArray(n)
        val fy = FloatArray(n)
        val fz = FloatArray(n)

        // 1. Forward pass with small deadzone suppression
        fx[0] = rawKeyframes[0].focusX
        fy[0] = rawKeyframes[0].focusY
        fz[0] = rawKeyframes[0].zoom
        for (i in 1 until n) {
            val rawX = rawKeyframes[i].focusX
            val rawY = rawKeyframes[i].focusY
            val rawZ = rawKeyframes[i].zoom
            val dx = rawX - fx[i - 1]
            val dy = rawY - fy[i - 1]
            val targetX = if (abs(dx) < 0.015f) fx[i - 1] else rawX
            val targetY = if (abs(dy) < 0.015f) fy[i - 1] else rawY
            fx[i] = fx[i - 1] + (targetX - fx[i - 1]) * alpha
            fy[i] = fy[i - 1] + (targetY - fy[i - 1]) * alpha
            fz[i] = fz[i - 1] + (rawZ - fz[i - 1]) * (alpha * 0.65f)
        }

        // 2. Backward pass (eliminates phase lag so pans arrive right on time!)
        val bx = FloatArray(n)
        val by = FloatArray(n)
        val bz = FloatArray(n)
        bx[n - 1] = fx[n - 1]
        by[n - 1] = fy[n - 1]
        bz[n - 1] = fz[n - 1]
        for (i in n - 2 downTo 0) {
            bx[i] = bx[i + 1] + (fx[i] - bx[i + 1]) * alpha
            by[i] = by[i + 1] + (fy[i] - by[i + 1]) * alpha
            bz[i] = bz[i + 1] + (fz[i] - bz[i + 1]) * (alpha * 0.65f)
        }

        return rawKeyframes.mapIndexed { i, k ->
            k.copy(
                focusX = bx[i].coerceIn(0.05f, 0.95f),
                focusY = by[i].coerceIn(0.05f, 0.95f),
                zoom = bz[i].coerceIn(1.0f, 2.2f)
            )
        }
    }

    /**
     * Computes exact destination draw bounds for drawing a [srcW]×[srcH] frame onto a [dstW]×[dstH]
     * viewport/canvas such that `(focusX, focusY)` lands at the center (clamped cleanly to source
     * edges so black bars NEVER appear!) with zoom factor [zoom].
     */
    fun computeFocusDrawBounds(
        srcW: Float,
        srcH: Float,
        dstW: Float,
        dstH: Float,
        focusX: Float,
        focusY: Float,
        zoom: Float
    ): FocusDrawBounds {
        val bw = srcW.coerceAtLeast(1f)
        val bh = srcH.coerceAtLeast(1f)
        val safeZoom = zoom.coerceIn(1.0f, 2.5f)
        val baseCoverScale = max(dstW / bw, dstH / bh)
        val totalScale = baseCoverScale * safeZoom
        val drawW = bw * totalScale
        val drawH = bh * totalScale

        // Desired position so focus point (focusX * drawW, focusY * drawH) maps to (dstW/2, dstH/2)
        val desiredLeft = dstW * 0.5f - focusX.coerceIn(0f, 1f) * drawW
        val desiredTop = dstH * 0.5f - focusY.coerceIn(0f, 1f) * drawH

        // Clamp strictly within [dstW - drawW .. 0] and [dstH - drawH .. 0] -> zero black edges ever!
        val minLeft = (dstW - drawW).coerceAtMost(0f)
        val minTop = (dstH - drawH).coerceAtMost(0f)
        val left = desiredLeft.coerceIn(minLeft, 0f)
        val top = desiredTop.coerceIn(minTop, 0f)

        return FocusDrawBounds(left = left, top = top, right = left + drawW, bottom = top + drawH)
    }

    /**
     * Computes Compose `graphicsLayer` `(scale, translationX, translationY)` for a center-cropped
     * preview container of size [viewportW] × [viewportH] to follow `(focusX, focusY)` with [zoom].
     */
    fun computePreviewPanTranslation(
        viewportW: Float,
        viewportH: Float,
        focusX: Float,
        focusY: Float,
        zoom: Float
    ): Triple<Float, Float, Float> {
        val safeZoom = zoom.coerceIn(1.0f, 2.5f)
        // Ensure enough zoom headroom to pan smoothly even when source & viewport aspect ratios match
        val effectiveZoom = max(safeZoom, 1.18f)
        val maxPanX = (viewportW * (effectiveZoom - 1f)) * 0.5f
        val maxPanY = (viewportH * (effectiveZoom - 1f)) * 0.5f
        // Moving focus left (focusX < 0.5) shifts content right (+translationX)
        val tx = ((0.5f - focusX.coerceIn(0f, 1f)) * viewportW * effectiveZoom).coerceIn(-maxPanX, maxPanX)
        val ty = ((0.5f - focusY.coerceIn(0f, 1f)) * viewportH * effectiveZoom).coerceIn(-maxPanY, maxPanY)
        return Triple(effectiveZoom, tx, ty)
    }
}
