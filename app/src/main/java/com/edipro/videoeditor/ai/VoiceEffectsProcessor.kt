package com.edipro.videoeditor.ai

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.edipro.videoeditor.model.VoiceEffectType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Real-time-quality DSP voice effects processor preserving exact audio duration
 * so effected speech remains 100% synchronized with video frames:
 *  - Esquilo (Chipmunk): WSOLA duration-preserving upward pitch shift (+6.8 semitones)
 *  - Gigante (Giant): WSOLA duration-preserving downward pitch shift (-6.7 semitones) + bass warmth
 *  - Robô (Robot): 64 Hz ring modulation + metallic 11.5 ms comb resonator
 *  - Eco (Echo): Multi-tap damped hall delay (220/440/660/880 ms)
 */
class VoiceEffectsProcessor(private val context: Context) {

    private val cacheDir: File
        get() = File(context.cacheDir, "voice_fx").apply { if (!exists()) mkdirs() }

    suspend fun applyVoiceEffect(
        clipId: String,
        sourceUri: Uri,
        effect: VoiceEffectType,
        intensity: Float,
        onProgress: (Float, String) -> Unit
    ): Result<File?> = withContext(Dispatchers.Default) {
        if (effect == VoiceEffectType.NONE) {
            return@withContext Result.success(null)
        }
        try {
            onProgress(0.10f, "Decodificando áudio do clipe...")
            val (left, right, sampleRate) = MediaAudioDecoder.decodeUriToStereoFloatPcm(context, sourceUri)
            if (left.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Este clipe não possui faixa de áudio."))
            }

            // Downmix to mono 48 kHz for crisp vocal processing
            val monoRaw = FloatArray(left.size) { i -> (left[i] + right[i]) * 0.5f }
            val mono48k = AudioDsp.resampleMono(monoRaw, sampleRate, AudioDsp.SAMPLE_RATE)

            onProgress(0.45f, "Aplicando efeito ${effect.label}...")
            val processed = processSamples(mono48k, AudioDsp.SAMPLE_RATE, effect, intensity)

            onProgress(0.88f, "Salvando áudio processado...")
            val outFile = File(cacheDir, "${clipId}_${effect.name.lowercase()}_${System.currentTimeMillis()}.wav")
            AudioDsp.writeWav16BitMono(outFile, processed, AudioDsp.SAMPLE_RATE)
            onProgress(1.0f, "Efeito ${effect.label} aplicado!")
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        /**
         * Pure DSP entry point (unit-testable without Android runtime).
         * Always returns an array of the exact same length as [input].
         */
        fun processSamples(
            input: FloatArray,
            sampleRate: Int,
            effect: VoiceEffectType,
            intensity: Float = 0.85f
        ): FloatArray {
            if (input.isEmpty() || effect == VoiceEffectType.NONE) return input.copyOf()
            val mix = intensity.coerceIn(0.1f, 1.0f)

            val wet = when (effect) {
                VoiceEffectType.NONE -> input.copyOf()
                VoiceEffectType.CHIPMUNK -> {
                    val pitch = 1.0f + 0.52f * mix // up to 1.52x (~+7.2 semitones)
                    val shifted = pitchShiftPreserveDuration(input, sampleRate, pitch)
                    applyHighPresence(shifted, sampleRate, 0.25f * mix)
                }
                VoiceEffectType.GIANT -> {
                    val pitch = 1.0f - 0.34f * mix // down to 0.66x (~-7.2 semitones)
                    val shifted = pitchShiftPreserveDuration(input, sampleRate, pitch)
                    applyBassWarmth(shifted, sampleRate, 0.45f * mix)
                }
                VoiceEffectType.ROBOT -> applyRobotEffect(input, sampleRate, mix)
                VoiceEffectType.ECHO -> applyEchoEffect(input, sampleRate, mix)
            }

            // Soft limiter to guarantee zero digital clipping
            for (i in wet.indices) {
                val v = wet[i]
                wet[i] = if (abs(v) > 0.92f) tanh(v.toDouble()).toFloat() else v
            }
            return wet
        }

        /**
         * Duration-preserving pitch shifter using linear resampling + WSOLA (Waveform Similarity
         * Overlap-Add) time-scale modification so the output matches [input.size] sample-for-sample.
         */
        fun pitchShiftPreserveDuration(
            input: FloatArray,
            sampleRate: Int,
            pitchFactor: Float
        ): FloatArray {
            val factor = pitchFactor.coerceIn(0.5f, 2.0f)
            if (abs(factor - 1.0f) < 0.01f) return input.copyOf()

            // Step 1: Time-stretch by `factor` using WSOLA (so length becomes input.size * factor)
            val stretchedLen = max(1, (input.size * factor).roundToInt())
            val stretched = wsolaTimeStretch(input, sampleRate, factor, stretchedLen)

            // Step 2: Resample stretched signal back to exact `input.size` -> shifts pitch by `factor`
            val output = FloatArray(input.size)
            val ratio = (stretched.size - 1).toDouble() / max(1, input.size - 1).toDouble()
            for (i in input.indices) {
                val pos = i * ratio
                val i0 = floor(pos).toInt().coerceIn(0, stretched.lastIndex)
                val i1 = (i0 + 1).coerceAtMost(stretched.lastIndex)
                val frac = (pos - i0).toFloat()
                output[i] = stretched[i0] + (stretched[i1] - stretched[i0]) * frac
            }
            return output
        }

        private fun wsolaTimeStretch(
            input: FloatArray,
            sampleRate: Int,
            stretchFactor: Float,
            targetLen: Int
        ): FloatArray {
            val winSize = (sampleRate * 0.028f).roundToInt().coerceIn(256, 2048) // ~28 ms grain
            val halfWin = winSize / 2
            val searchRange = (winSize / 4).coerceAtLeast(32)
            val window = FloatArray(winSize) { n ->
                (0.5 * (1.0 - cos(2.0 * PI * n / (winSize - 1)))).toFloat()
            }

            val output = FloatArray(targetLen)
            val norm = FloatArray(targetLen)

            val synthesisHop = halfWin
            var outPos = 0
            var prevSourceEnd = halfWin

            while (outPos < targetLen) {
                val nominalInPos = (outPos / stretchFactor).roundToInt()
                val minSearch = max(0, nominalInPos - searchRange)
                val maxSearch = min(max(0, input.size - winSize), nominalInPos + searchRange)

                // Find best waveform alignment using normalized cross-correlation against previous tail
                var bestInPos = nominalInPos.coerceIn(0, max(0, input.size - 1))
                if (outPos > 0 && maxSearch > minSearch && prevSourceEnd + halfWin < input.size) {
                    var bestCorr = Float.NEGATIVE_INFINITY
                    val step = 4 // fast coarse-fine stride
                    var cand = minSearch
                    while (cand <= maxSearch) {
                        var corr = 0f
                        var j = 0
                        while (j < halfWin && cand + j < input.size && prevSourceEnd + j < input.size) {
                            corr += input[cand + j] * input[prevSourceEnd + j]
                            j += 2
                        }
                        if (corr > bestCorr) {
                            bestCorr = corr
                            bestInPos = cand
                        }
                        cand += step
                    }
                }

                val limit = min(winSize, min(targetLen - outPos, input.size - bestInPos))
                for (i in 0 until limit) {
                    val w = window[i]
                    output[outPos + i] += input[bestInPos + i] * w
                    norm[outPos + i] += w
                }

                prevSourceEnd = (bestInPos + synthesisHop).coerceAtMost(max(0, input.size - 1))
                outPos += synthesisHop
            }

            for (i in output.indices) {
                if (norm[i] > 1e-5f) output[i] /= norm[i]
            }
            return output
        }

        private fun applyRobotEffect(input: FloatArray, sampleRate: Int, intensity: Float): FloatArray {
            val out = FloatArray(input.size)
            val carrierFreq = 64.0
            val combDelay = (sampleRate * 0.0115).roundToInt().coerceAtLeast(32) // ~11.5 ms metallic resonance
            val combBuf = FloatArray(combDelay)
            var combIdx = 0
            val feedback = 0.54f * intensity

            for (i in input.indices) {
                val x = input[i]
                val phase = 2.0 * PI * carrierFreq * i / sampleRate
                val mod = (0.75 * sin(phase) + 0.25 * sin(phase * 2.0)).toFloat()
                val ringMod = x * mod * 1.45f

                val delayed = combBuf[combIdx]
                val combOut = ringMod + delayed * feedback
                combBuf[combIdx] = combOut.coerceIn(-1.5f, 1.5f)
                combIdx = (combIdx + 1) % combDelay

                out[i] = x * (1f - intensity) + combOut * intensity
            }
            return out
        }

        private fun applyEchoEffect(input: FloatArray, sampleRate: Int, intensity: Float): FloatArray {
            val out = input.copyOf()
            val tapMs = intArrayOf(220, 440, 660, 880)
            val tapGains = floatArrayOf(0.55f, 0.36f, 0.22f, 0.13f)

            // Create warm low-passed reflection source so echoes sit naturally behind speech
            val warm = FloatArray(input.size)
            val lpAlpha = 0.24f
            var lpPrev = 0f
            for (i in input.indices) {
                lpPrev += lpAlpha * (input[i] - lpPrev)
                warm[i] = lpPrev
            }

            for (t in tapMs.indices) {
                val delaySamples = (sampleRate * tapMs[t] / 1000.0).roundToInt()
                val g = tapGains[t] * intensity
                if (delaySamples < out.size) {
                    for (i in delaySamples until out.size) {
                        out[i] += warm[i - delaySamples] * g
                    }
                }
            }
            return out
        }

        private fun applyHighPresence(input: FloatArray, sampleRate: Int, amount: Float): FloatArray {
            if (amount <= 0f) return input
            val out = FloatArray(input.size)
            var prev = 0f
            for (i in input.indices) {
                val hp = input[i] - 0.88f * prev
                prev = input[i]
                out[i] = input[i] + hp * amount
            }
            return out
        }

        private fun applyBassWarmth(input: FloatArray, sampleRate: Int, amount: Float): FloatArray {
            if (amount <= 0f) return input
            val out = FloatArray(input.size)
            val rc = 1.0 / (2.0 * PI * 190.0)
            val dt = 1.0 / sampleRate.toDouble()
            val alpha = (dt / (rc + dt)).toFloat()
            var lp = 0f
            for (i in input.indices) {
                lp += alpha * (input[i] - lp)
                out[i] = input[i] + lp * amount
            }
            return out
        }
    }
}

/**
 * Shared stereo MediaCodec PCM decoder and stereo WAV writer used by Voice Effects and SCNet.
 */
object MediaAudioDecoder {

