package com.edipro.videoeditor.ai

import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_ADD
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_NORMAL
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_ADD
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_NORMAL
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A particle frame split into GPU-friendly layers covering [left, top, width, height] of the canvas.
 * Draw [normal] first with SrcOver (non-premultiplied ARGB), then [additive] with Plus/Add (opaque ARGB,
 * black where empty). Either may be null when the effect has nothing in that layer.
 */
data class ParticleLayers(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val normal: IntArray?,
    val additive: IntArray?
)

/**
 * Draws [ParticleFrame]s. Glow energy goes through a soft shoulder (linear, then rolling off to white)
 * and is added to the picture, so dense glow turns hot-white instead of clipping, and empty areas stay
 * untouched. Smoke, snow, confetti and bubbles are premultiplied and normal-blended.
 *
 * Only pixels inside the frame's bounds are read or written, and a pixel that receives no particle
 * contribution is left exactly as it was.
 */
object ParticleRenderer {

    /** Composite onto a non-premultiplied 0xAARRGGBB canvas (row-major w*h) in place. */
    fun compositeInto(frame: ParticleFrame, dst: IntArray, w: Int, h: Int, opacity: Float = 1f) {
        if (frame.isEmpty() || w <= 0 || h <= 0 || dst.size < w * h) return
        val alpha = layerAlpha(frame, opacity)
        if (alpha <= 0f) return
        val left = frame.left.coerceIn(0, w)
        val right = frame.right.coerceIn(0, w)
        val top = frame.top.coerceIn(0, h)
        val bottom = frame.bottom.coerceIn(0, h)
        if (right <= left || bottom <= top) return
        val bayer = ParticleLuts.bayer
        ParticleComposer(frame, left, top, right, bottom).run { y, x0, x1, n, g ->
            val rowBase = y * w
            val by = (y and 7) shl 3
            for (xi in x0 until x1) {
                var na = 0f
                var nr = 0f
                var ng = 0f
                var nb = 0f
                if (n != null) {
                    val k = xi * 4
                    na = n[k + 3] * alpha
                    if (na > 0f) {
                        nr = n[k] * alpha
                        ng = n[k + 1] * alpha
                        nb = n[k + 2] * alpha
                    }
                }
                var gr = 0f
                var gg = 0f
                var gb = 0f
                if (g != null) {
                    val k = xi * 3
                    gr = g[k] * alpha
                    gg = g[k + 1] * alpha
                    gb = g[k + 2] * alpha
                }
                if (na <= 1e-4f && gr + gg + gb <= VISIBLE_GLOW) continue
                val x = left + xi
                val idx = rowBase + x
                val d = dst[idx]
                val da = (d ushr 24) / 255f
                val dr = ((d shr 16) and 0xFF) / 255f
                val dg = ((d shr 8) and 0xFF) / 255f
                val db = (d and 0xFF) / 255f
                val dith = bayer[by + (x and 7)]
                if (da >= 0.999f) {
                    val inv = 1f - na
                    val r = nr + dr * inv + gr
                    val gC = ng + dg * inv + gg
                    val b = nb + db * inv + gb
                    dst[idx] = (0xFF shl 24) or (q8(r, dith) shl 16) or (q8(gC, dith) shl 8) or q8(b, dith)
                } else {
                    // Transparent destination: premultiplied over, then glow adds light (and coverage).
                    val inv = 1f - na
                    var pr = nr + dr * da * inv
                    var pg = ng + dg * da * inv
                    var pb = nb + db * da * inv
                    var a = na + da * inv
                    pr = min(1f, pr + gr)
                    pg = min(1f, pg + gg)
                    pb = min(1f, pb + gb)
                    val gMax = max(gr, max(gg, gb)).coerceAtMost(1f)
                    a = min(1f, a + gMax * (1f - a))
                    if (a <= 1e-5f) continue
                    val invA = 1f / a
                    dst[idx] = (q8(a, dith) shl 24) or (q8(pr * invA, dith) shl 16) or (q8(pg * invA, dith) shl 8) or q8(pb * invA, dith)
                }
            }
        }
    }

