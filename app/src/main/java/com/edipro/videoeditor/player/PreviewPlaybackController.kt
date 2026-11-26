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
            baseCompositeGain: Float
        ) {
            for (stem in stems.allStems()) {
                val f = File(stem.wavPath)
                if (!f.exists()) continue
                val key = "${clipId}_stem_${stem.kind.name}"
                activeAudioIds.add(key)
                val stemGain = stems.effectiveStemGain(stem.kind, clipLocalTimelineMs)
                val finalGain = (baseCompositeGain * stemGain).coerceIn(0f, 1f)
                syncSecondaryAudio(key, Uri.fromFile(f), localMediaPosMs, finalGain, state.isPlaying, forceSeek)
            }
        }

        // 1. Main Video Track sync (with live Constant / Keyframe Speed Ramp mapping)
        if (activeMain != null && activeMain.first.kind == MediaKind.VIDEO) {
            val (clip, clipStartMs) = activeMain
            val clipLocalOutputMs = (state.playheadMs - clipStartMs).coerceAtLeast(0L)
            val projectSpeedAtPlayhead = state.projectSpeed.evaluateSpeedAtSource(state.playheadMs)
            val sourceLocalOffsetMs = clip.speedAutomation.mapOutputToSourceMs(
                outputTimeMs = clipLocalOutputMs,
                sourceDurationMs = clip.rawTrimDurationMs,
                multiplier = projectSpeedAtPlayhead
            )
            val localMediaPosMs = (clip.trimStartMs + sourceLocalOffsetMs)
                .coerceIn(clip.trimStartMs, clip.trimEndMs)
            val instantSpeed = clip.speedAutomation.evaluateSpeedAtOutput(
                outputTimeMs = clipLocalOutputMs,
                sourceDurationMs = clip.rawTrimDurationMs,
                multiplier = projectSpeedAtPlayhead
            ).coerceIn(0.1f, 4.0f)

            if (loadedMainClipId != clip.id || loadedMainUri != clip.uriString) {
                loadedMainClipId = clip.id
                loadedMainUri = clip.uriString
                mainVideoPlayer.setMediaItem(MediaItem.fromUri(clip.uriString.toUri()))
                mainVideoPlayer.prepare()
                mainVideoPlayer.seekTo(localMediaPosMs)
            } else if (forceSeek || abs(mainVideoPlayer.currentPosition - localMediaPosMs) > 260L) {
                mainVideoPlayer.seekTo(localMediaPosMs)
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

            val customPath = resolveCustomAudioPath(clip.voiceEffectAudioPath, clip.enhancedAudioPath)
            val replaceOriginalWithStems = clip.stems != null && !clip.stems.keepOriginalAudio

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

            if (clip.stems != null) {
                syncStems(clip.id, clip.stems, clipLocalOutputMs, localMediaPosMs, effectiveGain)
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
                val localPos = (clipLocalTimelineMs + audioClip.trimStartMs)
                    .coerceIn(audioClip.trimStartMs, audioClip.trimEndMs)
                val gain = VolumeAutomation.evaluateCompositeGain(
                    master = state.masterVolume,
                    track = state.audioTrackVolume,
                    clip = audioClip.volumeAutomation,
                    projectTimeMs = state.playheadMs,
                    clipStartMs = audioClip.startMs
                )
                val replaceWithStems = audioClip.stems != null && !audioClip.stems.keepOriginalAudio
                if (!replaceWithStems) {
                    activeAudioIds.add(audioClip.id)
                    val customPath = resolveCustomAudioPath(audioClip.voiceEffectAudioPath, audioClip.enhancedAudioPath)
                    val uri = if (customPath != null) Uri.fromFile(File(customPath)) else audioClip.uriString.toUri()
                    syncSecondaryAudio(audioClip.id, uri, localPos, gain, state.isPlaying, forceSeek)
                }
                if (audioClip.stems != null) {
                    syncStems(audioClip.id, audioClip.stems, clipLocalTimelineMs, localPos, gain)
                }
            }
        }

        for (track in state.overlayTracks) {
            if (!track.isVisible) continue
            for (item in track.items) {
                if (item.type == OverlayType.VIDEO && item.uriString != null &&
                    state.playheadMs in item.startMs until item.endMs
                ) {
                    val clipLocalTimelineMs = (state.playheadMs - item.startMs).coerceAtLeast(0L)
                    val localPos = (clipLocalTimelineMs + item.trimStartMs)
                        .coerceIn(item.trimStartMs, item.trimEndMs)
                    val gain = VolumeAutomation.evaluateCompositeGain(
                        master = state.masterVolume,
                        track = track.volumeAutomation,
                        clip = item.volumeAutomation,
                        projectTimeMs = state.playheadMs,
                        clipStartMs = item.startMs
                    )
                    val replaceWithStems = item.stems != null && !item.stems.keepOriginalAudio
                    if (!replaceWithStems) {
                        activeAudioIds.add(item.id)
                        val customPath = resolveCustomAudioPath(item.voiceEffectAudioPath, item.enhancedAudioPath)
                        val uri = if (customPath != null) Uri.fromFile(File(customPath)) else item.uriString.toUri()
                        syncSecondaryAudio(item.id, uri, localPos, gain, state.isPlaying, forceSeek)
                    }
                    if (item.stems != null) {
                        syncStems(item.id, item.stems, clipLocalTimelineMs, localPos, gain)
                    }
                }
            }
        }

        // Pause inactive secondary audio players
        for ((id, player) in audioTrackPlayers) {
            if (id !in activeAudioIds) {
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
        forceSeek: Boolean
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
            player.seekTo(localPosMs)
        } else if (forceSeek || abs(player.currentPosition - localPosMs) > 250L) {
            player.seekTo(localPosMs)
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
