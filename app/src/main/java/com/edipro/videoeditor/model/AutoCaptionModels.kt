package com.edipro.videoeditor.model

/**
 * Downloadable Hugging Face Whisper ONNX multilingual models (Apache-2.0, INT8 quantized).
 * Both models natively support Portuguese (BR), English, Spanish, French, and 90+ languages offline.
 */
enum class WhisperModelVariant(
    val label: String,
    val shortLabel: String,
    val repo: String,
    val folderName: String,
    val encoderUrl: String,
    val decoderUrl: String,
    val vocabUrl: String,
    val expectedTotalMb: Float,
    val minEncoderBytes: Long,
    val minDecoderBytes: Long
) {
    WHISPER_TINY_INT8(
        label = "Whisper Tiny INT8 (Rápido • 39 MB)",
        shortLabel = "Tiny Rápido (39 MB)",
        repo = "onnx-community/whisper-tiny",
        folderName = "whisper_tiny_int8",
        encoderUrl = "https://huggingface.co/onnx-community/whisper-tiny/resolve/main/onnx/encoder_model_quantized.onnx?download=true",
        decoderUrl = "https://huggingface.co/onnx-community/whisper-tiny/resolve/main/onnx/decoder_model_quantized.onnx?download=true",
        vocabUrl = "https://huggingface.co/onnx-community/whisper-tiny/resolve/main/vocab.json?download=true",
        expectedTotalMb = 39.7f,
        minEncoderBytes = 7L * 1024L * 1024L,
        minDecoderBytes = 20L * 1024L * 1024L
    ),
    WHISPER_BASE_INT8(
        label = "Whisper Base INT8 (Precisão PT-BR • 74 MB)",
        shortLabel = "Base Precisão (74 MB)",
        repo = "onnx-community/whisper-base",
        folderName = "whisper_base_int8",
        encoderUrl = "https://huggingface.co/onnx-community/whisper-base/resolve/main/onnx/encoder_model_quantized.onnx?download=true",
        decoderUrl = "https://huggingface.co/onnx-community/whisper-base/resolve/main/onnx/decoder_model_quantized.onnx?download=true",
        vocabUrl = "https://huggingface.co/onnx-community/whisper-base/resolve/main/vocab.json?download=true",
        expectedTotalMb = 74.0f,
        minEncoderBytes = 16L * 1024L * 1024L,
        minDecoderBytes = 38L * 1024L * 1024L
    )
}

enum class CaptionLanguage(
    val label: String,
    val tokenId: Int? // null = auto-detect via Whisper first decoder step
) {
    PORTUGUESE("Português", 50267),
    ENGLISH("Inglês", 50259),
    SPANISH("Espanhol", 50262),
    FRENCH("Francês", 50265),
    AUTO("Auto", null)
}

/**
 * CapCut-style viral caption visual presets mapped directly onto EdiPRO's TextStyleConfig
 * (bundled Google Fonts, crisp outlines, drop shadows, and background pills).
 */
