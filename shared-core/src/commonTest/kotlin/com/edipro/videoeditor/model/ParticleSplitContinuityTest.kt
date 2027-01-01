package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.ParticleRenderer
import com.edipro.videoeditor.ai.ParticleSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Splitting an emitter must not restart or jump its particles: both halves share the emitter's sim clock
 * (trimStartMs + localMs + timeOffsetMs), so at any project time either half renders exactly what the
 * unsplit emitter would.
 */
class ParticleSplitContinuityTest {

    private val w = 180
    private val h = 320
    private val pose = ParticleEmitterPose(x = w * 0.5f, y = h * 0.6f)

    private fun emitter(type: ParticleType, prewarm: Boolean, timeOffsetMs: Long = 0L) = OverlayItem(
        id = "emitter-${type.name}",
        type = OverlayType.PARTICLES,
        displayName = type.label,
        startMs = 1_000L,
        sourceDurationMs = 600_000L,
        trimStartMs = 0L,
        trimEndMs = 5_000L,
        particles = ParticleEmitterConfig(type = type, seed = 11, prewarm = prewarm, timeOffsetMs = timeOffsetMs)
    )

    private fun render(item: OverlayItem, projectMs: Long): IntArray {
        val cfg = item.particles!!
        val localMs = projectMs - item.startMs
        val simOrigin = item.trimStartMs + cfg.timeOffsetMs
        val frame = ParticleSystem.simulate(cfg, localMs, simOrigin, w, h) { pose }
        val px = IntArray(w * h) { -0xdfd7cd } // 0xFF202833
        ParticleRenderer.compositeInto(frame, px, w, h)
        return px
    }

    private fun light(item: OverlayItem, projectMs: Long) =
        ParticleSystem.lightAt(item.particles!!, projectMs - item.startMs, item.trimStartMs + item.particles!!.timeOffsetMs, pose, w, h)

    private fun split(state: ProjectState, itemId: String, atMs: Long): ProjectState {
        val outcome = ClipSplitHelper.splitAtPlayhead(
            state.copy(playheadMs = atMs, selection = SelectionTarget.OverlayItemTarget("t1", itemId))
        )
        assertIs<SplitOutcome.Success>(outcome, "split at $atMs ms was rejected")
        return outcome.updatedState
    }

    @Test
    fun `split halves render exactly like the unsplit emitter`() {
        val times = longArrayOf(1_000L, 1_640L, 2_480L, 3_129L, 3_130L, 3_131L, 3_400L, 4_150L, 4_999L, 5_990L)
        for (type in ParticleType.entries) for (prewarm in listOf(true, false)) for (offset in longArrayOf(0L, 730L)) {
            val item = emitter(type, prewarm, offset)
            val state = ProjectState(overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))))
            val parts = split(state, item.id, 3_130L).overlayTracks.single().items
            assertEquals(2, parts.size)
            val (left, right) = parts
            assertEquals(3_130L, right.startMs)
            assertEquals(item.particles, left.particles)
            assertEquals(item.particles, right.particles)
            val what = "$type prewarm=$prewarm offset=$offset"
            for (t in times) {
                val reference = render(item, t)
                assertContentEquals(reference, render(left, t), "$what: left half at $t ms")
                assertContentEquals(reference, render(right, t), "$what: right half at $t ms")
                assertEquals(light(item, t), light(left, t), "$what: left light at $t ms")
                assertEquals(light(item, t), light(right, t), "$what: right light at $t ms")
            }
        }
    }

    @Test
    fun `splitting twice keeps one continuous emitter`() {
        for (type in listOf(ParticleType.FIRE, ParticleType.SMOKE, ParticleType.LIGHTNING, ParticleType.CONFETTI)) {
            val item = emitter(type, prewarm = false)
            var state = ProjectState(overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = listOf(item))))
            state = split(state, item.id, 2_400L)
            val secondId = state.overlayTracks.single().items[1].id
            state = split(state, secondId, 4_100L)
            val parts = state.overlayTracks.single().items
            assertEquals(3, parts.size)
            for (t in longArrayOf(1_010L, 2_399L, 2_400L, 3_000L, 4_099L, 4_100L, 5_500L)) {
                val owner = parts.last { t >= it.startMs }
                assertContentEquals(render(item, t), render(owner, t), "$type at $t ms (part starting at ${owner.startMs})")
                assertEquals(
                    ParticleSystem.simTimeMs(item, t - item.startMs),
                    ParticleSystem.simTimeMs(owner, t - owner.startMs),
                    "$type sim clock at $t ms"
                )
            }
        }
    }
}
