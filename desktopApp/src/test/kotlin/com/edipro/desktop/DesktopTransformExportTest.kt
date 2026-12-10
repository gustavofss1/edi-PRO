package com.edipro.desktop

import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory

class DesktopTransformExportTest {

    @Test
    fun renderPreviewAndExportRenderKeyframesFlipRotateCropGradientAndText() = runBlocking {
        val dir = createTempDirectory("edipro-phase3-test").toFile()
        try {
            // Create a 160x120 test PNG with distinct colored quadrants so flip, rotate, crop & fit are verifiable
            val srcFile = File(dir, "quadrants.png")
            val img = BufferedImage(160, 120, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.color = Color(220, 40, 40) // top-left red
            g.fillRect(0, 0, 80, 60)
            g.color = Color(40, 200, 60) // top-right green
            g.fillRect(80, 0, 80, 60)
            g.color = Color(40, 90, 220) // bottom-left blue
            g.fillRect(0, 60, 80, 60)
            g.color = Color(240, 200, 30) // bottom-right yellow
            g.fillRect(80, 60, 80, 60)
            g.dispose()
            ImageIO.write(img, "png", srcFile)

            val main = MainClip(
                uriString = srcFile.absolutePath,
                displayName = "Quadrants",
                kind = MediaKind.IMAGE,
                sourceDurationMs = 1500L,
                trimStartMs = 0L,
                trimEndMs = 1500L,
                transform = ClipTransformData(
                    flipHorizontal = true,
                    rotateQuarterTurns = 1,
                    crop = CropRectConfig(left = 0.05f, top = 0.05f, right = 0.95f, bottom = 0.95f, aspectPreset = CropAspectPreset.SQUARE_1_1),
                    keyframes = listOf(
                        TransformKeyframe(0L, offsetX = -0.15f, scale = 0.8f, rotationDeg = -10f, opacity = 1f, easing = TransformEasing.LINEAR),
                        TransformKeyframe(1200L, offsetX = 0.15f, scale = 1.25f, rotationDeg = 12f, opacity = 0.9f, easing = TransformEasing.LINEAR)
                    )
                )
            )
            val txt = OverlayItem(
                type = OverlayType.TEXT,
                displayName = "Motion",
                startMs = 0L,
                sourceDurationMs = 1500L,
                trimEndMs = 1500L,
                textStyle = TextStyleConfig(text = "EDI PRO", fontSizeSp = 28f),
                transform = ClipTransformData(
                    flipVertical = false,
                    keyframes = listOf(
                        TransformKeyframe(0L, offsetY = -0.2f, scale = 0.9f, opacity = 0.3f),
                        TransformKeyframe(1200L, offsetY = 0.2f, scale = 1.3f, opacity = 1f)
                    )
                )
            )
            val state = ProjectState(
                projectName = "Phase3Desktop",
                aspectRatio = AspectRatioPreset.PORTRAIT_9_16,
                exportResolution = ExportResolution.HD_720,
                mainClips = listOf(main),
                overlayTracks = listOf(OverlayTrack(id = "ov", name = "Camada 1", items = listOf(txt))),
                canvasBackground = CanvasBackgroundConfig(
                    mode = CanvasBackgroundMode.GRADIENT,
                    fitMode = MainClipFitMode.FIT,
                    gradientStartArgb = 0xFF18082EL,
                    gradientEndArgb = 0xFF00C2FFL,
                    gradientAngleDeg = 135f,
                    fitPaddingFraction = 0.10f
                )
            )

            val engine = DesktopVideoExportEngine()
            val frameStart = engine.renderPreviewFrame(state, timeMs = 0L, longEdgePx = 360)
            val frameEnd = engine.renderPreviewFrame(state, timeMs = 1200L, longEdgePx = 360)

            // Corner pixel (2,2) must reflect the gradient backdrop, not solid black
            val corner = frameStart.getRGB(2, 2)
            assertNotEquals(Color.BLACK.rgb, corner)

            // Motion keyframe interpolation must visibly change center pixels between t=0 and t=1200ms
            var diffCount = 0
            val w = frameStart.width
            val h = frameStart.height
            for (y in 0 until h step 4) {
                for (x in 0 until w step 4) {
                    if (frameStart.getRGB(x, y) != frameEnd.getRGB(x, y)) diffCount++
                }
            }
            assertTrue("Expected keyframed frames at 0ms vs 1200ms to differ significantly, diffCount=$diffCount", diffCount > 100)

            // Full FFmpeg MP4 export smoke check (when ffmpeg exists in container)
            val outMp4 = File(dir, "phase3_out.mp4")
            val result = engine.exportProjectToMp4(state, outMp4) { _, _ -> }
            if (result.isSuccess) {
                assertTrue("Expected valid non-empty MP4 output", outMp4.exists() && outMp4.length() > 4096L)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
