package com.edipro.videoeditor.model

import com.edipro.videoeditor.platform.currentEpochMs
import com.edipro.videoeditor.platform.newEdiId
import com.edipro.videoeditor.platform.pad5


sealed interface SplitOutcome {
    data class Success(val updatedState: ProjectState, val message: String) : SplitOutcome
    data class Rejected(val message: String) : SplitOutcome
}

/**
 * Pure, speed-aware clip splitting logic for Main Track clips, Audio Track clips, and Layer Track overlays.
 *
 * Crucially distinguishes between:
 *  - Timeline (output) offsets: playheadMs - clipStartMs (stretched/compressed by clip + project speed)
 *  - Source media bounds: trimStartMs..trimEndMs (unscaled source video/audio timestamps)
 *
 * Always guarantees strict invariants (`0 <= trimStartMs < trimEndMs`) so splitting slowed-down
 * or keyframe-ramped videos cuts at the exact visible frame under the playhead and never crashes.
 */
object ClipSplitHelper {

    const val MIN_OUTPUT_SPLIT_MS = 120L
    const val MIN_SOURCE_SLICE_MS = 80L

    fun splitAtPlayhead(state: ProjectState): SplitOutcome {
        val playhead = state.playheadMs
        return when (val sel = state.selection) {
            is SelectionTarget.MainClipTarget -> {
                val idx = state.mainClips.indexOfFirst { it.id == sel.clipId }
                if (idx >= 0) {
                    val clip = state.mainClips[idx]
                    val clipStart = state.mainClipStartMs(clip.id)
                    val clipOutDur = state.effectiveDurationMs(clip, clipStart)
                    if (playhead in (clipStart + 1L) until (clipStart + clipOutDur)) {
                        return splitMainClipByIndex(state, idx, clipStart, playhead)
                    }
                }
                // UX convenience: if user moved the playhead onto another main clip after a previous split,
                // split the main clip currently under the playhead instead of failing silently.
                splitActiveMainClip(state, playhead)
            }

            is SelectionTarget.AudioClipTarget -> {
                val idx = state.audioClips.indexOfFirst { it.id == sel.clipId }
                if (idx < 0) return SplitOutcome.Rejected("Selecione um clipe na timeline para recortar.")
                splitAudioClipByIndex(state, idx, playhead)
            }

            is SelectionTarget.OverlayItemTarget -> {
                val track = state.overlayTracks.firstOrNull { it.id == sel.trackId }
                    ?: return SplitOutcome.Rejected("Selecione um item na timeline para recortar.")
                val idx = track.items.indexOfFirst { it.id == sel.itemId }
                if (idx < 0) return SplitOutcome.Rejected("Selecione um item na timeline para recortar.")
                splitOverlayItemByIndex(state, track, idx, playhead)
            }

            else -> splitActiveMainClip(state, playhead)
        }
    }

    private fun splitActiveMainClip(state: ProjectState, playhead: Long): SplitOutcome {
        val active = state.activeMainClipAt(playhead)
            ?: return SplitOutcome.Rejected("Posicione a agulha branca dentro do clipe para dividir.")
        val idx = state.mainClips.indexOfFirst { it.id == active.first.id }
        if (idx < 0) return SplitOutcome.Rejected("Selecione um clipe na timeline para recortar.")
        return splitMainClipByIndex(state, idx, active.second, playhead)
    }

