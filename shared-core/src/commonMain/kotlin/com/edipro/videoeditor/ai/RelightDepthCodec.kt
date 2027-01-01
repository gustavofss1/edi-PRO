package com.edipro.videoeditor.ai

/**
 * 16-bit depth stored in an ordinary 8-bit RGB(A) PNG, so both platforms keep using their stock PNG encoders.
 *
 * Layout of every pixel: `R = high byte`, `G = low byte`, `B = high byte`, `A = 255`.
 * - New readers decode `(hi * 256 + lo) / 65535`.
 * - Legacy gray files (`R = G = B = v`) decode to `v * 257 / 65535`, which is exactly `v / 255`, so old projects keep
 *   their depth bit-for-bit.
 * - Old readers fed a new file still get the 8-bit high byte: the desktop reader used RED and the Android reader BLUE,
 *   and both channels hold the high byte.
 *
 * Never store depth as a real 16-bit PNG: Java's `TYPE_USHORT_GRAY` + `getRGB()` applies a gamma conversion and
 * Android may decode 16-bit PNGs as RGBA_F16.
 */
object RelightDepthCodec {

    /** Largest 16-bit code. 65535 = 255 * 257, which makes legacy gray decode exact. */
    const val MAX_CODE = 65535

    // Decoding divides (never multiplies by a rounded reciprocal): IEEE division is correctly rounded, so a legacy
    // gray value decodes to exactly the same Float as the old `v / 255f`.
    private const val MAX_CODE_F = 65535f

    /** Quantizes one normalized depth value (0..1, higher = closer) to a 16-bit code (round half up). */
    fun encode16(depth01: Float): Int {
        if (depth01.isNaN() || depth01 <= 0f) return 0
        if (depth01 >= 1f) return MAX_CODE
        return (depth01 * MAX_CODE + 0.5f).toInt().coerceIn(0, MAX_CODE)
    }

    /** Opaque ARGB pixel carrying [code] (0..65535) as `R = hi, G = lo, B = hi`. */
    fun codeToArgb(code: Int): Int {
        val c = code.coerceIn(0, MAX_CODE)
        val hi = c ushr 8
        val lo = c and 0xFF
        return (0xFF shl 24) or (hi shl 16) or (lo shl 8) or hi
    }

    /** Opaque ARGB pixel for one normalized depth value. */
    fun encodeArgbPixel(depth01: Float): Int = codeToArgb(encode16(depth01))

    /** Encodes a whole depth grid (row-major) into opaque ARGB pixels ready for an 8-bit RGBA PNG. */
    fun encodeToArgb(depth01: FloatArray): IntArray = IntArray(depth01.size) { encodeArgbPixel(depth01[it]) }

    /** 16-bit code stored in one pixel: high byte from RED, low byte from GREEN. */
    fun argbToCode(argb: Int): Int = (((argb ushr 16) and 0xFF) shl 8) or ((argb ushr 8) and 0xFF)

    /** Decodes one pixel to depth 0..1. A legacy gray pixel `v` decodes exactly to `v / 255`. */
    fun decodeArgbPixel(argb: Int): Float = argbToCode(argb) / MAX_CODE_F

    /** Decodes a whole ARGB grid (new 16-bit layout or legacy 8-bit gray) to depth 0..1. */
    fun decodeArgb(pixels: IntArray): FloatArray = FloatArray(pixels.size) { decodeArgbPixel(pixels[it]) }

    /**
     * Decodes separate channel planes, for readers that pull raster samples directly (no colour conversion).
     * [red] and [green] hold 0..255 samples; a missing [green] (true gray image) is treated as legacy gray.
     */
    fun decodePlanes(red: IntArray, green: IntArray?): FloatArray = FloatArray(red.size) { i ->
        val hi = red[i] and 0xFF
        val lo = if (green != null) green[i] and 0xFF else hi
        ((hi shl 8) or lo) / MAX_CODE_F
    }

    /** Depth from one 8-bit gray sample (legacy single-channel files). */
    fun decodeGray8(sample: Int): Float = ((sample and 0xFF) * 257) / MAX_CODE_F

    /** Depth from one true 16-bit gray sample, read straight from the raster (never through getRGB). */
    fun decodeGray16(sample: Int): Float = (sample and 0xFFFF) / MAX_CODE_F
}
