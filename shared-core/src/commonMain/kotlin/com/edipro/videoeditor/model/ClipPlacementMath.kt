package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.AutoReframeMath
import com.edipro.videoeditor.ai.VisualFxProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 2x3 affine transform: `x' = a*x + c*y + e`, `y' = b*x + d*y + f`.
 *
 * Same layout as AWT `AffineTransform(m00, m10, m01, m11, m02, m12)` and android `Matrix`
 * (MSCALE_X = a, MSKEW_X = c, MTRANS_X = e, MSKEW_Y = b, MSCALE_Y = d, MTRANS_Y = f).
 * Positive rotations turn clockwise on screen (y grows downwards), like Java2D and android Canvas.
 */
data class Affine2D(val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double) {

    fun map(x: Double, y: Double): Pair<Double, Double> = Pair(a * x + c * y + e, b * x + d * y + f)

    fun mapX(x: Double, y: Double): Double = a * x + c * y + e

    fun mapY(x: Double, y: Double): Double = b * x + d * y + f

    /** Linear part only (a direction or a displacement; the translation is ignored). */
    fun mapVector(dx: Double, dy: Double): Pair<Double, Double> = Pair(a * dx + c * dy, b * dx + d * dy)

    val determinant: Double
        get() = a * d - b * c

    /** `next ∘ this`: the returned transform applies this one first, then [next]. */
    fun then(next: Affine2D): Affine2D = Affine2D(
        a = next.a * a + next.c * b,
        b = next.b * a + next.d * b,
        c = next.a * c + next.c * d,
        d = next.b * c + next.d * d,
        e = next.a * e + next.c * f + next.e,
        f = next.b * e + next.d * f + next.f
    )

    /** Inverse transform, or null when the transform collapses the plane (|det| < 1e-12). */
    fun inverse(): Affine2D? {
        val det = a * d - b * c
        if (det.isNaN() || abs(det) < 1e-12) return null
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return Affine2D(ia, ib, ic, id, -(ia * e + ic * f), -(ib * e + id * f))
    }

    companion object {
        val IDENTITY = Affine2D(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        fun translate(tx: Double, ty: Double): Affine2D = Affine2D(1.0, 0.0, 0.0, 1.0, tx, ty)

        fun scale(sx: Double, sy: Double): Affine2D = Affine2D(sx, 0.0, 0.0, sy, 0.0, 0.0)

        /** Clockwise on screen for positive [radians] (y down). */
        fun rotate(radians: Double): Affine2D {
            val cs = cos(radians)
            val sn = sin(radians)
            return Affine2D(cs, sn, -sn, cs, 0.0, 0.0)
        }
    }
}

/**
 * The "oriented" image a renderer works on: the raw (auto-rotated) source frame after crop, flip and
 * quarter turns, exactly as `VisualFxProcessor.cropAndFlipPixels` resamples it. Relight depth/lights,
 * video effects and masks all live in this image's uv space.
 *
 * [cropPx] is `x0, y0, x1, y1` in source pixels (the whole frame when [identity]).
 */
data class OrientedFrame(
    val orientedW: Int,
    val orientedH: Int,
    val cropPx: IntArray,
    val identity: Boolean,
    /** Raw source uv (0..1 over the decoded frame, edge convention) -> oriented uv. */
    val sourceUvToOrientedUv: Affine2D,
    val sourceW: Int = orientedW,
    val sourceH: Int = orientedH,
    val quarterTurns: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false
) {
    /** Oriented uv -> raw source uv (always invertible: crop, flip and turns never collapse the frame). */
    val orientedUvToSourceUv: Affine2D = sourceUvToOrientedUv.inverse() ?: Affine2D.IDENTITY

    fun sourceUvToOrientedUv(u: Double, v: Double): Pair<Double, Double> = sourceUvToOrientedUv.map(u, v)

    fun orientedUvToSourceUv(uo: Double, vo: Double): Pair<Double, Double> = orientedUvToSourceUv.map(uo, vo)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OrientedFrame) return false
        return orientedW == other.orientedW && orientedH == other.orientedH && cropPx.contentEquals(other.cropPx) &&
            identity == other.identity && sourceUvToOrientedUv == other.sourceUvToOrientedUv &&
            sourceW == other.sourceW && sourceH == other.sourceH && quarterTurns == other.quarterTurns &&
            flipH == other.flipH && flipV == other.flipV
    }

    override fun hashCode(): Int {
        var h = orientedW
        h = 31 * h + orientedH
        h = 31 * h + cropPx.contentHashCode()
        h = 31 * h + identity.hashCode()
        h = 31 * h + sourceUvToOrientedUv.hashCode()
        h = 31 * h + sourceW
        h = 31 * h + sourceH
        h = 31 * h + quarterTurns
        h = 31 * h + flipH.hashCode()
        h = 31 * h + flipV.hashCode()
        return h
    }

    override fun toString(): String =
        "OrientedFrame(${orientedW}x$orientedH, crop=${cropPx.joinToString(",")}, identity=$identity, " +
            "source=${sourceW}x$sourceH, turns=$quarterTurns, flipH=$flipH, flipV=$flipV)"
}

