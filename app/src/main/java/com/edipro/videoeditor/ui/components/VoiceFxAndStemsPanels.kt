package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SpatialAudioOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationUiState
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.VoiceFxUiState
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveStemsContext
import kotlin.math.roundToInt

// -----------------------------------------------------------------------------
// 1. VOICE EFFECTS PANEL (Esquilo, Gigante, Robô, Eco)
// -----------------------------------------------------------------------------

@Composable
fun VoiceFxToolPanel(
    fxState: VoiceFxUiState,
    targetClipName: String,
    activeEffectOnClip: VoiceEffectType,
    onSelectAndApplyEffect: (VoiceEffectType) -> Unit,
    onIntensityChange: (Float) -> Unit,
    onPreviewEffect: () -> Unit,
    onStopPreview: () -> Unit,
    onClose: () -> Unit
) {
    PanelContainer(
        title = "Efeitos de Voz",
        subtitle = "Alvo: $targetClipName • Ativo: ${activeEffectOnClip.label}",
        onClose = onClose
    ) {
        // Horizontal effect cards: Normal, Esquilo, Gigante, Robô, Eco
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VoiceEffectType.entries.forEach { effect ->
                val isSelected = activeEffectOnClip == effect
                val (icon, accent) = when (effect) {
                    VoiceEffectType.NONE -> Icons.Default.Mic to EdiColors.TextSecondary
                    VoiceEffectType.CHIPMUNK -> Icons.Default.RecordVoiceOver to EdiColors.AccentAmber
                    VoiceEffectType.GIANT -> Icons.Default.SpatialAudioOff to EdiColors.AccentPurple
                    VoiceEffectType.ROBOT -> Icons.Default.SmartToy to EdiColors.AccentCyan
                    VoiceEffectType.ECHO -> Icons.Default.SurroundSound to EdiColors.AccentTeal
                }
                VoiceEffectCard(
                    effect = effect,
                    icon = icon,
                    accent = accent,
                    isSelected = isSelected,
                    enabled = !fxState.isProcessing,
                    onClick = { onSelectAndApplyEffect(effect) }
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        LabeledSliderRow(
            label = "Intensidade do efeito: ${(fxState.intensity * 100).roundToInt()}%",
            value = fxState.intensity,
            range = 0.2f..1.0f,
            onValueChange = onIntensityChange
        )

        if (fxState.isProcessing) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { fxState.progress },
                color = EdiColors.AccentCyan,
                trackColor = EdiColors.BorderSubtle,
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
            )
            Spacer(Modifier.height(4.dp))
            Text(fxState.statusText, color = EdiColors.AccentCyan, fontSize = 11.sp)
        } else {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (activeEffectOnClip != VoiceEffectType.NONE) {
                    Button(
                        onClick = { onSelectAndApplyEffect(activeEffectOnClip) },
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                        shape = RoundedCornerShape(9.dp),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Text(
                            text = "Reaplicar ${activeEffectOnClip.label}",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                OutlinedButton(
                    onClick = onPreviewEffect,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Ouvir Prévia", fontSize = 11.sp)
                }
                IconButton(onClick = onStopPreview, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Stop, contentDescription = "Parar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }

        fxState.lastError?.let { err ->
            Spacer(Modifier.height(4.dp))
            Text(err, color = EdiColors.AccentRed, fontSize = 10.sp)
        }
    }
}

@Composable
private fun VoiceEffectCard(
    effect: VoiceEffectType,
    icon: ImageVector,
    accent: Color,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(86.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) accent.copy(alpha = 0.22f) else EdiColors.BgCard)
            .border(
                width = if (isSelected) 1.6.dp else 0.7.dp,
                color = if (isSelected) accent else EdiColors.BorderSubtle,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(imageVector = icon, contentDescription = effect.label, tint = accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(
            text = effect.label,
            color = if (isSelected) accent else EdiColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = effect.subtitle,
            color = EdiColors.TextSecondary,
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// -----------------------------------------------------------------------------
// 2. SCNET & SCNET-LARGE (starrytong) 4-STEM SEPARATOR + KEYFRAME VOLUME MIXER
// -----------------------------------------------------------------------------

@Composable
fun ScNetStemsToolPanel(
    stemsState: StemSeparationUiState,
    stemsContext: ActiveStemsContext,
    playheadProjectMs: Long,
    onSelectVariant: (ScNetModelVariant) -> Unit,
    onToggleKeepOriginal: (Boolean) -> Unit,
    onToggleGentleMobileMode: (Boolean) -> Unit,
    onDownloadModel: (ScNetModelVariant) -> Unit,
    onRunSeparation: () -> Unit,
    onCancelSeparation: () -> Unit,
    onRemoveSeparation: () -> Unit,
    onSelectStemForKeyframes: (StemKind) -> Unit,
    onStemVolumeChange: (StemKind, Float) -> Unit,
    onToggleStemMute: (StemKind) -> Unit,
    onToggleStemSolo: (StemKind) -> Unit,
    onAddStemKeyframe: (StemKind) -> Unit,
    onRemoveStemKeyframe: (StemKind) -> Unit,
    onClearStemKeyframes: (StemKind) -> Unit,
    onPrevStemKeyframe: (StemKind) -> Unit,
    onNextStemKeyframe: (StemKind) -> Unit,
    onSeekLocalTime: (Long) -> Unit,
    onClose: () -> Unit
) {
    val activeStems = stemsContext.stems
    val keepOriginalActive = activeStems?.keepOriginalAudio ?: stemsState.keepOriginalOption

    PanelContainer(
        title = "Separar em 4 Faixas — SCNet (starrytong)",
        subtitle = "Alvo: ${stemsContext.targetName} • Vocal, Bateria, Baixo e Outros",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (activeStems != null) 288.dp else 256.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Audio routing mode: Replace file audio with 4 stems VS Keep original + 4 stems
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ModeChoiceChip(
                    title = "4 Faixas no Arquivo",
                    subtitle = "Substitui o áudio original",
                    selected = !keepOriginalActive,
                    onClick = { onToggleKeepOriginal(false) },
                    modifier = Modifier.weight(1f)
                )
                ModeChoiceChip(
                    title = "Original + 4 Faixas",
                    subtitle = "Mantém áudio + 4 faixas",
                    selected = keepOriginalActive,
                    onClick = { onToggleKeepOriginal(true) },
                    modifier = Modifier.weight(1f)
                )
            }

            if (activeStems == null || stemsState.isSeparating) {
                // Model Picker: SCNet Celular 2.75s (~560 MB RAM), SCNet 11s (~1.2 GB), SCNet-Large (~3.3 GB)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    ScNetModelVariant.entries.forEach { variant ->
                        val selected = stemsState.selectedVariant == variant
                        val status = stemsState.statusFor(variant)
                        val readyBadge = if (status is AiModelStatus.Ready) " ✓" else ""
                        val cardTitle = when (variant) {
                            ScNetModelVariant.SCNET_MOBILE_2_75S -> "SCNet Celular"
                            ScNetModelVariant.SCNET -> "SCNet 11s"
                            ScNetModelVariant.SCNET_LARGE -> "SCNet-Large"
                        }
                        val ramTag = when (variant) {
                            ScNetModelVariant.SCNET_MOBILE_2_75S -> "~560 MB • Ideal"
                            ScNetModelVariant.SCNET -> "~1.2 GB RAM"
                            ScNetModelVariant.SCNET_LARGE -> "~3.3 GB • 12GB+"
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) EdiColors.AccentCyan.copy(alpha = 0.2f) else EdiColors.BgCard)
                                .border(
                                    width = if (selected) 1.5.dp else 0.7.dp,
                                    color = if (selected) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(enabled = !stemsState.isSeparating) { onSelectVariant(variant) }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "$cardTitle$readyBadge",
                                color = if (selected) EdiColors.AccentCyan else EdiColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = ramTag,
                                color = if (variant == ScNetModelVariant.SCNET_MOBILE_2_75S) EdiColors.AccentTeal else EdiColors.TextSecondary,
                                fontSize = 8.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Gentle mobile mode switch (slower, 1 thread + cool-down pauses so phone never freezes/crashes)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(EdiColors.BgCard)
                        .border(0.7.dp, EdiColors.BorderSubtle, RoundedCornerShape(9.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Modo Seguro Celular (mais devagar)",
                            color = EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Usa 1 núcleo + pausas curtas para não travar nem fechar o app",
                            color = EdiColors.TextSecondary,
                            fontSize = 9.sp
                        )
                    }
                    Switch(
                        checked = stemsState.gentleMobileMode,
                        onCheckedChange = onToggleGentleMobileMode,
                        enabled = !stemsState.isSeparating,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = EdiColors.AccentCyan,
                            uncheckedThumbColor = EdiColors.TextSecondary,
                            uncheckedTrackColor = EdiColors.BgPanel
                        )
                    )
                }

                // Model download or Run separation
                when (val modelStatus = stemsState.currentModelStatus()) {
                    is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                        val variant = stemsState.selectedVariant
                        val variantHint = when (variant) {
                            ScNetModelVariant.SCNET_MOBILE_2_75S ->
                                "Versão otimizada para celular (blocos de 2.75s, ~560 MB de RAM). Roda estável no Galaxy S23 sem fechar o app. Baixa uma única vez do Hugging Face."
                            ScNetModelVariant.SCNET ->
                                "Versão de blocos longos de 11s (~1.2 GB de RAM). Recomendada com o Modo Seguro ativado."
                            ScNetModelVariant.SCNET_LARGE ->
                                "Versão pesada de 11s (~3.3 GB de RAM livres exigidos). Indicada apenas para aparelhos com 12 GB+ de RAM; em 8 GB prefira SCNet Celular."
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(EdiColors.BgCard)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${variant.label} (${variant.repo})",
                                color = EdiColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = variantHint,
                                color = EdiColors.TextSecondary,
                                fontSize = 10.sp
                            )
                            if (modelStatus is AiModelStatus.Error) {
                                Text(modelStatus.message, color = EdiColors.AccentRed, fontSize = 10.sp)
                            }
                            Button(
                                onClick = { onDownloadModel(variant) },
                                colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                                shape = RoundedCornerShape(9.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Baixar ${variant.shortLabel}", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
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
                                text = "Baixando ${stemsState.selectedVariant.shortLabel} do Hugging Face...",
                                color = EdiColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            LinearProgressIndicator(
                                progress = { modelStatus.progress },
                                color = EdiColors.AccentCyan,
                                trackColor = EdiColors.BorderSubtle,
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                            )
                            Text(
                                text = String.format("%.1f MB / %.1f MB (%d%%)", modelStatus.downloadedMb, modelStatus.totalMb, (modelStatus.progress * 100).roundToInt()),
                                color = EdiColors.AccentCyan,
                                fontSize = 10.sp
                            )
                        }
                    }

                    AiModelStatus.Ready -> {
                        if (stemsState.isSeparating) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(EdiColors.BgCard)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                LinearProgressIndicator(
                                    progress = { stemsState.separationProgress },
                                    color = EdiColors.AccentCyan,
                                    trackColor = EdiColors.BorderSubtle,
                                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                                )
                                Text(
                                    text = "${(stemsState.separationProgress * 100).roundToInt()}% • ${stemsState.separationStage}",
                                    color = EdiColors.AccentCyan,
                                    fontSize = 11.sp
                                )
                                OutlinedButton(
                                    onClick = onCancelSeparation,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth().height(34.dp)
                                ) {
                                    Text("Cancelar Separação", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else {
                            Button(
                                onClick = onRunSeparation,
                                colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Separar em 4 Faixas (${stemsState.selectedVariant.shortLabel})",
                                    color = Color.Black,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            } else {
                // 4-STEM MIXER + PER-STEM KEYFRAME VOLUME EDITOR!
                val selectedKind = stemsState.selectedStemForKeyframes
                val selectedStem = activeStems.stem(selectedKind)
                val selectedEnv = selectedStem.volumeAutomation
                val hasKeyHere = selectedEnv.hasKeyframeAt(stemsContext.localTimeMs)
                val hasPrev = selectedEnv.previousKeyframe(stemsContext.localTimeMs) != null
                val hasNext = selectedEnv.nextKeyframe(stemsContext.localTimeMs) != null

                // 4 Stem Volume Strips (Vocal, Bateria, Baixo, Outros)
                StemKind.entries.forEach { kind ->
                    val stem = activeStems.stem(kind)
                    val isFocused = selectedKind == kind
                    val accent = stemAccentColor(kind)
                    val gain = stem.volumeAutomation.evaluateGain(stemsContext.localTimeMs)
                    val pct = (gain * 100f).roundToInt()
                    val kfCount = stem.volumeAutomation.keyframes.size

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isFocused) accent.copy(alpha = 0.14f) else EdiColors.BgCard)
                            .border(
                                width = if (isFocused) 1.3.dp else 0.5.dp,
                                color = if (isFocused) accent else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectStemForKeyframes(kind) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.width(60.dp)) {
                            Text(
                                text = kind.label,
                                color = if (isFocused) accent else EdiColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (kfCount > 0) {
                                Text("◆ $kfCount", color = EdiColors.AccentAmber, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        Slider(
                            value = gain.coerceIn(0f, VolumeAutomation.MAX_GAIN),
                            onValueChange = { v ->
                                onSelectStemForKeyframes(kind)
                                onStemVolumeChange(kind, v)
                            },
                            valueRange = VolumeAutomation.MIN_GAIN..VolumeAutomation.MAX_GAIN,
                            colors = SliderDefaults.colors(
                                thumbColor = accent,
                                activeTrackColor = accent,
                                inactiveTrackColor = EdiColors.BorderSubtle
                            ),
                            modifier = Modifier.weight(1f).height(26.dp)
                        )

                        Text(
                            text = "$pct%",
                            color = EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(36.dp)
                        )

                        // Mute (M) & Solo (S) buttons
                        SmallLetterToggle(
                            letter = "M",
                            active = stem.volumeAutomation.isMuted,
                            activeColor = EdiColors.AccentRed,
                            onClick = { onToggleStemMute(kind) }
                        )
                        Spacer(Modifier.width(4.dp))
                        SmallLetterToggle(
                            letter = "S",
                            active = stem.isSolo,
                            activeColor = EdiColors.AccentAmber,
                            onClick = { onToggleStemSolo(kind) }
                        )
                    }
                }

                // Keyframe Envelope Editor for the selected stem (same keyframe system!)
                val focusedColor = stemAccentColor(selectedKind)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(EdiColors.BgCanvas)
                        .border(0.8.dp, focusedColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Chaves de Volume: ${selectedKind.label}",
                            color = focusedColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${selectedEnv.keyframes.size} chave(s) • ${formatTimecode(playheadProjectMs)}",
                            color = EdiColors.AccentAmber,
                            fontSize = 10.sp
                        )
                    }

                    // Interactive Keyframe Curve Canvas
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xFF0E0E13))
                            .pointerInput(stemsContext.durationMs, selectedKind) {
                                detectTapGestures { offset ->
                                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    onSeekLocalTime((frac * stemsContext.durationMs).toLong())
                                }
                            }
                    ) {
                        Canvas(modifier = Modifier.matchParentSize().padding(6.dp)) {
                            val dur = stemsContext.durationMs.coerceAtLeast(1L).toFloat()
                            val midY = size.height * 0.5f
                            drawLine(
                                color = EdiColors.BorderSubtle,
                                start = Offset(0f, midY),
                                end = Offset(size.width, midY),
                                strokeWidth = 1.2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                            )
                            val steps = 56
                            val path = Path()
                            for (i in 0..steps) {
                                val t = (dur * i / steps).toLong()
                                val g = selectedEnv.evaluateGain(t)
                                val x = size.width * (i.toFloat() / steps)
                                val y = size.height * (1f - (g / VolumeAutomation.MAX_GAIN).coerceIn(0f, 1f))
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(path = path, color = focusedColor, style = Stroke(width = 2.6f))

                            val playX = (size.width * (stemsContext.localTimeMs / dur)).coerceIn(0f, size.width)
                            drawLine(Color.White, Offset(playX, 0f), Offset(playX, size.height), strokeWidth = 1.8f)

                            selectedEnv.keyframes.forEach { kf ->
                                val kx = (size.width * (kf.timeMs / dur)).coerceIn(5f, size.width - 5f)
                                val ky = (size.height * (1f - (kf.gain / VolumeAutomation.MAX_GAIN).coerceIn(0f, 1f)))
                                    .coerceIn(5f, size.height - 5f)
                                val r = 6.5f
                                val diamond = Path().apply {
                                    moveTo(kx, ky - r)
                                    lineTo(kx + r, ky)
                                    lineTo(kx, ky + r)
                                    lineTo(kx - r, ky)
                                    close()
                                }
                                drawPath(diamond, color = EdiColors.AccentAmber)
                            }
                        }
                    }

                    // Keyframe action row for selected stem
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { onPrevStemKeyframe(selectedKind) },
                            enabled = hasPrev,
                            modifier = Modifier.size(32.dp).clip(RoundedCornerShape(7.dp)).background(EdiColors.BgCard)
                        ) {
                            Icon(Icons.Default.ChevronLeft, contentDescription = "Anterior", tint = if (hasPrev) EdiColors.AccentAmber else EdiColors.TextMuted)
                        }
                        Button(
                            onClick = {
                                if (hasKeyHere) onRemoveStemKeyframe(selectedKind) else onAddStemKeyframe(selectedKind)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (hasKeyHere) EdiColors.AccentRed.copy(alpha = 0.22f) else EdiColors.AccentAmber
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f).height(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Diamond,
                                contentDescription = null,
                                tint = if (hasKeyHere) EdiColors.AccentRed else Color.Black,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (hasKeyHere) "Remover Chave (${selectedKind.label})" else "+ Chave em ${selectedKind.label}",
                                color = if (hasKeyHere) EdiColors.AccentRed else Color.Black,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        IconButton(
                            onClick = { onNextStemKeyframe(selectedKind) },
                            enabled = hasNext,
                            modifier = Modifier.size(32.dp).clip(RoundedCornerShape(7.dp)).background(EdiColors.BgCard)
                        ) {
                            Icon(Icons.Default.ChevronRight, contentDescription = "Próxima", tint = if (hasNext) EdiColors.AccentAmber else EdiColors.TextMuted)
                        }
                        if (selectedEnv.keyframes.isNotEmpty()) {
                            IconButton(
                                onClick = { onClearStemKeyframes(selectedKind) },
                                modifier = Modifier.size(32.dp).clip(RoundedCornerShape(7.dp)).background(EdiColors.BgCard)
                            ) {
                                Icon(Icons.Default.DeleteSweep, contentDescription = "Limpar", tint = EdiColors.TextSecondary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // Footer actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRemoveSeparation,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f).height(34.dp)
                    ) {
                        Text("Remover 4 Faixas", fontSize = 10.sp, color = EdiColors.AccentRed)
                    }
                    OutlinedButton(
                        onClick = onRunSeparation,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f).height(34.dp)
                    ) {
                        Text("Re-separar (${activeStems.modelVariant.shortLabel})", fontSize = 10.sp, maxLines = 1)
                    }
                }
            }

            stemsState.lastError?.let { err ->
                Text(err, color = EdiColors.AccentRed, fontSize = 10.sp)
            }
        }
    }
}

private fun stemAccentColor(kind: StemKind): Color = when (kind) {
    StemKind.VOCALS -> EdiColors.AccentCyan
    StemKind.DRUMS -> EdiColors.AccentAmber
    StemKind.BASS -> EdiColors.AccentPurple
    StemKind.OTHER -> EdiColors.AccentTeal
}

@Composable
private fun ModeChoiceChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) EdiColors.AccentPurple.copy(alpha = 0.22f) else EdiColors.BgCard)
            .border(
                width = if (selected) 1.4.dp else 0.6.dp,
                color = if (selected) EdiColors.AccentPurple else EdiColors.BorderSubtle,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(
            text = title,
            color = if (selected) EdiColors.AccentPurple else EdiColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = subtitle,
            color = EdiColors.TextSecondary,
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmallLetterToggle(
    letter: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (active) activeColor else EdiColors.BgPanel)
            .border(0.6.dp, if (active) activeColor else EdiColors.BorderSubtle, RoundedCornerShape(5.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letter,
            color = if (active) Color.Black else EdiColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
