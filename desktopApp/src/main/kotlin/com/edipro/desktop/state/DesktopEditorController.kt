package com.edipro.desktop.state

import com.edipro.desktop.ai.AiWorkerRequest
import com.edipro.desktop.ai.AiWorkerResponse
import com.edipro.desktop.ai.DesktopAiWorkerClient
import com.edipro.desktop.ai.DesktopAiWorkerMain
import com.edipro.desktop.ai.DesktopModelManager
import com.edipro.desktop.ai.DesktopParticleTracker
import com.edipro.desktop.ai.DetectedHand
import com.edipro.desktop.ai.ParticleTrackModeHint
import com.edipro.desktop.ai.ParticleTrackRequest
import com.edipro.desktop.media.DesktopAudioPreviewPlayer
import com.edipro.desktop.media.DesktopClipPlaybackFx
import com.edipro.desktop.media.DesktopExtraExportEngine
import com.edipro.desktop.media.DesktopLutEntry
import com.edipro.desktop.media.DesktopLutLibrary
import com.edipro.desktop.media.MediaProbeResult
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.media.RenderedLayerPlacement
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.platform.SystemMemoryInspector
import com.edipro.desktop.platform.ZorinFileDialogs
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.ai.PickedTarget
import com.edipro.videoeditor.data.FreezeFrameHelper
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class DesktopScreenMode {
    PROJECTS_HOME,
    EDITOR
}

enum class DesktopVolumeScope {
    MASTER,
    MAIN_TRACK,
    AUDIO_TRACK,
    LAYER_TRACK,
    SELECTED_CLIP
}

enum class DesktopSpeedScope {
    SELECTED_CLIP,
    PROJECT_GLOBAL
}

enum class DesktopToolTab(val label: String) {
    MEDIA("Mídia"),
    EDIT("Recortar"),
    TRANSFORM("Transformar"),
    CANVAS_BG("Fundo Tela"),
    TRANSITION("Transição"),
    TEXT("Texto"),
    ANIMATION("Animação"),
    EFFECTS("Efeitos"),
    MASK("Máscara"),
    BLEND("Mesclar"),
    CHROMA_KEY("Chroma Key"),
    VOLUME("Volume"),
    SPEED("Velocidade"),
    FPS_BOOST("FPS IA"),
    VOICE_FX("Voz FX"),
    VOICE_AI("Voz IA"),
    STEMS("4 Faixas"),
    CUTOUT("Fundo IA"),
    RELIGHT("Luz 3D"),
    PARTICLES("Partículas"),
    CAPTIONS("Legendas"),
    SMART_CUT("Corte IA"),
    ENHANCE("Qualidade"),
    REFRAME("Enquadrar"),
    COLOR("Cor & LOG")
}

data class DesktopKeyframeStatus(
    val supported: Boolean,
    val label: String,
    val hasKeyframeHere: Boolean,
    val count: Int
)

data class DesktopTransformTarget(
    val label: String,
    val isOverlay: Boolean,
    val isText: Boolean,
    val clipId: String,
    val trackId: String? = null,
    val clipStartMs: Long,
    val clipDurationMs: Long,
    val localTimeMs: Long,
    val transform: ClipTransformData,
    val evaluated: EvaluatedTransform,
    /** A particle emitter: no picture, so no crop, mirror or 90° turns. */
    val isParticles: Boolean = false
)

// -----------------------------------------------------------------------------
// Efeitos especiais · Partículas: UI state shared by the inspector, the preview and the timeline
// -----------------------------------------------------------------------------

/**
 * Pick mode of "Travar em mão/objeto": while [active], the next click on the preview chooses what emitter
 * [itemId] (on track [trackId]) will follow. [resolving] is true between the click and the start of the
 * tracking job, while the clip under the click is worked out. [missNote] explains why the last click found
 * nothing to follow; pick mode stays open so the user can click again.
 */
data class ParticlePickUiState(
    val active: Boolean = false,
    val trackId: String? = null,
    val itemId: String? = null,
    val resolving: Boolean = false,
    val missNote: String? = null
)

/** Hands found in one clip shown at the playhead (main clip or overlay media); landmarks in raw source uv. */
data class ParticleLayerHands(
    val layerId: String,
    val isOverlay: Boolean,
    val uri: String,
    val sourceTimeMs: Long,
    val hands: List<DetectedHand>
)

/**
 * Hand detection that runs while pick mode is open, so the preview can show what was recognised before the
 * click. It runs again (debounced) whenever the frame at the playhead changes and pauses during playback.
 */
data class ParticleHandDetectUiState(
    val searching: Boolean = false,
    /** Project time the results belong to; -1 before the first search. */
    val projectTimeMs: Long = -1L,
    val layers: List<ParticleLayerHands> = emptyList(),
    /** Why there is nothing to show (no hand, no clip, an error); null while searching or when hands were found. */
    val message: String? = null
) {
    val handsByLayer: Map<String, List<DetectedHand>> get() = layers.associate { it.layerId to it.hands }
    val handCount: Int get() = layers.sumOf { it.hands.size }
}

/** A detected hand mapped onto the preview canvas ([DesktopEditorController.particleHandsOnCanvas]). */
class ParticleCanvasHand(
    val layerId: String,
    val isOverlay: Boolean,
    val score: Float,
    val isRight: Boolean?,
    /** The 21 MediaPipe landmarks in canvas px: x0, y0, x1, y1, … (42 values). */
    val landmarksPx: FloatArray,
    val palmX: Float,
    val palmY: Float,
    /** Hand length in canvas px (about twice the palm length). */
    val sizePx: Float
)

/** What the pointer is over in pick mode: a fingertip or the palm of a detected hand, in canvas px. */
data class ParticleHandHover(val handIndex: Int, val anchor: ParticleAnchor, val x: Float, val y: Float) {
    /** Name for the hint pill: "ponta do indicador", "palma", … */
    val label: String get() = anchor.label.lowercase(Locale.forLanguageTag("pt-BR"))
}

/** Tracking job of "Travar em mão/objeto". It runs in the AI job slot shared with the other AI tools. */
data class ParticleTrackUiState(
    val isTracking: Boolean = false,
    val progress: Float = 0f,
    val stage: String = "",
    /** The emitter the job was started for (captured at the click; the result is stored on it). */
    val emitterId: String? = null,
    val lastError: String? = null,
    /** Title of the last successful track, e.g. "Preso na mão · ponta do indicador". */
    val lastResult: String? = null
)

/** Longest source range the tracker follows at its full rate (it thins out frames past this: 1800 frames at most). */
internal const val TRACK_FULL_RATE_MAX_MS = 60_000L
/** Slack kept around the emitter's window on a long clip, so moving or stretching it a little stays tracked. */
internal const val TRACK_WINDOW_MIN_MARGIN_MS = 3_000L

/**
 * Source range the tracking job covers for [emitter] following [picked]. A clip of at most [TRACK_FULL_RATE_MAX_MS]
 * is tracked whole, as before. On a longer clip the job covers the media the clip shows while the emitter is on
 * screen (both the desktop timing and the forwards android timing), the clicked frame, and a margin of half that span
 * (at least [TRACK_WINDOW_MIN_MARGIN_MS]) on each side: a 5 s emitter on a 3-minute clip used to make the tracker read
 * the whole clip at 10 fps. Past the range, the emitter holds the nearest tracked point.
 */
internal fun particleTrackSourceRange(st: ProjectState, emitter: OverlayItem, picked: PickedTarget): Pair<Long, Long> {
    val trimLo = minOf(picked.trimStartMs, picked.trimEndMs)
    val trimHi = maxOf(picked.trimStartMs, picked.trimEndMs)
    if (trimHi - trimLo <= TRACK_FULL_RATE_MAX_MS) return trimLo to trimHi
    val from = emitter.startMs
    val to = maxOf(from, st.effectiveEndMs(emitter))
    var lo = picked.sourceTimeMs.coerceIn(trimLo, trimHi)
    var hi = lo
    val overlay = if (picked.isOverlay) st.overlayTracks.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.id == picked.clipId } else null
    val main = if (picked.isOverlay) null else st.mainClips.firstOrNull { it.id == picked.clipId }
    val mainStart = main?.let { st.mainClipStartMs(it.id) } ?: 0L
    val mainEnd = main?.let { mainStart + st.effectiveDurationMs(it, mainStart) } ?: 0L
    val steps = 240
    for (i in 0..steps) {
        val t = from + (to - from) * i / steps
        for (honourReverse in booleanArrayOf(true, false)) {
            val src = when {
                overlay != null -> {
                    if (t < overlay.startMs || t > st.effectiveEndMs(overlay)) continue
                    ParticleTrackResolver.overlaySourceTimeMs(st, overlay, t - overlay.startMs, honourReverse)
                }
                main != null -> {
                    if (t < mainStart || t > mainEnd) continue
                    ParticleTrackResolver.mainClipSourceTimeMs(st, main, mainStart, t - mainStart, honourReverse)
                }
                else -> continue
            }.coerceIn(trimLo, trimHi)
            if (src < lo) lo = src
            if (src > hi) hi = src
        }
    }
    val margin = maxOf(TRACK_WINDOW_MIN_MARGIN_MS, (hi - lo) / 2)
    return (lo - margin).coerceAtLeast(trimLo) to (hi + margin).coerceAtMost(trimHi)
}

/**
 * The features that run one heavy AI job in the shared slot (one worker at a time). A new job stops the running one;
 * the stopped feature's panel says so and each panel's "Cancelar" stops only its own job.
 */
enum class AiFeature(val label: String) {
    VOICE_ENHANCE("Aprimorar voz"),
    VOICE_FX("Efeito de voz"),
    STEMS("Separação de faixas"),
    BG_REMOVAL("Remoção de fundo"),
    FRAME_INTERPOLATION("Interpolação de quadros"),
    RELIGHT("Análise da Luz 3D"),
    CAPTIONS("Legendas automáticas"),
    SMART_CUT("Análise de cortes"),
    ENHANCE("Melhoria de imagem"),
    REFRAME("Reenquadramento"),
    PARTICLE_TRACK("Rastreamento da partícula")
}

/** A particle emitter as the preview draws it: position now (canvas px) and its look. */
data class ParticleEmitterHandle(
    val trackId: String,
    val itemId: String,
    val type: ParticleType,
    val colorArgb: Long,
    val x: Float,
    val y: Float,
    val scale: Float,
    val rotationDeg: Float,
    /** Radius of the emission area, canvas px. */
    val areaRadiusPx: Float,
    val tracked: Boolean,
    /** Tracked, and the followed object is on screen now: the handle sits on it (plus the nudge). */
    val onTarget: Boolean,
    val selected: Boolean
)

/** pt-BR status of a track for the inspector chip: "Preso na mão · ponta do indicador" and a detail line. */
data class ParticleTrackSummary(val title: String, val detail: String)

/**
 * What the controller needs from the tracking service. The app uses [DesktopParticleTracker]; tests and the
 * screenshot harness pass a fake.
 */
interface ParticleTrackingService {
    suspend fun track(req: ParticleTrackRequest, onProgress: (Float, String) -> Unit): Result<ParticleTrackData>
    suspend fun detectHands(sourceFilePath: String, isVideo: Boolean, sourceMs: Long): Result<List<DetectedHand>>
}

private class DesktopParticleTrackingService(private val tracker: DesktopParticleTracker) : ParticleTrackingService {
    override suspend fun track(req: ParticleTrackRequest, onProgress: (Float, String) -> Unit): Result<ParticleTrackData> =
        tracker.track(req, onProgress)

    override suspend fun detectHands(sourceFilePath: String, isVideo: Boolean, sourceMs: Long): Result<List<DetectedHand>> =
        tracker.detectHands(sourceFilePath, isVideo, sourceMs)
}

/**
 * Canvas px of relight light position ([lightX], [lightY]) (oriented-image coordinates of the Luz 3D renderer)
 * on a layer drawn with [placement].
 */
fun relightLightToCanvasPx(lightX: Float, lightY: Float, placement: ClipPlacement): Pair<Float, Float> {
    val o = placement.oriented
    val (uo, vo) = ClipPlacementMath.orientedUvFromLightXY(lightX.toDouble(), lightY.toDouble(), o.orientedW, o.orientedH)
    val (x, y) = placement.canvasPxOfOrientedUv(uo, vo)
    return x.toFloat() to y.toFloat()
}

/** Inverse of [relightLightToCanvasPx]: the light x/y under canvas point ([canvasX], [canvasY]); null if collapsed. */
fun relightLightFromCanvasPx(canvasX: Float, canvasY: Float, placement: ClipPlacement): Pair<Float, Float>? {
    val o = placement.oriented
    val (uo, vo) = placement.canvasPxToOrientedUvUnbounded(canvasX.toDouble(), canvasY.toDouble()) ?: return null
    val (lx, ly) = ClipPlacementMath.lightXYFromOrientedUv(uo, vo, o.orientedW, o.orientedH)
    if (!lx.isFinite() || !ly.isFinite()) return null
    return lx.toFloat() to ly.toFloat()
}

/**
 * [relightLightToCanvasPx] through what the compositor rendered, in a [canvasW]×[canvasH] canvas (the snapshot may
 * come from a render of another size: positions are scaled).
 */
fun relightLightToCanvasPx(lightX: Float, lightY: Float, layer: RenderedLayerPlacement, canvasW: Int, canvasH: Int): Pair<Float, Float> {
    val (x, y) = relightLightToCanvasPx(lightX, lightY, layer.placement)
    return x * canvasW / layer.placement.canvasW.coerceAtLeast(1) to y * canvasH / layer.placement.canvasH.coerceAtLeast(1)
}

/** [relightLightFromCanvasPx] through what the compositor rendered, for a point of a [canvasW]×[canvasH] canvas. */
fun relightLightFromCanvasPx(canvasX: Float, canvasY: Float, layer: RenderedLayerPlacement, canvasW: Int, canvasH: Int): Pair<Float, Float>? {
    if (canvasW <= 0 || canvasH <= 0) return null
    return relightLightFromCanvasPx(
        canvasX * layer.placement.canvasW / canvasW,
        canvasY * layer.placement.canvasH / canvasH,
        layer.placement
    )
}

/**
 * Complete reactive Desktop Studio state controller for EdiPRO on Zorin OS.
 * Orchestrates `:shared-core` state mutations, undo/redo, auto-save, `.edipro.zip` transfer,
 * FFmpeg playback & export, and isolated child JVM ONNX AI workers.
 */
