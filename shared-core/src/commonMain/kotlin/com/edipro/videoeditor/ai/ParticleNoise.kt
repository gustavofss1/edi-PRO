package com.edipro.videoeditor.ai

import kotlin.math.floor

/**
 * Stateless random numbers and smooth noise for the particle system.
 *
 * Everything here is a pure function of its arguments (no tables that change, no shared state), so
 * any particle can be evaluated at any time, on any thread, in any order, and always gives the same
 * answer. That is what makes scrubbing, preview and export agree pixel for pixel.
 */
internal object ParticleNoise {

    private const val GOLDEN = -0x61c88647 // 0x9E3779B9

    /** 32-bit integer mixer ("lowbias32"): good avalanche, cheap. */
    fun mix(x: Int): Int {
        var h = x
        h = h xor (h ushr 16)
        h *= 0x7feb352d
        h = h xor (h ushr 15)
        h *= -0x7b935975 // 0x846ca68b
        h = h xor (h ushr 16)
        return h
    }

    /** Hash of (seed, stream, index). [stream] separates independent particle families of one emitter. */
    fun hash(seed: Int, stream: Int, index: Long): Int {
        var h = mix(seed * GOLDEN + stream * 0x27d4eb2f)
        h = mix(h xor index.toInt())
        h = mix(h + (index ushr 32).toInt() * GOLDEN)
        return h
    }

    /** k-th uniform number in [0, 1) derived from a particle hash. */
    fun u01(h: Int, k: Int): Float = (mix(h + k * GOLDEN) ushr 8) * (1f / 16_777_216f)

    /** k-th uniform number in [-1, 1). */
    fun s11(h: Int, k: Int): Float = u01(h, k) * 2f - 1f

    // ---------------------------------------------------------------------------------------------
    // Gradient noise (Perlin style) with analytic derivatives.
    // ---------------------------------------------------------------------------------------------

    private val GX = floatArrayOf(1f, -1f, 1f, -1f, 1f, -1f, 1f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, -1f, 0f)
    private val GY = floatArrayOf(1f, 1f, -1f, -1f, 0f, 0f, 0f, 0f, 1f, -1f, 1f, -1f, 1f, -1f, 1f, -1f)
    private val GZ = floatArrayOf(0f, 0f, 0f, 0f, 1f, 1f, -1f, -1f, 1f, 1f, -1f, -1f, 0f, 1f, 0f, -1f)

    private fun lattice(ix: Int, iy: Int, iz: Int): Int =
        mix(ix * 0x1B873593 + mix(iy * 0x5BD1E995.toInt() + mix(iz * 0x68E31DA4 + 0x2F0B3A49))) and 15