    /** Same look as [compositeInto], as separate layers for GPU drawing (Android preview). */
    fun renderLayers(frame: ParticleFrame, opacity: Float = 1f): ParticleLayers? {
        if (frame.isEmpty()) return null
        val alpha = layerAlpha(frame, opacity)
        if (alpha <= 0f) return null
        val left = frame.left
        val top = frame.top
        val width = frame.right - frame.left
        val height = frame.bottom - frame.top
        if (width <= 0 || height <= 0) return null
        val mask = frame.prims.layerMask
        val hasAdd = (mask and ((1 shl FINE_ADD) or (1 shl SOFT_ADD))) != 0
        // A flame also occludes what is behind it, through the normal layer.
        val flameOccludes = frame.style.flameLevel > 0f && (mask and (1 shl SOFT_ADD)) != 0
        val hasNormal = (mask and ((1 shl FINE_NORMAL) or (1 shl SOFT_NORMAL))) != 0 || flameOccludes
        val normal = if (hasNormal) IntArray(width * height) else null
        val additive = if (hasAdd) IntArray(width * height) { OPAQUE_BLACK } else null
        val bayer = ParticleLuts.bayer
        ParticleComposer(frame, left, top, frame.right, frame.bottom).run { y, x0, x1, n, g ->
            val row = (y - top) * width
            val by = (y and 7) shl 3
            if (n != null && normal != null) {
                for (xi in x0 until x1) {
                    val k = xi * 4
                    val a = n[k + 3]
                    if (a <= 1e-4f) continue
                    val dith = bayer[by + ((left + xi) and 7)]
                    val inv = 1f / a
                    normal[row + xi] = (q8(a * alpha, dith) shl 24) or (q8(n[k] * inv, dith) shl 16) or
                        (q8(n[k + 1] * inv, dith) shl 8) or q8(n[k + 2] * inv, dith)
                }
            }
            if (g != null && additive != null) {
                for (xi in x0 until x1) {
                    val k = xi * 3
                    val r = g[k] * alpha
                    val gg = g[k + 1] * alpha
                    val b = g[k + 2] * alpha
                    if (r + gg + b <= VISIBLE_GLOW) continue
                    val dith = bayer[by + ((left + xi) and 7)]
                    additive[row + xi] = OPAQUE_BLACK or (q8(r, dith) shl 16) or (q8(gg, dith) shl 8) or q8(b, dith)
                }
            }
        }
        return ParticleLayers(left, top, width, height, normal, additive)
    }

    private const val OPAQUE_BLACK = -0x1000000 // 0xFF000000

    /** Glow below a quarter of an 8-bit step can never show: such pixels are left untouched. */
    private const val VISIBLE_GLOW = 0.25f / 255f

    private fun layerAlpha(frame: ParticleFrame, opacity: Float): Float {
        val a = opacity * frame.layerAlpha
        return if (a.isFinite()) a.coerceIn(0f, 1f) else 0f
    }

    /** 0..1 float to 0..255 with an ordered-dither offset (kills banding in soft gradients). */
    private fun q8(v: Float, dither: Float): Int {
        val x = (v * 255f + 0.5f + dither).toInt()
        return if (x < 0) 0 else if (x > 255) 255 else x
    }
}

/**
 * Renders a frame row by row: low-resolution soft layers and the bloom are built once, full-resolution
 * layers are rasterised in bands of [BAND] rows, and each finished row is handed to a sink as
 * premultiplied normal colour (4 floats/px) and shouldered glow (3 floats/px), null when empty.
 * Arrays are indexed from the frame's left edge; only columns [x0, x1) of a row carry content, and
 * rows or columns where no layer has visible content are never handed out.
 */
