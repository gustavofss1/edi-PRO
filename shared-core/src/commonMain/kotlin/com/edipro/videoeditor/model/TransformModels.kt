package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Easing curve for keyframe transform interpolation between two adjacent [TransformKeyframe]s.
 * Curve is applied to the normalized progress `t in [0, 1]` approaching the destination keyframe.
 */
enum class TransformEasing(val label: String) {
    LINEAR("Linear"),
    EASE_IN_OUT("Suave"),
    EASE_OUT("Desacelerar"),
    EASE_IN("Acelerar");

    fun apply(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return when (this) {
            LINEAR -> u
            EASE_IN_OUT -> {
                if (u < 0.5f) {
                    4f * u * u * u
                } else {
                    val f = -2f * u + 2f
                    1f - (f * f * f) / 2f
                }
            }
            EASE_OUT -> {
                val inv = 1f - u
                1f - inv * inv * inv
            }
            EASE_IN -> u * u * u
        }
    }
}

/**
 * Spatial & opacity keyframe anchored at clip-local time [timeMs].
 * Works identically for [MainClip] and [OverlayItem].
 *
 * Coordinate convention:
 * - [offsetX], [offsetY]: normalized relative to canvas width/height (`-1f..+1f`, half-canvas = `0.5f`).
 * - [scale]: isotropic scale multiplier (`1f` = 100%, range `0.05f..6.0f`).
 * - [rotationDeg]: clockwise degrees.
 * - [opacity]: `0f..1f`.
 */
data class TransformKeyframe(
    val timeMs: Long,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val easing: TransformEasing = TransformEasing.EASE_IN_OUT
)

/**
 * Aspect presets supported by Crop / Recorte.
 */
enum class CropAspectPreset(val label: String, val ratioW: Int?, val ratioH: Int?) {
    ORIGINAL("Original", null, null),
    PORTRAIT_9_16("9:16", 9, 16),
    LANDSCAPE_16_9("16:9", 16, 9),
    SQUARE_1_1("1:1", 1, 1),
    PORTRAIT_4_5("4:5", 4, 5),
    CLASSIC_4_3("4:3", 4, 3);

    /**
     * Computes a centered [CropRectConfig] inside a source with aspect ratio [sourceAspect] (`width / height`).
     */
    fun computeCenteredCrop(sourceAspect: Float): CropRectConfig {
        val rw = ratioW ?: return CropRectConfig(aspectPreset = this)
        val rh = ratioH ?: return CropRectConfig(aspectPreset = this)
        val safeSource = if (sourceAspect.isFinite() && sourceAspect > 0.05f) sourceAspect else 1f
        val targetAspect = rw.toFloat() / rh.toFloat()
        return if (safeSource > targetAspect + 0.001f) {
            val widthFrac = (targetAspect / safeSource).coerceIn(0.08f, 1f)
            val margin = (1f - widthFrac) * 0.5f
            CropRectConfig(
                left = margin,
                top = 0f,
                right = 1f - margin,
                bottom = 1f,
                aspectPreset = this
            )
        } else if (targetAspect > safeSource + 0.001f) {
            val heightFrac = (safeSource / targetAspect).coerceIn(0.08f, 1f)
            val margin = (1f - heightFrac) * 0.5f
            CropRectConfig(
                left = 0f,
                top = margin,
                right = 1f,
                bottom = 1f - margin,
                aspectPreset = this
            )
        } else {
            CropRectConfig(aspectPreset = this)
        }
    }
}

/**
 * Normalized crop rectangle in source pixel coordinates (`0f..1f`).
 */
data class CropRectConfig(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val aspectPreset: CropAspectPreset = CropAspectPreset.ORIGINAL
) {
    fun sanitized(): CropRectConfig {
        val minSpan = 0.08f
        val l = left.coerceIn(0f, 1f - minSpan)
        val r = right.coerceIn(l + minSpan, 1f)
        val t = top.coerceIn(0f, 1f - minSpan)
        val b = bottom.coerceIn(t + minSpan, 1f)
        return copy(left = l, top = t, right = r, bottom = b)
    }

    fun isCropped(): Boolean =
        left > 0.002f || top > 0.002f || right < 0.998f || bottom < 0.998f
}

