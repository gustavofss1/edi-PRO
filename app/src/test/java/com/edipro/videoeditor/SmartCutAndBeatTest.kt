package com.edipro.videoeditor

import com.edipro.videoeditor.ai.SmartCutAudioMath
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.BeatDensityMode
import com.edipro.videoeditor.model.ClipSplitHelper
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SpeechInterval
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SplitOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class SmartCutAndBeatTest {

    @Test
    fun vadHysteresisExtractorDetectsSilencesAppliesPaddingAndMergesShortGaps() {
        // 10 seconds = 312 frames at 32 ms/frame
        // Speech 1: 0.0s .. 2.0s (frames 0..62)
        // Short breath gap: 2.0s .. 2.25s (250 ms < 500 ms minSilence -> should MERGE!)
        // Speech 2: 2.25s .. 4.0s (frames 70..125)
        // Long silence: 4.0s .. 6.5s (2500 ms >= 500 ms -> should CUT!)
        // Speech 3: 6.5s .. 9.0s (frames 203..281)
        // Trailing silence: 9.0s .. 10.0s (1000 ms >= 500 ms -> should CUT!)
        val probs = FloatArray(312) { 0.02f }
        for (i in 0..62) probs[i] = 0.90f
        for (i in 70..125) probs[i] = 0.88f
        for (i in 203..281) probs[i] = 0.92f

        val res = SmartCutAudioMath.extractKeepIntervalsFromVadProbs(
            targetId = "clip-1",
            frameProbs = probs,
            frameStepMs = 32,
            totalDurationMs = 10_000L,
            threshold = 0.45f,
            minSilenceMs = 500L,
            paddingMs = 100L
        )

        // Speech 1 + Speech 2 merged into 1 interval, Speech 3 is 2nd interval
        assertEquals(2, res.keepIntervals.size)
        assertEquals(0L, res.keepIntervals[0].startMs)
        assertTrue("First interval end should include ~100ms padding around 4.0s", res.keepIntervals[0].endMs in 4050L..4250L)
        assertTrue("Second interval start should include ~100ms padding before 6.5s", res.keepIntervals[1].startMs in 6300L..6450L)
        assertTrue("Second interval end should include ~100ms padding after 9.0s", res.keepIntervals[1].endMs in 9050L..9250L)
        assertEquals(2, res.silenceCount) // 1 internal silence + 1 trailing silence
        assertTrue("Removed duration should be around ~3.0s", res.removedDurationMs in 2600L..3400L)
    }

    @Test
    fun fft512MagnitudeMatchesNaiveReferenceDft() {
        val frame = FloatArray(512) { n ->
            (0.7 * sin(2.0 * PI * 12.0 * n / 512.0) +
                0.4 * cos(2.0 * PI * 75.0 * n / 512.0)).toFloat()
        }
        val fastMag = FloatArray(257)
        SmartCutAudioMath.computeFft512Magnitude(frame, fastMag)

        for (k in 0..256 step 4) {
            var re = 0.0
            var im = 0.0
            for (n in 0 until 512) {
                val ang = -2.0 * PI * k * n / 512.0
                re += frame[n] * cos(ang)
                im += frame[n] * sin(ang)
            }
            val refMag = kotlin.math.sqrt(re * re + im * im).toFloat()
            assertEquals("FFT bin $k mismatch", refMag, fastMag[k], 1e-2f)
        }
    }

    @Test
    fun spectralFluxBeatDetectorEstimates120BpmAndLocatesKickHitsAccurately() {
        val sr = 16_000
        val durSec = 6
        val pcm = FloatArray(sr * durSec)
        // Synthesize punchy 120 BPM kick hits every 500 ms (at 0.5s, 1.0s, 1.5s, ..., 5.5s)
        val expectedBeatsMs = (1..11).map { it * 500L }
        for (beatMs in expectedBeatsMs) {
            val startIdx = ((beatMs * sr) / 1000L).toInt()
            val kickLen = 2200 // ~137 ms kick drum decay
            for (n in 0 until kickLen) {
                val idx = startIdx + n
                if (idx >= pcm.size) break
                val t = n.toDouble() / sr.toDouble()
                val env = exp(-t * 28.0)
                // Pitch-dropping kick 150 Hz -> 55 Hz + attack transient
                val freq = 55.0 + 95.0 * exp(-t * 45.0)
                val transient = if (n < 120) 0.5 * sin(2.0 * PI * 1200.0 * t) else 0.0
                pcm[idx] += ((0.85 * sin(2.0 * PI * freq * t) + transient) * env).toFloat()
            }
        }

        val out = SmartCutAudioMath.detectBeatsFromPcm16k(pcm, BeatDensityMode.STRONG_BEATS)
        assertTrue("Expected ~120 BPM, got ${out.estimatedBpm}", out.estimatedBpm in 115..125)
        assertTrue("Expected at least 8 beats detected, got ${out.beatOffsetsMs.size}", out.beatOffsetsMs.size >= 8)

        // Verify detected beats align closely to expected 500 ms grid
        var matched = 0
        for (expMs in expectedBeatsMs) {
            if (out.beatOffsetsMs.any { abs(it - expMs) <= 45L }) matched++
        }
        assertTrue("At least 8 of 11 kick beats should align within ±45ms (matched=$matched)", matched >= 8)

        // Silence should return zero beats
        val silent = SmartCutAudioMath.detectBeatsFromPcm16k(FloatArray(sr * 3), BeatDensityMode.ALL_BEATS)
        assertEquals(0, silent.estimatedBpm)
        assertTrue(silent.beatOffsetsMs.isEmpty())
    }

    @Test
    fun jumpCutRemovesSilencesFromSlowMoMainClipAndAudioClipPreservingInvariants() {
        val slowClip = MainClip(
            id = "main-1",
            uriString = "content://video/1",
            displayName = "Vlog.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            speedAutomation = SpeedAutomation(baseSpeed = 0.5f) // 20s output
        )
        val audioClip = AudioClip(
            id = "aud-1",
            uriString = "content://audio/1",
            displayName = "Voice.m4a",
            startMs = 1_000L,
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L
        )
        val state = ProjectState(mainClips = listOf(slowClip), audioClips = listOf(audioClip))
        val keepRanges = listOf(
            SpeechInterval(0L, 3_000L),
            SpeechInterval(5_000L, 8_000L)
        )

        // 1. Remove silences on 0.5x MainClip -> 2 clips of 3s source each = 6s output each = 12s total
        val outcomeMain = ClipSplitHelper.applyJumpCutKeepRanges(state, "main-1", keepRanges, removeSilences = true)
        assertTrue(outcomeMain is SplitOutcome.Success)
        val updatedMain = (outcomeMain as SplitOutcome.Success).updatedState
        assertEquals(2, updatedMain.mainClips.size)
        assertEquals(0L, updatedMain.mainClips[0].trimStartMs)
        assertEquals(3_000L, updatedMain.mainClips[0].trimEndMs)
        assertEquals(5_000L, updatedMain.mainClips[1].trimStartMs)
        assertEquals(8_000L, updatedMain.mainClips[1].trimEndMs)
        assertEquals(12_000L, updatedMain.mainTrackDurationMs())

        // 2. Slice without deleting silences -> 4 segments (0..3s, 3..5s, 5..8s, 8..10s) = full 20s preserved
        val outcomeSliceOnly = ClipSplitHelper.applyJumpCutKeepRanges(state, "main-1", keepRanges, removeSilences = false)
        assertTrue(outcomeSliceOnly is SplitOutcome.Success)
        val slicedOnly = (outcomeSliceOnly as SplitOutcome.Success).updatedState
        assertEquals(4, slicedOnly.mainClips.size)
        assertEquals(20_000L, slicedOnly.mainTrackDurationMs())

        // 3. Remove silences on AudioClip -> packed back-to-back starting at 1000 ms (1000..4000, 4000..7000)
        val outcomeAudio = ClipSplitHelper.applyJumpCutKeepRanges(state, "aud-1", keepRanges, removeSilences = true)
        assertTrue(outcomeAudio is SplitOutcome.Success)
        val updatedAudio = (outcomeAudio as SplitOutcome.Success).updatedState
        assertEquals(2, updatedAudio.audioClips.size)
        assertEquals(1_000L, updatedAudio.audioClips[0].startMs)
        assertEquals(4_000L, updatedAudio.audioClips[1].startMs)
    }

    @Test
    fun splitMainTrackAtBeatPointsSlicesContiguouslyAndSerializerPersistsBeatMarkers() {
        val clip = MainClip(
            id = "m1",
            uriString = "content://video/music",
            displayName = "Edit.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L
        )
        val beats = listOf(2_000L, 4_000L, 6_000L, 8_000L)
        val state = ProjectState(mainClips = listOf(clip), beatMarkersMs = beats)

        val outcome = ClipSplitHelper.splitMainTrackAtTimelinePoints(state, beats)
        assertTrue(outcome is SplitOutcome.Success)
        val splitState = (outcome as SplitOutcome.Success).updatedState
        assertEquals(5, splitState.mainClips.size)
        assertEquals(10_000L, splitState.mainTrackDurationMs())
        assertEquals(0L, splitState.mainClips[0].trimStartMs)
        assertEquals(2_000L, splitState.mainClips[0].trimEndMs)
        assertEquals(8_000L, splitState.mainClips[4].trimStartMs)
        assertEquals(10_000L, splitState.mainClips[4].trimEndMs)

        // Verify ProjectSerializer preserves beatMarkersMs across JSON save/reload
        val json = ProjectSerializer.toJsonString(splitState)
        val restored = ProjectSerializer.fromJsonString(json)
        assertEquals(beats, restored.beatMarkersMs)
    }
}
