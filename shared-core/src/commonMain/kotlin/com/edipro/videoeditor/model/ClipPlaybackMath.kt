package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.sin

/**
 * Per-clip audio and video fades ("Fade de áudio" / "Fade de vídeo").
 *
 * Fades live on the OUTPUT timeline of the clip: `localMs = 0` is the first visible/audible instant of
 * the clip and `durationMs` is its effective (speed-adjusted) length.
 */
object ClipFadeMath {

    const val MAX_FADE_MS = 5_000L

    fun sanitizeFadeMs(ms: Long): Long = ms.coerceIn(0L, MAX_FADE_MS)

    /**
     * Fade lengths actually applied to a clip of [durationMs]. When fade-in + fade-out don't fit, both are
     * shrunk proportionally so the ramps meet instead of overlapping.
     */
    fun effectiveFades(durationMs: Long, fadeInMs: Long, fadeOutMs: Long): Pair<Long, Long> {
        val dur = durationMs.coerceAtLeast(0L)
        val fi = sanitizeFadeMs(fadeInMs)
        val fo = sanitizeFadeMs(fadeOutMs)
        val sum = fi + fo
        if (sum <= dur || sum == 0L) return fi to fo
        val scaledIn = (fi.toDouble() * dur.toDouble() / sum.toDouble()).toLong()
        return scaledIn to (dur - scaledIn)
    }

    /** Linear envelope 0..1 (1 = full level) at [localMs]; the shaping curves below are applied on top. */
    fun envelope(localMs: Double, durationMs: Double, fadeInMs: Double, fadeOutMs: Double): Double {
        if (fadeInMs <= 0.0 && fadeOutMs <= 0.0) return 1.0
        var level = 1.0
        if (fadeInMs > 0.0) {
            level = minOf(level, (localMs / fadeInMs).coerceIn(0.0, 1.0))
        }
        if (fadeOutMs > 0.0) {
            level = minOf(level, ((durationMs - localMs) / fadeOutMs).coerceIn(0.0, 1.0))
        }
        return level
    }

    fun envelope(localMs: Long, durationMs: Long, fadeInMs: Long, fadeOutMs: Long): Double {
        val (fi, fo) = effectiveFades(durationMs, fadeInMs, fadeOutMs)
        return envelope(localMs.toDouble(), durationMs.toDouble(), fi.toDouble(), fo.toDouble())
    }

    /** Equal-power (quarter sine) curve: perceived loudness rises evenly instead of jumping at the end. */
    fun equalPowerGain(level: Double): Float = sin(level.coerceIn(0.0, 1.0) * (PI / 2.0)).toFloat()

    /** Smoothstep curve for opacity: eases out of and into black without a visible kink. */
    fun smoothAlpha(level: Double): Float {
        val x = level.coerceIn(0.0, 1.0)
        return (x * x * (3.0 - 2.0 * x)).toFloat()
    }

    fun audioFadeGain(localMs: Long, durationMs: Long, fadeInMs: Long, fadeOutMs: Long): Float {
        if (fadeInMs <= 0L && fadeOutMs <= 0L) return 1f
        return equalPowerGain(envelope(localMs, durationMs, fadeInMs, fadeOutMs))
    }

    fun videoFadeAlpha(localMs: Long, durationMs: Long, fadeInMs: Long, fadeOutMs: Long): Float {
        if (fadeInMs <= 0L && fadeOutMs <= 0L) return 1f
        return smoothAlpha(envelope(localMs, durationMs, fadeInMs, fadeOutMs))
    }
}

/**
 * "Reverter clipe": playing a clip backwards.
 *
 * Speed automation keeps working in playback order ("progress" space: how far into the clip the playback
 * has advanced, measured in source ms). A reversed clip then reads the source at `raw - progress`, i.e.
 * source time `trimEnd - progress`, so durations, speed ramps and output-time keyframes are unchanged.
 */
object ReversePlaybackMath {

