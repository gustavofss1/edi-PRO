package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ProjectState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Particle emitters on Android (preview and export). Pure Kotlin, so the JVM unit tests run exactly this code.
 *
 * The particles come from the shared software renderer ([ParticleRenderer.renderLayers]) as two layers:
 * - the normal layer (straight ARGB), drawn SrcOver;
 * - the additive glow layer, which the renderer hands over as opaque ARGB (black = no light). It is turned
 *   into straight alpha ([AndroidParticleMath.additiveToStraightAlpha]: a = max(r, g, b), rgb = rgb / a), so it
 *   can live in a bitmap with transparency. Drawn with additive blending (Compose `BlendMode.Plus`,
 *   `PorterDuff.Mode.ADD`) it adds exactly its light over an opaque picture, like the desktop.
 *
 * In the export the overlay canvas is usually transparent (the video is mixed in later on the GPU). There the
 * light goes into the canvas memory above alpha ([AndroidParticleMath.compositeRawPremultiplied]): colour is
 * added, alpha is not, so the GPU mix `overlay.rgb + video * (1 - overlay.a)` adds it to the video exactly like
 * the desktop compositor does, with no dark rim and no grey haze.
 *
 * Particle light: Android has no 3D relight for particles (that runs on the desktop only). The light an emitter
 * casts ([ParticleSystem.lightAt], with its flicker and strikes) is drawn as a soft 2D glow around the emitter
 * ([ParticleGlow]), added to the picture like the glow layer, in the preview and in the export.
 */

/**
 * Soft 2D glow of an emitter's light, in render-canvas pixels: a radial gradient of one hue whose alpha falls
 * off smoothly from the centre to [radius].
 *
 * The glow is additive light `L(t) = colour * strength(t)`, stored the same way as the particle glow layer:
 * straight alpha `max(L)` with the hue [rgb] at full brightness, so drawn with additive blending it adds
 * exactly `L` to the picture.
 */
class ParticleGlow(
    val x: Float,
    val y: Float,
    val radius: Float,
    /** Light hue at full brightness, 0xRRGGBB (its brightest channel is 255). */
    val rgb: Int,
    /** Gradient stop positions, 0 (centre) to 1 (edge). */
    val positions: FloatArray,
    /** Straight alpha at each stop, 0..1. */
    val alphas: FloatArray
) {
    /** Colour of stop [i] as 0xAARRGGBB (straight alpha). */
    fun argbAt(i: Int): Int = ((alphas[i] * 255f).roundToInt().coerceIn(0, 255) shl 24) or rgb
}

/** One emitter frame, in the pixels of the canvas it was rendered for. */
class AndroidParticleFrame(
    val canvasW: Int,
    val canvasH: Int,
    /** The particles, the additive layer already in straight alpha; null when nothing shows. */
    val layers: ParticleLayers?,
    /** The emitter's light as a 2D glow; null when it casts none. Drawn before [layers]. */
    val glow: ParticleGlow?,
    /** Where the emitter is (render-canvas px). */
    val emitter: ParticleEmitterPose
) {
    fun isEmpty(): Boolean = layers == null && glow == null
}

object AndroidParticleMath {

    /** Glow brightness at the centre per unit of light intensity (additive, 0..1). */
    const val GLOW_GAIN = 0.2f

    /** Brightest the glow centre gets, whatever the intensity. */
    const val GLOW_MAX = 0.5f

    private const val GLOW_STOPS = 14

    /** Fixed-point 16.16 reciprocals: RECIP[a] = 255 / a. */
    private val RECIP = IntArray(256) { a -> if (a == 0) 0 else ((255L shl 16) + a / 2).div(a).toInt() }

