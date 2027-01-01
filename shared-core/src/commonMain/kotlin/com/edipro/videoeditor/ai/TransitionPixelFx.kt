package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.TransitionMath
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ARGB `IntArray` kernels for the extended clip transitions, shared by the desktop compositor
 * and the Android exporter. Every kernel is O(width * height) with small constants; blurs run
 * on a box-downsampled copy and are upsampled bilinearly, so their cost barely depends on the
 * radius.
 */
object TransitionPixelFx {

    /** Reusable work buffers, so a renderer does not allocate frame-sized arrays every frame. */
    class Scratch {
        private val slots = arrayOfNulls<IntArray>(6)
        private var floats: FloatArray? = null

        fun ints(slot: Int, size: Int): IntArray {
            val cur = slots[slot]
            if (cur != null && cur.size >= size) return cur
            val next = IntArray(size)
            slots[slot] = next
            return next
        }

        fun floats(size: Int): FloatArray {
            val cur = floats
            if (cur != null && cur.size >= size) return cur
            val next = FloatArray(size)
            floats = next
            return next
        }
    }

    // ------------------------------------------------------------------ blends

    /** Packed lerp of all four channels; `weight` is 0..256 (weight of [cb]). */
    private fun lerpArgb(ca: Int, cb: Int, weight: Int): Int {
        val inv = 256 - weight
        val rb = (((ca and 0xFF00FF) * inv + (cb and 0xFF00FF) * weight) ushr 8) and 0xFF00FF
        val ag = ((((ca ushr 8) and 0xFF00FF) * inv + ((cb ushr 8) and 0xFF00FF) * weight) ushr 8) and 0xFF00FF
        return rb or (ag shl 8)
    }

    fun crossfade(a: IntArray, b: IntArray, out: IntArray, count: Int, t: Float) {
        val wgt = (t.coerceIn(0f, 1f) * 256f).roundToInt()
        when (wgt) {
            0 -> a.copyInto(out, 0, 0, count)
            256 -> b.copyInto(out, 0, 0, count)
            else -> for (i in 0 until count) out[i] = lerpArgb(a[i], b[i], wgt)
        }
    }

    /** Per-pixel blend by an 8-bit coverage mask (0 = [a], 255 = [b]). */
    fun maskBlend(a: IntArray, b: IntArray, mask: ByteArray, out: IntArray, count: Int) {
        for (i in 0 until count) {
            val m = mask[i].toInt() and 0xFF
            out[i] = when (m) {
                0 -> a[i]
                255 -> b[i]
                else -> lerpArgb(a[i], b[i], m + (m ushr 7))
            }
        }
    }

    /**
     * "Dissolver Luma": the incoming clip shows through the dark areas of the outgoing clip
     * first, then the mid tones, then the highlights.
     */
    fun lumaDissolve(a: IntArray, b: IntArray, out: IntArray, count: Int, progress: Float, softness: Float = 0.22f) {
        val soft = softness.coerceIn(0.02f, 1f)
        val edge = progress.coerceIn(0f, 1f) * (1f + soft)
        val lut = IntArray(256)
        for (l in 0 until 256) {
            lut[l] = (((edge - l / 255f) / soft).coerceIn(0f, 1f) * 256f).roundToInt()
        }
        for (i in 0 until count) {
            val ca = a[i]
            val luma = (((ca shr 16) and 0xFF) * 77 + ((ca shr 8) and 0xFF) * 150 + (ca and 0xFF) * 29) ushr 8
            val wgt = lut[luma]
            out[i] = when (wgt) {
                0 -> ca
                256 -> b[i]
                else -> lerpArgb(ca, b[i], wgt)
            }
        }
    }

