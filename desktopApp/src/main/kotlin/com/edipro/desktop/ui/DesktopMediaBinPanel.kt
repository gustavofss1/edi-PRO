package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/**
 * Left Studio Media Bin Sidebar:
 * - Load multiple videos, photos, and audios at once (native Zorin multi-select or Nautilus drag-and-drop)
 * - Keeps all loaded media organized with thumbnails & filters
 * - Supports multi-selection inside the bin
 * - Drag 1 or multiple selected items straight onto the Preview or any Timeline track
 */
@Composable
fun DesktopMediaBinPanel(
    controller: DesktopEditorController,
    dragCoordinator: MediaDragCoordinator,
    modifier: Modifier = Modifier
) {
    val allItems by controller.mediaBin.collectAsState()
    val selectedIds by controller.selectedMediaBinIds.collectAsState()
    val activeFilter by controller.mediaBinFilter.collectAsState()

    val filteredItems = remember(allItems, activeFilter) {
        allItems.filter { item ->
            when (activeFilter) {
                MediaBinFilter.ALL -> true
                MediaBinFilter.VIDEO -> item.kind == DesktopMediaBinKind.VIDEO
                MediaBinFilter.IMAGE -> item.kind == DesktopMediaBinKind.IMAGE
                MediaBinFilter.AUDIO -> item.kind == DesktopMediaBinKind.AUDIO
            }
        }
    }

    val selectedItems = remember(allItems, selectedIds) {
        allItems.filter { it.id in selectedIds }
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(ZorinColors.BgPanel)
            .border(1.dp, ZorinColors.Border)
    ) {
        // 1. Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZorinColors.BgCard)
                .border(0.5.dp, ZorinColors.Border)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.VideoLibrary, null, tint = ZorinColors.AccentCyan, modifier = Modifier.size(16.dp))
                Text(
                    "Mídias (${allItems.size})",
                    color = ZorinColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(
                    onClick = { controller.openImportToMediaBinDialog() },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp)
                ) {
                    Icon(Icons.Default.Add, null, tint = Color.Black, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Carregar", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                }
                IconButton(
                    onClick = { controller.toggleMediaBinVisible() },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(Icons.Default.ChevronLeft, "Recolher aba de mídias", tint = ZorinColors.TextMuted, modifier = Modifier.size(16.dp))
                }
            }
        }

        // 2. Filter Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MediaBinFilter.entries.forEach { f ->
                val sel = activeFilter == f
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) ZorinColors.AccentCyan.copy(alpha = 0.2f) else ZorinColors.BgElevated)
                        .border(
                            0.8.dp,
                            if (sel) ZorinColors.AccentCyan else ZorinColors.Border,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable { controller.setMediaBinFilter(f) }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        f.label,
                        color = if (sel) ZorinColors.AccentCyan else ZorinColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }

        // 3. Selection helper bar when there are items
        if (filteredItems.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (selectedIds.isEmpty()) "Arraste ou marque vários" else "${selectedIds.size} selecionada(s)",
                    color = if (selectedIds.isEmpty()) ZorinColors.TextMuted else ZorinColors.AccentCyan,
                    fontSize = 10.sp,
                    fontWeight = if (selectedIds.isEmpty()) FontWeight.Normal else FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (selectedIds.size == filteredItems.size) "Limpar" else "Todas",
                        color = ZorinColors.AccentCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            if (selectedIds.size == filteredItems.size) controller.clearMediaBinSelection()
                            else controller.selectAllVisibleMediaBin()
                        }
                    )
                }
            }
        }

        // 4. Media Grid or Empty State
        if (filteredItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ZorinColors.BgDeep.copy(alpha = 0.6f))
                    .border(1.dp, ZorinColors.Border, RoundedCornerShape(10.dp))
                    .clickable { controller.openImportToMediaBinDialog() },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    Icon(Icons.Default.CloudUpload, null, tint = ZorinColors.AccentCyan, modifier = Modifier.size(34.dp))
                    Text(
                        if (allItems.isEmpty()) "Carregue suas mídias aqui" else "Nenhuma mídia neste filtro",
                        color = ZorinColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        "Clique para escolher 1 ou vários vídeos, fotos e áudios (ou arraste do Gerenciador de Arquivos). Depois arraste daqui para o projeto!",
                        color = ZorinColors.TextSecondary,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 14.sp
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                items(filteredItems, key = { it.id }) { item ->
                    val isSelected = item.id in selectedIds
                    MediaBinCard(
                        item = item,
                        isSelected = isSelected,
                        onToggleSelect = { controller.toggleMediaBinSelection(item.id, additive = true) },
                        onQuickAdd = {
                            val zone = if (item.kind == DesktopMediaBinKind.AUDIO) MediaDropZoneKind.AUDIO_TRACK else MediaDropZoneKind.MAIN_TRACK
                            controller.addMediaBinItemsToProject(listOf(item), zone)
                        },
                        onDragStart = { rootPos ->
                            val bundle = if (isSelected && selectedItems.isNotEmpty()) selectedItems else listOf(item)
                            dragCoordinator.startDrag(bundle, rootPos)
                        },
                        onDragMove = { rootPos ->
                            dragCoordinator.updateDrag(rootPos)
                        },
                        onDragEnd = {
                            dragCoordinator.finishDrag { droppedItems, target, dropTimeMs ->
                                controller.addMediaBinItemsToProject(
                                    items = droppedItems,
                                    zone = target.kind,
                                    overlayTrackId = target.overlayTrackId,
                                    dropTimeMs = dropTimeMs
                                )
                            }
                        },
                        onDragCancel = { dragCoordinator.cancelDrag() }
                    )
                }
            }
        }

        // 5. Batch Action Footer when 1+ items are selected
        if (selectedItems.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZorinColors.BgCard)
                    .border(1.dp, ZorinColors.AccentCyan.copy(alpha = 0.45f))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            controller.addMediaBinItemsToProject(selectedItems, MediaDropZoneKind.MAIN_TRACK)
                            controller.clearMediaBinSelection()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.AccentCyan),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.weight(1f).height(28.dp)
                    ) {
                        Text("+ Projeto (${selectedItems.size})", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            controller.addMediaBinItemsToProject(selectedItems, MediaDropZoneKind.OVERLAY_TRACK)
                            controller.clearMediaBinSelection()
                        },
                        border = BorderStroke(1.dp, ZorinColors.AccentPurple),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.weight(1f).height(28.dp)
                    ) {
                        Text("+ Camada", color = ZorinColors.AccentPurple, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    IconButton(
                        onClick = { controller.removeMediaBinItems(selectedIds) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.DeleteOutline, "Remover da biblioteca", tint = ZorinColors.AccentRed, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaBinCard(
    item: DesktopMediaBinItem,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onQuickAdd: () -> Unit,
    onDragStart: (Offset) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit
) {
    var cardRootPos by remember { mutableStateOf(Offset.Zero) }
    var thumbBitmap by remember(item.thumbnailPath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.thumbnailPath) {
        val path = item.thumbnailPath ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(path)
                if (f.exists() && f.isFile) ImageIO.read(f)?.toComposeImageBitmap() else null
            }.getOrNull()
        }
        thumbBitmap = loaded
    }

    val badgeColor = when (item.kind) {
        DesktopMediaBinKind.VIDEO -> ZorinColors.AccentCyan
        DesktopMediaBinKind.IMAGE -> ZorinColors.AccentPurple
        DesktopMediaBinKind.AUDIO -> ZorinColors.AccentEmerald
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isSelected) ZorinColors.AccentCyan.copy(alpha = 0.16f) else ZorinColors.BgCard)
            .border(
                width = if (isSelected) 1.6.dp else 1.dp,
                color = if (isSelected) ZorinColors.AccentCyan else ZorinColors.Border,
                shape = RoundedCornerShape(8.dp)
            )
            .onGloballyPositioned { coords ->
                cardRootPos = coords.positionInRoot()
            }
            .clickable { onToggleSelect() }
            .pointerInput(item.id, isSelected) {
                var currentLocal = Offset.Zero
                detectDragGestures(
                    onDragStart = { startOffset ->
                        currentLocal = startOffset
                        onDragStart(cardRootPos + startOffset)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        currentLocal += dragAmount
                        onDragMove(cardRootPos + currentLocal)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() }
                )
            }
    ) {
        // Thumbnail box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp)
                .background(Color(0xFF0A0F1A)),
            contentAlignment = Alignment.Center
        ) {
            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap!!,
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = when (item.kind) {
                        DesktopMediaBinKind.VIDEO -> Icons.Default.Movie
                        DesktopMediaBinKind.IMAGE -> Icons.Default.Image
                        DesktopMediaBinKind.AUDIO -> Icons.Default.Audiotrack
                    },
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(28.dp)
                )
            }

            // Top-left multi-select checkbox pill
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) ZorinColors.AccentCyan else Color.Black.copy(alpha = 0.65f))
                    .border(1.dp, if (isSelected) ZorinColors.AccentCyan else Color.White.copy(alpha = 0.65f), CircleShape)
                    .clickable { onToggleSelect() },
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(Icons.Default.Check, null, tint = Color.Black, modifier = Modifier.size(12.dp))
                }
            }

            // Top-right quick "+" button
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.72f))
                    .border(0.8.dp, ZorinColors.AccentCyan.copy(alpha = 0.8f), CircleShape)
                    .clickable { onQuickAdd() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Add, "Adicionar ao projeto", tint = ZorinColors.AccentCyan, modifier = Modifier.size(13.dp))
            }

            // Bottom-left kind badge
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.75f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(item.kind.label, color = badgeColor, fontSize = 8.sp, fontWeight = FontWeight.Bold)
            }

            // Bottom-right duration badge
            if (item.kind != DesktopMediaBinKind.IMAGE) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.75f))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        formatShortDuration(item.durationMs),
                        color = Color.White,
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // File name
        Text(
            text = item.displayName,
            color = ZorinColors.TextPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

/**
 * Floating drag badge rendered on top of the Studio window while dragging media items
 * from the Media Bin sidebar onto the Preview or Timeline tracks.
 */
@Composable
fun MediaDragFloatingPreview(dragCoordinator: MediaDragCoordinator) {
    if (!dragCoordinator.isDragging) return
    val items = dragCoordinator.draggedItems
    val pos = dragCoordinator.pointerInRoot
    val target = dragCoordinator.hoveredTarget
    val density = LocalDensity.current

    val offsetX = (pos.x + with(density) { 14.dp.toPx() }).roundToInt()
    val offsetY = (pos.y + with(density) { 14.dp.toPx() }).roundToInt()

    Box(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .offset { IntOffset(offsetX, offsetY) }
                .clip(RoundedCornerShape(10.dp))
                .background(ZorinColors.BgCard.copy(alpha = 0.95f))
                .border(
                    width = 1.5.dp,
                    color = if (target != null) ZorinColors.AccentCyan else ZorinColors.AccentAmber,
                    shape = RoundedCornerShape(10.dp)
                )
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (items.size > 1) Icons.Default.LibraryAdd else Icons.Default.Movie,
                contentDescription = null,
                tint = ZorinColors.AccentCyan,
                modifier = Modifier.size(18.dp)
            )
            Column {
                Text(
                    text = if (items.size == 1) items.first().displayName else "${items.size} mídias selecionadas",
                    color = ZorinColors.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = target?.let { "Solte para adicionar em: ${it.label}" } ?: "Arraste até o Preview ou Linha do Tempo",
                    color = if (target != null) ZorinColors.AccentCyan else ZorinColors.TextSecondary,
                    fontSize = 10.sp
                )
            }
        }
    }
}
