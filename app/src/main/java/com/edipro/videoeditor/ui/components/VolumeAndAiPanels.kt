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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.Tonality
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vignette
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wallpaper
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.edipro.videoeditor.ai.HuggingFaceModelManager
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.AiVoiceUiState
import com.edipro.videoeditor.model.ExportUiState
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.model.VolumeScope
import com.edipro.videoeditor.ui.theme.EdiColors
import kotlinx.coroutines.launch
import com.edipro.videoeditor.viewmodel.ActiveVolumeContext
import kotlin.math.roundToInt

// -----------------------------------------------------------------------------
// 1. 3-LEVEL KEYFRAME VOLUME PANEL ("Volume": Geral / Faixa / Objeto + Chaves)
// -----------------------------------------------------------------------------

@Composable
fun VolumeKeyframePanel(
    volumeContext: ActiveVolumeContext,
    playheadProjectMs: Long,
    onSelectScope: (VolumeScope) -> Unit,
    onVolumeGainChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onSeekLocalTime: (Long) -> Unit,
    onClose: () -> Unit
) {
    val env = volumeContext.automation
    val currentGain = env.evaluateGain(volumeContext.localTimeMs)
    val currentPct = (currentGain * 100f).roundToInt()
    val hasKeyHere = env.hasKeyframeAt(volumeContext.localTimeMs)

    PanelContainer(
        title = "Volume",
        subtitle = "${volumeContext.title} — ${volumeContext.subtitle}",
        onClose = onClose
    ) {
        // 3-Level Scope Switcher: Geral (Projeto) | Faixa | Objeto
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VolumeScope.entries.forEach { scope ->
                val active = volumeContext.scope == scope
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) EdiColors.AccentCyan else EdiColors.BgCard)
                        .clickable { onSelectScope(scope) }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (scope) {
                            VolumeScope.PROJECT -> "Geral (Projeto)"
                            VolumeScope.TRACK -> "Faixa"
                            VolumeScope.OBJECT -> "Objeto"
                        },
                        color = if (active) Color.Black else EdiColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (!volumeContext.available) {
            Text(
                text = "Selecione um vídeo ou áudio na timeline para editar o volume deste objeto, ou troque para 'Geral' ou 'Faixa'.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return@PanelContainer
        }

        // Interactive Volume Curve & Keyframe Diamonds Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(EdiColors.BgCanvas)
                .border(0.8.dp, EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                .pointerInput(volumeContext.durationMs) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onSeekLocalTime((frac * volumeContext.durationMs).toLong())
                    }
                }
        ) {
            Canvas(modifier = Modifier.matchParentSize().padding(horizontal = 8.dp, vertical = 8.dp)) {
                val dur = volumeContext.durationMs.coerceAtLeast(1L).toFloat()

                // 100% nominal reference dashed line (middle of 0..200%)
                val midY = size.height * 0.5f
                drawLine(
                    color = EdiColors.BorderSubtle,
                    start = Offset(0f, midY),
                    end = Offset(size.width, midY),
                    strokeWidth = 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                )

                // Interpolated volume curve
                val steps = 64
                val curvePath = Path()
                for (i in 0..steps) {
                    val t = (dur * i / steps).toLong()
                    val g = env.evaluateGain(t)
                    val x = size.width * (i.toFloat() / steps)
                    val y = size.height * (1f - (g / VolumeAutomation.MAX_GAIN).coerceIn(0f, 1f))
                    if (i == 0) curvePath.moveTo(x, y) else curvePath.lineTo(x, y)
                }
                drawPath(
                    path = curvePath,
                    color = if (env.isMuted) EdiColors.AccentRed else EdiColors.AccentCyan,
                    style = Stroke(width = 3f)
                )

                // Playhead vertical line
                val playX = (size.width * (volumeContext.localTimeMs / dur)).coerceIn(0f, size.width)
                drawLine(
                    color = Color.White,
                    start = Offset(playX, 0f),
                    end = Offset(playX, size.height),
                    strokeWidth = 2f
                )

                // Golden Keyframe Diamonds (◆)
                val maxX = (size.width - 6f).coerceAtLeast(6f)
                val maxY = (size.height - 6f).coerceAtLeast(6f)
                env.keyframes.forEach { kf ->
                    val kx = (size.width * (kf.timeMs / dur)).coerceIn(6f, maxX)
                    val ky = (size.height * (1f - (kf.gain / VolumeAutomation.MAX_GAIN).coerceIn(0f, 1f)))
                        .coerceIn(6f, maxY)
                    val r = 7.5f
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

            Text(
                text = "200%",
                color = EdiColors.TextMuted,
                fontSize = 8.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
            )
            Text(
                text = "100%",
                color = EdiColors.TextMuted,
                fontSize = 8.sp,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp)
            )
            Text(
                text = "${env.keyframes.size} chave(s) • ${formatTimecode(playheadProjectMs)}",
                color = EdiColors.AccentAmber,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
            )
        }

        Spacer(Modifier.height(6.dp))

        // Live Volume Slider (0% - 200%)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onToggleMute, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = if (env.isMuted || currentPct == 0) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                    contentDescription = "Mudo",
                    tint = if (env.isMuted) EdiColors.AccentRed else EdiColors.AccentCyan
                )
            }
            Slider(
                value = currentGain.coerceIn(0f, VolumeAutomation.MAX_GAIN),
                onValueChange = onVolumeGainChange,
                valueRange = VolumeAutomation.MIN_GAIN..VolumeAutomation.MAX_GAIN,
                colors = SliderDefaults.colors(
                    thumbColor = if (hasKeyHere) EdiColors.AccentAmber else EdiColors.AccentCyan,
                    activeTrackColor = EdiColors.AccentCyan,
                    inactiveTrackColor = EdiColors.BorderSubtle
                ),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$currentPct%",
                color = if (hasKeyHere) EdiColors.AccentAmber else EdiColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(46.dp)
            )
        }
    }
}

