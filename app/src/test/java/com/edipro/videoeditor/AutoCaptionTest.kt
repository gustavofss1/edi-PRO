package com.edipro.videoeditor

import com.edipro.videoeditor.ai.WhisperAudioMath
import com.edipro.videoeditor.ai.WhisperBpeTokenizer
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.CaptionLanguage
import com.edipro.videoeditor.model.CaptionSegment
import com.edipro.videoeditor.model.CaptionStylePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AutoCaptionTest {

    @Test
    fun mixedRadix400PointFftMatchesNaiveReferenceDft() {
        val frame = FloatArray(WhisperAudioMath.N_FFT) { n ->
            (0.6 * sin(2.0 * PI * 7.0 * n / 400.0) +
                0.35 * cos(2.0 * PI * 31.0 * n / 400.0) -
                0.2 * sin(2.0 * PI * 113.0 * n / 400.0)).toFloat()
        }

        val fastPower = FloatArray(WhisperAudioMath.N_FREQ_BINS)
        WhisperAudioMath.computePowerSpectrum400(frame, fastPower)

        for (k in 0 until WhisperAudioMath.N_FREQ_BINS) {
            var re = 0.0
            var im = 0.0
            for (n in 0 until WhisperAudioMath.N_FFT) {
                val angle = -2.0 * PI * k * n / WhisperAudioMath.N_FFT.toDouble()
                re += frame[n] * cos(angle)
                im += frame[n] * sin(angle)
            }
            val refPower = (re * re + im * im).toFloat()
            assertEquals("Mismatch at FFT bin $k", refPower, fastPower[k], 1e-2f)
        }
    }

    @Test
    fun slaneyMelFilterbankAndLogMelSpectrogramHaveExactWhisperDimensions() {
        val bank = WhisperAudioMath.buildSlaneyMelFilterbank()
        assertEquals(WhisperAudioMath.N_MELS, bank.size)

        var prevPeakBin = -1
        for (m in bank.indices) {
            assertEquals(WhisperAudioMath.N_FREQ_BINS, bank[m].size)
            var sum = 0f
            var peakBin = 0
            var peakVal = -1f
            for (k in bank[m].indices) {
                assertTrue("Negative weight at ($m,$k)", bank[m][k] >= 0f)
                sum += bank[m][k]
                if (bank[m][k] > peakVal) {
                    peakVal = bank[m][k]
                    peakBin = k
                }
            }
            assertTrue("Mel band $m should have positive energy", sum > 0f)
            assertTrue("Mel peak bins should be non-decreasing", peakBin >= prevPeakBin)
            prevPeakBin = peakBin
        }

        // 2-second 440 Hz tone at 16 kHz
        val audio = FloatArray(WhisperAudioMath.SAMPLE_RATE * 2) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / WhisperAudioMath.SAMPLE_RATE)).toFloat()
        }
        val mel = WhisperAudioMath.computeLogMelSpectrogram(audio)
        assertEquals(WhisperAudioMath.N_MELS * WhisperAudioMath.N_FRAMES, mel.size)
        for (v in mel) {
            assertFalse("Log-mel contains NaN", v.isNaN())
            assertFalse("Log-mel contains Infinite", v.isInfinite())
        }
        // Frame 50 (0.5s, inside the 440 Hz tone) should have significantly higher energy in lower mel bands than high bands
        val lowBandEnergy = (8..18).map { m -> mel[m * WhisperAudioMath.N_FRAMES + 50] }.average()
        val highBandEnergy = (65..78).map { m -> mel[m * WhisperAudioMath.N_FRAMES + 50] }.average()
        assertTrue("440 Hz tone should peak in low mel bands ($lowBandEnergy vs $highBandEnergy)", lowBandEnergy > highBandEnergy + 0.5)
    }

    @Test
    fun resamplerConverts48kTo16kPreservingDurationAndRms() {
        val sr = 48_000
        val src = FloatArray(sr) { i ->
            (0.5 * sin(2.0 * PI * 300.0 * i / sr)).toFloat()
        }
        val resampled = WhisperAudioMath.resampleTo16kMono(src, sr)
        assertEquals(16_000, resampled.size)
        val srcRms = WhisperAudioMath.computeRms(src)
        val dstRms = WhisperAudioMath.computeRms(resampled)
        assertEquals(srcRms, dstRms, 0.02f)

        val silenceRms = WhisperAudioMath.computeRms(FloatArray(1600))
        assertEquals(0f, silenceRms, 1e-6f)
    }

    @Test
    fun gpt2ByteLevelBpeTokenizerDecodesPortugueseUtf8Accents() {
        // UTF-8 bytes encoded in GPT-2 byte-level BPE representation:
        // ' ' (0x20) -> 'Ġ' (U+0120)
        // "Não" -> N + 0xC3 ('Ã') + 0xA3 ('£') + o
        // "música" -> m + 0xC3 ('Ã') + 0xBA ('º') + sica
        // "ação" -> a + 0xC3 ('Ã') + 0xA7 ('§') + 0xC3 ('Ã') + 0xA3 ('£') + o
        // "você" -> voc + 0xC3 ('Ã') + 0xAA ('ª')
        val tokenizer = WhisperBpeTokenizer(
            mapOf(
                10 to "NÃ£o,",
                11 to "ĠmÃºsica",
                12 to "Ġe",
                13 to "ĠaÃ§Ã£o",
                14 to "Ġpara",
                15 to "ĠvocÃª!"
            )
        )
        val decoded = tokenizer.decode(listOf(10, 11, 12, 13, 14, 15, WhisperAudioMath.TOKEN_EOT))
        assertEquals("Não, música e ação para você!", decoded)
    }

    @Test
    fun whisperTimestampGrammarEnforcesValidOpeningTextAndMonotonicTimestamps() {
        // 1. Initial token must be a timestamp (or EOT), never regular text or <|notimestamps|>
        val logits1 = FloatArray(WhisperAudioMath.VOCAB_SIZE) { -10f }
        logits1[42] = 50f // regular text token should be masked out
        logits1[WhisperAudioMath.TOKEN_NO_TIMESTAMPS] = 60f // control token should be masked out
        logits1[WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 10] = 5f // <|0.20|>
        val firstTok = WhisperAudioMath.pickNextWhisperToken(logits1, emptyList(), chunkDurationMs = 5_000L)
        assertEquals(WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 10, firstTok)

        // 2. Immediately after opening timestamp, next token must be text or EOT (not another timestamp)
        val logits2 = FloatArray(WhisperAudioMath.VOCAB_SIZE) { -10f }
        logits2[WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 50] = 40f // timestamp should be suppressed right after opening ts
        logits2[123] = 8f // text token
        val secondTok = WhisperAudioMath.pickNextWhisperToken(logits2, listOf(firstTok), chunkDurationMs = 5_000L)
        assertEquals(123, secondTok)

        // 3. Closing timestamp must advance monotonically and stay within chunkDurationMs
        val logits3 = FloatArray(WhisperAudioMath.VOCAB_SIZE) { -10f }
        logits3[WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 5] = 90f // backwards (< 0.20s) -> must be rejected
        logits3[WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 400] = 95f // 8.00s > 5.00s chunk -> must be rejected
        logits3[WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 100] = 12f // 2.00s -> valid
        val thirdTok = WhisperAudioMath.pickNextWhisperToken(logits3, listOf(firstTok, secondTok), chunkDurationMs = 5_000L)
        assertEquals(WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 100, thirdTok)
    }

    @Test
    fun parseTimestampedSegmentsFiltersHallucinationsAndSplitsViralWordBlocks() {
        val tokenizer = WhisperBpeTokenizer(
            mapOf(
                1 to "OlÃ¡",
                2 to "Ġgalera",
                3 to "Ġsejam",
                4 to "Ġbem",
                5 to "Ġvindos",
                6 to "Ġao",
                7 to "Ġcanal",
                8 to "Legendas",
                9 to "Ġpela",
                10 to "Ġcomunidade",
                11 to "ĠAmara.org"
            )
        )

        val tokens = listOf(
            WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 25,  // 0.50s
            1, 2, 3, 4, 5, 6, 7,
            WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 225, // 4.50s
            WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 250, // 5.00s
            8, 9, 10, 11,                                 // hallucination artifact -> filtered
            WhisperAudioMath.TOKEN_TIMESTAMP_BEGIN + 350, // 7.00s
            WhisperAudioMath.TOKEN_EOT
        )

        val parsed = WhisperAudioMath.parseTimestampedSegments(
            generatedTokens = tokens,
            tokenizer = tokenizer,
            chunkOffsetMs = 30_000L,
            chunkDurationMs = 10_000L
        )
        assertEquals(1, parsed.size)
        assertEquals(30_500L, parsed[0].startMs)
        assertEquals(34_500L, parsed[0].endMs)
        assertEquals("Olá galera sejam bem vindos ao canal", parsed[0].text)

        val viral3 = WhisperAudioMath.splitSegmentsByWordLimit(parsed, maxWords = 3)
        assertEquals(3, viral3.size)
        assertEquals("Olá galera sejam", viral3[0].text)
        assertEquals("bem vindos ao", viral3[1].text)
        assertEquals("canal", viral3[2].text)
        // Strictly contiguous, non-overlapping timestamps covering the full segment
        assertEquals(30_500L, viral3.first().startMs)
        assertEquals(34_500L, viral3.last().endMs)
        for (i in 0 until viral3.lastIndex) {
            assertTrue("Block $i duration must be >= 300ms", viral3[i].endMs - viral3[i].startMs >= 300L)
            assertEquals("Blocks must meet cleanly without overlap", viral3[i].endMs, viral3[i + 1].startMs)
        }
    }

    @Test
    fun allCaptionStylePresetsReferenceValidBundledFontsAndLanguageTokens() {
        val validFontIds = FontCatalog.allFonts.map { it.id }.toSet()
        for (preset in CaptionStylePreset.entries) {
            assertTrue(
                "Preset ${preset.name} references unknown fontId '${preset.fontId}'",
                preset.fontId in validFontIds
            )
            val upper = preset.toTextStyle("ação rápida", forceUppercase = true)
            assertEquals("AÇÃO RÁPIDA", upper.text)
            assertEquals(preset.fontId, upper.fontId)
            val normal = preset.toTextStyle("Ação rápida", forceUppercase = false)
            assertEquals("Ação rápida", normal.text)
        }
        assertEquals(50267, CaptionLanguage.PORTUGUESE.tokenId)
        assertEquals(null, CaptionLanguage.AUTO.tokenId)
    }
}