    data class StereoPcm(
        val left: FloatArray,
        val right: FloatArray,
        val sampleRate: Int
    )

    fun decodeUriToStereoFloatPcm(context: Context, uri: Uri): StereoPcm {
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
                return StereoPcm(FloatArray(0), FloatArray(0), 44_100)
            }

            extractor.selectTrack(audioTrackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val pcmOut = ByteArrayOutputStream(512 * 1024)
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
            val shortBuf = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val frameCount = shortBuf.remaining() / channelCount
            val left = FloatArray(frameCount)
            val right = FloatArray(frameCount)

            if (channelCount == 1) {
                for (f in 0 until frameCount) {
                    val v = shortBuf.get(f) / 32768.0f
                    left[f] = v
                    right[f] = v
                }
            } else {
                for (f in 0 until frameCount) {
                    left[f] = shortBuf.get(f * channelCount) / 32768.0f
                    right[f] = shortBuf.get(f * channelCount + 1) / 32768.0f
                }
            }
            return StereoPcm(left, right, sampleRate)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    fun writeWav16BitStereo(file: File, left: FloatArray, right: FloatArray, sampleRate: Int = 44_100) {
        val frames = min(left.size, right.size)
        val dataSize = frames * 4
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
            putShort(4) // Block align (2 ch * 2 bytes)
            putShort(16) // 16-bit
            put("data".toByteArray())
            putInt(dataSize)
        }

        FileOutputStream(file).buffered(64 * 1024).use { fos ->
            fos.write(header.array())
            val buf = ByteArray(min(65536, max(4, dataSize)))
            var frameIdx = 0
            while (frameIdx < frames) {
                var pos = 0
                while (frameIdx < frames && pos + 3 < buf.size) {
                    val l = (left[frameIdx].coerceIn(-1f, 1f) * 32767f).toInt()
                    val r = (right[frameIdx].coerceIn(-1f, 1f) * 32767f).toInt()
                    buf[pos] = (l and 0xFF).toByte()
                    buf[pos + 1] = ((l shr 8) and 0xFF).toByte()
                    buf[pos + 2] = (r and 0xFF).toByte()
                    buf[pos + 3] = ((r shr 8) and 0xFF).toByte()
                    pos += 4
                    frameIdx++
                }
                fos.write(buf, 0, pos)
            }
            fos.flush()
        }
    }
}
