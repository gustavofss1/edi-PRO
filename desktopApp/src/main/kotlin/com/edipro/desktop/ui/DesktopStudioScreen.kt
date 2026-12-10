package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.desktop.state.MediaDragCoordinator
import java.io.File

@Composable
fun DesktopStudioScreen(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val activeTool by controller.activeTool.collectAsState()
    val canUndo by controller.canUndo.collectAsState()
    val canRedo by controller.canRedo.collectAsState()
    val banner by controller.statusBanner.collectAsState()
    val exportState by controller.exportState.collectAsState()
    val isMediaBinVisible by controller.isMediaBinVisible.collectAsState()
    val mediaBinCount by controller.mediaBin.collectAsState()
    val updateState by controller.updateState.collectAsState()
    val kfStatus = controller.resolveUniversalKeyframeStatus(state)
    val dragCoordinator = remember { MediaDragCoordinator() }

    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf(state.projectName) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ZorinColors.BgDeep)
        ) {
            // 1. Top Studio Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(ZorinColors.BgPanel)
                    .border(1.dp, ZorinColors.Border)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { controller.returnToProjectsHome() },
                    border = BorderStroke(1.dp, ZorinColors.Border),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.ArrowBack, null, tint = ZorinColors.TextPrimary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Projetos", color = ZorinColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                // Toggle Left Media Bin Sidebar
                OutlinedButton(
                    onClick = { controller.toggleMediaBinVisible() },
                    border = BorderStroke(1.dp, if (isMediaBinVisible) ZorinColors.AccentCyan else ZorinColors.Border),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(
                        Icons.Default.VideoLibrary,
                        null,
                        tint = if (isMediaBinVisible) ZorinColors.AccentCyan else ZorinColors.TextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "Mídias (${mediaBinCount.size})",
                        color = if (isMediaBinVisible) ZorinColors.AccentCyan else ZorinColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            renameText = state.projectName
                            showRenameDialog = true
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        state.projectName,
                        color = ZorinColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(Icons.Default.Edit, "Renomear", tint = ZorinColors.TextMuted, modifier = Modifier.size(13.dp))
                }

                VerticalDivider(modifier = Modifier.height(22.dp), color = ZorinColors.Border)

                // Undo / Redo + Universal Keyframe (◆)
                IconButton(onClick = { controller.undo() }, enabled = canUndo, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Undo, "Desfazer (Ctrl+Z)", tint = if (canUndo) ZorinColors.TextPrimary else ZorinColors.TextMuted, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { controller.redo() }, enabled = canRedo, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Redo, "Refazer (Ctrl+Shift+Z)", tint = if (canRedo) ZorinColors.TextPrimary else ZorinColors.TextMuted, modifier = Modifier.size(18.dp))
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            if (kfStatus.supported && kfStatus.hasKeyframeHere) ZorinColors.AccentAmber.copy(alpha = 0.24f)
                            else ZorinColors.BgElevated
                        )
                        .border(
                            1.dp,
                            if (kfStatus.supported) {
                                if (kfStatus.hasKeyframeHere) ZorinColors.AccentAmber else ZorinColors.AccentCyan.copy(alpha = 0.55f)
                            } else ZorinColors.Border,
                            RoundedCornerShape(7.dp)
                        )
                        .clickable { controller.toggleUniversalKeyframe() }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (kfStatus.supported) "◆ ${kfStatus.label} (${kfStatus.count})" else "◆ Chave",
                        color = if (kfStatus.supported) {
                            if (kfStatus.hasKeyframeHere) ZorinColors.AccentAmber else ZorinColors.AccentCyan
                        } else ZorinColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.weight(1f))

                // Live status banner pill
                banner?.let { msg ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(ZorinColors.BgElevated)
                            .border(1.dp, ZorinColors.AccentCyan.copy(alpha = 0.4f), RoundedCornerShape(7.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(msg, color = ZorinColors.TextPrimary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(
                            Icons.Default.Close, null, tint = ZorinColors.TextMuted,
                            modifier = Modifier.size(13.dp).clickable { controller.dismissBanner() }
                        )
                    }
                }

                updateState.availableRelease?.let { rel ->
                    OutlinedButton(
                        onClick = {
                            if (updateState.installSucceeded) controller.relaunchAfterUpdate()
                            else controller.downloadAndInstallUpdate()
                        },
                        enabled = !updateState.isDownloading && !updateState.isInstalling,
                        border = BorderStroke(1.dp, ZorinColors.AccentAmber.copy(alpha = 0.8f)),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.SystemUpdateAlt, null, tint = ZorinColors.AccentAmber, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when {
                                updateState.installSucceeded -> "Reiniciar"
                                updateState.isDownloading -> "${(updateState.downloadProgress * 100f).toInt()}%"
                                updateState.isInstalling -> "Instalando..."
                                else -> "Atualizar v${rel.versionName}"
                            },
                            color = ZorinColors.AccentAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                OutlinedButton(
                    onClick = { controller.exportPortableProject() },
                    border = BorderStroke(1.dp, ZorinColors.AccentPurple.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.PhoneAndroid, null, tint = ZorinColors.AccentPurple, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Celular (.zip)", color = ZorinColors.AccentPurple, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = { controller.startExportDialog() },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.MovieCreation, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Exportar MP4", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                }
            }

            // 2. Main Middle Studio Workspace (Tool Rail | Media Bin Sidebar | Preview | Inspector)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                // Left Vertical Tool Rail
                val railScroll = rememberScrollState()
                Column(
                    modifier = Modifier
                        .width(78.dp)
                        .fillMaxHeight()
                        .background(ZorinColors.BgPanel)
                        .border(1.dp, ZorinColors.Border)
                        .verticalScroll(railScroll)
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DesktopToolTab.entries.forEach { tab ->
                        val selected = activeTool == tab
                        val (icon, tint) = toolIconAndTint(tab)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) tint.copy(alpha = 0.20f) else Color.Transparent)
                                .border(
                                    width = if (selected) 1.dp else 0.dp,
                                    color = if (selected) tint else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { controller.selectTool(tab) }
                                .padding(vertical = 7.dp, horizontal = 3.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(icon, tab.label, tint = if (selected) tint else ZorinColors.TextSecondary, modifier = Modifier.size(18.dp))
                            Text(
                                text = tab.label,
                                color = if (selected) tint else ZorinColors.TextSecondary,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Collapsible Left Media Bin Sidebar (Load -> Multi-select -> Drag to Project)
                if (isMediaBinVisible) {
                    DesktopMediaBinPanel(
                        controller = controller,
                        dragCoordinator = dragCoordinator,
                        modifier = Modifier.width(248.dp)
                    )
                }

                // Center Preview Viewport + Zoom + Transport Bar
                DesktopPreviewViewport(
                    controller = controller,
                    dragCoordinator = dragCoordinator,
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )

                // Right Inspector Pane
                DesktopInspectorPane(
                    controller = controller,
                    modifier = Modifier.width(332.dp)
                )
            }

            // 3. Bottom Multi-Track Horizontal Timeline (with Media Bin Drop Zones)
            DesktopTimeline(
                controller = controller,
                dragCoordinator = dragCoordinator,
                modifier = Modifier.height(235.dp)
            )
        }

        // Floating Drag Preview Overlay (tracks cursor across Media Bin -> Preview / Timeline)
        MediaDragFloatingPreview(dragCoordinator = dragCoordinator)
    }

    // Project rename modal
    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = ZorinColors.BgCard,
            title = { Text("Renomear Projeto", color = ZorinColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        controller.renameCurrentProject(renameText)
                        showRenameDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan)
                ) {
                    Text("Salvar", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancelar") } }
        )
    }

    // Export MP4 Progress / Result Modal
    if (exportState.isExporting || exportState.exportedFilePath != null || exportState.errorMessage != null) {
        AlertDialog(
            onDismissRequest = { if (!exportState.isExporting) controller.dismissExportDialog() },
            containerColor = ZorinColors.BgCard,
            title = {
                Text(
                    when {
                        exportState.isExporting -> "Exportando Vídeo MP4..."
                        exportState.errorMessage != null -> "Erro na Exportação"
                        else -> "Vídeo Exportado!"
                    },
                    color = ZorinColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        exportState.isExporting -> {
                            Text(exportState.statusText, color = ZorinColors.TextSecondary, fontSize = 12.sp)
                            LinearProgressIndicator(
                                progress = { exportState.progress.coerceIn(0f, 1f) },
                                color = ZorinColors.AccentCyan,
                                trackColor = ZorinColors.BgDeep,
                                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                "${(exportState.progress * 100).toInt()}%",
                                color = ZorinColors.AccentCyan,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        exportState.exportedFilePath != null -> {
                            Text("Salvo em:", color = ZorinColors.TextSecondary, fontSize = 12.sp)
                            Text(
                                exportState.exportedFilePath ?: "",
                                color = ZorinColors.AccentEmerald,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            )
                        }
                        exportState.errorMessage != null -> {
                            Text(exportState.errorMessage ?: "", color = ZorinColors.AccentRed, fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                if (exportState.isExporting) {
                    OutlinedButton(onClick = { controller.cancelExport() }) {
                        Text("Cancelar Exportação", color = ZorinColors.AccentRed)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        exportState.exportedFilePath?.let { p ->
                            OutlinedButton(onClick = {
                                runCatching {
                                    val parent = File(p).parentFile ?: File(p)
                                    ProcessBuilder("xdg-open", parent.absolutePath).start()
                                }
                            }) {
                                Text("Abrir Pasta", color = ZorinColors.AccentCyan)
                            }
                        }
                        Button(
                            onClick = { controller.dismissExportDialog() },
                            colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan)
                        ) {
                            Text("Concluir", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        )
    }
}

private fun toolIconAndTint(tab: DesktopToolTab): Pair<ImageVector, Color> = when (tab) {
    DesktopToolTab.MEDIA -> Icons.Default.PermMedia to ZorinColors.AccentCyan
    DesktopToolTab.EDIT -> Icons.Default.ContentCut to ZorinColors.AccentCyan
    DesktopToolTab.TRANSFORM -> Icons.Default.OpenWith to ZorinColors.AccentAmber
    DesktopToolTab.CANVAS_BG -> Icons.Default.Wallpaper to ZorinColors.AccentTeal
    DesktopToolTab.TRANSITION -> Icons.Default.CompareArrows to ZorinColors.AccentCyan
    DesktopToolTab.TEXT -> Icons.Default.Title to ZorinColors.AccentAmber
    DesktopToolTab.ANIMATION -> Icons.Default.Animation to ZorinColors.AccentPink
    DesktopToolTab.EFFECTS -> Icons.Default.Flare to ZorinColors.AccentCyan
    DesktopToolTab.MASK -> Icons.Default.Vignette to ZorinColors.AccentPurple
    DesktopToolTab.BLEND -> Icons.Default.Tonality to ZorinColors.AccentAmber
    DesktopToolTab.CHROMA_KEY -> Icons.Default.Colorize to ZorinColors.AccentEmerald
    DesktopToolTab.VOLUME -> Icons.Default.VolumeUp to ZorinColors.AccentEmerald
    DesktopToolTab.SPEED -> Icons.Default.Speed to ZorinColors.AccentTeal
    DesktopToolTab.FPS_BOOST -> Icons.Default.SlowMotionVideo to ZorinColors.AccentCyan
    DesktopToolTab.VOICE_FX -> Icons.Default.GraphicEq to ZorinColors.AccentPurple
    DesktopToolTab.VOICE_AI -> Icons.Default.RecordVoiceOver to ZorinColors.AccentCyan
    DesktopToolTab.STEMS -> Icons.Default.Equalizer to ZorinColors.AccentEmerald
    DesktopToolTab.CUTOUT -> Icons.Default.PersonRemove to ZorinColors.AccentPink
    DesktopToolTab.RELIGHT -> Icons.Default.WbIncandescent to ZorinColors.AccentAmber
    DesktopToolTab.CAPTIONS -> Icons.Default.ClosedCaption to ZorinColors.AccentCyan
    DesktopToolTab.SMART_CUT -> Icons.Default.AutoFixHigh to ZorinColors.AccentAmber
    DesktopToolTab.ENHANCE -> Icons.Default.AutoAwesome to ZorinColors.AccentEmerald
    DesktopToolTab.REFRAME -> Icons.Default.CenterFocusStrong to ZorinColors.AccentCyan
}
