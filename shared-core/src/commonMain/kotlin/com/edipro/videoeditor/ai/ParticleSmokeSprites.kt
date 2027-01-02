package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Procedural smoke puff textures: billowy fbm density with a domain-warped silhouette, plus four baked
 * shade maps (light coming from the sprite's top, bottom, left and right, with self-shadowing). A puff can
 * be drawn at any rotation and still be lit from world-up: the renderer turns the light direction into
 * sprite space and blends the two maps that face it. Built once on first use (thread-safe lazy) and shared
 * read-only.
 *
 * Each sprite covers the unit disk of the puff; density is exactly 0 on and outside the circle, so a
 * rotated puff never shows a square edge.
 */
internal object ParticleSmokeSprites {

    const val SIZE = 128
    const val VARIANTS = 6

    /** Indices of the shade maps by where the light comes from, in sprite space (y down). */
    const val FROM_TOP = 0
    const val FROM_BOTTOM = 1
    const val FROM_LEFT = 2
    const val FROM_RIGHT = 3

    /**
     * [density] per variant (peak 1), its [mean] over the unit disk (what a puff's overall opacity scales
     * with), and [shade] per variant and light direction, multiplying the colour.
     */
    class Sprites(val density: Array<FloatArray>, val mean: FloatArray, val shade: Array<Array<FloatArray>>)

    val sprites: Sprites by lazy { build() }

    private fun build(): Sprites {
        val density = Array(VARIANTS) { FloatArray(SIZE * SIZE) }
        val mean = FloatArray(VARIANTS)
        val shade = Array(VARIANTS) { Array(4) { FloatArray(SIZE * SIZE) } }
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
                        billow += amp * (1f - abs(n) * 1.6f)
                        amp *= 0.5f
                        fr *= 2.05f
                    }
                    val detail = (0.5f + 0.62f * billow).coerceIn(0.08f, 1.3f)
                    // Hard guarantee of a zero border even where the warp pushes material outwards.
                    val edge = ParticleLuts.smoothstep(0.999f, 0.80f, r0)
                    val value = body * sqrt(body) * detail * edge
                    d[j * SIZE + i] = value
                    if (value > peak) peak = value
                }
            }
            // Peak 1, with the body lifted a little (gamma) so a puff reads as a volume, not a faint speck.
            val inv = 1f / peak
            for (k in d.indices) d[k] = (d[k] * inv).coerceIn(0f, 1f).pow(BODY_GAMMA)
            var sum = 0.0
            var inside = 0
            for (j in 0 until SIZE) {
                val py = (j + 0.5f) / SIZE * 2f - 1f
                for (i in 0 until SIZE) {
                    val px = (i + 0.5f) / SIZE * 2f - 1f
                    if (px * px + py * py < 1f) {
                        sum += d[j * SIZE + i]
                        inside++
                    }
                }
            }
            mean[v] = (sum / max(1, inside)).toFloat()

            // Shade: material between a texel and the light shadows it; the side facing the light catches it.
            val step = SIZE / 14
            for (dir in 0 until 4) {
                val s = shade[v][dir]
                // Unit step towards the light, in texels.
                val sx = when (dir) { FROM_LEFT -> -1; FROM_RIGHT -> 1; else -> 0 }
                val sy = when (dir) { FROM_TOP -> -1; FROM_BOTTOM -> 1; else -> 0 }
                for (j in 0 until SIZE) {
                    for (i in 0 until SIZE) {
                        var occ = 0f
                        var wsum = 0f
                        for (k in 1..4) {
                            val ii = i + sx * k * step
                            val jj = j + sy * k * step
                            val w = 1f / k
                            if (ii in 0 until SIZE && jj in 0 until SIZE) occ += d[jj * SIZE + ii] * w
                            wsum += w
                        }
                        occ /= wsum
                        // Position along the light direction: -1 on the lit side, +1 on the far side.
                        val px = (i + 0.5f) / SIZE * 2f - 1f
                        val py = (j + 0.5f) / SIZE * 2f - 1f
                        val away = -(px * sx + py * sy)
                        // A clear key: the side of each puff facing the light is bright, the far side in shade.
                        val lit = 1.14f - 0.6f * occ - 0.18f * away
                        s[j * SIZE + i] = max(0.42f, lit.coerceAtMost(1.3f))
                    }
                }
            }
        }
        return Sprites(density, mean, shade)
    }

    /** Gamma applied to the normalised density: < 1 fills the body of the puff. */
    private const val BODY_GAMMA = 0.8f
}