    private fun splitMainClipByIndex(
        state: ProjectState,
        idx: Int,
        clipStart: Long,
        playhead: Long
    ): SplitOutcome {
        val clip = state.mainClips[idx]
        val safeTrimStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
        val safeTrimEnd = maxOf(clip.trimStartMs, clip.trimEndMs)
        val rawDuration = safeTrimEnd - safeTrimStart
        val clipOutDur = state.effectiveDurationMs(clip, clipStart)
        val splitOffsetOut = playhead - clipStart

        if (splitOffsetOut < MIN_OUTPUT_SPLIT_MS || splitOffsetOut > clipOutDur - MIN_OUTPUT_SPLIT_MS) {
            return SplitOutcome.Rejected("Posicione a agulha branca dentro do clipe para dividir.")
        }

        val sourceSplitOffset = if (clip.kind == MediaKind.VIDEO) {
            state.mapOutputToSourceOffsetMs(
                clipSpeed = clip.speedAutomation,
                rawSourceDurationMs = rawDuration,
                clipStartMs = clipStart,
                localOutputMs = splitOffsetOut
            )
        } else {
            splitOffsetOut
        }

        if (rawDuration < MIN_SOURCE_SLICE_MS * 2L ||
            sourceSplitOffset < MIN_SOURCE_SLICE_MS ||
            sourceSplitOffset > rawDuration - MIN_SOURCE_SLICE_MS
        ) {
            return SplitOutcome.Rejected("Trecho muito curto para dividir neste ponto.")
        }

        val splitSourceMs = safeTrimStart + sourceSplitOffset
        val secondSourceDuration = safeTrimEnd - splitSourceMs
        val secondOutDuration = (clipOutDur - splitOffsetOut).coerceAtLeast(40L)

        val firstSpeed = if (clip.kind == MediaKind.VIDEO) {
            clip.speedAutomation.sliceForSourceRange(0L, sourceSplitOffset)
        } else {
            clip.speedAutomation
        }
        val secondSpeed = if (clip.kind == MediaKind.VIDEO) {
            clip.speedAutomation.sliceForSourceRange(sourceSplitOffset, secondSourceDuration)
        } else {
            clip.speedAutomation
        }

        // Reversed clips: the part that plays first holds the END of the source range.
        val rev = clip.reversed && clip.kind == MediaKind.VIDEO
        val trims = ReversePlaybackMath.splitTrims(safeTrimStart, safeTrimEnd, sourceSplitOffset, rev)
        val reframeProjMult = state.projectSpeed.baseSpeed

        val firstPart = clip.copy(
            trimStartMs = trims.firstTrimStartMs,
            trimEndMs = trims.firstTrimEndMs,
            speedAutomation = firstSpeed,
            volumeAutomation = clip.volumeAutomation.sliceForClip(0L, splitOffsetOut),
            stems = clip.stems?.sliceForClip(0L, splitOffsetOut),
            rifeFrames = ReversePlaybackMath.slicedRifeFrames(clip.rifeFrames, clip.speedAutomation, rev, 0L, splitOffsetOut, clipOutDur),
            relight = clip.relight?.sliceForClip(0L, splitOffsetOut),
            reframe = if (rev) {
                clip.reframe?.rekeyForSourcePart(
                    clip.speedAutomation, rawDuration, firstSpeed,
                    trims.firstTrimStartMs - safeTrimStart, trims.firstTrimEndMs - safeTrimStart, reframeProjMult
                )
            } else clip.reframe?.sliceForClip(0L, splitOffsetOut),
            transform = clip.transform.sliceForClip(0L, splitOffsetOut),
            transitionOut = null
        ).withFadesForFirstPart(splitOffsetOut)

        val secondPart = clip.copy(
            id = newEdiId(),
            trimStartMs = trims.secondTrimStartMs,
            trimEndMs = trims.secondTrimEndMs,
            speedAutomation = secondSpeed,
            volumeAutomation = clip.volumeAutomation.sliceForClip(splitOffsetOut, secondOutDuration),
            stems = clip.stems?.sliceForClip(splitOffsetOut, secondOutDuration),
            rifeFrames = ReversePlaybackMath.slicedRifeFrames(clip.rifeFrames, clip.speedAutomation, rev, splitOffsetOut, secondOutDuration, clipOutDur),
            relight = clip.relight?.sliceForClip(splitOffsetOut, secondOutDuration),
            reframe = if (rev) {
                clip.reframe?.rekeyForSourcePart(
                    clip.speedAutomation, rawDuration, secondSpeed,
                    trims.secondTrimStartMs - safeTrimStart, trims.secondTrimEndMs - safeTrimStart, reframeProjMult
                )
            } else clip.reframe?.sliceForClip(splitOffsetOut, secondOutDuration),
            transform = clip.transform.sliceForClip(splitOffsetOut, secondOutDuration),
            transitionOut = clip.transitionOut
        ).withFadesForLastPart(secondOutDuration)

        val mutable = state.mainClips.toMutableList()
        mutable[idx] = firstPart
        mutable.add(idx + 1, secondPart)

        return SplitOutcome.Success(
            updatedState = state.copy(
                mainClips = mutable,
                selection = SelectionTarget.MainClipTarget(secondPart.id)
            ),
            message = "Clipe dividido!" +
                if (ReversePlaybackMath.cutDropsRife(clip.rifeFrames, clip.speedAutomation, rev)) ReversePlaybackMath.RIFE_DROPPED_NOTE else ""
        )
    }

