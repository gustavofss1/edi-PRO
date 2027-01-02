package com.edipro.videoeditor.model

import com.edipro.videoeditor.platform.currentEpochMs
import com.edipro.videoeditor.platform.newEdiId
import com.edipro.videoeditor.platform.pad5

import kotlin.math.roundToLong


enum class MediaKind {
    VIDEO,
    IMAGE
}

enum class OverlayType {
    VIDEO,
    IMAGE,
    TEXT,

    /**
     * Particle emitter (smoke, fire, lightning, ...). It has no media ([OverlayItem.uriString] is null);
     * its look lives in [OverlayItem.particles]. Builds older than this value read it back as TEXT.
     */
    PARTICLES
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
    val shadowEnabled: Boolean = true,
    /** Neon glow around the letters; alpha 0 = no glow (alpha is the glow strength). */
    val glowColorArgb: Long = 0x00000000
)

enum class VoiceEffectType(val label: String, val subtitle: String) {
    NONE("Normal", "Voz original"),
    CHIPMUNK("Esquilo", "Fininho e agudo"),
    GIANT("Gigante", "Grosso e grave"),
    ROBOT("Robô", "Metálico robótico"),
    ECHO("Eco", "Eco de ambiente")
}

enum class ScNetModelVariant(
    val label: String,
    val shortLabel: String,
    val repo: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeMb: Float,
    val minValidBytes: Long,
    val chunkSamples: Int,
    val paddedSegmentSamples: Int,
    val stftFrames: Int,
    val isInterleavedReImOutput: Boolean,
    val estimatedPeakRamMb: Int
) {
    SCNET_MOBILE_2_75S(
        label = "SCNet Celular 2.75s — starrytong (Recomendado)",
        shortLabel = "SCNet Celular (45 MB)",
        repo = "t4t2k1m/yt-precount-scnet-tran-onnx",
        fileName = "scnet_tran_2_75s.onnx",
        downloadUrl = "https://huggingface.co/t4t2k1m/yt-precount-scnet-tran-onnx/resolve/main/scnet-tran-core-2.75s-v1.onnx?download=true",
        expectedSizeMb = 45.0f,
        minValidBytes = 38L * 1024L * 1024L,
        chunkSamples = 121_275, // 2.75s @ 44.1 kHz
        paddedSegmentSamples = 121_856, // 119 * 1024 -> 120 centered frames
        stftFrames = 120,
        isInterleavedReImOutput = true, // [8, 2049, 120, 2]
        estimatedPeakRamMb = 560
    ),
    SCNET(
        label = "SCNet 11s — starrytong (Padrão)",
        shortLabel = "SCNet 11s (13 MB)",
        repo = "audiojs/scnet",
        fileName = "scnet.int8.onnx",
        downloadUrl = "https://huggingface.co/audiojs/scnet/resolve/main/scnet.int8.onnx?download=true",
        expectedSizeMb = 12.9f,
        minValidBytes = 10L * 1024L * 1024L,
        chunkSamples = 485_100, // 11.0s @ 44.1 kHz
        paddedSegmentSamples = 486_400, // 475 * 1024 -> 476 centered frames
        stftFrames = 476,
        isInterleavedReImOutput = false, // [1, 16, 2049, 476]
        estimatedPeakRamMb = 1210
    ),
    SCNET_LARGE(
        label = "SCNet-Large 11s — starrytong (12GB+ RAM)",
        shortLabel = "SCNet-Large (45 MB)",
        repo = "audiojs/scnet-large",
        fileName = "scnet-large.int8.onnx",
        downloadUrl = "https://huggingface.co/audiojs/scnet-large/resolve/main/scnet-large.int8.onnx?download=true",
        expectedSizeMb = 45.1f,
        minValidBytes = 35L * 1024L * 1024L,
        chunkSamples = 485_100,
        paddedSegmentSamples = 486_400,
        stftFrames = 476,
        isInterleavedReImOutput = false,
        estimatedPeakRamMb = 3300
    );

    val stepSamples: Int
        get() = chunkSamples / 2
}

enum class StemKind(val label: String) {
    VOCALS("Vocal"),
    DRUMS("Bateria"),
    BASS("Baixo"),
    OTHER("Outros")
}

