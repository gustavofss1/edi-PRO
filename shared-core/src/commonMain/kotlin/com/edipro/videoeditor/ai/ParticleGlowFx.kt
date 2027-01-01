package com.edipro.videoeditor.ai

import com.edipro.videoeditor.ai.ParticleEffects.DEG
import com.edipro.videoeditor.ai.ParticleEffects.TWO_PI
import com.edipro.videoeditor.ai.ParticleEffects.blue
import com.edipro.videoeditor.ai.ParticleEffects.green
import com.edipro.videoeditor.ai.ParticleEffects.kinPos
import com.edipro.videoeditor.ai.ParticleEffects.kinVel
import com.edipro.videoeditor.ai.ParticleEffects.red
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.FINE_ADD
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_ADD
import com.edipro.videoeditor.ai.ParticleDrawList.Companion.SOFT_NORMAL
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
import kotlin.math.sqrt

/** Glowing (additive) effects: fire, lightning, energy, sparks, magic dust, embers. */
internal object ParticleGlowFx {

    // ---------------------------------------------------------------------------------------------
    // FIRE: a full flame body of many soft, elongated additive blobs rising with buoyancy (the renderer
    // turns their density into crisp, licking edges with a white-yellow core, orange body and red tips),
    // tongues that pinch off and rise, embers escaping upwards, thin dark smoke above, all lit by a
    // shared flicker.
    // ---------------------------------------------------------------------------------------------

    fun fire(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val out = ctx.out
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        // Deep and dark ends of the ramp: powers raise saturation (orange -> red, blue -> deep blue).
        val dr = pr.pow(1.6f) * 0.85f; val dg = pg.pow(1.6f) * 0.85f; val db = pb.pow(1.6f) * 0.85f
        val kr = pr.pow(2.4f) * 0.38f; val kg = pg.pow(2.4f) * 0.38f; val kb = pb.pow(2.4f) * 0.38f
        val flickNow = ParticleEffects.fireFlicker(ctx.seed, t)
        val speedK = cfg.speed.coerceIn(0.3f, 2.5f)
        val ch = (ctx.seed and 1023).toFloat()
        val baseHalf = max(cfg.emitterRadius, 0.01f) * u * FIRE_BASE
        val flameLen = FIRE_LENGTH * u
        val heightK = (0.55f + 0.45f * cfg.gravity) * cfg.lifetime.pow(0.35f) * speedK.pow(0.3f)

        // Thin dark smoke rising from the flame tips (drawn first, behind the flames).
        val smokeLife = 2.8 * cfg.lifetime
        val smokeRate = min(12.0 * cfg.amount, 50.0 / smokeLife)
        ctx.forEachBirth(smokeRate, smokeLife, ParticleEffects.S_SECOND) { _, birth, h ->
            val life = smokeLife * (0.75 + 0.25 * u01(h, 1))
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = (age / life).toFloat()
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            val cd = cos(dir)
            val sd = sin(dir)
            val start = flameLen * s * heightK * (0.5f + 0.25f * u01(h, 2))
            val lat = s11(h, 3) * 0.03f * u * s
            val rise = start + kinPos(0.11f * u * s * speedK, 0.04f * u * s * cfg.gravity, 0.45f, age)
            val side = kinPos(s11(h, 4) * 0.035f * u * s, 0f, 0.6f, age)
            var x = p.x + cd * rise - sd * (lat + side)
            var y = p.y + sd * rise + cd * (lat + side)
            val turb = 0.07f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 1.5f, age)
            if (turb > 0f) {
                val sc = 1f / (0.2f * u * s)
                ParticleNoise.curl2(x * sc, y * sc + tf * 0.2f, tf * 0.2f + ch, ctx.vec2, ctx.scratch3)
                x += ctx.vec2[0] * turb
                y += ctx.vec2[1] * turb
            }
            val radius = 0.045f * u * cfg.size * s * (1f + 2.6f * (1f - (1f - lu) * (1f - lu))) * (0.8f + 0.4f * u01(h, 5))
            val alpha = 0.04f * cfg.intensity * ParticleLuts.smoothstep(0f, 0.15f, lu) * (1f - ParticleLuts.smoothstep(0.2f, 1f, lu))
            val cr = 0.2f + 0.04f * pr
            val cg = 0.185f + 0.03f * pg
            val cb = 0.175f + 0.02f * pb
            val rot = s11(h, 6) * 0.6f + s11(h, 7) * 0.3f * age
            out.puff(SOFT_NORMAL, x, y, radius, cr, cg, cb, alpha, rot, u01(h, 8) < 0.5f, (h ushr 3) % ParticleSmokeSprites.VARIANTS)
            ctx.particleCount++
        }

