package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightNearField
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.VirtualLight3D
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Near field of the particle lights ([RelightNearField]): a small glowing body close to the scene that lights what is
 * right next to it and falls off quickly, with the relief eased by the same falloff; and every Luz 3D light without a
 * near field rendering exactly as before.
 */
class RelightNearFieldTest {

    private val w = 401
    private val h = 301
    private val aspect = w.toFloat() / h

    private fun gray(v: Int): Int = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private fun red(c: Int) = (c ushr 16) and 0xFF

    private fun nearLight(
        x: Float = 0.5f,
        y: Float = 0.5f,
        core: Float = 0.05f,
        anchorX: Float = x,
        anchorY: Float = y,
        radius: Float = 0.8f,
        intensity: Float = 1.5f,
        zone: RelightTargetZone = RelightTargetZone.FULL_SCENE,
        id: String = "near"
    ) = VirtualLight3D(
        id = id, type = RelightLightType.POINT_3D, targetZone = zone, colorArgb = 0xFFFFFFFFL, x = x, y = y, z = 0.5f,
        intensity = intensity, radius = radius, softness = 0.55f,
        nearField = RelightNearField(coreRadius = core, height = core * 0.6f, anchorX = anchorX, anchorY = anchorY)
    )

    private fun render(
        lights: List<VirtualLight3D>,
        src: IntArray = IntArray(w * h) { gray(90) },
        field: RelightDepthField = Relight3DRenderer.flatDepthField(w, h),
        lightsOnly: Boolean = true
    ): IntArray = Relight3DRenderer.relightPixels(
        src, w, h, FloatArray(0), 0, 0, RelightData(portraitBlur = 0f, lights = lights), 0L, preparedField = field, lightsOnly = lightsOnly
    )

    /** Pixel at image-height offsets ([dx], [dy]) from (u, v) = ([u], [v]). */
    private fun at(px: IntArray, u: Float, v: Float, dx: Float = 0f, dy: Float = 0f): Int {
        val x = ((u + dx / aspect) * (w - 1)).roundToInt().coerceIn(0, w - 1)
        val y = ((v + dy) * (h - 1)).roundToInt().coerceIn(0, h - 1)
        return px[y * w + x]
    }

    private fun added(lit: IntArray, u: Float, v: Float, dx: Float, dy: Float = 0f): Int =
        red(at(lit, u, v, dx, dy)) - 90

    @Test
    fun luz3dLightsRenderExactlyAsBefore() {
        val now = RelightGoldenScenes.renders()
        assertEquals(GOLDEN.size, now.size, "number of golden renders")
        val mismatches = now.filter { (name, hash) -> GOLDEN[name] != hash }.map { it.first }
        assertTrue(mismatches.isEmpty(), "Luz 3D renders that changed: $mismatches")
        assertNull(VirtualLight3D().nearField, "a Luz 3D light has no near field")
    }

    @Test
    fun nearFieldLightFallsOffQuicklyFromItsBody() {
        val lit = render(listOf(nearLight()))
        val gains = listOf(0f, 0.05f, 0.1f, 0.2f, 0.4f, 0.6f).map { added(lit, 0.5f, 0.5f, it) }
        assertTrue(gains[0] > 60, "strong right under the light: $gains")
        for (k in 1 until gains.size) assertTrue(gains[k] <= gains[k - 1], "falls with the distance: $gains")
        assertTrue(gains[3] * 8 < gains[0], "four body radii away it is already faint: $gains")
        assertTrue(gains[4] <= 1, "at half the radius almost nothing: $gains")
        // Nothing at all beyond the radius (the light ends there; its light bounds stop there too).
        for (y in 0 until h) for (x in 0 until w) {
            val du = (x / (w - 1f) - 0.5f) * aspect
            val dv = y / (h - 1f) - 0.5f
            if (du * du + dv * dv >= 0.64f * 1.0001f) assertEquals(gray(90), lit[y * w + x], "beyond the radius at ($x, $y)")
        }
        // The studio falloff of the same light without the near field spreads far wider.
        val studio = render(listOf(nearLight().copy(nearField = null)))
        assertTrue(added(studio, 0.5f, 0.5f, 0.4f) > 10 * max(1, gains[4]), "a Luz 3D light still reaches far")
    }

