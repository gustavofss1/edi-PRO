package com.edipro.videoeditor.model

import com.edipro.videoeditor.platform.currentEpochMs
import com.edipro.videoeditor.platform.newEdiId
import com.edipro.videoeditor.platform.pad5

import kotlin.math.abs

/**
 * Downloadable Hugging Face ONNX Depth Anything V2 Small models (Apache-2.0, single-file self-contained).
 * Both variants accept float32 NCHW [1, 3, H, W] (H, W multiples of 14) and output float32 [1, H, W]
 * relative inverse-depth maps where higher values = closer to the camera.
 */
enum class RelightDepthModelVariant(
    val label: String,
    val shortLabel: String,
    val repo: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeMb: Float,
    val minValidBytes: Long
) {
    DEPTH_ANYTHING_V2_SMALL_INT8(
        label = "Depth Anything V2 Small INT8 (Rápido • 26 MB)",
        shortLabel = "Depth V2 Rápido (26 MB)",
        repo = "onnx-community/depth-anything-v2-small",
        fileName = "depth_anything_v2_small_quantized.onnx",
        downloadUrl = "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_quantized.onnx?download=true",
        expectedSizeMb = 26.0f,
        minValidBytes = 20L * 1024L * 1024L
    ),
    DEPTH_ANYTHING_V2_SMALL_FP16(
        label = "Depth Anything V2 Small FP16 (Máx. Detalhe • 47 MB)",
        shortLabel = "Depth V2 Detalhe (47 MB)",
        repo = "onnx-community/depth-anything-v2-small",
        fileName = "depth_anything_v2_small_fp16.onnx",
        downloadUrl = "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_fp16.onnx?download=true",
        expectedSizeMb = 47.3f,
        minValidBytes = 38L * 1024L * 1024L
    )
}

enum class RelightLightType(val label: String) {
    POINT_3D("Ponto 3D"),
    SPOTLIGHT("Holofote"),
    DIRECTIONAL("Direcional"),
    RIM("Contorno")
}

enum class RelightTargetZone(val label: String) {
    FULL_SCENE("Cena Toda"),
    FOREGROUND("Pessoa / Frente"),
    BACKGROUND("Fundo")
}

