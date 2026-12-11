package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ColorManagementConfig
import com.edipro.videoeditor.model.LogProfile
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A parsed Adobe/Resolve `.cube` LUT (3D or 1D). Table values are stored as normalized RGB floats.
 * 3D tables use the `.cube` ordering: red varies fastest, then green, then blue.
 */
class CubeLut private constructor(
    val title: String,
    val size: Int,
    val is3D: Boolean,
    private val table: FloatArray,
    private val domainMin: FloatArray,
    private val domainMax: FloatArray
) {
    /** Samples the LUT at normalized [r],[g],[b] and writes the result into [out] (size ≥ 3). */
    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val n1 = size - 1
        val fr = (((r - domainMin[0]) / (domainMax[0] - domainMin[0])).coerceIn(0f, 1f)) * n1
        val fg = (((g - domainMin[1]) / (domainMax[1] - domainMin[1])).coerceIn(0f, 1f)) * n1
        val fb = (((b - domainMin[2]) / (domainMax[2] - domainMin[2])).coerceIn(0f, 1f)) * n1
        if (!is3D) {
            out[0] = lerp1D(fr, 0)
            out[1] = lerp1D(fg, 1)
            out[2] = lerp1D(fb, 2)
            return
        }
        val r0 = min(fr.toInt(), n1 - 1).coerceAtLeast(0)
        val g0 = min(fg.toInt(), n1 - 1).coerceAtLeast(0)
        val b0 = min(fb.toInt(), n1 - 1).coerceAtLeast(0)
        val dr = fr - r0
        val dg = fg - g0
        val db = fb - b0
        val n = size
        val nn = n * n
        for (c in 0 until 3) {
            val c000 = table[((r0) + (g0) * n + (b0) * nn) * 3 + c]
            val c100 = table[((r0 + 1) + (g0) * n + (b0) * nn) * 3 + c]
            val c010 = table[((r0) + (g0 + 1) * n + (b0) * nn) * 3 + c]
            val c110 = table[((r0 + 1) + (g0 + 1) * n + (b0) * nn) * 3 + c]
            val c001 = table[((r0) + (g0) * n + (b0 + 1) * nn) * 3 + c]
            val c101 = table[((r0 + 1) + (g0) * n + (b0 + 1) * nn) * 3 + c]
            val c011 = table[((r0) + (g0 + 1) * n + (b0 + 1) * nn) * 3 + c]
            val c111 = table[((r0 + 1) + (g0 + 1) * n + (b0 + 1) * nn) * 3 + c]
            val c00 = c000 + (c100 - c000) * dr
            val c10 = c010 + (c110 - c010) * dr
            val c01 = c001 + (c101 - c001) * dr
            val c11 = c011 + (c111 - c011) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            out[c] = c0 + (c1 - c0) * db
        }
    }

    private fun lerp1D(f: Float, channel: Int): Float {
        val i0 = min(f.toInt(), size - 2).coerceAtLeast(0)
        val t = f - i0
        val a = table[i0 * 3 + channel]
        val b = table[(i0 + 1) * 3 + channel]
        return a + (b - a) * t
    }

    companion object {
        /**
         * Parses `.cube` text. Throws [IllegalArgumentException] with a readable (pt-BR) message
         * when the file is not a valid LUT.
         */
        fun parse(text: String, fallbackTitle: String = "LUT"): CubeLut {
            var title = fallbackTitle
            var size3D = 0
            var size1D = 0
            val dMin = floatArrayOf(0f, 0f, 0f)
            val dMax = floatArrayOf(1f, 1f, 1f)
            val values = ArrayList<Float>(35_937 * 3)

            for (rawLine in text.lineSequence()) {
                val line = rawLine.substringBefore('#').trim()
                if (line.isEmpty()) continue
                val head = line.substringBefore(' ').substringBefore('\t').uppercase()
                when {
                    head == "TITLE" -> title = line.substringAfter(' ').trim().trim('"').ifBlank { fallbackTitle }
                    head == "LUT_3D_SIZE" -> size3D = line.split(WS).getOrNull(1)?.toIntOrNull() ?: 0
                    head == "LUT_1D_SIZE" -> size1D = line.split(WS).getOrNull(1)?.toIntOrNull() ?: 0
                    head == "DOMAIN_MIN" -> parseTriple(line)?.copyInto(dMin)
                    head == "DOMAIN_MAX" -> parseTriple(line)?.copyInto(dMax)
                    head == "LUT_3D_INPUT_RANGE" || head == "LUT_1D_INPUT_RANGE" -> {
                        val p = line.split(WS)
                        val lo = p.getOrNull(1)?.toFloatOrNull()
                        val hi = p.getOrNull(2)?.toFloatOrNull()
                        if (lo != null && hi != null) {
                            dMin.fill(lo); dMax.fill(hi)
                        }
                    }
                    head.first().isLetter() -> Unit // unknown keyword, ignore
                    else -> {
                        val p = line.split(WS)
                        if (p.size < 3) continue
                        val r = p[0].toFloatOrNull()
                        val g = p[1].toFloatOrNull()
                        val b = p[2].toFloatOrNull()
                        if (r == null || g == null || b == null) {
                            throw IllegalArgumentException("Linha inválida na LUT: \"$line\"")
                        }
                        values.add(r); values.add(g); values.add(b)
                    }
                }
            }

            val is3D = size3D > 0
            val size = if (is3D) size3D else size1D
            require(size in 2..256) { "Arquivo .cube sem LUT_3D_SIZE ou LUT_1D_SIZE válido" }
            val expected = if (is3D) size * size * size else size
            require(values.size / 3 >= expected) {
                "LUT incompleta: esperava $expected cores, encontrei ${values.size / 3}"
            }
            for (c in 0 until 3) {
                require(dMax[c] > dMin[c]) { "DOMAIN_MIN/DOMAIN_MAX inválidos" }
            }
            val table = FloatArray(expected * 3) { values[it] }
            return CubeLut(title, size, is3D, table, dMin, dMax)
        }

        /** Identity 3D LUT, useful for tests. */
        fun identity(size: Int = 17): CubeLut {
            val t = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                t[i++] = r / (size - 1f); t[i++] = g / (size - 1f); t[i++] = b / (size - 1f)
            }
            return CubeLut("Identity", size, true, t, floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 1f, 1f))
        }

        private val WS = Regex("\\s+")

        private fun parseTriple(line: String): FloatArray? {
            val p = line.split(WS)
            if (p.size < 4) return null
            val a = p[1].toFloatOrNull() ?: return null
            val b = p[2].toFloatOrNull() ?: return null
            val c = p[3].toFloatOrNull() ?: return null
            return floatArrayOf(a, b, c)
        }
    }
}

