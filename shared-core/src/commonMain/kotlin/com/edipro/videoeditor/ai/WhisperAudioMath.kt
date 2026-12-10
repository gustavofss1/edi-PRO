package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.CaptionSegment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        audio16k.copyInto(padded, 0, 0, copyLen)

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
        return arr.decodeToString()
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
            val obj = Json.parseToJsonElement(jsonString).jsonObject
            val map = HashMap<Int, String>(50300)
            for ((token, elem) in obj) {
                val id = elem.jsonPrimitive.intOrNull ?: -1
                if (id >= 0) map[id] = token
            }
            return WhisperBpeTokenizer(map)
        }
    }
}