/**
 * Where one clip (main clip or overlay media) lands on the canvas for one frame.
 *
 * - [drawLeft]/[drawTop]/[drawW]/[drawH]: the draw rect in pre-pose canvas px for the main clip, or the
 *   45 % box in the layer's local frame (centred on the layer position) for overlay media.
 * - [orientedUvToCanvasPx]: oriented uv -> canvas px (`P·D` for the main clip, `T·R·diag·Box` for overlays;
 *   an optional fx content motion such as camera shake is folded in first).
 * - [sourceUvToCanvasPx]: raw source uv -> canvas px (the full chain, `orientedUvToCanvasPx · O`).
 * - [visible]: false when the renderer skips the layer (opacity, scale or a collapsed animation).
 */
data class ClipPlacement(
    val canvasW: Int,
    val canvasH: Int,
    val oriented: OrientedFrame,
    val drawLeft: Double,
    val drawTop: Double,
    val drawW: Double,
    val drawH: Double,
    val orientedUvToCanvasPx: Affine2D,
    val sourceUvToCanvasPx: Affine2D,
    val visible: Boolean
) {
    private val canvasToOriented: Affine2D? by lazy { orientedUvToCanvasPx.inverse() }
    private val canvasToSource: Affine2D? by lazy { sourceUvToCanvasPx.inverse() }

    /** Raw source uv -> canvas px. */
    fun canvasPxOfSourceUv(u: Double, v: Double): Pair<Double, Double> = sourceUvToCanvasPx.map(u, v)

    /** Oriented uv -> canvas px. */
    fun canvasPxOfOrientedUv(uo: Double, vo: Double): Pair<Double, Double> = orientedUvToCanvasPx.map(uo, vo)

    fun sourceUvToCanvasUv(u: Double, v: Double): Pair<Double, Double> {
        val x = sourceUvToCanvasPx.mapX(u, v)
        val y = sourceUvToCanvasPx.mapY(u, v)
        return Pair(x / canvasW.coerceAtLeast(1), y / canvasH.coerceAtLeast(1))
    }

    /** Canvas px -> raw source uv; null when the point is outside the (cropped) oriented image. */
    fun canvasPxToSourceUv(x: Double, y: Double): Pair<Double, Double>? {
        val o = canvasPxToOrientedUv(x, y) ?: return null
        return oriented.orientedUvToSourceUv(o.first, o.second)
    }

    /** Canvas px -> oriented uv; null when the point is outside the oriented image. */
    fun canvasPxToOrientedUv(x: Double, y: Double): Pair<Double, Double>? {
        val o = canvasPxToOrientedUvUnbounded(x, y) ?: return null
        val eps = 1e-9
        if (o.first < -eps || o.first > 1.0 + eps || o.second < -eps || o.second > 1.0 + eps) return null
        return o
    }

    /**
     * Canvas px -> oriented uv without the inside-the-image test (a particle light may sit past the image
     * edge and must not be clamped). Null only when the layer is collapsed (not invertible).
     */
    fun canvasPxToOrientedUvUnbounded(x: Double, y: Double): Pair<Double, Double>? =
        canvasToOriented?.map(x, y)

    /** Canvas px -> raw source uv without the inside-the-image test. Null only when not invertible. */
    fun canvasPxToSourceUvUnbounded(x: Double, y: Double): Pair<Double, Double>? =
        canvasToSource?.map(x, y)

    /**
     * Canvas px per oriented-image-height unit: the relight renderer measures light distances and radius in
     * oriented-image heights, so a canvas radius `R` converts to `R / canvasPxPerOrientedHeight()`.
     */
    fun canvasPxPerOrientedHeight(): Double = hypot(orientedUvToCanvasPx.c, orientedUvToCanvasPx.d)

    /** Isotropic canvas px per raw source px (sqrt of the area ratio), for object sizes measured in source px. */
    fun canvasPxPerSourcePx(): Double {
        val sw = oriented.sourceW.coerceAtLeast(1).toDouble()
        val sh = oriented.sourceH.coerceAtLeast(1).toDouble()
        return sqrt(abs(sourceUvToCanvasPx.determinant) / (sw * sh))
    }

    /**
     * On-screen direction (degrees, 0 = right, 90 = down) of a direction given in raw source pixels
     * (degrees, same convention). Flips mirror it, quarter turns, pose and animation rotation turn it,
     * and anisotropic layer scales bend it exactly like the pixels.
     */
    fun canvasAngleDegOfSourceAngle(sourceAngleDeg: Double): Double {
        val rad = sourceAngleDeg * PI / 180.0
        val sw = oriented.sourceW.coerceAtLeast(1).toDouble()
        val sh = oriented.sourceH.coerceAtLeast(1).toDouble()
        val (vx, vy) = sourceUvToCanvasPx.mapVector(cos(rad) / sw, sin(rad) / sh)
        if (abs(vx) < 1e-15 && abs(vy) < 1e-15) return sourceAngleDeg
        return kotlin.math.atan2(vy, vx) * 180.0 / PI
    }

    /**
     * This placement followed by a canvas-wide affine move (canvas px -> canvas px), such as a transition
     * pushing, sliding, zooming or spinning the whole frame ([TransitionFrame.affine]). The draw rect is kept.
     */
    fun then(canvasTransform: Affine2D): ClipPlacement = copy(
        orientedUvToCanvasPx = orientedUvToCanvasPx.then(canvasTransform),
        sourceUvToCanvasPx = sourceUvToCanvasPx.then(canvasTransform),
        visible = visible && canvasTransform.determinant != 0.0
    )
}

