package com.edipro.videoeditor.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.edipro.videoeditor.ai.AtomicHttpDownloader
import com.edipro.videoeditor.data.RemoteReleaseInfo
import java.io.File

data class AndroidUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: RemoteReleaseInfo? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedApkPath: String? = null,
    val statusText: String = "",
    val errorMessage: String? = null,
    val dismissed: Boolean = false
)

object AndroidAutoUpdater {

    suspend fun downloadUpdateApk(
        context: Context,
        release: RemoteReleaseInfo,
        onProgress: (Float, String) -> Unit
    ): File {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean stale APKs before downloading
        updatesDir.listFiles { f -> f.isFile && f.name.endsWith(".apk", ignoreCase = true) }
            ?.forEach { it.delete() }

        val target = File(updatesDir, release.assetName.ifBlank { "EdiPRO-update.apk" })
        val expectedMb = if (release.assetSizeBytes > 0L) release.assetSizeBytes / (1024f * 1024f) else 60f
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

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists() || !apkFile.isFile) return false
        if (!canInstallPackages(context)) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(settingsIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }
}
