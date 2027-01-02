package com.edipro.desktop.media

import com.edipro.videoeditor.ai.AudioDsp
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.StemKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import com.edipro.videoeditor.model.LogProfile
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.ReversePlaybackMath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MediaProbeResult(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val fps: Float,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    /** Camera encoding detected from ffprobe color tags / QuickTime metadata. */
    val colorProfile: LogProfile = LogProfile.REC709
)

/**
 * FFmpeg + FFprobe + Java Sound desktop media engine tailored for Zorin OS Linux
 * (with automatic Intel Quick Sync VA-API detection & safe fallback to software libx264).
 */
object DesktopMediaEngine {

    val isFfmpegAvailable: Boolean by lazy {
        runCatching {
            ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start().waitFor() == 0
        }.getOrDefault(false)
    }

    /**
     * Probes `/dev/dri/renderD128` + `h264_vaapi` with a tiny 0.1s null encode so we only use
     * Intel Quick Sync VA-API when the driver on this Zorin OS PC is 100% functional.
     */
    val isIntelVaapiFunctional: Boolean by lazy {
        if (!isFfmpegAvailable) return@lazy false
        val renderNode = File("/dev/dri/renderD128")
        if (!renderNode.exists()) return@lazy false
        runCatching {
            val proc = ProcessBuilder(
                "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                "-vaapi_device", "/dev/dri/renderD128",
                "-f", "lavfi", "-i", "color=c=black:s=128x128:d=0.1",
                // The export's own filter chain, so a driver that cannot take it falls back to x264.
                "-vf", "$RGB_TO_BT709_YUV,format=nv12,hwupload",
                "-c:v", "h264_vaapi", "-f", "null", "-"
            ).redirectErrorStream(true).start()
            proc.inputStream.readBytes()
            proc.waitFor() == 0
        }.getOrDefault(false)
    }

    fun resolveLocalFile(uriOrPath: String): File {
        val cleaned = uriOrPath.removePrefix("file://")
        return File(cleaned)
    }