/**
 * Shared, exact clip placement: raw source uv <-> canvas px for the main clip and overlay media
 * (IMAGE/VIDEO). It reproduces the desktop compositor (`DesktopVideoExportEngine`: preview and export)
 * bit-for-bit in its integer rounding with `pixelSnap = true`, and the android export (float math) with
 * `pixelSnap = false`.
 *
 * Chain, main clip:  raw -> crop -> flip -> quarter turns (O) -> draw rect Reframe > FIT > FILL (D)
 *                    -> pose `T(c)·R(θ)·S(s)·T(-W/2,-H/2)` (P).
 * Chain, overlay:    raw -> O -> 45 % box centred on the origin -> `T(c)·R(φ)·diag(sx, sy)`.
 */
object ClipPlacementMath {

    /** Orientation step, identical to `VisualFxProcessor.cropAndFlipPixels` (and its early return). */
    fun orientation(
        sourceW: Int,
        sourceH: Int,
        crop: CropRectConfig,
        flipH: Boolean,
        flipV: Boolean,
        quarterTurns: Int
    ): OrientedFrame {
        val ws = sourceW.coerceAtLeast(1)
        val hs = sourceH.coerceAtLeast(1)
        val turns = ((quarterTurns % 4) + 4) % 4
        val safe = crop.sanitized()
        // The desktop wrapper returns early on `!crop.isCropped()`; cropAndFlipPixels then repeats the
        // test on the sanitized crop. Either one leaves the frame untouched.
        val untouchedCrop = !crop.isCropped() || !safe.isCropped()
        if (untouchedCrop && !flipH && !flipV && turns == 0) {
            return OrientedFrame(
                orientedW = ws,
                orientedH = hs,
                cropPx = intArrayOf(0, 0, ws, hs),
                identity = true,
                sourceUvToOrientedUv = Affine2D.IDENTITY,
                sourceW = ws,
                sourceH = hs,
                quarterTurns = 0,
                flipH = false,
                flipV = false
            )
        }
        val x0 = (safe.left * ws).roundToInt().coerceIn(0, max(0, ws - 1))
        val y0 = (safe.top * hs).roundToInt().coerceIn(0, max(0, hs - 1))
        val x1 = (safe.right * ws).roundToInt().coerceIn(x0 + 1, ws)
        val y1 = (safe.bottom * hs).roundToInt().coerceIn(y0 + 1, hs)
        val cw = (x1 - x0).coerceAtLeast(1)
        val ch = (y1 - y0).coerceAtLeast(1)

        val cropM = Affine2D(ws.toDouble() / cw, 0.0, 0.0, hs.toDouble() / ch, -x0.toDouble() / cw, -y0.toDouble() / ch)
        val flipM = Affine2D(
            if (flipH) -1.0 else 1.0, 0.0,
            0.0, if (flipV) -1.0 else 1.0,
            if (flipH) 1.0 else 0.0, if (flipV) 1.0 else 0.0
        )
        // Quarter turns clockwise (flip happens before the turn, in the cropped frame):
        // t=1: (uo,vo) = (1-vf, uf); t=2: (1-uf, 1-vf); t=3: (vf, 1-uf).
        val turnM = when (turns) {
            1 -> Affine2D(0.0, 1.0, -1.0, 0.0, 1.0, 0.0)
            2 -> Affine2D(-1.0, 0.0, 0.0, -1.0, 1.0, 1.0)
            3 -> Affine2D(0.0, -1.0, 1.0, 0.0, 0.0, 1.0)
            else -> Affine2D.IDENTITY
        }
        val swap = turns == 1 || turns == 3
        return OrientedFrame(
            orientedW = if (swap) ch else cw,
            orientedH = if (swap) cw else ch,
            cropPx = intArrayOf(x0, y0, x1, y1),
            identity = false,
            sourceUvToOrientedUv = cropM.then(flipM).then(turnM),
            sourceW = ws,
            sourceH = hs,
            quarterTurns = turns,
            flipH = flipH,
            flipV = flipV
        )
    }

