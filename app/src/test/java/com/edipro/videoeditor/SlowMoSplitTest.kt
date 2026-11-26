package com.edipro.videoeditor

import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.ClipSplitHelper
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RifeInterpolationData
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SplitOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SlowMoSplitTest {

    @Test
    fun splittingSlowedMainVideoPastRawDurationCutsExactSpotWithoutInvertedTrimBounds() {
        // 10s source video slowed to 0.5x -> 20s on timeline
        val clip = MainClip(
            id = "slow-1",
            uriString = "content://video/slow",
            displayName = "SlowMo.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            speedAutomation = SpeedAutomation(baseSpeed = 0.5f)
        )
        assertEquals(20_000L, clip.durationMs)

        // User marks cut at 12_000ms (which is > raw 10_000ms! Previously caused trimStart=12000 > trimEnd=10000 -> CRASH)
        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 12_000L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )

        val outcome = ClipSplitHelper.splitAtPlayhead(state)
        assertTrue("Expected split success, got $outcome", outcome is SplitOutcome.Success)
        val next = (outcome as SplitOutcome.Success).updatedState

        assertEquals(2, next.mainClips.size)
        val first = next.mainClips[0]
        val second = next.mainClips[1]

        // 12_000ms timeline at 0.5x == 6_000ms exact source timestamp
        assertEquals(0L, first.trimStartMs)
        assertEquals(6_000L, first.trimEndMs)
        assertEquals(6_000L, second.trimStartMs)
        assertEquals(10_000L, second.trimEndMs)

        // Exact timeline durations & playhead alignment
        assertEquals(12_000L, first.durationMs)
        assertEquals(8_000L, second.durationMs)
        assertEquals(20_000L, next.mainTrackDurationMs())
        assertEquals(12_000L, next.mainClipStartMs(second.id))

        // Strict invariants: never inverted, never past sourceDurationMs
        next.mainClips.forEach { c ->
            assertTrue("trimStart (${c.trimStartMs}) must be < trimEnd (${c.trimEndMs})", c.trimStartMs < c.trimEndMs)
            assertTrue("trimEnd (${c.trimEndMs}) must be <= sourceDurationMs (${c.sourceDurationMs})", c.trimEndMs <= c.sourceDurationMs)
        }
    }

    @Test
    fun splittingWithGlobalProjectSlowSpeedCutsAtExactPlayhead() {
        val clip = MainClip(
            id = "proj-slow",
            uriString = "content://video/global",
            displayName = "GlobalSlow.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 8_000L,
            trimStartMs = 0L,
            trimEndMs = 8_000L
        )
        // Global project speed 0.5x stretches 8s video to 16s on timeline
        val state = ProjectState(
            mainClips = listOf(clip),
            projectSpeed = SpeedAutomation(baseSpeed = 0.5f),
            playheadMs = 10_000L, // corresponds to 5_000ms source
            selection = SelectionTarget.MainClipTarget(clip.id)
        )
        assertEquals(16_000L, state.mainTrackDurationMs())

        val outcome = ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success
        val next = outcome.updatedState
        assertEquals(2, next.mainClips.size)
        assertEquals(5_000L, next.mainClips[0].trimEndMs)
        assertEquals(5_000L, next.mainClips[1].trimStartMs)
        assertEquals(10_000L, next.mainClipStartMs(next.mainClips[1].id))
        assertEquals(16_000L, next.mainTrackDurationMs())
    }

    @Test
    fun splittingSpeedKeyframeRampSlicesAutomationAndConservesDuration() {
        val ramp = SpeedAutomation()
            .upsertKeyframe(0L, 1.0f)
            .upsertKeyframe(3_000L, 0.25f)
            .upsertKeyframe(6_000L, 1.5f)
        val clip = MainClip(
            id = "ramp-1",
            uriString = "content://video/ramp",
            displayName = "Ramp.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 6_000L,
            trimStartMs = 0L,
            trimEndMs = 6_000L,
            speedAutomation = ramp
        )
        val totalBefore = clip.durationMs
        val splitPlayhead = totalBefore / 2L

        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = splitPlayhead,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )

        val outcome = ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success
        val next = outcome.updatedState
        assertEquals(2, next.mainClips.size)

        val first = next.mainClips[0]
        val second = next.mainClips[1]
        assertEquals(first.trimEndMs, second.trimStartMs)
        assertTrue(first.speedAutomation.keyframes.isNotEmpty())
        assertTrue(second.speedAutomation.keyframes.isNotEmpty())

        val totalAfter = next.mainTrackDurationMs()
        assertTrue(
            "Expected total duration conserved within 80ms, before=$totalBefore after=$totalAfter",
            abs(totalAfter - totalBefore) < 80L
        )
        val cutPos = next.mainClipStartMs(second.id)
        assertTrue(
            "Expected cut position ($cutPos) close to playhead ($splitPlayhead)",
            abs(cutPos - splitPlayhead) < 80L
        )
    }

    @Test
    fun splittingSlowedOverlayVideoCutsExactSourceAndTimelinePosition() {
        val overlay = OverlayItem(
            id = "ov-slow",
            type = OverlayType.VIDEO,
            uriString = "content://video/overlay",
            displayName = "LayerSlow.mp4",
            startMs = 1_000L,
            sourceDurationMs = 8_000L,
            trimStartMs = 0L,
            trimEndMs = 8_000L,
            speedAutomation = SpeedAutomation(baseSpeed = 0.25f) // 32_000ms on timeline
        )
        val track = OverlayTrack(id = "t1", name = "Camada 1", items = listOf(overlay))
        val state = ProjectState(
            overlayTracks = listOf(track),
            playheadMs = 17_000L, // 16_000ms into overlay -> 4_000ms source
            selection = SelectionTarget.OverlayItemTarget(track.id, overlay.id)
        )

        val outcome = ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success
        val items = outcome.updatedState.overlayTracks.first().items
        assertEquals(2, items.size)
        assertEquals(0L, items[0].trimStartMs)
        assertEquals(4_000L, items[0].trimEndMs)
        assertEquals(16_000L, items[0].durationMs)

        assertEquals(17_000L, items[1].startMs)
        assertEquals(4_000L, items[1].trimStartMs)
        assertEquals(8_000L, items[1].trimEndMs)
        assertEquals(16_000L, items[1].durationMs)
    }

    @Test
    fun repeatedStressSplittingSlowedVideoNeverCrashesOrCorruptsBounds() {
        // 12s video at 0.25x = 48_000ms timeline
        val clip = MainClip(
            id = "stress-1",
            uriString = "content://video/stress",
            displayName = "Stress.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 12_000L,
            trimStartMs = 0L,
            trimEndMs = 12_000L,
            speedAutomation = SpeedAutomation(baseSpeed = 0.25f)
        )
        var state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 0L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )

        // Try 40 cuts including duplicates, edges, backwards jumps, and rapid subdivisions
        val testPlayheads = listOf(
            24_000L, 24_000L, // duplicate cut at exact same spot -> must safely reject
            36_000L, 12_000L, // jumping backward into earlier clip while later clip is selected!
            6_000L, 18_000L, 30_000L, 42_000L,
            3_000L, 9_000L, 15_000L, 21_000L, 27_000L, 33_000L, 39_000L, 45_000L,
            1_500L, 4_500L, 7_500L, 10_500L, 0L, 50L, 47_980L, 48_000L,
            2_000L, 2_100L, 2_200L, 2_500L, 5_000L, 14_000L
        )
        var successCount = 0
        for (p in testPlayheads) {
            state = state.copy(playheadMs = p)
            when (val res = ClipSplitHelper.splitAtPlayhead(state)) {
                is SplitOutcome.Success -> {
                    state = res.updatedState
                    successCount++
                }
                is SplitOutcome.Rejected -> {
                    // Clean rejection without modifying state or crashing
                }
            }
            // Verify ALL invariants after EVERY single attempt!
            assertEquals("Total timeline duration must stay 48000ms", 48_000L, state.mainTrackDurationMs())
            var prevEnd = 0L
            for (c in state.mainClips) {
                assertTrue("trimStart (${c.trimStartMs}) < trimEnd (${c.trimEndMs})", c.trimStartMs < c.trimEndMs)
                assertTrue("trimEnd (${c.trimEndMs}) <= sourceDurationMs", c.trimEndMs <= c.sourceDurationMs)
                assertEquals("Contiguous source slices", prevEnd, c.trimStartMs)
                prevEnd = c.trimEndMs
            }
            assertEquals(12_000L, prevEnd)
        }
        assertTrue("Expected many valid splits to succeed, got $successCount", successCount >= 18)
    }

    @Test
    fun splittingRifeInterpolatedClipSlicesFrameRangeContinuously() {
        val rife = RifeInterpolationData(
            modelVariant = RifeModelVariant.RIFE_V417_LITE,
            frameDir = "/tmp/rife_split",
            outputFps = 60,
            frameCount = 600, // 10 seconds at 60fps
            outputDurationMs = 10_000L
        )
        val clip = MainClip(
            id = "rife-clip",
            uriString = "content://video/rife",
            displayName = "RifeSlow.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 5_000L,
            trimStartMs = 0L,
            trimEndMs = 5_000L,
            speedAutomation = SpeedAutomation(baseSpeed = 0.5f),
            rifeFrames = rife
        )
        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 4_000L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )
        val next = (ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success).updatedState
        val firstRife = next.mainClips[0].rifeFrames!!
        val secondRife = next.mainClips[1].rifeFrames!!

        assertEquals("/tmp/rife_split/rife_00000.jpg", firstRife.resolveFramePath(0L))
        assertEquals("/tmp/rife_split/rife_00239.jpg", firstRife.resolveFramePath(4_000L))
        // Second clip starts cleanly at frame 240 instead of replaying frame 0!
        assertEquals("/tmp/rife_split/rife_00240.jpg", secondRife.resolveFramePath(0L))
        assertEquals("/tmp/rife_split/rife_00599.jpg", secondRife.resolveFramePath(6_000L))
    }

    @Test
    fun projectSerializerAutoHealsCorruptedInvertedTrimBoundsFromLegacyBug() {
        // Simulate a corrupted clip saved from the old slow-mo split bug: trimStart=12000 > trimEnd=10000
        val corrupted = ProjectState(
            projectId = "corrupted-legacy",
            mainClips = listOf(
                MainClip(
                    id = "bad-1",
                    uriString = "content://video/bad",
                    displayName = "Bad.mp4",
                    kind = MediaKind.VIDEO,
                    sourceDurationMs = 10_000L,
                    trimStartMs = 12_000L,
                    trimEndMs = 10_000L
                )
            )
        )
        val json = ProjectSerializer.toJsonString(corrupted)
        val healed = ProjectSerializer.fromJsonString(json)
        val fixed = healed.mainClips.first()
        assertTrue("Expected healed trimStart (${fixed.trimStartMs}) < trimEnd (${fixed.trimEndMs})", fixed.trimStartMs < fixed.trimEndMs)
        assertTrue("Expected healed trimEnd (${fixed.trimEndMs}) <= sourceDurationMs", fixed.trimEndMs <= fixed.sourceDurationMs)
    }
}
