package com.edipro.videoeditor

import com.edipro.videoeditor.ai.RelightDepthCodec
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Cost of rebuilding a legacy 8-bit depth map on the JVM of the app's unit tests (see AndroidRelightDepth). */
class AndroidRelightLegacyDepthTest {

    /**
     * A hand-like legacy map (palm, fingers, a wall behind) as the old analysis stored it: 5x5 box blur, 8 bits, gray.
     */
    private fun legacyMap(w: Int, h: Int): IntArray {
        val depth = FloatArray(w * h) { i ->
            val x = (i % w).toFloat() / w
            val y = (i / w).toFloat() / h
            val wall = 0.08f + 0.05f * y
            val palm = sqrt(((x - 0.5f) / 0.28f).let { it * it } + ((y - 0.62f) / 0.2f).let { it * it })
            var d = if (palm < 1f) 0.7f + 0.12f * (1f - palm * palm) else wall
            for (f in 0 until 4) {
                val cx = 0.3f + 0.13f * f
                if (y in 0.18f..0.55f && kotlin.math.abs(x - cx - 0.03f * sin(8f * y)) < 0.045f) d = 0.78f + 0.05f * (0.55f - y)
            }
            d
        }
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -2..2) s += depth[y * w + (x + k).coerceIn(0, w - 1)]
            tmp[y * w + x] = s / 5f
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -2..2) s += tmp[(y + k).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / 5f
        }
        return IntArray(w * h) {
            val v = (out[it] * 255f).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
    }

    @Test
    fun legacyRebuildCost() {
        // The rebuild is shared code (RelightDepthCodec), run by AndroidRelightDepth when a legacy map is read; this
        // is its cost on the JVM running the unit tests (a phone core is slower, which is why the next video frame is
        // rebuilt ahead on a background thread).
        for ((w, h) in listOf(182 to 322, 224 to 392, 392 to 518)) {
            val px = legacyMap(w, h)
            assertTrue(RelightDepthCodec.isLegacyGray(px))
            var t0 = System.nanoTime()
            val first = RelightDepthCodec.decodeArgbGrid(px, w, h)
            val cold = (System.nanoTime() - t0) / 1e6
            repeat(15) { RelightDepthCodec.decodeArgbGrid(px, w, h) }
            val times = DoubleArray(25) {
                t0 = System.nanoTime()
                RelightDepthCodec.decodeArgbGrid(px, w, h)
                (System.nanoTime() - t0) / 1e6
            }
            times.sort()
            val plain = RelightDepthCodec.decodeArgb(px)
            var changed = 0
            for (i in first.indices) if (kotlin.math.abs(first[i] - plain[i]) * 255f > 0.5f) changed++
            println(
                "legacy rebuild ${w}x$h: first call %.1f ms, warm median %.2f ms (p90 %.2f ms), %.1f%% of the texels rebuilt"
                    .format(cold, times[12], times[22], 100.0 * changed / first.size)
            )
            assertTrue("rebuilt something", changed > 0)
            assertTrue("rebuild of ${w}x$h took ${times[12]} ms", times[12] < 250.0)
        }
    }
}
