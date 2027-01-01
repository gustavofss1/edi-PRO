package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Result of one particle simulation step: the emitter's draw primitives at one instant, with their
 * dirty bounds. Draw it with [ParticleRenderer.compositeInto] or [ParticleRenderer.renderLayers].
 *
 * Bounds are canvas pixels, right/bottom exclusive, clamped to the canvas. Nothing outside them is
 * ever touched by the renderer.
 */
class ParticleFrame internal constructor(
    val canvasW: Int,
    val canvasH: Int,
    val particleCount: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    internal val prims: ParticleDrawList,
    internal val style: ParticleRenderStyle,
    /** Layer alpha taken from the emitter pose at the current time (pose.opacity). */
    internal val layerAlpha: Float
) {
    fun isEmpty(): Boolean = particleCount == 0 || prims.isEmpty() || right <= left || bottom <= top || layerAlpha <= 0f

    internal companion object {
        fun empty(w: Int, h: Int): ParticleFrame =
            ParticleFrame(max(w, 0), max(h, 0), 0, 0, 0, 0, 0, ParticleDrawList(1), ParticleRenderStyle.NONE, 0f)
    }
}

/** Canvas-space light cast by an emitter at one instant (see [ParticleSystem.lightAt]). */
data class ParticleLightSample(
    /** Light position, canvas px. */
    val x: Float,
    val y: Float,
    /** Reach, canvas px. */
    val radiusPx: Float,
    val colorArgb: Long,
    /** Includes flicker/pulse/strike modulation; <= 0 means the light is off this frame. */
    val intensity: Float
)

/** Resolution-dependent render settings of a frame (bloom blur plan, soft-layer resolution). */
internal class ParticleRenderStyle(
    /** Resolution scale of the SOFT layers (canvas px to layer texels, at most 1). */
    val softScale: Float,
    /** Downsampling factor of the bloom buffer; 0 = no bloom. */
    val bloomDown: Int,
    val bloomRadii1: IntArray,
    val bloomRadii2: IntArray,
    val bloomWeight1: Float,
    val bloomWeight2: Float,
    /** How far (canvas px) the bloom can reach beyond the primitives. */
    val bloomMarginPx: Int,
    /**
     * When > 0, the SOFT_ADD layer is a flame density field seen through [flameRamp]: the density
     * relative to this level (the emitter intensity) picks the flame's colour, brightness and opacity.
     * 0 = the layer is added as is.
     */
    val flameLevel: Float = 0f,
    /**
     * Flame look by density, [ParticleTuning.FLAME_RAMP_N] + 1 entries of (r, g, b, occlusion) for densities
     * 0..[ParticleTuning.FLAME_D_MAX]: empty below the flame's edge, then deep red, the primary colour,
     * the highlight colour and a near-white core. Occlusion darkens what is behind the flame so it keeps
     * its colour over bright backgrounds.
     */
    val flameRamp: FloatArray = FloatArray(0),
    /** Resolution scale of the SOFT_NORMAL layer, when it can be coarser than the additive one. */
    val softNormalScale: Float = softScale
) {
    companion object {
        val NONE = ParticleRenderStyle(1f, 0, IntArray(0), IntArray(0), 0f, 0f, 0)
    }
}

/**
 * Deterministic particle emitters (smoke, fire, lightning, energy, sparks, magic dust, embers, snow,
 * confetti, bubbles).
 *
 * Every particle is a closed-form function of (seed, index, age): particle i is born at a fixed sim
 * time, and its state at any later time is computed directly from its age with a hashed RNG. There is
 * no integration state, so any time can be rendered in any order, concurrently, with identical pixels,
 * and the simulation is continuous across split clips (both halves share one sim clock).
 *
 * Units are resolution independent: sizes, speeds and radii are fractions of U = min(canvasW, canvasH),
 * so a 560 px preview and a 1080x1920 export show the same picture.
 */
object ParticleSystem {

    /** Sim clock of an emitter item: continuous across split (the right part has a later trimStart). */
    fun simTimeMs(item: OverlayItem, localMs: Long): Long =
        item.trimStartMs + localMs + (item.particles?.timeOffsetMs ?: 0L)

