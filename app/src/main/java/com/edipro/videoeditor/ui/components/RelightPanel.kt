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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightPreset
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.RelightUiState
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveRelightContext
import kotlin.math.roundToInt

private val studioColorSwatches: List<Pair<String, Long>> = listOf(
    "Quente" to 0xFFFFDFB8L,
    "Estúdio" to 0xFFFFF8EFL,
    "Frio" to 0xFFC5E4FFL,
    "Dourado" to 0xFFFFA53BL,
    "Magenta" to 0xFFFF2EA8L,
    "Ciano" to 0xFF00F0FFL,
    "Roxo" to 0xFF8B3DFFL,
    "Vermelho" to 0xFFFF3B4EL,
    "Esmeralda" to 0xFF00E676L
)

/**
 * CapCut-class AI 3D Relight panel powered by Hugging Face Depth Anything V2 Small ONNX.
 * Supports up to 4 draggable 3D virtual lights, Foreground/Background depth isolation,
 * animated universal keyframes (◆), and bonus 3D Depth Portrait Bokeh.
 */
@Composable
fun RelightToolPanel(
    relightState: RelightUiState,
    relightContext: ActiveRelightContext,
    onSelectVariant: (RelightDepthModelVariant) -> Unit,
    onSelectVideoFps: (Int) -> Unit,
    onDownloadModel: (RelightDepthModelVariant) -> Unit,
    onRunDepthAnalysis: () -> Unit,
    onCancelAnalysis: () -> Unit,
    onApplyPreset: (RelightPreset) -> Unit,
    onSelectLight: (String) -> Unit,
    onAddLight: () -> Unit,
    onDeleteLight: (String) -> Unit,
    onToggleLightEnabled: (String) -> Unit,
    onUpdateLight: (
        lightId: String,
        type: RelightLightType?,
        targetZone: RelightTargetZone?,
        colorArgb: Long?,
        z: Float?,
        intensity: Float?,
        radius: Float?,
        softness: Float?
    ) -> Unit,
    onUpdateSceneSettings: (
        ambientLevel: Float?,
        depthSplit: Float?,
        reliefStrength: Float?,
        portraitBlur: Float?
    ) -> Unit,
    onToggleShowHandles: () -> Unit,
    onRemoveRelight: () -> Unit,
    onClose: () -> Unit
) {
    val activeRelight = relightContext.relight
    val selectedLight = activeRelight?.lights?.firstOrNull { it.id == relightState.selectedLightId }
        ?: activeRelight?.lights?.firstOrNull()
    val evaluatedPose = selectedLight?.evaluateAt(relightContext.localOutputTimeMs)

    val depthStatusBadge = when {
        activeRelight?.hasAiDepthMap == true -> "Mapa 3D IA ativo • Arraste as luzes no vídeo"
        activeRelight != null -> "Prévia rápida ativa • Rode a IA 3D para relevo real"
        else -> "Escolha um preset ou analise o vídeo em 3D com IA"
    }

    PanelContainer(
        title = "Iluminação Artificial 3D IA",
        subtitle = "${relightContext.targetName} • $depthStatusBadge",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(275.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (relightContext.targetId == null) {
                Text(
                    text = "Adicione ou selecione um vídeo ou foto na timeline para criar iluminação artificial 3D.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            // 1. One-tap CapCut-style Studio & Neon Presets
            Text("Estilos prontos (1 toque):", color = EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RelightPreset.entries.forEach { preset ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(EdiColors.BgCard)
                            .border(0.8.dp, EdiColors.AccentAmber.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .clickable(enabled = !relightState.isAnalyzing) { onApplyPreset(preset) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = preset.label,
                            color = EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // 2. Depth Anything V2 Small AI 3D Engine Card (Hugging Face ONNX)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(EdiColors.BgCard)
                    .border(
                        width = if (activeRelight?.hasAiDepthMap == true) 1.dp else 0.7.dp,
                        color = if (activeRelight?.hasAiDepthMap == true) EdiColors.AccentAmber else EdiColors.BorderSubtle,
                        shape = RoundedCornerShape(10.dp)
                    )
                    .padding(9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Motor 3D Depth Anything V2 (Hugging Face)",
                        color = EdiColors.AccentAmber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (activeRelight?.hasAiDepthMap == true) {
                        Text("✓ 3D Ativo", color = EdiColors.AccentTeal, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Variant switcher: INT8 26 MB vs FP16 47 MB
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RelightDepthModelVariant.entries.forEach { variant ->
                        val selected = relightState.selectedVariant == variant
                        val readyMark = if (relightState.statusFor(variant) is AiModelStatus.Ready) " ✓" else ""
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (selected) EdiColors.AccentAmber.copy(alpha = 0.22f) else EdiColors.BgPanel)
                                .border(
                                    width = if (selected) 1.3.dp else 0.6.dp,
                                    color = if (selected) EdiColors.AccentAmber else EdiColors.BorderSubtle,
                                    shape = RoundedCornerShape(7.dp)
                                )
                                .clickable(enabled = !relightState.isAnalyzing) { onSelectVariant(variant) }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${variant.shortLabel}$readyMark",
                                color = if (selected) EdiColors.AccentAmber else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Video Depth FPS selector
                if (relightContext.isVideo) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("FPS 3D:", color = EdiColors.TextSecondary, fontSize = 10.sp)
                        listOf(12, 20, 24, 30).forEach { fps ->
                            val active = relightState.videoFps == fps
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) EdiColors.AccentAmber else EdiColors.BgPanel)
                                    .clickable(enabled = !relightState.isAnalyzing) { onSelectVideoFps(fps) }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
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

                when (val status = relightState.currentModelStatus()) {
                    is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                        val v = relightState.selectedVariant
                        if (status is AiModelStatus.Error) {
                            Text(status.message, color = EdiColors.AccentRed, fontSize = 10.sp)
                        }
                        Text(
                            text = "Calcula relevo 3D real do rosto, corpo e cenário para iluminar sombras reais, separar Pessoa/Fundo e criar Desfoque 3D offline.",
                            color = EdiColors.TextSecondary,
                            fontSize = 10.sp
                        )
                        Button(
                            onClick = { onDownloadModel(v) },
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentAmber),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().height(36.dp)
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Baixar ${v.shortLabel}", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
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
                            text = String.format("Baixando %.1f / %.1f MB (%d%%)", status.downloadedMb, status.totalMb, (status.progress * 100).roundToInt()),
                            color = EdiColors.AccentAmber,
                            fontSize = 10.sp
                        )
                    }

                    AiModelStatus.Ready -> {
                        if (relightState.isAnalyzing) {
                            LinearProgressIndicator(
                                progress = { relightState.progress },
                                color = EdiColors.AccentAmber,
                                trackColor = EdiColors.BorderSubtle,
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                text = "${(relightState.progress * 100).roundToInt()}% • ${relightState.stageText}",
                                color = EdiColors.AccentAmber,
                                fontSize = 10.sp
                            )
                            OutlinedButton(
                                onClick = onCancelAnalysis,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().height(33.dp)
                            ) {
                                Text("Cancelar Análise 3D", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            if (!relightState.lastError.isNullOrBlank()) {
                                Text(relightState.lastError, color = EdiColors.AccentRed, fontSize = 10.sp)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = onRunDepthAnalysis,
                                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentAmber),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f).height(36.dp)
                                ) {
                                    Icon(Icons.Default.LightMode, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = if (activeRelight?.hasAiDepthMap == true) "Reanalisar 3D" else "Analisar 3D com IA",
                                        color = Color.Black,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    )
                                }
                                if (activeRelight != null) {
                                    OutlinedButton(
                                        onClick = onToggleShowHandles,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.height(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (relightState.showLightHandlesOnPreview) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                            contentDescription = "Mostrar/ocultar pontos de luz",
                                            tint = EdiColors.AccentCyan,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = onRemoveRelight,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.height(36.dp)
                                    ) {
                                        Text("Remover", color = EdiColors.AccentRed, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Multi-Light Management & Live Light Parameters (visible as soon as relight is active)
            if (activeRelight != null && selectedLight != null && evaluatedPose != null) {
                // Light tabs row: Luz 1 | Luz 2 | + Luz
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    activeRelight.lights.forEachIndexed { idx, light ->
                        val isSel = light.id == selectedLight.id
                        val swatchColor = Color(light.colorArgb)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) swatchColor.copy(alpha = 0.24f) else EdiColors.BgCard)
                                .border(
                                    width = if (isSel) 1.5.dp else 0.7.dp,
                                    color = if (isSel) swatchColor else EdiColors.BorderSubtle,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { onSelectLight(light.id) }
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (light.enabled) swatchColor else EdiColors.TextMuted)
                            )
                            Text(
                                text = "${idx + 1}. ${light.name}" + if (light.keyframes.isNotEmpty()) " ◆" else "",
                                color = if (light.enabled) EdiColors.TextPrimary else EdiColors.TextMuted,
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }

                    if (activeRelight.lights.size < RelightData.MAX_LIGHTS) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(EdiColors.AccentCyan.copy(alpha = 0.16f))
                                .border(0.8.dp, EdiColors.AccentCyan, RoundedCornerShape(8.dp))
                                .clickable(onClick = onAddLight)
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = EdiColors.AccentCyan, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Nova Luz", color = EdiColors.AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Selected light quick actions (Enable toggle + Delete + Hint for universal ◆ keyframes)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Arraste a lâmpada no preview • Use ◆ para animar a luz",
                        color = EdiColors.TextMuted,
                        fontSize = 10.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (selectedLight.enabled) EdiColors.AccentTeal.copy(alpha = 0.2f) else EdiColors.BgCard)
                                .clickable { onToggleLightEnabled(selectedLight.id) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (selectedLight.enabled) "Ligada" else "Apagada",
                                color = if (selectedLight.enabled) EdiColors.AccentTeal else EdiColors.TextMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (activeRelight.lights.size > 1) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(EdiColors.AccentRed.copy(alpha = 0.16f))
                                    .clickable { onDeleteLight(selectedLight.id) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Excluir luz", tint = EdiColors.AccentRed, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                // Light Type selector: Ponto 3D | Holofote | Direcional | Contorno
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    RelightLightType.entries.forEach { lt ->
                        val active = selectedLight.type == lt
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) EdiColors.AccentAmber else EdiColors.BgCard)
                                .clickable {
                                    onUpdateLight(selectedLight.id, lt, null, null, null, null, null, null)
                                }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = lt.label,
                                color = if (active) Color.Black else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Depth Target Zone selector: Cena Toda | Pessoa / Frente | Fundo
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    RelightTargetZone.entries.forEach { zone ->
                        val active = selectedLight.targetZone == zone
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
                                .clickable {
                                    onUpdateLight(selectedLight.id, null, zone, null, null, null, null, null)
                                }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = zone.label,
                                color = if (active) Color.Black else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Studio & Neon Color Swatches
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    studioColorSwatches.forEach { (label, argb) ->
                        val isSel = selectedLight.colorArgb == argb
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable {
                                onUpdateLight(selectedLight.id, null, null, argb, null, null, null, null)
                            }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (isSel) 2.2.dp else 0.8.dp,
                                        color = if (isSel) Color.White else EdiColors.BorderSubtle,
                                        shape = CircleShape
                                    )
                            )
                            Text(
                                text = label,
                                color = if (isSel) Color.White else EdiColors.TextMuted,
                                fontSize = 8.sp
                            )
                        }
                    }
                }

                // Selected Light Sliders
                LabeledSliderRow(
                    label = "Intensidade: ${(evaluatedPose.intensity * 100f).roundToInt()}%",
                    value = evaluatedPose.intensity,
                    range = 0f..2.5f,
                    onValueChange = { v -> onUpdateLight(selectedLight.id, null, null, null, null, v, null, null) }
                )
                LabeledSliderRow(
                    label = "Raio / Alcance: ${(evaluatedPose.radius * 100f).roundToInt()}%",
                    value = evaluatedPose.radius,
                    range = 0.15f..1.55f,
                    onValueChange = { v -> onUpdateLight(selectedLight.id, null, null, null, null, null, v, null) }
                )
                LabeledSliderRow(
                    label = "Profundidade 3D (Z): ${(evaluatedPose.z * 100f).roundToInt()}% (Frente ↔ Fundo)",
                    value = evaluatedPose.z,
                    range = 0.08f..1.40f,
                    onValueChange = { v -> onUpdateLight(selectedLight.id, null, null, null, v, null, null, null) }
                )
                LabeledSliderRow(
                    label = "Suavidade da luz: ${(selectedLight.softness * 100f).roundToInt()}%",
                    value = selectedLight.softness,
                    range = 0.05f..1.0f,
                    onValueChange = { v -> onUpdateLight(selectedLight.id, null, null, null, null, null, null, v) }
                )

                // Global 3D Scene Controls
                Spacer(Modifier.height(2.dp))
                Text("Ajuste Geral da Cena 3D", color = EdiColors.AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                LabeledSliderRow(
                    label = "Luz Ambiente / Sombra: ${(activeRelight.ambientLevel * 100f).roundToInt()}%",
                    value = activeRelight.ambientLevel,
                    range = 0.18f..1.35f,
                    onValueChange = { v -> onUpdateSceneSettings(v, null, null, null) }
                )
                LabeledSliderRow(
                    label = "Relevo 3D (Normais): ${(activeRelight.reliefStrength * 100f).roundToInt()}%",
                    value = activeRelight.reliefStrength,
                    range = 0.20f..2.40f,
                    onValueChange = { v -> onUpdateSceneSettings(null, null, v, null) }
                )
                LabeledSliderRow(
                    label = "Separação Pessoa / Fundo: ${(activeRelight.depthSplit * 100f).roundToInt()}%",
                    value = activeRelight.depthSplit,
                    range = 0.15f..0.85f,
                    onValueChange = { v -> onUpdateSceneSettings(null, v, null, null) }
                )
                LabeledSliderRow(
                    label = "Desfoque Retrato 3D (Bokeh): ${(activeRelight.portraitBlur * 100f).roundToInt()}%",
                    value = activeRelight.portraitBlur,
                    range = 0f..1.0f,
                    onValueChange = { v -> onUpdateSceneSettings(null, null, null, v) }
                )
            }
        }
    }
}
