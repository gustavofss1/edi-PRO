package com.edipro.videoeditor.model

import java.util.UUID

enum class MediaKind {
    VIDEO,
    IMAGE
}

enum class OverlayType {
    VIDEO,
    IMAGE,
    TEXT
}

enum class AspectRatioPreset(val label: String, val widthRatio: Int, val heightRatio: Int) {
    PORTRAIT_9_16("9:16", 9, 16),
    LANDSCAPE_16_9("16:9", 16, 9),
    SQUARE_1_1("1:1", 1, 1)
}

enum class ExportResolution(val label: String, val shortEdgePx: Int, val bitrateBps: Int) {
    HD_720("720p", 720, 6_000_000),
    FHD_1080("1080p", 1080, 12_000_000),
    UHD_4K("4K", 2160, 28_000_000);

    fun dimensionsFor(aspect: AspectRatioPreset): Pair<Int, Int> {
        val rawW: Int
        val rawH: Int
        when (aspect) {
            AspectRatioPreset.PORTRAIT_9_16 -> {
                rawW = shortEdgePx
                rawH = (shortEdgePx * 16) / 9
            }
            AspectRatioPreset.LANDSCAPE_16_9 -> {
                rawW = (shortEdgePx * 16) / 9
                rawH = shortEdgePx
            }
            AspectRatioPreset.SQUARE_1_1 -> {
                rawW = shortEdgePx
                rawH = shortEdgePx
            }
        }
        // Align to multiples of 16 for hardware video encoders
        val alignedW = (rawW / 16) * 16
        val alignedH = (rawH / 16) * 16
        return alignedW.coerceAtLeast(320) to alignedH.coerceAtLeast(320)
    }
}

enum class TextAlignOption(val label: String) {
    LEFT("Esq"),
    CENTER("Centro"),
    RIGHT("Dir")
}

data class TextStyleConfig(
    val text: String = "Seu texto aqui",
    val fontId: String = "montserrat",
    val textColorArgb: Long = 0xFFFFFFFF,
    val strokeColorArgb: Long = 0xFF000000,
    val strokeWidthDp: Float = 2.5f,
    val backgroundColorArgb: Long = 0x00000000,
    val fontSizeSp: Float = 28f,
    val alignment: TextAlignOption = TextAlignOption.CENTER,
    val letterSpacingSp: Float = 0.5f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val shadowEnabled: Boolean = true
)

/**
 * Video or photo clip on the top Main Track.
 */
data class MainClip(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String,
    val kind: MediaKind,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val enhancedAudioPath: String? = null,
    val aiMixAmount: Float = 1.0f,
    val aiSpeechBoost: Boolean = true,
    val thumbnailPaths: List<String> = emptyList()
) {
    val durationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(200L)
}

/**
 * Audio clip on the Audio Track.
 */
data class AudioClip(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String,
    val startMs: Long = 0L,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val enhancedAudioPath: String? = null,
    val aiMixAmount: Float = 1.0f,
    val aiSpeechBoost: Boolean = true,
    val waveformPeaks: List<Float> = emptyList()
) {
    val durationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(200L)
    val endMs: Long
        get() = startMs + durationMs
}

/**
 * An overlay item (Video, Photo, or Text) placed on a dedicated Layer Track
 * and composited on top of the main video in the preview and exported MP4.
 */
data class OverlayItem(
    val id: String = UUID.randomUUID().toString(),
    val type: OverlayType,
    val uriString: String? = null,
    val displayName: String,
    val startMs: Long,
    val sourceDurationMs: Long = 4000L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 4000L,
    val offsetX: Float = 0f, // Normalized -1.0 (left) to +1.0 (right)
    val offsetY: Float = 0f, // Normalized -1.0 (top) to +1.0 (bottom)
    val scale: Float = 1.0f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1.0f,
    val textStyle: TextStyleConfig? = null,
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val enhancedAudioPath: String? = null,
    val aiMixAmount: Float = 1.0f,
    val aiSpeechBoost: Boolean = true
) {
    val durationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(200L)
    val endMs: Long
        get() = startMs + durationMs
}

/**
 * A Layer Track created by "Nova Camada".
 * Each OverlayTrack renders as its own row in the timeline with a dedicated "+"
 * button to add Video, Photo, or Text onto that layer.
 */
data class OverlayTrack(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val items: List<OverlayItem> = emptyList(),
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val isVisible: Boolean = true
)

sealed interface SelectionTarget {
    data object None : SelectionTarget
    data class MainClipTarget(val clipId: String) : SelectionTarget
    data class AudioClipTarget(val clipId: String) : SelectionTarget
    data class OverlayItemTarget(val trackId: String, val itemId: String) : SelectionTarget
    data class TrackOnlyTarget(val trackRef: TrackReference) : SelectionTarget
}

