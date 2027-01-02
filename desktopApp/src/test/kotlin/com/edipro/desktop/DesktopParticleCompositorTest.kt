package com.edipro.desktop

import com.edipro.desktop.media.DesktopParticleCompositor
import com.edipro.desktop.media.DesktopRelightDepth
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.media.RenderedLayerPlacement
import com.edipro.videoeditor.ai.ParticleSystem
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.TransformKeyframe
import com.edipro.videoeditor.model.VirtualLight3D
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Particle emitters in the desktop compositor: the particle layer itself (deterministic, follows its pose and its
 * track, opacity and blend mode), the light it casts on the layers below it (main clip and photo overlays, flat or
 * with an analysed depth), the reduced-resolution light for large photos, and the preview placement snapshot.
 */
class DesktopParticleCompositorTest {

    companion object {
        private val dir: File = createTempDirectory("edipro-particle-compositor").toFile()

        @JvmStatic
        @AfterClass
        fun cleanup() {
            dir.deleteRecursively()
        }

        private val L = AspectRatioPreset.LANDSCAPE_16_9
        private val P = AspectRatioPreset.PORTRAIT_9_16
        private const val LONG_EDGE = 480
    }

    private val engine = DesktopVideoExportEngine()

    private fun flatSource(w: Int, h: Int, grey: Int, name: String): File {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(grey, grey, grey)
        g.fillRect(0, 0, w, h)
        g.dispose()
        val f = File(dir, "$name.png")
        ImageIO.write(img, "png", f)
        return f
    }

    private fun mainClip(file: File, transform: ClipTransformData = ClipTransformData(), relight: RelightData? = null) = MainClip(
        id = "main", uriString = file.absolutePath, displayName = "main", kind = MediaKind.IMAGE,
        sourceDurationMs = 4000L, trimEndMs = 4000L, transform = transform, relight = relight
    )

    private fun emitter(
        config: ParticleEmitterConfig,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        opacity: Float = 1f,
        blend: BlendModeType = BlendModeType.NORMAL,
        fadeInMs: Long = 0L
    ) = OverlayItem(
        id = "fx", type = OverlayType.PARTICLES, displayName = "Partículas", startMs = 0L, sourceDurationMs = 4000L,
        trimEndMs = 4000L, offsetX = offsetX, offsetY = offsetY, opacity = opacity, blendMode = blend,
        videoFadeInMs = fadeInMs, particles = config
    )

    private fun project(
        clip: MainClip,
        vararg overlays: OverlayItem,
        aspect: AspectRatioPreset = L,
        background: CanvasBackgroundConfig = CanvasBackgroundConfig()
    ) = ProjectState(
        aspectRatio = aspect,
        mainClips = listOf(clip),
        canvasBackground = background,
        overlayTracks = overlays.mapIndexed { i, o -> OverlayTrack(id = "t$i", name = "t$i", items = listOf(o)) }
    )