    /**
     * Soft linear wipe: pixels whose projection on (dirX, dirY) is below `edge - feather/2`
     * show [b], above `edge + feather/2` show [a]. Used by "Cortina Diagonal".
     */
    fun linearWipe(
        a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int,
        dirX: Float, dirY: Float, edge: Float, feather: Float
    ) {
        val f = feather.coerceAtLeast(0.5f)
        val inv = 256f / f
        val start = edge + f * 0.5f
        for (y in 0 until height) {
            val row = y * width
            // weight(x) = (start - x*dirX - y*dirY) * inv, advanced incrementally per pixel
            var wf = (start - y * dirY) * inv
            val step = -dirX * inv
            for (x in 0 until width) {
                val i = row + x
                out[i] = when {
                    wf <= 0f -> a[i]
                    wf >= 256f -> b[i]
                    else -> lerpArgb(a[i], b[i], wf.toInt())
                }
                wf += step
            }
        }
    }

    /**
     * Side-by-side push used by "Chicote": output pixel x shows [a] at `x + offsetPx` while
     * inside the frame and [b] beyond it. Negative offsets push to the right.
     */
    fun composeHorizontalPush(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, offsetPx: Int) {
        val off = offsetPx.coerceIn(-width, width)
        for (y in 0 until height) {
            val row = y * width
            if (off >= 0) {
                val fromA = width - off
                if (fromA > 0) a.copyInto(out, row, row + off, row + width)
                if (off > 0) b.copyInto(out, row + fromA, row, row + off)
            } else {
                val shift = -off
                val fromA = width - shift
                if (shift > 0) b.copyInto(out, row, row + fromA, row + width)
                if (fromA > 0) a.copyInto(out, row + shift, row, row + fromA)
            }
        }
    }

    // ------------------------------------------------------------------ blur

    /** Two 16-bit lanes per Int: red+blue in `c and LANES`, alpha+green in `(c ushr 8) and LANES`. */
    private const val LANES = 0x00FF00FF

    /** Lane sums stay below 65536 up to 257 pixels, hence the cap (2 * 127 + 1 taps + 2 edges). */
    const val MAX_BOX_RADIUS = 127

    private fun packLanes(srb: Int, sag: Int, erb: Int, eag: Int, frac: Float, norm: Float): Int {
        val b = (((srb and 0xFFFF) + frac * (erb and 0xFFFF)) * norm + 0.5f).toInt()
        val r = (((srb ushr 16) + frac * (erb ushr 16)) * norm + 0.5f).toInt()
        val g = (((sag and 0xFFFF) + frac * (eag and 0xFFFF)) * norm + 0.5f).toInt()
        val a = (((sag ushr 16) + frac * (eag ushr 16)) * norm + 0.5f).toInt()
        return (min(a, 255) shl 24) or (min(r, 255) shl 16) or (min(g, 255) shl 8) or min(b, 255)
    }

    /**
     * Box blur along rows with a fractional [radius] (the two edge taps are weighted by the
     * fraction, so the blur grows smoothly). Radius is capped at [MAX_BOX_RADIUS].
     */
    fun boxBlurHorizontal(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Float) {
        if (radius <= 0.001f || width < 2) {
            src.copyInto(dst, 0, 0, width * height)
            return
        }
        val r = floor(radius).toInt().coerceIn(0, MAX_BOX_RADIUS)
        val frac = if (radius >= MAX_BOX_RADIUS) 0f else (radius - r).coerceIn(0f, 1f)
        val norm = 1f / (2 * r + 1 + 2f * frac)
        val last = width - 1
        for (y in 0 until height) {
            val row = y * width
            var srb = 0
            var sag = 0
            for (k in -r..r) {
                val c = src[row + k.coerceIn(0, last)]
                srb += c and LANES
                sag += (c ushr 8) and LANES
            }
            var cPrev = src[row]
            for (x in 0 until width) {
                val nx = x + r + 1
                val cNext = src[row + (if (nx > last) last else nx)]
                val erb = (cPrev and LANES) + (cNext and LANES)
                val eag = ((cPrev ushr 8) and LANES) + ((cNext ushr 8) and LANES)
                dst[row + x] = packLanes(srb, sag, erb, eag, frac, norm)
                val ox = x - r
                val cOut = src[row + (if (ox < 0) 0 else ox)]
                srb += (cNext and LANES) - (cOut and LANES)
                sag += ((cNext ushr 8) and LANES) - ((cOut ushr 8) and LANES)
                cPrev = cOut
            }
        }
    }

