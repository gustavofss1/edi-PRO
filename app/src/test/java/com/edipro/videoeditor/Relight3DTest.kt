package com.edipro.videoeditor

import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.ClipSplitHelper
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightPreset
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.SplitOutcome
import com.edipro.videoeditor.model.VirtualLight3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class Relight3DTest {

    @Test
    fun depthInferenceSizeAlwaysAlignsToMultipleOf14() {
        val cases = listOf(
            Triple(1080, 1920, 322),
            Triple(1920, 1080, 448),
            Triple(720, 720, 518),
            Triple(400, 900, 280)
        )
        for ((w, h, maxD) in cases) {
            val (outW, outH) = Relight3DRenderer.computeDepthInferenceSize(w, h, maxD)
            assertEquals("Width $outW must be multiple of 14", 0, outW % 14)
            assertEquals("Height $outH must be multiple of 14", 0, outH % 14)
            assertTrue(outW >= 14 && outH >= 14)
        }
    }

    @Test
    fun threeDSurfaceNormalLightingShadesSphereLitSideBrighterThanShadowSide() {
        val w = 80
        val h = 80
        val cx = w / 2f
        val cy = h / 2f
        val r = 26f
        val depth = FloatArray(w * h)
        val pixels = IntArray(w * h) { (0xFF shl 24) or (140 shl 16) or (140 shl 8) or 140 }

        // Protruding 3D hemisphere in center (higher z = closer to camera)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = (x - cx) / r
                val dy = (y - cy) / r
                val d2 = dx * dx + dy * dy
                depth[y * w + x] = if (d2 < 1f) sqrt(1f - d2) else 0f
            }
        }

        // Place bright warm 3D light on the LEFT side of the sphere
        val leftLight = VirtualLight3D(
            type = RelightLightType.POINT_3D,
            targetZone = RelightTargetZone.FULL_SCENE,
            colorArgb = 0xFFFFE0B0L,
            x = 0.10f,
            y = 0.50f,
            z = 0.70f,
            intensity = 1.8f,
            radius = 1.0f,
            softness = 0.25f
        )
        val config = RelightData(
            enabled = true,
            hasAiDepthMap = true,
            ambientLevel = 0.35f,
            reliefStrength = 1.4f,
            lights = listOf(leftLight)
        )

        val lit = Relight3DRenderer.relightPixels(pixels, w, h, depth, w, h, config, 0L)

        // Compare left cheek of sphere (x = cx - 15) vs right cheek of sphere (x = cx + 15)
        val leftPix = lit[(cy.toInt()) * w + (cx.toInt() - 15)]
        val rightPix = lit[(cy.toInt()) * w + (cx.toInt() + 15)]
        val leftR = (leftPix ushr 16) and 0xFF
        val rightR = (rightPix ushr 16) and 0xFF

        assertTrue("Left side facing light ($leftR) must be significantly brighter than shadow right side ($rightR)", leftR > rightR + 35)
    }

    @Test
    fun foregroundAndBackgroundDepthZonesIsolateLightingAccurately() {
        val w = 60
        val h = 40
        // Left half = Foreground (z = 0.90), Right half = Background (z = 0.10)
        val depth = FloatArray(w * h) { idx -> if (idx % w < w / 2) 0.90f else 0.10f }
        val gray = IntArray(w * h) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }

        // Cyan light restricted to BACKGROUND only
        val bgLight = VirtualLight3D(
            type = RelightLightType.DIRECTIONAL,
            targetZone = RelightTargetZone.BACKGROUND,
            colorArgb = 0xFF00F0FFL,
            x = 0.50f,
            y = 0.50f,
            z = 0.95f,
            intensity = 1.8f,
            radius = 1.4f
        )
        val cfg = RelightData(
            enabled = true,
            hasAiDepthMap = true,
            ambientLevel = 0.40f,
            depthSplit = 0.50f,
            lights = listOf(bgLight)
        )

        val lit = Relight3DRenderer.relightPixels(gray, w, h, depth, w, h, cfg, 0L)
        val fgPix = lit[(h / 2) * w + 10]
        val bgPix = lit[(h / 2) * w + (w - 10)]

        val fgBlue = fgPix and 0xFF
        val bgBlue = bgPix and 0xFF
        assertTrue("Background blue ($bgBlue) must be strongly lit while foreground blue ($fgBlue) stays dark", bgBlue > fgBlue + 60)
    }

    @Test
    fun depthPortraitBlurSoftensBackgroundWhileKeepingForegroundSharp() {
        val w = 64
        val h = 32
        // High-contrast checkerboard pattern across entire image
        val checker = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val v = if (((x / 2) + (y / 2)) % 2 == 0) 240 else 20
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        // Left half foreground (z=0.92), Right half background (z=0.08)
        val depth = FloatArray(w * h) { idx -> if (idx % w < w / 2) 0.92f else 0.08f }

        val cfg = RelightData(
            enabled = true,
            hasAiDepthMap = true,
            ambientLevel = 1.0f,
            depthSplit = 0.50f,
            portraitBlur = 0.95f,
            lights = emptyList()
        )
        val out = Relight3DRenderer.relightPixels(checker, w, h, depth, w, h, cfg, 0L)

        // Measure local contrast (max - min) in foreground patch vs background patch
        fun patchContrast(xStart: Int, xEnd: Int): Int {
            var mn = 255
            var mx = 0
            for (y in 8 until 24) {
                for (x in xStart until xEnd) {
                    val r = (out[y * w + x] ushr 16) and 0xFF
                    if (r < mn) mn = r
                    if (r > mx) mx = r
                }
            }
            return mx - mn
        }
        val fgContrast = patchContrast(4, 24)
        val bgContrast = patchContrast(40, 60)
        assertTrue("Foreground contrast ($fgContrast) should stay sharp vs blurred background ($bgContrast)", fgContrast > bgContrast + 80)
    }

    @Test
    fun virtualLightKeyframesInterpolateAndSliceAcrossClipSplits() {
        val animatedLight = VirtualLight3D(id = "l1", name = "Neon Mover")
            .upsertKeyframe(0L, x = 0.10f, y = 0.20f, z = 0.50f, intensity = 0.5f, radius = 0.6f)
            .upsertKeyframe(4_000L, x = 0.90f, y = 0.60f, z = 1.10f, intensity = 1.5f, radius = 1.0f)

        val midPose = animatedLight.evaluateAt(2_000L)
        assertEquals(0.50f, midPose.x, 1e-3f)
        assertEquals(0.40f, midPose.y, 1e-3f)
        assertEquals(0.80f, midPose.z, 1e-3f)
        assertEquals(1.00f, midPose.intensity, 1e-3f)

        val clip = MainClip(
            id = "relit-vid",
            uriString = "content://video/relit",
            displayName = "Studio.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 4_000L,
            trimStartMs = 0L,
            trimEndMs = 4_000L,
            relight = RelightData(
                hasAiDepthMap = true,
                isVideoSequence = true,
                frameDir = "/tmp/relit",
                frameFps = 20,
                frameCount = 80,
                lights = listOf(animatedLight)
            )
        )
        val state = ProjectState(
            mainClips = listOf(clip),
            playheadMs = 2_000L,
            selection = SelectionTarget.MainClipTarget(clip.id)
        )
        val split = (ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success).updatedState
        assertEquals(2, split.mainClips.size)

        val secondLight = split.mainClips[1].relight!!.lights.first()
        val poseAtSecondStart = secondLight.evaluateAt(0L)
        val poseAtSecondEnd = secondLight.evaluateAt(2_000L)
        assertEquals(0.50f, poseAtSecondStart.x, 1e-2f)
        assertEquals(0.90f, poseAtSecondEnd.x, 1e-2f)
    }

    @Test
    fun projectSerializerRoundtripsFullRelightDataAndKeyframes() {
        val preset = RelightPreset.CYBERPUNK_NEON
        val lights = preset.createLights().mapIndexed { idx, l ->
            if (idx == 0) l.upsertKeyframe(1_500L, x = 0.42f, y = 0.33f, z = 0.88f, intensity = 1.9f, radius = 0.85f) else l
        }
        val relight = RelightData(
            enabled = true,
            hasAiDepthMap = true,
            modelVariant = RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16,
            isVideoSequence = true,
            frameDir = "/cache/ai_relight/clip1",
            frameFps = 24,
            frameCount = 120,
            sourceTrimStartMs = 500L,
            ambientLevel = 0.44f,
            depthSplit = 0.52f,
            reliefStrength = 1.35f,
            portraitBlur = 0.35f,
            lights = lights
        )
        val state = ProjectState(
            projectId = "relight-proj",
            mainClips = listOf(
                MainClip(
                    id = "c1",
                    uriString = "content://video/1",
                    displayName = "Neon.mp4",
                    kind = MediaKind.VIDEO,
                    sourceDurationMs = 5_000L,
                    relight = relight
                )
            )
        )

        val json = ProjectSerializer.toJsonString(state)
        val restored = ProjectSerializer.fromJsonString(json)
        val restoredRelight = restored.mainClips.first().relight
        assertNotNull(restoredRelight)
        assertEquals(true, restoredRelight!!.hasAiDepthMap)
        assertEquals(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16, restoredRelight.modelVariant)
        assertEquals(24, restoredRelight.frameFps)
        assertEquals(0.44f, restoredRelight.ambientLevel, 1e-3f)
        assertEquals(0.35f, restoredRelight.portraitBlur, 1e-3f)
        assertEquals(2, restoredRelight.lights.size)
        assertEquals(1, restoredRelight.lights[0].keyframes.size)
        assertEquals(1_500L, restoredRelight.lights[0].keyframes[0].timeMs)
        assertEquals(0.42f, restoredRelight.lights[0].keyframes[0].x, 1e-3f)
    }
}
