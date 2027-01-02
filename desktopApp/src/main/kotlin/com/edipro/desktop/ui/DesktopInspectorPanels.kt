package com.edipro.desktop.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.fonts.DesktopFontCatalog
import com.edipro.desktop.media.DesktopRelightDepth
import com.edipro.desktop.state.AiFeature
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopSpeedScope
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.desktop.state.DesktopVolumeScope
import com.edipro.videoeditor.model.*
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun DesktopInspectorPane(
    controller: DesktopEditorController,
    modifier: Modifier = Modifier
) {
    val activeTool by controller.activeTool.collectAsState()
    val scroll = rememberScrollState()

    val category = StudioToolCategory.of(activeTool)
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(18.dp))
            .background(ZorinColors.BgPanel)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(activeTool.subTabLabel(), color = ZorinColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
            if (category.tools.size > 1) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ZorinColors.BgCard)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    category.tools.forEach { tab ->
                        val selected = tab == activeTool
                        Box(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (selected) ZorinColors.BgElevated else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable { controller.selectTool(tab) }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CapsLabel(tab.subTabLabel(), color = if (selected) ZorinColors.TextPrimary else ZorinColors.TextSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (activeTool) {
                DesktopToolTab.MEDIA -> MediaInspector(controller)
                DesktopToolTab.EDIT -> EditInspector(controller)
                DesktopToolTab.TRANSFORM -> TransformInspector(controller)
                DesktopToolTab.CANVAS_BG -> CanvasBgInspector(controller)
                DesktopToolTab.TRANSITION -> TransitionInspector(controller)
                DesktopToolTab.TEXT -> TextInspector(controller)
                DesktopToolTab.ANIMATION -> AnimationInspector(controller)
                DesktopToolTab.EFFECTS -> VideoEffectsInspector(controller)
                DesktopToolTab.MASK -> MaskInspector(controller)
                DesktopToolTab.BLEND -> BlendModeInspector(controller)
                DesktopToolTab.CHROMA_KEY -> ChromaKeyInspector(controller)
                DesktopToolTab.VOLUME -> VolumeInspector(controller)
                DesktopToolTab.SPEED -> SpeedInspector(controller)
                DesktopToolTab.FPS_BOOST -> FpsBoostInspector(controller)
                DesktopToolTab.VOICE_FX -> VoiceFxInspector(controller)
                DesktopToolTab.VOICE_AI -> VoiceAiInspector(controller)
                DesktopToolTab.STEMS -> StemsInspector(controller)
                DesktopToolTab.CUTOUT -> CutoutInspector(controller)
                DesktopToolTab.RELIGHT -> RelightInspector(controller)
                DesktopToolTab.PARTICLES -> ParticlesInspector(controller)
                DesktopToolTab.CAPTIONS -> CaptionsInspector(controller)
                DesktopToolTab.SMART_CUT -> SmartCutInspector(controller)
                DesktopToolTab.ENHANCE -> EnhanceInspector(controller)
                DesktopToolTab.REFRAME -> ReframeInspector(controller)
                DesktopToolTab.COLOR -> ColorLogInspector(controller)
            }
        }
    }
}

