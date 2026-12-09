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

data class BeatDetectionOutput(
    val estimatedBpm: Int,
    val beatOffsetsMs: List<Long>
)

/**
 * Pure Kotlin/JVM algorithms for:
 *  1) Silero VAD speech/silence hysteresis segmentation & jump-cut interval extraction.
 *  2) Real-time 512-point Spectral Flux musical beat detection & BPM autocorrelation estimation.
 */
object SmartCutAudioMath {

    const val VAD_SAMPLE_RATE = 16_000
    const val VAD_CHUNK_SAMPLES = 512   // 32 ms per Silero VAD v5 frame at 16 kHz
    const val VAD_CONTEXT_SAMPLES = 64  // Silero VAD v5 prepends last 64 samples -> 576 total
    const val VAD_FRAME_STEP_MS = 32

    private const val BEAT_FFT_SIZE = 512
    private const val BEAT_HOP_SAMPLES = 160 // 10 ms = 100 fps onset curve
    private const val BEAT_BINS = BEAT_FFT_SIZE / 2 + 1 // 257 bins (0..8000 Hz)

    private val hann512: FloatArray by lazy {
        FloatArray(BEAT_FFT_SIZE) { n ->
            (0.5 * (1.0 - cos(2.0 * PI * n / BEAT_FFT_SIZE.toDouble()))).toFloat()
        }
    }

    /**
     * Converts per-frame Silero VAD speech probabilities into clean, padded, merged [SpeechInterval]s
     * to keep, along with exact count of removed silences and total time saved.
     *
     * Uses hysteresis (`threshold` to enter speech, `threshold * 0.72` to exit speech) so soft
     * word endings and Portuguese trailing vowels are never clipped.
     */
    fun extractKeepIntervalsFromVadProbs(
        targetId: String,
        frameProbs: FloatArray,
        frameStepMs: Int = VAD_FRAME_STEP_MS,
        totalDurationMs: Long,
        threshold: Float,
        minSilenceMs: Long,
        paddingMs: Long,
        minSpeechMs: Long = 180L
    ): SilenceAnalysisResult {
        val safeTotal = totalDurationMs.coerceAtLeast(1L)
        if (frameProbs.isEmpty()) {
            return SilenceAnalysisResult(
                targetId = targetId,
                keepIntervals = listOf(SpeechInterval(0L, safeTotal)),
                silenceCount = 0,
                removedDurationMs = 0L,
                totalSourceDurationMs = safeTotal
            )
        }

        val enterThresh = threshold.coerceIn(0.10f, 0.92f)
        val exitThresh = (enterThresh * 0.72f).coerceAtLeast(0.08f)
        val safeMinSilence = minSilenceMs.coerceIn(150L, 4000L)
        val safePad = paddingMs.coerceIn(0L, 400L)

        // 1. Hysteresis speech segment extraction
        val rawSpeech = mutableListOf<SpeechInterval>()
        var inSpeech = false
        var segStartMs = 0L

        for (i in frameProbs.indices) {
            val p = frameProbs[i]
            val tMs = i.toLong() * frameStepMs.toLong()
            if (!inSpeech) {
                if (p >= enterThresh) {
                    inSpeech = true
                    segStartMs = tMs
                }
            } else {
                if (p < exitThresh) {
                    inSpeech = false
                    val segEndMs = min(safeTotal, tMs + frameStepMs.toLong())
                    if (segEndMs - segStartMs >= minSpeechMs) {
                        rawSpeech.add(SpeechInterval(segStartMs, segEndMs))
                    }
                }
            }
        }
        if (inSpeech) {
            val segEndMs = safeTotal
            if (segEndMs - segStartMs >= minSpeechMs) {
                rawSpeech.add(SpeechInterval(segStartMs, segEndMs))
            }
        }

        if (rawSpeech.isEmpty()) {
            return SilenceAnalysisResult(
                targetId = targetId,
                keepIntervals = emptyList(),
                silenceCount = 1,
                removedDurationMs = safeTotal,
                totalSourceDurationMs = safeTotal
            )
        }

        // 2. Apply breathing padding around every speech segment
        val padded = rawSpeech.map { seg ->
            SpeechInterval(
                startMs = (seg.startMs - safePad).coerceAtLeast(0L),
                endMs = (seg.endMs + safePad).coerceAtMost(safeTotal)
            )
        }

        // 3. Merge overlapping segments or segments whose gap is shorter than minSilenceMs
        val merged = mutableListOf<SpeechInterval>()
        for (seg in padded) {
            if (merged.isEmpty()) {
                merged.add(seg)
            } else {
                val prev = merged.last()
                val gap = seg.startMs - prev.endMs
                if (gap < safeMinSilence) {
                    merged[merged.lastIndex] = SpeechInterval(prev.startMs, max(prev.endMs, seg.endMs))
                } else {
                    merged.add(seg)
                }
            }
        }

        // 4. Snap tiny leading/trailing silences (< minSilenceMs) to clip edges so we don't cut tiny start/end margins
        val normalized = merged.toMutableList()
        if (normalized.first().startMs < safeMinSilence) {
            normalized[0] = normalized[0].copy(startMs = 0L)
        }
        if (safeTotal - normalized.last().endMs < safeMinSilence) {
            normalized[normalized.lastIndex] = normalized.last().copy(endMs = safeTotal)
        }

        // 5. Count actual removed silence gaps (leading + internal + trailing)
        var silenceCount = 0
        var removedMs = 0L
        if (normalized.first().startMs > 0L) {
            silenceCount++
            removedMs += normalized.first().startMs
        }
        for (i in 0 until normalized.lastIndex) {
            val gap = normalized[i + 1].startMs - normalized[i].endMs
            if (gap > 0L) {
                silenceCount++
                removedMs += gap
            }
        }
        val tailGap = safeTotal - normalized.last().endMs
        if (tailGap > 0L) {
            silenceCount++
            removedMs += tailGap
        }

        return SilenceAnalysisResult(
            targetId = targetId,
            keepIntervals = normalized,
            silenceCount = silenceCount,
            removedDurationMs = removedMs.coerceIn(0L, safeTotal),
            totalSourceDurationMs = safeTotal
        )
    }

