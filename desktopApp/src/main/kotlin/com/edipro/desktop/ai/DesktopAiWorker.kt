package com.edipro.desktop.ai

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BeatAnalysisResult
import com.edipro.videoeditor.model.BeatDensityMode
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.CaptionLanguage
import com.edipro.videoeditor.model.CaptionSegment
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RifeInterpolationData
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.SilenceAnalysisResult
import com.edipro.videoeditor.model.SpeechInterval
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SpeedKeyframe
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.WhisperModelVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Serializable job specification passed to the isolated child JVM (`--ai-worker <job.json>`).
 * Running heavyweight ONNX Runtime sessions in a dedicated worker process guarantees that
 * Linux immediately reclaims 100% of native ONNX/glibc memory on exit (crucial for 8 GB RAM PCs)
 * and prevents an OOM kill (exit code 137) from ever crashing the main EdiPRO Desktop UI.
 */
@Serializable
data class AiWorkerRequest(
    val jobType: String,
    val resultFilePath: String,
    val clipId: String = "",
    val sourceFilePath: String = "",
    val isVideo: Boolean = true,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val clipStartMs: Long = 0L,
    val variantName: String = "",
    val mixAmount: Float = 0.85f,
    val speechBoost: Boolean = true,
    val effectName: String = "NONE",
    val intensity: Float = 0.85f,
    val keepOriginalAudio: Boolean = false,
    val languageName: String = "PORTUGUESE",
    val maxWordsPerCaption: Int = 5,
    val vadThreshold: Float = 0.45f,
    val minSilenceMs: Long = 450L,
    val paddingMs: Long = 100L,
    val beatDensityName: String = "MAIN_BEATS",
    val fps: Int = 20,
    val edgeSoftness: Float = 0.25f,
    val bgModeName: String = "TRANSPARENT",
    val isFpsBoostMode: Boolean = false,
    val projectSpeedMultiplier: Float = 1.0f,
    val baseSpeed: Float = 1.0f,
    val speedKeyframeTimesMs: List<Long> = emptyList(),
    val speedKeyframeValues: List<Float> = emptyList(),
    val smoothnessName: String = "SMOOTH",
    val framingModeName: String = "PORTRAIT_9_16",
    val manualZoomBoost: Float = 1.0f,
    // ---- Particle tracking (JOB_TRACK) and hand detection (JOB_DETECT_HANDS) ----
    // JOB_TRACK tracks [trimStartMs, trimEndMs] (absolute source ms) of sourceFilePath for the clip clipId.
    /** [ParticleTrackModeHint] name. */
    val trackModeHintName: String = "AUTO",
    /** Clicked point in the raw auto-rotated source frame (0..1). */
    val trackSeedU: Float = 0.5f,
    val trackSeedV: Float = 0.5f,
    /** Absolute source ms of the clicked frame (JOB_TRACK) or of the frame to search (JOB_DETECT_HANDS); -1 = start. */
    val trackSeedSourceMs: Long = -1L,
    val trackTargetUri: String = "",
    val trackTargetIsOverlay: Boolean = false,
    val trackMaxFps: Int = DesktopParticleTrackEngine.DEFAULT_MAX_FPS,
    val trackMaxFrames: Int = DesktopParticleTrackEngine.DEFAULT_MAX_FRAMES,
    val trackMaxDim: Int = DesktopParticleTrackEngine.DEFAULT_MAX_DIM,
    /** Warm worker ([DesktopAiWorkerMain.JOB_HANDS_SERVER]): it leaves after this long without a request. */
    val serverIdleExitMs: Long = 90_000L
)

@Serializable
data class AiWorkerResponse(
    val success: Boolean,
    val errorMessage: String? = null,
    val outputFilePath: String? = null,
    val stemsVocalsPath: String? = null,
    val stemsDrumsPath: String? = null,
    val stemsBassPath: String? = null,
    val stemsOtherPath: String? = null,
    val stemsVariant: String? = null,
    val stemsKeepOriginal: Boolean = false,
    val captionStarts: List<Long> = emptyList(),
    val captionEnds: List<Long> = emptyList(),
    val captionTexts: List<String> = emptyList(),
    val silenceKeepStarts: List<Long> = emptyList(),
    val silenceKeepEnds: List<Long> = emptyList(),
    val silenceTotalDurMs: Long = 0L,
    val silenceRemovedMs: Long = 0L,
    val silenceCount: Int = 0,
    val beatBpm: Int = 0,
    val beatTimesMs: List<Long> = emptyList(),
    val cutoutImagePath: String? = null,
    val cutoutBlurPath: String? = null,
    val frameDir: String? = null,
    val frameFps: Int = 0,
    val frameCount: Int = 0,
    val frameExt: String = "png",
    val outputDurationMs: Long = 0L,
    val depthImagePath: String? = null,
    val isVideoSequence: Boolean = false,
    val upscaledImagePath: String? = null,
    val reframeKfTimes: List<Long> = emptyList(),
    val reframeKfX: List<Float> = emptyList(),
    val reframeKfY: List<Float> = emptyList(),
    val reframeKfZoom: List<Float> = emptyList(),
    val reframeKfConf: List<Float> = emptyList(),
    val reframeFacesDetected: Int = 0,
    val reframeTotalFrames: Int = 0,
    // ---- JOB_TRACK: a ParticleTrackData as flat lists (x, y in source uv; size over the short side) ----
    val trackTargetClipId: String = "",
    val trackTargetUri: String = "",
    val trackTargetIsOverlay: Boolean = false,
    val trackFrameW: Int = 0,
    val trackFrameH: Int = 0,
    val trackModeName: String = "",
    val trackAnchorName: String = "",
    val trackReferenceSize: Float = 0f,
    val trackFollowScale: Boolean = true,
    val trackFollowRotation: Boolean = false,
    val trackTimesMs: List<Long> = emptyList(),
    val trackX: List<Float> = emptyList(),
    val trackY: List<Float> = emptyList(),
    val trackSize: List<Float> = emptyList(),
    val trackAngleDeg: List<Float> = emptyList(),
    val trackConf: List<Float> = emptyList(),
    val trackFoundFrames: Int = 0,
    val trackTotalFrames: Int = 0,
    // ---- JOB_DETECT_HANDS: hands of one frame (landmarks: 42 floats per hand, x0,y0,x1,y1,... in source uv) ----
    val handFrameW: Int = 0,
    val handFrameH: Int = 0,
    val handScores: List<Float> = emptyList(),
    val handRightProbs: List<Float> = emptyList(),
    val handLandmarksUv: List<Float> = emptyList()
)

