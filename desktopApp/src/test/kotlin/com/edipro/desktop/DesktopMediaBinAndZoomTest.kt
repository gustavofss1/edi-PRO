package com.edipro.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.state.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopMediaBinAndZoomTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mediaBinStoragePersistsAndFiltersExistingFiles() {
        val dir = tempFolder.newFolder("proj_media")
        val existing = tempFolder.newFile("clip1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val missing = File(dir, "deleted_clip.mp4")

        val items = listOf(
            DesktopMediaBinItem(path = existing.absolutePath, displayName = "clip1", kind = DesktopMediaBinKind.VIDEO, durationMs = 4500L),
            DesktopMediaBinItem(path = missing.absolutePath, displayName = "deleted", kind = DesktopMediaBinKind.VIDEO, durationMs = 2000L)
        )

        MediaBinStorage.save(dir, items)
        val reloaded = MediaBinStorage.load(dir)

        assertEquals(1, reloaded.size)
        assertEquals("clip1", reloaded.first().displayName)
        assertEquals(4500L, reloaded.first().durationMs)
    }

    @Test
    fun mediaDragCoordinatorPrioritizesTrackOverPreviewAndPassesMultiItemBundle() {
        val coordinator = MediaDragCoordinator()
        coordinator.registerTarget(
            "preview_stage",
            MediaDropTarget(
                kind = MediaDropZoneKind.PREVIEW,
                boundsInRoot = Rect(0f, 0f, 1000f, 600f),
                label = "Preview"
            )
        )
        coordinator.registerTarget(
            "timeline_overlay_1",
            MediaDropTarget(
                kind = MediaDropZoneKind.OVERLAY_TRACK,
                overlayTrackId = "track-1",
                boundsInRoot = Rect(100f, 400f, 900f, 460f),
                label = "Camada 1",
                computeTimeMs = { x -> ((x - 100f) * 10f).toLong() }
            )
        )

        val bundle = listOf(
            DesktopMediaBinItem(path = "/tmp/a.mp4", displayName = "A", kind = DesktopMediaBinKind.VIDEO),
            DesktopMediaBinItem(path = "/tmp/b.png", displayName = "B", kind = DesktopMediaBinKind.IMAGE)
        )

        coordinator.startDrag(bundle, Offset(50f, 50f))
        assertTrue(coordinator.isDragging)
        assertEquals(MediaDropZoneKind.PREVIEW, coordinator.hoveredTarget?.kind)

        coordinator.updateDrag(Offset(350f, 430f))
        assertEquals(MediaDropZoneKind.OVERLAY_TRACK, coordinator.hoveredTarget?.kind)

        var droppedItems: List<DesktopMediaBinItem> = emptyList()
        var droppedTarget: MediaDropTarget? = null
        var droppedTime: Long? = null

        coordinator.finishDrag { items, target, timeMs ->
            droppedItems = items
            droppedTarget = target
            droppedTime = timeMs
        }

        assertFalse(coordinator.isDragging)
        assertEquals(2, droppedItems.size)
        assertEquals("track-1", droppedTarget?.overlayTrackId)
        assertEquals(2500L, droppedTime)
    }

    @Test
    fun previewZoomAndPanClampsAndResetsCleanly() {
        val repo = DesktopProjectRepository(tempFolder.newFolder("projects_zoom"))
        val controller = DesktopEditorController(repository = repo)

        assertEquals(1.0f, controller.previewZoom.value, 0.001f)
        // Pan is ignored when not zoomed in
        controller.panPreviewBy(120f, -80f)
        assertEquals(0f, controller.previewPanX.value, 0.001f)
        assertEquals(0f, controller.previewPanY.value, 0.001f)

        controller.setPreviewZoom(2.5f)
        assertEquals(2.5f, controller.previewZoom.value, 0.001f)
        controller.panPreviewBy(150f, -90f)
        assertEquals(150f, controller.previewPanX.value, 0.001f)
        assertEquals(-90f, controller.previewPanY.value, 0.001f)

        // Clamps max zoom to 4.0f
        controller.setPreviewZoom(9.0f)
        assertEquals(4.0f, controller.previewZoom.value, 0.001f)

        // Zooming back to <= 1.0f resets pan to origin
        controller.setPreviewZoom(1.0f)
        assertEquals(0f, controller.previewPanX.value, 0.001f)
        assertEquals(0f, controller.previewPanY.value, 0.001f)

        controller.shutdown()
    }
}
