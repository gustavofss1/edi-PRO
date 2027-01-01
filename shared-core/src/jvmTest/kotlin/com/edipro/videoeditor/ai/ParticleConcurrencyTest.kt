package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Preview and export render emitters from several threads at once (desktop preview on Dispatchers.IO,
 * export bands, Android preview on Dispatchers.Default). Renders must not share mutable state.
 */
class ParticleConcurrencyTest {

    private val w = 270
    private val h = 480

    private fun render(type: ParticleType, localMs: Long): IntArray {
        val cfg = ParticleEmitterConfig(type = type, seed = 5)
        val pose: (Long) -> ParticleEmitterPose = { ms -> ParticleEmitterPose(w * 0.5f + ms * 0.01f, h * 0.55f) }
        val frame = ParticleSystem.simulate(cfg, localMs, 250L, w, h, pose)
        val px = IntArray(w * h) { -0xcfcfd0 } // 0xFF303030
        ParticleRenderer.compositeInto(frame, px, w, h)
        val layers = ParticleRenderer.renderLayers(frame)
        // Fold the layers into the result so they are checked too.
        layers?.additive?.let { add -> for (i in add.indices step 97) px[i % px.size] = px[i % px.size] xor add[i] }
        layers?.normal?.let { n -> for (i in n.indices step 89) px[i % px.size] = px[i % px.size] xor n[i] }
        return px
    }

    @Test
    fun `concurrent renders match sequential renders pixel for pixel`() {
        val jobs = ParticleType.entries.flatMap { type -> listOf(0L, 900L, 2_750L, 6_100L).map { type to it } }
        val expected = jobs.associateWith { (type, t) -> render(type, t) }
        val pool = Executors.newFixedThreadPool(6)
        try {
            repeat(3) { round ->
                val futures = jobs.shuffled(Random(round)).map { job -> job to pool.submit(Callable { render(job.first, job.second) }) }
                for ((job, future) in futures) {
                    assertArrayEquals("${job.first} at ${job.second} ms (round $round)", expected.getValue(job), future.get(60, TimeUnit.SECONDS))
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
