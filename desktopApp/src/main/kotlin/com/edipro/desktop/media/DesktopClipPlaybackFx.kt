package com.edipro.desktop.media

import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.ProjectState
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Desktop side of the clip functions (reverse playback, video fades): frame decoding helpers and the
 * main-clip fade to the canvas background, shared by preview and MP4 export.
 */
object DesktopClipPlaybackFx {

    private val TAIL_RETRY_STEPS_MS = longArrayOf(50L, 250L)

    /**
     * FFmpeg returns no frame when asked for a time past the last frame's pts (the last few ms of a file),
     * which is exactly where reversed clips start. Step back a little instead of showing a black frame.
     */
    fun extractClipFrame(file: File, timeMs: Long, minTimeMs: Long, maxDim: Int): BufferedImage? {
        DesktopMediaEngine.extractVideoFrame(file, timeMs, maxDim)?.let { return it }
        if (!file.exists()) return null
        var last = timeMs
        for (step in TAIL_RETRY_STEPS_MS) {
            val t = max(minTimeMs, timeMs - step)
            if (t >= last) break
            DesktopMediaEngine.extractVideoFrame(file, t, maxDim)?.let { return it }
            last = t
        }
        return null
    }

    /**
     * Fades a fully rendered main-clip frame toward what the canvas shows where no clip is present (black by
     * default, otherwise the canvas colour/gradient), so "Fade de vídeo" also fades the clip's own blurred
     * background, cutout scenery and masks.
     */
    fun applyMainClipVideoFade(
        frame: BufferedImage,
        clip: MainClip,
        clipStartMs: Long,
        localMs: Long,
        state: ProjectState
    ): BufferedImage {
        if (clip.videoFadeInMs <= 0L && clip.videoFadeOutMs <= 0L) return frame
        val durationMs = state.effectiveDurationMs(clip, clipStartMs)
        val alpha = ClipFadeMath.videoFadeAlpha(localMs, durationMs, clip.videoFadeInMs, clip.videoFadeOutMs)
        if (alpha >= 0.999f) return frame

        val target = if (frame.type == BufferedImage.TYPE_INT_ARGB) frame else DesktopMediaEngine.toArgb(frame)
        val px = (target.raster.dataBuffer as DataBufferInt).data
        val k = (alpha.coerceIn(0f, 1f) * 256f).roundToInt()
        if (state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
            scaleTowardBlack(px, k)
        } else {
            val bg = BufferedImage(target.width, target.height, BufferedImage.TYPE_INT_ARGB)
            val g = bg.createGraphics()
            try {
                DesktopFrameCompositor.drawCanvasBackground(g, bg.width, bg.height, state.canvasBackground, null)
            } finally {
                g.dispose()
            }
            lerpTowardBackground(px, (bg.raster.dataBuffer as DataBufferInt).data, k)
        }
        return target
    }

    // Both passes keep pixels opaque: fading to the background must not reveal anything underneath.

    private fun scaleTowardBlack(px: IntArray, k: Int) {
        for (i in px.indices) {
            val p = px[i]
            val r = (((p ushr 16) and 0xFF) * k) ushr 8
            val g = (((p ushr 8) and 0xFF) * k) ushr 8
            val b = ((p and 0xFF) * k) ushr 8
            px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun lerpTowardBackground(px: IntArray, bg: IntArray, k: Int) {
        val n = minOf(px.size, bg.size)
        for (i in 0 until n) {
            val p = px[i]
            val q = bg[i]
            val qr = (q ushr 16) and 0xFF
            val qg = (q ushr 8) and 0xFF
            val qb = q and 0xFF
            val r = qr + (((((p ushr 16) and 0xFF) - qr) * k) shr 8)
            val g = qg + (((((p ushr 8) and 0xFF) - qg) * k) shr 8)
            val b = qb + ((((p and 0xFF) - qb) * k) shr 8)
            px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
