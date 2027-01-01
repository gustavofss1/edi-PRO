package com.edipro.videoeditor.model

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
    )
}

/**
 * Emitter placement at one instant, in canvas pixels (the renderers pass a `(localMs) -> ParticleEmitterPose`
 * callback to the particle simulation; see ai/ParticleTrackResolver.emitterPoseAt).
 */
data class ParticleEmitterPose(
    /** Emitter centre, canvas px. */
    val x: Float,
    val y: Float,
    /** Size/spread multiplier (layer scale × tracked-object scale). */
    val scale: Float = 1f,
    /** Added to [ParticleEmitterConfig.directionDeg] (layer rotation + tracked rotation delta). */
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val visible: Boolean = true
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
    /** Object size at the moment the user clicked (same units as [ParticleTrackPoint.size]). */
    val referenceSize: Float = 0.1f,
    val points: List<ParticleTrackPoint> = emptyList(),
    /** Particles grow and shrink with the object (e.g. a hand coming closer to the camera). */
    val followScale: Boolean = true,
    /** The emission direction turns with the object. */
    val followRotation: Boolean = false,
    val enabled: Boolean = true
) {
    fun isUsable(): Boolean = enabled && points.isNotEmpty()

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

    /** Size of the object at [sourceTimeMs] relative to when the user clicked (1 = same size). */
    fun scaleAt(sourceTimeMs: Long): Float {
        if (!followScale) return 1f
        val p = sampleAt(sourceTimeMs) ?: return 1f
        val ref = referenceSize.takeIf { it > 1e-4f } ?: return 1f
        return (p.size / ref).coerceIn(0.35f, 3f)
    }
}

/**
 * Artificial light carried by the emitter: a 3D light (same renderer as "Luz 3D") that follows the
 * particles and lights the video under the layer. [colorArgb] null = use the particle colour.
 */
data class ParticleLightConfig(
    val enabled: Boolean = false,
    val intensity: Float = 1.2f,
    /** Reach as a fraction of the canvas height. */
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