    /**
     * Main-clip placement.
     *
     * @param sourceW raw (auto-rotated) decoded frame size; only the aspect ratio and the crop rounding depend on it.
     * @param reframe the Auto-Reframe pose, already evaluated (`reframe?.takeIf { isMeaningful() }?.evaluateAt(...)`);
     *   it wins over FIT/padding.
     * @param pixelSnap true = desktop compositor (Int rounding of the draw rect), false = android export (float).
     * @param contentTransform optional motion of the content inside the oriented image (oriented uv -> oriented uv),
     *   e.g. [cameraShakeTransform]; relight runs before it, so lights stay in the un-shaken oriented uv.
     */
    fun mainClip(
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pose: EvaluatedTransform,
        reframe: ReframeCameraPose?,
        fitMode: MainClipFitMode,
        fitPaddingFraction: Float,
        pixelSnap: Boolean,
        contentTransform: Affine2D? = null
    ): ClipPlacement {
        val o = orientation(sourceW, sourceH, pose.crop, pose.flipHorizontal, pose.flipVertical, pose.rotateQuarterTurns)
        val w = canvasW.coerceAtLeast(1)
        val h = canvasH.coerceAtLeast(1)
        val bw = o.orientedW.coerceAtLeast(1).toFloat()
        val bh = o.orientedH.coerceAtLeast(1).toFloat()

        val left: Double
        val top: Double
        val dw: Double
        val dh: Double
        if (reframe != null) {
            val b = AutoReframeMath.computeFocusDrawBounds(
                srcW = bw,
                srcH = bh,
                dstW = w.toFloat(),
                dstH = h.toFloat(),
                focusX = reframe.focusX,
                focusY = reframe.focusY,
                zoom = reframe.zoom
            )
            if (pixelSnap) {
                left = b.left.roundToInt().toDouble()
                top = b.top.roundToInt().toDouble()
                dw = (b.right - b.left).roundToInt().coerceAtLeast(1).toDouble()
                dh = (b.bottom - b.top).roundToInt().coerceAtLeast(1).toDouble()
            } else {
                left = b.left.toDouble()
                top = b.top.toDouble()
                dw = (b.right - b.left).toDouble()
                dh = (b.bottom - b.top).toDouble()
            }
        } else if (fitMode == MainClipFitMode.FIT) {
            val pad = fitPaddingFraction.coerceIn(0f, 0.25f)
            val availW = (w * (1f - pad * 2f)).coerceAtLeast(8f)
            val availH = (h * (1f - pad * 2f)).coerceAtLeast(8f)
            val scale = min(availW / bw, availH / bh)
            if (pixelSnap) {
                val drawW = (bw * scale).roundToInt().coerceAtLeast(1)
                val drawH = (bh * scale).roundToInt().coerceAtLeast(1)
                left = ((w - drawW) / 2).toDouble()
                top = ((h - drawH) / 2).toDouble()
                dw = drawW.toDouble()
                dh = drawH.toDouble()
            } else {
                val drawW = bw * scale
                val drawH = bh * scale
                left = (w * 0.5f - drawW / 2f).toDouble()
                top = (h * 0.5f - drawH / 2f).toDouble()
                dw = drawW.toDouble()
                dh = drawH.toDouble()
            }
        } else {
            val scale = max(w / bw, h / bh)
            if (pixelSnap) {
                val drawW = (bw * scale).roundToInt()
                val drawH = (bh * scale).roundToInt()
                left = ((w - drawW) / 2).toDouble()
                top = ((h - drawH) / 2).toDouble()
                dw = drawW.toDouble()
                dh = drawH.toDouble()
            } else {
                val drawW = bw * scale
                val drawH = bh * scale
                left = (w * 0.5f - drawW / 2f).toDouble()
                top = (h * 0.5f - drawH / 2f).toDouble()
                dw = drawW.toDouble()
                dh = drawH.toDouble()
            }
        }

        // Pose about the canvas centre; offset 1.0 = half a canvas. Thresholds as in both renderers.
        val cx = w * 0.5 + pose.offsetX.toDouble() * w * 0.5
        val cy = h * 0.5 + pose.offsetY.toDouble() * h * 0.5
        val theta = if (abs(pose.rotationDeg) > 0.01f) pose.rotationDeg.toDouble() * PI / 180.0 else 0.0
        val s = if (abs(pose.scale - 1f) > 0.001f) pose.scale.toDouble() else 1.0
        val poseM = Affine2D.translate(-w * 0.5, -h * 0.5)
            .then(Affine2D.scale(s, s))
            .then(Affine2D.rotate(theta))
            .then(Affine2D.translate(cx, cy))
        val drawM = Affine2D(dw, 0.0, 0.0, dh, left, top)
        val orientedToCanvas = (contentTransform ?: Affine2D.IDENTITY).then(drawM).then(poseM)
        return ClipPlacement(
            canvasW = w,
            canvasH = h,
            oriented = o,
            drawLeft = left,
            drawTop = top,
            drawW = dw,
            drawH = dh,
            orientedUvToCanvasPx = orientedToCanvas,
            sourceUvToCanvasPx = o.sourceUvToOrientedUv.then(orientedToCanvas),
            visible = !(pose.opacity <= 0.005f || pose.scale <= 0.01f)
        )
    }

