package com.edipro.videoeditor

import com.edipro.videoeditor.ai.AndroidParticleRenderer
import com.edipro.videoeditor.data.PortableProjectBundler
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.ClipSplitHelper
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.SplitOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

/**
 * A project made on the desktop with an emitter that follows a tracked hand, opened on Android: through the
 * project JSON and through a `.edipro.zip` bundle, then split on the phone. The Android renderer must put the
 * emitter on the hand every time.
 */
class TrackedEmitterRoundTripTest {

    private val desktopUri = "/home/ana/Vídeos/mao acenando.mp4"
    private val canvasW = 540
    private val canvasH = 960

    /** The hand moves from (0.30, 0.60) to (0.70, 0.40) of the 1080 x 1920 frame over the first 4 s. */
    private fun handAt(sourceMs: Long): Pair<Float, Float> {
        val f = (sourceMs.coerceIn(0L, 4_000L) / 4_000f)
        return (0.30f + 0.40f * f) to (0.60f - 0.20f * f)
    }

    private fun desktopProject(): ProjectState {
        val clip = MainClip(
            id = "clip-mao",
            uriString = desktopUri,
            displayName = "mao acenando.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 8_000L
        )
        val points = (0..40).map { i ->
            val t = i * 100L
            val (x, y) = handAt(t)
            ParticleTrackPoint(sourceTimeMs = t, x = x, y = y, size = 0.12f, confidence = if (i == 0) 1f else 0.9f)
        }
        val tracking = ParticleTrackData(
            targetClipId = clip.id,
            targetUri = desktopUri,
            frameWidth = 1080,
            frameHeight = 1920,
            mode = ParticleTrackMode.HAND,
            anchor = ParticleAnchor.INDEX_TIP,
            referenceSize = 0.12f,
            points = points
        )
        val emitter = OverlayItem(
            id = "emitter-energia",
            type = OverlayType.PARTICLES,
            displayName = "Energia",
            startMs = 0L,
            sourceDurationMs = 600_000L,
            trimStartMs = 0L,
            trimEndMs = 6_000L,
            particles = ParticleEmitterConfig(type = ParticleType.ENERGY, seed = 11, tracking = tracking)
        )
        return ProjectState(
            mainClips = listOf(clip),
            overlayTracks = listOf(OverlayTrack(id = "layer-1", name = "Camada 1", items = listOf(emitter)))
        )
    }

    private fun emitterOf(state: ProjectState): OverlayItem =
        state.overlayTracks.flatMap { it.items }.single { it.type == OverlayType.PARTICLES }

    /** Asserts that the Android renderer draws the emitter on the hand at these project times. */
    private fun assertEmitterOnHand(state: ProjectState, label: String, times: List<Long> = listOf(0L, 1_500L, 3_000L)) {
        val item = emitterOf(state)
        val renderer = AndroidParticleRenderer()
        for (t in times) {
            val frame = requireNotNull(renderer.render(state, item, t, canvasW, canvasH)) { "$label: no frame at $t ms" }
            val (u, v) = handAt(t)
            // A 9:16 frame on a 9:16 canvas: the hand's frame fraction is its canvas fraction.
            assertEquals("$label: x at $t ms", u * canvasW, frame.emitter.x, 1.5f)
            assertEquals("$label: y at $t ms", v * canvasH, frame.emitter.y, 1.5f)
            assertTrue("$label: the emitter draws at $t ms", t == 0L || !frame.isEmpty())
        }
    }

    @Test
    fun desktopProjectJsonKeepsTheTrackedEmitterOnTheHand() {
        val desktop = desktopProject()
        assertEmitterOnHand(desktop, "desktop")
        val opened = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(desktop))
        val tracking = requireNotNull(emitterOf(opened).particles?.tracking) { "tracking lost on the way" }
        assertEquals("clip-mao", tracking.targetClipId)
        assertEquals(desktopUri, tracking.targetUri)
        assertEquals(ParticleTrackMode.HAND, tracking.mode)
        assertEquals(ParticleAnchor.INDEX_TIP, tracking.anchor)
        assertEquals(41, tracking.points.size)
        assertEmitterOnHand(opened, "opened on Android")
    }

    @Test
    fun desktopBundleOpensOnAndroidAndStillFollowsTheHandAfterASplit() {
        val zip = ByteArrayOutputStream()
        val summary = PortableProjectBundler.exportToZipStream(
            state = desktopProject(),
            outputStream = zip,
            mediaOpener = { uri -> if (uri == desktopUri) ByteArrayInputStream(ByteArray(64) { it.toByte() }) to "mp4" else null }
        )
        assertEquals(1, summary.bundledMediaCount)

        val mediaDir = Files.createTempDirectory("edipro-bundle").toFile()
        try {
            val imported = PortableProjectBundler.importFromZipStream(
                inputStream = ByteArrayInputStream(zip.toByteArray()),
                mediaOutputDir = mediaDir,
                localFileToUriString = { f -> "file://" + f.absolutePath }
            )
            val clip = imported.mainClips.single()
            assertTrue("media now points at the phone's copy", clip.uriString.startsWith("file://"))
            val tracking = requireNotNull(emitterOf(imported).particles?.tracking) { "tracking lost in the bundle" }
            assertEquals("the tracked media moved with the project", clip.uriString, tracking.targetUri)
            assertEmitterOnHand(imported, "bundle opened on Android")

            // Split on the phone: the second part gets a new id and is found through the media uri.
            val split = ClipSplitHelper.splitAtPlayhead(
                imported.copy(playheadMs = 2_000L, selection = SelectionTarget.MainClipTarget(clip.id))
            )
            assertTrue("split: $split", split is SplitOutcome.Success)
            val afterSplit = (split as SplitOutcome.Success).updatedState
            assertEquals(2, afterSplit.mainClips.size)
            assertFalse(afterSplit.mainClips[1].id == tracking.targetClipId)
            assertEmitterOnHand(afterSplit, "after a split on the phone", times = listOf(1_000L, 2_500L, 3_500L))
        } finally {
            mediaDir.deleteRecursively()
        }
    }
}
