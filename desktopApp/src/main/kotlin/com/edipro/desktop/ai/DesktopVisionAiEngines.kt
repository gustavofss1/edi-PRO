package com.edipro.desktop.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopRelightDepth
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.videoeditor.ai.AutoReframeMath
import com.edipro.videoeditor.ai.DetectedFaceBox
import com.edipro.videoeditor.ai.EnhanceImageMath
import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.ai.RelightAnalysisPlan
import com.edipro.videoeditor.ai.RelightCachePolicy
import com.edipro.videoeditor.ai.RelightDepthRangeStabilizer
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.model.FaceDetectorModelVariant
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RelightPreset
import com.edipro.videoeditor.model.RifeInterpolationData
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.VideoEnhanceData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.FloatBuffer
import java.util.Locale
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared pure-JVM pixel & FFmpeg batch frame extraction utilities for all 5 Desktop Vision AI engines.
 */
object DesktopVisionHelpers {

    fun resizeArgb(src: BufferedImage, targetW: Int, targetH: Int): BufferedImage {
        val w = targetW.coerceAtLeast(1)
        val h = targetH.coerceAtLeast(1)
        if (src.width == w && src.height == h && src.type == BufferedImage.TYPE_INT_ARGB) return src
        val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = dst.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return dst
    }

    fun getPixels(img: BufferedImage): IntArray {
        val argb = DesktopMediaEngine.toArgb(img)
        val px = IntArray(argb.width * argb.height)
        argb.getRGB(0, 0, argb.width, argb.height, px, 0, argb.width)
        return px
    }

    fun fromPixels(px: IntArray, w: Int, h: Int): BufferedImage {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, w, h, px, 0, w)
        return img
    }

    /** Outcome of one FFmpeg frame extraction: the frames written, FFmpeg's exit code and the tail of its log. */
    class FrameExtraction(val frames: List<File>, val exitCode: Int, val log: String) {
        val failed: Boolean get() = exitCode != 0

        /** User-facing explanation of a failed extraction. */
        fun failureMessage(): String {
            val detail = log.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.lastOrNull()
            return if (detail.isNullOrBlank()) {
                "O FFmpeg não conseguiu extrair os quadros do vídeo (código $exitCode)."
            } else {
                "O FFmpeg não conseguiu extrair os quadros do vídeo (código $exitCode): ${detail.take(240)}"
            }
        }
    }

    /**
     * Single-pass FFmpeg sequential frame extractor — 10x faster on Intel Core i3 than per-frame seeking
     * and avoids B-frame seek glitches completely. Throws with FFmpeg's message when it fails without producing a
     * single frame; a partial extraction returns the frames it managed to write.
     */
    suspend fun extractSequenceFrames(
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        fps: Int,
        maxDim: Int,
        maxFrames: Int,
        outDir: File
    ): List<File> {
        val result = extractSequenceFramesDetailed(sourceFile, trimStartMs, trimEndMs, fps, maxDim, maxFrames, outDir)
        if (result.failed && result.frames.isEmpty()) throw IllegalStateException(result.failureMessage())
        return result.frames
    }

    /** [extractSequenceFrames] with FFmpeg's exit code and log, for callers that report coverage problems. */
    suspend fun extractSequenceFramesDetailed(
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        fps: Int,
        maxDim: Int,
        maxFrames: Int,
        outDir: File
    ): FrameExtraction = withContext(Dispatchers.IO) {
        outDir.mkdirs()
        val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 250L)
        val durSec = (safeEnd - safeStart) / 1000.0
        val scaleFilter = "fps=$fps,scale='if(gte(iw,ih),min($maxDim,iw),-2)':'if(gte(iw,ih),-2,min($maxDim,ih))'"
        val cmd = listOf(
            "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
            "-ss", String.format(Locale.US, "%.3f", safeStart / 1000.0),
            "-t", String.format(Locale.US, "%.3f", durSec),
            "-i", sourceFile.absolutePath,
            "-vf", scaleFilter,
            "-frames:v", maxFrames.toString(),
            "-q:v", "2",
            File(outDir, "frame_%05d.jpg").absolutePath
        )
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val (exitCode, log) = try {
            val bytes = proc.inputStream.readBytes()
            val code = proc.waitFor()
            code to String(bytes, Charsets.UTF_8).takeLast(4000)
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
        val frames = outDir.listFiles { f -> f.isFile && f.name.startsWith("frame_") && f.name.endsWith(".jpg") }
            ?.sortedBy { it.name }
            ?: emptyList()
        FrameExtraction(frames, exitCode, log)
    }
}

/**
 * 6. BRIA RMBG-1.4 & BiRefNet-Lite ONNX Background Removal (person + held objects) on Desktop.
 *    Saves lossless transparent PNG frames (`frameExt = "png"`) + fast box-blur JPEGs (`blur_00000.jpg`).
 */
