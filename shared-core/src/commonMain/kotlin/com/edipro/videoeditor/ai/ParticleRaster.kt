package com.edipro.videoeditor.ai

import com.edipro.videoeditor.ai.ParticleDrawList.Companion.DOT
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.GLINT
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.PUFF
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.RECT
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.RING
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.STREAK
import com.edipro.videoeditor.ai.ParticleLuts.KERNEL
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A float raster covering part of the canvas at a resolution scale. Buffer pixel (i, j) has its centre at
 * canvas (ox + (i + 0.5) / scale, oy + (j + 0.5) / scale). Only rows [row0, row0 + rows) are stored,
 * which lets full-resolution layers be rendered band by band with a small buffer.
 *
 * Additive targets hold 3 channels (glow energy RGB); normal targets hold 4 (premultiplied RGBA).
 */
internal class ParticleTarget(
    val w: Int,
    val rows: Int,
    val channels: Int,
    val ox: Float,
    val oy: Float,
    val scale: Float
) {
    val data = FloatArray(w * rows * channels)
    var row0 = 0
    /** Stored rows that received any drawing since the last [clear]. */
    val rowDirty = BooleanArray(rows)
    /** Column span (inclusive) that received drawing, per stored row; only valid where [rowDirty]. */
    val colMin = IntArray(rows) { Int.MAX_VALUE }
    val colMax = IntArray(rows) { -1 }
    var dirty = false
    /** Texels visited by the rasteriser since this target was created (a deterministic cost measure). */
    var work = 0L

    fun clear() {
        if (!dirty) return
        val stride = w * channels
        for (r in 0 until rows) {
            if (rowDirty[r]) {
                data.fill(0f, r * stride + colMin[r] * channels, r * stride + (colMax[r] + 1) * channels)
                rowDirty[r] = false
                colMin[r] = Int.MAX_VALUE
                colMax[r] = -1
            }
        }
        dirty = false
    }

    /** Records that absolute rows [a, b] were drawn between columns [c0, c1]. */
    fun markSpan(a: Int, b: Int, c0: Int, c1: Int) {
        for (r in a - row0..b - row0) {
            rowDirty[r] = true
            if (c0 < colMin[r]) colMin[r] = c0
            if (c1 > colMax[r]) colMax[r] = c1
        }
        dirty = true
    }

    /**
     * Rebuilds the row spans from the content: columns whose value exceeds [threshold] in any channel
     * (used after blurring, which spreads content beyond what was drawn).
     */
    fun rescanSpans(threshold: Float) {
        val stride = w * channels
        dirty = false
        for (r in 0 until rows) {
            val base = r * stride
            var first = -1
            var last = -1
            for (c in 0 until w) {
                val k = base + c * channels
                var any = false
                for (ch in 0 until channels) if (data[k + ch] > threshold) { any = true; break }
                if (any) {
                    if (first < 0) first = c
                    last = c
                }
            }
            rowDirty[r] = first >= 0
            colMin[r] = if (first >= 0) first else Int.MAX_VALUE
            colMax[r] = last
            if (first >= 0) dirty = true
        }
    }
}

/** Software rasteriser for [ParticleDrawList] primitives. Pure functions over caller-owned buffers. */
internal object ParticleRaster {

    /** Narrowest feature drawn, in buffer px; thinner ones are widened with their energy kept. */
    private const val MIN_W = 0.62f

    /** Smoke lighting: how light the thinnest fringe gets, how much, and the cool tint of shadowed parts. */
    private const val SMOKE_THIN_LIFT = 1.15f
    private const val SMOKE_THIN_K = 0.35f
    private const val SMOKE_SHADOW_COOL = 0.16f

    private const val COS_LUT = 1024
    private val cosTable: FloatArray = FloatArray(COS_LUT + 1) { cos(it * 2.0 * kotlin.math.PI / COS_LUT).toFloat() }

    private fun cos01(turns: Float): Float {
        val f = turns - floor(turns)
        return cosTable[(f * COS_LUT).toInt()]
    }

    fun draw(list: ParticleDrawList, i: Int, t: ParticleTarget) {
        val o = i * ParticleDrawList.STRIDE
        val f = list.f
        when (list.kind(i)) {
            DOT -> if (t.channels == 3) dotAdd(f, o, t) else dotNormal(f, o, t)
            STREAK -> if (t.channels == 3) streak(f, o, t) else if (t.channels == 1) streakDensity(f, o, t)
            PUFF -> if (t.channels == 4) puff(f, o, t, list.variant(i))
            RECT -> if (t.channels == 4) rect(f, o, t)
            RING -> if (t.channels == 4) ring(f, o, t)
            GLINT -> if (t.channels == 3) glint(f, o, t)
        }
    }

    /** True when primitive [i]'s box touches canvas rows [y0, y1). */
    fun touchesRows(list: ParticleDrawList, i: Int, y0: Float, y1: Float): Boolean {
        val o = i * ParticleDrawList.STRIDE
        return list.f[o + ParticleDrawList.B_MAXY] >= y0 && list.f[o + ParticleDrawList.B_MINY] <= y1
    }

