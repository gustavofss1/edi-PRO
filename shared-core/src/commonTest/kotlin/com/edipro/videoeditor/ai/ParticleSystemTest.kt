package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleLightConfig
import com.edipro.videoeditor.model.ParticleType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class ParticleSystemTest {

    private val w = 270
    private val h = 480
    private val types = ParticleType.entries

    private fun config(type: ParticleType, seed: Int = 7, prewarm: Boolean = true) =
        ParticleEmitterConfig(type = type, seed = seed, prewarm = prewarm)

    /** A little right of centre, like a raised hand. */
    private fun pose(cw: Int = w, ch: Int = h, scale: Float = 1f) =
        ParticleEmitterPose(x = cw * 0.55f, y = ch * 0.5f, scale = scale)

    private fun frame(
        cfg: ParticleEmitterConfig,
        localMs: Long,
        cw: Int = w,
        ch: Int = h,
        origin: Long = 0L,
        pose: ParticleEmitterPose = pose(cw, ch)
    ): ParticleFrame = ParticleSystem.simulate(cfg, localMs, origin, cw, ch) { pose }

    /** Opaque and textured, so both additive glow and normal-blended particles change it. */
    private fun background(cw: Int, ch: Int): IntArray = IntArray(cw * ch) { i ->
        val x = i % cw
        val y = i / cw
        val r = 40 + (x * 90) / cw
        val g = 50 + (y * 80) / ch
        val b = 70 + ((x xor y) and 31)
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun composite(f: ParticleFrame, cw: Int = w, ch: Int = h, bg: IntArray = background(cw, ch), opacity: Float = 1f): IntArray {
        val px = bg.copyOf()
        ParticleRenderer.compositeInto(f, px, cw, ch, opacity)
        return px
    }

    private fun channelSum(px: IntArray): Long {
        var s = 0L
        for (p in px) s += ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
        return s
    }

    // ---------------------------------------------------------------------------------------------
    // Time and determinism
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `sim clock is trim start plus local time plus the emitter offset`() {
        val item = OverlayItem(
            type = OverlayType.PARTICLES,
            displayName = "Fogo",
            startMs = 2_000L,
            sourceDurationMs = 600_000L,
            trimStartMs = 1_500L,
            trimEndMs = 6_500L,
            particles = ParticleEmitterConfig(type = ParticleType.FIRE, timeOffsetMs = 250L)
        )
        assertEquals(1_500L + 400L + 250L, ParticleSystem.simTimeMs(item, 400L))
        assertEquals(1_900L, ParticleSystem.simTimeMs(item.copy(particles = null), 400L))
    }

    @Test
    fun `same inputs give identical pixels for every type`() {
        val bg = background(w, h)
        for (type in types) {
            val cfg = config(type)
            val a = composite(frame(cfg, 3_200L), bg = bg)
            val b = composite(frame(cfg.copy(), 3_200L), bg = bg)
            assertContentEquals(a, b, "$type: two renders of the same instant differ")
            assertFalse(a.contentEquals(bg), "$type draws nothing at its default settings")

            val la = assertNotNull(ParticleRenderer.renderLayers(frame(cfg, 3_200L)), "$type has no layers")
            val lb = assertNotNull(ParticleRenderer.renderLayers(frame(cfg, 3_200L)))
            assertEquals(listOf(la.left, la.top, la.width, la.height), listOf(lb.left, lb.top, lb.width, lb.height))
            assertContentEquals(la.normal, lb.normal, "$type normal layer")
            assertContentEquals(la.additive, lb.additive, "$type additive layer")

            val otherSeed = composite(frame(cfg.copy(seed = 8), 3_200L), bg = bg)
            assertFalse(a.contentEquals(otherSeed), "$type: the seed must change the particles")
        }
    }

    @Test
    fun `any instant can be rendered in any order`() {
        val times = longArrayOf(0L, 450L, 1_337L, 2_900L, 5_000L, 12_345L)
        val bg = background(w, h)
        for (type in types) {
            val cfg = config(type)
            val forward = times.map { composite(frame(cfg, it), bg = bg) }
            val backward = times.reversed().map { composite(frame(cfg, it), bg = bg) }.reversed()
            for (i in intArrayOf(3, 0, 5, 1, 4, 2)) {
                // Unrelated renders in between (other emitters, other sizes) must not leak into this one.
                ParticleRenderer.renderLayers(frame(config(types[(i + 3) % types.size], seed = i), times[i] + 7L, 160, 90))
                assertContentEquals(forward[i], composite(frame(cfg, times[i]), bg = bg), "$type shuffled at ${times[i]} ms")
            }
            for (i in times.indices) assertContentEquals(forward[i], backward[i], "$type backwards at ${times[i]} ms")
        }
    }

    @Test
    fun `prewarm starts full, a cold start builds up, and both agree once every particle was reborn`() {
        val bg = background(w, h)
        for (type in types) {
            val warm = config(type, prewarm = true)
            val cold = config(type, prewarm = false)
            assertFalse(frame(warm, 0L).isEmpty(), "$type: a prewarmed emitter is already running at time 0")
            assertTrue(frame(cold, 0L).isEmpty(), "$type: a cold emitter has nothing at time 0")
            assertTrue(frame(cold, 500L, origin = -2_000L).isEmpty(), "$type: nothing exists before a cold start")
            assertEquals(0f, ParticleSystem.lightAt(cold, 0L, 0L, pose(), w, h)?.intensity ?: 0f, "$type light at a cold start")
            assertContentEquals(
                composite(frame(warm, 12_000L), bg = bg),
                composite(frame(cold, 12_000L), bg = bg),
                "$type: warm and cold emitters must match after the warm-up"
            )
        }
        val streams = listOf(
            ParticleType.SMOKE, ParticleType.FIRE, ParticleType.SPARKS, ParticleType.MAGIC_DUST,
            ParticleType.EMBERS, ParticleType.SNOW, ParticleType.BUBBLES
        )
        for (type in streams) {
            val warmCount = frame(config(type, prewarm = true), 300L).particleCount
            val coldEarly = frame(config(type, prewarm = false), 300L).particleCount
            val coldLater = frame(config(type, prewarm = false), 2_000L).particleCount
            assertTrue(coldEarly in 1 until warmCount, "$type: $coldEarly cold vs $warmCount warm particles at 0.3 s")
            assertTrue(coldLater > coldEarly, "$type: a cold emitter must keep filling up ($coldEarly -> $coldLater)")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Bounds, layers, blending
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `dirty bounds hold every changed pixel and nothing outside them is touched`() {
        val opaque = background(w, h)
        val clear = IntArray(w * h)
        val poses = listOf(
            pose(),
            ParticleEmitterPose(-0.05f * w, 0.5f * h),
            ParticleEmitterPose(1.02f * w, 0.97f * h, scale = 1.6f),
            ParticleEmitterPose(0.5f * w, -0.15f * h, rotationDeg = 180f)
        )
        for (type in types) for (p in poses) for (t in longArrayOf(700L, 3_200L, 5_150L)) {
            val f = frame(config(type), t, pose = p)
            assertTrue(f.left >= 0 && f.top >= 0 && f.right <= w && f.bottom <= h, "$type bounds leave the canvas")
            if (f.isEmpty()) continue
            assertTrue(f.right > f.left && f.bottom > f.top, "$type has empty bounds but is not empty")
            for (bg in listOf(opaque, clear)) {
                val out = composite(f, bg = bg)
                for (i in out.indices) {
                    if (out[i] == bg[i]) continue
                    val x = i % w
                    val y = i / w
                    assertTrue(
                        x >= f.left && x < f.right && y >= f.top && y < f.bottom,
                        "$type at $t ms changed ($x, $y) outside [${f.left}, ${f.top}, ${f.right}, ${f.bottom})"
                    )
                }
            }
        }
        // Compact effects keep a tight box, so only a small part of the frame is processed. Fire carries a
        // smoke column, rising embers and a wide glow above its flame, so on this small frame its box is taller.
        for (type in listOf(ParticleType.FIRE, ParticleType.ENERGY, ParticleType.SPARKS, ParticleType.BUBBLES)) {
            val f = frame(config(type), 3_200L)
            val area = (f.right - f.left).toLong() * (f.bottom - f.top)
            val limit = if (type == ParticleType.FIRE) 0.6 else 0.5
            assertTrue(area < w.toLong() * h * limit, "$type bounds cover $area of ${w * h} px")
        }
    }

    @Test
    fun `gpu layers look the same as the in-place composite`() {
        val bg = background(w, h)
        for (type in types) {
            val f = frame(config(type), 3_200L)
            val layers = assertNotNull(ParticleRenderer.renderLayers(f), "$type has no layers")
            assertEquals(listOf(f.left, f.top, f.right - f.left, f.bottom - f.top), listOf(layers.left, layers.top, layers.width, layers.height))
            if (type.glows) assertNotNull(layers.additive, "$type glows, so it needs an additive layer")
            else assertNull(layers.additive, "$type must not add light")
            if (!type.glows) assertNotNull(layers.normal, "$type needs a normal layer")
            layers.additive?.forEach { assertEquals(0xFF, it ushr 24, "$type: the additive layer must be opaque") }

            // SrcOver the normal layer, then Plus the additive one, like a GPU would.
            val gpu = bg.copyOf()
            for (y in 0 until layers.height) for (x in 0 until layers.width) {
                val li = y * layers.width + x
                val di = (layers.top + y) * w + layers.left + x
                var r = ((gpu[di] shr 16) and 0xFF).toFloat()
                var g = ((gpu[di] shr 8) and 0xFF).toFloat()
                var b = (gpu[di] and 0xFF).toFloat()
                layers.normal?.get(li)?.let { n ->
                    val a = (n ushr 24) / 255f
                    r = ((n shr 16) and 0xFF) * a + r * (1f - a)
                    g = ((n shr 8) and 0xFF) * a + g * (1f - a)
                    b = (n and 0xFF) * a + b * (1f - a)
                }
                layers.additive?.get(li)?.let { p ->
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                }
                fun c(v: Float) = (v + 0.5f).toInt().coerceIn(0, 255)
                gpu[di] = (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
            }
            val cpu = composite(f, bg = bg)
            var worst = 0
            var total = 0L
            for (i in cpu.indices) for (s in intArrayOf(16, 8, 0)) {
                val d = abs(((cpu[i] shr s) and 0xFF) - ((gpu[i] shr s) and 0xFF))
                worst = max(worst, d)
                total += d
            }
            assertTrue(worst <= 5, "$type: GPU layers differ from the composite by up to $worst levels")
            assertTrue(total.toDouble() / (cpu.size * 3) < 0.3, "$type: mean layer difference too large")
        }
    }

    @Test
    fun `layer opacity and pose opacity scale the particles`() {
        val black = IntArray(w * h) { -0x1000000 }
        for (type in listOf(ParticleType.FIRE, ParticleType.ENERGY, ParticleType.SMOKE, ParticleType.CONFETTI, ParticleType.SNOW)) {
            val f = frame(config(type), 3_200L)
            val full = channelSum(composite(f, bg = black))
            val half = composite(f, bg = black, opacity = 0.5f)
            val ratio = channelSum(half).toDouble() / full
            assertTrue(ratio in 0.44..0.56, "$type: half opacity kept $ratio of the light")
            assertContentEquals(half, composite(frame(config(type), 3_200L, pose = pose().copy(opacity = 0.5f)), bg = black), type.name)
        }
    }

    @Test
    fun `gpu layers can be rendered into the previous layers' arrays`() {
        for (type in types) {
            val first = assertNotNull(ParticleRenderer.renderLayers(frame(config(type), 3_200L)), "$type has no layers")
            // A smaller, later frame reuses the bigger arrays; its pixels match a fresh render.
            val next = frame(config(type), 3_233L, pose = pose().copy(scale = 0.7f))
            val fresh = assertNotNull(ParticleRenderer.renderLayers(next))
            val reused = assertNotNull(ParticleRenderer.renderLayers(next, reuse = first))
            val n = fresh.width * fresh.height
            assertEquals(listOf(fresh.left, fresh.top, fresh.width, fresh.height), listOf(reused.left, reused.top, reused.width, reused.height))
            for ((a, b, old) in listOf(Triple(fresh.normal, reused.normal, first.normal), Triple(fresh.additive, reused.additive, first.additive))) {
                if (a == null) {
                    assertNull(b, "$type has a layer it did not draw")
                    continue
                }
                val got = assertNotNull(b, "$type lost a layer")
                assertContentEquals(a, got.copyOf(n), "$type: reused layers differ from a fresh render")
                if (old != null && old.size >= n) assertTrue(got === old, "$type: an array big enough was not reused")
            }
        }
    }

    @Test
    fun `snow from a centred emitter fills a portrait frame evenly`() {
        val cw = 270
        val ch = 480
        val bg = background(cw, ch)
        val rows = IntArray(10)
        val cols = IntArray(3)
        for (t in longArrayOf(6_000L, 9_000L, 12_000L)) {
            val f = ParticleSystem.simulate(config(ParticleType.SNOW), t, 0L, cw, ch) { ParticleEmitterPose(cw * 0.5f, ch * 0.5f) }
            val out = composite(f, cw, ch, bg)
            for (i in out.indices) if (out[i] != bg[i]) {
                rows[(i / cw) * 10 / ch]++
                cols[(i % cw) * 3 / cw]++
            }
        }
        val rowMean = rows.average()
        for ((k, n) in rows.withIndex()) assertTrue(n > 0.6 * rowMean, "band ${k + 1} of 10 (from the top) has $n changed pixels, mean $rowMean")
        val colMean = cols.average()
        for ((k, n) in cols.withIndex()) assertTrue(n > 0.8 * colMean, "column ${k + 1} of 3 has $n changed pixels, mean $colMean")
    }

    @Test
    fun `smoke puffs stay see-through and grow to three and a half times their birth size`() {
        assertEquals(1f, ParticleMatterFx.smokeGrow(0f), 1e-6f)
        assertEquals(3.5f, ParticleMatterFx.smokeGrow(1f), 1e-5f)
        val mean = ParticleSmokeSprites.sprites.mean
        val normal = config(ParticleType.SMOKE)
        val strongest = config(ParticleType.SMOKE).copy(amount = 3f, lifetime = 3f, intensity = 2f)
        for (cfg in listOf(normal, strongest)) {
            var densest = 0f
            for (t in longArrayOf(3_000L, 7_000L, 15_000L)) {
                val list = frame(cfg, t).prims
                for (i in 0 until list.size) {
                    if (list.kind(i) != ParticleDrawList.PUFF) continue
                    val alpha = list.f[i * ParticleDrawList.STRIDE + 10]
                    assertTrue(alpha <= ParticleMatterFx.SMOKE_MAX_ALPHA + 1e-6f, "a smoke puff's densest texel has alpha $alpha")
                    densest = max(densest, alpha * mean[list.variant(i)])
                }
            }
            // A puff's overall opacity (alpha times its sprite's mean density).
            if (cfg === normal) assertTrue(densest in 0.08f..0.18f, "smoke puff opacity up to $densest at the default intensity")
            else assertTrue(densest <= ParticleMatterFx.SMOKE_MAX_ALPHA * mean.max(), "smoke puff opacity up to $densest")
        }
    }

    @Test
    fun `hidden, transparent or zero-intensity emitters draw nothing`() {
        val bg = background(w, h)
        for (type in types) {
            assertTrue(frame(config(type), 3_200L, pose = pose().copy(visible = false)).isEmpty(), "$type hidden")
            assertTrue(frame(config(type), 3_200L, pose = pose().copy(opacity = 0f)).isEmpty(), "$type transparent")
            assertTrue(frame(config(type).copy(intensity = 0f), 3_200L).isEmpty(), "$type zero intensity")
            assertTrue(ParticleSystem.simulate(config(type), 3_200L, 0L, 0, 0) { pose() }.isEmpty(), "$type on an empty canvas")
            val f = frame(config(type), 3_200L)
            assertContentEquals(bg, composite(f, bg = bg, opacity = 0f), "$type at opacity 0")
            assertNull(ParticleRenderer.renderLayers(f, opacity = 0f), "$type layers at opacity 0")
            // A destination smaller than the frame's canvas is clipped, never overrun.
            val small = IntArray(100 * 60)
            ParticleRenderer.compositeInto(f, small, 100, 60)
            ParticleRenderer.compositeInto(f, IntArray(10), 100, 60)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Robustness
    // ---------------------------------------------------------------------------------------------

    private fun assertFrameIsSane(f: ParticleFrame, cw: Int, ch: Int, what: String) {
        assertTrue(f.particleCount >= 0, what)
        assertTrue(f.left in 0..cw && f.right in 0..cw && f.top in 0..ch && f.bottom in 0..ch, "$what: bounds outside the canvas")
        val data = f.prims.f
        for (k in 0 until f.prims.size * ParticleDrawList.STRIDE) assertTrue(data[k].isFinite(), "$what: primitive value $k is ${data[k]}")
        if (f.isEmpty()) return
        ParticleComposer(f, f.left, f.top, f.right, f.bottom).run { y, x0, x1, n, g ->
            assertTrue(y in f.top until f.bottom && x0 >= 0 && x1 <= f.right - f.left, "$what: row outside the bounds")
            if (n != null) for (k in x0 * 4 until x1 * 4) assertTrue(n[k].isFinite() && n[k] >= 0f && n[k] <= 1.0001f, "$what: normal $k = ${n[k]}")
            if (g != null) for (k in x0 * 3 until x1 * 3) assertTrue(g[k].isFinite() && g[k] >= 0f && g[k] <= 1.0001f, "$what: glow $k = ${g[k]}")
        }
    }

    @Test
    fun `hostile inputs never produce NaN, infinities or out-of-canvas output`() {
        val nan = Float.NaN
        val inf = Float.POSITIVE_INFINITY
        val configs = listOf(
            ParticleEmitterConfig(type = ParticleType.FIRE, amount = nan, size = inf, speed = -4f, lifetime = nan, turbulence = -inf),
            ParticleEmitterConfig(type = ParticleType.LIGHTNING, spreadDeg = nan, directionDeg = inf, emitterRadius = 40f, intensity = 50f),
            ParticleEmitterConfig(type = ParticleType.SMOKE, size = 1e30f, gravity = nan, speed = 1e-9f),
            ParticleEmitterConfig(type = ParticleType.ENERGY, amount = 1e9f, lifetime = 1e-9f, timeOffsetMs = Long.MIN_VALUE),
            ParticleEmitterConfig(type = ParticleType.SNOW, emitterRadius = nan, size = -1f),
            ParticleEmitterConfig(
                type = ParticleType.BUBBLES,
                light = ParticleLightConfig(enabled = true, intensity = nan, radius = inf, flicker = nan)
            )
        ) + types.map {
            config(it).copy(amount = 3f, size = 3f, speed = 3f, lifetime = 3f, turbulence = 3f, gravity = 3f, intensity = 2f)
        }
        val poses: List<(Long) -> ParticleEmitterPose> = listOf(
            { ParticleEmitterPose(20f, 30f, scale = 0f) },
            { ParticleEmitterPose(20f, 30f, scale = 1e6f, rotationDeg = 1e9f) },
            { ms -> if (ms < 0) ParticleEmitterPose(nan, nan) else ParticleEmitterPose(20f, 30f) },
            { ms -> ParticleEmitterPose(20f + ms * 10f, 30f, scale = if (ms % 2L == 0L) inf else 1f) },
            { ParticleEmitterPose(1e12f, -1e12f) }
        )
        val times = longArrayOf(-5_000L, 0L, 2_500L, 86_400_000L, 100_000_000_000L, Long.MAX_VALUE, Long.MIN_VALUE)
        val canvases = listOf(1 to 1, 3 to 2, 64 to 36)
        for (cfg in configs) for ((pi, poseFn) in poses.withIndex()) for (t in times) {
            for ((cw, ch) in canvases) {
                val what = "${cfg.type} pose#$pi t=$t ${cw}x$ch"
                val f = ParticleSystem.simulate(cfg, t, 1_000L, cw, ch, poseFn)
                assertFrameIsSane(f, cw, ch, what)
                val px = IntArray(cw * ch)
                ParticleRenderer.compositeInto(f, px, cw, ch)
                ParticleRenderer.renderLayers(f)
                ParticleSystem.lightAt(cfg, t, 1_000L, poseFn(t), cw, ch)?.let { l ->
                    assertTrue(l.x.isFinite() && l.y.isFinite() && l.radiusPx.isFinite() && l.intensity.isFinite(), "$what: light $l")
                    assertTrue(l.intensity >= 0f && l.radiusPx >= 1f, "$what: light $l")
                }
            }
        }
        // Full-size frames at the extreme settings.
        for ((i, cfg) in configs.withIndex()) {
            val t = if (i % 2 == 0) 2_500L else 86_400_000L
            val f = ParticleSystem.simulate(cfg, t, 0L, w, h) { pose().copy(scale = 3f) }
            assertFrameIsSane(f, w, h, "${cfg.type} at $t ms, scale 3")
        }
    }

    @Test
    fun `live particles stay within the budget at maximum settings`() {
        for (type in types) {
            val cfg = config(type).copy(amount = 3f, lifetime = 3f)
            var most = 0
            for (t in 5_000L..30_000L step 1_250L) most = max(most, frame(cfg, t).particleCount)
            assertTrue(most <= ParticleTuning.MAX_LIVE, "$type: $most live particles")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Emitter pose
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `local-space effects use only the current pose, world-space particles keep their birth position`() {
        val moving: (Long) -> ParticleEmitterPose = { ms -> ParticleEmitterPose(w * 0.2f + ms * 0.05f, h * 0.55f) }
        val t = 3_000L
        val here = moving(t)
        val bg = background(w, h)
        for (type in listOf(ParticleType.ENERGY, ParticleType.LIGHTNING)) {
            val a = composite(ParticleSystem.simulate(config(type), t, 0L, w, h, moving), bg = bg)
            val b = composite(ParticleSystem.simulate(config(type), t, 0L, w, h) { here }, bg = bg)
            assertContentEquals(a, b, "$type follows the emitter rigidly")
        }
        for (type in types.filter { it != ParticleType.ENERGY && it != ParticleType.LIGHTNING }) {
            val a = composite(ParticleSystem.simulate(config(type), t, 0L, w, h, moving), bg = bg)
            val b = composite(ParticleSystem.simulate(config(type), t, 0L, w, h) { here }, bg = bg)
            assertFalse(a.contentEquals(b), "$type must leave a trail where the emitter was")
        }
        // The trail lies behind the motion: an emitter moving right leaves its smoke and embers on the left.
        for (type in listOf(ParticleType.SMOKE, ParticleType.EMBERS)) {
            val out = composite(ParticleSystem.simulate(config(type), t, 0L, w, h, moving), bg = bg)
            var sx = 0.0
            var sw = 0.0
            for (i in out.indices) {
                val d = abs((out[i] and 0xFF) - (bg[i] and 0xFF)) + abs(((out[i] shr 8) and 0xFF) - ((bg[i] shr 8) and 0xFF)) +
                    abs(((out[i] shr 16) and 0xFF) - ((bg[i] shr 16) and 0xFF))
                sx += d * (i % w).toDouble()
                sw += d
            }
            assertTrue(sw > 0.0)
            assertTrue(sx / sw < here.x - 10f, "$type centroid ${sx / sw} should trail behind x=${here.x}")
        }
    }

    @Test
    fun `the pose callback is sampled on a coarse time grid`() {
        for (type in types) for (lifetime in floatArrayOf(1f, 3f)) {
            val asked = ArrayList<Long>()
            ParticleSystem.simulate(config(type).copy(lifetime = lifetime), 4_000L, 1_234L, w, h) { ms -> asked += ms; pose() }
            assertEquals(4_000L, asked.first(), "$type: the current pose comes first")
            val births = asked.drop(1)
            assertEquals(births.size, births.toSet().size, "$type: a grid pose was fetched twice")
            assertTrue(asked.size <= 320, "$type (lifetime $lifetime) asked for ${asked.size} poses")
        }
        // Short-lived trails are sampled every 10 ms on the absolute sim clock (the same instants for both
        // halves of a split emitter), including item-local times before the layer starts when prewarmed.
        val asked = ArrayList<Long>()
        ParticleSystem.simulate(config(ParticleType.FIRE), 500L, 1_234L, w, h) { ms -> asked += ms; pose() }
        val births = asked.drop(1)
        assertTrue(births.size > 50)
        for (ms in births) assertEquals(0L, (ms + 1_234L).mod(10L), "birth pose at local $ms ms is off the 10 ms sim grid")
        assertTrue(births.any { it < 0L }, "prewarmed particles were born before the layer started")
    }

    @Test
    fun `recent births of long trails read the pose on the 10 ms grid, and the whole trail stays cheap`() {
        val origin = 1_234L
        val sim = 20_000L
        val from = sim - 12_000L
        val asked = ArrayList<Long>()
        val curve: (Long) -> ParticleEmitterPose = { ms -> asked += ms; ParticleEmitterPose(ms * ms * 1e-4f, 0f) }
        val out = ParticlePoseSample()
        // The last 1.6 s: a pose between two instants 10 ms apart on the absolute sim clock.
        for (t in ((sim - 1_595L)..sim step 10L) + ((sim - 1_598L)..sim step 10L)) {
            asked.clear()
            ParticlePoseCache(origin, sim, from, sim, curve).at(t / 1000.0, out)
            val k = t.floorDiv(10L) * 10L
            assertEquals(listOf(k - origin, k + 10L - origin), asked.sorted(), "pose of a birth at sim $t ms")
        }
        // Older births use a coarser grid, and a whole 12 s trail asks for fewer than ~300 poses.
        asked.clear()
        val cache = ParticlePoseCache(origin, sim, from, sim, curve)
        var t = from
        while (t <= sim) {
            cache.at(t / 1000.0, out)
            val exact = (t - origin).toFloat().let { it * it * 1e-4f }
            assertEquals(exact, out.x, 1f, "interpolated pose at sim $t ms")
            t += 3L
        }
        assertEquals(asked.size, asked.toSet().size, "a grid pose was fetched twice")
        assertTrue(asked.size <= 300, "${asked.size} poses for a 12 s trail")
        assertEquals(asked.size, cache.calls)
    }

    // ---------------------------------------------------------------------------------------------
    // Light
    // ---------------------------------------------------------------------------------------------

    private fun lightSeries(cfg: ParticleEmitterConfig, from: Long, to: Long, step: Long): FloatArray {
        val n = ((to - from) / step).toInt()
        return FloatArray(n) { i -> ParticleSystem.lightAt(cfg, from + i * step, 0L, pose(), w, h)!!.intensity }
    }

    @Test
    fun `light is off when the emitter has no light`() {
        for (type in types) {
            val cfg = config(type)
            assertNull(ParticleSystem.lightAt(cfg.copy(light = cfg.light.copy(enabled = false)), 1_000L, 0L, pose(), w, h), type.name)
            assertEquals(type.defaultLightOn, ParticleSystem.lightAt(cfg, 1_000L, 0L, pose(), w, h) != null, type.name)
        }
    }

    @Test
    fun `fire light flickers without going out`() {
        val cfg = config(ParticleType.FIRE)
        val s = lightSeries(cfg, 2_000L, 8_000L, 33L)
        val mean = s.average().toFloat()
        assertTrue(s.min() > 0.25f * mean, "fire light almost went out: ${s.min()} (mean $mean)")
        assertTrue(s.max() > 1.12f * mean && s.min() < 0.88f * mean, "fire light is too steady: ${s.min()}..${s.max()} (mean $mean)")
        var moves = 0
        for (i in 1 until s.size) if (abs(s[i] - s[i - 1]) > 0.02f * mean) moves++
        assertTrue(moves > s.size / 2, "fire light should change almost every frame ($moves of ${s.size})")
    }

    @Test
    fun `lightning light flashes with the bolts and goes dark between strikes`() {
        val cfg = config(ParticleType.LIGHTNING)
        val from = 2_000L
        val step = 8L
        val s = lightSeries(cfg, from, 14_000L, step)
        val peak = s.max()
        assertTrue(peak >= cfg.light.intensity, "strongest flash only $peak")
        // Strikes come at least every few tenths of a second (the bolt is on screen most of the time), but the
        // light still drops to dark between the bursts.
        val dark = s.count { it < 0.02f * peak }
        assertTrue(dark > s.size / 20, "lightning should have dark gaps ($dark of ${s.size} samples)")
        var flashes = 0
        var lit = false
        for (v in s) {
            if (!lit && v > 0.5f * peak) { flashes++; lit = true } else if (lit && v < 0.05f * peak) lit = false
        }
        assertTrue(flashes >= 8, "only $flashes separate flashes in 12 s")
        // In sync with the picture: no bolt is drawn while the light is dark, and strong light means bolts.
        for (i in s.indices step 3) {
            val f = frame(cfg, from + i * step)
            if (s[i] < 1e-3f) assertTrue(f.particleCount <= 1, "bolts drawn while the light is dark at ${from + i * step} ms")
            if (s[i] > 0.5f * peak) assertTrue(f.particleCount > 1, "bright light without bolts at ${from + i * step} ms")
        }
    }

    @Test
    fun `energy light pulses smoothly`() {
        val s = lightSeries(config(ParticleType.ENERGY), 2_000L, 6_000L, 20L)
        val mean = s.average().toFloat()
        assertTrue(s.min() > 0.5f * mean, "energy light dips too deep: ${s.min()} (mean $mean)")
        assertTrue(s.max() > 1.2f * s.min(), "energy light does not pulse: ${s.min()}..${s.max()}")
        for (i in 1 until s.size) assertTrue(abs(s[i] - s[i - 1]) < 0.1f * mean, "energy pulse jumps at sample $i")
    }

    @Test
    fun `light sits at the emitter and honours its settings and the pose`() {
        val cfg = config(ParticleType.ENERGY).copy(
            light = ParticleLightConfig(enabled = true, intensity = 1.5f, radius = 0.5f, colorArgb = 0xFFFF0000L, flicker = 0f)
        )
        val p = ParticleEmitterPose(100f, 200f, scale = 2f)
        val l = assertNotNull(ParticleSystem.lightAt(cfg, 3_000L, 0L, p, 1080, 1920))
        assertEquals(100f, l.x, 1e-3f)
        assertEquals(200f, l.y, 1e-3f)
        assertEquals(0xFFFF0000L, l.colorArgb)
        assertEquals(1.5f, l.intensity, 1e-4f)
        // The reach is a fraction of the canvas short side (1080 here), like the particle sizes.
        assertEquals(0.5f * 1080f * 2f, l.radiusPx, 0.01f)
        assertEquals(cfg.colorArgb, ParticleSystem.lightAt(cfg.copy(light = cfg.light.copy(colorArgb = null)), 3_000L, 0L, p, 1080, 1920)?.colorArgb)
        assertEquals(0f, ParticleSystem.lightAt(cfg, 3_000L, 0L, p.copy(visible = false), 1080, 1920)?.intensity)
        assertEquals(0.75f, ParticleSystem.lightAt(cfg, 3_000L, 0L, p.copy(opacity = 0.5f), 1080, 1920)!!.intensity, 1e-4f)
        // The fire light sits in the flame body, above the burner.
        val fire = assertNotNull(ParticleSystem.lightAt(config(ParticleType.FIRE), 3_000L, 0L, p, 1080, 1920))
        assertTrue(fire.y < p.y && abs(fire.x - p.x) < 1f, "fire light at (${fire.x}, ${fire.y})")
    }

    @Test
    fun `light comes from a glowing body the size of the effect`() {
        val p = ParticleEmitterPose(300f, 900f, scale = 1f)
        for (type in types.filter { it.defaultLightOn }) {
            val cfg = config(type)
            val l = assertNotNull(ParticleSystem.lightAt(cfg, 3_000L, 0L, p, 1080, 1920))
            // The body starts at the emitter (a flame's root, the point a bolt leaves from) and is smaller than the reach.
            assertEquals(300f, l.anchorX, 1e-3f, "$type body anchor")
            assertEquals(900f, l.anchorY, 1e-3f, "$type body anchor")
            assertTrue(l.coreRadiusPx > 0.04f * 1080f && l.coreRadiusPx < 0.2f * 1080f, "$type body radius ${l.coreRadiusPx}")
            assertTrue(l.coreRadiusPx < 0.5f * l.radiusPx, "$type body ${l.coreRadiusPx} vs reach ${l.radiusPx}")
            // It follows the pose scale (a small hand far from the camera: a small flame, a small pool of light) and
            // the canvas short side, like every particle size.
            val half = assertNotNull(ParticleSystem.lightAt(cfg, 3_000L, 0L, p.copy(scale = 0.5f), 1080, 1920))
            assertEquals(0.5f * l.coreRadiusPx, half.coreRadiusPx, 1e-3f * l.coreRadiusPx, "$type body at half scale")
            val wide = assertNotNull(ParticleSystem.lightAt(cfg, 3_000L, 0L, p, 1920, 1080))
            assertEquals(l.coreRadiusPx, wide.coreRadiusPx, 1e-3f * l.coreRadiusPx, "$type body in 16:9")
            val small = assertNotNull(ParticleSystem.lightAt(cfg, 3_000L, 0L, p, 540, 960))
            assertEquals(0.5f * l.coreRadiusPx, small.coreRadiusPx, 1e-3f * l.coreRadiusPx, "$type body on a smaller canvas")
            // Bigger particles make a bigger body.
            val big = assertNotNull(ParticleSystem.lightAt(cfg.copy(size = 2f), 3_000L, 0L, p, 1080, 1920))
            assertTrue(big.coreRadiusPx > 1.2f * l.coreRadiusPx, "$type body with size 2: ${big.coreRadiusPx} vs ${l.coreRadiusPx}")
            // The glow drawn around the effect keeps its own intensity; only the light on the scene takes the body gain.
            assertTrue(l.nearGain >= 1f, "$type near gain ${l.nearGain}")
        }
        // A flame runs from its root up to the light; an energy ball is round.
        val fire = assertNotNull(ParticleSystem.lightAt(config(ParticleType.FIRE), 3_000L, 0L, p, 1080, 1920))
        assertTrue(fire.y < fire.anchorY - 0.1f * 1080f, "flame body from ${fire.anchorY} up to ${fire.y}")
        assertEquals(0.08f * 1080f, fire.coreRadiusPx, 0.005f * 1080f, "flame body radius")
        val energy = assertNotNull(ParticleSystem.lightAt(config(ParticleType.ENERGY), 3_000L, 0L, p, 1080, 1920))
        assertEquals(energy.x, energy.anchorX, 1e-3f)
        assertEquals(energy.y, energy.anchorY, 1e-3f)
        assertTrue(energy.nearGain > 1f && energy.coreRadiusPx > fire.coreRadiusPx, "the energy ball is a big bright body")
        // White-hot bodies (sparks, the bolt's channel) and clouds of glowing specks light the hand next to them more
        // than their glow says; a flame as its intensity says.
        for (type in listOf(ParticleType.SPARKS, ParticleType.LIGHTNING, ParticleType.EMBERS, ParticleType.MAGIC_DUST)) {
            val l = assertNotNull(ParticleSystem.lightAt(config(type), 3_000L, 0L, p, 1080, 1920))
            assertTrue(l.nearGain > 1f, "$type near gain ${l.nearGain}")
        }
        assertEquals(1f, fire.nearGain)
    }

    @Test
    fun `light dims with the emitter intensity and goes out with the particles`() {
        for (type in types.filter { it.defaultLightOn }) {
            val cfg = config(type)
            for (t in longArrayOf(2_400L, 3_000L, 4_321L)) {
                val full = assertNotNull(ParticleSystem.lightAt(cfg, t, 0L, pose(), w, h)).intensity
                val half = assertNotNull(ParticleSystem.lightAt(cfg.copy(intensity = 0.5f), t, 0L, pose(), w, h)).intensity
                val strong = assertNotNull(ParticleSystem.lightAt(cfg.copy(intensity = 2f), t, 0L, pose(), w, h)).intensity
                val off = ParticleSystem.lightAt(cfg.copy(intensity = 0f), t, 0L, pose(), w, h)?.intensity ?: 0f
                assertEquals(0f, off, "$type casts light at intensity 0, where it draws nothing")
                assertEquals(0.5f * full, half, 1e-4f * full + 1e-6f, "$type light at half intensity")
                assertEquals(full, strong, 1e-4f * full + 1e-6f, "$type light above intensity 1 stays at its own setting")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Performance
    // ---------------------------------------------------------------------------------------------

    private fun bestRenderMs(cfg: ParticleEmitterConfig, cw: Int, ch: Int, poseScale: Float = 1f): Long {
        val bg = background(cw, ch)
        val px = IntArray(cw * ch)
        val p = pose(cw, ch, poseScale)
        repeat(2) {
            bg.copyInto(px)
            ParticleRenderer.compositeInto(ParticleSystem.simulate(cfg, 3_000L + it * 33L, 0L, cw, ch) { p }, px, cw, ch)
        }
        var best = Long.MAX_VALUE
        repeat(3) { k ->
            bg.copyInto(px)
            val mark = TimeSource.Monotonic.markNow()
            ParticleRenderer.compositeInto(ParticleSystem.simulate(cfg, 3_200L + k * 33L, 0L, cw, ch) { p }, px, cw, ch)
            best = min(best, mark.elapsedNow().inWholeMilliseconds)
        }
        return best
    }

    @Test
    fun `typical emitters render well within the frame budget`() {
        // The budget is ~60 ms per 1080x1920 export frame and ~8 ms per preview frame; the limits here are
        // generous so that a busy test machine never fails the build, while a real regression still does.
        for (type in types) {
            val export = bestRenderMs(config(type), 1080, 1920)
            assertTrue(export < 400, "$type took $export ms for a 1080x1920 frame")
            val preview = bestRenderMs(config(type), 560, 996)
            assertTrue(preview < 120, "$type took $preview ms for a 560 px preview frame")
        }
    }

    @Test
    fun `frame cost stays capped with huge particles on a big tracked object`() {
        // Size 3 on an object tracked at scale 3 makes sprites 9 times bigger (their footprint is clamped to
        // 4 times); big primitives go to coarser layers and the soft layers follow a work budget, so the
        // texels visited per frame stay within a few times the canvas area whatever the settings.
        val heavy = listOf<(ParticleType) -> ParticleEmitterConfig>(
            { config(it).copy(size = 3f) },
            { config(it).copy(amount = 3f, size = 3f, lifetime = 3f, turbulence = 3f, intensity = 2f) }
        )
        for (type in types) for (make in heavy) for ((cw, ch) in listOf(560 to 996, 1080 to 1920)) {
            val p = ParticleEmitterPose(cw * 0.5f, ch * 0.55f, scale = 3f)
            for (t in longArrayOf(3_000L, 6_000L)) {
                val f = ParticleSystem.simulate(make(type), t, 0L, cw, ch) { p }
                if (f.isEmpty()) continue
                val c = ParticleComposer(f, f.left, f.top, f.right, f.bottom)
                c.run { _, _, _, _, _ -> }
                val perPx = c.work.toDouble() / (cw.toLong() * ch)
                assertTrue(perPx < 8.0, "$type ${cw}x$ch at $t ms visited $perPx texels per canvas pixel")
            }
        }
        // In time: ~60 ms per export frame and ~8 ms per preview frame is the budget of a typical emitter;
        // these extreme ones measure about 60 and 30 ms, and the limits leave room for a busy machine.
        for (type in types) {
            val cfg = config(type).copy(size = 3f)
            val export = bestRenderMs(cfg, 1080, 1920, poseScale = 3f)
            assertTrue(export < 200, "$type at size 3 on a scale-3 object took $export ms for a 1080x1920 frame")
            val preview = bestRenderMs(cfg, 560, 996, poseScale = 3f)
            assertTrue(preview < 100, "$type at size 3 on a scale-3 object took $preview ms for a 560 px preview frame")
        }
    }
}