/**
 * LOG / HDR → Rec.709 conversion and LUT application on ARGB pixel buffers.
 *
 * Every LOG/HDR profile is decoded to scene-linear light (18% grey ≈ 0.18), converted from its
 * camera gamut to Rec.709 primaries, tone-mapped with a filmic shoulder so highlights roll off
 * instead of clipping, and re-encoded with the sRGB/Rec.709 display curve.
 */
object ColorPipelineMath {

    // ---- Apple Log (Apple Log Profile white paper, 2023) ----
    private const val AL_R0 = -0.05641088
    private const val AL_RT = 0.01
    private const val AL_C = 47.28711236
    private const val AL_BETA = 0.00964052
    private const val AL_GAMMA = 0.08550479
    private const val AL_DELTA = 0.69336945
    private val AL_PT = AL_C * (AL_RT - AL_R0) * (AL_RT - AL_R0)

    fun appleLogToLinear(p: Double): Double = when {
        p >= AL_PT -> 2.0.pow((p - AL_DELTA) / AL_GAMMA) - AL_BETA
        p >= 0.0 -> sqrt(p / AL_C) + AL_R0
        else -> AL_R0
    }

    fun linearToAppleLog(r: Double): Double = when {
        r >= AL_RT -> AL_GAMMA * kotlin.math.ln(r + AL_BETA) / kotlin.math.ln(2.0) + AL_DELTA
        r >= AL_R0 -> AL_C * (r - AL_R0) * (r - AL_R0)
        else -> 0.0
    }

    // ---- Sony S-Log3 ----
    fun sLog3ToLinear(x: Double): Double {
        val cv = x * 1023.0
        return if (cv >= 171.2102946929) {
            10.0.pow((cv - 420.0) / 261.5) * (0.18 + 0.01) - 0.01
        } else {
            (cv - 95.0) * 0.01125000 / (171.2102946929 - 95.0)
        }
    }

    // ---- ARIB STD-B67 (HLG) inverse OETF, rescaled so an HLG mid-grey (~38%) lands at 0.18 ----
    private const val HLG_A = 0.17883277
    private const val HLG_B = 0.28466892
    private const val HLG_C = 0.55991073
    private const val HLG_GREY_SCALE = 3.74

    fun hlgToLinear(e: Double): Double {
        val v = e.coerceIn(0.0, 1.0)
        val scene = if (v <= 0.5) v * v / 3.0 else (exp((v - HLG_C) / HLG_A) + HLG_B) / 12.0
        return scene * HLG_GREY_SCALE
    }