    /**
     * Overlay media (IMAGE/VIDEO) placement: fitted into 45 % of the canvas, then the animated layer transform.
     * Flips and quarter turns are in the pixels (orientation), so no negative scale is used here.
     *
     * @param fadeAlpha the layer's video fade (`ClipFadeMath.videoFadeAlpha`), only used for [ClipPlacement.visible].
     */
    fun overlayMedia(
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pose: EvaluatedTransform,
        anim: EvaluatedOverlayAnim,
        pixelSnap: Boolean,
        fadeAlpha: Float = 1f,
        contentTransform: Affine2D? = null
    ): ClipPlacement {
        val o = orientation(sourceW, sourceH, pose.crop, pose.flipHorizontal, pose.flipVertical, pose.rotateQuarterTurns)
        val w = canvasW.coerceAtLeast(1)
        val h = canvasH.coerceAtLeast(1)
        val wo = o.orientedW.coerceAtLeast(1)
        val ho = o.orientedH.coerceAtLeast(1)
        val maxW = w * 0.45f
        val maxH = h * 0.45f
        val ratio = min(maxW / wo, maxH / ho)
        val boxLeft: Double
        val boxTop: Double
        val dw: Double
        val dh: Double
        if (pixelSnap) {
            val drawW = (wo * ratio).roundToInt().coerceAtLeast(1)
            val drawH = (ho * ratio).roundToInt().coerceAtLeast(1)
            boxLeft = (-drawW / 2).toDouble() // Int division, truncates toward zero like drawImage(-dw / 2, ...)
            boxTop = (-drawH / 2).toDouble()
            dw = drawW.toDouble()
            dh = drawH.toDouble()
        } else {
            val drawW = wo * ratio
            val drawH = ho * ratio
            boxLeft = (-drawW / 2f).toDouble()
            boxTop = (-drawH / 2f).toDouble()
            dw = drawW.toDouble()
            dh = drawH.toDouble()
        }
        val effScale = (pose.scale * anim.scaleMul).coerceIn(0.01f, 8f)
        val animSx = effScale.toDouble() * anim.scaleXMul
        val animSy = effScale.toDouble() * anim.scaleYMul
        val phi = (pose.rotationDeg + anim.rotationDeltaDeg).toDouble() * PI / 180.0
        val cx = w * (0.5 + (pose.offsetX + anim.offsetXDelta).toDouble() * 0.5)
        val cy = h * (0.5 + (pose.offsetY + anim.offsetYDelta).toDouble() * 0.5)
        val boxM = Affine2D(dw, 0.0, 0.0, dh, boxLeft, boxTop)
        val orientedToCanvas = (contentTransform ?: Affine2D.IDENTITY)
            .then(boxM)
            .then(Affine2D.scale(animSx, animSy))
            .then(Affine2D.rotate(phi))
            .then(Affine2D.translate(cx, cy))
        val alpha = (pose.opacity * anim.alphaMul * fadeAlpha).coerceIn(0f, 1f)
        val collapsed = abs(animSx) < 0.004 || abs(animSy) < 0.004
        return ClipPlacement(
            canvasW = w,
            canvasH = h,
            oriented = o,
            drawLeft = boxLeft,
            drawTop = boxTop,
            drawW = dw,
            drawH = dh,
            orientedUvToCanvasPx = orientedToCanvas,
            sourceUvToCanvasPx = o.sourceUvToOrientedUv.then(orientedToCanvas),
            visible = alpha > 0.005f && effScale > 0.015f && !collapsed
        )
    }

