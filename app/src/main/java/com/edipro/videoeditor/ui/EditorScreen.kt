package com.edipro.videoeditor.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.ui.components.AiVoiceToolPanel
import com.edipro.videoeditor.ui.components.AnimationToolPanel
import com.edipro.videoeditor.ui.components.AutoCaptionToolPanel
import com.edipro.videoeditor.ui.components.AutoReframeToolPanel
import com.edipro.videoeditor.ui.components.BgRemovalToolPanel
import com.edipro.videoeditor.ui.components.BlendModeToolPanel
import com.edipro.videoeditor.ui.components.BottomEditorToolbar
import com.edipro.videoeditor.ui.components.CanvasBackgroundToolPanel
import com.edipro.videoeditor.ui.components.ChromaKeyToolPanel
import com.edipro.videoeditor.ui.components.EnhanceToolPanel
import com.edipro.videoeditor.ui.components.ExportProgressDialog
import com.edipro.videoeditor.ui.components.FpsBoostToolPanel
import com.edipro.videoeditor.ui.components.LayerAddItemDialog
import com.edipro.videoeditor.ui.components.LayerToolPanel
import com.edipro.videoeditor.ui.components.MaskToolPanel
import com.edipro.videoeditor.ui.components.MultiTrackTimeline
import com.edipro.videoeditor.ui.components.ParticleToolPanel
import com.edipro.videoeditor.ui.components.PreviewViewport
import com.edipro.videoeditor.ui.components.RelightToolPanel
import com.edipro.videoeditor.ui.components.ScNetStemsToolPanel
import com.edipro.videoeditor.ui.components.SmartCutToolPanel
import com.edipro.videoeditor.ui.components.SpeedToolPanel
import com.edipro.videoeditor.ui.components.TextToolPanel
import com.edipro.videoeditor.ui.components.TransformToolPanel
import com.edipro.videoeditor.ui.components.TransitionToolPanel
import com.edipro.videoeditor.ui.components.TrimToolPanel
import com.edipro.videoeditor.ui.components.VideoEffectsToolPanel
import com.edipro.videoeditor.ui.components.VoiceFxToolPanel
import com.edipro.videoeditor.ui.components.VolumeKeyframePanel
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.EditorViewModel
import com.edipro.videoeditor.viewmodel.UniversalKeyframeState
import java.io.File

