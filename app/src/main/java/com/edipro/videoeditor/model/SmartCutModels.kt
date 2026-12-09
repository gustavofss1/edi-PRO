package com.edipro.videoeditor.model

/**
 * Downloadable Hugging Face Silero VAD v5 ONNX neural Voice Activity Detection model (MIT License).
 * Tiny (~2.24 MB) and ultra-fast (~140x real-time on mobile CPU) for accurate speech vs silence segmentation.
 */
enum class SileroVadModelVariant(
    val label: String,
    val repo: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeMb: Float,
    val minValidBytes: Long
) {
    SILERO_VAD_V5(
        label = "Silero VAD v5 ONNX (2,2 MB)",
        repo = "onnx-community/silero-vad",
        fileName = "silero_vad_v5.onnx",
        downloadUrl = "https://huggingface.co/onnx-community/silero-vad/resolve/main/onnx/model.onnx?download=true",
        expectedSizeMb = 2.24f,
        minValidBytes = 1_500_000L
    )
}

enum class SmartCutMode(val label: String) {
    SILENCE_CUT("Cortar Silêncios"),
    BEAT_SYNC("Batidas / Ritmo")
}

enum class BeatDensityMode(val label: String) {
    STRONG_BEATS("Batidas Fortes"),
    ALL_BEATS("Todas (Rápido)")
}

/**
 * A kept speech range in source media milliseconds relative to the clip's `trimStartMs`.
 */
data class SpeechInterval(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class SilenceAnalysisResult(
    val targetId: String,
    val keepIntervals: List<SpeechInterval>,
    val silenceCount: Int,
    val removedDurationMs: Long,
    val totalSourceDurationMs: Long
)

data class BeatAnalysisResult(
    val targetId: String,
    val estimatedBpm: Int,
    val timelineBeatsMs: List<Long>
)

data class SmartCutUiState(
    val mode: SmartCutMode = SmartCutMode.SILENCE_CUT,
    val vadModelStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val speechThreshold: Float = 0.45f,
    val minSilenceMs: Long = 500L,
    val paddingMs: Long = 120L,
    val beatDensity: BeatDensityMode = BeatDensityMode.STRONG_BEATS,
    val isAnalyzing: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val lastSilenceResult: SilenceAnalysisResult? = null,
    val lastBeatResult: BeatAnalysisResult? = null,
    val lastError: String? = null
)
