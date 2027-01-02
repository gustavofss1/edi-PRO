package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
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
    val intensity: Float,
    /**
     * Radius of the glowing body the light comes from, canvas px (0 = not known): about the size the effect is drawn
     * at (a flame's width, an energy ball with its halo), so the light is strong right next to it and falls off
     * beyond it like a small lamp's.
     */
    val coreRadiusPx: Float = 0f,
    /**
     * Where the glowing body starts, canvas px: the emitter itself (a flame's root, the point a lightning bolt leaves
     * from). The body runs from here to [x] / [y]; the same point for a round body (energy, sparks, dust, embers).
     */
    val anchorX: Float = x,
    val anchorY: Float = y,
    /**
     * How strongly the glowing body lights the scene right next to it, relative to [intensity] (1 = as the light's
     * intensity says): a large, bright body (an energy ball) or a white-hot one (sparks, a bolt's channel) lights the
     * hand holding it more than a thin flame whose light has the same intensity. [intensity] itself (the glow drawn
     * around the effect) does not include it.
     */
    val nearGain: Float = 1f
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
    /** Resolution scale of the SOFT_NORMAL layer (smoke), picked separately from the flame's. */
    val softNormalScale: Float = softScale,
    /** Full-resolution detail (noise warp and carving) applied to the flame density; null = none. */
    val flameDetail: ParticleDetailStyle? = null,
    /** Full-resolution detail (flow-aligned density noise) applied to the smoke layer; null = none. */
    val smokeDetail: ParticleDetailStyle? = null
) {
    companion object {
        val NONE = ParticleRenderStyle(1f, 0, IntArray(0), IntArray(0), 0f, 0f, 0)
    }
}

/**
 * Frame of reference and strength of the full-resolution detail the renderer adds to a low-resolution
 * layer with [ParticleDetailNoise]. The noise lives in a flow frame: "along" follows [upX], [upY] (the
 * direction the gas rises), "across" is perpendicular, both measured from ([ax], [ay]) in units of
 * L = 1 / [invL] canvas px. Frequencies are noise tiles per L; scrolls are tile offsets along the flow
 * (fractional, so they stay precise at any sim time).
 */
