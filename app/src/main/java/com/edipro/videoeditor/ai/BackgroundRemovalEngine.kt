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
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.CutoutBackgroundMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Downloads and caches Hugging Face foreground matting ONNX models
 * (BRIA RMBG-1.4 and ZhengPeng7 BiRefNet-Lite) for offline Android execution.
 */
class BgRemovalModelManager(private val context: Context) {

    private val modelsDir: File
        get() = File(context.filesDir, "models/bg_remove").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: BgRemovalModelVariant): File = File(modelsDir, variant.fileName)

    fun isModelReady(variant: BgRemovalModelVariant): Boolean {
        val f = modelFile(variant)
        return f.exists() && f.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: BgRemovalModelVariant,
        onProgress: (progress: Float, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val target = modelFile(variant)
        if (isModelReady(variant)) {
            val mb = target.length() / (1024f * 1024f)
            onProgress(1f, mb, mb)
            return@withContext Result.success(target)
        }

        val partFile = File(modelsDir, "${variant.fileName}.part")
        var connection: HttpURLConnection? = null
        try {
            connection = openFollowingRedirects(variant.downloadUrl)
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("Erro HTTP $code ao baixar ${variant.shortLabel} do Hugging Face.")
                )
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0L }
                ?: (variant.expectedSizeMb * 1024f * 1024f).toLong()
            val totalMb = totalBytes / (1024f * 1024f)

            connection.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 110L) {
                            lastReport = now
                            val p = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(p, downloaded / (1024f * 1024f), totalMb)
                        }
                    }
                    output.flush()
                }
            }

            if (partFile.length() < variant.minValidBytes) {
                partFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("Download de ${variant.shortLabel} incompleto.")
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
        } catch (e: Exception) {
            if (partFile.exists()) partFile.delete()
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        repeat(8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "EdiPRO-Android/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirecionamento inválido.")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Excesso de redirecionamentos.")
    }
}

/**
 * Pure Kotlin image tensor preprocessing, alpha matte postprocessing,
 * bilinear alpha upsampling, and portrait bokeh blur (unit-testable without Android runtime).
 */
object AlphaMatteProcessor {

    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * Converts ARGB int pixels [width * height] into NCHW FloatArray [3 * width * height]
     * normalized for either BRIA RMBG-1.4 or BiRefNet-Lite.
     */
    fun pixelsToNormalizedNchw(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        useImageNetNorm: Boolean
    ): FloatArray {
        val planeSize = width * height
        val out = FloatArray(3 * planeSize)
        val inv255 = 1.0f / 255.0f

        if (useImageNetNorm) {
            val m0 = IMAGENET_MEAN[0]; val m1 = IMAGENET_MEAN[1]; val m2 = IMAGENET_MEAN[2]
            val s0 = 1f / IMAGENET_STD[0]; val s1 = 1f / IMAGENET_STD[1]; val s2 = 1f / IMAGENET_STD[2]
            for (i in 0 until planeSize) {
                val p = argbPixels[i]
                val r = ((p ushr 16) and 0xFF) * inv255
                val g = ((p ushr 8) and 0xFF) * inv255
                val b = (p and 0xFF) * inv255
                out[i] = (r - m0) * s0
                out[planeSize + i] = (g - m1) * s1
                out[2 * planeSize + i] = (b - m2) * s2
            }
        } else {
            // BRIA RMBG-1.4: (rgb / 255.0 - 0.5) / 1.0
            for (i in 0 until planeSize) {
                val p = argbPixels[i]
                out[i] = ((p ushr 16) and 0xFF) * inv255 - 0.5f
                out[planeSize + i] = ((p ushr 8) and 0xFF) * inv255 - 0.5f
                out[2 * planeSize + i] = (p and 0xFF) * inv255 - 0.5f
            }
        }
        return out
    }

