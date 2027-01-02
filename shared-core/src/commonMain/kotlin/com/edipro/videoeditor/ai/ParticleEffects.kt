package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Light modulation of an emitter at one instant (see [ParticleSystem.lightAt]). */
internal class ParticleLightMod(val modulation: Float, val startup: Float, val dx: Float, val dy: Float)

/**
 * Dispatches an emitter to its effect and hosts helpers shared by several effects: kinematics,
 * colours, the lightning strike schedule and the light modulation.
 */
internal object ParticleEffects {

    const val DEG = (PI / 180.0).toFloat()
    const val TWO_PI = (2.0 * PI).toFloat()

    // Independent random streams of one emitter.
    const val S_MAIN = 1
    const val S_SECOND = 2
    const val S_THIRD = 3
    const val S_EPOCH = 11
    const val S_STRIKE = 12
    const val S_BURST = 13
    const val S_ORBIT = 14
    const val S_ARC = 15
    const val S_CRACKLE = 16

    fun emit(ctx: ParticleSimContext) {
        when (ctx.cfg.type) {
            ParticleType.SMOKE -> ParticleMatterFx.smoke(ctx)
            ParticleType.FIRE -> ParticleGlowFx.fire(ctx)
            ParticleType.LIGHTNING -> ParticleGlowFx.lightning(ctx)
            ParticleType.ENERGY -> ParticleGlowFx.energy(ctx)
            ParticleType.SPARKS -> ParticleGlowFx.sparks(ctx)
            ParticleType.MAGIC_DUST -> ParticleGlowFx.magicDust(ctx)
            ParticleType.EMBERS -> ParticleGlowFx.embers(ctx)
            ParticleType.SNOW -> ParticleMatterFx.snow(ctx)
            ParticleType.CONFETTI -> ParticleMatterFx.confetti(ctx)
            ParticleType.BUBBLES -> ParticleMatterFx.bubbles(ctx)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Kinematics: constant acceleration with linear drag k (closed form).
    // ---------------------------------------------------------------------------------------------

    fun kinPos(v0: Float, a: Float, k: Float, t: Float): Float {
        if (k < 1e-4f) return v0 * t + 0.5f * a * t * t
        val vt = a / k
        return vt * t + (v0 - vt) * (1f - exp(-k * t)) / k
    }

    fun kinVel(v0: Float, a: Float, k: Float, t: Float): Float {
        if (k < 1e-4f) return v0 + a * t
        val vt = a / k
        return vt + (v0 - vt) * exp(-k * t)
    }

    // ---------------------------------------------------------------------------------------------
    // Colours (0..1 floats).
    // ---------------------------------------------------------------------------------------------

    fun red(argb: Long): Float = ((argb shr 16) and 0xFF).toFloat() / 255f
    fun green(argb: Long): Float = ((argb shr 8) and 0xFF).toFloat() / 255f
    fun blue(argb: Long): Float = (argb and 0xFF).toFloat() / 255f

    /** Rotates the hue of (r, g, b) by [deg] degrees (YIQ rotation: keeps luminance, fast). */
    fun hueRotate(rgb: FloatArray, deg: Float, out: FloatArray) {
        val r = rgb[0]
        val g = rgb[1]
        val b = rgb[2]
        val yy = 0.299f * r + 0.587f * g + 0.114f * b
        val ii = 0.596f * r - 0.274f * g - 0.322f * b
        val qq = 0.211f * r - 0.523f * g + 0.312f * b
        val c = cos(deg * DEG)
        val s = sin(deg * DEG)
        val i2 = ii * c - qq * s
        val q2 = ii * s + qq * c
        out[0] = (yy + 0.956f * i2 + 0.621f * q2).coerceIn(0f, 1f)
        out[1] = (yy - 0.272f * i2 - 0.647f * q2).coerceIn(0f, 1f)
        out[2] = (yy - 1.106f * i2 + 1.703f * q2).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------------------------------------
    // Lightning strike schedule (shared by the bolts and the light so both flash together).
    // Time is split into epochs of the speed-scaled clock. Each epoch opens with a strike and holds
    // bursts of 2..4 strikes, a new strike (new bolt shape) every 50..110 ms, with short idle gaps in
    // between, so a new effect strikes at once and the next strike is never more than ~0.3 s away.
    // ---------------------------------------------------------------------------------------------

    fun strikeDurationSec(cfg: ParticleEmitterConfig): Double = 0.010 + 4.5 * strikeDecaySec(cfg)

    private fun strikeDecaySec(cfg: ParticleEmitterConfig): Double = 0.05 * cfg.lifetime

    /**
     * Calls [body] for every strike active at sim time [t] (seconds) with its start, a stable hash (bolt
     * shape seed) and its brightness envelope (0..~1.6).
     */
    inline fun forEachActiveStrike(cfg: ParticleEmitterConfig, t: Double, body: (startSec: Double, hash: Int, env: Float) -> Unit) {
        val speed = cfg.speed.toDouble().coerceAtLeast(0.05)
        val durSec = strikeDurationSec(cfg)
        val tau = t * speed
        val reachBack = 1.0 + durSec * speed
        val eFrom = floor(tau - reachBack).toLong()
        val eTo = floor(tau).toLong()
        val gapScale = 1.0 / (0.6 + 0.4 * cfg.amount.toDouble().coerceIn(0.0, 10.0))
        var e = eFrom
        while (e <= eTo) {
            if (cfg.prewarm || e >= 0L) {
                val he = ParticleNoise.hash(cfg.seed, S_EPOCH, e)
                var cur = e + STRIKE_OPEN_SEC * ParticleNoise.u01(he, 0)
                var sIdx = 0
                var burst = 0
                while (cur < e + 1.0 && sIdx < 60) {
                    val nStrikes = 2 + (ParticleNoise.u01(he, 1 + burst * 3) * 3f).toInt()
                    var j = 0
                    while (j < nStrikes && sIdx < 60 && cur < e + 1.0) {
                        val hs = ParticleNoise.hash(cfg.seed, S_STRIKE, e * 64L + sIdx)
                        val startSec = cur / speed
                        val age = t - startSec
                        if (age >= 0.0 && age < durSec && (cfg.prewarm || startSec >= 0.0)) {
                            body(startSec, hs, strikeEnvelope(cfg, age, hs))
                        }
                        cur += 0.05 + 0.06 * ParticleNoise.u01(hs, 2)
                        sIdx++
                        j++
                    }
                    cur += (0.04 + 0.16 * ParticleNoise.u01(he, 2 + burst * 3)) * gapScale
                    burst++
                }
            }
            e++
        }
    }

    /** Heading of a strike's main channel (uniform within the spread): shared by the bolts and their light. */
    fun strikeHeading(cfg: ParticleEmitterConfig, dirRad: Float, hs: Int): Float =
        dirRad + (ParticleNoise.u01(hs, 20) - 0.5f) * cfg.spreadDeg * DEG

    /** The first strike of an epoch starts within this much of the epoch's start (speed-scaled seconds). */
    const val STRIKE_OPEN_SEC = 0.012

    fun strikeEnvelope(cfg: ParticleEmitterConfig, ageSec: Double, hs: Int): Float {
        val attack = 0.010
        val decay = strikeDecaySec(cfg)
        val dur = strikeDurationSec(cfg)
        var env = if (ageSec < attack) {
            val x = (ageSec / attack).toFloat()
            x * x * (3f - 2f * x)
        } else {
            exp(-(ageSec - attack) / decay).toFloat()
        }
        // About half of the strikes re-flash once (the "return stroke" flicker of real lightning).
        if (ParticleNoise.u01(hs, 3) < 0.5f) {
            val d = ((ageSec - 0.04 - 0.03 * ParticleNoise.u01(hs, 4)) / 0.011).toFloat()
            env += 0.6f * exp(-d * d)
        }
        val power = 0.65f + 0.5f * ParticleNoise.u01(hs, 1)
        val cut = ParticleLuts.smoothstep(dur.toFloat(), (dur * 0.72).toFloat(), ageSec.toFloat())
        return env * power * cut
    }

    // ---------------------------------------------------------------------------------------------
    // Light modulation per type.
    // ---------------------------------------------------------------------------------------------

    /** Fire flicker shared by the flame brightness and its light (about 0.55..1.15). */
    fun fireFlicker(seed: Int, t: Double, strength: Float = 1f): Float {
        val tf = (t % 10_000.0).toFloat()
        val ch = seed and 1023
        val n = 0.55f * ParticleNoise.noise1(tf * 6.3f, ch) + 0.3f * ParticleNoise.noise1(tf * 13.7f, ch + 1) +
            0.15f * ParticleNoise.noise1(tf * 29.0f, ch + 2)
        return 1f + strength * 0.42f * n
    }

    /** Sparks light: a steady trickle plus flashes from the bursts (0..~1.5). */
    fun sparksBurstLevel(cfg: ParticleEmitterConfig, t: Double): Float {
        var level = 0f
        val e0 = floor(t - 1.0).toLong()
        val e1 = floor(t).toLong()
        var e = e0
        while (e <= e1) {
            if (cfg.prewarm || e >= 0L) {
                val he = ParticleNoise.hash(cfg.seed, S_BURST, e)
                val nb = if (ParticleNoise.u01(he, 0) < 0.55f) 2 else 1
                for (b in 0 until nb) {
                    val bt = e + ParticleNoise.u01(he, 1 + b)
                    val age = t - bt
                    if (age >= 0.0 && (cfg.prewarm || bt >= 0.0)) level += exp(-age / 0.18).toFloat()
                }
            }
            e++
        }
        return level
    }

    fun lightModulation(cfg: ParticleEmitterConfig, t: Double, unit: Float, pose: ParticleEmitterPose): ParticleLightMod {
        val scale = pose.scale.coerceIn(0.25f, 4f)
        val tf = (t % 100_000.0).toFloat()
        val ch = cfg.seed and 1023
        // Without prewarm the effect builds up from sim time 0, and so does its light.
        val startup = if (cfg.prewarm) 1f else if (t <= 0.0) 0f else ParticleLuts.smoothstep(0f, 0.45f, t.toFloat())
        val dirRad = (cfg.directionDeg + pose.rotationDeg) * DEG
        return when (cfg.type) {
            ParticleType.FIRE -> {
                // The light sits in the flame body, about a third of the way up the flame.
                val lift = 0.14f * unit * scale * cfg.speed.coerceIn(0.5f, 1.6f)
                ParticleLightMod(fireFlicker(cfg.seed, t, 1.25f).coerceIn(0.35f, 1.5f), startup, cos(dirRad) * lift, sin(dirRad) * lift)
            }
            ParticleType.LIGHTNING -> {
                var sum = 0f
                var cx = 0f
                var cy = 0f
                val reach = 0.34f * unit * scale
                forEachActiveStrike(cfg, t) { _, hs, env ->
                    sum += env
                    // The light leans towards this strike's bolts (main channel, a third of the way out).
                    val a = strikeHeading(cfg, dirRad, hs)
                    cx += env * cos(a) * reach * 0.33f
                    cy += env * sin(a) * reach * 0.33f
                }
                val m = min(1.7f, sum * 1.1f)
                val dx = if (sum > 1e-4f) cx / sum else 0f
                val dy = if (sum > 1e-4f) cy / sum else 0f
                ParticleLightMod(m, startup, dx, dy)
            }
            ParticleType.ENERGY -> {
                val pulse = 0.80f + 0.20f * sin(TWO_PI * 1.3f * cfg.speed * tf) + 0.06f * ParticleNoise.noise1(tf * 3f, ch)
                ParticleLightMod(pulse, startup, 0f, 0f)
            }
            ParticleType.SPARKS -> {
                val m = 0.55f + 0.5f * min(1.6f, sparksBurstLevel(cfg, t)) + 0.08f * ParticleNoise.noise1(tf * 9f, ch)
                ParticleLightMod(m, startup, 0f, 0f)
            }
            ParticleType.MAGIC_DUST, ParticleType.EMBERS -> {
                val m = 0.9f + 0.1f * ParticleNoise.noise1(tf * 2.2f, ch) + 0.05f * ParticleNoise.noise1(tf * 5.1f, ch + 3)
                ParticleLightMod(m, startup, 0f, 0f)
            }
            else -> ParticleLightMod(1f, startup, 0f, 0f)
        }
    }

    /** Evenly distributed point in the unit disk from two uniforms (written to out[0], out[1]). */
    fun diskPoint(u1: Float, u2: Float, out: FloatArray) {
        val r = ParticleLuts.safeSqrt(u1)
        val a = u2 * TWO_PI
        out[0] = r * cos(a)
        out[1] = r * sin(a)
    }

    fun maxF(a: Float, b: Float): Float = max(a, b)
}
