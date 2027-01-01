package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MaskShapeType
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin Multiplatform (`commonMain`, zero `java.*` / `android.*`) Phase 2 pixel & math engine:
 *  - Instant YCbCr + Luma Chroma Key with spill suppression & shadow protection
 *  - Geometric SDF Masks (Split, Circle, Rectangle, Cinematic Bar, Heart, Star) with rotation, feather & invert
 *  - 12 CapCut-style Video Effects (Glitch, VHS, Chromatic, Film Grain, Soft Blur, Radial Focus,
 *    Mosaic Censor, Halation Glow, Camera Shake, Neon Edge, Flash Strobe, Split/Mirror 2x2)
 *  - 8 W3C Porter-Duff Blend Modes (Normal, Screen, Multiply, Overlay, Add, Darken, Lighten, Soft Light)
 */
object VisualFxProcessor {

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun hash01(seed: Int): Float {
        var x = seed xor -0x61c88647
        x = (x xor (x ushr 16)) * 0x45d9f3b
        x = (x xor (x ushr 16)) * 0x45d9f3b
        x = x xor (x ushr 16)
        return ((x ushr 8) and 0xFFFFFF) / 16777215f
    }

    // =========================================================================
    // 1. INSTANT CHROMA KEY (YCbCr + Luma + Spill Suppression)
    // =========================================================================

