package com.edipro.videoeditor.model

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Particle emitters are overlay items of type [OverlayType.PARTICLES] (see [OverlayItem.particles]).
 * The look is produced by the shared software renderer (ai/ParticleRenderer.kt), so desktop and
 * phone draw the same particles. Directions are in screen degrees: 0 = right, 90 = down, -90 = up.
 */
enum class ParticleType(
    val label: String,
    val description: String,
    val defaultColorArgb: Long,
    val defaultSecondaryArgb: Long,
    val defaultDirectionDeg: Float,
    val defaultSpreadDeg: Float,
    /** Radius of the emission area as a fraction of the canvas short side. */
    val defaultEmitterRadius: Float,
    /** True when the particles glow (they add light to the picture instead of covering it). */
    val glows: Boolean,
    /** Whether a new emitter of this type casts light on the video by default. */
    val defaultLightOn: Boolean,
    val defaultLightIntensity: Float,
    val defaultLightRadius: Float
) {
    SMOKE(
        "Fumaça", "Fumaça macia que sobe e se espalha",
        0xFFC9CED6L, 0xFF8A919CL, -90f, 40f, 0.03f,
        glows = false, defaultLightOn = false, defaultLightIntensity = 0.6f, defaultLightRadius = 0.5f
    ),
    FIRE(
        "Fogo", "Chamas vivas com brilho quente",
        0xFFFF8A1FL, 0xFFFFE08AL, -90f, 22f, 0.035f,
        glows = true, defaultLightOn = true, defaultLightIntensity = 1.35f, defaultLightRadius = 0.62f
    ),
    LIGHTNING(
        "Raio", "Raios elétricos que estalam em volta",
        0xFF7FB8FFL, 0xFFE8F3FFL, 0f, 360f, 0.0f,
        glows = true, defaultLightOn = true, defaultLightIntensity = 1.6f, defaultLightRadius = 0.7f
    ),
    ENERGY(
        "Energia", "Esfera de energia pulsando com órbitas",
        0xFF2EE6FFL, 0xFFD9FDFFL, 0f, 360f, 0.05f,
        glows = true, defaultLightOn = true, defaultLightIntensity = 1.4f, defaultLightRadius = 0.6f
    ),
    SPARKS(
        "Faíscas", "Faíscas rápidas que caem com a gravidade",
        0xFFFFB238L, 0xFFFFF3C4L, -90f, 120f, 0.01f,
        glows = true, defaultLightOn = true, defaultLightIntensity = 1.0f, defaultLightRadius = 0.45f
    ),
    MAGIC_DUST(
        "Poeira mágica", "Brilhos que piscam e flutuam",
        0xFFFFD36BL, 0xFFFF8AD8L, -90f, 360f, 0.05f,
        glows = true, defaultLightOn = true, defaultLightIntensity = 0.7f, defaultLightRadius = 0.5f
    ),
    EMBERS(
        "Brasas", "Brasas acesas subindo devagar",
        0xFFFF6A2BL, 0xFFFFC46BL, -90f, 50f, 0.06f,
        glows = true, defaultLightOn = true, defaultLightIntensity = 0.6f, defaultLightRadius = 0.45f
    ),
    SNOW(
        "Neve", "Flocos caindo com leve balanço",
        0xFFFFFFFFL, 0xFFDDEBFFL, 90f, 30f, 0.5f,
        glows = false, defaultLightOn = false, defaultLightIntensity = 0.5f, defaultLightRadius = 0.5f
    ),
    CONFETTI(
        "Confete", "Explosão de confete colorido",
        0xFFFF4D8DL, 0xFF3DD6FFL, -90f, 70f, 0.02f,
        glows = false, defaultLightOn = false, defaultLightIntensity = 0.5f, defaultLightRadius = 0.5f
    ),
    BUBBLES(
        "Bolhas", "Bolhas de sabão que sobem e estouram",
        0xFFBFEFFFL, 0xFFFFFFFFL, -90f, 40f, 0.05f,
        glows = false, defaultLightOn = false, defaultLightIntensity = 0.5f, defaultLightRadius = 0.5f
    );

    /**
     * True when the emission area is the frame itself rather than a spot (SNOW: its emitterRadius is a share of the
     * canvas on each axis, 0.5 = the whole frame). Such an effect keeps its size when it is locked to a hand
     * ([ParticleEmitterConfig.sizesByHand]): shrinking it with a small hand would pack the same flakes into a box around
     * the hand instead of a snowfall over the picture.
     */
    val fillsFrame: Boolean get() = this == SNOW
}

