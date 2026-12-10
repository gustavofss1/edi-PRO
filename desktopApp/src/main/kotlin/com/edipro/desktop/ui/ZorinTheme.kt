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

object ZorinColors {
    val BgDeep = Color(0xFF0B0E14)
    val BgPanel = Color(0xFF121722)
    val BgCard = Color(0xFF181F2E)
    val BgElevated = Color(0xFF202A3D)
    val Border = Color(0xFF28344B)
    val BorderActive = Color(0xFF00E5FF)

    val TextPrimary = Color(0xFFF2F6FC)
    val TextSecondary = Color(0xFF9AA8C2)
    val TextMuted = Color(0xFF6B7994)

    val AccentCyan = Color(0xFF00E5FF)
    val AccentTeal = Color(0xFF00D4AA)
    val AccentEmerald = Color(0xFF00E676)
    val AccentAmber = Color(0xFFFFB300)
    val AccentPurple = Color(0xFFA77BFF)
    val AccentPink = Color(0xFFFF4081)
    val AccentRed = Color(0xFFFF5252)
    val AccentBlue = Color(0xFF3B82F6)
}

private val ZorinDarkColorScheme = darkColorScheme(
    primary = ZorinColors.AccentCyan,
    onPrimary = Color.Black,
    secondary = ZorinColors.AccentTeal,
    onSecondary = Color.Black,
    tertiary = ZorinColors.AccentAmber,
    background = ZorinColors.BgDeep,
    onBackground = ZorinColors.TextPrimary,
    surface = ZorinColors.BgPanel,
    onSurface = ZorinColors.TextPrimary,
    surfaceVariant = ZorinColors.BgCard,
    onSurfaceVariant = ZorinColors.TextSecondary,
    outline = ZorinColors.Border,
    error = ZorinColors.AccentRed
)

@Composable
fun ZorinStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ZorinDarkColorScheme,
        content = content
    )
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
            .clip(RoundedCornerShape(10.dp))
            .background(ZorinColors.BgCard)
            .border(1.dp, ZorinColors.Border, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                color = ZorinColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        content()
    }
}

@Composable
fun StudioChip(
    label: String,
    selected: Boolean,
    accent: Color = ZorinColors.AccentCyan,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) accent.copy(alpha = 0.20f) else ZorinColors.BgElevated
    val border = if (selected) accent else ZorinColors.Border
    val fg = if (selected) accent else ZorinColors.TextSecondary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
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
    accent: Color = ZorinColors.AccentCyan
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = ZorinColors.TextSecondary, fontSize = 11.sp)
            Text(
                valueText,
                color = ZorinColors.TextPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = ZorinColors.BgElevated
            ),
            modifier = Modifier.height(28.dp)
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
                    .clip(RoundedCornerShape(8.dp))
                    .background(ZorinColors.AccentEmerald.copy(alpha = 0.12f))
                    .border(1.dp, ZorinColors.AccentEmerald.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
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
                    .clip(RoundedCornerShape(8.dp))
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
                        fontFamily = FontFamily.Monospace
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
                    .clip(RoundedCornerShape(8.dp))
                    .background(ZorinColors.AccentRed.copy(alpha = 0.12f))
                    .border(1.dp, ZorinColors.AccentRed.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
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
                shape = RoundedCornerShape(8.dp),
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
            .clip(RoundedCornerShape(8.dp))
            .background(ZorinColors.BgElevated)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stageText.ifBlank { "Processando IA..." }, color = ZorinColors.TextPrimary, fontSize = 11.sp, maxLines = 2, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Text("${(progress.coerceIn(0f, 1f) * 100).toInt()}%", color = accent, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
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
            shape = RoundedCornerShape(7.dp),
            modifier = Modifier.fillMaxWidth().height(30.dp),
            contentPadding = PaddingValues(0.dp)
        ) {
            Text("Cancelar IA", color = ZorinColors.AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
