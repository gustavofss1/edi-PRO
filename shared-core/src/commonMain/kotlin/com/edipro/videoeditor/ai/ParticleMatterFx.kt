package com.edipro.videoeditor.ai

import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_NORMAL
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_NORMAL
import com.edipro.videoeditor.ai.ParticleEffects.DEG
import com.edipro.videoeditor.ai.ParticleEffects.TWO_PI
import com.edipro.videoeditor.ai.ParticleEffects.blue
import com.edipro.videoeditor.ai.ParticleEffects.green
import com.edipro.videoeditor.ai.ParticleEffects.kinPos
import com.edipro.videoeditor.ai.ParticleEffects.kinVel
import com.edipro.videoeditor.ai.ParticleEffects.red
import com.edipro.videoeditor.ai.ParticleGlowFx.lerp
import com.edipro.videoeditor.ai.ParticleNoise.s11
import com.edipro.videoeditor.ai.ParticleNoise.u01
import kotlin.math.abs
import kotlin.math.atan2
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
    // 1 -> 3.5x, low alpha, turbulent drift. Young puffs turn slowly; older ones align with the flow and
    // stretch along it into wisps. Lit from above whatever their rotation; the renderer adds a
    // full-resolution, flow-aligned texture on top.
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
        // A puff's overall opacity (its alpha times its sprite's mean density) is SMOKE_OPACITY to
        // SMOKE_OPACITY + SMOKE_OPACITY_VAR at the default intensity, so overlapping puffs build the body;
        // its densest texel never goes above SMOKE_MAX_ALPHA, whatever the intensity.
        val densityK = min(cfg.intensity * capBoost, SMOKE_MAX_GAIN)
        val spriteMean = ParticleSmokeSprites.sprites.mean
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
            val liftAcc = 0.045f * u * s * cfg.gravity * cfg.speed.coerceIn(0.3f, 2f)
            val push = kinPos(sp, 0f, k, age)
            val lift = kinPos(0f, liftAcc, k, age)
            val sideV = s11(h, 12) * 0.045f * u * s * cfg.speed
            val side = sideV * age
            var x = x0 + cos(a) * push + cos(dir) * lift - sin(dir) * side
            var y = y0 + sin(a) * push + sin(dir) * lift + cos(dir) * side
            // Velocity (for the flow direction the old puffs stretch along).
            val vPush = kinVel(sp, 0f, k, age)
            val vLift = kinVel(0f, liftAcc, k, age)
            var vx = cos(a) * vPush + cos(dir) * vLift - sin(dir) * sideV
            var vy = sin(a) * vPush + sin(dir) * vLift + cos(dir) * sideV
            val turb = 0.12f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 2.2f, age)
            if (turb > 0f) {
                val sc = 1f / (0.28f * u * s)
                ParticleNoise.curl2(x * sc, y * sc + tf * 0.05f, tf * 0.12f + ch, ctx.vec2, ctx.scratch3)
                x += ctx.vec2[0] * turb
                y += ctx.vec2[1] * turb
                // The curl field also bends the local flow.
                vx += ctx.vec2[0] * turb * 0.6f
                vy += ctx.vec2[1] * turb * 0.6f
            }
            val radius = 0.04f * u * ctx.sizeK(s) * smokeGrow(lu) * (0.8f + 0.4f * u01(h, 6))
            // Young puffs turn slowly on their own; older ones line up with the flow and stretch along it.
            val align = ParticleLuts.smoothstep(0.12f, 0.6f, lu)
            val flow = if (vx * vx + vy * vy > 1e-6f) atan2(vy, vx) else dir
            val spin = s11(h, 7) * 0.9f + s11(h, 8) * 0.25f * age
            val rot = flow + spin * (1f - align)
            val stretch = 1f + (0.7f + 0.9f * u01(h, 13)) * ParticleLuts.smoothstep(0.2f, 1f, lu)
            val variant = (h ushr 5) % ParticleSmokeSprites.VARIANTS
            val opacity = (SMOKE_OPACITY + SMOKE_OPACITY_VAR * u01(h, 9)) * densityK
            val env = ParticleLuts.smoothstep(0f, 0.12f, lu) * (1f - ParticleLuts.smoothstep(0.2f, 1f, lu))
            val alpha = (opacity / spriteMean[variant] * env).coerceAtMost(SMOKE_MAX_ALPHA)
            val c = 0.45f * ParticleLuts.smoothstep(0f, 1f, lu)
            val shadeVar = 0.94f + 0.12f * u01(h, 10)
            val cr = lerp(pr, sr, c) * shadeVar
            val cg = lerp(pg, sg, c) * shadeVar
            val cb = lerp(pb, sb, c) * shadeVar
            ctx.out.puff(SOFT_NORMAL, x, y, radius, cr, cg, cb, alpha, rot, u01(h, 11) < 0.5f, variant, stretch)
            ctx.particleCount++
        }
    }

    /** Base peak alpha of a smoke puff, the most intensity/cap can raise it by, and its hard ceiling. */
    /** Overall opacity of a smoke puff at the default intensity (spec: low alpha, 0.08 to 0.18). */
    const val SMOKE_OPACITY = 0.085f
    const val SMOKE_OPACITY_VAR = 0.035f
    /** Intensity (times the density boost of a capped rate) stops adding density here. */
    private const val SMOKE_MAX_GAIN = 1.45f
    /** Alpha of a puff's densest texel never goes above this: smoke stays see-through. */
    const val SMOKE_MAX_ALPHA = 0.5f

    /** How much a smoke puff has grown at life fraction [lu]: 1 at birth to 3.5 at the end, fast at first. */
    fun smokeGrow(lu: Float): Float = 1f + 2.5f * (1f - (1f - lu.coerceIn(0f, 1f)).pow(1.6f))

    // ---------------------------------------------------------------------------------------------
    // SNOW: soft flakes falling with sway, three parallax depth layers (size, speed, softness). The
    // emitter is an area centred on the emitter position, emitterRadius x the canvas size across each
    // axis (the default 0.5 covers the whole frame, any aspect ratio). Flakes fall through it and wrap
    // around, fading out in a margin outside the area, so the snowfall is uniform and has no visible edge
    // inside the frame. Far flakes are drawn first.
    // ---------------------------------------------------------------------------------------------

    private val SNOW_SIZE = floatArrayOf(0.0021f, 0.0042f, 0.0088f)
    private val SNOW_SPEED = floatArrayOf(0.040f, 0.072f, 0.125f)
    private val SNOW_ALPHA = floatArrayOf(0.6f, 0.85f, 0.72f)
    private val SNOW_SOFT = floatArrayOf(0.45f, 0.5f, 1.0f)
    private val SNOW_SWAY = floatArrayOf(0.006f, 0.010f, 0.018f)
    private val SNOW_SHARE = floatArrayOf(0.5f, 0.33f, 0.17f)
    /** Fade margin outside the area, in U (also where flakes wrap around). */
    private const val SNOW_MARGIN = 0.07f
    /** Area (in U², margins included) that gets 110 flakes per second at amount 1. */
    private const val SNOW_AREA_REF = 1.75f

    fun snow(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val life0 = 8.6 * cfg.lifetime
        // Births scale with the area so the density does not depend on the aspect ratio (the emitter's
        // scale is left out: it changes over time, and the birth schedule must not).
        val radius = max(cfg.emitterRadius, 0.02f)
        val refW = 2f * radius * ctx.canvasW + 2f * SNOW_MARGIN * u
        val refH = 2f * radius * ctx.canvasH + 2f * SNOW_MARGIN * u
        val areaU2 = refW * refH / (u * u)
        val totalRate = min(110.0 * cfg.amount * areaU2 / SNOW_AREA_REF, 1380.0 / life0)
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
                val m = SNOW_MARGIN * u * s
                val hw = radius * ctx.canvasW * s + m
                val hh = radius * ctx.canvasH * s + m
                val a = (cfg.directionDeg + p.rotationDeg) * DEG + s11(h, 4) * 0.5f * cfg.spreadDeg * DEG
                val sp = SNOW_SPEED[layer] * u * s * cfg.speed * (0.85f + 0.3f * u01(h, 5)) * fall
                // Position inside the area (origin at its top-left corner), moving and wrapping around.
                val ax = wrap(u01(h, 2) * 2f * hw + cos(a) * sp * age, 2f * hw)
                val ay = wrap(u01(h, 3) * 2f * hh + sin(a) * sp * age, 2f * hh)
                val edge = edgeFade(ax, 2f * hw, m) * edgeFade(ay, 2f * hh, m)
                if (edge <= 0f) return@forEachBirth
                var x = p.x - hw + ax
                var y = p.y - hh + ay
                val swayAmp = SNOW_SWAY[layer] * u * s * (0.5f + 0.5f * cfg.turbulence)
                val sway = swayAmp * sin(TWO_PI * (0.2f + 0.35f * u01(h, 6)) * age + u01(h, 7) * TWO_PI)
                // Sway across the fall direction.
                x += -sin(a) * sway
                y += cos(a) * sway
                val turb = 0.02f * u * s * cfg.turbulence
                if (turb > 0f) {
                    val sc = 1f / (0.3f * u * s)
                    ParticleNoise.curl2(x * sc, y * sc, tf * 0.1f + (ctx.seed and 255), ctx.vec2, ctx.scratch3)
                    x += ctx.vec2[0] * turb
                    y += ctx.vec2[1] * turb
                }
                val env = ParticleLuts.smoothstep(0f, 0.1f, lu) * (1f - ParticleLuts.smoothstep(0.85f, 1f, lu))
                val alpha = (SNOW_ALPHA[layer] * env * edge * cfg.intensity * (0.8f + 0.2f * u01(h, 8))).coerceAtMost(1f)
                val tint = when (layer) { 0 -> 0.6f; 1 -> 0.3f; else -> 0.08f }
                val dim = when (layer) { 0 -> 0.9f; 1 -> 0.96f; else -> 1f }
                val w = SNOW_SIZE[layer] * u * ctx.sizeK(s) * (0.75f + 0.5f * u01(h, 9))
                ctx.out.dot(FINE_NORMAL, x, y, w, lerp(pr, sr, tint) * dim, lerp(pg, sg, tint) * dim, lerp(pb, sb, tint) * dim,
                    alpha, SNOW_SOFT[layer])
                ctx.particleCount++
            }
        }
    }

    /** [v] wrapped into [0, period). */
    private fun wrap(v: Float, period: Float): Float {
        if (period <= 0f) return 0f
        val r = v - floor(v / period) * period
        return if (r >= period) 0f else r
    }

    /** 0 at both ends of [0, size], 1 once [margin] inside. */
    private fun edgeFade(v: Float, size: Float, margin: Float): Float =
        ParticleLuts.smoothstep(0f, margin, v) * ParticleLuts.smoothstep(0f, margin, size - v)

    // ---------------------------------------------------------------------------------------------
    // CONFETTI: periodic bursts of paper pieces (squares, strips and a few long streamers, mostly small)
    // tumbling in 3D (width follows the flip), with air drag, gravity and flutter. Shaded by the flip: a face
    // turned to the light is bright, the back is darker and duller, and a glint flashes as a face passes the
    // mirror angle; motion-blurred along its velocity. Palette from the two colours plus hue shifts.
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
                val flF = TWO_PI * (0.6f + 1.0f * u01(h, 6))
                val flP = u01(h, 7) * TWO_PI
                val x = p.x + ctx.vec2[0] + kinPos(cos(a) * sp, 0f, k, age) + fl * sin(flF * age + flP)
                val y = p.y + ctx.vec2[1] + kinPos(sin(a) * sp, g, k, age)
                val vx = kinVel(cos(a) * sp, 0f, k, age) + fl * flF * cos(flF * age + flP)
                val vy = kinVel(sin(a) * sp, g, k, age)
                val spin = (1.5f + 5f * u01(h, 8)) * (if (u01(h, 9) < 0.5f) -1f else 1f)
                val ang = u01(h, 10) * TWO_PI + spin * age
                val flip = u01(h, 11) * TWO_PI + (4f + 8f * u01(h, 12)) * age
                val cf = cos(flip)
                // Size and shape: mostly small pieces, some big; squares, strips and a few long streamers.
                val kind = u01(h, 13)
                val size = (0.0075f + 0.013f * u01(h, 14).pow(1.5f)) * u * ctx.sizeK(s)
                val hx0 = if (kind < 0.92f) size else size * 1.8f
                val hy = when {
                    kind < 0.22f -> size * (0.8f + 0.2f * u01(h, 15))
                    kind < 0.92f -> size * (0.3f + 0.32f * u01(h, 15))
                    else -> size * (0.14f + 0.08f * u01(h, 15))
                }
                val hx = hx0 * max(0.08f, abs(cf))
                val ci = ((h ushr 7) % (palette.size / 3)) * 3
                // Flip shading: the visible face's tilt towards the light sets its brightness; the back is darker
                // and duller; a glint when the face passes the mirror angle.
                val facing = abs(cf)
                val front = cf >= 0f
                val diffuse = if (front) 0.52f + 0.48f * facing else 0.36f + 0.3f * facing
                val dull = if (front) 0f else 0.35f
                val gm = cos(flip - (0.45f + 0.5f * u01(h, 16)))
                var spec = 0f
                if (gm > 0f) {
                    val g2 = gm * gm
                    val g8 = g2 * g2 * g2 * g2
                    spec = (if (front) 0.55f else 0.2f) * g8 * g8 * g8
                }
                var cr = palette[ci]
                var cg = palette[ci + 1]
                var cb = palette[ci + 2]
                if (dull > 0f) {
                    val grey = 0.3f * cr + 0.59f * cg + 0.11f * cb
                    cr = lerp(cr, grey, dull); cg = lerp(cg, grey, dull); cb = lerp(cb, grey, dull)
                }
                val env = ParticleLuts.smoothstep(0f, 0.03f, age) * (1f - ParticleLuts.smoothstep(0.85f, 1f, lu))
                val alpha = (cfg.intensity * env).coerceAtMost(1f)
                ctx.out.rect(FINE_NORMAL, x, y, hx, hy,
                    min(1f, cr * diffuse + spec), min(1f, cg * diffuse + spec), min(1f, cb * diffuse + spec),
                    alpha, ang, vx * CONFETTI_SHUTTER, vy * CONFETTI_SHUTTER)
                ctx.particleCount++
            }
        }
    }

    /** Seconds of motion a confetti piece is blurred over (about a 1/50 s shutter). */
    private const val CONFETTI_SHUTTER = 0.02f
    /** Saturation kept from the palette colours. */
    private const val CONFETTI_SATURATION = 0.82f

    /** Six vivid colours: the two colours plus hue-shifted variants (flat r,g,b triples). */
    private fun confettiPalette(c1: Long, c2: Long): FloatArray {
        val a = floatArrayOf(red(c1), green(c1), blue(c1))
        val b = floatArrayOf(red(c2), green(c2), blue(c2))
        val out = FloatArray(18)
        val tmp = FloatArray(3)
        fun put(i: Int, rgb: FloatArray) {
            // Printed paper, not neon: keep the brightness up but pull saturation back a little (the flip
            // shading adds the contrast).
            val mx = max(rgb[0], max(rgb[1], rgb[2]))
            val lift = if (mx < 0.82f && mx > 0.05f) 0.82f / mx else 1f
            val top = mx * lift
            for (c in 0..2) {
                val v = rgb[c] * lift
                out[i * 3 + c] = (top - (top - v) * CONFETTI_SATURATION).coerceIn(0f, 1f)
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
            val baseR = (0.02f + 0.03f * u01(h, 9)) * u * ctx.sizeK(s) * (0.82f + 0.18f * ParticleLuts.smoothstep(0f, 0.1f, lu))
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
