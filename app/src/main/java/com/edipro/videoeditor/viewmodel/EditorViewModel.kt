package com.edipro.videoeditor.viewmodel

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.edipro.videoeditor.ai.HuggingFaceModelManager
import com.edipro.videoeditor.ai.MossFormer2VoiceEnhancer
import com.edipro.videoeditor.export.VideoExportEngine
import com.edipro.videoeditor.media.MediaMetadataHelper
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.AiVoiceUiState
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.ExportUiState
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.TrackReference
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.model.VolumeScope
import com.edipro.videoeditor.player.PreviewPlaybackController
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

class EditorViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val playbackController = PreviewPlaybackController(appContext)
    private val modelManager = HuggingFaceModelManager(appContext)
    private val voiceEnhancer = MossFormer2VoiceEnhancer(appContext, modelManager)
    private val exportEngine = VideoExportEngine(appContext)

    private val _projectState = MutableStateFlow(ProjectState())
    val projectState: StateFlow<ProjectState> = _projectState.asStateFlow()

    private val _aiState = MutableStateFlow(
        AiVoiceUiState(
            modelStatus = if (modelManager.isModelReady()) AiModelStatus.Ready else AiModelStatus.NotDownloaded
        )
    )
    val aiState: StateFlow<AiVoiceUiState> = _aiState.asStateFlow()

    private val _exportState = MutableStateFlow(ExportUiState())
    val exportState: StateFlow<ExportUiState> = _exportState.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val undoStack = ArrayDeque<ProjectState>()
    private val redoStack = ArrayDeque<ProjectState>()

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var playbackJob: Job? = null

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
        _projectState.value = next
        playbackController.syncState(next, forceSeek = false)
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
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeLast()
        undoStack.addLast(_projectState.value.copy(isPlaying = false))
        _projectState.value = next
        updateUndoRedoFlags()
        playbackController.syncState(next, forceSeek = true)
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
                    if (item?.type == OverlayType.TEXT && current.activeTool == ActiveToolTab.NONE) {
                        ActiveToolTab.TEXT
                    } else current.activeTool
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
        val state = _projectState.value
        val playhead = state.playheadMs

        when (val sel = state.selection) {
            is SelectionTarget.MainClipTarget -> {
                val idx = state.mainClips.indexOfFirst { it.id == sel.clipId }
                if (idx < 0) return
                val clip = state.mainClips[idx]
                val clipStart = state.mainClipStartMs(clip.id)
                val splitOffset = playhead - clipStart
                if (splitOffset <= 250L || splitOffset >= clip.durationMs - 250L) {
                    showToast("Posicione a agulha branca dentro do clipe para dividir.")
                    return
                }
                val firstPart = clip.copy(
                    trimEndMs = clip.trimStartMs + splitOffset,
                    volumeAutomation = clip.volumeAutomation.sliceForClip(0L, splitOffset)
                )
                val secondDuration = clip.durationMs - splitOffset
                val secondPart = clip.copy(
                    id = UUID.randomUUID().toString(),
                    trimStartMs = clip.trimStartMs + splitOffset,
                    volumeAutomation = clip.volumeAutomation.sliceForClip(splitOffset, secondDuration)
                )
                commitMutation { s ->
                    val mutable = s.mainClips.toMutableList()
                    mutable[idx] = firstPart
                    mutable.add(idx + 1, secondPart)
                    s.copy(mainClips = mutable, selection = SelectionTarget.MainClipTarget(secondPart.id))
                }
                showToast("Clipe dividido!")
            }

            is SelectionTarget.AudioClipTarget -> {
                val idx = state.audioClips.indexOfFirst { it.id == sel.clipId }
                if (idx < 0) return
                val clip = state.audioClips[idx]
                val splitOffset = playhead - clip.startMs
                if (splitOffset <= 250L || splitOffset >= clip.durationMs - 250L) {
                    showToast("Posicione a agulha dentro do áudio para dividir.")
                    return
                }
                val firstPart = clip.copy(
                    trimEndMs = clip.trimStartMs + splitOffset,
                    volumeAutomation = clip.volumeAutomation.sliceForClip(0L, splitOffset)
                )
                val secondDuration = clip.durationMs - splitOffset
                val secondPart = clip.copy(
                    id = UUID.randomUUID().toString(),
                    startMs = playhead,
                    trimStartMs = clip.trimStartMs + splitOffset,
                    volumeAutomation = clip.volumeAutomation.sliceForClip(splitOffset, secondDuration)
                )
                commitMutation { s ->
                    val mutable = s.audioClips.toMutableList()
                    mutable[idx] = firstPart
                    mutable.add(idx + 1, secondPart)
                    s.copy(audioClips = mutable, selection = SelectionTarget.AudioClipTarget(secondPart.id))
                }
                showToast("Áudio dividido!")
            }

            is SelectionTarget.OverlayItemTarget -> {
                val track = state.overlayTracks.firstOrNull { it.id == sel.trackId } ?: return
                val idx = track.items.indexOfFirst { it.id == sel.itemId }
                if (idx < 0) return
                val item = track.items[idx]
                val splitOffset = playhead - item.startMs
                if (splitOffset <= 250L || splitOffset >= item.durationMs - 250L) {
                    showToast("Posicione a agulha dentro do item da camada para dividir.")
                    return
                }
                val firstPart = item.copy(
                    trimEndMs = item.trimStartMs + splitOffset,
                    volumeAutomation = item.volumeAutomation.sliceForClip(0L, splitOffset)
                )
                val secondDuration = item.durationMs - splitOffset
                val secondPart = item.copy(
                    id = UUID.randomUUID().toString(),
                    startMs = playhead,
                    trimStartMs = item.trimStartMs + splitOffset,
                    volumeAutomation = item.volumeAutomation.sliceForClip(splitOffset, secondDuration)
                )
                commitMutation { s ->
                    val updatedTracks = s.overlayTracks.map { t ->
                        if (t.id == track.id) {
                            val items = t.items.toMutableList()
                            items[idx] = firstPart
                            items.add(idx + 1, secondPart)
                            t.copy(items = items)
                        } else t
                    }
                    s.copy(
                        overlayTracks = updatedTracks,
                        selection = SelectionTarget.OverlayItemTarget(track.id, secondPart.id)
                    )
                }
                showToast("Camada dividida!")
            }

            else -> {
                // Fallback: split active main clip at playhead if nothing selected
                val active = state.activeMainClipAt(playhead)
                if (active != null) {
                    _projectState.update { it.copy(selection = SelectionTarget.MainClipTarget(active.first.id)) }
                    splitSelectedAtPlayhead()
                } else {
                    showToast("Selecione um clipe na timeline para recortar.")
                }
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
                                val maxDur = if (c.kind == MediaKind.IMAGE) 60_000L else c.sourceDurationMs
                                val s = newTrimStartMs.coerceIn(0L, (newTrimEndMs - 300L).coerceAtLeast(0L))
                                val e = newTrimEndMs.coerceIn(s + 300L, maxDur)
                                c.copy(trimStartMs = s, trimEndMs = e)
                            } else c
                        }
                    )
                }
                is SelectionTarget.AudioClipTarget -> {
                    state.copy(
                        audioClips = state.audioClips.map { c ->
                            if (c.id == sel.clipId) {
                                val s = newTrimStartMs.coerceIn(0L, (newTrimEndMs - 300L).coerceAtLeast(0L))
                                val e = newTrimEndMs.coerceIn(s + 300L, c.sourceDurationMs)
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
                                            val maxDur = if (item.type == OverlayType.VIDEO) item.sourceDurationMs else 60_000L
                                            val s = newTrimStartMs.coerceIn(0L, (newTrimEndMs - 300L).coerceAtLeast(0L))
                                            val e = newTrimEndMs.coerceIn(s + 300L, maxDur)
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
                    val copyItem = orig.copy(id = UUID.randomUUID().toString(), startMs = orig.endMs)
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
        commitMutation { state ->
            when (val sel = state.selection) {
                is SelectionTarget.MainClipTarget -> state.copy(
                    mainClips = state.mainClips.filterNot { it.id == sel.clipId },
                    selection = SelectionTarget.None
                )
                is SelectionTarget.AudioClipTarget -> state.copy(
                    audioClips = state.audioClips.filterNot { it.id == sel.clipId },
                    selection = SelectionTarget.None
                )
                is SelectionTarget.OverlayItemTarget -> state.copy(
                    overlayTracks = state.overlayTracks.map { t ->
                        if (t.id == sel.trackId) t.copy(items = t.items.filterNot { it.id == sel.itemId }) else t
                    },
                    selection = SelectionTarget.None
                )
                else -> state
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
                                    item.copy(
                                        offsetX = (item.offsetX + deltaX).coerceIn(-0.95f, 0.95f),
                                        offsetY = (item.offsetY + deltaY).coerceIn(-0.95f, 0.95f),
                                        scale = (item.scale * zoomFactor).coerceIn(0.25f, 4.0f),
                                        rotationDeg = (item.rotationDeg + rotationDelta) % 360f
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
                if (item != null && item.type == OverlayType.VIDEO && item.uriString != null) {
                    item.id to item.uriString.toUri()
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

    override fun onCleared() {
        super.onCleared()
        playbackJob?.cancel()
        playbackController.release()
    }
}
