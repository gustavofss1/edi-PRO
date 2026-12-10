package com.edipro.videoeditor.model

enum class AiDownloadPackTier(
    val title: String,
    val subtitle: String
) {
    LIGHT(
        title = "IAs Leves (Rápidas)",
        subtitle = "8 modelos leves e rápidos — ideal para celular e uso ágil (~171 MB)"
    ),
    HEAVY(
        title = "IAs Pesadas (Máxima Qualidade)",
        subtitle = "8 modelos de alta precisão + Voz IA (~398 MB)"
    ),
    ALL(
        title = "Todas as IAs (Leves + Pesadas)",
        subtitle = "Baixa todos os 16 modelos offline de uma vez (~569 MB)"
    )
}

data class BulkAiDownloadState(
    val isDownloading: Boolean = false,
    val activeTier: AiDownloadPackTier? = null,
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val currentModelName: String = "",
    val currentModelProgress: Float = 0f,
    val overallProgress: Float = 0f,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val readyLightCount: Int = 0,
    val totalLightCount: Int = 8,
    val readyHeavyCount: Int = 0,
    val totalHeavyCount: Int = 8,
    val statusMessage: String = "",
    val errorMessage: String? = null
) {
    val readyAllCount: Int get() = readyLightCount + readyHeavyCount
    val totalAllCount: Int get() = totalLightCount + totalHeavyCount
}
