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
 * Tile rectangle in source image coordinates for seamless overlapped Super-Resolution stitching.
 */
data class TileSpec(
    val x: Int,
    val y: Int,
    val validW: Int,
    val validH: Int,
    val hasLeftNeighbor: Boolean,
    val hasTopNeighbor: Boolean,
    val hasRightNeighbor: Boolean,
    val hasBottomNeighbor: Boolean
)

/**
 * Pure Kotlin/JVM image math for:
 *  1) CapCut-style Color Studio 4x5 ColorMatrix (Brightness, Contrast, Saturation, Temperature)
 *  2) Pixel-level Color Grading + 3x3 Unsharp Mask Sharpening + Cinematic Vignette
 *  3) Seamless Overlapped Tile Grid & Feathered Blending for Mobile ONNX Super-Resolution
 */
object EnhanceImageMath {

    /**
     * Builds a 20-element 4x5 RGBA ColorMatrix compatible with both Jetpack Compose `ColorMatrix`
     * and Android `android.graphics.ColorMatrix`.
     *
     * Note: Translation column (indices 4, 9, 14) uses 0..255 pixel units per Android/Compose standard.
     */
    fun buildColorMatrix4x5(config: VideoEnhanceData): FloatArray {
        val bright = config.brightness.coerceIn(-1f, 1f) * 90f
        val contrastScale = (1f + config.contrast.coerceIn(-1f, 1f) * 0.75f).coerceIn(0.25f, 1.85f)
        val contrastOffset = 128f * (1f - contrastScale)
        val sat = (1f + config.saturation.coerceIn(-1f, 1f)).coerceIn(0f, 2f)
        val temp = config.temperature.coerceIn(-1f, 1f)

        // Warm/cool white balance channel gains
        val rGain = (1f + temp * 0.16f).coerceIn(0.75f, 1.25f)
        val gGain = (1f + temp * 0.03f).coerceIn(0.90f, 1.10f)
        val bGain = (1f - temp * 0.18f).coerceIn(0.75f, 1.25f)

        // Rec.709 luminance weights for saturation matrix
        val lr = 0.2126f
        val lg = 0.7152f
        val lb = 0.0722f
        val invSat = 1f - sat

        val sr0 = invSat * lr + sat
        val sr1 = invSat * lg
        val sr2 = invSat * lb

        val sg0 = invSat * lr
        val sg1 = invSat * lg + sat
        val sg2 = invSat * lb

        val sb0 = invSat * lr
        val sb1 = invSat * lg
        val sb2 = invSat * lb + sat

        val rc = contrastScale * rGain
        val gc = contrastScale * gGain
        val bc = contrastScale * bGain

        val rOff = (contrastOffset + bright) * rGain
        val gOff = (contrastOffset + bright) * gGain
        val bOff = (contrastOffset + bright) * bGain

        return floatArrayOf(
            sr0 * rc, sr1 * rc, sr2 * rc, 0f, rOff,
            sg0 * gc, sg1 * gc, sg2 * gc, 0f, gOff,
            sb0 * bc, sb1 * bc, sb2 * bc, 0f, bOff,
            0f,       0f,       0f,       1f, 0f
        )
    }