    /**
     * Opacity a particle layer is drawn with on top of its pose opacity (which the simulation applies itself):
     * the overlay animation's alpha times the clip fade in/out, as on the desktop.
     */
    fun layerOpacity(item: OverlayItem, localMs: Long, effectiveDurationMs: Long): Float {
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, effectiveDurationMs)
        val fade = ClipFadeMath.videoFadeAlpha(localMs, effectiveDurationMs, item.videoFadeInMs, item.videoFadeOutMs)
        val a = anim.alphaMul * fade
        return if (a.isFinite()) a.coerceIn(0f, 1f) else 0f
    }

    /**
     * Turns the renderer's opaque additive layer (black = no light) into straight-alpha ARGB, in place, for the
     * first [count] pixels: `a = max(r, g, b)`, `rgb = round(rgb * 255 / a)`.
     *
     * Premultiplying the result again (what Android does when the pixels go into a bitmap) gives back exactly
     * the original light, so nothing is lost: the pixel covers max(r, g, b) and adds (r, g, b).
     */
    fun additiveToStraightAlpha(pixels: IntArray, count: Int) {
        val n = min(count, pixels.size)
        for (i in 0 until n) {
            val c = pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val a = max(r, max(g, b))
            pixels[i] = when (a) {
                0 -> 0
                255 -> c or -0x1000000
                else -> {
                    val s = RECIP[a]
                    val sr = min(255, (r * s + 0x8000) ushr 16)
                    val sg = min(255, (g * s + 0x8000) ushr 16)
                    val sb = min(255, (b * s + 0x8000) ushr 16)
                    (a shl 24) or (sr shl 16) or (sg shl 8) or sb
                }
            }
        }
    }

    /** Smooth falloff of the light glow: 1 at the centre, 0 at the edge, no visible ring. */
    fun glowProfile(t: Float): Float {
        if (!(t < 1f)) return 0f
        val tt = max(0f, t)
        val q = 1f - tt * tt
        return q * q / (1f + 6f * tt * tt)
    }

    /**
     * The 2D glow for a light sample, or null when it would not show. [opacity] is the layer opacity (the pose
     * opacity is already inside the sample's intensity).
     */
    fun glowFor(light: ParticleLightSample, opacity: Float): ParticleGlow? {
        val peak = min(light.intensity * GLOW_GAIN, GLOW_MAX) * opacity.coerceIn(0f, 1f)
        if (!(peak > 0.003f) || !(light.radiusPx > 1f) || !light.x.isFinite() || !light.y.isFinite()) return null
        val argb = light.colorArgb
        val r = ((argb shr 16) and 0xFF).toInt()
        val g = ((argb shr 8) and 0xFF).toInt()
        val b = (argb and 0xFF).toInt()
        val m = max(r, max(g, b))
        // A black light casts nothing.
        if (m <= 0) return null
        val hue = (((r * 255 + m / 2) / m) shl 16) or (((g * 255 + m / 2) / m) shl 8) or ((b * 255 + m / 2) / m)
        val strength = peak * (m / 255f)
        val positions = FloatArray(GLOW_STOPS) { i -> i / (GLOW_STOPS - 1f) }
        val alphas = FloatArray(GLOW_STOPS) { i -> (strength * glowProfile(positions[i])).coerceIn(0f, 1f) }
        return ParticleGlow(light.x, light.y, light.radiusPx, hue, positions, alphas)
    }

    /** Straight alpha of [glow] at distance [d] px from its centre (the gradient's linear interpolation). */
    fun glowAlphaAt(glow: ParticleGlow, d: Float): Float {
        val t = d / glow.radius
        if (!(t < 1f)) return glow.alphas.last()
        val pos = glow.positions
        var i = 1
        while (i < pos.lastIndex && pos[i] < t) i++
        val t0 = pos[i - 1]
        val t1 = pos[i]
        val f = if (t1 > t0) ((t - t0) / (t1 - t0)).coerceIn(0f, 1f) else 0f
        return glow.alphas[i - 1] + (glow.alphas[i] - glow.alphas[i - 1]) * f
    }

    /**
     * Composites one emitter frame into raw premultiplied canvas memory, for the export's GPU mix
     * (`overlay.rgb + video * (1 - overlay.a)`): the light glow first, then the normal layer SrcOver, then the
     * glow layer. Light is added to the colour channels only, so over transparent canvas it is stored above
     * alpha and adds to the video instead of covering it; over opaque pixels it is the plain additive blend.
     *
     * [raw] is Android ARGB_8888 memory read as little-endian ints (bytes R, G, B, A, so `0xAABBGGRR`), as
     * `Bitmap.copyPixelsToBuffer` fills an IntBuffer. [frame] must come from [AndroidParticleRenderer.render]
     * with `straightAdditive = false` and the same canvas size. Returns true when light was added (the canvas
     * then holds colour above alpha, see [splitLightAboveAlpha]).
     */
    fun compositeRawPremultiplied(raw: IntArray, canvasW: Int, canvasH: Int, frame: AndroidParticleFrame): Boolean {
        require(raw.size >= canvasW * canvasH) { "raw canvas too small" }
        var light = false
        frame.glow?.let { light = addGlowRaw(raw, canvasW, canvasH, it) }
        val layers = frame.layers ?: return light
        val lw = layers.width
        val x0 = max(0, layers.left)
        val y0 = max(0, layers.top)
        val x1 = min(canvasW, layers.left + lw)
        val y1 = min(canvasH, layers.top + layers.height)
        if (x0 >= x1 || y0 >= y1) return light
        layers.normal?.let { normal ->
            for (y in y0 until y1) {
                var k = (y - layers.top) * lw + (x0 - layers.left)
                var i = y * canvasW + x0
                for (x in x0 until x1) {
                    val n = normal[k++]
                    val na = n ushr 24
                    if (na != 0) {
                        val d = raw[i]
                        val inv = 255 - na
                        val r = mulDiv255(((n ushr 16) and 0xFF), na) + mulDiv255(d and 0xFF, inv)
                        val g = mulDiv255(((n ushr 8) and 0xFF), na) + mulDiv255((d ushr 8) and 0xFF, inv)
                        val b = mulDiv255(n and 0xFF, na) + mulDiv255((d ushr 16) and 0xFF, inv)
                        val a = na + mulDiv255(d ushr 24, inv)
                        raw[i] = (a shl 24) or (min(255, b) shl 16) or (min(255, g) shl 8) or min(255, r)
                    }
                    i++
                }
            }
        }
        layers.additive?.let { additive ->
            for (y in y0 until y1) {
                var k = (y - layers.top) * lw + (x0 - layers.left)
                var i = y * canvasW + x0
                for (x in x0 until x1) {
                    val c = additive[k++]
                    if ((c and 0xFFFFFF) != 0) {
                        val d = raw[i]
                        val r = min(255, (d and 0xFF) + ((c ushr 16) and 0xFF))
                        val g = min(255, ((d ushr 8) and 0xFF) + ((c ushr 8) and 0xFF))
                        val b = min(255, ((d ushr 16) and 0xFF) + (c and 0xFF))
                        raw[i] = (d and -0x1000000) or (b shl 16) or (g shl 8) or r
                        light = true
                    }
                    i++
                }
            }
        }
        return light
    }

    /**
     * Adds [glow] to raw premultiplied memory (layout as in [compositeRawPremultiplied]) as light: colour only,
     * alpha untouched, with a 4x4 ordered dither so the wide, faint gradient shows no bands. Returns true when
     * anything was added.
     */
    private fun addGlowRaw(raw: IntArray, w: Int, h: Int, glow: ParticleGlow): Boolean {
        val r = glow.radius
        if (!(r > 1f) || !glow.x.isFinite() || !glow.y.isFinite()) return false
        val r2 = r * r
        val toLut = GLOW_LUT / r2
        // Light per channel (1/65536 of a level) by squared distance, as the gradient interpolates it.
        val hr = (glow.rgb ushr 16) and 0xFF
        val hg = (glow.rgb ushr 8) and 0xFF
        val hb = glow.rgb and 0xFF
        val lutR = IntArray(GLOW_LUT + 1)
        val lutG = IntArray(GLOW_LUT + 1)
        val lutB = IntArray(GLOW_LUT + 1)
        var reach = 0
        for (i in 0 until GLOW_LUT) {
            val s = (glowAlphaAt(glow, kotlin.math.sqrt(i / GLOW_LUT.toFloat()) * r) * 65536f).roundToInt()
                .coerceIn(0, 65536)
            lutR[i] = hr * s
            lutG[i] = hg * s
            lutB[i] = hb * s
            // Beyond this the light stays under a level even with the largest dither step.
            if (max(lutR[i], max(lutG[i], lutB[i])) + BAYER_MAX >= 65536) reach = i + 1
        }
        if (reach == 0) return false
        val reach2 = reach / toLut
        val y0 = max(0, (glow.y - r).toInt())
        val y1 = min(h - 1, (glow.y + r).toInt() + 1)
        var any = false
        for (y in y0..y1) {
            val dy = y + 0.5f - glow.y
            val dy2 = dy * dy
            if (dy2 >= reach2) continue
            val span = kotlin.math.sqrt(reach2 - dy2)
            val xs = max(0, (glow.x - span).toInt())
            val xe = min(w - 1, (glow.x + span).toInt() + 1)
            if (xs > xe) continue
            val ditherRow = (y and 3) shl 2
            var dx = xs + 0.5f - glow.x
            var i = y * w + xs
            for (x in xs..xe) {
                val k = ((dx * dx + dy2) * toLut).toInt()
                dx += 1f
                if (k < reach) {
                    val t = BAYER[ditherRow or (x and 3)]
                    val lr = (lutR[k] + t) ushr 16
                    val lg = (lutG[k] + t) ushr 16
                    val lb = (lutB[k] + t) ushr 16
                    if ((lr or lg or lb) != 0) {
                        val d = raw[i]
                        val nr = min(255, (d and 0xFF) + lr)
                        val ng = min(255, ((d ushr 8) and 0xFF) + lg)
                        val nb = min(255, ((d ushr 16) and 0xFF) + lb)
                        raw[i] = (d and -0x1000000) or (nb shl 16) or (ng shl 8) or nr
                        any = true
                    }
                }
                i++
            }
        }
        return any
    }

    /**
     * Moves the light stored above alpha in [raw] (see [compositeRawPremultiplied]) into [saved], leaving valid
     * premultiplied pixels, for code that rewrites the canvas through straight-alpha pixels (which would lose
     * it). [saved] gets the excess colour in its low bytes and the pixel's alpha in the top byte. Returns false
     * when no pixel had light above alpha. Put it back with [restoreLightAboveAlpha].
     */
    fun splitLightAboveAlpha(raw: IntArray, saved: IntArray, count: Int): Boolean {
        val n = min(count, min(raw.size, saved.size))
        var any = false
        for (i in 0 until n) {
            val d = raw[i]
            val a = d ushr 24
            val r = d and 0xFF
            val g = (d ushr 8) and 0xFF
            val b = (d ushr 16) and 0xFF
            if (r <= a && g <= a && b <= a) {
                saved[i] = 0
                continue
            }
            val er = max(0, r - a)
            val eg = max(0, g - a)
            val eb = max(0, b - a)
            saved[i] = (a shl 24) or (eb shl 16) or (eg shl 8) or er
            raw[i] = (a shl 24) or (min(b, a) shl 16) or (min(g, a) shl 8) or min(r, a)
            any = true
        }
        return any
    }

    /**
     * Adds back the light [splitLightAboveAlpha] saved, dimmed by what was drawn over it in the meantime: the
     * coverage added since is read from the alpha change, transmittance `(255 - a_now) / (255 - a_before)`.
     */
    fun restoreLightAboveAlpha(raw: IntArray, saved: IntArray, count: Int) {
        val n = min(count, min(raw.size, saved.size))
        for (i in 0 until n) {
            val s = saved[i]
            if ((s and 0xFFFFFF) == 0) continue
            val d = raw[i]
            val before = 255 - (s ushr 24)
            val now = 255 - (d ushr 24)
            if (now <= 0 || before <= 0) continue
            val t = min(256, (now * 256 + before / 2) / before)
            val r = min(255, (d and 0xFF) + (((s and 0xFF) * t + 128) ushr 8))
            val g = min(255, ((d ushr 8) and 0xFF) + ((((s ushr 8) and 0xFF) * t + 128) ushr 8))
            val b = min(255, ((d ushr 16) and 0xFF) + ((((s ushr 16) and 0xFF) * t + 128) ushr 8))
            raw[i] = (d and -0x1000000) or (b shl 16) or (g shl 8) or r
        }
    }

    /** round(a * b / 255) for bytes, as Skia computes premultiplied blends. */
    private fun mulDiv255(a: Int, b: Int): Int {
        val p = a * b + 128
        return (p + (p ushr 8)) ushr 8
    }

    private const val GLOW_LUT = 1024

    /** 4x4 ordered dither thresholds, in 1/65536 of a level (centred on half a level). */
    private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5).let { m ->
        IntArray(16) { i -> m[i] * 4096 + 2048 }
    }
    private const val BAYER_MAX = 15 * 4096 + 2048

    /**
     * Size to render a preview layer at: the canvas size, scaled down so its short side is at most
     * [maxShortSide] (the particle look does not depend on the resolution).
     */
    fun renderSize(canvasW: Float, canvasH: Float, maxShortSide: Int): Pair<Int, Int> {
        val w = max(1f, canvasW)
        val h = max(1f, canvasH)
        val s = min(1f, maxShortSide / min(w, h))
        return max(1, (w * s).roundToInt()) to max(1, (h * s).roundToInt())
    }
}