    private fun splitAudioClipByIndex(
        state: ProjectState,
        idx: Int,
        playhead: Long
    ): SplitOutcome {
        val clip = state.audioClips[idx]
        val safeTrimStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
        val safeTrimEnd = maxOf(clip.trimStartMs, clip.trimEndMs)
        val rawDuration = safeTrimEnd - safeTrimStart
        val splitOffset = playhead - clip.startMs

        if (rawDuration < MIN_SOURCE_SLICE_MS * 2L ||
            splitOffset < MIN_OUTPUT_SPLIT_MS ||
            splitOffset > rawDuration - MIN_OUTPUT_SPLIT_MS
        ) {
            return SplitOutcome.Rejected("Posicione a agulha dentro do áudio para dividir.")
        }

        val splitSourceMs = safeTrimStart + splitOffset
        val secondDuration = safeTrimEnd - splitSourceMs

        val firstPart = clip.copy(
            trimStartMs = safeTrimStart,
            trimEndMs = splitSourceMs,
            volumeAutomation = clip.volumeAutomation.sliceForClip(0L, splitOffset),
            stems = clip.stems?.sliceForClip(0L, splitOffset)
        ).withFadesForFirstPart(splitOffset)
        val secondPart = clip.copy(
            id = newEdiId(),
            startMs = clip.startMs + splitOffset,
            trimStartMs = splitSourceMs,
            trimEndMs = safeTrimEnd,
            volumeAutomation = clip.volumeAutomation.sliceForClip(splitOffset, secondDuration),
            stems = clip.stems?.sliceForClip(splitOffset, secondDuration)
        ).withFadesForLastPart(secondDuration)

        val mutable = state.audioClips.toMutableList()
        mutable[idx] = firstPart
        mutable.add(idx + 1, secondPart)

        return SplitOutcome.Success(
            updatedState = state.copy(
                audioClips = mutable,
                selection = SelectionTarget.AudioClipTarget(secondPart.id)
            ),
            message = "Áudio dividido!"
        )
    }

