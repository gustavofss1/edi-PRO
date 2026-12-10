package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.FaceDetectorModelVariant
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Downloads and caches OpenCV Zoo YuNet Face Detection ONNX (0.23 MB, MIT License)
 * under `filesDir/models/yunet/face_detection_yunet_2023mar.onnx`.
 */
class YuNetModelManager(private val context: Context) {

    private fun modelDir(): File =
        File(context.filesDir, "models/yunet").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: FaceDetectorModelVariant = FaceDetectorModelVariant.YUNET_2023MAR): File =
        File(modelDir(), variant.fileName)

    fun isModelReady(variant: FaceDetectorModelVariant = FaceDetectorModelVariant.YUNET_2023MAR): Boolean {
        val f = modelFile(variant)
        return f.exists() && f.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: FaceDetectorModelVariant = FaceDetectorModelVariant.YUNET_2023MAR,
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
                throw IllegalStateException("Falha HTTP ${conn.responseCode} ao baixar ${variant.label}.")
            }
            val contentLen = conn.contentLengthLong.takeIf { it > 0L }
                ?: (variant.expectedSizeMb * 1024f * 1024f).toLong()
            val totalMb = contentLen / (1024f * 1024f)

            conn.inputStream.buffered(32 * 1024).use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(16 * 1024)
                    var copied = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        copied += read
                        val p = (copied.toFloat() / contentLen.toFloat()).coerceIn(0f, 0.99f)
                        onProgress(p, copied / (1024f * 1024f), totalMb)
                    }
                    out.flush()
                }
            }

            if (part.length() < variant.minValidBytes) {
                part.delete()
                throw IllegalStateException("Download incompleto de ${variant.label}.")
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
            Result.failure(IllegalStateException(t.message ?: "Erro ao baixar ${variant.label}."))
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
        throw IllegalStateException("Muitos redirecionamentos ao baixar YuNet.")
    }
}

/**
 * On-device Hugging Face YuNet Face Tracking & Auto-Reframe Engine.
 * Tracks faces (with moving-subject motion fallback) across videos or photos and outputs a silky
 * zero-phase gimbal [AutoReframeData] trajectory ready for live preview and pixel-accurate MP4 export.
 */