    @Test
    fun nearFieldBodyRunsFromItsAnchorToTheLight() {
        // A flame: from its root at v = 0.62 up to the light at v = 0.32.
        val lit = render(listOf(nearLight(x = 0.5f, y = 0.32f, anchorX = 0.5f, anchorY = 0.62f)))
        val besideTop = added(lit, 0.5f, 0.32f, 0.08f)
        val besideMiddle = added(lit, 0.5f, 0.47f, 0.08f)
        val besideRoot = added(lit, 0.5f, 0.62f, 0.08f)
        assertTrue(besideTop > 10, "lit beside the body: $besideTop")
        assertTrue(abs(besideTop - besideMiddle) <= 1 && abs(besideTop - besideRoot) <= 1, "$besideTop $besideMiddle $besideRoot")
        // Past either end the light falls off the same way.
        assertTrue(abs(added(lit, 0.5f, 0.62f, 0f, 0.1f) - added(lit, 0.5f, 0.32f, 0f, -0.1f)) <= 1, "symmetric ends")
        // A round body at the light position barely reaches the root.
        val round = render(listOf(nearLight(x = 0.5f, y = 0.32f)))
        assertTrue(added(round, 0.5f, 0.62f, 0.08f) * 3 < besideRoot, "the root is lit by the body, not by the light position")
    }

    @Test
    fun nearFieldCullingAndBandsMatchAFullRender() {
        val img = RelightGoldenScenes.image(w, h)
        val depth = RelightGoldenScenes.depth()
        val field = Relight3DRenderer.prepareDepthField(depth, 19, 13, img, w, h, 1.2f)
        val lights = listOf(
            nearLight(x = 0.3f, y = 0.35f, anchorX = 0.32f, anchorY = 0.6f, radius = 0.3f, id = "a"),
            nearLight(x = 1.05f, y = 0.5f, core = 0.08f, radius = 0.25f, zone = RelightTargetZone.FOREGROUND, id = "b"),
            nearLight(x = 0.7f, y = -0.02f, anchorX = 0.75f, anchorY = 0.2f, core = 0.02f, radius = 0.12f, zone = RelightTargetZone.BACKGROUND, id = "c"),
            RelightGoldenScenes.configs().getValue("alltypes5").lights[2]
        )
        val cfg = RelightData(portraitBlur = 0.4f, lights = lights)
        for (lightsOnly in listOf(false, true)) {
            val culled = IntArray(w * h)
            val full = IntArray(w * h)
            Relight3DRenderer.relightRowsIntoImpl(culled, img, w, h, field, cfg, 0L, lightsOnly, 0, h, true)
            Relight3DRenderer.relightRowsIntoImpl(full, img, w, h, field, cfg, 0L, lightsOnly, 0, h, false)
            assertContentEquals(full, culled, "culling changes nothing (lightsOnly=$lightsOnly)")
            val bands = IntArray(w * h)
            val cuts = intArrayOf(0, 37, 38, 150, 299, h)
            for (k in 0 until cuts.size - 1) Relight3DRenderer.relightRowsInto(bands, img, w, h, field, cfg, 0L, lightsOnly, cuts[k], cuts[k + 1])
            assertContentEquals(full, bands, "bands = full frame (lightsOnly=$lightsOnly)")
        }
    }

