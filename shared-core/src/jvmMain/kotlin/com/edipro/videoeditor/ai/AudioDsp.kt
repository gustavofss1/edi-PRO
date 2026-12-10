package com.edipro.videoeditor.ai

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure Kotlin DSP engine implementing the exact front-end and synthesis pipeline
 * required by Alibaba ClearerVoice-Studio's MossFormer2_SE_48K ONNX model:
 *
 * - Sample rate: 48,000 Hz mono
 * - 4.0s chunk window: 192,000 samples -> 496 frames
 * - Kaldi 60-bin Mel filterbank (40ms window = 1920, 8ms hop = 384, FFT 2048, preemphasis 0.97,
 *   DC removal, symmetric Hamming window, lowFreq = 20 Hz, highFreq = 24000 Hz, log power)
 * - Delta + Delta-Delta (winLength = 5, replicate border padding) -> [1, 496, 180]
 * - Exact 1920-point mixed-radix STFT (1920 = 15 * 128) + mask multiply + COLA ISTFT
 */
object AudioDsp {

    const val SAMPLE_RATE = 48_000
    const val WIN_LEN = 1920
    const val HOP_LEN = 384
    const val FFT_FBANK_SIZE = 2048
    const val NUM_BINS_1920 = WIN_LEN / 2 + 1 // 961
    const val NUM_MELS = 60
    const val FEATURE_DIM = NUM_MELS * 3 // 180
    const val CHUNK_SAMPLES = 192_000 // 4.0 seconds @ 48 kHz
    const val CHUNK_FRAMES = 1 + (CHUNK_SAMPLES - WIN_LEN) / HOP_LEN // 496
    const val SCALE_IN = 32768.0f
    private const val PREEMPHASIS = 0.97f
    private const val EPS = 1.1920929e-7f

    private val hammingWindow1920: FloatArray by lazy { symmetricHammingWindow(WIN_LEN) }
    private val melFilterbank: Array<FloatArray> by lazy {
        buildKaldiMelFilterbank(
            numMels = NUM_MELS,
            fftSize = FFT_FBANK_SIZE,
            sampleRate = SAMPLE_RATE,
            lowFreq = 20.0f,
            highFreq = SAMPLE_RATE / 2.0f
        )
    }

    // Precomputed twiddle tables for 1920 = 15 * 128 mixed-radix FFT
    private const val N_RADIX_A = 15
    private const val N_RADIX_B = 128
    private val twiddle1920FwdRe: FloatArray by lazy {
        FloatArray(WIN_LEN) { idx ->
            val a = idx / N_RADIX_B
            val b = idx % N_RADIX_B
            cos(-2.0 * PI * a * b / WIN_LEN).toFloat()
        }
    }
    private val twiddle1920FwdIm: FloatArray by lazy {
        FloatArray(WIN_LEN) { idx ->
            val a = idx / N_RADIX_B
            val b = idx % N_RADIX_B
            sin(-2.0 * PI * a * b / WIN_LEN).toFloat()
        }
    }
    private val dft15FwdRe: FloatArray by lazy {
        FloatArray(N_RADIX_A * N_RADIX_A) { idx ->
            val k = idx / N_RADIX_A
            val n = idx % N_RADIX_A
            cos(-2.0 * PI * k * n / N_RADIX_A).toFloat()
        }
    }
    private val dft15FwdIm: FloatArray by lazy {
        FloatArray(N_RADIX_A * N_RADIX_A) { idx ->
            val k = idx / N_RADIX_A
            val n = idx % N_RADIX_A
            sin(-2.0 * PI * k * n / N_RADIX_A).toFloat()
        }
    }

    fun symmetricHammingWindow(length: Int): FloatArray {
        val denom = (length - 1).coerceAtLeast(1).toDouble()
        return FloatArray(length) { n ->
            (0.54 - 0.46 * cos(2.0 * PI * n / denom)).toFloat()
        }
    }

    private fun hzToMelKaldi(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)

    /**
     * Constructs Kaldi-compatible triangular Mel filterbank bins [numMels][fftSize/2 + 1].
     */
    fun buildKaldiMelFilterbank(
        numMels: Int,
        fftSize: Int,
        sampleRate: Int,
        lowFreq: Float,
        highFreq: Float
    ): Array<FloatArray> {
        val numFftBins = fftSize / 2
        val fftBinWidth = sampleRate.toDouble() / fftSize.toDouble()
        val melLow = hzToMelKaldi(lowFreq.toDouble())
        val melHigh = hzToMelKaldi(highFreq.toDouble())
        val melDelta = (melHigh - melLow) / (numMels + 1)

        return Array(numMels) { m ->
            val leftMel = melLow + m * melDelta
            val centerMel = melLow + (m + 1) * melDelta
            val rightMel = melLow + (m + 2) * melDelta

            FloatArray(numFftBins + 1) { bin ->
                val mel = hzToMelKaldi(bin * fftBinWidth)
                val upSlope = (mel - leftMel) / (centerMel - leftMel)
                val downSlope = (rightMel - mel) / (rightMel - centerMel)
                max(0.0, min(upSlope, downSlope)).toFloat()
            }
        }
    }

