package com.edipro.desktop.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.ai.LumaFrame
import com.edipro.videoeditor.ai.ObjectTracker
import com.edipro.videoeditor.ai.ObjectTrackerParams
import com.edipro.videoeditor.ai.RawTrackSample
import com.edipro.videoeditor.ai.TrackSmoothing
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.imageio.ImageIO
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** One decoded analysis frame: packed `0xAARRGGBB`, row-major, with its absolute media time. */
internal class AnalysisFrame(val timeMs: Long, val width: Int, val height: Int, val argb: IntArray) {
    val shortSide: Int get() = min(width, height)
}

/** Integer pixel rectangle inside a frame. */
internal class PixelRect(val x: Int, val y: Int, val w: Int, val h: Int) {
    fun coversFrame(frameW: Int, frameH: Int): Boolean = x <= 0 && y <= 0 && x + w >= frameW && y + h >= frameH

    companion object {
        /** Square of [side] px centred on ([cx], [cy]) and pushed inside the frame (smaller when the frame is). */
        fun squareAround(cx: Float, cy: Float, side: Int, frameW: Int, frameH: Int): PixelRect {
            val s = side.coerceIn(1, min(frameW, frameH))
            val x = (cx - s / 2f).roundToInt().coerceIn(0, frameW - s)
            val y = (cy - s / 2f).roundToInt().coerceIn(0, frameH - s)
            return PixelRect(x, y, s, s)
        }
    }
}

/**
 * Frames of ONE FFmpeg pass over a media range, streamed as PPM through a pipe (no temporary files), each with its exact
 * absolute media time.
 *
 * - `select` keeps real source frames at most [maxFps] per second (never duplicated or interpolated), `showinfo` right after
 *   it reports each kept frame's time, and `settb` + `setpts` renumber the kept frames on an exact grid so the constant-rate
 *   output neither drops nor duplicates any: frame i of the pipe is line i of `showinfo`, so indices can never shift.
 * - Works the same on FFmpeg 4.4 (Zorin OS 17) and 6.x/7.x: no `-vsync`/`-fps_mode` needed.
 * - Frames are auto-rotated (display orientation), like every other decode in the app.
 */
internal class FfmpegFrameStream private constructor(private val process: Process, private val startMs: Long) : AutoCloseable {

    private val input = BufferedInputStream(process.inputStream, 1 shl 20)
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val times = HashMap<Int, Double>()
    private var stderrDone = false
    private val logTail = ArrayDeque<String>()
    private val stderrThread = Thread({ readStderr() }, "edipro-track-ffmpeg-log").apply {
        isDaemon = true
        start()
    }
    private var rgb = ByteArray(0)
    private var index = 0
    private var ended = false

    /** Frames returned so far. */
    val framesRead: Int get() = index

    private fun readStderr() {
        try {
            process.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                val info = line.contains("showinfo")
                val m = if (info) SHOWINFO.find(line) else null
                if (m != null) {
                    val n = m.groupValues[1].toIntOrNull()
                    val t = m.groupValues[3].toDoubleOrNull()
                    if (n != null && t != null) {
                        lock.withLock {
                            times[n] = t
                            changed.signalAll()
                        }
                    }
                } else if (!info && line.isNotBlank()) {
                    synchronized(logTail) {
                        logTail.addLast(line.trim())
                        while (logTail.size > 40) logTail.removeFirst()
                    }
                }
            }
        } catch (_: Throwable) {
            // The pipe closes when the process is killed: nothing to report.
        } finally {
            lock.withLock {
                stderrDone = true
                changed.signalAll()
            }
        }
    }

    /** Time (s, relative to the start of the range) of pipe frame [i], or null if FFmpeg never reported one. */
    private fun awaitTime(i: Int, timeoutMs: Long): Double? {
        lock.withLock {
            var nanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            var t = times.remove(i)
            while (t == null && !stderrDone && nanos > 0L) {
                nanos = changed.awaitNanos(nanos)
                t = times.remove(i)
            }
            return t
        }
    }

    /** The next frame, or null at the end of the stream. */
    fun next(): AnalysisFrame? {
        if (ended) return null
        val magic = readToken() ?: return end()
        if (magic != "P6") throw IllegalStateException("O FFmpeg enviou um quadro num formato inesperado.")
        val w = readToken()?.toIntOrNull() ?: return end()
        val h = readToken()?.toIntOrNull() ?: return end()
        val maxVal = readToken()?.toIntOrNull() ?: return end()
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384 || maxVal != 255) {
            throw IllegalStateException("O FFmpeg enviou um quadro com tamanho inválido (${w}x$h).")
        }
        val n = w * h * 3
        if (rgb.size != n) rgb = ByteArray(n)
        if (input.readNBytes(rgb, 0, n) < n) return end()
        // Every frame that went through the filters has its time; one without it can only be a repeat FFmpeg added
        // at the very end, so the stream ends there.
        val t = awaitTime(index, TIME_WAIT_MS) ?: return end()
        val argb = IntArray(w * h)
        var j = 0
        for (i in argb.indices) {
            argb[i] = (0xFF shl 24) or ((rgb[j].toInt() and 0xFF) shl 16) or
                ((rgb[j + 1].toInt() and 0xFF) shl 8) or (rgb[j + 2].toInt() and 0xFF)
            j += 3
        }
        index++
        return AnalysisFrame(startMs + (t * 1000.0).roundToLong(), w, h, argb)
    }

    private fun end(): AnalysisFrame? {
        ended = true
        return null
    }

    /** One whitespace-delimited header token (PPM comments skipped); the delimiter after it is consumed. */
    private fun readToken(): String? {
        var c = input.read()
        while (true) {
            if (c < 0) return null
            if (c == '#'.code) {
                while (c >= 0 && c != '\n'.code) c = input.read()
                continue
            }
            if (isSpace(c)) {
                c = input.read()
                continue
            }
            break
        }
        val sb = StringBuilder(8)
        while (c >= 0 && !isSpace(c)) {
            sb.append(c.toChar())
            if (sb.length > 12) return null
            c = input.read()
        }
        return sb.toString()
    }

    private fun isSpace(c: Int): Boolean = c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code

    /** Waits for FFmpeg to exit and returns its exit code (-1 if it had to be killed). */
    fun finish(timeoutMs: Long = 30_000L): Int {
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return -1
        }
        runCatching { stderrThread.join(2_000L) }
        return process.exitValue()
    }

    /** User-facing explanation of a failed run. */
    fun failureMessage(exitCode: Int): String {
        val detail = synchronized(logTail) {
            logTail.lastOrNull { l ->
                ERROR_HINTS.any { l.contains(it, ignoreCase = true) }
            } ?: logTail.lastOrNull()
        }
        return if (detail.isNullOrBlank()) {
            "O FFmpeg não conseguiu ler o vídeo (código $exitCode)."
        } else {
            "O FFmpeg não conseguiu ler o vídeo (código $exitCode): ${detail.take(240)}"
        }
    }

    /** Kills FFmpeg (instantly; it has no children) and closes the pipes. */
    fun kill() {
        runCatching { process.destroyForcibly() }
    }

    override fun close() {
        kill()
        runCatching { input.close() }
        runCatching { process.errorStream.close() }
    }

    companion object {
        private const val TIME_WAIT_MS = 20_000L
        private val ERROR_HINTS = listOf("error", "invalid", "no such file", "not found", "failed", "could not", "unable")
        private val SHOWINFO = Regex("""\bn:\s*(\d+)\s+pts:\s*(-?\d+)\s+pts_time:\s*(-?[0-9]+(?:\.[0-9]+)?(?:[eE][-+]?[0-9]+)?)""")

        private fun sec(ms: Long): String = String.format(Locale.US, "%.3f", ms / 1000.0)

        /**
         * Starts FFmpeg on [startMs, startMs + durationMs) of [file] (absolute media times, the app's `-ss` convention),
         * keeping at most [maxFps] frames per second, scaled to fit [maxDim].
         */
        fun open(file: File, startMs: Long, durationMs: Long, maxFps: Int, maxDim: Int): FfmpegFrameStream {
            val fps = maxFps.coerceIn(1, 120)
            val minStep = String.format(Locale.US, "%.6f", 0.85 / fps)
            val vf = "select='isnan(prev_selected_t)+gte(t-prev_selected_t\\,$minStep)'," +
                "scale='if(gte(iw,ih),min($maxDim,iw),-2)':'if(gte(iw,ih),-2,min($maxDim,ih))'," +
                "showinfo,settb=AVTB,setpts=N/($fps*TB)"
            val cmd = listOf(
                "ffmpeg", "-hide_banner", "-nostdin", "-nostats", "-loglevel", "info",
                "-ss", sec(startMs.coerceAtLeast(0L)),
                "-t", sec(durationMs.coerceAtLeast(1L)),
                "-i", file.absolutePath,
                "-an", "-sn", "-dn",
                "-vf", vf,
                "-r", fps.toString(),
                "-f", "image2pipe", "-vcodec", "ppm", "-pix_fmt", "rgb24",
                "pipe:1"
            )
            val proc = ProcessBuilder(cmd).start()
            runCatching { proc.outputStream.close() }
            return FfmpegFrameStream(proc, startMs.coerceAtLeast(0L))
        }
    }
}

