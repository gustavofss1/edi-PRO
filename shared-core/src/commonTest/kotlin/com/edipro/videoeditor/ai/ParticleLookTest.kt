package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

/** How the effects look: regressions of the "clip art" problems (bright plates, lightning gaps, fire shape...). */
class ParticleLookTest {

    private val w = 270
    private val h = 480

    private fun config(type: ParticleType, seed: Int = 7, prewarm: Boolean = true) =
        ParticleEmitterConfig(type = type, seed = seed, prewarm = prewarm)

    private fun pose(cw: Int = w, chh: Int = h) = ParticleEmitterPose(x = cw * 0.55f, y = chh * 0.55f)

    private fun frame(cfg: ParticleEmitterConfig, ms: Long, p: ParticleEmitterPose = pose(), cw: Int = w, chh: Int = h): ParticleFrame =
        ParticleSystem.simulate(cfg, ms, 0L, cw, chh) { p }

    private fun flat(r: Int, g: Int, b: Int, n: Int = w * h) = IntArray(n) { (0xFF shl 24) or (r shl 16) or (g shl 8) or b }

    private fun composite(f: ParticleFrame, bg: IntArray, cw: Int = w, chh: Int = h): IntArray =
        bg.copyOf().also { ParticleRenderer.compositeInto(f, it, cw, chh) }

    private fun r(p: Int) = (p shr 16) and 0xFF
    private fun g(p: Int) = (p shr 8) and 0xFF
    private fun b(p: Int) = p and 0xFF
    private fun luma(p: Int) = 0.2126 * r(p) + 0.7152 * g(p) + 0.0722 * b(p)

    // ---------------------------------------------------------------------------------------------
    // Glow on bright footage
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `glowing particles keep their colour on a bright sky and never darken it`() {
        // Half of a 1080 x 1920 export: thin sparks still cover whole pixels, as they do on real frames.
        val cw = 540
        val chh = 960
        val sky = flat(140, 178, 228, cw * chh)
        val skyLuma = luma(sky[0])
        for (type in listOf(ParticleType.SPARKS, ParticleType.EMBERS, ParticleType.ENERGY, ParticleType.MAGIC_DUST, ParticleType.LIGHTNING)) {
            var changed = 0
            var white = 0
            var strong = 0
            var warm = 0.0
            var darkest = 0.0
            for (t in 2_000L..5_000L step 500L) {
                val out = composite(frame(config(type), t, pose(cw, chh), cw, chh), sky, cw, chh)
                for (i in out.indices) {
                    val p = out[i]
                    val q = sky[i]
                    // Light only adds: what a glow holds out of the sky it gives back at least as bright.
                    darkest = min(darkest, luma(p) - skyLuma)
                    val d = abs(r(p) - r(q)) + abs(g(p) - g(q)) + abs(b(p) - b(q))
                    if (d < 60) continue
                    changed++
                    if (r(p) >= 250 && g(p) >= 250 && b(p) >= 250) white++
                    // The strokes themselves (not their soft, sky-tinted edges).
                    if (d >= 150) {
                        strong++
                        warm += (r(p) - b(p)).toDouble()
                    }
                }
            }
            assertTrue(changed > 200, "$type: nothing visible on the sky")
            assertTrue(darkest > -2.0, "$type darkens the sky behind it (luma $darkest)")
            val whiteShare = white.toDouble() / changed
            assertTrue(whiteShare < 0.1, "$type burns to white on a bright sky: ${(whiteShare * 100).toInt()} % pure white")
            // Sparks and embers are warm: red clearly above blue, not pink-white.
            if (type == ParticleType.SPARKS || type == ParticleType.EMBERS) {
                assertTrue(strong > 100 && warm / strong > 15.0, "$type lost its warm colour on the sky (red - blue = ${warm / strong})")
            }
        }
    }

