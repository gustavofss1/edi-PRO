package com.edipro.desktop.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.desktop.platform.SystemMemoryInspector
import com.edipro.videoeditor.ai.AudioDsp
import com.edipro.videoeditor.ai.SmartCutAudioMath
import com.edipro.videoeditor.ai.WhisperAudioMath
import com.edipro.videoeditor.ai.WhisperBpeTokenizer
import com.edipro.videoeditor.ai.fromVocabFile
import com.edipro.videoeditor.model.BeatAnalysisResult
import com.edipro.videoeditor.model.BeatDensityMode
import com.edipro.videoeditor.model.CaptionLanguage
import com.edipro.videoeditor.model.CaptionSegment
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.SilenceAnalysisResult
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.WhisperModelVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Shared low-RAM ONNX Runtime SessionOptions tuned for Intel Core i3-1005G1 (2 cores / 4 threads)
 * and 8 GB RAM Zorin OS PCs: disables Arena/MemPattern so native memory stays bounded and predictable.
 */
object DesktopOrtOptions {
    fun create(
        intraThreads: Int = 2,
        optLevel: OrtSession.SessionOptions.OptLevel = OrtSession.SessionOptions.OptLevel.BASIC_OPT
    ): OrtSession.SessionOptions {
        val safeThreads = intraThreads.coerceIn(1, max(1, Runtime.getRuntime().availableProcessors() / 2))
        return OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(safeThreads)
            setInterOpNumThreads(1)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setOptimizationLevel(optLevel)
        }
    }
}

/**
 * 1. Duration-preserving Voice Effects DSP (Chipmunk, Giant, Robot, Echo) on Desktop.
 */