/**
 * Frames kept on disk (raw RGB, fixed-size records) so the backward pass can read them in reverse order. The file is
 * unlinked right after it is opened: it takes no name in the cache, and the system frees it even if the worker is
 * killed (cancel) before [close].
 */
internal class FrameSpill(workRoot: File) : AutoCloseable {
    private val file: File = File.createTempFile("track_", ".rgb", workRoot.apply { mkdirs() })
    private val raf = RandomAccessFile(file, "rw")
    private val unlinked = runCatching { file.delete() }.getOrDefault(false)
    private val times = ArrayList<Long>()
    private var width = 0
    private var height = 0
    private var buf = ByteArray(0)

    val size: Int get() = times.size

    fun append(frame: AnalysisFrame) {
        if (times.isEmpty()) {
            width = frame.width
            height = frame.height
        }
        check(frame.width == width && frame.height == height) { "O tamanho do vídeo mudou no meio do trecho." }
        val n = width * height * 3
        if (buf.size != n) buf = ByteArray(n)
        var j = 0
        for (p in frame.argb) {
            buf[j] = (p shr 16).toByte()
            buf[j + 1] = (p shr 8).toByte()
            buf[j + 2] = p.toByte()
            j += 3
        }
        try {
            raf.seek(times.size.toLong() * n)
            raf.write(buf)
        } catch (e: IOException) {
            throw IllegalStateException(
                "Não há espaço livre em disco para rastrear este trecho. Libere espaço ou clique mais perto do início do clipe.",
                e
            )
        }
        times.add(frame.timeMs)
    }

    fun read(i: Int): AnalysisFrame {
        val n = width * height * 3
        if (buf.size != n) buf = ByteArray(n)
        raf.seek(i.toLong() * n)
        raf.readFully(buf)
        val argb = IntArray(width * height)
        var j = 0
        for (k in argb.indices) {
            argb[k] = (0xFF shl 24) or ((buf[j].toInt() and 0xFF) shl 16) or
                ((buf[j + 1].toInt() and 0xFF) shl 8) or (buf[j + 2].toInt() and 0xFF)
            j += 3
        }
        return AnalysisFrame(times[i], width, height, argb)
    }

    override fun close() {
        runCatching { raf.close() }
        if (!unlinked) runCatching { file.delete() }
    }
}

/** 21 hand landmarks (`x, y` interleaved, normalised to the frame) with the model's presence and right-hand probabilities. */
internal class HandLandmarks(val points: FloatArray, val presence: Float, val handedness: Float)

/**
 * The two MediaPipe hand models (palm detector + hand landmarks, bundled in the app) on ONNX Runtime: sessions built once
 * from the classpath bytes with full graph optimisation and 2 threads. Not thread-safe; close after use.
 */