    /**
     * FFmpeg input seeking returns the first frame whose pts >= t (it rounds UP to a frame). Played
     * backwards that would start on a frame past `trimEnd` (none at the end of a file) and finish one frame
     * short of `trimStart`. Shifting reversed sampling back by about one frame (exact at 25 fps) makes the
     * reversed clip show the last frame first and the first frame last.
     */
    const val REVERSE_FRAME_GUARD_MS = 40L

    /** Source offset (relative to trimStart) shown at playback [progressOffsetMs]. Its own inverse. */
    fun sourceOffsetMs(progressOffsetMs: Long, rawDurationMs: Long, reversed: Boolean): Long {
        if (!reversed) return progressOffsetMs
        val raw = rawDurationMs.coerceAtLeast(0L)
        return (raw - progressOffsetMs).coerceIn(0L, raw)
    }

    fun progressOffsetMs(sourceOffsetMs: Long, rawDurationMs: Long, reversed: Boolean): Long =
        sourceOffsetMs(sourceOffsetMs, rawDurationMs, reversed)

    /** Absolute source timestamp to decode for a given source offset. */
    fun frameSampleTimeMs(trimStartMs: Long, trimEndMs: Long, sourceOffsetMs: Long, reversed: Boolean): Long {
        val t = trimStartMs + sourceOffsetMs
        if (!reversed) return t.coerceIn(trimStartMs, maxOf(trimStartMs, trimEndMs))
        val hi = maxOf(trimStartMs, trimEndMs - REVERSE_FRAME_GUARD_MS)
        return (t - REVERSE_FRAME_GUARD_MS).coerceIn(trimStartMs, hi)
    }

    /**
     * Maps a source range [startMs, endMs) (offsets relative to trimStart) to the playback-progress range
     * it occupies. Works both ways because the mapping is an involution.
     */
    fun mirrorRange(startMs: Long, endMs: Long, rawDurationMs: Long, reversed: Boolean): Pair<Long, Long> {
        if (!reversed) return startMs to endMs
        val raw = rawDurationMs.coerceAtLeast(0L)
        return (raw - endMs).coerceIn(0L, raw) to (raw - startMs).coerceIn(0L, raw)
    }

    data class SplitTrims(
        val firstTrimStartMs: Long,
        val firstTrimEndMs: Long,
        val secondTrimStartMs: Long,
        val secondTrimEndMs: Long
    )

    /**
     * Trim bounds of the two halves when a clip is split at playback [progressSplitOffsetMs].
     * The first half is always the one that plays first on the timeline.
     */
    fun splitTrims(trimStartMs: Long, trimEndMs: Long, progressSplitOffsetMs: Long, reversed: Boolean): SplitTrims {
        return if (!reversed) {
            val cut = trimStartMs + progressSplitOffsetMs
            SplitTrims(trimStartMs, cut, cut, trimEndMs)
        } else {
            val cut = trimEndMs - progressSplitOffsetMs
            SplitTrims(cut, trimEndMs, trimStartMs, cut)
        }
    }

    /**
     * Forward output time of the source frame a clip shows at local output time [localMs].
     *
     * Auto-Reframe keys are built by walking the speed curve forwards (the key at time T is for source
     * `speed.mapOutputToSourceMs(T)`). A forward clip already plays in that order. A reversed clip shows
     * source `raw - progress` (its speed curve runs in playback order), so it looks up the forward time of
     * that very frame: with speed ramps too, the camera follows the frame on screen (decoded, cutout,
     * upscaled or RIFE, which all show that same source frame; see [rifeLookupMs]).
     */
    fun forwardLookupMs(
        state: ProjectState,
        speed: SpeedAutomation,
        rawTrimDurationMs: Long,
        clipStartMs: Long,
        localMs: Long,
        reversed: Boolean
    ): Long {
        if (!reversed) return localMs
        val progress = state.mapOutputToSourceOffsetMs(speed, rawTrimDurationMs, clipStartMs, localMs)
        val src = sourceOffsetMs(progress, rawTrimDurationMs, true)
        return speed.mapSourceToOutputMs(src, rawTrimDurationMs, state.projectSpeed.baseSpeed)
    }