enum class RelightPreset(
    val label: String,
    val description: String,
    val ambientLevel: Float,
    val depthSplit: Float,
    val reliefStrength: Float,
    val portraitBlur: Float
) {
    STUDIO_FACE(
        label = "Estúdio Rosto",
        description = "Luz quente suave no rosto + preenchimento leve",
        ambientLevel = 0.78f,
        depthSplit = 0.46f,
        reliefStrength = 1.05f,
        portraitBlur = 0.0f
    ),
    CYBERPUNK_NEON(
        label = "Neon Cyberpunk",
        description = "Magenta de um lado + ciano do outro sobre cena escura",
        ambientLevel = 0.44f,
        depthSplit = 0.48f,
        reliefStrength = 1.35f,
        portraitBlur = 0.0f
    ),
    GOLDEN_HOUR(
        label = "Pôr do Sol",
        description = "Luz dourada direcional de fim de tarde",
        ambientLevel = 0.72f,
        depthSplit = 0.45f,
        reliefStrength = 1.15f,
        portraitBlur = 0.0f
    ),
    DRAMATIC_CINEMA(
        label = "Cinema",
        description = "Holofote lateral dramático + contorno azulado",
        ambientLevel = 0.36f,
        depthSplit = 0.50f,
        reliefStrength = 1.45f,
        portraitBlur = 0.25f
    ),
    BACKLIGHT_HALO(
        label = "Fundo Neon",
        description = "Ilumina o fundo colorido separando a pessoa em 3D",
        ambientLevel = 0.68f,
        depthSplit = 0.48f,
        reliefStrength = 1.0f,
        portraitBlur = 0.30f
    ),
    LOW_LIGHT_FIX(
        label = "Clarear Escuro",
        description = "Recupera sombras e ilumina vídeos gravados no escuro",
        ambientLevel = 1.08f,
        depthSplit = 0.45f,
        reliefStrength = 0.65f,
        portraitBlur = 0.0f
    );

    fun createLights(): List<VirtualLight3D> = when (this) {
        STUDIO_FACE -> listOf(
            VirtualLight3D(
                name = "Chave Quente",
                type = RelightLightType.POINT_3D,
                targetZone = RelightTargetZone.FOREGROUND,
                colorArgb = 0xFFFFDFB8L,
                x = 0.30f,
                y = 0.28f,
                z = 0.85f,
                intensity = 1.25f,
                radius = 0.82f,
                softness = 0.55f
            ),
            VirtualLight3D(
                name = "Preenchimento",
                type = RelightLightType.DIRECTIONAL,
                targetZone = RelightTargetZone.FULL_SCENE,
                colorArgb = 0xFFCDE5FFL,
                x = 0.80f,
                y = 0.45f,
                z = 0.75f,
                intensity = 0.42f,
                radius = 1.10f,
                softness = 0.70f
            )
        )

        CYBERPUNK_NEON -> listOf(
            VirtualLight3D(
                name = "Neon Magenta",
                type = RelightLightType.POINT_3D,
                targetZone = RelightTargetZone.FULL_SCENE,
                colorArgb = 0xFFFF2EA8L,
                x = 0.16f,
                y = 0.36f,
                z = 0.74f,
                intensity = 1.70f,
                radius = 0.78f,
                softness = 0.38f
            ),
            VirtualLight3D(
                name = "Neon Ciano",
                type = RelightLightType.RIM,
                targetZone = RelightTargetZone.FULL_SCENE,
                colorArgb = 0xFF00F0FFL,
                x = 0.84f,
                y = 0.34f,
                z = 0.68f,
                intensity = 1.65f,
                radius = 0.82f,
                softness = 0.32f
            )
        )

        GOLDEN_HOUR -> listOf(
            VirtualLight3D(
                name = "Sol Dourado",
                type = RelightLightType.DIRECTIONAL,
                targetZone = RelightTargetZone.FULL_SCENE,
                colorArgb = 0xFFFFA53BL,
                x = 0.82f,
                y = 0.20f,
                z = 0.82f,
                intensity = 1.25f,
                radius = 1.15f,
                softness = 0.52f
            ),
            VirtualLight3D(
                name = "Brilho Quente",
                type = RelightLightType.POINT_3D,
                targetZone = RelightTargetZone.FOREGROUND,
                colorArgb = 0xFFFFD180L,
                x = 0.74f,
                y = 0.30f,
                z = 0.90f,
                intensity = 0.75f,
                radius = 0.75f,
                softness = 0.60f
            )
        )

        DRAMATIC_CINEMA -> listOf(
            VirtualLight3D(
                name = "Holofote",
                type = RelightLightType.SPOTLIGHT,
                targetZone = RelightTargetZone.FOREGROUND,
                colorArgb = 0xFFFFE6C4L,
                x = 0.38f,
                y = 0.22f,
                z = 0.82f,
                intensity = 1.80f,
                radius = 0.52f,
                softness = 0.30f
            ),
            VirtualLight3D(
                name = "Contorno Azul",
                type = RelightLightType.RIM,
                targetZone = RelightTargetZone.FOREGROUND,
                colorArgb = 0xFF3898FFL,
                x = 0.85f,
                y = 0.40f,
                z = 0.55f,
                intensity = 1.20f,
                radius = 0.78f,
                softness = 0.25f
            )
        )

        BACKLIGHT_HALO -> listOf(
            VirtualLight3D(
                name = "Fundo Roxo",
                type = RelightLightType.POINT_3D,
                targetZone = RelightTargetZone.BACKGROUND,
                colorArgb = 0xFF8B3DFFL,
                x = 0.50f,
                y = 0.45f,
                z = 0.32f,
                intensity = 1.85f,
                radius = 1.05f,
                softness = 0.65f
            ),
            VirtualLight3D(
                name = "Frente Limpa",
                type = RelightLightType.POINT_3D,
                targetZone = RelightTargetZone.FOREGROUND,
                colorArgb = 0xFFFFF4E6L,
                x = 0.46f,
                y = 0.32f,
                z = 0.95f,
                intensity = 0.90f,
                radius = 0.85f,
                softness = 0.60f
            )
        )

        LOW_LIGHT_FIX -> listOf(
            VirtualLight3D(
                name = "Luz Suave 5600K",
                type = RelightLightType.POINT_3D,
                targetZone = RelightTargetZone.FULL_SCENE,
                colorArgb = 0xFFFFF8EFL,
                x = 0.50f,
                y = 0.38f,
                z = 1.15f,
                intensity = 1.15f,
                radius = 1.35f,
                softness = 0.85f
            )
        )
    }
}

