package com.edipro.videoeditor.model

import kotlin.math.abs

/**
 * Official OpenCV Zoo YuNet Face Detection ONNX model hosted on Hugging Face (MIT License).
 * Ultra-compact (227 KB) multi-scale anchor-free face detector (strides 8/16/32 at 640x640).
 */
enum class FaceDetectorModelVariant(
    val label: String,
    val repo: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeMb: Float,
    val minValidBytes: Long,
    val inputSize: Int
) {
    YUNET_2023MAR(
        label = "YuNet Face IA ONNX (0,23 MB)",
        repo = "opencv/face_detection_yunet",
        fileName = "face_detection_yunet_2023mar.onnx",
        downloadUrl = "https://huggingface.co/opencv/face_detection_yunet/resolve/main/face_detection_yunet_2023mar.onnx?download=true",
        expectedSizeMb = 0.23f,
        minValidBytes = 150_000L,
        inputSize = 640
    )
}

enum class ReframeSmoothness(val label: String, val emaAlpha: Float) {
    DYNAMIC("Dinâmico", 0.45f),
    BALANCED("Suave (Gimbal)", 0.22f),
    CINEMA_LOCK("Cinema Estável", 0.10f)
}

enum class ReframeFramingMode(val label: String, val targetFaceHeightRatio: Float, val verticalHeadroomBias: Float) {
    FOLLOW_FACE("Seguir Rosto", 0f, 0.04f),
    CLOSEUP_ZOOM("Zoom no Rosto", 0.28f, 0.05f),
    RULE_OF_THIRDS("Regra Terços", 0.18f, 0.10f)
}

/**
 * Tracked camera focus point at a clip-local output timestamp.
 * [focusX] and [focusY] are normalized source image coordinates in `[0..1]` (`0.5` = center).
 */
data class ReframeKeyframe(
    val localOutputTimeMs: Long,
    val focusX: Float,
    val focusY: Float,
    val zoom: Float = 1.0f,
    val faceConfidence: Float = 0f
)

data class ReframeCameraPose(
    val focusX: Float,
    val focusY: Float,
    val zoom: Float
)

/**
 * Per-clip AI Auto-Reframe camera tracking trajectory.
 * Smoothly pans and zooms to keep the tracked speaker/subject centered when converting
 * horizontal 16:9 videos into vertical 9:16 Reels/TikTok/Shorts or 1:1 / 4:5 feeds.
 */
data class AutoReframeData(
    val enabled: Boolean = true,
    val smoothness: ReframeSmoothness = ReframeSmoothness.BALANCED,
    val framingMode: ReframeFramingMode = ReframeFramingMode.FOLLOW_FACE,
    val manualZoomBoost: Float = 1.0f,
    val keyframes: List<ReframeKeyframe> = emptyList(),
    val facesDetectedFrames: Int = 0,
    val totalAnalyzedFrames: Int = 0
) {
    fun evaluateAt(localOutputTimeMs: Long): ReframeCameraPose {
        val safeBoost = manualZoomBoost.coerceIn(1.0f, 2.2f)
        if (!enabled || keyframes.isEmpty()) {
            return ReframeCameraPose(0.5f, 0.5f, safeBoost)
        }
        val t = localOutputTimeMs.coerceAtLeast(0L)
        if (keyframes.size == 1 || t <= keyframes.first().localOutputTimeMs) {
            val k = keyframes.first()
            return ReframeCameraPose(
                focusX = k.focusX.coerceIn(0f, 1f),
                focusY = k.focusY.coerceIn(0f, 1f),
                zoom = (k.zoom * safeBoost).coerceIn(1.0f, 2.5f)
            )
        }
        if (t >= keyframes.last().localOutputTimeMs) {
            val k = keyframes.last()
            return ReframeCameraPose(
                focusX = k.focusX.coerceIn(0f, 1f),
                focusY = k.focusY.coerceIn(0f, 1f),
                zoom = (k.zoom * safeBoost).coerceIn(1.0f, 2.5f)
            )
        }

        // Binary search surrounding keyframes
        var lo = 0
        var hi = keyframes.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (keyframes[mid].localOutputTimeMs <= t) lo = mid else hi = mid
        }
        val k0 = keyframes[lo]
        val k1 = keyframes[hi]
        val span = (k1.localOutputTimeMs - k0.localOutputTimeMs).coerceAtLeast(1L)
        val rawFrac = ((t - k0.localOutputTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
        // Smoothstep easing for silky virtual gimbal motion
        val s = rawFrac * rawFrac * (3f - 2f * rawFrac)

        return ReframeCameraPose(
            focusX = (k0.focusX + (k1.focusX - k0.focusX) * s).coerceIn(0f, 1f),
            focusY = (k0.focusY + (k1.focusY - k0.focusY) * s).coerceIn(0f, 1f),
            zoom = ((k0.zoom + (k1.zoom - k0.zoom) * s) * safeBoost).coerceIn(1.0f, 2.5f)
        )
    }

    fun sliceForClip(offsetMs: Long, durationMs: Long): AutoReframeData {
        if (keyframes.isEmpty()) return this
        val safeOff = offsetMs.coerceAtLeast(0L)
        val safeEnd = safeOff + durationMs.coerceAtLeast(40L)
        val startPose = evaluateAt(safeOff)
        val endPose = evaluateAt(safeEnd)
        val inside = keyframes
            .filter { it.localOutputTimeMs in (safeOff + 1L) until safeEnd }
            .map { it.copy(localOutputTimeMs = it.localOutputTimeMs - safeOff) }

        val safeBoost = manualZoomBoost.coerceIn(1.0f, 2.2f)
        val sliced = buildList {
            add(ReframeKeyframe(0L, startPose.focusX, startPose.focusY, (startPose.zoom / safeBoost).coerceIn(1f, 2.2f)))
            addAll(inside)
            if (durationMs > 40L) {
                add(ReframeKeyframe(durationMs, endPose.focusX, endPose.focusY, (endPose.zoom / safeBoost).coerceIn(1f, 2.2f)))
            }
        }
        return copy(keyframes = sliced)
    }

    fun isMeaningful(): Boolean = enabled && (keyframes.isNotEmpty() || abs(manualZoomBoost - 1f) > 0.02f)
}

data class AutoReframeUiState(
    val modelStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val smoothness: ReframeSmoothness = ReframeSmoothness.BALANCED,
    val framingMode: ReframeFramingMode = ReframeFramingMode.FOLLOW_FACE,
    val isTracking: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val lastError: String? = null
)
