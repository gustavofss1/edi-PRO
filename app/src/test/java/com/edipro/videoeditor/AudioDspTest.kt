package com.edipro.videoeditor

import com.edipro.videoeditor.ai.AudioDsp
import com.edipro.videoeditor.fonts.FontCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioDspTest {

    @Test
    fun mixedRadixFft1920RoundtripIsAccurate() {
        val n = AudioDsp.WIN_LEN // 1920
        val original = FloatArray(n) { i ->
            (0.6 * sin(2.0 * PI * 440.0 * i / 48000.0) + 0.3 * sin(2.0 * PI * 1850.0 * i / 48000.0)).toFloat()
        }
        val re = original.copyOf()
        val im = FloatArray(n)

        AudioDsp.fft1920(re, im, inverse = false)
        AudioDsp.fft1920(re, im, inverse = true)

        var maxErr = 0f
        for (i in 0 until n) {
            maxErr = maxOf(maxErr, abs(re[i] - original[i]))
            assertTrue("Imaginary residual too large at $i", abs(im[i]) < 1e-3f)
        }
        assertTrue("FFT 1920 roundtrip max error $maxErr exceeded 1e-3", maxErr < 1e-3f)
    }

    @Test
    fun stftAndIstftIdentityMaskReconstructsSignal() {
        val len = AudioDsp.CHUNK_SAMPLES
        val signal = FloatArray(len) { i ->
            (0.4 * sin(2.0 * PI * 300.0 * i / AudioDsp.SAMPLE_RATE)).toFloat()
        }
        val (stftRe, stftIm) = AudioDsp.stft1920(signal, AudioDsp.CHUNK_FRAMES)
        val unitMask = FloatArray(AudioDsp.CHUNK_FRAMES * AudioDsp.NUM_BINS_1920) { 1.0f }
        val reconstructed = AudioDsp.applyMaskAndIstft1920(
            stftRe = stftRe,
            stftIm = stftIm,
            mask = unitMask,
            numFrames = AudioDsp.CHUNK_FRAMES,
            outputLength = len
        )

        // Verify interior region (away from edge window ramp) reconstructs tightly
        var maxInteriorErr = 0f
        for (i in 4000 until len - 4000) {
            maxInteriorErr = maxOf(maxInteriorErr, abs(reconstructed[i] - signal[i]))
        }
        assertTrue("STFT/ISTFT reconstruction error $maxInteriorErr too large", maxInteriorErr < 5e-3f)
    }

    @Test
    fun kaldiFbankWithDeltasProducesExactMossFormer2ShapeAndFiniteValues() {
        val signal = FloatArray(AudioDsp.CHUNK_SAMPLES) { i ->
            (0.25 * sin(2.0 * PI * 520.0 * i / AudioDsp.SAMPLE_RATE)).toFloat()
        }
        val features = AudioDsp.extractKaldiFbankWithDeltas(signal, AudioDsp.CHUNK_FRAMES)
        assertEquals(AudioDsp.CHUNK_FRAMES * AudioDsp.FEATURE_DIM, features.size)
        assertEquals(496 * 180, features.size)
        assertTrue(features.all { it.isFinite() })
    }

    @Test
    fun fontCatalogContainsAtLeast80UniqueFreeFonts() {
        assertTrue(
            "Expected >= 80 fonts, found ${FontCatalog.allFonts.size}",
            FontCatalog.allFonts.size >= 80
        )
        val uniqueIds = FontCatalog.allFonts.map { it.id }.toSet()
        assertEquals(FontCatalog.allFonts.size, uniqueIds.size)
    }
}