internal class ParticleDetailStyle(
    val ax: Float,
    val ay: Float,
    val upX: Float,
    val upY: Float,
    val invL: Float,
    val fAcross1: Float,
    val fAlong1: Float,
    val seed1: Float,
    val scroll1: Float,
    val fAcross2: Float = 0f,
    val fAlong2: Float = 0f,
    val seed2: Float = 0f,
    val scroll2: Float = 0f,
    /** Warp amplitude (units of L) at the base and at [heightL] above it. */
    val warp0: Float = 0f,
    val warp1: Float = 0f,
    val heightL: Float = 1f,
    /** Density carved away by the noise at the base and at [heightL] (smoke: modulation depth in [carve1]). */
    val carve0: Float = 0f,
    val carve1: Float = 0f
)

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
     * (world-space trails, cached on a time grid and interpolated, see [ParticlePoseCache]) and once for
     * [localMs] (local-space effects such as the energy orbit or lightning, and the layer opacity/visibility).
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
        val emission = ParticleTuning.emissionOf(current)
        var alpha = if (current.opacity.isFinite()) current.opacity.coerceIn(0f, 1f) else 0f
        // An effect that is all attached to the emitter (the energy orb, the lightning bolts) goes out with it.
        if (ParticleTuning.attachedToEmitter(cfg.type)) alpha *= emission
        if (!current.visible || alpha <= 0f || cfg.intensity <= 0f || !current.x.isFinite() || !current.y.isFinite()) {
            return ParticleFrame.empty(canvasW, canvasH)
        }
        val unit = min(canvasW, canvasH).toFloat()
        val origin = ParticleTuning.clampSimMs(simOriginMs)
        val simMs = ParticleTuning.simClockMs(origin, localMs)
        val maxLifeSec = ParticleTuning.maxLifeSec(cfg)
        val poses = ParticlePoseCache(
            simOriginMs = origin,
            simMs = simMs,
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
            current = ParticleTuning.emitterGlowPose(cfg.type, ParticleTuning.safePose(current), emission),
            poses = poses,
            out = list
        )
        ParticleEffects.emit(ctx)
        if (ctx.particleCount == 0 || list.isEmpty()) return ParticleFrame.empty(canvasW, canvasH)

        val style = ParticleTuning.renderStyle(cfg, unit, list, canvasW, canvasH, ctx.current, simMs)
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
     * in sync with the bolts, energy pulse, shimmer for magic dust and embers), scaled down with the
     * emitter intensity below 1 (so it goes dark with the particles) and with the pose's emission (a tracked
     * target that is lost: the light goes out with the new particles and comes back with them).
     *
     * The reach is [com.edipro.videoeditor.model.ParticleLightConfig.radius] times the canvas short side (times the pose
     * scale), the unit of every particle size, so the light keeps its size relative to the particles in 9:16 and 16:9.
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
        val radius = cfg.light.radius * unit * scale
        val lit = ParticleEffects.lightModulation(cfg, tSec, unit, p)
        val flicker = cfg.light.flicker
        var intensity = cfg.light.intensity * (1f - flicker + flicker * lit.modulation) * lit.startup
        intensity *= if (p.visible) p.opacity.coerceIn(0f, 1f) else 0f
        intensity *= ParticleTuning.emissionOf(p)
        // The light fades out with the particles: an emitter at intensity 0 draws nothing and casts nothing.
        intensity *= cfg.intensity.coerceIn(0f, 1f)
        if (!intensity.isFinite()) intensity = 0f
        return ParticleLightSample(
            x = p.x + lit.dx,
            y = p.y + lit.dy,
            radiusPx = max(1f, radius),
            colorArgb = color,
            intensity = max(0f, intensity),
            coreRadiusPx = max(1f, lightCoreRadius(cfg, unit, scale)),
            anchorX = p.x,
            anchorY = p.y,
            nearGain = lightNearGain(cfg.type)
        )
    }

    /**
     * [ParticleLightSample.nearGain] of an emitter [type]: how much brighter its glowing body is right next to it than
     * the glow drawn around the effect says. The large energy ball; the white-hot sparks close to the emitter, whose
     * glow is small for how bright they are; the bolt's channel, white-hot between the strikes that set its intensity;
     * the cloud of glowing specks of embers and magic dust, many small lights right at the hand.
     */
    internal fun lightNearGain(type: ParticleType): Float = when (type) {
        ParticleType.ENERGY -> 1.36f
        ParticleType.SPARKS -> 1.6f
        ParticleType.LIGHTNING -> 1.4f
        ParticleType.EMBERS, ParticleType.MAGIC_DUST -> 1.3f
        else -> 1f
    }

    /**
     * Radius of the glowing body of an emitter's light, canvas px ([ParticleLightSample.coreRadiusPx]): the size the
     * effect is drawn at, from its type, its particle size and emitter radius, the canvas short side [unit] and the
     * pose [scale] (a small hand far from the camera gets a small flame and a small pool of light).
     */
    internal fun lightCoreRadius(cfg: ParticleEmitterConfig, unit: Float, scale: Float): Float {
        val sizeK = min(cfg.size.coerceAtLeast(0f) * scale, ParticleTuning.MAX_VISUAL_SIZE)
        val body = when (cfg.type) {
            // The flame body (its half-width and the blobs it is made of).
            ParticleType.FIRE -> 0.045f
            // The bright core with its halo and the orbiting sparks.
            ParticleType.ENERGY -> 0.11f
            // The first branch of the bolt around the channel.
            ParticleType.LIGHTNING -> 0.08f
            // The spray of hot sparks close to the emitter.
            ParticleType.SPARKS -> 0.07f
            // A cloud of glowing specks.
            ParticleType.MAGIC_DUST, ParticleType.EMBERS -> 0.06f
            else -> 0.10f
        }
        val spread = cfg.emitterRadius.coerceIn(0f, 0.5f) * scale
        return (body * sizeK + spread) * unit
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
    /** [ParticleEmitterPose.emission] at this instant (0..1). */
    var emission = 1f
}

/**
 * Emitter poses of the birth times, sampled on grids of absolute sim times (so both halves of a split clip
 * sample the same instants), fetched lazily and linearly interpolated; the callback runs at most once per
 * grid point.
 *
 * Recent births (the last [FINE_WINDOW_MS] of sim time and the current time) use a 10 ms grid. When an
 * emitter's particles live longer than about [SINGLE_GRID_MS], older births use a coarser grid (a multiple
 * of 10 ms, at most [COARSE_POINTS] points), blended into the fine one over [BLEND_MS] so a particle never
 * jumps when it changes grids. That keeps the callback at about 300 calls per frame even for 25 s snow
 * trails, and the old part of a trail only follows the emitter path more smoothly.
 */
