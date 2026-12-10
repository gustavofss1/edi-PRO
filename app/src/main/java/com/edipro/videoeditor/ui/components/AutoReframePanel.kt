package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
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
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AutoReframeUiState
import com.edipro.videoeditor.model.FaceDetectorModelVariant
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeSmoothness
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveReframeContext
import kotlin.math.roundToInt

/**
 * CapCut-style Auto-Reframe & Face Tracking panel powered by Hugging Face OpenCV YuNet ONNX (0.23 MB).
 * Keeps the speaker/subject smoothly framed when adapting 16:9 videos to 9:16 Reels, 1:1, or 4:5.
 */
@Composable
fun AutoReframeToolPanel(
    reframeState: AutoReframeUiState,
    reframeContext: ActiveReframeContext,
    currentAspectRatio: AspectRatioPreset,
    onSelectAspectRatio: (AspectRatioPreset) -> Unit,
    onSelectFramingMode: (ReframeFramingMode) -> Unit,
    onSelectSmoothness: (ReframeSmoothness) -> Unit,
    onManualZoomBoostChange: (Float) -> Unit,
    onDownloadModel: () -> Unit,
    onRunAutoReframe: () -> Unit,
    onCancelTracking: () -> Unit,
    onRemoveReframe: () -> Unit,
    onClose: () -> Unit
) {
    PanelContainer(
        title = "Auto-Enquadramento IA (YuNet)",
        subtitle = "Alvo: ${reframeContext.targetName} • Segue rosto/sujeito automaticamente",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(275.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Quick Output Aspect Ratio selector (e.g., 16:9 -> 9:16 Reels in 1 tap!)
            Text("Formato do vídeo (Proporção)", color = EdiColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                AspectRatioPreset.entries.forEach { aspect ->
                    val sel = currentAspectRatio == aspect
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(
                                if (sel) 1.3.dp else 0.6.dp,
                                if (sel) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                RoundedCornerShape(7.dp)
                            )
                            .clickable(enabled = !reframeState.isTracking) { onSelectAspectRatio(aspect) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = aspect.label,
                            color = if (sel) EdiColors.AccentCyan else EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (reframeContext.targetId == null) {
                Text(
                    text = "Adicione um vídeo ou foto na faixa principal para ativar o rastreamento facial automático.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            // 2. Framing Mode chips
            Text("Estilo de enquadramento", color = EdiColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                ReframeFramingMode.entries.forEach { mode ->
                    val sel = reframeState.framingMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) EdiColors.AccentPurple.copy(alpha = 0.24f) else EdiColors.BgCard)
                            .border(
                                if (sel) 1.2.dp else 0.6.dp,
                                if (sel) EdiColors.AccentPurple else EdiColors.BorderSubtle,
                                RoundedCornerShape(7.dp)
                            )
                            .clickable(enabled = !reframeState.isTracking) { onSelectFramingMode(mode) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = mode.label,
                            color = if (sel) EdiColors.AccentPurple else EdiColors.TextPrimary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            // 3. Gimbal Smoothness chips
            Text("Estabilização de câmera (Gimbal)", color = EdiColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                ReframeSmoothness.entries.forEach { sm ->
                    val sel = reframeState.smoothness == sm
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) EdiColors.AccentTeal.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(
                                if (sel) 1.2.dp else 0.6.dp,
                                if (sel) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                                RoundedCornerShape(7.dp)
                            )
                            .clickable(enabled = !reframeState.isTracking) { onSelectSmoothness(sm) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = sm.label,
                            color = if (sel) EdiColors.AccentTeal else EdiColors.TextPrimary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            // 4. Download YuNet / Tracking Progress / Action Button
            when (val status = reframeState.modelStatus) {
                is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                    Button(
                        onClick = onDownloadModel,
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentPurple),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(40.dp)
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Baixar ${FaceDetectorModelVariant.YUNET_2023MAR.label}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                is AiModelStatus.Downloading -> {
                    LinearProgressIndicator(
                        progress = { status.progress },
                        color = EdiColors.AccentPurple,
                        trackColor = EdiColors.BorderSubtle,
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = "Baixando YuNet Face IA... ${(status.progress * 100).roundToInt()}%",
                        color = EdiColors.TextSecondary,
                        fontSize = 10.sp
                    )
                }

                is AiModelStatus.Ready -> {
                    if (reframeState.isTracking) {
                        LinearProgressIndicator(
                            progress = { reframeState.progress },
                            color = EdiColors.AccentPurple,
                            trackColor = EdiColors.BorderSubtle,
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = reframeState.stageText.ifBlank { "Rastreando rosto..." },
                                color = EdiColors.AccentPurple,
                                fontSize = 10.sp,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = onCancelTracking,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("Cancelar", color = EdiColors.AccentRed, fontSize = 10.sp)
                            }
                        }
                    } else {
                        Button(
                            onClick = onRunAutoReframe,
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentPurple),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(40.dp)
                        ) {
                            Icon(Icons.Default.CenterFocusStrong, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Rastrear Rosto e Auto-Enquadrar",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // 5. Active Reframe Summary + Live Zoom Extra Slider + Remove Button
            val activeReframe = reframeContext.reframe
            if (activeReframe != null && activeReframe.isMeaningful() && !reframeState.isTracking) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(EdiColors.BgCard)
                        .border(1.dp, EdiColors.AccentPurple.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "✓ Rastreamento ativo (${activeReframe.facesDetectedFrames}/${activeReframe.totalAnalyzedFrames} quadros c/ rosto)",
                            color = EdiColors.AccentTeal,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = onRemoveReframe,
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = EdiColors.AccentRed, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Remover", color = EdiColors.AccentRed, fontSize = 9.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Zoom Extra", color = EdiColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(68.dp))
                        Slider(
                            value = activeReframe.manualZoomBoost,
                            onValueChange = onManualZoomBoostChange,
                            valueRange = 1.0f..2.0f,
                            colors = SliderDefaults.colors(
                                thumbColor = EdiColors.AccentPurple,
                                activeTrackColor = EdiColors.AccentPurple
                            ),
                            modifier = Modifier.weight(1f).height(24.dp)
                        )
                        Text(
                            text = "${String.format("%.2fx", activeReframe.manualZoomBoost)}",
                            color = EdiColors.AccentPurple,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(38.dp)
                        )
                    }
                }
            }

            if (!reframeState.lastError.isNullOrBlank()) {
                Text(
                    text = reframeState.lastError,
                    color = EdiColors.AccentRed,
                    fontSize = 11.sp
                )
            }
        }
    }
}
