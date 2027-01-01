package com.edipro.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopEditorController.ClipFunctionsTargetKind
import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.ClipFadeMath
import java.util.Locale
import kotlin.math.roundToLong

private val PtBr: Locale = Locale.forLanguageTag("pt-BR")

private val FadePresetsMs = listOf(0L, 500L, 1_000L, 2_000L)

private fun formatFade(ms: Long): String =
    if (ms <= 0L) "Sem fade" else String.format(PtBr, "%.1f s", ms / 1000.0)

private fun presetLabel(ms: Long): String = when (ms) {
    0L -> "Nenhum"
    1_000L -> "1 s"
    2_000L -> "2 s"
    else -> String.format(PtBr, "%.1f s", ms / 1000.0)
}

/** Slider position in seconds, snapped to 0,1 s so values stay readable. */
private fun secondsToFadeMs(seconds: Float): Long =
    ((seconds * 10f).roundToLong() * 100L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FadeControls(
    fadeInMs: Long,
    fadeOutMs: Long,
    durationMs: Long,
    onFadeIn: (Long) -> Unit,
    onFadeOut: (Long) -> Unit,
    onBoth: (Long) -> Unit
) {
    val maxSeconds = ClipFadeMath.MAX_FADE_MS / 1000f
    StudioSliderRow(
        label = "Entrada",
        valueText = formatFade(fadeInMs),
        value = fadeInMs / 1000f,
        range = 0f..maxSeconds,
        onValueChange = { onFadeIn(secondsToFadeMs(it)) }
    )
    StudioSliderRow(
        label = "Saída",
        valueText = formatFade(fadeOutMs),
        value = fadeOutMs / 1000f,
        range = 0f..maxSeconds,
        onValueChange = { onFadeOut(secondsToFadeMs(it)) }
    )
    CapsLabel("Entrada e saída juntas")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        FadePresetsMs.forEach { ms ->
            StudioChip(
                label = presetLabel(ms),
                selected = fadeInMs == ms && fadeOutMs == ms,
                onClick = { onBoth(ms) }
            )
        }
    }
    if (fadeInMs + fadeOutMs > durationMs && durationMs > 0L) {
        Text(
            "Os fades somam mais que a duração do clipe (${formatShortDuration(durationMs)}) e serão encurtados para caber.",
            color = ZorinColors.AccentAmber,
            fontSize = 11.sp
        )
    }
}

/** "Reverter" and "Fade de vídeo" for the selected main clip or layer (Recortar tab). */
@Composable
fun ClipPlaybackFunctionsSection(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val target = controller.resolveClipFunctionsTarget(state) ?: return
    if (target.kind == ClipFunctionsTargetKind.AUDIO) return

    if (target.canReverse) {
        StudioSectionCard("Reverter") {
            Text(
                "Toca o vídeo de trás para frente. O áudio do clipe também é invertido.",
                color = ZorinColors.TextMuted,
                fontSize = 11.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                StudioChip(
                    label = "Normal",
                    selected = !target.reversed,
                    onClick = { controller.setSelectedClipReversed(false) },
                    modifier = Modifier.weight(1f)
                )
                StudioChip(
                    label = "Reverso",
                    selected = target.reversed,
                    onClick = { controller.setSelectedClipReversed(true) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    StudioSectionCard("Fade de vídeo") {
        val hint = when {
            target.kind == ClipFunctionsTargetKind.OVERLAY -> "A camada surge e some suavemente, sem corte seco."
            state.canvasBackground.mode == CanvasBackgroundMode.BLACK -> "Surge do preto no início e escurece até o preto no fim."
            else -> "Surge a partir do fundo da tela e volta para ele no fim."
        }
        Text(hint, color = ZorinColors.TextMuted, fontSize = 11.sp)
        FadeControls(
            fadeInMs = target.videoFadeInMs,
            fadeOutMs = target.videoFadeOutMs,
            durationMs = target.durationMs,
            onFadeIn = { controller.setSelectedVideoFade(fadeInMs = it) },
            onFadeOut = { controller.setSelectedVideoFade(fadeOutMs = it) },
            onBoth = { controller.setSelectedVideoFade(fadeInMs = it, fadeOutMs = it) }
        )
    }
}

/** "Fade de áudio" for the selected object (Volume tab). */
@Composable
fun AudioFadeSection(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val target = controller.resolveClipFunctionsTarget(state, playheadFallback = true)

    StudioSectionCard("Fade de áudio") {
        if (target == null || !target.hasAudio) {
            Text(
                "Selecione um vídeo ou um áudio na linha do tempo para suavizar a entrada e a saída do som.",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp
            )
            return@StudioSectionCard
        }
        Text(
            target.label,
            color = ZorinColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            "O som sobe aos poucos no começo do clipe e desce suavemente no final.",
            color = ZorinColors.TextMuted,
            fontSize = 11.sp
        )
        FadeControls(
            fadeInMs = target.audioFadeInMs,
            fadeOutMs = target.audioFadeOutMs,
            durationMs = target.durationMs,
            onFadeIn = { controller.setSelectedAudioFade(fadeInMs = it) },
            onFadeOut = { controller.setSelectedAudioFade(fadeOutMs = it) },
            onBoth = { controller.setSelectedAudioFade(fadeInMs = it, fadeOutMs = it) }
        )
    }
}