    private fun splitOverlayItemByIndex(
        state: ProjectState,
        track: OverlayTrack,
        idx: Int,
        playhead: Long
    ): SplitOutcome {
        val item = track.items[idx]
        val safeTrimStart = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
        val safeTrimEnd = maxOf(item.trimStartMs, item.trimEndMs)
        val rawDuration = safeTrimEnd - safeTrimStart
        val itemOutDur = state.effectiveDurationMs(item)
        val splitOffsetOut = playhead - item.startMs

        if (splitOffsetOut < MIN_OUTPUT_SPLIT_MS || splitOffsetOut > itemOutDur - MIN_OUTPUT_SPLIT_MS) {
            return SplitOutcome.Rejected("Posicione a agulha dentro do item da camada para dividir.")
        }

        val sourceSplitOffset = if (item.type == OverlayType.VIDEO) {
            state.mapOutputToSourceOffsetMs(
                clipSpeed = item.speedAutomation,
                rawSourceDurationMs = rawDuration,
                clipStartMs = item.startMs,
                localOutputMs = splitOffsetOut
            )
        } else {
            splitOffsetOut
        }

        if (rawDuration < MIN_SOURCE_SLICE_MS * 2L ||
            sourceSplitOffset < MIN_SOURCE_SLICE_MS ||
            sourceSplitOffset > rawDuration - MIN_SOURCE_SLICE_MS
        ) {
            return SplitOutcome.Rejected("Trecho da camada muito curto para dividir neste ponto.")
        }

        val splitSourceMs = safeTrimStart + sourceSplitOffset
        val secondSourceDuration = safeTrimEnd - splitSourceMs
        val secondOutDuration = (itemOutDur - splitOffsetOut).coerceAtLeast(40L)

        val firstSpeed = if (item.type == OverlayType.VIDEO) {
            item.speedAutomation.sliceForSourceRange(0L, sourceSplitOffset)
        } else {
            item.speedAutomation
        }
        val secondSpeed = if (item.type == OverlayType.VIDEO) {
            item.speedAutomation.sliceForSourceRange(sourceSplitOffset, secondSourceDuration)
        } else {
            item.speedAutomation
        }

        val rev = item.reversed && item.type == OverlayType.VIDEO
        val trims = ReversePlaybackMath.splitTrims(safeTrimStart, safeTrimEnd, sourceSplitOffset, rev)

        val firstPart = item.copy(
            trimStartMs = trims.firstTrimStartMs,
            trimEndMs = trims.firstTrimEndMs,
            speedAutomation = firstSpeed,
            volumeAutomation = item.volumeAutomation.sliceForClip(0L, splitOffsetOut),
            stems = item.stems?.sliceForClip(0L, splitOffsetOut),
            rifeFrames = ReversePlaybackMath.slicedRifeFrames(item.rifeFrames, item.speedAutomation, rev, 0L, splitOffsetOut, itemOutDur),
            relight = item.relight?.sliceForClip(0L, splitOffsetOut),
            transform = item.resolvedTransform().sliceForClip(0L, splitOffsetOut),
            animation = item.animation.copy(outType = OverlayInOutAnimType.NONE)
        ).withFadesForFirstPart(splitOffsetOut)
        val secondPart = item.copy(
            id = newEdiId(),
            startMs = item.startMs + splitOffsetOut,
            trimStartMs = trims.secondTrimStartMs,
            trimEndMs = trims.secondTrimEndMs,
            speedAutomation = secondSpeed,
            volumeAutomation = item.volumeAutomation.sliceForClip(splitOffsetOut, secondOutDuration),
            stems = item.stems?.sliceForClip(splitOffsetOut, secondOutDuration),
            rifeFrames = ReversePlaybackMath.slicedRifeFrames(item.rifeFrames, item.speedAutomation, rev, splitOffsetOut, secondOutDuration, itemOutDur),
            relight = item.relight?.sliceForClip(splitOffsetOut, secondOutDuration),
            transform = item.resolvedTransform().sliceForClip(splitOffsetOut, secondOutDuration),
            animation = item.animation.copy(inType = OverlayInOutAnimType.NONE)
        ).withFadesForLastPart(secondOutDuration)

        val updatedTracks = state.overlayTracks.map { t ->
            if (t.id == track.id) {
                val items = t.items.toMutableList()
                items[idx] = firstPart
                items.add(idx + 1, secondPart)
                t.copy(items = items)
            } else {
                t
            }
        }

        return SplitOutcome.Success(
            updatedState = state.copy(
                overlayTracks = updatedTracks,
                selection = SelectionTarget.OverlayItemTarget(track.id, secondPart.id)
            ),
            message = "Camada dividida!" +
                if (ReversePlaybackMath.cutDropsRife(item.rifeFrames, item.speedAutomation, rev)) ReversePlaybackMath.RIFE_DROPPED_NOTE else ""
        )
    }

