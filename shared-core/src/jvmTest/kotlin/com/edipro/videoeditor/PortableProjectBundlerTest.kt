package com.edipro.videoeditor

import com.edipro.videoeditor.data.MediaStreamOpener
import com.edipro.videoeditor.data.PortableProjectBundler
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.ColorGradePreset
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.model.VirtualLight3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files

class PortableProjectBundlerTest {

    @Test
    fun portableZipRoundTripCopiesMediaStripsLocalAiCachesAndPreservesEdits() {
        val tempRoot = Files.createTempDirectory("edipro_bundle_test").toFile()
        try {
            val srcVideo = File(tempRoot, "source_clip.mp4").apply { writeBytes(ByteArray(2048) { (it % 251).toByte() }) }
            val srcAudio = File(tempRoot, "voiceover.wav").apply { writeBytes(ByteArray(1024) { (it % 127).toByte() }) }
            val zipFile = File(tempRoot, "MeuVideo.edipro.zip")

            val original = ProjectState(
                projectId = "orig-android-id",
                projectName = "Vlog S23 para Zorin",
                mainClips = listOf(
                    MainClip(
                        uriString = "content://android.media/video/42",
                        displayName = "Vlog.mp4",
                        kind = MediaKind.VIDEO,
                        sourceDurationMs = 8_000L,
                        trimStartMs = 1_000L,
                        trimEndMs = 6_000L,
                        speedAutomation = SpeedAutomation(baseSpeed = 0.75f),
                        enhancedAudioPath = "/data/user/0/com.edipro/files/enhanced.wav",
                        relight = RelightData(
                            enabled = true,
                            hasAiDepthMap = true,
                            depthImagePath = "/data/user/0/com.edipro/files/depth.png",
                            lights = listOf(VirtualLight3D(name = "Key", x = 0.25f, y = 0.30f))
                        ),
                        enhance = VideoEnhanceData(
                            enabled = true,
                            preset = ColorGradePreset.CINEMA,
                            contrast = 0.28f,
                            upscaledImagePath = "/data/user/0/com.edipro/files/sr.webp"
                        ),
                        reframe = AutoReframeData(
                            enabled = true,
                            keyframes = listOf(ReframeKeyframe(0L, 0.35f, 0.45f, 1.2f, 0.9f))
                        )
                    )
                ),
                audioClips = listOf(
                    AudioClip(
                        uriString = "content://android.media/audio/7",
                        displayName = "Narração.wav",
                        startMs = 500L,
                        sourceDurationMs = 4_000L
                    )
                ),
                overlayTracks = listOf(
                    OverlayTrack(
                        id = "layer-auto-captions",
                        name = "Legendas IA",
                        items = listOf(
                            OverlayItem(
                                type = OverlayType.TEXT,
                                displayName = "OLÁ ZORIN!",
                                startMs = 200L,
                                sourceDurationMs = 2000L,
                                trimStartMs = 0L,
                                trimEndMs = 2000L,
                                textStyle = TextStyleConfig(text = "OLÁ ZORIN!", fontId = "anton")
                            )
                        )
                    )
                ),
                beatMarkersMs = listOf(500L, 1000L, 1500L)
            )

            val summary = PortableProjectBundler.exportToZipFile(
                state = original,
                targetZipFile = zipFile,
                mediaOpener = MediaStreamOpener { uri ->
                    when (uri) {
                        "content://android.media/video/42" -> FileInputStream(srcVideo) to "mp4"
                        "content://android.media/audio/7" -> FileInputStream(srcAudio) to "wav"
                        else -> null
                    }
                }
            )
            assertEquals(2, summary.bundledMediaCount)
            assertTrue("ZIP bundle must be non-empty", zipFile.exists() && zipFile.length() > 300L)

            val desktopMediaDir = File(tempRoot, "zorin_imported_media")
            val imported = PortableProjectBundler.importFromZipFile(
                zipFile = zipFile,
                mediaOutputDir = desktopMediaDir,
                localFileToUriString = { it.absolutePath },
                assignFreshProjectId = true
            )

            assertNotEquals("Fresh ID should avoid collisions", original.projectId, imported.projectId)
            assertEquals("Vlog S23 para Zorin", imported.projectName)
            assertEquals(listOf(500L, 1000L, 1500L), imported.beatMarkersMs)

            val clip = imported.mainClips.first()
            val extractedVideo = File(clip.uriString)
            assertTrue("Bundled video must exist locally on Zorin OS", extractedVideo.exists())
            assertEquals(2048L, extractedVideo.length())
            assertEquals(1_000L, clip.trimStartMs)
            assertEquals(6_000L, clip.trimEndMs)
            assertEquals(0.75f, clip.speedAutomation.baseSpeed, 1e-4f)
            // Device-local Android AI caches must be stripped while creative settings stay intact!
            assertNull(clip.enhancedAudioPath)
            assertNull(clip.relight?.depthImagePath)
            assertEquals(0.25f, clip.relight!!.lights.first().x, 1e-4f)
            assertNull(clip.enhance?.upscaledImagePath)
            assertEquals(ColorGradePreset.CINEMA, clip.enhance!!.preset)
            assertEquals(0.35f, clip.reframe!!.evaluateAt(0L).focusX, 1e-3f)

            val audio = imported.audioClips.first()
            assertTrue(File(audio.uriString).exists())
            assertEquals("OLÁ ZORIN!", imported.overlayTracks.first().items.first().textStyle!!.text)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
