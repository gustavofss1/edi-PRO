package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleLightConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Track confidence downstream: while the tracked target is lost the emitter stops spawning (a short fade), its light
 * goes out with it, particles already emitted live on, and both come back when the target is found again. Also the
 * light reach on the canvas short side, the frame the desktop shows (track read on the shown frame) and the emitter
 * waiting on its target when the target clip is not on screen.
 */
class ParticleTrackConfidenceTest {

    private val w = 360
    private val h = 640

    /** 30 fps samples over [0, 6000]: seen, lost on [lostFrom, foundAt), seen again. */
    private fun track(lostFrom: Long = 2000L, foundAt: Long = 4000L, frameMs: Float = 1000f / 30f): ParticleTrackData {
        val pts = (0..180).map { n ->
            val t = n * 1000L / 30L
            val lost = t in lostFrom until foundAt
            ParticleTrackPoint(t, 0.1f + 0.2f * n / 180f, 0.5f, 0.12f, 0f, if (lost) 0f else if (n == 30) 1f else 0.95f)
        }
        return ParticleTrackData(
            targetClipId = "A", targetUri = "file:///media/A.mp4", frameWidth = w, frameHeight = h,
            mode = ParticleTrackMode.HAND, referenceSize = 0.12f, points = pts, sourceFrameMs = frameMs
        )
    }

    private fun firstAtOrAfter(t: ParticleTrackData, ms: Long): Long = t.points.first { it.sourceTimeMs >= ms }.sourceTimeMs

    // ------------------------------------------------------------------------------------------------
    // Presence
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `presence fades out over 150 ms from the first lost frame and back in when the target is found`() {
        val tr = track()
        val lostAt = firstAtOrAfter(tr, 2000L)
        val foundAt = firstAtOrAfter(tr, 4000L)
        assertEquals(1f, tr.presenceAt(0L))
        assertEquals(1f, tr.presenceAt(lostAt - 1L), "still seen on the last frame before the loss")
        assertEquals(0.5f, tr.presenceAt(lostAt + 75L), 1e-3f)
        assertEquals(0f, tr.presenceAt(lostAt + 150L))
        assertEquals(0f, tr.presenceAt(foundAt - 1L))
        assertEquals(0f, tr.presenceAt(foundAt))
        assertEquals(0.5f, tr.presenceAt(foundAt + 75L), 1e-3f)
        assertEquals(1f, tr.presenceAt(foundAt + 150L))
        assertEquals(1f, tr.presenceAt(99_999L), "after the last point: its state")
        // Continuous everywhere: no step larger than the fade rate allows.
        var prev = tr.presenceAt(-50L)
        for (t in -49L..6100L) {
            val p = tr.presenceAt(t)
            assertTrue(abs(p - prev) <= 1f / 150f + 1e-6f, "presence jumps at $t: $prev -> $p")
            prev = p
        }
    }

    @Test
    fun `a short loss only dips the presence, and a track that starts lost starts without emission`() {
        val dip = track(lostFrom = 2000L, foundAt = 2040L)
        val lostAt = firstAtOrAfter(dip, 2000L)
        val foundAt = firstAtOrAfter(dip, 2040L)
        val bottom = dip.presenceAt(foundAt)
        assertEquals(1f - (foundAt - lostAt) / 150f, bottom, 1e-3f)
        assertTrue(bottom > 0.5f, "two lost frames must not switch the emitter off ($bottom)")
        assertEquals(1f, dip.presenceAt(foundAt + 150L))

        val late = track(lostFrom = -1L, foundAt = 1000L)
        assertEquals(0f, late.presenceAt(0L))
        assertEquals(0f, late.presenceAt(-500L), "before the first point: its state (lost)")
        assertEquals(1f, late.presenceAt(firstAtOrAfter(late, 1000L) + 150L))
    }

    @Test
    fun `a track that always sees its target, and an old track without confidences, emit fully`() {
        val seen = track(lostFrom = 99_000L, foundAt = 99_000L)
        for (t in listOf(-100L, 0L, 1234L, 6000L, 70_000L)) assertEquals(1f, seen.presenceAt(t))
        val old = seen.copy(points = seen.points.map { it.copy(confidence = 1f) }, sourceFrameMs = 0f)
        assertEquals(1f, old.presenceAt(3000L))
    }

    // ------------------------------------------------------------------------------------------------
    // Shown frame
    // ------------------------------------------------------------------------------------------------

