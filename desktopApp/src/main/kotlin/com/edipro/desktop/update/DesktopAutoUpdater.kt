package com.edipro.desktop.update

import com.edipro.desktop.platform.DesktopPaths
import com.edipro.videoeditor.ai.AtomicHttpDownloader
import com.edipro.videoeditor.data.RemoteReleaseInfo
import java.io.File

data class DesktopUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: RemoteReleaseInfo? = null,
    val isDownloading: Boolean = false,
    val isInstalling: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedDebPath: String? = null,
    val statusText: String = "",
    val errorMessage: String? = null,
    val installSucceeded: Boolean = false,
    val dismissed: Boolean = false
)

sealed interface DebInstallResult {
    data object InstalledAndReadyToRelaunch : DebInstallResult
    data object OpenedInSystemInstaller : DebInstallResult
    data class Failed(val message: String) : DebInstallResult
}

object DesktopAutoUpdater {

    suspend fun downloadUpdateDeb(
        release: RemoteReleaseInfo,
        onProgress: (Float, String) -> Unit
    ): File {
        val dir = DesktopPaths.updatesDir.apply { mkdirs() }
        dir.listFiles { f -> f.isFile && f.name.endsWith(".deb", ignoreCase = true) }
            ?.forEach { it.delete() }

        val target = File(dir, release.assetName.ifBlank { "edipro-desktop-update.deb" })
        val expectedMb = if (release.assetSizeBytes > 0L) release.assetSizeBytes / (1024f * 1024f) else 85f
        return AtomicHttpDownloader.downloadFile(
            url = release.downloadUrl,
            target = target,
            minValidBytes = 1_000_000L,
            expectedMb = expectedMb,
            onProgress = { pct, mbDown, mbTotal ->
                val text = if (mbTotal > 0f) {
                    String.format(java.util.Locale.US, "Baixando atualização... %.1f / %.1f MB", mbDown, mbTotal)
                } else {
                    String.format(java.util.Locale.US, "Baixando atualização... %.1f MB", mbDown)
                }
                onProgress(pct.coerceIn(0f, 1f), text)
            }
        ).getOrThrow()
    }

    /**
     * Installs the downloaded `.deb` using Zorin OS's native PolicyKit (`pkexec`) graphical
     * password prompt. Falls back to `xdg-open` (Zorin Software / GDebi) if `pkexec` is unavailable.
     */
    fun installDebPackage(debFile: File): DebInstallResult {
        if (!debFile.exists() || !debFile.isFile) {
            return DebInstallResult.Failed("Arquivo .deb não encontrado.")
        }

        val hasPkexec = runCatching {
            ProcessBuilder("which", "pkexec").redirectErrorStream(true).start().waitFor() == 0
        }.getOrDefault(false)

        if (hasPkexec) {
            val res = runCatching {
                val proc = ProcessBuilder("pkexec", "dpkg", "-i", debFile.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val output = proc.inputStream.bufferedReader().readText()
                val code = proc.waitFor()
                code to output
            }.getOrNull()

            if (res != null) {
                val (exitCode, output) = res
                if (exitCode == 0) {
                    return DebInstallResult.InstalledAndReadyToRelaunch
                }
                if (exitCode == 126 || exitCode == 127) {
                    return DebInstallResult.Failed("Instalação cancelada pelo usuário.")
                }
                val lastLine = output.lineSequence().lastOrNull { it.isNotBlank() }?.take(120)
                return DebInstallResult.Failed(lastLine ?: "Falha no dpkg (código $exitCode).")
            }
        }

        // Fallback: open in Zorin Software / GDebi
        val opened = runCatching {
            ProcessBuilder("xdg-open", debFile.absolutePath).start()
            true
        }.getOrDefault(false)

        return if (opened) {
            DebInstallResult.OpenedInSystemInstaller
        } else {
            DebInstallResult.Failed("Salvo em ${debFile.absolutePath}. Instale com: sudo dpkg -i \"${debFile.absolutePath}\"")
        }
    }

    fun relaunchInstalledApp(): Boolean {
        val launcher = File("/usr/bin/edipro")
        if (!launcher.exists()) return false
        return runCatching {
            ProcessBuilder(launcher.absolutePath).start()
            true
        }.getOrDefault(false)
    }
}
