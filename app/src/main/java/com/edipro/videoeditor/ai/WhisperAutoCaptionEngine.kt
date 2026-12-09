package com.edipro.videoeditor.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.edipro.videoeditor.model.CaptionLanguage
import com.edipro.videoeditor.model.CaptionSegment
import com.edipro.videoeditor.model.WhisperModelVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Downloads and caches Hugging Face Whisper ONNX quantized models (encoder + decoder + vocab.json)
 * locally under `filesDir/models/<variant>/` for 100% offline speech-to-text caption generation.
 */
class WhisperModelManager(private val context: Context) {

    private fun variantDir(variant: WhisperModelVariant): File =
        File(context.filesDir, "models/${variant.folderName}").apply { if (!exists()) mkdirs() }

    fun encoderFile(variant: WhisperModelVariant): File = File(variantDir(variant), "encoder_quantized.onnx")
    fun decoderFile(variant: WhisperModelVariant): File = File(variantDir(variant), "decoder_quantized.onnx")
    fun vocabFile(variant: WhisperModelVariant): File = File(variantDir(variant), "vocab.json")

    fun isModelReady(variant: WhisperModelVariant): Boolean {
        val enc = encoderFile(variant)
        val dec = decoderFile(variant)
        val voc = vocabFile(variant)
        return enc.exists() && enc.length() >= variant.minEncoderBytes &&
            dec.exists() && dec.length() >= variant.minDecoderBytes &&
            voc.exists() && voc.length() >= 400_000L
    }

    suspend fun downloadModel(
        variant: WhisperModelVariant,
        onProgress: (progress: Float, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (isModelReady(variant)) {
            onProgress(1f, variant.expectedTotalMb, variant.expectedTotalMb)
            return@withContext Result.success(Unit)
        }

        val items = listOf(
            Triple(variant.vocabUrl, vocabFile(variant), 400_000L),
            Triple(variant.encoderUrl, encoderFile(variant), variant.minEncoderBytes),
            Triple(variant.decoderUrl, decoderFile(variant), variant.minDecoderBytes)
        )
        val totalExpectedBytes = (variant.expectedTotalMb * 1024f * 1024f).toLong().coerceAtLeast(1L)
        var completedBytesBefore = 0L

        try {
            for ((url, target, minBytes) in items) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (target.exists() && target.length() >= minBytes) {
                    completedBytesBefore += target.length()
                    val p = (completedBytesBefore.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0f, 0.99f)
                    onProgress(p, completedBytesBefore / (1024f * 1024f), variant.expectedTotalMb)
                    continue
                }
                downloadSingleFile(
                    url = url,
                    target = target,
                    minValidBytes = minBytes
                ) { fileBytes ->
                    val soFar = completedBytesBefore + fileBytes
                    val p = (soFar.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0f, 0.99f)
                    onProgress(p, soFar / (1024f * 1024f), variant.expectedTotalMb)
                }
                completedBytesBefore += target.length()
            }
            val finalMb = completedBytesBefore / (1024f * 1024f)
            onProgress(1f, finalMb, max(finalMb, variant.expectedTotalMb))
            Result.success(Unit)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao baixar ${variant.shortLabel}."))
        }
    }

    private suspend fun downloadSingleFile(
        url: String,
        target: File,
        minValidBytes: Long,
        onBytes: (Long) -> Unit
    ) {
        val part = File(target.parentFile, "${target.name}.part")
        var conn: HttpURLConnection? = null
        try {
            conn = openFollowingRedirects(url)
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Falha HTTP ${conn.responseCode} ao baixar ${target.name}.")
            }
            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastTick = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 120L) {
                            lastTick = now
                            onBytes(downloaded)
                        }
                    }
                    out.flush()
                }
            }
            if (part.length() < minValidBytes) {
                part.delete()
                throw IllegalStateException("Arquivo ${target.name} incompleto (${part.length()} bytes).")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
        } catch (t: Throwable) {
            if (part.exists()) part.delete()
            throw t
        } finally {
            conn?.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var url = initialUrl
        repeat(8) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 90_000
                setRequestProperty("User-Agent", "EdiPRO-Android/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirecionamento inválido do Hugging Face.")
                url = URL(URL(url), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Muitos redirecionamentos ao baixar modelo Whisper.")
    }
}

/**
 * Pure Kotlin/JVM OpenAI Whisper audio DSP, GPT-2 byte-level BPE tokenizer,
 * timestamp token parser, and CapCut-style viral caption line chunker.
 */
object WhisperAudioMath {