    fun probeMedia(file: File): MediaProbeResult {
        if (!file.exists()) return MediaProbeResult(4_000L, 1080, 1920, 30f, false, false)

        // Check image directly via ImageIO first
        val ext = file.extension.lowercase()
        if (ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")) {
            val img = runCatching { ImageIO.read(file) }.getOrNull()
            return MediaProbeResult(
                durationMs = 4_000L,
                width = img?.width ?: 1080,
                height = img?.height ?: 1080,
                fps = 30f,
                hasVideo = true,
                hasAudio = false
            )
        }

        if (!isFfmpegAvailable) {
            return MediaProbeResult(5_000L, 1280, 720, 30f, true, true)
        }

        return runCatching {
            val proc = ProcessBuilder(
                "ffprobe", "-v", "quiet",
                "-print_format", "json",
                "-show_format", "-show_streams",
                file.absolutePath
            ).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            val root = Json.parseToJsonElement(out).jsonObject
            val fmt = root["format"] as? JsonObject
            val formatDurSec = (fmt?.get("duration") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0

            var hasVideo = false
            var hasAudio = false
            var width = 0
            var height = 0
            var fps = 30f
            var streamDurSec = 0.0
            var videoStream: JsonObject? = null

            val streams = root["streams"] as? JsonArray
            if (streams != null) {
                for (el in streams) {
                    val s = el as? JsonObject ?: continue
                    val type = (s["codec_type"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val sDur = (s["duration"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
                    if (sDur > streamDurSec) streamDurSec = sDur
                    if (type == "video" && !hasVideo) {
                        val disp = s["disposition"] as? JsonObject
                        val attachedPic = (disp?.get("attached_pic") as? JsonPrimitive)?.intOrNull ?: 0
                        if (attachedPic == 0) {
                            hasVideo = true
                            videoStream = s
                            width = (s["width"] as? JsonPrimitive)?.intOrNull ?: 1280
                            height = (s["height"] as? JsonPrimitive)?.intOrNull ?: 720
                            val rRate = (s["avg_frame_rate"] as? JsonPrimitive)?.contentOrNull
                                ?: (s["r_frame_rate"] as? JsonPrimitive)?.contentOrNull
                            fps = parseFrameRate(rRate)
                        }
                    } else if (type == "audio") {
                        hasAudio = true
                    }
                }
            }

            val durSec = if (formatDurSec > 0.05) formatDurSec else streamDurSec
            val durMs = (durSec * 1000.0).toLong().coerceAtLeast(500L)
            MediaProbeResult(
                durationMs = durMs,
                width = if (width > 0) width else 1280,
                height = if (height > 0) height else 720,
                fps = fps.coerceIn(10f, 120f),
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                colorProfile = videoStream?.let { detectColorProfile(it, fmt) } ?: LogProfile.REC709
            )
        }.getOrElse {
            MediaProbeResult(5_000L, 1280, 720, 30f, true, true)
        }
    }

    /**
     * Guesses the camera encoding of a video stream:
     *  - any tag mentioning Apple Log / S-Log3 / "log" profile wins;
     *  - ARIB STD-B67 transfer = HLG (default HDR recording of iPhone 12+);
     *  - Apple-made ProRes/HEVC in BT.2020 primaries with no HDR transfer = Apple Log
     *    (iPhone 15 Pro+ writes Apple Log without a standard transfer tag).
     */
    fun detectColorProfile(stream: JsonObject, format: JsonObject?): LogProfile {
        fun prim(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
        val transfer = prim(stream, "color_transfer")
        val primaries = prim(stream, "color_primaries")
        val codec = prim(stream, "codec_name")
        val tagText = buildString {
            (stream["tags"] as? JsonObject)?.forEach { (k, v) -> append(k).append('=').append(v.toString()).append(' ') }
            (format?.get("tags") as? JsonObject)?.forEach { (k, v) -> append(k).append('=').append(v.toString()).append(' ') }
            (stream["side_data_list"] as? JsonArray)?.forEach { append(it.toString()).append(' ') }
        }.lowercase()
        return detectColorProfileFromTags(transfer, primaries, codec, tagText)
    }

    fun detectColorProfileFromTags(transfer: String, primaries: String, codec: String, tagText: String): LogProfile {
        val compact = tagText.replace(" ", "").replace("_", "").replace("-", "")
        return when {
            "applelog" in compact -> LogProfile.APPLE_LOG
            "slog3" in compact -> LogProfile.SLOG3
            transfer == "arib-std-b67" -> LogProfile.HLG
            transfer == "smpte2084" -> LogProfile.REC709
            primaries == "bt2020" && "apple" in tagText &&
                (codec.startsWith("prores") || transfer.isBlank() || transfer == "unknown" || transfer == "bt709") ->
                LogProfile.APPLE_LOG
            else -> LogProfile.REC709
        }
    }

    private fun parseFrameRate(raw: String?): Float {
        if (raw.isNullOrBlank()) return 30f
        val parts = raw.split("/")
        if (parts.size == 2) {
            val num = parts[0].toDoubleOrNull() ?: return 30f
            val den = parts[1].toDoubleOrNull() ?: return 30f
            if (den > 0.0 && num > 0.0) return (num / den).toFloat().coerceIn(10f, 120f)
        }
        return raw.toFloatOrNull()?.coerceIn(10f, 120f) ?: 30f
    }

    /**
     * Decodes audio from [file] within [trimStartMs]..[trimEndMs] directly into float32 PCM (`-1.0..1.0`)
     * at [sampleRate] Hz with [channels] interleaved channels via FFmpeg.
     */
    suspend fun extractAudioPcm(
        file: File,
        trimStartMs: Long = 0L,
        trimEndMs: Long = -1L,
        sampleRate: Int = 16_000,
        channels: Int = 1
    ): FloatArray = withContext(Dispatchers.IO) {
        if (!file.exists() || !isFfmpegAvailable) return@withContext FloatArray(0)
        val cmd = mutableListOf("ffmpeg", "-hide_banner", "-loglevel", "error")
        if (trimStartMs > 0L) {
            cmd.addAll(listOf("-ss", String.format(java.util.Locale.US, "%.3f", trimStartMs / 1000.0)))
        }
        cmd.addAll(listOf("-i", file.absolutePath))
        if (trimEndMs > trimStartMs && trimEndMs > 0L) {
            val durSec = (trimEndMs - trimStartMs) / 1000.0
            cmd.addAll(listOf("-t", String.format(java.util.Locale.US, "%.3f", durSec)))
        }
        cmd.addAll(
            listOf(
                "-vn",
                "-ac", channels.coerceIn(1, 2).toString(),
                "-ar", sampleRate.toString(),
                "-f", "f32le",
                "pipe:1"
            )
        )

        val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
        try {
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            proc.inputStream.use { ins ->
                while (true) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val read = ins.read(buf)
                    if (read < 0) break
                    baos.write(buf, 0, read)
                }
            }
            proc.waitFor()
            val raw = baos.toByteArray()
            val count = raw.size / 4
            if (count <= 0) return@withContext FloatArray(0)
            val fb = ByteBuffer.wrap(raw, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val out = FloatArray(count)
            fb.get(out)
            out
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    suspend fun extractWaveformPeaks(file: File, barCount: Int = 72): List<Float> {
        val pcm = extractAudioPcm(file, sampleRate = 8_000, channels = 1)
        if (pcm.isEmpty()) return List(barCount) { 0.15f }
        val step = (pcm.size / barCount).coerceAtLeast(1)
        val peaks = FloatArray(barCount)
        var maxPeak = 1e-4f
        for (i in 0 until barCount) {
            val s = i * step
            val e = min(pcm.size, s + step)
            var sumSq = 0.0
            for (k in s until e) {
                val v = pcm[k].toDouble()
                sumSq += v * v
            }
            val rms = if (e > s) sqrt(sumSq / (e - s).toDouble()).toFloat() else 0f
            peaks[i] = rms
            if (rms > maxPeak) maxPeak = rms
        }
        return peaks.map { (it / maxPeak).coerceIn(0.08f, 1.0f) }
    }

    /**
     * Decodes a single video frame at [timeMs] (or loads an image file) downscaled to fit [maxDim]
     * while preserving aspect ratio. Returns an `TYPE_INT_ARGB` [BufferedImage].
     */
    fun extractVideoFrame(file: File, timeMs: Long, maxDim: Int = 540): BufferedImage? {
        if (!file.exists()) return null
        val ext = file.extension.lowercase()
        if (ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")) {
            val img = runCatching { ImageIO.read(file) }.getOrNull() ?: return null
            return downscaleToArgb(img, maxDim)
        }
        if (!isFfmpegAvailable) return null

        val secStr = String.format(java.util.Locale.US, "%.3f", timeMs.coerceAtLeast(0L) / 1000.0)
        val scaleFilter = "scale='if(gte(iw,ih),min($maxDim,iw),-2)':'if(gte(iw,ih),-2,min($maxDim,ih))'"
        val cmd = listOf(
            "ffmpeg", "-hide_banner", "-loglevel", "error",
            "-ss", secStr,
            "-i", file.absolutePath,
            "-frames:v", "1",
            "-vf", scaleFilter,
            "-f", "image2pipe",
            "-vcodec", "png",
            "pipe:1"
        )
        return runCatching {
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val bytes = proc.inputStream.readBytes()
            proc.waitFor()
            if (bytes.isEmpty()) return null
            val raw = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
            toArgb(raw)
        }.getOrNull()
    }

    suspend fun extractThumbnails(
        file: File,
        durationMs: Long,
        count: Int,
        outDir: File
    ): List<String> = withContext(Dispatchers.IO) {
        outDir.mkdirs()
        val ext = file.extension.lowercase()
        if (ext in setOf("jpg", "jpeg", "png", "webp", "bmp")) {
            val img = extractVideoFrame(file, 0L, maxDim = 240) ?: return@withContext emptyList()
            val out = File(outDir, "thumb_0.jpg")
            saveJpeg(img, out)
            return@withContext listOf(out.absolutePath)
        }
        val safeCount = count.coerceIn(1, 8)
        val paths = mutableListOf<String>()
        for (i in 0 until safeCount) {
            val tMs = if (safeCount == 1) 0L else (durationMs * i) / safeCount
            val frame = extractVideoFrame(file, tMs, maxDim = 200) ?: continue
            val out = File(outDir, "thumb_$i.jpg")
            saveJpeg(frame, out)
            paths.add(out.absolutePath)
        }
        paths
    }

    fun toArgb(src: BufferedImage): BufferedImage {
        if (src.type == BufferedImage.TYPE_INT_ARGB) return src
        val dst = BufferedImage(src.width.coerceAtLeast(1), src.height.coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
        val g = dst.createGraphics()
        g.drawImage(src, 0, 0, null)
        g.dispose()
        return dst
    }

    fun downscaleToArgb(src: BufferedImage, maxDim: Int): BufferedImage {
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val longest = max(w, h)
        if (longest <= maxDim) return toArgb(src)
        val ratio = maxDim.toFloat() / longest.toFloat()
        val nw = (w * ratio).roundToInt().coerceAtLeast(16)
        val nh = (h * ratio).roundToInt().coerceAtLeast(16)
        val dst = BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB)
        val g = dst.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, nw, nh, null)
        g.dispose()
        return dst
    }

    fun saveJpeg(img: BufferedImage, target: File) {
        val rgb = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        g.color = Color.BLACK
        g.fillRect(0, 0, rgb.width, rgb.height)
        g.drawImage(img, 0, 0, null)
        g.dispose()
        ImageIO.write(rgb, "jpg", target)
    }

    fun savePng(img: BufferedImage, target: File) {
        ImageIO.write(img, "png", target)
    }

    /**
     * Mixes the complete timeline audio (Main Track + Audio Track + Overlay Videos + 3-level Volume
     * Keyframes + SCNet 4 Stems + Enhanced Voice / Voice FX) into a 48 kHz stereo float array
     * `[left, right, left, right, ...]` ready for WAV export or Java Sound preview playback.
     */
    suspend fun mixProjectAudio48kStereo(
        state: ProjectState,
        startTimelineMs: Long = 0L,
        endTimelineMs: Long = state.totalDurationMs().coerceAtLeast(500L),
        onProgress: (Float) -> Unit = {}
    ): FloatArray = withContext(Dispatchers.Default) {
        val sr = 48_000
        val safeStart = startTimelineMs.coerceAtLeast(0L)
        val safeEnd = endTimelineMs.coerceAtLeast(safeStart + 100L)
        val totalDurMs = safeEnd - safeStart
        val totalFrames = ((totalDurMs * sr) / 1000L).toInt().coerceAtLeast(1)
        val mixL = FloatArray(totalFrames)
        val mixR = FloatArray(totalFrames)

        suspend fun addAudioSource(
            file: File,
            clipStartTimelineMs: Long,
            trimStartMs: Long,
            trimEndMs: Long,
            outputDurationMs: Long,
            reversed: Boolean = false,
            fadeInMs: Long = 0L,
            fadeOutMs: Long = 0L,
            gainAtLocalAndProject: (localMs: Long, projMs: Long) -> Float
        ) {
            if (!file.exists()) return
            val clipEndTimelineMs = clipStartTimelineMs + outputDurationMs
            if (clipEndTimelineMs <= safeStart || clipStartTimelineMs >= safeEnd) return

            val pcm = extractAudioPcm(file, trimStartMs, trimEndMs, sampleRate = sr, channels = 2)
            if (pcm.size < 2) return
            if (reversed) ReversePlaybackMath.reverseInterleavedFrames(pcm, 2)
            val srcFrames = pcm.size / 2
            val outFramesCount = ((outputDurationMs * sr) / 1000L).toInt().coerceAtLeast(1)
            val rateRatio = srcFrames.toDouble() / outFramesCount.toDouble()
            val (fadeIn, fadeOut) = ClipFadeMath.effectiveFades(outputDurationMs, fadeInMs, fadeOutMs)
            val fadeInFrames = ((fadeIn * sr) / 1000L).toInt()
            val fadeOutFrames = ((fadeOut * sr) / 1000L).toInt()
            val fadeOutStart = outFramesCount - fadeOutFrames

            val dstStartFrame = (((clipStartTimelineMs - safeStart) * sr) / 1000L).toInt()
            val fStart = max(0, -dstStartFrame)
            val fEnd = min(outFramesCount, totalFrames - dstStartFrame)
            if (fEnd <= fStart) return

            // Evaluate volume gain every 128 samples (~2.6 ms) for ultra-fast smooth automation
            var gain = 1f
            for (f in fStart until fEnd) {
                if ((f and 127) == 0) {
                    val localMs = (f.toLong() * 1000L) / sr
                    val projMs = clipStartTimelineMs + localMs
                    gain = gainAtLocalAndProject(localMs, projMs).coerceIn(0f, 3f)
                }
                if (gain <= 0.0005f) continue
                // Fades are evaluated per sample (only inside the ramps) so short fades stay click-free.
                val g = if (f < fadeInFrames || f >= fadeOutStart) {
                    gain * ClipFadeMath.equalPowerGain(
                        ClipFadeMath.envelope(f.toDouble(), outFramesCount.toDouble(), fadeInFrames.toDouble(), fadeOutFrames.toDouble())
                    )
                } else gain
                val srcPos = (f * rateRatio).toInt().coerceIn(0, srcFrames - 1)
                val dstIdx = dstStartFrame + f
                mixL[dstIdx] += pcm[srcPos * 2] * g
                mixR[dstIdx] += pcm[srcPos * 2 + 1] * g
            }
        }

        // 1. Main Track video clips
        var mainCursor = 0L
        for (clip in state.mainClips) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val dur = state.effectiveDurationMs(clip, mainCursor)
            if (clip.kind == MediaKind.VIDEO) {
                val replaceWithStems = clip.stems != null && !clip.stems!!.keepOriginalAudio
                if (!replaceWithStems) {
                    val customPath = clip.voiceEffectAudioPath?.takeIf { File(it).exists() }
                        ?: clip.enhancedAudioPath?.takeIf { File(it).exists() }
                    val file = customPath?.let(::File) ?: resolveLocalFile(clip.uriString)
                    val trimS = if (customPath != null) 0L else clip.trimStartMs
                    val trimE = if (customPath != null) clip.rawTrimDurationMs else clip.trimEndMs
                    addAudioSource(
                        file, mainCursor, trimS, trimE, dur,
                        reversed = clip.reversed, fadeInMs = clip.audioFadeInMs, fadeOutMs = clip.audioFadeOutMs
                    ) { localMs, projMs ->
                        state.masterVolume.evaluateGain(projMs) *
                            state.mainTrackVolume.evaluateGain(projMs) *
                            clip.volumeAutomation.evaluateGain(localMs)
                    }
                }
                clip.stems?.let { stems ->
                    for (kind in StemKind.entries) {
                        val stem = stems.stem(kind)
                        val f = File(stem.wavPath)
                        if (f.exists()) {
                            addAudioSource(
                                f, mainCursor, 0L, clip.rawTrimDurationMs, dur,
                                reversed = clip.reversed, fadeInMs = clip.audioFadeInMs, fadeOutMs = clip.audioFadeOutMs
                            ) { localMs, projMs ->
                                state.masterVolume.evaluateGain(projMs) *
                                    state.mainTrackVolume.evaluateGain(projMs) *
                                    clip.volumeAutomation.evaluateGain(localMs) *
                                    stems.effectiveStemGain(kind, localMs)
                            }
                        }
                    }
                }
            }
            mainCursor += dur
        }
        onProgress(0.45f)

        // 2. Audio Track clips
        for (ac in state.audioClips) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val replaceWithStems = ac.stems != null && !ac.stems!!.keepOriginalAudio
            if (!replaceWithStems) {
                val customPath = ac.voiceEffectAudioPath?.takeIf { File(it).exists() }
                    ?: ac.enhancedAudioPath?.takeIf { File(it).exists() }
                val file = customPath?.let(::File) ?: resolveLocalFile(ac.uriString)
                val trimS = if (customPath != null) 0L else ac.trimStartMs
                val trimE = if (customPath != null) ac.durationMs else ac.trimEndMs
                addAudioSource(
                    file, ac.startMs, trimS, trimE, ac.durationMs,
                    fadeInMs = ac.audioFadeInMs, fadeOutMs = ac.audioFadeOutMs
                ) { localMs, projMs ->
                    state.masterVolume.evaluateGain(projMs) *
                        state.audioTrackVolume.evaluateGain(projMs) *
                        ac.volumeAutomation.evaluateGain(localMs)
                }
            }
            ac.stems?.let { stems ->
                for (kind in StemKind.entries) {
                    val stem = stems.stem(kind)
                    val f = File(stem.wavPath)
                    if (f.exists()) {
                        addAudioSource(
                            f, ac.startMs, 0L, ac.durationMs, ac.durationMs,
                            fadeInMs = ac.audioFadeInMs, fadeOutMs = ac.audioFadeOutMs
                        ) { localMs, projMs ->
                            state.masterVolume.evaluateGain(projMs) *
                                state.audioTrackVolume.evaluateGain(projMs) *
                                ac.volumeAutomation.evaluateGain(localMs) *
                                stems.effectiveStemGain(kind, localMs)
                        }
                    }
                }
            }
        }
        onProgress(0.75f)

        // 3. Overlay video clips
        for (track in state.overlayTracks) {
            if (!track.isVisible) continue
            for (item in track.items) {
                if (item.type != OverlayType.VIDEO || item.uriString.isNullOrBlank()) continue
                val dur = state.effectiveDurationMs(item)
                val customPath = item.voiceEffectAudioPath?.takeIf { File(it).exists() }
                    ?: item.enhancedAudioPath?.takeIf { File(it).exists() }
                val file = customPath?.let(::File) ?: resolveLocalFile(item.uriString!!)
                val trimS = if (customPath != null) 0L else item.trimStartMs
                val trimE = if (customPath != null) item.rawTrimDurationMs else item.trimEndMs
                addAudioSource(
                    file, item.startMs, trimS, trimE, dur,
                    reversed = item.reversed, fadeInMs = item.audioFadeInMs, fadeOutMs = item.audioFadeOutMs
                ) { localMs, projMs ->
                    state.masterVolume.evaluateGain(projMs) *
                        track.volumeAutomation.evaluateGain(projMs) *
                        item.volumeAutomation.evaluateGain(localMs)
                }
            }
        }
        onProgress(0.95f)

        // Soft limiter + interleave L/R
        val interleaved = FloatArray(totalFrames * 2)
        for (i in 0 until totalFrames) {
            val l = mixL[i]
            val r = mixR[i]
            interleaved[i * 2] = if (abs(l) > 0.96f) kotlin.math.tanh(l.toDouble()).toFloat() else l
            interleaved[i * 2 + 1] = if (abs(r) > 0.96f) kotlin.math.tanh(r.toDouble()).toFloat() else r
        }
        onProgress(1f)
        interleaved
    }

    fun writeStereoWav48k(interleaved: FloatArray, targetWav: File) {
        val sampleRate = 48_000
        val totalSamples = interleaved.size
        val dataBytes = totalSamples * 2
        val riffSize = 36 + dataBytes
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray())
        hdr.putInt(riffSize)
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
        hdr.putInt(dataBytes)

        targetWav.parentFile?.mkdirs()
        java.io.BufferedOutputStream(java.io.FileOutputStream(targetWav), 64 * 1024).use { out ->
            out.write(hdr.array())
            val buf = ByteArray(16 * 1024)
            var pos = 0
            for (s in interleaved) {
                if (pos + 2 > buf.size) {
                    out.write(buf, 0, pos)
                    pos = 0
                }
                val v = (s.coerceIn(-1f, 1f) * 32767f).toInt()
                buf[pos++] = (v and 0xFF).toByte()
                buf[pos++] = ((v ushr 8) and 0xFF).toByte()
            }
            if (pos > 0) out.write(buf, 0, pos)
        }
    }
}

/**
 * Lightweight Java Sound (`SourceDataLine`) audio playback engine for live Desktop timeline preview.
 */
class DesktopAudioPreviewPlayer {
    @Volatile
    private var activeLine: SourceDataLine? = null

    @Volatile
    private var playingThread: Thread? = null

    @Volatile
    private var stopRequested = false

    fun stop() {
        stopRequested = true
        runCatching {
            activeLine?.stop()
            activeLine?.flush()
            activeLine?.close()
        }
        activeLine = null
        playingThread?.interrupt()
        playingThread = null
    }

    fun playInterleaved48kStereo(interleaved: FloatArray) {
        stop()
        if (interleaved.size < 2) return
        stopRequested = false

        val t = Thread({
            val format = AudioFormat(48_000f, 16, 2, true, false)
            val info = DataLine.Info(SourceDataLine::class.java, format)
            val line = runCatching { AudioSystem.getLine(info) as SourceDataLine }.getOrNull() ?: return@Thread
            try {
                line.open(format, 48_000 / 2)
                line.start()
                activeLine = line

                val chunkSamples = 4096 // 2048 stereo frames (~42 ms)
                val byteBuf = ByteArray(chunkSamples * 2)
                var idx = 0
                while (!stopRequested && idx < interleaved.size) {
                    val count = min(chunkSamples, interleaved.size - idx)
                    for (i in 0 until count) {
                        val s = (interleaved[idx + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        byteBuf[i * 2] = (s.toInt() and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
                    }
                    line.write(byteBuf, 0, count * 2)
                    idx += count
                }
                if (!stopRequested) line.drain()
            } catch (_: Throwable) {
                // Ignore interrupted playback cleanly
            } finally {
                runCatching {
                    line.stop()
                    line.close()
                }
                if (activeLine === line) activeLine = null
            }
        }, "EdiPRO-AudioPreview").apply { isDaemon = true }
        playingThread = t
        t.start()
    }
}
