package com.edipro.videoeditor.ai

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Procedural smoke puff textures: billowy fbm density with a domain-warped silhouette, plus a baked
 * "lit from above" shade channel. Built once on first use (thread-safe lazy) and shared read-only.
 *
 * Each sprite covers the unit disk of the puff; density is exactly 0 on and outside the circle, so a
 * rotated puff never shows a square edge.
 */
internal object ParticleSmokeSprites {

    const val SIZE = 128
    const val VARIANTS = 6

    class Sprites(val density: Array<FloatArray>, val shade: Array<FloatArray>)

    val sprites: Sprites by lazy { build() }

    private fun build(): Sprites {
        val density = Array(VARIANTS) { FloatArray(SIZE * SIZE) }
        val shade = Array(VARIANTS) { FloatArray(SIZE * SIZE) }
        for (v in 0 until VARIANTS) {
            val d = density[v]
            val z = 3.7f + v * 11.31f
            val ox = v * 2.917f
            val oy = -v * 1.733f
            var peak = 1e-6f
            for (j in 0 until SIZE) {
                val py = (j + 0.5f) / SIZE * 2f - 1f
                for (i in 0 until SIZE) {
                    val px = (i + 0.5f) / SIZE * 2f - 1f
                    val r0 = sqrt(px * px + py * py)
                    if (r0 >= 0.999f) {
                        d[j * SIZE + i] = 0f
                        continue
                    }
                    // Domain warp gives irregular, cauliflower-like outlines instead of a round blob.
                    val wx = ParticleNoise.fbm3(px * 1.35f + ox, py * 1.35f + oy, z, 3)
                    val wy = ParticleNoise.fbm3(px * 1.35f + ox + 7.7f, py * 1.35f + oy - 3.1f, z + 1.9f, 3)
                    val qx = px + 0.42f * wx
                    val qy = py + 0.42f * wy
                    val rq = sqrt(qx * qx + qy * qy)
                    val body = ParticleLuts.smoothstep(0.98f, 0.05f, rq)
                    // Billowy detail: |noise| octaves (turbulence) read as rolling smoke.
                    var billow = 0f
                    var amp = 0.55f
                    var fr = 2.2f
                    for (o in 0 until 4) {
                        val n = ParticleNoise.noise3(qx * fr + ox + o * 3.1f, qy * fr + oy - o * 1.7f, z + o * 0.77f)
                        billow += amp * (1f - kotlin.math.abs(n) * 1.6f)
                        amp *= 0.5f
                        fr *= 2.05f
                    }
                    val detail = (0.5f + 0.62f * billow).coerceIn(0.08f, 1.3f)
                    // Hard guarantee of a zero border even where the warp pushes material outwards.
                    val edge = ParticleLuts.smoothstep(0.999f, 0.80f, r0)
                    val value = body * kotlin.math.sqrt(body) * detail * edge
                    d[j * SIZE + i] = value
                    if (value > peak) peak = value
                }
            }
            val inv = 1f / peak
            for (k in d.indices) d[k] = (d[k] * inv).coerceIn(0f, 1f)

            // Shade: light comes from above (-y). Material above a texel shadows it; tops catch light.
            val s = shade[v]
            val step = SIZE / 14
            for (j in 0 until SIZE) {
                for (i in 0 until SIZE) {
                    var occ = 0f
                    var wsum = 0f
                    for (k in 1..4) {
                        val jj = j - k * step
                        val w = 1f / k
                        if (jj >= 0) occ += d[jj * SIZE + i] * w
                        wsum += w
                    }
                    occ /= wsum
                    val py = (j + 0.5f) / SIZE * 2f - 1f
                    val lit = 1.04f - 0.48f * occ - 0.08f * py
                    s[j * SIZE + i] = max(0.45f, lit.coerceAtMost(1.15f))
                }
            }
        }
        return Sprites(density, shade)
    }
}