/**
 * Single animated keyframe for a 3D virtual light (anchored in clip-local output ms).
 */
data class RelightLightKeyframe(
    val timeMs: Long,
    val x: Float,
    val y: Float,
    val z: Float,
    val intensity: Float,
    val radius: Float
)

data class EvaluatedLightPose(
    val x: Float,
    val y: Float,
    val z: Float,
    val intensity: Float,
    val radius: Float
)

/**
 * Near field of a small light source held close to the scene (the light of a flame, an energy ball, a lightning bolt,
 * sparks: [VirtualLight3D.nearField]). Instead of the studio falloff that spreads the light over most of the frame, the
 * light is a glowing body [coreRadius] across, [height] in front of the surface under it: the surface right under the
 * body takes its strongest light, beyond it the light falls off like a real lamp's (about 1 / distance²) and it ends
 * smoothly at the light's [VirtualLight3D.radius]. So the finger, the hand or the wall right next to the flame is
 * strongly lit and the rest of the frame is not. The relief of the picture (its normals) is lit in 3D close to the
 * light and eased towards a flat surface with the same falloff, so a far wall is not embossed by a light that barely
 * reaches it. What lies clearly farther back than that surface (the wall or the sky behind the hand) is farther from
 * the light ([behindScale]); a foreground / background zone of the light starts just behind that surface when it is
 * part of the subject (a thin finger under a flame is the subject even where its depth is a little behind the depth
 * split).
 *
 * Distances are in image heights (like [VirtualLight3D.radius]); the body may be a segment (a flame from its root to
 * the light position): [anchorX] / [anchorY] is its other end, in the light's x / y coordinates (the same point as the
 * light = a round body). The near field is for lights made for one frame (no keyframes: the anchor does not move).
 */
data class RelightNearField(
    /** Radius of the glowing body, image heights. */
    val coreRadius: Float,
    /** Height of the light above the nearest surface under it, image heights. */
    val height: Float,
    /** Other end of the glowing body (x / y of the light: 0..1 across the picture; may lie outside it). */
    val anchorX: Float,
    val anchorY: Float,
    /**
     * How strongly the body lights the scene right next to it, times the light's intensity (1 = the intensity alone).
     * It is applied after the renderer limits the intensity, so a bright body right next to the subject (a large
     * energy ball, the white-hot spray of sparks) or a body held a little in front of it is not compressed with the
     * light's flicker and flashes.
     */
    val strength: Float = 1f,
    /**
     * How much farther from the light a surface clearly farther back than the one under it is, image heights per unit
     * of depth (0.5 = as for the studio lights). An analysed depth map puts what lies behind the subject (a wall, the
     * sky) much farther back than the subject is thick, so the light of a small source next to the subject hardly
     * reaches it; a relief guessed from the picture itself is not a distance and keeps the studio value.
     */
    val behindScale: Float = 0.5f
)

/**
 * A single 3D virtual light source positioned in normalized image + depth space.
 *
 * [nearField] (null for every Luz 3D light the user places) turns the light into a small source close to the scene,
 * see [RelightNearField]; it is not saved with the project (particle lights are made again for every frame).
 */
