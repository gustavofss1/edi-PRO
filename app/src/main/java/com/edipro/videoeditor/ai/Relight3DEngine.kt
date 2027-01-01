package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightPreset
import com.edipro.videoeditor.model.RelightTargetZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Downloads and caches Hugging Face Depth Anything V2 Small ONNX models locally for offline 3D Relighting.
 */
class RelightDepthModelManager(private val context: Context) {

    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: RelightDepthModelVariant): File = File(modelsDir, variant.fileName)

    fun isModelReady(variant: RelightDepthModelVariant): Boolean {
        val f = modelFile(variant)
        return f.exists() && f.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: RelightDepthModelVariant,
        onProgress: (progress: Float, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val target = modelFile(variant)
        if (isModelReady(variant)) {
            val mb = target.length() / (1024f * 1024f)
            onProgress(1f, mb, mb)
            return@withContext Result.success(target)
        }

        val partFile = File(modelsDir, "${variant.fileName}.part")
        var conn: HttpURLConnection? = null
        try {
            conn = openFollowingRedirects(variant.downloadUrl)
            if (conn.responseCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("Falha HTTP ${conn.responseCode} ao baixar ${variant.shortLabel}.")
                )
            }
            val expectedBytes = conn.contentLengthLong.takeIf { it > 0L }
                ?: (variant.expectedSizeMb * 1024f * 1024f).toLong()
            val totalMb = expectedBytes / (1024f * 1024f)

            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(partFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastTick = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 120L) {
                            lastTick = now
                            val p = (downloaded.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(p, downloaded / (1024f * 1024f), totalMb)
                        }
                    }
                    out.flush()
                }
            }

            if (partFile.length() < variant.minValidBytes) {
                partFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("Download incompleto (${partFile.length()} bytes).")
                )
            }
            if (target.exists()) target.delete()
            if (!partFile.renameTo(target)) {
                partFile.copyTo(target, overwrite = true)
                partFile.delete()
            }
            val finalMb = target.length() / (1024f * 1024f)
            onProgress(1f, finalMb, finalMb)
            Result.success(target)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            if (partFile.exists()) partFile.delete()
            throw ce
        } catch (t: Throwable) {
            if (partFile.exists()) partFile.delete()
            Result.failure(IllegalStateException(t.message ?: "Erro ao baixar ${variant.shortLabel}."))
        } finally {
            conn?.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var url = initialUrl
        repeat(8) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 90_000
                setRequestProperty("User-Agent", "EdiPRO-Android/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirecionamento inválido do Hugging Face.")
                url = URL(URL(url), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Muitos redirecionamentos ao baixar modelo.")
    }
}

/**
 * Pure Kotlin/JVM Physically-Based 3D Relighting & Depth-Aware Bokeh Renderer.
 *
 * Uses Depth Anything V2 relative inverse-depth maps (higher z = closer to camera) to compute
 * smoothed 3D surface normals (Nx, Ny, Nz) and shade up to 4 simultaneous virtual 3D lights
 * (Point 3D, Spotlight, Directional, Rim/Neon) with foreground/background depth separation
 * and filmic soft-shoulder tone mapping.
 */
/**
 * Android ONNX Engine for 3D Depth Map Extraction (Depth Anything V2 Small) + Live Bitmap Relighting.
 */
