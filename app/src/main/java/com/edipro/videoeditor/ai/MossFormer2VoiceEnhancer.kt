package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * Runs on-device 48 kHz speech denoising and enhancement using Hugging Face's
 * MossFormer2-SE-48K INT8 ONNX model via ONNX Runtime Android.
 */
class MossFormer2VoiceEnhancer(
    private val context: Context,
    private val modelManager: HuggingFaceModelManager
) {
    private val cacheDir: File
        get() = File(context.cacheDir, "ai_enhanced").apply { if (!exists()) mkdirs() }

    /**
     * Decodes audio from [sourceUri], runs MossFormer2-SE-48K ONNX in 4-second overlapping
     * chunks with cosine crossfade, applies Dry/Wet [mixAmount] and optional [speechBoost],
     * and returns a 48 kHz WAV file ready for playback and export.
     */
    suspend fun enhanceClipAudio(
        clipId: String,
        sourceUri: Uri,
        mixAmount: Float,
        speechBoost: Boolean,
        onProgress: (progress: Float, stage: String) -> Unit
    ): Result<File> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady()) {
            return@withContext Result.failure(
                IllegalStateException("Modelo de IA ainda não foi baixado.")
            )
        }

        try {
            onProgress(0.05f, "Extraindo áudio do vídeo...")
            val (monoPcm, srcSampleRate) = decodeUriToMonoFloatPcm(sourceUri)
            if (monoPcm.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Este clipe não possui faixa de áudio.")
                )
            }

            onProgress(0.15f, "Preparando áudio em 48 kHz...")
            val audio48k = AudioDsp.resampleMono(monoPcm, srcSampleRate, AudioDsp.SAMPLE_RATE)

            onProgress(0.20f, "Carregando MossFormer2-SE-48K...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val sessionOptions = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
                setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }

            val enhanced48k = ortEnv.createSession(modelManager.modelFile.absolutePath, sessionOptions).use { session ->
                val inputName = session.inputNames.firstOrNull() ?: "fbanks"
                runChunkedInference(
                    ortEnv = ortEnv,
                    session = session,
                    inputName = inputName,
                    audio48k = audio48k,
                    onChunkProgress = { chunkIdx, totalChunks ->
                        val frac = 0.22f + 0.68f * (chunkIdx.toFloat() / totalChunks.coerceAtLeast(1).toFloat())
                        onProgress(frac, "Removendo ruído com IA (bloco $chunkIdx/$totalChunks)...")
                    }
                )
            }

            onProgress(0.92f, "Finalizando clareza da fala...")
            val polishedWet = if (speechBoost) {
                AudioDsp.applySpeechPolish(enhanced48k, AudioDsp.SAMPLE_RATE)
            } else {
                enhanced48k
            }

            // Apply Dry/Wet mix control
            val wet = mixAmount.coerceIn(0f, 1f)
            val dry = 1f - wet
            val mixed = FloatArray(audio48k.size) { i ->
                (audio48k[i] * dry + polishedWet[i] * wet).coerceIn(-1f, 1f)
            }

            val outFile = File(cacheDir, "${clipId}_mossformer2_${System.currentTimeMillis()}.wav")
            AudioDsp.writeWav16BitMono(outFile, mixed, AudioDsp.SAMPLE_RATE)

            onProgress(1.0f, "Voz aprimorada com sucesso!")
            Result.success(outFile)
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro de memória/processamento na IA de Voz."))
        }
    }

    private fun runChunkedInference(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        audio48k: FloatArray,
        onChunkProgress: (chunkIndex: Int, totalChunks: Int) -> Unit
    ): FloatArray {
        val totalSamples = audio48k.size
        val chunkLen = AudioDsp.CHUNK_SAMPLES // 192,000 (4.0s)
        val overlap = 24_000 // 0.5s overlap for seamless raised-cosine crossfade
        val step = chunkLen - overlap // 168,000 (3.5s)

        val output = FloatArray(totalSamples)
        val weightSum = FloatArray(totalSamples)

        val starts = mutableListOf<Int>()
        var cursor = 0
        while (cursor < totalSamples) {
            starts.add(cursor)
            if (cursor + chunkLen >= totalSamples) break
            cursor += step
        }

        val chunkBuf = FloatArray(chunkLen)
        val inputShape = longArrayOf(1L, AudioDsp.CHUNK_FRAMES.toLong(), AudioDsp.FEATURE_DIM.toLong())

        starts.forEachIndexed { idx, startPos ->
            onChunkProgress(idx + 1, starts.size)

            val copyLen = min(chunkLen, totalSamples - startPos)
            chunkBuf.fill(0f)
            System.arraycopy(audio48k, startPos, chunkBuf, 0, copyLen)

            // 1. Extract [1, 496, 180] Kaldi mel-fbank + deltas
            val features = AudioDsp.extractKaldiFbankWithDeltas(chunkBuf, AudioDsp.CHUNK_FRAMES)
            // 2. Compute 1920-pt STFT
            val (stftRe, stftIm) = AudioDsp.stft1920(chunkBuf, AudioDsp.CHUNK_FRAMES)

            // 3. Run ONNX inference (zero-copy native FloatBuffer)
            val maskFlat = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(features),
                inputShape
            ).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor)).use { results ->
                    val outTensor = results[0] as? OnnxTensor
                    val buf = outTensor?.floatBuffer
                    if (buf != null) {
                        val expected = AudioDsp.CHUNK_FRAMES * AudioDsp.NUM_BINS_1920
                        FloatArray(expected).also { buf.get(it, 0, min(expected, buf.remaining())) }
                    } else {
                        extractMaskFlat(results[0].value)
                    }
                }
            }

            // 4. Apply mask & run 1920-pt COLA ISTFT
            val cleanChunk = AudioDsp.applyMaskAndIstft1920(
                stftRe = stftRe,
                stftIm = stftIm,
                mask = maskFlat,
                numFrames = AudioDsp.CHUNK_FRAMES,
                outputLength = chunkLen
            )

            // 5. Raised-cosine crossfade overlap-add into output
            for (i in 0 until copyLen) {
                var w = 1.0f
                if (idx > 0 && i < overlap) {
                    w = (0.5 - 0.5 * cos(PI * i / overlap)).toFloat()
                }
                if (idx < starts.lastIndex && i >= copyLen - overlap) {
                    val tailPos = i - (copyLen - overlap)
                    w = min(w, (0.5 + 0.5 * cos(PI * tailPos / overlap)).toFloat())
                }
                val dst = startPos + i
                output[dst] += cleanChunk[i] * w
                weightSum[dst] += w
            }
        }

        for (i in output.indices) {
            val w = weightSum[i]
            if (w > 1e-6f) output[i] /= w
        }
        return output
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractMaskFlat(value: Any?): FloatArray {
        val expected = AudioDsp.CHUNK_FRAMES * AudioDsp.NUM_BINS_1920
        val out = FloatArray(expected)
        when (value) {
            is Array<*> -> {
                // Expected shape [1, 496, 961] -> Array<Array<FloatArray>>
                val batch0 = value.firstOrNull() as? Array<*> ?: return out
                var offset = 0
                for (frame in batch0) {
                    val bins = frame as? FloatArray ?: continue
                    val len = min(bins.size, expected - offset)
                    if (len <= 0) break
                    System.arraycopy(bins, 0, out, offset, len)
                    offset += len
                }
            }
            is FloatArray -> {
                System.arraycopy(value, 0, out, 0, min(value.size, expected))
            }
        }
        return out
    }

    /**
     * Extracts and decodes the first audio track of any Android media URI into mono float PCM.
     */
    private fun decodeUriToMonoFloatPcm(uri: Uri): Pair<FloatArray, Int> {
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
                return FloatArray(0) to AudioDsp.SAMPLE_RATE
            }

            extractor.selectTrack(audioTrackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val pcmOut = ByteArrayOutputStream(256 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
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
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                }
            }

            val rawBytes = pcmOut.toByteArray()
            val shortBuf = java.nio.ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val totalShorts = shortBuf.remaining()
            val frameCount = totalShorts / channelCount
            val mono = FloatArray(frameCount)
            for (f in 0 until frameCount) {
                var sum = 0f
                for (c in 0 until channelCount) {
                    sum += shortBuf.get(f * channelCount + c) / 32768.0f
                }
                mono[f] = sum / channelCount
            }
            return mono to sampleRate
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