    /**
     * Pure and deterministic (thread-safe, random access in time). [poseAtLocalMs] is the emitter pose at
     * an item-local time (may be negative for prewarm or split history). It is called for birth times
     * (world-space trails, cached on a grid of at most 10 ms, interpolated) and once for [localMs]
     * (local-space effects such as the energy orbit or lightning, and the layer opacity/visibility).
     */
    fun simulate(
        config: ParticleEmitterConfig,
        localMs: Long,
        simOriginMs: Long,
        canvasW: Int,
        canvasH: Int,
        poseAtLocalMs: (Long) -> ParticleEmitterPose
    ): ParticleFrame {
        if (canvasW <= 0 || canvasH <= 0) return ParticleFrame.empty(canvasW, canvasH)
        val cfg = ParticleTuning.safeConfig(config)
        val current = poseAtLocalMs(localMs)
        val alpha = if (current.opacity.isFinite()) current.opacity.coerceIn(0f, 1f) else 0f
        if (!current.visible || alpha <= 0f || cfg.intensity <= 0f || !current.x.isFinite() || !current.y.isFinite()) {
            return ParticleFrame.empty(canvasW, canvasH)
        }
        val unit = min(canvasW, canvasH).toFloat()
        val origin = ParticleTuning.clampSimMs(simOriginMs)
        val simMs = ParticleTuning.simClockMs(origin, localMs)
        val maxLifeSec = ParticleTuning.maxLifeSec(cfg)
        val poses = ParticlePoseCache(
            stepMs = ParticleTuning.poseStepMs(maxLifeSec),
            simOriginMs = origin,
            fromSimMs = simMs - ceil(maxLifeSec * 1000.0).toLong() - 50L,
            toSimMs = simMs + 50L,
            poseAtLocalMs = poseAtLocalMs
        )
        val list = ParticleDrawList(256)
        val ctx = ParticleSimContext(
            cfg = cfg,
            tSec = simMs / 1000.0,
            unit = unit,
            canvasW = canvasW,
            canvasH = canvasH,
            current = ParticleTuning.safePose(current),
            poses = poses,
            out = list
        )
        ParticleEffects.emit(ctx)
        if (ctx.particleCount == 0 || list.isEmpty()) return ParticleFrame.empty(canvasW, canvasH)

        val style = ParticleTuning.renderStyle(cfg, unit)
        val margin = style.bloomMarginPx.toFloat()
        val l = floor(list.minX - margin).coerceIn(0f, canvasW.toFloat()).toInt()
        val t = floor(list.minY - margin).coerceIn(0f, canvasH.toFloat()).toInt()
        val r = ceil(list.maxX + margin).coerceIn(0f, canvasW.toFloat()).toInt()
        val b = ceil(list.maxY + margin).coerceIn(0f, canvasH.toFloat()).toInt()
        if (r <= l || b <= t) return ParticleFrame.empty(canvasW, canvasH)
        return ParticleFrame(canvasW, canvasH, ctx.particleCount, l, t, r, b, list, style, alpha)
    }

    /**
     * Light the emitter casts at [localMs] (null when its light is disabled). Position = emitter (fire:
     * the flame body; lightning: pulled towards the active bolts), colour = light colour or particle
     * colour, radius in canvas px, intensity with the type's modulation (fire flicker, lightning strikes
     * in sync with the bolts, energy pulse, shimmer for magic dust and embers).
     */
    fun lightAt(
        config: ParticleEmitterConfig,
        localMs: Long,
        simOriginMs: Long,
        pose: ParticleEmitterPose,
        canvasW: Int,
        canvasH: Int
    ): ParticleLightSample? {
        val cfg = ParticleTuning.safeConfig(config)
        if (!cfg.light.enabled) return null
        if (canvasW <= 0 || canvasH <= 0) return null
        val p = ParticleTuning.safePose(pose)
        val unit = min(canvasW, canvasH).toFloat()
        val tSec = ParticleTuning.simClockMs(ParticleTuning.clampSimMs(simOriginMs), localMs) / 1000.0
        val scale = p.scale.coerceIn(0.25f, 4f)
        val color = cfg.light.colorArgb ?: cfg.colorArgb
        val radius = cfg.light.radius * canvasH * scale
        val lit = ParticleEffects.lightModulation(cfg, tSec, unit, p)
        val flicker = cfg.light.flicker
        var intensity = cfg.light.intensity * (1f - flicker + flicker * lit.modulation) * lit.startup
        intensity *= if (p.visible) p.opacity.coerceIn(0f, 1f) else 0f
        if (!intensity.isFinite()) intensity = 0f
        return ParticleLightSample(
            x = p.x + lit.dx,
            y = p.y + lit.dy,
            radiusPx = max(1f, radius),
            colorArgb = color,
            intensity = max(0f, intensity)
        )
    }
}

