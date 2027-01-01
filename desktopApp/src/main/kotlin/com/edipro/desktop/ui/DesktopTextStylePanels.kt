package com.edipro.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.fonts.DesktopFontCatalog
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.TextStylePreset
import com.edipro.videoeditor.model.TextStylePresets
import kotlin.math.roundToInt

/**
 * "Estilos prontos": one-click looks for text. With a text selected the look is applied and the
 * words are kept; without one a new text is created already styled.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextStylePresetsCard(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val selectedStyle = state.selectedOverlayItem()
        ?.second
        ?.takeIf { it.type == OverlayType.TEXT }
        ?.let { it.textStyle ?: TextStyleConfig() }
    var expanded by remember { mutableStateOf(false) }
    val visible = if (expanded) TextStylePresets.all else TextStylePresets.all.take(COLLAPSED_PRESET_COUNT)

    StudioSectionCard("Estilos prontos") {
        Text(
            if (selectedStyle != null) "Troca o visual do texto selecionado e mantém o que você escreveu."
            else "Clique em um estilo para criar um texto já formatado.",
            color = ZorinColors.TextMuted,
            fontSize = 11.sp
        )
        FlowRow(
            maxItemsInEachRow = 2,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            visible.forEach { preset ->
                PresetTile(
                    preset = preset,
                    selected = selectedStyle != null && TextStylePresets.matches(preset, selectedStyle),
                    onClick = { controller.applyTextStylePreset(preset) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (TextStylePresets.all.size > COLLAPSED_PRESET_COUNT) {
            StudioChip(
                label = if (expanded) "Mostrar menos" else "Ver todos os ${TextStylePresets.all.size} estilos",
                selected = false,
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private const val COLLAPSED_PRESET_COUNT = 6

@Composable
private fun PresetTile(
    preset: TextStylePreset,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(ZorinColors.BgElevated)
            .border(if (selected) 1.5.dp else 0.dp, if (selected) ZorinColors.Signal else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(ZorinColors.BgDeep),
            contentAlignment = Alignment.Center
        ) {
            PresetSample(preset.style)
        }
        CapsLabel(
            preset.label,
            color = if (selected) ZorinColors.Signal else ZorinColors.TextSecondary,
            fontSize = 10.sp
        )
    }
}

/** Miniature of the preset drawn with the real font, colors, outline, pill and glow. */
@Composable
private fun PresetSample(style: TextStyleConfig) {
    val family = DesktopFontCatalog.getComposeFontFamily(style.fontId)
    val fill = Color(style.textColorArgb)
    val glowAlpha = ((style.glowColorArgb ushr 24) and 0xFF).toInt()
    val base = TextStyle(
        fontFamily = family,
        fontSize = (style.fontSizeSp * 0.52f).coerceIn(11f, 20f).sp,
        fontWeight = if (style.isBold) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (style.isItalic) FontStyle.Italic else FontStyle.Normal
    )
    val shadow = when {
        glowAlpha > 0 -> Shadow(color = Color(style.glowColorArgb), offset = Offset.Zero, blurRadius = 14f)
        style.shadowEnabled -> Shadow(color = Color.Black.copy(alpha = 0.7f), offset = Offset(1.5f, 1.5f), blurRadius = 3f)
        else -> null
    }
    val hasPill = ((style.backgroundColorArgb ushr 24) and 0xFF) > 0L
    val strokeA = ((style.strokeColorArgb ushr 24) and 0xFF) > 0L
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (hasPill) Color(style.backgroundColorArgb) else Color.Transparent)
            .padding(horizontal = if (hasPill) 8.dp else 0.dp, vertical = if (hasPill) 2.dp else 0.dp),
        contentAlignment = Alignment.Center
    ) {
        if (style.strokeWidthDp > 0.1f && strokeA) {
            Text(
                "Texto",
                style = base.copy(
                    color = Color(style.strokeColorArgb),
                    drawStyle = Stroke(width = (style.strokeWidthDp * 1.1f).coerceIn(1f, 6f))
                ),
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
        }
        Text(
            "Texto",
            style = base.copy(color = fill, shadow = shadow),
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}

private val glowSwatches = listOf(0xFFFF2BD6L, 0xFF00D9FFL, 0xFF36FF1FL, 0xFFFFD43BL, 0xFFFF5A1FL, 0xFFFFFFFFL)

/** Neon glow controls for the selected text: color swatches and intensity. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextGlowCard(controller: DesktopEditorController, style: TextStyleConfig) {
    val alpha = ((style.glowColorArgb ushr 24) and 0xFF).toInt()
    val rgb = style.glowColorArgb and 0x00FFFFFFL
    StudioSectionCard("Brilho neon") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            StudioChip(
                label = "Sem brilho",
                selected = alpha == 0,
                onClick = { controller.updateSelectedTextStyle { it.copy(glowColorArgb = 0L) } }
            )
            glowSwatches.forEach { argb ->
                val isSel = alpha > 0 && rgb == (argb and 0x00FFFFFFL)
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .align(Alignment.CenterVertically)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(if (isSel) 2.dp else 1.dp, if (isSel) ZorinColors.Signal else ZorinColors.Border, CircleShape)
                        .clickable {
                            val keepAlpha = if (alpha > 0) alpha.toLong() else 0xFFL
                            controller.updateSelectedTextStyle {
                                it.copy(glowColorArgb = (keepAlpha shl 24) or (argb and 0x00FFFFFFL))
                            }
                        }
                )
            }
        }
        if (alpha > 0) {
            StudioSliderRow(
                label = "Intensidade",
                valueText = "${(alpha / 255f * 100f).roundToInt()}%",
                value = alpha / 255f,
                range = 0.15f..1f,
                onValueChange = { v ->
                    val a = (v * 255f).roundToInt().coerceIn(1, 255).toLong()
                    controller.updateSelectedTextStyle { it.copy(glowColorArgb = (a shl 24) or (it.glowColorArgb and 0x00FFFFFFL)) }
                }
            )
        }
    }
}
