package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.platform.Font as PlatformFont
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.videoeditor.model.AiModelStatus
import java.util.Locale

/**
 * EdiPRO Studio palette: "Estúdio do Criador" layout dressed in the warm "Moviola" colors.
 * Warm charcoal surfaces, paper-toned text and a single sodium-orange signal color.
 * The legacy accent names are kept so every panel picks the new palette up automatically;
 * they now resolve to one calm, earthy family instead of competing neon hues.
 */
object ZorinColors {
    val BgDeep = Color(0xFF161310)
    val BgPanel = Color(0xFF1F1B17)
    val BgCard = Color(0xFF2A2520)
    val BgElevated = Color(0xFF352F29)
    val Border = Color(0xFF3A332C)
    val BorderActive = Color(0xFFFF8A2A)

    val TextPrimary = Color(0xFFEDE5D8)
    val TextSecondary = Color(0xFFB3A797)
    val TextMuted = Color(0xFF978A7A)

    /** Sodium orange: the one signal color (primary action, selection, playhead). */
    val Signal = Color(0xFFFF8A2A)
    /** Dark ink used on top of [Signal] and other light fills. */
    val OnSignal = Color(0xFF1A1009)

    val AccentCyan = Signal
    val AccentTeal = Color(0xFF6FA3A0)
    val AccentEmerald = Color(0xFF8FAE7E)
    val AccentAmber = Color(0xFFD9B26F)
    val AccentPurple = Color(0xFFA58FB0)
    val AccentPink = Color(0xFFE58A6A)
    val AccentRed = Color(0xFFE5604D)
    val AccentBlue = Color(0xFF8FA3A8)

    // Timeline track families (media type = color, nothing else).
    val TrackVideo = Color(0xFF8FA3A8)
    val TrackVideoFill = Color(0xFF333B42)
    val TrackAudio = Color(0xFF8FAE7E)
    val TrackAudioFill = Color(0xFF2B3626)
    val TrackText = Color(0xFFD9B26F)
    val TrackTextFill = Color(0xFF4A3B22)
    val TrackOverlay = Color(0xFFA58FB0)
    val TrackOverlayFill = Color(0xFF3A3040)
    /** Particle emitters (Efeitos especiais · Partículas): a luminous teal, apart from text amber and layer purple. */
    val TrackParticles = Color(0xFF7DB5AE)
    val TrackParticlesFill = Color(0xFF263836)
}

private fun loadUiFont(file: String, weight: FontWeight): Font? = runCatching {
    val bytes = ZorinColors::class.java.classLoader.getResourceAsStream("ui-fonts/$file")?.use { it.readBytes() }
    bytes?.let { PlatformFont(identity = "edipro-ui-$file", data = it, weight = weight, style = FontStyle.Normal) }
}.getOrNull()

/** Figtree: the friendly body/UI voice. */
val FigtreeFamily: FontFamily = listOfNotNull(
    loadUiFont("figtree_400.ttf", FontWeight.Normal),
    loadUiFont("figtree_500.ttf", FontWeight.Medium),
    loadUiFont("figtree_600.ttf", FontWeight.SemiBold),
    loadUiFont("figtree_700.ttf", FontWeight.Bold),
    loadUiFont("figtree_800.ttf", FontWeight.ExtraBold)
).let { if (it.isEmpty()) FontFamily.SansSerif else FontFamily(it) }

/** Archivo Condensed: the technical voice for uppercase labels. */
val ArchivoCondensedFamily: FontFamily = listOfNotNull(
    loadUiFont("archivo_condensed_600.ttf", FontWeight.SemiBold),
    loadUiFont("archivo_condensed_700.ttf", FontWeight.Bold)
).let { if (it.isEmpty()) FontFamily.SansSerif else FontFamily(it) }

