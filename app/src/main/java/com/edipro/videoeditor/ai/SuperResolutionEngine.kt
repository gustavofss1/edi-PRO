package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.VideoEnhanceData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Downloads and caches verified Hugging Face Super-Resolution ONNX models:
 *  - Real-ESRGAN General x4v3 (4.65 MB, 4x)
 *  - Swin2SR Lightweight x2 (7.70 MB, 2x)
 */
class SuperResModelManager(private val context: Context) {

    private fun modelDir(): File =
        File(context.filesDir, "models/super_res").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: SuperResModelVariant): File = File(modelDir(), variant.fileName)

    fun isModelReady(variant: SuperResModelVariant): Boolean {
        val f = modelFile(variant)
        return f.exists() && f.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: SuperResModelVariant,
        onProgress: (progress: Float, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val target = modelFile(variant)
        if (isModelReady(variant)) {
            onProgress(1f, variant.expectedSizeMb, variant.expectedSizeMb)
            return@withContext Result.success(target)
        }

        val part = File(target.parentFile, "${target.name}.part")
        var conn: HttpURLConnection? = null
        try {
            conn = openFollowingRedirects(variant.downloadUrl)
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Falha HTTP ${conn.responseCode} ao baixar ${variant.shortLabel}.")
            }
            val contentLen = conn.contentLengthLong.takeIf { it > 0L }
                ?: (variant.expectedSizeMb * 1024f * 1024f).toLong()
            val totalMb = contentLen / (1024f * 1024f)

            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastReport = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        copied += read
                        if (copied - lastReport >= 64 * 1024L) {
                            lastReport = copied
                            val p = (copied.toFloat() / contentLen.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(p, copied / (1024f * 1024f), totalMb)
                        }
                    }
                    out.flush()
                }
            }

            if (part.length() < variant.minValidBytes) {
                part.delete()
                throw IllegalStateException("Download incompleto de ${variant.shortLabel}.")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            val finalMb = target.length() / (1024f * 1024f)
            onProgress(1f, finalMb, max(finalMb, totalMb))
            Result.success(target)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            part.delete()
            throw ce
        } catch (t: Throwable) {
            part.delete()
            Result.failure(IllegalStateException(t.message ?: "Erro ao baixar ${variant.shortLabel}."))
        } finally {
            conn?.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var url = initialUrl
        repeat(8) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "EdiPRO-Android/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                url = URL(URL(url), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Muitos redirecionamentos ao baixar modelo de Super-Resolução.")
    }
}

/**
 * On-device Hugging Face Super-Resolution Engine (Real-ESRGAN General x4v3 & Swin2SR Lightweight x2)
 * with feathered tiled stitching (zero seams, S23-safe low RAM) + Color Studio bitmap renderer.
 */
