package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.VisualFxProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipPlacementMathTest {

    private fun near(expected: Double, actual: Double, tol: Double, what: String) {
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected, got $actual (tol $tol)")
    }

    private fun nearPt(ex: Double, ey: Double, p: Pair<Double, Double>, tol: Double, what: String) {
        assertTrue(hypot(ex - p.first, ey - p.second) <= tol, "$what: expected ($ex, $ey), got (${p.first}, ${p.second})")
    }

    private val crops = listOf(
        CropRectConfig(),
        CropRectConfig(0.1f, 0.2f, 0.85f, 0.9f),
        CropRectConfig(0.33f, 0.05f, 0.71f, 0.97f)
    )

    @Test
    fun orientationMatchesCropAndFlipPixelsExactly() {
        val w = 37
        val h = 23
        val src = IntArray(w * h) { it }
        for (crop in crops) for (fh in listOf(false, true)) for (fv in listOf(false, true)) for (t in -1..4) {
            val buf = VisualFxProcessor.cropAndFlipPixels(src, w, h, crop, fh, fv, t)
            val o = ClipPlacementMath.orientation(w, h, crop, fh, fv, t)
            val tag = "crop=$crop fh=$fh fv=$fv t=$t"
            assertEquals(buf.width, o.orientedW, "width $tag")
            assertEquals(buf.height, o.orientedH, "height $tag")
            for (oy in 0 until o.orientedH) for (ox in 0 until o.orientedW) {
                val (u, v) = o.orientedUvToSourceUv((ox + 0.5) / o.orientedW, (oy + 0.5) / o.orientedH)
                val sx = floor(u * w).toInt()
                val sy = floor(v * h).toInt()
                assertEquals(buf.pixels[oy * o.orientedW + ox], sy * w + sx, "pixel ($ox, $oy) $tag")
            }
        }
    }

    @Test
    fun orientationKnownPoints() {
        val turn1 = ClipPlacementMath.orientation(640, 360, CropRectConfig(), false, false, 1)
        assertEquals(360, turn1.orientedW)
        assertEquals(640, turn1.orientedH)
        nearPt(1.0, 0.0, turn1.sourceUvToOrientedUv(0.0, 0.0), 1e-12, "turn1 top-left goes top-right")
        nearPt(1.0 - 0.7, 0.3, turn1.sourceUvToOrientedUv(0.3, 0.7), 1e-12, "turn1 (u,v)->(1-v,u)")
        val flip = ClipPlacementMath.orientation(640, 360, CropRectConfig(), true, false, 0)
        nearPt(0.8, 0.3, flip.sourceUvToOrientedUv(0.2, 0.3), 1e-12, "flipH")
        val crop = ClipPlacementMath.orientation(640, 360, CropRectConfig(0.25f, 0.5f, 0.75f, 1f), false, false, 0)
        assertEquals(320, crop.orientedW)
        assertEquals(180, crop.orientedH)
        nearPt(0.0, 0.0, crop.sourceUvToOrientedUv(0.25, 0.5), 1e-12, "crop corner")
        nearPt(0.5, 0.5, crop.sourceUvToOrientedUv(0.5, 0.75), 1e-12, "crop centre")
        val id = ClipPlacementMath.orientation(640, 360, CropRectConfig(0.001f, 0f, 1f, 1f), false, false, 4)
        assertTrue(id.identity, "tiny crop and 4 turns leave the frame untouched")
        // Round trip of every configuration.
        for (c in crops) for (t in 0..3) {
            val o = ClipPlacementMath.orientation(1920, 1080, c, t % 2 == 1, t >= 2, t)
            val (uo, vo) = o.sourceUvToOrientedUv(0.41, 0.66)
            nearPt(0.41, 0.66, o.orientedUvToSourceUv(uo, vo), 1e-12, "round trip $c $t")
        }
    }

    @Test
    fun mainClipFillAndFitUseTheDesktopRounding() {
        val identity = EvaluatedTransform()
        // Same aspect FILL: source uv == canvas uv.
        val same = ClipPlacementMath.mainClip(640, 360, 640, 360, identity, null, MainClipFitMode.FILL, 0f, true)
        nearPt(160.0, 270.0, same.canvasPxOfSourceUv(0.25, 0.75), 1e-9, "same aspect")
        near(360.0, same.canvasPxPerOrientedHeight(), 1e-9, "px per oriented height")
        near(1.0, same.canvasPxPerSourcePx(), 1e-9, "px per source px")
        // 16:9 source FILL on a 314x560 canvas: scale 560/360, drawW = round(995.6) = 996, left = (314-996)/2 = -341.
        val fill = ClipPlacementMath.mainClip(640, 360, 314, 560, identity, null, MainClipFitMode.FILL, 0f, true)
        near(-341.0, fill.drawLeft, 0.0, "fill left")
        near(996.0, fill.drawW, 0.0, "fill width")
        nearPt(-341.0 + 0.3 * 996.0, 0.7 * 560.0, fill.canvasPxOfSourceUv(0.3, 0.7), 1e-9, "fill point")
        // FIT with 10 % padding: avail 251.2 x 448, scale 0.3925 -> 251 x 141 at (31, 209).
        val fit = ClipPlacementMath.mainClip(640, 360, 314, 560, identity, null, MainClipFitMode.FIT, 0.1f, true)
        near(31.0, fit.drawLeft, 0.0, "fit left")
        near(209.0, fit.drawTop, 0.0, "fit top")
        near(251.0, fit.drawW, 0.0, "fit width")
        near(141.0, fit.drawH, 0.0, "fit height")
        // The float (android) flavour stays within a pixel of the snapped one.
        val fitF = ClipPlacementMath.mainClip(640, 360, 314, 560, identity, null, MainClipFitMode.FIT, 0.1f, false)
        near(157.0 - 251.2 / 2.0, fitF.drawLeft, 1e-3, "fit float left")
        val a = fit.canvasPxOfSourceUv(0.8, 0.2)
        val b = fitF.canvasPxOfSourceUv(0.8, 0.2)
        assertTrue(hypot(a.first - b.first, a.second - b.second) < 1.0)
        // Outside the fitted picture there is no source.
        assertNull(fit.canvasPxToSourceUv(10.0, 10.0))
        assertNotNull(fit.canvasPxToSourceUv(157.0, 280.0))
    }

    @Test
    fun mainClipPoseMatchesTheRendererFormula() {
        val pose = EvaluatedTransform(offsetX = 0.2f, offsetY = -0.15f, scale = 0.7f, rotationDeg = 25f)
        val w = 314
        val h = 560
        val p = ClipPlacementMath.mainClip(640, 360, w, h, pose, null, MainClipFitMode.FIT, 0f, true)
        val (uo, vo) = 0.3 to 0.7
        val xp = p.drawLeft + uo * p.drawW
        val yp = p.drawTop + vo * p.drawH
        val th = pose.rotationDeg.toDouble() * PI / 180.0
        val sc = pose.scale.toDouble()
        val dx = (xp - w * 0.5) * sc
        val dy = (yp - h * 0.5) * sc
        val ex = w * 0.5 + pose.offsetX.toDouble() * w * 0.5 + cos(th) * dx - sin(th) * dy
        val ey = h * 0.5 + pose.offsetY.toDouble() * h * 0.5 + sin(th) * dx + cos(th) * dy
        nearPt(ex, ey, p.canvasPxOfSourceUv(0.3, 0.7), 1e-6, "posed point")
        assertTrue(p.visible)
        assertFalse(ClipPlacementMath.mainClip(640, 360, w, h, pose.copy(opacity = 0f), null, MainClipFitMode.FIT, 0f, true).visible)
        assertFalse(ClipPlacementMath.mainClip(640, 360, w, h, pose.copy(scale = 0.005f), null, MainClipFitMode.FIT, 0f, true).visible)
        // Tiny rotations and scales are ignored like the renderers do.
        val tiny = ClipPlacementMath.mainClip(640, 360, 640, 360, EvaluatedTransform(rotationDeg = 0.005f, scale = 1.0005f), null, MainClipFitMode.FILL, 0f, true)
        nearPt(64.0, 36.0, tiny.canvasPxOfSourceUv(0.1, 0.1), 1e-9, "tiny pose ignored")
    }

    @Test
    fun reframeWinsOverFit() {
        val rf = ReframeCameraPose(0.35f, 0.6f, 1.2f)
        val withFit = ClipPlacementMath.mainClip(640, 360, 314, 560, EvaluatedTransform(), rf, MainClipFitMode.FIT, 0.2f, true)
        val withFill = ClipPlacementMath.mainClip(640, 360, 314, 560, EvaluatedTransform(), rf, MainClipFitMode.FILL, 0f, true)
        assertEquals(withFill.sourceUvToCanvasPx, withFit.sourceUvToCanvasPx)
        // The focus point lands on the canvas centre unless the frame edge stops it.
        val b = com.edipro.videoeditor.ai.AutoReframeMath.computeFocusDrawBounds(640f, 360f, 314f, 560f, 0.35f, 0.6f, 1.2f)
        near(kotlin.math.round(b.left.toDouble()), withFit.drawLeft, 0.51, "reframe left")
    }

    @Test
    fun inverseMappingRoundTripsForRandomPlacements() {
        val rnd = Random(7)
        repeat(400) {
            val ws = 200 + rnd.nextInt(1800)
            val hs = 200 + rnd.nextInt(1800)
            val l = rnd.nextFloat() * 0.3f
            val tp = rnd.nextFloat() * 0.3f
            val crop = if (rnd.nextBoolean()) CropRectConfig(l, tp, 1f - rnd.nextFloat() * 0.3f, 1f - rnd.nextFloat() * 0.3f) else CropRectConfig()
            val pose = ClipTransformData(
                baseOffsetX = rnd.nextFloat() - 0.5f, baseOffsetY = rnd.nextFloat() - 0.5f,
                baseScale = 0.4f + rnd.nextFloat() * 2f, baseRotationDeg = rnd.nextFloat() * 360f - 180f,
                flipHorizontal = rnd.nextBoolean(), flipVertical = rnd.nextBoolean(), rotateQuarterTurns = rnd.nextInt(4),
                crop = crop
            ).evaluateAt(0L)
            val fit = if (rnd.nextBoolean()) MainClipFitMode.FIT else MainClipFitMode.FILL
            val rf = if (rnd.nextInt(3) == 0) ReframeCameraPose(rnd.nextFloat(), rnd.nextFloat(), 1f + rnd.nextFloat()) else null
            val snap = rnd.nextBoolean()
            val shake = if (rnd.nextInt(4) == 0) ClipPlacementMath.cameraShakeTransform(VideoEffectConfig(VideoEffectType.CAMERA_SHAKE, 0.9f, 1.3f), rnd.nextLong(0, 5000)) else null
            val main = ClipPlacementMath.mainClip(ws, hs, 314, 560, pose, rf, fit, rnd.nextFloat() * 0.25f, snap, shake)
            val anim = MotionMath.evaluateOverlayAnimation(
                OverlayAnimationConfig(inType = OverlayInOutAnimType.FLIP_3D, inDurationMs = 1000L, loopType = OverlayLoopAnimType.SWING),
                rnd.nextLong(0, 3000), 3000L
            )
            val overlay = ClipPlacementMath.overlayMedia(ws, hs, 314, 560, pose, anim, snap, 1f, shake)
            val c = pose.crop.sanitized()
            val u = c.left + (0.05 + rnd.nextDouble() * 0.9) * (c.right - c.left)
            val v = c.top + (0.05 + rnd.nextDouble() * 0.9) * (c.bottom - c.top)
            for ((name, p) in listOf("main" to main, "overlay" to overlay)) {
                if (abs(p.orientedUvToCanvasPx.determinant) < 1e-6) continue
                val (x, y) = p.canvasPxOfSourceUv(u, v)
                val back = p.canvasPxToSourceUvUnbounded(x, y)
                assertNotNull(back, name)
                nearPt(u, v, back, 1e-7, "$name round trip")
            }
        }
    }

    @Test
    fun overlayMediaBoxAndPose() {
        val w = 314
        val h = 560
        val p = ClipPlacementMath.overlayMedia(640, 360, w, h, EvaluatedTransform(), EvaluatedOverlayAnim(), true)
        // 45 % box: ratio = min(141.3/640, 252/360) -> 141 x 79 drawn at (-70, -39) around the centre.
        near(141.0, p.drawW, 0.0, "box width")
        near(79.0, p.drawH, 0.0, "box height")
        near(-70.0, p.drawLeft, 0.0, "box left")
        near(-39.0, p.drawTop, 0.0, "box top")
        nearPt(157.5, 280.5, p.canvasPxOfSourceUv(0.5, 0.5), 1e-9, "centre")
        // Offset, scale and rotation (media layers ignore quarter turns in the rotation: they are in the pixels).
        val pose = EvaluatedTransform(offsetX = -0.4f, offsetY = 0.3f, scale = 1.4f, rotationDeg = 33f, rotateQuarterTurns = 1)
        val q = ClipPlacementMath.overlayMedia(640, 360, w, h, pose, EvaluatedOverlayAnim(), true)
        val (uo, vo) = q.oriented.sourceUvToOrientedUv(0.3, 0.7)
        val xl = q.drawLeft + uo * q.drawW
        val yl = q.drawTop + vo * q.drawH
        val phi = 33.0 * PI / 180.0
        val ex = w * (0.5 - 0.4 * 0.5) + 1.4 * (cos(phi) * xl - sin(phi) * yl)
        val ey = h * (0.5 + 0.3 * 0.5) + 1.4 * (sin(phi) * xl + cos(phi) * yl)
        nearPt(ex, ey, q.canvasPxOfSourceUv(0.3, 0.7), 1e-4, "posed overlay")
        // Hidden layers.
        assertFalse(ClipPlacementMath.overlayMedia(640, 360, w, h, EvaluatedTransform(opacity = 0.004f), EvaluatedOverlayAnim(), true).visible)
        assertFalse(ClipPlacementMath.overlayMedia(640, 360, w, h, EvaluatedTransform(), EvaluatedOverlayAnim(), true, fadeAlpha = 0f).visible)
        assertFalse(ClipPlacementMath.overlayMedia(640, 360, w, h, EvaluatedTransform(), EvaluatedOverlayAnim(scaleXMul = 0.001f), true).visible)
    }

    @Test
    fun lightConversionsRoundTrip() {
        val (lx, ly) = ClipPlacementMath.lightXYFromOrientedUv(0.5 / 640, 0.5 / 360, 640, 360)
        near(0.0, lx, 1e-12, "first pixel centre x")
        near(0.0, ly, 1e-12, "first pixel centre y")
        val (ex, ey) = ClipPlacementMath.lightXYFromOrientedUv(1 - 0.5 / 640, 1 - 0.5 / 360, 640, 360)
        near(1.0, ex, 1e-12, "last pixel centre x")
        near(1.0, ey, 1e-12, "last pixel centre y")
        for (uv in listOf(0.0 to 0.0, 0.3 to 0.8, 1.2 to -0.1)) {
            val l = ClipPlacementMath.lightXYFromOrientedUv(uv.first, uv.second, 97, 55)
            nearPt(uv.first, uv.second, ClipPlacementMath.orientedUvFromLightXY(l.first, l.second, 97, 55), 1e-12, "light round trip")
        }
    }

    @Test
    fun cameraShakeTransformMatchesThePixelEffect() {
        val w = 200
        val h = 120
        val u0 = 0.3
        val v0 = 0.6
        val r = 6.0
        val src = IntArray(w * h) { i ->
            val x = i % w + 0.5
            val y = i / w + 0.5
            if (hypot(x - u0 * w, y - v0 * h) <= r) 0xFFFF0000.toInt() else 0xFF505050.toInt()
        }
        for (t in listOf(0L, 730L, 1990L, 3333L)) {
            val fx = VideoEffectConfig(VideoEffectType.CAMERA_SHAKE, intensity = 0.8f, speed = 1.2f)
            val out = VisualFxProcessor.applyVideoEffectPixels(src, w, h, fx, t)
            var sw = 0.0
            var sx = 0.0
            var sy = 0.0
            for (i in out.indices) {
                if ((out[i] ushr 16) and 0xFF == 0xFF && (out[i] ushr 8) and 0xFF == 0) {
                    sw += 1.0
                    sx += i % w + 0.5
                    sy += i / w + 0.5
                }
            }
            val m = ClipPlacementMath.cameraShakeTransform(fx, t)
            assertNotNull(m)
            val (pu, pv) = m.map(u0, v0)
            nearPt(pu * w, pv * h, sx / sw to sy / sw, 0.6, "shake at $t ms")
        }
        assertNull(ClipPlacementMath.cameraShakeTransform(VideoEffectConfig(VideoEffectType.NONE), 100L))
    }

    @Test
    fun canvasAnglesFollowFlipsTurnsAndPose() {
        fun angle(pose: EvaluatedTransform, deg: Double): Double =
            ClipPlacementMath.mainClip(640, 360, 640, 360, pose, null, MainClipFitMode.FIT, 0f, false).canvasAngleDegOfSourceAngle(deg)
        near(30.0, angle(EvaluatedTransform(), 30.0), 1e-9, "identity")
        near(150.0, angle(EvaluatedTransform(flipHorizontal = true), 30.0), 1e-9, "flipH mirrors")
        near(-30.0, angle(EvaluatedTransform(flipVertical = true), 30.0), 1e-9, "flipV mirrors")
        near(120.0, angle(EvaluatedTransform(rotateQuarterTurns = 1), 30.0), 1e-9, "quarter turn")
        near(50.0, angle(EvaluatedTransform(rotationDeg = 20f), 30.0), 1e-6, "pose rotation")
        // px per source px of a FIT placement is the fit scale.
        val fit = ClipPlacementMath.mainClip(1280, 720, 640, 360, EvaluatedTransform(), null, MainClipFitMode.FIT, 0f, false)
        near(0.5, fit.canvasPxPerSourcePx(), 1e-9, "fit scale")
        near(max(0.0, 360.0), fit.canvasPxPerOrientedHeight(), 1e-9, "oriented height in px")
    }
}