internal class DesktopHandModels(models: DesktopModelManager) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val options = DesktopOrtOptions.create(intraThreads = 2, optLevel = OrtSession.SessionOptions.OptLevel.ALL_OPT)
    private val palm: OrtSession = try {
        env.createSession(models.handPalmModelBytes(), options)
    } catch (t: Throwable) {
        options.close()
        throw t
    }
    private val landmark: OrtSession = try {
        env.createSession(models.handLandmarkModelBytes(), options)
    } catch (t: Throwable) {
        palm.close()
        options.close()
        throw t
    }
    private val palmInputName = palm.inputNames.first()
    private val landmarkInputName = landmark.inputNames.first()
    private val palmInput = FloatArray(HandTrackMath.PALM_INPUT_SIZE * HandTrackMath.PALM_INPUT_SIZE * 3)
    private val landmarkInput = FloatArray(HandTrackMath.LANDMARK_INPUT_SIZE * HandTrackMath.LANDMARK_INPUT_SIZE * 3)
    private val palmShape = longArrayOf(1L, HandTrackMath.PALM_INPUT_SIZE.toLong(), HandTrackMath.PALM_INPUT_SIZE.toLong(), 3L)
    private val landmarkShape =
        longArrayOf(1L, HandTrackMath.LANDMARK_INPUT_SIZE.toLong(), HandTrackMath.LANDMARK_INPUT_SIZE.toLong(), 3L)

    /** Palms in the whole frame, or in [region] only (a closer look for small hands); frame-normalised, best first. */
    fun detectPalms(frame: AnalysisFrame, region: PixelRect? = null): List<HandTrackMath.PalmDetection> {
        val full = region == null || region.coversFrame(frame.width, frame.height)
        val sw = if (full) frame.width else region!!.w
        val sh = if (full) frame.height else region!!.h
        val src = if (full) frame.argb else crop(frame, region!!)
        val lb = HandTrackMath.letterbox(sw, sh)
        HandTrackMath.fillPalmInput(src, sw, sh, lb, palmInput)
        val (boxes, scores) = OnnxTensor.createTensor(env, FloatBuffer.wrap(palmInput), palmShape).use { t ->
            palm.run(mapOf(palmInputName to t), PALM_OUTPUTS).use { r -> floats(r, "Identity") to floats(r, "Identity_1") }
        }
        val palms = HandTrackMath.detectPalms(boxes, scores, lb)
        if (full) return palms
        val rx = region!!.x.toFloat()
        val ry = region.y.toFloat()
        val fw = frame.width.toFloat()
        val fh = frame.height.toFloat()
        fun mx(v: Float) = (rx + v * sw) / fw
        fun my(v: Float) = (ry + v * sh) / fh
        return palms.map { p ->
            val kps = FloatArray(p.keypoints.size) { i -> if (i % 2 == 0) mx(p.keypoints[i]) else my(p.keypoints[i]) }
            HandTrackMath.PalmDetection(p.score, mx(p.xMin), my(p.yMin), mx(p.xMax), my(p.yMax), kps)
        }
    }

    /** Landmarks inside the rotated [roi] (frame-normalised). */
    fun landmarks(frame: AnalysisFrame, roi: HandTrackMath.HandRoi): HandLandmarks {
        HandTrackMath.sampleRotatedRoi(frame.argb, frame.width, frame.height, roi, landmarkInput)
        val (lm, scores) = OnnxTensor.createTensor(env, FloatBuffer.wrap(landmarkInput), landmarkShape).use { t ->
            landmark.run(mapOf(landmarkInputName to t), LANDMARK_OUTPUTS).use { r ->
                floats(r, "Identity") to floatArrayOf(floats(r, "Identity_1")[0], floats(r, "Identity_2")[0])
            }
        }
        return HandLandmarks(HandTrackMath.projectLandmarks(lm, roi), scores[0], scores[1])
    }

    /** Landmarks of the hand of [palm], or null when the landmark model does not see a hand there. */
    fun landmarksForPalm(frame: AnalysisFrame, palm: HandTrackMath.PalmDetection): HandLandmarks? {
        val lm = landmarks(frame, HandTrackMath.detectionToRoi(palm, frame.width, frame.height))
        return lm.takeIf { it.presence >= HandTrackMath.MIN_HAND_PRESENCE }
    }

    private fun crop(frame: AnalysisFrame, r: PixelRect): IntArray {
        val out = IntArray(r.w * r.h)
        for (y in 0 until r.h) {
            System.arraycopy(frame.argb, (r.y + y) * frame.width + r.x, out, y * r.w, r.w)
        }
        return out
    }

    private fun floats(result: OrtSession.Result, name: String): FloatArray {
        val value = result.get(name).orElseThrow { IllegalStateException("O modelo de mãos não retornou '$name'.") }
        val fb = (value as OnnxTensor).floatBuffer
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    override fun close() {
        runCatching { landmark.close() }
        runCatching { palm.close() }
        runCatching { options.close() }
    }

    private companion object {
        val PALM_OUTPUTS = setOf("Identity", "Identity_1")
        val LANDMARK_OUTPUTS = setOf("Identity", "Identity_1", "Identity_2")
    }
}

/**
 * Follows the spot the user clicked on a clip ("Travar em mão/objeto") and builds the emitter track; also finds the
 * hands in one frame for the pick-mode highlight. Runs inside the isolated AI worker JVM (see [DesktopAiWorkerMain]).
 *
 * Tracking job:
 * 1. One FFmpeg pass over the range ([FfmpegFrameStream]): up to 30 fps (fewer for long clips), 640 px, exact times.
 * 2. At the clicked frame, the palm detector (whole frame, then a closer look around the click): a hand at the click ->
 *    HAND, otherwise OBJECT.
 * 3. HAND: MediaPipe landmarks every frame, the next region taken from the landmarks, the palm detector again (near the
 *    last position, then the whole frame) when the hand is lost. The clicked spot is kept in hand-local coordinates, or
 *    snapped to a fingertip / the palm centre, so the emitter stays on that exact spot of the hand.
 * 4. OBJECT: [ObjectTracker] (median flow + template re-detection) with a box sized by the local texture.
 * 5. Forward from the clicked frame to the end while decoding, then backward from the frames before it (kept on disk),
 *    then [TrackSmoothing] (zero-lag, light), with a confidence per point and holds while lost.
 */