class DesktopEditorController(
    val repository: DesktopProjectRepository = DesktopProjectRepository(),
    val models: DesktopModelManager = DesktopModelManager(),
    /** Tracking service for "Travar em mão/objeto"; null = the real [DesktopParticleTracker]. */
    particleTracking: ParticleTrackingService? = null,
    /** Runs one isolated AI worker job (request, max heap MB, progress); null = the real worker JVM. */
    private val aiWorker: (suspend (AiWorkerRequest, Int, (Float, String) -> Unit) -> Result<AiWorkerResponse>)? = null
) {
    companion object {
        const val AUTO_CAPTIONS_TRACK_ID = "layer-auto-captions"
        private const val MAX_UNDO = 40

        /** A particle layer is not bound to media: it can be trimmed out to 10 minutes. */
        const val PARTICLE_SOURCE_DURATION_MS = 600_000L
        const val PARTICLE_DEFAULT_DURATION_MS = 5_000L
        const val PARTICLE_MIN_DURATION_MS = 250L
        /**
         * Pick mode searches the frame on screen at once; after a playhead move it waits until the playhead has
         * rested this long, so stepping or scrubbing through frames does not start (and kill) a worker per frame.
         */
        private const val HAND_DETECT_SETTLE_MS = 200L
        /** Hands found per frame (clip file + source time): coming back to a frame shows them without a new search. */
        private const val HAND_DETECT_CACHE_FRAMES = 48
        private const val MAX_HAND_DETECT_LAYERS = 3
        /** Shown on an emitter whose tracking job was stopped because the emitter was deleted. */
        const val TRACK_EMITTER_REMOVED = "O rastreamento parou porque a camada saiu do projeto."
        /** Shown on an emitter whose track was stopped by another AI feature. */
        const val TRACK_INTERRUPTED = "O rastreamento parou porque outra IA começou. Clique de novo na mão ou no objeto."
        const val TRACK_QUEUED = "Rastreamento na fila: começa quando o atual terminar."
        const val NO_HAND_FOUND_MESSAGE = "Não achei a mão sozinho. Clique na ponta do dedo ou no objeto."
        private const val DETECT_FAILED_MESSAGE = "Não deu para procurar mãos agora. Clique na mão ou no objeto mesmo assim."
        private const val DETECT_LOW_MEMORY_MESSAGE = "Pouca memória livre para procurar mãos. Clique na mão ou no objeto mesmo assim."
        private const val TRACK_FAILED_MESSAGE = "O rastreamento falhou. Tente de novo ou clique em outro ponto."
        private const val TRACK_LOW_MEMORY_MESSAGE = "Faltou memória para rastrear. Feche outros programas e tente de novo."
        /** A pick click within this share of the hand size from the palm centre is a click on the hand. */
        private const val PICK_ON_HAND_FRACTION = 0.55f
        private const val TRACK_PATH_MAX_SAMPLES = 400L
        private const val TRACK_PATH_MIN_STEP_MS = 20L
        private const val TRACK_PATH_MAX_STEP_MS = 250L
        private const val PICK_ALPHA_GRID_PX = 256
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioPreviewPlayer = DesktopAudioPreviewPlayer()

    private val _screenMode = MutableStateFlow(DesktopScreenMode.PROJECTS_HOME)
    val screenMode: StateFlow<DesktopScreenMode> = _screenMode.asStateFlow()

    private val _savedProjects = MutableStateFlow<List<SavedProjectSummary>>(emptyList())
    val savedProjects: StateFlow<List<SavedProjectSummary>> = _savedProjects.asStateFlow()

    private val _projectState = MutableStateFlow(ProjectState())
    val projectState: StateFlow<ProjectState> = _projectState.asStateFlow()

    private val _activeTool = MutableStateFlow(DesktopToolTab.MEDIA)
    val activeTool: StateFlow<DesktopToolTab> = _activeTool.asStateFlow()

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()
    private val _bannerOffersUndo = MutableStateFlow(false)
    /** The banner reports a deletion: it shows "Desfazer" ([undoFromBanner]), and an undo dismisses it. */
    val bannerOffersUndo: StateFlow<Boolean> = _bannerOffersUndo.asStateFlow()

    private val _exportState = MutableStateFlow(ExportUiState())
    val exportState: StateFlow<ExportUiState> = _exportState.asStateFlow()

    private val _voiceAiState = MutableStateFlow(AiVoiceUiState())
    val voiceAiState: StateFlow<AiVoiceUiState> = _voiceAiState.asStateFlow()

    private val _voiceFxState = MutableStateFlow(VoiceFxUiState())
    val voiceFxState: StateFlow<VoiceFxUiState> = _voiceFxState.asStateFlow()

    private val _stemState = MutableStateFlow(StemSeparationUiState())
    val stemState: StateFlow<StemSeparationUiState> = _stemState.asStateFlow()

    private val _bgRemovalState = MutableStateFlow(BgRemovalUiState())
    val bgRemovalState: StateFlow<BgRemovalUiState> = _bgRemovalState.asStateFlow()

    private val _speedUiState = MutableStateFlow(SpeedUiState())
    val speedUiState: StateFlow<SpeedUiState> = _speedUiState.asStateFlow()

    private val _relightState = MutableStateFlow(RelightUiState())
    val relightState: StateFlow<RelightUiState> = _relightState.asStateFlow()

    private val _captionState = MutableStateFlow(AutoCaptionUiState())
    val captionState: StateFlow<AutoCaptionUiState> = _captionState.asStateFlow()

    private val _smartCutState = MutableStateFlow(SmartCutUiState())
    val smartCutState: StateFlow<SmartCutUiState> = _smartCutState.asStateFlow()

    private val _enhanceState = MutableStateFlow(EnhanceUiState())
    val enhanceState: StateFlow<EnhanceUiState> = _enhanceState.asStateFlow()

    private val _reframeState = MutableStateFlow(AutoReframeUiState())
    val reframeState: StateFlow<AutoReframeUiState> = _reframeState.asStateFlow()

    private val _volumeScope = MutableStateFlow(DesktopVolumeScope.SELECTED_CLIP)
    val volumeScope: StateFlow<DesktopVolumeScope> = _volumeScope.asStateFlow()

    private val _speedScope = MutableStateFlow(DesktopSpeedScope.SELECTED_CLIP)
    val speedScope: StateFlow<DesktopSpeedScope> = _speedScope.asStateFlow()

    // Left Sidebar Media Bin state (load multiple media -> keep in bin -> drag to project)
    private val _mediaBin = MutableStateFlow<List<DesktopMediaBinItem>>(emptyList())
    val mediaBin: StateFlow<List<DesktopMediaBinItem>> = _mediaBin.asStateFlow()

    private val _selectedMediaBinIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedMediaBinIds: StateFlow<Set<String>> = _selectedMediaBinIds.asStateFlow()

    private val _mediaBinFilter = MutableStateFlow(MediaBinFilter.ALL)
    val mediaBinFilter: StateFlow<MediaBinFilter> = _mediaBinFilter.asStateFlow()

    private val _isMediaBinVisible = MutableStateFlow(true)
    val isMediaBinVisible: StateFlow<Boolean> = _isMediaBinVisible.asStateFlow()

    // Preview Viewport Zoom & Pan state
    private val _previewZoom = MutableStateFlow(1.0f)
    val previewZoom: StateFlow<Float> = _previewZoom.asStateFlow()

    private val _previewPanX = MutableStateFlow(0f)
    val previewPanX: StateFlow<Float> = _previewPanX.asStateFlow()

    private val _previewPanY = MutableStateFlow(0f)
    val previewPanY: StateFlow<Float> = _previewPanY.asStateFlow()

    // Auto-update state (GitHub Releases `.deb`)
    private val _updateState = MutableStateFlow(com.edipro.desktop.update.DesktopUpdateUiState())
    val updateState: StateFlow<com.edipro.desktop.update.DesktopUpdateUiState> = _updateState.asStateFlow()

    private val _bulkAiDownloadState = MutableStateFlow(BulkAiDownloadState())
    val bulkAiDownloadState: StateFlow<BulkAiDownloadState> = _bulkAiDownloadState.asStateFlow()

    val isVaapiAvailable: Boolean get() = DesktopMediaEngine.isIntelVaapiFunctional
    val isFfmpegAvailable: Boolean get() = DesktopMediaEngine.isFfmpegAvailable

    private val undoStack = ArrayDeque<ProjectState>()
    private val redoStack = ArrayDeque<ProjectState>()
    private var autoSaveJob: Job? = null
    private var playbackJob: Job? = null
    @Volatile
    private var activeAiJob: Job? = null
    /** The job each feature runs in the shared AI slot (removed when it ends); guards its panel reset by identity. */
    private val aiFeatureJobs = ConcurrentHashMap<AiFeature, Job>()
    /** Serialises the shared AI slot and the particle track queue. */
    private val aiSlotLock = Any()
    private var exportJob: Job? = null
    private var bannerJob: Job? = null
    private var updateJob: Job? = null
    private var bulkAiJob: Job? = null

    // ---- Efeitos especiais · Partículas: state (declared before init so every code path sees it initialised)

    private val particleTracker: ParticleTrackingService by lazy {
        particleTracking ?: DesktopParticleTrackingService(DesktopParticleTracker(models))
    }

    private val _particlePick = MutableStateFlow(ParticlePickUiState())
    /** Pick mode of "Travar em mão/objeto" (the preview shows the crosshair layer while it is active). */
    val particlePick: StateFlow<ParticlePickUiState> = _particlePick.asStateFlow()

    private val _particleHands = MutableStateFlow(ParticleHandDetectUiState())
    /** Hands recognised in the frame at the playhead while pick mode is open. */
    val particleHands: StateFlow<ParticleHandDetectUiState> = _particleHands.asStateFlow()

    private val _particleTrack = MutableStateFlow(ParticleTrackUiState())
    /** The tracking job started by the last pick click. */
    val particleTrack: StateFlow<ParticleTrackUiState> = _particleTrack.asStateFlow()

    /** A pick on another emitter while a track runs: it waits for the running one instead of stopping it. */
    private class QueuedParticleTrack(val emitterId: String, val req: ParticleTrackRequest, val hint: ParticleTrackModeHint)
    private val queuedTracks = ArrayList<QueuedParticleTrack>()
    private val _particleTrackQueue = MutableStateFlow<List<String>>(emptyList())
    /** Emitters whose track waits for the running one, in order. */
    val particleTrackQueue: StateFlow<List<String>> = _particleTrackQueue.asStateFlow()

    private val _mediaFrameSizes = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())
    /**
     * Frame size per media uri as the compositor decodes it (auto-rotated; video probed at up to 640 px, so only the
     * aspect ratio is exact), learned while picking. The preview helpers use it when the compositor's placements do
     * not list a layer.
     */
    val mediaFrameSizes: StateFlow<Map<String, Pair<Int, Int>>> = _mediaFrameSizes.asStateFlow()

    private var handDetectJob: Job? = null
    private var handPrefetchJob: Job? = null
    private var pickResolveJob: Job? = null
    private var particleTrackJob: Job? = null
    /** Bumped for every tracking job and cancel: a superseded job never touches the state. */
    @Volatile
    private var particleTrackSeq = 0L
    private var lastParticleType: ParticleType = ParticleType.ENERGY

    private class ParticlePathCache(
        val mainClips: List<MainClip>,
        val overlayTracks: List<OverlayTrack>,
        val projectSpeed: SpeedAutomation,
        val canvasBackground: CanvasBackgroundConfig,
        val itemId: String,
        val canvasW: Int,
        val canvasH: Int,
        val path: List<FloatArray>
    )

    @Volatile
    private var particlePathCache: ParticlePathCache? = null

    /** Per-uri alpha grids of photos with transparency, for pick clicks ([pickAlphaAt]). */
    private val pickAlphaMaps = java.util.concurrent.ConcurrentHashMap<String, PickAlphaMap>()

    /** Hands found per frame ([handDetectKey]), most recent last; only successful searches are kept. */
    private val handDetectCache = object : LinkedHashMap<String, List<DetectedHand>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<DetectedHand>>?): Boolean =
            size > HAND_DETECT_CACHE_FRAMES
    }

    /** Uris whose frame size is being (or was) probed in the background for the preview helpers. */
    private val frameSizeProbes: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    init {
        refreshSavedProjects()
        refreshAllModelStatuses()
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean = false) {
        val cur = _updateState.value
        if (cur.isChecking || cur.isDownloading || cur.isInstalling) return
        scope.launch(Dispatchers.IO) {
            _updateState.update { it.copy(isChecking = true, errorMessage = null) }
            val currentVer = com.edipro.desktop.platform.DesktopAppVersion.current
            val res = com.edipro.videoeditor.data.AppUpdateChecker.checkForUpdate(
                platform = com.edipro.videoeditor.data.AppUpdatePlatform.ZORIN_DEB,
                currentVersion = currentVer
            )
            res.fold(
                onSuccess = { release ->
                    _updateState.update {
                        it.copy(
                            isChecking = false,
                            availableRelease = release,
                            dismissed = if (release != null) false else it.dismissed,
                            statusText = if (release != null) "Nova versão v${release.versionName} disponível!" else ""
                        )
                    }
                    if (manual) {
                        if (release != null) {
                            notifyUser("Nova versão v${release.versionName} disponível para Zorin OS!")
                        } else {
                            notifyUser("EdiPRO Studio já está atualizado (v$currentVer).")
                        }
                    }
                },
                onFailure = { err ->
                    _updateState.update { it.copy(isChecking = false) }
                    if (manual) {
                        notifyUser("Não foi possível verificar atualizações: ${err.message ?: "sem conexão"}")
                    }
                }
            )
        }
    }

    fun downloadAndInstallUpdate() {
        val cur = _updateState.value
        if (cur.isDownloading || cur.isInstalling) return
        val release = cur.availableRelease ?: return

        updateJob?.cancel()
        updateJob = scope.launch(Dispatchers.IO) {
            val debFile: File = cur.downloadedDebPath
                ?.let(::File)
                ?.takeIf { it.exists() && it.length() > 1_000_000L }
                ?: run {
                    _updateState.update {
                        it.copy(isDownloading = true, downloadProgress = 0f, errorMessage = null, statusText = "Conectando...")
                    }
                    runCatching {
                        com.edipro.desktop.update.DesktopAutoUpdater.downloadUpdateDeb(release) { pct, text ->
                            _updateState.update { it.copy(downloadProgress = pct, statusText = text) }
                        }
                    }.getOrElse { err ->
                        _updateState.update {
                            it.copy(isDownloading = false, errorMessage = err.message ?: "Erro ao baixar .deb")
                        }
                        return@launch
                    }
                }

            _updateState.update {
                it.copy(
                    isDownloading = false,
                    isInstalling = true,
                    downloadProgress = 1f,
                    downloadedDebPath = debFile.absolutePath,
                    statusText = "Instalando v${release.versionName} (digite sua senha do Zorin OS se solicitado)..."
                )
            }

            when (val res = com.edipro.desktop.update.DesktopAutoUpdater.installDebPackage(debFile)) {
                is com.edipro.desktop.update.DebInstallResult.InstalledAndReadyToRelaunch -> {
                    _updateState.update {
                        it.copy(
                            isInstalling = false,
                            installSucceeded = true,
                            errorMessage = null,
                            statusText = "EdiPRO v${release.versionName} instalado! Clique em Reiniciar."
                        )
                    }
                    notifyUser("EdiPRO v${release.versionName} instalado com sucesso!")
                }
                is com.edipro.desktop.update.DebInstallResult.OpenedInSystemInstaller -> {
                    _updateState.update {
                        it.copy(
                            isInstalling = false,
                            errorMessage = null,
                            statusText = "Instalador do Zorin OS aberto para concluir v${release.versionName}."
                        )
                    }
                }
                is com.edipro.desktop.update.DebInstallResult.Failed -> {
                    _updateState.update {
                        it.copy(
                            isInstalling = false,
                            errorMessage = res.message
                        )
                    }
                }
            }
        }
    }

    fun relaunchAfterUpdate() {
        shutdown()
        if (com.edipro.desktop.update.DesktopAutoUpdater.relaunchInstalledApp()) {
            kotlin.system.exitProcess(0)
        } else {
            notifyUser("Feche e abra o EdiPRO Studio novamente pelo menu iniciar.")
        }
    }

    fun dismissUpdateBanner() {
        _updateState.update { it.copy(dismissed = true) }
    }

    fun shutdown() {
        stopPlayback()
        cancelParticleTargetPick()
        synchronized(aiSlotLock) {
            queuedTracks.clear()
            _particleTrackQueue.value = emptyList()
            aiFeatureJobs.values.forEach { it.cancel() }
            activeAiJob?.cancel()
        }
        exportJob?.cancel()
        if (_screenMode.value == DesktopScreenMode.EDITOR) {
            runCatching {
                val st = _projectState.value
                repository.saveProject(st)
                MediaBinStorage.save(repository.mediaDirFor(st.projectId), _mediaBin.value)
            }
        }
    }

    fun notifyUser(msg: String) {
        showBanner(msg, offersUndo = false)
    }

    /** A deletion notice: stays a little longer and offers "Desfazer". */
    private fun notifyDeleted(msg: String) {
        showBanner(msg, offersUndo = true)
    }

    private fun showBanner(msg: String, offersUndo: Boolean) {
        _bannerOffersUndo.value = offersUndo
        _statusBanner.value = msg
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(if (offersUndo) 7_000L else 4_500L)
            if (_statusBanner.value == msg) dismissBanner()
        }
    }

    fun dismissBanner() {
        _statusBanner.value = null
        _bannerOffersUndo.value = false
    }

    /** "Desfazer" on a deletion notice. */
    fun undoFromBanner() {
        dismissBanner()
        undo()
    }

    fun selectTool(tool: DesktopToolTab) {
        if (tool != DesktopToolTab.PARTICLES) cancelParticleTargetPick()
        _activeTool.value = tool
        refreshAllModelStatuses()
    }

    fun refreshAllModelStatuses() {
        _voiceAiState.update { it.copy(modelStatus = models.statusOfSingle(models.mossFormerFile(), DesktopModelManager.MOSSFORMER_MIN_BYTES)) }
        _stemState.update {
            it.copy(
                scnetMobileStatus = models.statusOfSingle(models.scNetFile(ScNetModelVariant.SCNET_MOBILE_2_75S), ScNetModelVariant.SCNET_MOBILE_2_75S.minValidBytes),
                scnetStatus = models.statusOfSingle(models.scNetFile(ScNetModelVariant.SCNET), ScNetModelVariant.SCNET.minValidBytes),
                scnetLargeStatus = models.statusOfSingle(models.scNetFile(ScNetModelVariant.SCNET_LARGE), ScNetModelVariant.SCNET_LARGE.minValidBytes)
            )
        }
        _bgRemovalState.update {
            it.copy(
                rmbgStatus = models.statusOfSingle(models.bgRemovalFile(BgRemovalModelVariant.RMBG_1_4), BgRemovalModelVariant.RMBG_1_4.minValidBytes),
                birefnetStatus = models.statusOfSingle(models.bgRemovalFile(BgRemovalModelVariant.BIREFNET_LITE), BgRemovalModelVariant.BIREFNET_LITE.minValidBytes)
            )
        }
        _speedUiState.update {
            it.copy(
                rifeLiteStatus = models.statusOfSingle(models.rifeFile(RifeModelVariant.RIFE_V417_LITE), RifeModelVariant.RIFE_V417_LITE.minValidBytes),
                rifeFullStatus = models.statusOfSingle(models.rifeFile(RifeModelVariant.RIFE_V426_FULL), RifeModelVariant.RIFE_V426_FULL.minValidBytes)
            )
        }
        _relightState.update {
            it.copy(
                int8Status = models.statusOfSingle(models.relightDepthFile(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8), RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8.minValidBytes),
                fp16Status = models.statusOfSingle(models.relightDepthFile(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16), RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16.minValidBytes)
            )
        }
        _captionState.update {
            it.copy(
                tinyStatus = models.whisperStatus(WhisperModelVariant.WHISPER_TINY_INT8),
                baseStatus = models.whisperStatus(WhisperModelVariant.WHISPER_BASE_INT8)
            )
        }
        _smartCutState.update {
            it.copy(vadModelStatus = models.statusOfSingle(models.sileroVadFile(), SileroVadModelVariant.SILERO_VAD_V5.minValidBytes))
        }
        _enhanceState.update {
            it.copy(
                esrganStatus = models.statusOfSingle(models.superResFile(SuperResModelVariant.REALESRGAN_X4_V3), SuperResModelVariant.REALESRGAN_X4_V3.minValidBytes),
                swin2srStatus = models.statusOfSingle(models.superResFile(SuperResModelVariant.SWIN2SR_X2), SuperResModelVariant.SWIN2SR_X2.minValidBytes)
            )
        }
        _reframeState.update {
            it.copy(modelStatus = models.statusOfSingle(models.yuNetFile(), FaceDetectorModelVariant.YUNET_2023MAR.minValidBytes))
        }

        val readyLight = listOf(
            models.isScNetReady(ScNetModelVariant.SCNET_MOBILE_2_75S),
            models.isBgRemovalReady(BgRemovalModelVariant.RMBG_1_4),
            models.isRifeReady(RifeModelVariant.RIFE_V417_LITE),
            models.isRelightDepthReady(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8),
            models.isWhisperReady(WhisperModelVariant.WHISPER_TINY_INT8),
            models.isSuperResReady(SuperResModelVariant.REALESRGAN_X4_V3),
            models.isSileroVadReady(),
            models.isYuNetReady()
        ).count { it }

        val readyHeavy = listOf(
            models.isMossFormerReady(),
            models.isScNetReady(ScNetModelVariant.SCNET),
            models.isScNetReady(ScNetModelVariant.SCNET_LARGE),
            models.isBgRemovalReady(BgRemovalModelVariant.BIREFNET_LITE),
            models.isRifeReady(RifeModelVariant.RIFE_V426_FULL),
            models.isRelightDepthReady(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16),
            models.isWhisperReady(WhisperModelVariant.WHISPER_BASE_INT8),
            models.isSuperResReady(SuperResModelVariant.SWIN2SR_X2)
        ).count { it }

        _bulkAiDownloadState.update {
            it.copy(
                readyLightCount = readyLight,
                totalLightCount = 8,
                readyHeavyCount = readyHeavy,
                totalHeavyCount = 8
            )
        }
    }

    // -------------------------------------------------------------------------
    // Projects Home & Portable .edipro.zip Transfer (Android <-> Zorin OS)
    // -------------------------------------------------------------------------

    fun refreshSavedProjects() {
        scope.launch(Dispatchers.IO) {
            _savedProjects.value = repository.listProjects()
        }
    }

    fun createNewProject(name: String = "", aspectRatio: AspectRatioPreset = AspectRatioPreset.LANDSCAPE_16_9) {
        stopPlayback()
        resetParticleSession()
        undoStack.clear()
        redoStack.clear()
        updateUndoFlags()
        resetPreviewZoom()
        _mediaBin.value = emptyList()
        _selectedMediaBinIds.value = emptySet()
        val now = System.currentTimeMillis()
        val finalName = name.trim().ifBlank { "Projeto ${_savedProjects.value.size + 1}" }
        val fresh = ProjectState(
            projectId = UUID.randomUUID().toString(),
            projectName = finalName,
            createdAtMs = now,
            updatedAtMs = now,
            aspectRatio = aspectRatio
        )
        _projectState.value = fresh
        resetExportSession()
        _screenMode.value = DesktopScreenMode.EDITOR
        _activeTool.value = DesktopToolTab.MEDIA
        scope.launch(Dispatchers.IO) {
            repository.saveProject(fresh)
            _savedProjects.value = repository.listProjects()
        }
    }

    fun openProject(projectId: String) {
        stopPlayback()
        scope.launch(Dispatchers.IO) {
            val loaded = repository.loadProject(projectId)
            if (loaded != null) {
                resetParticleSession()
                undoStack.clear()
                redoStack.clear()
                updateUndoFlags()
                resetPreviewZoom()
                _projectState.value = loaded.copy(isPlaying = false)
                resetExportSession()
                val bin = loadOrBootstrapMediaBin(loaded)
                _mediaBin.value = bin
                _selectedMediaBinIds.value = emptySet()
                _screenMode.value = DesktopScreenMode.EDITOR
                _activeTool.value = DesktopToolTab.MEDIA
            } else {
                notifyUser("Não foi possível abrir este projeto.")
            }
        }
    }

    fun returnToProjectsHome() {
        stopPlayback()
        resetParticleSession()
        val snap = _projectState.value.copy(isPlaying = false)
        val binSnap = _mediaBin.value
        _screenMode.value = DesktopScreenMode.PROJECTS_HOME
        scope.launch(Dispatchers.IO) {
            repository.saveProject(snap)
            MediaBinStorage.save(repository.mediaDirFor(snap.projectId), binSnap)
            _savedProjects.value = repository.listProjects()
        }
    }

    fun renameCurrentProject(newName: String) {
        val cleaned = newName.trim()
        if (cleaned.isBlank()) return
        commitMutation(recordUndo = false) { it.copy(projectName = cleaned) }
    }

    fun renameProject(projectId: String, newName: String) {
        scope.launch(Dispatchers.IO) {
            repository.renameProject(projectId, newName)
            _savedProjects.value = repository.listProjects()
        }
    }

    fun duplicateProject(projectId: String) {
        scope.launch(Dispatchers.IO) {
            repository.duplicateProject(projectId)
            _savedProjects.value = repository.listProjects()
            notifyUser("Projeto duplicado!")
        }
    }

    fun deleteProject(projectId: String) {
        scope.launch(Dispatchers.IO) {
            repository.deleteProject(projectId)
            _savedProjects.value = repository.listProjects()
            notifyUser("Projeto excluído.")
        }
    }

    fun exportPortableProject(projectId: String = _projectState.value.projectId) {
        scope.launch(Dispatchers.IO) {
            if (_screenMode.value == DesktopScreenMode.EDITOR && projectId == _projectState.value.projectId) {
                repository.saveProject(_projectState.value)
            }
            val proj = repository.loadProject(projectId) ?: return@launch
            val safeName = proj.projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "EdiPRO_Projeto" }
            val chosen = ZorinFileDialogs.saveFile(
                title = "Exportar Projeto Portátil (.edipro.zip) para Android / PC",
                suggestedFileName = "$safeName.edipro.zip",
                initialDir = DesktopPaths.videosExportDir,
                filterLabel = "Projeto EdiPRO (*.edipro.zip)",
                extensions = listOf("zip")
            ) ?: return@launch
            val finalTarget = if (chosen.name.endsWith(".edipro.zip", ignoreCase = true)) {
                chosen
            } else {
                File(chosen.parentFile, "${chosen.name.removeSuffix(".zip")}.edipro.zip")
            }
            notifyUser("Empacotando mídias em ${finalTarget.name}...")
            val res = repository.exportPortableBundle(projectId, finalTarget)
            res.fold(
                onSuccess = { sum ->
                    notifyUser("Projeto portátil salvo (${sum.bundledMediaCount} mídias): ${finalTarget.name}")
                },
                onFailure = { e ->
                    notifyUser("Erro ao exportar projeto portátil: ${e.message}")
                }
            )
        }
    }

    fun importPortableProjectDialog() {
        scope.launch(Dispatchers.IO) {
            val chosen = ZorinFileDialogs.openFile(
                title = "Importar Projeto Portátil (.edipro.zip) do Celular ou PC",
                filterLabel = "Projeto EdiPRO (*.edipro.zip, *.zip)",
                extensions = listOf("zip")
            ) ?: return@launch
            importPortableBundleFile(chosen)
        }
    }

    fun importPortableBundleFile(file: File) {
        scope.launch(Dispatchers.IO) {
            notifyUser("Importando ${file.name}...")
            val res = repository.importPortableBundle(file)
            res.fold(
                onSuccess = { imported ->
                    _savedProjects.value = repository.listProjects()
                    resetParticleSession()
                    undoStack.clear()
                    redoStack.clear()
                    updateUndoFlags()
                    resetPreviewZoom()
                    _projectState.value = imported.copy(isPlaying = false)
                    resetExportSession()
                    _mediaBin.value = loadOrBootstrapMediaBin(imported)
                    _selectedMediaBinIds.value = emptySet()
                    _screenMode.value = DesktopScreenMode.EDITOR
                    notifyUser("Projeto '${imported.projectName}' importado com sucesso!")
                },
                onFailure = { e ->
                    notifyUser("Erro ao importar projeto: ${e.message}")
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Undo / Redo & Auto-Save Core
    // -------------------------------------------------------------------------

    private fun commitMutation(recordUndo: Boolean = true, transform: (ProjectState) -> ProjectState) {
        val prev = _projectState.value
        val next = transform(prev).copy(updatedAtMs = System.currentTimeMillis())
        if (recordUndo) {
            undoStack.addLast(prev.copy(isPlaying = false))
            if (undoStack.size > MAX_UNDO) undoStack.removeFirst()
            redoStack.clear()
            updateUndoFlags()
        }
        _projectState.value = next
        scheduleAutoSave()
    }

    private fun updateUndoFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    private fun scheduleAutoSave() {
        if (_screenMode.value != DesktopScreenMode.EDITOR) return
        autoSaveJob?.cancel()
        autoSaveJob = scope.launch(Dispatchers.IO) {
            delay(500L)
            repository.saveProject(_projectState.value.copy(isPlaying = false))
            _savedProjects.value = repository.listProjects()
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        stopPlayback()
        cancelParticleTargetPick()
        // The deletion notice is answered: it goes.
        if (_bannerOffersUndo.value) dismissBanner()
        redoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = undoStack.removeLast()
        updateUndoFlags()
        if (cancelTrackOfRemovedEmitter()) notifyUser("Rastreamento cancelado: a camada de partículas saiu do projeto.")
        scheduleAutoSave()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        stopPlayback()
        cancelParticleTargetPick()
        undoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = redoStack.removeLast()
        updateUndoFlags()
        if (cancelTrackOfRemovedEmitter()) notifyUser("Rastreamento cancelado: a camada de partículas saiu do projeto.")
        scheduleAutoSave()
    }

    // -------------------------------------------------------------------------
    // Playback & Navigation
    // -------------------------------------------------------------------------

    fun togglePlayback() {
        if (_projectState.value.isPlaying) stopPlayback() else startPlayback()
    }

    fun startPlayback() {
        val st = _projectState.value
        val total = st.totalDurationMs()
        if (total <= 0L) return
        val startMs = if (st.playheadMs >= total - 50L) 0L else st.playheadMs
        _projectState.update { it.copy(playheadMs = startMs, isPlaying = true) }

        playbackJob?.cancel()
        playbackJob = scope.launch {
            val audioWindowEnd = min(total, startMs + 30_000L)
            launch {
                runCatching {
                    val mixed = DesktopMediaEngine.mixProjectAudio48kStereo(_projectState.value, startMs, audioWindowEnd)
                    if (_projectState.value.isPlaying && mixed.isNotEmpty()) {
                        audioPreviewPlayer.playInterleaved48kStereo(mixed)
                    }
                }
            }

            val startWall = System.nanoTime()
            while (isActive && _projectState.value.isPlaying) {
                val elapsedMs = (System.nanoTime() - startWall) / 1_000_000L
                val nextPos = startMs + elapsedMs
                val curTotal = _projectState.value.totalDurationMs()
                if (nextPos >= curTotal) {
                    _projectState.update { it.copy(playheadMs = curTotal, isPlaying = false) }
                    audioPreviewPlayer.stop()
                    break
                }
                _projectState.update { it.copy(playheadMs = nextPos) }
                delay(33L)
            }
        }
    }

    fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        audioPreviewPlayer.stop()
        if (_projectState.value.isPlaying) {
            _projectState.update { it.copy(isPlaying = false) }
        }
    }

    fun seekTo(ms: Long) {
        if (_projectState.value.isPlaying) stopPlayback()
        val clamped = ms.coerceIn(0L, _projectState.value.totalDurationMs().coerceAtLeast(0L))
        _projectState.update { it.copy(playheadMs = clamped) }
    }

    fun stepFrame(deltaFrames: Int) {
        val st = _projectState.value
        seekTo(st.playheadMs + (deltaFrames * frameStepMsAt(st, st.playheadMs)).roundToLong())
    }

    /** Frame rate (fps) of each video file, probed once in the background; 30 until it is known. */
    private val mediaFps = ConcurrentHashMap<String, Float>()
    private val mediaFpsProbes = ConcurrentHashMap.newKeySet<String>()

    /**
     * One frame of the main-track video under [timeMs], in project ms (its own frame rate over its speed), so the
     * arrow keys step one real frame of a 25 or 60 fps clip; 1000/30 for photos and until the rate is probed.
     */
    internal fun frameStepMsAt(st: ProjectState, timeMs: Long): Double {
        val clip = st.activeMainClipAt(timeMs)?.first?.takeIf { it.kind == MediaKind.VIDEO } ?: return 1000.0 / 30.0
        val fps = mediaFps[clip.uriString]
        if (fps == null) {
            if (mediaFpsProbes.add(clip.uriString)) {
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        val file = DesktopMediaEngine.resolveLocalFile(clip.uriString)
                        if (file.isFile) mediaFps[clip.uriString] = DesktopMediaEngine.probeMedia(file).fps
                    }
                }
            }
            return 1000.0 / 30.0
        }
        val speed = clip.speedAutomation.baseSpeed.takeIf { it.isFinite() && it > 0.05f } ?: 1f
        return 1000.0 / fps.coerceIn(10f, 120f) / speed
    }

    fun zoomTimeline(multiplier: Float) {
        _projectState.update { it.copy(zoomPxPerSec = (it.zoomPxPerSec * multiplier).coerceIn(24f, 220f)) }
    }

    fun setSelection(target: SelectionTarget) {
        _projectState.update { it.copy(selection = target) }
        revalidateParticlePick()
    }

    fun setAspectRatio(preset: AspectRatioPreset) {
        commitMutation { it.copy(aspectRatio = preset) }
    }

    fun setExportResolution(res: ExportResolution) {
        commitMutation { it.copy(exportResolution = res) }
    }

    // -------------------------------------------------------------------------
    // Preview Viewport Zoom & Pan
    // -------------------------------------------------------------------------

    fun setPreviewZoom(zoom: Float) {
        val clamped = zoom.coerceIn(0.25f, 4.0f)
        _previewZoom.value = clamped
        if (clamped <= 1.0f) {
            _previewPanX.value = 0f
            _previewPanY.value = 0f
        }
    }

    fun zoomPreviewBy(multiplier: Float) {
        setPreviewZoom(_previewZoom.value * multiplier)
    }

    fun panPreviewBy(dx: Float, dy: Float) {
        if (_previewZoom.value <= 1.0f) return
        val maxPan = 900f * (_previewZoom.value - 1f)
        _previewPanX.value = (_previewPanX.value + dx).coerceIn(-maxPan, maxPan)
        _previewPanY.value = (_previewPanY.value + dy).coerceIn(-maxPan, maxPan)
    }

    fun resetPreviewZoom() {
        _previewZoom.value = 1.0f
        _previewPanX.value = 0f
        _previewPanY.value = 0f
    }

    // -------------------------------------------------------------------------
    // Left Sidebar Media Bin (Multi-Select, Persistent per Project, Drag to Project)
    // -------------------------------------------------------------------------

    fun toggleMediaBinVisible() {
        _isMediaBinVisible.value = !_isMediaBinVisible.value
    }

    fun setMediaBinFilter(filter: MediaBinFilter) {
        _mediaBinFilter.value = filter
    }

    fun toggleMediaBinSelection(itemId: String, additive: Boolean) {
        _selectedMediaBinIds.update { current ->
            if (additive) {
                if (itemId in current) current - itemId else current + itemId
            } else {
                if (current == setOf(itemId)) emptySet() else setOf(itemId)
            }
        }
    }

    fun selectAllVisibleMediaBin() {
        val filter = _mediaBinFilter.value
        val visibleIds = _mediaBin.value
            .filter { item ->
                when (filter) {
                    MediaBinFilter.ALL -> true
                    MediaBinFilter.VIDEO -> item.kind == DesktopMediaBinKind.VIDEO
                    MediaBinFilter.IMAGE -> item.kind == DesktopMediaBinKind.IMAGE
                    MediaBinFilter.AUDIO -> item.kind == DesktopMediaBinKind.AUDIO
                }
            }
            .map { it.id }
            .toSet()
        _selectedMediaBinIds.value = visibleIds
    }

    fun clearMediaBinSelection() {
        _selectedMediaBinIds.value = emptySet()
    }

    fun removeMediaBinItems(ids: Set<String>) {
        if (ids.isEmpty()) return
        val updated = _mediaBin.value.filterNot { it.id in ids }
        _mediaBin.value = updated
        _selectedMediaBinIds.update { it - ids }
        persistMediaBinAsync(updated)
        notifyUser("${ids.size} mídia(s) removida(s) da biblioteca.")
    }

    fun openImportToMediaBinDialog() {
        scope.launch(Dispatchers.IO) {
            val files = ZorinFileDialogs.openFiles(
                title = "Carregar Mídias na Biblioteca (selecione um ou vários arquivos)",
                filterLabel = "Mídias (MP4, MKV, MOV, JPG, PNG, MP3, WAV)",
                extensions = listOf("mp4", "mkv", "mov", "webm", "avi", "jpg", "jpeg", "png", "webp", "mp3", "wav", "m4a", "ogg", "flac", "aac")
            )
            if (files.isEmpty()) return@launch
            addFilesToMediaBin(files, alsoAddToTimeline = false, asLayer = false)
        }
    }

    fun addFilesToMediaBin(
        files: List<File>,
        alsoAddToTimeline: Boolean = false,
        asLayer: Boolean = false
    ) {
        if (files.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val createdItems = mutableListOf<DesktopMediaBinItem>()
            for (file in files) {
                if (!file.exists() || !file.isFile) continue
                if (file.name.endsWith(".edipro.zip", ignoreCase = true)) {
                    importPortableBundleFile(file)
                    continue
                }
                val kind = classifyMediaKind(file) ?: continue
                val existing = _mediaBin.value.firstOrNull { it.path == file.absolutePath }
                if (existing != null) {
                    createdItems += existing
                    continue
                }
                notifyUser("Carregando ${file.name}...")
                val item = buildMediaBinItem(file, kind)
                _mediaBin.update { list -> list + item }
                createdItems += item
            }

            if (createdItems.isNotEmpty()) {
                _isMediaBinVisible.value = true
                persistMediaBinAsync(_mediaBin.value)
                if (alsoAddToTimeline) {
                    val zone = if (asLayer) MediaDropZoneKind.OVERLAY_TRACK else MediaDropZoneKind.MAIN_TRACK
                    addMediaBinItemsToProjectInternal(createdItems, zone, overlayTrackId = null, dropTimeMs = null)
                } else {
                    notifyUser(
                        if (createdItems.size == 1) {
                            "'${createdItems.first().displayName}' carregado na aba Mídias — arraste para o projeto!"
                        } else {
                            "${createdItems.size} mídias carregadas na aba Mídias — arraste para o projeto!"
                        }
                    )
                }
            }
        }
    }

    fun addMediaBinItemsToProject(
        items: List<DesktopMediaBinItem>,
        zone: MediaDropZoneKind,
        overlayTrackId: String? = null,
        dropTimeMs: Long? = null
    ) {
        if (items.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            addMediaBinItemsToProjectInternal(items, zone, overlayTrackId, dropTimeMs)
        }
    }

    private suspend fun addMediaBinItemsToProjectInternal(
        items: List<DesktopMediaBinItem>,
        zone: MediaDropZoneKind,
        overlayTrackId: String?,
        dropTimeMs: Long?
    ) {
        var cursorTimeMs = (dropTimeMs ?: _projectState.value.playheadMs).coerceAtLeast(0L)
        var addedCount = 0

        for (binItem in items) {
            val file = File(binItem.path)
            if (!file.exists() || !file.isFile) continue

            val probe = DesktopMediaEngine.probeMedia(file)
            val effectiveZone = when {
                binItem.kind == DesktopMediaBinKind.AUDIO -> MediaDropZoneKind.AUDIO_TRACK
                zone == MediaDropZoneKind.AUDIO_TRACK -> MediaDropZoneKind.MAIN_TRACK
                zone == MediaDropZoneKind.PREVIEW -> MediaDropZoneKind.MAIN_TRACK
                else -> zone
            }

            when (effectiveZone) {
                MediaDropZoneKind.AUDIO_TRACK -> {
                    val peaks = DesktopMediaEngine.extractWaveformPeaks(file, 72)
                    val clip = AudioClip(
                        uriString = file.absolutePath,
                        displayName = binItem.displayName,
                        startMs = cursorTimeMs,
                        sourceDurationMs = probe.durationMs,
                        trimStartMs = 0L,
                        trimEndMs = probe.durationMs,
                        waveformPeaks = peaks
                    )
                    commitMutation { st ->
                        st.copy(
                            audioClips = st.audioClips + clip,
                            selection = SelectionTarget.AudioClipTarget(clip.id)
                        )
                    }
                    cursorTimeMs += probe.durationMs
                    addedCount++
                }

                MediaDropZoneKind.OVERLAY_TRACK -> {
                    val overlayItem = OverlayItem(
                        type = if (binItem.kind == DesktopMediaBinKind.IMAGE) OverlayType.IMAGE else OverlayType.VIDEO,
                        uriString = file.absolutePath,
                        displayName = binItem.displayName,
                        startMs = cursorTimeMs,
                        sourceDurationMs = probe.durationMs,
                        trimStartMs = 0L,
                        trimEndMs = probe.durationMs,
                        scale = 0.65f,
                        colorManagement = autoColorManagement(probe)
                    )
                    commitMutation { st ->
                        val tracks = st.overlayTracks.ifEmpty { listOf(OverlayTrack(name = "Camada 1")) }
                        val targetTrack = tracks.firstOrNull { it.id == overlayTrackId } ?: tracks.first()
                        val updatedTracks = tracks.map { tr ->
                            if (tr.id == targetTrack.id) tr.copy(items = tr.items + overlayItem) else tr
                        }
                        st.copy(
                            overlayTracks = updatedTracks,
                            selection = SelectionTarget.OverlayItemTarget(targetTrack.id, overlayItem.id)
                        )
                    }
                    cursorTimeMs += probe.durationMs
                    addedCount++
                }

                MediaDropZoneKind.MAIN_TRACK, MediaDropZoneKind.PREVIEW -> {
                    val thumbDir = File(DesktopPaths.thumbsDir, UUID.randomUUID().toString())
                    val thumbs = DesktopMediaEngine.extractThumbnails(
                        file,
                        probe.durationMs,
                        if (binItem.kind == DesktopMediaBinKind.IMAGE) 1 else 6,
                        thumbDir
                    )
                    val clip = MainClip(
                        uriString = file.absolutePath,
                        displayName = binItem.displayName,
                        kind = if (binItem.kind == DesktopMediaBinKind.IMAGE) MediaKind.IMAGE else MediaKind.VIDEO,
                        sourceDurationMs = probe.durationMs,
                        trimStartMs = 0L,
                        trimEndMs = probe.durationMs,
                        thumbnailPaths = thumbs,
                        colorManagement = autoColorManagement(probe)
                    )
                    commitMutation { st ->
                        val nextAspect = if (st.mainClips.isEmpty() && probe.width > 0 && probe.height > 0) {
                            when {
                                probe.width > probe.height -> AspectRatioPreset.LANDSCAPE_16_9
                                probe.height > probe.width -> AspectRatioPreset.PORTRAIT_9_16
                                else -> AspectRatioPreset.SQUARE_1_1
                            }
                        } else st.aspectRatio
                        st.copy(
                            aspectRatio = nextAspect,
                            mainClips = st.mainClips + clip,
                            selection = SelectionTarget.MainClipTarget(clip.id)
                        )
                    }
                    addedCount++
                }
            }
        }

        if (addedCount > 0) {
            val destLabel = when (zone) {
                MediaDropZoneKind.OVERLAY_TRACK -> "camada"
                MediaDropZoneKind.AUDIO_TRACK -> "trilha de áudio"
                else -> "projeto"
            }
            notifyUser(
                if (addedCount == 1) "'${items.first().displayName}' adicionado à $destLabel!"
                else "$addedCount mídias adicionadas à $destLabel!"
            )
            pendingLogNotice?.let { profile ->
                pendingLogNotice = null
                notifyUser("${profile.label} detectado — convertido para Rec.709. Ajuste em Cor & LOG.")
            }
        }
    }

    private fun classifyMediaKind(file: File): DesktopMediaBinKind? {
        return when (file.extension.lowercase()) {
            "jpg", "jpeg", "png", "webp", "bmp", "gif" -> DesktopMediaBinKind.IMAGE
            "mp3", "wav", "m4a", "ogg", "flac", "aac", "opus" -> DesktopMediaBinKind.AUDIO
            "mp4", "mkv", "mov", "webm", "avi", "m4v", "ts", "mts" -> DesktopMediaBinKind.VIDEO
            else -> null
        }
    }

    private suspend fun buildMediaBinItem(file: File, kind: DesktopMediaBinKind): DesktopMediaBinItem {
        val probe = DesktopMediaEngine.probeMedia(file)
        val thumbPath = when (kind) {
            DesktopMediaBinKind.IMAGE -> file.absolutePath
            DesktopMediaBinKind.VIDEO -> {
                val thumbDir = File(DesktopPaths.thumbsDir, "bin_${UUID.randomUUID()}")
                DesktopMediaEngine.extractThumbnails(file, probe.durationMs, 1, thumbDir).firstOrNull()
            }
            DesktopMediaBinKind.AUDIO -> null
        }
        return DesktopMediaBinItem(
            path = file.absolutePath,
            displayName = file.nameWithoutExtension,
            kind = kind,
            durationMs = probe.durationMs,
            width = probe.width,
            height = probe.height,
            thumbnailPath = thumbPath
        )
    }

    private fun loadOrBootstrapMediaBin(state: ProjectState): List<DesktopMediaBinItem> {
        val saved = MediaBinStorage.load(repository.mediaDirFor(state.projectId))
        if (saved.isNotEmpty()) return saved

        // Bootstrap from existing project clips so imported/existing projects also show their media in the bin
        val discovered = LinkedHashMap<String, DesktopMediaBinItem>()
        for (clip in state.mainClips) {
            val f = File(clip.uriString)
            if (f.exists() && f.isFile && clip.uriString !in discovered) {
                discovered[clip.uriString] = DesktopMediaBinItem(
                    path = f.absolutePath,
                    displayName = clip.displayName,
                    kind = if (clip.kind == MediaKind.IMAGE) DesktopMediaBinKind.IMAGE else DesktopMediaBinKind.VIDEO,
                    durationMs = clip.sourceDurationMs,
                    thumbnailPath = clip.thumbnailPaths.firstOrNull() ?: if (clip.kind == MediaKind.IMAGE) f.absolutePath else null
                )
            }
        }
        for (audio in state.audioClips) {
            val f = File(audio.uriString)
            if (f.exists() && f.isFile && audio.uriString !in discovered) {
                discovered[audio.uriString] = DesktopMediaBinItem(
                    path = f.absolutePath,
                    displayName = audio.displayName,
                    kind = DesktopMediaBinKind.AUDIO,
                    durationMs = audio.sourceDurationMs
                )
            }
        }
        for (track in state.overlayTracks) {
            for (item in track.items) {
                val uri = item.uriString ?: continue
                val f = File(uri)
                if (f.exists() && f.isFile && uri !in discovered) {
                    val kind = when (item.type) {
                        OverlayType.IMAGE -> DesktopMediaBinKind.IMAGE
                        OverlayType.VIDEO -> DesktopMediaBinKind.VIDEO
                        else -> continue
                    }
                    discovered[uri] = DesktopMediaBinItem(
                        path = f.absolutePath,
                        displayName = item.displayName,
                        kind = kind,
                        durationMs = item.sourceDurationMs,
                        thumbnailPath = if (kind == DesktopMediaBinKind.IMAGE) f.absolutePath else null
                    )
                }
            }
        }
        return discovered.values.toList()
    }

    private fun persistMediaBinAsync(items: List<DesktopMediaBinItem>) {
        val projId = _projectState.value.projectId
        scope.launch(Dispatchers.IO) {
            MediaBinStorage.save(repository.mediaDirFor(projId), items)
        }
    }

    // -------------------------------------------------------------------------
    // Media Import (Native Zorin Multi-Select Dialogs & Nautilus Drag-and-Drop)
    // -------------------------------------------------------------------------

    fun openImportMediaDialog(asLayer: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            val files = ZorinFileDialogs.openFiles(
                title = if (asLayer) "Adicionar Vídeos/Fotos como Camada (selecione 1 ou vários)" else "Importar Vídeos, Fotos ou Áudios (selecione 1 ou vários)",
                filterLabel = "Mídias (MP4, MKV, MOV, JPG, PNG, MP3, WAV)",
                extensions = listOf("mp4", "mkv", "mov", "webm", "avi", "jpg", "jpeg", "png", "webp", "mp3", "wav", "m4a", "ogg", "flac", "aac")
            )
            if (files.isEmpty()) return@launch
            addFilesToMediaBin(files, alsoAddToTimeline = true, asLayer = asLayer)
        }
    }

    fun openImportAudioDialog() {
        scope.launch(Dispatchers.IO) {
            val files = ZorinFileDialogs.openFiles(
                title = "Importar Músicas ou Áudios (selecione 1 ou vários)",
                filterLabel = "Áudio (MP3, WAV, M4A, OGG, FLAC)",
                extensions = listOf("mp3", "wav", "m4a", "ogg", "flac", "aac")
            )
            if (files.isEmpty()) return@launch
            addFilesToMediaBin(files, alsoAddToTimeline = true, asLayer = false)
        }
    }

    fun importLocalFiles(files: List<File>, asLayer: Boolean = false) {
        addFilesToMediaBin(files, alsoAddToTimeline = true, asLayer = asLayer)
    }

    // -------------------------------------------------------------------------
    // Core Editing: Split, Freeze Frame, Trim, Delete, Layers, Text
    // -------------------------------------------------------------------------

    fun splitAtPlayhead() {
        stopPlayback()
        val outcome = ClipSplitHelper.splitAtPlayhead(_projectState.value)
        when (outcome) {
            is SplitOutcome.Success -> {
                commitMutation { outcome.updatedState }
                notifyUser(outcome.message)
            }
            is SplitOutcome.Rejected -> notifyUser(outcome.message)
        }
    }

    fun freezeFrameAtPlayhead() {
        stopPlayback()
        val st = _projectState.value
        val t = st.playheadMs

        scope.launch(Dispatchers.IO) {
            val sel = st.selection
            if (sel is SelectionTarget.OverlayItemTarget) {
                val found = st.selectedOverlayItem() ?: return@launch
                val (track, item) = found
                val uri = item.uriString ?: run {
                    notifyUser(
                        if (item.type == OverlayType.PARTICLES) "Partículas não têm quadro para congelar."
                        else "Congelar funciona em vídeos e fotos."
                    )
                    return@launch
                }
                val localOut = (t - item.startMs).coerceAtLeast(0L)
                val srcOff = if (item.type == OverlayType.VIDEO) {
                    ReversePlaybackMath.sourceOffsetMs(
                        st.mapOutputToSourceOffsetMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs, localOut),
                        item.rawTrimDurationMs,
                        item.reversed
                    )
                } else 0L
                val exactSrc = item.trimStartMs + srcOff
                val frameMs = ReversePlaybackMath.frameSampleTimeMs(item.trimStartMs, item.trimEndMs, srcOff, item.reversed && item.type == OverlayType.VIDEO)
                val frame = DesktopClipPlaybackFx.extractClipFrame(File(uri), frameMs, item.trimStartMs, maxDim = 1080)
                    ?: run { notifyUser("Não foi possível capturar o quadro."); return@launch }
                val pngFile = File(DesktopPaths.freezeDir, "freeze_${System.currentTimeMillis()}.png")
                DesktopMediaEngine.savePng(frame, pngFile)
                var rifeDropped = false
                commitMutation { cur ->
                    FreezeFrameHelper.insertOverlayTrackFreeze(
                        state = cur,
                        trackId = track.id,
                        itemId = item.id,
                        playheadMs = t,
                        exactSourceMs = exactSrc,
                        freezeUriString = pngFile.absolutePath
                    ).also { next ->
                        fun rifeOf(s: ProjectState) =
                            s.overlayTracks.firstOrNull { it.id == track.id }?.items?.firstOrNull { it.id == item.id }?.rifeFrames
                        rifeDropped = rifeOf(cur) != null && rifeOf(next) == null
                    }
                }
                notifyUser("Quadro congelado inserido na camada!" + if (rifeDropped) ReversePlaybackMath.RIFE_DROPPED_NOTE else "")
                return@launch
            }

            val active = st.activeMainClipAt(t) ?: run {
                notifyUser("Posicione a agulha sobre um vídeo para congelar.")
                return@launch
            }
            val (clip, clipStart) = active
            val localOut = (t - clipStart).coerceAtLeast(0L)
            val srcOff = if (clip.kind == MediaKind.VIDEO) {
                ReversePlaybackMath.sourceOffsetMs(
                    st.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStart, localOut),
                    clip.rawTrimDurationMs,
                    clip.reversed
                )
            } else 0L
            val exactSrc = clip.trimStartMs + srcOff
            val frameMs = ReversePlaybackMath.frameSampleTimeMs(clip.trimStartMs, clip.trimEndMs, srcOff, clip.reversed && clip.kind == MediaKind.VIDEO)
            val frame = DesktopClipPlaybackFx.extractClipFrame(File(clip.uriString), frameMs, clip.trimStartMs, maxDim = 1080)
                ?: run { notifyUser("Não foi possível capturar o quadro."); return@launch }
            val pngFile = File(DesktopPaths.freezeDir, "freeze_${System.currentTimeMillis()}.png")
            DesktopMediaEngine.savePng(frame, pngFile)
            var rifeDropped = false
            commitMutation { cur ->
                FreezeFrameHelper.insertMainTrackFreeze(
                    state = cur,
                    clipId = clip.id,
                    playheadMs = t,
                    exactSourceMs = exactSrc,
                    freezeUriString = pngFile.absolutePath,
                    freezeThumbPath = pngFile.absolutePath
                ).also { next ->
                    fun rifeOf(s: ProjectState) = s.mainClips.firstOrNull { it.id == clip.id }?.rifeFrames
                    rifeDropped = rifeOf(cur) != null && rifeOf(next) == null
                }
            }
            notifyUser("Foto congelada (3s) inserida na trilha principal!" + if (rifeDropped) ReversePlaybackMath.RIFE_DROPPED_NOTE else "")
        }
    }

    fun trimSelectedClip(newTrimStartMs: Long, newTrimEndMs: Long) {
        val sel = _projectState.value.selection
        commitMutation { st ->
            when (sel) {
                is SelectionTarget.MainClipTarget -> st.copy(
                    mainClips = st.mainClips.map { c ->
                        if (c.id == sel.clipId) {
                            val s = newTrimStartMs.coerceIn(0L, (c.sourceDurationMs - 100L).coerceAtLeast(0L))
                            val e = newTrimEndMs.coerceIn(s + 100L, c.sourceDurationMs.coerceAtLeast(s + 100L))
                            c.copy(trimStartMs = s, trimEndMs = e)
                        } else c
                    }
                )
                is SelectionTarget.AudioClipTarget -> st.copy(
                    audioClips = st.audioClips.map { c ->
                        if (c.id == sel.clipId) {
                            val s = newTrimStartMs.coerceIn(0L, (c.sourceDurationMs - 100L).coerceAtLeast(0L))
                            val e = newTrimEndMs.coerceIn(s + 100L, c.sourceDurationMs.coerceAtLeast(s + 100L))
                            c.copy(trimStartMs = s, trimEndMs = e)
                        } else c
                    }
                )
                is SelectionTarget.OverlayItemTarget -> st.copy(
                    overlayTracks = st.overlayTracks.map { tr ->
                        if (tr.id == sel.trackId) tr.copy(
                            items = tr.items.map { item ->
                                if (item.id == sel.itemId) {
                                    val s = newTrimStartMs.coerceIn(0L, (item.sourceDurationMs - 100L).coerceAtLeast(0L))
                                    val e = newTrimEndMs.coerceIn(s + 100L, item.sourceDurationMs.coerceAtLeast(s + 100L))
                                    item.copy(trimStartMs = s, trimEndMs = e)
                                } else item
                            }
                        ) else tr
                    }
                )
                else -> st
            }
        }
    }

    fun deleteSelected() {
        stopPlayback()
        val current = _projectState.value
        val label: String? = when (val sel = current.selection) {
            is SelectionTarget.MainClipTarget -> {
                if (current.mainClips.none { it.id == sel.clipId }) null
                else {
                    commitMutation { st ->
                        st.copy(mainClips = st.mainClips.filterNot { it.id == sel.clipId }, selection = SelectionTarget.None)
                    }
                    "Clipe principal excluído."
                }
            }
            is SelectionTarget.AudioClipTarget -> {
                if (current.audioClips.none { it.id == sel.clipId }) null
                else {
                    commitMutation { st ->
                        st.copy(audioClips = st.audioClips.filterNot { it.id == sel.clipId }, selection = SelectionTarget.None)
                    }
                    "Áudio excluído."
                }
            }
            is SelectionTarget.OverlayItemTarget -> {
                val targetItem = current.overlayTracks.asSequence()
                    .flatMap { it.items.asSequence() }
                    .firstOrNull { it.id == sel.itemId }
                if (targetItem == null) null
                else {
                    commitMutation { st ->
                        st.copy(
                            overlayTracks = st.overlayTracks.map { tr ->
                                tr.copy(items = tr.items.filterNot { it.id == sel.itemId })
                            },
                            selection = SelectionTarget.None
                        )
                    }
                    deletedOverlayMessage(targetItem)
                }
            }
            SelectionTarget.None,
            is SelectionTarget.TrackOnlyTarget -> {
                val fallbackText = if (_activeTool.value == DesktopToolTab.TEXT) {
                    current.activeOverlaysAt(current.playheadMs)
                        .lastOrNull { (_, item) -> item.type == OverlayType.TEXT }
                } else null
                if (fallbackText != null) {
                    val targetId = fallbackText.second.id
                    commitMutation { st ->
                        st.copy(
                            overlayTracks = st.overlayTracks.map { tr ->
                                tr.copy(items = tr.items.filterNot { it.id == targetId })
                            },
                            selection = SelectionTarget.None
                        )
                    }
                    "Texto excluído."
                } else null
            }
        }
        revalidateParticlePick()
        val trackStopped = cancelTrackOfRemovedEmitter()
        if (label != null) {
            notifyDeleted(if (trackStopped) "$label O rastreamento foi cancelado." else label)
        }
    }

    fun deleteOverlayItem(trackId: String? = null, itemId: String) {
        stopPlayback()
        val current = _projectState.value
        val targetItem = current.overlayTracks.asSequence()
            .filter { trackId == null || it.id == trackId }
            .flatMap { it.items.asSequence() }
            .firstOrNull { it.id == itemId }
            ?: current.overlayTracks.asSequence()
                .flatMap { it.items.asSequence() }
                .firstOrNull { it.id == itemId }
            ?: return
        commitMutation { st ->
            val updatedTracks = st.overlayTracks.map { tr ->
                tr.copy(items = tr.items.filterNot { it.id == itemId })
            }
            val clearedSel = when (val sel = st.selection) {
                is SelectionTarget.OverlayItemTarget ->
                    if (sel.itemId == itemId) SelectionTarget.None else sel
                else -> sel
            }
            st.copy(overlayTracks = updatedTracks, selection = clearedSel)
        }
        revalidateParticlePick()
        val trackStopped = cancelTrackOfRemovedEmitter()
        notifyDeleted(deletedOverlayMessage(targetItem) + if (trackStopped) " O rastreamento foi cancelado." else "")
    }

    fun duplicateSelected() {
        val sel = _projectState.value.selection
        when (sel) {
            is SelectionTarget.MainClipTarget -> commitMutation { st ->
                val clip = st.mainClips.firstOrNull { it.id == sel.clipId } ?: return@commitMutation st
                val copy = clip.copy(id = UUID.randomUUID().toString())
                st.copy(
                    mainClips = st.mainClips.flatMap { if (it.id == clip.id) listOf(it, copy) else listOf(it) },
                    selection = SelectionTarget.MainClipTarget(copy.id)
                )
            }
            is SelectionTarget.AudioClipTarget -> commitMutation { st ->
                val clip = st.audioClips.firstOrNull { it.id == sel.clipId } ?: return@commitMutation st
                val copy = clip.copy(id = UUID.randomUUID().toString(), startMs = clip.endMs)
                st.copy(audioClips = st.audioClips + copy, selection = SelectionTarget.AudioClipTarget(copy.id))
            }
            is SelectionTarget.OverlayItemTarget -> commitMutation { st ->
                val found = st.selectedOverlayItem() ?: return@commitMutation st
                val (track, item) = found
                val copy = item.copy(
                    id = UUID.randomUUID().toString(),
                    startMs = st.effectiveEndMs(item),
                    // A copied emitter gets its own randomness, so the two layers do not move in lockstep.
                    particles = item.particles?.let { it.copy(seed = newParticleSeed(avoid = it.seed)) }
                )
                st.copy(
                    overlayTracks = st.overlayTracks.map { tr ->
                        if (tr.id == track.id) tr.copy(items = tr.items + copy) else tr
                    },
                    selection = SelectionTarget.OverlayItemTarget(track.id, copy.id)
                )
            }
            else -> return
        }
        notifyUser("Item duplicado!")
    }

    fun moveAudioClipStart(clipId: String, newStartMs: Long) {
        commitMutation(recordUndo = false) { st ->
            st.copy(audioClips = st.audioClips.map { if (it.id == clipId) it.copy(startMs = newStartMs.coerceAtLeast(0L)) else it })
        }
    }

    fun moveOverlayItemStart(trackId: String, itemId: String, newStartMs: Long) {
        commitMutation(recordUndo = false) { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.id == trackId) tr.copy(items = tr.items.map { if (it.id == itemId) it.copy(startMs = newStartMs.coerceAtLeast(0L)) else it })
                else tr
            })
        }
    }

    fun updateOverlayTransform(
        trackId: String,
        itemId: String,
        offsetX: Float? = null,
        offsetY: Float? = null,
        scale: Float? = null,
        rotation: Float? = null,
        opacity: Float? = null,
        recordUndo: Boolean = false
    ) {
        commitMutation(recordUndo = recordUndo) { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.id == trackId) tr.copy(items = tr.items.map { it ->
                    if (it.id == itemId) {
                        val curT = it.resolvedTransform()
                        val effDur = st.effectiveDurationMs(it)
                        val localMs = (st.playheadMs - it.startMs).coerceIn(0L, effDur)
                        val curPose = curT.evaluateAt(localMs)
                        val nx = (offsetX ?: curPose.offsetX).coerceIn(-1.0f, 1.0f)
                        val ny = (offsetY ?: curPose.offsetY).coerceIn(-1.0f, 1.0f)
                        val ns = (scale ?: curPose.scale).coerceIn(0.1f, 5.0f)
                        val nr = rotation ?: curPose.rotationDeg
                        val no = (opacity ?: curPose.opacity).coerceIn(0f, 1f)
                        val nextT = if (curT.hasKeyframes()) {
                            val nearEasing = curT.nearestKeyframeAt(localMs)?.easing ?: TransformEasing.EASE_IN_OUT
                            curT.upsertKeyframe(
                                TransformKeyframe(
                                    timeMs = localMs,
                                    offsetX = nx,
                                    offsetY = ny,
                                    scale = ns,
                                    rotationDeg = nr,
                                    opacity = no,
                                    easing = nearEasing
                                )
                            )
                        } else {
                            curT.copy(
                                baseOffsetX = nx,
                                baseOffsetY = ny,
                                baseScale = ns,
                                baseRotationDeg = nr,
                                baseOpacity = no
                            )
                        }
                        it.copy(
                            offsetX = nx,
                            offsetY = ny,
                            scale = ns,
                            rotationDeg = nr,
                            opacity = no,
                            transform = nextT
                        )
                    } else it
                }) else tr
            })
        }
    }

    fun addOverlayTrack() {
        commitMutation { st ->
            val idx = st.overlayTracks.size + 1
            st.copy(overlayTracks = st.overlayTracks + OverlayTrack(name = "Camada $idx"))
        }
    }

    fun toggleOverlayTrackVisibility(trackId: String) {
        commitMutation { st ->
            st.copy(overlayTracks = st.overlayTracks.map { if (it.id == trackId) it.copy(isVisible = !it.isVisible) else it })
        }
    }

    fun addTextOverlay(text: String = "Seu texto aqui") {
        val playhead = _projectState.value.playheadMs
        val item = OverlayItem(
            type = OverlayType.TEXT,
            displayName = text.take(24),
            startMs = playhead,
            sourceDurationMs = 3_500L,
            trimStartMs = 0L,
            trimEndMs = 3_500L,
            offsetY = 0.25f,
            textStyle = TextStyleConfig(text = text)
        )
        commitMutation { st ->
            val tracks = st.overlayTracks.ifEmpty { listOf(OverlayTrack(name = "Camada 1")) }
            val first = tracks.first()
            st.copy(
                overlayTracks = listOf(first.copy(items = first.items + item)) + tracks.drop(1),
                selection = SelectionTarget.OverlayItemTarget(first.id, item.id)
            )
        }
        _activeTool.value = DesktopToolTab.TEXT
    }

    fun updateSelectedTextStyle(transform: (TextStyleConfig) -> TextStyleConfig) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation(recordUndo = false) { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.id == sel.trackId) tr.copy(items = tr.items.map { item ->
                    if (item.id == sel.itemId && item.type == OverlayType.TEXT) {
                        val updated = transform(item.textStyle ?: TextStyleConfig())
                        item.copy(displayName = updated.text.take(26).ifBlank { "Texto" }, textStyle = updated)
                    } else item
                }) else tr
            })
        }
    }

    /** Applies a ready-made look to the selected text (its words are kept) or adds a new styled text. */
    fun applyTextStylePreset(preset: TextStylePreset) {
        val hasSelectedText = _projectState.value.selectedOverlayItem()?.second?.type == OverlayType.TEXT
        if (!hasSelectedText) addTextOverlay("Novo Título")
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation(recordUndo = hasSelectedText) { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.id == sel.trackId) tr.copy(items = tr.items.map { item ->
                    if (item.id == sel.itemId && item.type == OverlayType.TEXT) {
                        item.copy(textStyle = TextStylePresets.applyTo(preset, item.textStyle ?: TextStyleConfig()))
                    } else item
                }) else tr
            })
        }
        notifyUser("Estilo \"${preset.label}\" aplicado")
    }

    // -------------------------------------------------------------------------
    // Phase 1: Media Transitions & Overlay Animations (In / Out / Loop)
    // -------------------------------------------------------------------------

    fun selectTransitionCut(clipIndex: Int) {
        val st = _projectState.value
        if (clipIndex !in 0 until st.mainClips.lastIndex) return
        val fromClip = st.mainClips[clipIndex]
        val cutMs = st.mainClipStartMs(fromClip.id) + st.effectiveDurationMs(fromClip, st.mainClipStartMs(fromClip.id))
        stopPlayback()
        _projectState.update {
            it.copy(
                selection = SelectionTarget.MainClipTarget(fromClip.id),
                playheadMs = cutMs
            )
        }
        _activeTool.value = DesktopToolTab.TRANSITION
    }

    fun setMainClipTransition(clipId: String, transition: ClipTransition?) {
        val sanitized = transition?.takeIf { it.isActive() }?.let {
            it.copy(durationMs = it.durationMs.coerceIn(ClipTransition.MIN_DURATION_MS, ClipTransition.MAX_DURATION_MS))
        }
        commitMutation { st ->
            st.copy(mainClips = st.mainClips.map { clip ->
                if (clip.id == clipId) clip.copy(transitionOut = sanitized) else clip
            })
        }
    }

    fun applyTransitionToAllCuts(transition: ClipTransition) {
        val sanitized = transition.takeIf { it.isActive() }?.let {
            it.copy(durationMs = it.durationMs.coerceIn(ClipTransition.MIN_DURATION_MS, ClipTransition.MAX_DURATION_MS))
        }
        commitMutation { st ->
            val lastIdx = st.mainClips.lastIndex
            st.copy(mainClips = st.mainClips.mapIndexed { idx, clip ->
                if (idx < lastIdx) clip.copy(transitionOut = sanitized) else clip.copy(transitionOut = null)
            })
        }
        notifyUser(if (sanitized != null) "Transição aplicada em todos os cortes!" else "Transições removidas de todos os cortes.")
    }

    fun setSelectedOverlayAnimation(animation: OverlayAnimationConfig) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.id == sel.trackId) tr.copy(items = tr.items.map { item ->
                    if (item.id == sel.itemId) item.copy(animation = animation) else item
                }) else tr
            })
        }
    }

    // -------------------------------------------------------------------------
    // Clip functions: reverse playback, audio fades and video fades (to/from black)
    // -------------------------------------------------------------------------

    enum class ClipFunctionsTargetKind { MAIN, AUDIO, OVERLAY }

    data class DesktopClipFunctionsTarget(
        val id: String,
        val label: String,
        val kind: ClipFunctionsTargetKind,
        val canReverse: Boolean,
        val hasAudio: Boolean,
        val reversed: Boolean,
        val audioFadeInMs: Long,
        val audioFadeOutMs: Long,
        val videoFadeInMs: Long,
        val videoFadeOutMs: Long,
        val durationMs: Long
    )

    private var lastClipFunctionsUndoKey: String? = null
    private var lastClipFunctionsUndoAtMs = 0L

    /** Slider drags arrive as many small edits; keep them as one undo step per target + field. */
    private fun shouldRecordClipFunctionsUndo(key: String): Boolean {
        val now = System.currentTimeMillis()
        val record = key != lastClipFunctionsUndoKey || now - lastClipFunctionsUndoAtMs > 900L
        lastClipFunctionsUndoKey = key
        lastClipFunctionsUndoAtMs = now
        return record
    }

    /**
     * The selected clip/layer/audio. With [playheadFallback] (Volume panel) an unselected timeline falls
     * back to the main clip under the playhead, like the volume controls do.
     */
    fun resolveClipFunctionsTarget(
        st: ProjectState = _projectState.value,
        playheadFallback: Boolean = false
    ): DesktopClipFunctionsTarget? {
        st.selectedOverlayItem()?.let { (_, item) ->
            val isVideo = item.type == OverlayType.VIDEO
            return DesktopClipFunctionsTarget(
                id = item.id,
                label = "${overlayTargetPrefix(item)}: ${item.displayName}",
                kind = ClipFunctionsTargetKind.OVERLAY,
                canReverse = isVideo,
                hasAudio = isVideo,
                reversed = item.reversed,
                audioFadeInMs = item.audioFadeInMs,
                audioFadeOutMs = item.audioFadeOutMs,
                videoFadeInMs = item.videoFadeInMs,
                videoFadeOutMs = item.videoFadeOutMs,
                durationMs = st.effectiveDurationMs(item)
            )
        }
        st.selectedAudioClip()?.let { ac ->
            return DesktopClipFunctionsTarget(
                id = ac.id,
                label = "Áudio: ${ac.displayName}",
                kind = ClipFunctionsTargetKind.AUDIO,
                canReverse = false,
                hasAudio = true,
                reversed = false,
                audioFadeInMs = ac.audioFadeInMs,
                audioFadeOutMs = ac.audioFadeOutMs,
                videoFadeInMs = 0L,
                videoFadeOutMs = 0L,
                durationMs = ac.durationMs
            )
        }
        val clip = st.selectedMainClip()
            ?: (if (playheadFallback) st.activeMainClipAt(st.playheadMs)?.first else null)
            ?: return null
        val isVideo = clip.kind == MediaKind.VIDEO
        return DesktopClipFunctionsTarget(
            id = clip.id,
            label = "Principal: ${clip.displayName}",
            kind = ClipFunctionsTargetKind.MAIN,
            canReverse = isVideo,
            hasAudio = isVideo,
            reversed = clip.reversed,
            audioFadeInMs = clip.audioFadeInMs,
            audioFadeOutMs = clip.audioFadeOutMs,
            videoFadeInMs = clip.videoFadeInMs,
            videoFadeOutMs = clip.videoFadeOutMs,
            durationMs = st.effectiveDurationMs(clip, st.mainClipStartMs(clip.id))
        )
    }

    private fun mutateClipFunctionsTarget(
        target: DesktopClipFunctionsTarget,
        recordUndo: Boolean,
        mainFn: (MainClip) -> MainClip,
        audioFn: (AudioClip) -> AudioClip,
        overlayFn: (OverlayItem) -> OverlayItem
    ) {
        commitMutation(recordUndo = recordUndo) { st ->
            when (target.kind) {
                ClipFunctionsTargetKind.MAIN -> st.copy(mainClips = st.mainClips.map { if (it.id == target.id) mainFn(it) else it })
                ClipFunctionsTargetKind.AUDIO -> st.copy(audioClips = st.audioClips.map { if (it.id == target.id) audioFn(it) else it })
                ClipFunctionsTargetKind.OVERLAY -> st.copy(overlayTracks = st.overlayTracks.map { tr ->
                    tr.copy(items = tr.items.map { if (it.id == target.id) overlayFn(it) else it })
                })
            }
        }
    }

    fun setSelectedClipReversed(reversed: Boolean) {
        val target = resolveClipFunctionsTarget() ?: return
        if (!target.canReverse) {
            notifyUser("Só vídeos podem ser revertidos.")
            return
        }
        if (target.reversed == reversed) return
        stopPlayback()
        mutateClipFunctionsTarget(
            target,
            recordUndo = true,
            mainFn = { it.copy(reversed = reversed) },
            audioFn = { it },
            overlayFn = { it.copy(reversed = reversed) }
        )
        notifyUser(if (reversed) "Clipe revertido: agora toca de trás para frente." else "Clipe de volta à reprodução normal.")
    }

    fun setSelectedVideoFade(fadeInMs: Long? = null, fadeOutMs: Long? = null) {
        val target = resolveClipFunctionsTarget() ?: return
        if (target.kind == ClipFunctionsTargetKind.AUDIO) return
        val fi = fadeInMs?.let(ClipFadeMath::sanitizeFadeMs)
        val fo = fadeOutMs?.let(ClipFadeMath::sanitizeFadeMs)
        val field = when {
            fi != null && fo != null -> "both"
            fi != null -> "in"
            else -> "out"
        }
        mutateClipFunctionsTarget(
            target,
            recordUndo = shouldRecordClipFunctionsUndo("${target.id}:video:$field"),
            mainFn = { it.copy(videoFadeInMs = fi ?: it.videoFadeInMs, videoFadeOutMs = fo ?: it.videoFadeOutMs) },
            audioFn = { it },
            overlayFn = { it.copy(videoFadeInMs = fi ?: it.videoFadeInMs, videoFadeOutMs = fo ?: it.videoFadeOutMs) }
        )
    }

    fun setSelectedAudioFade(fadeInMs: Long? = null, fadeOutMs: Long? = null) {
        val target = resolveClipFunctionsTarget(playheadFallback = true) ?: return
        if (!target.hasAudio) return
        val fi = fadeInMs?.let(ClipFadeMath::sanitizeFadeMs)
        val fo = fadeOutMs?.let(ClipFadeMath::sanitizeFadeMs)
        val field = when {
            fi != null && fo != null -> "both"
            fi != null -> "in"
            else -> "out"
        }
        mutateClipFunctionsTarget(
            target,
            recordUndo = shouldRecordClipFunctionsUndo("${target.id}:audio:$field"),
            mainFn = { it.copy(audioFadeInMs = fi ?: it.audioFadeInMs, audioFadeOutMs = fo ?: it.audioFadeOutMs) },
            audioFn = { it.copy(audioFadeInMs = fi ?: it.audioFadeInMs, audioFadeOutMs = fo ?: it.audioFadeOutMs) },
            overlayFn = { it.copy(audioFadeInMs = fi ?: it.audioFadeInMs, audioFadeOutMs = fo ?: it.audioFadeOutMs) }
        )
    }

    // -------------------------------------------------------------------------
    // Color management: LOG / Apple Log / HLG input profiles and .cube LUTs
    // -------------------------------------------------------------------------

    data class DesktopColorTarget(
        val label: String,
        val isOverlay: Boolean,
        val config: ColorManagementConfig
    )

    private val _lutLibrary = MutableStateFlow(DesktopLutLibrary.listLibrary())
    val lutLibrary: StateFlow<List<DesktopLutEntry>> = _lutLibrary.asStateFlow()

    private var pendingLogNotice: LogProfile? = null

    private fun autoColorManagement(probe: MediaProbeResult): ColorManagementConfig {
        if (probe.colorProfile == LogProfile.REC709) return ColorManagementConfig()
        pendingLogNotice = probe.colorProfile
        return ColorManagementConfig(inputProfile = probe.colorProfile, autoDetected = true)
    }

    fun resolveColorTarget(st: ProjectState = _projectState.value): DesktopColorTarget? {
        st.selectedOverlayItem()?.second?.takeIf { it.hasColorManagedPicture() }?.let { item ->
            return DesktopColorTarget("Camada: ${item.displayName}", isOverlay = true, config = item.colorManagement)
        }
        val mainClip = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull()
            ?: return null
        return DesktopColorTarget("Principal: ${mainClip.displayName}", isOverlay = false, config = mainClip.colorManagement)
    }

    fun setSelectedColorManagement(config: ColorManagementConfig, recordUndo: Boolean = true) {
        val st = _projectState.value
        val ovSel = st.selection as? SelectionTarget.OverlayItemTarget
        val selectedType = st.selectedOverlayItem()?.second?.type
        if (ovSel != null && selectedType != OverlayType.TEXT && selectedType != OverlayType.PARTICLES) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(overlayTracks = cur.overlayTracks.map { tr ->
                    if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                        if (item.id == ovSel.itemId) item.copy(colorManagement = config) else item
                    }) else tr
                })
            }
            return
        }
        val targetMain = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(colorManagement = config) else c
            })
        }
    }

    /**
     * Copies [config] to every video/photo clip whose input profile matches it (or to all clips when
     * [sameProfileOnly] is false), so a whole Apple Log shoot gets the same LUT in one click.
     */
    fun applyColorManagementToAll(config: ColorManagementConfig, sameProfileOnly: Boolean) {
        var count = 0
        commitMutation { cur ->
            fun matches(cm: ColorManagementConfig) = !sameProfileOnly || cm.inputProfile == config.inputProfile
            cur.copy(
                mainClips = cur.mainClips.map { c ->
                    if (matches(c.colorManagement)) { count++; c.copy(colorManagement = config) } else c
                },
                overlayTracks = cur.overlayTracks.map { tr ->
                    tr.copy(items = tr.items.map { item ->
                        if (item.hasColorManagedPicture() && matches(item.colorManagement)) {
                            count++; item.copy(colorManagement = config)
                        } else item
                    })
                }
            )
        }
        notifyUser("Cor aplicada em $count clipe(s).")
    }

    fun openImportLutDialog() {
        scope.launch(Dispatchers.IO) {
            val files = ZorinFileDialogs.openFiles(
                title = "Importar LUT (.cube)",
                filterLabel = "LUT 3D (.cube)",
                extensions = listOf("cube")
            )
            val file = files.firstOrNull() ?: return@launch
            importLutFile(file)
        }
    }

    fun importLutFile(file: File) {
        scope.launch(Dispatchers.IO) {
            val result = runCatching { DesktopLutLibrary.importIntoLibrary(file) }
            result.onSuccess { stored ->
                _lutLibrary.value = DesktopLutLibrary.listLibrary()
                val cur = resolveColorTarget()?.config ?: ColorManagementConfig()
                setSelectedColorManagement(
                    cur.copy(lutPath = stored.absolutePath, lutName = stored.nameWithoutExtension, lutIntensity = 1f)
                )
                notifyUser("LUT '${stored.nameWithoutExtension}' aplicada.")
            }.onFailure { e ->
                notifyUser("Não foi possível abrir a LUT: ${e.message ?: file.name}")
            }
        }
    }

    fun removeLutFromLibrary(path: String) {
        DesktopLutLibrary.delete(path)
        _lutLibrary.value = DesktopLutLibrary.listLibrary()
    }

    // -------------------------------------------------------------------------
    // Phase 2: Video Effects, Masks, Blend Modes & Instant Chroma Key
    // -------------------------------------------------------------------------

    data class DesktopVisualFxTarget(
        val label: String,
        val isOverlay: Boolean,
        val videoEffect: VideoEffectConfig,
        val mask: MaskConfig,
        val chromaKey: ChromaKeyConfig,
        val blendMode: BlendModeType,
        val opacity: Float
    )

    fun resolveVisualFxTarget(st: ProjectState = _projectState.value): DesktopVisualFxTarget? {
        val ovPair = st.selectedOverlayItem()
        if (ovPair != null) {
            val item = ovPair.second
            return DesktopVisualFxTarget(
                label = "${overlayTargetPrefix(item)}: ${item.displayName}",
                isOverlay = true,
                videoEffect = item.videoEffect,
                mask = item.mask,
                chromaKey = item.chromaKey,
                blendMode = item.blendMode,
                opacity = item.opacity
            )
        }
        val mainClip = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull()
        if (mainClip != null) {
            return DesktopVisualFxTarget(
                label = "Principal: ${mainClip.displayName}",
                isOverlay = false,
                videoEffect = mainClip.videoEffect,
                mask = mainClip.mask,
                chromaKey = mainClip.chromaKey,
                blendMode = BlendModeType.NORMAL,
                opacity = 1f
            )
        }
        return null
    }

    fun setSelectedVideoEffect(effect: VideoEffectConfig, recordUndo: Boolean = true) {
        val st = _projectState.value
        val ovSel = st.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(overlayTracks = cur.overlayTracks.map { tr ->
                    if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                        if (item.id == ovSel.itemId) item.copy(videoEffect = effect) else item
                    }) else tr
                })
            }
            return
        }
        val targetMain = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(videoEffect = effect) else c
            })
        }
    }

    fun applyVideoEffectToAllMainClips(effect: VideoEffectConfig) {
        commitMutation { cur ->
            cur.copy(mainClips = cur.mainClips.map { it.copy(videoEffect = effect) })
        }
        notifyUser(if (effect.isActive()) "Efeito '${effect.type.label}' aplicado em todos os clipes!" else "Efeitos removidos da faixa principal.")
    }

    fun setSelectedMask(mask: MaskConfig, recordUndo: Boolean = true) {
        val st = _projectState.value
        val ovSel = st.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(overlayTracks = cur.overlayTracks.map { tr ->
                    if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                        if (item.id == ovSel.itemId) item.copy(mask = mask) else item
                    }) else tr
                })
            }
            return
        }
        val targetMain = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(mask = mask) else c
            })
        }
    }

    fun setSelectedChromaKey(chromaKey: ChromaKeyConfig, recordUndo: Boolean = true) {
        val st = _projectState.value
        val ovSel = st.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(overlayTracks = cur.overlayTracks.map { tr ->
                    if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                        if (item.id == ovSel.itemId) item.copy(chromaKey = chromaKey) else item
                    }) else tr
                })
            }
            return
        }
        val targetMain = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(chromaKey = chromaKey) else c
            })
        }
    }

    fun setSelectedOverlayBlendMode(blendMode: BlendModeType) {
        val ovSel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation { cur ->
            cur.copy(overlayTracks = cur.overlayTracks.map { tr ->
                if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                    if (item.id == ovSel.itemId) item.copy(blendMode = blendMode) else item
                }) else tr
            })
        }
    }

    // -------------------------------------------------------------------------
    // Phase 3: Motion Keyframes (Position/Scale/Rotation/Opacity), Flip/Rotate/Crop & Canvas Background
    // -------------------------------------------------------------------------

    fun resolveTransformTarget(st: ProjectState = _projectState.value): DesktopTransformTarget? {
        val ov = st.selectedOverlayItem()
        if (ov != null) {
            val (track, item) = ov
            val effDur = st.effectiveDurationMs(item)
            val localMs = (st.playheadMs - item.startMs).coerceIn(0L, effDur)
            val resolved = item.resolvedTransform()
            return DesktopTransformTarget(
                label = "${overlayTargetPrefix(item)}: ${item.displayName}",
                isOverlay = true,
                isText = item.type == OverlayType.TEXT,
                clipId = item.id,
                trackId = track.id,
                clipStartMs = item.startMs,
                clipDurationMs = effDur,
                localTimeMs = localMs,
                transform = resolved,
                evaluated = resolved.evaluateAt(localMs),
                isParticles = item.type == OverlayType.PARTICLES
            )
        }
        val mainPair = (st.selection as? SelectionTarget.MainClipTarget)?.let { t ->
            st.mainClips.firstOrNull { it.id == t.clipId }?.let { it to st.mainClipStartMs(it.id) }
        } ?: st.activeMainClipAt(st.playheadMs) ?: st.mainClips.firstOrNull()?.let { it to 0L }
        if (mainPair != null) {
            val (clip, clipStart) = mainPair
            val effDur = st.effectiveDurationMs(clip, clipStart)
            val localMs = (st.playheadMs - clipStart).coerceIn(0L, effDur)
            return DesktopTransformTarget(
                label = "Principal: ${clip.displayName}",
                isOverlay = false,
                isText = false,
                clipId = clip.id,
                trackId = null,
                clipStartMs = clipStart,
                clipDurationMs = effDur,
                localTimeMs = localMs,
                transform = clip.transform,
                evaluated = clip.transform.evaluateAt(localMs)
            )
        }
        return null
    }

    private fun mutateSelectedTransform(
        recordUndo: Boolean,
        block: (DesktopTransformTarget, ClipTransformData) -> ClipTransformData
    ) {
        commitMutation(recordUndo = recordUndo) { st ->
            val target = resolveTransformTarget(st) ?: return@commitMutation st
            val nextTransform = block(target, target.transform)
            if (target.isOverlay && target.trackId != null) {
                val poseAtPlayhead = nextTransform.evaluateAt(target.localTimeMs)
                st.copy(overlayTracks = st.overlayTracks.map { tr ->
                    if (tr.id == target.trackId) tr.copy(items = tr.items.map { item ->
                        if (item.id == target.clipId) item.copy(
                            offsetX = poseAtPlayhead.offsetX,
                            offsetY = poseAtPlayhead.offsetY,
                            scale = poseAtPlayhead.scale,
                            rotationDeg = poseAtPlayhead.rotationDeg,
                            opacity = poseAtPlayhead.opacity,
                            transform = nextTransform
                        ) else item
                    }) else tr
                })
            } else {
                st.copy(mainClips = st.mainClips.map { c ->
                    if (c.id == target.clipId) c.copy(transform = nextTransform) else c
                })
            }
        }
    }

    fun updateSelectedTransformPose(
        offsetX: Float? = null,
        offsetY: Float? = null,
        scale: Float? = null,
        rotationDeg: Float? = null,
        opacity: Float? = null,
        easing: TransformEasing? = null,
        recordUndo: Boolean = false
    ) {
        mutateSelectedTransform(recordUndo = recordUndo) { target, cur ->
            val t = target.localTimeMs
            val pose = cur.evaluateAt(t)
            val nearKf = cur.nearestKeyframeAt(t)
            val nx = (offsetX ?: pose.offsetX).coerceIn(-1.5f, 1.5f)
            val ny = (offsetY ?: pose.offsetY).coerceIn(-1.5f, 1.5f)
            val ns = (scale ?: pose.scale).coerceIn(0.05f, 6f)
            val nr = rotationDeg ?: pose.rotationDeg
            val no = (opacity ?: pose.opacity).coerceIn(0f, 1f)
            val ne = easing ?: nearKf?.easing ?: TransformEasing.EASE_IN_OUT
            if (cur.hasKeyframes()) {
                cur.upsertKeyframe(
                    TransformKeyframe(
                        timeMs = t,
                        offsetX = nx,
                        offsetY = ny,
                        scale = ns,
                        rotationDeg = nr,
                        opacity = no,
                        easing = ne
                    )
                )
            } else {
                cur.copy(
                    baseOffsetX = nx,
                    baseOffsetY = ny,
                    baseScale = ns,
                    baseRotationDeg = nr,
                    baseOpacity = no
                )
            }
        }
    }

    fun updateSelectedTransformGeometry(
        flipH: Boolean? = null,
        flipV: Boolean? = null,
        rotateQuarterTurns: Int? = null,
        crop: CropRectConfig? = null,
        recordUndo: Boolean = true
    ) {
        mutateSelectedTransform(recordUndo = recordUndo) { _, cur ->
            cur.copy(
                flipHorizontal = flipH ?: cur.flipHorizontal,
                flipVertical = flipV ?: cur.flipVertical,
                rotateQuarterTurns = rotateQuarterTurns?.let { ((it % 4) + 4) % 4 } ?: cur.normalizedQuarterTurns(),
                crop = crop?.sanitized() ?: cur.crop
            )
        }
    }

    fun rotateSelected90Cw() {
        mutateSelectedTransform(recordUndo = true) { _, cur ->
            cur.copy(rotateQuarterTurns = (cur.normalizedQuarterTurns() + 1) % 4)
        }
    }

    fun applySelectedCropPreset(preset: CropAspectPreset) {
        val st = _projectState.value
        val canvasAspect = st.aspectRatio.widthRatio.toFloat() / st.aspectRatio.heightRatio.toFloat()
        mutateSelectedTransform(recordUndo = true) { _, cur ->
            cur.copy(crop = preset.computeCenteredCrop(canvasAspect))
        }
    }

    fun toggleTransformKeyframeAtPlayhead() {
        var toastMsg = ""
        mutateSelectedTransform(recordUndo = true) { target, cur ->
            val t = target.localTimeMs
            if (cur.hasKeyframeAt(t)) {
                toastMsg = "Chave de movimento removida."
                cur.removeKeyframeAt(t)
            } else {
                val pose = cur.evaluateAt(t)
                toastMsg = "Chave de movimento adicionada em ${t}ms!"
                cur.upsertKeyframe(
                    TransformKeyframe(
                        timeMs = t,
                        offsetX = pose.offsetX,
                        offsetY = pose.offsetY,
                        scale = pose.scale,
                        rotationDeg = pose.rotationDeg,
                        opacity = pose.opacity
                    )
                )
            }
        }
        if (toastMsg.isNotEmpty()) notifyUser(toastMsg)
    }

    fun jumpToPreviousTransformKeyframe() {
        val target = resolveTransformTarget() ?: return
        val prev = target.transform.previousKeyframe(target.localTimeMs) ?: return
        seekTo(target.clipStartMs + prev.timeMs)
    }

    fun jumpToNextTransformKeyframe() {
        val target = resolveTransformTarget() ?: return
        val next = target.transform.nextKeyframe(target.localTimeMs) ?: return
        seekTo(target.clipStartMs + next.timeMs)
    }

    fun clearSelectedTransformKeyframes() {
        mutateSelectedTransform(recordUndo = true) { target, cur ->
            cur.clearKeyframes(keepAtTimeMs = target.localTimeMs)
        }
        notifyUser("Todas as chaves de movimento foram limpas.")
    }

    /**
     * The one-click presets [target] takes. A particle emitter takes only the fade: the zoom and pan presets are camera
     * moves on a picture, and their keys (offsets from the frame centre) would throw an emitter to the centre or pull a
     * tracked one off the point it follows.
     */
    fun kenBurnsPresetsFor(target: DesktopTransformTarget): List<KenBurnsPreset> =
        if (target.isParticles) listOf(KenBurnsPreset.FADE_IN) else KenBurnsPreset.entries

    fun applyKenBurnsPreset(preset: KenBurnsPreset) {
        val target = resolveTransformTarget() ?: return
        if (preset !in kenBurnsPresetsFor(target)) return
        mutateSelectedTransform(recordUndo = true) { t, cur ->
            cur.applyKenBurnsPreset(preset, t.clipDurationMs)
        }
        notifyUser("Preset '${preset.label}' aplicado com chaves automáticas!")
    }

    fun resetSelectedTransform() {
        mutateSelectedTransform(recordUndo = true) { _, _ -> ClipTransformData() }
        notifyUser("Transformação e recorte restaurados.")
    }

    fun updateCanvasBackground(recordUndo: Boolean = true, transform: (CanvasBackgroundConfig) -> CanvasBackgroundConfig) {
        commitMutation(recordUndo = recordUndo) { st ->
            st.copy(canvasBackground = transform(st.canvasBackground))
        }
    }

    // -------------------------------------------------------------------------
    // Volume & Speed Automation + Universal Keyframes (◆)
    // -------------------------------------------------------------------------

    fun setVolumeScope(scope: DesktopVolumeScope) { _volumeScope.value = scope }
    fun setSpeedScope(scope: DesktopSpeedScope) { _speedScope.value = scope }

    fun getCurrentVolumeAutomation(st: ProjectState = _projectState.value): Pair<VolumeAutomation, Long> {
        return when (_volumeScope.value) {
            DesktopVolumeScope.MASTER -> st.masterVolume to st.playheadMs
            DesktopVolumeScope.MAIN_TRACK -> st.mainTrackVolume to st.playheadMs
            DesktopVolumeScope.AUDIO_TRACK -> st.audioTrackVolume to st.playheadMs
            DesktopVolumeScope.LAYER_TRACK -> {
                val track = st.selectedOverlayItem()?.first ?: st.overlayTracks.firstOrNull()
                (track?.volumeAutomation ?: VolumeAutomation()) to st.playheadMs
            }
            DesktopVolumeScope.SELECTED_CLIP -> {
                when (val sel = st.selection) {
                    is SelectionTarget.MainClipTarget -> {
                        val clip = st.mainClips.firstOrNull { it.id == sel.clipId }
                        if (clip != null) {
                            val start = st.mainClipStartMs(clip.id)
                            clip.volumeAutomation to (st.playheadMs - start).coerceAtLeast(0L)
                        } else st.masterVolume to st.playheadMs
                    }
                    is SelectionTarget.AudioClipTarget -> {
                        val c = st.audioClips.firstOrNull { it.id == sel.clipId }
                        if (c != null) c.volumeAutomation to (st.playheadMs - c.startMs).coerceAtLeast(0L)
                        else st.audioTrackVolume to st.playheadMs
                    }
                    is SelectionTarget.OverlayItemTarget -> {
                        val item = st.selectedOverlayItem()?.second
                        if (item != null) item.volumeAutomation to (st.playheadMs - item.startMs).coerceAtLeast(0L)
                        else st.masterVolume to st.playheadMs
                    }
                    else -> {
                        val active = st.activeMainClipAt(st.playheadMs)
                        if (active != null) active.first.volumeAutomation to (st.playheadMs - active.second).coerceAtLeast(0L)
                        else st.masterVolume to st.playheadMs
                    }
                }
            }
        }
    }

    fun updateActiveVolume(transform: (VolumeAutomation, Long) -> VolumeAutomation) {
        val scopeMode = _volumeScope.value
        commitMutation(recordUndo = false) { st ->
            when (scopeMode) {
                DesktopVolumeScope.MASTER -> st.copy(masterVolume = transform(st.masterVolume, st.playheadMs))
                DesktopVolumeScope.MAIN_TRACK -> st.copy(mainTrackVolume = transform(st.mainTrackVolume, st.playheadMs))
                DesktopVolumeScope.AUDIO_TRACK -> st.copy(audioTrackVolume = transform(st.audioTrackVolume, st.playheadMs))
                DesktopVolumeScope.LAYER_TRACK -> {
                    val targetId = st.selectedOverlayItem()?.first?.id ?: st.overlayTracks.firstOrNull()?.id ?: return@commitMutation st
                    st.copy(overlayTracks = st.overlayTracks.map { tr ->
                        if (tr.id == targetId) tr.copy(volumeAutomation = transform(tr.volumeAutomation, st.playheadMs)) else tr
                    })
                }
                DesktopVolumeScope.SELECTED_CLIP -> {
                    when (val sel = st.selection) {
                        is SelectionTarget.AudioClipTarget -> st.copy(audioClips = st.audioClips.map { c ->
                            if (c.id == sel.clipId) c.copy(volumeAutomation = transform(c.volumeAutomation, (st.playheadMs - c.startMs).coerceAtLeast(0L))) else c
                        })
                        is SelectionTarget.OverlayItemTarget -> st.copy(overlayTracks = st.overlayTracks.map { tr ->
                            if (tr.id == sel.trackId) tr.copy(items = tr.items.map { item ->
                                if (item.id == sel.itemId) item.copy(volumeAutomation = transform(item.volumeAutomation, (st.playheadMs - item.startMs).coerceAtLeast(0L))) else item
                            }) else tr
                        })
                        else -> {
                            val active = (sel as? SelectionTarget.MainClipTarget)?.let { t ->
                                st.mainClips.firstOrNull { it.id == t.clipId }?.let { it to st.mainClipStartMs(it.id) }
                            } ?: st.activeMainClipAt(st.playheadMs) ?: return@commitMutation st
                            val (clip, clipStart) = active
                            st.copy(mainClips = st.mainClips.map { c ->
                                if (c.id == clip.id) c.copy(volumeAutomation = transform(c.volumeAutomation, (st.playheadMs - clipStart).coerceAtLeast(0L))) else c
                            })
                        }
                    }
                }
            }
        }
    }

    fun getCurrentSpeedAutomation(st: ProjectState = _projectState.value): Pair<SpeedAutomation, Long> {
        if (_speedScope.value == DesktopSpeedScope.PROJECT_GLOBAL) {
            return st.projectSpeed to st.playheadMs
        }
        val sel = st.selection
        if (sel is SelectionTarget.OverlayItemTarget) {
            val item = st.selectedOverlayItem()?.second
            if (item != null && item.type == OverlayType.VIDEO) {
                val localOut = (st.playheadMs - item.startMs).coerceAtLeast(0L)
                val srcOff = st.mapOutputToSourceOffsetMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs, localOut)
                return item.speedAutomation to srcOff
            }
        }
        val active = resolveMainVideoTarget(st)
        if (active != null) {
            val (clip, clipStart) = active
            val localOut = (st.playheadMs - clipStart).coerceAtLeast(0L)
            val srcOff = st.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStart, localOut)
            return clip.speedAutomation to srcOff
        }
        return st.projectSpeed to st.playheadMs
    }

    fun updateActiveSpeed(transform: (SpeedAutomation, Long) -> SpeedAutomation) {
        if (_speedScope.value == DesktopSpeedScope.PROJECT_GLOBAL) {
            commitMutation(recordUndo = false) { st -> st.copy(projectSpeed = transform(st.projectSpeed, st.playheadMs)) }
            return
        }
        commitMutation(recordUndo = false) { st ->
            val sel = st.selection
            if (sel is SelectionTarget.OverlayItemTarget) {
                val item = st.selectedOverlayItem()?.second
                if (item != null && item.type == OverlayType.VIDEO) {
                    val localOut = (st.playheadMs - item.startMs).coerceAtLeast(0L)
                    val srcOff = st.mapOutputToSourceOffsetMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs, localOut)
                    return@commitMutation st.copy(overlayTracks = st.overlayTracks.map { tr ->
                        if (tr.id == sel.trackId) tr.copy(items = tr.items.map { it ->
                            if (it.id == sel.itemId) it.copy(speedAutomation = transform(it.speedAutomation, srcOff), rifeFrames = null) else it
                        }) else tr
                    })
                }
            }
            val active = resolveMainVideoTarget(st) ?: return@commitMutation st
            val (clip, clipStart) = active
            val localOut = (st.playheadMs - clipStart).coerceAtLeast(0L)
            val srcOff = st.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStart, localOut)
            st.copy(mainClips = st.mainClips.map { c ->
                if (c.id == clip.id) c.copy(speedAutomation = transform(c.speedAutomation, srcOff), rifeFrames = null) else c
            })
        }
    }

    fun resolveUniversalKeyframeStatus(st: ProjectState = _projectState.value): DesktopKeyframeStatus {
        return when (_activeTool.value) {
            DesktopToolTab.VOLUME -> {
                val (vol, timeMs) = getCurrentVolumeAutomation(st)
                DesktopKeyframeStatus(true, "Volume", vol.hasKeyframeAt(timeMs), vol.keyframes.size)
            }
            DesktopToolTab.SPEED -> {
                val (spd, srcMs) = getCurrentSpeedAutomation(st)
                DesktopKeyframeStatus(true, "Velocidade", spd.hasKeyframeAt(srcMs), spd.keyframes.size)
            }
            DesktopToolTab.RELIGHT -> {
                val relight = resolveActiveRelightData(st)
                val light = relight?.lights?.firstOrNull { it.id == _relightState.value.selectedLightId } ?: relight?.lights?.firstOrNull()
                val localMs = resolveActiveVisualLocalMs(st)
                if (light != null) {
                    DesktopKeyframeStatus(true, light.name, light.hasKeyframeAt(localMs), light.keyframes.size)
                } else DesktopKeyframeStatus(false, "Chave", false, 0)
            }
            DesktopToolTab.TRANSFORM -> {
                val target = resolveTransformTarget(st)
                if (target != null) {
                    DesktopKeyframeStatus(
                        supported = true,
                        label = "Transformar",
                        hasKeyframeHere = target.transform.hasKeyframeAt(target.localTimeMs),
                        count = target.transform.keyframes.size
                    )
                } else DesktopKeyframeStatus(false, "Chave", false, 0)
            }
            // Particle keys are the emitter's motion keys (position, size, rotation, opacity).
            DesktopToolTab.PARTICLES -> {
                val target = selectedParticleEmitter(st)?.let { resolveTransformTarget(st) }
                if (target != null) {
                    DesktopKeyframeStatus(
                        supported = true,
                        label = "Partícula",
                        hasKeyframeHere = target.transform.hasKeyframeAt(target.localTimeMs),
                        count = target.transform.keyframes.size
                    )
                } else DesktopKeyframeStatus(false, "Chave", false, 0)
            }
            else -> DesktopKeyframeStatus(false, "Chave", false, 0)
        }
    }

    fun toggleUniversalKeyframe() {
        when (_activeTool.value) {
            DesktopToolTab.VOLUME -> updateActiveVolume { vol, t ->
                if (vol.hasKeyframeAt(t)) vol.removeKeyframeAt(t) else vol.upsertKeyframe(t, vol.evaluateGain(t))
            }
            DesktopToolTab.SPEED -> updateActiveSpeed { spd, t ->
                if (spd.hasKeyframeAt(t)) spd.removeKeyframeAt(t) else spd.upsertKeyframe(t, spd.evaluateSpeedAtSource(t))
            }
            DesktopToolTab.RELIGHT -> {
                val st = _projectState.value
                val localMs = resolveActiveVisualLocalMs(st)
                mutateActiveRelight { data ->
                    val targetId = _relightState.value.selectedLightId ?: data.lights.firstOrNull()?.id
                    data.copy(lights = data.lights.map { l ->
                        if (l.id == targetId) {
                            if (l.hasKeyframeAt(localMs)) l.removeKeyframeAt(localMs)
                            else {
                                val p = l.evaluateAt(localMs)
                                l.upsertKeyframe(localMs, p.x, p.y, p.z, p.intensity, p.radius)
                            }
                        } else l
                    })
                }
            }
            DesktopToolTab.TRANSFORM -> toggleTransformKeyframeAtPlayhead()
            DesktopToolTab.PARTICLES -> {
                if (selectedParticleEmitter() != null) toggleTransformKeyframeAtPlayhead()
                else notifyUser("Selecione uma camada de partículas para adicionar chaves (◆).")
            }
            else -> notifyUser("Abra Transformar, Partículas, Volume, Velocidade ou Luz 3D para adicionar chaves (◆).")
        }
    }

    // -------------------------------------------------------------------------
    // Target Resolution Helpers
    // -------------------------------------------------------------------------

    data class ActiveMediaTarget(
        val id: String,
        val displayName: String,
        val filePath: String,
        val isVideo: Boolean,
        val isAudioClip: Boolean,
        val isOverlay: Boolean,
        val trackId: String? = null,
        val clipStartMs: Long = 0L,
        val trimStartMs: Long = 0L,
        val trimEndMs: Long = 0L,
        val speedAutomation: SpeedAutomation = SpeedAutomation(),
        val stems: StemSeparationData? = null,
        val cutout: BackgroundCutoutData? = null,
        val relight: RelightData? = null,
        val enhance: VideoEnhanceData? = null,
        val reframe: AutoReframeData? = null,
        val rife: RifeInterpolationData? = null
    )

    private fun resolveMainVideoTarget(st: ProjectState): Pair<MainClip, Long>? {
        val sel = st.selection as? SelectionTarget.MainClipTarget
        if (sel != null) {
            st.mainClips.firstOrNull { it.id == sel.clipId }?.let { return it to st.mainClipStartMs(it.id) }
        }
        return st.activeMainClipAt(st.playheadMs) ?: st.mainClips.firstOrNull()?.let { it to 0L }
    }

    fun resolveActiveAudioTarget(st: ProjectState = _projectState.value): ActiveMediaTarget? {
        return when (val sel = st.selection) {
            is SelectionTarget.AudioClipTarget -> st.audioClips.firstOrNull { it.id == sel.clipId }?.let {
                ActiveMediaTarget(it.id, it.displayName, it.uriString, false, true, false, null, it.startMs, it.trimStartMs, it.trimEndMs, SpeedAutomation(), it.stems)
            }
            is SelectionTarget.OverlayItemTarget -> st.selectedOverlayItem()?.let { (tr, item) ->
                val uri = item.uriString
                if (item.type == OverlayType.VIDEO && uri != null) {
                    ActiveMediaTarget(item.id, item.displayName, uri, true, false, true, tr.id, item.startMs, item.trimStartMs, item.trimEndMs, item.speedAutomation, item.stems, item.cutout, item.relight, item.enhance, null, item.rifeFrames)
                } else null
            }
            else -> resolveMainVideoTarget(st)?.takeIf { it.first.kind == MediaKind.VIDEO }?.let { (c, start) ->
                ActiveMediaTarget(c.id, c.displayName, c.uriString, true, false, false, null, start, c.trimStartMs, c.trimEndMs, c.speedAutomation, c.stems, c.cutout, c.relight, c.enhance, c.reframe, c.rifeFrames)
            } ?: st.audioClips.firstOrNull()?.let {
                ActiveMediaTarget(it.id, it.displayName, it.uriString, false, true, false, null, it.startMs, it.trimStartMs, it.trimEndMs, SpeedAutomation(), it.stems)
            }
        }
    }

    fun resolveActiveVisualTarget(st: ProjectState = _projectState.value): ActiveMediaTarget? {
        val sel = st.selection
        if (sel is SelectionTarget.OverlayItemTarget) {
            st.selectedOverlayItem()?.let { (tr, item) ->
                val uri = item.uriString
                if (item.type != OverlayType.TEXT && uri != null) {
                    return ActiveMediaTarget(item.id, item.displayName, uri, item.type == OverlayType.VIDEO, false, true, tr.id, item.startMs, item.trimStartMs, item.trimEndMs, item.speedAutomation, item.stems, item.cutout, item.relight, item.enhance, null, item.rifeFrames)
                }
            }
        }
        return resolveMainVideoTarget(st)?.let { (c, start) ->
            ActiveMediaTarget(c.id, c.displayName, c.uriString, c.kind == MediaKind.VIDEO, false, false, null, start, c.trimStartMs, c.trimEndMs, c.speedAutomation, c.stems, c.cutout, c.relight, c.enhance, c.reframe, c.rifeFrames)
        }
    }

    fun resolveActiveVisualLocalMs(st: ProjectState = _projectState.value): Long {
        val target = resolveActiveVisualTarget(st) ?: return 0L
        return (st.playheadMs - target.clipStartMs).coerceAtLeast(0L)
    }

    fun resolveActiveRelightData(st: ProjectState = _projectState.value): RelightData? = resolveActiveVisualTarget(st)?.relight
    fun resolveActiveEnhanceData(st: ProjectState = _projectState.value): VideoEnhanceData? = resolveActiveVisualTarget(st)?.enhance
    fun resolveActiveReframeData(st: ProjectState = _projectState.value): AutoReframeData? = resolveActiveVisualTarget(st)?.reframe

    private fun mutateVisualTarget(recordUndo: Boolean = true, mainFn: (MainClip) -> MainClip, overlayFn: (OverlayItem) -> OverlayItem) {
        val target = resolveActiveVisualTarget() ?: return
        commitMutation(recordUndo = recordUndo) { st ->
            if (target.isOverlay) {
                st.copy(overlayTracks = st.overlayTracks.map { tr ->
                    if (tr.id == target.trackId) tr.copy(items = tr.items.map { if (it.id == target.id) overlayFn(it) else it }) else tr
                })
            } else {
                st.copy(mainClips = st.mainClips.map { if (it.id == target.id) mainFn(it) else it })
            }
        }
    }

    private fun mutateAudioTarget(id: String, mainFn: (MainClip) -> MainClip, audioFn: (AudioClip) -> AudioClip, overlayFn: (OverlayItem) -> OverlayItem) {
        commitMutation { st ->
            st.copy(
                mainClips = st.mainClips.map { if (it.id == id) mainFn(it) else it },
                audioClips = st.audioClips.map { if (it.id == id) audioFn(it) else it },
                overlayTracks = st.overlayTracks.map { tr -> tr.copy(items = tr.items.map { if (it.id == id) overlayFn(it) else it }) }
            )
        }
    }

    /** Stops every AI job (and the particle track queue); each panel shows "Cancelado". */
    fun cancelActiveAiJob() {
        synchronized(aiSlotLock) {
            queuedTracks.clear()
            _particleTrackQueue.value = emptyList()
            for (feature in AiFeature.entries) {
                if (feature == AiFeature.PARTICLE_TRACK) continue
                aiFeatureJobs.remove(feature)?.cancel()
                markAiFeatureStopped(feature, "Cancelado")
            }
            activeAiJob?.cancel()
            activeAiJob = null
            particleTrackSeq++
            particleTrackJob?.cancel()
            particleTrackJob = null
        }
        // Only a running track is marked cancelled: a finished one keeps its result and error.
        _particleTrack.update { if (it.isTracking) it.copy(isTracking = false, stage = "Cancelado") else it }
        notifyUser("Processamento de IA cancelado.")
    }

    /** The "Cancelar" of one feature's panel: stops that feature's job only (another running job keeps going). */
    fun cancelAiJob(feature: AiFeature) {
        if (feature == AiFeature.PARTICLE_TRACK) {
            cancelParticleTracking()
            return
        }
        synchronized(aiSlotLock) {
            val job = aiFeatureJobs.remove(feature)
            job?.cancel()
            if (job != null && activeAiJob === job) activeAiJob = null
        }
        markAiFeatureStopped(feature, "Cancelado")
        notifyUser("Processamento de IA cancelado.")
    }

    /**
     * Runs [block] as [feature]'s job in the shared AI slot. The job running there is stopped first, and its panel
     * says it was interrupted; when this job ends cancelled, its own panel leaves the busy state (unless a newer job
     * of the same feature owns it by then).
     */
    private fun launchAiJob(feature: AiFeature, block: suspend CoroutineScope.() -> Unit): Job = synchronized(aiSlotLock) {
        stopRunningAiJobs(next = feature)
        val job = scope.launch(start = CoroutineStart.LAZY, block = block)
        aiFeatureJobs[feature] = job
        activeAiJob = job
        job.invokeOnCompletion { cause ->
            if (aiFeatureJobs.remove(feature, job) && cause is CancellationException) markAiFeatureStopped(feature, "Interrompido")
        }
        job.start()
        job
    }

    /** Stops what runs in the shared AI slot before a [next] job starts; a different feature's stop is announced. */
    private fun stopRunningAiJobs(next: AiFeature): Unit = synchronized(aiSlotLock) {
        for ((feature, job) in aiFeatureJobs.entries.toList()) {
            if (!job.isActive) continue
            if (feature == AiFeature.PARTICLE_TRACK) {
                // A track of another emitter waits in the queue instead; the same emitter's re-pick replaces it quietly.
                if (next != AiFeature.PARTICLE_TRACK) interruptParticleTracking()
                continue
            }
            job.cancel()
            if (feature != next) notifyUser("${feature.label}: parou porque outra IA começou.")
        }
        activeAiJob?.let { j -> if (j.isActive && aiFeatureJobs.values.none { it === j }) j.cancel() }
    }

    private suspend fun runAiWorkerJob(
        request: AiWorkerRequest,
        maxHeapMb: Int = 2048,
        onProgress: (Float, String) -> Unit
    ): Result<AiWorkerResponse> =
        aiWorker?.invoke(request, maxHeapMb, onProgress) ?: DesktopAiWorkerClient.runIsolatedJob(request, maxHeapMb, onProgress)

    /** [feature]'s panel leaves the busy state with [stage] as its last line. */
    private fun markAiFeatureStopped(feature: AiFeature, stage: String) {
        when (feature) {
            AiFeature.VOICE_ENHANCE -> _voiceAiState.update { it.copy(isProcessing = false, processingStage = stage) }
            AiFeature.VOICE_FX -> _voiceFxState.update { it.copy(isProcessing = false, statusText = stage) }
            AiFeature.STEMS -> _stemState.update { it.copy(isSeparating = false, separationStage = stage) }
            AiFeature.BG_REMOVAL -> _bgRemovalState.update { it.copy(isProcessing = false, stageText = stage) }
            AiFeature.FRAME_INTERPOLATION -> _speedUiState.update { it.copy(isInterpolating = false, stageText = stage) }
            AiFeature.RELIGHT -> _relightState.update { it.copy(isAnalyzing = false, stageText = stage) }
            AiFeature.CAPTIONS -> _captionState.update { it.copy(isTranscribing = false, stageText = stage) }
            AiFeature.SMART_CUT -> _smartCutState.update { it.copy(isAnalyzing = false, stageText = stage) }
            AiFeature.ENHANCE -> _enhanceState.update { it.copy(isProcessing = false, stageText = stage) }
            AiFeature.REFRAME -> _reframeState.update { it.copy(isTracking = false, stageText = stage) }
            AiFeature.PARTICLE_TRACK -> Unit // its job keeps its own state (see launchParticleTrack)
        }
    }

    // -------------------------------------------------------------------------
    // 1 & 2. Voice Enhance (MossFormer2) + Voice FX
    // -------------------------------------------------------------------------

    fun setVoiceAiMix(mix: Float) = _voiceAiState.update { it.copy(mixAmount = mix.coerceIn(0f, 1f)) }
    fun setVoiceAiSpeechBoost(enabled: Boolean) = _voiceAiState.update { it.copy(speechBoost = enabled) }

    fun downloadMossFormerModel() {
        scope.launch {
            _voiceAiState.update { it.copy(modelStatus = AiModelStatus.Downloading(0f, 0f, DesktopModelManager.MOSSFORMER_EXPECTED_MB), lastError = null) }
            val res = models.downloadMossFormer { p, dl, tot ->
                _voiceAiState.update { it.copy(modelStatus = AiModelStatus.Downloading(p, dl, tot)) }
            }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("MossFormer2-SE-48K baixado!") },
                onFailure = { e -> _voiceAiState.update { it.copy(modelStatus = AiModelStatus.Error(e.message ?: "Erro"), lastError = e.message) } }
            )
        }
    }

    fun runVoiceEnhance() {
        val target = resolveActiveAudioTarget() ?: run { notifyUser("Importe um vídeo ou áudio primeiro."); return }
        launchAiJob(AiFeature.VOICE_ENHANCE) {
            _voiceAiState.update { it.copy(isProcessing = true, processingProgress = 0.02f, processingStage = "Iniciando MossFormer2...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_VOICE_ENHANCE,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    mixAmount = _voiceAiState.value.mixAmount,
                    speechBoost = _voiceAiState.value.speechBoost
                )
            ) { p, stage -> _voiceAiState.update { it.copy(processingProgress = p, processingStage = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val wav = resp.outputFilePath
                    mutateAudioTarget(target.id, { it.copy(enhancedAudioPath = wav) }, { it.copy(enhancedAudioPath = wav) }, { it.copy(enhancedAudioPath = wav) })
                    _voiceAiState.update { it.copy(isProcessing = false, processingProgress = 1f, processingStage = "Voz aprimorada!") }
                    notifyUser("Voz aprimorada com MossFormer2-SE-48K!")
                },
                onFailure = { e -> if (e !is CancellationException) _voiceAiState.update { it.copy(isProcessing = false, lastError = e.message) } }
            )
        }
    }

    fun setVoiceFxIntensity(v: Float) = _voiceFxState.update { it.copy(intensity = v.coerceIn(0.1f, 1f)) }

    fun applyVoiceEffect(effect: VoiceEffectType) {
        val target = resolveActiveAudioTarget() ?: run { notifyUser("Importe um vídeo ou áudio primeiro."); return }
        if (effect == VoiceEffectType.NONE) {
            mutateAudioTarget(target.id, { it.copy(voiceEffect = effect, voiceEffectAudioPath = null) }, { it.copy(voiceEffect = effect, voiceEffectAudioPath = null) }, { it.copy(voiceEffect = effect, voiceEffectAudioPath = null) })
            _voiceFxState.update { it.copy(selectedEffect = effect, lastError = null) }
            notifyUser("Efeito de voz removido.")
            return
        }
        launchAiJob(AiFeature.VOICE_FX) {
            _voiceFxState.update { it.copy(selectedEffect = effect, isProcessing = true, progress = 0.05f, statusText = "Aplicando ${effect.label}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_VOICE_FX,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    effectName = effect.name,
                    intensity = _voiceFxState.value.intensity
                )
            ) { p, stage -> _voiceFxState.update { it.copy(progress = p, statusText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val wav = resp.outputFilePath
                    mutateAudioTarget(target.id, { it.copy(voiceEffect = effect, voiceEffectAudioPath = wav) }, { it.copy(voiceEffect = effect, voiceEffectAudioPath = wav) }, { it.copy(voiceEffect = effect, voiceEffectAudioPath = wav) })
                    _voiceFxState.update { it.copy(isProcessing = false, progress = 1f) }
                    notifyUser("Efeito '${effect.label}' aplicado!")
                },
                onFailure = { e -> if (e !is CancellationException) _voiceFxState.update { it.copy(isProcessing = false, lastError = e.message) } }
            )
        }
    }

    // -------------------------------------------------------------------------
    // 3. SCNet 4-Stem Separator
    // -------------------------------------------------------------------------

    fun selectScNetVariant(v: ScNetModelVariant) = _stemState.update { it.copy(selectedVariant = v, lastError = null) }
    fun setScNetKeepOriginal(keep: Boolean) {
        _stemState.update { it.copy(keepOriginalOption = keep) }
        val target = resolveActiveAudioTarget() ?: return
        mutateAudioTarget(target.id, { it.copy(stems = it.stems?.copy(keepOriginalAudio = keep)) }, { it.copy(stems = it.stems?.copy(keepOriginalAudio = keep)) }, { it.copy(stems = it.stems?.copy(keepOriginalAudio = keep)) })
    }

    fun downloadScNetModel(v: ScNetModelVariant = _stemState.value.selectedVariant) {
        scope.launch {
            fun setStatus(s: AiModelStatus) = _stemState.update {
                when (v) {
                    ScNetModelVariant.SCNET_MOBILE_2_75S -> it.copy(scnetMobileStatus = s)
                    ScNetModelVariant.SCNET -> it.copy(scnetStatus = s)
                    ScNetModelVariant.SCNET_LARGE -> it.copy(scnetLargeStatus = s)
                }
            }
            setStatus(AiModelStatus.Downloading(0f, 0f, v.expectedSizeMb))
            val res = models.downloadScNet(v) { p, dl, tot -> setStatus(AiModelStatus.Downloading(p, dl, tot)) }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("${v.shortLabel} pronto!") },
                onFailure = { e -> setStatus(AiModelStatus.Error(e.message ?: "Erro")); _stemState.update { it.copy(lastError = e.message) } }
            )
        }
    }

    fun runStemSeparation() {
        val target = resolveActiveAudioTarget() ?: run { notifyUser("Importe um vídeo ou áudio primeiro."); return }
        val variant = _stemState.value.selectedVariant
        val mem = SystemMemoryInspector.inspect()
        if (variant == ScNetModelVariant.SCNET_LARGE && mem.availableMb < 3_600L) {
            _stemState.update { it.copy(lastError = "RAM disponível (${mem.availableMb} MB) abaixo do recomendado para SCNet-Large (~3.3 GB). Use 'SCNet Celular (45 MB)'.") }
            return
        }
        launchAiJob(AiFeature.STEMS) {
            _stemState.update { it.copy(isSeparating = true, separationProgress = 0.02f, separationStage = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_SCNET,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    variantName = variant.name,
                    keepOriginalAudio = _stemState.value.keepOriginalOption
                ),
                maxHeapMb = if (variant == ScNetModelVariant.SCNET_LARGE) 2560 else 1536
            ) { p, stage -> _stemState.update { it.copy(separationProgress = p, separationStage = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val data = DesktopAiWorkerClient.toStemSeparationData(resp)
                    mutateAudioTarget(target.id, { it.copy(stems = data) }, { it.copy(stems = data) }, { it.copy(stems = data) })
                    _stemState.update { it.copy(isSeparating = false, separationProgress = 1f, separationStage = "4 faixas prontas!") }
                    notifyUser("4 faixas (Voz, Bateria, Baixo, Outros) separadas!")
                },
                onFailure = { e -> if (e !is CancellationException) _stemState.update { it.copy(isSeparating = false, lastError = e.message) } }
            )
        }
    }

    fun updateStemGain(kind: StemKind, gain: Float) {
        val target = resolveActiveAudioTarget() ?: return
        mutateAudioTarget(
            target.id,
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(volumeAutomation = it.volumeAutomation.copy(baseGain = gain.coerceIn(0f, 2f))) }) },
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(volumeAutomation = it.volumeAutomation.copy(baseGain = gain.coerceIn(0f, 2f))) }) },
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(volumeAutomation = it.volumeAutomation.copy(baseGain = gain.coerceIn(0f, 2f))) }) }
        )
    }

    fun toggleStemMute(kind: StemKind) {
        val target = resolveActiveAudioTarget() ?: return
        mutateAudioTarget(
            target.id,
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(volumeAutomation = it.volumeAutomation.copy(isMuted = !it.volumeAutomation.isMuted)) }) },
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(volumeAutomation = it.volumeAutomation.copy(isMuted = !it.volumeAutomation.isMuted)) }) },
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(volumeAutomation = it.volumeAutomation.copy(isMuted = !it.volumeAutomation.isMuted)) }) }
        )
    }

    fun toggleStemSolo(kind: StemKind) {
        val target = resolveActiveAudioTarget() ?: return
        mutateAudioTarget(
            target.id,
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(isSolo = !it.isSolo) }) },
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(isSolo = !it.isSolo) }) },
            { c -> c.copy(stems = c.stems?.updateStem(kind) { it.copy(isSolo = !it.isSolo) }) }
        )
    }

    // -------------------------------------------------------------------------
    // 4. AI Background Removal (RMBG-1.4 / BiRefNet-Lite)
    // -------------------------------------------------------------------------

    fun selectBgVariant(v: BgRemovalModelVariant) = _bgRemovalState.update { it.copy(selectedVariant = v, lastError = null) }
    fun setBgFps(fps: Int) = _bgRemovalState.update { it.copy(videoFps = fps.coerceIn(8, 30)) }
    fun setBgSoftness(s: Float) = _bgRemovalState.update { it.copy(edgeSoftness = s.coerceIn(0.05f, 1f)) }

    fun downloadBgModel(v: BgRemovalModelVariant = _bgRemovalState.value.selectedVariant) {
        scope.launch {
            fun setStatus(s: AiModelStatus) = _bgRemovalState.update {
                if (v == BgRemovalModelVariant.RMBG_1_4) it.copy(rmbgStatus = s) else it.copy(birefnetStatus = s)
            }
            setStatus(AiModelStatus.Downloading(0f, 0f, v.expectedSizeMb))
            val res = models.downloadBgRemoval(v) { p, dl, tot -> setStatus(AiModelStatus.Downloading(p, dl, tot)) }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("${v.shortLabel} pronto!") },
                onFailure = { e -> setStatus(AiModelStatus.Error(e.message ?: "Erro")); _bgRemovalState.update { it.copy(lastError = e.message) } }
            )
        }
    }

    fun runBgRemoval() {
        val target = resolveActiveVisualTarget() ?: run { notifyUser("Importe um vídeo ou foto primeiro."); return }
        val variant = _bgRemovalState.value.selectedVariant
        val bgMode = target.cutout?.bgMode ?: CutoutBackgroundMode.TRANSPARENT
        launchAiJob(AiFeature.BG_REMOVAL) {
            _bgRemovalState.update { it.copy(isProcessing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_BG_REMOVAL,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    isVideo = target.isVideo,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    variantName = variant.name,
                    fps = _bgRemovalState.value.videoFps,
                    edgeSoftness = _bgRemovalState.value.edgeSoftness,
                    bgModeName = bgMode.name
                )
            ) { p, stage -> _bgRemovalState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val data = DesktopAiWorkerClient.toCutoutData(variant, bgMode, _bgRemovalState.value.edgeSoftness, target.trimStartMs, resp)
                    mutateVisualTarget(true, { it.copy(cutout = data) }, { it.copy(cutout = data) })
                    _bgRemovalState.update { it.copy(isProcessing = false, progress = 1f) }
                    notifyUser("Fundo removido com ${variant.shortLabel}!")
                },
                onFailure = { e -> if (e !is CancellationException) _bgRemovalState.update { it.copy(isProcessing = false, lastError = e.message) } }
            )
        }
    }

    fun setCutoutBgMode(mode: CutoutBackgroundMode) {
        mutateVisualTarget(true, { it.copy(cutout = it.cutout?.copy(bgMode = mode)) }, { it.copy(cutout = it.cutout?.copy(bgMode = mode)) })
    }

    fun setCutoutBgColor(argb: Long) {
        mutateVisualTarget(true, { it.copy(cutout = it.cutout?.copy(bgMode = CutoutBackgroundMode.SOLID_COLOR, bgColorArgb = argb)) }, { it.copy(cutout = it.cutout?.copy(bgMode = CutoutBackgroundMode.SOLID_COLOR, bgColorArgb = argb)) })
    }

    fun pickCutoutBgImage() {
        scope.launch(Dispatchers.IO) {
            val f = ZorinFileDialogs.openFile("Escolher Foto de Cenário", "Imagens", listOf("jpg", "jpeg", "png", "webp")) ?: return@launch
            mutateVisualTarget(true, { it.copy(cutout = it.cutout?.copy(bgMode = CutoutBackgroundMode.CUSTOM_IMAGE, bgImageUriString = f.absolutePath)) }, { it.copy(cutout = it.cutout?.copy(bgMode = CutoutBackgroundMode.CUSTOM_IMAGE, bgImageUriString = f.absolutePath)) })
            notifyUser("Cenário personalizado aplicado!")
        }
    }

    fun removeBgCutout() {
        mutateVisualTarget(true, { it.copy(cutout = null) }, { it.copy(cutout = null) })
    }

    // -------------------------------------------------------------------------
    // 5. AI RIFE (Slow-Mo & 30/60/120fps Boost)
    // -------------------------------------------------------------------------

    fun selectRifeVariant(v: RifeModelVariant) = _speedUiState.update { it.copy(selectedRifeVariant = v, lastError = null) }
    fun setRifeSlowMoFps(fps: Int) = _speedUiState.update { it.copy(targetFps = fps.coerceIn(24, 60)) }
    fun setRifeBoostFps(fps: Int) = _speedUiState.update { it.copy(fpsBoostTargetFps = fps.coerceIn(30, 120)) }

    fun downloadRifeModel(v: RifeModelVariant = _speedUiState.value.selectedRifeVariant) {
        scope.launch {
            fun setStatus(s: AiModelStatus) = _speedUiState.update {
                if (v == RifeModelVariant.RIFE_V417_LITE) it.copy(rifeLiteStatus = s) else it.copy(rifeFullStatus = s)
            }
            setStatus(AiModelStatus.Downloading(0f, 0f, v.expectedSizeMb))
            val res = models.downloadRife(v) { p, dl, tot -> setStatus(AiModelStatus.Downloading(p, dl, tot)) }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("${v.shortLabel} pronto!") },
                onFailure = { e -> setStatus(AiModelStatus.Error(e.message ?: "Erro")); _speedUiState.update { it.copy(lastError = e.message) } }
            )
        }
    }

    fun runRifeInterpolation(isFpsBoostMode: Boolean) {
        val target = resolveActiveVisualTarget() ?: run { notifyUser("Selecione um vídeo primeiro."); return }
        if (!target.isVideo) { notifyUser("RIFE funciona apenas em clipes de vídeo."); return }
        val variant = _speedUiState.value.selectedRifeVariant
        val outFps = if (isFpsBoostMode) _speedUiState.value.fpsBoostTargetFps else _speedUiState.value.targetFps
        val projSpd = _projectState.value.projectSpeed.baseSpeed
        // A reversed clip's speed curve runs in playback order: generate with it mirrored into source order,
        // so the interpolated frames land where the reversed clip actually plays slowly.
        val reversed = _projectState.value.let { st ->
            st.mainClips.firstOrNull { it.id == target.id }?.let { it.reversed && it.kind == MediaKind.VIDEO }
                ?: st.overlayTracks.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.id == target.id }
                    ?.let { it.reversed && it.type == OverlayType.VIDEO }
                ?: false
        }
        val rifeSpeed = ReversePlaybackMath.rifeGenerationCurve(
            target.speedAutomation, (target.trimEndMs - target.trimStartMs).coerceAtLeast(0L), reversed
        )
        launchAiJob(AiFeature.FRAME_INTERPOLATION) {
            _speedUiState.update { it.copy(isInterpolating = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_RIFE,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    isVideo = true,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    variantName = variant.name,
                    fps = outFps,
                    isFpsBoostMode = isFpsBoostMode,
                    projectSpeedMultiplier = projSpd,
                    baseSpeed = rifeSpeed.baseSpeed,
                    speedKeyframeTimesMs = rifeSpeed.keyframes.map { it.sourceTimeMs },
                    speedKeyframeValues = rifeSpeed.keyframes.map { it.speed }
                )
            ) { p, stage -> _speedUiState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val data = DesktopAiWorkerClient.toRifeData(variant, resp).copy(mirroredForReverse = reversed)
                    mutateVisualTarget(true, { it.copy(rifeFrames = data) }, { it.copy(rifeFrames = data) })
                    _speedUiState.update { it.copy(isInterpolating = false, progress = 1f) }
                    notifyUser("RIFE pronto (${data.frameCount} quadros a ${data.outputFps}fps)!")
                },
                onFailure = { e -> if (e !is CancellationException) _speedUiState.update { it.copy(isInterpolating = false, lastError = e.message) } }
            )
        }
    }

    fun removeRife() = mutateVisualTarget(true, { it.copy(rifeFrames = null) }, { it.copy(rifeFrames = null) })

    // -------------------------------------------------------------------------
    // 6. AI 3D Relight (Depth Anything V2 Small)
    // -------------------------------------------------------------------------

    fun selectRelightVariant(v: RelightDepthModelVariant) = _relightState.update { it.copy(selectedVariant = v, lastError = null) }
    fun setRelightFps(fps: Int) = _relightState.update { it.copy(videoFps = fps.coerceIn(12, 30)) }
    fun selectRelightLight(id: String) = _relightState.update { it.copy(selectedLightId = id) }
    fun toggleRelightHandles() = _relightState.update { it.copy(showLightHandlesOnPreview = !it.showLightHandlesOnPreview) }

    fun mutateActiveRelight(recordUndo: Boolean = false, transform: (RelightData) -> RelightData) {
        mutateVisualTarget(
            recordUndo = recordUndo,
            mainFn = { it.copy(relight = transform(it.relight ?: RelightData())) },
            overlayFn = { it.copy(relight = transform(it.relight ?: RelightData())) }
        )
    }

    fun applyRelightPreset(preset: RelightPreset) {
        val lights = preset.createLights()
        mutateActiveRelight(recordUndo = true) { cur ->
            cur.copy(
                enabled = true,
                ambientLevel = preset.ambientLevel,
                depthSplit = preset.depthSplit,
                reliefStrength = preset.reliefStrength,
                portraitBlur = preset.portraitBlur,
                lights = lights
            )
        }
        _relightState.update { it.copy(selectedLightId = lights.firstOrNull()?.id) }
    }

    fun addRelightLight() {
        mutateActiveRelight(recordUndo = true) { cur ->
            if (cur.lights.size >= RelightData.MAX_LIGHTS) return@mutateActiveRelight cur
            val added = VirtualLight3D(name = "Luz ${cur.lights.size + 1}", x = 0.5f, y = 0.35f)
            _relightState.update { it.copy(selectedLightId = added.id) }
            cur.copy(enabled = true, lights = cur.lights + added)
        }
    }

    /** Moves a light (the preview's bulb drag). The calls of one drag make one undo step. */
    fun moveRelightLight(lightId: String, normX: Float, normY: Float) {
        val localMs = resolveActiveVisualLocalMs()
        mutateActiveRelight(recordUndo = shouldRecordClipFunctionsUndo("relight:$lightId:move")) { cur ->
            cur.copy(lights = cur.lights.map { l ->
                if (l.id == lightId) {
                    val nx = normX.coerceIn(0.02f, 0.98f)
                    val ny = normY.coerceIn(0.02f, 0.98f)
                    if (l.keyframes.isNotEmpty()) {
                        val p = l.evaluateAt(localMs)
                        l.copy(x = nx, y = ny).upsertKeyframe(localMs, nx, ny, p.z, p.intensity, p.radius)
                    } else l.copy(x = nx, y = ny)
                } else l
            })
        }
    }

    fun removeRelight() = mutateVisualTarget(true, { it.copy(relight = null) }, { it.copy(relight = null) })

    fun downloadRelightModel(v: RelightDepthModelVariant = _relightState.value.selectedVariant) {
        scope.launch {
            fun setStatus(s: AiModelStatus) = _relightState.update {
                if (v == RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8) it.copy(int8Status = s) else it.copy(fp16Status = s)
            }
            setStatus(AiModelStatus.Downloading(0f, 0f, v.expectedSizeMb))
            val res = models.downloadRelightDepth(v) { p, dl, tot -> setStatus(AiModelStatus.Downloading(p, dl, tot)) }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("${v.shortLabel} pronto!") },
                onFailure = { e -> setStatus(AiModelStatus.Error(e.message ?: "Erro")); _relightState.update { it.copy(lastError = e.message) } }
            )
        }
    }

    fun runRelightDepthAnalysis() {
        val target = resolveActiveVisualTarget() ?: run { notifyUser("Selecione um vídeo ou foto primeiro."); return }
        val variant = _relightState.value.selectedVariant
        launchAiJob(AiFeature.RELIGHT) {
            _relightState.update { it.copy(isAnalyzing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_RELIGHT,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    isVideo = target.isVideo,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    variantName = variant.name,
                    fps = _relightState.value.videoFps
                )
            ) { p, stage -> _relightState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val data = DesktopAiWorkerClient.toRelightData(variant, target.trimStartMs, target.relight, resp)
                    mutateVisualTarget(true, { it.copy(relight = data) }, { it.copy(relight = data) })
                    _relightState.update { it.copy(isAnalyzing = false, progress = 1f, selectedLightId = data.lights.firstOrNull()?.id) }
                    notifyUser("Profundidade 3D mapeada! Arraste as luzes no vídeo.")
                },
                onFailure = { e -> if (e !is CancellationException) _relightState.update { it.copy(isAnalyzing = false, lastError = e.message) } }
            )
        }
    }

    // -------------------------------------------------------------------------
    // 7. AI Auto Captions (Whisper Tiny / Base INT8)
    // -------------------------------------------------------------------------

    fun selectWhisperVariant(v: WhisperModelVariant) = _captionState.update { it.copy(selectedVariant = v, lastError = null) }
    fun selectCaptionLanguage(l: CaptionLanguage) = _captionState.update { it.copy(language = l) }
    fun selectCaptionPreset(p: CaptionStylePreset) {
        _captionState.update { it.copy(stylePreset = p) }
        restyleExistingCaptions()
    }
    fun setCaptionMaxWords(w: Int) = _captionState.update { it.copy(maxWordsPerCaption = w.coerceIn(2, 10)) }
    fun setCaptionUppercase(u: Boolean) {
        _captionState.update { it.copy(uppercase = u) }
        restyleExistingCaptions()
    }

    private fun restyleExistingCaptions() {
        val preset = _captionState.value.stylePreset
        val upper = _captionState.value.uppercase
        commitMutation { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.id == AUTO_CAPTIONS_TRACK_ID) {
                    tr.copy(items = tr.items.map { item ->
                        val ts = item.textStyle
                        if (item.type == OverlayType.TEXT && ts != null) {
                            val styled = preset.toTextStyle(ts.text, forceUppercase = upper)
                            item.copy(displayName = styled.text.take(26), offsetY = preset.defaultOffsetY, textStyle = styled)
                        } else item
                    })
                } else tr
            })
        }
    }

    fun downloadWhisperModel(v: WhisperModelVariant = _captionState.value.selectedVariant) {
        scope.launch {
            fun setStatus(s: AiModelStatus) = _captionState.update {
                if (v == WhisperModelVariant.WHISPER_TINY_INT8) it.copy(tinyStatus = s) else it.copy(baseStatus = s)
            }
            setStatus(AiModelStatus.Downloading(0f, 0f, v.expectedTotalMb))
            val res = models.downloadWhisper(v) { p, dl, tot -> setStatus(AiModelStatus.Downloading(p, dl, tot)) }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("${v.shortLabel} pronto!") },
                onFailure = { e -> setStatus(AiModelStatus.Error(e.message ?: "Erro")); _captionState.update { it.copy(lastError = e.message) } }
            )
        }
    }

    fun runAutoCaptions() {
        val target = resolveActiveAudioTarget() ?: run { notifyUser("Importe um vídeo ou áudio com fala primeiro."); return }
        val stVal = _captionState.value
        val variant = stVal.selectedVariant
        launchAiJob(AiFeature.CAPTIONS) {
            _captionState.update { it.copy(isTranscribing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_WHISPER,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    clipStartMs = target.clipStartMs,
                    variantName = variant.name,
                    languageName = stVal.language.name,
                    maxWordsPerCaption = stVal.maxWordsPerCaption,
                    projectSpeedMultiplier = _projectState.value.projectSpeed.baseSpeed,
                    baseSpeed = target.speedAutomation.baseSpeed,
                    speedKeyframeTimesMs = target.speedAutomation.keyframes.map { it.sourceTimeMs },
                    speedKeyframeValues = target.speedAutomation.keyframes.map { it.speed }
                )
            ) { p, stage -> _captionState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val segs = DesktopAiWorkerClient.toCaptionSegments(resp)
                    val preset = stVal.stylePreset
                    val captionItems = segs.map { seg ->
                        val styled = preset.toTextStyle(seg.text, forceUppercase = stVal.uppercase)
                        val dur = (seg.endMs - seg.startMs).coerceAtLeast(300L)
                        OverlayItem(
                            type = OverlayType.TEXT,
                            displayName = styled.text.take(26),
                            startMs = seg.startMs,
                            sourceDurationMs = dur,
                            trimStartMs = 0L,
                            trimEndMs = dur,
                            offsetY = preset.defaultOffsetY,
                            textStyle = styled
                        )
                    }
                    commitMutation { st ->
                        val withoutOld = st.overlayTracks.filterNot { it.id == AUTO_CAPTIONS_TRACK_ID }
                        val capTrack = OverlayTrack(id = AUTO_CAPTIONS_TRACK_ID, name = "Legendas IA", items = captionItems)
                        st.copy(overlayTracks = withoutOld + capTrack)
                    }
                    _captionState.update { it.copy(isTranscribing = false, progress = 1f, lastGeneratedCount = captionItems.size) }
                    notifyUser("${captionItems.size} legendas automáticas criadas!")
                },
                onFailure = { e -> if (e !is CancellationException) _captionState.update { it.copy(isTranscribing = false, lastError = e.message) } }
            )
        }
    }

    fun clearAutoCaptions() {
        commitMutation { st -> st.copy(overlayTracks = st.overlayTracks.filterNot { it.id == AUTO_CAPTIONS_TRACK_ID }) }
    }

    // -------------------------------------------------------------------------
    // 8. AI Smart Cut (Silero VAD v5 + Spectral Flux Auto-Beats)
    // -------------------------------------------------------------------------

    fun selectSmartCutMode(mode: SmartCutMode) = _smartCutState.update { it.copy(mode = mode, lastError = null) }
    fun setVadThreshold(v: Float) = _smartCutState.update { it.copy(speechThreshold = v.coerceIn(0.15f, 0.85f)) }
    fun setMinSilenceMs(ms: Long) = _smartCutState.update { it.copy(minSilenceMs = ms.coerceIn(200L, 1500L)) }
    fun setSpeechPaddingMs(ms: Long) = _smartCutState.update { it.copy(paddingMs = ms.coerceIn(0L, 300L)) }
    fun selectBeatDensity(d: BeatDensityMode) = _smartCutState.update { it.copy(beatDensity = d) }

    fun downloadSileroVadModel() {
        scope.launch {
            _smartCutState.update { it.copy(vadModelStatus = AiModelStatus.Downloading(0f, 0f, SileroVadModelVariant.SILERO_VAD_V5.expectedSizeMb), lastError = null) }
            val res = models.downloadSileroVad { p, dl, tot -> _smartCutState.update { it.copy(vadModelStatus = AiModelStatus.Downloading(p, dl, tot)) } }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("Silero VAD v5 baixado!") },
                onFailure = { e -> _smartCutState.update { it.copy(vadModelStatus = AiModelStatus.Error(e.message ?: "Erro"), lastError = e.message) } }
            )
        }
    }

    fun runSilenceDetection() {
        val target = resolveActiveAudioTarget() ?: run { notifyUser("Importe um vídeo com fala primeiro."); return }
        val cfg = _smartCutState.value
        launchAiJob(AiFeature.SMART_CUT) {
            _smartCutState.update { it.copy(isAnalyzing = true, progress = 0.05f, stageText = "Analisando silêncios...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_SILERO_VAD,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    vadThreshold = cfg.speechThreshold,
                    minSilenceMs = cfg.minSilenceMs,
                    paddingMs = cfg.paddingMs
                )
            ) { p, stage -> _smartCutState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val analysis = DesktopAiWorkerClient.toSilenceResult(target.id, resp)
                    _smartCutState.update { it.copy(isAnalyzing = false, progress = 1f, lastSilenceResult = analysis) }
                    notifyUser("Silero VAD encontrou ${analysis.silenceCount} pausas (${analysis.removedDurationMs / 1000f}s)!")
                },
                onFailure = { e -> if (e !is CancellationException) _smartCutState.update { it.copy(isAnalyzing = false, lastError = e.message) } }
            )
        }
    }

    fun applySilenceJumpCuts() {
        val analysis = _smartCutState.value.lastSilenceResult ?: return
        // Shared helper: keeps the fade-in only on the first piece and the fade-out only on the last,
        // puts reversed clips in playback order and slices speed/volume/stems/RIFE/relight/reframe.
        when (val outcome = ClipSplitHelper.applyJumpCutKeepRanges(
            _projectState.value, analysis.targetId, analysis.keepIntervals, removeSilences = true
        )) {
            is SplitOutcome.Success -> {
                commitMutation { outcome.updatedState }
                _smartCutState.update { it.copy(lastSilenceResult = null) }
                notifyUser(outcome.message)
            }
            is SplitOutcome.Rejected -> notifyUser(outcome.message)
        }
    }

    fun runBeatDetection() {
        val target = resolveActiveAudioTarget() ?: run { notifyUser("Importe uma música ou vídeo com áudio primeiro."); return }
        val cfg = _smartCutState.value
        launchAiJob(AiFeature.SMART_CUT) {
            _smartCutState.update { it.copy(isAnalyzing = true, progress = 0.05f, stageText = "Detectando BPM e batidas...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_AUTO_BEATS,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    clipStartMs = target.clipStartMs,
                    beatDensityName = cfg.beatDensity.name,
                    projectSpeedMultiplier = _projectState.value.projectSpeed.baseSpeed,
                    baseSpeed = target.speedAutomation.baseSpeed,
                    speedKeyframeTimesMs = target.speedAutomation.keyframes.map { it.sourceTimeMs },
                    speedKeyframeValues = target.speedAutomation.keyframes.map { it.speed }
                )
            ) { p, stage -> _smartCutState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val beatRes = DesktopAiWorkerClient.toBeatResult(target.id, resp)
                    commitMutation { st -> st.copy(beatMarkersMs = beatRes.timelineBeatsMs) }
                    _smartCutState.update { it.copy(isAnalyzing = false, progress = 1f, lastBeatResult = beatRes) }
                    notifyUser("${beatRes.timelineBeatsMs.size} batidas marcadas (${beatRes.estimatedBpm} BPM)!")
                },
                onFailure = { e -> if (e !is CancellationException) _smartCutState.update { it.copy(isAnalyzing = false, lastError = e.message) } }
            )
        }
    }

    fun cutMainTrackOnBeats() {
        val beats = _projectState.value.beatMarkersMs
        if (beats.isEmpty()) return
        commitMutation { st ->
            var cur = st
            for (beatMs in beats.sortedDescending()) {
                val out = ClipSplitHelper.splitAtPlayhead(cur.copy(playheadMs = beatMs, selection = SelectionTarget.None))
                if (out is SplitOutcome.Success) cur = out.updatedState
            }
            cur.copy(playheadMs = st.playheadMs)
        }
        notifyUser("Vídeo cortado no ritmo das batidas!")
    }

    fun clearBeatMarkers() = commitMutation { it.copy(beatMarkersMs = emptyList()) }

    // -------------------------------------------------------------------------
    // 9. AI Quality & Color Studio (Real-ESRGAN x4v3 / Swin2SR x2)
    // -------------------------------------------------------------------------

    fun selectEnhanceTab(tab: EnhancePanelTab) = _enhanceState.update { it.copy(activeTab = tab, lastError = null) }
    fun selectSuperResVariant(v: SuperResModelVariant) = _enhanceState.update { it.copy(selectedVariant = v, lastError = null) }
    fun setEnhanceFps(fps: Int) = _enhanceState.update { it.copy(videoFps = fps.coerceIn(6, 24)) }
    fun toggleCompareOriginalEnhance() = _enhanceState.update { it.copy(compareOriginal = !it.compareOriginal) }

    fun applyColorPreset(preset: ColorGradePreset) {
        mutateVisualTarget(true, { it.copy(enhance = preset.toEnhanceData(it.enhance)) }, { it.copy(enhance = preset.toEnhanceData(it.enhance)) })
    }

    fun mutateActiveEnhance(transform: (VideoEnhanceData) -> VideoEnhanceData) {
        mutateVisualTarget(false, { it.copy(enhance = transform(it.enhance ?: VideoEnhanceData())) }, { it.copy(enhance = transform(it.enhance ?: VideoEnhanceData())) })
    }

    fun downloadSuperResModel(v: SuperResModelVariant = _enhanceState.value.selectedVariant) {
        scope.launch {
            fun setStatus(s: AiModelStatus) = _enhanceState.update {
                if (v == SuperResModelVariant.REALESRGAN_X4_V3) it.copy(esrganStatus = s) else it.copy(swin2srStatus = s)
            }
            setStatus(AiModelStatus.Downloading(0f, 0f, v.expectedSizeMb))
            val res = models.downloadSuperRes(v) { p, dl, tot -> setStatus(AiModelStatus.Downloading(p, dl, tot)) }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("${v.shortLabel} pronto!") },
                onFailure = { e -> setStatus(AiModelStatus.Error(e.message ?: "Erro")); _enhanceState.update { it.copy(lastError = e.message) } }
            )
        }
    }

    fun runSuperResolution() {
        val target = resolveActiveVisualTarget() ?: run { notifyUser("Selecione um vídeo ou foto primeiro."); return }
        val variant = _enhanceState.value.selectedVariant
        launchAiJob(AiFeature.ENHANCE) {
            _enhanceState.update { it.copy(isProcessing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_SUPER_RES,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    isVideo = target.isVideo,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    variantName = variant.name,
                    fps = _enhanceState.value.videoFps
                )
            ) { p, stage -> _enhanceState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val data = DesktopAiWorkerClient.toEnhanceData(variant, target.trimStartMs, target.enhance, resp)
                    mutateVisualTarget(true, { it.copy(enhance = data) }, { it.copy(enhance = data) })
                    _enhanceState.update { it.copy(isProcessing = false, progress = 1f) }
                    notifyUser("Super-Resolução ${variant.shortLabel} aplicada!")
                },
                onFailure = { e -> if (e !is CancellationException) _enhanceState.update { it.copy(isProcessing = false, lastError = e.message) } }
            )
        }
    }

    fun removeUpscale() {
        mutateVisualTarget(
            true,
            { it.copy(enhance = it.enhance?.copy(upscaleVariant = null, upscaledImagePath = null, frameDir = null, frameCount = 0, isVideoSequence = false)) },
            { it.copy(enhance = it.enhance?.copy(upscaleVariant = null, upscaledImagePath = null, frameDir = null, frameCount = 0, isVideoSequence = false)) }
        )
    }

    // -------------------------------------------------------------------------
    // 10. AI Auto-Reframe & Face Tracking (OpenCV YuNet)
    // -------------------------------------------------------------------------

    fun selectReframeSmoothness(s: ReframeSmoothness) {
        _reframeState.update { it.copy(smoothness = s) }
        mutateVisualTarget(false, { it.copy(reframe = it.reframe?.copy(smoothness = s)) }, { it })
    }

    fun selectReframeFramingMode(m: ReframeFramingMode) {
        _reframeState.update { it.copy(framingMode = m) }
    }

    fun setReframeManualZoom(zoom: Float) {
        val z = zoom.coerceIn(1f, 2f)
        mutateVisualTarget(false, { it.copy(reframe = it.reframe?.copy(manualZoomBoost = z)) }, { it })
    }

    fun toggleReframeEnabled() {
        mutateVisualTarget(true, { it.copy(reframe = it.reframe?.let { r -> r.copy(enabled = !r.enabled) }) }, { it })
    }

    fun removeReframe() = mutateVisualTarget(true, { it.copy(reframe = null) }, { it })

    fun downloadYuNetModel() {
        scope.launch {
            _reframeState.update { it.copy(modelStatus = AiModelStatus.Downloading(0f, 0f, FaceDetectorModelVariant.YUNET_2023MAR.expectedSizeMb), lastError = null) }
            val res = models.downloadYuNet { p, dl, tot -> _reframeState.update { it.copy(modelStatus = AiModelStatus.Downloading(p, dl, tot)) } }
            res.fold(
                onSuccess = { refreshAllModelStatuses(); notifyUser("YuNet Face IA baixado!") },
                onFailure = { e -> _reframeState.update { it.copy(modelStatus = AiModelStatus.Error(e.message ?: "Erro"), lastError = e.message) } }
            )
        }
    }

    fun runAutoReframe() {
        val target = resolveActiveVisualTarget() ?: run { notifyUser("Selecione um vídeo ou foto primeiro."); return }
        val cfg = _reframeState.value
        launchAiJob(AiFeature.REFRAME) {
            _reframeState.update { it.copy(isTracking = true, progress = 0.02f, stageText = "Iniciando YuNet Face IA...", lastError = null) }
            val res = runAiWorkerJob(
                AiWorkerRequest(
                    jobType = DesktopAiWorkerMain.JOB_AUTO_REFRAME,
                    resultFilePath = "",
                    clipId = target.id,
                    sourceFilePath = target.filePath,
                    isVideo = target.isVideo,
                    trimStartMs = target.trimStartMs,
                    trimEndMs = target.trimEndMs,
                    smoothnessName = cfg.smoothness.name,
                    framingModeName = cfg.framingMode.name,
                    manualZoomBoost = target.reframe?.manualZoomBoost ?: 1f,
                    projectSpeedMultiplier = _projectState.value.projectSpeed.baseSpeed,
                    baseSpeed = target.speedAutomation.baseSpeed,
                    speedKeyframeTimesMs = target.speedAutomation.keyframes.map { it.sourceTimeMs },
                    speedKeyframeValues = target.speedAutomation.keyframes.map { it.speed }
                )
            ) { p, stage -> _reframeState.update { it.copy(progress = p, stageText = stage) } }
            res.fold(
                onSuccess = { resp ->
                    val data = DesktopAiWorkerClient.toAutoReframeData(cfg.smoothness, cfg.framingMode, target.reframe?.manualZoomBoost ?: 1f, resp)
                    mutateVisualTarget(true, { it.copy(reframe = data) }, { it })
                    _reframeState.update { it.copy(isTracking = false, progress = 1f) }
                    notifyUser("Auto-Enquadramento pronto (${data.facesDetectedFrames}/${data.totalAnalyzedFrames} quadros)!")
                },
                onFailure = { e -> if (e !is CancellationException) _reframeState.update { it.copy(isTracking = false, lastError = e.message) } }
            )
        }
    }

    // -------------------------------------------------------------------------
    // MP4 Export (Intel VA-API / libx264 via FFmpeg)
    // -------------------------------------------------------------------------

    private val _exportOptions = MutableStateFlow(ExportOptionsUiState())
    val exportOptions: StateFlow<ExportOptionsUiState> = _exportOptions.asStateFlow()

    /** Opens the export options dialog (format, frame rate, range); the file chooser comes after it. */
    fun startExportDialog() {
        stopPlayback()
        val st = _projectState.value
        if (st.totalDurationMs() < ExportOptionsMath.MIN_RANGE_MS) {
            notifyUser("Adicione um vídeo, foto, texto ou áudio antes de exportar.")
            return
        }
        if (_exportState.value.isExporting) return
        // Audio-only projects (podcast, music) open straight on "Só o áudio" unless the user picked a format.
        _exportOptions.update { ExportOptionsMath.prepareDialog(it, st) }
    }

    /**
     * In/out marks and the range belong to one project: reset them when switching projects. An automatic
     * format pick is redone for the next project; a format the user chose, and the GIF/audio quality
     * choices, stay as session preferences.
     */
    private fun resetExportSession() {
        _exportOptions.update {
            it.copy(
                markInMs = null,
                markOutMs = null,
                rangeMode = ExportRangeMode.FULL,
                format = if (it.formatAutomatic) ExportFormat.MP4 else it.format,
                isDialogOpen = false
            )
        }
    }

    fun closeExportOptions() {
        _exportOptions.update { it.copy(isDialogOpen = false) }
    }

    fun setExportFormat(format: ExportFormat) {
        _exportOptions.update { it.copy(format = format, formatAutomatic = false) }
    }

    fun setAudioExportFormat(format: AudioExportFormat) {
        _exportOptions.update { it.copy(audioFormat = format) }
    }

    fun setGifExportWidth(widthPx: Int) {
        _exportOptions.update { it.copy(gifWidthPx = widthPx.coerceIn(ExportOptionsMath.GIF_MIN_WIDTH, ExportOptionsMath.GIF_MAX_WIDTH)) }
    }

    fun setGifExportFps(fps: Int) {
        _exportOptions.update { it.copy(gifFps = fps.coerceIn(ExportOptionsMath.GIF_MIN_FPS, ExportOptionsMath.GIF_MAX_FPS)) }
    }

    fun setExportRangeMode(mode: ExportRangeMode) {
        _exportOptions.update { it.copy(rangeMode = mode) }
    }

    /** 0 = automatic; any other value must be one of [ExportOptionsMath.FPS_CHOICES]. */
    fun setExportFps(fps: Int) {
        val safe = ExportOptionsMath.sanitizeExportFps(fps)
        if (safe == _projectState.value.exportFps) return
        commitMutation { it.copy(exportFps = safe) }
    }

    fun markExportIn() {
        val t = _projectState.value.playheadMs
        _exportOptions.update { it.copy(markInMs = t, rangeMode = ExportRangeMode.MARKS) }
        notifyUser("Entrada marcada em ${formatExportTimecode(t)}")
    }

    fun markExportOut() {
        val t = _projectState.value.playheadMs
        _exportOptions.update { it.copy(markOutMs = t, rangeMode = ExportRangeMode.MARKS) }
        notifyUser("Saída marcada em ${formatExportTimecode(t)}")
    }

    fun clearExportMarks() {
        _exportOptions.update {
            it.copy(
                markInMs = null,
                markOutMs = null,
                rangeMode = if (it.rangeMode == ExportRangeMode.MARKS) ExportRangeMode.FULL else it.rangeMode
            )
        }
    }

    /** Range the dialog would export right now, or null when the chosen mode has nothing usable. */
    fun resolveExportRange(
        st: ProjectState = _projectState.value,
        opts: ExportOptionsUiState = _exportOptions.value
    ): ExportTimeRange? = ExportOptionsMath.resolveRange(opts.rangeMode, st, opts.markInMs, opts.markOutMs)

    fun confirmExportOptions() {
        val st = _projectState.value
        val opts = _exportOptions.value
        val range = resolveExportRange(st, opts) ?: run {
            notifyUser(
                if (opts.rangeMode == ExportRangeMode.SELECTION) "Selecione um clipe na linha do tempo para exportar só ele."
                else "Marque a entrada e a saída (teclas I e O) antes de exportar o trecho."
            )
            return
        }
        _exportOptions.update { it.copy(isDialogOpen = false, runningFormat = opts.format) }
        val exportRange = range.takeUnless { opts.rangeMode == ExportRangeMode.FULL }
        when (opts.format) {
            ExportFormat.MP4 -> startMp4Export(st, exportRange)
            ExportFormat.GIF -> startGifExport(st, exportRange, opts)
            ExportFormat.AUDIO -> startAudioExport(st, exportRange, opts.audioFormat)
        }
    }

    /** PNG of the frame under the playhead at full export resolution, straight into the videos folder. */
    fun saveCurrentFrameAsPng() {
        stopPlayback()
        val st = _projectState.value
        if (st.totalDurationMs() <= 0L) {
            notifyUser("Adicione um vídeo, foto ou texto antes de salvar um quadro.")
            return
        }
        _exportOptions.update { it.copy(isDialogOpen = false) }
        val timeMs = st.playheadMs
        scope.launch(Dispatchers.IO) {
            val dir = DesktopPaths.videosExportDir.apply { mkdirs() }
            val name = ExportOptionsMath.uniqueFileName(ExportOptionsMath.frameFileName(st.projectName, timeMs)) { File(dir, it).exists() }
            val target = File(dir, name)
            val (w, h) = DesktopVideoExportEngine().computeExportDimensions(st)
            DesktopExtraExportEngine().saveFramePng(st, timeMs, target).fold(
                onSuccess = { notifyUser("Quadro salvo (${w}×${h}): ${it.absolutePath}") },
                onFailure = { e -> notifyUser("Erro ao salvar o quadro: ${e.message}") }
            )
        }
    }

    private fun formatExportTimecode(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        return "%02d:%02d.%02d".format(safe / 60_000L, (safe / 1000L) % 60L, (safe % 1000L) / 10L)
    }

    private fun suggestedExportName(st: ProjectState, range: ExportTimeRange?, ext: String): String =
        ExportOptionsMath.safeFileBase(st.projectName) + (if (range != null) "_trecho" else "") + ".$ext"

    private fun withExtension(chosen: File, ext: String): File =
        if (chosen.name.endsWith(".$ext", ignoreCase = true)) chosen else File(chosen.parentFile, "${chosen.name}.$ext")

    private fun startGifExport(st: ProjectState, range: ExportTimeRange?, opts: ExportOptionsUiState) {
        scope.launch(Dispatchers.IO) {
            val chosen = ZorinFileDialogs.saveFile(
                title = "Exportar GIF animado",
                suggestedFileName = suggestedExportName(st, range, "gif"),
                initialDir = DesktopPaths.videosExportDir,
                filterLabel = "GIF animado (*.gif)",
                extensions = listOf("gif")
            ) ?: return@launch
            val finalFile = withExtension(chosen, "gif")
            exportJob?.cancel()
            exportJob = scope.launch {
                _exportState.value = ExportUiState(isExporting = true, progress = 0.01f, statusText = "Preparando GIF...")
                val res = DesktopExtraExportEngine().exportGif(st, finalFile, range, opts.gifWidthPx, opts.gifFps) { p, stage ->
                    _exportState.update { it.copy(progress = p, statusText = stage) }
                }
                res.fold(
                    onSuccess = { plan ->
                        _exportState.value = ExportUiState(
                            isExporting = false,
                            progress = 1f,
                            statusText = "${plan.width} × ${plan.height} · ${plan.fps} fps · ${plan.frameCount} quadros" +
                                if (plan.wasTruncated) " · só os primeiros 15 s do trecho" else "",
                            exportedFilePath = finalFile.absolutePath
                        )
                    },
                    onFailure = { e ->
                        if (e !is CancellationException) {
                            _exportState.value = ExportUiState(isExporting = false, errorMessage = e.message ?: "Erro ao exportar GIF.")
                        }
                    }
                )
            }
        }
    }

    private fun startAudioExport(st: ProjectState, range: ExportTimeRange?, format: AudioExportFormat) {
        scope.launch(Dispatchers.IO) {
            val ext = format.fileExtension
            val chosen = ZorinFileDialogs.saveFile(
                title = "Exportar áudio ${format.label}",
                suggestedFileName = suggestedExportName(st, range, ext),
                initialDir = DesktopPaths.videosExportDir,
                filterLabel = "Áudio ${format.label} (*.$ext)",
                extensions = listOf(ext)
            ) ?: return@launch
            val finalFile = withExtension(chosen, ext)
            exportJob?.cancel()
            exportJob = scope.launch {
                _exportState.value = ExportUiState(isExporting = true, progress = 0.01f, statusText = "Preparando áudio...")
                val res = DesktopExtraExportEngine().exportAudio(st, finalFile, range, format) { p, stage ->
                    _exportState.update { it.copy(progress = p, statusText = stage) }
                }
                res.fold(
                    onSuccess = { out ->
                        _exportState.value = ExportUiState(
                            isExporting = false,
                            progress = 1f,
                            statusText = "",
                            exportedFilePath = out.absolutePath
                        )
                    },
                    onFailure = { e ->
                        if (e !is CancellationException) {
                            _exportState.value = ExportUiState(isExporting = false, errorMessage = e.message ?: "Erro ao exportar o áudio.")
                        }
                    }
                )
            }
        }
    }

    private fun startMp4Export(st: ProjectState, range: ExportTimeRange?) {
        scope.launch(Dispatchers.IO) {
            val safeName = st.projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "EdiPRO_Video" }
            val chosen = ZorinFileDialogs.saveFile(
                title = "Exportar Vídeo MP4",
                suggestedFileName = if (range != null) "${safeName}_trecho.mp4" else "$safeName.mp4",
                initialDir = DesktopPaths.videosExportDir,
                filterLabel = "Vídeo MP4 (*.mp4)",
                extensions = listOf("mp4")
            ) ?: return@launch
            val finalFile = if (chosen.name.endsWith(".mp4", ignoreCase = true)) chosen else File(chosen.parentFile, "${chosen.name}.mp4")

            exportJob?.cancel()
            exportJob = scope.launch {
                _exportState.value = ExportUiState(isExporting = true, progress = 0.01f, statusText = "Iniciando renderização...")
                val res = DesktopVideoExportEngine().exportProjectToMp4(st, finalFile, range) { p, stage ->
                    _exportState.update { it.copy(progress = p, statusText = stage) }
                }
                res.fold(
                    onSuccess = { out ->
                        _exportState.value = ExportUiState(
                            isExporting = false,
                            progress = 1f,
                            statusText = "Vídeo exportado com sucesso!",
                            exportedFilePath = out.absolutePath
                        )
                    },
                    onFailure = { e ->
                        if (e !is CancellationException) {
                            _exportState.value = ExportUiState(
                                isExporting = false,
                                errorMessage = e.message ?: "Erro ao exportar MP4."
                            )
                        }
                    }
                )
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
        exportJob = null
        _exportState.value = ExportUiState()
    }

    fun dismissExportDialog() {
        _exportState.value = ExportUiState()
    }

    // -------------------------------------------------------------------------
    // Bulk AI Model Downloader (Tela Inicial: Leves / Pesadas / Todas)
    // -------------------------------------------------------------------------

    private data class DesktopBulkModelTask(
        val name: String,
        val expectedMb: Float,
        val isReady: () -> Boolean,
        val download: suspend ((Float, Float, Float) -> Unit) -> Result<*>
    )

    fun startBulkAiDownload(tier: AiDownloadPackTier) {
        if (_bulkAiDownloadState.value.isDownloading) return

        val lightTasks = listOf(
            DesktopBulkModelTask(
                name = "Separar 4 Faixas (SCNet Celular 2.75s)",
                expectedMb = ScNetModelVariant.SCNET_MOBILE_2_75S.expectedSizeMb,
                isReady = { models.isScNetReady(ScNetModelVariant.SCNET_MOBILE_2_75S) },
                download = { cb -> models.downloadScNet(ScNetModelVariant.SCNET_MOBILE_2_75S, cb) }
            ),
            DesktopBulkModelTask(
                name = "Fundo IA (BRIA RMBG-1.4)",
                expectedMb = BgRemovalModelVariant.RMBG_1_4.expectedSizeMb,
                isReady = { models.isBgRemovalReady(BgRemovalModelVariant.RMBG_1_4) },
                download = { cb -> models.downloadBgRemoval(BgRemovalModelVariant.RMBG_1_4, cb) }
            ),
            DesktopBulkModelTask(
                name = "FPS IA / Câmera Lenta (RIFE 4.17 Lite)",
                expectedMb = RifeModelVariant.RIFE_V417_LITE.expectedSizeMb,
                isReady = { models.isRifeReady(RifeModelVariant.RIFE_V417_LITE) },
                download = { cb -> models.downloadRife(RifeModelVariant.RIFE_V417_LITE, cb) }
            ),
            DesktopBulkModelTask(
                name = "Luz 3D (Depth Anything V2 INT8)",
                expectedMb = RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8.expectedSizeMb,
                isReady = { models.isRelightDepthReady(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8) },
                download = { cb -> models.downloadRelightDepth(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8, cb) }
            ),
            DesktopBulkModelTask(
                name = "Legendas IA (Whisper Tiny INT8)",
                expectedMb = WhisperModelVariant.WHISPER_TINY_INT8.expectedTotalMb,
                isReady = { models.isWhisperReady(WhisperModelVariant.WHISPER_TINY_INT8) },
                download = { cb -> models.downloadWhisper(WhisperModelVariant.WHISPER_TINY_INT8, cb) }
            ),
            DesktopBulkModelTask(
                name = "Qualidade IA (RealESRGAN 4×)",
                expectedMb = SuperResModelVariant.REALESRGAN_X4_V3.expectedSizeMb,
                isReady = { models.isSuperResReady(SuperResModelVariant.REALESRGAN_X4_V3) },
                download = { cb -> models.downloadSuperRes(SuperResModelVariant.REALESRGAN_X4_V3, cb) }
            ),
            DesktopBulkModelTask(
                name = "Corte IA (Silero VAD v5)",
                expectedMb = SileroVadModelVariant.SILERO_VAD_V5.expectedSizeMb,
                isReady = { models.isSileroVadReady() },
                download = { cb -> models.downloadSileroVad(SileroVadModelVariant.SILERO_VAD_V5, cb) }
            ),
            DesktopBulkModelTask(
                name = "Enquadrar IA (YuNet Face)",
                expectedMb = FaceDetectorModelVariant.YUNET_2023MAR.expectedSizeMb,
                isReady = { models.isYuNetReady() },
                download = { cb -> models.downloadYuNet(FaceDetectorModelVariant.YUNET_2023MAR, cb) }
            )
        )

        val heavyTasks = listOf(
            DesktopBulkModelTask(
                name = "Voz IA (MossFormer2-SE-48K)",
                expectedMb = DesktopModelManager.MOSSFORMER_EXPECTED_MB,
                isReady = { models.isMossFormerReady() },
                download = { cb -> models.downloadMossFormer(cb) }
            ),
            DesktopBulkModelTask(
                name = "Separar 4 Faixas (SCNet 11s)",
                expectedMb = ScNetModelVariant.SCNET.expectedSizeMb,
                isReady = { models.isScNetReady(ScNetModelVariant.SCNET) },
                download = { cb -> models.downloadScNet(ScNetModelVariant.SCNET, cb) }
            ),
            DesktopBulkModelTask(
                name = "Separar 4 Faixas (SCNet-Large)",
                expectedMb = ScNetModelVariant.SCNET_LARGE.expectedSizeMb,
                isReady = { models.isScNetReady(ScNetModelVariant.SCNET_LARGE) },
                download = { cb -> models.downloadScNet(ScNetModelVariant.SCNET_LARGE, cb) }
            ),
            DesktopBulkModelTask(
                name = "Fundo IA (BiRefNet-Lite)",
                expectedMb = BgRemovalModelVariant.BIREFNET_LITE.expectedSizeMb,
                isReady = { models.isBgRemovalReady(BgRemovalModelVariant.BIREFNET_LITE) },
                download = { cb -> models.downloadBgRemoval(BgRemovalModelVariant.BIREFNET_LITE, cb) }
            ),
            DesktopBulkModelTask(
                name = "FPS IA / Câmera Lenta (RIFE 4.26 Full)",
                expectedMb = RifeModelVariant.RIFE_V426_FULL.expectedSizeMb,
                isReady = { models.isRifeReady(RifeModelVariant.RIFE_V426_FULL) },
                download = { cb -> models.downloadRife(RifeModelVariant.RIFE_V426_FULL, cb) }
            ),
            DesktopBulkModelTask(
                name = "Luz 3D (Depth Anything V2 FP16)",
                expectedMb = RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16.expectedSizeMb,
                isReady = { models.isRelightDepthReady(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16) },
                download = { cb -> models.downloadRelightDepth(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16, cb) }
            ),
            DesktopBulkModelTask(
                name = "Legendas IA (Whisper Base INT8)",
                expectedMb = WhisperModelVariant.WHISPER_BASE_INT8.expectedTotalMb,
                isReady = { models.isWhisperReady(WhisperModelVariant.WHISPER_BASE_INT8) },
                download = { cb -> models.downloadWhisper(WhisperModelVariant.WHISPER_BASE_INT8, cb) }
            ),
            DesktopBulkModelTask(
                name = "Qualidade IA (Swin2SR 2×)",
                expectedMb = SuperResModelVariant.SWIN2SR_X2.expectedSizeMb,
                isReady = { models.isSuperResReady(SuperResModelVariant.SWIN2SR_X2) },
                download = { cb -> models.downloadSuperRes(SuperResModelVariant.SWIN2SR_X2, cb) }
            )
        )

        val queue = when (tier) {
            AiDownloadPackTier.LIGHT -> lightTasks
            AiDownloadPackTier.HEAVY -> heavyTasks
            AiDownloadPackTier.ALL -> lightTasks + heavyTasks
        }
        val totalExpectedMb = queue.sumOf { it.expectedMb.toDouble() }.toFloat().coerceAtLeast(1f)

        bulkAiJob?.cancel()
        bulkAiJob = scope.launch(Dispatchers.IO) {
            _bulkAiDownloadState.update {
                it.copy(
                    isDownloading = true,
                    activeTier = tier,
                    completedCount = 0,
                    totalCount = queue.size,
                    currentModelName = "Preparando ${tier.title}...",
                    currentModelProgress = 0f,
                    overallProgress = 0f,
                    downloadedMb = 0f,
                    totalMb = totalExpectedMb,
                    statusMessage = "Verificando modelos offline...",
                    errorMessage = null
                )
            }

            var completedMb = 0f
            var completedItems = 0
            val failures = mutableListOf<String>()

            try {
                for (task in queue) {
                    if (!isActive) break
                    if (task.isReady()) {
                        completedItems++
                        completedMb += task.expectedMb
                        _bulkAiDownloadState.update {
                            it.copy(
                                completedCount = completedItems,
                                currentModelName = "${task.name} (já baixado)",
                                currentModelProgress = 1f,
                                downloadedMb = completedMb,
                                overallProgress = (completedMb / totalExpectedMb).coerceIn(0f, 1f),
                                statusMessage = "$completedItems / ${queue.size} modelos prontos"
                            )
                        }
                        continue
                    }

                    _bulkAiDownloadState.update {
                        it.copy(
                            currentModelName = task.name,
                            currentModelProgress = 0f,
                            statusMessage = "Baixando (${completedItems + 1}/${queue.size}): ${task.name}"
                        )
                    }

                    val res = task.download { prog, dlMb, _ ->
                        val soFarMb = completedMb + dlMb.coerceAtLeast(0f)
                        _bulkAiDownloadState.update {
                            it.copy(
                                currentModelProgress = prog.coerceIn(0f, 1f),
                                downloadedMb = soFarMb,
                                overallProgress = (soFarMb / totalExpectedMb).coerceIn(0f, 0.99f)
                            )
                        }
                    }

                    if (res.isFailure) {
                        failures += task.name
                    } else {
                        refreshAllModelStatuses()
                    }
                    completedItems++
                    completedMb += task.expectedMb
                    _bulkAiDownloadState.update {
                        it.copy(
                            completedCount = completedItems,
                            downloadedMb = completedMb,
                            overallProgress = (completedMb / totalExpectedMb).coerceIn(0f, 1f)
                        )
                    }
                }

                refreshAllModelStatuses()
                val errText = if (failures.isNotEmpty()) {
                    "Falha ao baixar: ${failures.joinToString(", ")}"
                } else null
                _bulkAiDownloadState.update {
                    it.copy(
                        isDownloading = false,
                        currentModelProgress = 1f,
                        overallProgress = if (failures.isEmpty()) 1f else it.overallProgress,
                        currentModelName = "",
                        statusMessage = if (failures.isEmpty()) {
                            "Concluído! ${tier.title} prontas para uso offline."
                        } else {
                            "Concluído com ${failures.size} falha(s)."
                        },
                        errorMessage = errText
                    )
                }
                notifyUser(
                    if (failures.isEmpty()) "${tier.title} baixadas com sucesso!"
                    else "Download finalizado com ${failures.size} falha(s)."
                )
            } catch (_: CancellationException) {
                refreshAllModelStatuses()
                _bulkAiDownloadState.update {
                    it.copy(
                        isDownloading = false,
                        currentModelName = "",
                        statusMessage = "Download cancelado.",
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                refreshAllModelStatuses()
                _bulkAiDownloadState.update {
                    it.copy(
                        isDownloading = false,
                        currentModelName = "",
                        statusMessage = "Erro ao baixar IAs.",
                        errorMessage = e.message ?: "Erro desconhecido"
                    )
                }
            }
        }
    }

    fun cancelBulkAiDownload() {
        bulkAiJob?.cancel()
        bulkAiJob = null
        _bulkAiDownloadState.update {
            it.copy(
                isDownloading = false,
                currentModelName = "",
                statusMessage = "Download cancelado."
            )
        }
        refreshAllModelStatuses()
    }

    // -------------------------------------------------------------------------
    // Efeitos especiais · Partículas (emitters, "Travar em mão/objeto", preview helpers)
    // -------------------------------------------------------------------------

    /** The selected timeline item when it is a particle emitter. */
    fun selectedParticleEmitter(st: ProjectState = _projectState.value): Pair<OverlayTrack, OverlayItem>? =
        st.selectedOverlayItem()?.takeIf { it.second.type == OverlayType.PARTICLES }

    /** Every particle layer of the project, in track order. */
    fun particleEmitters(st: ProjectState = _projectState.value): List<Pair<OverlayTrack, OverlayItem>> =
        st.overlayTracks.flatMap { tr -> tr.items.filter { it.type == OverlayType.PARTICLES }.map { tr to it } }

    /** Type that "Adicionar partícula no cursor" and the timeline button add: the selected emitter's, else the last one used. */
    fun preferredParticleType(st: ProjectState = _projectState.value): ParticleType =
        selectedParticleEmitter(st)?.second?.particles?.type ?: lastParticleType

    /** "na foto" when only photos are on screen at the playhead, else "no vídeo" (the pick invitations). */
    fun particlePickMediaPlace(st: ProjectState = _projectState.value): String {
        val media = visibleMediaAt(st, st.playheadMs)
        return if (media.isNotEmpty() && media.none { it.isVideo }) "na foto" else "no vídeo"
    }

    /** "Camada", "Texto" or "Partícula", for labels such as the preview's delete pill. */
    fun overlayItemKindLabel(item: OverlayItem): String = when (item.type) {
        OverlayType.TEXT -> "Texto"
        OverlayType.PARTICLES -> "Partícula"
        else -> "Camada"
    }

    private fun overlayTargetPrefix(item: OverlayItem): String =
        if (item.type == OverlayType.PARTICLES) "Partícula" else "Camada"

    private fun deletedOverlayMessage(item: OverlayItem): String = when (item.type) {
        OverlayType.TEXT -> "Texto excluído."
        OverlayType.PARTICLES -> "Partícula excluída."
        else -> "Camada excluída."
    }

    /** Video and photo layers have a picture to colour-manage; text and particles do not. */
    private fun OverlayItem.hasColorManagedPicture(): Boolean = type == OverlayType.VIDEO || type == OverlayType.IMAGE

    private fun newParticleSeed(avoid: Int? = null): Int {
        var seed: Int
        do {
            seed = kotlin.random.Random.nextInt(1, 1_000_000)
        } while (seed == avoid)
        return seed
    }

    private fun findOverlay(st: ProjectState, itemId: String): Pair<OverlayTrack, OverlayItem>? {
        for (tr in st.overlayTracks) {
            val item = tr.items.firstOrNull { it.id == itemId } ?: continue
            return tr to item
        }
        return null
    }

    /** Layer track a new emitter goes to: the selected (visible) layer track, else the first visible one. */
    private fun particleTargetTrackId(st: ProjectState): String? {
        fun usable(id: String?): Boolean =
            id != null && id != AUTO_CAPTIONS_TRACK_ID && st.overlayTracks.any { it.id == id && it.isVisible }
        val fromSelection = when (val sel = st.selection) {
            is SelectionTarget.OverlayItemTarget -> sel.trackId
            is SelectionTarget.TrackOnlyTarget -> (sel.trackRef as? TrackReference.LayerTrack)?.trackId
            else -> null
        }
        if (usable(fromSelection)) return fromSelection
        return st.overlayTracks.firstOrNull { usable(it.id) }?.id
    }

    /**
     * Length of a new emitter starting at [startMs]: 5 s, cut at the end of the main track when the video ends sooner
     * (so it does not run on over nothing); 5 s when the playhead is past the end or there is no video.
     */
    internal fun newParticleDurationMs(st: ProjectState, startMs: Long): Long {
        val room = st.mainTrackDurationMs() - startMs
        return if (room >= PARTICLE_MIN_DURATION_MS) min(PARTICLE_DEFAULT_DURATION_MS, room) else PARTICLE_DEFAULT_DURATION_MS
    }

    /**
     * Layer track for a new emitter over [startMs, endMs): the selected (or first) usable track when that span is free
     * there, else the first other usable track where it is free; null = none is free (a new track is added), so two
     * emitters never stack on one track.
     */
    private fun freeParticleTrackId(st: ProjectState, startMs: Long, endMs: Long): String? {
        fun usable(tr: OverlayTrack) = tr.id != AUTO_CAPTIONS_TRACK_ID && tr.isVisible
        fun free(tr: OverlayTrack) = tr.items.none { it.startMs < endMs && st.effectiveEndMs(it) > startMs }
        val preferred = particleTargetTrackId(st)
        val ordered = st.overlayTracks.filter { it.id == preferred } + st.overlayTracks.filter { it.id != preferred }
        return ordered.firstOrNull { usable(it) && free(it) }?.id
    }

    /**
     * Adds a particle emitter of [type] at the playhead (5 s or up to the end of the video, centred) on the selected
     * layer track when it is free there, else on another free layer track or a new one; selects it and opens the
     * Partículas tool.
     */
    fun addParticleOverlay(type: ParticleType = preferredParticleType()) {
        stopPlayback()
        val start = _projectState.value.playheadMs
        val item = OverlayItem(
            type = OverlayType.PARTICLES,
            uriString = null,
            displayName = type.label,
            startMs = start,
            sourceDurationMs = PARTICLE_SOURCE_DURATION_MS,
            trimStartMs = 0L,
            trimEndMs = newParticleDurationMs(_projectState.value, start),
            particles = ParticleEmitterConfig(type = type, seed = newParticleSeed())
        )
        commitMutation { st ->
            val existing = freeParticleTrackId(st, item.startMs, item.startMs + item.trimEndMs)
            val tracks = if (existing != null) st.overlayTracks
            else st.overlayTracks + OverlayTrack(name = "Camada ${st.overlayTracks.size + 1}")
            val targetId = existing ?: tracks.last().id
            st.copy(
                overlayTracks = tracks.map { if (it.id == targetId) it.copy(items = it.items + item) else it },
                selection = SelectionTarget.OverlayItemTarget(targetId, item.id)
            )
        }
        lastParticleType = type
        cancelParticleTargetPick()
        _activeTool.value = DesktopToolTab.PARTICLES
        prefetchParticleHands()
    }

    /**
     * A new emitter is usually followed by "Clique na mão ou objeto": the hand worker starts now and the frame on screen
     * is searched in the background, so pick mode shows its hands at once instead of about a second later. Skipped while
     * another AI job runs (pick mode waits for it too).
     */
    private fun prefetchParticleHands() {
        val st = _projectState.value
        if (st.isPlaying || activeAiJob?.isActive == true) return
        val targets = visibleMediaAt(st, st.playheadMs).take(MAX_HAND_DETECT_LAYERS)
        if (targets.isEmpty()) return
        handPrefetchJob?.cancel()
        handPrefetchJob = scope.launch {
            for (m in targets) {
                if (synchronized(handDetectCache) { handDetectCache.containsKey(handDetectKey(m)) }) continue
                val file = DesktopMediaEngine.resolveLocalFile(m.uri)
                if (!file.exists()) continue
                // The pick overlay maps the hands through the frame size, as after a search of its own.
                withContext(Dispatchers.IO) { frameSizeOf(m.uri, m.isVideo, m.sourceMs) }
                val res = try {
                    particleTracker.detectHands(file.absolutePath, m.isVideo, m.sourceMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    continue
                }
                val hands = res.getOrNull()?.filter { it.landmarksUv.size >= HandTrackMath.LANDMARK_COUNT * 2 } ?: continue
                synchronized(handDetectCache) { handDetectCache[handDetectKey(m)] = hands }
            }
        }
    }

    /** Selects emitter [itemId]; with [revealAtPlayhead] the playhead jumps to its start when it is outside the layer. */
    fun selectParticleEmitter(itemId: String, revealAtPlayhead: Boolean = false) {
        val st = _projectState.value
        val (track, item) = findOverlay(st, itemId)?.takeIf { it.second.type == OverlayType.PARTICLES } ?: return
        setSelection(SelectionTarget.OverlayItemTarget(track.id, item.id))
        if (revealAtPlayhead && st.playheadMs !in item.startMs until st.effectiveEndMs(item)) seekTo(item.startMs)
    }

    private fun mutateParticleItem(itemId: String, recordUndo: Boolean, fn: (OverlayItem) -> OverlayItem) {
        commitMutation(recordUndo = recordUndo) { st ->
            st.copy(overlayTracks = st.overlayTracks.map { tr ->
                if (tr.items.none { it.id == itemId }) tr
                else tr.copy(items = tr.items.map { if (it.id == itemId && it.type == OverlayType.PARTICLES) fn(it) else it })
            })
        }
    }

    /**
     * Changes the selected emitter's settings. Slider drags pass a [coalesceKey] (e.g. "amount") so a whole drag is
     * one undo step; other edits record one step each unless [recordUndo] is false.
     */
    fun updateSelectedParticles(
        recordUndo: Boolean = true,
        coalesceKey: String? = null,
        transform: (ParticleEmitterConfig) -> ParticleEmitterConfig
    ) {
        val (_, item) = selectedParticleEmitter() ?: return
        val current = item.particles ?: ParticleEmitterConfig()
        val next = transform(current).sanitized()
        if (next == current && item.particles != null) return
        val record = if (coalesceKey != null) shouldRecordClipFunctionsUndo("particles:${item.id}:$coalesceKey") else recordUndo
        mutateParticleItem(item.id, record) { it.copy(particles = next) }
    }

    /** Switches the selected emitter to [type] with that type's look (tracking and timing are kept). */
    fun setSelectedParticleType(type: ParticleType) {
        lastParticleType = type
        val (_, item) = selectedParticleEmitter() ?: return
        val current = item.particles ?: ParticleEmitterConfig()
        if (current.type == type && item.particles != null) return
        mutateParticleItem(item.id, recordUndo = true) {
            it.copy(
                particles = current.withType(type),
                displayName = if (it.displayName == current.type.label) type.label else it.displayName
            )
        }
    }

    /** Length of the selected emitter's layer (a slider drag is one undo step). */
    fun setSelectedParticleDurationMs(durationMs: Long) {
        val (_, item) = selectedParticleEmitter() ?: return
        val maxMs = (item.sourceDurationMs - item.trimStartMs).coerceAtLeast(PARTICLE_MIN_DURATION_MS)
        val d = durationMs.coerceIn(PARTICLE_MIN_DURATION_MS, maxMs)
        if (item.trimEndMs - item.trimStartMs == d) return
        mutateParticleItem(item.id, recordUndo = shouldRecordClipFunctionsUndo("particles:${item.id}:duration")) {
            it.copy(trimEndMs = it.trimStartMs + d)
        }
    }

    /** "Acompanhar tamanho" / "Girar junto" of the selected emitter's track. */
    fun setSelectedParticleTrackingOptions(followScale: Boolean? = null, followRotation: Boolean? = null) {
        updateSelectedParticles { c ->
            val tr = c.tracking ?: return@updateSelectedParticles c
            c.copy(tracking = tr.copy(followScale = followScale ?: tr.followScale, followRotation = followRotation ?: tr.followRotation))
        }
    }

    /**
     * Drops the selected emitter's track; the emitter stays where it is on screen. Without motion keys, its spot at the
     * playhead becomes its fixed position; with keys, each key keeps the spot it had on the track (the nudge offsets
     * of a tracked emitter would otherwise turn into positions from the frame centre and make it jump).
     */
    fun removeParticleTracking() {
        val st = _projectState.value
        val (_, item) = selectedParticleEmitter(st) ?: return
        val cfg = item.particles ?: return
        if (cfg.tracking == null) return
        if (_particleTrack.value.isTracking && _particleTrack.value.emitterId == item.id) cancelParticleTracking(notify = false)
        dropQueuedParticleTrack(item.id)
        val (w, h) = projectCanvasSize(st)
        fun spotAt(localMs: Long): Pair<Float, Float> {
            val pose = ParticleTrackResolver.emitterPoseAt(st, item, cfg, localMs, w, h, pixelSnap = true)
            return ((pose.x / w - 0.5f) * 2f).coerceIn(-1f, 1f) to ((pose.y / h - 0.5f) * 2f).coerceIn(-1f, 1f)
        }
        val keyed = item.resolvedTransform().hasKeyframes()
        val keep: Pair<Float, Float>? = if (keyed) null else {
            val end = st.effectiveEndMs(item)
            spotAt((if (st.playheadMs in item.startMs until end) st.playheadMs else item.startMs) - item.startMs)
        }
        val keySpots: Map<Long, Pair<Float, Float>> =
            if (keyed) item.transform.keyframes.associate { it.timeMs to spotAt(it.timeMs) } else emptyMap()
        mutateParticleItem(item.id, recordUndo = true) { cur ->
            val c = cur.particles ?: return@mutateParticleItem cur
            val untracked = cur.copy(particles = c.copy(tracking = null))
            when {
                keep != null -> untracked.copy(
                    offsetX = keep.first,
                    offsetY = keep.second,
                    transform = untracked.transform.copy(baseOffsetX = keep.first, baseOffsetY = keep.second)
                )
                keySpots.isNotEmpty() -> untracked.copy(
                    transform = untracked.transform.copy(
                        keyframes = untracked.transform.keyframes.map { k ->
                            keySpots[k.timeMs]?.let { (x, y) -> k.copy(offsetX = x, offsetY = y) } ?: k
                        }
                    )
                )
                else -> untracked
            }
        }
        _particleTrack.update { if (it.emitterId == item.id) ParticleTrackUiState() else it }
        notifyUser("Rastreamento removido.")
    }

    /** pt-BR status of [tracking] for the inspector: what the emitter is stuck to, and how sure the track is. */
    fun particleTrackSummary(tracking: ParticleTrackData): ParticleTrackSummary {
        val ptBr = Locale.forLanguageTag("pt-BR")
        val title = when (tracking.mode) {
            ParticleTrackMode.HAND -> "Preso na mão · ${tracking.anchor.label.lowercase(ptBr)}"
            ParticleTrackMode.OBJECT -> "Preso no objeto"
        }
        val pts = tracking.points
        if (pts.isEmpty()) return ParticleTrackSummary(title, "Sem pontos rastreados")
        val confidence = (pts.sumOf { it.confidence.coerceIn(0f, 1f).toDouble() } / pts.size * 100.0).roundToInt()
        val spanMs = (pts.last().sourceTimeMs - pts.first().sourceTimeMs).coerceAtLeast(0L)
        val seconds = String.format(ptBr, "%.1f", spanMs / 1000.0)
        val detail = if (spanMs > 0L) "Confiança $confidence% · $seconds s seguidos" else "Confiança $confidence% · quadro parado"
        return ParticleTrackSummary(title, detail)
    }

    // ---- Pick mode ("Clique na mão ou objeto")

    /**
     * Opens pick mode for the selected emitter: the next click on the preview ([completeParticleTargetPick]) chooses
     * what it follows. Hand detection starts at once, so the preview can highlight the hands it found.
     */
    fun beginParticleTargetPick() {
        val (track, item) = selectedParticleEmitter() ?: run {
            notifyUser("Selecione uma camada de partículas primeiro.")
            return
        }
        stopPlayback()
        pickResolveJob?.cancel()
        _activeTool.value = DesktopToolTab.PARTICLES
        _particlePick.value = ParticlePickUiState(active = true, trackId = track.id, itemId = item.id)
        startParticleHandDetection()
    }

    /** Leaves pick mode (Esc, the pill's "Cancelar", or any change that makes it stale). */
    fun cancelParticleTargetPick() {
        pickResolveJob?.cancel()
        pickResolveJob = null
        handDetectJob?.cancel()
        handDetectJob = null
        if (_particlePick.value != ParticlePickUiState()) _particlePick.value = ParticlePickUiState()
        if (_particleHands.value != ParticleHandDetectUiState()) _particleHands.value = ParticleHandDetectUiState()
    }

    /** Pick mode belongs to one emitter: it ends when that emitter is gone or no longer selected. */
    private fun revalidateParticlePick() {
        val pick = _particlePick.value
        if (!pick.active) return
        val st = _projectState.value
        val selectedId = (st.selection as? SelectionTarget.OverlayItemTarget)?.itemId
        val exists = pick.itemId != null && findOverlay(st, pick.itemId)?.second?.type == OverlayType.PARTICLES
        if (!exists || selectedId != pick.itemId) cancelParticleTargetPick()
    }

    /** A different project: no pick mode, hand results or tracking job of the previous one may survive. */
    private fun resetParticleSession() {
        cancelParticleTargetPick()
        synchronized(aiSlotLock) {
            queuedTracks.clear()
            _particleTrackQueue.value = emptyList()
        }
        cancelParticleTracking(notify = false)
        handPrefetchJob?.cancel()
        handPrefetchJob = null
        particlePathCache = null
        pickAlphaMaps.clear()
        synchronized(handDetectCache) { handDetectCache.clear() }
        _particleTrack.value = ParticleTrackUiState()
    }

    /**
     * The click of pick mode, at ([nx], [ny]) = position on the preview frame (0..1). [placements] and the canvas
     * size come from the preview's renderer (`lastRenderedPlacements()`, `lastRenderedCanvasSize()`); without them
     * the project canvas and the decoded frame sizes are used. A click on a clip starts the tracking job for the
     * emitter picked when pick mode opened; a click on nothing keeps pick mode open with [ParticlePickUiState.missNote].
     */
    fun completeParticleTargetPick(
        nx: Float,
        ny: Float,
        placements: List<RenderedLayerPlacement> = emptyList(),
        canvasW: Int = 0,
        canvasH: Int = 0
    ) {
        val pick = _particlePick.value
        if (!pick.active || pick.resolving) return
        val emitterId = pick.itemId ?: return cancelParticleTargetPick()
        val st = _projectState.value
        if (findOverlay(st, emitterId)?.second?.type != OverlayType.PARTICLES) {
            cancelParticleTargetPick()
            notifyUser("A camada de partículas não existe mais.")
            return
        }
        val (w, h) = if (canvasW > 0 && canvasH > 0) canvasW to canvasH else projectCanvasSize(st)
        val x = nx.coerceIn(0f, 1f) * w
        val y = ny.coerceIn(0f, 1f) * h
        val t = st.playheadMs
        val hands = particleHandsOnCanvas(w, h, placements, st)
        _particlePick.value = pick.copy(resolving = true, missNote = null)
        pickResolveJob?.cancel()
        pickResolveJob = scope.launch {
            val picked = try {
                withContext(Dispatchers.IO) { resolvePickTarget(st, t, x, y, w, h, placements) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val now = _particlePick.value
            if (!now.active || now.itemId != emitterId) return@launch
            if (picked == null) {
                _particlePick.value = now.copy(
                    resolving = false,
                    missNote = "Aqui não há vídeo nem foto para seguir. Clique sobre a pessoa ou o objeto."
                )
                return@launch
            }
            // Leave pick mode without cancelling this coroutine, then start the job.
            pickResolveJob = null
            handDetectJob?.cancel()
            handDetectJob = null
            _particlePick.value = ParticlePickUiState()
            _particleHands.value = ParticleHandDetectUiState()
            // A hand track only for a hand of the clip that was hit: a hand of a clip under it (hidden by the clip
            // on top) would send the tracker looking for a hand that clip does not have.
            val onHand = particlePickOnHand(x, y, hands.filter { it.layerId == picked.clipId })
            startParticleTracking(emitterId, picked, if (onHand) ParticleTrackModeHint.HAND else ParticleTrackModeHint.AUTO, st)
        }
    }

    private fun resolvePickTarget(
        st: ProjectState,
        t: Long,
        x: Float,
        y: Float,
        w: Int,
        h: Int,
        placements: List<RenderedLayerPlacement>
    ): PickedTarget? {
        val sizes = HashMap<String, Pair<Int, Int>>()
        for (p in placements) if (p.sourceW > 0 && p.sourceH > 0) sizes[p.layerId] = p.sourceW to p.sourceH
        for (m in visibleMediaAt(st, t)) {
            if (m.layerId !in sizes) frameSizeOf(m.uri, m.isVideo, m.sourceMs)?.let { sizes[m.layerId] = it }
        }
        return ParticleTrackResolver.pickTarget(
            st, t, x, y, w, h,
            pixelSnap = true,
            sourceSize = { id -> sizes[id] },
            alphaAt = { id, u, v -> pickAlphaAt(st, id, u, v) }
        )
    }

    /** Alpha of a photo with transparency (PNG sticker, frame) on a small grid; null grid = opaque photo. */
    private class PickAlphaMap(private val w: Int, private val h: Int, private val alpha: ByteArray?) {
        fun at(u: Float, v: Float): Float {
            val a = alpha ?: return 1f
            val x = (u * w).toInt().coerceIn(0, w - 1)
            val y = (v * h).toInt().coerceIn(0, h - 1)
            return (a[y * w + x].toInt() and 0xFF) / 255f
        }
    }

    /**
     * Alpha at raw source uv ([u], [v]) of clip [clipId] for the pick click: a see-through spot of a photo (the hole of
     * a PNG frame) lets the click reach the clip under it. Video and opaque photos count as solid. Blocking (decodes
     * the photo once per uri).
     */
    private fun pickAlphaAt(st: ProjectState, clipId: String, u: Float, v: Float): Float {
        val uri = findOverlay(st, clipId)?.second?.takeIf { it.type == OverlayType.IMAGE }?.uriString
            ?: st.mainClips.firstOrNull { it.id == clipId && it.kind == MediaKind.IMAGE }?.uriString
            ?: return 1f
        return pickAlphaMaps.getOrPut(uri) { loadPickAlphaMap(uri) }.at(u, v)
    }

    private fun loadPickAlphaMap(uri: String): PickAlphaMap {
        val img = runCatching { ImageIO.read(DesktopMediaEngine.resolveLocalFile(uri)) }.getOrNull()
        if (img == null || !img.colorModel.hasAlpha() || img.width <= 0 || img.height <= 0) return PickAlphaMap(1, 1, null)
        val scale = minOf(1.0, PICK_ALPHA_GRID_PX.toDouble() / maxOf(img.width, img.height))
        val w = (img.width * scale).toInt().coerceAtLeast(1)
        val h = (img.height * scale).toInt().coerceAtLeast(1)
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val sy = ((y + 0.5) / h * img.height).toInt().coerceIn(0, img.height - 1)
            for (x in 0 until w) {
                val sx = ((x + 0.5) / w * img.width).toInt().coerceIn(0, img.width - 1)
                out[y * w + x] = (img.getRGB(sx, sy) ushr 24).toByte()
            }
        }
        return PickAlphaMap(w, h, out)
    }

    private data class VisibleMedia(val layerId: String, val isOverlay: Boolean, val uri: String, val isVideo: Boolean, val sourceMs: Long)

    /** Video/photo clips on screen at [t]: the main clip (both clips of a transition), then overlay media, top first. */
    private fun visibleMediaAt(st: ProjectState, t: Long): List<VisibleMedia> {
        val out = ArrayList<VisibleMedia>(4)
        val transition = st.activeTransitionAt(t)
        val mains = if (transition != null) {
            listOf(transition.fromClip to transition.fromClipStartMs, transition.toClip to transition.toClipStartMs)
        } else listOfNotNull(st.activeMainClipAt(t))
        // A photo looks the same at any time: source time 0, so scrubbing over it does not search again.
        for ((clip, start) in mains) {
            if (clip.uriString.isBlank()) continue
            val isVideo = clip.kind == MediaKind.VIDEO
            val local = (t - start).coerceIn(0L, (st.effectiveDurationMs(clip, start) - 1L).coerceAtLeast(0L))
            out += VisibleMedia(
                clip.id, false, clip.uriString, isVideo,
                if (isVideo) ParticleTrackResolver.mainClipSourceTimeMs(st, clip, start, local, honourReverse = true) else 0L
            )
        }
        st.activeOverlaysAt(t)
            .map { it.second }
            .filter { (it.type == OverlayType.VIDEO || it.type == OverlayType.IMAGE) && !it.uriString.isNullOrBlank() }
            .asReversed()
            .forEach { o ->
                val isVideo = o.type == OverlayType.VIDEO
                out += VisibleMedia(
                    o.id, true, o.uriString!!, isVideo,
                    if (isVideo) ParticleTrackResolver.overlaySourceTimeMs(st, o, (t - o.startMs).coerceAtLeast(0L), honourReverse = true) else 0L
                )
            }
        return out
    }

    /**
     * Frame size of [uri] with the aspect ratio the compositor sees (ffmpeg auto-rotates video, probed at up to 640 px;
     * photos as read), cached per uri. Blocking: call it off the UI thread.
     */
    private fun frameSizeOf(uri: String, isVideo: Boolean, atMs: Long): Pair<Int, Int>? {
        _mediaFrameSizes.value[uri]?.let { return it }
        val file = DesktopMediaEngine.resolveLocalFile(uri)
        if (!file.exists()) return null
        val size = runCatching {
            if (isVideo) DesktopMediaEngine.extractVideoFrame(file, atMs, maxDim = 640)?.let { it.width to it.height }
            else ImageIO.read(file)?.let { it.width to it.height }
        }.getOrNull()?.takeIf { it.first > 0 && it.second > 0 } ?: return null
        _mediaFrameSizes.update { it + (uri to size) }
        return size
    }

    // ---- Hand detection while picking

    private data class HandDetectRequest(val projectTimeMs: Long, val targets: List<VisibleMedia>)

    private fun startParticleHandDetection() {
        handDetectJob?.cancel()
        _particleHands.value = ParticleHandDetectUiState(searching = true)
        handDetectJob = scope.launch {
            var first = true
            _projectState
                .map { st -> if (st.isPlaying) null else HandDetectRequest(st.playheadMs, visibleMediaAt(st, st.playheadMs).take(MAX_HAND_DETECT_LAYERS)) }
                .distinctUntilChangedBy { it?.targets }
                .collectLatest { req ->
                    // The frame on screen when pick mode opens is searched at once; later frames once the playhead rests.
                    val settleMs = if (first) 0L else HAND_DETECT_SETTLE_MS
                    first = false
                    detectParticleHands(req, settleMs)
                }
        }
    }

    private fun handDetectKey(m: VisibleMedia): String = "${m.uri}|${m.isVideo}|${m.sourceMs}"

    /**
     * Searches the hands of [req]'s frame. A frame searched before shows its hands at once, without a worker. Other
     * frames wait [settleMs] first (a newer playhead move cancels the wait and the search), and wait for another AI
     * tool's job to end, as the pill says, instead of competing with it for memory.
     */
    private suspend fun detectParticleHands(req: HandDetectRequest?, settleMs: Long) {
        if (req == null) {
            _particleHands.value = ParticleHandDetectUiState()
            return
        }
        if (req.targets.isEmpty()) {
            _particleHands.value = ParticleHandDetectUiState(
                projectTimeMs = req.projectTimeMs,
                message = "Não há vídeo nem foto na agulha para procurar mãos."
            )
            return
        }
        // A background search of this frame (new emitter) may be about to fill the cache: wait for it, not twice the work.
        handPrefetchJob?.takeIf { it.isActive }?.let { pending ->
            _particleHands.value = ParticleHandDetectUiState(searching = true, projectTimeMs = req.projectTimeMs)
            pending.join()
        }
        val cached = synchronized(handDetectCache) { req.targets.map { handDetectCache[handDetectKey(it)] } }
        if (cached.none { it == null }) {
            publishDetectedHands(req, cached.map { it.orEmpty() }, error = null)
            return
        }
        _particleHands.value = ParticleHandDetectUiState(searching = true, projectTimeMs = req.projectTimeMs)
        if (settleMs > 0L) delay(settleMs)
        while (true) {
            val otherAi = activeAiJob
            if (otherAi == null || !otherAi.isActive || otherAi === particleTrackJob) break
            _particleHands.value = ParticleHandDetectUiState(
                projectTimeMs = req.projectTimeMs,
                message = "Outra IA está trabalhando. Clicar na mão ou no objeto vai interrompê-la."
            )
            otherAi.join()
            _particleHands.value = ParticleHandDetectUiState(searching = true, projectTimeMs = req.projectTimeMs)
        }
        val perTarget = ArrayList<List<DetectedHand>>(req.targets.size)
        var error: String? = null
        for ((i, m) in req.targets.withIndex()) {
            val hit = cached[i]
            if (hit != null) {
                perTarget += hit
                continue
            }
            val file = DesktopMediaEngine.resolveLocalFile(m.uri)
            if (!file.exists()) {
                perTarget += emptyList<DetectedHand>()
                continue
            }
            withContext(Dispatchers.IO) { frameSizeOf(m.uri, m.isVideo, m.sourceMs) }
            val res = try {
                particleTracker.detectHands(file.absolutePath, m.isVideo, m.sourceMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            res.exceptionOrNull()?.let { e ->
                if (e is CancellationException) throw e
                if (error == null) error = particleAiErrorText(e, detection = true)
            }
            val hands = res.getOrNull()?.filter { it.landmarksUv.size >= HandTrackMath.LANDMARK_COUNT * 2 }
            if (hands != null) synchronized(handDetectCache) { handDetectCache[handDetectKey(m)] = hands }
            perTarget += hands.orEmpty()
        }
        publishDetectedHands(req, perTarget, error)
    }

    private fun publishDetectedHands(req: HandDetectRequest, perTarget: List<List<DetectedHand>>, error: String?) {
        val found = req.targets.zip(perTarget)
            .filter { (_, hands) -> hands.isNotEmpty() }
            .map { (m, hands) -> ParticleLayerHands(m.layerId, m.isOverlay, m.uri, m.sourceMs, hands) }
        _particleHands.value = ParticleHandDetectUiState(
            searching = false,
            projectTimeMs = req.projectTimeMs,
            layers = found,
            message = when {
                found.isNotEmpty() -> null
                error != null -> error
                // The search can miss a small hand: the click still finds it (a closer look around the click).
                else -> NO_HAND_FOUND_MESSAGE
            }
        )
    }

    /**
     * What the user reads when the hand search ([detection]) or the tracking job fails. The worker's own pt-BR
     * messages pass through; a crash report (the last stderr lines of the worker JVM) is replaced by a plain
     * sentence and logged.
     */
    private fun particleAiErrorText(e: Throwable, detection: Boolean): String {
        val raw = e.message?.trim().orEmpty()
        val lowMemory = raw.contains("falta de memória") || raw.contains("OutOfMemoryError")
        val technical = raw.isEmpty() || raw.startsWith("Falha ao executar processo isolado") ||
            raw.contains("Exception") || raw.contains("Error:") || raw.contains("\tat ") || raw.length > 160
        if (lowMemory || technical) System.err.println("EdiPRO: ${if (detection) "busca de mãos" else "rastreamento"} falhou: $raw")
        return when {
            lowMemory -> if (detection) DETECT_LOW_MEMORY_MESSAGE else TRACK_LOW_MEMORY_MESSAGE
            technical -> if (detection) DETECT_FAILED_MESSAGE else TRACK_FAILED_MESSAGE
            else -> raw
        }
    }

    /**
     * The hands of [particleHands] on a [canvasW]×[canvasH] canvas (the preview render canvas), mapped through the
     * compositor's [placements] when they list the layer, else through the shared placement maths.
     */
    fun particleHandsOnCanvas(
        canvasW: Int,
        canvasH: Int,
        placements: List<RenderedLayerPlacement> = emptyList(),
        st: ProjectState = _projectState.value
    ): List<ParticleCanvasHand> {
        val detected = _particleHands.value
        if (detected.layers.isEmpty() || canvasW <= 0 || canvasH <= 0) return emptyList()
        val out = ArrayList<ParticleCanvasHand>()
        for (layer in detected.layers) {
            val map = layerCanvasMapping(st, layer.layerId, canvasW, canvasH, placements) ?: continue
            for (hand in layer.hands) {
                val lm = hand.landmarksUv
                val px = FloatArray(HandTrackMath.LANDMARK_COUNT * 2)
                for (i in 0 until HandTrackMath.LANDMARK_COUNT) {
                    val (x, y) = map.sourceUvToCanvas(lm[2 * i].toDouble(), lm[2 * i + 1].toDouble())
                    px[2 * i] = x
                    px[2 * i + 1] = y
                }
                if (px.any { !it.isFinite() }) continue
                val frame = HandTrackMath.handFrame(px)
                out += ParticleCanvasHand(layer.layerId, layer.isOverlay, hand.score, hand.isRight, px, frame.centerX, frame.centerY, frame.size)
            }
        }
        return out
    }

    /**
     * True when a pick click at canvas point ([canvasX], [canvasY]) counts as a click on one of [hands] (same canvas),
     * i.e. [completeParticleTargetPick] will ask for hand tracking: on a fingertip or the palm, or close enough to the
     * palm centre. The preview uses it to say what a click there will follow.
     */
    fun particlePickOnHand(canvasX: Float, canvasY: Float, hands: List<ParticleCanvasHand>): Boolean =
        particleHandHoverAt(canvasX, canvasY, hands) != null ||
            hands.any { hypot(it.palmX - canvasX, it.palmY - canvasY) <= PICK_ON_HAND_FRACTION * it.sizePx }

    /**
     * The fingertip or palm under canvas point ([canvasX], [canvasY]) among [hands] (same canvas), with the same
     * fingertip snap the tracking job uses; null when the pointer is not on a hand.
     */
    fun particleHandHoverAt(canvasX: Float, canvasY: Float, hands: List<ParticleCanvasHand>): ParticleHandHover? {
        var best: ParticleHandHover? = null
        var bestDist = Float.MAX_VALUE
        hands.forEachIndexed { i, h ->
            val tip = HandTrackMath.nearestFingertip(h.landmarksPx, canvasX, canvasY)
            if (tip != ParticleAnchor.POINT) {
                val (ax, ay) = HandTrackMath.anchorPosition(h.landmarksPx, tip)
                val d = hypot(ax - canvasX, ay - canvasY)
                if (d < bestDist) {
                    bestDist = d
                    best = ParticleHandHover(i, tip, ax, ay)
                }
            } else {
                val d = hypot(h.palmX - canvasX, h.palmY - canvasY)
                if (d <= HandTrackMath.PALM_CENTER_SNAP * h.sizePx && d < bestDist) {
                    bestDist = d
                    best = ParticleHandHover(i, ParticleAnchor.PALM_CENTER, h.palmX, h.palmY)
                }
            }
        }
        return best
    }

    // ---- Tracking job

    private fun startParticleTracking(emitterId: String, picked: PickedTarget, hint: ParticleTrackModeHint, st: ProjectState) {
        val isVideo = if (picked.isOverlay) {
            findOverlay(st, picked.clipId)?.second?.type == OverlayType.VIDEO
        } else {
            st.mainClips.firstOrNull { it.id == picked.clipId }?.kind == MediaKind.VIDEO
        }
        val emitter = findOverlay(st, emitterId)?.second
        val (rangeStart, rangeEnd) = if (isVideo && emitter != null) {
            particleTrackSourceRange(st, emitter, picked)
        } else {
            minOf(picked.trimStartMs, picked.trimEndMs) to maxOf(picked.trimStartMs, picked.trimEndMs)
        }
        val req = ParticleTrackRequest(
            sourceFilePath = DesktopMediaEngine.resolveLocalFile(picked.uri).absolutePath,
            isVideo = isVideo,
            targetClipId = picked.clipId,
            targetUri = picked.uri,
            targetIsOverlay = picked.isOverlay,
            rangeStartMs = rangeStart,
            rangeEndMs = rangeEnd,
            seedSourceMs = picked.sourceTimeMs,
            seedU = picked.sourceU,
            seedV = picked.sourceV,
            modeHint = hint
        )
        synchronized(aiSlotLock) {
            val running = _particleTrack.value
            if (particleTrackJob?.isActive == true && running.isTracking && running.emitterId != null && running.emitterId != emitterId) {
                // Another emitter's track is running: this one waits for it instead of stopping it.
                queuedTracks.removeAll { it.emitterId == emitterId }
                queuedTracks += QueuedParticleTrack(emitterId, req, hint)
                _particleTrackQueue.value = queuedTracks.map { it.emitterId }
                notifyUser(TRACK_QUEUED)
                return
            }
            dropQueuedParticleTrack(emitterId)
            launchParticleTrack(emitterId, req, hint)
        }
    }

    /** Starts the tracking job for [emitterId] in the shared AI slot (a running track of the same emitter is replaced). */
    private fun launchParticleTrack(emitterId: String, req: ParticleTrackRequest, hint: ParticleTrackModeHint): Unit = synchronized(aiSlotLock) {
        val seq = ++particleTrackSeq
        particleTrackJob?.cancel()
        _particleTrack.value = ParticleTrackUiState(
            isTracking = true,
            progress = 0.02f,
            stage = if (hint == ParticleTrackModeHint.HAND) "Preparando o rastreamento da mão…" else "Preparando o rastreamento…",
            emitterId = emitterId
        )
        val job = launchAiJob(AiFeature.PARTICLE_TRACK) {
            var settled = false
            try {
                val res = try {
                    particleTracker.track(req) { p, stage ->
                        if (seq == particleTrackSeq) _particleTrack.update { it.copy(progress = p.coerceIn(0f, 1f), stage = stage) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A tracker that throws instead of returning a failure still ends with a message, not "Cancelado".
                    Result.failure(e)
                }
                if (seq == particleTrackSeq) {
                    res.fold(
                        onSuccess = { data -> applyParticleTrack(emitterId, data) },
                        onFailure = { e ->
                            if (e is CancellationException) throw e
                            _particleTrack.value = ParticleTrackUiState(
                                emitterId = emitterId,
                                lastError = particleAiErrorText(e, detection = false)
                            )
                        }
                    )
                }
                settled = true
            } finally {
                if (!settled && seq == particleTrackSeq) {
                    _particleTrack.update { it.copy(isTracking = false, stage = "Cancelado") }
                }
            }
        }
        particleTrackJob = job
        job.invokeOnCompletion {
            synchronized(aiSlotLock) { if (particleTrackJob === job) particleTrackJob = null }
            // The next emitter in the queue starts once this job is over (finished, failed or cancelled by the user).
            scope.launch { startNextQueuedParticleTrack() }
        }
        Unit
    }

    /** Starts the first queued track whose emitter is still in the project, when no track runs. */
    private fun startNextQueuedParticleTrack() {
        synchronized(aiSlotLock) {
            if (particleTrackJob?.isActive == true) return
            while (queuedTracks.isNotEmpty()) {
                val next = queuedTracks.removeAt(0)
                _particleTrackQueue.value = queuedTracks.map { it.emitterId }
                if (findOverlay(_projectState.value, next.emitterId)?.second?.type != OverlayType.PARTICLES) continue
                launchParticleTrack(next.emitterId, next.req, next.hint)
                return
            }
        }
    }

    /** Takes [emitterId] out of the track queue (its "Tirar da fila", a new pick, its deletion). */
    fun dropQueuedParticleTrack(emitterId: String) {
        synchronized(aiSlotLock) {
            if (queuedTracks.removeAll { it.emitterId == emitterId }) {
                _particleTrackQueue.value = queuedTracks.map { it.emitterId }
            }
        }
    }

    /**
     * Another AI feature takes the slot from a running track: the track and the queue stop, the emitter's panel says
     * why and the status bar says so (it used to end without a word).
     */
    private fun interruptParticleTracking(): Unit = synchronized(aiSlotLock) {
        val running = _particleTrack.value
        val queued = queuedTracks.size
        queuedTracks.clear()
        _particleTrackQueue.value = emptyList()
        particleTrackSeq++
        val job = particleTrackJob
        particleTrackJob = null
        job?.cancel()
        if (running.isTracking) {
            _particleTrack.value = ParticleTrackUiState(emitterId = running.emitterId, lastError = TRACK_INTERRUPTED)
            notifyUser(if (queued > 0) "Rastreamentos das partículas interrompidos: outra IA começou." else "Rastreamento da partícula interrompido: outra IA começou.")
        }
    }

    /** Stores a finished track on emitter [emitterId] (the id captured at the click), wherever it is now. */
    private fun applyParticleTrack(emitterId: String, data: ParticleTrackData) {
        val found = findOverlay(_projectState.value, emitterId)?.second?.takeIf { it.type == OverlayType.PARTICLES }
        if (found == null) {
            _particleTrack.value = ParticleTrackUiState(lastError = "A camada de partículas foi removida antes do fim do rastreamento.")
            notifyUser("Rastreamento descartado: a camada de partículas foi removida.")
            return
        }
        if (!data.isUsable()) {
            _particleTrack.value = ParticleTrackUiState(
                emitterId = emitterId,
                lastError = "Não deu para seguir esse ponto. Tente clicar em uma parte com mais contraste."
            )
            return
        }
        val previous = found.particles?.tracking
        // Keep the user's "Acompanhar tamanho" / "Girar junto" choices when the track is redone.
        val stored = if (previous != null) data.copy(followScale = previous.followScale, followRotation = previous.followRotation) else data
        mutateParticleItem(emitterId, recordUndo = true) { it.withParticleTrack(stored) }
        val summary = particleTrackSummary(stored)
        _particleTrack.value = ParticleTrackUiState(progress = 1f, emitterId = emitterId, lastResult = summary.title)
        notifyUser(if (stored.mode == ParticleTrackMode.HAND) "Partícula presa na mão." else "Partícula presa no objeto.")
    }

    /** The emitter with [data] as its track and its position offset cleared, so it sits exactly on the clicked spot. */
    private fun OverlayItem.withParticleTrack(data: ParticleTrackData): OverlayItem {
        val cfg = (particles ?: ParticleEmitterConfig()).copy(tracking = data)
        val t = transform
        return copy(
            particles = cfg,
            offsetX = 0f,
            offsetY = 0f,
            transform = t.copy(
                baseOffsetX = 0f,
                baseOffsetY = 0f,
                keyframes = t.keyframes.map { it.copy(offsetX = 0f, offsetY = 0f) }
            )
        )
    }

    /** Stops the tracking job, if one is running ([notify]: say so in the status bar). */
    fun cancelParticleTracking(notify: Boolean = true) {
        synchronized(aiSlotLock) {
            particleTrackSeq++
            val job = particleTrackJob
            particleTrackJob = null
            if (job != null) {
                job.cancel()
                if (activeAiJob === job) activeAiJob = null
            }
        }
        val wasTracking = _particleTrack.value.isTracking
        _particleTrack.update { if (it.isTracking) it.copy(isTracking = false, stage = "Cancelado") else it }
        if (notify && wasTracking) notifyUser("Rastreamento cancelado.")
    }

    /**
     * A tracking job whose emitter was deleted (or undone away) stops at once: it would keep a worker busy to the end
     * only to be thrown away. If the emitter comes back (undo), its panel says why it is not tracked. True when a job
     * was stopped (the caller says so in its own message).
     */
    private fun cancelTrackOfRemovedEmitter(): Boolean {
        synchronized(aiSlotLock) {
            val st = _projectState.value
            if (queuedTracks.removeAll { findOverlay(st, it.emitterId)?.second?.type != OverlayType.PARTICLES }) {
                _particleTrackQueue.value = queuedTracks.map { it.emitterId }
            }
        }
        val job = _particleTrack.value
        val id = job.emitterId ?: return false
        if (!job.isTracking || findOverlay(_projectState.value, id)?.second?.type == OverlayType.PARTICLES) return false
        cancelParticleTracking(notify = false)
        _particleTrack.value = ParticleTrackUiState(emitterId = id, lastError = TRACK_EMITTER_REMOVED)
        return true
    }

    // ---- Emitters on the preview

    /**
     * Canvas size of the project at [longEdgePx] on its long side, rounded like the preview renderer. Positions from
     * the helpers below scale with the canvas, so any size with the project's aspect gives the same layout.
     */
    fun projectCanvasSize(st: ProjectState = _projectState.value, longEdgePx: Int = 1080): Pair<Int, Int> {
        val arW = st.aspectRatio.widthRatio
        val arH = st.aspectRatio.heightRatio
        val (w, h) = if (arW >= arH) longEdgePx to (longEdgePx * arH / arW) else (longEdgePx * arW / arH) to longEdgePx
        return (w and 1.inv()).coerceAtLeast(64) to (h and 1.inv()).coerceAtLeast(64)
    }

    /**
     * The particle emitters on screen at the playhead (visible tracks), where the compositor draws them on a
     * [canvasW]×[canvasH] canvas: a tracked emitter sits on its object (plus the nudge).
     */
    fun particleEmitterHandles(canvasW: Int, canvasH: Int, st: ProjectState = _projectState.value): List<ParticleEmitterHandle> {
        if (canvasW <= 0 || canvasH <= 0) return emptyList()
        val t = st.playheadMs
        val selectedId = (st.selection as? SelectionTarget.OverlayItemTarget)?.itemId
        val unit = min(canvasW, canvasH).toFloat()
        return st.activeOverlaysAt(t).filter { it.second.type == OverlayType.PARTICLES }.map { (track, item) ->
            val cfg = item.particles ?: ParticleEmitterConfig()
            val pose = ParticleTrackResolver.emitterPoseAt(st, item, cfg, t - item.startMs, canvasW, canvasH, pixelSnap = true)
            val tracking = cfg.tracking?.takeIf { it.isUsable() }
            val onTarget = tracking != null &&
                ParticleTrackResolver.resolve(st, item, tracking, t, canvasW, canvasH, pixelSnap = true) != null
            ParticleEmitterHandle(
                trackId = track.id,
                itemId = item.id,
                type = cfg.type,
                colorArgb = cfg.colorArgb,
                x = pose.x,
                y = pose.y,
                scale = pose.scale,
                rotationDeg = pose.rotationDeg,
                areaRadiusPx = cfg.emitterRadius * unit * pose.scale,
                tracked = tracking != null,
                onTarget = onTarget,
                selected = item.id == selectedId
            )
        }
    }

    /** The handle under canvas point ([canvasX], [canvasY]) within [hitRadiusPx]; the selected one wins a tie. */
    fun particleEmitterHandleAt(
        canvasX: Float,
        canvasY: Float,
        handles: List<ParticleEmitterHandle>,
        hitRadiusPx: Float
    ): ParticleEmitterHandle? =
        handles
            .filter { hypot(it.x - canvasX, it.y - canvasY) <= hitRadiusPx }
            .minWithOrNull(compareBy<ParticleEmitterHandle>({ !it.selected }, { hypot(it.x - canvasX, it.y - canvasY) }))

    /**
     * Drags emitter [itemId] so its centre lands on canvas point ([canvasX], [canvasY]) of a [canvasW]×[canvasH]
     * canvas at the playhead. A tracked emitter keeps following its object: the drag sets the nudge (its offset from
     * the tracked spot). With motion keys, the key at the playhead is set. The calls of one drag make one undo step.
     */
    fun moveParticleEmitterTo(itemId: String, canvasX: Float, canvasY: Float, canvasW: Int, canvasH: Int) {
        if (canvasW <= 0 || canvasH <= 0 || !canvasX.isFinite() || !canvasY.isFinite()) return
        val st = _projectState.value
        val (track, item) = findOverlay(st, itemId)?.takeIf { it.second.type == OverlayType.PARTICLES } ?: return
        val cfg = item.particles ?: ParticleEmitterConfig()
        val localMs = (st.playheadMs - item.startMs).coerceIn(0L, st.effectiveDurationMs(item))
        val pose = ParticleTrackResolver.emitterPoseAt(st, item, cfg, localMs, canvasW, canvasH, pixelSnap = true)
        val current = item.resolvedTransform().evaluateAt(localMs)
        val nx = (current.offsetX + (canvasX - pose.x) / (0.5f * canvasW)).coerceIn(-1f, 1f)
        val ny = (current.offsetY + (canvasY - pose.y) / (0.5f * canvasH)).coerceIn(-1f, 1f)
        if (kotlin.math.abs(nx - current.offsetX) < 1e-5f && kotlin.math.abs(ny - current.offsetY) < 1e-5f) return
        updateOverlayTransform(
            trackId = track.id,
            itemId = item.id,
            offsetX = nx,
            offsetY = ny,
            recordUndo = shouldRecordClipFunctionsUndo("particles:${item.id}:move")
        )
    }

    /**
     * The path the selected emitter follows over its layer, in px of a [canvasW]×[canvasH] canvas: one polyline
     * (x0, y0, x1, y1, …) per stretch where the tracked object is on screen. Empty when the selected emitter is not
     * tracked. Cached: calls that change only the playhead cost nothing.
     */
    fun selectedEmitterTrackedPath(canvasW: Int, canvasH: Int, st: ProjectState = _projectState.value): List<FloatArray> {
        if (canvasW <= 0 || canvasH <= 0) return emptyList()
        val (_, item) = selectedParticleEmitter(st) ?: return emptyList()
        val tracking = item.particles?.tracking?.takeIf { it.isUsable() } ?: return emptyList()
        particlePathCache?.let { c ->
            if (c.mainClips === st.mainClips && c.overlayTracks === st.overlayTracks && c.projectSpeed === st.projectSpeed &&
                c.canvasBackground === st.canvasBackground && c.itemId == item.id && c.canvasW == canvasW && c.canvasH == canvasH
            ) return c.path
        }
        val durMs = st.effectiveDurationMs(item).coerceAtLeast(1L)
        val stepMs = (durMs / TRACK_PATH_MAX_SAMPLES).coerceIn(TRACK_PATH_MIN_STEP_MS, TRACK_PATH_MAX_STEP_MS)
        val segments = ArrayList<FloatArray>()
        var current = ArrayList<Float>()
        fun flush() {
            if (current.size >= 4) segments += current.toFloatArray()
            current = ArrayList()
        }
        var local = 0L
        while (local <= durMs) {
            val anchor = ParticleTrackResolver.resolve(st, item, tracking, item.startMs + local, canvasW, canvasH, pixelSnap = true)
            if (anchor == null) {
                flush()
            } else {
                val nudge = item.evaluateTransformAt(local)
                current += anchor.x + nudge.offsetX * 0.5f * canvasW
                current += anchor.y + nudge.offsetY * 0.5f * canvasH
            }
            if (local == durMs) break
            local = (local + stepMs).coerceAtMost(durMs)
        }
        flush()
        particlePathCache = ParticlePathCache(st.mainClips, st.overlayTracks, st.projectSpeed, st.canvasBackground, item.id, canvasW, canvasH, segments)
        return segments
    }

    // ---- Layer placement on the preview canvas (hands, Luz 3D bulbs)

    /** Source/oriented uv <-> px of one layer on a [canvasW]×[canvasH] canvas (a placement of another size is scaled). */
    private class LayerCanvasMapping(val placement: ClipPlacement, canvasW: Int, canvasH: Int) {
        private val sx = canvasW.toDouble() / placement.canvasW.coerceAtLeast(1)
        private val sy = canvasH.toDouble() / placement.canvasH.coerceAtLeast(1)

        fun sourceUvToCanvas(u: Double, v: Double): Pair<Float, Float> {
            val (x, y) = placement.canvasPxOfSourceUv(u, v)
            return (x * sx).toFloat() to (y * sy).toFloat()
        }
    }

    private fun layerCanvasMapping(
        st: ProjectState,
        layerId: String,
        canvasW: Int,
        canvasH: Int,
        placements: List<RenderedLayerPlacement>
    ): LayerCanvasMapping? {
        placements.firstOrNull { it.layerId == layerId }?.let { return LayerCanvasMapping(it.placement, canvasW, canvasH) }
        return computedPlacement(st, layerId, canvasW, canvasH)?.let { LayerCanvasMapping(it, canvasW, canvasH) }
    }

    /**
     * Placement of layer [layerId] at the playhead from the shared maths, with the decoded frame size when known.
     * An unknown size is probed in the background ([mediaFrameSizes] then updates); until it arrives the layer is
     * placed as if it had the canvas shape.
     */
    private fun computedPlacement(st: ProjectState, layerId: String, canvasW: Int, canvasH: Int): ClipPlacement? {
        val t = st.playheadMs
        val sizes = _mediaFrameSizes.value
        st.activeOverlaysAt(t).firstOrNull { it.second.id == layerId }?.second?.let { o ->
            val known = o.uriString?.let { uri -> sizes[uri] ?: run { probeFrameSizeLater(uri, o.type == OverlayType.VIDEO); null } }
            val (sw, sh) = known ?: (canvasW to canvasH)
            return ParticleTrackResolver.overlayPlacement(st, o, (t - o.startMs).coerceAtLeast(0L), sw, sh, canvasW, canvasH, pixelSnap = true)
        }
        val clip = st.mainClips.firstOrNull { it.id == layerId } ?: return null
        val start = st.mainClipStartMs(clip.id)
        val local = (t - start).coerceIn(0L, (st.effectiveDurationMs(clip, start) - 1L).coerceAtLeast(0L))
        val known = sizes[clip.uriString] ?: run { probeFrameSizeLater(clip.uriString, clip.kind == MediaKind.VIDEO); null }
        val (sw, sh) = known ?: (canvasW to canvasH)
        return ParticleTrackResolver.mainClipPlacement(st, clip, start, local, sw, sh, canvasW, canvasH, pixelSnap = true)
    }

    /** Learns [uri]'s frame size off the UI thread, once per uri; [mediaFrameSizes] updates when it is known. */
    private fun probeFrameSizeLater(uri: String, isVideo: Boolean) {
        if (uri.isBlank() || _mediaFrameSizes.value.containsKey(uri) || !frameSizeProbes.add(uri)) return
        scope.launch(Dispatchers.IO) { runCatching { frameSizeOf(uri, isVideo, 0L) } }
    }

    /**
     * Canvas px (of a [canvasW]×[canvasH] canvas) where relight light ([lightX], [lightY]) of the Luz 3D target sits,
     * mapped through the target's oriented image (crop, mirror, turns, fit, pose); null without a target.
     */
    fun relightLightCanvasPx(
        lightX: Float,
        lightY: Float,
        canvasW: Int,
        canvasH: Int,
        placements: List<RenderedLayerPlacement> = emptyList()
    ): Pair<Float, Float>? {
        if (canvasW <= 0 || canvasH <= 0) return null
        val st = _projectState.value
        val target = resolveActiveVisualTarget(st) ?: return null
        placements.firstOrNull { it.layerId == target.id }?.let { return relightLightToCanvasPx(lightX, lightY, it, canvasW, canvasH) }
        val placement = computedPlacement(st, target.id, canvasW, canvasH) ?: return null
        return relightLightToCanvasPx(lightX, lightY, placement)
    }

    /** Inverse of [relightLightCanvasPx]: the light x/y under a canvas point (not clamped); null without a target. */
    fun relightLightFromCanvas(
        canvasX: Float,
        canvasY: Float,
        canvasW: Int,
        canvasH: Int,
        placements: List<RenderedLayerPlacement> = emptyList()
    ): Pair<Float, Float>? {
        if (canvasW <= 0 || canvasH <= 0) return null
        val st = _projectState.value
        val target = resolveActiveVisualTarget(st) ?: return null
        placements.firstOrNull { it.layerId == target.id }?.let { return relightLightFromCanvasPx(canvasX, canvasY, it, canvasW, canvasH) }
        val placement = computedPlacement(st, target.id, canvasW, canvasH) ?: return null
        return relightLightFromCanvasPx(canvasX, canvasY, placement)
    }
}