    /**
     * Extracts [numFrames * 180] features (60 Kaldi log-mel fbanks + 60 delta + 60 delta-delta)
     * matching ClearerVoice-Studio's MossFormer2_SE_48K front-end.
     */
    fun extractKaldiFbankWithDeltas(
        samples48k: FloatArray,
        numFrames: Int = CHUNK_FRAMES
    ): FloatArray {
        val fbank = Array(numFrames) { FloatArray(NUM_MELS) }
        val fftRe = FloatArray(FFT_FBANK_SIZE)
        val fftIm = FloatArray(FFT_FBANK_SIZE)
        val frameBuf = FloatArray(WIN_LEN)
        val window = hammingWindow1920
        val filters = melFilterbank

        for (t in 0 until numFrames) {
            val offset = t * HOP_LEN
            var mean = 0.0
            for (i in 0 until WIN_LEN) {
                val sampleIdx = offset + i
                val v = if (sampleIdx < samples48k.size) samples48k[sampleIdx] * SCALE_IN else 0f
                frameBuf[i] = v
                mean += v
            }
            val dc = (mean / WIN_LEN).toFloat()

            // Remove DC offset, apply Kaldi preemphasis (0.97), apply symmetric Hamming window
            var prev = 0f
            for (i in 0 until WIN_LEN) {
                val centered = frameBuf[i] - dc
                val pre = if (i == 0) centered * (1f - PREEMPHASIS) else centered - PREEMPHASIS * prev
                prev = centered
                fftRe[i] = pre * window[i]
                fftIm[i] = 0f
            }
            for (i in WIN_LEN until FFT_FBANK_SIZE) {
                fftRe[i] = 0f
                fftIm[i] = 0f
            }

            fftRadix2(fftRe, fftIm, inverse = false)

            val halfBins = FFT_FBANK_SIZE / 2 + 1
            val power = FloatArray(halfBins) { b ->
                val re = fftRe[b]
                val im = fftIm[b]
                re * re + im * im
            }

            val melRow = fbank[t]
            for (m in 0 until NUM_MELS) {
                val weights = filters[m]
                var energy = 0.0
                for (b in 0 until halfBins) {
                    val w = weights[b]
                    if (w > 0f) energy += power[b] * w
                }
                melRow[m] = ln(max(energy.toFloat(), EPS))
            }
        }

        val delta = computeDeltas(fbank, winLength = 5)
        val deltaDelta = computeDeltas(delta, winLength = 5)

        val features = FloatArray(numFrames * FEATURE_DIM)
        for (t in 0 until numFrames) {
            val base = t * FEATURE_DIM
            System.arraycopy(fbank[t], 0, features, base, NUM_MELS)
            System.arraycopy(delta[t], 0, features, base + NUM_MELS, NUM_MELS)
            System.arraycopy(deltaDelta[t], 0, features, base + NUM_MELS * 2, NUM_MELS)
        }
        return features
    }

    /**
     * Exact equivalent of `torchaudio.functional.compute_deltas(win_length=5, mode='replicate')`.
     */
    fun computeDeltas(frames: Array<FloatArray>, winLength: Int = 5): Array<FloatArray> {
        val tCount = frames.size
        if (tCount == 0) return emptyArray()
        val dim = frames[0].size
        val n = (winLength - 1) / 2 // 2 for winLength=5
        var denom = 0f
        for (i in 1..n) denom += 2f * i * i // 10.0 for n=2

        return Array(tCount) { t ->
            FloatArray(dim) { d ->
                var acc = 0f
                for (k in -n..n) {
                    if (k == 0) continue
                    val idx = (t + k).coerceIn(0, tCount - 1)
                    acc += k * frames[idx][d]
                }
                acc / denom
            }
        }
    }

    /**
     * Computes 1920-point onesided STFT matching `torch.stft(..., n_fft=1920, hop_length=384,
     * win_length=1920, window=hamming(1920, periodic=False), center=False)`.
     * Returns Pair(stftRe[numFrames * 961], stftIm[numFrames * 961]).
     */
    fun stft1920(
        samples48k: FloatArray,
        numFrames: Int = CHUNK_FRAMES
    ): Pair<FloatArray, FloatArray> {
        val outRe = FloatArray(numFrames * NUM_BINS_1920)
        val outIm = FloatArray(numFrames * NUM_BINS_1920)
        val bufRe = FloatArray(WIN_LEN)
        val bufIm = FloatArray(WIN_LEN)
        val window = hammingWindow1920

        for (t in 0 until numFrames) {
            val offset = t * HOP_LEN
            for (i in 0 until WIN_LEN) {
                val sampleIdx = offset + i
                bufRe[i] = if (sampleIdx < samples48k.size) samples48k[sampleIdx] * SCALE_IN * window[i] else 0f
                bufIm[i] = 0f
            }
            fft1920(bufRe, bufIm, inverse = false)
            val base = t * NUM_BINS_1920
            System.arraycopy(bufRe, 0, outRe, base, NUM_BINS_1920)
            System.arraycopy(bufIm, 0, outIm, base, NUM_BINS_1920)
        }
        return outRe to outIm
    }

