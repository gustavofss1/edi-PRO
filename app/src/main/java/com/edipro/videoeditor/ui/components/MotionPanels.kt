package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.ClipTransition
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.OverlayAnimationConfig
import com.edipro.videoeditor.model.OverlayInOutAnimType
import com.edipro.videoeditor.model.OverlayLoopAnimType
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TransitionCategory
import com.edipro.videoeditor.ui.theme.EdiColors
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun TransitionToolPanel(
    state: ProjectState,
    onSelectCutIndex: (Int) -> Unit,
    onSetClipTransition: (clipId: String, ClipTransition?) -> Unit,
    onApplyToAllCuts: (ClipTransition) -> Unit,
    onClose: () -> Unit
) {
    var selectedCategory by remember { mutableStateOf(TransitionCategory.BASICAS) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CompareArrows, null, tint = EdiColors.AccentCyan, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Transições entre Mídias", color = EdiColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.Close, "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }

        if (state.mainClips.size < 2) {
            Text(
                text = "Adicione pelo menos 2 vídeos/fotos (ou divida um clipe) na faixa principal para aplicar transições entre cortes.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return
        }

        val cutIdx = (state.selection as? SelectionTarget.MainClipTarget)
            ?.let { t -> state.mainClips.indexOfFirst { it.id == t.clipId } }
            ?.takeIf { it in 0 until state.mainClips.lastIndex }
            ?: 0
        val fromClip = state.mainClips[cutIdx]
        val toClip = state.mainClips[cutIdx + 1]
        val activeTrans = fromClip.transitionOut ?: ClipTransition()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Corte ${cutIdx + 1}/${state.mainClips.lastIndex}: ${fromClip.displayName} → ${toClip.displayName}",
                color = EdiColors.AccentCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (state.mainClips.size > 2) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "◀ Ant",
                        color = if (cutIdx > 0) EdiColors.TextPrimary else EdiColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(EdiColors.BgCard)
                            .clickable(enabled = cutIdx > 0) { onSelectCutIndex(cutIdx - 1) }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                    Text(
                        text = "Próx ▶",
                        color = if (cutIdx + 1 < state.mainClips.lastIndex) EdiColors.TextPrimary else EdiColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(EdiColors.BgCard)
                            .clickable(enabled = cutIdx + 1 < state.mainClips.lastIndex) { onSelectCutIndex(cutIdx + 1) }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }
        }

        // Category pills (scrollable: five categories do not fit side by side on narrow phones)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TransitionCategory.entries.forEach { cat ->
                val isSel = selectedCategory == cat
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                        .border(0.8.dp, if (isSel) EdiColors.AccentCyan else EdiColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { selectedCategory = cat }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(cat.label, color = if (isSel) EdiColors.AccentCyan else EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Horizontal presets strip
        val presets = ClipTransitionType.entries.filter { it.category == selectedCategory && it != ClipTransitionType.NONE }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { preset ->
                val isSel = activeTrans.type == preset
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSel) EdiColors.AccentCyan.copy(alpha = 0.22f) else EdiColors.BgCard)
                        .border(1.dp, if (isSel) EdiColors.AccentCyan else EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .clickable {
                            val dur = activeTrans.durationMs.coerceIn(ClipTransition.MIN_DURATION_MS, ClipTransition.MAX_DURATION_MS)
                            onSetClipTransition(fromClip.id, ClipTransition(preset, dur))
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = preset.label,
                        color = if (isSel) EdiColors.AccentCyan else EdiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        if (activeTrans.isActive()) {
            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Duração da Transição", color = EdiColors.TextSecondary, fontSize = 11.sp)
                    Text(String.format(Locale.US, "%.2fs", activeTrans.durationMs / 1000f), color = EdiColors.AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = activeTrans.durationMs.toFloat(),
                    onValueChange = { ms ->
                        onSetClipTransition(fromClip.id, activeTrans.copy(durationMs = ms.roundToInt().toLong()))
                    },
                    valueRange = ClipTransition.MIN_DURATION_MS.toFloat()..ClipTransition.MAX_DURATION_MS.toFloat(),
                    colors = SliderDefaults.colors(thumbColor = EdiColors.AccentCyan, activeTrackColor = EdiColors.AccentCyan)
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onApplyToAllCuts(activeTrans) },
                    colors = ButtonDefaults.buttonColors(containerColor = EdiColors.AccentCyan),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(34.dp)
                ) {
                    Text("Todos os cortes", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { onSetClipTransition(fromClip.id, null) },
                    border = BorderStroke(0.9.dp, EdiColors.AccentRed.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(34.dp)
                ) {
                    Text("Remover", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private enum class AndroidAnimTab(val label: String) {
    IN("Entrada"),
    OUT("Saída"),
    LOOP("Loop")
}

@Composable
fun AnimationToolPanel(
    state: ProjectState,
    onSetOverlayAnimation: (OverlayAnimationConfig) -> Unit,
    onClose: () -> Unit
) {
    var activeTab by remember { mutableStateOf(AndroidAnimTab.IN) }
    val found = state.selectedOverlayItem()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EdiColors.BgPanel)
            .border(0.5.dp, EdiColors.BorderSubtle)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Animation, null, tint = EdiColors.AccentPurple, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (found != null) "Animação: ${found.second.displayName}" else "Animação (Texto & Camada)",
                    color = EdiColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.Close, "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }

        if (found == null) {
            Text(
                text = "Toque em um Texto, Foto ou Vídeo em alguma Camada para escolher animações de Entrada, Saída e Loop.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            return
        }

        val item = found.second
        val anim = item.animation

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AndroidAnimTab.entries.forEach { tab ->
                val isSel = activeTab == tab
                val accent = when (tab) {
                    AndroidAnimTab.IN -> EdiColors.AccentCyan
                    AndroidAnimTab.OUT -> EdiColors.AccentAmber
                    AndroidAnimTab.LOOP -> EdiColors.AccentPurple
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) accent.copy(alpha = 0.22f) else EdiColors.BgCard)
                        .border(0.8.dp, if (isSel) accent else EdiColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { activeTab = tab }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(tab.label, color = if (isSel) accent else EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        when (activeTab) {
            AndroidAnimTab.IN, AndroidAnimTab.OUT -> {
                val isOut = activeTab == AndroidAnimTab.OUT
                val currentType = if (isOut) anim.outType else anim.inType
                val currentDurMs = if (isOut) anim.outDurationMs else anim.inDurationMs
                val accent = if (isOut) EdiColors.AccentAmber else EdiColors.AccentCyan
                val presets = OverlayInOutAnimType.entries.filter {
                    !it.textOnly || item.type == OverlayType.TEXT
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEach { preset ->
                        val isSel = currentType == preset
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) accent.copy(alpha = 0.22f) else EdiColors.BgCard)
                                .border(1.dp, if (isSel) accent else EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .clickable {
                                    val updated = if (isOut) anim.copy(outType = preset) else anim.copy(inType = preset)
                                    onSetOverlayAnimation(updated)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(preset.label, color = if (isSel) accent else EdiColors.TextPrimary, fontSize = 12.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }

                if (currentType != OverlayInOutAnimType.NONE) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (isOut) "Duração da Saída" else "Duração da Entrada", color = EdiColors.TextSecondary, fontSize = 11.sp)
                            Text(String.format(Locale.US, "%.2fs", currentDurMs / 1000f), color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = currentDurMs.toFloat(),
                            onValueChange = { ms ->
                                val v = ms.roundToInt().toLong()
                                val updated = if (isOut) anim.copy(outDurationMs = v) else anim.copy(inDurationMs = v)
                                onSetOverlayAnimation(updated)
                            },
                            valueRange = 150f..2500f,
                            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                        )
                    }
                }
            }

            AndroidAnimTab.LOOP -> {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverlayLoopAnimType.entries.forEach { preset ->
                        val isSel = anim.loopType == preset
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) EdiColors.AccentPurple.copy(alpha = 0.22f) else EdiColors.BgCard)
                                .border(1.dp, if (isSel) EdiColors.AccentPurple else EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .clickable { onSetOverlayAnimation(anim.copy(loopType = preset)) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(preset.label, color = if (isSel) EdiColors.AccentPurple else EdiColors.TextPrimary, fontSize = 12.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }

                if (anim.loopType != OverlayLoopAnimType.NONE) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Velocidade do Loop", color = EdiColors.TextSecondary, fontSize = 11.sp)
                            Text(String.format(Locale.US, "%.1fx", anim.loopSpeed), color = EdiColors.AccentPurple, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = anim.loopSpeed,
                            onValueChange = { spd -> onSetOverlayAnimation(anim.copy(loopSpeed = spd)) },
                            valueRange = 0.3f..2.5f,
                            colors = SliderDefaults.colors(thumbColor = EdiColors.AccentPurple, activeTrackColor = EdiColors.AccentPurple)
                        )
                    }
                }
            }
        }

        if (anim.isActive()) {
            OutlinedButton(
                onClick = { onSetOverlayAnimation(OverlayAnimationConfig()) },
                border = BorderStroke(0.9.dp, EdiColors.AccentRed.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().height(34.dp)
            ) {
                Text("Limpar Animações", color = EdiColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
