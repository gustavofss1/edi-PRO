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
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Style
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import com.edipro.videoeditor.model.AutoCaptionUiState
import com.edipro.videoeditor.model.CaptionLanguage
import com.edipro.videoeditor.model.CaptionStylePreset
import com.edipro.videoeditor.model.WhisperModelVariant
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveCaptionContext
import kotlin.math.roundToInt

/**
 * CapCut-style Auto Captions panel powered by Hugging Face Whisper Tiny / Base INT8 ONNX.
 * Generates synced editable text blocks directly onto a dedicated "Legendas IA" layer track.
 */
@Composable
fun AutoCaptionToolPanel(
    captionState: AutoCaptionUiState,
    captionContext: ActiveCaptionContext,
    existingCaptionCount: Int,
    onSelectVariant: (WhisperModelVariant) -> Unit,
    onSelectLanguage: (CaptionLanguage) -> Unit,
    onSelectStylePreset: (CaptionStylePreset) -> Unit,
    onSelectMaxWords: (Int) -> Unit,
    onToggleUppercase: (Boolean) -> Unit,
    onDownloadModel: (WhisperModelVariant) -> Unit,
    onGenerateCaptions: () -> Unit,
    onCancelTranscription: () -> Unit,
    onApplyStyleToExistingCaptions: () -> Unit,
    onClearAllCaptions: () -> Unit,
    onClose: () -> Unit
) {
    PanelContainer(
        title = "Legendas Automáticas IA (Whisper)",
        subtitle = "Áudio alvo: ${captionContext.targetName} • Offline em Português",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(275.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (captionContext.targetId == null) {
                Text(
                    text = "Adicione um vídeo ou áudio na timeline para gerar legendas automáticas sincronizadas.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            // 1. Model Variant Selector: Whisper Tiny (39 MB) vs Whisper Base (74 MB)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WhisperModelVariant.entries.forEach { variant ->
                    val selected = captionState.selectedVariant == variant
                    val readyMark = if (captionState.statusFor(variant) is AiModelStatus.Ready) " ✓" else ""
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) EdiColors.AccentCyan.copy(alpha = 0.20f) else EdiColors.BgCard)
                            .border(
                                width = if (selected) 1.4.dp else 0.7.dp,
                                color = if (selected) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = !captionState.isTranscribing) { onSelectVariant(variant) }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${variant.shortLabel}$readyMark",
                            color = if (selected) EdiColors.AccentCyan else EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            // 2. Language Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Idioma:", color = EdiColors.TextSecondary, fontSize = 11.sp)
                CaptionLanguage.entries.forEach { lang ->
                    val active = captionState.language == lang
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
                            .clickable(enabled = !captionState.isTranscribing) { onSelectLanguage(lang) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = lang.label,
                            color = if (active) Color.Black else EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 3. Viral Caption Style Presets (CapCut-style)
            Text("Estilo da legenda:", color = EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CaptionStylePreset.entries.forEach { preset ->
                    val active = captionState.stylePreset == preset
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (preset.backgroundColorArgb != 0L) Color(preset.backgroundColorArgb) else EdiColors.BgCard)
                            .border(
                                width = if (active) 1.8.dp else 0.7.dp,
                                color = if (active) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectStylePreset(preset) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = preset.label,
                            color = Color(preset.textColorArgb),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 4. Words per caption block + Uppercase toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Ritmo:", color = EdiColors.TextSecondary, fontSize = 10.sp)
                    listOf(3 to "3 pal.", 4 to "4 pal.", 6 to "6 pal.", 10 to "Frase").forEach { (count, lbl) ->
                        val active = captionState.maxWordsPerCaption == count
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) EdiColors.AccentTeal else EdiColors.BgCard)
                                .clickable(enabled = !captionState.isTranscribing) { onSelectMaxWords(count) }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = lbl,
                                color = if (active) Color.Black else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("ABC", color = EdiColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(4.dp))
                    Switch(
                        checked = captionState.uppercase,
                        onCheckedChange = onToggleUppercase,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = EdiColors.AccentCyan)
                    )
                }
            }

            // 5. Download / Transcribe Action Card
            when (val status = captionState.currentModelStatus()) {
                is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                    val v = captionState.selectedVariant
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EdiColors.BgCard)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${v.label} (${v.repo})",
                            color = EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Transcreve a fala do vídeo offline com timestamps exatos e cria blocos editáveis na camada 'Legendas IA' (use as 90 fontes e cores do editor).",
                            color = EdiColors.TextSecondary,
                            fontSize = 10.sp
                        )
                        if (status is AiModelStatus.Error) {
                            Text(status.message, color = EdiColors.AccentRed, fontSize = 10.sp)
                        }
                        Button(
                            onClick = { onDownloadModel(v) },
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Baixar ${v.shortLabel}", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                is AiModelStatus.Downloading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EdiColors.BgCard)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Baixando ${captionState.selectedVariant.shortLabel} do Hugging Face...",
                            color = EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LinearProgressIndicator(
                            progress = { status.progress },
                            color = EdiColors.AccentCyan,
                            trackColor = EdiColors.BorderSubtle,
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                        Text(
                            text = String.format("%.1f MB / %.1f MB (%d%%)", status.downloadedMb, status.totalMb, (status.progress * 100).roundToInt()),
                            color = EdiColors.AccentCyan,
                            fontSize = 10.sp
                        )
                    }
                }

                AiModelStatus.Ready -> {
                    if (captionState.isTranscribing) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(EdiColors.BgCard)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { captionState.progress },
                                color = EdiColors.AccentCyan,
                                trackColor = EdiColors.BorderSubtle,
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                text = "${(captionState.progress * 100).roundToInt()}% • ${captionState.stageText}",
                                color = EdiColors.AccentCyan,
                                fontSize = 11.sp
                            )
                            OutlinedButton(
                                onClick = onCancelTranscription,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().height(34.dp)
                            ) {
                                Text("Cancelar Transcrição", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        if (!captionState.lastError.isNullOrBlank()) {
                            Text(captionState.lastError, color = EdiColors.AccentRed, fontSize = 10.sp)
                        }
                        Button(
                            onClick = onGenerateCaptions,
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.ClosedCaption, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (existingCaptionCount > 0) "Regerar Legendas IA" else "Gerar Legendas Automáticas",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }

                        if (existingCaptionCount > 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onApplyStyleToExistingCaptions,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f).height(34.dp)
                                ) {
                                    Icon(Icons.Default.Style, contentDescription = null, tint = EdiColors.AccentCyan, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Aplicar Estilo ($existingCaptionCount)", color = EdiColors.AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = onClearAllCaptions,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = EdiColors.AccentRed, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("Limpar", color = EdiColors.AccentRed, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
