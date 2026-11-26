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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.BgRemovalUiState
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveBgRemovalContext
import kotlin.math.roundToInt

/**
 * AI Background Removal panel powered by Hugging Face BRIA RMBG-1.4 and BiRefNet-Lite ONNX.
 * Preserves both the person AND whatever objects they are holding in their hands.
 */
@Composable
fun BgRemovalToolPanel(
    bgState: BgRemovalUiState,
    bgContext: ActiveBgRemovalContext,
    onSelectVariant: (BgRemovalModelVariant) -> Unit,
    onSelectVideoFps: (Int) -> Unit,
    onEdgeSoftnessChange: (Float) -> Unit,
    onDownloadModel: (BgRemovalModelVariant) -> Unit,
    onRunRemoval: () -> Unit,
    onSelectBgMode: (CutoutBackgroundMode) -> Unit,
    onSelectBgColor: (Long) -> Unit,
    onPickCustomBgImage: () -> Unit,
    onRemoveCutout: () -> Unit,
    onClose: () -> Unit
) {
    val activeCutout = bgContext.cutout

    PanelContainer(
        title = "Recorte de Fundo IA (Pessoa + Objeto)",
        subtitle = "Alvo: ${bgContext.targetName} • Mantém pessoa e o que ela segura",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (activeCutout != null && !bgContext.isOverlayLayer) 250.dp else 215.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Model Selector: RMBG-1.4 (42 MB, fast) vs BiRefNet-Lite (94 MB, max detail)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BgRemovalModelVariant.entries.forEach { variant ->
                    val selected = bgState.selectedVariant == variant
                    val status = if (variant == BgRemovalModelVariant.RMBG_1_4) bgState.rmbgStatus else bgState.birefnetStatus
                    val readyMark = if (status is AiModelStatus.Ready) " ✓" else ""
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) EdiColors.AccentCyan.copy(alpha = 0.2f) else EdiColors.BgCard)
                            .border(
                                width = if (selected) 1.5.dp else 0.7.dp,
                                color = if (selected) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectVariant(variant) }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${variant.shortLabel}$readyMark",
                            color = if (selected) EdiColors.AccentCyan else EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            // Video FPS & Edge Softness controls
            if (bgContext.isVideo) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Qualidade vídeo:", color = EdiColors.TextSecondary, fontSize = 11.sp)
                    listOf(12 to "12 fps (Rápido)", 20 to "20 fps (Suave)").forEach { (fps, label) ->
                        val active = bgState.videoFps == fps
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) EdiColors.AccentPurple else EdiColors.BgCard)
                                .clickable { onSelectVideoFps(fps) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = label,
                                color = if (active) Color.Black else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            LabeledSliderRow(
                label = "Suavidade da borda (cabelo e objetos): ${(bgState.edgeSoftness * 100).roundToInt()}%",
                value = bgState.edgeSoftness,
                range = 0.05f..0.85f,
                onValueChange = onEdgeSoftnessChange
            )

            // Download or Run AI Cutout
            when (val status = bgState.currentModelStatus()) {
                is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                    val v = bgState.selectedVariant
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
                            text = "IA de segmentação de primeiro plano do Hugging Face: recorta o fundo mantendo a pessoa inteira, cabelos e qualquer objeto que ela esteja segurando. Baixa uma vez e roda 100% offline.",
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
                            text = "Baixando ${bgState.selectedVariant.shortLabel} do Hugging Face...",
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
                    if (bgState.isProcessing) {
                        LinearProgressIndicator(
                            progress = { bgState.progress },
                            color = EdiColors.AccentCyan,
                            trackColor = EdiColors.BorderSubtle,
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                        )
                        Text(bgState.stageText, color = EdiColors.AccentCyan, fontSize = 11.sp)
                    } else {
                        Button(
                            onClick = onRunRemoval,
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (activeCutout != null) "Recortar Novamente (${bgState.selectedVariant.shortLabel})"
                                else "Recortar Fundo Automático",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Replacement Background Controls once cutout is active!
            if (activeCutout != null && !bgState.isProcessing) {
                if (bgContext.isOverlayLayer) {
                    Text(
                        text = "✓ Recorte transparente ativo! A pessoa e os objetos que ela segura agora flutuam por cima do vídeo principal.",
                        color = EdiColors.AccentTeal,
                        fontSize = 11.sp
                    )
                } else {
                    Text("Fundo atrás da pessoa:", color = EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        CutoutBackgroundMode.entries.forEach { mode ->
                            val selected = activeCutout.bgMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (selected) EdiColors.AccentTeal else EdiColors.BgCard)
                                    .clickable {
                                        if (mode == CutoutBackgroundMode.CUSTOM_IMAGE) {
                                            onPickCustomBgImage()
                                        } else {
                                            onSelectBgMode(mode)
                                        }
                                    }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) Color.Black else EdiColors.TextPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    if (activeCutout.bgMode == CutoutBackgroundMode.SOLID_COLOR) {
                        val swatches = remember {
                            listOf(
                                0xFF00D148L, // Chroma Green
                                0xFF000000L, // Studio Black
                                0xFFFFFFFFL, // White
                                0xFF0B1E3AL, // Deep Navy
                                0xFF00B8D4L, // Cyan
                                0xFF7C4DFFL, // Studio Purple
                                0xFFFF5252L, // Red
                                0xFFFFCA28L  // Warm Yellow
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            swatches.forEach { argb ->
                                val isSel = activeCutout.bgColorArgb == argb
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .border(
                                            width = if (isSel) 2.2.dp else 1.dp,
                                            color = if (isSel) EdiColors.AccentCyan else Color.White.copy(alpha = 0.3f),
                                            shape = CircleShape
                                        )
                                        .clickable { onSelectBgColor(argb) }
                                )
                            }
                        }
                    }

                    if (activeCutout.bgMode == CutoutBackgroundMode.CUSTOM_IMAGE) {
                        OutlinedButton(
                            onClick = onPickCustomBgImage,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().height(34.dp)
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Escolher Outra Foto de Fundo", fontSize = 11.sp)
                        }
                    }
                }

                OutlinedButton(
                    onClick = onRemoveCutout,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().height(34.dp)
                ) {
                    Text("Remover Recorte (Restaurar Fundo Original)", color = EdiColors.AccentRed, fontSize = 11.sp)
                }
            }

            bgState.lastError?.let { err ->
                Text(err, color = EdiColors.AccentRed, fontSize = 10.sp)
            }
        }
    }
}