@Composable
private fun MediaInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    StudioSectionCard("Importar Mídias") {
        Button(
            onClick = { controller.openImportMediaDialog(asLayer = false) },
            colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(38.dp)
        ) {
            Icon(Icons.Default.VideoLibrary, null, tint = ZorinColors.OnSignal, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Importar Vídeo ou Foto", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = { controller.openImportMediaDialog(asLayer = true) },
            border = BorderStroke(1.dp, ZorinColors.Border),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(36.dp)
        ) {
            Icon(Icons.Default.Layers, null, tint = ZorinColors.AccentPurple, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Adicionar Vídeo/Foto em Camada", color = ZorinColors.AccentPurple, fontSize = 12.sp)
        }
        OutlinedButton(
            onClick = { controller.openImportAudioDialog() },
            border = BorderStroke(1.dp, ZorinColors.Border),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(36.dp)
        ) {
            Icon(Icons.Default.MusicNote, null, tint = ZorinColors.AccentEmerald, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Importar Música / Áudio", color = ZorinColors.AccentEmerald, fontSize = 12.sp)
        }
        OutlinedButton(
            onClick = { controller.addTextOverlay() },
            border = BorderStroke(1.dp, ZorinColors.Border),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(36.dp)
        ) {
            Icon(Icons.Default.Title, null, tint = ZorinColors.AccentAmber, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Novo Texto / Título (90 Fontes)", color = ZorinColors.AccentAmber, fontSize = 12.sp)
        }
    }

    StudioSectionCard("Transferência Celular ↔ Zorin OS") {
        Text(
            "Leve projetos completos com mídias entre o EdiPRO Android e o PC usando .edipro.zip.",
            color = ZorinColors.TextSecondary,
            fontSize = 11.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { controller.exportPortableProject() },
                modifier = Modifier.weight(1f).height(34.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("Salvar .edipro.zip", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = { controller.importPortableProjectDialog() },
                modifier = Modifier.weight(1f).height(34.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("Importar .zip", fontSize = 11.sp)
            }
        }
    }

    StudioSectionCard("Resumo & Atalhos de Teclado") {
        Text("Clipes principais: ${state.mainClips.size} • Áudios: ${state.audioClips.size} • Camadas: ${state.overlayTracks.sumOf { it.items.size }}", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        Text("Espaço: Play/Pause • S: Dividir • ←/→: Quadro • Ctrl+Z: Desfazer • Del: Excluir • Ctrl+Scroll: Zoom • Arraste arquivos direto do Zorin OS!", color = ZorinColors.TextMuted, fontSize = 10.sp)
    }
}

@Composable
private fun EditInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    StudioSectionCard("Ações de Recorte") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { controller.splitAtPlayhead() },
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(36.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("Dividir (S)", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Button(
                onClick = { controller.freezeFrameAtPlayhead() },
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(36.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("Congelar", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { controller.duplicateSelected() }, modifier = Modifier.weight(1f).height(34.dp)) {
                Text("Duplicar", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = { controller.deleteSelected() },
                border = BorderStroke(1.dp, ZorinColors.Border),
                modifier = Modifier.weight(1f).height(34.dp)
            ) {
                Text("Excluir", color = ZorinColors.AccentRed, fontSize = 11.sp)
            }
        }
    }

    when (val sel = state.selection) {
        is SelectionTarget.MainClipTarget -> {
            val clip = state.mainClips.firstOrNull { it.id == sel.clipId }
            if (clip != null) {
                StudioSectionCard("Aparar Clipe: ${clip.displayName}") {
                    val maxMs = clip.sourceDurationMs.coerceAtLeast(200L).toFloat()
                    StudioSliderRow("Início", formatTimecode(clip.trimStartMs), clip.trimStartMs.toFloat(), 0f..maxMs, {
                        controller.trimSelectedClip(it.toLong(), clip.trimEndMs)
                    })
                    StudioSliderRow("Fim", formatTimecode(clip.trimEndMs), clip.trimEndMs.toFloat(), 0f..maxMs, {
                        controller.trimSelectedClip(clip.trimStartMs, it.toLong())
                    })
                }
            }
        }
        is SelectionTarget.OverlayItemTarget -> {
            val found = state.selectedOverlayItem()
            if (found != null) {
                val (track, item) = found
                StudioSectionCard("Posição & Transformação da Camada") {
                    StudioSliderRow("Escala", "${(item.scale * 100).roundToInt()}%", item.scale, 0.2f..2.5f, {
                        controller.updateOverlayTransform(track.id, item.id, scale = it)
                    })
                    StudioSliderRow("Rotação", "${item.rotationDeg.roundToInt()}°", item.rotationDeg, -180f..180f, {
                        controller.updateOverlayTransform(track.id, item.id, rotation = it)
                    })
                    StudioSliderRow("Opacidade", "${(item.opacity * 100).roundToInt()}%", item.opacity, 0f..1f, {
                        controller.updateOverlayTransform(track.id, item.id, opacity = it)
                    })
                    StudioSliderRow("Posição X", String.format(Locale.US, "%.2f", item.offsetX), item.offsetX, -0.45f..0.45f, {
                        controller.updateOverlayTransform(track.id, item.id, offsetX = it)
                    })
                    StudioSliderRow("Posição Y", String.format(Locale.US, "%.2f", item.offsetY), item.offsetY, -0.45f..0.45f, {
                        controller.updateOverlayTransform(track.id, item.id, offsetY = it)
                    })
                }
            }
        }
        else -> {
            StudioSectionCard("Dica") {
                Text("Selecione um clipe ou camada na linha do tempo para aparar ou ajustar posição/escala.", color = ZorinColors.TextSecondary, fontSize = 11.sp)
            }
        }
    }

    ClipPlaybackFunctionsSection(controller)
}

@Composable
private fun TextInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val selectedPair = state.selectedOverlayItem()?.takeIf { it.second.type == OverlayType.TEXT }
    val selTrack = selectedPair?.first
    val selItem = selectedPair?.second
    val allTextOverlays = remember(state.overlayTracks) {
        state.overlayTracks.flatMap { tr ->
            tr.items.filter { it.type == OverlayType.TEXT }.map { tr to it }
        }
    }
    var fontQuery by remember { mutableStateOf("") }

    TextStylePresetsCard(controller)

    StudioSectionCard("Texto & 90 Fontes Google") {
        Button(
            onClick = { controller.addTextOverlay("Novo Título") },
            colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(36.dp)
        ) {
            Text("+ Adicionar Novo Texto no Playhead", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }

    if (allTextOverlays.isNotEmpty()) {
        StudioSectionCard("Textos no Projeto (${allTextOverlays.size})") {
            allTextOverlays.forEach { (track, item) ->
                val isCurrentSel = selItem?.id == item.id
                val previewLabel = item.textStyle?.text?.takeIf { it.isNotBlank() } ?: item.displayName
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isCurrentSel) ZorinColors.AccentAmber.copy(alpha = 0.18f) else ZorinColors.BgElevated)
                        .border(
                            width = if (isCurrentSel) 1.dp else 0.5.dp,
                            color = if (isCurrentSel) ZorinColors.AccentAmber else ZorinColors.Border,
                            shape = RoundedCornerShape(6.dp)
                        )
                        .clickable { controller.setSelection(SelectionTarget.OverlayItemTarget(track.id, item.id)) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Title,
                        contentDescription = null,
                        tint = ZorinColors.AccentAmber,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = previewLabel,
                            color = ZorinColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${track.name} • ${(item.startMs / 100L) / 10.0}s",
                            color = ZorinColors.TextMuted,
                            fontSize = 10.sp
                        )
                    }
                    IconButton(
                        onClick = { controller.deleteOverlayItem(track.id, item.id) },
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Excluir texto",
                            tint = ZorinColors.AccentRed,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }

    if (selItem != null && selTrack != null) {
        val style = selItem.textStyle ?: TextStyleConfig()
        StudioSectionCard("Editar Conteúdo & Estilo") {
            OutlinedTextField(
                value = style.text,
                onValueChange = { txt -> controller.updateSelectedTextStyle { it.copy(text = txt) } },
                label = { Text("Texto") },
                modifier = Modifier.fillMaxWidth().studioTextInput(),
                maxLines = 4
            )
            OutlinedButton(
                onClick = { controller.deleteOverlayItem(selTrack.id, selItem.id) },
                border = BorderStroke(1.dp, ZorinColors.Border),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ZorinColors.AccentRed),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Excluir Texto Selecionado", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            StudioSliderRow("Tamanho", "${style.fontSizeSp.roundToInt()} sp", style.fontSizeSp, 14f..72f, { v ->
                controller.updateSelectedTextStyle { it.copy(fontSizeSp = v) }
            }, ZorinColors.AccentAmber)
            StudioSliderRow("Contorno", String.format(Locale.US, "%.1f", style.strokeWidthDp), style.strokeWidthDp, 0f..8f, { v ->
                controller.updateSelectedTextStyle { it.copy(strokeWidthDp = v) }
            }, ZorinColors.AccentAmber)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                StudioChip("Negrito", style.isBold, ZorinColors.AccentAmber, { controller.updateSelectedTextStyle { it.copy(isBold = !it.isBold) } }, Modifier.weight(1f))
                StudioChip("Itálico", style.isItalic, ZorinColors.AccentAmber, { controller.updateSelectedTextStyle { it.copy(isItalic = !it.isItalic) } }, Modifier.weight(1f))
                StudioChip("Sombra", style.shadowEnabled, ZorinColors.AccentAmber, { controller.updateSelectedTextStyle { it.copy(shadowEnabled = !it.shadowEnabled) } }, Modifier.weight(1f))
            }

            val palette = listOf(0xFFFFFFFFL, 0xFFFFE600L, 0xFF00E5FFL, 0xFF00E676L, 0xFFFF4081L, 0xFFFF5252L, 0xFFFF9100L, 0xFF111111L)
            Text("Cor do Texto:", color = ZorinColors.TextSecondary, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                palette.forEach { argb ->
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(if (style.textColorArgb == argb) 2.dp else 1.dp, if (style.textColorArgb == argb) ZorinColors.AccentCyan else ZorinColors.Border, CircleShape)
                            .clickable { controller.updateSelectedTextStyle { it.copy(textColorArgb = argb) } }
                    )
                }
            }
        }

        TextGlowCard(controller, style)

        StudioSectionCard("Escolher Fonte (${DesktopFontCatalog.allFonts.size})") {
            OutlinedTextField(
                value = fontQuery,
                onValueChange = { fontQuery = it },
                placeholder = { Text("Buscar fonte (ex: Montserrat, Anton...)", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().studioTextInput()
            )
            val filtered = remember(fontQuery) {
                val q = fontQuery.trim().lowercase()
                if (q.isEmpty()) DesktopFontCatalog.allFonts.take(18)
                else DesktopFontCatalog.allFonts.filter { it.displayName.lowercase().contains(q) || it.category.lowercase().contains(q) }.take(24)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                filtered.forEach { f ->
                    val isSel = style.fontId == f.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isSel) ZorinColors.AccentAmber.copy(alpha = 0.2f) else ZorinColors.BgElevated)
                            .clickable { controller.updateSelectedTextStyle { it.copy(fontId = f.id) } }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(f.displayName, color = if (isSel) ZorinColors.AccentAmber else ZorinColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(f.category, color = ZorinColors.TextMuted, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun VolumeInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val scope by controller.volumeScope.collectAsState()
    val (vol, timeMs) = controller.getCurrentVolumeAutomation(state)
    val curGain = vol.evaluateGain(timeMs)

    StudioSectionCard("Escopo do Volume (3 Níveis + Chaves ◆)") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                StudioChip("Clipe", scope == DesktopVolumeScope.SELECTED_CLIP, onClick = { controller.setVolumeScope(DesktopVolumeScope.SELECTED_CLIP) }, modifier = Modifier.weight(1f))
                StudioChip("Master", scope == DesktopVolumeScope.MASTER, onClick = { controller.setVolumeScope(DesktopVolumeScope.MASTER) }, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                StudioChip("Principal", scope == DesktopVolumeScope.MAIN_TRACK, onClick = { controller.setVolumeScope(DesktopVolumeScope.MAIN_TRACK) }, modifier = Modifier.weight(1f))
                StudioChip("Áudio", scope == DesktopVolumeScope.AUDIO_TRACK, onClick = { controller.setVolumeScope(DesktopVolumeScope.AUDIO_TRACK) }, modifier = Modifier.weight(1f))
                StudioChip("Camada", scope == DesktopVolumeScope.LAYER_TRACK, onClick = { controller.setVolumeScope(DesktopVolumeScope.LAYER_TRACK) }, modifier = Modifier.weight(1f))
            }
        }
    }

    StudioSectionCard("Ganho & Automação") {
        StudioSliderRow(
            label = if (vol.isMuted) "Volume (Mutado)" else "Volume",
            valueText = "${(curGain * 100).roundToInt()}%",
            value = curGain,
            range = 0f..2f,
            onValueChange = { g ->
                controller.updateActiveVolume { v, t ->
                    if (v.keyframes.isNotEmpty()) v.copy(isMuted = false).upsertKeyframe(t, g)
                    else v.copy(isMuted = false, baseGain = g)
                }
            },
            accent = ZorinColors.AccentEmerald
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { controller.updateActiveVolume { v, _ -> v.copy(isMuted = !v.isMuted) } },
                modifier = Modifier.weight(1f).height(34.dp)
            ) {
                Text(if (vol.isMuted) "Desmutar" else "Mutar", fontSize = 11.sp)
            }
            Button(
                onClick = { controller.toggleUniversalKeyframe() },
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.weight(1f).height(34.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text(if (vol.hasKeyframeAt(timeMs)) "Remover ◆" else "Chave ◆ (${vol.keyframes.size})", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    AudioFadeSection(controller)
}

@Composable
private fun SpeedInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val scope by controller.speedScope.collectAsState()
    val rifeUi by controller.speedUiState.collectAsState()
    val (spd, srcMs) = controller.getCurrentSpeedAutomation(state)
    val curSpd = spd.evaluateSpeedAtSource(srcMs)

    StudioSectionCard("Escopo de Velocidade & Chaves ◆") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            StudioChip("Clipe Selecionado", scope == DesktopSpeedScope.SELECTED_CLIP, onClick = { controller.setSpeedScope(DesktopSpeedScope.SELECTED_CLIP) }, modifier = Modifier.weight(1f))
            StudioChip("Projeto Geral", scope == DesktopSpeedScope.PROJECT_GLOBAL, onClick = { controller.setSpeedScope(DesktopSpeedScope.PROJECT_GLOBAL) }, modifier = Modifier.weight(1f))
        }
        StudioSliderRow(
            label = "Velocidade",
            valueText = String.format(Locale.US, "%.2fx", curSpd),
            value = curSpd,
            range = 0.25f..4.0f,
            onValueChange = { s ->
                controller.updateActiveSpeed { a, t ->
                    if (a.keyframes.isNotEmpty()) a.upsertKeyframe(t, s) else a.copy(baseSpeed = s)
                }
            },
            accent = ZorinColors.AccentTeal
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f).forEach { preset ->
                StudioChip(
                    label = "${preset}x",
                    selected = kotlin.math.abs(curSpd - preset) < 0.04f,
                    accent = ZorinColors.AccentTeal,
                    onClick = {
                        controller.updateActiveSpeed { a, t ->
                            if (a.keyframes.isNotEmpty()) a.upsertKeyframe(t, preset) else a.copy(baseSpeed = preset)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Button(
            onClick = { controller.toggleUniversalKeyframe() },
            colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
            modifier = Modifier.fillMaxWidth().height(34.dp)
        ) {
            Text(if (spd.hasKeyframeAt(srcMs)) "Remover Chave de Velocidade ◆" else "Adicionar Chave (Speed Ramp ◆ • ${spd.keyframes.size})", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }

    StudioSectionCard("IA RIFE — Câmera Lenta Ultra-Suave") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            RifeModelVariant.entries.forEach { v ->
                StudioChip(v.shortLabel, rifeUi.selectedRifeVariant == v, ZorinColors.AccentTeal, { controller.selectRifeVariant(v) }, Modifier.weight(1f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(24, 30, 60).forEach { fps ->
                StudioChip("${fps}fps", rifeUi.targetFps == fps, ZorinColors.AccentTeal, { controller.setRifeSlowMoFps(fps) }, Modifier.weight(1f))
            }
        }
        AiModelStatusCard(rifeUi.selectedRifeVariant.shortLabel, rifeUi.currentModelStatus(), ZorinColors.AccentTeal) {
            controller.downloadRifeModel()
        }
        if (rifeUi.isInterpolating) {
            AiWorkingProgressCard(rifeUi.progress, rifeUi.stageText, ZorinColors.AccentTeal) { controller.cancelAiJob(AiFeature.FRAME_INTERPOLATION) }
        } else {
            rifeUi.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runRifeInterpolation(isFpsBoostMode = false) },
                enabled = rifeUi.currentModelStatus() is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Gerar Quadros Suaves (Câmera Lenta IA)", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun FpsBoostInspector(controller: DesktopEditorController) {
    val rifeUi by controller.speedUiState.collectAsState()
    StudioSectionCard("Aumentar FPS com IA (Sem Câmera Lenta)") {
        Text("Eleva a fluidez do vídeo original para 30, 60 ou 120 FPS reais via fluxo óptico RIFE ONNX.", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            RifeModelVariant.entries.forEach { v ->
                StudioChip(v.shortLabel, rifeUi.selectedRifeVariant == v, ZorinColors.AccentCyan, { controller.selectRifeVariant(v) }, Modifier.weight(1f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(30, 60, 120).forEach { fps ->
                StudioChip("${fps} FPS", rifeUi.fpsBoostTargetFps == fps, ZorinColors.AccentCyan, { controller.setRifeBoostFps(fps) }, Modifier.weight(1f))
            }
        }
        AiModelStatusCard(rifeUi.selectedRifeVariant.shortLabel, rifeUi.currentModelStatus(), ZorinColors.AccentCyan) {
            controller.downloadRifeModel()
        }
        if (rifeUi.isInterpolating) {
            AiWorkingProgressCard(rifeUi.progress, rifeUi.stageText, ZorinColors.AccentCyan) { controller.cancelAiJob(AiFeature.FRAME_INTERPOLATION) }
        } else {
            rifeUi.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runRifeInterpolation(isFpsBoostMode = true) },
                enabled = rifeUi.currentModelStatus() is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Elevar Vídeo para ${rifeUi.fpsBoostTargetFps} FPS", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = { controller.removeRife() }, modifier = Modifier.fillMaxWidth().height(32.dp)) {
                Text("Remover Interpolação RIFE", fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun VoiceFxInspector(controller: DesktopEditorController) {
    val fxUi by controller.voiceFxState.collectAsState()
    StudioSectionCard("Efeitos de Voz (Duração Sincronizada WSOLA)") {
        StudioSliderRow("Intensidade", "${(fxUi.intensity * 100).roundToInt()}%", fxUi.intensity, 0.1f..1f, { controller.setVoiceFxIntensity(it) }, ZorinColors.AccentPurple)
        if (fxUi.isProcessing) {
            AiWorkingProgressCard(fxUi.progress, fxUi.statusText, ZorinColors.AccentPurple) { controller.cancelAiJob(AiFeature.VOICE_FX) }
        } else {
            fxUi.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                VoiceEffectType.entries.forEach { fx ->
                    StudioChip(
                        label = fx.label,
                        selected = fxUi.selectedEffect == fx,
                        accent = ZorinColors.AccentPurple,
                        onClick = { controller.applyVoiceEffect(fx) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceAiInspector(controller: DesktopEditorController) {
    val ui by controller.voiceAiState.collectAsState()
    StudioSectionCard("Aprimorar Voz com IA (MossFormer2-SE-48K)") {
        Text("Remove ruído de fundo, vento e eco preservando voz natural em 48 kHz.", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        AiModelStatusCard("MossFormer2 (94 MB)", ui.modelStatus, ZorinColors.AccentCyan) { controller.downloadMossFormerModel() }
        StudioSliderRow("Mistura (Dry/Wet)", "${(ui.mixAmount * 100).roundToInt()}%", ui.mixAmount, 0.1f..1f, { controller.setVoiceAiMix(it) })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Realce de Clareza Vocal", color = ZorinColors.TextSecondary, fontSize = 12.sp)
            Switch(checked = ui.speechBoost, onCheckedChange = { controller.setVoiceAiSpeechBoost(it) })
        }
        if (ui.isProcessing) {
            AiWorkingProgressCard(ui.processingProgress, ui.processingStage, ZorinColors.AccentCyan) { controller.cancelAiJob(AiFeature.VOICE_ENHANCE) }
        } else {
            ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runVoiceEnhance() },
                enabled = ui.modelStatus is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Aprimorar Voz do Clipe", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun StemsInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val ui by controller.stemState.collectAsState()
    val activeStems = controller.resolveActiveAudioTarget(state)?.stems

    StudioSectionCard("Separar 4 Faixas com IA (SCNet)") {
        Text("Separa Voz, Bateria, Baixo e Outros em processo isolado seguro para 8 GB de RAM.", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            ScNetModelVariant.entries.forEach { v ->
                StudioChip(v.label, ui.selectedVariant == v, ZorinColors.AccentEmerald, { controller.selectScNetVariant(v) }, Modifier.fillMaxWidth())
            }
        }
        AiModelStatusCard(ui.selectedVariant.shortLabel, ui.currentModelStatus(), ZorinColors.AccentEmerald) { controller.downloadScNetModel() }
        if (ui.isSeparating) {
            AiWorkingProgressCard(ui.separationProgress, ui.separationStage, ZorinColors.AccentEmerald) { controller.cancelAiJob(AiFeature.STEMS) }
        } else {
            ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runStemSeparation() },
                enabled = ui.currentModelStatus() is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Separar em 4 Faixas", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    if (activeStems != null) {
        StudioSectionCard("Mixer das 4 Faixas Separadas") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Manter Áudio Original", color = ZorinColors.TextSecondary, fontSize = 11.sp)
                Switch(checked = activeStems.keepOriginalAudio, onCheckedChange = { controller.setScNetKeepOriginal(it) })
            }
            StemKind.entries.forEach { kind ->
                val s = activeStems.stem(kind)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(kind.label, color = ZorinColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            StudioChip("M", s.volumeAutomation.isMuted, ZorinColors.AccentRed, { controller.toggleStemMute(kind) })
                            StudioChip("S", s.isSolo, ZorinColors.AccentAmber, { controller.toggleStemSolo(kind) })
                        }
                    }
                    StudioSliderRow("Nível", "${(s.volumeAutomation.baseGain * 100).roundToInt()}%", s.volumeAutomation.baseGain, 0f..2f, { controller.updateStemGain(kind, it) }, ZorinColors.AccentEmerald)
                }
            }
        }
    }
}

@Composable
private fun CutoutInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val ui by controller.bgRemovalState.collectAsState()
    val activeCutout = controller.resolveActiveVisualTarget(state)?.cutout

    StudioSectionCard("Recortar Fundo com IA (Pessoa + Objetos)") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            BgRemovalModelVariant.entries.forEach { v ->
                StudioChip(v.shortLabel, ui.selectedVariant == v, ZorinColors.AccentPink, { controller.selectBgVariant(v) }, Modifier.weight(1f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(12, 20, 24, 30).forEach { fps ->
                StudioChip("${fps}fps", ui.videoFps == fps, ZorinColors.AccentPink, { controller.setBgFps(fps) }, Modifier.weight(1f))
            }
        }
        StudioSliderRow("Suavidade da Borda", "${(ui.edgeSoftness * 100).roundToInt()}%", ui.edgeSoftness, 0.05f..1f, { controller.setBgSoftness(it) }, ZorinColors.AccentPink)
        AiModelStatusCard(ui.selectedVariant.shortLabel, ui.currentModelStatus(), ZorinColors.AccentPink) { controller.downloadBgModel() }
        if (ui.isProcessing) {
            AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentPink) { controller.cancelAiJob(AiFeature.BG_REMOVAL) }
        } else {
            ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runBgRemoval() },
                enabled = ui.currentModelStatus() is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Recortar Fundo Agora", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    if (activeCutout != null) {
        StudioSectionCard("Cenário / Chroma Key Atrás do Recorte") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    StudioChip("Transparente", activeCutout.bgMode == CutoutBackgroundMode.TRANSPARENT, ZorinColors.AccentPink, { controller.setCutoutBgMode(CutoutBackgroundMode.TRANSPARENT) }, Modifier.weight(1f))
                    StudioChip("Desfocar", activeCutout.bgMode == CutoutBackgroundMode.BLUR, ZorinColors.AccentPink, { controller.setCutoutBgMode(CutoutBackgroundMode.BLUR) }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    StudioChip("Chroma / Cor", activeCutout.bgMode == CutoutBackgroundMode.SOLID_COLOR, ZorinColors.AccentPink, { controller.setCutoutBgMode(CutoutBackgroundMode.SOLID_COLOR) }, Modifier.weight(1f))
                    StudioChip("Foto Cenário", activeCutout.bgMode == CutoutBackgroundMode.CUSTOM_IMAGE, ZorinColors.AccentPink, { controller.pickCutoutBgImage() }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0xFF00D148L, 0xFF0066FFL, 0xFF10131AL, 0xFFFFFFFFL, 0xFFFF2E63L, 0xFF7B2FFFL).forEach { col ->
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(col))
                                .border(1.dp, ZorinColors.Border, CircleShape)
                                .clickable { controller.setCutoutBgColor(col) }
                        )
                    }
                }
                OutlinedButton(onClick = { controller.removeBgCutout() }, modifier = Modifier.fillMaxWidth().height(32.dp)) {
                    Text("Remover Recorte de Fundo", color = ZorinColors.AccentRed, fontSize = 11.sp)
                }
            }
        }
    }
}

/** How often the Luz 3D panel checks again that the analysed depth map is still on disk. */
private const val DEPTH_RECHECK_MS = 2_000L

@Composable
private fun RelightInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val ui by controller.relightState.collectAsState()
    val relight = controller.resolveActiveRelightData(state)
    val selectedLight = relight?.lights?.firstOrNull { it.id == ui.selectedLightId } ?: relight?.lights?.firstOrNull()
    // A file check, done again at once when the clip points at other files and every couple of seconds while the panel
    // is open (the analysis folder can be deleted meanwhile).
    val depthKeys = arrayOf<Any?>(relight?.hasAiDepthMap, relight?.isVideoSequence, relight?.depthImagePath, relight?.frameDir, relight?.startFrameIndex, relight?.frameCount)
    val depthMissingState = remember(*depthKeys) { mutableStateOf(DesktopRelightDepth.isAnalysedDepthMissing(relight)) }
    LaunchedEffect(*depthKeys) {
        while (true) {
            kotlinx.coroutines.delay(DEPTH_RECHECK_MS)
            depthMissingState.value = DesktopRelightDepth.isAnalysedDepthMissing(relight)
        }
    }
    val depthMissing = depthMissingState.value

    StudioSectionCard("Presets de Iluminação 3D (Arraste as luzes no vídeo!)") {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            RelightPreset.entries.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { preset ->
                        StudioChip(preset.label, false, ZorinColors.AccentAmber, { controller.applyRelightPreset(preset) }, Modifier.weight(1f))
                    }
                }
            }
        }
    }

    StudioSectionCard("Mapa de Profundidade 3D IA (Depth Anything V2)") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            RelightDepthModelVariant.entries.forEach { v ->
                StudioChip(v.shortLabel, ui.selectedVariant == v, ZorinColors.AccentAmber, { controller.selectRelightVariant(v) }, Modifier.weight(1f))
            }
        }
        AiModelStatusCard(ui.selectedVariant.shortLabel, ui.currentModelStatus(), ZorinColors.AccentAmber) { controller.downloadRelightModel() }
        if (ui.isAnalyzing) {
            AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentAmber) { controller.cancelAiJob(AiFeature.RELIGHT) }
        } else {
            ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            if (depthMissing) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ZorinColors.AccentAmber.copy(alpha = 0.12f))
                        .border(1.dp, ZorinColors.AccentAmber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Warning, null, tint = ZorinColors.AccentAmber, modifier = Modifier.size(16.dp))
                    // The action is the button right below ("Recalcular Profundidade 3D").
                    Text(
                        "Mapa de profundidade não encontrado. A luz usa um relevo aproximado até você recalcular a profundidade.",
                        color = ZorinColors.AccentAmber,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Button(
                onClick = { controller.runRelightDepthAnalysis() },
                enabled = ui.currentModelStatus() is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text(if (relight?.hasAiDepthMap == true) "Recalcular Profundidade 3D" else "Mapear Profundidade 3D (IA)", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    if (relight != null) {
        StudioSectionCard("Fontes de Luz (${relight.lights.size}/${RelightData.MAX_LIGHTS})") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                relight.lights.forEach { l ->
                    StudioChip(l.name, l.id == selectedLight?.id, Color(l.colorArgb), { controller.selectRelightLight(l.id) }, Modifier.weight(1f))
                }
                if (relight.lights.size < RelightData.MAX_LIGHTS) {
                    StudioChip("+ Luz", false, ZorinColors.AccentAmber, { controller.addRelightLight() })
                }
            }
            if (selectedLight != null) {
                val swatches = listOf(0xFFFFE5C8L, 0xFF00E5FFL, 0xFFFF2EA8L, 0xFFFFA53BL, 0xFF8B3DFFL, 0xFF3898FFL, 0xFF00E676L)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    swatches.forEach { col ->
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color(col))
                                .border(if (selectedLight.colorArgb == col) 2.dp else 1.dp, Color.White, CircleShape)
                                .clickable {
                                    controller.mutateActiveRelight { r ->
                                        r.copy(lights = r.lights.map { if (it.id == selectedLight.id) it.copy(colorArgb = col) else it })
                                    }
                                }
                        )
                    }
                }
                StudioSliderRow("Intensidade", "${(selectedLight.intensity * 100).roundToInt()}%", selectedLight.intensity, 0f..2.5f, { v ->
                    controller.mutateActiveRelight { r -> r.copy(lights = r.lights.map { if (it.id == selectedLight.id) it.copy(intensity = v) else it }) }
                }, ZorinColors.AccentAmber)
                StudioSliderRow("Alcance", "${(selectedLight.radius * 100).roundToInt()}%", selectedLight.radius, 0.15f..1.6f, { v ->
                    controller.mutateActiveRelight { r -> r.copy(lights = r.lights.map { if (it.id == selectedLight.id) it.copy(radius = v) else it }) }
                }, ZorinColors.AccentAmber)
                StudioSliderRow("Profundidade Z", String.format(Locale.US, "%.2f", selectedLight.z), selectedLight.z, 0.05f..1.4f, { v ->
                    controller.mutateActiveRelight { r -> r.copy(lights = r.lights.map { if (it.id == selectedLight.id) it.copy(z = v) else it }) }
                }, ZorinColors.AccentAmber)
            }
            StudioSliderRow("Luz Ambiente", "${(relight.ambientLevel * 100).roundToInt()}%", relight.ambientLevel, 0.15f..1.4f, { v ->
                controller.mutateActiveRelight { it.copy(ambientLevel = v) }
            }, ZorinColors.AccentAmber)
            StudioSliderRow("Relevo 3D", String.format(Locale.US, "%.2f", relight.reliefStrength), relight.reliefStrength, 0.2f..2.5f, { v ->
                controller.mutateActiveRelight { it.copy(reliefStrength = v) }
            }, ZorinColors.AccentAmber)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { controller.toggleRelightHandles() }, modifier = Modifier.weight(1f).height(32.dp), contentPadding = PaddingValues(0.dp)) {
                    Text(if (ui.showLightHandlesOnPreview) "Ocultar Pinos" else "Mostrar Pinos", fontSize = 11.sp)
                }
                OutlinedButton(onClick = { controller.removeRelight() }, modifier = Modifier.weight(1f).height(32.dp), contentPadding = PaddingValues(0.dp)) {
                    Text("Desativar Luz", color = ZorinColors.AccentRed, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun CaptionsInspector(controller: DesktopEditorController) {
    val ui by controller.captionState.collectAsState()
    StudioSectionCard("Legendas Automáticas IA (Whisper PT-BR)") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            WhisperModelVariant.entries.forEach { v ->
                StudioChip(v.shortLabel, ui.selectedVariant == v, ZorinColors.AccentCyan, { controller.selectWhisperVariant(v) }, Modifier.weight(1f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            CaptionLanguage.entries.forEach { l ->
                StudioChip(l.label, ui.language == l, ZorinColors.AccentCyan, { controller.selectCaptionLanguage(l) }, Modifier.weight(1f))
            }
        }
        AiModelStatusCard(ui.selectedVariant.shortLabel, ui.currentModelStatus(), ZorinColors.AccentCyan) { controller.downloadWhisperModel() }
        StudioSliderRow("Palavras por Bloco", "${ui.maxWordsPerCaption}", ui.maxWordsPerCaption.toFloat(), 2f..10f, { controller.setCaptionMaxWords(it.roundToInt()) })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("TUDO MAIÚSCULO", color = ZorinColors.TextSecondary, fontSize = 11.sp)
            Switch(checked = ui.uppercase, onCheckedChange = { controller.setCaptionUppercase(it) })
        }
        if (ui.isTranscribing) {
            AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentCyan) { controller.cancelAiJob(AiFeature.CAPTIONS) }
        } else {
            ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runAutoCaptions() },
                enabled = ui.currentModelStatus() is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Transcrever & Criar Legendas IA", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = { controller.clearAutoCaptions() }, modifier = Modifier.fillMaxWidth().height(32.dp)) {
                Text("Limpar Faixa de Legendas", color = ZorinColors.AccentRed, fontSize = 11.sp)
            }
        }
    }

    StudioSectionCard("Estilos Virais (CapCut / Reels)") {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            CaptionStylePreset.entries.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { p ->
                        StudioChip(p.label, ui.stylePreset == p, ZorinColors.AccentAmber, { controller.selectCaptionPreset(p) }, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartCutInspector(controller: DesktopEditorController) {
    val ui by controller.smartCutState.collectAsState()
    val state by controller.projectState.collectAsState()

    StudioSectionCard("Corte Inteligente & Ritmo") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            SmartCutMode.entries.forEach { m ->
                StudioChip(m.label, ui.mode == m, ZorinColors.AccentAmber, { controller.selectSmartCutMode(m) }, Modifier.weight(1f))
            }
        }
    }

    if (ui.mode == SmartCutMode.SILENCE_CUT) {
        StudioSectionCard("Remover Silêncios (Silero VAD v5)") {
            AiModelStatusCard("Silero VAD v5 (2,2 MB)", ui.vadModelStatus, ZorinColors.AccentEmerald) { controller.downloadSileroVadModel() }
            StudioSliderRow("Sensibilidade de Fala", "${(ui.speechThreshold * 100).roundToInt()}%", ui.speechThreshold, 0.15f..0.85f, { controller.setVadThreshold(it) }, ZorinColors.AccentEmerald)
            StudioSliderRow("Silêncio Mínimo", "${ui.minSilenceMs} ms", ui.minSilenceMs.toFloat(), 200f..1500f, { controller.setMinSilenceMs(it.toLong()) }, ZorinColors.AccentEmerald)
            StudioSliderRow("Margem de Respiro", "${ui.paddingMs} ms", ui.paddingMs.toFloat(), 0f..300f, { controller.setSpeechPaddingMs(it.toLong()) }, ZorinColors.AccentEmerald)

            if (ui.isAnalyzing) {
                AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentEmerald) { controller.cancelAiJob(AiFeature.SMART_CUT) }
            } else {
                ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
                Button(
                    onClick = { controller.runSilenceDetection() },
                    enabled = ui.vadModelStatus is AiModelStatus.Ready,
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                    modifier = Modifier.fillMaxWidth().height(36.dp)
                ) {
                    Text("Analisar Silêncios com Silero VAD", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                ui.lastSilenceResult?.let { res ->
                    Text("Encontradas ${res.silenceCount} pausas (${String.format(Locale.US, "%.1f", res.removedDurationMs / 1000f)}s economizados).", color = ZorinColors.AccentEmerald, fontSize = 11.sp)
                    Button(
                        onClick = { controller.applySilenceJumpCuts() },
                        colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) {
                        Text("Aplicar Cortes Automáticos (${res.keepIntervals.size} trechos)", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    } else {
        StudioSectionCard("Auto-Batidas & BPM Musical") {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                BeatDensityMode.entries.forEach { d ->
                    StudioChip(d.label, ui.beatDensity == d, ZorinColors.AccentAmber, { controller.selectBeatDensity(d) }, Modifier.weight(1f))
                }
            }
            if (ui.isAnalyzing) {
                AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentAmber) { controller.cancelAiJob(AiFeature.SMART_CUT) }
            } else {
                ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
                Button(
                    onClick = { controller.runBeatDetection() },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                    modifier = Modifier.fillMaxWidth().height(36.dp)
                ) {
                    Text("Detectar Batidas & BPM", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                if (state.beatMarkersMs.isNotEmpty()) {
                    Text("${state.beatMarkersMs.size} marcadores dourados ativos na timeline.", color = ZorinColors.AccentAmber, fontSize = 11.sp)
                    Button(
                        onClick = { controller.cutMainTrackOnBeats() },
                        colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) {
                        Text("Cortar Vídeo nas Batidas", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = { controller.clearBeatMarkers() }, modifier = Modifier.fillMaxWidth().height(32.dp)) {
                        Text("Limpar Marcadores", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun EnhanceInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val ui by controller.enhanceState.collectAsState()
    val enhance = controller.resolveActiveEnhanceData(state) ?: VideoEnhanceData()

    StudioSectionCard("Estúdio de Qualidade & Super-Resolução IA") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            EnhancePanelTab.entries.forEach { tab ->
                StudioChip(tab.label, ui.activeTab == tab, ZorinColors.AccentEmerald, { controller.selectEnhanceTab(tab) }, Modifier.weight(1f))
            }
        }
        StudioChip(
            label = if (ui.compareOriginal) "Mostrando: ORIGINAL (Antes)" else "Comparar Antes / Depois",
            selected = ui.compareOriginal,
            accent = ZorinColors.AccentAmber,
            onClick = { controller.toggleCompareOriginalEnhance() },
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (ui.activeTab == EnhancePanelTab.COLOR_STUDIO) {
        StudioSectionCard("Presets de Cor (1 Clique)") {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                ColorGradePreset.entries.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        row.forEach { p ->
                            StudioChip(p.label, enhance.preset == p, ZorinColors.AccentEmerald, { controller.applyColorPreset(p) }, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        StudioSectionCard("Ajuste Fino de Cor & Nitidez") {
            StudioSliderRow("Brilho", "${(enhance.brightness * 100).roundToInt()}", enhance.brightness, -1f..1f, { v -> controller.mutateActiveEnhance { it.copy(enabled = true, brightness = v) } }, ZorinColors.AccentEmerald)
            StudioSliderRow("Contraste", "${(enhance.contrast * 100).roundToInt()}", enhance.contrast, -1f..1f, { v -> controller.mutateActiveEnhance { it.copy(enabled = true, contrast = v) } }, ZorinColors.AccentEmerald)
            StudioSliderRow("Saturação", "${(enhance.saturation * 100).roundToInt()}", enhance.saturation, -1f..1f, { v -> controller.mutateActiveEnhance { it.copy(enabled = true, saturation = v) } }, ZorinColors.AccentEmerald)
            StudioSliderRow("Temperatura", "${(enhance.temperature * 100).roundToInt()}", enhance.temperature, -1f..1f, { v -> controller.mutateActiveEnhance { it.copy(enabled = true, temperature = v) } }, ZorinColors.AccentAmber)
            StudioSliderRow("Nitidez (Unsharp)", "${(enhance.sharpness * 100).roundToInt()}%", enhance.sharpness, 0f..1f, { v -> controller.mutateActiveEnhance { it.copy(enabled = true, sharpness = v) } }, ZorinColors.AccentCyan)
            StudioSliderRow("Vinheta", "${(enhance.vignette * 100).roundToInt()}%", enhance.vignette, 0f..1f, { v -> controller.mutateActiveEnhance { it.copy(enabled = true, vignette = v) } }, ZorinColors.AccentPurple)
        }
    } else {
        StudioSectionCard("Super-Resolução IA (Real-ESRGAN / Swin2SR)") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                SuperResModelVariant.entries.forEach { v ->
                    StudioChip(v.shortLabel, ui.selectedVariant == v, ZorinColors.AccentEmerald, { controller.selectSuperResVariant(v) }, Modifier.weight(1f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(8, 12, 18, 24).forEach { fps ->
                    StudioChip("${fps}fps", ui.videoFps == fps, ZorinColors.AccentEmerald, { controller.setEnhanceFps(fps) }, Modifier.weight(1f))
                }
            }
            AiModelStatusCard(ui.selectedVariant.shortLabel, ui.currentModelStatus(), ZorinColors.AccentEmerald) { controller.downloadSuperResModel() }
            if (ui.isProcessing) {
                AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentEmerald) { controller.cancelAiJob(AiFeature.ENHANCE) }
            } else {
                ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
                Button(
                    onClick = { controller.runSuperResolution() },
                    enabled = ui.currentModelStatus() is AiModelStatus.Ready,
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                    modifier = Modifier.fillMaxWidth().height(36.dp)
                ) {
                    Text("Melhorar Resolução com IA", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                if (enhance.hasUpscaledMedia()) {
                    OutlinedButton(onClick = { controller.removeUpscale() }, modifier = Modifier.fillMaxWidth().height(32.dp)) {
                        Text("Remover Upscale IA", color = ZorinColors.AccentRed, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReframeInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val ui by controller.reframeState.collectAsState()
    val reframe = controller.resolveActiveReframeData(state)

    StudioSectionCard("Auto-Enquadramento & Rastreamento Facial (YuNet IA)") {
        Text("Mantém o rosto sempre centralizado ao converter vídeos 16:9 para Reels/TikTok 9:16 com estabilização gimbal.", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        AiModelStatusCard("OpenCV YuNet Face (0,23 MB)", ui.modelStatus, ZorinColors.AccentCyan) { controller.downloadYuNetModel() }

        Text("Estilo de Enquadramento:", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
            ReframeFramingMode.entries.forEach { m ->
                StudioChip(m.label, ui.framingMode == m, ZorinColors.AccentCyan, { controller.selectReframeFramingMode(m) }, Modifier.weight(1f))
            }
        }

        Text("Suavidade do Gimbal:", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
            ReframeSmoothness.entries.forEach { s ->
                StudioChip(s.label, ui.smoothness == s, ZorinColors.AccentTeal, { controller.selectReframeSmoothness(s) }, Modifier.weight(1f))
            }
        }

        if (ui.isTracking) {
            AiWorkingProgressCard(ui.progress, ui.stageText, ZorinColors.AccentCyan) { controller.cancelAiJob(AiFeature.REFRAME) }
        } else {
            ui.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp) }
            Button(
                onClick = { controller.runAutoReframe() },
                enabled = ui.modelStatus is AiModelStatus.Ready,
                colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                modifier = Modifier.fillMaxWidth().height(36.dp)
            ) {
                Text("Rastrear Rosto & Enquadrar IA", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (reframe != null) {
            StudioSliderRow("Zoom Manual Extra", String.format(Locale.US, "%.2fx", reframe.manualZoomBoost), reframe.manualZoomBoost, 1f..2f, { controller.setReframeManualZoom(it) })
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { controller.toggleReframeEnabled() }, modifier = Modifier.weight(1f).height(32.dp), contentPadding = PaddingValues(0.dp)) {
                    Text(if (reframe.enabled) "Pausar Enquad." else "Ativar Enquad.", fontSize = 11.sp)
                }
                OutlinedButton(onClick = { controller.removeReframe() }, modifier = Modifier.weight(1f).height(32.dp), contentPadding = PaddingValues(0.dp)) {
                    Text("Remover", color = ZorinColors.AccentRed, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun TransitionInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    var selectedCategory by remember { mutableStateOf(TransitionCategory.BASICAS) }

    if (state.mainClips.size < 2) {
        StudioSectionCard("Transições entre Mídias") {
            Text(
                "Adicione pelo menos 2 vídeos/fotos (ou divida um clipe com S) na Trilha Principal para aplicar transições entre os cortes.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val selIdx = (state.selection as? SelectionTarget.MainClipTarget)
        ?.let { target -> state.mainClips.indexOfFirst { it.id == target.clipId } }
        ?.takeIf { it in 0 until state.mainClips.lastIndex }
        ?: 0
    val fromClip = state.mainClips[selIdx]
    val toClip = state.mainClips[selIdx + 1]
    val activeTrans = fromClip.transitionOut ?: ClipTransition()
    LaunchedEffect(fromClip.id) {
        if (activeTrans.isActive()) selectedCategory = activeTrans.type.category
    }

    StudioSectionCard("Corte Selecionado (${selIdx + 1}/${state.mainClips.lastIndex})") {
        Text(
            "${fromClip.displayName}  →  ${toClip.displayName}",
            color = ZorinColors.AccentCyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        if (state.mainClips.size > 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { if (selIdx > 0) controller.selectTransitionCut(selIdx - 1) },
                    enabled = selIdx > 0,
                    modifier = Modifier.weight(1f).height(30.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("◀ Corte Anterior", fontSize = 10.sp)
                }
                OutlinedButton(
                    onClick = { if (selIdx + 1 < state.mainClips.lastIndex) controller.selectTransitionCut(selIdx + 1) },
                    enabled = selIdx + 1 < state.mainClips.lastIndex,
                    modifier = Modifier.weight(1f).height(30.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Próximo Corte ▶", fontSize = 10.sp)
                }
            }
        }
    }

    StudioSectionCard("Estilo da Transição") {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            TransitionCategory.entries.forEach { cat ->
                StudioChip(label = cat.label, selected = selectedCategory == cat, onClick = { selectedCategory = cat })
            }
        }

        val presets = ClipTransitionType.entries.filter { it.category == selectedCategory && it != ClipTransitionType.NONE }
        val rows = presets.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    pair.forEach { preset ->
                        val isSel = activeTrans.type == preset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) ZorinColors.Signal else ZorinColors.BgElevated)
                                .clickable {
                                    val dur = activeTrans.durationMs.coerceIn(ClipTransition.MIN_DURATION_MS, ClipTransition.MAX_DURATION_MS)
                                    controller.setMainClipTransition(fromClip.id, ClipTransition(preset, dur))
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                preset.label,
                                color = if (isSel) ZorinColors.OnSignal else ZorinColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        if (activeTrans.isActive()) {
            val sec = activeTrans.durationMs / 1000f
            StudioSliderRow(
                label = "Duração",
                valueText = String.format(Locale.US, "%.2fs", sec),
                value = activeTrans.durationMs.toFloat(),
                range = ClipTransition.MIN_DURATION_MS.toFloat()..ClipTransition.MAX_DURATION_MS.toFloat(),
                onValueChange = { ms ->
                    controller.setMainClipTransition(fromClip.id, activeTrans.copy(durationMs = ms.roundToInt().toLong()))
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { controller.applyTransitionToAllCuts(activeTrans) },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("Aplicar em Todos", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { controller.setMainClipTransition(fromClip.id, null) },
                    border = BorderStroke(1.dp, ZorinColors.Border),
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("Remover", color = ZorinColors.AccentRed, fontSize = 11.sp)
                }
            }
        }
    }
}

private enum class AnimTab(val label: String) {
    IN("Entrada"),
    OUT("Saída"),
    LOOP("Loop")
}

@Composable
private fun AnimationInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val found = state.selectedOverlayItem()
    var activeTab by remember { mutableStateOf(AnimTab.IN) }

    if (found == null) {
        StudioSectionCard("Animação de Texto & Camada") {
            Text(
                "Selecione um Texto, Foto ou Vídeo em alguma Camada na linha do tempo para aplicar animações de Entrada, Saída e Loop.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val (_, item) = found
    val anim = item.animation

    StudioSectionCard("Alvo: ${item.displayName}") {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
            AnimTab.entries.forEach { tab ->
                val accent = when (tab) {
                    AnimTab.IN -> ZorinColors.AccentCyan
                    AnimTab.OUT -> ZorinColors.AccentAmber
                    AnimTab.LOOP -> ZorinColors.AccentPink
                }
                StudioChip(tab.label, activeTab == tab, accent, { activeTab = tab }, Modifier.weight(1f))
            }
        }

        when (activeTab) {
            AnimTab.IN, AnimTab.OUT -> {
                val isOut = activeTab == AnimTab.OUT
                val currentType = if (isOut) anim.outType else anim.inType
                val currentDurMs = if (isOut) anim.outDurationMs else anim.inDurationMs
                val accent = if (isOut) ZorinColors.AccentAmber else ZorinColors.AccentCyan
                val presets = OverlayInOutAnimType.entries.filter {
                    !it.textOnly || item.type == OverlayType.TEXT
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    presets.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                            pair.forEach { preset ->
                                val isSel = currentType == preset
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (isSel) accent.copy(alpha = 0.22f) else ZorinColors.BgElevated)
                                        .border(1.dp, if (isSel) accent else ZorinColors.Border, RoundedCornerShape(7.dp))
                                        .clickable {
                                            val updated = if (isOut) anim.copy(outType = preset) else anim.copy(inType = preset)
                                            controller.setSelectedOverlayAnimation(updated)
                                        }
                                        .padding(horizontal = 6.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        preset.label,
                                        color = if (isSel) accent else ZorinColors.TextPrimary,
                                        fontSize = 10.sp,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }

                if (currentType != OverlayInOutAnimType.NONE) {
                    StudioSliderRow(
                        label = if (isOut) "Duração da Saída" else "Duração da Entrada",
                        valueText = String.format(Locale.US, "%.2fs", currentDurMs / 1000f),
                        value = currentDurMs.toFloat(),
                        range = 150f..2500f,
                        onValueChange = { ms ->
                            val v = ms.roundToInt().toLong()
                            val updated = if (isOut) anim.copy(outDurationMs = v) else anim.copy(inDurationMs = v)
                            controller.setSelectedOverlayAnimation(updated)
                        }
                    )
                }
            }

            AnimTab.LOOP -> {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    OverlayLoopAnimType.entries.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                            pair.forEach { preset ->
                                val isSel = anim.loopType == preset
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (isSel) ZorinColors.AccentPink.copy(alpha = 0.22f) else ZorinColors.BgElevated)
                                        .border(1.dp, if (isSel) ZorinColors.AccentPink else ZorinColors.Border, RoundedCornerShape(7.dp))
                                        .clickable { controller.setSelectedOverlayAnimation(anim.copy(loopType = preset)) }
                                        .padding(horizontal = 6.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        preset.label,
                                        color = if (isSel) ZorinColors.AccentPink else ZorinColors.TextPrimary,
                                        fontSize = 10.sp,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }

                if (anim.loopType != OverlayLoopAnimType.NONE) {
                    StudioSliderRow(
                        label = "Velocidade do Loop",
                        valueText = String.format(Locale.US, "%.1fx", anim.loopSpeed),
                        value = anim.loopSpeed,
                        range = 0.3f..2.5f,
                        onValueChange = { spd ->
                            controller.setSelectedOverlayAnimation(anim.copy(loopSpeed = spd))
                        }
                    )
                }
            }
        }

        if (anim.isActive()) {
            OutlinedButton(
                onClick = { controller.setSelectedOverlayAnimation(OverlayAnimationConfig()) },
                border = BorderStroke(1.dp, ZorinColors.Border),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Text("Limpar Animações", color = ZorinColors.AccentRed, fontSize = 11.sp)
            }
        }
    }
}

