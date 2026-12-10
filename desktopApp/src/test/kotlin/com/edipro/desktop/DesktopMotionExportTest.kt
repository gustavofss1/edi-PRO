package com.edipro.desktop

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class DesktopMotionExportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun renderPreviewAndExportMp4SupportTransitionsAndOverlayAnimations() = runBlocking {
        val redImgFile = tempFolder.newFile("red.png")
        val blueImgFile = tempFolder.newFile("blue.png")

        fun writeSolidPng(file: File, color: Color) {
            val img = BufferedImage(320, 180, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.color = color
            g.fillRect(0, 0, 320, 180)
            g.dispose()
            ImageIO.write(img, "png", file)
        }

        writeSolidPng(redImgFile, Color(220, 30, 30))
        writeSolidPng(blueImgFile, Color(30, 80, 230))

        val c1 = MainClip(
            uriString = redImgFile.absolutePath,
            displayName = "Red",
            kind = MediaKind.IMAGE,
            sourceDurationMs = 1_500L,
            trimStartMs = 0L,
            trimEndMs = 1_500L,
            transitionOut = ClipTransition(ClipTransitionType.DISSOLVE, durationMs = 600L)
        )
        val c2 = MainClip(
            uriString = blueImgFile.absolutePath,
            displayName = "Blue",
            kind = MediaKind.IMAGE,
            sourceDurationMs = 1_500L,
            trimStartMs = 0L,
            trimEndMs = 1_500L
        )
        val animatedText = OverlayItem(
            type = OverlayType.TEXT,
            displayName = "Título",
            startMs = 200L,
            sourceDurationMs = 2_400L,
            trimStartMs = 0L,
            trimEndMs = 2_400L,
            textStyle = TextStyleConfig(text = "EdiPRO Motion"),
            animation = OverlayAnimationConfig(
                inType = OverlayInOutAnimType.TYPEWRITER,
                inDurationMs = 800L,
                outType = OverlayInOutAnimType.POP_BOUNCE,
                outDurationMs = 500L,
                loopType = OverlayLoopAnimType.PULSE
            )
        )

        val stateDissolve = ProjectState(
            aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
            exportResolution = ExportResolution.HD_720,
            mainClips = listOf(c1, c2),
            overlayTracks = listOf(OverlayTrack(name = "Camada 1", items = listOf(animatedText)))
        )

        val exporter = DesktopVideoExportEngine()

        // Mid-point of DISSOLVE cut (1500ms) should blend red and blue (~purple, non-zero R and B)
        val midDissolve = exporter.renderPreviewFrame(stateDissolve, timeMs = 1_500L, longEdgePx = 320)
        val midPx = Color(midDissolve.getRGB(midDissolve.width / 8, midDissolve.height / 8))
        assertTrue("Expected blended Red channel > 50, got ${midPx.red}", midPx.red > 50)
        assertTrue("Expected blended Blue channel > 50, got ${midPx.blue}", midPx.blue > 50)

        // WIPE_LEFT at progress=0.5 should show Blue on left side and Red on right side
        val stateWipe = stateDissolve.copy(
            mainClips = listOf(
                c1.copy(transitionOut = ClipTransition(ClipTransitionType.WIPE_LEFT, 600L)),
                c2
            )
        )
        val midWipe = exporter.renderPreviewFrame(stateWipe, timeMs = 1_500L, longEdgePx = 320)
        val leftCorner = Color(midWipe.getRGB(16, 16))
        val rightCorner = Color(midWipe.getRGB(midWipe.width - 16, 16))
        assertTrue("Left side during wipe should be incoming Blue (${leftCorner.blue} > ${leftCorner.red})", leftCorner.blue > leftCorner.red)
        assertTrue("Right side during wipe should still be outgoing Red (${rightCorner.red} > ${rightCorner.blue})", rightCorner.red > rightCorner.blue)

        // Full MP4 export completes cleanly when FFmpeg is installed
        if (DesktopMediaEngine.isFfmpegAvailable) {
            val outMp4 = tempFolder.newFile("motion_test.mp4").apply { delete() }
            val result = exporter.exportProjectToMp4(stateDissolve, outMp4) { _, _ -> }
            assertTrue("Export failed: ${result.exceptionOrNull()}", result.isSuccess)
            assertTrue("Output MP4 should exist and be non-empty", outMp4.exists() && outMp4.length() > 1_000L)
        }
    }
}