/** Mutable pose sample (avoids allocating one object per particle). */
internal class ParticlePoseSample {
    var x = 0f
    var y = 0f
    var scale = 1f
    var rotationDeg = 0f
    var opacity = 1f
    var visible = true
}

/**
 * Emitter poses on a fixed grid of sim times (absolute sim clock, so both halves of a split clip sample
 * the same instants), fetched lazily and linearly interpolated. The callback runs at most once per grid
 * point; with the grid step chosen by [ParticleTuning.poseStepMs] that is at most ~300 calls per frame.
 */
internal class ParticlePoseCache(
    private val stepMs: Long,
    private val simOriginMs: Long,
    fromSimMs: Long,
    toSimMs: Long,
    private val poseAtLocalMs: (Long) -> ParticleEmitterPose
) {
    private val kMin = floorDiv(fromSimMs, stepMs)
    private val kMax = floorDiv(toSimMs, stepMs) + 1
    private val n = (kMax - kMin + 1).coerceIn(1L, MAX_POINTS).toInt()
    private val xs = FloatArray(n)
    private val ys = FloatArray(n)
    private val ss = FloatArray(n)
    private val rs = FloatArray(n)
    private val os = FloatArray(n)
    private val vis = BooleanArray(n)
    private val filled = BooleanArray(n)
    var calls = 0
        private set

    private fun fetch(k: Long): Int {
        val idx = (k - kMin).coerceIn(0L, (n - 1).toLong()).toInt()
        if (!filled[idx]) {
            val kk = kMin + idx
            val p = ParticleTuning.safePose(poseAtLocalMs(kk * stepMs - simOriginMs))
            calls++
            xs[idx] = p.x
            ys[idx] = p.y
            ss[idx] = p.scale
            rs[idx] = p.rotationDeg
            os[idx] = p.opacity
            vis[idx] = p.visible
            filled[idx] = true
        }
        return idx
    }

    /** Pose at an absolute sim time (seconds), interpolated between grid points, written into [out]. */
    fun at(simSec: Double, out: ParticlePoseSample) {
        val ms = simSec * 1000.0
        val kf = floor(ms / stepMs)
        val frac = ((ms - kf * stepMs) / stepMs).toFloat().coerceIn(0f, 1f)
        val k = kf.toLong()
        val a = fetch(k)
        val b = fetch(k + 1)
        out.x = xs[a] + (xs[b] - xs[a]) * frac
        out.y = ys[a] + (ys[b] - ys[a]) * frac
        out.scale = ss[a] + (ss[b] - ss[a]) * frac
        var dr = rs[b] - rs[a]
        while (dr > 180f) dr -= 360f
        while (dr < -180f) dr += 360f
        out.rotationDeg = rs[a] + dr * frac
        out.opacity = os[a] + (os[b] - os[a]) * frac
        out.visible = if (frac < 0.5f) vis[a] else vis[b]
    }

    private fun floorDiv(a: Long, b: Long): Long {
        val q = a / b
        return if ((a % b != 0L) && ((a < 0L) != (b < 0L))) q - 1 else q
    }

    private companion object {
        /** The grid never needs more than ~310 points; this only bounds memory for corrupt inputs. */
        const val MAX_POINTS = 4096L
    }
}