/**
 * Emitter placement at one instant, in canvas pixels (the renderers pass a `(localMs) -> ParticleEmitterPose`
 * callback to the particle simulation; see ai/ParticleTrackResolver.emitterPoseAt).
 */
data class ParticleEmitterPose(
    /** Emitter centre, canvas px. */
    val x: Float,
    val y: Float,
    /**
     * Size/spread multiplier: layer scale × tracked-object scale (for an emitter sized by a hand,
     * [ParticleEmitterConfig.sizesByHand], the hand's base size [ParticleTrackData.handBaseScale] × its growth since the
     * click).
     */
    val scale: Float = 1f,
    /** Added to [ParticleEmitterConfig.directionDeg] (layer rotation + tracked rotation delta). */
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    /**
     * How strongly the emitter emits at this instant, 0..1 (the tracked target's presence, see
     * [ParticleTrackData.presenceAt]). New particles are born with this probability, the light is scaled by it and the
     * effects attached to the emitter itself (energy orb, lightning) fade with it; particles already emitted live on.
     * 1 for an emitter that is not tracked.
     */
    val emission: Float = 1f
)

/** Which point of a tracked hand the emitter sticks to; [POINT] is a generic object or an offset on the hand. */
enum class ParticleAnchor(val label: String, val landmarkIndex: Int) {
    PALM_CENTER("Palma", -1),
    WRIST("Pulso", 0),
    THUMB_TIP("Ponta do polegar", 4),
    INDEX_TIP("Ponta do indicador", 8),
    MIDDLE_TIP("Ponta do médio", 12),
    RING_TIP("Ponta do anelar", 16),
    PINKY_TIP("Ponta do mindinho", 20),
    POINT("Ponto clicado", -1)
}

enum class ParticleTrackMode(val label: String) {
    HAND("Mão"),
    OBJECT("Objeto")
}

/**
 * One tracked sample. [sourceTimeMs] is the absolute time in the tracked media file (not the timeline),
 * so trimming, moving or re-timing the clip keeps the particles on the object. [x]/[y] are normalised
 * 0..1 in the tracked clip's raw source frame (before crop/flip/rotate), [size] is the object size as a
 * fraction of the source frame's short side, [angleDeg] its screen rotation, [confidence] 0..1.
 */
data class ParticleTrackPoint(
    val sourceTimeMs: Long,
    val x: Float,
    val y: Float,
    val size: Float,
    val angleDeg: Float = 0f,
    val confidence: Float = 1f
)

/**
 * The object an emitter follows. [targetClipId] is a main clip id or (when [targetIsOverlay]) an overlay
 * item id; [points] are sorted by [ParticleTrackPoint.sourceTimeMs].
 */