class DesktopVoiceEffectsEngine(
    private val cacheDir: File = File(DesktopPaths.aiCacheDir, "voice_fx").apply { mkdirs() }
) {
    suspend fun applyVoiceEffect(
        clipId: String,
        sourceFile: File,
        effect: VoiceEffectType,
        intensity: Float,
        onProgress: (Float, String) -> Unit
    ): Result<File?> = withContext(Dispatchers.Default) {
        if (effect == VoiceEffectType.NONE) return@withContext Result.success(null)
        try {
            onProgress(0.10f, "Decodificando áudio do clipe (48 kHz)...")
            val mono48k = DesktopMediaEngine.extractAudioPcm(sourceFile, sampleRate = AudioDsp.SAMPLE_RATE, channels = 1)
            if (mono48k.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Este clipe não possui faixa de áudio."))
            }
            onProgress(0.45f, "Aplicando efeito ${effect.label}...")
            val processed = processSamples(mono48k, AudioDsp.SAMPLE_RATE, effect, intensity)
            onProgress(0.88f, "Salvando áudio processado...")
            val outFile = File(cacheDir, "${clipId}_${effect.name.lowercase()}_${System.currentTimeMillis()}.wav")
            AudioDsp.writeWav16BitMono(outFile, processed, AudioDsp.SAMPLE_RATE)
            onProgress(1f, "Efeito ${effect.label} aplicado!")
            Result.success(outFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao aplicar efeito de voz."))
        }
    }

    companion object {
        fun processSamples(input: FloatArray, sampleRate: Int, effect: VoiceEffectType, intensity: Float): FloatArray {
            if (input.isEmpty() || effect == VoiceEffectType.NONE) return input.copyOf()
            val mix = intensity.coerceIn(0.1f, 1.0f)
            val wet = when (effect) {
                VoiceEffectType.NONE -> input.copyOf()
                VoiceEffectType.CHIPMUNK -> {
                    val shifted = pitchShiftPreserveDuration(input, sampleRate, 1.0f + 0.52f * mix)
                    applyHighPresence(shifted, 0.25f * mix)
                }
                VoiceEffectType.GIANT -> {
                    val shifted = pitchShiftPreserveDuration(input, sampleRate, 1.0f - 0.34f * mix)
                    applyBassWarmth(shifted, sampleRate, 0.45f * mix)
                }
                VoiceEffectType.ROBOT -> applyRobotEffect(input, sampleRate, mix)
                VoiceEffectType.ECHO -> applyEchoEffect(input, sampleRate, mix)
            }
            for (i in wet.indices) {
                val v = wet[i]
                wet[i] = if (abs(v) > 0.92f) tanh(v.toDouble()).toFloat() else v
            }
            return wet
        }

        private fun pitchShiftPreserveDuration(input: FloatArray, sampleRate: Int, pitchFactor: Float): FloatArray {
            val factor = pitchFactor.coerceIn(0.5f, 2.0f)
            if (abs(factor - 1.0f) < 0.01f) return input.copyOf()
            val stretchedLen = max(1, (input.size * factor).roundToInt())
            val stretched = wsolaTimeStretch(input, sampleRate, factor, stretchedLen)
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

        private fun wsolaTimeStretch(input: FloatArray, sampleRate: Int, stretchFactor: Float, targetLen: Int): FloatArray {
            val winSize = (sampleRate * 0.028f).roundToInt().coerceIn(256, 2048)
            val halfWin = winSize / 2
            val searchRange = (winSize / 4).coerceAtLeast(32)
            val window = FloatArray(winSize) { n -> (0.5 * (1.0 - cos(2.0 * PI * n / (winSize - 1)))).toFloat() }
            val output = FloatArray(targetLen)
            val norm = FloatArray(targetLen)
            var outPos = 0
            var prevSourceEnd = halfWin
            while (outPos < targetLen) {
                val nominalInPos = (outPos / stretchFactor).roundToInt()
                val minSearch = max(0, nominalInPos - searchRange)
                val maxSearch = min(max(0, input.size - winSize), nominalInPos + searchRange)
                var bestInPos = nominalInPos.coerceIn(0, max(0, input.size - 1))
                if (outPos > 0 && maxSearch > minSearch && prevSourceEnd + halfWin < input.size) {
                    var bestCorr = Float.NEGATIVE_INFINITY
                    var cand = minSearch
                    while (cand <= maxSearch) {
                        var corr = 0f
                        var j = 0
                        while (j < halfWin && cand + j < input.size && prevSourceEnd + j < input.size) {
                            corr += input[cand + j] * input[prevSourceEnd + j]
                            j += 2
                        }
                        if (corr > bestCorr) { bestCorr = corr; bestInPos = cand }
                        cand += 4
                    }
                }
                val limit = min(winSize, min(targetLen - outPos, input.size - bestInPos))
                for (i in 0 until limit) {
                    val w = window[i]
                    output[outPos + i] += input[bestInPos + i] * w
                    norm[outPos + i] += w
                }
                prevSourceEnd = (bestInPos + halfWin).coerceAtMost(max(0, input.size - 1))
                outPos += halfWin
            }
            for (i in output.indices) if (norm[i] > 1e-5f) output[i] /= norm[i]
            return output
        }

        private fun applyRobotEffect(input: FloatArray, sampleRate: Int, intensity: Float): FloatArray {
            val out = FloatArray(input.size)
            val combDelay = (sampleRate * 0.0115).roundToInt().coerceAtLeast(32)
            val combBuf = FloatArray(combDelay)
            var combIdx = 0
            val feedback = 0.54f * intensity
            for (i in input.indices) {
                val x = input[i]
                val phase = 2.0 * PI * 64.0 * i / sampleRate
                val ringMod = x * (0.75 * sin(phase) + 0.25 * sin(phase * 2.0)).toFloat() * 1.45f
                val combOut = ringMod + combBuf[combIdx] * feedback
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
            val warm = FloatArray(input.size)
            var lpPrev = 0f
            for (i in input.indices) {
                lpPrev += 0.24f * (input[i] - lpPrev)
                warm[i] = lpPrev
            }
            for (t in tapMs.indices) {
                val d = (sampleRate * tapMs[t] / 1000.0).roundToInt()
                val g = tapGains[t] * intensity
                if (d < out.size) {
                    for (i in d until out.size) out[i] += warm[i - d] * g
                }
            }
            return out
        }

        private fun applyHighPresence(input: FloatArray, amount: Float): FloatArray {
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
 * 2. MossFormer2-SE-48K ONNX speech denoising engine on Desktop.
 */
class DesktopMossFormer2Engine(
    private val models: DesktopModelManager,
    private val cacheDir: File = File(DesktopPaths.aiCacheDir, "ai_enhanced").apply { mkdirs() }
) {
    suspend fun enhanceClipAudio(
        clipId: String,
        sourceFile: File,
        mixAmount: Float,
        speechBoost: Boolean,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.Default) {
        if (!models.isMossFormerReady()) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo MossFormer2-SE-48K primeiro."))
        }
        try {
            onProgress(0.06f, "Extraindo áudio do vídeo (48 kHz)...")
            val audio48k = DesktopMediaEngine.extractAudioPcm(sourceFile, sampleRate = AudioDsp.SAMPLE_RATE, channels = 1)
            if (audio48k.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Este clipe não possui faixa de áudio."))
            }

            onProgress(0.18f, "Carregando MossFormer2-SE-48K ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2)

            val enhanced48k = ortEnv.createSession(models.mossFormerFile().absolutePath, opts).use { session ->
                val inputName = session.inputNames.firstOrNull() ?: "fbanks"
                val totalSamples = audio48k.size
                val chunkLen = AudioDsp.CHUNK_SAMPLES
                val overlap = 24_000
                val step = chunkLen - overlap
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
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val frac = 0.22f + 0.68f * (idx.toFloat() / starts.size.coerceAtLeast(1).toFloat())
                    onProgress(frac, "Removendo ruído com IA (bloco ${idx + 1}/${starts.size})...")

                    val copyLen = min(chunkLen, totalSamples - startPos)
                    chunkBuf.fill(0f)
                    System.arraycopy(audio48k, startPos, chunkBuf, 0, copyLen)

                    val features = AudioDsp.extractKaldiFbankWithDeltas(chunkBuf, AudioDsp.CHUNK_FRAMES)
                    val (stftRe, stftIm) = AudioDsp.stft1920(chunkBuf, AudioDsp.CHUNK_FRAMES)

                    val maskFlat = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(features), inputShape).use { inp ->
                        session.run(mapOf(inputName to inp)).use { results ->
                            val outTensor = results[0] as OnnxTensor
                            val fb = outTensor.floatBuffer
                            val expected = AudioDsp.CHUNK_FRAMES * AudioDsp.NUM_BINS_1920
                            FloatArray(expected).also { fb.get(it, 0, min(expected, fb.remaining())) }
                        }
                    }

                    val cleanChunk = AudioDsp.applyMaskAndIstft1920(
                        stftRe = stftRe,
                        stftIm = stftIm,
                        mask = maskFlat,
                        numFrames = AudioDsp.CHUNK_FRAMES,
                        outputLength = chunkLen
                    )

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
                    if (weightSum[i] > 1e-6f) output[i] /= weightSum[i]
                }
                output
            }

            onProgress(0.92f, "Finalizando clareza da fala...")
            val polished = if (speechBoost) AudioDsp.applySpeechPolish(enhanced48k, AudioDsp.SAMPLE_RATE) else enhanced48k
            val wet = mixAmount.coerceIn(0f, 1f)
            val dry = 1f - wet
            val mixed = FloatArray(audio48k.size) { i -> (audio48k[i] * dry + polished[i] * wet).coerceIn(-1f, 1f) }

            val outFile = File(cacheDir, "${clipId}_mossformer2_${System.currentTimeMillis()}.wav")
            AudioDsp.writeWav16BitMono(outFile, mixed, AudioDsp.SAMPLE_RATE)
            onProgress(1f, "Voz aprimorada com sucesso!")
            Result.success(outFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao aprimorar voz com MossFormer2."))
        }
    }
}

/**
 * 3. SCNet 4-Stem Audio Separator (Vocals, Drums, Bass, Other) with Linux `/proc/meminfo` RAM guard
 *    and disk-streaming 44.1 kHz stereo WAV generation.
 */
class DesktopScNetEngine(
    private val models: DesktopModelManager,
    private val stemsCacheDir: File = File(DesktopPaths.aiCacheDir, "scnet_stems").apply { mkdirs() }
) {
    companion object {
        const val SAMPLE_RATE = 44_100
        const val N_FFT = 4096
        const val HOP_LEN = 1024
        const val HALF_FFT = N_FFT / 2
        const val FREQ_BINS = N_FFT / 2 + 1
        const val NORM_SCALE = 1.0f / 64.0f
        const val IDX_DRUMS = 0
        const val IDX_BASS = 1
        const val IDX_OTHER = 2
        const val IDX_VOCALS = 3
    }

    suspend fun separateClipTo4Stems(
        clipId: String,
        sourceFile: File,
        variant: ScNetModelVariant,
        keepOriginalAudio: Boolean,
        onProgress: (Float, String) -> Unit
    ): Result<StemSeparationData> = withContext(Dispatchers.IO) {
        if (!models.isScNetReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }

        // Protect 8 GB Zorin OS PCs from OOM before launching SCNet-Large
        val mem = SystemMemoryInspector.inspect()
        if (variant == ScNetModelVariant.SCNET_LARGE && mem.availableMb < 3_600L) {
            return@withContext Result.failure(
                IllegalStateException(
                    "RAM livre insuficiente (~${mem.availableMb} MB) para SCNet-Large (~3.3 GB necessários). " +
                        "Feche abas do navegador ou escolha 'SCNet Celular (45 MB)' (usa apenas ~560 MB)."
                )
            )
        }

        val stamp = System.currentTimeMillis()
        val stemFiles = arrayOf(
            File(stemsCacheDir, "${clipId}_${stamp}_drums.wav"),
            File(stemsCacheDir, "${clipId}_${stamp}_bass.wav"),
            File(stemsCacheDir, "${clipId}_${stamp}_other.wav"),
            File(stemsCacheDir, "${clipId}_${stamp}_vocals.wav")
        )
        val wavStreams = arrayOfNulls<BufferedOutputStream>(4)

        try {
            onProgress(0.05f, "Decodificando áudio estéreo 44.1 kHz...")
            val stereo = DesktopMediaEngine.extractAudioPcm(sourceFile, sampleRate = SAMPLE_RATE, channels = 2)
            val totalSamples = stereo.size / 2
            if (totalSamples <= 0) {
                return@withContext Result.failure(IllegalStateException("Este arquivo não possui áudio para separar."))
            }

            // Compute global mean & std for SCNet exact normalization
            var sum = 0.0
            var sumSq = 0.0
            for (v in stereo) {
                sum += v.toDouble()
                sumSq += v.toDouble() * v.toDouble()
            }
            val nAll = stereo.size.toDouble().coerceAtLeast(1.0)
            val mean = (sum / nAll).toFloat()
            val variance = (sumSq / nAll - (sum / nAll) * (sum / nAll)).coerceAtLeast(1e-10)
            val std = sqrt(variance).toFloat().coerceAtLeast(1e-5f)

            val chunkLen = variant.chunkSamples
            val step = variant.stepSamples
            val overlap = chunkLen - step
            val frames = variant.stftFrames
            val paddedSegSamples = variant.paddedSegmentSamples

            val starts = mutableListOf<Int>()
            var pos = 0
            while (pos < totalSamples) {
                starts.add(pos)
                if (pos + chunkLen >= totalSamples) break
                pos += step
            }

            val zeroHeader = ByteArray(44)
            for (s in 0 until 4) {
                wavStreams[s] = BufferedOutputStream(FileOutputStream(stemFiles[s]), 64 * 1024).apply {
                    write(zeroHeader)
                }
            }
            val writtenFramesPerStem = LongArray(4)

            val segL = FloatArray(chunkLen)
            val segR = FloatArray(chunkLen)
            val prevTailL = Array(4) { FloatArray(overlap) }
            val prevTailR = Array(4) { FloatArray(overlap) }
            var prevTailValidLen = 0
            val reusableMixSpec = FloatArray(4 * FREQ_BINS * frames)
            val reusableOutL = FloatArray(chunkLen)
            val reusableOutR = FloatArray(chunkLen)
            val pcmWriteBuf = ByteArray(65536)

            onProgress(0.12f, "Carregando ${variant.shortLabel} (modo econômico)...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(
                intraThreads = if (variant == ScNetModelVariant.SCNET_LARGE) 1 else 2,
                optLevel = OrtSession.SessionOptions.OptLevel.NO_OPT
            )
            val inputShape = longArrayOf(1L, 4L, FREQ_BINS.toLong(), frames.toLong())

            ortEnv.createSession(models.scNetFile(variant).absolutePath, opts).use { session ->
                val inputName = session.inputNames.firstOrNull() ?: "spec"
                starts.forEachIndexed { segIdx, startPos ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val frac = 0.14f + 0.82f * (segIdx.toFloat() / starts.size.coerceAtLeast(1).toFloat())
                    onProgress(frac, "Separando ${variant.shortLabel} — bloco ${segIdx + 1}/${starts.size}...")

                    val copyLen = min(chunkLen, totalSamples - startPos)
                    segL.fill(0f)
                    segR.fill(0f)
                    for (i in 0 until copyLen) {
                        val base = (startPos + i) * 2
                        segL[i] = (stereo[base] - mean) / std
                        segR[i] = (stereo[base + 1] - mean) / std
                    }

                    computeStereoStft4096(segL, segR, paddedSegSamples, frames, reusableMixSpec)

                    OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(reusableMixSpec), inputShape).use { inp ->
                        session.run(mapOf(inputName to inp)).use { result ->
                            val outFloatBuf = (result[0] as OnnxTensor).floatBuffer
                            val isLast = segIdx == starts.lastIndex
                            val emitCount = if (isLast) copyLen else min(step, copyLen)
                            val nextTailLen = if (isLast) 0 else (copyLen - emitCount).coerceAtMost(overlap)

                            for (src in 0 until 4) {
                                val chL = computeChannelIstft4096FromBuffer(
                                    outFloatBuf, src, 0, frames, paddedSegSamples,
                                    variant.isInterleavedReImOutput, copyLen,
                                    if (copyLen == chunkLen) reusableOutL else null
                                )
                                val chR = computeChannelIstft4096FromBuffer(
                                    outFloatBuf, src, 1, frames, paddedSegSamples,
                                    variant.isInterleavedReImOutput, copyLen,
                                    if (copyLen == chunkLen) reusableOutR else null
                                )
                                if (segIdx > 0 && prevTailValidLen > 0) {
                                    val ov = min(prevTailValidLen, copyLen)
                                    blendOverlapHeadInPlace(prevTailL[src], chL, ov)
                                    blendOverlapHeadInPlace(prevTailR[src], chR, ov)
                                }
                                writeStereoScaledPcm16(wavStreams[src]!!, chL, chR, emitCount, std, pcmWriteBuf)
                                writtenFramesPerStem[src] += emitCount.toLong()
                                if (nextTailLen > 0) {
                                    System.arraycopy(chL, emitCount, prevTailL[src], 0, nextTailLen)
                                    System.arraycopy(chR, emitCount, prevTailR[src], 0, nextTailLen)
                                }
                            }
                            prevTailValidLen = nextTailLen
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

            onProgress(1f, "4 faixas separadas com sucesso!")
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
        } catch (t: Throwable) {
            stemFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            Result.failure(IllegalStateException(t.message ?: "Erro ao separar 4 faixas com ${variant.shortLabel}."))
        } finally {
            for (s in 0 until 4) runCatching { wavStreams[s]?.close() }
        }
    }

    private fun computeStereoStft4096(
        leftSeg: FloatArray,
        rightSeg: FloatArray,
        paddedSegmentSamples: Int,
        frames: Int,
        tensor: FloatArray
    ) {
        val chStride = FREQ_BINS * frames
        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        val padL = buildReflectPaddedSegment(leftSeg, paddedSegmentSamples)
        val padR = buildReflectPaddedSegment(rightSeg, paddedSegmentSamples)

        for (t in 0 until frames) {
            val start = t * HOP_LEN
            for (i in 0 until N_FFT) { re[i] = padL[start + i]; im[i] = 0f }
            AudioDsp.fftRadix2(re, im, inverse = false)
            for (f in 0 until FREQ_BINS) {
                val idx = f * frames + t
                tensor[idx] = re[f] * NORM_SCALE
                tensor[chStride + idx] = im[f] * NORM_SCALE
            }

            for (i in 0 until N_FFT) { re[i] = padR[start + i]; im[i] = 0f }
            AudioDsp.fftRadix2(re, im, inverse = false)
            for (f in 0 until FREQ_BINS) {
                val idx = f * frames + t
                tensor[2 * chStride + idx] = re[f] * NORM_SCALE
                tensor[3 * chStride + idx] = im[f] * NORM_SCALE
            }
        }
    }

    private fun computeChannelIstft4096FromBuffer(
        specBuffer: FloatBuffer,
        stemIndex: Int,
        channelIndex: Int,
        frames: Int,
        paddedSegmentSamples: Int,
        isInterleavedReIm: Boolean,
        outputLength: Int,
        reuseOut: FloatArray?
    ): FloatArray {
        val paddedLen = paddedSegmentSamples + N_FFT
        val accum = FloatArray(paddedLen)
        val overlapCount = FloatArray(paddedLen)
        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        val invNormScale = 64.0f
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

    private fun blendOverlapHeadInPlace(prevTail: FloatArray, currentChunk: FloatArray, overlapLen: Int) {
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

    private fun writeStereoScaledPcm16(
        out: BufferedOutputStream,
        left: FloatArray,
        right: FloatArray,
        count: Int,
        scale: Float,
        scratchBuf: ByteArray
    ) {
        var pos = 0
        for (i in 0 until count) {
            if (pos + 4 > scratchBuf.size) {
                out.write(scratchBuf, 0, pos)
                pos = 0
            }
            val lInt = ((left[i] * scale).coerceIn(-1f, 1f) * 32767f).toInt()
            val rInt = ((right[i] * scale).coerceIn(-1f, 1f) * 32767f).toInt()
            scratchBuf[pos++] = (lInt and 0xFF).toByte()
            scratchBuf[pos++] = ((lInt ushr 8) and 0xFF).toByte()
            scratchBuf[pos++] = (rInt and 0xFF).toByte()
            scratchBuf[pos++] = ((rInt ushr 8) and 0xFF).toByte()
        }
        if (pos > 0) out.write(scratchBuf, 0, pos)
    }

    private fun patchWavHeader16BitStereo(file: File, totalFrames: Long, sampleRate: Int) {
        val dataSize = totalFrames * 4L
        val riffSize = 36L + dataSize
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray())
        hdr.putInt(riffSize.toInt())
        hdr.put("WAVE".toByteArray())
        hdr.put("fmt ".toByteArray())
        hdr.putInt(16)
        hdr.putShort(1)
        hdr.putShort(2)
        hdr.putInt(sampleRate)
        hdr.putInt(sampleRate * 4)
        hdr.putShort(4)
        hdr.putShort(16)
        hdr.put("data".toByteArray())
        hdr.putInt(dataSize.toInt())
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(hdr.array())
        }
    }
}

/**
 * 4. Whisper Tiny / Base INT8 ONNX Auto Captions engine on Desktop.
 */
class DesktopWhisperEngine(
    private val models: DesktopModelManager
) {
    suspend fun transcribeClip(
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        variant: WhisperModelVariant,
        language: CaptionLanguage,
        maxWordsPerCaption: Int,
        mapSourceToTimelineMs: (Long) -> Long = { it },
        onProgress: (Float, String) -> Unit
    ): Result<List<CaptionSegment>> = withContext(Dispatchers.Default) {
        if (!models.isWhisperReady(variant)) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo ${variant.shortLabel} primeiro."))
        }
        try {
            onProgress(0.05f, "Extraindo áudio do clipe (16 kHz)...")
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 200L)
            val pcm16k = DesktopMediaEngine.extractAudioPcm(sourceFile, safeStart, safeEnd, sampleRate = 16_000, channels = 1)
            if (pcm16k.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Este clipe não possui trilha de áudio para legendar."))
            }

            onProgress(0.14f, "Carregando vocabulário e ${variant.shortLabel}...")
            val tokenizer = WhisperBpeTokenizer.fromVocabFile(models.whisperVocabFile(variant))
            val ortEnv = OrtEnvironment.getEnvironment()
            val encOpts = DesktopOrtOptions.create(intraThreads = 2, optLevel = OrtSession.SessionOptions.OptLevel.NO_OPT)
            val decOpts = DesktopOrtOptions.create(intraThreads = 2, optLevel = OrtSession.SessionOptions.OptLevel.NO_OPT)

            val totalSamples = pcm16k.size
            val chunkLen = WhisperAudioMath.CHUNK_SAMPLES
            val numChunks = ((totalSamples + chunkLen - 1) / chunkLen).coerceAtLeast(1)
            val rawSegments = mutableListOf<CaptionSegment>()

            ortEnv.createSession(models.whisperEncoderFile(variant).absolutePath, encOpts).use { encSession ->
                ortEnv.createSession(models.whisperDecoderFile(variant).absolutePath, decOpts).use { decSession ->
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

                        val rms = WhisperAudioMath.computeRms(pcm16k, startSample, endSample)
                        if (rms < 0.0022f) {
                            onProgress(baseProg + chunkWeight, "Trecho ${cIdx + 1}/$numChunks sem fala (silêncio)...")
                            continue
                        }

                        onProgress(baseProg + chunkWeight * 0.12f, "Analisando áudio ${cIdx + 1}/$numChunks...")
                        val slice = FloatArray(sliceLen)
                        System.arraycopy(pcm16k, startSample, slice, 0, sliceLen)
                        val logMel = WhisperAudioMath.computeLogMelSpectrogram(slice)

                        onProgress(baseProg + chunkWeight * 0.30f, "Codificando fala ${cIdx + 1}/$numChunks...")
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

                        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(hiddenStateData), hiddenShape).use { hsTensor ->
                            val langTokenId = language.tokenId ?: detectLanguageToken(ortEnv, decSession, decLogitsName, hsTensor)
                            val prompt = listOf(WhisperAudioMath.TOKEN_SOT, langTokenId, WhisperAudioMath.TOKEN_TRANSCRIBE)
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
                                val nextToken = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(seqIds), longArrayOf(1L, seqIds.size.toLong())).use { ids ->
                                    decSession.run(
                                        mapOf("input_ids" to ids, "encoder_hidden_states" to hsTensor),
                                        setOf(decLogitsName)
                                    ).use { decOut ->
                                        val fb = (decOut[0] as OnnxTensor).floatBuffer
                                        val vocabSize = WhisperAudioMath.VOCAB_SIZE
                                        val lastLogits = FloatArray(vocabSize)
                                        fb.position((seqIds.size - 1) * vocabSize)
                                        fb.get(lastLogits, 0, vocabSize)
                                        WhisperAudioMath.pickNextWhisperToken(lastLogits, generated, chunkDurMs)
                                    }
                                }
                                generated.add(nextToken)
                                if (nextToken == WhisperAudioMath.TOKEN_EOT) break
                                if (hasRepetitionLoop(generated)) break
                            }

                            rawSegments.addAll(
                                WhisperAudioMath.parseTimestampedSegments(generated, tokenizer, chunkOffsetMs, chunkDurMs)
                            )
                        }
                    }
                }
            }

            val timelineSynced = rawSegments.mapNotNull { seg ->
                val outStart = mapSourceToTimelineMs(seg.startMs).coerceAtLeast(0L)
                val outEnd = mapSourceToTimelineMs(seg.endMs).coerceAtLeast(outStart + 300L)
                if (seg.text.isBlank()) null else CaptionSegment(outStart, outEnd, seg.text)
            }
            val finalCaptions = WhisperAudioMath.splitSegmentsByWordLimit(timelineSynced, maxWordsPerCaption)
            onProgress(1f, "Legendas prontas (${finalCaptions.size} blocos)!")
            Result.success(finalCaptions)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao gerar legendas com Whisper."))
        }
    }

    private fun detectLanguageToken(ortEnv: OrtEnvironment, decSession: OrtSession, logitsName: String, hsTensor: OnnxTensor): Int {
        val sot = longArrayOf(WhisperAudioMath.TOKEN_SOT.toLong())
        return OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(sot), longArrayOf(1L, 1L)).use { ids ->
            decSession.run(mapOf("input_ids" to ids, "encoder_hidden_states" to hsTensor), setOf(logitsName)).use { out ->
                val fb = (out[0] as OnnxTensor).floatBuffer
                val logits = FloatArray(WhisperAudioMath.VOCAB_SIZE)
                fb.get(logits)
                var bestId = CaptionLanguage.PORTUGUESE.tokenId!!
                var bestScore = Float.NEGATIVE_INFINITY
                for (id in WhisperAudioMath.TOKEN_LANG_FIRST..WhisperAudioMath.TOKEN_LANG_LAST) {
                    if (logits[id] > bestScore) { bestScore = logits[id]; bestId = id }
                }
                bestId
            }
        }
    }

    private fun hasRepetitionLoop(tokens: List<Int>): Boolean {
        val n = tokens.size
        if (n < 12) return false
        for (period in 1..6) {
            if (n >= period * 4) {
                var allMatch = true
                for (k in 0 until period) {
                    if (tokens[n - 1 - k] != tokens[n - 1 - period - k] ||
                        tokens[n - 1 - period - k] != tokens[n - 1 - 2 * period - k]
                    ) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) return true
            }
        }
        return false
    }
}

/**
 * 5. Silero VAD v5 ONNX Silence Detector + Spectral Flux Auto-Beat / BPM engine on Desktop.
 */
class DesktopSmartCutEngine(
    private val models: DesktopModelManager
) {
    suspend fun analyzeSilencesWithVad(
        targetId: String,
        sourceFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        threshold: Float,
        minSilenceMs: Long,
        paddingMs: Long,
        onProgress: (Float, String) -> Unit
    ): Result<SilenceAnalysisResult> = withContext(Dispatchers.Default) {
        if (!models.isSileroVadReady()) {
            return@withContext Result.failure(IllegalStateException("Baixe o modelo Silero VAD v5 (2,2 MB) primeiro."))
        }
        try {
            onProgress(0.08f, "Extraindo áudio do clipe (16 kHz)...")
            val safeStart = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
            val safeEnd = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeStart + 200L)
            val totalDurMs = safeEnd - safeStart
            val pcm16k = DesktopMediaEngine.extractAudioPcm(sourceFile, safeStart, safeEnd, sampleRate = 16_000, channels = 1)
            if (pcm16k.size < SmartCutAudioMath.VAD_CHUNK_SAMPLES) {
                return@withContext Result.failure(IllegalStateException("Clipe sem áudio suficiente para detectar silêncios."))
            }

            onProgress(0.22f, "Carregando Silero VAD v5 ONNX...")
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = DesktopOrtOptions.create(intraThreads = 2, optLevel = OrtSession.SessionOptions.OptLevel.NO_OPT)
            val numSteps = pcm16k.size / SmartCutAudioMath.VAD_CHUNK_SAMPLES
            val probs = FloatArray(numSteps)

            ortEnv.createSession(models.sileroVadFile().absolutePath, opts).use { session ->
                var stateData = FloatArray(2 * 1 * 128)
                val contextBuf = FloatArray(SmartCutAudioMath.VAD_CONTEXT_SAMPLES)
                val inputWindow = FloatArray(SmartCutAudioMath.VAD_CONTEXT_SAMPLES + SmartCutAudioMath.VAD_CHUNK_SAMPLES)
                val srTensor = OnnxTensor.createTensor(
                    ortEnv,
                    LongBuffer.wrap(longArrayOf(SmartCutAudioMath.VAD_SAMPLE_RATE.toLong())),
                    longArrayOf()
                )
                srTensor.use { sr ->
                    val reportEvery = max(1, numSteps / 25)
                    for (step in 0 until numSteps) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val sampleOffset = step * SmartCutAudioMath.VAD_CHUNK_SAMPLES
                        System.arraycopy(contextBuf, 0, inputWindow, 0, SmartCutAudioMath.VAD_CONTEXT_SAMPLES)
                        System.arraycopy(pcm16k, sampleOffset, inputWindow, SmartCutAudioMath.VAD_CONTEXT_SAMPLES, SmartCutAudioMath.VAD_CHUNK_SAMPLES)
                        System.arraycopy(
                            pcm16k,
                            sampleOffset + SmartCutAudioMath.VAD_CHUNK_SAMPLES - SmartCutAudioMath.VAD_CONTEXT_SAMPLES,
                            contextBuf, 0, SmartCutAudioMath.VAD_CONTEXT_SAMPLES
                        )
                        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(inputWindow), longArrayOf(1L, inputWindow.size.toLong())).use { inp ->
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(stateData), longArrayOf(2L, 1L, 128L)).use { st ->
                                session.run(mapOf("input" to inp, "state" to st, "sr" to sr)).use { out ->
                                    probs[step] = (out[0] as OnnxTensor).floatBuffer.get(0)
                                    val fb = (out[1] as OnnxTensor).floatBuffer
                                    val next = FloatArray(fb.remaining())
                                    fb.get(next)
                                    stateData = next
                                }
                            }
                        }
                        if (step % reportEvery == 0 || step == numSteps - 1) {
                            val p = 0.25f + 0.70f * ((step + 1).toFloat() / numSteps.toFloat())
                            val secNow = (step * SmartCutAudioMath.VAD_FRAME_STEP_MS) / 1000f
                            onProgress(p, "Silero VAD analisando fala (${String.format(java.util.Locale.US, "%.1fs", secNow)})...")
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
            onProgress(1f, "Análise de silêncios concluída!")
            Result.success(result)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao detectar silêncios com Silero VAD."))
        }
    }

    suspend fun analyzeBeats(
        targetId: String,
        sourceFile: File,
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
            val pcm16k = DesktopMediaEngine.extractAudioPcm(sourceFile, safeStart, safeEnd, sampleRate = 16_000, channels = 1)
            if (pcm16k.size < 2048) {
                return@withContext Result.failure(IllegalStateException("Clipe sem áudio suficiente para detectar batidas."))
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            onProgress(0.55f, "Analisando ritmo, BPM e ataques espectrais...")
            val detected = SmartCutAudioMath.detectBeatsFromPcm16k(pcm16k, density)
            val timelineBeats = detected.beatOffsetsMs
                .map { srcOff -> (clipStartMs + mapSourceToTimelineMs(srcOff)).coerceAtLeast(0L) }
                .distinct()
                .sorted()
            onProgress(1f, "${timelineBeats.size} batidas encontradas (${detected.estimatedBpm} BPM)!")
            Result.success(BeatAnalysisResult(targetId, detected.estimatedBpm, timelineBeats))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Erro ao detectar batidas musicais."))
        }
    }
}
