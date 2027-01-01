package com.edipro.videoeditor.ai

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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Relight3DRendererTest {

    private fun gray(v: Int, a: Int = 255): Int = (a shl 24) or (v shl 16) or (v shl 8) or v

    private fun red(c: Int) = (c ushr 16) and 0xFF

    private fun luma(c: Int): Float = 0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)

    private fun keyLight(x: Float = 0.10f, y: Float = 0.50f) = VirtualLight3D(
        id = "key",
        type = RelightLightType.POINT_3D,
        targetZone = RelightTargetZone.FULL_SCENE,
        colorArgb = 0xFFFFE0B0L,
        x = x,
        y = y,
        z = 0.70f,
        intensity = 1.8f,
        radius = 1.0f,
        softness = 0.25f
    )

    private fun allTypeLights(count: Int): List<VirtualLight3D> {
        val types = RelightLightType.entries
        val zones = RelightTargetZone.entries
        return (0 until count).map { i ->
            VirtualLight3D(
                id = "l$i",
                type = types[i % types.size],
                targetZone = zones[i % zones.size],
                colorArgb = listOf(0xFFFFB46BL, 0xFF4FA8FFL, 0xFFFF2EA8L, 0xFFFFFFFFL, 0xFF00F0FFL)[i % 5],
                x = 0.1f + 0.8f * ((i * 37) % 11) / 10f,
                y = 0.1f + 0.8f * ((i * 53) % 7) / 6f,
                z = 0.3f + 0.1f * (i % 6),
                intensity = 0.6f + 0.25f * (i % 5),
                radius = 0.5f + 0.1f * (i % 7),
                softness = 0.2f + 0.1f * (i % 6)
            )
        }
    }

    // ---------------------------------------------------------------- ported from the Android suite

    @Test
    fun depthInferenceSizeAlwaysAlignsToMultipleOf14() {
        val cases = listOf(
            Triple(1080, 1920, 322),
            Triple(1920, 1080, 448),
            Triple(720, 720, 518),
            Triple(400, 900, 280),
            Triple(1080, 1920, 392)
        )
        for ((w, h, maxD) in cases) {
            val (outW, outH) = Relight3DRenderer.computeDepthInferenceSize(w, h, maxD)
            assertEquals(0, outW % 14, "Width $outW must be a multiple of 14")
            assertEquals(0, outH % 14, "Height $outH must be a multiple of 14")
            assertTrue(outW >= 14 && outH >= 14)
        }
    }

    @Test
    fun surfaceNormalLightingShadesSphereLitSideBrighterThanShadowSide() {
        val w = 80
        val h = 80
        val cx = w / 2f
        val cy = h / 2f
        val r = 26f
        val depth = FloatArray(w * h)
        val pixels = IntArray(w * h) { gray(140) }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = (x - cx) / r
                val dy = (y - cy) / r
                val d2 = dx * dx + dy * dy
                depth[y * w + x] = if (d2 < 1f) sqrt(1f - d2) else 0f
            }
        }
        val config = RelightData(
            enabled = true,
            hasAiDepthMap = true,
            ambientLevel = 0.35f,
            reliefStrength = 1.4f,
            lights = listOf(keyLight())
        )
        val lit = Relight3DRenderer.relightPixels(pixels, w, h, depth, w, h, config, 0L)
        val leftR = red(lit[cy.toInt() * w + (cx.toInt() - 15)])
        val rightR = red(lit[cy.toInt() * w + (cx.toInt() + 15)])
        assertTrue(leftR > rightR + 35, "Side facing the light ($leftR) must be clearly brighter than the shadow side ($rightR)")
    }

    @Test
    fun foregroundAndBackgroundDepthZonesIsolateLighting() {
        val w = 60
        val h = 40
        val depth = FloatArray(w * h) { idx -> if (idx % w < w / 2) 0.90f else 0.10f }
        val pixels = IntArray(w * h) { gray(128) }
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
        val cfg = RelightData(enabled = true, hasAiDepthMap = true, ambientLevel = 0.40f, depthSplit = 0.50f, lights = listOf(bgLight))
        val lit = Relight3DRenderer.relightPixels(pixels, w, h, depth, w, h, cfg, 0L)
        val fgBlue = lit[(h / 2) * w + 10] and 0xFF
        val bgBlue = lit[(h / 2) * w + (w - 10)] and 0xFF
        assertTrue(bgBlue > fgBlue + 60, "Background blue ($bgBlue) must be lit while the foreground ($fgBlue) stays dark")
    }

    @Test
    fun depthPortraitBlurSoftensBackgroundWhileKeepingForegroundSharp() {
        val w = 64
        val h = 32
        val checker = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            gray(if (((x / 2) + (y / 2)) % 2 == 0) 240 else 20)
        }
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
        fun patchContrast(xStart: Int, xEnd: Int): Int {
            var mn = 255
            var mx = 0
            for (y in 8 until 24) {
                for (x in xStart until xEnd) {
                    val r = red(out[y * w + x])
                    if (r < mn) mn = r
                    if (r > mx) mx = r
                }
            }
            return mx - mn
        }
        val fgContrast = patchContrast(4, 24)
        val bgContrast = patchContrast(40, 60)
        assertTrue(fgContrast > bgContrast + 80, "Foreground contrast ($fgContrast) should stay sharp vs blurred background ($bgContrast)")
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
        val state = ProjectState(mainClips = listOf(clip), playheadMs = 2_000L, selection = SelectionTarget.MainClipTarget(clip.id))
        val split = (ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success).updatedState
        assertEquals(2, split.mainClips.size)
        val secondLight = split.mainClips[1].relight!!.lights.first()
        assertEquals(0.50f, secondLight.evaluateAt(0L).x, 1e-2f)
        assertEquals(0.90f, secondLight.evaluateAt(2_000L).x, 1e-2f)
    }

    @Test
    fun projectSerializerRoundtripsFullRelightDataAndKeyframes() {
        val lights = RelightPreset.CYBERPUNK_NEON.createLights().mapIndexed { idx, l ->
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
        val restored = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(state)).mainClips.first().relight
        assertNotNull(restored)
        assertEquals(true, restored.hasAiDepthMap)
        assertEquals(RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_FP16, restored.modelVariant)
        assertEquals(24, restored.frameFps)
        assertEquals(0.44f, restored.ambientLevel, 1e-3f)
        assertEquals(0.35f, restored.portraitBlur, 1e-3f)
        assertEquals(2, restored.lights.size)
        assertEquals(1, restored.lights[0].keyframes.size)
        assertEquals(1_500L, restored.lights[0].keyframes[0].timeMs)
        assertEquals(0.42f, restored.lights[0].keyframes[0].x, 1e-3f)
    }

    // ---------------------------------------------------------------- zoom quality

    /**
     * A coarse depth grid (the AI map is ~300-500 px) relit at a much larger size must not show texel tiles: the
     * brightness step between neighbouring pixels across a texel boundary must be comparable to the step inside a
     * texel (the old renderer sampled normals per texel and measured 14-18x here).
     */
    @Test
    fun coarseDepthRelitLargeHasNoTexelBlocks() {
        val dW = 24
        val dH = 24
        val depth = FloatArray(dW * dH) { i ->
            val x = (i % dW + 0.5f) / dW - 0.5f
            val y = (i / dW + 0.5f) / dH - 0.5f
            (0.5f + 0.45f * (1f - 3.2f * (x * x + y * y))).coerceIn(0f, 1f)
        }
        val w = 240
        val h = 240
        val pixels = IntArray(w * h) { gray(150) }
        val cfg = RelightData(
            enabled = true,
            hasAiDepthMap = true,
            ambientLevel = 0.5f,
            reliefStrength = 1.3f,
            lights = listOf(keyLight(x = 0.05f, y = 0.30f))
        )
        val lit = Relight3DRenderer.relightPixels(pixels, w, h, depth, dW, dH, cfg, 0L)

        fun oldTexel(x: Int, len: Int, dLen: Int): Int = ((x.toFloat() / (len - 1)) * (dLen - 1)).toInt()
        fun centreTexel(x: Int, len: Int, dLen: Int): Int = ((x + 0.5f) * dLen / len - 0.5f).toInt()

        var maxBoundary = 0f
        var maxInside = 0f
        for (y in h / 4 until 3 * h / 4) {
            for (x in w / 8 until 7 * w / 8) {
                val step = abs(luma(lit[y * w + x + 1]) - luma(lit[y * w + x]))
                val boundary = oldTexel(x, w, dW) != oldTexel(x + 1, w, dW) ||
                    centreTexel(x, w, dW) != centreTexel(x + 1, w, dW)
                if (boundary) maxBoundary = max(maxBoundary, step) else maxInside = max(maxInside, step)
            }
        }
        val ratio = maxBoundary / max(maxInside, 0.5f)
        assertTrue(ratio <= 2.0f, "Texel-boundary step $maxBoundary vs inside $maxInside (ratio $ratio) shows blocks")
    }

    // ---------------------------------------------------------------- lights-only mode

    @Test
    fun lightsOnlyNeverDarkensAnyPixel() {
        val rnd = Random(7)
        val w = 97
        val h = 61
        val pixels = IntArray(w * h) { (rnd.nextInt(256) shl 24) or (rnd.nextInt(0x1000000)) }
        val dW = 19
        val dH = 13
        val depth = FloatArray(dW * dH) { rnd.nextFloat() }
        for (cfg in listOf(
            RelightData(ambientLevel = 0.2f, portraitBlur = 0.8f, lights = allTypeLights(7)),
            RelightData(ambientLevel = 1.4f, lights = allTypeLights(3)),
            RelightData(ambientLevel = 0.5f, lights = allTypeLights(9).map { it.copy(intensity = 2.5f) })
        )) {
            for (field in listOf(null, Relight3DRenderer.flatDepthField(w, h))) {
                val out = Relight3DRenderer.relightPixels(
                    pixels, w, h, depth, dW, dH, cfg, 0L, preparedField = field, lightsOnly = true
                )
                for (i in pixels.indices) {
                    val s = pixels[i]
                    val o = out[i]
                    assertEquals(s ushr 24, o ushr 24, "alpha changed at $i")
                    assertTrue(((o ushr 16) and 0xFF) >= ((s ushr 16) and 0xFF), "red darkened at $i")
                    assertTrue(((o ushr 8) and 0xFF) >= ((s ushr 8) and 0xFF), "green darkened at $i")
                    assertTrue((o and 0xFF) >= (s and 0xFF), "blue darkened at $i")
                }
            }
        }
    }

    @Test
    fun lightsOnlyWithoutActiveLightsLeavesPixelsUntouched() {
        val rnd = Random(11)
        val w = 33
        val h = 21
        val pixels = IntArray(w * h) { rnd.nextInt() }
        val cfg = RelightData(ambientLevel = 0.3f, portraitBlur = 0.9f, lights = allTypeLights(5).map { it.copy(enabled = false) })
        val out = Relight3DRenderer.relightPixels(
            pixels, w, h, FloatArray(0), 0, 0, cfg, 0L, preparedField = Relight3DRenderer.flatDepthField(w, h), lightsOnly = true
        )
        assertContentEquals(pixels, out)
    }

    @Test
    fun lightsOnlyToneMapIsMonotoneBoundedAndNeverBelowSource() {
        val srcs = floatArrayOf(0f, 0.1f, 0.5f, 0.77f, 0.78f, 0.9f, 0.999f, 1f)
        for (s in srcs) {
            var prev = Relight3DRenderer.lightsOnlyToneMap(s, s)
            assertEquals(s, prev, 1e-6f)
            var x = s
            while (x < s + 4f) {
                val y = Relight3DRenderer.lightsOnlyToneMap(s, x)
                assertTrue(y >= s - 1e-6f && y <= 1f, "out of range for src $s x $x: $y")
                assertTrue(y >= prev - 1e-6f, "not monotone for src $s at $x")
                prev = y
                x += 0.01f
            }
        }
    }

    // ---------------------------------------------------------------- bands, sizes, light count

    @Test
    fun bandRenderingMatchesFullRendering() {
        val rnd = Random(3)
        val w = 83
        val h = 71
        val pixels = IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0x1000000) }
        val dW = 17
        val dH = 15
        val depth = FloatArray(dW * dH) { i -> ((i % dW) + (i / dW)).toFloat() / (dW + dH) }
        for (blur in floatArrayOf(0f, 0.9f)) {
            val cfg = RelightData(ambientLevel = 0.6f, portraitBlur = blur, lights = allTypeLights(6))
            val field = Relight3DRenderer.prepareDepthField(depth, dW, dH, pixels, w, h, cfg.reliefStrength)
            val full = Relight3DRenderer.relightPixels(pixels, w, h, depth, dW, dH, cfg, 250L, preparedField = field)

            val cuts = intArrayOf(0, 1, 9, 30, 31, 70, h)
            val stitched = IntArray(w * h)
            for (b in 0 until cuts.size - 1) {
                val band = Relight3DRenderer.relightPixels(
                    pixels, w, h, depth, dW, dH, cfg, 250L, preparedField = field, rowStart = cuts[b], rowEnd = cuts[b + 1]
                )
                // Rows outside the band are the source.
                for (y in 0 until h) {
                    if (y < cuts[b] || y >= cuts[b + 1]) {
                        for (x in 0 until w) assertEquals(pixels[y * w + x], band[y * w + x])
                    }
                }
                band.copyInto(stitched, cuts[b] * w, cuts[b] * w, cuts[b + 1] * w)
            }
            assertContentEquals(full, stitched, "bands differ from the full render (blur $blur)")

            val shared = IntArray(w * h)
            for (b in 0 until cuts.size - 1) {
                Relight3DRenderer.relightRowsInto(shared, pixels, w, h, field, cfg, 250L, false, cuts[b], cuts[b + 1])
            }
            assertContentEquals(full, shared)
        }
    }

    @Test
    fun degenerateSizesDoNotCrash() {
        val cfg = RelightData(ambientLevel = 0.8f, portraitBlur = 0.5f, lights = allTypeLights(5))
        // 1x1 depth = flat field.
        val px = IntArray(40 * 30) { gray(100) }
        val flatOut = Relight3DRenderer.relightPixels(px, 40, 30, floatArrayOf(0.7f), 1, 1, cfg, 0L)
        assertEquals(px.size, flatOut.size)
        // 1x1 image, 1xN and Nx1 images, depth larger than the image, empty depth.
        val sizes = listOf(1 to 1, 1 to 17, 23 to 1, 2 to 2)
        for ((w, h) in sizes) {
            val img = IntArray(w * h) { gray(90 + it % 100) }
            val big = FloatArray(64 * 48) { it / (64f * 48f) }
            assertEquals(w * h, Relight3DRenderer.relightPixels(img, w, h, big, 64, 48, cfg, 0L).size)
            assertEquals(w * h, Relight3DRenderer.relightPixels(img, w, h, FloatArray(0), 0, 0, cfg, 0L).size)
            val field = Relight3DRenderer.prepareDepthField(big, 64, 48, img, w, h, 1f)
            assertTrue(field.width >= 1 && field.height >= 1)
            assertEquals(w * h, Relight3DRenderer.relightPixels(img, w, h, big, 64, 48, cfg, 0L, preparedField = field).size)
        }
        // Empty image.
        assertEquals(0, Relight3DRenderer.relightPixels(IntArray(0), 0, 0, FloatArray(0), 0, 0, cfg, 0L).size)
        // A flat field is constant: depth 0.5, normals facing the camera.
        val flat = Relight3DRenderer.flatDepthField(1920, 1080)
        assertTrue(flat.depth.all { it == 0.5f })
        for (i in 0 until flat.width * flat.height) {
            assertEquals(0f, flat.normals[i * 3])
            assertEquals(0f, flat.normals[i * 3 + 1])
            assertEquals(1f, flat.normals[i * 3 + 2])
        }
    }

    @Test
    fun moreThanFourLightsAllContribute() {
        val w = 48
        val h = 48
        val px = IntArray(w * h) { gray(110) }
        val field = Relight3DRenderer.flatDepthField(w, h)
        val lights = (0 until 8).map { i ->
            VirtualLight3D(
                id = "p$i", type = RelightLightType.POINT_3D, targetZone = RelightTargetZone.FULL_SCENE,
                colorArgb = 0xFFFFFFFFL, x = 0.06f + i * 0.125f, y = 0.5f, z = 0.6f, intensity = 1.2f, radius = 0.25f
            )
        }
        val four = Relight3DRenderer.relightPixels(px, w, h, FloatArray(0), 0, 0, RelightData(lights = lights.take(4)), 0L, preparedField = field, lightsOnly = true)
        val eight = Relight3DRenderer.relightPixels(px, w, h, FloatArray(0), 0, 0, RelightData(lights = lights), 0L, preparedField = field, lightsOnly = true)
        // Pixels under lights 5..8 (right half) are only lit when all eight lights are used.
        val y = h / 2
        val x = (w * 0.85f).toInt()
        assertTrue(red(eight[y * w + x]) > red(four[y * w + x]) + 10, "lights beyond the fourth must contribute")
    }

    @Test
    fun disabledConfigReturnsACopyOfTheSource() {
        val px = IntArray(12 * 8) { gray(it) }
        val out = Relight3DRenderer.relightPixels(px, 12, 8, FloatArray(96) { 0.5f }, 12, 8, RelightData(enabled = false), 0L)
        assertContentEquals(px, out)
        assertTrue(out !== px)
    }

    @Test
    fun preparedFieldSnapsSilhouetteToTheImageEdge() {
        // A person-like bright block on a dark background, depth given on a coarse 8x8 grid.
        val w = 128
        val h = 128
        val img = IntArray(w * h) { i -> if (i % w in 40 until 88 && i / w in 24 until 128) gray(210) else gray(30) }
        // Coarse depth as a real downscaled map: each texel holds the area-averaged depth of its 16x16 pixels.
        val dW = 8
        val dH = 8
        val depth = FloatArray(dW * dH) { i ->
            val tx = (i % dW) * 16
            val ty = (i / dW) * 16
            var inside = 0
            for (yy in ty until ty + 16) for (xx in tx until tx + 16) if (xx in 40 until 88 && yy >= 24) inside++
            0.1f + 0.8f * inside / 256f
        }
        val field = Relight3DRenderer.prepareDepthField(depth, dW, dH, img, w, h, 1f)
        assertEquals(w, field.width)
        val row = 80 * w
        // Two pixels inside / outside the true edge must sit clearly on their own side of the split.
        assertTrue(field.depth[row + 42] > 0.6f, "inside edge ${field.depth[row + 42]}")
        assertTrue(field.depth[row + 37] < 0.4f, "outside edge ${field.depth[row + 37]}")
        assertTrue(field.depth[row + 85] > 0.6f, "inside right edge ${field.depth[row + 85]}")
        assertTrue(field.depth[row + 90] < 0.4f, "outside right edge ${field.depth[row + 90]}")
        // Normals are unit length everywhere.
        for (i in 0 until w * h) {
            val nx = field.normals[i * 3]
            val ny = field.normals[i * 3 + 1]
            val nz = field.normals[i * 3 + 2]
            assertEquals(1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-3f)
            assertTrue(nz > 0f)
        }
    }

    @Test
    fun reliefStrengthDoesNotDependOnDepthGridResolution() {
        // The same smooth dome sampled at the two grid sizes the analysis produces (322 vs 518 px, ratio 1.6) must
        // give (almost) the same shading: relief is measured in image units, not per texel.
        fun dome(n: Int) = FloatArray(n * n) { i ->
            val x = (i % n + 0.5f) / n - 0.5f
            val y = (i / n + 0.5f) / n - 0.5f
            (0.5f + 0.4f * (1f - 3f * (x * x + y * y))).coerceIn(0f, 1f)
        }
        val w = 160
        val h = 160
        val px = IntArray(w * h) { gray(150) }
        val cfg = RelightData(ambientLevel = 0.5f, lights = listOf(keyLight(x = 0.1f, y = 0.4f)))
        val a = Relight3DRenderer.relightPixels(px, w, h, dome(50), 50, 50, cfg, 0L)
        val b = Relight3DRenderer.relightPixels(px, w, h, dome(80), 80, 80, cfg, 0L)
        var maxDiff = 0
        for (y in h / 4 until 3 * h / 4) for (x in w / 4 until 3 * w / 4) {
            maxDiff = max(maxDiff, abs(red(a[y * w + x]) - red(b[y * w + x])))
        }
        assertTrue(maxDiff <= 12, "shading changed by $maxDiff levels between grid sizes")
    }

    // ---------------------------------------------------------------- normalization

    @Test
    fun robustRangeSamplesEveryColumn() {
        // 1024 x 256: the old stride (n / 4096 = 64) divided the width, so 1 sample in 16 came from column 0 and a
        // single odd column (0.1% of the picture) decided the range.
        val w = 1024
        val h = 256
        val raw = FloatArray(w * h) { i -> if (i % w == 0) 100f else (i % w).toFloat() / w }
        val range = Relight3DRenderer.robustDepthRange(raw, w, h)
        assertTrue(range.hi < 2f, "range hi ${range.hi} was dominated by one column")
        assertTrue(range.hi > 0.9f)
        assertTrue(range.lo < 0.1f)
    }

    @Test
    fun normalizeDepthMapsRangeToUnitInterval() {
        val raw = floatArrayOf(-1f, 0f, 1f, 2f, 3f, Float.NaN, Float.POSITIVE_INFINITY, 4f)
        val out = Relight3DRenderer.normalizeDepth(raw, 8, 1, Relight3DRenderer.DepthRange(0f, 2f))
        assertContentEquals(floatArrayOf(0f, 0f, 0.5f, 1f, 1f, 0f, 0f, 1f), out)
    }
}