/** Everything one emitter evaluation needs. */
internal class ParticleSimContext(
    val cfg: ParticleEmitterConfig,
    /** Absolute sim time, seconds. */
    val tSec: Double,
    /** U = min(canvasW, canvasH), px. */
    val unit: Float,
    val canvasW: Int,
    val canvasH: Int,
    /** Emitter pose at the current time (local-space effects). */
    val current: ParticleEmitterPose,
    private val poses: ParticlePoseCache,
    val out: ParticleDrawList
) {
    var particleCount = 0
    val seed: Int = cfg.seed
    val prewarm: Boolean = cfg.prewarm
    val tf: Float = tSec.toFloat()

    /** Scratch shared by the effect code of this evaluation (single thread). */
    val pose = ParticlePoseSample()
    val vec2 = FloatArray(2)
    val scratch3 = FloatArray(3)
    val colorA = FloatArray(3)
    val colorB = FloatArray(3)

    /** Uniform point in a disk of [radius] from two uniforms, written to [vec2]. */
    fun diskPointScaled(u1: Float, u2: Float, radius: Float) {
        ParticleEffects.diskPoint(u1, u2, vec2)
        vec2[0] *= radius
        vec2[1] *= radius
    }

    fun birthPose(birthSec: Double): ParticlePoseSample {
        poses.at(birthSec, pose)
        return pose
    }

    /**
     * Visits particles of a steady stream with [ratePerSec] births whose age is below [maxLifeSec]
     * (oldest first). Births are jittered so the stream never looks like a metronome. Without prewarm,
     * nothing is born before sim time 0.
     */
    inline fun forEachBirth(ratePerSec: Double, maxLifeSec: Double, stream: Int, body: (index: Long, birthSec: Double, hash: Int) -> Unit) {
        if (ratePerSec <= 0.0 || maxLifeSec <= 0.0) return
        val t = tSec
        var i0 = floor((t - maxLifeSec) * ratePerSec).toLong() - 1L
        val i1 = floor(t * ratePerSec).toLong() + 1L
        if (!prewarm && i0 < 0L) i0 = 0L
        var i = i0
        while (i <= i1) {
            val h = ParticleNoise.hash(seed, stream, i)
            val birth = (i + 0.5 + 0.9 * (ParticleNoise.u01(h, 0) - 0.5)) / ratePerSec
            if (birth <= t && t - birth < maxLifeSec && (prewarm || birth >= 0.0)) {
                body(i, birth, h)
            }
            i++
        }
    }
}

/** Per-type constants shared by the simulation, the light and the renderer. */
internal object ParticleTuning {

    /** Hard cap of live particles per emitter (performance budget). */
    const val MAX_LIVE = 1500

    /**
     * Sim times are kept within about ±3 years. Real projects are far inside this range; it only stops
     * absurd inputs (corrupt offsets, Long.MAX_VALUE) from overflowing the clock arithmetic.
     */
    private const val MAX_SIM_MS = 100_000_000_000L

    fun clampSimMs(ms: Long): Long = ms.coerceIn(-MAX_SIM_MS, MAX_SIM_MS)

    /** origin + local without overflow, clamped to the supported range. */
    fun simClockMs(originMs: Long, localMs: Long): Long = clampSimMs(clampSimMs(originMs) + clampSimMs(localMs))

    fun safeConfig(c: ParticleEmitterConfig): ParticleEmitterConfig {
        fun fin(v: Float, d: Float) = if (v.isFinite()) v else d
        val cleaned = c.copy(
            amount = fin(c.amount, 1f),
            size = fin(c.size, 1f),
            speed = fin(c.speed, 1f),
            directionDeg = fin(c.directionDeg, c.type.defaultDirectionDeg),
            spreadDeg = fin(c.spreadDeg, c.type.defaultSpreadDeg),
            gravity = fin(c.gravity, 1f),
            turbulence = fin(c.turbulence, 1f),
            lifetime = fin(c.lifetime, 1f),
            emitterRadius = fin(c.emitterRadius, c.type.defaultEmitterRadius),
            intensity = fin(c.intensity, 1f),
            light = c.light.copy(
                intensity = fin(c.light.intensity, 1.2f),
                radius = fin(c.light.radius, 0.6f),
                flicker = fin(c.light.flicker, 1f)
            )
        )
        return cleaned.sanitized()
    }

    fun safePose(p: ParticleEmitterPose): ParticleEmitterPose {
        val ok = p.x.isFinite() && p.y.isFinite() && p.scale.isFinite() && p.rotationDeg.isFinite() && p.opacity.isFinite()
        if (ok && p.scale in 0.01f..50f) return p
        return ParticleEmitterPose(
            x = if (p.x.isFinite()) p.x else 0f,
            y = if (p.y.isFinite()) p.y else 0f,
            scale = if (p.scale.isFinite()) p.scale.coerceIn(0.01f, 50f) else 1f,
            rotationDeg = if (p.rotationDeg.isFinite()) p.rotationDeg else 0f,
            opacity = if (p.opacity.isFinite()) p.opacity else 0f,
            visible = p.visible && ok
        )
    }

