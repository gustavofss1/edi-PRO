package com.edipro.desktop.state

import com.edipro.desktop.ai.AiWorkerRequest
import com.edipro.desktop.ai.DesktopAiWorkerClient
import com.edipro.desktop.ai.DesktopAiWorkerMain
import com.edipro.desktop.ai.DesktopModelManager
import com.edipro.desktop.media.DesktopAudioPreviewPlayer
import com.edipro.desktop.media.DesktopClipPlaybackFx
import com.edipro.desktop.media.DesktopExtraExportEngine
import com.edipro.desktop.media.DesktopLutEntry
import com.edipro.desktop.media.DesktopLutLibrary
import com.edipro.desktop.media.MediaProbeResult
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.platform.SystemMemoryInspector
import com.edipro.desktop.platform.ZorinFileDialogs
import com.edipro.videoeditor.data.FreezeFrameHelper
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.math.min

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
    val evaluated: EvaluatedTransform
)

/**
 * Complete reactive Desktop Studio state controller for EdiPRO on Zorin OS.
 * Orchestrates `:shared-core` state mutations, undo/redo, auto-save, `.edipro.zip` transfer,
 * FFmpeg playback & export, and isolated child JVM ONNX AI workers.
 */
class DesktopEditorController(
    val repository: DesktopProjectRepository = DesktopProjectRepository(),
    val models: DesktopModelManager = DesktopModelManager()
) {
    companion object {
        const val AUTO_CAPTIONS_TRACK_ID = "layer-auto-captions"
        private const val MAX_UNDO = 40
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
    private var activeAiJob: Job? = null
    private var exportJob: Job? = null
    private var bannerJob: Job? = null
    private var updateJob: Job? = null
    private var bulkAiJob: Job? = null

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
        activeAiJob?.cancel()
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
        _statusBanner.value = msg
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(4_500L)
            if (_statusBanner.value == msg) _statusBanner.value = null
        }
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    fun selectTool(tool: DesktopToolTab) {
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
        redoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = undoStack.removeLast()
        updateUndoFlags()
        scheduleAutoSave()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        stopPlayback()
        undoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = redoStack.removeLast()
        updateUndoFlags()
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
        seekTo(_projectState.value.playheadMs + deltaFrames * 33L)
    }

    fun zoomTimeline(multiplier: Float) {
        _projectState.update { it.copy(zoomPxPerSec = (it.zoomPxPerSec * multiplier).coerceIn(24f, 220f)) }
    }

    fun setSelection(target: SelectionTarget) {
        _projectState.update { it.copy(selection = target) }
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
                val uri = item.uriString ?: return@launch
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
                    "Clipe principal"
                }
            }
            is SelectionTarget.AudioClipTarget -> {
                if (current.audioClips.none { it.id == sel.clipId }) null
                else {
                    commitMutation { st ->
                        st.copy(audioClips = st.audioClips.filterNot { it.id == sel.clipId }, selection = SelectionTarget.None)
                    }
                    "Áudio"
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
                    if (targetItem.type == OverlayType.TEXT) "Texto" else "Camada"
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
                    "Texto"
                } else null
            }
        }
        if (label != null) {
            notifyUser("$label excluído.")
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
        val label = if (targetItem.type == OverlayType.TEXT) "Texto" else "Camada"
        notifyUser("$label excluído.")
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
                val copy = item.copy(id = UUID.randomUUID().toString(), startMs = st.effectiveEndMs(item))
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

    fun updateOverlayTransform(trackId: String, itemId: String, offsetX: Float? = null, offsetY: Float? = null, scale: Float? = null, rotation: Float? = null, opacity: Float? = null) {
        commitMutation(recordUndo = false) { st ->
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
                label = "Camada: ${item.displayName}",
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
        st.selectedOverlayItem()?.second?.takeIf { it.type != OverlayType.TEXT }?.let { item ->
            return DesktopColorTarget("Camada: ${item.displayName}", isOverlay = true, config = item.colorManagement)
        }
        val mainClip = st.selectedMainClip() ?: st.activeMainClipAt(st.playheadMs)?.first ?: st.mainClips.firstOrNull()
            ?: return null
        return DesktopColorTarget("Principal: ${mainClip.displayName}", isOverlay = false, config = mainClip.colorManagement)
    }

    fun setSelectedColorManagement(config: ColorManagementConfig, recordUndo: Boolean = true) {
        val st = _projectState.value
        val ovSel = st.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null && st.selectedOverlayItem()?.second?.type != OverlayType.TEXT) {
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
                        if (item.type != OverlayType.TEXT && matches(item.colorManagement)) {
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
                label = "Camada: ${item.displayName}",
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
                label = "Camada: ${item.displayName}",
                isOverlay = true,
                isText = item.type == OverlayType.TEXT,
                clipId = item.id,
                trackId = track.id,
                clipStartMs = item.startMs,
                clipDurationMs = effDur,
                localTimeMs = localMs,
                transform = resolved,
                evaluated = resolved.evaluateAt(localMs)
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

    fun applyKenBurnsPreset(preset: KenBurnsPreset) {
        mutateSelectedTransform(recordUndo = true) { target, cur ->
            cur.applyKenBurnsPreset(preset, target.clipDurationMs)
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
            else -> notifyUser("Abra Transformar, Volume, Velocidade ou Luz 3D para adicionar chaves (◆).")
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

    fun cancelActiveAiJob() {
        activeAiJob?.cancel()
        activeAiJob = null
        _voiceAiState.update { it.copy(isProcessing = false, processingStage = "Cancelado") }
        _voiceFxState.update { it.copy(isProcessing = false) }
        _stemState.update { it.copy(isSeparating = false, separationStage = "Cancelado") }
        _bgRemovalState.update { it.copy(isProcessing = false, stageText = "Cancelado") }
        _speedUiState.update { it.copy(isInterpolating = false, stageText = "Cancelado") }
        _relightState.update { it.copy(isAnalyzing = false, stageText = "Cancelado") }
        _captionState.update { it.copy(isTranscribing = false, stageText = "Cancelado") }
        _smartCutState.update { it.copy(isAnalyzing = false, stageText = "Cancelado") }
        _enhanceState.update { it.copy(isProcessing = false, stageText = "Cancelado") }
        _reframeState.update { it.copy(isTracking = false, stageText = "Cancelado") }
        notifyUser("Processamento de IA cancelado.")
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _voiceAiState.update { it.copy(isProcessing = true, processingProgress = 0.02f, processingStage = "Iniciando MossFormer2...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _voiceFxState.update { it.copy(selectedEffect = effect, isProcessing = true, progress = 0.05f, statusText = "Aplicando ${effect.label}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _stemState.update { it.copy(isSeparating = true, separationProgress = 0.02f, separationStage = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _bgRemovalState.update { it.copy(isProcessing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _speedUiState.update { it.copy(isInterpolating = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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

    fun moveRelightLight(lightId: String, normX: Float, normY: Float) {
        val localMs = resolveActiveVisualLocalMs()
        mutateActiveRelight(recordUndo = false) { cur ->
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _relightState.update { it.copy(isAnalyzing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _captionState.update { it.copy(isTranscribing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _smartCutState.update { it.copy(isAnalyzing = true, progress = 0.05f, stageText = "Analisando silêncios...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _smartCutState.update { it.copy(isAnalyzing = true, progress = 0.05f, stageText = "Detectando BPM e batidas...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _enhanceState.update { it.copy(isProcessing = true, progress = 0.02f, stageText = "Iniciando ${variant.shortLabel}...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
        activeAiJob?.cancel()
        activeAiJob = scope.launch {
            _reframeState.update { it.copy(isTracking = true, progress = 0.02f, stageText = "Iniciando YuNet Face IA...", lastError = null) }
            val res = DesktopAiWorkerClient.runIsolatedJob(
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
}
