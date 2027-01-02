package com.edipro.desktop.ai

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.videoeditor.model.ParticleTrackData

/** How the tracker chooses what to follow: by itself (a hand when the click lands on one), or forced. */
enum class ParticleTrackModeHint { AUTO, HAND, OBJECT }

/**
 * What to track: the spot clicked on one clip, followed over the source range that clip uses.
 *
 * @property sourceFilePath local file of the clip (no `file://`).
 * @property rangeStartMs absolute media time where tracking starts (the clip's used source range).
 * @property rangeEndMs absolute media time where tracking ends.
 * @property seedSourceMs absolute media time of the frame that was clicked.
 * @property seedU clicked point in the raw auto-rotated source frame, 0..1 (x).
 * @property seedV clicked point in the raw auto-rotated source frame, 0..1 (y).
 */
data class ParticleTrackRequest(
    val sourceFilePath: String,
    val isVideo: Boolean,
    val targetClipId: String,
    val targetUri: String,
    val targetIsOverlay: Boolean,
    val rangeStartMs: Long,
    val rangeEndMs: Long,
    val seedSourceMs: Long,
    val seedU: Float,
    val seedV: Float,
    val modeHint: ParticleTrackModeHint = ParticleTrackModeHint.AUTO
)

/**
 * A hand found in one frame.
 *
 * @property landmarksUv the 21 MediaPipe hand landmarks as x0, y0, x1, y1, … in raw auto-rotated source uv (0..1).
 * @property isRight handedness when the model reports it.
 */
class DetectedHand(
    val score: Float,
    val landmarksUv: FloatArray,
    val isRight: Boolean? = null
)

/**
 * Follows a hand or an object through a clip so a particle emitter can stick to it.
 *
 * The work runs in isolated AI worker JVMs. Cancelling [track] stops its worker and FFmpeg at once. [detectHands] runs in
 * one warm worker shared by the whole app (it leaves by itself after a while without calls), so the pick mode's calls
 * skip the JVM start and the model loading; cancelling one returns at once and its late answer is dropped.
 */
class DesktopParticleTracker(private val models: DesktopModelManager) {

    /** Tracks [req] over its range. The result is a complete [ParticleTrackData], ready to store on the emitter. */
    suspend fun track(req: ParticleTrackRequest, onProgress: (Float, String) -> Unit): Result<ParticleTrackData> {
        val file = DesktopMediaEngine.resolveLocalFile(req.sourceFilePath)
        if (!file.isFile) return Result.failure(IllegalStateException("O arquivo do clipe não foi encontrado: ${file.name}"))
        if (req.modeHint == ParticleTrackModeHint.HAND && !models.isHandTrackerReady()) {
            return Result.failure(IllegalStateException(DesktopModelManager.HAND_MODELS_MISSING_MESSAGE))
        }
        val request = AiWorkerRequest(
            jobType = DesktopAiWorkerMain.JOB_TRACK,
            resultFilePath = "",
            clipId = req.targetClipId,
            sourceFilePath = file.absolutePath,
            isVideo = req.isVideo,
            trimStartMs = req.rangeStartMs,
            trimEndMs = req.rangeEndMs,
            trackModeHintName = req.modeHint.name,
            trackSeedU = req.seedU,
            trackSeedV = req.seedV,
            trackSeedSourceMs = req.seedSourceMs,
            trackTargetUri = req.targetUri,
            trackTargetIsOverlay = req.targetIsOverlay
        )
        return DesktopAiWorkerClient.runIsolatedJob(request, TRACK_HEAP_MB, onProgress).mapCatching { resp ->
            DesktopAiWorkerClient.toParticleTrackData(resp).also {
                if (it.points.isEmpty()) throw IllegalStateException("O rastreamento não encontrou o ponto clicado.")
            }
        }
    }

    /** Hands visible in ONE frame (palm detection plus landmarks), used to highlight them before the click. */
    suspend fun detectHands(sourceFilePath: String, isVideo: Boolean, sourceMs: Long): Result<List<DetectedHand>> {
        val file = DesktopMediaEngine.resolveLocalFile(sourceFilePath)
        if (!file.isFile) return Result.failure(IllegalStateException("O arquivo do clipe não foi encontrado: ${file.name}"))
        if (!models.isHandTrackerReady()) {
            return Result.failure(IllegalStateException(DesktopModelManager.HAND_MODELS_MISSING_MESSAGE))
        }
        val request = AiWorkerRequest(
            jobType = DesktopAiWorkerMain.JOB_DETECT_HANDS,
            resultFilePath = "",
            sourceFilePath = file.absolutePath,
            isVideo = isVideo,
            trackSeedSourceMs = sourceMs.coerceAtLeast(0L)
        )
        val result = warmHands.run(request, DETECT_TIMEOUT_MS)
            ?: DesktopAiWorkerClient.runIsolatedJob(request, DETECT_HEAP_MB, QUICK_JOB_JVM_ARGS) { _, _ -> }
        return result.mapCatching { DesktopAiWorkerClient.toDetectedHands(it) }
    }

    internal companion object {
        /** Frames are streamed, never all held: 1 GB of heap is plenty even for long clips. */
        private const val TRACK_HEAP_MB = 1024
        private const val DETECT_HEAP_MB = 512
        /** Small jobs: a JVM that starts fast beats one that runs fast. */
        private val QUICK_JOB_JVM_ARGS = listOf("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-Xshare:auto")
        /** One frame takes well under a second; a call this long means the worker hangs (it is then replaced). */
        private const val DETECT_TIMEOUT_MS = 30_000L
        /** The warm worker leaves after this long without a call (the pick mode calls on every new frame). */
        private const val WARM_IDLE_EXIT_MS = 90_000L

        /** The app's warm hand-detection worker. */
        internal val warmHands = WarmAiWorker(DesktopAiWorkerMain.JOB_HANDS_SERVER, DETECT_HEAP_MB, QUICK_JOB_JVM_ARGS, WARM_IDLE_EXIT_MS)
    }
}
