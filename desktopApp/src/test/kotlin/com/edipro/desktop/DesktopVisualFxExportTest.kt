package com.edipro.desktop

import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MaskShapeType
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class DesktopVisualFxExportTest {

    @Test
    fun previewAndExportRenderChromaKeyMaskVideoEffectAndBlendMode() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "edipro_phase2_test_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
        try {
            // Solid bright blue background photo on Main Track
            val bgFile = File(dir, "bg_blue.png")
            val bgImg = BufferedImage(160, 160, BufferedImage.TYPE_INT_ARGB).apply {
                val g = createGraphics()
                g.color = Color(25, 90, 235)
                g.fillRect(0, 0, 160, 160)
                g.dispose()
            }
            ImageIO.write(bgImg, "png", bgFile)

            // Green-screen overlay with small red square strictly in the center (corners are pure green)
            val greenOverlayFile = File(dir, "green_subject.png")
            val greenImg = BufferedImage(160, 160, BufferedImage.TYPE_INT_ARGB).apply {
                val g = createGraphics()
                g.color = Color(0, 209, 72) // #00D148 studio green
                g.fillRect(0, 0, 160, 160)
                g.color = Color(240, 35, 35)
                g.fillRect(60, 60, 40, 40)
                g.dispose()
            }
            ImageIO.write(greenImg, "png", greenOverlayFile)

            // White flare on pure black backdrop for SCREEN blend test
            val flareFile = File(dir, "flare_screen.png")
            val flareImg = BufferedImage(160, 160, BufferedImage.TYPE_INT_ARGB).apply {
                val g = createGraphics()
                g.color = Color.BLACK
                g.fillRect(0, 0, 160, 160)
                g.color = Color(220, 220, 40)
                g.fillRect(65, 65, 30, 30)
                g.dispose()
            }
            ImageIO.write(flareImg, "png", flareFile)

            val mainClip = MainClip(
                id = "m1",
                uriString = bgFile.absolutePath,
                displayName = "Fundo Azul",
                kind = MediaKind.IMAGE,
                sourceDurationMs = 1500L,
                videoEffect = VideoEffectConfig(VideoEffectType.SOFT_BLUR, intensity = 0.5f)
            )
            val chromaOverlay = OverlayItem(
                id = "ov_ck",
                type = OverlayType.IMAGE,
                uriString = greenOverlayFile.absolutePath,
                displayName = "Chroma Subject",
                startMs = 0L,
                sourceDurationMs = 1500L,
                trimStartMs = 0L,
                trimEndMs = 1500L,
                chromaKey = ChromaKeyConfig(enabled = true, keyColorArgb = 0xFF00D148L, intensity = 0.35f, smoothness = 0.12f),
                mask = MaskConfig(shape = MaskShapeType.CIRCLE, centerX = 0.5f, centerY = 0.5f, scaleX = 0.90f, scaleY = 0.90f)
            )
            val screenOverlay = OverlayItem(
                id = "ov_blend",
                type = OverlayType.IMAGE,
                uriString = flareFile.absolutePath,
                displayName = "Screen Flare",
                startMs = 0L,
                sourceDurationMs = 1500L,
                trimStartMs = 0L,
                trimEndMs = 1500L,
                offsetX = 0.55f,
                offsetY = 0.55f,
                blendMode = BlendModeType.SCREEN
            )

            val state = ProjectState(
                projectId = "phase2_test",
                projectName = "Phase 2 Test",
                aspectRatio = AspectRatioPreset.SQUARE_1_1,
                exportResolution = ExportResolution.HD_720,
                mainClips = listOf(mainClip),
                overlayTracks = listOf(
                    OverlayTrack(id = "t1", name = "Camada 1", items = listOf(chromaOverlay, screenOverlay))
                )
            )

            val engine = DesktopVideoExportEngine()

            // Verify chroma key + screen blend in preview frame:
            // Top-left (10,10) stays bright blue (NOT green, NOT black!)
            val frame = engine.renderPreviewFrame(state, timeMs = 500L, longEdgePx = 240)
            val cornerRgb = frame.getRGB(10, 10)
            val cR = (cornerRgb ushr 16) and 0xFF
            val cG = (cornerRgb ushr 8) and 0xFF
            val cB = cornerRgb and 0xFF
            assertTrue("Top-left must retain blue main track behind keyed/screen overlays, got RGB=($cR,$cG,$cB)", cB > 180 && cG < 120)

            // Center (w/2, h/2) has red chroma subject intact
            val centerRgb = frame.getRGB(frame.width / 2, frame.height / 2)
            val mR = (centerRgb ushr 16) and 0xFF
            val mG = (centerRgb ushr 8) and 0xFF
            assertTrue("Center must show red subject after green chroma removal, got R=$mR G=$mG", mR > 180 && mG < 100)

            // Export actual MP4 via FFmpeg
            if (com.edipro.desktop.media.DesktopMediaEngine.isFfmpegAvailable) {
                val outMp4 = File(dir, "phase2_out.mp4")
                val result = engine.exportProjectToMp4(state, outMp4) { _, _ -> }
                assertTrue("Export should succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
                assertTrue("Exported MP4 must be non-empty", outMp4.exists() && outMp4.length() > 4096L)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
