package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.CropRectConfig
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A depth field ready for relighting, at a "working" resolution that may differ from the image being relit
 * ([Relight3DRenderer.relightPixels] resamples it with centre-aligned bilinear interpolation).
 *
 * - [depth]: crisp, edge-aware depth 0..1 (higher = closer), used for light distances, the foreground mask and the
 *   portrait-blur mask. Row-major, `width * height`.
 * - [normals]: smooth unit surface normals, interleaved `x, y, z` per pixel (`3 * width * height`). `z` points to the
 *   camera; `x` right and `y` down in image space.
 *
 * Instances are immutable by contract (the arrays are shared by caches and parallel render bands).
 */
class RelightDepthField(val width: Int, val height: Int, val depth: FloatArray, val normals: FloatArray) {
    /** Approximate heap footprint, for byte-bounded caches. */
    val byteSize: Long get() = (depth.size.toLong() + normals.size.toLong()) * 4L + 32L
}

/** A raw decoded depth grid (0..1, higher = closer), before orientation, temporal blending and preparation. */
class RelightDepthGrid(val width: Int, val height: Int, val values: FloatArray) {
    init {
        require(width > 0 && height > 0) { "Depth grid must not be empty" }
        require(values.size >= width * height) { "Depth grid has ${values.size} values, needs ${width * height}" }
    }

    val byteSize: Long get() = values.size.toLong() * 4L + 24L
}

/**
 * Pure-Kotlin operations on raw depth grids, shared by the desktop compositor and Android.
 */
object RelightDepthOps {

    /**
     * Applies to a depth grid exactly the crop -> flip -> quarter-turn orientation that
     * [VisualFxProcessor.cropAndFlipPixels] applies to the image, so relief stays registered with the person.
     *
     * [sourceWidth] / [sourceHeight] are the size of the image frame the crop is applied to (the raw frame before
     * orientation). They are used to round the crop to whole IMAGE pixels exactly like the image path does; pass 0 to
     * crop in depth-grid units. Without a crop the result is a pure permutation of the grid (bit-exact twin of the
     * image operation); with a crop the cropped window is resampled bilinearly at the same texel density.
     */
    fun orient(
        grid: RelightDepthGrid,
        crop: CropRectConfig = CropRectConfig(),
        flipH: Boolean = false,
        flipV: Boolean = false,
        rotateQuarterTurns: Int = 0,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0
    ): RelightDepthGrid {
        val safeCrop = crop.sanitized()
        val turns = ((rotateQuarterTurns % 4) + 4) % 4
        val cropped = safeCrop.isCropped()
        if (!cropped && !flipH && !flipV && turns == 0) return grid

        val dW = grid.width
        val dH = grid.height
        val base: RelightDepthGrid = if (cropped) {
            val sw = if (sourceWidth > 0) sourceWidth else dW
            val sh = if (sourceHeight > 0) sourceHeight else dH
            // Same integer rounding as cropAndFlipPixels on the image frame.
            val x0 = (safeCrop.left * sw).roundToInt().coerceIn(0, max(0, sw - 1))
            val y0 = (safeCrop.top * sh).roundToInt().coerceIn(0, max(0, sh - 1))
            val x1 = (safeCrop.right * sw).roundToInt().coerceIn(x0 + 1, sw)
            val y1 = (safeCrop.bottom * sh).roundToInt().coerceIn(y0 + 1, sh)
            val u0 = x0.toDouble() / sw
            val u1 = x1.toDouble() / sw
            val v0 = y0.toDouble() / sh
            val v1 = y1.toDouble() / sh
            cropResample(grid, u0, u1, v0, v1)
        } else {
            grid
        }
        if (!flipH && !flipV && turns == 0) return base
        return flipAndTurn(base, flipH, flipV, turns)
    }

    /**
     * Linear blend `a * (1 - t) + b * t` of two depth grids (temporal interpolation between analysed frames).
     * A grid of a different size is resampled to [a]'s size first.
     */
    fun blend(a: RelightDepthGrid, b: RelightDepthGrid, t: Float): RelightDepthGrid {
        val tt = if (t.isNaN()) 0f else t.coerceIn(0f, 1f)
        if (tt <= 0f || a === b) return a
        val bb = if (b.width == a.width && b.height == a.height) b else resample(b, a.width, a.height)
        if (tt >= 1f) return bb
        val n = a.width * a.height
        val inv = 1f - tt
        val av = a.values
        val bv = bb.values
        val out = FloatArray(n)
        for (i in 0 until n) out[i] = av[i] * inv + bv[i] * tt
        return RelightDepthGrid(a.width, a.height, out)
    }