class DesktopParticleTrackEngine(
    private val models: DesktopModelManager,
    private val workRoot: File = File(DesktopPaths.cacheDir, "particle_track")
) {

    /** What to track. Times are absolute media times; [seedU]/[seedV] are in the raw auto-rotated source frame (0..1). */
    class TrackRequest(
        val sourceFile: File,
        val isVideo: Boolean,
        val rangeStartMs: Long,
        val rangeEndMs: Long,
        val seedSourceMs: Long,
        val seedU: Float,
        val seedV: Float,
        val modeHint: ParticleTrackModeHint = ParticleTrackModeHint.AUTO,
        val targetClipId: String = "",
        val targetUri: String? = null,
        val targetIsOverlay: Boolean = false,
        val maxFps: Int = DEFAULT_MAX_FPS,
        val maxFrames: Int = DEFAULT_MAX_FRAMES,
        val maxDim: Int = DEFAULT_MAX_DIM
    )

    /** A finished track with how many analysed frames actually saw the target. */
    class TrackResult(val data: ParticleTrackData, val foundFrames: Int, val totalFrames: Int)

    /** A hand found in one frame: landmarks in source uv (42 floats), presence and right-hand probability (0..1). */
    class FoundHand(val palmScore: Float, val presence: Float, val handedness: Float, val landmarksUv: FloatArray)

    /** Hands found in one frame of [frameWidth] x [frameHeight] analysis pixels. */
    class HandsInFrame(val frameWidth: Int, val frameHeight: Int, val hands: List<FoundHand>)

    suspend fun track(req: TrackRequest, onProgress: (Float, String) -> Unit): Result<TrackResult> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(runTrack(req, onProgress))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(IllegalStateException(t.message ?: "Não foi possível rastrear este clipe.", t))
            }
        }

    suspend fun detectHands(
        sourceFile: File,
        isVideo: Boolean,
        sourceMs: Long,
        onProgress: (Float, String) -> Unit
    ): Result<HandsInFrame> = withContext(Dispatchers.IO) {
        try {
            if (!sourceFile.isFile) throw IllegalStateException("O arquivo do clipe não foi encontrado: ${sourceFile.name}")
            if (!models.isHandTrackerReady()) throw IllegalStateException(DesktopModelManager.HAND_MODELS_MISSING_MESSAGE)
            onProgress(0.1f, "Lendo o quadro…")
            val frame = loadSingleFrame(sourceFile, isVideo, sourceMs.coerceAtLeast(0L), DETECT_MAX_DIM)
                ?: throw IllegalStateException("Não foi possível ler este quadro do clipe.")
            currentCoroutineContext().ensureActive()
            onProgress(0.4f, "Procurando mãos…")
            val hands = DesktopHandModels(models).use { findAllHands(it, frame) }
            onProgress(1f, if (hands.isEmpty()) "Nenhuma mão encontrada" else "Mãos encontradas: ${hands.size}")
            Result.success(HandsInFrame(frame.width, frame.height, hands))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "Não foi possível procurar mãos neste quadro.", t))
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Tracking job
    // ------------------------------------------------------------------------------------------------

    private suspend fun runTrack(req: TrackRequest, onProgress: (Float, String) -> Unit): TrackResult {
        val file = req.sourceFile
        if (!file.isFile) throw IllegalStateException("O arquivo do clipe não foi encontrado: ${file.name}")
        val wantHands = req.modeHint != ParticleTrackModeHint.OBJECT
        val handsReady = wantHands && models.isHandTrackerReady()
        if (req.modeHint == ParticleTrackModeHint.HAND && !handsReady) {
            throw IllegalStateException(DesktopModelManager.HAND_MODELS_MISSING_MESSAGE)
        }
        onProgress(0.02f, "Preparando o rastreamento…")
        val hands = if (handsReady) DesktopHandModels(models) else null
        return hands.use {
            val still = !req.isVideo || file.extension.lowercase() in IMAGE_EXTENSIONS
            if (still) trackStill(req, hands, onProgress) else trackVideo(req, hands, onProgress)
        }
    }

    /** A photo (or a clip too short to decode a range): one sample at the clicked spot. */
    private suspend fun trackStill(req: TrackRequest, hands: DesktopHandModels?, onProgress: (Float, String) -> Unit): TrackResult {
        val start = min(req.rangeStartMs, req.rangeEndMs).coerceAtLeast(0L)
        val seedMs = if (req.seedSourceMs >= 0L) req.seedSourceMs else start
        val frame = loadSingleFrame(req.sourceFile, req.isVideo, seedMs, req.maxDim)
            ?: throw IllegalStateException("Não foi possível abrir este clipe para rastrear.")
        onProgress(0.3f, "Analisando o ponto clicado…")
        val seed = analyseSeed(frame, req, hands, requireTexture = false)
        currentCoroutineContext().ensureActive()
        val data = buildData(req, seed, emptyList(), emptyList(), frame.width, frame.height)
        onProgress(1f, "Rastreamento pronto")
        return TrackResult(data, foundFrames = 1, totalFrames = 1)
    }

    private suspend fun trackVideo(req: TrackRequest, hands: DesktopHandModels?, onProgress: (Float, String) -> Unit): TrackResult {
        val start = min(req.rangeStartMs, req.rangeEndMs).coerceAtLeast(0L)
        val end = max(req.rangeStartMs, req.rangeEndMs).coerceAtLeast(start + 1L)
        val durMs = end - start
        val seedMs = (if (req.seedSourceMs >= 0L) req.seedSourceMs else start).coerceIn(start, end)
        val durSec = durMs / 1000.0
        val fps = min(req.maxFps.toDouble(), req.maxFrames.coerceAtLeast(1) / durSec).let { floor(it).toInt() }.coerceIn(1, 60)
        val estimate = estimateFrames(req.sourceFile, durSec, fps)

        val forward = ArrayList<RawTrackSample>()
        val backward = ArrayList<RawTrackSample>()
        var seed: Seed? = null
        var spill: FrameSpill? = null
        var frameW = 0
        var frameH = 0
        var tracked = 0
        var total = estimate
        fun label(mode: ParticleTrackMode?): String =
            if (mode == ParticleTrackMode.HAND) "Rastreando mão…" else "Rastreando objeto…"
        fun report(done: Int) {
            total = max(total, done)
            val p = 0.08f + 0.86f * (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            onProgress(p, "${label(seed?.mode)} $done/$total")
        }

        try {
            onProgress(0.04f, "Lendo o vídeo…")
            FfmpegFrameStream.open(req.sourceFile, start, durMs, fps, req.maxDim).use { stream ->
                killOnCancel(stream) {
                    var forwardTracker: FrameTracker? = null
                    var pending: AnalysisFrame? = null
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val f = stream.next() ?: break
                        // FFmpeg counts the duration from the first frame it keeps: drop what falls past the range.
                        if (f.timeMs > end) continue
                        frameW = f.width
                        frameH = f.height
                        val fwd = forwardTracker
                        if (fwd != null) {
                            forward.add(fwd.step(f))
                            tracked++
                            report(tracked)
                            continue
                        }
                        if (f.timeMs < seedMs) {
                            // Before the clicked frame: keep for the backward pass.
                            pending?.let { (spill ?: newSpill().also { s -> spill = s }).append(it) }
                            pending = f
                            onProgress(0.04f + 0.04f * (stream.framesRead.toFloat() / total).coerceIn(0f, 1f), "Lendo o vídeo… ${stream.framesRead}/$total")
                            continue
                        }
                        // The clicked frame is the one nearest the click time: the previous frame or this one.
                        val prev = pending
                        val seedFrame = if (prev != null && seedMs - prev.timeMs < f.timeMs - seedMs) prev else f
                        if (seedFrame !== prev && prev != null) (spill ?: newSpill().also { s -> spill = s }).append(prev)
                        pending = null
                        onProgress(0.08f, "Analisando o ponto clicado…")
                        val s = analyseSeed(seedFrame, req, hands)
                        seed = s
                        tracked = 1
                        val tracker = s.newTracker()
                        forwardTracker = tracker
                        if (seedFrame !== f) {
                            forward.add(tracker.step(f))
                            tracked++
                        }
                        report(tracked)
                    }
                    if (seed == null) {
                        // Every decoded frame is before the click time: the last one is the clicked frame.
                        val last = pending
                        if (last != null) {
                            onProgress(0.08f, "Analisando o ponto clicado…")
                            seed = analyseSeed(last, req, hands)
                            tracked = 1
                        }
                    }
                    val code = stream.finish()
                    currentCoroutineContext().ensureActive()
                    if (code != 0) throw IllegalStateException(stream.failureMessage(code))
                }
            }
            val s = seed ?: return trackStill(req, hands, onProgress)
            val pre = spill
            if (pre != null && pre.size > 0) {
                val back = s.newTracker()
                for (i in pre.size - 1 downTo 0) {
                    currentCoroutineContext().ensureActive()
                    backward.add(back.step(pre.read(i)))
                    tracked++
                    report(tracked)
                }
            }
            onProgress(0.96f, "Suavizando o trajeto…")
            val data = buildData(req, s, backward, forward, frameW, frameH)
            val found = 1 + forward.count { !it.lost } + backward.count { !it.lost }
            onProgress(1f, "Rastreamento pronto")
            return TrackResult(data, foundFrames = found, totalFrames = 1 + forward.size + backward.size)
        } finally {
            spill?.close()
        }
    }

    private fun newSpill(): FrameSpill = FrameSpill(workRoot)

    /** Runs [block] (blocking reads of [stream]); cancelling the coroutine kills FFmpeg so the reads return at once. */
    private suspend fun <T> killOnCancel(stream: FfmpegFrameStream, block: suspend () -> T): T = coroutineScope {
        val killer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                stream.kill()
            }
        }
        try {
            block()
        } finally {
            killer.cancel()
        }
    }

    private fun estimateFrames(file: File, durSec: Double, fps: Int): Int {
        val srcFps = runCatching { DesktopMediaEngine.probeMedia(file).fps.toDouble() }.getOrDefault(30.0).coerceIn(1.0, 240.0)
        val skip = ceil(0.85 * srcFps / fps - 1e-9).toInt().coerceAtLeast(1)
        return (durSec * srcFps / skip).roundToInt().coerceAtLeast(1)
    }

    private fun buildData(
        req: TrackRequest,
        seed: Seed,
        backward: List<RawTrackSample>,
        forward: List<RawTrackSample>,
        frameW: Int,
        frameH: Int
    ): ParticleTrackData = TrackSmoothing.buildTrackData(
        seed = seed.sample,
        backward = backward,
        forward = forward,
        frameW = frameW.coerceAtLeast(1),
        frameH = frameH.coerceAtLeast(1),
        targetClipId = req.targetClipId,
        targetIsOverlay = req.targetIsOverlay,
        targetUri = req.targetUri?.takeIf { it.isNotBlank() },
        mode = seed.mode,
        anchor = seed.anchor
    )

    // ------------------------------------------------------------------------------------------------
    // Clicked frame
    // ------------------------------------------------------------------------------------------------

    private class Seed(
        val mode: ParticleTrackMode,
        val anchor: ParticleAnchor,
        val sample: RawTrackSample,
        val newTracker: () -> FrameTracker
    )

    /** What to follow from the clicked frame. [requireTexture]: an object must have detail to follow (not for photos). */
    private fun analyseSeed(frame: AnalysisFrame, req: TrackRequest, hands: DesktopHandModels?, requireTexture: Boolean = true): Seed {
        val w = frame.width
        val h = frame.height
        val sx = req.seedU.coerceIn(0f, 1f) * w
        val sy = req.seedV.coerceIn(0f, 1f) * h
        if (hands != null && req.modeHint != ParticleTrackModeHint.OBJECT) {
            val hand = findHandAt(hands, frame, sx, sy, force = req.modeHint == ParticleTrackModeHint.HAND)
            if (hand != null) {
                val px = HandTrackMath.landmarksToPixels(hand.points, w, h)
                val hf = HandTrackMath.handFrame(px)
                var anchor = HandTrackMath.nearestFingertip(px, sx, sy, HandTrackMath.DEFAULT_FINGERTIP_SNAP)
                var localX = 0f
                var localY = 0f
                if (anchor == ParticleAnchor.POINT) {
                    if (hypot(sx - hf.centerX, sy - hf.centerY) <= PALM_CENTER_SNAP * hf.size) {
                        anchor = ParticleAnchor.PALM_CENTER
                    } else {
                        val local = HandTrackMath.toHandLocal(hf, sx, sy)
                        localX = local.first
                        localY = local.second
                    }
                }
                val (x, y) = HandTrackMath.anchorPosition(px, anchor, localX, localY)
                val sample = RawTrackSample(frame.timeMs, x, y, hf.size, hf.angleDeg, 1f)
                return Seed(ParticleTrackMode.HAND, anchor, sample) {
                    HandFrameTracker(hands, hand, w, h, anchor, localX, localY, frame.timeMs)
                }
            }
            if (req.modeHint == ParticleTrackModeHint.HAND) {
                throw IllegalStateException("Nenhuma mão foi encontrada neste quadro. Clique sobre a mão ou rastreie um objeto.")
            }
        }
        val luma = LumaFrame.fromArgb(frame.argb, w, h)
        val box = chooseObjectBox(luma, sx, sy)
        if (requireTexture && box.trackablePoints < MIN_TRACKABLE_POINTS) {
            // A plain surface (sky, wall, a flat colour): nothing the tracker could follow.
            throw IllegalStateException(
                if (hands != null && req.modeHint == ParticleTrackModeHint.AUTO) {
                    "Não encontrei uma mão nem detalhes para seguir neste ponto. Clique sobre a mão ou sobre um objeto com contraste."
                } else {
                    "Não há detalhes para seguir neste ponto. Clique sobre um objeto com contraste."
                }
            )
        }
        val sample = RawTrackSample(frame.timeMs, sx, sy, box.side, 0f, 1f)
        return Seed(ParticleTrackMode.OBJECT, ParticleAnchor.POINT, sample) { ObjectFrameTracker(luma, sx, sy, box.side) }
    }

    /**
     * The hand under (or next to) the click: palms from the whole frame, then from a closer look around the click (small
     * hands), chosen like [HandTrackMath.pickPalmNearPoint] (a palm whose region holds the click, or whose centre is within
     * 0.12 of the short side) and confirmed by the landmark model. With [force], the hand nearest the click anywhere.
     */
    private fun findHandAt(hands: DesktopHandModels, frame: AnalysisFrame, sx: Float, sy: Float, force: Boolean): HandLandmarks? {
        val w = frame.width
        val h = frame.height
        val palms = ArrayList(hands.detectPalms(frame))
        if (HandTrackMath.pickPalmNearPoint(palms, w, h, sx, sy) < 0) {
            for (fraction in SEED_ZOOM_FRACTIONS) {
                val side = max(MIN_ZOOM_SIDE, (fraction * frame.shortSide).roundToInt())
                if (side >= frame.shortSide) continue
                palms += hands.detectPalms(frame, PixelRect.squareAround(sx, sy, side, w, h))
                if (HandTrackMath.pickPalmNearPoint(palms, w, h, sx, sy) >= 0) break
            }
        }
        val remaining = palms.toMutableList()
        while (remaining.isNotEmpty()) {
            val i = HandTrackMath.pickPalmNearPoint(remaining, w, h, sx, sy)
            if (i < 0) break
            hands.landmarksForPalm(frame, remaining.removeAt(i))?.let { return it }
        }
        if (!force) return null
        return remaining
            .sortedBy { hypot(it.centerX * w - sx, it.centerY * h - sy) }
            .firstNotNullOfOrNull { hands.landmarksForPalm(frame, it) }
    }

    /** Every hand in the frame (palm detector on the whole frame + landmarks), at most [MAX_HANDS], duplicates removed. */
    private fun findAllHands(hands: DesktopHandModels, frame: AnalysisFrame): List<FoundHand> {
        val palms = hands.detectPalms(frame).sortedByDescending { it.score }
        val out = ArrayList<FoundHand>()
        val boxes = ArrayList<FloatArray>()
        for (p in palms) {
            if (out.size >= MAX_HANDS) break
            val lm = hands.landmarksForPalm(frame, p) ?: continue
            val box = landmarkBox(lm.points)
            if (boxes.any { boxIou(it, box) > DUPLICATE_HAND_IOU }) continue
            boxes.add(box)
            out.add(FoundHand(p.score, lm.presence, lm.handedness, lm.points))
        }
        return out
    }

    private fun landmarkBox(points: FloatArray): FloatArray {
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until points.size / 2) {
            x0 = min(x0, points[2 * i])
            x1 = max(x1, points[2 * i])
            y0 = min(y0, points[2 * i + 1])
            y1 = max(y1, points[2 * i + 1])
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    private fun boxIou(a: FloatArray, b: FloatArray): Float {
        val ix = max(0f, min(a[2], b[2]) - max(a[0], b[0]))
        val iy = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
        val inter = ix * iy
        val union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return if (union > 0f) inter / union else 0f
    }

    // ------------------------------------------------------------------------------------------------
    // Per-frame trackers
    // ------------------------------------------------------------------------------------------------

    private interface FrameTracker {
        fun step(frame: AnalysisFrame): RawTrackSample
    }

    /** Generic object: median flow with template re-detection ([ObjectTracker]). */
    private class ObjectFrameTracker(seedLuma: LumaFrame, cx: Float, cy: Float, side: Float) : FrameTracker {
        private val tracker = ObjectTracker().also { it.start(seedLuma, cx, cy, side) }

        override fun step(frame: AnalysisFrame): RawTrackSample {
            val r = tracker.update(LumaFrame.fromArgb(frame.argb, frame.width, frame.height))
            return RawTrackSample(frame.timeMs, r.cx, r.cy, r.size, r.angleDeg, r.confidence, r.lost)
        }
    }

    /**
     * A hand, frame to frame: landmarks inside the region built from the previous landmarks; when the hand is lost (low
     * presence or an implausible jump), the palm detector near the last position, then on the whole frame, picks it up
     * again (the candidate nearest the last position, preferring the same handedness). The sample is the anchor point
     * (fingertip, palm centre or the hand-local clicked spot), the hand size and the hand angle.
     */
    private class HandFrameTracker(
        private val hands: DesktopHandModels,
        seed: HandLandmarks,
        frameW: Int,
        frameH: Int,
        private val anchor: ParticleAnchor,
        private val localX: Float,
        private val localY: Float,
        seedTimeMs: Long
    ) : FrameTracker {
        private var points = seed.points
        private var hand = HandTrackMath.handFrame(HandTrackMath.landmarksToPixels(seed.points, frameW, frameH))
        private var handedness = seed.handedness
        private var lastTimeMs = seedTimeMs
        private var lastSample: RawTrackSample
        private var lostFrames = 0

        init {
            val (x, y) = HandTrackMath.anchorPosition(
                HandTrackMath.landmarksToPixels(seed.points, frameW, frameH), anchor, localX, localY
            )
            lastSample = RawTrackSample(seedTimeMs, x, y, hand.size, hand.angleDeg, 1f)
        }

        override fun step(frame: AnalysisFrame): RawTrackSample {
            var found: HandLandmarks? = null
            if (lostFrames == 0) {
                val roi = HandTrackMath.landmarksToRoi(points, frame.width, frame.height)
                val lm = hands.landmarks(frame, roi)
                if (lm.presence >= HandTrackMath.MIN_HAND_PRESENCE && plausible(lm, frame, relaxed = false)) found = lm
            }
            if (found == null && shouldSearch()) found = redetect(frame)
            if (found == null) {
                lostFrames++
                return lastSample.copy(sourceTimeMs = frame.timeMs, confidence = 0f, lost = true)
            }
            val px = HandTrackMath.landmarksToPixels(found.points, frame.width, frame.height)
            points = found.points
            hand = HandTrackMath.handFrame(px)
            handedness = 0.8f * handedness + 0.2f * found.handedness
            lastTimeMs = frame.timeMs
            lostFrames = 0
            val (x, y) = HandTrackMath.anchorPosition(px, anchor, localX, localY)
            lastSample = RawTrackSample(frame.timeMs, x, y, hand.size, hand.angleDeg, found.presence.coerceIn(0f, 1f))
            return lastSample
        }

        /** Every frame for the first second lost, then less often (the palm detector is the costly part). */
        private fun shouldSearch(): Boolean = when {
            lostFrames < 30 -> true
            lostFrames < 90 -> lostFrames % 3 == 0
            else -> lostFrames % 6 == 0
        }

        /** Frames (at 30 fps) since the last confident sample, at least 1. */
        private fun gapFrames(frame: AnalysisFrame): Float = max(1f, abs(frame.timeMs - lastTimeMs) / 33.3f)

        private fun plausible(lm: HandLandmarks, frame: AnalysisFrame, relaxed: Boolean): Boolean {
            val hf = HandTrackMath.handFrame(HandTrackMath.landmarksToPixels(lm.points, frame.width, frame.height))
            val gap = gapFrames(frame)
            val ratio = hf.size / hand.size.coerceAtLeast(1e-3f)
            val grow = if (relaxed) 1f + 0.08f * min(gap, 30f) else 1f
            if (ratio < MIN_SIZE_RATIO / grow || ratio > MAX_SIZE_RATIO * grow) return false
            val maxJump = max(MAX_JUMP_HAND_SIZES * hand.size, MAX_JUMP_SHORT_SIDE * frame.shortSide) * gap
            return hypot(hf.centerX - hand.centerX, hf.centerY - hand.centerY) <= maxJump
        }

        private fun redetect(frame: AnalysisFrame): HandLandmarks? {
            val w = frame.width
            val h = frame.height
            val side = (REDETECT_CROP_HAND_SIZES * hand.size).roundToInt()
                .coerceIn(max(MIN_ZOOM_SIDE, (0.3f * frame.shortSide).roundToInt()), max(w, h))
            val regions = if (side < frame.shortSide) {
                listOf(PixelRect.squareAround(hand.centerX, hand.centerY, side, w, h), null)
            } else {
                listOf<PixelRect?>(null)
            }
            for (region in regions) {
                val ordered = hands.detectPalms(frame, region).sortedBy { p ->
                    hypot(p.centerX * w - hand.centerX, p.centerY * h - hand.centerY)
                }
                for (p in ordered.take(MAX_HANDS)) {
                    val lm = hands.landmarksForPalm(frame, p) ?: continue
                    // A confident flip of handedness is the other hand, not this one.
                    if ((handedness > 0.8f && lm.handedness < 0.2f) || (handedness < 0.2f && lm.handedness > 0.8f)) continue
                    if (plausible(lm, frame, relaxed = true)) return lm
                }
            }
            return null
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Object box
    // ------------------------------------------------------------------------------------------------

    /** Box the object tracker follows: its side (px) and how many of its grid points the tracker can follow. */
    internal class ObjectBox(val side: Float, val trackablePoints: Int)

    /**
     * Box the object tracker follows. Each candidate size (about 10-30% of the short side, smallest first) must hold
     * enough points the tracker can follow and must survive a trial: the real [ObjectTracker], started on the clicked
     * frame, follows the same frame slightly moved and turned ([trialFrame]). Fine textures alias in small boxes and a
     * plain object needs a box that takes in its edges, so the first size that tracks the trial well wins; else the size
     * that did best. [ObjectBox.trackablePoints] is 0 when no size can be followed at all (a plain surface).
     */
    internal fun chooseObjectBox(luma: LumaFrame, cx: Float, cy: Float): ObjectBox {
        val short = min(luma.width, luma.height).toFloat()
        val trial = trialFrame(luma, cx, cy)
        var best: ObjectBox? = null
        var bestScore = Float.NEGATIVE_INFINITY
        for ((i, fraction) in BOX_FRACTIONS.withIndex()) {
            val side = max(MIN_OBJECT_BOX, fraction * short)
            val count = trackablePoints(luma, cx - 0.5f, cy - 0.5f, side)
            if (count < MIN_TRACKABLE_POINTS || boxStdDev(luma, cx - 0.5f, cy - 0.5f, side) < MIN_BOX_CONTRAST) continue
            val r = ObjectTracker(TRIAL_PARAMS).also { it.start(luma, cx, cy, side) }.update(trial)
            if (r.lost) continue
            val err = hypot(r.cx - (cx + TRIAL_DX), r.cy - (cy + TRIAL_DY))
            val needConfidence = if (i == 0) TRIAL_CONFIDENCE_SMALLEST else TRIAL_CONFIDENCE
            if (err <= max(TRIAL_MAX_ERROR_PX, TRIAL_MAX_ERROR_FRACTION * side) && r.confidence >= needConfidence) {
                return ObjectBox(side, count)
            }
            val score = r.confidence - err / side
            if (score > bestScore) {
                bestScore = score
                best = ObjectBox(side, count)
            }
        }
        return best ?: ObjectBox(max(MIN_OBJECT_BOX, BOX_FRACTIONS[1] * short), 0)
    }

    /** [luma] moved by ([TRIAL_DX], [TRIAL_DY]) px and turned by [TRIAL_TURN_DEG] around the clicked point. */
    private fun trialFrame(luma: LumaFrame, cx: Float, cy: Float): LumaFrame {
        val w = luma.width
        val h = luma.height
        val a = Math.toRadians(TRIAL_TURN_DEG.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        // Pixel-centre coordinates of the clicked point; each output pixel samples the inverse motion.
        val px = cx - 0.5f
        val py = cy - 0.5f
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val dy = y - py - TRIAL_DY
            for (x in 0 until w) {
                val dx = x - px - TRIAL_DX
                out[y * w + x] = luma.sample(px + dx * c + dy * s, py - dx * s + dy * c)
            }
        }
        return LumaFrame(w, h, out)
    }

    /** Grid points (as the object tracker places them) whose 11x11 structure tensor has a usable smaller eigenvalue. */
    private fun trackablePoints(luma: LumaFrame, cx: Float, cy: Float, side: Float): Int {
        val g = GRID
        val span = side * 0.9f
        var count = 0
        for (gy in 0 until g) {
            for (gx in 0 until g) {
                val x = (cx + ((gx + 0.5f) / g - 0.5f) * span).roundToInt()
                val y = (cy + ((gy + 0.5f) / g - 0.5f) * span).roundToInt()
                if (x < 1 || y < 1 || x > luma.width - 2 || y > luma.height - 2) continue
                if (minEigen(luma, x, y) >= MIN_EIGEN) count++
            }
        }
        return count
    }

    private fun minEigen(luma: LumaFrame, x: Int, y: Int): Double {
        val w = luma.width
        val h = luma.height
        val d = luma.data
        var gxx = 0.0
        var gxy = 0.0
        var gyy = 0.0
        var n = 0
        for (j in -WINDOW..WINDOW) {
            val yy = (y + j).coerceIn(1, h - 2)
            val ym = (yy - 1) * w
            val y0 = yy * w
            val yp = (yy + 1) * w
            for (i in -WINDOW..WINDOW) {
                val xx = (x + i).coerceIn(1, w - 2)
                val gx = (3f * (d[ym + xx + 1] - d[ym + xx - 1]) + 10f * (d[y0 + xx + 1] - d[y0 + xx - 1]) +
                    3f * (d[yp + xx + 1] - d[yp + xx - 1])) / 32f
                val gy = (3f * (d[yp + xx - 1] - d[ym + xx - 1]) + 10f * (d[yp + xx] - d[ym + xx]) +
                    3f * (d[yp + xx + 1] - d[ym + xx + 1])) / 32f
                gxx += gx * gx
                gxy += gx * gy
                gyy += gy * gy
                n++
            }
        }
        return ((gxx + gyy) - sqrt((gxx - gyy) * (gxx - gyy) + 4.0 * gxy * gxy)) / 2.0 / n
    }

    private fun boxStdDev(luma: LumaFrame, cx: Float, cy: Float, side: Float): Float {
        val half = side / 2f
        val x0 = (cx - half).roundToInt().coerceIn(0, luma.width - 1)
        val x1 = (cx + half).roundToInt().coerceIn(0, luma.width - 1)
        val y0 = (cy - half).roundToInt().coerceIn(0, luma.height - 1)
        val y1 = (cy + half).roundToInt().coerceIn(0, luma.height - 1)
        var s = 0.0
        var ss = 0.0
        var n = 0
        for (y in y0..y1) for (x in x0..x1) {
            val v = luma[x, y].toDouble()
            s += v
            ss += v * v
            n++
        }
        if (n == 0) return 0f
        val mean = s / n
        return sqrt(max(0.0, ss / n - mean * mean)).toFloat()
    }

    // ------------------------------------------------------------------------------------------------
    // Single frames
    // ------------------------------------------------------------------------------------------------

    /**
     * One frame as the editor shows it: photos through ImageIO (like the compositor), videos through FFmpeg at [timeMs]
     * (retried slightly earlier at the very end of a clip), scaled to fit [maxDim].
     */
    private fun loadSingleFrame(file: File, isVideo: Boolean, timeMs: Long, maxDim: Int): AnalysisFrame? {
        val image: BufferedImage? = if (!isVideo || file.extension.lowercase() in IMAGE_EXTENSIONS) {
            runCatching { ImageIO.read(file) }.getOrNull()?.let { DesktopMediaEngine.downscaleToArgb(it, maxDim) }
        } else {
            sequenceOf(0L, 60L, 250L).firstNotNullOfOrNull { back ->
                DesktopMediaEngine.extractVideoFrame(file, (timeMs - back).coerceAtLeast(0L), maxDim)
            }
        }
        val img = image ?: return null
        val argb = DesktopMediaEngine.toArgb(img)
        val px = IntArray(argb.width * argb.height)
        argb.getRGB(0, 0, argb.width, argb.height, px, 0, argb.width)
        for (i in px.indices) px[i] = px[i] or (0xFF shl 24)
        return AnalysisFrame(timeMs, argb.width, argb.height, px)
    }

    companion object {
        const val DEFAULT_MAX_FPS = 30
        /** About 60 s at 30 fps; longer clips are analysed at a lower rate. */
        const val DEFAULT_MAX_FRAMES = 1800
        const val DEFAULT_MAX_DIM = 640
        /** Single-frame hand search (pick-mode highlight) looks a little closer. */
        const val DETECT_MAX_DIM = 960
        const val MAX_HANDS = 4

        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")

        /** A click within this fraction of the hand size from the palm centre sticks to the palm centre. */
        private const val PALM_CENTER_SNAP = 0.25f
        /** Closer looks around the click (fractions of the short side) when the whole frame shows no hand there. */
        private val SEED_ZOOM_FRACTIONS = floatArrayOf(0.55f, 0.3f)
        private const val MIN_ZOOM_SIDE = 96
        private const val DUPLICATE_HAND_IOU = 0.45f

        private const val MIN_SIZE_RATIO = 0.6f
        private const val MAX_SIZE_RATIO = 1.66f
        private const val MAX_JUMP_HAND_SIZES = 0.8f
        private const val MAX_JUMP_SHORT_SIDE = 0.08f
        private const val REDETECT_CROP_HAND_SIZES = 2.8f

        /** Object box sides tried, as fractions of the frame's short side, smallest first. */
        private val BOX_FRACTIONS = floatArrayOf(0.10f, 0.12f, 0.15f, 0.19f, 0.24f, 0.30f)
        private const val MIN_OBJECT_BOX = 16f
        private const val GRID = 10
        private const val WINDOW = 5
        private const val MIN_EIGEN = 1.0
        /** Fewer followable points than this in a box: the tracker cannot work there. */
        private const val MIN_TRACKABLE_POINTS = 6
        private const val MIN_BOX_CONTRAST = 3f
        /**
         * Motion of the trial frame: a step between two frames plus a turn like the one that builds up over a few frames
         * (the tracker checks each frame against the clicked one, so a box must survive some turning).
         */
        private const val TRIAL_DX = 1.6f
        private const val TRIAL_DY = -1.1f
        private const val TRIAL_TURN_DEG = 6f
        private const val TRIAL_MAX_ERROR_PX = 0.75f
        private const val TRIAL_MAX_ERROR_FRACTION = 0.015f
        private const val TRIAL_CONFIDENCE = 0.4f
        /** The smallest box samples the texture without smoothing: it must track the trial very well. */
        private const val TRIAL_CONFIDENCE_SMALLEST = 0.6f
        /** The trial judges the flow itself: no wide search for a lost box (that is what makes a failed trial slow). */
        private val TRIAL_PARAMS = ObjectTrackerParams(searchRadius = 0f, searchGrowth = 0f, maxSearchRadius = 0f)
    }
}