internal class ParticlePoseCache(
    private val simOriginMs: Long,
    simMs: Long,
    fromSimMs: Long,
    toSimMs: Long,
    private val poseAtLocalMs: (Long) -> ParticleEmitterPose
) {
    var calls = 0
        private set

    private val split = toSimMs - fromSimMs > SINGLE_GRID_MS
    /** Births at or after [blendEnd] use the fine grid only, before [blendStart] the coarse grid only. */
    private val blendEnd = if (split) simMs - FINE_WINDOW_MS else fromSimMs
    private val blendStart = blendEnd - BLEND_MS
    private val fine = Grid(FINE_STEP_MS, if (split) blendStart else fromSimMs, toSimMs, null)
    private val coarse = if (split) {
        val step = max(FINE_STEP_MS, ceil((blendEnd - fromSimMs).toDouble() / COARSE_POINTS / FINE_STEP_MS).toLong() * FINE_STEP_MS)
        Grid(step, fromSimMs, blendEnd, fine)
    } else null
    private val tmp = ParticlePoseSample()

    /** Pose at an absolute sim time (seconds), interpolated between grid points, written into [out]. */
    fun at(simSec: Double, out: ParticlePoseSample) {
        val ms = simSec * 1000.0
        val c = coarse
        if (c == null || ms >= blendEnd) {
            fine.at(ms, out)
            return
        }
        if (ms <= blendStart) {
            c.at(ms, out)
            return
        }
        fine.at(ms, out)
        c.at(ms, tmp)
        val w = ((ms - blendStart) / BLEND_MS).toFloat().coerceIn(0f, 1f)
        out.x = tmp.x + (out.x - tmp.x) * w
        out.y = tmp.y + (out.y - tmp.y) * w
        out.scale = tmp.scale + (out.scale - tmp.scale) * w
        out.rotationDeg = tmp.rotationDeg + shortestDeg(out.rotationDeg - tmp.rotationDeg) * w
        out.opacity = tmp.opacity + (out.opacity - tmp.opacity) * w
        out.visible = if (w >= 0.5f) out.visible else tmp.visible
        out.emission = tmp.emission + (out.emission - tmp.emission) * w
    }

    private inner class Grid(val stepMs: Long, fromMs: Long, toMs: Long, private val finer: Grid?) {
        private val kMin = floorDiv(fromMs, stepMs)
        private val kMax = floorDiv(toMs, stepMs) + 1
        private val n = (kMax - kMin + 1).coerceIn(1L, MAX_POINTS).toInt()
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        val ss = FloatArray(n)
        val rs = FloatArray(n)
        val os = FloatArray(n)
        val vis = BooleanArray(n)
        val es = FloatArray(n)
        private val filled = BooleanArray(n)

        /** True when instant [ms] (a multiple of this grid's step) lies inside the grid. */
        fun owns(ms: Long): Boolean = ms >= kMin * stepMs && ms <= (kMin + n - 1) * stepMs

        fun fetch(k: Long): Int {
            val idx = (k - kMin).coerceIn(0L, (n - 1).toLong()).toInt()
            if (!filled[idx]) {
                val ms = (kMin + idx) * stepMs
                val f = finer
                if (f != null && f.owns(ms)) {
                    // Shared instant: reuse the finer grid's sample instead of asking again.
                    val j = f.fetch(ms / f.stepMs)
                    xs[idx] = f.xs[j]; ys[idx] = f.ys[j]; ss[idx] = f.ss[j]
                    rs[idx] = f.rs[j]; os[idx] = f.os[j]; vis[idx] = f.vis[j]; es[idx] = f.es[j]
                } else {
                    val p = ParticleTuning.safePose(poseAtLocalMs(ms - simOriginMs))
                    calls++
                    xs[idx] = p.x
                    ys[idx] = p.y
                    ss[idx] = p.scale
                    rs[idx] = p.rotationDeg
                    os[idx] = p.opacity
                    vis[idx] = p.visible
                    es[idx] = ParticleTuning.emissionOf(p)
                }
                filled[idx] = true
            }
            return idx
        }

        fun at(ms: Double, out: ParticlePoseSample) {
            val kf = floor(ms / stepMs)
            val frac = ((ms - kf * stepMs) / stepMs).toFloat().coerceIn(0f, 1f)
            val k = kf.toLong()
            val a = fetch(k)
            val b = fetch(k + 1)
            out.x = xs[a] + (xs[b] - xs[a]) * frac
            out.y = ys[a] + (ys[b] - ys[a]) * frac
            out.scale = ss[a] + (ss[b] - ss[a]) * frac
            out.rotationDeg = rs[a] + shortestDeg(rs[b] - rs[a]) * frac
            out.opacity = os[a] + (os[b] - os[a]) * frac
            out.visible = if (frac < 0.5f) vis[a] else vis[b]
            out.emission = es[a] + (es[b] - es[a]) * frac
        }
    }

    private fun shortestDeg(d: Float): Float {
        var r = d
        while (r > 180f) r -= 360f
        while (r < -180f) r += 360f
        return r
    }

    private fun floorDiv(a: Long, b: Long): Long {
        val q = a / b
        return if ((a % b != 0L) && ((a < 0L) != (b < 0L))) q - 1 else q
    }

    companion object {
        const val FINE_STEP_MS = 10L
        /** Trails up to this long (ms of sim time) use the fine grid only (~300 points). */
        const val SINGLE_GRID_MS = 3_000L
        /** Recent births on the fine grid when the trail is longer. */
        const val FINE_WINDOW_MS = 1_600L
        const val BLEND_MS = 300L
        const val COARSE_POINTS = 90L
        /** Only bounds memory for corrupt inputs: the grids never need more than ~200 points each. */
        private const val MAX_POINTS = 4096L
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

    /**
     * Emitter pose at a particle's birth. A particle born while the emitter's emission is below 1 (a tracked target that
     * is lost or being found again) is born only with that probability: the pose comes back not visible otherwise, which
     * every effect treats as "not born". The draw is a hash of the birth time, so each particle is decided once and for
     * all from its own spawn time (the same at every frame and render), and the stream thins out smoothly as the emission
     * fades.
     */
    fun birthPose(birthSec: Double): ParticlePoseSample {
        poses.at(birthSec, pose)
        val e = pose.emission
        if (pose.visible && e < 1f) {
            if (!(e > 0f) || ParticleNoise.u01(ParticleNoise.hash(seed, ParticleTuning.S_EMISSION, birthSec.toRawBits()), 0) >= e) {
                pose.visible = false
            }
        }
        return pose
    }

    /**
     * Footprint factor of one particle: size times the pose scale, capped at [ParticleTuning.MAX_VISUAL_SIZE].
     * A scaled-up emitter still spreads wider and moves faster with its full scale; only each particle stops
     * growing, so the cost of drawing one stays bounded.
     */
    fun sizeK(scale: Float): Float = min(cfg.size * scale, ParticleTuning.MAX_VISUAL_SIZE)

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

    /** Largest particle footprint factor (size x pose scale), see [ParticleSimContext.sizeK]. */
    const val MAX_VISUAL_SIZE = 4f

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
        if (ok && p.scale in 0.01f..50f && p.emission in 0f..1f) return p
        return ParticleEmitterPose(
            x = if (p.x.isFinite()) p.x else 0f,
            y = if (p.y.isFinite()) p.y else 0f,
            scale = if (p.scale.isFinite()) p.scale.coerceIn(0.01f, 50f) else 1f,
            rotationDeg = if (p.rotationDeg.isFinite()) p.rotationDeg else 0f,
            opacity = if (p.opacity.isFinite()) p.opacity else 0f,
            visible = p.visible && ok,
            emission = emissionOf(p)
        )
    }

    /** Random stream of the emission draw of [ParticleSimContext.birthPose] (apart from the effects' own streams). */
    const val S_EMISSION = 97

    /** [ParticleEmitterPose.emission] clamped to 0..1 (a broken value counts as full emission). */
    fun emissionOf(p: ParticleEmitterPose): Float = if (p.emission.isFinite()) p.emission.coerceIn(0f, 1f) else 1f

    /**
     * Types whose whole look is attached to the emitter at the current time (drawn around the current pose, nothing
     * flies off on its own): the layer fades with the emission instead of thinning out births.
     */
    fun attachedToEmitter(type: ParticleType): Boolean = type == ParticleType.ENERGY || type == ParticleType.LIGHTNING

    /**
     * The current pose as the effects see it. Sparks draw a hot spot at the emitter (their only use of the current pose):
     * it shrinks away with the emission, like the new sparks it stands for; every other effect gets the pose as is.
     */
    fun emitterGlowPose(type: ParticleType, p: ParticleEmitterPose, emission: Float): ParticleEmitterPose =
        if (type == ParticleType.SPARKS && emission < 1f) p.copy(scale = max(0.01f, p.scale * emission)) else p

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

    private class Bloom(val sigma1: Float, val weight1: Float, val sigma2: Float, val weight2: Float)

    private fun bloomOf(type: ParticleType): Bloom? = when (type) {
        // Fire: a tight glow plus a wide, warm spill of light around the flame.
        ParticleType.FIRE -> Bloom(0.016f, 0.2f, 0.055f, 0.42f)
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
    /** Density window of the flame's edge (below [FLAME_EDGE0] the flame is empty). */
    const val FLAME_EDGE0 = 0.15f
    private const val FLAME_EDGE1 = 0.36f
    /** Density at which the flame reaches its hottest colour. */
    private const val FLAME_D_HOT = 2.5f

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

    /**
     * Render settings of one frame. The flame density (fire) and the smoke layer are drawn at a reduced
     * resolution: about 200 texels per U on a preview and 0.45 / [SMOKE_FRACTION] of the resolution on an
     * export (and at least [SMOKE_MIN_TEXELS] texels per U for smoke), but never more texels than their work budget
     * ([FLAME_BUDGET] / [SMOKE_BUDGET] times the canvas area), so huge or numerous primitives get a coarser
     * layer instead of a slower frame. Full-resolution detail is added back by the renderer (flame warp,
     * smoke texture), anchored to the current emitter [pose].
     */
    fun renderStyle(
        cfg: ParticleEmitterConfig,
        unit: Float,
        list: ParticleDrawList,
        canvasW: Int,
        canvasH: Int,
        pose: ParticleEmitterPose,
        simMs: Long
    ): ParticleRenderStyle {
        val type = cfg.type
        val area = canvasW.toDouble() * canvasH
        val fire = type == ParticleType.FIRE
        val softScale = if (fire) {
            // From FLAME_MIN_TEXELS per U on a 560 px preview to 0.45 of the resolution on a 1080 px export.
            val texels = max(FLAME_MIN_TEXELS, FLAME_MIN_TEXELS + FLAME_TEXEL_SLOPE * (unit - 560f))
            budgetScale(list, ParticleDrawList.SOFT_ADD, min(1f, texels / unit), FLAME_BUDGET * area, canvasW, canvasH)
        } else 1f
        val smokeBase = if (fire) min(1f, max(FIRE_SMOKE_FRACTION, FIRE_SMOKE_MIN_TEXELS / unit)) else min(1f, max(SMOKE_FRACTION, SMOKE_MIN_TEXELS / unit))
        val softNormalScale = budgetScale(list, ParticleDrawList.SOFT_NORMAL, smokeBase, SMOKE_BUDGET * area, canvasW, canvasH)
        val flameLevel = if (fire) max(0.05f, cfg.intensity) else 0f
        val flameRamp = if (flameLevel > 0f) flameRamp(cfg) else FloatArray(0)
        val p = safePose(pose)
        val dir = (cfg.directionDeg + p.rotationDeg) * ParticleEffects.DEG
        val upX = cos(dir)
        val upY = sin(dir)
        val len = unit * p.scale.coerceIn(0.05f, 20f)
        val tSec = simMs / 1000.0
        val speedK = cfg.speed.coerceIn(0.3f, 2.5f).toDouble()
        val flameDetail = if (fire) {
            val heightK = (0.55f + 0.45f * cfg.gravity) * cfg.lifetime.pow(0.35f) * cfg.speed.coerceIn(0.3f, 2.5f).pow(0.3f)
            val turb = 0.55f + 0.45f * cfg.turbulence.coerceIn(0f, 2f)
            ParticleDetailStyle(
                ax = p.x, ay = p.y, upX = upX, upY = upY, invL = 1f / len,
                fAcross1 = 3.4f, fAlong1 = 1.45f, seed1 = 0.37f + (cfg.seed and 63) / 64f,
                scroll1 = frac(tSec * 0.85 * speedK * 1.45),
                // The finer octave only where its smallest features still span a few output pixels.
                fAcross2 = if (len >= 800f) 7.5f else 0f, fAlong2 = 3.6f, seed2 = 0.71f + (cfg.seed and 127) / 128f,
                scroll2 = frac(tSec * 1.15 * speedK * 3.6),
                warp0 = 0.005f * turb, warp1 = 0.04f * turb, heightL = 0.55f * heightK,
                carve0 = 0.02f, carve1 = 0.5f
            )
        } else null
        val smokeDetail = if (type == ParticleType.SMOKE || fire) {
            ParticleDetailStyle(
                ax = 0f, ay = 0f, upX = upX, upY = upY, invL = 1f / len,
                fAcross1 = 2.1f, fAlong1 = 0.95f, seed1 = 0.13f + (cfg.seed and 63) / 64f,
                scroll1 = frac(tSec * 0.09 * speedK * 0.95),
                carve1 = if (fire) 0.55f else 0.7f
            )
        } else null
        val bloom = bloomOf(type)
            ?: return ParticleRenderStyle(softScale, 0, IntArray(0), IntArray(0), 0f, 0f, 0, flameLevel, flameRamp, softNormalScale,
                flameDetail, smokeDetail)
        val s1 = bloom.sigma1 * unit
        val s2 = bloom.sigma2 * unit
        val down = (s1 / 2.5f).roundToInt().coerceIn(1, 4)
        val r1 = boxesForGauss(s1 / down)
        // The wide glow is blurred on a grid twice as coarse as the bloom buffer.
        val r2 = boxesForGauss(s2 / (2 * down))
        val reach = max(r1.sum() + 2, 2 * r2.sum() + 4)
        return ParticleRenderStyle(
            softScale = softScale,
            bloomDown = down,
            bloomRadii1 = r1,
            bloomRadii2 = r2,
            bloomWeight1 = bloom.weight1,
            bloomWeight2 = bloom.weight2,
            bloomMarginPx = reach * down + 2,
            flameLevel = flameLevel,
            flameRamp = flameRamp,
            softNormalScale = softNormalScale,
            flameDetail = flameDetail,
            smokeDetail = smokeDetail
        )
    }

    /** Flame density layer: texels per U (at least, and gained per px of U above 560), budget per canvas px. */
    private const val FLAME_MIN_TEXELS = 200f
    private const val FLAME_TEXEL_SLOPE = 0.55f
    private const val FLAME_BUDGET = 0.3
    /** Smoke layer (smoke puffs; fire's thin smoke is coarser) and its budget per canvas px. */
    private const val SMOKE_FRACTION = 0.3f
    private const val SMOKE_MIN_TEXELS = 240f
    private const val FIRE_SMOKE_FRACTION = 0.16f
    private const val FIRE_SMOKE_MIN_TEXELS = 100f
    private const val SMOKE_BUDGET = 0.25
    /** Coarsest layer scale a budget can force (only reached by canvas-sized primitives). */
    private const val MIN_LAYER_SCALE = 1f / 32f

    private fun frac(v: Double): Float {
        val f = v - floor(v)
        return if (f.isFinite()) f.toFloat() else 0f
    }

    /**
     * Largest layer scale <= [base] whose estimated raster work, the sum over the layer's primitives of
     * their (canvas-clipped) box in texels, stays within [budget] texels.
     */
    fun budgetScale(list: ParticleDrawList, layer: Int, base: Float, budget: Double, canvasW: Int, canvasH: Int): Float {
        var a = 0.0
        var b = 0.0
        var n = 0
        val f = list.f
        for (i in 0 until list.size) {
            if (list.layer(i) != layer) continue
            val o = i * ParticleDrawList.STRIDE
            val x0 = f[o + ParticleDrawList.B_MINX].coerceIn(0f, canvasW.toFloat())
            val y0 = f[o + ParticleDrawList.B_MINY].coerceIn(0f, canvasH.toFloat())
            val x1 = f[o + ParticleDrawList.B_MAXX].coerceIn(0f, canvasW.toFloat())
            val y1 = f[o + ParticleDrawList.B_MAXY].coerceIn(0f, canvasH.toFloat())
            val bw = (x1 - x0).toDouble()
            val bh = (y1 - y0).toDouble()
            a += bw * bh
            b += bw + bh
            n++
        }
        if (n == 0) return base
        // Work(s) = sum (bw s + c)(bh s + c) = a s^2 + c b s + c^2 n, with c texels of slack per axis.
        val c = 2.0
        fun work(s: Double) = a * s * s + c * b * s + c * c * n
        if (work(base.toDouble()) <= budget) return base
        val k = c * c * n - budget
        if (k >= 0.0 || a <= 0.0) return MIN_LAYER_SCALE
        val s = (-c * b + sqrt(c * c * b * b - 4.0 * a * k)) / (2.0 * a)
        return s.toFloat().coerceIn(MIN_LAYER_SCALE, base)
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
