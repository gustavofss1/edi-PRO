package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleTrackMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrackSmoothingTest {

    private fun jitter(i: Int, seed: Int): Double {
        var h = i * 374761393 + seed * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return ((h and 0x7fffffff) / 2147483647.0) * 2.0 - 1.0
    }

    private fun trueX(tSec: Double) = 100.0 + 60.0 * tSec + 40.0 * sin(2 * PI * 0.5 * tSec)
    private fun trueY(tSec: Double) = 200.0 - 30.0 * tSec

    /** 30 fps samples over [seconds], noisy by ±[amp] px. */
    private fun noisyTrack(seconds: Double = 4.0, amp: Double = 2.0): List<RawTrackSample> {
        val n = (seconds * 30).toInt()
        return (0..n).map { i ->
            val t = i / 30.0
            RawTrackSample(
                sourceTimeMs = (t * 1000).toLong(),
                x = (trueX(t) + amp * jitter(i, 1)).toFloat(),
                y = (trueY(t) + amp * jitter(i, 2)).toFloat(),
                size = (50.0 + 1.5 * jitter(i, 3)).toFloat(),
                angleDeg = (20.0 * t + jitter(i, 4)).toFloat(),
                confidence = 0.9f
            )
        }
    }

    @Test
    fun mergeOrdersBothPassesAroundTheSeed() {
        fun s(t: Long, c: Float = 0.8f) = RawTrackSample(t, t.toFloat(), 0f, 10f, confidence = c)
        val seed = s(1000L, 1f)
        val merged = TrackSmoothing.merge(
            seed,
            backward = listOf(s(967L), s(933L), s(900L)),
            forward = listOf(s(1000L, 0.99f), s(1033L), s(1067L), s(1033L, 0.95f))
        )
        assertEquals(listOf(900L, 933L, 967L, 1000L, 1033L, 1067L), merged.samples.map { it.sourceTimeMs })
        assertEquals(3, merged.seedIndex)
        assertEquals(1f, merged.samples[3].confidence, "the seed wins its time")
        assertEquals(0.95f, merged.samples[4].confidence, "the more confident duplicate wins")
    }

    @Test
    fun smoothingRemovesNoiseWithoutLag() {
        val raw = noisyTrack()
        val merged = TrackSmoothing.MergedTrack(raw, 0)
        val smooth = TrackSmoothing.smooth(merged, 640, 360)
        assertEquals(raw.size, smooth.samples.size)
        var rawErr = 0.0
        var smErr = 0.0
        var signed = 0.0
        var count = 0
        for (i in 10 until raw.size - 10) {
            val t = raw[i].sourceTimeMs / 1000.0
            val ex = trueX(t)
            rawErr += (raw[i].x - ex) * (raw[i].x - ex)
            val e = smooth.samples[i].x - ex
            smErr += e * e
            signed += e
            count++
        }
        val rawRms = sqrt(rawErr / count)
        val smRms = sqrt(smErr / count)
        assertTrue(smRms < 0.6 * rawRms, "smoothed rms $smRms vs raw $rawRms")
        assertTrue(abs(signed / count) < 0.3, "lag/bias ${signed / count}")
        // Size and angle are smoothed too.
        val sizes = smooth.samples.map { it.size.toDouble() }
        assertTrue(sizes.all { abs(it - 50.0) < 1.2 }, "size noise left: ${sizes.maxOf { abs(it - 50.0) }}")
    }

    @Test
    fun lowConfidenceOutliersAreRejectedButConfidentMotionIsKept() {
        val raw = noisyTrack(amp = 0.5).toMutableList()
        val spike = 60
        raw[spike] = raw[spike].copy(x = raw[spike].x + 60f, confidence = 0.3f)
        val smooth = TrackSmoothing.smooth(TrackSmoothing.MergedTrack(raw, 0), 640, 360)
        val t = raw[spike].sourceTimeMs / 1000.0
        assertTrue(abs(smooth.samples[spike].x - trueX(t)) < 3.0, "spike kept: ${smooth.samples[spike].x} vs ${trueX(t)}")
        assertTrue(smooth.samples[spike].lost, "the rejected sample is marked as a gap")
        // A confident, lasting jump is real motion: followed.
        val jump = noisyTrack(amp = 0.5).mapIndexed { i, s -> if (i >= 70) s.copy(x = s.x + 50f) else s }
        val sj = TrackSmoothing.smooth(TrackSmoothing.MergedTrack(jump, 0), 640, 360)
        val tj = jump[90].sourceTimeMs / 1000.0
        assertTrue(abs(sj.samples[90].x - (trueX(tj) + 50.0)) < 2.0, "jump not followed: ${sj.samples[90].x}")
    }

    @Test
    fun gapsAreBridgedAndEndsHeld() {
        val raw = noisyTrack(amp = 0.3).mapIndexed { i, s ->
            when {
                i in 40..52 -> s.copy(x = 0f, y = 0f, confidence = 0f, lost = true)
                i >= 110 -> s.copy(confidence = 0.05f)
                else -> s
            }
        }
        val smooth = TrackSmoothing.smooth(TrackSmoothing.MergedTrack(raw, 0), 640, 360)
        // Inside the gap the smoother bridges between both sides (the true path is smooth, so it stays close).
        for (i in 40..52) {
            val t = raw[i].sourceTimeMs / 1000.0
            assertTrue(abs(smooth.samples[i].x - trueX(t)) < 4.0, "gap frame $i: ${smooth.samples[i].x} vs ${trueX(t)}")
            assertTrue(abs(smooth.samples[i].y - trueY(t)) < 2.0, "gap frame $i y")
            assertEquals(0f, smooth.samples[i].confidence)
            assertTrue(smooth.samples[i].lost)
        }
        // The low-confidence tail holds the last measurement instead of extrapolating.
        val lastValid = smooth.samples[109]
        for (i in 110 until raw.size) {
            assertEquals(lastValid.x, smooth.samples[i].x)
            assertEquals(lastValid.y, smooth.samples[i].y)
        }
    }

    @Test
    fun anglesAreUnwrappedAcrossTheHalfTurn() {
        val raw = (0..60).map { i ->
            val a = 150.0 + 2.0 * i // crosses 180 at i = 15
            val wrapped = ((a + 180.0) % 360.0) - 180.0
            RawTrackSample(i * 33L, 100f, 100f, 40f, angleDeg = wrapped.toFloat(), confidence = 0.9f)
        }
        val smooth = TrackSmoothing.smooth(TrackSmoothing.MergedTrack(raw, 0), 640, 360)
        for (i in 5..55) {
            val truth = 150.0 + 2.0 * i
            var d = (smooth.samples[i].angleDeg - truth) % 360.0
            if (d > 180) d -= 360.0
            if (d < -180) d += 360.0
            assertTrue(abs(d) < 1.0, "frame $i angle ${smooth.samples[i].angleDeg} vs $truth")
            assertTrue(smooth.samples[i].angleDeg > -180f && smooth.samples[i].angleDeg <= 180f)
        }
    }

    @Test
    fun buildTrackDataNormalisesAndKeepsTheSeedAsReference() {
        val all = noisyTrack(seconds = 2.0)
        val seedIdx = 30
        val seed = all[seedIdx]
        val backward = all.subList(0, seedIdx).reversed()
        val forward = all.subList(seedIdx + 1, all.size)
        val data = TrackSmoothing.buildTrackData(
            seed, backward, forward, frameW = 640, frameH = 360,
            targetClipId = "clip", targetIsOverlay = false, targetUri = "file:///media/clip.mp4",
            mode = ParticleTrackMode.OBJECT, anchor = ParticleAnchor.POINT, followRotation = true
        )
        assertEquals(all.size, data.points.size)
        assertEquals(seedIdx, ParticleTrackResolver.referenceSampleIndex(data))
        assertEquals(data.points[seedIdx].size, data.referenceSize)
        assertEquals(1f, data.scaleAt(seed.sourceTimeMs))
        val p = data.points[seedIdx]
        assertTrue(abs(p.x * 640 - trueX(seed.sourceTimeMs / 1000.0)) < 2.0)
        assertTrue(abs(p.y * 360 - trueY(seed.sourceTimeMs / 1000.0)) < 2.0)
        assertTrue(abs(p.size * 360 - 50.0) < 1.5)
        assertEquals(640, data.frameWidth)
        assertEquals("file:///media/clip.mp4", data.targetUri)
        assertTrue(data.followRotation)
        assertTrue(data.isUsable())
        // Points are time-ordered.
        assertTrue(data.points.zipWithNext().all { (a, b) -> a.sourceTimeMs < b.sourceTimeMs })
    }
}
