package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.edipro.videoeditor.model.BeatAnalysisResult
import com.edipro.videoeditor.model.BeatDensityMode
import com.edipro.videoeditor.model.SilenceAnalysisResult
import com.edipro.videoeditor.model.SileroVadModelVariant
import com.edipro.videoeditor.model.SpeechInterval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Downloads and caches Hugging Face Silero VAD v5 ONNX (~2.24 MB, MIT License)
 * under `filesDir/models/silero_vad/silero_vad_v5.onnx` for offline voice-activity silence cutting.
 */
class SileroVadModelManager(private val context: Context) {

    private fun modelDir(): File =
        File(context.filesDir, "models/silero_vad").apply { if (!exists()) mkdirs() }

    fun modelFile(variant: SileroVadModelVariant = SileroVadModelVariant.SILERO_VAD_V5): File =
        File(modelDir(), variant.fileName)

    fun isModelReady(variant: SileroVadModelVariant = SileroVadModelVariant.SILERO_VAD_V5): Boolean {
        val f = modelFile(variant)
        return f.exists() && f.length() >= variant.minValidBytes
    }

    suspend fun downloadModel(
        variant: SileroVadModelVariant = SileroVadModelVariant.SILERO_VAD_V5,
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

            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(32 * 1024)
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
                throw IllegalStateException("Download incompleto de ${variant.label} (${part.length()} bytes).")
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
        throw IllegalStateException("Muitos redirecionamentos ao baixar Silero VAD.")
    }
}

/**
 * On-device AI Smart Cut & Auto-Beat engine powered by Hugging Face Silero VAD v5 ONNX
 * and 100 fps Spectral Flux beat onset analysis.
 */