    /**
     * Applies full CapCut-style Color Studio (4x5 color matrix + 3x3 unsharp mask sharpening
     * + radial cinematic vignette) directly on ARGB_8888 pixels, preserving original alpha.
     */
    fun applyColorGradeAndSharpenPixels(
        srcArgb: IntArray,
        width: Int,
        height: Int,
        config: VideoEnhanceData
    ): IntArray {
        val total = width * height
        if (total == 0 || !config.hasColorAdjustments()) return srcArgb.copyOf()

        val m = buildColorMatrix4x5(config)
        val gradedR = FloatArray(total)
        val gradedG = FloatArray(total)
        val gradedB = FloatArray(total)
        val alpha = IntArray(total)

        for (i in 0 until total) {
            val px = srcArgb[i]
            alpha[i] = (px ushr 24) and 0xFF
            val r = ((px ushr 16) and 0xFF).toFloat()
            val g = ((px ushr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()

            gradedR[i] = (m[0] * r + m[1] * g + m[2] * b + m[4]).coerceIn(0f, 255f)
            gradedG[i] = (m[5] * r + m[6] * g + m[7] * b + m[9]).coerceIn(0f, 255f)
            gradedB[i] = (m[10] * r + m[11] * g + m[12] * b + m[14]).coerceIn(0f, 255f)
        }

        val sharpAmt = config.sharpness.coerceIn(0f, 1f) * 1.15f
        val vigAmt = config.vignette.coerceIn(0f, 1f) * 0.72f
        val out = IntArray(total)
        val halfW = (width * 0.5f).coerceAtLeast(1f)
        val halfH = (height * 0.5f).coerceAtLeast(1f)

        for (y in 0 until height) {
            val yUp = max(0, y - 1)
            val yDn = min(height - 1, y + 1)
            val row = y * width
            val rowUp = yUp * width
            val rowDn = yDn * width
            val ny = (y - halfH) / halfH

            for (x in 0 until width) {
                val idx = row + x
                var r = gradedR[idx]
                var g = gradedG[idx]
                var b = gradedB[idx]

                // Fast 4-neighbor unsharp mask detail recovery
                if (sharpAmt > 0.005f) {
                    val xL = max(0, x - 1)
                    val xR = min(width - 1, x + 1)
                    val blurR = (gradedR[rowUp + x] + gradedR[rowDn + x] + gradedR[row + xL] + gradedR[row + xR]) * 0.25f
                    val blurG = (gradedG[rowUp + x] + gradedG[rowDn + x] + gradedG[row + xL] + gradedG[row + xR]) * 0.25f
                    val blurB = (gradedB[rowUp + x] + gradedB[rowDn + x] + gradedB[row + xL] + gradedB[row + xR]) * 0.25f
                    r = (r + (r - blurR) * sharpAmt).coerceIn(0f, 255f)
                    g = (g + (g - blurG) * sharpAmt).coerceIn(0f, 255f)
                    b = (b + (b - blurB) * sharpAmt).coerceIn(0f, 255f)
                }

                // Smooth radial cinematic vignette
                if (vigAmt > 0.005f) {
                    val nx = (x - halfW) / halfW
                    val dist2 = nx * nx + ny * ny // 0 at center, ~2.0 at corners
                    val falloff = ((dist2 - 0.35f) / 1.45f).coerceIn(0f, 1f)
                    val gain = (1f - vigAmt * falloff * falloff).coerceIn(0.15f, 1f)
                    r *= gain
                    g *= gain
                    b *= gain
                }

                out[idx] = (alpha[idx] shl 24) or
                    (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or
                    b.roundToInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /**
     * Generates an overlapping tile grid covering [imgW] x [imgH] with zero gaps.
     */
    fun computeTileGrid(
        imgW: Int,
        imgH: Int,
        tileSize: Int = 128,
        overlap: Int = 16
    ): List<TileSpec> {
        val safeW = imgW.coerceAtLeast(1)
        val safeH = imgH.coerceAtLeast(1)
        val step = (tileSize - overlap).coerceAtLeast(16)

        val xs = computeAxisStarts(safeW, tileSize, step)
        val ys = computeAxisStarts(safeH, tileSize, step)

        val tiles = ArrayList<TileSpec>(xs.size * ys.size)
        for (yi in ys.indices) {
            val y = ys[yi]
            val validH = min(tileSize, safeH - y)
            for (xi in xs.indices) {
                val x = xs[xi]
                val validW = min(tileSize, safeW - x)
                tiles.add(
                    TileSpec(
                        x = x,
                        y = y,
                        validW = validW,
                        validH = validH,
                        hasLeftNeighbor = xi > 0,
                        hasTopNeighbor = yi > 0,
                        hasRightNeighbor = xi < xs.lastIndex,
                        hasBottomNeighbor = yi < ys.lastIndex
                    )
                )
            }
        }
        return tiles
    }

    private fun computeAxisStarts(length: Int, tileSize: Int, step: Int): List<Int> {
        if (length <= tileSize) return listOf(0)
        val starts = mutableListOf<Int>()
        var pos = 0
        while (pos + tileSize < length) {
            starts.add(pos)
            pos += step
        }
        val lastStart = (length - tileSize).coerceAtLeast(0)
        if (starts.isEmpty() || starts.last() != lastStart) {
            starts.add(lastStart)
        }
        return starts
    }

    /**
     * Smooth linear feather weight in `[0.02..1.0]` along overlapping borders so neighboring
     * super-resolved tiles blend invisibly without hard seams.
     */
    fun computeFeatherWeight(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        overlapScaled: Int,
        hasLeft: Boolean,
        hasTop: Boolean,
        hasRight: Boolean,
        hasBottom: Boolean
    ): Float {
        if (overlapScaled <= 1) return 1f
        val feather = overlapScaled.toFloat()
        var wx = 1f
        if (hasLeft && x < overlapScaled) {
            wx = min(wx, (x + 1).toFloat() / feather)
        }
        if (hasRight && x >= w - overlapScaled) {
            wx = min(wx, (w - x).toFloat() / feather)
        }
        var wy = 1f
        if (hasTop && y < overlapScaled) {
            wy = min(wy, (y + 1).toFloat() / feather)
        }
        if (hasBottom && y >= h - overlapScaled) {
            wy = min(wy, (h - y).toFloat() / feather)
        }
        return (wx * wy).coerceIn(0.02f, 1f)
    }

    /**
     * Extracts a `[1, 3, tileSize, tileSize]` NCHW float32 RGB `[0..1]` tensor from [srcArgb]
     * at [tile] with edge clamping if the image is smaller than `tileSize`.
     */
    fun extractTileToNchw(
        srcArgb: IntArray,
        imgW: Int,
        imgH: Int,
        tile: TileSpec,
        tileSize: Int
    ): FloatArray {
        val plane = tileSize * tileSize
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        for (ty in 0 until tileSize) {
            val sy = (tile.y + ty).coerceIn(0, imgH - 1)
            val srcRow = sy * imgW
            val dstRow = ty * tileSize
            for (tx in 0 until tileSize) {
                val sx = (tile.x + tx).coerceIn(0, imgW - 1)
                val px = srcArgb[srcRow + sx]
                val idx = dstRow + tx
                out[idx] = ((px ushr 16) and 0xFF) * inv255
                out[plane + idx] = ((px ushr 8) and 0xFF) * inv255
                out[2 * plane + idx] = (px and 0xFF) * inv255
            }
        }
        return out
    }

    /**
     * Accumulates a super-resolved NCHW float RGB tile `[1, 3, tileSize*scale, tileSize*scale]`
     * into full-resolution feathered blend accumulators.
     */
    fun accumulateUpscaledTile(
        tileNchw: FloatArray,
        tile: TileSpec,
        tileSize: Int,
        scale: Int,
        overlap: Int,
        outW: Int,
        outH: Int,
        accR: FloatArray,
        accG: FloatArray,
        accB: FloatArray,
        accW: FloatArray
    ) {
        val outTileSize = tileSize * scale
        val plane = outTileSize * outTileSize
        val validOutW = min(tile.validW * scale, outW - tile.x * scale)
        val validOutH = min(tile.validH * scale, outH - tile.y * scale)
        val overlapScaled = overlap * scale
        val baseX = tile.x * scale
        val baseY = tile.y * scale

        for (oy in 0 until validOutH) {
            val dstRow = (baseY + oy) * outW
            val srcRow = oy * outTileSize
            for (ox in 0 until validOutW) {
                val w = computeFeatherWeight(
                    x = ox,
                    y = oy,
                    w = validOutW,
                    h = validOutH,
                    overlapScaled = overlapScaled,
                    hasLeft = tile.hasLeftNeighbor,
                    hasTop = tile.hasTopNeighbor,
                    hasRight = tile.hasRightNeighbor,
                    hasBottom = tile.hasBottomNeighbor
                )
                val sIdx = srcRow + ox
                val dIdx = dstRow + baseX + ox
                accR[dIdx] += tileNchw[sIdx].coerceIn(0f, 1f) * w
                accG[dIdx] += tileNchw[plane + sIdx].coerceIn(0f, 1f) * w
                accB[dIdx] += tileNchw[2 * plane + sIdx].coerceIn(0f, 1f) * w
                accW[dIdx] += w
            }
        }
    }

    fun finalizeAccumulatedArgb(
        accR: FloatArray,
        accG: FloatArray,
        accB: FloatArray,
        accW: FloatArray
    ): IntArray {
        val out = IntArray(accW.size)
        for (i in out.indices) {
            val w = accW[i].coerceAtLeast(1e-5f)
            val r = ((accR[i] / w) * 255f).roundToInt().coerceIn(0, 255)
            val g = ((accG[i] / w) * 255f).roundToInt().coerceIn(0, 255)
            val b = ((accB[i] / w) * 255f).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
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
