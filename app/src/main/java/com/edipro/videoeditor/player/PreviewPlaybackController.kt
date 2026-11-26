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

        // 1. Main Video Track sync
        if (activeMain != null && activeMain.first.kind == MediaKind.VIDEO) {
            val (clip, clipStartMs) = activeMain
            val localMediaPosMs = (state.playheadMs - clipStartMs + clip.trimStartMs)
                .coerceIn(clip.trimStartMs, clip.trimEndMs)

            if (loadedMainClipId != clip.id || loadedMainUri != clip.uriString) {
                loadedMainClipId = clip.id
                loadedMainUri = clip.uriString
                mainVideoPlayer.setMediaItem(MediaItem.fromUri(clip.uriString.toUri()))
                mainVideoPlayer.prepare()
                mainVideoPlayer.seekTo(localMediaPosMs)
            } else if (forceSeek || abs(mainVideoPlayer.currentPosition - localMediaPosMs) > 220L) {
                mainVideoPlayer.seekTo(localMediaPosMs)
            }

            val effectiveGain = VolumeAutomation.evaluateCompositeGain(
                master = state.masterVolume,
                track = state.mainTrackVolume,
                clip = clip.volumeAutomation,
                projectTimeMs = state.playheadMs,
                clipStartMs = clipStartMs
            )

            val hasEnhanced = !clip.enhancedAudioPath.isNullOrBlank() && File(clip.enhancedAudioPath).exists()
            if (hasEnhanced) {
                // Mute raw video audio and play MossFormer2 enhanced WAV in sync
                mainVideoPlayer.volume = 0f
                val enhancedPath = clip.enhancedAudioPath!!
                if (loadedEnhancedPath != enhancedPath) {
                    loadedEnhancedPath = enhancedPath
                    enhancedAudioPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(enhancedPath))))
                    enhancedAudioPlayer.prepare()
                    enhancedAudioPlayer.seekTo(localMediaPosMs)
                } else if (forceSeek || abs(enhancedAudioPlayer.currentPosition - localMediaPosMs) > 220L) {
                    enhancedAudioPlayer.seekTo(localMediaPosMs)
                }
                enhancedAudioPlayer.volume = effectiveGain.coerceIn(0f, 1f)
                enhancedAudioPlayer.playWhenReady = state.isPlaying
            } else {
                enhancedAudioPlayer.playWhenReady = false
                mainVideoPlayer.volume = effectiveGain.coerceIn(0f, 1f)
            }

            mainVideoPlayer.playWhenReady = state.isPlaying
        } else {
            mainVideoPlayer.playWhenReady = false
            enhancedAudioPlayer.playWhenReady = false
        }

        // 2. Audio Track & Video Overlay audio sync
        val activeAudioIds = mutableSetOf<String>()

        for (audioClip in state.audioClips) {
            if (state.playheadMs in audioClip.startMs until audioClip.endMs) {
                activeAudioIds.add(audioClip.id)
                val uri = if (!audioClip.enhancedAudioPath.isNullOrBlank() && File(audioClip.enhancedAudioPath).exists()) {
                    Uri.fromFile(File(audioClip.enhancedAudioPath))
                } else {
                    audioClip.uriString.toUri()
                }
                val localPos = (state.playheadMs - audioClip.startMs + audioClip.trimStartMs)
                    .coerceIn(audioClip.trimStartMs, audioClip.trimEndMs)
                val gain = VolumeAutomation.evaluateCompositeGain(
                    master = state.masterVolume,
                    track = state.audioTrackVolume,
                    clip = audioClip.volumeAutomation,
                    projectTimeMs = state.playheadMs,
                    clipStartMs = audioClip.startMs
                )
                syncSecondaryAudio(audioClip.id, uri, localPos, gain, state.isPlaying, forceSeek)
            }
        }

        for (track in state.overlayTracks) {
            if (!track.isVisible) continue
            for (item in track.items) {
                if (item.type == OverlayType.VIDEO && item.uriString != null &&
                    state.playheadMs in item.startMs until item.endMs
                ) {
                    activeAudioIds.add(item.id)
                    val uri = if (!item.enhancedAudioPath.isNullOrBlank() && File(item.enhancedAudioPath).exists()) {
                        Uri.fromFile(File(item.enhancedAudioPath))
                    } else {
                        item.uriString.toUri()
                    }
                    val localPos = (state.playheadMs - item.startMs + item.trimStartMs)
                        .coerceIn(item.trimStartMs, item.trimEndMs)
                    val gain = VolumeAutomation.evaluateCompositeGain(
                        master = state.masterVolume,
                        track = track.volumeAutomation,
                        clip = item.volumeAutomation,
                        projectTimeMs = state.playheadMs,
                        clipStartMs = item.startMs
                    )
                    syncSecondaryAudio(item.id, uri, localPos, gain, state.isPlaying, forceSeek)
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

    fun release() {
        mainVideoPlayer.release()
        enhancedAudioPlayer.release()
        previewComparePlayer.release()
        audioTrackPlayers.values.forEach { it.release() }
        audioTrackPlayers.clear()
    }
}