    /** Longest particle life of the emitter (how far back in time births must be visited). */
    fun maxLifeSec(cfg: ParticleEmitterConfig): Double {
        val base = when (cfg.type) {
            ParticleType.SMOKE -> 4.9
            ParticleType.FIRE -> 2.9 // dark smoke lives longest
            ParticleType.LIGHTNING -> 0.6
            ParticleType.ENERGY -> 1.2
            ParticleType.SPARKS -> 1.05
            ParticleType.MAGIC_DUST -> 3.3
            ParticleType.EMBERS -> 4.7
            ParticleType.SNOW -> 8.6
            ParticleType.CONFETTI -> 4.5
            ParticleType.BUBBLES -> 5.6
        }
        return base * cfg.lifetime
    }

    /** Pose grid step: 10 ms, widened for very long-lived emitters so the callback runs <= ~300 times. */
    fun poseStepMs(maxLifeSec: Double): Long {
        val windowMs = maxLifeSec * 1000.0 + 100.0
        return max(10L, ceil(windowMs / 300.0).toLong())
    }

    private class Bloom(val sigma1: Float, val weight1: Float, val sigma2: Float, val weight2: Float)

    private fun bloomOf(type: ParticleType): Bloom? = when (type) {
        // Fire: a tight glow plus a wide, warm spill of light around the flame.
        ParticleType.FIRE -> Bloom(0.016f, 0.2f, 0.065f, 0.4f)
        ParticleType.LIGHTNING -> Bloom(0.012f, 1.0f, 0.055f, 0.8f)
        ParticleType.ENERGY -> Bloom(0.013f, 0.7f, 0.055f, 0.5f)
        ParticleType.SPARKS -> Bloom(0.008f, 0.8f, 0.035f, 0.45f)
        ParticleType.MAGIC_DUST -> Bloom(0.008f, 0.8f, 0.035f, 0.4f)
        ParticleType.EMBERS -> Bloom(0.007f, 0.9f, 0.032f, 0.5f)
        else -> null
    }

    /** Flame densities (relative to the emitter intensity) covered by the flame ramp. */
    const val FLAME_D_MAX = 4f
    const val FLAME_RAMP_N = 160
    /** Density window of the flame's crisp edge. */
    private const val FLAME_EDGE0 = 0.15f
    private const val FLAME_EDGE1 = 0.36f
    /** Density at which the flame reaches its hottest colour. */
    private const val FLAME_D_HOT = 3.2f

