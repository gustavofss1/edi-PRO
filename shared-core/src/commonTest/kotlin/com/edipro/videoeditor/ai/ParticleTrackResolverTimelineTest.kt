package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.ClipTransition
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayAnimationConfig
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayLoopAnimType
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SpeedKeyframe
import com.edipro.videoeditor.model.TransformEasing
import com.edipro.videoeditor.model.TransformKeyframe
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * The resolver's timeline index against the ProjectState functions it replaces, transitions (resolve and pick),
 * seeing through overlays, the clip's own zoom and turn with follow scale/rotation, the android time base, the pose
 * memo and the cost of the per-particle callbacks.
 */
class ParticleTrackResolverTimelineTest {

    private val cw = 360
    private val ch = 640

    private fun near(expected: Double, actual: Double, tol: Double, what: String) {
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected, got $actual (tol $tol)")
    }

    private fun video(
        id: String,
        trimStart: Long = 0L,
        trimEnd: Long = 4000L,
        reversed: Boolean = false,
        speed: SpeedAutomation = SpeedAutomation(),
        transform: ClipTransformData = ClipTransformData(),
        transitionOut: ClipTransition? = null,
        reframe: AutoReframeData? = null
    ) = MainClip(
        id = id, uriString = "file:///media/$id.mp4", displayName = id, kind = MediaKind.VIDEO, sourceDurationMs = 20_000L,
        trimStartMs = trimStart, trimEndMs = trimEnd, reversed = reversed, speedAutomation = speed, transform = transform,
        transitionOut = transitionOut, reframe = reframe
    )

    private fun image(id: String, durationMs: Long, transitionOut: ClipTransition? = null) = MainClip(
        id = id, uriString = "file:///media/$id.png", displayName = id, kind = MediaKind.IMAGE, sourceDurationMs = durationMs,
        trimEndMs = durationMs, transitionOut = transitionOut
    )

    private fun emitter(startMs: Long = 0L, rotationDeg: Float = 0f) = OverlayItem(
        id = "emitter", type = OverlayType.TEXT, displayName = "Partículas", startMs = startMs,
        sourceDurationMs = 600_000L, trimEndMs = 600_000L, rotationDeg = rotationDeg
    )

