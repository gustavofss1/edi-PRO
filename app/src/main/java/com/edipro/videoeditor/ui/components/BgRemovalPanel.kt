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
    onCancelRemoval: () -> Unit,
    onSelectBgMode: (CutoutBackgroundMode) -> Unit,
    onSelectBgColor: (Long) -> Unit,
    onPickCustomBgImage: () -> Unit,
    onMoveMainCutoutToLayer: () -> Unit,
    onRemoveCutout: () -> Unit,
    onClose: () -> Unit
) {
    val activeCutout = bgContext.cutout

    PanelContainer(
        title = "Recortar Fundo IA (Chroma / Cenário)",
        subtitle = "Alvo: ${bgContext.targetName} • Remove o fundo mantendo pessoa e objetos",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (activeCutout != null && !bgContext.isOverlayLayer) 275.dp else 225.dp)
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
                            .clickable(enabled = !bgState.isProcessing) { onSelectVariant(variant) }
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

            // Video Cutout FPS selector (up to 30 fps!)
            if (bgContext.isVideo) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("FPS do recorte:", color = EdiColors.TextSecondary, fontSize = 11.sp)
                    listOf(12, 20, 24, 30).forEach { fps ->
                        val active = bgState.videoFps == fps
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
                                .clickable(enabled = !bgState.isProcessing) { onSelectVideoFps(fps) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "$fps fps",
                                color = if (active) Color.Black else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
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
                            text = "Remove completamente o fundo (estilo Chroma Key) mantendo a pessoa e objetos segurados, pronto para colocar em qualquer cenário de foto ou vídeo. Roda 100% offline.",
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
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(EdiColors.BgCard)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { bgState.progress },
                                color = EdiColors.AccentCyan,
                                trackColor = EdiColors.BorderSubtle,
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                text = "${(bgState.progress * 100).roundToInt()}% • ${bgState.stageText}",
                                color = EdiColors.AccentCyan,
                                fontSize = 11.sp
                            )
                            OutlinedButton(
                                onClick = onCancelRemoval,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().height(34.dp)
                            ) {
                                Text("Cancelar Recorte", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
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
                                else "Remover Fundo (Chroma IA)",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Replacement Scenario / Chroma Key Controls once cutout is active!
            if (activeCutout != null && !bgState.isProcessing) {
                if (bgContext.isOverlayLayer) {
                    Text(
                        text = "✓ Fundo removido! A pessoa e os objetos estão recortados sobre o cenário da faixa principal.",
                        color = EdiColors.AccentTeal,
                        fontSize = 11.sp
                    )
                } else {
                    Text("Cenário / Fundo atrás da pessoa:", color = EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    val availableModes = listOf(
                        CutoutBackgroundMode.TRANSPARENT,
                        CutoutBackgroundMode.CUSTOM_IMAGE,
                        CutoutBackgroundMode.SOLID_COLOR
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        availableModes.forEach { mode ->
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
                                    .padding(vertical = 7.dp),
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
                                0xFF0047BBL, // Chroma Blue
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
                            Text("Escolher Outro Cenário (Foto)", fontSize = 11.sp)
                        }
                    }

                    OutlinedButton(
                        onClick = onMoveMainCutoutToLayer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().height(34.dp)
                    ) {
                        Text("Enviar para Camada (para colocar sobre outro vídeo)", color = EdiColors.AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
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
