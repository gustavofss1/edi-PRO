package com.edipro.videoeditor.data

import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReversePlaybackMath
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.withFadesForFirstPart
import com.edipro.videoeditor.model.withFadesForLastPart
import com.edipro.videoeditor.platform.newEdiId

/**
 * Pure Kotlin Multiplatform timeline insertion helpers for the "Congelar" (Freeze Frame) button
 * on both Main Track and Layer Tracks (shared across Android, Zorin OS Desktop, macOS, and iOS).
 */
object FreezeFrameHelper {

    const val DEFAULT_FREEZE_DURATION_MS = 3_000L

    fun insertMainTrackFreeze(
        state: ProjectState,
        clipId: String,
        playheadMs: Long,
        exactSourceMs: Long,
        freezeUriString: String,
        freezeThumbPath: String,
        freezeDurationMs: Long = DEFAULT_FREEZE_DURATION_MS
    ): ProjectState {
        val idx = state.mainClips.indexOfFirst { it.id == clipId }
        if (idx < 0) return state
        val clip = state.mainClips[idx]
        val clipStart = state.mainClipStartMs(clip.id)
        val effDur = state.effectiveDurationMs(clip, clipStart)
        val localOutOffset = (playheadMs - clipStart).coerceIn(0L, effDur)
        val safeStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeStart)
        val clampedSourceSplit = exactSourceMs.coerceIn(safeStart, safeEnd)

        val freezeClip = MainClip(
            uriString = freezeUriString,
            displayName = "Congelado (${clip.displayName.take(14)})",
            kind = MediaKind.IMAGE,
            sourceDurationMs = freezeDurationMs,
            trimStartMs = 0L,
            trimEndMs = freezeDurationMs,
            thumbnailPaths = listOf(freezeThumbPath)
        )

        val mutable = state.mainClips.toMutableList()
        // Work in playback order so reversed clips (which play trimEnd -> trimStart) split on the right side.
        val rev = clip.reversed && clip.kind == MediaKind.VIDEO
        val rawDur = safeEnd - safeStart
        val progressSplit = ReversePlaybackMath.progressOffsetMs(clampedSourceSplit - safeStart, rawDur, rev)
        val canSplit = progressSplit > 80L && progressSplit < rawDur - 80L

        if (canSplit) {
            val firstSourceDur = progressSplit
            val secondSourceDur = rawDur - progressSplit
            val trims = ReversePlaybackMath.splitTrims(safeStart, safeEnd, progressSplit, rev)
            val secondDuration = (effDur - localOutOffset).coerceAtLeast(40L)
            val firstSpeed = clip.speedAutomation.sliceForSourceRange(0L, firstSourceDur)
            val secondSpeed = clip.speedAutomation.sliceForSourceRange(firstSourceDur, secondSourceDur)
            val firstPart = clip.copy(
                trimStartMs = trims.firstTrimStartMs,
                trimEndMs = trims.firstTrimEndMs,
                speedAutomation = firstSpeed,
                volumeAutomation = clip.volumeAutomation.sliceForClip(0L, localOutOffset),
                stems = clip.stems?.sliceForClip(0L, localOutOffset),
                rifeFrames = ReversePlaybackMath.slicedRifeFrames(clip.rifeFrames, clip.speedAutomation, rev, 0L, localOutOffset, effDur),
                relight = clip.relight?.sliceForClip(0L, localOutOffset),
                reframe = if (rev) {
                    clip.reframe?.rekeyForSourcePart(
                        clip.speedAutomation, rawDur, firstSpeed,
                        trims.firstTrimStartMs - safeStart, trims.firstTrimEndMs - safeStart, state.projectSpeed.baseSpeed
                    )
                } else clip.reframe?.sliceForClip(0L, localOutOffset)
            ).withFadesForFirstPart(localOutOffset)
            val secondPart = clip.copy(
                id = newEdiId(),
                trimStartMs = trims.secondTrimStartMs,
                trimEndMs = trims.secondTrimEndMs,
                speedAutomation = secondSpeed,
                volumeAutomation = clip.volumeAutomation.sliceForClip(localOutOffset, secondDuration),
                stems = clip.stems?.sliceForClip(localOutOffset, secondDuration),
                rifeFrames = ReversePlaybackMath.slicedRifeFrames(clip.rifeFrames, clip.speedAutomation, rev, localOutOffset, secondDuration, effDur),
                relight = clip.relight?.sliceForClip(localOutOffset, secondDuration),
                reframe = if (rev) {
                    clip.reframe?.rekeyForSourcePart(
                        clip.speedAutomation, rawDur, secondSpeed,
                        trims.secondTrimStartMs - safeStart, trims.secondTrimEndMs - safeStart, state.projectSpeed.baseSpeed
                    )
                } else clip.reframe?.sliceForClip(localOutOffset, secondDuration)
            ).withFadesForLastPart(secondDuration)
            mutable[idx] = firstPart
            mutable.add(idx + 1, freezeClip)
            mutable.add(idx + 2, secondPart)
        } else if (progressSplit <= 80L) {
            mutable.add(idx, freezeClip)
        } else {
            mutable.add(idx + 1, freezeClip)
        }

