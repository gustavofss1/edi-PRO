package com.edipro.videoeditor.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SavedProjectSummary
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/**
 * Android persistent storage for EdiPRO projects under `filesDir/projects/<projectId>.json`,
 * backed by KMP [ProjectSerializer] and [PortableProjectBundler] for seamless `.edipro.zip`
 * project interchange with Zorin OS Desktop (and future macOS/iOS).
 */
class ProjectRepository(private val context: Context) {

    private val projectsDir: File = File(context.filesDir, "projects").apply { if (!exists()) mkdirs() }

    private fun fileFor(projectId: String): File =
        File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.json")

    fun mediaDirFor(projectId: String): File =
        File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_media").apply { if (!exists()) mkdirs() }

    fun saveProject(state: ProjectState): SavedProjectSummary {
        val stamped = state.copy(updatedAtMs = System.currentTimeMillis())
        val json = ProjectSerializer.toJsonString(stamped)
        val target = fileFor(stamped.projectId)
        val tmp = File(projectsDir, "${target.name}.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return ProjectSerializer.summarize(stamped)
    }

    fun listProjects(): List<SavedProjectSummary> {
        val files = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                val state = ProjectSerializer.fromJsonString(file.readText(Charsets.UTF_8))
                ProjectSerializer.summarize(state)
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    fun loadProject(projectId: String): ProjectState? {
        val file = fileFor(projectId)
        if (!file.exists()) return null
        return runCatching {
            ProjectSerializer.fromJsonString(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun deleteProject(projectId: String) {
        val file = fileFor(projectId)
        if (file.exists()) file.delete()
        val mediaDir = File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_media")
        if (mediaDir.exists()) mediaDir.deleteRecursively()
    }

    fun renameProject(projectId: String, newName: String): SavedProjectSummary? {
        val loaded = loadProject(projectId) ?: return null
        val cleaned = newName.trim().ifBlank { loaded.projectName }
        return saveProject(loaded.copy(projectName = cleaned))
    }

    fun duplicateProject(projectId: String): SavedProjectSummary? {
        val loaded = loadProject(projectId) ?: return null
        val now = System.currentTimeMillis()
        val copy = loaded.copy(
            projectId = UUID.randomUUID().toString(),
            projectName = "${loaded.projectName} (Cópia)",
            createdAtMs = now,
            updatedAtMs = now
        )
        return saveProject(copy)
    }

    /**
     * Exports a saved Android project + all its media into a portable `.edipro.zip` written to [destUri]
     * (SAF document URI) or to a shareable cache file.
     */
    fun exportPortableBundleToUri(
        projectId: String,
        destUri: Uri,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<PortableBundleExportSummary> {
        val state = loadProject(projectId)
            ?: return Result.failure(IllegalStateException("Projeto não encontrado para exportar."))
        return runCatching {
            val out = context.contentResolver.openOutputStream(destUri)
                ?: throw IllegalStateException("Não foi possível gravar o arquivo .edipro.zip.")
            out.use { stream ->
                PortableProjectBundler.exportToZipStream(
                    state = state,
                    outputStream = stream,
                    mediaOpener = MediaStreamOpener { uriStr -> openAndroidMediaStream(uriStr) },
                    onProgress = onProgress
                )
            }
        }
    }

    /**
     * Imports a portable `.edipro.zip` (created on Zorin OS PC or another Android device) from [sourceUri],
     * extracts its media cleanly into app-private storage, saves the project, and returns it ready to edit.
     */
    fun importPortableBundleFromUri(
        sourceUri: Uri,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<ProjectState> {
        return runCatching {
            val freshId = UUID.randomUUID().toString()
            val mediaDir = mediaDirFor(freshId)
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: throw IllegalStateException("Não foi possível abrir o arquivo .edipro.zip.")
            val imported = input.use { stream ->
                PortableProjectBundler.importFromZipStream(
                    inputStream = stream,
                    mediaOutputDir = mediaDir,
                    localFileToUriString = { f -> Uri.fromFile(f).toString() },
                    assignFreshProjectId = false,
                    onProgress = onProgress
                )
            }
            val finalState = imported.copy(projectId = freshId)
            saveProject(finalState)
            finalState
        }
    }

    private fun openAndroidMediaStream(uriOrPath: String): Pair<java.io.InputStream, String>? {
        if (uriOrPath.startsWith("/")) {
            val f = File(uriOrPath)
            if (f.exists() && f.isFile) {
                return FileInputStream(f) to f.extension.ifBlank { "mp4" }
            }
            return null
        }
        val uri = Uri.parse(uriOrPath)
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return null)
            if (f.exists() && f.isFile) {
                return FileInputStream(f) to f.extension.ifBlank { "mp4" }
            }
            return null
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val ext = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?: uri.lastPathSegment?.substringAfterLast('.', "")?.takeIf { it.length in 2..5 }
            ?: "mp4"
        val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
        return stream to ext
    }
}