data class SeparatedStem(
    val kind: StemKind,
    val wavPath: String,
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val isSolo: Boolean = false
)

/**
 * Holds the 4 separated SCNet stems (Vocal, Bateria, Baixo, Outros) attached to a clip,
 * each with its own keyframe-capable VolumeAutomation envelope.
 * [keepOriginalAudio] = false -> the 4 stems replace the clip's audio.
 * [keepOriginalAudio] = true  -> keeps the clip's original audio AND adds these 4 stems.
 */
data class StemSeparationData(
    val modelVariant: ScNetModelVariant,
    val keepOriginalAudio: Boolean = false,
    val vocals: SeparatedStem,
    val drums: SeparatedStem,
    val bass: SeparatedStem,
    val other: SeparatedStem
) {
    fun allStems(): List<SeparatedStem> = listOf(vocals, drums, bass, other)

    fun stem(kind: StemKind): SeparatedStem = when (kind) {
        StemKind.VOCALS -> vocals
        StemKind.DRUMS -> drums
        StemKind.BASS -> bass
        StemKind.OTHER -> other
    }

    fun updateStem(kind: StemKind, transform: (SeparatedStem) -> SeparatedStem): StemSeparationData =
        when (kind) {
            StemKind.VOCALS -> copy(vocals = transform(vocals))
            StemKind.DRUMS -> copy(drums = transform(drums))
            StemKind.BASS -> copy(bass = transform(bass))
            StemKind.OTHER -> copy(other = transform(other))
        }

    fun effectiveStemGain(kind: StemKind, localTimeMs: Long): Float {
        val anySolo = allStems().any { it.isSolo }
        val target = stem(kind)
        if (anySolo && !target.isSolo) return 0f
        return target.volumeAutomation.evaluateGain(localTimeMs)
    }

    fun sliceForClip(offsetMs: Long, durationMs: Long): StemSeparationData = copy(
        vocals = vocals.copy(volumeAutomation = vocals.volumeAutomation.sliceForClip(offsetMs, durationMs)),
        drums = drums.copy(volumeAutomation = drums.volumeAutomation.sliceForClip(offsetMs, durationMs)),
        bass = bass.copy(volumeAutomation = bass.volumeAutomation.sliceForClip(offsetMs, durationMs)),
        other = other.copy(volumeAutomation = other.volumeAutomation.sliceForClip(offsetMs, durationMs))
    )
}

enum class BgRemovalModelVariant(
    val label: String,
    val shortLabel: String,
    val repo: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeMb: Float,
    val minValidBytes: Long,
    val inputSize: Int,
    val useImageNetNorm: Boolean,
    val applySigmoid: Boolean
) {
    RMBG_1_4(
        label = "BRIA RMBG-1.4 (Rápido • 1024px)",
        shortLabel = "RMBG-1.4 (42 MB)",
        repo = "briaai/RMBG-1.4",
        fileName = "rmbg_1_4_quantized.onnx",
        downloadUrl = "https://huggingface.co/briaai/RMBG-1.4/resolve/main/onnx/model_quantized.onnx?download=true",
        expectedSizeMb = 42.3f,
        minValidBytes = 30L * 1024L * 1024L,
        inputSize = 1024,
        useImageNetNorm = false,
        applySigmoid = false
    ),
    BIREFNET_LITE(
        label = "BiRefNet-Lite (Máx. Detalhe • MIT)",
        shortLabel = "BiRefNet-Lite (94 MB)",
        repo = "shozebDev/birefnet-lite-512-onnx",
        fileName = "birefnet_lite_512_fp16.onnx",
        downloadUrl = "https://huggingface.co/shozebDev/birefnet-lite-512-onnx/resolve/main/onnx/model_fp16.onnx?download=true",
        expectedSizeMb = 93.9f,
        minValidBytes = 75L * 1024L * 1024L,
        inputSize = 512,
        useImageNetNorm = true,
        applySigmoid = true
    )
}

enum class CutoutBackgroundMode(val label: String) {
    TRANSPARENT("Transparente"),
    CUSTOM_IMAGE("Cenário (Foto)"),
    SOLID_COLOR("Chroma / Cor"),
    BLUR("Desfocar")
}

