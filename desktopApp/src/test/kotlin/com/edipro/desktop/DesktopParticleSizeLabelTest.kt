package com.edipro.desktop

import com.edipro.desktop.ui.particleSizeLabel
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import org.junit.Assert.assertEquals
import org.junit.Test

/** The size slider says it is relative to the hand exactly when the emitter takes its base size from a hand. */
class DesktopParticleSizeLabelTest {

    private fun track(mode: ParticleTrackMode, enabled: Boolean = true, points: Int = 3) = ParticleTrackData(
        targetClipId = "c1", targetUri = "file:///m.mp4", frameWidth = 1080, frameHeight = 1920, mode = mode,
        anchor = if (mode == ParticleTrackMode.HAND) ParticleAnchor.INDEX_TIP else ParticleAnchor.POINT, referenceSize = 0.12f,
        points = (0 until points).map { ParticleTrackPoint(it * 33L, 0.5f, 0.5f, 0.12f, 0f, 0.9f) }, enabled = enabled
    )

    @Test
    fun theSizeSliderNamesTheHandOnlyWhenTheEmitterIsSizedByIt() {
        val fire = ParticleEmitterConfig(type = ParticleType.FIRE)
        assertEquals("Tamanho (em relação à mão)", particleSizeLabel(fire.copy(tracking = track(ParticleTrackMode.HAND))))
        assertEquals("Tamanho", particleSizeLabel(fire))
        assertEquals("Tamanho", particleSizeLabel(fire.copy(tracking = track(ParticleTrackMode.OBJECT))))
        // Tracking switched off, or a track without points: the emitter keeps its own size.
        assertEquals("Tamanho", particleSizeLabel(fire.copy(tracking = track(ParticleTrackMode.HAND, enabled = false))))
        assertEquals("Tamanho", particleSizeLabel(fire.copy(tracking = track(ParticleTrackMode.HAND, points = 0))))
        // Every type locked to a hand (switching the type keeps the track), except snow: it fills the frame and keeps its
        // own size.
        for (type in ParticleType.entries) {
            val expected = if (type == ParticleType.SNOW) "Tamanho" else "Tamanho (em relação à mão)"
            assertEquals(type.name, expected, particleSizeLabel(fire.copy(tracking = track(ParticleTrackMode.HAND)).withType(type)))
        }
    }
}
