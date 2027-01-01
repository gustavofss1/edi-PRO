package com.edipro.videoeditor.ai

import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_NORMAL
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_NORMAL
import com.edipro.videoeditor.ai.ParticleEffects.DEG
import com.edipro.videoeditor.ai.ParticleEffects.TWO_PI
import com.edipro.videoeditor.ai.ParticleEffects.blue
import com.edipro.videoeditor.ai.ParticleEffects.green
import com.edipro.videoeditor.ai.ParticleEffects.kinPos
import com.edipro.videoeditor.ai.ParticleEffects.red
import com.edipro.videoeditor.ai.ParticleGlowFx.lerp
import com.edipro.videoeditor.ai.ParticleNoise.s11
import com.edipro.videoeditor.ai.ParticleNoise.u01
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Normal-blended effects: smoke, snow, confetti, bubbles. */
internal object ParticleMatterFx {

    // ---------------------------------------------------------------------------------------------
    // SMOKE: big, soft, textured puffs (procedural billow sprites), slow buoyant rise, expanding
    // 1 -> 3.5x, slow rotation, low alpha, turbulent drift. Lit from above.
    // ---------------------------------------------------------------------------------------------

    fun smoke(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val life0 = 4.8 * cfg.lifetime
        val rate = min(16.0 * cfg.amount, 150.0 / life0)
        // When capped, fewer puffs each carry a little more density.
        val capBoost = (16.0 * cfg.amount / rate).toFloat().coerceIn(1f, 2.5f).pow(0.6f)
        val ch = (ctx.seed and 255) * 0.61f
        ctx.forEachBirth(rate, life0, ParticleEffects.S_MAIN) { _, birth, h ->
            val life = (life0 * (0.75 + 0.25 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            ctx.diskPointScaled(u01(h, 2), u01(h, 3), cfg.emitterRadius * u * s)
            val x0 = p.x + ctx.vec2[0]
            val y0 = p.y + ctx.vec2[1] * 0.6f
            val a = dir + s11(h, 4) * 0.5f * cfg.spreadDeg * DEG
            val sp = 0.13f * u * s * cfg.speed * (0.5f + u01(h, 5))
            val k = 0.45f
            // Initial push along the cone, buoyancy along the emission direction, and a slow sideways
            // drift so the plume widens as it rises.
            val push = kinPos(sp, 0f, k, age)
            val lift = kinPos(0f, 0.045f * u * s * cfg.gravity * cfg.speed.coerceIn(0.3f, 2f), k, age)
            val side = s11(h, 12) * 0.045f * u * s * cfg.speed * age
            var x = x0 + cos(a) * push + cos(dir) * lift - sin(dir) * side
            var y = y0 + sin(a) * push + sin(dir) * lift + cos(dir) * side
            val turb = 0.12f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 2.2f, age)
            if (turb > 0f) {
                val sc = 1f / (0.28f * u * s)
                ParticleNoise.curl2(x * sc, y * sc + tf * 0.05f, tf * 0.12f + ch, ctx.vec2, ctx.scratch3)
                x += ctx.vec2[0] * turb
                y += ctx.vec2[1] * turb
            }
            val grow = 1f + 4.5f * (1f - (1f - lu).pow(1.6f))
            val radius = 0.032f * u * cfg.size * s * grow * (0.8f + 0.4f * u01(h, 6))
            val rot = s11(h, 7) * 0.5f + s11(h, 8) * 0.25f * age
            val peak = (0.24f + 0.12f * u01(h, 9)) * cfg.intensity * capBoost
            val env = ParticleLuts.smoothstep(0f, 0.12f, lu) * (1f - ParticleLuts.smoothstep(0.2f, 1f, lu))
            val alpha = (peak * env).coerceAtMost(1f)
            val c = 0.7f * ParticleLuts.smoothstep(0f, 1f, lu)
            val shadeVar = 0.94f + 0.12f * u01(h, 10)
            val cr = lerp(pr, sr, c) * shadeVar
            val cg = lerp(pg, sg, c) * shadeVar
            val cb = lerp(pb, sb, c) * shadeVar
            ctx.out.puff(SOFT_NORMAL, x, y, radius, cr, cg, cb, alpha, rot, u01(h, 11) < 0.5f, (h ushr 5) % ParticleSmokeSprites.VARIANTS)
            ctx.particleCount++
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SNOW: soft flakes falling with sway, three parallax depth layers (size, speed, softness), over a
    // wide area emitter. Far flakes are drawn first.
    // ---------------------------------------------------------------------------------------------

    private val SNOW_SIZE = floatArrayOf(0.0021f, 0.0042f, 0.0088f)
    private val SNOW_SPEED = floatArrayOf(0.040f, 0.072f, 0.125f)
    private val SNOW_ALPHA = floatArrayOf(0.6f, 0.85f, 0.72f)
    private val SNOW_SOFT = floatArrayOf(0.45f, 0.5f, 1.0f)
    private val SNOW_SWAY = floatArrayOf(0.006f, 0.010f, 0.018f)
    private val SNOW_SHARE = floatArrayOf(0.5f, 0.33f, 0.17f)

    fun snow(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val life0 = 8.6 * cfg.lifetime
        val totalRate = min(110.0 * cfg.amount, 1200.0 / life0)
        val fall = 0.35f + 0.65f * cfg.gravity
        for (layer in 0..2) {
            val rate = totalRate * SNOW_SHARE[layer]
            ctx.forEachBirth(rate, life0, ParticleEffects.S_MAIN + layer * 10) { _, birth, h ->
                val life = (life0 * (0.76 + 0.24 * u01(h, 1))).toFloat()
                val age = (t - birth).toFloat()
                if (age >= life) return@forEachBirth
                val lu = age / life
                val p = ctx.birthPose(birth)
                if (!p.visible) return@forEachBirth
                val s = p.scale
                ctx.diskPointScaled(u01(h, 2), u01(h, 3), cfg.emitterRadius * u * s)
                val x0 = p.x + ctx.vec2[0]
                val y0 = p.y + ctx.vec2[1]
                val a = (cfg.directionDeg + p.rotationDeg) * DEG + s11(h, 4) * 0.5f * cfg.spreadDeg * DEG
                val sp = SNOW_SPEED[layer] * u * s * cfg.speed * (0.85f + 0.3f * u01(h, 5)) * fall
                var x = x0 + cos(a) * sp * age
                var y = y0 + sin(a) * sp * age
                val swayAmp = SNOW_SWAY[layer] * u * s * (0.5f + 0.5f * cfg.turbulence)
                x += swayAmp * sin(TWO_PI * (0.2f + 0.35f * u01(h, 6)) * age + u01(h, 7) * TWO_PI)
                val turb = 0.02f * u * s * cfg.turbulence
                if (turb > 0f) {
                    val sc = 1f / (0.3f * u * s)
                    ParticleNoise.curl2(x * sc, y * sc, tf * 0.1f + (ctx.seed and 255), ctx.vec2, ctx.scratch3)
                    x += ctx.vec2[0] * turb
                    y += ctx.vec2[1] * turb
                }
                val env = ParticleLuts.smoothstep(0f, 0.1f, lu) * (1f - ParticleLuts.smoothstep(0.85f, 1f, lu))
                val alpha = (SNOW_ALPHA[layer] * env * cfg.intensity * (0.8f + 0.2f * u01(h, 8))).coerceAtMost(1f)
                val tint = when (layer) { 0 -> 0.6f; 1 -> 0.3f; else -> 0.08f }
                val dim = when (layer) { 0 -> 0.9f; 1 -> 0.96f; else -> 1f }
                val w = SNOW_SIZE[layer] * u * cfg.size * s * (0.75f + 0.5f * u01(h, 9))
                ctx.out.dot(FINE_NORMAL, x, y, w, lerp(pr, sr, tint) * dim, lerp(pg, sg, tint) * dim, lerp(pb, sb, tint) * dim,
                    alpha, SNOW_SOFT[layer])
                ctx.particleCount++
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // CONFETTI: periodic bursts of small rectangles tumbling in 3D (width follows the flip), air drag,
    // gravity and flutter. Multi-colour palette from the two colours plus hue shifts.
    // ---------------------------------------------------------------------------------------------

    fun confetti(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val palette = confettiPalette(cfg.colorArgb, cfg.secondaryColorArgb)
        val life0 = 4.2 * cfg.lifetime
        val period = 2.8
        val perBurst = (90f * cfg.amount).roundToInt().coerceIn(8, 270)
        val k0 = floor((t - life0 - 0.2) / period).toLong() - 1L
        val k1 = floor(t / period).toLong()
        for (kb in k0..k1) {
            if (!ctx.prewarm && kb < 0L) continue
            val hb = ParticleNoise.hash(ctx.seed, ParticleEffects.S_BURST, kb)
            val bt = kb * period + if (kb == 0L) 0.0 else u01(hb, 0) * 0.25 * period
            if (bt > t || t - bt > life0 + 0.2) continue
            for (j in 0 until perBurst) {
                val h = ParticleNoise.hash(ctx.seed, ParticleEffects.S_MAIN, kb * 4096L + j)
                val birth = bt + u01(h, 0) * 0.08
                val life = (life0 * (0.7 + 0.3 * u01(h, 1))).toFloat()
                val age = (t - birth).toFloat()
                if (age < 0f || age >= life) continue
                val lu = age / life
                val p = ctx.birthPose(birth)
                if (!p.visible) continue
                val s = p.scale
                val a = (cfg.directionDeg + p.rotationDeg) * DEG + s11(h, 2) * 0.5f * cfg.spreadDeg * DEG
                val sp = (0.8f + 1.3f * u01(h, 3).pow(0.7f)) * u * s * cfg.speed
                val g = 0.42f * u * s * cfg.gravity
                val k = 2.4f
                ctx.diskPointScaled(u01(h, 4), u01(h, 5), cfg.emitterRadius * u * s)
                // Flutter: sideways sway that grows as the piece slows down and starts to fall.
                val fl = 0.03f * u * s * (0.5f + 0.5f * cfg.turbulence) * ParticleLuts.smoothstep(0.2f, 1.2f, age)
                val x = p.x + ctx.vec2[0] + kinPos(cos(a) * sp, 0f, k, age) +
                    fl * sin(TWO_PI * (0.6f + 1.0f * u01(h, 6)) * age + u01(h, 7) * TWO_PI)
                val y = p.y + ctx.vec2[1] + kinPos(sin(a) * sp, g, k, age)
                val spin = (1.5f + 5f * u01(h, 8)) * (if (u01(h, 9) < 0.5f) -1f else 1f)
                val ang = u01(h, 10) * TWO_PI + spin * age
                val flip = u01(h, 11) * TWO_PI + (4f + 8f * u01(h, 12)) * age
                val cf = cos(flip)
                val square = u01(h, 13) < 0.22f
                val hx0 = (0.011f + 0.007f * u01(h, 14)) * u * cfg.size * s
                val hy = if (square) hx0 * 0.85f else hx0 * (0.42f + 0.2f * u01(h, 15))
                val hx = hx0 * max(0.08f, abs(cf))
                val ci = ((h ushr 7) % (palette.size / 3)) * 3
                val shade = if (cf >= 0f) 1f else 0.72f
                val spec = 0.35f * abs(cf).pow(12f)
                val env = ParticleLuts.smoothstep(0f, 0.03f, age) * (1f - ParticleLuts.smoothstep(0.85f, 1f, lu))
                val alpha = (cfg.intensity * env).coerceAtMost(1f)
                ctx.out.rect(FINE_NORMAL, x, y, hx, hy,
                    min(1f, palette[ci] * shade + spec), min(1f, palette[ci + 1] * shade + spec), min(1f, palette[ci + 2] * shade + spec),
                    alpha, ang)
                ctx.particleCount++
            }
        }
    }

    /** Six vivid colours: the two colours plus hue-shifted variants (flat r,g,b triples). */
    private fun confettiPalette(c1: Long, c2: Long): FloatArray {
        val a = floatArrayOf(red(c1), green(c1), blue(c1))
        val b = floatArrayOf(red(c2), green(c2), blue(c2))
        val out = FloatArray(18)
        val tmp = FloatArray(3)
        fun put(i: Int, rgb: FloatArray) {
            // Push towards vivid: stretch saturation a little and keep brightness up.
            val mx = max(rgb[0], max(rgb[1], rgb[2]))
            val mn = min(rgb[0], min(rgb[1], rgb[2]))
            val lift = if (mx < 0.85f && mx > 0.05f) 0.85f / mx else 1f
            for (c in 0..2) {
                var v = rgb[c] * lift
                if (mx - mn > 0.08f) v = mn * lift + (v - mn * lift) * 1.1f
                out[i * 3 + c] = v.coerceIn(0f, 1f)
            }
        }
        put(0, a)
        put(1, b)
        ParticleEffects.hueRotate(a, 55f, tmp); put(2, tmp)
        ParticleEffects.hueRotate(b, -65f, tmp); put(3, tmp)
        ParticleEffects.hueRotate(a, 175f, tmp); put(4, tmp)
        ParticleEffects.hueRotate(b, 120f, tmp); put(5, tmp)
        return out
    }

    // ---------------------------------------------------------------------------------------------
    // BUBBLES: thin iridescent rims with a specular highlight, rising and wobbling, popping at the end
    // of their life with a quick ring expansion and a few droplets.
    // ---------------------------------------------------------------------------------------------

    fun bubbles(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val life0 = 5.5 * cfg.lifetime
        val rate = min(3.6 * cfg.amount, 60.0 / life0)
        ctx.forEachBirth(rate, life0, ParticleEffects.S_MAIN) { _, birth, h ->
            val life = (life0 * (0.65 + 0.35 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            ctx.diskPointScaled(u01(h, 2), u01(h, 3), cfg.emitterRadius * u * s)
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            val a = dir + s11(h, 4) * 0.5f * cfg.spreadDeg * DEG
            val sp = (0.07f + 0.08f * u01(h, 5)) * u * s * cfg.speed
            val k = 0.3f
            val lift = 0.012f * u * s * cfg.gravity
            val wob = 0.034f * u * s * (0.4f + 0.6f * cfg.turbulence)
            val side = s11(h, 11) * 0.06f * u * s * cfg.speed * age
            val x = p.x + ctx.vec2[0] + kinPos(cos(a) * sp, cos(dir) * lift, k, age) - sin(dir) * side +
                wob * sin(TWO_PI * (0.22f + 0.3f * u01(h, 6)) * age + u01(h, 7) * TWO_PI)
            val y = p.y + ctx.vec2[1] + kinPos(sin(a) * sp, sin(dir) * lift, k, age) + cos(dir) * side +
                wob * 0.35f * sin(TWO_PI * (0.55f + 0.5f * u01(h, 8)) * age)
            val baseR = (0.02f + 0.03f * u01(h, 9)) * u * cfg.size * s * (0.82f + 0.18f * ParticleLuts.smoothstep(0f, 0.1f, lu))
            val popStart = 0.93f
            val pop = if (lu > popStart) (lu - popStart) / (1f - popStart) else 0f
            val radius = baseR * (1f + 0.45f * pop)
            val fade = ParticleLuts.smoothstep(0f, 0.06f, lu) * cfg.intensity
            val rimA = (0.55f * fade * (1f - pop).pow(1.5f)).coerceAtMost(1f)
            val filmA = (0.07f * fade * (1f - pop)).coerceAtMost(1f)
            val hlA = (0.9f * fade * (1f - pop) * (1f - pop)).coerceAtMost(1f)
            val rimW = max(0.6f, radius * 0.05f * (1f - 0.6f * pop))
            val hue = u01(h, 10) + tf * 0.12f + lu * 0.8f
            ctx.out.ring(FINE_NORMAL, x, y, radius, rimW, pr, pg, pb, rimA, filmA, hlA, hue, 0.5f, sr, sg, sb)
            if (pop > 0f) {
                // Droplets thrown off the rim.
                for (d in 0 until 7) {
                    val da = u01(h, 20 + d) * TWO_PI
                    val dr = radius * (1f + 0.9f * pop)
                    val dw = max(0.5f, baseR * 0.06f)
                    ctx.out.dot(FINE_NORMAL, x + cos(da) * dr, y + sin(da) * dr, dw, lerp(pr, sr, 0.5f), lerp(pg, sg, 0.5f),
                        lerp(pb, sb, 0.5f), 0.7f * fade * (1f - pop), 0.3f)
                }
            }
            ctx.particleCount++
        }
    }
}