/**
 * Stores AI-generated foreground cutout (person + objects held in hands)
 * for either a single Photo or a Video frame sequence.
 */
data class BackgroundCutoutData(
    val modelVariant: BgRemovalModelVariant,
    val isVideoSequence: Boolean,
    val cutoutImagePath: String? = null,
    val blurredImagePath: String? = null,
    val frameDir: String? = null,
    val frameFps: Int = 12,
    val frameCount: Int = 0,
    val sourceTrimStartMs: Long = 0L,
    val bgMode: CutoutBackgroundMode = CutoutBackgroundMode.TRANSPARENT,
    val bgColorArgb: Long = 0xFF00D148L, // Studio Chroma Green default when switching to Solid Color
    val bgImageUriString: String? = null,
    val edgeSoftness: Float = 0.25f,
    val frameExt: String = "webp"
) {
    fun resolveCutoutFramePath(localClipTimeMs: Long): String? {
        if (!isVideoSequence) return cutoutImagePath
        val dir = frameDir ?: return null
        if (frameCount <= 0) return null
        val frameIdx = ((localClipTimeMs.coerceAtLeast(0L) * frameFps) / 1000L)
            .toInt()
            .coerceIn(0, frameCount - 1)
        val ext = frameExt.ifBlank { "webp" }
        return "$dir/cutout_${pad5(frameIdx)}.$ext"
    }

    fun resolveBlurredFramePath(localClipTimeMs: Long): String? {
        if (!isVideoSequence) return blurredImagePath
        val dir = frameDir ?: return null
        if (frameCount <= 0) return null
        val frameIdx = ((localClipTimeMs.coerceAtLeast(0L) * frameFps) / 1000L)
            .toInt()
            .coerceIn(0, frameCount - 1)
        return "$dir/blur_${pad5(frameIdx)}.jpg"
    }
}

enum class RifeModelVariant(
    val label: String,
    val shortLabel: String,
    val repo: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeMb: Float,
    val minValidBytes: Long,
    val padAlign: Int,
    val supportsArbitraryTimestep: Boolean
) {
    RIFE_V417_LITE(
        label = "RIFE v4.17 Lite (Tempo Livre • Rápido)",
        shortLabel = "RIFE 4.17 Lite (11 MB)",
        repo = "archgod94/tellcue-models",
        fileName = "rife_v417_lite.onnx",
        downloadUrl = "https://huggingface.co/archgod94/tellcue-models/resolve/main/rife-v4.17-lite.onnx?download=true",
        expectedSizeMb = 10.6f,
        minValidBytes = 8L * 1024L * 1024L,
        padAlign = 32,
        supportsArbitraryTimestep = true
    ),
    RIFE_V426_FULL(
        label = "RIFE v4.26 Full (Máx. Fluidez • MIT)",
        shortLabel = "RIFE 4.26 Full (23 MB)",
        repo = "Gaurox/frameshift-models",
        fileName = "rife_v426_x2.onnx",
        downloadUrl = "https://huggingface.co/Gaurox/frameshift-models/resolve/main/rife/rife_v426_x2.onnx?download=true",
        expectedSizeMb = 22.8f,
        minValidBytes = 18L * 1024L * 1024L,
        padAlign = 64,
        supportsArbitraryTimestep = false
    )
}

/**
 * Cached AI-interpolated video frame sequence synthesized by RIFE ONNX
 * for ultra-smooth slow motion and speed ramps.
 */
