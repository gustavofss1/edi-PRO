package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.VideoEnhanceData
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
/**
 * Tile rectangle in source image coordinates for seamless overlapped Super-Resolution stitching.
 */
data class TileSpec(
    val x: Int,
    val y: Int,
    val validW: Int,
    val validH: Int,
    val hasLeftNeighbor: Boolean,
    val hasTopNeighbor: Boolean,
    val hasRightNeighbor: Boolean,
    val hasBottomNeighbor: Boolean
)

/**
 * Pure Kotlin/JVM image math for:
 *  1) CapCut-style Color Studio 4x5 ColorMatrix (Brightness, Contrast, Saturation, Temperature)
 *  2) Pixel-level Color Grading + 3x3 Unsharp Mask Sharpening + Cinematic Vignette
 *  3) Seamless Overlapped Tile Grid & Feathered Blending for Mobile ONNX Super-Resolution
 */
object EnhanceImageMath {

    /**
     * Builds a 20-element 4x5 RGBA ColorMatrix compatible with both Jetpack Compose `ColorMatrix`
     * and Android `android.graphics.ColorMatrix`.
     *
     * Note: Translation column (indices 4, 9, 14) uses 0..255 pixel units per Android/Compose standard.
     */
    fun buildColorMatrix4x5(config: VideoEnhanceData): FloatArray {
        val bright = config.brightness.coerceIn(-1f, 1f) * 90f
        val contrastScale = (1f + config.contrast.coerceIn(-1f, 1f) * 0.75f).coerceIn(0.25f, 1.85f)
        val contrastOffset = 128f * (1f - contrastScale)
        val sat = (1f + config.saturation.coerceIn(-1f, 1f)).coerceIn(0f, 2f)
        val temp = config.temperature.coerceIn(-1f, 1f)

        // Warm/cool white balance channel gains
        val rGain = (1f + temp * 0.16f).coerceIn(0.75f, 1.25f)
        val gGain = (1f + temp * 0.03f).coerceIn(0.90f, 1.10f)
        val bGain = (1f - temp * 0.18f).coerceIn(0.75f, 1.25f)

        // Rec.709 luminance weights for saturation matrix
        val lr = 0.2126f
        val lg = 0.7152f
        val lb = 0.0722f
        val invSat = 1f - sat

        val sr0 = invSat * lr + sat
        val sr1 = invSat * lg
        val sr2 = invSat * lb

        val sg0 = invSat * lr
        val sg1 = invSat * lg + sat
        val sg2 = invSat * lb

        val sb0 = invSat * lr
        val sb1 = invSat * lg
        val sb2 = invSat * lb + sat

        val rc = contrastScale * rGain
        val gc = contrastScale * gGain
        val bc = contrastScale * bGain

        val rOff = (contrastOffset + bright) * rGain
        val gOff = (contrastOffset + bright) * gGain
        val bOff = (contrastOffset + bright) * bGain

        return floatArrayOf(
            sr0 * rc, sr1 * rc, sr2 * rc, 0f, rOff,
            sg0 * gc, sg1 * gc, sg2 * gc, 0f, gOff,
            sb0 * bc, sb1 * bc, sb2 * bc, 0f, bOff,
            0f,       0f,       0f,       1f, 0f
        )
    }