    /** Box blur along columns, walking rows in memory order with per-column running sums. */
    fun boxBlurVertical(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Float) {
        if (radius <= 0.001f || height < 2) {
            src.copyInto(dst, 0, 0, width * height)
            return
        }
        val r = floor(radius).toInt().coerceIn(0, MAX_BOX_RADIUS)
        val frac = if (radius >= MAX_BOX_RADIUS) 0f else (radius - r).coerceIn(0f, 1f)
        val norm = 1f / (2 * r + 1 + 2f * frac)
        val last = height - 1
        val srb = IntArray(width)
        val sag = IntArray(width)
        for (k in -r..r) {
            val row = k.coerceIn(0, last) * width
            for (x in 0 until width) {
                val c = src[row + x]
                srb[x] += c and LANES
                sag[x] += (c ushr 8) and LANES
            }
        }
        for (y in 0 until height) {
            val rowOut = y * width
            val rowPrev = (y - r - 1).coerceIn(0, last) * width
            val rowNext = (y + r + 1).coerceIn(0, last) * width
            val rowLeave = (y - r).coerceIn(0, last) * width
            for (x in 0 until width) {
                val cPrev = src[rowPrev + x]
                val cNext = src[rowNext + x]
                val erb = (cPrev and LANES) + (cNext and LANES)
                val eag = ((cPrev ushr 8) and LANES) + ((cNext ushr 8) and LANES)
                dst[rowOut + x] = packLanes(srb[x], sag[x], erb, eag, frac, norm)
                val cOut = src[rowLeave + x]
                srb[x] += (cNext and LANES) - (cOut and LANES)
                sag[x] += ((cNext ushr 8) and LANES) - ((cOut ushr 8) and LANES)
            }
        }
    }

    /** Box average over [fx] x [fy] blocks. Output is `ceil(w/fx) x ceil(h/fy)`. */
    fun downsampleBox(src: IntArray, width: Int, height: Int, fx: Int, fy: Int, out: IntArray) {
        val bx = fx.coerceAtLeast(1)
        val by = fy.coerceAtLeast(1)
        val ow = (width + bx - 1) / bx
        val oh = (height + by - 1) / by
        val xmap = IntArray(width) { it / bx }
        if (bx * by > 256) {
            downsampleBoxWide(src, width, height, bx, by, ow, oh, xmap, out)
            return
        }
        val srb = IntArray(ow)
        val sag = IntArray(ow)
        for (oy in 0 until oh) {
            srb.fill(0)
            sag.fill(0)
            val y0 = oy * by
            val y1 = min(height, y0 + by)
            for (y in y0 until y1) {
                val row = y * width
                for (x in 0 until width) {
                    val c = src[row + x]
                    val o = xmap[x]
                    srb[o] += c and LANES
                    sag[o] += (c ushr 8) and LANES
                }
            }
            val rows = y1 - y0
            val outRow = oy * ow
            for (ox in 0 until ow) {
                val n = rows * (min(width, (ox + 1) * bx) - ox * bx)
                val half = n / 2
                val rb = srb[ox]
                val ag = sag[ox]
                out[outRow + ox] = ((((ag ushr 16) + half) / n) shl 24) or ((((rb ushr 16) + half) / n) shl 16) or
                    ((((ag and 0xFFFF) + half) / n) shl 8) or (((rb and 0xFFFF) + half) / n)
            }
        }
    }

    private fun downsampleBoxWide(src: IntArray, width: Int, height: Int, bx: Int, by: Int, ow: Int, oh: Int, xmap: IntArray, out: IntArray) {
        val sa = IntArray(ow); val sr = IntArray(ow); val sg = IntArray(ow); val sb = IntArray(ow)
        for (oy in 0 until oh) {
            sa.fill(0); sr.fill(0); sg.fill(0); sb.fill(0)
            val y0 = oy * by
            val y1 = min(height, y0 + by)
            for (y in y0 until y1) {
                val row = y * width
                for (x in 0 until width) {
                    val c = src[row + x]
                    val o = xmap[x]
                    sa[o] += c ushr 24; sr[o] += (c shr 16) and 0xFF; sg[o] += (c shr 8) and 0xFF; sb[o] += c and 0xFF
                }
            }
            val rows = y1 - y0
            for (ox in 0 until ow) {
                val n = rows * (min(width, (ox + 1) * bx) - ox * bx)
                val half = n / 2
                out[oy * ow + ox] = (((sa[ox] + half) / n) shl 24) or (((sr[ox] + half) / n) shl 16) or
                    (((sg[ox] + half) / n) shl 8) or ((sb[ox] + half) / n)
            }
        }
    }