/**
 * Entry point executed inside the isolated `--ai-worker <job.json>` child JVM process.
 */
object DesktopAiWorkerMain {

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    const val JOB_VOICE_ENHANCE = "VOICE_ENHANCE"
    const val JOB_VOICE_FX = "VOICE_FX"
    const val JOB_SCNET = "SCNET"
    const val JOB_WHISPER = "WHISPER"
    const val JOB_SILERO_VAD = "SILERO_VAD"
    const val JOB_AUTO_BEATS = "AUTO_BEATS"
    const val JOB_BG_REMOVAL = "BG_REMOVAL"
    const val JOB_RIFE = "RIFE"
    const val JOB_RELIGHT = "RELIGHT"
    const val JOB_SUPER_RES = "SUPER_RES"
    const val JOB_AUTO_REFRAME = "AUTO_REFRAME"
    const val JOB_TRACK = "TRACK"
    const val JOB_DETECT_HANDS = "DETECT_HANDS"
    /** A warm worker that answers [JOB_DETECT_HANDS] requests one per stdin line (see [WarmAiWorker]). */
    const val JOB_HANDS_SERVER = "HANDS_SERVER"
    /** Prefix of a warm worker's answer line: `RESULT|<request id>|<AiWorkerResponse json>`. */
    const val SERVER_RESULT_PREFIX = "RESULT|"
    /** Exit code of a worker that left because the app that started it is gone. */
    const val EXIT_PARENT_GONE = 5
    private const val PARENT_POLL_MS = 400L

