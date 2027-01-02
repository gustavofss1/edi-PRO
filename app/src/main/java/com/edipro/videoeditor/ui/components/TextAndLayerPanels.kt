package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.ui.theme.EdiColors
import kotlin.math.roundToInt

// -----------------------------------------------------------------------------
// 1. TRIM / SPLIT PANEL ("Recortar")
// -----------------------------------------------------------------------------

@Composable
fun TrimToolPanel(
    state: ProjectState,
    onSplit: () -> Unit,
    onFreeze: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit
) {
    val title = remember(state.selection, state.mainClips, state.audioClips, state.overlayTracks) {
        when (val sel = state.selection) {
            is SelectionTarget.MainClipTarget ->
                state.mainClips.firstOrNull { it.id == sel.clipId }?.displayName
            is SelectionTarget.AudioClipTarget ->
                state.audioClips.firstOrNull { it.id == sel.clipId }?.displayName
            is SelectionTarget.OverlayItemTarget ->
                state.selectedOverlayItem()?.second?.displayName
            else -> null
        } ?: "Nenhum clipe selecionado"
    }

    PanelContainer(title = "Recortar & Editar", subtitle = title, onClose = onClose) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ActionChipButton(
                label = "Dividir",
                icon = Icons.Default.ContentCut,
                tint = EdiColors.AccentCyan,
                onClick = onSplit,
                modifier = Modifier.weight(1f)
            )
            ActionChipButton(
                label = "Congelar",
                icon = Icons.Default.AcUnit,
                tint = EdiColors.AccentBlue,
                onClick = onFreeze,
                modifier = Modifier.weight(1f)
            )
            ActionChipButton(
                label = "Duplicar",
                icon = Icons.Default.ContentCopy,
                tint = EdiColors.TextPrimary,
                onClick = onDuplicate,
                modifier = Modifier.weight(1f)
            )
            ActionChipButton(
                label = "Excluir",
                icon = Icons.Default.Delete,
                tint = EdiColors.AccentRed,
                onClick = onDelete,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "Posicione a agulha branca no momento exato e toque em Dividir ou Congelar (gera foto na faixa atual).",
            color = EdiColors.TextSecondary,
            fontSize = 11.sp
        )
    }
}

// -----------------------------------------------------------------------------
// 2. TEXT PANEL (90 PUBLIC FREE FONTS + FULL COLOR PICKER + STYLE)
// -----------------------------------------------------------------------------