data class ParticleTrackData(
    val targetClipId: String,
    val targetIsOverlay: Boolean = false,
    /**
     * Media uri of the tracked clip. Split/duplicate give clips new ids, so at render time the target is
     * resolved by id first and then by this uri (points are in the media's own time, so any clip that
     * shows the same file can use them).
     */
    val targetUri: String? = null,
    /** Size of the analysed (auto-rotated, uncropped) source frame; 0 = unknown. Only the aspect matters. */
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val mode: ParticleTrackMode = ParticleTrackMode.OBJECT,
    val anchor: ParticleAnchor = ParticleAnchor.POINT,
    /**
     * Object size at the moment the user clicked (same units as [ParticleTrackPoint.size]: a fraction of the analysed
     * frame's short side). For a HAND track it also sets the emitter's base size, see [handBaseScale] and
     * [ParticleEmitterConfig.sizesByHand].
     */
    val referenceSize: Float = 0.1f,
    val points: List<ParticleTrackPoint> = emptyList(),
    /**
     * Particles grow and shrink with the object since the click (e.g. a hand coming closer to the camera). An emitter
     * sized by a hand ([ParticleEmitterConfig.sizesByHand]) takes its base size from the clicked hand either way
     * ([handBaseScale]).
     */
    val followScale: Boolean = true,
    /** The emission direction turns with the object. */
    val followRotation: Boolean = false,
    val enabled: Boolean = true,
    /**
     * Frame duration of the tracked video (ms, from its real frame times); 0 = unknown (a photo, or a track made before
     * it was recorded: [shownSampleTimeMs] then reads the track at the asked time itself).
     */
    val sourceFrameMs: Float = 0f
) {
    fun isUsable(): Boolean = enabled && points.isNotEmpty()

    /** Presence runs of [presenceAt]; null when every point sees the target (the common case: always 1). */
    private val presenceRuns: PresenceRuns? by lazy(LazyThreadSafetyMode.PUBLICATION) { PresenceRuns.of(points) }

    /**
     * How present the target is at [sourceTimeMs], 0..1: 1 while the tracker sees it, easing to 0 over
     * [PRESENCE_FADE_MS] from the first frame it is lost on (confidence below [PRESENCE_MIN_CONFIDENCE], which includes
     * the hold where it left the picture), and back to 1 over [PRESENCE_FADE_MS] from the first frame it is found
     * again. Continuous in time, and a pure function of the points (the same at any render time, in any order).
     * Before the first point it is that point's state, after the last one the last state.
     */
    fun presenceAt(sourceTimeMs: Long): Float = presenceRuns?.at(sourceTimeMs) ?: 1f

    /**
     * Time of the track at which to read the frame a decoder shows for media time [timeMs] when it shows the first
     * frame whose time is at or after [timeMs] (the desktop: every decode is `ffmpeg -ss`). The points sit on real frame
     * times floored to the ms, so when the next point is the next frame it is that point's time; when frames between
     * two points were not analysed, it is the (floored) time of the first frame at or after [timeMs] on the source frame
     * grid ([sourceFrameMs], phase from [framePhaseMs]). Times on a point, outside the tracked range, or with no known
     * frame interval are returned as they are.
     */
    fun shownSampleTimeMs(timeMs: Long): Long {
        val pts = points
        val frame = sourceFrameMs.toDouble()
        if (pts.size < 2 || !(frame >= 1.0) || !frame.isFinite()) return timeMs
        if (timeMs <= pts.first().sourceTimeMs || timeMs >= pts.last().sourceTimeMs) return timeMs
        var lo = 0
        var hi = pts.lastIndex
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (pts[mid].sourceTimeMs <= timeMs) lo = mid else hi = mid
        }
        val a = pts[lo].sourceTimeMs
        val b = pts[hi].sourceTimeMs
        if (a == timeMs) return timeMs
        if (b - a <= frame * 1.5) return b
        // Real time of frame a: on the grid when the points agree on one, else the middle of its floored ms.
        val t0 = pts.first().sourceTimeMs
        val phase = framePhaseMs
        val realA = if (phase.isNaN()) a + 0.5 else phase + ((a - t0) / frame).roundToLong() * frame
        val k = ceil((timeMs - realA) / frame).coerceAtLeast(1.0)
        return min(b, floor(realA + k * frame).toLong().coerceAtLeast(timeMs))
    }

    /**
     * Real time (ms) of the first point's frame, assuming the points sit on a constant frame grid of [sourceFrameMs]
     * and are floored to the ms: the middle of the times every point allows. NaN when they do not fit one grid
     * (variable frame rate) or there is no frame interval.
     */
    private val framePhaseMs: Double by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val frame = sourceFrameMs.toDouble()
        if (points.size < 2 || !(frame >= 1.0) || !frame.isFinite()) return@lazy Double.NaN
        val t0 = points.first().sourceTimeMs
        var low = Double.NEGATIVE_INFINITY
        var high = Double.POSITIVE_INFINITY
        for (pt in points) {
            val grid = ((pt.sourceTimeMs - t0) / frame).roundToLong() * frame
            low = max(low, pt.sourceTimeMs - grid)
            high = min(high, pt.sourceTimeMs + 1.0 - grid)
        }
        if (high > low) (low + high) * 0.5 else Double.NaN
    }

    /** Linear interpolation between samples; holds the first/last sample outside the tracked range. */
    fun sampleAt(sourceTimeMs: Long): ParticleTrackPoint? {
        if (points.isEmpty()) return null
        val first = points.first()
        val last = points.last()
        if (points.size == 1 || sourceTimeMs <= first.sourceTimeMs) return first.copy(sourceTimeMs = sourceTimeMs)
        if (sourceTimeMs >= last.sourceTimeMs) return last.copy(sourceTimeMs = sourceTimeMs)
        var lo = 0
        var hi = points.lastIndex
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (points[mid].sourceTimeMs <= sourceTimeMs) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val span = (b.sourceTimeMs - a.sourceTimeMs).coerceAtLeast(1L)
        val f = ((sourceTimeMs - a.sourceTimeMs).toDouble() / span.toDouble()).toFloat().coerceIn(0f, 1f)
        var dAngle = b.angleDeg - a.angleDeg
        while (dAngle > 180f) dAngle -= 360f
        while (dAngle < -180f) dAngle += 360f
        return ParticleTrackPoint(
            sourceTimeMs = sourceTimeMs,
            x = a.x + (b.x - a.x) * f,
            y = a.y + (b.y - a.y) * f,
            size = a.size + (b.size - a.size) * f,
            angleDeg = a.angleDeg + dAngle * f,
            confidence = a.confidence + (b.confidence - a.confidence) * f
        )
    }

    /**
     * True for a usable HAND track. Its reference (click) frame is measured where the user clicked the hand (on every
     * part of a split video or photo too), and its emitter takes its base size from the clicked hand's size on screen
     * ([handBaseScale]) unless the effect fills the frame ([ParticleEmitterConfig.sizesByHand]). OBJECT tracks keep the
     * preset size.
     */
    fun isHandTrack(): Boolean = isUsable() && mode == ParticleTrackMode.HAND

    companion object {
        /** A point below this confidence does not see the target (the tracker's lost and held frames have 0). */
        const val PRESENCE_MIN_CONFIDENCE = 0.05f
        /** Time (ms of media time) the emission takes to fade out when the target is lost, and back in when it is found. */
        const val PRESENCE_FADE_MS = 150L

        /**
         * On-screen size of the hand the particle presets are drawn for, in canvas short sides, measured like the
         * tracker's hand size ([ParticleTrackPoint.size] of a HAND track: about the length from the wrist to the
         * fingertips). It is the hand of the 9:16 demo: about 250 px wide and 430 px long on a 1080 px wide canvas.
         */
        const val HAND_REFERENCE_SHORT_SIDES = 0.40f
        /** Smallest base size of an emitter locked to a hand: a tiny, distant hand still shows its effect. */
        const val HAND_BASE_SCALE_MIN = 0.45f
        /** Largest base size of an emitter locked to a hand: a close-up does not blow the effect up. */
        const val HAND_BASE_SCALE_MAX = 1.6f

        /**
         * Base size of an emitter locked to a hand whose clicked size on screen is [handShortSides] canvas short sides
         * (in the units of [HAND_REFERENCE_SHORT_SIDES]): 1 for the hand the presets are drawn for, proportional to the
         * hand in between, kept within [HAND_BASE_SCALE_MIN]..[HAND_BASE_SCALE_MAX]. 1 when the size is unknown. The
         * emitter's size multiplier ([ParticleEmitterConfig.size]) and the growth since the click
         * ([followScale]) apply on top.
         */
        fun handBaseScale(handShortSides: Double): Float {
            if (!handShortSides.isFinite() || handShortSides <= 0.0) return 1f
            return (handShortSides / HAND_REFERENCE_SHORT_SIDES).toFloat().coerceIn(HAND_BASE_SCALE_MIN, HAND_BASE_SCALE_MAX)
        }
    }

    /** Size of the object at [sourceTimeMs] relative to when the user clicked (1 = same size). */
    fun scaleAt(sourceTimeMs: Long): Float {
        if (!followScale) return 1f
        val p = sampleAt(sourceTimeMs) ?: return 1f
        val ref = referenceSize.takeIf { it > 1e-4f } ?: return 1f
        return (p.size / ref).coerceIn(0.35f, 3f)
    }
}

