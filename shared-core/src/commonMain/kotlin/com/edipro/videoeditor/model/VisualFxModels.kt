package com.edipro.videoeditor.model

import kotlin.math.roundToInt

enum class VideoEffectCategory(val label: String) {
    RETRO_GLITCH("Glitch & Retrô"),
    LENS_BLUR("Lente & Foco"),
    MOTION_STYLE("Movimento & Estilo"),
    COLOR_STYLE("Cor & Estilo"),
    DISTORTION("Distorção"),
    ARTISTIC("Artístico"),
    LIGHT_PARTICLES("Luz & Partículas")
}

enum class VideoEffectType(
    val label: String,
    val category: VideoEffectCategory,
    val isTimeVarying: Boolean = false
) {
    NONE("Nenhum", VideoEffectCategory.RETRO_GLITCH, false),
    GLITCH_RGB("Glitch RGB", VideoEffectCategory.RETRO_GLITCH, true),
    VHS_RETRO("VHS Retrô", VideoEffectCategory.RETRO_GLITCH, true),
    CHROMATIC("Aberração RGB", VideoEffectCategory.RETRO_GLITCH, false),
    FILM_GRAIN("Cinema 35mm", VideoEffectCategory.RETRO_GLITCH, true),
    SOFT_BLUR("Desfoque Suave", VideoEffectCategory.LENS_BLUR, false),
    RADIAL_FOCUS("Foco Radial", VideoEffectCategory.LENS_BLUR, false),
    MOSAIC_CENSOR("Mosaico / Censura", VideoEffectCategory.LENS_BLUR, false),
    HALATION_GLOW("Brilho Sonho", VideoEffectCategory.LENS_BLUR, false),
    CAMERA_SHAKE("Tremor Câmera", VideoEffectCategory.MOTION_STYLE, true),
    NEON_EDGE("Borda Neon", VideoEffectCategory.MOTION_STYLE, false),
    FLASH_STROBE("Flash / Batida", VideoEffectCategory.MOTION_STYLE, true),
    SPLIT_MIRROR("Espelho / 2×2", VideoEffectCategory.MOTION_STYLE, false),
    NOIR_BW("Noir P&B", VideoEffectCategory.COLOR_STYLE, false),
    SEPIA_VINTAGE("Sépia Antigo", VideoEffectCategory.COLOR_STYLE, false),
    DUOTONE("Duotone", VideoEffectCategory.COLOR_STYLE, false),
    POP_ART("Pop Art", VideoEffectCategory.COLOR_STYLE, false),
    NEGATIVE("Negativo", VideoEffectCategory.COLOR_STYLE, false),
    THERMAL_VISION("Visão Térmica", VideoEffectCategory.COLOR_STYLE, false),
    NIGHT_VISION("Visão Noturna", VideoEffectCategory.COLOR_STYLE, true),
    FISHEYE("Olho de Peixe", VideoEffectCategory.DISTORTION, false),
    SWIRL("Redemoinho", VideoEffectCategory.DISTORTION, true),
    WAVE_RIPPLE("Onda", VideoEffectCategory.DISTORTION, true),
    KALEIDOSCOPE("Caleidoscópio", VideoEffectCategory.DISTORTION, true),
    ZOOM_BLUR("Desfoque de Zoom", VideoEffectCategory.DISTORTION, false),
    MOTION_BLUR("Desfoque de Movimento", VideoEffectCategory.DISTORTION, false),
    PENCIL_SKETCH("Desenho a Lápis", VideoEffectCategory.ARTISTIC, false),
    COMIC_HALFTONE("Quadrinhos", VideoEffectCategory.ARTISTIC, false),
    EMBOSS_RELIEF("Relevo", VideoEffectCategory.ARTISTIC, false),
    PIXEL_ART("Pixel Art 8-bit", VideoEffectCategory.ARTISTIC, false),
    LIGHT_LEAK("Vazamento de Luz", VideoEffectCategory.LIGHT_PARTICLES, true),
    RAIN("Chuva", VideoEffectCategory.LIGHT_PARTICLES, true),
    SNOW("Neve", VideoEffectCategory.LIGHT_PARTICLES, true),
    BOKEH_LIGHTS("Bokeh de Luzes", VideoEffectCategory.LIGHT_PARTICLES, true),
    CRT_SCREEN("Tela CRT", VideoEffectCategory.RETRO_GLITCH, true),
    TILT_SHIFT("Miniatura Tilt-Shift", VideoEffectCategory.LENS_BLUR, false)
}

