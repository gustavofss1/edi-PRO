package com.edipro.desktop

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.videoeditor.model.LogProfile
import org.junit.Test
import org.junit.Assert.assertEquals

class DesktopColorProfileDetectionTest {

    private fun detect(transfer: String = "", primaries: String = "", codec: String = "h264", tags: String = "") =
        DesktopMediaEngine.detectColorProfileFromTags(transfer, primaries, codec, tags.lowercase())

    @Test
    fun iphoneHdrHlgIsDetected() {
        assertEquals(LogProfile.HLG, detect(transfer = "arib-std-b67", primaries = "bt2020", codec = "hevc"))
    }

    @Test
    fun explicitAppleLogTagWins() {
        assertEquals(LogProfile.APPLE_LOG, detect(tags = "com.apple.quicktime.camera.profile=\"Apple Log\""))
    }

    @Test
    fun appleProResInBt2020WithoutHdrTransferIsAppleLog() {
        assertEquals(
            LogProfile.APPLE_LOG,
            detect(transfer = "", primaries = "bt2020", codec = "prores", tags = "com.apple.quicktime.make=\"Apple\"")
        )
    }

    @Test
    fun sonySLog3IsDetected() {
        assertEquals(LogProfile.SLOG3, detect(tags = "gamma=S-Log3"))
    }

    @Test
    fun ordinaryRec709StaysNormal() {
        assertEquals(LogProfile.REC709, detect(transfer = "bt709", primaries = "bt709", tags = "com.apple.quicktime.make=\"Apple\""))
        assertEquals(LogProfile.REC709, detect(transfer = "smpte2084", primaries = "bt2020", codec = "hevc"))
    }
}
