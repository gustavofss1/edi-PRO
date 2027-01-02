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
    // FIRE: a flame body of many soft, elongated additive blobs rising with buoyancy from a narrow, dim,
    // bluish root (the renderer turns their density into crisp, licking edges with a yellow-white core,
    // orange body and red tips), tongues that pinch off and fade as they rise, embers escaping upwards and
    // a faint, quickly thinning smoke above the tips, all lit by a shared flicker.
    // ---------------------------------------------------------------------------------------------

    fun fire(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val out = ctx.out
        val t = ctx.tSec
        val tf = ctx.tf
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        // Deep end of the ember colours: a power raises saturation (orange -> red, blue -> deep blue).
        val dr = pr.pow(1.6f) * 0.85f; val dg = pg.pow(1.6f) * 0.85f; val db = pb.pow(1.6f) * 0.85f
        val flickNow = ParticleEffects.fireFlicker(ctx.seed, t)
        val speedK = cfg.speed.coerceIn(0.3f, 2.5f)
        val ch = (ctx.seed and 1023).toFloat()
        val baseHalf = max(cfg.emitterRadius, 0.01f) * u * FIRE_BASE
        val flameLen = FIRE_LENGTH * u
        val heightK = (0.55f + 0.45f * cfg.gravity) * cfg.lifetime.pow(0.35f) * speedK.pow(0.3f)

        // Faint smoke rising from the tongue tips (drawn first, behind the flames): light grey, lit warm from
        // below near the flame, quick to rise and to thin out, so it reads as hot gas, not a stain.
        val smokeLife = FIRE_SMOKE_LIFE * cfg.lifetime
        val smokeRate = min(14.0 * cfg.amount, 40.0 / smokeLife)
        ctx.forEachBirth(smokeRate, smokeLife, ParticleEffects.S_SECOND) { _, birth, h ->
            val life = smokeLife * (0.7 + 0.3 * u01(h, 1))
            val age = (t - birth).toFloat()
            if (age >= life) return@forEachBirth
            val lu = (age / life).toFloat()
            val p = ctx.birthPose(birth)
            if (!p.visible) return@forEachBirth
            val s = p.scale
            val dir = (cfg.directionDeg + p.rotationDeg) * DEG
            val cd = cos(dir)
            val sd = sin(dir)
            val start = flameLen * s * heightK * (0.78f + 0.22f * u01(h, 2))
            val lat = s11(h, 3) * 0.022f * u * s
            val rise = start + kinPos(0.24f * u * s * speedK, 0.1f * u * s * cfg.gravity, 0.6f, age)
            val side = kinPos(s11(h, 4) * 0.03f * u * s, 0f, 0.6f, age)
            var x = p.x + cd * rise - sd * (lat + side)
            var y = p.y + sd * rise + cd * (lat + side)
            val turb = 0.05f * u * s * cfg.turbulence * ParticleLuts.smoothstep(0f, 0.8f, age)
            if (turb > 0f) {
                val sc = 1f / (0.2f * u * s)
                ParticleNoise.curl2(x * sc, y * sc + tf * 0.2f, tf * 0.2f + ch, ctx.vec2, ctx.scratch3)
                x += ctx.vec2[0] * turb
                y += ctx.vec2[1] * turb
            }
            val radius = 0.03f * u * ctx.sizeK(s) * (1f + 2f * (1f - (1f - lu) * (1f - lu))) * (0.8f + 0.4f * u01(h, 5))
            val alpha = FIRE_SMOKE_ALPHA * min(1.4f, cfg.intensity) * ParticleLuts.smoothstep(0f, 0.12f, lu) *
                (1f - ParticleLuts.smoothstep(0.2f, 1f, lu))
            // Warm light from the flame below on young smoke, neutral light grey higher up.
            val warm = 1f - ParticleLuts.smoothstep(0f, 0.55f, lu)
            val cr = lerp(0.5f, 0.5f + 0.25f * pr, warm)
            val cg = lerp(0.5f, 0.42f + 0.12f * pg, warm)
            val cb = lerp(0.52f, 0.36f + 0.06f * pb, warm)
            // Thin wisps: older puffs line up with the rise and stretch along it.
            val align = ParticleLuts.smoothstep(0.1f, 0.5f, lu)
            val rot = dir + (s11(h, 6) * 0.6f + s11(h, 7) * 0.3f * age) * (1f - align)
            val stretch = 1.3f + (0.8f + 0.8f * u01(h, 9)) * ParticleLuts.smoothstep(0.1f, 0.9f, lu)
            out.puff(SOFT_NORMAL, x, y, radius, cr, cg, cb, alpha, rot, u01(h, 8) < 0.5f, (h ushr 3) % ParticleSmokeSprites.VARIANTS, stretch)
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
            // Thin at the root, so the flame leaves the emitter narrow instead of sitting on it like a cap.
            val w = FIRE_BLOB * u * ctx.sizeK(s) * (0.75f + 0.5f * u01(h, 7)) * (1f - 0.62f * lu) *
                (0.38f + 0.62f * ParticleLuts.smoothstep(0f, 0.28f, lu))
            // Stretch along the local flow, more as the gas speeds up: smooth, upright tongues.
            val dx = x - bx
            val dy = y - by
            val d = sqrt(dx * dx + dy * dy)
            val maxLen = w * (1.3f + 2.2f * lu)
            if (d > maxLen) {
                bx = x - dx / d * maxLen
                by = y - dy / d * maxLen
            }
            // Pinch: a wave of low density travels up each tongue with the flow and cuts it into pieces (which
            // then fade quickly instead of floating on as islands).
            val hn = lu.pow(1.2f) * hMax / fl
            val pn = ParticleNoise.noise3(hn * 3.4f - tf * 4.6f * speedK, phase * 0.61f, tf * 0.7f)
            val pinch = 1f - 0.55f * ParticleLuts.smoothstep(0.35f, 0.85f, lu) * ParticleLuts.clamp01(0.5f + 1.5f * pn)
            // Inner structure: brighter and darker streaks rising through the body.
            val sideN = (x - p.x) * -sd + (y - p.y) * cd
            val streaks = 0.78f + 0.44f * ParticleLuts.clamp01(0.5f + ParticleNoise.noise3(sideN / (0.55f * half), hn * 4.2f - tf * 3.8f * speedK, tf * 0.5f + ch))
            // Heat builds up over the first part of the rise: the root stays dim (the bluish glow below shows
            // there), the body a little higher up is hottest.
            val inten = FIRE_HEAT * capBoost * cfg.intensity * flickNow * pinch * streaks *
                ParticleLuts.smoothstep(0.04f, 0.32f, lu) * (1f - lu).pow(0.85f)
            // The blobs only add density (heat): the renderer colours the flame, and its glow, by the
            // density through the flame ramp. Narrower at the leading end, so tongues end in points.
            out.streak(
                SOFT_ADD, bx, by, x, y, w, w * (0.9f - 0.35f * lu),
                1f, 1f, 1f, 1f, 1f, 1f,
                inten, inten * (0.92f - 0.2f * lu), true
            )
            ctx.particleCount++
        }

        // Root: a narrow, dim, bluish glow where the flame leaves the emitter (the flame body only starts to
        // glow a little above it), like the blue base of a real flame.
        val rp = ctx.current
        if (rp.visible) {
            val s = rp.scale
            val dir = (cfg.directionDeg + rp.rotationDeg) * DEG
            val cd = cos(dir)
            val sd = sin(dir)
            val rootH = flameLen * s * heightK * 0.13f
            val rw = max(baseHalf * s * FIRE_ROOT * 0.75f, 1f)
            val rootIn = if (ctx.prewarm) 1f else ParticleLuts.smoothstep(0f, 0.25f, tf)
            val ri = 0.3f * cfg.intensity * rootIn * (0.8f + 0.2f * ParticleNoise.noise1(tf * 9f, (ctx.seed and 511) + 5))
            out.streak(FINE_ADD, rp.x - cd * rw * 0.3f, rp.y - sd * rw * 0.3f, rp.x + cd * rootH, rp.y + sd * rootH, rw, rw * 0.55f,
                0.3f, 0.48f, 1f, 0.42f, 0.55f, 1f, ri, ri * 0.3f, true)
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
            val w = (0.0024f + 0.0018f * u01(h, 8)) * u * ctx.sizeK(s)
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
    private const val FIRE_BASE = 2.1f      // flame body half-width, in emitter radii
    private const val FIRE_ROOT = 0.18f     // half-width at the root, relative to the body
    private const val FIRE_LENGTH = 0.55f   // nominal flame length
    private const val FIRE_BLOB = 0.021f    // flame blob width (gaussian exp(-d²/w²))
    private const val FIRE_HEAT = 0.37f     // heat (density) each blob adds at its peak
    private const val FIRE_TONGUES = 4      // tongue lanes across the flame
    private const val FIRE_RATE = 320.0     // flame blobs per second at amount 1
    private const val FIRE_MAX_LIVE = 800.0 // cap on live flame blobs
    private const val FIRE_SMOKE_LIFE = 0.95 // smoke life (s at lifetime 1): it thins out within a second
    private const val FIRE_SMOKE_ALPHA = 0.04f // peak alpha of a smoke puff: faint, see-through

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
        // Rising from the start (no pile-up of gas at the root), accelerating as hot gas does.
        val hgt = hMax * (0.12f * lu + 0.88f * lu.pow(1.25f))
        val hn = hgt / flameLen
        // Body: narrow at the root, widest a third of the way up, narrowing again above.
        val body = latN * (1f - lu).pow(0.5f) * (FIRE_ROOT + (1f - FIRE_ROOT) * ParticleLuts.smoothstep(0.02f, 0.42f, lu))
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

    // ---------------------------------------------------------------------------------------------
    // LIGHTNING: each strike is a tree of channels leaving the emitter: a main channel (sometimes two,
    // well apart) that forks into branches and twigs, all random walks whose heading wanders, kinks and
    // jitters but never turns back, so branches never reconnect into loops or ladders. Width and brightness
    // taper with the distance along each channel and with each generation. Drawn as a crisp white core,
    // a coloured halo and (in the renderer) a wide bloom. Between strikes small arcs keep crackling at the
    // source, so the effect is never blank. Local space: channels start at the emitter's current position.
    // ---------------------------------------------------------------------------------------------

    private const val CH_STEPS = 36
    private const val BR_STEPS = 14
    private const val TW_STEPS = 7
    private const val CRACKLE_STEPS = 5
    /** The source crackle re-shapes every this many seconds. */
    private const val CRACKLE_SLOT = 0.045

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
        val coreW = 0.0017f * u * ctx.sizeK(s)
        val haloW = 0.0072f * u * ctx.sizeK(s)
        val tort = 0.6f + 0.4f * cfg.turbulence.coerceIn(0f, 2.5f)
        val srcR = cfg.emitterRadius * u * s
        val cx = FloatArray(CH_STEPS + 1)
        val cy = FloatArray(CH_STEPS + 1)
        val ca = FloatArray(CH_STEPS + 1)
        val bx = FloatArray(BR_STEPS + 1)
        val by = FloatArray(BR_STEPS + 1)
        val ba = FloatArray(BR_STEPS + 1)
        val tx = FloatArray(TW_STEPS + 1)
        val ty = FloatArray(TW_STEPS + 1)
        val ta = FloatArray(TW_STEPS + 1)
        var envSum = 0f
        val amountK = cfg.amount.coerceIn(0.1f, 3f)

        ParticleEffects.forEachActiveStrike(cfg, t) { startSec, hs, env ->
            if (env <= 0.002f) return@forEachActiveStrike
            envSum += env
            // Slight per-frame shimmer while the bolt is lit.
            val frame = floor((t - startSec) / 0.016).toLong()
            val inten = env * cfg.intensity * (0.85f + 0.15f * u01(ParticleNoise.hash(hs, 7, frame), 0))
            // The main channel's heading is the one the light leans to (see ParticleEffects.lightModulation).
            val a0 = ParticleEffects.strikeHeading(cfg, dir, hs)
            val nCh = 1 + (if (u01(hs, 5) < 0.32f * amountK.pow(0.7f)) 1 else 0) + (if (amountK > 1.6f && u01(hs, 6) < 0.35f) 1 else 0)
            for (c in 0 until nCh) {
                val hc = ParticleNoise.mix(hs + c * 7919)
                // Extra channels leave well apart from the first one, so no two channels cross.
                val a = if (c == 0) a0 else a0 + (if (c == 1) 1f else -1f) * (if (u01(hs, 9) < 0.5f) 1f else -1f) *
                    min(0.5f * spread + 0.35f, 1.35f + 0.6f * u01(hc, 1))
                val len = reach * (0.62f + 0.38f * u01(hc, 2)) * (if (c == 0) 1f else 0.72f)
                val ro = srcR * sqrt(u01(hc, 3))
                val rAng = u01(hc, 4) * TWO_PI
                channelWalk(cx, cy, ca, CH_STEPS, p.x + cos(rAng) * ro, p.y + sin(rAng) * ro, a, len, tort, hc)
                val mainI = if (c == 0) 1f else 0.72f
                drawChannel(out, cx, cy, CH_STEPS, coreW * mainI.pow(0.5f), haloW, 1f, 0.36f, inten * mainI, 1f, 0.42f,
                    true, sr, sg, sb, pr, pg, pb)
                ctx.particleCount++
                // Branches fork off the first two thirds of the channel, leaning away from it by 25-50 degrees;
                // some fork again into twigs.
                val nb = (2 + u01(hc, 5) * 3f * amountK.pow(0.5f)).toInt().coerceAtMost(7)
                for (b in 0 until nb) {
                    val hb = ParticleNoise.mix(hc + 104729 * (b + 1))
                    val at = (2 + (u01(hb, 1) * CH_STEPS * 0.62f).toInt()).coerceIn(1, CH_STEPS - 4)
                    val f0 = at.toFloat() / CH_STEPS
                    val side = if (u01(hb, 2) < 0.5f) -1f else 1f
                    val bAng = ca[at] + side * (0.44f + 0.42f * u01(hb, 3))
                    val bLen = len * (1f - f0) * (0.28f + 0.34f * u01(hb, 4))
                    channelWalk(bx, by, ba, BR_STEPS, cx[at], cy[at], bAng, bLen, tort * 0.85f, hb)
                    val k0 = 1f - 0.64f * f0
                    drawChannel(out, bx, by, BR_STEPS, coreW * mainI.pow(0.5f) * 0.55f, haloW * 0.55f, k0, 0.22f * k0,
                        inten * mainI * 0.58f, k0, 0.15f * k0, true, sr, sg, sb, pr, pg, pb)
                    val nt = (u01(hb, 5) * 2.4f).toInt()
                    for (q in 0 until nt) {
                        val ht = ParticleNoise.mix(hb + 7907 * (q + 1))
                        val at2 = (1 + (u01(ht, 1) * BR_STEPS * 0.6f).toInt()).coerceIn(1, BR_STEPS - 3)
                        val f1 = at2.toFloat() / BR_STEPS
                        val tAng = ba[at2] + (if (u01(ht, 2) < 0.5f) -1f else 1f) * (0.45f + 0.45f * u01(ht, 3))
                        val tLen = bLen * (1f - f1) * (0.35f + 0.35f * u01(ht, 4))
                        channelWalk(tx, ty, ta, TW_STEPS, bx[at2], by[at2], tAng, tLen, tort * 0.8f, ht)
                        val k1 = k0 * (1f - 0.6f * f1)
                        drawChannel(out, tx, ty, TW_STEPS, coreW * 0.3f * k1, 0f, 1f, 0.3f, inten * mainI * 0.34f * k1, 1f, 0.2f,
                            false, sr, sg, sb, pr, pg, pb)
                    }
                }
            }
        }

        // Hot spot at the source while striking.
        val e = min(1.6f, envSum)
        if (e > 0f) {
            out.dot(FINE_ADD, p.x, p.y, 0.0075f * u * ctx.sizeK(s), sr, sg, sb, 1.1f * e * cfg.intensity)
            out.dot(SOFT_ADD, p.x, p.y, 0.028f * u * ctx.sizeK(s), pr, pg, pb, 0.3f * e * cfg.intensity)
        }
        // Crackle: small arcs flickering around the source all the time (re-shaped every CRACKLE_SLOT), plus a
        // faint corona, so a paused frame between strikes still shows live electricity. A cold emitter starts
        // from nothing and crackles within the first frame.
        val crackIn = if (ctx.prewarm) 1f else ParticleLuts.smoothstep(0f, 0.03f, t.toFloat())
        if (t >= 0.0 && crackIn > 0f) {
            val slot = floor(t / CRACKLE_SLOT).toLong()
            val inSlot = ((t - slot * CRACKLE_SLOT) / CRACKLE_SLOT).toFloat()
            val nArc = (3.5f * amountK.pow(0.6f)).roundToInt().coerceIn(2, 7)
            var drawn = 0
            for (k in 0 until nArc) {
                val hk = ParticleNoise.hash(ctx.seed, ParticleEffects.S_CRACKLE, slot * 16L + k)
                if (u01(hk, 0) > 0.78f) continue
                val arcLen = (0.02f + 0.045f * u01(hk, 1) * u01(hk, 1)) * u * s
                val arcA = dir + s11(hk, 2) * 0.5f * max(spread, 2.2f)
                channelWalk(tx, ty, ta, CRACKLE_STEPS, p.x, p.y, arcA, arcLen, tort * 1.5f, hk)
                val ci = crackIn * cfg.intensity * (0.6f + 0.4f * u01(hk, 3)) * (1f - 0.5f * inSlot)
                drawChannel(out, tx, ty, CRACKLE_STEPS, coreW * 0.62f, haloW * 0.45f, 1f, 0.3f, ci, 1f, 0.25f, true,
                    sr, sg, sb, pr, pg, pb)
                drawn++
            }
            val corona = crackIn * (0.16f + 0.1f * ParticleNoise.noise1(ctx.tf * 11f, ctx.seed and 511)) * cfg.intensity
            out.dot(FINE_ADD, p.x, p.y, 0.0055f * u * ctx.sizeK(s), lerp(pr, sr, 0.6f), lerp(pg, sg, 0.6f), lerp(pb, sb, 0.6f), corona)
            if (drawn > 0 || corona > 0f) ctx.particleCount++
        }
    }

    /**
     * A lightning channel: a walk of [n] equal steps from (x0, y0) heading [a] over about [len]. The heading
     * wanders slowly (smooth noise), kinks every few steps and jitters at every step (about 16 degrees, like
     * real channels), but stays within ~70 degrees of [a], so the channel always advances and never loops
     * back on itself. Points go to px/py[0..n], the heading of step i to ang[i].
     */
    private fun channelWalk(px: FloatArray, py: FloatArray, ang: FloatArray, n: Int, x0: Float, y0: Float, a: Float, len: Float,
                            tort: Float, h: Int) {
        val step = len / n
        val ph = u01(h, 11) * 40f
        val ch = h and 511
        px[0] = x0
        py[0] = y0
        var kink = 0f
        for (i in 0 until n) {
            if (i % 4 == 0) kink = s11(h, 300 + i / 4) * 0.3f * tort
            val wander = 0.5f * tort * ParticleNoise.noise1(ph + i * (2.4f / n), ch)
            val jit = s11(h, 40 + i) * 0.28f * tort
            val th = a + (wander + kink + jit).coerceIn(-1.2f, 1.2f)
            ang[i] = th
            // Steps vary in length a little, so kinks do not fall on a regular grid.
            val l = step * (0.7f + 0.6f * u01(h, 900 + i))
            px[i + 1] = px[i] + cos(th) * l
            py[i + 1] = py[i] + sin(th) * l
        }
        ang[n] = ang[n - 1]
    }

    /**
     * Draws a channel of [n] steps: a crisp core (width [coreW] times the taper from [w0] at the start to [w1]
     * at the end) and, with [halo], a soft halo of width [haloW]; brightness tapers from [i0] to [i1] times
     * [inten].
     */
    private fun drawChannel(
        out: ParticleDrawList, px: FloatArray, py: FloatArray, n: Int,
        coreW: Float, haloW: Float, w0: Float, w1: Float, inten: Float, i0: Float, i1: Float, halo: Boolean,
        sr: Float, sg: Float, sb: Float, pr: Float, pg: Float, pb: Float
    ) {
        if (inten <= 0f) return
        val last = n.toFloat()
        for (j in 0 until n) {
            val f0 = j / last
            val f1 = (j + 1) / last
            val wa = w0 + (w1 - w0) * f0
            val wb = w0 + (w1 - w0) * f1
            val ia = (i0 + (i1 - i0) * f0) * inten
            val ib = (i0 + (i1 - i0) * f1) * inten
            out.streak(FINE_ADD, px[j], py[j], px[j + 1], py[j + 1], coreW * wa, coreW * wb,
                sr, sg, sb, sr, sg, sb, 2.3f * ia, 2.3f * ib, false)
            if (halo && haloW > 0f) {
                out.streak(SOFT_ADD, px[j], py[j], px[j + 1], py[j + 1], haloW * (0.5f + 0.5f * wa), haloW * (0.5f + 0.5f * wb),
                    pr, pg, pb, pr, pg, pb, 0.6f * ia, 0.6f * ib, false)
            }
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
        val rc = 0.032f * u * ctx.sizeK(s) * pulse * (0.6f + 0.4f * fadeIn)
        val inten = cfg.intensity * fadeIn

        // Core orb: wide halo, coloured body, swirling plasma texture, hot white centre.
        out.dot(SOFT_ADD, cx, cy, rc * 2.6f, pr, pg, pb, 0.30f * inten)
        out.dot(SOFT_ADD, cx, cy, rc * 1.1f, lerp(pr, sr, 0.25f), lerp(pg, sg, 0.25f), lerp(pb, sb, 0.25f), 0.75f * inten * pulse)
        for (q in 0 until 9) {
            val ang = q * (TWO_PI / 9f) + tf * (1.4f + 0.23f * q) * cfg.speed * (if (q % 2 == 0) 1f else -1f)
            val wob = ParticleNoise.noise1(tf * 2.6f + q * 1.7f, ch + q)
            val rr = rc * (0.58f + 0.22f * wob)
            out.dot(SOFT_ADD, cx + cos(ang) * rr, cy + sin(ang) * rr * 0.92f, rc * 0.5f,
                lerp(pr, sr, 0.45f), lerp(pg, sg, 0.45f), lerp(pb, sb, 0.45f), 0.2f * inten * (0.7f + 0.3f * wob))
        }
        // A small hot centre fading into the body, not a wide flat white disc.
        out.dot(FINE_ADD, cx, cy, rc * 0.34f, sr, sg, sb, 1.6f * inten * pulse)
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
            val w0 = 0.0034f * u * ctx.sizeK(s)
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
            val w = 0.0022f * u * ctx.sizeK(s)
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
                drawBolt(out, ax, ay, arcPts, 0.0012f * u * ctx.sizeK(s), 0.0042f * u * ctx.sizeK(s), env * 0.8f, 0.6f,
                    sr, sg, sb, pr, pg, pb)
                ctx.particleCount++
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SPARKS: hot metal flakes thrown out fast, bending down under gravity and slowing with drag. Each is
    // drawn as a long exposure of its last tenth of a second or so along its curved path (so fast sparks
    // leave long streaks and the gravity bend shows), hotter at the head than towards the tail. A spark is
    // white-hot only briefly, then cools through the highlight and primary colours to deep red, thinning as
    // it ages. A steady trickle over the whole cone plus bursts thrown towards one side of it.
    // ---------------------------------------------------------------------------------------------

    /** Longest spark life, in units of the nominal life (see [spark]). */
    private const val SPARK_LIFE_MAX = 1.0
    /** Points along a spark's exposure trail. */
    private const val SPARK_TRAIL_PTS = 4
    /**
     * Beyond this object scale a spark's exposure gets shorter, so its streak stops growing on screen: on a
     * huge tracked object the sparks fly as far as ever, but a frame costs about as much as at this scale.
     */
    private const val SPARK_TRAIL_SCALE_MAX = 1.5f

    fun sparks(ctx: ParticleSimContext) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val t = ctx.tSec
        val life0 = 1.0 * cfg.lifetime
        val spread = cfg.spreadDeg * DEG
        val trickle = min(55.0 * cfg.amount, 300.0 / life0)
        ctx.forEachBirth(trickle, life0 * SPARK_LIFE_MAX, ParticleEffects.S_MAIN) { _, birth, h ->
            spark(ctx, birth, h, life0, 1f, 0f, 1f)
        }
        // Bursts: 1-2 per second, 20-45 sparks each, thrown towards one side of the cone.
        val e0 = floor(t - life0 * SPARK_LIFE_MAX - 1.0).toLong()
        val e1 = floor(t).toLong()
        for (e in e0..e1) {
            if (!ctx.prewarm && e < 0L) continue
            val he = ParticleNoise.hash(ctx.seed, ParticleEffects.S_BURST, e)
            val nb = if (u01(he, 0) < 0.55f) 2 else 1
            for (b in 0 until nb) {
                val bt = e + u01(he, 1 + b).toDouble()
                if (bt > t || t - bt > life0 * SPARK_LIFE_MAX + 0.07) continue
                if (!ctx.prewarm && bt < 0.0) continue
                val n = ((20 + (u01(he, 5 + b) * 25f).toInt()) * cfg.amount).roundToInt().coerceAtMost(240)
                val aOff = s11(he, 8 + b) * 0.3f * spread
                for (j in 0 until n) {
                    val h = ParticleNoise.hash(ctx.seed, ParticleEffects.S_BURST, e * 1_000_003L + b * 4096L + j)
                    val birth = bt + u01(h, 9) * 0.07
                    if (birth > t) continue
                    spark(ctx, birth, h, life0, 1.25f, aOff, 0.55f)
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
            ctx.out.dot(FINE_ADD, p.x, p.y, 0.005f * u * ctx.sizeK(s), sr, sg, sb, (0.85f + 0.55f * flare) * fl * fade * cfg.intensity)
            ctx.out.dot(SOFT_ADD, p.x, p.y, 0.02f * u * ctx.sizeK(s), pr, pg, pb, (0.16f + 0.2f * flare) * fl * fade * cfg.intensity)
            ctx.particleCount++
        }
    }

    /**
     * One spark born at [birth]: thrown along the emission direction turned by [aOff], within [coneK] of the
     * spread, at [boost] times the normal speed.
     */
    private fun spark(ctx: ParticleSimContext, birth: Double, h: Int, life0: Double, boost: Float, aOff: Float, coneK: Float) {
        val cfg = ctx.cfg
        val u = ctx.unit
        val life = (life0 * (0.45 + (SPARK_LIFE_MAX - 0.45) * u01(h, 1))).toFloat()
        val age = (ctx.tSec - birth).toFloat()
        if (age < 0f || age >= life) return
        val lu = age / life
        val p = ctx.birthPose(birth)
        if (!p.visible) return
        val s = p.scale
        val pr = red(cfg.colorArgb); val pg = green(cfg.colorArgb); val pb = blue(cfg.colorArgb)
        val sr = red(cfg.secondaryColorArgb); val sg = green(cfg.secondaryColorArgb); val sb = blue(cfg.secondaryColorArgb)
        val a = (cfg.directionDeg + p.rotationDeg) * DEG + aOff + s11(h, 2) * 0.5f * coneK * cfg.spreadDeg * DEG
        val sp = (0.5f + 1.0f * u01(h, 3).pow(0.8f)) * u * s * cfg.speed * boost
        val vx0 = cos(a) * sp
        val vy0 = sin(a) * sp
        val g = 2.0f * u * s * cfg.gravity
        val k = 1.5f
        ctx.diskPointScaled(u01(h, 4), u01(h, 5), cfg.emitterRadius * u * s)
        val x0 = p.x + ctx.vec2[0]
        val y0 = p.y + ctx.vec2[1]
        // Exposure trail: the path over the last `trail` seconds (longer for fast sparks, as their streak
        // covers more ground in the same time), sampled along the curve.
        val trail = (0.08f + 0.08f * u01(h, 7)) * min(1f, SPARK_TRAIL_SCALE_MAX / max(s, 1e-3f))
        val frame = floor(ctx.tSec / 0.033).toLong()
        val twinkle = 0.8f + 0.2f * u01(ParticleNoise.hash(h, 3, frame), 0)
        val iHead = 1.5f * cfg.intensity * (1f - lu).pow(1.2f) * twinkle
        val w = 0.002f * u * ctx.sizeK(s) * (0.8f + 0.4f * u01(h, 6)) * (1f - 0.4f * lu)
        val out = ctx.out
        val col = ctx.scratch3
        var hx = x0 + kinPos(vx0, 0f, k, age)
        var hy = y0 + kinPos(vy0, g, k, age)
        // Fresh sparks are white-hot only briefly, then glow gold and cool to deep red.
        val heat = (1f - lu).pow(1.5f)
        sparkColour(heat, pr, pg, pb, sr, sg, sb, col)
        var hr = col[0]; var hg = col[1]; var hb = col[2]
        var hi = iHead
        var hw = w
        for (q in 1..SPARK_TRAIL_PTS) {
            val f = q.toFloat() / SPARK_TRAIL_PTS
            val tq = max(0f, age - trail * f)
            val qx = x0 + kinPos(vx0, 0f, k, tq)
            val qy = y0 + kinPos(vy0, g, k, tq)
            // The tail has cooled further and fades out.
            sparkColour(heat * (1f - 0.55f * f), pr, pg, pb, sr, sg, sb, col)
            val qi = iHead * (1f - f).pow(1.3f)
            val qw = w * (1f - 0.45f * f)
            out.streak(FINE_ADD, qx, qy, hx, hy, qw, hw, col[0], col[1], col[2], hr, hg, hb, qi, hi, q == 1)
            hx = qx; hy = qy; hr = col[0]; hg = col[1]; hb = col[2]; hi = qi; hw = qw
            if (tq <= 0f) break
        }
        ctx.particleCount++
    }

    /**
     * Spark colour at [heat] (1 = fresh, 0 = cold) into out[0..2]: white-hot, the highlight colour, the primary
     * colour, then deep red.
     */
    private fun sparkColour(heat: Float, pr: Float, pg: Float, pb: Float, sr: Float, sg: Float, sb: Float, out: FloatArray) {
        val hh = ParticleLuts.clamp01(heat)
        if (hh > 0.72f) {
            val f = (hh - 0.72f) / 0.28f
            out[0] = lerp(sr, 1f, 0.3f * f); out[1] = lerp(sg, 1f, 0.3f * f); out[2] = lerp(sb, 1f, 0.3f * f)
        } else if (hh > 0.42f) {
            val f = ParticleLuts.smoothstep(0.42f, 0.72f, hh)
            out[0] = lerp(pr, sr, f); out[1] = lerp(pg, sg, f); out[2] = lerp(pb, sb, f)
        } else {
            val f = ParticleLuts.smoothstep(0f, 0.42f, hh)
            out[0] = lerp(pr.pow(2f) * 0.75f, pr, f); out[1] = lerp(pg.pow(2.6f) * 0.6f, pg, f); out[2] = lerp(pb.pow(3f) * 0.5f, pb, f)
        }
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
                val arm = (0.016f + 0.024f * u01(h, 11)) * u * ctx.sizeK(s) * (0.25f + 0.75f * tw)
                val armW = 0.0013f * u * ctx.sizeK(s)
                val coreW = 0.0032f * u * ctx.sizeK(s)
                val inten = 1.7f * env * (0.2f + 0.8f * tw)
                // Soft magical haze around each star.
                ctx.out.dot(SOFT_ADD, x, y, arm * 0.55f, cr, cg, cb, 0.12f * inten)
                // Hot white centre, tinted arms.
                ctx.out.glint(FINE_ADD, x, y, arm, armW, coreW, lerp(cr, 1f, 0.3f), lerp(cg, 1f, 0.3f), lerp(cb, 1f, 0.3f),
                    inten, s11(h, 12) * 0.26f + p.rotationDeg * DEG)
            } else {
                // Fine glowing dust, slightly motion-blurred along its drift.
                val w = (0.0018f + 0.0027f * u01(h, 11)) * u * ctx.sizeK(s)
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
            val w = (if (big) 0.005f + 0.0028f * u01(h, 11) else 0.0021f + 0.0025f * u01(h, 11)) * u * ctx.sizeK(s)
            val ib = if (big) inten * 0.8f else inten
            ctx.out.streak(FINE_ADD, xb, yb, xa, ya, w * 0.85f, w, cr, cg, cb, cr, cg, cb, ib * 0.7f, ib, true)
            ctx.particleCount++
        }
    }

    fun lerp(a: Float, b: Float, f: Float): Float = a + (b - a) * f
}