/**
 * Instantaneous evaluated transform state at a specific clip-local timestamp.
 */
data class EvaluatedTransform(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val rotateQuarterTurns: Int = 0,
    val crop: CropRectConfig = CropRectConfig()
) {
    fun totalRotationDeg(): Float = rotationDeg + ((rotateQuarterTurns % 4 + 4) % 4) * 90f

    fun isIdentityPose(): Boolean =
        abs(offsetX) < 0.0005f &&
            abs(offsetY) < 0.0005f &&
            abs(scale - 1f) < 0.0005f &&
            abs(rotationDeg) < 0.01f &&
            abs(opacity - 1f) < 0.0005f

    fun isIdentityGeometry(): Boolean =
        !flipHorizontal &&
            !flipVertical &&
            ((rotateQuarterTurns % 4 + 4) % 4) == 0 &&
            !crop.isCropped()

    fun isIdentity(): Boolean = isIdentityPose() && isIdentityGeometry()
}

/**
 * Quick 1-tap keyframed motion presets (Ken Burns / Pan / Fade).
 */
enum class KenBurnsPreset(val label: String) {
    ZOOM_IN("Zoom In Suave"),
    ZOOM_OUT("Zoom Out Suave"),
    PAN_LEFT_TO_RIGHT("Pan Esq → Dir"),
    PAN_RIGHT_TO_LEFT("Pan Dir → Esq"),
    FADE_IN("Fade In Opacidade")
}

/**
 * Complete Transform (Keyframed Motion + Flip + 90° Rotate + Crop) for both [MainClip] and [OverlayItem].
 */