    // ---------------------------------------------------------------------------------------------

    private fun dotAdd(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x = (f[o + 4] - t.ox) * sc
        val y = (f[o + 5] - t.oy) * sc
        var w = f[o + 6] * sc
        var amount = f[o + 10]
        if (w < MIN_W) {
            val k = w / MIN_W
            amount *= k * k
            w = MIN_W
        }
        val r = f[o + 7] * amount
        val g = f[o + 8] * amount
        val b = f[o + 9] * amount
        val rad = KERNEL * w
        val invR2 = 1f / (rad * rad)
        val x0 = max(0, floor(x - rad).toInt())
        val x1 = min(t.w - 1, ceil(x + rad).toInt())
        val y0 = max(t.row0, floor(y - rad).toInt())
        val y1 = min(t.row0 + t.rows - 1, ceil(y + rad).toInt())
        if (x0 > x1 || y0 > y1) return
        val data = t.data
        val tw = t.w
        t.work += (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        for (py in y0..y1) {
            val dy = py + 0.5f - y
            val dy2 = dy * dy * invR2
            if (dy2 >= 1f) continue
            var idx = ((py - t.row0) * tw + x0) * 3
            for (px in x0..x1) {
                val dx = px + 0.5f - x
                val tt = dx * dx * invR2 + dy2
                if (tt < 1f) {
                    val v = ParticleLuts.g(tt)
                    data[idx] += r * v
                    data[idx + 1] += g * v
                    data[idx + 2] += b * v
                }
                idx += 3
            }
        }
        t.markSpan(y0, y1, x0, x1)
    }

    private fun dotNormal(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x = (f[o + 4] - t.ox) * sc
        val y = (f[o + 5] - t.oy) * sc
        var radius = f[o + 6] * sc
        var alpha = f[o + 10]
        val softness = f[o + 11]
        if (radius < 0.7f) {
            val k = radius / 0.7f
            alpha *= k * k
            radius = 0.7f
        }
        if (alpha <= 0f) return
        val edge = max(0.85f, softness * radius * 1.25f)
        val ext = radius + edge
        val invEdge = 1f / edge
        val cr = f[o + 7]
        val cg = f[o + 8]
        val cb = f[o + 9]
        val x0 = max(0, floor(x - ext).toInt())
        val x1 = min(t.w - 1, ceil(x + ext).toInt())
        val y0 = max(t.row0, floor(y - ext).toInt())
        val y1 = min(t.row0 + t.rows - 1, ceil(y + ext).toInt())
        if (x0 > x1 || y0 > y1) return
        val data = t.data
        val tw = t.w
        val ext2 = ext * ext
        t.work += (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        for (py in y0..y1) {
            val dy = py + 0.5f - y
            val dy2 = dy * dy
            if (dy2 >= ext2) continue
            var idx = ((py - t.row0) * tw + x0) * 4
            for (px in x0..x1) {
                val dx = px + 0.5f - x
                val d2 = dx * dx + dy2
                if (d2 < ext2) {
                    val d = sqrt(d2)
                    var c = (radius - d) * invEdge + 0.5f
                    if (c > 0f) {
                        if (c > 1f) c = 1f
                        val a = alpha * c * c * (3f - 2f * c)
                        val ia = 1f - a
                        data[idx] = cr * a + data[idx] * ia
                        data[idx + 1] = cg * a + data[idx + 1] * ia
                        data[idx + 2] = cb * a + data[idx + 2] * ia
                        data[idx + 3] = a + data[idx + 3] * ia
                    }
                }
                idx += 4
            }
        }
        t.markSpan(y0, y1, x0, x1)
    }

    private fun streak(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x0 = (f[o + 4] - t.ox) * sc
        val y0 = (f[o + 5] - t.oy) * sc
        val x1 = (f[o + 6] - t.ox) * sc
        val y1 = (f[o + 7] - t.oy) * sc
        var w0 = f[o + 8] * sc
        var w1 = f[o + 9] * sc
        var i0 = f[o + 16]
        var i1 = f[o + 17]
        val normalized = f[o + 18] > 0.5f
        val wMax = max(w0, w1)
        if (wMax < MIN_W) {
            val k = MIN_W / wMax
            w0 *= k; w1 *= k
            i0 /= k; i1 /= k
        }
        val r0 = f[o + 10]; val g0 = f[o + 11]; val b0 = f[o + 12]
        val r1 = f[o + 13]; val g1 = f[o + 14]; val b1 = f[o + 15]
        val dxs = x1 - x0
        val dys = y1 - y0
        val len = sqrt(dxs * dxs + dys * dys)
        val wAvg = 0.5f * (w0 + w1)
        if (len < 0.02f * wAvg) {
            if (!normalized) return
            // Degenerate streak: a round dot with the average look.
            streakAsDot(t, 0.5f * (x0 + x1), 0.5f * (y0 + y1), wAvg,
                0.5f * (r0 + r1) * 0.5f * (i0 + i1), 0.5f * (g0 + g1) * 0.5f * (i0 + i1), 0.5f * (b0 + b1) * 0.5f * (i0 + i1))
            return
        }
        val ux = dxs / len
        val uy = dys / len
        val nx = -uy
        val ny = ux
        val rad = KERNEL * max(w0, w1)
        val norm = if (normalized) 1f / max(1e-4f, ParticleLuts.erf(len / (2f * wAvg))) else 1f
        val invLen = 1f / len
        val bx0 = max(0, floor(min(x0, x1) - rad).toInt())
        val bx1 = min(t.w - 1, ceil(max(x0, x1) + rad).toInt())
        val by0 = max(t.row0, floor(min(y0, y1) - rad).toInt())
        val by1 = min(t.row0 + t.rows - 1, ceil(max(y0, y1) + rad).toInt())
        if (bx0 > bx1 || by0 > by1) return
        val data = t.data
        val tw = t.w
        // The width tapers along the streak; its reciprocal is interpolated so the inner loop has no division.
        val iw0 = 1f / w0
        val iw1 = 1f / w1
        val diw = iw1 - iw0
        val invK2 = 1f / (KERNEL * KERNEL)
        var touchedA = Int.MAX_VALUE
        var touchedB = Int.MIN_VALUE
        var touchedL = Int.MAX_VALUE
        var touchedR = Int.MIN_VALUE
        var visited = 0L
        for (py in by0..by1) {
            val cy = py + 0.5f
            // Row interval where the pixel can be inside the capsule: |d| <= rad and -rad <= s <= len + rad.
            var lo = bx0 + 0.5f
            var hi = bx1 + 0.5f
            val dConst = (cy - y0) * ny - x0 * nx
            if (abs(nx) > 1e-6f) {
                val a = (-rad - dConst) / nx
                val b = (rad - dConst) / nx
                lo = max(lo, min(a, b)); hi = min(hi, max(a, b))
            } else if (abs(dConst) > rad) continue
            val sConst = (cy - y0) * uy - x0 * ux
            if (abs(ux) > 1e-6f) {
                val a = (-rad - sConst) / ux
                val b = (len + rad - sConst) / ux
                lo = max(lo, min(a, b)); hi = min(hi, max(a, b))
            } else if (sConst < -rad || sConst > len + rad) continue
            val pxA = max(bx0, ceil(lo - 0.5f).toInt())
            val pxB = min(bx1, floor(hi - 0.5f).toInt())
            if (pxA > pxB) continue
            visited += pxB - pxA + 1
            var idx = ((py - t.row0) * tw + pxA) * 3
            var wrote = false
            for (px in pxA..pxB) {
                val cx = px + 0.5f
                val s = cx * ux + sConst
                val d = cx * nx + dConst
                var fr = s * invLen
                if (fr < 0f) fr = 0f else if (fr > 1f) fr = 1f
                val invW = iw0 + diw * fr
                val tt = d * d * invW * invW * invK2
                if (tt < 1f) {
                    val across = ParticleLuts.g(tt)
                    val ea = s * invW
                    val eb = (s - len) * invW
                    // Away from both ends of a long streak the along profile is exactly 1.
                    val along = if (ea >= ERF_FLAT && eb <= -ERF_FLAT) norm else 0.5f * (ParticleLuts.erf(ea) - ParticleLuts.erf(eb)) * norm
                    val v = (i0 + (i1 - i0) * fr) * across * along
                    if (v > 0f) {
                        data[idx] += (r0 + (r1 - r0) * fr) * v
                        data[idx + 1] += (g0 + (g1 - g0) * fr) * v
                        data[idx + 2] += (b0 + (b1 - b0) * fr) * v
                        wrote = true
                    }
                }
                idx += 3
            }
            if (wrote) {
                if (py < touchedA) touchedA = py
                if (py > touchedB) touchedB = py
                if (pxA < touchedL) touchedL = pxA
                if (pxB > touchedR) touchedR = pxB
            }
        }
        t.work += visited
        if (touchedA <= touchedB) t.markSpan(touchedA, touchedB, touchedL, touchedR)
    }

    /**
     * A streak into a density target (1 channel: the flame): the same profile as [streak] without colour,
     * cut at [DENSITY_CUT] widths, where it has fallen to ~5 % of its peak, well below what the flame's
     * density threshold can show, which saves about half the pixels.
     */
    private fun streakDensity(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x0 = (f[o + 4] - t.ox) * sc
        val y0 = (f[o + 5] - t.oy) * sc
        val x1 = (f[o + 6] - t.ox) * sc
        val y1 = (f[o + 7] - t.oy) * sc
        var w0 = f[o + 8] * sc
        var w1 = f[o + 9] * sc
        var i0 = f[o + 16]
        var i1 = f[o + 17]
        val normalized = f[o + 18] > 0.5f
        val wMax = max(w0, w1)
        if (wMax < MIN_W) {
            val k = MIN_W / wMax
            w0 *= k; w1 *= k
            i0 /= k; i1 /= k
        }
        val dxs = x1 - x0
        val dys = y1 - y0
        val len = sqrt(dxs * dxs + dys * dys)
        val wAvg = 0.5f * (w0 + w1)
        if (len < 0.02f * wAvg) {
            if (!normalized) return
            val iv = 0.5f * (i0 + i1)
            streakAsDot(t, 0.5f * (x0 + x1), 0.5f * (y0 + y1), wAvg, iv, 0f, 0f)
            return
        }
        val ux = dxs / len
        val uy = dys / len
        val nx = -uy
        val ny = ux
        val rad = DENSITY_CUT * max(w0, w1)
        val norm = if (normalized) 1f / max(1e-4f, ParticleLuts.erf(len / (2f * wAvg))) else 1f
        val invLen = 1f / len
        val bx0 = max(0, floor(min(x0, x1) - rad).toInt())
        val bx1 = min(t.w - 1, ceil(max(x0, x1) + rad).toInt())
        val by0 = max(t.row0, floor(min(y0, y1) - rad).toInt())
        val by1 = min(t.row0 + t.rows - 1, ceil(max(y0, y1) + rad).toInt())
        if (bx0 > bx1 || by0 > by1) return
        val data = t.data
        val tw = t.w
        val iw0 = 1f / w0
        val diw = 1f / w1 - iw0
        val di = i1 - i0
        val invK2 = 1f / (KERNEL * KERNEL)
        val cut = (DENSITY_CUT / KERNEL) * (DENSITY_CUT / KERNEL)
        var touchedA = Int.MAX_VALUE
        var touchedB = Int.MIN_VALUE
        var touchedL = Int.MAX_VALUE
        var touchedR = Int.MIN_VALUE
        var visited = 0L
        for (py in by0..by1) {
            val cy = py + 0.5f
            var lo = bx0 + 0.5f
            var hi = bx1 + 0.5f
            val dConst = (cy - y0) * ny - x0 * nx
            if (abs(nx) > 1e-6f) {
                val a = (-rad - dConst) / nx
                val b = (rad - dConst) / nx
                lo = max(lo, min(a, b)); hi = min(hi, max(a, b))
            } else if (abs(dConst) > rad) continue
            val sConst = (cy - y0) * uy - x0 * ux
            if (abs(ux) > 1e-6f) {
                val a = (-rad - sConst) / ux
                val b = (len + rad - sConst) / ux
                lo = max(lo, min(a, b)); hi = min(hi, max(a, b))
            } else if (sConst < -rad || sConst > len + rad) continue
            val pxA = max(bx0, ceil(lo - 0.5f).toInt())
            val pxB = min(bx1, floor(hi - 0.5f).toInt())
            if (pxA > pxB) continue
            visited += pxB - pxA + 1
            var idx = (py - t.row0) * tw + pxA
            for (px in pxA..pxB) {
                val cx = px + 0.5f
                val s = cx * ux + sConst
                val d = cx * nx + dConst
                var fr = s * invLen
                if (fr < 0f) fr = 0f else if (fr > 1f) fr = 1f
                val invW = iw0 + diw * fr
                val tt = d * d * invW * invW * invK2
                if (tt < cut) {
                    val ea = s * invW
                    val eb = (s - len) * invW
                    val along = if (ea >= ERF_FLAT && eb <= -ERF_FLAT) 2f else ParticleLuts.erf(ea) - ParticleLuts.erf(eb)
                    data[idx] += (i0 + di * fr) * ParticleLuts.g(tt) * 0.5f * along * norm
                }
                idx++
            }
            if (py < touchedA) touchedA = py
            if (py > touchedB) touchedB = py
            if (pxA < touchedL) touchedL = pxA
            if (pxB > touchedR) touchedR = pxB
        }
        t.work += visited
        if (touchedA <= touchedB) t.markSpan(touchedA, touchedB, touchedL, touchedR)
    }

    /** erf(x) is 1 (to float precision of the lookup) from here on. */
    private const val ERF_FLAT = 3.2f

    /** Where density streaks are cut, in widths (the gaussian is at exp(-3.1) ~ 5 % of its peak there). */
    private const val DENSITY_CUT = 1.75f

    private fun streakAsDot(t: ParticleTarget, x: Float, y: Float, w: Float, r: Float, g: Float, b: Float) {
        val rad = KERNEL * w
        val invR2 = 1f / (rad * rad)
        val x0 = max(0, floor(x - rad).toInt())
        val x1 = min(t.w - 1, ceil(x + rad).toInt())
        val y0 = max(t.row0, floor(y - rad).toInt())
        val y1 = min(t.row0 + t.rows - 1, ceil(y + rad).toInt())
        if (x0 > x1 || y0 > y1) return
        val data = t.data
        val ch = t.channels
        t.work += (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        for (py in y0..y1) {
            val dy = py + 0.5f - y
            val dy2 = dy * dy * invR2
            if (dy2 >= 1f) continue
            var idx = ((py - t.row0) * t.w + x0) * ch
            for (px in x0..x1) {
                val dx = px + 0.5f - x
                val tt = dx * dx * invR2 + dy2
                if (tt < 1f) {
                    val v = ParticleLuts.g(tt)
                    data[idx] += r * v
                    if (ch == 3) {
                        data[idx + 1] += g * v
                        data[idx + 2] += b * v
                    }
                }
                idx += ch
            }
        }
        t.markSpan(y0, y1, x0, x1)
    }

    /**
     * Textured smoke puff: a billow sprite, rotated, optionally mirrored and stretched along its rotated x
     * axis (wisps). Lit from world-up whatever its rotation: the light direction is turned into sprite space
     * and the two baked shade maps facing it are blended, so a whole plume is lit from the same side.
     */
    private fun puff(f: FloatArray, o: Int, t: ParticleTarget, variant: Int) {
        val sc = t.scale
        val x = (f[o + 4] - t.ox) * sc
        val y = (f[o + 5] - t.oy) * sc
        val rad = f[o + 6] * sc
        if (rad < 0.5f) return
        val cr = f[o + 7]; val cg = f[o + 8]; val cb = f[o + 9]
        val alpha = f[o + 10]
        val ca = f[o + 11]; val sa = f[o + 12]; val mirror = f[o + 13]
        val stretch = max(1f, f[o + 14])
        val sprites = ParticleSmokeSprites.sprites
        val v = variant % ParticleSmokeSprites.VARIANTS
        val dens = sprites.density[v]
        // Direction towards the light (world up) in sprite space, and the two shade maps that face it.
        val lx = -sa * mirror
        val ly = -ca
        val lsum = max(1e-4f, abs(lx) + abs(ly))
        val wy = abs(ly) / lsum
        val wx = abs(lx) / lsum
        val shadeY = sprites.shade[v][if (ly < 0f) ParticleSmokeSprites.FROM_TOP else ParticleSmokeSprites.FROM_BOTTOM]
        val shadeX = sprites.shade[v][if (lx < 0f) ParticleSmokeSprites.FROM_LEFT else ParticleSmokeSprites.FROM_RIGHT]
        val size = ParticleSmokeSprites.SIZE
        val maxI = size - 2
        val half = size * 0.5f
        val ra = rad * stretch
        val ex = sqrt(ra * ra * ca * ca + rad * rad * sa * sa)
        val ey = sqrt(ra * ra * sa * sa + rad * rad * ca * ca)
        val x0 = max(0, floor(x - ex).toInt())
        val x1 = min(t.w - 1, ceil(x + ex).toInt())
        val y0 = max(t.row0, floor(y - ey).toInt())
        val y1 = min(t.row0 + t.rows - 1, ceil(y + ey).toInt())
        if (x0 > x1 || y0 > y1) return
        val invR = 1f / rad
        val invRa = 1f / ra
        val data = t.data
        val tw = t.w
        // Sprite-space increments per buffer pixel (rotation, mirror, stretch), so the inner loop only adds.
        val dqxDx = ca * invRa * mirror
        val dqyDx = -sa * invR
        // Row extent of the ellipse: q(dx)² = A dx² + B dx + C < 1 (q is the sprite-space radius).
        val qa = ca * ca * invRa * invRa + sa * sa * invR * invR
        var visited = 0L
        for (py in y0..y1) {
            val dy = py + 0.5f - y
            val qb = 2f * dy * ca * sa * (invRa * invRa - invR * invR)
            val qc = dy * dy * (sa * sa * invRa * invRa + ca * ca * invR * invR) - 1f
            val disc = qb * qb - 4f * qa * qc
            if (disc <= 0f) continue
            val sq = sqrt(disc)
            val rx0 = max(x0, floor(x - 0.5f + (-qb - sq) / (2f * qa)).toInt())
            val rx1 = min(x1, ceil(x - 0.5f + (-qb + sq) / (2f * qa)).toInt())
            if (rx0 > rx1) continue
            visited += rx1 - rx0 + 1
            val dx0 = rx0 + 0.5f - x
            var qx = (dx0 * ca + dy * sa) * invRa * mirror
            var qy = (-dx0 * sa + dy * ca) * invR
            var idx = ((py - t.row0) * tw + rx0) * 4
            for (px in rx0..rx1) {
                val q2 = qx * qx + qy * qy
                if (q2 < 1f) {
                    val tx = (qx + 1f) * half - 0.5f
                    val ty = (qy + 1f) * half - 0.5f
                    var ix = tx.toInt()
                    var iy = ty.toInt()
                    if (ix < 0) ix = 0 else if (ix > maxI) ix = maxI
                    if (iy < 0) iy = 0 else if (iy > maxI) iy = maxI
                    var fx = tx - ix
                    var fy = ty - iy
                    if (fx < 0f) fx = 0f else if (fx > 1f) fx = 1f
                    if (fy < 0f) fy = 0f else if (fy > 1f) fy = 1f
                    val k = iy * size + ix
                    val d00 = dens[k]; val d10 = dens[k + 1]; val d01 = dens[k + size]; val d11 = dens[k + size + 1]
                    val dTop = d00 + (d10 - d00) * fx
                    val dBot = d01 + (d11 - d01) * fx
                    val d = dTop + (dBot - dTop) * fy
                    val a = alpha * d
                    if (a > 1e-4f) {
                        // The shade maps are smooth: the nearest texel is enough.
                        val ks = k + (if (fy >= 0.5f) size else 0) + (if (fx >= 0.5f) 1 else 0)
                        // Thin smoke scatters light through: the fringes read lighter. Shadowed parts lean to
                        // the cool ambient light of the sky.
                        var sh = shadeY[ks] * wy + shadeX[ks] * wx
                        sh += (SMOKE_THIN_LIFT - sh) * SMOKE_THIN_K * (1f - d)
                        val cool = if (sh < 1f) (1f - sh) * SMOKE_SHADOW_COOL else 0f
                        val ia = 1f - a
                        data[idx] = min(1f, cr * sh * (1f - cool)) * a + data[idx] * ia
                        data[idx + 1] = min(1f, cg * sh) * a + data[idx + 1] * ia
                        data[idx + 2] = min(1f, cb * sh * (1f + cool)) * a + data[idx + 2] * ia
                        data[idx + 3] = a + data[idx + 3] * ia
                    }
                }
                qx += dqxDx
                qy += dqyDx
                idx += 4
            }
        }
        t.work += visited
        t.markSpan(y0, y1, x0, x1)
    }

    private fun rect(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x = (f[o + 4] - t.ox) * sc
        val y = (f[o + 5] - t.oy) * sc
        var hx = f[o + 6] * sc
        var hy = f[o + 7] * sc
        var alpha = f[o + 11]
        // Sub-pixel pieces: keep their coverage (area) instead of letting them vanish.
        if (hx < 0.5f) { alpha *= hx / 0.5f; hx = 0.5f }
        if (hy < 0.5f) { alpha *= hy / 0.5f; hy = 0.5f }
        if (alpha <= 0f) return
        val cr = f[o + 8]; val cg = f[o + 9]; val cb = f[o + 10]
        val c = f[o + 12]; val s = f[o + 13]
        val blx = f[o + 14] * sc
        val bly = f[o + 15] * sc
        // Motion blur as a box along the motion, separated onto the rectangle's axes: each axis gets a ramp of
        // width 1 px (anti-aliasing) plus the motion's extent along it. The coverage integral (area) is kept.
        val ru = 1f + abs(blx * c + bly * s)
        val rv = 1f + abs(-blx * s + bly * c)
        val ex = abs(c) * hx + abs(s) * hy + 0.5f * abs(blx) + 1f
        val ey = abs(s) * hx + abs(c) * hy + 0.5f * abs(bly) + 1f
        val x0 = max(0, floor(x - ex).toInt())
        val x1 = min(t.w - 1, ceil(x + ex).toInt())
        val y0 = max(t.row0, floor(y - ey).toInt())
        val y1 = min(t.row0 + t.rows - 1, ceil(y + ey).toInt())
        if (x0 > x1 || y0 > y1) return
        val data = t.data
        val tw = t.w
        // Coverage along an axis: min(1, (h + r/2 - |d|) / r), and at most the (blurred) 2h / r when h < r/2.
        val au = hx + 0.5f * ru
        val av = hy + 0.5f * rv
        val invU = 1f / ru
        val invV = 1f / rv
        val capU = min(1f, 2f * hx * invU)
        val capV = min(1f, 2f * hy * invV)
        t.work += (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        for (py in y0..y1) {
            val dy = py + 0.5f - y
            var idx = ((py - t.row0) * tw + x0) * 4
            for (px in x0..x1) {
                val dx = px + 0.5f - x
                val uu = abs(dx * c + dy * s)
                val vv = abs(-dx * s + dy * c)
                var cu = (au - uu) * invU
                var cv = (av - vv) * invV
                if (cu > 0f && cv > 0f) {
                    if (cu > capU) cu = capU
                    if (cv > capV) cv = capV
                    val a = alpha * cu * cv
                    val ia = 1f - a
                    data[idx] = cr * a + data[idx] * ia
                    data[idx + 1] = cg * a + data[idx + 1] * ia
                    data[idx + 2] = cb * a + data[idx + 2] * ia
                    data[idx + 3] = a + data[idx + 3] * ia
                }
                idx += 4
            }
        }
        t.markSpan(y0, y1, x0, x1)
    }

    private fun ring(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x = (f[o + 4] - t.ox) * sc
        val y = (f[o + 5] - t.oy) * sc
        val rad = f[o + 6] * sc
        val rimW = max(MIN_W, f[o + 7] * sc)
        val tr = f[o + 8]; val tg = f[o + 9]; val tb = f[o + 10]
        val rimA = f[o + 11]; val filmA = f[o + 12]; val hlA = f[o + 13]
        val hue = f[o + 14]; val iri = f[o + 15]
        val hr = f[o + 16]; val hg = f[o + 17]; val hb = f[o + 18]
        val ext = rad + KERNEL * rimW + 1f
        val x0 = max(0, floor(x - ext).toInt())
        val x1 = min(t.w - 1, ceil(x + ext).toInt())
        val y0 = max(t.row0, floor(y - ext).toInt())
        val y1 = min(t.row0 + t.rows - 1, ceil(y + ext).toInt())
        if (x0 > x1 || y0 > y1) return
        val data = t.data
        val tw = t.w
        val ext2 = ext * ext
        val invRim2 = 1f / (KERNEL * KERNEL * rimW * rimW)
        val invRad = 1f / max(rad, 1e-3f)
        // Highlights (in buffer px): a soft main one up-left, a small one down-right.
        val h1x = -0.36f * rad; val h1y = -0.40f * rad
        val h1r = KERNEL * max(0.7f, 0.15f * rad)
        val invH1 = 1f / (h1r * h1r)
        val h2x = 0.34f * rad; val h2y = 0.36f * rad
        val h2r = KERNEL * max(0.6f, 0.06f * rad)
        val invH2 = 1f / (h2r * h2r)
        t.work += (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        for (py in y0..y1) {
            val dy = py + 0.5f - y
            var idx = ((py - t.row0) * tw + x0) * 4
            for (px in x0..x1) {
                val dx = px + 0.5f - x
                val d2 = dx * dx + dy * dy
                if (d2 < ext2) {
                    val d = sqrt(d2)
                    val dr = d - rad
                    val rimV = ParticleLuts.g(dr * dr * invRim2)
                    val rn = d * invRad
                    // Thin film inside the rim, more visible towards the edge (grazing angle).
                    val inside = if (d < rad) filmA * (0.3f + 0.7f * rn * rn) else 0f
                    // Fresnel-ish: the rim is denser towards the light (up-left).
                    val nxx = if (d > 1e-3f) dx / d else 0f
                    val nyy = if (d > 1e-3f) dy / d else 0f
                    val lit = 0.78f + 0.22f * (-0.6f * nxx - 0.8f * nyy)
                    val aF = min(1f, rimA * rimV * lit + inside)
                    if (aF > 1e-4f || hlA > 0f) {
                        val hp = hue + 0.45f * nxx + 0.3f * nyy + 0.35f * rn
                        // Pastel thin-film colours (real soap films are far from fully saturated).
                        val rb = 0.6f + 0.4f * cos01(hp)
                        val gb = 0.6f + 0.4f * cos01(hp - 0.333f)
                        val bb = 0.6f + 0.4f * cos01(hp - 0.667f)
                        val fr = min(1f, (tr + (rb - tr) * iri) * 1.08f)
                        val fg = min(1f, (tg + (gb - tg) * iri) * 1.08f)
                        val fb = min(1f, (tb + (bb - tb) * iri) * 1.08f)
                        var aH = 0f
                        if (hlA > 0f) {
                            val ax = dx - h1x; val ay = dy - h1y
                            val bx = dx - h2x; val by = dy - h2y
                            aH = hlA * (ParticleLuts.g((ax * ax + ay * ay) * invH1) + 0.45f * ParticleLuts.g((bx * bx + by * by) * invH2))
                            if (aH > 1f) aH = 1f
                        }
                        // Highlight over film, then the bubble over what is already in the buffer.
                        val a = aH + aF * (1f - aH)
                        if (a > 1e-4f) {
                            val pr = hr * aH + fr * aF * (1f - aH)
                            val pg = hg * aH + fg * aF * (1f - aH)
                            val pb = hb * aH + fb * aF * (1f - aH)
                            val ia = 1f - a
                            data[idx] = pr + data[idx] * ia
                            data[idx + 1] = pg + data[idx + 1] * ia
                            data[idx + 2] = pb + data[idx + 2] * ia
                            data[idx + 3] = a + data[idx + 3] * ia
                        }
                    }
                }
                idx += 4
            }
        }
        t.markSpan(y0, y1, x0, x1)
    }

    /** Four-point star: two thin arms (only their own strips are visited) plus a soft round core. */
    private fun glint(f: FloatArray, o: Int, t: ParticleTarget) {
        val sc = t.scale
        val x = (f[o + 4] - t.ox) * sc
        val y = (f[o + 5] - t.oy) * sc
        val arm = max(0.5f, f[o + 6] * sc)
        var armW = f[o + 7] * sc
        var coreW = f[o + 8] * sc
        var inten = f[o + 12]
        var armK = 1f
        if (armW < MIN_W) { armK = armW / MIN_W; armW = MIN_W }
        if (coreW < MIN_W) { inten *= (coreW / MIN_W) * (coreW / MIN_W); coreW = MIN_W }
        val cr = f[o + 9]; val cg = f[o + 10]; val cb = f[o + 11]
        val c = f[o + 13]; val s = f[o + 14]
        val armI = 0.85f * armK * f[o + 12]
        glintArm(t, x, y, c, s, arm, armW, armI, cr, cg, cb)
        glintArm(t, x, y, -s, c, arm, armW, armI, cr, cg, cb)
        streakAsDot(t, x, y, coreW, cr * inten, cg * inten, cb * inten)
    }

    /**
     * One glint arm: a thin gaussian line through (x, y) along the unit direction (ax, ay), half length [arm],
     * fading quadratically towards its tips. Only the pixels of its own rotated strip are visited.
     */
    private fun glintArm(t: ParticleTarget, x: Float, y: Float, ax: Float, ay: Float, arm: Float, armW: Float,
                         inten: Float, cr: Float, cg: Float, cb: Float) {
        if (inten <= 0f) return
        val hw = KERNEL * armW
        val ex = abs(ax) * arm + abs(ay) * hw
        val ey = abs(ay) * arm + abs(ax) * hw
        val bx0 = max(0, floor(x - ex).toInt())
        val bx1 = min(t.w - 1, ceil(x + ex).toInt())
        val by0 = max(t.row0, floor(y - ey).toInt())
        val by1 = min(t.row0 + t.rows - 1, ceil(y + ey).toInt())
        if (bx0 > bx1 || by0 > by1) return
        val invArm = 1f / arm
        val invR2 = 1f / (hw * hw)
        val data = t.data
        val tw = t.w
        var visited = 0L
        var touchedA = Int.MAX_VALUE
        var touchedB = Int.MIN_VALUE
        var touchedL = Int.MAX_VALUE
        var touchedR = Int.MIN_VALUE
        for (py in by0..by1) {
            val cy = py + 0.5f - y
            // Pixel centre cx (relative to x): along = cx*ax + cy*ay in [-arm, arm], across = -cx*ay + cy*ax in [-hw, hw].
            var lo = bx0 + 0.5f - x
            var hi = bx1 + 0.5f - x
            if (abs(ax) > 1e-6f) {
                val a = (-arm - cy * ay) / ax
                val b = (arm - cy * ay) / ax
                lo = max(lo, min(a, b)); hi = min(hi, max(a, b))
            } else if (abs(cy * ay) > arm) continue
            if (abs(ay) > 1e-6f) {
                val a = (cy * ax - hw) / ay
                val b = (cy * ax + hw) / ay
                lo = max(lo, min(a, b)); hi = min(hi, max(a, b))
            } else if (abs(cy * ax) > hw) continue
            val pxA = max(bx0, ceil(lo + x - 0.5f).toInt())
            val pxB = min(bx1, floor(hi + x - 0.5f).toInt())
            if (pxA > pxB) continue
            visited += pxB - pxA + 1
            var idx = ((py - t.row0) * tw + pxA) * 3
            for (px in pxA..pxB) {
                val cx = px + 0.5f - x
                val along = abs(cx * ax + cy * ay)
                val across = -cx * ay + cy * ax
                val q = 1f - along * invArm
                if (q > 0f) {
                    val v = ParticleLuts.g(across * across * invR2) * q * q * inten
                    if (v > 0f) {
                        data[idx] += cr * v
                        data[idx + 1] += cg * v
                        data[idx + 2] += cb * v
                    }
                }
                idx += 3
            }
            if (py < touchedA) touchedA = py
            if (py > touchedB) touchedB = py
            if (pxA < touchedL) touchedL = pxA
            if (pxB > touchedR) touchedR = pxB
        }
        t.work += visited
        if (touchedA <= touchedB) t.markSpan(touchedA, touchedB, touchedL, touchedR)
    }

    // ---------------------------------------------------------------------------------------------
    // Blur (bloom): repeated box filters on an RGB float raster, zero outside.
    // ---------------------------------------------------------------------------------------------

    fun boxBlurRgb(buf: FloatArray, tmp: FloatArray, w: Int, h: Int, radii: IntArray) {
        val sums = FloatArray(w * 3)
        for (r in radii) {
            if (r <= 0) continue
            blurH(buf, tmp, w, h, r)
            blurV(tmp, buf, w, h, r, sums)
        }
    }

    private fun blurH(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val row = y * w * 3
            var sr = 0f; var sg = 0f; var sb = 0f
            for (x in 0..min(r, w - 1)) {
                sr += src[row + x * 3]; sg += src[row + x * 3 + 1]; sb += src[row + x * 3 + 2]
            }
            for (x in 0 until w) {
                dst[row + x * 3] = sr * inv
                dst[row + x * 3 + 1] = sg * inv
                dst[row + x * 3 + 2] = sb * inv
                val add = x + r + 1
                if (add < w) {
                    sr += src[row + add * 3]; sg += src[row + add * 3 + 1]; sb += src[row + add * 3 + 2]
                }
                val rem = x - r
                if (rem >= 0) {
                    sr -= src[row + rem * 3]; sg -= src[row + rem * 3 + 1]; sb -= src[row + rem * 3 + 2]
                }
            }
        }
    }

    /** Vertical box blur done row by row (running sums for all columns at once: cache friendly). */
    private fun blurV(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int, sums: FloatArray) {
        val inv = 1f / (2 * r + 1)
        val stride = w * 3
        sums.fill(0f)
        for (y in 0..min(r, h - 1)) {
            val base = y * stride
            for (k in 0 until stride) sums[k] += src[base + k]
        }
        for (y in 0 until h) {
            val out = y * stride
            for (k in 0 until stride) dst[out + k] = sums[k] * inv
            val add = y + r + 1
            if (add < h) {
                val base = add * stride
                for (k in 0 until stride) sums[k] += src[base + k]
            }
            val rem = y - r
            if (rem >= 0) {
                val base = rem * stride
                for (k in 0 until stride) sums[k] -= src[base + k]
            }
        }
    }
}
