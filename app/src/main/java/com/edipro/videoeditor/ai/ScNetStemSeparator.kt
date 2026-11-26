package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Manages downloading and offline local caching of starrytong's SCNet ONNX models from Hugging Face:
 *  - SCNet Celular 2.75s (t4t2k1m/yt-precount-scnet-tran-onnx, ~45 MB, ~560 MB peak RAM)
 *  - SCNet 11s (audiojs/scnet, ~13 MB, ~1.2 GB peak RAM)
 *  - SCNet-Large 11s (audiojs/scnet-large, ~45 MB, ~3.3 GB peak RAM)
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
 * Low-memory, disk-streaming SCNet 4-stem source separator for Android mobile devices.
 *
 * Key mobile memory optimizations (eliminating Java Heap OOM & native lmkd kills):
 *  1. Streams decoded 44.1 kHz stereo PCM directly to a temporary raw file (~64 KB RAM for any video length).
 *  2. Uses ONNX Runtime sequential single/dual-thread execution with CPU Arena & MemPattern DISABLED
 *     and NO_OPT (avoiding weight unfolding & arena retention; cuts PeakRSS in half).
 *  3. Reads output tensors zero-copy straight from native `OnnxTensor.floatBuffer` without ever calling
 *     `result[0].value` (saves ~135 MB of Java Heap allocations per chunk!).
 *  4. Streams overlap-added 16-bit stereo samples straight into the 4 output WAV files on disk using
 *     a tiny rolling overlap buffer (< 2 MB for 2.75s SCNet Celular, < 8 MB for 11s SCNet).
 *  5. Paces chunk execution with gentle cool-down pauses so the phone stays smooth and responsive.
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
        const val SEGMENT_SAMPLES = 485_100 // Legacy 11.0s constant
        const val PADDED_SEGMENT_SAMPLES = 486_400
        const val FRAMES = 476
        const val NORM_SCALE = 1.0f / 64.0f // 1 / sqrt(4096)

        // Source indices in starrytong/SCNet output tensor
        const val IDX_DRUMS = 0
        const val IDX_BASS = 1
        const val IDX_OTHER = 2
        const val IDX_VOCALS = 3

        /**
         * Computes SCNet's exact centered reflect-padded 4096-point normalized STFT
         * (rectangular window, scaled by 1/64) for any configured segment size & frame count.
         */
        fun computeStereoStft4096(
            leftSeg: FloatArray,
            rightSeg: FloatArray,
            paddedSegmentSamples: Int = PADDED_SEGMENT_SAMPLES,
            frames: Int = FRAMES,
            reuseTensor: FloatArray? = null
        ): FloatArray {
            val chStride = FREQ_BINS * frames
            val needed = 4 * chStride
            val tensor = if (reuseTensor != null && reuseTensor.size == needed) reuseTensor else FloatArray(needed)
            val re = FloatArray(N_FFT)
            val im = FloatArray(N_FFT)

            val padL = buildReflectPaddedSegment(leftSeg, paddedSegmentSamples)
            val padR = buildReflectPaddedSegment(rightSeg, paddedSegmentSamples)

            for (t in 0 until frames) {
                val start = t * HOP_LEN
                // Left channel
                for (i in 0 until N_FFT) {
                    re[i] = padL[start + i]
                    im[i] = 0f
                }
                AudioDsp.fftRadix2(re, im, inverse = false)
                for (f in 0 until FREQ_BINS) {
                    val idx = f * frames + t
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
                    val idx = f * frames + t
                    tensor[2 * chStride + idx] = re[f] * NORM_SCALE
                    tensor[3 * chStride + idx] = im[f] * NORM_SCALE
                }
            }
            return tensor
        }

        /**
         * Zero-copy inverse STFT reading directly from an ONNX Runtime native [FloatBuffer].
         * Supports BOTH:
         *  - Interleaved layout `[8, 2049, frames, 2]` (SCNet-Tran 2.75s)
         *  - Planar layout `[1, 16, 2049, frames]` (SCNet 11s & SCNet-Large 11s)
         */
        fun computeChannelIstft4096FromBuffer(
            specBuffer: FloatBuffer,
            stemIndex: Int,
            channelIndex: Int,
            frames: Int,
            paddedSegmentSamples: Int,
            isInterleavedReIm: Boolean,
            outputLength: Int,
            reuseOut: FloatArray? = null
        ): FloatArray {
            val paddedLen = paddedSegmentSamples + N_FFT
            val accum = FloatArray(paddedLen)
            val overlapCount = FloatArray(paddedLen)
            val re = FloatArray(N_FFT)
            val im = FloatArray(N_FFT)
            val invNormScale = 64.0f // sqrt(4096)
            val chStride = FREQ_BINS * frames

            val planarReBase = (stemIndex * 4 + channelIndex * 2) * chStride
            val planarImBase = (stemIndex * 4 + channelIndex * 2 + 1) * chStride
            val interleavedPlaneBase = (stemIndex * 2 + channelIndex) * chStride * 2

            for (t in 0 until frames) {
                if (isInterleavedReIm) {
                    for (f in 0 until FREQ_BINS) {
                        val base = interleavedPlaneBase + (f * frames + t) * 2
                        re[f] = specBuffer.get(base) * invNormScale
                        im[f] = specBuffer.get(base + 1) * invNormScale
                    }
                } else {
                    for (f in 0 until FREQ_BINS) {
                        val idx = f * frames + t
                        re[f] = specBuffer.get(planarReBase + idx) * invNormScale
                        im[f] = specBuffer.get(planarImBase + idx) * invNormScale
                    }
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

            val out = if (reuseOut != null && reuseOut.size == outputLength) reuseOut else FloatArray(outputLength)
            for (i in 0 until outputLength) {
                val p = HALF_FFT + i
                val c = overlapCount[p]
                out[i] = if (c > 0f) accum[p] / c else 0f
            }
            return out
        }

        /**
         * Compatibility helper for unit tests using planar FloatArray spectrogram.
         */
        fun computeChannelIstft4096(
            specFlat: FloatArray,
            reChannelOffset: Int,
            imChannelOffset: Int,
            outputLength: Int = SEGMENT_SAMPLES
        ): FloatArray {
            val chStride = FREQ_BINS * FRAMES
            val chPairIdx = reChannelOffset / chStride
            val stemIdx = chPairIdx / 4
            val chIdx = (chPairIdx % 4) / 2
            return computeChannelIstft4096FromBuffer(
                specBuffer = FloatBuffer.wrap(specFlat),
                stemIndex = stemIdx,
                channelIndex = chIdx,
                frames = FRAMES,
                paddedSegmentSamples = PADDED_SEGMENT_SAMPLES,
                isInterleavedReIm = false,
                outputLength = outputLength
            )
        }

        /**
         * Pure helper for complementary linear overlap-add crossfading between consecutive chunks.
         * Guarantees seamless constant-gain stitching (`(1 - alpha) + alpha = 1.0`) with zero clicks.
         */
        fun blendOverlapHeadInPlace(
            prevTail: FloatArray,
            currentChunk: FloatArray,
            overlapLen: Int
        ) {
            val limit = min(overlapLen, min(prevTail.size, currentChunk.size))
            if (limit <= 1) return
            val denom = (limit - 1).toFloat()
            for (i in 0 until limit) {
                val alpha = i.toFloat() / denom
                currentChunk[i] = prevTail[i] * (1f - alpha) + currentChunk[i] * alpha
            }
        }

        private fun buildReflectPaddedSegment(seg: FloatArray, paddedSegmentSamples: Int): FloatArray {
            val padded = FloatArray(paddedSegmentSamples + N_FFT)
            val copyLen = min(seg.size, paddedSegmentSamples)
            System.arraycopy(seg, 0, padded, HALF_FFT, copyLen)

            for (i in 0 until HALF_FFT) {
                val srcIdx = (HALF_FFT - i).coerceIn(0, paddedSegmentSamples - 1)
                padded[i] = padded[HALF_FFT + srcIdx]
            }
            val rightBase = HALF_FFT + paddedSegmentSamples
            for (i in 0 until HALF_FFT) {
                val srcIdx = (paddedSegmentSamples - 2 - i).coerceIn(0, paddedSegmentSamples - 1)
                padded[rightBase + i] = padded[HALF_FFT + srcIdx]
            }
            return padded
        }
    }

    private data class StreamedInputPcm(
        val pcmFile: File,
        val totalFrames: Int,
        val mean: Float,
        val std: Float
    )

    private val stemsCacheDir: File
        get() = File(context.cacheDir, "scnet_stems").apply { if (!exists()) mkdirs() }

    suspend fun separateClipTo4Stems(
        clipId: String,
        sourceUri: Uri,
        variant: ScNetModelVariant,
        keepOriginalAudio: Boolean,
        gentleMobileMode: Boolean = true,
        onProgress: (progress: Float, stage: String) -> Unit
    ): Result<StemSeparationData> = withContext(Dispatchers.IO) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(
                IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro.")
            )
        }

        // Pre-flight RAM check so Android lmkd never silently kills the app on heavy 11s models
        val ramWarning = checkAvailableRamForVariant(variant)
        if (ramWarning != null) {
            return@withContext Result.failure(IllegalStateException(ramWarning))
        }

        val prevPriority = Process.getThreadPriority(Process.myTid())
        var inputTempFile: File? = null
        val stamp = System.currentTimeMillis()
        val stemFiles = arrayOf(
            File(stemsCacheDir, "${clipId}_${stamp}_drums.wav"),
            File(stemsCacheDir, "${clipId}_${stamp}_bass.wav"),
            File(stemsCacheDir, "${clipId}_${stamp}_other.wav"),
            File(stemsCacheDir, "${clipId}_${stamp}_vocals.wav")
        )
        val wavStreams = arrayOfNulls<BufferedOutputStream>(4)

        try {
            if (gentleMobileMode) {
                // Keep UI & Samsung One UI completely smooth while AI works steadily in the background
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            }

            onProgress(0.03f, "Decodificando áudio para disco (baixo uso de RAM)...")
            val streamed = decodeAndResampleToTempStereoPcm(sourceUri)
            inputTempFile = streamed.pcmFile
            val totalSamples = streamed.totalFrames
            if (totalSamples <= 0) {
                return@withContext Result.failure(
                    IllegalStateException("Este arquivo não possui faixa de áudio para separar.")
                )
            }

            val chunkLen = variant.chunkSamples
            val step = variant.stepSamples
            val overlap = chunkLen - step
            val frames = variant.stftFrames
            val paddedSegSamples = variant.paddedSegmentSamples

            // Build chunk start indices
            val starts = mutableListOf<Int>()
            var pos = 0
            while (pos < totalSamples) {
                starts.add(pos)
                if (pos + chunkLen >= totalSamples) break
                pos += step
            }

            // Prepare 4 streaming WAV files with 44-byte placeholder headers
            val zeroHeader = ByteArray(44)
            for (s in 0 until 4) {
                wavStreams[s] = BufferedOutputStream(FileOutputStream(stemFiles[s]), 64 * 1024).apply {
                    write(zeroHeader)
                }
            }
            val writtenFramesPerStem = LongArray(4)

            // Reusable compact buffers (total Java Heap < 10 MB for 2.75s, < 28 MB for 11s!)
            val segL = FloatArray(chunkLen)
            val segR = FloatArray(chunkLen)
            val prevTailL = Array(4) { FloatArray(overlap) }
            val prevTailR = Array(4) { FloatArray(overlap) }
            var prevTailValidLen = 0
            val reusableMixSpec = FloatArray(4 * FREQ_BINS * frames)
            val reusableOutL = FloatArray(chunkLen)
            val reusableOutR = FloatArray(chunkLen)
            val rawReadBuf = ByteArray(chunkLen * 4)
            val pcmWriteBuf = ByteArray(65536)

            onProgress(0.10f, "Carregando ${variant.shortLabel} em modo econômico...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val sessionOpts = OrtSession.SessionOptions().apply {
                // Critical mobile stability flags measured on real SCNet ONNX models:
                // Disabling arena + mem_pattern + NO_OPT slashes PeakRSS by ~50% and stops lmkd kills!
                setIntraOpNumThreads(if (gentleMobileMode) 1 else 2)
                setInterOpNumThreads(1)
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
                setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            }

            val inputShape = longArrayOf(1L, 4L, FREQ_BINS.toLong(), frames.toLong())

            RandomAccessFile(streamed.pcmFile, "r").use { raf ->
                ortEnv.createSession(modelManager.modelFile(variant).absolutePath, sessionOpts).use { session ->
                    val inputName = session.inputNames.firstOrNull() ?: "spec"

                    starts.forEachIndexed { segIdx, startPos ->
                        coroutineContext.ensureActive()

                        val frac = 0.12f + 0.84f * (segIdx.toFloat() / starts.size.coerceAtLeast(1).toFloat())
                        onProgress(
                            frac,
                            "Separando ${variant.shortLabel} — bloco ${segIdx + 1}/${starts.size} (modo estável)..."
                        )

                        val copyLen = min(chunkLen, totalSamples - startPos)
                        readNormalizedChunkFromPcm(
                            raf = raf,
                            startFrame = startPos,
                            frameCount = copyLen,
                            mean = streamed.mean,
                            std = streamed.std,
                            segL = segL,
                            segR = segR,
                            rawBuf = rawReadBuf
                        )

                        computeStereoStft4096(
                            leftSeg = segL,
                            rightSeg = segR,
                            paddedSegmentSamples = paddedSegSamples,
                            frames = frames,
                            reuseTensor = reusableMixSpec
                        )

                        OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(reusableMixSpec),
                            inputShape
                        ).use { inputTensor ->
                            session.run(mapOf(inputName to inputTensor)).use { result ->
                                val outTensor = result[0] as OnnxTensor
                                val outFloatBuf = outTensor.floatBuffer

                                val isLastChunk = segIdx == starts.lastIndex
                                val emitCount = if (isLastChunk) copyLen else min(step, copyLen)
                                val nextTailLen = if (isLastChunk) 0 else (copyLen - emitCount).coerceAtMost(overlap)

                                for (src in 0 until 4) {
                                    computeChannelIstft4096FromBuffer(
                                        specBuffer = outFloatBuf,
                                        stemIndex = src,
                                        channelIndex = 0,
                                        frames = frames,
                                        paddedSegmentSamples = paddedSegSamples,
                                        isInterleavedReIm = variant.isInterleavedReImOutput,
                                        outputLength = copyLen,
                                        reuseOut = if (copyLen == chunkLen) reusableOutL else null
                                    ).let { chL ->
                                        computeChannelIstft4096FromBuffer(
                                            specBuffer = outFloatBuf,
                                            stemIndex = src,
                                            channelIndex = 1,
                                            frames = frames,
                                            paddedSegmentSamples = paddedSegSamples,
                                            isInterleavedReIm = variant.isInterleavedReImOutput,
                                            outputLength = copyLen,
                                            reuseOut = if (copyLen == chunkLen) reusableOutR else null
                                        ).let { chR ->
                                            if (segIdx > 0 && prevTailValidLen > 0) {
                                                val ov = min(prevTailValidLen, copyLen)
                                                blendOverlapHeadInPlace(prevTailL[src], chL, ov)
                                                blendOverlapHeadInPlace(prevTailR[src], chR, ov)
                                            }

                                            // Immediately stream finalized frames [0..emitCount) to disk
                                            writeStereoScaledPcm16(
                                                out = wavStreams[src]!!,
                                                left = chL,
                                                right = chR,
                                                count = emitCount,
                                                scale = streamed.std,
                                                scratchBuf = pcmWriteBuf
                                            )
                                            writtenFramesPerStem[src] += emitCount.toLong()

                                            // Save rolling overlap tail [emitCount..copyLen) for next chunk
                                            if (nextTailLen > 0) {
                                                System.arraycopy(chL, emitCount, prevTailL[src], 0, nextTailLen)
                                                System.arraycopy(chR, emitCount, prevTailR[src], 0, nextTailLen)
                                            }
                                        }
                                    }
                                }
                                prevTailValidLen = nextTailLen
                            }
                        }

                        // Gentle pacing pause between chunks so Galaxy S23 stays cool & never freezes UI
                        if (gentleMobileMode) {
                            delay(90L)
                        } else {
                            delay(20L)
                        }
                    }
                }
            }

            onProgress(0.97f, "Finalizando arquivos das 4 faixas...")
            for (s in 0 until 4) {
                wavStreams[s]?.flush()
                wavStreams[s]?.close()
                wavStreams[s] = null
                patchWavHeader16BitStereo(stemFiles[s], writtenFramesPerStem[s], SAMPLE_RATE)
            }

            onProgress(1.0f, "4 faixas separadas com sucesso!")
            Result.success(
                StemSeparationData(
                    modelVariant = variant,
                    keepOriginalAudio = keepOriginalAudio,
                    vocals = SeparatedStem(StemKind.VOCALS, stemFiles[IDX_VOCALS].absolutePath),
                    drums = SeparatedStem(StemKind.DRUMS, stemFiles[IDX_DRUMS].absolutePath),
                    bass = SeparatedStem(StemKind.BASS, stemFiles[IDX_BASS].absolutePath),
                    other = SeparatedStem(StemKind.OTHER, stemFiles[IDX_OTHER].absolutePath)
                )
            )
        } catch (ce: CancellationException) {
            stemFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            throw ce
        } catch (oom: OutOfMemoryError) {
            stemFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            System.gc()
            Result.failure(
                IllegalStateException(
                    "Memória RAM insuficiente para ${variant.shortLabel}. Selecione 'SCNet Celular (45 MB)' (usa 6x menos RAM) e tente novamente."
                )
            )
        } catch (t: Throwable) {
            stemFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            Result.failure(
                IllegalStateException(t.message ?: "Erro ao separar áudio com ${variant.shortLabel}.")
            )
        } finally {
            for (s in 0 until 4) {
                runCatching { wavStreams[s]?.close() }
            }
            runCatching { inputTempFile?.delete() }
            runCatching { Process.setThreadPriority(prevPriority) }
        }
    }

    private fun checkAvailableRamForVariant(variant: ScNetModelVariant): String? {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val availMb = info.availMem / (1024L * 1024L)
            val totalMb = info.totalMem / (1024L * 1024L)
            if (variant == ScNetModelVariant.SCNET_LARGE && (totalMb < 10_500L || availMb < 3_600L)) {
                "SCNet-Large 11s exige ~3.3 GB livres (seu aparelho tem ~${availMb} MB livres agora). Use 'SCNet Celular (45 MB)' que usa apenas ~560 MB de RAM!"
            } else if (variant == ScNetModelVariant.SCNET && availMb < 1_350L) {
                "Pouca RAM livre (~${availMb} MB) para SCNet 11s. Use 'SCNet Celular (45 MB)' que roda suave com ~560 MB de RAM."
            } else {
                null
            }
        }.getOrNull()
    }

    /**
     * Streams decoded MediaCodec PCM directly through an incremental stereo resampler into a temp
     * 16-bit stereo raw PCM file at 44,100 Hz while computing global mean & std in ~64 KB of RAM.
     */
    private fun decodeAndResampleToTempStereoPcm(uri: Uri): StreamedInputPcm {
        val tempFile = File(stemsCacheDir, "in_44k_${System.currentTimeMillis()}.pcm")
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null

        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    format = trackFormat
                    break
                }
            }
            if (audioTrackIdx < 0 || format == null) {
                return StreamedInputPcm(tempFile, 0, 0f, 1f)
            }

            extractor.selectTrack(audioTrackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var chCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            var totalOutFrames = 0
            var sum = 0.0
            var sqSum = 0.0
            var prevL = 0f
            var prevR = 0f
            var hasPrev = false
            var srcFracPos = 0.0

            val outBytes = ByteArray(16384)
            var outBytePos = 0

            BufferedOutputStream(FileOutputStream(tempFile), 64 * 1024).use { fos ->
                fun emitStereoFrame(l: Float, r: Float) {
                    val cl = l.coerceIn(-1f, 1f)
                    val cr = r.coerceIn(-1f, 1f)
                    sum += cl + cr
                    sqSum += cl * cl + cr * cr
                    totalOutFrames++

                    val sL = (cl * 32767f).toInt()
                    val sR = (cr * 32767f).toInt()
                    outBytes[outBytePos] = (sL and 0xFF).toByte()
                    outBytes[outBytePos + 1] = ((sL shr 8) and 0xFF).toByte()
                    outBytes[outBytePos + 2] = (sR and 0xFF).toByte()
                    outBytes[outBytePos + 3] = ((sR shr 8) and 0xFF).toByte()
                    outBytePos += 4
                    if (outBytePos + 4 > outBytes.size) {
                        fos.write(outBytes, 0, outBytePos)
                        outBytePos = 0
                    }
                }

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx >= 0 -> {
                            if (bufferInfo.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)!!
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val frameCount = shortBuf.remaining() / chCount

                                if (srcRate == SAMPLE_RATE) {
                                    for (f in 0 until frameCount) {
                                        val l = shortBuf.get(f * chCount) / 32768.0f
                                        val r = if (chCount > 1) shortBuf.get(f * chCount + 1) / 32768.0f else l
                                        emitStereoFrame(l, r)
                                    }
                                } else {
                                    val ratio = srcRate.toDouble() / SAMPLE_RATE.toDouble()
                                    for (f in 0 until frameCount) {
                                        val curL = shortBuf.get(f * chCount) / 32768.0f
                                        val curR = if (chCount > 1) shortBuf.get(f * chCount + 1) / 32768.0f else curL
                                        if (!hasPrev) {
                                            prevL = curL
                                            prevR = curR
                                            hasPrev = true
                                            emitStereoFrame(curL, curR)
                                            srcFracPos = ratio
                                            continue
                                        }
                                        while (srcFracPos <= 1.0) {
                                            val frac = srcFracPos.toFloat()
                                            emitStereoFrame(
                                                prevL + (curL - prevL) * frac,
                                                prevR + (curR - prevR) * frac
                                            )
                                            srcFracPos += ratio
                                        }
                                        srcFracPos -= 1.0
                                        prevL = curL
                                        prevR = curR
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                chCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }
                    }
                }

                if (outBytePos > 0) {
                    fos.write(outBytes, 0, outBytePos)
                }
                fos.flush()
            }

            val n = (2.0 * totalOutFrames.coerceAtLeast(1))
            val mean = (sum / n).toFloat()
            val variance = max(0.0, (sqSum / n) - mean.toDouble() * mean.toDouble())
            val std = sqrt(variance).toFloat().coerceAtLeast(1e-5f)
            return StreamedInputPcm(tempFile, totalOutFrames, mean, std)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readNormalizedChunkFromPcm(
        raf: RandomAccessFile,
        startFrame: Int,
        frameCount: Int,
        mean: Float,
        std: Float,
        segL: FloatArray,
        segR: FloatArray,
        rawBuf: ByteArray
    ) {
        segL.fill(0f)
        segR.fill(0f)
        val bytesToRead = frameCount * 4
        raf.seek(startFrame.toLong() * 4L)
        var readTotal = 0
        while (readTotal < bytesToRead) {
            val r = raf.read(rawBuf, readTotal, bytesToRead - readTotal)
            if (r <= 0) break
            readTotal += r
        }
        val framesRead = readTotal / 4
        val invStd = 1.0f / std
        for (i in 0 until framesRead) {
            val base = i * 4
            val lInt = (rawBuf[base].toInt() and 0xFF) or (rawBuf[base + 1].toInt() shl 8)
            val rInt = (rawBuf[base + 2].toInt() and 0xFF) or (rawBuf[base + 3].toInt() shl 8)
            segL[i] = ((lInt / 32768.0f) - mean) * invStd
            segR[i] = ((rInt / 32768.0f) - mean) * invStd
        }
    }

    private fun writeStereoScaledPcm16(
        out: BufferedOutputStream,
        left: FloatArray,
        right: FloatArray,
        count: Int,
        scale: Float,
        scratchBuf: ByteArray
    ) {
        var idx = 0
        while (idx < count) {
            var pos = 0
            while (idx < count && pos + 3 < scratchBuf.size) {
                val l = ((left[idx] * scale).coerceIn(-1f, 1f) * 32767f).toInt()
                val r = ((right[idx] * scale).coerceIn(-1f, 1f) * 32767f).toInt()
                scratchBuf[pos] = (l and 0xFF).toByte()
                scratchBuf[pos + 1] = ((l shr 8) and 0xFF).toByte()
                scratchBuf[pos + 2] = (r and 0xFF).toByte()
                scratchBuf[pos + 3] = ((r shr 8) and 0xFF).toByte()
                pos += 4
                idx++
            }
            out.write(scratchBuf, 0, pos)
        }
    }

    private fun patchWavHeader16BitStereo(file: File, totalFrames: Long, sampleRate: Int) {
        val dataSize = (totalFrames * 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val byteRate = sampleRate * 4
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(2) // Stereo
            putInt(sampleRate)
            putInt(byteRate)
            putShort(4) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray())
            putInt(dataSize)
        }
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
    }
}