    /** Time to evaluate a main clip's Auto-Reframe at: see [forwardLookupMs]. */
    fun reframeLookupMs(state: ProjectState, clip: MainClip, clipStartMs: Long, localMs: Long): Long =
        forwardLookupMs(
            state, clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs,
            clip.reversed && clip.kind == MediaKind.VIDEO
        )

    /**
     * Speed curve to generate RIFE frames with. RIFE walks the curve in source order; a reversed clip's
     * curve runs in playback order, so it is mirrored (keyframe at progress p -> source raw - p): the
     * frames still run forwards through the source, but the interpolated ones now sit where the reversed
     * clip plays slowly, and the clip plays them backwards. Mark the result with
     * [RifeInterpolationData.mirroredForReverse].
     */
    fun rifeGenerationCurve(speed: SpeedAutomation, rawTrimDurationMs: Long, reversed: Boolean): SpeedAutomation {
        if (!reversed || speed.keyframes.isEmpty()) return speed
        val raw = rawTrimDurationMs.coerceAtLeast(0L)
        // Bound the curve to the trim first: keyframes past it (trimming keeps them) still shape the
        // speed inside it, so they must not be squashed onto the edge by the mirror.
        val bounded = speed.sliceForSourceRange(0L, raw)
        return bounded.copy(
            keyframes = bounded.keyframes
                .map { it.copy(sourceTimeMs = (raw - it.sourceTimeMs).coerceIn(0L, raw)) }
                .sortedBy { it.sourceTimeMs }
        )
    }

    /**
     * Time to look [rife] frames up at for local output time [localMs]. Frames made for the clip's current
     * direction play straight through (mirrored for a reversed clip). Frames made for the other direction
     * (the clip was reversed or un-reversed after RIFE ran) are looked up by the source frame playback
     * shows, so the picture stays right; run RIFE again for smooth interpolation in the new direction.
     */
    fun rifeLookupMs(
        state: ProjectState,
        rife: RifeInterpolationData,
        speed: SpeedAutomation,
        rawTrimDurationMs: Long,
        clipStartMs: Long,
        localMs: Long,
        reversed: Boolean
    ): Long {
        // Straight (time-based) playback of the sequence is exact unless a reversed clip sits under project
        // speed keyframes, which RIFE generation doesn't see (it only gets the project base speed); then the
        // source-based lookup below keeps the frame on the one playback shows. Forward clips keep time-based.
        if (reversed == rife.mirroredForReverse && (!reversed || state.projectSpeed.keyframes.isEmpty())) {
            return outputLookupMs(localMs, rife.outputDurationMs, reversed)
        }
        val progress = state.mapOutputToSourceOffsetMs(speed, rawTrimDurationMs, clipStartMs, localMs)
        val shownSrc = sourceOffsetMs(progress, rawTrimDurationMs, reversed)
        return rifeGenerationCurve(speed, rawTrimDurationMs, rife.mirroredForReverse)
            .mapSourceToOutputMs(shownSrc, rawTrimDurationMs, state.projectSpeed.baseSpeed)
    }

    /**
     * RIFE frames for the part of a clip covering local output [offsetMs, offsetMs + lengthMs) of
     * [totalOutputMs], when the clip is split, frozen or jump-cut. Frames made for the clip's direction
     * are a straight run in playback order, so each part keeps its window (mirrored for a reversed clip).
     * So do frames of a constant-speed clip, where both directions are linear. Frames made for the other
     * direction of a clip with a speed ramp map onto no single window, so the part drops them instead of
     * showing frames from outside its own trim (RIFE can be run again on it).
     */
    fun slicedRifeFrames(
        rife: RifeInterpolationData?,
        speed: SpeedAutomation,
        reversed: Boolean,
        offsetMs: Long,
        lengthMs: Long,
        totalOutputMs: Long
    ): RifeInterpolationData? {
        if (rife == null) return null
        if (cutDropsRife(rife, speed, reversed)) return null
        return rife.sliceForOutputRange(outputSliceStartMs(offsetMs, lengthMs, totalOutputMs, reversed), lengthMs)
    }

