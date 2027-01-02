package com.edipro.videoeditor.data

import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.platform.currentEpochMs
import com.edipro.videoeditor.platform.newEdiId
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Resolves any platform media identifier (Android `content://` or `file://` URI, or Linux/macOS file path)
 * into a readable stream + suggested file extension so `.edipro.zip` bundles work seamlessly
 * between Android (S23) and Zorin OS Desktop (and future macOS/iOS).
 */
fun interface MediaStreamOpener {
    fun open(uriOrPath: String): Pair<InputStream, String>?
}

data class PortableBundleExportSummary(
    val bundledMediaCount: Int,
    val totalBytesWritten: Long
)

/**
 * Self-contained `.edipro.zip` project packager shared between Android and Zorin OS Desktop.
 *
 * Bundle layout:
 *  - `project.json` — full [ProjectState] with relative `media/<entry>` paths and device-local AI cache paths cleared
 *  - `media/m_001.<ext>`, `media/m_002.<ext>`, ... — deduplicated copies of every referenced source video, photo, audio, and custom backdrop
 */
object PortableProjectBundler {

    private const val PROJECT_JSON_ENTRY = "project.json"
    private const val MEDIA_PREFIX = "media/"

    /**
     * Exports [state] + all referenced source media into a `.edipro.zip` stream.
     */
    fun exportToZipStream(
        state: ProjectState,
        outputStream: OutputStream,
        mediaOpener: MediaStreamOpener,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): PortableBundleExportSummary {
        // 1. Collect unique source media URIs referenced anywhere in the project
        val uniqueUris = LinkedHashSet<String>()
        state.mainClips.forEach { if (it.uriString.isNotBlank()) uniqueUris.add(it.uriString) }
        state.audioClips.forEach { if (it.uriString.isNotBlank()) uniqueUris.add(it.uriString) }
        state.overlayTracks.forEach { t ->
            t.items.forEach { item ->
                if (item.type != OverlayType.TEXT && !item.uriString.isNullOrBlank()) {
                    uniqueUris.add(item.uriString!!)
                }
                item.cutout?.bgImageUriString?.takeIf { it.isNotBlank() }?.let { uniqueUris.add(it) }
                item.colorManagement.lutPath?.takeIf { it.isNotBlank() }?.let { uniqueUris.add(it) }
            }
        }
        state.mainClips.forEach { c ->
            c.cutout?.bgImageUriString?.takeIf { it.isNotBlank() }?.let { uniqueUris.add(it) }
            c.colorManagement.lutPath?.takeIf { it.isNotBlank() }?.let { uniqueUris.add(it) }
        }

        val uriToRelPath = LinkedHashMap<String, String>()
        var mediaIndex = 0
        var totalBytes = 0L

        ZipOutputStream(BufferedOutputStream(outputStream)).use { zos ->
            val totalMedia = uniqueUris.size.coerceAtLeast(1)
            for ((idx, uri) in uniqueUris.withIndex()) {
                onProgress(0.05f + 0.85f * (idx.toFloat() / totalMedia.toFloat()), "Empacotando mídia ${idx + 1}/${uniqueUris.size}...")
                val opened = runCatching { mediaOpener.open(uri) }.getOrNull() ?: continue
                val (input, extRaw) = opened
                val ext = sanitizeExt(extRaw)
                mediaIndex++
                val relPath = "${MEDIA_PREFIX}m_${mediaIndex.toString().padStart(3, '0')}.$ext"
                uriToRelPath[uri] = relPath

                zos.putNextEntry(ZipEntry(relPath))
                input.use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = ins.read(buf)
                        if (read < 0) break
                        zos.write(buf, 0, read)
                        totalBytes += read
                    }
                }
                zos.closeEntry()
            }