    /**
     * Slices a target clip ([MainClip], [AudioClip], or video [OverlayItem]) according to Silero VAD
     * [keepSourceRanges] (offsets in ms relative to `clip.trimStartMs`).
     *
     * - When [removeSilences] is `true`, silent gaps are removed and kept speech segments are packed
     *   back-to-back (automatic YouTube/Reels jump-cut).
     * - When [removeSilences] is `false`, cuts are inserted at every speech/silence boundary while
     *   preserving all segments so the user can review pauses manually.
     */
    fun applyJumpCutKeepRanges(
        state: ProjectState,
        targetId: String,
        keepSourceRanges: List<SpeechInterval>,
        removeSilences: Boolean = true
    ): SplitOutcome {
        val mainIdx = state.mainClips.indexOfFirst { it.id == targetId }
        if (mainIdx >= 0) {
            return sliceMainClipByRanges(state, mainIdx, keepSourceRanges, removeSilences)
        }
        val audioIdx = state.audioClips.indexOfFirst { it.id == targetId }
        if (audioIdx >= 0) {
            return sliceAudioClipByRanges(state, audioIdx, keepSourceRanges, removeSilences)
        }
        for (track in state.overlayTracks) {
            val itemIdx = track.items.indexOfFirst { it.id == targetId }
            if (itemIdx >= 0) {
                return sliceOverlayItemByRanges(state, track, itemIdx, keepSourceRanges, removeSilences)
            }
        }
        return SplitOutcome.Rejected("Clipe alvo não encontrado na timeline.")
    }

    /**
     * Batch-splits Main Track clips at every beat timestamp in [timelinePointsMs],
     * automatically skipping beats too close to clip boundaries or previous cuts.
     */
    fun splitMainTrackAtTimelinePoints(
        state: ProjectState,
        timelinePointsMs: List<Long>
    ): SplitOutcome {
        if (state.mainClips.isEmpty()) {
            return SplitOutcome.Rejected("Adicione um vídeo na faixa principal para cortar nas batidas.")
        }
        val sortedPoints = timelinePointsMs.filter { it > 0L }.distinct().sorted()
        if (sortedPoints.isEmpty()) {
            return SplitOutcome.Rejected("Nenhuma batida detectada para realizar cortes.")
        }

        var working = state
        var cutsMade = 0
        for (pt in sortedPoints) {
            when (val res = splitActiveMainClip(working, pt)) {
                is SplitOutcome.Success -> {
                    working = res.updatedState
                    cutsMade++
                }
                is SplitOutcome.Rejected -> Unit
            }
        }
        return if (cutsMade > 0) {
            SplitOutcome.Success(
                updatedState = working,
                message = "$cutsMade cortes criados no ritmo das batidas!"
            )
        } else {
            SplitOutcome.Rejected("As batidas ficaram muito próximas das bordas do clipe para cortar.")
        }
    }

    /** Source-offset slices re-expressed in playback order (mirrored and re-sorted for reversed clips). */
    private fun toPlaybackOrder(slices: List<SpeechInterval>, rawDuration: Long, reversed: Boolean): List<SpeechInterval> {
        if (!reversed) return slices
        return slices
            .map { seg ->
                val (s, e) = ReversePlaybackMath.mirrorRange(seg.startMs, seg.endMs, rawDuration, true)
                SpeechInterval(s, e)
            }
            .sortedBy { it.startMs }
    }