    fun runFromCli(jobFilePath: String): Int {
        // The parent reads these pipes as UTF-8; under a C/POSIX locale the JVM default would turn "…" and accents into "?".
        System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8))
        System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8))
        val jobFile = File(jobFilePath)
        if (!jobFile.exists()) {
            System.err.println("Worker job file not found: $jobFilePath")
            return 2
        }
        val req = runCatching { json.decodeFromString(AiWorkerRequest.serializer(), jobFile.readText(Charsets.UTF_8)) }
            .getOrElse { e ->
                System.err.println("Invalid worker job JSON: ${e.message}")
                return 3
            }
        // A worker must not outlive the app: if the app crashes or is killed, nothing else would stop a long job.
        watchParent()
        if (req.jobType == JOB_HANDS_SERVER) {
            runCatching { jobFile.delete() }
            return runHandsServer(req)
        }

        val response = runBlocking {
            executeRequest(req) { p, stage ->
                val cleanStage = stage.replace('\n', ' ').replace('|', '/')
                println("PROGRESS|$p|$cleanStage")
                System.out.flush()
            }
        }

        File(req.resultFilePath).writeText(json.encodeToString(AiWorkerResponse.serializer(), response), Charsets.UTF_8)
        return if (response.success) 0 else 1
    }

    suspend fun executeRequest(
        req: AiWorkerRequest,
        onProgress: (Float, String) -> Unit
    ): AiWorkerResponse {
        val models = DesktopModelManager()
        val srcFile = File(req.sourceFilePath)

        return try {
            when (req.jobType) {
                JOB_VOICE_ENHANCE -> {
                    val r = DesktopMossFormer2Engine(models).enhanceClipAudio(
                        req.clipId, srcFile, req.mixAmount, req.speechBoost, onProgress
                    ).getOrThrow()
                    AiWorkerResponse(success = true, outputFilePath = r.absolutePath)
                }

                JOB_VOICE_FX -> {
                    val fx = runCatching { VoiceEffectType.valueOf(req.effectName) }.getOrDefault(VoiceEffectType.NONE)
                    val r = DesktopVoiceEffectsEngine().applyVoiceEffect(
                        req.clipId, srcFile, fx, req.intensity, onProgress
                    ).getOrThrow()
                    AiWorkerResponse(success = true, outputFilePath = r?.absolutePath)
                }

                JOB_SCNET -> {
                    val variant = runCatching { ScNetModelVariant.valueOf(req.variantName) }
                        .getOrDefault(ScNetModelVariant.SCNET_MOBILE_2_75S)
                    val data = DesktopScNetEngine(models).separateClipTo4Stems(
                        req.clipId, srcFile, variant, req.keepOriginalAudio, onProgress
                    ).getOrThrow()
                    AiWorkerResponse(
                        success = true,
                        stemsVocalsPath = data.vocals.wavPath,
                        stemsDrumsPath = data.drums.wavPath,
                        stemsBassPath = data.bass.wavPath,
                        stemsOtherPath = data.other.wavPath,
                        stemsVariant = variant.name,
                        stemsKeepOriginal = data.keepOriginalAudio
                    )
                }

                JOB_WHISPER -> {
                    val variant = runCatching { WhisperModelVariant.valueOf(req.variantName) }
                        .getOrDefault(WhisperModelVariant.WHISPER_TINY_INT8)
                    val lang = runCatching { CaptionLanguage.valueOf(req.languageName) }
                        .getOrDefault(CaptionLanguage.PORTUGUESE)
                    val speedAuto = reconstructSpeed(req)
                    val rawDur = (req.trimEndMs - req.trimStartMs).coerceAtLeast(100L)
                    val segs = DesktopWhisperEngine(models).transcribeClip(
                        sourceFile = srcFile,
                        trimStartMs = req.trimStartMs,
                        trimEndMs = req.trimEndMs,
                        variant = variant,
                        language = lang,
                        maxWordsPerCaption = req.maxWordsPerCaption,
                        mapSourceToTimelineMs = { srcOff ->
                            req.clipStartMs + speedAuto.mapSourceToOutputMs(srcOff, rawDur, req.projectSpeedMultiplier)
                        },
                        onProgress = onProgress
                    ).getOrThrow()
                    AiWorkerResponse(
                        success = true,
                        captionStarts = segs.map { it.startMs },
                        captionEnds = segs.map { it.endMs },
                        captionTexts = segs.map { it.text }
                    )
                }

                JOB_SILERO_VAD -> {
                    val res = DesktopSmartCutEngine(models).analyzeSilencesWithVad(
                        req.clipId, srcFile, req.trimStartMs, req.trimEndMs,
                        req.vadThreshold, req.minSilenceMs, req.paddingMs, onProgress
                    ).getOrThrow()
                    AiWorkerResponse(
                        success = true,
                        silenceKeepStarts = res.keepIntervals.map { it.startMs },
                        silenceKeepEnds = res.keepIntervals.map { it.endMs },
                        silenceTotalDurMs = res.totalSourceDurationMs,
                        silenceRemovedMs = res.removedDurationMs,
                        silenceCount = res.silenceCount
                    )
                }

                JOB_AUTO_BEATS -> {
                    val density = runCatching { BeatDensityMode.valueOf(req.beatDensityName) }
                        .getOrDefault(BeatDensityMode.STRONG_BEATS)
                    val speedAuto = reconstructSpeed(req)
                    val rawDur = (req.trimEndMs - req.trimStartMs).coerceAtLeast(100L)
                    val res = DesktopSmartCutEngine(models).analyzeBeats(
                        targetId = req.clipId,
                        sourceFile = srcFile,
                        trimStartMs = req.trimStartMs,
                        trimEndMs = req.trimEndMs,
                        clipStartMs = req.clipStartMs,
                        density = density,
                        mapSourceToTimelineMs = { srcOff ->
                            speedAuto.mapSourceToOutputMs(srcOff, rawDur, req.projectSpeedMultiplier)
                        },
                        onProgress = onProgress
                    ).getOrThrow()
                    AiWorkerResponse(success = true, beatBpm = res.estimatedBpm, beatTimesMs = res.timelineBeatsMs)
                }

                JOB_BG_REMOVAL -> {
                    val variant = runCatching { BgRemovalModelVariant.valueOf(req.variantName) }
                        .getOrDefault(BgRemovalModelVariant.RMBG_1_4)
                    val bgMode = runCatching { CutoutBackgroundMode.valueOf(req.bgModeName) }
                        .getOrDefault(CutoutBackgroundMode.TRANSPARENT)
                    val engine = DesktopBgRemovalEngine(models)
                    val data = if (req.isVideo) {
                        engine.removeBackgroundFromVideo(
                            req.clipId, srcFile, req.trimStartMs, req.trimEndMs,
                            variant, req.fps, req.edgeSoftness, bgMode, onProgress
                        ).getOrThrow()
                    } else {
                        engine.removeBackgroundFromPhoto(
                            req.clipId, srcFile, variant, req.edgeSoftness, bgMode, onProgress
                        ).getOrThrow()
                    }
                    AiWorkerResponse(
                        success = true,
                        isVideoSequence = data.isVideoSequence,
                        cutoutImagePath = data.cutoutImagePath,
                        cutoutBlurPath = data.blurredImagePath,
                        frameDir = data.frameDir,
                        frameFps = data.frameFps,
                        frameCount = data.frameCount,
                        frameExt = data.frameExt
                    )
                }

                JOB_RIFE -> {
                    val variant = runCatching { RifeModelVariant.valueOf(req.variantName) }
                        .getOrDefault(RifeModelVariant.RIFE_V417_LITE)
                    val speedAuto = reconstructSpeed(req)
                    val data = DesktopRifeEngine(models).interpolateClip(
                        req.clipId, srcFile, req.trimStartMs, req.trimEndMs,
                        speedAuto, req.projectSpeedMultiplier, variant, req.fps, req.isFpsBoostMode, onProgress
                    ).getOrThrow()
                    AiWorkerResponse(
                        success = true,
                        frameDir = data.frameDir,
                        frameFps = data.outputFps,
                        frameCount = data.frameCount,
                        outputDurationMs = data.outputDurationMs
                    )
                }

                JOB_RELIGHT -> {
                    val variant = runCatching { RelightDepthModelVariant.valueOf(req.variantName) }
                        .getOrDefault(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8)
                    val engine = DesktopRelightEngine(models)
                    val data = if (req.isVideo) {
                        engine.analyzeVideoDepth(
                            req.clipId, srcFile, req.trimStartMs, req.trimEndMs, variant, req.fps, null, onProgress
                        ).getOrThrow()
                    } else {
                        engine.analyzePhotoDepth(req.clipId, srcFile, variant, null, onProgress).getOrThrow()
                    }
                    AiWorkerResponse(
                        success = true,
                        isVideoSequence = data.isVideoSequence,
                        depthImagePath = data.depthImagePath,
                        frameDir = data.frameDir,
                        frameFps = data.frameFps,
                        frameCount = data.frameCount
                    )
                }

                JOB_SUPER_RES -> {
                    val variant = runCatching { SuperResModelVariant.valueOf(req.variantName) }
                        .getOrDefault(SuperResModelVariant.REALESRGAN_X4_V3)
                    val engine = DesktopSuperResEngine(models)
                    val data = if (req.isVideo) {
                        engine.upscaleVideo(
                            srcFile, req.trimStartMs, req.trimEndMs, req.fps, variant, null, onProgress
                        ).getOrThrow()
                    } else {
                        engine.upscalePhoto(srcFile, variant, null, onProgress).getOrThrow()
                    }
                    AiWorkerResponse(
                        success = true,
                        isVideoSequence = data.isVideoSequence,
                        upscaledImagePath = data.upscaledImagePath,
                        frameDir = data.frameDir,
                        frameFps = data.frameFps,
                        frameCount = data.frameCount,
                        frameExt = data.frameExt
                    )
                }

                JOB_AUTO_REFRAME -> {
                    val smooth = runCatching { ReframeSmoothness.valueOf(req.smoothnessName) }.getOrDefault(ReframeSmoothness.BALANCED)
                    val framing = runCatching { ReframeFramingMode.valueOf(req.framingModeName) }.getOrDefault(ReframeFramingMode.FOLLOW_FACE)
                    val speedAuto = reconstructSpeed(req)
                    val rawDur = (req.trimEndMs - req.trimStartMs).coerceAtLeast(100L)
                    val data = DesktopAutoReframeEngine(models).trackClip(
                        sourceFile = srcFile,
                        isVideo = req.isVideo,
                        trimStartMs = req.trimStartMs,
                        trimEndMs = req.trimEndMs,
                        smoothness = smooth,
                        framingMode = framing,
                        existingManualZoom = req.manualZoomBoost,
                        mapSourceToOutputMs = { srcOff -> speedAuto.mapSourceToOutputMs(srcOff, rawDur, req.projectSpeedMultiplier) },
                        onProgress = onProgress
                    ).getOrThrow()
                    AiWorkerResponse(
                        success = true,
                        reframeKfTimes = data.keyframes.map { it.localOutputTimeMs },
                        reframeKfX = data.keyframes.map { it.focusX },
                        reframeKfY = data.keyframes.map { it.focusY },
                        reframeKfZoom = data.keyframes.map { it.zoom },
                        reframeKfConf = data.keyframes.map { it.faceConfidence },
                        reframeFacesDetected = data.facesDetectedFrames,
                        reframeTotalFrames = data.totalAnalyzedFrames
                    )
                }

                JOB_TRACK -> {
                    val hint = runCatching { ParticleTrackModeHint.valueOf(req.trackModeHintName) }
                        .getOrDefault(ParticleTrackModeHint.AUTO)
                    val result = DesktopParticleTrackEngine(models).track(
                        DesktopParticleTrackEngine.TrackRequest(
                            sourceFile = DesktopMediaEngine.resolveLocalFile(req.sourceFilePath),
                            isVideo = req.isVideo,
                            rangeStartMs = req.trimStartMs,
                            rangeEndMs = req.trimEndMs,
                            seedSourceMs = req.trackSeedSourceMs,
                            seedU = req.trackSeedU,
                            seedV = req.trackSeedV,
                            modeHint = hint,
                            targetClipId = req.clipId,
                            targetUri = req.trackTargetUri,
                            targetIsOverlay = req.trackTargetIsOverlay,
                            maxFps = req.trackMaxFps,
                            maxFrames = req.trackMaxFrames,
                            maxDim = req.trackMaxDim
                        ),
                        onProgress
                    ).getOrThrow()
                    trackResponse(result.data, result.foundFrames, result.totalFrames)
                }

                JOB_DETECT_HANDS -> {
                    val found = DesktopParticleTrackEngine(models).detectHands(
                        DesktopMediaEngine.resolveLocalFile(req.sourceFilePath),
                        req.isVideo,
                        req.trackSeedSourceMs.coerceAtLeast(0L),
                        onProgress
                    ).getOrThrow()
                    handsResponse(found)
                }

                else -> AiWorkerResponse(success = false, errorMessage = "Tipo de trabalho IA desconhecido: ${req.jobType}")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AiWorkerResponse(success = false, errorMessage = t.message ?: "Erro ao processar IA (${req.jobType}).")
        }
    }

    /** [ParticleTrackData] as a JOB_TRACK response (see [DesktopAiWorkerClient.toParticleTrackData]). */
    fun trackResponse(data: ParticleTrackData, foundFrames: Int, totalFrames: Int): AiWorkerResponse = AiWorkerResponse(
        success = true,
        trackTargetClipId = data.targetClipId,
        trackTargetUri = data.targetUri.orEmpty(),
        trackTargetIsOverlay = data.targetIsOverlay,
        trackFrameW = data.frameWidth,
        trackFrameH = data.frameHeight,
        trackModeName = data.mode.name,
        trackAnchorName = data.anchor.name,
        trackReferenceSize = data.referenceSize,
        trackFollowScale = data.followScale,
        trackFollowRotation = data.followRotation,
        trackTimesMs = data.points.map { it.sourceTimeMs },
        trackX = data.points.map { it.x },
        trackY = data.points.map { it.y },
        trackSize = data.points.map { it.size },
        trackAngleDeg = data.points.map { it.angleDeg },
        trackConf = data.points.map { it.confidence },
        trackFoundFrames = foundFrames,
        trackTotalFrames = totalFrames
    )

    /** Hands of one frame as a JOB_DETECT_HANDS response (see [DesktopAiWorkerClient.toDetectedHands]). */
    fun handsResponse(found: DesktopParticleTrackEngine.HandsInFrame): AiWorkerResponse = AiWorkerResponse(
        success = true,
        handFrameW = found.frameWidth,
        handFrameH = found.frameHeight,
        handScores = found.hands.map { it.presence },
        handRightProbs = found.hands.map { it.handedness },
        handLandmarksUv = found.hands.flatMap { h -> h.landmarksUv.toList() }
    )

    /**
     * Ends this worker as soon as the app that started it is gone (closed, crashed or killed): the worker is then given
     * to another parent, so its parent pid changes. FFmpeg and anything else it started go first.
     */
    private fun watchParent() {
        val parent = ProcessHandle.current().parent().map { it.pid() }.orElse(-1L)
        if (parent <= 1L) return
        Thread({
            while (true) {
                try {
                    Thread.sleep(PARENT_POLL_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                val now = ProcessHandle.current().parent().map { it.pid() }.orElse(-1L)
                if (now != parent) {
                    ProcessHandle.current().descendants().forEach { runCatching { it.destroyForcibly() } }
                    Runtime.getRuntime().halt(EXIT_PARENT_GONE)
                }
            }
        }, "edipro-ai-worker-parent").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * The warm hand-detection worker ([WarmAiWorker]): one [JOB_DETECT_HANDS] request per stdin line (`id|request json`),
     * one answer per stdout line (`RESULT|id|response json`), the hand models kept loaded from one request to the next.
     * It leaves when its stdin closes (the app closed it, or is gone) or after [AiWorkerRequest.serverIdleExitMs] without
     * a request.
     */
    private fun runHandsServer(req: AiWorkerRequest): Int {
        val idleNanos = TimeUnit.MILLISECONDS.toNanos(req.serverIdleExitMs.coerceIn(1_000L, 30 * 60_000L))
        val lastUse = AtomicLong(System.nanoTime())
        val busy = AtomicBoolean(false)
        Thread({
            while (true) {
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!busy.get() && System.nanoTime() - lastUse.get() > idleNanos) {
                    System.out.flush()
                    Runtime.getRuntime().halt(0)
                }
            }
        }, "edipro-hands-idle").apply {
            isDaemon = true
            start()
        }
        val input = System.`in`.bufferedReader(Charsets.UTF_8)
        DesktopParticleTrackEngine(DesktopModelManager()).HandsSession().use { session ->
            while (true) {
                val line = input.readLine() ?: break
                busy.set(true)
                try {
                    val bar = line.indexOf('|')
                    if (bar <= 0) continue
                    val id = line.substring(0, bar)
                    val r = runCatching { json.decodeFromString(AiWorkerRequest.serializer(), line.substring(bar + 1)) }.getOrNull()
                    val resp = when {
                        r == null || r.jobType != JOB_DETECT_HANDS ->
                            AiWorkerResponse(success = false, errorMessage = "Pedido inválido para a busca de mãos.")
                        else -> runBlocking {
                            session.detect(DesktopMediaEngine.resolveLocalFile(r.sourceFilePath), r.isVideo, r.trackSeedSourceMs.coerceAtLeast(0L))
                        }.fold(
                            onSuccess = { handsResponse(it) },
                            onFailure = { AiWorkerResponse(success = false, errorMessage = it.message ?: "Não foi possível procurar mãos neste quadro.") }
                        )
                    }
                    println(SERVER_RESULT_PREFIX + id + "|" + json.encodeToString(AiWorkerResponse.serializer(), resp))
                    System.out.flush()
                } finally {
                    lastUse.set(System.nanoTime())
                    busy.set(false)
                }
            }
        }
        return 0
    }

    private fun reconstructSpeed(req: AiWorkerRequest): SpeedAutomation {
        val kfs = req.speedKeyframeTimesMs.zip(req.speedKeyframeValues).map { (t, s) -> SpeedKeyframe(t, s) }
        return SpeedAutomation(baseSpeed = req.baseSpeed, keyframes = kfs)
    }
}

/**
 * Spawns the isolated `--ai-worker` child JVM subprocess for every ONNX task, streaming progress
 * back to Compose UI, and cleanly reporting OOM kills. Cancelling the calling coroutine kills the worker
 * and everything it started (FFmpeg) at once, and closing the app kills any worker still running.
 */
object DesktopAiWorkerClient {

    /** Workers running now, killed (with their children) if the app exits while they run. */
    private val liveWorkers: MutableSet<Process> = ConcurrentHashMap.newKeySet()

    private val shutdownHookInstalled = AtomicBoolean(false)

    /** Registers (once per app run) the exit hook that kills the workers still running. */
    private fun installShutdownHookOnce() {
        if (!shutdownHookInstalled.compareAndSet(false, true)) return
        runCatching {
            Runtime.getRuntime().addShutdownHook(
                Thread({ liveWorkers.toList().forEach { killProcessTree(it) } }, "edipro-ai-worker-cleanup")
            )
        }
    }

    /** Starts a worker JVM and registers it for the exit hook. */
    internal fun startWorker(pb: ProcessBuilder): Process {
        installShutdownHookOnce()
        val p = pb.start()
        liveWorkers.add(p)
        return p
    }

    /** A worker that ended (or was killed) no longer needs the exit hook. */
    internal fun forgetWorker(process: Process) {
        liveWorkers.remove(process)
    }

    /**
     * Command line of a worker JVM running [jobFile] with at most [maxHeapMb] of heap, or null when no worker JVM can be
     * started here (no java binary or class path, e.g. a restricted test runner).
     */
    internal fun workerCommand(jobFile: File, maxHeapMb: Int, extraJvmArgs: List<String>): List<String>? {
        val javaBin = File(System.getProperty("java.home"), "bin/java").absolutePath
        val classpath = System.getProperty("java.class.path")
        if (!File(javaBin).exists() || classpath.isNullOrBlank()) return null
        return buildList {
            add(javaBin)
            add("-Xmx${maxHeapMb.coerceIn(256, 3072)}m")
            add("-Djava.awt.headless=true")
            addAll(extraJvmArgs)
            add("-cp")
            add(classpath)
            add("com.edipro.desktop.MainKt")
            add("--ai-worker")
            add(jobFile.absolutePath)
        }
    }

    /**
     * Kills [process] and all its descendants (FFmpeg started by the worker). Children go first: once the worker
     * is dead they are re-parented and can no longer be found from it.
     */
    fun killProcessTree(process: Process) {
        val children = runCatching { process.descendants().toList() }.getOrDefault(emptyList())
        children.forEach { runCatching { it.destroyForcibly() } }
        runCatching { process.destroyForcibly() }
        // A child started while the list above was taken dies here.
        runCatching { process.descendants().forEach { it.destroyForcibly() } }
        children.forEach { runCatching { it.destroyForcibly() } }
    }

    fun parseProgressLine(line: String): Pair<Float, String>? {
        if (!line.startsWith("PROGRESS|")) return null
        val firstBar = line.indexOf('|')
        val secondBar = line.indexOf('|', firstBar + 1)
        if (firstBar < 0 || secondBar < 0) return null
        val p = line.substring(firstBar + 1, secondBar).toFloatOrNull()?.coerceIn(0f, 1f) ?: return null
        val stage = line.substring(secondBar + 1)
        return p to stage
    }

    /**
     * Runs [request] in a new worker JVM with at most [maxHeapMb] of heap. Cancelling the coroutine kills the worker
     * tree and returns at once (the cancellation is rethrown).
     */
    suspend fun runIsolatedJob(
        request: AiWorkerRequest,
        maxHeapMb: Int = 2048,
        onProgress: (Float, String) -> Unit
    ): Result<AiWorkerResponse> = runIsolatedJob(request, maxHeapMb, emptyList(), onProgress)

    /** [runIsolatedJob] with [extraJvmArgs] for the worker JVM (placed before the main class). */
    suspend fun runIsolatedJob(
        request: AiWorkerRequest,
        maxHeapMb: Int,
        extraJvmArgs: List<String>,
        onProgress: (Float, String) -> Unit
    ): Result<AiWorkerResponse> = withContext(Dispatchers.IO) {
        val workDir = DesktopPaths.workerDir.apply { mkdirs() }
        val uid = UUID.randomUUID().toString()
        val jobFile = File(workDir, "job_$uid.json")
        val resultFile = File(workDir, "res_$uid.json")
        val finalReq = request.copy(resultFilePath = resultFile.absolutePath)
        jobFile.writeText(DesktopAiWorkerMain.json.encodeToString(AiWorkerRequest.serializer(), finalReq), Charsets.UTF_8)

        val cmd = workerCommand(jobFile, maxHeapMb, extraJvmArgs)
        if (cmd == null) {
            // Safe fallback (e.g., restricted test runner) -> run in-process
            try {
                val resp = DesktopAiWorkerMain.executeRequest(finalReq, onProgress)
                return@withContext if (resp.success) Result.success(resp) else Result.failure(IllegalStateException(resp.errorMessage ?: "Erro na IA."))
            } finally {
                runCatching { jobFile.delete() }
                runCatching { resultFile.delete() }
            }
        }

        var proc: Process? = null
        try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(false)
            pb.environment()["MALLOC_ARENA_MAX"] = "2"
            val p = startWorker(pb)
            proc = p
            runCatching { p.outputStream.close() }
            // The LAST lines matter (a late stack trace explains the failure).
            val errLines = ArrayDeque<String>()
            val errThread = Thread {
                runCatching {
                    p.errorStream.bufferedReader().forEachLine { line ->
                        synchronized(errLines) {
                            errLines.addLast(line)
                            while (errLines.size > 60) errLines.removeFirst()
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            val exitCode = coroutineScope {
                // Blocking pipe reads ignore cancellation: this watcher kills the tree so they return at once.
                val killer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        killProcessTree(p)
                    }
                }
                try {
                    p.inputStream.bufferedReader().use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            ensureActive()
                            parseProgressLine(line)?.let { (pr, stage) -> onProgress(pr, stage) }
                        }
                    }
                    val code = p.waitFor()
                    ensureActive()
                    code
                } finally {
                    killer.cancel()
                }
            }
            runCatching { errThread.join(1000L) }

            if (exitCode == 137 || exitCode == 134) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "O sistema interrompeu o processo da IA por falta de memória RAM livre (código $exitCode). " +
                            "Feche abas do navegador ou use um modelo mais leve — seu projeto continua intacto!"
                    )
                )
            }

            if (resultFile.exists()) {
                val resp = DesktopAiWorkerMain.json.decodeFromString(
                    AiWorkerResponse.serializer(),
                    resultFile.readText(Charsets.UTF_8)
                )
                return@withContext if (resp.success) {
                    Result.success(resp)
                } else {
                    Result.failure(IllegalStateException(resp.errorMessage ?: "Erro no processamento de IA."))
                }
            }

            val errTail = synchronized(errLines) { errLines.filter { it.isNotBlank() }.takeLast(3) }
                .joinToString(" | ").ifBlank { "código $exitCode" }
            Result.failure(IllegalStateException("Falha ao executar processo isolado de IA ($errTail)."))
        } catch (ce: CancellationException) {
            proc?.let { killProcessTree(it) }
            throw ce
        } catch (t: Throwable) {
            proc?.let { killProcessTree(it) }
            Result.failure(IllegalStateException(t.message ?: "Erro ao executar IA."))
        } finally {
            proc?.let {
                killProcessTree(it)
                liveWorkers.remove(it)
            }
            runCatching { jobFile.delete() }
            runCatching { resultFile.delete() }
        }
    }

    // ---- Helper mappers from AiWorkerResponse back into shared-core domain models ----

    fun toStemSeparationData(resp: AiWorkerResponse): StemSeparationData {
        val variant = runCatching { ScNetModelVariant.valueOf(resp.stemsVariant ?: "") }
            .getOrDefault(ScNetModelVariant.SCNET_MOBILE_2_75S)
        return StemSeparationData(
            modelVariant = variant,
            keepOriginalAudio = resp.stemsKeepOriginal,
            vocals = SeparatedStem(StemKind.VOCALS, resp.stemsVocalsPath ?: ""),
            drums = SeparatedStem(StemKind.DRUMS, resp.stemsDrumsPath ?: ""),
            bass = SeparatedStem(StemKind.BASS, resp.stemsBassPath ?: ""),
            other = SeparatedStem(StemKind.OTHER, resp.stemsOtherPath ?: "")
        )
    }

    fun toCaptionSegments(resp: AiWorkerResponse): List<CaptionSegment> {
        val n = minOf(resp.captionStarts.size, resp.captionEnds.size, resp.captionTexts.size)
        return (0 until n).map { i -> CaptionSegment(resp.captionStarts[i], resp.captionEnds[i], resp.captionTexts[i]) }
    }

    fun toSilenceResult(targetId: String, resp: AiWorkerResponse): SilenceAnalysisResult {
        val n = minOf(resp.silenceKeepStarts.size, resp.silenceKeepEnds.size)
        val intervals = (0 until n).map { i -> SpeechInterval(resp.silenceKeepStarts[i], resp.silenceKeepEnds[i]) }
        return SilenceAnalysisResult(
            targetId = targetId,
            keepIntervals = intervals,
            silenceCount = resp.silenceCount,
            removedDurationMs = resp.silenceRemovedMs,
            totalSourceDurationMs = resp.silenceTotalDurMs
        )
    }

    fun toBeatResult(targetId: String, resp: AiWorkerResponse): BeatAnalysisResult =
        BeatAnalysisResult(targetId, resp.beatBpm, resp.beatTimesMs)

    fun toCutoutData(variant: BgRemovalModelVariant, bgMode: CutoutBackgroundMode, edgeSoftness: Float, trimStartMs: Long, resp: AiWorkerResponse): BackgroundCutoutData =
        BackgroundCutoutData(
            modelVariant = variant,
            isVideoSequence = resp.isVideoSequence,
            cutoutImagePath = resp.cutoutImagePath,
            blurredImagePath = resp.cutoutBlurPath,
            frameDir = resp.frameDir,
            frameFps = resp.frameFps.coerceAtLeast(8),
            frameCount = resp.frameCount,
            sourceTrimStartMs = trimStartMs,
            bgMode = bgMode,
            edgeSoftness = edgeSoftness,
            frameExt = resp.frameExt.ifBlank { "png" }
        )

    fun toRifeData(variant: RifeModelVariant, resp: AiWorkerResponse): RifeInterpolationData =
        RifeInterpolationData(
            modelVariant = variant,
            frameDir = resp.frameDir ?: "",
            outputFps = resp.frameFps.coerceAtLeast(24),
            frameCount = resp.frameCount,
            outputDurationMs = resp.outputDurationMs
        )

    fun toRelightData(variant: RelightDepthModelVariant, trimStartMs: Long, existing: RelightData?, resp: AiWorkerResponse): RelightData {
        val base = existing ?: RelightData()
        return base.copy(
            enabled = true,
            hasAiDepthMap = true,
            modelVariant = variant,
            isVideoSequence = resp.isVideoSequence,
            depthImagePath = resp.depthImagePath,
            frameDir = resp.frameDir,
            frameFps = resp.frameFps.coerceIn(12, 30),
            frameCount = resp.frameCount,
            startFrameIndex = 0,
            sourceTrimStartMs = trimStartMs
        )
    }

    fun toEnhanceData(variant: SuperResModelVariant, trimStartMs: Long, existing: VideoEnhanceData?, resp: AiWorkerResponse): VideoEnhanceData {
        val base = existing ?: VideoEnhanceData()
        return base.copy(
            enabled = true,
            upscaleVariant = variant,
            isVideoSequence = resp.isVideoSequence,
            upscaledImagePath = resp.upscaledImagePath,
            frameDir = resp.frameDir,
            frameFps = resp.frameFps.coerceIn(6, 24),
            frameCount = resp.frameCount,
            sourceTrimStartMs = trimStartMs,
            frameExt = resp.frameExt.ifBlank { "png" }
        )
    }

    fun toAutoReframeData(smoothness: ReframeSmoothness, framingMode: ReframeFramingMode, manualZoom: Float, resp: AiWorkerResponse): AutoReframeData {
        val n = minOf(resp.reframeKfTimes.size, resp.reframeKfX.size, resp.reframeKfY.size, resp.reframeKfZoom.size, resp.reframeKfConf.size)
        val kfs = (0 until n).map { i ->
            ReframeKeyframe(resp.reframeKfTimes[i], resp.reframeKfX[i], resp.reframeKfY[i], resp.reframeKfZoom[i], resp.reframeKfConf[i])
        }
        return AutoReframeData(
            enabled = true,
            smoothness = smoothness,
            framingMode = framingMode,
            manualZoomBoost = manualZoom.coerceIn(1f, 2f),
            keyframes = kfs,
            facesDetectedFrames = resp.reframeFacesDetected,
            totalAnalyzedFrames = resp.reframeTotalFrames
        )
    }

    /** JOB_TRACK response -> [ParticleTrackData] (points sorted by time; lists of unequal length are cut to the shortest). */
    fun toParticleTrackData(resp: AiWorkerResponse): ParticleTrackData {
        val n = minOf(
            minOf(resp.trackTimesMs.size, resp.trackX.size, resp.trackY.size),
            minOf(resp.trackSize.size, resp.trackAngleDeg.size, resp.trackConf.size)
        )
        val points = (0 until n).map { i ->
            ParticleTrackPoint(
                sourceTimeMs = resp.trackTimesMs[i],
                x = resp.trackX[i],
                y = resp.trackY[i],
                size = resp.trackSize[i],
                angleDeg = resp.trackAngleDeg[i],
                confidence = resp.trackConf[i]
            )
        }.sortedBy { it.sourceTimeMs }
        return ParticleTrackData(
            targetClipId = resp.trackTargetClipId,
            targetIsOverlay = resp.trackTargetIsOverlay,
            targetUri = resp.trackTargetUri.ifBlank { null },
            frameWidth = resp.trackFrameW,
            frameHeight = resp.trackFrameH,
            mode = runCatching { ParticleTrackMode.valueOf(resp.trackModeName) }.getOrDefault(ParticleTrackMode.OBJECT),
            anchor = runCatching { ParticleAnchor.valueOf(resp.trackAnchorName) }.getOrDefault(ParticleAnchor.POINT),
            referenceSize = resp.trackReferenceSize,
            points = points,
            followScale = resp.trackFollowScale,
            followRotation = resp.trackFollowRotation
        )
    }

    /** JOB_DETECT_HANDS response -> hands (isRight is null while the model is unsure). */
    fun toDetectedHands(resp: AiWorkerResponse): List<DetectedHand> {
        val stride = HandTrackMath.LANDMARK_COUNT * 2
        val n = minOf(resp.handScores.size, resp.handRightProbs.size, resp.handLandmarksUv.size / stride)
        return (0 until n).map { i ->
            val right = resp.handRightProbs[i]
            DetectedHand(
                score = resp.handScores[i],
                landmarksUv = FloatArray(stride) { k -> resp.handLandmarksUv[i * stride + k] },
                isRight = when {
                    right >= HANDEDNESS_SURE -> true
                    right <= 1f - HANDEDNESS_SURE -> false
                    else -> null
                }
            )
        }
    }

    /** The hand model's right-hand probability above this (or below 1 - this) is trusted. */
    private const val HANDEDNESS_SURE = 0.7f
}