    // ---- Generic LOG: Cineon-like curve, 18% grey at 41% signal, ~13 stops over the range ----
    fun genericLogToLinear(x: Double): Double =
        (0.18 * 2.0.pow((x - 0.41) / 0.075) - 0.0045).coerceAtLeast(0.0)

    fun decodeToLinear(profile: LogProfile, signal: Double): Double = when (profile) {
        LogProfile.APPLE_LOG -> appleLogToLinear(signal)
        LogProfile.HLG -> hlgToLinear(signal)
        LogProfile.SLOG3 -> sLog3ToLinear(signal)
        LogProfile.GENERIC_LOG -> genericLogToLinear(signal)
        LogProfile.REC709 -> srgbToLinear(signal)
    }

    /** Row-major 3x3 gamut matrix from the profile's camera primaries to Rec.709. */
    fun gamutToRec709(profile: LogProfile): FloatArray = when (profile) {
        LogProfile.APPLE_LOG, LogProfile.HLG -> REC2020_TO_709
        LogProfile.SLOG3 -> SGAMUT3CINE_TO_709
        LogProfile.GENERIC_LOG -> GENERIC_WIDE_TO_709
        LogProfile.REC709 -> IDENTITY3
    }

    private val IDENTITY3 = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    private val REC2020_TO_709 = floatArrayOf(
        1.6604910f, -0.5876411f, -0.0728499f,
        -0.1245505f, 1.1328999f, -0.0083494f,
        -0.0181508f, -0.1005789f, 1.1187297f
    )
    private val SGAMUT3CINE_TO_709 = floatArrayOf(
        1.6269474f, -0.5401385f, -0.0868089f,
        -0.1785155f, 1.4179409f, -0.2394254f,
        -0.0444361f, -0.1959199f, 1.2403560f
    )
    // Mild saturation restore: most "flat" LOG profiles record in a moderately wide gamut.
    private val GENERIC_WIDE_TO_709 = run {
        val s = 1.18f
        val lr = 0.2126f * (1 - s); val lg = 0.7152f * (1 - s); val lb = 0.0722f * (1 - s)
        floatArrayOf(lr + s, lg, lb, lr, lg + s, lb, lr, lg, lb + s)
    }

    /** Filmic shoulder (Narkowicz ACES fit). Input scene-linear, output display-linear 0..1. */
    fun filmicToneMap(x: Double): Double {
        val v = max(0.0, x * 0.80)
        return ((v * (2.51 * v + 0.03)) / (v * (2.43 * v + 0.59) + 0.14)).coerceIn(0.0, 1.0)
    }

    fun srgbToLinear(v: Double): Double =
        if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

    fun linearToSrgb(v: Double): Double {
        val c = v.coerceIn(0.0, 1.0)
        return if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055
    }

    /** Converts one normalized LOG/HDR RGB triple to display-referred Rec.709 (0..1). */
    fun convertToRec709(profile: LogProfile, r: Float, g: Float, b: Float, exposureStops: Float, out: FloatArray) {
        val gain = 2.0.pow(exposureStops.coerceIn(-4f, 4f).toDouble())
        val lr = decodeToLinear(profile, r.toDouble()) * gain
        val lg = decodeToLinear(profile, g.toDouble()) * gain
        val lb = decodeToLinear(profile, b.toDouble()) * gain
        val m = gamutToRec709(profile)
        val xr = m[0] * lr + m[1] * lg + m[2] * lb
        val xg = m[3] * lr + m[4] * lg + m[5] * lb
        val xb = m[6] * lr + m[7] * lg + m[8] * lb
        out[0] = linearToSrgb(filmicToneMap(xr)).toFloat()
        out[1] = linearToSrgb(filmicToneMap(xg)).toFloat()
        out[2] = linearToSrgb(filmicToneMap(xb)).toFloat()
    }

    /**
     * Prepared per-config transform: 8-bit decode tables, gamut matrix and a dense tone curve,
     * so a full-HD frame costs a handful of float ops per pixel.
     */
    class Prepared(val config: ColorManagementConfig, val lut: CubeLut?) {
        private val convert = config.convertsInput
        private val decode = FloatArray(256)
        private val matrix = gamutToRec709(config.inputProfile)
        private val toneTable = FloatArray(TONE_SIZE + 1)
        private val lutMix = if (lut != null && config.hasLut) config.lutIntensity.coerceIn(0f, 1f) else 0f