    /**
     * Applies real spectral mask [numFrames * 961] to STFT and synthesizes time-domain audio
     * via exact 1920-point overlap-add ISTFT with COLA window-squared normalization.
     */
    fun applyMaskAndIstft1920(
        stftRe: FloatArray,
        stftIm: FloatArray,
        mask: FloatArray,
        numFrames: Int = CHUNK_FRAMES,
        outputLength: Int = CHUNK_SAMPLES
    ): FloatArray {
        val output = FloatArray(outputLength)
        val norm = FloatArray(outputLength)
        val bufRe = FloatArray(WIN_LEN)
        val bufIm = FloatArray(WIN_LEN)
        val window = hammingWindow1920

        for (t in 0 until numFrames) {
            val base = t * NUM_BINS_1920
            // Positive frequencies 0..960
            for (b in 0 until NUM_BINS_1920) {
                val m = mask[base + b].coerceIn(0f, 4f)
                bufRe[b] = stftRe[base + b] * m
                bufIm[b] = stftIm[base + b] * m
            }
            // Hermitian conjugate symmetry for negative frequencies 961..1919
            for (b in 1 until NUM_BINS_1920 - 1) {
                bufRe[WIN_LEN - b] = bufRe[b]
                bufIm[WIN_LEN - b] = -bufIm[b]
            }

            fft1920(bufRe, bufIm, inverse = true)

            val offset = t * HOP_LEN
            val limit = min(WIN_LEN, outputLength - offset)
            for (i in 0 until limit) {
                val w = window[i]
                output[offset + i] += bufRe[i] * w
                norm[offset + i] += w * w
            }
        }

        val invScale = 1.0f / SCALE_IN
        for (i in 0 until outputLength) {
            val n = norm[i]
            output[i] = if (n > 1e-8f) (output[i] / n) * invScale else 0f
        }
        return output
    }

    /**
     * Exact mixed-radix 1920-point FFT/IFFT (`1920 = 15 * 128`).
     * Uses Cooley-Tukey decomposition:
     *   1. 15 independent 128-point radix-2 FFTs
     *   2. Twiddle multiplication
     *   3. 128 independent 15-point DFTs
     */
    fun fft1920(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val sign = if (inverse) -1f else 1f
        val tempRe = FloatArray(WIN_LEN)
        val tempIm = FloatArray(WIN_LEN)
        val subRe = FloatArray(N_RADIX_B)
        val subIm = FloatArray(N_RADIX_B)

        // Step 1: For each p in 0..14, run 128-pt FFT on x[15*q + p]
        for (p in 0 until N_RADIX_A) {
            for (q in 0 until N_RADIX_B) {
                val idx = q * N_RADIX_A + p
                subRe[q] = re[idx]
                subIm[q] = im[idx]
            }
            fftRadix2(subRe, subIm, inverse = inverse)
            // Multiply by twiddle W_1920^(p * k2)
            val twBase = p * N_RADIX_B
            for (k2 in 0 until N_RADIX_B) {
                val wr = twiddle1920FwdRe[twBase + k2]
                val wi = twiddle1920FwdIm[twBase + k2] * sign
                val xr = subRe[k2]
                val xi = subIm[k2]
                // Note: if inverse, fftRadix2 already divided by 128; we divide by 15 at the end
                tempRe[twBase + k2] = xr * wr - xi * wi
                tempIm[twBase + k2] = xr * wi + xi * wr
            }
        }

        // Step 2: For each k2 in 0..127, run 15-pt DFT across p in 0..14 -> output at k = k2 + 128*k1
        val inv15 = if (inverse) 1.0f / N_RADIX_A else 1.0f
        for (k2 in 0 until N_RADIX_B) {
            for (k1 in 0 until N_RADIX_A) {
                var sumRe = 0f
                var sumIm = 0f
                val dftRow = k1 * N_RADIX_A
                for (p in 0 until N_RADIX_A) {
                    val wr = dft15FwdRe[dftRow + p]
                    val wi = dft15FwdIm[dftRow + p] * sign
                    val xr = tempRe[p * N_RADIX_B + k2]
                    val xi = tempIm[p * N_RADIX_B + k2]
                    sumRe += xr * wr - xi * wi
                    sumIm += xr * wi + xi * wr
                }
                val outIdx = k2 + k1 * N_RADIX_B
                re[outIdx] = sumRe * inv15
                im[outIdx] = sumIm * inv15
            }
        }
    }

