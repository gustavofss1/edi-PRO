package com.edipro.desktop

import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ClipPlacement
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayAnimationConfig
import com.edipro.videoeditor.model.OverlayInOutAnimType
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayLoopAnimType
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import com.edipro.videoeditor.model.VirtualLight3D
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Parity of the shared [ClipPlacementMath] (pixelSnap = true) with the real desktop compositor: a red marker drawn
 * at a known source uv is rendered through `renderPreviewFrame` and its centroid must land where the placement
 * math says, within a pixel, for every fit mode, crop, flip, quarter turn, pose, Auto-Reframe, overlay animation and
 * camera shake. The particle track resolver and the click-to-track pick are checked through the renderer too.
 */
class ClipPlacementParityTest {

    companion object {
        private val dir: File = createTempDirectory("edipro-placement-parity").toFile()

        @JvmStatic
        @AfterClass
        fun cleanup() {
            dir.deleteRecursively()
        }

        private const val TOLERANCE_PX = 1.0
        private val P = AspectRatioPreset.PORTRAIT_9_16
        private val L = AspectRatioPreset.LANDSCAPE_16_9
        private val S = AspectRatioPreset.SQUARE_1_1
    }

    private val engine = DesktopVideoExportEngine()

    private fun makeSource(w: Int, h: Int, u: Double, v: Double, name: String): File {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(90, 90, 90)
        g.fillRect(0, 0, w, h)
        // Asymmetric corner block so a wrong flip or turn could not hide.
        g.color = Color(40, 40, 160)
        g.fillRect(0, 0, w / 5, h / 7)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(255, 0, 0)
        val r = max(3.0, min(w, h) * 0.02)
        g.fill(Ellipse2D.Double(u * w - r, v * h - r, 2 * r, 2 * r))
        g.dispose()
        val f = File(dir, "$name.png")
        ImageIO.write(img, "png", f)
        return f
    }

    private fun flatGrey(w: Int, h: Int, name: String, value: Int): File {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(value, value, value)
        g.fillRect(0, 0, w, h)
        g.dispose()
        val f = File(dir, "$name.png")
        ImageIO.write(img, "png", f)
        return f
    }

