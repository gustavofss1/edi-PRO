package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.platform.DesktopAppVersion
import com.edipro.desktop.platform.SystemMemoryInspector
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.model.AiDownloadPackTier
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.SavedProjectSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO

@Composable
fun DesktopProjectsHomeScreen(controller: DesktopEditorController) {
    val projects by controller.savedProjects.collectAsState()
    val banner by controller.statusBanner.collectAsState()
    val updateState by controller.updateState.collectAsState()
    val bulkAiState by controller.bulkAiDownloadState.collectAsState()
    val memSnap = remember { SystemMemoryInspector.inspect() }

    var renameTarget by remember { mutableStateOf<SavedProjectSummary?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showNewDialog by remember { mutableStateOf(false) }
    var newProjName by remember { mutableStateOf("") }
    var newProjAspect by remember { mutableStateOf(AspectRatioPreset.LANDSCAPE_16_9) }
    var showBulkAiDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZorinColors.BgDeep)
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.linearGradient(listOf(ZorinColors.AccentCyan, ZorinColors.AccentBlue))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.MovieFilter, null, tint = Color.Black, modifier = Modifier.size(28.dp))
                }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("EdiPRO Studio", color = ZorinColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ZorinColors.AccentCyan.copy(alpha = 0.16f))
                                .border(1.dp, ZorinColors.AccentCyan.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Zorin OS Desktop", color = ZorinColors.AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ZorinColors.AccentTeal.copy(alpha = 0.16f))
                                .border(1.dp, ZorinColors.AccentTeal.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                .clickable(enabled = !updateState.isChecking && !updateState.isDownloading && !updateState.isInstalling) {
                                    controller.checkForUpdates(manual = true)
                                }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("v${DesktopAppVersion.current}", color = ZorinColors.AccentTeal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Icon(Icons.Default.Refresh, "Verificar atualização", tint = ZorinColors.AccentTeal, modifier = Modifier.size(13.dp))
                        }
                    }
                    Text(
                        "Editor de vídeo com 9 motores de IA offline (Hugging Face ONNX) • Compatível com EdiPRO Android",
                        color = ZorinColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }

            // Hardware status badges
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                HardwareBadge(
                    label = if (controller.isVaapiAvailable) "Intel VA-API Ativo" else "CPU libx264",
                    color = if (controller.isVaapiAvailable) ZorinColors.AccentEmerald else ZorinColors.AccentCyan
                )
                HardwareBadge(
                    label = if (controller.isFfmpegAvailable) "FFmpeg OK" else "Instale FFmpeg",
                    color = if (controller.isFfmpegAvailable) ZorinColors.AccentTeal else ZorinColors.AccentRed
                )
                HardwareBadge(
                    label = "RAM Livre: ${memSnap.availableMb} MB / ${memSnap.totalMb} MB",
                    color = if (memSnap.availableMb >= 2_500L) ZorinColors.TextSecondary else ZorinColors.AccentAmber
                )
            }
        }

        // Auto-Update Banner (when a newer Zorin OS `.deb` release is available)
        val availRelease = updateState.availableRelease
        if (availRelease != null && !updateState.dismissed) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ZorinColors.BgCard)
                    .border(1.2.dp, ZorinColors.AccentCyan.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Default.SystemUpdateAlt, null, tint = ZorinColors.AccentCyan, modifier = Modifier.size(24.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Nova atualização disponível: EdiPRO Studio v${availRelease.versionName}",
                        color = ZorinColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = updateState.errorMessage ?: updateState.statusText.ifBlank { "Baixe e instale automaticamente com 1 clique no Zorin OS." },
                        color = if (updateState.errorMessage != null) ZorinColors.AccentRed else ZorinColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    if (updateState.isDownloading || updateState.isInstalling) {
                        LinearProgressIndicator(
                            progress = { if (updateState.isInstalling) 1f else updateState.downloadProgress.coerceIn(0f, 1f) },
                            color = ZorinColors.AccentCyan,
                            trackColor = ZorinColors.BgDeep,
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp))
                        )
                    }
                }
                if (updateState.installSucceeded) {
                    Button(
                        onClick = { controller.relaunchAfterUpdate() },
                        colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentEmerald),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Reiniciar EdiPRO", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    }
                } else if (!updateState.isDownloading && !updateState.isInstalling) {
                    Button(
                        onClick = { controller.downloadAndInstallUpdate() },
                        colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Atualizar Agora", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    IconButton(onClick = { controller.dismissUpdateBanner() }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, "Dispensar", tint = ZorinColors.TextMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Action Hero Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    newProjName = "Projeto ${projects.size + 1}"
                    newProjAspect = AspectRatioPreset.LANDSCAPE_16_9
                    showNewDialog = true
                },
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.height(46.dp)
            ) {
                Icon(Icons.Default.AddCircleOutline, null, tint = Color.Black, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Novo Projeto", color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = { controller.createNewProject(aspectRatio = AspectRatioPreset.PORTRAIT_9_16) },
                border = BorderStroke(1.dp, ZorinColors.Border),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.height(46.dp)
            ) {
                Icon(Icons.Default.Smartphone, null, tint = ZorinColors.AccentTeal, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Novo Shorts / Reels (9:16)", color = ZorinColors.TextPrimary, fontSize = 13.sp)
            }

            OutlinedButton(
                onClick = { controller.importPortableProjectDialog() },
                border = BorderStroke(1.dp, ZorinColors.AccentPurple.copy(alpha = 0.65f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.height(46.dp)
            ) {
                Icon(Icons.Default.FileUpload, null, tint = ZorinColors.AccentPurple, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Importar do Celular (.edipro.zip)", color = ZorinColors.AccentPurple, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = { showBulkAiDialog = true },
                border = BorderStroke(1.dp, ZorinColors.AccentAmber.copy(alpha = 0.75f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.height(46.dp)
            ) {
                Icon(Icons.Default.AutoAwesome, null, tint = ZorinColors.AccentAmber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (bulkAiState.isDownloading) {
                        "Baixando IAs (${bulkAiState.completedCount}/${bulkAiState.totalCount})..."
                    } else {
                        "Baixar IAs Offline (${bulkAiState.readyAllCount}/${bulkAiState.totalAllCount})"
                    },
                    color = ZorinColors.AccentAmber,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(Modifier.weight(1f))

            banner?.let { msg ->
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(ZorinColors.BgElevated)
                        .border(1.dp, ZorinColors.AccentCyan.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(msg, color = ZorinColors.TextPrimary, fontSize = 12.sp)
                    Icon(
                        Icons.Default.Close, null, tint = ZorinColors.TextMuted,
                        modifier = Modifier.size(14.dp).clickable { controller.dismissBanner() }
                    )
                }
            }
        }

        // Projects Section
        Text(
            text = "Seus Projetos Salvos (${projects.size})",
            color = ZorinColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )

        if (projects.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ZorinColors.BgPanel)
                    .border(1.dp, ZorinColors.Border, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.VideoLibrary, null, tint = ZorinColors.TextMuted, modifier = Modifier.size(54.dp))
                    Text("Nenhum projeto criado ainda", color = ZorinColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Clique em 'Novo Projeto' ou arraste um arquivo .edipro.zip vindo do seu celular Android!",
                        color = ZorinColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 270.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxWidth().weight(1f)
            ) {
                items(projects, key = { it.projectId }) { proj ->
                    ProjectGridCard(
                        summary = proj,
                        onOpen = { controller.openProject(proj.projectId) },
                        onRename = {
                            renameTarget = proj
                            renameText = proj.projectName
                        },
                        onDuplicate = { controller.duplicateProject(proj.projectId) },
                        onExportPortable = { controller.exportPortableProject(proj.projectId) },
                        onDelete = { controller.deleteProject(proj.projectId) }
                    )
                }
            }
        }
    }

    if (showNewDialog) {
        AlertDialog(
            onDismissRequest = { showNewDialog = false },
            containerColor = ZorinColors.BgCard,
            title = { Text("Criar Novo Projeto", color = ZorinColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = newProjName,
                        onValueChange = { newProjName = it },
                        label = { Text("Nome do projeto") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Proporção inicial:", color = ZorinColors.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AspectRatioPreset.entries.forEach { preset ->
                            StudioChip(
                                label = preset.label,
                                selected = newProjAspect == preset,
                                onClick = { newProjAspect = preset }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNewDialog = false
                        controller.createNewProject(newProjName, newProjAspect)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan)
                ) {
                    Text("Criar e Abrir", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewDialog = false }) { Text("Cancelar") }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = ZorinColors.BgCard,
            title = { Text("Renomear Projeto", color = ZorinColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Novo nome") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        controller.renameProject(target.projectId, renameText)
                        renameTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan)
                ) {
                    Text("Salvar", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancelar") }
            }
        )
    }

    if (showBulkAiDialog) {
        AlertDialog(
            onDismissRequest = { showBulkAiDialog = false },
            containerColor = ZorinColors.BgCard,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.AutoAwesome, null, tint = ZorinColors.AccentAmber)
                    Text("Baixar IAs Offline (Hugging Face ONNX)", color = ZorinColors.TextPrimary, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(modifier = Modifier.widthIn(min = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Modelos prontos: Leves ${bulkAiState.readyLightCount}/${bulkAiState.totalLightCount} • Pesadas ${bulkAiState.readyHeavyCount}/${bulkAiState.totalHeavyCount} • Total ${bulkAiState.readyAllCount}/${bulkAiState.totalAllCount}",
                        color = ZorinColors.AccentCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (bulkAiState.isDownloading) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(ZorinColors.BgElevated)
                                .border(1.dp, ZorinColors.AccentAmber.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = bulkAiState.activeTier?.title ?: "Baixando IAs...",
                                color = ZorinColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = bulkAiState.currentModelName.ifBlank { bulkAiState.statusMessage },
                                color = ZorinColors.TextSecondary,
                                fontSize = 11.sp
                            )
                            LinearProgressIndicator(
                                progress = { bulkAiState.overallProgress.coerceIn(0f, 1f) },
                                color = ZorinColors.AccentAmber,
                                trackColor = ZorinColors.BgDeep,
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    text = "${bulkAiState.completedCount}/${bulkAiState.totalCount} modelos",
                                    color = ZorinColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = String.format(Locale("pt", "BR"), "%.1f / %.1f MB", bulkAiState.downloadedMb, bulkAiState.totalMb),
                                    color = ZorinColors.AccentCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    } else {
                        if (bulkAiState.statusMessage.isNotBlank()) {
                            Text(
                                text = bulkAiState.errorMessage ?: bulkAiState.statusMessage,
                                color = if (bulkAiState.errorMessage != null) ZorinColors.AccentRed else ZorinColors.AccentEmerald,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        AiDownloadPackTier.entries.forEach { tier ->
                            val accent = when (tier) {
                                AiDownloadPackTier.LIGHT -> ZorinColors.AccentTeal
                                AiDownloadPackTier.HEAVY -> ZorinColors.AccentPurple
                                AiDownloadPackTier.ALL -> ZorinColors.AccentCyan
                            }
                            val readyText = when (tier) {
                                AiDownloadPackTier.LIGHT -> "${bulkAiState.readyLightCount}/${bulkAiState.totalLightCount} prontas"
                                AiDownloadPackTier.HEAVY -> "${bulkAiState.readyHeavyCount}/${bulkAiState.totalHeavyCount} prontas"
                                AiDownloadPackTier.ALL -> "${bulkAiState.readyAllCount}/${bulkAiState.totalAllCount} prontas"
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ZorinColors.BgElevated)
                                    .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                    .clickable { controller.startBulkAiDownload(tier) }
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(tier.title, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    Text(readyText, color = ZorinColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Text(tier.subtitle, color = ZorinColors.TextSecondary, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (bulkAiState.isDownloading) {
                    OutlinedButton(
                        onClick = { controller.cancelBulkAiDownload() },
                        border = BorderStroke(1.dp, ZorinColors.AccentRed),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ZorinColors.AccentRed)
                    ) {
                        Text("Cancelar Download", fontWeight = FontWeight.Bold)
                    }
                } else {
                    TextButton(onClick = { showBulkAiDialog = false }) {
                        Text("Fechar", color = ZorinColors.TextPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        )
    }
}

@Composable
private fun HardwareBadge(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(ZorinColors.BgCard)
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(label, color = color, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProjectGridCard(
    summary: SavedProjectSummary,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onExportPortable: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val thumbBitmap by produceState<ImageBitmap?>(null, summary.coverThumbPath) {
        value = withContext(Dispatchers.IO) {
            val p = summary.coverThumbPath?.removePrefix("file://") ?: return@withContext null
            val f = File(p)
            if (!f.exists() || !f.isFile) return@withContext null
            runCatching { ImageIO.read(f)?.toComposeImageBitmap() }.getOrNull()
        }
    }
    val dateStr = remember(summary.updatedAtMs) {
        SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(summary.updatedAtMs))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.BgCard)
            .border(1.dp, ZorinColors.Border, RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(145.dp)
                .background(ZorinColors.BgDeep),
            contentAlignment = Alignment.Center
        ) {
            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap!!,
                    contentDescription = summary.projectName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.Movie, null, tint = ZorinColors.TextMuted, modifier = Modifier.size(42.dp))
            }

            // Aspect + Duration overlay badges
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(summary.aspectRatio.label, color = ZorinColors.AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(formatShortDuration(summary.durationMs), color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }

            Box(modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(28.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.65f))
                ) {
                    Icon(Icons.Default.MoreVert, "Opções", tint = Color.White, modifier = Modifier.size(16.dp))
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(text = { Text("Abrir") }, onClick = { menuExpanded = false; onOpen() })
                    DropdownMenuItem(text = { Text("Enviar p/ Celular (.edipro.zip)") }, onClick = { menuExpanded = false; onExportPortable() })
                    DropdownMenuItem(text = { Text("Renomear") }, onClick = { menuExpanded = false; onRename() })
                    DropdownMenuItem(text = { Text("Duplicar") }, onClick = { menuExpanded = false; onDuplicate() })
                    DropdownMenuItem(
                        text = { Text("Excluir", color = ZorinColors.AccentRed) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        }

        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                summary.projectName,
                color = ZorinColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${summary.clipCount} clipes • ${summary.exportResolution.label} • $dateStr",
                color = ZorinColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
