package com.edipro.desktop.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import com.edipro.desktop.state.DesktopToolTab

/**
 * The tool rail shows eight categories instead of 25 loose tools.
 * Each category keeps its tools as sub-tabs at the top of the inspector. The offline AI
 * engines live together under "IA" so they read as one feature, and the effects that
 * add something to the scene (particles, 3D light) share "Efeitos especiais".
 *
 * Every [DesktopToolTab] belongs to exactly one category ([of] relies on it).
 *
 * @property railLabel the label shown in the narrow rail; it may break into two lines.
 */
enum class StudioToolCategory(
    val label: String,
    val icon: ImageVector,
    val tools: List<DesktopToolTab>,
    val railLabel: String = label
) {
    MEDIA("Mídia", Icons.Default.PermMedia, listOf(DesktopToolTab.MEDIA)),
    EDIT(
        "Editar", Icons.Default.ContentCut,
        listOf(DesktopToolTab.EDIT, DesktopToolTab.TRANSFORM, DesktopToolTab.SPEED, DesktopToolTab.CANVAS_BG)
    ),
    TEXT("Texto", Icons.Default.Title, listOf(DesktopToolTab.TEXT, DesktopToolTab.ANIMATION)),
    EFFECTS(
        "Efeitos", Icons.Default.AutoAwesomeMotion,
        listOf(DesktopToolTab.TRANSITION, DesktopToolTab.EFFECTS, DesktopToolTab.MASK, DesktopToolTab.BLEND, DesktopToolTab.CHROMA_KEY)
    ),
    VFX(
        "Efeitos especiais", Icons.Default.Flare,
        listOf(DesktopToolTab.PARTICLES, DesktopToolTab.RELIGHT),
        railLabel = "Efeitos\nespeciais"
    ),
    COLOR("Cor", Icons.Default.Palette, listOf(DesktopToolTab.COLOR)),
    AUDIO("Áudio", Icons.Default.MusicNote, listOf(DesktopToolTab.VOLUME, DesktopToolTab.VOICE_FX)),
    AI(
        "IA", Icons.Default.AutoAwesome,
        listOf(
            DesktopToolTab.CAPTIONS, DesktopToolTab.VOICE_AI, DesktopToolTab.STEMS, DesktopToolTab.SMART_CUT,
            DesktopToolTab.CUTOUT, DesktopToolTab.ENHANCE, DesktopToolTab.REFRAME, DesktopToolTab.FPS_BOOST
        )
    );

    companion object {
        fun of(tab: DesktopToolTab): StudioToolCategory = entries.first { tab in it.tools }
    }
}

/** Short, plain names for the sub-tabs (the enum labels stay as they are for the rest of the app). */
fun DesktopToolTab.subTabLabel(): String = when (this) {
    DesktopToolTab.EDIT -> "Recortar"
    DesktopToolTab.CANVAS_BG -> "Fundo"
    DesktopToolTab.CHROMA_KEY -> "Chroma"
    DesktopToolTab.VOICE_AI -> "Limpar voz"
    DesktopToolTab.STEMS -> "4 faixas"
    DesktopToolTab.CUTOUT -> "Recortar fundo"
    DesktopToolTab.SMART_CUT -> "Corte inteligente"
    DesktopToolTab.FPS_BOOST -> "FPS"
    else -> label
}
