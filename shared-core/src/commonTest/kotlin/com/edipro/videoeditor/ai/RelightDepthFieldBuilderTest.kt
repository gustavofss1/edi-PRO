package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.VirtualLight3D
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RelightDepthFieldBuilderTest {

    private fun gray(v: Int): Int = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private fun smooth01(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /**
     * A 360x640 portrait frame with a bright "person" column on a dark background, and the depth the model gives for
     * it: a 144x256 grid (2.5 px per texel) whose step is a soft S ramp about [rampTexels] texels wide.
     */
    private class Scene(val w: Int, val h: Int, val px: IntArray, val dW: Int, val dH: Int, val depth: FloatArray)

    private fun personScene(rampTexels: Float, lumaEdge: Boolean): Scene {
        val w = 360
        val h = 640
        val left = 120
        val right = 240
        val px = IntArray(w * h) { i ->
            val x = i % w
            if (!lumaEdge) gray(128) else if (x in left until right) gray(205) else gray(40)
        }
        val dW = 144
        val dH = 256
        val depth = FloatArray(dW * dH) { i ->
            val cx = ((i % dW) + 0.5f) * w / dW // texel centre in image pixels
            val toLeft = (cx - left) / (rampTexels * w / dW)
            val toRight = (right - cx) / (rampTexels * w / dW)
            val inside = smooth01(0.5f + toLeft) * smooth01(0.5f + toRight)
            0.08f + 0.72f * inside
        }
        return Scene(w, h, px, dW, dH, depth)
    }

    @Test
    fun rimBevelIsAThinLineInsideTheSilhouette() {
        val s = personScene(rampTexels = 3f, lumaEdge = true)
        val field = RelightDepthFieldBuilder.build(s.depth, s.dW, s.dH, s.px, s.w, s.h, 1.2f, 1280)
        assertEquals(s.w, field.width)
        val y = s.h / 2
        var strong = 0
        var outwards = 0f
        for (x in 180 until 240) { // inside, towards the right silhouette at x = 240
            val i = y * s.w + x
            if (field.normals[i * 3 + 2] < 0.8f) {
                strong++
                assertTrue(x >= 234, "strongly tilted normal $x px from the edge")
            }
            outwards = maxOf(outwards, field.normals[i * 3])
        }
        // A rounded edge of radius 0.65 % of the height (4.2 px here) leans more than ~37 degrees over a few pixels
        // only; the old bevel (about 5 working px of blur over the soft ramp) leaned over 12+ px.
        assertTrue(strong in 1..4, "near-side rim band $strong px")
        assertTrue(outwards > 0.6f, "the edge must face outwards (nx $outwards)")
    }

    @Test
    fun backgroundNextToASoftDepthRampStaysFlat() {
        // No luma edge at all: the guided filter cannot snap the soft ramp, which used to tilt the background over
        // 18-38 px next to the person (a halo for background and full-scene lights).
        for (ramp in floatArrayOf(2f, 4f, 6f)) {
            val s = personScene(rampTexels = ramp, lumaEdge = false)
            val field = RelightDepthFieldBuilder.build(s.depth, s.dW, s.dH, s.px, s.w, s.h, 1.35f, 1280)
            val split = 0.46f
            val margin = 0.11f
            var worst = 1f
            for (i in 0 until field.width * field.height) {
                if (field.depth[i] < split - margin) worst = minOf(worst, field.normals[i * 3 + 2])
            }
            assertTrue(worst > 0.98f, "ramp $ramp texels: background normal nz $worst")
        }
    }

    @Test
    fun reliefUsesTheLegacyPerAxisScale() {
        // Legacy normals: horizontal slopes per image width, vertical slopes per image height, gain 0.30 * relief.
        val relief = 1.2f
        val slope = 0.2f // depth01 change across the whole image, along one axis
        val expectedTilt = RelightDepthFieldBuilder.RELIEF_GAIN * relief * slope
        val expectedN = expectedTilt / sqrt(1f + expectedTilt * expectedTilt)
        for ((w, h) in listOf(320 to 180, 180 to 320)) {
            val px = IntArray(w * h) { gray(128) }
            val dW = w / 4
            val dH = h / 4
            for (axis in 0..1) {
                val depth = FloatArray(dW * dH) { i ->
                    val u = ((i % dW) + 0.5f) / dW
                    val v = ((i / dW) + 0.5f) / dH
                    0.5f + slope * ((if (axis == 0) u else v) - 0.5f)
                }
                val f = RelightDepthFieldBuilder.build(depth, dW, dH, px, w, h, relief, 1280)
                val c = (h / 2) * w + w / 2
                val n = if (axis == 0) f.normals[c * 3] else f.normals[c * 3 + 1]
                // Closer towards +x (or +y): the surface faces -x (or -y).
                assertEquals(-expectedN, n, 0.1f * expectedN, "${w}x$h axis $axis")
                val other = if (axis == 0) f.normals[c * 3 + 1] else f.normals[c * 3]
                assertTrue(abs(other) < 0.01f, "cross-axis tilt $other")
            }
        }
    }

    @Test
    fun parallelRunnerBuildsTheSameField() {
        val s = personScene(rampTexels = 3f, lumaEdge = true)
        val serial = RelightDepthFieldBuilder.build(s.depth, s.dW, s.dH, s.px, s.w, s.h, 1.0f, 1280)
        var calls = 0
        // Tasks in reverse order: every chunk must be independent of the others.
        val reversed = RelightParallelFor { tasks, body ->
            calls++
            for (t in tasks - 1 downTo 0) body(t)
        }
        val chunked = RelightDepthFieldBuilder.build(s.depth, s.dW, s.dH, s.px, s.w, s.h, 1.0f, 1280, reversed)
        assertTrue(calls > 0, "the runner was never used")
        assertContentEquals(serial.depth, chunked.depth)
        assertContentEquals(serial.normals, chunked.normals)
    }

    @Test
    fun normalsAreUnitAndFreeOfSubnormals() {
        val s = personScene(rampTexels = 3f, lumaEdge = true)
        val f = RelightDepthFieldBuilder.build(s.depth, s.dW, s.dH, s.px, s.w, s.h, 1.35f, 1280)
        val minNormal = 1.17549435e-38f
        for (i in 0 until f.width * f.height) {
            val nx = f.normals[i * 3]
            val ny = f.normals[i * 3 + 1]
            val nz = f.normals[i * 3 + 2]
            assertEquals(1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-3f)
            assertTrue(nz > 0f)
            for (v in floatArrayOf(nx, ny, f.depth[i])) assertTrue(v == 0f || abs(v) >= minNormal, "subnormal value $v at $i")
        }
    }

    @Test
    fun quarterCircleTiltFallsFromTheEdgeToZero() {
        var prev = Float.MAX_VALUE
        var t = 0f
        while (t <= 1.001f) {
            val v = RelightDepthFieldBuilder.quarterCircleTilt(t)
            assertTrue(v >= 0f && v <= prev + 1e-6f, "not decreasing at $t")
            prev = v
            t += 0.05f
        }
        assertEquals(0f, RelightDepthFieldBuilder.quarterCircleTilt(1f))
        assertTrue(RelightDepthFieldBuilder.quarterCircleTilt(0.05f) > 2f)
    }

    // ---------------------------------------------------------------- light-bounds culling

    @Test
    fun lightBoundsCullingMatchesShadingEveryPixel() {
        val rnd = Random(21)
        val types = RelightLightType.entries
        val zones = RelightTargetZone.entries
        for ((w, h) in listOf(173 to 97, 64 to 181)) {
            val px = IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0x1000000) }
            val dW = 23
            val dH = 17
            val depth = FloatArray(dW * dH) { rnd.nextFloat() }
            val field = Relight3DRenderer.prepareDepthField(depth, dW, dH, px, w, h, 1.1f)
            repeat(6) { round ->
                val lights = (0 until 1 + round).map { i ->
                    VirtualLight3D(
                        id = "l$round$i",
                        type = types[(round + i) % types.size],
                        targetZone = zones[(round * 2 + i) % zones.size],
                        colorArgb = 0xFFFFC080L,
                        x = -0.3f + 1.6f * rnd.nextFloat(),
                        y = -0.3f + 1.6f * rnd.nextFloat(),
                        z = 0.2f + 0.6f * rnd.nextFloat(),
                        intensity = 0.4f + 1.8f * rnd.nextFloat(),
                        radius = 0.1f + 0.6f * rnd.nextFloat(),
                        softness = rnd.nextFloat()
                    )
                }
                for (lightsOnly in listOf(true, false)) {
                    val cfg = RelightData(ambientLevel = if (lightsOnly) 1f else 0.7f, lights = lights)
                    val culled = IntArray(w * h)
                    val full = IntArray(w * h)
                    Relight3DRenderer.relightRowsIntoImpl(culled, px, w, h, field, cfg, 0L, lightsOnly, 0, h, true)
                    Relight3DRenderer.relightRowsIntoImpl(full, px, w, h, field, cfg, 0L, lightsOnly, 0, h, false)
                    assertContentEquals(full, culled, "${w}x$h round $round lightsOnly $lightsOnly")
                }
            }
        }
    }

    @Test
    fun smallLightOnlyTouchesItsBounds() {
        val w = 200
        val h = 300
        val px = IntArray(w * h) { gray(90) }
        val light = VirtualLight3D(
            id = "p", type = RelightLightType.POINT_3D, targetZone = RelightTargetZone.FULL_SCENE, colorArgb = 0xFFFFFFFFL,
            x = 0.5f, y = 0.5f, z = 0.3f, intensity = 2f, radius = 0.3f, softness = 0.5f
        )
        val cfg = RelightData(ambientLevel = 1f, lights = listOf(light))
        val out = Relight3DRenderer.relightPixels(
            px, w, h, FloatArray(0), 0, 0, cfg, 0L, preparedField = Relight3DRenderer.flatDepthField(w, h), lightsOnly = true
        )
        val reach = Relight3DRenderer.lightReach(RelightLightType.POINT_3D.ordinal, 0.3f)
        var changed = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (out[i] == px[i]) continue
            changed++
            val du = (x.toFloat() / (w - 1) - 0.5f) * (w.toFloat() / h)
            val dv = y.toFloat() / (h - 1) - 0.5f
            assertTrue(sqrt(du * du + dv * dv) < reach, "pixel $x,$y lit outside the light radius")
        }
        assertTrue(changed > 0, "the light lit nothing")
        assertTrue(changed < w * h / 2, "the light lit $changed of ${w * h} pixels")
    }

    // ---------------------------------------------------------------- analysis cache policy

    @Test
    fun cachePolicyRemovesInterruptedAnalysesAndLeastRecentlyUsedFolders() {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        val mb = 1024L * 1024
        val entries = listOf(
            RelightCachePolicy.Entry("clipA_1", 300 * mb, now - 40 * day, hasDepthFrames = true),
            RelightCachePolicy.Entry("clipB_2", 300 * mb, now - 20 * day, hasDepthFrames = true),
            RelightCachePolicy.Entry("clipC_3", 300 * mb, now - 1 * day, hasDepthFrames = true), // recently used
            RelightCachePolicy.Entry("clipD_4", 5 * mb, now - 2 * day, hasDepthFrames = false), // interrupted, stale
            RelightCachePolicy.Entry("clipE_5", 5 * mb, now - 60_000L, hasDepthFrames = false), // being written
            RelightCachePolicy.Entry("clipF_6", 300 * mb, now - 90 * day, hasDepthFrames = true)
        )
        // Under budget: only the stale interrupted folder goes.
        assertEquals(listOf("clipD_4"), RelightCachePolicy.selectForDeletion(entries, now, budgetBytes = 2000 * mb))
        // Over budget: least recently used first, until the rest fits.
        assertEquals(
            listOf("clipD_4", "clipF_6", "clipA_1"),
            RelightCachePolicy.selectForDeletion(entries, now, budgetBytes = 700 * mb)
        )
        // Recently used and protected folders are kept even when the budget cannot be met.
        assertEquals(
            listOf("clipD_4", "clipA_1", "clipB_2"),
            RelightCachePolicy.selectForDeletion(entries, now, budgetBytes = 1, protectedNames = setOf("clipF_6"))
        )
        assertTrue(RelightCachePolicy.isDepthFrameName("depth_00042.png"))
        assertTrue(RelightCachePolicy.isDepthFrameName("depth_photo.png"))
        assertTrue(!RelightCachePolicy.isDepthFrameName("frame_00001.jpg"))
    }
}