    private fun buildNormalizedSourceSlices(
        rawDuration: Long,
        keepSourceRanges: List<SpeechInterval>,
        removeSilences: Boolean
    ): List<SpeechInterval> {
        val clampedKeep = keepSourceRanges
            .map { seg ->
                SpeechInterval(
                    startMs = seg.startMs.coerceIn(0L, rawDuration),
                    endMs = seg.endMs.coerceIn(0L, rawDuration)
                )
            }
            .filter { it.endMs - it.startMs >= MIN_SOURCE_SLICE_MS }
            .sortedBy { it.startMs }

        if (clampedKeep.isEmpty()) return emptyList()
        if (removeSilences) return clampedKeep

        // Keep all segments (insert cuts at every boundary without deleting silences)
        val cuts = sortedSetOf(0L, rawDuration)
        for (seg in clampedKeep) {
            if (seg.startMs > MIN_SOURCE_SLICE_MS && seg.startMs < rawDuration - MIN_SOURCE_SLICE_MS) {
                cuts.add(seg.startMs)
            }
            if (seg.endMs > MIN_SOURCE_SLICE_MS && seg.endMs < rawDuration - MIN_SOURCE_SLICE_MS) {
                cuts.add(seg.endMs)
            }
        }
        val list = cuts.toList()
        val out = mutableListOf<SpeechInterval>()
        for (i in 0 until list.lastIndex) {
            val s = list[i]
            val e = list[i + 1]
            if (e - s >= MIN_SOURCE_SLICE_MS) out.add(SpeechInterval(s, e))
        }
        return out
    }

    private fun sliceMainClipByRanges(
        state: ProjectState,
        idx: Int,
        keepSourceRanges: List<SpeechInterval>,
        removeSilences: Boolean
    ): SplitOutcome {
        val clip = state.mainClips[idx]
        val safeTrimStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
        val safeTrimEnd = maxOf(clip.trimStartMs, clip.trimEndMs)
        val rawDuration = (safeTrimEnd - safeTrimStart).coerceAtLeast(40L)
        val slices = buildNormalizedSourceSlices(rawDuration, keepSourceRanges, removeSilences)
        if (slices.isEmpty()) {
            return SplitOutcome.Rejected("Nenhuma fala válida encontrada para manter neste clipe.")
        }
        if (slices.size == 1 && slices[0].startMs == 0L && slices[0].endMs == rawDuration) {
            return SplitOutcome.Rejected("Nenhum silêncio acima do mínimo foi encontrado neste clipe.")
        }

        val projMult = if (state.projectSpeed.isIdentity()) 1.0f else state.projectSpeed.baseSpeed
        val rev = clip.reversed && clip.kind == MediaKind.VIDEO
        val playbackSlices = toPlaybackOrder(slices, rawDuration, rev)
        val totalOut = if (rev) clip.speedAutomation.mapSourceToOutputMs(rawDuration, rawDuration, projMult) else 0L
        val newParts = playbackSlices.mapIndexed { partIdx, seg ->
            val (srcStart, srcEnd) = ReversePlaybackMath.mirrorRange(seg.startMs, seg.endMs, rawDuration, rev)
            val partTrimStart = safeTrimStart + srcStart
            val partTrimEnd = safeTrimStart + srcEnd
            val partSrcDur = (partTrimEnd - partTrimStart).coerceAtLeast(40L)
            val outStart = if (clip.kind == MediaKind.VIDEO) {
                clip.speedAutomation.mapSourceToOutputMs(seg.startMs, rawDuration, projMult)
            } else seg.startMs
            val outEnd = if (clip.kind == MediaKind.VIDEO) {
                clip.speedAutomation.mapSourceToOutputMs(seg.endMs, rawDuration, projMult)
            } else seg.endMs
            val outDur = (outEnd - outStart).coerceAtLeast(40L)
            val partSpeed = if (clip.kind == MediaKind.VIDEO) {
                clip.speedAutomation.sliceForSourceRange(seg.startMs, partSrcDur)
            } else clip.speedAutomation

            clip.copy(
                id = if (partIdx == 0) clip.id else newEdiId(),
                trimStartMs = partTrimStart,
                trimEndMs = partTrimEnd,
                speedAutomation = partSpeed,
                volumeAutomation = clip.volumeAutomation.sliceForClip(outStart, outDur),
                stems = clip.stems?.sliceForClip(outStart, outDur),
                rifeFrames = ReversePlaybackMath.slicedRifeFrames(clip.rifeFrames, clip.speedAutomation, rev, outStart, outDur, totalOut),
                relight = clip.relight?.sliceForClip(outStart, outDur),
                reframe = if (rev) {
                    clip.reframe?.rekeyForSourcePart(
                        clip.speedAutomation, rawDuration, partSpeed, srcStart, srcEnd, projMult
                    )
                } else clip.reframe?.sliceForClip(outStart, outDur)
            ).withFadesForPart(partIdx, playbackSlices.size, outDur)
        }

        val mutable = state.mainClips.toMutableList()
        mutable.removeAt(idx)
        mutable.addAll(idx, newParts)

        val msg = (if (removeSilences) {
            "Silêncios removidos! Clipe dividido em ${newParts.size} trechos de fala."
        } else {
            "Clipe fatiado em ${newParts.size} partes nos silêncios."
        }) + if (ReversePlaybackMath.cutDropsRife(clip.rifeFrames, clip.speedAutomation, rev)) ReversePlaybackMath.RIFE_DROPPED_NOTE else ""
        return SplitOutcome.Success(
            updatedState = state.copy(
                mainClips = mutable,
                selection = SelectionTarget.MainClipTarget(newParts.first().id)
            ),
            message = msg
        )
    }

