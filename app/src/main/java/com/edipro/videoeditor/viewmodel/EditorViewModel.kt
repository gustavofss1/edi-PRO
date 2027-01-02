package com.edipro.videoeditor.viewmodel

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.edipro.videoeditor.ai.HuggingFaceModelManager
import com.edipro.videoeditor.ai.MossFormer2VoiceEnhancer
import com.edipro.videoeditor.ai.ScNetModelManager
import com.edipro.videoeditor.ai.ScNetStemSeparator
import com.edipro.videoeditor.ai.VoiceEffectsProcessor
import com.edipro.videoeditor.export.VideoExportEngine
import com.edipro.videoeditor.media.MediaMetadataHelper
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.AiVoiceUiState
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.CropAspectPreset
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.ExportUiState
import com.edipro.videoeditor.model.KenBurnsPreset
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import com.edipro.videoeditor.model.StemSeparationUiState
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.TrackReference
import com.edipro.videoeditor.model.TransformEasing
import com.edipro.videoeditor.model.TransformKeyframe
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.VoiceFxUiState
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.model.VolumeScope
import coil.Coil
import com.edipro.videoeditor.player.PreviewPlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class ActiveVolumeContext(
    val scope: VolumeScope,
    val title: String,
    val subtitle: String,
    val automation: VolumeAutomation,
    val localTimeMs: Long,
    val durationMs: Long,
    val available: Boolean
)

data class ActiveStemsContext(
    val targetId: String?,
    val targetName: String,
    val stems: StemSeparationData?,
    val clipStartMs: Long,
    val localTimeMs: Long,
    val durationMs: Long
)

data class ActiveBgRemovalContext(
    val targetId: String?,
    val targetName: String,
    val isVideo: Boolean,
    val isOverlayLayer: Boolean,
    val sourceUri: Uri?,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val cutout: com.edipro.videoeditor.model.BackgroundCutoutData?
)

data class ActiveSpeedContext(
    val scope: com.edipro.videoeditor.model.SpeedScope,
    val targetId: String?,
    val title: String,
    val subtitle: String,
    val automation: com.edipro.videoeditor.model.SpeedAutomation,
    val clipStartMs: Long,
    val localOutputTimeMs: Long,
    val localSourceTimeMs: Long,
    val rawSourceDurationMs: Long,
    val outputDurationMs: Long,
    val sourceUri: Uri?,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val rifeFrames: com.edipro.videoeditor.model.RifeInterpolationData?,
    val hasSlowMotion: Boolean,
    val available: Boolean
)

data class ActiveRelightContext(
    val targetId: String?,
    val targetName: String,
    val isVideo: Boolean,
    val isOverlayLayer: Boolean,
    val sourceUri: Uri?,
    val clipStartMs: Long,
    val localOutputTimeMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val relight: com.edipro.videoeditor.model.RelightData?
)

data class ActiveCaptionContext(
    val targetId: String?,
    val targetName: String,
    val sourceUri: Uri?,
    val clipStartMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val speedAutomation: com.edipro.videoeditor.model.SpeedAutomation = com.edipro.videoeditor.model.SpeedAutomation()
)

data class ActiveEnhanceContext(
    val targetId: String?,
    val targetName: String,
    val isVideo: Boolean,
    val sourceUri: Uri?,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val enhance: com.edipro.videoeditor.model.VideoEnhanceData?
)

data class ActiveReframeContext(
    val targetId: String?,
    val targetName: String,
    val isVideo: Boolean,
    val sourceUri: Uri?,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val speedAutomation: com.edipro.videoeditor.model.SpeedAutomation = com.edipro.videoeditor.model.SpeedAutomation(),
    val reframe: com.edipro.videoeditor.model.AutoReframeData?
)

enum class UniversalKeyframeTarget {
    NONE,
    VOLUME,
    SPEED,
    STEM,
    RELIGHT,
    TRANSFORM
}

data class ActiveTransformContext(
    val label: String,
    val isOverlay: Boolean,
    val isText: Boolean,
    val clipId: String,
    val trackId: String? = null,
    val clipStartMs: Long,
    val clipDurationMs: Long,
    val localTimeMs: Long,
    val transform: com.edipro.videoeditor.model.ClipTransformData,
    val evaluated: com.edipro.videoeditor.model.EvaluatedTransform
)

data class UniversalKeyframeState(
    val target: UniversalKeyframeTarget = UniversalKeyframeTarget.NONE,
    val label: String = "",
    val hasKeyframeAtPlayhead: Boolean = false,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val keyframeCount: Int = 0
) {
    val supported: Boolean
        get() = target != UniversalKeyframeTarget.NONE
}

class EditorViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val AUTO_CAPTIONS_TRACK_ID = "layer-auto-captions"
        const val AUTO_CAPTIONS_TRACK_NAME = "Legendas IA"

        /** A new particle emitter runs this long on the timeline. */
        const val PARTICLE_DEFAULT_DURATION_MS = 5_000L
        const val PARTICLE_MIN_DURATION_MS = 500L
        /** Same cap as any non-video layer (see trimSelectedBounds). */
        const val PARTICLE_MAX_DURATION_MS = 60_000L
        /** Emitters have no media: their "source" is long enough for any trim or split. */
        const val PARTICLE_SOURCE_DURATION_MS = 600_000L
    }

    private val appContext = application.applicationContext
    val playbackController = PreviewPlaybackController(appContext)
    private val modelManager = HuggingFaceModelManager(appContext)
    private val voiceEnhancer = MossFormer2VoiceEnhancer(appContext, modelManager)
    private val voiceEffectsProcessor = VoiceEffectsProcessor(appContext)
    private val scNetModelManager = ScNetModelManager(appContext)
    private val scNetSeparator = ScNetStemSeparator(appContext, scNetModelManager)
    private val bgRemovalModelManager = com.edipro.videoeditor.ai.BgRemovalModelManager(appContext)
    private val bgRemovalEngine = com.edipro.videoeditor.ai.BackgroundRemovalEngine(appContext, bgRemovalModelManager)
    private val relightModelManager = com.edipro.videoeditor.ai.RelightDepthModelManager(appContext)
    private val relightEngine = com.edipro.videoeditor.ai.Relight3DEngine(appContext, relightModelManager)
    private val whisperModelManager = com.edipro.videoeditor.ai.WhisperModelManager(appContext)
    private val whisperEngine = com.edipro.videoeditor.ai.WhisperAutoCaptionEngine(appContext, whisperModelManager)
    private val sileroVadModelManager = com.edipro.videoeditor.ai.SileroVadModelManager(appContext)
    private val smartCutEngine = com.edipro.videoeditor.ai.SileroVadAndBeatEngine(appContext, sileroVadModelManager)
    private val superResModelManager = com.edipro.videoeditor.ai.SuperResModelManager(appContext)
    private val superResEngine = com.edipro.videoeditor.ai.SuperResolutionEngine(appContext, superResModelManager)
    private val yuNetModelManager = com.edipro.videoeditor.ai.YuNetModelManager(appContext)
    private val autoReframeEngine = com.edipro.videoeditor.ai.AutoReframeEngine(appContext, yuNetModelManager)
    private val rifeModelManager = com.edipro.videoeditor.ai.RifeModelManager(appContext)
    private val rifeInterpolator = com.edipro.videoeditor.ai.RifeFrameInterpolator(appContext, rifeModelManager)
    private val exportEngine = VideoExportEngine(appContext)
    private val projectRepository = com.edipro.videoeditor.data.ProjectRepository(appContext)

    private val _isInEditor = MutableStateFlow(false)
    val isInEditor: StateFlow<Boolean> = _isInEditor.asStateFlow()

    private val _savedProjects = MutableStateFlow<List<com.edipro.videoeditor.model.SavedProjectSummary>>(emptyList())
    val savedProjects: StateFlow<List<com.edipro.videoeditor.model.SavedProjectSummary>> = _savedProjects.asStateFlow()

    private val _projectState = MutableStateFlow(ProjectState())
    val projectState: StateFlow<ProjectState> = _projectState.asStateFlow()

    private val _aiState = MutableStateFlow(
        AiVoiceUiState(
            modelStatus = if (modelManager.isModelReady()) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val aiState: StateFlow<AiVoiceUiState> = _aiState.asStateFlow()

    private val _voiceFxState = MutableStateFlow(VoiceFxUiState())
    val voiceFxState: StateFlow<VoiceFxUiState> = _voiceFxState.asStateFlow()

    private val _stemsState = MutableStateFlow(
        StemSeparationUiState(
            scnetMobileStatus = if (scNetModelManager.isModelReady(ScNetModelVariant.SCNET_MOBILE_2_75S)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            scnetStatus = if (scNetModelManager.isModelReady(ScNetModelVariant.SCNET)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            scnetLargeStatus = if (scNetModelManager.isModelReady(ScNetModelVariant.SCNET_LARGE)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val stemsState: StateFlow<StemSeparationUiState> = _stemsState.asStateFlow()

    private val _bgRemovalState = MutableStateFlow(
        com.edipro.videoeditor.model.BgRemovalUiState(
            rmbgStatus = if (bgRemovalModelManager.isModelReady(com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            birefnetStatus = if (bgRemovalModelManager.isModelReady(com.edipro.videoeditor.model.BgRemovalModelVariant.BIREFNET_LITE)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val bgRemovalState: StateFlow<com.edipro.videoeditor.model.BgRemovalUiState> = _bgRemovalState.asStateFlow()

    private val _relightState = MutableStateFlow(
        com.edipro.videoeditor.model.RelightUiState(
            int8Status = if (relightModelManager.isModelReady(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            fp16Status = if (relightModelManager.isModelReady(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val relightState: StateFlow<com.edipro.videoeditor.model.RelightUiState> = _relightState.asStateFlow()

    private val _captionState = MutableStateFlow(
        com.edipro.videoeditor.model.AutoCaptionUiState(
            tinyStatus = if (whisperModelManager.isModelReady(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_TINY_INT8)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            baseStatus = if (whisperModelManager.isModelReady(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_BASE_INT8)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val captionState: StateFlow<com.edipro.videoeditor.model.AutoCaptionUiState> = _captionState.asStateFlow()

    private val _smartCutState = MutableStateFlow(
        com.edipro.videoeditor.model.SmartCutUiState(
            vadModelStatus = if (sileroVadModelManager.isModelReady()) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val smartCutState: StateFlow<com.edipro.videoeditor.model.SmartCutUiState> = _smartCutState.asStateFlow()

    private val _enhanceState = MutableStateFlow(
        com.edipro.videoeditor.model.EnhanceUiState(
            esrganStatus = if (superResModelManager.isModelReady(com.edipro.videoeditor.model.SuperResModelVariant.REALESRGAN_X4_V3)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            swin2srStatus = if (superResModelManager.isModelReady(com.edipro.videoeditor.model.SuperResModelVariant.SWIN2SR_X2)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val enhanceState: StateFlow<com.edipro.videoeditor.model.EnhanceUiState> = _enhanceState.asStateFlow()

    private val _reframeState = MutableStateFlow(
        com.edipro.videoeditor.model.AutoReframeUiState(
            modelStatus = if (yuNetModelManager.isModelReady()) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val reframeState: StateFlow<com.edipro.videoeditor.model.AutoReframeUiState> = _reframeState.asStateFlow()

    private val _speedState = MutableStateFlow(
        com.edipro.videoeditor.model.SpeedUiState(
            rifeLiteStatus = if (rifeModelManager.isModelReady(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE)) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
            rifeFullStatus = if (rifeModelManager.isModelReady(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V426_FULL)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val speedState: StateFlow<com.edipro.videoeditor.model.SpeedUiState> = _speedState.asStateFlow()

    private val _exportState = MutableStateFlow(ExportUiState())
    val exportState: StateFlow<ExportUiState> = _exportState.asStateFlow()

    private val _updateState = MutableStateFlow(com.edipro.videoeditor.update.AndroidUpdateUiState())
    val updateState: StateFlow<com.edipro.videoeditor.update.AndroidUpdateUiState> = _updateState.asStateFlow()

    private val _bulkAiDownloadState = MutableStateFlow(com.edipro.videoeditor.model.BulkAiDownloadState())
    val bulkAiDownloadState: StateFlow<com.edipro.videoeditor.model.BulkAiDownloadState> = _bulkAiDownloadState.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val undoStack = ArrayDeque<ProjectState>()
    private val redoStack = ArrayDeque<ProjectState>()

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var playbackJob: Job? = null
    private var scNetJob: Job? = null
    private var bgRemovalJob: Job? = null
    private var relightJob: Job? = null
    private var captionJob: Job? = null
    private var smartCutJob: Job? = null
    private var enhanceJob: Job? = null
    private var reframeJob: Job? = null
    private var rifeJob: Job? = null
    private var autoSaveJob: Job? = null
    private var updateJob: Job? = null
    private var bulkAiJob: Job? = null

    init {
        refreshSavedProjects()
        refreshAllAiModelStatuses()
        checkForAppUpdates(manual = false)
    }

    fun checkForAppUpdates(manual: Boolean = false) {
        if (_updateState.value.isChecking || _updateState.value.isDownloading) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _updateState.update { it.copy(isChecking = true, errorMessage = null) }
            val result = com.edipro.videoeditor.data.AppUpdateChecker.checkForUpdate(
                platform = com.edipro.videoeditor.data.AppUpdatePlatform.ANDROID_APK,
                currentVersion = com.edipro.videoeditor.BuildConfig.VERSION_NAME
            )
            result.fold(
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
                            showToast("Nova versão v${release.versionName} encontrada!")
                        } else {
                            showToast("Você já está na versão mais recente (v${com.edipro.videoeditor.BuildConfig.VERSION_NAME}).")
                        }
                    }
                },
                onFailure = { err ->
                    _updateState.update { it.copy(isChecking = false) }
                    if (manual) {
                        showToast("Não foi possível verificar atualizações: ${err.message ?: "sem conexão"}")
                    }
                }
            )
        }
    }

    fun startAppUpdateDownloadAndInstall() {
        val current = _updateState.value
        val existingPath = current.downloadedApkPath
        if (existingPath != null) {
            val existingFile = java.io.File(existingPath)
            if (existingFile.exists() && existingFile.length() > 1_000_000L) {
                val launched = com.edipro.videoeditor.update.AndroidAutoUpdater.launchApkInstaller(appContext, existingFile)
                if (!launched) {
                    showToast("Ative 'Permitir desta fonte' e toque em Instalar novamente.")
                }
                return
            }
        }
        val release = current.availableRelease ?: return
        if (current.isDownloading) return

        updateJob?.cancel()
        updateJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _updateState.update {
                it.copy(isDownloading = true, downloadProgress = 0f, errorMessage = null, statusText = "Conectando...")
            }
            runCatching {
                com.edipro.videoeditor.update.AndroidAutoUpdater.downloadUpdateApk(
                    context = appContext,
                    release = release,
                    onProgress = { pct, text ->
                        _updateState.update {
                            it.copy(downloadProgress = pct, statusText = text)
                        }
                    }
                )
            }.fold(
                onSuccess = { apkFile ->
                    _updateState.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 1f,
                            downloadedApkPath = apkFile.absolutePath,
                            statusText = "Pronto para instalar v${release.versionName}"
                        )
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        val launched = com.edipro.videoeditor.update.AndroidAutoUpdater.launchApkInstaller(appContext, apkFile)
                        if (!launched) {
                            showToast("Ative 'Permitir desta fonte' e toque em Instalar APK.")
                        }
                    }
                },
                onFailure = { err ->
                    _updateState.update {
                        it.copy(
                            isDownloading = false,
                            errorMessage = err.message ?: "Erro ao baixar atualização."
                        )
                    }
                }
            )
        }
    }

    fun dismissUpdateBanner() {
        _updateState.update { it.copy(dismissed = true) }
    }

    fun refreshSavedProjects() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _savedProjects.value = projectRepository.listProjects()
        }
    }

    fun exportPortableProjectBundle(projectId: String, destUri: Uri) {
        viewModelScope.launch {
            showToast("Empacotando projeto + mídias (.edipro.zip)...")
            val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                projectRepository.exportPortableBundleToUri(projectId, destUri)
            }
            res.fold(
                onSuccess = { summary ->
                    val mb = summary.totalBytesWritten / (1024f * 1024f)
                    showToast("Projeto exportado (${summary.bundledMediaCount} mídias • ${String.format("%.1f", mb)} MB)! Abra no Zorin OS.")
                },
                onFailure = { err ->
                    showToast(err.message ?: "Erro ao exportar pacote .edipro.zip.")
                }
            )
        }
    }

    fun importPortableProjectBundle(sourceUri: Uri) {
        viewModelScope.launch {
            showToast("Importando projeto .edipro.zip...")
            val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                projectRepository.importPortableBundleFromUri(sourceUri)
            }
            res.fold(
                onSuccess = { imported ->
                    refreshSavedProjects()
                    showToast("Projeto '${imported.projectName}' importado com sucesso!")
                    openSavedProject(imported.projectId)
                },
                onFailure = { err ->
                    showToast(err.message ?: "Erro ao importar arquivo .edipro.zip.")
                }
            )
        }
    }

    fun createNewProject() {
        pausePlayback()
        playbackController.stopCompareAudio()
        val nextNum = _savedProjects.value.size + 1
        val now = System.currentTimeMillis()
        val fresh = ProjectState(
            projectId = UUID.randomUUID().toString(),
            projectName = "Projeto $nextNum",
            createdAtMs = now,
            updatedAtMs = now
        )
        undoStack.clear()
        redoStack.clear()
        updateUndoRedoFlags()
        _projectState.value = fresh
        playbackController.syncState(fresh, forceSeek = true)
        _isInEditor.value = true
        saveProjectAsync(fresh)
    }

    fun openSavedProject(projectId: String) {
        pausePlayback()
        playbackController.stopCompareAudio()
        viewModelScope.launch {
            val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                projectRepository.loadProject(projectId)
            }
            if (loaded == null) {
                showToast("Não foi possível abrir o projeto.")
                refreshSavedProjects()
                return@launch
            }
            undoStack.clear()
            redoStack.clear()
            updateUndoRedoFlags()
            _projectState.value = loaded.copy(isPlaying = false, activeTool = ActiveToolTab.NONE)
            playbackController.syncState(_projectState.value, forceSeek = true)
            _isInEditor.value = true
            if (com.edipro.videoeditor.model.ReversedClipGuard.usesDesktopOnlyClipFunctions(loaded)) {
                showToast("Este projeto usa Reverso ou Fade de clipe do EdiPRO Desktop: no celular eles ainda não aparecem na prévia nem na exportação, mas ficam salvos no projeto.")
            }
        }
    }

    fun returnToProjectsHome() {
        pausePlayback()
        playbackController.stopCompareAudio()
        val snapshot = _projectState.value.copy(isPlaying = false, activeTool = ActiveToolTab.NONE)
        _projectState.value = snapshot
        _isInEditor.value = false
        saveProjectAsync(snapshot)
    }

    fun saveCurrentProjectIfOpen() {
        if (!_isInEditor.value) return
        saveProjectAsync(_projectState.value)
    }

    fun renameCurrentProject(newName: String) {
        val cleaned = newName.trim()
        if (cleaned.isBlank()) return
        commitMutation(recordUndo = false) { it.copy(projectName = cleaned) }
        showToast("Projeto renomeado para \"$cleaned\".")
    }

    fun renameSavedProject(projectId: String, newName: String) {
        val cleaned = newName.trim()
        if (cleaned.isBlank()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            projectRepository.renameProject(projectId, cleaned)
            _savedProjects.value = projectRepository.listProjects()
            if (_projectState.value.projectId == projectId) {
                _projectState.update { it.copy(projectName = cleaned) }
            }
        }
    }

    fun duplicateSavedProject(projectId: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            projectRepository.duplicateProject(projectId)
            _savedProjects.value = projectRepository.listProjects()
        }
        showToast("Projeto duplicado!")
    }

    fun deleteSavedProject(projectId: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            projectRepository.deleteProject(projectId)
            _savedProjects.value = projectRepository.listProjects()
        }
        showToast("Projeto excluído.")
    }

    private fun scheduleAutoSave() {
        if (!_isInEditor.value) return
        autoSaveJob?.cancel()
        val snapshot = _projectState.value
        autoSaveJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            delay(550L)
            projectRepository.saveProject(snapshot)
            _savedProjects.value = projectRepository.listProjects()
        }
    }

    private fun saveProjectAsync(state: ProjectState) {
        autoSaveJob?.cancel()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            projectRepository.saveProject(state)
            _savedProjects.value = projectRepository.listProjects()
        }
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    private fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    private fun commitMutation(recordUndo: Boolean = true, transform: (ProjectState) -> ProjectState) {
        val current = _projectState.value
        val next = transform(current)
        if (next == current) return
        if (recordUndo) {
            undoStack.addLast(current.copy(isPlaying = false))
            if (undoStack.size > 50) undoStack.removeFirst()
            redoStack.clear()
            updateUndoRedoFlags()
        }
        val stamped = next.copy(updatedAtMs = System.currentTimeMillis())
        _projectState.value = stamped
        playbackController.syncState(stamped, forceSeek = false)
        scheduleAutoSave()
    }

    private fun updateUndoRedoFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val prev = undoStack.removeLast()
        redoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = prev
        updateUndoRedoFlags()
        playbackController.syncState(prev, forceSeek = true)
        scheduleAutoSave()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeLast()
        undoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = next
        updateUndoRedoFlags()
        playbackController.syncState(next, forceSeek = true)
        scheduleAutoSave()
    }

    // -------------------------------------------------------------------------
    // Playback & Scrubbing
    // -------------------------------------------------------------------------

    fun togglePlayPause() {
        val current = _projectState.value
        val total = current.totalDurationMs()
        if (total <= 0L) {
            showToast("Adicione um vídeo ou foto para reproduzir.")
            return
        }
        if (current.isPlaying) {
            pausePlayback()
        } else {
            val startPos = if (current.playheadMs >= total - 50L) 0L else current.playheadMs
            val playingState = current.copy(isPlaying = true, playheadMs = startPos)
            _projectState.value = playingState
            playbackController.syncState(playingState, forceSeek = true)
            startPlaybackLoop()
        }
    }

    fun pausePlayback() {
        playbackJob?.cancel()
        playbackJob = null
        val stopped = _projectState.value.copy(isPlaying = false)
        _projectState.value = stopped
        playbackController.syncState(stopped, forceSeek = false)
    }

    private fun startPlaybackLoop() {
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch {
            var lastWallMs = System.currentTimeMillis()
            while (isActive) {
                delay(24L)
                val now = System.currentTimeMillis()
                val delta = (now - lastWallMs).coerceIn(0L, 120L)
                lastWallMs = now

                val state = _projectState.value
                if (!state.isPlaying) break
                val total = state.totalDurationMs()
                val nextPos = state.playheadMs + delta
                if (nextPos >= total) {
                    val endState = state.copy(playheadMs = total, isPlaying = false)
                    _projectState.value = endState
                    playbackController.syncState(endState, forceSeek = false)
                    break
                } else {
                    val ticked = state.copy(playheadMs = nextPos)
                    _projectState.value = ticked
                    playbackController.syncState(ticked, forceSeek = false)
                }
            }
        }
    }

    fun seekTo(timeMs: Long) {
        val total = _projectState.value.totalDurationMs().coerceAtLeast(10_000L)
        val clamped = timeMs.coerceIn(0L, maxOf(total, _projectState.value.totalDurationMs()))
        val updated = _projectState.value.copy(playheadMs = clamped)
        _projectState.value = updated
        playbackController.syncState(updated, forceSeek = true)
    }

    fun setZoom(zoomPxPerSec: Float) {
        _projectState.update { it.copy(zoomPxPerSec = zoomPxPerSec.coerceIn(28f, 180f)) }
    }

    // -------------------------------------------------------------------------
    // Tool & Selection Navigation
    // -------------------------------------------------------------------------

    fun selectTool(tool: ActiveToolTab) {
        _projectState.update { current ->
            val nextTool = if (current.activeTool == tool) ActiveToolTab.NONE else tool
            current.copy(activeTool = nextTool)
        }
    }

    fun closeActiveTool() {
        playbackController.stopCompareAudio()
        _projectState.update { it.copy(activeTool = ActiveToolTab.NONE, pendingLayerTrackIdForAdd = null) }
    }

    fun selectTarget(target: SelectionTarget) {
        _projectState.update { current ->
            val nextTool = when (target) {
                is SelectionTarget.OverlayItemTarget -> {
                    val item = current.overlayTracks
                        .firstOrNull { it.id == target.trackId }
                        ?.items?.firstOrNull { it.id == target.itemId }
                    when {
                        item?.type == OverlayType.TEXT &&
                            (current.activeTool == ActiveToolTab.NONE || current.activeTool == ActiveToolTab.PARTICLES) ->
                            ActiveToolTab.TEXT
                        item?.type == OverlayType.PARTICLES &&
                            (current.activeTool == ActiveToolTab.NONE || current.activeTool == ActiveToolTab.TEXT) ->
                            ActiveToolTab.PARTICLES
                        else -> current.activeTool
                    }
                }
                else -> current.activeTool
            }
            current.copy(selection = target, activeTool = nextTool)
        }
    }

    fun setAspectRatio(ratio: AspectRatioPreset) {
        commitMutation { it.copy(aspectRatio = ratio) }
    }

    fun setExportResolution(resolution: ExportResolution) {
        commitMutation { it.copy(exportResolution = resolution) }
    }

    // -------------------------------------------------------------------------
    // Media Import (Main Track, Audio Track, Layer Tracks)
    // -------------------------------------------------------------------------

    fun addMainMedia(uri: Uri) {
        viewModelScope.launch {
            val info = MediaMetadataHelper.inspectMedia(appContext, uri)
            val clip = MainClip(
                uriString = uri.toString(),
                displayName = info.displayName,
                kind = if (info.isImage) MediaKind.IMAGE else MediaKind.VIDEO,
                sourceDurationMs = info.durationMs,
                trimStartMs = 0L,
                trimEndMs = info.durationMs,
                thumbnailPaths = info.thumbnailPaths
            )
            commitMutation { state ->
                state.copy(
                    mainClips = state.mainClips + clip,
                    selection = SelectionTarget.MainClipTarget(clip.id)
                )
            }
            showToast("Adicionado na faixa principal: ${info.displayName}")
        }
    }

    fun addAudioMedia(uri: Uri) {
        viewModelScope.launch {
            val info = MediaMetadataHelper.inspectMedia(appContext, uri)
            val clip = AudioClip(
                uriString = uri.toString(),
                displayName = info.displayName,
                startMs = _projectState.value.playheadMs,
                sourceDurationMs = info.durationMs,
                trimStartMs = 0L,
                trimEndMs = info.durationMs,
                waveformPeaks = info.waveformPeaks
            )
            commitMutation { state ->
                state.copy(
                    audioClips = state.audioClips + clip,
                    selection = SelectionTarget.AudioClipTarget(clip.id)
                )
            }
            showToast("Áudio adicionado: ${info.displayName}")
        }
    }

    fun addOverlayMediaToLayer(trackId: String, uri: Uri, preferVideo: Boolean? = null) {
        viewModelScope.launch {
            val info = MediaMetadataHelper.inspectMedia(appContext, uri)
            val isVideo = preferVideo ?: info.isVideo
            val startPos = _projectState.value.playheadMs
            val item = OverlayItem(
                type = if (isVideo) OverlayType.VIDEO else OverlayType.IMAGE,
                uriString = uri.toString(),
                displayName = info.displayName,
                startMs = startPos,
                sourceDurationMs = info.durationMs,
                trimStartMs = 0L,
                trimEndMs = info.durationMs,
                scale = 0.7f
            )
            commitMutation { state ->
                val updatedTracks = state.overlayTracks.map { track ->
                    if (track.id == trackId) track.copy(items = track.items + item) else track
                }
                state.copy(
                    overlayTracks = updatedTracks,
                    selection = SelectionTarget.OverlayItemTarget(trackId, item.id),
                    pendingLayerTrackIdForAdd = null
                )
            }
            showToast("Camada adicionada: ${info.displayName}")
        }
    }

    fun addTextOverlay(trackId: String? = null, initialText: String = "Seu texto aqui") {
        // Close the layer "+" menu outside the undo step: undoing the add must not bring the menu back.
        dismissAddMenuForLayer()
        commitMutation { state ->
            var tracks = state.overlayTracks
            val resolvedTrackId = trackId
                ?: (state.selection as? SelectionTarget.OverlayItemTarget)?.trackId
                ?: ((state.selection as? SelectionTarget.TrackOnlyTarget)?.trackRef as? TrackReference.LayerTrack)?.trackId
                ?: tracks.firstOrNull()?.id
                ?: run {
                    val fresh = OverlayTrack(name = "Camada 1")
                    tracks = listOf(fresh)
                    fresh.id
                }

            val duration = 4000L
            val item = OverlayItem(
                type = OverlayType.TEXT,
                displayName = initialText.take(24),
                startMs = state.playheadMs,
                sourceDurationMs = duration,
                trimStartMs = 0L,
                trimEndMs = duration,
                textStyle = TextStyleConfig(text = initialText)
            )
            val updatedTracks = tracks.map { track ->
                if (track.id == resolvedTrackId) track.copy(items = track.items + item) else track
            }
            state.copy(
                overlayTracks = updatedTracks,
                selection = SelectionTarget.OverlayItemTarget(resolvedTrackId, item.id),
                activeTool = ActiveToolTab.TEXT,
                pendingLayerTrackIdForAdd = null
            )
        }
    }

    // -------------------------------------------------------------------------
    // Particle emitters ("Partículas")
    // -------------------------------------------------------------------------

    /**
     * Adds a [type] particle emitter at the playhead on [trackId] (or the selected/first layer, creating one if the
     * project has none), selects it and opens the Partículas panel. Undoable.
     */
    fun addParticleOverlay(trackId: String? = null, type: ParticleType = ParticleType.ENERGY) {
        // Close the layer "+" menu outside the undo step: undoing the add must not bring the menu back.
        dismissAddMenuForLayer()
        commitMutation { state ->
            var tracks = state.overlayTracks
            val resolvedTrackId = trackId?.takeIf { id -> tracks.any { it.id == id } }
                ?: (state.selection as? SelectionTarget.OverlayItemTarget)?.trackId
                ?: ((state.selection as? SelectionTarget.TrackOnlyTarget)?.trackRef as? TrackReference.LayerTrack)?.trackId
                ?: tracks.firstOrNull()?.id
                ?: run {
                    val fresh = OverlayTrack(name = "Camada 1")
                    tracks = listOf(fresh)
                    fresh.id
                }
            val item = OverlayItem(
                type = OverlayType.PARTICLES,
                displayName = type.label,
                startMs = state.playheadMs,
                sourceDurationMs = PARTICLE_SOURCE_DURATION_MS,
                trimStartMs = 0L,
                trimEndMs = PARTICLE_DEFAULT_DURATION_MS,
                // Confetti bursts up from low in the frame; every other effect starts at the centre.
                offsetY = if (type == ParticleType.CONFETTI) 0.5f else 0f,
                particles = ParticleEmitterConfig(type = type, seed = newParticleSeed())
            )
            state.copy(
                overlayTracks = tracks.map { track ->
                    if (track.id == resolvedTrackId) track.copy(items = track.items + item) else track
                },
                selection = SelectionTarget.OverlayItemTarget(resolvedTrackId, item.id),
                activeTool = ActiveToolTab.PARTICLES,
                pendingLayerTrackIdForAdd = null
            )
        }
        showToast("Partículas adicionadas: ${type.label}")
    }

    /**
     * Edits the selected particle emitter's settings. Pass [recordUndo] = true for the first change of a gesture
     * (one undo step per slider drag) and false for the rest of it.
     */
    fun updateSelectedParticles(recordUndo: Boolean = true, transform: (ParticleEmitterConfig) -> ParticleEmitterConfig) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation(recordUndo = recordUndo) { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { t ->
                    if (t.id != sel.trackId) t else t.copy(items = t.items.map { item ->
                        if (item.id == sel.itemId && item.type == OverlayType.PARTICLES) {
                            val cur = item.particles ?: ParticleEmitterConfig()
                            val next = transform(cur).sanitized()
                            item.copy(
                                particles = next,
                                displayName = if (next.type != cur.type) next.type.label else item.displayName
                            )
                        } else item
                    })
                }
            )
        }
    }

    /** Switches the selected emitter to [type] with that type's look (seed, timing and tracking are kept). */
    fun setSelectedParticleType(type: ParticleType) {
        updateSelectedParticles(recordUndo = true) { it.withType(type) }
    }

    /** How long the selected emitter runs on the timeline, from 0.5 s to 60 s (the start stays put). */
    fun setSelectedParticleDuration(durationMs: Long, recordUndo: Boolean = true) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        val dur = durationMs.coerceIn(PARTICLE_MIN_DURATION_MS, PARTICLE_MAX_DURATION_MS)
        commitMutation(recordUndo = recordUndo) { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { t ->
                    if (t.id != sel.trackId) t else t.copy(items = t.items.map { item ->
                        if (item.id == sel.itemId && item.type == OverlayType.PARTICLES) {
                            val end = item.trimStartMs + dur
                            item.copy(trimEndMs = end, sourceDurationMs = maxOf(item.sourceDurationMs, end))
                        } else item
                    })
                }
            )
        }
    }

    /** Saves the current project as one undo step before a continuous gesture (e.g. dragging an emitter). */
    fun markUndoCheckpoint() {
        undoStack.addLast(_projectState.value.copy(isPlaying = false))
        if (undoStack.size > 50) undoStack.removeFirst()
        redoStack.clear()
        updateUndoRedoFlags()
    }

    private fun newParticleSeed(): Int = kotlin.random.Random.nextInt(1, Int.MAX_VALUE)

    // -------------------------------------------------------------------------
    // Dynamic Layers ("Nova Camada")
    // -------------------------------------------------------------------------

    fun createNewLayerTrack() {
        commitMutation { state ->
            val nextNum = state.overlayTracks.size + 1
            val newTrack = OverlayTrack(name = "Camada $nextNum")
            state.copy(
                overlayTracks = state.overlayTracks + newTrack,
                selection = SelectionTarget.TrackOnlyTarget(TrackReference.LayerTrack(newTrack.id))
            )
        }
        showToast("Nova camada criada! Toque em + na linha para adicionar vídeo, foto ou texto.")
    }

    fun openAddMenuForLayer(trackId: String) {
        _projectState.update { it.copy(pendingLayerTrackIdForAdd = trackId) }
    }

    fun dismissAddMenuForLayer() {
        _projectState.update { it.copy(pendingLayerTrackIdForAdd = null) }
    }

    fun toggleLayerVisibility(trackId: String) {
        commitMutation { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { track ->
                    if (track.id == trackId) track.copy(isVisible = !track.isVisible) else track
                }
            )
        }
    }

    fun moveLayerTrack(trackId: String, moveUp: Boolean) {
        commitMutation { state ->
            val list = state.overlayTracks.toMutableList()
            val idx = list.indexOfFirst { it.id == trackId }
            if (idx < 0) return@commitMutation state
            val targetIdx = if (moveUp) idx - 1 else idx + 1
            if (targetIdx !in list.indices) return@commitMutation state
            val item = list.removeAt(idx)
            list.add(targetIdx, item)
            state.copy(overlayTracks = list)
        }
    }

    fun deleteLayerTrack(trackId: String) {
        commitMutation { state ->
            val remaining = state.overlayTracks.filterNot { it.id == trackId }
            val nextSel = when (val sel = state.selection) {
                is SelectionTarget.OverlayItemTarget -> if (sel.trackId == trackId) SelectionTarget.None else sel
                is SelectionTarget.TrackOnlyTarget ->
                    if ((sel.trackRef as? TrackReference.LayerTrack)?.trackId == trackId) SelectionTarget.None else sel
                else -> sel
            }
            state.copy(overlayTracks = remaining, selection = nextSel)
        }
    }

    // -------------------------------------------------------------------------
    // Trim / Split / Delete / Duplicate ("Recortar")
    // -------------------------------------------------------------------------

    fun splitSelectedAtPlayhead() {
        val current = _projectState.value
        when (val outcome = com.edipro.videoeditor.model.ClipSplitHelper.splitAtPlayhead(current)) {
            is com.edipro.videoeditor.model.SplitOutcome.Success -> {
                if (com.edipro.videoeditor.model.ReversedClipGuard.editTouchesReversedClip(current, outcome.updatedState)) {
                    showToast(com.edipro.videoeditor.model.ReversedClipGuard.UNSUPPORTED_EDIT_MESSAGE)
                    return
                }
                commitMutation { outcome.updatedState }
                playbackController.syncState(_projectState.value, forceSeek = true)
                showToast(outcome.message)
            }
            is com.edipro.videoeditor.model.SplitOutcome.Rejected -> {
                showToast(outcome.message)
            }
        }
    }

    fun trimSelectedBounds(newTrimStartMs: Long, newTrimEndMs: Long) {
        commitMutation { state ->
            when (val sel = state.selection) {
                is SelectionTarget.MainClipTarget -> {
                    state.copy(
                        mainClips = state.mainClips.map { c ->
                            if (c.id == sel.clipId) {
                                val maxDur = (if (c.kind == MediaKind.IMAGE) 60_000L else c.sourceDurationMs).coerceAtLeast(100L)
                                val minSpan = minOf(300L, maxDur)
                                val clampedEnd = newTrimEndMs.coerceIn(minSpan, maxDur)
                                val s = newTrimStartMs.coerceIn(0L, (clampedEnd - minSpan).coerceAtLeast(0L))
                                val e = clampedEnd.coerceIn(s + minSpan, maxDur)
                                c.copy(trimStartMs = s, trimEndMs = e)
                            } else c
                        }
                    )
                }
                is SelectionTarget.AudioClipTarget -> {
                    state.copy(
                        audioClips = state.audioClips.map { c ->
                            if (c.id == sel.clipId) {
                                val maxDur = c.sourceDurationMs.coerceAtLeast(100L)
                                val minSpan = minOf(300L, maxDur)
                                val clampedEnd = newTrimEndMs.coerceIn(minSpan, maxDur)
                                val s = newTrimStartMs.coerceIn(0L, (clampedEnd - minSpan).coerceAtLeast(0L))
                                val e = clampedEnd.coerceIn(s + minSpan, maxDur)
                                c.copy(trimStartMs = s, trimEndMs = e)
                            } else c
                        }
                    )
                }
                is SelectionTarget.OverlayItemTarget -> {
                    state.copy(
                        overlayTracks = state.overlayTracks.map { t ->
                            if (t.id == sel.trackId) {
                                t.copy(
                                    items = t.items.map { item ->
                                        if (item.id == sel.itemId) {
                                            val maxDur = (if (item.type == OverlayType.VIDEO) item.sourceDurationMs else 60_000L).coerceAtLeast(100L)
                                            val minSpan = minOf(300L, maxDur)
                                            val clampedEnd = newTrimEndMs.coerceIn(minSpan, maxDur)
                                            val s = newTrimStartMs.coerceIn(0L, (clampedEnd - minSpan).coerceAtLeast(0L))
                                            val e = clampedEnd.coerceIn(s + minSpan, maxDur)
                                            item.copy(trimStartMs = s, trimEndMs = e)
                                        } else item
                                    }
                                )
                            } else t
                        }
                    )
                }
                else -> state
            }
        }
    }

    fun shiftSelectedStartTime(newStartMs: Long) {
        val clamped = newStartMs.coerceAtLeast(0L)
        commitMutation(recordUndo = false) { state ->
            when (val sel = state.selection) {
                is SelectionTarget.AudioClipTarget -> state.copy(
                    audioClips = state.audioClips.map { c ->
                        if (c.id == sel.clipId) c.copy(startMs = clamped) else c
                    }
                )
                is SelectionTarget.OverlayItemTarget -> state.copy(
                    overlayTracks = state.overlayTracks.map { t ->
                        if (t.id == sel.trackId) {
                            t.copy(items = t.items.map { item ->
                                if (item.id == sel.itemId) item.copy(startMs = clamped) else item
                            })
                        } else t
                    }
                )
                else -> state
            }
        }
    }

    fun duplicateSelected() {
        commitMutation { state ->
            when (val sel = state.selection) {
                is SelectionTarget.MainClipTarget -> {
                    val idx = state.mainClips.indexOfFirst { it.id == sel.clipId }
                    if (idx < 0) return@commitMutation state
                    val copyClip = state.mainClips[idx].copy(id = UUID.randomUUID().toString())
                    val list = state.mainClips.toMutableList().apply { add(idx + 1, copyClip) }
                    state.copy(mainClips = list, selection = SelectionTarget.MainClipTarget(copyClip.id))
                }
                is SelectionTarget.AudioClipTarget -> {
                    val orig = state.audioClips.firstOrNull { it.id == sel.clipId } ?: return@commitMutation state
                    val copyClip = orig.copy(id = UUID.randomUUID().toString(), startMs = orig.endMs)
                    state.copy(
                        audioClips = state.audioClips + copyClip,
                        selection = SelectionTarget.AudioClipTarget(copyClip.id)
                    )
                }
                is SelectionTarget.OverlayItemTarget -> {
                    val track = state.overlayTracks.firstOrNull { it.id == sel.trackId } ?: return@commitMutation state
                    val orig = track.items.firstOrNull { it.id == sel.itemId } ?: return@commitMutation state
                    // A duplicated emitter gets its own seed, so the copy does not repeat the same particles.
                    val copyItem = orig.copy(
                        id = UUID.randomUUID().toString(),
                        startMs = orig.endMs,
                        particles = orig.particles?.copy(seed = newParticleSeed())
                    )
                    state.copy(
                        overlayTracks = state.overlayTracks.map { t ->
                            if (t.id == track.id) t.copy(items = t.items + copyItem) else t
                        },
                        selection = SelectionTarget.OverlayItemTarget(track.id, copyItem.id)
                    )
                }
                else -> state
            }
        }
    }

    fun deleteSelected() {
        var deletedLabel: String? = null
        commitMutation { state ->
            when (val sel = state.selection) {
                is SelectionTarget.MainClipTarget -> {
                    if (state.mainClips.none { it.id == sel.clipId }) return@commitMutation state
                    deletedLabel = "Clipe principal"
                    state.copy(
                        mainClips = state.mainClips.filterNot { it.id == sel.clipId },
                        selection = SelectionTarget.None
                    )
                }
                is SelectionTarget.AudioClipTarget -> {
                    if (state.audioClips.none { it.id == sel.clipId }) return@commitMutation state
                    deletedLabel = "Áudio"
                    state.copy(
                        audioClips = state.audioClips.filterNot { it.id == sel.clipId },
                        selection = SelectionTarget.None
                    )
                }
                is SelectionTarget.OverlayItemTarget -> {
                    val targetItem = state.overlayTracks.asSequence()
                        .flatMap { it.items.asSequence() }
                        .firstOrNull { it.id == sel.itemId }
                        ?: return@commitMutation state
                    deletedLabel = overlayDeletedLabel(targetItem.type)
                    state.copy(
                        overlayTracks = state.overlayTracks.map { t ->
                            t.copy(items = t.items.filterNot { it.id == sel.itemId })
                        },
                        selection = SelectionTarget.None
                    )
                }
                SelectionTarget.None,
                is SelectionTarget.TrackOnlyTarget -> {
                    val fallbackText = if (state.activeTool == ActiveToolTab.TEXT) {
                        state.activeOverlaysAt(state.playheadMs)
                            .lastOrNull { (_, item) -> item.type == OverlayType.TEXT }
                    } else null
                    if (fallbackText != null) {
                        deletedLabel = "Texto"
                        state.copy(
                            overlayTracks = state.overlayTracks.map { t ->
                                t.copy(items = t.items.filterNot { it.id == fallbackText.second.id })
                            },
                            selection = SelectionTarget.None
                        )
                    } else {
                        state
                    }
                }
            }
        }
        deletedLabel?.let { label ->
            showToast(deletedToast(label))
        }
    }

    private fun overlayDeletedLabel(type: OverlayType): String = when (type) {
        OverlayType.TEXT -> "Texto"
        OverlayType.PARTICLES -> "Partículas"
        else -> "Camada"
    }

    /** "<label> excluído/excluída(s)." with the agreement Portuguese needs. */
    private fun deletedToast(label: String): String = when (label) {
        "Partículas" -> "Partículas excluídas."
        "Camada" -> "Camada excluída."
        else -> "$label excluído."
    }

    fun deleteOverlayItem(trackId: String? = null, itemId: String) {
        var deletedLabel: String? = null
        commitMutation { state ->
            val targetItem = state.overlayTracks.asSequence()
                .filter { trackId == null || it.id == trackId }
                .flatMap { it.items.asSequence() }
                .firstOrNull { it.id == itemId }
                ?: state.overlayTracks.asSequence()
                    .flatMap { it.items.asSequence() }
                    .firstOrNull { it.id == itemId }
                ?: return@commitMutation state

            deletedLabel = overlayDeletedLabel(targetItem.type)
            val updatedTracks = state.overlayTracks.map { t ->
                t.copy(items = t.items.filterNot { it.id == itemId })
            }
            val clearedSelection = when (val sel = state.selection) {
                is SelectionTarget.OverlayItemTarget ->
                    if (sel.itemId == itemId) SelectionTarget.None else sel
                else -> sel
            }
            state.copy(
                overlayTracks = updatedTracks,
                selection = clearedSelection
            )
        }
        deletedLabel?.let { label ->
            showToast(deletedToast(label))
        }
    }

    /**
     * Captures a high-precision photo of the exact video frame at the current playhead moment
     * and inserts it immediately onto the SAME track (Main Track or Overlay Layer Track).
     */
    fun freezeFrameAtPlayhead() {
        pausePlayback()
        val state = _projectState.value
        val playhead = state.playheadMs

        // 1. Resolve target video clip (selected overlay video -> selected main video -> active main video -> active overlay video)
        val overlayTarget: Pair<OverlayTrack, OverlayItem>? = when (val sel = state.selection) {
            is SelectionTarget.OverlayItemTarget -> {
                val pair = state.selectedOverlayItem()
                if (pair != null && pair.second.type == OverlayType.VIDEO && !pair.second.uriString.isNullOrBlank()) {
                    pair
                } else null
            }
            else -> null
        }

        val mainTarget: MainClip? = if (overlayTarget == null) {
            when (val sel = state.selection) {
                is SelectionTarget.MainClipTarget -> {
                    state.mainClips.firstOrNull { it.id == sel.clipId && it.kind == MediaKind.VIDEO }
                }
                else -> state.activeMainClipAt(playhead)?.first?.takeIf { it.kind == MediaKind.VIDEO }
            }
        } else null

        val fallbackOverlay: Pair<OverlayTrack, OverlayItem>? = if (overlayTarget == null && mainTarget == null) {
            state.activeOverlaysAt(playhead)
                .lastOrNull { it.second.type == OverlayType.VIDEO && !it.second.uriString.isNullOrBlank() }
        } else null

        val finalOverlay = overlayTarget ?: fallbackOverlay

        if (mainTarget == null && finalOverlay == null) {
            showToast("Pare a agulha sobre um vídeo (faixa principal ou camada) para congelar.")
            return
        }
        // Android still plays reversed clips forwards, so a freeze here would land on the wrong frame.
        if (mainTarget?.reversed == true || (mainTarget == null && finalOverlay?.second?.reversed == true)) {
            showToast(com.edipro.videoeditor.model.ReversedClipGuard.UNSUPPORTED_EDIT_MESSAGE)
            return
        }

        viewModelScope.launch {
            if (mainTarget != null) {
                val clipStart = state.mainClipStartMs(mainTarget.id)
                val effDur = state.effectiveDurationMs(mainTarget, clipStart)
                val localOutMs = (playhead - clipStart).coerceIn(0L, effDur)
                val safeMin = minOf(mainTarget.trimStartMs, mainTarget.trimEndMs).coerceAtLeast(0L)
                val safeMax = maxOf(mainTarget.trimStartMs, mainTarget.trimEndMs).coerceAtLeast(safeMin)
                val srcOffsetMs = state.mapOutputToSourceOffsetMs(
                    clipSpeed = mainTarget.speedAutomation,
                    rawSourceDurationMs = mainTarget.rawTrimDurationMs,
                    clipStartMs = clipStart,
                    localOutputMs = localOutMs
                )
                val exactSourceMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)

                val rifePath = mainTarget.rifeFrames?.let {
                    it.resolveFramePath(
                        com.edipro.videoeditor.model.ReversePlaybackMath.rifeLookupMs(state, it, mainTarget.speedAutomation, mainTarget.rawTrimDurationMs, clipStart, localOutMs, false)
                    )
                }
                val freezeFile = if (!rifePath.isNullOrBlank() && File(rifePath).exists()) {
                    MediaMetadataHelper.copyFrameToFreezeStorage(appContext, rifePath)
                } else {
                    MediaMetadataHelper.extractExactFrameToFile(
                        context = appContext,
                        uri = mainTarget.uriString.toUri(),
                        timeMs = exactSourceMs
                    )
                }

                if (freezeFile == null) {
                    showToast("Não foi possível capturar o quadro exato do vídeo.")
                    return@launch
                }

                val freezeUriStr = Uri.fromFile(freezeFile).toString()
                var rifeDropped = false
                commitMutation { s ->
                    com.edipro.videoeditor.data.FreezeFrameHelper.insertMainTrackFreeze(
                        state = s,
                        clipId = mainTarget.id,
                        playheadMs = playhead,
                        exactSourceMs = exactSourceMs,
                        freezeUriString = freezeUriStr,
                        freezeThumbPath = freezeFile.absolutePath
                    ).also { next ->
                        rifeDropped = s.mainClips.firstOrNull { it.id == mainTarget.id }?.rifeFrames != null &&
                            next.mainClips.firstOrNull { it.id == mainTarget.id }?.rifeFrames == null
                    }
                }
                showToast("Quadro congelado adicionado na faixa principal!" + if (rifeDropped) com.edipro.videoeditor.model.ReversePlaybackMath.RIFE_DROPPED_NOTE else "")
            } else if (finalOverlay != null) {
                val (track, item) = finalOverlay
                val effDur = state.effectiveDurationMs(item)
                val localOutMs = (playhead - item.startMs).coerceIn(0L, effDur)
                val safeMin = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
                val safeMax = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeMin)
                val srcOffsetMs = state.mapOutputToSourceOffsetMs(
                    clipSpeed = item.speedAutomation,
                    rawSourceDurationMs = item.rawTrimDurationMs,
                    clipStartMs = item.startMs,
                    localOutputMs = localOutMs
                )
                val exactSourceMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)

                val rifePath = item.rifeFrames?.let {
                    it.resolveFramePath(
                        com.edipro.videoeditor.model.ReversePlaybackMath.rifeLookupMs(state, it, item.speedAutomation, item.rawTrimDurationMs, item.startMs, localOutMs, false)
                    )
                }
                val freezeFile = if (!rifePath.isNullOrBlank() && File(rifePath).exists()) {
                    MediaMetadataHelper.copyFrameToFreezeStorage(appContext, rifePath)
                } else {
                    MediaMetadataHelper.extractExactFrameToFile(
                        context = appContext,
                        uri = item.uriString!!.toUri(),
                        timeMs = exactSourceMs
                    )
                }

                if (freezeFile == null) {
                    showToast("Não foi possível capturar o quadro exato do vídeo da camada.")
                    return@launch
                }

                val freezeUriStr = Uri.fromFile(freezeFile).toString()
                var rifeDropped = false
                commitMutation { s ->
                    com.edipro.videoeditor.data.FreezeFrameHelper.insertOverlayTrackFreeze(
                        state = s,
                        trackId = track.id,
                        itemId = item.id,
                        playheadMs = playhead,
                        exactSourceMs = exactSourceMs,
                        freezeUriString = freezeUriStr
                    ).also { next ->
                        fun rifeOf(st: com.edipro.videoeditor.model.ProjectState) =
                            st.overlayTracks.firstOrNull { it.id == track.id }?.items?.firstOrNull { it.id == item.id }?.rifeFrames
                        rifeDropped = rifeOf(s) != null && rifeOf(next) == null
                    }
                }
                showToast("Quadro congelado adicionado em ${track.name}!" + if (rifeDropped) com.edipro.videoeditor.model.ReversePlaybackMath.RIFE_DROPPED_NOTE else "")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Overlay Transform & Text Styling (90 Fonts + Colors)
    // -------------------------------------------------------------------------

    fun updateOverlayTransform(
        trackId: String,
        itemId: String,
        deltaX: Float,
        deltaY: Float,
        zoomFactor: Float,
        rotationDelta: Float
    ) {
        commitMutation(recordUndo = false) { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { t ->
                    if (t.id == trackId) {
                        t.copy(
                            items = t.items.map { item ->
                                if (item.id == itemId) {
                                    val curT = item.resolvedTransform()
                                    val effDur = state.effectiveDurationMs(item)
                                    val localMs = (state.playheadMs - item.startMs).coerceIn(0L, effDur)
                                    val pose = curT.evaluateAt(localMs)
                                    val nx = (pose.offsetX + deltaX).coerceIn(-1.2f, 1.2f)
                                    val ny = (pose.offsetY + deltaY).coerceIn(-1.2f, 1.2f)
                                    val ns = (pose.scale * zoomFactor).coerceIn(0.15f, 5.0f)
                                    val nr = pose.rotationDeg + rotationDelta
                                    val nextT = if (curT.hasKeyframes()) {
                                        val nearEasing = curT.nearestKeyframeAt(localMs)?.easing ?: TransformEasing.EASE_IN_OUT
                                        curT.upsertKeyframe(
                                            TransformKeyframe(
                                                timeMs = localMs,
                                                offsetX = nx,
                                                offsetY = ny,
                                                scale = ns,
                                                rotationDeg = nr,
                                                opacity = pose.opacity,
                                                easing = nearEasing
                                            )
                                        )
                                    } else {
                                        curT.copy(
                                            baseOffsetX = nx,
                                            baseOffsetY = ny,
                                            baseScale = ns,
                                            baseRotationDeg = nr
                                        )
                                    }
                                    item.copy(
                                        offsetX = nx,
                                        offsetY = ny,
                                        scale = ns,
                                        rotationDeg = nr,
                                        transform = nextT
                                    )
                                } else item
                            }
                        )
                    } else t
                }
            )
        }
    }

    fun updateSelectedOverlayOpacity(opacity: Float) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation(recordUndo = false) { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { t ->
                    if (t.id == sel.trackId) {
                        t.copy(items = t.items.map { item ->
                            if (item.id == sel.itemId) item.copy(opacity = opacity.coerceIn(0.05f, 1f)) else item
                        })
                    } else t
                }
            )
        }
    }

    fun updateSelectedTextStyle(transform: (TextStyleConfig) -> TextStyleConfig) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation(recordUndo = false) { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { t ->
                    if (t.id == sel.trackId) {
                        t.copy(
                            items = t.items.map { item ->
                                if (item.id == sel.itemId && item.type == OverlayType.TEXT) {
                                    val updatedStyle = transform(item.textStyle ?: TextStyleConfig())
                                    item.copy(
                                        textStyle = updatedStyle,
                                        displayName = updatedStyle.text.ifBlank { "Texto" }.take(24)
                                    )
                                } else item
                            }
                        )
                    } else t
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Phase 1: Media Transitions & Overlay Animations (In / Out / Loop)
    // -------------------------------------------------------------------------

    fun selectTransitionCut(clipIndex: Int) {
        val state = _projectState.value
        if (clipIndex !in 0 until state.mainClips.lastIndex) return
        val fromClip = state.mainClips[clipIndex]
        val startMs = state.mainClipStartMs(fromClip.id)
        val cutMs = startMs + state.effectiveDurationMs(fromClip, startMs)
        pausePlayback()
        _projectState.update {
            it.copy(
                selection = SelectionTarget.MainClipTarget(fromClip.id),
                activeTool = ActiveToolTab.TRANSITION,
                playheadMs = cutMs
            )
        }
    }

    fun setMainClipTransition(
        clipId: String,
        transition: com.edipro.videoeditor.model.ClipTransition?
    ) {
        val sanitized = transition?.takeIf { it.isActive() }?.let {
            it.copy(
                durationMs = it.durationMs.coerceIn(
                    com.edipro.videoeditor.model.ClipTransition.MIN_DURATION_MS,
                    com.edipro.videoeditor.model.ClipTransition.MAX_DURATION_MS
                )
            )
        }
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { clip ->
                    if (clip.id == clipId) clip.copy(transitionOut = sanitized) else clip
                }
            )
        }
    }

    fun applyTransitionToAllCuts(transition: com.edipro.videoeditor.model.ClipTransition) {
        val sanitized = transition.takeIf { it.isActive() }?.let {
            it.copy(
                durationMs = it.durationMs.coerceIn(
                    com.edipro.videoeditor.model.ClipTransition.MIN_DURATION_MS,
                    com.edipro.videoeditor.model.ClipTransition.MAX_DURATION_MS
                )
            )
        }
        commitMutation { state ->
            val lastIdx = state.mainClips.lastIndex
            state.copy(
                mainClips = state.mainClips.mapIndexed { idx, clip ->
                    if (idx < lastIdx) clip.copy(transitionOut = sanitized) else clip.copy(transitionOut = null)
                }
            )
        }
        showToast(if (sanitized != null) "Transição aplicada em todos os cortes!" else "Transições removidas.")
    }

    fun setSelectedOverlayAnimation(animation: com.edipro.videoeditor.model.OverlayAnimationConfig) {
        val sel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { tr ->
                    if (tr.id == sel.trackId) {
                        tr.copy(
                            items = tr.items.map { item ->
                                if (item.id == sel.itemId) item.copy(animation = animation) else item
                            }
                        )
                    } else tr
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Phase 2: Video Effects, Masks, Blend Modes & Instant Chroma Key
    // -------------------------------------------------------------------------

    data class AndroidVisualFxTarget(
        val label: String,
        val isOverlay: Boolean,
        val videoEffect: com.edipro.videoeditor.model.VideoEffectConfig,
        val mask: com.edipro.videoeditor.model.MaskConfig,
        val chromaKey: com.edipro.videoeditor.model.ChromaKeyConfig,
        val blendMode: com.edipro.videoeditor.model.BlendModeType,
        val opacity: Float
    )

    fun resolveVisualFxTarget(state: ProjectState = _projectState.value): AndroidVisualFxTarget? {
        val ovPair = state.selectedOverlayItem()
        if (ovPair != null) {
            val item = ovPair.second
            return AndroidVisualFxTarget(
                label = "Camada: ${item.displayName}",
                isOverlay = true,
                videoEffect = item.videoEffect,
                mask = item.mask,
                chromaKey = item.chromaKey,
                blendMode = item.blendMode,
                opacity = item.opacity
            )
        }
        val mainClip = state.selectedMainClip() ?: state.activeMainClipAt(state.playheadMs)?.first ?: state.mainClips.firstOrNull()
        if (mainClip != null) {
            return AndroidVisualFxTarget(
                label = "Principal: ${mainClip.displayName}",
                isOverlay = false,
                videoEffect = mainClip.videoEffect,
                mask = mainClip.mask,
                chromaKey = mainClip.chromaKey,
                blendMode = com.edipro.videoeditor.model.BlendModeType.NORMAL,
                opacity = 1f
            )
        }
        return null
    }

    fun setSelectedVideoEffect(
        effect: com.edipro.videoeditor.model.VideoEffectConfig,
        recordUndo: Boolean = true
    ) {
        val state = _projectState.value
        val ovSel = state.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(
                    overlayTracks = cur.overlayTracks.map { tr ->
                        if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                            if (item.id == ovSel.itemId) item.copy(videoEffect = effect) else item
                        }) else tr
                    }
                )
            }
            return
        }
        val targetMain = state.selectedMainClip() ?: state.activeMainClipAt(state.playheadMs)?.first ?: state.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(videoEffect = effect) else c
            })
        }
    }

    fun applyVideoEffectToAllMainClips(effect: com.edipro.videoeditor.model.VideoEffectConfig) {
        commitMutation { cur ->
            cur.copy(mainClips = cur.mainClips.map { it.copy(videoEffect = effect) })
        }
        showToast(if (effect.isActive()) "Efeito aplicado em todos os clipes!" else "Efeitos removidos da faixa principal.")
    }

    fun setSelectedMask(
        mask: com.edipro.videoeditor.model.MaskConfig,
        recordUndo: Boolean = true
    ) {
        val state = _projectState.value
        val ovSel = state.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(
                    overlayTracks = cur.overlayTracks.map { tr ->
                        if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                            if (item.id == ovSel.itemId) item.copy(mask = mask) else item
                        }) else tr
                    }
                )
            }
            return
        }
        val targetMain = state.selectedMainClip() ?: state.activeMainClipAt(state.playheadMs)?.first ?: state.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(mask = mask) else c
            })
        }
    }

    fun setSelectedChromaKey(
        chromaKey: com.edipro.videoeditor.model.ChromaKeyConfig,
        recordUndo: Boolean = true
    ) {
        val state = _projectState.value
        val ovSel = state.selection as? SelectionTarget.OverlayItemTarget
        if (ovSel != null) {
            commitMutation(recordUndo = recordUndo) { cur ->
                cur.copy(
                    overlayTracks = cur.overlayTracks.map { tr ->
                        if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                            if (item.id == ovSel.itemId) item.copy(chromaKey = chromaKey) else item
                        }) else tr
                    }
                )
            }
            return
        }
        val targetMain = state.selectedMainClip() ?: state.activeMainClipAt(state.playheadMs)?.first ?: state.mainClips.firstOrNull() ?: return
        commitMutation(recordUndo = recordUndo) { cur ->
            cur.copy(mainClips = cur.mainClips.map { c ->
                if (c.id == targetMain.id) c.copy(chromaKey = chromaKey) else c
            })
        }
    }

    fun setSelectedOverlayBlendMode(blendMode: com.edipro.videoeditor.model.BlendModeType) {
        val ovSel = _projectState.value.selection as? SelectionTarget.OverlayItemTarget ?: return
        commitMutation { cur ->
            cur.copy(
                overlayTracks = cur.overlayTracks.map { tr ->
                    if (tr.id == ovSel.trackId) tr.copy(items = tr.items.map { item ->
                        if (item.id == ovSel.itemId) item.copy(blendMode = blendMode) else item
                    }) else tr
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Phase 3: Motion Keyframes, Flip/Rotate/Crop & Canvas Background
    // -------------------------------------------------------------------------

    fun resolveActiveTransformContext(state: ProjectState = _projectState.value): ActiveTransformContext? {
        val ov = state.selectedOverlayItem()
        if (ov != null) {
            val (track, item) = ov
            val effDur = state.effectiveDurationMs(item)
            val localMs = (state.playheadMs - item.startMs).coerceIn(0L, effDur)
            val resolved = item.resolvedTransform()
            return ActiveTransformContext(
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
        val mainPair = (state.selection as? SelectionTarget.MainClipTarget)?.let { t ->
            state.mainClips.firstOrNull { it.id == t.clipId }?.let { it to state.mainClipStartMs(it.id) }
        } ?: state.activeMainClipAt(state.playheadMs) ?: state.mainClips.firstOrNull()?.let { it to 0L }
        if (mainPair != null) {
            val (clip, clipStart) = mainPair
            val effDur = state.effectiveDurationMs(clip, clipStart)
            val localMs = (state.playheadMs - clipStart).coerceIn(0L, effDur)
            return ActiveTransformContext(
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
        block: (ActiveTransformContext, ClipTransformData) -> ClipTransformData
    ) {
        commitMutation(recordUndo = recordUndo) { st ->
            val ctx = resolveActiveTransformContext(st) ?: return@commitMutation st
            val nextTransform = block(ctx, ctx.transform)
            if (ctx.isOverlay && ctx.trackId != null) {
                val poseAtPlayhead = nextTransform.evaluateAt(ctx.localTimeMs)
                st.copy(
                    overlayTracks = st.overlayTracks.map { tr ->
                        if (tr.id == ctx.trackId) tr.copy(items = tr.items.map { item ->
                            if (item.id == ctx.clipId) item.copy(
                                offsetX = poseAtPlayhead.offsetX,
                                offsetY = poseAtPlayhead.offsetY,
                                scale = poseAtPlayhead.scale,
                                rotationDeg = poseAtPlayhead.rotationDeg,
                                opacity = poseAtPlayhead.opacity,
                                transform = nextTransform
                            ) else item
                        }) else tr
                    }
                )
            } else {
                st.copy(
                    mainClips = st.mainClips.map { c ->
                        if (c.id == ctx.clipId) c.copy(transform = nextTransform) else c
                    }
                )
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
        mutateSelectedTransform(recordUndo = recordUndo) { ctx, cur ->
            val t = ctx.localTimeMs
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
        var msg = ""
        mutateSelectedTransform(recordUndo = true) { ctx, cur ->
            val t = ctx.localTimeMs
            if (cur.hasKeyframeAt(t)) {
                msg = "Chave de movimento removida."
                cur.removeKeyframeAt(t)
            } else {
                val pose = cur.evaluateAt(t)
                msg = "Chave de movimento adicionada em ${t}ms!"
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
        if (msg.isNotEmpty()) showToast(msg)
    }

    fun jumpToPreviousTransformKeyframe() {
        val ctx = resolveActiveTransformContext() ?: return
        val prev = ctx.transform.previousKeyframe(ctx.localTimeMs) ?: return
        seekTo(ctx.clipStartMs + prev.timeMs)
    }

    fun jumpToNextTransformKeyframe() {
        val ctx = resolveActiveTransformContext() ?: return
        val next = ctx.transform.nextKeyframe(ctx.localTimeMs) ?: return
        seekTo(ctx.clipStartMs + next.timeMs)
    }

    fun clearSelectedTransformKeyframes() {
        mutateSelectedTransform(recordUndo = true) { ctx, cur ->
            cur.clearKeyframes(keepAtTimeMs = ctx.localTimeMs)
        }
        showToast("Todas as chaves de movimento foram limpas.")
    }

    fun applyKenBurnsPreset(preset: KenBurnsPreset) {
        mutateSelectedTransform(recordUndo = true) { ctx, cur ->
            cur.applyKenBurnsPreset(preset, ctx.clipDurationMs)
        }
        showToast("Preset '${preset.label}' aplicado com chaves automáticas!")
    }

    fun resetSelectedTransform() {
        mutateSelectedTransform(recordUndo = true) { _, _ -> ClipTransformData() }
        showToast("Transformação e recorte restaurados.")
    }

    fun updateCanvasBackground(
        recordUndo: Boolean = true,
        transform: (CanvasBackgroundConfig) -> CanvasBackgroundConfig
    ) {
        commitMutation(recordUndo = recordUndo) { st ->
            st.copy(canvasBackground = transform(st.canvasBackground))
        }
    }

    // -------------------------------------------------------------------------
    // 3-Level Keyframe Volume Automation (Geral / Faixa / Objeto)
    // -------------------------------------------------------------------------

    fun setVolumeScope(scope: VolumeScope) {
        _projectState.update { it.copy(activeVolumeScope = scope) }
    }

    fun resolveActiveVolumeContext(state: ProjectState = _projectState.value): ActiveVolumeContext {
        val totalDur = state.totalDurationMs().coerceAtLeast(1000L)
        return when (state.activeVolumeScope) {
            VolumeScope.PROJECT -> ActiveVolumeContext(
                scope = VolumeScope.PROJECT,
                title = "Volume Geral (Projeto)",
                subtitle = "Controla o volume mestre de todo o projeto",
                automation = state.masterVolume,
                localTimeMs = state.playheadMs,
                durationMs = totalDur,
                available = true
            )

            VolumeScope.TRACK -> {
                val trackRef = resolveSelectedTrackRef(state)
                when (trackRef) {
                    TrackReference.MainTrack -> ActiveVolumeContext(
                        scope = VolumeScope.TRACK,
                        title = "Faixa Principal",
                        subtitle = "Volume da linha principal de vídeos",
                        automation = state.mainTrackVolume,
                        localTimeMs = state.playheadMs,
                        durationMs = totalDur,
                        available = true
                    )
                    TrackReference.AudioTrack -> ActiveVolumeContext(
                        scope = VolumeScope.TRACK,
                        title = "Faixa de Áudio",
                        subtitle = "Volume de todos os áudios adicionados",
                        automation = state.audioTrackVolume,
                        localTimeMs = state.playheadMs,
                        durationMs = totalDur,
                        available = true
                    )
                    is TrackReference.LayerTrack -> {
                        val layer = state.overlayTracks.firstOrNull { it.id == trackRef.trackId }
                        ActiveVolumeContext(
                            scope = VolumeScope.TRACK,
                            title = layer?.name ?: "Camada",
                            subtitle = "Volume da faixa de camada selecionada",
                            automation = layer?.volumeAutomation ?: VolumeAutomation(),
                            localTimeMs = state.playheadMs,
                            durationMs = totalDur,
                            available = layer != null
                        )
                    }
                }
            }

            VolumeScope.OBJECT -> {
                when (val sel = state.selection) {
                    is SelectionTarget.MainClipTarget -> {
                        val clip = state.mainClips.firstOrNull { it.id == sel.clipId }
                        val clipStart = clip?.let { state.mainClipStartMs(it.id) } ?: 0L
                        ActiveVolumeContext(
                            scope = VolumeScope.OBJECT,
                            title = clip?.displayName ?: "Clipe",
                            subtitle = "Objeto selecionado (Faixa Principal)",
                            automation = clip?.volumeAutomation ?: VolumeAutomation(),
                            localTimeMs = (state.playheadMs - clipStart).coerceIn(0L, clip?.durationMs ?: 0L),
                            durationMs = clip?.durationMs ?: 1000L,
                            available = clip != null && clip.kind == MediaKind.VIDEO
                        )
                    }
                    is SelectionTarget.AudioClipTarget -> {
                        val clip = state.audioClips.firstOrNull { it.id == sel.clipId }
                        ActiveVolumeContext(
                            scope = VolumeScope.OBJECT,
                            title = clip?.displayName ?: "Áudio",
                            subtitle = "Objeto selecionado (Áudio)",
                            automation = clip?.volumeAutomation ?: VolumeAutomation(),
                            localTimeMs = (state.playheadMs - (clip?.startMs ?: 0L)).coerceIn(0L, clip?.durationMs ?: 0L),
                            durationMs = clip?.durationMs ?: 1000L,
                            available = clip != null
                        )
                    }
                    is SelectionTarget.OverlayItemTarget -> {
                        val pair = state.selectedOverlayItem()
                        val item = pair?.second
                        ActiveVolumeContext(
                            scope = VolumeScope.OBJECT,
                            title = item?.displayName ?: "Camada",
                            subtitle = "Objeto selecionado (${pair?.first?.name ?: "Camada"})",
                            automation = item?.volumeAutomation ?: VolumeAutomation(),
                            localTimeMs = (state.playheadMs - (item?.startMs ?: 0L)).coerceIn(0L, item?.durationMs ?: 0L),
                            durationMs = item?.durationMs ?: 1000L,
                            available = item != null && item.type == OverlayType.VIDEO
                        )
                    }
                    else -> {
                        // Fallback to active main video under playhead
                        val active = state.activeMainClipAt(state.playheadMs)
                        if (active != null && active.first.kind == MediaKind.VIDEO) {
                            val (clip, startMs) = active
                            ActiveVolumeContext(
                                scope = VolumeScope.OBJECT,
                                title = clip.displayName,
                                subtitle = "Vídeo ativo na agulha",
                                automation = clip.volumeAutomation,
                                localTimeMs = (state.playheadMs - startMs).coerceIn(0L, clip.durationMs),
                                durationMs = clip.durationMs,
                                available = true
                            )
                        } else {
                            ActiveVolumeContext(
                                scope = VolumeScope.OBJECT,
                                title = "Nenhum objeto com áudio",
                                subtitle = "Selecione um vídeo ou áudio na timeline",
                                automation = VolumeAutomation(),
                                localTimeMs = 0L,
                                durationMs = 1000L,
                                available = false
                            )
                        }
                    }
                }
            }
        }
    }

    private fun resolveSelectedTrackRef(state: ProjectState): TrackReference {
        return when (val sel = state.selection) {
            is SelectionTarget.MainClipTarget -> TrackReference.MainTrack
            is SelectionTarget.AudioClipTarget -> TrackReference.AudioTrack
            is SelectionTarget.OverlayItemTarget -> TrackReference.LayerTrack(sel.trackId)
            is SelectionTarget.TrackOnlyTarget -> sel.trackRef
            SelectionTarget.None -> TrackReference.MainTrack
        }
    }

    private fun mutateActiveVolume(recordUndo: Boolean = true, transform: (VolumeAutomation, Long) -> VolumeAutomation) {
        commitMutation(recordUndo = recordUndo) { state ->
            when (state.activeVolumeScope) {
                VolumeScope.PROJECT -> state.copy(
                    masterVolume = transform(state.masterVolume, state.playheadMs)
                )
                VolumeScope.TRACK -> {
                    when (val ref = resolveSelectedTrackRef(state)) {
                        TrackReference.MainTrack -> state.copy(
                            mainTrackVolume = transform(state.mainTrackVolume, state.playheadMs)
                        )
                        TrackReference.AudioTrack -> state.copy(
                            audioTrackVolume = transform(state.audioTrackVolume, state.playheadMs)
                        )
                        is TrackReference.LayerTrack -> state.copy(
                            overlayTracks = state.overlayTracks.map { t ->
                                if (t.id == ref.trackId) {
                                    t.copy(volumeAutomation = transform(t.volumeAutomation, state.playheadMs))
                                } else t
                            }
                        )
                    }
                }
                VolumeScope.OBJECT -> {
                    when (val sel = state.selection) {
                        is SelectionTarget.MainClipTarget -> {
                            val startMs = state.mainClipStartMs(sel.clipId)
                            state.copy(
                                mainClips = state.mainClips.map { c ->
                                    if (c.id == sel.clipId) {
                                        val localT = (state.playheadMs - startMs).coerceIn(0L, c.durationMs)
                                        c.copy(volumeAutomation = transform(c.volumeAutomation, localT))
                                    } else c
                                }
                            )
                        }
                        is SelectionTarget.AudioClipTarget -> state.copy(
                            audioClips = state.audioClips.map { c ->
                                if (c.id == sel.clipId) {
                                    val localT = (state.playheadMs - c.startMs).coerceIn(0L, c.durationMs)
                                    c.copy(volumeAutomation = transform(c.volumeAutomation, localT))
                                } else c
                            }
                        )
                        is SelectionTarget.OverlayItemTarget -> state.copy(
                            overlayTracks = state.overlayTracks.map { t ->
                                if (t.id == sel.trackId) {
                                    t.copy(items = t.items.map { item ->
                                        if (item.id == sel.itemId) {
                                            val localT = (state.playheadMs - item.startMs).coerceIn(0L, item.durationMs)
                                            item.copy(volumeAutomation = transform(item.volumeAutomation, localT))
                                        } else item
                                    })
                                } else t
                            }
                        )
                        else -> {
                            val active = state.activeMainClipAt(state.playheadMs) ?: return@commitMutation state
                            val (clip, startMs) = active
                            val localT = (state.playheadMs - startMs).coerceIn(0L, clip.durationMs)
                            state.copy(
                                mainClips = state.mainClips.map { c ->
                                    if (c.id == clip.id) {
                                        c.copy(volumeAutomation = transform(c.volumeAutomation, localT))
                                    } else c
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    fun setActiveVolumeGain(gain: Float) {
        mutateActiveVolume(recordUndo = false) { env, localTimeMs ->
            if (env.keyframes.isNotEmpty()) {
                // When keyframes exist, dragging the slider automatically updates/inserts a keyframe at playhead
                env.upsertKeyframe(localTimeMs, gain)
            } else {
                env.copy(baseGain = gain.coerceIn(VolumeAutomation.MIN_GAIN, VolumeAutomation.MAX_GAIN), isMuted = false)
            }
        }
    }

    fun addOrUpdateVolumeKeyframeAtPlayhead() {
        mutateActiveVolume(recordUndo = true) { env, localTimeMs ->
            val currentGain = env.evaluateGain(localTimeMs)
            env.upsertKeyframe(localTimeMs, currentGain)
        }
        showToast("Chave de volume criada neste ponto!")
    }

    fun removeVolumeKeyframeAtPlayhead() {
        mutateActiveVolume(recordUndo = true) { env, localTimeMs ->
            env.removeKeyframeAt(localTimeMs)
        }
        showToast("Chave de volume removida!")
    }

    fun clearVolumeKeyframes() {
        mutateActiveVolume(recordUndo = true) { env, _ ->
            env.clearKeyframes()
        }
    }

    fun toggleMuteActiveVolume() {
        mutateActiveVolume(recordUndo = true) { env, _ ->
            env.copy(isMuted = !env.isMuted)
        }
    }

    fun jumpToPreviousVolumeKeyframe() {
        val state = _projectState.value
        val ctx = resolveActiveVolumeContext(state)
        val prev = ctx.automation.previousKeyframe(ctx.localTimeMs) ?: return
        val offset = state.playheadMs - ctx.localTimeMs
        seekTo(offset + prev.timeMs)
    }

    fun jumpToNextVolumeKeyframe() {
        val state = _projectState.value
        val ctx = resolveActiveVolumeContext(state)
        val next = ctx.automation.nextKeyframe(ctx.localTimeMs) ?: return
        val offset = state.playheadMs - ctx.localTimeMs
        seekTo(offset + next.timeMs)
    }

    // -------------------------------------------------------------------------
    // Universal Keyframe System (next to Undo / Redo — works across all compatible tools)
    // -------------------------------------------------------------------------

    fun resolveUniversalKeyframeState(
        state: ProjectState = _projectState.value,
        stemsUi: StemSeparationUiState = _stemsState.value,
        relightUi: com.edipro.videoeditor.model.RelightUiState = _relightState.value
    ): UniversalKeyframeState {
        return when (state.activeTool) {
            ActiveToolTab.VOLUME, ActiveToolTab.NONE -> {
                val ctx = resolveActiveVolumeContext(state)
                if (!ctx.available) {
                    UniversalKeyframeState()
                } else {
                    val env = ctx.automation
                    UniversalKeyframeState(
                        target = UniversalKeyframeTarget.VOLUME,
                        label = ctx.title,
                        hasKeyframeAtPlayhead = env.hasKeyframeAt(ctx.localTimeMs),
                        hasPrevious = env.previousKeyframe(ctx.localTimeMs) != null,
                        hasNext = env.nextKeyframe(ctx.localTimeMs) != null,
                        keyframeCount = env.keyframes.size
                    )
                }
            }

            ActiveToolTab.SPEED -> {
                val ctx = resolveActiveSpeedContext(state)
                if (!ctx.available) {
                    UniversalKeyframeState()
                } else {
                    val env = ctx.automation
                    UniversalKeyframeState(
                        target = UniversalKeyframeTarget.SPEED,
                        label = ctx.title,
                        hasKeyframeAtPlayhead = env.hasKeyframeAt(ctx.localSourceTimeMs),
                        hasPrevious = env.previousKeyframe(ctx.localSourceTimeMs) != null,
                        hasNext = env.nextKeyframe(ctx.localSourceTimeMs) != null,
                        keyframeCount = env.keyframes.size
                    )
                }
            }

            ActiveToolTab.STEMS -> {
                val ctx = resolveActiveStemsContext(state)
                val stems = ctx.stems ?: return UniversalKeyframeState()
                val kind = stemsUi.selectedStemForKeyframes
                val env = stems.stem(kind).volumeAutomation
                UniversalKeyframeState(
                    target = UniversalKeyframeTarget.STEM,
                    label = kind.label,
                    hasKeyframeAtPlayhead = env.hasKeyframeAt(ctx.localTimeMs),
                    hasPrevious = env.previousKeyframe(ctx.localTimeMs) != null,
                    hasNext = env.nextKeyframe(ctx.localTimeMs) != null,
                    keyframeCount = env.keyframes.size
                )
            }

            ActiveToolTab.RELIGHT -> {
                val ctx = resolveActiveRelightContext(state)
                val relight = ctx.relight ?: return UniversalKeyframeState()
                val light = relight.lights.firstOrNull { it.id == relightUi.selectedLightId }
                    ?: relight.lights.firstOrNull()
                    ?: return UniversalKeyframeState()
                UniversalKeyframeState(
                    target = UniversalKeyframeTarget.RELIGHT,
                    label = light.name,
                    hasKeyframeAtPlayhead = light.hasKeyframeAt(ctx.localOutputTimeMs),
                    hasPrevious = light.previousKeyframe(ctx.localOutputTimeMs) != null,
                    hasNext = light.nextKeyframe(ctx.localOutputTimeMs) != null,
                    keyframeCount = light.keyframes.size
                )
            }

            ActiveToolTab.TRANSFORM -> {
                val ctx = resolveActiveTransformContext(state) ?: return UniversalKeyframeState()
                UniversalKeyframeState(
                    target = UniversalKeyframeTarget.TRANSFORM,
                    label = "Transformar",
                    hasKeyframeAtPlayhead = ctx.transform.hasKeyframeAt(ctx.localTimeMs),
                    hasPrevious = ctx.transform.previousKeyframe(ctx.localTimeMs) != null,
                    hasNext = ctx.transform.nextKeyframe(ctx.localTimeMs) != null,
                    keyframeCount = ctx.transform.keyframes.size
                )
            }

            ActiveToolTab.LAYER -> {
                val ctx = resolveActiveTransformContext(state)
                if (ctx != null && ctx.isOverlay) {
                    UniversalKeyframeState(
                        target = UniversalKeyframeTarget.TRANSFORM,
                        label = "Camada",
                        hasKeyframeAtPlayhead = ctx.transform.hasKeyframeAt(ctx.localTimeMs),
                        hasPrevious = ctx.transform.previousKeyframe(ctx.localTimeMs) != null,
                        hasNext = ctx.transform.nextKeyframe(ctx.localTimeMs) != null,
                        keyframeCount = ctx.transform.keyframes.size
                    )
                } else {
                    UniversalKeyframeState()
                }
            }

            else -> UniversalKeyframeState()
        }
    }

    fun toggleUniversalKeyframeAtPlayhead() {
        val ukf = resolveUniversalKeyframeState()
        when (ukf.target) {
            UniversalKeyframeTarget.VOLUME -> {
                if (ukf.hasKeyframeAtPlayhead) removeVolumeKeyframeAtPlayhead()
                else addOrUpdateVolumeKeyframeAtPlayhead()
            }
            UniversalKeyframeTarget.SPEED -> {
                if (ukf.hasKeyframeAtPlayhead) {
                    removeSpeedKeyframeAtPlayhead()
                    showToast("Chave de velocidade removida!")
                } else {
                    addOrUpdateSpeedKeyframeAtPlayhead()
                }
            }
            UniversalKeyframeTarget.STEM -> {
                val kind = _stemsState.value.selectedStemForKeyframes
                if (ukf.hasKeyframeAtPlayhead) {
                    removeStemKeyframeAtPlayhead(kind)
                    showToast("Chave removida de ${kind.label}!")
                } else {
                    addOrUpdateStemKeyframeAtPlayhead(kind)
                }
            }
            UniversalKeyframeTarget.RELIGHT -> {
                if (ukf.hasKeyframeAtPlayhead) {
                    removeRelightKeyframeAtPlayhead()
                    showToast("Chave removida de ${ukf.label}!")
                } else {
                    addOrUpdateRelightKeyframeAtPlayhead()
                }
            }
            UniversalKeyframeTarget.TRANSFORM -> {
                toggleTransformKeyframeAtPlayhead()
            }
            UniversalKeyframeTarget.NONE -> {
                showToast("Abra Transformar, Volume, Velocidade, 4 Faixas ou Luz 3D IA para usar chaves.")
            }
        }
    }

    fun jumpToPreviousUniversalKeyframe() {
        when (resolveUniversalKeyframeState().target) {
            UniversalKeyframeTarget.VOLUME -> jumpToPreviousVolumeKeyframe()
            UniversalKeyframeTarget.SPEED -> jumpToPreviousSpeedKeyframe()
            UniversalKeyframeTarget.STEM -> jumpToPreviousStemKeyframe(_stemsState.value.selectedStemForKeyframes)
            UniversalKeyframeTarget.RELIGHT -> jumpToPreviousRelightKeyframe()
            UniversalKeyframeTarget.TRANSFORM -> jumpToPreviousTransformKeyframe()
            UniversalKeyframeTarget.NONE -> Unit
        }
    }

    fun jumpToNextUniversalKeyframe() {
        when (resolveUniversalKeyframeState().target) {
            UniversalKeyframeTarget.VOLUME -> jumpToNextVolumeKeyframe()
            UniversalKeyframeTarget.SPEED -> jumpToNextSpeedKeyframe()
            UniversalKeyframeTarget.STEM -> jumpToNextStemKeyframe(_stemsState.value.selectedStemForKeyframes)
            UniversalKeyframeTarget.RELIGHT -> jumpToNextRelightKeyframe()
            UniversalKeyframeTarget.TRANSFORM -> jumpToNextTransformKeyframe()
            UniversalKeyframeTarget.NONE -> Unit
        }
    }

    fun clearUniversalKeyframes() {
        val ukf = resolveUniversalKeyframeState()
        if (ukf.keyframeCount == 0) return
        when (ukf.target) {
            UniversalKeyframeTarget.VOLUME -> {
                clearVolumeKeyframes()
                showToast("Todas as chaves de volume foram limpas.")
            }
            UniversalKeyframeTarget.SPEED -> {
                clearSpeedKeyframes()
                showToast("Todas as chaves de velocidade foram limpas.")
            }
            UniversalKeyframeTarget.STEM -> {
                val kind = _stemsState.value.selectedStemForKeyframes
                clearStemKeyframes(kind)
                showToast("Todas as chaves de ${kind.label} foram limpas.")
            }
            UniversalKeyframeTarget.RELIGHT -> {
                clearRelightKeyframes()
                showToast("Todas as chaves de ${ukf.label} foram limpas.")
            }
            UniversalKeyframeTarget.TRANSFORM -> {
                clearSelectedTransformKeyframes()
            }
            UniversalKeyframeTarget.NONE -> Unit
        }
    }

    // -------------------------------------------------------------------------
    // Hugging Face AI Voice Enhancer (MossFormer2-SE-48K ONNX)
    // -------------------------------------------------------------------------

    fun setAiMixAmount(amount: Float) {
        _aiState.update { it.copy(mixAmount = amount.coerceIn(0f, 1f)) }
    }

    fun setAiSpeechBoost(enabled: Boolean) {
        _aiState.update { it.copy(speechBoost = enabled) }
    }

    fun downloadHuggingFaceModel() {
        if (_aiState.value.modelStatus is AiModelStatus.Downloading) return
        viewModelScope.launch {
            _aiState.update {
                it.copy(
                    modelStatus = AiModelStatus.Downloading(0f, 0f, 94.3f),
                    lastError = null
                )
            }
            val result = modelManager.downloadModel { progress, downloadedMb, totalMb ->
                _aiState.update {
                    it.copy(modelStatus = AiModelStatus.Downloading(progress, downloadedMb, totalMb))
                }
            }
            result.fold(
                onSuccess = {
                    _aiState.update {
                        it.copy(
                            modelStatus = AiModelStatus.Ready,
                            lastSuccessMessage = "Modelo MossFormer2-SE-48K pronto para uso offline!"
                        )
                    }
                },
                onFailure = { err ->
                    _aiState.update {
                        it.copy(
                            modelStatus = AiModelStatus.Error(err.message ?: "Erro ao baixar modelo"),
                            lastError = err.message
                        )
                    }
                }
            )
        }
    }

    fun runAiVoiceEnhancementOnSelected() {
        val state = _projectState.value
        val targetInfo = resolveAiTarget(state)
        if (targetInfo == null) {
            showToast("Selecione um vídeo ou áudio na timeline para aplicar a IA de Voz.")
            return
        }
        if (!modelManager.isModelReady()) {
            downloadHuggingFaceModel()
            return
        }

        pausePlayback()
        val (targetId, sourceUri) = targetInfo
        val mix = _aiState.value.mixAmount
        val boost = _aiState.value.speechBoost

        viewModelScope.launch {
            _aiState.update {
                it.copy(
                    isProcessing = true,
                    processingProgress = 0.02f,
                    processingStage = "Iniciando MossFormer2-SE-48K...",
                    lastError = null,
                    lastSuccessMessage = null
                )
            }
            val result = voiceEnhancer.enhanceClipAudio(
                clipId = targetId,
                sourceUri = sourceUri,
                mixAmount = mix,
                speechBoost = boost,
                onProgress = { p, stage ->
                    _aiState.update {
                        it.copy(processingProgress = p, processingStage = stage)
                    }
                }
            )

            result.fold(
                onSuccess = { wavFile ->
                    applyEnhancedWavToTarget(targetId, wavFile.absolutePath, mix, boost)
                    _aiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = 1f,
                            processingStage = "Concluído!",
                            lastSuccessMessage = "Ruído removido e fala aprimorada em 48 kHz!"
                        )
                    }
                    showToast("IA de Voz aplicada ao clipe!")
                },
                onFailure = { err ->
                    _aiState.update {
                        it.copy(
                            isProcessing = false,
                            lastError = err.message ?: "Erro ao processar áudio com IA."
                        )
                    }
                }
            )
        }
    }

    fun removeAiEnhancementFromSelected() {
        val state = _projectState.value
        val target = resolveAiTarget(state) ?: return
        applyEnhancedWavToTarget(target.first, null, 1f, true)
        playbackController.stopCompareAudio()
        _aiState.update { it.copy(previewingEnhanced = false, lastSuccessMessage = "Áudio original restaurado.") }
    }

    fun previewAiBeforeAfter(useEnhanced: Boolean) {
        val state = _projectState.value
        val target = resolveAiTarget(state) ?: return
        val enhancedPath = resolveEnhancedPathForId(state, target.first)
        if (useEnhanced && !enhancedPath.isNullOrBlank() && File(enhancedPath).exists()) {
            _aiState.update { it.copy(previewingEnhanced = true) }
            playbackController.playCompareAudio(Uri.fromFile(File(enhancedPath)))
        } else {
            _aiState.update { it.copy(previewingEnhanced = false) }
            playbackController.playCompareAudio(target.second)
        }
    }

    fun stopAiPreview() {
        playbackController.stopCompareAudio()
    }

    fun resolveAiTargetLabel(state: ProjectState = _projectState.value): Pair<String, Boolean> {
        val target = resolveAiTarget(state) ?: return "Nenhum clipe com áudio" to false
        val enhanced = !resolveEnhancedPathForId(state, target.first).isNullOrBlank()
        val name = state.mainClips.firstOrNull { it.id == target.first }?.displayName
            ?: state.audioClips.firstOrNull { it.id == target.first }?.displayName
            ?: state.overlayTracks.flatMap { it.items }.firstOrNull { it.id == target.first }?.displayName
            ?: "Clipe"
        return name to enhanced
    }

    private fun resolveAiTarget(state: ProjectState): Pair<String, Uri>? {
        return when (val sel = state.selection) {
            is SelectionTarget.MainClipTarget -> {
                val clip = state.mainClips.firstOrNull { it.id == sel.clipId && it.kind == MediaKind.VIDEO }
                clip?.let { it.id to it.uriString.toUri() }
            }
            is SelectionTarget.AudioClipTarget -> {
                val clip = state.audioClips.firstOrNull { it.id == sel.clipId }
                clip?.let { it.id to it.uriString.toUri() }
            }
            is SelectionTarget.OverlayItemTarget -> {
                val item = state.selectedOverlayItem()?.second
                val uriStr = item?.uriString
                if (item != null && item.type == OverlayType.VIDEO && uriStr != null) {
                    item.id to uriStr.toUri()
                } else null
            }
            else -> {
                val active = state.activeMainClipAt(state.playheadMs)?.first
                if (active != null && active.kind == MediaKind.VIDEO) {
                    active.id to active.uriString.toUri()
                } else {
                    state.mainClips.firstOrNull { it.kind == MediaKind.VIDEO }
                        ?.let { it.id to it.uriString.toUri() }
                }
            }
        }
    }

    private fun resolveEnhancedPathForId(state: ProjectState, id: String): String? {
        state.mainClips.firstOrNull { it.id == id }?.let { return it.enhancedAudioPath }
        state.audioClips.firstOrNull { it.id == id }?.let { return it.enhancedAudioPath }
        state.overlayTracks.flatMap { it.items }.firstOrNull { it.id == id }?.let { return it.enhancedAudioPath }
        return null
    }

    private fun applyEnhancedWavToTarget(id: String, wavPath: String?, mix: Float, boost: Boolean) {
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { c ->
                    if (c.id == id) c.copy(enhancedAudioPath = wavPath, aiMixAmount = mix, aiSpeechBoost = boost) else c
                },
                audioClips = state.audioClips.map { c ->
                    if (c.id == id) c.copy(enhancedAudioPath = wavPath, aiMixAmount = mix, aiSpeechBoost = boost) else c
                },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { item ->
                        if (item.id == id) item.copy(enhancedAudioPath = wavPath, aiMixAmount = mix, aiSpeechBoost = boost) else item
                    })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Voice Effects (Esquilo / Gigante / Robô / Eco)
    // -------------------------------------------------------------------------

    fun setVoiceFxIntensity(intensity: Float) {
        _voiceFxState.update { it.copy(intensity = intensity.coerceIn(0.1f, 1.0f)) }
    }

    fun resolveVoiceFxTargetInfo(state: ProjectState = _projectState.value): Triple<String, VoiceEffectType, String?> {
        val target = resolveAiTarget(state) ?: return Triple("Nenhum clipe com áudio", VoiceEffectType.NONE, null)
        val id = target.first
        state.mainClips.firstOrNull { it.id == id }?.let {
            return Triple(it.displayName, it.voiceEffect, it.voiceEffectAudioPath)
        }
        state.audioClips.firstOrNull { it.id == id }?.let {
            return Triple(it.displayName, it.voiceEffect, it.voiceEffectAudioPath)
        }
        state.overlayTracks.flatMap { it.items }.firstOrNull { it.id == id }?.let {
            return Triple(it.displayName, it.voiceEffect, it.voiceEffectAudioPath)
        }
        return Triple("Clipe", VoiceEffectType.NONE, null)
    }

    fun applyVoiceEffectToSelected(effect: VoiceEffectType) {
        val state = _projectState.value
        val target = resolveAiTarget(state)
        if (target == null) {
            showToast("Selecione um vídeo ou áudio na timeline para aplicar o efeito de voz.")
            return
        }
        val (targetId, rawUri) = target
        val intensity = _voiceFxState.value.intensity

        if (effect == VoiceEffectType.NONE) {
            applyVoiceFxToTarget(targetId, VoiceEffectType.NONE, intensity, null)
            _voiceFxState.update { it.copy(selectedEffect = VoiceEffectType.NONE, lastError = null, statusText = "Voz original restaurada.") }
            showToast("Efeito de voz removido.")
            return
        }

        // If AI-enhanced WAV exists for this clip, apply voice effect cleanly on top of denoised voice
        val enhancedPath = resolveEnhancedPathForId(state, targetId)
        val sourceUri = if (!enhancedPath.isNullOrBlank() && File(enhancedPath).exists()) {
            Uri.fromFile(File(enhancedPath))
        } else {
            rawUri
        }

        pausePlayback()
        viewModelScope.launch {
            _voiceFxState.update {
                it.copy(
                    selectedEffect = effect,
                    isProcessing = true,
                    progress = 0.05f,
                    statusText = "Preparando efeito ${effect.label}...",
                    lastError = null
                )
            }
            val result = voiceEffectsProcessor.applyVoiceEffect(
                clipId = targetId,
                sourceUri = sourceUri,
                effect = effect,
                intensity = intensity,
                onProgress = { p, msg ->
                    _voiceFxState.update { it.copy(progress = p, statusText = msg) }
                }
            )
            result.fold(
                onSuccess = { wavFile ->
                    applyVoiceFxToTarget(targetId, effect, intensity, wavFile?.absolutePath)
                    _voiceFxState.update {
                        it.copy(
                            isProcessing = false,
                            progress = 1f,
                            statusText = "Efeito ${effect.label} ativo!"
                        )
                    }
                    showToast("Efeito ${effect.label} aplicado!")
                },
                onFailure = { err ->
                    _voiceFxState.update {
                        it.copy(
                            isProcessing = false,
                            lastError = err.message ?: "Erro ao aplicar efeito de voz."
                        )
                    }
                }
            )
        }
    }

    fun previewSelectedVoiceEffect() {
        val (_, _, wavPath) = resolveVoiceFxTargetInfo(_projectState.value)
        if (!wavPath.isNullOrBlank() && File(wavPath).exists()) {
            playbackController.playCompareAudio(Uri.fromFile(File(wavPath)))
        } else {
            val target = resolveAiTarget(_projectState.value) ?: return
            playbackController.playCompareAudio(target.second)
        }
    }

    private fun applyVoiceFxToTarget(id: String, effect: VoiceEffectType, intensity: Float, wavPath: String?) {
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { c ->
                    if (c.id == id) c.copy(voiceEffect = effect, voiceEffectIntensity = intensity, voiceEffectAudioPath = wavPath) else c
                },
                audioClips = state.audioClips.map { c ->
                    if (c.id == id) c.copy(voiceEffect = effect, voiceEffectIntensity = intensity, voiceEffectAudioPath = wavPath) else c
                },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { item ->
                        if (item.id == id) item.copy(voiceEffect = effect, voiceEffectIntensity = intensity, voiceEffectAudioPath = wavPath) else item
                    })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // SCNet Celular / SCNet / SCNet-Large (starrytong) 4-Stem Separation + Keyframes
    // -------------------------------------------------------------------------

    fun selectScNetVariant(variant: ScNetModelVariant) {
        _stemsState.update { it.copy(selectedVariant = variant, lastError = null) }
    }

    fun setGentleMobileMode(enabled: Boolean) {
        _stemsState.update { it.copy(gentleMobileMode = enabled) }
    }

    fun selectStemForKeyframes(kind: StemKind) {
        _stemsState.update { it.copy(selectedStemForKeyframes = kind) }
    }

    fun setKeepOriginalAudioWithStems(keepOriginal: Boolean) {
        _stemsState.update { it.copy(keepOriginalOption = keepOriginal) }
        val ctx = resolveActiveStemsContext(_projectState.value)
        val targetId = ctx.targetId
        if (targetId != null && ctx.stems != null) {
            mutateTargetStems(targetId, recordUndo = true) { it.copy(keepOriginalAudio = keepOriginal) }
        }
    }

    fun downloadScNetModel(variant: ScNetModelVariant = _stemsState.value.selectedVariant) {
        val currentStatus = _stemsState.value.statusFor(variant)
        if (currentStatus is AiModelStatus.Downloading) return

        viewModelScope.launch {
            updateScNetModelStatus(variant, AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb))
            val res = scNetModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                updateScNetModelStatus(variant, AiModelStatus.Downloading(progress, dlMb, totalMb))
            }
            res.fold(
                onSuccess = {
                    updateScNetModelStatus(variant, AiModelStatus.Ready)
                    showToast("${variant.shortLabel} pronto para uso offline!")
                },
                onFailure = { err ->
                    updateScNetModelStatus(variant, AiModelStatus.Error(err.message ?: "Erro ao baixar modelo"))
                    _stemsState.update { it.copy(lastError = err.message) }
                }
            )
        }
    }

    private fun updateScNetModelStatus(variant: ScNetModelVariant, status: AiModelStatus) {
        _stemsState.update { s ->
            when (variant) {
                ScNetModelVariant.SCNET_MOBILE_2_75S -> s.copy(scnetMobileStatus = status)
                ScNetModelVariant.SCNET -> s.copy(scnetStatus = status)
                ScNetModelVariant.SCNET_LARGE -> s.copy(scnetLargeStatus = status)
            }
        }
    }

    fun separateSelectedClipWithScNet() {
        if (_stemsState.value.isSeparating) return
        val state = _projectState.value
        val target = resolveAiTarget(state)
        if (target == null) {
            showToast("Selecione um vídeo ou áudio na timeline para separar em 4 faixas.")
            return
        }
        val variant = _stemsState.value.selectedVariant
        if (!scNetModelManager.isModelReady(variant)) {
            downloadScNetModel(variant)
            return
        }

        val (targetId, sourceUri) = target
        val keepOriginal = _stemsState.value.keepOriginalOption
        val gentleMode = _stemsState.value.gentleMobileMode

        // Free ExoPlayer buffers and Coil bitmap cache before heavy ONNX inference
        pausePlayback()
        playbackController.trimMemoryForHeavyAi()
        runCatching { Coil.imageLoader(appContext).memoryCache?.clear() }
        System.gc()

        scNetJob?.cancel()
        scNetJob = viewModelScope.launch {
            _stemsState.update {
                it.copy(
                    isSeparating = true,
                    separationProgress = 0.02f,
                    separationStage = "Liberando memória e iniciando ${variant.shortLabel}...",
                    lastError = null
                )
            }
            try {
                val result = scNetSeparator.separateClipTo4Stems(
                    clipId = targetId,
                    sourceUri = sourceUri,
                    variant = variant,
                    keepOriginalAudio = keepOriginal,
                    gentleMobileMode = gentleMode,
                    onProgress = { p, stage ->
                        _stemsState.update { it.copy(separationProgress = p, separationStage = stage) }
                    }
                )

                result.fold(
                    onSuccess = { stemData ->
                        setTargetStems(targetId, stemData)
                        _stemsState.update {
                            it.copy(
                                isSeparating = false,
                                separationProgress = 1f,
                                separationStage = "4 faixas prontas: Vocal, Bateria, Baixo e Outros!"
                            )
                        }
                        showToast("Áudio separado em 4 faixas com ${variant.shortLabel}!")
                    },
                    onFailure = { err ->
                        _stemsState.update {
                            it.copy(
                                isSeparating = false,
                                lastError = err.message ?: "Erro ao separar faixas com SCNet."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _stemsState.update {
                    it.copy(
                        isSeparating = false,
                        separationProgress = 0f,
                        separationStage = "Separação cancelada."
                    )
                }
            } finally {
                scNetJob = null
                playbackController.syncState(_projectState.value, forceSeek = true)
            }
        }
    }

    fun cancelScNetSeparation() {
        val job = scNetJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Separação cancelada.")
        } else {
            _stemsState.update { it.copy(isSeparating = false) }
        }
    }

    fun removeStemSeparationFromSelected() {
        val targetId = resolveActiveStemsContext(_projectState.value).targetId ?: return
        setTargetStems(targetId, null)
        showToast("Separação de 4 faixas removida. Áudio original ativo.")
    }

    fun resolveActiveStemsContext(state: ProjectState = _projectState.value): ActiveStemsContext {
        val target = resolveAiTarget(state) ?: return ActiveStemsContext(
            targetId = null,
            targetName = "Nenhum arquivo selecionado",
            stems = null,
            clipStartMs = 0L,
            localTimeMs = 0L,
            durationMs = 1000L
        )
        val id = target.first
        state.mainClips.firstOrNull { it.id == id }?.let { c ->
            val start = state.mainClipStartMs(c.id)
            return ActiveStemsContext(
                targetId = c.id,
                targetName = c.displayName,
                stems = c.stems,
                clipStartMs = start,
                localTimeMs = (state.playheadMs - start).coerceIn(0L, c.durationMs),
                durationMs = c.durationMs
            )
        }
        state.audioClips.firstOrNull { it.id == id }?.let { c ->
            return ActiveStemsContext(
                targetId = c.id,
                targetName = c.displayName,
                stems = c.stems,
                clipStartMs = c.startMs,
                localTimeMs = (state.playheadMs - c.startMs).coerceIn(0L, c.durationMs),
                durationMs = c.durationMs
            )
        }
        state.overlayTracks.flatMap { it.items }.firstOrNull { it.id == id }?.let { item ->
            return ActiveStemsContext(
                targetId = item.id,
                targetName = item.displayName,
                stems = item.stems,
                clipStartMs = item.startMs,
                localTimeMs = (state.playheadMs - item.startMs).coerceIn(0L, item.durationMs),
                durationMs = item.durationMs
            )
        }
        return ActiveStemsContext(null, "Nenhum arquivo selecionado", null, 0L, 0L, 1000L)
    }

    fun setStemVolumeGain(kind: StemKind, gain: Float) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val id = ctx.targetId ?: return
        mutateTargetStems(id, recordUndo = false) { data ->
            data.updateStem(kind) { stem ->
                val env = stem.volumeAutomation
                val updatedEnv = if (env.keyframes.isNotEmpty()) {
                    env.upsertKeyframe(ctx.localTimeMs, gain)
                } else {
                    env.copy(baseGain = gain.coerceIn(VolumeAutomation.MIN_GAIN, VolumeAutomation.MAX_GAIN), isMuted = false)
                }
                stem.copy(volumeAutomation = updatedEnv)
            }
        }
    }

    fun toggleStemMute(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val id = ctx.targetId ?: return
        mutateTargetStems(id, recordUndo = true) { data ->
            data.updateStem(kind) { stem ->
                stem.copy(volumeAutomation = stem.volumeAutomation.copy(isMuted = !stem.volumeAutomation.isMuted))
            }
        }
    }

    fun toggleStemSolo(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val id = ctx.targetId ?: return
        mutateTargetStems(id, recordUndo = true) { data ->
            data.updateStem(kind) { stem -> stem.copy(isSolo = !stem.isSolo) }
        }
    }

    fun addOrUpdateStemKeyframeAtPlayhead(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val id = ctx.targetId ?: return
        mutateTargetStems(id, recordUndo = true) { data ->
            data.updateStem(kind) { stem ->
                val curGain = stem.volumeAutomation.evaluateGain(ctx.localTimeMs)
                stem.copy(volumeAutomation = stem.volumeAutomation.upsertKeyframe(ctx.localTimeMs, curGain))
            }
        }
        showToast("Chave de volume criada em ${kind.label}!")
    }

    fun removeStemKeyframeAtPlayhead(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val id = ctx.targetId ?: return
        mutateTargetStems(id, recordUndo = true) { data ->
            data.updateStem(kind) { stem ->
                stem.copy(volumeAutomation = stem.volumeAutomation.removeKeyframeAt(ctx.localTimeMs))
            }
        }
    }

    fun clearStemKeyframes(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val id = ctx.targetId ?: return
        mutateTargetStems(id, recordUndo = true) { data ->
            data.updateStem(kind) { stem ->
                stem.copy(volumeAutomation = stem.volumeAutomation.clearKeyframes())
            }
        }
    }

    fun jumpToPreviousStemKeyframe(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val stems = ctx.stems ?: return
        val prev = stems.stem(kind).volumeAutomation.previousKeyframe(ctx.localTimeMs) ?: return
        seekTo(ctx.clipStartMs + prev.timeMs)
    }

    fun jumpToNextStemKeyframe(kind: StemKind) {
        val ctx = resolveActiveStemsContext(_projectState.value)
        val stems = ctx.stems ?: return
        val next = stems.stem(kind).volumeAutomation.nextKeyframe(ctx.localTimeMs) ?: return
        seekTo(ctx.clipStartMs + next.timeMs)
    }

    private fun setTargetStems(id: String, stems: StemSeparationData?) {
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { if (it.id == id) it.copy(stems = stems) else it },
                audioClips = state.audioClips.map { if (it.id == id) it.copy(stems = stems) else it },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { if (it.id == id) it.copy(stems = stems) else it })
                }
            )
        }
    }

    private fun mutateTargetStems(id: String, recordUndo: Boolean, transform: (StemSeparationData) -> StemSeparationData) {
        commitMutation(recordUndo = recordUndo) { state ->
            state.copy(
                mainClips = state.mainClips.map { c ->
                    val s = c.stems
                    if (c.id == id && s != null) c.copy(stems = transform(s)) else c
                },
                audioClips = state.audioClips.map { c ->
                    val s = c.stems
                    if (c.id == id && s != null) c.copy(stems = transform(s)) else c
                },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { item ->
                        val s = item.stems
                        if (item.id == id && s != null) item.copy(stems = transform(s)) else item
                    })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // AI Background Removal (BRIA RMBG-1.4 & BiRefNet-Lite — Person + Objects)
    // -------------------------------------------------------------------------

    fun selectBgRemovalVariant(variant: com.edipro.videoeditor.model.BgRemovalModelVariant) {
        _bgRemovalState.update { it.copy(selectedVariant = variant, lastError = null) }
    }

    fun setBgRemovalVideoFps(fps: Int) {
        _bgRemovalState.update { it.copy(videoFps = fps.coerceIn(8, 30)) }
    }

    fun setBgRemovalEdgeSoftness(softness: Float) {
        _bgRemovalState.update { it.copy(edgeSoftness = softness.coerceIn(0.05f, 1.0f)) }
    }

    fun resolveActiveBgRemovalContext(state: ProjectState = _projectState.value): ActiveBgRemovalContext {
        return when (val sel = state.selection) {
            is SelectionTarget.OverlayItemTarget -> {
                val item = state.selectedOverlayItem()?.second
                val uriStr = item?.uriString
                if (item != null && item.type != OverlayType.TEXT && uriStr != null) {
                    ActiveBgRemovalContext(
                        targetId = item.id,
                        targetName = item.displayName,
                        isVideo = item.type == OverlayType.VIDEO,
                        isOverlayLayer = true,
                        sourceUri = uriStr.toUri(),
                        trimStartMs = item.trimStartMs,
                        trimEndMs = item.trimEndMs,
                        cutout = item.cutout
                    )
                } else {
                    resolveMainClipBgContext(state)
                }
            }
            is SelectionTarget.MainClipTarget -> {
                val clip = state.mainClips.firstOrNull { it.id == sel.clipId }
                if (clip != null) {
                    ActiveBgRemovalContext(
                        targetId = clip.id,
                        targetName = clip.displayName,
                        isVideo = clip.kind == MediaKind.VIDEO,
                        isOverlayLayer = false,
                        sourceUri = clip.uriString.toUri(),
                        trimStartMs = clip.trimStartMs,
                        trimEndMs = clip.trimEndMs,
                        cutout = clip.cutout
                    )
                } else {
                    resolveMainClipBgContext(state)
                }
            }
            else -> resolveMainClipBgContext(state)
        }
    }

    private fun resolveMainClipBgContext(state: ProjectState): ActiveBgRemovalContext {
        val clip = state.activeMainClipAt(state.playheadMs)?.first ?: state.mainClips.firstOrNull()
        return if (clip != null) {
            ActiveBgRemovalContext(
                targetId = clip.id,
                targetName = clip.displayName,
                isVideo = clip.kind == MediaKind.VIDEO,
                isOverlayLayer = false,
                sourceUri = clip.uriString.toUri(),
                trimStartMs = clip.trimStartMs,
                trimEndMs = clip.trimEndMs,
                cutout = clip.cutout
            )
        } else {
            ActiveBgRemovalContext(null, "Nenhum vídeo ou foto", false, false, null, 0L, 0L, null)
        }
    }

    fun downloadBgRemovalModel(variant: com.edipro.videoeditor.model.BgRemovalModelVariant = _bgRemovalState.value.selectedVariant) {
        val cur = if (variant == com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4) {
            _bgRemovalState.value.rmbgStatus
        } else {
            _bgRemovalState.value.birefnetStatus
        }
        if (cur is AiModelStatus.Downloading) return

        viewModelScope.launch {
            updateBgModelStatus(variant, AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb))
            val res = bgRemovalModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                updateBgModelStatus(variant, AiModelStatus.Downloading(progress, dlMb, totalMb))
            }
            res.fold(
                onSuccess = {
                    updateBgModelStatus(variant, AiModelStatus.Ready)
                    showToast("${variant.shortLabel} pronto para recortar fundo offline!")
                },
                onFailure = { err ->
                    updateBgModelStatus(variant, AiModelStatus.Error(err.message ?: "Erro ao baixar modelo"))
                    _bgRemovalState.update { it.copy(lastError = err.message) }
                }
            )
        }
    }

    private fun updateBgModelStatus(
        variant: com.edipro.videoeditor.model.BgRemovalModelVariant,
        status: AiModelStatus
    ) {
        _bgRemovalState.update { s ->
            when (variant) {
                com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4 -> s.copy(rmbgStatus = status)
                com.edipro.videoeditor.model.BgRemovalModelVariant.BIREFNET_LITE -> s.copy(birefnetStatus = status)
            }
        }
    }

    fun runBgRemovalOnSelected() {
        if (_bgRemovalState.value.isProcessing) return
        val ctx = resolveActiveBgRemovalContext(_projectState.value)
        if (ctx.targetId == null || ctx.sourceUri == null) {
            showToast("Selecione um vídeo ou foto (na faixa principal ou camada) para recortar o fundo.")
            return
        }
        val variant = _bgRemovalState.value.selectedVariant
        if (!bgRemovalModelManager.isModelReady(variant)) {
            downloadBgRemovalModel(variant)
            return
        }

        val fps = _bgRemovalState.value.videoFps
        val softness = _bgRemovalState.value.edgeSoftness
        // Always remove the background cleanly (transparent/chroma cutout — NEVER blur!)
        val existingMode = ctx.cutout?.bgMode?.takeIf { it != com.edipro.videoeditor.model.CutoutBackgroundMode.BLUR }
        val defaultBgMode = if (ctx.isOverlayLayer) {
            com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT
        } else {
            existingMode ?: com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT
        }

        pausePlayback()
        playbackController.trimMemoryForHeavyAi()
        runCatching { Coil.imageLoader(appContext).memoryCache?.clear() }
        System.gc()

        bgRemovalJob?.cancel()
        bgRemovalJob = viewModelScope.launch {
            _bgRemovalState.update {
                it.copy(
                    isProcessing = true,
                    progress = 0.02f,
                    stageText = "Iniciando ${variant.shortLabel}...",
                    lastError = null
                )
            }

            try {
                val result = if (ctx.isVideo) {
                    bgRemovalEngine.removeBackgroundFromVideo(
                        clipId = ctx.targetId,
                        sourceUri = ctx.sourceUri,
                        trimStartMs = ctx.trimStartMs,
                        trimEndMs = ctx.trimEndMs,
                        variant = variant,
                        fps = fps,
                        edgeSoftness = softness,
                        defaultBgMode = defaultBgMode,
                        onProgress = { p, stage ->
                            _bgRemovalState.update { it.copy(progress = p, stageText = stage) }
                        }
                    )
                } else {
                    bgRemovalEngine.removeBackgroundFromPhoto(
                        clipId = ctx.targetId,
                        sourceUri = ctx.sourceUri,
                        variant = variant,
                        edgeSoftness = softness,
                        defaultBgMode = defaultBgMode,
                        onProgress = { p, stage ->
                            _bgRemovalState.update { it.copy(progress = p, stageText = stage) }
                        }
                    )
                }

                result.fold(
                    onSuccess = { cutoutData ->
                        setTargetCutout(ctx.targetId, cutoutData)
                        _bgRemovalState.update {
                            it.copy(
                                isProcessing = false,
                                progress = 1f,
                                stageText = "Fundo removido (pessoa + objeto preservados)!"
                            )
                        }
                        showToast("Fundo removido com ${variant.shortLabel}!")
                    },
                    onFailure = { err ->
                        _bgRemovalState.update {
                            it.copy(
                                isProcessing = false,
                                lastError = err.message ?: "Erro ao recortar fundo."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _bgRemovalState.update {
                    it.copy(
                        isProcessing = false,
                        progress = 0f,
                        stageText = "Recorte cancelado."
                    )
                }
            } finally {
                bgRemovalJob = null
                playbackController.syncState(_projectState.value, forceSeek = true)
            }
        }
    }

    fun cancelBgRemoval() {
        val job = bgRemovalJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Recorte de fundo cancelado.")
        } else {
            _bgRemovalState.update { it.copy(isProcessing = false) }
        }
    }

    fun moveSelectedCutoutMainClipToLayer() {
        val state = _projectState.value
        val ctx = resolveActiveBgRemovalContext(state)
        if (ctx.isOverlayLayer || ctx.targetId == null) return
        val clip = state.mainClips.firstOrNull { it.id == ctx.targetId } ?: return
        val startMs = state.mainClipStartMs(clip.id)
        val transparentCutout = clip.cutout?.copy(bgMode = com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT)

        commitMutation { s ->
            var tracks = s.overlayTracks
            val targetTrack = tracks.firstOrNull() ?: OverlayTrack(name = "Camada 1").also { tracks = listOf(it) }
            val overlayItem = OverlayItem(
                type = if (clip.kind == MediaKind.VIDEO) OverlayType.VIDEO else OverlayType.IMAGE,
                uriString = clip.uriString,
                displayName = clip.displayName,
                startMs = startMs,
                sourceDurationMs = clip.sourceDurationMs,
                trimStartMs = clip.trimStartMs,
                trimEndMs = clip.trimEndMs,
                scale = 1.0f,
                volumeAutomation = clip.volumeAutomation,
                speedAutomation = clip.speedAutomation,
                rifeFrames = clip.rifeFrames,
                enhancedAudioPath = clip.enhancedAudioPath,
                aiMixAmount = clip.aiMixAmount,
                aiSpeechBoost = clip.aiSpeechBoost,
                voiceEffect = clip.voiceEffect,
                voiceEffectIntensity = clip.voiceEffectIntensity,
                voiceEffectAudioPath = clip.voiceEffectAudioPath,
                stems = clip.stems,
                cutout = transparentCutout,
                relight = clip.relight,
                reversed = clip.reversed,
                audioFadeInMs = clip.audioFadeInMs,
                audioFadeOutMs = clip.audioFadeOutMs,
                videoFadeInMs = clip.videoFadeInMs,
                videoFadeOutMs = clip.videoFadeOutMs
            )
            val updatedTracks = tracks.map { t ->
                if (t.id == targetTrack.id) t.copy(items = t.items + overlayItem) else t
            }
            s.copy(
                mainClips = s.mainClips.filterNot { it.id == clip.id },
                overlayTracks = updatedTracks,
                selection = SelectionTarget.OverlayItemTarget(targetTrack.id, overlayItem.id)
            )
        }
        showToast("Movido para a camada! Agora adicione um vídeo ou foto de cenário na Faixa Principal.")
    }

    fun updateSelectedCutoutBgMode(mode: com.edipro.videoeditor.model.CutoutBackgroundMode) {
        val id = resolveActiveBgRemovalContext(_projectState.value).targetId ?: return
        mutateTargetCutout(id) { it.copy(bgMode = mode) }
    }

    fun updateSelectedCutoutBgColor(argb: Long) {
        val id = resolveActiveBgRemovalContext(_projectState.value).targetId ?: return
        mutateTargetCutout(id) {
            it.copy(bgMode = com.edipro.videoeditor.model.CutoutBackgroundMode.SOLID_COLOR, bgColorArgb = argb)
        }
    }

    fun updateSelectedCutoutBgImage(uri: Uri) {
        val id = resolveActiveBgRemovalContext(_projectState.value).targetId ?: return
        mutateTargetCutout(id) {
            it.copy(
                bgMode = com.edipro.videoeditor.model.CutoutBackgroundMode.CUSTOM_IMAGE,
                bgImageUriString = uri.toString()
            )
        }
        showToast("Cenário aplicado atrás da pessoa!")
    }

    fun removeBgCutoutFromSelected() {
        val id = resolveActiveBgRemovalContext(_projectState.value).targetId ?: return
        setTargetCutout(id, null)
        showToast("Recorte de fundo removido. Imagem original restaurada.")
    }

    private fun setTargetCutout(id: String, cutout: com.edipro.videoeditor.model.BackgroundCutoutData?) {
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { if (it.id == id) it.copy(cutout = cutout) else it },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { if (it.id == id) it.copy(cutout = cutout) else it })
                }
            )
        }
    }

    private fun mutateTargetCutout(
        id: String,
        transform: (com.edipro.videoeditor.model.BackgroundCutoutData) -> com.edipro.videoeditor.model.BackgroundCutoutData
    ) {
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { c ->
                    val co = c.cutout
                    if (c.id == id && co != null) c.copy(cutout = transform(co)) else c
                },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { item ->
                        val co = item.cutout
                        if (item.id == id && co != null) item.copy(cutout = transform(co)) else item
                    })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Speed Control (Geral & Clipe + Chaves / Speed Ramp) + RIFE AI Slow-Mo
    // -------------------------------------------------------------------------

    fun setSpeedScope(scope: com.edipro.videoeditor.model.SpeedScope) {
        _projectState.update { it.copy(activeSpeedScope = scope) }
    }

    fun selectRifeVariant(variant: com.edipro.videoeditor.model.RifeModelVariant) {
        _speedState.update { it.copy(selectedRifeVariant = variant, lastError = null) }
    }

    fun setRifeTargetFps(fps: Int) {
        _speedState.update { it.copy(targetFps = fps.coerceIn(24, 120)) }
    }

    fun setFpsBoostTargetFps(fps: Int) {
        _speedState.update { it.copy(fpsBoostTargetFps = fps.coerceIn(30, 120)) }
    }

    fun resolveActiveSpeedContext(state: ProjectState = _projectState.value): ActiveSpeedContext {
        val totalDur = state.totalDurationMs().coerceAtLeast(1000L)
        if (state.activeSpeedScope == com.edipro.videoeditor.model.SpeedScope.PROJECT) {
            val activeMain = state.activeMainClipAt(state.playheadMs)?.first
                ?: state.mainClips.firstOrNull { it.kind == MediaKind.VIDEO }
            val anySlow = state.projectSpeed.hasSlowMotion() || (activeMain?.speedAutomation?.hasSlowMotion() == true)
            return ActiveSpeedContext(
                scope = com.edipro.videoeditor.model.SpeedScope.PROJECT,
                targetId = activeMain?.id,
                title = "Velocidade Geral (Projeto)",
                subtitle = "Aplica a velocidade ao projeto todo (com chaves)",
                automation = state.projectSpeed,
                clipStartMs = 0L,
                localOutputTimeMs = state.playheadMs.coerceIn(0L, totalDur),
                localSourceTimeMs = state.playheadMs.coerceIn(0L, totalDur),
                rawSourceDurationMs = totalDur,
                outputDurationMs = totalDur,
                sourceUri = activeMain?.uriString?.toUri(),
                trimStartMs = activeMain?.trimStartMs ?: 0L,
                trimEndMs = activeMain?.trimEndMs ?: 0L,
                rifeFrames = activeMain?.rifeFrames,
                hasSlowMotion = anySlow,
                available = true
            )
        }

        // Object / Clip scope
        val selOverlay = (state.selection as? SelectionTarget.OverlayItemTarget)
            ?.let { state.selectedOverlayItem()?.second }
            ?.takeIf { it.type == OverlayType.VIDEO && it.uriString != null }
        if (selOverlay != null) {
            val effDur = state.effectiveDurationMs(selOverlay)
            val localOut = (state.playheadMs - selOverlay.startMs).coerceIn(0L, effDur)
            val localSrc = state.mapOutputToSourceOffsetMs(
                clipSpeed = selOverlay.speedAutomation,
                rawSourceDurationMs = selOverlay.rawTrimDurationMs,
                clipStartMs = selOverlay.startMs,
                localOutputMs = localOut
            )
            return ActiveSpeedContext(
                scope = com.edipro.videoeditor.model.SpeedScope.OBJECT,
                targetId = selOverlay.id,
                title = selOverlay.displayName,
                subtitle = "Vídeo de Camada selecionado",
                automation = selOverlay.speedAutomation,
                clipStartMs = selOverlay.startMs,
                localOutputTimeMs = localOut,
                localSourceTimeMs = localSrc,
                rawSourceDurationMs = selOverlay.rawTrimDurationMs,
                outputDurationMs = effDur,
                sourceUri = selOverlay.uriString?.toUri(),
                trimStartMs = selOverlay.trimStartMs,
                trimEndMs = selOverlay.trimEndMs,
                rifeFrames = selOverlay.rifeFrames,
                hasSlowMotion = selOverlay.speedAutomation.hasSlowMotion() || state.projectSpeed.hasSlowMotion(),
                available = true
            )
        }

        val mainClip = (state.selection as? SelectionTarget.MainClipTarget)
            ?.let { sel -> state.mainClips.firstOrNull { it.id == sel.clipId && it.kind == MediaKind.VIDEO } }
            ?: state.activeMainClipAt(state.playheadMs)?.first?.takeIf { it.kind == MediaKind.VIDEO }
            ?: state.mainClips.firstOrNull { it.kind == MediaKind.VIDEO }

        if (mainClip != null) {
            val clipStart = state.mainClipStartMs(mainClip.id)
            val effDur = state.effectiveDurationMs(mainClip, clipStart)
            val localOut = (state.playheadMs - clipStart).coerceIn(0L, effDur)
            val localSrc = state.mapOutputToSourceOffsetMs(
                clipSpeed = mainClip.speedAutomation,
                rawSourceDurationMs = mainClip.rawTrimDurationMs,
                clipStartMs = clipStart,
                localOutputMs = localOut
            )
            return ActiveSpeedContext(
                scope = com.edipro.videoeditor.model.SpeedScope.OBJECT,
                targetId = mainClip.id,
                title = mainClip.displayName,
                subtitle = "Clipe da Faixa Principal",
                automation = mainClip.speedAutomation,
                clipStartMs = clipStart,
                localOutputTimeMs = localOut,
                localSourceTimeMs = localSrc,
                rawSourceDurationMs = mainClip.rawTrimDurationMs,
                outputDurationMs = effDur,
                sourceUri = mainClip.uriString.toUri(),
                trimStartMs = mainClip.trimStartMs,
                trimEndMs = mainClip.trimEndMs,
                rifeFrames = mainClip.rifeFrames,
                hasSlowMotion = mainClip.speedAutomation.hasSlowMotion() || state.projectSpeed.hasSlowMotion(),
                available = true
            )
        }

        return ActiveSpeedContext(
            scope = com.edipro.videoeditor.model.SpeedScope.OBJECT,
            targetId = null,
            title = "Nenhum vídeo selecionado",
            subtitle = "Adicione ou selecione um vídeo na timeline",
            automation = com.edipro.videoeditor.model.SpeedAutomation(),
            clipStartMs = 0L,
            localOutputTimeMs = 0L,
            localSourceTimeMs = 0L,
            rawSourceDurationMs = 1000L,
            outputDurationMs = 1000L,
            sourceUri = null,
            trimStartMs = 0L,
            trimEndMs = 0L,
            rifeFrames = null,
            hasSlowMotion = false,
            available = false
        )
    }

    private fun mutateActiveSpeed(
        recordUndo: Boolean = true,
        transform: (com.edipro.videoeditor.model.SpeedAutomation, Long) -> com.edipro.videoeditor.model.SpeedAutomation
    ) {
        val ctx = resolveActiveSpeedContext(_projectState.value)
        commitMutation(recordUndo = recordUndo) { state ->
            if (state.activeSpeedScope == com.edipro.videoeditor.model.SpeedScope.PROJECT) {
                state.copy(projectSpeed = transform(state.projectSpeed, state.playheadMs))
            } else {
                val id = ctx.targetId ?: return@commitMutation state
                state.copy(
                    mainClips = state.mainClips.map { c ->
                        if (c.id == id) {
                            val updated = transform(c.speedAutomation, ctx.localSourceTimeMs)
                            // Invalidate stale RIFE cache when speed curve changes
                            c.copy(speedAutomation = updated, rifeFrames = null)
                        } else c
                    },
                    overlayTracks = state.overlayTracks.map { t ->
                        t.copy(items = t.items.map { item ->
                            if (item.id == id) {
                                val updated = transform(item.speedAutomation, ctx.localSourceTimeMs)
                                item.copy(speedAutomation = updated, rifeFrames = null)
                            } else item
                        })
                    }
                )
            }
        }
    }

    fun setActiveSpeedValue(speed: Float) {
        mutateActiveSpeed(recordUndo = false) { env, localSrcMs ->
            if (env.keyframes.isNotEmpty()) {
                env.upsertKeyframe(localSrcMs, speed)
            } else {
                env.copy(baseSpeed = speed.coerceIn(
                    com.edipro.videoeditor.model.SpeedAutomation.MIN_SPEED,
                    com.edipro.videoeditor.model.SpeedAutomation.MAX_SPEED
                ))
            }
        }
    }

    fun addOrUpdateSpeedKeyframeAtPlayhead() {
        mutateActiveSpeed(recordUndo = true) { env, localSrcMs ->
            val current = env.evaluateSpeedAtSource(localSrcMs)
            env.upsertKeyframe(localSrcMs, current)
        }
        showToast("Chave de velocidade criada neste ponto!")
    }

    fun removeSpeedKeyframeAtPlayhead() {
        mutateActiveSpeed(recordUndo = true) { env, localSrcMs ->
            env.removeKeyframeAt(localSrcMs)
        }
    }

    fun clearSpeedKeyframes() {
        mutateActiveSpeed(recordUndo = true) { env, _ ->
            env.clearKeyframes()
        }
    }

    fun resetActiveSpeed() {
        mutateActiveSpeed(recordUndo = true) { _, _ ->
            com.edipro.videoeditor.model.SpeedAutomation(baseSpeed = 1.0f, keyframes = emptyList())
        }
    }

    fun jumpToPreviousSpeedKeyframe() {
        val ctx = resolveActiveSpeedContext(_projectState.value)
        val prev = ctx.automation.previousKeyframe(ctx.localSourceTimeMs) ?: return
        val outMs = ctx.automation.mapSourceToOutputMs(prev.sourceTimeMs, ctx.rawSourceDurationMs)
        seekTo(ctx.clipStartMs + outMs)
    }

    fun jumpToNextSpeedKeyframe() {
        val ctx = resolveActiveSpeedContext(_projectState.value)
        val next = ctx.automation.nextKeyframe(ctx.localSourceTimeMs) ?: return
        val outMs = ctx.automation.mapSourceToOutputMs(next.sourceTimeMs, ctx.rawSourceDurationMs)
        seekTo(ctx.clipStartMs + outMs)
    }

    fun downloadRifeModel(variant: com.edipro.videoeditor.model.RifeModelVariant = _speedState.value.selectedRifeVariant) {
        val cur = if (variant == com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE) {
            _speedState.value.rifeLiteStatus
        } else {
            _speedState.value.rifeFullStatus
        }
        if (cur is AiModelStatus.Downloading) return

        viewModelScope.launch {
            updateRifeModelStatus(variant, AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb))
            val res = rifeModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                updateRifeModelStatus(variant, AiModelStatus.Downloading(progress, dlMb, totalMb))
            }
            res.fold(
                onSuccess = {
                    updateRifeModelStatus(variant, AiModelStatus.Ready)
                    showToast("${variant.shortLabel} pronto para câmera lenta suave offline!")
                },
                onFailure = { err ->
                    updateRifeModelStatus(variant, AiModelStatus.Error(err.message ?: "Erro ao baixar RIFE"))
                    _speedState.update { it.copy(lastError = err.message) }
                }
            )
        }
    }

    private fun updateRifeModelStatus(
        variant: com.edipro.videoeditor.model.RifeModelVariant,
        status: AiModelStatus
    ) {
        _speedState.update { s ->
            when (variant) {
                com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE -> s.copy(rifeLiteStatus = status)
                com.edipro.videoeditor.model.RifeModelVariant.RIFE_V426_FULL -> s.copy(rifeFullStatus = status)
            }
        }
    }

    fun runRifeFrameInterpolationOnSelected() {
        runRifeInternal(
            targetFps = _speedState.value.targetFps,
            isFpsBoostMode = false
        )
    }

    fun runFpsBoostOnSelected() {
        runRifeInternal(
            targetFps = _speedState.value.fpsBoostTargetFps,
            isFpsBoostMode = true
        )
    }

    private fun runRifeInternal(targetFps: Int, isFpsBoostMode: Boolean) {
        if (_speedState.value.isInterpolating) return
        val state = _projectState.value
        val ctx = resolveActiveSpeedContext(state)
        val targetId = ctx.targetId
        val sourceUri = ctx.sourceUri
        if (targetId == null || sourceUri == null) {
            showToast("Selecione um vídeo na timeline para gerar quadros com IA.")
            return
        }
        val variant = _speedState.value.selectedRifeVariant
        if (!rifeModelManager.isModelReady(variant)) {
            downloadRifeModel(variant)
            return
        }

        val clipSpeed = state.mainClips.firstOrNull { it.id == targetId }?.speedAutomation
            ?: state.overlayTracks.flatMap { it.items }.firstOrNull { it.id == targetId }?.speedAutomation
            ?: com.edipro.videoeditor.model.SpeedAutomation()
        val projectMult = state.projectSpeed.evaluateSpeedAtSource(ctx.clipStartMs)

        pausePlayback()
        playbackController.trimMemoryForHeavyAi()
        runCatching { Coil.imageLoader(appContext).memoryCache?.clear() }
        System.gc()

        rifeJob?.cancel()
        rifeJob = viewModelScope.launch {
            _speedState.update {
                it.copy(
                    isInterpolating = true,
                    progress = 0.02f,
                    stageText = if (isFpsBoostMode) "Iniciando subida para ${targetFps}fps..." else "Iniciando ${variant.shortLabel}...",
                    lastError = null
                )
            }

            try {
                val result = rifeInterpolator.interpolateSlowMotionClip(
                    clipId = targetId,
                    sourceUri = sourceUri,
                    trimStartMs = ctx.trimStartMs,
                    trimEndMs = ctx.trimEndMs,
                    speedAutomation = clipSpeed,
                    projectSpeedMultiplier = projectMult,
                    variant = variant,
                    outputFps = targetFps,
                    isFpsBoostMode = isFpsBoostMode,
                    onProgress = { p, stage ->
                        _speedState.update { it.copy(progress = p, stageText = stage) }
                    }
                )

                result.fold(
                    onSuccess = { rifeData ->
                        setTargetRifeFrames(targetId, rifeData)
                        _speedState.update {
                            it.copy(
                                isInterpolating = false,
                                progress = 1f,
                                stageText = "Pronto com ${variant.shortLabel} (${rifeData.outputFps} fps)!"
                            )
                        }
                        val toast = if (isFpsBoostMode) {
                            "Vídeo elevado para ${rifeData.outputFps} fps com IA RIFE!"
                        } else {
                            "Câmera lenta suave gerada com IA RIFE!"
                        }
                        showToast(toast)
                    },
                    onFailure = { err ->
                        _speedState.update {
                            it.copy(
                                isInterpolating = false,
                                lastError = err.message ?: "Erro ao gerar quadros com RIFE."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _speedState.update {
                    it.copy(
                        isInterpolating = false,
                        progress = 0f,
                        stageText = "Geração de quadros cancelada."
                    )
                }
            } finally {
                rifeJob = null
                playbackController.syncState(_projectState.value, forceSeek = true)
            }
        }
    }

    fun cancelRifeInterpolation() {
        val job = rifeJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Geração de FPS cancelada.")
        } else {
            _speedState.update { it.copy(isInterpolating = false) }
        }
    }

    fun removeRifeFromSelected() {
        val targetId = resolveActiveSpeedContext(_projectState.value).targetId ?: return
        setTargetRifeFrames(targetId, null)
        showToast("Quadros interpolados removidos.")
    }

    private fun setTargetRifeFrames(id: String, data: com.edipro.videoeditor.model.RifeInterpolationData?) {
        commitMutation { state ->
            state.copy(
                mainClips = state.mainClips.map { if (it.id == id) it.copy(rifeFrames = data) else it },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { if (it.id == id) it.copy(rifeFrames = data) else it })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // AI Relight 3D (Iluminação Artificial 3D — Depth Anything V2 Small ONNX)
    // -------------------------------------------------------------------------

    fun selectRelightVariant(variant: com.edipro.videoeditor.model.RelightDepthModelVariant) {
        _relightState.update { it.copy(selectedVariant = variant, lastError = null) }
    }

    fun setRelightVideoFps(fps: Int) {
        _relightState.update { it.copy(videoFps = fps.coerceIn(12, 30)) }
    }

    fun selectRelightLight(lightId: String) {
        _relightState.update { it.copy(selectedLightId = lightId) }
    }

    fun toggleRelightHandlesVisibility() {
        _relightState.update { it.copy(showLightHandlesOnPreview = !it.showLightHandlesOnPreview) }
    }

    fun resolveActiveRelightContext(state: ProjectState = _projectState.value): ActiveRelightContext {
        val selOverlay = (state.selection as? SelectionTarget.OverlayItemTarget)
            ?.let { state.selectedOverlayItem()?.second }
            ?.takeIf { (it.type == OverlayType.VIDEO || it.type == OverlayType.IMAGE) && !it.uriString.isNullOrBlank() }
        if (selOverlay != null) {
            val effDur = state.effectiveDurationMs(selOverlay)
            val localOut = (state.playheadMs - selOverlay.startMs).coerceIn(0L, effDur)
            return ActiveRelightContext(
                targetId = selOverlay.id,
                targetName = selOverlay.displayName,
                isVideo = selOverlay.type == OverlayType.VIDEO,
                isOverlayLayer = true,
                sourceUri = selOverlay.uriString?.toUri(),
                clipStartMs = selOverlay.startMs,
                localOutputTimeMs = localOut,
                trimStartMs = selOverlay.trimStartMs,
                trimEndMs = selOverlay.trimEndMs,
                relight = selOverlay.relight
            )
        }

        val mainClip = (state.selection as? SelectionTarget.MainClipTarget)
            ?.let { sel -> state.mainClips.firstOrNull { it.id == sel.clipId } }
            ?: state.activeMainClipAt(state.playheadMs)?.first
            ?: state.mainClips.firstOrNull()
        if (mainClip != null) {
            val clipStart = state.mainClipStartMs(mainClip.id)
            val effDur = state.effectiveDurationMs(mainClip, clipStart)
            val localOut = (state.playheadMs - clipStart).coerceIn(0L, effDur)
            return ActiveRelightContext(
                targetId = mainClip.id,
                targetName = mainClip.displayName,
                isVideo = mainClip.kind == MediaKind.VIDEO,
                isOverlayLayer = false,
                sourceUri = mainClip.uriString.toUri(),
                clipStartMs = clipStart,
                localOutputTimeMs = localOut,
                trimStartMs = mainClip.trimStartMs,
                trimEndMs = mainClip.trimEndMs,
                relight = mainClip.relight
            )
        }

        return ActiveRelightContext(
            targetId = null,
            targetName = "Nenhum vídeo ou foto",
            isVideo = false,
            isOverlayLayer = false,
            sourceUri = null,
            clipStartMs = 0L,
            localOutputTimeMs = 0L,
            trimStartMs = 0L,
            trimEndMs = 0L,
            relight = null
        )
    }

    fun applyRelightPreset(preset: com.edipro.videoeditor.model.RelightPreset) {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val id = ctx.targetId ?: run {
            showToast("Adicione ou selecione um vídeo ou foto para iluminar.")
            return
        }
        val newLights = preset.createLights()
        val existing = ctx.relight
        val updated = (existing ?: com.edipro.videoeditor.model.RelightData()).copy(
            enabled = true,
            ambientLevel = preset.ambientLevel,
            depthSplit = preset.depthSplit,
            reliefStrength = preset.reliefStrength,
            portraitBlur = preset.portraitBlur,
            lights = newLights
        )
        setTargetRelight(id, updated, recordUndo = true)
        _relightState.update { it.copy(selectedLightId = newLights.firstOrNull()?.id) }
        showToast("Preset '${preset.label}' aplicado!")
    }

    fun addVirtualLight() {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val id = ctx.targetId ?: return
        val current = ctx.relight ?: com.edipro.videoeditor.model.RelightData()
        if (current.lights.size >= com.edipro.videoeditor.model.RelightData.MAX_LIGHTS) {
            showToast("Máximo de ${com.edipro.videoeditor.model.RelightData.MAX_LIGHTS} luzes 3D por clipe.")
            return
        }
        val palette = listOf(0xFFFFDFB8L, 0xFF00F0FFL, 0xFFFF2EA8L, 0xFFFFA53BL)
        val positions = listOf(0.30f to 0.28f, 0.72f to 0.34f, 0.24f to 0.68f, 0.76f to 0.66f)
        val idx = current.lights.size
        val (nx, ny) = positions[idx % positions.size]
        val newLight = com.edipro.videoeditor.model.VirtualLight3D(
            name = "Luz ${idx + 1}",
            type = if (idx == 0) com.edipro.videoeditor.model.RelightLightType.POINT_3D else com.edipro.videoeditor.model.RelightLightType.RIM,
            targetZone = com.edipro.videoeditor.model.RelightTargetZone.FULL_SCENE,
            colorArgb = palette[idx % palette.size],
            x = nx,
            y = ny,
            z = 0.78f,
            intensity = 1.25f,
            radius = 0.75f
        )
        setTargetRelight(id, current.copy(enabled = true, lights = current.lights + newLight), recordUndo = true)
        _relightState.update { it.copy(selectedLightId = newLight.id) }
    }

    fun deleteVirtualLight(lightId: String) {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val id = ctx.targetId ?: return
        val current = ctx.relight ?: return
        val remaining = current.lights.filterNot { it.id == lightId }
        if (remaining.isEmpty()) {
            setTargetRelight(id, current.copy(enabled = false, lights = listOf(com.edipro.videoeditor.model.VirtualLight3D())), recordUndo = true)
            showToast("Última luz desativada.")
            return
        }
        setTargetRelight(id, current.copy(lights = remaining), recordUndo = true)
        _relightState.update { it.copy(selectedLightId = remaining.first().id) }
    }

    fun toggleVirtualLightEnabled(lightId: String) {
        mutateRelightLight(lightId, recordUndo = true) { light, _ ->
            light.copy(enabled = !light.enabled)
        }
    }

    fun updateSelectedRelightLight(
        lightId: String,
        type: com.edipro.videoeditor.model.RelightLightType? = null,
        targetZone: com.edipro.videoeditor.model.RelightTargetZone? = null,
        colorArgb: Long? = null,
        x: Float? = null,
        y: Float? = null,
        z: Float? = null,
        intensity: Float? = null,
        radius: Float? = null,
        softness: Float? = null,
        recordUndo: Boolean = false
    ) {
        mutateRelightLight(lightId, recordUndo = recordUndo) { light, localMs ->
            val pose = light.evaluateAt(localMs)
            val nx = (x ?: pose.x).coerceIn(0f, 1f)
            val ny = (y ?: pose.y).coerceIn(0f, 1f)
            val nz = (z ?: pose.z).coerceIn(0.05f, 1.45f)
            val nInt = (intensity ?: pose.intensity).coerceIn(0f, 2.5f)
            val nRad = (radius ?: pose.radius).coerceIn(0.12f, 1.6f)
            val updatedBase = light.copy(
                type = type ?: light.type,
                targetZone = targetZone ?: light.targetZone,
                colorArgb = colorArgb ?: light.colorArgb,
                x = nx,
                y = ny,
                z = nz,
                intensity = nInt,
                radius = nRad,
                softness = (softness ?: light.softness).coerceIn(0.05f, 1.0f)
            )
            val animatedChange = x != null || y != null || z != null || intensity != null || radius != null
            if (light.keyframes.isNotEmpty() && animatedChange) {
                updatedBase.upsertKeyframe(localMs, nx, ny, nz, nInt, nRad)
            } else {
                updatedBase
            }
        }
    }

    fun moveRelightHandle(lightId: String, newX: Float, newY: Float) {
        _relightState.update { it.copy(selectedLightId = lightId) }
        updateSelectedRelightLight(
            lightId = lightId,
            x = newX.coerceIn(0.02f, 0.98f),
            y = newY.coerceIn(0.02f, 0.98f),
            recordUndo = false
        )
    }

    fun updateRelightSceneSettings(
        ambientLevel: Float? = null,
        depthSplit: Float? = null,
        reliefStrength: Float? = null,
        portraitBlur: Float? = null,
        enabled: Boolean? = null
    ) {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val id = ctx.targetId ?: return
        val current = ctx.relight ?: com.edipro.videoeditor.model.RelightData()
        val updated = current.copy(
            enabled = enabled ?: current.enabled,
            ambientLevel = (ambientLevel ?: current.ambientLevel).coerceIn(0.15f, 1.45f),
            depthSplit = (depthSplit ?: current.depthSplit).coerceIn(0.10f, 0.90f),
            reliefStrength = (reliefStrength ?: current.reliefStrength).coerceIn(0.15f, 2.5f),
            portraitBlur = (portraitBlur ?: current.portraitBlur).coerceIn(0f, 1f)
        )
        setTargetRelight(id, updated, recordUndo = false)
    }

    private fun resolveSelectedLightIdFor(ctx: ActiveRelightContext): String? {
        val relight = ctx.relight ?: return null
        val cur = _relightState.value.selectedLightId
        return relight.lights.firstOrNull { it.id == cur }?.id ?: relight.lights.firstOrNull()?.id
    }

    fun addOrUpdateRelightKeyframeAtPlayhead() {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val lid = resolveSelectedLightIdFor(ctx) ?: return
        mutateRelightLight(lid, recordUndo = true) { light, localMs ->
            val pose = light.evaluateAt(localMs)
            light.upsertKeyframe(localMs, pose.x, pose.y, pose.z, pose.intensity, pose.radius)
        }
        showToast("Chave de luz 3D criada neste ponto!")
    }

    fun removeRelightKeyframeAtPlayhead() {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val lid = resolveSelectedLightIdFor(ctx) ?: return
        mutateRelightLight(lid, recordUndo = true) { light, localMs ->
            light.removeKeyframeAt(localMs)
        }
    }

    fun clearRelightKeyframes() {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val lid = resolveSelectedLightIdFor(ctx) ?: return
        mutateRelightLight(lid, recordUndo = true) { light, _ ->
            light.clearKeyframes()
        }
    }

    fun jumpToPreviousRelightKeyframe() {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val lid = resolveSelectedLightIdFor(ctx) ?: return
        val light = ctx.relight?.lights?.firstOrNull { it.id == lid } ?: return
        val prev = light.previousKeyframe(ctx.localOutputTimeMs) ?: return
        seekTo((ctx.clipStartMs + prev.timeMs).coerceAtLeast(0L))
    }

    fun jumpToNextRelightKeyframe() {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val lid = resolveSelectedLightIdFor(ctx) ?: return
        val light = ctx.relight?.lights?.firstOrNull { it.id == lid } ?: return
        val next = light.nextKeyframe(ctx.localOutputTimeMs) ?: return
        seekTo((ctx.clipStartMs + next.timeMs).coerceAtLeast(0L))
    }

    fun downloadRelightDepthModel(variant: com.edipro.videoeditor.model.RelightDepthModelVariant = _relightState.value.selectedVariant) {
        if (_relightState.value.statusFor(variant) is AiModelStatus.Downloading) return
        viewModelScope.launch {
            updateRelightVariantStatus(variant, AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb))
            val res = relightModelManager.downloadModel(variant) { p, dl, tot ->
                updateRelightVariantStatus(variant, AiModelStatus.Downloading(p, dl, tot))
            }
            res.fold(
                onSuccess = {
                    updateRelightVariantStatus(variant, AiModelStatus.Ready)
                    showToast("${variant.shortLabel} pronto! Toque em 'Analisar 3D com IA'.")
                },
                onFailure = { err ->
                    updateRelightVariantStatus(variant, AiModelStatus.Error(err.message ?: "Erro no download."))
                }
            )
        }
    }

    private fun updateRelightVariantStatus(
        variant: com.edipro.videoeditor.model.RelightDepthModelVariant,
        status: AiModelStatus
    ) {
        _relightState.update { s ->
            when (variant) {
                com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8 -> s.copy(int8Status = status)
                com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16 -> s.copy(fp16Status = status)
            }
        }
    }

    fun runRelightDepthAnalysisOnSelected() {
        if (_relightState.value.isAnalyzing) return
        val ctx = resolveActiveRelightContext(_projectState.value)
        if (ctx.targetId == null || ctx.sourceUri == null) {
            showToast("Selecione um vídeo ou foto para criar a iluminação 3D.")
            return
        }
        val variant = _relightState.value.selectedVariant
        if (!relightModelManager.isModelReady(variant)) {
            downloadRelightDepthModel(variant)
            return
        }

        val fps = _relightState.value.videoFps
        pausePlayback()
        playbackController.trimMemoryForHeavyAi()
        runCatching { Coil.imageLoader(appContext).memoryCache?.clear() }
        System.gc()

        relightJob?.cancel()
        relightJob = viewModelScope.launch {
            _relightState.update {
                it.copy(
                    isAnalyzing = true,
                    progress = 0.02f,
                    stageText = "Iniciando ${variant.shortLabel}...",
                    lastError = null
                )
            }
            try {
                val res = if (ctx.isVideo) {
                    relightEngine.analyzeVideoDepth(
                        clipId = ctx.targetId,
                        sourceUri = ctx.sourceUri,
                        trimStartMs = ctx.trimStartMs,
                        trimEndMs = ctx.trimEndMs,
                        variant = variant,
                        fps = fps,
                        existingConfig = ctx.relight,
                        onProgress = { p, stage ->
                            _relightState.update { it.copy(progress = p, stageText = stage) }
                        }
                    )
                } else {
                    relightEngine.analyzePhotoDepth(
                        clipId = ctx.targetId,
                        sourceUri = ctx.sourceUri,
                        variant = variant,
                        existingConfig = ctx.relight,
                        onProgress = { p, stage ->
                            _relightState.update { it.copy(progress = p, stageText = stage) }
                        }
                    )
                }

                res.fold(
                    onSuccess = { data ->
                        setTargetRelight(ctx.targetId, data, recordUndo = true)
                        _relightState.update {
                            it.copy(
                                isAnalyzing = false,
                                progress = 1f,
                                stageText = "Mapa 3D pronto! Arraste as luzes no vídeo.",
                                selectedLightId = it.selectedLightId ?: data.lights.firstOrNull()?.id
                            )
                        }
                        showToast("Iluminação 3D IA pronta! Arraste os pontos de luz no preview.")
                    },
                    onFailure = { err ->
                        _relightState.update {
                            it.copy(
                                isAnalyzing = false,
                                lastError = err.message ?: "Erro ao mapear profundidade 3D."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _relightState.update {
                    it.copy(isAnalyzing = false, progress = 0f, stageText = "Análise 3D cancelada.")
                }
            } finally {
                relightJob = null
                playbackController.syncState(_projectState.value, forceSeek = true)
            }
        }
    }

    fun cancelRelightAnalysis() {
        val job = relightJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Análise de iluminação 3D cancelada.")
        } else {
            _relightState.update { it.copy(isAnalyzing = false) }
        }
    }

    fun removeRelightFromSelected() {
        val targetId = resolveActiveRelightContext(_projectState.value).targetId ?: return
        setTargetRelight(targetId, null, recordUndo = true)
        showToast("Iluminação artificial removida deste clipe.")
    }

    private fun mutateRelightLight(
        lightId: String,
        recordUndo: Boolean,
        transform: (com.edipro.videoeditor.model.VirtualLight3D, Long) -> com.edipro.videoeditor.model.VirtualLight3D
    ) {
        val ctx = resolveActiveRelightContext(_projectState.value)
        val id = ctx.targetId ?: return
        val current = ctx.relight ?: com.edipro.videoeditor.model.RelightData()
        val updatedLights = current.lights.map { light ->
            if (light.id == lightId) transform(light, ctx.localOutputTimeMs) else light
        }
        setTargetRelight(id, current.copy(enabled = true, lights = updatedLights), recordUndo = recordUndo)
    }

    private fun setTargetRelight(
        id: String,
        data: com.edipro.videoeditor.model.RelightData?,
        recordUndo: Boolean
    ) {
        commitMutation(recordUndo = recordUndo) { state ->
            state.copy(
                mainClips = state.mainClips.map { if (it.id == id) it.copy(relight = data) else it },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { if (it.id == id) it.copy(relight = data) else it })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // AI Auto Captions (Hugging Face Whisper Tiny & Base INT8 ONNX — Offline PT-BR)
    // -------------------------------------------------------------------------

    fun selectWhisperVariant(variant: com.edipro.videoeditor.model.WhisperModelVariant) {
        _captionState.update {
            it.copy(
                selectedVariant = variant,
                lastError = null
            )
        }
    }

    fun setCaptionLanguage(language: com.edipro.videoeditor.model.CaptionLanguage) {
        _captionState.update { it.copy(language = language, lastError = null) }
    }

    fun setCaptionStylePreset(preset: com.edipro.videoeditor.model.CaptionStylePreset) {
        _captionState.update {
            it.copy(
                stylePreset = preset,
                uppercase = preset.defaultUppercase,
                lastError = null
            )
        }
    }

    fun setCaptionMaxWords(maxWords: Int) {
        _captionState.update { it.copy(maxWordsPerCaption = maxWords.coerceIn(2, 16)) }
    }

    fun setCaptionUppercase(uppercase: Boolean) {
        _captionState.update { it.copy(uppercase = uppercase) }
    }

    fun existingAutoCaptionCount(state: ProjectState = _projectState.value): Int {
        return state.overlayTracks
            .firstOrNull { it.id == AUTO_CAPTIONS_TRACK_ID }
            ?.items
            ?.count { it.type == OverlayType.TEXT }
            ?: 0
    }

    fun resolveActiveCaptionContext(state: ProjectState = _projectState.value): ActiveCaptionContext {
        when (val sel = state.selection) {
            is SelectionTarget.AudioClipTarget -> {
                val ac = state.audioClips.firstOrNull { it.id == sel.clipId }
                if (ac != null) {
                    return ActiveCaptionContext(
                        targetId = ac.id,
                        targetName = ac.displayName,
                        sourceUri = Uri.parse(ac.uriString),
                        clipStartMs = ac.startMs,
                        trimStartMs = ac.trimStartMs,
                        trimEndMs = ac.trimEndMs
                    )
                }
            }
            is SelectionTarget.OverlayItemTarget -> {
                val item = state.overlayTracks
                    .firstOrNull { it.id == sel.trackId }
                    ?.items
                    ?.firstOrNull { it.id == sel.itemId }
                if (item != null && item.type == OverlayType.VIDEO && !item.uriString.isNullOrBlank()) {
                    return ActiveCaptionContext(
                        targetId = item.id,
                        targetName = item.displayName,
                        sourceUri = Uri.parse(item.uriString),
                        clipStartMs = item.startMs,
                        trimStartMs = item.trimStartMs,
                        trimEndMs = item.trimEndMs,
                        speedAutomation = item.speedAutomation
                    )
                }
            }
            is SelectionTarget.MainClipTarget -> {
                val clip = state.mainClips.firstOrNull { it.id == sel.clipId }
                if (clip != null && clip.kind == MediaKind.VIDEO) {
                    return ActiveCaptionContext(
                        targetId = clip.id,
                        targetName = clip.displayName,
                        sourceUri = Uri.parse(clip.uriString),
                        clipStartMs = state.mainClipStartMs(clip.id),
                        trimStartMs = clip.trimStartMs,
                        trimEndMs = clip.trimEndMs,
                        speedAutomation = clip.speedAutomation
                    )
                }
            }
            else -> Unit
        }

        // Fallback: active main VIDEO clip under playhead -> first main VIDEO -> first Audio clip -> first layer VIDEO
        val activeMain = state.activeMainClipAt(state.playheadMs)?.first
        val fallbackMain = activeMain?.takeIf { it.kind == MediaKind.VIDEO }
            ?: state.mainClips.firstOrNull { it.kind == MediaKind.VIDEO }
        if (fallbackMain != null) {
            return ActiveCaptionContext(
                targetId = fallbackMain.id,
                targetName = fallbackMain.displayName,
                sourceUri = Uri.parse(fallbackMain.uriString),
                clipStartMs = state.mainClipStartMs(fallbackMain.id),
                trimStartMs = fallbackMain.trimStartMs,
                trimEndMs = fallbackMain.trimEndMs,
                speedAutomation = fallbackMain.speedAutomation
            )
        }

        val fallbackAudio = state.audioClips.firstOrNull()
        if (fallbackAudio != null) {
            return ActiveCaptionContext(
                targetId = fallbackAudio.id,
                targetName = fallbackAudio.displayName,
                sourceUri = Uri.parse(fallbackAudio.uriString),
                clipStartMs = fallbackAudio.startMs,
                trimStartMs = fallbackAudio.trimStartMs,
                trimEndMs = fallbackAudio.trimEndMs
            )
        }

        val fallbackLayerVideo = state.overlayTracks
            .flatMap { it.items }
            .firstOrNull { it.type == OverlayType.VIDEO && !it.uriString.isNullOrBlank() }
        if (fallbackLayerVideo != null) {
            return ActiveCaptionContext(
                targetId = fallbackLayerVideo.id,
                targetName = fallbackLayerVideo.displayName,
                sourceUri = Uri.parse(fallbackLayerVideo.uriString),
                clipStartMs = fallbackLayerVideo.startMs,
                trimStartMs = fallbackLayerVideo.trimStartMs,
                trimEndMs = fallbackLayerVideo.trimEndMs,
                speedAutomation = fallbackLayerVideo.speedAutomation
            )
        }

        return ActiveCaptionContext(
            targetId = null,
            targetName = "Nenhum vídeo ou áudio",
            sourceUri = null,
            clipStartMs = 0L,
            trimStartMs = 0L,
            trimEndMs = 0L
        )
    }

    private fun updateWhisperVariantStatus(
        variant: com.edipro.videoeditor.model.WhisperModelVariant,
        status: AiModelStatus
    ) {
        _captionState.update {
            when (variant) {
                com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_TINY_INT8 -> it.copy(tinyStatus = status)
                com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_BASE_INT8 -> it.copy(baseStatus = status)
            }
        }
    }

    fun downloadWhisperModel(
        variant: com.edipro.videoeditor.model.WhisperModelVariant = _captionState.value.selectedVariant
    ) {
        if (_captionState.value.statusFor(variant) is AiModelStatus.Downloading) return
        viewModelScope.launch {
            updateWhisperVariantStatus(
                variant,
                AiModelStatus.Downloading(0f, 0f, variant.expectedTotalMb)
            )
            _captionState.update { it.copy(lastError = null) }
            val result = whisperModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                updateWhisperVariantStatus(variant, AiModelStatus.Downloading(progress, dlMb, totalMb))
            }
            result.fold(
                onSuccess = {
                    updateWhisperVariantStatus(variant, AiModelStatus.Ready)
                    showToast("${variant.shortLabel} pronto para legendar offline!")
                },
                onFailure = { err ->
                    val msg = err.message ?: "Erro ao baixar ${variant.shortLabel}."
                    updateWhisperVariantStatus(variant, AiModelStatus.Error(msg))
                    _captionState.update { it.copy(lastError = msg) }
                }
            )
        }
    }

    fun generateAutoCaptionsOnSelected() {
        val state = _projectState.value
        val ctx = resolveActiveCaptionContext(state)
        val uri = ctx.sourceUri
        if (ctx.targetId == null || uri == null) {
            showToast("Adicione um vídeo ou áudio na timeline primeiro.")
            return
        }
        val capUi = _captionState.value
        if (capUi.isTranscribing) return
        val variant = capUi.selectedVariant
        if (!whisperModelManager.isModelReady(variant)) {
            showToast("Baixe o modelo ${variant.shortLabel} antes de legendar.")
            return
        }

        pausePlayback()
        playbackController.stopCompareAudio()
        val rawSrcDur = (ctx.trimEndMs - ctx.trimStartMs).coerceAtLeast(40L)
        val projSpeedMult = if (state.projectSpeed.isIdentity()) 1.0f else state.projectSpeed.baseSpeed
        val speedAuto = ctx.speedAutomation
        val preset = capUi.stylePreset
        val uppercase = capUi.uppercase
        val language = capUi.language
        val maxWords = capUi.maxWordsPerCaption

        captionJob?.cancel()
        captionJob = viewModelScope.launch {
            _captionState.update {
                it.copy(
                    isTranscribing = true,
                    progress = 0.02f,
                    stageText = "Liberando memória para ${variant.shortLabel}...",
                    lastError = null
                )
            }
            try {
                playbackController.trimMemoryForHeavyAi()
                runCatching { coil.Coil.imageLoader(appContext).memoryCache?.clear() }
                System.gc()

                val result = whisperEngine.transcribeClip(
                    sourceUri = uri,
                    trimStartMs = ctx.trimStartMs,
                    trimEndMs = ctx.trimEndMs,
                    variant = variant,
                    language = language,
                    maxWordsPerCaption = maxWords,
                    mapSourceToTimelineMs = { srcOffsetMs ->
                        speedAuto.mapSourceToOutputMs(srcOffsetMs, rawSrcDur, projSpeedMult)
                    },
                    onProgress = { p, stage ->
                        _captionState.update { it.copy(progress = p, stageText = stage) }
                    }
                )

                result.fold(
                    onSuccess = { segments ->
                        if (segments.isEmpty()) {
                            _captionState.update {
                                it.copy(
                                    isTranscribing = false,
                                    progress = 0f,
                                    stageText = "",
                                    lastError = "Nenhuma fala reconhecida neste clipe."
                                )
                            }
                            return@fold
                        }

                        val newCaptionItems = segments.map { seg ->
                            val startOnTimeline = (ctx.clipStartMs + seg.startMs).coerceAtLeast(0L)
                            val durMs = (seg.endMs - seg.startMs).coerceAtLeast(250L)
                            val styled = preset.toTextStyle(seg.text, uppercase)
                            OverlayItem(
                                type = OverlayType.TEXT,
                                displayName = styled.text.take(26),
                                startMs = startOnTimeline,
                                sourceDurationMs = durMs,
                                trimStartMs = 0L,
                                trimEndMs = durMs,
                                offsetX = 0f,
                                offsetY = preset.defaultOffsetY,
                                scale = 1.0f,
                                rotationDeg = 0f,
                                opacity = 1.0f,
                                textStyle = styled
                            )
                        }

                        val rangeStart = ctx.clipStartMs
                        val rangeEnd = newCaptionItems.maxOf { it.endMs }
                        commitMutation(recordUndo = true) { cur ->
                            val existingTrack = cur.overlayTracks.firstOrNull { it.id == AUTO_CAPTIONS_TRACK_ID }
                            val updatedTracks = if (existingTrack != null) {
                                cur.overlayTracks.map { t ->
                                    if (t.id == AUTO_CAPTIONS_TRACK_ID) {
                                        // Keep captions belonging to other timeline regions, replace overlapping ones for this clip
                                        val kept = t.items.filter { it.endMs <= rangeStart || it.startMs >= rangeEnd }
                                        val merged = (kept + newCaptionItems).sortedBy { it.startMs }
                                        t.copy(items = merged, isVisible = true)
                                    } else t
                                }
                            } else {
                                cur.overlayTracks + OverlayTrack(
                                    id = AUTO_CAPTIONS_TRACK_ID,
                                    name = AUTO_CAPTIONS_TRACK_NAME,
                                    items = newCaptionItems,
                                    isVisible = true
                                )
                            }
                            cur.copy(
                                overlayTracks = updatedTracks,
                                playheadMs = newCaptionItems.first().startMs
                            )
                        }

                        _captionState.update {
                            it.copy(
                                isTranscribing = false,
                                progress = 1f,
                                stageText = "${newCaptionItems.size} legendas criadas na camada '$AUTO_CAPTIONS_TRACK_NAME'!",
                                lastGeneratedCount = newCaptionItems.size,
                                lastError = null
                            )
                        }
                        showToast("${newCaptionItems.size} legendas sincronizadas criadas!")
                    },
                    onFailure = { err ->
                        _captionState.update {
                            it.copy(
                                isTranscribing = false,
                                progress = 0f,
                                lastError = err.message ?: "Erro ao transcrever o áudio."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _captionState.update {
                    it.copy(isTranscribing = false, progress = 0f, stageText = "Legendagem cancelada.")
                }
            } finally {
                captionJob = null
                playbackController.syncState(_projectState.value, forceSeek = true)
            }
        }
    }

    fun cancelAutoCaptionTranscription() {
        val job = captionJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Legendagem IA cancelada.")
        } else {
            _captionState.update { it.copy(isTranscribing = false) }
        }
    }

    fun applyCaptionStyleToExisting() {
        val count = existingAutoCaptionCount(_projectState.value)
        if (count == 0) {
            showToast("Nenhuma legenda IA encontrada para estilizar.")
            return
        }
        val preset = _captionState.value.stylePreset
        val uppercase = _captionState.value.uppercase
        commitMutation(recordUndo = true) { state ->
            state.copy(
                overlayTracks = state.overlayTracks.map { t ->
                    if (t.id == AUTO_CAPTIONS_TRACK_ID) {
                        t.copy(
                            items = t.items.map { item ->
                                val ts = item.textStyle
                                if (item.type == OverlayType.TEXT && ts != null) {
                                    val baseText = ts.text
                                    val newText = if (uppercase) baseText.uppercase() else {
                                        if (baseText == baseText.uppercase() && baseText.length > 1) {
                                            baseText.lowercase().replaceFirstChar { it.titlecase() }
                                        } else baseText
                                    }
                                    val styled = preset.toTextStyle(newText, forceUppercase = uppercase)
                                    item.copy(
                                        displayName = styled.text.take(26),
                                        offsetY = preset.defaultOffsetY,
                                        textStyle = styled
                                    )
                                } else item
                            }
                        )
                    } else t
                }
            )
        }
        showToast("Estilo '${preset.label}' aplicado em $count legendas!")
    }

    fun clearAllAutoCaptions() {
        val count = existingAutoCaptionCount(_projectState.value)
        if (count == 0) return
        commitMutation(recordUndo = true) { state ->
            val clearSelection = (state.selection as? SelectionTarget.OverlayItemTarget)?.trackId == AUTO_CAPTIONS_TRACK_ID
            state.copy(
                overlayTracks = state.overlayTracks.filterNot { it.id == AUTO_CAPTIONS_TRACK_ID },
                selection = if (clearSelection) SelectionTarget.None else state.selection
            )
        }
        _captionState.update { it.copy(lastGeneratedCount = 0, stageText = "") }
        showToast("$count legendas automáticas removidas.")
    }

    // -------------------------------------------------------------------------
    // AI Smart Cut: Silero VAD v5 Silence Jump-Cut + Auto-Beat Marker & Sync Cut
    // -------------------------------------------------------------------------

    fun setSmartCutMode(mode: com.edipro.videoeditor.model.SmartCutMode) {
        _smartCutState.update { it.copy(mode = mode, lastError = null) }
    }

    fun setSmartCutThreshold(threshold: Float) {
        _smartCutState.update { it.copy(speechThreshold = threshold.coerceIn(0.20f, 0.80f), lastError = null) }
    }

    fun setSmartCutMinSilenceMs(minSilenceMs: Long) {
        _smartCutState.update { it.copy(minSilenceMs = minSilenceMs.coerceIn(150L, 4000L), lastError = null) }
    }

    fun setSmartCutPaddingMs(paddingMs: Long) {
        _smartCutState.update { it.copy(paddingMs = paddingMs.coerceIn(0L, 400L), lastError = null) }
    }

    fun setSmartCutBeatDensity(density: com.edipro.videoeditor.model.BeatDensityMode) {
        _smartCutState.update { it.copy(beatDensity = density, lastError = null) }
    }

    fun downloadSileroVadModel() {
        if (_smartCutState.value.vadModelStatus is AiModelStatus.Downloading) return
        val variant = com.edipro.videoeditor.model.SileroVadModelVariant.SILERO_VAD_V5
        viewModelScope.launch {
            _smartCutState.update {
                it.copy(
                    vadModelStatus = AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb),
                    lastError = null
                )
            }
            val result = sileroVadModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                _smartCutState.update {
                    it.copy(vadModelStatus = AiModelStatus.Downloading(progress, dlMb, totalMb))
                }
            }
            result.fold(
                onSuccess = {
                    _smartCutState.update { it.copy(vadModelStatus = AiModelStatus.Ready) }
                    showToast("Silero VAD v5 pronto para cortar silêncios!")
                },
                onFailure = { err ->
                    val msg = err.message ?: "Erro ao baixar Silero VAD v5."
                    _smartCutState.update {
                        it.copy(vadModelStatus = AiModelStatus.Error(msg), lastError = msg)
                    }
                }
            )
        }
    }

    fun analyzeSilencesOnSelected() {
        val state = _projectState.value
        val ctx = resolveActiveCaptionContext(state)
        val targetId = ctx.targetId
        val uri = ctx.sourceUri
        if (targetId == null || uri == null) {
            showToast("Adicione um vídeo ou áudio na timeline primeiro.")
            return
        }
        val ui = _smartCutState.value
        if (ui.isAnalyzing) return
        if (!sileroVadModelManager.isModelReady()) {
            showToast("Baixe o modelo Silero VAD v5 (2,2 MB) primeiro.")
            return
        }

        pausePlayback()
        smartCutJob?.cancel()
        smartCutJob = viewModelScope.launch {
            _smartCutState.update {
                it.copy(
                    isAnalyzing = true,
                    progress = 0.05f,
                    stageText = "Iniciando Silero VAD v5...",
                    lastError = null
                )
            }
            try {
                val res = smartCutEngine.analyzeSilencesWithVad(
                    targetId = targetId,
                    sourceUri = uri,
                    trimStartMs = ctx.trimStartMs,
                    trimEndMs = ctx.trimEndMs,
                    threshold = ui.speechThreshold,
                    minSilenceMs = ui.minSilenceMs,
                    paddingMs = ui.paddingMs,
                    onProgress = { p, stage ->
                        _smartCutState.update { it.copy(progress = p, stageText = stage) }
                    }
                )
                res.fold(
                    onSuccess = { analysis ->
                        _smartCutState.update {
                            it.copy(
                                isAnalyzing = false,
                                progress = 1f,
                                stageText = "Análise concluída!",
                                lastSilenceResult = analysis,
                                lastError = null
                            )
                        }
                        if (analysis.silenceCount > 0) {
                            val sec = analysis.removedDurationMs / 1000f
                            showToast("${analysis.silenceCount} pausas detectadas (-${String.format("%.1fs", sec)})!")
                        } else {
                            showToast("Nenhuma pausa longa detectada neste clipe.")
                        }
                    },
                    onFailure = { err ->
                        _smartCutState.update {
                            it.copy(
                                isAnalyzing = false,
                                progress = 0f,
                                lastError = err.message ?: "Erro ao detectar silêncios."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _smartCutState.update {
                    it.copy(isAnalyzing = false, progress = 0f, stageText = "Análise cancelada.")
                }
            } finally {
                smartCutJob = null
            }
        }
    }

    fun applySmartCutSilenceRemoval(removeSilences: Boolean) {
        val analysis = _smartCutState.value.lastSilenceResult
        if (analysis == null || analysis.keepIntervals.isEmpty()) {
            showToast("Analise os silêncios primeiro com Silero VAD.")
            return
        }
        pausePlayback()
        var toastMsg: String? = null
        var succeeded = false
        commitMutation(recordUndo = true) { state ->
            when (
                val outcome = com.edipro.videoeditor.model.ClipSplitHelper.applyJumpCutKeepRanges(
                    state = state,
                    targetId = analysis.targetId,
                    keepSourceRanges = analysis.keepIntervals,
                    removeSilences = removeSilences
                )
            ) {
                is com.edipro.videoeditor.model.SplitOutcome.Success -> {
                    if (com.edipro.videoeditor.model.ReversedClipGuard.editTouchesReversedClip(state, outcome.updatedState)) {
                        toastMsg = com.edipro.videoeditor.model.ReversedClipGuard.UNSUPPORTED_EDIT_MESSAGE
                        state
                    } else {
                        toastMsg = outcome.message
                        succeeded = true
                        outcome.updatedState
                    }
                }
                is com.edipro.videoeditor.model.SplitOutcome.Rejected -> {
                    toastMsg = outcome.message
                    state
                }
            }
        }
        if (succeeded) {
            _smartCutState.update { it.copy(lastSilenceResult = null) }
            playbackController.syncState(_projectState.value, forceSeek = true)
        }
        toastMsg?.let { showToast(it) }
    }

    fun detectBeatsOnSelected() {
        val state = _projectState.value
        val ctx = resolveActiveCaptionContext(state)
        val targetId = ctx.targetId
        val uri = ctx.sourceUri
        if (targetId == null || uri == null) {
            showToast("Adicione um áudio ou vídeo na timeline primeiro.")
            return
        }
        val ui = _smartCutState.value
        if (ui.isAnalyzing) return

        pausePlayback()
        val rawSrcDur = (ctx.trimEndMs - ctx.trimStartMs).coerceAtLeast(40L)
        val projSpeedMult = if (state.projectSpeed.isIdentity()) 1.0f else state.projectSpeed.baseSpeed
        val speedAuto = ctx.speedAutomation

        smartCutJob?.cancel()
        smartCutJob = viewModelScope.launch {
            _smartCutState.update {
                it.copy(
                    isAnalyzing = true,
                    progress = 0.05f,
                    stageText = "Extraindo ritmo e batidas...",
                    lastError = null
                )
            }
            try {
                val res = smartCutEngine.analyzeBeats(
                    targetId = targetId,
                    sourceUri = uri,
                    trimStartMs = ctx.trimStartMs,
                    trimEndMs = ctx.trimEndMs,
                    clipStartMs = ctx.clipStartMs,
                    density = ui.beatDensity,
                    mapSourceToTimelineMs = { srcOff ->
                        speedAuto.mapSourceToOutputMs(srcOff, rawSrcDur, projSpeedMult)
                    },
                    onProgress = { p, stage ->
                        _smartCutState.update { it.copy(progress = p, stageText = stage) }
                    }
                )
                res.fold(
                    onSuccess = { beats ->
                        if (beats.timelineBeatsMs.isEmpty()) {
                            _smartCutState.update {
                                it.copy(
                                    isAnalyzing = false,
                                    progress = 0f,
                                    lastError = "Nenhuma batida rítmica forte encontrada neste clipe."
                                )
                            }
                            return@fold
                        }
                        commitMutation(recordUndo = true) { cur ->
                            cur.copy(beatMarkersMs = beats.timelineBeatsMs)
                        }
                        _smartCutState.update {
                            it.copy(
                                isAnalyzing = false,
                                progress = 1f,
                                stageText = "${beats.timelineBeatsMs.size} batidas marcadas (${beats.estimatedBpm} BPM)!",
                                lastBeatResult = beats,
                                lastError = null
                            )
                        }
                        val bpmInfo = if (beats.estimatedBpm > 0) " (${beats.estimatedBpm} BPM)" else ""
                        showToast("${beats.timelineBeatsMs.size} marcadores dourados de batida adicionados$bpmInfo!")
                    },
                    onFailure = { err ->
                        _smartCutState.update {
                            it.copy(
                                isAnalyzing = false,
                                progress = 0f,
                                lastError = err.message ?: "Erro ao detectar batidas."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _smartCutState.update {
                    it.copy(isAnalyzing = false, progress = 0f, stageText = "Detecção cancelada.")
                }
            } finally {
                smartCutJob = null
            }
        }
    }

    fun cutMainVideoOnBeats() {
        val beats = _projectState.value.beatMarkersMs
        if (beats.isEmpty()) {
            showToast("Detecte as batidas primeiro.")
            return
        }
        pausePlayback()
        var msg: String? = null
        commitMutation(recordUndo = true) { state ->
            // Android still plays reversed clips forwards: leave beats that fall on them uncut.
            val reversedRanges = state.mainClips
                .filter { it.reversed && it.kind == MediaKind.VIDEO }
                .map { c ->
                    val start = state.mainClipStartMs(c.id)
                    start..(start + state.effectiveDurationMs(c, start))
                }
            val usableBeats = beats.filter { b -> reversedRanges.none { b in it } }
            if (usableBeats.isEmpty()) {
                msg = com.edipro.videoeditor.model.ReversedClipGuard.UNSUPPORTED_EDIT_MESSAGE
                return@commitMutation state
            }
            when (val outcome = com.edipro.videoeditor.model.ClipSplitHelper.splitMainTrackAtTimelinePoints(state, usableBeats)) {
                is com.edipro.videoeditor.model.SplitOutcome.Success -> {
                    if (com.edipro.videoeditor.model.ReversedClipGuard.editTouchesReversedClip(state, outcome.updatedState)) {
                        msg = com.edipro.videoeditor.model.ReversedClipGuard.UNSUPPORTED_EDIT_MESSAGE
                        state
                    } else {
                        msg = if (usableBeats.size < beats.size) {
                            outcome.message + " Clipes em Reverso ficaram sem cortes."
                        } else outcome.message
                        outcome.updatedState
                    }
                }
                is com.edipro.videoeditor.model.SplitOutcome.Rejected -> {
                    msg = outcome.message
                    state
                }
            }
        }
        playbackController.syncState(_projectState.value, forceSeek = true)
        msg?.let { showToast(it) }
    }

    fun clearBeatMarkers() {
        if (_projectState.value.beatMarkersMs.isEmpty()) return
        commitMutation(recordUndo = true) { it.copy(beatMarkersMs = emptyList()) }
        _smartCutState.update { it.copy(lastBeatResult = null, stageText = "") }
        showToast("Marcadores de batida removidos.")
    }

    fun cancelSmartCutAnalysis() {
        val job = smartCutJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Análise de Corte IA cancelada.")
        } else {
            _smartCutState.update { it.copy(isAnalyzing = false) }
        }
    }

    // -------------------------------------------------------------------------
    // AI Quality & Color Studio (Color Grading + Real-ESRGAN x4v3 & Swin2SR x2 ONNX)
    // -------------------------------------------------------------------------

    fun setEnhancePanelTab(tab: com.edipro.videoeditor.model.EnhancePanelTab) {
        _enhanceState.update { it.copy(activeTab = tab, lastError = null) }
    }

    fun toggleEnhanceCompareOriginal() {
        _enhanceState.update { it.copy(compareOriginal = !it.compareOriginal) }
    }

    fun selectSuperResVariant(variant: com.edipro.videoeditor.model.SuperResModelVariant) {
        _enhanceState.update { it.copy(selectedVariant = variant, lastError = null) }
    }

    fun setEnhanceVideoFps(fps: Int) {
        _enhanceState.update { it.copy(videoFps = fps.coerceIn(6, 24)) }
    }

    fun resolveActiveEnhanceContext(state: ProjectState = _projectState.value): ActiveEnhanceContext {
        when (val sel = state.selection) {
            is SelectionTarget.OverlayItemTarget -> {
                val item = state.overlayTracks
                    .firstOrNull { it.id == sel.trackId }
                    ?.items
                    ?.firstOrNull { it.id == sel.itemId }
                if (item != null && item.type != OverlayType.TEXT && !item.uriString.isNullOrBlank()) {
                    return ActiveEnhanceContext(
                        targetId = item.id,
                        targetName = item.displayName,
                        isVideo = item.type == OverlayType.VIDEO,
                        sourceUri = Uri.parse(item.uriString),
                        trimStartMs = item.trimStartMs,
                        trimEndMs = item.trimEndMs,
                        enhance = item.enhance
                    )
                }
            }
            is SelectionTarget.MainClipTarget -> {
                val clip = state.mainClips.firstOrNull { it.id == sel.clipId }
                if (clip != null) {
                    return ActiveEnhanceContext(
                        targetId = clip.id,
                        targetName = clip.displayName,
                        isVideo = clip.kind == MediaKind.VIDEO,
                        sourceUri = Uri.parse(clip.uriString),
                        trimStartMs = clip.trimStartMs,
                        trimEndMs = clip.trimEndMs,
                        enhance = clip.enhance
                    )
                }
            }
            else -> Unit
        }

        val activeMain = state.activeMainClipAt(state.playheadMs)?.first ?: state.mainClips.firstOrNull()
        if (activeMain != null) {
            return ActiveEnhanceContext(
                targetId = activeMain.id,
                targetName = activeMain.displayName,
                isVideo = activeMain.kind == MediaKind.VIDEO,
                sourceUri = Uri.parse(activeMain.uriString),
                trimStartMs = activeMain.trimStartMs,
                trimEndMs = activeMain.trimEndMs,
                enhance = activeMain.enhance
            )
        }

        val fallbackOverlay = state.overlayTracks
            .flatMap { it.items }
            .firstOrNull { it.type != OverlayType.TEXT && !it.uriString.isNullOrBlank() }
        if (fallbackOverlay != null) {
            return ActiveEnhanceContext(
                targetId = fallbackOverlay.id,
                targetName = fallbackOverlay.displayName,
                isVideo = fallbackOverlay.type == OverlayType.VIDEO,
                sourceUri = Uri.parse(fallbackOverlay.uriString),
                trimStartMs = fallbackOverlay.trimStartMs,
                trimEndMs = fallbackOverlay.trimEndMs,
                enhance = fallbackOverlay.enhance
            )
        }

        return ActiveEnhanceContext(
            targetId = null,
            targetName = "Nenhum vídeo ou foto",
            isVideo = false,
            sourceUri = null,
            trimStartMs = 0L,
            trimEndMs = 0L,
            enhance = null
        )
    }

    fun applyColorGradePreset(preset: com.edipro.videoeditor.model.ColorGradePreset) {
        val ctx = resolveActiveEnhanceContext(_projectState.value)
        val id = ctx.targetId ?: return
        val next = preset.toEnhanceData(ctx.enhance)
        setTargetEnhance(id, if (next.isIdentity()) null else next, recordUndo = true)
        _enhanceState.update { it.copy(compareOriginal = false) }
        showToast("Estilo '${preset.label}' aplicado!")
    }

    fun updateEnhanceColorParams(
        brightness: Float,
        contrast: Float,
        saturation: Float,
        temperature: Float,
        sharpness: Float,
        vignette: Float
    ) {
        val ctx = resolveActiveEnhanceContext(_projectState.value)
        val id = ctx.targetId ?: return
        val base = ctx.enhance ?: com.edipro.videoeditor.model.VideoEnhanceData()
        val updated = base.copy(
            enabled = true,
            preset = com.edipro.videoeditor.model.ColorGradePreset.ORIGINAL,
            brightness = brightness.coerceIn(-1f, 1f),
            contrast = contrast.coerceIn(-1f, 1f),
            saturation = saturation.coerceIn(-1f, 1f),
            temperature = temperature.coerceIn(-1f, 1f),
            sharpness = sharpness.coerceIn(0f, 1f),
            vignette = vignette.coerceIn(0f, 1f)
        )
        setTargetEnhance(id, if (updated.isIdentity()) null else updated, recordUndo = false)
    }

    fun resetEnhanceColor() {
        val ctx = resolveActiveEnhanceContext(_projectState.value)
        val id = ctx.targetId ?: return
        val existing = ctx.enhance ?: return
        val cleared = existing.copy(
            preset = com.edipro.videoeditor.model.ColorGradePreset.ORIGINAL,
            brightness = 0f,
            contrast = 0f,
            saturation = 0f,
            temperature = 0f,
            sharpness = 0f,
            vignette = 0f
        )
        setTargetEnhance(id, if (cleared.isIdentity()) null else cleared, recordUndo = true)
        showToast("Ajustes de cor e nitidez resetados.")
    }

    private fun updateSuperResStatus(
        variant: com.edipro.videoeditor.model.SuperResModelVariant,
        status: AiModelStatus
    ) {
        _enhanceState.update {
            when (variant) {
                com.edipro.videoeditor.model.SuperResModelVariant.REALESRGAN_X4_V3 -> it.copy(esrganStatus = status)
                com.edipro.videoeditor.model.SuperResModelVariant.SWIN2SR_X2 -> it.copy(swin2srStatus = status)
            }
        }
    }

    fun downloadSuperResModel(
        variant: com.edipro.videoeditor.model.SuperResModelVariant = _enhanceState.value.selectedVariant
    ) {
        if (_enhanceState.value.statusFor(variant) is AiModelStatus.Downloading) return
        viewModelScope.launch {
            updateSuperResStatus(variant, AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb))
            _enhanceState.update { it.copy(lastError = null) }
            val res = superResModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                updateSuperResStatus(variant, AiModelStatus.Downloading(progress, dlMb, totalMb))
            }
            res.fold(
                onSuccess = {
                    updateSuperResStatus(variant, AiModelStatus.Ready)
                    showToast("${variant.shortLabel} pronto para Super-Resolução offline!")
                },
                onFailure = { err ->
                    val msg = err.message ?: "Erro ao baixar ${variant.shortLabel}."
                    updateSuperResStatus(variant, AiModelStatus.Error(msg))
                    _enhanceState.update { it.copy(lastError = msg) }
                }
            )
        }
    }

    fun runSuperResUpscaleOnSelected() {
        val state = _projectState.value
        val ctx = resolveActiveEnhanceContext(state)
        val targetId = ctx.targetId
        val uri = ctx.sourceUri
        if (targetId == null || uri == null) {
            showToast("Adicione uma foto ou vídeo na timeline primeiro.")
            return
        }
        val ui = _enhanceState.value
        if (ui.isProcessing) return
        val variant = ui.selectedVariant
        if (!superResModelManager.isModelReady(variant)) {
            showToast("Baixe o modelo ${variant.shortLabel} antes de aplicar.")
            return
        }

        pausePlayback()
        playbackController.stopCompareAudio()
        val videoFps = ui.videoFps
        val existingEnhance = ctx.enhance

        enhanceJob?.cancel()
        enhanceJob = viewModelScope.launch {
            _enhanceState.update {
                it.copy(
                    isProcessing = true,
                    progress = 0.02f,
                    stageText = "Preparando memória para ${variant.shortLabel}...",
                    lastError = null,
                    compareOriginal = false
                )
            }
            try {
                playbackController.trimMemoryForHeavyAi()
                runCatching { coil.Coil.imageLoader(appContext).memoryCache?.clear() }
                System.gc()

                val res = if (ctx.isVideo) {
                    superResEngine.upscaleVideo(
                        sourceUri = uri,
                        trimStartMs = ctx.trimStartMs,
                        trimEndMs = ctx.trimEndMs,
                        videoFps = videoFps,
                        variant = variant,
                        existingConfig = existingEnhance,
                        onProgress = { p, stage ->
                            _enhanceState.update { it.copy(progress = p, stageText = stage) }
                        }
                    )
                } else {
                    superResEngine.upscalePhoto(
                        sourceUri = uri,
                        variant = variant,
                        existingConfig = existingEnhance,
                        onProgress = { p, stage ->
                            _enhanceState.update { it.copy(progress = p, stageText = stage) }
                        }
                    )
                }

                res.fold(
                    onSuccess = { data ->
                        setTargetEnhance(targetId, data, recordUndo = true)
                        _enhanceState.update {
                            it.copy(
                                isProcessing = false,
                                progress = 1f,
                                stageText = "Super-Resolução ${variant.shortLabel} concluída!",
                                lastError = null
                            )
                        }
                        showToast("Qualidade melhorada com ${variant.shortLabel}!")
                    },
                    onFailure = { err ->
                        _enhanceState.update {
                            it.copy(
                                isProcessing = false,
                                progress = 0f,
                                lastError = err.message ?: "Erro ao melhorar qualidade com IA."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _enhanceState.update {
                    it.copy(isProcessing = false, progress = 0f, stageText = "Upscale IA cancelado.")
                }
            } finally {
                enhanceJob = null
                playbackController.syncState(_projectState.value, forceSeek = true)
            }
        }
    }

    fun cancelSuperResUpscale() {
        val job = enhanceJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Super-Resolução IA cancelada.")
        } else {
            _enhanceState.update { it.copy(isProcessing = false) }
        }
    }

    fun removeUpscaleFromSelected() {
        val ctx = resolveActiveEnhanceContext(_projectState.value)
        val id = ctx.targetId ?: return
        val existing = ctx.enhance ?: return
        val cleared = existing.copy(
            upscaleVariant = null,
            isVideoSequence = false,
            upscaledImagePath = null,
            frameDir = null,
            frameCount = 0
        )
        setTargetEnhance(id, if (cleared.isIdentity()) null else cleared, recordUndo = true)
        showToast("Upscale IA removido deste clipe.")
    }

    private fun setTargetEnhance(
        id: String,
        data: com.edipro.videoeditor.model.VideoEnhanceData?,
        recordUndo: Boolean
    ) {
        commitMutation(recordUndo = recordUndo) { state ->
            state.copy(
                mainClips = state.mainClips.map { if (it.id == id) it.copy(enhance = data) else it },
                overlayTracks = state.overlayTracks.map { t ->
                    t.copy(items = t.items.map { if (it.id == id) it.copy(enhance = data) else it })
                }
            )
        }
    }

    // -------------------------------------------------------------------------
    // AI Auto-Reframe & Face Tracking (Hugging Face OpenCV YuNet ONNX — 0.23 MB)
    // -------------------------------------------------------------------------

    fun setReframeFramingMode(mode: com.edipro.videoeditor.model.ReframeFramingMode) {
        _reframeState.update { it.copy(framingMode = mode, lastError = null) }
    }

    fun setReframeSmoothness(smoothness: com.edipro.videoeditor.model.ReframeSmoothness) {
        _reframeState.update { it.copy(smoothness = smoothness, lastError = null) }
    }

    fun resolveActiveReframeContext(state: ProjectState = _projectState.value): ActiveReframeContext {
        val selectedMain = (state.selection as? SelectionTarget.MainClipTarget)
            ?.let { sel -> state.mainClips.firstOrNull { it.id == sel.clipId } }
        val clip = selectedMain
            ?: state.activeMainClipAt(state.playheadMs)?.first
            ?: state.mainClips.firstOrNull()
        if (clip != null) {
            return ActiveReframeContext(
                targetId = clip.id,
                targetName = clip.displayName,
                isVideo = clip.kind == MediaKind.VIDEO,
                sourceUri = Uri.parse(clip.uriString),
                trimStartMs = clip.trimStartMs,
                trimEndMs = clip.trimEndMs,
                speedAutomation = clip.speedAutomation,
                reframe = clip.reframe
            )
        }
        return ActiveReframeContext(
            targetId = null,
            targetName = "Nenhum vídeo na faixa principal",
            isVideo = false,
            sourceUri = null,
            trimStartMs = 0L,
            trimEndMs = 0L,
            reframe = null
        )
    }

    fun downloadYuNetModel() {
        if (_reframeState.value.modelStatus is AiModelStatus.Downloading) return
        val variant = com.edipro.videoeditor.model.FaceDetectorModelVariant.YUNET_2023MAR
        viewModelScope.launch {
            _reframeState.update {
                it.copy(
                    modelStatus = AiModelStatus.Downloading(0f, 0f, variant.expectedSizeMb),
                    lastError = null
                )
            }
            val res = yuNetModelManager.downloadModel(variant) { progress, dlMb, totalMb ->
                _reframeState.update { it.copy(modelStatus = AiModelStatus.Downloading(progress, dlMb, totalMb)) }
            }
            res.fold(
                onSuccess = {
                    _reframeState.update { it.copy(modelStatus = AiModelStatus.Ready) }
                    showToast("YuNet Face IA pronto para Auto-Enquadramento!")
                },
                onFailure = { err ->
                    val msg = err.message ?: "Erro ao baixar YuNet Face IA."
                    _reframeState.update { it.copy(modelStatus = AiModelStatus.Error(msg), lastError = msg) }
                }
            )
        }
    }

    fun runAutoReframeOnSelected() {
        val state = _projectState.value
        val ctx = resolveActiveReframeContext(state)
        val targetId = ctx.targetId
        val uri = ctx.sourceUri
        if (targetId == null || uri == null) {
            showToast("Adicione um vídeo ou foto na faixa principal primeiro.")
            return
        }
        val ui = _reframeState.value
        if (ui.isTracking) return
        if (!yuNetModelManager.isModelReady()) {
            showToast("Baixe o modelo YuNet Face IA (0,23 MB) primeiro.")
            return
        }

        pausePlayback()
        val rawSrcDur = (ctx.trimEndMs - ctx.trimStartMs).coerceAtLeast(40L)
        val projSpeedMult = if (state.projectSpeed.isIdentity()) 1.0f else state.projectSpeed.baseSpeed
        val speedAuto = ctx.speedAutomation
        val smoothness = ui.smoothness
        val framingMode = ui.framingMode
        val existingBoost = ctx.reframe?.manualZoomBoost ?: 1.0f

        reframeJob?.cancel()
        reframeJob = viewModelScope.launch {
            _reframeState.update {
                it.copy(
                    isTracking = true,
                    progress = 0.04f,
                    stageText = "Iniciando YuNet Face IA...",
                    lastError = null
                )
            }
            try {
                val res = autoReframeEngine.trackClip(
                    sourceUri = uri,
                    isVideo = ctx.isVideo,
                    trimStartMs = ctx.trimStartMs,
                    trimEndMs = ctx.trimEndMs,
                    smoothness = smoothness,
                    framingMode = framingMode,
                    existingManualZoom = existingBoost,
                    mapSourceToOutputMs = { srcOff ->
                        if (ctx.isVideo) speedAuto.mapSourceToOutputMs(srcOff, rawSrcDur, projSpeedMult) else srcOff
                    },
                    onProgress = { p, stage ->
                        _reframeState.update { it.copy(progress = p, stageText = stage) }
                    }
                )
                res.fold(
                    onSuccess = { data ->
                        setTargetMainReframe(targetId, data, recordUndo = true)
                        _reframeState.update {
                            it.copy(
                                isTracking = false,
                                progress = 1f,
                                stageText = "Auto-Enquadramento pronto!",
                                lastError = null
                            )
                        }
                        showToast("Auto-Enquadramento aplicado (${data.facesDetectedFrames}/${data.totalAnalyzedFrames} quadros com rosto)!")
                    },
                    onFailure = { err ->
                        _reframeState.update {
                            it.copy(
                                isTracking = false,
                                progress = 0f,
                                lastError = err.message ?: "Erro ao rastrear rosto."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                _reframeState.update {
                    it.copy(isTracking = false, progress = 0f, stageText = "Rastreamento cancelado.")
                }
            } finally {
                reframeJob = null
            }
        }
    }

    fun updateReframeManualZoomBoost(boost: Float) {
        val ctx = resolveActiveReframeContext(_projectState.value)
        val id = ctx.targetId ?: return
        val existing = ctx.reframe ?: return
        setTargetMainReframe(id, existing.copy(manualZoomBoost = boost.coerceIn(1.0f, 2.0f)), recordUndo = false)
    }

    fun cancelAutoReframeTracking() {
        val job = reframeJob
        if (job != null && job.isActive) {
            job.cancel()
            showToast("Rastreamento facial cancelado.")
        } else {
            _reframeState.update { it.copy(isTracking = false) }
        }
    }

    fun removeReframeFromSelected() {
        val ctx = resolveActiveReframeContext(_projectState.value)
        val id = ctx.targetId ?: return
        setTargetMainReframe(id, null, recordUndo = true)
        showToast("Auto-Enquadramento removido deste clipe.")
    }

    private fun setTargetMainReframe(
        clipId: String,
        data: com.edipro.videoeditor.model.AutoReframeData?,
        recordUndo: Boolean
    ) {
        commitMutation(recordUndo = recordUndo) { state ->
            state.copy(
                mainClips = state.mainClips.map { if (it.id == clipId) it.copy(reframe = data) else it }
            )
        }
    }

    // -------------------------------------------------------------------------
    // Export MP4
    // -------------------------------------------------------------------------

    fun startExport() {
        if (_exportState.value.isExporting) return
        pausePlayback()
        val snapshot = _projectState.value
        viewModelScope.launch {
            _exportState.value = ExportUiState(
                isExporting = true,
                progress = 0.02f,
                statusText = "Preparando exportação..."
            )
            val result = exportEngine.exportProject(snapshot) { progress, status ->
                _exportState.update { it.copy(progress = progress, statusText = status) }
            }
            result.fold(
                onSuccess = { out ->
                    _exportState.value = ExportUiState(
                        isExporting = false,
                        progress = 1f,
                        statusText = "Salvo em Movies/EdiPRO!",
                        exportedFilePath = out.filePath,
                        exportedUriString = out.galleryUriString
                    )
                },
                onFailure = { err ->
                    _exportState.value = ExportUiState(
                        isExporting = false,
                        progress = 0f,
                        statusText = "",
                        errorMessage = err.message ?: "Falha ao exportar vídeo."
                    )
                }
            )
        }
    }

    fun dismissExportDialog() {
        _exportState.value = ExportUiState()
    }

    // -------------------------------------------------------------------------
    // Bulk AI Model Downloader (Tela Inicial: Leves / Pesadas / Todas)
    // -------------------------------------------------------------------------

    fun refreshAllAiModelStatuses() {
        val voiceReady = modelManager.isModelReady()
        val scnetMobileReady = scNetModelManager.isModelReady(ScNetModelVariant.SCNET_MOBILE_2_75S)
        val scnetStdReady = scNetModelManager.isModelReady(ScNetModelVariant.SCNET)
        val scnetLargeReady = scNetModelManager.isModelReady(ScNetModelVariant.SCNET_LARGE)
        val rmbgReady = bgRemovalModelManager.isModelReady(com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4)
        val birefReady = bgRemovalModelManager.isModelReady(com.edipro.videoeditor.model.BgRemovalModelVariant.BIREFNET_LITE)
        val relightInt8Ready = relightModelManager.isModelReady(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8)
        val relightFp16Ready = relightModelManager.isModelReady(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16)
        val whisperTinyReady = whisperModelManager.isModelReady(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_TINY_INT8)
        val whisperBaseReady = whisperModelManager.isModelReady(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_BASE_INT8)
        val vadReady = sileroVadModelManager.isModelReady()
        val esrganReady = superResModelManager.isModelReady(com.edipro.videoeditor.model.SuperResModelVariant.REALESRGAN_X4_V3)
        val swinReady = superResModelManager.isModelReady(com.edipro.videoeditor.model.SuperResModelVariant.SWIN2SR_X2)
        val yunetReady = yuNetModelManager.isModelReady()
        val rifeLiteReady = rifeModelManager.isModelReady(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE)
        val rifeFullReady = rifeModelManager.isModelReady(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V426_FULL)

        _aiState.update { it.copy(modelStatus = if (voiceReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded) }
        _stemsState.update {
            it.copy(
                scnetMobileStatus = if (scnetMobileReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                scnetStatus = if (scnetStdReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                scnetLargeStatus = if (scnetLargeReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded
            )
        }
        _bgRemovalState.update {
            it.copy(
                rmbgStatus = if (rmbgReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                birefnetStatus = if (birefReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded
            )
        }
        _relightState.update {
            it.copy(
                int8Status = if (relightInt8Ready) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                fp16Status = if (relightFp16Ready) AiModelStatus.Ready else AiModelStatus.NotDownloaded
            )
        }
        _captionState.update {
            it.copy(
                tinyStatus = if (whisperTinyReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                baseStatus = if (whisperBaseReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded
            )
        }
        _smartCutState.update {
            it.copy(vadModelStatus = if (vadReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded)
        }
        _enhanceState.update {
            it.copy(
                esrganStatus = if (esrganReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                swin2srStatus = if (swinReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded
            )
        }
        _reframeState.update {
            it.copy(modelStatus = if (yunetReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded)
        }
        _speedState.update {
            it.copy(
                rifeLiteStatus = if (rifeLiteReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded,
                rifeFullStatus = if (rifeFullReady) AiModelStatus.Ready else AiModelStatus.NotDownloaded
            )
        }

        val readyLight = listOf(
            scnetMobileReady, rmbgReady, rifeLiteReady, relightInt8Ready,
            whisperTinyReady, esrganReady, vadReady, yunetReady
        ).count { it }
        val readyHeavy = listOf(
            voiceReady, scnetStdReady, scnetLargeReady, birefReady,
            rifeFullReady, relightFp16Ready, whisperBaseReady, swinReady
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

    private data class AndroidBulkModelTask(
        val name: String,
        val expectedMb: Float,
        val isReady: () -> Boolean,
        val download: suspend ((Float, Float, Float) -> Unit) -> Result<*>
    )

    fun startBulkAiDownload(tier: com.edipro.videoeditor.model.AiDownloadPackTier) {
        if (_bulkAiDownloadState.value.isDownloading) return

        val lightTasks = listOf(
            AndroidBulkModelTask(
                name = "Separar 4 Faixas (SCNet Celular 2.75s)",
                expectedMb = ScNetModelVariant.SCNET_MOBILE_2_75S.expectedSizeMb,
                isReady = { scNetModelManager.isModelReady(ScNetModelVariant.SCNET_MOBILE_2_75S) },
                download = { cb -> scNetModelManager.downloadModel(ScNetModelVariant.SCNET_MOBILE_2_75S, cb) }
            ),
            AndroidBulkModelTask(
                name = "Fundo IA (BRIA RMBG-1.4)",
                expectedMb = com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4.expectedSizeMb,
                isReady = { bgRemovalModelManager.isModelReady(com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4) },
                download = { cb -> bgRemovalModelManager.downloadModel(com.edipro.videoeditor.model.BgRemovalModelVariant.RMBG_1_4, cb) }
            ),
            AndroidBulkModelTask(
                name = "FPS IA / Câmera Lenta (RIFE 4.17 Lite)",
                expectedMb = com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE.expectedSizeMb,
                isReady = { rifeModelManager.isModelReady(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE) },
                download = { cb -> rifeModelManager.downloadModel(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V417_LITE, cb) }
            ),
            AndroidBulkModelTask(
                name = "Luz 3D (Depth Anything V2 INT8)",
                expectedMb = com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8.expectedSizeMb,
                isReady = { relightModelManager.isModelReady(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8) },
                download = { cb -> relightModelManager.downloadModel(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8, cb) }
            ),
            AndroidBulkModelTask(
                name = "Legendas IA (Whisper Tiny INT8)",
                expectedMb = com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_TINY_INT8.expectedTotalMb,
                isReady = { whisperModelManager.isModelReady(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_TINY_INT8) },
                download = { cb -> whisperModelManager.downloadModel(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_TINY_INT8, cb) }
            ),
            AndroidBulkModelTask(
                name = "Qualidade IA (RealESRGAN 4×)",
                expectedMb = com.edipro.videoeditor.model.SuperResModelVariant.REALESRGAN_X4_V3.expectedSizeMb,
                isReady = { superResModelManager.isModelReady(com.edipro.videoeditor.model.SuperResModelVariant.REALESRGAN_X4_V3) },
                download = { cb -> superResModelManager.downloadModel(com.edipro.videoeditor.model.SuperResModelVariant.REALESRGAN_X4_V3, cb) }
            ),
            AndroidBulkModelTask(
                name = "Corte IA (Silero VAD v5)",
                expectedMb = com.edipro.videoeditor.model.SileroVadModelVariant.SILERO_VAD_V5.expectedSizeMb,
                isReady = { sileroVadModelManager.isModelReady() },
                download = { cb -> sileroVadModelManager.downloadModel(com.edipro.videoeditor.model.SileroVadModelVariant.SILERO_VAD_V5, cb) }
            ),
            AndroidBulkModelTask(
                name = "Enquadrar IA (YuNet Face)",
                expectedMb = com.edipro.videoeditor.model.FaceDetectorModelVariant.YUNET_2023MAR.expectedSizeMb,
                isReady = { yuNetModelManager.isModelReady() },
                download = { cb -> yuNetModelManager.downloadModel(com.edipro.videoeditor.model.FaceDetectorModelVariant.YUNET_2023MAR, cb) }
            )
        )

        val heavyTasks = listOf(
            AndroidBulkModelTask(
                name = "Voz IA (MossFormer2-SE-48K)",
                expectedMb = 94.3f,
                isReady = { modelManager.isModelReady() },
                download = { cb -> modelManager.downloadModel(cb) }
            ),
            AndroidBulkModelTask(
                name = "Separar 4 Faixas (SCNet 11s)",
                expectedMb = ScNetModelVariant.SCNET.expectedSizeMb,
                isReady = { scNetModelManager.isModelReady(ScNetModelVariant.SCNET) },
                download = { cb -> scNetModelManager.downloadModel(ScNetModelVariant.SCNET, cb) }
            ),
            AndroidBulkModelTask(
                name = "Separar 4 Faixas (SCNet-Large)",
                expectedMb = ScNetModelVariant.SCNET_LARGE.expectedSizeMb,
                isReady = { scNetModelManager.isModelReady(ScNetModelVariant.SCNET_LARGE) },
                download = { cb -> scNetModelManager.downloadModel(ScNetModelVariant.SCNET_LARGE, cb) }
            ),
            AndroidBulkModelTask(
                name = "Fundo IA (BiRefNet-Lite)",
                expectedMb = com.edipro.videoeditor.model.BgRemovalModelVariant.BIREFNET_LITE.expectedSizeMb,
                isReady = { bgRemovalModelManager.isModelReady(com.edipro.videoeditor.model.BgRemovalModelVariant.BIREFNET_LITE) },
                download = { cb -> bgRemovalModelManager.downloadModel(com.edipro.videoeditor.model.BgRemovalModelVariant.BIREFNET_LITE, cb) }
            ),
            AndroidBulkModelTask(
                name = "FPS IA / Câmera Lenta (RIFE 4.26 Full)",
                expectedMb = com.edipro.videoeditor.model.RifeModelVariant.RIFE_V426_FULL.expectedSizeMb,
                isReady = { rifeModelManager.isModelReady(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V426_FULL) },
                download = { cb -> rifeModelManager.downloadModel(com.edipro.videoeditor.model.RifeModelVariant.RIFE_V426_FULL, cb) }
            ),
            AndroidBulkModelTask(
                name = "Luz 3D (Depth Anything V2 FP16)",
                expectedMb = com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16.expectedSizeMb,
                isReady = { relightModelManager.isModelReady(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16) },
                download = { cb -> relightModelManager.downloadModel(com.edipro.videoeditor.model.RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16, cb) }
            ),
            AndroidBulkModelTask(
                name = "Legendas IA (Whisper Base INT8)",
                expectedMb = com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_BASE_INT8.expectedTotalMb,
                isReady = { whisperModelManager.isModelReady(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_BASE_INT8) },
                download = { cb -> whisperModelManager.downloadModel(com.edipro.videoeditor.model.WhisperModelVariant.WHISPER_BASE_INT8, cb) }
            ),
            AndroidBulkModelTask(
                name = "Qualidade IA (Swin2SR 2×)",
                expectedMb = com.edipro.videoeditor.model.SuperResModelVariant.SWIN2SR_X2.expectedSizeMb,
                isReady = { superResModelManager.isModelReady(com.edipro.videoeditor.model.SuperResModelVariant.SWIN2SR_X2) },
                download = { cb -> superResModelManager.downloadModel(com.edipro.videoeditor.model.SuperResModelVariant.SWIN2SR_X2, cb) }
            )
        )

        val queue = when (tier) {
            com.edipro.videoeditor.model.AiDownloadPackTier.LIGHT -> lightTasks
            com.edipro.videoeditor.model.AiDownloadPackTier.HEAVY -> heavyTasks
            com.edipro.videoeditor.model.AiDownloadPackTier.ALL -> lightTasks + heavyTasks
        }
        val totalExpectedMb = queue.sumOf { it.expectedMb.toDouble() }.toFloat().coerceAtLeast(1f)

        bulkAiJob?.cancel()
        bulkAiJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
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
                        refreshAllAiModelStatuses()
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

                refreshAllAiModelStatuses()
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
                showToast(
                    if (failures.isEmpty()) "${tier.title} baixadas com sucesso!"
                    else "Download finalizado com ${failures.size} falha(s)."
                )
            } catch (_: kotlinx.coroutines.CancellationException) {
                refreshAllAiModelStatuses()
                _bulkAiDownloadState.update {
                    it.copy(
                        isDownloading = false,
                        currentModelName = "",
                        statusMessage = "Download cancelado.",
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                refreshAllAiModelStatuses()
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
        refreshAllAiModelStatuses()
    }

    override fun onCleared() {
        super.onCleared()
        playbackJob?.cancel()
        scNetJob?.cancel()
        bgRemovalJob?.cancel()
        relightJob?.cancel()
        captionJob?.cancel()
        smartCutJob?.cancel()
        enhanceJob?.cancel()
        reframeJob?.cancel()
        rifeJob?.cancel()
        bulkAiJob?.cancel()
        playbackController.release()
    }
}
