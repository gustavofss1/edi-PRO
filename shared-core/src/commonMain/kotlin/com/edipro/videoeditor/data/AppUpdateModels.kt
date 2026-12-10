package com.edipro.videoeditor.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class AppUpdatePlatform {
    ANDROID_APK,
    ZORIN_DEB
}

@Serializable
data class RemoteReleaseInfo(
    val versionName: String,
    val tagName: String,
    val assetName: String,
    val downloadUrl: String,
    val assetSizeBytes: Long = 0L,
    val releaseNotes: String = "",
    val htmlUrl: String = ""
)

object AppVersionComparator {

    fun normalize(version: String): String =
        version.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")

    fun parseParts(version: String): List<Int> {
        val clean = normalize(version)
        if (clean.isBlank()) return listOf(0)
        return clean.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = parseParts(candidate)
        val b = parseParts(current)
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    /**
     * Parses GitHub's `/repos/{owner}/{repo}/releases/latest` JSON payload and selects
     * the best matching `.apk` or `.deb` asset for the target platform.
     */
    fun parseGitHubReleaseJson(jsonBody: String, platform: AppUpdatePlatform): RemoteReleaseInfo? {
        return runCatching {
            val root = Json.parseToJsonElement(jsonBody).jsonObject
            val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val versionName = normalize(tagName)
            if (versionName.isBlank()) return null

            val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val releaseNotes = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val assets = root["assets"]?.jsonArray ?: return null

            val expectedExt = when (platform) {
                AppUpdatePlatform.ANDROID_APK -> ".apk"
                AppUpdatePlatform.ZORIN_DEB -> ".deb"
            }

            // Prefer versioned asset over generic `-latest` alias when both exist
            val parsedAssets = assets.mapNotNull { elem ->
                val obj = elem.jsonObject
                val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                if (name.endsWith(expectedExt, ignoreCase = true) && url.isNotBlank()) {
                    Triple(name, url, size)
                } else null
            }

            val chosen = parsedAssets.firstOrNull { !it.first.contains("latest", ignoreCase = true) }
                ?: parsedAssets.firstOrNull()
                ?: return null

            RemoteReleaseInfo(
                versionName = versionName,
                tagName = tagName,
                assetName = chosen.first,
                downloadUrl = chosen.second,
                assetSizeBytes = chosen.third,
                releaseNotes = releaseNotes,
                htmlUrl = htmlUrl
            )
        }.getOrNull()
    }
}
