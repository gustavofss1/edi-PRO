package com.edipro.videoeditor

import com.edipro.videoeditor.ai.RifeTensorCodec
import com.edipro.videoeditor.model.SpeedAutomation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpeedAndRifeTest {

    @Test
    fun constantSpeedScalesOutputDurationAndMapsBackAccurately() {
        val halfSpeed = SpeedAutomation(baseSpeed = 0.5f)
        assertTrue(halfSpeed.hasSlowMotion())
        assertEquals(8000L, halfSpeed.computeOutputDurationMs(4000L))
        assertEquals(2000L, halfSpeed.mapOutputToSourceMs(4000L, 4000L))
        assertEquals(4000L, halfSpeed.mapSourceToOutputMs(2000L, 4000L))

        val doubleSpeed = SpeedAutomation(baseSpeed = 2.0f)
        assertFalse(doubleSpeed.hasSlowMotion())
        assertEquals(2000L, doubleSpeed.computeOutputDurationMs(4000L))
        assertEquals(2000L, doubleSpeed.mapOutputToSourceMs(1000L, 4000L))
    }

    @Test
    fun keyframeSpeedRampInterpolatesAndInvertsTimeWarpCleanly() {
        val ramp = SpeedAutomation()
            .upsertKeyframe(0L, 1.0f)
            .upsertKeyframe(2000L, 0.25f)
            .upsertKeyframe(4000L, 2.0f)

        assertTrue(ramp.hasSlowMotion())
        assertEquals(1.0f, ramp.evaluateSpeedAtSource(0L), 1e-4f)
        assertEquals(0.625f, ramp.evaluateSpeedAtSource(1000L), 1e-4f)
        assertEquals(0.25f, ramp.evaluateSpeedAtSource(2000L), 1e-4f)
        assertEquals(1.125f, ramp.evaluateSpeedAtSource(3000L), 1e-4f)
        assertEquals(2.0f, ramp.evaluateSpeedAtSource(4000L), 1e-4f)

        val totalOut = ramp.computeOutputDurationMs(4000L)
        // Slow-mo middle stretches duration well beyond 4000ms
        assertTrue("Expected total output duration > 5000ms, got $totalOut", totalOut > 5000L)

        // Verify roundtrip mapSourceToOutput -> mapOutputToSource
        val outAtMid = ramp.mapSourceToOutputMs(2000L, 4000L)
        val backSrc = ramp.mapOutputToSourceMs(outAtMid, 4000L)
        assertTrue("Expected roundtrip error < 45ms, got ${abs(backSrc - 2000L)}ms", abs(backSrc - 2000L) < 45L)
    }

    @Test
    fun rifeTensorCodecPadsAlign32And64AndRoundtripsPixelsExact() {
        assertEquals(32, RifeTensorCodec.paddedDimension(30, 32))
        assertEquals(64, RifeTensorCodec.paddedDimension(64, 32))
        assertEquals(128, RifeTensorCodec.paddedDimension(100, 64))

        val origW = 5
        val origH = 4
        val padW = RifeTensorCodec.paddedDimension(origW, 32)
        val padH = RifeTensorCodec.paddedDimension(origH, 32)

        val pixels = IntArray(origW * origH) { idx ->
            val r = (idx * 12) and 0xFF
            val g = (255 - idx * 10) and 0xFF
            val b = (idx * 7 + 40) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val nchw = RifeTensorCodec.pixelsToRgb01Nchw(pixels, origW, origH, padW, padH)
        assertEquals(3 * padW * padH, nchw.size)
        val restored = RifeTensorCodec.rgb01NchwToPixels(nchw, origW, origH, padW, padH)
        assertEquals(pixels.size, restored.size)
        for (i in pixels.indices) {
            assertEquals("Pixel mismatch at $i", pixels[i], restored[i])
        }
    }

    @Test
    fun rifeFpsBoost120FpsAndCutout30FpsResolveExactFrames() {
        val rife120 = com.edipro.videoeditor.model.RifeInterpolationData(
            modelVariant = com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE,
            frameDir = "/tmp/rife120",
            outputFps = 120,
            frameCount = 240, // 2 seconds at 120fps
            outputDurationMs = 2000L
        )
        assertEquals("/tmp/rife120/rife_00000.jpg", rife120.resolveFramePath(0L))
        assertEquals("/tmp/rife120/rife_00120.jpg", rife120.resolveFramePath(1000L))
        assertEquals("/tmp/rife120/rife_00239.jpg", rife120.resolveFramePath(2000L))

        val cutout30 = com.edipro.videoeditor.model.BackgroundCutoutData(
            modelVariant = com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4,
            isVideoSequence = true,
            frameDir = "/tmp/cut30",
            frameFps = 30,
            frameCount = 90, // 3 seconds at 30fps
            bgMode = com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT
        )
        assertEquals("/tmp/cut30/cutout_00000.webp", cutout30.resolveCutoutFramePath(0L))
        assertEquals("/tmp/cut30/cutout_00030.webp", cutout30.resolveCutoutFramePath(1000L))
        assertEquals("/tmp/cut30/cutout_00089.webp", cutout30.resolveCutoutFramePath(3000L))
    }

    @Test
    fun rifeSceneCutAndColorConsistencyGuardRejectBlackAndColorSwappedFrames() {
        val warmScene = IntArray(64 * 64) { (0xFF shl 24) or (220 shl 16) or (110 shl 8) or 40 }
        val warmNext = IntArray(64 * 64) { (0xFF shl 24) or (215 shl 16) or (115 shl 8) or 45 }
        val coolScene = IntArray(64 * 64) { (0xFF shl 24) or (20 shl 16) or (80 shl 8) or 230 }
        val blackCollapse = IntArray(64 * 64) { (0xFF shl 24) }
        val colorInverted = IntArray(64 * 64) { (0xFF shl 24) or (40 shl 16) or (110 shl 8) or 220 }

        // Similar frames -> low MAD; scene cut -> high MAD
        assertTrue(RifeTensorCodec.meanAbsDiff(warmScene, warmNext) < 0.05f)
        assertTrue(RifeTensorCodec.meanAbsDiff(warmScene, coolScene) > 0.35f)

        // Valid midpoint passes color consistency; black collapse and R/B color swap are rejected!
        val validMid = RifeTensorCodec.blendPixels(warmScene, warmNext, 0.5f)
        assertTrue(RifeTensorCodec.isColorConsistent(validMid, warmScene, warmNext))
        assertFalse(RifeTensorCodec.isColorConsistent(blackCollapse, warmScene, warmNext))
        assertFalse(RifeTensorCodec.isColorConsistent(colorInverted, warmScene, warmNext))
    }
}