data class ClipTransformData(
    val baseOffsetX: Float = 0f,
    val baseOffsetY: Float = 0f,
    val baseScale: Float = 1f,
    val baseRotationDeg: Float = 0f,
    val baseOpacity: Float = 1f,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val rotateQuarterTurns: Int = 0,
    val crop: CropRectConfig = CropRectConfig(),
    val keyframes: List<TransformKeyframe> = emptyList()
) {
    fun normalizedQuarterTurns(): Int = ((rotateQuarterTurns % 4) + 4) % 4

    fun hasKeyframes(): Boolean = keyframes.isNotEmpty()

    fun hasGeometryEdits(): Boolean =
        flipHorizontal || flipVertical || normalizedQuarterTurns() != 0 || crop.isCropped()

    fun isActive(): Boolean =
        keyframes.isNotEmpty() ||
            hasGeometryEdits() ||
            abs(baseOffsetX) > 0.0005f ||
            abs(baseOffsetY) > 0.0005f ||
            abs(baseScale - 1f) > 0.0005f ||
            abs(baseRotationDeg) > 0.01f ||
            abs(baseOpacity - 1f) > 0.0005f

    fun evaluateAt(localTimeMs: Long): EvaluatedTransform {
        val turns = normalizedQuarterTurns()
        val safeCrop = crop.sanitized()
        if (keyframes.isEmpty()) {
            return EvaluatedTransform(
                offsetX = baseOffsetX.coerceIn(-2f, 2f),
                offsetY = baseOffsetY.coerceIn(-2f, 2f),
                scale = baseScale.coerceIn(0.05f, 6f),
                rotationDeg = baseRotationDeg,
                opacity = baseOpacity.coerceIn(0f, 1f),
                flipHorizontal = flipHorizontal,
                flipVertical = flipVertical,
                rotateQuarterTurns = turns,
                crop = safeCrop
            )
        }
        val first = keyframes.first()
        if (keyframes.size == 1 || localTimeMs <= first.timeMs) {
            return EvaluatedTransform(
                offsetX = first.offsetX.coerceIn(-2f, 2f),
                offsetY = first.offsetY.coerceIn(-2f, 2f),
                scale = first.scale.coerceIn(0.05f, 6f),
                rotationDeg = first.rotationDeg,
                opacity = first.opacity.coerceIn(0f, 1f),
                flipHorizontal = flipHorizontal,
                flipVertical = flipVertical,
                rotateQuarterTurns = turns,
                crop = safeCrop
            )
        }
        val last = keyframes.last()
        if (localTimeMs >= last.timeMs) {
            return EvaluatedTransform(
                offsetX = last.offsetX.coerceIn(-2f, 2f),
                offsetY = last.offsetY.coerceIn(-2f, 2f),
                scale = last.scale.coerceIn(0.05f, 6f),
                rotationDeg = last.rotationDeg,
                opacity = last.opacity.coerceIn(0f, 1f),
                flipHorizontal = flipHorizontal,
                flipVertical = flipVertical,
                rotateQuarterTurns = turns,
                crop = safeCrop
            )
        }
        var lo = first
        var hi = last
        for (i in 0 until keyframes.size - 1) {
            val a = keyframes[i]
            val b = keyframes[i + 1]
            if (localTimeMs in a.timeMs..b.timeMs) {
                lo = a
                hi = b
                break
            }
        }
        val span = max(1L, hi.timeMs - lo.timeMs).toFloat()
        val rawT = ((localTimeMs - lo.timeMs).toFloat() / span).coerceIn(0f, 1f)
        val t = hi.easing.apply(rawT)
        return EvaluatedTransform(
            offsetX = lerpFloat(lo.offsetX, hi.offsetX, t).coerceIn(-2f, 2f),
            offsetY = lerpFloat(lo.offsetY, hi.offsetY, t).coerceIn(-2f, 2f),
            scale = lerpFloat(lo.scale, hi.scale, t).coerceIn(0.05f, 6f),
            rotationDeg = lerpFloat(lo.rotationDeg, hi.rotationDeg, t),
            opacity = lerpFloat(lo.opacity, hi.opacity, t).coerceIn(0f, 1f),
            flipHorizontal = flipHorizontal,
            flipVertical = flipVertical,
            rotateQuarterTurns = turns,
            crop = safeCrop
        )
    }

    fun nearestKeyframeAt(localTimeMs: Long, toleranceMs: Long = 100L): TransformKeyframe? =
        keyframes.minByOrNull { abs(it.timeMs - localTimeMs) }
            ?.takeIf { abs(it.timeMs - localTimeMs) <= toleranceMs }

    fun hasKeyframeAt(localTimeMs: Long, toleranceMs: Long = 100L): Boolean =
        nearestKeyframeAt(localTimeMs, toleranceMs) != null

    fun previousKeyframe(localTimeMs: Long, thresholdMs: Long = 80L): TransformKeyframe? =
        keyframes.lastOrNull { it.timeMs < localTimeMs - thresholdMs }

    fun nextKeyframe(localTimeMs: Long, thresholdMs: Long = 80L): TransformKeyframe? =
        keyframes.firstOrNull { it.timeMs > localTimeMs + thresholdMs }

    fun upsertKeyframe(kf: TransformKeyframe, mergeToleranceMs: Long = 80L): ClipTransformData {
        val clamped = kf.copy(
            timeMs = kf.timeMs.coerceAtLeast(0L),
            offsetX = kf.offsetX.coerceIn(-2f, 2f),
            offsetY = kf.offsetY.coerceIn(-2f, 2f),
            scale = kf.scale.coerceIn(0.05f, 6f),
            opacity = kf.opacity.coerceIn(0f, 1f)
        )
        val updated = keyframes
            .filterNot { abs(it.timeMs - clamped.timeMs) <= mergeToleranceMs }
            .plus(clamped)
            .sortedBy { it.timeMs }
        return copy(
            baseOffsetX = clamped.offsetX,
            baseOffsetY = clamped.offsetY,
            baseScale = clamped.scale,
            baseRotationDeg = clamped.rotationDeg,
            baseOpacity = clamped.opacity,
            keyframes = updated
        )
    }

    fun removeKeyframeAt(localTimeMs: Long, toleranceMs: Long = 100L): ClipTransformData {
        val nearest = nearestKeyframeAt(localTimeMs, toleranceMs) ?: return this
        val remaining = keyframes.filterNot { it === nearest || it.timeMs == nearest.timeMs }
        return if (remaining.isEmpty()) {
            val pose = evaluateAt(localTimeMs)
            copy(
                baseOffsetX = pose.offsetX,
                baseOffsetY = pose.offsetY,
                baseScale = pose.scale,
                baseRotationDeg = pose.rotationDeg,
                baseOpacity = pose.opacity,
                keyframes = emptyList()
            )
        } else {
            copy(keyframes = remaining)
        }
    }

    fun clearKeyframes(keepAtTimeMs: Long? = null): ClipTransformData {
        val pose = keepAtTimeMs?.let { evaluateAt(it) }
        return copy(
            baseOffsetX = pose?.offsetX ?: baseOffsetX,
            baseOffsetY = pose?.offsetY ?: baseOffsetY,
            baseScale = pose?.scale ?: baseScale,
            baseRotationDeg = pose?.rotationDeg ?: baseRotationDeg,
            baseOpacity = pose?.opacity ?: baseOpacity,
            keyframes = emptyList()
        )
    }

    fun applyKenBurnsPreset(preset: KenBurnsPreset, clipDurationMs: Long): ClipTransformData {
        val safeDur = clipDurationMs.coerceAtLeast(200L)
        val kfs = when (preset) {
            KenBurnsPreset.ZOOM_IN -> listOf(
                TransformKeyframe(0L, 0f, 0f, 1.0f, 0f, 1f, TransformEasing.EASE_IN_OUT),
                TransformKeyframe(safeDur, 0f, 0f, 1.24f, 0f, 1f, TransformEasing.EASE_IN_OUT)
            )
            KenBurnsPreset.ZOOM_OUT -> listOf(
                TransformKeyframe(0L, 0f, 0f, 1.28f, 0f, 1f, TransformEasing.EASE_IN_OUT),
                TransformKeyframe(safeDur, 0f, 0f, 1.0f, 0f, 1f, TransformEasing.EASE_IN_OUT)
            )
            KenBurnsPreset.PAN_LEFT_TO_RIGHT -> listOf(
                TransformKeyframe(0L, -0.14f, 0f, 1.20f, 0f, 1f, TransformEasing.EASE_IN_OUT),
                TransformKeyframe(safeDur, 0.14f, 0f, 1.20f, 0f, 1f, TransformEasing.EASE_IN_OUT)
            )
            KenBurnsPreset.PAN_RIGHT_TO_LEFT -> listOf(
                TransformKeyframe(0L, 0.14f, 0f, 1.20f, 0f, 1f, TransformEasing.EASE_IN_OUT),
                TransformKeyframe(safeDur, -0.14f, 0f, 1.20f, 0f, 1f, TransformEasing.EASE_IN_OUT)
            )
            KenBurnsPreset.FADE_IN -> listOf(
                TransformKeyframe(0L, baseOffsetX, baseOffsetY, baseScale, baseRotationDeg, 0f, TransformEasing.EASE_OUT),
                TransformKeyframe(min(900L, safeDur / 2L).coerceAtLeast(150L), baseOffsetX, baseOffsetY, baseScale, baseRotationDeg, 1f, TransformEasing.EASE_OUT)
            )
        }
        return copy(
            baseOffsetX = kfs.first().offsetX,
            baseOffsetY = kfs.first().offsetY,
            baseScale = kfs.first().scale,
            baseRotationDeg = kfs.first().rotationDeg,
            baseOpacity = kfs.first().opacity,
            keyframes = kfs
        )
    }

    /**
     * Preserves identical motion curves across both sides of a clip split cut.
     */
    fun sliceForClip(startOffsetMs: Long, sliceDurationMs: Long): ClipTransformData {
        val safeDur = sliceDurationMs.coerceAtLeast(40L)
        val endOffsetMs = startOffsetMs + safeDur
        if (keyframes.isEmpty()) return this

        val startPose = evaluateAt(startOffsetMs)
        val endPose = evaluateAt(endOffsetMs)
        val inside = keyframes.filter { it.timeMs > startOffsetMs && it.timeMs < endOffsetMs }
            .map { it.copy(timeMs = (it.timeMs - startOffsetMs).coerceIn(0L, safeDur)) }

        val firstBeforeOrAt = keyframes.lastOrNull { it.timeMs <= startOffsetMs }
        val firstAfterOrAt = keyframes.firstOrNull { it.timeMs >= endOffsetMs }
        val resultKfs = mutableListOf<TransformKeyframe>()

        if (inside.isEmpty() && firstBeforeOrAt != null && firstAfterOrAt == null && keyframes.none { it.timeMs > startOffsetMs }) {
            // Static constant pose after the last keyframe: preserve static pose without spurious ramp
            return copy(
                baseOffsetX = startPose.offsetX,
                baseOffsetY = startPose.offsetY,
                baseScale = startPose.scale,
                baseRotationDeg = startPose.rotationDeg,
                baseOpacity = startPose.opacity,
                keyframes = emptyList()
            )
        }

        if (inside.isEmpty() && firstBeforeOrAt == null && firstAfterOrAt != null && keyframes.none { it.timeMs < endOffsetMs }) {
            // Static constant pose before the first keyframe
            return copy(
                baseOffsetX = startPose.offsetX,
                baseOffsetY = startPose.offsetY,
                baseScale = startPose.scale,
                baseRotationDeg = startPose.rotationDeg,
                baseOpacity = startPose.opacity,
                keyframes = emptyList()
            )
        }

        val startHasExact = keyframes.any { it.timeMs == startOffsetMs }
        if (startHasExact || inside.isNotEmpty() || !posesMatch(startPose, endPose)) {
            val startEasing = firstBeforeOrAt?.easing ?: TransformEasing.EASE_IN_OUT
            resultKfs += TransformKeyframe(
                timeMs = 0L,
                offsetX = startPose.offsetX,
                offsetY = startPose.offsetY,
                scale = startPose.scale,
                rotationDeg = startPose.rotationDeg,
                opacity = startPose.opacity,
                easing = startEasing
            )
        }
        resultKfs.addAll(inside)
        if (inside.isNotEmpty() || !posesMatch(startPose, endPose)) {
            val endEasing = keyframes.firstOrNull { it.timeMs >= endOffsetMs }?.easing ?: TransformEasing.EASE_IN_OUT
            resultKfs += TransformKeyframe(
                timeMs = safeDur,
                offsetX = endPose.offsetX,
                offsetY = endPose.offsetY,
                scale = endPose.scale,
                rotationDeg = endPose.rotationDeg,
                opacity = endPose.opacity,
                easing = endEasing
            )
        }

        val finalKfs = resultKfs.distinctBy { it.timeMs }.sortedBy { it.timeMs }
        return copy(
            baseOffsetX = startPose.offsetX,
            baseOffsetY = startPose.offsetY,
            baseScale = startPose.scale,
            baseRotationDeg = startPose.rotationDeg,
            baseOpacity = startPose.opacity,
            keyframes = finalKfs
        )
    }

    companion object {
        private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        private fun posesMatch(a: EvaluatedTransform, b: EvaluatedTransform): Boolean =
            abs(a.offsetX - b.offsetX) < 0.0005f &&
                abs(a.offsetY - b.offsetY) < 0.0005f &&
                abs(a.scale - b.scale) < 0.0005f &&
                abs(a.rotationDeg - b.rotationDeg) < 0.01f &&
                abs(a.opacity - b.opacity) < 0.0005f
    }
}