/**
 * A worker JVM kept running between quick jobs of one kind (hand detection while the pick mode is open): the JVM start
 * and the model loading, most of a cold call, are paid once. Requests go one per line on the worker's stdin
 * ([DesktopAiWorkerMain.JOB_HANDS_SERVER]) and each answer comes back tagged with its request id, so an answer can never
 * be taken for another request's.
 *
 * - Cancelling a call returns at once; the worker finishes that request (a fraction of a second) and its answer is
 *   dropped.
 * - A call that takes longer than its timeout kills the worker; the next call starts a new one.
 * - The worker leaves by itself after [idleExitMs] without a request, when its stdin closes, or when the app is gone (it
 *   watches its parent); the app's exit hook kills it too.
 */
internal class WarmAiWorker(
    private val serverJobType: String,
    private val maxHeapMb: Int,
    private val extraJvmArgs: List<String>,
    private val idleExitMs: Long
) {
    private class WorkerGone : IllegalStateException("O processo de IA terminou antes de responder.")

    private inner class Connection(val process: Process, private val jobFile: File) {
        val pending = ConcurrentHashMap<Long, CompletableDeferred<AiWorkerResponse>>()
        @Volatile var alive = true
            private set
        private val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)

        init {
            Thread({ readAnswers() }, "edipro-warm-worker-out").apply {
                isDaemon = true
                start()
            }
            // Drained so a chatty worker never blocks on a full pipe.
            Thread({ runCatching { process.errorStream.copyTo(OutputStream.nullOutputStream()) } }, "edipro-warm-worker-err").apply {
                isDaemon = true
                start()
            }
        }

        /** Writes one request line; false when the worker is gone. */
        fun send(id: Long, request: AiWorkerRequest): Boolean = try {
            writer.write("$id|")
            writer.write(DesktopAiWorkerMain.json.encodeToString(AiWorkerRequest.serializer(), request))
            writer.newLine()
            writer.flush()
            true
        } catch (_: IOException) {
            false
        }

        private fun readAnswers() {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    if (!line.startsWith(DesktopAiWorkerMain.SERVER_RESULT_PREFIX)) return@forEachLine
                    val rest = line.substring(DesktopAiWorkerMain.SERVER_RESULT_PREFIX.length)
                    val bar = rest.indexOf('|')
                    val id = if (bar > 0) rest.substring(0, bar).toLongOrNull() else null
                    // No waiter: that call was cancelled, its answer is dropped.
                    val waiter = id?.let { pending.remove(it) } ?: return@forEachLine
                    runCatching { DesktopAiWorkerMain.json.decodeFromString(AiWorkerResponse.serializer(), rest.substring(bar + 1)) }
                        .onSuccess { waiter.complete(it) }
                        .onFailure { waiter.completeExceptionally(IllegalStateException("Resposta inválida do processo de IA.")) }
                }
            } catch (_: Throwable) {
                // The pipe closes when the worker leaves or is killed.
            } finally {
                alive = false
                DesktopAiWorkerClient.forgetWorker(process)
                runCatching { jobFile.delete() }
                val gone = WorkerGone()
                pending.values.forEach { it.completeExceptionally(gone) }
                pending.clear()
            }
        }

        fun kill() {
            alive = false
            DesktopAiWorkerClient.killProcessTree(process)
            runCatching { process.outputStream.close() }
        }
    }

    private val lock = Mutex()
    @Volatile private var connection: Connection? = null
    private val ids = AtomicLong()

    /** Pid of the running worker, if any (tests). */
    internal fun workerPid(): Long? = connection?.takeIf { it.alive && it.process.isAlive }?.process?.pid()

    /** Kills the running worker, if any. */
    internal suspend fun stop() {
        lock.withLock {
            connection?.kill()
            connection = null
        }
    }

    /**
     * Runs [request] in the warm worker, starting it when none runs. Null when no worker JVM can be started here (no java
     * binary or class path): the caller then runs the job another way.
     */
    suspend fun run(request: AiWorkerRequest, timeoutMs: Long): Result<AiWorkerResponse>? = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val id = ids.incrementAndGet()
            val waiter = CompletableDeferred<AiWorkerResponse>()
            val conn = lock.withLock {
                val c = connection?.takeIf { it.alive && it.process.isAlive }
                    ?: (start() ?: return@withContext null).also { connection = it }
                c.pending[id] = waiter
                if (c.send(id, request) && c.alive) {
                    c
                } else {
                    c.pending.remove(id)
                    c.kill()
                    connection = null
                    null
                }
            } ?: continue
            try {
                val resp = withTimeout(timeoutMs) { waiter.await() }
                return@withContext if (resp.success) {
                    Result.success(resp)
                } else {
                    Result.failure(IllegalStateException(resp.errorMessage ?: "Erro no processamento de IA."))
                }
            } catch (_: TimeoutCancellationException) {
                lock.withLock { if (connection === conn) connection = null }
                conn.kill()
                return@withContext Result.failure(IllegalStateException("O processo de IA demorou demais para responder."))
            } catch (gone: WorkerGone) {
                // It had just left (idle) or crashed: one more try with a new worker.
                lock.withLock { if (connection === conn) connection = null }
                if (attempt == 1) return@withContext Result.failure(gone)
            } finally {
                conn.pending.remove(id)
            }
        }
        Result.failure(IllegalStateException("Não foi possível iniciar o processo de IA."))
    }

    private fun start(): Connection? {
        val workDir = DesktopPaths.workerDir.apply { mkdirs() }
        val jobFile = File(workDir, "serve_${UUID.randomUUID()}.json")
        val cmd = DesktopAiWorkerClient.workerCommand(jobFile, maxHeapMb, extraJvmArgs) ?: return null
        val job = AiWorkerRequest(jobType = serverJobType, resultFilePath = "", serverIdleExitMs = idleExitMs)
        return try {
            jobFile.writeText(DesktopAiWorkerMain.json.encodeToString(AiWorkerRequest.serializer(), job), Charsets.UTF_8)
            val pb = ProcessBuilder(cmd).redirectErrorStream(false)
            pb.environment()["MALLOC_ARENA_MAX"] = "2"
            Connection(DesktopAiWorkerClient.startWorker(pb), jobFile)
        } catch (e: IOException) {
            runCatching { jobFile.delete() }
            null
        }
    }
}