    private fun sliceAudioClipByRanges(
        state: ProjectState,
        idx: Int,
        keepSourceRanges: List<SpeechInterval>,
        removeSilences: Boolean
    ): SplitOutcome {
        val clip = state.audioClips[idx]
        val safeTrimStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
        val safeTrimEnd = maxOf(clip.trimStartMs, clip.trimEndMs)
        val rawDuration = (safeTrimEnd - safeTrimStart).coerceAtLeast(40L)
        val slices = buildNormalizedSourceSlices(rawDuration, keepSourceRanges, removeSilences)
        if (slices.isEmpty()) {
            return SplitOutcome.Rejected("Nenhuma fala válida encontrada neste áudio.")
        }
        if (slices.size == 1 && slices[0].startMs == 0L && slices[0].endMs == rawDuration) {
            return SplitOutcome.Rejected("Nenhum silêncio acima do mínimo foi encontrado neste áudio.")
        }

        var cursorTimelineMs = clip.startMs
        val newParts = slices.mapIndexed { partIdx, seg ->
            val partDur = (seg.endMs - seg.startMs).coerceAtLeast(40L)
            val partStartOnTimeline = if (removeSilences) cursorTimelineMs else (clip.startMs + seg.startMs)
            cursorTimelineMs += partDur
            clip.copy(
                id = if (partIdx == 0) clip.id else newEdiId(),
                startMs = partStartOnTimeline,
                trimStartMs = safeTrimStart + seg.startMs,
                trimEndMs = safeTrimStart + seg.endMs,
                volumeAutomation = clip.volumeAutomation.sliceForClip(seg.startMs, partDur),
                stems = clip.stems?.sliceForClip(seg.startMs, partDur)
            ).withFadesForPart(partIdx, slices.size, partDur)
        }

        val mutable = state.audioClips.toMutableList()
        mutable.removeAt(idx)
        mutable.addAll(idx, newParts)

        val msg = if (removeSilences) {
            "Silêncios removidos do áudio (${newParts.size} trechos)."
        } else {
            "Áudio fatiado em ${newParts.size} trechos nos silêncios."
        }
        return SplitOutcome.Success(
            updatedState = state.copy(
                audioClips = mutable,
                selection = SelectionTarget.AudioClipTarget(newParts.first().id)
            ),
            message = msg
        )
    }

