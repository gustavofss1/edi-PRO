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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.Tonality
import androidx.compose.material.icons.filled.Vignette
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MaskShapeType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.VideoEffectCategory
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.EditorViewModel
import java.util.Locale
import kotlin.math.roundToInt

@Composable
private fun PanelHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    title: String,
    onClose: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(title, color = EdiColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
            Icon(Icons.Default.Close, "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun CompactSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = EdiColors.TextSecondary, fontSize = 11.sp)
            Text(valueText, color = EdiColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = EdiColors.BgCard
            ),
            modifier = Modifier.height(30.dp)
        )
    }
}

@Composable
fun VideoEffectsToolPanel(
    state: ProjectState,
    target: EditorViewModel.AndroidVisualFxTarget?,
    onSetVideoEffect: (VideoEffectConfig, recordUndo: Boolean) -> Unit,
    onApplyToAllMain: (VideoEffectConfig) -> Unit,
    onClose: () -> Unit
) {
    var selectedCategory by remember { mutableStateOf(VideoEffectCategory.RETRO_GLITCH) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PanelHeader(Icons.Default.Flare, EdiColors.AccentCyan, "Efeitos de Vídeo", onClose)

        if (target == null) {
            Text(
                text = "Adicione um vídeo ou foto (ou selecione uma camada) para aplicar efeitos visuais.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return
        }

        val fx = target.videoEffect
        Text("Alvo: ${target.label}", color = EdiColors.AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VideoEffectCategory.entries.forEach { cat ->
                val isSel = selectedCategory == cat
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                        .border(0.8.dp, if (isSel) EdiColors.AccentCyan else EdiColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { selectedCategory = cat }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(cat.label, color = if (isSel) EdiColors.AccentCyan else EdiColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }

        val presets = VideoEffectType.entries.filter { it.category == selectedCategory && it != VideoEffectType.NONE }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { preset ->
                val isSel = fx.type == preset
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSel) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                        .border(1.dp, if (isSel) EdiColors.AccentCyan else EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .clickable {
                            val next = if (fx.type == preset) VideoEffectConfig() else fx.copy(type = preset, intensity = fx.intensity.coerceAtLeast(0.55f))
                            onSetVideoEffect(next, true)
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Text(
                        preset.label,
                        color = if (isSel) EdiColors.AccentCyan else EdiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        if (fx.isActive()) {
            CompactSlider(
                label = "Intensidade",
                valueText = "${(fx.intensity * 100f).roundToInt()}%",
                value = fx.intensity,
                range = 0.05f..1.0f,
                accent = EdiColors.AccentCyan,
                onValueChange = { onSetVideoEffect(fx.copy(intensity = it), false) }
            )
            if (fx.type.isTimeVarying) {
                CompactSlider(
                    label = "Velocidade",
                    valueText = String.format(Locale.US, "%.1fx", fx.speed),
                    value = fx.speed,
                    range = 0.3f..2.5f,
                    accent = EdiColors.AccentTeal,
                    onValueChange = { onSetVideoEffect(fx.copy(speed = it), false) }
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!target.isOverlay && state.mainClips.size > 1) {
                    Button(
                        onClick = { onApplyToAllMain(fx) },
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Aplicar em Todos", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = { onSetVideoEffect(VideoEffectConfig(), true) },
                    border = BorderStroke(1.dp, EdiColors.AccentRed.copy(alpha = 0.65f)),
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text("Remover Efeito", color = EdiColors.AccentRed, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun MaskToolPanel(
    target: EditorViewModel.AndroidVisualFxTarget?,
    onSetMask: (MaskConfig, recordUndo: Boolean) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PanelHeader(Icons.Default.Vignette, EdiColors.AccentPurple, "Máscara Geométrica", onClose)

        if (target == null) {
            Text(
                text = "Selecione um vídeo, foto ou camada para recortar com máscara.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return
        }

        val mask = target.mask
        Text("Alvo: ${target.label}", color = EdiColors.AccentPurple, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MaskShapeType.entries.forEach { shape ->
                val isSel = mask.shape == shape
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSel) EdiColors.AccentPurple.copy(alpha = 0.24f) else EdiColors.BgCard)
                        .border(1.dp, if (isSel) EdiColors.AccentPurple else EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .clickable {
                            val next = if (shape == MaskShapeType.NONE) MaskConfig() else mask.copy(shape = shape)
                            onSetMask(next, true)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        shape.label,
                        color = if (isSel) EdiColors.AccentPurple else EdiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        // Quick 1-tap presets
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "PiP Círculo" to MaskConfig(MaskShapeType.CIRCLE, 0.5f, 0.5f, 0.62f, 0.62f, 0f, 0.05f),
                "Divisão 50/50" to MaskConfig(MaskShapeType.SPLIT, 0.5f, 0.5f, 0.65f, 0.65f, 0f, 0.02f),
                "Faixa Cinema" to MaskConfig(MaskShapeType.MIRROR, 0.5f, 0.5f, 0.65f, 0.68f, 0f, 0.03f)
            ).forEach { (title, preset) ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(7.dp))
                        .background(EdiColors.BgCard)
                        .border(0.8.dp, EdiColors.AccentCyan.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                        .clickable { onSetMask(preset, true) }
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(title, color = EdiColors.AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (mask.isActive()) {
            CompactSlider("Posição X", "${(mask.centerX * 100f).roundToInt()}%", mask.centerX, 0.05f..0.95f, EdiColors.AccentPurple) {
                onSetMask(mask.copy(centerX = it), false)
            }
            CompactSlider("Posição Y", "${(mask.centerY * 100f).roundToInt()}%", mask.centerY, 0.05f..0.95f, EdiColors.AccentPurple) {
                onSetMask(mask.copy(centerY = it), false)
            }
            if (mask.shape != MaskShapeType.SPLIT) {
                CompactSlider("Largura", "${(mask.scaleX * 100f).roundToInt()}%", mask.scaleX, 0.12f..1.80f, EdiColors.AccentPurple) {
                    onSetMask(mask.copy(scaleX = it), false)
                }
                CompactSlider("Altura", "${(mask.scaleY * 100f).roundToInt()}%", mask.scaleY, 0.12f..1.80f, EdiColors.AccentPurple) {
                    onSetMask(mask.copy(scaleY = it), false)
                }
            }
            CompactSlider("Rotação", "${mask.rotationDeg.roundToInt()}°", mask.rotationDeg, -180f..180f, EdiColors.AccentPurple) {
                onSetMask(mask.copy(rotationDeg = it), false)
            }
            CompactSlider("Suavização (Feather)", "${(mask.feather * 100f).roundToInt()}%", mask.feather, 0f..0.40f, EdiColors.AccentPurple) {
                onSetMask(mask.copy(feather = it), false)
            }
            if (mask.shape == MaskShapeType.RECTANGLE) {
                CompactSlider("Cantos", "${(mask.cornerRadius * 100f).roundToInt()}%", mask.cornerRadius, 0f..0.50f, EdiColors.AccentPurple) {
                    onSetMask(mask.copy(cornerRadius = it), false)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Inverter Máscara", color = EdiColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Switch(
                    checked = mask.invert,
                    onCheckedChange = { onSetMask(mask.copy(invert = it), true) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = EdiColors.AccentPurple)
                )
            }

            OutlinedButton(
                onClick = { onSetMask(MaskConfig(), true) },
                border = BorderStroke(1.dp, EdiColors.AccentRed.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Text("Limpar Máscara", color = EdiColors.AccentRed, fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun BlendModeToolPanel(
    state: ProjectState,
    onUpdateOpacity: (Float) -> Unit,
    onSelectBlendMode: (BlendModeType) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PanelHeader(Icons.Default.Tonality, EdiColors.AccentAmber, "Modos de Mesclagem (Blend)", onClose)

        val sel = state.selectedOverlayItem()
        if (sel == null) {
            Text(
                text = "Selecione uma Camada (Vídeo, Foto ou Texto) na timeline para mesclar com o fundo (Clarear/Screen, Multiplicar, Sobrepor, etc.).",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return
        }

        val item = sel.second
        Text("Camada: ${item.displayName}", color = EdiColors.AccentAmber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

        CompactSlider(
            label = "Opacidade",
            valueText = "${(item.opacity * 100f).roundToInt()}%",
            value = item.opacity,
            range = 0.05f..1.0f,
            accent = EdiColors.AccentAmber,
            onValueChange = onUpdateOpacity
        )

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BlendModeType.entries.forEach { mode ->
                val isSel = item.blendMode == mode
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSel) EdiColors.AccentAmber.copy(alpha = 0.22f) else EdiColors.BgCard)
                        .border(1.dp, if (isSel) EdiColors.AccentAmber else EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .clickable { onSelectBlendMode(mode) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        mode.label,
                        color = if (isSel) EdiColors.AccentAmber else EdiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        mode.hint,
                        color = EdiColors.TextMuted,
                        fontSize = 9.sp
                    )
                }
            }
        }
    }
}

private val ANDROID_CHROMA_PRESETS = listOf(
    "Verde Estúdio" to 0xFF00D148L,
    "Verde Limão" to 0xFF00FF00L,
    "Azul Chroma" to 0xFF0055FFL,
    "Preto Luma" to 0xFF000000L,
    "Branco Luma" to 0xFFFFFFFFL,
    "Magenta" to 0xFFFF00FFL
)

@Composable
fun ChromaKeyToolPanel(
    target: EditorViewModel.AndroidVisualFxTarget?,
    onSetChromaKey: (ChromaKeyConfig, recordUndo: Boolean) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PanelHeader(Icons.Default.Colorize, EdiColors.AccentTeal, "Chroma Key Instantâneo", onClose)

        if (target == null) {
            Text(
                text = "Adicione um vídeo/foto ou selecione uma camada para remover fundo verde, azul ou preto na hora.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return
        }

        val ck = target.chromaKey
        val rVal = ((ck.keyColorArgb ushr 16) and 0xFF).toInt()
        val gVal = ((ck.keyColorArgb ushr 8) and 0xFF).toInt()
        val bVal = (ck.keyColorArgb and 0xFF).toInt()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Alvo: ${target.label}", color = EdiColors.AccentTeal, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("Recorte instantâneo YCbCr sem baixar IA", color = EdiColors.TextMuted, fontSize = 10.sp)
            }
            Switch(
                checked = ck.enabled,
                onCheckedChange = { onSetChromaKey(ck.copy(enabled = it), true) },
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = EdiColors.AccentTeal)
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ANDROID_CHROMA_PRESETS.forEach { (name, argb) ->
                val isSel = (ck.keyColorArgb and 0x00FFFFFFL) == (argb and 0x00FFFFFFL)
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(if (isSel) 2.5.dp else 1.dp, if (isSel) Color.White else EdiColors.BorderSubtle, CircleShape)
                        .clickable { onSetChromaKey(ck.copy(enabled = true, keyColorArgb = argb), true) },
                    contentAlignment = Alignment.Center
                ) {
                    if (isSel) {
                        val checkTint = if (argb == 0xFFFFFFFFL || argb == 0xFF00FF00L) Color.Black else Color.White
                        Icon(Icons.Default.Check, name, tint = checkTint, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }

        CompactSlider("R (Vermelho)", "$rVal", rVal.toFloat(), 0f..255f, EdiColors.AccentRed) { nr ->
            val argb = 0xFF000000L or ((nr.roundToInt().coerceIn(0, 255).toLong()) shl 16) or (gVal.toLong() shl 8) or bVal.toLong()
            onSetChromaKey(ck.copy(enabled = true, keyColorArgb = argb), false)
        }
        CompactSlider("G (Verde)", "$gVal", gVal.toFloat(), 0f..255f, EdiColors.AccentTeal) { ng ->
            val argb = 0xFF000000L or (rVal.toLong() shl 16) or ((ng.roundToInt().coerceIn(0, 255).toLong()) shl 8) or bVal.toLong()
            onSetChromaKey(ck.copy(enabled = true, keyColorArgb = argb), false)
        }
        CompactSlider("B (Azul)", "$bVal", bVal.toFloat(), 0f..255f, EdiColors.AccentBlue) { nb ->
            val argb = 0xFF000000L or (rVal.toLong() shl 16) or (gVal.toLong() shl 8) or nb.roundToInt().coerceIn(0, 255).toLong()
            onSetChromaKey(ck.copy(enabled = true, keyColorArgb = argb), false)
        }

        if (ck.enabled) {
            CompactSlider("Intensidade", "${(ck.intensity * 100f).roundToInt()}%", ck.intensity, 0.05f..1.0f, EdiColors.AccentTeal) {
                onSetChromaKey(ck.copy(intensity = it), false)
            }
            CompactSlider("Suavização de Borda", "${(ck.smoothness * 100f).roundToInt()}%", ck.smoothness, 0f..0.85f, EdiColors.AccentTeal) {
                onSetChromaKey(ck.copy(smoothness = it), false)
            }
            CompactSlider("Remover Vazamento (Spill)", "${(ck.spillSuppression * 100f).roundToInt()}%", ck.spillSuppression, 0f..1.0f, EdiColors.AccentCyan) {
                onSetChromaKey(ck.copy(spillSuppression = it), false)
            }
            CompactSlider("Proteger Sombras", "${(ck.shadowProtection * 100f).roundToInt()}%", ck.shadowProtection, 0f..1.0f, EdiColors.AccentCyan) {
                onSetChromaKey(ck.copy(shadowProtection = it), false)
            }
            OutlinedButton(
                onClick = { onSetChromaKey(ChromaKeyConfig(), true) },
                border = BorderStroke(1.dp, EdiColors.AccentRed.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Text("Desativar Chroma Key", color = EdiColors.AccentRed, fontSize = 11.sp)
            }
        }
    }
}