/** Tabular mono for timecode and measurements (bundled JetBrains Mono). */
val TimecodeFamily: FontFamily = runCatching {
    val bytes = ZorinColors::class.java.classLoader.getResourceAsStream("fonts/jetbrains_mono.ttf")?.use { it.readBytes() }
    if (bytes != null) FontFamily(PlatformFont(identity = "edipro-ui-jbmono", data = bytes, weight = FontWeight.Normal, style = FontStyle.Normal))
    else FontFamily.Monospace
}.getOrElse { FontFamily.Monospace }

/** Uppercase condensed label, the Moviola signature. */
@Composable
fun CapsLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = ZorinColors.TextSecondary,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Bold
) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontFamily = ArchivoCondensedFamily,
        fontWeight = fontWeight,
        letterSpacing = 0.6.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

private val ZorinDarkColorScheme = darkColorScheme(
    primary = ZorinColors.Signal,
    onPrimary = ZorinColors.OnSignal,
    primaryContainer = ZorinColors.Signal.copy(alpha = 0.18f),
    onPrimaryContainer = ZorinColors.Signal,
    secondary = ZorinColors.AccentAmber,
    onSecondary = ZorinColors.OnSignal,
    tertiary = ZorinColors.AccentEmerald,
    background = ZorinColors.BgDeep,
    onBackground = ZorinColors.TextPrimary,
    surface = ZorinColors.BgPanel,
    onSurface = ZorinColors.TextPrimary,
    surfaceVariant = ZorinColors.BgCard,
    onSurfaceVariant = ZorinColors.TextSecondary,
    surfaceContainer = ZorinColors.BgCard,
    surfaceContainerHigh = ZorinColors.BgCard,
    surfaceContainerHighest = ZorinColors.BgElevated,
    outline = ZorinColors.Border,
    outlineVariant = ZorinColors.Border,
    error = ZorinColors.AccentRed
)

private fun studioTypography(): Typography {
    val base = Typography()
    fun TextStyle.f() = copy(fontFamily = FigtreeFamily)
    return Typography(
        displayLarge = base.displayLarge.f(), displayMedium = base.displayMedium.f(), displaySmall = base.displaySmall.f(),
        headlineLarge = base.headlineLarge.f(), headlineMedium = base.headlineMedium.f(), headlineSmall = base.headlineSmall.f(),
        titleLarge = base.titleLarge.f(), titleMedium = base.titleMedium.f(), titleSmall = base.titleSmall.f(),
        bodyLarge = base.bodyLarge.f(), bodyMedium = base.bodyMedium.f(), bodySmall = base.bodySmall.f(),
        labelLarge = base.labelLarge.f(), labelMedium = base.labelMedium.f(), labelSmall = base.labelSmall.f()
    )
}

@Composable
fun ZorinStudioTheme(content: @Composable () -> Unit) {
    val selection = TextSelectionColors(handleColor = ZorinColors.Signal, backgroundColor = ZorinColors.Signal.copy(alpha = 0.35f))
    MaterialTheme(
        colorScheme = ZorinDarkColorScheme,
        typography = studioTypography(),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(12.dp),
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(12.dp),
            large = RoundedCornerShape(16.dp),
            extraLarge = RoundedCornerShape(20.dp)
        )
    ) {
        CompositionLocalProvider(LocalTextSelectionColors provides selection, content = content)
    }
}

fun formatTimecode(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    val centi = (safe % 1000L) / 10L
    return String.format(Locale.US, "%02d:%02d.%02d", min, sec, centi)
}

fun formatShortDuration(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", min, sec)
}

@Composable
fun StudioSectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ZorinColors.BgCard)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!title.isNullOrBlank()) {
            CapsLabel(title, color = ZorinColors.TextSecondary)
        }
        content()
    }
}

