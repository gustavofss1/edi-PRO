package com.edipro.desktop.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
enum class DesktopMediaBinKind(val label: String) {
    VIDEO("Vídeo"),
    IMAGE("Foto"),
    AUDIO("Áudio")
}

enum class MediaBinFilter(val label: String) {
    ALL("Todos"),
    VIDEO("Vídeos"),
    IMAGE("Fotos"),
    AUDIO("Áudio")
}

@Serializable
data class DesktopMediaBinItem(
    val id: String = UUID.randomUUID().toString(),
    val path: String,
    val displayName: String,
    val kind: DesktopMediaBinKind,
    val durationMs: Long = 5_000L,
    val width: Int = 0,
    val height: Int = 0,
    val thumbnailPath: String? = null,
    val addedAtMs: Long = System.currentTimeMillis()
)

enum class MediaDropZoneKind {
    PREVIEW,
    MAIN_TRACK,
    AUDIO_TRACK,
    OVERLAY_TRACK
}

data class MediaDropTarget(
    val kind: MediaDropZoneKind,
    val overlayTrackId: String? = null,
    val boundsInRoot: Rect,
    val label: String,
    val computeTimeMs: ((Float) -> Long)? = null
)

/**
 * Coordinates intra-UI drag-and-drop from the left Media Bin sidebar directly onto
 * the Preview Viewport or any Timeline track (Main, Audio, or Overlay tracks).
 */
class MediaDragCoordinator {
    var draggedItems by mutableStateOf<List<DesktopMediaBinItem>>(emptyList())
        private set
    var pointerInRoot by mutableStateOf(Offset.Zero)
        private set
    var hoveredTarget by mutableStateOf<MediaDropTarget?>(null)
        private set

    private val registeredTargets = LinkedHashMap<String, MediaDropTarget>()

    val isDragging: Boolean get() = draggedItems.isNotEmpty()

    fun registerTarget(key: String, target: MediaDropTarget) {
        registeredTargets[key] = target
    }

    fun unregisterTarget(key: String) {
        registeredTargets.remove(key)
    }

    fun startDrag(items: List<DesktopMediaBinItem>, startRootPos: Offset) {
        if (items.isEmpty()) return
        draggedItems = items
        pointerInRoot = startRootPos
        hoveredTarget = resolveTarget(startRootPos)
    }

    fun updateDrag(rootPos: Offset) {
        if (!isDragging) return
        pointerInRoot = rootPos
        hoveredTarget = resolveTarget(rootPos)
    }

    fun finishDrag(onDrop: (List<DesktopMediaBinItem>, MediaDropTarget, Long?) -> Unit) {
        val items = draggedItems
        val pos = pointerInRoot
        val target = resolveTarget(pos)
        draggedItems = emptyList()
        hoveredTarget = null
        if (items.isNotEmpty() && target != null) {
            val dropTimeMs = target.computeTimeMs?.invoke(pos.x)
            onDrop(items, target, dropTimeMs)
        }
    }

    fun cancelDrag() {
        draggedItems = emptyList()
        hoveredTarget = null
    }

    private fun resolveTarget(pos: Offset): MediaDropTarget? {
        // Prioritize specific timeline tracks over the broader preview target
        val hits = registeredTargets.values.filter { it.boundsInRoot.contains(pos) }
        return hits.firstOrNull { it.kind != MediaDropZoneKind.PREVIEW } ?: hits.firstOrNull()
    }
}

object MediaBinStorage {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun save(projectMediaDir: File, items: List<DesktopMediaBinItem>) {
        runCatching {
            if (!projectMediaDir.exists()) projectMediaDir.mkdirs()
            val target = File(projectMediaDir, "media_bin.json")
            val tmp = File(projectMediaDir, "media_bin.json.tmp")
            tmp.writeText(json.encodeToString(items), Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun load(projectMediaDir: File): List<DesktopMediaBinItem> {
        val target = File(projectMediaDir, "media_bin.json")
        if (!target.exists() || !target.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<List<DesktopMediaBinItem>>(target.readText(Charsets.UTF_8))
                .filter { File(it.path).exists() }
        }.getOrDefault(emptyList())
    }
}
