package com.edipro.videoeditor.model

import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExportOptionsTest {

    private fun photo(id: String, ms: Long) = MainClip(
        id = id,
        uriString = "/tmp/$id.png",
        displayName = id,
        kind = MediaKind.IMAGE,
        sourceDurationMs = ms
    )

    private fun project(vararg clips: MainClip) = ProjectState(mainClips = clips.toList())

    @Test
    fun exportFpsIsOnlySerializedWhenChosen() {
        val auto = project(photo("a", 3_000L))
        val autoJson = ProjectSerializer.toJsonString(auto)
        assertFalse(autoJson.contains("exportFps"), "automatic fps must not be written")
        assertEquals(0, ProjectSerializer.fromJsonString(autoJson).exportFps)

        for (fps in ExportOptionsMath.FPS_CHOICES) {
            val json = ProjectSerializer.toJsonString(auto.copy(exportFps = fps))
            assertTrue(json.contains("\"exportFps\""))
            assertEquals(fps, ProjectSerializer.fromJsonString(json).exportFps)
        }
    }

    @Test
    fun invalidOrMissingExportFpsDecodesToAutomatic() {
        val json = ProjectSerializer.toJsonString(project(photo("a", 2_000L)).copy(exportFps = 30))
        assertEquals(0, ProjectSerializer.fromJsonString(json.replace("\"exportFps\": 30", "\"exportFps\": 47")).exportFps)
        assertEquals(0, ProjectSerializer.fromJsonString(json.replace("\"exportFps\": 30", "\"exportFps\": -5")).exportFps)
        assertEquals(0, ProjectSerializer.fromJsonString(json.replace("\"exportFps\": 30", "\"exportFps\": \"abc\"")).exportFps)
        // Projects saved before the field existed.
        assertEquals(0, ProjectSerializer.fromJsonString(json.replace("\"exportFps\": 30,", "")).exportFps)
    }

    @Test
    fun resolveFpsKeepsHistoricalAutomaticBehaviour() {
        val plain = project(photo("a", 2_000L))
        assertEquals(30, ExportOptionsMath.resolveExportFps(plain))

        val rife = RifeInterpolationData(RifeModelVariant.RIFE_V417_LITE, "/tmp/rife", outputFps = 120, frameCount = 10, outputDurationMs = 1000L)
        val withRife = ProjectState(mainClips = listOf(photo("a", 2_000L).copy(rifeFrames = rife)))
        assertEquals(60, ExportOptionsMath.resolveExportFps(withRife), "RIFE rate is clamped to 60")

        assertEquals(24, ExportOptionsMath.resolveExportFps(withRife.copy(exportFps = 24)), "manual choice wins over RIFE")
        assertEquals(25, ExportOptionsMath.resolveExportFps(plain.copy(exportFps = 25)))
        assertEquals(30, ExportOptionsMath.resolveExportFps(plain.copy(exportFps = 33)), "unknown value falls back to auto")
    }

    @Test
    fun frameCountMatchesMp4Formula() {
        assertEquals(60, ExportOptionsMath.frameCount(2_000L, 30))
        assertEquals(120, ExportOptionsMath.frameCount(2_000L, 60))
        assertEquals(51, ExportOptionsMath.frameCount(2_001L, 25))
        assertEquals(1, ExportOptionsMath.frameCount(0L, 30))
    }

    @Test
    fun gifPlanClampsDurationSizeAndFps() {
        val long = ExportTimeRange(2_000L, 40_000L)
        val plan = ExportOptionsMath.planGif(long, 9, 16, 480, 12)
        assertEquals(2_000L, plan.startMs)
        assertEquals(ExportOptionsMath.GIF_MAX_DURATION_MS, plan.durationMs)
        assertTrue(plan.wasTruncated)
        assertEquals(480, plan.width)
        assertEquals(854, plan.height)
        assertEquals(12, plan.fps)
        assertEquals(180, plan.frameCount)

        val short = ExportOptionsMath.planGif(ExportTimeRange(0L, 3_000L), 16, 9, 721, 40)
        assertFalse(short.wasTruncated)
        assertEquals(3_000L, short.durationMs)
        assertEquals(720, short.width, "width rounded down to even")
        assertEquals(406, short.height)
        assertEquals(15, short.fps, "fps clamped to the GIF maximum")

        val tiny = ExportOptionsMath.planGif(ExportTimeRange(0L, 1_000L), 1, 1, 20, 2)
        assertEquals(ExportOptionsMath.GIF_MIN_WIDTH, tiny.width)
        assertEquals(ExportOptionsMath.GIF_MIN_WIDTH, tiny.height)
        assertEquals(ExportOptionsMath.GIF_MIN_FPS, tiny.fps)
        assertTrue(tiny.width % 2 == 0 && tiny.height % 2 == 0)
    }

    @Test
    fun selectionRangeFollowsSelectedItem() {
        val a = photo("a", 3_000L)
        val b = photo("b", 2_000L)
        val text = OverlayItem(id = "t", type = OverlayType.TEXT, displayName = "Título", startMs = 500L, sourceDurationMs = 1_500L, trimEndMs = 1_500L)
        val audio = AudioClip(id = "m", uriString = "/tmp/m.wav", displayName = "m", startMs = 1_000L, sourceDurationMs = 2_500L)
        val base = ProjectState(
            mainClips = listOf(a, b),
            audioClips = listOf(audio),
            overlayTracks = listOf(OverlayTrack(id = "L1", name = "Camada 1", items = listOf(text)))
        )

        assertNull(ExportOptionsMath.selectionRange(base))
        assertEquals(ExportTimeRange(3_000L, 5_000L), ExportOptionsMath.selectionRange(base.copy(selection = SelectionTarget.MainClipTarget("b"))))
        assertEquals(ExportTimeRange(1_000L, 3_500L), ExportOptionsMath.selectionRange(base.copy(selection = SelectionTarget.AudioClipTarget("m"))))
        assertEquals(ExportTimeRange(500L, 2_000L), ExportOptionsMath.selectionRange(base.copy(selection = SelectionTarget.OverlayItemTarget("L1", "t"))))
        assertNull(ExportOptionsMath.selectionRange(base.copy(selection = SelectionTarget.MainClipTarget("missing"))))
    }

    @Test
    fun marksRangeAcceptsOpenEndsAndSwappedMarks() {
        val total = 10_000L
        assertNull(ExportOptionsMath.marksRange(null, null, total))
        assertEquals(ExportTimeRange(2_000L, total), ExportOptionsMath.marksRange(2_000L, null, total))
        assertEquals(ExportTimeRange(0L, 4_000L), ExportOptionsMath.marksRange(null, 4_000L, total))
        assertEquals(ExportTimeRange(3_000L, 7_000L), ExportOptionsMath.marksRange(7_000L, 3_000L, total))
        assertEquals(ExportTimeRange(8_000L, total), ExportOptionsMath.marksRange(8_000L, 25_000L, total))
        assertNull(ExportOptionsMath.marksRange(5_000L, 5_050L, total), "shorter than the minimum span")
    }

    @Test
    fun resolveRangeForEachMode() {
        val st = project(photo("a", 3_000L), photo("b", 2_000L))
        assertEquals(ExportTimeRange(0L, 5_000L), ExportOptionsMath.resolveRange(ExportRangeMode.FULL, st, null, null))
        assertNull(ExportOptionsMath.resolveRange(ExportRangeMode.SELECTION, st, null, null))
        assertNull(ExportOptionsMath.resolveRange(ExportRangeMode.MARKS, st, null, null))
        val sel = st.copy(selection = SelectionTarget.MainClipTarget("a"))
        assertEquals(ExportTimeRange(0L, 3_000L), ExportOptionsMath.resolveRange(ExportRangeMode.SELECTION, sel, null, null))
        assertNotNull(ExportOptionsMath.resolveRange(ExportRangeMode.MARKS, st, 1_000L, 2_000L))
    }

    @Test
    fun clampRangeStaysInsideTimeline() {
        assertEquals(ExportTimeRange(0L, 4_000L), ExportOptionsMath.clampRange(null, 4_000L))
        assertEquals(ExportTimeRange(1_000L, 4_000L), ExportOptionsMath.clampRange(ExportTimeRange(1_000L, 9_000L), 4_000L))
        assertEquals(ExportTimeRange(4_000L, 4_000L), ExportOptionsMath.clampRange(ExportTimeRange(6_000L, 9_000L), 4_000L))
        assertEquals(0L, ExportOptionsMath.clampRange(ExportTimeRange(-50L, -10L), 4_000L).durationMs)
    }

    @Test
    fun frameFileNamesAreSafeAndUnique() {
        assertEquals("Meu_Projeto_quadro_01m05s120.png", ExportOptionsMath.frameFileName("Meu Projeto", 65_120L))
        assertEquals("EdiPRO_Video_quadro_00m00s000.png", ExportOptionsMath.frameFileName("", 0L))
        val taken = setOf("a.png", "a_2.png")
        assertEquals("a_3.png", ExportOptionsMath.uniqueFileName("a.png") { it in taken })
        assertEquals("b.png", ExportOptionsMath.uniqueFileName("b.png") { it in taken })
        assertEquals("noext_2", ExportOptionsMath.uniqueFileName("noext") { it == "noext" })
    }

    @Test
    fun dialogFormatFollowsTheProjectUntilTheUserPicksOne() {
        val audioOnly = ProjectState(
            audioClips = listOf(AudioClip(id = "a", uriString = "/tmp/a.wav", displayName = "a", sourceDurationMs = 5000L, trimEndMs = 5000L))
        )
        val withText = audioOnly.copy(
            overlayTracks = listOf(
                OverlayTrack(id = "t", name = "Camada", items = listOf(
                    OverlayItem(id = "o", type = OverlayType.TEXT, displayName = "txt", startMs = 0L, sourceDurationMs = 2000L, trimEndMs = 2000L)
                ))
            )
        )
        // Automatic: audio-only opens on AUDIO, and switches back to MP4 once the project gets a visual.
        val first = ExportOptionsMath.prepareDialog(ExportOptionsUiState(), audioOnly)
        assertTrue(first.isDialogOpen)
        assertEquals(ExportFormat.AUDIO, first.format)
        assertTrue(first.formatAutomatic)
        assertEquals(ExportFormat.MP4, ExportOptionsMath.prepareDialog(first.copy(isDialogOpen = false), withText).format)

        // An explicit choice is never overridden, not even MP4 on an audio-only project.
        val picked = first.copy(isDialogOpen = false, format = ExportFormat.MP4, formatAutomatic = false)
        assertEquals(ExportFormat.MP4, ExportOptionsMath.prepareDialog(picked, audioOnly).format)
        val gif = picked.copy(format = ExportFormat.GIF)
        assertEquals(ExportFormat.GIF, ExportOptionsMath.prepareDialog(gif, withText).format)
    }
}
