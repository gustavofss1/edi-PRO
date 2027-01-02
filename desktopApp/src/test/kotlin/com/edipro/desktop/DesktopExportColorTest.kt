package com.edipro.desktop

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * The export is tagged BT.709, so its RGB -> YUV conversion must use the BT.709 matrix: a player decoding the file as
 * tagged must get the colours of the timeline back (with BT.601 an orange like (255, 115, 32) came back as (255, 123, 24)).
 */
class DesktopExportColorTest {

    @Test
    fun exportedColoursSurviveABt709Decode() = runBlocking {
        assertTrue("FFmpeg must be installed", DesktopMediaEngine.isFfmpegAvailable)
        val dir = Files.createTempDirectory("edipro_export_colour").toFile()
        try {
            val colours = listOf(intArrayOf(255, 115, 32), intArrayOf(40, 160, 220), intArrayOf(30, 200, 90))
            for ((k, rgb) in colours.withIndex()) {
                val png = File(dir, "solid$k.png")
                val img = BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB)
                val g = img.createGraphics()
                g.color = java.awt.Color(rgb[0], rgb[1], rgb[2])
                g.fillRect(0, 0, 320, 180)
                g.dispose()
                ImageIO.write(img, "png", png)
                val proj = ProjectState(
                    projectName = "Cor",
                    aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
                    exportResolution = ExportResolution.HD_720,
                    mainClips = listOf(
                        MainClip(
                            uriString = png.absolutePath, displayName = "Cor", kind = MediaKind.IMAGE,
                            sourceDurationMs = 600L, trimStartMs = 0L, trimEndMs = 600L
                        )
                    )
                )
                val out = File(dir, "out$k.mp4")
                val res = DesktopVideoExportEngine().exportProjectToMp4(proj, out) { _, _ -> }
                assertTrue("export failed: ${res.exceptionOrNull()?.message}", res.isSuccess)
                val raw = File(dir, "frame$k.rgb")
                val dec = ProcessBuilder(
                    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", out.absolutePath,
                    "-vf", "scale=in_color_matrix=bt709:in_range=tv", "-frames:v", "1", "-pix_fmt", "rgb24", "-f", "rawvideo",
                    raw.absolutePath
                ).redirectErrorStream(true).start()
                dec.inputStream.readBytes()
                assertEquals(0, dec.waitFor())
                val bytes = raw.readBytes()
                assertEquals(1280 * 720 * 3, bytes.size)
                val i = (360 * 1280 + 640) * 3
                val got = IntArray(3) { bytes[i + it].toInt() and 0xFF }
                for (c in 0..2) {
                    assertTrue(
                        "colour ${rgb.toList()} came back as ${got.toList()}",
                        abs(got[c] - rgb[c]) <= 2
                    )
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