sealed interface TrackReference {
    data object MainTrack : TrackReference
    data object AudioTrack : TrackReference
    data class LayerTrack(val trackId: String) : TrackReference
}

enum class ActiveToolTab(val label: String) {
    NONE(""),
    TRIM("Recortar"),
    AUDIO("Áudio"),
    TEXT("Texto"),
    LAYER("Camada"),
    VOLUME("Volume"),
    AI_VOICE("IA Voz")
}

sealed interface AiModelStatus {
    data object NotDownloaded : AiModelStatus
    data class Downloading(val progress: Float, val downloadedMb: Float, val totalMb: Float) : AiModelStatus
    data object Ready : AiModelStatus
    data class Error(val message: String) : AiModelStatus
}

data class AiVoiceUiState(
    val modelStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val isProcessing: Boolean = false,
    val processingProgress: Float = 0f,
    val processingStage: String = "",
    val mixAmount: Float = 0.90f,
    val speechBoost: Boolean = true,
    val previewingEnhanced: Boolean = false,
    val lastError: String? = null,
    val lastSuccessMessage: String? = null
)

data class ExportUiState(
    val isExporting: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val exportedFilePath: String? = null,
    val exportedUriString: String? = null,
    val errorMessage: String? = null
)

data class ProjectState(
    val projectName: String = "Novo Projeto",
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.PORTRAIT_9_16,
    val exportResolution: ExportResolution = ExportResolution.FHD_1080,
    val mainClips: List<MainClip> = emptyList(),
    val audioClips: List<AudioClip> = emptyList(),
    val overlayTracks: List<OverlayTrack> = listOf(
        OverlayTrack(id = "layer-default-1", name = "Camada 1")
    ),
    val masterVolume: VolumeAutomation = VolumeAutomation(),
    val mainTrackVolume: VolumeAutomation = VolumeAutomation(),
    val audioTrackVolume: VolumeAutomation = VolumeAutomation(),
    val playheadMs: Long = 0L,
    val isPlaying: Boolean = false,
    val zoomPxPerSec: Float = 68f,
    val selection: SelectionTarget = SelectionTarget.None,
    val activeTool: ActiveToolTab = ActiveToolTab.NONE,
    val activeVolumeScope: VolumeScope = VolumeScope.OBJECT,
    val pendingLayerTrackIdForAdd: String? = null
) {
    /**
     * Computes the sequential start times of clips on the Main Track.
     */
    fun mainClipStartMs(clipId: String): Long {
        var cursor = 0L
        for (clip in mainClips) {
            if (clip.id == clipId) return cursor
            cursor += clip.durationMs
        }
        return 0L
    }

    fun mainTrackDurationMs(): Long = mainClips.sumOf { it.durationMs }

    fun totalDurationMs(): Long {
        val mainEnd = mainTrackDurationMs()
        val audioEnd = audioClips.maxOfOrNull { it.endMs } ?: 0L
        val layerEnd = overlayTracks.flatMap { it.items }.maxOfOrNull { it.endMs } ?: 0L
        return maxOf(mainEnd, audioEnd, layerEnd, 0L)
    }

    fun activeMainClipAt(timeMs: Long): Pair<MainClip, Long>? {
        var cursor = 0L
        for (clip in mainClips) {
            val end = cursor + clip.durationMs
            if (timeMs in cursor until end || (clip == mainClips.lastOrNull() && timeMs == end && end > 0L)) {
                return clip to cursor
            }
            cursor = end
        }
        return null
    }

    fun activeOverlaysAt(timeMs: Long): List<Pair<OverlayTrack, OverlayItem>> {
        val result = mutableListOf<Pair<OverlayTrack, OverlayItem>>()
        for (track in overlayTracks) {
            if (!track.isVisible) continue
            for (item in track.items) {
                if (timeMs in item.startMs until item.endMs) {
                    result.add(track to item)
                }
            }
        }
        return result
    }

    fun selectedOverlayItem(): Pair<OverlayTrack, OverlayItem>? {
        val target = selection as? SelectionTarget.OverlayItemTarget ?: return null
        val track = overlayTracks.firstOrNull { it.id == target.trackId } ?: return null
        val item = track.items.firstOrNull { it.id == target.itemId } ?: return null
        return track to item
    }

    fun selectedMainClip(): MainClip? {
        val target = selection as? SelectionTarget.MainClipTarget ?: return null
        return mainClips.firstOrNull { it.id == target.clipId }
    }

    fun selectedAudioClip(): AudioClip? {
        val target = selection as? SelectionTarget.AudioClipTarget ?: return null
        return audioClips.firstOrNull { it.id == target.clipId }
    }
}
