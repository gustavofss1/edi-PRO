package com.edipro.videoeditor.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object EdiColors {
    val BgCanvas = Color(0xFF0A0A0D)
    val BgSurface = Color(0xFF131318)
    val BgPanel = Color(0xFF1B1B22)
    val BgCard = Color(0xFF23232C)
    val BgTrack = Color(0xFF15151B)
    val BorderSubtle = Color(0xFF2E2E3A)

    val AccentCyan = Color(0xFF00E5FF)
    val AccentCyanDark = Color(0xFF00A8BD)
    val AccentTeal = Color(0xFF1DE9B6)
    val AccentPurple = Color(0xFFB388FF)
    val AccentBlue = Color(0xFF40C4FF)
    val AccentAmber = Color(0xFFFFCA28)
    val AccentRed = Color(0xFFFF5252)

    val TextPrimary = Color(0xFFF4F6FA)
    val TextSecondary = Color(0xFF9EA3B2)
    val TextMuted = Color(0xFF6B7080)
}

private val EdiDarkScheme = darkColorScheme(
    primary = EdiColors.AccentCyan,
    onPrimary = Color(0xFF001F24),
    secondary = EdiColors.AccentTeal,
    onSecondary = Color(0xFF002119),
    tertiary = EdiColors.AccentPurple,
    background = EdiColors.BgCanvas,
    onBackground = EdiColors.TextPrimary,
    surface = EdiColors.BgSurface,
    onSurface = EdiColors.TextPrimary,
    surfaceVariant = EdiColors.BgPanel,
    onSurfaceVariant = EdiColors.TextSecondary,
    error = EdiColors.AccentRed
)

@Composable
fun EdiProTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EdiDarkScheme,
        content = content
    )
}
