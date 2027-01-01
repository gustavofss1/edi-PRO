package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.model.*
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoEffectsInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val target = controller.resolveVisualFxTarget(state)
    var selectedCategory by remember(state.selection) {
        mutableStateOf(target?.videoEffect?.type?.takeIf { it != VideoEffectType.NONE }?.category ?: VideoEffectCategory.RETRO_GLITCH)
    }

    if (target == null) {
        StudioSectionCard("Efeitos de Vídeo") {
            Text(
                "Importe um vídeo ou foto (ou selecione uma camada) para aplicar efeitos visuais.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val fx = target.videoEffect

    StudioSectionCard("Alvo: ${target.label}") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            VideoEffectCategory.entries.forEach { cat ->
                StudioChip(cat.label, selectedCategory == cat, ZorinColors.AccentCyan, { selectedCategory = cat })
            }
        }

        val presets = VideoEffectType.entries.filter { it.category == selectedCategory && it != VideoEffectType.NONE }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            presets.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    pair.forEach { preset ->
                        val isSel = fx.type == preset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) ZorinColors.Signal else ZorinColors.BgElevated)
                                .clickable {
                                    val updated = if (fx.type == preset) {
                                        VideoEffectConfig()
                                    } else {
                                        fx.copy(type = preset, intensity = fx.intensity.coerceAtLeast(0.55f))
                                    }
                                    controller.setSelectedVideoEffect(updated)
                                }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                preset.label,
                                color = if (isSel) ZorinColors.OnSignal else ZorinColors.TextPrimary,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        if (fx.isActive()) {
            StudioSliderRow(
                label = "Intensidade",
                valueText = "${(fx.intensity * 100f).roundToInt()}%",
                value = fx.intensity,
                range = 0.05f..1.0f,
                onValueChange = { controller.setSelectedVideoEffect(fx.copy(intensity = it), recordUndo = false) }
            )
            if (fx.type.isTimeVarying) {
                StudioSliderRow(
                    label = "Velocidade",
                    valueText = String.format(Locale.US, "%.1fx", fx.speed),
                    value = fx.speed,
                    range = 0.3f..2.5f,
                    accent = ZorinColors.AccentTeal,
                    onValueChange = { controller.setSelectedVideoEffect(fx.copy(speed = it), recordUndo = false) }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                if (!target.isOverlay && state.mainClips.size > 1) {
                    Button(
                        onClick = { controller.applyVideoEffectToAllMainClips(fx) },
                        colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("Aplicar em Todos", color = ZorinColors.OnSignal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = { controller.setSelectedVideoEffect(VideoEffectConfig()) },
                    border = BorderStroke(1.dp, ZorinColors.Border),
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("Remover Efeito", color = ZorinColors.AccentRed, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun MaskInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val target = controller.resolveVisualFxTarget(state)

    if (target == null) {
        StudioSectionCard("Máscara Geométrica") {
            Text(
                "Selecione um clipe na faixa principal ou uma camada para recortar com máscara.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val mask = target.mask

    StudioSectionCard("Alvo: ${target.label}") {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            MaskShapeType.entries.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                    pair.forEach { shape ->
                        val isSel = mask.shape == shape
                        StudioChip(
                            label = shape.label,
                            selected = isSel,
                            accent = ZorinColors.AccentPurple,
                            onClick = {
                                val next = if (shape == MaskShapeType.NONE) {
                                    MaskConfig()
                                } else {
                                    mask.copy(shape = shape)
                                }
                                controller.setSelectedMask(next)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        // Quick 1-click presets
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
            StudioChip(
                label = "PiP Círculo",
                selected = false,
                accent = ZorinColors.AccentCyan,
                onClick = {
                    controller.setSelectedMask(
                        MaskConfig(shape = MaskShapeType.CIRCLE, centerX = 0.5f, centerY = 0.5f, scaleX = 0.62f, scaleY = 0.62f, feather = 0.05f)
                    )
                },
                modifier = Modifier.weight(1f)
            )
            StudioChip(
                label = "Divisão 50/50",
                selected = false,
                accent = ZorinColors.AccentCyan,
                onClick = {
                    controller.setSelectedMask(
                        MaskConfig(shape = MaskShapeType.SPLIT, centerX = 0.5f, centerY = 0.5f, rotationDeg = 0f, feather = 0.02f)
                    )
                },
                modifier = Modifier.weight(1f)
            )
            StudioChip(
                label = "Faixa Cinema",
                selected = false,
                accent = ZorinColors.AccentCyan,
                onClick = {
                    controller.setSelectedMask(
                        MaskConfig(shape = MaskShapeType.MIRROR, centerX = 0.5f, centerY = 0.5f, scaleY = 0.68f, feather = 0.03f)
                    )
                },
                modifier = Modifier.weight(1f)
            )
        }

        if (mask.isActive()) {
            StudioSliderRow(
                label = "Posição X",
                valueText = "${(mask.centerX * 100f).roundToInt()}%",
                value = mask.centerX,
                range = 0.05f..0.95f,
                accent = ZorinColors.AccentPurple,
                onValueChange = { controller.setSelectedMask(mask.copy(centerX = it), recordUndo = false) }
            )
            StudioSliderRow(
                label = "Posição Y",
                valueText = "${(mask.centerY * 100f).roundToInt()}%",
                value = mask.centerY,
                range = 0.05f..0.95f,
                accent = ZorinColors.AccentPurple,
                onValueChange = { controller.setSelectedMask(mask.copy(centerY = it), recordUndo = false) }
            )
            if (mask.shape != MaskShapeType.SPLIT) {
                StudioSliderRow(
                    label = "Largura",
                    valueText = "${(mask.scaleX * 100f).roundToInt()}%",
                    value = mask.scaleX,
                    range = 0.12f..1.80f,
                    accent = ZorinColors.AccentPurple,
                    onValueChange = { controller.setSelectedMask(mask.copy(scaleX = it), recordUndo = false) }
                )
                StudioSliderRow(
                    label = "Altura",
                    valueText = "${(mask.scaleY * 100f).roundToInt()}%",
                    value = mask.scaleY,
                    range = 0.12f..1.80f,
                    accent = ZorinColors.AccentPurple,
                    onValueChange = { controller.setSelectedMask(mask.copy(scaleY = it), recordUndo = false) }
                )
            }
            StudioSliderRow(
                label = "Rotação",
                valueText = "${mask.rotationDeg.roundToInt()}°",
                value = mask.rotationDeg,
                range = -180f..180f,
                accent = ZorinColors.AccentPurple,
                onValueChange = { controller.setSelectedMask(mask.copy(rotationDeg = it), recordUndo = false) }
            )
            StudioSliderRow(
                label = "Suavização (Feather)",
                valueText = "${(mask.feather * 100f).roundToInt()}%",
                value = mask.feather,
                range = 0f..0.40f,
                accent = ZorinColors.AccentPurple,
                onValueChange = { controller.setSelectedMask(mask.copy(feather = it), recordUndo = false) }
            )
            if (mask.shape == MaskShapeType.RECTANGLE) {
                StudioSliderRow(
                    label = "Arredondar Cantos",
                    valueText = "${(mask.cornerRadius * 100f).roundToInt()}%",
                    value = mask.cornerRadius,
                    range = 0f..0.50f,
                    accent = ZorinColors.AccentPurple,
                    onValueChange = { controller.setSelectedMask(mask.copy(cornerRadius = it), recordUndo = false) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Inverter Máscara", color = ZorinColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                Switch(
                    checked = mask.invert,
                    onCheckedChange = { controller.setSelectedMask(mask.copy(invert = it)) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = ZorinColors.AccentPurple)
                )
            }

            OutlinedButton(
                onClick = { controller.setSelectedMask(MaskConfig()) },
                border = BorderStroke(1.dp, ZorinColors.Border),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Text("Limpar Máscara", color = ZorinColors.AccentRed, fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun BlendModeInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val sel = state.selectedOverlayItem()

    if (sel == null) {
        StudioSectionCard("Modos de Mesclagem (Blend)") {
            Text(
                "Selecione uma Camada (Vídeo, Foto ou Texto) na timeline para mesclar com o vídeo de fundo usando Clarear/Screen (remove preto), Multiplicar, Sobrepor ou Adicionar.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val (track, item) = sel

    StudioSectionCard("Camada: ${item.displayName}") {
        StudioSliderRow(
            label = "Opacidade",
            valueText = "${(item.opacity * 100f).roundToInt()}%",
            value = item.opacity,
            range = 0.05f..1.0f,
            accent = ZorinColors.AccentAmber,
            onValueChange = { controller.updateOverlayTransform(track.id, item.id, opacity = it) }
        )

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            BlendModeType.entries.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                    pair.forEach { mode ->
                        val isSel = item.blendMode == mode
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (isSel) ZorinColors.AccentAmber.copy(alpha = 0.22f) else ZorinColors.BgElevated)
                                .border(1.dp, if (isSel) ZorinColors.AccentAmber else ZorinColors.Border, RoundedCornerShape(7.dp))
                                .clickable { controller.setSelectedOverlayBlendMode(mode) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                mode.label,
                                color = if (isSel) ZorinColors.AccentAmber else ZorinColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Text(
                                mode.hint,
                                color = ZorinColors.TextMuted,
                                fontSize = 9.sp,
                                maxLines = 1
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private val CHROMA_PRESETS = listOf(
    "Verde Estúdio" to 0xFF00D148L,
    "Verde Limão" to 0xFF00FF00L,
    "Azul Chroma" to 0xFF0055FFL,
    "Preto Luma" to 0xFF000000L,
    "Branco Luma" to 0xFFFFFFFFL,
    "Magenta" to 0xFFFF00FFL
)

@Composable
fun ChromaKeyInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val target = controller.resolveVisualFxTarget(state)

    if (target == null) {
        StudioSectionCard("Chroma Key Instantâneo") {
            Text(
                "Importe um vídeo/foto ou selecione uma camada para remover fundo verde, azul ou preto em tempo real sem baixar IA.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val ck = target.chromaKey
    val rVal = ((ck.keyColorArgb ushr 16) and 0xFF).toInt()
    val gVal = ((ck.keyColorArgb ushr 8) and 0xFF).toInt()
    val bVal = (ck.keyColorArgb and 0xFF).toInt()

    StudioSectionCard("Alvo: ${target.label}") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Ativar Chroma Key", color = ZorinColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Recorte instantâneo por cor YCbCr", color = ZorinColors.TextMuted, fontSize = 10.sp)
            }
            Switch(
                checked = ck.enabled,
                onCheckedChange = { controller.setSelectedChromaKey(ck.copy(enabled = it)) },
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = ZorinColors.AccentEmerald)
            )
        }

        // Color presets
        Text("Cor Alvo", color = ZorinColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            CHROMA_PRESETS.forEach { (name, argb) ->
                val isSel = (ck.keyColorArgb and 0x00FFFFFFL) == (argb and 0x00FFFFFFL)
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(if (isSel) 2.5.dp else 1.dp, if (isSel) Color.White else ZorinColors.Border, CircleShape)
                        .clickable {
                            controller.setSelectedChromaKey(ck.copy(enabled = true, keyColorArgb = argb))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (isSel) {
                        val checkTint = if (argb == 0xFFFFFFFFL || argb == 0xFF00FF00L) Color.Black else Color.White
                        Icon(Icons.Default.Check, name, tint = checkTint, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        // Live color swatch bar + custom RGB sliders
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(ck.keyColorArgb or 0xFF000000L))
                .border(1.dp, ZorinColors.Border, RoundedCornerShape(6.dp))
        )

        StudioSliderRow(
            label = "R (Vermelho)",
            valueText = rVal.toString(),
            value = rVal.toFloat(),
            range = 0f..255f,
            accent = Color(0xFFFF5252),
            onValueChange = { nr ->
                val argb = 0xFF000000L or ((nr.roundToInt().coerceIn(0, 255).toLong()) shl 16) or (gVal.toLong() shl 8) or bVal.toLong()
                controller.setSelectedChromaKey(ck.copy(enabled = true, keyColorArgb = argb), recordUndo = false)
            }
        )
        StudioSliderRow(
            label = "G (Verde)",
            valueText = gVal.toString(),
            value = gVal.toFloat(),
            range = 0f..255f,
            accent = Color(0xFF00E676),
            onValueChange = { ng ->
                val argb = 0xFF000000L or (rVal.toLong() shl 16) or ((ng.roundToInt().coerceIn(0, 255).toLong()) shl 8) or bVal.toLong()
                controller.setSelectedChromaKey(ck.copy(enabled = true, keyColorArgb = argb), recordUndo = false)
            }
        )
        StudioSliderRow(
            label = "B (Azul)",
            valueText = bVal.toString(),
            value = bVal.toFloat(),
            range = 0f..255f,
            accent = Color(0xFF448AFF),
            onValueChange = { nb ->
                val argb = 0xFF000000L or (rVal.toLong() shl 16) or (gVal.toLong() shl 8) or nb.roundToInt().coerceIn(0, 255).toLong()
                controller.setSelectedChromaKey(ck.copy(enabled = true, keyColorArgb = argb), recordUndo = false)
            }
        )

        if (ck.enabled) {
            StudioSliderRow(
                label = "Intensidade (Alcance)",
                valueText = "${(ck.intensity * 100f).roundToInt()}%",
                value = ck.intensity,
                range = 0.05f..1.0f,
                accent = ZorinColors.AccentEmerald,
                onValueChange = { controller.setSelectedChromaKey(ck.copy(intensity = it), recordUndo = false) }
            )
            StudioSliderRow(
                label = "Suavização de Borda",
                valueText = "${(ck.smoothness * 100f).roundToInt()}%",
                value = ck.smoothness,
                range = 0f..0.85f,
                accent = ZorinColors.AccentEmerald,
                onValueChange = { controller.setSelectedChromaKey(ck.copy(smoothness = it), recordUndo = false) }
            )
            StudioSliderRow(
                label = "Remover Vazamento (Spill)",
                valueText = "${(ck.spillSuppression * 100f).roundToInt()}%",
                value = ck.spillSuppression,
                range = 0f..1.0f,
                accent = ZorinColors.AccentTeal,
                onValueChange = { controller.setSelectedChromaKey(ck.copy(spillSuppression = it), recordUndo = false) }
            )
            StudioSliderRow(
                label = "Proteger Sombras",
                valueText = "${(ck.shadowProtection * 100f).roundToInt()}%",
                value = ck.shadowProtection,
                range = 0f..1.0f,
                accent = ZorinColors.AccentTeal,
                onValueChange = { controller.setSelectedChromaKey(ck.copy(shadowProtection = it), recordUndo = false) }
            )

            OutlinedButton(
                onClick = { controller.setSelectedChromaKey(ChromaKeyConfig()) },
                border = BorderStroke(1.dp, ZorinColors.Border),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Text("Desativar Chroma Key", color = ZorinColors.AccentRed, fontSize = 11.sp)
            }
        }
    }
}