    @Test
    fun reliefIsEasedWithTheSameFalloff() {
        // A strongly embossed wall: vertical stripes whose normals lean left and right in turn, and the same wall flat.
        val fw = 200
        val fh = 150
        val normals = FloatArray(fw * fh * 3)
        for (i in 0 until fw * fh) {
            normals[i * 3] = if ((i % fw / 4) % 2 == 0) 0.6f else -0.6f
            normals[i * 3 + 2] = 0.8f
        }
        val embossed = RelightDepthField(fw, fh, FloatArray(fw * fh) { 0.5f }, normals)
        val flat = RelightDepthField(fw, fh, FloatArray(fw * fh) { 0.5f }, FloatArray(fw * fh * 3) { if (it % 3 == 2) 1f else 0f })
        val light = nearLight(core = 0.06f, intensity = 2.5f, radius = 1.2f)

        /** Mean and largest |relief - flat| (red levels) in a small window [dx] image heights right of the light. */
        fun reliefEffect(a: IntArray, b: IntArray, dx: Float): Pair<Float, Int> {
            val cx = ((0.5f + dx / aspect) * (w - 1)).roundToInt()
            val cy = (0.5f * (h - 1)).roundToInt()
            var sum = 0
            var most = 0
            var n = 0
            for (x in cx - 8..cx + 8) for (y in cy - 3..cy + 3) {
                val d = abs(red(a[y * w + x]) - red(b[y * w + x]))
                sum += d
                most = max(most, d)
                n++
            }
            return sum.toFloat() / n to most
        }
        val nearEmbossed = render(listOf(light), field = embossed)
        val nearFlat = render(listOf(light), field = flat)
        val (close, _) = reliefEffect(nearEmbossed, nearFlat, 0.05f)
        val (_, far) = reliefEffect(nearEmbossed, nearFlat, 0.35f)
        assertTrue(close > 8f, "the relief is lit in 3D next to the light: $close")
        assertTrue(far <= 1, "a far wall is not embossed: $far")
        assertTrue(added(nearFlat, 0.5f, 0.5f, 0.35f) >= 1, "while the light still reaches it")
        // A Luz 3D light of the same strength keeps the full relief there.
        val studio = light.copy(nearField = null)
        val (studioFar, _) = reliefEffect(render(listOf(studio), field = embossed), render(listOf(studio), field = flat), 0.35f)
        assertTrue(studioFar > 5f, "a Luz 3D light still shows the relief far away: $studioFar")
    }

    @Test
    fun nearFieldLightSitsOnTheClosestSurfaceUnderIt() {
        // A subject (depth 0.9) on the left half, a far wall (0.1) on the right half.
        val fw = 200
        val fh = 150
        val depth = FloatArray(fw * fh) { i -> if (i % fw < fw / 2) 0.9f else 0.1f }
        val normals = FloatArray(fw * fh * 3) { if (it % 3 == 2) 1f else 0f }
        val field = RelightDepthField(fw, fh, depth, normals)
        // On the subject, next to its edge: the subject is lit, the wall just behind the edge much less.
        val onSubject = render(listOf(nearLight(x = 0.46f, core = 0.05f)), field = field)
        val subject = added(onSubject, 0.46f, 0.5f, -0.06f)
        val wallBehind = added(onSubject, 0.46f, 0.5f, 0.06f)
        assertTrue(subject > 15 && wallBehind * 4 < subject, "subject $subject, wall behind $wallBehind")
        // Over the wall, far from the subject: the wall next to it is lit as strongly.
        val onWall = render(listOf(nearLight(x = 0.8f, core = 0.05f)), field = field)
        assertTrue(abs(added(onWall, 0.8f, 0.5f, 0.06f) - subject) <= 2, "a light on the wall lights the wall")
        // The soft edge of a subject in a depth map (0.9 falling to 0.7 before the wall) is the same surface: lit as
        // strongly as the subject at the same distance from the light.
        val soft = FloatArray(fw * fh) { i ->
            val x = i % fw
            when {
                x < fw * 2 / 5 -> 0.9f
                x < fw / 2 -> 0.7f
                else -> 0.1f
            }
        }
        val softEdge = render(listOf(nearLight(x = 0.4f, core = 0.05f)), field = RelightDepthField(fw, fh, soft, normals))
        val inside = added(softEdge, 0.4f, 0.5f, -0.06f)
        val edge = added(softEdge, 0.4f, 0.5f, 0.06f)
        assertTrue(inside > 15 && abs(inside - edge) <= 2, "subject $inside, its soft edge $edge")
    }

