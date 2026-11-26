package com.edipro.videoeditor

import com.edipro.videoeditor.data.FreezeFrameHelper
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.VolumeAutomation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectStorageAndFreezeTest {

    @Test
    fun projectSerializerRoundtripsFullProjectWithoutDataLoss() {
        val original = ProjectState(
            projectId = "proj-test-001",
            projectName = "Clipe S23 Oficial",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_123_000L,
            aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
            exportResolution = ExportResolution.UHD_4K,
            mainClips = listOf(
                MainClip(
                    id = "mc-1",
                    uriString = "content://media/video/1",
                    displayName = "Intro.mp4",
                    kind = MediaKind.VIDEO,
                    sourceDurationMs = 10_000L,
                    trimStartMs = 500L,
                    trimEndMs = 8_500L,
                    volumeAutomation = VolumeAutomation().upsertKeyframe(0L, 1.0f).upsertKeyframe(4000L, 0.35f),
                    speedAutomation = SpeedAutomation().upsertKeyframe(0L, 0.5f).upsertKeyframe(4000L, 1.5f),
                    voiceEffect = VoiceEffectType.ROBOT,
                    stems = StemSeparationData(
                        modelVariant = ScNetModelVariant.SCNET_MOBILE_2_75S,
                        keepOriginalAudio = true,
                        vocals = SeparatedStem(StemKind.VOCALS, "/tmp/v.wav", VolumeAutomation().upsertKeyframe(1000L, 1.4f)),
                        drums = SeparatedStem(StemKind.DRUMS, "/tmp/d.wav", isSolo = true),
                        bass = SeparatedStem(StemKind.BASS, "/tmp/b.wav"),
                        other = SeparatedStem(StemKind.OTHER, "/tmp/o.wav")
                    ),
                    cutout = BackgroundCutoutData(
                        modelVariant = BgRemovalModelVariant.BIREFNET_LITE,
                        isVideoSequence = false,
                        cutoutImagePath = "/tmp/cut.png",
                        bgMode = CutoutBackgroundMode.SOLID_COLOR,
                        bgColorArgb = 0xFF00D148L
                    ),
                    thumbnailPaths = listOf("/tmp/t1.jpg", "/tmp/t2.jpg")
                )
            ),
            audioClips = listOf(
                AudioClip(
                    id = "ac-1",
                    uriString = "content://media/audio/1",
                    displayName = "Trilha.mp3",
                    startMs = 1_200L,
                    sourceDurationMs = 20_000L,
                    trimStartMs = 0L,
                    trimEndMs = 12_000L,
                    waveformPeaks = listOf(0.2f, 0.8f, 0.5f)
                )
            ),
            overlayTracks = listOf(
                OverlayTrack(
                    id = "layer-1",
                    name = "Camada 1",
                    items = listOf(
                        OverlayItem(
                            id = "ov-text",
                            type = OverlayType.TEXT,
                            displayName = "EdiPRO",
                            startMs = 500L,
                            sourceDurationMs = 4000L,
                            trimStartMs = 0L,
                            trimEndMs = 4000L,
                            offsetX = 0.15f,
                            offsetY = -0.25f,
                            scale = 1.3f,
                            rotationDeg = 12f,
                            opacity = 0.9f,
                            textStyle = TextStyleConfig(
                                text = "EdiPRO",
                                fontId = "bebas_neue",
                                textColorArgb = 0xFF00E5FFL,
                                alignment = TextAlignOption.LEFT,
                                isBold = true
                            )
                        )
                    )
                )
            ),
            masterVolume = VolumeAutomation().upsertKeyframe(0L, 0.9f).upsertKeyframe(5000L, 1.2f),
            playheadMs = 2_400L
        )

        val json = ProjectSerializer.toJsonString(original)
        val restored = ProjectSerializer.fromJsonString(json)

        assertEquals(original.projectId, restored.projectId)
        assertEquals(original.projectName, restored.projectName)
        assertEquals(original.aspectRatio, restored.aspectRatio)
        assertEquals(original.exportResolution, restored.exportResolution)
        assertEquals(1, restored.mainClips.size)
        assertEquals(VoiceEffectType.ROBOT, restored.mainClips[0].voiceEffect)
        assertEquals(ScNetModelVariant.SCNET_MOBILE_2_75S, restored.mainClips[0].stems?.modelVariant)
        assertEquals(true, restored.mainClips[0].stems?.keepOriginalAudio)
        assertEquals(true, restored.mainClips[0].stems?.drums?.isSolo)
        assertEquals(CutoutBackgroundMode.SOLID_COLOR, restored.mainClips[0].cutout?.bgMode)
        assertEquals(2, restored.mainClips[0].speedAutomation.keyframes.size)
        assertEquals(1, restored.audioClips.size)
        assertEquals(3, restored.audioClips[0].waveformPeaks.size)
        assertEquals("bebas_neue", restored.overlayTracks[0].items[0].textStyle?.fontId)
        assertEquals(0.15f, restored.overlayTracks[0].items[0].offsetX, 1e-4f)
        assertEquals(2, restored.masterVolume.keyframes.size)

        val summary = ProjectSerializer.summarize(restored)
        assertEquals("Clipe S23 Oficial", summary.projectName)
        assertEquals("/tmp/t1.jpg", summary.coverThumbPath)
        assertEquals(3, summary.clipCount)
    }

    @Test
    fun freezeFrameOnMainTrackSplitsVideoAndInsertsExactPhotoBetweenHalves() {
        val clip = MainClip(
            id = "main-vid-1",
            uriString = "content://video/1",
            displayName = "Vlog.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            volumeAutomation = VolumeAutomation().upsertKeyframe(0L, 1.0f).upsertKeyframe(10_000L, 0.0f)
        )
        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 4_000L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )

        val updated = FreezeFrameHelper.insertMainTrackFreeze(
            state = state,
            clipId = clip.id,
            playheadMs = 4_000L,
            exactSourceMs = 4_000L,
            freezeUriString = "file:///freeze/f1.jpg",
            freezeThumbPath = "/freeze/f1.jpg",
            freezeDurationMs = 3_000L
        )

        assertEquals(3, updated.mainClips.size)
        // Part 1: 0..4000ms
        assertEquals(MediaKind.VIDEO, updated.mainClips[0].kind)
        assertEquals(0L, updated.mainClips[0].trimStartMs)
        assertEquals(4_000L, updated.mainClips[0].trimEndMs)
        // Frozen Photo: 3000ms in the middle
        assertEquals(MediaKind.IMAGE, updated.mainClips[1].kind)
        assertEquals("file:///freeze/f1.jpg", updated.mainClips[1].uriString)
        assertEquals(3_000L, updated.mainClips[1].durationMs)
        // Part 2: 4000..10000ms
        assertEquals(MediaKind.VIDEO, updated.mainClips[2].kind)
        assertEquals(4_000L, updated.mainClips[2].trimStartMs)
        assertEquals(10_000L, updated.mainClips[2].trimEndMs)
        // Total duration increased by 3000ms
        assertEquals(13_000L, updated.mainTrackDurationMs())
        // Newly inserted frozen photo is selected
        assertEquals(SelectionTarget.MainClipTarget(updated.mainClips[1].id), updated.selection)
    }

    @Test
    fun freezeFrameOnLayerTrackInsertsPhotoOnSameLayerWithExactTransform() {
        val overlayVid = OverlayItem(
            id = "ov-vid-1",
            type = OverlayType.VIDEO,
            uriString = "content://video/layer",
            displayName = "Overlay.mp4",
            startMs = 2_000L,
            sourceDurationMs = 8_000L,
            trimStartMs = 0L,
            trimEndMs = 8_000L,
            offsetX = 0.22f,
            offsetY = -0.18f,
            scale = 0.65f,
            rotationDeg = -10f,
            opacity = 0.85f
        )
        val track = OverlayTrack(id = "layer-2", name = "Camada 2", items = listOf(overlayVid))
        val state = ProjectState(
            overlayTracks = listOf(track),
            playheadMs = 5_000L, // 3000ms inside overlayVid
            selection = SelectionTarget.OverlayItemTarget(track.id, overlayVid.id)
        )

        val updated = FreezeFrameHelper.insertOverlayTrackFreeze(
            state = state,
            trackId = track.id,
            itemId = overlayVid.id,
            playheadMs = 5_000L,
            exactSourceMs = 3_000L,
            freezeUriString = "file:///freeze/layer_f1.jpg",
            freezeDurationMs = 3_000L
        )

        val items = updated.overlayTracks.first { it.id == track.id }.items
        assertEquals(3, items.size)
        // Part 1: starts at 2000, ends at 5000 (trim 0..3000)
        assertEquals(2_000L, items[0].startMs)
        assertEquals(3_000L, items[0].trimEndMs)
        // Frozen Photo: starts at 5000, duration 3000, preserves exact transform
        val frozen = items[1]
        assertEquals(OverlayType.IMAGE, frozen.type)
        assertEquals(5_000L, frozen.startMs)
        assertEquals(3_000L, frozen.durationMs)
        assertEquals(0.22f, frozen.offsetX, 1e-4f)
        assertEquals(-0.18f, frozen.offsetY, 1e-4f)
        assertEquals(0.65f, frozen.scale, 1e-4f)
        assertEquals(-10f, frozen.rotationDeg, 1e-4f)
        assertEquals(0.85f, frozen.opacity, 1e-4f)
        // Part 2: starts at 8000 (after freeze), trim 3000..8000
        assertEquals(8_000L, items[2].startMs)
        assertEquals(3_000L, items[2].trimStartMs)
        assertEquals(8_000L, items[2].trimEndMs)
        assertEquals(SelectionTarget.OverlayItemTarget(track.id, frozen.id), updated.selection)
        assertNotNull(updated.selectedOverlayItem())
        assertTrue(updated.totalDurationMs() == 13_000L)
    }
}