    /**
     * Applies full CapCut-style Color Studio (4x5 color matrix + 3x3 unsharp mask sharpening
     * + radial cinematic vignette) directly on ARGB_8888 pixels, preserving original alpha.
     */
    fun applyColorGradeAndSharpenPixels(
        srcArgb: IntArray,
        width: Int,
        height: Int,
        config: VideoEnhanceData
    ): IntArray {
        val total = width * height
        if (total == 0 || !config.hasColorAdjustments()) return srcArgb.copyOf()

        val m = buildColorMatrix4x5(config)
        val gradedR = FloatArray(total)
        val gradedG = FloatArray(total)
        val gradedB = FloatArray(total)
        val alpha = IntArray(total)

        for (i in 0 until total) {
            val px = srcArgb[i]
            alpha[i] = (px ushr 24) and 0xFF
            val r = ((px ushr 16) and 0xFF).toFloat()
            val g = ((px ushr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()

            gradedR[i] = (m[0] * r + m[1] * g + m[2] * b + m[4]).coerceIn(0f, 255f)
            gradedG[i] = (m[5] * r + m[6] * g + m[7] * b + m[9]).coerceIn(0f, 255f)
            gradedB[i] = (m[10] * r + m[11] * g + m[12] * b + m[14]).coerceIn(0f, 255f)
        }

        val sharpAmt = config.sharpness.coerceIn(0f, 1f) * 1.15f
        val vigAmt = config.vignette.coerceIn(0f, 1f) * 0.72f
        val out = IntArray(total)
        val halfW = (width * 0.5f).coerceAtLeast(1f)
        val halfH = (height * 0.5f).coerceAtLeast(1f)

        for (y in 0 until height) {
            val yUp = max(0, y - 1)
            val yDn = min(height - 1, y + 1)
            val row = y * width
            val rowUp = yUp * width
            val rowDn = yDn * width
            val ny = (y - halfH) / halfH

            for (x in 0 until width) {
                val idx = row + x
                var r = gradedR[idx]
                var g = gradedG[idx]
                var b = gradedB[idx]

                // Fast 4-neighbor unsharp mask detail recovery
                if (sharpAmt > 0.005f) {
                    val xL = max(0, x - 1)
                    val xR = min(width - 1, x + 1)
                    val blurR = (gradedR[rowUp + x] + gradedR[rowDn + x] + gradedR[row + xL] + gradedR[row + xR]) * 0.25f
                    val blurG = (gradedG[rowUp + x] + gradedG[rowDn + x] + gradedG[row + xL] + gradedG[row + xR]) * 0.25f
                    val blurB = (gradedB[rowUp + x] + gradedB[rowDn + x] + gradedB[row + xL] + gradedB[row + xR]) * 0.25f
                    r = (r + (r - blurR) * sharpAmt).coerceIn(0f, 255f)
                    g = (g + (g - blurG) * sharpAmt).coerceIn(0f, 255f)
                    b = (b + (b - blurB) * sharpAmt).coerceIn(0f, 255f)
                }

                // Smooth radial cinematic vignette
                if (vigAmt > 0.005f) {
                    val nx = (x - halfW) / halfW
                    val dist2 = nx * nx + ny * ny // 0 at center, ~2.0 at corners
                    val falloff = ((dist2 - 0.35f) / 1.45f).coerceIn(0f, 1f)
                    val gain = (1f - vigAmt * falloff * falloff).coerceIn(0.15f, 1f)
                    r *= gain
                    g *= gain
                    b *= gain
                }

                out[idx] = (alpha[idx] shl 24) or
                    (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or
                    b.roundToInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /**
     * Generates an overlapping tile grid covering [imgW] x [imgH] with zero gaps.
     */
    fun computeTileGrid(
        imgW: Int,
        imgH: Int,
        tileSize: Int = 128,
        overlap: Int = 16
    ): List<TileSpec> {
        val safeW = imgW.coerceAtLeast(1)
        val safeH = imgH.coerceAtLeast(1)
        val step = (tileSize - overlap).coerceAtLeast(16)

        val xs = computeAxisStarts(safeW, tileSize, step)
        val ys = computeAxisStarts(safeH, tileSize, step)

        val tiles = ArrayList<TileSpec>(xs.size * ys.size)
        for (yi in ys.indices) {
            val y = ys[yi]
            val validH = min(tileSize, safeH - y)
            for (xi in xs.indices) {
                val x = xs[xi]
                val validW = min(tileSize, safeW - x)
                tiles.add(
                    TileSpec(
                        x = x,
                        y = y,
                        validW = validW,
                        validH = validH,
                        hasLeftNeighbor = xi > 0,
                        hasTopNeighbor = yi > 0,
                        hasRightNeighbor = xi < xs.lastIndex,
                        hasBottomNeighbor = yi < ys.lastIndex
                    )
                )
            }
        }
        return tiles
    }

    private fun computeAxisStarts(length: Int, tileSize: Int, step: Int): List<Int> {
        if (length <= tileSize) return listOf(0)
        val starts = mutableListOf<Int>()
        var pos = 0
        while (pos + tileSize < length) {
            starts.add(pos)
            pos += step
        }
        val lastStart = (length - tileSize).coerceAtLeast(0)
        if (starts.isEmpty() || starts.last() != lastStart) {
            starts.add(lastStart)
        }
        return starts
    }

    /**
     * Smooth linear feather weight in `[0.02..1.0]` along overlapping borders so neighboring
     * super-resolved tiles blend invisibly without hard seams.
     */
    fun computeFeatherWeight(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        overlapScaled: Int,
        hasLeft: Boolean,
        hasTop: Boolean,
        hasRight: Boolean,
        hasBottom: Boolean
    ): Float {
        if (overlapScaled <= 1) return 1f
        val feather = overlapScaled.toFloat()
        var wx = 1f
        if (hasLeft && x < overlapScaled) {
            wx = min(wx, (x + 1).toFloat() / feather)
        }
        if (hasRight && x >= w - overlapScaled) {
            wx = min(wx, (w - x).toFloat() / feather)
        }
        var wy = 1f
        if (hasTop && y < overlapScaled) {
            wy = min(wy, (y + 1).toFloat() / feather)
        }
        if (hasBottom && y >= h - overlapScaled) {
            wy = min(wy, (h - y).toFloat() / feather)
        }
        return (wx * wy).coerceIn(0.02f, 1f)
    }

    /**
     * Extracts a `[1, 3, tileSize, tileSize]` NCHW float32 RGB `[0..1]` tensor from [srcArgb]
     * at [tile] with edge clamping if the image is smaller than `tileSize`.
     */
    fun extractTileToNchw(
        srcArgb: IntArray,
        imgW: Int,
        imgH: Int,
        tile: TileSpec,
        tileSize: Int
    ): FloatArray {
        val plane = tileSize * tileSize
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        for (ty in 0 until tileSize) {
            val sy = (tile.y + ty).coerceIn(0, imgH - 1)
            val srcRow = sy * imgW
            val dstRow = ty * tileSize
            for (tx in 0 until tileSize) {
                val sx = (tile.x + tx).coerceIn(0, imgW - 1)
                val px = srcArgb[srcRow + sx]
                val idx = dstRow + tx
                out[idx] = ((px ushr 16) and 0xFF) * inv255
                out[plane + idx] = ((px ushr 8) and 0xFF) * inv255
                out[2 * plane + idx] = (px and 0xFF) * inv255
            }
        }
        return out
    }

    /**
     * Accumulates a super-resolved NCHW float RGB tile `[1, 3, tileSize*scale, tileSize*scale]`
     * into full-resolution feathered blend accumulators.
     */
    fun accumulateUpscaledTile(
        tileNchw: FloatArray,
        tile: TileSpec,
        tileSize: Int,
        scale: Int,
        overlap: Int,
        outW: Int,
        outH: Int,
        accR: FloatArray,
        accG: FloatArray,
        accB: FloatArray,
        accW: FloatArray
    ) {
        val outTileSize = tileSize * scale
        val plane = outTileSize * outTileSize
        val validOutW = min(tile.validW * scale, outW - tile.x * scale)
        val validOutH = min(tile.validH * scale, outH - tile.y * scale)
        val overlapScaled = overlap * scale
        val baseX = tile.x * scale
        val baseY = tile.y * scale

        for (oy in 0 until validOutH) {
            val dstRow = (baseY + oy) * outW
            val srcRow = oy * outTileSize
            for (ox in 0 until validOutW) {
                val w = computeFeatherWeight(
                    x = ox,
                    y = oy,
                    w = validOutW,
                    h = validOutH,
                    overlapScaled = overlapScaled,
                    hasLeft = tile.hasLeftNeighbor,
                    hasTop = tile.hasTopNeighbor,
                    hasRight = tile.hasRightNeighbor,
                    hasBottom = tile.hasBottomNeighbor
                )
                val sIdx = srcRow + ox
                val dIdx = dstRow + baseX + ox
                accR[dIdx] += tileNchw[sIdx].coerceIn(0f, 1f) * w
                accG[dIdx] += tileNchw[plane + sIdx].coerceIn(0f, 1f) * w
                accB[dIdx] += tileNchw[2 * plane + sIdx].coerceIn(0f, 1f) * w
                accW[dIdx] += w
            }
        }
    }

    fun finalizeAccumulatedArgb(
        accR: FloatArray,
        accG: FloatArray,
        accB: FloatArray,
        accW: FloatArray
    ): IntArray {
        val out = IntArray(accW.size)
        for (i in out.indices) {
            val w = accW[i].coerceAtLeast(1e-5f)
            val r = ((accR[i] / w) * 255f).roundToInt().coerceIn(0, 255)
            val g = ((accG[i] / w) * 255f).roundToInt().coerceIn(0, 255)
            val b = ((accB[i] / w) * 255f).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }
}