    private fun redCentroid(img: BufferedImage): Pair<Double, Double>? {
        var sw = 0.0
        var sx = 0.0
        var sy = 0.0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val c = img.getRGB(x, y)
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val wgt = (r - max(g, b)).toDouble()
            if (wgt > 40) {
                sw += wgt
                sx += (x + 0.5) * wgt
                sy += (y + 0.5) * wgt
            }
        }
        return if (sw > 0) (sx / sw) to (sy / sw) else null
    }

    private fun brightest(img: BufferedImage): Pair<Double, Double> {
        val n = img.width * img.height
        val lum = IntArray(n)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val c = img.getRGB(x, y)
            lum[y * img.width + x] = ((c ushr 16) and 0xFF) + ((c ushr 8) and 0xFF) + (c and 0xFF)
        }
        val thr = lum.sortedArray()[(n * 0.997).toInt().coerceAtMost(n - 1)]
        var sw = 0.0
        var sx = 0.0
        var sy = 0.0
        for (i in 0 until n) if (lum[i] >= thr) {
            sw += 1
            sx += i % img.width + 0.5
            sy += i / img.width + 0.5
        }
        return (sx / sw) to (sy / sw)
    }

    private fun assertLands(name: String, img: BufferedImage, predicted: Pair<Double, Double>, tol: Double = TOLERANCE_PX) {
        val measured = redCentroid(img)
        assertNotNull("$name: marker not found (predicted $predicted)", measured)
        val err = hypot(measured!!.first - predicted.first, measured.second - predicted.second)
        assertTrue("$name: measured $measured, predicted $predicted, error $err px", err <= tol)
    }

    private fun mainCase(
        name: String,
        ws: Int,
        hs: Int,
        u: Double,
        v: Double,
        t: ClipTransformData,
        aspect: AspectRatioPreset,
        fit: MainClipFitMode = MainClipFitMode.FILL,
        pad: Float = 0f,
        reframe: AutoReframeData? = null,
        longEdge: Int = 560,
        effect: VideoEffectConfig = VideoEffectConfig(),
        atMs: Long = 0L
    ) {
        val src = makeSource(ws, hs, u, v, "src_$name")
        val clip = MainClip(
            uriString = src.absolutePath, displayName = name, kind = MediaKind.IMAGE, sourceDurationMs = 4000L,
            trimEndMs = 4000L, transform = t, reframe = reframe, videoEffect = effect
        )
        val st = ProjectState(
            aspectRatio = aspect, mainClips = listOf(clip),
            canvasBackground = CanvasBackgroundConfig(fitMode = fit, fitPaddingFraction = pad)
        )
        val img = engine.renderPreviewFrame(st, atMs, longEdge)
        val placement = ParticleTrackResolver.mainClipPlacement(st, clip, 0L, atMs, ws, hs, img.width, img.height, true)
        // The shared helper is exactly ClipPlacementMath with the clip's own settings.
        val direct = ClipPlacementMath.mainClip(
            ws, hs, img.width, img.height, clip.evaluateTransformAt(atMs),
            clip.reframe?.takeIf { it.isMeaningful() }?.evaluateAt(atMs), fit, pad, true,
            ClipPlacementMath.cameraShakeTransform(effect, atMs)
        )
        assertEquals(direct.sourceUvToCanvasPx, placement.sourceUvToCanvasPx)
        assertLands(name, img, placement.canvasPxOfSourceUv(u, v))
    }

    private fun overlayPlacement(st: ProjectState, item: OverlayItem, atMs: Long, ws: Int, hs: Int, img: BufferedImage): ClipPlacement {
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, atMs, st.effectiveDurationMs(item))
        val direct = ClipPlacementMath.overlayMedia(
            ws, hs, img.width, img.height, item.evaluateTransformAt(atMs), anim, true, 1f,
            ClipPlacementMath.cameraShakeTransform(item.videoEffect, atMs)
        )
        val shared = ParticleTrackResolver.overlayPlacement(st, item, atMs, ws, hs, img.width, img.height, true)
        assertEquals(direct.sourceUvToCanvasPx, shared.sourceUvToCanvasPx)
        return shared
    }

    private fun overlayCase(
        name: String,
        ws: Int,
        hs: Int,
        u: Double,
        v: Double,
        t: ClipTransformData,
        aspect: AspectRatioPreset,
        anim: OverlayAnimationConfig = OverlayAnimationConfig(),
        atMs: Long = 0L,
        effect: VideoEffectConfig = VideoEffectConfig()
    ) {
        val src = makeSource(ws, hs, u, v, "ov_$name")
        val item = OverlayItem(
            type = OverlayType.IMAGE, uriString = src.absolutePath, displayName = name, startMs = 0L,
            sourceDurationMs = 3000L, trimEndMs = 3000L, transform = t, animation = anim, videoEffect = effect
        )
        val st = ProjectState(aspectRatio = aspect, overlayTracks = listOf(OverlayTrack(id = "t", name = "t", items = listOf(item))))
        val img = engine.renderPreviewFrame(st, atMs, 560)
        assertLands(name, img, overlayPlacement(st, item, atMs, ws, hs, img).canvasPxOfSourceUv(u, v))
    }

    @Test
    fun mainClipMatchesTheCompositor() {
        mainCase("fill_identity_16x9_on_9x16", 640, 360, 0.45, 0.70, ClipTransformData(), P)
        mainCase("fill_identity_16x9_on_16x9", 640, 360, 0.30, 0.70, ClipTransformData(), L)
        mainCase("fit_pad10_16x9_on_9x16", 640, 360, 0.30, 0.70, ClipTransformData(), P, MainClipFitMode.FIT, 0.10f)
        mainCase("fit_pad0_9x16_on_16x9", 360, 640, 0.80, 0.20, ClipTransformData(), L, MainClipFitMode.FIT, 0f)
        mainCase(
            "fit_pose_off_scale_rot", 640, 360, 0.30, 0.70,
            ClipTransformData(baseOffsetX = 0.2f, baseOffsetY = -0.15f, baseScale = 0.7f, baseRotationDeg = 25f), P, MainClipFitMode.FIT
        )
        mainCase("fill_flipH", 640, 360, 0.30, 0.70, ClipTransformData(flipHorizontal = true), S)
        mainCase("fit_flipV", 640, 360, 0.30, 0.70, ClipTransformData(flipVertical = true), S, MainClipFitMode.FIT)
        for (turns in 0..3) {
            mainCase("fit_turn$turns", 640, 360, 0.30, 0.70, ClipTransformData(rotateQuarterTurns = turns), P, MainClipFitMode.FIT)
        }
        mainCase("fit_flipH_turn1", 640, 360, 0.30, 0.70, ClipTransformData(flipHorizontal = true, rotateQuarterTurns = 1), P, MainClipFitMode.FIT)
        mainCase(
            "fit_crop_flipV_turn3_pose", 640, 360, 0.42, 0.61,
            ClipTransformData(
                flipVertical = true, rotateQuarterTurns = 3, crop = CropRectConfig(0.1f, 0.2f, 0.85f, 0.9f),
                baseOffsetX = -0.1f, baseOffsetY = 0.12f, baseScale = 1.3f, baseRotationDeg = -17f
            ),
            L, MainClipFitMode.FIT, 0.05f
        )
        mainCase("fill_crop_turn1", 640, 360, 0.42, 0.61, ClipTransformData(rotateQuarterTurns = 1, crop = CropRectConfig(0.1f, 0.2f, 0.85f, 0.9f)), P)
        mainCase(
            "reframe_focus_zoom", 640, 360, 0.36, 0.55, ClipTransformData(), P,
            reframe = AutoReframeData(keyframes = listOf(ReframeKeyframe(0L, 0.35f, 0.6f, 1.2f)))
        )
        mainCase(
            "reframe_overrides_fit_pad", 640, 360, 0.36, 0.55, ClipTransformData(baseOffsetX = 0.1f, baseScale = 0.8f), P,
            MainClipFitMode.FIT, 0.2f, AutoReframeData(keyframes = listOf(ReframeKeyframe(0L, 0.35f, 0.6f, 1.0f)))
        )
        mainCase("fit_preview_tier820", 640, 360, 0.30, 0.70, ClipTransformData(baseRotationDeg = 90f), P, MainClipFitMode.FIT, 0f, null, 820)
        mainCase(
            "camera_shake", 640, 360, 0.40, 0.55, ClipTransformData(baseScale = 0.9f), P, MainClipFitMode.FIT,
            effect = VideoEffectConfig(VideoEffectType.CAMERA_SHAKE, 0.8f, 1.3f), atMs = 1370L
        )
    }

    @Test
    fun overlayMediaMatchesTheCompositor() {
        overlayCase("ov_identity", 640, 360, 0.30, 0.70, ClipTransformData(), P)
        overlayCase(
            "ov_offset_scale_rot", 640, 360, 0.30, 0.70,
            ClipTransformData(baseOffsetX = -0.4f, baseOffsetY = 0.3f, baseScale = 1.4f, baseRotationDeg = 33f), P
        )
        overlayCase(
            "ov_flipH_turn1_crop", 400, 600, 0.25, 0.35,
            ClipTransformData(
                flipHorizontal = true, rotateQuarterTurns = 1, crop = CropRectConfig(0.05f, 0.1f, 0.9f, 0.95f),
                baseOffsetX = 0.3f, baseScale = 0.9f, baseRotationDeg = -40f
            ),
            L
        )
        overlayCase(
            "ova_flip3d_swing", 500, 300, 0.3, 0.65, ClipTransformData(baseOffsetX = 0.1f, baseRotationDeg = 10f), P,
            OverlayAnimationConfig(inType = OverlayInOutAnimType.FLIP_3D, inDurationMs = 1000L, loopType = OverlayLoopAnimType.SWING), 350L
        )
        overlayCase(
            "ova_stretch_slide", 500, 300, 0.3, 0.65, ClipTransformData(baseOffsetY = -0.2f, flipHorizontal = true), L,
            OverlayAnimationConfig(
                inType = OverlayInOutAnimType.STRETCH, inDurationMs = 1200L,
                outType = OverlayInOutAnimType.SLIDE_LEFT, outDurationMs = 1000L
            ),
            2600L
        )
        overlayCase(
            "ova_stretch_early_rot30", 500, 300, 0.3, 0.65, ClipTransformData(baseOffsetX = -0.2f, baseRotationDeg = 30f, baseScale = 1.2f), P,
            OverlayAnimationConfig(inType = OverlayInOutAnimType.STRETCH, inDurationMs = 1200L), 150L
        )
        overlayCase(
            "ova_flip3d_early_rot", 500, 300, 0.3, 0.65, ClipTransformData(baseOffsetY = 0.15f, baseRotationDeg = -50f), S,
            OverlayAnimationConfig(inType = OverlayInOutAnimType.FLIP_3D, inDurationMs = 1500L), 500L
        )
        overlayCase(
            "ov_camera_shake", 500, 300, 0.6, 0.4, ClipTransformData(baseScale = 1.5f), P,
            effect = VideoEffectConfig(VideoEffectType.CAMERA_SHAKE, 1f, 1f), atMs = 820L
        )
    }

    @Test
    fun relightLightPositionUsesTheOrientedUv() {
        val cases = listOf(
            Triple(ClipTransformData(), 0.30f to 0.40f, L to MainClipFitMode.FILL),
            Triple(ClipTransformData(), 0.30f to 0.40f, P to MainClipFitMode.FIT),
            Triple(ClipTransformData(flipHorizontal = true, rotateQuarterTurns = 1), 0.30f to 0.40f, P to MainClipFitMode.FIT),
            Triple(ClipTransformData(baseOffsetX = 0.2f, baseScale = 0.8f, baseRotationDeg = 30f), 0.70f to 0.30f, S to MainClipFitMode.FIT)
        )
        for ((i, c) in cases.withIndex()) {
            val (t, light, view) = c
            val ws = 480
            val hs = 270
            val src = flatGrey(ws, hs, "flat_$i", 120)
            val depth = flatGrey(96, 54, "depth_$i", 128)
            val rl = RelightData(
                enabled = true, hasAiDepthMap = true, isVideoSequence = false, depthImagePath = depth.absolutePath,
                ambientLevel = 0.5f,
                lights = listOf(
                    VirtualLight3D(
                        type = RelightLightType.POINT_3D, x = light.first, y = light.second, z = 0.6f,
                        intensity = 2.0f, radius = 0.35f, softness = 0.5f, colorArgb = 0xFFFFFFFFL
                    )
                )
            )
            val clip = MainClip(
                uriString = src.absolutePath, displayName = "rl$i", kind = MediaKind.IMAGE, sourceDurationMs = 2000L,
                trimEndMs = 2000L, transform = t, relight = rl
            )
            val st = ProjectState(aspectRatio = view.first, mainClips = listOf(clip), canvasBackground = CanvasBackgroundConfig(fitMode = view.second))
            val img = engine.renderPreviewFrame(st, 0L, 560)
            val placement = ParticleTrackResolver.mainClipPlacement(st, clip, 0L, 0L, ws, hs, img.width, img.height, true)
            val (uo, vo) = ClipPlacementMath.orientedUvFromLightXY(
                light.first.toDouble(), light.second.toDouble(), placement.oriented.orientedW, placement.oriented.orientedH
            )
            val predicted = placement.canvasPxOfOrientedUv(uo, vo)
            val measured = brightest(img)
            val err = hypot(measured.first - predicted.first, measured.second - predicted.second)
            assertTrue("relight case $i: measured $measured, predicted $predicted, error $err px", err <= 1.5)
        }
    }

    @Test
    fun trackResolverAndPickAgreeWithTheRenderedFrame() {
        // Main clip (FIT, crop, flip, turn, pose) under an overlay photo with an animation.
        val mainSrc = makeSource(640, 360, 0.42, 0.61, "track_main")
        val clip = MainClip(
            id = "main", uriString = mainSrc.absolutePath, displayName = "main", kind = MediaKind.IMAGE,
            sourceDurationMs = 4000L, trimEndMs = 4000L,
            transform = ClipTransformData(
                flipVertical = true, rotateQuarterTurns = 3, crop = CropRectConfig(0.1f, 0.2f, 0.85f, 0.9f),
                baseOffsetX = -0.1f, baseOffsetY = 0.12f, baseScale = 1.3f, baseRotationDeg = -17f
            )
        )
        val st = ProjectState(
            aspectRatio = L, mainClips = listOf(clip),
            canvasBackground = CanvasBackgroundConfig(fitMode = MainClipFitMode.FIT, fitPaddingFraction = 0.05f)
        )
        val emitter = OverlayItem(id = "emitter", type = OverlayType.TEXT, displayName = "Partículas", startMs = 0L, sourceDurationMs = 4000L, trimEndMs = 4000L)
        val img = engine.renderPreviewFrame(st, 700L, 560)
        val marker = redCentroid(img)!!
        val track = ParticleTrackData(
            targetClipId = "main", targetUri = clip.uriString, frameWidth = 640, frameHeight = 360,
            points = listOf(ParticleTrackPoint(0L, 0.42f, 0.61f, 0.1f))
        )
        val anchor = ParticleTrackResolver.resolve(st, emitter, track, 700L, img.width, img.height, true)
        assertNotNull(anchor)
        assertTrue("resolve vs render", hypot(anchor!!.x - marker.first, anchor.y - marker.second) <= TOLERANCE_PX)
        val pose = ParticleTrackResolver.emitterPoseAt(st, emitter, ParticleEmitterConfig(tracking = track), 700L, img.width, img.height, true)
        assertTrue("pose vs render", hypot(pose.x - marker.first, pose.y - marker.second) <= TOLERANCE_PX)
        // Click on the rendered marker: the pick finds the clip and the marker's source uv.
        val picked = ParticleTrackResolver.pickTarget(st, 700L, marker.first.toFloat(), marker.second.toFloat(), img.width, img.height, true) {
            if (it == "main") 640 to 360 else null
        }
        assertNotNull(picked)
        assertEquals("main", picked!!.clipId)
        assertEquals(false, picked.isOverlay)
        assertTrue("picked u ${picked.sourceU}", kotlin.math.abs(picked.sourceU - 0.42f) < 0.004f)
        assertTrue("picked v ${picked.sourceV}", kotlin.math.abs(picked.sourceV - 0.61f) < 0.006f)

        // Overlay photo above the main clip: the pick goes to the overlay, and the track follows it.
        val ovSrc = makeSource(400, 600, 0.35, 0.3, "track_overlay")
        val ov = OverlayItem(
            id = "photo", type = OverlayType.IMAGE, uriString = ovSrc.absolutePath, displayName = "photo", startMs = 0L,
            sourceDurationMs = 4000L, trimEndMs = 4000L,
            transform = ClipTransformData(flipHorizontal = true, baseOffsetX = 0.35f, baseOffsetY = -0.2f, baseScale = 1.2f, baseRotationDeg = 20f),
            animation = OverlayAnimationConfig(inType = OverlayInOutAnimType.STRETCH, inDurationMs = 1200L)
        )
        // A main clip without a red marker, so only the overlay marker is red.
        val plain = flatGrey(640, 360, "track_plain_main", 85)
        val st2 = ProjectState(
            aspectRatio = P,
            mainClips = listOf(MainClip(id = "bg", uriString = plain.absolutePath, displayName = "bg", kind = MediaKind.IMAGE, sourceDurationMs = 4000L, trimEndMs = 4000L)),
            overlayTracks = listOf(OverlayTrack(id = "t", name = "t", items = listOf(ov)))
        )
        val img2 = engine.renderPreviewFrame(st2, 400L, 560)
        val m2 = redCentroid(img2)!!
        val picked2 = ParticleTrackResolver.pickTarget(st2, 400L, m2.first.toFloat(), m2.second.toFloat(), img2.width, img2.height, true) {
            when (it) {
                "photo" -> 400 to 600
                "bg" -> 640 to 360
                else -> null
            }
        }
        assertNotNull(picked2)
        assertEquals("photo", picked2!!.clipId)
        assertTrue(picked2.isOverlay)
        val track2 = ParticleTrackData(
            targetClipId = "photo", targetIsOverlay = true, targetUri = ov.uriString, frameWidth = 400, frameHeight = 600,
            points = listOf(ParticleTrackPoint(picked2.sourceTimeMs, picked2.sourceU, picked2.sourceV, 0.1f))
        )
        val a2 = ParticleTrackResolver.resolve(st2, emitter, track2, 400L, img2.width, img2.height, true)
        assertNotNull(a2)
        assertTrue("overlay resolve vs render", hypot(a2!!.x - m2.first, a2.y - m2.second) <= TOLERANCE_PX)
        assertTrue("picked overlay u ${picked2.sourceU}", kotlin.math.abs(picked2.sourceU - 0.35f) < 0.015f)
        assertTrue("picked overlay v ${picked2.sourceV}", kotlin.math.abs(picked2.sourceV - 0.3f) < 0.015f)
    }
}
