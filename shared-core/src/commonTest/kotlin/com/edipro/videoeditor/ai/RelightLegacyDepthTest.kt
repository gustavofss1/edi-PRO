package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Legacy 8-bit gray depth maps: whole-map detection, reconstruction, and the untouched 16-bit path. */
class RelightLegacyDepthTest {

    private fun gray(v: Int): Int = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    /** What the old analysis wrote: 5x5 box blur with clamped borders, then `roundToInt(depth * 255)` as gray. */
    private fun legacyPipeline(depth01: FloatArray, w: Int, h: Int): IntArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -2..2) s += depth01[y * w + (x + k).coerceIn(0, w - 1)]
            tmp[y * w + x] = s / 5f
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -2..2) s += tmp[(y + k).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / 5f
        }
        return IntArray(w * h) { gray((out[it] * 255f).roundToInt().coerceIn(0, 255)) }
    }

    private fun assertBitsEqual(expected: FloatArray, actual: FloatArray, what: String) {
        assertEquals(expected.size, actual.size, what)
        for (i in expected.indices) {
            assertEquals(expected[i].toRawBits(), actual[i].toRawBits(), "$what: sample $i ${expected[i]} -> ${actual[i]}")
        }
    }

    private fun codes(values01: FloatArray): FloatArray = FloatArray(values01.size) { values01[it] * 255f }

    /** Mean |4-neighbour Laplacian| over the interior (2-texel margin). */
    private fun meanLaplacian(v: FloatArray, w: Int, h: Int): Float {
        var s = 0.0
        var c = 0
        for (y in 2 until h - 2) for (x in 2 until w - 2) {
            val i = y * w + x
            s += abs(4f * v[i] - v[i - 1] - v[i + 1] - v[i - w] - v[i + w]).toDouble()
            c++
        }
        return (s / c).toFloat()
    }

    // ---------------------------------------------------------------- detection

    @Test
    fun detectsLegacyGrayOnlyWhenTheWholeMapHasEqualBytes() {
        val w = 64
        val h = 48
        val n = w * h
        // A new 16-bit map: sky at code 0 (equal bytes) around a subject with fine codes.
        val depth = FloatArray(n) { i ->
            val x = i % w
            val y = i / w
            val dx = x - 32
            val dy = y - 24
            if (dx * dx + dy * dy < 15 * 15) 0.55f + 0.0013f * x + 0.0007f * y else 0f
        }
        val fresh = RelightDepthCodec.encodeToArgb(depth)
        val equalBytes = fresh.count { ((it ushr 16) and 0xFF) == ((it ushr 8) and 0xFF) }
        assertTrue(equalBytes > n / 2, "most pixels of this new map have equal bytes ($equalBytes of $n)")
        assertFalse(RelightDepthCodec.isLegacyGray(fresh), "a new 16-bit map is not legacy")

        val legacy = IntArray(n) { gray((it * 7) % 256) }
        assertTrue(RelightDepthCodec.isLegacyGray(legacy))
        val one = legacy.copyOf().also { it[777] = RelightDepthCodec.codeToArgb(0x1234) }
        assertFalse(RelightDepthCodec.isLegacyGray(one), "one pixel with two different bytes makes the map new")

        val red = IntArray(n) { (legacy[it] ushr 16) and 0xFF }
        assertTrue(RelightDepthCodec.isLegacyGray(red, null))
        assertTrue(RelightDepthCodec.isLegacyGray(red, red.copyOf()))
        val green = red.copyOf().also { it[5] = (it[5] + 1) and 0xFF }
        assertFalse(RelightDepthCodec.isLegacyGray(red, green))
    }

    // ---------------------------------------------------------------- the 16-bit path is untouched

    @Test
    fun newSixteenBitMapsDecodeBitIdentically() {
        val rnd = Random(11)
        val w = 97
        val h = 61
        val n = w * h
        val maps = listOf(
            FloatArray(n) { rnd.nextFloat() },
            // A realistic map: sky at 0, a subject with relief and a crisp silhouette, a slanted floor.
            FloatArray(n) { i ->
                val x = i % w
                val y = i / w
                val dx = (x - 48) / 20f
                val dy = (y - 26) / 17f
                when {
                    dx * dx + dy * dy < 1f -> 0.62f + 0.12f * (1f - dx * dx - dy * dy)
                    y > 45 -> 0.2f + 0.01f * (y - 45)
                    else -> 0f
                }
            }
        )
        for ((k, depth) in maps.withIndex()) {
            val px = RelightDepthCodec.encodeToArgb(depth)
            assertFalse(RelightDepthCodec.isLegacyGray(px))
            assertBitsEqual(RelightDepthCodec.decodeArgb(px), RelightDepthCodec.decodeArgbGrid(px, w, h), "argb map $k")
            val red = IntArray(n) { (px[it] ushr 16) and 0xFF }
            val green = IntArray(n) { (px[it] ushr 8) and 0xFF }
            assertBitsEqual(RelightDepthCodec.decodePlanes(red, green), RelightDepthCodec.decodePlanesGrid(red, green, w, h), "planes map $k")
        }
    }

    @Test
    fun flatMapsAndCrispStepsComeBackBitForBit() {
        val w = 90
        val h = 80
        val n = w * h
        fun map(f: (Int, Int) -> Int) = IntArray(n) { f(it % w, it / w) }
        fun inDisc(x: Int, y: Int) = (x - 45) * (x - 45) + (y - 40) * (y - 40) < 25 * 25
        val cases = mapOf(
            "black" to map { _, _ -> 0 },
            "flat" to map { _, _ -> 137 },
            "white" to map { _, _ -> 255 },
            "binary disc" to map { x, y -> if (inDisc(x, y)) 255 else 0 },
            "three levels" to map { x, y -> if (inDisc(x, y)) 255 else if (x > 20) 128 else 0 },
            "five levels" to map { x, y -> (if (inDisc(x, y)) 215 else if (x > 20) 128 else 0) + (if (y > 60) 40 else 0) },
            "checker" to map { x, y -> if ((x / 3 + y / 3) % 2 == 0) 255 else 0 },
            "lines" to map { x, y -> if (x % 7 == 0 || y % 9 == 0) 200 else 10 }
        )
        for ((name, v) in cases) {
            val px = IntArray(n) { gray(v[it]) }
            assertTrue(RelightDepthCodec.isLegacyGray(px))
            val exact = RelightDepthCodec.decodeArgb(px)
            assertBitsEqual(exact, RelightDepthCodec.decodeArgbGrid(px, w, h), "$name (argb)")
            assertBitsEqual(exact, RelightDepthCodec.decodeGray8Grid(v, w, h), "$name (gray samples)")
            assertBitsEqual(exact, RelightDepthCodec.decodePlanesGrid(v, null, w, h), "$name (gray planes)")
        }
        // Junctions of three levels, and random layouts of flat rectangles and discs (levels 3 codes apart or more).
        val junction = IntArray(16 * 16) { gray(if (it % 16 > 9) 255 else if (it / 16 > 4) 120 else 0) }
        assertBitsEqual(RelightDepthCodec.decodeArgb(junction), RelightDepthCodec.decodeArgbGrid(junction, 16, 16), "junction")
        val rnd = Random(3)
        val rw = 48
        val rh = 40
        repeat(300) { k ->
            val v = IntArray(rw * rh)
            repeat(2 + rnd.nextInt(6)) {
                val level = 3 * rnd.nextInt(86)
                if (rnd.nextBoolean()) {
                    val x0 = rnd.nextInt(rw)
                    val y0 = rnd.nextInt(rh)
                    val x1 = x0 + 2 + rnd.nextInt(18)
                    val y1 = y0 + 2 + rnd.nextInt(18)
                    for (y in y0 until minOf(y1, rh)) for (x in x0 until minOf(x1, rw)) v[y * rw + x] = level
                } else {
                    val cx = rnd.nextInt(rw)
                    val cy = rnd.nextInt(rh)
                    val r = 2 + rnd.nextInt(13)
                    for (y in 0 until rh) for (x in 0 until rw) if ((x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r) v[y * rw + x] = level
                }
            }
            val px = IntArray(rw * rh) { gray(v[it]) }
            assertBitsEqual(RelightDepthCodec.decodeArgb(px), RelightDepthCodec.decodeArgbGrid(px, rw, rh), "random step map $k")
        }
        // Grids too small to rebuild decode exactly as well.
        val tiny = intArrayOf(gray(3), gray(200), gray(90), gray(17))
        assertBitsEqual(RelightDepthCodec.decodeArgb(tiny), RelightDepthCodec.decodeArgbGrid(tiny, 2, 2), "2x2")
    }

    // ---------------------------------------------------------------- dequantization

    @Test
    fun quantizedSmoothSurfaceBecomesASmoothRamp() {
        val w = 80
        val h = 60
        val n = w * h
        // A gently curved surface, 0.07..0.39 code per texel: the 8-bit terraces are several texels wide.
        val truth = FloatArray(n) { i ->
            val x = i % w
            val y = i / w
            100f + 0.23f * x + 0.11f * y + 0.002f * (x - 40) * (x - 40)
        }
        val q = IntArray(n) { truth[it].roundToInt() }
        val px = IntArray(n) { gray(q[it]) }
        val out = codes(RelightDepthCodec.decodeArgbGrid(px, w, h))
        var errIn = 0.0
        var errOut = 0.0
        for (i in 0 until n) {
            assertTrue(abs(out[i] - q[i]) <= 0.5f + 1e-3f, "sample $i left its quantization bin: ${q[i]} -> ${out[i]}")
            errIn += ((q[i] - truth[i]) * (q[i] - truth[i])).toDouble()
            errOut += ((out[i] - truth[i]) * (out[i] - truth[i])).toDouble()
        }
        val rmsIn = sqrt(errIn / n)
        val rmsOut = sqrt(errOut / n)
        assertTrue(rmsOut < 0.6 * rmsIn, "closer to the true surface: rms $rmsIn -> $rmsOut")
        val lapIn = meanLaplacian(FloatArray(n) { q[it].toFloat() }, w, h)
        val lapOut = meanLaplacian(out, w, h)
        assertTrue(lapOut < 0.35f * lapIn, "terraces gone: mean |laplacian| $lapIn -> $lapOut")
        // The surface rises along x everywhere: the result is a monotone ramp, not a staircase with flats.
        var flats = 0
        for (y in 4 until h - 4) for (x in 4 until w - 5) {
            val d = out[y * w + x + 1] - out[y * w + x]
            assertTrue(d > -1e-3f, "ramp goes down at ($x, $y): $d")
            if (d < 0.02f) flats++
        }
        var flatsIn = 0
        for (y in 4 until h - 4) for (x in 4 until w - 5) if (q[y * w + x + 1] == q[y * w + x]) flatsIn++
        assertTrue(flats * 10 < flatsIn, "flat steps $flatsIn -> $flats")
    }

    // ---------------------------------------------------------------- silhouettes

    /** Coverage of a disc, 4x4 supersampled: a crisp, antialiased silhouette. */
    private fun disc(w: Int, h: Int, cx: Float, cy: Float, r: Float, inside: Float, outside: Float) = FloatArray(w * h) { i ->
        val x = i % w
        val y = i / w
        var c = 0
        for (sy in 0 until 4) for (sx in 0 until 4) {
            val dx = x - 0.375f + sx * 0.25f - cx
            val dy = y - 0.375f + sy * 0.25f - cy
            if (dx * dx + dy * dy < r * r) c++
        }
        outside + (inside - outside) * c / 16f
    }

    @Test
    fun blurredSilhouetteBecomesACrispEdgeAtTheSamePlace() {
        val w = 72
        val h = 56
        val n = w * h
        val cx = 35.3f
        val cy = 27.6f
        val r = 17.4f
        val near = 0.82f * 255f
        val far = 0.08f * 255f
        val truth = disc(w, h, cx, cy, r, 0.82f, 0.08f)
        val legacy = legacyPipeline(truth, w, h)
        val before = codes(RelightDepthCodec.decodeArgb(legacy))
        val after = codes(RelightDepthCodec.decodeArgbGrid(legacy, w, h))
        var rampBefore = 0
        var bandPixels = 0
        var misplaced = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val dist = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) - r
            val plateau = if (dist < 0f) near else far
            // No halo, no overshoot.
            assertTrue(after[i] >= far - 1f && after[i] <= near + 1f, "($x, $y) out of range: ${after[i]}")
            if (abs(dist) >= 1.5f) {
                // Crisp: one texel and a half from the true outline every pixel sits on its plateau.
                assertTrue(abs(after[i] - plateau) <= 2f, "($x, $y) at ${dist} texels still on the ramp: ${after[i]}")
                if (abs(dist) <= 2.5f) {
                    bandPixels++
                    if (abs(before[i] - plateau) > 5f) rampBefore++
                }
            }
            // In the right place: the near side is exactly the disc, give or take the texel the outline crosses.
            if ((after[i] > 0.5f * (near + far)) != (dist < 0f) && abs(dist) > 0.75f) misplaced++
        }
        assertTrue(rampBefore * 2 > bandPixels, "the legacy map had a wide ramp ($rampBefore of $bandPixels)")
        assertEquals(0, misplaced, "outline moved")
        // The area of the near side (edge position on average) is kept.
        var areaTruth = 0.0
        var areaAfter = 0.0
        for (i in 0 until n) {
            areaTruth += ((truth[i] * 255f - far) / (near - far)).toDouble()
            areaAfter += ((after[i] - far) / (near - far)).toDouble()
        }
        val perimeter = 2 * 3.14159 * r
        assertTrue(abs(areaAfter - areaTruth) / perimeter < 0.2, "mean outline shift ${(areaAfter - areaTruth) / perimeter} texel")
    }

    @Test
    fun movingEdgeMovesSmoothlyWithoutJumps() {
        // A vertical silhouette moving by a tenth of a texel per video frame, each frame analysed on its own.
        val w = 60
        val h = 12
        val near = 0.75f
        val far = 0.1f
        var last = Float.NaN
        var e = 28.0f
        while (e <= 31.0f + 1e-4f) {
            // Pixel x covers [x - 0.5, x + 0.5]; the near side is everything left of e.
            val truth = FloatArray(w * h) { i ->
                val x = i % w
                val cover = (e - (x - 0.5f)).coerceIn(0f, 1f)
                far + (near - far) * cover
            }
            val out = RelightDepthCodec.decodeArgbGrid(legacyPipeline(truth, w, h), w, h)
            val y = h / 2
            var sum = 0f
            for (x in 0 until w) {
                val v = out[y * w + x]
                sum += (v - far) / (near - far)
                if (abs(x - e) >= 1.5f) {
                    val plateau = if (x < e) near else far
                    assertTrue(abs(v - plateau) * 255f <= 2f, "edge $e: x=$x is not crisp: ${v * 255f} vs ${plateau * 255f}")
                }
            }
            // The covered length of the row, minus the half pixel left of x = 0.
            val pos = sum - 0.5f
            assertTrue(abs(pos - e) < 0.2f, "edge at $e reconstructed at $pos")
            if (!last.isNaN()) {
                val step = pos - last
                assertTrue(step > 0f && step < 0.25f, "edge $e: step $step between frames")
            }
            last = pos
            e += 0.1f
        }
    }

    @Test
    fun longSlopesAndSmallReliefAreNotSharpened() {
        val w = 64
        val h = 40
        val n = w * h
        // A steep slanted surface (4 codes per texel over the whole map) is not a blurred step.
        val slope = IntArray(n) { (20 + 4 * (it % w) - 2 * (it / w)).coerceIn(0, 255) }
        val outSlope = codes(RelightDepthCodec.decodeGray8Grid(slope, w, h))
        for (i in 0 until n) assertTrue(abs(outSlope[i] - slope[i]) <= 0.5f + 1e-3f, "slope sample $i moved: ${slope[i]} -> ${outSlope[i]}")
        // Small relief (a soft 9-code bump, like a nose or a fold) through the legacy pipeline stays where it is.
        val bump = FloatArray(n) { i ->
            val dx = (i % w - 30) / 6f
            val dy = (i / w - 20) / 6f
            (120f + 9f * exp(-(dx * dx + dy * dy))) / 255f
        }
        val legacy = legacyPipeline(bump, w, h)
        val q = IntArray(n) { (legacy[it] ushr 16) and 0xFF }
        val outBump = codes(RelightDepthCodec.decodeArgbGrid(legacy, w, h))
        for (i in 0 until n) assertTrue(abs(outBump[i] - q[i]) <= 0.5f + 1e-3f, "bump sample $i moved: ${q[i]} -> ${outBump[i]}")
    }
}