    const val SAMPLE_RATE = 16_000
    const val N_FFT = 400
    const val HOP_LENGTH = 160
    const val N_MELS = 80
    const val N_FRAMES = 3000
    const val CHUNK_SAMPLES = SAMPLE_RATE * 30 // 480,000 samples = 30 seconds
    const val N_FREQ_BINS = N_FFT / 2 + 1 // 201

    // Verified Whisper special token IDs from onnx-community/whisper-tiny & whisper-base
    const val TOKEN_EOT = 50257
    const val TOKEN_SOT = 50258
    const val TOKEN_LANG_FIRST = 50259
    const val TOKEN_LANG_LAST = 50357
    const val TOKEN_TRANSLATE = 50358
    const val TOKEN_TRANSCRIBE = 50359
    const val TOKEN_START_OF_LM = 50360
    const val TOKEN_START_OF_PREV = 50361
    const val TOKEN_NO_SPEECH = 50362
    const val TOKEN_NO_TIMESTAMPS = 50363
    const val TOKEN_TIMESTAMP_BEGIN = 50364 // <|0.00|>
    const val TOKEN_TIMESTAMP_END = 51864   // <|30.00|>
    const val VOCAB_SIZE = 51865

    private val hannWindow: FloatArray by lazy {
        FloatArray(N_FFT) { n ->
            (0.5 * (1.0 - cos(2.0 * PI * n / N_FFT.toDouble()))).toFloat()
        }
    }

    // Precomputed twiddle tables for exact 400-point mixed-radix FFT (N = 16 * 25)
    private val cos25 = DoubleArray(25 * 25) { idx ->
        val k = idx / 25
        val n = idx % 25
        cos(-2.0 * PI * k * n / 25.0)
    }
    private val sin25 = DoubleArray(25 * 25) { idx ->
        val k = idx / 25
        val n = idx % 25
        sin(-2.0 * PI * k * n / 25.0)
    }
    private val twiddleCos400 = DoubleArray(16 * 25) { idx ->
        val k1 = idx / 25
        val n2 = idx % 25
        cos(-2.0 * PI * k1 * n2 / 400.0)
    }
    private val twiddleSin400 = DoubleArray(16 * 25) { idx ->
        val k1 = idx / 25
        val n2 = idx % 25
        sin(-2.0 * PI * k1 * n2 / 400.0)
    }

    /**
     * Exact OpenAI Whisper Slaney mel filterbank [80][201], matching librosa.filters.mel(16000, 400, n_mels=80).
     */
    val slaneyMelFilterbank: Array<FloatArray> by lazy { buildSlaneyMelFilterbank() }

    private fun hzToMelSlaney(hz: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logstep = ln(6.4) / 27.0
        return if (hz >= minLogHz) {
            minLogMel + ln(hz / minLogHz) / logstep
        } else {
            hz / fSp
        }
    }

    private fun melToHzSlaney(mel: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logstep = ln(6.4) / 27.0
        return if (mel >= minLogMel) {
            minLogHz * exp(logstep * (mel - minLogMel))
        } else {
            mel * fSp
        }
    }

    fun buildSlaneyMelFilterbank(): Array<FloatArray> {
        val minMel = hzToMelSlaney(0.0)
        val maxMel = hzToMelSlaney(SAMPLE_RATE / 2.0)
        val melPoints = DoubleArray(N_MELS + 2) { i ->
            minMel + (maxMel - minMel) * i.toDouble() / (N_MELS + 1).toDouble()
        }
        val hzPoints = DoubleArray(N_MELS + 2) { i -> melToHzSlaney(melPoints[i]) }
        val fftFreqs = DoubleArray(N_FREQ_BINS) { k -> k.toDouble() * SAMPLE_RATE.toDouble() / N_FFT.toDouble() }

        return Array(N_MELS) { m ->
            val left = hzPoints[m]
            val center = hzPoints[m + 1]
            val right = hzPoints[m + 2]
            val enorm = 2.0 / (right - left)
            FloatArray(N_FREQ_BINS) { k ->
                val f = fftFreqs[k]
                val lower = (f - left) / (center - left)
                val upper = (right - f) / (right - center)
                val w = max(0.0, min(lower, upper)) * enorm
                w.toFloat()
            }
        }
    }