/**
 * How the Main Track media fits into the project canvas aspect ratio.
 */
enum class MainClipFitMode(val label: String) {
    FILL("Preencher"),
    FIT("Ajustar")
}

/**
 * Project canvas backdrop rendered behind the main clip (visible in Ajustar / zoomed-out / cutout / chroma shots).
 */
enum class CanvasBackgroundMode(val label: String) {
    BLACK("Preto"),
    BLUR("Desfoque"),
    COLOR("Cor"),
    GRADIENT("Gradiente")
}

enum class CanvasGradientPreset(
    val label: String,
    val startColorArgb: Long,
    val endColorArgb: Long,
    val angleDeg: Float = 135f
) {
    OCEAN_DEEP("Oceano", 0xFF0B2B40L, 0xFF1F6E8CL, 135f),
    SUNSET_GLOW("Pôr do Sol", 0xFF3E1832L, 0xFFE94F37L, 125f),
    NEON_CYBER("Cyber", 0xFF16133BL, 0xFF00D2FFL, 145f),
    MIDNIGHT_ROYAL("Meia-Noite", 0xFF0F1020L, 0xFF4527A0L, 160f),
    MINT_BREEZE("Menta", 0xFF0B3B2EL, 0xFF2BC0A4L, 120f),
    WARM_AMBER("Âmbar", 0xFF2B1B0EL, 0xFFD97706L, 140f)
}

