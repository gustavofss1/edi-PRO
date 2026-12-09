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
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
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
import com.edipro.videoeditor.model.BeatDensityMode
import com.edipro.videoeditor.model.SileroVadModelVariant
import com.edipro.videoeditor.model.SmartCutMode
import com.edipro.videoeditor.model.SmartCutUiState
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveCaptionContext
import kotlin.math.roundToInt

/**
 * CapCut-style Smart Cut IA panel combining:
 *  1) Automatic Silence Removal (Jump-Cut) powered by Hugging Face Silero VAD v5 ONNX (~2.2 MB).
 *  2) Automatic Musical Beat Detection (Spectral Flux + BPM) with golden timeline markers & beat-sync cutting.
 */
@Composable
fun SmartCutToolPanel(
    smartCutState: SmartCutUiState,
    audioContext: ActiveCaptionContext,
    beatMarkersCount: Int,
    onSelectMode: (SmartCutMode) -> Unit,
    onThresholdChange: (Float) -> Unit,
    onMinSilenceChange: (Long) -> Unit,
    onPaddingChange: (Long) -> Unit,
    onSelectBeatDensity: (BeatDensityMode) -> Unit,
    onDownloadVadModel: () -> Unit,
    onAnalyzeSilences: () -> Unit,
    onApplySilenceCut: (removeSilences: Boolean) -> Unit,
    onDetectBeats: () -> Unit,
    onCutVideoOnBeats: () -> Unit,
    onClearBeatMarkers: () -> Unit,
    onCancelAnalysis: () -> Unit,
    onClose: () -> Unit
) {
    PanelContainer(
        title = "Corte IA (Silero VAD + Batidas)",
        subtitle = "Áudio alvo: ${audioContext.targetName}",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(275.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Mode Switcher: Cortar Silêncios | Batidas / Ritmo
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmartCutMode.entries.forEach { mode ->
                    val active = smartCutState.mode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) EdiColors.AccentAmber.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(
                                width = if (active) 1.4.dp else 0.7.dp,
                                color = if (active) EdiColors.AccentAmber else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = !smartCutState.isAnalyzing) { onSelectMode(mode) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = mode.label,
                            color = if (active) EdiColors.AccentAmber else EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (audioContext.targetId == null) {
                Text(
                    text = "Adicione um vídeo ou áudio na timeline para detectar silêncios ou batidas musicais.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            if (smartCutState.mode == SmartCutMode.SILENCE_CUT) {
                SilenceCutTabContent(
                    state = smartCutState,
                    targetId = audioContext.targetId,
                    onThresholdChange = onThresholdChange,
                    onMinSilenceChange = onMinSilenceChange,
                    onPaddingChange = onPaddingChange,
                    onDownloadVadModel = onDownloadVadModel,
                    onAnalyzeSilences = onAnalyzeSilences,
                    onApplySilenceCut = onApplySilenceCut,
                    onCancelAnalysis = onCancelAnalysis
                )
            } else {
                BeatSyncTabContent(
                    state = smartCutState,
                    beatMarkersCount = beatMarkersCount,
                    onSelectBeatDensity = onSelectBeatDensity,
                    onDetectBeats = onDetectBeats,
                    onCutVideoOnBeats = onCutVideoOnBeats,
                    onClearBeatMarkers = onClearBeatMarkers,
                    onCancelAnalysis = onCancelAnalysis
                )
            }

            if (!smartCutState.lastError.isNullOrBlank()) {
                Text(
                    text = smartCutState.lastError,
                    color = EdiColors.AccentRed,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun SilenceCutTabContent(
    state: SmartCutUiState,
    targetId: String,
    onThresholdChange: (Float) -> Unit,
    onMinSilenceChange: (Long) -> Unit,
    onPaddingChange: (Long) -> Unit,
    onDownloadVadModel: () -> Unit,
    onAnalyzeSilences: () -> Unit,
    onApplySilenceCut: (Boolean) -> Unit,
    onCancelAnalysis: () -> Unit
) {
    // 1. Speech Sensitivity Slider
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Sensibilidade de fala (Silero VAD)",
            color = EdiColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "${(state.speechThreshold * 100f).roundToInt()}%",
            color = EdiColors.AccentAmber,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
    Slider(
        value = state.speechThreshold,
        onValueChange = onThresholdChange,
        valueRange = 0.20f..0.80f,
        enabled = !state.isAnalyzing,
        colors = SliderDefaults.colors(
            thumbColor = EdiColors.AccentAmber,
            activeTrackColor = EdiColors.AccentAmber
        ),
        modifier = Modifier.height(26.dp)
    )

    // 2. Min Silence Duration & Padding chips
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Silêncio mín.", color = EdiColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(300L to "0.3s", 500L to "0.5s", 800L to "0.8s", 1200L to "1.2s").forEach { (ms, label) ->
                    val sel = state.minSilenceMs == ms
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) EdiColors.AccentCyan.copy(alpha = 0.20f) else EdiColors.BgCard)
                            .border(
                                if (sel) 1.dp else 0.5.dp,
                                if (sel) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                RoundedCornerShape(6.dp)
                            )
                            .clickable(enabled = !state.isAnalyzing) { onMinSilenceChange(ms) }
                            .padding(vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = if (sel) EdiColors.AccentCyan else EdiColors.TextPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Margem (Respiro)", color = EdiColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(60L to "60ms", 120L to "120ms", 200L to "200ms").forEach { (ms, label) ->
                    val sel = state.paddingMs == ms
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) EdiColors.AccentTeal.copy(alpha = 0.20f) else EdiColors.BgCard)
                            .border(
                                if (sel) 1.dp else 0.5.dp,
                                if (sel) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                                RoundedCornerShape(6.dp)
                            )
                            .clickable(enabled = !state.isAnalyzing) { onPaddingChange(ms) }
                            .padding(vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = if (sel) EdiColors.AccentTeal else EdiColors.TextPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // 3. Model Download / Analyze Progress / Action Buttons
    when (val status = state.vadModelStatus) {
        is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
            Button(
                onClick = onDownloadVadModel,
                colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentAmber),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(40.dp)
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Baixar ${SileroVadModelVariant.SILERO_VAD_V5.label}",
                    color = Color.Black,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        is AiModelStatus.Downloading -> {
            LinearProgressIndicator(
                progress = { status.progress },
                color = EdiColors.AccentAmber,
                trackColor = EdiColors.BorderSubtle,
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
            )
            Text(
                text = "Baixando Silero VAD v5... ${(status.progress * 100).roundToInt()}% (${String.format("%.1f", status.downloadedMb)} / ${String.format("%.1f", status.totalMb)} MB)",
                color = EdiColors.TextSecondary,
                fontSize = 10.sp
            )
        }

        is AiModelStatus.Ready -> {
            if (state.isAnalyzing) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    color = EdiColors.AccentAmber,
                    trackColor = EdiColors.BorderSubtle,
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.stageText.ifBlank { "Analisando voz..." },
                        color = EdiColors.AccentAmber,
                        fontSize = 10.sp,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = onCancelAnalysis,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Cancelar", color = EdiColors.AccentRed, fontSize = 10.sp)
                    }
                }
            } else {
                Button(
                    onClick = onAnalyzeSilences,
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentAmber),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(38.dp)
                ) {
                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Detectar Silêncios com Silero VAD",
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    // 4. Detected Silences Result Card + Jump-Cut Apply Buttons
    val analysis = state.lastSilenceResult?.takeIf { it.targetId == targetId }
    if (analysis != null && !state.isAnalyzing) {
        val savedSec = analysis.removedDurationMs / 1000f
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(EdiColors.BgCard)
                .border(1.dp, EdiColors.AccentTeal.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (analysis.silenceCount > 0) {
                    "${analysis.silenceCount} pausas detectadas • ${analysis.keepIntervals.size} trechos de fala • -${String.format("%.1fs", savedSec)} economizados"
                } else {
                    "Nenhum silêncio acima de ${state.minSilenceMs}ms detectado neste clipe."
                },
                color = if (analysis.silenceCount > 0) EdiColors.AccentTeal else EdiColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )

            if (analysis.silenceCount > 0 && analysis.keepIntervals.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { onApplySilenceCut(true) },
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentTeal),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1.3f).height(36.dp)
                    ) {
                        Icon(Icons.Default.ContentCut, contentDescription = null, tint = Color.Black, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cortar Silêncios", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { onApplySilenceCut(false) },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Text("Apenas Fatiar", color = EdiColors.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun BeatSyncTabContent(
    state: SmartCutUiState,
    beatMarkersCount: Int,
    onSelectBeatDensity: (BeatDensityMode) -> Unit,
    onDetectBeats: () -> Unit,
    onCutVideoOnBeats: () -> Unit,
    onClearBeatMarkers: () -> Unit,
    onCancelAnalysis: () -> Unit
) {
    Text(
        text = "Detecta o BPM e marca pontos dourados na régua da timeline automaticamente (100% offline, sem download).",
        color = EdiColors.TextSecondary,
        fontSize = 10.sp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BeatDensityMode.entries.forEach { density ->
            val sel = state.beatDensity == density
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) EdiColors.AccentCyan.copy(alpha = 0.20f) else EdiColors.BgCard)
                    .border(
                        if (sel) 1.2.dp else 0.6.dp,
                        if (sel) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(enabled = !state.isAnalyzing) { onSelectBeatDensity(density) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = density.label,
                    color = if (sel) EdiColors.AccentCyan else EdiColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    if (state.isAnalyzing) {
        LinearProgressIndicator(
            progress = { state.progress },
            color = EdiColors.AccentCyan,
            trackColor = EdiColors.BorderSubtle,
            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = state.stageText.ifBlank { "Analisando batidas..." },
                color = EdiColors.AccentCyan,
                fontSize = 10.sp,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onCancelAnalysis,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Text("Cancelar", color = EdiColors.AccentRed, fontSize = 10.sp)
            }
        }
    } else {
        Button(
            onClick = onDetectBeats,
            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().height(40.dp)
        ) {
            Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Detectar Batidas e Marcar na Timeline",
                color = Color.Black,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }

    if (beatMarkersCount > 0 && !state.isAnalyzing) {
        val bpmText = state.lastBeatResult?.estimatedBpm?.takeIf { it > 0 }?.let { "$it BPM • " } ?: ""
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(EdiColors.BgCard)
                .border(1.dp, EdiColors.AccentAmber.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "$bpmText$beatMarkersCount marcadores dourados na timeline (toque nos pontos da régua para pular)",
                color = EdiColors.AccentAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = onCutVideoOnBeats,
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentAmber),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1.4f).height(36.dp)
                ) {
                    Icon(Icons.Default.ContentCut, contentDescription = null, tint = Color.Black, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cortar Vídeo nas Batidas", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onClearBeatMarkers,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(0.7f).height(36.dp)
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = EdiColors.AccentRed, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Limpar", color = EdiColors.AccentRed, fontSize = 10.sp)
                }
            }
        }
    }
}