data class VirtualLight3D(
    val id: String = newEdiId(),
    val name: String = "Luz 1",
    val type: RelightLightType = RelightLightType.POINT_3D,
    val targetZone: RelightTargetZone = RelightTargetZone.FULL_SCENE,
    val colorArgb: Long = 0xFFFFDFB8L,
    val x: Float = 0.32f,
    val y: Float = 0.28f,
    val z: Float = 0.82f,
    val intensity: Float = 1.25f,
    val radius: Float = 0.78f,
    val softness: Float = 0.48f,
    val enabled: Boolean = true,
    val keyframes: List<RelightLightKeyframe> = emptyList(),
    val nearField: RelightNearField? = null
) {
    fun evaluateAt(localTimeMs: Long): EvaluatedLightPose {
        if (keyframes.isEmpty()) {
            return EvaluatedLightPose(x, y, z, intensity, radius)
        }
        val sorted = keyframes
        if (sorted.size == 1 || localTimeMs <= sorted.first().timeMs) {
            val k = sorted.first()
            return EvaluatedLightPose(k.x, k.y, k.z, k.intensity, k.radius)
        }
        if (localTimeMs >= sorted.last().timeMs) {
            val k = sorted.last()
            return EvaluatedLightPose(k.x, k.y, k.z, k.intensity, k.radius)
        }
        var low = 0
        var high = sorted.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val mt = sorted[mid].timeMs
            when {
                mt == localTimeMs -> {
                    val k = sorted[mid]
                    return EvaluatedLightPose(k.x, k.y, k.z, k.intensity, k.radius)
                }
                mt < localTimeMs -> low = mid + 1
                else -> high = mid - 1
            }
        }
        val left = sorted[high]
        val right = sorted[low]
        val span = (right.timeMs - left.timeMs).coerceAtLeast(1L)
        val f = ((localTimeMs - left.timeMs).toDouble() / span.toDouble()).toFloat().coerceIn(0f, 1f)
        return EvaluatedLightPose(
            x = left.x + (right.x - left.x) * f,
            y = left.y + (right.y - left.y) * f,
            z = left.z + (right.z - left.z) * f,
            intensity = left.intensity + (right.intensity - left.intensity) * f,
            radius = left.radius + (right.radius - left.radius) * f
        )
    }

    fun hasKeyframeAt(timeMs: Long, toleranceMs: Long = KEYFRAME_TOLERANCE_MS): Boolean =
        keyframes.any { abs(it.timeMs - timeMs) <= toleranceMs }

    fun previousKeyframe(timeMs: Long, toleranceMs: Long = KEYFRAME_TOLERANCE_MS): RelightLightKeyframe? =
        keyframes.lastOrNull { it.timeMs < timeMs - toleranceMs }

    fun nextKeyframe(timeMs: Long, toleranceMs: Long = KEYFRAME_TOLERANCE_MS): RelightLightKeyframe? =
        keyframes.firstOrNull { it.timeMs > timeMs + toleranceMs }

    fun upsertKeyframe(
        timeMs: Long,
        x: Float = this.x,
        y: Float = this.y,
        z: Float = this.z,
        intensity: Float = this.intensity,
        radius: Float = this.radius,
        toleranceMs: Long = KEYFRAME_TOLERANCE_MS
    ): VirtualLight3D {
        val t = timeMs.coerceAtLeast(0L)
        val clamped = RelightLightKeyframe(
            timeMs = t,
            x = x.coerceIn(0.0f, 1.0f),
            y = y.coerceIn(0.0f, 1.0f),
            z = z.coerceIn(0.05f, 1.45f),
            intensity = intensity.coerceIn(0.0f, 2.5f),
            radius = radius.coerceIn(0.12f, 1.6f)
        )
        val idx = keyframes.indexOfFirst { abs(it.timeMs - t) <= toleranceMs }
        val updated = if (idx >= 0) {
            keyframes.toMutableList().apply {
                this[idx] = clamped.copy(timeMs = this[idx].timeMs)
            }
        } else {
            (keyframes + clamped).sortedBy { it.timeMs }
        }
        return copy(
            x = clamped.x,
            y = clamped.y,
            z = clamped.z,
            intensity = clamped.intensity,
            radius = clamped.radius,
            keyframes = updated
        )
    }

    fun removeKeyframeAt(timeMs: Long, toleranceMs: Long = KEYFRAME_TOLERANCE_MS): VirtualLight3D {
        val idx = keyframes.indexOfFirst { abs(it.timeMs - timeMs) <= toleranceMs }
        if (idx < 0) return this
        return copy(keyframes = keyframes.toMutableList().apply { removeAt(idx) })
    }

    fun clearKeyframes(): VirtualLight3D = copy(keyframes = emptyList())

    fun sliceForClip(offsetMs: Long, newDurationMs: Long): VirtualLight3D {
        if (keyframes.isEmpty()) return this
        val end = offsetMs + newDurationMs
        val inside = keyframes
            .filter { it.timeMs in offsetMs..end }
            .map { it.copy(timeMs = it.timeMs - offsetMs) }
            .toMutableList()
        if (inside.none { it.timeMs == 0L }) {
            val p = evaluateAt(offsetMs)
            inside.add(0, RelightLightKeyframe(0L, p.x, p.y, p.z, p.intensity, p.radius))
        }
        if (inside.none { it.timeMs == newDurationMs }) {
            val p = evaluateAt(end)
            inside.add(RelightLightKeyframe(newDurationMs, p.x, p.y, p.z, p.intensity, p.radius))
        }
        return copy(keyframes = inside.sortedBy { it.timeMs })
    }

    companion object {
        const val KEYFRAME_TOLERANCE_MS = 140L
    }
}

