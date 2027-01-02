package com.edipro.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.MediaDragCoordinator
import com.edipro.desktop.state.MediaDropTarget
import com.edipro.desktop.state.MediaDropZoneKind
import com.edipro.videoeditor.model.*
import kotlin.math.max
import kotlin.math.roundToLong

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopTimeline(
    controller: DesktopEditorController,
    dragCoordinator: MediaDragCoordinator,
    modifier: Modifier = Modifier
) {
    val state by controller.projectState.collectAsState()
    val kfStatus = controller.resolveUniversalKeyframeStatus(state)
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current

    val pxPerSec = state.zoomPxPerSec.coerceIn(24f, 220f)
    val dpPerSec = with(density) { pxPerSec.toDp() }
    val totalDurMs = max(state.totalDurationMs() + 5_000L, 15_000L)
    val timelineWidthDp: Dp = (dpPerSec * (totalDurMs / 1000f)).coerceAtLeast(800.dp)
    val headerWidth = 112.dp

    fun msToDp(ms: Long): Dp = dpPerSec * (ms.coerceAtLeast(0L) / 1000f)
    fun pxToMs(px: Float): Long = ((px / pxPerSec) * 1000f).roundToLong().coerceAtLeast(0L)

    val hoveredTarget = dragCoordinator.hoveredTarget
    DisposableEffect(dragCoordinator) {
        onDispose {
            dragCoordinator.unregisterTarget("timeline_main")
            dragCoordinator.unregisterTarget("timeline_audio")
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onPointerEvent(PointerEventType.Scroll) { evt ->
                if (evt.keyboardModifiers.isCtrlPressed) {
                    val dy = evt.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (dy < 0f) controller.zoomTimeline(1.18f) else if (dy > 0f) controller.zoomTimeline(0.85f)
                }
            }
    ) {
        // Timeline action toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TimelineActionButton(Icons.Default.ContentCut, "Dividir", ZorinColors.TextSecondary, shortcut = "S") { controller.splitAtPlayhead() }
            TimelineActionButton(Icons.Default.AcUnit, "Congelar", ZorinColors.TextSecondary) { controller.freezeFrameAtPlayhead() }
            TimelineActionButton(Icons.Default.ContentCopy, "Duplicar", ZorinColors.TextSecondary) { controller.duplicateSelected() }
            TimelineActionButton(Icons.Default.DeleteOutline, "Excluir", ZorinColors.TextSecondary, shortcut = "Del") { controller.deleteSelected() }

            Spacer(Modifier.width(6.dp))

            // Universal Keyframe button (◆)
            TimelineActionButton(
                icon = Icons.Default.Diamond,
                label = if (kfStatus.hasKeyframeHere) "Remover chave · ${kfStatus.count}" else "Chave · ${kfStatus.count}",
                tint = if (kfStatus.supported) {
                    if (kfStatus.hasKeyframeHere) ZorinColors.Signal else ZorinColors.TextPrimary
                } else ZorinColors.TextMuted,
                highlighted = kfStatus.supported && kfStatus.hasKeyframeHere
            ) { controller.toggleUniversalKeyframe() }

            Spacer(Modifier.width(6.dp))

            TimelineActionButton(Icons.Default.AddToPhotos, "Camada", ZorinColors.TrackOverlay) { controller.openImportMediaDialog(asLayer = true) }
            TimelineActionButton(Icons.Default.MusicNote, "Áudio", ZorinColors.TrackAudio) { controller.openImportAudioDialog() }
            TimelineActionButton(Icons.Default.Title, "Texto", ZorinColors.TrackText) { controller.addTextOverlay() }
            TimelineActionButton(Icons.Default.Flare, "Partículas", ZorinColors.TrackParticles) { controller.addParticleOverlay() }
            TimelineActionButton(Icons.Default.Layers, "Trilha", ZorinColors.TextSecondary) { controller.addOverlayTrack() }

            Spacer(Modifier.weight(1f))

            CapsLabel("Zoom", color = ZorinColors.TextMuted)
            IconButton(onClick = { controller.zoomTimeline(0.8f) }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.ZoomOut, "Menos zoom", tint = ZorinColors.TextSecondary, modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = { controller.zoomTimeline(1.25f) }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.ZoomIn, "Mais zoom", tint = ZorinColors.TextSecondary, modifier = Modifier.size(16.dp))
            }
        }

        // Tracks + Ruler Area
        Row(modifier = Modifier.fillMaxSize()) {
            // Fixed Left Track Headers
            Column(
                modifier = Modifier
                    .width(headerWidth)
                    .fillMaxHeight()
                    .padding(start = 10.dp)
            ) {
                // Ruler corner cell
                Box(
                    modifier = Modifier.fillMaxWidth().height(26.dp).padding(start = 4.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    CapsLabel(
                        if (state.beatMarkersMs.isNotEmpty()) "${state.beatMarkersMs.size} batidas" else "Linha do tempo",
                        color = if (state.beatMarkersMs.isNotEmpty()) ZorinColors.AccentAmber else ZorinColors.TextMuted,
                        fontSize = 10.sp
                    )
                }

                Column(modifier = Modifier.fillMaxSize().verticalScroll(vScroll)) {
                    TrackHeaderRow(title = "Principal", accent = ZorinColors.TrackVideo, height = 64.dp)
                    TrackHeaderRow(title = "Áudio", accent = ZorinColors.TrackAudio, height = 48.dp)
                    state.overlayTracks.forEach { tr ->
                        TrackHeaderRow(
                            title = tr.name,
                            accent = if (tr.id == DesktopEditorController.AUTO_CAPTIONS_TRACK_ID) ZorinColors.TrackText else ZorinColors.TrackOverlay,
                            height = 42.dp,
                            visible = tr.isVisible,
                            onToggleVisibility = { controller.toggleOverlayTrackVisibility(tr.id) }
                        )
                    }
                }
            }

            // Scrollable Right Timeline Canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(hScroll)
            ) {
                Box(modifier = Modifier.width(timelineWidthDp).fillMaxHeight()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Interactive Time Ruler + Golden Beat Markers
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .pointerInput(pxPerSec) {
                                    detectTapGestures { offset -> controller.seekTo(pxToMs(offset.x)) }
                                }
                                .pointerInput(pxPerSec) {
                                    detectHorizontalDragGestures { change, _ ->
                                        change.consume()
                                        controller.seekTo(pxToMs(change.position.x))
                                    }
                                }
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val totalSec = (totalDurMs / 1000L).toInt()
                                val stepSec = if (pxPerSec < 40f) 5 else if (pxPerSec < 80f) 2 else 1
                                for (s in 0..totalSec) {
                                    val x = s * pxPerSec
                                    val major = s % stepSec == 0
                                    drawLine(
                                        color = if (major) ZorinColors.TextMuted.copy(alpha = 0.7f) else ZorinColors.Border,
                                        start = Offset(x, if (major) 14f else 19f),
                                        end = Offset(x, size.height),
                                        strokeWidth = if (major) 1.5f else 1f
                                    )
                                }
                                // Golden Beat Markers
                                for (beatMs in state.beatMarkersMs) {
                                    val bx = (beatMs / 1000f) * pxPerSec
                                    drawCircle(ZorinColors.AccentAmber, radius = 4f, center = Offset(bx, 7f))
                                    drawLine(ZorinColors.AccentAmber.copy(alpha = 0.5f), Offset(bx, 10f), Offset(bx, size.height), strokeWidth = 1.2f)
                                }
                            }
                            val stepSec = if (pxPerSec < 40f) 5 else if (pxPerSec < 80f) 2 else 1
                            val totalSec = (totalDurMs / 1000L).toInt()
                            for (s in 0..totalSec step stepSec) {
                                Text(
                                    text = formatShortDuration(s * 1000L),
                                    color = ZorinColors.TextMuted,
                                    fontSize = 10.sp,
                                    fontFamily = TimecodeFamily,
                                    modifier = Modifier.offset(x = msToDp(s * 1000L) + 3.dp, y = 2.dp)
                                )
                            }
                        }

                        // Multi-track lanes
                        Column(modifier = Modifier.fillMaxSize().verticalScroll(vScroll)) {
                            // 1. Main Video Track
                            val mainDropHover = hoveredTarget?.kind == MediaDropZoneKind.MAIN_TRACK
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                                    .background(if (mainDropHover) ZorinColors.Signal.copy(alpha = 0.14f) else Color.Transparent)
                                    .border(
                                        width = if (mainDropHover) 1.5.dp else 0.dp,
                                        color = if (mainDropHover) ZorinColors.Signal else Color.Transparent
                                    )
                                    .onGloballyPositioned { coords ->
                                        val rect = coords.boundsInRoot()
                                        dragCoordinator.registerTarget(
                                            key = "timeline_main",
                                            target = MediaDropTarget(
                                                kind = MediaDropZoneKind.MAIN_TRACK,
                                                boundsInRoot = rect,
                                                label = "Trilha Principal",
                                                computeTimeMs = { rootX -> pxToMs((rootX - rect.left).coerceAtLeast(0f)) }
                                            )
                                        )
                                    }
                            ) {
                                var cursorMs = 0L
                                val cutBoundaries = mutableListOf<Pair<Int, Long>>()
                                state.mainClips.forEachIndexed { idx, clip ->
                                    val startMs = cursorMs
                                    val effDur = state.effectiveDurationMs(clip, startMs)
                                    cursorMs += effDur
                                    if (idx < state.mainClips.lastIndex) {
                                        cutBoundaries += idx to cursorMs
                                    }
                                    val isSel = (state.selection as? SelectionTarget.MainClipTarget)?.clipId == clip.id
                                    val clipW = msToDp(effDur).coerceAtLeast(28.dp)

                                    Box(
                                        modifier = Modifier
                                            .offset(x = msToDp(startMs), y = 4.dp)
                                            .width(clipW)
                                            .height(56.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(ZorinColors.TrackVideoFill)
                                            .drawBehind {
                                                // Film-frame stripes: one thumbnail cell every 54dp.
                                                val cell = 54.dp.toPx()
                                                var fx = cell
                                                while (fx < size.width) {
                                                    drawLine(ZorinColors.BgDeep.copy(alpha = 0.55f), Offset(fx, 0f), Offset(fx, size.height), strokeWidth = 2.dp.toPx())
                                                    fx += cell
                                                }
                                            }
                                            .border(
                                                width = if (isSel) 2.dp else 0.dp,
                                                color = if (isSel) ZorinColors.Signal else Color.Transparent,
                                                shape = RoundedCornerShape(10.dp)
                                            )
                                            .clickable {
                                                focusManager.clearFocus()
                                                controller.setSelection(SelectionTarget.MainClipTarget(clip.id))
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        if (clip.transform.keyframes.isNotEmpty()) {
                                            Canvas(modifier = Modifier.fillMaxSize()) {
                                                val totalDur = effDur.coerceAtLeast(1L).toFloat()
                                                clip.transform.keyframes.forEach { kf ->
                                                    val fx = (kf.timeMs.toFloat() / totalDur).coerceIn(0f, 1f) * size.width
                                                    val fy = size.height - 3.dp.toPx()
                                                    val r = 3.2.dp.toPx()
                                                    drawPath(
                                                        path = androidx.compose.ui.graphics.Path().apply {
                                                            moveTo(fx, fy - r)
                                                            lineTo(fx + r, fy)
                                                            lineTo(fx, fy + r)
                                                            lineTo(fx - r, fy)
                                                            close()
                                                        },
                                                        color = ZorinColors.AccentAmber
                                                    )
                                                }
                                            }
                                        }
                                        Column(verticalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxSize()) {
                                            Text(
                                                clip.displayName,
                                                color = ZorinColors.TextPrimary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                if (clip.transform.keyframes.isNotEmpty()) MiniBadge("◆${clip.transform.keyframes.size}", ZorinColors.AccentAmber)
                                                if (clip.transform.crop.isCropped()) MiniBadge("✂", ZorinColors.AccentEmerald)
                                                if (clip.transform.flipHorizontal || clip.transform.flipVertical || clip.transform.normalizedQuarterTurns() != 0) {
                                                    MiniBadge("⇄", ZorinColors.AccentAmber)
                                                }
                                                if (!clip.speedAutomation.isIdentity()) MiniBadge("${String.format(java.util.Locale.US, "%.1f", clip.speedAutomation.baseSpeed)}x", ZorinColors.AccentTeal)
                                                if (clip.reversed && clip.kind == MediaKind.VIDEO) MiniBadge("REV", ZorinColors.AccentTeal)
                                                clip.rifeFrames?.let { MiniBadge("RIFE ${it.outputFps}fps", Color.White) }
                                                clip.cutout?.let { MiniBadge("Fundo", ZorinColors.AccentPink) }
                                                if (clip.chromaKey.isActive()) MiniBadge("CK", ZorinColors.AccentEmerald)
                                                if (clip.videoEffect.isActive()) MiniBadge("FX", ZorinColors.AccentCyan)
                                                if (clip.mask.isActive()) MiniBadge("◐", ZorinColors.AccentPurple)
                                                clip.relight?.takeIf { it.enabled }?.let { MiniBadge("Luz 3D", ZorinColors.AccentAmber) }
                                                clip.enhance?.takeIf { it.hasUpscaledMedia() }?.let { MiniBadge("SR IA", ZorinColors.AccentEmerald) }
                                                clip.reframe?.takeIf { it.isMeaningful() }?.let { MiniBadge("Face", ZorinColors.AccentCyan) }
                                            }
                                        }
                                    }
                                }

                                // Transition buttons centered on every cut boundary between adjacent main clips
                                cutBoundaries.forEach { (clipIdx, cutMs) ->
                                    val trActive = state.mainClips[clipIdx].transitionOut?.isActive() == true
                                    Box(
                                        modifier = Modifier
                                            .offset(x = msToDp(cutMs) - 12.dp, y = 20.dp)
                                            .size(24.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (trActive) ZorinColors.Signal else ZorinColors.BgElevated)
                                            .border(2.dp, ZorinColors.BgPanel, RoundedCornerShape(8.dp))
                                            .clickable { controller.selectTransitionCut(clipIdx) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CompareArrows,
                                            contentDescription = "Transição",
                                            tint = if (trActive) ZorinColors.OnSignal else ZorinColors.TextSecondary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }

                            // 2. Audio Track
                            val audioDropHover = hoveredTarget?.kind == MediaDropZoneKind.AUDIO_TRACK
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .background(if (audioDropHover) ZorinColors.TrackAudio.copy(alpha = 0.16f) else Color.Transparent)
                                    .border(
                                        width = if (audioDropHover) 1.5.dp else 0.dp,
                                        color = if (audioDropHover) ZorinColors.TrackAudio else Color.Transparent
                                    )
                                    .onGloballyPositioned { coords ->
                                        val rect = coords.boundsInRoot()
                                        dragCoordinator.registerTarget(
                                            key = "timeline_audio",
                                            target = MediaDropTarget(
                                                kind = MediaDropZoneKind.AUDIO_TRACK,
                                                boundsInRoot = rect,
                                                label = "Trilha de Áudio",
                                                computeTimeMs = { rootX -> pxToMs((rootX - rect.left).coerceAtLeast(0f)) }
                                            )
                                        )
                                    }
                            ) {
                                for (ac in state.audioClips) {
                                    val isSel = (state.selection as? SelectionTarget.AudioClipTarget)?.clipId == ac.id
                                    val clipW = msToDp(ac.durationMs).coerceAtLeast(24.dp)
                                    Box(
                                        modifier = Modifier
                                            .offset(x = msToDp(ac.startMs), y = 4.dp)
                                            .width(clipW)
                                            .height(40.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(ZorinColors.TrackAudio)
                                            .border(if (isSel) 2.dp else 0.dp, if (isSel) ZorinColors.Signal else Color.Transparent, RoundedCornerShape(10.dp))
                                            .clickable {
                                                focusManager.clearFocus()
                                                controller.setSelection(SelectionTarget.AudioClipTarget(ac.id))
                                            }
                                            .pointerInput(ac.id, pxPerSec) {
                                                detectHorizontalDragGestures { change, drag ->
                                                    change.consume()
                                                    val deltaMs = ((drag / pxPerSec) * 1000f).roundToLong()
                                                    controller.moveAudioClipStart(ac.id, ac.startMs + deltaMs)
                                                }
                                            }
                                    ) {
                                        // Waveform peaks
                                        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 6.dp)) {
                                            val peaks = ac.waveformPeaks
                                            if (peaks.isNotEmpty()) {
                                                val barW = (size.width / peaks.size).coerceAtLeast(1.5f)
                                                peaks.forEachIndexed { idx, pk ->
                                                    val h = (size.height * pk.coerceIn(0.1f, 1f))
                                                    val x = idx * barW
                                                    drawLine(
                                                        color = AudioInk.copy(alpha = 0.75f),
                                                        start = Offset(x, (size.height - h) / 2f),
                                                        end = Offset(x, (size.height + h) / 2f),
                                                        strokeWidth = (barW * 0.65f).coerceAtLeast(1f)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            ac.displayName,
                                            color = AudioInk,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            // 3. Dynamic Layer Tracks (Overlays & Auto Captions)
                            state.overlayTracks.forEach { track ->
                                val overlayDropHover = hoveredTarget?.kind == MediaDropZoneKind.OVERLAY_TRACK && hoveredTarget.overlayTrackId == track.id
                                DisposableEffect(dragCoordinator, track.id) {
                                    onDispose { dragCoordinator.unregisterTarget("timeline_overlay_${track.id}") }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(42.dp)
                                        .background(if (overlayDropHover) ZorinColors.TrackOverlay.copy(alpha = 0.2f) else Color.Transparent)
                                        .border(
                                            width = if (overlayDropHover) 1.5.dp else 0.dp,
                                            color = if (overlayDropHover) ZorinColors.TrackOverlay else Color.Transparent
                                        )
                                        .onGloballyPositioned { coords ->
                                            val rect = coords.boundsInRoot()
                                            dragCoordinator.registerTarget(
                                                key = "timeline_overlay_${track.id}",
                                                target = MediaDropTarget(
                                                    kind = MediaDropZoneKind.OVERLAY_TRACK,
                                                    overlayTrackId = track.id,
                                                    boundsInRoot = rect,
                                                    label = track.name,
                                                    computeTimeMs = { rootX -> pxToMs((rootX - rect.left).coerceAtLeast(0f)) }
                                                )
                                            )
                                        }
                                ) {
                                    for (item in track.items) {
                                        val isSel = (state.selection as? SelectionTarget.OverlayItemTarget)?.let { it.trackId == track.id && it.itemId == item.id } == true
                                        val effDur = state.effectiveDurationMs(item)
                                        val itemW = msToDp(effDur).coerceAtLeast(24.dp)
                                        val baseBg = when (item.type) {
                                            OverlayType.TEXT -> ZorinColors.TrackText
                                            OverlayType.PARTICLES -> ZorinColors.TrackParticles
                                            else -> ZorinColors.TrackOverlay
                                        }
                                        val ink = when (item.type) {
                                            OverlayType.TEXT -> TextClipInk
                                            OverlayType.PARTICLES -> ParticleClipInk
                                            else -> OverlayClipInk
                                        }
                                        Box(
                                            modifier = Modifier
                                                .offset(x = msToDp(item.startMs), y = 4.dp)
                                                .width(itemW)
                                                .height(34.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(baseBg)
                                                .border(if (isSel) 2.dp else 0.dp, if (isSel) ZorinColors.Signal else Color.Transparent, RoundedCornerShape(10.dp))
                                                .clickable {
                                                    focusManager.clearFocus()
                                                    controller.setSelection(SelectionTarget.OverlayItemTarget(track.id, item.id))
                                                }
                                                .pointerInput(track.id, item.id, pxPerSec) {
                                                    detectHorizontalDragGestures { change, drag ->
                                                        change.consume()
                                                        val deltaMs = ((drag / pxPerSec) * 1000f).roundToLong()
                                                        controller.moveOverlayItemStart(track.id, item.id, item.startMs + deltaMs)
                                                    }
                                                }
                                                .padding(horizontal = 6.dp, vertical = 4.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            val effT = item.resolvedTransform()
                                            if (effT.keyframes.isNotEmpty()) {
                                                Canvas(modifier = Modifier.fillMaxSize()) {
                                                    val totalDur = effDur.coerceAtLeast(1L).toFloat()
                                                    effT.keyframes.forEach { kf ->
                                                        val fx = (kf.timeMs.toFloat() / totalDur).coerceIn(0f, 1f) * size.width
                                                        val fy = size.height - 2.5.dp.toPx()
                                                        val r = 2.8.dp.toPx()
                                                        drawPath(
                                                            path = androidx.compose.ui.graphics.Path().apply {
                                                                moveTo(fx, fy - r)
                                                                lineTo(fx + r, fy)
                                                                lineTo(fx, fy + r)
                                                                lineTo(fx - r, fy)
                                                                close()
                                                            },
                                                            color = ink
                                                        )
                                                    }
                                                }
                                            }
                                            val prefix = buildString {
                                                if (effT.keyframes.isNotEmpty()) append("◆${effT.keyframes.size} ")
                                                if (effT.crop.isCropped()) append("✂ ")
                                                if (effT.flipHorizontal || effT.flipVertical || effT.normalizedQuarterTurns() != 0) append("⇄ ")
                                                if (item.animation.isActive()) append("✦ ")
                                                if (item.reversed && item.type == OverlayType.VIDEO) append("REV ")
                                                if (item.videoEffect.isActive()) append("FX ")
                                                if (item.mask.isActive()) append("◐ ")
                                                if (item.chromaKey.isActive()) append("CK ")
                                                if (item.blendMode != BlendModeType.NORMAL) append("◈ ")
                                                if (item.type == OverlayType.TEXT) append("T ")
                                                if (item.type == OverlayType.PARTICLES) {
                                                    // A plain star: the old sparkle glyph read as a dot at this size.
                                                    append("★ ")
                                                    if (item.particles?.isTracked() == true) append("◎ ")
                                                    if (item.particles?.light?.enabled == true) append("LUZ ")
                                                }
                                            }
                                            // Badges in a quieter ink, so "★ ◎ LUZ" never reads as part of the name.
                                            Text(
                                                text = buildAnnotatedString {
                                                    withStyle(SpanStyle(color = ink.copy(alpha = 0.6f), fontWeight = FontWeight.SemiBold)) { append(prefix) }
                                                    append(item.displayName)
                                                },
                                                color = ink,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ExportRangeTimelineBand(controller) { msToDp(it) }

                    // Global Playhead Needle (spanning ruler + all tracks)
                    Box(
                        modifier = Modifier
                            .offset(x = msToDp(state.playheadMs) - 1.dp)
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(ZorinColors.TextPrimary)
                    )
                    Box(
                        modifier = Modifier
                            .offset(x = msToDp(state.playheadMs) - 7.dp, y = 0.dp)
                            .size(15.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(ZorinColors.TextPrimary)
                    )
                }
            }
        }
    }
}

private val AudioInk = Color(0xFF1C2A15)
private val TextClipInk = Color(0xFF2A1C00)
private val OverlayClipInk = Color(0xFF221A28)
private val ParticleClipInk = Color(0xFF0F2220)

@Composable
private fun TimelineActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    shortcut: String? = null,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (highlighted) ZorinColors.Signal.copy(alpha = 0.16f) else ZorinColors.BgCard)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(16.dp))
        CapsLabel(label, color = if (highlighted) ZorinColors.Signal else ZorinColors.TextPrimary, fontSize = 12.sp)
        if (shortcut != null) {
            Text(shortcut, color = ZorinColors.TextMuted, fontSize = 10.sp, fontFamily = TimecodeFamily)
        }
    }
}

@Composable
private fun TrackHeaderRow(
    title: String,
    accent: Color,
    height: Dp,
    visible: Boolean = true,
    onToggleVisibility: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(if (visible) accent else accent.copy(alpha = 0.35f)))
            CapsLabel(title, color = if (visible) ZorinColors.TextSecondary else ZorinColors.TextMuted)
        }
        if (onToggleVisibility != null) {
            Icon(
                imageVector = if (visible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = if (visible) "Ocultar trilha" else "Mostrar trilha",
                tint = if (visible) ZorinColors.TextSecondary else ZorinColors.TextMuted,
                modifier = Modifier.size(16.dp).clickable(onClick = onToggleVisibility)
            )
        }
    }
}

@Composable
private fun MiniBadge(text: String, bg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 1.dp)
    ) {
        Text(text, color = ZorinColors.OnSignal, fontSize = 8.sp, fontWeight = FontWeight.Bold)
    }
}