        return state.copy(
            mainClips = mutable,
            selection = SelectionTarget.MainClipTarget(freezeClip.id)
        )
    }

    fun insertOverlayTrackFreeze(
        state: ProjectState,
        trackId: String,
        itemId: String,
        playheadMs: Long,
        exactSourceMs: Long,
        freezeUriString: String,
        freezeDurationMs: Long = DEFAULT_FREEZE_DURATION_MS
    ): ProjectState {
        val track = state.overlayTracks.firstOrNull { it.id == trackId } ?: return state
        val idx = track.items.indexOfFirst { it.id == itemId }
        if (idx < 0) return state
        val item = track.items[idx]
        val effDur = state.effectiveDurationMs(item)
        val effEnd = item.startMs + effDur
        val localOutOffset = (playheadMs - item.startMs).coerceIn(0L, effDur)
        val safeStart = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeStart)
        val clampedSourceSplit = exactSourceMs.coerceIn(safeStart, safeEnd)
        val rev = item.reversed && item.type == OverlayType.VIDEO
        val rawDur = safeEnd - safeStart
        val progressSplit = ReversePlaybackMath.progressOffsetMs(clampedSourceSplit - safeStart, rawDur, rev)
        val canSplit = progressSplit > 80L && progressSplit < rawDur - 80L

        val insertStartMs = if (canSplit) {
            playheadMs.coerceIn(item.startMs, effEnd)
        } else if (progressSplit <= 80L) {
            item.startMs
        } else {
            effEnd
        }

        val freezeItem = OverlayItem(
            type = OverlayType.IMAGE,
            uriString = freezeUriString,
            displayName = "Congelado (${item.displayName.take(14)})",
            startMs = insertStartMs,
            sourceDurationMs = freezeDurationMs,
            trimStartMs = 0L,
            trimEndMs = freezeDurationMs,
            offsetX = item.offsetX,
            offsetY = item.offsetY,
            scale = item.scale,
            rotationDeg = item.rotationDeg,
            opacity = item.opacity
        )

        val updatedTracks = state.overlayTracks.map { t ->
            if (t.id != trackId) {
                t
            } else {
                val items = t.items.toMutableList()
                if (canSplit) {
                    val firstSourceDur = progressSplit
                    val secondSourceDur = rawDur - progressSplit
                    val trims = ReversePlaybackMath.splitTrims(safeStart, safeEnd, progressSplit, rev)
                    val secondDuration = (effDur - localOutOffset).coerceAtLeast(40L)
                    val firstPart = item.copy(
                        trimStartMs = trims.firstTrimStartMs,
                        trimEndMs = trims.firstTrimEndMs,
                        speedAutomation = item.speedAutomation.sliceForSourceRange(0L, firstSourceDur),
                        volumeAutomation = item.volumeAutomation.sliceForClip(0L, localOutOffset),
                        stems = item.stems?.sliceForClip(0L, localOutOffset),
                        rifeFrames = ReversePlaybackMath.slicedRifeFrames(item.rifeFrames, item.speedAutomation, rev, 0L, localOutOffset, effDur),
                        relight = item.relight?.sliceForClip(0L, localOutOffset)
                    ).withFadesForFirstPart(localOutOffset)
                    val secondPart = item.copy(
                        id = newEdiId(),
                        startMs = insertStartMs + freezeDurationMs,
                        trimStartMs = trims.secondTrimStartMs,
                        trimEndMs = trims.secondTrimEndMs,
                        speedAutomation = item.speedAutomation.sliceForSourceRange(firstSourceDur, secondSourceDur),
                        volumeAutomation = item.volumeAutomation.sliceForClip(localOutOffset, secondDuration),
                        stems = item.stems?.sliceForClip(localOutOffset, secondDuration),
                        rifeFrames = ReversePlaybackMath.slicedRifeFrames(item.rifeFrames, item.speedAutomation, rev, localOutOffset, secondDuration, effDur),
                        relight = item.relight?.sliceForClip(localOutOffset, secondDuration)
                    ).withFadesForLastPart(secondDuration)
                    items[idx] = firstPart
                    items.add(idx + 1, freezeItem)
                    items.add(idx + 2, secondPart)
                } else if (progressSplit <= 80L) {
                    items[idx] = item.copy(startMs = item.startMs + freezeDurationMs)
                    items.add(idx, freezeItem)
                } else {
                    items.add(idx + 1, freezeItem)
                }
                t.copy(items = items)
            }
        }

        return state.copy(
            overlayTracks = updatedTracks,
            selection = SelectionTarget.OverlayItemTarget(trackId, freezeItem.id)
        )
    }
}