enum class CaptionStylePreset(
    val label: String,
    val fontId: String,
    val textColorArgb: Long,
    val strokeColorArgb: Long,
    val strokeWidthDp: Float,
    val backgroundColorArgb: Long,
    val fontSizeSp: Float,
    val isBold: Boolean,
    val shadowEnabled: Boolean,
    val defaultOffsetY: Float,
    val defaultUppercase: Boolean
) {
    VIRAL_REELS(
        label = "Reels Bold",
        fontId = "montserrat",
        textColorArgb = 0xFFFFFFFFL,
        strokeColorArgb = 0xFF000000L,
        strokeWidthDp = 4.2f,
        backgroundColorArgb = 0x00000000L,
        fontSizeSp = 30f,
        isBold = true,
        shadowEnabled = true,
        defaultOffsetY = 0.56f,
        defaultUppercase = true
    ),
    YELLOW_IMPACT(
        label = "Amarelo Viral",
        fontId = "anton",
        textColorArgb = 0xFFFFD800L,
        strokeColorArgb = 0xFF000000L,
        strokeWidthDp = 4.6f,
        backgroundColorArgb = 0x00000000L,
        fontSizeSp = 33f,
        isBold = true,
        shadowEnabled = true,
        defaultOffsetY = 0.54f,
        defaultUppercase = true
    ),
    NEON_CYAN(
        label = "Neon Ciano",
        fontId = "bebas_neue",
        textColorArgb = 0xFF00F0FFL,
        strokeColorArgb = 0xFF1A0838L,
        strokeWidthDp = 4.0f,
        backgroundColorArgb = 0x00000000L,
        fontSizeSp = 35f,
        isBold = true,
        shadowEnabled = true,
        defaultOffsetY = 0.56f,
        defaultUppercase = true
    ),
    PODCAST_PILL(
        label = "Podcast Box",
        fontId = "poppins",
        textColorArgb = 0xFFFFFFFFL,
        strokeColorArgb = 0x00000000L,
        strokeWidthDp = 0f,
        backgroundColorArgb = 0xD96C2BFFL,
        fontSizeSp = 26f,
        isBold = true,
        shadowEnabled = false,
        defaultOffsetY = 0.62f,
        defaultUppercase = false
    ),
    CINEMA_CLASSIC(
        label = "Cinema",
        fontId = "inter",
        textColorArgb = 0xFFF4F6FAL,
        strokeColorArgb = 0x00000000L,
        strokeWidthDp = 0f,
        backgroundColorArgb = 0xA8000000L,
        fontSizeSp = 24f,
        isBold = false,
        shadowEnabled = true,
        defaultOffsetY = 0.72f,
        defaultUppercase = false
    ),
    CLEAN_MINIMAL(
        label = "Limpo",
        fontId = "dm_sans",
        textColorArgb = 0xFFFFFFFFL,
        strokeColorArgb = 0xAA000000L,
        strokeWidthDp = 2.0f,
        backgroundColorArgb = 0x00000000L,
        fontSizeSp = 27f,
        isBold = true,
        shadowEnabled = true,
        defaultOffsetY = 0.60f,
        defaultUppercase = false
    );

    fun toTextStyle(text: String, forceUppercase: Boolean): TextStyleConfig {
        val display = if (forceUppercase) text.uppercase() else text
        return TextStyleConfig(
            text = display,
            fontId = fontId,
            fontSizeSp = fontSizeSp,
            textColorArgb = textColorArgb,
            backgroundColorArgb = backgroundColorArgb,
            strokeColorArgb = strokeColorArgb,
            strokeWidthDp = strokeWidthDp,
            shadowEnabled = shadowEnabled,
            alignment = TextAlignOption.CENTER,
            isBold = isBold,
            isItalic = false,
            letterSpacingSp = if (fontId == "bebas_neue") 1.2f else 0.2f
        )
    }
}

/**
 * Single timestamped speech caption segment in timeline milliseconds (relative to clip start).
 */
data class CaptionSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class AutoCaptionUiState(
    val selectedVariant: WhisperModelVariant = WhisperModelVariant.WHISPER_TINY_INT8,
    val tinyStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val baseStatus: AiModelStatus = AiModelStatus.NotDownloaded,
    val language: CaptionLanguage = CaptionLanguage.PORTUGUESE,
    val stylePreset: CaptionStylePreset = CaptionStylePreset.VIRAL_REELS,
    val maxWordsPerCaption: Int = 4,
    val uppercase: Boolean = true,
    val isTranscribing: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val lastError: String? = null,
    val lastGeneratedCount: Int = 0
) {
    fun statusFor(variant: WhisperModelVariant): AiModelStatus = when (variant) {
        WhisperModelVariant.WHISPER_TINY_INT8 -> tinyStatus
        WhisperModelVariant.WHISPER_BASE_INT8 -> baseStatus
    }

    fun currentModelStatus(): AiModelStatus = statusFor(selectedVariant)
}
