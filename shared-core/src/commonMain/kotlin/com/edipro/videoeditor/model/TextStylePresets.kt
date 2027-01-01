package com.edipro.videoeditor.model

/**
 * One-click "Estilos prontos" for text overlays. Every preset only uses fonts bundled in
 * [com.edipro.videoeditor.fonts.SharedFontRegistry]; applying one keeps the user's text.
 */
data class TextStylePreset(
    val id: String,
    val label: String,
    val style: TextStyleConfig
)

object TextStylePresets {

    val all: List<TextStylePreset> = listOf(
        TextStylePreset(
            id = "legenda_youtube",
            label = "Legenda YouTube",
            style = TextStyleConfig(
                fontId = "roboto",
                textColorArgb = 0xFFFFFFFFL,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                backgroundColorArgb = 0xCC0A0A0AL,
                fontSizeSp = 22f,
                letterSpacingSp = 0.2f,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            id = "neon_rosa",
            label = "Neon Rosa",
            style = TextStyleConfig(
                fontId = "righteous",
                textColorArgb = 0xFFFFE8F8L,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                fontSizeSp = 34f,
                letterSpacingSp = 1f,
                shadowEnabled = false,
                glowColorArgb = 0xFFFF2BD6L
            )
        ),
        TextStylePreset(
            id = "neon_ciano",
            label = "Neon Ciano",
            style = TextStyleConfig(
                fontId = "orbitron",
                textColorArgb = 0xFFE9FDFFL,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                fontSizeSp = 30f,
                letterSpacingSp = 1.5f,
                isBold = true,
                shadowEnabled = false,
                glowColorArgb = 0xFF00D9FFL
            )
        ),
        TextStylePreset(
            id = "contorno_grosso",
            label = "Contorno Grosso",
            style = TextStyleConfig(
                fontId = "anton",
                textColorArgb = 0xFFFFFFFFL,
                strokeColorArgb = 0xFF000000L,
                strokeWidthDp = 7f,
                fontSizeSp = 40f,
                letterSpacingSp = 0.5f,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            id = "titulo_cinema",
            label = "Título Cinema",
            style = TextStyleConfig(
                fontId = "cinzel",
                textColorArgb = 0xFFF3E4C6L,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                fontSizeSp = 34f,
                letterSpacingSp = 3f,
                isBold = true,
                shadowEnabled = true
            )
        ),
        TextStylePreset(
            id = "maquina_escrever",
            label = "Máq. de Escrever",
            style = TextStyleConfig(
                fontId = "special_elite",
                textColorArgb = 0xFF1E1B18L,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                backgroundColorArgb = 0xFFF3EAD7L,
                fontSizeSp = 24f,
                letterSpacingSp = 0.5f,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            id = "destaque_amarelo",
            label = "Destaque Amarelo",
            style = TextStyleConfig(
                fontId = "montserrat",
                textColorArgb = 0xFF111111L,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                backgroundColorArgb = 0xFFFFE14DL,
                fontSizeSp = 28f,
                letterSpacingSp = 0.3f,
                isBold = true,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            id = "vintage",
            label = "Vintage",
            style = TextStyleConfig(
                fontId = "abril_fatface",
                textColorArgb = 0xFFF2C14EL,
                strokeColorArgb = 0xFF5A2E0EL,
                strokeWidthDp = 3f,
                fontSizeSp = 36f,
                letterSpacingSp = 0.5f,
                shadowEnabled = true
            )
        ),
        TextStylePreset(
            id = "minimal",
            label = "Minimal",
            style = TextStyleConfig(
                fontId = "inter",
                textColorArgb = 0xFFFFFFFFL,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                fontSizeSp = 24f,
                letterSpacingSp = 1f,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            id = "gamer",
            label = "Gamer",
            style = TextStyleConfig(
                fontId = "press_start_2p",
                textColorArgb = 0xFF8CFF5AL,
                strokeColorArgb = 0xFF07120AL,
                strokeWidthDp = 3.5f,
                fontSizeSp = 20f,
                letterSpacingSp = 0.5f,
                shadowEnabled = false,
                glowColorArgb = 0x9936FF1FL
            )
        ),
        TextStylePreset(
            id = "elegante",
            label = "Elegante",
            style = TextStyleConfig(
                fontId = "great_vibes",
                textColorArgb = 0xFFFFFFFFL,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                fontSizeSp = 42f,
                letterSpacingSp = 0.2f,
                shadowEnabled = true
            )
        ),
        TextStylePreset(
            id = "quadrinhos",
            label = "Quadrinhos",
            style = TextStyleConfig(
                fontId = "bangers",
                textColorArgb = 0xFFFFE600L,
                strokeColorArgb = 0xFF000000L,
                strokeWidthDp = 5f,
                fontSizeSp = 40f,
                letterSpacingSp = 1f,
                shadowEnabled = true
            )
        ),
        TextStylePreset(
            id = "plantao",
            label = "Plantão",
            style = TextStyleConfig(
                fontId = "oswald",
                textColorArgb = 0xFFFFFFFFL,
                strokeColorArgb = 0x00000000L,
                strokeWidthDp = 0f,
                backgroundColorArgb = 0xFFD7263DL,
                fontSizeSp = 26f,
                letterSpacingSp = 1f,
                isBold = true,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            id = "manuscrito",
            label = "Manuscrito",
            style = TextStyleConfig(
                fontId = "permanent_marker",
                textColorArgb = 0xFFFFFFFFL,
                strokeColorArgb = 0xFF1B1B1BL,
                strokeWidthDp = 2f,
                fontSizeSp = 32f,
                letterSpacingSp = 0.3f,
                shadowEnabled = true
            )
        )
    )

    private val byId: Map<String, TextStylePreset> = all.associateBy { it.id }

    fun findById(id: String): TextStylePreset? = byId[id]

    /** Returns the preset look with the user's current text (and nothing else) preserved. */
    fun applyTo(preset: TextStylePreset, current: TextStyleConfig): TextStyleConfig =
        preset.style.copy(text = current.text)

    /** True when [style] looks exactly like [preset] (ignoring the text itself). */
    fun matches(preset: TextStylePreset, style: TextStyleConfig): Boolean =
        preset.style.copy(text = style.text) == style
}