data class CanvasBackgroundConfig(
    val mode: CanvasBackgroundMode = CanvasBackgroundMode.BLACK,
    val fitMode: MainClipFitMode = MainClipFitMode.FILL,
    val solidColorArgb: Long = 0xFF121622L,
    val gradientStartArgb: Long = CanvasGradientPreset.OCEAN_DEEP.startColorArgb,
    val gradientEndArgb: Long = CanvasGradientPreset.OCEAN_DEEP.endColorArgb,
    val gradientAngleDeg: Float = 135f,
    val blurIntensity: Float = 0.68f,
    val fitPaddingFraction: Float = 0f
) {
    fun isDefault(): Boolean =
        mode == CanvasBackgroundMode.BLACK &&
            fitMode == MainClipFitMode.FILL &&
            fitPaddingFraction <= 0.001f

    companion object {
        fun sampleGradientAt(
            xFrac: Float,
            yFrac: Float,
            startColorArgb: Long,
            endColorArgb: Long,
            angleDeg: Float
        ): Int {
            val rad = (angleDeg.toDouble() * PI) / 180.0
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            val u = (xFrac - 0.5f) * dx + (yFrac - 0.5f) * dy + 0.5f
            val t = u.coerceIn(0f, 1f)
            val sa = ((startColorArgb ushr 24) and 0xFFL).toInt()
            val sr = ((startColorArgb ushr 16) and 0xFFL).toInt()
            val sg = ((startColorArgb ushr 8) and 0xFFL).toInt()
            val sb = (startColorArgb and 0xFFL).toInt()
            val ea = ((endColorArgb ushr 24) and 0xFFL).toInt()
            val er = ((endColorArgb ushr 16) and 0xFFL).toInt()
            val eg = ((endColorArgb ushr 8) and 0xFFL).toInt()
            val eb = (endColorArgb and 0xFFL).toInt()
            val a = (sa + (ea - sa) * t).roundToInt().coerceIn(0, 255)
            val r = (sr + (er - sr) * t).roundToInt().coerceIn(0, 255)
            val g = (sg + (eg - sg) * t).roundToInt().coerceIn(0, 255)
            val b = (sb + (eb - sb) * t).roundToInt().coerceIn(0, 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