    @Test
    fun `the track is read at the frame a first-frame-at-or-after decoder shows`() {
        val tr = track(lostFrom = 99_000L, foundAt = 99_000L)
        // 30 fps: frames at 0, 33.3, 66.7 ... stored floored (0, 33, 66, 100, ...).
        assertEquals(1033L, tr.shownSampleTimeMs(1033L), "on a frame")
        assertEquals(1066L, tr.shownSampleTimeMs(1034L), "just past a frame: the next one")
        assertEquals(1066L, tr.shownSampleTimeMs(1050L))
        assertEquals(1066L, tr.shownSampleTimeMs(1066L))
        assertEquals(1100L, tr.shownSampleTimeMs(1067L))
        // Without a known frame interval (older tracks): the time itself.
        val old = tr.copy(sourceFrameMs = 0f)
        assertEquals(1034L, old.shownSampleTimeMs(1034L))
        // Outside the tracked range: held ends, unchanged.
        assertEquals(-40L, tr.shownSampleTimeMs(-40L))
        assertEquals(9000L, tr.shownSampleTimeMs(9000L))
    }

    @Test
    fun `a track analysed below the source rate is read on the source frame grid between its points`() {
        // A 60 fps source analysed every other frame (points every 33.3 ms), frame interval 16.7 ms.
        val pts = (0..60).map { n -> ParticleTrackPoint(n * 2000L / 60L, n / 60f, 0.5f, 0.1f) }
        val tr = ParticleTrackData(targetClipId = "A", points = pts, sourceFrameMs = 1000f / 60f)
        // Points at 1000 (frame 60) and 1033 (frame 62); frame 61 (1016.67 ms, stored as 1016) was not analysed.
        assertEquals(1000L, tr.shownSampleTimeMs(1000L))
        assertEquals(1016L, tr.shownSampleTimeMs(1001L), "frame 61, between the points")
        assertEquals(1016L, tr.shownSampleTimeMs(1016L))
        assertEquals(1033L, tr.shownSampleTimeMs(1017L), "1017 is past frame 61: frame 62, the next point")
        // Every instant: the frame it reads is the first real frame at or after the asked time.
        for (t in 1L..1999L) {
            val shown = tr.shownSampleTimeMs(t)
            val frameIdx = kotlin.math.ceil(t * 60.0 / 1000.0 - 1e-9).toLong()
            assertEquals(frameIdx * 1000L / 60L, shown, "at $t")
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Simulation and light
    // ------------------------------------------------------------------------------------------------

    private fun poseWithEmission(emission: (Long) -> Float): (Long) -> ParticleEmitterPose =
        { ms -> ParticleEmitterPose(w * 0.5f, h * 0.6f, emission = emission(ms)) }

    /** Emission 1 before [lost] ms, fading to 0 over 150 ms, 0 until [found] ms, back to 1 over 150 ms. */
    private fun gate(ms: Long, lost: Long = 2000L, found: Long = 8000L): Float = when {
        ms < lost -> 1f
        ms < lost + 150L -> 1f - (ms - lost) / 150f
        ms < found -> 0f
        ms < found + 150L -> (ms - found) / 150f
        else -> 1f
    }

    @Test
    fun `a lost target stops new particles while the ones already emitted live on, and they come back`() {
        for (type in ParticleType.entries.filter { !ParticleTuning.attachedToEmitter(it) }) {
            val cfg = ParticleEmitterConfig(type = type, seed = 11)
            val maxLifeMs = (ParticleTuning.maxLifeSec(ParticleTuning.safeConfig(cfg)) * 1000.0).toLong()
            val found = 2150L + maxLifeMs + 600L
            val always = poseWithEmission { 1f }
            val gated = poseWithEmission { gate(it, found = found) }
            fun count(t: Long, pose: (Long) -> ParticleEmitterPose) = ParticleSystem.simulate(cfg, t, 0L, w, h, pose).particleCount
            // Before the loss: the very same frame.
            assertEquals(count(1900L, always), count(1900L, gated), "$type before the loss")
            // After the loss: never more particles than without it, and soon fewer; the ones born before the loss
            // are still there right after it.
            val afterTimes = (2200L..3400L step 200L).toList()
            assertTrue(afterTimes.all { count(it, gated) <= count(it, always) }, "$type")
            assertTrue(afterTimes.any { count(it, gated) < count(it, always) }, "$type never thins out")
            assertTrue(count(2200L, gated) > 0, "$type: the particles already emitted vanished with the loss")
            // Long after: nothing is born any more, so everything has died out (the sparks' hot spot has shrunk away).
            val dead = ParticleSystem.simulate(cfg, found - 200L, 0L, w, h, gated)
            val hotSpot = if (type == ParticleType.SPARKS) 1 else 0
            assertTrue(dead.particleCount <= hotSpot, "$type keeps emitting while lost (${dead.particleCount})")
            // Found again: particles are born again.
            assertTrue((found + 200L..found + 4000L step 300L).any { count(it, gated) > hotSpot }, "$type does not come back")
        }
    }

    @Test
    fun `particles born before the loss do not depend on where the lost emitter waits`() {
        // Both poses agree until the loss; afterwards one waits where the target left and the other jumps away. With
        // the target lost nothing new is born, so the particles on screen are the same ones, drawn the same.
        val base = ParticleEmitterPose(w * 0.5f, h * 0.6f)
        val waits: (Long) -> ParticleEmitterPose = { ms -> if (ms < 2000L) base else base.copy(emission = 0f) }
        val jumps: (Long) -> ParticleEmitterPose = { ms ->
            when {
                ms < 2000L -> base
                ms < 2010L -> base.copy(emission = 0f)
                else -> ParticleEmitterPose(w * 0.1f, h * 0.1f, emission = 0f)
            }
        }
        for (type in listOf(ParticleType.SMOKE, ParticleType.MAGIC_DUST, ParticleType.BUBBLES)) {
            val cfg = ParticleEmitterConfig(type = type, seed = 5)
            val a = IntArray(w * h)
            val b = IntArray(w * h)
            val fa = ParticleSystem.simulate(cfg, 2600L, 0L, w, h, waits)
            ParticleSystem.simulate(cfg, 3300L, 0L, w, h, jumps) // any order
            ParticleRenderer.compositeInto(fa, a, w, h)
            ParticleRenderer.compositeInto(ParticleSystem.simulate(cfg, 2600L, 0L, w, h, jumps), b, w, h)
            assertTrue(fa.particleCount > 0, "$type")
            assertTrue(a.contentEquals(b), "$type: particles emitted before the loss changed")
        }
    }

    @Test
    fun `the energy orb and lightning go out with the emission, and the light goes out with them`() {
        for (type in listOf(ParticleType.ENERGY, ParticleType.LIGHTNING)) {
            val cfg = ParticleEmitterConfig(type = type, seed = 3)
            val lostFrame = ParticleSystem.simulate(cfg, 3000L, 0L, w, h, poseWithEmission { gate(it) })
            assertTrue(lostFrame.isEmpty(), "$type still drawn while its target is lost")
            val back = (8200L..9800L step 100L).count { !ParticleSystem.simulate(cfg, it, 0L, w, h, poseWithEmission { t -> gate(t) }).isEmpty() }
            assertTrue(back > 0, "$type does not come back")
        }
        for (type in ParticleType.entries.filter { it.defaultLightOn }) {
            val cfg = ParticleEmitterConfig(type = type, seed = 3)
            val pose = ParticleEmitterPose(w * 0.5f, h * 0.6f)
            for (t in longArrayOf(2400L, 3000L, 4321L)) {
                val full = assertNotNull(ParticleSystem.lightAt(cfg, t, 0L, pose, w, h)).intensity
                val half = assertNotNull(ParticleSystem.lightAt(cfg, t, 0L, pose.copy(emission = 0.5f), w, h)).intensity
                val off = assertNotNull(ParticleSystem.lightAt(cfg, t, 0L, pose.copy(emission = 0f), w, h)).intensity
                assertEquals(0.5f * full, half, 1e-4f * full + 1e-6f, "$type light at half emission")
                assertEquals(0f, off, "$type casts light while its target is lost")
            }
        }
    }

    @Test
    fun `an emitter that is not tracked renders exactly as before`() {
        // emission defaults to 1: no draw, no thinning.
        for (type in ParticleType.entries) {
            val cfg = ParticleEmitterConfig(type = type, seed = 9)
            val p1 = ParticleEmitterPose(w * 0.4f, h * 0.5f)
            val p2 = p1.copy(emission = 1f)
            val a = IntArray(w * h)
            val b = IntArray(w * h)
            ParticleRenderer.compositeInto(ParticleSystem.simulate(cfg, 2500L, 0L, w, h) { p1 }, a, w, h)
            ParticleRenderer.compositeInto(ParticleSystem.simulate(cfg, 2500L, 0L, w, h) { p2 }, b, w, h)
            assertTrue(a.contentEquals(b), "$type")
        }
    }

    @Test
    fun `light reach follows the canvas short side, so portrait and landscape keep the same light to particle ratio`() {
        val cfg = ParticleEmitterConfig(type = ParticleType.FIRE, light = ParticleLightConfig(enabled = true, radius = 0.62f))
        val pose = ParticleEmitterPose(500f, 500f, scale = 1.5f)
        val portrait = assertNotNull(ParticleSystem.lightAt(cfg, 2000L, 0L, pose, 1080, 1920))
        val landscape = assertNotNull(ParticleSystem.lightAt(cfg, 2000L, 0L, pose, 1920, 1080))
        assertEquals(0.62f * 1080f * 1.5f, landscape.radiusPx, 0.01f, "16:9 keeps its reach (the height is the short side)")
        assertEquals(landscape.radiusPx, portrait.radiusPx, 0.01f, "9:16 reaches as far relative to the particles as 16:9")
        val square = assertNotNull(ParticleSystem.lightAt(cfg, 2000L, 0L, pose, 1080, 1080))
        assertEquals(landscape.radiusPx, square.radiusPx, 0.01f)
    }

    // ------------------------------------------------------------------------------------------------
    // Resolver: emission from the track, held pose when the target is not on screen
    // ------------------------------------------------------------------------------------------------

    private fun clip(id: String, durMs: Long = 6000L) = MainClip(
        id = id, uriString = "file:///media/$id.mp4", displayName = id, kind = MediaKind.VIDEO, sourceDurationMs = 20_000L,
        trimStartMs = 0L, trimEndMs = durMs
    )

    private fun emitter(startMs: Long, durMs: Long, tracking: ParticleTrackData?) = OverlayItem(
        id = "em", type = OverlayType.PARTICLES, displayName = "Fogo", startMs = startMs, sourceDurationMs = durMs, trimEndMs = durMs,
        particles = ParticleEmitterConfig(type = ParticleType.FIRE, tracking = tracking)
    )

    private fun project(clips: List<MainClip>, item: OverlayItem) = ProjectState(
        mainClips = clips,
        overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))),
        canvasBackground = CanvasBackgroundConfig(fitMode = MainClipFitMode.FILL)
    )

    @Test
    fun `the emitter pose carries the target presence`() {
        val tr = track()
        val item = emitter(0L, 6000L, tr)
        val st = project(listOf(clip("A")), item)
        val cfg = item.particles!!
        fun em(t: Long) = ParticleTrackResolver.emitterPoseAt(st, item, cfg, t, w, h, pixelSnap = true).emission
        assertEquals(1f, em(1000L))
        assertEquals(0f, em(3000L))
        assertEquals(1f, em(5000L))
        val lostAt = firstAtOrAfter(tr, 2000L)
        assertEquals(0.5f, em(lostAt + 75L), 0.25f)
        // The android timing (no frame snap) gives the same presence on frame times.
        assertEquals(0f, ParticleTrackResolver.emitterPoseAt(st, item, cfg, 3000L, w, h, pixelSnap = false).emission)
        // Not tracked: always 1.
        val plain = item.copy(particles = cfg.copy(tracking = null))
        assertEquals(1f, ParticleTrackResolver.emitterPoseAt(st, plain, plain.particles!!, 3000L, w, h, pixelSnap = true).emission)
    }

    @Test
    fun `an emitter outliving its tracked clip waits on the target instead of jumping to the centre`() {
        val tr = track(lostFrom = 99_000L, foundAt = 99_000L)
        val a = clip("A", durMs = 3000L)
        val b = clip("B", durMs = 4000L)
        val item = emitter(1000L, 5000L, tr)
        val st = project(listOf(a, b), item)
        val cfg = item.particles!!
        val last = ParticleTrackResolver.emitterPoseAt(st, item, cfg, 1950L, w, h, pixelSnap = true) // 2950 ms: clip A
        val after = ParticleTrackResolver.emitterPoseAt(st, item, cfg, 2050L, w, h, pixelSnap = true) // 3050 ms: clip B
        assertTrue(hypot(after.x - last.x, after.y - last.y) < 4f, "jumped from (${last.x}, ${last.y}) to (${after.x}, ${after.y})")
        assertTrue(abs(after.x - w * 0.5f) > 20f, "the emitter went to the canvas centre")
        // Deleting the tracked clip: the emitter stays at the clicked spot on a plainly placed frame, not the centre.
        val gone = project(listOf(b), item)
        val ref = tr.points[ParticleTrackResolver.referenceSampleIndex(tr)]
        val p = ParticleTrackResolver.emitterPoseAt(gone, item, cfg, 500L, w, h, pixelSnap = true)
        assertEquals(ref.x * w, p.x, 1f)
        assertEquals(ref.y * h, p.y, 1f)
        assertEquals(1f, p.emission)
    }
}