    private fun lerpRow(small: IntArray, rowStart: Int, x0s: IntArray, x1s: IntArray, wxs: IntArray, dst: IntArray, width: Int) {
        for (x in 0 until width) dst[x] = lerpArgb(small[rowStart + x0s[x]], small[rowStart + x1s[x]], wxs[x])
    }

    /**
     * Bilinear upsample of a `sw x sh` image to `width x height` (pixel-centre aligned). Each
     * source row is interpolated horizontally once and reused by every output row it feeds.
     */
    fun upsampleBilinear(small: IntArray, sw: Int, sh: Int, out: IntArray, width: Int, height: Int) {
        if (sw == width && sh == height) {
            small.copyInto(out, 0, 0, width * height)
            return
        }
        val x0s = IntArray(width)
        val x1s = IntArray(width)
        val wxs = IntArray(width)
        val scaleX = sw.toFloat() / width
        for (x in 0 until width) {
            val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, (sw - 1).toFloat())
            val ix = fx.toInt()
            x0s[x] = ix
            x1s[x] = min(ix + 1, sw - 1)
            wxs[x] = ((fx - ix) * 256f).toInt()
        }
        var rowA = IntArray(width)
        var rowB = IntArray(width)
        var idxA = -1
        var idxB = -1
        val scaleY = sh.toFloat() / height
        for (y in 0 until height) {
            val fy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val iy = fy.toInt()
            val iy1 = min(iy + 1, sh - 1)
            val wy = ((fy - iy) * 256f).toInt()
            if (idxA != iy) {
                if (idxB == iy) {
                    val t = rowA
                    rowA = rowB
                    rowB = t
                    idxA = iy
                    idxB = -1
                } else {
                    lerpRow(small, iy * sw, x0s, x1s, wxs, rowA, width)
                    idxA = iy
                }
            }
            val row = y * width
            if (wy == 0) {
                rowA.copyInto(out, row, 0, width)
                continue
            }
            if (idxB != iy1) {
                lerpRow(small, iy1 * sw, x0s, x1s, wxs, rowB, width)
                idxB = iy1
            }
            for (x in 0 until width) out[row + x] = lerpArgb(rowA[x], rowB[x], wy)
        }
    }

    /** Linear upsample along rows only, from `sw x height` to `width x height`. */
    fun upsampleHorizontal(small: IntArray, sw: Int, out: IntArray, width: Int, height: Int) {
        if (sw == width) {
            small.copyInto(out, 0, 0, width * height)
            return
        }
        val x0s = IntArray(width)
        val x1s = IntArray(width)
        val wxs = IntArray(width)
        val scaleX = sw.toFloat() / width
        for (x in 0 until width) {
            val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, (sw - 1).toFloat())
            val ix = fx.toInt()
            x0s[x] = ix
            x1s[x] = min(ix + 1, sw - 1)
            wxs[x] = ((fx - ix) * 256f).toInt()
        }
        for (y in 0 until height) {
            val src = y * sw
            val row = y * width
            for (x in 0 until width) out[row + x] = lerpArgb(small[src + x0s[x]], small[src + x1s[x]], wxs[x])
        }
    }

    /**
     * Horizontal motion blur ("Chicote"), computed on a horizontally downsampled copy so the
     * cost stays close to one pass over the frame whatever the radius.
     */
    fun motionBlurHorizontal(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Float, scratch: Scratch) {
        if (radius < 1.5f || width < 4) {
            src.copyInto(dst, 0, 0, width * height)
            return
        }
        val fx = (radius / 5f).toInt().coerceIn(2, 16)
        val sw = (width + fx - 1) / fx
        val small = scratch.ints(SLOT_SMALL_A, sw * height)
        val tmp = scratch.ints(SLOT_SMALL_B, sw * height)
        downsampleBox(src, width, height, fx, 1, small)
        boxBlurHorizontal(small, tmp, sw, height, radius / fx)
        upsampleHorizontal(tmp, sw, dst, width, height)
    }

    /**
     * "Desfoque": crossfade [a] → [b] by [mix] under a blur of [radius] pixels (two box passes,
     * close to a gaussian). At small radii it fades from the sharp image so nothing pops.
     */
    fun blurDissolve(
        a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int,
        radius: Float, mix: Float, scratch: Scratch
    ) {
        val n = width * height
        if (radius < 0.6f) {
            crossfade(a, b, out, n, mix)
            return
        }
        val f = (radius / 3f).toInt().coerceIn(2, 16)
        val sw = (width + f - 1) / f
        val sh = (height + f - 1) / f
        val sn = sw * sh
        val sa = scratch.ints(SLOT_SMALL_A, sn)
        val sb = scratch.ints(SLOT_SMALL_B, sn)
        downsampleBox(a, width, height, f, f, sa)
        downsampleBox(b, width, height, f, f, sb)
        crossfade(sa, sb, sa, sn, mix)
        val rs = (radius / f) * 0.5f
        repeat(2) {
            boxBlurHorizontal(sa, sb, sw, sh, rs)
            boxBlurVertical(sb, sa, sw, sh, rs)
        }
        val sharpBlend = (radius / 3f).coerceIn(0f, 1f)
        if (sharpBlend >= 1f) {
            upsampleBilinear(sa, sw, sh, out, width, height)
        } else {
            val blurred = scratch.ints(SLOT_FULL, n)
            upsampleBilinear(sa, sw, sh, blurred, width, height)
            crossfade(a, b, out, n, mix)
            crossfade(out, blurred, out, n, sharpBlend)
        }
    }

    // ------------------------------------------------------------------ mosaic

    /** "Pixelizar": replaces every [block] x [block] cell by its average colour. */
    fun pixelate(src: IntArray, dst: IntArray, width: Int, height: Int, block: Int) {
        val bs = block.coerceAtLeast(1)
        if (bs == 1) {
            src.copyInto(dst, 0, 0, width * height)
            return
        }
        val cols = (width + bs - 1) / bs
        val sa = IntArray(cols); val sr = IntArray(cols); val sg = IntArray(cols); val sb = IntArray(cols)
        val avg = IntArray(cols)
        val xmap = IntArray(width) { it / bs }
        var y0 = 0
        while (y0 < height) {
            val y1 = min(height, y0 + bs)
            sa.fill(0); sr.fill(0); sg.fill(0); sb.fill(0)
            for (y in y0 until y1) {
                val row = y * width
                for (x in 0 until width) {
                    val c = src[row + x]
                    val o = xmap[x]
                    sa[o] += c ushr 24; sr[o] += (c shr 16) and 0xFF; sg[o] += (c shr 8) and 0xFF; sb[o] += c and 0xFF
                }
            }
            val rows = y1 - y0
            for (o in 0 until cols) {
                val n = rows * (min(width, (o + 1) * bs) - o * bs)
                avg[o] = ((sa[o] / n) shl 24) or ((sr[o] / n) shl 16) or ((sg[o] / n) shl 8) or (sb[o] / n)
            }
            for (y in y0 until y1) {
                val row = y * width
                for (x in 0 until width) dst[row + x] = avg[xmap[x]]
            }
            y0 = y1
        }
    }

    // ------------------------------------------------------------------ light

    /** Light fields are evaluated on a coarse grid about this many cells across. */
    const val LIGHT_GRID_COLUMNS = 32

    fun lightGridRows(width: Int, height: Int): Int =
        (LIGHT_GRID_COLUMNS * height.toFloat() / width.coerceAtLeast(1)).roundToInt().coerceIn(8, 96)

    private fun hash2(ix: Int, iy: Int): Float {
        var h = ix * 374761393 + iy * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    /** Smooth value noise in 0..1. */
    private fun valueNoise(x: Float, y: Float): Float {
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val fx = x - ix
        val fy = y - iy
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)
        val a = hash2(ix, iy)
        val b = hash2(ix + 1, iy)
        val c = hash2(ix, iy + 1)
        val d = hash2(ix + 1, iy + 1)
        return (a + (b - a) * ux) + ((c + (d - c) * ux) - (a + (b - a) * ux)) * uy
    }

    private fun fbm(x: Float, y: Float): Float = 0.65f * valueNoise(x, y) + 0.35f * valueNoise(x * 2.3f + 7.1f, y * 2.3f + 3.7f)

    /**
     * "Queima de Filme" intensity (0..1) on a `gw x gh` grid: an organic burn front enters from
     * the right edge, swallows the frame at the cut and then retreats over the incoming clip.
     */
    fun filmBurnField(gw: Int, gh: Int, aspect: Float, progress: Float, out: FloatArray) {
        val p = progress.coerceIn(0f, 1f)
        // Field spans about -0.21..1.21; the front passes it completely at the cut and at the end.
        val front = if (p <= 0.5f) {
            -0.3f + 1.95f * MotionMath.easeInOutCubic((p / 0.5f).coerceIn(0f, 1f))
        } else {
            1.65f - 2.05f * MotionMath.easeInOutCubic(((p - 0.5f) / 0.5f).coerceIn(0f, 1f))
        }
        // Burnt areas glow hot but stay readable; only the cut itself goes fully white.
        val peak = (0.62f + 0.38f * TransitionMath.cutBell(p)) * (0.9f + 0.1f * sin(p * 53f))
        val sx = if (aspect >= 1f) 1f else aspect
        val sy = if (aspect >= 1f) 1f / aspect else 1f
        val drift = p * 0.8f
        val originU = 1.08f
        val originV = 0.38f
        val farX = originU * sx
        val farY = max(originV, 1f - originV) * sy
        val invFar = 1f / sqrt(farX * farX + farY * farY)
        for (gy in 0 until gh) {
            val v = gy / (gh - 1f).coerceAtLeast(1f)
            for (gx in 0 until gw) {
                val u = gx / (gw - 1f).coerceAtLeast(1f)
                val dx = (originU - u) * sx
                val dy = (originV - v) * sy
                val dist = sqrt(dx * dx + dy * dy) * invFar
                val noise = fbm(u * 3.2f + drift, v * 3.2f / sx * sy - drift * 0.5f) - 0.5f
                val field = dist + 0.42f * noise
                out[gy * gw + gx] = (((front - field) / 0.38f).coerceIn(0f, 1f) * peak).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * "Vazamento de Luz" intensity on a `gw x gh` grid: two soft warm blobs drift across the
     * frame in opposite directions, peaking at the cut.
     */
    fun lightLeakField(gw: Int, gh: Int, aspect: Float, progress: Float, out: FloatArray) {
        val p = progress.coerceIn(0f, 1f)
        val env = sin(PI.toFloat() * p).let { if (it <= 0f) 0f else it * (0.85f + 0.15f * it) }
        val sx = if (aspect >= 1f) 1f else aspect
        val sy = if (aspect >= 1f) 1f / aspect else 1f
        val c1x = -0.35f + 1.7f * p
        val c1y = 0.12f + 0.22f * p
        val c2x = 1.25f - 1.5f * p
        val c2y = 0.92f - 0.2f * p
        val inv1 = 1f / (2f * 0.22f * 0.22f)
        val inv2 = 1f / (2f * 0.18f * 0.18f)
        for (gy in 0 until gh) {
            val v = gy / (gh - 1f).coerceAtLeast(1f)
            for (gx in 0 until gw) {
                val u = gx / (gw - 1f).coerceAtLeast(1f)
                val d1x = (u - c1x) * sx * 0.75f
                val d1y = (v - c1y) * sy
                val d2x = (u - c2x) * sx
                val d2y = (v - c2y) * sy * 0.8f
                val g = exp(-(d1x * d1x + d1y * d1y) * inv1) + 0.7f * exp(-(d2x * d2x + d2y * d2y) * inv2)
                val noise = 0.85f + 0.3f * (fbm(u * 2.5f + p, v * 2.5f) - 0.5f)
                out[gy * gw + gx] = (0.85f * g * noise * env).coerceIn(0f, 1f)
            }
        }
    }

    private fun buildRamp(fn: (Float) -> Triple<Float, Float, Float>): IntArray = IntArray(256) { i ->
        val (r, g, b) = fn(i / 255f)
        ((r.coerceIn(0f, 1f) * 255f).roundToInt() shl 16) or
            ((g.coerceIn(0f, 1f) * 255f).roundToInt() shl 8) or
            (b.coerceIn(0f, 1f) * 255f).roundToInt()
    }

    /** Deep red → orange → yellow-white, as light added on top of the image. */
    val burnRamp: IntArray by lazy {
        buildRamp { t -> Triple(t * 1.6f, t * 1.25f - 0.15f, (t * 1.2f - 0.55f) * 0.8f) }
    }

    /** Amber / rose leak, never fully white. */
    val leakRamp: IntArray by lazy {
        buildRamp { t -> Triple(t * 1.25f, t * t * 0.75f + t * 0.1f, t * t * 0.4f + t * 0.12f) }
    }

    /**
     * Adds the light of [field] (a `gw x gh` grid, bilinearly upsampled) through [ramp]
     * (256 packed RGB colours) on top of [src], saturating per channel.
     */
    fun addLightField(
        src: IntArray, dst: IntArray, width: Int, height: Int,
        field: FloatArray, gw: Int, gh: Int, ramp: IntArray
    ) {
        val x0s = IntArray(width)
        val wxs = FloatArray(width)
        val scaleX = (gw - 1f) / (width - 1f).coerceAtLeast(1f)
        for (x in 0 until width) {
            val fx = x * scaleX
            val ix = min(fx.toInt(), gw - 2).coerceAtLeast(0)
            x0s[x] = ix
            wxs[x] = (fx - ix).coerceIn(0f, 1f)
        }
        val rowField = FloatArray(gw)
        val scaleY = (gh - 1f) / (height - 1f).coerceAtLeast(1f)
        for (y in 0 until height) {
            val fy = y * scaleY
            val iy = min(fy.toInt(), gh - 2).coerceAtLeast(0)
            val ty = (fy - iy).coerceIn(0f, 1f)
            var anyLight = false
            for (g in 0 until gw) {
                val top = field[iy * gw + g]
                val v = top + (field[(iy + 1) * gw + g] - top) * ty
                rowField[g] = v
                if (v > 0.002f) anyLight = true
            }
            val row = y * width
            if (!anyLight) {
                src.copyInto(dst, row, row, row + width)
                continue
            }
            for (x in 0 until width) {
                val ix = x0s[x]
                val l = rowField[ix]
                val v = l + (rowField[ix + 1] - l) * wxs[x]
                val c = src[row + x]
                if (v <= 0.002f) {
                    dst[row + x] = c
                    continue
                }
                val add = ramp[min(255, (v * 255f).toInt())]
                val r = min(255, ((c shr 16) and 0xFF) + ((add shr 16) and 0xFF))
                val g = min(255, ((c shr 8) and 0xFF) + ((add shr 8) and 0xFF))
                val b = min(255, (c and 0xFF) + (add and 0xFF))
                dst[row + x] = (c and -0x1000000) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** Mean colour of a sparse 16 x 16 grid of samples, returned opaque. */
    fun averageColor(px: IntArray, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return -0x1000000
        val steps = 16
        var r = 0
        var g = 0
        var b = 0
        for (j in 0 until steps) {
            val y = ((j + 0.5f) * height / steps).toInt().coerceIn(0, height - 1)
            for (i in 0 until steps) {
                val x = ((i + 0.5f) * width / steps).toInt().coerceIn(0, width - 1)
                val c = px[y * width + x]
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
        }
        val n = steps * steps
        return -0x1000000 or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
    }

    private fun scaleRgb(c: Int, k: Float): Int {
        val r = (((c shr 16) and 0xFF) * k).roundToInt().coerceIn(0, 255)
        val g = (((c shr 8) and 0xFF) * k).roundToInt().coerceIn(0, 255)
        val b = ((c and 0xFF) * k).roundToInt().coerceIn(0, 255)
        return -0x1000000 or (r shl 16) or (g shl 8) or b
    }

    /**
     * Backdrop behind the "Giro 3D" card: centre and rim colours of a radial gradient tinted
     * by the two clips' mean colours, so the edge-on moment is not a black frame.
     */
    fun flipBackdropColors(avgA: Int, avgB: Int, progress: Float): IntArray {
        val mixed = lerpArgb(avgA, avgB, (MotionMath.easeInOutCubic(progress) * 256f).roundToInt())
        return intArrayOf(scaleRgb(mixed, 0.5f), scaleRgb(mixed, 0.12f))
    }

    /** Full "Queima de Filme" frame: swap hidden in the burn, light added on top. */
    fun filmBurn(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, progress: Float, scratch: Scratch) {
        val n = width * height
        crossfade(a, b, out, n, TransitionMath.filmBurnMix(progress))
        val gw = LIGHT_GRID_COLUMNS
        val gh = lightGridRows(width, height)
        val field = scratch.floats(gw * gh)
        filmBurnField(gw, gh, width.toFloat() / height.coerceAtLeast(1), progress, field)
        addLightField(out, out, width, height, field, gw, gh, burnRamp)
    }

    /** Full "Vazamento de Luz" frame: eased crossfade under a drifting warm light leak. */
    fun lightLeak(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, progress: Float, scratch: Scratch) {
        val n = width * height
        crossfade(a, b, out, n, MotionMath.easeInOutCubic(progress))
        val gw = LIGHT_GRID_COLUMNS
        val gh = lightGridRows(width, height)
        val field = scratch.floats(gw * gh)
        lightLeakField(gw, gh, width.toFloat() / height.coerceAtLeast(1), progress, field)
        addLightField(out, out, width, height, field, gw, gh, leakRamp)
    }

    /** Full "Pixelizar" frame. */
    fun pixelateTransition(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, progress: Float, scratch: Scratch) {
        val n = width * height
        val mix = TransitionMath.pixelateMix(progress)
        val block = TransitionMath.pixelateBlockSize(progress, width, height)
        val source = when {
            mix <= 0f -> a
            mix >= 1f -> b
            else -> scratch.ints(SLOT_FULL, n).also { crossfade(a, b, it, n, mix) }
        }
        pixelate(source, out, width, height, block)
    }

    /** Full "Chicote" frame; [direction] is -1 for content moving left, +1 for right. */
    fun whipPan(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, progress: Float, direction: Int, scratch: Scratch) {
        val n = width * height
        val pos = TransitionMath.whipPosition(progress)
        val offset = (pos * width).roundToInt() * (if (direction < 0) 1 else -1)
        val radius = TransitionMath.whipBlurRadiusPx(progress, width)
        if (radius < 0.5f) {
            composeHorizontalPush(a, b, out, width, height, offset)
            return
        }
        val composed = scratch.ints(SLOT_FULL, n)
        composeHorizontalPush(a, b, composed, width, height, offset)
        motionBlurHorizontal(composed, out, width, height, radius, scratch)
    }

    /** Full "Cortina Diagonal" frame. */
    fun diagonalWipe(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, progress: Float) {
        val diag = hypot(width.toFloat(), height.toFloat()).coerceAtLeast(1f)
        linearWipe(
            a, b, out, width, height,
            dirX = width / diag,
            dirY = height / diag,
            edge = TransitionMath.diagonalEdge(progress, width, height),
            feather = diag * TransitionMath.DIAGONAL_FEATHER
        )
    }

    /** Full "Desfoque" frame. */
    fun blurTransition(a: IntArray, b: IntArray, out: IntArray, width: Int, height: Int, progress: Float, scratch: Scratch) {
        blurDissolve(
            a, b, out, width, height,
            radius = TransitionMath.blurDissolveRadiusPx(progress, width, height),
            mix = MotionMath.easeInOutCubic(progress),
            scratch = scratch
        )
    }

    private const val SLOT_SMALL_A = 0
    private const val SLOT_SMALL_B = 1
    private const val SLOT_FULL = 2
}
