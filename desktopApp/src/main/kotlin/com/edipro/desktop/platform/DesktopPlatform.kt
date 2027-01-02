package com.edipro.desktop.platform

import com.edipro.videoeditor.data.MediaStreamOpener
import com.edipro.videoeditor.data.PortableBundleExportSummary
import com.edipro.videoeditor.data.PortableProjectBundler
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SavedProjectSummary
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FileInputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * XDG-compliant directory layout for Zorin OS / Linux (and cleanly portable to macOS/Windows).
 */
object DesktopPaths {
    private val homeDir: File = File(System.getProperty("user.home") ?: ".")

    val dataDir: File by lazy {
        val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        val base = if (xdg != null) File(xdg) else File(homeDir, ".local/share")
        File(base, "EdiPRO").apply { mkdirs() }
    }

    val cacheDir: File by lazy {
        val xdg = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
        val base = if (xdg != null) File(xdg) else File(homeDir, ".cache")
        File(base, "EdiPRO").apply { mkdirs() }
    }

    val projectsDir: File by lazy { File(dataDir, "projects").apply { mkdirs() } }
    val modelsDir: File by lazy { File(dataDir, "models").apply { mkdirs() } }
    val aiCacheDir: File by lazy { File(dataDir, "ai_cache").apply { mkdirs() } }
    val freezeDir: File by lazy { File(dataDir, "freeze_frames").apply { mkdirs() } }
    val lutsDir: File by lazy { File(dataDir, "luts").apply { mkdirs() } }
    val thumbsDir: File by lazy { File(cacheDir, "thumbnails").apply { mkdirs() } }
    val workerDir: File by lazy { File(cacheDir, "worker").apply { mkdirs() } }
    val updatesDir: File by lazy { File(cacheDir, "updates").apply { mkdirs() } }

    val videosExportDir: File by lazy {
        File(videosDirIn(homeDir, ::fileNamesCanHold).apply { mkdirs() }, "EdiPRO").apply { mkdirs() }
    }

    /**
     * The user's videos folder in [home]: "Vídeos" or "Videos", whichever exists, else a new "Vídeos" — or "Videos"
     * when file names cannot carry the "í" (the JVM names files in the locale's charset: under the C/POSIX locale
     * "Vídeos" would be created as "V?deos").
     */
    internal fun videosDirIn(home: File, canHold: (String) -> Boolean): File {
        val pt = "Vídeos"
        val ptVideos = File(home, pt)
        val enVideos = File(home, "Videos")
        val ptUsable = canHold(pt)
        return when {
            ptUsable && ptVideos.isDirectory -> ptVideos
            enVideos.isDirectory -> enVideos
            ptUsable -> ptVideos
            else -> enVideos
        }
    }

    /** True when [name] survives the charset the JVM uses for file names (sun.jnu.encoding). */
    fun fileNamesCanHold(name: String): Boolean = runCatching {
        val enc = System.getProperty("sun.jnu.encoding")?.takeIf { it.isNotBlank() } ?: return@runCatching true
        java.nio.charset.Charset.forName(enc).newEncoder().canEncode(name)
    }.getOrDefault(true)
}

object DesktopAppVersion {
    val current: String by lazy {
        DesktopAppVersion::class.java.`package`?.implementationVersion
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.let { "2.0.$it" }
            ?: "2.0.20"
    }
}

data class LinuxMemorySnapshot(
    val totalMb: Long,
    val availableMb: Long
)

/**
 * Reads `/proc/meminfo` on Zorin OS / Linux to protect 8 GB RAM machines before launching
 * heavyweight ONNX models (e.g., SCNet-Large).
 */
object SystemMemoryInspector {

    fun parseProcMemInfo(content: String): LinuxMemorySnapshot? {
        var totalKb = 0L
        var availKb = 0L
        var freeKb = 0L
        var buffersKb = 0L
        var cachedKb = 0L
        for (line in content.lineSequence()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 2) continue
            val value = parts[1].toLongOrNull() ?: continue
            when (parts[0]) {
                "MemTotal:" -> totalKb = value
                "MemAvailable:" -> availKb = value
                "MemFree:" -> freeKb = value
                "Buffers:" -> buffersKb = value
                "Cached:" -> cachedKb = value
            }
        }
        if (totalKb <= 0L) return null
        val effectiveAvail = if (availKb > 0L) availKb else (freeKb + buffersKb + cachedKb)
        return LinuxMemorySnapshot(totalMb = totalKb / 1024L, availableMb = effectiveAvail / 1024L)
    }

    fun inspect(): LinuxMemorySnapshot {
        val proc = File("/proc/meminfo")
        if (proc.exists() && proc.canRead()) {
            runCatching { parseProcMemInfo(proc.readText()) }.getOrNull()?.let { return it }
        }
        val rt = Runtime.getRuntime()
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val freeMb = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / (1024L * 1024L)
        return LinuxMemorySnapshot(totalMb = maxMb, availableMb = freeMb.coerceAtLeast(256L))
    }
}