/**
 * Per-clip 3D AI Relighting state (CapCut-style virtual lighting + Depth Anything V2 3D geometry).
 * Supports both real-time preview adjustments (drag bulbs live!) and exact MP4 export.
 */
data class RelightData(
    val enabled: Boolean = true,
    val hasAiDepthMap: Boolean = false,
    val modelVariant: RelightDepthModelVariant = RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8,
    val isVideoSequence: Boolean = false,
    val depthImagePath: String? = null,
    val frameDir: String? = null,
    val frameFps: Int = 20,
    val frameCount: Int = 0,
    val startFrameIndex: Int = 0,
    val sourceTrimStartMs: Long = 0L,
    val ambientLevel: Float = 0.72f,
    val depthSplit: Float = 0.46f,
    val reliefStrength: Float = 1.05f,
    val portraitBlur: Float = 0.0f,
    val lights: List<VirtualLight3D> = RelightPreset.STUDIO_FACE.createLights()
) {
    /**
     * Depth frame closest to [sourceOffsetFromClipStartMs] (analysed frame `k` was sampled at `k / frameFps` s, so
     * the nearest one is rounded, not floored: flooring made the relief lag the picture by half a frame).
     */
    fun resolveDepthFramePath(sourceOffsetFromClipStartMs: Long): String? {
        if (!hasAiDepthMap) return null
        if (!isVideoSequence) return depthImagePath
        val dir = frameDir ?: return null
        val relIdx = nearestRelativeFrame(sourceOffsetFromClipStartMs) ?: return null
        val absIdx = (startFrameIndex + relIdx).coerceAtLeast(0)
        return "$dir/depth_${pad5(absIdx)}.png"
    }

    /** Source frame saved next to [resolveDepthFramePath] (same index, so picture and relief stay in step). */
    fun resolveSourceFramePath(sourceOffsetFromClipStartMs: Long): String? {
        if (!isVideoSequence) return null
        val dir = frameDir ?: return null
        val relIdx = nearestRelativeFrame(sourceOffsetFromClipStartMs) ?: return null
        val absIdx = (startFrameIndex + relIdx).coerceAtLeast(0)
        return "$dir/src_${pad5(absIdx)}.jpg"
    }

    /**
     * The two analysed depth frames around [sourceOffsetFromClipStartMs] and the weight of the second one, for a
     * smooth relief between analysed frames. Photos return the single depth map with weight 0. Orientation fields
     * are left at identity: fill them with [RelightDepthRequest.oriented].
     */
    fun resolveDepthRequest(sourceOffsetFromClipStartMs: Long): RelightDepthRequest? {
        if (!hasAiDepthMap) return null
        if (!isVideoSequence) {
            val path = depthImagePath ?: return null
            return RelightDepthRequest(pathA = path)
        }
        val dir = frameDir ?: return null
        if (frameCount <= 0) return null
        val fps = frameFps.coerceAtLeast(1)
        val maxRel = frameCount - 1
        val position = (sourceOffsetFromClipStartMs.coerceAtLeast(0L).toDouble() * fps / 1000.0)
            .coerceIn(0.0, maxRel.toDouble())
        val relA = position.toInt().coerceIn(0, maxRel)
        val relB = (relA + 1).coerceAtMost(maxRel)
        val blend = if (relB == relA) 0f else (position - relA).toFloat().coerceIn(0f, 1f)
        val pathA = "$dir/depth_${pad5((startFrameIndex + relA).coerceAtLeast(0))}.png"
        val pathB = "$dir/depth_${pad5((startFrameIndex + relB).coerceAtLeast(0))}.png"
        return RelightDepthRequest(pathA = pathA, pathB = pathB, blend = blend)
    }

    private fun nearestRelativeFrame(sourceOffsetFromClipStartMs: Long): Int? {
        if (frameCount <= 0) return null
        val fps = frameFps.coerceAtLeast(1).toLong()
        return ((sourceOffsetFromClipStartMs.coerceAtLeast(0L) * fps + 500L) / 1000L)
            .coerceIn(0L, (frameCount - 1).toLong())
            .toInt()
    }

    /**
     * Slices animated light keyframes when a clip is split, while keeping exact AI depth frame alignment
     * via [sourceTrimStartMs].
     */
    fun sliceForClip(outputOffsetMs: Long, newOutputDurationMs: Long): RelightData {
        return copy(
            lights = lights.map { it.sliceForClip(outputOffsetMs, newOutputDurationMs) }
        )
    }

    /**
     * Compact deterministic visual hash for caching lit preview frames when sliders/bulbs move.
     */
    fun visualSignature(localOutputTimeMs: Long): Int {
        var h = 17
        h = 31 * h + if (enabled) 1 else 0
        h = 31 * h + if (hasAiDepthMap) 1 else 0
        h = 31 * h + (ambientLevel * 100f).toInt()
        h = 31 * h + (depthSplit * 100f).toInt()
        h = 31 * h + (reliefStrength * 100f).toInt()
        h = 31 * h + (portraitBlur * 100f).toInt()
        for (l in lights) {
            if (!l.enabled) continue
            val pose = l.evaluateAt(localOutputTimeMs)
            h = 31 * h + l.type.ordinal
            h = 31 * h + l.targetZone.ordinal
            h = 31 * h + l.colorArgb.hashCode()
            h = 31 * h + (pose.x * 200f).toInt()
            h = 31 * h + (pose.y * 200f).toInt()
            h = 31 * h + (pose.z * 100f).toInt()
            h = 31 * h + (pose.intensity * 100f).toInt()
            h = 31 * h + (pose.radius * 100f).toInt()
            h = 31 * h + (l.softness * 100f).toInt()
            val near = l.nearField
            if (near != null) {
                h = 31 * h + (near.coreRadius * 1000f).toInt()
                h = 31 * h + (near.height * 1000f).toInt()
                h = 31 * h + (near.anchorX * 200f).toInt()
                h = 31 * h + (near.anchorY * 200f).toInt()
                h = 31 * h + (near.strength * 100f).toInt()
                h = 31 * h + (near.behindScale * 100f).toInt()
            }
        }
        return h
    }

    companion object {
        const val MAX_LIGHTS = 4
    }
}