        // Flame body: soft additive blobs rising along flame-shaped paths. Low in the flame they fill one
        // wide body; higher up each blob converges into one of a few tongues, each with its own sway and
        // its own flickering height, so the top splits into licking tongues. A density wave travelling up
        // each tongue pinches it into pieces that break away. The renderer reads the blob density as flame
        // temperature (dense base: white-yellow core; thinning tongues: orange, then red tips) with a crisp
        // edge where the density falls off.
        val life0 = 0.8 * cfg.lifetime / speedK.pow(0.6f)
        val rate = min(FIRE_RATE * cfg.amount, FIRE_MAX_LIVE / life0)
        // When the rate is capped, each particle carries more heat so the flame keeps its look.
        val capBoost = (FIRE_RATE * cfg.amount / rate).toFloat().coerceIn(1f, 3f)
        val turb = cfg.turbulence
        ctx.forEachBirth(rate, life0, ParticleEffects.S_MAIN) { _, birth, h ->
            val life = (life0 * (0.75 + 0.25 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG + s11(h, 2) * 0.1f * cfg.spreadDeg * DEG
            val cd = cos(dir)
            val sd = sin(dir)
            val half = baseHalf * s
            // Place across the flame (-1..1, denser in the middle) and the tongue lane it ends up in.
            val latN = u01(h, 4) + u01(h, 5) - 1f
            val q = ((latN + 1f) * 0.5f * FIRE_TONGUES).coerceIn(0f, FIRE_TONGUES - 1e-3f)
            val lane = q.toInt()
            val inLane = q - lane - 0.5f
            val laneC = (lane + 0.5f) / FIRE_TONGUES * 2f - 1f
            // Each tongue has its own height, breathing with its own flicker; inner tongues reach higher.
            val laneH = (1f - 0.38f * abs(laneC)) * (0.85f + 0.3f * u01(ParticleNoise.hash(ctx.seed, lane, 77L), 0))
            val gust = ParticleEffects.fireFlicker(ctx.seed + 131 * (lane + 1), birth)
            val hMax = flameLen * s * heightK * laneH * gust * (0.74f + 0.4f * u01(h, 3))
            val along0 = s11(h, 6) * half * 0.15f
            val phase = lane * 3.7f + ch
            val fl = flameLen * s
            flamePoint(p.x, p.y, cd, sd, hMax, half, along0, latN, laneC, inLane, phase, lu, tf, ch, speedK, turb, fl, ctx.vec2)
            val x = ctx.vec2[0]
            val y = ctx.vec2[1]
            flamePoint(p.x, p.y, cd, sd, hMax, half, along0, latN, laneC, inLane, phase, max(0f, lu - 0.1f), tf, ch, speedK, turb, fl, ctx.vec2)
            var bx = ctx.vec2[0]
            var by = ctx.vec2[1]
            val w = FIRE_BLOB * u * cfg.size * s * (0.75f + 0.5f * u01(h, 7)) * (1f - 0.62f * lu) *
                (0.65f + 0.35f * ParticleLuts.smoothstep(0f, 0.1f, lu))
            // Stretch along the local flow, more as the gas speeds up: smooth, upright tongues.
            val dx = x - bx
            val dy = y - by
            val d = sqrt(dx * dx + dy * dy)
            val maxLen = w * (1.3f + 2.2f * lu)
            if (d > maxLen) {
                bx = x - dx / d * maxLen
                by = y - dy / d * maxLen
            }
            // Pinch: a wave of low density travels up each tongue with the flow and cuts it into pieces.
            val hn = lu.pow(1.2f) * hMax / fl
            val pn = ParticleNoise.noise3(hn * 3.4f - tf * 4.6f * speedK, phase * 0.61f, tf * 0.7f)
            val pinch = 1f - 0.75f * ParticleLuts.smoothstep(0.35f, 0.85f, lu) * ParticleLuts.clamp01(0.5f + 1.5f * pn)
            // Inner structure: brighter and darker streaks rising through the body.
            val sideN = (x - p.x) * -sd + (y - p.y) * cd
            val streaks = 0.78f + 0.44f * ParticleLuts.clamp01(0.5f + ParticleNoise.noise3(sideN / (0.55f * half), hn * 4.2f - tf * 3.8f * speedK, tf * 0.5f + ch))
            val inten = FIRE_HEAT * capBoost * cfg.intensity * flickNow * pinch * streaks *
                ParticleLuts.smoothstep(0f, 0.06f, lu) * (1f - lu).pow(0.6f)
            // Blob colours only tint the glow around the flame (the flame itself is coloured by its heat):
            // warm at the base, deeper red higher up. Normalised, so the heat is carried by [inten] alone.
            val heat = (0.35f + 0.6f * lu + 0.15f * abs(latN)).coerceIn(0f, 1f)
            val ramp0 = ctx.colorA
            val ramp1 = ctx.colorB
            fireRamp((heat - 0.03f).coerceIn(0f, 1f), sr, sg, sb, pr, pg, pb, dr, dg, db, kr, kg, kb, ramp0)
            fireRamp((heat + 0.03f).coerceIn(0f, 1f), sr, sg, sb, pr, pg, pb, dr, dg, db, kr, kg, kb, ramp1)
            normalizeMax(ramp0)
            normalizeMax(ramp1)
            // Narrower at the leading end, so tongues end in points rather than round blobs.
            out.streak(
                SOFT_ADD, bx, by, x, y, w, w * (0.9f - 0.35f * lu),
                ramp0[0], ramp0[1], ramp0[2], ramp1[0], ramp1[1], ramp1[2],
                inten, inten * (0.92f - 0.2f * lu), true
            )
            ctx.particleCount++
        }

        // Embers escaping the flame: born inside it, carried up by the hot air, wobbling and flickering
        // as they cool from the hot colour to deep red.
        val emberLife = 2.3 * cfg.lifetime
        ctx.forEachBirth(11.0 * cfg.amount, emberLife, ParticleEffects.S_THIRD) { _, birth, h ->
            val life = (emberLife * (0.45 + 0.55 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            val cd = cos(dir)
            val sd = sin(dir)
            // Start somewhere in the lower half of the flame.
            val lat = s11(h, 4) * baseHalf * s * 0.8f
            val up0 = flameLen * s * heightK * (0.08f + 0.35f * u01(h, 9))
            val x0 = p.x + cd * up0 - sd * lat
            val y0 = p.y + sd * up0 + cd * lat
            val spUp = (0.2f + 0.36f * u01(h, 3)) * u * s * speedK
            val spSide = s11(h, 2) * 0.14f * u * s * speedK
            val buoy = 0.14f * u * s * cfg.gravity
            val k = 0.9f
            val wobA = 0.018f * u * s * (0.4f + 0.6f * cfg.turbulence)
            val wobF = 0.8f + 1.1f * u01(h, 5)
            val wobP = u01(h, 6) * TWO_PI
            fun along(tt: Float) = kinPos(spUp, buoy, k, tt)
            fun across(tt: Float) = kinPos(spSide, 0f, k, tt) + wobA * ParticleLuts.smoothstep(0f, 0.4f, tt) * sin(TWO_PI * wobF * tt + wobP)
            val ab = max(0f, age - 0.024f)
            var xa = x0 + cd * along(age) - sd * across(age)
            var ya = y0 + sd * along(age) + cd * across(age)
            var xb = x0 + cd * along(ab) - sd * across(ab)
            var yb = y0 + sd * along(ab) + cd * across(ab)
            val turbE = 0.06f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 1f, age)
            if (turbE > 0f) {
                val sc = 1f / (0.18f * u * s)
                ParticleNoise.curl2(xa * sc, ya * sc + tf * 0.3f, tf * 0.3f + ch, ctx.vec2, ctx.scratch3)
                val ox = ctx.vec2[0] * turbE
                val oy = ctx.vec2[1] * turbE
                xa += ox; ya += oy; xb += ox; yb += oy
            }
            val tw = 0.6f + 0.4f * ParticleNoise.noise1(tf * 9f + u01(h, 7) * 50f, 3)
            val bright = 0.55f + 0.9f * u01(h, 10) * u01(h, 10)
            val inten = 1.35f * bright * cfg.intensity * tw * ParticleLuts.smoothstep(0f, 0.06f, lu) *
                (1f - ParticleLuts.smoothstep(0.5f, 1f, lu))
            val w = (0.0024f + 0.0018f * u01(h, 8)) * u * cfg.size * s
            val cool = ParticleLuts.smoothstep(0f, 0.85f, lu)
            val cr = lerp(lerp(sr, pr, 0.35f), dr, cool)
            val cg = lerp(lerp(sg, pg, 0.35f), dg, cool)
            val cb = lerp(lerp(sb, pb, 0.35f), db, cool)
            out.streak(FINE_ADD, xb, yb, xa, ya, w * 0.8f, w, cr, cg, cb, lerp(cr, sr, 0.3f), lerp(cg, sg, 0.3f), lerp(cb, sb, 0.3f),
                inten * 0.5f, inten, true)
            ctx.particleCount++
        }
    }

    /** Fire proportions and budget, at the default settings (lengths in units of U). */
    private const val FIRE_BASE = 2.6f      // flame base half-width, in emitter radii
    private const val FIRE_LENGTH = 0.55f   // nominal flame length
    private const val FIRE_BLOB = 0.021f    // flame blob width (gaussian exp(-d²/w²))
    private const val FIRE_HEAT = 0.39f     // heat (density) each blob adds at its peak
    private const val FIRE_TONGUES = 4      // tongue lanes across the flame
    private const val FIRE_RATE = 320.0     // flame blobs per second at amount 1
    private const val FIRE_MAX_LIVE = 800.0 // cap on live flame blobs

    /**
     * Point of a flame blob's path at normalised life [lu], written to out[0..1]: up the flame axis (cd, sd)
     * to hMax, accelerating as hot gas does; across it from its place in the wide body to its place in its
     * tongue lane higher up, plus the tongue's own sway and a slower sway of the whole flame.
     */
    private fun flamePoint(
        px: Float, py: Float, cd: Float, sd: Float, hMax: Float, half: Float, along0: Float,
        latN: Float, laneC: Float, inLane: Float, phase: Float,
        lu: Float, tf: Float, ch: Float, speedK: Float, turb: Float, flameLen: Float, out: FloatArray
    ) {
        val hgt = hMax * lu.pow(1.2f)
        val hn = hgt / flameLen
        // Body: widest a little above the base, narrowing upwards.
        val body = latN * (1f - lu).pow(0.5f) * (0.8f + 0.2f * ParticleLuts.smoothstep(0f, 0.18f, lu))
        // Tongue: blobs converge onto their lane's centre line, which sways on its own.
        val laneSway = ParticleNoise.noise3(hn * 2.4f - tf * 2.9f * speedK, phase, tf * 0.8f)
        val tongue = laneC * (1f - 0.25f * lu) + 2f * inLane * (0.8f / FIRE_TONGUES) * (1f - lu) +
            0.7f * laneSway * turb * lu
        val split = ParticleLuts.smoothstep(0.2f, 0.65f, lu)
        val sway = 0.5f * ParticleNoise.noise3(hn * 1.4f - tf * 1.7f * speedK, ch * 0.37f, tf * 0.55f) * turb * lu.pow(1.3f)
        val side = (body + (tongue - body) * split + sway) * half
        out[0] = px + cd * (hgt + along0) - sd * side
        out[1] = py + sd * (hgt + along0) + cd * side
    }

    private fun normalizeMax(c: FloatArray) {
        val m = max(c[0], max(c[1], c[2]))
        if (m > 1e-4f) {
            c[0] /= m; c[1] /= m; c[2] /= m
        } else {
            c[0] = 1f; c[1] = 1f; c[2] = 1f
        }
    }

    /** Fire colour at normalised life [x]: hot (secondary) -> primary -> deep -> dark, written to out[0..2]. */
    private fun fireRamp(
        x: Float,
        sr: Float, sg: Float, sb: Float,
        pr: Float, pg: Float, pb: Float,
        dr: Float, dg: Float, db: Float,
        kr: Float, kg: Float, kb: Float,
        out: FloatArray
    ) {
        val r: Float
        val g: Float
        val b: Float
        when {
            x < 0.12f -> {
                val f = x / 0.12f
                r = lerp(sr, lerp(sr, pr, 0.5f), f)
                g = lerp(sg, lerp(sg, pg, 0.5f), f)
                b = lerp(sb, lerp(sb, pb, 0.5f), f)
            }
            x < 0.34f -> {
                val f = (x - 0.12f) / 0.22f
                r = lerp(lerp(sr, pr, 0.5f), pr, f)
                g = lerp(lerp(sg, pg, 0.5f), pg, f)
                b = lerp(lerp(sb, pb, 0.5f), pb, f)
            }
            x < 0.64f -> {
                val f = (x - 0.34f) / 0.30f
                r = lerp(pr, dr, f)
                g = lerp(pg, dg, f)
                b = lerp(pb, db, f)
            }
            else -> {
                val f = ((x - 0.64f) / 0.36f).coerceIn(0f, 1f)
                r = lerp(dr, kr, f)
                g = lerp(dg, kg, f)
                b = lerp(db, kb, f)
            }
        }
        out[0] = r
        out[1] = g
        out[2] = b
    }

    // ---------------------------------------------------------------------------------------------
    // LIGHTNING: procedural bolts (midpoint displacement + forks) re-striking in bursts, drawn as a
    // crisp white core, a coloured halo and (in the renderer) a wide bloom; crackling sparks at the source.
    // Local space: bolts start at the emitter's current position.
    // ---------------------------------------------------------------------------------------------

    private const val BOLT_DEPTH = 6
    private const val BOLT_POINTS = (1 shl BOLT_DEPTH) + 1
    private const val FORK_DEPTH = 5
    private const val FORK_POINTS = (1 shl FORK_DEPTH) + 1

    fun lightning(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val out = ctx.out
        val t = ctx.tSec
        val p = ctx.current
        val s = p.scale
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val dir = (cfg.directionDeg + p.rotationDeg) * DEG
        val spread = cfg.spreadDeg * DEG
        val reach = 0.34f * u * s
        val coreW = 0.0016f * u * cfg.size * s
        val haloW = 0.0072f * u * cfg.size * s
        val jag = 0.30f * (0.55f + 0.45f * cfg.turbulence)
        val srcR = cfg.emitterRadius * u * s
        val bx = FloatArray(BOLT_POINTS)
        val by = FloatArray(BOLT_POINTS)
        val fx = FloatArray(FORK_POINTS)
        val fy = FloatArray(FORK_POINTS)
        var envSum = 0f

        ParticleEffects.forEachActiveStrike(cfg, t) { startSec, hs, env ->
            if (env <= 0.002f) return@forEachActiveStrike
            envSum += env
            val inten = env * cfg.intensity
            // Slight per-frame shimmer while the bolt is lit.
            val frame = floor((t - startSec) / 0.016).toLong()
            val shimmer = 0.85f + 0.15f * u01(ParticleNoise.hash(hs, 7, frame), 0)
            val nb = ((1f + 1.6f * u01(hs, 5)) * cfg.amount.pow(0.7f)).roundToInt().coerceIn(1, 6)
            for (b in 0 until nb) {
                val hb = ParticleNoise.mix(hs + b * 7919)
                val a = dir + ((if (b == 0) u01(hs, 20) else u01(hb, 1)) - 0.5f) * spread
                val len = reach * (0.55f + 0.45f * u01(hb, 2))
                val ro = srcR * sqrt(u01(hb, 3))
                val ra = u01(hb, 4) * TWO_PI
                val x0 = p.x + cos(ra) * ro
                val y0 = p.y + sin(ra) * ro
                val x1 = x0 + cos(a) * len
                val y1 = y0 + sin(a) * len
                boltPath(bx, by, BOLT_POINTS, x0, y0, x1, y1, jag, hb)
                drawBolt(out, bx, by, BOLT_POINTS, coreW, haloW, inten * shimmer, 0.35f, sr, sg, sb, pr, pg, pb)
                ctx.particleCount++
                // Forks: short, thinner branches leaving the main channel.
                val nf = 1 + (u01(hb, 5) * 2.6f).toInt()
                for (k in 0 until nf) {
                    val hf = ParticleNoise.mix(hb + 104729 * (k + 1))
                    val at = (BOLT_POINTS / 8 + (u01(hf, 1) * (BOLT_POINTS * 0.62f)).toInt()).coerceIn(1, BOLT_POINTS - 3)
                    val sx = bx[at]
                    val sy = by[at]
                    val segA = kotlin.math.atan2(by[at + 2] - by[at], bx[at + 2] - bx[at])
                    val side = if (u01(hf, 2) < 0.5f) -1f else 1f
                    val fa = segA + side * (0.35f + 0.55f * u01(hf, 3))
                    val remain = 1f - at.toFloat() / (BOLT_POINTS - 1)
                    val flen = len * (0.2f + 0.26f * u01(hf, 4)) * sqrt(remain + 0.15f)
                    boltPath(fx, fy, FORK_POINTS, sx, sy, sx + cos(fa) * flen, sy + sin(fa) * flen, jag, hf)
                    val wk = 1f - 0.65f * (1f - remain)
                    drawBolt(out, fx, fy, FORK_POINTS, coreW * 0.6f * wk, haloW * 0.6f * wk, inten * shimmer * 0.6f, 0.25f,
                        sr, sg, sb, pr, pg, pb)
                }
            }
            // Crackle: tiny sparks spat out at the source while the strike is young.
            val nSparks = ((6 + (u01(hs, 8) * 6f).toInt()) * cfg.amount.coerceIn(0.3f, 2f)).roundToInt()
            for (k in 0 until nSparks) {
                val hk = ParticleNoise.mix(hs * 31 + k * 977)
                val age = (t - startSec).toFloat() - u01(hk, 1) * 0.05f
                val life = 0.07f + 0.09f * u01(hk, 2)
                if (age < 0f || age >= life) continue
                val ang = u01(hk, 3) * TWO_PI
                val sp = (0.35f + 0.55f * u01(hk, 4)) * u * s
                val vx0 = cos(ang) * sp
                val vy0 = sin(ang) * sp
                val g = 0.6f * u * s
                val xa = p.x + kinPos(vx0, 0f, 3f, age)
                val ya = p.y + kinPos(vy0, g, 3f, age)
                val ab = max(0f, age - 0.018f)
                val xb = p.x + kinPos(vx0, 0f, 3f, ab)
                val yb = p.y + kinPos(vy0, g, 3f, ab)
                val lu = age / life
                val si = 1.7f * cfg.intensity * (1f - lu)
                val w = 0.0013f * u * cfg.size * s
                out.streak(FINE_ADD, xb, yb, xa, ya, w, w, pr, pg, pb, sr, sg, sb, si * 0.5f, si, true)
                ctx.particleCount++
            }
        }

        // Hot spot at the source while striking, and a faint crackling corona between strikes (which, on a
        // cold start, fades in with the first strikes like the light does).
        val e = min(1.6f, envSum)
        if (e > 0f) {
            out.dot(FINE_ADD, p.x, p.y, 0.0085f * u * s * cfg.size, sr, sg, sb, 1.25f * e * cfg.intensity)
            out.dot(SOFT_ADD, p.x, p.y, 0.03f * u * s * cfg.size, pr, pg, pb, 0.32f * e * cfg.intensity)
        }
        val startup = if (ctx.prewarm) 1f else if (t <= 0.0) 0f else ParticleLuts.smoothstep(0f, 0.45f, ctx.tf)
        val corona = startup * (0.16f + 0.1f * ParticleNoise.noise1(ctx.tf * 11f, ctx.seed and 511)) * cfg.intensity
        if (corona > 0f) {
            out.dot(FINE_ADD, p.x, p.y, 0.0055f * u * s * cfg.size, lerp(pr, sr, 0.6f), lerp(pg, sg, 0.6f), lerp(pb, sb, 0.6f), corona)
            ctx.particleCount++
        }
    }

    /** Midpoint displacement from (x0,y0) to (x1,y1) into n = 2^d + 1 points, self-similar roughness [jag]. */
    private fun boltPath(px: FloatArray, py: FloatArray, n: Int, x0: Float, y0: Float, x1: Float, y1: Float, jag: Float, h: Int) {
        px[0] = x0; py[0] = y0
        px[n - 1] = x1; py[n - 1] = y1
        var step = n - 1
        var level = 0
        while (step > 1) {
            val half = step / 2
            val amp = jag * (if (level == 0) 1.15f else if (level == 1) 1.0f else 0.92f)
            var i = 0
            while (i < n - 1) {
                val ax = px[i]; val ay = py[i]
                val ex = px[i + step]; val ey = py[i + step]
                val r = s11(h, 1000 + level * 257 + i)
                val along = s11(h, 5000 + level * 257 + i) * 0.12f
                val dx = ex - ax
                val dy = ey - ay
                px[i + half] = (ax + ex) * 0.5f - dy * r * amp + dx * along
                py[i + half] = (ay + ey) * 0.5f + dx * r * amp + dy * along
                i += step
            }
            step = half
            level++
        }
    }

    private fun drawBolt(
        out: ParticleDrawList, px: FloatArray, py: FloatArray, n: Int,
        coreW: Float, haloW: Float, inten: Float, tipScale: Float,
        sr: Float, sg: Float, sb: Float, pr: Float, pg: Float, pb: Float
    ) {
        val last = (n - 1).toFloat()
        for (j in 0 until n - 1) {
            val f0 = j / last
            val f1 = (j + 1) / last
            val k0 = 1f - (1f - tipScale) * f0
            val k1 = 1f - (1f - tipScale) * f1
            out.streak(FINE_ADD, px[j], py[j], px[j + 1], py[j + 1], coreW * k0, coreW * k1,
                sr, sg, sb, sr, sg, sb, 2.3f * inten * k0, 2.3f * inten * k1, false)
            out.streak(SOFT_ADD, px[j], py[j], px[j + 1], py[j + 1], haloW * k0, haloW * k1,
                pr, pg, pb, pr, pg, pb, 0.62f * inten * k0, 0.62f * inten * k1, false)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // ENERGY: pulsing core orb, particles on tilted 3D orbits with comet trails, wisps spiralling in,
    // tiny arcs on the orb surface. Local space (follows the emitter).
    // ---------------------------------------------------------------------------------------------

    fun energy(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val out = ctx.out
        val t = ctx.tSec
        val tf = ctx.tf
        val p = ctx.current
        val s = p.scale
        val cx = p.x
        val cy = p.y
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val rot = p.rotationDeg * DEG
        val fadeIn = if (ctx.prewarm) 1f else if (t <= 0.0) 0f else ParticleLuts.smoothstep(0f, 0.5f, tf)
        if (fadeIn <= 0f) return
        val ch = ctx.seed and 1023
        val pulse = 1f + 0.10f * sin(TWO_PI * 1.3f * cfg.speed * tf) + 0.05f * ParticleNoise.noise1(tf * 3f, ch)
        val rc = 0.032f * u * cfg.size * s * pulse * (0.6f + 0.4f * fadeIn)
        val inten = cfg.intensity * fadeIn

        // Core orb: wide halo, coloured body, swirling plasma texture, hot white centre.
        out.dot(SOFT_ADD, cx, cy, rc * 2.6f, pr, pg, pb, 0.30f * inten)
        out.dot(SOFT_ADD, cx, cy, rc * 1.1f, lerp(pr, sr, 0.25f), lerp(pg, sg, 0.25f), lerp(pb, sb, 0.25f), 0.85f * inten * pulse)
        for (q in 0 until 9) {
            val ang = q * (TWO_PI / 9f) + tf * (1.4f + 0.23f * q) * cfg.speed * (if (q % 2 == 0) 1f else -1f)
            val wob = ParticleNoise.noise1(tf * 2.6f + q * 1.7f, ch + q)
            val rr = rc * (0.58f + 0.22f * wob)
            out.dot(SOFT_ADD, cx + cos(ang) * rr, cy + sin(ang) * rr * 0.92f, rc * 0.5f,
                lerp(pr, sr, 0.45f), lerp(pg, sg, 0.45f), lerp(pb, sb, 0.45f), 0.2f * inten * (0.7f + 0.3f * wob))
        }
        out.dot(FINE_ADD, cx, cy, rc * 0.46f, sr, sg, sb, 2.2f * inten * pulse)
        ctx.particleCount++

        // Orbiters on tilted circles sharing a similar tilt (an "atom" shell), with comet trails that
        // dim on the far side. Each orbiter lives in generations, re-rolling its orbit every few seconds.
        val ro = (cfg.emitterRadius + 0.035f) * u * s
        val nOrb = (14f * cfg.amount).roundToInt().coerceIn(3, 48)
        val segs = 10
        for (j in 0 until nOrb) {
            val hj = ParticleNoise.hash(ctx.seed, ParticleEffects.S_ORBIT, j.toLong())
            val period = ((2.6f + 2f * u01(hj, 0)) * cfg.lifetime).toDouble()
            val offs = u01(hj, 1) * period
            val gen = floor((t + offs) / period).toLong()
            val genStart = gen * period - offs
            if (!ctx.prewarm && genStart + period <= 0.0) continue
            val born = if (!ctx.prewarm && genStart < 0.0) 0.0 else genStart
            val age = (t - born).toFloat()
            val genLen = (genStart + period - born).toFloat()
            if (age < 0f || genLen <= 0f) continue
            val gu = age / genLen
            val h = ParticleNoise.hash(ctx.seed, ParticleEffects.S_ORBIT, j * 100_003L + gen)
            val env = ParticleLuts.smoothstep(0f, 0.12f, gu) * (1f - ParticleLuts.smoothstep(0.84f, 1f, gu)) * fadeIn
            if (env <= 0.003f) continue
            val r = ro * (0.85f + 0.4f * u01(h, 0))
            val tilt = 1.15f + 0.3f * s11(h, 1)
            val ct = cos(tilt)
            val st = sin(tilt)
            val beta = (j + 0.5f * u01(h, 2)) * (3.14159f / nOrb)
            val cbeta = cos(beta + rot)
            val sbeta = sin(beta + rot)
            val sign = if (u01(h, 3) < 0.8f) 1f else -1f
            val omega = (2.2f + 1.3f * u01(h, 4)) * cfg.speed * sign
            val theta = u01(h, 5) * TWO_PI + omega * tf
            val trail = 1.15f * sign
            val w0 = 0.0034f * u * cfg.size * s
            var prevX = 0f
            var prevY = 0f
            var prevI = 0f
            var prevW = 0f
            var prevT = 0f
            for (k in 0..segs) {
                val th = theta - trail * k / segs
                val ox = r * cos(th)
                val oy = r * sin(th) * ct
                val oz = r * sin(th) * st
                val x = cx + ox * cbeta - oy * sbeta
                val y = cy + ox * sbeta + oy * cbeta
                val depth = 0.5f + 0.5f * (oz / r)
                val fall = 1f - k.toFloat() / segs
                val ii = 1.5f * inten * env * (0.25f + 0.75f * depth) * fall * fall
                val ww = w0 * (0.45f + 0.55f * fall) * (0.75f + 0.4f * depth)
                if (k > 0) {
                    val hot0 = prevT * prevT
                    val hot1 = fall * fall
                    out.streak(FINE_ADD, x, y, prevX, prevY, ww, prevW,
                        lerp(pr, sr, hot1), lerp(pg, sg, hot1), lerp(pb, sb, hot1),
                        lerp(pr, sr, hot0), lerp(pg, sg, hot0), lerp(pb, sb, hot0),
                        ii, prevI, false)
                }
                prevX = x; prevY = y; prevI = ii; prevW = ww; prevT = fall
            }
            ctx.particleCount++
        }

        // Wisps spiralling into the core.
        val cr = cos(rot)
        val srr = sin(rot)
        val wispLife = 1.0 * cfg.lifetime
        val wispRate = min(13.0 * cfg.amount, 60.0 / wispLife)
        ctx.forEachBirth(wispRate, wispLife, ParticleEffects.S_SECOND) { _, birth, h ->
            val life = (wispLife * (0.75 + 0.25 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val r0 = ro * (2.0f + 0.6f * u01(h, 2))
            val a0 = u01(h, 3) * TWO_PI
            val spin = (if (u01(h, 4) < 0.8f) 1f else -1f) * (2.2f + 1.2f * u01(h, 5))
            val flat = 0.55f + 0.3f * u01(h, 6)
            val env = ParticleLuts.smoothstep(0f, 0.3f, lu) * (1f - ParticleLuts.smoothstep(0.86f, 1f, lu)) * fadeIn
            if (env <= 0.003f) return@forEachBirth
            val w = 0.0022f * u * cfg.size * s
            var px0 = 0f
            var py0 = 0f
            var pi0 = 0f
            for (k in 0..5) {
                val q = max(0f, lu - 0.045f * k)
                val rr = rc * 0.7f + (r0 - rc * 0.7f) * (1f - q).pow(1.3f)
                val aa = a0 + spin * q + rot
                val ox = rr * cos(aa)
                val oy = rr * sin(aa) * flat
                val x = cx + ox * cr - oy * srr
                val y = cy + ox * srr + oy * cr
                val ii = 0.9f * inten * env * (0.35f + 0.65f * q) * (1f - k / 6f)
                if (k > 0) {
                    out.streak(FINE_ADD, px0, py0, x, y, w, w * 0.85f,
                        lerp(pr, sr, lu), lerp(pg, sg, lu), lerp(pb, sb, lu), pr, pg, pb, pi0, ii, false)
                }
                px0 = x; py0 = y; pi0 = ii
            }
            ctx.particleCount++
        }

        // Tiny arcs crawling over the orb surface.
        val arcPts = 9
        val ax = FloatArray(arcPts)
        val ay = FloatArray(arcPts)
        val tau = t * cfg.speed.coerceAtLeast(0.1f)
        val e0 = floor(tau - 0.3).toLong()
        val e1 = floor(tau).toLong()
        for (e in e0..e1) {
            if (!ctx.prewarm && e < 0L) continue
            val he = ParticleNoise.hash(ctx.seed, ParticleEffects.S_ARC, e)
            val nArcs = (4f * cfg.amount.coerceIn(0.3f, 2f)).roundToInt()
            for (k in 0 until nArcs) {
                val start = (e + u01(he, 1 + k)) / cfg.speed.coerceAtLeast(0.1f)
                val age = (t - start).toFloat()
                if (age < 0f || age > 0.09f) continue
                val ha = ParticleNoise.mix(he + 31 * (k + 1))
                val env = (if (age < 0.012f) age / 0.012f else 1f - (age - 0.012f) / 0.078f) * inten
                val base = u01(ha, 1) * TWO_PI
                val span = 0.55f + 0.7f * u01(ha, 2)
                val rad = rc * (1.02f + 0.25f * u01(ha, 3))
                // An arc that leaves the surface and lands again, with a jagged radius.
                for (q in 0 until arcPts) {
                    val f = q / (arcPts - 1f)
                    val ang = base + span * f + s11(ha, 60 + q) * 0.05f
                    val bulge = 1f + 0.35f * sin(3.14159f * f)
                    val jit = if (q == 0 || q == arcPts - 1) 0f else s11(ha, 40 + q) * rc * 0.12f
                    ax[q] = cx + cos(ang) * (rad * bulge + jit)
                    ay[q] = cy + sin(ang) * (rad * bulge + jit)
                }
                drawBolt(out, ax, ay, arcPts, 0.0012f * u * s * cfg.size, 0.0042f * u * s * cfg.size, env * 0.8f, 0.6f,
                    sr, sg, sb, pr, pg, pb)
                ctx.particleCount++
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SPARKS: fast motion-blurred streaks with gravity and drag, hot white -> orange -> red, with a
    // steady trickle plus random bursts.
    // ---------------------------------------------------------------------------------------------

    fun sparks(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val life0 = 1.0 * cfg.lifetime
        val trickle = min(60.0 * cfg.amount, 360.0 / life0)
        ctx.forEachBirth(trickle, life0, ParticleEffects.S_MAIN) { _, birth, h ->
            spark(ctx, birth, h, life0, 1f)
        }
        // Bursts: 1-2 per second, 20-45 sparks each.
        val e0 = floor(t - life0 - 1.0).toLong()
        val e1 = floor(t).toLong()
        for (e in e0..e1) {
            if (!ctx.prewarm && e < 0L) continue
            val he = ParticleNoise.hash(ctx.seed, ParticleEffects.S_BURST, e)
            val nb = if (u01(he, 0) < 0.55f) 2 else 1
            for (b in 0 until nb) {
                val bt = e + u01(he, 1 + b).toDouble()
                if (bt > t || t - bt > life0) continue
                if (!ctx.prewarm && bt < 0.0) continue
                val n = ((20 + (u01(he, 5 + b) * 25f).toInt()) * cfg.amount).roundToInt().coerceAtMost(240)
                for (j in 0 until n) {
                    val h = ParticleNoise.hash(ctx.seed, ParticleEffects.S_BURST, e * 1_000_003L + b * 4096L + j)
                    val birth = bt + u01(h, 9) * 0.07
                    if (birth > t) continue
                    spark(ctx, birth, h, life0, 1.25f)
                }
            }
        }
        // Hot spot where the sparks come from (follows the emitter now), flaring with the bursts.
        val p = ctx.current
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val fade = if (ctx.prewarm) 1f else ParticleLuts.smoothstep(0f, 0.15f, ctx.tf)
        if (fade > 0f) {
            val flare = min(1.5f, ParticleEffects.sparksBurstLevel(cfg, t))
            val fl = 0.75f + 0.25f * ParticleNoise.noise1(ctx.tf * 17f, ctx.seed and 511)
            val s = p.scale
            ctx.out.dot(FINE_ADD, p.x, p.y, 0.0055f * u * s * cfg.size, sr, sg, sb, (0.9f + 0.6f * flare) * fl * fade * cfg.intensity)
            ctx.out.dot(SOFT_ADD, p.x, p.y, 0.022f * u * s * cfg.size, pr, pg, pb, (0.18f + 0.22f * flare) * fl * fade * cfg.intensity)
            ctx.particleCount++
        }
    }

    private fun spark(ctx: ParticleSimContext, birth: Double, h: Int, life0: Double, boost: Float) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val life = (life0 * (0.4 + 0.6 * u01(h, 1))).toFloat()
        val age = (ctx.tSec - birth).toFloat()
        if (age < 0f || age >= life) return
        val lu = age / life
        val p = ctx.birthPose(birth)
        if (!p.visible) return
        val s = p.scale
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val a = (cfg.directionDeg + p.rotationDeg) * DEG + s11(h, 2) * 0.5f * cfg.spreadDeg * DEG
        val sp = (0.55f + 1.05f * u01(h, 3)) * u * s * cfg.speed * boost
        val vx0 = cos(a) * sp
        val vy0 = sin(a) * sp
        val g = 1.5f * u * s * cfg.gravity
        val k = 1.25f
        ctx.diskPointScaled(u01(h, 4), u01(h, 5), cfg.emitterRadius * u * s)
        val x0 = p.x + ctx.vec2[0]
        val y0 = p.y + ctx.vec2[1]
        // Long-exposure trail: head now, tail 70 ms ago (two segments follow the curve).
        val trail = 0.07f
        val am = max(0f, age - trail * 0.5f)
        val ab = max(0f, age - trail)
        val xa = x0 + kinPos(vx0, 0f, k, age)
        val ya = y0 + kinPos(vy0, g, k, age)
        val xm = x0 + kinPos(vx0, 0f, k, am)
        val ym = y0 + kinPos(vy0, g, k, am)
        val xb = x0 + kinPos(vx0, 0f, k, ab)
        val yb = y0 + kinPos(vy0, g, k, ab)
        // Colour: hot gold -> primary -> deep red as the spark cools (the head stays hotter).
        val hr: Float
        val hg: Float
        val hb: Float
        if (lu < 0.25f) {
            val f = ParticleLuts.smoothstep(0f, 0.25f, lu)
            hr = lerp(lerp(sr, pr, 0.45f), pr, f); hg = lerp(lerp(sg, pg, 0.45f), pg, f); hb = lerp(lerp(sb, pb, 0.45f), pb, f)
        } else {
            val f = ParticleLuts.smoothstep(0.25f, 1f, lu)
            hr = lerp(pr, pr.pow(1.8f) * 0.85f, f); hg = lerp(pg, pg.pow(1.8f) * 0.85f, f); hb = lerp(pb, pb.pow(1.8f) * 0.85f, f)
        }
        val frame = floor(ctx.tSec / 0.033).toLong()
        val twinkle = 0.8f + 0.2f * u01(ParticleNoise.hash(h, 3, frame), 0)
        val inten = 1.6f * cfg.intensity * (1f - lu).pow(1.1f) * twinkle
        val w = 0.0021f * u * cfg.size * s * (0.8f + 0.4f * u01(h, 6))
        val out = ctx.out
        out.streak(FINE_ADD, xb, yb, xm, ym, w * 0.6f, w * 0.8f, hr, hg, hb, hr, hg, hb, inten * 0.08f, inten * 0.4f, false)
        out.streak(FINE_ADD, xm, ym, xa, ya, w * 0.8f, w, hr, hg, hb, lerp(hr, sr, 0.35f), lerp(hg, sg, 0.35f), lerp(hb, sb, 0.35f),
            inten * 0.4f, inten, true)
        ctx.particleCount++
    }

    // ---------------------------------------------------------------------------------------------
    // MAGIC_DUST: twinkling four-point glints plus fine glowing dust, gentle float and drift, two-tone.
    // ---------------------------------------------------------------------------------------------

    fun magicDust(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val life0 = 3.0 * cfg.lifetime
        val rate = min(80.0 * cfg.amount, 700.0 / life0)
        val ch = (ctx.seed and 255).toFloat()
        ctx.forEachBirth(rate, life0, ParticleEffects.S_MAIN) { _, birth, h ->
            val life = (life0 * (0.6 + 0.4 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            ctx.diskPointScaled(u01(h, 2), u01(h, 3), cfg.emitterRadius * u * s)
            val x0 = p.x + ctx.vec2[0]
            val y0 = p.y + ctx.vec2[1]
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            val a = dir + s11(h, 4) * 0.5f * cfg.spreadDeg * DEG
            val sp = (0.08f + 0.16f * u01(h, 5)) * u * s * cfg.speed
            val k = 0.75f
            val drift = 0.09f * u * s * cfg.gravity
            val vx0 = cos(a) * sp
            val vy0 = sin(a) * sp
            val dx = cos(dir) * drift
            val dy = sin(dir) * drift
            var x = x0 + kinPos(vx0, dx, k, age)
            var y = y0 + kinPos(vy0, dy, k, age)
            val vx = kinVel(vx0, dx, k, age)
            val vy = kinVel(vy0, dy, k, age)
            val turb = 0.09f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 1.2f, age)
            if (turb > 0f) {
                val sc = 1f / (0.2f * u * s)
                ParticleNoise.curl2(x * sc, y * sc, tf * 0.25f + ch, ctx.vec2, ctx.scratch3)
                x += ctx.vec2[0] * turb
                y += ctx.vec2[1] * turb
            }
            val omega = 3f + 7f * u01(h, 6)
            val phase = u01(h, 7) * TWO_PI
            val tw0 = 0.5f + 0.5f * sin(omega * tf + phase)
            val tw = tw0 * tw0 * tw0
            val env = ParticleLuts.smoothstep(0f, 0.12f, lu) * (1f - ParticleLuts.smoothstep(0.55f, 1f, lu)) * cfg.intensity
            // Two-tone: each mote leans to one of the two colours.
            val mixC = if (u01(h, 8) < 0.55f) 0.2f * u01(h, 9) else 1f - 0.2f * u01(h, 9)
            val cr = lerp(pr, sr, mixC)
            val cg = lerp(pg, sg, mixC)
            val cb = lerp(pb, sb, mixC)
            if (u01(h, 10) < 0.28f) {
                val arm = (0.016f + 0.024f * u01(h, 11)) * u * cfg.size * s * (0.25f + 0.75f * tw)
                val armW = 0.0013f * u * cfg.size * s
                val coreW = 0.0032f * u * cfg.size * s
                val inten = 1.7f * env * (0.2f + 0.8f * tw)
                // Soft magical haze around each star.
                ctx.out.dot(SOFT_ADD, x, y, arm * 0.55f, cr, cg, cb, 0.12f * inten)
                // Hot white centre, tinted arms.
                ctx.out.glint(FINE_ADD, x, y, arm, armW, coreW, lerp(cr, 1f, 0.3f), lerp(cg, 1f, 0.3f), lerp(cb, 1f, 0.3f),
                    inten, s11(h, 12) * 0.26f + p.rotationDeg * DEG)
            } else {
                // Fine glowing dust, slightly motion-blurred along its drift.
                val w = (0.0018f + 0.0027f * u01(h, 11)) * u * cfg.size * s
                val bl = 0.05f
                ctx.out.streak(FINE_ADD, x - vx * bl, y - vy * bl, x, y, w * 0.7f, w, cr, cg, cb, cr, cg, cb,
                    0.4f * env * (0.4f + 0.6f * tw), 1.2f * env * (0.4f + 0.6f * tw), true)
            }
            ctx.particleCount++
        }
    }

    // ---------------------------------------------------------------------------------------------
    // EMBERS: small glowing dots rising slowly with wobble, flickering, cooling over a long life.
    // ---------------------------------------------------------------------------------------------

    fun embers(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val deepR = pr.pow(1.8f) * 0.75f; val deepG = pg.pow(1.8f) * 0.75f; val deepB = pb.pow(1.8f) * 0.75f
        val life0 = 4.6 * cfg.lifetime
        val rate = min(28.0 * cfg.amount, 320.0 / life0)
        ctx.forEachBirth(rate, life0, ParticleEffects.S_MAIN) { _, birth, h ->
            val life = (life0 * (0.56 + 0.44 * u01(h, 1))).toFloat()
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = age / life
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            ctx.diskPointScaled(u01(h, 2), u01(h, 3), cfg.emitterRadius * u * s)
            // Wider than tall, across the emission direction.
            val ex = ctx.vec2[0]
            val ey = ctx.vec2[1] * 0.4f
            val x0 = p.x - ex * sin(dir) + ey * cos(dir)
            val y0 = p.y + ex * cos(dir) + ey * sin(dir)
            val a = dir + s11(h, 4) * 0.5f * cfg.spreadDeg * DEG
            val sp = (0.06f + 0.09f * u01(h, 5)) * u * s * cfg.speed
            val vx0 = cos(a) * sp
            val vy0 = sin(a) * sp
            // Hot air keeps carrying them up.
            val buoy = -0.04f * u * s * cfg.gravity
            val k = 0.4f
            val wobAmp = 0.014f * u * s * (0.35f + 0.65f * cfg.turbulence) * ParticleLuts.smoothstep(0f, 0.6f, age)
            val wobF = 0.6f + 0.9f * u01(h, 6)
            val wobP = u01(h, 7) * TWO_PI
            fun posX(tt: Float) = x0 + kinPos(vx0, 0f, k, tt) + wobAmp * sin(TWO_PI * wobF * tt + wobP)
            fun posY(tt: Float) = y0 + kinPos(vy0, buoy, k, tt)
            var xa = posX(age)
            var ya = posY(age)
            val ab = max(0f, age - 0.07f)
            var xb = posX(ab)
            var yb = posY(ab)
            val turb = 0.03f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 1.2f, age)
            if (turb > 0f) {
                val sc = 1f / (0.16f * u * s)
                ParticleNoise.curl2(xa * sc, ya * sc, tf * 0.25f + (ctx.seed and 255), ctx.vec2, ctx.scratch3)
                val dx = ctx.vec2[0] * turb
                val dy = ctx.vec2[1] * turb
                xa += dx; ya += dy; xb += dx; yb += dy
            }
            val ch = (h ushr 4) and 1023
            val fl = 0.55f + 0.45f * (0.5f + 0.5f * ParticleNoise.noise1(tf * (2.5f + 3f * u01(h, 8)), ch))
            val flare = sin(tf * (0.9f + 0.7f * u01(h, 9)) + u01(h, 10) * TWO_PI).let { val q = max(0f, it); q * q * q * q * q * q * q * q }
            val env = ParticleLuts.smoothstep(0f, 0.08f, lu) * (1f - ParticleLuts.smoothstep(0.7f, 1f, lu))
            val inten = 1.25f * cfg.intensity * env * (fl + 0.55f * flare)
            val cool = ParticleLuts.smoothstep(0.15f, 1f, lu)
            val hot = ParticleLuts.clamp01(0.75f * flare + (1f - ParticleLuts.smoothstep(0f, 0.3f, lu)) * 0.6f)
            var cr = lerp(pr, deepR, cool)
            var cg = lerp(pg, deepG, cool)
            var cb = lerp(pb, deepB, cool)
            cr = lerp(cr, sr, hot); cg = lerp(cg, sg, hot); cb = lerp(cb, sb, hot)
            // A few big, lazy embers among many small ones.
            val big = u01(h, 12) < 0.14f
            val w = (if (big) 0.005f + 0.0028f * u01(h, 11) else 0.0021f + 0.0025f * u01(h, 11)) * u * cfg.size * s
            val ib = if (big) inten * 0.8f else inten
            ctx.out.streak(FINE_ADD, xb, yb, xa, ya, w * 0.85f, w, cr, cg, cb, cr, cg, cb, ib * 0.7f, ib, true)
            ctx.particleCount++
        }
    }

    fun lerp(a: Float, b: Float, f: Float): Float = a + (b - a) * f
}
