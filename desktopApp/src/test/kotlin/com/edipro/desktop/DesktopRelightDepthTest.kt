package com.edipro.desktop

import com.edipro.desktop.media.DesktopRelightDepth
import com.edipro.desktop.ui.previewDetailTier
import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.ai.RelightDepthCodec
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.VirtualLight3D
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

class DesktopRelightDepthTest {

    private fun tempDir(): File = File(System.getProperty("java.io.tmpdir"), "edipro_relight_depth_${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun sixteenBitDepthPngRoundTripsThroughImageIo() {
        val dir = tempDir()
        try {
            val w = 61
            val h = 37
            val depth = FloatArray(w * h) { i -> ((i * 7919) % 65536) / 65535f }
            val file = File(dir, "depth_00000.png")
            DesktopRelightDepth.writeDepthPng(depth, w, h, file)
            val grid = requireNotNull(DesktopRelightDepth.readDepthPng(file)) { "depth PNG could not be read" }
            assertEquals(w, grid.width)
            assertEquals(h, grid.height)
            for (i in depth.indices) {
                assertTrue("sample $i: ${depth[i]} -> ${grid.values[i]}", abs(depth[i] - grid.values[i]) <= 0.5f / 65535f + 1e-7f)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacyEightBitGrayPngsDecodeExactly() {
        val dir = tempDir()
        try {
            val w = 16
            val h = 16
            val gray = BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY)
            val rgb = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until h) for (x in 0 until w) {
                val v = y * w + x
                gray.raster.setSample(x, y, 0, v)
                rgb.setRGB(x, y, (v shl 16) or (v shl 8) or v)
            }
            val grayFile = File(dir, "gray.png").also { ImageIO.write(gray, "png", it) }
            val rgbFile = File(dir, "rgb.png").also { ImageIO.write(rgb, "png", it) }
            val expected = FloatArray(256) { it / 255f }
            assertArrayEquals(expected, DesktopRelightDepth.readDepthPng(grayFile)!!.values, 0f)
            assertArrayEquals(expected, DesktopRelightDepth.readDepthPng(rgbFile)!!.values, 0f)

            val gray16 = BufferedImage(w, h, BufferedImage.TYPE_USHORT_GRAY)
            for (y in 0 until h) for (x in 0 until w) gray16.raster.setSample(x, y, 0, (y * w + x) * 257)
            val g16File = File(dir, "gray16.png").also { ImageIO.write(gray16, "png", it) }
            assertArrayEquals(expected, DesktopRelightDepth.readDepthPng(g16File)!!.values, 1e-6f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun blendedAndOrientedRequestsResolveAndCacheFields() {
        val dir = tempDir()
        try {
            val w = 40
            val h = 20
            val a = FloatArray(w * h) { 0.2f }
            val b = FloatArray(w * h) { 0.6f }
            DesktopRelightDepth.writeDepthPng(a, w, h, File(dir, "depth_00000.png"))
            DesktopRelightDepth.writeDepthPng(b, w, h, File(dir, "depth_00001.png"))
            val req = RelightDepthRequest(
                pathA = File(dir, "depth_00000.png").absolutePath,
                pathB = File(dir, "depth_00001.png").absolutePath,
                blend = 0.5f
            )
            val mid = requireNotNull(DesktopRelightDepth.resolveGrid(req)) { "blended grid missing" }
            for (v in mid.values) assertEquals(0.4f, v, 1e-3f)

            val turned = DesktopRelightDepth.resolveGrid(
                req.oriented(CropRectConfig(left = 0.5f), flipHorizontal = false, flipVertical = false, rotateQuarterTurns = 1, sourceWidth = w, sourceHeight = h)
            )!!
            assertEquals(20, turned.width)
            assertEquals(20, turned.height)

            val guide = IntArray(80 * 40) { 0xFF808080.toInt() }
            val f1 = DesktopRelightDepth.preparedField(req, guide, 80, 40, 1.2f)
            val f2 = DesktopRelightDepth.preparedField(req, guide, 80, 40, 1.2f)
            assertTrue("prepared field is cached", f1 === f2)
            // A missing file falls back to the synthetic depth instead of failing.
            val missing = DesktopRelightDepth.preparedField(RelightDepthRequest(pathA = File(dir, "nope.png").absolutePath), guide, 80, 40, 1.2f)
            assertTrue(missing.width > 0)
        } finally {
            DesktopRelightDepth.clearCaches()
            dir.deleteRecursively()
        }
    }

    @Test
    fun parallelRelightMatchesSingleThreadedRender() {
        val w = 257
        val h = 301
        val px = IntArray(w * h) { i -> (0xFF shl 24) or ((i * 2654435761L).toInt() and 0xFFFFFF) }
        val dW = 64
        val dH = 75
        val depth = FloatArray(dW * dH) { i -> ((i % dW) + 2 * (i / dW)).toFloat() / (dW + 2 * dH) }
        val cfg = RelightData(
            ambientLevel = 0.55f,
            portraitBlur = 0.6f,
            lights = listOf(
                VirtualLight3D(id = "k", type = RelightLightType.POINT_3D, targetZone = RelightTargetZone.FOREGROUND, colorArgb = 0xFFFFB46BL, x = 0.26f, y = 0.3f, z = 0.85f, intensity = 1.55f, radius = 0.95f, softness = 0.5f),
                VirtualLight3D(id = "r", type = RelightLightType.RIM, targetZone = RelightTargetZone.FOREGROUND, colorArgb = 0xFF4FA8FFL, x = 0.88f, y = 0.4f, z = 0.55f, intensity = 1.45f, radius = 0.85f, softness = 0.28f)
            )
        )
        val field = Relight3DRenderer.prepareDepthField(depth, dW, dH, px, w, h, cfg.reliefStrength)
        val single = Relight3DRenderer.relightPixels(px, w, h, depth, dW, dH, cfg, 0L, preparedField = field)
        val parallel = DesktopRelightDepth.relightParallel(px, w, h, field, cfg, 0L)
        assertArrayEquals(single, parallel)
        val codec = RelightDepthCodec.encodeArgbPixel(0.5f)
        assertEquals(0xFF, codec ushr 24)
    }

    @Test
    fun previewDetailTierStartsAt560AtFullSize() {
        assertEquals(420, previewDetailTier(isPlaying = true, zoom = 3f))
        assertEquals(560, previewDetailTier(isPlaying = false, zoom = 1f))
        assertEquals(560, previewDetailTier(isPlaying = false, zoom = 0.5f))
        assertEquals(560, previewDetailTier(isPlaying = false, zoom = 1.0001f))
        assertEquals(720, previewDetailTier(isPlaying = false, zoom = 1.2f))
        assertEquals(880, previewDetailTier(isPlaying = false, zoom = 1.45f))
        assertEquals(1200, previewDetailTier(isPlaying = false, zoom = 2f))
        // Capped: deep zoom enlarges a 1280-px frame instead of rendering 1920 px on every scrub step.
        assertEquals(1280, previewDetailTier(isPlaying = false, zoom = 3f))
        assertEquals(1280, previewDetailTier(isPlaying = false, zoom = 8f))
        // Up to the cap the tier always covers the zoomed 560-px frame.
        var z = 1f
        while (z <= 2.28f) {
            assertTrue("zoom $z", previewDetailTier(false, z) >= (560f * z - 0.5f).toInt())
            z += 0.05f
        }
    }

    @Test
    fun analysisCacheSweepRemovesStaleAndLeastRecentlyUsedFolders() {
        val root = tempDir()
        try {
            val day = 24L * 60 * 60 * 1000
            val now = System.currentTimeMillis()
            fun analysis(name: String, frames: Int, ageDays: Long, tmp: Boolean = false, finished: Boolean = frames > 0): File {
                val dir = File(root, name).apply { mkdirs() }
                repeat(frames) { File(dir, String.format("depth_%05d.png", it)).writeBytes(ByteArray(1000)) }
                if (finished) File(dir, ".complete").createNewFile()
                if (tmp) File(dir, "_tmp_src").apply { mkdirs() }.also { t ->
                    File(t, "frame_00001.jpg").writeBytes(ByteArray(10))
                    t.setLastModified(now - ageDays * day)
                }
                dir.setLastModified(now - ageDays * day)
                return dir
            }
            val old = analysis("clip1_100", frames = 5, ageDays = 30, tmp = true)
            val older = analysis("clip2_200", frames = 5, ageDays = 60)
            val recent = analysis("clip3_300", frames = 5, ageDays = 0)
            val crashed = analysis("clip4_400", frames = 0, ageDays = 2, tmp = true)
            val current = analysis("clip5_500", frames = 0, ageDays = 0, tmp = true)
            // Budget for about two folders: the crashed one and the least recently used one go.
            // regress E2E-7: killed mid-analysis (a few depth frames, scratch frames, no completion marker).
            val killed = analysis("clip7_700", frames = 1, ageDays = 1, tmp = true, finished = false)
            val removed = DesktopRelightDepth.sweepAnalysisCache(root, setOf(current.name), budgetBytes = 11_000L, nowMs = now, projectsDir = null)
            assertEquals(3, removed)
            assertTrue("análise interrompida ficou no cache", !killed.exists())
            assertTrue(!crashed.exists())
            assertTrue(!older.exists())
            assertTrue(old.exists() && recent.exists() && current.exists())
            assertTrue("stale scratch folder kept", !File(old, "_tmp_src").exists())
            assertTrue("scratch folder of the running analysis removed", File(current, "_tmp_src").exists())

            // regress E2E-1: an analysis a saved project still uses is kept even when it is the least recently used.
            val projects = File(root.parentFile, "${root.name}_projects").apply { mkdirs() }
            try {
                val inUse = analysis("clip6_600", frames = 5, ageDays = 90)
                File(projects, "p1.json").writeText("""{"relight":{"frameDir":"${inUse.absolutePath}/","depthImagePath":null}}""")
                val removed2 = DesktopRelightDepth.sweepAnalysisCache(root, emptySet(), budgetBytes = 1_000L, nowMs = now, projectsDir = projects)
                assertTrue("análise usada por um projeto salvo foi apagada", inUse.exists())
                assertTrue(removed2 >= 1)
                assertTrue(!old.exists())
            } finally {
                projects.deleteRecursively()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