    private fun pixels(img: BufferedImage): IntArray = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)

    private fun channel(c: Int, shift: Int): Int = (c ushr shift) and 0xFF

    /** Weighted centroid and total weight of what [with] adds over [without] (sum of the channel differences). */
    private fun layerCentroid(with: IntArray, without: IntArray, w: Int): Triple<Double, Double, Double> {
        var sw = 0.0
        var sx = 0.0
        var sy = 0.0
        for (i in with.indices) {
            val a = with[i]
            val b = without[i]
            val d = (abs(channel(a, 16) - channel(b, 16)) + abs(channel(a, 8) - channel(b, 8)) + abs(channel(a, 0) - channel(b, 0))).toDouble()
            if (d > 0.0) {
                sw += d
                sx += (i % w + 0.5) * d
                sy += (i / w + 0.5) * d
            }
        }
        return Triple(if (sw > 0) sx / sw else Double.NaN, if (sw > 0) sy / sw else Double.NaN, sw)
    }

    /** Mean gain per channel (R, G, B) of [lit] over [base] inside the box [x0, x1) x [y0, y1). */
    private fun meanGain(lit: IntArray, base: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): DoubleArray {
        val out = DoubleArray(3)
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            out[0] += (channel(lit[i], 16) - channel(base[i], 16)).toDouble()
            out[1] += (channel(lit[i], 8) - channel(base[i], 8)).toDouble()
            out[2] += (channel(lit[i], 0) - channel(base[i], 0)).toDouble()
            n++
        }
        for (k in 0..2) out[k] /= max(1, n).toDouble()
        return out
    }

    private fun assertNeverDarker(name: String, lit: IntArray, base: IntArray) {
        for (i in lit.indices) {
            for (shift in intArrayOf(16, 8, 0)) {
                if (channel(lit[i], shift) < channel(base[i], shift)) {
                    fail("$name: pixel $i got darker (${Integer.toHexString(base[i])} -> ${Integer.toHexString(lit[i])})")
                }
            }
        }
    }

    private fun noLight(type: ParticleType): ParticleEmitterConfig {
        val cfg = ParticleEmitterConfig(type = type, seed = 4)
        return cfg.copy(light = cfg.light.copy(enabled = false))
    }

    @Test
    fun particleLayerIsDeterministicAndFollowsTheEmitter() {
        val clip = mainClip(flatSource(640, 360, 40, "layer_bg"))
        val cfg = noLight(ParticleType.ENERGY)
        val t = 1500L
        val base = engine.renderPreviewFrame(project(clip), t, LONG_EDGE)
        val w = base.width
        val h = base.height
        val basePx = pixels(base)

        val left = project(clip, emitter(cfg, offsetX = -0.3f))
        val a1 = pixels(engine.renderPreviewFrame(left, t, LONG_EDGE))
        val a2 = pixels(engine.renderPreviewFrame(left, t, LONG_EDGE))
        assertArrayEquals("two renders of the same frame must be identical", a1, a2)
        val (ax, ay, aw) = layerCentroid(a1, basePx, w)
        val changed = a1.indices.count { a1[it] != basePx[it] }
        assertTrue("the particle layer must draw something ($changed px)", changed > 300)

        val poseA = ParticleTrackResolver.emitterPoseAt(left, left.overlayTracks[0].items[0], cfg, t, w, h, true)
        assertTrue("layer centred on the emitter: ($ax, $ay) vs (${poseA.x}, ${poseA.y})", hypot(ax - poseA.x, ay - poseA.y) < 0.08 * h)

        // The same emitter elsewhere: the same particles, moved with the emitter.
        val right = project(clip, emitter(cfg, offsetX = 0.3f))
        val b = pixels(engine.renderPreviewFrame(right, t, LONG_EDGE))
        val (bx, by, bw) = layerCentroid(b, basePx, w)
        val poseB = ParticleTrackResolver.emitterPoseAt(right, right.overlayTracks[0].items[0], cfg, t, w, h, true)
        assertEquals("moved with the emitter (x)", (poseB.x - poseA.x).toDouble(), bx - ax, 0.5)
        assertEquals("moved with the emitter (y)", 0.0, by - ay, 0.5)
        assertEquals("same particles", 1.0, bw / aw, 0.01)

        // Half opacity draws about half of the layer; a fade that has not started yet draws nothing.
        val half = pixels(engine.renderPreviewFrame(project(clip, emitter(cfg, offsetX = -0.3f, opacity = 0.5f)), t, LONG_EDGE))
        val ratio = layerCentroid(half, basePx, w).third / aw
        assertTrue("half opacity ratio $ratio", ratio in 0.38..0.72)
        val faded = pixels(engine.renderPreviewFrame(project(clip, emitter(cfg, offsetX = -0.3f, fadeInMs = 1000L)), 0L, LONG_EDGE))
        assertArrayEquals("a fade at 0 hides the layer", pixels(engine.renderPreviewFrame(project(clip), 0L, LONG_EDGE)), faded)
    }

    @Test
    fun previewAndExportDrawTheSameParticles() {
        val clip = mainClip(flatSource(640, 360, 70, "export_bg"))
        val st = project(clip, emitter(ParticleEmitterConfig(type = ParticleType.FIRE, seed = 9), offsetX = -0.2f, offsetY = 0.3f))
        val preview = engine.renderPreviewFrame(st, 1200L, LONG_EDGE)
        val canvas = BufferedImage(preview.width, preview.height, BufferedImage.TYPE_INT_ARGB)
        engine.renderCompositeFrame(canvas, st, 1200L, loadImage = { p -> ImageIO.read(File(p)) })
        assertArrayEquals("export frame = preview frame", pixels(preview), pixels(canvas))
    }

    @Test
    fun blendModeOfTheEmitterIsApplied() {
        val clip = mainClip(flatSource(640, 360, 128, "blend_bg"))
        val cfg = noLight(ParticleType.ENERGY)
        val base = pixels(engine.renderPreviewFrame(project(clip), 1500L, LONG_EDGE))
        val normal = pixels(engine.renderPreviewFrame(project(clip, emitter(cfg)), 1500L, LONG_EDGE))
        val screen = pixels(engine.renderPreviewFrame(project(clip, emitter(cfg, blend = BlendModeType.SCREEN)), 1500L, LONG_EDGE))
        val multiply = pixels(engine.renderPreviewFrame(project(clip, emitter(cfg, blend = BlendModeType.MULTIPLY)), 1500L, LONG_EDGE))
        assertFalse("screen differs from normal", screen.contentEquals(normal))
        assertNeverDarker("screen", screen, base)
        assertTrue("screen draws the particles", screen.indices.count { screen[it] != base[it] } > 300)
        for (i in multiply.indices) for (shift in intArrayOf(16, 8, 0)) {
            assertTrue("multiply never brightens (pixel $i)", channel(multiply[i], shift) <= channel(base[i], shift))
        }
        assertTrue("multiply draws the particles", multiply.indices.count { multiply[it] != base[it] } > 300)
    }

    @Test
    fun trackedEmitterFollowsItsTrackThroughFitAndRotation() {
        val src = flatSource(640, 360, 60, "track_bg")
        // A turned photo, FIT with padding, that moves, zooms and rotates between 1.0 s and 1.4 s.
        val clip = mainClip(
            src,
            ClipTransformData(
                rotateQuarterTurns = 1,
                keyframes = listOf(
                    TransformKeyframe(0L, offsetX = 0.05f, offsetY = -0.04f, scale = 1.15f, rotationDeg = 18f),
                    TransformKeyframe(1000L, offsetX = 0.05f, offsetY = -0.04f, scale = 1.15f, rotationDeg = 18f),
                    TransformKeyframe(1400L, offsetX = -0.1f, offsetY = 0.12f, scale = 0.9f, rotationDeg = -25f)
                )
            )
        )
        val background = CanvasBackgroundConfig(fitMode = MainClipFitMode.FIT, fitPaddingFraction = 0.05f)
        val u = 0.3
        val v = 0.35
        val track = ParticleTrackData(
            targetClipId = "main", targetUri = clip.uriString, frameWidth = 640, frameHeight = 360, followScale = false,
            points = listOf(ParticleTrackPoint(0L, u.toFloat(), v.toFloat(), 0.1f))
        )
        val cfg = noLight(ParticleType.ENERGY).copy(tracking = track)
        val tracked = project(clip, emitter(cfg), aspect = P, background = background)
        val plain = project(clip, aspect = P, background = background)
        // Before the move (the emitter sat still since the start) and after it (every living particle born after it).
        val poses = ArrayList<Pair<Double, Double>>()
        for (t in listOf(900L, 3000L)) {
            val img = engine.renderPreviewFrame(tracked, t, LONG_EDGE)
            val w = img.width
            val h = img.height
            val basePx = pixels(engine.renderPreviewFrame(plain, t, LONG_EDGE))
            val pose = ParticleTrackResolver.emitterPoseAt(tracked, tracked.overlayTracks[0].items[0], cfg, t, w, h, true)
            val expected = ParticleTrackResolver.mainClipPlacement(tracked, clip, 0L, t, 640, 360, w, h, true).canvasPxOfSourceUv(u, v)
            assertEquals("pose x at $t", expected.first, pose.x.toDouble(), 0.5)
            assertEquals("pose y at $t", expected.second, pose.y.toDouble(), 0.5)
            poses.add(expected)

            val (cx, cy, _) = layerCentroid(pixels(img), basePx, w)
            assertTrue("layer on the tracked point at $t: ($cx, $cy) vs $expected", hypot(cx - expected.first, cy - expected.second) < 0.06 * h)
            // The same particles as an untracked emitter placed on that point.
            val still = emitter(noLight(ParticleType.ENERGY), offsetX = pose.x / w * 2f - 1f, offsetY = pose.y / h * 2f - 1f)
            val stillPx = pixels(engine.renderPreviewFrame(project(clip, still, aspect = P, background = background), t, LONG_EDGE))
            val (sx, sy, _) = layerCentroid(stillPx, basePx, w)
            assertEquals("tracked vs still emitter x at $t", sx, cx, 0.5)
            assertEquals("tracked vs still emitter y at $t", sy, cy, 0.5)
        }
        assertTrue("the tracked point moved: $poses", hypot(poses[1].first - poses[0].first, poses[1].second - poses[0].second) > 40.0)
    }

    @Test
    fun particleLightBrightensTheClipNearTheEmitterAndNeverDarkens() {
        val clip = mainClip(flatSource(640, 360, 90, "light_bg"))
        val fire = ParticleEmitterConfig(type = ParticleType.FIRE, seed = 7)
        assertTrue(fire.light.enabled)
        val t = 1500L
        val lit = project(clip, emitter(fire, offsetX = -0.4f, offsetY = 0.2f))
        val dark = project(clip, emitter(fire.copy(light = fire.light.copy(enabled = false)), offsetX = -0.4f, offsetY = 0.2f))
        val on = engine.renderPreviewFrame(lit, t, LONG_EDGE)
        val w = on.width
        val h = on.height
        val onPx = pixels(on)
        val offPx = pixels(engine.renderPreviewFrame(dark, t, LONG_EDGE))
        assertNeverDarker("particle light", onPx, offPx)

        val pose = ParticleTrackResolver.emitterPoseAt(lit, lit.overlayTracks[0].items[0], fire, t, w, h, true)
        val px = pose.x.toInt()
        val py = pose.y.toInt()
        val r = (0.12 * h).toInt()
        // Below the flame (the fire rises): the light on the clip, warm.
        val near = meanGain(onPx, offPx, w, px - r, py + (0.08 * h).toInt(), px + r, py + (0.25 * h).toInt())
        assertTrue("warm light near the emitter: ${near.toList()}", near[0] > 6.0 && near[0] > near[2])
        // Far away (right edge, about one canvas height from the emitter, beyond the reach): nothing at all.
        val far = meanGain(onPx, offPx, w, w - 40, 0, w, h)
        assertEquals("nothing beyond the reach: ${far.toList()}", 0.0, far[0] + far[1] + far[2], 0.0)
        // A small light source at the flame: a few flame widths to the side it is already much weaker, but smooth
        // (no flat disc, no hard edge): still there, and falling with the distance.
        val mid = meanGain(onPx, offPx, w, px + (0.2 * h).toInt(), py - 10, px + (0.3 * h).toInt(), py + 10)
        assertTrue("falloff near ${near[0]} > mid ${mid[0]} > far ${far[0]}", near[0] > 1.5 * mid[0] && mid[0] > 1.0)
    }

    @Test
    fun particleLightOnlyReachesLayersBelowTheEmitter() {
        val clip = mainClip(flatSource(640, 360, 80, "order_bg"))
        val photoFile = flatSource(400, 400, 110, "order_photo")
        val photo = OverlayItem(
            id = "photo", type = OverlayType.IMAGE, uriString = photoFile.absolutePath, displayName = "photo", startMs = 0L,
            sourceDurationMs = 4000L, trimEndMs = 4000L, offsetX = -0.5f
        )
        val energy = ParticleEmitterConfig(type = ParticleType.ENERGY, seed = 3)
        val on = emitter(energy, offsetX = -0.5f, offsetY = -0.45f)
        val off = emitter(energy.copy(light = energy.light.copy(enabled = false)), offsetX = -0.5f, offsetY = -0.45f)
        val t = 1500L
        // Photo below the emitter: lit. Photo above the emitter: untouched (the main clip below is still lit).
        val belowOn = pixels(engine.renderPreviewFrame(project(clip, photo, on), t, LONG_EDGE))
        val belowOff = pixels(engine.renderPreviewFrame(project(clip, photo, off), t, LONG_EDGE))
        val aboveOn = pixels(engine.renderPreviewFrame(project(clip, on, photo), t, LONG_EDGE))
        val aboveOff = pixels(engine.renderPreviewFrame(project(clip, off, photo), t, LONG_EDGE))
        val w = 480
        val h = 270
        // Photo centre (45 % box around x = 0.25 w), away from the particles; main clip at the bottom right corner.
        val box = intArrayOf((0.25 * w).toInt() - 20, (0.5 * h).toInt() + 10, (0.25 * w).toInt() + 20, (0.5 * h).toInt() + 40)
        val photoBelow = meanGain(belowOn, belowOff, w, box[0], box[1], box[2], box[3])
        val photoAbove = meanGain(aboveOn, aboveOff, w, box[0], box[1], box[2], box[3])
        assertTrue("photo below the emitter is lit: ${photoBelow.toList()}", photoBelow[2] > 3.0)
        assertEquals("photo above the emitter is not lit", 0.0, photoAbove[0] + photoAbove[1] + photoAbove[2], 0.0)
        // The main clip under both is lit next to the emitter (the light stays near the effect), wherever the photo
        // drawn above it leaves it visible.
        val above = project(clip, on, photo)
        val pose = ParticleTrackResolver.emitterPoseAt(above, above.overlayTracks[0].items[0], energy, t, w, h, true)
        var clipLit = 0
        for (y in 0 until h) for (x in 0 until w) {
            val d = hypot(x + 0.5 - pose.x, y + 0.5 - pose.y) / h
            if (d in 0.1..0.25 && channel(aboveOn[y * w + x], 0) - channel(aboveOff[y * w + x], 0) >= 3) clipLit++
        }
        assertTrue("main clip under both is lit next to the emitter ($clipLit px)", clipLit > 300)
        assertNeverDarker("photo below", belowOn, belowOff)
        assertNeverDarker("photo above", aboveOn, aboveOff)
    }

    @Test
    fun particleLightFavoursTheForegroundOfAnAnalysedDepth() {
        val sw = 640
        val sh = 360
        // Near band (a person) on the left of the emitter, far background everywhere else.
        val depth = FloatArray(sw * sh) { i ->
            val x = i % sw
            if (x in (0.18 * sw).toInt() until (0.42 * sw).toInt()) 0.85f else 0.1f
        }
        val depthFile = File(dir, "depth_band.png")
        DesktopRelightDepth.writeDepthPng(depth, sw, sh, depthFile)
        val relight = RelightData(enabled = false, hasAiDepthMap = true, depthImagePath = depthFile.absolutePath)
        val clip = mainClip(flatSource(sw, sh, 90, "depth_bg"), relight = relight)
        val energy = ParticleEmitterConfig(type = ParticleType.ENERGY, seed = 3)
        val t = 1500L
        val onPx = pixels(engine.renderPreviewFrame(project(clip, emitter(energy)), t, LONG_EDGE))
        val offPx = pixels(engine.renderPreviewFrame(project(clip, emitter(energy.copy(light = energy.light.copy(enabled = false)))), t, LONG_EDGE))
        assertNeverDarker("depth light", onPx, offPx)
        val w = 480
        val h = 270
        // Same distance from the emitter (canvas centre), one point on the near band, one on the far background.
        val nearGain = meanGain(onPx, offPx, w, (0.3 * w).toInt() - 8, h / 2 - 8, (0.3 * w).toInt() + 8, h / 2 + 8)
        val farGain = meanGain(onPx, offPx, w, (0.7 * w).toInt() - 8, h / 2 - 8, (0.7 * w).toInt() + 8, h / 2 + 8)
        assertTrue("near ${nearGain.toList()} vs far ${farGain.toList()}", nearGain[2] > 4.0 && nearGain[2] > 2.0 * farGain[2])
    }

    @Test
    fun layerRelightMergesWithTheLayersOwnLightAndPicksTheSurface() {
        val placement = ClipPlacementMath.mainClip(
            640, 360, 480, 270, ClipTransformData().evaluateAt(0L), null, MainClipFitMode.FILL, 0f, true, null
        )
        val light = DesktopParticleCompositor.CanvasLight(0, "fx", 120.0, 100.0, 160.0, 0xFFFF8A1FL, 1.2f)

        // No relight on the layer: only the particle light, on a flat surface.
        val flat = DesktopParticleCompositor.layerRelight(null, listOf(light), placement, 640, 360)
        assertTrue(flat.lightsOnly)
        assertTrue(flat.flatDepth)
        assertNull(flat.depthSource)
        val flatLights = flat.config!!.lights
        assertEquals(1, flatLights.size)
        assertEquals(RelightLightType.POINT_3D, flatLights[0].type)
        assertEquals(RelightTargetZone.FULL_SCENE, flatLights[0].targetZone)
        val (ex, ey) = ClipPlacementMath.lightXYFromOrientedUv(120.0 / 480.0, 100.0 / 270.0, 640, 360)
        assertEquals(ex, flatLights[0].x.toDouble(), 1e-3)
        assertEquals(ey, flatLights[0].y.toDouble(), 1e-3)
        assertEquals(0f, flat.config!!.portraitBlur, 0f)
        assertEquals("flat light rows for a picture shown 270 px tall", 240, flat.workingHeight)

        // Analysed depth (Luz 3D off): the subject takes most of the light, the background a soft share.
        val analysed = RelightData(enabled = false, hasAiDepthMap = true, depthImagePath = "depth.png")
        val depth = DesktopParticleCompositor.layerRelight(analysed, listOf(light), placement, 640, 360)
        assertTrue(depth.lightsOnly)
        assertFalse(depth.flatDepth)
        assertSame(analysed, depth.depthSource)
        assertEquals("depth light rows for a picture shown 270 px tall", 360, depth.workingHeight)
        val zones = depth.config!!.lights.map { it.targetZone }
        assertEquals(listOf(RelightTargetZone.FOREGROUND, RelightTargetZone.FULL_SCENE), zones)
        val (fg, scene) = depth.config!!.lights
        assertTrue("foreground ${fg.intensity} > scene ${scene.intensity}", fg.intensity > 3f * scene.intensity)

        // A depth map that cannot be read this frame counts as none: the flat surface, not an invented relief.
        val unreadable = DesktopParticleCompositor.layerRelight(analysed, listOf(light), placement, 640, 360) { false }
        assertTrue(unreadable.lightsOnly)
        assertTrue(unreadable.flatDepth)
        assertNull(unreadable.depthSource)
        assertEquals(flatLights, unreadable.config!!.lights)
        assertEquals(flat.workingHeight, unreadable.workingHeight)

        // The layer's own Luz 3D: the particle light joins its lights, with its ambient and depth.
        val key = VirtualLight3D(id = "key")
        val own = RelightData(enabled = true, lights = listOf(key))
        val merged = DesktopParticleCompositor.layerRelight(own, listOf(light), placement, 640, 360)
        assertFalse(merged.lightsOnly)
        assertSame(own, merged.depthSource)
        assertEquals("key", merged.config!!.lights.first().id)
        assertEquals(2, merged.config!!.lights.size)

        // Nothing to add: the layer is left as it is.
        val none = DesktopParticleCompositor.layerRelight(own, emptyList(), placement, 640, 360)
        assertSame(own, none.config)
        assertFalse(none.lightsOnly)
        assertNull(DesktopParticleCompositor.layerRelight(null, emptyList(), placement, 640, 360).config)
        val outside = DesktopParticleCompositor.CanvasLight(0, "fx", -4000.0, 100.0, 60.0, 0xFFFF8A1FL, 1.2f)
        assertNull("a light that cannot reach the picture", DesktopParticleCompositor.layerRelight(null, listOf(outside), placement, 640, 360).config)

        // Strong lights are softened, never clipped into a hard jump.
        assertEquals(1.2f, DesktopParticleCompositor.softKnee(1.2f), 0f)
        var previous = 0f
        for (i in 1..60) {
            val v = DesktopParticleCompositor.softKnee(i * 0.1f)
            assertTrue("softKnee rises", v > previous)
            assertTrue("softKnee bounded", v < DesktopParticleCompositor.INTENSITY_KNEE + DesktopParticleCompositor.INTENSITY_ROOM)
            previous = v
        }
    }

    @Test
    fun particleLightIsASmallSourceAtTheEffect() {
        val placement = ClipPlacementMath.mainClip(
            640, 360, 480, 270, ClipTransformData().evaluateAt(0L), null, MainClipFitMode.FILL, 0f, true, null
        )
        val pxPerHeight = placement.canvasPxPerOrientedHeight()
        // A flame: its body from the root (120, 140) up to the light (120, 100), 20 px across.
        val flame = DesktopParticleCompositor.CanvasLight(
            0, "fx", 120.0, 100.0, 160.0, 0xFFFF8A1FL, 1.2f, coreRadiusPx = 20.0, anchorX = 120.0, anchorY = 140.0
        )
        val flat = DesktopParticleCompositor.layerLights(listOf(flame), placement, 640, 360)
        assertEquals(1, flat.size)
        val near = requireNotNull(flat[0].nearField) { "a particle light has a near field" }
        assertEquals(20.0 / pxPerHeight, near.coreRadius.toDouble(), 1e-5)
        assertEquals(DesktopParticleCompositor.NEAR_HEIGHT * near.coreRadius, near.height, 1e-6f)
        val (ax, ay) = ClipPlacementMath.lightXYFromOrientedUv(120.0 / 480.0, 140.0 / 270.0, 640, 360)
        assertEquals(ax, near.anchorX.toDouble(), 1e-4)
        assertEquals(ay, near.anchorY.toDouble(), 1e-4)
        // The light ends at its reach (the particle light's "alcance").
        assertEquals(160.0 / pxPerHeight, flat[0].radius.toDouble(), 1e-4)
        // On a flat surface the body lights at the light's own intensity, just above the surface.
        assertEquals(1f, near.strength)
        assertEquals(0.5f, near.behindScale)
        // With an analysed depth both the subject light and the soft scene light come from the same body, higher above
        // the surface and stronger right next to it; what lies behind the subject is farther from it.
        val depth = DesktopParticleCompositor.layerLights(listOf(flame), placement, 640, 360, DesktopParticleCompositor.LightSurface.ANALYSED_DEPTH)
        assertEquals(2, depth.size)
        val depthNear = requireNotNull(depth[0].nearField)
        assertTrue(depth.all { it.nearField == depthNear })
        assertEquals(near.coreRadius, depthNear.coreRadius)
        assertEquals(near.anchorX, depthNear.anchorX)
        assertEquals(near.anchorY, depthNear.anchorY)
        assertEquals(DesktopParticleCompositor.DEPTH_NEAR_HEIGHT * near.coreRadius, depthNear.height, 1e-6f)
        assertEquals(DesktopParticleCompositor.DEPTH_BODY_STRENGTH, depthNear.strength, 1e-6f)
        assertEquals(DesktopParticleCompositor.DEPTH_BEHIND_SCALE, depthNear.behindScale)
        // The body's own strength: part of the intensity on a flat surface, the near field's strength with a depth
        // (after the intensity limit).
        val ball = DesktopParticleCompositor.CanvasLight(
            0, "fx", 120.0, 100.0, 160.0, 0xFF6FE8FFL, 1.2f, coreRadiusPx = 30.0, nearGain = 1.5f
        )
        val ballFlat = DesktopParticleCompositor.layerLights(listOf(ball), placement, 640, 360).single()
        assertEquals(DesktopParticleCompositor.softKnee(1.2f * 1.5f * DesktopParticleCompositor.FLAT_INTENSITY_GAIN), ballFlat.intensity, 1e-5f)
        assertEquals(1f, requireNotNull(ballFlat.nearField).strength)
        val ballDepth = DesktopParticleCompositor.layerLights(listOf(ball), placement, 640, 360, DesktopParticleCompositor.LightSurface.ANALYSED_DEPTH)
        assertEquals(
            DesktopParticleCompositor.softKnee(1.2f * DesktopParticleCompositor.DEPTH_INTENSITY_GAIN),
            ballDepth.sumOf { it.intensity.toDouble() }.toFloat(),
            1e-5f
        )
        assertEquals(DesktopParticleCompositor.DEPTH_BODY_STRENGTH * 1.5f, requireNotNull(ballDepth[0].nearField).strength, 1e-5f)
        // A light made without a body size gets one from its reach.
        val plain = DesktopParticleCompositor.CanvasLight(0, "fx", 120.0, 100.0, 160.0, 0xFFFF8A1FL, 1.2f)
        val plainNear = requireNotNull(DesktopParticleCompositor.layerLights(listOf(plain), placement, 640, 360)[0].nearField)
        assertEquals(160.0 * DesktopParticleCompositor.FALLBACK_CORE_SHARE / pxPerHeight, plainNear.coreRadius.toDouble(), 1e-5)
        // A body that starts inside the picture lights it even when its light position is out of reach.
        val tall = DesktopParticleCompositor.CanvasLight(
            0, "fx", 240.0, -140.0, 100.0, 0xFFFF8A1FL, 1.2f, coreRadiusPx = 20.0, anchorX = 240.0, anchorY = 60.0
        )
        assertEquals(1, DesktopParticleCompositor.layerLights(listOf(tall), placement, 640, 360).size)

        // From a project: the body of the emitter's light, anchored at the emitter, with its own strength.
        val clip = mainClip(flatSource(640, 360, 90, "near_bg"))
        for (type in listOf(ParticleType.FIRE, ParticleType.ENERGY)) {
            val cfg = ParticleEmitterConfig(type = type, seed = 7)
            val st = project(clip, emitter(cfg, offsetX = -0.2f, offsetY = 0.1f))
            val item = st.overlayTracks[0].items[0]
            val lights = DesktopParticleCompositor.lightsAt(st, listOf(item), 1500L, 480, 270)
            assertEquals(1, lights.size)
            val pose = ParticleTrackResolver.emitterPoseAt(st, item, cfg, 1500L, 480, 270, true)
            val sample = requireNotNull(ParticleSystem.lightAt(cfg, 1500L, DesktopParticleCompositor.simOriginMs(item, cfg), pose, 480, 270))
            val l = lights[0]
            assertEquals(sample.coreRadiusPx.toDouble(), l.coreRadiusPx, 1e-4)
            assertEquals(pose.x.toDouble(), l.anchorX, 1e-3)
            assertEquals(pose.y.toDouble(), l.anchorY, 1e-3)
            assertEquals(sample.intensity, l.intensity, 1e-5f)
            assertEquals(sample.nearGain, l.nearGain, 1e-6f)
        }
    }

    /**
     * A raised finger over a fist in front of a wall (9:16, [w] x [h]) and the depth a depth model gives such a shot:
     * the wall far back, the fist and the forearm close and rounded, the finger a little closer towards its tip (so
     * its relief turns down and away from a light above the tip, as in a real analysed depth), soft edges.
     */
    private class FingerScene(val rgb: IntArray, val depth: FloatArray, val tipX: Double, val tipY: Double)

    private fun fingerScene(w: Int, h: Int): FingerScene {
        val s = minOf(w, h).toDouble()
        val tipX = 0.715 * w
        val tipY = 0.434 * h
        val hw = 0.036 * s
        val fingerTop = tipY + hw
        val fingerBase = tipY + 0.17 * s
        val fistX = tipX - 0.03 * s
        val fistY = tipY + 0.31 * s
        val fistA = 0.21 * s
        val fistB = 0.16 * s
        val armX = tipX - 0.05 * s
        val armHw = 0.12 * s
        val raw = FloatArray(w * h)
        val shade = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val px = x + 0.5
            val py = y + 0.5
            var d = 0.18
            var sk = 0.0
            // The forearm: rounded, going back towards the bottom.
            if (py > fistY) {
                val u = abs(px - armX) / armHw
                if (u < 1.0) {
                    val dome = sqrt(1.0 - u * u)
                    val v = 0.62 + 0.08 * dome - 0.10 * (py - fistY) / (h - fistY)
                    if (v > d) { d = v; sk = dome }
                }
            }
            // The fist: a rounded ellipse.
            val ex = (px - fistX) / fistA
            val ey = (py - fistY) / fistB
            val e2 = ex * ex + ey * ey
            if (e2 < 1.0) {
                val dome = sqrt(1.0 - e2)
                val v = 0.70 + 0.10 * dome
                if (v > d) { d = v; sk = dome }
            }
            // The finger: from its rounded tip down into the fist, closer towards the tip.
            val cy = py.coerceIn(fingerTop, fingerBase)
            val r = hypot(px - tipX, py - cy) / hw
            if (r < 1.0) {
                val dome = sqrt(1.0 - r * r)
                val along = 0.78 + 0.10 * ((fingerBase - cy) / (fingerBase - fingerTop))
                val v = along - 0.03 + 0.03 * dome
                if (v > d) { d = v; sk = dome }
            }
            raw[y * w + x] = d.toFloat()
            shade[y * w + x] = sk.toFloat()
        }
        // Soft edges, as a depth model gives them.
        val br = max(1, (0.006 * s).roundToInt())
        val tmp = FloatArray(w * h)
        val depth = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f
            for (k in -br..br) sum += raw[y * w + (x + k).coerceIn(0, w - 1)]
            tmp[y * w + x] = sum / (2 * br + 1)
        }
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f
            for (k in -br..br) sum += tmp[(y + k).coerceIn(0, h - 1) * w + x]
            depth[y * w + x] = sum / (2 * br + 1)
        }
        val rgb = IntArray(w * h) { i ->
            if (raw[i] > 0.5f) {
                val k = 0.78 + 0.22 * shade[i]
                (0xFF shl 24) or ((178 * k).toInt() shl 16) or ((126 * k).toInt() shl 8) or (102 * k).toInt()
            } else (0xFF shl 24) or (120 shl 16) or (118 shl 8) or 114
        }
        return FingerScene(rgb, depth, tipX, tipY)
    }

    private fun linearLuma(c: Int): Double {
        fun lin(v: Int): Double {
            val a = v / 255.0
            return if (a <= 0.04045) a / 12.92 else ((a + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(channel(c, 16)) + 0.7152 * lin(channel(c, 8)) + 0.0722 * lin(channel(c, 0))
    }

    private fun median(values: MutableList<Double>): Double {
        assertTrue("enough pixels (${values.size})", values.size >= 20)
        values.sort()
        return values[values.size / 2]
    }

    @Test
    fun analysedDepthLightsTheFingerAndHandNextToTheEffect() {
        // The effect at the tip of a raised finger, the clip with an analysed depth (Luz 3D off, as when only the
        // particle light uses it). Gains are linear-luminance ratios light on / light off, as the E2E harness measures
        // them, without the pixels the particles cover.
        val w = 270
        val h = 480
        val scene = fingerScene(w, h)
        val pic = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        pic.setRGB(0, 0, w, h, scene.rgb, 0, w)
        val picFile = File(dir, "finger_scene.png")
        ImageIO.write(pic, "png", picFile)
        val depthFile = File(dir, "finger_scene_depth.png")
        DesktopRelightDepth.writeDepthPng(scene.depth, w, h, depthFile)
        val clip = mainClip(picFile, relight = RelightData(enabled = false, hasAiDepthMap = true, depthImagePath = depthFile.absolutePath))
        val ox = (scene.tipX / w * 2.0 - 1.0).toFloat()
        val oy = (scene.tipY / h * 2.0 - 1.0).toFloat()
        val plain = pixels(engine.renderPreviewFrame(project(clip, aspect = P), 1000L, h))
        assertEquals(w * h, plain.size)
        val short = minOf(w, h).toDouble()
        val r = (0.02 * short).toInt()
        val fy0 = scene.tipY.toInt() + (0.03 * short).toInt()
        val fx0 = scene.tipX.toInt() - r
        // Finger window gains the studio falloff of b59884e gave this scene (the light then spread over the whole
        // subject: the fist took 1.6 to 3.1): the new light must give the finger right under the effect at least that.
        val before = mapOf(
            ParticleType.FIRE to 1.912,
            ParticleType.SPARKS to 2.284,
            ParticleType.LIGHTNING to 1.618,
            ParticleType.EMBERS to 1.720,
            ParticleType.MAGIC_DUST to 2.311
        )
        for (type in before.keys + ParticleType.ENERGY) {
            val cfg = ParticleEmitterConfig(type = type, seed = 3)
            assertTrue("$type casts light", cfg.light.enabled)
            val t = 1200L
            val on = pixels(engine.renderPreviewFrame(project(clip, emitter(cfg, offsetX = ox, offsetY = oy), aspect = P), t, h))
            val off = pixels(
                engine.renderPreviewFrame(project(clip, emitter(cfg.copy(light = cfg.light.copy(enabled = false)), offsetX = ox, offsetY = oy), aspect = P), t, h)
            )
            assertNeverDarker("$type with an analysed depth", on, off)
            val finger = ArrayList<Double>()
            val fist = ArrayList<Double>()
            val wall = ArrayList<Double>()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val covered = abs(channel(plain[i], 16) - channel(off[i], 16)) + abs(channel(plain[i], 8) - channel(off[i], 8)) +
                    abs(channel(plain[i], 0) - channel(off[i], 0)) > 24
                if (covered) continue
                val gain = linearLuma(on[i]) / max(linearLuma(off[i]), 1e-4)
                val d = hypot(x - scene.tipX, y - scene.tipY) / short
                if (y >= fy0 && y < fy0 + 2 * r && x >= fx0 && x < fx0 + 2 * r) finger += gain
                if (scene.depth[i] > 0.5f && d >= 0.14 && d < 0.23) fist += gain
                if (scene.depth[i] < 0.3f && d < 0.35) wall += gain
            }
            val fistGain = median(fist)
            val wallGain = median(wall)
            val b = before[type]
            if (b != null) {
                val fingerGain = median(finger)
                assertTrue("$type: the finger under the effect $fingerGain, at least the old $b", fingerGain >= b)
                // The light falls off quickly: the fist a few flame widths away takes much less than the finger.
                assertTrue("$type: the fist $fistGain stays dim (finger $fingerGain)", fistGain <= 1.45)
            } else {
                // An energy ball is a large body right over the fist: the fist is strongly lit.
                assertTrue("$type: the fist right under the ball $fistGain", fistGain >= 1.8)
            }
            // The wall behind the hand is far from a small light at the finger: it keeps its look.
            assertEquals("$type: the wall behind the subject ($wallGain)", 1.0, wallGain, 0.005)
        }
    }

    @Test
    fun reducedLightOfALargePhotoMatchesTheFullResolutionLight() {
        val w = 1200
        val h = 800
        val src = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val v = 50 + (x * 7 + y * 13) % 110
            (0xFF shl 24) or (v shl 16) or ((v * 3 / 4) shl 8) or (v / 2)
        }
        val (lx, ly) = ClipPlacementMath.lightXYFromOrientedUv(0.4, 0.5, w, h)
        val light = VirtualLight3D(
            id = "p", type = RelightLightType.POINT_3D, colorArgb = 0xFFFF8A1FL, x = lx.toFloat(), y = ly.toFloat(),
            z = DesktopParticleCompositor.FLAT_LIGHT_Z, intensity = 2f, radius = 0.5f, softness = 0.55f
        )
        val cfg = RelightData(enabled = true, portraitBlur = 0f, lights = listOf(light))
        val full = DesktopRelightDepth.relightParallel(src, w, h, Relight3DRenderer.flatDepthField(w, h), cfg, 0L, lightsOnly = true)
        DesktopParticleCompositor.guardHighlights(src, full, w, h, flatSurface = true)
        // Shown at 400 rows (half size) on a flat surface: the light is computed at 240 rows.
        val working = DesktopParticleCompositor.lightWorkingHeight(400.0, analysedDepth = false)
        assertEquals(240, working)
        assertTrue(DesktopParticleCompositor.useReducedLight(h, working))
        val reduced = DesktopParticleCompositor.relightLightsOnlyReduced(src, w, h, working, null, true, cfg, 0L)

        for (i in src.indices) {
            assertEquals("alpha kept", src[i] ushr 24, reduced[i] ushr 24)
            for (shift in intArrayOf(16, 8, 0)) {
                assertTrue("never darker (pixel $i)", channel(reduced[i], shift) >= channel(src[i], shift))
            }
        }
        // Out of the light's reach the photo is untouched, detail included.
        for (y in 0 until 80) for (x in 1080 until w) assertEquals(src[y * w + x], reduced[y * w + x])
        // Shown at 400 rows, both lights look the same where the light falls (around 480, 400).
        val scale = 2
        var diffSum = 0.0
        var maxDiff = 0.0
        var lightSum = 0.0
        var n = 0
        for (by in 160 / scale until 640 / scale) for (bx in 240 / scale until 720 / scale) for (shift in intArrayOf(16, 8, 0)) {
            var a = 0
            var b = 0
            var o = 0
            for (yy in 0 until scale) for (xx in 0 until scale) {
                val i = (by * scale + yy) * w + bx * scale + xx
                a += channel(full[i], shift)
                b += channel(reduced[i], shift)
                o += channel(src[i], shift)
            }
            val d = abs(a - b) / (scale * scale).toDouble()
            diffSum += d
            maxDiff = max(maxDiff, d)
            lightSum += (a - o) / (scale * scale).toDouble()
            n++
        }
        val meanLight = lightSum / n
        val meanDiff = diffSum / n
        assertTrue("the light adds something ($meanLight)", meanLight > 6.0)
        assertTrue("reduced vs full at display size: mean diff $meanDiff, max $maxDiff (light $meanLight)", meanDiff < 1.0 && maxDiff < 8.0)

        // Working sizes: the shown size plus a margin, in steps; small pictures are lit at full size.
        assertEquals(360, DesktopParticleCompositor.lightWorkingHeight(270.0))
        assertEquals(1080, DesktopParticleCompositor.lightWorkingHeight(1080.0))
        assertEquals(600, DesktopParticleCompositor.lightWorkingHeight(1080.0, analysedDepth = false))
        assertEquals(240, DesktopParticleCompositor.lightWorkingHeight(60.0))
        assertEquals(0, DesktopParticleCompositor.lightWorkingHeight(0.0))
        assertFalse(DesktopParticleCompositor.useReducedLight(667, 600))
        assertFalse(DesktopParticleCompositor.useReducedLight(2668, 0))
    }

    @Test
    fun particleLightKeepsABrightSkyAndLightsTheSubject() {
        // Left half a bright sky, right half skin in shade; the emitter in the middle lights both at the same distance,
        // just below the flame's root and a little to the side (the light stays near the effect).
        fun splitSource(w: Int, h: Int, name: String): File {
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.color = Color(180, 209, 241)
            g.fillRect(0, 0, w / 2, h)
            g.color = Color(156, 97, 82)
            g.fillRect(w / 2, 0, w - w / 2, h)
            g.dispose()
            val f = File(dir, "$name.png")
            ImageIO.write(img, "png", f)
            return f
        }
        val fire = ParticleEmitterConfig(type = ParticleType.FIRE, seed = 7)
        val t = 1500L
        // A picture lit at full size and a large photo lit at a reduced size (same look once shown).
        for ((sw, sh) in listOf(480 to 270, 1920 to 1080)) {
            val clip = mainClip(splitSource(sw, sh, "sky_skin_$sw"))
            val on = pixels(engine.renderPreviewFrame(project(clip, emitter(fire)), t, LONG_EDGE))
            val off = pixels(engine.renderPreviewFrame(project(clip, emitter(fire.copy(light = fire.light.copy(enabled = false)))), t, LONG_EDGE))
            assertNeverDarker("sky and skin ($sw px)", on, off)
            val w = 480
            val h = 270
            val y0 = (0.5 * h + 0.04 * h).toInt()
            val dx = (0.15 * h).toInt()
            val sky = meanGain(on, off, w, w / 2 - dx - 8, y0, w / 2 - dx + 8, y0 + 16)
            val skin = meanGain(on, off, w, w / 2 + dx - 8, y0, w / 2 + dx + 8, y0 + 16)
            assertTrue("the subject is lit ($sw px): ${skin.toList()}", skin[0] > 8.0 && skin[0] > skin[2])
            assertTrue("the sky keeps most of its look ($sw px): sky ${sky.toList()} vs skin ${skin.toList()}", sky[0] < 0.5 * skin[0])
            // The sky stays blue: never washed out towards white.
            for (y in 0 until h) for (x in 0 until w / 2 - 4) {
                val c = on[y * w + x]
                val o = off[y * w + x]
                if (o != c && channel(o, 0) - channel(o, 16) > 50) {
                    assertTrue("sky pixel ($x, $y) washed out: ${Integer.toHexString(o)} -> ${Integer.toHexString(c)}", channel(c, 0) - channel(c, 16) > 35)
                }
            }
        }
    }

    @Test
    fun highlightGuardEasesBrightPixelsOnly() {
        val src = intArrayOf(0xFF202020.toInt(), 0xFF9C6152.toInt(), 0xFFB4D1F1.toInt(), 0x80F0F0F0.toInt())
        val lit = intArrayOf(0xFF403020.toInt(), 0xFFD08A60.toInt(), 0xFFF2EDF9.toInt(), 0x80FFFFFF.toInt())
        for (flat in listOf(true, false)) {
            val out = lit.copyOf()
            DesktopParticleCompositor.guardHighlights(src, out, 2, 2, flatSurface = flat)
            assertEquals("a dark pixel keeps all its light", lit[0], out[0])
            assertEquals("skin keeps all its light", lit[1], out[1])
            for (i in src.indices) {
                assertEquals("alpha kept", lit[i] ushr 24, out[i] ushr 24)
                for (shift in intArrayOf(16, 8, 0)) {
                    assertTrue("never darker than the picture", channel(out[i], shift) >= channel(src[i], shift))
                    assertTrue("never brighter than the light", channel(out[i], shift) <= channel(lit[i], shift))
                }
            }
            val skyAdded = channel(out[2], 16) - channel(src[2], 16)
            assertTrue("the sky takes less of the light (flat $flat): +$skyAdded of +${channel(lit[2], 16) - channel(src[2], 16)}", skyAdded < 62)
            if (flat) assertTrue("flat surface: the sky takes a small share (+$skyAdded)", skyAdded <= 20)
        }
    }

    @Test
    fun missingOrBrokenAnalysedDepthLightsLikeAFlatSurface() {
        val src = flatSource(640, 360, 90, "missing_depth_bg")
        val energy = ParticleEmitterConfig(type = ParticleType.ENERGY, seed = 3)
        val t = 1500L
        val flat = pixels(engine.renderPreviewFrame(project(mainClip(src), emitter(energy)), t, LONG_EDGE))
        val broken = File(dir, "broken_depth.png").apply { writeText("not a picture") }
        val missing = File(dir, "moved_away_depth.png")
        for ((label, path) in listOf("missing" to missing.absolutePath, "broken" to broken.absolutePath)) {
            val relight = RelightData(enabled = false, hasAiDepthMap = true, depthImagePath = path)
            val lit = pixels(engine.renderPreviewFrame(project(mainClip(src, relight = relight), emitter(energy)), t, LONG_EDGE))
            assertArrayEquals("$label depth map: the light falls as on a flat surface", flat, lit)
        }
        // The same on a photo layer below the emitter.
        val photoFile = flatSource(400, 400, 100, "missing_depth_photo")
        fun photo(relight: RelightData?) = OverlayItem(
            id = "photo", type = OverlayType.IMAGE, uriString = photoFile.absolutePath, displayName = "photo", startMs = 0L,
            sourceDurationMs = 4000L, trimEndMs = 4000L, relight = relight
        )
        val clip = mainClip(src)
        val flatPhoto = pixels(engine.renderPreviewFrame(project(clip, photo(null), emitter(energy)), t, LONG_EDGE))
        val missingPhoto = pixels(
            engine.renderPreviewFrame(
                project(clip, photo(RelightData(enabled = false, hasAiDepthMap = true, depthImagePath = missing.absolutePath)), emitter(energy)),
                t,
                LONG_EDGE
            )
        )
        assertArrayEquals("photo with a missing depth map", flatPhoto, missingPhoto)
    }

    @Test
    fun placementSnapshotRecordsPreviewLayersOnly() {
        val fresh = DesktopVideoExportEngine()
        assertTrue(fresh.lastRenderedPlacements().isEmpty())
        assertEquals(0 to 0, fresh.lastRenderedCanvasSize())

        val clip = mainClip(flatSource(640, 360, 70, "snap_main"), ClipTransformData(baseRotationDeg = 12f, baseScale = 1.2f))
        val photoFile = flatSource(300, 500, 120, "snap_photo")
        val photo = OverlayItem(
            id = "photo", type = OverlayType.IMAGE, uriString = photoFile.absolutePath, displayName = "photo", startMs = 0L,
            sourceDurationMs = 4000L, trimEndMs = 4000L, offsetX = 0.3f, rotationDeg = -8f
        )
        val st = project(clip, photo, emitter(ParticleEmitterConfig(type = ParticleType.FIRE)))
        val img = fresh.renderPreviewFrame(st, 800L, 400)
        assertEquals(img.width to img.height, fresh.lastRenderedCanvasSize())
        val placements = fresh.lastRenderedPlacements()
        assertEquals("main clip and photo (the emitter has no media)", listOf("main", "photo"), placements.map { it.layerId })
        val main = placements[0]
        assertFalse(main.isOverlay)
        assertEquals(clip.uriString, main.uri)
        assertEquals(640 to 360, main.sourceW to main.sourceH)
        assertEquals(
            ParticleTrackResolver.mainClipPlacement(st, clip, 0L, 800L, 640, 360, img.width, img.height, true).sourceUvToCanvasPx,
            main.placement.sourceUvToCanvasPx
        )
        val ov = placements[1]
        assertTrue(ov.isOverlay)
        assertEquals(300 to 500, ov.sourceW to ov.sourceH)
        assertEquals(
            ParticleTrackResolver.overlayPlacement(st, photo, 800L, 300, 500, img.width, img.height, true).sourceUvToCanvasPx,
            ov.placement.sourceUvToCanvasPx
        )
        try {
            @Suppress("UNCHECKED_CAST")
            (placements as MutableList<RenderedLayerPlacement>).add(main)
            fail("the snapshot must be read-only")
        } catch (_: UnsupportedOperationException) {
        }

        // An export render does not touch the snapshot.
        val canvas = BufferedImage(640, 360, BufferedImage.TYPE_INT_ARGB)
        fresh.renderCompositeFrame(canvas, st, 1500L, loadImage = { p -> ImageIO.read(File(p)) })
        assertSame(placements, fresh.lastRenderedPlacements())
        assertEquals(img.width to img.height, fresh.lastRenderedCanvasSize())

        // A newer preview replaces it.
        val next = fresh.renderPreviewFrame(project(clip), 800L, 320)
        assertEquals(next.width to next.height, fresh.lastRenderedCanvasSize())
        assertEquals(listOf("main"), fresh.lastRenderedPlacements().map { it.layerId })
        assertNotNull(fresh.lastRenderedPlacements().first().placement)
    }
}
