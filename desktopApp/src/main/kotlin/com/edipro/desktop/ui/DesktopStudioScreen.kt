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
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.ExportResolution
import java.io.File

@Composable
fun DesktopStudioScreen(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val activeTool by controller.activeTool.collectAsState()
    val canUndo by controller.canUndo.collectAsState()
    val canRedo by controller.canRedo.collectAsState()
    val banner by controller.statusBanner.collectAsState()
    val bannerUndo by controller.bannerOffersUndo.collectAsState()
    val exportState by controller.exportState.collectAsState()
    val isMediaBinVisible by controller.isMediaBinVisible.collectAsState()
    val mediaBinCount by controller.mediaBin.collectAsState()
    val updateState by controller.updateState.collectAsState()
    val kfStatus = controller.resolveUniversalKeyframeStatus(state)
    val dragCoordinator = remember { MediaDragCoordinator() }

    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf(state.projectName) }

    var lastToolByCategory by remember { mutableStateOf(mapOf<StudioToolCategory, DesktopToolTab>()) }
    LaunchedEffect(activeTool) {
        lastToolByCategory = lastToolByCategory + (StudioToolCategory.of(activeTool) to activeTool)
    }
    val activeCategory = StudioToolCategory.of(activeTool)

    Box(modifier = Modifier.fillMaxSize().background(ZorinColors.BgDeep)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Header: back · project · history · keyframe | status · format · phone · export
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HeaderSquareButton(Icons.Default.ArrowBack, "Voltar para projetos") { controller.returnToProjectsHome() }
                HeaderSquareButton(
                    Icons.Default.VideoLibrary,
                    if (isMediaBinVisible) "Ocultar biblioteca de mídias" else "Mostrar biblioteca de mídias",
                    active = isMediaBinVisible
                ) { controller.toggleMediaBinVisible() }

                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            renameText = state.projectName
                            showRenameDialog = true
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        state.projectName,
                        color = ZorinColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${state.aspectRatio.label} · ${state.exportResolution.label} · ${mediaBinCount.size} mídias",
                        color = ZorinColors.TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }

                HeaderSquareButton(Icons.Default.Undo, "Desfazer (Ctrl+Z)", enabled = canUndo, subtle = true) { controller.undo() }
                HeaderSquareButton(Icons.Default.Redo, "Refazer (Ctrl+Shift+Z)", enabled = canRedo, subtle = true) { controller.redo() }

                // Universal keyframe (◆)
                Row(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (kfStatus.supported && kfStatus.hasKeyframeHere) ZorinColors.Signal.copy(alpha = 0.16f)
                            else ZorinColors.BgPanel
                        )
                        .clickable(enabled = kfStatus.supported) { controller.toggleUniversalKeyframe() }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Diamond, null,
                        tint = when {
                            !kfStatus.supported -> ZorinColors.TextMuted
                            kfStatus.hasKeyframeHere -> ZorinColors.Signal
                            else -> ZorinColors.TextSecondary
                        },
                        modifier = Modifier.size(14.dp)
                    )
                    CapsLabel(
                        if (kfStatus.supported) "${kfStatus.label} · ${kfStatus.count}" else "Chave",
                        color = when {
                            !kfStatus.supported -> ZorinColors.TextMuted
                            kfStatus.hasKeyframeHere -> ZorinColors.Signal
                            else -> ZorinColors.TextPrimary
                        },
                        fontSize = 12.sp
                    )
                }

                Spacer(Modifier.weight(1f))

                banner?.let { msg ->
                    Row(
                        modifier = Modifier
                            .widthIn(max = 420.dp)
                            .height(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ZorinColors.BgPanel)
                            .padding(start = 14.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(ZorinColors.Signal))
                        Text(msg, color = ZorinColors.TextPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (bannerUndo) {
                            Text(
                                "Desfazer",
                                color = ZorinColors.Signal,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { controller.undoFromBanner() }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                        IconButton(onClick = { controller.dismissBanner() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, "Fechar aviso", tint = ZorinColors.TextMuted, modifier = Modifier.size(14.dp))
                        }
                    }
                }

                updateState.availableRelease?.let { rel ->
                    HeaderTextButton(
                        icon = Icons.Default.SystemUpdateAlt,
                        label = when {
                            updateState.installSucceeded -> "Reiniciar"
                            updateState.isDownloading -> "${(updateState.downloadProgress * 100f).toInt()}%"
                            updateState.isInstalling -> "Instalando"
                            else -> "Atualizar v${rel.versionName}"
                        },
                        enabled = !updateState.isDownloading && !updateState.isInstalling,
                        tint = ZorinColors.AccentAmber
                    ) {
                        if (updateState.installSucceeded) controller.relaunchAfterUpdate()
                        else controller.downloadAndInstallUpdate()
                    }
                }

                ProjectFormatMenu(controller = controller)

                HeaderTextButton(icon = Icons.Default.PhoneAndroid, label = "Enviar p/ celular") { controller.exportPortableProject() }

                Row(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ZorinColors.Signal)
                        .clickable { controller.startExportDialog() }
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CapsLabel("Exportar", color = ZorinColors.OnSignal, fontSize = 14.sp)
                    Icon(Icons.Default.FileDownload, null, tint = ZorinColors.OnSignal, modifier = Modifier.size(18.dp))
                }
            }

            // 2. Workspace: category rail | media bin | preview | inspector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .width(84.dp)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StudioToolCategory.entries.forEach { cat ->
                        val selected = cat == activeCategory
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(62.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (selected) ZorinColors.Signal else ZorinColors.BgPanel)
                                .clickable { controller.selectTool(lastToolByCategory[cat] ?: cat.tools.first()) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            val twoLines = '\n' in cat.railLabel
                            Icon(
                                cat.icon, null,
                                tint = if (selected) ZorinColors.OnSignal else ZorinColors.TextSecondary,
                                modifier = Modifier.size(if (twoLines) 20.dp else 22.dp)
                            )
                            Spacer(Modifier.height(if (twoLines) 3.dp else 5.dp))
                            if (twoLines) {
                                Text(
                                    text = cat.railLabel.uppercase(),
                                    color = if (selected) ZorinColors.OnSignal else ZorinColors.TextSecondary,
                                    fontSize = 10.sp,
                                    lineHeight = 11.sp,
                                    fontFamily = ArchivoCondensedFamily,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                CapsLabel(cat.railLabel, color = if (selected) ZorinColors.OnSignal else ZorinColors.TextSecondary, fontSize = 11.sp)
                            }
                        }
                    }
                }

                if (isMediaBinVisible) {
                    DesktopMediaBinPanel(
                        controller = controller,
                        dragCoordinator = dragCoordinator,
                        modifier = Modifier.width(264.dp).fillMaxHeight().clip(RoundedCornerShape(18.dp))
                    )
                }

                DesktopPreviewViewport(
                    controller = controller,
                    dragCoordinator = dragCoordinator,
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )

                DesktopInspectorPane(
                    controller = controller,
                    modifier = Modifier.width(332.dp)
                )
            }

            // 3. Timeline card
            DesktopTimeline(
                controller = controller,
                dragCoordinator = dragCoordinator,
                modifier = Modifier
                    .padding(12.dp)
                    .height(264.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(ZorinColors.BgPanel)
            )
        }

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
                    modifier = Modifier.fillMaxWidth().studioTextInput()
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
                    Text("Salvar", color = ZorinColors.OnSignal, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancelar") } }
        )
    }

    DesktopExportOptionsDialog(controller)

    // Export MP4 Progress / Result Modal
    if (exportState.isExporting || exportState.exportedFilePath != null || exportState.errorMessage != null) {
        AlertDialog(
            onDismissRequest = { if (!exportState.isExporting) controller.dismissExportDialog() },
            containerColor = ZorinColors.BgCard,
            title = {
                Text(
                    exportProgressTitle(controller, exportState),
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
                                fontFamily = TimecodeFamily,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        exportState.exportedFilePath != null -> {
                            ExportResultNote(controller, exportState)
                            Text("Salvo em:", color = ZorinColors.TextSecondary, fontSize = 12.sp)
                            Text(
                                exportState.exportedFilePath ?: "",
                                color = ZorinColors.AccentEmerald,
                                fontFamily = TimecodeFamily,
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
                            Text("Concluir", color = ZorinColors.OnSignal, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun HeaderSquareButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean = true,
    active: Boolean = false,
    subtle: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    active -> ZorinColors.BgElevated
                    subtle -> Color.Transparent
                    else -> ZorinColors.BgPanel
                }
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon, description,
            tint = when {
                !enabled -> ZorinColors.TextMuted.copy(alpha = 0.4f)
                active -> ZorinColors.TextPrimary
                else -> ZorinColors.TextSecondary
            },
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun HeaderTextButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color = ZorinColors.TextSecondary,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.BgPanel)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        CapsLabel(label, color = ZorinColors.TextPrimary, fontSize = 12.sp)
        trailing?.invoke()
    }
}

/** Aspect ratio and export resolution are project decisions, so they live in the header, not the transport bar. */
@Composable
private fun ProjectFormatMenu(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        HeaderTextButton(
            icon = Icons.Default.AspectRatio,
            label = "${state.aspectRatio.label} · ${state.exportResolution.label}",
            trailing = { Icon(Icons.Default.ExpandMore, null, tint = ZorinColors.TextMuted, modifier = Modifier.size(16.dp)) }
        ) { open = true }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.background(ZorinColors.BgCard)
        ) {
            CapsLabel("Proporção", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = ZorinColors.TextMuted)
            AspectRatioPreset.entries.forEach { preset ->
                DropdownMenuItem(
                    text = { Text(preset.label, color = ZorinColors.TextPrimary, fontWeight = if (preset == state.aspectRatio) FontWeight.Bold else FontWeight.Normal) },
                    trailingIcon = { if (preset == state.aspectRatio) Icon(Icons.Default.Check, null, tint = ZorinColors.Signal, modifier = Modifier.size(16.dp)) },
                    onClick = { controller.setAspectRatio(preset); open = false }
                )
            }
            HorizontalDivider(color = ZorinColors.Border, modifier = Modifier.padding(vertical = 4.dp))
            CapsLabel("Resolução de exportação", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = ZorinColors.TextMuted)
            ExportResolution.entries.forEach { res ->
                DropdownMenuItem(
                    text = { Text(res.label, color = ZorinColors.TextPrimary, fontWeight = if (res == state.exportResolution) FontWeight.Bold else FontWeight.Normal) },
                    trailingIcon = { if (res == state.exportResolution) Icon(Icons.Default.Check, null, tint = ZorinColors.Signal, modifier = Modifier.size(16.dp)) },
                    onClick = { controller.setExportResolution(res); open = false }
                )
            }
        }
    }
}