/**
 * Renders PARTICLES items into [AndroidParticleFrame]s. Keeps its layer arrays between frames, so use one
 * instance per consumer, from one thread at a time, and finish with a frame's layers (copy them into a bitmap)
 * before rendering the next.
 */
class AndroidParticleRenderer {
    private var reuse: ParticleLayers? = null

    /**
     * Emitter [item] at item-local [localMs] on a [canvasW] x [canvasH] canvas. Tracking (desktop-made) is
     * followed through [ParticleTrackResolver] with pixelSnap = false and the clip played forwards, like every
     * other Android layer. Returns null when the item is not an emitter.
     *
     * [straightAdditive] = hand the glow layer over in straight alpha (for bitmaps and additive blending);
     * false keeps the renderer's opaque light values, for [AndroidParticleMath.compositeRawPremultiplied].
     */
    fun render(
        project: ProjectState,
        item: OverlayItem,
        localMs: Long,
        canvasW: Int,
        canvasH: Int,
        straightAdditive: Boolean = true
    ): AndroidParticleFrame? {
        val cfg = item.particles ?: return null
        if (canvasW <= 0 || canvasH <= 0) return null
        val effDur = project.effectiveDurationMs(item)
        val opacity = AndroidParticleMath.layerOpacity(item, localMs, effDur)
        val pose = ParticleTrackResolver.emitterPoseAt(project, item, cfg, localMs, canvasW, canvasH, pixelSnap = false)
        if (opacity <= 0f) return AndroidParticleFrame(canvasW, canvasH, null, null, pose)
        val simOriginMs = item.trimStartMs + cfg.timeOffsetMs
        val frame = ParticleSystem.simulate(cfg, localMs, simOriginMs, canvasW, canvasH) { ms ->
            if (ms == localMs) pose
            else ParticleTrackResolver.emitterPoseAt(project, item, cfg, ms, canvasW, canvasH, pixelSnap = false)
        }
        val layers = ParticleRenderer.renderLayers(frame, opacity, reuse)
        if (layers != null) {
            reuse = layers
            if (straightAdditive) {
                layers.additive?.let { AndroidParticleMath.additiveToStraightAlpha(it, layers.width * layers.height) }
            }
        }
        val glow = ParticleSystem.lightAt(cfg, localMs, simOriginMs, pose, canvasW, canvasH)
            ?.let { AndroidParticleMath.glowFor(it, opacity) }
        return AndroidParticleFrame(canvasW, canvasH, layers, glow, pose)
    }
}