    /**
     * Exact 400-point real-to-power-spectrum FFT using Cooley-Tukey N = 16 * 25 factorization.
     * Matches `np.abs(np.fft.rfft(frame, n=400)) ** 2` to machine precision (~1e-5) while running
     * ~25x faster than a naive DFT.
     */
    fun computePowerSpectrum400(
        frame: FloatArray,
        outPower: FloatArray,
        workRe: DoubleArray = DoubleArray(400),
        workIm: DoubleArray = DoubleArray(400),
        tmpRe: DoubleArray = DoubleArray(25),
        tmpIm: DoubleArray = DoubleArray(25)
    ) {
        // Step 1: 25 independent 16-point radix-2 FFTs along stride-25 columns (n = 25*n1 + n2)
        val colRe = DoubleArray(16)
        val colIm = DoubleArray(16)
        for (n2 in 0 until 25) {
            for (n1 in 0 until 16) {
                colRe[n1] = frame[25 * n1 + n2].toDouble()
                colIm[n1] = 0.0
            }
            fft16InPlace(colRe, colIm)
            // Multiply by W_400^(k1 * n2) and store transposed by k1
            for (k1 in 0 until 16) {
                val twIdx = k1 * 25 + n2
                val cr = colRe[k1]
                val ci = colIm[k1]
                val wr = twiddleCos400[twIdx]
                val wi = twiddleSin400[twIdx]
                workRe[twIdx] = cr * wr - ci * wi
                workIm[twIdx] = cr * wi + ci * wr
            }
        }

        // Step 2: 16 independent 25-point DFTs across rows (k = k1 + 16*k2)
        for (k1 in 0 until 16) {
            val rowOff = k1 * 25
            for (k2 in 0 until 25) {
                val outK = k1 + 16 * k2
                if (outK >= N_FREQ_BINS) continue // Only need first 201 bins for real input!
                val cRow = k2 * 25
                var sumR = 0.0
                var sumI = 0.0
                for (n2 in 0 until 25) {
                    val xr = workRe[rowOff + n2]
                    val xi = workIm[rowOff + n2]
                    val wr = cos25[cRow + n2]
                    val wi = sin25[cRow + n2]
                    sumR += xr * wr - xi * wi
                    sumI += xr * wi + xi * wr
                }
                tmpRe[k2] = sumR
                tmpIm[k2] = sumI
                outPower[outK] = (sumR * sumR + sumI * sumI).toFloat()
            }
        }
    }

    private fun fft16InPlace(re: DoubleArray, im: DoubleArray) {
        // Bit-reversal permutation for N = 16
        val bitRev = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
        for (i in 0 until 16) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= 16) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wStepR = cos(ang)
            val wStepI = sin(ang)
            var i = 0
            while (i < 16) {
                var wr = 1.0
                var wi = 0.0
                for (j in 0 until half) {
                    val uR = re[i + j]
                    val uI = im[i + j]
                    val vR = re[i + j + half] * wr - im[i + j + half] * wi
                    val vI = re[i + j + half] * wi + im[i + j + half] * wr
                    re[i + j] = uR + vR
                    im[i + j] = uI + vI
                    re[i + j + half] = uR - vR
                    im[i + j + half] = uI - vI
                    val nWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nWr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Computes exact OpenAI Whisper log-mel spectrogram of shape `[1, 80, 3000]` (flattened row-major [m * 3000 + t])
     * from a 16 kHz mono float audio chunk (zero-padded or truncated to 480,000 samples = 30s).
     */
    fun computeLogMelSpectrogram(audio16k: FloatArray): FloatArray {
        val padded = FloatArray(CHUNK_SAMPLES)
        val copyLen = min(audio16k.size, CHUNK_SAMPLES)
        System.arraycopy(audio16k, 0, padded, 0, copyLen)

        val melFilters = slaneyMelFilterbank
        val win = hannWindow
        val melSpec = FloatArray(N_MELS * N_FRAMES)
        val frameBuf = FloatArray(N_FFT)
        val power = FloatArray(N_FREQ_BINS)
        val workRe = DoubleArray(400)
        val workIm = DoubleArray(400)
        val tmpRe = DoubleArray(25)
        val tmpIm = DoubleArray(25)

        val pad = N_FFT / 2 // 200 samples center reflection padding
        var globalMax = Float.NEGATIVE_INFINITY

        for (t in 0 until N_FRAMES) {
            val centerOffset = t * HOP_LENGTH - pad
            for (n in 0 until N_FFT) {
                var idx = centerOffset + n
                if (idx < 0) idx = -idx
                else if (idx >= CHUNK_SAMPLES) idx = 2 * (CHUNK_SAMPLES - 1) - idx
                frameBuf[n] = padded[idx.coerceIn(0, CHUNK_SAMPLES - 1)] * win[n]
            }

            computePowerSpectrum400(frameBuf, power, workRe, workIm, tmpRe, tmpIm)

            for (m in 0 until N_MELS) {
                val filter = melFilters[m]
                var energy = 0f
                for (k in 0 until N_FREQ_BINS) {
                    val w = filter[k]
                    if (w != 0f) energy += w * power[k]
                }
                val logVal = log10(max(energy, 1e-10f))
                melSpec[m * N_FRAMES + t] = logVal
                if (logVal > globalMax) globalMax = logVal
            }
        }

        val floor = globalMax - 8.0f
        for (i in melSpec.indices) {
            val clamped = max(melSpec[i], floor)
            melSpec[i] = (clamped + 4.0f) * 0.25f
        }
        return melSpec
    }

    /**
     * Resamples arbitrary mono float audio from [srcSampleRate] to 16 kHz via linear interpolation.
     */
    fun resampleTo16kMono(src: FloatArray, srcSampleRate: Int): FloatArray {
        if (src.isEmpty() || srcSampleRate <= 0) return FloatArray(0)
        if (srcSampleRate == SAMPLE_RATE) return src
        val ratio = srcSampleRate.toDouble() / SAMPLE_RATE.toDouble()
        val outLen = max(1, (src.size / ratio).roundToInt())
        val out = FloatArray(outLen)
        val last = src.size - 1
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, last)
            val idx1 = min(last, idx0 + 1)
            val frac = (pos - idx0).toFloat()
            out[i] = src[idx0] * (1f - frac) + src[idx1] * frac
        }
        return out
    }