class DesktopBgRemovalEngine(
    private val models: DesktopModelManager,
    private val cutoutsRoot: File = File(DesktopPaths.aiCacheDir, "bg_cutouts").apply { mkdirs() }
) {
    private val imageNetMean = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val imageNetStd = floatArrayOf(0.229f, 0.224f, 0.225f)

    suspend fun removeBackgroundFromPhoto(
        clipId: String,
        sourceFile: File,
        variant: BgRemovalModelVariant,
        edgeSoftness: Float,
        defaultBgMode: CutoutBackgroundMode,
        onProgress: (Float, String) -> Unit
    ): Result<BackgroundCutoutData> = withContext(Dispatchers.Default) {
        if (!models.isBgRemovalReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.10f, "Carregando foto...")
            val rawImg = ImageIO.read(sourceFile)
                ?: return@withContext Result.failure(IllegalStateException("Não foi possível ler a imagem."))
            val scaled = DesktopMediaEngine.downscaleToArgb(rawImg, 1440)

            onProgress(0.28f, "Carregando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)
            val cutoutImg = ortEnv.createSession(models.bgRemovalFile(variant).absolutePath, opts).use { session ->
                onProgress(0.55f, "Recortando pessoa e objetos com IA...")
                segmentBufferedImage(ortEnv, session, scaled, variant, edgeSoftness)
            }

            onProgress(0.84f, "Salvando recorte transparente PNG...")
            val stamp = System.currentTimeMillis()
            val cutoutFile = File(cutoutsRoot, "${clipId}_${stamp}_cutout.png")
            val blurFile = File(cutoutsRoot, "${clipId}_${stamp}_blur.jpg")
            DesktopMediaEngine.savePng(cutoutImg, cutoutFile)
            DesktopMediaEngine.saveJpeg(createBlurredImage(scaled, 720, 14), blurFile)

            onProgress(1f, "Fundo removido com sucesso!")
            Result.success(
                BackgroundCutoutData(
                    modelVariant = variant,
                    isVideoSequence = false,
                    cutoutImagePath = cutoutFile.absolutePath,
                    blurredImagePath = blurFile.absolutePath,
                    bgMode = defaultBgMode,
                    edgeSoftness = edgeSoftness,
                    frameExt = "png"
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao remover fundo da foto."))
        }
    }

    suspend fun removeBackgroundFromVideo(
        clipId: String,
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        variant: BgRemovalModelVariant,
        fps: Int,
        edgeSoftness: Float,
        defaultBgMode: CutoutBackgroundMode,
        onProgress: (Float, String) -> Unit
    ): Result<BackgroundCutoutData> = withContext(Dispatchers.Default) {
        if (!models.isBgRemovalReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        val safeFps = fps.coerceIn(8, 30)
        val seqDir = File(cutoutsRoot, "${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }
        val tmpSrcDir = File(seqDir, "_tmp_src").apply { mkdirs() }
        try {
            onProgress(0.05f, "Extraindo quadros do vídeo (${safeFps}fps)...")
            val srcFrames = DesktopVisionHelpers.extractSequenceFrames(
                sourceFile, trimStartMs, trimEndMs, safeFps, maxDim = 960, maxFrames = 1200, outDir = tmpSrcDir
            )
            if (srcFrames.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Não foi possível extrair quadros do vídeo."))
            }

            onProgress(0.12f, "Carregando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)
            var saved = 0

            ortEnv.createSession(models.bgRemovalFile(variant).absolutePath, opts).use { session ->
                srcFrames.forEachIndexed { i, frameFile ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val p = 0.14f + 0.84f * (i.toFloat() / srcFrames.size.toFloat())
                    onProgress(p, "Recortando fundo a ${safeFps}fps (quadro ${i + 1}/${srcFrames.size})...")
                    val img = runCatching { ImageIO.read(frameFile) }.getOrNull() ?: return@forEachIndexed
                    val argb = DesktopMediaEngine.toArgb(img)
                    val cutout = segmentBufferedImage(ortEnv, session, argb, variant, edgeSoftness)
                    val blurred = createBlurredImage(argb, 540, 12)
                    val idxName = String.format(Locale.US, "%05d", saved)
                    DesktopMediaEngine.savePng(cutout, File(seqDir, "cutout_$idxName.png"))
                    DesktopMediaEngine.saveJpeg(blurred, File(seqDir, "blur_$idxName.jpg"))
                    saved++
                }
            }
            tmpSrcDir.deleteRecursively()
            if (saved == 0) {
                seqDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException("Nenhum quadro pôde ser recortado."))
            }

            onProgress(1f, "Fundo removido ($saved quadros a ${safeFps}fps)!")
            Result.success(
                BackgroundCutoutData(
                    modelVariant = variant,
                    isVideoSequence = true,
                    frameDir = seqDir.absolutePath,
                    frameFps = safeFps,
                    frameCount = saved,
                    sourceTrimStartMs = trimStartMs,
                    bgMode = defaultBgMode,
                    edgeSoftness = edgeSoftness,
                    frameExt = "png"
                )
            )
        } catch (ce: CancellationException) {
            runCatching { seqDir.deleteRecursively() }
            throw ce
        } catch (t: Throwable) {
            runCatching { seqDir.deleteRecursively() }
            Result.failure(IllegalStateException(t.message ?: "Erro ao recortar fundo do vídeo."))
        } finally {
            runCatching { tmpSrcDir.deleteRecursively() }
        }
    }

    private fun segmentBufferedImage(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        src: BufferedImage,
        variant: BgRemovalModelVariant,
        edgeSoftness: Float
    ): BufferedImage {
        val sz = variant.inputSize
        val resized = DesktopVisionHelpers.resizeArgb(src, sz, sz)
        val resizedPx = DesktopVisionHelpers.getPixels(resized)
        val nchw = pixelsToNormalizedNchw(resizedPx, sz, sz, variant.useImageNetNorm)

        val inputName = session.inputNames.firstOrNull() ?: "input"
        val rawMask = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), longArrayOf(1L, 3L, sz.toLong(), sz.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                val fb = (res[0] as OnnxTensor).floatBuffer
                FloatArray(sz * sz).also { fb.get(it, 0, min(sz * sz, fb.remaining())) }
            }
        }

        val matte = rawMaskToAlphaMatte(rawMask, variant.applySigmoid, edgeSoftness)
        val origPx = DesktopVisionHelpers.getPixels(src)
        val outPx = applyAlphaMatteBilinear(origPx, src.width, src.height, matte, sz, sz)
        return DesktopVisionHelpers.fromPixels(outPx, src.width, src.height)
    }

    private fun pixelsToNormalizedNchw(argb: IntArray, w: Int, h: Int, useImageNet: Boolean): FloatArray {
        val plane = w * h
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        if (useImageNet) {
            val m0 = imageNetMean[0]; val m1 = imageNetMean[1]; val m2 = imageNetMean[2]
            val s0 = 1f / imageNetStd[0]; val s1 = 1f / imageNetStd[1]; val s2 = 1f / imageNetStd[2]
            for (i in 0 until plane) {
                val p = argb[i]
                out[i] = (((p ushr 16) and 0xFF) * inv255 - m0) * s0
                out[plane + i] = (((p ushr 8) and 0xFF) * inv255 - m1) * s1
                out[2 * plane + i] = ((p and 0xFF) * inv255 - m2) * s2
            }
        } else {
            for (i in 0 until plane) {
                val p = argb[i]
                out[i] = ((p ushr 16) and 0xFF) * inv255 - 0.5f
                out[plane + i] = ((p ushr 8) and 0xFF) * inv255 - 0.5f
                out[2 * plane + i] = (p and 0xFF) * inv255 - 0.5f
            }
        }
        return out
    }

    private fun rawMaskToAlphaMatte(rawMask: FloatArray, applySigmoid: Boolean, edgeSoftness: Float): FloatArray {
        val n = rawMask.size
        val matte = FloatArray(n)
        if (applySigmoid) {
            for (i in 0 until n) {
                val x = rawMask[i].coerceIn(-20f, 20f)
                matte[i] = (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()
            }
        } else {
            var minV = Float.POSITIVE_INFINITY
            var maxV = Float.NEGATIVE_INFINITY
            for (v in rawMask) { if (v < minV) minV = v; if (v > maxV) maxV = v }
            val span = (maxV - minV).coerceAtLeast(1e-6f)
            for (i in 0 until n) matte[i] = ((rawMask[i] - minV) / span).coerceIn(0f, 1f)
        }
        val soft = edgeSoftness.coerceIn(0.02f, 1.0f)
        val halfBand = 0.06f + 0.34f * soft
        val low = (0.48f - halfBand).coerceIn(0.01f, 0.45f)
        val high = (0.52f + halfBand).coerceIn(0.55f, 0.99f)
        val invBand = 1f / (high - low).coerceAtLeast(1e-4f)
        for (i in 0 until n) {
            val t = ((matte[i] - low) * invBand).coerceIn(0f, 1f)
            matte[i] = t * t * (3f - 2f * t)
        }
        return matte
    }

    private fun applyAlphaMatteBilinear(orig: IntArray, origW: Int, origH: Int, mask: FloatArray, maskW: Int, maskH: Int): IntArray {
        val out = IntArray(origW * origH)
        val scaleX = (maskW - 1).toFloat() / max(1, origW - 1).toFloat()
        val scaleY = (maskH - 1).toFloat() / max(1, origH - 1).toFloat()
        for (y in 0 until origH) {
            val fy = y * scaleY
            val y0 = floor(fy).toInt().coerceIn(0, maskH - 1)
            val y1 = min(y0 + 1, maskH - 1)
            val wy = fy - y0
            val r0 = y0 * maskW; val r1 = y1 * maskW; val dstRow = y * origW
            for (x in 0 until origW) {
                val fx = x * scaleX
                val x0 = floor(fx).toInt().coerceIn(0, maskW - 1)
                val x1 = min(x0 + 1, maskW - 1)
                val wx = fx - x0
                val top = mask[r0 + x0] + (mask[r0 + x1] - mask[r0 + x0]) * wx
                val bot = mask[r1 + x0] + (mask[r1 + x1] - mask[r1 + x0]) * wx
                val alpha = ((top + (bot - top) * wy).coerceIn(0f, 1f) * 255f).roundToInt()
                out[dstRow + x] = (alpha shl 24) or (orig[dstRow + x] and 0x00FFFFFF)
            }
        }
        return out
    }

    private fun createBlurredImage(src: BufferedImage, maxDim: Int, radius: Int): BufferedImage {
        val small = DesktopMediaEngine.downscaleToArgb(src, maxDim)
        val w = small.width; val h = small.height
        val px = DesktopVisionHelpers.getPixels(small)
        val temp = IntArray(w * h); val out = IntArray(w * h)
        val div = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var rS = 0; var gS = 0; var bS = 0
            for (k in -radius..radius) {
                val p = px[row + k.coerceIn(0, w - 1)]
                rS += (p ushr 16) and 0xFF; gS += (p ushr 8) and 0xFF; bS += p and 0xFF
            }
            for (x in 0 until w) {
                temp[row + x] = (0xFF shl 24) or ((rS / div) shl 16) or ((gS / div) shl 8) or (bS / div)
                val rem = px[row + (x - radius).coerceIn(0, w - 1)]
                val add = px[row + (x + radius + 1).coerceIn(0, w - 1)]
                rS += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
                gS += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
                bS += (add and 0xFF) - (rem and 0xFF)
            }
        }
        for (x in 0 until w) {
            var rS = 0; var gS = 0; var bS = 0
            for (k in -radius..radius) {
                val p = temp[k.coerceIn(0, h - 1) * w + x]
                rS += (p ushr 16) and 0xFF; gS += (p ushr 8) and 0xFF; bS += p and 0xFF
            }
            for (y in 0 until h) {
                out[y * w + x] = (0xFF shl 24) or ((rS / div) shl 16) or ((gS / div) shl 8) or (bS / div)
                val rem = temp[(y - radius).coerceIn(0, h - 1) * w + x]
                val add = temp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                rS += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
                gS += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
                bS += (add and 0xFF) - (rem and 0xFF)
            }
        }
        return DesktopVisionHelpers.fromPixels(out, w, h)
    }
}

/**
 * 7. RIFE v4.17 Lite & v4.26 Full ONNX Optical-Flow Interpolation (Slow-Mo + 30/60/120fps Boost).
 */
class DesktopRifeEngine(
    private val models: DesktopModelManager,
    private val cacheRoot: File = File(DesktopPaths.aiCacheDir, "rife_frames").apply { mkdirs() }
) {
    suspend fun interpolateClip(
        clipId: String,
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        speedAutomation: SpeedAutomation,
        projectSpeedMultiplier: Float,
        variant: RifeModelVariant,
        outputFps: Int,
        isFpsBoostMode: Boolean,
        onProgress: (Float, String) -> Unit
    ): Result<RifeInterpolationData> = withContext(Dispatchers.Default) {
        if (!models.isRifeReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        val seqDir = File(cacheRoot, "${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }
        val tmpSrcDir = File(seqDir, "_tmp_src").apply { mkdirs() }
        try {
            val probe = DesktopMediaEngine.probeMedia(sourceFile)
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 300L)
            val rawDurMs = safeEnd - safeStart
            val safeOutFps = outputFps.coerceIn(20, 120)
            val outputDurMs = speedAutomation.computeOutputDurationMs(rawDurMs, projectSpeedMultiplier)
            val totalOutFrames = max(2, ((outputDurMs * safeOutFps) / 1000L).toInt()).coerceAtMost(2400)
            val srcFps = if (isFpsBoostMode) probe.fps.roundToInt().coerceIn(15, min(60, safeOutFps)) else probe.fps.roundToInt().coerceIn(15, 30)

            onProgress(0.05f, "Extraindo quadros originais do vídeo (${srcFps}fps)...")
            val srcFiles = DesktopVisionHelpers.extractSequenceFrames(
                sourceFile, safeStart, safeEnd, srcFps, maxDim = 720, maxFrames = 900, outDir = tmpSrcDir
            )
            if (srcFiles.size < 2) {
                return@withContext Result.failure(IllegalStateException("Vídeo curto demais para interpolação RIFE."))
            }

            val firstImg = DesktopMediaEngine.toArgb(ImageIO.read(srcFiles.first()))
            val targetW = (firstImg.width / 2 * 2).coerceAtLeast(16)
            val targetH = (firstImg.height / 2 * 2).coerceAtLeast(16)
            val srcCount = srcFiles.size
            val srcFrameStepMs = rawDurMs.toDouble() / (srcCount - 1).coerceAtLeast(1).toDouble()

            val lruCache = object : LinkedHashMap<Int, IntArray>(12, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, IntArray>?): Boolean = size > 10
            }
            fun loadSrcPixels(idx: Int): IntArray {
                val c = idx.coerceIn(0, srcCount - 1)
                lruCache[c]?.let { return it }
                val img = ImageIO.read(srcFiles[c])
                val sized = DesktopVisionHelpers.resizeArgb(img, targetW, targetH)
                val px = DesktopVisionHelpers.getPixels(sized)
                lruCache[c] = px
                return px
            }

            onProgress(0.10f, "Carregando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)
            val stagePrefix = if (isFpsBoostMode) "Subindo para ${safeOutFps}fps com ${variant.shortLabel}" else "Gerando câmera lenta suave com ${variant.shortLabel}"

            ortEnv.createSession(models.rifeFile(variant).absolutePath, opts).use { session ->
                for (outIdx in 0 until totalOutFrames) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val frac = 0.12f + 0.86f * (outIdx.toFloat() / totalOutFrames.toFloat())
                    onProgress(frac, "$stagePrefix (${outIdx + 1}/$totalOutFrames)...")

                    val outMs = ((outIdx.toDouble() * outputDurMs.toDouble()) / totalOutFrames.toDouble()).toLong()
                    val srcLocalMs = speedAutomation.mapOutputToSourceMs(outMs, rawDurMs, projectSpeedMultiplier)
                    val exactSrc = srcLocalMs.toDouble() / srcFrameStepMs.coerceAtLeast(1.0)
                    val idxA = exactSrc.toInt().coerceIn(0, srcCount - 1)
                    val idxB = min(idxA + 1, srcCount - 1)
                    val alpha = (exactSrc - idxA).toFloat().coerceIn(0f, 1f)

                    val pxA = loadSrcPixels(idxA)
                    val finalPx = if (idxA == idxB || alpha < 0.05f) {
                        pxA
                    } else if (alpha > 0.95f) {
                        loadSrcPixels(idxB)
                    } else {
                        val pxB = loadSrcPixels(idxB)
                        val diff = meanAbsDiff(pxA, pxB)
                        if (diff > 0.28f) {
                            if (alpha < 0.5f) pxA else pxB
                        } else if (diff < 0.002f) {
                            pxA
                        } else {
                            val synth = runCatching {
                                synthesizeRife(ortEnv, session, variant, pxA, pxB, targetW, targetH, alpha)
                            }.getOrNull()
                            if (synth != null && isColorConsistent(synth, pxA, pxB)) synth else blendPixels(pxA, pxB, alpha)
                        }
                    }

                    val outImg = DesktopVisionHelpers.fromPixels(finalPx, targetW, targetH)
                    DesktopMediaEngine.saveJpeg(outImg, File(seqDir, "rife_${String.format(Locale.US, "%05d", outIdx)}.jpg"))
                }
            }
            tmpSrcDir.deleteRecursively()

            val doneMsg = if (isFpsBoostMode) "Vídeo elevado para ${safeOutFps}fps ($totalOutFrames quadros)!" else "Câmera lenta suave pronta ($totalOutFrames quadros a ${safeOutFps}fps)!"
            onProgress(1f, doneMsg)
            Result.success(
                RifeInterpolationData(
                    modelVariant = variant,
                    frameDir = seqDir.absolutePath,
                    outputFps = safeOutFps,
                    frameCount = totalOutFrames,
                    outputDurationMs = outputDurMs
                )
            )
        } catch (ce: CancellationException) {
            runCatching { seqDir.deleteRecursively() }
            throw ce
        } catch (t: Throwable) {
            runCatching { seqDir.deleteRecursively() }
            Result.failure(IllegalStateException(t.message ?: "Erro ao gerar quadros com RIFE."))
        } finally {
            runCatching { tmpSrcDir.deleteRecursively() }
        }
    }

    private fun synthesizeRife(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        variant: RifeModelVariant,
        pxA: IntArray,
        pxB: IntArray,
        origW: Int,
        origH: Int,
        timestep: Float
    ): IntArray {
        val padW = ((origW + variant.padAlign - 1) / variant.padAlign) * variant.padAlign
        val padH = ((origH + variant.padAlign - 1) / variant.padAlign) * variant.padAlign
        val nchwA = pixelsToRgb01Nchw(pxA, origW, origH, padW, padH)
        val nchwB = pixelsToRgb01Nchw(pxB, origW, origH, padW, padH)

        val resNchw = if (variant.supportsArbitraryTimestep) {
            runRifeStep(ortEnv, session, nchwA, nchwB, padW, padH, timestep)
        } else {
            val mid = runRifeStep(ortEnv, session, nchwA, nchwB, padW, padH, 0.5f)
            when {
                abs(timestep - 0.5f) <= 0.14f -> mid
                timestep < 0.5f -> runRifeStep(ortEnv, session, nchwA, mid, padW, padH, 0.5f)
                else -> runRifeStep(ortEnv, session, mid, nchwB, padW, padH, 0.5f)
            }
        }
        return rgb01NchwToPixels(resNchw, origW, origH, padW, padH)
    }

    private fun runRifeStep(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        nchw0: FloatArray,
        nchw1: FloatArray,
        padW: Int,
        padH: Int,
        timestep: Float
    ): FloatArray {
        val shape = longArrayOf(1L, 3L, padH.toLong(), padW.toLong())
        val names = session.inputNames.toList()
        val map = mutableMapOf<String, OnnxTensor>()
        try {
            val n0 = names.firstOrNull { it.contains("0") } ?: names.getOrElse(0) { "img0" }
            val n1 = names.firstOrNull { it.contains("1") } ?: names.getOrElse(1) { "img1" }
            map[n0] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw0), shape)
            map[n1] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw1), shape)
            names.firstOrNull { it.contains("time", ignoreCase = true) }?.let {
                map[it] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(timestep)), longArrayOf(1L))
            }
            names.firstOrNull { it.contains("scale", ignoreCase = true) }?.let {
                map[it] = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(1.0f)), longArrayOf(1L))
            }
            return session.run(map).use { res ->
                val fb = (res[0] as OnnxTensor).floatBuffer
                val expected = 3 * padH * padW
                FloatArray(expected).also { fb.get(it, 0, min(expected, fb.remaining())) }
            }
        } finally {
            map.values.forEach { runCatching { it.close() } }
        }
    }

    private fun pixelsToRgb01Nchw(px: IntArray, origW: Int, origH: Int, padW: Int, padH: Int): FloatArray {
        val plane = padW * padH
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        for (y in 0 until padH) {
            val sy = min(y, origH - 1) * origW
            val dy = y * padW
            for (x in 0 until padW) {
                val p = px[sy + min(x, origW - 1)]
                val idx = dy + x
                out[idx] = ((p ushr 16) and 0xFF) * inv255
                out[plane + idx] = ((p ushr 8) and 0xFF) * inv255
                out[2 * plane + idx] = (p and 0xFF) * inv255
            }
        }
        return out
    }

    private fun rgb01NchwToPixels(nchw: FloatArray, origW: Int, origH: Int, padW: Int, padH: Int): IntArray {
        val plane = padW * padH
        val out = IntArray(origW * origH)
        for (y in 0 until origH) {
            val sr = y * padW; val dr = y * origW
            for (x in 0 until origW) {
                val idx = sr + x
                val r = (nchw[idx].coerceIn(0f, 1f) * 255f).roundToInt()
                val g = (nchw[plane + idx].coerceIn(0f, 1f) * 255f).roundToInt()
                val b = (nchw[2 * plane + idx].coerceIn(0f, 1f) * 255f).roundToInt()
                out[dr + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun meanAbsDiff(a: IntArray, b: IntArray): Float {
        val len = min(a.size, b.size)
        if (len == 0) return 0f
        val stride = max(1, len / 4096)
        var sum = 0.0; var cnt = 0; var i = 0
        while (i < len) {
            val pa = a[i]; val pb = b[i]
            sum += (abs(((pa ushr 16) and 0xFF) - ((pb ushr 16) and 0xFF)) +
                abs(((pa ushr 8) and 0xFF) - ((pb ushr 8) and 0xFF)) +
                abs((pa and 0xFF) - (pb and 0xFF))) / (3.0 * 255.0)
            cnt++; i += stride
        }
        return if (cnt > 0) (sum / cnt).toFloat() else 0f
    }

    private fun isColorConsistent(c: IntArray, a: IntArray, b: IntArray): Boolean {
        val stride = max(1, c.size / 4096)
        var rA = 0.0; var gA = 0.0; var bA = 0.0
        var rB = 0.0; var gB = 0.0; var bB = 0.0
        var rC = 0.0; var gC = 0.0; var bC = 0.0
        var cnt = 0; var i = 0
        while (i < c.size) {
            val pa = a[i]; val pb = b[i]; val pc = c[i]
            rA += (pa ushr 16) and 0xFF; gA += (pa ushr 8) and 0xFF; bA += pa and 0xFF
            rB += (pb ushr 16) and 0xFF; gB += (pb ushr 8) and 0xFF; bB += pb and 0xFF
            rC += (pc ushr 16) and 0xFF; gC += (pc ushr 8) and 0xFF; bC += pc and 0xFF
            cnt++; i += stride
        }
        val n = cnt * 255.0
        val d = 0.14
        return (rC / n) in (min(rA, rB) / n - d)..(max(rA, rB) / n + d) &&
            (gC / n) in (min(gA, gB) / n - d)..(max(gA, gB) / n + d) &&
            (bC / n) in (min(bA, bB) / n - d)..(max(bA, bB) / n + d)
    }

    private fun blendPixels(a: IntArray, b: IntArray, alpha: Float): IntArray {
        val t = alpha.coerceIn(0f, 1f); val inv = 1f - t
        return IntArray(min(a.size, b.size)) { i ->
            val pa = a[i]; val pb = b[i]
            val r = (((pa ushr 16) and 0xFF) * inv + ((pb ushr 16) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            val g = (((pa ushr 8) and 0xFF) * inv + ((pb ushr 8) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            val bl = ((pa and 0xFF) * inv + (pb and 0xFF) * t).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        }
    }
}

/**
 * 8. Depth Anything V2 Small (INT8/FP16) ONNX 3D Relight Depth Analyzer on Desktop.
 *
 * Depth is stored as 16-bit PNGs ([DesktopRelightDepth.writeDepthPng]). Videos are analysed over the whole trimmed
 * clip (the analysis fps drops for long clips instead of cutting the end), the depth range is stabilised over time
 * so the relief does not pulse, and unreadable frames repeat the previous depth so indices stay aligned with time.
 */
class DesktopRelightEngine(
    private val models: DesktopModelManager,
    private val cacheRoot: File = File(DesktopPaths.aiCacheDir, "ai_relight").apply { mkdirs() }
) {
    companion object {
        /** Inference size (long side) for photos: the detail the renderer needs when zoomed in. */
        const val PHOTO_INFER_DIM = 518

        /**
         * Inference size for video frames: 392 px, as on Android. At 518 px a whole-clip analysis took about twice as
         * long (84 s instead of 43 s for a 6 s clip at 20 fps); the depth is blended between analysed frames anyway.
         */
        const val VIDEO_INFER_DIM = 392

        /**
         * Inference size for long clips (more frames than [RelightAnalysisPlan.TARGET_MAX_FRAMES] even at the minimum
         * fps): ~1.7x faster and ~1.7x smaller depth files, the size Android uses for every video.
         */
        const val VIDEO_INFER_DIM_LONG = 392

        /** Long side of the frames FFmpeg extracts for the analysis (larger than the inference size). */
        const val VIDEO_FRAME_MAX_DIM = 720

        /** Absolute safety cap (5 min at 12 fps). */
        const val HARD_MAX_FRAMES = 3600

        /** Analysis fps covering the whole clip (see [RelightAnalysisPlan.fps]). */
        fun analysisFps(selectedFps: Int, durationMs: Long): Int = RelightAnalysisPlan.fps(selectedFps, durationMs)

        /** Frames needed to cover the clip at [fps], capped at [HARD_MAX_FRAMES]. */
        fun analysisFrameBudget(fps: Int, durationMs: Long): Int =
            RelightAnalysisPlan.frameCount(fps, durationMs, HARD_MAX_FRAMES)

        /** Inference size of a video analysis with [frameBudget] frames. */
        fun videoInferDim(frameBudget: Int): Int =
            if (frameBudget > RelightAnalysisPlan.TARGET_MAX_FRAMES) VIDEO_INFER_DIM_LONG else VIDEO_INFER_DIM

        /** Short pt-BR estimate of the time left ("faltam ~3 min"), or "" before there is enough data. */
        fun remainingLabel(done: Int, total: Int, elapsedMs: Long): String {
            if (done < 2 || total <= done || elapsedMs <= 0L) return ""
            val leftMs = elapsedMs.toDouble() / done * (total - done)
            val sec = (leftMs / 1000.0).toLong()
            return when {
                sec < 60 -> " · faltam ~${maxOf(5L, (sec + 4) / 5 * 5)} s"
                sec < 3600 -> " · faltam ~${(sec + 30) / 60} min"
                else -> " · faltam ~${sec / 3600} h ${((sec % 3600) + 30) / 60} min"
            }
        }
    }

    suspend fun analyzePhotoDepth(
        clipId: String,
        sourceFile: File,
        variant: RelightDepthModelVariant,
        existingConfig: RelightData?,
        onProgress: (Float, String) -> Unit
    ): Result<RelightData> = withContext(Dispatchers.Default) {
        if (!models.isRelightDepthReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.10f, "Carregando foto para mapeamento 3D...")
            val raw = ImageIO.read(sourceFile) ?: return@withContext Result.failure(IllegalStateException("Erro ao abrir foto."))
            val srgb = DesktopMediaEngine.downscaleToArgb(raw, 1080)

            onProgress(0.28f, "Carregando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)
            val (rawDepth, dw, dh) = ortEnv.createSession(models.relightDepthFile(variant).absolutePath, opts).use { session ->
                onProgress(0.55f, "Estimando profundidade 3D da cena...")
                inferRawDepth(ortEnv, session, srgb, maxInferDim = PHOTO_INFER_DIM)
            }
            val depthGrid = Relight3DRenderer.normalizeAndSmoothDepth(rawDepth, dw, dh)

            onProgress(0.85f, "Salvando mapa de profundidade 3D...")
            val outDir = File(cacheRoot, "${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }
            runCatching { DesktopRelightDepth.sweepAnalysisCache(cacheRoot, setOf(outDir.name)) }
            val depthFile = File(outDir, "depth_photo.png")
            DesktopRelightDepth.writeDepthPng(depthGrid, dw, dh, depthFile)

            val base = existingConfig ?: RelightData(lights = RelightPreset.STUDIO_FACE.createLights())
            onProgress(1f, "Mapa 3D pronto! Arraste as luzes no vídeo.")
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
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao analisar profundidade 3D da foto."))
        }
    }

    suspend fun analyzeVideoDepth(
        clipId: String,
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        variant: RelightDepthModelVariant,
        fps: Int,
        existingConfig: RelightData?,
        onProgress: (Float, String) -> Unit
    ): Result<RelightData> = withContext(Dispatchers.Default) {
        if (!models.isRelightDepthReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 250L)
        val durationMs = safeEnd - safeStart
        val safeFps = analysisFps(fps, durationMs)
        val frameBudget = analysisFrameBudget(safeFps, durationMs)
        val seqDir = File(cacheRoot, "${clipId}_${System.currentTimeMillis()}").apply { mkdirs() }
        val tmpDir = File(seqDir, RelightCachePolicy.TEMP_FOLDER_NAME).apply { mkdirs() }
        runCatching { DesktopRelightDepth.sweepAnalysisCache(cacheRoot, setOf(seqDir.name)) }
        val inferDim = videoInferDim(frameBudget)
        try {
            onProgress(0.05f, "Extraindo quadros do vídeo (${safeFps} fps)...")
            val extraction = DesktopVisionHelpers.extractSequenceFramesDetailed(
                sourceFile, safeStart, safeEnd, safeFps,
                maxDim = VIDEO_FRAME_MAX_DIM, maxFrames = frameBudget, outDir = tmpDir
            )
            val srcFiles = extraction.frames
            if (srcFiles.isEmpty()) {
                val message = if (extraction.failed) extraction.failureMessage() else "Não foi possível extrair quadros do vídeo."
                return@withContext Result.failure(IllegalStateException(message))
            }

            onProgress(0.10f, "Carregando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 4)
            val stabilizer = RelightDepthRangeStabilizer(radiusFrames = RelightAnalysisPlan.stabilizerRadius(safeFps))
            var pendingLeadingFailures = 0
            var goodFrames = 0

            fun store(frames: List<RelightDepthRangeStabilizer.Frame>) {
                for (f in frames) {
                    val name = String.format(Locale.US, "depth_%05d.png", f.index)
                    DesktopRelightDepth.writeDepthPng(f.depth01, f.width, f.height, File(seqDir, name))
                }
            }

            ortEnv.createSession(models.relightDepthFile(variant).absolutePath, opts).use { session ->
                val loopStart = System.currentTimeMillis()
                srcFiles.forEachIndexed { i, frameFile ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val p = 0.12f + 0.86f * (i.toFloat() / srcFiles.size.toFloat())
                    val eta = remainingLabel(i, srcFiles.size, System.currentTimeMillis() - loopStart)
                    onProgress(p, "Mapeando profundidade 3D (${i + 1}/${srcFiles.size} a ${safeFps} fps)$eta")
                    val img = runCatching { ImageIO.read(frameFile) }.getOrNull()
                    if (img == null) {
                        // Keep indices aligned with time: repeat the previous depth (or the first good one later).
                        if (stabilizer.hasFrame) store(stabilizer.pushRepeat()) else pendingLeadingFailures++
                        return@forEachIndexed
                    }
                    val (rawDepth, dw, dh) = inferRawDepth(ortEnv, session, DesktopMediaEngine.toArgb(img), maxInferDim = inferDim)
                    repeat(pendingLeadingFailures + 1) { store(stabilizer.push(rawDepth, dw, dh)) }
                    pendingLeadingFailures = 0
                    goodFrames++
                    frameFile.delete()
                }
                if (goodFrames > 0) store(stabilizer.finish())
            }
            if (goodFrames > 0) runCatching { File(seqDir, RelightCachePolicy.COMPLETE_MARKER_NAME).createNewFile() }
            tmpDir.deleteRecursively()
            if (goodFrames == 0) {
                seqDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException("Nenhum quadro 3D pôde ser processado."))
            }
            val frameCount = stabilizer.pushedCount

            val base = existingConfig ?: RelightData(lights = RelightPreset.STUDIO_FACE.createLights())
            onProgress(1f, "Profundidade 3D pronta ($frameCount quadros a ${safeFps} fps)!")
            Result.success(
                base.copy(
                    enabled = true,
                    hasAiDepthMap = true,
                    modelVariant = variant,
                    isVideoSequence = true,
                    depthImagePath = null,
                    frameDir = seqDir.absolutePath,
                    frameFps = safeFps,
                    frameCount = frameCount,
                    startFrameIndex = 0,
                    sourceTrimStartMs = safeStart
                )
            )
        } catch (ce: CancellationException) {
            runCatching { seqDir.deleteRecursively() }
            throw ce
        } catch (t: Throwable) {
            runCatching { seqDir.deleteRecursively() }
            Result.failure(IllegalStateException(t.message ?: "Erro ao analisar profundidade 3D do vídeo."))
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    /** Runs the depth model on [img] (resized to a multiple of 14, long side [maxInferDim]); returns the raw output. */
    private fun inferRawDepth(ortEnv: OrtEnvironment, session: OrtSession, img: BufferedImage, maxInferDim: Int): Triple<FloatArray, Int, Int> {
        val (inW, inH) = Relight3DRenderer.computeDepthInferenceSize(img.width, img.height, maxInferDim)
        val resized = DesktopVisionHelpers.resizeArgb(img, inW, inH)
        val pixels = DesktopVisionHelpers.getPixels(resized)
        val nchw = Relight3DRenderer.preprocessRgbToImageNetNchw(pixels, inW, inH)
        val inName = session.inputNames.first()
        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), longArrayOf(1L, 3L, inH.toLong(), inW.toLong())).use { inp ->
            session.run(mapOf(inName to inp)).use { result ->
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
}

/**
 * 9a. Real-ESRGAN General x4v3 & Swin2SR Lightweight x2 Tiled ONNX Super-Resolution on Desktop.
 *     Saves crisp PNG frames (`frameExt = "png"`) with zero tiling seams.
 */
class DesktopSuperResEngine(
    private val models: DesktopModelManager,
    private val cacheRoot: File = File(DesktopPaths.aiCacheDir, "enhanced").apply { mkdirs() }
) {
    suspend fun upscalePhoto(
        sourceFile: File,
        variant: SuperResModelVariant,
        existingConfig: VideoEnhanceData?,
        onProgress: (Float, String) -> Unit
    ): Result<VideoEnhanceData> = withContext(Dispatchers.Default) {
        if (!models.isSuperResReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.06f, "Carregando foto original...")
            val raw = ImageIO.read(sourceFile) ?: return@withContext Result.failure(IllegalStateException("Erro ao abrir foto."))
            val input = DesktopMediaEngine.downscaleToArgb(raw, variant.maxPhotoInputDim)

            onProgress(0.14f, "Inicializando ${variant.shortLabel} ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)
            val upscaled = ortEnv.createSession(models.superResFile(variant).absolutePath, opts).use { session ->
                upscaleTiled(ortEnv, session, input, variant) { p ->
                    onProgress(0.16f + p * 0.78f, "Reconstruindo detalhes com ${variant.shortLabel} (${(p * 100).roundToInt()}%)...")
                }
            }

            onProgress(0.95f, "Salvando imagem em alta definição...")
            val outDir = File(cacheRoot, UUID.randomUUID().toString()).apply { mkdirs() }
            val outFile = File(outDir, "upscaled_photo.png")
            DesktopMediaEngine.savePng(upscaled, outFile)

            val base = existingConfig ?: VideoEnhanceData()
            onProgress(1f, "Foto melhorada com ${variant.shortLabel}!")
            Result.success(
                base.copy(
                    enabled = true,
                    upscaleVariant = variant,
                    isVideoSequence = false,
                    upscaledImagePath = outFile.absolutePath,
                    frameDir = null,
                    frameCount = 0,
                    frameExt = "png"
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao aplicar Super-Resolução IA na foto."))
        }
    }

    suspend fun upscaleVideo(
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        videoFps: Int,
        variant: SuperResModelVariant,
        existingConfig: VideoEnhanceData?,
        onProgress: (Float, String) -> Unit
    ): Result<VideoEnhanceData> = withContext(Dispatchers.Default) {
        if (!models.isSuperResReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 100L)
        val safeFps = videoFps.coerceIn(6, 24)
        val outDir = File(cacheRoot, UUID.randomUUID().toString()).apply { mkdirs() }
        val tmpDir = File(outDir, "_tmp_src").apply { mkdirs() }
        try {
            onProgress(0.05f, "Extraindo quadros do vídeo (${safeFps}fps)...")
            val srcFiles = DesktopVisionHelpers.extractSequenceFrames(
                sourceFile, safeStart, safeEnd, safeFps, maxDim = variant.maxVideoInputDim, maxFrames = 720, outDir = tmpDir
            )
            if (srcFiles.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Não foi possível extrair quadros do vídeo."))
            }

            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)
            var saved = 0
            ortEnv.createSession(models.superResFile(variant).absolutePath, opts).use { session ->
                srcFiles.forEachIndexed { i, frameFile ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val img = runCatching { ImageIO.read(frameFile) }.getOrNull() ?: return@forEachIndexed
                    val upscaled = upscaleTiled(ortEnv, session, DesktopMediaEngine.toArgb(img), variant) {}
                    DesktopMediaEngine.savePng(upscaled, File(outDir, "sr_${String.format(Locale.US, "%05d", saved)}.png"))
                    saved++
                    val p = 0.08f + 0.90f * ((i + 1).toFloat() / srcFiles.size.toFloat())
                    onProgress(p, "Upscale ${variant.shortLabel}: quadro ${i + 1}/${srcFiles.size}...")
                }
            }
            tmpDir.deleteRecursively()
            if (saved == 0) {
                outDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException("Nenhum quadro melhorado foi gerado."))
            }

            val base = existingConfig ?: VideoEnhanceData()
            onProgress(1f, "Vídeo melhorado ($saved quadros HD)!")
            Result.success(
                base.copy(
                    enabled = true,
                    upscaleVariant = variant,
                    isVideoSequence = true,
                    upscaledImagePath = null,
                    frameDir = outDir.absolutePath,
                    frameFps = safeFps,
                    frameCount = saved,
                    sourceTrimStartMs = safeStart,
                    frameExt = "png"
                )
            )
        } catch (ce: CancellationException) {
            runCatching { outDir.deleteRecursively() }
            throw ce
        } catch (t: Throwable) {
            runCatching { outDir.deleteRecursively() }
            Result.failure(IllegalStateException(t.message ?: "Erro ao melhorar vídeo com Super-Resolução IA."))
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    private suspend fun upscaleTiled(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        source: BufferedImage,
        variant: SuperResModelVariant,
        onTileProgress: (Float) -> Unit
    ): BufferedImage {
        val w = source.width; val h = source.height
        val srcArgb = DesktopVisionHelpers.getPixels(source)
        val scale = variant.scaleFactor; val tileSize = variant.tileSize; val overlap = variant.tileOverlap
        val tiles = EnhanceImageMath.computeTileGrid(w, h, tileSize, overlap)
        val outW = w * scale; val outH = h * scale; val outLen = outW * outH
        val accR = FloatArray(outLen); val accG = FloatArray(outLen); val accB = FloatArray(outLen); val accW = FloatArray(outLen)
        val inName = session.inputNames.first()
        val expectedFloats = 3 * (tileSize * scale) * (tileSize * scale)

        tiles.forEachIndexed { idx, tile ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val nchw = EnhanceImageMath.extractTileToNchw(srcArgb, w, h, tile, tileSize)
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), longArrayOf(1L, 3L, tileSize.toLong(), tileSize.toLong())).use { inp ->
                session.run(mapOf(inName to inp)).use { result ->
                    val fb = (result[0] as OnnxTensor).floatBuffer
                    val tileOut = FloatArray(fb.remaining())
                    fb.get(tileOut)
                    if (tileOut.size >= expectedFloats) {
                        EnhanceImageMath.accumulateUpscaledTile(tileOut, tile, tileSize, scale, overlap, outW, outH, accR, accG, accB, accW)
                    }
                }
            }
            onTileProgress((idx + 1).toFloat() / tiles.size.toFloat())
        }
        return DesktopVisionHelpers.fromPixels(EnhanceImageMath.finalizeAccumulatedArgb(accR, accG, accB, accW), outW, outH)
    }
}

/**
 * 9b. OpenCV YuNet ONNX Auto-Reframe & Face Tracking engine with gimbal smoothing on Desktop.
 */
class DesktopAutoReframeEngine(
    private val models: DesktopModelManager
) {
    suspend fun trackClip(
        sourceFile: File,
        isVideo: Boolean,
        trimStartMs: Long,
        trimEndMs: Long,
        smoothness: ReframeSmoothness,
        framingMode: ReframeFramingMode,
        existingManualZoom: Float = 1.0f,
        mapSourceToOutputMs: (Long) -> Long = { it },
        onProgress: (Float, String) -> Unit
    ): Result<AutoReframeData> = withContext(Dispatchers.Default) {
        if (!models.isYuNetReady()) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo YuNet Face IA (0,23 MB) primeiro."))
        }
        val variant = FaceDetectorModelVariant.YUNET_2023MAR
        val inputSize = variant.inputSize
        try {
            onProgress(0.05f, "Carregando YuNet Face IA ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2, optLevel = OrtSession.SessionOptions.OptLevel.NO_OPT)

            ortEnv.createSession(models.yuNetFile(variant).absolutePath, opts).use { session ->
                if (!isVideo) {
                    onProgress(0.30f, "Detectando rosto na foto...")
                    val img = ImageIO.read(sourceFile)
                        ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir a foto."))
                    val faces = detectFaces(ortEnv, session, img, inputSize)
                    val best = AutoReframeMath.pickPrimaryTrackedFace(faces, 0.5f, 0.45f)
                    val (fx, fy, zoom) = if (best != null) computePoseFromFace(best, framingMode) else Triple(0.5f, 0.48f, 1.0f)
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

                val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
                val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 200L)
                val rawDurMs = safeEnd - safeStart
                val sampleCount = ((rawDurMs / 400L).toInt() + 1).coerceIn(6, 150)

                val rawKeyframes = ArrayList<ReframeKeyframe>(sampleCount)
                var facesFound = 0
                var prevLuma: ByteArray? = null
                val motionW = 96; val motionH = 54
                var lastX = 0.5f; var lastY = 0.46f; var lastZ = 1.0f

                for (i in 0 until sampleCount) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val frac = if (sampleCount <= 1) 0f else i.toFloat() / (sampleCount - 1).toFloat()
                    val srcOffsetMs = (rawDurMs * frac).toLong().coerceIn(0L, rawDurMs)
                    val absTimeMs = safeStart + srcOffsetMs
                    val outTimeMs = mapSourceToOutputMs(srcOffsetMs)
                    val frame = DesktopMediaEngine.extractVideoFrame(sourceFile, absTimeMs, maxDim = 640)
                    if (frame != null) {
                        val faces = detectFaces(ortEnv, session, frame, inputSize)
                        val curLuma = extractSmallLuma(frame, motionW, motionH)
                        val primary = AutoReframeMath.pickPrimaryTrackedFace(faces, lastX, lastY)
                        if (primary != null) {
                            facesFound++
                            val (fx, fy, z) = computePoseFromFace(primary, framingMode)
                            lastX = fx; lastY = fy; lastZ = z
                            rawKeyframes.add(ReframeKeyframe(outTimeMs, fx, fy, z, primary.score))
                        } else {
                            val motion = prevLuma?.let { AutoReframeMath.computeMotionCentroid(it, curLuma, motionW, motionH) }
                            if (motion != null) {
                                lastX = lastX * 0.65f + motion.first * 0.35f
                                lastY = lastY * 0.65f + motion.second * 0.35f
                            }
                            lastZ = lastZ * 0.90f + 1.0f * 0.10f
                            rawKeyframes.add(ReframeKeyframe(outTimeMs, lastX, lastY, lastZ, 0f))
                        }
                        prevLuma = curLuma
                    } else {
                        rawKeyframes.add(ReframeKeyframe(outTimeMs, lastX, lastY, lastZ, 0f))
                    }
                    onProgress(0.08f + 0.86f * ((i + 1).toFloat() / sampleCount.toFloat()), "Rastreando rosto/sujeito: quadro ${i + 1}/$sampleCount...")
                }

                onProgress(0.96f, "Estabilizando movimento de câmera (gimbal)...")
                val smoothed = AutoReframeMath.smoothCameraTrajectory(rawKeyframes, smoothness)
                onProgress(1f, "Auto-Enquadramento pronto ($facesFound/$sampleCount quadros com rosto)!")
                Result.success(
                    AutoReframeData(
                        enabled = true,
                        smoothness = smoothness,
                        framingMode = framingMode,
                        manualZoomBoost = existingManualZoom.coerceIn(1f, 2f),
                        keyframes = smoothed,
                        facesDetectedFrames = facesFound,
                        totalAnalyzedFrames = sampleCount
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao rastrear rosto com YuNet IA."))
        }
    }

    private fun computePoseFromFace(face: DetectedFaceBox, mode: ReframeFramingMode): Triple<Float, Float, Float> {
        val fx = face.cx.coerceIn(0.08f, 0.92f)
        val fy = (face.cy - mode.verticalHeadroomBias).coerceIn(0.10f, 0.90f)
        val zoom = if (mode.targetFaceHeightRatio > 0.01f && face.height > 0.03f) {
            (mode.targetFaceHeightRatio / face.height).coerceIn(1.0f, 1.65f)
        } else 1.0f
        return Triple(fx, fy, zoom)
    }

    private fun detectFaces(ortEnv: OrtEnvironment, session: OrtSession, src: BufferedImage, inputSize: Int): List<DetectedFaceBox> {
        val sw = src.width.coerceAtLeast(1); val sh = src.height.coerceAtLeast(1)
        val scale = min(inputSize.toFloat() / sw.toFloat(), inputSize.toFloat() / sh.toFloat())
        val scaledW = (sw * scale).roundToInt().coerceIn(1, inputSize)
        val scaledH = (sh * scale).roundToInt().coerceIn(1, inputSize)
        val padX = (inputSize - scaledW) / 2
        val padY = (inputSize - scaledH) / 2

        val letter = BufferedImage(inputSize, inputSize, BufferedImage.TYPE_INT_ARGB)
        val g = letter.createGraphics()
        g.color = Color.BLACK
        g.fillRect(0, 0, inputSize, inputSize)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, padX, padY, scaledW, scaledH, null)
        g.dispose()

        val px = DesktopVisionHelpers.getPixels(letter)
        val plane = inputSize * inputSize
        val bgr = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = px[i]
            bgr[i] = (p and 0xFF).toFloat()
            bgr[plane + i] = ((p ushr 8) and 0xFF).toFloat()
            bgr[2 * plane + i] = ((p ushr 16) and 0xFF).toFloat()
        }

        val inName = session.inputNames.first()
        val reqOutputs = setOf("cls_8", "cls_16", "cls_32", "obj_8", "obj_16", "obj_32", "bbox_8", "bbox_16", "bbox_32")
        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(bgr), longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())).use { inp ->
            session.run(mapOf(inName to inp), reqOutputs).use { outputs ->
                fun readFloat(name: String): FloatArray {
                    val opt = outputs.get(name)
                    if (!opt.isPresent) return FloatArray(0)
                    val fb = (opt.get() as OnnxTensor).floatBuffer
                    return FloatArray(fb.remaining()).also { fb.get(it) }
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

    private fun extractSmallLuma(src: BufferedImage, w: Int, h: Int): ByteArray {
        val small = DesktopVisionHelpers.resizeArgb(src, w, h)
        val px = DesktopVisionHelpers.getPixels(small)
        return ByteArray(w * h) { i ->
            val p = px[i]
            val luma = (((p ushr 16) and 0xFF) * 77 + ((p ushr 8) and 0xFF) * 150 + (p and 0xFF) * 29) ushr 8
            luma.toByte()
        }
    }
}