    /**
     * Area-averaged gray thumbnail (opaque gray ARGB) of [pixels], computed cell by cell without any full-size
     * buffer: the input of [Relight3DRenderer.synthesizeFallbackDepth] while a frame has no AI depth yet.
     */
    fun grayThumbnail(pixels: IntArray, width: Int, height: Int, thumbW: Int, thumbH: Int): IntArray {
        require(thumbW > 0 && thumbH > 0) { "Invalid thumbnail size" }
        val out = IntArray(thumbW * thumbH)
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            out.fill((0xFF shl 24) or 0x808080)
            return out
        }
        for (ty in 0 until thumbH) {
            val y0 = (ty.toLong() * height / thumbH).toInt()
            val y1 = max(y0 + 1, ((ty + 1).toLong() * height / thumbH).toInt()).coerceAtMost(height)
            for (tx in 0 until thumbW) {
                val x0 = (tx.toLong() * width / thumbW).toInt()
                val x1 = max(x0 + 1, ((tx + 1).toLong() * width / thumbW).toInt()).coerceAtMost(width)
                var sum = 0L
                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        val c = pixels[row + x]
                        sum += 299L * ((c ushr 16) and 0xFF) + 587L * ((c ushr 8) and 0xFF) + 114L * (c and 0xFF)
                    }
                }
                val count = (y1 - y0).toLong() * (x1 - x0)
                val v = ((sum + count * 500L) / (count * 1000L)).toInt().coerceIn(0, 255)
                out[ty * thumbW + tx] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return out
    }

    /**
     * Resamples a grid to [dstW] x [dstH]: centre-aligned bilinear when enlarging an axis, area average when
     * shrinking it (no aliasing).
     */
    fun resample(grid: RelightDepthGrid, dstW: Int, dstH: Int): RelightDepthGrid {
        val w = max(1, dstW)
        val h = max(1, dstH)
        if (w == grid.width && h == grid.height) return grid
        return RelightDepthGrid(w, h, resampleFloatGrid(grid.values, grid.width, grid.height, w, h))
    }

    internal fun resampleFloatGrid(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val rowsResampled = if (dw == sw) src else resampleAxisRows(src, sw, sh, dw)
        return if (dh == sh) {
            if (rowsResampled === src) src.copyOf(sw * sh) else rowsResampled
        } else {
            resampleAxisCols(rowsResampled, dw, sh, dh)
        }
    }

    /** Resamples every row from [sw] to [dw] samples. */
    private fun resampleAxisRows(src: FloatArray, sw: Int, sh: Int, dw: Int): FloatArray {
        val out = FloatArray(dw * sh)
        val taps = AxisTaps.build(sw, dw)
        for (y in 0 until sh) {
            val sRow = y * sw
            val dRow = y * dw
            for (x in 0 until dw) {
                var acc = 0f
                val start = taps.start[x]
                val end = taps.start[x + 1]
                for (k in start until end) acc += src[sRow + taps.index[k]] * taps.weight[k]
                out[dRow + x] = acc
            }
        }
        return out
    }

    /** Resamples every column from [sh] to [dh] samples (row-major data of width [w]). */
    private fun resampleAxisCols(src: FloatArray, w: Int, sh: Int, dh: Int): FloatArray {
        val out = FloatArray(w * dh)
        val taps = AxisTaps.build(sh, dh)
        for (y in 0 until dh) {
            val dRow = y * w
            val start = taps.start[y]
            val end = taps.start[y + 1]
            for (k in start until end) {
                val sRow = taps.index[k] * w
                val wt = taps.weight[k]
                for (x in 0 until w) out[dRow + x] += src[sRow + x] * wt
            }
        }
        return out
    }

    /** Bilinear resample of the uv window [u0,u1] x [v0,v1] of [grid] at the grid's own texel density. */
    private fun cropResample(grid: RelightDepthGrid, u0: Double, u1: Double, v0: Double, v1: Double): RelightDepthGrid {
        val dW = grid.width
        val dH = grid.height
        val cw = max(1, ((u1 - u0) * dW).roundToInt())
        val ch = max(1, ((v1 - v0) * dH).roundToInt())
        val src = grid.values
        val out = FloatArray(cw * ch)
        val maxX = dW - 1
        val maxY = dH - 1
        val colX0 = IntArray(cw)
        val colX1 = IntArray(cw)
        val colWx = FloatArray(cw)
        for (cx in 0 until cw) {
            val sx = (u0 + (cx + 0.5) * (u1 - u0) / cw) * dW - 0.5
            val clamped = sx.coerceIn(0.0, maxX.toDouble())
            val ix = floor(clamped).toInt().coerceIn(0, maxX)
            colX0[cx] = ix
            colX1[cx] = if (ix < maxX) ix + 1 else ix
            colWx[cx] = (clamped - ix).toFloat()
        }
        for (cy in 0 until ch) {
            val sy = (v0 + (cy + 0.5) * (v1 - v0) / ch) * dH - 0.5
            val clamped = sy.coerceIn(0.0, maxY.toDouble())
            val iy = floor(clamped).toInt().coerceIn(0, maxY)
            val iy1 = if (iy < maxY) iy + 1 else iy
            val wy = (clamped - iy).toFloat()
            val r0 = iy * dW
            val r1 = iy1 * dW
            val oRow = cy * cw
            for (cx in 0 until cw) {
                val x0 = colX0[cx]
                val x1 = colX1[cx]
                val wx = colWx[cx]
                val top = src[r0 + x0] + (src[r0 + x1] - src[r0 + x0]) * wx
                val bot = src[r1 + x0] + (src[r1 + x1] - src[r1 + x0]) * wx
                out[oRow + cx] = top + (bot - top) * wy
            }
        }
        return RelightDepthGrid(cw, ch, out)
    }

    /** Flip (in the pre-rotation frame) then quarter turns clockwise: identical index math to cropAndFlipPixels. */
    private fun flipAndTurn(grid: RelightDepthGrid, flipH: Boolean, flipV: Boolean, turns: Int): RelightDepthGrid {
        val cw = grid.width
        val ch = grid.height
        val outW = if (turns == 1 || turns == 3) ch else cw
        val outH = if (turns == 1 || turns == 3) cw else ch
        val src = grid.values
        val out = FloatArray(outW * outH)
        for (oy in 0 until outH) {
            val outRow = oy * outW
            for (ox in 0 until outW) {
                val lx: Int
                val ly: Int
                when (turns) {
                    1 -> { lx = oy; ly = ch - 1 - ox }
                    2 -> { lx = cw - 1 - ox; ly = ch - 1 - oy }
                    3 -> { lx = cw - 1 - oy; ly = ox }
                    else -> { lx = ox; ly = oy }
                }
                val fx = if (flipH) cw - 1 - lx else lx
                val fy = if (flipV) ch - 1 - ly else ly
                out[outRow + ox] = src[fy * cw + fx]
            }
        }
        return RelightDepthGrid(outW, outH, out)
    }

    /**
     * Per-output-sample taps of a 1D resampler (centre-aligned): bilinear when enlarging, box/area when shrinking.
     * Taps of output i are `index[start[i] until start[i+1]]` with matching `weight`s summing to 1.
     */
    internal class AxisTaps(val start: IntArray, val index: IntArray, val weight: FloatArray) {
        companion object {
            fun build(srcLen: Int, dstLen: Int): AxisTaps {
                val sN = max(1, srcLen)
                val dN = max(1, dstLen)
                val starts = IntArray(dN + 1)
                val idx = ArrayList<Int>(dN * 2)
                val wts = ArrayList<Float>(dN * 2)
                val scale = sN.toDouble() / dN
                for (i in 0 until dN) {
                    starts[i] = idx.size
                    if (dN >= sN) {
                        // Enlarge (or same size): centre-aligned bilinear.
                        val s = ((i + 0.5) * scale - 0.5).coerceIn(0.0, (sN - 1).toDouble())
                        val i0 = floor(s).toInt().coerceIn(0, sN - 1)
                        val i1 = if (i0 < sN - 1) i0 + 1 else i0
                        val f = (s - i0).toFloat()
                        if (i1 == i0 || f <= 0f) {
                            idx.add(i0); wts.add(1f)
                        } else {
                            idx.add(i0); wts.add(1f - f)
                            idx.add(i1); wts.add(f)
                        }
                    } else {
                        // Shrink: exact area coverage of [i*scale, (i+1)*scale).
                        val a = i * scale
                        val b = (i + 1) * scale
                        var k = floor(a).toInt()
                        val total = b - a
                        while (k < b && k < sN) {
                            val lo = max(a, k.toDouble())
                            val hi = kotlin.math.min(b, (k + 1).toDouble())
                            val cover = hi - lo
                            if (cover > 1e-9) {
                                idx.add(k.coerceIn(0, sN - 1)); wts.add((cover / total).toFloat())
                            }
                            k++
                        }
                    }
                }
                starts[dN] = idx.size
                return AxisTaps(starts, idx.toIntArray(), wts.toFloatArray())
            }
        }
    }
}