/**
 * Native GTK file picker via `zenity` on Zorin OS GNOME (falls back gracefully to AWT/Swing on non-GTK systems).
 */
object ZorinFileDialogs {

    private val hasZenity: Boolean by lazy {
        runCatching {
            val p = ProcessBuilder("which", "zenity").redirectErrorStream(true).start()
            p.waitFor() == 0
        }.getOrDefault(false)
    }

    fun openFile(
        title: String,
        filterLabel: String,
        extensions: List<String>
    ): File? {
        if (hasZenity) {
            val pattern = extensions.joinToString(" ") { "*.$it *.${it.uppercase()}" }
            val cmd = listOf(
                "zenity", "--file-selection",
                "--title=$title",
                "--file-filter=$filterLabel | $pattern",
                "--file-filter=Todos os arquivos | *"
            )
            val chosen = runZenity(cmd)
            if (chosen != null) return chosen
            return null
        }
        return runSwingChooser(title, filterLabel, extensions, saveMode = false, suggestedName = null)
    }

    /**
     * Opens a multi-selection file dialog on Zorin OS (native GTK zenity `--multiple`,
     * with Swing `JFileChooser` multi-selection fallback).
     */
    fun openFiles(
        title: String,
        filterLabel: String,
        extensions: List<String>
    ): List<File> {
        if (hasZenity) {
            val pattern = extensions.joinToString(" ") { "*.$it *.${it.uppercase()}" }
            val cmd = listOf(
                "zenity", "--file-selection", "--multiple", "--separator=\n",
                "--title=$title",
                "--file-filter=$filterLabel | $pattern",
                "--file-filter=Todos os arquivos | *"
            )
            return runZenityMultiple(cmd)
        }
        return runSwingMultiChooser(title, filterLabel, extensions)
    }

    fun saveFile(
        title: String,
        suggestedFileName: String,
        initialDir: File = DesktopPaths.videosExportDir,
        filterLabel: String,
        extensions: List<String>
    ): File? {
        val defaultPath = File(initialDir.apply { mkdirs() }, suggestedFileName).absolutePath
        if (hasZenity) {
            val pattern = extensions.joinToString(" ") { "*.$it *.${it.uppercase()}" }
            val cmd = listOf(
                "zenity", "--file-selection", "--save", "--confirm-overwrite",
                "--title=$title",
                "--filename=$defaultPath",
                "--file-filter=$filterLabel | $pattern"
            )
            return runZenity(cmd)
        }
        return runSwingChooser(title, filterLabel, extensions, saveMode = true, suggestedName = suggestedFileName, initialDir = initialDir)
    }

    private fun runZenity(cmd: List<String>): File? {
        return runCatching {
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val exit = proc.waitFor()
            if (exit == 0 && out.isNotBlank()) File(out) else null
        }.getOrNull()
    }

    private fun runZenityMultiple(cmd: List<String>): List<File> {
        return runCatching {
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().readText()
            val exit = proc.waitFor()
            if (exit == 0 && out.isNotBlank()) {
                out.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .map(::File)
                    .filter { it.exists() && it.isFile }
                    .toList()
            } else emptyList()
        }.getOrDefault(emptyList())
    }

    private fun runSwingMultiChooser(
        title: String,
        filterLabel: String,
        extensions: List<String>
    ): List<File> {
        return runCatching {
            val chooser = JFileChooser(File(System.getProperty("user.home") ?: ".")).apply {
                dialogTitle = title
                isMultiSelectionEnabled = true
                if (extensions.isNotEmpty()) {
                    fileFilter = FileNameExtensionFilter(filterLabel, *extensions.toTypedArray())
                }
            }
            val result = chooser.showOpenDialog(null)
            if (result == JFileChooser.APPROVE_OPTION) {
                chooser.selectedFiles?.filter { it.exists() && it.isFile }.orEmpty()
            } else emptyList()
        }.getOrElse {
            val single = runSwingChooser(title, filterLabel, extensions, saveMode = false, suggestedName = null)
            listOfNotNull(single)
        }
    }

