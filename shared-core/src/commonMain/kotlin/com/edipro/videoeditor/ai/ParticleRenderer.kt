package com.edipro.videoeditor.ai

import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_ADD
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_NORMAL
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_ADD
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_NORMAL
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
 * untouched. Glowing cores also hold out part of what is behind them (a small "over" component), so their
 * colour survives on bright footage instead of burning to white. Smoke, snow, confetti and bubbles are
 * premultiplied and normal-blended.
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
        val u8 = UNIT_8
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
                val ai = d ushr 24
                val dr = u8[(d shr 16) and 0xFF]
                val dg = u8[(d shr 8) and 0xFF]
                val db = u8[d and 0xFF]
                val dith = bayer[by + (x and 7)]
                if (ai == 0xFF) {
                    val inv = 1f - na
                    val r = nr + dr * inv + gr
                    val gC = ng + dg * inv + gg
                    val b = nb + db * inv + gb
                    dst[idx] = (0xFF shl 24) or (q8(r, dith) shl 16) or (q8(gC, dith) shl 8) or q8(b, dith)
                } else {
                    // Transparent destination: premultiplied over, then glow adds light (and coverage).
                    val da = u8[ai]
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

    /**
     * Same look as [compositeInto], as separate layers for GPU drawing (Android preview).
     *
     * Pass the previous result as [reuse] to render into its arrays instead of allocating new ones (a
     * preview at 30 fps would otherwise allocate megabytes per second): an array is reused when it holds
     * at least width * height pixels, so the result's arrays can be longer than that; rows always have a
     * stride of [ParticleLayers.width]. Do not reuse layers that are still being drawn elsewhere.
     */
    fun renderLayers(frame: ParticleFrame, opacity: Float = 1f, reuse: ParticleLayers? = null): ParticleLayers? {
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
        // Glow (and a flame) also partly occludes what is behind it, through the normal layer.
        val hasNormal = (mask and ((1 shl FINE_NORMAL) or (1 shl SOFT_NORMAL))) != 0 || hasAdd
        val n = width * height
        val normal = if (hasNormal) {
            val r = reuse?.normal
            if (r != null && r.size >= n) r.also { it.fill(0, 0, n) } else IntArray(n)
        } else null
        val additive = if (hasAdd) {
            val r = reuse?.additive
            if (r != null && r.size >= n) r.also { it.fill(OPAQUE_BLACK, 0, n) } else IntArray(n) { OPAQUE_BLACK }
        } else null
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

    /** 8-bit channel values as 0..1 floats (the same values as v / 255f, without a division per pixel). */
    private val UNIT_8 = FloatArray(256) { it / 255f }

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
 * Renders a frame row by row and hands each finished row to a sink as premultiplied normal colour
 * (4 floats/px) and shouldered glow (3 floats/px), null when empty. Arrays are indexed from the frame's
 * left edge; only columns [x0, x1) of a row carry content, and rows or columns where no layer has visible
 * content are never handed out.
 *
 * Every primitive is drawn at the coarsest resolution that still gives its narrowest feature
 * [LOD_MIN_TEXELS] texels (level k = 1/2^k of the canvas resolution; level 0 is rasterised in bands of
 * [BAND] rows at full resolution), so a primitive costs about the same whatever its size. The flame
 * density field (fire) and the smoke puffs go to their own layers, whose resolution the simulation picked
 * from a work budget. Coarser normal-blended levels are composited over finer ones (bigger = nearer), all
 * of them over the smoke layer.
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
    private val flameLevel = style.flameLevel
    private val flameRamp = style.flameRamp
    private val flameMode = flameLevel > 0f && flameRamp.size >= (ParticleTuning.FLAME_RAMP_N + 1) * 4
    private val flameInv = if (flameMode) 1f / flameLevel else 0f
    /** Current row of the flame: colour (3 floats/px) and occlusion (1 float/px), see [FlameField]. */
    private val flameCol = FloatArray(if (flameMode) max(width, 0) * 3 else 0)
    private val flameOcc = FloatArray(if (flameMode) max(width, 0) else 0)
    /** Glow occlusion ("over" part of emissive particles) of the current row, see [GLOW_OVER_CORE]. */
    private val glowOver = (list.layerMask and ((1 shl FINE_ADD) or (1 shl SOFT_ADD))) != 0
    private val rowO = FloatArray(if (glowOver) max(width, 0) else 0)

    /** Texels rasterised plus output pixels composed by the last [run]: a deterministic cost measure. */
    var work = 0L
        private set

    /** Primitive indices per group (see [G_NORM0], [G_FLAME], [G_SMOKE]), in draw order. */
    private val groups: Array<IntArray>
    /** Union box (minX, minY, maxX, maxY) of each group, canvas px. */
    private val boxes = FloatArray(GROUPS * 4)

    init {
        val n = list.size
        val groupOf = IntArray(n)
        val counts = IntArray(GROUPS)
        for (g in 0 until GROUPS) {
            boxes[g * 4] = Float.POSITIVE_INFINITY
            boxes[g * 4 + 1] = Float.POSITIVE_INFINITY
            boxes[g * 4 + 2] = Float.NEGATIVE_INFINITY
            boxes[g * 4 + 3] = Float.NEGATIVE_INFINITY
        }
        val f = list.f
        for (i in 0 until n) {
            val g = groupFor(i)
            groupOf[i] = g
            counts[g]++
            val o = i * ParticleDrawList.STRIDE
            val b = g * 4
            if (f[o + ParticleDrawList.B_MINX] < boxes[b]) boxes[b] = f[o + ParticleDrawList.B_MINX]
            if (f[o + ParticleDrawList.B_MINY] < boxes[b + 1]) boxes[b + 1] = f[o + ParticleDrawList.B_MINY]
            if (f[o + ParticleDrawList.B_MAXX] > boxes[b + 2]) boxes[b + 2] = f[o + ParticleDrawList.B_MAXX]
            if (f[o + ParticleDrawList.B_MAXY] > boxes[b + 3]) boxes[b + 3] = f[o + ParticleDrawList.B_MAXY]
        }
        groups = Array(GROUPS) { IntArray(counts[it]) }
        val fill = IntArray(GROUPS)
        for (i in 0 until n) {
            val g = groupOf[i]
            groups[g][fill[g]++] = i
        }
    }

    private fun groupFor(i: Int): Int = when (list.layer(i)) {
        SOFT_ADD -> if (flameMode) G_FLAME else levelOf(i, additive = true)
        FINE_ADD -> levelOf(i, additive = true)
        SOFT_NORMAL -> G_SMOKE
        else -> G_NORM0 + levelOf(i, additive = false)
    }

    /** Resolution level of a primitive from its narrowest feature (canvas px). Crisp shapes stay at level 0. */
    private fun levelOf(i: Int, additive: Boolean): Int {
        val f = list.f
        val o = i * ParticleDrawList.STRIDE
        val feature = when (list.kind(i)) {
            ParticleDrawList.DOT -> if (additive) f[o + 6] else max(0.85f, f[o + 11] * f[o + 6] * 1.25f)
            ParticleDrawList.STREAK -> min(f[o + 8], f[o + 9])
            ParticleDrawList.GLINT -> f[o + 7]
            ParticleDrawList.RING -> f[o + 7]
            else -> 0f
        }
        var k = 0
        var limit = 2f * LOD_MIN_TEXELS
        while (k < MAX_LOD && feature >= limit) {
            k++
            limit *= 2f
        }
        return k
    }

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
            active = false
            val byf = (y + 0.5f - t.oy) * t.scale - 0.5f
            if (byf <= -1f || byf >= t.rows.toFloat()) return
            var j = floor(byf).toInt()
            val maxJ = max(0, t.rows - 2)
            if (j < 0) j = 0 else if (j > maxJ) j = maxJ
            val fy = (byf - j).coerceIn(0f, 1f)
            val j1 = min(j + 1, t.rows - 1)
            val d0 = t.rowDirty[j]
            val d1 = t.rowDirty[j1]
            if (!d0 && !d1) return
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
            active = xb > xa
        }
    }

    /** A low-resolution target covering a group's box (clamped to the frame), padded by [pad] px and one texel. */
    private fun groupTarget(g: Int, channels: Int, scale: Float, pad: Float): ParticleTarget {
        val b = g * 4
        return boxTarget(channels, scale, boxes[b] - pad, boxes[b + 1] - pad, boxes[b + 2] + pad, boxes[b + 3] + pad)
    }

    private fun boxTarget(channels: Int, scale: Float, x0: Float, y0: Float, x1: Float, y1: Float): ParticleTarget {
        val bx0 = max(x0, left.toFloat())
        val by0 = max(y0, top.toFloat())
        val bx1 = min(x1, right.toFloat())
        val by1 = min(y1, bottom.toFloat())
        val m = 1f / scale
        val w = max(2, ceil((bx1 - bx0) * scale).toInt() + 3)
        val h = max(2, ceil((by1 - by0) * scale).toInt() + 3)
        return ParticleTarget(w, h, channels, bx0 - m, by0 - m, scale)
    }

    private fun drawGroup(t: ParticleTarget, g: Int) {
        for (i in groups[g]) ParticleRaster.draw(list, i, t)
    }

    /**
     * Bloom buffer: glow energy at 1/[ParticleRenderStyle.bloomDown] resolution, blurred twice (tight and
     * wide glow). Additive levels flagged in [merged] (at or below this resolution) are also added after the
     * blur, unblurred, so the compositor reads them from here instead of from their own layer.
     */
    private fun buildBloom(flame: ParticleTarget?, addLod: Array<ParticleTarget?>, merged: BooleanArray): ParticleTarget? {
        val down = style.bloomDown
        if (down <= 0) return null
        val t = boxTarget(3, 1f / down, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        // Small primitives are drawn again at bloom resolution; coarser layers are already rasterised and
        // are resampled instead (the bloom blur hides the difference).
        drawGroup(t, 0)
        var m: ParticleTarget? = null
        for (k in 1..MAX_LOD) {
            val lt = addLod[k] ?: continue
            if (merged[k]) {
                val mm = m ?: ParticleTarget(t.w, t.rows, 3, t.ox, t.oy, t.scale).also { m = it }
                resampleInto(lt, mm)
            } else {
                resampleInto(lt, t)
            }
        }
        m?.let { addSameGrid(it, t) }
        // The flame glows with the colours it shows (its density seen through the ramp).
        if (flame != null) resampleInto(flame, t)
        if (!t.dirty) return null
        // The wide glow is four times wider than the tight one: it is blurred on a 2x coarser grid and
        // added back bilinearly, which costs a quarter as much.
        val wide = ParticleTarget((t.w + 1) / 2 + 1, (t.rows + 1) / 2 + 1, 3, t.ox, t.oy, t.scale * 0.5f)
        downsample2x(t, wide, style.bloomWeight2)
        val tmp = FloatArray(t.data.size)
        ParticleRaster.boxBlurRgb(t.data, tmp, t.w, t.rows, style.bloomRadii1)
        ParticleRaster.boxBlurRgb(wide.data, tmp, wide.w, wide.rows, style.bloomRadii2)
        val w1 = style.bloomWeight1
        val d = t.data
        for (i in d.indices) d[i] *= w1
        upsample2xAdd(wide, t)
        m?.let { addSameGrid(it, t) }
        t.work += d.size.toLong() * 4 + wide.data.size.toLong() * 3 + (m?.work ?: 0L)
        // Bloom below a quarter of an 8-bit step can never show: leave those pixels untouched.
        t.rescanSpans(VISIBLE_GLOW)
        return if (t.dirty) t else null
    }

    /** dst += src for two RGB targets on the same grid, over src's dirty spans. */
    private fun addSameGrid(src: ParticleTarget, dst: ParticleTarget) {
        val sd = src.data
        val dd = dst.data
        for (j in 0 until src.rows) {
            if (!src.rowDirty[j]) continue
            val a = (j * src.w + src.colMin[j]) * 3
            val b = (j * src.w + src.colMax[j] + 1) * 3
            for (k in a until b) dd[k] += sd[k]
            dst.markSpan(j, j, src.colMin[j], src.colMax[j])
        }
    }

    /** Adds [src] (RGB, half the resolution of [dst], same origin) into [dst], upsampled bilinearly. */
    private fun upsample2xAdd(src: ParticleTarget, dst: ParticleTarget) {
        val sw = src.w
        val sh = src.rows
        val dw = dst.w
        val sd = src.data
        val dd = dst.data
        for (by in 0 until dst.rows) {
            // Destination texel centres fall a quarter of a source texel either side of source centres.
            val j = (by - 1) shr 1
            val fy = if (by and 1 == 0) 0.75f else 0.25f
            val r0 = j.coerceIn(0, sh - 1) * sw * 3
            val r1 = (j + 1).coerceIn(0, sh - 1) * sw * 3
            var o = by * dw * 3
            for (bx in 0 until dw) {
                val i = (bx - 1) shr 1
                val fx = if (bx and 1 == 0) 0.75f else 0.25f
                val a = i.coerceIn(0, sw - 1) * 3
                val b = (i + 1).coerceIn(0, sw - 1) * 3
                for (c in 0 until 3) {
                    val v0 = sd[r0 + a + c] + (sd[r0 + b + c] - sd[r0 + a + c]) * fx
                    val v1 = sd[r1 + a + c] + (sd[r1 + b + c] - sd[r1 + a + c]) * fx
                    dd[o + c] += v0 + (v1 - v0) * fy
                }
                o += 3
            }
        }
        dst.markSpan(0, dst.rows - 1, 0, dw - 1)
    }

    /** 2x2 box average of [src] (RGB) into [dst] (half its resolution, same origin), times [gain]. */
    private fun downsample2x(src: ParticleTarget, dst: ParticleTarget, gain: Float) {
        val sd = src.data
        val dd = dst.data
        val sw = src.w
        val k = 0.25f * gain
        for (j in 0 until src.rows) {
            if (!src.rowDirty[j]) continue
            val dj = j shr 1
            val base = j * sw * 3
            for (i in src.colMin[j]..src.colMax[j]) {
                val s0 = base + i * 3
                val o = (dj * dst.w + (i shr 1)) * 3
                dd[o] += sd[s0] * k
                dd[o + 1] += sd[s0 + 1] * k
                dd[o + 2] += sd[s0 + 2] * k
            }
        }
    }

    /**
     * Adds a low-resolution target into an RGB one at a different scale (bilinear), marking spans. A
     * 1-channel source is the flame density, added as the flame's colour.
     */
    private fun resampleInto(src: ParticleTarget, dst: ParticleTarget) {
        if (!src.dirty) return
        if (src.channels == 1) {
            resampleFlameInto(src, dst)
            return
        }
        val sd = src.data
        val dd = dst.data
        val sw = src.w
        val maxI = max(0, sw - 2)
        val maxJ = max(0, src.rows - 2)
        val k = src.scale / dst.scale
        val off = (dst.ox - src.ox) * src.scale - 0.5f
        // Source column and weight of every destination column.
        if (resCol.size < dst.w) {
            resCol = IntArray(dst.w)
            resFrac = FloatArray(dst.w)
        }
        val colI = resCol
        val colF = resFrac
        for (bx in 0 until dst.w) {
            val sx = (bx + 0.5f) * k + off
            var i = floor(sx).toInt()
            if (i < 0) i = 0 else if (i > maxI) i = maxI
            colI[bx] = i * 3
            colF[bx] = (sx - i).coerceIn(0f, 1f)
        }
        var visited = 0L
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
            val bx0 = max(0, floor((c0 - 1 - off) / k - 0.5f).toInt())
            val bx1 = min(dst.w - 1, ceil((c1 + 1 - off) / k - 0.5f).toInt())
            if (bx1 < bx0) continue
            visited += bx1 - bx0 + 1
            val r0 = j * sw * 3
            val r1 = j1 * sw * 3
            var o = (by * dst.w + bx0) * 3
            for (bx in bx0..bx1) {
                val fx = colF[bx]
                val a = r0 + colI[bx]
                val b = r1 + colI[bx]
                val t0 = sd[a] + (sd[a + 3] - sd[a]) * fx
                val u0 = sd[b] + (sd[b + 3] - sd[b]) * fx
                dd[o] += t0 + (u0 - t0) * fy
                val t1 = sd[a + 1] + (sd[a + 4] - sd[a + 1]) * fx
                val u1 = sd[b + 1] + (sd[b + 4] - sd[b + 1]) * fx
                dd[o + 1] += t1 + (u1 - t1) * fy
                val t2 = sd[a + 2] + (sd[a + 5] - sd[a + 2]) * fx
                val u2 = sd[b + 2] + (sd[b + 5] - sd[b + 2]) * fx
                dd[o + 2] += t2 + (u2 - t2) * fy
                o += 3
            }
            dst.markSpan(by, by, bx0, bx1)
        }
        dst.work += visited
    }

    private var resCol = IntArray(0)
    private var resFrac = FloatArray(0)

    fun run(sink: RowSink) {
        work = 0L
        smokeWork = 0L
        if (width <= 0 || bottom <= top) return
        val flameDetail = style.flameDetail
        val flameT = if (groups[G_FLAME].isNotEmpty()) {
            // Padded by the reach of the flame's detail warp, so pixels it pulls flame into are covered.
            val pad = flameDetail?.let { maxWarpPx(it) } ?: 0f
            groupTarget(G_FLAME, 1, style.softScale, pad).also { drawGroup(it, G_FLAME) }
        } else null
        val smokeT = if (groups[G_SMOKE].isNotEmpty()) {
            groupTarget(G_SMOKE, 4, style.softNormalScale, 0f).also { drawGroup(it, G_SMOKE) }
        } else null
        // Fire's thin smoke is faint and soft: its texture is applied at its own layer's resolution.
        val smokeDetail = style.smokeDetail
        val smokeFullRes = smokeDetail != null && !flameMode
        if (smokeT != null && smokeDetail != null && !smokeFullRes) modulateSmoke(smokeT, smokeDetail)
        val addLod = arrayOfNulls<ParticleTarget>(MAX_LOD + 1)
        val normLod = arrayOfNulls<ParticleTarget>(MAX_LOD + 1)
        var lodWork = 0L
        for (k in 1..MAX_LOD) {
            val s = 1f / (1 shl k)
            if (groups[k].isNotEmpty()) addLod[k] = groupTarget(k, 3, s, 0f).also { drawGroup(it, k); lodWork += it.work }
            if (groups[G_NORM0 + k].isNotEmpty()) normLod[k] = groupTarget(G_NORM0 + k, 4, s, 0f).also { drawGroup(it, G_NORM0 + k); lodWork += it.work }
        }
        val flame = flameT?.takeIf { it.dirty }?.let { FlameField(it) }
        // Additive levels at or below the bloom buffer's resolution are added into it: one layer to read per
        // output pixel instead of several.
        val merged = BooleanArray(MAX_LOD + 1) { k -> k > 0 && style.bloomDown > 0 && (1 shl k) >= style.bloomDown && addLod[k] != null }
        val bloom = if (groups[0].isNotEmpty() || addLod.any { it != null } || flameT != null) buildBloom(flameT, addLod, merged) else null
        for (k in 1..MAX_LOD) if (merged[k]) addLod[k] = null
        val sSmoke = smokeT?.takeIf { it.dirty }?.let { Sampler(it) }
        val sAdd = Array(MAX_LOD + 1) { k -> addLod[k]?.takeIf { it.dirty }?.let { Sampler(it) } }
        val sNorm = Array(MAX_LOD + 1) { k -> normLod[k]?.takeIf { it.dirty }?.let { Sampler(it) } }
        val sBloom = bloom?.let { Sampler(it) }

        val fineAdd = if (groups[0].isNotEmpty()) ParticleTarget(width, BAND, 3, left.toFloat(), top.toFloat(), 1f) else null
        val fineNorm = if (groups[G_NORM0].isNotEmpty()) ParticleTarget(width, BAND, 4, left.toFloat(), top.toFloat(), 1f) else null
        val rowN = FloatArray(width * 4)
        val rowG = FloatArray(width * 3)
        var composed = 0L

        var by = top
        while (by < bottom) {
            val be = min(bottom, by + BAND)
            if (fineAdd != null || fineNorm != null) {
                fineAdd?.clear()
                fineNorm?.clear()
                fineAdd?.row0 = by - top
                fineNorm?.row0 = by - top
                val y0 = by.toFloat()
                val y1 = be.toFloat()
                if (fineAdd != null) for (i in groups[0]) if (ParticleRaster.touchesRows(list, i, y0, y1)) ParticleRaster.draw(list, i, fineAdd)
                if (fineNorm != null) for (i in groups[G_NORM0]) if (ParticleRaster.touchesRows(list, i, y0, y1)) ParticleRaster.draw(list, i, fineNorm)
            }
            for (y in by until be) {
                val local = y - by
                val fnRow = fineNorm != null && fineNorm.rowDirty[local]
                val faRow = fineAdd != null && fineAdd.rowDirty[local]
                sSmoke?.setRow(y)
                sBloom?.setRow(y)
                for (k in 1..MAX_LOD) {
                    sAdd[k]?.setRow(y)
                    sNorm[k]?.setRow(y)
                }
                val flameOn = flame != null && flame.row(y)
                // Output span of each layer group on this row.
                var na = Int.MAX_VALUE
                var nb = Int.MIN_VALUE
                if (fnRow) { na = fineNorm!!.colMin[local]; nb = fineNorm.colMax[local] + 1 }
                if (sSmoke != null && sSmoke.active) { na = min(na, sSmoke.xa); nb = max(nb, sSmoke.xb) }
                if (flameOn) { na = min(na, flame!!.xa); nb = max(nb, flame.xb) }
                var ga = Int.MAX_VALUE
                var gb = Int.MIN_VALUE
                if (faRow) { ga = fineAdd!!.colMin[local]; gb = fineAdd.colMax[local] + 1 }
                if (flameOn) { ga = min(ga, flame!!.xa); gb = max(gb, flame.xb) }
                if (sBloom != null && sBloom.active) { ga = min(ga, sBloom.xa); gb = max(gb, sBloom.xb) }
                for (k in 1..MAX_LOD) {
                    val sn = sNorm[k]
                    if (sn != null && sn.active) { na = min(na, sn.xa); nb = max(nb, sn.xb) }
                    val sa = sAdd[k]
                    if (sa != null && sa.active) { ga = min(ga, sa.xa); gb = max(gb, sa.xb) }
                }
                val glowActive = gb > ga
                // The row's own normal content, before the glow's occlusion widens the span.
                val ownNormal = nb > na
                if (!ownNormal && !glowActive) continue
                val over = glowOver && glowActive
                if (glowActive) {
                    if (faRow) {
                        val base = local * width * 3
                        fineAdd!!.data.copyInto(rowG, ga * 3, base + ga * 3, base + gb * 3)
                    } else {
                        rowG.fill(0f, ga * 3, gb * 3)
                    }
                    for (k in 1..MAX_LOD) {
                        val sa = sAdd[k]
                        if (sa != null && sa.active) addBilinear(rowG, sa, max(ga, sa.xa), min(gb, sa.xb))
                    }
                    if (over) {
                        // Glow holds out part of what is behind it: the normal row must also cover where that shows.
                        val bl = if (sBloom != null && sBloom.active) sBloom else null
                        if (finishGlowOver(rowG, ga, gb, if (faRow) fineAdd else null, local, if (flameOn) flame else null, bl)) {
                            na = min(na, occA)
                            nb = max(nb, occB)
                        }
                    } else {
                        if (flameOn) addFlame(rowG, max(ga, flame!!.xa), min(gb, flame.xb))
                        if (sBloom != null && sBloom.active) addBilinear(rowG, sBloom, max(ga, sBloom.xa), min(gb, sBloom.xb))
                        for (k in ga * 3 until gb * 3) rowG[k] = ParticleLuts.shoulder(rowG[k])
                    }
                }
                val normActive = nb > na
                if (normActive && !ownNormal) {
                    // Nothing but the glow's occlusion on this row.
                    putGlowOver(rowN, na, nb)
                } else if (normActive) {
                    if (fnRow) {
                        val base = local * width * 4
                        fineNorm!!.data.copyInto(rowN, na * 4, base + na * 4, base + nb * 4)
                    } else {
                        rowN.fill(0f, na * 4, nb * 4)
                    }
                    if (sSmoke != null && sSmoke.active) {
                        if (smokeFullRes) addSmokeDetailed(rowN, na, nb, sSmoke, y, smokeDetail!!) else addSoftNormal(rowN, na, nb, sSmoke)
                    }
                    if (flameOn) addFlameOcclusion(rowN, max(na, flame!!.xa), min(nb, flame.xb))
                    for (k in 1..MAX_LOD) {
                        val sn = sNorm[k]
                        if (sn != null && sn.active) overNormal(rowN, na, nb, sn)
                    }
                    if (over && occB > occA) applyGlowOver(rowN, occA, occB)
                }
                val x0 = min(if (normActive) na else Int.MAX_VALUE, if (glowActive) ga else Int.MAX_VALUE)
                val x1 = max(if (normActive) nb else Int.MIN_VALUE, if (glowActive) gb else Int.MIN_VALUE)
                // Columns of the union span outside one group's own span must read as empty for it.
                if (normActive) clearOutside(rowN, 4, x0, x1, na, nb)
                if (glowActive) clearOutside(rowG, 3, x0, x1, ga, gb)
                composed += x1 - x0
                sink.row(y, x0, x1, if (normActive) rowN else null, if (glowActive) rowG else null)
            }
            by = be
        }
        var raster = fineAdd?.work ?: 0L
        raster += fineNorm?.work ?: 0L
        raster += flameT?.work ?: 0L
        raster += smokeT?.work ?: 0L
        raster += bloom?.work ?: 0L
        raster += lodWork
        raster += flame?.work ?: 0L
        work = raster + composed + smokeWork
    }

    private fun clearOutside(row: FloatArray, ch: Int, x0: Int, x1: Int, a: Int, b: Int) {
        if (a > x0) row.fill(0f, x0 * ch, a * ch)
        if (b < x1) row.fill(0f, b * ch, x1 * ch)
    }

    /** [resampleInto] for the flame density: bilinear density, then its colour through the flame ramp. */
    private fun resampleFlameInto(src: ParticleTarget, dst: ParticleTarget) {
        val sd = src.data
        val dd = dst.data
        val sw = src.w
        val maxI = max(0, sw - 2)
        val maxJ = max(0, src.rows - 2)
        val k = src.scale / dst.scale
        val ramp = flameRamp
        val level = flameLevel
        var visited = 0L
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
            val off = (dst.ox - src.ox) * src.scale - 0.5f
            val bx0 = max(0, floor((c0 - 1 - off) / k - 0.5f).toInt())
            val bx1 = min(dst.w - 1, ceil((c1 + 1 - off) / k - 0.5f).toInt())
            if (bx1 < bx0) continue
            visited += bx1 - bx0 + 1
            val r0 = j * sw
            val r1 = j1 * sw
            var wrote = false
            for (bx in bx0..bx1) {
                val sx = (bx + 0.5f) * k + off
                var i = floor(sx).toInt()
                if (i < 0) i = 0 else if (i > maxI) i = maxI
                val fx = (sx - i).coerceIn(0f, 1f)
                val v0 = sd[r0 + i] + (sd[r0 + i + 1] - sd[r0 + i]) * fx
                val v1 = sd[r1 + i] + (sd[r1 + i + 1] - sd[r1 + i]) * fx
                val dens = (v0 + (v1 - v0) * fy) * flameInv
                if (dens <= FLAME_EMPTY) continue
                val fi = min(dens * FLAME_INDEX, FLAME_LAST)
                val jj = fi.toInt()
                val f = fi - jj
                val o = jj * 4
                val q = (by * dst.w + bx) * 3
                dd[q] += (ramp[o] + (ramp[o + 4] - ramp[o]) * f) * level
                dd[q + 1] += (ramp[o + 1] + (ramp[o + 5] - ramp[o + 1]) * f) * level
                dd[q + 2] += (ramp[o + 2] + (ramp[o + 6] - ramp[o + 2]) * f) * level
                wrote = true
            }
            if (wrote) dst.markSpan(by, by, bx0, bx1)
        }
        dst.work += visited
    }

    /** Smoke under what is already in [out] (premultiplied, bilinear in premultiplied space: no dark fringes). */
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
            val a = v[i + 3] + (v[i + 7] - v[i + 3]) * fx
            if (a <= 0f) continue
            out[k] += (v[i] + (v[i + 4] - v[i]) * fx) * under
            out[k + 1] += (v[i + 1] + (v[i + 5] - v[i + 1]) * fx) * under
            out[k + 2] += (v[i + 2] + (v[i + 6] - v[i + 2]) * fx) * under
            out[k + 3] += a * under
        }
    }

    /**
     * Smoke under [out] with full-resolution detail: the density is modulated by flow-aligned noise
     * (stretched along the rise, scrolling with it), which breaks the soft puffs into wisps and curls.
     * The modulation is evaluated on every second column and interpolated between.
     */
    private fun addSmokeDetailed(out: FloatArray, xa: Int, xb: Int, soft: Sampler, y: Int, det: ParticleDetailStyle) {
        val v = soft.vrow
        val from = max(xa, soft.xa)
        val to = min(xb, soft.xb)
        if (from >= to) return
        val tex = ParticleDetailNoise.texture
        val mod = smokeMod
        val sh = smokeShift
        val step = 1 shl sh
        val invStep = 1f / step
        val e0 = from shr sh
        val e1 = min(mod.size - 1, ((to - 1) shr sh) + 1)
        val ry = y + 0.5f - det.ay
        val rx0 = left + step * e0 + 0.5f - det.ax
        // Flow frame: a along the rise, c across it (units of L), stepped by [step] columns.
        var aL = (rx0 * det.upX + ry * det.upY) * det.invL
        var cL = (-rx0 * det.upY + ry * det.upX) * det.invL
        val daL = step * det.upX * det.invL
        val dcL = -step * det.upY * det.invL
        val amt = det.carve1
        for (e in e0..e1) {
            val n = noise2(tex, cL * det.fAcross1 + det.seed1, aL * det.fAlong1 - det.scroll1)
            mod[e] = max(0f, 1f + amt * n)
            aL += daL
            cL += dcL
        }
        smokeWork += (e1 - e0 + 1).toLong() * 2 + (to - from)
        val stepMask = step - 1
        for (xi in from until to) {
            val k = xi * 4
            val under = 1f - out[k + 3]
            if (under <= 0f) continue
            val i = soft.col[xi] * 4
            val fx = soft.frac[xi]
            val a = v[i + 3] + (v[i + 7] - v[i + 3]) * fx
            if (a <= SMOKE_INVISIBLE) continue
            val e = xi shr sh
            val r = (xi and stepMask) * invStep
            val m0 = mod[e] + (mod[e + 1] - mod[e]) * r
            val m = if (a * m0 > 1f) 1f / a else m0
            val u = under * m
            out[k] += (v[i] + (v[i + 4] - v[i]) * fx) * u
            out[k + 1] += (v[i + 1] + (v[i + 5] - v[i + 1]) * fx) * u
            out[k + 2] += (v[i + 2] + (v[i + 6] - v[i + 2]) * fx) * u
            out[k + 3] += a * u
        }
    }

    /**
     * Columns between two evaluations of the smoke detail noise (as a shift): a quarter of its finest
     * feature, so the interpolation between them is invisible.
     */
    private val smokeShift = style.smokeDetail?.let { d ->
        val finestPx = 1f / (d.invL * d.fAcross1 * ParticleDetailNoise.FINEST_CELLS)
        var sh = 0
        while (sh < 3 && (2 shl sh) <= finestPx / 4f) sh++
        sh
    } ?: 0
    private val smokeMod = FloatArray(max(0, width) / (1 shl smokeShift) + 2)

    /** The smoke detail of [addSmokeDetailed], applied to the smoke layer's own texels (premultiplied). */
    private fun modulateSmoke(t: ParticleTarget, det: ParticleDetailStyle) {
        val tex = ParticleDetailNoise.texture
        val d = t.data
        val inv = 1f / t.scale
        val amt = det.carve1
        for (j in 0 until t.rows) {
            if (!t.rowDirty[j]) continue
            val ry = t.oy + (j + 0.5f) * inv - det.ay
            for (i in t.colMin[j]..t.colMax[j]) {
                val k = (j * t.w + i) * 4
                val a = d[k + 3]
                if (a <= SMOKE_INVISIBLE) continue
                val rx = t.ox + (i + 0.5f) * inv - det.ax
                val aL = (rx * det.upX + ry * det.upY) * det.invL
                val cL = (-rx * det.upY + ry * det.upX) * det.invL
                val n = noise2(tex, cL * det.fAcross1 + det.seed1, aL * det.fAlong1 - det.scroll1)
                var m = max(0f, 1f + amt * n)
                if (a * m > 1f) m = 1f / a
                d[k] *= m; d[k + 1] *= m; d[k + 2] *= m; d[k + 3] = a * m
            }
            smokeWork += (t.colMax[j] - t.colMin[j] + 1).toLong() * 2
        }
    }
    private var smokeWork = 0L

    /** Two-channel blend (0.62 / 0.38) of the detail noise at (u, v) tiles, bilinear. */
    private fun noise2(tx: FloatArray, u: Float, v: Float): Float {
        val x = u * NOISE_SIZE - 0.5f
        val yy = v * NOISE_SIZE - 0.5f
        val fx0 = floor(x)
        val fy0 = floor(yy)
        val fx = x - fx0
        val fy = yy - fy0
        val ix = fx0.toInt() and NOISE_MASK
        val iy = fy0.toInt() and NOISE_MASK
        val ix1 = (ix + 1) and NOISE_MASK
        val iy1 = (iy + 1) and NOISE_MASK
        val a = (iy * NOISE_SIZE + ix) * 4
        val b = (iy * NOISE_SIZE + ix1) * 4
        val c = (iy1 * NOISE_SIZE + ix) * 4
        val d = (iy1 * NOISE_SIZE + ix1) * 4
        val va = 0.62f * tx[a] + 0.38f * tx[a + 1]
        val vb = 0.62f * tx[b] + 0.38f * tx[b + 1]
        val vc = 0.62f * tx[c] + 0.38f * tx[c + 1]
        val vd = 0.62f * tx[d] + 0.38f * tx[d + 1]
        val top = va + (vb - va) * fx
        val bot = vc + (vd - vc) * fx
        return top + (bot - top) * fy
    }

    /** A coarser normal-blended level over what is already in [out] (premultiplied). */
    private fun overNormal(out: FloatArray, xa: Int, xb: Int, s: Sampler) {
        val v = s.vrow
        val from = max(xa, s.xa)
        val to = min(xb, s.xb)
        for (xi in from until to) {
            val i = s.col[xi] * 4
            val fx = s.frac[xi]
            val a = v[i + 3] + (v[i + 7] - v[i + 3]) * fx
            if (a <= 0f) continue
            val k = xi * 4
            val inv = 1f - a
            out[k] = v[i] + (v[i + 4] - v[i]) * fx + out[k] * inv
            out[k + 1] = v[i + 1] + (v[i + 5] - v[i + 1]) * fx + out[k + 1] * inv
            out[k + 2] = v[i + 2] + (v[i + 6] - v[i + 2]) * fx + out[k + 2] * inv
            out[k + 3] = a + out[k + 3] * inv
        }
    }

    private fun maxWarpPx(d: ParticleDetailStyle): Float = 1.12f * max(d.warp0, d.warp1) / d.invL

    /**
     * The fire's flame: its density field (low resolution, built from the soft layer) is read through a
     * full-resolution, flow-aligned noise warp and carved by noise before the temperature ramp, so the
     * edges break into licking tongues and the tips into wisps, with details much finer than the layer.
     *
     * The warped density is evaluated on a grid of [pitch] output pixels, about one texel of the density
     * layer (whose resolution follows the flame's size through the work budget), and interpolated
     * bilinearly in between, so a flame scaled up to fill the frame costs about as much as a normal one:
     * its details are just as much bigger. Each row ends up as the flame's colour ([flameCol]) and
     * occlusion ([flameOcc]).
     */
    private inner class FlameField(private val t: ParticleTarget) {
        private val fw = t.w
        private val fh = t.rows
        private val scale = t.scale
        private val dens = FloatArray(fw * fh)
        /** Texels whose neighbourhood (the warp reach) holds any flame. */
        private val possible = BooleanArray(fw * fh)
        private val spanMin = IntArray(fh)
        private val spanMax = IntArray(fh)
        private val det = style.flameDetail
        private val tex = if (det != null) ParticleDetailNoise.texture else FloatArray(0)
        private val twoOctaves = det != null && det.fAcross2 > 0f
        private val lenPx = if (det != null) 1f / det.invL else 0f
        /** Output pixels between two evaluations of the warped density. */
        private val pitch = if (det != null) (1f / scale).roundToInt().coerceIn(1, 8) else 1
        private val gw = (max(1, width) - 1) / pitch + 3
        private val grid = Array(2) { FloatArray(gw) }
        /** Per grid column: colour-temperature gain (hot and cool streaks) and extra rim heat, see [shadePixel]. */
        private val gridM = Array(2) { FloatArray(gw) }
        private val gridH = Array(2) { FloatArray(gw) }
        private val gridRowOf = intArrayOf(Int.MIN_VALUE, Int.MIN_VALUE)
        private val gridA = IntArray(2)
        private val gridB = IntArray(2)
        private val evenCols = gw / 2 + 2
        private val wxRow = FloatArray(if (det != null && pitch == 1) evenCols else 0)
        private val wyRow = FloatArray(if (det != null && pitch == 1) evenCols else 0)
        private val cvRow = FloatArray(if (det != null && pitch == 1) evenCols else 0)
        private val hmRow = FloatArray(if (det != null && pitch == 1) evenCols else 0)
        private val haRow = FloatArray(if (det != null && pitch == 1) evenCols else 0)
        /** Occlusion scale: a faint flame (intensity below 1) occludes less. */
        private val occK = min(1f, flameLevel)
        /** Span of the current row where the flame shows (relative to left, end exclusive). */
        var xa = 0
        var xb = 0
        var work = 0L

        init {
            val d = t.data
            for (j in 0 until fh) {
                if (!t.rowDirty[j]) continue
                val base = j * fw
                for (i in t.colMin[j]..t.colMax[j]) dens[base + i] = d[base + i] * flameInv
            }
            // Mark every texel within the warp reach of a flame texel (integral image of the flame mask).
            val reach = (if (det != null) ceil(maxWarpPx(det) * scale).toInt() + 2 else 1) + ceil(pitch * scale).toInt()
            val sw = fw + 1
            val sum = IntArray(sw * (fh + 1))
            for (j in 0 until fh) {
                var rowSum = 0
                for (i in 0 until fw) {
                    if (dens[j * fw + i] > FLAME_EMPTY) rowSum++
                    sum[(j + 1) * sw + i + 1] = sum[j * sw + i + 1] + rowSum
                }
            }
            for (j in 0 until fh) {
                val j0 = max(0, j - reach)
                val j1 = min(fh, j + reach + 1)
                var a = -1
                var b = -1
                for (i in 0 until fw) {
                    val i0 = max(0, i - reach)
                    val i1 = min(fw, i + reach + 1)
                    val c = sum[j1 * sw + i1] - sum[j0 * sw + i1] - sum[j1 * sw + i0] + sum[j0 * sw + i0]
                    if (c > 0) {
                        possible[j * fw + i] = true
                        if (a < 0) a = i
                        b = i
                    }
                }
                spanMin[j] = if (a < 0) Int.MAX_VALUE else a
                spanMax[j] = b
            }
            work += fw.toLong() * fh * 3
        }

        /** Fills [flameCol] and [flameOcc] over this row's flame span; false when the row shows no flame. */
        fun row(y: Int): Boolean {
            val ly = y - top
            val gy = ly / pitch
            val r = ly - gy * pitch
            val sa = gridRow(gy)
            val sb = if (r == 0) sa else gridRow(gy + 1)
            val ga = min(gridA[sa], gridA[sb])
            val gb = max(gridB[sa], gridB[sb])
            if (gb < ga) return false
            val pa = max(0, (ga - 1) * pitch + 1)
            val pb = min(width, (gb + 1) * pitch)
            if (pb <= pa) return false
            val ra = grid[sa]
            val rb = grid[sb]
            val fy = r.toFloat() / pitch
            val invP = 1f / pitch
            var fa = Int.MAX_VALUE
            var fb = Int.MIN_VALUE
            if (pitch == 1) {
                val ma = gridM[sa]
                val ha = gridH[sa]
                for (x in pa until pb) {
                    if (shadePixel(ra[x], ma[x], ha[x], x)) {
                        if (x < fa) fa = x
                        fb = x
                    }
                }
                work += pb - pa
                xa = fa
                xb = fb + 1
                return fb >= fa
            }
            val mA = gridM[sa]
            val mB = gridM[sb]
            val hA = gridH[sa]
            val hB = gridH[sb]
            var xi = pa
            while (xi < pb) {
                val g = xi / pitch
                var rr = xi - g * pitch
                val a0 = ra[g] + (rb[g] - ra[g]) * fy
                val a1 = ra[g + 1] + (rb[g + 1] - ra[g + 1]) * fy
                val m0 = mA[g] + (mB[g] - mA[g]) * fy
                val m1 = mA[g + 1] + (mB[g + 1] - mA[g + 1]) * fy
                val h0 = hA[g] + (hB[g] - hA[g]) * fy
                val h1 = hA[g + 1] + (hB[g + 1] - hA[g + 1]) * fy
                while (rr < pitch && xi < pb) {
                    val q = rr * invP
                    if (shadePixel(a0 + (a1 - a0) * q, m0 + (m1 - m0) * q, h0 + (h1 - h0) * q, xi)) {
                        if (xi < fa) fa = xi
                        fb = xi
                    }
                    rr++
                    xi++
                }
            }
            work += pb - pa
            xa = fa
            xb = fb + 1
            return fb >= fa
        }

        /**
         * Colour and occlusion of the flame at output column [xi] from its density [dv]. The edge (what shows)
         * follows the density; the colour temperature is the density times [hm] (flow-aligned noise: hotter
         * and cooler streaks) plus [ha] on the thin edge (the edge low in the flame burns orange-yellow, the
         * tips stay red), rolled off above [CORE_KNEE] so only a small core reaches the hottest colour. Flames
         * are mostly emissive: the thin edge barely occludes what is behind it, the hot core more so.
         */
        private fun shadePixel(dv: Float, hm: Float, ha: Float, xi: Int): Boolean {
            val k = xi * 3
            val col = flameCol
            if (dv <= FLAME_EMPTY) {
                col[k] = 0f; col[k + 1] = 0f; col[k + 2] = 0f
                flameOcc[xi] = 0f
                return false
            }
            val et = min(1f, (dv - FLAME_EMPTY) * EDGE_INV)
            val e = et * et * (3f - 2f * et)
            val rimT = ((dv - RIM_FULL) * RIM_INV).coerceIn(0f, 1f)
            var dc = dv * hm + ha * (1f - rimT * rimT * (3f - 2f * rimT))
            if (dc > CORE_KNEE) dc = CORE_KNEE + (dc - CORE_KNEE) * CORE_SLOPE
            if (dc < EDGE_FULL) dc = EDGE_FULL
            val fi = min(dc * FLAME_INDEX, FLAME_LAST)
            val j = fi.toInt()
            val f = fi - j
            val o = j * 4
            val ramp = flameRamp
            val lv = e * flameLevel
            col[k] = (ramp[o] + (ramp[o + 4] - ramp[o]) * f) * lv
            col[k + 1] = (ramp[o + 1] + (ramp[o + 5] - ramp[o + 1]) * f) * lv
            col[k + 2] = (ramp[o + 2] + (ramp[o + 6] - ramp[o + 2]) * f) * lv
            val temp = min(1f, (dc - FLAME_EMPTY) * HOT_INV)
            // temp^0.75: the body already holds out a fair part of a bright sky behind it, the edge little.
            val tq = sqrt(temp)
            flameOcc[xi] = e * (OCC_EDGE + OCC_HOT * tq * sqrt(tq)) * occK
            return true
        }

        /** Cache slot holding grid row [gy] (warped, carved density at every grid column), computing it if needed. */
        private fun gridRow(gy: Int): Int {
            val slot = gy and 1
            if (gridRowOf[slot] == gy) return slot
            gridRowOf[slot] = gy
            val g = grid[slot]
            g.fill(0f)
            val gm = gridM[slot]
            val gh = gridH[slot]
            gm.fill(1f)
            gh.fill(0f)
            gridA[slot] = Int.MAX_VALUE
            gridB[slot] = Int.MIN_VALUE
            val cy = top + gy * pitch + 0.5f
            val tj = floor((cy - t.oy) * scale).toInt()
            if (tj < 0 || tj >= fh) return slot
            val c0 = spanMin[tj]
            val c1 = spanMax[tj]
            if (c1 < 0) return slot
            // Grid columns whose pixel centre falls in the texel span.
            val pxa = ceil(c0 / scale + t.ox - 0.5f).toInt() - left
            val pxb = ceil((c1 + 1) / scale + t.ox - 0.5f).toInt() - left
            val ga = max(0, ceil(pxa.toFloat() / pitch).toInt())
            val gb = min(gw - 2, floor((pxb - 1).toFloat() / pitch).toInt())
            if (gb < ga) return slot
            val det = det
            if (det != null) noiseRow(det, cy, ga, gb)
            val maxI = fw - 2
            val maxJ = fh - 2
            val pRow = tj * fw
            var first = Int.MAX_VALUE
            var last = Int.MIN_VALUE
            for (gx in ga..gb) {
                val cx = left + gx * pitch + 0.5f
                val ti = floor((cx - t.ox) * scale).toInt()
                if (ti < 0 || ti >= fw || !possible[pRow + ti]) continue
                var sx = cx
                var sy = cy
                var carve = 0f
                var hm = 1f
                var ha = 0f
                if (det != null) {
                    if (pitch == 1) {
                        val e = gx shr 1
                        if (gx and 1 == 0) {
                            sx += wxRow[e]; sy += wyRow[e]; carve = cvRow[e]; hm = hmRow[e]; ha = haRow[e]
                        } else {
                            sx += 0.5f * (wxRow[e] + wxRow[e + 1])
                            sy += 0.5f * (wyRow[e] + wyRow[e + 1])
                            carve = 0.5f * (cvRow[e] + cvRow[e + 1])
                            hm = 0.5f * (hmRow[e] + hmRow[e + 1])
                            ha = 0.5f * (haRow[e] + haRow[e + 1])
                        }
                    } else {
                        detailAt(det, cx, cy)
                        sx += nWx; sy += nWy; carve = nCarve; hm = nHm; ha = nHa
                    }
                }
                val bx = (sx - t.ox) * scale - 0.5f
                val byy = (sy - t.oy) * scale - 0.5f
                var i = floor(bx).toInt()
                var j = floor(byy).toInt()
                if (i < 0) i = 0 else if (i > maxI) i = maxI
                if (j < 0) j = 0 else if (j > maxJ) j = maxJ
                val fx = (bx - i).coerceIn(0f, 1f)
                val fy = (byy - j).coerceIn(0f, 1f)
                val k = j * fw + i
                val dt = dens[k] + (dens[k + 1] - dens[k]) * fx
                val db = dens[k + fw] + (dens[k + fw + 1] - dens[k + fw]) * fx
                val dv = dt + (db - dt) * fy - carve
                g[gx] = dv
                gm[gx] = hm
                gh[gx] = ha
                if (gx < first) first = gx
                last = gx
            }
            gridA[slot] = first
            gridB[slot] = last
            work += (gb - ga + 1).toLong() * (if (pitch == 1) 1 else if (twoOctaves) 8 else 4)
            return slot
        }

        /** Pitch 1: warp offset and carving at the even grid columns covering [ga, gb], for interpolation. */
        private fun noiseRow(det: ParticleDetailStyle, cy: Float, ga: Int, gb: Int) {
            if (pitch != 1) return
            val e0 = ga shr 1
            val e1 = min(evenCols - 1, (gb shr 1) + 1)
            for (e in e0..e1) {
                detailAt(det, left + 2 * e + 0.5f, cy)
                wxRow[e] = nWx
                wyRow[e] = nWy
                cvRow[e] = nCarve
                hmRow[e] = nHm
                haRow[e] = nHa
            }
            work += (e1 - e0 + 1).toLong() * (if (twoOctaves) 8 else 4)
        }

        private var nWx = 0f
        private var nWy = 0f
        private var nCarve = 0f
        private var nHm = 1f
        private var nHa = 0f

        /** Warp offset ([nWx], [nWy]) and carving ([nCarve]) of the flame detail at canvas point (cx, cy). */
        private fun detailAt(det: ParticleDetailStyle, cx: Float, cy: Float) {
            val tx = tex
            val rx = cx - det.ax
            val ry = cy - det.ay
            val aL = (rx * det.upX + ry * det.upY) * det.invL
            val cL = (-rx * det.upY + ry * det.upX) * det.invL
            sample3(tx, cL * det.fAcross1 + det.seed1, aL * det.fAlong1 - det.scroll1)
            var c0 = s0
            var c1 = s1
            var c2 = s2
            val c3 = s3
            if (twoOctaves) {
                sample3(tx, cL * det.fAcross2 + det.seed2, aL * det.fAlong2 - det.scroll2)
                c0 = 0.65f * c0 + 0.35f * s0
                c1 = 0.65f * c1 + 0.35f * s1
                c2 = 0.6f * c2 + 0.4f * s2
            }
            val h = ParticleLuts.smoothstep(-0.04f, det.heightL, aL)
            val warp = (det.warp0 + (det.warp1 - det.warp0) * h) * lenPx
            val wc = warp * c0
            val wa = warp * 0.5f * c1
            nWx = -wc * det.upY + wa * det.upX
            nWy = wc * det.upX + wa * det.upY
            val cn = c2 + 0.2f
            nCarve = if (cn > 0f) (det.carve0 + (det.carve1 - det.carve0) * h) * cn else 0f
            // Colour temperature: streaks of hotter and cooler gas rising with the flow, and a hotter edge
            // low in the flame.
            nHm = 1f + HEAT_NOISE * c3
            nHa = HEAT_RIM * (1f - h) * (1f + 0.6f * c3)
        }

        private var s0 = 0f
        private var s1 = 0f
        private var s2 = 0f
        private var s3 = 0f

        /** Bilinear sample of the four noise channels at (u, v) tiles into [s0], [s1], [s2], [s3]. */
        private fun sample3(tx: FloatArray, u: Float, v: Float) {
            val x = u * NOISE_SIZE - 0.5f
            val yy = v * NOISE_SIZE - 0.5f
            val fx0 = floor(x)
            val fy0 = floor(yy)
            val fx = x - fx0
            val fy = yy - fy0
            val ix = fx0.toInt() and NOISE_MASK
            val iy = fy0.toInt() and NOISE_MASK
            val ix1 = (ix + 1) and NOISE_MASK
            val iy1 = (iy + 1) and NOISE_MASK
            val a = (iy * NOISE_SIZE + ix) * 4
            val b = (iy * NOISE_SIZE + ix1) * 4
            val c = (iy1 * NOISE_SIZE + ix) * 4
            val d = (iy1 * NOISE_SIZE + ix1) * 4
            var top = tx[a] + (tx[b] - tx[a]) * fx
            var bot = tx[c] + (tx[d] - tx[c]) * fx
            s0 = top + (bot - top) * fy
            top = tx[a + 1] + (tx[b + 1] - tx[a + 1]) * fx
            bot = tx[c + 1] + (tx[d + 1] - tx[c + 1]) * fx
            s1 = top + (bot - top) * fy
            top = tx[a + 2] + (tx[b + 2] - tx[a + 2]) * fx
            bot = tx[c + 2] + (tx[d + 2] - tx[c + 2]) * fx
            s2 = top + (bot - top) * fy
            top = tx[a + 3] + (tx[b + 3] - tx[a + 3]) * fx
            bot = tx[c + 3] + (tx[d + 3] - tx[c + 3]) * fx
            s3 = top + (bot - top) * fy
        }
    }

    /** Columns [occA, occB) of the current row where the glow's occlusion shows, from [finishGlowOver]. */
    private var occA = 0
    private var occB = 0

    /**
     * The end of a glow row that also holds out what is behind it, in one pass over [g] (the fine and soft
     * glow), into [g] and [rowO]:
     * - the occlusion of the crisp glow alone (sparks, bolt cores, glints: row [local] of [fine]). These are
     *   small hot bodies: they hold out more of what is behind them, and already at moderate brightness, so
     *   a thin warm streak stays warm on a bright plate instead of blending into it;
     * - at least the occlusion of all that glow, before the flame and the bloom;
     * - the flame's light ([flame], its own occlusion is in the normal layer) and the bloom's ([bloom]),
     *   which also holds out a little;
     * - the shoulder, then the limit: light never darkens what is behind it, so the occlusion is kept at
     *   most the luma of the (shouldered) glow itself. Over any plate the pixel's luma can then only rise
     *   (out = plate * (1 - occ) + glow) while its hue still moves towards the glow's colour; without this,
     *   the soft edge of a warm glow on a bright sky would read as a dark fringe.
     * Sets [occA], [occB] to where the occlusion is large enough to show; returns whether it shows anywhere.
     */
    private fun finishGlowOver(
        g: FloatArray, from: Int, to: Int, fine: ParticleTarget?, local: Int, flame: FlameField?, bloom: Sampler?
    ): Boolean {
        val occ = rowO
        val fd = fine?.data ?: g
        val fBase = if (fine != null) local * width * 3 else 0
        val f0 = if (fine != null) max(from, fine.colMin[local]) else to
        val f1 = if (fine != null) min(to, fine.colMax[local] + 1) else to
        val fc = flameCol
        val fa = if (flame != null) max(from, flame.xa) else to
        val fb = if (flame != null) min(to, flame.xb) else to
        val ba = if (bloom != null) max(from, bloom.xa) else to
        val bb = if (bloom != null) min(to, bloom.xb) else to
        val v = bloom?.vrow ?: g
        val col = bloom?.col
        val frac = bloom?.frac
        var a = Int.MAX_VALUE
        var b = Int.MIN_VALUE
        for (xi in from until to) {
            val k = xi * 3
            var r = g[k]
            var gg = g[k + 1]
            var bl = g[k + 2]
            var o = 0f
            if (xi >= f0 && xi < f1) {
                val j = fBase + k
                val mf = max(fd[j], max(fd[j + 1], fd[j + 2]))
                if (mf > 0f) o = GLOW_OVER_FINE * ParticleLuts.shoulder(FINE_OVER_GAIN * mf)
            }
            val m = max(r, max(gg, bl))
            if (m > 0f) o = max(o, GLOW_OVER_CORE * ParticleLuts.shoulder(m))
            if (xi >= fa && xi < fb) {
                r += fc[k]
                gg += fc[k + 1]
                bl += fc[k + 2]
            }
            if (xi >= ba && xi < bb) {
                val i = col!![xi] * 3
                val fx = frac!![xi]
                val br = v[i] + (v[i + 3] - v[i]) * fx
                val bg = v[i + 1] + (v[i + 4] - v[i + 1]) * fx
                val bbl = v[i + 2] + (v[i + 5] - v[i + 2]) * fx
                r += br
                gg += bg
                bl += bbl
                val mb = max(br, max(bg, bbl))
                if (mb > 0f) {
                    val ob = GLOW_OVER_BLOOM * ParticleLuts.shoulder(mb)
                    o += ob - o * ob
                }
            }
            r = ParticleLuts.shoulder(r)
            gg = ParticleLuts.shoulder(gg)
            bl = ParticleLuts.shoulder(bl)
            g[k] = r
            g[k + 1] = gg
            g[k + 2] = bl
            val luma = LUMA_R * r + LUMA_G * gg + LUMA_B * bl
            if (o > luma) o = luma
            occ[xi] = o
            if (o >= GLOW_OVER_MIN) {
                if (xi < a) a = xi
                b = xi
            }
        }
        occA = a
        occB = b + 1
        return b >= a
    }

    /** A normal row holding nothing but the glow occlusion of [rowO]: black at that coverage. */
    private fun putGlowOver(out: FloatArray, from: Int, to: Int) {
        val occ = rowO
        for (xi in from until to) {
            val o = occ[xi]
            val k = xi * 4
            out[k] = 0f
            out[k + 1] = 0f
            out[k + 2] = 0f
            out[k + 3] = if (o >= GLOW_OVER_MIN) o else 0f
        }
    }

    /** Puts the glow occlusion of [rowO] (black) over the normal layers already in [out]. */
    private fun applyGlowOver(out: FloatArray, from: Int, to: Int) {
        val occ = rowO
        for (xi in from until to) {
            val o = occ[xi]
            if (o < GLOW_OVER_MIN) continue
            val k = xi * 4
            val keep = 1f - o
            out[k] *= keep
            out[k + 1] *= keep
            out[k + 2] *= keep
            out[k + 3] = o + out[k + 3] * keep
        }
    }

    /** Adds the flame's colour (deep red fading edge, orange body, white-yellow core) of the current row. */
    private fun addFlame(out: FloatArray, from: Int, to: Int) {
        val col = flameCol
        for (k in from * 3 until to * 3) out[k] += col[k]
    }

    /** Puts the flame's occlusion (black, premultiplied) under the normal layers already in [out]. */
    private fun addFlameOcclusion(out: FloatArray, from: Int, to: Int) {
        val occ = flameOcc
        for (xi in from until to) {
            val k = xi * 4 + 3
            out[k] += occ[xi] * (1f - out[k])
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

    internal companion object {
        const val BAND = 32
        /** Coarsest resolution level (1/16 of the canvas). */
        const val MAX_LOD = 4
        /** A primitive goes to the coarsest level where its narrowest feature still spans this many texels. */
        const val LOD_MIN_TEXELS = 2f
        /** Group ids: additive levels are 0..MAX_LOD, normal levels G_NORM0 + 0..MAX_LOD. */
        const val G_NORM0 = MAX_LOD + 1
        const val G_FLAME = 2 * (MAX_LOD + 1)
        const val G_SMOKE = G_FLAME + 1
        const val GROUPS = G_SMOKE + 1
        /** Flame ramp lookup: index per unit density, last usable index, and the density shown as empty. */
        const val FLAME_INDEX = ParticleTuning.FLAME_RAMP_N / ParticleTuning.FLAME_D_MAX
        const val FLAME_LAST = ParticleTuning.FLAME_RAMP_N - 1.0001f
        const val FLAME_EMPTY = ParticleTuning.FLAME_EDGE0
        /** Density where the flame's edge is fully visible, and where its colour is hottest (see ParticleTuning.flameRamp). */
        const val EDGE_FULL = 0.36f
        const val FLAME_HOT = 2.5f
        const val EDGE_INV = 1f / (EDGE_FULL - FLAME_EMPTY)
        const val HOT_INV = 1f / (FLAME_HOT - FLAME_EMPTY)
        /** Colour temperature: noise streaks (fraction of the density) and extra heat of the edge at the base. */
        const val HEAT_NOISE = 0.3f
        const val HEAT_RIM = 0.45f
        /** The rim heat applies below RIM_FULL density and is gone at RIM_FULL + 1 / RIM_INV. */
        const val RIM_FULL = 0.3f
        const val RIM_INV = 1f / 1.1f
        /** Above CORE_KNEE density counts only CORE_SLOPE as much towards the colour: a small core, not a flat disc. */
        const val CORE_KNEE = 1.7f
        const val CORE_SLOPE = 0.55f
        /**
         * Flame occlusion: the thin edge, and extra towards the hottest core. Flames are mostly emissive, but on
         * a bright plate a fully additive flame is washed out to cream and white: the body holds out about half.
         */
        const val OCC_EDGE = 0.12f
        const val OCC_HOT = 0.76f
        /** A quarter of an 8-bit step. */
        const val VISIBLE_GLOW = 0.25f / 255f
        /**
         * Emissive particles are not pure light: their hot cores hold out up to this much of what is behind them
         * (scaled by the core's shouldered brightness), the bloom around them a little. On dark footage this is
         * invisible (the glow dominates); on bright footage it keeps the glow's colour instead of burning to white,
         * never making the plate darker ([finishGlowOver]).
         */
        const val GLOW_OVER_CORE = 0.8f
        const val GLOW_OVER_BLOOM = 0.3f
        /** Crisp glow (the fine layer) holds out up to this much, reached already at moderate brightness. */
        const val GLOW_OVER_FINE = 0.92f
        const val FINE_OVER_GAIN = 1.6f
        /** Rec. 709 luma weights, for [finishGlowOver]. */
        const val LUMA_R = 0.2126f
        const val LUMA_G = 0.7152f
        const val LUMA_B = 0.0722f
        /** Glow occlusion below this is left out (it could not change an 8-bit pixel). */
        const val GLOW_OVER_MIN = 0.5f / 255f
        /** Smoke coverage that can never change an 8-bit pixel (with the detail at most doubling it). */
        const val SMOKE_INVISIBLE = 0.2f / 255f
        const val NOISE_SIZE = ParticleDetailNoise.SIZE
        const val NOISE_MASK = ParticleDetailNoise.SIZE - 1
    }
}
