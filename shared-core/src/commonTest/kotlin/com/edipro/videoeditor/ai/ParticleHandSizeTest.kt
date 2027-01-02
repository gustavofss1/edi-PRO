package com.edipro.videoeditor.ai

import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ClipSplitHelper
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.KenBurnsPreset
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.SplitOutcome
import com.edipro.videoeditor.model.TransformEasing
import com.edipro.videoeditor.model.TransformKeyframe
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An emitter locked to a HAND takes its base size from the clicked hand's size on screen (ParticleTrackData.handBaseScale
 * through the clip's placement, in ParticleTrackResolver): 1 for the hand the presets are drawn for, proportional in
 * between, clamped at the ends; a constant of the track and target clip, so it never jumps in time; the same after a
 * split, a duplicate or a project round trip. OBJECT tracks and untracked emitters keep their size.
 */
class ParticleHandSizeTest {

    private val cw = 360
    private val ch = 640
    private val uri = "file:///media/mao.mp4"

    private fun near(expected: Double, actual: Double, tol: Double, what: String) {
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected, got $actual (tol $tol)")
    }

    /** A clip of the hand video: 9:16 frames (1080 x 1920) unless [frameW] x [frameH] say otherwise in the track. */
    private fun clip(
        id: String = "A",
        clipUri: String = uri,
        trimStart: Long = 0L,
        trimEnd: Long = 8000L,
        transform: ClipTransformData = ClipTransformData()
    ) = MainClip(
        id = id, uriString = clipUri, displayName = id, kind = MediaKind.VIDEO, sourceDurationMs = 20_000L,
        trimStartMs = trimStart, trimEndMs = trimEnd, transform = transform
    )

    /**
     * A hand track on clip [targetId]: 30 fps points over media [t0, t1] at the frame centre, hand size [size] (a
     * fraction of the frame's short side) at each time, lost (confidence 0) where [lost] says; the click is at [clickMs]
     * (the only confidence of 1, and the reference size).
     */
    private fun handTrack(
        referenceSize: Float,
        targetId: String = "A",
        mode: ParticleTrackMode = ParticleTrackMode.HAND,
        t0: Long = 0L,
        t1: Long = 8000L,
        clickMs: Long = 1000L,
        frameW: Int = 1080,
        frameH: Int = 1920,
        followScale: Boolean = true,
        overlay: Boolean = false,
        lost: (Long) -> Boolean = { false },
        size: (Long) -> Float = { referenceSize }
    ): ParticleTrackData {
        val pts = ArrayList<ParticleTrackPoint>()
        var n = 0L
        while (true) {
            val t = t0 + n * 1000L / 30L
            if (t > t1) break
            val conf = when {
                lost(t) -> 0f
                t == clickMs -> 1f
                else -> 0.9f
            }
            pts += ParticleTrackPoint(t, 0.5f, 0.5f, size(t), 0f, conf)
            n++
        }
        return ParticleTrackData(
            targetClipId = targetId, targetIsOverlay = overlay, targetUri = uri, frameWidth = frameW, frameHeight = frameH,
            mode = mode, anchor = if (mode == ParticleTrackMode.HAND) ParticleAnchor.INDEX_TIP else ParticleAnchor.POINT,
            referenceSize = referenceSize, points = pts, followScale = followScale, sourceFrameMs = 1000f / 30f
        )
    }

    private fun emitter(
        tracking: ParticleTrackData?,
        startMs: Long = 0L,
        durationMs: Long = 8000L,
        scale: Float = 1f,
        size: Float = 1f,
        type: ParticleType = ParticleType.FIRE
    ) = OverlayItem(
        id = "emissor", type = OverlayType.PARTICLES, displayName = type.label, startMs = startMs,
        sourceDurationMs = 600_000L, trimEndMs = durationMs, scale = scale,
        particles = ParticleEmitterConfig(type = type, seed = 7, size = size, tracking = tracking)
    )