    private fun runSwingChooser(
        title: String,
        filterLabel: String,
        extensions: List<String>,
        saveMode: Boolean,
        suggestedName: String?,
        initialDir: File? = null
    ): File? {
        return runCatching {
            val chooser = JFileChooser(initialDir ?: File(System.getProperty("user.home") ?: ".")).apply {
                dialogTitle = title
                if (extensions.isNotEmpty()) {
                    fileFilter = FileNameExtensionFilter(filterLabel, *extensions.toTypedArray())
                }
                if (saveMode && !suggestedName.isNullOrBlank()) {
                    selectedFile = File(currentDirectory, suggestedName)
                }
            }
            val result = if (saveMode) chooser.showSaveDialog(null) else chooser.showOpenDialog(null)
            if (result == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
        }.getOrElse { error ->
            System.err.println("[EdiPRO] JFileChooser falhou, usando o diálogo do sistema: $error")
            val fd = FileDialog(null as Frame?, title, if (saveMode) FileDialog.SAVE else FileDialog.LOAD)
            // Same starting folder as the other dialogs (the export folder when saving).
            (initialDir ?: File(System.getProperty("user.home") ?: ".")).takeIf { it.isDirectory }?.let { fd.directory = it.absolutePath }
            if (suggestedName != null) fd.file = suggestedName
            fd.isVisible = true
            val dir = fd.directory
            val file = fd.file
            if (dir != null && file != null) File(dir, file) else null
        }
    }
}

/**
 * Persistent project repository for Zorin OS / Desktop (`~/.local/share/EdiPRO/projects/`)
 * with full `.edipro.zip` portable export/import compatible with Android EdiPRO.
 */
class DesktopProjectRepository(
    private val projectsDir: File = DesktopPaths.projectsDir
) {
    init {
        if (!projectsDir.exists()) projectsDir.mkdirs()
    }

    private companion object {
        /** One lock per project file, shared by every repository instance. */
        val SAVE_LOCKS = ConcurrentHashMap<String, Any>()
        /** Order ([SAVE_ORDER]) of the save that last wrote each project file. */
        val LAST_WRITTEN = ConcurrentHashMap<String, Long>()
        val SAVE_ORDER = AtomicLong(0L)
    }

    private fun fileFor(projectId: String): File =
        File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.json")

    fun mediaDirFor(projectId: String): File =
        File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_media").apply { mkdirs() }

    /**
     * Writes the project atomically: the JSON goes to a temporary file of its own and replaces the project file in one
     * move, so a reader (the project list, another save, a crash) never sees it missing or half written. Saves of one
     * project are serialised across every repository on the folder, and a save that started before another one that
     * already wrote does not overwrite the newer state.
     */
    fun saveProject(state: ProjectState): SavedProjectSummary {
        val order = SAVE_ORDER.incrementAndGet()
        val stamped = state.copy(updatedAtMs = System.currentTimeMillis())
        val json = ProjectSerializer.toJsonString(stamped)
        val target = fileFor(stamped.projectId)
        val key = target.absolutePath
        synchronized(SAVE_LOCKS.computeIfAbsent(key) { Any() }) {
            if ((LAST_WRITTEN[key] ?: Long.MIN_VALUE) > order) return ProjectSerializer.summarize(stamped)
            projectsDir.mkdirs()
            val tmp = File.createTempFile("${target.name}.", ".tmp", projectsDir)
            try {
                tmp.writeText(json, Charsets.UTF_8)
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                LAST_WRITTEN[key] = order
            } finally {
                if (tmp.exists()) tmp.delete()
            }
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
        fileFor(projectId).takeIf { it.exists() }?.delete()
        File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_media")
            .takeIf { it.exists() }
            ?.deleteRecursively()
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

    fun exportPortableBundle(
        projectId: String,
        targetZipFile: File,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<PortableBundleExportSummary> {
        val state = loadProject(projectId)
            ?: return Result.failure(IllegalStateException("Projeto não encontrado para exportar."))
        return runCatching {
            PortableProjectBundler.exportToZipFile(
                state = state,
                targetZipFile = targetZipFile,
                mediaOpener = MediaStreamOpener { pathOrUri ->
                    val cleanPath = pathOrUri.removePrefix("file://")
                    val f = File(cleanPath)
                    if (f.exists() && f.isFile) {
                        FileInputStream(f) to f.extension.ifBlank { "mp4" }
                    } else null
                },
                onProgress = onProgress
            )
        }
    }

    fun importPortableBundle(
        sourceZipFile: File,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<ProjectState> {
        return runCatching {
            val freshId = UUID.randomUUID().toString()
            val mediaDir = mediaDirFor(freshId)
            val imported = PortableProjectBundler.importFromZipFile(
                zipFile = sourceZipFile,
                mediaOutputDir = mediaDir,
                localFileToUriString = { it.absolutePath },
                assignFreshProjectId = false,
                onProgress = onProgress
            )
            val finalState = imported.copy(projectId = freshId)
            saveProject(finalState)
            finalState
        }
    }
}