    /**
     * Exact 512-point radix-2 FFT returning magnitudes of bins `0..256` (`0..8000 Hz` at 16 kHz).
     */
    fun computeFft512Magnitude(
        windowedFrame: FloatArray,
        outMag: FloatArray,
        re: DoubleArray = DoubleArray(BEAT_FFT_SIZE),
        im: DoubleArray = DoubleArray(BEAT_FFT_SIZE)
    ) {
        val n = BEAT_FFT_SIZE
        for (i in 0 until n) {
            re[i] = windowedFrame[i].toDouble()
            im[i] = 0.0
        }
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        // Butterfly stages
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wStepR = cos(ang)
            val wStepI = sin(ang)
            var i = 0
            while (i < n) {
                var wr = 1.0
                var wi = 0.0
                for (k in 0 until half) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + half] * wr - im[i + k + half] * wi
                    val vI = re[i + k + half] * wi + im[i + k + half] * wr
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + half] = uR - vR
                    im[i + k + half] = uI - vI
                    val nextWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nextWr
                }
                i += len
            }
            len = len shl 1
        }
        for (k in 0 until BEAT_BINS) {
            outMag[k] = sqrt(re[k] * re[k] + im[k] * im[k]).toFloat()
        }
    }

    /**
     * Musical Beat & BPM Detector using Bass/Kick + Snare weighted Spectral Flux onset strength
     * at 100 fps (10 ms resolution) and tempo autocorrelation (60..190 BPM).
     */
    fun detectBeatsFromPcm16k(
        pcm16k: FloatArray,
        density: BeatDensityMode
    ): BeatDetectionOutput {
        if (pcm16k.size < BEAT_FFT_SIZE * 2) {
            return BeatDetectionOutput(estimatedBpm = 0, beatOffsetsMs = emptyList())
        }

        val numFrames = ((pcm16k.size - BEAT_FFT_SIZE) / BEAT_HOP_SAMPLES) + 1
        if (numFrames < 10) {
            return BeatDetectionOutput(estimatedBpm = 0, beatOffsetsMs = emptyList())
        }

        val flux = FloatArray(numFrames)
        val prevMag = FloatArray(BEAT_BINS)
        val curMag = FloatArray(BEAT_BINS)
        val frame = FloatArray(BEAT_FFT_SIZE)
        val re = DoubleArray(BEAT_FFT_SIZE)
        val im = DoubleArray(BEAT_FFT_SIZE)

        // Frequency bin resolution at 16 kHz / 512 = 31.25 Hz per bin:
        // Kick / sub-bass: bins 1..7 (~31..220 Hz) -> weight 1.85
        // Snare / percussion transient: bins 8..80 (~250..2500 Hz) -> weight 1.0
        // High-hat crisp attack: bins 81..160 (~2500..5000 Hz) -> weight 0.35
        for (f in 0 until numFrames) {
            val offset = f * BEAT_HOP_SAMPLES
            for (n in 0 until BEAT_FFT_SIZE) {
                frame[n] = pcm16k[offset + n] * hann512[n]
            }
            computeFft512Magnitude(frame, curMag, re, im)

            if (f > 0) {
                var sum = 0f
                for (k in 1..160) {
                    val diff = curMag[k] - prevMag[k]
                    if (diff > 0f) {
                        val weight = when {
                            k <= 7 -> 1.85f
                            k <= 80 -> 1.00f
                            else -> 0.35f
                        }
                        sum += diff * weight
                    }
                }
                flux[f] = sum
            }
            System.arraycopy(curMag, 0, prevMag, 0, BEAT_BINS)
        }

        // Normalize onset strength curve
        var mean = 0.0
        for (v in flux) mean += v
        mean /= numFrames.toDouble()
        var variance = 0.0
        for (v in flux) {
            val d = v - mean
            variance += d * d
        }
        val std = sqrt(variance / numFrames.toDouble()).toFloat()
        if (std < 1e-4f) {
            return BeatDetectionOutput(estimatedBpm = 0, beatOffsetsMs = emptyList())
        }

        // Estimate BPM via autocorrelation of onset flux over 60..190 BPM (lags 31..100 frames at 100 fps)
        val estimatedBpm = estimateBpmFromFlux(flux, mean.toFloat())

        // Adaptive peak picking with sliding window mean
        val winRadius = 18 // ±180 ms
        val mult = when (density) {
            BeatDensityMode.STRONG_BEATS -> 1.65f
            BeatDensityMode.ALL_BEATS -> 1.25f
        }
        val minSpacingFrames = when (density) {
            BeatDensityMode.STRONG_BEATS -> {
                if (estimatedBpm in 60..190) {
                    ((6000.0 / estimatedBpm.toDouble()) * 0.72).roundToInt().coerceIn(32, 85)
                } else 42
            }
            BeatDensityMode.ALL_BEATS -> 22 // 220 ms minimum between rapid hits
        }
        val floorDelta = std * if (density == BeatDensityMode.STRONG_BEATS) 0.55f else 0.25f

        val peaks = mutableListOf<Int>()
        var lastPeak = -minSpacingFrames

        for (i in 2 until numFrames - 2) {
            val cur = flux[i]
            // Must be strict local maximum in a ±20 ms neighborhood
            if (cur < flux[i - 1] || cur <= flux[i + 1] || cur < flux[i - 2] || cur < flux[i + 2]) continue

            val wStart = max(0, i - winRadius)
            val wEnd = min(numFrames - 1, i + winRadius)
            var localSum = 0f
            for (w in wStart..wEnd) localSum += flux[w]
            val localMean = localSum / (wEnd - wStart + 1).toFloat()

            val thresh = localMean * mult + floorDelta
            if (cur >= thresh) {
                if (i - lastPeak >= minSpacingFrames) {
                    peaks.add(i)
                    lastPeak = i
                } else if (peaks.isNotEmpty() && cur > flux[peaks.last()]) {
                    // Replace previous nearby peak if current beat hit is stronger
                    peaks[peaks.lastIndex] = i
                    lastPeak = i
                }
            }
        }

        val beatOffsetsMs = peaks.map { idx ->
            (idx.toLong() * BEAT_HOP_SAMPLES.toLong() * 1000L) / VAD_SAMPLE_RATE.toLong()
        }
        return BeatDetectionOutput(estimatedBpm = estimatedBpm, beatOffsetsMs = beatOffsetsMs)
    }

    private fun estimateBpmFromFlux(flux: FloatArray, mean: Float): Int {
        // 100 frames/sec -> BPM = 6000 / lag
        // Search lags 32 (~188 BPM) to 100 (60 BPM)
        val n = flux.size
        if (n < 120) return 0
        val centered = FloatArray(n) { max(0f, flux[it] - mean) }
        var bestLag = 50 // default 120 BPM
        var bestScore = -1.0
        for (lag in 32..100) {
            var corr = 0.0
            val count = n - lag
            for (i in 0 until count) {
                corr += centered[i].toDouble() * centered[i + lag].toDouble()
            }
            val norm = corr / count.toDouble()
            // Gentle perceptual prior favoring 90..150 BPM so we avoid half/double-time confusion
            val bpm = 6000.0 / lag.toDouble()
            val prior = 1.0 + 0.15 * kotlin.math.exp(-((bpm - 120.0) * (bpm - 120.0)) / (2.0 * 35.0 * 35.0))
            val score = norm * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        return if (bestScore > 1e-4) (6000.0 / bestLag.toDouble()).roundToInt().coerceIn(60, 190) else 0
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