    fun computeRms(samples: FloatArray, start: Int = 0, end: Int = samples.size): Float {
        val s = start.coerceIn(0, samples.size)
        val e = end.coerceIn(s, samples.size)
        if (e <= s) return 0f
        var sumSq = 0.0
        for (i in s until e) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (e - s).toDouble()).toFloat()
    }

    /**
     * Selects the next valid Whisper token ID from [lastStepLogits] enforcing OpenAI Whisper's
     * timestamp grammar rules (monotonic timestamps, alternating start/text/end, suppressing invalid specials).
     */
    fun pickNextWhisperToken(
        lastStepLogits: FloatArray,
        generatedTokens: List<Int>,
        chunkDurationMs: Long
    ): Int {
        val maxAllowedTsToken = (TOKEN_TIMESTAMP_BEGIN + ((chunkDurationMs + 100L) / 20L).toInt())
            .coerceIn(TOKEN_TIMESTAMP_BEGIN, TOKEN_TIMESTAMP_END)

        var lastTsToken = TOKEN_TIMESTAMP_BEGIN
        for (tok in generatedTokens) {
            if (tok in TOKEN_TIMESTAMP_BEGIN..TOKEN_TIMESTAMP_END && tok > lastTsToken) {
                lastTsToken = tok
            }
        }

        val lastWasTimestamp = generatedTokens.lastOrNull()?.let { it >= TOKEN_TIMESTAMP_BEGIN } ?: false
        val secondLastWasTimestamp = if (generatedTokens.size >= 2) {
            generatedTokens[generatedTokens.size - 2] >= TOKEN_TIMESTAMP_BEGIN
        } else false

        val mustBeInitialTimestamp = generatedTokens.isEmpty()
        val mustBeTextOrEot = lastWasTimestamp && (generatedTokens.size == 1 || secondLastWasTimestamp)

        // Check Whisper timestamp vs text probability rule: if timestamp is allowed & most probable, emit it
        var bestId = TOKEN_EOT
        var bestScore = Float.NEGATIVE_INFINITY

        val limit = min(lastStepLogits.size, VOCAB_SIZE)
        for (id in 0 until limit) {
            // Suppress invalid control tokens
            if (id in TOKEN_SOT..TOKEN_NO_TIMESTAMPS) continue
            if (id > maxAllowedTsToken) continue

            if (mustBeInitialTimestamp) {
                // First token must open a timestamp (or EOT if completely silent)
                if (id != TOKEN_EOT && id < TOKEN_TIMESTAMP_BEGIN) continue
            } else if (mustBeTextOrEot) {
                // After an opening timestamp, emit text or EOT (never 3 timestamps in a row)
                if (id >= TOKEN_TIMESTAMP_BEGIN) continue
            } else if (id >= TOKEN_TIMESTAMP_BEGIN) {
                // Timestamps must advance monotonically (at least +20ms after opening timestamp)
                val minTs = if (lastWasTimestamp) lastTsToken else (lastTsToken + 1)
                if (id < minTs) continue
            }

            val score = lastStepLogits[id]
            if (score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    /**
     * Parses raw generated Whisper token IDs (containing `<|t|>` timestamp tokens) into timed [CaptionSegment]s.
     */
    fun parseTimestampedSegments(
        generatedTokens: List<Int>,
        tokenizer: WhisperBpeTokenizer,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): List<CaptionSegment> {
        val result = mutableListOf<CaptionSegment>()
        var currentStartMs: Long? = null
        val textTokenBuf = mutableListOf<Int>()

        fun flushSegment(endLocalMs: Long) {
            if (textTokenBuf.isEmpty()) {
                currentStartMs = null
                return
            }
            val rawText = tokenizer.decode(textTokenBuf).trim()
            textTokenBuf.clear()
            val cleaned = cleanCaptionText(rawText)
            val startLocal = (currentStartMs ?: 0L).coerceIn(0L, chunkDurationMs)
            val endLocal = endLocalMs.coerceIn(startLocal + 250L, max(startLocal + 250L, chunkDurationMs))
            if (cleaned.isNotBlank() && !isHallucinationArtifact(cleaned)) {
                result.add(
                    CaptionSegment(
                        startMs = chunkOffsetMs + startLocal,
                        endMs = chunkOffsetMs + endLocal,
                        text = cleaned
                    )
                )
            }
            currentStartMs = null
        }

        for (tok in generatedTokens) {
            when {
                tok == TOKEN_EOT -> {
                    if (textTokenBuf.isNotEmpty()) {
                        flushSegment(chunkDurationMs)
                    }
                    break
                }
                tok in TOKEN_TIMESTAMP_BEGIN..TOKEN_TIMESTAMP_END -> {
                    val tsMs = (tok - TOKEN_TIMESTAMP_BEGIN) * 20L
                    if (currentStartMs == null) {
                        currentStartMs = tsMs
                    } else if (textTokenBuf.isNotEmpty()) {
                        flushSegment(tsMs)
                        // Whisper immediately emits the next segment's start timestamp or continues
                    } else {
                        currentStartMs = tsMs
                    }
                }
                tok in 0 until TOKEN_EOT -> {
                    if (currentStartMs == null) currentStartMs = 0L
                    textTokenBuf.add(tok)
                }
            }
        }

        if (textTokenBuf.isNotEmpty()) {
            flushSegment(chunkDurationMs)
        }
        return result
    }

    /**
     * Splits long transcribed phrases into punchy CapCut / Reels blocks of at most [maxWords] words,
     * distributing start/end timing proportionally by character length so every pop stays in sync.
     */
    fun splitSegmentsByWordLimit(
        segments: List<CaptionSegment>,
        maxWords: Int
    ): List<CaptionSegment> {
        val safeMax = maxWords.coerceIn(2, 16)
        val out = mutableListOf<CaptionSegment>()
        for (seg in segments) {
            val words = seg.text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.isEmpty()) continue
            if (words.size <= safeMax) {
                val end = max(seg.endMs, seg.startMs + 350L)
                out.add(seg.copy(endMs = end, text = words.joinToString(" ")))
                continue
            }

            val chunks = mutableListOf<String>()
            var i = 0
            while (i < words.size) {
                val take = min(safeMax, words.size - i)
                chunks.add(words.subList(i, i + take).joinToString(" "))
                i += take
            }

            val totalChars = chunks.sumOf { it.length }.coerceAtLeast(1)
            val totalDur = (seg.endMs - seg.startMs).coerceAtLeast(chunks.size * 300L)
            var cursor = seg.startMs
            chunks.forEachIndexed { idx, chunkText ->
                val chunkDur = if (idx == chunks.lastIndex) {
                    (seg.startMs + totalDur - cursor).coerceAtLeast(300L)
                } else {
                    ((totalDur.toDouble() * chunkText.length.toDouble()) / totalChars.toDouble())
                        .roundToLong()
                        .coerceAtLeast(300L)
                }
                out.add(CaptionSegment(startMs = cursor, endMs = cursor + chunkDur, text = chunkText))
                cursor += chunkDur
            }
        }
        return out
    }

    private fun cleanCaptionText(raw: String): String {
        return raw.replace(Regex("\\s+"), " ").trim()
    }

    private fun isHallucinationArtifact(text: String): Boolean {
        val low = text.lowercase().trim()
        if (low.isEmpty()) return true
        if (low.length == 1 && !low[0].isLetterOrDigit()) return true
        val blocked = listOf(
            "legendas pela comunidade",
            "amara.org",
            "transcrição feita por",
            "subtitles by",
            "thank you for watching",
            "[música]",
            "(música)",
            "[music]",
            "♪"
        )
        return blocked.any { low.contains(it) }
    }
}

/**
 * Pure Kotlin GPT-2 byte-level BPE decoder for Whisper `vocab.json`.
 * Accurately reconstructs multi-byte UTF-8 Portuguese accents (`ç`, `ã`, `õ`, `é`, `ó`, `ê`, `á`).
 */
class WhisperBpeTokenizer(private val idToToken: Map<Int, String>) {

    fun decode(tokenIds: List<Int>): String {
        val bytes = ArrayList<Byte>(tokenIds.size * 4)
        for (id in tokenIds) {
            if (id < 0 || id >= WhisperAudioMath.TOKEN_EOT) continue
            val tok = idToToken[id] ?: continue
            for (ch in tok) {
                val b = charToByte[ch]
                if (b != null) bytes.add(b.toByte())
            }
        }
        val arr = ByteArray(bytes.size) { bytes[it] }
        return arr.toString(Charsets.UTF_8)
    }

    companion object {
        private val charToByte: Map<Char, Int> by lazy {
            val bs = mutableListOf<Int>()
            for (b in '!'.code..'~'.code) bs.add(b)
            for (b in '¡'.code..'¬'.code) bs.add(b)
            for (b in '®'.code..'ÿ'.code) bs.add(b)
            val cs = bs.toMutableList()
            var n = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + n)
                    n++
                }
            }
            val map = HashMap<Char, Int>(256)
            for (i in bs.indices) {
                map[cs[i].toChar()] = bs[i]
            }
            map
        }

        fun fromVocabJson(jsonString: String): WhisperBpeTokenizer {
            val obj = JSONObject(jsonString)
            val map = HashMap<Int, String>(50300)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val token = keys.next()
                val id = obj.optInt(token, -1)
                if (id >= 0) map[id] = token
            }
            return WhisperBpeTokenizer(map)
        }

        fun fromVocabFile(file: File): WhisperBpeTokenizer =
            fromVocabJson(file.readText(Charsets.UTF_8))
    }
}

