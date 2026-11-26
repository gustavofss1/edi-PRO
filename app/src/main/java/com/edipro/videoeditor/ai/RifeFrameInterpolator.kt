package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.edipro.videoeditor.model.RifeInterpolationData
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.SpeedAutomation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Downloads and caches Hugging Face Practical-RIFE ONNX models
 * (RIFE v4.17 Lite — 10.6 MB arbitrary timestep; RIFE v4.26 Full — 22.8 MB) for offline Android execution.
 */
class RifeModelManager(private val context: Context) {

    private val modelsDir: File
        get() = File(context.filesDir, "models/rife").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: RifeModelVariant): File = File(modelsDir, variant.fileName)

    fun isModelReady(variant: RifeModelVariant): Boolean {
        val f = modelFile(variant)
        return f.exists() && f.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: RifeModelVariant,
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
                        if (now - lastReport >= 100L) {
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
                return@withContext Result.failure(IllegalStateException("Download de ${variant.shortLabel} incompleto."))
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
 * Pure Kotlin RIFE tensor padding, RGB [0..1] NCHW encoding, and unpadding (unit-testable).
 */
object RifeTensorCodec {

    fun paddedDimension(size: Int, align: Int): Int {
        val safeAlign = align.coerceAtLeast(1)
        val rem = size % safeAlign
        return if (rem == 0) size else size + (safeAlign - rem)
    }

    /**
     * Converts ARGB pixels (origW x origH) into [3 * padH * padW] float32 RGB in [0f..1f]
     * with clean edge-replication padding to (padW, padH).
     */
    fun pixelsToRgb01Nchw(
        pixels: IntArray,
        origW: Int,
        origH: Int,
        padW: Int,
        padH: Int
    ): FloatArray {
        val plane = padW * padH
        val out = FloatArray(3 * plane)
        val inv255 = 1.0f / 255.0f

        for (y in 0 until padH) {
            val srcY = min(y, origH - 1)
            val srcRow = srcY * origW
            val dstRow = y * padW
            for (x in 0 until padW) {
                val srcX = min(x, origW - 1)
                val p = pixels[srcRow + srcX]
                val idx = dstRow + x
                out[idx] = ((p ushr 16) and 0xFF) * inv255
                out[plane + idx] = ((p ushr 8) and 0xFF) * inv255
                out[2 * plane + idx] = (p and 0xFF) * inv255
            }
        }
        return out
    }

    /**
     * Converts RIFE ONNX output [3 * padH * padW] RGB [0..1] back into cropped (origW x origH) ARGB pixels.
     */
    fun rgb01NchwToPixels(
        nchw: FloatArray,
        origW: Int,
        origH: Int,
        padW: Int,
        padH: Int
    ): IntArray {
        val plane = padW * padH
        val out = IntArray(origW * origH)
        for (y in 0 until origH) {
            val srcRow = y * padW
            val dstRow = y * origW
            for (x in 0 until origW) {
                val idx = srcRow + x
                val r = (nchw[idx].coerceIn(0f, 1f) * 255f).roundToInt()
                val g = (nchw[plane + idx].coerceIn(0f, 1f) * 255f).roundToInt()
                val b = (nchw[2 * plane + idx].coerceIn(0f, 1f) * 255f).roundToInt()
                out[dstRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    /**
     * Fast sampled Mean Absolute Difference (0f..1f) between two ARGB frames to detect hard scene cuts.
     */
    fun meanAbsDiff(pxA: IntArray, pxB: IntArray): Float {
        val len = min(pxA.size, pxB.size)
        if (len == 0) return 0f
        val stride = max(1, len / 4096)
        var sum = 0.0
        var count = 0
        var i = 0
        while (i < len) {
            val a = pxA[i]
            val b = pxB[i]
            val dr = abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF))
            val dg = abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF))
            val db = abs((a and 0xFF) - (b and 0xFF))
            sum += (dr + dg + db) / (3.0 * 255.0)
            count++
            i += stride
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    /**
     * Verifies that a RIFE-synthesized frame's average R, G, and B channels stay inside a sane
     * envelope around its two source frames [pxA] and [pxB]. Blocks any black-frame collapse or
     * wild color shift from ever being written to disk.
     */
    fun isColorConsistent(
        candidate: IntArray,
        pxA: IntArray,
        pxB: IntArray,
        maxChannelDrift: Float = 0.14f
    ): Boolean {
        if (candidate.isEmpty() || candidate.size != pxA.size || candidate.size != pxB.size) return false
        val stride = max(1, candidate.size / 4096)
        var rA = 0.0; var gA = 0.0; var bA = 0.0
        var rB = 0.0; var gB = 0.0; var bB = 0.0
        var rC = 0.0; var gC = 0.0; var bC = 0.0
        var count = 0
        var i = 0
        while (i < candidate.size) {
            val a = pxA[i]; val b = pxB[i]; val c = candidate[i]
            rA += (a ushr 16) and 0xFF; gA += (a ushr 8) and 0xFF; bA += a and 0xFF
            rB += (b ushr 16) and 0xFF; gB += (b ushr 8) and 0xFF; bB += b and 0xFF
            rC += (c ushr 16) and 0xFF; gC += (c ushr 8) and 0xFF; bC += c and 0xFF
            count++
            i += stride
        }
        if (count == 0) return false
        val norm = count * 255.0
        val mRA = rA / norm; val mGA = gA / norm; val mBA = bA / norm
        val mRB = rB / norm; val mGB = gB / norm; val mBB = bB / norm
        val mRC = rC / norm; val mGC = gC / norm; val mBC = bC / norm

        val rOk = mRC >= min(mRA, mRB) - maxChannelDrift && mRC <= max(mRA, mRB) + maxChannelDrift
        val gOk = mGC >= min(mGA, mGB) - maxChannelDrift && mGC <= max(mGA, mGB) + maxChannelDrift
        val bOk = mBC >= min(mBA, mBB) - maxChannelDrift && mBC <= max(mBA, mBB) + maxChannelDrift
        return rOk && gOk && bOk
    }

    /**
     * Clean per-pixel linear blend fallback between [pxA] and [pxB] at [alpha] in [0f..1f].
     */
    fun blendPixels(pxA: IntArray, pxB: IntArray, alpha: Float): IntArray {
        val t = alpha.coerceIn(0f, 1f)
        val invT = 1f - t
        val len = min(pxA.size, pxB.size)
        val out = IntArray(len)
        for (i in 0 until len) {
            val a = pxA[i]
            val b = pxB[i]
            val r = (((a ushr 16) and 0xFF) * invT + ((b ushr 16) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            val g = (((a ushr 8) and 0xFF) * invT + ((b ushr 8) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            val bl = ((a and 0xFF) * invT + (b and 0xFF) * t).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        }
        return out
    }
}

/**
 * Generates smooth intermediate slow-motion, speed-ramp, and high-FPS (30/60/120fps) frames on-device
 * using Hugging Face RIFE ONNX optical-flow interpolation.
 */
class RifeFrameInterpolator(
    private val context: Context,
    private val modelManager: RifeModelManager
) {
    private val cacheRoot: File
        get() = File(context.cacheDir, "rife_frames").apply { if (!exists()) mkdirs() }

    suspend fun interpolateSlowMotionClip(
        clipId: String,
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        speedAutomation: SpeedAutomation,
        projectSpeedMultiplier: Float,
        variant: RifeModelVariant,
        outputFps: Int,
        isFpsBoostMode: Boolean = false,
        onProgress: (Float, String) -> Unit
    ): Result<RifeInterpolationData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }

        val retriever = MediaMetadataRetriever()
        try {
            onProgress(0.03f, "Lendo quadros originais do vídeo...")
            retriever.setDataSource(context, sourceUri)

            val totalVideoDurMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(300L) ?: trimEndMs.coerceAtLeast(300L)
            val rawDurMs = (trimEndMs - trimStartMs).coerceAtLeast(300L)
            val safeOutFps = outputFps.coerceIn(20, 120)
            val outputDurMs = speedAutomation.computeOutputDurationMs(rawDurMs, projectSpeedMultiplier)
            val totalOutFrames = max(2, ((outputDurMs * safeOutFps) / 1000L).toInt()).coerceAtMost(2400)

            val totalStreamFrames = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0L
            } else 0L

            // Detect real source video FPS (fall back to 30 fps for FPS Boost or 24 fps for slow-mo)
            val detectedSrcFps = detectSourceFps(retriever, defaultFps = if (isFpsBoostMode) 30 else 24)
            val srcFps = if (isFpsBoostMode) {
                detectedSrcFps.coerceIn(15, min(60, safeOutFps))
            } else {
                detectedSrcFps.coerceIn(15, 30)
            }
            val srcCount = max(2, ((rawDurMs * srcFps) / 1000L).toInt()).coerceAtMost(900)
            val srcFrameStepMs = rawDurMs.toDouble() / (srcCount - 1).coerceAtLeast(1).toDouble()

            val bitmapParams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
            } else null

            // Determine locked target sRGB dimensions from the first valid frame (max side 720, even dims)
            val probeBmp = decodeSingleRawFrame(retriever, trimStartMs * 1000L, 720, bitmapParams)
                ?: return@withContext Result.failure(IllegalStateException("Não foi possível ler quadros deste vídeo."))
            val (targetW, targetH) = computeSafeDimensions(probeBmp.width, probeBmp.height, maxSide = 720)
            val firstPixels = normalizeBitmapToSrgbPixels(probeBmp, targetW, targetH)
            probeBmp.recycle()

            // Can we use sequential getFramesAtIndex (API 28+) to completely avoid random B-frame seek glitches?
            val useSequentialIndexDecode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                totalStreamFrames >= 4L &&
                totalVideoDurMs > 0L

            val seqDir = File(cacheRoot, "${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }

            onProgress(0.08f, "Carregando ${variant.shortLabel}...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
                setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }

            // Small LRU cache of normalized sRGB pixel frames (all guaranteed exact targetW x targetH)
            val cachedSrcPixels = object : LinkedHashMap<Int, IntArray>(12, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, IntArray>?): Boolean = size > 10
            }
            cachedSrcPixels[0] = firstPixels

            // Sequential batch cache for stream-index decoding (avoids Qualcomm random seek color corruption!)
            val streamBatchCache = object : LinkedHashMap<Int, IntArray>(10, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, IntArray>?): Boolean = size > 8
            }

            fun loadStreamFrameByIndex(streamIdx: Int): IntArray? {
                val clampedIdx = streamIdx.coerceIn(0, (totalStreamFrames - 1L).toInt().coerceAtLeast(0))
                streamBatchCache[clampedIdx]?.let { return it }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || bitmapParams == null) return null

                val batchSize = min(4, (totalStreamFrames - clampedIdx).toInt().coerceAtLeast(1))
                val decodedBatch = runCatching {
                    retriever.getFramesAtIndex(clampedIdx, batchSize, bitmapParams)
                }.getOrNull()
                if (decodedBatch.isNullOrEmpty()) return null

                decodedBatch.forEachIndexed { offset, raw ->
                    val px = normalizeBitmapToSrgbPixels(raw, targetW, targetH)
                    raw.recycle()
                    streamBatchCache[clampedIdx + offset] = px
                }
                return streamBatchCache[clampedIdx]
            }

            var lastValidPixels = firstPixels

            fun loadSourceFrame(srcIdx: Int): IntArray {
                val clamped = srcIdx.coerceIn(0, srcCount - 1)
                cachedSrcPixels[clamped]?.let { return it }

                val timeMs = trimStartMs + (clamped * srcFrameStepMs).toLong()
                val decodedPx: IntArray? = if (useSequentialIndexDecode) {
                    val estStreamIdx = ((timeMs.toDouble() / totalVideoDurMs.toDouble()) * (totalStreamFrames - 1L))
                        .roundToInt()
                        .coerceIn(0, (totalStreamFrames - 1L).toInt())
                    loadStreamFrameByIndex(estStreamIdx)
                } else {
                    null
                } ?: run {
                    val rawBmp = decodeSingleRawFrame(retriever, timeMs * 1000L, max(targetW, targetH), bitmapParams)
                    if (rawBmp != null) {
                        val px = normalizeBitmapToSrgbPixels(rawBmp, targetW, targetH)
                        rawBmp.recycle()
                        px
                    } else null
                }

                val safePx = decodedPx ?: lastValidPixels
                lastValidPixels = safePx
                cachedSrcPixels[clamped] = safePx
                return safePx
            }

            val stagePrefix = if (isFpsBoostMode) {
                "Subindo para ${safeOutFps}fps com ${variant.shortLabel}"
            } else {
                "Gerando quadros suaves com ${variant.shortLabel}"
            }

            val outBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            try {
                ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                    for (outIdx in 0 until totalOutFrames) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val frac = 0.10f + 0.88f * (outIdx.toFloat() / totalOutFrames.toFloat())
                        onProgress(frac, "$stagePrefix (${outIdx + 1}/$totalOutFrames)...")

                        // Map output frame index proportionally across the full outputDurMs so resolveFramePath matches 1:1
                        val outMs = ((outIdx.toDouble() * outputDurMs.toDouble()) / totalOutFrames.toDouble()).toLong()
                        val srcLocalMs = speedAutomation.mapOutputToSourceMs(outMs, rawDurMs, projectSpeedMultiplier)
                        val exactSrcIdx = srcLocalMs.toDouble() / srcFrameStepMs.coerceAtLeast(1.0)
                        val idxA = exactSrcIdx.toInt().coerceIn(0, srcCount - 1)
                        val idxB = min(idxA + 1, srcCount - 1)
                        val alpha = (exactSrcIdx - idxA).toFloat().coerceIn(0f, 1f)

                        val pxA = loadSourceFrame(idxA)
                        val finalPixels = if (idxA == idxB || alpha < 0.05f) {
                            pxA
                        } else if (alpha > 0.95f) {
                            loadSourceFrame(idxB)
                        } else {
                            val pxB = loadSourceFrame(idxB)
                            // Scene-cut protection (like official Practical-RIFE): never warp across a hard cut!
                            val diff = RifeTensorCodec.meanAbsDiff(pxA, pxB)
                            if (diff > 0.28f) {
                                if (alpha < 0.5f) pxA else pxB
                            } else if (diff < 0.002f) {
                                pxA
                            } else {
                                val synth = runCatching {
                                    synthesizeWithRife(
                                        ortEnv = ortEnv,
                                        session = session,
                                        variant = variant,
                                        pxA = pxA,
                                        pxB = pxB,
                                        origW = targetW,
                                        origH = targetH,
                                        timestep = alpha
                                    )
                                }.getOrNull()

                                // Color-consistency & black-collapse guard
                                if (synth != null && RifeTensorCodec.isColorConsistent(synth, pxA, pxB)) {
                                    synth
                                } else {
                                    RifeTensorCodec.blendPixels(pxA, pxB, alpha)
                                }
                            }
                        }

                        outBmp.setPixels(finalPixels, 0, targetW, 0, 0, targetW, targetH)
                        val outFile = File(seqDir, "rife_${String.format("%05d", outIdx)}.jpg")
                        FileOutputStream(outFile).use { fos ->
                            outBmp.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                        }
                    }
                }
            } finally {
                outBmp.recycle()
            }

            val doneMsg = if (isFpsBoostMode) {
                "Vídeo elevado para ${safeOutFps}fps ($totalOutFrames quadros)!"
            } else {
                "Câmera lenta suave pronta ($totalOutFrames quadros a ${safeOutFps}fps)!"
            }
            onProgress(1.0f, doneMsg)
            Result.success(
                RifeInterpolationData(
                    modelVariant = variant,
                    frameDir = seqDir.absolutePath,
                    outputFps = safeOutFps,
                    frameCount = totalOutFrames,
                    outputDurationMs = outputDurMs
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao gerar quadros com RIFE."))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeSingleRawFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxSide: Int,
        bitmapParams: MediaMetadataRetriever.BitmapParams?
    ): Bitmap? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && bitmapParams != null) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, maxSide, maxSide, bitmapParams)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, maxSide, maxSide)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
            }
        }.getOrNull() ?: runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && bitmapParams != null) {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bitmapParams)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }.getOrNull()
    }

    private fun computeSafeDimensions(srcW: Int, srcH: Int, maxSide: Int): Pair<Int, Int> {
        val w = srcW.coerceAtLeast(32)
        val h = srcH.coerceAtLeast(32)
        val scale = min(1f, maxSide.toFloat() / max(w, h).toFloat())
        val outW = ((w * scale).roundToInt() / 2 * 2).coerceAtLeast(32)
        val outH = ((h * scale).roundToInt() / 2 * 2).coerceAtLeast(32)
        return outW to outH
    }

    /**
     * Draws any source Bitmap (including HDR10+, HLG, BT.2020, RGB_565, or HARDWARE bitmaps on S23)
     * onto a standard sRGB ARGB_8888 Canvas of exact (targetW x targetH) so colors are ALWAYS faithful.
     */
    private fun normalizeBitmapToSrgbPixels(rawBmp: Bitmap, targetW: Int, targetH: Int): IntArray {
        val softSrc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && rawBmp.config == Bitmap.Config.HARDWARE) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            rawBmp
        }
        val srgbBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Bitmap.createBitmap(
                targetW,
                targetH,
                Bitmap.Config.ARGB_8888,
                true,
                android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
            )
        } else {
            Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        }
        val canvas = android.graphics.Canvas(srgbBmp)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            softSrc,
            null,
            android.graphics.Rect(0, 0, targetW, targetH),
            paint
        )
        if (softSrc !== rawBmp) softSrc.recycle()
        val px = IntArray(targetW * targetH)
        srgbBmp.getPixels(px, 0, targetW, 0, 0, targetW, targetH)
        srgbBmp.recycle()
        return px
    }

    private fun detectSourceFps(retriever: MediaMetadataRetriever, defaultFps: Int): Int {
        val captureRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            ?.toFloatOrNull()
        if (captureRate != null && captureRate in 10f..120f) {
            return captureRate.roundToInt()
        }
        val frameCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
        } else null
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        if (frameCount != null && frameCount > 1L && durationMs != null && durationMs > 200L) {
            val computed = (frameCount * 1000.0 / durationMs.toDouble()).roundToInt()
            if (computed in 10..120) return computed
        }
        return defaultFps
    }

    private fun synthesizeWithRife(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        variant: RifeModelVariant,
        pxA: IntArray,
        pxB: IntArray,
        origW: Int,
        origH: Int,
        timestep: Float
    ): IntArray {
        val padW = RifeTensorCodec.paddedDimension(origW, variant.padAlign)
        val padH = RifeTensorCodec.paddedDimension(origH, variant.padAlign)
        val nchwA = RifeTensorCodec.pixelsToRgb01Nchw(pxA, origW, origH, padW, padH)
        val nchwB = RifeTensorCodec.pixelsToRgb01Nchw(pxB, origW, origH, padW, padH)

        val resultNchw = if (variant.supportsArbitraryTimestep) {
            runRifeSingleStep(ortEnv, session, nchwA, nchwB, padW, padH, timestep)
        } else {
            // RIFE v4.26 midpoint model: 1 or 2 binary subdivisions to match timestep closely
            val mid = runRifeSingleStep(ortEnv, session, nchwA, nchwB, padW, padH, 0.5f)
            when {
                abs(timestep - 0.5f) <= 0.14f -> mid
                timestep < 0.5f -> runRifeSingleStep(ortEnv, session, nchwA, mid, padW, padH, 0.5f)
                else -> runRifeSingleStep(ortEnv, session, mid, nchwB, padW, padH, 0.5f)
            }
        }
        return RifeTensorCodec.rgb01NchwToPixels(resultNchw, origW, origH, padW, padH)
    }

    private fun runRifeSingleStep(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        nchw0: FloatArray,
        nchw1: FloatArray,
        padW: Int,
        padH: Int,
        timestep: Float
    ): FloatArray {
        val imgShape = longArrayOf(1L, 3L, padH.toLong(), padW.toLong())
        val inputNames = session.inputNames.toList()
        val tensors = mutableMapOf<String, OnnxTensor>()
        try {
            val name0 = inputNames.firstOrNull { it.contains("0") } ?: inputNames.getOrElse(0) { "img0" }
            val name1 = inputNames.firstOrNull { it.contains("1") } ?: inputNames.getOrElse(1) { "img1" }
            tensors[name0] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw0), imgShape)
            tensors[name1] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw1), imgShape)

            inputNames.firstOrNull { it.contains("time", ignoreCase = true) }?.let { tName ->
                tensors[tName] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(timestep)), longArrayOf(1L))
            }
            inputNames.firstOrNull { it.contains("scale", ignoreCase = true) }?.let { sName ->
                tensors[sName] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(1.0f)), longArrayOf(1L))
            }

            return session.run(tensors).use { res ->
                val outTensor = res[0] as? OnnxTensor
                val buf = outTensor?.floatBuffer
                val expected = 3 * padH * padW
                if (buf != null) {
                    val len = min(expected, buf.remaining())
                    FloatArray(expected).also { buf.get(it, 0, len) }
                } else {
                    flattenFloatOutput(res[0].value, expected)
                }
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    private fun flattenFloatOutput(value: Any?, expectedLen: Int): FloatArray {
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