/**
 * Runs of a track's points that see / do not see the target, with the presence (0..1) at the start of each run: the
 * presence eases towards 1 while the target is seen and towards 0 while it is lost, at 1 / [ParticleTrackData.PRESENCE_FADE_MS]
 * per ms, so a short loss only dips it.
 */
private class PresenceRuns(private val starts: LongArray, private val found: BooleanArray, private val values: FloatArray) {

    fun at(timeMs: Long): Float {
        if (timeMs <= starts[0]) return values[0]
        var lo = 0
        var hi = starts.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= timeMs) lo = mid else hi = mid - 1
        }
        return evolve(values[lo], found[lo], timeMs - starts[lo])
    }

    companion object {
        fun evolve(start: Float, seen: Boolean, dtMs: Long): Float {
            val step = dtMs.toFloat() / ParticleTrackData.PRESENCE_FADE_MS.toFloat()
            return if (seen) min(1f, start + step) else max(0f, start - step)
        }

        fun of(points: List<ParticleTrackPoint>): PresenceRuns? {
            if (points.isEmpty()) return null
            fun sees(p: ParticleTrackPoint) = !(p.confidence < ParticleTrackData.PRESENCE_MIN_CONFIDENCE)
            if (points.all { sees(it) }) return null
            val starts = ArrayList<Long>()
            val found = ArrayList<Boolean>()
            val values = ArrayList<Float>()
            var seen = sees(points[0])
            var start = points[0].sourceTimeMs
            var value = if (seen) 1f else 0f
            starts.add(start); found.add(seen); values.add(value)
            for (i in 1 until points.size) {
                val s = sees(points[i])
                if (s == seen) continue
                val t = points[i].sourceTimeMs
                value = evolve(value, seen, t - start)
                seen = s
                start = t
                starts.add(start); found.add(seen); values.add(value)
            }
            return PresenceRuns(starts.toLongArray(), found.toBooleanArray(), values.toFloatArray())
        }
    }
}

