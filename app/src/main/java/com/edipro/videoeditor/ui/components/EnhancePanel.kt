package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.ColorGradePreset
import com.edipro.videoeditor.model.EnhancePanelTab
import com.edipro.videoeditor.model.EnhanceUiState
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveEnhanceContext
import kotlin.math.roundToInt

/**
 * CapCut-style Quality & Color Studio panel combining:
 *  1) Real-time Color Grading, Unsharp Mask Sharpening & Vignette (8 cinematic presets + 6 sliders)
 *  2) Offline Hugging Face Super-Resolution ONNX (Real-ESRGAN x4v3 4.7 MB & Swin2SR x2 7.7 MB)
 */
@Composable
fun EnhanceToolPanel(
    enhanceState: EnhanceUiState,
    enhanceContext: ActiveEnhanceContext,
    onSelectTab: (EnhancePanelTab) -> Unit,
    onToggleCompareOriginal: () -> Unit,
    onApplyColorPreset: (ColorGradePreset) -> Unit,
    onUpdateColorParams: (
        brightness: Float,
        contrast: Float,
        saturation: Float,
        temperature: Float,
        sharpness: Float,
        vignette: Float
    ) -> Unit,
    onResetColor: () -> Unit,
    onSelectVariant: (SuperResModelVariant) -> Unit,
    onSelectVideoFps: (Int) -> Unit,
    onDownloadModel: (SuperResModelVariant) -> Unit,
    onRunUpscale: () -> Unit,
    onCancelUpscale: () -> Unit,
    onRemoveUpscale: () -> Unit,
    onClose: () -> Unit
) {
    val activeData = enhanceContext.enhance ?: VideoEnhanceData()

    PanelContainer(
        title = "Qualidade & Cor IA",
        subtitle = "Alvo: ${enhanceContext.targetName} • Cor em tempo real + Super-Resolução ONNX",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(275.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (enhanceContext.targetId == null) {
                Text(
                    text = "Adicione uma foto ou vídeo na timeline para ajustar cor, nitidez ou aplicar Super-Resolução IA.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            // Top Tab Switcher + Before/After Compare toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EnhancePanelTab.entries.forEach { tab ->
                    val selected = enhanceState.activeTab == tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(
                                if (selected) 1.3.dp else 0.7.dp,
                                if (selected) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = !enhanceState.isProcessing) { onSelectTab(tab) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = tab.label,
                            color = if (selected) EdiColors.AccentCyan else EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Compare Original pill
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (enhanceState.compareOriginal) EdiColors.AccentAmber.copy(alpha = 0.28f) else EdiColors.BgCard)
                        .border(
                            if (enhanceState.compareOriginal) 1.2.dp else 0.7.dp,
                            if (enhanceState.compareOriginal) EdiColors.AccentAmber else EdiColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onToggleCompareOriginal() }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Compare,
                            contentDescription = "Antes/Depois",
                            tint = if (enhanceState.compareOriginal) EdiColors.AccentAmber else EdiColors.TextSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (enhanceState.compareOriginal) "Original" else "Antes",
                            color = if (enhanceState.compareOriginal) EdiColors.AccentAmber else EdiColors.TextSecondary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (enhanceState.activeTab == EnhancePanelTab.COLOR_STUDIO) {
                ColorStudioSection(
                    data = activeData,
                    onApplyPreset = onApplyColorPreset,
                    onUpdateParams = onUpdateColorParams,
                    onResetColor = onResetColor
                )
            } else {
                AiUpscaleSection(
                    state = enhanceState,
                    context = enhanceContext,
                    activeData = activeData,
                    onSelectVariant = onSelectVariant,
                    onSelectVideoFps = onSelectVideoFps,
                    onDownloadModel = onDownloadModel,
                    onRunUpscale = onRunUpscale,
                    onCancelUpscale = onCancelUpscale,
                    onRemoveUpscale = onRemoveUpscale
                )
            }

            if (!enhanceState.lastError.isNullOrBlank()) {
                Text(
                    text = enhanceState.lastError,
                    color = EdiColors.AccentRed,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun ColorStudioSection(
    data: VideoEnhanceData,
    onApplyPreset: (ColorGradePreset) -> Unit,
    onUpdateParams: (Float, Float, Float, Float, Float, Float) -> Unit,
    onResetColor: () -> Unit
) {
    // 1. Cinematic Presets Row
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ColorGradePreset.entries.forEach { preset ->
            val sel = data.preset == preset && (preset != ColorGradePreset.ORIGINAL || !data.hasColorAdjustments())
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) EdiColors.AccentTeal.copy(alpha = 0.24f) else EdiColors.BgCard)
                    .border(
                        if (sel) 1.2.dp else 0.6.dp,
                        if (sel) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                        RoundedCornerShape(8.dp)
                    )
                    .clickable { onApplyPreset(preset) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = preset.label,
                    color = if (sel) EdiColors.AccentTeal else EdiColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    // 2. Compact 6-slider Color & Detail Controls
    EnhanceSliderRow(
        label = "Brilho",
        value = data.brightness,
        range = -1f..1f,
        display = "${(data.brightness * 100f).roundToInt()}",
        accent = EdiColors.AccentAmber
    ) { v -> onUpdateParams(v, data.contrast, data.saturation, data.temperature, data.sharpness, data.vignette) }

    EnhanceSliderRow(
        label = "Contraste",
        value = data.contrast,
        range = -1f..1f,
        display = "${(data.contrast * 100f).roundToInt()}",
        accent = EdiColors.AccentCyan
    ) { v -> onUpdateParams(data.brightness, v, data.saturation, data.temperature, data.sharpness, data.vignette) }

    EnhanceSliderRow(
        label = "Saturação",
        value = data.saturation,
        range = -1f..1f,
        display = "${(data.saturation * 100f).roundToInt()}",
        accent = EdiColors.AccentTeal
    ) { v -> onUpdateParams(data.brightness, data.contrast, v, data.temperature, data.sharpness, data.vignette) }

    EnhanceSliderRow(
        label = "Temperatura",
        value = data.temperature,
        range = -1f..1f,
        display = "${(data.temperature * 100f).roundToInt()}",
        accent = EdiColors.AccentAmber
    ) { v -> onUpdateParams(data.brightness, data.contrast, data.saturation, v, data.sharpness, data.vignette) }

    EnhanceSliderRow(
        label = "Nitidez (HDR)",
        value = data.sharpness,
        range = 0f..1f,
        display = "${(data.sharpness * 100f).roundToInt()}%",
        accent = EdiColors.AccentCyan
    ) { v -> onUpdateParams(data.brightness, data.contrast, data.saturation, data.temperature, v, data.vignette) }

    EnhanceSliderRow(
        label = "Vinheta",
        value = data.vignette,
        range = 0f..1f,
        display = "${(data.vignette * 100f).roundToInt()}%",
        accent = EdiColors.AccentPurple
    ) { v -> onUpdateParams(data.brightness, data.contrast, data.saturation, data.temperature, data.sharpness, v) }

    if (data.hasColorAdjustments()) {
        OutlinedButton(
            onClick = onResetColor,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(34.dp)
        ) {
            Icon(Icons.Default.Refresh, contentDescription = null, tint = EdiColors.TextSecondary, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text("Resetar Cor & Nitidez", color = EdiColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun EnhanceSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    accent: Color,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = EdiColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(78.dp)
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
            modifier = Modifier.weight(1f).height(24.dp)
        )
        Text(
            text = display,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(34.dp)
        )
    }
}

@Composable
private fun AiUpscaleSection(
    state: EnhanceUiState,
    context: ActiveEnhanceContext,
    activeData: VideoEnhanceData,
    onSelectVariant: (SuperResModelVariant) -> Unit,
    onSelectVideoFps: (Int) -> Unit,
    onDownloadModel: (SuperResModelVariant) -> Unit,
    onRunUpscale: () -> Unit,
    onCancelUpscale: () -> Unit,
    onRemoveUpscale: () -> Unit
) {
    // 1. Model Selector: Real-ESRGAN x4v3 vs Swin2SR x2
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SuperResModelVariant.entries.forEach { variant ->
            val sel = state.selectedVariant == variant
            val ready = if (state.statusFor(variant) is AiModelStatus.Ready) " ✓" else ""
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) EdiColors.AccentTeal.copy(alpha = 0.22f) else EdiColors.BgCard)
                    .border(
                        if (sel) 1.3.dp else 0.7.dp,
                        if (sel) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(enabled = !state.isProcessing) { onSelectVariant(variant) }
                    .padding(horizontal = 6.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${variant.shortLabel}$ready",
                    color = if (sel) EdiColors.AccentTeal else EdiColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }

    Text(
        text = if (state.selectedVariant == SuperResModelVariant.REALESRGAN_X4_V3) {
            "Real-ESRGAN General x4v3: remove borrão, ruído e reconstrói bordas nítidas em 4×."
        } else {
            "Swin2SR Transformer 2×: preservação natural de rostos, pele e texturas finas."
        },
        color = EdiColors.TextMuted,
        fontSize = 10.sp
    )

    // 2. Video FPS selector if target is a Video clip
    if (context.isVideo) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("FPS do vídeo:", color = EdiColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            listOf(8, 12, 18, 24).forEach { fps ->
                val sel = state.videoFps == fps
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) EdiColors.AccentCyan.copy(alpha = 0.20f) else EdiColors.BgCard)
                        .border(
                            if (sel) 1.dp else 0.6.dp,
                            if (sel) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable(enabled = !state.isProcessing) { onSelectVideoFps(fps) }
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("${fps}fps", color = if (sel) EdiColors.AccentCyan else EdiColors.TextPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // 3. Download / Upscale Progress / Action Button
    when (val status = state.currentModelStatus()) {
        is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
            Button(
                onClick = { onDownloadModel(state.selectedVariant) },
                colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentTeal),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(40.dp)
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Baixar ${state.selectedVariant.label}",
                    color = Color.Black,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        is AiModelStatus.Downloading -> {
            LinearProgressIndicator(
                progress = { status.progress },
                color = EdiColors.AccentTeal,
                trackColor = EdiColors.BorderSubtle,
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
            )
            Text(
                text = "Baixando ${state.selectedVariant.shortLabel}... ${(status.progress * 100).roundToInt()}% (${String.format("%.1f", status.downloadedMb)} / ${String.format("%.1f", status.totalMb)} MB)",
                color = EdiColors.TextSecondary,
                fontSize = 10.sp
            )
        }

        is AiModelStatus.Ready -> {
            if (state.isProcessing) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    color = EdiColors.AccentTeal,
                    trackColor = EdiColors.BorderSubtle,
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.stageText.ifBlank { "Melhorando qualidade..." },
                        color = EdiColors.AccentTeal,
                        fontSize = 10.sp,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = onCancelUpscale,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Cancelar", color = EdiColors.AccentRed, fontSize = 10.sp)
                    }
                }
            } else {
                Button(
                    onClick = onRunUpscale,
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentTeal),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(40.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (context.isVideo) {
                            "Aplicar Upscale IA no Vídeo (${state.selectedVariant.scaleFactor}×)"
                        } else {
                            "Aplicar Upscale IA na Foto (${state.selectedVariant.scaleFactor}×)"
                        },
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    // 4. Active Upscale Badge + Remove button
    if (activeData.hasUpscaledMedia() && !state.isProcessing) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(EdiColors.BgCard)
                .border(1.dp, EdiColors.AccentTeal.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val label = activeData.upscaleVariant?.shortLabel ?: "Upscale IA"
            Text(
                text = "✓ $label ativo neste clipe",
                color = EdiColors.AccentTeal,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onRemoveUpscale,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = EdiColors.AccentRed, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text("Remover", color = EdiColors.AccentRed, fontSize = 9.sp)
            }
        }
    }
}