    private fun project(
        clips: List<MainClip>,
        overlays: List<OverlayItem> = emptyList(),
        fit: MainClipFitMode = MainClipFitMode.FILL,
        projectSpeed: SpeedAutomation = SpeedAutomation()
    ) = ProjectState(
        mainClips = clips,
        overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = overlays)),
        canvasBackground = CanvasBackgroundConfig(fitMode = fit),
        projectSpeed = projectSpeed
    )

    private fun pointTrack(
        targetId: String,
        u: Float,
        v: Float,
        t0: Long = 0L,
        t1: Long = 20_000L,
        overlay: Boolean = false,
        followScale: Boolean = true,
        followRotation: Boolean = false,
        frameW: Int = cw,
        frameH: Int = ch
    ) = ParticleTrackData(
        targetClipId = targetId, targetIsOverlay = overlay, frameWidth = frameW, frameHeight = frameH, referenceSize = 0.1f,
        points = listOf(ParticleTrackPoint(t0, u, v, 0.1f), ParticleTrackPoint(t1, u, v, 0.1f)),
        followScale = followScale, followRotation = followRotation
    )

    private val ramp = SpeedAutomation(keyframes = listOf(SpeedKeyframe(0L, 0.6f), SpeedKeyframe(2500L, 1.9f)))

    private val projectSpeeds = listOf(
        SpeedAutomation(),
        SpeedAutomation(baseSpeed = 1.3f),
        SpeedAutomation(keyframes = listOf(SpeedKeyframe(0L, 0.7f), SpeedKeyframe(6000L, 1.6f)))
    )

    private fun timelineProject(projectSpeed: SpeedAutomation): ProjectState {
        val clips = listOf(
            video("a", trimEnd = 3000L, speed = ramp, transitionOut = ClipTransition(ClipTransitionType.DISSOLVE, 2000L)),
            // A short clip between two long transitions: their windows overlap (the first one wins).
            video("b", trimStart = 200L, trimEnd = 700L, transitionOut = ClipTransition(ClipTransitionType.PUSH_LEFT, 2000L)),
            image("c", 1200L, transitionOut = ClipTransition(ClipTransitionType.FLIP_3D, 600L)),
            video("d", trimEnd = 2500L, speed = SpeedAutomation(baseSpeed = 2f), transitionOut = ClipTransition(ClipTransitionType.NONE, 800L)),
            video("e", trimEnd = 2000L, reversed = true, transitionOut = ClipTransition(ClipTransitionType.DISSOLVE, 50L)),
            video("f", trimEnd = 1500L, speed = ramp)
        )
        val overlays = listOf(
            OverlayItem(id = "o1", type = OverlayType.VIDEO, uriString = "file:///media/o1.mp4", displayName = "o1", startMs = 500L,
                sourceDurationMs = 9000L, trimStartMs = 1000L, trimEndMs = 4000L, speedAutomation = ramp),
            OverlayItem(id = "o2", type = OverlayType.IMAGE, uriString = "file:///media/o2.png", displayName = "o2", startMs = 2500L,
                sourceDurationMs = 3000L, trimEndMs = 3000L),
            OverlayItem(id = "o3", type = OverlayType.TEXT, displayName = "o3", startMs = 0L, sourceDurationMs = 1500L, trimEndMs = 1500L)
        )
        val hidden = OverlayTrack(
            id = "t2", name = "Camada 2", isVisible = false,
            items = listOf(OverlayItem(id = "h", type = OverlayType.IMAGE, uriString = "file:///media/h.png", displayName = "h", startMs = 0L))
        )
        return ProjectState(
            mainClips = clips,
            overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = overlays), hidden),
            projectSpeed = projectSpeed
        )
    }

    // ------------------------------------------------------------------------------------------------
    // Timeline index
    // ------------------------------------------------------------------------------------------------

    @Test
    fun timelineIndexMatchesTheProjectFunctions() {
        for (speed in projectSpeeds) {
            val st = timelineProject(speed)
            val end = st.totalDurationMs()
            // b is short, so the b->c window starts 10 ms after the cut a|b, inside the a->b window (which is shown).
            val bcWindowStart = st.mainClipStartMs("b") + 10L
            var overlapSeen = false
            for (t in -3L..end + 3L) {
                assertEquals(st.activeMainClipAt(t), ParticleTrackResolver.indexedMainClipAt(st, t), "main clip at $t")
                val tr = st.activeTransitionAt(t)
                val got = ParticleTrackResolver.indexedTransitionAt(st, t)
                assertEquals(tr?.fromClipIndex, got?.first, "transition at $t")
                if (tr != null) assertEquals(tr.progress, got!!.second, "progress at $t")
                if (tr?.fromClipIndex == 0 && t >= bcWindowStart) overlapSeen = true
                assertEquals(st.activeOverlaysAt(t).map { it.second }, ParticleTrackResolver.indexedOverlaysAt(st, t), "overlays at $t")
            }
            assertTrue(overlapSeen, "the overlapping windows were exercised")
        }
    }

    @Test
    fun timelineIndexMatchesWithTheShortestClips() {
        // Clips at the 40 ms minimum (fast videos and a still) between transitions: each window reaches 30 ms either
        // side of its cut, so it overlaps the next one for 20 ms.
        val raws = listOf(120L, 48L, 40L, 44L, 40L, 52L, 40L, 160L)
        val clips = raws.mapIndexed { i, raw ->
            val out = if (i < raws.lastIndex) ClipTransition(ClipTransitionType.DISSOLVE, 400L) else null
            if (i == 4) image("s$i", raw, transitionOut = out)
            else video("s$i", trimEnd = raw, speed = SpeedAutomation(baseSpeed = 4f), transitionOut = out)
        }
        val st = project(clips)
        val starts = clips.map { st.mainClipStartMs(it.id) }
        val durations = clips.mapIndexed { i, c -> st.effectiveDurationMs(c, starts[i]) }
        assertTrue(durations.count { it == 40L } >= 6, "shortest clips: $durations")
        // Start of the window around the cut after clip j (ProjectState.activeTransitionAt).
        fun windowStart(j: Int): Long {
            val half = 200L.coerceAtMost((minOf(durations[j], durations[j + 1]) - 10L).coerceAtLeast(10L)).coerceAtLeast(10L)
            return (starts[j + 1] - half).coerceAtLeast(0L)
        }
        var overlaps = 0
        for (t in -2L..st.totalDurationMs() + 2L) {
            assertEquals(st.activeMainClipAt(t), ParticleTrackResolver.indexedMainClipAt(st, t), "main clip at $t")
            val tr = st.activeTransitionAt(t)
            val got = ParticleTrackResolver.indexedTransitionAt(st, t)
            assertEquals(tr?.fromClipIndex, got?.first, "transition at $t")
            if (tr != null) assertEquals(tr.progress, got!!.second, "progress at $t")
            if (tr != null && tr.fromClipIndex + 1 < raws.lastIndex && windowStart(tr.fromClipIndex + 1) <= t) overlaps++
        }
        assertTrue(overlaps >= 10, "instants inside two windows: $overlaps")
    }

    @Test
    fun speedCurvesMatchMapOutputToSourceOffsetMs() {
        for (speed in projectSpeeds) {
            val st = timelineProject(speed)
            var start = 0L
            for ((i, clip) in st.mainClips.withIndex()) {
                val dur = st.effectiveDurationMs(clip, start)
                for (local in -5L..dur + 60L) {
                    assertEquals(
                        st.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, start, local),
                        ParticleTrackResolver.indexedMainSourceOffsetMs(st, i, local),
                        "clip ${clip.id} at $local (project speed $speed)"
                    )
                }
                start += dur
            }
            val o1 = st.overlayTracks[0].items[0]
            for (local in -5L..st.effectiveDurationMs(o1) + 60L) {
                assertEquals(
                    st.mapOutputToSourceOffsetMs(o1.speedAutomation, o1.rawTrimDurationMs, o1.startMs, local),
                    ParticleTrackResolver.indexedOverlaySourceOffsetMs(st, 0, local),
                    "overlay at $local"
                )
            }
            // And the media times the resolver reports are the decoder's.
            val e = st.mainClips[4]
            val eStart = st.mainClipStartMs("e")
            val track = ParticleTrackData(
                targetClipId = "e", frameWidth = cw, frameHeight = ch,
                points = (0..40).map { ParticleTrackPoint(it * 50L, 0.1f + it * 0.02f, 0.5f, 0.1f) }
            )
            for (local in listOf(0L, 333L, 900L, 1500L)) {
                val srcT = ParticleTrackResolver.mainClipSourceTimeMs(st, e, eStart, local)
                val a = ParticleTrackResolver.resolve(st, emitter(), track, eStart + local, cw, ch, true)
                if (a != null) near(track.sampleAt(srcT)!!.x * cw.toDouble(), a.x.toDouble(), 1e-3, "reversed clip e at $local")
            }
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Transitions
    // ------------------------------------------------------------------------------------------------

    private fun transitionProject(type: ClipTransitionType): ProjectState = project(
        listOf(
            video("A", transitionOut = ClipTransition(type, 1000L), transform = ClipTransformData(baseScale = 1.1f, baseRotationDeg = 5f)),
            video("B", trimStart = 500L, trimEnd = 4500L)
        )
    )

    @Test
    fun resolveFollowsTheTransitionMoves() {
        val types = listOf(
            ClipTransitionType.PUSH_LEFT, ClipTransitionType.SLIDE_UP, ClipTransitionType.ZOOM_IN, ClipTransitionType.SPIN,
            ClipTransitionType.FLIP_3D, ClipTransitionType.BLINDS, ClipTransitionType.SPLIT_REVEAL, ClipTransitionType.CROSS_ZOOM,
            ClipTransitionType.WHIP_RIGHT, ClipTransitionType.SHAKE_CUT, ClipTransitionType.FADE_BLACK, ClipTransitionType.GLITCH_RGB
        )
        val (u, v) = 0.4f to 0.55f
        for (type in types) {
            val st = transitionProject(type)
            val a = st.mainClips[0]
            val b = st.mainClips[1]
            for (t in listOf(3600L, 3850L, 4000L, 4150L, 4400L)) {
                val progress = st.activeTransitionAt(t)!!.progress
                val frames = ClipPlacementMath.transitionFrames(type, progress, cw, ch, true)
                for ((clip, incoming) in listOf(a to false, b to true)) {
                    val start = if (incoming) 4000L else 0L
                    val local = (t - start).coerceIn(0L, 3999L)
                    val placement = ParticleTrackResolver.mainClipPlacement(st, clip, start, local, cw, ch, cw, ch, true)
                    val frame = frames.frame(incoming)
                    val anchor = ParticleTrackResolver.resolve(st, emitter(), pointTrack(clip.id, u, v), t, cw, ch, true)
                    if (!frame.drawn) {
                        assertNull(anchor, "$type t=$t ${clip.id}: not drawn -> not on screen")
                        continue
                    }
                    assertNotNull(anchor, "$type t=$t ${clip.id}")
                    val p = placement.canvasPxOfSourceUv(u.toDouble(), v.toDouble())
                    val (ex, ey) = frame.map(p.first, p.second)
                    near(ex, anchor.x.toDouble(), 1e-3, "$type t=$t ${clip.id} x")
                    near(ey, anchor.y.toDouble(), 1e-3, "$type t=$t ${clip.id} y")
                }
            }
        }
    }

    @Test
    fun transitionZoomAndSpinReachTheEmitter() {
        // Zoom in: the outgoing clip grows by 1 + 0.55 t; the emitter with follow scale grows with it.
        val st = transitionProject(ClipTransitionType.ZOOM_IN)
        val t = 3700L
        val progress = st.activeTransitionAt(t)!!.progress
        val zoom = 1.0 + progress * 2f * 0.55
        val a = ParticleTrackResolver.resolve(st, emitter(), pointTrack("A", 0.5f, 0.5f), t, cw, ch, true)!!
        near(zoom, a.scale.toDouble(), 1e-4, "zoom-in factor")
        assertEquals(1f, ParticleTrackResolver.resolve(st, emitter(), pointTrack("A", 0.5f, 0.5f, followScale = false), t, cw, ch, true)!!.scale)
        // Spin: the outgoing clip turns by 90 t (eased); the emitter with follow rotation turns with it.
        val spin = transitionProject(ClipTransitionType.SPIN)
        val ps = spin.activeTransitionAt(t)!!.progress
        val turn = com.edipro.videoeditor.model.MotionMath.easeInOutCubic(ps * 2f) * 90.0
        val config = ParticleEmitterConfig(tracking = pointTrack("A", 0.5f, 0.5f, followRotation = true))
        val pose = ParticleTrackResolver.emitterPoseAt(spin, emitter(rotationDeg = 3f), config, t, cw, ch, true)
        near(3.0 + turn, pose.rotationDeg.toDouble(), 1e-3, "spin turn")
    }

    private fun pickAt(st: ProjectState, t: Long, x: Float, y: Float) =
        ParticleTrackResolver.pickTarget(st, t, x, y, cw, ch, true) { null }

    @Test
    fun pickDuringTransitionsFindsTheClipShownThere() {
        // Push at the cut: A pushed half out to the left, B half in from the right (same aspect, FILL: uv = frame px / size).
        val push = project(listOf(video("A", transitionOut = ClipTransition(ClipTransitionType.PUSH_LEFT, 1000L)), video("B")))
        val left = pickAt(push, 4000L, 60f, 320f)
        assertEquals("A", left?.clipId)
        near((60.0 + 180.0) / cw, left!!.sourceU.toDouble(), 1e-5, "A u")
        val right = pickAt(push, 4000L, 300f, 320f)
        assertEquals("B", right?.clipId)
        near((300.0 - 180.0) / cw, right!!.sourceU.toDouble(), 1e-5, "B u")
        // Wipe: B left of the edge, A right of it.
        val wipe = project(listOf(video("A", transitionOut = ClipTransition(ClipTransitionType.WIPE_LEFT, 1000L)), video("B")))
        assertEquals("B", pickAt(wipe, 4000L, 170f, 320f)?.clipId)
        assertEquals("A", pickAt(wipe, 4000L, 190f, 320f)?.clipId)
        // Fade to black at its darkest: nothing to pick; a dissolve early on: mostly A.
        val fade = project(listOf(video("A", transitionOut = ClipTransition(ClipTransitionType.FADE_BLACK, 1000L)), video("B")))
        assertNull(pickAt(fade, 4000L, 100f, 100f))
        val dissolve = project(listOf(video("A", transitionOut = ClipTransition(ClipTransitionType.DISSOLVE, 1000L)), video("B")))
        assertEquals("A", pickAt(dissolve, 3700L, 100f, 100f)?.clipId)
        assertEquals("B", pickAt(dissolve, 4300L, 100f, 100f)?.clipId)
        // Flip: inside the turning card the clip on it, outside it nothing.
        val flip = project(listOf(video("A", transitionOut = ClipTransition(ClipTransitionType.FLIP_3D, 1000L)), video("B")))
        assertEquals("A", pickAt(flip, 3800L, 180f, 320f)?.clipId)
        assertNull(pickAt(flip, 3800L, 2f, 320f))
        // Round trips through the moves and slices: pick, then resolve the picked spot back to the click.
        var roundTrips = 0
        for (type in listOf(
            ClipTransitionType.PUSH_LEFT, ClipTransitionType.FLIP_3D, ClipTransitionType.SPLIT_REVEAL, ClipTransitionType.BLINDS,
            ClipTransitionType.SPIN, ClipTransitionType.CROSS_ZOOM, ClipTransitionType.WHIP_LEFT
        )) {
            val st = transitionProject(type)
            for (t in listOf(3700L, 4300L)) for ((x, y) in listOf(150f to 300f, 200f to 420f)) {
                val picked = pickAt(st, t, x, y) ?: continue
                val track = ParticleTrackData(
                    targetClipId = picked.clipId, frameWidth = cw, frameHeight = ch,
                    points = listOf(ParticleTrackPoint(picked.sourceTimeMs, picked.sourceU, picked.sourceV, 0.1f))
                )
                val a = ParticleTrackResolver.resolve(st, emitter(), track, t, cw, ch, true)
                assertNotNull(a, "$type t=$t resolve after pick")
                assertTrue(hypot(a.x - x.toDouble(), a.y - y.toDouble()) <= 0.5, "$type t=$t round trip ($x, $y) -> (${a.x}, ${a.y})")
                roundTrips++
            }
        }
        assertTrue(roundTrips >= 24, "round trips checked: $roundTrips")
    }

    // ------------------------------------------------------------------------------------------------
    // Pick through overlays
    // ------------------------------------------------------------------------------------------------

    @Test
    fun pickLooksThroughTransparentAndFaintOverlays() {
        val frameOverlay = OverlayItem(
            id = "frame", type = OverlayType.IMAGE, uriString = "file:///media/frame.png", displayName = "moldura", startMs = 0L,
            sourceDurationMs = 5000L, trimEndMs = 5000L, transform = ClipTransformData(baseScale = 1f / 0.45f)
        )
        val st = project(listOf(video("M")), overlays = listOf(frameOverlay))
        val sizes: (String) -> Pair<Int, Int>? = { cw to ch }
        // A decorative frame: opaque border, transparent inside.
        val alpha: (String, Float, Float) -> Float = { id, u, v -> if (id == "frame" && u in 0.1f..0.9f && v in 0.1f..0.9f) 0f else 1f }
        assertEquals("M", ParticleTrackResolver.pickTarget(st, 100L, 180f, 320f, cw, ch, true, sizes, alpha)?.clipId, "through the hole")
        assertEquals("frame", ParticleTrackResolver.pickTarget(st, 100L, 10f, 320f, cw, ch, true, sizes, alpha)?.clipId, "on the border")
        // Without alpha information the frame is taken as solid.
        assertEquals("frame", ParticleTrackResolver.pickTarget(st, 100L, 180f, 320f, cw, ch, true, sizes)?.clipId)
        // A faint or blended layer (light leak, texture) does not take the click from the clip under it.
        val faint = frameOverlay.copy(id = "leak", transform = ClipTransformData(baseScale = 1f / 0.45f, baseOpacity = 0.2f))
        assertEquals("M", ParticleTrackResolver.pickTarget(project(listOf(video("M")), listOf(faint)), 100L, 180f, 320f, cw, ch, true, sizes)?.clipId)
        val screen = frameOverlay.copy(id = "glow", blendMode = BlendModeType.SCREEN)
        assertEquals("M", ParticleTrackResolver.pickTarget(project(listOf(video("M")), listOf(screen)), 100L, 180f, 320f, cw, ch, true, sizes)?.clipId)
        // ... unless there is nothing solid there (FIT letterbox).
        val fit = project(listOf(video("M")), listOf(faint), fit = MainClipFitMode.FIT)
        val wide: (String) -> Pair<Int, Int>? = { if (it == "M") 640 to 360 else cw to ch }
        assertEquals("leak", ParticleTrackResolver.pickTarget(fit, 100L, 180f, 20f, cw, ch, true, wide)?.clipId)
        // A cutout main clip: its transparent background lets the click through to the canvas (nothing).
        val cut: (String, Float, Float) -> Float = { _, u, _ -> if (u < 0.5f) 0f else 1f }
        val plain = project(listOf(video("M")))
        assertNull(ParticleTrackResolver.pickTarget(plain, 100L, 60f, 320f, cw, ch, true, sizes, cut))
        assertEquals("M", ParticleTrackResolver.pickTarget(plain, 100L, 300f, 320f, cw, ch, true, sizes, cut)?.clipId)
    }

    // ------------------------------------------------------------------------------------------------
    // Follow scale / rotation with the clip's own zoom and turn
    // ------------------------------------------------------------------------------------------------

    @Test
    fun followScaleAndRotationIncludeTheClipsOwnZoomAndTurn() {
        // Punch-in and a slow turn on the clip itself; the object keeps its size and angle in the video.
        val zoomed = video(
            "Z", transform = ClipTransformData(
                keyframes = listOf(
                    TransformKeyframe(0L, scale = 1f, rotationDeg = 0f, easing = TransformEasing.LINEAR),
                    TransformKeyframe(4000L, scale = 2f, rotationDeg = 30f, easing = TransformEasing.LINEAR)
                )
            )
        )
        val st = project(listOf(zoomed))
        val track = pointTrack("Z", 0.5f, 0.5f, t0 = 0L, t1 = 4000L, followRotation = true)
        val item = emitter(rotationDeg = 2f)
        val config = ParticleEmitterConfig(tracking = track)
        for (t in listOf(0L, 1000L, 2000L, 3999L)) {
            val pose = zoomed.evaluateTransformAt(t)
            val a = ParticleTrackResolver.resolve(st, item, track, t, cw, ch, true)!!
            near(pose.scale.toDouble(), a.scale.toDouble(), 1e-3, "on-screen size at $t")
            val p = ParticleTrackResolver.emitterPoseAt(st, item, config, t, cw, ch, true)
            near(pose.scale.toDouble(), p.scale.toDouble(), 1e-3, "emitter scale at $t")
            near(2.0 + pose.rotationDeg, p.rotationDeg.toDouble(), 1e-3, "emitter turn at $t")
        }
        // The reference is the clicked frame: clicked at 2000 ms (the only full-confidence sample), the emitter keeps
        // its own size and angle there.
        val clicked = track.copy(
            points = (0..8).map { i -> ParticleTrackPoint(i * 500L, 0.5f, 0.5f, 0.1f, confidence = if (i == 4) 1f else 0.9f) }
        )
        val atClick = ParticleTrackResolver.emitterPoseAt(st, item, ParticleEmitterConfig(tracking = clicked), 2000L, cw, ch, true)
        near(1.0, atClick.scale.toDouble(), 1e-3, "scale at the click")
        near(2.0, atClick.rotationDeg.toDouble(), 1e-3, "turn at the click")
        val later = ParticleTrackResolver.emitterPoseAt(st, item, ParticleEmitterConfig(tracking = clicked), 3999L, cw, ch, true)
        near(zoomed.evaluateTransformAt(3999L).scale / 1.5, later.scale.toDouble(), 1e-3, "scale relative to the click")

        // An overlay spinning in a loop turns the emitter with it.
        val spinning = OverlayItem(
            id = "ov", type = OverlayType.IMAGE, uriString = "file:///media/ov.png", displayName = "ov", startMs = 0L,
            sourceDurationMs = 4000L, trimEndMs = 4000L,
            animation = OverlayAnimationConfig(loopType = OverlayLoopAnimType.SPIN_LOOP, loopSpeed = 0.25f)
        )
        val stOv = project(listOf(video("M")), overlays = listOf(spinning))
        val ovTrack = pointTrack("ov", 0.5f, 0.5f, t0 = 0L, t1 = 4000L, overlay = true, followRotation = true)
        val ovConfig = ParticleEmitterConfig(tracking = ovTrack)
        val quarter = ParticleTrackResolver.emitterPoseAt(stOv, emitter(), ovConfig, 1000L, cw, ch, true)
        near(90.0, quarter.rotationDeg.toDouble(), 1e-2, "a quarter turn after 1 s at 0.25 turn/s")
    }

    @Test
    fun aConstantSizeObjectKeepsTheClickedSampleAsReference() {
        // An object that keeps its size while it turns 30 deg/s, clicked at 2000 ms.
        fun raw(t: Long) = RawTrackSample(t, 900f + 0.1f * t, 500f, 100f, angleDeg = 0.03f * t, confidence = 1f)
        val seed = raw(2000L)
        val backward = (1..60).map { 2000L - it * 33L }.filter { it >= 0 }.map { raw(it) }
        val forward = (1..60).map { 2000L + it * 33L }.map { raw(it) }
        val data = TrackSmoothing.buildTrackData(
            seed, backward, forward, 1920, 1080, "A", false, "file:///media/A.mp4",
            ParticleTrackMode.OBJECT, ParticleAnchor.POINT, followScale = true, followRotation = true
        )
        val idx = ParticleTrackResolver.referenceSampleIndex(data)
        assertEquals(2000L, data.points[idx].sourceTimeMs, "the clicked sample")
        val st = project(listOf(video("A", trimEnd = 10_000L)))
        val pose = ParticleTrackResolver.emitterPoseAt(st, emitter(), ParticleEmitterConfig(tracking = data), 2000L, cw, ch, true)
        near(0.0, pose.rotationDeg.toDouble(), 1e-3, "no turn on the clicked frame")
    }

    // ------------------------------------------------------------------------------------------------
    // Android time base
    // ------------------------------------------------------------------------------------------------

    @Test
    fun androidTimingPlaysReversedClipsForwards() {
        val rev = video(
            "R", trimStart = 1000L, trimEnd = 5000L, reversed = true,
            reframe = AutoReframeData(keyframes = listOf(ReframeKeyframe(0L, 0.3f, 0.5f, 1.2f), ReframeKeyframe(4000L, 0.7f, 0.4f, 1.5f)))
        )
        val st = project(listOf(rev))
        assertEquals(1000L + 3000L - 40L, ParticleTrackResolver.mainClipSourceTimeMs(st, rev, 0L, 1000L))
        assertEquals(2000L, ParticleTrackResolver.mainClipSourceTimeMs(st, rev, 0L, 1000L, honourReverse = false))
        val track = ParticleTrackData(
            targetClipId = "R", frameWidth = cw, frameHeight = ch,
            points = (0..8).map { ParticleTrackPoint(1000L + it * 500L, 0.1f + it * 0.1f, 0.5f, 0.1f) }
        )
        // The android export (pixelSnap = false) shows media time 2000 at local 1000, with Auto-Reframe at local 1000.
        val a = ParticleTrackResolver.resolve(st, emitter(), track, 1000L, cw, ch, false)!!
        val placement = ClipPlacementMath.mainClip(
            cw, ch, cw, ch, rev.evaluateTransformAt(1000L), rev.reframe!!.evaluateAt(1000L), MainClipFitMode.FILL, 0f, false
        )
        val s = track.sampleAt(2000L)!!
        val e = placement.canvasPxOfSourceUv(s.x.toDouble(), s.y.toDouble())
        near(e.first, a.x.toDouble(), 1e-3, "android x")
        near(e.second, a.y.toDouble(), 1e-3, "android y")
        assertEquals(2000L, ParticleTrackResolver.pickTarget(st, 1000L, 100f, 300f, cw, ch, false) { null }?.sourceTimeMs)
        assertEquals(3960L, ParticleTrackResolver.pickTarget(st, 1000L, 100f, 300f, cw, ch, true) { null }?.sourceTimeMs)
        val ov = OverlayItem(
            id = "ov", type = OverlayType.VIDEO, uriString = "file:///media/ov.mp4", displayName = "ov", startMs = 0L,
            sourceDurationMs = 9000L, trimStartMs = 1000L, trimEndMs = 5000L, reversed = true
        )
        assertEquals(1500L, ParticleTrackResolver.overlaySourceTimeMs(st, ov, 500L, honourReverse = false))
        assertEquals(1000L + 3500L - 40L, ParticleTrackResolver.overlaySourceTimeMs(st, ov, 500L))
    }

    // ------------------------------------------------------------------------------------------------
    // Memo and cost
    // ------------------------------------------------------------------------------------------------

    private fun reel(): Triple<ProjectState, OverlayItem, ParticleEmitterConfig> {
        val clips = (0 until 12).map { i ->
            video(
                "c$i", trimStart = 500L, trimEnd = 3500L, speed = if (i % 4 == 1) ramp else SpeedAutomation(),
                transitionOut = if (i % 3 == 0) ClipTransition(if (i % 2 == 0) ClipTransitionType.FLIP_3D else ClipTransitionType.DISSOLVE, 600L) else null,
                transform = ClipTransformData(baseScale = 1.2f)
            )
        }
        val overlays = (0 until 6).map { i ->
            OverlayItem(
                id = "o$i", type = if (i % 2 == 0) OverlayType.TEXT else OverlayType.IMAGE,
                uriString = if (i % 2 == 0) null else "file:///media/o$i.png", displayName = "o$i", startMs = i * 5000L,
                sourceDurationMs = 4000L, trimEndMs = 4000L
            )
        }
        val st = project(clips, overlays, projectSpeed = SpeedAutomation(keyframes = listOf(SpeedKeyframe(0L, 0.9f), SpeedKeyframe(30_000L, 1.4f))))
        val pts = (0..300).map { ParticleTrackPoint(500L + it * 10L, 0.4f + 0.2f * it / 300f, 0.5f, 0.1f + 0.02f * it / 300f, angleDeg = it * 0.2f) }
        val track = ParticleTrackData(targetClipId = "c6", frameWidth = 1920, frameHeight = 1080, points = pts, followRotation = true)
        val start = st.mainClipStartMs("c6")
        val item = OverlayItem(id = "e", type = OverlayType.TEXT, displayName = "P", startMs = start - 500L, sourceDurationMs = 600_000L, trimEndMs = 4000L)
        return Triple(st, item, ParticleEmitterConfig(tracking = track))
    }

    @Test
    fun memoisedPosesMatchFreshOnes() {
        val (st, item, config) = reel()
        for (local in listOf(-800L, -1L, 0L, 250L, 700L, 1333L, 2600L, 3400L)) {
            val first = ParticleTrackResolver.emitterPoseAt(st, item, config, local, 1080, 1920, true)
            val again = ParticleTrackResolver.emitterPoseAt(st, item, config, local, 1080, 1920, true)
            val fresh = ParticleTrackResolver.emitterPoseAt(st, item, config.copy(), local, 1080, 1920, true)
            assertEquals(first, again, "memo at $local")
            assertEquals(first, fresh, "fresh at $local")
            // The android setup is memoised apart.
            val android = ParticleTrackResolver.emitterPoseAt(st, item, config, local, 1080, 1920, false)
            assertEquals(ParticleTrackResolver.emitterPoseAt(st, item, config.copy(), local, 1080, 1920, false), android)
        }
    }

    @Test
    fun trackedPoseCallbacksAreCheap() {
        // The particle simulation asks for the emitter pose once per particle per frame (300 here). Before the
        // index, every call re-integrated the speed curves of the whole timeline (about 16 ms per frame).
        val (st, item, config) = reel()
        var sink = 0.0
        repeat(20_000) { sink += ParticleTrackResolver.emitterPoseAt(st, item, config.copy(seed = it % 3), (it % 4000).toLong() - 500L, 1080, 1920, true).x }
        val cold = ArrayList<Double>()
        val warm = ArrayList<Double>()
        repeat(7) { round ->
            // A new config instance: an empty memo, every call resolves the track.
            val fresh = config.copy(seed = 100 + round)
            val mark = TimeSource.Monotonic.markNow()
            for (k in 0 until 300) sink += ParticleTrackResolver.emitterPoseAt(st, item, fresh, k * 13L - 500L + round, 1080, 1920, true).x
            cold.add(mark.elapsedNow().inWholeMicroseconds / 1000.0)
            // The same frame again (the next particle batch, or the preview redrawing): memo hits.
            val mark2 = TimeSource.Monotonic.markNow()
            for (k in 0 until 300) sink += ParticleTrackResolver.emitterPoseAt(st, item, fresh, k * 13L - 500L + round, 1080, 1920, true).x
            warm.add(mark2.elapsedNow().inWholeMicroseconds / 1000.0)
        }
        val coldMedian = cold.sorted()[3]
        val warmMedian = warm.sorted()[3]
        assertTrue(coldMedian < 8.0, "300 unmemoised calls took $coldMedian ms (sink $sink)")
        assertTrue(warmMedian < 2.0, "300 memoised calls took $warmMedian ms")
    }
}
