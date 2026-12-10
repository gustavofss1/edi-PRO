package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TransformModelsTest {

    @Test
    fun `evaluateAt interpolates linear and eased transform keyframes`() {
        val linear = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(0L, offsetX = -0.2f, offsetY = 0f, scale = 1.0f, rotationDeg = 0f, opacity = 0.2f, easing = TransformEasing.LINEAR),
                TransformKeyframe(1000L, offsetX = 0.2f, offsetY = 0.4f, scale = 1.8f, rotationDeg = 90f, opacity = 1.0f, easing = TransformEasing.LINEAR)
            )
        )
        val mid = linear.evaluateAt(500L)
        assertEquals(0.0f, mid.offsetX, 0.001f)
        assertEquals(0.2f, mid.offsetY, 0.001f)
        assertEquals(1.4f, mid.scale, 0.001f)
        assertEquals(45f, mid.rotationDeg, 0.01f)
        assertEquals(0.6f, mid.opacity, 0.001f)

        val easeOut = linear.copy(
            keyframes = listOf(
                linear.keyframes[0],
                linear.keyframes[1].copy(easing = TransformEasing.EASE_OUT)
            )
        )
        val midEaseOut = easeOut.evaluateAt(250L)
        // Cubic ease-out moves faster at beginning (1 - (0.75)^3 = 0.578125)
        assertTrue(midEaseOut.scale > 1.4f, "Expected EASE_OUT to overshoot linear 1.2f at t=0.25, got ${midEaseOut.scale}")
    }

    @Test
    fun `splitMainClipByIndex slices transform keyframes seamlessly without jump`() {
        val clip = MainClip(
            id = "main-1",
            uriString = "/tmp/sample.mp4",
            displayName = "Clip",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 4000L,
            trimStartMs = 0L,
            trimEndMs = 4000L,
            transform = ClipTransformData(
                flipHorizontal = true,
                rotateQuarterTurns = 1,
                crop = CropRectConfig(left = 0.1f, top = 0f, right = 0.9f, bottom = 1f, aspectPreset = CropAspectPreset.PORTRAIT_4_5),
                keyframes = listOf(
                    TransformKeyframe(0L, scale = 1.0f, rotationDeg = 0f, easing = TransformEasing.LINEAR),
                    TransformKeyframe(4000L, scale = 1.8f, rotationDeg = 80f, easing = TransformEasing.LINEAR)
                )
            )
        )
        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 2000L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )
        val outcome = ClipSplitHelper.splitAtPlayhead(state)
        val success = assertIs<SplitOutcome.Success>(outcome)
        assertEquals(2, success.updatedState.mainClips.size)

        val left = success.updatedState.mainClips[0]
        val right = success.updatedState.mainClips[1]

        assertTrue(left.transform.flipHorizontal)
        assertTrue(right.transform.flipHorizontal)
        assertEquals(1, left.transform.normalizedQuarterTurns())
        assertEquals(1, right.transform.normalizedQuarterTurns())

        val leftEnd = left.evaluateTransformAt(left.durationMs)
        val rightStart = right.evaluateTransformAt(0L)
        assertEquals(1.4f, leftEnd.scale, 0.01f)
        assertEquals(1.4f, rightStart.scale, 0.01f)
        assertEquals(40f, leftEnd.rotationDeg, 0.1f)
        assertEquals(40f, rightStart.rotationDeg, 0.1f)
    }

    @Test
    fun `crop aspect ratio and cropAndFlipPixels produce accurate dimensions and orientation`() {
        val squareCrop = CropAspectPreset.SQUARE_1_1.computeCenteredCrop(16f / 9f)
        assertTrue(squareCrop.isCropped())
        assertTrue(abs((squareCrop.right - squareCrop.left) - (9f / 16f)) < 0.01f)
        assertEquals(0f, squareCrop.top, 0.001f)
        assertEquals(1f, squareCrop.bottom, 0.001f)

        // 4x2 grid: top row [R, G, B, W], bottom row [K, Y, C, M]
        val w = 4
        val h = 2
        val R = 0xFFFF0000.toInt()
        val G = 0xFF00FF00.toInt()
        val B = 0xFF0000FF.toInt()
        val W = 0xFFFFFFFF.toInt()
        val K = 0xFF000000.toInt()
        val Y = 0xFFFFFF00.toInt()
        val C = 0xFF00FFFF.toInt()
        val M = 0xFFFF00FF.toInt()
        val src = intArrayOf(R, G, B, W, K, Y, C, M)

        // FlipH only: top row becomes [W, B, G, R]
        val flipped = VisualFxProcessor.cropAndFlipPixels(src, w, h, flipH = true)
        assertEquals(4, flipped.width)
        assertEquals(2, flipped.height)
        assertEquals(W, flipped.pixels[0])
        assertEquals(R, flipped.pixels[3])

        // 90 deg CW rotation on 4x2 -> 2x4; top-left output pixel comes from bottom-left (K), top-right from top-left (R)
        val rot90 = VisualFxProcessor.cropAndFlipPixels(src, w, h, rotateQuarterTurns = 1)
        assertEquals(2, rot90.width)
        assertEquals(4, rot90.height)
        assertEquals(K, rot90.pixels[0])
        assertEquals(R, rot90.pixels[1])
        assertEquals(M, rot90.pixels[rot90.pixels.size - 2])
        assertEquals(W, rot90.pixels[rot90.pixels.size - 1])
    }

    @Test
    fun `gradient and soft blur background helpers produce valid opaque ARGB pixels`() {
        val grad = VisualFxProcessor.renderGradientBackgroundPixels(
            width = 32,
            height = 64,
            startColorArgb = 0xFF000000L,
            endColorArgb = 0xFFFFFFFFL,
            angleDeg = 0f
        )
        assertEquals(32 * 64, grad.size)
        val leftLum = grad[0] and 0xFF
        val rightLum = grad[31] and 0xFF
        assertTrue(rightLum > leftLum + 200)

        val src = IntArray(40 * 30) { idx -> if (idx % 2 == 0) 0xFF204080.toInt() else 0xFF4080C0.toInt() }
        val blur = VisualFxProcessor.renderSoftBlurSmall(src, 40, 30, 720, 1280, blurIntensity = 0.7f)
        assertTrue(blur.width in 32..136)
        assertTrue(blur.height in 32..136)
        assertTrue(blur.pixels.all { (it ushr 24) and 0xFF == 255 })
    }

    @Test
    fun `ProjectSerializer round-trips Phase 3 transform and canvasBackground and stays backward compatible`() {
        val main = MainClip(
            uriString = "/tmp/clip.mp4",
            displayName = "Clip",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 5000L,
            transform = ClipTransformData(
                baseScale = 1.1f,
                flipVertical = true,
                rotateQuarterTurns = 2,
                crop = CropRectConfig(left = 0.05f, top = 0.1f, right = 0.95f, bottom = 0.9f, aspectPreset = CropAspectPreset.SQUARE_1_1),
                keyframes = listOf(
                    TransformKeyframe(0L, scale = 1.0f, easing = TransformEasing.EASE_IN_OUT),
                    TransformKeyframe(3000L, scale = 1.35f, offsetX = 0.15f, easing = TransformEasing.EASE_OUT)
                )
            )
        )
        val layer = OverlayItem(
            type = OverlayType.TEXT,
            displayName = "Titulo",
            startMs = 0L,
            sourceDurationMs = 3000L,
            trimEndMs = 3000L,
            transform = ClipTransformData(
                flipHorizontal = true,
                keyframes = listOf(
                    TransformKeyframe(0L, opacity = 0f, scale = 0.8f),
                    TransformKeyframe(800L, opacity = 1f, scale = 1.15f)
                )
            )
        )
        val original = ProjectState(
            projectName = "Fase3Test",
            mainClips = listOf(main),
            overlayTracks = listOf(OverlayTrack(id = "ov-1", name = "Camada 1", items = listOf(layer))),
            canvasBackground = CanvasBackgroundConfig(
                mode = CanvasBackgroundMode.GRADIENT,
                fitMode = MainClipFitMode.FIT,
                gradientStartArgb = 0xFF112233L,
                gradientEndArgb = 0xFFCC4488L,
                gradientAngleDeg = 90f,
                blurIntensity = 0.8f,
                fitPaddingFraction = 0.08f
            )
        )

        val json = ProjectSerializer.toJsonString(original)
        val decoded = ProjectSerializer.fromJsonString(json)

        assertEquals(CanvasBackgroundMode.GRADIENT, decoded.canvasBackground.mode)
        assertEquals(MainClipFitMode.FIT, decoded.canvasBackground.fitMode)
        assertEquals(0xFF112233L, decoded.canvasBackground.gradientStartArgb)
        assertEquals(0.08f, decoded.canvasBackground.fitPaddingFraction, 0.001f)

        val dMain = decoded.mainClips.first()
        assertTrue(dMain.transform.flipVertical)
        assertEquals(2, dMain.transform.normalizedQuarterTurns())
        assertEquals(CropAspectPreset.SQUARE_1_1, dMain.transform.crop.aspectPreset)
        assertEquals(2, dMain.transform.keyframes.size)
        assertEquals(1.35f, dMain.transform.keyframes[1].scale, 0.001f)

        val dLayer = decoded.overlayTracks.first().items.first()
        assertTrue(dLayer.transform.flipHorizontal)
        assertEquals(2, dLayer.transform.keyframes.size)

        // Legacy compatibility: JSON without transform or canvasBackground fields
        val legacyJson = """
            {
              "projectId": "legacy-1",
              "projectName": "Antigo",
              "mainClips": [
                { "id": "m1", "uriString": "/a.mp4", "displayName": "A", "kind": "VIDEO", "sourceDurationMs": 2000 }
              ],
              "overlayTracks": [
                {
                  "id": "t1",
                  "name": "Camada",
                  "items": [
                    { "id": "i1", "type": "IMAGE", "displayName": "Img", "startMs": 0, "sourceDurationMs": 2000, "offsetX": 0.25, "scale": 1.3 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val legacy = ProjectSerializer.fromJsonString(legacyJson)
        assertEquals(CanvasBackgroundMode.BLACK, legacy.canvasBackground.mode)
        assertFalse(legacy.mainClips.first().transform.isActive())
        assertEquals(0.25f, legacy.overlayTracks.first().items.first().evaluateTransformAt(500L).offsetX, 0.001f)
        assertEquals(1.3f, legacy.overlayTracks.first().items.first().evaluateTransformAt(500L).scale, 0.001f)
    }
}