@Composable
fun EditorScreen(viewModel: EditorViewModel) {
    val context = LocalContext.current
    val state by viewModel.projectState.collectAsState()
    val aiState by viewModel.aiState.collectAsState()
    val voiceFxState by viewModel.voiceFxState.collectAsState()
    val stemsState by viewModel.stemsState.collectAsState()
    val bgRemovalState by viewModel.bgRemovalState.collectAsState()
    val relightState by viewModel.relightState.collectAsState()
    val captionState by viewModel.captionState.collectAsState()
    val smartCutState by viewModel.smartCutState.collectAsState()
    val enhanceState by viewModel.enhanceState.collectAsState()
    val reframeState by viewModel.reframeState.collectAsState()
    val speedState by viewModel.speedState.collectAsState()
    val exportState by viewModel.exportState.collectAsState()
    val canUndo by viewModel.canUndo.collectAsState()
    val canRedo by viewModel.canRedo.collectAsState()
    val toastMsg by viewModel.toastMessage.collectAsState()

    var isFullscreenPreview by remember { mutableStateOf(false) }
    var targetLayerIdForPicker by remember { mutableStateOf<String?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember { mutableStateOf("") }

    LaunchedEffect(toastMsg) {
        toastMsg?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.consumeToast()
        }
    }

    fun takeReadPerm(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    // 1. Main track picker (Gallery / Photo Library — supports 1 or multiple videos & photos)
    val mainMediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        uris.forEach { uri ->
            takeReadPerm(uri)
            viewModel.addMainMedia(uri)
        }
    }

    // 2. Audio track picker
    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takeReadPerm(uri)
            viewModel.addAudioMedia(uri)
        }
    }

    // 3. Layer Video picker (Gallery / Photo Library)
    val layerVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val layerId = targetLayerIdForPicker
        if (uri != null && layerId != null) {
            takeReadPerm(uri)
            viewModel.addOverlayMediaToLayer(layerId, uri, preferVideo = true)
        }
    }

    // 4. Layer Photo picker (Gallery / Photo Library)
    val layerPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val layerId = targetLayerIdForPicker
        if (uri != null && layerId != null) {
            takeReadPerm(uri)
            viewModel.addOverlayMediaToLayer(layerId, uri, preferVideo = false)
        }
    }

    // 5. Custom Background Photo picker for AI Cutout (Gallery / Photo Library)
    val customBgImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            takeReadPerm(uri)
            viewModel.updateSelectedCutoutBgImage(uri)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EdiColors.BgCanvas)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // 1. TOP BAR (CapCut Style: Back to Projects + Project Name + Aspect + Resolution + Cyan Exportar)
        TopStudioBar(
            projectName = state.projectName,
            aspectRatio = state.aspectRatio,
            resolution = state.exportResolution,
            onBackHome = viewModel::returnToProjectsHome,
            onRenameClick = {
                renameDraft = state.projectName
                showRenameDialog = true
            },
            onAspectChange = viewModel::setAspectRatio,
            onResolutionChange = viewModel::setExportResolution,
            onExportClick = viewModel::startExport
        )

        // 2. CENTER VIDEO/PHOTO PREVIEW WITH LIVE INTERACTIVE OVERLAYS & 3D LIGHT HANDLES
        PreviewViewport(
            state = state,
            exoPlayer = viewModel.playbackController.mainVideoPlayer,
            selectedRelightLightId = relightState.selectedLightId,
            showRelightHandles = relightState.showLightHandlesOnPreview,
            compareOriginalEnhance = enhanceState.compareOriginal && state.activeTool == ActiveToolTab.ENHANCE,
            onSelectRelightLight = viewModel::selectRelightLight,
            onMoveRelightHandle = viewModel::moveRelightHandle,
            onAddMainMediaClick = {
                mainMediaPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            },
            onSelectOverlay = { trackId, itemId ->
                viewModel.selectTarget(SelectionTarget.OverlayItemTarget(trackId, itemId))
            },
            onTransformOverlay = { trackId, itemId, dx, dy, zoom, rot ->
                viewModel.updateOverlayTransform(trackId, itemId, dx, dy, zoom, rot)
            },
            onDeleteOverlay = viewModel::deleteOverlayItem,
            onClearSelection = { viewModel.selectTarget(SelectionTarget.None) },
            onParticleEmitterDragStart = { _, _ -> viewModel.markUndoCheckpoint() },
            modifier = Modifier.weight(if (isFullscreenPreview) 1f else if (state.activeTool != ActiveToolTab.NONE) 0.42f else 0.50f)
        )

        // 3. TRANSPORT BAR (Fullscreen | Play/Pause | Universal Keyframe ◆ + Undo / Redo)
        val universalKeyframe = viewModel.resolveUniversalKeyframeState(state, stemsState, relightState)
        TransportControlsBar(
            isPlaying = state.isPlaying,
            isFullscreen = isFullscreenPreview,
            canUndo = canUndo,
            canRedo = canRedo,
            universalKeyframe = universalKeyframe,
            onToggleFullscreen = { isFullscreenPreview = !isFullscreenPreview },
            onTogglePlayPause = viewModel::togglePlayPause,
            onToggleUniversalKeyframe = viewModel::toggleUniversalKeyframeAtPlayhead,
            onPrevUniversalKeyframe = viewModel::jumpToPreviousUniversalKeyframe,
            onNextUniversalKeyframe = viewModel::jumpToNextUniversalKeyframe,
            onClearUniversalKeyframes = viewModel::clearUniversalKeyframes,
            onUndo = viewModel::undo,
            onRedo = viewModel::redo
        )

        if (!isFullscreenPreview) {
            // 4. MULTI-TRACK TIMELINE (Main Track top, Audio Track, Dynamic Layer Rows with "+" on each)
            MultiTrackTimeline(
                state = state,
                onSeekTo = viewModel::seekTo,
                onZoomChange = viewModel::setZoom,
                onSelectTarget = viewModel::selectTarget,
                onAddMainMediaClick = {
                    mainMediaPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    )
                },
                onAddAudioClick = { audioPicker.launch(arrayOf("audio/*")) },
                onAddToLayerClick = { trackId -> viewModel.openAddMenuForLayer(trackId) },
                onToggleLayerVisibility = viewModel::toggleLayerVisibility,
                onShiftItemStart = { target, newStart ->
                    viewModel.selectTarget(target)
                    viewModel.shiftSelectedStartTime(newStart)
                },
                onTransitionCutClick = viewModel::selectTransitionCut,
                modifier = Modifier.weight(if (state.activeTool != ActiveToolTab.NONE) 0.34f else 0.50f)
            )

            // 5. CONTEXTUAL TOOL PANEL
            when (state.activeTool) {
                ActiveToolTab.TRIM -> TrimToolPanel(
                    state = state,
                    onSplit = viewModel::splitSelectedAtPlayhead,
                    onFreeze = viewModel::freezeFrameAtPlayhead,
                    onDuplicate = viewModel::duplicateSelected,
                    onDelete = viewModel::deleteSelected,
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.TRANSFORM -> {
                    val transformCtx = viewModel.resolveActiveTransformContext(state)
                    TransformToolPanel(
                        transformContext = transformCtx,
                        onUpdatePose = { ox, oy, sc, rot, op, eas ->
                            viewModel.updateSelectedTransformPose(ox, oy, sc, rot, op, eas)
                        },
                        onUpdateGeometry = { fh, fv, cr ->
                            viewModel.updateSelectedTransformGeometry(fh, fv, null, cr)
                        },
                        onRotate90Cw = viewModel::rotateSelected90Cw,
                        onApplyCropPreset = viewModel::applySelectedCropPreset,
                        onToggleKeyframe = viewModel::toggleTransformKeyframeAtPlayhead,
                        onPrevKeyframe = viewModel::jumpToPreviousTransformKeyframe,
                        onNextKeyframe = viewModel::jumpToNextTransformKeyframe,
                        onClearKeyframes = viewModel::clearSelectedTransformKeyframes,
                        onApplyKenBurnsPreset = viewModel::applyKenBurnsPreset,
                        onReset = viewModel::resetSelectedTransform,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.CANVAS_BG -> CanvasBackgroundToolPanel(
                    bg = state.canvasBackground,
                    onUpdateBackground = { transform -> viewModel.updateCanvasBackground(transform = transform) },
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.TRANSITION -> TransitionToolPanel(
                    state = state,
                    onSelectCutIndex = viewModel::selectTransitionCut,
                    onSetClipTransition = viewModel::setMainClipTransition,
                    onApplyToAllCuts = viewModel::applyTransitionToAllCuts,
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.SMART_CUT -> {
                    val audioCtx = viewModel.resolveActiveCaptionContext(state)
                    SmartCutToolPanel(
                        smartCutState = smartCutState,
                        audioContext = audioCtx,
                        beatMarkersCount = state.beatMarkersMs.size,
                        onSelectMode = viewModel::setSmartCutMode,
                        onThresholdChange = viewModel::setSmartCutThreshold,
                        onMinSilenceChange = viewModel::setSmartCutMinSilenceMs,
                        onPaddingChange = viewModel::setSmartCutPaddingMs,
                        onSelectBeatDensity = viewModel::setSmartCutBeatDensity,
                        onDownloadVadModel = viewModel::downloadSileroVadModel,
                        onAnalyzeSilences = viewModel::analyzeSilencesOnSelected,
                        onApplySilenceCut = viewModel::applySmartCutSilenceRemoval,
                        onDetectBeats = viewModel::detectBeatsOnSelected,
                        onCutVideoOnBeats = viewModel::cutMainVideoOnBeats,
                        onClearBeatMarkers = viewModel::clearBeatMarkers,
                        onCancelAnalysis = viewModel::cancelSmartCutAnalysis,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.SPEED -> {
                    val speedCtx = viewModel.resolveActiveSpeedContext(state)
                    SpeedToolPanel(
                        speedState = speedState,
                        speedContext = speedCtx,
                        playheadProjectMs = state.playheadMs,
                        onSelectScope = viewModel::setSpeedScope,
                        onSpeedValueChange = viewModel::setActiveSpeedValue,
                        onResetSpeed = viewModel::resetActiveSpeed,
                        onSeekLocalOutputTime = { localOutMs ->
                            viewModel.seekTo((speedCtx.clipStartMs + localOutMs).coerceAtLeast(0L))
                        },
                        onSelectRifeVariant = viewModel::selectRifeVariant,
                        onSelectTargetFps = viewModel::setRifeTargetFps,
                        onDownloadRifeModel = viewModel::downloadRifeModel,
                        onRunRifeInterpolation = viewModel::runRifeFrameInterpolationOnSelected,
                        onRemoveRife = viewModel::removeRifeFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.FPS_BOOST -> {
                    val speedCtx = viewModel.resolveActiveSpeedContext(state)
                    FpsBoostToolPanel(
                        speedState = speedState,
                        speedContext = speedCtx,
                        onSelectRifeVariant = viewModel::selectRifeVariant,
                        onSelectFpsBoostTarget = viewModel::setFpsBoostTargetFps,
                        onDownloadRifeModel = viewModel::downloadRifeModel,
                        onRunFpsBoost = viewModel::runFpsBoostOnSelected,
                        onCancelFpsBoost = viewModel::cancelRifeInterpolation,
                        onRemoveFpsBoost = viewModel::removeRifeFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.TEXT -> TextToolPanel(
                    state = state,
                    onAddText = { viewModel.addTextOverlay() },
                    onUpdateTextStyle = viewModel::updateSelectedTextStyle,
                    onSelectOverlay = { trackId, itemId ->
                        viewModel.selectTarget(SelectionTarget.OverlayItemTarget(trackId, itemId))
                    },
                    onDeleteOverlay = viewModel::deleteOverlayItem,
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.ANIMATION -> AnimationToolPanel(
                    state = state,
                    onSetOverlayAnimation = viewModel::setSelectedOverlayAnimation,
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.CAPTIONS -> {
                    val captionCtx = viewModel.resolveActiveCaptionContext(state)
                    AutoCaptionToolPanel(
                        captionState = captionState,
                        captionContext = captionCtx,
                        existingCaptionCount = viewModel.existingAutoCaptionCount(state),
                        onSelectVariant = viewModel::selectWhisperVariant,
                        onSelectLanguage = viewModel::setCaptionLanguage,
                        onSelectStylePreset = viewModel::setCaptionStylePreset,
                        onSelectMaxWords = viewModel::setCaptionMaxWords,
                        onToggleUppercase = viewModel::setCaptionUppercase,
                        onDownloadModel = viewModel::downloadWhisperModel,
                        onGenerateCaptions = viewModel::generateAutoCaptionsOnSelected,
                        onCancelTranscription = viewModel::cancelAutoCaptionTranscription,
                        onApplyStyleToExistingCaptions = viewModel::applyCaptionStyleToExisting,
                        onClearAllCaptions = viewModel::clearAllAutoCaptions,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.LAYER -> LayerToolPanel(
                    state = state,
                    onCreateNewLayer = viewModel::createNewLayerTrack,
                    onAddToLayer = viewModel::openAddMenuForLayer,
                    onToggleVisibility = viewModel::toggleLayerVisibility,
                    onMoveLayer = viewModel::moveLayerTrack,
                    onDeleteLayer = viewModel::deleteLayerTrack,
                    onDeleteSelectedOverlay = viewModel::deleteOverlayItem,
                    onUpdateSelectedOpacity = viewModel::updateSelectedOverlayOpacity,
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.EFFECTS -> {
                    val fxTarget = viewModel.resolveVisualFxTarget(state)
                    VideoEffectsToolPanel(
                        state = state,
                        target = fxTarget,
                        onSetVideoEffect = viewModel::setSelectedVideoEffect,
                        onApplyToAllMain = viewModel::applyVideoEffectToAllMainClips,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.MASK -> {
                    val fxTarget = viewModel.resolveVisualFxTarget(state)
                    MaskToolPanel(
                        target = fxTarget,
                        onSetMask = viewModel::setSelectedMask,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.BLEND -> BlendModeToolPanel(
                    state = state,
                    onUpdateOpacity = viewModel::updateSelectedOverlayOpacity,
                    onSelectBlendMode = viewModel::setSelectedOverlayBlendMode,
                    onClose = viewModel::closeActiveTool
                )

                ActiveToolTab.CHROMA_KEY -> {
                    val fxTarget = viewModel.resolveVisualFxTarget(state)
                    ChromaKeyToolPanel(
                        target = fxTarget,
                        onSetChromaKey = viewModel::setSelectedChromaKey,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.BG_REMOVE -> {
                    val bgCtx = viewModel.resolveActiveBgRemovalContext(state)
                    BgRemovalToolPanel(
                        bgState = bgRemovalState,
                        bgContext = bgCtx,
                        onSelectVariant = viewModel::selectBgRemovalVariant,
                        onSelectVideoFps = viewModel::setBgRemovalVideoFps,
                        onEdgeSoftnessChange = viewModel::setBgRemovalEdgeSoftness,
                        onDownloadModel = viewModel::downloadBgRemovalModel,
                        onRunRemoval = viewModel::runBgRemovalOnSelected,
                        onCancelRemoval = viewModel::cancelBgRemoval,
                        onSelectBgMode = viewModel::updateSelectedCutoutBgMode,
                        onSelectBgColor = viewModel::updateSelectedCutoutBgColor,
                        onPickCustomBgImage = {
                            customBgImagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onMoveMainCutoutToLayer = viewModel::moveSelectedCutoutMainClipToLayer,
                        onRemoveCutout = viewModel::removeBgCutoutFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.RELIGHT -> {
                    val relightCtx = viewModel.resolveActiveRelightContext(state)
                    RelightToolPanel(
                        relightState = relightState,
                        relightContext = relightCtx,
                        onSelectVariant = viewModel::selectRelightVariant,
                        onSelectVideoFps = viewModel::setRelightVideoFps,
                        onDownloadModel = viewModel::downloadRelightDepthModel,
                        onRunDepthAnalysis = viewModel::runRelightDepthAnalysisOnSelected,
                        onCancelAnalysis = viewModel::cancelRelightAnalysis,
                        onApplyPreset = viewModel::applyRelightPreset,
                        onSelectLight = viewModel::selectRelightLight,
                        onAddLight = viewModel::addVirtualLight,
                        onDeleteLight = viewModel::deleteVirtualLight,
                        onToggleLightEnabled = viewModel::toggleVirtualLightEnabled,
                        onUpdateLight = { lid, lt, zone, col, z, inten, rad, soft ->
                            viewModel.updateSelectedRelightLight(
                                lightId = lid,
                                type = lt,
                                targetZone = zone,
                                colorArgb = col,
                                z = z,
                                intensity = inten,
                                radius = rad,
                                softness = soft
                            )
                        },
                        onUpdateSceneSettings = { amb, split, relief, blur ->
                            viewModel.updateRelightSceneSettings(
                                ambientLevel = amb,
                                depthSplit = split,
                                reliefStrength = relief,
                                portraitBlur = blur
                            )
                        },
                        onToggleShowHandles = viewModel::toggleRelightHandlesVisibility,
                        onRemoveRelight = viewModel::removeRelightFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.ENHANCE -> {
                    val enhanceCtx = viewModel.resolveActiveEnhanceContext(state)
                    EnhanceToolPanel(
                        enhanceState = enhanceState,
                        enhanceContext = enhanceCtx,
                        onSelectTab = viewModel::setEnhancePanelTab,
                        onToggleCompareOriginal = viewModel::toggleEnhanceCompareOriginal,
                        onApplyColorPreset = viewModel::applyColorGradePreset,
                        onUpdateColorParams = viewModel::updateEnhanceColorParams,
                        onResetColor = viewModel::resetEnhanceColor,
                        onSelectVariant = viewModel::selectSuperResVariant,
                        onSelectVideoFps = viewModel::setEnhanceVideoFps,
                        onDownloadModel = viewModel::downloadSuperResModel,
                        onRunUpscale = viewModel::runSuperResUpscaleOnSelected,
                        onCancelUpscale = viewModel::cancelSuperResUpscale,
                        onRemoveUpscale = viewModel::removeUpscaleFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.REFRAME -> {
                    val reframeCtx = viewModel.resolveActiveReframeContext(state)
                    AutoReframeToolPanel(
                        reframeState = reframeState,
                        reframeContext = reframeCtx,
                        currentAspectRatio = state.aspectRatio,
                        onSelectAspectRatio = viewModel::setAspectRatio,
                        onSelectFramingMode = viewModel::setReframeFramingMode,
                        onSelectSmoothness = viewModel::setReframeSmoothness,
                        onManualZoomBoostChange = viewModel::updateReframeManualZoomBoost,
                        onDownloadModel = viewModel::downloadYuNetModel,
                        onRunAutoReframe = viewModel::runAutoReframeOnSelected,
                        onCancelTracking = viewModel::cancelAutoReframeTracking,
                        onRemoveReframe = viewModel::removeReframeFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.VOLUME -> {
                    val volCtx = viewModel.resolveActiveVolumeContext(state)
                    VolumeKeyframePanel(
                        volumeContext = volCtx,
                        playheadProjectMs = state.playheadMs,
                        onSelectScope = viewModel::setVolumeScope,
                        onVolumeGainChange = viewModel::setActiveVolumeGain,
                        onToggleMute = viewModel::toggleMuteActiveVolume,
                        onSeekLocalTime = { localMs ->
                            val baseOffset = state.playheadMs - volCtx.localTimeMs
                            viewModel.seekTo((baseOffset + localMs).coerceAtLeast(0L))
                        },
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.VOICE_FX -> {
                    val (targetName, activeEffect, _) = viewModel.resolveVoiceFxTargetInfo(state)
                    VoiceFxToolPanel(
                        fxState = voiceFxState,
                        targetClipName = targetName,
                        activeEffectOnClip = activeEffect,
                        onSelectAndApplyEffect = viewModel::applyVoiceEffectToSelected,
                        onIntensityChange = viewModel::setVoiceFxIntensity,
                        onPreviewEffect = viewModel::previewSelectedVoiceEffect,
                        onStopPreview = viewModel::stopAiPreview,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.STEMS -> {
                    val stemsCtx = viewModel.resolveActiveStemsContext(state)
                    ScNetStemsToolPanel(
                        stemsState = stemsState,
                        stemsContext = stemsCtx,
                        playheadProjectMs = state.playheadMs,
                        onSelectVariant = viewModel::selectScNetVariant,
                        onToggleKeepOriginal = viewModel::setKeepOriginalAudioWithStems,
                        onToggleGentleMobileMode = viewModel::setGentleMobileMode,
                        onDownloadModel = viewModel::downloadScNetModel,
                        onRunSeparation = viewModel::separateSelectedClipWithScNet,
                        onCancelSeparation = viewModel::cancelScNetSeparation,
                        onRemoveSeparation = viewModel::removeStemSeparationFromSelected,
                        onSelectStemForKeyframes = viewModel::selectStemForKeyframes,
                        onStemVolumeChange = viewModel::setStemVolumeGain,
                        onToggleStemMute = viewModel::toggleStemMute,
                        onToggleStemSolo = viewModel::toggleStemSolo,
                        onSeekLocalTime = { localMs ->
                            viewModel.seekTo((stemsCtx.clipStartMs + localMs).coerceAtLeast(0L))
                        },
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.AI_VOICE -> {
                    val (targetName, alreadyEnhanced) = viewModel.resolveAiTargetLabel(state)
                    AiVoiceToolPanel(
                        aiState = aiState,
                        targetClipName = targetName,
                        targetAlreadyEnhanced = alreadyEnhanced,
                        onDownloadModel = viewModel::downloadHuggingFaceModel,
                        onRunEnhancement = viewModel::runAiVoiceEnhancementOnSelected,
                        onMixAmountChange = viewModel::setAiMixAmount,
                        onSpeechBoostChange = viewModel::setAiSpeechBoost,
                        onPreviewOriginal = { viewModel.previewAiBeforeAfter(useEnhanced = false) },
                        onPreviewEnhanced = { viewModel.previewAiBeforeAfter(useEnhanced = true) },
                        onStopPreview = viewModel::stopAiPreview,
                        onRestoreOriginal = viewModel::removeAiEnhancementFromSelected,
                        onClose = viewModel::closeActiveTool
                    )
                }

                ActiveToolTab.PARTICLES -> ParticleToolPanel(
                    state = state,
                    onAddParticles = { type -> viewModel.addParticleOverlay(type = type) },
                    onSetType = viewModel::setSelectedParticleType,
                    onUpdate = { recordUndo, transform ->
                        viewModel.updateSelectedParticles(recordUndo = recordUndo, transform = transform)
                    },
                    onSetDuration = { durationMs, recordUndo ->
                        viewModel.setSelectedParticleDuration(durationMs = durationMs, recordUndo = recordUndo)
                    },
                    onClose = viewModel::closeActiveTool
                )

                else -> Unit
            }

            // 6. FIXED BOTTOM TOOLBAR
            BottomEditorToolbar(
                activeTool = state.activeTool,
                onToolSelected = viewModel::selectTool,
                onAudioQuickAdd = { audioPicker.launch(arrayOf("audio/*")) },
                showParticles = state.selectedOverlayItem()?.second?.type == OverlayType.PARTICLES
            )
        }
    }

    // Per-Layer "+" Dialog: Add Video, Photo, or Text to THAT specific layer row
    val pendingLayerId = state.pendingLayerTrackIdForAdd
    if (pendingLayerId != null) {
        val layerName = state.overlayTracks.firstOrNull { it.id == pendingLayerId }?.name ?: "Camada"
        LayerAddItemDialog(
            layerName = layerName,
            onAddVideo = {
                targetLayerIdForPicker = pendingLayerId
                viewModel.dismissAddMenuForLayer()
                layerVideoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                )
            },
            onAddPhoto = {
                targetLayerIdForPicker = pendingLayerId
                viewModel.dismissAddMenuForLayer()
                layerPhotoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onAddText = {
                viewModel.addTextOverlay(trackId = pendingLayerId)
            },
            onDismiss = viewModel::dismissAddMenuForLayer,
            onAddParticles = { type ->
                viewModel.addParticleOverlay(trackId = pendingLayerId, type = type)
            }
        )
    }

    // Export Progress & Share Dialog
    ExportProgressDialog(
        exportState = exportState,
        onShareFile = { path ->
            runCatching {
                val file = File(path)
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(shareIntent, "Compartilhar vídeo EdiPRO"))
            }
        },
        onDismiss = viewModel::dismissExportDialog
    )

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = EdiColors.BgPanel,
            title = { Text("Nome do Projeto", color = EdiColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Nome") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EdiColors.AccentCyan,
                        unfocusedBorderColor = EdiColors.BorderSubtle,
                        focusedTextColor = EdiColors.TextPrimary,
                        unfocusedTextColor = EdiColors.TextPrimary,
                        focusedLabelColor = EdiColors.AccentCyan,
                        unfocusedLabelColor = EdiColors.TextSecondary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameCurrentProject(renameDraft)
                        showRenameDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan)
                ) {
                    Text("Salvar", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancelar", color = EdiColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun TopStudioBar(
    projectName: String,
    aspectRatio: AspectRatioPreset,
    resolution: ExportResolution,
    onBackHome: () -> Unit,
    onRenameClick: () -> Unit,
    onAspectChange: (AspectRatioPreset) -> Unit,
    onResolutionChange: (ExportResolution) -> Unit,
    onExportClick: () -> Unit
) {
    var aspectMenuOpen by remember { mutableStateOf(false) }
    var resMenuOpen by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .background(EdiColors.BgCanvas)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Back to Projects Home + Project Name + Aspect selector
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBackHome,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Voltar aos Projetos",
                    tint = EdiColors.TextPrimary,
                    modifier = Modifier.size(21.dp)
                )
            }
            Text(
                text = projectName,
                color = EdiColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRenameClick)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
            Spacer(Modifier.width(6.dp))
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(EdiColors.BgPanel)
                        .border(0.6.dp, EdiColors.BorderSubtle, RoundedCornerShape(7.dp))
                        .clickable { aspectMenuOpen = true }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(aspectRatio.label, color = EdiColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = EdiColors.TextSecondary, modifier = Modifier.size(15.dp))
                }
                DropdownMenu(
                    expanded = aspectMenuOpen,
                    onDismissRequest = { aspectMenuOpen = false },
                    modifier = Modifier.background(EdiColors.BgPanel)
                ) {
                    AspectRatioPreset.entries.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text("Proporção ${preset.label}", color = EdiColors.TextPrimary) },
                            onClick = {
                                onAspectChange(preset)
                                aspectMenuOpen = false
                            }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(6.dp))

        // Resolution Selector + Cyan Export Button (CapCut style!)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(EdiColors.BgPanel)
                        .border(0.6.dp, EdiColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { resMenuOpen = true }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(resolution.label, color = EdiColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = EdiColors.TextSecondary, modifier = Modifier.size(15.dp))
                }
                DropdownMenu(
                    expanded = resMenuOpen,
                    onDismissRequest = { resMenuOpen = false },
                    modifier = Modifier.background(EdiColors.BgPanel)
                ) {
                    ExportResolution.entries.forEach { res ->
                        DropdownMenuItem(
                            text = { Text(res.label, color = EdiColors.TextPrimary) },
                            onClick = {
                                onResolutionChange(res)
                                resMenuOpen = false
                            }
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(EdiColors.AccentCyan)
                    .clickable(onClick = onExportClick)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Exportar",
                    color = Color.Black,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TransportControlsBar(
    isPlaying: Boolean,
    isFullscreen: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    universalKeyframe: UniversalKeyframeState,
    onToggleFullscreen: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleUniversalKeyframe: () -> Unit,
    onPrevUniversalKeyframe: () -> Unit,
    onNextUniversalKeyframe: () -> Unit,
    onClearUniversalKeyframes: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(EdiColors.BgCanvas)
            .padding(horizontal = 8.dp)
    ) {
        // Left: Fullscreen toggle
        IconButton(
            onClick = onToggleFullscreen,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(34.dp)
        ) {
            Icon(
                imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                contentDescription = "Tela cheia",
                tint = EdiColors.TextPrimary,
                modifier = Modifier.size(21.dp)
            )
        }

        // Center: Play / Pause (always dead-center)
        IconButton(
            onClick = onTogglePlayPause,
            modifier = Modifier
                .align(Alignment.Center)
                .size(38.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (isPlaying) "Pausar" else "Reproduzir",
                tint = Color.White,
                modifier = Modifier.size(28.dp)
            )
        }

        // Right: Universal Keyframe Diamond Control (‹ ◆± ›) + Undo / Redo
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (universalKeyframe.supported && universalKeyframe.keyframeCount > 0) {
                IconButton(
                    onClick = onPrevUniversalKeyframe,
                    enabled = universalKeyframe.hasPrevious,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ChevronLeft,
                        contentDescription = "Chave anterior",
                        tint = if (universalKeyframe.hasPrevious) EdiColors.AccentAmber else EdiColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            UniversalKeyframeDiamondButton(
                state = universalKeyframe,
                onClick = onToggleUniversalKeyframe,
                onLongClick = onClearUniversalKeyframes
            )

            if (universalKeyframe.supported && universalKeyframe.keyframeCount > 0) {
                IconButton(
                    onClick = onNextUniversalKeyframe,
                    enabled = universalKeyframe.hasNext,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = "Próxima chave",
                        tint = if (universalKeyframe.hasNext) EdiColors.AccentAmber else EdiColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(18.dp)
                    .background(EdiColors.BorderSubtle)
            )
            Spacer(Modifier.width(2.dp))

            IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Undo,
                    contentDescription = "Desfazer",
                    tint = if (canUndo) EdiColors.TextPrimary else EdiColors.TextMuted,
                    modifier = Modifier.size(19.dp)
                )
            }
            IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Redo,
                    contentDescription = "Refazer",
                    tint = if (canRedo) EdiColors.TextPrimary else EdiColors.TextMuted,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UniversalKeyframeDiamondButton(
    state: UniversalKeyframeState,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val supported = state.supported
    val hasHere = state.hasKeyframeAtPlayhead
    val bgColor = when {
        !supported -> Color.Transparent
        hasHere -> EdiColors.AccentAmber.copy(alpha = 0.22f)
        else -> EdiColors.BgPanel
    }
    val borderColor = when {
        !supported -> Color.Transparent
        hasHere -> EdiColors.AccentAmber
        else -> EdiColors.BorderSubtle
    }

    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(if (supported) 0.9.dp else 0.dp, borderColor, RoundedCornerShape(8.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = { if (supported && state.keyframeCount > 0) onLongClick() }
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val r = size.minDimension * 0.44f
            val diamond = Path().apply {
                moveTo(cx, cy - r)
                lineTo(cx + r, cy)
                lineTo(cx, cy + r)
                lineTo(cx - r, cy)
                close()
            }

            if (hasHere && supported) {
                // Active keyframe right at playhead -> solid amber diamond with crisp minus sign
                drawPath(path = diamond, color = EdiColors.AccentAmber)
                val barHalf = r * 0.42f
                drawLine(
                    color = Color.Black,
                    start = Offset(cx - barHalf, cy),
                    end = Offset(cx + barHalf, cy),
                    strokeWidth = 2.4f,
                    cap = StrokeCap.Round
                )
            } else {
                // Ready to add keyframe (or dimmed if active tool doesn't use keyframes) -> outlined diamond with plus
                val strokeColor = if (supported) Color.White else EdiColors.TextMuted
                drawPath(
                    path = diamond,
                    color = strokeColor,
                    style = Stroke(width = 2.1f)
                )
                val plusHalf = r * 0.36f
                drawLine(
                    color = if (supported) EdiColors.AccentCyan else EdiColors.TextMuted,
                    start = Offset(cx - plusHalf, cy),
                    end = Offset(cx + plusHalf, cy),
                    strokeWidth = 2.1f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = if (supported) EdiColors.AccentCyan else EdiColors.TextMuted,
                    start = Offset(cx, cy - plusHalf),
                    end = Offset(cx, cy + plusHalf),
                    strokeWidth = 2.1f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
