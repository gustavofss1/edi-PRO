package com.edipro.videoeditor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.edipro.videoeditor.BuildConfig
import com.edipro.videoeditor.model.AiDownloadPackTier
import com.edipro.videoeditor.model.BulkAiDownloadState
import com.edipro.videoeditor.model.SavedProjectSummary
import com.edipro.videoeditor.ui.components.formatTimecode
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.update.AndroidUpdateUiState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProjectsHomeScreen(
    projects: List<SavedProjectSummary>,
    updateState: AndroidUpdateUiState = AndroidUpdateUiState(),
    bulkAiState: BulkAiDownloadState = BulkAiDownloadState(),
    onStartBulkAiDownload: (AiDownloadPackTier) -> Unit = {},
    onCancelBulkAiDownload: () -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onDismissUpdate: () -> Unit = {},
    onCreateNewProject: () -> Unit,
    onImportProjectBundle: () -> Unit = {},
    onExportProjectBundle: (SavedProjectSummary) -> Unit = {},
    onOpenProject: (String) -> Unit,
    onRenameProject: (String, String) -> Unit,
    onDuplicateProject: (String) -> Unit,
    onDeleteProject: (String) -> Unit
) {
    var projectPendingRename by remember { mutableStateOf<SavedProjectSummary?>(null) }
    var renameText by remember { mutableStateOf("") }
    var projectPendingDelete by remember { mutableStateOf<SavedProjectSummary?>(null) }
    var showBulkAiDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EdiColors.BgCanvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        // 1. Studio Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Edi",
                    color = EdiColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "PRO",
                    color = EdiColors.AccentCyan,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(EdiColors.AccentCyan.copy(alpha = 0.14f))
                        .border(0.7.dp, EdiColors.AccentCyan.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "STUDIO",
                        color = EdiColors.AccentCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(EdiColors.AccentTeal.copy(alpha = 0.16f))
                        .border(0.7.dp, EdiColors.AccentTeal.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                        .clickable(enabled = !updateState.isChecking && !updateState.isDownloading, onClick = onCheckForUpdates)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        color = EdiColors.AccentTeal,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(3.dp))
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Verificar atualização",
                        tint = EdiColors.AccentTeal,
                        modifier = Modifier.size(11.dp)
                    )
                }
            }
            Text(
                text = "${projects.size} ${if (projects.size == 1) "projeto" else "projetos"}",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        // 1B. In-App Auto-Update Banner (when a newer GitHub Release APK is available)
        val availRelease = updateState.availableRelease
        if (availRelease != null && !updateState.dismissed) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(EdiColors.BgPanel)
                    .border(1.dp, EdiColors.AccentCyan.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = null,
                            tint = EdiColors.AccentCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Atualização disponível: v${availRelease.versionName}",
                                color = EdiColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = updateState.errorMessage ?: updateState.statusText.ifBlank { "Toque para baixar e instalar automaticamente" },
                                color = if (updateState.errorMessage != null) EdiColors.AccentRed else EdiColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (!updateState.isDownloading) {
                        IconButton(onClick = onDismissUpdate, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dispensar", tint = EdiColors.TextMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                if (updateState.isDownloading) {
                    LinearProgressIndicator(
                        progress = { updateState.downloadProgress.coerceIn(0f, 1f) },
                        color = EdiColors.AccentCyan,
                        trackColor = EdiColors.BgCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                } else {
                    Button(
                        onClick = onInstallUpdate,
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) {
                        Text(
                            text = if (updateState.downloadedApkPath != null) "Instalar v${availRelease.versionName}" else "Atualizar Agora",
                            color = Color.Black,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }

        // 2. CapCut-style Hero "+ Novo Projeto" Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            EdiColors.AccentCyan,
                            Color(0xFF00B8D4)
                        )
                    )
                )
                .clickable(onClick = onCreateNewProject)
                .padding(horizontal = 18.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Novo Projeto",
                        tint = Color.Black,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = "Novo Projeto",
                        color = Color.Black,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "Vídeo, áudio, camadas, textos e IA offline",
                        color = Color.Black.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 2B. Full-width secondary action: Importar Projeto do PC (.edipro.zip)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(EdiColors.BgPanel)
                .border(0.9.dp, EdiColors.AccentTeal.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                .clickable(onClick = onImportProjectBundle)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.FileDownload,
                contentDescription = "Importar Projeto do PC (.edipro.zip)",
                tint = EdiColors.AccentTeal,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Importar Projeto do PC (.edipro.zip)",
                color = EdiColors.AccentTeal,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(8.dp))

        // 2C. Full-width action: Baixar IAs Offline (Leves / Pesadas / Todas)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(EdiColors.BgPanel)
                .border(0.9.dp, EdiColors.AccentPurple.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .clickable { showBulkAiDialog = true }
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = "Baixar IAs Offline",
                    tint = EdiColors.AccentPurple,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (bulkAiState.isDownloading) {
                        "Baixando IAs (${bulkAiState.completedCount}/${bulkAiState.totalCount})..."
                    } else {
                        "Baixar IAs Offline (${bulkAiState.readyAllCount}/${bulkAiState.totalAllCount})"
                    },
                    color = EdiColors.AccentPurple,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (bulkAiState.isDownloading) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { bulkAiState.overallProgress.coerceIn(0f, 1f) },
                    color = EdiColors.AccentPurple,
                    trackColor = EdiColors.BgCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = bulkAiState.currentModelName.ifBlank { bulkAiState.statusMessage },
                    color = EdiColors.TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // 3. Saved Projects Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Projetos Salvos",
                color = EdiColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Salvamento automático",
                color = EdiColors.TextSecondary,
                fontSize = 11.sp
            )
        }

        Spacer(Modifier.height(10.dp))

        // 4. Saved Projects List (or Empty State)
        if (projects.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(EdiColors.BgPanel)
                        .border(0.8.dp, EdiColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = EdiColors.TextMuted,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = "Nenhum projeto salvo ainda",
                        color = EdiColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Toque em \"Novo Projeto\" acima para começar. Suas edições são salvas automaticamente aqui.",
                        color = EdiColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(projects, key = { it.projectId }) { project ->
                    SavedProjectCard(
                        project = project,
                        onOpen = { onOpenProject(project.projectId) },
                        onExportBundleClick = { onExportProjectBundle(project) },
                        onRenameClick = {
                            projectPendingRename = project
                            renameText = project.projectName
                        },
                        onDuplicateClick = { onDuplicateProject(project.projectId) },
                        onDeleteClick = { projectPendingDelete = project }
                    )
                }
            }
        }
    }

    // Rename Dialog
    projectPendingRename?.let { target ->
        AlertDialog(
            onDismissRequest = { projectPendingRename = null },
            containerColor = EdiColors.BgPanel,
            title = { Text("Renomear Projeto", color = EdiColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("Nome do projeto") },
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
                        onRenameProject(target.projectId, renameText)
                        projectPendingRename = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan)
                ) {
                    Text("Salvar", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { projectPendingRename = null }) {
                    Text("Cancelar", color = EdiColors.TextSecondary)
                }
            }
        )
    }

    // Delete Confirmation Dialog
    projectPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { projectPendingDelete = null },
            containerColor = EdiColors.BgPanel,
            title = { Text("Excluir Projeto?", color = EdiColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Deseja remover \"${target.projectName}\" da lista de projetos salvos? Os vídeos originais da sua galeria não serão apagados.",
                    color = EdiColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProject(target.projectId)
                        projectPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentRed)
                ) {
                    Text("Excluir", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { projectPendingDelete = null }) {
                    Text("Cancelar", color = EdiColors.TextSecondary)
                }
            }
        )
    }

    if (showBulkAiDialog) {
        AlertDialog(
            onDismissRequest = { showBulkAiDialog = false },
            containerColor = EdiColors.BgPanel,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = EdiColors.AccentPurple)
                    Text("Baixar IAs Offline", color = EdiColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Prontas: Leves ${bulkAiState.readyLightCount}/${bulkAiState.totalLightCount} • Pesadas ${bulkAiState.readyHeavyCount}/${bulkAiState.totalHeavyCount} • Total ${bulkAiState.readyAllCount}/${bulkAiState.totalAllCount}",
                        color = EdiColors.AccentCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (bulkAiState.isDownloading) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(EdiColors.BgCard)
                                .border(0.8.dp, EdiColors.AccentPurple.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = bulkAiState.activeTier?.title ?: "Baixando IAs...",
                                color = EdiColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = bulkAiState.currentModelName.ifBlank { bulkAiState.statusMessage },
                                color = EdiColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            LinearProgressIndicator(
                                progress = { bulkAiState.overallProgress.coerceIn(0f, 1f) },
                                color = EdiColors.AccentPurple,
                                trackColor = EdiColors.BgCanvas,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "${bulkAiState.completedCount}/${bulkAiState.totalCount} modelos",
                                    color = EdiColors.TextSecondary,
                                    fontSize = 10.sp
                                )
                                Text(
                                    text = String.format(Locale("pt", "BR"), "%.1f / %.1f MB", bulkAiState.downloadedMb, bulkAiState.totalMb),
                                    color = EdiColors.AccentCyan,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    } else {
                        if (bulkAiState.statusMessage.isNotBlank()) {
                            Text(
                                text = bulkAiState.errorMessage ?: bulkAiState.statusMessage,
                                color = if (bulkAiState.errorMessage != null) EdiColors.AccentRed else EdiColors.AccentTeal,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        AiDownloadPackTier.entries.forEach { tier ->
                            val isAll = tier == AiDownloadPackTier.ALL
                            val isLight = tier == AiDownloadPackTier.LIGHT
                            val accent = when {
                                isAll -> EdiColors.AccentCyan
                                isLight -> EdiColors.AccentTeal
                                else -> EdiColors.AccentPurple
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
                                    .background(EdiColors.BgCard)
                                    .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                    .clickable { onStartBulkAiDownload(tier) }
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(tier.title, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    Text(readyText, color = EdiColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Text(tier.subtitle, color = EdiColors.TextSecondary, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (bulkAiState.isDownloading) {
                    OutlinedButton(
                        onClick = onCancelBulkAiDownload,
                        border = BorderStroke(1.dp, EdiColors.AccentRed),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = EdiColors.AccentRed)
                    ) {
                        Text("Cancelar Download", fontWeight = FontWeight.Bold)
                    }
                } else {
                    TextButton(onClick = { showBulkAiDialog = false }) {
                        Text("Fechar", color = EdiColors.TextPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        )
    }
}

@Composable
private fun SavedProjectCard(
    project: SavedProjectSummary,
    onOpen: () -> Unit,
    onExportBundleClick: () -> Unit,
    onRenameClick: () -> Unit,
    onDuplicateClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(EdiColors.BgPanel)
            .border(0.8.dp, EdiColors.BorderSubtle, RoundedCornerShape(13.dp))
            .clickable(onClick = onOpen)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail box with duration badge
        Box(
            modifier = Modifier
                .width(86.dp)
                .height(64.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(EdiColors.BgCard),
            contentAlignment = Alignment.Center
        ) {
            val cover = project.coverThumbPath
            if (!cover.isNullOrBlank()) {
                val model: Any = if (cover.startsWith("/")) File(cover) else cover
                AsyncImage(
                    model = model,
                    contentDescription = project.projectName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Movie,
                    contentDescription = null,
                    tint = EdiColors.TextMuted,
                    modifier = Modifier.size(28.dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.75f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = formatTimecode(project.durationMs),
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        // Info
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = project.projectName,
                color = EdiColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${project.aspectRatio.label} • ${project.exportResolution.label} • ${project.clipCount} ${if (project.clipCount == 1) "item" else "itens"}",
                color = EdiColors.AccentCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Atualizado em ${formatProjectDate(project.updatedAtMs)}",
                color = EdiColors.TextSecondary,
                fontSize = 10.sp,
                maxLines = 1
            )
        }

        // Actions Menu
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Opções",
                    tint = EdiColors.TextSecondary
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.background(EdiColors.BgCard)
            ) {
                DropdownMenuItem(
                    text = { Text("Enviar p/ PC (.edipro.zip)", color = EdiColors.AccentTeal, fontWeight = FontWeight.Bold) },
                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, tint = EdiColors.AccentTeal, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        menuExpanded = false
                        onExportBundleClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Renomear", color = EdiColors.TextPrimary) },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = EdiColors.AccentCyan, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        menuExpanded = false
                        onRenameClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Duplicar", color = EdiColors.TextPrimary) },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, tint = EdiColors.TextPrimary, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        menuExpanded = false
                        onDuplicateClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Excluir", color = EdiColors.AccentRed) },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = EdiColors.AccentRed, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        menuExpanded = false
                        onDeleteClick()
                    }
                )
            }
        }
    }
}

private fun formatProjectDate(epochMs: Long): String {
    val fmt = SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale("pt", "BR"))
    return fmt.format(Date(epochMs))
}