    /**
     * 3D gradient noise in about [-1, 1]. When [grad] is not null, the partial derivatives
     * d/dx, d/dy, d/dz are written to grad[0..2] (used for curl turbulence).
     */
    fun noise3(x: Float, y: Float, z: Float, grad: FloatArray? = null): Float {
        val fx0 = floor(x)
        val fy0 = floor(y)
        val fz0 = floor(z)
        val ix = fx0.toInt()
        val iy = fy0.toInt()
        val iz = fz0.toInt()
        val fx = x - fx0
        val fy = y - fy0
        val fz = z - fz0

        val ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f)
        val uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f)
        val uz = fz * fz * fz * (fz * (fz * 6f - 15f) + 10f)

        val ga = lattice(ix, iy, iz)
        val gb = lattice(ix + 1, iy, iz)
        val gc = lattice(ix, iy + 1, iz)
        val gd = lattice(ix + 1, iy + 1, iz)
        val ge = lattice(ix, iy, iz + 1)
        val gf = lattice(ix + 1, iy, iz + 1)
        val gg = lattice(ix, iy + 1, iz + 1)
        val gh = lattice(ix + 1, iy + 1, iz + 1)

        val va = GX[ga] * fx + GY[ga] * fy + GZ[ga] * fz
        val vb = GX[gb] * (fx - 1f) + GY[gb] * fy + GZ[gb] * fz
        val vc = GX[gc] * fx + GY[gc] * (fy - 1f) + GZ[gc] * fz
        val vd = GX[gd] * (fx - 1f) + GY[gd] * (fy - 1f) + GZ[gd] * fz
        val ve = GX[ge] * fx + GY[ge] * fy + GZ[ge] * (fz - 1f)
        val vf = GX[gf] * (fx - 1f) + GY[gf] * fy + GZ[gf] * (fz - 1f)
        val vg = GX[gg] * fx + GY[gg] * (fy - 1f) + GZ[gg] * (fz - 1f)
        val vh = GX[gh] * (fx - 1f) + GY[gh] * (fy - 1f) + GZ[gh] * (fz - 1f)

        val k1 = vb - va
        val k2 = vc - va
        val k3 = ve - va
        val k4 = va - vb - vc + vd
        val k5 = va - vc - ve + vg
        val k6 = va - vb - ve + vf
        val k7 = -va + vb + vc - vd + ve - vf - vg + vh

        val value = va + ux * k1 + uy * k2 + uz * k3 + ux * uy * k4 + uy * uz * k5 + uz * ux * k6 + ux * uy * uz * k7

        if (grad != null) {
            val dux = 30f * fx * fx * (fx * (fx - 2f) + 1f)
            val duy = 30f * fy * fy * (fy * (fy - 2f) + 1f)
            val duz = 30f * fz * fz * (fz * (fz - 2f) + 1f)
            // Gradient of the interpolated gradient field (the "dot" part).
            val gxa = GX[ga]; val gya = GY[ga]; val gza = GZ[ga]
            fun lerpG(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float, g: Float, h: Float): Float =
                a + ux * (b - a) + uy * (c - a) + uz * (e - a) + ux * uy * (a - b - c + d) +
                    uy * uz * (a - c - e + g) + uz * ux * (a - b - e + f) + ux * uy * uz * (-a + b + c - d + e - f - g + h)
            val dgx = lerpG(gxa, GX[gb], GX[gc], GX[gd], GX[ge], GX[gf], GX[gg], GX[gh])
            val dgy = lerpG(gya, GY[gb], GY[gc], GY[gd], GY[ge], GY[gf], GY[gg], GY[gh])
            val dgz = lerpG(gza, GZ[gb], GZ[gc], GZ[gd], GZ[ge], GZ[gf], GZ[gg], GZ[gh])
            grad[0] = dgx + dux * (k1 + uy * k4 + uz * k6 + uy * uz * k7)
            grad[1] = dgy + duy * (k2 + uz * k5 + ux * k4 + uz * ux * k7)
            grad[2] = dgz + duz * (k3 + ux * k6 + uy * k5 + ux * uy * k7)
        }
        return value
    }

    /** Smooth 1D noise in about [-1, 1] (a line through the 3D field), for flicker and pulses. */
    fun noise1(t: Float, channel: Int): Float = noise3(t, channel * 17.13f + 0.37f, channel * 5.71f + 0.11f)

    /** Fractal sum of [octaves] noise layers, normalised to about [-1, 1]. */
    fun fbm3(x: Float, y: Float, z: Float, octaves: Int): Float {
        var sum = 0f
        var amp = 1f
        var norm = 0f
        var f = 1f
        for (o in 0 until octaves) {
            sum += amp * noise3(x * f + o * 19.19f, y * f - o * 7.73f, z + o * 3.31f)
            norm += amp
            amp *= 0.5f
            f *= 2.03f
        }
        return sum / norm
    }

    /**
     * Divergence-free 2D flow at (x, y, t): the curl of a noise potential, two octaves.
     * Writes the velocity-like vector into out[0], out[1]; magnitudes are about 0..2.
     * [scratch] must hold at least 3 floats.
     */
    fun curl2(x: Float, y: Float, t: Float, out: FloatArray, scratch: FloatArray) {
        noise3(x, y, t, scratch)
        var cx = scratch[1]
        var cy = -scratch[0]
        noise3(x * 2.1f + 5.2f, y * 2.1f - 1.7f, t * 1.6f + 9.1f, scratch)
        cx += 0.5f * scratch[1]
        cy -= 0.5f * scratch[0]
        out[0] = cx * 0.66f
        out[1] = cy * 0.66f
    }
}
