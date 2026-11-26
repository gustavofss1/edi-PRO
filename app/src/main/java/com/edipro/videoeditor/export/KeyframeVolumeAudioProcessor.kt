package com.edipro.videoeditor.export

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.edipro.videoeditor.model.VolumeAutomation
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Media3 AudioProcessor that applies sample-accurate 3-level keyframe volume automation
 * (Geral / Master x Faixa / Track x Objeto / Clip) during hardware MP4 export.
 */
@OptIn(UnstableApi::class)
class KeyframeVolumeAudioProcessor(
    private val masterVolume: VolumeAutomation,
    private val trackVolume: VolumeAutomation,
    private val clipVolume: VolumeAutomation,
    private val clipProjectStartMs: Long,
    private val stemVolume: VolumeAutomation? = null,
    private val stemMutedBySolo: Boolean = false
) : BaseAudioProcessor() {

    private var framesProcessed: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        framesProcessed = 0L
    }

    override fun onReset() {
        framesProcessed = 0L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        val bytesPerFrame = channels * 2
        val frameCount = remaining / bytesPerFrame

        val outBuffer = replaceOutputBuffer(remaining)

        for (f in 0 until frameCount) {
            val localMs = (framesProcessed * 1000L) / sampleRate
            val projectMs = clipProjectStartMs + localMs
            val baseGain = VolumeAutomation.evaluateCompositeGain(
                master = masterVolume,
                track = trackVolume,
                clip = clipVolume,
                projectTimeMs = projectMs,
                clipStartMs = clipProjectStartMs
            )
            val stemGain = when {
                stemMutedBySolo -> 0f
                stemVolume != null -> stemVolume.evaluateGain(localMs)
                else -> 1f
            }
            val gain = (baseGain * stemGain).coerceIn(0f, 3.0f)

            for (c in 0 until channels) {
                val sampleShort = inputBuffer.short
                val scaled = (sampleShort / 32768.0f) * gain
                // Soft clip if boosted above 100% to prevent harsh digital distortion
                val limited = if (scaled > 0.92f || scaled < -0.92f) {
                    tanh(scaled.toDouble()).toFloat()
                } else {
                    scaled
                }
                val outInt = (limited * 32767.0f).roundToInt().coerceIn(-32768, 32767)
                outBuffer.putShort(outInt.toShort())
            }
            framesProcessed++
        }

        // Copy any trailing leftover byte safely
        while (inputBuffer.hasRemaining()) {
            outBuffer.put(inputBuffer.get())
        }
        outBuffer.flip()
    }
}