    @Test
    fun nearFieldSubjectStartsAtTheSurfaceTheLightSitsOn() {
        // A far background (0.1); a thin finger around u = 0.3 whose depth (0.40) is a little behind the render's depth
        // split (0.46), as thin parts of a subject often are in a depth map; a person (0.85) from u = 0.8 on.
        val fw = 200
        val fh = 150
        val depth = FloatArray(fw * fh) { i ->
            val u = (i % fw + 0.5f) / fw
            when {
                u in 0.27f..0.33f -> 0.40f
                u >= 0.8f -> 0.85f
                else -> 0.1f
            }
        }
        val normals = FloatArray(fw * fh * 3) { if (it % 3 == 2) 1f else 0f }
        val field = RelightDepthField(fw, fh, depth, normals)
        // A flame on the finger: its subject light lights the finger as fully as a light for the whole scene does, and
        // not the background right next to it.
        val onFinger = render(listOf(nearLight(x = 0.3f, y = 0.4f, anchorY = 0.5f, zone = RelightTargetZone.FOREGROUND)), field = field)
        val wholeScene = render(listOf(nearLight(x = 0.3f, y = 0.4f, anchorY = 0.5f)), field = field)
        val finger = added(onFinger, 0.3f, 0.55f, 0f)
        val fingerWhole = added(wholeScene, 0.3f, 0.55f, 0f)
        assertTrue(fingerWhole > 15 && finger * 10 >= fingerWhole * 9, "finger: subject light $finger, whole scene $fingerWhole")
        assertEquals(0, added(onFinger, 0.3f, 0.55f, 0.08f), "the background next to the finger")
        // An effect floating over the far background next to the person: the person takes the subject light, the
        // background as close to the effect none of it.
        val floating = render(listOf(nearLight(x = 0.74f, zone = RelightTargetZone.FOREGROUND)), field = field)
        val du = 0.07f * aspect
        val person = added(floating, 0.74f, 0.5f, du)
        assertTrue(person > 10, "the person next to the effect: $person")
        assertEquals(0, added(floating, 0.74f, 0.5f, -du), "the far background next to the effect")
    }

    @Test
    fun nearFieldStrengthScalesTheBodyAfterTheIntensityLimit() {
        val base = nearLight(intensity = 0.6f)
        val nf = requireNotNull(base.nearField)
        // The default strength renders exactly like a body without one.
        assertContentEquals(render(listOf(base)), render(listOf(base.copy(nearField = nf.copy(strength = 1f)))))
        // Twice the strength: twice the light right next to the body (within rounding and the tone map's shoulder).
        val single = render(listOf(base))
        val double = render(listOf(base.copy(nearField = nf.copy(strength = 2f))))
        for (dx in listOf(0.05f, 0.1f, 0.2f)) {
            val a = added(single, 0.5f, 0.5f, dx)
            val b = added(double, 0.5f, 0.5f, dx)
            assertTrue(a > 0 && b >= 2 * a - 2 && b <= 2 * a + 2, "at $dx: $a vs $b")
        }
        // It comes after the renderer's intensity limit (2.5): a strong body is not capped with the light.
        val capped = render(listOf(nearLight(intensity = 2.5f)))
        val stronger = render(listOf(nearLight(intensity = 2.5f).let { it.copy(nearField = requireNotNull(it.nearField).copy(strength = 1.6f)) }))
        assertTrue(added(stronger, 0.5f, 0.5f, 0.2f) > added(capped, 0.5f, 0.5f, 0.2f), "stronger than the intensity limit")
        // Nothing beyond the radius whatever the strength (the corner is 0.83 image heights from the light, the radius
        // 0.8); a broken strength lights like the default.
        val far = render(listOf(base.copy(nearField = nf.copy(strength = 8f))))
        assertEquals(gray(90), far[0], "beyond the radius")
        assertContentEquals(single, render(listOf(base.copy(nearField = nf.copy(strength = Float.NaN)))))
    }

    @Test
    fun surfacesFarBehindTheLightGetLessOfItWithALargerBehindScale() {
        // A subject (depth 0.9) on the left half, a far wall (0.1) on the right half; the light on the subject's edge.
        val fw = 200
        val fh = 150
        val depth = FloatArray(fw * fh) { i -> if (i % fw < fw / 2) 0.9f else 0.1f }
        val normals = FloatArray(fw * fh * 3) { if (it % 3 == 2) 1f else 0f }
        val field = RelightDepthField(fw, fh, depth, normals)
        val light = nearLight(x = 0.46f, core = 0.05f, intensity = 2.5f)
        val nf = requireNotNull(light.nearField)
        val studio = render(listOf(light), field = field)
        // The default is the studio lights' scale, exactly.
        assertContentEquals(studio, render(listOf(light.copy(nearField = nf.copy(behindScale = 0.5f))), field = field))
        val far = render(listOf(light.copy(nearField = nf.copy(behindScale = 1.5f))), field = field)
        // The subject the light sits on is lit the same; the wall far behind it gets (almost) nothing.
        assertEquals(added(studio, 0.46f, 0.5f, -0.06f), added(far, 0.46f, 0.5f, -0.06f), "the subject")
        val wallStudio = added(studio, 0.46f, 0.5f, 0.06f)
        val wallFar = added(far, 0.46f, 0.5f, 0.06f)
        assertTrue(wallStudio > 0 && wallFar * 3 <= wallStudio, "the wall behind: $wallStudio vs $wallFar")
        // On a flat surface nothing lies behind: the scale changes nothing.
        assertContentEquals(render(listOf(light)), render(listOf(light.copy(nearField = nf.copy(behindScale = 1.5f)))))
    }