        init {
            if (convert) {
                val gain = 2.0.pow(config.exposureStops.coerceIn(-4f, 4f).toDouble())
                for (i in 0 until 256) {
                    decode[i] = (decodeToLinear(config.inputProfile, i / 255.0) * gain).toFloat()
                }
                for (i in 0..TONE_SIZE) {
                    val lin = i.toDouble() / TONE_SIZE * TONE_MAX
                    toneTable[i] = linearToSrgb(filmicToneMap(lin)).toFloat()
                }
            }
        }

        val isIdentity: Boolean get() = !convert && lutMix <= 0f

        private fun tone(x: Float): Float {
            if (x <= 0f) return 0f
            val f = x / TONE_MAX * TONE_SIZE
            if (f >= TONE_SIZE) return toneTable[TONE_SIZE]
            val i = f.toInt()
            val t = f - i
            return toneTable[i] + (toneTable[i + 1] - toneTable[i]) * t
        }

        /** Exact per-pixel evaluation of the whole chain for normalized RGB. */
        fun evaluate(r0: Float, g0: Float, b0: Float, out: FloatArray, tmp: FloatArray) {
            var r = r0
            var g = g0
            var b = b0
            if (convert) {
                val lr = decodeContinuous(r)
                val lg = decodeContinuous(g)
                val lb = decodeContinuous(b)
                r = tone(matrix[0] * lr + matrix[1] * lg + matrix[2] * lb)
                g = tone(matrix[3] * lr + matrix[4] * lg + matrix[5] * lb)
                b = tone(matrix[6] * lr + matrix[7] * lg + matrix[8] * lb)
            }
            if (lutMix > 0f && lut != null) {
                lut.sample(r, g, b, tmp)
                r += (tmp[0] - r) * lutMix
                g += (tmp[1] - g) * lutMix
                b += (tmp[2] - b) * lutMix
            }
            out[0] = r; out[1] = g; out[2] = b
        }

        private fun decodeContinuous(v: Float): Float {
            val f = (v * 255f).coerceIn(0f, 255f)
            val i = min(f.toInt(), 254)
            val t = f - i
            return decode[i] + (decode[i + 1] - decode[i]) * t
        }

        /**
         * The whole chain baked into a BAKE³ RGB table (values pre-scaled to 0..255), plus per-8-bit
         * index/weight tables, so each pixel costs one trilinear lookup no matter how heavy the LUT is.
         */
        private val baked: FloatArray by lazy {
            val n = BAKE
            val t = FloatArray(n * n * n * 3)
            val o = FloatArray(3)
            val tmp = FloatArray(3)
            var k = 0
            for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
                evaluate(ri / (n - 1f), gi / (n - 1f), bi / (n - 1f), o, tmp)
                t[k++] = o[0] * 255f; t[k++] = o[1] * 255f; t[k++] = o[2] * 255f
            }
            t
        }
        private val idx = IntArray(256) { min((it * (BAKE - 1)) / 255, BAKE - 2) }
        private val frac = FloatArray(256) { it * (BAKE - 1) / 255f - idx[it] }

        fun apply(pixels: IntArray): IntArray {
            if (isIdentity) return pixels
            val t = baked
            val n = BAKE
            val sG = n * 3
            val sB = n * n * 3
            val out = IntArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val ri = (p shr 16) and 0xFF
                val gi = (p shr 8) and 0xFF
                val bi = p and 0xFF
                val dr = frac[ri]
                val dg = frac[gi]
                val db = frac[bi]
                val base = idx[ri] * 3 + idx[gi] * sG + idx[bi] * sB
                var packed = p and -0x1000000
                var c = 0
                while (c < 3) {
                    val o = base + c
                    val c00 = t[o] + (t[o + 3] - t[o]) * dr
                    val c10 = t[o + sG] + (t[o + sG + 3] - t[o + sG]) * dr
                    val c01 = t[o + sB] + (t[o + sB + 3] - t[o + sB]) * dr
                    val c11 = t[o + sG + sB] + (t[o + sG + sB + 3] - t[o + sG + sB]) * dr
                    val c0 = c00 + (c10 - c00) * dg
                    val c1 = c01 + (c11 - c01) * dg
                    val v = (c0 + (c1 - c0) * db + 0.5f).toInt().coerceIn(0, 255)
                    packed = packed or (v shl (16 - 8 * c))
                    c++
                }
                out[i] = packed
            }
            return out
        }

    }

    private const val BAKE = 33
    private const val TONE_SIZE = 4096
    private const val TONE_MAX = 16f

    fun applyPixels(pixels: IntArray, config: ColorManagementConfig, lut: CubeLut?): IntArray =
        Prepared(config, lut).apply(pixels)
}