data class RifeInterpolationData(
    val modelVariant: RifeModelVariant,
    val frameDir: String,
    val outputFps: Int,
    val frameCount: Int,
    val outputDurationMs: Long,
    val startFrameIndex: Int = 0,
    /**
     * True when the frames were generated for a REVERSED clip, with its playback-order speed curve
     * mirrored into source order. The frames still run forwards through the source, but their spacing
     * puts the interpolated ones where the reversed clip plays slowly; the clip plays them backwards.
     * See ReversePlaybackMath.rifeLookupMs.
     */
    val mirroredForReverse: Boolean = false
) {
    fun resolveFramePath(localOutputTimeMs: Long): String? {
        if (frameCount <= 0) return null
        val t = localOutputTimeMs.coerceAtLeast(0L)
        val relIdx = if (outputDurationMs > 0L) {
            ((t * frameCount) / outputDurationMs).toInt().coerceIn(0, frameCount - 1)
        } else {
            ((t * outputFps) / 1000L).toInt().coerceIn(0, frameCount - 1)
        }
        val absIdx = (startFrameIndex + relIdx).coerceAtLeast(0)
        return "$frameDir/rife_${pad5(absIdx)}.jpg"
    }

    /**
     * Slices this RIFE sequence to a sub-range [offsetOutputMs .. offsetOutputMs + sliceOutputDurationMs]
     * so splitting a RIFE-interpolated clip keeps exact frame continuity without replaying from frame 0.
     */
    fun sliceForOutputRange(offsetOutputMs: Long, sliceOutputDurationMs: Long): RifeInterpolationData? {
        if (frameCount <= 0 || outputDurationMs <= 0L || sliceOutputDurationMs <= 0L) return null
        val startFrac = (offsetOutputMs.coerceAtLeast(0L).toDouble() / outputDurationMs.toDouble()).coerceIn(0.0, 1.0)
        val endFrac = ((offsetOutputMs + sliceOutputDurationMs).coerceAtLeast(0L).toDouble() / outputDurationMs.toDouble()).coerceIn(startFrac, 1.0)
        val relStart = (startFrac * frameCount).toInt().coerceIn(0, frameCount - 1)
        val relEndExclusive = (endFrac * frameCount).toInt().coerceIn(relStart + 1, frameCount)
        val newCount = (relEndExclusive - relStart).coerceAtLeast(1)
        return copy(
            startFrameIndex = startFrameIndex + relStart,
            frameCount = newCount,
            outputDurationMs = sliceOutputDurationMs.coerceAtLeast(40L)
        )
    }
}

/**
 * Video or photo clip on the top Main Track.
 */
data class MainClip(
    val id: String = newEdiId(),
    val uriString: String,
    val displayName: String,
    val kind: MediaKind,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val speedAutomation: SpeedAutomation = SpeedAutomation(),
    val reversed: Boolean = false,
    val audioFadeInMs: Long = 0L,
    val audioFadeOutMs: Long = 0L,
    val videoFadeInMs: Long = 0L,
    val videoFadeOutMs: Long = 0L,
    val rifeFrames: RifeInterpolationData? = null,
    val enhancedAudioPath: String? = null,
    val aiMixAmount: Float = 1.0f,
    val aiSpeechBoost: Boolean = true,
    val voiceEffect: VoiceEffectType = VoiceEffectType.NONE,
    val voiceEffectIntensity: Float = 0.85f,
    val voiceEffectAudioPath: String? = null,
    val stems: StemSeparationData? = null,
    val cutout: BackgroundCutoutData? = null,
    val relight: RelightData? = null,
    val enhance: VideoEnhanceData? = null,
    val reframe: AutoReframeData? = null,
    val transitionOut: ClipTransition? = null,
    val videoEffect: VideoEffectConfig = VideoEffectConfig(),
    val mask: MaskConfig = MaskConfig(),
    val chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
    val transform: ClipTransformData = ClipTransformData(),
    val colorManagement: ColorManagementConfig = ColorManagementConfig(),
    val thumbnailPaths: List<String> = emptyList()
) {
    val rawTrimDurationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(40L)

    val durationMs: Long
        get() = if (kind == MediaKind.VIDEO) {
            speedAutomation.computeOutputDurationMs(rawTrimDurationMs)
        } else {
            rawTrimDurationMs
        }

    fun evaluateTransformAt(localTimeMs: Long): EvaluatedTransform =
        transform.evaluateAt(localTimeMs)
}

/**
 * Audio clip on the Audio Track.
 */