/**
 * Artificial light carried by the emitter: a 3D light (same renderer as "Luz 3D") that follows the
 * particles and lights the video under the layer. [colorArgb] null = use the particle colour.
 */
data class ParticleLightConfig(
    val enabled: Boolean = false,
    val intensity: Float = 1.2f,
    /**
     * Reach as a fraction of the canvas SHORT side, like the particle sizes, so a 9:16 and a 16:9 frame look alike (on a
     * 16:9 canvas the short side is the height).
     */
    val radius: Float = 0.6f,
    val colorArgb: Long? = null,
    /** 0..1: how much the light flickers/pulses with the particles (fire flicker, lightning flashes). */
    val flicker: Float = 1f
)

/**
 * Full configuration of one particle emitter. Multipliers are 1 at the type's natural look.
 * [timeOffsetMs] keeps the particles continuous when an emitter is split (the right half continues
 * where the left half was).
 */
data class ParticleEmitterConfig(
    val type: ParticleType = ParticleType.ENERGY,
    val seed: Int = 1,
    val colorArgb: Long = type.defaultColorArgb,
    val secondaryColorArgb: Long = type.defaultSecondaryArgb,
    /** Emission rate multiplier (0.1..3). */
    val amount: Float = 1f,
    /** Particle size multiplier (0.2..3). */
    val size: Float = 1f,
    /** Speed multiplier (0.1..3). */
    val speed: Float = 1f,
    val directionDeg: Float = type.defaultDirectionDeg,
    /** Emission cone in degrees (0..360). */
    val spreadDeg: Float = type.defaultSpreadDeg,
    /** Gravity multiplier of the type's natural gravity/buoyancy (0..3). */
    val gravity: Float = 1f,
    /** Turbulence multiplier (0..3). */
    val turbulence: Float = 1f,
    /** Lifetime multiplier (0.2..3). */
    val lifetime: Float = 1f,
    /** Radius of the emission area as a fraction of the canvas short side (0..1). */
    val emitterRadius: Float = type.defaultEmitterRadius,
    /** Brightness/opacity multiplier (0..2). */
    val intensity: Float = 1f,
    val timeOffsetMs: Long = 0L,
    /** Start with the effect already "full" (particles born before the layer starts) instead of building up. */
    val prewarm: Boolean = true,
    val light: ParticleLightConfig = ParticleLightConfig(
        enabled = type.defaultLightOn,
        intensity = type.defaultLightIntensity,
        radius = type.defaultLightRadius
    ),
    val tracking: ParticleTrackData? = null
) {
    fun isTracked(): Boolean = tracking?.isUsable() == true

    /**
     * True when the emitter's base size comes from the clicked hand's size on screen ([ParticleTrackData.handBaseScale]):
     * locked to a hand ([ParticleTrackData.isHandTrack]) with an effect drawn around a spot, not one that fills the frame
     * ([ParticleType.fillsFrame]). [size] multiplies that base.
     */
    fun sizesByHand(): Boolean = tracking?.isHandTrack() == true && !type.fillsFrame

    /** Switch to another particle type, resetting the look to that type's defaults but keeping tracking and timing. */
    fun withType(newType: ParticleType): ParticleEmitterConfig = ParticleEmitterConfig(
        type = newType,
        seed = seed,
        timeOffsetMs = timeOffsetMs,
        prewarm = prewarm,
        tracking = tracking
    )

    fun sanitized(): ParticleEmitterConfig = copy(
        amount = amount.coerceIn(0.1f, 3f),
        size = size.coerceIn(0.2f, 3f),
        speed = speed.coerceIn(0.1f, 3f),
        spreadDeg = spreadDeg.coerceIn(0f, 360f),
        gravity = gravity.coerceIn(0f, 3f),
        turbulence = turbulence.coerceIn(0f, 3f),
        lifetime = lifetime.coerceIn(0.2f, 3f),
        emitterRadius = emitterRadius.coerceIn(0f, 1f),
        intensity = intensity.coerceIn(0f, 2f),
        light = light.copy(
            intensity = light.intensity.coerceIn(0f, 2.5f),
            radius = light.radius.coerceIn(0.1f, 1.6f),
            flicker = light.flicker.coerceIn(0f, 1f)
        )
    )

    companion object {
        /** Palette offered in the panel (first entry of each pair = main colour, second = highlight). */
        val PALETTE: List<Pair<Long, Long>> = listOf(
            0xFFFF8A1FL to 0xFFFFE08AL, // laranja fogo
            0xFF7FB8FFL to 0xFFE8F3FFL, // azul elétrico
            0xFF2EE6FFL to 0xFFD9FDFFL, // ciano energia
            0xFFB14DFFL to 0xFFF0D6FFL, // roxo
            0xFF3DFF8AL to 0xFFDAFFE8L, // verde
            0xFFFF3D7FL to 0xFFFFD1E0L, // rosa
            0xFFFFD36BL to 0xFFFFF5D6L, // dourado
            0xFFFFFFFFL to 0xFFE6EEFFL, // branco
            0xFFC9CED6L to 0xFF8A919CL, // cinza fumaça
            0xFF1A1A1FL to 0xFF4A4A55L  // preto
        )
    }
}
