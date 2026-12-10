package com.edipro.desktop

import com.edipro.desktop.ai.AiWorkerRequest
import com.edipro.desktop.ai.AiWorkerResponse
import com.edipro.desktop.ai.DesktopAiWorkerClient
import com.edipro.desktop.ai.DesktopAiWorkerMain
import com.edipro.desktop.fonts.DesktopFontCatalog
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.platform.SystemMemoryInspector
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopMediaAndPlatformTest {

    @Test
    fun parseProcMemInfoHandlesZorin8GbSnapshot() {
        val sample = """
            MemTotal:        8048128 kB
            MemFree:         1120000 kB
            MemAvailable:    4210688 kB
            Buffers:          210000 kB
            Cached:          2950000 kB
        """.trimIndent()
        val snap = SystemMemoryInspector.parseProcMemInfo(sample)
        assertNotNull(snap)
        assertEquals(7859L, snap!!.totalMb)
        assertEquals(4112L, snap.availableMb)
    }

    @Test
    fun aiWorkerProtocolSerializesAndParsesProgress() {
        val parsed = DesktopAiWorkerClient.parseProgressLine("PROGRESS|0.625|Separando SCNet — bloco 5/8...")
        assertNotNull(parsed)
        assertEquals(0.625f, parsed!!.first, 1e-4f)
        assertEquals("Separando SCNet — bloco 5/8...", parsed.second)
        assertNull(DesktopAiWorkerClient.parseProgressLine("Some regular log line"))

        val req = AiWorkerRequest(
            jobType = DesktopAiWorkerMain.JOB_SCNET,
            resultFilePath = "/tmp/res.json",
            clipId = "clip-1",
            sourceFilePath = "/tmp/a.mp4",
            variantName = ScNetModelVariant.SCNET_MOBILE_2_75S.name
        )
        val encoded = DesktopAiWorkerMain.json.encodeToString(AiWorkerRequest.serializer(), req)
        val decoded = DesktopAiWorkerMain.json.decodeFromString(AiWorkerRequest.serializer(), encoded)
        assertEquals(req, decoded)

        val resp = AiWorkerResponse(success = true, beatBpm = 128, beatTimesMs = listOf(500L, 968L, 1437L))
        val respJson = DesktopAiWorkerMain.json.encodeToString(AiWorkerResponse.serializer(), resp)
        val respDec = DesktopAiWorkerMain.json.decodeFromString(AiWorkerResponse.serializer(), respJson)
        assertEquals(128, respDec.beatBpm)
        assertEquals(3, respDec.beatTimesMs.size)
    }

    @Test
    fun desktopFontCatalogLoadsAllBundledGoogleFonts() {
        val all = DesktopFontCatalog.allFonts
        assertTrue("Expected at least 85 fonts, found ${all.size}", all.size >= 85)
        val montserrat = DesktopFontCatalog.getAwtFont("montserrat", 28f, isBold = false, isItalic = false)
        assertNotNull(montserrat)
        assertEquals(28f, montserrat.size2D, 0.1f)
    }

    @Test
    fun ffmpegRealProbeFrameWaveformAndMp4ExportRoundTrip() = runBlocking {
        assertTrue("FFmpeg must be installed for Desktop media tests", DesktopMediaEngine.isFfmpegAvailable)

        val tmpDir = Files.createTempDirectory("edipro_desktop_media_test").toFile()
        try {
            val sampleMp4 = File(tmpDir, "input.mp4")
            val gen = ProcessBuilder(
                "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "testsrc=duration=1.2:size=320x240:rate=24",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=1.2",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
                sampleMp4.absolutePath
            ).redirectErrorStream(true).start()
            gen.inputStream.readBytes()
            assertEquals("Synthetic input video creation failed", 0, gen.waitFor())
            assertTrue(sampleMp4.exists() && sampleMp4.length() > 1000L)

            val probe = DesktopMediaEngine.probeMedia(sampleMp4)
            assertTrue(probe.hasVideo)
            assertTrue(probe.hasAudio)
            assertEquals(320, probe.width)
            assertEquals(240, probe.height)
            assertTrue("Duration should be ~1200ms, got ${probe.durationMs}", probe.durationMs in 900L..1600L)

            val frame = DesktopMediaEngine.extractVideoFrame(sampleMp4, 400L, maxDim = 240)
            assertNotNull("extractVideoFrame must decode a frame", frame)
            assertEquals(240, frame!!.width)

            val pcm = DesktopMediaEngine.extractAudioPcm(sampleMp4, sampleRate = 16_000, channels = 1)
            assertTrue("PCM should have > 10000 samples, got ${pcm.size}", pcm.size > 10_000)

            val peaks = DesktopMediaEngine.extractWaveformPeaks(sampleMp4, barCount = 32)
            assertEquals(32, peaks.size)

            // Build a complete project with Color Studio + Styled Text Overlay and export to MP4
            val proj = ProjectState(
                projectName = "Teste Zorin Export",
                aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
                exportResolution = ExportResolution.HD_720,
                mainClips = listOf(
                    MainClip(
                        uriString = sampleMp4.absolutePath,
                        displayName = "Clip 1",
                        kind = MediaKind.VIDEO,
                        sourceDurationMs = 1_000L,
                        trimStartMs = 0L,
                        trimEndMs = 800L,
                        enhance = ColorGradePreset.HDR_VIVID.toEnhanceData()
                    )
                ),
                overlayTracks = listOf(
                    OverlayTrack(
                        name = "Camada 1",
                        items = listOf(
                            OverlayItem(
                                type = OverlayType.TEXT,
                                displayName = "ZORIN OK",
                                startMs = 0L,
                                sourceDurationMs = 800L,
                                trimStartMs = 0L,
                                trimEndMs = 800L,
                                textStyle = TextStyleConfig(text = "ZORIN OK", fontId = "montserrat")
                            )
                        )
                    )
                )
            )

            // Test WYSIWYG preview render
            val previewImg = DesktopVideoExportEngine().renderPreviewFrame(proj, 200L, longEdgePx = 320)
            assertEquals(320, previewImg.width)
            assertEquals(180, previewImg.height)

            // Test full MP4 export
            val outMp4 = File(tmpDir, "exported.mp4")
            val exportRes = DesktopVideoExportEngine().exportProjectToMp4(proj, outMp4) { _, _ -> }
            assertTrue("Export failed: ${exportRes.exceptionOrNull()?.message}", exportRes.isSuccess)
            assertTrue(outMp4.exists() && outMp4.length() > 2000L)

            val outProbe = DesktopMediaEngine.probeMedia(outMp4)
            assertTrue(outProbe.hasVideo)
            assertTrue(outProbe.hasAudio)

            // Test DesktopProjectRepository save + portable .edipro.zip export/import
            val repo = DesktopProjectRepository(File(tmpDir, "repo_projects"))
            repo.saveProject(proj)
            assertEquals(1, repo.listProjects().size)
            val portableZip = File(tmpDir, "handoff.edipro.zip")
            val expSum = repo.exportPortableBundle(proj.projectId, portableZip).getOrThrow()
            assertEquals(1, expSum.bundledMediaCount)
            val reimported = repo.importPortableBundle(portableZip).getOrThrow()
            assertEquals("Teste Zorin Export", reimported.projectName)
            assertTrue(File(reimported.mainClips.first().uriString).exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
