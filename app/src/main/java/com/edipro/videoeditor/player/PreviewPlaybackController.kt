package com.edipro.videoeditor.player

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.VolumeAutomation
import java.io.File
import kotlin.math.abs

/**
 * Coordinates ExoPlayer instances for smooth real-time preview of:
 *  - Main Track video clip
 *  - Optional MossFormer2 AI-enhanced audio replacement for the active main clip
 *  - Active Audio Track clips
 *  - Real-time 3-level keyframe volume gain evaluation on every tick
 */
class PreviewPlaybackController(private val context: Context) {

    val mainVideoPlayer: ExoPlayer = ExoPlayer.Builder(context).build().apply {
        repeatMode = Player.REPEAT_MODE_OFF
    }

    private val enhancedAudioPlayer: ExoPlayer = ExoPlayer.Builder(context).build().apply {
        repeatMode = Player.REPEAT_MODE_OFF
    }

    private val audioTrackPlayers = mutableMapOf<String, ExoPlayer>()
    private val previewComparePlayer: ExoPlayer = ExoPlayer.Builder(context).build()

    private var loadedMainClipId: String? = null
    private var loadedMainUri: String? = null
    private var loadedEnhancedPath: String? = null

    fun syncState(state: ProjectState, forceSeek: Boolean = false) {
        val activeMain = state.activeMainClipAt(state.playheadMs)

        val activeAudioIds = mutableSetOf<String>()

        fun resolveCustomAudioPath(voiceFxPath: String?, enhancedPath: String?): String? {
            if (!voiceFxPath.isNullOrBlank() && File(voiceFxPath).exists()) return voiceFxPath
            if (!enhancedPath.isNullOrBlank() && File(enhancedPath).exists()) return enhancedPath
            return null
        }

        fun syncStems(
            clipId: String,
            stems: com.edipro.videoeditor.model.StemSeparationData,
            clipLocalTimelineMs: Long,
            localMediaPosMs: Long,
            baseCompositeGain: Float,
            playbackSpeed: Float = 1.0f
        ) {
            for (stem in stems.allStems()) {
                val f = File(stem.wavPath)
                if (!f.exists()) continue
                val key = "${clipId}_stem_${stem.kind.name}"
                activeAudioIds.add(key)
                val stemGain = stems.effectiveStemGain(stem.kind, clipLocalTimelineMs)
                val finalGain = (baseCompositeGain * stemGain).coerceIn(0f, 1f)
                syncSecondaryAudio(key, Uri.fromFile(f), localMediaPosMs, finalGain, state.isPlaying, forceSeek, playbackSpeed)
            }
        }

        // 1. Main Video Track sync (with live Constant / Keyframe Speed Ramp mapping)
        if (activeMain != null && activeMain.first.kind == MediaKind.VIDEO) {
            val (clip, clipStartMs) = activeMain
            val clipLocalOutputMs = (state.playheadMs - clipStartMs).coerceAtLeast(0L)
            val safeMin = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
            val safeMax = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeMin)
            val sourceLocalOffsetMs = state.mapOutputToSourceOffsetMs(
                clipSpeed = clip.speedAutomation,
                rawSourceDurationMs = clip.rawTrimDurationMs,
                clipStartMs = clipStartMs,
                localOutputMs = clipLocalOutputMs
            )
            val localMediaPosMs = (safeMin + sourceLocalOffsetMs).coerceIn(safeMin, safeMax)
            val instantSpeed = state.evaluateCompositeSpeedAtOutput(
                clipSpeed = clip.speedAutomation,
                rawSourceDurationMs = clip.rawTrimDurationMs,
                clipStartMs = clipStartMs,
                localOutputMs = clipLocalOutputMs
            ).coerceIn(0.1f, 4.0f)

            if (loadedMainUri != clip.uriString) {
                loadedMainClipId = clip.id
                loadedMainUri = clip.uriString
                mainVideoPlayer.setMediaItem(MediaItem.fromUri(clip.uriString.toUri()))
                mainVideoPlayer.prepare()
                mainVideoPlayer.seekTo(localMediaPosMs)
            } else {
                val clipChanged = loadedMainClipId != clip.id
                loadedMainClipId = clip.id
                if (forceSeek || clipChanged || abs(mainVideoPlayer.currentPosition - localMediaPosMs) > 260L) {
                    mainVideoPlayer.seekTo(localMediaPosMs)
                }
            }
            if (abs(mainVideoPlayer.playbackParameters.speed - instantSpeed) > 0.03f) {
                mainVideoPlayer.setPlaybackParameters(androidx.media3.common.PlaybackParameters(instantSpeed))
            }

            val effectiveGain = VolumeAutomation.evaluateCompositeGain(
                master = state.masterVolume,
                track = state.mainTrackVolume,
                clip = clip.volumeAutomation,
                projectTimeMs = state.playheadMs,
                clipStartMs = clipStartMs
            )

            val clipStems = clip.stems
            val customPath = resolveCustomAudioPath(clip.voiceEffectAudioPath, clip.enhancedAudioPath)
            val replaceOriginalWithStems = clipStems != null && !clipStems.keepOriginalAudio

            if (replaceOriginalWithStems) {
                mainVideoPlayer.volume = 0f
                enhancedAudioPlayer.playWhenReady = false
            } else if (customPath != null) {
                mainVideoPlayer.volume = 0f
                if (loadedEnhancedPath != customPath) {
                    loadedEnhancedPath = customPath
                    enhancedAudioPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(customPath))))
                    enhancedAudioPlayer.prepare()
                    enhancedAudioPlayer.seekTo(localMediaPosMs)
                } else if (forceSeek || abs(enhancedAudioPlayer.currentPosition - localMediaPosMs) > 260L) {
                    enhancedAudioPlayer.seekTo(localMediaPosMs)
                }
                if (abs(enhancedAudioPlayer.playbackParameters.speed - instantSpeed) > 0.03f) {
                    enhancedAudioPlayer.setPlaybackParameters(androidx.media3.common.PlaybackParameters(instantSpeed))
                }
                enhancedAudioPlayer.volume = effectiveGain.coerceIn(0f, 1f)
                enhancedAudioPlayer.playWhenReady = state.isPlaying
            } else {
                enhancedAudioPlayer.playWhenReady = false
                mainVideoPlayer.volume = effectiveGain.coerceIn(0f, 1f)
            }

            if (clipStems != null) {
                syncStems(clip.id, clipStems, clipLocalOutputMs, localMediaPosMs, effectiveGain, instantSpeed)
            }

            mainVideoPlayer.playWhenReady = state.isPlaying
        } else {
            mainVideoPlayer.playWhenReady = false
            enhancedAudioPlayer.playWhenReady = false
        }

        // 2. Audio Track & Video Overlay audio sync
        for (audioClip in state.audioClips) {
            if (state.playheadMs in audioClip.startMs until audioClip.endMs) {
                val clipLocalTimelineMs = (state.playheadMs - audioClip.startMs).coerceAtLeast(0L)
                val safeMin = minOf(audioClip.trimStartMs, audioClip.trimEndMs).coerceAtLeast(0L)
                val safeMax = maxOf(audioClip.trimStartMs, audioClip.trimEndMs).coerceAtLeast(safeMin)
                val localPos = (clipLocalTimelineMs + safeMin).coerceIn(safeMin, safeMax)
                val gain = VolumeAutomation.evaluateCompositeGain(
                    master = state.masterVolume,
                    track = state.audioTrackVolume,
                    clip = audioClip.volumeAutomation,
                    projectTimeMs = state.playheadMs,
                    clipStartMs = audioClip.startMs
                )
                val audioStems = audioClip.stems
                val replaceWithStems = audioStems != null && !audioStems.keepOriginalAudio
                if (!replaceWithStems) {
                    activeAudioIds.add(audioClip.id)
                    val customPath = resolveCustomAudioPath(audioClip.voiceEffectAudioPath, audioClip.enhancedAudioPath)
                    val uri = if (customPath != null) Uri.fromFile(File(customPath)) else audioClip.uriString.toUri()
                    syncSecondaryAudio(audioClip.id, uri, localPos, gain, state.isPlaying, forceSeek, 1.0f)
                }
                if (audioStems != null) {
                    syncStems(audioClip.id, audioStems, clipLocalTimelineMs, localPos, gain, 1.0f)
                }
            }
        }

        for (track in state.overlayTracks) {
            if (!track.isVisible) continue
            for (item in track.items) {
                val itemEndMs = state.effectiveEndMs(item)
                val itemUriStr = item.uriString
                if (item.type == OverlayType.VIDEO && itemUriStr != null &&
                    state.playheadMs in item.startMs until itemEndMs
                ) {
                    val clipLocalTimelineMs = (state.playheadMs - item.startMs).coerceAtLeast(0L)
                    val safeMin = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
                    val safeMax = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeMin)
                    val srcOffset = state.mapOutputToSourceOffsetMs(
                        clipSpeed = item.speedAutomation,
                        rawSourceDurationMs = item.rawTrimDurationMs,
                        clipStartMs = item.startMs,
                        localOutputMs = clipLocalTimelineMs
                    )
                    val localPos = (safeMin + srcOffset).coerceIn(safeMin, safeMax)
                    val overlaySpeed = state.evaluateCompositeSpeedAtOutput(
                        clipSpeed = item.speedAutomation,
                        rawSourceDurationMs = item.rawTrimDurationMs,
                        clipStartMs = item.startMs,
                        localOutputMs = clipLocalTimelineMs
                    ).coerceIn(0.1f, 4.0f)
                    val gain = VolumeAutomation.evaluateCompositeGain(
                        master = state.masterVolume,
                        track = track.volumeAutomation,
                        clip = item.volumeAutomation,
                        projectTimeMs = state.playheadMs,
                        clipStartMs = item.startMs
                    )
                    val itemStems = item.stems
                    val replaceWithStems = itemStems != null && !itemStems.keepOriginalAudio
                    if (!replaceWithStems) {
                        activeAudioIds.add(item.id)
                        val customPath = resolveCustomAudioPath(item.voiceEffectAudioPath, item.enhancedAudioPath)
                        val uri = if (customPath != null) Uri.fromFile(File(customPath)) else itemUriStr.toUri()
                        syncSecondaryAudio(item.id, uri, localPos, gain, state.isPlaying, forceSeek, overlaySpeed)
                    }
                    if (itemStems != null) {
                        syncStems(item.id, itemStems, clipLocalTimelineMs, localPos, gain, overlaySpeed)
                    }
                }
            }
        }

        // Pause inactive secondary audio players and release players for deleted/replaced clips
        val existingClipIds = buildSet {
            state.mainClips.forEach { add(it.id) }
            state.audioClips.forEach { add(it.id) }
            state.overlayTracks.forEach { t -> t.items.forEach { add(it.id) } }
        }
        val iter = audioTrackPlayers.entries.iterator()
        while (iter.hasNext()) {
            val (key, player) = iter.next()
            val ownerId = key.substringBefore("_stem_")
            if (ownerId !in existingClipIds) {
                runCatching { player.release() }
                iter.remove()
            } else if (key !in activeAudioIds) {
                player.playWhenReady = false
            }
        }
    }

    private fun syncSecondaryAudio(
        clipId: String,
        uri: Uri,
        localPosMs: Long,
        gain: Float,
        isPlaying: Boolean,
        forceSeek: Boolean,
        playbackSpeed: Float = 1.0f
    ) {
        val player = audioTrackPlayers.getOrPut(clipId) {
            ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }
        }
        val currentUri = player.currentMediaItem?.localConfiguration?.uri
        if (currentUri != uri) {
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.seekTo(localPosMs.coerceAtLeast(0L))
        } else if (forceSeek || abs(player.currentPosition - localPosMs) > 250L) {
            player.seekTo(localPosMs.coerceAtLeast(0L))
        }
        val clampedSpeed = playbackSpeed.coerceIn(0.1f, 4.0f)
        if (abs(player.playbackParameters.speed - clampedSpeed) > 0.03f) {
            player.setPlaybackParameters(androidx.media3.common.PlaybackParameters(clampedSpeed))
        }
        player.volume = gain.coerceIn(0f, 1f)
        player.playWhenReady = isPlaying
    }

    fun playCompareAudio(uri: Uri) {
        mainVideoPlayer.playWhenReady = false
        enhancedAudioPlayer.playWhenReady = false
        audioTrackPlayers.values.forEach { it.playWhenReady = false }
        previewComparePlayer.setMediaItem(MediaItem.fromUri(uri))
        previewComparePlayer.prepare()
        previewComparePlayer.seekTo(0L)
        previewComparePlayer.volume = 1f
        previewComparePlayer.playWhenReady = true
    }

    fun stopCompareAudio() {
        previewComparePlayer.playWhenReady = false
        previewComparePlayer.stop()
    }

    fun trimMemoryForHeavyAi() {
        mainVideoPlayer.playWhenReady = false
        mainVideoPlayer.stop()
        mainVideoPlayer.clearMediaItems()
        loadedMainClipId = null
        loadedMainUri = null

        enhancedAudioPlayer.playWhenReady = false
        enhancedAudioPlayer.stop()
        enhancedAudioPlayer.clearMediaItems()
        loadedEnhancedPath = null

        previewComparePlayer.playWhenReady = false
        previewComparePlayer.stop()
        previewComparePlayer.clearMediaItems()

        audioTrackPlayers.values.forEach { it.release() }
        audioTrackPlayers.clear()
    }

    fun release() {
        mainVideoPlayer.release()
        enhancedAudioPlayer.release()
        previewComparePlayer.release()
        audioTrackPlayers.values.forEach { it.release() }
        audioTrackPlayers.clear()
    }
}
