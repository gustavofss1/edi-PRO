package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TrackReference
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.ui.theme.EdiColors
import java.io.File
import kotlin.math.roundToInt

/**
 * CapCut-style multi-track timeline:
 *  - Top row: Main Video/Photo Track with thumbnails + cut transition buttons + white "+" button
 *  - Audio row: Audio clips with waveform + "+ Adicionar áudio" button
 *  - Dynamic Layer rows ("Camada 1", "Camada 2", ...): each layer created by "Nova Camada"
 *    shows its own row with a dedicated "+" button to add Video, Photo, or Text on that line!
 *  - Keyframe volume curves & golden diamonds (◆) overlaid on clips & master lane
 */
@Composable
fun MultiTrackTimeline(
    state: ProjectState,
    onSeekTo: (Long) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectTarget: (SelectionTarget) -> Unit,
    onAddMainMediaClick: () -> Unit,
    onAddAudioClick: () -> Unit,
    onAddToLayerClick: (trackId: String) -> Unit,
    onToggleLayerVisibility: (trackId: String) -> Unit,
    onShiftItemStart: (SelectionTarget, Long) -> Unit,
    onTransitionCutClick: (clipIndex: Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val pxPerSec = state.zoomPxPerSec
    val dpPerSec = with(density) { pxPerSec.toDp() }
    val totalDurMs = state.totalDurationMs().coerceAtLeast(12_000L)
    val timelineSeconds = ((totalDurMs / 1000L) + 8L).toInt()
    val horizontalScroll = rememberScrollState()
    val verticalScroll = rememberScrollState()

    // Keep timeline scrolled to playhead during playback
    LaunchedEffect(state.playheadMs, state.isPlaying, pxPerSec) {
        if (state.isPlaying) {
            val targetPx = ((state.playheadMs / 1000f) * pxPerSec).roundToInt()
            horizontalScroll.scrollTo(targetPx.coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(EdiColors.BgSurface)
    ) {
        // Timecode + Zoom Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatTimecode(state.playheadMs),
                    color = EdiColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = " / ${formatTimecode(state.totalDurationMs())}",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                val masterPct = (state.masterVolume.evaluateGain(state.playheadMs) * 100).roundToInt()
                if (state.masterVolume.keyframes.isNotEmpty() || masterPct != 100) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(EdiColors.AccentAmber.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.VolumeUp,
                            contentDescription = null,
                            tint = EdiColors.AccentAmber,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "$masterPct%",
                            color = EdiColors.AccentAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }

                IconButton(
                    onClick = { onZoomChange(state.zoomPxPerSec - 16f) },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomOut,
                        contentDescription = "Menos zoom",
                        tint = EdiColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = { onZoomChange(state.zoomPxPerSec + 16f) },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomIn,
                        contentDescription = "Mais zoom",
                        tint = EdiColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Main Scrollable Timeline Canvas with Center White Playhead
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(EdiColors.BgTrack)
        ) {
            val halfViewportDp = maxWidth / 2
            val halfViewportPx = with(density) { halfViewportDp.toPx() }
            val contentWidthDp = dpPerSec * timelineSeconds

            // Sync manual horizontal scroll to playhead when paused
            LaunchedEffect(horizontalScroll.value) {
                if (!state.isPlaying && horizontalScroll.isScrollInProgress) {
                    val ms = ((horizontalScroll.value / pxPerSec) * 1000f).toLong().coerceAtLeast(0L)
                    onSeekTo(ms)
                }
            }

            // Track Rows
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalScroll)
                    .horizontalScroll(horizontalScroll)
                    .padding(bottom = 18.dp)
            ) {
                // 0. Ruler + Musical Beat Markers
                TimelineRuler(
                    totalSeconds = timelineSeconds,
                    dpPerSec = dpPerSec,
                    leadingPad = halfViewportDp,
                    trailingPad = halfViewportDp,
                    beatMarkersMs = state.beatMarkersMs,
                    onTapTimeMs = onSeekTo
                )

                // Optional Master Volume Envelope Row (visible when Volume tool is open or master has keyframes)
                if (state.activeTool == ActiveToolTab.VOLUME || state.masterVolume.keyframes.isNotEmpty()) {
                    MasterVolumeLaneRow(
                        automation = state.masterVolume,
                        totalDurMs = totalDurMs,
                        dpPerSec = dpPerSec,
                        leadingPad = halfViewportDp,
                        trailingPad = halfViewportDp,
                        contentWidthDp = contentWidthDp
                    )
                    Spacer(Modifier.height(4.dp))
                }

                // 1. MAIN TRACK (Top Track: Video / Photo principal + white "+" button)
                Box(
                    modifier = Modifier
                        .height(54.dp)
                        .width(halfViewportDp * 2 + contentWidthDp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (state.mainClips.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .offset(x = halfViewportDp)
                                .height(46.dp)
                                .width(170.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(EdiColors.BgCard)
                                .border(1.dp, EdiColors.AccentCyan.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                .clickable(onClick = onAddMainMediaClick)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = null,
                                    tint = EdiColors.AccentCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Vídeo ou Foto Principal",
                                    color = EdiColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    } else {
                        var cursorMs = 0L
                        val cutBoundaries = mutableListOf<Pair<Int, Long>>()
                        state.mainClips.forEachIndexed { idx, clip ->
                            val clipStartMs = cursorMs
                            val effDurMs = state.effectiveDurationMs(clip, clipStartMs)
                            val offsetDp = halfViewportDp + dpPerSec * (clipStartMs / 1000f)
                            val isSelected = (state.selection as? SelectionTarget.MainClipTarget)?.clipId == clip.id
                            MainTrackClipBlock(
                                clip = clip,
                                effectiveDurationMs = effDurMs,
                                dpPerSec = dpPerSec,
                                isSelected = isSelected,
                                onClick = { onSelectTarget(SelectionTarget.MainClipTarget(clip.id)) },
                                modifier = Modifier.offset(x = offsetDp)
                            )
                            cursorMs += effDurMs
                            if (idx < state.mainClips.lastIndex) {
                                cutBoundaries += idx to cursorMs
                            }
                        }

                        // CapCut-style square transition buttons on every cut between adjacent clips
                        cutBoundaries.forEach { (clipIdx, cutMs) ->
                            val trActive = state.mainClips[clipIdx].transitionOut?.isActive() == true
                            val cutX = halfViewportDp + dpPerSec * (cutMs / 1000f) - 12.dp
                            Box(
                                modifier = Modifier
                                    .offset(x = cutX)
                                    .size(24.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (trActive) EdiColors.AccentCyan else EdiColors.BgPanel)
                                    .border(
                                        width = if (trActive) 1.5.dp else 1.dp,
                                        color = if (trActive) Color.White else EdiColors.TextSecondary,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable { onTransitionCutClick(clipIdx) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CompareArrows,
                                    contentDescription = "Transição",
                                    tint = if (trActive) Color.Black else Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }

                        // Prominent white "+" button right after the last main clip (just like CapCut!)
                        val addOffsetDp = halfViewportDp + dpPerSec * (cursorMs / 1000f) + 6.dp
                        Box(
                            modifier = Modifier
                                .offset(x = addOffsetDp)
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White)
                                .clickable(onClick = onAddMainMediaClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Adicionar vídeo ou foto",
                                tint = Color.Black,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                // 2. AUDIO TRACK (+ Adicionar áudio)
                Box(
                    modifier = Modifier
                        .height(38.dp)
                        .width(halfViewportDp * 2 + contentWidthDp)
                ) {
                    val isAudioTrackSelected =
                        (state.selection as? SelectionTarget.TrackOnlyTarget)?.trackRef == TrackReference.AudioTrack

                    // "+ Adicionar áudio" bar
                    Row(
                        modifier = Modifier
                            .offset(x = halfViewportDp)
                            .height(32.dp)
                            .width(156.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(EdiColors.BgPanel)
                            .border(
                                width = if (isAudioTrackSelected) 1.dp else 0.5.dp,
                                color = if (isAudioTrackSelected) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(6.dp)
                            )
                            .clickable(onClick = onAddAudioClick)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            tint = EdiColors.AccentTeal,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = EdiColors.AccentTeal,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Adicionar áudio",
                            color = EdiColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }

                    // Placed audio clips
                    state.audioClips.forEach { audioClip ->
                        val isSel = (state.selection as? SelectionTarget.AudioClipTarget)?.clipId == audioClip.id
                        val offsetDp = halfViewportDp + dpPerSec * (audioClip.startMs / 1000f)
                        val widthDp = (dpPerSec * (audioClip.durationMs / 1000f)).coerceAtLeast(48.dp)
                        AudioClipBlock(
                            clip = audioClip,
                            widthDp = widthDp,
                            isSelected = isSel,
                            pxPerSec = pxPerSec,
                            onClick = { onSelectTarget(SelectionTarget.AudioClipTarget(audioClip.id)) },
                            onDragDeltaMs = { deltaMs ->
                                onShiftItemStart(
                                    SelectionTarget.AudioClipTarget(audioClip.id),
                                    (audioClip.startMs + deltaMs).coerceAtLeast(0L)
                                )
                            },
                            modifier = Modifier.offset(x = offsetDp)
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                // 3. DYNAMIC LAYER TRACKS ("Camada 1", "Camada 2", ...)
                // Each layer has its own dedicated row with a "+" button to add Video, Photo, or Text!
                state.overlayTracks.forEach { track ->
                    LayerTrackRow(
                        track = track,
                        selection = state.selection,
                        dpPerSec = dpPerSec,
                        pxPerSec = pxPerSec,
                        leadingPad = halfViewportDp,
                        contentWidthDp = contentWidthDp,
                        effectiveDurationOf = { state.effectiveDurationMs(it) },
                        onSelectTrack = {
                            onSelectTarget(SelectionTarget.TrackOnlyTarget(TrackReference.LayerTrack(track.id)))
                        },
                        onSelectItem = { itemId ->
                            onSelectTarget(SelectionTarget.OverlayItemTarget(track.id, itemId))
                        },
                        onAddToLayer = { onAddToLayerClick(track.id) },
                        onToggleVisibility = { onToggleLayerVisibility(track.id) },
                        onShiftItemStart = { itemId, newStart ->
                            onShiftItemStart(SelectionTarget.OverlayItemTarget(track.id, itemId), newStart)
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }

            // Fixed Left Track Label Gutter Overlay (stays visible while scrolling)
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 24.dp, start = 6.dp)
            ) {
                // Spacer if master lane active
                if (state.activeTool == ActiveToolTab.VOLUME || state.masterVolume.keyframes.isNotEmpty()) {
                    TrackIconPill(
                        icon = Icons.Default.VolumeUp,
                        tint = EdiColors.AccentAmber,
                        isSelected = false,
                        onClick = {}
                    )
                    Spacer(Modifier.height(10.dp))
                }
                TrackIconPill(
                    icon = Icons.Default.Videocam,
                    tint = EdiColors.AccentCyan,
                    isSelected = (state.selection as? SelectionTarget.TrackOnlyTarget)?.trackRef == TrackReference.MainTrack,
                    onClick = { onSelectTarget(SelectionTarget.TrackOnlyTarget(TrackReference.MainTrack)) }
                )
                Spacer(Modifier.height(22.dp))
                TrackIconPill(
                    icon = Icons.Default.MusicNote,
                    tint = EdiColors.AccentTeal,
                    isSelected = (state.selection as? SelectionTarget.TrackOnlyTarget)?.trackRef == TrackReference.AudioTrack,
                    onClick = { onSelectTarget(SelectionTarget.TrackOnlyTarget(TrackReference.AudioTrack)) }
                )
                Spacer(Modifier.height(12.dp))
                state.overlayTracks.forEach { track ->
                    val selectedTrack =
                        ((state.selection as? SelectionTarget.TrackOnlyTarget)?.trackRef as? TrackReference.LayerTrack)?.trackId == track.id
                    TrackIconPill(
                        icon = if (track.isVisible) Icons.Default.Layers else Icons.Default.VisibilityOff,
                        tint = if (track.isVisible) EdiColors.AccentPurple else EdiColors.TextMuted,
                        isSelected = selectedTrack,
                        onClick = { onSelectTarget(SelectionTarget.TrackOnlyTarget(TrackReference.LayerTrack(track.id))) }
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }

            // Central Vertical White Playhead Needle
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxHeight()
                    .width(2.dp)
                    .background(Color.White)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .size(width = 10.dp, height = 6.dp)
                    .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp))
                    .background(Color.White)
            )

            // Hidden reference to prevent unused warning
            if (halfViewportPx < 0f) Spacer(Modifier.size(0.dp))
        }
    }
}

@Composable
private fun TrackIconPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(EdiColors.BgPanel.copy(alpha = 0.92f))
            .border(
                width = if (isSelected) 1.2.dp else 0.5.dp,
                color = if (isSelected) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun TimelineRuler(
    totalSeconds: Int,
    dpPerSec: Dp,
    leadingPad: Dp,
    trailingPad: Dp,
    beatMarkersMs: List<Long>,
    onTapTimeMs: (Long) -> Unit
) {
    Box(
        modifier = Modifier
            .height(24.dp)
            .width(leadingPad + trailingPad + dpPerSec * (totalSeconds + 1))
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(start = leadingPad, end = trailingPad),
            verticalAlignment = Alignment.Bottom
        ) {
            for (sec in 0..totalSeconds) {
                Box(
                    modifier = Modifier
                        .width(dpPerSec)
                        .fillMaxHeight()
                        .clickable { onTapTimeMs(sec * 1000L) },
                    contentAlignment = Alignment.BottomStart
                ) {
                    if (sec % 2 == 0) {
                        Text(
                            text = formatTimecode(sec * 1000L),
                            color = EdiColors.TextMuted,
                            fontSize = 9.sp,
                            modifier = Modifier.padding(bottom = 5.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .padding(bottom = 7.dp)
                                .size(3.dp)
                                .clip(CircleShape)
                                .background(EdiColors.TextMuted.copy(alpha = 0.6f))
                        )
                    }
                }
            }
        }

        // Golden CapCut-style beat markers along the ruler (tap to jump playhead to exact beat)
        if (beatMarkersMs.isNotEmpty()) {
            val maxRulerMs = (totalSeconds + 1) * 1000L
            beatMarkersMs.forEach { beatMs ->
                if (beatMs in 0L..maxRulerMs) {
                    val xDp = leadingPad + dpPerSec * (beatMs / 1000f) - 4.dp
                    Box(
                        modifier = Modifier
                            .offset(x = xDp, y = 14.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(EdiColors.AccentAmber)
                            .border(1.dp, Color.Black.copy(alpha = 0.65f), CircleShape)
                            .clickable { onTapTimeMs(beatMs) }
                    )
                }
            }
        }
    }
}

@Composable
private fun MasterVolumeLaneRow(
    automation: VolumeAutomation,
    totalDurMs: Long,
    dpPerSec: Dp,
    leadingPad: Dp,
    trailingPad: Dp,
    contentWidthDp: Dp
) {
    val laneWidth = (dpPerSec * (totalDurMs / 1000f)).coerceAtLeast(160.dp)
    Box(
        modifier = Modifier
            .height(26.dp)
            .width(leadingPad * 2 + contentWidthDp)
            .padding(start = leadingPad, end = trailingPad)
    ) {
        Box(
            modifier = Modifier
                .width(laneWidth)
                .height(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(EdiColors.AccentAmber.copy(alpha = 0.10f))
                .border(0.5.dp, EdiColors.AccentAmber.copy(alpha = 0.4f), RoundedCornerShape(5.dp))
        ) {
            VolumeCurveMiniOverlay(
                automation = automation,
                durationMs = totalDurMs,
                lineColor = EdiColors.AccentAmber,
                modifier = Modifier.fillMaxSize()
            )
            Text(
                text = "Volume Geral (${automation.keyframes.size} chaves)",
                color = EdiColors.AccentAmber,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 6.dp, top = 2.dp)
            )
        }
    }
}

@Composable
private fun MainTrackClipBlock(
    clip: MainClip,
    effectiveDurationMs: Long,
    dpPerSec: Dp,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val widthDp = (dpPerSec * (effectiveDurationMs / 1000f) - 1.dp).coerceAtLeast(8.dp)
    Box(
        modifier = modifier
            .width(widthDp)
            .height(48.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0xFF1F242D))
            .border(
                width = if (isSelected) 2.dp else 0.8.dp,
                color = if (isSelected) Color.White else EdiColors.BorderSubtle,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
    ) {
        // Filmstrip thumbnails
        if (clip.thumbnailPaths.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxSize()) {
                clip.thumbnailPaths.forEach { path ->
                    val model: Any = if (path.startsWith("content://") || path.startsWith("file://")) path else File(path)
                    AsyncImage(
                        model = model,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }

        // Subtle dark scrim for legibility
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.25f))
        )

        // Volume keyframe curve & diamonds directly on the clip!
        if (clip.volumeAutomation.keyframes.isNotEmpty()) {
            VolumeCurveMiniOverlay(
                automation = clip.volumeAutomation,
                durationMs = effectiveDurationMs,
                lineColor = EdiColors.AccentAmber,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Transform keyframe diamonds along the bottom edge of MainClip bar
        if (clip.transform.keyframes.isNotEmpty()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val totalDur = effectiveDurationMs.coerceAtLeast(1L).toFloat()
                clip.transform.keyframes.forEach { kf ->
                    val fx = (kf.timeMs.toFloat() / totalDur).coerceIn(0f, 1f) * size.width
                    val fy = size.height - 4.dp.toPx()
                    val r = 3.5.dp.toPx()
                    drawPath(
                        path = Path().apply {
                            moveTo(fx, fy - r)
                            lineTo(fx + r, fy)
                            lineTo(fx, fy + r)
                            lineTo(fx - r, fy)
                            close()
                        },
                        color = EdiColors.AccentAmber
                    )
                }
            }
        }

        // Clip title + AI Voice badge
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 5.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (clip.transform.keyframes.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentAmber)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("◆${clip.transform.keyframes.size}", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.transform.crop.isCropped()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentTeal)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("✂", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.transform.flipHorizontal || clip.transform.flipVertical || clip.transform.normalizedQuarterTurns() != 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentAmber)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("⇄", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (!clip.enhancedAudioPath.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentCyan)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color.Black,
                            modifier = Modifier.size(9.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text("IA", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.voiceEffect != com.edipro.videoeditor.model.VoiceEffectType.NONE) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentAmber)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(clip.voiceEffect.label, color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.stems != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentPurple)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("4 Faixas", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.cutout != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentBlue)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("Fundo IA", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (!clip.speedAutomation.isIdentity()) {
                val speedLabel = if (clip.speedAutomation.keyframes.isNotEmpty()) {
                    "Curva ${clip.speedAutomation.keyframes.size}◆"
                } else {
                    String.format("%.2fx", clip.speedAutomation.baseSpeed)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentTeal)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(speedLabel, color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            clip.rifeFrames?.let { rife ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.White)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("RIFE ${rife.outputFps}fps", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            clip.relight?.takeIf { it.enabled }?.let { relight ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentAmber)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = if (relight.hasAiDepthMap) "Luz 3D" else "Luz",
                        color = Color.Black,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.chromaKey.isActive()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentTeal)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("CK", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.videoEffect.isActive()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentCyan)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("FX", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            if (clip.mask.isActive()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(EdiColors.AccentPurple)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("◐", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(3.dp))
            }
            Text(
                text = clip.displayName,
                color = Color.White,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AudioClipBlock(
    clip: AudioClip,
    widthDp: Dp,
    isSelected: Boolean,
    pxPerSec: Float,
    onClick: () -> Unit,
    onDragDeltaMs: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(widthDp)
            .height(34.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF0E3A36))
            .border(
                width = if (isSelected) 1.8.dp else 0.8.dp,
                color = if (isSelected) EdiColors.AccentTeal else EdiColors.AccentTeal.copy(alpha = 0.45f),
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
            .pointerInput(clip.id, pxPerSec) {
                detectHorizontalDragGestures { _, dragAmount ->
                    val deltaMs = ((dragAmount / pxPerSec) * 1000f).toLong()
                    if (deltaMs != 0L) onDragDeltaMs(deltaMs)
                }
            }
    ) {
        // Waveform bars
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 4.dp)) {
            val peaks = clip.waveformPeaks
            if (peaks.isNotEmpty()) {
                val barW = (size.width / peaks.size).coerceAtLeast(2f)
                peaks.forEachIndexed { idx, amp ->
                    val h = size.height * amp
                    val x = idx * barW
                    drawLine(
                        color = EdiColors.AccentTeal.copy(alpha = 0.55f),
                        start = Offset(x, size.height - h),
                        end = Offset(x, size.height),
                        strokeWidth = (barW * 0.6f).coerceAtLeast(1.5f)
                    )
                }
            }
        }

        if (clip.volumeAutomation.keyframes.isNotEmpty()) {
            VolumeCurveMiniOverlay(
                automation = clip.volumeAutomation,
                durationMs = clip.durationMs,
                lineColor = EdiColors.AccentAmber,
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = EdiColors.AccentTeal,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = clip.displayName,
                color = Color.White,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LayerTrackRow(
    track: OverlayTrack,
    selection: SelectionTarget,
    dpPerSec: Dp,
    pxPerSec: Float,
    leadingPad: Dp,
    contentWidthDp: Dp,
    effectiveDurationOf: (OverlayItem) -> Long,
    onSelectTrack: () -> Unit,
    onSelectItem: (itemId: String) -> Unit,
    onAddToLayer: () -> Unit,
    onToggleVisibility: () -> Unit,
    onShiftItemStart: (itemId: String, newStartMs: Long) -> Unit
) {
    val isTrackSelected =
        ((selection as? SelectionTarget.TrackOnlyTarget)?.trackRef as? TrackReference.LayerTrack)?.trackId == track.id

    // Place the per-layer "+" button right after the last item on that row (or at 0s if empty)
    val lastEndMs = track.items.maxOfOrNull { it.startMs + effectiveDurationOf(it) } ?: 0L
    val addButtonOffsetDp = leadingPad + dpPerSec * (lastEndMs / 1000f) + if (track.items.isNotEmpty()) 6.dp else 0.dp

    Box(
        modifier = Modifier
            .height(38.dp)
            .width(leadingPad * 2 + contentWidthDp)
            .background(
                if (isTrackSelected) EdiColors.AccentPurple.copy(alpha = 0.08f) else Color.Transparent
            )
            .clickable(onClick = onSelectTrack)
    ) {
        // Items on this layer row
        track.items.forEach { item ->
            val isItemSelected = (selection as? SelectionTarget.OverlayItemTarget)
                ?.let { it.trackId == track.id && it.itemId == item.id } == true
            val effDurMs = effectiveDurationOf(item)
            val offsetDp = leadingPad + dpPerSec * (item.startMs / 1000f)
            val widthDp = (dpPerSec * (effDurMs / 1000f) - 1.dp).coerceAtLeast(8.dp)

            val (bgColor, borderColor, icon) = when (item.type) {
                OverlayType.TEXT -> Triple(Color(0xFF311F4A), EdiColors.AccentPurple, Icons.Default.Title)
                OverlayType.IMAGE -> Triple(Color(0xFF19324A), EdiColors.AccentBlue, Icons.Default.Image)
                OverlayType.VIDEO -> Triple(Color(0xFF1A2D4D), EdiColors.AccentCyan, Icons.Default.Videocam)
                OverlayType.PARTICLES -> Triple(Color(0xFF3A2410), EdiColors.AccentAmber, Icons.Default.AutoAwesome)
            }

            Box(
                modifier = Modifier
                    .offset(x = offsetDp)
                    .width(widthDp)
                    .height(34.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(bgColor.copy(alpha = if (track.isVisible) 1f else 0.45f))
                    .border(
                        width = if (isItemSelected) 2.dp else 0.8.dp,
                        color = if (isItemSelected) Color.White else borderColor.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(6.dp)
                    )
                    .clickable { onSelectItem(item.id) }
                    .pointerInput(item.id, pxPerSec) {
                        detectHorizontalDragGestures { _, dragAmount ->
                            val deltaMs = ((dragAmount / pxPerSec) * 1000f).toLong()
                            if (deltaMs != 0L) onShiftItemStart(item.id, (item.startMs + deltaMs).coerceAtLeast(0L))
                        }
                    }
            ) {
                if (item.volumeAutomation.keyframes.isNotEmpty()) {
                    VolumeCurveMiniOverlay(
                        automation = item.volumeAutomation,
                        durationMs = effDurMs,
                        lineColor = EdiColors.AccentAmber,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                val effT = item.resolvedTransform()
                if (effT.keyframes.isNotEmpty()) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val totalDur = effDurMs.coerceAtLeast(1L).toFloat()
                        effT.keyframes.forEach { kf ->
                            val fx = (kf.timeMs.toFloat() / totalDur).coerceIn(0f, 1f) * size.width
                            val fy = size.height - 3.dp.toPx()
                            val r = 2.8.dp.toPx()
                            drawPath(
                                path = Path().apply {
                                    moveTo(fx, fy - r)
                                    lineTo(fx + r, fy)
                                    lineTo(fx, fy + r)
                                    lineTo(fx - r, fy)
                                    close()
                                },
                                color = EdiColors.AccentAmber
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = borderColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    val prefix = buildString {
                        if (effT.keyframes.isNotEmpty()) append("◆${effT.keyframes.size} ")
                        if (effT.crop.isCropped()) append("✂ ")
                        if (effT.flipHorizontal || effT.flipVertical || effT.normalizedQuarterTurns() != 0) append("⇄ ")
                        if (item.animation.isActive()) append("✦ ")
                        if (item.videoEffect.isActive()) append("FX ")
                        if (item.mask.isActive()) append("◐ ")
                        if (item.chromaKey.isActive()) append("CK ")
                        if (item.blendMode != com.edipro.videoeditor.model.BlendModeType.NORMAL) append("◈ ")
                    }
                    Text(
                        text = "$prefix${item.displayName}",
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Dedicated "+" button on EVERY Layer Row to add Video, Photo, or Text onto THIS line!
        Row(
            modifier = Modifier
                .offset(x = addButtonOffsetDp)
                .height(34.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(EdiColors.BgPanel)
                .border(1.dp, EdiColors.AccentPurple.copy(alpha = 0.65f), RoundedCornerShape(7.dp))
                .clickable(onClick = onAddToLayer)
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(EdiColors.AccentPurple),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Adicionar na ${track.name}",
                    tint = Color.Black,
                    modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (track.items.isEmpty()) "${track.name}: Vídeo, Foto ou Texto" else track.name,
                color = EdiColors.TextPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = if (track.isVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = "Alternar visibilidade",
                tint = EdiColors.TextMuted,
                modifier = Modifier
                    .size(13.dp)
                    .clickable(onClick = onToggleVisibility)
            )
        }
    }
}

@Composable
private fun VolumeCurveMiniOverlay(
    automation: VolumeAutomation,
    durationMs: Long,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (size.width <= 10f || size.height <= 10f) return@Canvas
        val dur = durationMs.coerceAtLeast(1L).toFloat()
        val steps = 28
        val path = Path()
        for (i in 0..steps) {
            val t = (dur * i / steps).toLong()
            val g = automation.evaluateGain(t) // 0..2
            val x = size.width * (i.toFloat() / steps)
            val y = size.height * (1f - (g / VolumeAutomation.MAX_GAIN).coerceIn(0f, 1f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path = path, color = lineColor.copy(alpha = 0.85f), style = Stroke(width = 2.2f))

        // Draw golden diamond for every keyframe
        val maxX = (size.width - 4f).coerceAtLeast(4f)
        val maxY = (size.height - 4f).coerceAtLeast(4f)
        automation.keyframes.forEach { kf ->
            val x = (size.width * (kf.timeMs / dur)).coerceIn(4f, maxX)
            val y = (size.height * (1f - (kf.gain / VolumeAutomation.MAX_GAIN).coerceIn(0f, 1f)))
                .coerceIn(4f, maxY)
            val r = 5.5f
            val diamond = Path().apply {
                moveTo(x, y - r)
                lineTo(x + r, y)
                lineTo(x, y + r)
                lineTo(x - r, y)
                close()
            }
            drawPath(diamond, color = lineColor)
        }
    }
}

fun formatTimecode(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSec = safeMs / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format("%02d:%02d", mins, secs)
}
