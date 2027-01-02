package com.edipro.videoeditor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.ui.theme.EdiColors
import com.edipro.videoeditor.viewmodel.EditorViewModel
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val PtBr: Locale = Locale.forLanguageTag("pt-BR")

/** Icon of each particle type (tiles, pickers). */
internal fun particleTypeIcon(type: ParticleType): ImageVector = when (type) {
    ParticleType.SMOKE -> Icons.Default.Cloud
    ParticleType.FIRE -> Icons.Default.LocalFireDepartment
    ParticleType.LIGHTNING -> Icons.Default.Bolt
    ParticleType.ENERGY -> Icons.Default.BlurOn
    ParticleType.SPARKS -> Icons.Default.Flare
    ParticleType.MAGIC_DUST -> Icons.Default.AutoAwesome
    ParticleType.EMBERS -> Icons.Default.Whatshot
    ParticleType.SNOW -> Icons.Default.AcUnit
    ParticleType.CONFETTI -> Icons.Default.Celebration
    ParticleType.BUBBLES -> Icons.Default.BubbleChart
}

/** Round swatch of a particle type: its colours as a soft glow behind its icon. */
@Composable
private fun ParticleTypeBadge(type: ParticleType, size: Int = 32) {
    val main = Color(type.defaultColorArgb)
    val highlight = Color(type.defaultSecondaryArgb)
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(EdiColors.BgCanvas)
            .background(
                Brush.radialGradient(
                    listOf(main.copy(alpha = 0.55f), main.copy(alpha = 0.16f), Color.Transparent)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = particleTypeIcon(type),
            contentDescription = null,
            tint = highlight,
            modifier = Modifier.size((size * 0.56f).dp)
        )
    }
}