class AutoReframeEngine(
    private val context: Context,
    private val modelManager: YuNetModelManager
) {
    suspend fun trackClip(
        sourceUri: Uri,
        isVideo: Boolean,
        trimStartMs: Long,
        trimEndMs: Long,
        smoothness: ReframeSmoothness,
        framingMode: ReframeFramingMode,
        existingManualZoom: Float = 1.0f,
        mapSourceToOutputMs: (Long) -> Long = { it },
        onProgress: (Float, String) -> Unit
    ): Result<AutoReframeData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady()) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo YuNet Face IA (0,23 MB) primeiro."))
        }

        val variant = FaceDetectorModelVariant.YUNET_2023MAR
        val inputSize = variant.inputSize
        try {
            onProgress(0.05f, "Carregando YuNet Face IA ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSafeSessionOptions()

            ortEnv.createSession(modelManager.modelFile(variant).absolutePath, opts).use { session ->
                if (!isVideo) {
                    onProgress(0.30f, "Detectando rosto na foto...")
                    val bmp = context.contentResolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it) }
                        ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir a foto para enquadrar."))
                    val faces = detectFacesInBitmap(ortEnv, session, bmp, inputSize)
                    bmp.recycle()

                    val best = AutoReframeMath.pickPrimaryTrackedFace(faces, 0.5f, 0.45f)
                    val (fx, fy, zoom) = if (best != null) {
                        computePoseFromFace(best, framingMode)
                    } else {
                        Triple(0.5f, 0.48f, 1.0f)
                    }
                    val kf = ReframeKeyframe(0L, fx, fy, zoom, best?.score ?: 0f)
                    onProgress(1f, if (best != null) "Rosto enquadrado com sucesso!" else "Nenhum rosto detectado (centro mantido).")
                    return@withContext Result.success(
                        AutoReframeData(
                            enabled = true,
                            smoothness = smoothness,
                            framingMode = framingMode,
                            manualZoomBoost = existingManualZoom.coerceIn(1f, 2f),
                            keyframes = listOf(kf),
                            facesDetectedFrames = if (best != null) 1 else 0,
                            totalAnalyzedFrames = 1
                        )
                    )
                }

                // Video tracking path: sample ~2.5 fps (clamped to 8..160 frames for fast mobile tracking)
                val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
                val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 200L)
                val rawDurMs = safeEnd - safeStart
                val sampleCount = ((rawDurMs / 400L).toInt() + 1).coerceIn(6, 150)

                val retriever = MediaMetadataRetriever()
                val rawKeyframes = ArrayList<ReframeKeyframe>(sampleCount)
                var facesFoundCount = 0
                var prevLuma: ByteArray? = null
                val motionW = 96
                val motionH = 54
                var lastFocusX = 0.5f
                var lastFocusY = 0.46f
                var lastZoom = 1.0f

                try {
                    retriever.setDataSource(context, sourceUri)
                    for (i in 0 until sampleCount) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val frac = if (sampleCount <= 1) 0f else i.toFloat() / (sampleCount - 1).toFloat()
                        val srcOffsetMs = (rawDurMs * frac).toLong().coerceIn(0L, rawDurMs)
                        val absTimeMs = safeStart + srcOffsetMs
                        val outTimeMs = mapSourceToOutputMs(srcOffsetMs)

                        val frame = retriever.getFrameAtTime(absTimeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                            ?: retriever.getFrameAtTime(absTimeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)

                        if (frame != null) {
                            val faces = detectFacesInBitmap(ortEnv, session, frame, inputSize)
                            val curLuma = extractSmallLuma(frame, motionW, motionH)
                            frame.recycle()

                            val primary = AutoReframeMath.pickPrimaryTrackedFace(faces, lastFocusX, lastFocusY)
                            if (primary != null) {
                                facesFoundCount++
                                val (fx, fy, z) = computePoseFromFace(primary, framingMode)
                                lastFocusX = fx
                                lastFocusY = fy
                                lastZoom = z
                                rawKeyframes.add(ReframeKeyframe(outTimeMs, fx, fy, z, primary.score))
                            } else {
                                // Smooth motion-subject fallback when speaker turns away or no face is visible
                                val motion = prevLuma?.let { AutoReframeMath.computeMotionCentroid(it, curLuma, motionW, motionH) }
                                if (motion != null) {
                                    lastFocusX = lastFocusX * 0.65f + motion.first * 0.35f
                                    lastFocusY = lastFocusY * 0.65f + motion.second * 0.35f
                                }
                                lastZoom = lastZoom * 0.90f + 1.0f * 0.10f
                                rawKeyframes.add(ReframeKeyframe(outTimeMs, lastFocusX, lastFocusY, lastZoom, 0f))
                            }
                            prevLuma = curLuma
                        } else {
                            rawKeyframes.add(ReframeKeyframe(outTimeMs, lastFocusX, lastFocusY, lastZoom, 0f))
                        }

                        val p = 0.08f + 0.86f * ((i + 1).toFloat() / sampleCount.toFloat())
                        onProgress(p, "Rastreando rosto/sujeito: quadro ${i + 1}/$sampleCount...")
                    }
                } finally {
                    runCatching { retriever.release() }
                }

                onProgress(0.96f, "Estabilizando movimento de câmera (gimbal)...")
                val smoothed = AutoReframeMath.smoothCameraTrajectory(rawKeyframes, smoothness)
                onProgress(1f, "Auto-Enquadramento pronto ($facesFoundCount/$sampleCount quadros com rosto)!")
                Result.success(
                    AutoReframeData(
                        enabled = true,
                        smoothness = smoothness,
                        framingMode = framingMode,
                        manualZoomBoost = existingManualZoom.coerceIn(1f, 2f),
                        keyframes = smoothed,
                        facesDetectedFrames = facesFoundCount,
                        totalAnalyzedFrames = sampleCount
                    )
                )
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao rastrear rosto com YuNet IA."))
        }
    }

    private fun computePoseFromFace(
        face: DetectedFaceBox,
        mode: ReframeFramingMode
    ): Triple<Float, Float, Float> {
        // Slightly bias vertical focus above the exact face center so headroom looks cinematic
        val focusX = face.cx.coerceIn(0.08f, 0.92f)
        val focusY = (face.cy - mode.verticalHeadroomBias).coerceIn(0.10f, 0.90f)
        val zoom = if (mode.targetFaceHeightRatio > 0.01f && face.height > 0.03f) {
            (mode.targetFaceHeightRatio / face.height).coerceIn(1.0f, 1.65f)
        } else {
            1.0f
        }
        return Triple(focusX, focusY, zoom)
    }

    private fun detectFacesInBitmap(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        src: Bitmap,
        inputSize: Int
    ): List<DetectedFaceBox> {
        val sw = src.width.coerceAtLeast(1)
        val sh = src.height.coerceAtLeast(1)
        val scale = min(inputSize.toFloat() / sw.toFloat(), inputSize.toFloat() / sh.toFloat())
        val scaledW = (sw * scale).roundToInt().coerceIn(1, inputSize)
        val scaledH = (sh * scale).roundToInt().coerceIn(1, inputSize)
        val padX = (inputSize - scaledW) / 2
        val padY = (inputSize - scaledH) / 2

        val letterboxed = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(letterboxed)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, Rect(0, 0, sw, sh), RectF(padX.toFloat(), padY.toFloat(), (padX + scaledW).toFloat(), (padY + scaledH).toFloat()), paint)

        val pixels = IntArray(inputSize * inputSize)
        letterboxed.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        letterboxed.recycle()

        // YuNet expects BGR float32 [1, 3, 640, 640] in [0..255]
        val plane = inputSize * inputSize
        val bgr = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val px = pixels[i]
            bgr[i] = (px and 0xFF).toFloat()                 // B
            bgr[plane + i] = ((px ushr 8) and 0xFF).toFloat() // G
            bgr[2 * plane + i] = ((px ushr 16) and 0xFF).toFloat() // R
        }

        val inName = session.inputNames.first()
        val reqOutputs = setOf("cls_8", "cls_16", "cls_32", "obj_8", "obj_16", "obj_32", "bbox_8", "bbox_16", "bbox_32")

        OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(bgr),
            longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        ).use { inTensor ->
            session.run(mapOf(inName to inTensor), reqOutputs).use { outputs ->
                fun readFloat(name: String): FloatArray {
                    val opt = outputs.get(name)
                    if (!opt.isPresent) return FloatArray(0)
                    val fb = (opt.get() as OnnxTensor).floatBuffer
                    val arr = FloatArray(fb.remaining())
                    fb.get(arr)
                    return arr
                }
                return AutoReframeMath.decodeYuNetOutputs(
                    clsByStride = mapOf(8 to readFloat("cls_8"), 16 to readFloat("cls_16"), 32 to readFloat("cls_32")),
                    objByStride = mapOf(8 to readFloat("obj_8"), 16 to readFloat("obj_16"), 32 to readFloat("obj_32")),
                    bboxByStride = mapOf(8 to readFloat("bbox_8"), 16 to readFloat("bbox_16"), 32 to readFloat("bbox_32")),
                    inputSize = inputSize,
                    padX = padX.toFloat(),
                    padY = padY.toFloat(),
                    scaledSrcW = scaledW.toFloat(),
                    scaledSrcH = scaledH.toFloat()
                )
            }
        }
    }

    private fun extractSmallLuma(src: Bitmap, w: Int, h: Int): ByteArray {
        val small = Bitmap.createScaledBitmap(src, w, h, false)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        small.recycle()
        val luma = ByteArray(w * h)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            luma[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
        }
        return luma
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
}