/**
 * On-device Hugging Face Whisper ONNX Auto Captions engine.
 * Extracts mono 16 kHz audio from any video or audio clip, runs Whisper encoder + greedy timestamped
 * decoder in 30-second chunks (with S23-safe memory options), and emits synced [CaptionSegment]s.
 */
class WhisperAutoCaptionEngine(
    private val context: Context,
    private val modelManager: WhisperModelManager
) {
    suspend fun transcribeClip(
        sourceUri: Uri,
        trimStartMs: Long,
        trimEndMs: Long,
        variant: WhisperModelVariant,
        language: CaptionLanguage,
        maxWordsPerCaption: Int,
        mapSourceToTimelineMs: (Long) -> Long = { it },
        onProgress: (Float, String) -> Unit
    ): Result<List<CaptionSegment>> = withContext(Dispatchers.Default) {
        if (!modelManager.isModelReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }

        try {
            onProgress(0.05f, "Extraindo áudio do clipe (16 kHz)...")
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 200L)
            val pcm16k = extractMono16kAudio(sourceUri, safeStart, safeEnd)
            if (pcm16k.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Este clipe não possui trilha de áudio para legendar."))
            }

            onProgress(0.14f, "Carregando vocabulário e ${variant.shortLabel}...")
            val tokenizer = WhisperBpeTokenizer.fromVocabFile(modelManager.vocabFile(variant))
            val ortEnv = OrtEnvironment.getEnvironment()
            val encOpts = createSafeSessionOptions()
            val decOpts = createSafeSessionOptions()

            val totalSamples = pcm16k.size
            val chunkLen = WhisperAudioMath.CHUNK_SAMPLES
            val numChunks = ((totalSamples + chunkLen - 1) / chunkLen).coerceAtLeast(1)
            val rawSegments = mutableListOf<CaptionSegment>()

            ortEnv.createSession(modelManager.encoderFile(variant).absolutePath, encOpts).use { encSession ->
                ortEnv.createSession(modelManager.decoderFile(variant).absolutePath, decOpts).use { decSession ->
                    val encInName = encSession.inputNames.first()
                    val decLogitsName = decSession.outputNames.first()

                    for (cIdx in 0 until numChunks) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val startSample = cIdx * chunkLen
                        val endSample = min(totalSamples, startSample + chunkLen)
                        val sliceLen = endSample - startSample
                        if (sliceLen < WhisperAudioMath.SAMPLE_RATE / 4) continue

                        val chunkOffsetMs = (startSample * 1000L) / WhisperAudioMath.SAMPLE_RATE
                        val chunkDurMs = (sliceLen * 1000L) / WhisperAudioMath.SAMPLE_RATE
                        val baseProg = 0.16f + 0.80f * (cIdx.toFloat() / numChunks.toFloat())
                        val chunkWeight = 0.80f / numChunks.toFloat()

                        // Skip completely silent chunks to avoid Whisper hallucinations & save time
                        val rms = WhisperAudioMath.computeRms(pcm16k, startSample, endSample)
                        if (rms < 0.0022f) {
                            onProgress(baseProg + chunkWeight, "Trecho ${cIdx + 1}/$numChunks sem fala (silêncio)...")
                            continue
                        }

                        onProgress(baseProg + chunkWeight * 0.12f, "Analisando áudio ${cIdx + 1}/$numChunks (espectrograma)...")
                        val slice = FloatArray(sliceLen)
                        System.arraycopy(pcm16k, startSample, slice, 0, sliceLen)
                        val logMel = WhisperAudioMath.computeLogMelSpectrogram(slice)

                        onProgress(baseProg + chunkWeight * 0.30f, "Codificando fala ${cIdx + 1}/$numChunks (${variant.shortLabel})...")
                        val hiddenStateData: FloatArray
                        val hiddenShape: LongArray
                        OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(logMel),
                            longArrayOf(1L, WhisperAudioMath.N_MELS.toLong(), WhisperAudioMath.N_FRAMES.toLong())
                        ).use { melTensor ->
                            encSession.run(mapOf(encInName to melTensor)).use { encOut ->
                                val hs = encOut[0] as OnnxTensor
                                hiddenShape = hs.info.shape
                                val fb = hs.floatBuffer
                                hiddenStateData = FloatArray(fb.remaining())
                                fb.get(hiddenStateData)
                            }
                        }

                        OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(hiddenStateData),
                            hiddenShape
                        ).use { hsTensor ->
                            // Resolve language token (fixed Portuguese/etc. or auto-detect via step 0)
                            val langTokenId = language.tokenId ?: detectLanguageToken(ortEnv, decSession, decLogitsName, hsTensor)

                            val prompt = mutableListOf(
                                WhisperAudioMath.TOKEN_SOT,
                                langTokenId,
                                WhisperAudioMath.TOKEN_TRANSCRIBE
                            )
                            val generated = mutableListOf<Int>()
                            val maxNewTokens = 110

                            for (step in 0 until maxNewTokens) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                if (step % 6 == 0) {
                                    val decFrac = 0.35f + 0.62f * (step.toFloat() / maxNewTokens.toFloat())
                                    onProgress(baseProg + chunkWeight * decFrac, "Transcrevendo trecho ${cIdx + 1}/$numChunks...")
                                }
                                val seqIds = LongArray(prompt.size + generated.size) { idx ->
                                    if (idx < prompt.size) prompt[idx].toLong() else generated[idx - prompt.size].toLong()
                                }
                                val nextToken = OnnxTensor.createTensor(
                                    ortEnv,
                                    LongBuffer.wrap(seqIds),
                                    longArrayOf(1L, seqIds.size.toLong())
                                ).use { idsTensor ->
                                    decSession.run(
                                        mapOf("input_ids" to idsTensor, "encoder_hidden_states" to hsTensor),
                                        setOf(decLogitsName)
                                    ).use { decOut ->
                                        val logitsTensor = decOut[0] as OnnxTensor
                                        val fb = logitsTensor.floatBuffer
                                        val vocabSize = WhisperAudioMath.VOCAB_SIZE
                                        val lastOffset = (seqIds.size - 1) * vocabSize
                                        val lastLogits = FloatArray(vocabSize)
                                        fb.position(lastOffset)
                                        fb.get(lastLogits, 0, vocabSize)
                                        WhisperAudioMath.pickNextWhisperToken(lastLogits, generated, chunkDurMs)
                                    }
                                }

                                generated.add(nextToken)
                                if (nextToken == WhisperAudioMath.TOKEN_EOT) break
                                if (hasRepetitionLoop(generated)) break
                            }

                            val parsed = WhisperAudioMath.parseTimestampedSegments(
                                generatedTokens = generated,
                                tokenizer = tokenizer,
                                chunkOffsetMs = chunkOffsetMs,
                                chunkDurationMs = chunkDurMs
                            )
                            rawSegments.addAll(parsed)
                        }
                    }
                }
            }

            // Map source timestamps through speed automation so slowed/sped clips stay tightly synced!
            val timelineSynced = rawSegments.mapNotNull { seg ->
                val outStart = mapSourceToTimelineMs(seg.startMs).coerceAtLeast(0L)
                val outEnd = mapSourceToTimelineMs(seg.endMs).coerceAtLeast(outStart + 300L)
                if (seg.text.isBlank()) null else CaptionSegment(outStart, outEnd, seg.text)
            }
            val finalCaptions = WhisperAudioMath.splitSegmentsByWordLimit(timelineSynced, maxWordsPerCaption)

            onProgress(1.0f, "Legendas prontas (${finalCaptions.size} blocos)!")
            Result.success(finalCaptions)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao gerar legendas automáticas."))
        }
    }

    private fun detectLanguageToken(
        ortEnv: OrtEnvironment,
        decSession: OrtSession,
        logitsName: String,
        hsTensor: OnnxTensor
    ): Int {
        val sot = longArrayOf(WhisperAudioMath.TOKEN_SOT.toLong())
        return OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(sot), longArrayOf(1L, 1L)).use { ids ->
            decSession.run(
                mapOf("input_ids" to ids, "encoder_hidden_states" to hsTensor),
                setOf(logitsName)
            ).use { out ->
                val fb = (out[0] as OnnxTensor).floatBuffer
                val logits = FloatArray(WhisperAudioMath.VOCAB_SIZE)
                fb.get(logits)
                var bestId = CaptionLanguage.PORTUGUESE.tokenId!!
                var bestScore = Float.NEGATIVE_INFINITY
                for (id in WhisperAudioMath.TOKEN_LANG_FIRST..WhisperAudioMath.TOKEN_LANG_LAST) {
                    if (logits[id] > bestScore) {
                        bestScore = logits[id]
                        bestId = id
                    }
                }
                bestId
            }
        }
    }

    private fun hasRepetitionLoop(tokens: List<Int>): Boolean {
        val n = tokens.size
        if (n < 12) return false
        // Detect repeated 3-gram or 4-gram repeating 3 times in a row
        for (period in 1..6) {
            if (n >= period * 4) {
                var allMatch = true
                for (k in 0 until period) {
                    val a = tokens[n - 1 - k]
                    val b = tokens[n - 1 - period - k]
                    val c = tokens[n - 1 - 2 * period - k]
                    if (a != b || b != c) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) return true
            }
        }
        return false
    }

    /**
     * Decodes audio track from [uri] over [trimStartMs..trimEndMs] into mono 16 kHz float32 samples.
     */
    private fun extractMono16kAudio(uri: Uri, trimStartMs: Long, trimEndMs: Long): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = f
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) return FloatArray(0)

            extractor.selectTrack(audioTrackIndex)
            if (trimStartMs > 0L) {
                extractor.seekTo(trimStartMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return FloatArray(0)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            val startUs = trimStartMs * 1000L
            val endUs = trimEndMs * 1000L
            val monoRaw = FloatListBuffer(16_000 * 30)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val read = extractor.readSampleData(inBuf, 0)
                            val pts = extractor.sampleTime
                            if (read < 0 || pts > endUs + 500_000L) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, read, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    }
                } else if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        val bufPtsUs = info.presentationTimeUs
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalShorts = shortBuf.remaining()
                        val frames = totalShorts / channelCount
                        val frameDurUs = 1_000_000.0 / sampleRate.toDouble()

                        for (f in 0 until frames) {
                            val sampleUs = bufPtsUs + (f * frameDurUs).toLong()
                            var sum = 0f
                            for (c in 0 until channelCount) {
                                sum += shortBuf.get() / 32768f
                            }
                            if (sampleUs in startUs..endUs) {
                                monoRaw.add(sum / channelCount.toFloat())
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }

            return WhisperAudioMath.resampleTo16kMono(monoRaw.toFloatArray(), sampleRate)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun createSafeSessionOptions(): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
        }
    }

    private class FloatListBuffer(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(1024))
        private var size = 0

        fun add(v: Float) {
            if (size >= data.size) {
                val next = FloatArray(data.size * 2)
                System.arraycopy(data, 0, next, 0, size)
                data = next
            }
            data[size++] = v
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }
}
