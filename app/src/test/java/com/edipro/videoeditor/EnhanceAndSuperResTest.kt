package com.edipro.videoeditor

import com.edipro.videoeditor.ai.EnhanceImageMath
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.ColorGradePreset
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.VideoEnhanceData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EnhanceAndSuperResTest {

    @Test
    fun identityColorMatrixIsExactAndBwPresetDesaturatesColorCleanly() {
        val neutral = VideoEnhanceData()
        val m = EnhanceImageMath.buildColorMatrix4x5(neutral)
        assertEquals(20, m.size)
        assertEquals(1f, m[0], 1e-5f)
        assertEquals(1f, m[6], 1e-5f)
        assertEquals(1f, m[12], 1e-5f)
        assertEquals(1f, m[18], 1e-5f)
        assertEquals(0f, m[4], 1e-5f)
        assertEquals(0f, m[9], 1e-5f)
        assertEquals(0f, m[14], 1e-5f)

        // Pure colorful pixel with semi-transparent alpha (0x80)
        val px = intArrayOf((0x80 shl 24) or (220 shl 16) or (90 shl 8) or 40)
        val bw = EnhanceImageMath.applyColorGradeAndSharpenPixels(px, 1, 1, ColorGradePreset.BW_DRAMA.toEnhanceData())
        val a = (bw[0] ushr 24) and 0xFF
        val r = (bw[0] ushr 16) and 0xFF
        val g = (bw[0] ushr 8) and 0xFF
        val b = bw[0] and 0xFF
        assertEquals("Alpha must be preserved", 0x80, a)
        assertTrue("B&W preset must produce equal R/G/B ($r,$g,$b)", abs(r - g) <= 1 && abs(g - b) <= 1)

        // Warm temperature boosts red relative to blue
        val warm = EnhanceImageMath.applyColorGradeAndSharpenPixels(
            intArrayOf((0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128),
            1, 1,
            VideoEnhanceData(temperature = 0.8f)
        )
        val wr = (warm[0] ushr 16) and 0xFF
        val wb = warm[0] and 0xFF
        assertTrue("Warm temperature should make R ($wr) > B ($wb)", wr > wb + 15)
    }

    @Test
    fun unsharpMaskBoostsEdgeContrastAndVignetteDarkensCornersRelativeToCenter() {
        val w = 32
        val h = 32
        // Vertical step edge at x = 16 (left=80, right=180)
        val step = IntArray(w * h) { idx ->
            val x = idx % w
            val v = if (x < 16) 80 else 180
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val sharpened = EnhanceImageMath.applyColorGradeAndSharpenPixels(
            step, w, h,
            VideoEnhanceData(sharpness = 0.85f)
        )
        val leftOfEdge = (sharpened[16 * w + 15] ushr 16) and 0xFF
        val rightOfEdge = (sharpened[16 * w + 16] ushr 16) and 0xFF
        assertTrue("Unsharp mask should darken dark side of edge ($leftOfEdge < 80)", leftOfEdge < 80)
        assertTrue("Unsharp mask should brighten bright side of edge ($rightOfEdge > 180)", rightOfEdge > 180)

        // Flat gray frame with strong vignette
        val flat = IntArray(w * h) { (0xFF shl 24) or (180 shl 16) or (180 shl 8) or 180 }
        val vig = EnhanceImageMath.applyColorGradeAndSharpenPixels(flat, w, h, VideoEnhanceData(vignette = 0.9f))
        val centerLuma = (vig[(h / 2) * w + (w / 2)] ushr 16) and 0xFF
        val cornerLuma = (vig[0] ushr 16) and 0xFF
        assertTrue("Vignette must keep center bright ($centerLuma) and darken corner ($cornerLuma)", centerLuma > cornerLuma + 50)
    }

    @Test
    fun featheredTileGridCoversNonMultipleImageSeamlesslyWithExactRgbReconstruction() {
        val imgW = 200
        val imgH = 150
        val tileSize = 128
        val overlap = 16
        val scale = 2
        val outW = imgW * scale
        val outH = imgH * scale

        // Smooth colorful gradient across the entire image
        val src = IntArray(imgW * imgH) { idx ->
            val x = idx % imgW
            val y = idx / imgW
            val r = (x * 255) / (imgW - 1)
            val g = (y * 255) / (imgH - 1)
            val b = ((x + y) * 255) / (imgW + imgH - 2)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val tiles = EnhanceImageMath.computeTileGrid(imgW, imgH, tileSize, overlap)
        assertEquals(4, tiles.size) // 2x2 overlapped grid for 200x150

        val accR = FloatArray(outW * outH)
        val accG = FloatArray(outW * outH)
        val accB = FloatArray(outW * outH)
        val accW = FloatArray(outW * outH)

        for (tile in tiles) {
            val nchwIn = EnhanceImageMath.extractTileToNchw(src, imgW, imgH, tile, tileSize)
            // Simulated exact 2x upscaler (nearest replicate)
            val outTileSize = tileSize * scale
            val inPlane = tileSize * tileSize
            val outPlane = outTileSize * outTileSize
            val nchwOut = FloatArray(3 * outPlane)
            for (c in 0 until 3) {
                for (oy in 0 until outTileSize) {
                    val sy = oy / scale
                    for (ox in 0 until outTileSize) {
                        val sx = ox / scale
                        nchwOut[c * outPlane + oy * outTileSize + ox] = nchwIn[c * inPlane + sy * tileSize + sx]
                    }
                }
            }
            EnhanceImageMath.accumulateUpscaledTile(
                tileNchw = nchwOut,
                tile = tile,
                tileSize = tileSize,
                scale = scale,
                overlap = overlap,
                outW = outW,
                outH = outH,
                accR = accR,
                accG = accG,
                accB = accB,
                accW = accW
            )
        }

        val stitched = EnhanceImageMath.finalizeAccumulatedArgb(accR, accG, accB, accW)
        assertEquals(outW * outH, stitched.size)

        // Every single pixel in the 400x300 output must have positive weight and match source RGB with zero seam artifacts!
        for (oy in 0 until outH) {
            val sy = oy / scale
            for (ox in 0 until outW) {
                val sx = ox / scale
                val outPx = stitched[oy * outW + ox]
                val refPx = src[sy * imgW + sx]
                assertTrue("Weight must be > 0 at ($ox,$oy)", accW[oy * outW + ox] > 0f)
                assertEquals("R seam error at ($ox,$oy)", (refPx ushr 16) and 0xFF, (outPx ushr 16) and 0xFF)
                assertEquals("G seam error at ($ox,$oy)", (refPx ushr 8) and 0xFF, (outPx ushr 8) and 0xFF)
                assertEquals("B seam error at ($ox,$oy)", refPx and 0xFF, outPx and 0xFF)
            }
        }
    }

    @Test
    fun enhanceDataFrameLookupAndJsonSerializationRoundTripAccurately() {
        val enhance = VideoEnhanceData(
            enabled = true,
            preset = ColorGradePreset.CINEMA,
            brightness = 0.12f,
            contrast = 0.25f,
            saturation = -0.15f,
            temperature = 0.30f,
            sharpness = 0.60f,
            vignette = 0.40f,
            upscaleVariant = SuperResModelVariant.REALESRGAN_X4_V3,
            isVideoSequence = true,
            frameDir = "/tmp/sr_frames",
            frameFps = 12,
            frameCount = 24,
            sourceTrimStartMs = 500L
        )
        assertEquals("/tmp/sr_frames/sr_00012.webp", enhance.resolveUpscaledFramePath(1000L))
        assertEquals("/tmp/sr_frames/sr_00023.webp", enhance.resolveUpscaledFramePath(99999L))

        val state = ProjectState(
            mainClips = listOf(
                MainClip(
                    uriString = "content://video/1",
                    displayName = "Clip.mp4",
                    kind = MediaKind.VIDEO,
                    sourceDurationMs = 5000L,
                    enhance = enhance
                )
            )
        )
        val json = ProjectSerializer.toJsonString(state)
        val restored = ProjectSerializer.fromJsonString(json)
        val restoredEnh = restored.mainClips.first().enhance!!
        assertEquals(ColorGradePreset.CINEMA, restoredEnh.preset)
        assertEquals(0.12f, restoredEnh.brightness, 1e-4f)
        assertEquals(0.60f, restoredEnh.sharpness, 1e-4f)
        assertEquals(SuperResModelVariant.REALESRGAN_X4_V3, restoredEnh.upscaleVariant)
        assertEquals("/tmp/sr_frames", restoredEnh.frameDir)
        assertEquals(24, restoredEnh.frameCount)
    }
}