    @Test
    fun `glow occlusion is invisible on black`() {
        val black = flat(0, 0, 0)
        for (type in listOf(ParticleType.SPARKS, ParticleType.LIGHTNING, ParticleType.ENERGY)) {
            val f = frame(config(type), 3_000L)
            val layers = ParticleRenderer.renderLayers(f)!!
            val out = composite(f, black)
            // On black, over + add is just the additive light.
            for (y in 0 until layers.height) for (x in 0 until layers.width) {
                val p = layers.additive!![y * layers.width + x]
                val o = out[(layers.top + y) * w + layers.left + x]
                assertTrue(abs(r(p) - r(o)) <= 2 && abs(g(p) - g(o)) <= 2 && abs(b(p) - b(o)) <= 2, "$type: occlusion shows on black")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Lightning
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `lightning strikes at once and never leaves a long gap`() {
        for (seed in listOf(1, 7, 42, 1234, 99_991)) for (prewarm in listOf(false, true)) {
            val cfg = config(ParticleType.LIGHTNING, seed, prewarm)
            var first = -1.0
            var lastOn = 0.0
            var worstGap = 0.0
            var t = 0.0
            while (t < 12.0) {
                var on = false
                ParticleEffects.forEachActiveStrike(cfg, t) { _, _, env -> if (env > 0.15f) on = true }
                if (on) {
                    if (first < 0.0) first = t
                    worstGap = max(worstGap, t - lastOn)
                    lastOn = t
                }
                t += 0.005
            }
            assertTrue(first in 0.0..0.05, "seed $seed prewarm $prewarm: first strike at $first s")
            assertTrue(worstGap <= 0.3, "seed $seed prewarm $prewarm: ${worstGap} s without a bolt")
        }
    }

    @Test
    fun `lightning always shows live electricity at the source`() {
        val cfg = config(ParticleType.LIGHTNING, prewarm = false)
        val dark = flat(30, 34, 40)
        // From the first frame after the start (at the very start a cold emitter has nothing yet).
        for (k in 1 until 90) {
            val ms = k * 1000L / 30L
            val f = frame(cfg, ms)
            assertTrue(f.particleCount >= 1, "frame $k is empty")
            val out = composite(f, dark)
            var lit = 0
            for (i in out.indices) if (g(out[i]) - g(dark[i]) > 40) lit++
            assertTrue(lit >= 6, "frame $k at $ms ms shows no electricity ($lit px)")
        }
    }

    @Test
    fun `lightning channels taper and have no radial tick star`() {
        val cfg = config(ParticleType.LIGHTNING)
        var tapered = 0
        var strikes = 0
        for (t in 3_000L..6_000L step 40L) {
            val f = frame(cfg, t)
            val list = f.prims
            // Core streaks (FINE_ADD) of the channels: the widest start at the source and the far ends are thinner.
            var wMax = 0f
            var wMin = Float.MAX_VALUE
            var n = 0
            var radial = 0
            val p = pose()
            for (i in 0 until list.size) {
                if (list.kind(i) != ParticleDrawList.STREAK || list.layer(i) != ParticleDrawList.FINE_ADD) continue
                val o = i * ParticleDrawList.STRIDE
                val w0 = list.f[o + 8]
                wMax = max(wMax, w0)
                wMin = min(wMin, w0)
                n++
                // A tick star: short isolated streaks pointing straight away from the source, right next to it.
                val x0 = list.f[o + 4] - p.x
                val y0 = list.f[o + 5] - p.y
                val x1 = list.f[o + 6] - p.x
                val y1 = list.f[o + 7] - p.y
                val d0 = sqrt(x0 * x0 + y0 * y0)
                val d1 = sqrt(x1 * x1 + y1 * y1)
                if (d0 > 2f && d1 > d0 && d1 < 0.06f * w && list.f[o + 18] > 0.5f) radial++
            }
            if (n > 60) {
                strikes++
                if (wMin < 0.45f * wMax) tapered++
            }
            assertTrue(radial == 0, "lightning at $t ms draws $radial radial crackle ticks")
        }
        assertTrue(strikes > 20, "too few strikes to judge ($strikes)")
        assertTrue(tapered >= strikes * 0.9, "channels do not taper ($tapered of $strikes)")
    }

    // ---------------------------------------------------------------------------------------------
    // Sparks
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `spark trails bend under gravity and cool towards the tail`() {
        val cfg = config(ParticleType.SPARKS)
        var bend = 0.0
        var trails = 0
        var cooler = 0
        for (t in 2_000L..5_000L step 250L) {
            val list = frame(cfg, t).prims
            var i = 0
            while (i + 3 < list.size) {
                // A spark's trail: SPARK_TRAIL_PTS consecutive FINE_ADD streaks, head first, each ending where the
                // previous one started.
                if (list.kind(i) != ParticleDrawList.STREAK || list.f[i * ParticleDrawList.STRIDE + 18] < 0.5f) { i++; continue }
                val o0 = i * ParticleDrawList.STRIDE
                val o3 = (i + 3) * ParticleDrawList.STRIDE
                val chained = (1..3).all { k ->
                    val a = (i + k - 1) * ParticleDrawList.STRIDE
                    val b = (i + k) * ParticleDrawList.STRIDE
                    list.kind(i + k) == ParticleDrawList.STREAK && abs(list.f[a + 4] - list.f[b + 6]) < 1e-3f && abs(list.f[a + 5] - list.f[b + 7]) < 1e-3f
                }
                if (!chained) { i++; continue }
                // Head segment direction (tail -> head) and tail segment direction.
                val hx = list.f[o0 + 6] - list.f[o0 + 4]
                val hy = list.f[o0 + 7] - list.f[o0 + 5]
                val tx = list.f[o3 + 6] - list.f[o3 + 4]
                val ty = list.f[o3 + 7] - list.f[o3 + 5]
                val hl = sqrt(hx * hx + hy * hy)
                val tl = sqrt(tx * tx + ty * ty)
                if (hl > 0.5f && tl > 0.5f) {
                    bend += (hy / hl - ty / tl).toDouble()
                    trails++
                }
                // Head colour (end of the head segment) is hotter (more blue/green, i.e. whiter) than the tail's start.
                val headHeat = list.f[o0 + 14] + list.f[o0 + 15]
                val tailHeat = list.f[o3 + 11] + list.f[o3 + 12]
                if (headHeat > tailHeat + 0.02f) cooler++
                i += 4
            }
        }
        assertTrue(trails > 100, "too few spark trails ($trails)")
        // y grows downwards: gravity turns the head further down than the tail.
        assertTrue(bend / trails > 0.02, "spark trails are straight (mean bend ${bend / trails})")
        assertTrue(cooler > trails * 0.8, "spark trails do not cool towards the tail ($cooler of $trails)")
    }

    /** Mean on-screen length of the spark trails (all their streaks) on an object tracked at [scale]. */
    private fun meanSparkTrail(scale: Float): Double {
        val cfg = config(ParticleType.SPARKS)
        val p = ParticleEmitterPose(x = w * 0.55f, y = h * 0.55f, scale = scale)
        var length = 0.0
        var heads = 0
        for (t in 2_000L..5_000L step 250L) {
            val list = frame(cfg, t, p).prims
            for (i in 0 until list.size) {
                if (list.kind(i) != ParticleDrawList.STREAK || list.layer(i) != ParticleDrawList.FINE_ADD) continue
                val o = i * ParticleDrawList.STRIDE
                val dx = list.f[o + 6] - list.f[o + 4]
                val dy = list.f[o + 7] - list.f[o + 5]
                length += sqrt(dx * dx + dy * dy).toDouble()
                // Each trail has one normalized streak, its head.
                if (list.f[o + 18] > 0.5f) heads++
            }
        }
        assertTrue(heads > 100, "too few spark trails at scale $scale ($heads)")
        return length / heads
    }

    @Test
    fun `spark trails stop growing on screen on a huge tracked object`() {
        val normal = meanSparkTrail(1f)
        val big = meanSparkTrail(1.5f)
        val huge = meanSparkTrail(3f)
        // Up to scale 1.5 the sparks fly faster on a bigger object and their streaks grow with it...
        assertTrue(big > 1.3 * normal, "spark trails do not grow with the object ($normal -> $big px)")
        // ...beyond it the exposure gets shorter, so the streaks (and the frame's cost) stop growing.
        assertTrue(huge < 1.25 * big, "spark trails keep growing on a huge object ($big -> $huge px)")
    }

    // ---------------------------------------------------------------------------------------------
    // Fire
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `fire leaves the emitter narrow and widens above it`() {
        val p = pose()
        val black = flat(0, 0, 0)
        var rootSum = 0.0
        var bodySum = 0.0
        for (t in 2_000L..4_000L step 250L) {
            val out = composite(frame(config(ParticleType.FIRE), t, p), black)
            fun width(y: Int): Int {
                var a = -1
                var b = -1
                for (x in 0 until w) {
                    val q = out[y * w + x]
                    if (r(q) > 120) { if (a < 0) a = x; b = x }
                }
                return if (a < 0) 0 else b - a + 1
            }
            val u = min(w, h)
            rootSum += width((p.y - 0.02f * u).toInt())
            var body = 0
            for (dy in 6..18) body = max(body, width((p.y - dy * 0.01f * u).toInt()))
            bodySum += body
        }
        assertTrue(bodySum > 0.0, "no flame")
        assertTrue(rootSum < 0.6 * bodySum, "the flame sits on the emitter like a cap (root $rootSum vs body $bodySum)")
    }

    @Test
    fun `fire smoke is light, faint and short lived`() {
        val cfg = config(ParticleType.FIRE)
        val f = frame(cfg, 4_000L)
        val list = f.prims
        var puffs = 0
        for (i in 0 until list.size) {
            if (list.kind(i) != ParticleDrawList.PUFF) continue
            val o = i * ParticleDrawList.STRIDE
            val lum = 0.3f * list.f[o + 7] + 0.59f * list.f[o + 8] + 0.11f * list.f[o + 9]
            assertTrue(lum >= 0.4f, "fire smoke is dark ($lum)")
            assertTrue(list.f[o + 10] <= 0.06f, "fire smoke is too opaque (${list.f[o + 10]})")
            puffs++
        }
        assertTrue(puffs in 1..30, "$puffs smoke puffs: fire smoke should be a few short-lived puffs")
    }

    // ---------------------------------------------------------------------------------------------
    // Confetti
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `confetti is shaded by its flip, glints and blurs with speed`() {
        val cfg = config(ParticleType.CONFETTI)
        // A 1080 x 1920 export (the blur is a length in pixels: the distance covered while the shutter is open).
        val list = frame(cfg, 900L, pose(1080, 1920), 1080, 1920).prims
        val lums = ArrayList<Float>()
        var glints = 0
        var blurred = 0
        var n = 0
        for (i in 0 until list.size) {
            if (list.kind(i) != ParticleDrawList.RECT) continue
            val o = i * ParticleDrawList.STRIDE
            val cr = list.f[o + 8]; val cg = list.f[o + 9]; val cb = list.f[o + 10]
            lums.add(0.3f * cr + 0.59f * cg + 0.11f * cb)
            if (min(cr, min(cg, cb)) > 0.8f) glints++
            if (sqrt(list.f[o + 14] * list.f[o + 14] + list.f[o + 15] * list.f[o + 15]) > 2f) blurred++
            n++
        }
        assertTrue(n > 40, "too few confetti pieces ($n)")
        val mean = lums.average()
        val sd = sqrt(lums.sumOf { (it - mean) * (it - mean) } / n)
        assertTrue(sd > 0.12, "confetti is flat (brightness spread $sd)")
        assertTrue(glints >= 1, "no confetti glints")
        assertTrue(blurred > n / 4, "confetti is not motion-blurred ($blurred of $n)")
    }
}
