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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SpeedScope
import com.edipro.videoeditor.model.SpeedUiState
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.ActiveSpeedContext
import kotlin.math.roundToInt

/**
 * Speed control panel supporting:
 *  - Constant speed & Keyframe Speed Ramps (Geral / Projeto OR Clipe Selecionado)
 *  - Automatic RIFE AI frame interpolation card (Hugging Face ONNX) when slowing down (< 1.0x)
 */
@Composable
fun SpeedToolPanel(
    speedState: SpeedUiState,
    speedContext: ActiveSpeedContext,
    playheadProjectMs: Long,
    onSelectScope: (SpeedScope) -> Unit,
    onSpeedValueChange: (Float) -> Unit,
    onResetSpeed: () -> Unit,
    onSeekLocalOutputTime: (Long) -> Unit,
    onSelectRifeVariant: (RifeModelVariant) -> Unit,
    onSelectTargetFps: (Int) -> Unit,
    onDownloadRifeModel: (RifeModelVariant) -> Unit,
    onRunRifeInterpolation: () -> Unit,
    onRemoveRife: () -> Unit,
    onClose: () -> Unit
) {
    val env = speedContext.automation
    val currentSpeed = env.evaluateSpeedAtSource(speedContext.localSourceTimeMs)
    val hasKeyHere = env.hasKeyframeAt(speedContext.localSourceTimeMs)
    val showAiSlowMoCard = speedContext.hasSlowMotion || speedContext.rifeFrames != null || speedState.isInterpolating

    PanelContainer(
        title = "Velocidade & Câmera Lenta IA",
        subtitle = "${speedContext.title} • ${String.format("%.2fx", currentSpeed)}",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (showAiSlowMoCard) 256.dp else 184.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Scope Switcher: Geral (Projeto) | Clipe Selecionado
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SpeedScope.entries.forEach { scope ->
                    val active = speedContext.scope == scope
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
                            text = if (scope == SpeedScope.PROJECT) "Geral (Projeto)" else "Clipe Selecionado",
                            color = if (active) Color.Black else EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }

            if (!speedContext.available) {
                Text(
                    text = "Adicione ou selecione um vídeo na timeline para ajustar a velocidade ou mude para 'Geral (Projeto)'.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            // 2. Quick Speed Presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 3.0f, 4.0f).forEach { preset ->
                    val isNear = kotlin.math.abs(currentSpeed - preset) < 0.04f
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (isNear) EdiColors.AccentCyan.copy(alpha = 0.25f) else EdiColors.BgCard)
                            .border(
                                width = if (isNear) 1.3.dp else 0.5.dp,
                                color = if (isNear) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(7.dp)
                            )
                            .clickable { onSpeedValueChange(preset) }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (preset == 1.0f) "1x" else "${preset}x",
                            color = if (isNear) EdiColors.AccentCyan else EdiColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 3. Interactive Speed Ramp Curve & Keyframe Diamonds Canvas (0.1x .. 4.0x)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(EdiColors.BgCanvas)
                    .border(0.8.dp, EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .pointerInput(speedContext.outputDurationMs) {
                        detectTapGestures { offset ->
                            val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            onSeekLocalOutputTime((frac * speedContext.outputDurationMs).toLong())
                        }
                    }
            ) {
                Canvas(modifier = Modifier.matchParentSize().padding(horizontal = 8.dp, vertical = 8.dp)) {
                    val rawDur = speedContext.rawSourceDurationMs.coerceAtLeast(1L).toFloat()
                    val outDur = speedContext.outputDurationMs.coerceAtLeast(1L).toFloat()

                    fun speedToY(s: Float): Float {
                        val norm = ((s - SpeedAutomation.MIN_SPEED) / (SpeedAutomation.MAX_SPEED - SpeedAutomation.MIN_SPEED))
                            .coerceIn(0f, 1f)
                        return size.height * (1f - norm)
                    }

                    // 1.0x reference dashed line
                    val oneY = speedToY(1.0f)
                    drawLine(
                        color = EdiColors.BorderSubtle,
                        start = Offset(0f, oneY),
                        end = Offset(size.width, oneY),
                        strokeWidth = 1.4f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                    )

                    // Smooth speed curve
                    val steps = 64
                    val path = Path()
                    for (i in 0..steps) {
                        val srcT = (rawDur * i / steps).toLong()
                        val spd = env.evaluateSpeedAtSource(srcT)
                        val x = size.width * (i.toFloat() / steps)
                        val y = speedToY(spd)
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = if (currentSpeed < 1.0f) EdiColors.AccentTeal else EdiColors.AccentCyan,
                        style = Stroke(width = 2.8f)
                    )

                    // White playhead needle
                    val playX = (size.width * (speedContext.localOutputTimeMs / outDur)).coerceIn(0f, size.width)
                    drawLine(Color.White, Offset(playX, 0f), Offset(playX, size.height), strokeWidth = 2f)

                    // Golden keyframe diamonds (◆)
                    val maxX = (size.width - 6f).coerceAtLeast(6f)
                    val maxY = (size.height - 6f).coerceAtLeast(6f)
                    env.keyframes.forEach { kf ->
                        val outT = env.mapSourceToOutputMs(kf.sourceTimeMs, speedContext.rawSourceDurationMs)
                        val kx = (size.width * (outT / outDur)).coerceIn(6f, maxX)
                        val ky = speedToY(kf.speed).coerceIn(6f, maxY)
                        val r = 7f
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

                Text("4x", color = EdiColors.TextMuted, fontSize = 8.sp, modifier = Modifier.align(Alignment.TopStart).padding(4.dp))
                Text("0.1x", color = EdiColors.TextMuted, fontSize = 8.sp, modifier = Modifier.align(Alignment.BottomStart).padding(4.dp))
                Text(
                    text = "${env.keyframes.size} chave(s) • ${formatTimecode(playheadProjectMs)}",
                    color = EdiColors.AccentAmber,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
                )
            }

            // 4. Live Speed Slider (0.1x .. 4.0x)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onResetSpeed, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.RestartAlt, contentDescription = "Resetar 1x", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
                Slider(
                    value = currentSpeed.coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED),
                    onValueChange = onSpeedValueChange,
                    valueRange = SpeedAutomation.MIN_SPEED..SpeedAutomation.MAX_SPEED,
                    colors = SliderDefaults.colors(
                        thumbColor = if (hasKeyHere) EdiColors.AccentAmber else EdiColors.AccentCyan,
                        activeTrackColor = if (currentSpeed < 1.0f) EdiColors.AccentTeal else EdiColors.AccentCyan,
                        inactiveTrackColor = EdiColors.BorderSubtle
                    ),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = String.format("%.2fx", currentSpeed),
                    color = if (currentSpeed < 1.0f) EdiColors.AccentTeal else EdiColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(46.dp)
                )
            }

            // 5. RIFE AI Frame Interpolation Card (automatically highlighted when speed < 1.0x!)
            if (showAiSlowMoCard) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(EdiColors.BgCard)
                        .border(1.dp, EdiColors.AccentTeal.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.SlowMotionVideo, contentDescription = null, tint = EdiColors.AccentTeal, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "IA Geradora de Quadros (RIFE)",
                                color = EdiColors.AccentTeal,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (speedContext.rifeFrames != null) {
                            Text("✓ ${speedContext.rifeFrames.outputFps} fps", color = EdiColors.AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Text(
                        text = "Cria quadros intermediários por fluxo óptico (Hugging Face ONNX) para deixar a câmera lenta fluida sem travamentos.",
                        color = EdiColors.TextSecondary,
                        fontSize = 10.sp
                    )

                    // Model picker: RIFE 4.17 Lite (11 MB, arbitrary timestep) vs RIFE 4.26 Full (23 MB)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RifeModelVariant.entries.forEach { variant ->
                            val selected = speedState.selectedRifeVariant == variant
                            val st = if (variant == RifeModelVariant.RIFE_V417_LITE) speedState.rifeLiteStatus else speedState.rifeFullStatus
                            val check = if (st is AiModelStatus.Ready) " ✓" else ""
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (selected) EdiColors.AccentTeal.copy(alpha = 0.22f) else EdiColors.BgPanel)
                                    .border(
                                        width = if (selected) 1.3.dp else 0.6.dp,
                                        color = if (selected) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                                        shape = RoundedCornerShape(7.dp)
                                    )
                                    .clickable { onSelectRifeVariant(variant) }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${variant.shortLabel}$check",
                                    color = if (selected) EdiColors.AccentTeal else EdiColors.TextPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // Smoothness Target FPS
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Fluidez:", color = EdiColors.TextSecondary, fontSize = 10.sp)
                        listOf(24, 30, 60).forEach { fps ->
                            val active = speedState.targetFps == fps
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) EdiColors.AccentCyan else EdiColors.BgPanel)
                                    .clickable { onSelectTargetFps(fps) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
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

                    // Download or Run RIFE
                    when (val mStatus = speedState.currentModelStatus()) {
                        is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                            val v = speedState.selectedRifeVariant
                            if (mStatus is AiModelStatus.Error) {
                                Text(mStatus.message, color = EdiColors.AccentRed, fontSize = 10.sp)
                            }
                            Button(
                                onClick = { onDownloadRifeModel(v) },
                                colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentTeal),
                                shape = RoundedCornerShape(9.dp),
                                modifier = Modifier.fillMaxWidth().height(36.dp)
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Baixar ${v.shortLabel}", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                        }

                        is AiModelStatus.Downloading -> {
                            LinearProgressIndicator(
                                progress = { mStatus.progress },
                                color = EdiColors.AccentTeal,
                                trackColor = EdiColors.BorderSubtle,
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                            )
                            Text(
                                text = String.format("Baixando RIFE: %.1f / %.1f MB (%d%%)", mStatus.downloadedMb, mStatus.totalMb, (mStatus.progress * 100).roundToInt()),
                                color = EdiColors.AccentTeal,
                                fontSize = 10.sp
                            )
                        }

                        AiModelStatus.Ready -> {
                            if (speedState.isInterpolating) {
                                LinearProgressIndicator(
                                    progress = { speedState.progress },
                                    color = EdiColors.AccentTeal,
                                    trackColor = EdiColors.BorderSubtle,
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                                )
                                Text(speedState.stageText, color = EdiColors.AccentTeal, fontSize = 10.sp)
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(
                                        onClick = onRunRifeInterpolation,
                                        colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentTeal),
                                        shape = RoundedCornerShape(9.dp),
                                        modifier = Modifier.weight(1f).height(36.dp)
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = if (speedContext.rifeFrames != null) "Regerar Quadros IA" else "Gerar Quadros Suaves (IA)",
                                            color = Color.Black,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        )
                                    }
                                    if (speedContext.rifeFrames != null) {
                                        OutlinedButton(
                                            onClick = onRemoveRife,
                                            shape = RoundedCornerShape(9.dp),
                                            modifier = Modifier.height(36.dp)
                                        ) {
                                            Text("Remover", color = EdiColors.AccentRed, fontSize = 10.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    speedState.lastError?.let { err ->
                        Text(err, color = EdiColors.AccentRed, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

/**
 * Independent AI FPS Boost panel (30, 60, or 120 fps) powered by Practical-RIFE ONNX.
 * Works on any video clip WITHOUT needing slow motion — raises frame rate smoothly on-device.
 */
@Composable
fun FpsBoostToolPanel(
    speedState: SpeedUiState,
    speedContext: ActiveSpeedContext,
    onSelectRifeVariant: (RifeModelVariant) -> Unit,
    onSelectFpsBoostTarget: (Int) -> Unit,
    onDownloadRifeModel: (RifeModelVariant) -> Unit,
    onRunFpsBoost: () -> Unit,
    onCancelFpsBoost: () -> Unit,
    onRemoveFpsBoost: () -> Unit,
    onClose: () -> Unit
) {
    PanelContainer(
        title = "Aumentar FPS com IA (30 / 60 / 120)",
        subtitle = "Alvo: ${speedContext.title} • Gera quadros sem precisar de câmera lenta",
        onClose = onClose
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(225.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!speedContext.available || speedContext.targetId == null) {
                Text(
                    text = "Adicione ou selecione um vídeo na timeline (faixa principal ou camada) para subir o FPS com IA.",
                    color = EdiColors.TextSecondary,
                    fontSize = 12.sp
                )
                return@Column
            }

            // 1. Target FPS Selector: 30, 60, 120 fps
            Text("FPS desejado:", color = EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    30 to "Padrão",
                    60 to "Fluido",
                    120 to "Ultra Suave"
                ).forEach { (fps, tag) ->
                    val active = speedState.fpsBoostTargetFps == fps
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(
                                width = if (active) 1.5.dp else 0.7.dp,
                                color = if (active) EdiColors.AccentCyan else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(9.dp)
                            )
                            .clickable(enabled = !speedState.isInterpolating) { onSelectFpsBoostTarget(fps) }
                            .padding(vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "$fps fps",
                            color = if (active) EdiColors.AccentCyan else EdiColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = tag,
                            color = EdiColors.TextSecondary,
                            fontSize = 9.sp
                        )
                    }
                }
            }

            // 2. RIFE AI Model Selector (shared with Slow-Mo — download once, use in both!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RifeModelVariant.entries.forEach { variant ->
                    val selected = speedState.selectedRifeVariant == variant
                    val st = if (variant == RifeModelVariant.RIFE_V417_LITE) speedState.rifeLiteStatus else speedState.rifeFullStatus
                    val check = if (st is AiModelStatus.Ready) " ✓" else ""
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (selected) EdiColors.AccentTeal.copy(alpha = 0.22f) else EdiColors.BgCard)
                            .border(
                                width = if (selected) 1.3.dp else 0.6.dp,
                                color = if (selected) EdiColors.AccentTeal else EdiColors.BorderSubtle,
                                shape = RoundedCornerShape(7.dp)
                            )
                            .clickable(enabled = !speedState.isInterpolating) { onSelectRifeVariant(variant) }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${variant.shortLabel}$check",
                            color = if (selected) EdiColors.AccentTeal else EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            // 3. Download / Run / Progress + Cancel
            when (val mStatus = speedState.currentModelStatus()) {
                is AiModelStatus.NotDownloaded, is AiModelStatus.Error -> {
                    val v = speedState.selectedRifeVariant
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EdiColors.BgCard)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "IA RIFE (fluxo óptico offline): cria quadros novos entre os quadros do vídeo para elevar a taxa para 30, 60 ou 120 fps em velocidade normal.",
                            color = EdiColors.TextSecondary,
                            fontSize = 10.sp
                        )
                        if (mStatus is AiModelStatus.Error) {
                            Text(mStatus.message, color = EdiColors.AccentRed, fontSize = 10.sp)
                        }
                        Button(
                            onClick = { onDownloadRifeModel(v) },
                            colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.fillMaxWidth().height(38.dp)
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Baixar ${v.shortLabel}", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                is AiModelStatus.Downloading -> {
                    LinearProgressIndicator(
                        progress = { mStatus.progress },
                        color = EdiColors.AccentCyan,
                        trackColor = EdiColors.BorderSubtle,
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = String.format("Baixando RIFE: %.1f / %.1f MB (%d%%)", mStatus.downloadedMb, mStatus.totalMb, (mStatus.progress * 100).roundToInt()),
                        color = EdiColors.AccentCyan,
                        fontSize = 10.sp
                    )
                }

                AiModelStatus.Ready -> {
                    if (speedState.isInterpolating) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(EdiColors.BgCard)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { speedState.progress },
                                color = EdiColors.AccentCyan,
                                trackColor = EdiColors.BorderSubtle,
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                text = "${(speedState.progress * 100).roundToInt()}% • ${speedState.stageText}",
                                color = EdiColors.AccentCyan,
                                fontSize = 11.sp
                            )
                            OutlinedButton(
                                onClick = onCancelFpsBoost,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().height(34.dp)
                            ) {
                                Text("Cancelar", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        if (speedContext.rifeFrames != null) {
                            Text(
                                text = "✓ Ativo neste vídeo: ${speedContext.rifeFrames.outputFps} fps (${speedContext.rifeFrames.frameCount} quadros gerados)",
                                color = EdiColors.AccentTeal,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = onRunFpsBoost,
                                colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                                shape = RoundedCornerShape(9.dp),
                                modifier = Modifier.weight(1f).height(38.dp)
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "Subir para ${speedState.fpsBoostTargetFps} fps",
                                    color = Color.Black,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }
                            if (speedContext.rifeFrames != null) {
                                OutlinedButton(
                                    onClick = onRemoveFpsBoost,
                                    shape = RoundedCornerShape(9.dp),
                                    modifier = Modifier.height(38.dp)
                                ) {
                                    Text("Remover", color = EdiColors.AccentRed, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }

            speedState.lastError?.let { err ->
                Text(err, color = EdiColors.AccentRed, fontSize = 10.sp)
            }
        }
    }
}