class SuperResolutionEngine(
    private val context: Context,
    private val modelManager: SuperResModelManager
) {
    suspend fun upscalePhoto(
        sourceUri: Uri,
        variant: SuperResModelVariant,
        existingConfig: VideoEnhanceData?,
        onProgress: (Float, String) -> Unit
    ): Result<VideoEnhanceData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.05f, "Carregando foto original...")
            val rawBmp = decodeUriBitmap(sourceUri)
                ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir a foto para melhorar qualidade."))

            val inputBmp = downscaleIfLarger(rawBmp, variant.maxPhotoInputDim)
            if (inputBmp !== rawBmp) rawBmp.recycle()

            onProgress(0.12f, "Inicializando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSafeSessionOptions()

            val upscaledBmp = ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                upscaleBitmapTiled(
                    ortEnv = ortEnv,
                    session = session,
                    source = inputBmp,
                    variant = variant
                ) { tileProg ->
                    onProgress(0.15f + tileProg * 0.78f, "Reconstruindo detalhes com ${variant.shortLabel} (${(tileProg * 100).roundToInt()}%)...")
                }
            }
            inputBmp.recycle()

            onProgress(0.95f, "Salvando imagem em alta definição...")
            val outDir = File(context.filesDir, "enhanced/${UUID.randomUUID()}").apply { mkdirs() }
            val outFile = File(outDir, "upscaled_photo.webp")
            saveBitmapWebp(upscaledBmp, outFile, quality = 95)
            upscaledBmp.recycle()

            val base = existingConfig ?: VideoEnhanceData()
            val updated = base.copy(
                enabled = true,
                upscaleVariant = variant,
                isVideoSequence = false,
                upscaledImagePath = outFile.absolutePath,
                frameDir = null,
                frameCount = 0
            )
            onProgress(1f, "Foto melhorada com ${variant.shortLabel}!")
            Result.success(updated)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao aplicar Super-Resolução IA na foto."))
        }
    }

    suspend fun upscaleVideo(
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        videoFps: Int,
        variant: SuperResModelVariant,
        existingConfig: VideoEnhanceData?,
        onProgress: (Float, String) -> Unit
    ): Result<VideoEnhanceData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 100L)
        val durMs = safeEnd - safeStart
        val safeFps = videoFps.coerceIn(6, 24)
        val frameCount = ceil((durMs / 1000.0) * safeFps).toInt().coerceIn(1, 720)

        val outDir = File(context.filesDir, "enhanced/${UUID.randomUUID()}").apply { mkdirs() }
        val retriever = MediaMetadataRetriever()
        try {
            onProgress(0.04f, "Preparando vídeo (${frameCount} quadros a ${safeFps} fps)...")
            retriever.setDataSource(context, sourceUri)

            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSafeSessionOptions()

            ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                var savedCount = 0
                for (i in 0 until frameCount) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val tMs = safeStart + ((i * 1000L) / safeFps)
                    val frameRaw = retriever.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: retriever.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: continue

                    val inputBmp = downscaleIfLarger(frameRaw, variant.maxVideoInputDim)
                    if (inputBmp !== frameRaw) frameRaw.recycle()

                    val upscaled = upscaleBitmapTiled(
                        ortEnv = ortEnv,
                        session = session,
                        source = inputBmp,
                        variant = variant,
                        onTileProgress = {}
                    )
                    inputBmp.recycle()

                    val outFile = File(outDir, "sr_${String.format("%05d", i)}.webp")
                    saveBitmapWebp(upscaled, outFile, quality = 90)
                    upscaled.recycle()
                    savedCount++

                    val p = 0.06f + 0.92f * ((i + 1).toFloat() / frameCount.toFloat())
                    onProgress(p, "Upscale ${variant.shortLabel}: quadro ${i + 1}/$frameCount...")
                }

                if (savedCount == 0) {
                    outDir.deleteRecursively()
                    return@withContext Result.failure(IllegalStateException("Não foi possível extrair quadros do vídeo."))
                }
            }

            val base = existingConfig ?: VideoEnhanceData()
            val updated = base.copy(
                enabled = true,
                upscaleVariant = variant,
                isVideoSequence = true,
                upscaledImagePath = null,
                frameDir = outDir.absolutePath,
                frameFps = safeFps,
                frameCount = frameCount,
                sourceTrimStartMs = safeStart
            )
            onProgress(1f, "Vídeo melhorado ($frameCount quadros HD)!")
            Result.success(updated)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            outDir.deleteRecursively()
            throw ce
        } catch (t: Throwable) {
            outDir.deleteRecursively()
            Result.failure(IllegalStateException(t.message ?: "Erro ao melhorar vídeo com Super-Resolução IA."))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun upscaleBitmapTiled(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        source: Bitmap,
        variant: SuperResModelVariant,
        onTileProgress: (Float) -> Unit
    ): Bitmap {
        val w = source.width
        val h = source.height
        val srcArgb = IntArray(w * h)
        source.getPixels(srcArgb, 0, w, 0, 0, w, h)

        val scale = variant.scaleFactor
        val tileSize = variant.tileSize
        val overlap = variant.tileOverlap
        val tiles = EnhanceImageMath.computeTileGrid(w, h, tileSize, overlap)

        val outW = w * scale
        val outH = h * scale
        val outLen = outW * outH
        val accR = FloatArray(outLen)
        val accG = FloatArray(outLen)
        val accB = FloatArray(outLen)
        val accW = FloatArray(outLen)

        val inName = session.inputNames.first()
        val outTileSize = tileSize * scale
        val expectedOutFloats = 3 * outTileSize * outTileSize

        tiles.forEachIndexed { idx, tile ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val nchw = EnhanceImageMath.extractTileToNchw(srcArgb, w, h, tile, tileSize)
            OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(nchw),
                longArrayOf(1L, 3L, tileSize.toLong(), tileSize.toLong())
            ).use { inTensor ->
                session.run(mapOf(inName to inTensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val fb = outTensor.floatBuffer
                    val tileOut = FloatArray(fb.remaining())
                    fb.get(tileOut)
                    if (tileOut.size >= expectedOutFloats) {
                        EnhanceImageMath.accumulateUpscaledTile(
                            tileNchw = tileOut,
                            tile = tile,
                            tileSize = tileSize,
                            scale = scale,
                            overlap = overlap,
                            outW = outW,
                            outH = outH,
                            accR = accR,
                            accG = accG,
                            accB = accB,
                            accW = accW
                        )
                    }
                }
            }
            onTileProgress((idx + 1).toFloat() / tiles.size.toFloat())
        }

        val finalPixels = EnhanceImageMath.finalizeAccumulatedArgb(accR, accG, accB, accW)
        return Bitmap.createBitmap(finalPixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun decodeUriBitmap(uri: Uri): Bitmap? {
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)
        }
    }

    private fun downscaleIfLarger(bmp: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bmp.width, bmp.height)
        if (longest <= maxDim) return bmp
        val ratio = maxDim.toFloat() / longest.toFloat()
        val nw = (bmp.width * ratio).roundToInt().coerceAtLeast(16)
        val nh = (bmp.height * ratio).roundToInt().coerceAtLeast(16)
        return Bitmap.createScaledBitmap(bmp, nw, nh, true)
    }

    private fun saveBitmapWebp(bmp: Bitmap, target: File, quality: Int) {
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        FileOutputStream(target).use { out ->
            bmp.compress(format, quality, out)
            out.flush()
        }
    }

    private fun createSafeSessionOptions(): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
        }
    }

    companion object {
        /**
         * Applies real-time Color Studio grading, sharpening, and vignette onto an Android [Bitmap]
         * for crisp MP4 export and high-precision preview rendering.
         */
        fun renderEnhancedBitmap(sourceBitmap: Bitmap, config: VideoEnhanceData): Bitmap {
            if (!config.hasColorAdjustments()) {
                return sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
            val w = sourceBitmap.width
            val h = sourceBitmap.height
            val pixels = IntArray(w * h)
            sourceBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val graded = EnhanceImageMath.applyColorGradeAndSharpenPixels(pixels, w, h, config)
            return Bitmap.createBitmap(graded, w, h, Bitmap.Config.ARGB_8888)
        }
    }
}
