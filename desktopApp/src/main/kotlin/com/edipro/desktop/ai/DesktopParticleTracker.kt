package com.edipro.desktop.ai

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
 * The work runs in the isolated AI worker JVM. Cancelling the calling coroutine stops the worker and its FFmpeg
 * child.
 */
class DesktopParticleTracker(private val models: DesktopModelManager) {

    /** Tracks [req] over its range. The result is a complete [ParticleTrackData], ready to store on the emitter. */
    suspend fun track(req: ParticleTrackRequest, onProgress: (Float, String) -> Unit): Result<ParticleTrackData> =
        Result.failure(UnsupportedOperationException("O rastreamento ainda não está disponível nesta versão."))

    /** Hands visible in ONE frame (palm detection plus landmarks), used to highlight them before the click. */
    suspend fun detectHands(sourceFilePath: String, isVideo: Boolean, sourceMs: Long): Result<List<DetectedHand>> =
        Result.failure(UnsupportedOperationException("A detecção de mãos ainda não está disponível nesta versão."))
}