@Composable
fun TextToolPanel(
    state: ProjectState,
    onAddText: () -> Unit,
    onUpdateTextStyle: ((TextStyleConfig) -> TextStyleConfig) -> Unit,
    onSelectOverlay: (trackId: String, itemId: String) -> Unit,
    onDeleteOverlay: (trackId: String, itemId: String) -> Unit,
    onClose: () -> Unit
) {
    val selectedPair = state.selectedOverlayItem()?.takeIf { it.second.type == OverlayType.TEXT }
    val selectedTrackId = selectedPair?.first?.id
    val selectedTextItem = selectedPair?.second
    val style = selectedTextItem?.textStyle
    val allTextOverlays = remember(state.overlayTracks) {
        state.overlayTracks.flatMap { track ->
            track.items.filter { it.type == OverlayType.TEXT }.map { track to it }
        }
    }

    var subTab by remember { mutableIntStateOf(0) } // 0=Texto, 1=Fontes(90), 2=Cores, 3=Estilo
    var fontSearch by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Todas") }
    var colorTarget by remember { mutableIntStateOf(0) } // 0=Texto, 1=Contorno, 2=Fundo

    PanelContainer(
        title = "Texto (${FontCatalog.allFonts.size} Fontes Grátis)",
        subtitle = selectedTextItem?.displayName ?: "Adicione ou selecione um texto",
        onClose = onClose
    ) {
        if (style == null || selectedTrackId == null || selectedTextItem == null) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Crie um texto sobreposto com 90 fontes públicas gratuitas e cores personalizadas.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onAddText,
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = Color.Black)
                    Spacer(Modifier.width(6.dp))
                    Text("Adicionar Texto na Camada", color = Color.Black, fontWeight = FontWeight.Bold)
                }
                if (allTextOverlays.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Textos no projeto (${allTextOverlays.size}) — toque para editar ou excluir:",
                        color = EdiColors.TextSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 116.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        allTextOverlays.forEach { (track, item) ->
                            val previewLabel = item.textStyle?.text?.takeIf { it.isNotBlank() } ?: item.displayName
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(EdiColors.BgCard)
                                    .border(0.5.dp, EdiColors.BorderSubtle, RoundedCornerShape(8.dp))
                                    .clickable { onSelectOverlay(track.id, item.id) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Title,
                                    contentDescription = null,
                                    tint = EdiColors.AccentPurple,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = previewLabel,
                                        color = EdiColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${track.name} • ${(item.startMs / 100L) / 10.0}s",
                                        color = EdiColors.TextSecondary,
                                        fontSize = 10.sp
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteOverlay(track.id, item.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Excluir texto",
                                        tint = EdiColors.AccentRed,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            return@PanelContainer
        }

        // Sub-tab bar + Excluir + "+ Novo"
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val tabs = listOf("Texto", "Fontes (${FontCatalog.allFonts.size})", "Cores", "Estilo")
            tabs.forEachIndexed { idx, label ->
                val active = subTab == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
                        .clickable { subTab = idx }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        color = if (active) Color.Black else EdiColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(EdiColors.AccentRed.copy(alpha = 0.18f))
                    .border(1.dp, EdiColors.AccentRed, CircleShape)
                    .clickable { onDeleteOverlay(selectedTrackId, selectedTextItem.id) },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Delete, contentDescription = "Excluir texto", tint = EdiColors.AccentRed, modifier = Modifier.size(15.dp))
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(EdiColors.AccentPurple)
                    .clickable(onClick = onAddText),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Add, contentDescription = "Novo texto", tint = Color.Black, modifier = Modifier.size(16.dp))
            }
        }

        Spacer(Modifier.height(10.dp))

        when (subTab) {
            0 -> {
                OutlinedTextField(
                    value = style.text,
                    onValueChange = { txt -> onUpdateTextStyle { it.copy(text = txt) } },
                    label = { Text("Digite seu texto", fontSize = 11.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EdiColors.AccentCyan,
                        unfocusedBorderColor = EdiColors.BorderSubtle,
                        focusedTextColor = EdiColors.TextPrimary,
                        unfocusedTextColor = EdiColors.TextPrimary
                    ),
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onDeleteOverlay(selectedTrackId, selectedTextItem.id) },
                    border = BorderStroke(1.dp, EdiColors.AccentRed),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = EdiColors.AccentRed),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Excluir Texto Selecionado", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            1 -> {
                // 90 Public Free Google Fonts Picker
                val context = LocalContext.current
                OutlinedTextField(
                    value = fontSearch,
                    onValueChange = { fontSearch = it },
                    placeholder = { Text("Buscar entre ${FontCatalog.allFonts.size} fontes...", fontSize = 11.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EdiColors.AccentCyan,
                        unfocusedBorderColor = EdiColors.BorderSubtle,
                        focusedTextColor = EdiColors.TextPrimary,
                        unfocusedTextColor = EdiColors.TextPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FontCatalog.categories.forEach { cat ->
                        val active = selectedCategory == cat
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) EdiColors.AccentPurple else EdiColors.BgCard)
                                .clickable { selectedCategory = cat }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = cat,
                                color = if (active) Color.Black else EdiColors.TextSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))

                val filtered = remember(fontSearch, selectedCategory) {
                    FontCatalog.allFonts.filter { f ->
                        (selectedCategory == "Todas" || f.category == selectedCategory) &&
                            (fontSearch.isBlank() || f.displayName.contains(fontSearch, ignoreCase = true))
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(155.dp)
                ) {
                    items(filtered, key = { it.id }) { font ->
                        val isSelected = style.fontId == font.id
                        val family = remember(font.id) { FontCatalog.getFontFamily(context, font.id) }
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) EdiColors.AccentCyan.copy(alpha = 0.2f) else EdiColors.BgCard)
                                .border(
                                    width = if (isSelected) 1.5.dp else 0.5.dp,
                                    color = if (isSelected) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { onUpdateTextStyle { it.copy(fontId = font.id) } }
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = font.displayName,
                                fontFamily = family,
                                color = if (isSelected) EdiColors.AccentCyan else EdiColors.TextPrimary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            2 -> {
                // Full Color Picker (Text / Stroke / Background)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Cor do Texto", "Contorno", "Fundo").forEachIndexed { idx, label ->
                        val active = colorTarget == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) EdiColors.BgCard else Color.Transparent)
                                .border(
                                    1.dp,
                                    if (active) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                    RoundedCornerShape(7.dp)
                                )
                                .clickable { colorTarget = idx }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(label, color = EdiColors.TextPrimary, fontSize = 11.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))

                val currentArgb = when (colorTarget) {
                    0 -> style.textColorArgb
                    1 -> style.strokeColorArgb
                    else -> style.backgroundColorArgb
                }

                fun applyColor(newArgb: Long) {
                    onUpdateTextStyle { s ->
                        when (colorTarget) {
                            0 -> s.copy(textColorArgb = newArgb)
                            1 -> s.copy(strokeColorArgb = newArgb)
                            else -> s.copy(backgroundColorArgb = newArgb)
                        }
                    }
                }

                // 28 curated vibrant swatches + Transparent
                val swatches = remember {
                    listOf(
                        0x00000000L, 0xFFFFFFFFL, 0xFF000000L, 0xFF1E1E24L,
                        0xFFFFEB3BL, 0xFFFFC107L, 0xFFFF9800L, 0xFFFF5722L,
                        0xFFF44336L, 0xFFE91E63L, 0xFFFF4081L, 0xFF9C27B0L,
                        0xFF7C4DFFL, 0xFF3F51B5L, 0xFF2196F3L, 0xFF00E5FFL,
                        0xFF00BCD4L, 0xFF1DE9B6L, 0xFF4CAF50L, 0xFF8BC34AL,
                        0xFFCDDC39L, 0xFFFFD180L, 0xFFFF8A80L, 0xFFEA80FCL,
                        0xFF80D8FFL, 0xFFA7FFEBL, 0xFFB0BEC5L, 0xFF795548L
                    )
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(7),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                ) {
                    items(swatches) { argb ->
                        val isSel = argb == currentArgb
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(if (argb == 0x00000000L) Color(0xFF2B2B33) else Color(argb))
                                .border(
                                    width = if (isSel) 2.2.dp else 1.dp,
                                    color = if (isSel) EdiColors.AccentCyan else Color.White.copy(alpha = 0.25f),
                                    shape = CircleShape
                                )
                                .clickable { applyColor(argb) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (argb == 0x00000000L) {
                                Text("∅", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Custom Hue + Alpha sliders for infinite colors
                val hsv = remember(currentArgb) {
                    FloatArray(3).also { android.graphics.Color.colorToHSV(currentArgb.toInt(), it) }
                }
                var hue by remember(colorTarget, currentArgb) { mutableFloatStateOf(hsv[0]) }
                var alphaVal by remember(colorTarget, currentArgb) {
                    mutableFloatStateOf(((currentArgb ushr 24) and 0xFFL) / 255f)
                }

                LabeledSliderRow(
                    label = "Matiz personalizada (${hue.roundToInt()}°)",
                    value = hue,
                    range = 0f..360f,
                    onValueChange = { newHue ->
                        hue = newHue
                        val rgb = android.graphics.Color.HSVToColor(
                            (alphaVal.coerceAtLeast(0.2f) * 255).roundToInt(),
                            floatArrayOf(newHue, 0.9f, 1.0f)
                        )
                        applyColor(rgb.toLong() and 0xFFFFFFFFL)
                    }
                )
                LabeledSliderRow(
                    label = "Opacidade da cor (${(alphaVal * 100).roundToInt()}%)",
                    value = alphaVal,
                    range = 0f..1f,
                    onValueChange = { newA ->
                        alphaVal = newA
                        val aInt = (newA * 255).roundToInt().coerceIn(0, 255)
                        val updated = ((aInt.toLong() shl 24) or (currentArgb and 0x00FFFFFFL))
                        applyColor(updated)
                    }
                )
            }

            3 -> {
                // Typography & Style
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).height(155.dp)) {
                    LabeledSliderRow(
                        label = "Tamanho: ${style.fontSizeSp.roundToInt()} sp",
                        value = style.fontSizeSp,
                        range = 14f..72f,
                        onValueChange = { v -> onUpdateTextStyle { it.copy(fontSizeSp = v) } }
                    )
                    LabeledSliderRow(
                        label = "Contorno: ${String.format("%.1f", style.strokeWidthDp)}",
                        value = style.strokeWidthDp,
                        range = 0f..8f,
                        onValueChange = { v -> onUpdateTextStyle { it.copy(strokeWidthDp = v) } }
                    )
                    LabeledSliderRow(
                        label = "Espaçamento: ${String.format("%.1f", style.letterSpacingSp)}",
                        value = style.letterSpacingSp,
                        range = -1f..8f,
                        onValueChange = { v -> onUpdateTextStyle { it.copy(letterSpacingSp = v) } }
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextAlignOption.entries.forEach { opt ->
                            val active = style.alignment == opt
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
                                    .clickable { onUpdateTextStyle { it.copy(alignment = opt) } }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    opt.label,
                                    color = if (active) Color.Black else EdiColors.TextPrimary,
                                    fontSize = 11.sp
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        IconTogglePill(
                            icon = Icons.Default.FormatBold,
                            active = style.isBold,
                            onClick = { onUpdateTextStyle { it.copy(isBold = !it.isBold) } }
                        )
                        IconTogglePill(
                            icon = Icons.Default.FormatItalic,
                            active = style.isItalic,
                            onClick = { onUpdateTextStyle { it.copy(isItalic = !it.isItalic) } }
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Sombra projetada", color = EdiColors.TextPrimary, fontSize = 12.sp)
                        Switch(
                            checked = style.shadowEnabled,
                            onCheckedChange = { en -> onUpdateTextStyle { it.copy(shadowEnabled = en) } },
                            colors = SwitchDefaults.colors(checkedThumbColor = EdiColors.AccentCyan)
                        )
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 3. DYNAMIC LAYER MANAGEMENT PANEL ("Nova Camada")
// -----------------------------------------------------------------------------

@Composable
fun LayerToolPanel(
    state: ProjectState,
    onCreateNewLayer: () -> Unit,
    onAddToLayer: (String) -> Unit,
    onToggleVisibility: (String) -> Unit,
    onMoveLayer: (String, Boolean) -> Unit,
    onDeleteLayer: (String) -> Unit,
    onDeleteSelectedOverlay: (trackId: String, itemId: String) -> Unit,
    onUpdateSelectedOpacity: (Float) -> Unit,
    onClose: () -> Unit
) {
    val selectedPair = state.selectedOverlayItem()

    PanelContainer(
        title = "Camadas (${state.overlayTracks.size})",
        subtitle = "Cada camada cria uma linha com + para vídeo, foto ou texto",
        onClose = onClose
    ) {
        Button(
            onClick = onCreateNewLayer,
            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentPurple),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Add, contentDescription = null, tint = Color.Black)
            Spacer(Modifier.width(6.dp))
            Text("Criar Nova Camada na Timeline", color = Color.Black, fontWeight = FontWeight.Bold)
        }

        if (selectedPair != null) {
            val (selTrack, selectedOverlay) = selectedPair
            Spacer(Modifier.height(8.dp))
            LabeledSliderRow(
                label = "Opacidade da camada selecionada: ${(selectedOverlay.opacity * 100).roundToInt()}%",
                value = selectedOverlay.opacity,
                range = 0.05f..1f,
                onValueChange = onUpdateSelectedOpacity
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { onDeleteSelectedOverlay(selTrack.id, selectedOverlay.id) },
                border = BorderStroke(1.dp, EdiColors.AccentRed),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = EdiColors.AccentRed),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (selectedOverlay.type == OverlayType.TEXT) "Excluir Texto Selecionado" else "Excluir Item da Camada",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(128.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            state.overlayTracks.forEachIndexed { idx, track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(EdiColors.BgCard)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Layers,
                        contentDescription = null,
                        tint = EdiColors.AccentPurple,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(track.name, color = EdiColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${track.items.size} item(ns) sobreposto(s)",
                            color = EdiColors.TextSecondary,
                            fontSize = 10.sp
                        )
                    }
                    // Direct "+" button on layer item
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(EdiColors.AccentCyan)
                            .clickable { onAddToLayer(track.id) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("+ Mídia", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { onToggleVisibility(track.id) }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = if (track.isVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = "Visibilidade",
                            tint = if (track.isVisible) EdiColors.TextPrimary else EdiColors.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    if (idx > 0) {
                        IconButton(onClick = { onMoveLayer(track.id, true) }, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Subir", tint = EdiColors.TextSecondary, modifier = Modifier.size(15.dp))
                        }
                    }
                    if (idx < state.overlayTracks.lastIndex) {
                        IconButton(onClick = { onMoveLayer(track.id, false) }, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "Descer", tint = EdiColors.TextSecondary, modifier = Modifier.size(15.dp))
                        }
                    }
                    if (state.overlayTracks.size > 1) {
                        IconButton(onClick = { onDeleteLayer(track.id) }, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Remover", tint = EdiColors.AccentRed, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 4. LAYER "+" PICKER DIALOG (Video / Photo / Text on that specific row)
// -----------------------------------------------------------------------------

@Composable
fun LayerAddItemDialog(
    layerName: String,
    onAddVideo: () -> Unit,
    onAddPhoto: () -> Unit,
    onAddText: () -> Unit,
    onDismiss: () -> Unit,
    onAddParticles: ((ParticleType) -> Unit)? = null
) {
    var pickingParticles by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(EdiColors.BgPanel)
                .border(1.dp, EdiColors.BorderSubtle, RoundedCornerShape(16.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (pickingParticles && onAddParticles != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { pickingParticles = false }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Voltar",
                            tint = EdiColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Partículas em $layerName",
                        color = EdiColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "Escolha o efeito. Ele começa na agulha e dura 5 s.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    ParticleTypePickerList(onPick = onAddParticles)
                }
                return@Column
            }
            Text(
                text = "Adicionar em $layerName",
                color = EdiColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Escolha o que colocar por cima do vídeo principal nesta linha:",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ActionChipButton(
                    label = "Vídeo",
                    icon = Icons.Default.Videocam,
                    tint = EdiColors.AccentCyan,
                    onClick = onAddVideo,
                    modifier = Modifier.weight(1f)
                )
                ActionChipButton(
                    label = "Foto",
                    icon = Icons.Default.Image,
                    tint = EdiColors.AccentBlue,
                    onClick = onAddPhoto,
                    modifier = Modifier.weight(1f)
                )
                ActionChipButton(
                    label = "Texto",
                    icon = Icons.Default.Title,
                    tint = EdiColors.AccentPurple,
                    onClick = onAddText,
                    modifier = Modifier.weight(1f)
                )
                if (onAddParticles != null) {
                    ActionChipButton(
                        label = "Partículas",
                        icon = Icons.Default.AutoAwesome,
                        tint = EdiColors.AccentAmber,
                        onClick = { pickingParticles = true },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// SHARED PANEL PRIMITIVES
// -----------------------------------------------------------------------------

@Composable
fun PanelContainer(
    title: String,
    subtitle: String,
    onClose: () -> Unit,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = EdiColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        color = EdiColors.TextSecondary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
fun ActionChipButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(EdiColors.BgCard)
            .border(0.8.dp, EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(4.dp))
        Text(text = label, color = EdiColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun LabeledSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, color = EdiColors.TextSecondary, fontSize = 10.sp)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = EdiColors.AccentCyan,
                activeTrackColor = EdiColors.AccentCyan,
                inactiveTrackColor = EdiColors.BorderSubtle
            ),
            modifier = Modifier.height(28.dp)
        )
    }
}

@Composable
private fun IconTogglePill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) Color.Black else EdiColors.TextPrimary,
            modifier = Modifier.size(18.dp)
        )
    }
}
