package com.edipro.videoeditor.model

import com.edipro.videoeditor.data.FreezeFrameHelper
import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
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

    // ---------------------------------------------------------------- reverse + auto-reframe

    @Test
    fun `splitting a reversed clip slices auto-reframe by forward output time`() {
        // Keyframes are keyed by forward output time: subject on the left at 0, on the right at 4000.
        val reframe = AutoReframeData(
            keyframes = listOf(
                ReframeKeyframe(localOutputTimeMs = 0L, focusX = 0.1f, focusY = 0.5f),
                ReframeKeyframe(localOutputTimeMs = 4000L, focusX = 0.9f, focusY = 0.5f)
            )
        )
        val clip = video(reversed = true).copy(reframe = reframe)
        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 1000L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )
        val res = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(state))
        val (first, second) = res.updatedState.mainClips
        // First played part = source 3000..4000 (end of the source), so its reframe covers forward 3000..4000.
        assertEquals(3000L to 4000L, first.trimStartMs to first.trimEndMs)
        val firstStart = first.reframe!!.evaluateAt(0L).focusX
        val firstEnd = first.reframe!!.evaluateAt(1000L).focusX
        assertTrue(abs(firstStart - reframe.evaluateAt(3000L).focusX) < 0.02f, "first part starts at forward 3000 (x=$firstStart)")
        assertTrue(abs(firstEnd - reframe.evaluateAt(4000L).focusX) < 0.02f, "first part ends at forward 4000 (x=$firstEnd)")
        val secondStart = second.reframe!!.evaluateAt(0L).focusX
        val secondEnd = second.reframe!!.evaluateAt(3000L).focusX
        assertTrue(abs(secondStart - reframe.evaluateAt(0L).focusX) < 0.02f, "second part starts at forward 0 (x=$secondStart)")
        assertTrue(abs(secondEnd - reframe.evaluateAt(3000L).focusX) < 0.02f, "second part ends at forward 3000 (x=$secondEnd)")

        // Forward clips keep the plain slicing.
        val fwd = video().copy(reframe = reframe)
        val fwdRes = assertIs<SplitOutcome.Success>(
            ClipSplitHelper.splitAtPlayhead(state.copy(mainClips = listOf(fwd)))
        )
        val fwdSecond = fwdRes.updatedState.mainClips[1]
        assertTrue(abs(fwdSecond.reframe!!.evaluateAt(0L).focusX - reframe.evaluateAt(1000L).focusX) < 0.02f)
    }

    // ---------------------------------------------------------------- reversed clip guard (Android)

    @Test
    fun `reversed clip guard flags edits that cut a reversed clip only`() {
        val rev = video(id = "rev", reversed = true)
        val fwd = video(id = "fwd")
        val state = ProjectState(
            mainClips = listOf(rev, fwd),
            playheadMs = 1000L,
            selection = SelectionTarget.MainClipTarget(rev.id)
        )
        val splitRev = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(state))
        assertTrue(ReversedClipGuard.editTouchesReversedClip(state, splitRev.updatedState))

        val fwdState = state.copy(playheadMs = 5000L, selection = SelectionTarget.MainClipTarget(fwd.id))
        val splitFwd = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(fwdState))
        assertFalse(ReversedClipGuard.editTouchesReversedClip(fwdState, splitFwd.updatedState))

        assertTrue(ReversedClipGuard.usesDesktopOnlyClipFunctions(state))
        assertFalse(ReversedClipGuard.usesDesktopOnlyClipFunctions(ProjectState(mainClips = listOf(fwd))))
        assertTrue(ReversedClipGuard.usesDesktopOnlyClipFunctions(ProjectState(mainClips = listOf(video(videoFadeInMs = 500L)))))
    }

    @Test
    fun `reversed clip with a speed ramp keeps auto-reframe on the frame shown after split and freeze`() {
        val raw = 4000L
        // Asymmetric ramp: slow first half of the source, fast second half.
        val speed = SpeedAutomation(
            keyframes = listOf(
                SpeedKeyframe(0L, 0.5f), SpeedKeyframe(1900L, 0.5f),
                SpeedKeyframe(2100L, 2f), SpeedKeyframe(4000L, 2f)
            )
        )
        // Keys built like the analyzer: forward output time of source s, subject x = s / raw.
        val keys = (0..16).map { i ->
            val src = i * 250L
            ReframeKeyframe(speed.mapSourceToOutputMs(src, raw), focusX = src / raw.toFloat(), focusY = 0.5f)
        }
        val clip = video(reversed = true, speed = speed).copy(reframe = AutoReframeData(keyframes = keys))
        val base = ProjectState(mainClips = listOf(clip), selection = SelectionTarget.MainClipTarget(clip.id))
        val total = base.effectiveDurationMs(clip, 0L)

        fun shownSource(st: ProjectState, c: MainClip, local: Long): Long {
            val start = st.mainClipStartMs(c.id)
            val p = st.mapOutputToSourceOffsetMs(c.speedAutomation, c.rawTrimDurationMs, start, local)
            return c.trimStartMs + ReversePlaybackMath.sourceOffsetMs(p, c.rawTrimDurationMs, true)
        }
        fun focusAt(st: ProjectState, timelineMs: Long): Pair<Float, Long>? {
            var start = 0L
            for (c in st.mainClips) {
                val dur = st.effectiveDurationMs(c, start)
                if (timelineMs in start until start + dur) {
                    if (c.kind != MediaKind.VIDEO) return null
                    val local = timelineMs - start
                    val x = c.reframe!!.evaluateAt(ReversePlaybackMath.reframeLookupMs(st, c, start, local)).focusX
                    return x to shownSource(st, c, local)
                }
                start += dur
            }
            return null
        }

        // Unsplit: the camera follows the source frame actually shown.
        for (t in listOf(100L, total / 4, total / 2, total * 3 / 4, total - 100L)) {
            val (x, src) = focusAt(base, t)!!
            assertTrue(abs(x - src / raw.toFloat()) < 0.03f, "unsplit t=$t x=$x src=$src")
        }

        // Split: every part shows the same camera the unsplit clip showed at the same timeline time.
        val split = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(base.copy(playheadMs = total * 3 / 10))).updatedState
        assertEquals(2, split.mainClips.size)
        for (t in listOf(50L, total / 5, total * 3 / 10 + 40L, total / 2, total * 4 / 5, total - 60L)) {
            val (xs, srcS) = focusAt(split, t) ?: continue
            val (xu, _) = focusAt(base, t)!!
            assertTrue(abs(xs - xu) < 0.02f, "split t=$t part x=$xs unsplit x=$xu")
            assertTrue(abs(xs - srcS / raw.toFloat()) < 0.03f, "split t=$t x=$xs src=$srcS")
        }

        // Freeze in the middle: the parts before and after it keep following their source frames.
        val playhead = total / 2
        val exactSrc = shownSource(base, clip, playhead)
        val frozen = FreezeFrameHelper.insertMainTrackFreeze(base, clip.id, playhead, exactSrc, "/tmp/f.png", "/tmp/f.png")
        var checked = 0
        for (t in listOf(60L, total / 4, total * 3 / 4 + 3000L, total + 2500L)) {
            val (x, src) = focusAt(frozen, t) ?: continue
            assertTrue(abs(x - src / raw.toFloat()) < 0.03f, "freeze t=$t x=$x src=$src")
            checked++
        }
        assertTrue(checked >= 2, "freeze parts were checked ($checked)")
    }

    /** RIFE data as the desktop generates it: frames walk [gen] (the generation curve) in source order. */
    private fun rifeFor(speed: SpeedAutomation, raw: Long, reversed: Boolean, mirrored: Boolean): Pair<RifeInterpolationData, SpeedAutomation> {
        val gen = if (mirrored) ReversePlaybackMath.rifeGenerationCurve(speed, raw, reversed) else speed
        val out = gen.computeOutputDurationMs(raw)
        val data = RifeInterpolationData(
            modelVariant = RifeModelVariant.values().first(),
            frameDir = "/tmp/rife",
            outputFps = 60,
            frameCount = (out * 60L / 1000L).toInt(),
            outputDurationMs = out,
            mirroredForReverse = mirrored && reversed
        )
        return data to gen
    }

    /** Source offset the RIFE frame at [framePath] shows, for frames generated along [gen]. */
    private fun rifeFrameSource(full: RifeInterpolationData, gen: SpeedAutomation, raw: Long, framePath: String): Long {
        val idx = framePath.substringAfterLast("rife_").removeSuffix(".jpg").toInt()
        val outMs = idx.toLong() * full.outputDurationMs / full.frameCount
        return gen.mapOutputToSourceMs(outMs, raw)
    }

    private val playbackRamp = SpeedAutomation(
        // Playback order for a reversed clip: slow first, fast at the end.
        keyframes = listOf(SpeedKeyframe(0L, 0.5f), SpeedKeyframe(1900L, 0.5f), SpeedKeyframe(2100L, 2f), SpeedKeyframe(4000L, 2f))
    )

    @Test
    fun `reversed RIFE frames show the frame plain playback shows and are smooth where it plays slowly`() {
        val raw = 4000L
        val distinctInSlowSecond = mutableMapOf<Boolean, Int>()
        for (mirrored in listOf(false, true)) {
            val (rife, gen) = rifeFor(playbackRamp, raw, reversed = true, mirrored = mirrored)
            val clip = video(reversed = true, speed = playbackRamp).copy(rifeFrames = rife)
            val st = ProjectState(mainClips = listOf(clip))
            val total = st.effectiveDurationMs(clip, 0L)
            fun path(t: Long) = rife.resolveFramePath(
                ReversePlaybackMath.rifeLookupMs(st, rife, clip.speedAutomation, raw, 0L, t, true)
            )!!
            for (t in listOf(0L, 300L, total / 3, total / 2, total * 2 / 3, total - 50L)) {
                val progress = st.mapOutputToSourceOffsetMs(clip.speedAutomation, raw, 0L, t)
                val shown = ReversePlaybackMath.sourceOffsetMs(progress, raw, true)
                val rifeSrc = rifeFrameSource(rife, gen, raw, path(t))
                assertTrue(abs(rifeSrc - shown) <= 40L, "mirrored=$mirrored t=$t rife shows $rifeSrc, playback shows $shown")
            }
            distinctInSlowSecond[mirrored] = (0 until 60).map { path(it * 1000L / 60L) }.toSet().size
        }
        // Frames generated for the reversed clip put the interpolation in its slow (0.5x) first second.
        assertTrue(distinctInSlowSecond[true]!! >= 55, "mirrored distinct frames ${distinctInSlowSecond[true]}")
        assertTrue(distinctInSlowSecond[true]!! > distinctInSlowSecond[false]!!, "$distinctInSlowSecond")
        // Frames made for the reversed clip, played forwards (clip un-reversed later, or the phone, which
        // plays every clip forwards): looked up by source, so the picture still matches plain playback.
        val (revRife, revGen) = rifeFor(playbackRamp, raw, reversed = true, mirrored = true)
        val fwdClip = video(speed = playbackRamp).copy(rifeFrames = revRife)
        val fwdSt = ProjectState(mainClips = listOf(fwdClip))
        for (t in listOf(0L, 400L, 1500L, 2500L, fwdSt.effectiveDurationMs(fwdClip, 0L) - 50L)) {
            val shown = fwdSt.mapOutputToSourceOffsetMs(playbackRamp, raw, 0L, t)
            val path = revRife.resolveFramePath(ReversePlaybackMath.rifeLookupMs(fwdSt, revRife, playbackRamp, raw, 0L, t, false))!!
            val rifeSrc = rifeFrameSource(revRife, revGen, raw, path)
            assertTrue(abs(rifeSrc - shown) <= 40L, "forward playback of reversed frames t=$t rife $rifeSrc vs shown $shown")
        }
        // Forward clips with forward frames are untouched.
        val (fwdRife, _) = rifeFor(playbackRamp, raw, reversed = false, mirrored = true)
        val fwdState = ProjectState(mainClips = listOf(video(speed = playbackRamp).copy(rifeFrames = fwdRife)))
        assertEquals(777L, ReversePlaybackMath.rifeLookupMs(fwdState, fwdRife, playbackRamp, raw, 0L, 777L, false))
        assertEquals(777L, ReversePlaybackMath.forwardLookupMs(fwdState, playbackRamp, raw, 0L, 777L, false))
    }

    @Test
    fun `cutting a reversed RIFE clip keeps frames that match its direction and drops mismatched ramp frames`() {
        val raw = 4000L
        fun checkParts(state: ProjectState, full: RifeInterpolationData, gen: SpeedAutomation, label: String) {
            var start = 0L
            for (part in state.mainClips) {
                val len = state.effectiveDurationMs(part, start)
                val rife = assertNotNull(part.rifeFrames, "$label part@$start lost RIFE")
                for (t in listOf(20L, len / 2, len - 40L)) {
                    val pr = part.rawTrimDurationMs
                    val progress = state.mapOutputToSourceOffsetMs(part.speedAutomation, pr, start, t)
                    val shownAbs = part.trimStartMs + ReversePlaybackMath.sourceOffsetMs(progress, pr, true)
                    val path = rife.resolveFramePath(
                        ReversePlaybackMath.rifeLookupMs(state, rife, part.speedAutomation, pr, start, t, true)
                    )!!
                    val rifeAbs = rifeFrameSource(full, gen, raw, path)
                    assertTrue(abs(rifeAbs - shownAbs) <= 45L, "$label part@$start t=$t rife $rifeAbs vs shown $shownAbs")
                }
                start += len
            }
        }
        fun split(clip: MainClip, at: (Long) -> Long): SplitOutcome.Success {
            val st = ProjectState(mainClips = listOf(clip), selection = SelectionTarget.MainClipTarget(clip.id))
            return assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = at(st.effectiveDurationMs(clip, 0L)))))
        }

        // Constant speed: old (unmirrored) frames stay valid in both directions.
        val flat = SpeedAutomation(baseSpeed = 0.5f)
        val (flatRife, flatGen) = rifeFor(flat, raw, reversed = true, mirrored = false)
        val flatSplit = split(video(reversed = true, speed = flat).copy(rifeFrames = flatRife)) { it / 4 }
        assertFalse(flatSplit.message.contains("RIFE"))
        checkParts(flatSplit.updatedState, flatRife, flatGen, "flat")

        // Ramp + frames generated for the reversed clip: every part keeps a correct window.
        val (mirRife, mirGen) = rifeFor(playbackRamp, raw, reversed = true, mirrored = true)
        for (frac in listOf(5, 3, 2)) {
            val s = split(video(reversed = true, speed = playbackRamp).copy(rifeFrames = mirRife)) { it / frac }
            assertFalse(s.message.contains("RIFE"))
            checkParts(s.updatedState, mirRife, mirGen, "mirrored 1/$frac")
        }

        // Ramp + frames made before the clip was reversed: no window fits, so the parts drop them and say so.
        val (oldRife, _) = rifeFor(playbackRamp, raw, reversed = true, mirrored = false)
        val oldSplit = split(video(reversed = true, speed = playbackRamp).copy(rifeFrames = oldRife)) { it / 3 }
        assertTrue(oldSplit.updatedState.mainClips.all { it.rifeFrames == null })
        assertTrue(oldSplit.message.contains("RIFE"))

        // A forward clip with the same ramp keeps its frames.
        val (fwdRife, _) = rifeFor(playbackRamp, raw, reversed = false, mirrored = false)
        val fwdSplit = split(video(speed = playbackRamp).copy(rifeFrames = fwdRife)) { 1500L }
        assertTrue(fwdSplit.updatedState.mainClips.all { it.rifeFrames != null })
    }

    @Test
    fun `rife generation curve mirrors a reversed ramp and survives a save`() {
        val mirrored = ReversePlaybackMath.rifeGenerationCurve(playbackRamp, 4000L, true)
        assertEquals(listOf(0L, 1900L, 2100L, 4000L), mirrored.keyframes.map { it.sourceTimeMs })
        assertEquals(listOf(2f, 2f, 0.5f, 0.5f), mirrored.keyframes.map { it.speed })
        assertEquals(playbackRamp, ReversePlaybackMath.rifeGenerationCurve(playbackRamp, 4000L, false))
        val (rife, _) = rifeFor(playbackRamp, 4000L, reversed = true, mirrored = true)
        val clip = video(reversed = true, speed = playbackRamp).copy(rifeFrames = rife)
        val loaded = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(ProjectState(mainClips = listOf(clip))))
        assertEquals(true, loaded.mainClips.single().rifeFrames?.mirroredForReverse)
    }

    @Test
    fun `cutting keeps the tracked zoom at the edges even with a manual zoom boost`() {
        val keys = (0..8).map { i -> ReframeKeyframe(i * 500L, focusX = 0.5f, focusY = 0.5f, zoom = 1.65f) }
        val clip = video().copy(reframe = AutoReframeData(manualZoomBoost = 2f, keyframes = keys))
        val st = ProjectState(mainClips = listOf(clip), selection = SelectionTarget.MainClipTarget(clip.id))
        val split = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = 1200L))).updatedState
        for (part in split.mainClips) {
            assertTrue(part.reframe!!.keyframes.all { abs(it.zoom - 1.65f) < 0.001f }, "${part.reframe!!.keyframes.map { it.zoom }}")
        }
        val rev = video(reversed = true).copy(reframe = AutoReframeData(manualZoomBoost = 2f, keyframes = keys))
        val revSplit = assertIs<SplitOutcome.Success>(
            ClipSplitHelper.splitAtPlayhead(st.copy(mainClips = listOf(rev), selection = SelectionTarget.MainClipTarget(rev.id), playheadMs = 1200L))
        ).updatedState
        for (part in revSplit.mainClips) {
            assertTrue(part.reframe!!.keyframes.all { abs(it.zoom - 1.65f) < 0.001f }, "rev ${part.reframe!!.keyframes.map { it.zoom }}")
        }
    }

    @Test
    fun `splitting while auto-reframe is paused keeps the tracked camera at the cut`() {
        val raw = 4000L
        val keys = (0..8).map { i -> ReframeKeyframe(i * 500L, focusX = i / 8f, focusY = 0.5f, zoom = 1.4f) }
        for (reversed in listOf(false, true)) {
            val clip = video(reversed = reversed).copy(reframe = AutoReframeData(enabled = false, keyframes = keys))
            val st = ProjectState(mainClips = listOf(clip), selection = SelectionTarget.MainClipTarget(clip.id))
            val split = assertIs<SplitOutcome.Success>(ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = 1200L))).updatedState
            val live = clip.reframe!!.copy(enabled = true)
            var start = 0L
            for (part in split.mainClips) {
                val len = split.effectiveDurationMs(part, start)
                val partLive = part.reframe!!.copy(enabled = true)
                for (t in listOf(10L, len - 10L)) {
                    val partPose = partLive.evaluateAt(ReversePlaybackMath.reframeLookupMs(split, part, start, t))
                    val wholePose = live.evaluateAt(ReversePlaybackMath.reframeLookupMs(st, clip, 0L, start + t))
                    assertTrue(abs(partPose.focusX - wholePose.focusX) < 0.03f, "rev=$reversed part@$start t=$t ${partPose.focusX} vs ${wholePose.focusX}")
                    assertTrue(abs(partPose.zoom - wholePose.zoom) < 0.03f, "rev=$reversed zoom ${partPose.zoom} vs ${wholePose.zoom}")
                }
                start += len
            }
        }
    }

    @Test
    fun `reversed RIFE stays on the shown frame with speed keys past the trim and project speed ramps`() {
        val raw = 4000L
        fun maxError(state: ProjectState, clip: MainClip, rife: RifeInterpolationData, gen: SpeedAutomation, clipStart: Long): Long {
            val total = state.effectiveDurationMs(clip, clipStart)
            var worst = 0L
            var t = 0L
            while (t < total - 20L) {
                val progress = state.mapOutputToSourceOffsetMs(clip.speedAutomation, raw, clipStart, t)
                val shown = ReversePlaybackMath.sourceOffsetMs(progress, raw, true)
                val path = rife.resolveFramePath(
                    ReversePlaybackMath.rifeLookupMs(state, rife, clip.speedAutomation, raw, clipStart, t, true)
                )!!
                worst = maxOf(worst, abs(rifeFrameSource(rife, gen, raw, path) - shown))
                t += 37L
            }
            return worst
        }
        // Speed keyframe beyond the 4 s trim (trimming keeps keyframes): it still shapes the speed inside.
        val pastTrim = SpeedAutomation(keyframes = listOf(SpeedKeyframe(0L, 0.5f), SpeedKeyframe(6000L, 2f)))
        val (rifeA, genA) = rifeFor(pastTrim, raw, reversed = true, mirrored = true)
        val clipA = video(sourceDurationMs = 8000L, trimEndMs = raw, reversed = true, speed = pastTrim).copy(rifeFrames = rifeA)
        val stA = ProjectState(mainClips = listOf(clipA))
        assertEquals(stA.effectiveDurationMs(clipA, 0L).toDouble(), rifeA.outputDurationMs.toDouble(), 30.0)
        assertTrue(maxError(stA, clipA, rifeA, genA, 0L) <= 45L, "past-trim keys: ${maxError(stA, clipA, rifeA, genA, 0L)}")

        // Project speed ramp (RIFE generation only sees the project base speed).
        val flat = SpeedAutomation()
        val (rifeB, genB) = rifeFor(flat, raw, reversed = true, mirrored = true)
        val lead = video(id = "lead", sourceDurationMs = 2000L)
        val clipB = video(id = "b", reversed = true, speed = flat).copy(rifeFrames = rifeB)
        val stB = ProjectState(
            mainClips = listOf(lead, clipB),
            projectSpeed = SpeedAutomation(keyframes = listOf(SpeedKeyframe(0L, 1f), SpeedKeyframe(8000L, 2f)))
        )
        val startB = stB.mainClipStartMs(clipB.id)
        assertTrue(maxError(stB, clipB, rifeB, genB, startB) <= 45L, "project ramp: ${maxError(stB, clipB, rifeB, genB, startB)}")
    }
}