    /**
     * Oriented edge uv -> relight light x/y. The relight renderer puts a light at pixel index `x*(W-1)`
     * (`u = x/(W-1)`), so the light sits half a pixel away from the edge-convention uv.
     */
    fun lightXYFromOrientedUv(uo: Double, vo: Double, orientedW: Int, orientedH: Int): Pair<Double, Double> {
        val lx = if (orientedW > 1) (uo * orientedW - 0.5) / (orientedW - 1) else uo
        val ly = if (orientedH > 1) (vo * orientedH - 0.5) / (orientedH - 1) else vo
        return Pair(lx, ly)
    }

    /** Relight light x/y -> oriented edge uv (inverse of [lightXYFromOrientedUv]). */
    fun orientedUvFromLightXY(x: Double, y: Double, orientedW: Int, orientedH: Int): Pair<Double, Double> {
        val uo = if (orientedW > 1) (x * (orientedW - 1) + 0.5) / orientedW else x
        val vo = if (orientedH > 1) (y * (orientedH - 1) + 0.5) / orientedH else y
        return Pair(uo, vo)
    }

    /**
     * The "Tremor Câmera" video effect as a content motion inside the oriented image (oriented uv -> shown
     * oriented uv), matching `VisualFxProcessor.applyVideoEffectPixels` (CAMERA_SHAKE) to well under a pixel.
     * Null when the effect is not a camera shake (other effects do not move the content).
     */
    fun cameraShakeTransform(effect: VideoEffectConfig, localMs: Long): Affine2D? {
        if (!effect.isActive() || effect.type != VideoEffectType.CAMERA_SHAKE) return null
        val (dxNorm, dyNorm, scale) = VisualFxProcessor.evaluateCameraShake(effect, localMs)
        val s = scale.coerceAtLeast(1f).toDouble()
        // A feature at source u is shown at s*(u + dx - 0.5) + 0.5 (the renderer samples (x-c)/s + c - shift).
        return Affine2D(s, 0.0, 0.0, s, s * (dxNorm - 0.5) + 0.5, s * (dyNorm - 0.5) + 0.5)
    }

    /**
     * How the two main-clip frames of a transition are laid over the canvas at [progress] (0..1 across the
     * transition window): which frame is drawn, how it is moved or sliced (frame px -> canvas px) and how much of
     * it shows at each canvas point. Each frame is the clip rendered full-canvas by [mainClip]; a point of clip A
     * lands at `outgoing.map(placementA.canvasPxOfSourceUv(u, v))`.
     *
     * Same geometry as the desktop compositor (`DesktopFrameCompositor.drawTransition`, `DesktopTransitionFx`)
     * with [pixelSnap] = true and the android export (`drawAndroidTransition`, `AndroidTransitionRenderer`) with
     * [pixelSnap] = false. Only the geometry: the colour looks (flash, glitch tint, light, burn) do not move
     * pixels, while the glitch bands, the zoom blur and the shrunk-copy blur passes do (see [TransitionFrame]).
     */
    fun transitionFrames(
        type: ClipTransitionType,
        progress: Float,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean = true
    ): TransitionFrames = TransitionFrameMath.frames(type, progress, canvasW, canvasH, pixelSnap)
}
