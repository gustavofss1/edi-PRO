package com.edipro.videoeditor.ai

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

class ObjectTrackerTest {

    // ------------------------------------------------------------------------------------------------
    // Synthetic scenes: a textured square object over a textured background, with sensor noise.
    // ------------------------------------------------------------------------------------------------

    private fun hash(ix: Int, iy: Int, seed: Int): Double {
        var h = ix * 374761393 + iy * 668265263 + seed * 144665
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0x7fffffff) / 2147483647.0
    }

    private fun noise(x: Double, y: Double, seed: Int): Double {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val sx = fx * fx * (3 - 2 * fx)
        val sy = fy * fy * (3 - 2 * fy)
        val a = hash(x0, y0, seed)
        val b = hash(x0 + 1, y0, seed)
        val c = hash(x0, y0 + 1, seed)
        val d = hash(x0 + 1, y0 + 1, seed)
        val top = a + (b - a) * sx
        val bottom = c + (d - c) * sx
        return top + (bottom - top) * sy
    }

    private fun background(x: Double, y: Double): Double =
        70.0 + 60.0 * noise(x / 21.0, y / 21.0, 11) + 25.0 * noise(x / 7.0, y / 7.0, 12)

    /** Object texture in object-local pixels (at the start size). */
    private fun objectTexture(lx: Double, ly: Double): Double =
        40.0 + 150.0 * noise(lx / 5.0 + 100.0, ly / 5.0 + 50.0, 3) + 50.0 * noise(lx / 2.2, ly / 2.2, 4)

    private class ObjectState(val cx: Double, val cy: Double, val scale: Double, val angleRad: Double)

    private class Occluder(val cx: Double, val cy: Double, val side: Double)

    private fun render(
        w: Int,
        h: Int,
        baseSide: Double,
        obj: ObjectState,
        frameIndex: Int,
        occluder: Occluder? = null
    ): LumaFrame {
        val out = FloatArray(w * h)
        val c = cos(-obj.angleRad)
        val s = sin(-obj.angleRad)
        val half = baseSide / 2.0
        for (y in 0 until h) {
            for (x in 0 until w) {
                var acc = 0.0
                // 2x2 supersampling for anti-aliased edges.
                for (sy in 0..1) for (sx in 0..1) {
                    val px = x + 0.25 + 0.5 * sx
                    val py = y + 0.25 + 0.5 * sy
                    val dx = (px - obj.cx) / obj.scale
                    val dy = (py - obj.cy) / obj.scale
                    val lx = dx * c - dy * s
                    val ly = dx * s + dy * c
                    acc += if (abs(lx) <= half && abs(ly) <= half) objectTexture(lx, ly) else background(px, py)
                }
                var v = acc / 4.0
                if (occluder != null && abs(x + 0.5 - occluder.cx) <= occluder.side / 2 && abs(y + 0.5 - occluder.cy) <= occluder.side / 2) {
                    v = 105.0
                }
                // Sensor noise (triangular, about ±6 grey levels).
                v += 6.0 * (hash(x, y, 1000 + frameIndex) + hash(x, y, 2000 + frameIndex) - 1.0)
                out[y * w + x] = v.coerceIn(0.0, 255.0).toFloat()
            }
        }
        return LumaFrame(w, h, out)
    }

    @Test
    fun followsATranslatingScalingRotatingObject() {
        val w = 320
        val h = 240
        val side = 48.0
        val frames = 40
        val states = (0 until frames).map { k ->
            ObjectState(
                cx = 90.0 + 3.5 * k,
                cy = 110.0 + 1.2 * k + 6.0 * sin(k * 0.3),
                scale = 1.0 + 0.35 * k / (frames - 1),
                angleRad = (12.0 * k / (frames - 1)) * PI / 180.0
            )
        }
        val tracker = ObjectTracker()
        tracker.start(render(w, h, side, states[0], 0), states[0].cx.toFloat(), states[0].cy.toFloat(), side.toFloat())
        var sumErr = 0.0
        var maxErr = 0.0
        var last: ObjectTrackResult? = null
        for (k in 1 until frames) {
            val r = tracker.update(render(w, h, side, states[k], k))
            assertTrue(!r.lost, "lost at frame $k")
            val err = hypot(r.cx - states[k].cx, r.cy - states[k].cy)
            sumErr += err
            maxErr = maxOf(maxErr, err)
            last = r
        }
        val mean = sumErr / (frames - 1)
        assertTrue(mean < 2.0, "mean error $mean px")
        assertTrue(maxErr < 4.0, "max error $maxErr px")
        val end = last!!
        val trueSide = side * states.last().scale
        assertTrue(abs(end.size - trueSide) / trueSide < 0.1, "size ${end.size} vs $trueSide")
        assertTrue(abs(end.angleDeg - 12.0) < 4.0, "angle ${end.angleDeg}")
        assertTrue(end.confidence > 0.3f, "confidence ${end.confidence}")
    }

    @Test
    fun recoversAfterAShortOcclusion() {
        val w = 320
        val h = 240
        val side = 48.0
        val frames = 50
        val states = (0 until frames).map { k -> ObjectState(80.0 + 2.5 * k, 120.0 + 0.5 * k, 1.0, 0.0) }
        // A flat occluder crossing the object in the opposite direction around frame 24.
        val meet = states[24]
        fun occluderAt(k: Int): Occluder = Occluder(meet.cx - 8.0 * (k - 24), meet.cy, 70.0)
        val tracker = ObjectTracker()
        tracker.start(render(w, h, side, states[0], 0), states[0].cx.toFloat(), states[0].cy.toFloat(), side.toFloat())
        var noticed = false
        var redetected = false
        var lostCount = 0
        for (k in 1 until frames) {
            val r = tracker.update(render(w, h, side, states[k], k, occluderAt(k)))
            if (k in 22..27 && (r.lost || r.confidence < 0.3f)) noticed = true
            if (r.redetected) redetected = true
            if (r.lost) lostCount++
            val err = hypot(r.cx - states[k].cx, r.cy - states[k].cy)
            if (k < 16) assertTrue(!r.lost && err < 2.5, "before the occlusion, frame $k: err $err lost ${r.lost}")
            if (k >= 33) {
                assertTrue(!r.lost, "still lost at frame $k")
                assertTrue(err < 3.0, "after the occlusion, frame $k: err $err")
            }
        }
        assertTrue(noticed, "the occlusion was not noticed")
        assertTrue(lostCount < 14, "lost for $lostCount frames")
        assertTrue(redetected || lostCount == 0, "the object was never re-detected")
    }

    @Test
    fun reportsLostWhenTheObjectLeavesTheFrame() {
        val w = 320
        val h = 240
        val side = 48.0
        val frames = 34
        val states = (0 until frames).map { k -> ObjectState(200.0 + 7.0 * k, 120.0 - 0.8 * k, 1.0, 0.0) }
        val tracker = ObjectTracker()
        tracker.start(render(w, h, side, states[0], 0), states[0].cx.toFloat(), states[0].cy.toFloat(), side.toFloat())
        for (k in 1 until frames) {
            val r = tracker.update(render(w, h, side, states[k], k))
            val err = hypot(r.cx - states[k].cx, r.cy - states[k].cy)
            val fullyInside = states[k].cx + side / 2 < w
            val fullyOutside = states[k].cx - side / 2 > w
            if (fullyInside) assertTrue(!r.lost && err < 2.5, "inside, frame $k: err $err lost ${r.lost}")
            // Once the object is gone nothing else in the scene may be taken for it.
            if (fullyOutside) assertTrue(r.lost && r.confidence == 0f, "outside, frame $k: lost ${r.lost} at (${r.cx}, ${r.cy})")
        }
    }

    @Test
    fun staysLostWhileTheObjectIsHidden() {
        val w = 320
        val h = 240
        val side = 48.0
        val frames = 40
        val states = (0 until frames).map { k -> ObjectState(80.0 + 1.5 * k, 110.0 + 0.5 * k, 1.0, 0.0) }
        // From frame 12 a large flat occluder covers the object until the end.
        val cover = Occluder(states[20].cx, states[20].cy, 120.0)
        val tracker = ObjectTracker()
        tracker.start(render(w, h, side, states[0], 0), states[0].cx.toFloat(), states[0].cy.toFloat(), side.toFloat())
        for (k in 1 until frames) {
            val r = tracker.update(render(w, h, side, states[k], k, if (k >= 12) cover else null))
            if (k < 12) assertTrue(!r.lost, "lost before the occlusion at frame $k")
            if (k >= 13) assertTrue(r.lost && r.confidence == 0f && !r.redetected, "frame $k: lost ${r.lost} at (${r.cx}, ${r.cy})")
        }
    }

    @Test
    fun lumaFrameFromArgbAndSampling() {
        val argb = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt())
        val f = LumaFrame.fromArgb(argb, 2, 2)
        assertTrue(abs(f[0, 0] - 0f) < 1e-3f)
        assertTrue(abs(f[1, 0] - 255f) < 1e-2f)
        assertTrue(abs(f[0, 1] - 0.299f * 255f) < 1e-2f)
        // Bilinear at the centre of the 4 pixels and clamped outside.
        val mid = f.sample(0.5f, 0.5f)
        assertTrue(abs(mid - (f[0, 0] + f[1, 0] + f[0, 1] + f[1, 1]) / 4f) < 1e-3f)
        assertTrue(abs(f.sample(-3f, -3f) - f[0, 0]) < 1e-6f)
    }
}
