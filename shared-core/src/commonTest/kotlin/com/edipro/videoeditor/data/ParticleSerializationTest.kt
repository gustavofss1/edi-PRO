package com.edipro.videoeditor.data

import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleLightConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.TextStyleConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParticleSerializationTest {

    private val tracking = ParticleTrackData(
        targetClipId = "clip-7",
        targetIsOverlay = true,
        targetUri = "file:///videos/m\u00e3o.mp4",
        frameWidth = 1920,
        frameHeight = 1080,
        mode = ParticleTrackMode.HAND,
        anchor = ParticleAnchor.INDEX_TIP,
        referenceSize = 0.18f,
        points = listOf(
            ParticleTrackPoint(1_000L, 0.25f, 0.5f, 0.125f, angleDeg = -12.5f, confidence = 0.75f),
            ParticleTrackPoint(1_033L, 0.2625f, 0.49f, 0.13f, angleDeg = -11.25f, confidence = 0.9f),
            ParticleTrackPoint(1_067L, 0.275f, 0.4825f, 0.13575f, angleDeg = 170f, confidence = 1f)
        ),
        followScale = false,
        followRotation = true,
        enabled = true
    )

    // Every value survives the compact encoding exactly (<= 5 decimals for track samples).
    private val config = ParticleEmitterConfig(
        type = ParticleType.FIRE,
        seed = 424_242,
        colorArgb = 0xFF3DFF8AL,
        secondaryColorArgb = 0xFFDAFFE8L,
        amount = 1.75f,
        size = 0.5f,
        speed = 2.25f,
        directionDeg = -120f,
        spreadDeg = 45f,
        gravity = 0.25f,
        turbulence = 2.5f,
        lifetime = 1.5f,
        emitterRadius = 0.125f,
        intensity = 1.25f,
        timeOffsetMs = -750L,
        prewarm = false,
        light = ParticleLightConfig(enabled = true, intensity = 2.25f, radius = 0.875f, colorArgb = 0xFFFFAA00L, flicker = 0.5f),
        tracking = tracking
    )

    private fun project(vararg items: OverlayItem) = ProjectState(
        projectName = "Part\u00edculas",
        overlayTracks = listOf(OverlayTrack(id = "t1", name = "Camada 1", items = items.toList()))
    )

    private fun emitter(cfg: ParticleEmitterConfig) = OverlayItem(
        id = "pfx-1",
        type = OverlayType.PARTICLES,
        displayName = cfg.type.label,
        startMs = 1_500L,
        sourceDurationMs = 600_000L,
        trimStartMs = 0L,
        trimEndMs = 95_000L,
        offsetX = 0.25f,
        offsetY = -0.5f,
        particles = cfg
    )

    private val title = OverlayItem(
        id = "txt-1",
        type = OverlayType.TEXT,
        displayName = "T\u00edtulo",
        startMs = 0L,
        textStyle = TextStyleConfig(text = "Ol\u00e1")
    )

    @Test
    fun `particle emitters survive a save and load round trip`() {
        val json = ProjectSerializer.toJsonString(project(emitter(config), title))
        val items = ProjectSerializer.fromJsonString(json).overlayTracks.single().items
        val item = items[0]
        assertEquals(OverlayType.PARTICLES, item.type)
        assertNull(item.uriString)
        assertEquals(1_500L, item.startMs)
        assertEquals(95_000L, item.trimEndMs, "a long emitter must not be cut to 60 s on load")
        assertEquals(0.25f, item.evaluateTransformAt(0L).offsetX, 1e-6f)
        assertEquals(config, item.particles)
        assertNull(items[1].particles)
        assertEquals("Ol\u00e1", items[1].textStyle?.text)

        // Saving again writes the same emitter block (nothing drifts on repeated saves).
        fun particlesBlock(s: String) = Json.parseToJsonElement(s).jsonObject["overlayTracks"]!!.jsonArray[0].jsonObject["items"]!!
            .jsonArray[0].jsonObject["particles"]
        val resaved = ProjectSerializer.toJsonString(ProjectSerializer.fromJsonString(json))
        assertNotNull(particlesBlock(json))
        assertEquals(particlesBlock(json), particlesBlock(resaved))
    }

    @Test
    fun `tracking samples are stored as compact parallel arrays`() {
        val json = ProjectSerializer.toJsonString(project(emitter(config)))
        val root = Json.parseToJsonElement(json).jsonObject
        val item = root["overlayTracks"]!!.jsonArray[0].jsonObject["items"]!!.jsonArray[0].jsonObject
        val tracks = item["particles"]!!.jsonObject["tracking"]!!.jsonObject
        for (key in listOf("t", "x", "y", "s", "a", "c")) assertEquals(3, tracks[key]!!.jsonArray.size, key)
        assertFalse("points" in tracks)
        assertEquals("file:///videos/m\u00e3o.mp4", tracks["targetUri"].toString().trim('"'))

        // Neutral angle and confidence columns are left out entirely.
        val plain = config.copy(tracking = tracking.copy(points = tracking.points.map { it.copy(angleDeg = 0f, confidence = 1f) }))
        val plainTracks = Json.parseToJsonElement(ProjectSerializer.toJsonString(project(emitter(plain)))).jsonObject["overlayTracks"]!!
            .jsonArray[0].jsonObject["items"]!!.jsonArray[0].jsonObject["particles"]!!.jsonObject["tracking"]!!.jsonObject
        assertFalse("a" in plainTracks || "c" in plainTracks)
        assertEquals(plain, ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(project(emitter(plain))))
            .overlayTracks.single().items.single().particles)

        // Arbitrary precision is rounded to a few decimals and stays close.
        val fine = config.copy(tracking = tracking.copy(points = listOf(ParticleTrackPoint(5L, 0.123456789f, 0.987654321f, 0.0333333f, 33.33333f, 0.6666666f))))
        val back = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(project(emitter(fine))))
            .overlayTracks.single().items.single().particles!!.tracking!!.points.single()
        assertEquals(0.123456789f, back.x, 1e-5f)
        assertEquals(0.987654321f, back.y, 1e-5f)
        assertEquals(0.0333333f, back.size, 1e-5f)
        assertEquals(33.33333f, back.angleDeg, 0.01f)
        assertEquals(0.6666666f, back.confidence, 0.001f)
    }

    @Test
    fun `out of range or unknown particle values are clamped on load`() {
        val json = """
            {
              "projectId": "p1", "projectName": "X",
              "overlayTracks": [ { "id": "t", "name": "C", "items": [
                { "id": "e", "type": "PARTICLES", "displayName": "?", "startMs": 0, "sourceDurationMs": 600000, "trimEndMs": 5000,
                  "particles": {
                    "type": "PLASMA", "seed": 3, "amount": 99, "size": -5, "speed": 0, "spreadDeg": 720, "gravity": -1,
                    "turbulence": 12, "lifetime": 0, "emitterRadius": 5, "intensity": 9, "timeOffsetMs": 999999999999999,
                    "directionDeg": 450, "prewarm": "sim",
                    "light": { "enabled": true, "intensity": 10, "radius": 0, "flicker": 3, "colorArgb": null },
                    "tracking": { "targetClipId": "c1", "mode": "EYE", "anchor": "NOSE", "referenceSize": 0,
                      "t": [300, 100, 200, "x"], "x": [0.5, 0.25, 9], "y": [0.5, 0.5, -9, 0.1], "s": [0.2] }
                  }
                }
              ] } ]
            }
        """.trimIndent()
        val p = assertNotNull(ProjectSerializer.fromJsonString(json).overlayTracks.single().items.single().particles)
        assertEquals(ParticleType.ENERGY, p.type, "an unknown kind falls back to a default one")
        assertEquals(3, p.seed)
        assertEquals(3f, p.amount)
        assertEquals(0.2f, p.size)
        assertEquals(0.1f, p.speed)
        assertEquals(360f, p.spreadDeg)
        assertEquals(0f, p.gravity)
        assertEquals(3f, p.turbulence)
        assertEquals(0.2f, p.lifetime)
        assertEquals(1f, p.emitterRadius)
        assertEquals(2f, p.intensity)
        assertEquals(86_400_000L, p.timeOffsetMs)
        assertEquals(90f, p.directionDeg, 1e-4f)
        assertTrue(p.prewarm)
        assertEquals(ParticleLightConfig(enabled = true, intensity = 2.5f, radius = 0.1f, colorArgb = null, flicker = 1f), p.light)
        val tr = assertNotNull(p.tracking)
        assertEquals(ParticleTrackMode.OBJECT, tr.mode)
        assertEquals(ParticleAnchor.POINT, tr.anchor)
        assertTrue(tr.referenceSize > 0f)
        assertEquals(listOf(100L, 200L, 300L), tr.points.map { it.sourceTimeMs }, "samples are sorted and cut to the shortest column")
        assertEquals(1.5f, tr.points[1].x)
        assertEquals(-0.5f, tr.points[1].y)
        assertEquals(0.2f, tr.points[2].size)
    }

    @Test
    fun `projects saved before particles existed still load`() {
        val legacyJson = """
            {
              "projectId": "legacy-1",
              "projectName": "Antigo",
              "mainClips": [
                { "id": "m1", "uriString": "/a.mp4", "displayName": "A", "kind": "VIDEO", "sourceDurationMs": 2000 }
              ],
              "overlayTracks": [
                { "id": "t1", "name": "Camada", "items": [
                  { "id": "i1", "type": "IMAGE", "displayName": "Img", "uriString": "/b.png", "startMs": 0, "sourceDurationMs": 2000 },
                  { "id": "i2", "type": "TEXT", "displayName": "Txt", "startMs": 500, "sourceDurationMs": 3000,
                    "textStyle": { "text": "Oi" } },
                  { "id": "i3", "type": "PARTICLES", "displayName": "Energia", "startMs": 0, "sourceDurationMs": 600000, "trimEndMs": 5000 }
                ] }
              ]
            }
        """.trimIndent()
        val items = ProjectSerializer.fromJsonString(legacyJson).overlayTracks.single().items
        assertEquals(listOf(OverlayType.IMAGE, OverlayType.TEXT, OverlayType.PARTICLES), items.map { it.type })
        assertNull(items[0].particles)
        assertNull(items[1].particles)
        assertEquals(ParticleEmitterConfig(), items[2].particles, "an emitter without settings gets the defaults")

        // Projects without emitters do not grow a particles block when saved.
        val noParticles = ProjectSerializer.toJsonString(project(title))
        assertFalse("\"particles\"" in noParticles)
    }
}