data class VideoEffectConfig(
    val type: VideoEffectType = VideoEffectType.NONE,
    val intensity: Float = 0.65f,
    val speed: Float = 1.0f
) {
    fun isActive(): Boolean = type != VideoEffectType.NONE && intensity > 0.005f

    fun visualSignature(timeBucketMs: Long): String {
        if (!isActive()) return "fx=NONE"
        val i = (intensity.coerceIn(0f, 1f) * 100f).roundToInt()
        val s = (speed.coerceIn(0.25f, 3.0f) * 100f).roundToInt()
        val tPart = if (type.isTimeVarying) "@$timeBucketMs" else ""
        return "fx=${type.name}:$i:$s$tPart"
    }
}

enum class MaskShapeType(val label: String) {
    NONE("Sem Máscara"),
    SPLIT("Divisão"),
    CIRCLE("Círculo"),
    RECTANGLE("Retângulo"),
    MIRROR("Faixa / Cinema"),
    HEART("Coração"),
    STAR("Estrela")
}

data class MaskConfig(
    val shape: MaskShapeType = MaskShapeType.NONE,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val scaleX: Float = 0.65f,
    val scaleY: Float = 0.65f,
    val rotationDeg: Float = 0f,
    val feather: Float = 0.06f,
    val cornerRadius: Float = 0.12f,
    val invert: Boolean = false
) {
    fun isActive(): Boolean = shape != MaskShapeType.NONE

    fun visualSignature(): String {
        if (!isActive()) return "mask=NONE"
        return buildString {
            append("mask=").append(shape.name)
            append(':').append((centerX * 100f).roundToInt())
            append(':').append((centerY * 100f).roundToInt())
            append(':').append((scaleX * 100f).roundToInt())
            append(':').append((scaleY * 100f).roundToInt())
            append(':').append(rotationDeg.roundToInt())
            append(':').append((feather * 100f).roundToInt())
            append(':').append((cornerRadius * 100f).roundToInt())
            append(':').append(if (invert) 1 else 0)
        }
    }
}

enum class BlendModeType(val label: String, val hint: String) {
    NORMAL("Normal", "Padrão"),
    SCREEN("Clarear", "Remove fundo preto"),
    MULTIPLY("Multiplicar", "Remove fundo branco"),
    OVERLAY("Sobrepor", "Contraste cinematográfico"),
    ADD("Adicionar", "Brilho intenso / luz"),
    DARKEN("Escurecer", "Mantém áreas escuras"),
    LIGHTEN("Iluminar", "Mantém áreas claras"),
    SOFT_LIGHT("Luz Suave", "Textura sutil")
}

data class ChromaKeyConfig(
    val enabled: Boolean = false,
    val keyColorArgb: Long = 0xFF00D148L,
    val intensity: Float = 0.32f,
    val smoothness: Float = 0.14f,
    val spillSuppression: Float = 0.45f,
    val shadowProtection: Float = 0.20f
) {
    fun isActive(): Boolean = enabled && intensity > 0.005f

    fun visualSignature(): String {
        if (!isActive()) return "ck=OFF"
        return buildString {
            append("ck=").append(keyColorArgb.toULong().toString(16))
            append(':').append((intensity * 100f).roundToInt())
            append(':').append((smoothness * 100f).roundToInt())
            append(':').append((spillSuppression * 100f).roundToInt())
            append(':').append((shadowProtection * 100f).roundToInt())
        }
    }
}