class SileroVadAndBeatEngine(
    private val context: Context,
    private val modelManager: SileroVadModelManager
) {
    suspend fun analyzeSilencesWithVad(
        targetId: String,
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        threshold: Float,
        minSilenceMs: Long,
        paddingMs: Long,
        onProgress: (Float, String) -> Unit
    ): Result<SilenceAnalysisResult> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady()) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo Silero VAD v5 (2,2 MB) primeiro."))
        }

        try {
            onProgress(0.08f, "Extraindo áudio do clipe (16 kHz)...")
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 200L)
            val totalDurMs = safeEnd - safeStart
            val pcm16k = extractMono16kAudio(sourceUri, safeStart, safeEnd)
            if (pcm16k.size < SmartCutAudioMath.VAD_CHUNK_SAMPLES) {
                return@withContext Result.failure(IllegalStateException("Este clipe não possui trilha de áudio suficiente para detectar silêncios."))
            }

            onProgress(0.22f, "Carregando Silero VAD v5 ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = createSafeSessionOptions()
            val numSteps = pcm16k.size / SmartCutAudioMath.VAD_CHUNK_SAMPLES
            val probs = FloatArray(numSteps)

            ortEnv.createSession(modelManager.modelFile().absolutePath, opts).use { session ->
                var stateData = FloatArray(2 * 1 * 128) // zeros
                val contextBuf = FloatArray(SmartCutAudioMath.VAD_CONTEXT_SAMPLES)
                val inputWindow = FloatArray(SmartCutAudioMath.VAD_CONTEXT_SAMPLES + SmartCutAudioMath.VAD_CHUNK_SAMPLES)
                val srTensor = OnnxTensor.createTensor(
                    ortEnv,
                    LongBuffer.wrap(longArrayOf(SmartCutAudioMath.VAD_SAMPLE_RATE.toLong())),
                    longArrayOf() // 0-D scalar int64 tensor required by Silero VAD v5
                )

                srTensor.use { sr ->
                    val reportEvery = max(1, numSteps / 25)
                    for (step in 0 until numSteps) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val sampleOffset = step * SmartCutAudioMath.VAD_CHUNK_SAMPLES

                        // Build [1, 576] = 64 context samples + 512 new samples
                        System.arraycopy(contextBuf, 0, inputWindow, 0, SmartCutAudioMath.VAD_CONTEXT_SAMPLES)
                        System.arraycopy(pcm16k, sampleOffset, inputWindow, SmartCutAudioMath.VAD_CONTEXT_SAMPLES, SmartCutAudioMath.VAD_CHUNK_SAMPLES)
                        // Update context with last 64 samples of current 512-sample chunk
                        System.arraycopy(
                            pcm16k,
                            sampleOffset + SmartCutAudioMath.VAD_CHUNK_SAMPLES - SmartCutAudioMath.VAD_CONTEXT_SAMPLES,
                            contextBuf,
                            0,
                            SmartCutAudioMath.VAD_CONTEXT_SAMPLES
                        )

                        OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(inputWindow),
                            longArrayOf(1L, inputWindow.size.toLong())
                        ).use { inpTensor ->
                            OnnxTensor.createTensor(
                                ortEnv,
                                FloatBuffer.wrap(stateData),
                                longArrayOf(2L, 1L, 128L)
                            ).use { stTensor ->
                                session.run(
                                    mapOf(
                                        "input" to inpTensor,
                                        "state" to stTensor,
                                        "sr" to sr
                                    )
                                ).use { outputs ->
                                    val outProb = (outputs[0] as OnnxTensor).floatBuffer.get(0)
                                    probs[step] = outProb
                                    val nextStateBuf = (outputs[1] as OnnxTensor).floatBuffer
                                    val nextState = FloatArray(nextStateBuf.remaining())
                                    nextStateBuf.get(nextState)
                                    stateData = nextState
                                }
                            }
                        }

                        if (step % reportEvery == 0 || step == numSteps - 1) {
                            val p = 0.25f + 0.70f * ((step + 1).toFloat() / numSteps.toFloat())
                            val secNow = (step * SmartCutAudioMath.VAD_FRAME_STEP_MS) / 1000f
                            onProgress(p, "Silero VAD analisando fala (${String.format("%.1fs", secNow)})...")
                        }
                    }
                }
            }

            onProgress(0.97f, "Calculando pontos de corte...")
            val result = SmartCutAudioMath.extractKeepIntervalsFromVadProbs(
                targetId = targetId,
                frameProbs = probs,
                frameStepMs = SmartCutAudioMath.VAD_FRAME_STEP_MS,
                totalDurationMs = totalDurMs,
                threshold = threshold,
                minSilenceMs = minSilenceMs,
                paddingMs = paddingMs
            )
            onProgress(1f, "Análise concluída!")
            Result.success(result)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao analisar silêncios com Silero VAD."))
        }
    }

    suspend fun analyzeBeats(
        targetId: String,
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        clipStartMs: Long,
        density: BeatDensityMode,
        mapSourceToTimelineMs: (Long) -> Long = { it },
        onProgress: (Float, String) -> Unit
    ): Result<BeatAnalysisResult> = withContext(Dispatchers.Default) {
        try {
            onProgress(0.15f, "Extraindo áudio para detecção de batidas...")
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 400L)
            val pcm16k = extractMono16kAudio(sourceUri, safeStart, safeEnd)
            if (pcm16k.size < 2048) {
                return@withContext Result.failure(IllegalStateException("Clipe sem áudio suficiente para detectar batidas."))
            }

            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            onProgress(0.55f, "Analisando ritmo, BPM e ataques espectrais...")
            val detected = SmartCutAudioMath.detectBeatsFromPcm16k(pcm16k, density)

            onProgress(0.90f, "Sincronizando marcadores na timeline...")
            val timelineBeats = detected.beatOffsetsMs
                .map { srcOff -> (clipStartMs + mapSourceToTimelineMs(srcOff)).coerceAtLeast(0L) }
                .distinct()
                .sorted()

            onProgress(1f, "${timelineBeats.size} batidas encontradas (${detected.estimatedBpm} BPM)!")
            Result.success(
                BeatAnalysisResult(
                    targetId = targetId,
                    estimatedBpm = detected.estimatedBpm,
                    timelineBeatsMs = timelineBeats
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao detectar batidas musicais."))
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

    /**
     * Decodes audio track from [sourceUri] within [trimStartMs]..[trimEndMs] into mono 16 kHz float PCM.
     */
    private suspend fun extractMono16kAudio(
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long
    ): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, sourceUri, null)
            var audioTrackIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || audioFormat == null) return FloatArray(0)

            extractor.selectTrack(audioTrackIdx)
            val startUs = trimStartMs * 1000L
            val endUs = trimEndMs * 1000L
            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            val mime = audioFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val monoChunks = ArrayList<FloatArray>()
            var totalSamples = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val maxDecodeSamples = (sampleRate.toLong() * 600L).toInt() // up to 10 min safety cap

            while (!outputDone) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        val pts = extractor.sampleTime
                        if (sampleSize < 0 || pts > endUs + 250_000L) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && info.presentationTimeUs in (startUs - 50_000L)..(endUs + 50_000L)) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val totalShorts = shortBuf.remaining()
                            val frameCount = totalShorts / channelCount
                            if (frameCount > 0) {
                                val mono = FloatArray(frameCount)
                                if (channelCount == 1) {
                                    for (i in 0 until frameCount) {
                                        mono[i] = shortBuf.get(i) / 32768f
                                    }
                                } else {
                                    val invCh = 1f / (channelCount * 32768f)
                                    for (i in 0 until frameCount) {
                                        var sum = 0f
                                        val base = i * channelCount
                                        for (c in 0 until channelCount) sum += shortBuf.get(base + c)
                                        mono[i] = sum * invCh
                                    }
                                }
                                monoChunks.add(mono)
                                totalSamples += frameCount
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || totalSamples >= maxDecodeSamples) {
                            outputDone = true
                        }
                    }
                }
            }

            if (totalSamples == 0) return FloatArray(0)
            val fullMono = FloatArray(totalSamples)
            var cursor = 0
            for (chunk in monoChunks) {
                System.arraycopy(chunk, 0, fullMono, cursor, chunk.size)
                cursor += chunk.size
            }
            return WhisperAudioMath.resampleTo16kMono(fullMono, sampleRate)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
