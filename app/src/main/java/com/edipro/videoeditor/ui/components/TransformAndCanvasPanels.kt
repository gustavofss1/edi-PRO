package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.*
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveTransformContext
import kotlin.math.roundToInt

@Composable
fun TransformToolPanel(
    transformContext: ActiveTransformContext?,
    onUpdatePose: (offsetX: Float?, offsetY: Float?, scale: Float?, rotationDeg: Float?, opacity: Float?, easing: TransformEasing?) -> Unit,
    onUpdateGeometry: (flipH: Boolean?, flipV: Boolean?, crop: CropRectConfig?) -> Unit,
    onRotate90Cw: () -> Unit,
    onApplyCropPreset: (CropAspectPreset) -> Unit,
    onToggleKeyframe: () -> Unit,
    onPrevKeyframe: () -> Unit,
    onNextKeyframe: () -> Unit,
    onClearKeyframes: () -> Unit,
    onApplyKenBurnsPreset: (KenBurnsPreset) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Transformar & Chaves (◆)", color = EdiColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    transformContext?.label ?: "Selecione um clipe ou camada",
                    color = EdiColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            if (transformContext != null) {
                OutlinedButton(
                    onClick = onReset,
                    border = BorderStroke(1.dp, EdiColors.BorderSubtle),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text("Reset", color = EdiColors.TextSecondary, fontSize = 10.sp)
                }
                Spacer(Modifier.width(4.dp))
            }
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }

        if (transformContext == null) {
            Text(
                "Adicione um vídeo, foto ou camada para animar com chaves (◆), espelhar, girar 90° ou recortar.",
                color = EdiColors.TextSecondary,
                fontSize = 11.sp
            )
            return
        }

        val t = transformContext.transform
        val pose = transformContext.evaluated
        val nearKf = t.nearestKeyframeAt(transformContext.localTimeMs)
        val hasPrev = t.previousKeyframe(transformContext.localTimeMs) != null
        val hasNext = t.nextKeyframe(transformContext.localTimeMs) != null
        val activeEasing = nearKf?.easing ?: t.keyframes.lastOrNull { it.timeMs <= transformContext.localTimeMs }?.easing ?: TransformEasing.EASE_IN_OUT

        // Keyframe controls bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onPrevKeyframe,
                enabled = hasPrev,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.ChevronLeft, "Anterior", tint = if (hasPrev) EdiColors.AccentAmber else EdiColors.TextMuted, modifier = Modifier.size(18.dp))
            }
            Button(
                onClick = onToggleKeyframe,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (nearKf != null) EdiColors.AccentAmber else EdiColors.AccentCyan
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(32.dp)
            ) {
                Text(
                    if (nearKf != null) "◆ Remover (${t.keyframes.size})" else "◆ +Chave (${t.keyframes.size})",
                    color = Color.Black,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            OutlinedButton(
                onClick = onNextKeyframe,
                enabled = hasNext,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.ChevronRight, "Próxima", tint = if (hasNext) EdiColors.AccentAmber else EdiColors.TextMuted, modifier = Modifier.size(18.dp))
            }
            if (t.hasKeyframes()) {
                OutlinedButton(
                    onClick = onClearKeyframes,
                    border = BorderStroke(1.dp, EdiColors.AccentRed.copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text("Limpar", color = EdiColors.AccentRed, fontSize = 10.sp)
                }
            }
        }

        // Easing + Ken Burns Presets
        if (t.hasKeyframes()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TransformEasing.entries.forEach { easing ->
                    val sel = activeEasing == easing
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) EdiColors.AccentAmber.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(1.dp, if (sel) EdiColors.AccentAmber else EdiColors.BorderSubtle, RoundedCornerShape(7.dp))
                            .clickable { onUpdatePose(null, null, null, null, null, easing) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            easing.label,
                            color = if (sel) EdiColors.AccentAmber else EdiColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            KenBurnsPreset.entries.forEach { preset ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(EdiColors.BgCard)
                        .border(1.dp, EdiColors.AccentPurple.copy(alpha = 0.55f), RoundedCornerShape(7.dp))
                        .clickable { onApplyKenBurnsPreset(preset) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(preset.label, color = EdiColors.AccentPurple, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Pose sliders
        AndroidCompactSlider("Escala", "${(pose.scale * 100f).roundToInt()}%", pose.scale, 0.1f..4.0f, EdiColors.AccentTeal) {
            onUpdatePose(null, null, it, null, null, null)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                AndroidCompactSlider("Pos X", "${(pose.offsetX * 100f).roundToInt()}%", pose.offsetX, -1f..1f, EdiColors.AccentCyan) {
                    onUpdatePose(it, null, null, null, null, null)
                }
            }
            Column(Modifier.weight(1f)) {
                AndroidCompactSlider("Pos Y", "${(pose.offsetY * 100f).roundToInt()}%", pose.offsetY, -1f..1f, EdiColors.AccentCyan) {
                    onUpdatePose(null, it, null, null, null, null)
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                AndroidCompactSlider("Rotação", "${pose.rotationDeg.roundToInt()}°", pose.rotationDeg, -180f..180f, EdiColors.AccentAmber) {
                    onUpdatePose(null, null, null, it, null, null)
                }
            }
            Column(Modifier.weight(1f)) {
                AndroidCompactSlider("Opacidade", "${(pose.opacity * 100f).roundToInt()}%", pose.opacity, 0f..1f, EdiColors.AccentPurple) {
                    onUpdatePose(null, null, null, null, it, null)
                }
            }
        }

        // Flip & 90° rotate
        val turns = t.normalizedQuarterTurns()
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AndroidToggleChip("Espelhar H", t.flipHorizontal, EdiColors.AccentCyan, Modifier.weight(1f)) {
                onUpdateGeometry(!t.flipHorizontal, null, null)
            }
            AndroidToggleChip("Espelhar V", t.flipVertical, EdiColors.AccentCyan, Modifier.weight(1f)) {
                onUpdateGeometry(null, !t.flipVertical, null)
            }
            AndroidToggleChip(if (turns == 0) "Girar 90°" else "Girar ${turns * 90}°", turns != 0, EdiColors.AccentAmber, Modifier.weight(1f)) {
                onRotate90Cw()
            }
        }

        // Crop presets & fine sliders (non-TEXT)
        if (!transformContext.isText) {
            val c = t.crop.sanitized()
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CropAspectPreset.entries.forEach { preset ->
                    AndroidToggleChip(preset.label, c.aspectPreset == preset, EdiColors.AccentTeal) {
                        onApplyCropPreset(preset)
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    AndroidCompactSlider("Corte Esq", "${(c.left * 100f).roundToInt()}%", c.left, 0f..0.85f, EdiColors.AccentTeal) { v ->
                        onUpdateGeometry(null, null, c.copy(left = v, right = maxOf(c.right, v + 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized())
                    }
                }
                Column(Modifier.weight(1f)) {
                    AndroidCompactSlider("Corte Dir", "${(c.right * 100f).roundToInt()}%", c.right, 0.15f..1f, EdiColors.AccentTeal) { v ->
                        onUpdateGeometry(null, null, c.copy(right = v, left = minOf(c.left, v - 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized())
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    AndroidCompactSlider("Corte Topo", "${(c.top * 100f).roundToInt()}%", c.top, 0f..0.85f, EdiColors.AccentTeal) { v ->
                        onUpdateGeometry(null, null, c.copy(top = v, bottom = maxOf(c.bottom, v + 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized())
                    }
                }
                Column(Modifier.weight(1f)) {
                    AndroidCompactSlider("Corte Base", "${(c.bottom * 100f).roundToInt()}%", c.bottom, 0.15f..1f, EdiColors.AccentTeal) { v ->
                        onUpdateGeometry(null, null, c.copy(bottom = v, top = minOf(c.top, v - 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized())
                    }
                }
            }
        }
    }
}

@Composable
fun CanvasBackgroundToolPanel(
    bg: CanvasBackgroundConfig,
    onUpdateBackground: ((CanvasBackgroundConfig) -> CanvasBackgroundConfig) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Fundo da Tela (Canvas)", color = EdiColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("Ajustar/Preencher + Desfoque, Cor ou Gradiente", color = EdiColors.TextSecondary, fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = { onUpdateBackground { CanvasBackgroundConfig() } },
                border = BorderStroke(1.dp, EdiColors.BorderSubtle),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Text("Padrão", color = EdiColors.TextSecondary, fontSize = 10.sp)
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }

        // Fill vs Fit toggle
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MainClipFitMode.entries.forEach { mode ->
                AndroidToggleChip(mode.label, bg.fitMode == mode, EdiColors.AccentCyan, Modifier.weight(1f)) {
                    onUpdateBackground { it.copy(fitMode = mode) }
                }
            }
        }

        if (bg.fitMode == MainClipFitMode.FIT) {
            AndroidCompactSlider(
                "Margem / Moldura",
                "${(bg.fitPaddingFraction * 100f).roundToInt()}%",
                bg.fitPaddingFraction,
                0f..0.22f,
                EdiColors.AccentCyan
            ) { p -> onUpdateBackground { it.copy(fitPaddingFraction = p) } }
        }

        // Backdrop Mode selector
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CanvasBackgroundMode.entries.forEach { mode ->
                AndroidToggleChip(mode.label, bg.mode == mode, EdiColors.AccentTeal, Modifier.weight(1f)) {
                    onUpdateBackground { cur ->
                        val nextFit = if (mode != CanvasBackgroundMode.BLACK && cur.fitMode == MainClipFitMode.FILL) {
                            MainClipFitMode.FIT
                        } else cur.fitMode
                        cur.copy(mode = mode, fitMode = nextFit)
                    }
                }
            }
        }

        when (bg.mode) {
            CanvasBackgroundMode.BLACK -> {
                Text("Fundo preto sólido padrão atrás da mídia.", color = EdiColors.TextSecondary, fontSize = 11.sp)
            }
            CanvasBackgroundMode.BLUR -> {
                AndroidCompactSlider(
                    "Desfoque",
                    "${(bg.blurIntensity * 100f).roundToInt()}%",
                    bg.blurIntensity,
                    0.1f..1f,
                    EdiColors.AccentTeal
                ) { v -> onUpdateBackground { it.copy(blurIntensity = v) } }
            }
            CanvasBackgroundMode.COLOR -> {
                val swatches = listOf(
                    0xFF10131CL, 0xFF1E293BL, 0xFF3F0D12L, 0xFF0A3622L,
                    0xFF1E1B4BL, 0xFF4A2511L, 0xFFF8FAFCL, 0xFF000000L
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    swatches.forEach { argb ->
                        val selected = bg.solidColorArgb == argb
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(if (selected) 2.dp else 1.dp, if (selected) EdiColors.AccentCyan else EdiColors.BorderSubtle, CircleShape)
                                .clickable { onUpdateBackground { it.copy(solidColorArgb = argb) } }
                        )
                    }
                }
            }
            CanvasBackgroundMode.GRADIENT -> {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CanvasGradientPreset.entries.forEach { preset ->
                        val sel = bg.gradientStartArgb == preset.startColorArgb && bg.gradientEndArgb == preset.endColorArgb
                        AndroidToggleChip(preset.label, sel, EdiColors.AccentPurple) {
                            onUpdateBackground {
                                it.copy(
                                    gradientStartArgb = preset.startColorArgb,
                                    gradientEndArgb = preset.endColorArgb,
                                    gradientAngleDeg = preset.angleDeg
                                )
                            }
                        }
                    }
                }
                AndroidCompactSlider(
                    "Ângulo Gradiente",
                    "${bg.gradientAngleDeg.roundToInt()}°",
                    bg.gradientAngleDeg,
                    0f..360f,
                    EdiColors.AccentPurple
                ) { deg -> onUpdateBackground { it.copy(gradientAngleDeg = deg) } }
            }
        }
    }
}

@Composable
private fun AndroidToggleChip(
    text: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else EdiColors.BgCard)
            .border(1.dp, if (selected) accent else EdiColors.BorderSubtle, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) accent else EdiColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun AndroidCompactSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = EdiColors.TextSecondary, fontSize = 10.sp)
            Text(valueText, color = EdiColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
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
            modifier = Modifier.height(26.dp)
        )
    }
}
