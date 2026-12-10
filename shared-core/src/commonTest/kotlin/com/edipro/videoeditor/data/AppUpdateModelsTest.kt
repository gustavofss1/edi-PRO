package com.edipro.videoeditor.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdateModelsTest {

    @Test
    fun versionComparisonHandlesSemanticAndRunNumbers() {
        assertTrue(AppVersionComparator.isNewerVersion("2.0.21", "2.0.20"))
        assertTrue(AppVersionComparator.isNewerVersion("v2.1.0", "2.0.99"))
        assertTrue(AppVersionComparator.isNewerVersion("3.0.0", "2.9.9"))
        assertFalse(AppVersionComparator.isNewerVersion("2.0.20", "2.0.20"))
        assertFalse(AppVersionComparator.isNewerVersion("v2.0.19", "2.0.20"))
    }

    @Test
    fun parsesGitHubReleaseAssetsForAndroidAndZorin() {
        val sampleJson = """
            {
              "tag_name": "v2.0.25",
              "html_url": "https://github.com/gustavofss1/edi-PRO/releases/tag/v2.0.25",
              "body": "Auto-update support",
              "assets": [
                {
                  "name": "EdiPRO-android-latest.apk",
                  "size": 59000000,
                  "browser_download_url": "https://github.com/gustavofss1/edi-PRO/releases/download/v2.0.25/EdiPRO-android-latest.apk"
                },
                {
                  "name": "EdiPRO-v2.0.25.apk",
                  "size": 59213361,
                  "browser_download_url": "https://github.com/gustavofss1/edi-PRO/releases/download/v2.0.25/EdiPRO-v2.0.25.apk"
                },
                {
                  "name": "edipro-desktop_2.0.25_amd64.deb",
                  "size": 86906082,
                  "browser_download_url": "https://github.com/gustavofss1/edi-PRO/releases/download/v2.0.25/edipro-desktop_2.0.25_amd64.deb"
                }
              ]
            }
        """.trimIndent()

        val android = AppVersionComparator.parseGitHubReleaseJson(sampleJson, AppUpdatePlatform.ANDROID_APK)
        assertNotNull(android)
        assertEquals("2.0.25", android.versionName)
        assertEquals("EdiPRO-v2.0.25.apk", android.assetName)

        val zorin = AppVersionComparator.parseGitHubReleaseJson(sampleJson, AppUpdatePlatform.ZORIN_DEB)
        assertNotNull(zorin)
        assertEquals("2.0.25", zorin.versionName)
        assertEquals("edipro-desktop_2.0.25_amd64.deb", zorin.assetName)

        assertNull(AppVersionComparator.parseGitHubReleaseJson("{}", AppUpdatePlatform.ANDROID_APK))
    }
}
