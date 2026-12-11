package com.edipro.videoeditor.model

/**
 * Camera input encoding of a clip. LOG and HDR profiles carry a flat, wide-gamut signal that has
 * to be converted to Rec.709 before it looks right on a normal screen or in an SDR export.
 */
enum class LogProfile(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    REC709("Normal (Rec.709)", "709", "Vídeo comum, sem conversão"),
    APPLE_LOG("Apple Log", "A-LOG", "iPhone 15 Pro / 16 Pro / 17 Pro gravando em ProRes Log"),
    HLG("HLG (HDR iPhone)", "HLG", "Vídeo HDR Dolby Vision/HLG padrão do iPhone"),
    SLOG3("Sony S-Log3", "S-LOG3", "Câmeras Sony em S-Log3 / S-Gamut3.Cine"),
    GENERIC_LOG("LOG genérico", "LOG", "Outras câmeras LOG (D-Log, V-Log, F-Log…) — ideal com LUT da marca");

    val isLog: Boolean get() = this != REC709
}

/**
 * Per-clip color management: input profile (LOG/HDR → Rec.709 conversion) plus an optional
 * user `.cube` LUT blended at [lutIntensity].
 *
 * Pipeline order: source → [inputProfile] technical conversion (only when [builtInConversion]) →
 * exposure → LUT → (existing Color Studio grade).
 * When [builtInConversion] is false a LOG clip goes to the LUT untouched, which is what a
 * camera-maker technical LUT (e.g. Apple's "Apple Log to Rec-709" .cube) expects.
 */
data class ColorManagementConfig(
    val inputProfile: LogProfile = LogProfile.REC709,
    val autoDetected: Boolean = false,
    val builtInConversion: Boolean = true,
    val exposureStops: Float = 0f,   // -2.0 .. +2.0, scene-linear, only with the built-in conversion
    val lutPath: String? = null,
    val lutName: String? = null,
    val lutIntensity: Float = 1f     // 0.0 .. 1.0
) {
    val hasLut: Boolean get() = !lutPath.isNullOrBlank() && lutIntensity > 0.005f

    val convertsInput: Boolean get() = inputProfile.isLog && builtInConversion

    fun isActive(): Boolean = convertsInput || hasLut

    companion object {
        val DEFAULT = ColorManagementConfig()
    }
}