    /**
     * Standard in-place iterative Cooley-Tukey radix-2 FFT for power-of-two lengths (128, 2048).
     */
    fun fftRadix2(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n ushr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        val angleSign = if (inverse) 2.0 * PI else -2.0 * PI
        var len = 2
        while (len <= n) {
            val halfLen = len ushr 1
            val ang = angleSign / len
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()

            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                for (k in 0 until halfLen) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + halfLen] * wRe - im[i + k + halfLen] * wIm
                    val vIm = re[i + k + halfLen] * wIm + im[i + k + halfLen] * wRe

                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + halfLen] = uRe - vRe
                    im[i + k + halfLen] = uIm - vIm

                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    val nextWIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                    wIm = nextWIm
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1.0f / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    /**
     * High-quality linear resampler for mono float PCM.
     */
    fun resampleMono(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = max(1, (input.size / ratio).toInt())
        val output = FloatArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = floor(srcPos).toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceAtMost(input.lastIndex)
            val frac = (srcPos - idx0).toFloat()
            output[i] = input[idx0] + (input[idx1] - input[idx0]) * frac
        }
        return output
    }

    /**
     * Optional studio voice polish:
     * 1. 85 Hz 1st-order high-pass filter (removes mic handling rumble / wind pop)
     * 2. Gentle RMS speech loudness normalization + soft tanh limiter
     */
    fun applySpeechPolish(samples: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray {
        if (samples.isEmpty()) return samples
        val out = FloatArray(samples.size)

        // 1. High-pass at 85 Hz
        val rc = 1.0 / (2.0 * PI * 85.0)
        val dt = 1.0 / sampleRate.toDouble()
        val alpha = (rc / (rc + dt)).toFloat()
        var prevIn = 0f
        var prevOut = 0f
        var energySum = 0.0
        for (i in samples.indices) {
            val x = samples[i]
            val y = alpha * (prevOut + x - prevIn)
            prevIn = x
            prevOut = y
            out[i] = y
            energySum += y * y
        }

        // 2. Target broadcast speech RMS (~ -16 dBFS = 0.16) with gentle cap
        val rms = sqrt(energySum / samples.size).toFloat()
        val gain = if (rms > 1e-4f) (0.15f / rms).coerceIn(0.8f, 2.6f) else 1.0f

        for (i in out.indices) {
            val boosted = out[i] * gain
            // Soft ceiling above 0.85 to preserve natural speech dynamics without hard clipping
            out[i] = if (abs(boosted) > 0.85f) {
                (tanh(boosted.toDouble()) * 0.96).toFloat()
            } else {
                boosted
            }
        }
        return out
    }

    /**
     * Writes standard 16-bit PCM mono WAV file.
     */
    fun writeWav16BitMono(file: File, samples: FloatArray, sampleRate: Int = SAMPLE_RATE) {
        val dataSize = samples.size * 2
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray())
            putInt(dataSize)
        }

        FileOutputStream(file).buffered(64 * 1024).use { fos ->
            fos.write(header.array())
            val pcmBytes = ByteArray(min(65536, max(2, dataSize)))
            var sampleCursor = 0
            while (sampleCursor < samples.size) {
                var bytePos = 0
                while (sampleCursor < samples.size && bytePos + 1 < pcmBytes.size) {
                    val s = (samples[sampleCursor].coerceIn(-1f, 1f) * 32767f).toInt()
                    pcmBytes[bytePos] = (s and 0xFF).toByte()
                    pcmBytes[bytePos + 1] = ((s shr 8) and 0xFF).toByte()
                    bytePos += 2
                    sampleCursor++
                }
                fos.write(pcmBytes, 0, bytePos)
            }
            fos.flush()
        }
    }

    /**
     * Reads 16-bit PCM mono WAV file back to normalized float samples.
     */
    fun readWav16BitMono(file: File): FloatArray {
        DataInputStream(FileInputStream(file).buffered()).use { dis ->
            val header = ByteArray(44)
            dis.readFully(header)
            val dataBytes = (file.length() - 44L).coerceAtLeast(0L).toInt()
            val raw = ByteArray(dataBytes)
            dis.readFully(raw)
            val count = dataBytes / 2
            val out = FloatArray(count)
            for (i in 0 until count) {
                val lo = raw[i * 2].toInt() and 0xFF
                val hi = raw[i * 2 + 1].toInt()
                val sample = (hi shl 8) or lo
                out[i] = sample / 32768.0f
            }
            return out
        }
    }
}