    /**
     * Converts raw ONNX mask output into clean [0f..1f] alpha matte with smooth edge refinement.
     */
    fun rawMaskToAlphaMatte(
        rawMask: FloatArray,
        applySigmoid: Boolean,
        edgeSoftness: Float = 0.25f
    ): FloatArray {
        val n = rawMask.size
        val matte = FloatArray(n)

        if (applySigmoid) {
            for (i in 0 until n) {
                val x = rawMask[i].coerceIn(-20f, 20f)
                matte[i] = (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()
            }
        } else {
            // BRIA RMBG-1.4 min-max normalization
            var minV = Float.POSITIVE_INFINITY
            var maxV = Float.NEGATIVE_INFINITY
            for (i in 0 until n) {
                val v = rawMask[i]
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val span = (maxV - minV).coerceAtLeast(1e-6f)
            for (i in 0 until n) {
                matte[i] = ((rawMask[i] - minV) / span).coerceIn(0f, 1f)
            }
        }

        // Smoothstep edge refinement: low edgeSoftness = tighter cutout, higher = softer hair feathering
        val soft = edgeSoftness.coerceIn(0.02f, 1.0f)
        val halfBand = 0.06f + 0.34f * soft
        val low = (0.48f - halfBand).coerceIn(0.01f, 0.45f)
        val high = (0.52f + halfBand).coerceIn(0.55f, 0.99f)
        val invBand = 1f / (high - low).coerceAtLeast(1e-4f)

        for (i in 0 until n) {
            val t = ((matte[i] - low) * invBand).coerceIn(0f, 1f)
            // Smoothstep 3t^2 - 2t^3 keeps semi-transparent hair edges clean without muddy background halo
            matte[i] = t * t * (3f - 2f * t)
        }
        return matte
    }

    /**
     * Bilinearly upsamples [alphaMask] (maskW x maskH) onto [origPixels] (origW x origH)
     * returning crisp transparent ARGB_8888 pixels.
     */
    fun applyAlphaMatteBilinear(
        origPixels: IntArray,
        origW: Int,
        origH: Int,
        alphaMask: FloatArray,
        maskW: Int,
        maskH: Int
    ): IntArray {
        val out = IntArray(origW * origH)
        val scaleX = (maskW - 1).toFloat() / max(1, origW - 1).toFloat()
        val scaleY = (maskH - 1).toFloat() / max(1, origH - 1).toFloat()

        for (y in 0 until origH) {
            val fy = y * scaleY
            val y0 = floor(fy).toInt().coerceIn(0, maskH - 1)
            val y1 = min(y0 + 1, maskH - 1)
            val wy = fy - y0
            val row0 = y0 * maskW
            val row1 = y1 * maskW
            val dstRow = y * origW

            for (x in 0 until origW) {
                val fx = x * scaleX
                val x0 = floor(fx).toInt().coerceIn(0, maskW - 1)
                val x1 = min(x0 + 1, maskW - 1)
                val wx = fx - x0

                val a00 = alphaMask[row0 + x0]
                val a10 = alphaMask[row0 + x1]
                val a01 = alphaMask[row1 + x0]
                val a11 = alphaMask[row1 + x1]
                val top = a00 + (a10 - a00) * wx
                val bot = a01 + (a11 - a01) * wx
                val alpha = ((top + (bot - top) * wy).coerceIn(0f, 1f) * 255f).roundToInt()

                val rgb = origPixels[dstRow + x] and 0x00FFFFFF
                out[dstRow + x] = (alpha shl 24) or rgb
            }
        }
        return out
    }

    /**
     * Fast two-pass separable box blur for DSLR-like blurred background mode behind the cutout subject.
     */
    fun fastBoxBlur(pixels: IntArray, width: Int, height: Int, radius: Int = 14): IntArray {
        if (radius <= 0 || width <= 1 || height <= 1) return pixels.copyOf()
        val temp = IntArray(width * height)
        val out = IntArray(width * height)
        val div = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until height) {
            val row = y * width
            var rSum = 0; var gSum = 0; var bSum = 0
            for (k in -radius..radius) {
                val p = pixels[row + k.coerceIn(0, width - 1)]
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until width) {
                temp[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val rem = pixels[row + (x - radius).coerceIn(0, width - 1)]
                val add = pixels[row + (x + radius + 1).coerceIn(0, width - 1)]
                rSum += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
                gSum += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
                bSum += (add and 0xFF) - (rem and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            var rSum = 0; var gSum = 0; var bSum = 0
            for (k in -radius..radius) {
                val p = temp[k.coerceIn(0, height - 1) * width + x]
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until height) {
                out[y * width + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val rem = temp[(y - radius).coerceIn(0, height - 1) * width + x]
                val add = temp[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                rSum += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
                gSum += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
                bSum += (add and 0xFF) - (rem and 0xFF)
            }
        }
        return out
    }
}

/**
 * Runs BRIA RMBG-1.4 or BiRefNet-Lite ONNX on Android to segment the person AND
 * whatever objects they are holding in both Photos and Videos.
 */
class BackgroundRemovalEngine(
    private val context: Context,
    private val modelManager: BgRemovalModelManager
) {
    private val cutoutsRoot: File
        get() = File(context.cacheDir, "bg_cutouts").apply { if (!exists()) mkdirs() }

    suspend fun removeBackgroundFromPhoto(
        clipId: String,
        sourceUri: Uri,
        variant: BgRemovalModelVariant,
        edgeSoftness: Float,
        defaultBgMode: CutoutBackgroundMode,
        onProgress: (Float, String) -> Unit
    ): Result<BackgroundCutoutData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.10f, "Carregando foto...")
            val rawBmp = decodeScaledBitmap(sourceUri, maxDim = 1440)
                ?: return@withContext Result.failure(IllegalStateException("Não foi possível ler a imagem."))

            onProgress(0.28f, "Carregando ${variant.shortLabel}...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSessionOptions()

            val cutoutBmp = ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                onProgress(0.55f, "Recortando pessoa e objetos com IA...")
                segmentBitmapWithSession(ortEnv, session, rawBmp, variant, edgeSoftness)
            }

            onProgress(0.84f, "Salvando recorte transparente (chroma/cenário)...")
            val stamp = System.currentTimeMillis()
            val cutoutFile = File(cutoutsRoot, "${clipId}_${stamp}_cutout.png")
            FileOutputStream(cutoutFile).use { fos ->
                cutoutBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }

            cutoutBmp.recycle()
            rawBmp.recycle()

            onProgress(1.0f, "Fundo removido com sucesso!")
            Result.success(
                BackgroundCutoutData(
                    modelVariant = variant,
                    isVideoSequence = false,
                    cutoutImagePath = cutoutFile.absolutePath,
                    blurredImagePath = null,
                    bgMode = defaultBgMode,
                    edgeSoftness = edgeSoftness
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao recortar fundo da foto."))
        }
    }

    suspend fun removeBackgroundFromVideo(
        clipId: String,
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        variant: BgRemovalModelVariant,
        fps: Int,
        edgeSoftness: Float,
        defaultBgMode: CutoutBackgroundMode,
        onProgress: (Float, String) -> Unit
    ): Result<BackgroundCutoutData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }

        val retriever = MediaMetadataRetriever()
        try {
            onProgress(0.04f, "Preparando vídeo para recorte IA...")
            retriever.setDataSource(context, sourceUri)
            val durationMs = (trimEndMs - trimStartMs).coerceAtLeast(300L)
            val safeFps = fps.coerceIn(8, 30)
            val totalFrames = max(1, ((durationMs * safeFps) / 1000L).toInt()).coerceAtMost(1200)

            val seqDir = File(cutoutsRoot, "${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }

            onProgress(0.10f, "Carregando ${variant.shortLabel}...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSessionOptions()

            val bitmapParams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
            } else null

            ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                for (i in 0 until totalFrames) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val p = 0.12f + 0.85f * (i.toFloat() / totalFrames.toFloat())
                    onProgress(p, "Recortando fundo a ${safeFps}fps (quadro ${i + 1}/$totalFrames)...")

                    val timeUs = (trimStartMs + (i * 1000L) / safeFps) * 1000L
                    val rawFrame = runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && bitmapParams != null) {
                            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 960, 960, bitmapParams)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 960, 960)
                        } else {
                            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        }
                    }.getOrNull() ?: runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && bitmapParams != null) {
                            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bitmapParams)
                        } else {
                            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                    }.getOrNull() ?: continue

