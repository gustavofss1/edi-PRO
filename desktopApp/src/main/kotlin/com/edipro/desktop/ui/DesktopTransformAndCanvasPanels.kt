package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.model.*
import kotlin.math.roundToInt

@Composable
fun TransformInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val target = controller.resolveTransformTarget(state)

    if (target == null) {
        StudioSectionCard("Transformar (Movimento & Recorte)") {
            Text(
                "Adicione ou selecione um clipe da faixa principal ou uma camada (vídeo, foto, texto ou partícula) na timeline para animar com chaves (◆), espelhar, girar 90° ou recortar.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        return
    }

    val t = target.transform
    val pose = target.evaluated
    val nearKf = t.nearestKeyframeAt(target.localTimeMs)
    val hasPrev = t.previousKeyframe(target.localTimeMs) != null
    val hasNext = t.nextKeyframe(target.localTimeMs) != null
    val activeEasing = nearKf?.easing ?: t.keyframes.lastOrNull { it.timeMs <= target.localTimeMs }?.easing ?: TransformEasing.EASE_IN_OUT

    StudioSectionCard("Alvo Selecionado") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                target.label,
                color = ZorinColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                "${target.localTimeMs}ms / ${target.clipDurationMs}ms",
                color = ZorinColors.AccentCyan,
                fontSize = 10.sp
            )
        }
        if (target.isParticles && controller.selectedParticleEmitter(state)?.second?.particles?.isTracked() == true) {
            Text(
                "Esta partícula segue uma mão ou objeto. Aqui, a posição afasta a partícula do ponto seguido, e as chaves (◆) animam esse afastamento.",
                color = ZorinColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
    }

    StudioSectionCard("Chaves de Movimento (◆)") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { controller.jumpToPreviousTransformKeyframe() },
                enabled = hasPrev,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.ChevronLeft, "Anterior", tint = if (hasPrev) ZorinColors.AccentAmber else ZorinColors.TextMuted, modifier = Modifier.size(16.dp))
            }

            Button(
                onClick = { controller.toggleTransformKeyframeAtPlayhead() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (nearKf != null) ZorinColors.AccentAmber else ZorinColors.AccentCyan
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(32.dp)
            ) {
                Text(
                    text = if (nearKf != null) "◆ Remover Chave" else "◆ +Chave (${t.keyframes.size})",
                    color = ZorinColors.OnSignal,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedButton(
                onClick = { controller.jumpToNextTransformKeyframe() },
                enabled = hasNext,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.ChevronRight, "Próxima", tint = if (hasNext) ZorinColors.AccentAmber else ZorinColors.TextMuted, modifier = Modifier.size(16.dp))
            }
        }

        if (t.hasKeyframes()) {
            Text("Curva de Velocidade (Easing)", color = ZorinColors.TextSecondary, fontSize = 11.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                TransformEasing.entries.forEach { e ->
                    StudioChip(
                        label = e.label,
                        selected = activeEasing == e,
                        accent = ZorinColors.AccentAmber,
                        onClick = { controller.updateSelectedTransformPose(easing = e, recordUndo = true) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            OutlinedButton(
                onClick = { controller.clearSelectedTransformKeyframes() },
                border = BorderStroke(1.dp, ZorinColors.Border),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.fillMaxWidth().height(30.dp)
            ) {
                Text("Limpar Chaves (${t.keyframes.size})", color = ZorinColors.AccentRed, fontSize = 11.sp)
            }
        }

        // A particle layer gets only the fade (see kenBurnsPresetsFor). A chip alone on its row takes the whole row,
        // so its label is not cut.
        Text(
            if (target.isParticles) "Atalho (1 clique)" else "Presets Ken Burns (1 clique)",
            color = ZorinColors.TextSecondary,
            fontSize = 11.sp
        )
        controller.kenBurnsPresetsFor(target).chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { preset ->
                    StudioChip(
                        label = preset.label,
                        selected = false,
                        accent = ZorinColors.AccentPurple,
                        onClick = { controller.applyKenBurnsPreset(preset) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    StudioSectionCard("Posição, Escala, Rotação & Opacidade") {
        StudioSliderRow(
            label = "Posição X",
            valueText = "${(pose.offsetX * 100f).roundToInt()}%",
            value = pose.offsetX,
            range = -1f..1f,
            onValueChange = { controller.updateSelectedTransformPose(offsetX = it, recordUndo = false) },
            accent = ZorinColors.AccentCyan
        )
        StudioSliderRow(
            label = "Posição Y",
            valueText = "${(pose.offsetY * 100f).roundToInt()}%",
            value = pose.offsetY,
            range = -1f..1f,
            onValueChange = { controller.updateSelectedTransformPose(offsetY = it, recordUndo = false) },
            accent = ZorinColors.AccentCyan
        )
        StudioSliderRow(
            label = "Escala (Zoom)",
            valueText = "${(pose.scale * 100f).roundToInt()}%",
            value = pose.scale,
            range = 0.1f..4.0f,
            onValueChange = { controller.updateSelectedTransformPose(scale = it, recordUndo = false) },
            accent = ZorinColors.AccentTeal
        )
        StudioSliderRow(
            label = "Rotação",
            valueText = "${pose.rotationDeg.roundToInt()}°",
            value = pose.rotationDeg,
            range = -180f..180f,
            onValueChange = { controller.updateSelectedTransformPose(rotationDeg = it, recordUndo = false) },
            accent = ZorinColors.AccentAmber
        )
        StudioSliderRow(
            label = "Opacidade",
            valueText = "${(pose.opacity * 100f).roundToInt()}%",
            value = pose.opacity,
            range = 0f..1f,
            onValueChange = { controller.updateSelectedTransformPose(opacity = it, recordUndo = false) },
            accent = ZorinColors.AccentPurple
        )
    }

    if (!target.isParticles) StudioSectionCard("Espelhar & Girar 90°") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StudioChip(
                label = "Espelhar H",
                selected = t.flipHorizontal,
                accent = ZorinColors.AccentCyan,
                onClick = { controller.updateSelectedTransformGeometry(flipH = !t.flipHorizontal) },
                modifier = Modifier.weight(1f)
            )
            StudioChip(
                label = "Espelhar V",
                selected = t.flipVertical,
                accent = ZorinColors.AccentCyan,
                onClick = { controller.updateSelectedTransformGeometry(flipV = !t.flipVertical) },
                modifier = Modifier.weight(1f)
            )
            val turns = t.normalizedQuarterTurns()
            StudioChip(
                label = if (turns == 0) "Girar 90°" else "Girar ${turns * 90}°",
                selected = turns != 0,
                accent = ZorinColors.AccentAmber,
                onClick = { controller.rotateSelected90Cw() },
                modifier = Modifier.weight(1f)
            )
        }
    }

    if (!target.isText && !target.isParticles) {
        val c = t.crop.sanitized()
        StudioSectionCard("Recorte (Crop)") {
            CropAspectPreset.entries.chunked(3).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { preset ->
                        StudioChip(
                            label = preset.label,
                            selected = c.aspectPreset == preset,
                            accent = ZorinColors.AccentEmerald,
                            onClick = { controller.applySelectedCropPreset(preset) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            StudioSliderRow(
                label = "Esquerda",
                valueText = "${(c.left * 100f).roundToInt()}%",
                value = c.left,
                range = 0f..0.85f,
                onValueChange = { v ->
                    controller.updateSelectedTransformGeometry(
                        crop = c.copy(left = v, right = maxOf(c.right, v + 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized(),
                        recordUndo = false
                    )
                },
                accent = ZorinColors.AccentEmerald
            )
            StudioSliderRow(
                label = "Direita",
                valueText = "${(c.right * 100f).roundToInt()}%",
                value = c.right,
                range = 0.15f..1f,
                onValueChange = { v ->
                    controller.updateSelectedTransformGeometry(
                        crop = c.copy(right = v, left = minOf(c.left, v - 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized(),
                        recordUndo = false
                    )
                },
                accent = ZorinColors.AccentEmerald
            )
            StudioSliderRow(
                label = "Topo",
                valueText = "${(c.top * 100f).roundToInt()}%",
                value = c.top,
                range = 0f..0.85f,
                onValueChange = { v ->
                    controller.updateSelectedTransformGeometry(
                        crop = c.copy(top = v, bottom = maxOf(c.bottom, v + 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized(),
                        recordUndo = false
                    )
                },
                accent = ZorinColors.AccentEmerald
            )
            StudioSliderRow(
                label = "Base",
                valueText = "${(c.bottom * 100f).roundToInt()}%",
                value = c.bottom,
                range = 0.15f..1f,
                onValueChange = { v ->
                    controller.updateSelectedTransformGeometry(
                        crop = c.copy(bottom = v, top = minOf(c.top, v - 0.08f), aspectPreset = CropAspectPreset.ORIGINAL).sanitized(),
                        recordUndo = false
                    )
                },
                accent = ZorinColors.AccentEmerald
            )
        }
    }

    OutlinedButton(
        onClick = { controller.resetSelectedTransform() },
        border = BorderStroke(1.dp, ZorinColors.Border),
        modifier = Modifier.fillMaxWidth().height(34.dp)
    ) {
        Icon(Icons.Default.Refresh, null, tint = ZorinColors.TextSecondary, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text("Restaurar Transformação Padrão", color = ZorinColors.TextSecondary, fontSize = 11.sp)
    }
}

@Composable
fun CanvasBgInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val bg = state.canvasBackground

    StudioSectionCard("Enquadramento na Tela") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MainClipFitMode.entries.forEach { mode ->
                StudioChip(
                    label = mode.label,
                    selected = bg.fitMode == mode,
                    accent = ZorinColors.AccentCyan,
                    onClick = { controller.updateCanvasBackground { it.copy(fitMode = mode) } },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (bg.fitMode == MainClipFitMode.FIT) {
            StudioSliderRow(
                label = "Margem / Moldura",
                valueText = "${(bg.fitPaddingFraction * 100f).roundToInt()}%",
                value = bg.fitPaddingFraction,
                range = 0f..0.22f,
                onValueChange = { p ->
                    controller.updateCanvasBackground(recordUndo = false) { it.copy(fitPaddingFraction = p) }
                },
                accent = ZorinColors.AccentCyan
            )
        }
    }

    StudioSectionCard("Fundo da Tela (Backdrop)") {
        CanvasBackgroundMode.entries.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { mode ->
                    StudioChip(
                        label = mode.label,
                        selected = bg.mode == mode,
                        accent = ZorinColors.AccentTeal,
                        onClick = {
                            controller.updateCanvasBackground { cur ->
                                val nextFit = if (mode != CanvasBackgroundMode.BLACK && cur.fitMode == MainClipFitMode.FILL) {
                                    MainClipFitMode.FIT
                                } else cur.fitMode
                                cur.copy(mode = mode, fitMode = nextFit)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        when (bg.mode) {
            CanvasBackgroundMode.BLACK -> {
                Text(
                    "Fundo preto sólido padrão atrás da mídia.",
                    color = ZorinColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            CanvasBackgroundMode.BLUR -> {
                StudioSliderRow(
                    label = "Intensidade do Desfoque",
                    valueText = "${(bg.blurIntensity * 100f).roundToInt()}%",
                    value = bg.blurIntensity,
                    range = 0.1f..1f,
                    onValueChange = { v ->
                        controller.updateCanvasBackground(recordUndo = false) { it.copy(blurIntensity = v) }
                    },
                    accent = ZorinColors.AccentTeal
                )
            }
            CanvasBackgroundMode.COLOR -> {
                val swatches = listOf(
                    0xFF10131CL, 0xFF1E293BL, 0xFF3F0D12L, 0xFF0A3622L,
                    0xFF1E1B4BL, 0xFF4A2511L, 0xFFF8FAFCL, 0xFF000000L
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    swatches.forEach { argb ->
                        val selected = bg.solidColorArgb == argb
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(if (selected) 2.dp else 1.dp, if (selected) ZorinColors.AccentCyan else ZorinColors.Border, CircleShape)
                                .clickable { controller.updateCanvasBackground { it.copy(solidColorArgb = argb) } }
                        )
                    }
                }
                val r = ((bg.solidColorArgb ushr 16) and 0xFFL).toFloat()
                val g = ((bg.solidColorArgb ushr 8) and 0xFFL).toFloat()
                val b = (bg.solidColorArgb and 0xFFL).toFloat()
                StudioSliderRow(
                    label = "Vermelho (R)",
                    valueText = "${r.roundToInt()}",
                    value = r,
                    range = 0f..255f,
                    onValueChange = { nv ->
                        val next = (0xFFL shl 24) or (nv.roundToInt().toLong() shl 16) or (g.roundToInt().toLong() shl 8) or b.roundToInt().toLong()
                        controller.updateCanvasBackground(recordUndo = false) { it.copy(solidColorArgb = next) }
                    },
                    accent = ZorinColors.AccentRed
                )
                StudioSliderRow(
                    label = "Verde (G)",
                    valueText = "${g.roundToInt()}",
                    value = g,
                    range = 0f..255f,
                    onValueChange = { nv ->
                        val next = (0xFFL shl 24) or (r.roundToInt().toLong() shl 16) or (nv.roundToInt().toLong() shl 8) or b.roundToInt().toLong()
                        controller.updateCanvasBackground(recordUndo = false) { it.copy(solidColorArgb = next) }
                    },
                    accent = ZorinColors.AccentEmerald
                )
                StudioSliderRow(
                    label = "Azul (B)",
                    valueText = "${b.roundToInt()}",
                    value = b,
                    range = 0f..255f,
                    onValueChange = { nv ->
                        val next = (0xFFL shl 24) or (r.roundToInt().toLong() shl 16) or (g.roundToInt().toLong() shl 8) or nv.roundToInt().toLong()
                        controller.updateCanvasBackground(recordUndo = false) { it.copy(solidColorArgb = next) }
                    },
                    accent = ZorinColors.AccentCyan
                )
            }
            CanvasBackgroundMode.GRADIENT -> {
                Text("Gradientes Prontos", color = ZorinColors.TextSecondary, fontSize = 11.sp)
                CanvasGradientPreset.entries.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pair.forEach { preset ->
                            val isSel = bg.gradientStartArgb == preset.startColorArgb && bg.gradientEndArgb == preset.endColorArgb
                            StudioChip(
                                label = preset.label,
                                selected = isSel,
                                accent = ZorinColors.AccentPurple,
                                onClick = {
                                    controller.updateCanvasBackground {
                                        it.copy(
                                            gradientStartArgb = preset.startColorArgb,
                                            gradientEndArgb = preset.endColorArgb,
                                            gradientAngleDeg = preset.angleDeg
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                StudioSliderRow(
                    label = "Ângulo",
                    valueText = "${bg.gradientAngleDeg.roundToInt()}°",
                    value = bg.gradientAngleDeg,
                    range = 0f..360f,
                    onValueChange = { deg ->
                        controller.updateCanvasBackground(recordUndo = false) { it.copy(gradientAngleDeg = deg) }
                    },
                    accent = ZorinColors.AccentPurple
                )
            }
        }
    }

    OutlinedButton(
        onClick = { controller.updateCanvasBackground { CanvasBackgroundConfig() } },
        border = BorderStroke(1.dp, ZorinColors.Border),
        modifier = Modifier.fillMaxWidth().height(34.dp)
    ) {
        Icon(Icons.Default.Refresh, null, tint = ZorinColors.TextSecondary, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text("Restaurar Fundo Padrão", color = ZorinColors.TextSecondary, fontSize = 11.sp)
    }
}