    /** True when cutting this clip drops its RIFE frames (see [slicedRifeFrames]). */
    fun cutDropsRife(rife: RifeInterpolationData?, speed: SpeedAutomation, reversed: Boolean): Boolean =
        rife != null && speed.keyframes.isNotEmpty() && reversed != rife.mirroredForReverse

    const val RIFE_DROPPED_NOTE = " O RIFE deste clipe (gerado antes de mudar o Reverso, com rampa de velocidade) saiu das partes: gere de novo se quiser."

    /** Lookup time into caches indexed by forward output time (e.g. RIFE frames). */
    fun outputLookupMs(localOutputMs: Long, totalOutputMs: Long, reversed: Boolean): Long {
        if (!reversed) return localOutputMs
        return (totalOutputMs - 1L - localOutputMs).coerceIn(0L, (totalOutputMs - 1L).coerceAtLeast(0L))
    }

    /** Start of the forward-output slice that a reversed part covering [offsetMs, offsetMs + lengthMs) needs. */
    fun outputSliceStartMs(offsetMs: Long, lengthMs: Long, totalOutputMs: Long, reversed: Boolean): Long {
        if (!reversed) return offsetMs
        return (totalOutputMs - offsetMs - lengthMs).coerceAtLeast(0L)
    }

    /** In-place reversal of interleaved PCM frames ([channels] samples per frame). */
    fun reverseInterleavedFrames(pcm: FloatArray, channels: Int) {
        val ch = channels.coerceAtLeast(1)
        val frames = pcm.size / ch
        var a = 0
        var b = frames - 1
        while (a < b) {
            val ia = a * ch
            val ib = b * ch
            for (c in 0 until ch) {
                val tmp = pcm[ia + c]
                pcm[ia + c] = pcm[ib + c]
                pcm[ib + c] = tmp
            }
            a++
            b--
        }
    }
}

// Fade bookkeeping when one clip becomes several: the fade-in belongs to the part that plays first and
// the fade-out to the part that plays last; inner cuts get no fade.

fun MainClip.withFadesForFirstPart(partOutputMs: Long): MainClip = copy(
    audioFadeInMs = audioFadeInMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    audioFadeOutMs = 0L,
    videoFadeInMs = videoFadeInMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    videoFadeOutMs = 0L
)

fun MainClip.withFadesForLastPart(partOutputMs: Long): MainClip = copy(
    audioFadeInMs = 0L,
    audioFadeOutMs = audioFadeOutMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    videoFadeInMs = 0L,
    videoFadeOutMs = videoFadeOutMs.coerceAtMost(partOutputMs.coerceAtLeast(0L))
)

fun MainClip.withFadesForPart(index: Int, count: Int, partOutputMs: Long): MainClip {
    if (count <= 1) return this
    return when (index) {
        0 -> withFadesForFirstPart(partOutputMs)
        count - 1 -> withFadesForLastPart(partOutputMs)
        else -> copy(audioFadeInMs = 0L, audioFadeOutMs = 0L, videoFadeInMs = 0L, videoFadeOutMs = 0L)
    }
}

fun OverlayItem.withFadesForFirstPart(partOutputMs: Long): OverlayItem = copy(
    audioFadeInMs = audioFadeInMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    audioFadeOutMs = 0L,
    videoFadeInMs = videoFadeInMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    videoFadeOutMs = 0L
)