    private fun project(clips: List<MainClip>, items: List<OverlayItem>, fit: MainClipFitMode = MainClipFitMode.FILL) = ProjectState(
        mainClips = clips,
        overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = items)),
        canvasBackground = CanvasBackgroundConfig(fitMode = fit)
    )

    private fun poseAt(st: ProjectState, item: OverlayItem, localMs: Long, w: Int = cw, h: Int = ch, pixelSnap: Boolean = true): ParticleEmitterPose =
        ParticleTrackResolver.emitterPoseAt(st, item, item.particles!!, localMs, w, h, pixelSnap)

    private fun scaleAt(st: ProjectState, item: OverlayItem, localMs: Long, w: Int = cw, h: Int = ch, pixelSnap: Boolean = true): Float =
        poseAt(st, item, localMs, w, h, pixelSnap).scale

    // ------------------------------------------------------------------------------------------------
    // The base size itself
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `the base size is 1 for the hand the presets are drawn for, proportional in between and clamped at the ends`() {
        val ref = ParticleTrackData.HAND_REFERENCE_SHORT_SIDES.toDouble()
        assertEquals(1f, ParticleTrackData.handBaseScale(ref))
        // Proportional in between: half the hand, half the effect; a bigger hand, a bigger effect.
        for (f in doubleArrayOf(0.5, 0.75, 0.9, 1.1, 1.25, 1.5)) {
            near(f, ParticleTrackData.handBaseScale(ref * f).toDouble(), 1e-5, "hand x $f")
        }
        // Clamped: a tiny, distant hand still shows its effect, a close-up does not blow it up.
        val lo = ParticleTrackData.HAND_BASE_SCALE_MIN
        val hi = ParticleTrackData.HAND_BASE_SCALE_MAX
        for (s in doubleArrayOf(0.001, 0.02, 0.1, ref * lo)) assertEquals(lo, ParticleTrackData.handBaseScale(s), 1e-6f, "tiny hand $s")
        for (s in doubleArrayOf(ref * hi, 0.9, 2.0, 40.0)) assertEquals(hi, ParticleTrackData.handBaseScale(s), 1e-6f, "close-up $s")
        // Unknown size: no change.
        for (s in doubleArrayOf(0.0, -0.3, Double.NaN, Double.POSITIVE_INFINITY)) assertEquals(1f, ParticleTrackData.handBaseScale(s), "unknown $s")
        // Never decreasing with the hand size.
        var last = 0f
        var s = 0.01
        while (s < 1.2) {
            val k = ParticleTrackData.handBaseScale(s)
            assertTrue(k >= last, "decreased at $s: $last -> $k")
            last = k
            s += 0.005
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Resolver: the clicked hand on the canvas
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `an emitter locked to a hand is sized by the clicked hand on screen, times the layer scale`() {
        // A 9:16 clip filling a 9:16 canvas: the hand's size in frame short sides is its size in canvas short sides.
        val a = clip()
        for ((refSize, expected) in listOf(0.40f to 1.0, 0.30f to 0.75, 0.20f to 0.5, 0.10f to 0.45, 0.06f to 0.45, 0.56f to 1.4, 0.90f to 1.6)) {
            val item = emitter(handTrack(refSize))
            val st = project(listOf(a), listOf(item))
            near(expected, scaleAt(st, item, 1000L).toDouble(), 2e-3, "hand $refSize at the click")
            near(expected, scaleAt(st, item, 4000L).toDouble(), 2e-3, "hand $refSize later")
            // The layer's own scale multiplies it.
            val big = emitter(handTrack(refSize), scale = 1.3f)
            near(expected * 1.3, scaleAt(project(listOf(a), listOf(big)), big, 1000L).toDouble(), 3e-3, "hand $refSize, layer x1.3")
        }
        // Canvas short sides: the same at any preview or export resolution, and with the android timing.
        val item = emitter(handTrack(0.24f))
        val st = project(listOf(a), listOf(item))
        val k = scaleAt(st, item, 2000L).toDouble()
        near(0.6, k, 2e-3, "0.24 hand")
        near(k, scaleAt(st, item, 2000L, 1080, 1920).toDouble(), 2e-3, "export size")
        near(k, scaleAt(st, item, 2000L, 180, 320).toDouble(), 4e-3, "small preview")
        near(k, scaleAt(st, item, 2000L, pixelSnap = false).toDouble(), 2e-3, "android timing")
        // The size slider is not part of the pose: it stays a multiplier in the particle system.
        val sized = emitter(handTrack(0.24f), size = 2.5f)
        assertEquals(k.toFloat(), scaleAt(project(listOf(a), listOf(sized)), sized, 2000L))
    }

    @Test
    fun `the hand is measured through the clip's placement, with the clip's own zoom and crop`() {
        // A 16:9 clip (640 x 360 analysed frames) on a 9:16 canvas. FILL: the frame is scaled by 640/360 to cover it.
        val frameW = 640
        val frameH = 360
        val fill = 640.0 / 360.0
        val fit = 360.0 / 640.0
        fun base(refSize: Float, fitMode: MainClipFitMode, transform: ClipTransformData = ClipTransformData()): Double {
            val item = emitter(handTrack(refSize, frameW = frameW, frameH = frameH))
            return scaleAt(project(listOf(clip(transform = transform)), listOf(item), fitMode), item, 1500L).toDouble()
        }
        near(0.3 * fill / 0.4, base(0.30f, MainClipFitMode.FILL), 3e-3, "FILL")
        near(0.6 * fit / 0.4, base(0.60f, MainClipFitMode.FIT), 3e-3, "FIT")
        near(0.45, base(0.30f, MainClipFitMode.FIT), 1e-5, "FIT, small hand: clamped")
        // The clip zoomed in twice on the canvas: the hand looks twice as big.
        near(2 * 0.12 * fill / 0.4, base(0.12f, MainClipFitMode.FILL, ClipTransformData(baseScale = 2f)), 4e-3, "zoomed clip")
        near(0.12 * fill / 0.4, base(0.12f, MainClipFitMode.FILL), 3e-3, "same hand, no zoom")
        // A crop to the middle half enlarges the picture (and the hand) two times.
        val crop = ClipTransformData(crop = CropRectConfig(0.25f, 0.25f, 0.75f, 0.75f))
        val cropped = base(0.12f, MainClipFitMode.FILL, crop)
        val expected = 0.12 * 360 * ParticleTrackResolver.mainClipPlacement(
            project(listOf(clip(transform = crop)), emptyList()), clip(transform = crop), 0L, 1500L, frameW, frameH, cw, ch, pixelSnap = true
        ).canvasPxPerSourcePx() / cw / 0.4
        near(expected.coerceIn(0.45, 1.6), cropped, 3e-3, "cropped clip")
        assertTrue(cropped > base(0.12f, MainClipFitMode.FILL) * 1.5, "the crop made the hand bigger")
    }

    @Test
    fun `a hand on an overlay video is measured in the overlay's own box`() {
        val video = OverlayItem(
            id = "video", type = OverlayType.VIDEO, uriString = uri, displayName = "mao", startMs = 0L,
            sourceDurationMs = 20_000L, trimEndMs = 8000L
        )
        val track = handTrack(0.5f, targetId = "video", overlay = true)
        val item = emitter(track)
        val st = ProjectState(
            mainClips = listOf(clip("fundo", clipUri = "file:///media/fundo.mp4")),
            overlayTracks = listOf(
                OverlayTrack(id = "t0", name = "Vídeo", items = listOf(video)),
                OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))
            )
        )
        val k = ParticleTrackResolver.overlayPlacement(st, video, 1000L, 1080, 1920, cw, ch, pixelSnap = true).canvasPxPerSourcePx()
        near(ParticleTrackData.handBaseScale(0.5 * 1080 * k / cw).toDouble(), scaleAt(st, item, 1000L).toDouble(), 2e-3, "overlay box")
    }

    @Test
    fun `the growth since the click multiplies the base size, and stays off with follow scale off`() {
        // The hand comes closer: 0.20 at the click (1 s), 0.30 at 4 s.
        val grow: (Long) -> Float = { t -> 0.20f + 0.10f * ((t - 1000L).coerceIn(0L, 3000L) / 3000f) }
        val a = clip()
        val item = emitter(handTrack(0.20f, size = grow))
        val st = project(listOf(a), listOf(item))
        near(0.5, scaleAt(st, item, 1000L).toDouble(), 2e-3, "at the click")
        near(0.75, scaleAt(st, item, 4000L).toDouble(), 3e-3, "hand 1.5x bigger")
        val still = emitter(handTrack(0.20f, size = grow, followScale = false))
        val st2 = project(listOf(a), listOf(still))
        near(0.5, scaleAt(st2, still, 4000L).toDouble(), 2e-3, "follow scale off: the clicked hand's size")
    }

    @Test
    fun `object tracks and untracked emitters keep their size`() {
        val a = clip()
        val tiny = handTrack(0.05f, mode = ParticleTrackMode.OBJECT)
        val obj = emitter(tiny, scale = 1.2f)
        val st = project(listOf(a), listOf(obj))
        for (t in longArrayOf(0L, 1000L, 3000L, 7999L)) {
            val anchor = assertNotNull(ParticleTrackResolver.resolve(st, obj, tiny, t, cw, ch, true))
            assertEquals(1.2f * anchor.scale, scaleAt(st, obj, t), "object at $t")
            assertEquals(1.2f, scaleAt(st, obj, t), 1e-5f, "object of constant size at $t")
        }
        // Not tracked, or tracking switched off: the layer's pose as it was.
        val plain = emitter(null, scale = 0.8f)
        assertEquals(0.8f, scaleAt(project(listOf(a), listOf(plain)), plain, 500L))
        val off = emitter(handTrack(0.05f).copy(enabled = false), scale = 0.8f)
        assertEquals(0.8f, scaleAt(project(listOf(a), listOf(off)), off, 500L))
        assertEquals(false, off.particles!!.tracking!!.isHandTrack())
        assertEquals(false, off.particles!!.sizesByHand())
        assertEquals(false, tiny.isHandTrack())
        assertEquals(false, obj.particles!!.sizesByHand())
        assertEquals(true, handTrack(0.05f).isHandTrack())
        assertEquals(true, emitter(handTrack(0.05f)).particles!!.sizesByHand())
    }

    // ------------------------------------------------------------------------------------------------
    // Continuity in time
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `the base size never jumps - presence fades, holds off screen, a hidden target, the ends of the track`() {
        // Timeline: another clip 0..1000, the hand clip A 1000..9000 (media 0..8000, zoomed 1.3x), another clip
        // 9000..11000. A is hidden by its opacity from local 2500 to 5500 (longer than the hold search), the track covers
        // media 500..7000 only and loses the hand from 1500 to 2100 (presence fades out and back in).
        val hidden = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(2400L, scale = 1.3f, opacity = 1f, easing = TransformEasing.LINEAR),
                TransformKeyframe(2500L, scale = 1.3f, opacity = 0f, easing = TransformEasing.LINEAR),
                TransformKeyframe(5500L, scale = 1.3f, opacity = 0f, easing = TransformEasing.LINEAR),
                TransformKeyframe(5600L, scale = 1.3f, opacity = 1f, easing = TransformEasing.LINEAR)
            )
        )
        val clips = listOf(
            clip("X", clipUri = "file:///media/x.mp4", trimEnd = 1000L),
            clip("A", transform = hidden),
            clip("B", clipUri = "file:///media/b.mp4", trimEnd = 2000L)
        )
        val track = handTrack(0.22f, t0 = 500L, t1 = 7000L, lost = { it in 1500L until 2100L })
        val item = emitter(track, durationMs = 11_000L)
        val st = project(clips, listOf(item))
        // The hand as the zoomed clip shows it, also while the clip is hidden (not the unzoomed frame: 0.55).
        val base = ParticleTrackData.handBaseScale(0.22 * 1.3 * 1080 * (360.0 / 1080.0) / 360.0)
        near(0.715, base.toDouble(), 1e-5, "base")
        var minEmission = 1f
        var maxEmission = 0f
        var local = -400L // prewarm
        while (local < 11_000L) {
            val p = poseAt(st, item, local)
            assertEquals(base, p.scale, 2e-3f, "scale at local $local ms")
            minEmission = minOf(minEmission, p.emission)
            maxEmission = maxOf(maxEmission, p.emission)
            local += 5L
        }
        assertEquals(0f, minEmission, "the lost run fades the emission out")
        assertEquals(1f, maxEmission)
        // No jump between neighbouring instants either, at the ms grid around every seam.
        for (seam in longArrayOf(1000L, 1500L, 2100L, 3500L, 6500L, 8000L, 9000L)) {
            for (t in seam - 40L..seam + 40L) {
                val d = abs(scaleAt(st, item, t + 1L) - scaleAt(st, item, t))
                assertTrue(d < 1e-6f, "scale jumped by $d at $t ms (seam $seam)")
            }
        }
    }

    @Test
    fun `a hand that grows changes the size smoothly across fades, holds and the ends of the track`() {
        val grow: (Long) -> Float = { t -> 0.18f + 0.12f * (t.coerceIn(0L, 6000L) / 6000f) }
        val clips = listOf(clip("X", clipUri = "file:///media/x.mp4", trimEnd = 1000L), clip("A", trimEnd = 6000L))
        val track = handTrack(0.2f, t0 = 800L, t1 = 5200L, clickMs = 1000L, size = grow, lost = { it in 2000L until 2600L })
        val item = emitter(track, durationMs = 9000L)
        val st = project(clips, listOf(item))
        fun maxStep(pixelSnap: Boolean): Float {
            var prev = scaleAt(st, item, -200L, pixelSnap = pixelSnap)
            var local = -199L
            var maxStep = 0f
            while (local < 9000L) {
                val s = scaleAt(st, item, local, pixelSnap = pixelSnap)
                maxStep = maxOf(maxStep, abs(s - prev))
                prev = s
                local++
            }
            return maxStep
        }
        // Base 0.5 (0.2 of the short side at the click) times the growth: 2.5 x the hand size, which grows by 0.12 over
        // 6 s, i.e. 5e-5 per ms. Android reads the track between its points: that rate at most.
        val perMs = 2.5f * 0.12f / 6000f
        assertTrue(maxStep(pixelSnap = false) < 1.5f * perMs, "largest step between neighbouring ms: ${maxStep(false)}")
        // The desktop reads the frame on screen: one frame's growth at most (30 fps).
        assertTrue(maxStep(pixelSnap = true) < 1.5f * perMs * 1000f / 30f, "largest step between neighbouring frames: ${maxStep(true)}")
    }

    // ------------------------------------------------------------------------------------------------
    // Split, duplicate, round trip
    // ------------------------------------------------------------------------------------------------

    private fun splitMain(st: ProjectState, clipId: String, atMs: Long): ProjectState {
        val outcome = ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = atMs, selection = SelectionTarget.MainClipTarget(clipId)))
        assertIs<SplitOutcome.Success>(outcome, "split at $atMs ms was rejected")
        return outcome.updatedState
    }

    private fun splitEmitter(st: ProjectState, atMs: Long): ProjectState {
        val outcome = ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = atMs, selection = SelectionTarget.OverlayItemTarget("t1", "emissor")))
        assertIs<SplitOutcome.Success>(outcome, "emitter split at $atMs ms was rejected")
        return outcome.updatedState
    }

    /** The emitter pose at project time [t] from whichever part of the emitter covers it. */
    private fun projectPose(st: ProjectState, t: Long): ParticleEmitterPose {
        val part = st.overlayTracks.single().items.last { t >= it.startMs }
        return poseAt(st, part, t - part.startMs)
    }

    @Test
    fun `splitting the clip or the emitter, or duplicating the clip, keeps the size`() {
        val grow: (Long) -> Float = { t -> 0.26f + 0.04f * (t.coerceIn(0L, 8000L) / 8000f) }
        // The clip zooms slowly (a Ken Burns key): each half of a split measures the hand at its own start, and the
        // growth since then makes up for it, so the product stays the same.
        val zoom = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(0L, scale = 1f, easing = TransformEasing.LINEAR),
                TransformKeyframe(8000L, scale = 1.4f, easing = TransformEasing.LINEAR)
            )
        )
        val a = clip("A", transform = zoom)
        val item = emitter(handTrack(0.26f, clickMs = 1000L, size = grow))
        val st = project(listOf(a), listOf(item))
        val times = (0L until 8000L step 37L).toList()
        val reference = times.map { projectPose(st, it) }
        fun check(other: ProjectState, what: String) {
            for ((i, t) in times.withIndex()) {
                val p = projectPose(other, t)
                assertEquals(reference[i].scale, p.scale, 2e-3f, "$what: scale at $t ms")
                assertEquals(reference[i].x, p.x, 0.05f, "$what: x at $t ms")
                assertEquals(reference[i].y, p.y, 0.05f, "$what: y at $t ms")
            }
        }
        check(splitMain(st, "A", 3000L), "clip split")
        check(splitMain(splitMain(st, "A", 2000L), "A", 5000L), "clip split twice")
        check(splitEmitter(st, 4000L), "emitter split")
        // Duplicate: the original clip removed, its copy (new id, same media and pose) shows the hand.
        val copy = a.copy(id = "A-copia")
        check(project(listOf(copy), listOf(item)), "duplicated clip")
        // Deterministic: another instance of the same project gives the very same poses.
        val again = project(listOf(clip("A", transform = zoom)), listOf(emitter(handTrack(0.26f, clickMs = 1000L, size = grow))))
        for ((i, t) in times.withIndex()) assertEquals(reference[i], projectPose(again, t), "again at $t ms")
    }

    @Test
    fun `splitting a clip whose zoom is animated keeps the size, with follow scale off or on`() {
        // LINEAR keys survive a split exactly (each half keeps its part of the ramp), so the split project must size the
        // effect exactly like the unsplit one: every half measures the hand where the click is, on the half that shows it.
        val linear = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(0L, scale = 1f, easing = TransformEasing.LINEAR),
                TransformKeyframe(8000L, scale = 1.5f, easing = TransformEasing.LINEAR)
            )
        )
        // Hands in the proportional range, clamped at the floor, and clamped at the top (0.5 of the short side x the zoom).
        for (refSize in floatArrayOf(0.26f, 0.10f, 0.50f)) for (follow in listOf(false, true)) {
            for ((clickMs, cutMs) in listOf(1000L to 4000L, 1000L to 6000L, 5000L to 3000L)) {
                val what = "ref $refSize follow=$follow click $clickMs cut $cutMs"
                val item = emitter(handTrack(refSize, clickMs = clickMs, followScale = follow))
                val st = project(listOf(clip("A", transform = linear)), listOf(item))
                val sp = splitMain(st, "A", cutMs)
                for (t in (0L until 8000L step 41L) + (cutMs - 3L..cutMs + 3L)) {
                    assertEquals(projectPose(st, t).scale, projectPose(sp, t).scale, 1e-4f, "$what: scale at $t ms")
                }
            }
        }
        // The one-tap Ken Burns zoom eases in and out. A split re-eases each half on its own, so the picture itself changes
        // a little (here the clip's zoom at the click moves by up to 8 %): the effect keeps following the clicked hand in
        // that picture, the same on both halves, with no pop at the cut.
        val kenBurns = ClipTransformData().applyKenBurnsPreset(KenBurnsPreset.ZOOM_IN, 8000L)
        for (refSize in floatArrayOf(0.26f, 0.10f)) for (follow in listOf(false, true)) {
            for ((clickMs, cutMs) in listOf(1000L to 4000L, 1000L to 6000L, 5000L to 3000L)) {
                val what = "Ken Burns, ref $refSize follow=$follow click $clickMs cut $cutMs"
                val item = emitter(handTrack(refSize, clickMs = clickMs, followScale = follow))
                val st = project(listOf(clip("A", transform = kenBurns)), listOf(item))
                val sp = splitMain(st, "A", cutMs)
                for (t in cutMs - 20L..cutMs + 20L) {
                    val d = abs(projectPose(sp, t + 1L).scale - projectPose(sp, t).scale)
                    assertTrue(d < 1e-3f, "$what: scale jumped by $d at $t ms")
                }
                if (!follow) {
                    // The clicked hand as the split picture shows it, on the half that shows the click (speed 1: that
                    // half's local time of the click is its media time minus the half's start).
                    val start = if (clickMs < cutMs) 0L else cutMs
                    val half = sp.mainClips[if (clickMs < cutMs) 0 else 1]
                    val k = ParticleTrackResolver.mainClipPlacement(sp, half, start, clickMs - start, 1080, 1920, cw, ch, pixelSnap = true)
                        .canvasPxPerSourcePx()
                    val expected = ParticleTrackData.handBaseScale(refSize * 1080.0 * k / cw)
                    for (t in 0L until 8000L step 97L) {
                        assertEquals(expected, projectPose(sp, t).scale, 2e-3f, "$what: scale at $t ms")
                    }
                }
            }
        }
    }

    @Test
    fun `splitting an overlay video whose zoom is animated keeps the size`() {
        val zoom = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(0L, scale = 1f, easing = TransformEasing.LINEAR),
                TransformKeyframe(8000L, scale = 1.5f, easing = TransformEasing.LINEAR)
            )
        )
        val video = OverlayItem(
            id = "video", type = OverlayType.VIDEO, uriString = uri, displayName = "mao", startMs = 0L,
            sourceDurationMs = 20_000L, trimEndMs = 8000L, transform = zoom
        )
        for (follow in listOf(false, true)) for ((clickMs, cutMs) in listOf(1000L to 4000L, 5000L to 3000L)) {
            val what = "overlay follow=$follow click $clickMs cut $cutMs"
            val item = emitter(handTrack(0.5f, targetId = "video", overlay = true, clickMs = clickMs, followScale = follow))
            val st = ProjectState(
                mainClips = listOf(clip("fundo", clipUri = "file:///media/fundo.mp4")),
                overlayTracks = listOf(
                    OverlayTrack(id = "t0", name = "Vídeo", items = listOf(video)),
                    OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))
                )
            )
            val outcome = ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = cutMs, selection = SelectionTarget.OverlayItemTarget("t0", "video")))
            assertIs<SplitOutcome.Success>(outcome, "$what: split rejected")
            val sp = outcome.updatedState
            assertEquals(2, sp.overlayTracks[0].items.size, what)
            for (t in (0L until 8000L step 41L) + (cutMs - 3L..cutMs + 3L)) {
                assertEquals(poseAt(st, item, t).scale, poseAt(sp, item, t).scale, 1e-4f, "$what: scale at $t ms")
            }
        }
    }

    @Test
    fun `splitting a clip whose rotation is animated keeps the hand's turn`() {
        val spin = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(0L, rotationDeg = 0f, easing = TransformEasing.LINEAR),
                TransformKeyframe(8000L, rotationDeg = 40f, easing = TransformEasing.LINEAR)
            )
        )
        for ((clickMs, cutMs) in listOf(1000L to 4000L, 5000L to 3000L)) {
            val item = emitter(handTrack(0.26f, clickMs = clickMs).copy(followRotation = true))
            val st = project(listOf(clip("A", transform = spin)), listOf(item))
            val sp = splitMain(st, "A", cutMs)
            for (t in (0L until 8000L step 41L) + (cutMs - 3L..cutMs + 3L)) {
                val a = projectPose(st, t)
                val b = projectPose(sp, t)
                assertEquals(a.rotationDeg, b.rotationDeg, 1e-3f, "click $clickMs cut $cutMs: turn at $t ms")
                assertEquals(a.scale, b.scale, 1e-4f, "click $clickMs cut $cutMs: scale at $t ms")
            }
        }
    }

    private val photoUri = "file:///media/pose.jpg"

    /** A photo clip as the app makes one: IMAGE, shown 4 s. */
    private fun photoClip(id: String = "P", startTransform: ClipTransformData = ClipTransformData()) = MainClip(
        id = id, uriString = photoUri, displayName = id, kind = MediaKind.IMAGE, sourceDurationMs = 4000L,
        trimStartMs = 0L, trimEndMs = 4000L, transform = startTransform
    )

    /** The hand track the app stores for a photo: one point, at media time 0, on a 640 x 427 analysis frame. */
    private fun photoTrack(referenceSize: Float, targetId: String = "P", followScale: Boolean = true, overlay: Boolean = false) =
        ParticleTrackData(
            targetClipId = targetId, targetIsOverlay = overlay, targetUri = photoUri, frameWidth = 640, frameHeight = 427,
            mode = ParticleTrackMode.HAND, anchor = ParticleAnchor.MIDDLE_TIP, referenceSize = referenceSize,
            points = listOf(ParticleTrackPoint(0L, 0.75f, 0.46f, referenceSize, -8f, 1f)), followScale = followScale
        )

    private fun assertNoJump(what: String, around: Long, scale: (Long) -> Float) {
        for (t in around - 20L..around + 20L) {
            val d = abs(scale(t + 1L) - scale(t))
            assertTrue(d < 1e-3f, "$what: scale jumped by $d at $t ms")
        }
    }

    @Test
    fun `splitting a photo with a Ken Burns zoom keeps the size`() {
        // The hand of pose.jpg (0.09 of the photo's short side: clamped at the floor), and one in the proportional range
        // that reaches the top once zoomed in.
        for (preset in listOf(KenBurnsPreset.ZOOM_IN, KenBurnsPreset.ZOOM_OUT)) {
            val kenBurns = ClipTransformData().applyKenBurnsPreset(preset, 4000L)
            for (refSize in floatArrayOf(0.0905f, 0.30f)) for (follow in listOf(false, true)) for (cutMs in longArrayOf(1000L, 2000L, 3000L)) {
                val what = "${preset.name} ref $refSize follow=$follow cut $cutMs"
                val item = emitter(photoTrack(refSize, followScale = follow), durationMs = 4000L)
                val st = project(listOf(photoClip(startTransform = kenBurns)), listOf(item))
                val sp = splitMain(st, "P", cutMs)
                assertNoJump(what, cutMs) { projectPose(sp, it).scale }
                // A photo is measured at the start of the clip where the hand was clicked; the first part of a split
                // keeps that clip's id and first pose, so with follow scale off nothing changes at all.
                if (!follow) for (t in 0L until 4000L step 37L) {
                    assertEquals(projectPose(st, t).scale, projectPose(sp, t).scale, 1e-5f, "$what: scale at $t ms")
                }
            }
        }
    }

    @Test
    fun `splitting a photo layer with a Ken Burns zoom keeps the size`() {
        val photo = OverlayItem(
            id = "foto", type = OverlayType.IMAGE, uriString = photoUri, displayName = "pose", startMs = 0L,
            sourceDurationMs = 4000L, trimEndMs = 4000L,
            transform = ClipTransformData().applyKenBurnsPreset(KenBurnsPreset.ZOOM_IN, 4000L)
        )
        for (refSize in floatArrayOf(0.0905f, 0.30f)) for (follow in listOf(false, true)) {
            val what = "photo layer ref $refSize follow=$follow"
            val item = emitter(photoTrack(refSize, targetId = "foto", followScale = follow, overlay = true), durationMs = 4000L)
            val st = ProjectState(
                mainClips = listOf(clip("fundo", clipUri = "file:///media/fundo.mp4")),
                overlayTracks = listOf(
                    OverlayTrack(id = "t0", name = "Foto", items = listOf(photo)),
                    OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))
                )
            )
            val outcome = ClipSplitHelper.splitAtPlayhead(st.copy(playheadMs = 2000L, selection = SelectionTarget.OverlayItemTarget("t0", "foto")))
            assertIs<SplitOutcome.Success>(outcome, "$what: split rejected")
            val sp = outcome.updatedState
            assertEquals(2, sp.overlayTracks[0].items.size, what)
            assertNoJump(what, 2000L) { poseAt(sp, item, it).scale }
            if (!follow) for (t in 0L until 4000L step 37L) {
                assertEquals(poseAt(st, item, t).scale, poseAt(sp, item, t).scale, 1e-5f, "$what: scale at $t ms")
            }
        }
    }

    @Test
    fun `a hand clicked on the second part of a split sizes the effect on both parts`() {
        val linear = ClipTransformData(
            keyframes = listOf(
                TransformKeyframe(0L, scale = 1f, easing = TransformEasing.LINEAR),
                TransformKeyframe(8000L, scale = 1.5f, easing = TransformEasing.LINEAR)
            )
        )
        fun withEmitter(st: ProjectState, item: OverlayItem) =
            st.copy(overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))))
        for (refSize in floatArrayOf(0.26f, 0.10f)) for (follow in listOf(false, true)) {
            // Video: split at 3 s, then the hand clicked at 5 s, on the second part; the same as that click on the whole clip.
            val parts = splitMain(project(listOf(clip("A", transform = linear)), emptyList()), "A", 3000L)
            val sp = withEmitter(parts, emitter(handTrack(refSize, targetId = parts.mainClips[1].id, clickMs = 5000L, followScale = follow)))
            val st = project(listOf(clip("A", transform = linear)), listOf(emitter(handTrack(refSize, clickMs = 5000L, followScale = follow))))
            for (t in (0L until 8000L step 41L) + (2997L..3003L)) {
                assertEquals(projectPose(st, t).scale, projectPose(sp, t).scale, 1e-4f, "video ref $refSize follow=$follow: scale at $t ms")
            }
            // Photo with a Ken Burns zoom: split at 2 s, the hand clicked on the second part.
            val photoParts = splitMain(
                project(listOf(photoClip(startTransform = ClipTransformData().applyKenBurnsPreset(KenBurnsPreset.ZOOM_IN, 4000L))), emptyList()),
                "P", 2000L
            )
            val photoTrackOnSecond = photoTrack(refSize, targetId = photoParts.mainClips[1].id, followScale = follow)
            val photoSplit = withEmitter(photoParts, emitter(photoTrackOnSecond, durationMs = 4000L))
            assertNoJump("photo ref $refSize follow=$follow", 2000L) { projectPose(photoSplit, it).scale }
            if (!follow) for (t in 0L until 4000L step 37L) {
                assertEquals(projectPose(photoSplit, 3000L).scale, projectPose(photoSplit, t).scale, 1e-5f, "photo ref $refSize: scale at $t ms")
            }
        }
        // A copy of the clicked photo after it, zoomed in 2x: measured where the hand was clicked while that photo is on
        // the timeline, so follow scale makes the effect twice as big on the copy, and without it the size stays.
        for (follow in listOf(false, true)) {
            val copy = photoClip("P-copia", ClipTransformData(baseScale = 2f))
            val st = project(listOf(photoClip(), copy), listOf(emitter(photoTrack(0.30f, followScale = follow), durationMs = 8000L)))
            val onOriginal = projectPose(st, 1000L).scale
            assertEquals(if (follow) 2f * onOriginal else onOriginal, projectPose(st, 6000L).scale, 1e-4f, "copy, follow=$follow")
        }
    }

    @Test
    fun `the size survives a project round trip`() {
        val grow: (Long) -> Float = { t -> 0.15f + 0.05f * (t.coerceIn(0L, 8000L) / 8000f) }
        val item = emitter(handTrack(0.15f, size = grow, lost = { it in 3000L until 3400L }))
        val st = project(listOf(clip()), listOf(item))
        val opened = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(st))
        val back = opened.overlayTracks.single().items.single()
        val tracking = assertNotNull(back.particles?.tracking)
        assertEquals(ParticleTrackMode.HAND, tracking.mode)
        assertEquals(0.15f, tracking.referenceSize)
        assertTrue(tracking.isHandTrack())
        assertTrue(back.particles!!.sizesByHand())
        for (t in 0L until 8000L step 53L) {
            assertEquals(scaleAt(st, item, t), scaleAt(opened, back, t), 1e-4f, "scale at $t ms")
        }
    }

    // ------------------------------------------------------------------------------------------------
    // What it changes on screen
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `a small hand gets a smaller effect and a smaller pool of light`() {
        val a = clip()
        val tMs = 2500L
        fun framed(refSize: Float?, size: Float = 1f): Pair<ParticleFrame, ParticleLightSample?> {
            val item = emitter(refSize?.let { handTrack(it) }, size = size)
            val st = project(listOf(a), listOf(item))
            val cfg = item.particles!!
            val frame = ParticleSystem.simulate(cfg, tMs, item.trimStartMs + cfg.timeOffsetMs, cw, ch) { poseAt(st, item, it) }
            val light = ParticleSystem.lightAt(cfg, tMs, item.trimStartMs + cfg.timeOffsetMs, poseAt(st, item, tMs), cw, ch)
            return frame to light
        }
        fun height(f: ParticleFrame) = (f.bottom - f.top).toFloat()
        val (presetHand, presetLight) = framed(0.40f)
        val (untracked, untrackedLight) = framed(null)
        val (small, smallLight) = framed(0.10f)
        val (smallBig, _) = framed(0.10f, size = 2.5f)
        assertTrue(!presetHand.isEmpty() && !small.isEmpty())
        // The calibration hand: the preset's own size (the untracked emitter draws at the same size).
        assertEquals(height(untracked), height(presetHand), 0.08f * height(untracked), "calibration hand vs preset")
        assertEquals(untrackedLight!!.radiusPx, presetLight!!.radiusPx, 0.01f * untrackedLight.radiusPx)
        // A hand a quarter of that size: a much smaller flame and light (the base is clamped at 0.45).
        assertTrue(height(small) < 0.7f * height(presetHand), "small hand ${height(small)} vs ${height(presetHand)}")
        assertTrue(smallLight!!.radiusPx < 0.6f * presetLight.radiusPx, "light ${smallLight.radiusPx} vs ${presetLight.radiusPx}")
        // The size slider still scales the effect on top.
        assertTrue(height(smallBig) > height(small), "size slider: ${height(smallBig)} vs ${height(small)}")
    }

    @Test
    fun `snow keeps filling the frame when it is locked to a small hand`() {
        // SNOW's area is the frame itself (its emitterRadius is a share of the canvas on each axis, 0.5 = all of it): a
        // small hand must not pack the same flakes into a box around the hand. It draws exactly as on an object track.
        val a = clip()
        val tMs = 5100L
        fun snowFrame(mode: ParticleTrackMode): ParticleFrame {
            val item = emitter(handTrack(0.10f, mode = mode), type = ParticleType.SNOW)
            val st = project(listOf(a), listOf(item))
            val cfg = item.particles!!
            assertEquals(1f, scaleAt(st, item, tMs), 1e-6f, "$mode: snow keeps its size")
            return ParticleSystem.simulate(cfg, tMs, item.trimStartMs + cfg.timeOffsetMs, cw, ch) { poseAt(st, item, it) }
        }
        val onHand = snowFrame(ParticleTrackMode.HAND)
        val onObject = snowFrame(ParticleTrackMode.OBJECT)
        assertEquals(onObject.particleCount, onHand.particleCount, "flakes")
        assertEquals(
            listOf(onObject.left, onObject.top, onObject.right, onObject.bottom),
            listOf(onHand.left, onHand.top, onHand.right, onHand.bottom),
            "extent"
        )
        assertTrue(onHand.right - onHand.left > 0.9f * cw && onHand.bottom - onHand.top > 0.9f * ch, "the flakes cover the frame")
        // Snow is the one effect that fills the frame; every other type locked to a hand is sized by it.
        for (type in ParticleType.entries) {
            val cfg = ParticleEmitterConfig(type = type, tracking = handTrack(0.10f))
            assertEquals(type != ParticleType.SNOW, cfg.sizesByHand(), "$type locked to a hand")
            assertEquals(type == ParticleType.SNOW, type.fillsFrame, "$type fills the frame")
            assertEquals(false, cfg.copy(tracking = handTrack(0.10f, mode = ParticleTrackMode.OBJECT)).sizesByHand(), "$type on an object")
            assertEquals(false, cfg.copy(tracking = null).sizesByHand(), "$type untracked")
        }
    }
}
