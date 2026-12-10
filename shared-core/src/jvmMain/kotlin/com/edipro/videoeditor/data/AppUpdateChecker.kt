package com.edipro.videoeditor.data

import java.net.HttpURLConnection
import java.net.URL

object AppUpdateChecker {
    const val RELEASES_LATEST_API_URL =
        "https://api.github.com/repos/gustavofss1/edi-PRO/releases/latest"

    /**
     * Checks GitHub Releases for a newer version than [currentVersion].
     * Returns `Result.success(info)` if an update is available, `Result.success(null)` if already up-to-date,
     * or `Result.failure(err)` if offline / API unreachable.
     */
    fun checkForUpdate(
        platform: AppUpdatePlatform,
        currentVersion: String,
        apiUrl: String = RELEASES_LATEST_API_URL
    ): Result<RemoteReleaseInfo?> {
        return runCatching {
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "EdiPRO-Studio/$currentVersion")
            }
            try {
                val code = conn.responseCode
                if (code == 404) return@runCatching null
                if (code !in 200..299) {
                    error("HTTP $code ao verificar atualizações")
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val release = AppVersionComparator.parseGitHubReleaseJson(body, platform) ?: return@runCatching null
                if (AppVersionComparator.isNewerVersion(release.versionName, currentVersion)) {
                    release
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }
    }
}