@Composable
fun StudioChip(
    label: String,
    selected: Boolean,
    accent: Color = ZorinColors.Signal,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // One selection language everywhere: sodium fill + dark ink. `accent` is kept for API compatibility.
    val bg = if (selected) ZorinColors.Signal else ZorinColors.BgElevated
    val fg = if (selected) ZorinColors.OnSignal else ZorinColors.TextSecondary
    Box(
        modifier = modifier
            .heightIn(min = 30.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun StudioSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    accent: Color = ZorinColors.TextPrimary
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CapsLabel(label, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            Text(
                valueText,
                color = ZorinColors.TextPrimary,
                fontSize = 12.sp,
                fontFamily = TimecodeFamily
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = ZorinColors.TextPrimary,
                activeTrackColor = ZorinColors.TextPrimary,
                inactiveTrackColor = ZorinColors.BgElevated,
                activeTickColor = ZorinColors.BgDeep,
                inactiveTickColor = ZorinColors.TextMuted
            ),
            modifier = Modifier.height(30.dp)
        )
    }
}

@Composable
fun AiModelStatusCard(
    modelName: String,
    status: AiModelStatus,
    accent: Color = ZorinColors.AccentCyan,
    onDownloadClick: () -> Unit
) {
    when (status) {
        is AiModelStatus.Ready -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ZorinColors.AccentEmerald.copy(alpha = 0.12f))
                    .border(1.dp, ZorinColors.AccentEmerald.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.CheckCircle, null, tint = ZorinColors.AccentEmerald, modifier = Modifier.size(16.dp))
                Text(
                    "$modelName pronto (100% offline)",
                    color = ZorinColors.AccentEmerald,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        is AiModelStatus.Downloading -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ZorinColors.BgElevated)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Baixando $modelName...", color = ZorinColors.TextPrimary, fontSize = 11.sp)
                    Text(
                        "${String.format(Locale.US, "%.1f", status.downloadedMb)} / ${String.format(Locale.US, "%.1f", status.totalMb)} MB",
                        color = accent,
                        fontSize = 11.sp,
                        fontFamily = TimecodeFamily
                    )
                }
                LinearProgressIndicator(
                    progress = { status.progress.coerceIn(0f, 1f) },
                    color = accent,
                    trackColor = ZorinColors.BgDeep,
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                )
            }
        }
        is AiModelStatus.Error -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ZorinColors.AccentRed.copy(alpha = 0.12f))
                    .border(1.dp, ZorinColors.AccentRed.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.ErrorOutline, null, tint = ZorinColors.AccentRed, modifier = Modifier.size(16.dp))
                    Text(status.message, color = ZorinColors.AccentRed, fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onDownloadClick,
                    border = BorderStroke(1.dp, accent),
                    modifier = Modifier.fillMaxWidth().height(32.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text("Tentar baixar novamente", color = accent, fontSize = 11.sp)
                }
            }
        }
        AiModelStatus.NotDownloaded -> {
            Button(
                onClick = onDownloadClick,
                colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.18f)),
                border = BorderStroke(1.dp, accent),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(36.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) {
                Icon(Icons.Default.CloudDownload, null, tint = accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("Baixar $modelName (1× offline)", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun AiWorkingProgressCard(
    progress: Float,
    stageText: String,
    accent: Color = ZorinColors.AccentCyan,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.BgElevated)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stageText.ifBlank { "Processando IA..." }, color = ZorinColors.TextPrimary, fontSize = 11.sp, maxLines = 2, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Text("${(progress.coerceIn(0f, 1f) * 100).toInt()}%", color = accent, fontSize = 11.sp, fontFamily = TimecodeFamily, fontWeight = FontWeight.Bold)
        }
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            color = accent,
            trackColor = ZorinColors.BgDeep,
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
        )
        OutlinedButton(
            onClick = onCancel,
            border = BorderStroke(1.dp, ZorinColors.AccentRed.copy(alpha = 0.6f)),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().height(30.dp),
            contentPadding = PaddingValues(0.dp)
        ) {
            Text("Cancelar IA", color = ZorinColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
