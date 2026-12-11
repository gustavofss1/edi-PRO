package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.ColorPipelineMath
import com.edipro.videoeditor.ai.CubeLut
import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ColorManagementTest {

    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    private fun r(p: Int) = (p shr 16) and 0xFF
    private fun g(p: Int) = (p shr 8) and 0xFF
    private fun b(p: Int) = p and 0xFF

    @Test
    fun appleLogRoundTripsAndPlacesMiddleGrey() {
        // Apple Log white paper: 18% grey encodes to ~0.488.
        val code = ColorPipelineMath.linearToAppleLog(0.18)
        assertTrue(abs(code - 0.488) < 0.005, "grey code was $code")
        for (lin in listOf(0.0, 0.005, 0.02, 0.18, 0.9, 4.0)) {
            val back = ColorPipelineMath.appleLogToLinear(ColorPipelineMath.linearToAppleLog(lin))
            assertTrue(abs(back - lin) < 1e-6 * (1 + lin), "round trip $lin -> $back")
        }
    }

    @Test
    fun sLog3MiddleGreyIsPoint18() {
        val grey = ColorPipelineMath.sLog3ToLinear(420.0 / 1023.0)
        assertTrue(abs(grey - 0.18) < 1e-6)
    }

    @Test
    fun hlgDecodeIsMonotonic() {
        var prev = -1.0
        for (i in 0..100) {
            val v = ColorPipelineMath.hlgToLinear(i / 100.0)
            assertTrue(v >= prev)
            prev = v
        }
    }

    @Test
    fun appleLogGreyConvertsToNormalMidtoneAndAddsContrast() {
        val greyCode = (ColorPipelineMath.linearToAppleLog(0.18) * 255).toInt()
        val darkCode = (ColorPipelineMath.linearToAppleLog(0.02) * 255).toInt()
        val cfg = ColorManagementConfig(inputProfile = LogProfile.APPLE_LOG)
        val out = ColorPipelineMath.applyPixels(intArrayOf(gray(greyCode), gray(darkCode)), cfg, null)
        val outGrey = r(out[0])
        assertTrue(outGrey in 95..140, "Apple Log grey should land near a Rec.709 midtone, was $outGrey")
        // Neutral stays neutral through the gamut matrix.
        assertTrue(abs(r(out[0]) - g(out[0])) <= 2 && abs(g(out[0]) - b(out[0])) <= 2)
        // LOG is flat: after conversion the spread between grey and shadow must grow.
        assertTrue(outGrey - r(out[1]) > greyCode - darkCode)
    }

    @Test
    fun exposureBrightensConvertedImage() {
        val px = intArrayOf(gray(120))
        val base = ColorPipelineMath.applyPixels(px, ColorManagementConfig(inputProfile = LogProfile.APPLE_LOG), null)
        val up = ColorPipelineMath.applyPixels(px, ColorManagementConfig(inputProfile = LogProfile.APPLE_LOG, exposureStops = 1f), null)
        assertTrue(r(up[0]) > r(base[0]))
    }

    @Test
    fun rec709WithoutLutIsUntouched() {
        val px = intArrayOf(gray(10), 0x80FF3366.toInt())
        val cfg = ColorManagementConfig()
        assertFalse(cfg.isActive())
        val out = ColorPipelineMath.applyPixels(px, cfg, null)
        assertTrue(out.contentEquals(px))
    }

    @Test
    fun cubeParserReadsHeaderAndIdentityLutIsNeutral() {
        val text = buildString {
            appendLine("# comment")
            appendLine("TITLE \"Teste Identidade\"")
            appendLine("LUT_3D_SIZE 2")
            appendLine("DOMAIN_MIN 0.0 0.0 0.0")
            appendLine("DOMAIN_MAX 1.0 1.0 1.0")
            for (bb in 0..1) for (gg in 0..1) for (rr in 0..1) appendLine("$rr.0 $gg.0 $bb.0")
        }
        val lut = CubeLut.parse(text)
        assertEquals("Teste Identidade", lut.title)
        assertEquals(2, lut.size)
        val cfg = ColorManagementConfig(lutPath = "/x.cube")
        val px = intArrayOf(0xFF123456.toInt(), 0xFFFFFFFF.toInt(), 0x40000000)
        val out = ColorPipelineMath.applyPixels(px, cfg, lut)
        for (i in px.indices) {
            assertTrue(abs(r(out[i]) - r(px[i])) <= 1 && abs(g(out[i]) - g(px[i])) <= 1 && abs(b(out[i]) - b(px[i])) <= 1)
            assertEquals(px[i] ushr 24, out[i] ushr 24, "alpha preserved")
        }
    }

    @Test
    fun invertLutAtHalfIntensityGivesMidGrey() {
        val text = buildString {
            appendLine("LUT_3D_SIZE 2")
            for (bb in 0..1) for (gg in 0..1) for (rr in 0..1) appendLine("${1 - rr} ${1 - gg} ${1 - bb}")
        }
        val lut = CubeLut.parse(text)
        val full = ColorPipelineMath.applyPixels(intArrayOf(gray(0)), ColorManagementConfig(lutPath = "a"), lut)
        assertEquals(255, r(full[0]))
        val half = ColorPipelineMath.applyPixels(intArrayOf(gray(0)), ColorManagementConfig(lutPath = "a", lutIntensity = 0.5f), lut)
        assertTrue(abs(r(half[0]) - 128) <= 1)
    }

    @Test
    fun oneDimensionalLutIsSupported() {
        val lut = CubeLut.parse("LUT_1D_SIZE 3\n0 0 0\n0.25 0.25 0.25\n1 1 1\n")
        val out = ColorPipelineMath.applyPixels(intArrayOf(gray(128)), ColorManagementConfig(lutPath = "a"), lut)
        assertTrue(r(out[0]) in 62..66, "was ${r(out[0])}")
    }

    @Test
    fun brokenCubeFilesAreRejected() {
        assertFailsWith<IllegalArgumentException> { CubeLut.parse("hello world") }
        assertFailsWith<IllegalArgumentException> { CubeLut.parse("LUT_3D_SIZE 2\n0 0 0\n1 1 1\n") }
    }

    @Test
    fun colorManagementSurvivesSaveAndLoad() {
        val cm = ColorManagementConfig(
            inputProfile = LogProfile.APPLE_LOG,
            autoDetected = true,
            builtInConversion = false,
            exposureStops = 0.7f,
            lutPath = "/home/u/.local/share/EdiPRO/luts/AppleLogToRec709.cube",
            lutName = "AppleLogToRec709",
            lutIntensity = 0.8f
        )
        val state = ProjectState(
            mainClips = listOf(
                MainClip(uriString = "/v/a.mov", displayName = "a", kind = MediaKind.VIDEO, sourceDurationMs = 5000L, colorManagement = cm),
                MainClip(uriString = "/v/b.mp4", displayName = "b", kind = MediaKind.VIDEO, sourceDurationMs = 5000L)
            )
        )
        val restored = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(state))
        val got = restored.mainClips[0].colorManagement
        assertEquals(cm.inputProfile, got.inputProfile)
        assertEquals(cm.autoDetected, got.autoDetected)
        assertEquals(cm.builtInConversion, got.builtInConversion)
        assertEquals(cm.lutPath, got.lutPath)
        assertEquals(cm.lutName, got.lutName)
        assertTrue(abs(cm.exposureStops - got.exposureStops) < 1e-4)
        assertTrue(abs(cm.lutIntensity - got.lutIntensity) < 1e-4)
        assertEquals(ColorManagementConfig(), restored.mainClips[1].colorManagement)
    }
}