fun OverlayItem.withFadesForLastPart(partOutputMs: Long): OverlayItem = copy(
    audioFadeInMs = 0L,
    audioFadeOutMs = audioFadeOutMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    videoFadeInMs = 0L,
    videoFadeOutMs = videoFadeOutMs.coerceAtMost(partOutputMs.coerceAtLeast(0L))
)

fun OverlayItem.withFadesForPart(index: Int, count: Int, partOutputMs: Long): OverlayItem {
    if (count <= 1) return this
    return when (index) {
        0 -> withFadesForFirstPart(partOutputMs)
        count - 1 -> withFadesForLastPart(partOutputMs)
        else -> copy(audioFadeInMs = 0L, audioFadeOutMs = 0L, videoFadeInMs = 0L, videoFadeOutMs = 0L)
    }
}

fun AudioClip.withFadesForFirstPart(partOutputMs: Long): AudioClip = copy(
    audioFadeInMs = audioFadeInMs.coerceAtMost(partOutputMs.coerceAtLeast(0L)),
    audioFadeOutMs = 0L
)

fun AudioClip.withFadesForLastPart(partOutputMs: Long): AudioClip = copy(
    audioFadeInMs = 0L,
    audioFadeOutMs = audioFadeOutMs.coerceAtMost(partOutputMs.coerceAtLeast(0L))
)

fun AudioClip.withFadesForPart(index: Int, count: Int, partOutputMs: Long): AudioClip {
    if (count <= 1) return this
    return when (index) {
        0 -> withFadesForFirstPart(partOutputMs)
        count - 1 -> withFadesForLastPart(partOutputMs)
        else -> copy(audioFadeInMs = 0L, audioFadeOutMs = 0L)
    }
}

/**
 * Platforms whose players can't play video backwards yet (Android) use this to refuse edits that would
 * cut a reversed clip: the shared split/freeze/jump-cut math mirrors trims for reversed clips, which only
 * matches what the user sees when the preview also plays them backwards.
 */
object ReversedClipGuard {

    const val UNSUPPORTED_EDIT_MESSAGE =
        "Este clipe está em Reverso (feito no EdiPRO Desktop). O celular ainda não toca vídeo de trás para frente: divida, congele ou corte esse clipe no PC."

    /** True when [after] changed or removed any reversed video clip/layer of [before]. */
    fun editTouchesReversedClip(before: ProjectState, after: ProjectState): Boolean {
        val reversedMain = before.mainClips.filter { it.reversed && it.kind == MediaKind.VIDEO }
        if (reversedMain.isNotEmpty()) {
            val afterMain = after.mainClips.associateBy { it.id }
            if (reversedMain.any { afterMain[it.id] != it }) return true
        }
        val reversedItems = before.overlayTracks.flatMap { it.items }.filter { it.reversed && it.type == OverlayType.VIDEO }
        if (reversedItems.isNotEmpty()) {
            val afterItems = after.overlayTracks.flatMap { it.items }.associateBy { it.id }
            if (reversedItems.any { afterItems[it.id] != it }) return true
        }
        return false
    }

    /** True when the project uses clip functions that only the desktop renders today (reverse, fades). */
    fun usesDesktopOnlyClipFunctions(state: ProjectState): Boolean {
        val main = state.mainClips.any {
            (it.reversed && it.kind == MediaKind.VIDEO) || it.audioFadeInMs > 0L || it.audioFadeOutMs > 0L ||
                it.videoFadeInMs > 0L || it.videoFadeOutMs > 0L
        }
        if (main) return true
        val overlays = state.overlayTracks.any { t ->
            t.items.any {
                (it.reversed && it.type == OverlayType.VIDEO) || it.audioFadeInMs > 0L || it.audioFadeOutMs > 0L ||
                    it.videoFadeInMs > 0L || it.videoFadeOutMs > 0L
            }
        }
        if (overlays) return true
        return state.audioClips.any { it.audioFadeInMs > 0L || it.audioFadeOutMs > 0L }
    }
}
