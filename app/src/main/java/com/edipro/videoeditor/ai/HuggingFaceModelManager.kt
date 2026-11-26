package com.edipro.videoeditor.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Manages downloading and local offline caching of the Hugging Face
 * MossFormer2_SE_48K INT8 ONNX model (Alibaba ClearerVoice-Studio, Apache-2.0).
 */
class HuggingFaceModelManager(private val context: Context) {

    companion object {
        const val MODEL_DISPLAY_NAME = "MossFormer2-SE-48K (Hugging Face)"
        const val MODEL_REPO = "ipsilondev/MossFormer2-SE-48K-ONNX"
        const val MODEL_URL =
            "https://huggingface.co/ipsilondev/MossFormer2-SE-48K-ONNX/resolve/main/model.onnx?download=true"
        private const val MODEL_FILE_NAME = "mossformer2_se_48k_int8.onnx"
        private const val MIN_VALID_BYTES = 50L * 1024L * 1024L // ~94.3 MB expected
    }

    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    val modelFile: File
        get() = File(modelsDir, MODEL_FILE_NAME)

    fun isModelReady(): Boolean {
        val file = modelFile
        return file.exists() && file.length() >= MIN_VALID_BYTES
    }

    fun getModelSizeMb(): Float {
        val file = modelFile
        return if (file.exists()) file.length() / (1024f * 1024f) else 94.3f
    }

    fun deleteModel(): Boolean {
        val partFile = File(modelsDir, "$MODEL_FILE_NAME.part")
        if (partFile.exists()) partFile.delete()
        return if (modelFile.exists()) modelFile.delete() else true
    }

    /**
     * Downloads the ONNX model from Hugging Face with streaming progress reporting.
     * Follows redirects automatically and commits atomically via a `.part` temp file.
     */
    suspend fun downloadModel(
        onProgress: (progress: Float, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (isModelReady()) {
            val mb = getModelSizeMb()
            onProgress(1f, mb, mb)
            return@withContext Result.success(modelFile)
        }

        val partFile = File(modelsDir, "$MODEL_FILE_NAME.part")
        var connection: HttpURLConnection? = null
        try {
            connection = openConnectionFollowingRedirects(MODEL_URL)
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("Falha HTTP $responseCode ao baixar modelo do Hugging Face.")
                )
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0L } ?: (94_300_000L)
            val totalMb = totalBytes / (1024f * 1024f)

            connection.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastReportTime = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastReportTime >= 120L) {
                            lastReportTime = now
                            val pct = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(pct, downloaded / (1024f * 1024f), totalMb)
                        }
                    }
                    output.flush()
                }
            }

            if (partFile.length() < MIN_VALID_BYTES) {
                partFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("Arquivo baixado incompleto (${partFile.length()} bytes).")
                )
            }

            if (modelFile.exists()) modelFile.delete()
            if (!partFile.renameTo(modelFile)) {
                partFile.copyTo(modelFile, overwrite = true)
                partFile.delete()
            }

            val finalMb = modelFile.length() / (1024f * 1024f)
            onProgress(1f, finalMb, finalMb)
            Result.success(modelFile)
        } catch (e: Exception) {
            if (partFile.exists()) partFile.delete()
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun openConnectionFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(8) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "EdiPRO-Android/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirecionamento inválido do Hugging Face.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Excesso de redirecionamentos ao baixar modelo.")
    }
}
