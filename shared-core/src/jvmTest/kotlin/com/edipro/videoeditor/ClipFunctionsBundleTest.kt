package com.edipro.videoeditor

import com.edipro.videoeditor.data.MediaStreamOpener
import com.edipro.videoeditor.data.PortableProjectBundler
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files

class ClipFunctionsBundleTest {

    @Test
    fun portableZipKeepsReverseAndFades() {
        val root = Files.createTempDirectory("edipro_clipfx_bundle").toFile()
        try {
            val video = File(root, "clip.mp4").apply { writeBytes(ByteArray(2048) { (it % 199).toByte() }) }
            val audio = File(root, "music.wav").apply { writeBytes(ByteArray(1024) { (it % 97).toByte() }) }
            val zip = File(root, "Reverso.edipro.zip")
            val state = ProjectState(
                projectName = "Reverso",
                mainClips = listOf(
                    MainClip(
                        uriString = video.absolutePath,
                        displayName = "clip.mp4",
                        kind = MediaKind.VIDEO,
                        sourceDurationMs = 5000L,
                        reversed = true,
                        audioFadeInMs = 400L,
                        videoFadeOutMs = 1500L
                    )
                ),
                audioClips = listOf(
                    AudioClip(
                        uriString = audio.absolutePath,
                        displayName = "music.wav",
                        sourceDurationMs = 3000L,
                        audioFadeOutMs = 2500L
                    )
                ),
                overlayTracks = listOf(
                    OverlayTrack(
                        id = "t1",
                        name = "Camada 1",
                        items = listOf(
                            OverlayItem(
                                type = OverlayType.VIDEO,
                                uriString = video.absolutePath,
                                displayName = "pip",
                                startMs = 500L,
                                sourceDurationMs = 5000L,
                                trimEndMs = 5000L,
                                reversed = true,
                                videoFadeInMs = 250L
                            )
                        )
                    )
                )
            )
            PortableProjectBundler.exportToZipFile(
                state = state,
                targetZipFile = zip,
                mediaOpener = MediaStreamOpener { uri ->
                    val f = File(uri)
                    if (f.exists()) FileInputStream(f) to f.extension else null
                }
            )
            val imported = PortableProjectBundler.importFromZipFile(
                zipFile = zip,
                mediaOutputDir = File(root, "imported"),
                localFileToUriString = { it.absolutePath },
                assignFreshProjectId = true
            )
            val m = imported.mainClips.single()
            assertTrue(m.reversed)
            assertEquals(400L, m.audioFadeInMs)
            assertEquals(1500L, m.videoFadeOutMs)
            assertEquals(2500L, imported.audioClips.single().audioFadeOutMs)
            val o = imported.overlayTracks.single().items.single()
            assertTrue(o.reversed)
            assertEquals(250L, o.videoFadeInMs)
        } finally {
            root.deleteRecursively()
        }
    }
}
