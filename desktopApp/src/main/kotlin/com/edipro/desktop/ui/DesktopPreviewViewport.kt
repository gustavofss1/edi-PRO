package com.edipro.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.desktop.state.MediaDragCoordinator
import com.edipro.desktop.state.MediaDropTarget
import com.edipro.desktop.state.MediaDropZoneKind
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopPreviewViewport(
    controller: DesktopEditorController,
    dragCoordinator: MediaDragCoordinator,
    modifier: Modifier = Modifier
) {
    val state by controller.projectState.collectAsState()
    val activeTool by controller.activeTool.collectAsState()
    val relightUi by controller.relightState.collectAsState()
    val enhanceUi by controller.enhanceState.collectAsState()
    val previewZoom by controller.previewZoom.collectAsState()
    val previewPanX by controller.previewPanX.collectAsState()
    val previewPanY by controller.previewPanY.collectAsState()
    val pick by controller.particlePick.collectAsState()
    val particleJob by controller.particleTrack.collectAsState()
    val handsUi by controller.particleHands.collectAsState()
    // Frame sizes learnt in the background: hands and bulbs are re-placed when one arrives.
    val frameSizes by controller.mediaFrameSizes.collectAsState()
    val renderer = remember { DesktopVideoExportEngine() }

    val totalDurationMs = state.totalDurationMs()
    val activeRelight = controller.resolveActiveRelightData(state)
    val activeVisualLocalMs = controller.resolveActiveVisualLocalMs(state)

    val zoomHiResTier = previewDetailTier(state.isPlaying, previewZoom)

    // Render WYSIWYG preview frame asynchronously whenever visual state, playhead, or zoom detail tier changes
    val previewKey = remember(
        state.playheadMs / 40L, // ~25 fps visual bucket keeps CPU light on Core i3
        state.aspectRatio,
        state.canvasBackground,
        state.mainClips,
        state.overlayTracks,
        enhanceUi.compareOriginal,
        zoomHiResTier
    ) {
        listOf(state.playheadMs / 40L, state.aspectRatio, state.canvasBackground, state.mainClips, state.overlayTracks, enhanceUi.compareOriginal, zoomHiResTier)
    }

    var currentFrame by remember { mutableStateOf<PreviewFrameSnapshot?>(null) }
    // One render at a time: while a frame renders, newer requests are folded into the latest one, so dragging an
    // emitter or playing back keeps showing fresh frames (a render overtaken by a newer key is still shown, instead of
    // being thrown away, and renders never pile up on the IO threads).
    val renderRequest by rememberUpdatedState(PreviewRenderRequest(previewKey, state, zoomHiResTier, enhanceUi.compareOriginal))
    LaunchedEffect(renderer) {
        snapshotFlow { renderRequest.key }
            .conflate()
            .collect {
                val req = renderRequest
                val st = req.state
                if (st.mainClips.isEmpty() && st.overlayTracks.all { it.items.isEmpty() } && st.canvasBackground.isDefault()) {
                    currentFrame = null
                    return@collect
                }
                val rendered = withContext(Dispatchers.IO) {
                    runCatching {
                        val img = renderer.renderPreviewFrame(
                            state = st,
                            timeMs = st.playheadMs,
                            longEdgePx = req.tier,
                            compareOriginalEnhance = req.compareOriginal
                        )
                        PreviewFrameSnapshot(
                            image = img.toComposeImageBitmap(),
                            canvasW = img.width,
                            canvasH = img.height,
                            timeMs = st.playheadMs,
                            placements = placementsForFrame(renderer.lastRenderedPlacements(), img.width, img.height)
                        )
                    }.getOrNull()
                }
                if (rendered != null) currentFrame = rendered
            }
    }

    DisposableEffect(dragCoordinator) {
        onDispose { dragCoordinator.unregisterTarget("preview_stage") }
    }

    var viewportSize by remember { mutableStateOf(IntSize(1, 1)) }
    var stageSize by remember { mutableStateOf(IntSize(0, 0)) }
    val isDropHovered = dragCoordinator.hoveredTarget?.kind == MediaDropZoneKind.PREVIEW

    // Overlays are placed on the canvas of the frame on screen (the project canvas before the first render).
    val frame = currentFrame
    val projectCanvas = remember(state.aspectRatio) { controller.projectCanvasSize(state, longEdgePx = 560) }
    val canvasW = frame?.canvasW ?: projectCanvas.first
    val canvasH = frame?.canvasH ?: projectCanvas.second
    val framePlacements = frame?.placements ?: emptyList()
    val geometry = remember(viewportSize, canvasW, canvasH) {
        PreviewFrameGeometry(viewportSize.width.toFloat(), viewportSize.height.toFloat(), canvasW, canvasH)
    }
    val geometryNow by rememberUpdatedState(geometry)
    // Emitter handles follow the frame on screen, which trails the playhead by a render while playing or scrubbing.
    val frameTimeMs = frame?.timeMs
    val overlayState = remember(state, frameTimeMs) {
        if (frameTimeMs != null && frameTimeMs != state.playheadMs) state.copy(playheadMs = frameTimeMs) else state
    }
    val pickHands = if (pick.active) {
        remember(handsUi, frameSizes, framePlacements, canvasW, canvasH, state) {
            controller.particleHandsOnCanvas(canvasW, canvasH, framePlacements, state)
        }
    } else emptyList()
    val pickEmitter = if (pick.active) {
        remember(pick.itemId, state, canvasW, canvasH) {
            controller.particleEmitterHandles(canvasW, canvasH, state).firstOrNull { it.itemId == pick.itemId }
        }
    } else null
    val pickPointer = remember(pick.active) { PickPointer() }
    // Where the running tracking job was clicked: its progress shows on that spot while that frame is on screen.
    var trackSeed by remember { mutableStateOf<TrackSeed?>(null) }
    LaunchedEffect(particleJob.isTracking) { if (!particleJob.isTracking) trackSeed = null }
    // A click on nothing (pick mode stays open with a note) starts no job: forget where it landed.
    LaunchedEffect(pick.missNote) { if (pick.missNote != null) trackSeed = null }
    val trackSeedPx = trackSeed
        ?.takeIf { particleJob.isTracking && it.emitterId == particleJob.emitterId && it.timeMs == overlayState.playheadMs }
        ?.let { Offset(it.nx * canvasW, it.ny * canvasH) }
    var zoomPillSize by remember { mutableStateOf(IntSize(0, 0)) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ZorinColors.BgDeep),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Video stage area (supports Ctrl+Scroll zoom, Pan when zoomed, and Media Bin drop)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onSizeChanged { stageSize = it }
                .onGloballyPositioned { coords ->
                    dragCoordinator.registerTarget(
                        key = "preview_stage",
                        target = MediaDropTarget(
                            kind = MediaDropZoneKind.PREVIEW,
                            boundsInRoot = coords.boundsInRoot(),
                            label = "Projeto (Preview)"
                        )
                    )
                }
                .onPointerEvent(PointerEventType.Scroll) { evt ->
                    if (evt.keyboardModifiers.isCtrlPressed) {
                        val dy = evt.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                        if (dy < 0f) controller.zoomPreviewBy(1.15f)
                        else if (dy > 0f) controller.zoomPreviewBy(0.87f)
                    }
                }
                .pointerInput(previewZoom) {
                    detectDragGestures { change, dragAmount ->
                        if (previewZoom > 1.0f) {
                            change.consume()
                            controller.panPreviewBy(dragAmount.x, dragAmount.y)
                        }
                    }
                }
                .padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            val ar = state.aspectRatio.widthRatio.toFloat() / state.aspectRatio.heightRatio.toFloat()

            Box(
                modifier = Modifier
                    .graphicsLayer(
                        scaleX = previewZoom,
                        scaleY = previewZoom,
                        translationX = previewPanX,
                        translationY = previewPanY
                    )
                    .aspectRatio(ar, matchHeightConstraintsFirst = ar < 1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .border(
                        width = if (isDropHovered) 2.5.dp else 0.dp,
                        color = if (isDropHovered) ZorinColors.Signal else Color.Transparent,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(state.selection, viewportSize, previewZoom, activeTool) {
                        // A selected particle emitter dragged from anywhere on the frame moves as its handle does:
                        // to where it was when the drag started plus the pointer's travel, through the frame geometry,
                        // and the whole drag is one undo step (the layer move below records none).
                        var particleSelected = false
                        var emitterDrag: Pair<String, Offset>? = null
                        var emitterTravel = Offset.Zero
                        detectDragGestures(
                            onDragStart = {
                                emitterTravel = Offset.Zero
                                emitterDrag = null
                                val live = controller.projectState.value
                                val item = live.selectedOverlayItem()?.second
                                val g = geometryNow
                                particleSelected = item?.type == OverlayType.PARTICLES && activeTool != DesktopToolTab.RELIGHT
                                if (particleSelected && item != null && g.isUsable) {
                                    emitterDrag = controller.particleEmitterHandles(g.canvasW, g.canvasH, live)
                                        .firstOrNull { it.itemId == item.id }
                                        ?.let { item.id to Offset(it.x, it.y) }
                                    if (emitterDrag != null && live.isPlaying) controller.stopPlayback()
                                }
                            },
                            onDragEnd = { emitterDrag = null },
                            onDragCancel = { emitterDrag = null }
                        ) { change, dragAmount ->
                            val drag = emitterDrag
                            if (drag != null) {
                                change.consume()
                                emitterTravel += dragAmount
                                val g = geometryNow
                                val target = drag.second + emitterTravel / g.scale
                                controller.moveParticleEmitterTo(drag.first, target.x, target.y, g.canvasW, g.canvasH)
                                return@detectDragGestures
                            }
                            val sel = state.selection
                            // An emitter off screen at the playhead is not moved blind; the drag can still pan.
                            if (sel is SelectionTarget.OverlayItemTarget && activeTool != DesktopToolTab.RELIGHT && !particleSelected) {
                                val item = state.selectedOverlayItem()?.second ?: return@detectDragGestures
                                change.consume()
                                val localMs = (state.playheadMs - item.startMs).coerceIn(0L, state.effectiveDurationMs(item))
                                val curPose = item.evaluateTransformAt(localMs)
                                val dx = (dragAmount.x / viewportSize.width.coerceAtLeast(1).toFloat()) * 2f
                                val dy = (dragAmount.y / viewportSize.height.coerceAtLeast(1).toFloat()) * 2f
                                controller.updateOverlayTransform(
                                    trackId = sel.trackId,
                                    itemId = sel.itemId,
                                    offsetX = curPose.offsetX + dx,
                                    offsetY = curPose.offsetY + dy
                                )
                            } else if (previewZoom > 1.0f) {
                                change.consume()
                                controller.panPreviewBy(dragAmount.x * previewZoom, dragAmount.y * previewZoom)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (frame != null) {
                    Image(
                        bitmap = frame.image,
                        contentDescription = "Preview do Vídeo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .clickable { controller.openImportToMediaBinDialog() }
                            .padding(24.dp)
                    ) {
                        Icon(Icons.Default.VideoCall, null, tint = ZorinColors.AccentCyan, modifier = Modifier.size(48.dp))
                        Text("Arraste mídias da aba lateral ou clique para carregar", color = ZorinColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Selecione 1 ou vários vídeos, fotos e áudios de uma vez (ou solte arquivos do Gerenciador de Arquivos)",
                            color = ZorinColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }

                // Compare Original badge
                if (enhanceUi.compareOriginal && activeTool == DesktopToolTab.ENHANCE) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.78f))
                            .border(1.dp, ZorinColors.AccentAmber, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text("ANTES (Original)", color = ZorinColors.AccentAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Particle emitters (handles, tracked path, tracking ring) while the Partículas tool is open. Placed
                // before the delete pill so the pill stays clickable over the full-size handle layer.
                if (activeTool == DesktopToolTab.PARTICLES && frame != null && !pick.active) {
                    ParticleEmitterOverlay(
                        controller = controller,
                        state = overlayState,
                        geometry = geometry,
                        zoom = previewZoom,
                        job = particleJob,
                        interactive = true,
                        trackSeed = trackSeedPx
                    )
                }

                // Floating quick delete pill for selected overlay item (text/sticker/video/particles)
                val selectedOverlayPair = state.selectedOverlayItem()
                if (selectedOverlayPair != null && activeTool != DesktopToolTab.RELIGHT && !pick.active) {
                    val (selTrack, selOverlay) = selectedOverlayPair
                    // A selected emitter sits where its pill would: the pill takes the frame corner away from it, and
                    // a small frame gets the icon only (the label alone was wider than a 9:16 frame at 1366x720).
                    val emitterUv = if (selOverlay.type == OverlayType.PARTICLES && geometry.isUsable) {
                        controller.particleEmitterHandles(geometry.canvasW, geometry.canvasH, overlayState)
                            .firstOrNull { it.itemId == selOverlay.id }
                            ?.let { Offset(it.x / geometry.canvasW, it.y / geometry.canvasH) }
                    } else null
                    val compactDelete = with(LocalDensity.current) { viewportSize.width.toDp() } < DELETE_PILL_FULL_MIN_FRAME_DP.dp
                    Row(
                        modifier = Modifier
                            .align(deletePillCorner(emitterUv))
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ZorinColors.AccentRed.copy(alpha = 0.92f))
                            .border(1.dp, Color.White.copy(alpha = 0.75f), RoundedCornerShape(8.dp))
                            .clickable { controller.deleteOverlayItem(selTrack.id, selOverlay.id) }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Excluir selecionado",
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        if (!compactDelete) {
                            Text(
                                text = "Excluir ${controller.overlayItemKindLabel(selOverlay)}",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Interactive draggable 3D Light Bulbs when Relight panel is open, where the light really falls
                if (activeTool == DesktopToolTab.RELIGHT && relightUi.showLightHandlesOnPreview && activeRelight != null && activeRelight.enabled) {
                    RelightBulbOverlay(
                        controller = controller,
                        state = state,
                        lights = activeRelight.lights,
                        localMs = activeVisualLocalMs,
                        selectedId = relightUi.selectedLightId,
                        geometry = geometry,
                        placements = framePlacements,
                        frameSizes = frameSizes,
                        zoom = previewZoom
                    )
                }

                // Pick mode of "Travar em mão ou objeto": top-most, so it takes every click.
                if (pick.active) {
                    ParticlePickOverlay(
                        controller = controller,
                        pick = pick,
                        handsUi = handsUi,
                        hands = pickHands,
                        emitter = pickEmitter,
                        geometry = geometry,
                        placements = framePlacements,
                        zoom = previewZoom,
                        pointer = pickPointer,
                        onPicked = { nx, ny ->
                            pick.itemId?.let { trackSeed = TrackSeed(it, nx, ny, overlayState.playheadMs) }
                        }
                    )
                }
            }

            // Pick-mode hint and tracking progress: at stage level, so they keep their size when the frame is zoomed,
            // centred on the frame on screen: in the stage margin beside it when there is room, else on its top or
            // bottom edge (the hint where it covers fewer of the hands, the progress at the bottom, clear of the delete
            // pill).
            if (pick.active || particleJob.isTracking) {
                val density = LocalDensity.current
                val padX = with(density) { 18.dp.toPx() }
                val padY = with(density) { 12.dp.toPx() }
                val contentW = stageSize.width - 2f * padX
                val contentH = stageSize.height - 2f * padY
                val frameRect = frameRectOnStage(
                    contentW, contentH, viewportSize.width.toFloat(), viewportSize.height.toFloat(), previewZoom, previewPanX, previewPanY
                )
                val stageBounds = Rect(-padX, -padY, contentW + padX, contentH + padY)
                // The zoom control at the top left of the stage (4 dp in from its corner).
                val zoomPill = with(density) {
                    Rect(Offset(4.dp.toPx() - padX, 4.dp.toPx() - padY), Size(zoomPillSize.width.toFloat(), zoomPillSize.height.toFloat()))
                }
                // What the pick hint should leave clear when it has to sit on the picture: the hands (fingertips and
                // wrists count twice) and the emitter, in px of the stage.
                val keepClear = if (pick.active && geometry.isUsable) buildList {
                    fun onStage(x: Float, y: Float): Offset {
                        val v = geometry.toView(x, y)
                        return Offset(frameRect.left + v.x * previewZoom, frameRect.top + v.y * previewZoom)
                    }
                    for (h in pickHands) {
                        for (i in 0 until HandTrackMath.LANDMARK_COUNT) {
                            val p = onStage(h.landmarksPx[2 * i], h.landmarksPx[2 * i + 1])
                            add(p)
                            if (i % 4 == 0) add(p)
                        }
                    }
                    pickEmitter?.let { add(onStage(it.x, it.y)) }
                } else emptyList()
                PillOverFrame(frame = frameRect, bounds = stageBounds, preferBottom = !pick.active, avoid = zoomPill, keepClear = keepClear) {
                    if (pick.active) {
                        ParticlePickHintPill(
                            controller, pick, handsUi,
                            queuedBehindTrack = particleJob.isTracking && particleJob.emitterId != pick.itemId
                        )
                    } else {
                        ParticleTrackingPill(particleJob, onCancel = { controller.cancelParticleTracking() })
                    }
                }
            }

            // Drop highlight banner when dragging from Media Bin over Preview
            if (isDropHovered) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(ZorinColors.AccentCyan.copy(alpha = 0.92f))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        "Solte aqui para adicionar ao projeto",
                        color = ZorinColors.OnSignal,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            // Floating Preview Zoom Control Pill (top-right of stage)
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .onSizeChanged { zoomPillSize = it }
                    .clip(RoundedCornerShape(12.dp))
                    .background(ZorinColors.BgPanel.copy(alpha = 0.92f))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = { controller.zoomPreviewBy(0.8f) },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(Icons.Default.ZoomOut, "Diminuir zoom do preview", tint = ZorinColors.TextSecondary, modifier = Modifier.size(15.dp))
                }

                var zoomMenuOpen by remember { mutableStateOf(false) }
                Box {
                    Text(
                        text = "${(previewZoom * 100f).roundToInt()}%",
                        color = if (previewZoom == 1.0f) ZorinColors.TextPrimary else ZorinColors.AccentCyan,
                        fontSize = 10.sp,
                        fontFamily = TimecodeFamily,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .clickable { zoomMenuOpen = true }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                    DropdownMenu(expanded = zoomMenuOpen, onDismissRequest = { zoomMenuOpen = false }) {
                        listOf(
                            0.5f to "50%",
                            0.75f to "75%",
                            1.0f to "100% (Ajustar)",
                            1.5f to "150%",
                            2.0f to "200%",
                            3.0f to "300%",
                            4.0f to "400%"
                        ).forEach { (value, label) ->
                            DropdownMenuItem(
                                text = { Text(label, fontSize = 12.sp) },
                                onClick = {
                                    zoomMenuOpen = false
                                    if (value == 1.0f) controller.resetPreviewZoom() else controller.setPreviewZoom(value)
                                }
                            )
                        }
                    }
                }

                IconButton(
                    onClick = { controller.zoomPreviewBy(1.25f) },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(Icons.Default.ZoomIn, "Aumentar zoom do preview", tint = ZorinColors.TextSecondary, modifier = Modifier.size(15.dp))
                }

                if (previewZoom != 1.0f || previewPanX != 0f || previewPanY != 0f) {
                    IconButton(
                        onClick = { controller.resetPreviewZoom() },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(Icons.Default.FitScreen, "Ajustar preview à tela (Ctrl+0)", tint = ZorinColors.AccentCyan, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }

        // Transport: timecode · play controls · in/out + frame (format lives in the header now).
        // Narrow preview columns collapse the extras into a menu so nothing gets squeezed out.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 8.dp)
        ) {
            val compactExtras = maxWidth < 620.dp
            val showTotalTime = maxWidth >= 470.dp
            val showFrameSteps = maxWidth >= 380.dp
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = androidx.compose.ui.text.buildAnnotatedString {
                        append(formatTimecode(state.playheadMs))
                        if (showTotalTime) {
                            pushStyle(androidx.compose.ui.text.SpanStyle(color = ZorinColors.TextMuted))
                            append(" / ${formatTimecode(totalDurationMs)}")
                            pop()
                        }
                    },
                    color = ZorinColors.TextPrimary,
                    fontSize = 13.sp,
                    fontFamily = TimecodeFamily,
                    maxLines = 1,
                    softWrap = false
                )
                Spacer(Modifier.weight(1f))

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TransportIcon(Icons.Default.SkipPrevious, "Ir para o início") { controller.seekTo(0L) }
                    if (showFrameSteps) TransportIcon(Icons.Default.ChevronLeft, "Quadro anterior (←)") { controller.stepFrame(-1) }
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(ZorinColors.TextPrimary)
                            .clickable { controller.togglePlayback() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (state.isPlaying) "Pausar (Espaço)" else "Reproduzir (Espaço)",
                            tint = ZorinColors.BgDeep,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    if (showFrameSteps) TransportIcon(Icons.Default.ChevronRight, "Próximo quadro (→)") { controller.stepFrame(1) }
                    TransportIcon(Icons.Default.SkipNext, "Ir para o fim") { controller.seekTo(totalDurationMs) }
                }

                Spacer(Modifier.weight(1f))
                ExportTransportExtras(controller, compact = compactExtras)
            }
        }
    }
}

/** What one preview render draws: [key] changes whenever the frame must be drawn again. */
private data class PreviewRenderRequest(val key: Any, val state: ProjectState, val tier: Int, val compareOriginal: Boolean)

/** The pick click that started a tracking job: where the particle will stick (canvas 0..1) at project time [timeMs]. */
private data class TrackSeed(val emitterId: String, val nx: Float, val ny: Float, val timeMs: Long)

/** Frames narrower than this (dp) show the delete pill as an icon only. */
internal const val DELETE_PILL_FULL_MIN_FRAME_DP = 300

/**
 * Corner of the frame for the delete pill, away from the selected emitter at [emitterUv] (0..1 of the canvas): the
 * top right as before, the bottom when the emitter is in the top part, the left when it is on the right half.
 */
internal fun deletePillCorner(emitterUv: Offset?): Alignment {
    if (emitterUv == null) return Alignment.TopEnd
    val nearTop = emitterUv.y < 0.35f
    val onRight = emitterUv.x > 0.5f
    return when {
        nearTop && onRight -> Alignment.BottomStart
        nearTop -> Alignment.BottomEnd
        onRight -> Alignment.TopStart
        else -> Alignment.TopEnd
    }
}

@Composable
private fun TransportIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, description, tint = ZorinColors.TextSecondary, modifier = Modifier.size(22.dp))
    }
}

/**
 * Long side (px) the preview frame is rendered at: 420 px while playing; when paused 560 px at 100 % zoom (or less), then
 * the next 160-px step that covers the zoomed size, up to [PREVIEW_MAX_TIER] px (sharp up to about 2.3× zoom; past it
 * the frame is enlarged: a paused frame at 1920 px cost two to three times as much, on every scrub step and edit).
 */
internal fun previewDetailTier(isPlaying: Boolean, zoom: Float): Int {
    if (isPlaying) return 420
    val extraSteps = (560f * zoom.coerceAtLeast(1f) - 560f) / 160f
    return (560 + kotlin.math.ceil(extraSteps - 0.001f).toInt().coerceAtLeast(0) * 160).coerceIn(560, PREVIEW_MAX_TIER)
}

internal const val PREVIEW_MAX_TIER = 1280