/**
 * What a compositor needs to fetch the relief of one relit frame: the two analysed depth frames around the frame time
 * (the second weighted by [blend]) and the crop / flip / quarter turns that were applied to the picture, so the depth
 * is oriented exactly like the pixels it lights.
 *
 * [sourceWidth] / [sourceHeight] are the size of the frame the crop applies to (0 = unknown: the crop is then rounded
 * on the depth grid itself).
 */
data class RelightDepthRequest(
    val pathA: String,
    val pathB: String = pathA,
    val blend: Float = 0f,
    val crop: CropRectConfig = CropRectConfig(),
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val rotateQuarterTurns: Int = 0,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0
) {
    /** Whether the second frame contributes at all. */
    val isBlended: Boolean get() = pathB != pathA && blend > 0.001f

    /** Same frames with the picture's orientation. */
    fun oriented(
        crop: CropRectConfig,
        flipHorizontal: Boolean,
        flipVertical: Boolean,
        rotateQuarterTurns: Int,
        sourceWidth: Int,
        sourceHeight: Int
    ): RelightDepthRequest = copy(
        crop = crop,
        flipHorizontal = flipHorizontal,
        flipVertical = flipVertical,
        rotateQuarterTurns = ((rotateQuarterTurns % 4) + 4) % 4,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight
    )
}

data class RelightUiState(
    val selectedVariant: RelightDepthModelVariant = RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8,
    val int8Status: AiModelStatus = AiModelStatus.NotDownloaded,
    val fp16Status: AiModelStatus = AiModelStatus.NotDownloaded,
    val videoFps: Int = 20,
    val selectedLightId: String? = null,
    val showLightHandlesOnPreview: Boolean = true,
    val isAnalyzing: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val lastError: String? = null
) {
    fun statusFor(variant: RelightDepthModelVariant): AiModelStatus = when (variant) {
        RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8 -> int8Status
        RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16 -> fp16Status
    }

    fun currentModelStatus(): AiModelStatus = statusFor(selectedVariant)
}