class Relight3DEngine(
    private val context: Context,
    private val modelManager: RelightDepthModelManager
) {
    /**
     * Runs Depth Anything V2 ONNX on a single photo and writes a lossless 16-bit depth PNG ([RelightDepthCodec]).
     */
    suspend fun analyzePhotoDepth(
        clipId: String,
        sourceUri: Uri,
        variant: RelightDepthModelVariant,
        existingConfig: RelightData?,
        onProgress: (Float, String) -> Unit
    ): Result<RelightData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.10f, "Carregando foto em sRGB...")
            val rawBmp = decodeUriToBitmap(sourceUri, maxDim = 1080)
                ?: return@withContext Result.failure(IllegalStateException("Não foi possível ler a imagem."))
            val srgbBmp = normalizeToSrgbArgb8888(rawBmp)
            if (srgbBmp !== rawBmp) rawBmp.recycle()

            onProgress(0.28f, "Carregando ${variant.shortLabel} (ONNX)...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSafeSessionOptions()
            val outDir = File(context.cacheDir, "ai_relight/${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }
            runCatching { AndroidRelightDepth.sweepAnalysisCache(outDir.parentFile ?: outDir, setOf(outDir.name)) }
            val depthFile = File(outDir, "depth_00000.png")

            ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                onProgress(0.55f, "Calculando mapa de profundidade 3D...")
                val (rawDepth, dw, dh) = inferRawDepth(ortEnv, session, srgbBmp, maxInferDim = PHOTO_INFER_DIM)
                val depthGrid = Relight3DRenderer.normalizeAndSmoothDepth(rawDepth, dw, dh)
                onProgress(0.85f, "Salvando mapa 3D...")
                AndroidRelightDepth.writeDepthPng(depthGrid, dw, dh, depthFile)
            }
            srgbBmp.recycle()

            val base = existingConfig ?: RelightData(lights = RelightPreset.STUDIO_FACE.createLights())
            onProgress(1.0f, "Mapa 3D pronto! Arraste as luzes no preview.")
            Result.success(
                base.copy(
                    enabled = true,
                    hasAiDepthMap = true,
                    modelVariant = variant,
                    isVideoSequence = false,
                    depthImagePath = depthFile.absolutePath,
                    frameDir = outDir.absolutePath,
                    frameCount = 1,
                    startFrameIndex = 0
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao analisar profundidade 3D da foto."))
        }
    }

    /**
     * Extracts sequential sRGB video frames + Depth Anything V2 3D depth maps so virtual lights
     * can be moved, recolored, keyframed, and exported cleanly at 12 / 20 / 24 / 30 fps.
     */
    suspend fun analyzeVideoDepth(
        clipId: String,
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        variant: RelightDepthModelVariant,
        fps: Int,
        existingConfig: RelightData?,
        onProgress: (Float, String) -> Unit
    ): Result<RelightData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }

        val retriever = MediaMetadataRetriever()
        val seqDir = File(context.cacheDir, "ai_relight/${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }
        runCatching { AndroidRelightDepth.sweepAnalysisCache(seqDir.parentFile ?: seqDir, setOf(seqDir.name)) }
        try {
            retriever.setDataSource(context, sourceUri)
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 250L)
            val durationMs = (safeEnd - safeStart).coerceAtLeast(250L)
            // Cover the whole trimmed clip: long clips get a lower analysis fps instead of losing their end.
            val safeFps = RelightAnalysisPlan.fps(fps, durationMs)
            val totalFrames = RelightAnalysisPlan.frameCount(safeFps, durationMs, VIDEO_HARD_MAX_FRAMES)

            val totalVideoDurMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(safeEnd) ?: safeEnd
            val totalStreamFrames = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toLongOrNull()?.takeIf { it > 0L }
            } else null

            val bitmapParams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
            } else null

            onProgress(0.05f, "Carregando ${variant.shortLabel} (ONNX)...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSafeSessionOptions()

            // Sequential batched decoding cache (prevents Qualcomm B-frame seek & HDR color glitches!)
            val batchSize = 12
            var batchStartIdx = -1
            var batchFrames: List<Bitmap> = emptyList()

            fun clearBatch() {
                batchFrames.forEach { if (!it.isRecycled) it.recycle() }
                batchFrames = emptyList()
                batchStartIdx = -1
            }

            fun decodeSequentialFrame(targetIdx: Int): Bitmap? {
                val timeMs = safeStart + (targetIdx * 1000L) / safeFps
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && totalStreamFrames != null && totalVideoDurMs > 0L) {
                    val streamIdx = ((timeMs.toDouble() / totalVideoDurMs.toDouble()) * (totalStreamFrames - 1L))
                        .roundToInt()
                        .coerceIn(0, (totalStreamFrames - 1L).toInt())
                    if (batchStartIdx >= 0 && streamIdx in batchStartIdx until (batchStartIdx + batchFrames.size)) {
                        val b = batchFrames[streamIdx - batchStartIdx]
                        if (!b.isRecycled) return b.copy(Bitmap.Config.ARGB_8888, false)
                    }
                    clearBatch()
                    val count = min(batchSize, (totalStreamFrames - streamIdx).toInt().coerceAtLeast(1))
                    val fetched = runCatching {
                        if (bitmapParams != null) {
                            retriever.getFramesAtIndex(streamIdx, count, bitmapParams)
                        } else {
                            retriever.getFramesAtIndex(streamIdx, count)
                        }
                    }.getOrNull()
                    if (!fetched.isNullOrEmpty()) {
                        batchStartIdx = streamIdx
                        batchFrames = fetched
                        return fetched[0].copy(Bitmap.Config.ARGB_8888, false)
                    }
                }
                val timeUs = timeMs * 1000L
                return runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && bitmapParams != null) {
                        retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 720, 720, bitmapParams)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && bitmapParams != null) {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, bitmapParams)
                    } else {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    }
                }.getOrNull() ?: runCatching {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull()
            }

            var goodFrames = 0
            var pendingLeadingFailures = 0
            var lastGoodSrcFile: File? = null
            val stabilizer = RelightDepthRangeStabilizer(RelightAnalysisPlan.stabilizerRadius(safeFps))

            fun frameName(prefix: String, index: Int, ext: String) = File(seqDir, "${prefix}_${String.format(Locale.US, "%05d", index)}.$ext")

            fun storeDepth(frames: List<RelightDepthRangeStabilizer.Frame>) {
                for (f in frames) AndroidRelightDepth.writeDepthPng(f.depth01, f.width, f.height, frameName("depth", f.index, "png"))
            }

            try {
                ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                    for (i in 0 until totalFrames) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val p = 0.08f + 0.90f * (i.toFloat() / totalFrames.toFloat())
                        onProgress(p, "Mapeando profundidade 3D (${i + 1}/$totalFrames a ${safeFps} fps)...")

                        val srcFile = frameName("src", i, "jpg")
                        val rawFrame = decodeSequentialFrame(i)
                        if (rawFrame == null) {
                            // Never leave gaps (indices are time): repeat the last good frame, or the first good one
                            // once it arrives.
                            val last = lastGoodSrcFile
                            if (last != null) {
                                last.copyTo(srcFile, overwrite = true)
                                storeDepth(stabilizer.pushRepeat())
                            } else {
                                pendingLeadingFailures++
                            }
                            continue
                        }

                        val scaled = downscaleIfNeeded(rawFrame, maxDim = 720)
                        if (scaled !== rawFrame) rawFrame.recycle()
                        val srgbFrame = normalizeToSrgbArgb8888(scaled)
                        if (srgbFrame !== scaled) scaled.recycle()

                        FileOutputStream(srcFile).use { fos ->
                            srgbFrame.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                        }

                        val (rawDepth, dw, dh) = inferRawDepth(ortEnv, session, srgbFrame, maxInferDim = VIDEO_INFER_DIM)
                        srgbFrame.recycle()
                        for (k in i - pendingLeadingFailures until i) {
                            srcFile.copyTo(frameName("src", k, "jpg"), overwrite = true)
                        }
                        repeat(pendingLeadingFailures + 1) { storeDepth(stabilizer.push(rawDepth, dw, dh)) }
                        pendingLeadingFailures = 0
                        lastGoodSrcFile = srcFile
                        goodFrames++
                    }
                    if (goodFrames > 0) storeDepth(stabilizer.finish())
                }
            } finally {
                clearBatch()
            }

            if (goodFrames <= 0) {
                return@withContext Result.failure(IllegalStateException("Não foi possível extrair quadros do vídeo."))
            }
            val writtenFrames = stabilizer.pushedCount

            val base = existingConfig ?: RelightData(lights = RelightPreset.STUDIO_FACE.createLights())
            onProgress(1.0f, "Profundidade 3D pronta ($writtenFrames quadros a ${safeFps} fps)!")
            Result.success(
                base.copy(
                    enabled = true,
                    hasAiDepthMap = true,
                    modelVariant = variant,
                    isVideoSequence = true,
                    depthImagePath = null,
                    frameDir = seqDir.absolutePath,
                    frameFps = safeFps,
                    frameCount = writtenFrames,
                    startFrameIndex = 0,
                    sourceTrimStartMs = safeStart
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { seqDir.deleteRecursively() }
            throw ce
        } catch (t: Throwable) {
            runCatching { seqDir.deleteRecursively() }
            Result.failure(IllegalStateException(t.message ?: "Erro ao analisar profundidade 3D do vídeo."))
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Runs the depth model on [srgbBitmap] (long side [maxInferDim], multiple of 14); returns the raw output. */
    private fun inferRawDepth(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        srgbBitmap: Bitmap,
        maxInferDim: Int
    ): Triple<FloatArray, Int, Int> {
        val (inW, inH) = Relight3DRenderer.computeDepthInferenceSize(srgbBitmap.width, srgbBitmap.height, maxInferDim)
        val resized = if (srgbBitmap.width == inW && srgbBitmap.height == inH) {
            srgbBitmap
        } else {
            Bitmap.createScaledBitmap(srgbBitmap, inW, inH, true)
        }
        val pixels = IntArray(inW * inH)
        resized.getPixels(pixels, 0, inW, 0, 0, inW, inH)
        if (resized !== srgbBitmap) resized.recycle()

        val nchw = Relight3DRenderer.preprocessRgbToImageNetNchw(pixels, inW, inH)
        val inputName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(nchw),
            longArrayOf(1L, 3L, inH.toLong(), inW.toLong())
        )
        tensor.use { inp ->
            session.run(mapOf(inputName to inp)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val shape = outTensor.info.shape
                val outH = if (shape.size >= 3) shape[shape.size - 2].toInt() else inH
                val outW = if (shape.size >= 2) shape[shape.size - 1].toInt() else inW
                val fb = outTensor.floatBuffer
                val rawDepth = FloatArray(fb.remaining())
                fb.get(rawDepth)
                if (rawDepth.size < outW * outH) throw IllegalStateException("Saída inesperada do modelo de profundidade.")
                return Triple(rawDepth, outW, outH)
            }
        }
    }

    private fun decodeUriToBitmap(uri: Uri, maxDim: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            val scaled = downscaleIfNeeded(raw, maxDim)
            if (scaled !== raw) raw.recycle()
            scaled
        }.getOrNull()
    }

    private fun downscaleIfNeeded(bmp: Bitmap, maxDim: Int): Bitmap {
        val m = max(bmp.width, bmp.height)
        if (m <= maxDim) return bmp
        val scale = maxDim.toFloat() / m.toFloat()
        val nw = (bmp.width * scale).roundToInt().coerceAtLeast(16)
        val nh = (bmp.height * scale).roundToInt().coerceAtLeast(16)
        return Bitmap.createScaledBitmap(bmp, nw, nh, true)
    }

    private fun normalizeToSrgbArgb8888(src: Bitmap): Bitmap {
        val needsConvert = src.config != Bitmap.Config.ARGB_8888 ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.colorSpace != null && src.colorSpace != ColorSpace.get(ColorSpace.Named.SRGB))
        if (!needsConvert) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun createSafeSessionOptions(): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
        }
    }

    companion object {
        /** Inference size (long side): photos get full detail, video frames a phone-friendly size. */
        const val PHOTO_INFER_DIM = 518
        const val VIDEO_INFER_DIM = 392

        /** Safety cap of analysed video frames (2.5 min at 12 fps). */
        const val VIDEO_HARD_MAX_FRAMES = 1800

        /**
         * Renders a single relit [Bitmap] given a source RGB [Bitmap] and optional saved depth PNG path.
         * Used identically by BOTH live PreviewViewport and full-res VideoExportEngine!
         *
         * [depthRequest] (frame pair + orientation of the picture) takes precedence over [depthPngPath]. Depth fields
         * are cached, so repainting the same frame is cheap, and the lighting runs in parallel bands.
         */
        fun renderRelitBitmap(
            sourceBitmap: Bitmap,
            depthPngPath: String?,
            config: RelightData,
            localOutputTimeMs: Long,
            depthRequest: RelightDepthRequest? = null
        ): Bitmap {
            val w = sourceBitmap.width.coerceAtLeast(1)
            val h = sourceBitmap.height.coerceAtLeast(1)
            val srcPixels = IntArray(w * h)
            sourceBitmap.getPixels(srcPixels, 0, w, 0, 0, w, h)

            val request = depthRequest ?: depthPngPath?.takeIf { it.isNotBlank() }?.let { RelightDepthRequest(pathA = it) }
            val field = AndroidRelightDepth.preparedField(
                request = request,
                guidePixels = srcPixels,
                width = w,
                height = h,
                reliefStrength = config.reliefStrength
            )
            val litPixels = AndroidRelightDepth.relightParallel(
                srcPixels = srcPixels,
                width = w,
                height = h,
                field = field,
                config = config,
                localOutputTimeMs = localOutputTimeMs
            )
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.setPixels(litPixels, 0, w, 0, 0, w, h)
            return out
        }
    }
}