data class AudioClip(
    val id: String = newEdiId(),
    val uriString: String,
    val displayName: String,
    val startMs: Long = 0L,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val volumeAutomation: VolumeAutomation = VolumeAutomation(),
    val audioFadeInMs: Long = 0L,
    val audioFadeOutMs: Long = 0L,
    val enhancedAudioPath: String? = null,
    val aiMixAmount: Float = 1.0f,
    val aiSpeechBoost: Boolean = true,
    val voiceEffect: VoiceEffectType = VoiceEffectType.NONE,
    val voiceEffectIntensity: Float = 0.85f,
    val voiceEffectAudioPath: String? = null,
    val stems: StemSeparationData? = null,
    val waveformPeaks: List<Float> = emptyList()
) {
    val durationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(40L)
    val endMs: Long
        get() = startMs + durationMs
}

/**
 * An overlay item (Video, Photo, or Text) placed on a dedicated Layer Track
 * and composited on top of the main video in the preview and exported MP4.
 */
data class OverlayItem(
    val id: String = newEdiId(),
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
    val speedAutomation: SpeedAutomation = SpeedAutomation(),
    val reversed: Boolean = false,
    val audioFadeInMs: Long = 0L,
    val audioFadeOutMs: Long = 0L,
    val videoFadeInMs: Long = 0L,
    val videoFadeOutMs: Long = 0L,
    val rifeFrames: RifeInterpolationData? = null,
    val enhancedAudioPath: String? = null,
    val aiMixAmount: Float = 1.0f,
    val aiSpeechBoost: Boolean = true,
    val voiceEffect: VoiceEffectType = VoiceEffectType.NONE,
    val voiceEffectIntensity: Float = 0.85f,
    val voiceEffectAudioPath: String? = null,
    val stems: StemSeparationData? = null,
    val cutout: BackgroundCutoutData? = null,
    val relight: RelightData? = null,
    val enhance: VideoEnhanceData? = null,
    val animation: OverlayAnimationConfig = OverlayAnimationConfig(),
    val videoEffect: VideoEffectConfig = VideoEffectConfig(),
    val mask: MaskConfig = MaskConfig(),
    val blendMode: BlendModeType = BlendModeType.NORMAL,
    val chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
    val transform: ClipTransformData = ClipTransformData(),
    val colorManagement: ColorManagementConfig = ColorManagementConfig(),
    /** Emitter settings of a [OverlayType.PARTICLES] item (null for every other type). */
    val particles: ParticleEmitterConfig? = null
) {
    val rawTrimDurationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(40L)

    val durationMs: Long
        get() = if (type == OverlayType.VIDEO) {
            speedAutomation.computeOutputDurationMs(rawTrimDurationMs)
        } else {
            rawTrimDurationMs
        }

    val endMs: Long
        get() = startMs + durationMs

    fun resolvedTransform(): ClipTransformData =
        if (!transform.isActive()) {
            transform.copy(
                baseOffsetX = offsetX,
                baseOffsetY = offsetY,
                baseScale = scale,
                baseRotationDeg = rotationDeg,
                baseOpacity = opacity
            )
        } else {
            transform
        }

    fun evaluateTransformAt(localTimeMs: Long): EvaluatedTransform {
        if (!transform.isActive()) {
            return EvaluatedTransform(
                offsetX = offsetX,
                offsetY = offsetY,
                scale = scale,
                rotationDeg = rotationDeg,
                opacity = opacity
            )
        }
        return transform.evaluateAt(localTimeMs)
    }
}

/**
 * A Layer Track created by "Nova Camada".
 * Each OverlayTrack renders as its own row in the timeline with a dedicated "+"
 * button to add Video, Photo, or Text onto that layer.
 */
