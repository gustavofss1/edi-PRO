package com.edipro.desktop.media

import com.edipro.videoeditor.ai.ParticleRenderer
import com.edipro.videoeditor.ai.ParticleSystem
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.ClipPlacement
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightNearField
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.VirtualLight3D
import java.awt.image.BufferedImage
import java.awt.image.ColorModel
import java.awt.image.DataBufferInt
import java.awt.image.DirectColorModel
import java.awt.image.Raster
import java.awt.image.SinglePixelPackedSampleModel
import java.util.stream.IntStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Particle emitters ([OverlayType.PARTICLES]) in the desktop compositor. The preview and every export (MP4, GIF,
 * PNG still) go through here, so what the user sees is what gets exported:
 * - [drawEmitter] composites the particle layer straight into the canvas pixels (glow is added as light, smoke and
 *   confetti are normal-blended), only inside the frame's dirty bounds;
 * - [lightsAt] gives the artificial light of every active emitter ([ParticleEmitterConfig.light]) in canvas px, and
 *   [layerRelight] turns those lights into 3D relight lights ([VirtualLight3D]) of one video/photo layer under the
 *   emitter, in that layer's oriented-image coordinates, so the Luz 3D renderer lights the person and the scene.
 *
 * A particle light is a small source right next to the scene ([RelightNearField]): the glowing body of the effect
 * (a flame from its root up, an energy ball, a bolt's first branch) strongly lights the finger, the hand, the face or
 * the wall next to it and falls off quickly beyond it, ending at the light's reach; it does not grade the whole frame.
 */
internal object DesktopParticleCompositor {

    /**
     * Renderer z of a particle light on a layer with an analysed depth. The near field places the light just in front
     * of the surface under it ([DEPTH_NEAR_HEIGHT]); z only tells it apart from [FLAT_LIGHT_Z] (cache keys, the light
     * list).
     */
    const val DEPTH_LIGHT_Z = 0.7f

    /**
     * Particle light intensity to renderer intensity with an analysed depth (the subject takes the full light, the
     * highlight guard is milder than on a flat surface).
     */
    const val DEPTH_INTENSITY_GAIN = 1.25f

    /**
     * Height of a particle light above the surface under it with an analysed depth, in radii of its glowing body
     * ([com.edipro.videoeditor.ai.ParticleLightSample.coreRadiusPx]). Higher than on a flat surface ([NEAR_HEIGHT]): the
     * relief of a depth map turns away from a light right above it (along a raised finger its normals point down and
     * away from the flame at its tip), so a light just above the surface would only graze the finger and the hand.
     */
    const val DEPTH_NEAR_HEIGHT = 1.0f

    /**
     * Strength of the glowing body with an analysed depth ([RelightNearField.strength], times the body's own
     * [com.edipro.videoeditor.ai.ParticleLightSample.nearGain]), applied after the intensity limit. A light
     * [DEPTH_NEAR_HEIGHT] body radii above the surface gives the surface right under it 1 / (1 + height²) of its light
     * (half of it), so the body is twice as strong, and a little more for the relief that turns away from it: the
     * finger, the hand or the face right next to the effect takes at least the light the old studio falloff gave it,
     * while the rest of the subject and the frame do not.
     */
    const val DEPTH_BODY_STRENGTH = 2.3f

    /**
     * [RelightNearField.behindScale] with an analysed depth: what lies behind the subject (the wall, the sky) is much
     * farther from a light right next to the subject than the subject is thick, so it gets (almost) none of the light,
     * as a real small light source would give it.
     */
    const val DEPTH_BEHIND_SCALE = 1.5f

    /**
     * Renderer radius (where the light ends) / particle light reach with an analysed depth: the light's "alcance"
     * ([com.edipro.videoeditor.model.ParticleLightConfig.radius]) is where it ends. Inside it, the near field falls
     * off from the glowing body like a small lamp's light, so most of the light is within a few body radii.
     */
    const val DEPTH_RADIUS_GAIN = 1.0f

    /**
     * Share of the light that reaches what lies behind the subject (farther than the depth split: sky, sea, the
     * far wall) with an analysed depth: a soft glow there, the full light on the person and what is near them. The
     * subject starts at the surface the effect is on when that surface is part of it (a finger under a flame whose
     * thin depth is a little behind the split), see [RelightNearField].
     */
    const val DEPTH_BACKGROUND_SHARE = 0.2f

    /** Renderer z of a particle light on a layer without relief (see [DEPTH_LIGHT_Z]). */
    const val FLAT_LIGHT_Z = 0.9f

    /**
     * Particle light intensity to renderer intensity without relief (a flat surface, or the synthetic relief of a
     * Luz 3D without analysis). The light stays near the effect, so the fingertip under a flame gets a bright warm
     * pool while the sky and the far background get nothing.
     */
    const val FLAT_INTENSITY_GAIN = 1.1f

    /** Renderer radius / particle light reach without relief (see [DEPTH_RADIUS_GAIN]). */
    const val FLAT_RADIUS_GAIN = 1.0f

    /**
     * Height of a particle light above the surface under it without relief, in radii of its glowing body
     * ([com.edipro.videoeditor.ai.ParticleLightSample.coreRadiusPx]): close, so the surface right next to the effect
     * is lit almost at full strength, without a hot pinpoint. See [DEPTH_NEAR_HEIGHT] for an analysed depth.
     */
    const val NEAR_HEIGHT = 0.6f

    /**
     * Glowing body radius / reach of a light whose body size is not known (a light made by hand): a flame's.
     */
    const val FALLBACK_CORE_SHARE = 0.13

    /** Wrap of the light around the relief (softer = the light reaches further around arms and faces). */
    const val LIGHT_SOFTNESS = 0.55f

    /**
     * Renderer intensities above this are compressed smoothly (lightning strikes, boosted lights), so a flash stays a
     * flash on skin instead of washing it out; [INTENSITY_ROOM] is how much more the compression can still add.
     */
    const val INTENSITY_KNEE = 1.4f
    const val INTENSITY_ROOM = 1.0f

    /**
     * The particle light of a large picture is computed at (at least) the size the picture is shown at times this
     * margin, see [lightWorkingHeight]; rounded up to [WORKING_STEP] rows so a slowly zooming picture keeps its cached
     * depth field. The colour detail always comes from the full picture, so only the shape of the light needs these
     * rows: the shown size with an analysed depth (the light follows the person's outline), half of it on a flat
     * surface (a smooth glow).
     */
    private const val WORKING_MARGIN_DEPTH = 1.0
    private const val WORKING_MARGIN_FLAT = 0.5
    private const val WORKING_STEP = 120
    private const val MIN_WORKING_HEIGHT = 240

    /** Reduced light renders only pay off when the picture is clearly larger than the working size. */
    private const val REDUCED_MAX_FRACTION = 0.8

    /**
     * The light a lights-only render adds to a colour `s` (0..255) is about `(s + ALBEDO_OFFSET) * gain`: mostly in
     * proportion to the colour (diffuse light on the surface) plus a little that does not depend on it (the soft
     * highlight, about 8 % of the diffuse part near a particle light). The reduced light finds the gain of each
     * working pixel from its average colour and gives every full-resolution pixel `(s + offset) * gain`, so a dark or
     * bright detail keeps its own share of the light.
     */
    private const val ALBEDO_OFFSET = 16f

    /**
     * Share of a lights-only particle light (in 1/256) that a pixel keeps, by its own brightness (Rec. 709 luma,
     * 0..255). Dark and mid tones (skin, hands, clothes, a room) take all of it; the brightest pixels take less and
     * less, because in a photo they are mostly sky, sea, lamps and windows, which a light in front of them does not
     * brighten, or highlights that could only clip to white. On a flat surface (no depth map: the light cannot tell
     * the person from the bright sky behind them) the guard is strong; with an analysed depth the light already falls
     * on the subject, so only the brightest tones are eased.
     */
    private val FLAT_HIGHLIGHT_GUARD = highlightGuardTable(start = 0.42, end = 0.92, floor = 0.12)
    private val DEPTH_HIGHLIGHT_GUARD = highlightGuardTable(start = 0.62, end = 0.98, floor = 0.45)

    private const val ALPHA_MASK = -0x1000000

    /** Renderer limits (Relight3DRenderer clamps to the same range). */
    private const val MIN_RADIUS = 0.12
    private const val MAX_RADIUS = 1.8
    private const val MAX_INTENSITY = 2.5f
    private const val MIN_CORE = 0.004
    private const val MAX_CORE = 0.6

    /** Lights dimmer than this add nothing visible (the renderer skips lights at or below 0.005). */
    private const val MIN_INTENSITY = 0.01f

    /** Upper limit of a glowing body's [CanvasLight.nearGain] (a broken value must not blow the picture out). */
    private const val MAX_NEAR_GAIN = 4f

    /** Layers drawn with less alpha than this are skipped by the compositor. */
    private const val MIN_LAYER_ALPHA = 0.005f

    /** A PARTICLES item always has a config once loaded (the serializer fills the default); same default here. */
    private val DEFAULT_CONFIG = ParticleEmitterConfig()

    /** Light cast by one active emitter at one instant, canvas px. */
    class CanvasLight(
        /** Position of the emitter among the frame's active overlays (draw order): it lights the layers below it. */
        val drawIndex: Int,
        val emitterId: String,
        val x: Double,
        val y: Double,
        val radiusPx: Double,
        val colorArgb: Long,
        /** Includes the flicker / strikes / pulse, the layer opacity, its animation alpha and its video fades. */
        val intensity: Float,
        /** Radius of the glowing body (see [com.edipro.videoeditor.ai.ParticleLightSample.coreRadiusPx]); 0 = unknown. */
        val coreRadiusPx: Double = 0.0,
        /** Where the glowing body starts (the emitter); the body runs from here to [x] / [y]. */
        val anchorX: Double = x,
        val anchorY: Double = y,
        /**
         * Strength of the glowing body next to the scene, relative to [intensity]
         * ([com.edipro.videoeditor.ai.ParticleLightSample.nearGain]).
         */
        val nearGain: Float = 1f
    )

    fun configOf(item: OverlayItem): ParticleEmitterConfig = item.particles ?: DEFAULT_CONFIG

    /** The emitter's sim clock at item-local time 0 (continuous across a split). */
    fun simOriginMs(item: OverlayItem, config: ParticleEmitterConfig): Long = item.trimStartMs + config.timeOffsetMs

    /**
     * Layer alpha of an emitter at [localMs] apart from its pose opacity (which the particle simulation and the light
     * take from the emitter pose): the in/out animation alpha times the video fades, as for photo and text layers.
     */
    fun layerAlpha(state: ProjectState, item: OverlayItem, localMs: Long): Float {
        val dur = state.effectiveDurationMs(item)
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, dur)
        val fade = ClipFadeMath.videoFadeAlpha(localMs, dur, item.videoFadeInMs, item.videoFadeOutMs)
        return (anim.alphaMul * fade).coerceIn(0f, 1f)
    }

    /**
     * Draws the particles of emitter [item] at item-local [localMs] onto [canvas] (non-premultiplied ARGB).
     * [layerAlpha] is the animation alpha times the video fades (see [layerAlpha]); the pose opacity is applied by the
     * simulation. Effects and masks do not apply to particles; a blend mode other than normal blends the particle
     * layer like any other layer.
     */
    fun drawEmitter(canvas: BufferedImage, state: ProjectState, item: OverlayItem, localMs: Long, layerAlpha: Float) {
        if (!(layerAlpha > MIN_LAYER_ALPHA)) return
        val w = canvas.width
        val h = canvas.height
        if (w <= 0 || h <= 0) return
        val cfg = configOf(item)
        val frame = ParticleSystem.simulate(cfg, localMs, simOriginMs(item, cfg), w, h) { t ->
            ParticleTrackResolver.emitterPoseAt(state, item, cfg, t, w, h, pixelSnap = true)
        }
        if (frame.isEmpty()) return
        val left = frame.left.coerceIn(0, w)
        val top = frame.top.coerceIn(0, h)
        val right = frame.right.coerceIn(left, w)
        val bottom = frame.bottom.coerceIn(top, h)
        val bw = right - left
        val bh = bottom - top
        if (bw <= 0 || bh <= 0) return

        if (item.blendMode == BlendModeType.NORMAL) {
            val direct = directArgbPixels(canvas)
            if (direct != null) {
                ParticleRenderer.compositeInto(frame, direct, w, h, layerAlpha)
            } else {
                // Only the frame bounds are read and written back (the renderer never touches anything else).
                val px = IntArray(w * h)
                canvas.getRGB(left, top, bw, bh, px, top * w + left, w)
                ParticleRenderer.compositeInto(frame, px, w, h, layerAlpha)
                canvas.setRGB(left, top, bw, bh, px, top * w + left, w)
            }
            return
        }

        // Blend modes: the particles on a transparent layer, then blended into the canvas (bounds only).
        val layer = IntArray(w * h)
        ParticleRenderer.compositeInto(frame, layer, w, h, 1f)
        val direct = directArgbPixels(canvas)
        if (direct != null) {
            // In place, straight into the canvas pixels (the layer and the canvas share their layout).
            val mode = item.blendMode
            for (y in top until bottom) {
                val row = y * w
                for (i in row + left until row + right) {
                    val s = layer[i]
                    if ((s ushr 24) != 0) direct[i] = VisualFxProcessor.blendArgbPixel(direct[i], s, mode, layerAlpha)
                }
            }
            return
        }
        val src = IntArray(bw * bh)
        for (row in 0 until bh) System.arraycopy(layer, (top + row) * w + left, src, row * bw, bw)
        val dst = IntArray(bw * bh)
        canvas.getRGB(left, top, bw, bh, dst, 0, bw)
        VisualFxProcessor.blendRegionInPlace(dst, src, bw * bh, item.blendMode, layerAlpha)
        canvas.setRGB(left, top, bw, bh, dst, 0, bw)
    }

    /**
     * Lights of the emitters among [overlays] (the frame's active overlays in draw order) at project time [timeMs],
     * in canvas px. Emitters without light, invisible or faded out give nothing; an empty list means no relight work.
     */
    fun lightsAt(state: ProjectState, overlays: List<OverlayItem>, timeMs: Long, canvasW: Int, canvasH: Int): List<CanvasLight> {
        if (canvasW <= 0 || canvasH <= 0) return emptyList()
        var out: ArrayList<CanvasLight>? = null
        for ((index, item) in overlays.withIndex()) {
            if (item.type != OverlayType.PARTICLES) continue
            val cfg = configOf(item)
            if (!cfg.light.enabled) continue
            val localMs = (timeMs - item.startMs).coerceAtLeast(0L)
            val alpha = layerAlpha(state, item, localMs)
            if (!(alpha > MIN_LAYER_ALPHA)) continue
            val pose = ParticleTrackResolver.emitterPoseAt(state, item, cfg, localMs, canvasW, canvasH, pixelSnap = true)
            val sample = ParticleSystem.lightAt(cfg, localMs, simOriginMs(item, cfg), pose, canvasW, canvasH) ?: continue
            val nearGain = if (sample.nearGain.isFinite()) sample.nearGain.coerceIn(0f, MAX_NEAR_GAIN) else 1f
            val intensity = sample.intensity * alpha
            if (!(intensity * nearGain > MIN_INTENSITY) || !sample.x.isFinite() || !sample.y.isFinite() || !sample.radiusPx.isFinite()) continue
            val list = out ?: ArrayList<CanvasLight>(2).also { out = it }
            val anchorOk = sample.anchorX.isFinite() && sample.anchorY.isFinite()
            list.add(
                CanvasLight(
                    drawIndex = index,
                    emitterId = item.id,
                    x = sample.x.toDouble(),
                    y = sample.y.toDouble(),
                    radiusPx = sample.radiusPx.toDouble(),
                    colorArgb = sample.colorArgb,
                    intensity = intensity,
                    coreRadiusPx = if (sample.coreRadiusPx.isFinite()) sample.coreRadiusPx.toDouble() else 0.0,
                    anchorX = if (anchorOk) sample.anchorX.toDouble() else sample.x.toDouble(),
                    anchorY = if (anchorOk) sample.anchorY.toDouble() else sample.y.toDouble(),
                    nearGain = nearGain
                )
            )
        }
        return out ?: emptyList()
    }

    /** What shapes a particle light on a layer's picture. */
    enum class LightSurface {
        /** A depth map analysed for the layer: the subject takes the full light, the far background a share of it. */
        ANALYSED_DEPTH,
        /** No analysed depth: a flat surface (or the synthetic relief of a Luz 3D without analysis). */
        FLAT
    }

    /**
     * [lights] as near-field point lights ([RelightNearField]) of one layer whose oriented image ([orientedW] x
     * [orientedH], the picture the relight renderer sees) is placed on the canvas by [placement] (the exact placement
     * of this frame, transition move included). Positions (the light and the start of its glowing body) go through the
     * unclamped inverse, so a light just outside the picture still lights its edge; the reach and the body radius are
     * converted from canvas px to oriented-image heights. Lights whose reach does not touch the picture are dropped.
     * With [LightSurface.ANALYSED_DEPTH] each light is split between the subject (closer than the depth split, or than
     * the surface the effect is on) and the whole scene, see [DEPTH_BACKGROUND_SHARE]; its body sits higher above the
     * surface and is stronger right next to it ([DEPTH_NEAR_HEIGHT], [DEPTH_BODY_STRENGTH]) and what lies behind the
     * subject is farther from it ([DEPTH_BEHIND_SCALE]).
     */
    fun layerLights(
        lights: List<CanvasLight>,
        placement: ClipPlacement,
        orientedW: Int,
        orientedH: Int,
        surface: LightSurface = LightSurface.FLAT
    ): List<VirtualLight3D> {
        if (lights.isEmpty() || orientedW <= 0 || orientedH <= 0) return emptyList()
        val pxPerHeight = placement.canvasPxPerOrientedHeight()
        if (!(pxPerHeight > 1e-6) || !pxPerHeight.isFinite()) return emptyList()
        val depth = surface == LightSurface.ANALYSED_DEPTH
        val z = if (depth) DEPTH_LIGHT_Z else FLAT_LIGHT_Z
        val intensityGain = if (depth) DEPTH_INTENSITY_GAIN else FLAT_INTENSITY_GAIN
        val height = if (depth) DEPTH_NEAR_HEIGHT.toDouble() else NEAR_HEIGHT.toDouble()
        val radiusGain = if (depth) DEPTH_RADIUS_GAIN else FLAT_RADIUS_GAIN
        val aspect = orientedW.toDouble() / orientedH.toDouble()
        var out: ArrayList<VirtualLight3D>? = null
        for (l in lights) {
            val uv = placement.canvasPxToOrientedUvUnbounded(l.x, l.y) ?: continue
            val (lx, ly) = ClipPlacementMath.lightXYFromOrientedUv(uv.first, uv.second, orientedW, orientedH)
            if (!lx.isFinite() || !ly.isFinite()) continue
            val anchor = placement.canvasPxToOrientedUvUnbounded(l.anchorX, l.anchorY)
                ?.let { ClipPlacementMath.lightXYFromOrientedUv(it.first, it.second, orientedW, orientedH) }
                ?.takeIf { it.first.isFinite() && it.second.isFinite() }
            val ax = anchor?.first ?: lx
            val ay = anchor?.second ?: ly
            val radius = (l.radiusPx / pxPerHeight * radiusGain).coerceIn(MIN_RADIUS, MAX_RADIUS)
            // Same reach test as the renderer's light bounds: distances are in image heights, x scaled by the aspect,
            // around the glowing body (a segment from its start to the light).
            val du = radius / aspect
            if (max(lx, ax) + du < 0.0 || min(lx, ax) - du > 1.0 || max(ly, ay) + radius < 0.0 || min(ly, ay) - radius > 1.0) continue
            val nearGain = if (l.nearGain.isFinite()) l.nearGain.coerceIn(0f, MAX_NEAR_GAIN) else 1f
            // With an analysed depth the body's own strength comes after the intensity limit (a large energy ball or
            // a spray of white-hot sparks is not compressed with the flicker and the strikes); on a flat surface it is
            // part of the intensity.
            val intensity = softKnee((if (depth) l.intensity else l.intensity * nearGain) * intensityGain).coerceIn(0f, MAX_INTENSITY)
            if (!(intensity > MIN_INTENSITY)) continue
            val corePx = if (l.coreRadiusPx > 0.0 && l.coreRadiusPx.isFinite()) l.coreRadiusPx else l.radiusPx * FALLBACK_CORE_SHARE
            val core = (corePx / pxPerHeight).coerceIn(MIN_CORE, MAX_CORE)
            val body = RelightNearField(
                coreRadius = core.toFloat(),
                height = (core * height).toFloat(),
                anchorX = ax.toFloat(),
                anchorY = ay.toFloat()
            )
            val nearField = if (depth) body.copy(strength = DEPTH_BODY_STRENGTH * nearGain, behindScale = DEPTH_BEHIND_SCALE) else body
            val list = out ?: ArrayList<VirtualLight3D>(lights.size * 2).also { out = it }
            fun add(zone: RelightTargetZone, share: Float, suffix: String) {
                val i = intensity * share
                if (!(i > MIN_INTENSITY)) return
                list.add(
                    VirtualLight3D(
                        id = "particle-light-${l.emitterId}$suffix",
                        name = "Luz da partícula",
                        type = RelightLightType.POINT_3D,
                        targetZone = zone,
                        colorArgb = l.colorArgb,
                        x = lx.toFloat(),
                        y = ly.toFloat(),
                        z = z,
                        intensity = i,
                        radius = radius.toFloat(),
                        softness = LIGHT_SOFTNESS,
                        nearField = nearField
                    )
                )
            }
            if (depth) {
                add(RelightTargetZone.FOREGROUND, 1f - DEPTH_BACKGROUND_SHARE, "")
                add(RelightTargetZone.FULL_SCENE, DEPTH_BACKGROUND_SHARE, "-scene")
            } else {
                add(RelightTargetZone.FULL_SCENE, 1f, "")
            }
        }
        return out ?: emptyList()
    }

    /** Identity up to [INTENSITY_KNEE], then a smooth shoulder that never adds more than [INTENSITY_ROOM]. */
    internal fun softKnee(intensity: Float): Float {
        if (!intensity.isFinite() || intensity <= 0f) return 0f
        if (intensity <= INTENSITY_KNEE) return intensity
        val excess = intensity - INTENSITY_KNEE
        return INTENSITY_KNEE + excess / (1f + excess / INTENSITY_ROOM)
    }

    /** How one video/photo layer is relit this frame (see [layerRelight]). */
    class LayerRelight(
        /** What to render; null = no relight this frame. */
        val config: RelightData?,
        /** Only adds light (the layer has no Luz 3D of its own): never darker, no ambient change, no portrait blur. */
        val lightsOnly: Boolean,
        /** The layer's relight data whose analysed depth shapes the light (null = no depth map). */
        val depthSource: RelightData?,
        /** Neither a depth map nor a Luz 3D of its own: the light falls on the picture as on a flat surface. */
        val flatDepth: Boolean,
        /** Rows the lights-only light may be computed at for a large picture (see [lightWorkingHeight]); 0 = full. */
        val workingHeight: Int = 0
    )

    /**
     * Relight of a layer whose own Luz 3D is [layerRelight] (null or disabled = none) under the particle [lights]
     * (canvas px) of the emitters drawn above it, for the picture placed by [placement] (null = not known: no
     * particle light) whose oriented size is [orientedW] x [orientedH]:
     * - no particle light reaches the picture: the layer's own relight, unchanged;
     * - with its own Luz 3D: the particle lights join its lights (same ambient, depth and look);
     * - without: the particle lights alone, adding light only. A depth map analysed for the layer (even with the
     *   Luz 3D turned off) makes them light the person in 3D; without one they fall on a flat surface, which gives
     *   the same predictable glow on a face, a hand or a landscape (a synthetic relief would invent a portrait).
     *
     * [depthReadable] tells whether the layer's analysed depth can be read for this frame (asked only when particle
     * lights are active): a depth map that is missing or broken (moved, deleted, a partial analysis) counts as none.
     */
    fun layerRelight(
        layerRelight: RelightData?,
        lights: List<CanvasLight>,
        placement: ClipPlacement?,
        orientedW: Int,
        orientedH: Int,
        depthReadable: (RelightData) -> Boolean = { true }
    ): LayerRelight {
        val own = layerRelight?.takeIf { it.enabled }
        val unchanged = LayerRelight(own, lightsOnly = false, depthSource = own, flatDepth = false)
        if (lights.isEmpty() || placement == null) return unchanged
        val depth = layerRelight?.takeIf { it.hasAiDepthMap && depthReadable(it) }
        val surface = if (depth != null) LightSurface.ANALYSED_DEPTH else LightSurface.FLAT
        val particleLights = layerLights(lights, placement, orientedW, orientedH, surface)
        if (particleLights.isEmpty()) return unchanged
        if (own != null) {
            return LayerRelight(own.copy(lights = own.lights + particleLights), lightsOnly = false, depthSource = own, flatDepth = false)
        }
        val config = RelightData(
            enabled = true,
            reliefStrength = depth?.reliefStrength ?: RelightData().reliefStrength,
            depthSplit = depth?.depthSplit ?: RelightData().depthSplit,
            portraitBlur = 0f,
            lights = particleLights
        )
        val workingHeight = lightWorkingHeight(placement.canvasPxPerOrientedHeight(), analysedDepth = depth != null)
        return LayerRelight(config, lightsOnly = true, depthSource = depth, flatDepth = depth == null, workingHeight = workingHeight)
    }

    /** True when the analysed depth of [request] can be read (decoded once, then cached like the depth fields). */
    fun depthReadable(request: RelightDepthRequest?): Boolean =
        request != null && DesktopRelightDepth.loadGrid(request.pathA) != null

    /**
     * Eases, in place, the light that the lights-only render [lit] added to [src] (both [width] x [height], straight
     * ARGB) on bright pixels, see [FLAT_HIGHLIGHT_GUARD]. [flatSurface]: the light fell on a flat surface (no depth
     * map). Never darker than [src], never brighter than [lit].
     */
    fun guardHighlights(src: IntArray, lit: IntArray, width: Int, height: Int, flatSurface: Boolean) {
        val guard = highlightGuard(flatSurface)
        forRowBands(height) { r0, r1 ->
            for (i in r0 * width until r1 * width) {
                val l = lit[i]
                val s = src[i]
                if (l == s) continue
                val k = guard[luma(s)]
                if (k >= 256) continue
                val sr = (s ushr 16) and 0xFF
                val sg = (s ushr 8) and 0xFF
                val sb = s and 0xFF
                val r = sr + (((((l ushr 16) and 0xFF) - sr) * k + 128) shr 8)
                val g = sg + (((((l ushr 8) and 0xFF) - sg) * k + 128) shr 8)
                val b = sb + ((((l and 0xFF) - sb) * k + 128) shr 8)
                lit[i] = (l and ALPHA_MASK) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun highlightGuard(flatSurface: Boolean): IntArray = if (flatSurface) FLAT_HIGHLIGHT_GUARD else DEPTH_HIGHLIGHT_GUARD

    /** Guard curve: 256 up to luma [start], then easing (smoothstep) down to [floor] at [end] (fractions of 255). */
    private fun highlightGuardTable(start: Double, end: Double, floor: Double): IntArray = IntArray(256) { y ->
        val t = ((y / 255.0 - start) / (end - start)).coerceIn(0.0, 1.0)
        ((1.0 - (1.0 - floor) * t * t * (3.0 - 2.0 * t)) * 256.0).roundToInt()
    }

    /** Rec. 709 luma of a straight ARGB colour, 0..255. */
    private fun luma(c: Int): Int =
        (54 * ((c ushr 16) and 0xFF) + 183 * ((c ushr 8) and 0xFF) + 19 * (c and 0xFF) + 128) ushr 8

    /**
     * Rows a lights-only particle light is computed at for a picture shown [shownHeightPx] canvas px tall
     * (`ClipPlacement.canvasPxPerOrientedHeight()`): the shown size plus a margin, in steps. 0 = unknown.
     */
    fun lightWorkingHeight(shownHeightPx: Double, analysedDepth: Boolean = true): Int {
        if (!shownHeightPx.isFinite() || shownHeightPx <= 0.0) return 0
        val needed = shownHeightPx * (if (analysedDepth) WORKING_MARGIN_DEPTH else WORKING_MARGIN_FLAT)
        return (ceil(needed / WORKING_STEP) * WORKING_STEP).toInt().coerceAtLeast(MIN_WORKING_HEIGHT)
    }

    /** True when a picture [height] rows tall is worth lighting at [workingHeight] rows (see [relightLightsOnlyReduced]). */
    fun useReducedLight(height: Int, workingHeight: Int): Boolean =
        workingHeight > 0 && workingHeight < height * REDUCED_MAX_FRACTION

    /**
     * Lights-only relight of [srcPixels] ([width] x [height], straight ARGB) computed on an area-averaged copy
     * [workingHeight] rows tall and added back at full resolution, each pixel taking the share of the light its own
     * colour gets (see [ALBEDO_OFFSET]). Lights-only never darkens and a particle light varies smoothly, so the result
     * matches a full-resolution render once the picture is drawn at (or below) the working size, at a fraction of the
     * cost for a large photo; the picture itself keeps every detail, and where no light falls it is left exactly as it
     * was (no sharpness change when the light flickers off). Bright pixels are guarded like the full render (see
     * [guardHighlights]), each by its own full-resolution brightness.
     */
    fun relightLightsOnlyReduced(
        srcPixels: IntArray,
        width: Int,
        height: Int,
        workingHeight: Int,
        request: RelightDepthRequest?,
        flatDepthWithoutMap: Boolean,
        config: RelightData,
        localOutputTimeMs: Long
    ): IntArray {
        val sh = workingHeight.coerceIn(1, height)
        val sw = (width.toDouble() * sh / height).roundToInt().coerceIn(1, width)
        val small = areaDownscale(srcPixels, width, height, sw, sh)
        val field = if (request == null && flatDepthWithoutMap) {
            Relight3DRenderer.flatDepthField(sw, sh)
        } else {
            DesktopRelightDepth.preparedField(request, small, sw, sh, config.reliefStrength)
        }
        val lit = DesktopRelightDepth.relightParallel(small, sw, sh, field, config, localOutputTimeMs, lightsOnly = true)
        val work = WorkingLight(sw, sh)
        forRowBands(sh) { r0, r1 -> for (y in r0 until r1) {
            var first = -1
            var last = -1
            for (x in 0 until sw) {
                val i = y * sw + x
                val a = small[i]
                val b = lit[i]
                val ar = (a ushr 16) and 0xFF
                val ag = (a ushr 8) and 0xFF
                val ab = a and 0xFF
                val dr = max(0, ((b ushr 16) and 0xFF) - ar)
                val dg = max(0, ((b ushr 8) and 0xFF) - ag)
                val db = max(0, (b and 0xFF) - ab)
                if ((dr or dg or db) == 0) continue
                if (first < 0) first = x
                last = x
                work.gR[i] = dr / (ar + ALBEDO_OFFSET)
                work.gG[i] = dg / (ag + ALBEDO_OFFSET)
                work.gB[i] = db / (ab + ALBEDO_OFFSET)
            }
            work.firstLit[y] = first
            work.lastLit[y] = last
        } }
        if (work.firstLit.all { it < 0 }) return srcPixels.copyOf(width * height)
        val out = IntArray(width * height)
        addUpsampled(srcPixels, out, width, height, work, highlightGuard(flatSurface = request == null))
        return out
    }

    /** Light gain per working pixel and channel (see [ALBEDO_OFFSET]) and the lit column range of each working row. */
    private class WorkingLight(val w: Int, val h: Int) {
        val gR = FloatArray(w * h)
        val gG = FloatArray(w * h)
        val gB = FloatArray(w * h)
        /** First / last working column with light in each row, -1 = none. */
        val firstLit = IntArray(h)
        val lastLit = IntArray(h)
    }

    /**
     * Box-filtered (area average) copy of [src], alpha-weighted so transparent pixels do not tint their neighbours.
     * Boxes of 4 px or more per side average every other row and column: the working copy only sets the light's
     * gain and guides the depth, the colour detail comes from the full picture.
     */
    private fun areaDownscale(src: IntArray, w: Int, h: Int, sw: Int, sh: Int): IntArray {
        val out = IntArray(sw * sh)
        val xs = IntArray(sw + 1) { ((it.toLong() * w) / sw).toInt() }
        val rowStep = if (h >= sh * 4) 2 else 1
        val colStep = if (w >= sw * 4) 2 else 1
        forRowBands(sh) { y0, y1 ->
            for (y in y0 until y1) {
                val ya = ((y.toLong() * h) / sh).toInt()
                val yb = max(ya + 1, (((y + 1).toLong() * h) / sh).toInt()).coerceAtMost(h)
                for (x in 0 until sw) {
                    val xa = xs[x]
                    val xb = max(xa + 1, xs[x + 1]).coerceAtMost(w)
                    var sa = 0L
                    var sr = 0L
                    var sg = 0L
                    var sb = 0L
                    var n = 0L
                    var yy = ya
                    while (yy < yb) {
                        // One row of the box in Int (a row is far shorter than 33 000 px), the rows in Long.
                        var ra = 0
                        var rr = 0
                        var rg = 0
                        var rb = 0
                        var i = yy * w + xa
                        val end = yy * w + xb
                        while (i < end) {
                            val c = src[i]
                            val a = c ushr 24
                            ra += a
                            rr += ((c ushr 16) and 0xFF) * a
                            rg += ((c ushr 8) and 0xFF) * a
                            rb += (c and 0xFF) * a
                            n++
                            i += colStep
                        }
                        sa += ra
                        sr += rr
                        sg += rg
                        sb += rb
                        yy += rowStep
                    }
                    out[y * sw + x] = if (sa <= 0L) 0 else {
                        val a = ((sa + n / 2) / n).toInt().coerceIn(0, 255)
                        val r = ((sr + sa / 2) / sa).toInt().coerceIn(0, 255)
                        val g = ((sg + sa / 2) / sa).toInt().coerceIn(0, 255)
                        val b = ((sb + sa / 2) / sa).toInt().coerceIn(0, 255)
                        (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
        }
        return out
    }

    /**
     * Writes [src] ([w] x [h]) plus the light of [work] into [dst]: the working gains, bilinearly upsampled
     * (centre-aligned, one working row pair at a time), applied to each pixel's own colour and eased on bright pixels
     * by [guard] (see [FLAT_HIGHLIGHT_GUARD]). Rows are copied and lit band by band on every core.
     */
    private fun addUpsampled(src: IntArray, dst: IntArray, w: Int, h: Int, work: WorkingLight, guard: IntArray) {
        val sw = work.w
        val sh = work.h
        val cx0 = IntArray(w)
        val cx1 = IntArray(w)
        val cwx = FloatArray(w)
        for (x in 0 until w) {
            val f = (x + 0.5) * sw / w - 0.5
            val fl = floor(f)
            val i0 = fl.toInt()
            cx0[x] = i0.coerceIn(0, sw - 1)
            cx1[x] = (i0 + 1).coerceIn(0, sw - 1)
            cwx[x] = if (f <= 0.0) 0f else (f - fl).toFloat()
        }
        val taps = ColumnTaps(cx0, cx1, cwx)
        forRowBands(h) { r0, r1 ->
            System.arraycopy(src, r0 * w, dst, r0 * w, (r1 - r0) * w)
            var top = GainRow(w)
            var bottom = GainRow(w)
            for (y in r0 until r1) {
                val f = (y + 0.5) * sh / h - 0.5
                val fl = floor(f)
                val i0 = fl.toInt()
                val y0 = i0.coerceIn(0, sh - 1)
                val y1 = (i0 + 1).coerceIn(0, sh - 1)
                val lo = minLit(work.firstLit[y0], work.firstLit[y1])
                if (lo < 0) continue
                val hi = max(work.lastLit[y0], work.lastLit[y1])
                if (top.row != y0) {
                    if (bottom.row == y0) {
                        val t = top
                        top = bottom
                        bottom = t
                    } else {
                        top.fill(work, y0, taps)
                    }
                }
                if (bottom.row != y1) bottom.fill(work, y1, taps)
                // Full-resolution columns whose two taps can reach working columns lo..hi.
                val xStart = floor((lo - 0.5) * w / sw - 0.5).toInt().coerceIn(0, w)
                val xEnd = ceil((hi + 1.5) * w / sw - 0.5).toInt().coerceIn(xStart, w)
                val wy = if (f <= 0.0) 0f else (f - fl).toFloat()
                val tR = top.r
                val tG = top.g
                val tB = top.b
                val bR = bottom.r
                val bG = bottom.g
                val bB = bottom.b
                val base = y * w
                for (x in xStart until xEnd) {
                    val gr = tR[x] + (bR[x] - tR[x]) * wy
                    val gg = tG[x] + (bG[x] - tG[x]) * wy
                    val gb = tB[x] + (bB[x] - tB[x]) * wy
                    if (gr <= 0f && gg <= 0f && gb <= 0f) continue
                    val p = src[base + x]
                    val k = guard[luma(p)] * (1f / 256f)
                    val sr = (p ushr 16) and 0xFF
                    val sg = (p ushr 8) and 0xFF
                    val sb = p and 0xFF
                    val r = min(255, sr + ((sr + ALBEDO_OFFSET) * gr * k + 0.5f).toInt())
                    val g = min(255, sg + ((sg + ALBEDO_OFFSET) * gg * k + 0.5f).toInt())
                    val b = min(255, sb + ((sb + ALBEDO_OFFSET) * gb * k + 0.5f).toInt())
                    dst[base + x] = (p and ALPHA_MASK) or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }

    /** Working columns and weight of each full-resolution column (centre-aligned bilinear). */
    private class ColumnTaps(val x0: IntArray, val x1: IntArray, val wx: FloatArray)

    /** One working row of gains interpolated to full-resolution columns. */
    private class GainRow(w: Int) {
        val r = FloatArray(w)
        val g = FloatArray(w)
        val b = FloatArray(w)

        /** Working row held, -1 = none. */
        var row = -1
            private set

        fun fill(work: WorkingLight, workingRow: Int, taps: ColumnTaps) {
            row = workingRow
            if (work.firstLit[workingRow] < 0) {
                r.fill(0f)
                g.fill(0f)
                b.fill(0f)
                return
            }
            val off = workingRow * work.w
            val gR = work.gR
            val gG = work.gG
            val gB = work.gB
            for (x in r.indices) {
                val a = off + taps.x0[x]
                val c = off + taps.x1[x]
                val t = taps.wx[x]
                r[x] = gR[a] + (gR[c] - gR[a]) * t
                g[x] = gG[a] + (gG[c] - gG[a]) * t
                b[x] = gB[a] + (gB[c] - gB[a]) * t
            }
        }
    }

    /** Smaller of two first-lit columns where -1 means none. */
    private fun minLit(a: Int, b: Int): Int = when {
        a < 0 -> b
        b < 0 -> a
        else -> min(a, b)
    }

    /** Runs [body] over row bands of [rows] rows on every core (inline for small jobs). */
    private fun forRowBands(rows: Int, body: (Int, Int) -> Unit) {
        val cores = Runtime.getRuntime().availableProcessors()
        val bands = if (cores <= 1 || rows < 64) 1 else min(cores * 2, rows / 16)
        if (bands <= 1) {
            body(0, rows)
            return
        }
        IntStream.range(0, bands).parallel().forEach { b ->
            val r0 = (rows.toLong() * b / bands).toInt()
            val r1 = (rows.toLong() * (b + 1) / bands).toInt()
            if (r1 > r0) body(r0, r1)
        }
    }

    /**
     * The pixel array of a plain `TYPE_INT_ARGB` image (row stride = width, no offsets), or null when the image is
     * laid out any other way. Every compositor canvas is a plain `TYPE_INT_ARGB` image.
     */
    internal fun directArgbPixels(img: BufferedImage): IntArray? {
        if (img.type != BufferedImage.TYPE_INT_ARGB) return null
        val raster = img.raster
        if (raster.sampleModelTranslateX != 0 || raster.sampleModelTranslateY != 0) return null
        val sm = raster.sampleModel as? SinglePixelPackedSampleModel ?: return null
        if (sm.scanlineStride != img.width) return null
        val db = raster.dataBuffer as? DataBufferInt ?: return null
        if (db.numBanks != 1 || db.offset != 0) return null
        val data = db.data
        return if (data.size >= img.width * img.height) data else null
    }

    /** A `TYPE_INT_ARGB` image backed by [pixels] (straight ARGB, row stride = [w]) without copying them. */
    internal fun wrapArgb(pixels: IntArray, w: Int, h: Int): BufferedImage {
        val cm = ColorModel.getRGBdefault() as DirectColorModel
        val raster = Raster.createPackedRaster(DataBufferInt(pixels, w * h), w, h, w, cm.masks, null)
        return BufferedImage(cm, raster, false, null)
    }
}