            // 2. Build portable ProjectState with relative media paths and cleared device-local AI cache paths
            onProgress(0.94f, "Gravando project.json portável...")
            val portableState = sanitizeForPortableExport(state, uriToRelPath)
            val jsonBytes = ProjectSerializer.toJsonString(portableState).toByteArray(Charsets.UTF_8)
            zos.putNextEntry(ZipEntry(PROJECT_JSON_ENTRY))
            zos.write(jsonBytes)
            zos.closeEntry()
            totalBytes += jsonBytes.size
            zos.flush()
        }

        onProgress(1f, "Pacote .edipro.zip pronto!")
        return PortableBundleExportSummary(
            bundledMediaCount = uriToRelPath.size,
            totalBytesWritten = totalBytes
        )
    }

    fun exportToZipFile(
        state: ProjectState,
        targetZipFile: File,
        mediaOpener: MediaStreamOpener,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): PortableBundleExportSummary {
        targetZipFile.parentFile?.mkdirs()
        return FileOutputStream(targetZipFile).use { fos ->
            exportToZipStream(state, fos, mediaOpener, onProgress)
        }
    }

    /**
     * Imports a `.edipro.zip` stream into [mediaOutputDir], extracting bundled media files safely
     * (with zip-slip protection) and returning a ready-to-edit [ProjectState] formatted for the host OS
     * via [localFileToUriString] (e.g. `file:///...` on Android or absolute path on Linux/Desktop).
     */
    fun importFromZipStream(
        inputStream: InputStream,
        mediaOutputDir: File,
        localFileToUriString: (File) -> String = { it.absolutePath },
        assignFreshProjectId: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): ProjectState {
        mediaOutputDir.mkdirs()
        val canonicalOut = mediaOutputDir.canonicalFile
        var projectJsonText: String? = null
        val relToLocalUri = LinkedHashMap<String, String>()

        onProgress(0.10f, "Extraindo pacote .edipro.zip...")
        ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
            var entry = zis.nextEntry
            var count = 0
            while (entry != null) {
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (!entry.isDirectory && !name.contains("..")) {
                    if (name == PROJECT_JSON_ENTRY) {
                        projectJsonText = zis.readBytes().toString(Charsets.UTF_8)
                    } else if (name.startsWith(MEDIA_PREFIX)) {
                        val fileName = name.removePrefix(MEDIA_PREFIX).substringAfterLast('/')
                        if (fileName.isNotBlank()) {
                            val outFile = File(mediaOutputDir, fileName)
                            if (outFile.canonicalFile.path.startsWith(canonicalOut.path)) {
                                FileOutputStream(outFile).use { fos ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        val read = zis.read(buf)
                                        if (read < 0) break
                                        fos.write(buf, 0, read)
                                    }
                                    fos.flush()
                                }
                                relToLocalUri[name] = localFileToUriString(outFile)
                                count++
                                onProgress((0.15f + (count * 0.08f)).coerceAtMost(0.88f), "Mídia extraída: $fileName")
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val jsonText = projectJsonText
            ?: throw IllegalArgumentException("Arquivo .edipro.zip inválido: project.json não encontrado.")

        onProgress(0.92f, "Carregando projeto...")
        val rawState = ProjectSerializer.fromJsonString(jsonText)
        val remapped = remapRelativeMediaPaths(rawState, relToLocalUri)
        val now = currentEpochMs()
        onProgress(1f, "Projeto importado com sucesso!")
        return remapped.copy(
            projectId = if (assignFreshProjectId) newEdiId() else remapped.projectId,
            updatedAtMs = now
        )
    }

    fun importFromZipFile(
        zipFile: File,
        mediaOutputDir: File,
        localFileToUriString: (File) -> String = { it.absolutePath },
        assignFreshProjectId: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): ProjectState = FileInputStream(zipFile).use { fis ->
        importFromZipStream(fis, mediaOutputDir, localFileToUriString, assignFreshProjectId, onProgress)
    }

    /**
     * Rewrites URIs to relative `media/...` paths and strips device-local temporary AI file caches
     * while preserving ALL creative edits (trims, splits, speed, volume keyframes, captions, text styles,
     * color grading, 3D light positions/keyframes, auto-reframe tracking trajectories, and BPM beat markers!).
     */
    private fun sanitizeForPortableExport(
        state: ProjectState,
        uriMap: Map<String, String>
    ): ProjectState {
        return state.copy(
            mainClips = state.mainClips.map { c ->
                c.copy(
                    uriString = uriMap[c.uriString] ?: c.uriString,
                    colorManagement = c.colorManagement.copy(lutPath = c.colorManagement.lutPath?.let { uriMap[it] ?: it }),
                    thumbnailPaths = emptyList(),
                    enhancedAudioPath = null,
                    voiceEffectAudioPath = null,
                    stems = null,
                    rifeFrames = null,
                    cutout = null,
                    relight = c.relight?.copy(
                        hasAiDepthMap = false,
                        isVideoSequence = false,
                        depthImagePath = null,
                        frameDir = null,
                        frameCount = 0
                    ),
                    enhance = c.enhance?.copy(
                        upscaleVariant = null,
                        isVideoSequence = false,
                        upscaledImagePath = null,
                        frameDir = null,
                        frameCount = 0
                    )?.takeIf { !it.isIdentity() }
                )
            },
            audioClips = state.audioClips.map { a ->
                a.copy(
                    uriString = uriMap[a.uriString] ?: a.uriString,
                    enhancedAudioPath = null,
                    voiceEffectAudioPath = null,
                    stems = null
                )
            },
            overlayTracks = state.overlayTracks.map { t ->
                t.copy(
                    items = t.items.map { item ->
                        item.copy(
                            uriString = item.uriString?.let { uriMap[it] ?: it },
                            colorManagement = item.colorManagement.copy(lutPath = item.colorManagement.lutPath?.let { uriMap[it] ?: it }),
                            particles = item.particles?.withTrackedUri { uriMap[it] ?: it },
                            enhancedAudioPath = null,
                            voiceEffectAudioPath = null,
                            stems = null,
                            rifeFrames = null,
                            cutout = null,
                            relight = item.relight?.copy(
                                hasAiDepthMap = false,
                                isVideoSequence = false,
                                depthImagePath = null,
                                frameDir = null,
                                frameCount = 0
                            ),
                            enhance = item.enhance?.copy(
                                upscaleVariant = null,
                                isVideoSequence = false,
                                upscaledImagePath = null,
                                frameDir = null,
                                frameCount = 0
                            )?.takeIf { !it.isIdentity() }
                        )
                    }
                )
            }
        )
    }

    private fun remapRelativeMediaPaths(
        state: ProjectState,
        relMap: Map<String, String>
    ): ProjectState {
        return state.copy(
            mainClips = state.mainClips.map { c ->
                c.copy(
                    uriString = relMap[c.uriString] ?: c.uriString,
                    colorManagement = c.colorManagement.copy(lutPath = c.colorManagement.lutPath?.let { relMap[it] ?: it }),
                    cutout = c.cutout?.let { co ->
                        co.copy(bgImageUriString = co.bgImageUriString?.let { relMap[it] ?: it })
                    }
                )
            },
            audioClips = state.audioClips.map { a ->
                a.copy(uriString = relMap[a.uriString] ?: a.uriString)
            },
            overlayTracks = state.overlayTracks.map { t ->
                t.copy(
                    items = t.items.map { item ->
                        item.copy(
                            uriString = item.uriString?.let { relMap[it] ?: it },
                            colorManagement = item.colorManagement.copy(lutPath = item.colorManagement.lutPath?.let { relMap[it] ?: it }),
                            particles = item.particles?.withTrackedUri { relMap[it] ?: it },
                            cutout = item.cutout?.let { co ->
                                co.copy(bgImageUriString = co.bgImageUriString?.let { relMap[it] ?: it })
                            }
                        )
                    }
                )
            }
        )
    }

    /**
     * The emitter with its tracked media uri mapped like the clips' uris: split and duplicated clips get new
     * ids and are found through that uri, so it must keep naming the same file on the other device.
     */
    private fun ParticleEmitterConfig.withTrackedUri(map: (String) -> String): ParticleEmitterConfig {
        val track = tracking ?: return this
        val uri = track.targetUri?.takeIf { it.isNotBlank() } ?: return this
        val mapped = map(uri)
        return if (mapped == uri) this else copy(tracking = track.copy(targetUri = mapped))
    }

    private fun sanitizeExt(raw: String): String {
        val clean = raw.lowercase().trimStart('.').filter { it.isLetterOrDigit() }
        return clean.take(6).ifBlank { "bin" }
    }
}
