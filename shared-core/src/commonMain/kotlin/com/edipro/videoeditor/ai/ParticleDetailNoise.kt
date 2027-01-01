package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * Tileable 4-channel fractal noise for the full-resolution detail that low-resolution particle layers
 * cannot carry: the licking edges of a flame, the wispy texture inside smoke. Built once (thread-safe lazy)
 * and read-only afterwards, so concurrent renders share it.
 *
 * Coordinates are in tiles (1 tile = [SIZE] texels) and wrap, so the texture can scroll forever. Each
 * channel is an independent fbm field (3 octaves of periodic gradient noise, 8 to 32 cells per tile),
 * normalised to a peak of 1.
 */
internal object ParticleDetailNoise {

    const val SIZE = 128
    const val CHANNELS = 4
    /** Cells per tile of the finest octave (its features are 1 / FINEST_CELLS of a tile). */
    const val FINEST_CELLS = 32
    private const val MASK = SIZE - 1

    val texture: FloatArray by lazy { build() }

    /**
     * Bilinear sample of all four channels at (u, v) tiles into out[0..3]. [tex] is [texture], passed in so
     * hot loops read the lazy property once.
     */
    fun sample(tex: FloatArray, u: Float, v: Float, out: FloatArray) {
        val x = u * SIZE - 0.5f
        val y = v * SIZE - 0.5f
        val fx0 = floor(x)
        val fy0 = floor(y)
        val fx = x - fx0
        val fy = y - fy0
        val ix = fx0.toInt() and MASK
        val iy = fy0.toInt() and MASK
        val ix1 = (ix + 1) and MASK
        val iy1 = (iy + 1) and MASK
        val a = (iy * SIZE + ix) * CHANNELS
        val b = (iy * SIZE + ix1) * CHANNELS
        val c = (iy1 * SIZE + ix) * CHANNELS
        val d = (iy1 * SIZE + ix1) * CHANNELS
        for (k in 0 until CHANNELS) {
            val top = tex[a + k] + (tex[b + k] - tex[a + k]) * fx
            val bot = tex[c + k] + (tex[d + k] - tex[c + k]) * fx
            out[k] = top + (bot - top) * fy
        }
    }

    private fun build(): FloatArray {
        val out = FloatArray(SIZE * SIZE * CHANNELS)
        for (ch in 0 until CHANNELS) {
            var peak = 1e-6f
            for (j in 0 until SIZE) {
                for (i in 0 until SIZE) {
                    var sum = 0f
                    var amp = 1f
                    var norm = 0f
                    for (o in 0 until 3) {
                        val cells = 8 shl o
                        val x = (i + 0.5f) * cells / SIZE
                        val y = (j + 0.5f) * cells / SIZE
                        sum += amp * periodicNoise(x, y, cells, ch * 131 + o * 17 + 5)
                        norm += amp
                        amp *= 0.55f
                    }
                    val v = sum / norm
                    out[(j * SIZE + i) * CHANNELS + ch] = v
                    peak = max(peak, abs(v))
                }
            }
            val inv = 1f / peak
            for (k in 0 until SIZE * SIZE) out[k * CHANNELS + ch] *= inv
        }
        return out
    }

    /** 2D gradient noise (quintic fade) whose lattice repeats every [period] cells. */
    private fun periodicNoise(x: Float, y: Float, period: Int, salt: Int): Float {
        val fx0 = floor(x)
        val fy0 = floor(y)
        val ix = fx0.toInt()
        val iy = fy0.toInt()
        val fx = x - fx0
        val fy = y - fy0
        val ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f)
        val uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f)
        val v00 = grad(ix, iy, period, salt, fx, fy)
        val v10 = grad(ix + 1, iy, period, salt, fx - 1f, fy)
        val v01 = grad(ix, iy + 1, period, salt, fx, fy - 1f)
        val v11 = grad(ix + 1, iy + 1, period, salt, fx - 1f, fy - 1f)
        val top = v00 + (v10 - v00) * ux
        val bot = v01 + (v11 - v01) * ux
        return top + (bot - top) * uy
    }

    private fun grad(cx: Int, cy: Int, period: Int, salt: Int, dx: Float, dy: Float): Float {
        val px = cx.mod(period)
        val py = cy.mod(period)
        val h = ParticleNoise.mix(px * 0x1B873593 + ParticleNoise.mix(py * 0x5BD1E995.toInt() + salt * 0x68E31DA4))
        val a = (h ushr 8) * (ParticleEffects.TWO_PI / 16_777_216f)
        return cos(a) * dx + sin(a) * dy
    }
}
