package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.ClipTransition
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MaskShapeType
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayAnimationConfig
import com.edipro.videoeditor.model.OverlayInOutAnimType
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayLoopAnimType
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReversePlaybackMath
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParticleTrackResolverTest {

    private val cw = 360
    private val ch = 640

    private fun near(expected: Double, actual: Double, tol: Double, what: String) {
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected, got $actual (tol $tol)")
    }

    private fun video(
        id: String,
        uri: String = "file:///media/$id.mp4",
        trimStart: Long = 0L,
        trimEnd: Long = 4000L,
        reversed: Boolean = false,
        speed: SpeedAutomation = SpeedAutomation(),
        transform: ClipTransformData = ClipTransformData(),
        transitionOut: ClipTransition? = null,
        reframe: AutoReframeData? = null,
        effect: VideoEffectConfig = VideoEffectConfig(),
        mask: MaskConfig = MaskConfig()
    ) = MainClip(
        id = id, uriString = uri, displayName = id, kind = MediaKind.VIDEO, sourceDurationMs = 20_000L,
        trimStartMs = trimStart, trimEndMs = trimEnd, reversed = reversed, speedAutomation = speed,
        transform = transform, transitionOut = transitionOut, reframe = reframe, videoEffect = effect, mask = mask
    )

    private fun emitter(
        startMs: Long = 0L,
        durationMs: Long = 12_000L,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        scale: Float = 1f,
        rotationDeg: Float = 0f,
        opacity: Float = 1f
    ) = OverlayItem(
        id = "emitter", type = OverlayType.TEXT, displayName = "Partículas", startMs = startMs,
        sourceDurationMs = durationMs, trimEndMs = durationMs,
        offsetX = offsetX, offsetY = offsetY, scale = scale, rotationDeg = rotationDeg, opacity = opacity
    )

    private fun project(
        clips: List<MainClip>,
        overlays: List<OverlayItem> = emptyList(),
        fit: MainClipFitMode = MainClipFitMode.FILL,
        pad: Float = 0f
    ) = ProjectState(
        mainClips = clips,
        overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = overlays)),
        canvasBackground = CanvasBackgroundConfig(fitMode = fit, fitPaddingFraction = pad)
    )

    /** x moves linearly with the media time over [t0, t1], y fixed; size grows from 0.1 to 0.2. */
    private fun linearTrack(
        targetId: String,
        uri: String?,
        t0: Long,
        t1: Long,
        frameW: Int = 360,
        frameH: Int = 640,
        overlay: Boolean = false
    ): ParticleTrackData {
        val pts = (0..20).map { i ->
            val t = t0 + (t1 - t0) * i / 20
            ParticleTrackPoint(t, 0.1f + 0.8f * i / 20f, 0.5f, 0.1f + 0.1f * i / 20f)
        }
        return ParticleTrackData(
            targetClipId = targetId, targetIsOverlay = overlay, targetUri = uri,
            frameWidth = frameW, frameHeight = frameH, referenceSize = 0.1f, points = pts
        )
    }

    private fun expectedX(track: ParticleTrackData, sourceTimeMs: Long, width: Int): Double =
        track.sampleAt(sourceTimeMs)!!.x.toDouble() * width

    @Test
    fun staticPoseWithoutTracking() {
        val item = emitter(offsetX = 0.2f, offsetY = -0.4f, scale = 1.3f, rotationDeg = 15f, opacity = 0.8f)
        val p = ParticleTrackResolver.emitterPoseAt(project(listOf(video("A"))), item, ParticleEmitterConfig(), 500L, cw, ch, true)
        near(216.0, p.x.toDouble(), 1e-4, "x")
        near(192.0, p.y.toDouble(), 1e-4, "y")
        assertEquals(1.3f, p.scale)
        assertEquals(15f, p.rotationDeg)
        assertEquals(0.8f, p.opacity)
        assertTrue(p.visible)
    }

    @Test
    fun trackedPoseFollowsTheObjectWithTheOffsetAsNudge() {
        val clip = video("A")
        val track = linearTrack("A", clip.uriString, 0L, 4000L)
        val item = emitter(offsetX = 0.1f, scale = 1.2f, rotationDeg = 10f)
        val config = ParticleEmitterConfig(tracking = track)
        val st = project(listOf(clip))
        val a = ParticleTrackResolver.resolve(st, item, track, 2000L, cw, ch, true)
        assertNotNull(a)
        near(0.5 * cw, a.x.toDouble(), 1e-3, "anchor x")
        near(0.5 * ch, a.y.toDouble(), 1e-3, "anchor y")
        near(1.5, a.scale.toDouble(), 1e-4, "size factor")
        val p = ParticleTrackResolver.emitterPoseAt(st, item, config, 2000L, cw, ch, true)
        near(0.5 * cw + 0.1 * 0.5 * cw, p.x.toDouble(), 1e-3, "nudged x")
        near(0.5 * ch, p.y.toDouble(), 1e-3, "y")
        near(1.2 * 1.5, p.scale.toDouble(), 1e-4, "scale")
        assertEquals(10f, p.rotationDeg, "no follow rotation")
        // followScale off: only the layer scale.
        val noScale = ParticleEmitterConfig(tracking = track.copy(followScale = false))
        assertEquals(1.2f, ParticleTrackResolver.emitterPoseAt(st, item, noScale, 2000L, cw, ch, true).scale)
        // Disabled tracking: static pose.
        val off = ParticleEmitterConfig(tracking = track.copy(enabled = false))
        near(0.55 * cw, ParticleTrackResolver.emitterPoseAt(st, item, off, 2000L, cw, ch, true).x.toDouble(), 1e-3, "disabled")
    }

    @Test
    fun idMissFallsBackToUriInsideTheTrackedRange() {
        val clip = video("A2", uri = "file:///media/a.mp4")
        val st = project(listOf(clip, video("B", uri = "file:///media/a.mp4", trimStart = 9000L, trimEnd = 12_000L)))
        val item = emitter()
        val byUri = linearTrack("gone", "file:///media/a.mp4", 0L, 4000L)
        val a = ParticleTrackResolver.resolve(st, item, byUri, 1000L, cw, ch, true)
        assertNotNull(a)
        near(expectedX(byUri, 1000L, cw), a.x.toDouble(), 1e-3, "uri fallback")
        // Same media, but the clip shows media times outside the tracked range: not followed.
        assertNull(ParticleTrackResolver.resolve(st, item, byUri, 5000L, cw, ch, true))
        // Unknown uri: not resolvable -> the emitter stays on the clicked spot (the reference sample, x = 0.1, on the
        // target's frame placed plainly), not at the canvas centre.
        val wrong = byUri.copy(targetUri = "file:///media/other.mp4")
        assertNull(ParticleTrackResolver.resolve(st, item, wrong, 1000L, cw, ch, true))
        val p = ParticleTrackResolver.emitterPoseAt(st, item, ParticleEmitterConfig(tracking = wrong), 1000L, cw, ch, true)
        near(0.1 * cw, p.x.toDouble(), 1e-3, "clicked spot")
        near(0.5 * ch, p.y.toDouble(), 1e-3, "clicked spot y")
        // An overlay track never matches a main clip (and vice versa).
        assertNull(ParticleTrackResolver.resolve(st, item, byUri.copy(targetClipId = "A2", targetIsOverlay = true), 1000L, cw, ch, true))
    }

    @Test
    fun reversedAndSpedUpClipsUseTheDecodedMediaTime() {
        val item = emitter()
        // Reversed: local 1000 shows media offset raw - 1000, minus the reverse guard.
        val rev = video("R", trimStart = 1000L, trimEnd = 5000L, reversed = true)
        val revTrack = linearTrack("R", rev.uriString, 1000L, 5000L)
        val stRev = project(listOf(rev))
        val expectedTime = ReversePlaybackMath.frameSampleTimeMs(1000L, 5000L, 4000L - 1000L, true)
        assertEquals(1000L + 3000L - ReversePlaybackMath.REVERSE_FRAME_GUARD_MS, expectedTime)
        near(expectedX(revTrack, expectedTime, cw), ParticleTrackResolver.resolve(stRev, item, revTrack, 1000L, cw, ch, true)!!.x.toDouble(), 1e-3, "reversed")
        assertEquals(expectedTime, ParticleTrackResolver.mainClipSourceTimeMs(stRev, rev, 0L, 1000L))
        // 2x speed: local 1500 shows media time 3000.
        val fast = video("F", trimStart = 0L, trimEnd = 8000L, speed = SpeedAutomation(baseSpeed = 2f))
        val fastTrack = linearTrack("F", fast.uriString, 0L, 8000L)
        val stFast = project(listOf(fast))
        assertEquals(3000L, ParticleTrackResolver.mainClipSourceTimeMs(stFast, fast, 0L, 1500L))
        near(expectedX(fastTrack, 3000L, cw), ParticleTrackResolver.resolve(stFast, item, fastTrack, 1500L, cw, ch, true)!!.x.toDouble(), 1e-3, "2x")
        // Second clip on the track: its local time starts at its own start.
        val st2 = project(listOf(video("first", trimEnd = 2000L), fast))
        near(expectedX(fastTrack, 3000L, cw), ParticleTrackResolver.resolve(st2, item, fastTrack, 3500L, cw, ch, true)!!.x.toDouble(), 1e-3, "2x second clip")
    }

    @Test
    fun placementFollowsFitCropTurnsPoseAndShake() {
        val transform = ClipTransformData(
            flipVertical = true, rotateQuarterTurns = 3, crop = CropRectConfig(0.1f, 0.2f, 0.85f, 0.9f),
            baseOffsetX = -0.1f, baseOffsetY = 0.12f, baseScale = 1.3f, baseRotationDeg = -17f
        )
        val shake = VideoEffectConfig(VideoEffectType.CAMERA_SHAKE, 0.7f, 1f)
        val clip = video("C", transform = transform, effect = shake)
        val st = project(listOf(clip), fit = MainClipFitMode.FIT, pad = 0.05f)
        val track = ParticleTrackData(
            targetClipId = "C", targetUri = clip.uriString, frameWidth = 640, frameHeight = 360,
            points = listOf(ParticleTrackPoint(0L, 0.42f, 0.61f, 0.1f), ParticleTrackPoint(4000L, 0.42f, 0.61f, 0.1f))
        )
        val a = ParticleTrackResolver.resolve(st, emitter(), track, 1234L, cw, ch, true)
        assertNotNull(a)
        val expected = ClipPlacementMath.mainClip(
            640, 360, cw, ch, clip.evaluateTransformAt(1234L), null, MainClipFitMode.FIT, 0.05f, true,
            ClipPlacementMath.cameraShakeTransform(shake, 1234L)
        ).canvasPxOfSourceUv(0.42, 0.61)
        near(expected.first, a.x.toDouble(), 1e-3, "x")
        near(expected.second, a.y.toDouble(), 1e-3, "y")
        // Auto-Reframe wins over FIT.
        val rfClip = video("RF", reframe = AutoReframeData(keyframes = listOf(ReframeKeyframe(0L, 0.35f, 0.6f, 1.2f))))
        val rfTrack = track.copy(targetClipId = "RF", targetUri = rfClip.uriString)
        val rf = ParticleTrackResolver.resolve(project(listOf(rfClip), fit = MainClipFitMode.FIT, pad = 0.2f), emitter(), rfTrack, 0L, cw, ch, true)!!
        val rfExpected = ClipPlacementMath.mainClip(
            640, 360, cw, ch, rfClip.evaluateTransformAt(0L), rfClip.reframe!!.evaluateAt(0L), MainClipFitMode.FIT, 0.2f, true
        ).canvasPxOfSourceUv(0.42, 0.61)
        near(rfExpected.first, rf.x.toDouble(), 1e-3, "reframe x")
    }

    @Test
    fun overlayTargetUsesTheOverlayPlacement() {
        val anim = OverlayAnimationConfig(inType = OverlayInOutAnimType.FLIP_3D, inDurationMs = 1000L, loopType = OverlayLoopAnimType.SWING)
        val ov = OverlayItem(
            id = "ov", type = OverlayType.VIDEO, uriString = "file:///media/ov.mp4", displayName = "ov", startMs = 1000L,
            sourceDurationMs = 10_000L, trimStartMs = 2000L, trimEndMs = 6000L,
            transform = ClipTransformData(flipHorizontal = true, rotateQuarterTurns = 1, baseOffsetX = 0.3f, baseScale = 0.9f, baseRotationDeg = -40f),
            animation = anim
        )
        val st = project(listOf(video("A", trimEnd = 8000L)), overlays = listOf(ov))
        val track = linearTrack("ov", ov.uriString, 2000L, 6000L, 640, 360, overlay = true)
        val t = 1350L
        val a = ParticleTrackResolver.resolve(st, emitter(), track, t, cw, ch, true)
        assertNotNull(a)
        val local = t - ov.startMs
        val srcTime = ParticleTrackResolver.overlaySourceTimeMs(st, ov, local)
        assertEquals(2000L + local, srcTime)
        val placement = ParticleTrackResolver.overlayPlacement(st, ov, local, 640, 360, cw, ch, true)
        val s = track.sampleAt(srcTime)!!
        val e = placement.canvasPxOfSourceUv(s.x.toDouble(), s.y.toDouble())
        near(e.first, a.x.toDouble(), 1e-3, "overlay x")
        near(e.second, a.y.toDouble(), 1e-3, "overlay y")
        // Before the overlay starts it is not on screen.
        assertNull(ParticleTrackResolver.resolve(st, emitter(), track, 500L, cw, ch, true))
    }

    @Test
    fun overlayFadingInIsFollowedFromItsFirstFrame() {
        val ov = OverlayItem(
            id = "ov", type = OverlayType.VIDEO, uriString = "file:///media/ov.mp4", displayName = "ov", startMs = 1000L,
            sourceDurationMs = 10_000L, trimStartMs = 2000L, trimEndMs = 6000L, videoFadeInMs = 800L,
            offsetX = -0.3f, offsetY = 0.2f,
            animation = OverlayAnimationConfig(inType = OverlayInOutAnimType.FADE, inDurationMs = 600L)
        )
        val st = project(listOf(video("A", trimEnd = 8000L)), overlays = listOf(ov))
        // The renderer skips the layer on its first frame (alpha 0), but the layer is appearing there.
        val first = ParticleTrackResolver.overlayPlacement(st, ov, 0L, 640, 360, cw, ch, true)
        assertFalse(first.visible)
        val track = linearTrack("ov", ov.uriString, 2000L, 6000L, 640, 360, overlay = true)
        val item = emitter(startMs = 1000L)
        val a = ParticleTrackResolver.resolve(st, item, track, 1000L, cw, ch, true)
        assertNotNull(a)
        val s = track.sampleAt(2000L)!!
        val e = first.canvasPxOfSourceUv(s.x.toDouble(), s.y.toDouble())
        near(e.first, a.x.toDouble(), 1e-3, "x on the first frame")
        near(e.second, a.y.toDouble(), 1e-3, "y on the first frame")
        // Prewarm (before the layer starts) uses the layer's first frame, not the canvas centre.
        val pose = ParticleTrackResolver.emitterPoseAt(st, item, ParticleEmitterConfig(tracking = track), -400L, cw, ch, true)
        near(e.first, pose.x.toDouble(), 1e-3, "prewarm x")
        near(e.second, pose.y.toDouble(), 1e-3, "prewarm y")
        // A layer hidden by its own opacity is not on screen.
        val hidden = ov.copy(transform = ClipTransformData(baseOpacity = 0f))
        val stHidden = project(listOf(video("A", trimEnd = 8000L)), overlays = listOf(hidden))
        assertNull(ParticleTrackResolver.resolve(stHidden, item, track, 1500L, cw, ch, true))
    }

    @Test
    fun targetOffScreenHoldsTheLastOnScreenPose() {
        val a = video("A")
        val b = video("B", trimEnd = 4000L)
        val st = project(listOf(a, b))
        val track = linearTrack("A", a.uriString, 0L, 4000L)
        val item = emitter(offsetX = -0.5f)
        val config = ParticleEmitterConfig(tracking = track)
        assertNull(ParticleTrackResolver.resolve(st, item, track, 5000L, cw, ch, true))
        // Clip A ended at 4000: the emitter waits where the object was on A's last frame (not at the canvas centre).
        val last = assertNotNull(ParticleTrackResolver.resolve(st, item, track, 3999L, cw, ch, true))
        near(last.x - 0.25 * cw, ParticleTrackResolver.emitterPoseAt(st, item, config, 5000L, cw, ch, true).x.toDouble(), 1e-3, "held")
        near(last.y.toDouble(), ParticleTrackResolver.emitterPoseAt(st, item, config, 7000L, cw, ch, true).y.toDouble(), 1e-3, "held y")
        // A hidden (zero opacity) clip is not on screen either.
        val hidden = project(listOf(video("A", transform = ClipTransformData(baseOpacity = 0f))))
        assertNull(ParticleTrackResolver.resolve(hidden, item, track, 1000L, cw, ch, true))
    }

    @Test
    fun followRotationAddsTheTurnSinceTheReferenceSample() {
        val pts = listOf(
            ParticleTrackPoint(0L, 0.5f, 0.5f, 0.12f, angleDeg = 0f),
            ParticleTrackPoint(1000L, 0.5f, 0.5f, 0.1f, angleDeg = 10f), // the clicked sample (size == referenceSize)
            ParticleTrackPoint(2000L, 0.5f, 0.5f, 0.13f, angleDeg = 40f),
            ParticleTrackPoint(3000L, 0.5f, 0.5f, 0.14f, angleDeg = 175f),
            ParticleTrackPoint(4000L, 0.5f, 0.5f, 0.15f, angleDeg = -170f)
        )
        val track = ParticleTrackData(
            targetClipId = "A", frameWidth = 360, frameHeight = 640, referenceSize = 0.1f, points = pts, followRotation = true
        )
        assertEquals(1, ParticleTrackResolver.referenceSampleIndex(track))
        assertEquals(10f, ParticleTrackResolver.referenceAngleDeg(track))
        val item = emitter(rotationDeg = 5f)
        val st = project(listOf(video("A")))
        val config = ParticleEmitterConfig(tracking = track)
        near(5.0 + 30.0, ParticleTrackResolver.emitterPoseAt(st, item, config, 2000L, cw, ch, true).rotationDeg.toDouble(), 1e-3, "turn")
        near(5.0 + 165.0, ParticleTrackResolver.emitterPoseAt(st, item, config, 3000L, cw, ch, true).rotationDeg.toDouble(), 1e-3, "turn 165")
        val wrapped = ParticleTrackResolver.emitterPoseAt(st, item, config, 4000L, cw, ch, true).rotationDeg - 5f
        near(180.0, abs(wrapped).toDouble(), 1e-3, "-170 - 10 wraps to 180")
        // A mirrored clip turns the other way on screen.
        val mirrored = project(listOf(video("A", transform = ClipTransformData(flipHorizontal = true))))
        near(5.0 - 30.0, ParticleTrackResolver.emitterPoseAt(mirrored, item, config, 2000L, cw, ch, true).rotationDeg.toDouble(), 1e-3, "mirrored turn")
    }

    @Test
    fun prewarmFollowsTheObjectBeforeTheItemStarts() {
        val clip = video("A")
        val track = linearTrack("A", clip.uriString, 0L, 4000L)
        val st = project(listOf(clip))
        val item = emitter(startMs = 1000L)
        val config = ParticleEmitterConfig(tracking = track)
        val p = ParticleTrackResolver.emitterPoseAt(st, item, config, -500L, cw, ch, true)
        near(expectedX(track, 500L, cw), p.x.toDouble(), 1e-3, "earlier position")
        // Before the target exists, the pose at the item start is used.
        val late = project(listOf(video("gap", uri = "file:///media/gap.mp4", trimEnd = 1000L), clip))
        val p2 = ParticleTrackResolver.emitterPoseAt(late, item, config, -600L, cw, ch, true)
        near(expectedX(track, 0L, cw), p2.x.toDouble(), 1e-3, "pose at the item start")
    }

    @Test
    fun transitionsUseTheClampedLocalTimes() {
        val a = video("A", transitionOut = ClipTransition(ClipTransitionType.DISSOLVE, 1000L))
        val b = video("B", trimStart = 500L, trimEnd = 4500L)
        val st = project(listOf(a, b))
        val trackB = linearTrack("B", b.uriString, 500L, 4500L)
        // 300 ms before the cut, B is already drawn at its first frame.
        val atB = ParticleTrackResolver.resolve(st, emitter(), trackB, 3700L, cw, ch, true)
        assertNotNull(atB)
        near(expectedX(trackB, 500L, cw), atB.x.toDouble(), 1e-3, "B at its first frame")
        // After the cut, A is held at its last frame until the window ends.
        val trackA = linearTrack("A", a.uriString, 0L, 4000L)
        val atA = ParticleTrackResolver.resolve(st, emitter(), trackA, 4300L, cw, ch, true)
        assertNotNull(atA)
        near(expectedX(trackA, 3999L, cw), atA.x.toDouble(), 1e-2, "A held at its last frame")
        assertNull(ParticleTrackResolver.resolve(st, emitter(), trackA, 4600L, cw, ch, true))
    }

    // ------------------------------------------------------------------------------------------------
    // Pick
    // ------------------------------------------------------------------------------------------------

    private fun roundTrip(st: ProjectState, t: Long, x: Float, y: Float, sizes: Map<String, Pair<Int, Int>>, expectId: String) {
        val picked = ParticleTrackResolver.pickTarget(st, t, x, y, cw, ch, true) { sizes[it] }
        assertNotNull(picked, "pick at ($x, $y)")
        assertEquals(expectId, picked.clipId)
        val dims = sizes[picked.clipId] ?: (cw to ch)
        val track = ParticleTrackData(
            targetClipId = picked.clipId, targetIsOverlay = picked.isOverlay, targetUri = picked.uri,
            frameWidth = dims.first, frameHeight = dims.second,
            points = listOf(ParticleTrackPoint(picked.sourceTimeMs, picked.sourceU, picked.sourceV, 0.1f))
        )
        val a = ParticleTrackResolver.resolve(st, emitter(), track, t, cw, ch, true)
        assertNotNull(a, "resolve after pick")
        assertTrue(hypot(a.x - x.toDouble(), a.y - y.toDouble()) <= 0.5, "round trip ($x, $y) -> (${a.x}, ${a.y})")
    }

    @Test
    fun pickThenResolveRoundTrips() {
        val sizes = mapOf("M" to (640 to 360), "R" to (1280 to 720), "ov" to (400 to 600), "B" to (640 to 360))
        // Main clip: FIT with padding, crop, flip, turn, pose.
        val m = video(
            "M", transform = ClipTransformData(
                flipVertical = true, rotateQuarterTurns = 3, crop = CropRectConfig(0.1f, 0.2f, 0.85f, 0.9f),
                baseOffsetX = -0.1f, baseOffsetY = 0.12f, baseScale = 1.3f, baseRotationDeg = -17f
            )
        )
        val st1 = project(listOf(m), fit = MainClipFitMode.FIT, pad = 0.05f)
        for ((x, y) in listOf(180f to 320f, 150f to 260f, 210f to 400f)) roundTrip(st1, 1500L, x, y, sizes, "M")
        // Reversed, sped-up clip with Auto-Reframe and camera shake.
        val r = video(
            "R", trimStart = 2000L, trimEnd = 10_000L, reversed = true, speed = SpeedAutomation(baseSpeed = 1.5f),
            reframe = AutoReframeData(keyframes = listOf(ReframeKeyframe(0L, 0.3f, 0.5f, 1.1f), ReframeKeyframe(3000L, 0.6f, 0.4f, 1.4f))),
            effect = VideoEffectConfig(VideoEffectType.CAMERA_SHAKE, 0.6f, 1f)
        )
        val st2 = project(listOf(r))
        for ((x, y) in listOf(100f to 200f, 250f to 500f)) roundTrip(st2, 2200L, x, y, sizes, "R")
        // Overlay with flip, turn, crop and an animation above the main clip.
        val ov = OverlayItem(
            id = "ov", type = OverlayType.IMAGE, uriString = "file:///media/ov.png", displayName = "ov", startMs = 0L,
            sourceDurationMs = 5000L, trimEndMs = 5000L,
            transform = ClipTransformData(
                flipHorizontal = true, rotateQuarterTurns = 1, crop = CropRectConfig(0.05f, 0.1f, 0.9f, 0.95f),
                baseOffsetX = 0.2f, baseScale = 1.4f, baseRotationDeg = -25f
            ),
            animation = OverlayAnimationConfig(inType = OverlayInOutAnimType.FLIP_3D, inDurationMs = 1000L, loopType = OverlayLoopAnimType.SWING)
        )
        val st3 = project(listOf(video("B")), overlays = listOf(ov))
        val placement = ParticleTrackResolver.overlayPlacement(st3, ov, 350L, 400, 600, cw, ch, true)
        val (ox, oy) = placement.canvasPxOfSourceUv(0.4, 0.5)
        roundTrip(st3, 350L, ox.toFloat(), oy.toFloat(), sizes, "ov")
        // Outside the overlay the main clip is picked.
        roundTrip(st3, 350L, 10f, 630f, sizes, "B")
    }

    @Test
    fun pickSkipsMaskedOutAndHiddenMedia() {
        val ov = OverlayItem(
            id = "ov", type = OverlayType.IMAGE, uriString = "file:///media/ov.png", displayName = "ov", startMs = 0L,
            sourceDurationMs = 5000L, trimEndMs = 5000L,
            mask = MaskConfig(shape = MaskShapeType.CIRCLE, centerX = 0.5f, centerY = 0.5f, scaleX = 0.2f, scaleY = 0.2f, feather = 0f)
        )
        val sizes = mapOf("ov" to (400 to 400))
        val st = project(listOf(video("B")), overlays = listOf(ov))
        // Centre of the overlay: inside the circle mask.
        assertEquals("ov", ParticleTrackResolver.pickTarget(st, 100L, 180f, 320f, cw, ch, true) { sizes[it] }?.clipId)
        // Corner of the overlay box (the box is 162 px wide around the centre): masked out -> main clip.
        assertEquals("B", ParticleTrackResolver.pickTarget(st, 100L, 180f - 75f, 320f - 75f, cw, ch, true) { sizes[it] }?.clipId)
        // Canvas letterbox (FIT) outside the main picture: nothing.
        val fit = project(listOf(video("B")), fit = MainClipFitMode.FIT)
        assertNull(ParticleTrackResolver.pickTarget(fit, 100L, 180f, 10f, cw, ch, true) { 640 to 360 })
        // Nothing on screen.
        assertNull(ParticleTrackResolver.pickTarget(project(emptyList()), 0L, 10f, 10f, cw, ch, true) { null })
        // Unknown source size falls back to the canvas aspect (same-aspect FILL: canvas uv == source uv).
        val p = ParticleTrackResolver.pickTarget(project(listOf(video("B"))), 100L, 90f, 480f, cw, ch, true) { null }
        assertNotNull(p)
        near(0.25, p.sourceU.toDouble(), 1e-6, "u")
        near(0.75, p.sourceV.toDouble(), 1e-6, "v")
        assertEquals(100L, p.sourceTimeMs)
        assertEquals(0L, p.trimStartMs)
        assertEquals(4000L, p.trimEndMs)
    }
}