    private fun sliceOverlayItemByRanges(
        state: ProjectState,
        track: OverlayTrack,
        idx: Int,
        keepSourceRanges: List<SpeechInterval>,
        removeSilences: Boolean
    ): SplitOutcome {
        val item = track.items[idx]
        val safeTrimStart = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
        val safeTrimEnd = maxOf(item.trimStartMs, item.trimEndMs)
        val rawDuration = (safeTrimEnd - safeTrimStart).coerceAtLeast(40L)
        val slices = buildNormalizedSourceSlices(rawDuration, keepSourceRanges, removeSilences)
        if (slices.isEmpty()) {
            return SplitOutcome.Rejected("Nenhuma fala válida encontrada nesta camada.")
        }
        if (slices.size == 1 && slices[0].startMs == 0L && slices[0].endMs == rawDuration) {
            return SplitOutcome.Rejected("Nenhum silêncio acima do mínimo foi encontrado nesta camada.")
        }

        val projMult = if (state.projectSpeed.isIdentity()) 1.0f else state.projectSpeed.baseSpeed
        var cursorTimelineMs = item.startMs
        val rev = item.reversed && item.type == OverlayType.VIDEO
        val playbackSlices = toPlaybackOrder(slices, rawDuration, rev)
        val totalOut = if (rev) item.speedAutomation.mapSourceToOutputMs(rawDuration, rawDuration, projMult) else 0L
        val newParts = playbackSlices.mapIndexed { partIdx, seg ->
            val (srcStart, srcEnd) = ReversePlaybackMath.mirrorRange(seg.startMs, seg.endMs, rawDuration, rev)
            val partTrimStart = safeTrimStart + srcStart
            val partTrimEnd = safeTrimStart + srcEnd
            val partSrcDur = (partTrimEnd - partTrimStart).coerceAtLeast(40L)
            val outStart = if (item.type == OverlayType.VIDEO) {
                item.speedAutomation.mapSourceToOutputMs(seg.startMs, rawDuration, projMult)
            } else seg.startMs
            val outEnd = if (item.type == OverlayType.VIDEO) {
                item.speedAutomation.mapSourceToOutputMs(seg.endMs, rawDuration, projMult)
            } else seg.endMs
            val outDur = (outEnd - outStart).coerceAtLeast(40L)
            val partTimelineStart = if (removeSilences) cursorTimelineMs else (item.startMs + outStart)
            cursorTimelineMs += outDur

            item.copy(
                id = if (partIdx == 0) item.id else newEdiId(),
                startMs = partTimelineStart,
                trimStartMs = partTrimStart,
                trimEndMs = partTrimEnd,
                speedAutomation = if (item.type == OverlayType.VIDEO) {
                    item.speedAutomation.sliceForSourceRange(seg.startMs, partSrcDur)
                } else item.speedAutomation,
                volumeAutomation = item.volumeAutomation.sliceForClip(outStart, outDur),
                stems = item.stems?.sliceForClip(outStart, outDur),
                rifeFrames = ReversePlaybackMath.slicedRifeFrames(item.rifeFrames, item.speedAutomation, rev, outStart, outDur, totalOut),
                relight = item.relight?.sliceForClip(outStart, outDur)
            ).withFadesForPart(partIdx, playbackSlices.size, outDur)
        }

        val updatedTracks = state.overlayTracks.map { t ->
            if (t.id == track.id) {
                val items = t.items.toMutableList()
                items.removeAt(idx)
                items.addAll(idx, newParts)
                t.copy(items = items)
            } else t
        }
        val msg = (if (removeSilences) {
            "Silêncios removidos da camada (${newParts.size} trechos)."
        } else {
            "Camada fatiada em ${newParts.size} trechos nos silêncios."
        }) + if (ReversePlaybackMath.cutDropsRife(item.rifeFrames, item.speedAutomation, rev)) ReversePlaybackMath.RIFE_DROPPED_NOTE else ""
        return SplitOutcome.Success(
            updatedState = state.copy(
                overlayTracks = updatedTracks,
                selection = SelectionTarget.OverlayItemTarget(track.id, newParts.first().id)
            ),
            message = msg
        )
    }
}