                    val argbFrame = normalizeToSrgbArgb8888(rawFrame)
                    rawFrame.recycle()

                    val cutoutFrame = segmentBitmapWithSession(ortEnv, session, argbFrame, variant, edgeSoftness)
                    val outCutout = File(seqDir, "cutout_${String.format("%05d", i)}.webp")
                    FileOutputStream(outCutout).use { fos ->
                        @Suppress("DEPRECATION")
                        val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            Bitmap.CompressFormat.WEBP
                        }
                        cutoutFrame.compress(fmt, 92, fos)
                    }

                    cutoutFrame.recycle()
                    argbFrame.recycle()
                }
            }

            onProgress(1.0f, "Fundo removido ($totalFrames quadros a ${safeFps}fps)!")
            Result.success(
                BackgroundCutoutData(
                    modelVariant = variant,
                    isVideoSequence = true,
                    frameDir = seqDir.absolutePath,
                    frameFps = safeFps,
                    frameCount = totalFrames,
                    sourceTrimStartMs = trimStartMs,
                    bgMode = defaultBgMode,
                    edgeSoftness = edgeSoftness
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao recortar fundo do vídeo."))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun createSessionOptions(): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
    }

    private fun segmentBitmapWithSession(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        sourceBitmap: Bitmap,
        variant: BgRemovalModelVariant,
        edgeSoftness: Float
    ): Bitmap {
        val sz = variant.inputSize
        val resized = Bitmap.createScaledBitmap(sourceBitmap, sz, sz, true)
        val resizedPixels = IntArray(sz * sz)
        resized.getPixels(resizedPixels, 0, sz, 0, 0, sz, sz)
        if (resized !== sourceBitmap) resized.recycle()

        val nchw = AlphaMatteProcessor.pixelsToNormalizedNchw(
            argbPixels = resizedPixels,
            width = sz,
            height = sz,
            useImageNetNorm = variant.useImageNetNorm
        )

        val inputName = session.inputNames.firstOrNull() ?: "input"
        val shape = longArrayOf(1L, 3L, sz.toLong(), sz.toLong())

        val rawMask = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val outTensor = results[0] as? OnnxTensor
                val buf = outTensor?.floatBuffer
                if (buf != null) {
                    val len = min(sz * sz, buf.remaining())
                    FloatArray(sz * sz).also { buf.get(it, 0, len) }
                } else {
                    flattenMaskOutput(results[0].value, sz * sz)
                }
            }
        }

        val alphaMatte = AlphaMatteProcessor.rawMaskToAlphaMatte(
            rawMask = rawMask,
            applySigmoid = variant.applySigmoid,
            edgeSoftness = edgeSoftness
        )

        val origW = sourceBitmap.width
        val origH = sourceBitmap.height
        val origPixels = IntArray(origW * origH)
        sourceBitmap.getPixels(origPixels, 0, origW, 0, 0, origW, origH)

        val cutoutPixels = AlphaMatteProcessor.applyAlphaMatteBilinear(
            origPixels = origPixels,
            origW = origW,
            origH = origH,
            alphaMask = alphaMatte,
            maskW = sz,
            maskH = sz
        )
        return Bitmap.createBitmap(cutoutPixels, origW, origH, Bitmap.Config.ARGB_8888)
    }

    private fun createBlurredBitmap(src: Bitmap, maxDim: Int, radius: Int): Bitmap {
        val scale = min(1f, maxDim.toFloat() / max(src.width, src.height).coerceAtLeast(1).toFloat())
        val w = (src.width * scale).roundToInt().coerceAtLeast(16)
        val h = (src.height * scale).roundToInt().coerceAtLeast(16)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()
        val blurredPx = AlphaMatteProcessor.fastBoxBlur(px, w, h, radius)
        return Bitmap.createBitmap(blurredPx, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun normalizeToSrgbArgb8888(rawBmp: Bitmap): Bitmap {
        val softSrc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && rawBmp.config == Bitmap.Config.HARDWARE) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            rawBmp
        }
        val out = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Bitmap.createBitmap(
                softSrc.width,
                softSrc.height,
                Bitmap.Config.ARGB_8888,
                true,
                android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
            )
        } else {
            Bitmap.createBitmap(softSrc.width, softSrc.height, Bitmap.Config.ARGB_8888)
        }
        val canvas = android.graphics.Canvas(out)
        canvas.drawBitmap(softSrc, 0f, 0f, null)
        if (softSrc !== rawBmp) softSrc.recycle()
        return out
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxSide / sampleSize > maxDim * 2) sampleSize *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        if (max(decoded.width, decoded.height) <= maxDim) return decoded
        val ratio = maxDim.toFloat() / max(decoded.width, decoded.height).toFloat()
        val w = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun flattenMaskOutput(value: Any?, expectedLen: Int): FloatArray {
        val out = FloatArray(expectedLen)
        var cursor = 0
        fun visit(obj: Any?) {
            if (cursor >= expectedLen || obj == null) return
            when (obj) {
                is FloatArray -> {
                    val len = min(obj.size, expectedLen - cursor)
                    System.arraycopy(obj, 0, out, cursor, len)
                    cursor += len
                }
                is Array<*> -> {
                    for (child in obj) {
                        if (cursor >= expectedLen) break
                        visit(child)
                    }
                }
            }
        }
        visit(value)
        return out
    }
}