/** The ten particle types as a 5 x 2 grid of tiles. */
@Composable
internal fun ParticleTypeGrid(
    selected: ParticleType?,
    onPick: (ParticleType) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ParticleType.entries.chunked(5).forEach { row ->
            // Tiles of a row share the height of the tallest one (a two-line name).
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                row.forEach { type ->
                    val isSel = type == selected
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSel) EdiColors.AccentAmber.copy(alpha = 0.16f) else EdiColors.BgCard)
                            .border(
                                1.dp,
                                if (isSel) EdiColors.AccentAmber else EdiColors.BorderSubtle,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable { onPick(type) }
                            .padding(vertical = 7.dp, horizontal = 2.dp)
                            .semantics { contentDescription = "${type.label}: ${type.description}" },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ParticleTypeBadge(type)
                        Spacer(Modifier.height(4.dp))
                        // A long name ("Poeira mágica") wraps on narrow phones instead of being cut short.
                        Text(
                            text = type.label,
                            color = if (isSel) EdiColors.AccentAmber else EdiColors.TextPrimary,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** Type picker of the layer "+" dialog: every type with its short description, in two columns. */
@Composable
internal fun ParticleTypePickerList(onPick: (ParticleType) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ParticleType.entries.chunked(2).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { type ->
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(EdiColors.BgCard)
                            .border(0.8.dp, EdiColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .clickable { onPick(type) }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ParticleTypeBadge(type, size = 30)
                        Spacer(Modifier.width(7.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(type.label, color = EdiColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(
                                type.description,
                                color = EdiColors.TextSecondary,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * The Partículas tool: with an emitter selected, its type, colours, amount, size, speed, direction, intensity,
 * duration and light; otherwise a grid that adds an emitter at the playhead.
 *
 * Sliders record one undo step per drag ([onUpdate]'s recordUndo is true only for a gesture's first change).
 */
@Composable
fun ParticleToolPanel(
    state: ProjectState,
    onAddParticles: (ParticleType) -> Unit,
    onSetType: (ParticleType) -> Unit,
    onUpdate: (recordUndo: Boolean, transform: (ParticleEmitterConfig) -> ParticleEmitterConfig) -> Unit,
    onSetDuration: (durationMs: Long, recordUndo: Boolean) -> Unit,
    onClose: () -> Unit
) {
    val item = state.selectedOverlayItem()?.second?.takeIf { it.type == OverlayType.PARTICLES }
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
                Icon(Icons.Default.AutoAwesome, null, tint = EdiColors.AccentAmber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Partículas", color = EdiColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.Close, "Fechar", tint = EdiColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }

        val cfg = item?.particles
        if (item == null || cfg == null) {
            Text(
                "Toque num efeito para colocar na agulha.",
                color = EdiColors.TextSecondary,
                fontSize = 12.sp
            )
            ParticleTypeGrid(selected = null, onPick = onAddParticles)
            return@Column
        }

        SectionLabel("Efeito")
        ParticleTypeGrid(selected = cfg.type, onPick = { if (it != cfg.type) onSetType(it) })

        SectionLabel("Cores")
        ParticleColorPairRow(cfg = cfg, onPick = { main, highlight ->
            onUpdate(true) { it.copy(colorArgb = main, secondaryColorArgb = highlight) }
        })

        ParticleSlider(
            label = "Quantidade",
            valueText = percent(cfg.amount),
            value = cfg.amount,
            range = 0.1f..3f,
            onChange = { v, undo -> onUpdate(undo) { it.copy(amount = v) } }
        )
        ParticleSlider(
            label = "Tamanho",
            valueText = percent(cfg.size),
            value = cfg.size,
            range = 0.2f..3f,
            onChange = { v, undo -> onUpdate(undo) { it.copy(size = v) } }
        )
        ParticleSlider(
            label = "Velocidade",
            valueText = percent(cfg.speed),
            value = cfg.speed,
            range = 0.1f..3f,
            onChange = { v, undo -> onUpdate(undo) { it.copy(speed = v) } }
        )
        // Effects that spread all around (energy, lightning, magic dust) have no direction to turn.
        if (cfg.spreadDeg < 359f) {
            val dir = normalizeDegrees(cfg.directionDeg)
            ParticleSlider(
                label = "Direção",
                valueText = directionText(dir),
                value = dir,
                range = -180f..180f,
                onChange = { v, undo -> onUpdate(undo) { it.copy(directionDeg = v.roundToInt().toFloat()) } }
            )
        }
        ParticleSlider(
            label = "Intensidade",
            valueText = percent(cfg.intensity),
            value = cfg.intensity,
            range = 0f..2f,
            onChange = { v, undo -> onUpdate(undo) { it.copy(intensity = v) } }
        )
        val durationMs = item.rawTrimDurationMs
        ParticleSlider(
            label = "Duração",
            valueText = String.format(PtBr, "%.1f s", durationMs / 1000f),
            value = durationToSlider(durationMs),
            range = 0f..1f,
            onChange = { v, undo -> onSetDuration(sliderToDuration(v), undo) }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Luz no vídeo", color = EdiColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "No celular, a luz aparece como um brilho suave em volta do efeito.",
                    color = EdiColors.TextMuted,
                    fontSize = 10.sp
                )
            }
            Switch(
                checked = cfg.light.enabled,
                onCheckedChange = { on -> onUpdate(true) { it.copy(light = it.light.copy(enabled = on)) } },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = EdiColors.AccentAmber,
                    uncheckedTrackColor = EdiColors.BgCard
                )
            )
        }
        if (cfg.light.enabled) {
            ParticleSlider(
                label = "Intensidade da luz",
                valueText = percent(cfg.light.intensity),
                value = cfg.light.intensity,
                range = 0f..2.5f,
                onChange = { v, undo -> onUpdate(undo) { it.copy(light = it.light.copy(intensity = v)) } }
            )
        }

        Text(
            text = if (cfg.isTracked()) {
                "Preso em mão ou objeto (feito no computador). Arraste o ponto no vídeo para ajustar."
            } else {
                "Arraste o ponto no vídeo para mover o efeito."
            },
            color = if (cfg.isTracked()) EdiColors.AccentCyan else EdiColors.TextMuted,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = EdiColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
}

/** The palette's colour pairs as two-tone swatches; the pair in use is ringed. */
@Composable
private fun ParticleColorPairRow(cfg: ParticleEmitterConfig, onPick: (main: Long, highlight: Long) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ParticleEmitterConfig.PALETTE.forEach { (main, highlight) ->
            val isSel = (main and 0xFFFFFFFFL) == (cfg.colorArgb and 0xFFFFFFFFL) &&
                (highlight and 0xFFFFFFFFL) == (cfg.secondaryColorArgb and 0xFFFFFFFFL)
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .border(2.dp, if (isSel) EdiColors.AccentAmber else EdiColors.BorderSubtle, CircleShape)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            0f to Color(main),
                            0.5f to Color(main),
                            0.5f to Color(highlight),
                            1f to Color(highlight)
                        )
                    )
                    .clickable { onPick(main, highlight) }
                    .semantics { contentDescription = "Cores do efeito" }
            )
        }
    }
}

/** A labelled slider whose first change in a drag or tap asks for an undo step. */
@Composable
private fun ParticleSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (value: Float, recordUndo: Boolean) -> Unit
) {
    var inGesture by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = EdiColors.TextSecondary, fontSize = 11.sp)
            Text(valueText, color = EdiColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { v ->
                onChange(v, !inGesture)
                inGesture = true
            },
            onValueChangeFinished = { inGesture = false },
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = EdiColors.AccentAmber,
                activeTrackColor = EdiColors.AccentAmber,
                inactiveTrackColor = EdiColors.BgCard
            ),
            modifier = Modifier.height(30.dp)
        )
    }
}

private fun percent(v: Float): String = "${(v * 100f).roundToInt()}%"

private fun normalizeDegrees(deg: Float): Float {
    var d = deg % 360f
    if (d > 180f) d -= 360f
    if (d < -180f) d += 360f
    return d
}

/** Screen direction as an arrow and degrees (0 = right, 90 = down, -90 = up). */
private fun directionText(deg: Float): String {
    val arrows = arrayOf("→", "↘", "↓", "↙", "←", "↖", "↑", "↗")
    val idx = ((((deg % 360f) + 360f) % 360f + 22.5f) / 45f).toInt() % 8
    return "${arrows[idx]} ${deg.roundToInt()}°"
}

/** Duration slider: quadratic, so the common 1-10 s range gets most of the travel. */
private fun durationToSlider(durationMs: Long): Float {
    val span = (EditorViewModel.PARTICLE_MAX_DURATION_MS - EditorViewModel.PARTICLE_MIN_DURATION_MS).toFloat()
    val f = ((durationMs - EditorViewModel.PARTICLE_MIN_DURATION_MS) / span).coerceIn(0f, 1f)
    return sqrt(f)
}

private fun sliderToDuration(p: Float): Long {
    val span = (EditorViewModel.PARTICLE_MAX_DURATION_MS - EditorViewModel.PARTICLE_MIN_DURATION_MS).toFloat()
    val ms = EditorViewModel.PARTICLE_MIN_DURATION_MS + p.coerceIn(0f, 1f).let { it * it } * span
    return (ms / 100f).roundToInt() * 100L
}