    /**
     * Flame look by density (see [ParticleRenderStyle.flameRamp]). Temperature rises with density: the
     * thin edge and tips are deep red and dim, then the flame goes through the primary colour and the
     * highlight colour to a near-white core, getting brighter and more opaque as it gets hotter. Built
     * from the emitter colours, so a blue or green flame keeps the same structure.
     */
    fun flameRamp(cfg: ParticleEmitterConfig): FloatArray {
        val pr = ParticleEffects.red(cfg.colorArgb)
        val pg = ParticleEffects.green(cfg.colorArgb)
        val pb = ParticleEffects.blue(cfg.colorArgb)
        val sr = ParticleEffects.red(cfg.secondaryColorArgb)
        val sg = ParticleEffects.green(cfg.secondaryColorArgb)
        val sb = ParticleEffects.blue(cfg.secondaryColorArgb)
        // Stops: colour (normalised to a max channel of 1) and brightness, by temperature 0..1.
        val stops = arrayOf(
            floatArrayOf(0.00f, pr * pr * pr, pg * pg * pg, pb * pb * pb, 0.42f),
            floatArrayOf(0.16f, pr * pr, pg * pg, pb * pb, 0.62f),
            floatArrayOf(0.40f, pr, pg, pb, 0.88f),
            floatArrayOf(0.64f, 0.45f * pr + 0.55f * sr, 0.45f * pg + 0.55f * sg, 0.45f * pb + 0.55f * sb, 1.02f),
            floatArrayOf(0.84f, sr, sg, sb, 1.15f),
            floatArrayOf(1.00f, 0.4f * sr + 0.6f, 0.4f * sg + 0.6f, 0.4f * sb + 0.6f, 1.32f)
        )
        for (st in stops) {
            val m = max(st[1], max(st[2], st[3]))
            if (m > 1e-4f) { st[1] /= m; st[2] /= m; st[3] /= m } else { st[1] = 1f; st[2] = 1f; st[3] = 1f }
        }
        val ramp = FloatArray((FLAME_RAMP_N + 1) * 4)
        for (i in 0..FLAME_RAMP_N) {
            val d = i * FLAME_D_MAX / FLAME_RAMP_N
            val edge = ParticleLuts.smoothstep(FLAME_EDGE0, FLAME_EDGE1, d)
            if (edge <= 0f) continue
            val temp = ParticleLuts.clamp01((d - FLAME_EDGE0) / (FLAME_D_HOT - FLAME_EDGE0))
            var j = 0
            while (j < stops.size - 2 && temp > stops[j + 1][0]) j++
            val a = stops[j]
            val b = stops[j + 1]
            val f = ParticleLuts.smoothstep(a[0], b[0], temp)
            val bright = (a[4] + (b[4] - a[4]) * f) * edge
            ramp[i * 4] = (a[1] + (b[1] - a[1]) * f) * bright
            ramp[i * 4 + 1] = (a[2] + (b[2] - a[2]) * f) * bright
            ramp[i * 4 + 2] = (a[3] + (b[3] - a[3]) * f) * bright
            ramp[i * 4 + 3] = edge * (0.55f + 0.35f * temp)
        }
        return ramp
    }

    fun renderStyle(cfg: ParticleEmitterConfig, unit: Float): ParticleRenderStyle {
        val type = cfg.type
        // Soft layers only hold big, blurry shapes: render them at about [softTexels] px per U.
        // Smoke sprites have no detail beyond ~128 px, so smoke goes coarser than flames and halos.
        val softTexels = when (type) {
            ParticleType.SMOKE -> 240f
            ParticleType.FIRE -> 200f
            else -> 300f
        }
        val softScale = min(1f, softTexels / unit)
        // Fire's thin smoke is only a faint haze: a coarse layer is enough.
        val softNormalScale = if (type == ParticleType.FIRE) min(1f, 110f / unit) else softScale
        val flameLevel = if (type == ParticleType.FIRE) max(0.05f, cfg.intensity) else 0f
        val flameRamp = if (flameLevel > 0f) flameRamp(cfg) else FloatArray(0)
        val bloom = bloomOf(type)
            ?: return ParticleRenderStyle(softScale, 0, IntArray(0), IntArray(0), 0f, 0f, 0, flameLevel, flameRamp, softNormalScale)
        val s1 = bloom.sigma1 * unit
        val s2 = bloom.sigma2 * unit
        val down = (s1 / 2.5f).roundToInt().coerceIn(1, 4)
        val r1 = boxesForGauss(s1 / down)
        val r2 = boxesForGauss(s2 / down)
        val reach = max(r1.sum(), r2.sum())
        return ParticleRenderStyle(
            softScale = softScale,
            bloomDown = down,
            bloomRadii1 = r1,
            bloomRadii2 = r2,
            bloomWeight1 = bloom.weight1,
            bloomWeight2 = bloom.weight2,
            bloomMarginPx = (reach + 2) * down + 2,
            flameLevel = flameLevel,
            flameRamp = flameRamp,
            softNormalScale = softNormalScale
        )
    }

    /** Radii of 3 box blurs whose repeated application approximates a gaussian of [sigma] px. */
    fun boxesForGauss(sigma: Float, n: Int = 3): IntArray {
        if (sigma < 0.5f) return IntArray(n)
        val wIdeal = sqrt(12f * sigma * sigma / n + 1f)
        var wl = floor(wIdeal).toInt()
        if (wl % 2 == 0) wl--
        if (wl < 1) wl = 1
        val wu = wl + 2
        val mIdeal = (12f * sigma * sigma - n * wl * wl - 4f * n * wl - 3f * n) / (-4f * wl - 4f)
        val m = mIdeal.roundToInt()
        return IntArray(n) { i -> ((if (i < m) wl else wu) - 1) / 2 }
    }
}
