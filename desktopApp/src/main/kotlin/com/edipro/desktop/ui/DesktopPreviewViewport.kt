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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.SelectionTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DesktopPreviewViewport(
    controller: DesktopEditorController,
    modifier: Modifier = Modifier
) {
    val state by controller.projectState.collectAsState()
    val activeTool by controller.activeTool.collectAsState()
    val relightUi by controller.relightState.collectAsState()
    val enhanceUi by controller.enhanceState.collectAsState()
    val renderer = remember { DesktopVideoExportEngine() }

    val totalDurationMs = state.totalDurationMs()
    val activeRelight = controller.resolveActiveRelightData(state)
    val activeVisualLocalMs = controller.resolveActiveVisualLocalMs(state)

    // Render WYSIWYG 540p frame asynchronously whenever visual state or playhead changes
    val previewKey = remember(
        state.playheadMs / 40L, // ~25 fps visual bucket keeps CPU light on Core i3
        state.aspectRatio,
        state.mainClips,
        state.overlayTracks,
        enhanceUi.compareOriginal
    ) {
        listOf(state.playheadMs / 40L, state.aspectRatio, state.mainClips, state.overlayTracks, enhanceUi.compareOriginal)
    }

    var currentFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(previewKey) {
        if (state.mainClips.isEmpty() && state.overlayTracks.all { it.items.isEmpty() }) {
            currentFrame = null
            return@LaunchedEffect
        }
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                renderer.renderPreviewFrame(
                    state = state,
                    timeMs = state.playheadMs,
                    longEdgePx = if (state.isPlaying) 420 else 560,
                    compareOriginalEnhance = enhanceUi.compareOriginal
                ).toComposeImageBitmap()
            }.getOrNull()
        }
        if (rendered != null) currentFrame = rendered
    }

    var viewportSize by remember { mutableStateOf(IntSize(1, 1)) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ZorinColors.BgDeep),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Video stage area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            val ar = state.aspectRatio.widthRatio.toFloat() / state.aspectRatio.heightRatio.toFloat()

            Box(
                modifier = Modifier
                    .aspectRatio(ar, matchHeightConstraintsFirst = ar < 1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black)
                    .border(1.dp, ZorinColors.Border, RoundedCornerShape(8.dp))
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(state.selection, viewportSize) {
                        detectDragGestures { change, dragAmount ->
                            val sel = state.selection
                            if (sel is SelectionTarget.OverlayItemTarget && activeTool != DesktopToolTab.RELIGHT) {
                                val item = state.selectedOverlayItem()?.second ?: return@detectDragGestures
                                change.consume()
                                val dx = (dragAmount.x / viewportSize.width.coerceAtLeast(1).toFloat()) * 2f
                                val dy = (dragAmount.y / viewportSize.height.coerceAtLeast(1).toFloat()) * 2f
                                controller.updateOverlayTransform(
                                    trackId = sel.trackId,
                                    itemId = sel.itemId,
                                    offsetX = item.offsetX + dx,
                                    offsetY = item.offsetY + dy
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (currentFrame != null) {
                    Image(
                        bitmap = currentFrame!!,
                        contentDescription = "Preview do Vídeo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .clickable { controller.openImportMediaDialog(asLayer = false) }
                            .padding(24.dp)
                    ) {
                        Icon(Icons.Default.VideoCall, null, tint = ZorinColors.AccentCyan, modifier = Modifier.size(48.dp))
                        Text("Clique para importar vídeo ou foto", color = ZorinColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Ou arraste arquivos MP4, PNG, MP3 ou .edipro.zip diretamente do Gerenciador de Arquivos",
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

                // Interactive draggable 3D Light Bulbs when Relight panel is open
                if (activeTool == DesktopToolTab.RELIGHT && relightUi.showLightHandlesOnPreview && activeRelight != null && activeRelight.enabled) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        for (light in activeRelight.lights) {
                            if (!light.enabled) continue
                            val pose = light.evaluateAt(activeVisualLocalMs)
                            val cx = pose.x * size.width
                            val cy = pose.y * size.height
                            val c = Color(light.colorArgb)
                            val isSel = light.id == (relightUi.selectedLightId ?: activeRelight.lights.firstOrNull()?.id)
                            drawCircle(c.copy(alpha = 0.22f), radius = if (isSel) 28f else 20f, center = Offset(cx, cy))
                            drawCircle(Color.White, radius = if (isSel) 11f else 8f, center = Offset(cx, cy))
                            drawCircle(c, radius = if (isSel) 8f else 6f, center = Offset(cx, cy))
                        }
                    }

                    // Transparent drag layer for bulbs
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(activeRelight.lights, viewportSize, activeVisualLocalMs) {
                                var draggedLightId: String? = null
                                detectDragGestures(
                                    onDragStart = { start ->
                                        val w = viewportSize.width.coerceAtLeast(1).toFloat()
                                        val h = viewportSize.height.coerceAtLeast(1).toFloat()
                                        val hit = activeRelight.lights.minByOrNull { l ->
                                            val p = l.evaluateAt(activeVisualLocalMs)
                                            val dx = p.x * w - start.x
                                            val dy = p.y * h - start.y
                                            dx * dx + dy * dy
                                        }
                                        if (hit != null) {
                                            draggedLightId = hit.id
                                            controller.selectRelightLight(hit.id)
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        val id = draggedLightId ?: return@detectDragGestures
                                        change.consume()
                                        val nx = (change.position.x / viewportSize.width.coerceAtLeast(1).toFloat()).coerceIn(0.02f, 0.98f)
                                        val ny = (change.position.y / viewportSize.height.coerceAtLeast(1).toFloat()).coerceIn(0.02f, 0.98f)
                                        controller.moveRelightLight(id, nx, ny)
                                    },
                                    onDragEnd = { draggedLightId = null }
                                )
                            }
                    )
                }
            }
        }

        // Transport Controls Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .background(ZorinColors.BgPanel)
                .border(1.dp, ZorinColors.Border)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Timecode
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = formatTimecode(state.playheadMs),
                    color = ZorinColors.AccentCyan,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "/ ${formatTimecode(totalDurationMs)}",
                    color = ZorinColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            // Center: Transport buttons
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = { controller.seekTo(0L) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.SkipPrevious, "Início", tint = ZorinColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { controller.stepFrame(-1) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ChevronLeft, "Quadro anterior (←)", tint = ZorinColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = { controller.togglePlayback() },
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(ZorinColors.AccentCyan)
                ) {
                    Icon(
                        if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        "Reproduzir/Pausar (Espaço)",
                        tint = Color.Black,
                        modifier = Modifier.size(22.dp)
                    )
                }
                IconButton(onClick = { controller.stepFrame(1) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ChevronRight, "Próximo quadro (→)", tint = ZorinColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { controller.seekTo(totalDurationMs) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.SkipNext, "Fim", tint = ZorinColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
            }

            // Right: Aspect Ratio & Resolution quick chips
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AspectRatioPreset.entries.forEach { preset ->
                    StudioChip(
                        label = preset.label,
                        selected = state.aspectRatio == preset,
                        onClick = { controller.setAspectRatio(preset) }
                    )
                }
                Spacer(Modifier.width(4.dp))
                var resMenu by remember { mutableStateOf(false) }
                Box {
                    StudioChip(
                        label = state.exportResolution.label,
                        selected = true,
                        accent = ZorinColors.AccentTeal,
                        onClick = { resMenu = true }
                    )
                    DropdownMenu(expanded = resMenu, onDismissRequest = { resMenu = false }) {
                        ExportResolution.entries.forEach { r ->
                            DropdownMenuItem(
                                text = { Text("${r.label} (${r.shortEdgePx}p)") },
                                onClick = { resMenu = false; controller.setExportResolution(r) }
                            )
                        }
                    }
                }
            }
        }
    }
}
