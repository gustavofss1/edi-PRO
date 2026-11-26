package com.edipro.videoeditor

import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.model.VolumeKeyframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeAutomationTest {

    @Test
    fun linearInterpolationAcrossMultipleKeyframes() {
        val env = VolumeAutomation()
            .upsertKeyframe(timeMs = 0L, gain = 1.0f)
            .upsertKeyframe(timeMs = 2000L, gain = 0.2f)
            .upsertKeyframe(timeMs = 4000L, gain = 1.8f)

        assertEquals(1.0f, env.evaluateGain(0L), 1e-4f)
        assertEquals(0.6f, env.evaluateGain(1000L), 1e-4f)
        assertEquals(0.2f, env.evaluateGain(2000L), 1e-4f)
        assertEquals(1.0f, env.evaluateGain(3000L), 1e-4f)
        assertEquals(1.8f, env.evaluateGain(4000L), 1e-4f)
        // Clamped after last keyframe
        assertEquals(1.8f, env.evaluateGain(9000L), 1e-4f)
    }

    @Test
    fun upsertWithinToleranceUpdatesInsteadOfDuplicating() {
        val env = VolumeAutomation()
            .upsertKeyframe(1000L, 0.5f)
            .upsertKeyframe(1060L, 1.2f)

        assertEquals(1, env.keyframes.size)
        assertEquals(1.2f, env.evaluateGain(1000L), 1e-4f)
        assertTrue(env.hasKeyframeAt(1050L))
    }

    @Test
    fun removingMiddleKeyframeInterpolatesBetweenOuterNeighbors() {
        val env = VolumeAutomation()
            .upsertKeyframe(0L, 0.0f)
            .upsertKeyframe(1000L, 1.0f)
            .upsertKeyframe(2000L, 1.0f)
            .removeKeyframeAt(1000L)

        assertEquals(2, env.keyframes.size)
        assertFalse(env.hasKeyframeAt(1000L))
        assertEquals(0.5f, env.evaluateGain(1000L), 1e-4f)
    }

    @Test
    fun sliceForClipPreservesInterpolatedBoundaryWhenSplitting() {
        val env = VolumeAutomation(
            keyframes = listOf(
                VolumeKeyframe(0L, 0.0f),
                VolumeKeyframe(4000L, 1.0f)
            )
        )
        val firstHalf = env.sliceForClip(0L, 2000L)
        val secondHalf = env.sliceForClip(2000L, 2000L)

        assertEquals(0.0f, firstHalf.evaluateGain(0L), 1e-4f)
        assertEquals(0.5f, firstHalf.evaluateGain(2000L), 1e-4f)
        assertEquals(0.5f, secondHalf.evaluateGain(0L), 1e-4f)
        assertEquals(1.0f, secondHalf.evaluateGain(2000L), 1e-4f)
    }

    @Test
    fun compositeGainMultipliesMasterTrackAndClipKeyframes() {
        val master = VolumeAutomation().upsertKeyframe(0L, 0.5f).upsertKeyframe(2000L, 1.0f)
        val track = VolumeAutomation(baseGain = 0.8f)
        val clip = VolumeAutomation().upsertKeyframe(0L, 1.0f).upsertKeyframe(1000L, 0.5f)

        // At projectTime = 1500ms, clip starts at 1000ms -> clip local = 500ms
        // master(1500) = 0.875, track = 0.8, clip(500) = 0.75 => 0.525
        val gain = VolumeAutomation.evaluateCompositeGain(
            master = master,
            track = track,
            clip = clip,
            projectTimeMs = 1500L,
            clipStartMs = 1000L
        )
        assertEquals(0.875f * 0.8f * 0.75f, gain, 1e-4f)
    }
}
