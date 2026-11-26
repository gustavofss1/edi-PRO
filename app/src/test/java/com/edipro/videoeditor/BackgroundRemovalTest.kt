package com.edipro.videoeditor

import com.edipro.videoeditor.ai.AlphaMatteProcessor
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BgRemovalModelVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRemovalTest {

    @Test
    fun pixelsToNormalizedNchwMatchesRmbgAndBiRefNetContracts() {
        val pixels = intArrayOf(
            0xFFFF0000.toInt(), // Red (255, 0, 0)
            0xFF00FF00.toInt(), // Green (0, 255, 0)
            0xFF0000FF.toInt(), // Blue (0, 0, 255)
            0xFF808080.toInt()  // Mid Gray (~128)
        )

        // BRIA RMBG-1.4: (rgb/255 - 0.5)
        val rmbg = AlphaMatteProcessor.pixelsToNormalizedNchw(pixels, 2, 2, useImageNetNorm = false)
        assertEquals(12, rmbg.size)
        assertEquals(0.5f, rmbg[0], 1e-3f)     // Red pixel R channel
        assertEquals(-0.5f, rmbg[4], 1e-3f)    // Red pixel G channel
        assertEquals(0.5f, rmbg[5], 1e-3f)     // Green pixel G channel
        assertEquals(0.5f, rmbg[10], 1e-3f)    // Blue pixel B channel

        // BiRefNet-Lite: ImageNet mean/std
        val bi = AlphaMatteProcessor.pixelsToNormalizedNchw(pixels, 2, 2, useImageNetNorm = true)
        assertEquals((1.0f - 0.485f) / 0.229f, bi[0], 1e-3f)
        assertEquals((0.0f - 0.456f) / 0.224f, bi[4], 1e-3f)
        assertEquals((1.0f - 0.406f) / 0.225f, bi[10], 1e-3f)
    }

    @Test
    fun rawMaskToAlphaMatteHandlesBothSigmoidAndMinMaxCleanly() {
        val logits = floatArrayOf(-8f, -3f, 0f, 3f, 8f)
        val sigMatte = AlphaMatteProcessor.rawMaskToAlphaMatte(logits, applySigmoid = true, edgeSoftness = 0.25f)
        assertTrue(sigMatte[0] < 0.02f)
        assertTrue(sigMatte[4] > 0.98f)
        assertTrue(sigMatte[2] in 0.35f..0.65f)

        val raw = floatArrayOf(0.05f, 0.2f, 0.5f, 0.85f, 0.98f)
        val mmMatte = AlphaMatteProcessor.rawMaskToAlphaMatte(raw, applySigmoid = false, edgeSoftness = 0.25f)
        assertEquals(0.0f, mmMatte[0], 1e-3f)
        assertEquals(1.0f, mmMatte[4], 1e-3f)
    }

    @Test
    fun bilinearAlphaMatteAndBoxBlurPreserveRgbAndApplyAlpha() {
        val orig = IntArray(16) { 0xFF336699.toInt() }
        val mask = floatArrayOf(0f, 1f, 0f, 1f) // 2x2 mask: left transparent, right opaque

        val out = AlphaMatteProcessor.applyAlphaMatteBilinear(orig, 4, 4, mask, 2, 2)
        // Leftmost column alpha = 0, rightmost column alpha = 255, RGB preserved
        assertEquals(0, (out[0] ushr 24) and 0xFF)
        assertEquals(255, (out[3] ushr 24) and 0xFF)
        assertEquals(0x336699, out[3] and 0x00FFFFFF)

        val blurred = AlphaMatteProcessor.fastBoxBlur(orig, 4, 4, radius = 1)
        assertEquals(16, blurred.size)
        assertEquals(0xFF336699.toInt(), blurred[5])
    }

    @Test
    fun videoCutoutFramePathMapsTimeToCorrectFrameIndex() {
        val data = BackgroundCutoutData(
            modelVariant = BgRemovalModelVariant.BIREFNET_LITE,
            isVideoSequence = true,
            frameDir = "/cache/seq1",
            frameFps = 12,
            frameCount = 24
        )
        assertEquals("/cache/seq1/cutout_00000.webp", data.resolveCutoutFramePath(0L))
        assertEquals("/cache/seq1/cutout_00012.webp", data.resolveCutoutFramePath(1000L))
        assertEquals("/cache/seq1/cutout_00023.webp", data.resolveCutoutFramePath(5000L))
    }
}