    fun applyChromaKeyPixels(
        srcArgb: IntArray,
        width: Int,
        height: Int,
        config: ChromaKeyConfig
    ): IntArray {
        val total = width * height
        if (total <= 0 || !config.isActive()) return srcArgb.copyOf()

        val kr = ((config.keyColorArgb ushr 16) and 0xFF) / 255f
        val kg = ((config.keyColorArgb ushr 8) and 0xFF) / 255f
        val kb = (config.keyColorArgb and 0xFF) / 255f

        val keyY = 0.299f * kr + 0.587f * kg + 0.114f * kb
        val keyCb = -0.168736f * kr - 0.331264f * kg + 0.5f * kb
        val keyCr = 0.5f * kr - 0.418688f * kg - 0.081312f * kb
        val keyChromaMag = hypot(keyCb, keyCr)
        val isAchromaticKey = keyChromaMag < 0.075f

        val thresh = (config.intensity.coerceIn(0.01f, 1f) * (if (isAchromaticKey) 0.65f else 0.52f))
        val soft = (config.smoothness.coerceIn(0f, 1f) * 0.42f).coerceAtLeast(0.015f)
        val spill = config.spillSuppression.coerceIn(0f, 1f)
        val shadowProt = config.shadowProtection.coerceIn(0f, 1f)

        // Identify dominant key channel for spill removal
        val dominantGreen = kg >= kr && kg >= kb
        val dominantBlue = !dominantGreen && kb >= kr

        val out = IntArray(total)
        for (i in 0 until total) {
            val px = srcArgb[i]
            val origA = (px ushr 24) and 0xFF
            if (origA == 0) {
                out[i] = 0
                continue
            }
            var r = ((px ushr 16) and 0xFF) / 255f
            var g = ((px ushr 8) and 0xFF) / 255f
            var b = (px and 0xFF) / 255f

            val y = 0.299f * r + 0.587f * g + 0.114f * b
            val cb = -0.168736f * r - 0.331264f * g + 0.5f * b
            val cr = 0.5f * r - 0.418688f * g - 0.081312f * b

            var dist = if (isAchromaticKey) {
                abs(y - keyY) + 0.35f * hypot(cb - keyCb, cr - keyCr)
            } else {
                val dChroma = hypot(cb - keyCb, cr - keyCr)
                val dLuma = abs(y - keyY)
                dChroma + 0.18f * dLuma
            }

            if (!isAchromaticKey && keyY > 0.28f && y < 0.24f && shadowProt > 0.01f) {
                val darkBoost = ((0.24f - y) / 0.24f).coerceIn(0f, 1f) * shadowProt * 0.30f
                dist += darkBoost
            }

            val matte = smoothstep(thresh, thresh + soft, dist)
            val newA = (origA * matte).roundToInt().coerceIn(0, 255)
            if (newA <= 0) {
                out[i] = 0
                continue
            }

            if (!isAchromaticKey && spill > 0.01f) {
                val edgeSpill = (1f - smoothstep(thresh, thresh + soft * 2.2f + 0.10f, dist))
                val sAmt = (spill * (0.35f + 0.65f * edgeSpill)).coerceIn(0f, 1f)
                if (dominantGreen) {
                    val limit = max(r, b)
                    if (g > limit) g -= (g - limit) * sAmt
                } else if (dominantBlue) {
                    val limit = max(r, g)
                    if (b > limit) b -= (b - limit) * sAmt
                } else {
                    val limit = max(g, b)
                    if (r > limit) r -= (r - limit) * sAmt
                }
            }

            val ri = (r * 255f).roundToInt().coerceIn(0, 255)
            val gi = (g * 255f).roundToInt().coerceIn(0, 255)
            val bi = (b * 255f).roundToInt().coerceIn(0, 255)
            out[i] = (newA shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        return out
    }

    // =========================================================================
    // 2. GEOMETRIC SDF MASKS
    // =========================================================================

    fun evaluateMaskCoverage(
        nx: Float,
        ny: Float,
        aspectRatio: Float,
        mask: MaskConfig
    ): Float {
        if (!mask.isActive()) return 1f
        val rad = (-mask.rotationDeg * PI / 180.0)
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val sx = mask.scaleX.coerceIn(0.08f, 2.5f)
        val sy = mask.scaleY.coerceIn(0.08f, 2.5f)
        return evaluateMaskPointFast(
            nx = nx,
            ny = ny,
            aspectRatio = aspectRatio,
            mask = mask,
            cosR = cosR,
            sinR = sinR,
            sx = sx,
            sy = sy
        )
    }

    private fun evaluateMaskPointFast(
        nx: Float,
        ny: Float,
        aspectRatio: Float,
        mask: MaskConfig,
        cosR: Float,
        sinR: Float,
        sx: Float,
        sy: Float
    ): Float {
        val dx = (nx - mask.centerX) * aspectRatio
        val dy = (ny - mask.centerY)
        val rx = dx * cosR - dy * sinR
        val ry = dx * sinR + dy * cosR

        val sdf: Float = when (mask.shape) {
            MaskShapeType.NONE -> -1f
            MaskShapeType.SPLIT -> rx
            MaskShapeType.CIRCLE -> {
                val halfSx = (sx * 0.5f).coerceAtLeast(0.04f)
                val halfSy = (sy * 0.5f).coerceAtLeast(0.04f)
                (hypot(rx / halfSx, ry / halfSy) - 1f) * min(halfSx, halfSy)
            }
            MaskShapeType.RECTANGLE -> {
                val hx = (sx * 0.5f).coerceAtLeast(0.04f)
                val hy = (sy * 0.5f).coerceAtLeast(0.04f)
                val cr = (mask.cornerRadius.coerceIn(0f, 0.5f) * min(sx, sy)).coerceIn(0f, min(hx, hy) * 0.95f)
                val qx = abs(rx) - (hx - cr)
                val qy = abs(ry) - (hy - cr)
                hypot(max(qx, 0f), max(qy, 0f)) + min(max(qx, qy), 0f) - cr
            }
            MaskShapeType.MIRROR -> {
                val halfBar = (sy * 0.35f).coerceAtLeast(0.03f)
                abs(ry) - halfBar
            }
            MaskShapeType.HEART -> {
                val hx = abs(rx) / (sx * 0.88f)
                val hy = (-ry) / (sy * 0.88f) + 0.52f
                val d = if (hx + hy > 1f) {
                    val ax = hx - 0.25f
                    val ay = hy - 0.75f
                    sqrt(ax * ax + ay * ay) - 0.35355338f
                } else {
                    val b1x = hx
                    val b1y = hy - 1f
                    val m = max(hx + hy, 0f) * 0.5f
                    val b2x = hx - m
                    val b2y = hy - m
                    val dMin = min(b1x * b1x + b1y * b1y, b2x * b2x + b2y * b2y)
                    val sgn = if (hx >= hy) 1f else -1f
                    sqrt(dMin) * sgn
                }
                d * min(sx, sy) * 0.65f
            }
            MaskShapeType.STAR -> {
                val px = rx / sx.coerceAtLeast(0.08f)
                val py = ry / sy.coerceAtLeast(0.08f)
                val r = hypot(px, py)
                val angle = atan2(px, -py) // 0 rad = top vertex
                val sector = (2.0 * PI / 5.0).toFloat()
                val halfS = (PI / 5.0).toFloat()
                var a0 = (angle % sector + sector) % sector
                if (a0 > halfS) a0 = sector - a0
                val u = r * cos(a0)
                val v = r * sin(a0)
                val outerR = 0.52f
                val innerR = 0.21f
                val p1x = innerR * cos(halfS)
                val p1y = innerR * sin(halfS)
                val ex = p1x - outerR
                val ey = p1y
                val invLen = 1f / hypot(ex, ey).coerceAtLeast(1e-5f)
                val nxEdge = ey * invLen
                val nyEdge = -ex * invLen
                ((u - outerR) * nxEdge + v * nyEdge) * min(sx, sy)
            }
        }

        val edgeHalf = max(0.002f, mask.feather.coerceIn(0f, 0.45f) * 0.45f)
        val cov = 1f - smoothstep(-edgeHalf, edgeHalf, sdf)
        return if (mask.invert) 1f - cov else cov
    }

    fun applyMaskPixels(
        srcArgb: IntArray,
        width: Int,
        height: Int,
        mask: MaskConfig
    ): IntArray {
        val total = width * height
        if (total <= 0 || !mask.isActive()) return srcArgb.copyOf()

        val aspectRatio = width.toFloat() / height.coerceAtLeast(1).toFloat()
        val rad = (-mask.rotationDeg * PI / 180.0)
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val sx = mask.scaleX.coerceIn(0.08f, 2.5f)
        val sy = mask.scaleY.coerceIn(0.08f, 2.5f)
        val invW = 1f / max(width - 1, 1).toFloat()
        val invH = 1f / max(height - 1, 1).toFloat()

        val out = IntArray(total)
        for (y in 0 until height) {
            val ny = y * invH
            val row = y * width
            for (x in 0 until width) {
                val px = srcArgb[row + x]
                val a = (px ushr 24) and 0xFF
                if (a == 0) {
                    out[row + x] = 0
                    continue
                }
                val nx = x * invW
                val cov = evaluateMaskPointFast(nx, ny, aspectRatio, mask, cosR, sinR, sx, sy)
                val na = (a * cov).roundToInt().coerceIn(0, 255)
                out[row + x] = if (na <= 0) 0 else (na shl 24) or (px and 0x00FFFFFF)
            }
        }
        return out
    }

    // =========================================================================
    // 3. VIDEO EFFECTS (12 CapCut-style effects)
    // =========================================================================

    fun evaluateCameraShake(
        config: VideoEffectConfig,
        localTimeMs: Long
    ): Triple<Float, Float, Float> {
        if (!config.isActive() || config.type != VideoEffectType.CAMERA_SHAKE) {
            return Triple(0f, 0f, 1f)
        }
        val amp = config.intensity.coerceIn(0f, 1f)
        val tSec = (localTimeMs.coerceAtLeast(0L) / 1000.0) * config.speed.coerceIn(0.25f, 3.0f)
        val dx = (sin(tSec * 23.0) * 0.032 + sin(tSec * 37.0 + 1.1) * 0.016) * amp
        val dy = (cos(tSec * 29.0 + 0.7) * 0.028 + cos(tSec * 41.0 + 2.3) * 0.014) * amp
        val scale = 1f + amp * 0.14f
        return Triple(dx.toFloat(), dy.toFloat(), scale)
    }

    fun applyVideoEffectPixels(
        srcArgb: IntArray,
        width: Int,
        height: Int,
        config: VideoEffectConfig,
        localTimeMs: Long
    ): IntArray {
        val total = width * height
        if (total <= 0 || !config.isActive() || width < 2 || height < 2) return srcArgb.copyOf()

        val intensity = config.intensity.coerceIn(0f, 1f)
        val speed = config.speed.coerceIn(0.25f, 3.0f)
        val timeBucket = ((localTimeMs.coerceAtLeast(0L) * speed) / 40f).toInt()
        val tSec = (localTimeMs.coerceAtLeast(0L) / 1000.0) * speed

        return when (config.type) {
            VideoEffectType.NONE -> srcArgb.copyOf()

            VideoEffectType.SOFT_BLUR -> {
                val radius = ((min(width, height) * 0.032f) * intensity).roundToInt().coerceIn(1, 24)
                val blurred = boxBlurArgb(srcArgb, width, height, radius)
                blendWithOriginal(srcArgb, blurred, intensity.coerceIn(0.2f, 1f))
            }

            VideoEffectType.RADIAL_FOCUS -> {
                val radius = ((min(width, height) * 0.034f) * intensity).roundToInt().coerceIn(2, 24)
                val blurred = boxBlurArgb(srcArgb, width, height, radius)
                val out = IntArray(total)
                val halfW = width * 0.5f
                val halfH = height * 0.5f
                val maxR = hypot(halfW, halfH).coerceAtLeast(1f)
                for (y in 0 until height) {
                    val ny = (y - halfH) / maxR
                    val row = y * width
                    for (x in 0 until width) {
                        val idx = row + x
                        val nx = (x - halfW) / maxR
                        val dist = hypot(nx, ny) * 2.1f
                        val blurMix = smoothstep(0.32f, 0.95f, dist) * intensity
                        out[idx] = lerpRgbPreserveAlpha(srcArgb[idx], blurred[idx], blurMix)
                    }
                }
                out
            }

            VideoEffectType.MOSAIC_CENSOR -> {
                val block = ((min(width, height) * 0.065f) * intensity).roundToInt().coerceIn(3, 48)
                val out = IntArray(total)
                var by = 0
                while (by < height) {
                    val bh = min(block, height - by)
                    var bx = 0
                    while (bx < width) {
                        val bw = min(block, width - bx)
                        var sumR = 0L
                        var sumG = 0L
                        var sumB = 0L
                        var cnt = 0L
                        for (yy in by until by + bh) {
                            val row = yy * width
                            for (xx in bx until bx + bw) {
                                val p = srcArgb[row + xx]
                                sumR += (p ushr 16) and 0xFF
                                sumG += (p ushr 8) and 0xFF
                                sumB += p and 0xFF
                                cnt++
                            }
                        }
                        val avgR = (sumR / cnt).toInt()
                        val avgG = (sumG / cnt).toInt()
                        val avgB = (sumB / cnt).toInt()
                        val avgRgb = (avgR shl 16) or (avgG shl 8) or avgB
                        for (yy in by until by + bh) {
                            val row = yy * width
                            for (xx in bx until bx + bw) {
                                val origA = srcArgb[row + xx] and -0x1000000
                                out[row + xx] = origA or avgRgb
                            }
                        }
                        bx += block
                    }
                    by += block
                }
                out
            }

            VideoEffectType.HALATION_GLOW -> {
                val lumaThresh = ((0.65f - 0.28f * intensity) * 255f).roundToInt().coerceIn(40, 230)
                val highlights = IntArray(total)
                for (i in 0 until total) {
                    val p = srcArgb[i]
                    val a = (p ushr 24) and 0xFF
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    val luma = (77 * r + 150 * g + 29 * b) ushr 8
                    if (luma > lumaThresh) {
                        val boost = ((luma - lumaThresh).toFloat() / max(1, 255 - lumaThresh)).coerceIn(0f, 1f)
                        val hr = (r * boost * 1.10f).roundToInt().coerceIn(0, 255)
                        val hg = (g * boost * 0.96f).roundToInt().coerceIn(0, 255)
                        val hb = (b * boost * 0.88f).roundToInt().coerceIn(0, 255)
                        highlights[i] = (a shl 24) or (hr shl 16) or (hg shl 8) or hb
                    } else {
                        highlights[i] = a shl 24
                    }
                }
                val radius = ((min(width, height) * 0.036f) * (0.4f + 0.6f * intensity)).roundToInt().coerceIn(2, 24)
                val glow = boxBlurArgb(highlights, width, height, radius)
                val gain = 0.55f + 1.15f * intensity
                val out = IntArray(total)
                for (i in 0 until total) {
                    val p = srcArgb[i]
                    val gp = glow[i]
                    val a = p and -0x1000000
                    val sr = (p ushr 16) and 0xFF
                    val sg = (p ushr 8) and 0xFF
                    val sb = p and 0xFF
                    val gr = ((gp ushr 16) and 0xFF) * gain
                    val gg = ((gp ushr 8) and 0xFF) * gain
                    val gb = (gp and 0xFF) * gain
                    // Screen-style addition preserving highlights
                    val or = (sr + gr * (1f - sr / 255f)).roundToInt().coerceIn(0, 255)
                    val og = (sg + gg * (1f - sg / 255f)).roundToInt().coerceIn(0, 255)
                    val ob = (sb + gb * (1f - sb / 255f)).roundToInt().coerceIn(0, 255)
                    out[i] = a or (or shl 16) or (og shl 8) or ob
                }
                out
            }

            VideoEffectType.CHROMATIC -> {
                val maxShift = max(2, (width * 0.035f * intensity).roundToInt())
                val out = IntArray(total)
                val halfW = (width * 0.5f).coerceAtLeast(1f)
                val halfH = (height * 0.5f).coerceAtLeast(1f)
                for (y in 0 until height) {
                    val ny = (y - halfH) / halfH
                    val row = y * width
                    for (x in 0 until width) {
                        val p = srcArgb[row + x]
                        val a = p and -0x1000000
                        val nx = (x - halfW) / halfW
                        val radial = hypot(nx, ny).coerceIn(0.2f, 1.4f)
                        val shift = (maxShift * radial * 0.85f).roundToInt().coerceAtLeast(1)
                        val rx = (x - shift).coerceIn(0, width - 1)
                        val bx = (x + shift).coerceIn(0, width - 1)
                        val r = (srcArgb[row + rx] ushr 16) and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = srcArgb[row + bx] and 0xFF
                        out[row + x] = a or (r shl 16) or (g shl 8) or b
                    }
                }
                out
            }

            VideoEffectType.GLITCH_RGB -> {
                val out = IntArray(total)
                val shiftBase = max(3, (width * 0.055f * intensity).roundToInt())
                val bandH = max(4, height / 14)
                for (y in 0 until height) {
                    val band = y / bandH
                    val rand = hash01(band * 73856093 xor timeBucket * 19349663)
                    val activeBand = rand > (0.62f - 0.34f * intensity)
                    val bandDisp = if (activeBand) {
                        ((hash01(band * 83492791 + timeBucket) - 0.5f) * 2f * shiftBase * 1.4f).roundToInt()
                    } else 0
                    val rgbSep = if (activeBand) max(2, (shiftBase * 0.65f).roundToInt()) else max(1, shiftBase / 4)
                    val row = y * width
                    val cyanTint = activeBand && rand > 0.90f
                    for (x in 0 until width) {
                        val baseIdx = row + (x + bandDisp).coerceIn(0, width - 1)
                        val p = srcArgb[baseIdx]
                        val a = srcArgb[row + x] and -0x1000000
                        val rx = (x + bandDisp - rgbSep).coerceIn(0, width - 1)
                        val bx = (x + bandDisp + rgbSep).coerceIn(0, width - 1)
                        var r = (srcArgb[row + rx] ushr 16) and 0xFF
                        var g = (p ushr 8) and 0xFF
                        var b = srcArgb[row + bx] and 0xFF
                        if (cyanTint) {
                            r = (r * 0.65f).roundToInt()
                            g = min(255, g + (48 * intensity).roundToInt())
                            b = min(255, b + (65 * intensity).roundToInt())
                        }
                        out[row + x] = a or (r shl 16) or (g shl 8) or b
                    }
                }
                out
            }

            VideoEffectType.VHS_RETRO -> {
                val out = IntArray(total)
                val chromaOffset = max(2, (width * 0.018f * intensity).roundToInt())
                val rollY = (((tSec * 0.35) % 1.0) * height).toInt()
                val rollH = max(6, height / 12)
                for (y in 0 until height) {
                    val row = y * width
                    val scanDark = if (y % 3 == 0) 1f - 0.22f * intensity else 1f
                    val inTracking = abs(y - rollY) < rollH
                    val trackShift = if (inTracking) {
                        ((hash01(y * 131 + timeBucket) - 0.5f) * 14f * intensity).roundToInt()
                    } else 0
                    for (x in 0 until width) {
                        val p = srcArgb[row + x]
                        val a = p and -0x1000000
                        val sx = (x + trackShift).coerceIn(0, width - 1)
                        val cxLeft = (sx - chromaOffset).coerceIn(0, width - 1)
                        val cxRight = (sx + chromaOffset).coerceIn(0, width - 1)
                        val base = srcArgb[row + sx]
                        val luma = (77 * ((base ushr 16) and 0xFF) + 150 * ((base ushr 8) and 0xFF) + 29 * (base and 0xFF)) ushr 8
                        val r = ((srcArgb[row + cxLeft] ushr 16) and 0xFF)
                        val g = (base ushr 8) and 0xFF
                        val b = srcArgb[row + cxRight] and 0xFF
                        val grain = ((hash01((row + x) xor (timeBucket * 2654435)) - 0.5f) * 28f * intensity)
                        val or = ((r * 0.72f + luma * 0.28f + 10f * intensity) * scanDark + grain).roundToInt().coerceIn(0, 255)
                        val og = ((g * 0.72f + luma * 0.28f + 4f * intensity) * scanDark + grain).roundToInt().coerceIn(0, 255)
                        val ob = ((b * 0.65f + luma * 0.35f) * scanDark + grain).roundToInt().coerceIn(0, 255)
                        out[row + x] = a or (or shl 16) or (og shl 8) or ob
                    }
                }
                out
            }

            VideoEffectType.FILM_GRAIN -> {
                val out = IntArray(total)
                val flicker = 1f + sin(tSec * 14.0).toFloat() * 0.035f * intensity
                val grainAmp = 48f * intensity
                val shadowLift = 14f * intensity
                for (i in 0 until total) {
                    val p = srcArgb[i]
                    val a = p and -0x1000000
                    val g = (hash01(i * 1597334677 xor (timeBucket * 73856093)) - 0.5f) * grainAmp
                    val r = (((p ushr 16) and 0xFF) * flicker + shadowLift + g * 1.04f).roundToInt().coerceIn(0, 255)
                    val gr = (((p ushr 8) and 0xFF) * flicker + shadowLift * 0.7f + g).roundToInt().coerceIn(0, 255)
                    val b = ((p and 0xFF) * flicker + shadowLift * 0.45f + g * 0.92f).roundToInt().coerceIn(0, 255)
                    out[i] = a or (r shl 16) or (gr shl 8) or b
                }
                out
            }

            VideoEffectType.CAMERA_SHAKE -> {
                val (dxNorm, dyNorm, scale) = evaluateCameraShake(config, localTimeMs)
                val out = IntArray(total)
                val cx = width * 0.5f
                val cy = height * 0.5f
                val shiftX = dxNorm * width
                val shiftY = dyNorm * height
                val invScale = 1f / scale.coerceAtLeast(1f)
                for (y in 0 until height) {
                    val sy = ((y - cy) * invScale + cy - shiftY).roundToInt().coerceIn(0, height - 1)
                    val dstRow = y * width
                    val srcRow = sy * width
                    for (x in 0 until width) {
                        val sx = ((x - cx) * invScale + cx - shiftX).roundToInt().coerceIn(0, width - 1)
                        val p = srcArgb[srcRow + sx]
                        val a = srcArgb[dstRow + x] and -0x1000000
                        out[dstRow + x] = a or (p and 0x00FFFFFF)
                    }
                }
                out
            }

            VideoEffectType.NEON_EDGE -> {
                val lum = IntArray(total)
                for (i in 0 until total) {
                    val p = srcArgb[i]
                    lum[i] = (77 * ((p ushr 16) and 0xFF) + 150 * ((p ushr 8) and 0xFF) + 29 * (p and 0xFF)) ushr 8
                }
                val out = IntArray(total)
                val baseKeep = (1f - 0.65f * intensity).coerceIn(0.20f, 0.85f)
                val neonGain = 0.8f + 1.6f * intensity
                for (y in 0 until height) {
                    val ym = max(0, y - 1)
                    val yp = min(height - 1, y + 1)
                    val row = y * width
                    for (x in 0 until width) {
                        val xm = max(0, x - 1)
                        val xp = min(width - 1, x + 1)
                        val l00 = lum[ym * width + xm]
                        val l01 = lum[ym * width + x]
                        val l02 = lum[ym * width + xp]
                        val l10 = lum[row + xm]
                        val l12 = lum[row + xp]
                        val l20 = lum[yp * width + xm]
                        val l21 = lum[yp * width + x]
                        val l22 = lum[yp * width + xp]

                        val gx = -l00 + l02 - 2 * l10 + 2 * l12 - l20 + l22
                        val gy = -l00 - 2 * l01 - l02 + l20 + 2 * l21 + l22
                        val mag = min(255f, (abs(gx) + abs(gy)) * 0.55f * neonGain)
                        val tX = x.toFloat() / max(width - 1, 1)
                        // Cyan-to-Magenta neon gradient across the frame
                        val nr = mag * (0.15f + 0.85f * tX)
                        val ng = mag * (0.95f - 0.55f * tX)
                        val nb = mag * 1.0f

                        val p = srcArgb[row + x]
                        val a = p and -0x1000000
                        val r = (((p ushr 16) and 0xFF) * baseKeep + nr).roundToInt().coerceIn(0, 255)
                        val g = (((p ushr 8) and 0xFF) * baseKeep + ng).roundToInt().coerceIn(0, 255)
                        val b = ((p and 0xFF) * baseKeep + nb).roundToInt().coerceIn(0, 255)
                        out[row + x] = a or (r shl 16) or (g shl 8) or b
                    }
                }
                out
            }

            VideoEffectType.FLASH_STROBE -> {
                val pulse = abs(sin(tSec * PI * 1.6)).pow(3.0).toFloat() * intensity
                val lift = (pulse * 195f).roundToInt()
                val out = IntArray(total)
                for (i in 0 until total) {
                    val p = srcArgb[i]
                    val a = p and -0x1000000
                    val r = (((p ushr 16) and 0xFF) + lift).coerceIn(0, 255)
                    val g = (((p ushr 8) and 0xFF) + lift).coerceIn(0, 255)
                    val b = ((p and 0xFF) + lift).coerceIn(0, 255)
                    out[i] = a or (r shl 16) or (g shl 8) or b
                }
                out
            }

            VideoEffectType.SPLIT_MIRROR -> {
                val out = IntArray(total)
                val grid2x2 = intensity >= 0.5f
                if (!grid2x2) {
                    for (y in 0 until height) {
                        val row = y * width
                        for (x in 0 until width) {
                            val sx = min(x, width - 1 - x)
                            val p = srcArgb[row + sx]
                            val a = srcArgb[row + x] and -0x1000000
                            out[row + x] = a or (p and 0x00FFFFFF)
                        }
                    }
                } else {
                    val halfW = max(1, width / 2)
                    val halfH = max(1, height / 2)
                    for (y in 0 until height) {
                        val qy = (y * 2) % height
                        val sy = if (y < halfH) qy else (height - 1 - qy)
                        val dstRow = y * width
                        val srcRow = sy * width
                        for (x in 0 until width) {
                            val qx = (x * 2) % width
                            val sx = if (x < halfW) qx else (width - 1 - qx)
                            val p = srcArgb[srcRow + sx]
                            val a = srcArgb[dstRow + x] and -0x1000000
                            out[dstRow + x] = a or (p and 0x00FFFFFF)
                        }
                    }
                }
                out
            }

            VideoEffectType.NOIR_BW, VideoEffectType.SEPIA_VINTAGE, VideoEffectType.DUOTONE,
            VideoEffectType.POP_ART, VideoEffectType.NEGATIVE, VideoEffectType.THERMAL_VISION,
            VideoEffectType.NIGHT_VISION, VideoEffectType.FISHEYE, VideoEffectType.SWIRL,
            VideoEffectType.WAVE_RIPPLE, VideoEffectType.KALEIDOSCOPE, VideoEffectType.ZOOM_BLUR,
            VideoEffectType.MOTION_BLUR, VideoEffectType.PENCIL_SKETCH, VideoEffectType.COMIC_HALFTONE,
            VideoEffectType.EMBOSS_RELIEF, VideoEffectType.PIXEL_ART, VideoEffectType.LIGHT_LEAK,
            VideoEffectType.RAIN, VideoEffectType.SNOW, VideoEffectType.BOKEH_LIGHTS,
            VideoEffectType.CRT_SCREEN, VideoEffectType.TILT_SHIFT ->
                VisualFxExtraEffects.apply(config.type, srcArgb, width, height, intensity, speed, localTimeMs)
        }
    }

    private fun boxBlurArgb(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, 32)
        val win = 2 * r + 1
        val horiz = IntArray(w * h)
        val out = IntArray(w * h)

        // Horizontal sliding-window pass
        for (y in 0 until h) {
            val row = y * w
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (dx in -r..r) {
                val p = src[row + dx.coerceIn(0, w - 1)]
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (x in 0 until w) {
                val origA = src[row + x] and -0x1000000
                horiz[row + x] = origA or ((sumR / win) shl 16) or ((sumG / win) shl 8) or (sumB / win)
                val pOut = src[row + (x - r).coerceIn(0, w - 1)]
                val pIn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }

        // Vertical sliding-window pass
        for (x in 0 until w) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (dy in -r..r) {
                val p = horiz[dy.coerceIn(0, h - 1) * w + x]
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (y in 0 until h) {
                val idx = y * w + x
                val origA = src[idx] and -0x1000000
                out[idx] = origA or ((sumR / win) shl 16) or ((sumG / win) shl 8) or (sumB / win)
                val pOut = horiz[(y - r).coerceIn(0, h - 1) * w + x]
                val pIn = horiz[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        return out
    }

    private fun blendWithOriginal(orig: IntArray, fx: IntArray, mix: Float): IntArray {
        val t = mix.coerceIn(0f, 1f)
        if (t >= 0.995f) return fx
        val out = IntArray(orig.size)
        for (i in orig.indices) {
            out[i] = lerpRgbPreserveAlpha(orig[i], fx[i], t)
        }
        return out
    }

    private fun lerpRgbPreserveAlpha(aPx: Int, bPx: Int, t: Float): Int {
        val m = t.coerceIn(0f, 1f)
        val inv = 1f - m
        val a = aPx and -0x1000000
        val r = ((((aPx ushr 16) and 0xFF) * inv) + (((bPx ushr 16) and 0xFF) * m)).roundToInt().coerceIn(0, 255)
        val g = ((((aPx ushr 8) and 0xFF) * inv) + (((bPx ushr 8) and 0xFF) * m)).roundToInt().coerceIn(0, 255)
        val b = (((aPx and 0xFF) * inv) + ((bPx and 0xFF) * m)).roundToInt().coerceIn(0, 255)
        return a or (r shl 16) or (g shl 8) or b
    }

    // =========================================================================
    // 4. W3C BLEND MODES
    // =========================================================================

    fun blendArgbPixel(
        dstArgb: Int,
        srcArgb: Int,
        mode: BlendModeType,
        opacity: Float = 1f
    ): Int {
        val rawSa = (srcArgb ushr 24) and 0xFF
        val sa = (rawSa / 255f) * opacity.coerceIn(0f, 1f)
        if (sa <= 0.002f) return dstArgb

        val da = ((dstArgb ushr 24) and 0xFF) / 255f
        val sr = ((srcArgb ushr 16) and 0xFF) / 255f
        val sg = ((srcArgb ushr 8) and 0xFF) / 255f
        val sb = (srcArgb and 0xFF) / 255f

        if (da <= 0.002f) {
            val outA = (sa * 255f).roundToInt().coerceIn(0, 255)
            return (outA shl 24) or (srcArgb and 0x00FFFFFF)
        }

        val dr = ((dstArgb ushr 16) and 0xFF) / 255f
        val dg = ((dstArgb ushr 8) and 0xFF) / 255f
        val db = (dstArgb and 0xFF) / 255f

        val br = blendChannel(dr, sr, mode)
        val bg = blendChannel(dg, sg, mode)
        val bb = blendChannel(db, sb, mode)

        val outA = (sa + da * (1f - sa)).coerceIn(0f, 1f)
        if (outA <= 0.002f) return 0

        val crR = (1f - da) * sr + da * br
        val crG = (1f - da) * sg + da * bg
        val crB = (1f - da) * sb + da * bb

        val outR = (((sa * crR + da * (1f - sa) * dr) / outA) * 255f).roundToInt().coerceIn(0, 255)
        val outG = (((sa * crG + da * (1f - sa) * dg) / outA) * 255f).roundToInt().coerceIn(0, 255)
        val outB = (((sa * crB + da * (1f - sa) * db) / outA) * 255f).roundToInt().coerceIn(0, 255)
        val outAi = (outA * 255f).roundToInt().coerceIn(0, 255)
        return (outAi shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    fun blendRegionInPlace(
        dstArgb: IntArray,
        srcArgb: IntArray,
        count: Int,
        mode: BlendModeType,
        opacity: Float = 1f
    ) {
        val lim = min(count, min(dstArgb.size, srcArgb.size))
        for (i in 0 until lim) {
            val s = srcArgb[i]
            if (((s ushr 24) and 0xFF) > 0) {
                dstArgb[i] = blendArgbPixel(dstArgb[i], s, mode, opacity)
            }
        }
    }

    private fun blendChannel(cd: Float, cs: Float, mode: BlendModeType): Float = when (mode) {
        BlendModeType.NORMAL -> cs
        BlendModeType.SCREEN -> 1f - (1f - cd) * (1f - cs)
        BlendModeType.MULTIPLY -> cd * cs
        BlendModeType.OVERLAY -> if (cd < 0.5f) 2f * cd * cs else 1f - 2f * (1f - cd) * (1f - cs)
        BlendModeType.ADD -> (cd + cs).coerceIn(0f, 1f)
        BlendModeType.DARKEN -> min(cd, cs)
        BlendModeType.LIGHTEN -> max(cd, cs)
        BlendModeType.SOFT_LIGHT -> {
            if (cs <= 0.5f) {
                cd - (1f - 2f * cs) * cd * (1f - cd)
            } else {
                val d = if (cd <= 0.25f) ((16f * cd - 12f) * cd + 4f) * cd else sqrt(cd)
                cd + (2f * cs - 1f) * (d - cd)
            }
        }
    }.coerceIn(0f, 1f)

    class PixelImageBuffer(
        val pixels: IntArray,
        val width: Int,
        val height: Int
    )

    /**
     * Pure Kotlin crop + horizontal/vertical flip + 90-degree clockwise quarter turns (`0..3`).
     * Order matches intuitive non-destructive compositing: Crop source region -> Flip -> Rotate CW 90°.
     */
    fun cropAndFlipPixels(
        srcArgb: IntArray,
        srcW: Int,
        srcH: Int,
        crop: CropRectConfig = CropRectConfig(),
        flipH: Boolean = false,
        flipV: Boolean = false,
        rotateQuarterTurns: Int = 0
    ): PixelImageBuffer {
        if (srcW <= 0 || srcH <= 0 || srcArgb.size < srcW * srcH) {
            return PixelImageBuffer(srcArgb, max(1, srcW), max(1, srcH))
        }
        val safeCrop = crop.sanitized()
        val turns = ((rotateQuarterTurns % 4) + 4) % 4
        if (!safeCrop.isCropped() && !flipH && !flipV && turns == 0) {
            return PixelImageBuffer(srcArgb, srcW, srcH)
        }
        val x0 = (safeCrop.left * srcW).roundToInt().coerceIn(0, max(0, srcW - 1))
        val y0 = (safeCrop.top * srcH).roundToInt().coerceIn(0, max(0, srcH - 1))
        val x1 = (safeCrop.right * srcW).roundToInt().coerceIn(x0 + 1, srcW)
        val y1 = (safeCrop.bottom * srcH).roundToInt().coerceIn(y0 + 1, srcH)
        val cw = (x1 - x0).coerceAtLeast(1)
        val ch = (y1 - y0).coerceAtLeast(1)

        val outW = if (turns == 1 || turns == 3) ch else cw
        val outH = if (turns == 1 || turns == 3) cw else ch
        val out = IntArray(outW * outH)

        for (oy in 0 until outH) {
            val outRow = oy * outW
            for (ox in 0 until outW) {
                val (lx, ly) = when (turns) {
                    1 -> oy to (ch - 1 - ox) // 90° CW
                    2 -> (cw - 1 - ox) to (ch - 1 - oy) // 180°
                    3 -> (cw - 1 - oy) to ox // 270° CW
                    else -> ox to oy
                }
                val fx = if (flipH) (cw - 1 - lx) else lx
                val fy = if (flipV) (ch - 1 - ly) else ly
                val sx = (x0 + fx).coerceIn(0, srcW - 1)
                val sy = (y0 + fy).coerceIn(0, srcH - 1)
                out[outRow + ox] = srcArgb[sy * srcW + sx]
            }
        }
        return PixelImageBuffer(out, outW, outH)
    }

    /**
     * Renders an ARGB gradient canvas backdrop buffer purely in Kotlin.
     */
    fun renderGradientBackgroundPixels(
        width: Int,
        height: Int,
        startColorArgb: Long,
        endColorArgb: Long,
        angleDeg: Float
    ): IntArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = IntArray(w * h)
        val rad = (angleDeg.toDouble() * PI) / 180.0
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()

        val sa = ((startColorArgb ushr 24) and 0xFFL).toInt()
        val sr = ((startColorArgb ushr 16) and 0xFFL).toInt()
        val sg = ((startColorArgb ushr 8) and 0xFFL).toInt()
        val sb = (startColorArgb and 0xFFL).toInt()
        val ea = ((endColorArgb ushr 24) and 0xFFL).toInt()
        val er = ((endColorArgb ushr 16) and 0xFFL).toInt()
        val eg = ((endColorArgb ushr 8) and 0xFFL).toInt()
        val eb = (endColorArgb and 0xFFL).toInt()

        val invW = if (w > 1) 1f / (w - 1).toFloat() else 0f
        val invH = if (h > 1) 1f / (h - 1).toFloat() else 0f

        for (y in 0 until h) {
            val yCentered = y * invH - 0.5f
            val row = y * w
            for (x in 0 until w) {
                val xCentered = x * invW - 0.5f
                val t = (xCentered * dx + yCentered * dy + 0.5f).coerceIn(0f, 1f)
                val a = (sa + (ea - sa) * t).roundToInt().coerceIn(0, 255)
                val r = (sr + (er - sr) * t).roundToInt().coerceIn(0, 255)
                val g = (sg + (eg - sg) * t).roundToInt().coerceIn(0, 255)
                val b = (sb + (eb - sb) * t).roundToInt().coerceIn(0, 255)
                out[row + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    /**
     * Generates a fast, smooth center-cropped blurred backdrop thumbnail for [CanvasBackgroundMode.BLUR].
     * Downscales source to <=144px long edge matching [targetAspect] (`targetW / targetH`) and applies 2-pass blur.
     */
    fun renderSoftBlurSmall(
        srcArgb: IntArray,
        srcW: Int,
        srcH: Int,
        targetW: Int,
        targetH: Int,
        blurIntensity: Float
    ): PixelImageBuffer {
        if (srcW <= 0 || srcH <= 0 || srcArgb.size < srcW * srcH) {
            return PixelImageBuffer(IntArray(1) { -0x1000000 }, 1, 1)
        }
        val safeTargetAspect = (targetW.toFloat().coerceAtLeast(1f)) / targetH.toFloat().coerceAtLeast(1f)
        val maxEdge = 136
        val smallW: Int
        val smallH: Int
        if (safeTargetAspect >= 1f) {
            smallW = maxEdge
            smallH = max(32, (maxEdge / safeTargetAspect).roundToInt())
        } else {
            smallH = maxEdge
            smallW = max(32, (maxEdge * safeTargetAspect).roundToInt())
        }

        // Center-crop mapping from source onto target aspect so blurred backdrop never has dark borders
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val cropW: Float
        val cropH: Float
        if (srcAspect > safeTargetAspect) {
            cropH = srcH.toFloat()
            cropW = srcH.toFloat() * safeTargetAspect
        } else {
            cropW = srcW.toFloat()
            cropH = srcW.toFloat() / safeTargetAspect
        }
        val cropX0 = (srcW - cropW) * 0.5f
        val cropY0 = (srcH - cropH) * 0.5f

        val sampled = IntArray(smallW * smallH)
        for (y in 0 until smallH) {
            val sy = (cropY0 + ((y + 0.5f) / smallH) * cropH).toInt().coerceIn(0, srcH - 1)
            val srcRow = sy * srcW
            val dstRow = y * smallW
            for (x in 0 until smallW) {
                val sx = (cropX0 + ((x + 0.5f) / smallW) * cropW).toInt().coerceIn(0, srcW - 1)
                sampled[dstRow + x] = -0x1000000 or (srcArgb[srcRow + sx] and 0x00FFFFFF)
            }
        }
        val radius = (3 + blurIntensity.coerceIn(0f, 1f) * 14f).roundToInt().coerceIn(2, 22)
        val pass1 = boxBlurArgb(sampled, smallW, smallH, radius)
        val pass2 = boxBlurArgb(pass1, smallW, smallH, radius)
        return PixelImageBuffer(pass2, smallW, smallH)
    }
}