data class OverlayTrack(
    val id: String = newEdiId(),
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
    TRANSFORM("Transformar"),
    CANVAS_BG("Fundo Tela"),
    TRANSITION("Transição"),
    SMART_CUT("Corte IA"),
    SPEED("Velocidade"),
    FPS_BOOST("FPS IA"),
    AUDIO("Áudio"),
    TEXT("Texto"),
    ANIMATION("Animação"),
    CAPTIONS("Legendas"),
    LAYER("Camada"),
    EFFECTS("Efeitos"),
    PARTICLES("Partículas"),
    MASK("Máscara"),
    BLEND("Mesclar"),
    CHROMA_KEY("Chroma Key"),
    BG_REMOVE("Fundo IA"),
    RELIGHT("Luz 3D IA"),
    ENHANCE("Qualidade"),
    REFRAME("Enquadrar"),
    VOLUME("Volume"),
    VOICE_FX("Voz FX"),
    STEMS("4 Faixas"),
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

data class VoiceFxUiState(
    val selectedEffect: VoiceEffectType = VoiceEffectType.NONE,
    val intensity: Float = 0.85f,
    val isProcessing: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val lastError: String? = null
)

data class StemSeparationUiState(
    val selectedVariant: ScNetModelVariant = ScNetModelVariant.SCNET_MOBILE_2_75S,
    val scnetMobileStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val scnetStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val scnetLargeStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val keepOriginalOption: Boolean = false,
    val gentleMobileMode: Boolean = true,
    val selectedStemForKeyframes: StemKind = StemKind.VOCALS,
    val isSeparating: Boolean = false,
    val separationProgress: Float = 0f,
    val separationStage: String = "",
    val lastError: String? = null
) {
    fun statusFor(variant: ScNetModelVariant): AiModelStatus = when (variant) {
        ScNetModelVariant.SCNET_MOBILE_2_75S -> scnetMobileStatus
        ScNetModelVariant.SCNET -> scnetStatus
        ScNetModelVariant.SCNET_LARGE -> scnetLargeStatus
    }

    fun currentModelStatus(): AiModelStatus = statusFor(selectedVariant)
}

data class BgRemovalUiState(
    val selectedVariant: BgRemovalModelVariant = BgRemovalModelVariant.RMBG_1_4,
    val rmbgStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val birefnetStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val videoFps: Int = 24,
    val edgeSoftness: Float = 0.25f,
    val isProcessing: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val lastError: String? = null
) {
    fun currentModelStatus(): AiModelStatus = when (selectedVariant) {
        BgRemovalModelVariant.RMBG_1_4 -> rmbgStatus
        BgRemovalModelVariant.BIREFNET_LITE -> birefnetStatus
    }
}

data class SpeedUiState(
    val selectedRifeVariant: RifeModelVariant = RifeModelVariant.RIFE_V417_LITE,
    val rifeLiteStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val rifeFullStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val targetFps: Int = 30,
    val fpsBoostTargetFps: Int = 60,
    val isInterpolating: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val lastError: String? = null
) {
    fun currentModelStatus(): AiModelStatus = when (selectedRifeVariant) {
        RifeModelVariant.RIFE_V417_LITE -> rifeLiteStatus
        RifeModelVariant.RIFE_V426_FULL -> rifeFullStatus
    }
}

data class ExportUiState(
    val isExporting: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val exportedFilePath: String? = null,
    val exportedUriString: String? = null,
    val errorMessage: String? = null
)

data class SavedProjectSummary(
    val projectId: String,
    val projectName: String,
    val aspectRatio: AspectRatioPreset,
    val exportResolution: ExportResolution,
    val durationMs: Long,
    val clipCount: Int,
    val layerCount: Int,
    val coverThumbPath: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class ProjectState(
    val projectId: String = newEdiId(),
    val projectName: String = "Novo Projeto",
    val createdAtMs: Long = currentEpochMs(),
    val updatedAtMs: Long = currentEpochMs(),
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.PORTRAIT_9_16,
    val exportResolution: ExportResolution = ExportResolution.FHD_1080,
    /** Export frame rate (24/25/30/50/60); 0 = automatic, see [ExportOptionsMath.resolveExportFps]. */
    val exportFps: Int = 0,
    val mainClips: List<MainClip> = emptyList(),
    val audioClips: List<AudioClip> = emptyList(),
    val overlayTracks: List<OverlayTrack> = listOf(
        OverlayTrack(id = "layer-default-1", name = "Camada 1")
    ),
    val masterVolume: VolumeAutomation = VolumeAutomation(),
    val mainTrackVolume: VolumeAutomation = VolumeAutomation(),
    val audioTrackVolume: VolumeAutomation = VolumeAutomation(),
    val projectSpeed: SpeedAutomation = SpeedAutomation(),
    val canvasBackground: CanvasBackgroundConfig = CanvasBackgroundConfig(),
    val beatMarkersMs: List<Long> = emptyList(),
    val playheadMs: Long = 0L,
    val isPlaying: Boolean = false,
    val zoomPxPerSec: Float = 68f,
    val selection: SelectionTarget = SelectionTarget.None,
    val activeTool: ActiveToolTab = ActiveToolTab.NONE,
    val activeVolumeScope: VolumeScope = VolumeScope.OBJECT,
    val activeSpeedScope: SpeedScope = SpeedScope.OBJECT,
    val pendingLayerTrackIdForAdd: String? = null
) {
    /**
     * Exact output timeline duration of a video [clip] starting at [clipStartMs],
     * factoring in both the clip's own [SpeedAutomation] and the global [projectSpeed].
     */
    fun effectiveDurationMs(clip: MainClip, clipStartMs: Long = 0L): Long {
        if (clip.kind != MediaKind.VIDEO) return clip.rawTrimDurationMs
        if (projectSpeed.isIdentity()) return clip.durationMs
        if (projectSpeed.keyframes.isEmpty()) {
            return clip.speedAutomation.computeOutputDurationMs(clip.rawTrimDurationMs, projectSpeed.baseSpeed)
        }
        return computeCompositeOutputDurationMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs)
    }

    /**
     * Exact output timeline duration of an [OverlayItem], factoring in both clip and project speed for VIDEO overlays.
     */
    fun effectiveDurationMs(item: OverlayItem): Long {
        if (item.type != OverlayType.VIDEO) return item.rawTrimDurationMs
        if (projectSpeed.isIdentity()) return item.durationMs
        if (projectSpeed.keyframes.isEmpty()) {
            return item.speedAutomation.computeOutputDurationMs(item.rawTrimDurationMs, projectSpeed.baseSpeed)
        }
        return computeCompositeOutputDurationMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs)
    }

    fun effectiveEndMs(item: OverlayItem): Long = item.startMs + effectiveDurationMs(item)

    /**
     * Maps a timeline output offset [localOutputMs] (relative to [clipStartMs]) back to the exact
     * source media offset (in ms, relative to clip.trimStartMs), inverting both clip speed and [projectSpeed].
     */
    fun mapOutputToSourceOffsetMs(
        clipSpeed: SpeedAutomation,
        rawSourceDurationMs: Long,
        clipStartMs: Long,
        localOutputMs: Long
    ): Long {
        val safeSrc = rawSourceDurationMs.coerceAtLeast(40L)
        val safeOut = localOutputMs.coerceAtLeast(0L)
        if (projectSpeed.isIdentity()) {
            return clipSpeed.mapOutputToSourceMs(safeOut, safeSrc, 1.0f)
        }
        if (projectSpeed.keyframes.isEmpty()) {
            return clipSpeed.mapOutputToSourceMs(safeOut, safeSrc, projectSpeed.baseSpeed)
        }
        val steps = 120
        val stepSrc = safeSrc.toDouble() / steps.toDouble()
        var accOut = 0.0
        for (i in 0 until steps) {
            val midSrc = ((i + 0.5) * stepSrc).toLong()
            val cSpeed = clipSpeed.evaluateSpeedAtSource(midSrc)
            val pSpeed = projectSpeed.evaluateSpeedAtSource(clipStartMs + accOut.toLong())
            val s = (cSpeed * pSpeed).coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
            val segOut = stepSrc / s.toDouble()
            if (accOut + segOut >= safeOut) {
                val frac = ((safeOut - accOut) / segOut).coerceIn(0.0, 1.0)
                return ((i + frac) * stepSrc).roundToLong().coerceIn(0L, safeSrc)
            }
            accOut += segOut
        }
        return safeSrc
    }

    fun evaluateCompositeSpeedAtOutput(
        clipSpeed: SpeedAutomation,
        rawSourceDurationMs: Long,
        clipStartMs: Long,
        localOutputMs: Long
    ): Float {
        val srcOffset = mapOutputToSourceOffsetMs(clipSpeed, rawSourceDurationMs, clipStartMs, localOutputMs)
        val cSpeed = clipSpeed.evaluateSpeedAtSource(srcOffset)
        val pSpeed = projectSpeed.evaluateSpeedAtSource(clipStartMs + localOutputMs.coerceAtLeast(0L))
        return (cSpeed * pSpeed).coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
    }

    private fun computeCompositeOutputDurationMs(
        clipSpeed: SpeedAutomation,
        rawSourceDurationMs: Long,
        clipStartMs: Long
    ): Long {
        val safeSrc = rawSourceDurationMs.coerceAtLeast(40L)
        val steps = 120
        val stepSrc = safeSrc.toDouble() / steps.toDouble()
        var accOut = 0.0
        for (i in 0 until steps) {
            val midSrc = ((i + 0.5) * stepSrc).toLong()
            val cSpeed = clipSpeed.evaluateSpeedAtSource(midSrc)
            val pSpeed = projectSpeed.evaluateSpeedAtSource(clipStartMs + accOut.toLong())
            val s = (cSpeed * pSpeed).coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
            accOut += stepSrc / s.toDouble()
        }
        return (accOut).roundToLong().coerceAtLeast(40L)
    }

    /**
     * Computes the sequential start times of clips on the Main Track.
     */
    fun mainClipStartMs(clipId: String): Long {
        var cursor = 0L
        for (clip in mainClips) {
            if (clip.id == clipId) return cursor
            cursor += effectiveDurationMs(clip, cursor)
        }
        return 0L
    }

    fun mainTrackDurationMs(): Long {
        var cursor = 0L
        for (clip in mainClips) {
            cursor += effectiveDurationMs(clip, cursor)
        }
        return cursor
    }

    fun totalDurationMs(): Long {
        val mainEnd = mainTrackDurationMs()
        val audioEnd = audioClips.maxOfOrNull { it.endMs } ?: 0L
        val layerEnd = overlayTracks.flatMap { it.items }.maxOfOrNull { effectiveEndMs(it) } ?: 0L
        return maxOf(mainEnd, audioEnd, layerEnd, 0L)
    }

    fun activeMainClipAt(timeMs: Long): Pair<MainClip, Long>? {
        var cursor = 0L
        for (clip in mainClips) {
            val end = cursor + effectiveDurationMs(clip, cursor)
            if (timeMs in cursor until end || (clip == mainClips.lastOrNull() && timeMs == end && end > 0L)) {
                return clip to cursor
            }
            cursor = end
        }
        return null
    }

    /**
     * Evaluates whether [timeMs] falls inside an active transition between adjacent Main Track clips.
     * Transition is centered on the cut boundary between clip[i] and clip[i + 1].
     */
    fun activeTransitionAt(timeMs: Long): ActiveTransitionWindow? {
        if (mainClips.size < 2) return null
        var cursor = 0L
        for (i in 0 until mainClips.lastIndex) {
            val fromClip = mainClips[i]
            val fromDur = effectiveDurationMs(fromClip, cursor)
            val cutMs = cursor + fromDur
            val toClip = mainClips[i + 1]
            val toDur = effectiveDurationMs(toClip, cutMs)
            val tr = fromClip.transitionOut
            if (tr != null && tr.isActive()) {
                val maxHalf = (minOf(fromDur, toDur) - 10L).coerceAtLeast(10L)
                val half = (tr.durationMs / 2L).coerceAtMost(maxHalf).coerceAtLeast(10L)
                val winStart = (cutMs - half).coerceAtLeast(0L)
                val winEnd = cutMs + half
                if (timeMs in winStart until winEnd && winEnd > winStart) {
                    val progress = ((timeMs - winStart).toFloat() / (winEnd - winStart).toFloat()).coerceIn(0f, 1f)
                    return ActiveTransitionWindow(
                        fromClip = fromClip,
                        fromClipIndex = i,
                        fromClipStartMs = cursor,
                        fromClipDurationMs = fromDur,
                        toClip = toClip,
                        toClipStartMs = cutMs,
                        toClipDurationMs = toDur,
                        transition = tr,
                        progress = progress
                    )
                }
            }
            cursor = cutMs
        }
        return null
    }

    fun activeOverlaysAt(timeMs: Long): List<Pair<OverlayTrack, OverlayItem>> {
        val result = mutableListOf<Pair<OverlayTrack, OverlayItem>>()
        for (track in overlayTracks) {
            if (!track.isVisible) continue
            for (item in track.items) {
                val end = effectiveEndMs(item)
                if (timeMs in item.startMs until end) {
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
