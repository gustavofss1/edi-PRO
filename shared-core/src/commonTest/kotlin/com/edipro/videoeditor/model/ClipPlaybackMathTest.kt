package com.edipro.videoeditor.model

import com.edipro.videoeditor.data.FreezeFrameHelper
import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ClipPlaybackMathTest {

    private fun video(
        id: String = "v1",
        sourceDurationMs: Long = 4000L,
        trimStartMs: Long = 0L,
        trimEndMs: Long = sourceDurationMs,
        reversed: Boolean = false,
        speed: SpeedAutomation = SpeedAutomation(),
        audioFadeInMs: Long = 0L,
        audioFadeOutMs: Long = 0L,
        videoFadeInMs: Long = 0L,
        videoFadeOutMs: Long = 0L
    ) = MainClip(
        id = id,
        uriString = "/tmp/$id.mp4",
        displayName = id,
        kind = MediaKind.VIDEO,
        sourceDurationMs = sourceDurationMs,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        speedAutomation = speed,
        reversed = reversed,
        audioFadeInMs = audioFadeInMs,
        audioFadeOutMs = audioFadeOutMs,
        videoFadeInMs = videoFadeInMs,
        videoFadeOutMs = videoFadeOutMs
    )

    // ---------------------------------------------------------------- fades

    @Test
    fun `audio fade is silent at the edges, full in the middle and equal-power halfway`() {
        val dur = 4000L
        assertEquals(0f, ClipFadeMath.audioFadeGain(0L, dur, 1000L, 1000L), 1e-6f)
        assertEquals(1f, ClipFadeMath.audioFadeGain(2000L, dur, 1000L, 1000L), 1e-6f)
        assertEquals(1f, ClipFadeMath.audioFadeGain(1000L, dur, 1000L, 1000L), 1e-6f)
        assertEquals(0f, ClipFadeMath.audioFadeGain(dur, dur, 1000L, 1000L), 1e-6f)
        // Equal power: halfway through the ramp the gain is 1/sqrt(2) (-3 dB), not 0.5 (-6 dB).
        assertEquals((1.0 / sqrt(2.0)).toFloat(), ClipFadeMath.audioFadeGain(500L, dur, 1000L, 1000L), 1e-4f)
        assertEquals((1.0 / sqrt(2.0)).toFloat(), ClipFadeMath.audioFadeGain(3500L, dur, 1000L, 1000L), 1e-4f)
        assertEquals(1f, ClipFadeMath.audioFadeGain(0L, dur, 0L, 0L))
    }

    @Test
    fun `fade ramps are monotonic`() {
        var prevIn = -1f
        var prevOut = 2f
        for (t in 0L..1000L step 25L) {
            val gIn = ClipFadeMath.audioFadeGain(t, 5000L, 1000L, 1000L)
            val aOut = ClipFadeMath.videoFadeAlpha(4000L + t, 5000L, 1000L, 1000L)
            assertTrue(gIn >= prevIn, "fade-in must rise at $t")
            assertTrue(aOut <= prevOut, "fade-out must fall at $t")
            prevIn = gIn
            prevOut = aOut
        }
    }

    @Test
    fun `video fade uses a smooth curve`() {
        assertEquals(0f, ClipFadeMath.videoFadeAlpha(0L, 3000L, 1000L, 0L), 1e-6f)
        assertEquals(0.5f, ClipFadeMath.videoFadeAlpha(500L, 3000L, 1000L, 0L), 1e-4f)
        assertEquals(1f, ClipFadeMath.videoFadeAlpha(2999L, 3000L, 1000L, 0L), 1e-6f)
        // Smoothstep starts slower than linear.
        assertTrue(ClipFadeMath.videoFadeAlpha(100L, 3000L, 1000L, 0L) < 0.1f)
        assertEquals(1f, ClipFadeMath.videoFadeAlpha(1234L, 3000L, 0L, 0L))
    }

    @Test
    fun `fades longer than the clip are shrunk proportionally`() {
        assertEquals(500L to 500L, ClipFadeMath.effectiveFades(1000L, 800L, 800L))
        assertEquals(250L to 750L, ClipFadeMath.effectiveFades(1000L, 1000L, 3000L))
        assertEquals(300L to 400L, ClipFadeMath.effectiveFades(1000L, 300L, 400L))
        assertEquals(5000L to 0L, ClipFadeMath.effectiveFades(60_000L, 90_000L, -3L))
        // A clip shorter than both fades still peaks somewhere inside.
        val peak = (0L..1000L step 10L).maxOf { ClipFadeMath.audioFadeGain(it, 1000L, 800L, 800L) }
        assertTrue(peak > 0.99f)
    }

    // ---------------------------------------------------------------- reverse mapping

    @Test
    fun `reversed clip reads the source from trim end to trim start`() {
        assertEquals(4000L, ReversePlaybackMath.sourceOffsetMs(0L, 4000L, reversed = true))
        assertEquals(3000L, ReversePlaybackMath.sourceOffsetMs(1000L, 4000L, reversed = true))
        assertEquals(0L, ReversePlaybackMath.sourceOffsetMs(4000L, 4000L, reversed = true))
        assertEquals(0L, ReversePlaybackMath.sourceOffsetMs(9000L, 4000L, reversed = true))
        assertEquals(1234L, ReversePlaybackMath.sourceOffsetMs(1234L, 4000L, reversed = false))
        for (p in listOf(0L, 17L, 2000L, 3999L)) {
            val src = ReversePlaybackMath.sourceOffsetMs(p, 4000L, true)
            assertEquals(p, ReversePlaybackMath.progressOffsetMs(src, 4000L, true))
        }
    }

    @Test
    fun `reversed frame sampling stays inside the trim`() {
        // Progress 0 of a reversed clip would ask for trimEnd, which has no frame at the end of a file.
        val t0 = ReversePlaybackMath.frameSampleTimeMs(1000L, 5000L, 4000L, reversed = true)
        assertEquals(5000L - ReversePlaybackMath.REVERSE_FRAME_GUARD_MS, t0)
        assertEquals(1000L, ReversePlaybackMath.frameSampleTimeMs(1000L, 5000L, 0L, reversed = true))
        assertEquals(3000L - ReversePlaybackMath.REVERSE_FRAME_GUARD_MS, ReversePlaybackMath.frameSampleTimeMs(1000L, 5000L, 2000L, reversed = true))
        assertEquals(3000L, ReversePlaybackMath.frameSampleTimeMs(1000L, 5000L, 2000L, reversed = false))
        assertEquals(5000L, ReversePlaybackMath.frameSampleTimeMs(1000L, 5000L, 4000L, reversed = false))
    }

    @Test
    fun `reversed mapping respects speed automation`() {
        val state = ProjectState()
        val speed = SpeedAutomation(baseSpeed = 2f)
        // 4 s of source at 2x lasts 2 s; 500 ms into the output we are 1000 ms into playback.
        val progress = state.mapOutputToSourceOffsetMs(speed, 4000L, 0L, 500L)
        assertEquals(1000L, progress)
        assertEquals(3000L, ReversePlaybackMath.sourceOffsetMs(progress, 4000L, true))
    }

    @Test
    fun `output caches and pcm are mirrored`() {
        assertEquals(1999L, ReversePlaybackMath.outputLookupMs(0L, 2000L, true))
        assertEquals(0L, ReversePlaybackMath.outputLookupMs(1999L, 2000L, true))
        assertEquals(700L, ReversePlaybackMath.outputLookupMs(700L, 2000L, false))
        assertEquals(1500L, ReversePlaybackMath.outputSliceStartMs(0L, 500L, 2000L, true))
        assertEquals(0L, ReversePlaybackMath.outputSliceStartMs(500L, 1500L, 2000L, true))
        assertEquals(1000L to 2000L, ReversePlaybackMath.mirrorRange(2000L, 3000L, 4000L, true))

        val stereo = floatArrayOf(1f, -1f, 2f, -2f, 3f, -3f)
        ReversePlaybackMath.reverseInterleavedFrames(stereo, 2)
        assertEquals(listOf(3f, -3f, 2f, -2f, 1f, -1f), stereo.toList())
        val even = floatArrayOf(1f, 10f, 2f, 20f, 3f, 30f, 4f, 40f)
        ReversePlaybackMath.reverseInterleavedFrames(even, 2)
        assertEquals(listOf(4f, 40f, 3f, 30f, 2f, 20f, 1f, 10f), even.toList())
    }

    // ---------------------------------------------------------------- serializer

    @Test
    fun `serializer round trips clip functions and keeps old projects loading`() {
        val main = video(reversed = true, audioFadeInMs = 800L, audioFadeOutMs = 1200L, videoFadeInMs = 500L, videoFadeOutMs = 2000L)
        val audio = AudioClip(id = "a1", uriString = "/tmp/a.wav", displayName = "a", sourceDurationMs = 9000L, audioFadeInMs = 300L, audioFadeOutMs = 4000L)
        val overlay = OverlayItem(
            id = "o1", type = OverlayType.VIDEO, uriString = "/tmp/o.mp4", displayName = "o",
            startMs = 1000L, sourceDurationMs = 3000L, trimEndMs = 3000L,
            reversed = true, audioFadeInMs = 100L, videoFadeOutMs = 700L
        )
        val state = ProjectState(
            mainClips = listOf(main),
            audioClips = listOf(audio),
            overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = listOf(overlay)))
        )
        val back = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(state))
        val m = back.mainClips.single()
        assertTrue(m.reversed)
        assertEquals(800L, m.audioFadeInMs)
        assertEquals(1200L, m.audioFadeOutMs)
        assertEquals(500L, m.videoFadeInMs)
        assertEquals(2000L, m.videoFadeOutMs)
        val a = back.audioClips.single()
        assertEquals(300L, a.audioFadeInMs)
        assertEquals(4000L, a.audioFadeOutMs)
        val o = back.overlayTracks.single().items.single()
        assertTrue(o.reversed)
        assertEquals(100L, o.audioFadeInMs)
        assertEquals(0L, o.audioFadeOutMs)
        assertEquals(0L, o.videoFadeInMs)
        assertEquals(700L, o.videoFadeOutMs)

        // Defaults are not written, so existing project files stay byte-for-byte the same.
        val plainJson = ProjectSerializer.toJsonString(ProjectState(mainClips = listOf(video())))
        assertFalse("reversed" in plainJson)
        assertFalse("FadeInMs" in plainJson)
        assertFalse("FadeOutMs" in plainJson)
    }

    @Test
    fun `serializer clamps bad fade values`() {
        val json = ProjectSerializer.toJsonString(ProjectState(mainClips = listOf(video(audioFadeInMs = 800L, videoFadeOutMs = 900L))))
            .replace("\"audioFadeInMs\": 800", "\"audioFadeInMs\": 999999")
            .replace("\"videoFadeOutMs\": 900", "\"videoFadeOutMs\": -40")
        val m = ProjectSerializer.fromJsonString(json).mainClips.single()
        assertEquals(ClipFadeMath.MAX_FADE_MS, m.audioFadeInMs)
        assertEquals(0L, m.videoFadeOutMs)
        assertFalse(m.reversed)
    }

    // ---------------------------------------------------------------- split / freeze / jump cut

    @Test
    fun `split keeps fade-in on the left part and fade-out on the right part`() {
        val clip = video(audioFadeInMs = 1000L, audioFadeOutMs = 1500L, videoFadeInMs = 700L, videoFadeOutMs = 900L)
        val state = ProjectState(mainClips = listOf(clip), playheadMs = 2000L, selection = SelectionTarget.MainClipTarget(clip.id))
        val res = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(state))
        val (left, right) = res.updatedState.mainClips
        assertEquals(0L to 2000L, left.trimStartMs to left.trimEndMs)
        assertEquals(2000L to 4000L, right.trimStartMs to right.trimEndMs)
        assertEquals(1000L, left.audioFadeInMs)
        assertEquals(0L, left.audioFadeOutMs)
        assertEquals(700L, left.videoFadeInMs)
        assertEquals(0L, left.videoFadeOutMs)
        assertEquals(0L, right.audioFadeInMs)
        assertEquals(1500L, right.audioFadeOutMs)
        assertEquals(0L, right.videoFadeInMs)
        assertEquals(900L, right.videoFadeOutMs)
    }

    @Test
    fun `fade longer than the part is clamped to the part on split`() {
        val clip = video(videoFadeInMs = 3000L)
        val state = ProjectState(mainClips = listOf(clip), playheadMs = 1000L, selection = SelectionTarget.MainClipTarget(clip.id))
        val res = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(state))
        assertEquals(1000L, res.updatedState.mainClips[0].videoFadeInMs)
        assertEquals(0L, res.updatedState.mainClips[1].videoFadeInMs)
    }

    @Test
    fun `reversed clip splits so the picture stays continuous`() {
        val clip = video(sourceDurationMs = 6000L, trimStartMs = 1000L, trimEndMs = 5000L, reversed = true)
        val state = ProjectState(mainClips = listOf(clip), playheadMs = 1000L, selection = SelectionTarget.MainClipTarget(clip.id))
        val res = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(state))
        val (left, right) = res.updatedState.mainClips
        assertTrue(left.reversed && right.reversed)
        // The part that plays first holds the END of the source (it is played backwards).
        assertEquals(4000L to 5000L, left.trimStartMs to left.trimEndMs)
        assertEquals(1000L to 4000L, right.trimStartMs to right.trimEndMs)
        assertEquals(4000L, res.updatedState.mainTrackDurationMs())

        // Source time shown on the timeline is the same before and after the split.
        fun sourceAt(st: ProjectState, t: Long): Long {
            val (c, start) = st.activeMainClipAt(t)!!
            val progress = st.mapOutputToSourceOffsetMs(c.speedAutomation, c.rawTrimDurationMs, start, t - start)
            return c.trimStartMs + ReversePlaybackMath.sourceOffsetMs(progress, c.rawTrimDurationMs, c.reversed)
        }
        for (t in listOf(0L, 500L, 999L, 1000L, 1001L, 2500L, 3999L)) {
            assertTrue(abs(sourceAt(state, t) - sourceAt(res.updatedState, t)) <= 1L, "source mismatch at $t")
        }
    }

    @Test
    fun `reversed clip with speed splits on the playback position`() {
        val clip = video(reversed = true, speed = SpeedAutomation(baseSpeed = 2f))
        val state = ProjectState(mainClips = listOf(clip), playheadMs = 500L, selection = SelectionTarget.MainClipTarget(clip.id))
        val res = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(state))
        val (left, right) = res.updatedState.mainClips
        assertEquals(3000L to 4000L, left.trimStartMs to left.trimEndMs)
        assertEquals(0L to 3000L, right.trimStartMs to right.trimEndMs)
        assertEquals(500L, left.durationMs)
        assertEquals(1500L, right.durationMs)
    }

    @Test
    fun `reversed overlay and audio clip split correctly`() {
        val overlay = OverlayItem(
            id = "o1", type = OverlayType.VIDEO, uriString = "/tmp/o.mp4", displayName = "o",
            startMs = 2000L, sourceDurationMs = 4000L, trimStartMs = 0L, trimEndMs = 4000L,
            reversed = true, videoFadeInMs = 400L, videoFadeOutMs = 600L, audioFadeOutMs = 800L
        )
        val track = OverlayTrack(id = "t1", name = "Camada 1", items = listOf(overlay))
        val st = ProjectState(overlayTracks = listOf(track), playheadMs = 3000L, selection = SelectionTarget.OverlayItemTarget("t1", "o1"))
        val res = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(st))
        val (l, r) = res.updatedState.overlayTracks.single().items
        assertEquals(3000L to 4000L, l.trimStartMs to l.trimEndMs)
        assertEquals(0L to 3000L, r.trimStartMs to r.trimEndMs)
        assertEquals(3000L, r.startMs)
        assertEquals(400L, l.videoFadeInMs)
        assertEquals(0L, l.videoFadeOutMs)
        assertEquals(0L, r.videoFadeInMs)
        assertEquals(600L, r.videoFadeOutMs)
        assertEquals(800L, r.audioFadeOutMs)
        assertEquals(0L, l.audioFadeOutMs)

        val audio = AudioClip(id = "a1", uriString = "/tmp/a.wav", displayName = "a", sourceDurationMs = 6000L, audioFadeInMs = 500L, audioFadeOutMs = 2500L)
        val ast = ProjectState(audioClips = listOf(audio), playheadMs = 2000L, selection = SelectionTarget.AudioClipTarget("a1"))
        val ares = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(ast))
        val (al, ar) = ares.updatedState.audioClips
        assertEquals(500L to 0L, al.audioFadeInMs to al.audioFadeOutMs)
        assertEquals(0L to 2500L, ar.audioFadeInMs to ar.audioFadeOutMs)
    }

    @Test
    fun `freeze frame on a reversed clip splits on the playback side`() {
        val clip = video(reversed = true, videoFadeInMs = 300L, videoFadeOutMs = 600L)
        val state = ProjectState(mainClips = listOf(clip))
        // Playhead 1000 ms into a reversed 4 s clip shows source 3000 ms.
        val exactSrc = clip.trimStartMs + ReversePlaybackMath.sourceOffsetMs(1000L, clip.rawTrimDurationMs, true)
        assertEquals(3000L, exactSrc)
        val out = FreezeFrameHelper.insertMainTrackFreeze(
            state = state,
            clipId = clip.id,
            playheadMs = 1000L,
            exactSourceMs = exactSrc,
            freezeUriString = "/tmp/freeze.png",
            freezeThumbPath = "/tmp/freeze.png"
        )
        assertEquals(3, out.mainClips.size)
        val (first, freeze, second) = out.mainClips
        assertEquals(3000L to 4000L, first.trimStartMs to first.trimEndMs)
        assertEquals(MediaKind.IMAGE, freeze.kind)
        assertEquals(0L to 3000L, second.trimStartMs to second.trimEndMs)
        assertEquals(300L to 0L, first.videoFadeInMs to first.videoFadeOutMs)
        assertEquals(0L to 600L, second.videoFadeInMs to second.videoFadeOutMs)
        assertEquals(0L to 0L, freeze.videoFadeInMs to freeze.videoFadeOutMs)

        // Near the playback start of a reversed clip (source end) the freeze goes BEFORE the clip.
        val atStart = FreezeFrameHelper.insertMainTrackFreeze(state, clip.id, 0L, 4000L, "/tmp/f.png", "/tmp/f.png")
        assertEquals(MediaKind.IMAGE, atStart.mainClips.first().kind)
    }

    @Test
    fun `jump cut on a reversed clip keeps playback order`() {
        val clip = video(reversed = true, audioFadeInMs = 200L, audioFadeOutMs = 300L)
        val state = ProjectState(mainClips = listOf(clip))
        val res = assertIs<SplitOutcome.Success>(
            ClipSplitHelper.applyJumpCutKeepRanges(
                state,
                clip.id,
                listOf(SpeechInterval(0L, 1000L), SpeechInterval(2000L, 3000L)),
                removeSilences = true
            )
        )
        val parts = res.updatedState.mainClips
        assertEquals(2, parts.size)
        // Played backwards, source 2000..3000 comes before source 0..1000.
        assertEquals(2000L to 3000L, parts[0].trimStartMs to parts[0].trimEndMs)
        assertEquals(0L to 1000L, parts[1].trimStartMs to parts[1].trimEndMs)
        assertTrue(parts.all { it.reversed })
        assertEquals(200L to 0L, parts[0].audioFadeInMs to parts[0].audioFadeOutMs)
        assertEquals(0L to 300L, parts[1].audioFadeInMs to parts[1].audioFadeOutMs)
    }

    @Test
    fun `duplicating via copy keeps clip functions`() {
        val clip = video(reversed = true, audioFadeInMs = 100L, videoFadeOutMs = 200L)
        val dup = clip.copy(id = "v2")
        assertTrue(dup.reversed)
        assertEquals(100L, dup.audioFadeInMs)
        assertEquals(200L, dup.videoFadeOutMs)
    }
}
