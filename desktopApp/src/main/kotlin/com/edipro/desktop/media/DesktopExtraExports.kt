package com.edipro.desktop.media

import com.edipro.videoeditor.model.AudioExportFormat
import com.edipro.videoeditor.model.ExportOptionsMath
import com.edipro.videoeditor.model.ExportTimeRange
import com.edipro.videoeditor.model.GifExportPlan
import com.edipro.videoeditor.model.ProjectState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.BufferedOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Exports that reuse the MP4 compositor: animated GIF, audio-only (MP3/WAV) and a PNG still of the
 * frame under the playhead. Every frame goes through [DesktopVideoExportEngine.renderCompositeFrame],
 * so effects, LUTs, overlays and transitions look exactly like the preview and the MP4.
 */
class DesktopExtraExportEngine(
    private val engine: DesktopVideoExportEngine = DesktopVideoExportEngine()
) {

    /** Frame at [timeMs] at the project's export resolution (the size an MP4 frame would have). */
    fun renderFrameAtExportResolution(state: ProjectState, timeMs: Long): BufferedImage {
        val (w, h) = engine.computeExportDimensions(state)
        val canvas = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val cache = FrameImageCache()
        engine.renderCompositeFrame(
            canvas = canvas,
            state = state,
            timeMs = timeMs.coerceIn(0L, state.totalDurationMs().coerceAtLeast(0L)),
            loadImage = cache::load,
            compareOriginalEnhance = false,
            drawCheckerboardForTransparent = false
        )
        return canvas
    }

    suspend fun saveFramePng(state: ProjectState, timeMs: Long, targetPng: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val argb = renderFrameAtExportResolution(state, timeMs)
            // The export canvas is opaque; dropping alpha keeps the PNG smaller and viewer-friendly.
            val rgb = BufferedImage(argb.width, argb.height, BufferedImage.TYPE_INT_RGB)
            val g = rgb.createGraphics()
            try {
                g.color = Color.BLACK
                g.fillRect(0, 0, rgb.width, rgb.height)
                g.drawImage(argb, 0, 0, null)
            } finally {
                g.dispose()
            }
            targetPng.parentFile?.mkdirs()
            if (!ImageIO.write(rgb, "png", targetPng) || !targetPng.exists()) {
                throw IllegalStateException("Não foi possível gravar o PNG em ${targetPng.absolutePath}")
            }
            targetPng
        }
    }

    /**
     * Animated GIF in three ffmpeg steps: render once into a lossless FFV1 temp file, build a
     * 256-color palette from the whole clip, then map every frame onto it. Rendering only once
     * matters because video frames are decoded through ffmpeg one by one.
     */
    suspend fun exportGif(
        state: ProjectState,
        outputGif: File,
        range: ExportTimeRange?,
        widthPx: Int,
        fps: Int,
        onProgress: (Float, String) -> Unit
    ): Result<GifExportPlan> = withContext(Dispatchers.Default) {
        if (!DesktopMediaEngine.isFfmpegAvailable) {
            return@withContext Result.failure(IllegalStateException("FFmpeg não encontrado no sistema. Instale com: sudo apt install ffmpeg"))
        }
        val total = state.totalDurationMs()
        val span = ExportOptionsMath.clampRange(range, total)
        if (total < ExportOptionsMath.MIN_RANGE_MS || span.durationMs < ExportOptionsMath.MIN_RANGE_MS) {
            return@withContext Result.failure(IllegalStateException("Não há conteúdo suficiente no trecho escolhido para criar o GIF."))
        }
        val plan = ExportOptionsMath.planGif(span, state.aspectRatio.widthRatio, state.aspectRatio.heightRatio, widthPx, fps)
        val workDir = outputGif.absoluteFile.parentFile ?: File(System.getProperty("java.io.tmpdir"))
        val tag = UUID.randomUUID().toString().take(8)
        val tempVideo = File(workDir, ".edipro_gif_$tag.mkv")
        val tempPalette = File(workDir, ".edipro_gif_pal_$tag.png")

        try {
            workDir.mkdirs()
            onProgress(0.02f, "Preparando GIF ${plan.width}×${plan.height} @ ${plan.fps} fps...")
            val stage1 = listOf(
                "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                "-f", "rawvideo", "-pix_fmt", "rgb24",
                "-s", "${plan.width}x${plan.height}",
                "-r", plan.fps.toString(),
                "-i", "pipe:0",
                "-c:v", "ffv1", "-pix_fmt", "bgr0",
                tempVideo.absolutePath
            )
            pipeFrames(stage1, state, plan.width, plan.height, plan.startMs, plan.fps, plan.frameCount) { done ->
                onProgress(0.02f + 0.78f * done, "Renderizando GIF: quadro ${(done * plan.frameCount).roundToInt()}/${plan.frameCount}...")
            }

            onProgress(0.82f, "Gerando paleta de cores...")
            runFfmpeg(
                listOf(
                    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                    "-i", tempVideo.absolutePath,
                    "-vf", "palettegen=max_colors=256:reserve_transparent=0:stats_mode=full",
                    tempPalette.absolutePath
                )
            )

            onProgress(0.90f, "Aplicando paleta e gravando o GIF...")
            runFfmpeg(
                listOf(
                    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                    "-i", tempVideo.absolutePath,
                    "-i", tempPalette.absolutePath,
                    "-lavfi", "paletteuse=dither=sierra2_4a:diff_mode=rectangle",
                    "-loop", "0",
                    outputGif.absolutePath
                )
            )
            if (!outputGif.exists() || outputGif.length() < 64L) {
                throw IllegalStateException("O FFmpeg não gerou o arquivo GIF.")
            }
            onProgress(1f, "GIF salvo em ${outputGif.absolutePath}")
            Result.success(plan)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            outputGif.delete()
            throw ce
        } catch (t: Throwable) {
            outputGif.delete()
            Result.failure(IllegalStateException(t.message ?: "Erro ao exportar GIF."))
        } finally {
            tempVideo.delete()
            tempPalette.delete()
        }
    }

    /** Audio only, from the same 48 kHz stereo mix the MP4 export muxes. */
    suspend fun exportAudio(
        state: ProjectState,
        output: File,
        range: ExportTimeRange?,
        format: AudioExportFormat,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.Default) {
        val total = state.totalDurationMs()
        val span = ExportOptionsMath.clampRange(range, total)
        if (total < ExportOptionsMath.MIN_RANGE_MS || span.durationMs < ExportOptionsMath.MIN_RANGE_MS) {
            return@withContext Result.failure(IllegalStateException("Não há conteúdo suficiente no trecho escolhido para exportar o áudio."))
        }
        if (format == AudioExportFormat.MP3 && !DesktopMediaEngine.isFfmpegAvailable) {
            return@withContext Result.failure(IllegalStateException("FFmpeg não encontrado no sistema. Instale com: sudo apt install ffmpeg"))
        }
        val workDir = output.absoluteFile.parentFile ?: File(System.getProperty("java.io.tmpdir"))
        val tempWav = File(workDir, ".edipro_audio_${UUID.randomUUID().toString().take(8)}.wav")
        try {
            workDir.mkdirs()
            onProgress(0.03f, "Mixando áudio multi-faixa (48 kHz)...")
            val pcm = DesktopMediaEngine.mixProjectAudio48kStereo(state, span.startMs, span.endMs) { p ->
                onProgress(0.03f + p * 0.77f, "Mixando áudio (${(p * 100).roundToInt()}%)...")
            }
            currentCoroutineContext().ensureActive()
            when (format) {
                AudioExportFormat.WAV -> {
                    onProgress(0.88f, "Gravando WAV...")
                    DesktopMediaEngine.writeStereoWav48k(pcm, tempWav)
                    if (output.exists()) output.delete()
                    if (!tempWav.renameTo(output)) {
                        tempWav.copyTo(output, overwrite = true)
                    }
                }
                AudioExportFormat.MP3 -> {
                    DesktopMediaEngine.writeStereoWav48k(pcm, tempWav)
                    onProgress(0.86f, "Codificando MP3 320 kbps...")
                    runFfmpeg(
                        listOf(
                            "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                            "-i", tempWav.absolutePath,
                            "-c:a", "libmp3lame", "-b:a", "320k", "-ar", "48000",
                            "-id3v2_version", "3",
                            "-metadata", "title=${state.projectName}",
                            output.absolutePath
                        )
                    )
                }
            }
            if (!output.exists() || output.length() < 44L) {
                throw IllegalStateException("O arquivo de áudio não foi gerado.")
            }
            onProgress(1f, "Áudio salvo em ${output.absolutePath}")
            Result.success(output)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            output.delete()
            throw ce
        } catch (t: Throwable) {
            output.delete()
            Result.failure(IllegalStateException(t.message ?: "Erro ao exportar o áudio."))
        } finally {
            tempWav.delete()
        }
    }

    /** Renders [frameCount] frames from [startMs] and streams them as rgb24 into ffmpeg's stdin. */
    private suspend fun pipeFrames(
        cmd: List<String>,
        state: ProjectState,
        w: Int,
        h: Int,
        startMs: Long,
        fps: Int,
        frameCount: Int,
        onFrame: (Float) -> Unit
    ) {
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val errBuf = StringBuffer()
        val errReader = Thread {
            runCatching { proc.inputStream.bufferedReader().forEachLine { errBuf.append(it).append('\n') } }
        }.apply { isDaemon = true; start() }
        val cache = FrameImageCache()
        val canvas = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val argb = IntArray(w * h)
        val rgb24 = ByteArray(w * h * 3)
        var pipeError: java.io.IOException? = null
        try {
            try {
                BufferedOutputStream(proc.outputStream, 256 * 1024).use { pipe ->
                    for (i in 0 until frameCount) {
                        currentCoroutineContext().ensureActive()
                        engine.renderCompositeFrame(
                            canvas = canvas,
                            state = state,
                            timeMs = startMs + (i * 1000L) / fps,
                            loadImage = cache::load,
                            compareOriginalEnhance = false,
                            drawCheckerboardForTransparent = false
                        )
                        canvas.getRGB(0, 0, w, h, argb, 0, w)
                        argbToRgb24(argb, rgb24)
                        pipe.write(rgb24)
                        if (i % max(1, fps / 3) == 0 || i == frameCount - 1) onFrame((i + 1).toFloat() / frameCount)
                    }
                    pipe.flush()
                }
            } catch (io: java.io.IOException) {
                // Broken pipe: ffmpeg quit early; its own message below is the useful one.
                pipeError = io
                if (!proc.waitFor(3, TimeUnit.SECONDS)) throw io
            }
            val exit = proc.waitFor()
            errReader.join(1500L)
            if (exit != 0) throw IllegalStateException("FFmpeg falhou (código $exit): ${errBuf.toString().take(300)}")
            pipeError?.let { throw it }
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    /** Runs a short ffmpeg step, killing it if the export coroutine is cancelled meanwhile. */
    private suspend fun runFfmpeg(cmd: List<String>) {
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val errBuf = StringBuffer()
        val errReader = Thread {
            runCatching { proc.inputStream.bufferedReader().forEachLine { errBuf.append(it).append('\n') } }
        }.apply { isDaemon = true; start() }
        try {
            while (!proc.waitFor(100L, TimeUnit.MILLISECONDS)) {
                currentCoroutineContext().ensureActive()
            }
            errReader.join(1500L)
            if (proc.exitValue() != 0) {
                throw IllegalStateException("FFmpeg falhou (código ${proc.exitValue()}): ${errBuf.toString().take(300)}")
            }
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    private fun argbToRgb24(argb: IntArray, out: ByteArray) {
        var o = 0
        for (px in argb) {
            out[o++] = ((px ushr 16) and 0xFF).toByte()
            out[o++] = ((px ushr 8) and 0xFF).toByte()
            out[o++] = (px and 0xFF).toByte()
        }
    }

    /** Small LRU so photo clips and image layers are decoded once per export, not once per frame. */
    private class FrameImageCache(private val capacity: Int = 24) {
        private val map = LinkedHashMap<String, BufferedImage>(capacity, 0.75f, true)

        fun load(pathOrUri: String): BufferedImage? {
            map[pathOrUri]?.let { return it }
            val f = DesktopMediaEngine.resolveLocalFile(pathOrUri)
            if (!f.exists()) return null
            val img = runCatching { ImageIO.read(f) }.getOrNull()?.let { DesktopMediaEngine.toArgb(it) } ?: return null
            if (map.size >= capacity) map.remove(map.keys.first())
            map[pathOrUri] = img
            return img
        }
    }
}