internal class ParticleComposer(
    private val frame: ParticleFrame,
    private val left: Int,
    private val top: Int,
    private val right: Int,
    private val bottom: Int
) {
    fun interface RowSink {
        fun row(y: Int, x0: Int, x1: Int, normal: FloatArray?, glow: FloatArray?)
    }

    private val width = right - left
    private val list = frame.prims
    private val style = frame.style
    private val mask = list.layerMask
    private val hasFineAdd = (mask and (1 shl FINE_ADD)) != 0
    private val hasSoftAdd = (mask and (1 shl SOFT_ADD)) != 0
    private val hasFineNorm = (mask and (1 shl FINE_NORMAL)) != 0
    private val hasSoftNorm = (mask and (1 shl SOFT_NORMAL)) != 0
    private val flameLevel = style.flameLevel
    private val flameRamp = style.flameRamp
    private val flameInv = if (flameLevel > 0f) 1f / flameLevel else 0f
    private val flameRow = FloatArray(if (flameLevel > 0f) width else 0)
    /** The flame also darkens what is behind it (see [ParticleRenderStyle.flameRamp]). */
    private val flameOccludes = flameLevel > 0f && flameRamp.size >= (ParticleTuning.FLAME_RAMP_N + 1) * 4

    /** Bilinear reader of a low-resolution target for the output rows, one row at a time. */
    private inner class Sampler(val t: ParticleTarget) {
        private val ch = t.channels
        val col = IntArray(width)
        val frac = FloatArray(width)
        /** Vertically interpolated low-res row (only the span in use is valid). */
        val vrow = FloatArray(t.w * ch)
        var active = false
        /** Output span (relative to left, end exclusive) that this layer can touch on the current row. */
        var xa = 0
        var xb = 0

        init {
            val maxI = max(0, t.w - 2)
            for (xi in 0 until width) {
                val bx = (left + xi + 0.5f - t.ox) * t.scale - 0.5f
                var i = floor(bx).toInt()
                if (i < 0) i = 0 else if (i > maxI) i = maxI
                col[xi] = i
                frac[xi] = (bx - i).coerceIn(0f, 1f)
            }
        }

        fun setRow(y: Int) {
            val byf = (y + 0.5f - t.oy) * t.scale - 0.5f
            var j = floor(byf).toInt()
            val maxJ = max(0, t.rows - 2)
            if (j < 0) j = 0 else if (j > maxJ) j = maxJ
            val fy = (byf - j).coerceIn(0f, 1f)
            val j1 = min(j + 1, t.rows - 1)
            val d0 = t.rowDirty[j]
            val d1 = t.rowDirty[j1]
            active = d0 || d1
            if (!active) return
            var c0 = Int.MAX_VALUE
            var c1 = -1
            if (d0) { c0 = t.colMin[j]; c1 = t.colMax[j] }
            if (d1) { c0 = min(c0, t.colMin[j1]); c1 = max(c1, t.colMax[j1]) }
            // Low-res columns [c0 - 1, c1 + 1] can contribute through the bilinear footprint.
            val lo = max(0, c0 - 1)
            val hi = min(t.w - 1, c1 + 1)
            val d = t.data
            val r0 = j * t.w * ch
            val r1 = j1 * t.w * ch
            for (k in lo * ch until (hi + 1) * ch) {
                val a = d[r0 + k]
                vrow[k] = a + (d[r1 + k] - a) * fy
            }
            // Zero two neighbours on each side: every output column of [xa, xb) reads within them.
            for (k in max(0, lo - 2) * ch until lo * ch) vrow[k] = 0f
            for (k in (hi + 1) * ch until min(t.w, hi + 3) * ch) vrow[k] = 0f
            xa = (floor((lo - 0.5f) / t.scale + t.ox - 0.5f).toInt() - left).coerceIn(0, width)
            xb = (ceil((hi + 1.5f) / t.scale + t.ox - 0.5f).toInt() + 1 - left).coerceIn(0, width)
            if (xb <= xa) active = false
        }
    }

    private fun lowTarget(channels: Int, scale: Float): ParticleTarget {
        val w = max(2, ceil(width * scale).toInt() + 2)
        val h = max(2, ceil((bottom - top) * scale).toInt() + 2)
        return ParticleTarget(w, h, channels, left.toFloat(), top.toFloat(), scale)
    }

    private fun drawLayer(t: ParticleTarget, layerA: Int, layerB: Int = -1) {
        for (i in 0 until list.size) {
            val l = list.layer(i)
            if (l == layerA || l == layerB) ParticleRaster.draw(list, i, t)
        }
    }

    private fun buildBloom(softAdd: ParticleTarget?): ParticleTarget? {
        val down = style.bloomDown
        if (down <= 0) return null
        val t = lowTarget(3, 1f / down)
        drawLayer(t, FINE_ADD)
        // The soft layer is already rasterised: resample it instead of drawing its primitives again
        // (the bloom blur hides the difference).
        if (softAdd != null) resampleInto(softAdd, t) else drawLayer(t, SOFT_ADD)
        if (!t.dirty) return null
        val wide = t.data.copyOf()
        val tmp = FloatArray(t.data.size)
        ParticleRaster.boxBlurRgb(t.data, tmp, t.w, t.rows, style.bloomRadii1)
        ParticleRaster.boxBlurRgb(wide, tmp, t.w, t.rows, style.bloomRadii2)
        val w1 = style.bloomWeight1
        val w2 = style.bloomWeight2
        val d = t.data
        for (i in d.indices) d[i] = d[i] * w1 + wide[i] * w2
        // Bloom below a quarter of an 8-bit step can never show: leave those pixels untouched.
        t.rescanSpans(VISIBLE_GLOW)
        return if (t.dirty) t else null
    }

    /** Adds a low-resolution RGB target into another one at a different scale (bilinear), marking spans. */
    private fun resampleInto(src: ParticleTarget, dst: ParticleTarget) {
        if (!src.dirty) return
        val sd = src.data
        val dd = dst.data
        val sw = src.w
        val maxI = max(0, sw - 2)
        val maxJ = max(0, src.rows - 2)
        val k = src.scale / dst.scale
        for (by in 0 until dst.rows) {
            val sy = (by + 0.5f) * k + (dst.oy - src.oy) * src.scale - 0.5f
            var j = floor(sy).toInt()
            if (j < -1 || j > src.rows - 1) continue
            if (j < 0) j = 0 else if (j > maxJ) j = maxJ
            val j1 = min(j + 1, src.rows - 1)
            val d0 = src.rowDirty[j]
            val d1 = src.rowDirty[j1]
            if (!d0 && !d1) continue
            var c0 = Int.MAX_VALUE
            var c1 = -1
            if (d0) { c0 = src.colMin[j]; c1 = src.colMax[j] }
            if (d1) { c0 = min(c0, src.colMin[j1]); c1 = max(c1, src.colMax[j1]) }
            val fy = (sy - j).coerceIn(0f, 1f)
            // Destination columns whose sample can reach source columns [c0 - 1, c1 + 1].
            val off = (dst.ox - src.ox) * src.scale - 0.5f
            val bx0 = max(0, floor((c0 - 1 - off) / k - 0.5f).toInt())
            val bx1 = min(dst.w - 1, ceil((c1 + 1 - off) / k - 0.5f).toInt())
            if (bx1 < bx0) continue
            val r0 = j * sw * 3
            val r1 = j1 * sw * 3
            var wrote = false
            for (bx in bx0..bx1) {
                val sx = (bx + 0.5f) * k + off
                var i = floor(sx).toInt()
                if (i < 0) i = 0 else if (i > maxI) i = maxI
                val fx = (sx - i).coerceIn(0f, 1f)
                val a = r0 + i * 3
                val b = r1 + i * 3
                val o = (by * dst.w + bx) * 3
                for (c in 0 until 3) {
                    val v0 = sd[a + c] + (sd[a + 3 + c] - sd[a + c]) * fx
                    val v1 = sd[b + c] + (sd[b + 3 + c] - sd[b + c]) * fx
                    val v = v0 + (v1 - v0) * fy
                    if (v > 0f) { dd[o + c] += v; wrote = true }
                }
            }
            if (wrote) dst.markSpan(by, by, bx0, bx1)
        }
    }

    fun run(sink: RowSink) {
        if (width <= 0 || bottom <= top) return
        val softAdd = if (hasSoftAdd) lowTarget(3, style.softScale).also { drawLayer(it, SOFT_ADD) } else null
        val softNorm = if (hasSoftNorm) lowTarget(4, style.softNormalScale).also { drawLayer(it, SOFT_NORMAL) } else null
        val bloom = if (hasFineAdd || hasSoftAdd) buildBloom(softAdd) else null
        val sAdd = softAdd?.takeIf { it.dirty }?.let { Sampler(it) }
        val sNorm = softNorm?.takeIf { it.dirty }?.let { Sampler(it) }
        val sBloom = bloom?.let { Sampler(it) }

        val band = BAND
        val fineAdd = if (hasFineAdd) ParticleTarget(width, band, 3, left.toFloat(), top.toFloat(), 1f) else null
        val fineNorm = if (hasFineNorm) ParticleTarget(width, band, 4, left.toFloat(), top.toFloat(), 1f) else null
        val rowN = FloatArray(width * 4)
        val rowG = FloatArray(width * 3)

        var by = top
        while (by < bottom) {
            val be = min(bottom, by + band)
            if (fineAdd != null || fineNorm != null) {
                fineAdd?.clear()
                fineNorm?.clear()
                fineAdd?.row0 = by - top
                fineNorm?.row0 = by - top
                val y0 = by.toFloat()
                val y1 = be.toFloat()
                for (i in 0 until list.size) {
                    val target = when (list.layer(i)) {
                        FINE_ADD -> fineAdd
                        FINE_NORMAL -> fineNorm
                        else -> null
                    } ?: continue
                    if (ParticleRaster.touchesRows(list, i, y0, y1)) ParticleRaster.draw(list, i, target)
                }
            }
            for (y in by until be) {
                val local = y - by
                val fnRow = fineNorm != null && fineNorm.rowDirty[local]
                val faRow = fineAdd != null && fineAdd.rowDirty[local]
                sNorm?.setRow(y)
                sAdd?.setRow(y)
                sBloom?.setRow(y)
                val sn = sNorm?.takeIf { it.active }
                val sa = sAdd?.takeIf { it.active }
                if (sa != null && flameLevel > 0f) computeFlameRow(sa)
                val sb = sBloom?.takeIf { it.active }
                // Output span of each layer group on this row.
                var na = Int.MAX_VALUE
                var nb = Int.MIN_VALUE
                if (fnRow) { na = fineNorm!!.colMin[local]; nb = fineNorm.colMax[local] + 1 }
                if (sn != null) { na = min(na, sn.xa); nb = max(nb, sn.xb) }
                val occ = if (flameOccludes) sa else null
                if (occ != null) { na = min(na, occ.xa); nb = max(nb, occ.xb) }
                var ga = Int.MAX_VALUE
                var gb = Int.MIN_VALUE
                if (faRow) { ga = fineAdd!!.colMin[local]; gb = fineAdd.colMax[local] + 1 }
                if (sa != null) { ga = min(ga, sa.xa); gb = max(gb, sa.xb) }
                if (sb != null) { ga = min(ga, sb.xa); gb = max(gb, sb.xb) }
                val normActive = nb > na
                val glowActive = gb > ga
                if (!normActive && !glowActive) continue
                if (normActive) composeNormalRow(rowN, na, nb, if (fnRow) fineNorm else null, local, sn, occ)
                if (glowActive) composeGlowRow(rowG, ga, gb, if (faRow) fineAdd else null, local, sa, sb)
                val x0 = min(if (normActive) na else Int.MAX_VALUE, if (glowActive) ga else Int.MAX_VALUE)
                val x1 = max(if (normActive) nb else Int.MIN_VALUE, if (glowActive) gb else Int.MIN_VALUE)
                // Columns of the union span outside one group's own span must read as empty for it.
                if (normActive) { clearOutside(rowN, 4, x0, x1, na, nb) }
                if (glowActive) { clearOutside(rowG, 3, x0, x1, ga, gb) }
                sink.row(y, x0, x1, if (normActive) rowN else null, if (glowActive) rowG else null)
            }
            by = be
        }
    }

    private fun clearOutside(row: FloatArray, ch: Int, x0: Int, x1: Int, a: Int, b: Int) {
        if (a > x0) row.fill(0f, x0 * ch, a * ch)
        if (b < x1) row.fill(0f, b * ch, x1 * ch)
    }

    private fun composeNormalRow(
        out: FloatArray, xa: Int, xb: Int, fine: ParticleTarget?, localRow: Int, soft: Sampler?, flame: Sampler?
    ) {
        if (fine != null) {
            val base = localRow * width * 4
            fine.data.copyInto(out, xa * 4, base + xa * 4, base + xb * 4)
        } else {
            out.fill(0f, xa * 4, xb * 4)
        }
        if (soft != null) addSoftNormal(out, xa, xb, soft)
        if (flame != null) addFlameOcclusion(out, max(xa, flame.xa), min(xb, flame.xb))
    }

    private fun addSoftNormal(out: FloatArray, xa: Int, xb: Int, soft: Sampler) {
        val v = soft.vrow
        val from = max(xa, soft.xa)
        val to = min(xb, soft.xb)
        for (xi in from until to) {
            val k = xi * 4
            val under = 1f - out[k + 3]
            if (under <= 0f) continue
            val i = soft.col[xi] * 4
            val fx = soft.frac[xi]
            // Bilinear in premultiplied space (no dark fringes), composited under the fine layer.
            val a = v[i + 3] + (v[i + 7] - v[i + 3]) * fx
            if (a <= 0f) continue
            out[k] += (v[i] + (v[i + 4] - v[i]) * fx) * under
            out[k + 1] += (v[i + 1] + (v[i + 5] - v[i + 1]) * fx) * under
            out[k + 2] += (v[i + 2] + (v[i + 6] - v[i + 2]) * fx) * under
            out[k + 3] += a * under
        }
    }

    private fun composeGlowRow(out: FloatArray, xa: Int, xb: Int, fine: ParticleTarget?, localRow: Int, soft: Sampler?, bloom: Sampler?) {
        if (fine != null) {
            val base = localRow * width * 3
            fine.data.copyInto(out, xa * 3, base + xa * 3, base + xb * 3)
        } else {
            out.fill(0f, xa * 3, xb * 3)
        }
        if (soft != null) {
            if (flameLevel > 0f) addFlame(out, max(xa, soft.xa), min(xb, soft.xb))
            else addBilinear(out, soft, max(xa, soft.xa), min(xb, soft.xb))
        }
        if (bloom != null) addBilinear(out, bloom, max(xa, bloom.xa), min(xb, bloom.xb))
        for (k in xa * 3 until xb * 3) out[k] = ParticleLuts.shoulder(out[k])
    }

    /**
     * Flame density of the soft layer (strongest channel over the flame level) for the sampler's span of
     * the current row, into [flameRow]; shared by the flame's light and its occlusion.
     */
    private fun computeFlameRow(s: Sampler) {
        val v = s.vrow
        val row = flameRow
        val inv = flameInv
        for (xi in s.xa until s.xb) {
            val i = s.col[xi] * 3
            val fx = s.frac[xi]
            val r = v[i] + (v[i + 3] - v[i]) * fx
            val g = v[i + 1] + (v[i + 4] - v[i + 1]) * fx
            val b = v[i + 2] + (v[i + 5] - v[i + 2]) * fx
            row[xi] = max(r, max(g, b)) * inv
        }
    }

    /**
     * Adds the soft layer seen as a flame: its density picks the flame's colour and brightness from the
     * flame ramp (crisp edge, deep red tips, orange body, white-yellow core).
     */
    private fun addFlame(out: FloatArray, from: Int, to: Int) {
        val ramp = flameRamp
        val level = flameLevel
        val row = flameRow
        for (xi in from until to) {
            val d = row[xi]
            if (d <= FLAME_EMPTY) continue
            val fi = min(d * FLAME_INDEX, FLAME_LAST)
            val j = fi.toInt()
            val f = fi - j
            val o = j * 4
            val k = xi * 3
            out[k] += (ramp[o] + (ramp[o + 4] - ramp[o]) * f) * level
            out[k + 1] += (ramp[o + 1] + (ramp[o + 5] - ramp[o + 1]) * f) * level
            out[k + 2] += (ramp[o + 2] + (ramp[o + 6] - ramp[o + 2]) * f) * level
        }
    }

    /** Puts the flame's occlusion (black, premultiplied) under the normal layers already in [out]. */
    private fun addFlameOcclusion(out: FloatArray, from: Int, to: Int) {
        val ramp = flameRamp
        val k0 = min(1f, flameLevel)
        val row = flameRow
        for (xi in from until to) {
            val d = row[xi]
            if (d <= FLAME_EMPTY) continue
            val fi = min(d * FLAME_INDEX, FLAME_LAST)
            val j = fi.toInt()
            val o = j * 4 + 3
            val occ = (ramp[o] + (ramp[o + 4] - ramp[o]) * (fi - j)) * k0
            val k = xi * 4 + 3
            out[k] += occ * (1f - out[k])
        }
    }

    private fun addBilinear(out: FloatArray, s: Sampler, from: Int, to: Int) {
        val v = s.vrow
        for (xi in from until to) {
            val i = s.col[xi] * 3
            val fx = s.frac[xi]
            val k = xi * 3
            out[k] += v[i] + (v[i + 3] - v[i]) * fx
            out[k + 1] += v[i + 1] + (v[i + 4] - v[i + 1]) * fx
            out[k + 2] += v[i + 2] + (v[i + 5] - v[i + 2]) * fx
        }
    }

    private companion object {
        const val BAND = 32
        /** Flame ramp lookup: index per unit density, last usable index, and the density shown as empty. */
        const val FLAME_INDEX = ParticleTuning.FLAME_RAMP_N / ParticleTuning.FLAME_D_MAX
        const val FLAME_LAST = ParticleTuning.FLAME_RAMP_N - 1.0001f
        const val FLAME_EMPTY = 0.15f
        /** A quarter of an 8-bit step. */
        const val VISIBLE_GLOW = 0.25f / 255f
    }
}
