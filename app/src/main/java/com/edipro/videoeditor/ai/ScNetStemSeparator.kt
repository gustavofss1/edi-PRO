package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Manages downloading and offline local caching of starrytong's SCNet (12.9 MB)
 * and SCNet-Large (45.1 MB) 4-stem ONNX models from Hugging Face.
 */
class ScNetModelManager(private val context: Context) {

    private val modelsDir: File
        get() = File(context.filesDir, "models/scnet").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: ScNetModelVariant): File = File(modelsDir, variant.fileName)

    fun isModelReady(variant: ScNetModelVariant): Boolean {
        val file = modelFile(variant)
        return file.exists() && file.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: ScNetModelVariant,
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
 * Pure Kotlin SCNet / SCNet-Large DSP and ONNX Runtime 4-stem source separator
 * implementing starrytong/SCNet's exact complex spectrogram contract:
 *  - Sample rate: 44,100 Hz stereo (L, R)
 *  - Segment: 11.0 s (485,100 samples), padded to 476 STFT frames
 *  - STFT: n_fft = 4096, hop = 1024, rectangular (no) window, normalized = 1/sqrt(4096) = 1/64,
 *    centered with reflect padding
 *  - Input tensor:  mix_spec   [1, 4, 2049, 476] (L_re, L_im, R_re, R_im)
 *  - Output tensor: stems_spec [1, 16, 2049, 476] -> 4 sources (drums, bass, other, vocals) x 2 ch x (re, im)
 */
class ScNetStemSeparator(
    private val context: Context,
    private val modelManager: ScNetModelManager
) {
    companion object {
        const val SAMPLE_RATE = 44_100
        const val N_FFT = 4096
        const val HOP_LEN = 1024
        const val HALF_FFT = N_FFT / 2 // 2048
        const val FREQ_BINS = N_FFT / 2 + 1 // 2049
        const val SEGMENT_SAMPLES = 485_100 // 11.0 seconds @ 44.1 kHz
        const val PADDED_SEGMENT_SAMPLES = 486_400 // 475 * 1024 -> 476 centered frames
        const val FRAMES = 476
        const val NORM_SCALE = 1.0f / 64.0f // 1 / sqrt(4096)

        // Source indices in starrytong/SCNet output tensor
        private const val IDX_DRUMS = 0
        private const val IDX_BASS = 1
        private const val IDX_OTHER = 2
        private const val IDX_VOCALS = 3

        /**
         * Computes SCNet's exact centered reflect-padded 4096-point normalized STFT
         * (rectangular window, scaled by 1/64) for one stereo 11s segment into [4 * 2049 * 476].
         */
        fun computeStereoStft4096(leftSeg: FloatArray, rightSeg: FloatArray): FloatArray {
            val tensor = FloatArray(4 * FREQ_BINS * FRAMES)
            val re = FloatArray(N_FFT)
            val im = FloatArray(N_FFT)

            val padL = buildReflectPaddedSegment(leftSeg)
            val padR = buildReflectPaddedSegment(rightSeg)

            val chStride = FREQ_BINS * FRAMES

            for (t in 0 until FRAMES) {
                val start = t * HOP_LEN
                // Left channel
                for (i in 0 until N_FFT) {
                    re[i] = padL[start + i]
                    im[i] = 0f
                }
                AudioDsp.fftRadix2(re, im, inverse = false)
                for (f in 0 until FREQ_BINS) {
                    val idx = f * FRAMES + t
                    tensor[idx] = re[f] * NORM_SCALE
                    tensor[chStride + idx] = im[f] * NORM_SCALE
                }

                // Right channel
                for (i in 0 until N_FFT) {
                    re[i] = padR[start + i]
                    im[i] = 0f
                }
                AudioDsp.fftRadix2(re, im, inverse = false)
                for (f in 0 until FREQ_BINS) {
                    val idx = f * FRAMES + t
                    tensor[2 * chStride + idx] = re[f] * NORM_SCALE
                    tensor[3 * chStride + idx] = im[f] * NORM_SCALE
                }
            }
            return tensor
        }

        /**
         * Exact inverse STFT matching SCNet's rectangular-window normalized centered STFT.
         * Input [chRe, chIm] are slices of [FREQ_BINS * FRAMES] for a single channel.
         */
        fun computeChannelIstft4096(
            specFlat: FloatArray,
            reChannelOffset: Int,
            imChannelOffset: Int,
            outputLength: Int = SEGMENT_SAMPLES
        ): FloatArray {
            val paddedLen = PADDED_SEGMENT_SAMPLES + N_FFT
            val accum = FloatArray(paddedLen)
            val overlapCount = FloatArray(paddedLen)
            val re = FloatArray(N_FFT)
            val im = FloatArray(N_FFT)
            val invNormScale = 64.0f // sqrt(4096) because fftRadix2(inverse=true) divides by 4096

            for (t in 0 until FRAMES) {
                for (f in 0 until FREQ_BINS) {
                    val idx = f * FRAMES + t
                    re[f] = specFlat[reChannelOffset + idx] * invNormScale
                    im[f] = specFlat[imChannelOffset + idx] * invNormScale
                }
                for (f in 1 until FREQ_BINS - 1) {
                    re[N_FFT - f] = re[f]
                    im[N_FFT - f] = -im[f]
                }

                AudioDsp.fftRadix2(re, im, inverse = true)

                val start = t * HOP_LEN
                for (i in 0 until N_FFT) {
                    accum[start + i] += re[i]
                    overlapCount[start + i] += 1.0f
                }
            }

            // Strip centered reflect padding (HALF_FFT = 2048 samples on left)
            return FloatArray(outputLength) { i ->
                val p = HALF_FFT + i
                val c = overlapCount[p]
                if (c > 0f) accum[p] / c else 0f
            }
        }

        private fun buildReflectPaddedSegment(seg: FloatArray): FloatArray {
            // Zero-pad seg (485,100) to PADDED_SEGMENT_SAMPLES (486,400), then reflect-pad by 2048 each side
            val padded = FloatArray(PADDED_SEGMENT_SAMPLES + N_FFT)
            val copyLen = min(seg.size, PADDED_SEGMENT_SAMPLES)
            System.arraycopy(seg, 0, padded, HALF_FFT, copyLen)

            // Reflect left edge
            for (i in 0 until HALF_FFT) {
                val srcIdx = (HALF_FFT - i).coerceIn(0, PADDED_SEGMENT_SAMPLES - 1)
                padded[i] = padded[HALF_FFT + srcIdx]
            }
            // Reflect right edge
            val rightBase = HALF_FFT + PADDED_SEGMENT_SAMPLES
            for (i in 0 until HALF_FFT) {
                val srcIdx = (PADDED_SEGMENT_SAMPLES - 2 - i).coerceIn(0, PADDED_SEGMENT_SAMPLES - 1)
                padded[rightBase + i] = padded[HALF_FFT + srcIdx]
            }
            return padded
        }
    }

    private val stemsCacheDir: File
        get() = File(context.cacheDir, "scnet_stems").apply { if (!exists()) mkdirs() }

    suspend fun separateClipTo4Stems(
        clipId: String,
        sourceUri: Uri,
        variant: ScNetModelVariant,
        keepOriginalAudio: Boolean,
        onProgress: (progress: Float, stage: String) -> Unit
    ): Result<StemSeparationData> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(
                IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro.")
            )
        }

        try {
            onProgress(0.04f, "Decodificando áudio estéreo...")
            val decoded = MediaAudioDecoder.decodeUriToStereoFloatPcm(context, sourceUri)
            if (decoded.left.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Este arquivo não possui faixa de áudio para separar.")
                )
            }

            onProgress(0.10f, "Reamostrando para 44.1 kHz estéreo...")
            val left44k = AudioDsp.resampleMono(decoded.left, decoded.sampleRate, SAMPLE_RATE)
            val right44k = AudioDsp.resampleMono(decoded.right, decoded.sampleRate, SAMPLE_RATE)
            val totalSamples = min(left44k.size, right44k.size)

            // Global mean & standard deviation normalization per SCNet demix()
            var sum = 0.0
            for (i in 0 until totalSamples) {
                sum += left44k[i] + right44k[i]
            }
            val mean = (sum / (2.0 * totalSamples.coerceAtLeast(1))).toFloat()
            var sqSum = 0.0
            for (i in 0 until totalSamples) {
                val dl = left44k[i] - mean
                val dr = right44k[i] - mean
                sqSum += dl * dl + dr * dr
            }
            val std = sqrt(sqSum / (2.0 * totalSamples.coerceAtLeast(1))).toFloat().coerceAtLeast(1e-5f)

            val normL = FloatArray(totalSamples) { (left44k[it] - mean) / std }
            val normR = FloatArray(totalSamples) { (right44k[it] - mean) / std }

            // 4 stems x 2 channels accumulators
            val stemL = Array(4) { FloatArray(totalSamples) }
            val stemR = Array(4) { FloatArray(totalSamples) }
            val weightSum = FloatArray(totalSamples)

            onProgress(0.16f, "Carregando ${variant.shortLabel} (starrytong)...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val sessionOpts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }

            // 11s segments with 50% overlap (step = 5.5s) and 10% linear fade edges
            val step = SEGMENT_SAMPLES / 2
            val fadeLen = SEGMENT_SAMPLES / 10
            val starts = mutableListOf<Int>()
            var pos = 0
            while (pos < totalSamples) {
                starts.add(pos)
                if (pos + SEGMENT_SAMPLES >= totalSamples) break
                pos += step
            }

            val segL = FloatArray(SEGMENT_SAMPLES)
            val segR = FloatArray(SEGMENT_SAMPLES)
            val inputShape = longArrayOf(1L, 4L, FREQ_BINS.toLong(), FRAMES.toLong())
            val chStride = FREQ_BINS * FRAMES

            ortEnv.createSession(modelManager.modelFile(variant).absolutePath, sessionOpts).use { session ->
                val inputName = session.inputNames.firstOrNull() ?: "mix_spec"

                starts.forEachIndexed { segIdx, startPos ->
                    val frac = 0.18f + 0.72f * (segIdx.toFloat() / starts.size.coerceAtLeast(1).toFloat())
                    onProgress(frac, "Separando com ${variant.shortLabel} (bloco ${segIdx + 1}/${starts.size})...")

                    val copyLen = min(SEGMENT_SAMPLES, totalSamples - startPos)
                    segL.fill(0f)
                    segR.fill(0f)
                    System.arraycopy(normL, startPos, segL, 0, copyLen)
                    System.arraycopy(normR, startPos, segR, 0, copyLen)

                    val mixSpec = computeStereoStft4096(segL, segR)

                    val stemsSpecFlat = OnnxTensor.createTensor(
                        ortEnv,
                        FloatBuffer.wrap(mixSpec),
                        inputShape
                    ).use { inputTensor ->
                        session.run(mapOf(inputName to inputTensor)).use { result ->
                            flatten4DOutput(result[0].value)
                        }
                    }

                    // Reconstruct all 4 stereo stems from [16, 2049, 476]
                    for (src in 0 until 4) {
                        val baseCh = src * 4
                        val outL = computeChannelIstft4096(
                            specFlat = stemsSpecFlat,
                            reChannelOffset = (baseCh + 0) * chStride,
                            imChannelOffset = (baseCh + 1) * chStride,
                            outputLength = copyLen
                        )
                        val outR = computeChannelIstft4096(
                            specFlat = stemsSpecFlat,
                            reChannelOffset = (baseCh + 2) * chStride,
                            imChannelOffset = (baseCh + 3) * chStride,
                            outputLength = copyLen
                        )

                        for (i in 0 until copyLen) {
                            var w = 1.0f
                            if (segIdx > 0 && i < fadeLen) {
                                w = i.toFloat() / fadeLen.toFloat()
                            }
                            if (segIdx < starts.lastIndex && i >= copyLen - fadeLen) {
                                val rem = copyLen - 1 - i
                                w = min(w, rem.toFloat() / fadeLen.toFloat())
                            }
                            stemL[src][startPos + i] += outL[i] * w
                            stemR[src][startPos + i] += outR[i] * w
                            if (src == 0) weightSum[startPos + i] += w
                        }
                    }
                }
            }

            onProgress(0.92f, "Gravando faixas: Vocal, Bateria, Baixo e Outros...")
            for (src in 0 until 4) {
                for (i in 0 until totalSamples) {
                    val w = weightSum[i]
                    if (w > 1e-6f) {
                        stemL[src][i] = (stemL[src][i] / w) * std
                        stemR[src][i] = (stemR[src][i] / w) * std
                    }
                }
            }

            val stamp = System.currentTimeMillis()
            val drumsFile = File(stemsCacheDir, "${clipId}_${stamp}_drums.wav")
            val bassFile = File(stemsCacheDir, "${clipId}_${stamp}_bass.wav")
            val otherFile = File(stemsCacheDir, "${clipId}_${stamp}_other.wav")
            val vocalsFile = File(stemsCacheDir, "${clipId}_${stamp}_vocals.wav")

            MediaAudioDecoder.writeWav16BitStereo(drumsFile, stemL[IDX_DRUMS], stemR[IDX_DRUMS], SAMPLE_RATE)
            MediaAudioDecoder.writeWav16BitStereo(bassFile, stemL[IDX_BASS], stemR[IDX_BASS], SAMPLE_RATE)
            MediaAudioDecoder.writeWav16BitStereo(otherFile, stemL[IDX_OTHER], stemR[IDX_OTHER], SAMPLE_RATE)
            MediaAudioDecoder.writeWav16BitStereo(vocalsFile, stemL[IDX_VOCALS], stemR[IDX_VOCALS], SAMPLE_RATE)

            onProgress(1.0f, "4 faixas separadas com sucesso!")
            Result.success(
                StemSeparationData(
                    modelVariant = variant,
                    keepOriginalAudio = keepOriginalAudio,
                    vocals = SeparatedStem(StemKind.VOCALS, vocalsFile.absolutePath),
                    drums = SeparatedStem(StemKind.DRUMS, drumsFile.absolutePath),
                    bass = SeparatedStem(StemKind.BASS, bassFile.absolutePath),
                    other = SeparatedStem(StemKind.OTHER, otherFile.absolutePath)
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun flatten4DOutput(value: Any?): FloatArray {
        val total = 16 * FREQ_BINS * FRAMES
        val out = FloatArray(total)
        when (value) {
            is Array<*> -> {
                // Shape [1, 16, 2049, 476]
                val batch0 = value.firstOrNull() as? Array<*> ?: return out
                var offset = 0
                for (chObj in batch0) {
                    val freqArr = chObj as? Array<*> ?: continue
                    for (freqObj in freqArr) {
                        val framesArr = freqObj as? FloatArray ?: continue
                        val len = min(framesArr.size, total - offset)
                        if (len <= 0) break
                        System.arraycopy(framesArr, 0, out, offset, len)
                        offset += len
                    }
                }
            }
            is FloatArray -> {
                System.arraycopy(value, 0, out, 0, min(value.size, total))
            }
        }
        return out
    }
}
