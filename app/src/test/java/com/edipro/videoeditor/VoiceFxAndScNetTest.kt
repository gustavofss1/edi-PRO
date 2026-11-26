package com.edipro.videoeditor

import com.edipro.videoeditor.ai.ScNetStemSeparator
import com.edipro.videoeditor.ai.VoiceEffectsProcessor
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.VolumeAutomation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceFxAndScNetTest {

    private fun countZeroCrossings(samples: FloatArray): Int {
        var count = 0
        for (i in 1 until samples.size) {
            if ((samples[i - 1] <= 0f && samples[i] > 0f) || (samples[i - 1] >= 0f && samples[i] < 0f)) {
                count++
            }
        }
        return count
    }

    @Test
    fun allVoiceEffectsPreserveDurationAndShiftCharacteristics() {
        val sr = 48_000
        val len = sr // 1.0 second
        val tone = FloatArray(len) { i ->
            (0.45 * sin(2.0 * PI * 220.0 * i / sr)).toFloat()
        }
        val baseZc = countZeroCrossings(tone)

        val chipmunk = VoiceEffectsProcessor.processSamples(tone, sr, VoiceEffectType.CHIPMUNK, 0.9f)
        val giant = VoiceEffectsProcessor.processSamples(tone, sr, VoiceEffectType.GIANT, 0.9f)
        val robot = VoiceEffectsProcessor.processSamples(tone, sr, VoiceEffectType.ROBOT, 0.9f)
        val echo = VoiceEffectsProcessor.processSamples(tone, sr, VoiceEffectType.ECHO, 0.9f)

        assertEquals(len, chipmunk.size)
        assertEquals(len, giant.size)
        assertEquals(len, robot.size)
        assertEquals(len, echo.size)

        assertTrue(chipmunk.all { it.isFinite() && abs(it) <= 1.01f })
        assertTrue(giant.all { it.isFinite() && abs(it) <= 1.01f })
        assertTrue(robot.all { it.isFinite() && abs(it) <= 1.01f })
        assertTrue(echo.all { it.isFinite() && abs(it) <= 1.01f })

        // Esquilo raises pitch (more zero crossings); Gigante lowers pitch (fewer zero crossings)
        assertTrue("Esquilo should raise pitch", countZeroCrossings(chipmunk) > baseZc * 1.25)
        assertTrue("Gigante should lower pitch", countZeroCrossings(giant) < baseZc * 0.85)
    }

    @Test
    fun echoCreatesDelayedEnergyAfterImpulse() {
        val sr = 48_000
        val input = FloatArray(sr) // 1s silence except short pulse at start
        for (i in 0 until 800) {
            input[i] = (0.7 * sin(2.0 * PI * 600.0 * i / sr)).toFloat()
        }
        val echoed = VoiceEffectsProcessor.processSamples(input, sr, VoiceEffectType.ECHO, 0.9f)

        // Around 220ms (~10560 samples) there must be clear echo energy where input was silent
        var echoEnergy = 0f
        for (i in 10_400 until 11_500) {
            echoEnergy += abs(echoed[i])
        }
        assertTrue("Expected audible echo tail at 220ms, energy=$echoEnergy", echoEnergy > 5f)
    }

    @Test
    fun scNetStft4096AndIstftRoundtripReconstructsStereoSegment() {
        val segLen = ScNetStemSeparator.SEGMENT_SAMPLES
        val left = FloatArray(segLen) { i ->
            (0.4 * sin(2.0 * PI * 330.0 * i / ScNetStemSeparator.SAMPLE_RATE)).toFloat()
        }
        val right = FloatArray(segLen) { i ->
            (0.35 * sin(2.0 * PI * 550.0 * i / ScNetStemSeparator.SAMPLE_RATE)).toFloat()
        }

        val spec = ScNetStemSeparator.computeStereoStft4096(left, right)
        val chStride = ScNetStemSeparator.FREQ_BINS * ScNetStemSeparator.FRAMES
        assertEquals(4 * chStride, spec.size)

        val recL = ScNetStemSeparator.computeChannelIstft4096(spec, 0, chStride, segLen)
        val recR = ScNetStemSeparator.computeChannelIstft4096(spec, 2 * chStride, 3 * chStride, segLen)

        var maxErrL = 0f
        var maxErrR = 0f
        for (i in 4096 until segLen - 4096) {
            maxErrL = maxOf(maxErrL, abs(recL[i] - left[i]))
            maxErrR = maxOf(maxErrR, abs(recR[i] - right[i]))
        }
        assertTrue("SCNet Left STFT/iSTFT max error $maxErrL too high", maxErrL < 2e-3f)
        assertTrue("SCNet Right STFT/iSTFT max error $maxErrR too high", maxErrR < 2e-3f)
    }

    @Test
    fun stemKeyframesMuteSoloAndSliceWorkIndependentlyPerStem() {
        val data = StemSeparationData(
            modelVariant = ScNetModelVariant.SCNET_LARGE,
            keepOriginalAudio = false,
            vocals = SeparatedStem(
                StemKind.VOCALS,
                "v.wav",
                VolumeAutomation().upsertKeyframe(0L, 1.0f).upsertKeyframe(2000L, 0.2f)
            ),
            drums = SeparatedStem(
                StemKind.DRUMS,
                "d.wav",
                VolumeAutomation().upsertKeyframe(0L, 0.0f).upsertKeyframe(2000L, 1.6f)
            ),
            bass = SeparatedStem(StemKind.BASS, "b.wav", VolumeAutomation(baseGain = 1.2f)),
            other = SeparatedStem(StemKind.OTHER, "o.wav", VolumeAutomation(baseGain = 0.7f))
        )

        assertEquals(0.6f, data.effectiveStemGain(StemKind.VOCALS, 1000L), 1e-4f)
        assertEquals(0.8f, data.effectiveStemGain(StemKind.DRUMS, 1000L), 1e-4f)

        val soloed = data.updateStem(StemKind.VOCALS) { it.copy(isSolo = true) }
        assertEquals(0.6f, soloed.effectiveStemGain(StemKind.VOCALS, 1000L), 1e-4f)
        assertEquals(0.0f, soloed.effectiveStemGain(StemKind.DRUMS, 1000L), 1e-4f)

        val secondHalf = data.sliceForClip(1000L, 1000L)
        assertEquals(0.6f, secondHalf.vocals.volumeAutomation.evaluateGain(0L), 1e-4f)
        assertEquals(0.2f, secondHalf.vocals.volumeAutomation.evaluateGain(1000L), 1e-4f)
        assertEquals(0.8f, secondHalf.drums.volumeAutomation.evaluateGain(0L), 1e-4f)
        assertEquals(1.6f, secondHalf.drums.volumeAutomation.evaluateGain(1000L), 1e-4f)
    }

    @Test
    fun scNetMobile275sInterleavedFloatBufferRoundtripReconstructsStereo() {
        val variant = ScNetModelVariant.SCNET_MOBILE_2_75S
        val segLen = variant.chunkSamples
        val frames = variant.stftFrames
        val paddedLen = variant.paddedSegmentSamples
        val chStride = ScNetStemSeparator.FREQ_BINS * frames

        val left = FloatArray(segLen) { i ->
            (0.45 * sin(2.0 * PI * 261.63 * i / ScNetStemSeparator.SAMPLE_RATE)).toFloat()
        }
        val right = FloatArray(segLen) { i ->
            (0.35 * sin(2.0 * PI * 440.0 * i / ScNetStemSeparator.SAMPLE_RATE)).toFloat()
        }

        val planarMix = ScNetStemSeparator.computeStereoStft4096(
            leftSeg = left,
            rightSeg = right,
            paddedSegmentSamples = paddedLen,
            frames = frames
        )
        assertEquals(4 * chStride, planarMix.size)

        // Pack the mix spectrogram into the [8, 2049, 120, 2] interleaved output layout at stem 3 (vocals)
        val interleaved = FloatArray(8 * chStride * 2)
        val stemIndex = ScNetStemSeparator.IDX_VOCALS
        val planeL = (stemIndex * 2 + 0) * chStride * 2
        val planeR = (stemIndex * 2 + 1) * chStride * 2
        for (i in 0 until chStride) {
            interleaved[planeL + i * 2] = planarMix[i]
            interleaved[planeL + i * 2 + 1] = planarMix[chStride + i]
            interleaved[planeR + i * 2] = planarMix[2 * chStride + i]
            interleaved[planeR + i * 2 + 1] = planarMix[3 * chStride + i]
        }
        val buf = java.nio.FloatBuffer.wrap(interleaved)

        val recL = ScNetStemSeparator.computeChannelIstft4096FromBuffer(
            specBuffer = buf,
            stemIndex = stemIndex,
            channelIndex = 0,
            frames = frames,
            paddedSegmentSamples = paddedLen,
            isInterleavedReIm = true,
            outputLength = segLen
        )
        val recR = ScNetStemSeparator.computeChannelIstft4096FromBuffer(
            specBuffer = buf,
            stemIndex = stemIndex,
            channelIndex = 1,
            frames = frames,
            paddedSegmentSamples = paddedLen,
            isInterleavedReIm = true,
            outputLength = segLen
        )

        var maxErrL = 0f
        var maxErrR = 0f
        for (i in 4096 until segLen - 4096) {
            maxErrL = maxOf(maxErrL, abs(recL[i] - left[i]))
            maxErrR = maxOf(maxErrR, abs(recR[i] - right[i]))
        }
        assertTrue("SCNet 2.75s Left interleaved iSTFT max error $maxErrL too high", maxErrL < 2e-3f)
        assertTrue("SCNet 2.75s Right interleaved iSTFT max error $maxErrR too high", maxErrR < 2e-3f)
    }

    @Test
    fun scNetOverlapCrossfadePreservesConstantGainAcrossChunkBoundary() {
        val overlap = 1024
        val prevTail = FloatArray(overlap) { 0.75f }
        val nextChunk = FloatArray(2048) { 0.75f }

        ScNetStemSeparator.blendOverlapHeadInPlace(prevTail, nextChunk, overlap)

        for (i in 0 until overlap) {
            assertEquals(0.75f, nextChunk[i], 1e-5f)
        }

        // Also check linear ramp from 1.0 -> 0.0
        val ones = FloatArray(overlap) { 1.0f }
        val zeros = FloatArray(overlap) { 0.0f }
        ScNetStemSeparator.blendOverlapHeadInPlace(ones, zeros, overlap)
        assertEquals(1.0f, zeros[0], 1e-5f)
        assertEquals(0.5f, zeros[overlap / 2], 2e-3f)
        assertEquals(0.0f, zeros[overlap - 1], 1e-5f)
    }
}
