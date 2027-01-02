package com.edipro.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.media.DesktopRelightDepth
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.desktop.ui.DesktopInspectorPane
import com.edipro.desktop.ui.ZorinColors
import com.edipro.desktop.ui.ZorinStudioTheme
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.SelectionTarget
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory

/** The Luz 3D panel tells when a clip's analysed depth map is gone from the disk (recalculated with the button below). */
class DesktopRelightMissingDepthNoticeTest {

    private var clock = 0L

    private fun ImageComposeScene.frame(): Image {
        Snapshot.sendApplyNotifications()
        clock += 16_000_000L
        return render(clock)
    }

    private fun Image.png(): ByteArray = encodeToData(EncodedImageFormat.PNG)!!.bytes

    /** Pixels close to the amber accent of the notice (its border, icon, text and button). */
    private fun amberPixels(png: ByteArray): Int {
        val img = ImageIO.read(png.inputStream())
        val accent = ZorinColors.AccentAmber
        val ar = (accent.red * 255).toInt()
        val ag = (accent.green * 255).toInt()
        val ab = (accent.blue * 255).toInt()
        var n = 0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val p = img.getRGB(x, y)
            val dr = ((p ushr 16) and 0xFF) - ar
            val dg = ((p ushr 8) and 0xFF) - ag
            val db = (p and 0xFF) - ab
            if (dr * dr + dg * dg + db * db < 40 * 40) n++
        }
        return n
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000L
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Tempo esgotado esperando: $what")
            Thread.sleep(20L)
        }
    }

    @Test
    fun missingAnalysedDepthIsReportedFromTheFiles() {
        val dir = createTempDirectory("edipro-depth-missing").toFile()
        try {
            assertFalse(DesktopRelightDepth.isAnalysedDepthMissing(null))
            assertFalse(DesktopRelightDepth.isAnalysedDepthMissing(RelightData(hasAiDepthMap = false)))
            val photo = File(dir, "depth_photo.png")
            val still = RelightData(hasAiDepthMap = true, depthImagePath = photo.absolutePath)
            assertTrue(DesktopRelightDepth.isAnalysedDepthMissing(still))
            assertTrue(DesktopRelightDepth.isAnalysedDepthMissing(RelightData(hasAiDepthMap = true)))
            DesktopRelightDepth.writeDepthPng(FloatArray(4) { 0.5f }, 2, 2, photo)
            assertFalse(DesktopRelightDepth.isAnalysedDepthMissing(still))

            val video = RelightData(hasAiDepthMap = true, isVideoSequence = true, frameDir = dir.absolutePath, frameCount = 3, startFrameIndex = 2)
            assertTrue(DesktopRelightDepth.isAnalysedDepthMissing(video))
            DesktopRelightDepth.writeDepthPng(FloatArray(4) { 0.5f }, 2, 2, File(dir, "depth_00002.png"))
            assertFalse(DesktopRelightDepth.isAnalysedDepthMissing(video))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun luz3dPanelShowsTheNoticeOnlyWhileTheDepthFileIsMissing() {
        val dir = createTempDirectory("edipro-depth-notice").toFile()
        val repo = DesktopProjectRepository(projectsDir = File(dir, "projects"))
        val c = DesktopEditorController(repository = repo)
        try {
            val png = File(dir, "quadro.png")
            ImageIO.write(BufferedImage(64, 36, BufferedImage.TYPE_INT_RGB), "png", png)
            val gone = File(dir, "analise_apagada/depth_photo.png")
            val clip = MainClip(
                uriString = png.absolutePath,
                displayName = "Quadro",
                kind = MediaKind.IMAGE,
                sourceDurationMs = 3_000L,
                trimStartMs = 0L,
                trimEndMs = 3_000L,
                relight = RelightData(hasAiDepthMap = true, depthImagePath = gone.absolutePath)
            )
            val st = ProjectState(projectName = "Luz", aspectRatio = AspectRatioPreset.PORTRAIT_9_16, mainClips = listOf(clip))
            repo.saveProject(st)
            c.openProject(st.projectId)
            waitUntil("projeto aberto") { c.projectState.value.projectId == st.projectId }
            c.setSelection(SelectionTarget.MainClipTarget(clip.id))
            c.selectTool(DesktopToolTab.RELIGHT)

            val scene = ImageComposeScene(543, 1050, Density(1.5f)) {
                ZorinStudioTheme {
                    Box(Modifier.fillMaxSize().background(ZorinColors.BgDeep)) {
                        DesktopInspectorPane(c, Modifier.width(362.dp).fillMaxHeight())
                    }
                }
            }
            try {
                repeat(3) { scene.frame() }
                val missing = scene.frame().png()
                // A picture of the panel for the showcase (build output only).
                runCatching { File("build/ui-shots").apply { mkdirs() }.resolve("luz3d_mapa_ausente.png").writeBytes(missing) }

                // Once the clip points at a depth map that exists, the notice goes away.
                val present = File(dir, "analise/depth_photo.png")
                DesktopRelightDepth.writeDepthPng(FloatArray(4) { 0.5f }, 2, 2, present)
                c.mutateActiveRelight { it.copy(depthImagePath = present.absolutePath) }
                repeat(3) { scene.frame() }
                val found = scene.frame().png()
                val withNotice = amberPixels(missing)
                val without = amberPixels(found)
                assertTrue("aviso não apareceu ($withNotice px âmbar com o mapa ausente, $without com ele)", withNotice > without + 150)

                // Deleting the analysis while the panel stays open brings the notice back within a few seconds.
                assertTrue(present.delete())
                val end = System.currentTimeMillis() + 10_000L
                var back = amberPixels(scene.frame().png())
                while (back <= without + 150 && System.currentTimeMillis() < end) {
                    Thread.sleep(250L)
                    back = amberPixels(scene.frame().png())
                }
                assertTrue("aviso não voltou depois de apagar o mapa ($back px âmbar, $without sem o aviso)", back > without + 150)
            } finally {
                scene.close()
            }
        } finally {
            c.shutdown()
            dir.deleteRecursively()
        }
    }
}
