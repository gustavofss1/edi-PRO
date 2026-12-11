package com.edipro.desktop.media

import com.edipro.desktop.platform.DesktopPaths
import com.edipro.videoeditor.ai.ColorPipelineMath
import com.edipro.videoeditor.ai.CubeLut
import com.edipro.videoeditor.model.ColorManagementConfig
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class DesktopLutEntry(val path: String, val name: String)

/**
 * Loads `.cube` LUTs from disk (cached by path + modified time) and keeps the user's LUT library
 * in `~/.local/share/EdiPRO/luts` so imported LUTs survive moving/deleting the original file.
 */
object DesktopLutLibrary {

    private data class CachedLut(val modified: Long, val lut: CubeLut)

    private val lutCache = ConcurrentHashMap<String, CachedLut>()
    private val preparedCache = ConcurrentHashMap<ColorManagementConfig, ColorPipelineMath.Prepared>()

    /** Returns the parsed LUT or null if the file is missing/invalid. */
    fun load(path: String?): CubeLut? {
        if (path.isNullOrBlank()) return null
        val file = DesktopMediaEngine.resolveLocalFile(path)
        if (!file.isFile) return null
        val modified = file.lastModified()
        lutCache[file.absolutePath]?.takeIf { it.modified == modified }?.let { return it.lut }
        val parsed = runCatching { CubeLut.parse(file.readText(), file.nameWithoutExtension) }.getOrNull() ?: return null
        lutCache[file.absolutePath] = CachedLut(modified, parsed)
        return parsed
    }

    /** Parses [file] and throws with a readable message if it is not a usable LUT. */
    fun validate(file: File): CubeLut {
        require(file.isFile) { "Arquivo não encontrado: ${file.name}" }
        require(file.length() < 64L * 1024 * 1024) { "LUT grande demais (máx. 64 MB)" }
        return CubeLut.parse(file.readText(), file.nameWithoutExtension)
    }

    /**
     * Copies [source] into the library (no-op if it already lives there) and returns the library copy.
     */
    fun importIntoLibrary(source: File): File {
        validate(source)
        val dir = DesktopPaths.lutsDir
        if (source.parentFile?.absoluteFile == dir.absoluteFile) return source
        val base = source.nameWithoutExtension.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "lut" }
        var target = File(dir, "$base.cube")
        var n = 2
        while (target.exists() && target.length() != source.length()) {
            target = File(dir, "$base ($n).cube")
            n++
        }
        if (!target.exists()) source.copyTo(target)
        return target
    }

    fun listLibrary(): List<DesktopLutEntry> =
        DesktopPaths.lutsDir.listFiles { f -> f.isFile && f.extension.equals("cube", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.map { DesktopLutEntry(it.absolutePath, it.nameWithoutExtension) }
            ?: emptyList()

    fun delete(path: String) {
        val f = File(path)
        if (f.parentFile?.absoluteFile == DesktopPaths.lutsDir.absoluteFile) f.delete()
        lutCache.remove(f.absolutePath)
    }

    /** Returns a ready-to-run pixel transform for [config], or null when it does nothing. */
    fun prepared(config: ColorManagementConfig): ColorPipelineMath.Prepared? {
        if (!config.isActive()) return null
        val lut = if (config.hasLut) load(config.lutPath) else null
        preparedCache[config]?.takeIf { it.lut === lut }?.let { return it.takeUnless { p -> p.isIdentity } }
        if (preparedCache.size > 64) preparedCache.clear()
        val p = ColorPipelineMath.Prepared(config, lut)
        preparedCache[config] = p
        return p.takeUnless { it.isIdentity }
    }
}