    @Test
    fun nearFieldIsPartOfThePreviewKey() {
        val plain = RelightData(lights = listOf(nearLight().copy(nearField = null)))
        val near = RelightData(lights = listOf(nearLight()))
        val moved = RelightData(lights = listOf(nearLight(anchorY = 0.7f)))
        assertTrue(plain.visualSignature(0L) != near.visualSignature(0L), "the near field is part of the preview key")
        assertTrue(near.visualSignature(0L) != moved.visualSignature(0L), "so is its anchor")
        val nf = requireNotNull(nearLight().nearField)
        val stronger = RelightData(lights = listOf(nearLight().copy(nearField = nf.copy(strength = 2f))))
        val behind = RelightData(lights = listOf(nearLight().copy(nearField = nf.copy(behindScale = 1.5f))))
        assertTrue(near.visualSignature(0L) != stronger.visualSignature(0L), "so is its strength")
        assertTrue(near.visualSignature(0L) != behind.visualSignature(0L), "and how far what lies behind is")
    }

    private companion object {
        /** [RelightGoldenScenes.renders] of the renderer before particle lights got their near field. */
        val GOLDEN: Map<String, Long> = mapOf(
        "preset_STUDIO_FACE_t0_depth_lofalse" to -7832398773316056559L,
        "preset_STUDIO_FACE_t0_flat_lofalse" to -8735017569584557091L,
        "preset_STUDIO_FACE_t0_depth_lotrue" to 4885144798755833834L,
        "preset_STUDIO_FACE_t0_flat_lotrue" to -4239358963153466376L,
        "preset_STUDIO_FACE_t0_onthefly" to -7832398773316056559L,
        "preset_STUDIO_FACE_t0_bands" to -7832398773316056559L,
        "preset_STUDIO_FACE_t0_signature" to 1851473850L,
        "preset_STUDIO_FACE_t450_depth_lofalse" to -7832398773316056559L,
        "preset_STUDIO_FACE_t450_flat_lofalse" to -8735017569584557091L,
        "preset_STUDIO_FACE_t450_depth_lotrue" to 4885144798755833834L,
        "preset_STUDIO_FACE_t450_flat_lotrue" to -4239358963153466376L,
        "preset_STUDIO_FACE_t450_onthefly" to -7832398773316056559L,
        "preset_STUDIO_FACE_t450_bands" to -7832398773316056559L,
        "preset_STUDIO_FACE_t450_signature" to 1851473850L,
        "preset_CYBERPUNK_NEON_t0_depth_lofalse" to -7657173593736990531L,
        "preset_CYBERPUNK_NEON_t0_flat_lofalse" to -3485182656610183242L,
        "preset_CYBERPUNK_NEON_t0_depth_lotrue" to -229549260945911602L,
        "preset_CYBERPUNK_NEON_t0_flat_lotrue" to -6186413118671918836L,
        "preset_CYBERPUNK_NEON_t0_onthefly" to -2972487727861782307L,
        "preset_CYBERPUNK_NEON_t0_bands" to -7657173593736990531L,
        "preset_CYBERPUNK_NEON_t0_signature" to 1550416018L,
        "preset_CYBERPUNK_NEON_t450_depth_lofalse" to -7657173593736990531L,
        "preset_CYBERPUNK_NEON_t450_flat_lofalse" to -3485182656610183242L,
        "preset_CYBERPUNK_NEON_t450_depth_lotrue" to -229549260945911602L,
        "preset_CYBERPUNK_NEON_t450_flat_lotrue" to -6186413118671918836L,
        "preset_CYBERPUNK_NEON_t450_onthefly" to -2972487727861782307L,
        "preset_CYBERPUNK_NEON_t450_bands" to -7657173593736990531L,
        "preset_CYBERPUNK_NEON_t450_signature" to 1550416018L,
        "preset_GOLDEN_HOUR_t0_depth_lofalse" to -2747365676336107203L,
        "preset_GOLDEN_HOUR_t0_flat_lofalse" to 817153571081601048L,
        "preset_GOLDEN_HOUR_t0_depth_lotrue" to 4345379284421485651L,
        "preset_GOLDEN_HOUR_t0_flat_lotrue" to 4330018372118667251L,
        "preset_GOLDEN_HOUR_t0_onthefly" to -1246329574704787531L,
        "preset_GOLDEN_HOUR_t0_bands" to -2747365676336107203L,
        "preset_GOLDEN_HOUR_t0_signature" to -1543203426L,
        "preset_GOLDEN_HOUR_t450_depth_lofalse" to -2747365676336107203L,
        "preset_GOLDEN_HOUR_t450_flat_lofalse" to 817153571081601048L,
        "preset_GOLDEN_HOUR_t450_depth_lotrue" to 4345379284421485651L,
        "preset_GOLDEN_HOUR_t450_flat_lotrue" to 4330018372118667251L,
        "preset_GOLDEN_HOUR_t450_onthefly" to -1246329574704787531L,
        "preset_GOLDEN_HOUR_t450_bands" to -2747365676336107203L,
        "preset_GOLDEN_HOUR_t450_signature" to -1543203426L,
        "preset_DRAMATIC_CINEMA_t0_depth_lofalse" to 7250931349177315643L,
        "preset_DRAMATIC_CINEMA_t0_flat_lofalse" to 2866170198462134234L,
        "preset_DRAMATIC_CINEMA_t0_depth_lotrue" to 2607260946108831211L,
        "preset_DRAMATIC_CINEMA_t0_flat_lotrue" to 3009810240453845937L,
        "preset_DRAMATIC_CINEMA_t0_onthefly" to -2032574671351006333L,
        "preset_DRAMATIC_CINEMA_t0_bands" to 7250931349177315643L,
        "preset_DRAMATIC_CINEMA_t0_signature" to -154532983L,
        "preset_DRAMATIC_CINEMA_t450_depth_lofalse" to 7250931349177315643L,
        "preset_DRAMATIC_CINEMA_t450_flat_lofalse" to 2866170198462134234L,
        "preset_DRAMATIC_CINEMA_t450_depth_lotrue" to 2607260946108831211L,
        "preset_DRAMATIC_CINEMA_t450_flat_lotrue" to 3009810240453845937L,
        "preset_DRAMATIC_CINEMA_t450_onthefly" to -2032574671351006333L,
        "preset_DRAMATIC_CINEMA_t450_bands" to 7250931349177315643L,
        "preset_DRAMATIC_CINEMA_t450_signature" to -154532983L,
        "preset_BACKLIGHT_HALO_t0_depth_lofalse" to -2781619871314085304L,
        "preset_BACKLIGHT_HALO_t0_flat_lofalse" to -7812430844802085439L,
        "preset_BACKLIGHT_HALO_t0_depth_lotrue" to 8001782821355026791L,
        "preset_BACKLIGHT_HALO_t0_flat_lotrue" to 6565231282397689225L,
        "preset_BACKLIGHT_HALO_t0_onthefly" to -4806714752508850553L,
        "preset_BACKLIGHT_HALO_t0_bands" to -2781619871314085304L,
        "preset_BACKLIGHT_HALO_t0_signature" to 1187907292L,
        "preset_BACKLIGHT_HALO_t450_depth_lofalse" to -2781619871314085304L,
        "preset_BACKLIGHT_HALO_t450_flat_lofalse" to -7812430844802085439L,
        "preset_BACKLIGHT_HALO_t450_depth_lotrue" to 8001782821355026791L,
        "preset_BACKLIGHT_HALO_t450_flat_lotrue" to 6565231282397689225L,
        "preset_BACKLIGHT_HALO_t450_onthefly" to -4806714752508850553L,
        "preset_BACKLIGHT_HALO_t450_bands" to -2781619871314085304L,
        "preset_BACKLIGHT_HALO_t450_signature" to 1187907292L,
        "preset_LOW_LIGHT_FIX_t0_depth_lofalse" to 4298671292045617329L,
        "preset_LOW_LIGHT_FIX_t0_flat_lofalse" to -4783964007724997131L,
        "preset_LOW_LIGHT_FIX_t0_depth_lotrue" to -6777386295843458048L,
        "preset_LOW_LIGHT_FIX_t0_flat_lotrue" to -2919269222202322671L,
        "preset_LOW_LIGHT_FIX_t0_onthefly" to 173554815743644980L,
        "preset_LOW_LIGHT_FIX_t0_bands" to 4298671292045617329L,
        "preset_LOW_LIGHT_FIX_t0_signature" to -63028651L,
        "preset_LOW_LIGHT_FIX_t450_depth_lofalse" to 4298671292045617329L,
        "preset_LOW_LIGHT_FIX_t450_flat_lofalse" to -4783964007724997131L,
        "preset_LOW_LIGHT_FIX_t450_depth_lotrue" to -6777386295843458048L,
        "preset_LOW_LIGHT_FIX_t450_flat_lotrue" to -2919269222202322671L,
        "preset_LOW_LIGHT_FIX_t450_onthefly" to 173554815743644980L,
        "preset_LOW_LIGHT_FIX_t450_bands" to 4298671292045617329L,
        "preset_LOW_LIGHT_FIX_t450_signature" to -63028651L,
        "alltypes8_t0_depth_lofalse" to -8716489128344497108L,
        "alltypes8_t0_flat_lofalse" to 5627791093662051532L,
        "alltypes8_t0_depth_lotrue" to -6222652061712767093L,
        "alltypes8_t0_flat_lotrue" to 962236698363779876L,
        "alltypes8_t0_onthefly" to -8716489128344497108L,
        "alltypes8_t0_bands" to -8716489128344497108L,
        "alltypes8_t0_signature" to 515335812L,
        "alltypes8_t450_depth_lofalse" to -8716489128344497108L,
        "alltypes8_t450_flat_lofalse" to 5627791093662051532L,
        "alltypes8_t450_depth_lotrue" to -6222652061712767093L,
        "alltypes8_t450_flat_lotrue" to 962236698363779876L,
        "alltypes8_t450_onthefly" to -8716489128344497108L,
        "alltypes8_t450_bands" to -8716489128344497108L,
        "alltypes8_t450_signature" to 515335812L,
        "alltypes5_t0_depth_lofalse" to 143556308151288868L,
        "alltypes5_t0_flat_lofalse" to 211233834053957497L,
        "alltypes5_t0_depth_lotrue" to 4468095303024726439L,
        "alltypes5_t0_flat_lotrue" to -5237595546120485519L,
        "alltypes5_t0_onthefly" to 2463905068034039569L,
        "alltypes5_t0_bands" to 143556308151288868L,
        "alltypes5_t0_signature" to -1856427213L,
        "alltypes5_t450_depth_lofalse" to 143556308151288868L,
        "alltypes5_t450_flat_lofalse" to 211233834053957497L,
        "alltypes5_t450_depth_lotrue" to 4468095303024726439L,
        "alltypes5_t450_flat_lotrue" to -5237595546120485519L,
        "alltypes5_t450_onthefly" to 2463905068034039569L,
        "alltypes5_t450_bands" to 143556308151288868L,
        "alltypes5_t450_signature" to -1856427213L,
        "only_POINT_3D_t0_depth_lofalse" to 2076865954178985292L,
        "only_POINT_3D_t0_flat_lofalse" to -2585955120019255550L,
        "only_POINT_3D_t0_depth_lotrue" to 164444242493433892L,
        "only_POINT_3D_t0_flat_lotrue" to 8808173911015708679L,
        "only_POINT_3D_t0_onthefly" to 2076865954178985292L,
        "only_POINT_3D_t0_bands" to 2076865954178985292L,
        "only_POINT_3D_t0_signature" to 2006953280L,
        "only_POINT_3D_t450_depth_lofalse" to 2076865954178985292L,
        "only_POINT_3D_t450_flat_lofalse" to -2585955120019255550L,
        "only_POINT_3D_t450_depth_lotrue" to 164444242493433892L,
        "only_POINT_3D_t450_flat_lotrue" to 8808173911015708679L,
        "only_POINT_3D_t450_onthefly" to 2076865954178985292L,
        "only_POINT_3D_t450_bands" to 2076865954178985292L,
        "only_POINT_3D_t450_signature" to 2006953280L,
        "only_SPOTLIGHT_t0_depth_lofalse" to 5619612120249494254L,
        "only_SPOTLIGHT_t0_flat_lofalse" to 5302587114068657811L,
        "only_SPOTLIGHT_t0_depth_lotrue" to -7977752597532818167L,
        "only_SPOTLIGHT_t0_flat_lotrue" to -7229108327688625263L,
        "only_SPOTLIGHT_t0_onthefly" to 5619612120249494254L,
        "only_SPOTLIGHT_t0_bands" to 5619612120249494254L,
        "only_SPOTLIGHT_t0_signature" to 199498817L,
        "only_SPOTLIGHT_t450_depth_lofalse" to 5619612120249494254L,
        "only_SPOTLIGHT_t450_flat_lofalse" to 5302587114068657811L,
        "only_SPOTLIGHT_t450_depth_lotrue" to -7977752597532818167L,
        "only_SPOTLIGHT_t450_flat_lotrue" to -7229108327688625263L,
        "only_SPOTLIGHT_t450_onthefly" to 5619612120249494254L,
        "only_SPOTLIGHT_t450_bands" to 5619612120249494254L,
        "only_SPOTLIGHT_t450_signature" to 199498817L,
        "only_DIRECTIONAL_t0_depth_lofalse" to -1879318225412744988L,
        "only_DIRECTIONAL_t0_flat_lofalse" to -74426584616694656L,
        "only_DIRECTIONAL_t0_depth_lotrue" to 8710314942647361617L,
        "only_DIRECTIONAL_t0_flat_lotrue" to 3121918797385185195L,
        "only_DIRECTIONAL_t0_onthefly" to -1879318225412744988L,
        "only_DIRECTIONAL_t0_bands" to -1879318225412744988L,
        "only_DIRECTIONAL_t0_signature" to -1607955646L,
        "only_DIRECTIONAL_t450_depth_lofalse" to -1879318225412744988L,
        "only_DIRECTIONAL_t450_flat_lofalse" to -74426584616694656L,
        "only_DIRECTIONAL_t450_depth_lotrue" to 8710314942647361617L,
        "only_DIRECTIONAL_t450_flat_lotrue" to 3121918797385185195L,
        "only_DIRECTIONAL_t450_onthefly" to -1879318225412744988L,
        "only_DIRECTIONAL_t450_bands" to -1879318225412744988L,
        "only_DIRECTIONAL_t450_signature" to -1607955646L,
        "only_RIM_t0_depth_lofalse" to 6195868379402416811L,
        "only_RIM_t0_flat_lofalse" to 7038221785392162771L,
        "only_RIM_t0_depth_lotrue" to 1377598515129742113L,
        "only_RIM_t0_flat_lotrue" to -7689216311573550258L,
        "only_RIM_t0_onthefly" to 6195868379402416811L,
        "only_RIM_t0_bands" to 6195868379402416811L,
        "only_RIM_t0_signature" to 879557187L,
        "only_RIM_t450_depth_lofalse" to 6195868379402416811L,
        "only_RIM_t450_flat_lofalse" to 7038221785392162771L,
        "only_RIM_t450_depth_lotrue" to 1377598515129742113L,
        "only_RIM_t450_flat_lotrue" to -7689216311573550258L,
        "only_RIM_t450_onthefly" to 6195868379402416811L,
        "only_RIM_t450_bands" to 6195868379402416811L,
        "only_RIM_t450_signature" to 879557187L,
        "edge_and_keys_t0_depth_lofalse" to -5876305515809283137L,
        "edge_and_keys_t0_flat_lofalse" to -8791161501467711949L,
        "edge_and_keys_t0_depth_lotrue" to 8270650069830671117L,
        "edge_and_keys_t0_flat_lotrue" to 5908385570205977279L,
        "edge_and_keys_t0_onthefly" to -5876305515809283137L,
        "edge_and_keys_t0_bands" to -5876305515809283137L,
        "edge_and_keys_t0_signature" to -244019407L,
        "edge_and_keys_t450_depth_lofalse" to -5256837053369301459L,
        "edge_and_keys_t450_flat_lofalse" to -340814926559787463L,
        "edge_and_keys_t450_depth_lotrue" to 1910429167970826324L,
        "edge_and_keys_t450_flat_lotrue" to 7527614024715318094L,
        "edge_and_keys_t450_onthefly" to -5256837053369301459L,
        "edge_and_keys_t450_bands" to -5256837053369301459L,
        "edge_and_keys_t450_signature" to 1511526713L
        )
    }
}