// -----------------------------------------------------------------------------
// 2. HUGGING FACE AI VOICE ENHANCER PANEL ("IA Voz" — MossFormer2-SE-48K ONNX)
// -----------------------------------------------------------------------------

@Composable
fun AiVoiceToolPanel(
    aiState: AiVoiceUiState,
    targetClipName: String,
    targetAlreadyEnhanced: Boolean,
    onDownloadModel: () -> Unit,
    onRunEnhancement: () -> Unit,
    onMixAmountChange: (Float) -> Unit,
    onSpeechBoostChange: (Boolean) -> Unit,
    onPreviewOriginal: () -> Unit,
    onPreviewEnhanced: () -> Unit,
    onStopPreview: () -> Unit,
    onRestoreOriginal: () -> Unit,
    onClose: () -> Unit
) {
    PanelContainer(
        title = "IA de Voz — MossFormer2-SE-48K",
        subtitle = "Hugging Face • Remoção de ruído e melhoria de fala em 48 kHz no celular",
        onClose = onClose
    ) {
        when (val status = aiState.modelStatus) {
            is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(EdiColors.BgCard)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Modelo Profissional Offline (${HuggingFaceModelManager.MODEL_REPO})",
                        color = EdiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "IA neural de 48 kHz (INT8 ONNX, ~94 MB) otimizada para celulares potentes. Remove ruído pesado, vento e eco preservando a naturalidade da voz. Baixa uma única vez do Hugging Face e roda 100% offline.",
                        color = EdiColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    if (status is AiModelStatus.Error) {
                        Text(text = status.message, color = EdiColors.AccentRed, fontSize = 11.sp)
                    }
                    Button(
                        onClick = onDownloadModel,
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black)
                        Spacer(Modifier.width(6.dp))
                        Text("Baixar IA do Hugging Face (94 MB)", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }

            is AiModelStatus.Downloading -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(EdiColors.BgCard)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Baixando MossFormer2-SE-48K do Hugging Face...",
                        color = EdiColors.TextPrimary,
                        fontSize = 12.sp,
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
                        fontSize = 11.sp
                    )
                }
            }

            AiModelStatus.Ready -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(EdiColors.BgCard)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = EdiColors.AccentTeal, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Alvo: $targetClipName", color = EdiColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                    if (targetAlreadyEnhanced) {
                        Text("✨ IA Ativa", color = EdiColors.AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(6.dp))

                LabeledSliderRow(
                    label = "Intensidade da remoção de ruído (Dry/Wet): ${(aiState.mixAmount * 100).roundToInt()}%",
                    value = aiState.mixAmount,
                    range = 0.1f..1.0f,
                    onValueChange = onMixAmountChange
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Realce e normalização de fala", color = EdiColors.TextPrimary, fontSize = 11.sp)
                    Switch(
                        checked = aiState.speechBoost,
                        onCheckedChange = onSpeechBoostChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = EdiColors.AccentCyan)
                    )
                }

                if (aiState.isProcessing) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { aiState.processingProgress },
                        color = EdiColors.AccentCyan,
                        trackColor = EdiColors.BorderSubtle,
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(aiState.processingStage, color = EdiColors.AccentCyan, fontSize = 11.sp)
                } else {
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onRunEnhancement,
                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (targetAlreadyEnhanced) "Reprocessar Voz com IA" else "Tirar Ruído e Melhorar Fala",
                            color = Color.Black,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }

                    if (targetAlreadyEnhanced) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = onPreviewOriginal,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f).height(34.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Original", fontSize = 10.sp)
                            }
                            OutlinedButton(
                                onClick = onPreviewEnhanced,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f).height(34.dp)
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp), tint = EdiColors.AccentCyan)
                                Spacer(Modifier.width(3.dp))
                                Text("Com IA", fontSize = 10.sp, color = EdiColors.AccentCyan)
                            }
                            IconButton(onClick = onStopPreview, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Default.Stop, contentDescription = "Parar", tint = EdiColors.TextSecondary, modifier = Modifier.size(16.dp))
                            }
                            OutlinedButton(
                                onClick = onRestoreOriginal,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Desfazer", fontSize = 10.sp, color = EdiColors.AccentRed)
                            }
                        }
                    }
                }

                aiState.lastError?.let { err ->
                    Spacer(Modifier.height(4.dp))
                    Text(err, color = EdiColors.AccentRed, fontSize = 10.sp)
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 3. FIXED CAPCUT-STYLE BOTTOM TOOLBAR
// -----------------------------------------------------------------------------

@Composable
fun BottomEditorToolbar(
    activeTool: ActiveToolTab,
    onToolSelected: (ActiveToolTab) -> Unit,
    onAudioQuickAdd: () -> Unit,
    modifier: Modifier = Modifier,
    /** True while a particle layer is selected: its "Partículas" tool leads the bar. */
    showParticles: Boolean = false
) {
    val particleTool = if (showParticles) {
        listOf(Triple(ActiveToolTab.PARTICLES, "Partículas", Icons.Default.AutoAwesome))
    } else emptyList()
    val tools = particleTool + listOf(
        Triple(ActiveToolTab.TRIM, "Recortar", Icons.Default.ContentCut),
        Triple(ActiveToolTab.TRANSFORM, "Transformar", Icons.Default.OpenWith),
        Triple(ActiveToolTab.CANVAS_BG, "Fundo Tela", Icons.Default.Wallpaper),
        Triple(ActiveToolTab.TRANSITION, "Transição", Icons.Default.CompareArrows),
        Triple(ActiveToolTab.SMART_CUT, "Corte IA", Icons.Default.GraphicEq),
        Triple(ActiveToolTab.SPEED, "Velocidade", Icons.Default.Speed),
        Triple(ActiveToolTab.FPS_BOOST, "FPS IA", Icons.Default.SlowMotionVideo),
        Triple(ActiveToolTab.AUDIO, "Áudio", Icons.Default.MusicNote),
        Triple(ActiveToolTab.TEXT, "Texto", Icons.Default.Title),
        Triple(ActiveToolTab.ANIMATION, "Animação", Icons.Default.Animation),
        Triple(ActiveToolTab.CAPTIONS, "Legendas", Icons.Default.ClosedCaption),
        Triple(ActiveToolTab.LAYER, "Camada", Icons.Default.Layers),
        Triple(ActiveToolTab.EFFECTS, "Efeitos", Icons.Default.Flare),
        Triple(ActiveToolTab.MASK, "Máscara", Icons.Default.Vignette),
        Triple(ActiveToolTab.BLEND, "Mesclar", Icons.Default.Tonality),
        Triple(ActiveToolTab.CHROMA_KEY, "Chroma Key", Icons.Default.Colorize),
        Triple(ActiveToolTab.BG_REMOVE, "Fundo IA", Icons.Default.AutoFixHigh),
        Triple(ActiveToolTab.RELIGHT, "Luz 3D IA", Icons.Default.LightMode),
        Triple(ActiveToolTab.ENHANCE, "Qualidade", Icons.Default.HighQuality),
        Triple(ActiveToolTab.REFRAME, "Enquadrar", Icons.Default.CenterFocusStrong),
        Triple(ActiveToolTab.VOLUME, "Volume", Icons.Default.VolumeUp),
        Triple(ActiveToolTab.VOICE_FX, "Voz FX", Icons.Default.RecordVoiceOver),
        Triple(ActiveToolTab.STEMS, "4 Faixas", Icons.Default.Tune),
        Triple(ActiveToolTab.AI_VOICE, "IA Voz", Icons.Default.AutoAwesome)
    )

    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(EdiColors.BgCanvas)
            .border(0.5.dp, EdiColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(vertical = 8.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tools.forEach { (tab, label, icon) ->
                val isSelected = activeTool == tab
                val tint = when {
                    isSelected -> EdiColors.AccentCyan
                    tab == ActiveToolTab.TRANSFORM -> EdiColors.AccentAmber
                    tab == ActiveToolTab.CANVAS_BG -> EdiColors.AccentTeal
                    tab == ActiveToolTab.TRANSITION -> EdiColors.AccentCyan
                    tab == ActiveToolTab.ANIMATION -> EdiColors.AccentPurple
                    tab == ActiveToolTab.EFFECTS -> EdiColors.AccentCyan
                    tab == ActiveToolTab.MASK -> EdiColors.AccentPurple
                    tab == ActiveToolTab.BLEND -> EdiColors.AccentAmber
                    tab == ActiveToolTab.CHROMA_KEY -> EdiColors.AccentTeal
                    tab == ActiveToolTab.SMART_CUT -> EdiColors.AccentAmber
                    tab == ActiveToolTab.SPEED -> EdiColors.AccentTeal
                    tab == ActiveToolTab.FPS_BOOST -> EdiColors.AccentCyan
                    tab == ActiveToolTab.CAPTIONS -> EdiColors.AccentCyan
                    tab == ActiveToolTab.BG_REMOVE -> EdiColors.AccentBlue
                    tab == ActiveToolTab.RELIGHT -> EdiColors.AccentAmber
                    tab == ActiveToolTab.ENHANCE -> EdiColors.AccentTeal
                    tab == ActiveToolTab.REFRAME -> EdiColors.AccentPurple
                    tab == ActiveToolTab.AI_VOICE -> EdiColors.AccentTeal
                    tab == ActiveToolTab.STEMS -> EdiColors.AccentPurple
                    tab == ActiveToolTab.VOICE_FX -> EdiColors.AccentAmber
                    tab == ActiveToolTab.PARTICLES -> EdiColors.AccentAmber
                    else -> EdiColors.TextPrimary
                }

                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            if (tab == ActiveToolTab.AUDIO) {
                                onAudioQuickAdd()
                            } else {
                                onToolSelected(tab)
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = label,
                        color = if (isSelected) EdiColors.AccentCyan else EdiColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
            if (scrollState.canScrollForward) {
                Spacer(Modifier.width(46.dp))
            }
        }

        if (scrollState.canScrollBackward) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .background(
                        Brush.horizontalGradient(
                            listOf(EdiColors.BgCanvas, EdiColors.BgCanvas.copy(alpha = 0.85f), Color.Transparent)
                        )
                    )
                    .clickable {
                        coroutineScope.launch {
                            scrollState.animateScrollTo((scrollState.value - 260).coerceAtLeast(0))
                        }
                    }
                    .padding(start = 4.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.ChevronLeft,
                    contentDescription = "Rolar ferramentas para esquerda",
                    tint = EdiColors.AccentCyan,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (scrollState.canScrollForward) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, EdiColors.BgCanvas.copy(alpha = 0.92f), EdiColors.BgCanvas)
                        )
                    )
                    .padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(EdiColors.BgPanel)
                    .border(0.8.dp, EdiColors.AccentCyan.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .clickable {
                        coroutineScope.launch {
                            scrollState.animateScrollTo((scrollState.value + 320).coerceAtMost(scrollState.maxValue))
                        }
                    }
                    .padding(horizontal = 7.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "IA",
                    color = EdiColors.AccentCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = "Rolar ferramentas de IA",
                    tint = EdiColors.AccentCyan,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 4. EXPORT PROGRESS & RESULT DIALOG
// -----------------------------------------------------------------------------

@Composable
fun ExportProgressDialog(
    exportState: ExportUiState,
    onShareFile: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (!exportState.isExporting && exportState.exportedFilePath == null && exportState.errorMessage == null) return

    Dialog(onDismissRequest = { if (!exportState.isExporting) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(EdiColors.BgPanel)
                .border(1.dp, EdiColors.BorderSubtle, RoundedCornerShape(16.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when {
                exportState.isExporting -> {
                    Text("Exportando Vídeo MP4", color = EdiColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(
                        progress = { exportState.progress },
                        color = EdiColors.AccentCyan,
                        trackColor = EdiColors.BorderSubtle,
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                    )
                    Text(
                        text = "${exportState.statusText} (${(exportState.progress * 100).roundToInt()}%)",
                        color = EdiColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }

                exportState.exportedFilePath != null -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = EdiColors.AccentTeal,
                        modifier = Modifier.size(44.dp)
                    )
                    Text("Vídeo Exportado!", color = EdiColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = exportState.statusText,
                        color = EdiColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Fechar")
                        }
                        Button(
                            onClick = { exportState.exportedFilePath?.let(onShareFile) },
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Compartilhar", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                exportState.errorMessage != null -> {
                    Text("Erro na Exportação", color = EdiColors.AccentRed, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(exportState.errorMessage ?: "", color = EdiColors.TextSecondary, fontSize = 12.sp)
                    Button(onClick = onDismiss) { Text("OK") }
                }
            }
        }
    }
}
