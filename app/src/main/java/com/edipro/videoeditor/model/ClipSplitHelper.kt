package com.edipro.videoeditor.model

import java.util.UUID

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

        val firstPart = clip.copy(
            trimStartMs = safeTrimStart,
            trimEndMs = splitSourceMs,
            speedAutomation = firstSpeed,
            volumeAutomation = clip.volumeAutomation.sliceForClip(0L, splitOffsetOut),
            stems = clip.stems?.sliceForClip(0L, splitOffsetOut),
            rifeFrames = clip.rifeFrames?.sliceForOutputRange(0L, splitOffsetOut),
            relight = clip.relight?.sliceForClip(0L, splitOffsetOut)
        )

        val secondPart = clip.copy(
            id = UUID.randomUUID().toString(),
            trimStartMs = splitSourceMs,
            trimEndMs = safeTrimEnd,
            speedAutomation = secondSpeed,
            volumeAutomation = clip.volumeAutomation.sliceForClip(splitOffsetOut, secondOutDuration),
            stems = clip.stems?.sliceForClip(splitOffsetOut, secondOutDuration),
            rifeFrames = clip.rifeFrames?.sliceForOutputRange(splitOffsetOut, secondOutDuration),
            relight = clip.relight?.sliceForClip(splitOffsetOut, secondOutDuration)
        )

        val mutable = state.mainClips.toMutableList()
        mutable[idx] = firstPart
        mutable.add(idx + 1, secondPart)

        return SplitOutcome.Success(
            updatedState = state.copy(
                mainClips = mutable,
                selection = SelectionTarget.MainClipTarget(secondPart.id)
            ),
            message = "Clipe dividido!"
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
        )
        val secondPart = clip.copy(
            id = UUID.randomUUID().toString(),
            startMs = clip.startMs + splitOffset,
            trimStartMs = splitSourceMs,
            trimEndMs = safeTrimEnd,
            volumeAutomation = clip.volumeAutomation.sliceForClip(splitOffset, secondDuration),
            stems = clip.stems?.sliceForClip(splitOffset, secondDuration)
        )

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

        val firstPart = item.copy(
            trimStartMs = safeTrimStart,
            trimEndMs = splitSourceMs,
            speedAutomation = firstSpeed,
            volumeAutomation = item.volumeAutomation.sliceForClip(0L, splitOffsetOut),
            stems = item.stems?.sliceForClip(0L, splitOffsetOut),
            rifeFrames = item.rifeFrames?.sliceForOutputRange(0L, splitOffsetOut),
            relight = item.relight?.sliceForClip(0L, splitOffsetOut)
        )
        val secondPart = item.copy(
            id = UUID.randomUUID().toString(),
            startMs = item.startMs + splitOffsetOut,
            trimStartMs = splitSourceMs,
            trimEndMs = safeTrimEnd,
            speedAutomation = secondSpeed,
            volumeAutomation = item.volumeAutomation.sliceForClip(splitOffsetOut, secondOutDuration),
            stems = item.stems?.sliceForClip(splitOffsetOut, secondOutDuration),
            rifeFrames = item.rifeFrames?.sliceForOutputRange(splitOffsetOut, secondOutDuration),
            relight = item.relight?.sliceForClip(splitOffsetOut, secondOutDuration)
        )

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
            message = "Camada dividida!"
        )
    }
}
