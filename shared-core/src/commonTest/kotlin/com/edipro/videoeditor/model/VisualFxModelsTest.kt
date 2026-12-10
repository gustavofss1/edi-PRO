package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class VisualFxModelsTest {

    private fun solidArgb(w: Int, h: Int, color: Int): IntArray = IntArray(w * h) { color }

    private fun gradientArgb(w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val r = ((x * 255) / (w - 1).coerceAtLeast(1)) and 0xFF
                val g = ((y * 255) / (h - 1).coerceAtLeast(1)) and 0xFF
                val b = (((x + y) * 127) / (w + h).coerceAtLeast(1)) and 0xFF
                out[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    @Test
    fun chromaKeyRemovesGreenAndProtectsRedSubject() {
        val w = 32
        val h = 32
        val src = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (x in 10..21 && y in 10..21) 0xFFE62828.toInt() else 0xFF00D148.toInt()
        }
        val keyed = VisualFxProcessor.applyChromaKeyPixels(
            srcArgb = src,
            width = w,
            height = h,
            config = ChromaKeyConfig(
                enabled = true,
                keyColorArgb = 0xFF00D148L,
                intensity = 0.35f,
                smoothness = 0.12f,
                spillSuppression = 0.50f,
                shadowProtection = 0.25f
            )
        )
        // Corner green pixel must become transparent
        val cornerA = (keyed[0] ushr 24) and 0xFF
        assertTrue(cornerA < 10, "Green screen corner alpha should be keyed out, was $cornerA")

        // Center red subject must stay fully opaque
        val centerA = (keyed[16 * w + 16] ushr 24) and 0xFF
        assertEquals(255, centerA, "Red subject alpha should remain 255")

        // Black luma key test
        val darkBright = intArrayOf(0xFF050505.toInt(), 0xFFF5F5F5.toInt())
        val lumaKeyed = VisualFxProcessor.applyChromaKeyPixels(
            srcArgb = darkBright,
            width = 2,
            height = 1,
            config = ChromaKeyConfig(enabled = true, keyColorArgb = 0xFF000000L, intensity = 0.30f, smoothness = 0.10f)
        )
        assertTrue(((lumaKeyed[0] ushr 24) and 0xFF) < 20)
        assertEquals(255, (lumaKeyed[1] ushr 24) and 0xFF)
    }

    @Test
    fun maskShapesEvaluateAndInvertCleanly() {
        val w = 48
        val h = 48
        val white = solidArgb(w, h, 0xFFFFFFFF.toInt())
        for (shape in MaskShapeType.entries) {
            if (shape == MaskShapeType.NONE) continue
            val masked = VisualFxProcessor.applyMaskPixels(
                srcArgb = white,
                width = w,
                height = h,
                mask = MaskConfig(shape = shape, feather = 0.04f, invert = false)
            )
            val outsidePx = if (shape == MaskShapeType.SPLIT) masked[w - 1] else masked[0]
            val cornerA = (outsidePx ushr 24) and 0xFF
            val centerOrLeft = if (shape == MaskShapeType.SPLIT) {
                (masked[24 * w + 8] ushr 24) and 0xFF
            } else {
                (masked[24 * w + 24] ushr 24) and 0xFF
            }
            assertEquals(255, centerOrLeft, "Shape $shape should keep inside region opaque")
            assertTrue(cornerA < 30, "Shape $shape should hide outside edge, got alpha=$cornerA")

            // Test invert on the same pixel coordinates
            val covNormal = VisualFxProcessor.evaluateMaskCoverage(0.02f, 0.02f, 1f, MaskConfig(shape = shape, invert = false))
            val covInvert = VisualFxProcessor.evaluateMaskCoverage(0.02f, 0.02f, 1f, MaskConfig(shape = shape, invert = true))
            assertTrue(abs((covNormal + covInvert) - 1f) < 0.001f)
        }
    }

    @Test
    fun allTwelveVideoEffectsRunCleanlyAndPreserveAlpha() {
        val w = 40
        val h = 40
        val src = gradientArgb(w, h)
        // Put transparent stripe on top row
        for (x in 0 until w) src[x] = 0x00112233
        for (effectType in VideoEffectType.entries) {
            if (effectType == VideoEffectType.NONE) continue
            val sampleTime = if (effectType == VideoEffectType.FLASH_STROBE) 280L else 450L
            val fx = VisualFxProcessor.applyVideoEffectPixels(
                srcArgb = src,
                width = w,
                height = h,
                config = VideoEffectConfig(type = effectType, intensity = 0.75f, speed = 1.2f),
                localTimeMs = sampleTime
            )
            assertEquals(src.size, fx.size)
            assertEquals(0, (fx[0] ushr 24) and 0xFF, "$effectType must preserve transparent alpha")
            assertEquals(255, (fx[20 * w + 20] ushr 24) and 0xFF, "$effectType must preserve opaque alpha")
            var diffCount = 0
            for (i in src.indices) {
                if (fx[i] != src[i]) diffCount++
            }
            assertTrue(diffCount > 50, "$effectType should visibly modify image pixels (diffCount=$diffCount)")
        }
    }

    @Test
    fun blendModesComputeExpectedPorterDuffResults() {
        val gray = 0xFF808080.toInt()
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val quarter = 0xFF404040.toInt()
        val threeQuarter = 0xFFC0C0C0.toInt()

        // Screen with black is identity (removes black bg)
        assertEquals(gray, VisualFxProcessor.blendArgbPixel(gray, black, BlendModeType.SCREEN, 1f))
        // Screen with white produces white
        assertEquals(white, VisualFxProcessor.blendArgbPixel(gray, white, BlendModeType.SCREEN, 1f))
        // Multiply with white is identity (removes white bg)
        assertEquals(gray, VisualFxProcessor.blendArgbPixel(gray, white, BlendModeType.MULTIPLY, 1f))
        // Add clamps nicely
        val added = VisualFxProcessor.blendArgbPixel(gray, threeQuarter, BlendModeType.ADD, 1f)
        assertEquals(255, (added ushr 16) and 0xFF)
        // Darken & Lighten
        assertEquals(quarter, VisualFxProcessor.blendArgbPixel(gray, quarter, BlendModeType.DARKEN, 1f))
        assertEquals(threeQuarter, VisualFxProcessor.blendArgbPixel(gray, threeQuarter, BlendModeType.LIGHTEN, 1f))
        // Overlay & Soft Light execute cleanly within bounds
        val ov = VisualFxProcessor.blendArgbPixel(quarter, threeQuarter, BlendModeType.OVERLAY, 1f)
        val sl = VisualFxProcessor.blendArgbPixel(gray, threeQuarter, BlendModeType.SOFT_LIGHT, 1f)
        assertEquals(255, (ov ushr 24) and 0xFF)
        assertEquals(255, (sl ushr 24) and 0xFF)

        // Region helper mutates in place cleanly
        val dst = intArrayOf(gray, gray)
        val src = intArrayOf(white, black)
        VisualFxProcessor.blendRegionInPlace(dst, src, 2, BlendModeType.MULTIPLY, 1f)
        assertEquals(gray, dst[0])
        assertEquals(black, dst[1])
    }

    @Test
    fun serializerAndSplitPreservePhase2VisualFxFields() {
        val mainClip = MainClip(
            id = "m1",
            uriString = "file:///clip.mp4",
            displayName = "Clip FX",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 5000L,
            videoEffect = VideoEffectConfig(VideoEffectType.VHS_RETRO, intensity = 0.8f, speed = 1.4f),
            mask = MaskConfig(MaskShapeType.HEART, centerX = 0.45f, centerY = 0.55f, feather = 0.1f, invert = true),
            chromaKey = ChromaKeyConfig(enabled = true, keyColorArgb = 0xFF00D148L, intensity = 0.40f)
        )
        val ov = OverlayItem(
            id = "ov1",
            type = OverlayType.VIDEO,
            uriString = "file:///green.mp4",
            displayName = "Layer Chroma",
            startMs = 0L,
            sourceDurationMs = 4000L,
            videoEffect = VideoEffectConfig(VideoEffectType.NEON_EDGE, intensity = 0.6f),
            mask = MaskConfig(MaskShapeType.CIRCLE, cornerRadius = 0.2f),
            blendMode = BlendModeType.SCREEN,
            chromaKey = ChromaKeyConfig(enabled = true, keyColorArgb = 0xFF0055FFL, intensity = 0.38f)
        )
        val project = ProjectState(
            mainClips = listOf(mainClip),
            overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = listOf(ov))),
            playheadMs = 2000L,
            selection = SelectionTarget.MainClipTarget("m1")
        )

        val json = ProjectSerializer.toJsonString(project)
        val decoded = ProjectSerializer.fromJsonString(json)

        val dMain = decoded.mainClips.single()
        assertEquals(VideoEffectType.VHS_RETRO, dMain.videoEffect.type)
        assertEquals(MaskShapeType.HEART, dMain.mask.shape)
        assertTrue(dMain.mask.invert)
        assertTrue(dMain.chromaKey.enabled)

        val dOv = decoded.overlayTracks.single().items.single()
        assertEquals(VideoEffectType.NEON_EDGE, dOv.videoEffect.type)
        assertEquals(MaskShapeType.CIRCLE, dOv.mask.shape)
        assertEquals(BlendModeType.SCREEN, dOv.blendMode)
        assertEquals(0xFF0055FFL, dOv.chromaKey.keyColorArgb)

        // Legacy JSON with zero Phase 2 keys decodes with safe defaults
        val legacyJson = """
            {
              "version": 1,
              "projectId": "leg1",
              "projectName": "Antigo",
              "mainClips": [
                { "id": "c1", "uriString": "file:///old.mp4", "kind": "VIDEO", "sourceDurationMs": 3000 }
              ]
            }
        """.trimIndent()
        val legacyDecoded = ProjectSerializer.fromJsonString(legacyJson)
        assertFalse(legacyDecoded.mainClips.single().videoEffect.isActive())
        assertFalse(legacyDecoded.mainClips.single().mask.isActive())
        assertFalse(legacyDecoded.mainClips.single().chromaKey.isActive())

        // Splitting preserves Phase 2 fields on both halves
        val splitMain = ClipSplitHelper.splitAtPlayhead(project) as SplitOutcome.Success
        assertEquals(2, splitMain.updatedState.mainClips.size)
        assertEquals(VideoEffectType.VHS_RETRO, splitMain.updatedState.mainClips[0].videoEffect.type)
        assertEquals(VideoEffectType.VHS_RETRO, splitMain.updatedState.mainClips[1].videoEffect.type)
        assertNotEquals(splitMain.updatedState.mainClips[0].id, splitMain.updatedState.mainClips[1].id)

        val splitOvState = project.copy(selection = SelectionTarget.OverlayItemTarget("t1", "ov1"))
        val splitOv = ClipSplitHelper.splitAtPlayhead(splitOvState) as SplitOutcome.Success
        val ovItems = splitOv.updatedState.overlayTracks.single().items
        assertEquals(2, ovItems.size)
        assertEquals(BlendModeType.SCREEN, ovItems[0].blendMode)
        assertEquals(BlendModeType.SCREEN, ovItems[1].blendMode)
        assertTrue(ovItems[0].chromaKey.isActive())
        assertTrue(ovItems[1].chromaKey.isActive())
    }
}
