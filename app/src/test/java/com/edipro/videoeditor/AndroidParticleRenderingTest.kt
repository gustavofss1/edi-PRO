package com.edipro.videoeditor

import com.edipro.videoeditor.ai.AndroidParticleFrame
import com.edipro.videoeditor.ai.AndroidParticleMath
import com.edipro.videoeditor.ai.AndroidParticleRenderer
import com.edipro.videoeditor.ai.ParticleFrame
import com.edipro.videoeditor.ai.ParticleGlow
import com.edipro.videoeditor.ai.ParticleLayers
import com.edipro.videoeditor.ai.ParticleLightSample
import com.edipro.videoeditor.ai.ParticleRenderer
import com.edipro.videoeditor.ai.ParticleSystem
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android particle path: straight-alpha conversion, light glow, layer opacity, the renderer, the raw
 * premultiplied compositing of the export, and an 8-bit emulation of how the export mixes the overlay with the
 * video (the premultiplied GPU mix, Media3's straight-alpha mix as the fallback, and the opaque software canvas),
 * compared with the desktop compositor. Set EDIPRO_SHOWCASE_DIR (and EDIPRO_SHOWCASE_BG, a binary PPM photo) to
 * also write PNGs: each row is desktop | Android export | Android preview. (No AWT here: the Android unit-test
 * classpath does not have it, so images are plain pixel arrays written as PNG with java.util.zip.)
 */
class AndroidParticleRenderingTest {

    // ---------------------------------------------------------------------------------------------
    // Straight alpha
    // ---------------------------------------------------------------------------------------------

    @Test
    fun additiveLayerBecomesStraightAlphaThatPremultipliesBackExactly() {
        val px = IntArray(1)
        for (a in 0..255) {
            for (c in 0..a) {
                for (pos in 0..2) {
                    val ch = IntArray(3) { i -> if (i == pos) a else if (i == (pos + 1) % 3) c else c / 3 }
                    px[0] = (0xFF shl 24) or (ch[0] shl 16) or (ch[1] shl 8) or ch[2]
                    AndroidParticleMath.additiveToStraightAlpha(px, 1)
                    val p = px[0]
                    val alpha = p ushr 24
                    assertEquals("coverage is the brightest channel", a, alpha)
                    if (a == 0) {
                        assertEquals("no light = fully transparent", 0, p)
                        continue
                    }
                    assertEquals("brightest channel at full strength", 255, ch8(p, pos))
                    // Android premultiplies what setPixels receives: that must give back the exact light.
                    for (i in 0..2) assertEquals("a=$a c=$c ch=$i", ch[i], mulDiv255Round(ch8(p, i), alpha))
                }
            }
        }
    }

    @Test
    fun straightConversionOnlyTouchesTheGivenCount() {
        val px = intArrayOf(0xFF402010.toInt(), 0xFF000000.toInt(), 0xFF808080.toInt())
        AndroidParticleMath.additiveToStraightAlpha(px, 2)
        assertEquals(0x40, px[0] ushr 24)
        assertEquals(0, px[1])
        assertEquals(0xFF808080.toInt(), px[2])
    }

    // ---------------------------------------------------------------------------------------------
    // Light glow and opacity
    // ---------------------------------------------------------------------------------------------

    @Test
    fun lightGlowFallsOffSmoothlyAndFollowsTheLight() {
        val sample = ParticleLightSample(x = 100f, y = 200f, radiusPx = 300f, colorArgb = 0xFFFF8A1FL, intensity = 1.35f)
        val glow = assertNotNullGlow(AndroidParticleMath.glowFor(sample, 1f))
        assertEquals(255, (glow.rgb shr 16) and 0xFF)
        assertEquals(min(1.35f * AndroidParticleMath.GLOW_GAIN, AndroidParticleMath.GLOW_MAX), glow.alphas[0], 1e-4f)
        for (i in 1 until glow.alphas.size) assertTrue("falls off", glow.alphas[i] <= glow.alphas[i - 1])
        assertEquals(0f, glow.alphas.last(), 1e-6f)
        assertEquals(100f, glow.x, 0f)
        assertEquals(300f, glow.radius, 0f)
        // The hue times the alpha is the light colour times the strength (additive light, straight alpha).
        val dim = assertNotNullGlow(AndroidParticleMath.glowFor(sample.copy(colorArgb = 0xFF804010L), 1f))
        assertEquals(255, (dim.rgb shr 16) and 0xFF)
        assertEquals(glow.alphas[0] * 0x80 / 255f, dim.alphas[0], 1e-4f)
        assertEquals(glow.alphas[0] * 0.5f, assertNotNullGlow(AndroidParticleMath.glowFor(sample, 0.5f)).alphas[0], 1e-4f)
        assertNull(AndroidParticleMath.glowFor(sample.copy(intensity = 0f), 1f))
        assertNull(AndroidParticleMath.glowFor(sample.copy(colorArgb = 0xFF000000L), 1f))
        assertNull(AndroidParticleMath.glowFor(sample, 0f))
        // The gradient interpolation the renderers use reproduces the profile closely.
        for (k in 0..40) {
            val d = k / 40f * 300f
            val exact = glow.alphas[0] * AndroidParticleMath.glowProfile(d / 300f)
            assertEquals(exact, AndroidParticleMath.glowAlphaAt(glow, d), 0.012f)
        }
    }

    @Test
    fun layerOpacityFollowsClipFades() {
        val item = particleItem(ParticleType.FIRE).copy(videoFadeInMs = 1000L, videoFadeOutMs = 1000L)
        assertEquals(0f, AndroidParticleMath.layerOpacity(item, 0L, 5000L), 1e-4f)
        assertEquals(1f, AndroidParticleMath.layerOpacity(item, 2500L, 5000L), 1e-4f)
        val mid = AndroidParticleMath.layerOpacity(item, 500L, 5000L)
        assertTrue("half way into the fade: $mid", mid in 0.3f..0.7f)
        assertEquals(0f, AndroidParticleMath.layerOpacity(item, 5000L, 5000L), 1e-3f)
        assertEquals(1f, AndroidParticleMath.layerOpacity(particleItem(ParticleType.FIRE), 0L, 5000L), 1e-6f)
    }

    @Test
    fun previewRenderSizeCapsTheShortSide() {
        assertEquals(540 to 960, AndroidParticleMath.renderSize(1080f, 1920f, 540))
        assertEquals(400 to 711, AndroidParticleMath.renderSize(400f, 711f, 540))
        assertEquals(960 to 540, AndroidParticleMath.renderSize(1920f, 1080f, 540))
    }

    // ---------------------------------------------------------------------------------------------
    // Renderer
    // ---------------------------------------------------------------------------------------------

    @Test
    fun rendererFollowsTheLayerPoseAndGivesStraightAlphaGlow() {
        val item = particleItem(ParticleType.ENERGY).copy(offsetX = 0.5f, offsetY = -0.2f)
        val state = projectWith(item)
        val frame = assertNotNullFrame(AndroidParticleRenderer().render(state, item, 1500L, 560, 996))
        assertEquals(560f * 0.75f, frame.emitter.x, 0.01f)
        assertEquals(996f * 0.4f, frame.emitter.y, 0.01f)
        val layers = assertNotNullLayers(frame.layers)
        val add = layers.additive
        assertNotNull("energy glows", add)
        var lit = 0
        for (i in 0 until layers.width * layers.height) {
            val p = add!![i]
            val a = p ushr 24
            if (a == 0) {
                assertEquals(0, p)
                continue
            }
            lit++
            assertEquals("straight alpha: the brightest channel is full", 255, max(ch8(p, 0), max(ch8(p, 1), ch8(p, 2))))
        }
        assertTrue("the orb lights pixels", lit > 500)
        val glow = frame.glow
        assertNotNull("energy casts light by default", glow)
        assertTrue(abs(glow!!.x - frame.emitter.x) < 60f && abs(glow.y - frame.emitter.y) < 60f)
        // Not an emitter, or a fully faded one: nothing to draw.
        assertNull(AndroidParticleRenderer().render(state, item.copy(type = OverlayType.TEXT, particles = null), 0L, 560, 996))
        val faded = item.copy(videoFadeInMs = 1000L)
        val none = assertNotNullFrame(AndroidParticleRenderer().render(projectWith(faded), faded, 0L, 560, 996))
        assertTrue(none.isEmpty())
    }

    @Test
    fun rendererReusesItsLayerArrays() {
        val item = particleItem(ParticleType.SNOW)
        val state = projectWith(item)
        val r = AndroidParticleRenderer()
        val a = assertNotNullLayers(assertNotNullFrame(r.render(state, item, 2000L, 360, 640)).layers)
        val first = a.normal
        val b = assertNotNullLayers(assertNotNullFrame(r.render(state, item, 2033L, 360, 640)).layers)
        assertTrue("same array", first === b.normal)
    }

    @Test
    fun rendererCanKeepTheOpaqueLightForTheRawPath() {
        val item = particleItem(ParticleType.FIRE)
        val state = projectWith(item)
        val opaque = assertNotNullLayers(
            assertNotNullFrame(AndroidParticleRenderer().render(state, item, 3200L, 360, 640, straightAdditive = false)).layers
        )
        val straight = assertNotNullLayers(assertNotNullFrame(AndroidParticleRenderer().render(state, item, 3200L, 360, 640)).layers)
        val n = opaque.width * opaque.height
        var lit = 0
        for (i in 0 until n) {
            val o = opaque.additive!![i]
            assertEquals("opaque light layer", 0xFF, o ushr 24)
            val s = straight.additive!![i]
            if ((o and 0xFFFFFF) == 0) continue
            lit++
            // Same light either way: the straight pixel premultiplies back to the opaque one.
            for (c in 0..2) assertEquals(ch8(o, c), mulDiv255Round(ch8(s, c), s ushr 24))
        }
        assertTrue(lit > 200)
    }

    // ---------------------------------------------------------------------------------------------
    // Raw premultiplied compositing (export, transparent canvas)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun rawCompositeStoresLightAboveAlphaAndCoversWithTheNormalLayer() {
        val w = 4
        val layers = ParticleLayers(
            left = 0, top = 0, width = w, height = 1,
            normal = intArrayOf(0, 0x80FF0000.toInt(), 0, 0x80FF0000.toInt()),
            additive = intArrayOf(0xFF643214.toInt(), 0xFF000000.toInt(), 0xFFC8C8C8.toInt(), 0xFF202020.toInt())
        )
        val frame = AndroidParticleFrame(w, 1, layers, null, ParticleEmitterPose(x = 0f, y = 0f))
        val opaqueBlue = raw(0, 0, 200, 255)
        val canvas = intArrayOf(0, 0, opaqueBlue, 0)
        assertTrue(AndroidParticleMath.compositeRawPremultiplied(canvas, w, 1, frame))
        // Light over transparency: colour, no coverage.
        assertEquals(raw(0x64, 0x32, 0x14, 0), canvas[0])
        // Half-transparent red: premultiplied SrcOver.
        assertEquals(raw(128, 0, 0, 128), canvas[1])
        // Light over an opaque pixel: plain additive, saturating.
        assertEquals(raw(200, 200, 255, 255), canvas[2])
        // Light over the layer's own smoke: added after it.
        assertEquals(raw(128 + 0x20, 0x20, 0x20, 128), canvas[3])
        // Nothing to add: nothing written, nothing reported.
        val empty = AndroidParticleFrame(w, 1, layers.copy(normal = null, additive = IntArray(w) { 0xFF000000.toInt() }), null, frame.emitter)
        val untouched = intArrayOf(1, 2, 3, 4)
        assertTrue(!AndroidParticleMath.compositeRawPremultiplied(untouched, w, 1, empty))
        assertTrue(untouched.contentEquals(intArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun rawCompositeOverAnOpaqueCanvasMatchesTheCanvasPath() {
        val w = 360
        val h = 640
        val bg = IntArray(w * h) { i -> opaqueGrey(30 + 90 * (i % w) / w) }
        for (type in listOf(ParticleType.FIRE, ParticleType.SMOKE, ParticleType.MAGIC_DUST)) {
            val frame = simulate(type, w, h, pickTime(type, w, h))
            val glow = ParticleSystem.lightAt(configFor(type), pickTime(type, w, h), 0L, poseFor(type, w, h), w, h)
                ?.let { AndroidParticleMath.glowFor(it, 1f) }
            val (opaqueLayers, straightLayers) = layerPair(frame)
            val canvasPath = ExportEmulator.software(straightLayers, glow, bg, w, h)
            val rawCanvas = IntArray(w * h) { i -> argbToRaw(bg[i]) }
            AndroidParticleMath.compositeRawPremultiplied(rawCanvas, w, h, AndroidParticleFrame(w, h, opaqueLayers, glow, poseFor(type, w, h)))
            val rawPath = IntArray(w * h) { i -> rawToArgb(rawCanvas[i]) }
            val d = diff(canvasPath, rawPath)
            assertTrue("$type raw vs Canvas over opaque: $d", d.max <= 2 && d.mean < 0.3)
        }
    }

    @Test
    fun lightAboveAlphaSurvivesAStraightAlphaRewrite() {
        // Canvas: light over transparency, light over half-covered smoke, an opaque pixel, empty.
        val canvas = intArrayOf(raw(120, 60, 20, 0), raw(200, 90, 90, 128), raw(10, 20, 30, 255), 0)
        val text = 0xB4FFFFFF.toInt() // straight white at alpha 180, drawn over everything
        val expected = IntArray(canvas.size) { i -> premultipliedOver(premultiply(text), canvas[i]) }
        val work = canvas.copyOf()
        val saved = IntArray(work.size)
        assertTrue(AndroidParticleMath.splitLightAboveAlpha(work, saved, work.size))
        for (p in work) assertTrue("valid premultiplied", rawR(p) <= p ushr 24 && rawG(p) <= p ushr 24 && rawB(p) <= p ushr 24)
        // What AndroidVisualFxHelper does: getPixels (straight), blend, setPixels (premultiplied again).
        for (i in work.indices) {
            val straightDst = ExportEmulator.unpremultiply(rawToArgb(work[i]))
            work[i] = argbToRaw(premultiply(straightOver(text, straightDst)))
        }
        AndroidParticleMath.restoreLightAboveAlpha(work, saved, work.size)
        for (i in work.indices) {
            for (c in 0..3) {
                assertEquals("pixel $i channel $c", rawCh(expected[i], c), rawCh(work[i], c), 2)
            }
        }
        // Without light above alpha nothing is split.
        assertTrue(!AndroidParticleMath.splitLightAboveAlpha(intArrayOf(raw(10, 10, 10, 20), 0), IntArray(2), 2))
    }

    // ---------------------------------------------------------------------------------------------
    // Export composite emulation vs desktop
    // ---------------------------------------------------------------------------------------------

    @Test
    fun exportOverlayMatchesTheDesktopComposite() {
        val w = 360
        val h = 640
        val backgrounds = mapOf(
            "black" to IntArray(w * h) { 0xFF000000.toInt() },
            "grey" to IntArray(w * h) { i -> opaqueGrey(40 + 50 * (i / w) / h) },
            "bright sky" to IntArray(w * h) { i -> (0xFF shl 24) or ((70 + 60 * (i / w) / h) shl 16) or (140 shl 8) or 215 }
        )
        val types = listOf(
            ParticleType.FIRE, ParticleType.ENERGY, ParticleType.LIGHTNING, ParticleType.MAGIC_DUST,
            ParticleType.SPARKS, ParticleType.SMOKE, ParticleType.SNOW, ParticleType.CONFETTI
        )
        for (type in types) {
            val frame = simulate(type, w, h, pickTime(type, w, h))
            val (opaqueLayers, straightLayers) = layerPair(frame)
            val exportFrame = AndroidParticleFrame(w, h, opaqueLayers, null, poseFor(type, w, h))
            for ((name, video) in backgrounds) {
                val desk = video.copyOf().also { ParticleRenderer.compositeInto(frame, it, w, h) }

                // GPU video path: transparent canvas, light above alpha, premultiplied mix. Same as the desktop.
                val gpu = ExportEmulator.gpuPremultiplied(exportFrame, video, w, h)
                val dGpu = diff(desk, gpu)
                assertTrue("$type over $name, GPU path vs desktop: $dGpu", dGpu.max <= 3 && dGpu.mean < 0.3)
                val dark = darkFringe(video, gpu, opaqueLayers, w)
                assertTrue("$type over $name: no dark fringe ($dark px)", dark == 0)

                // Software main path (opaque canvas, Canvas ADD): also the desktop's composite.
                val sw = ExportEmulator.software(straightLayers, null, video, w, h)
                val dSw = diff(desk, sw)
                assertTrue("$type over $name, software path vs desktop: $dSw", dSw.max <= 4 && dSw.mean < 0.35)
            }
            // Fallback (HDR input): Media3's straight-alpha mix. Exact over black; light covers a bit elsewhere.
            val black = backgrounds.getValue("black")
            val deskBlack = black.copyOf().also { ParticleRenderer.compositeInto(frame, it, w, h) }
            val fallback = ExportEmulator.gpuStraight(straightLayers, null, black, w, h)
            val dFallback = diff(deskBlack, fallback)
            assertTrue("$type fallback over black vs desktop: $dFallback", dFallback.max <= 5 && dFallback.mean < 0.35)
        }
    }

    @Test
    fun exportLightGlowAddsToTheVideoLikeThePreview() {
        val w = 360
        val h = 640
        val sky = IntArray(w * h) { i -> (0xFF shl 24) or ((70 + 60 * (i / w) / h) shl 16) or (140 shl 8) or 215 }
        val type = ParticleType.FIRE
        val t = pickTime(type, w, h)
        val pose = poseFor(type, w, h)
        val frame = simulate(type, w, h, t)
        val glow = assertNotNullGlow(ParticleSystem.lightAt(configFor(type), t, 0L, pose, w, h)?.let { AndroidParticleMath.glowFor(it, 1f) })
        val (opaqueLayers, straightLayers) = layerPair(frame)
        val gpu = ExportEmulator.gpuPremultiplied(AndroidParticleFrame(w, h, opaqueLayers, glow, pose), sky, w, h)
        val preview = ExportEmulator.software(straightLayers, glow, sky, w, h)
        val d = diff(preview, gpu)
        // The export dithers the wide gradient, the preview interpolates it: a level or two apart at most.
        assertTrue("export vs preview with light: $d", d.max <= 3 && d.mean < 0.6)
        // Light only adds: no pixel outside the particles gets darker than the sky.
        val dark = darkFringe(sky, gpu, null, w)
        assertTrue("no darkening ($dark px)", dark == 0)
    }

    @Test
    fun straightOverlayFixesDoublePremultipliedEdges() {
        // A half-transparent white pixel, as an antialiased text edge: Media3 mixes straight alpha.
        val straight = ExportEmulator.unpremultiply(premultiply(0x80FFFFFF.toInt()))
        val video = opaqueGrey(0)
        val mixed = ExportEmulator.media3Mix(straight, video)
        assertEquals(128, ch8(mixed, 0), 1)
        // What a premultiplied upload gave before: white * a * a, a darker edge.
        val doubled = ExportEmulator.media3Mix(premultiply(0x80FFFFFF.toInt()), video)
        assertEquals(64, ch8(doubled, 0), 1)
    }

    // ---------------------------------------------------------------------------------------------
    // Timing (preview size, as the phone renders off the main thread) and showcase
    // ---------------------------------------------------------------------------------------------

    @Test
    fun previewRenderTimePerType() {
        val sizes = listOf(540 to 960, 720 to 1280, 1080 to 1920)
        // Warm the JIT up on every type and size first, so no column pays for compilation.
        for (type in ParticleType.entries) for ((w, h) in sizes) timeRenderer(type, w, h, frames = 6)
        val rows = StringBuilder()
        rows.append(
            String.format(
                Locale.US, "%-11s %16s %16s %22s %20s\n",
                "type", "play 540x960", "pause 720x1280", "export 1080x1920", "export + raw mix"
            )
        )
        var worstPreview = 0.0
        for (type in ParticleType.entries) {
            val play = timeRenderer(type, 540, 960)
            val pause = timeRenderer(type, 720, 1280)
            val export = timeRenderer(type, 1080, 1920)
            val exportMix = timeRenderer(type, 1080, 1920, rawMix = true)
            worstPreview = max(worstPreview, play)
            rows.append(String.format(Locale.US, "%-11s %16.2f %16.2f %22.2f %20.2f\n", type.name, play, pause, export, exportMix))
        }
        val text = "Android particle frame cost, JVM, median ms of 16 frames (33 ms apart) after warm-up.\n" +
            "play/pause = preview render off the main thread (simulate + layers + straight alpha);\n" +
            "export = simulate + layers; export + raw mix = plus the light-above-alpha composite into the canvas.\n" +
            rows
        println(text)
        showcaseDir()?.let { File(it, "android_particle_timings.txt").writeText(text) }
        // Generous bound for slow CI machines; the measured numbers are printed above.
        assertTrue("preview frame cost $worstPreview ms", worstPreview < 80.0)
    }

    @Test
    fun renderShowcase() {
        val dir = showcaseDir() ?: return
        val w = 540
        val h = 960
        val bg = background(w, h)
        val anchor = listOf(0.805f, 0.468f)
        val sheet = mutableListOf<Img>()
        for (type in ParticleType.entries) {
            val t = pickTime(type, w, h, anchor)
            val cfg = configFor(type)
            val pose = poseFor(type, w, h, anchor)
            val frame = ParticleSystem.simulate(cfg, t, 0L, w, h) { pose }
            val (opaqueLayers, straightLayers) = layerPair(frame)
            val desk = bg.copyOf().also { ParticleRenderer.compositeInto(frame, it, w, h) }
            val gpu = ExportEmulator.gpuPremultiplied(AndroidParticleFrame(w, h, opaqueLayers, null, pose), bg, w, h)
            val preview = ExportEmulator.software(straightLayers, null, bg, w, h)
            val panels = listOf(Img(w, h, desk), Img(w, h, gpu), Img(w, h, preview))
            val row = hstack(panels)
            val name = type.name.lowercase()
            writePng(row, File(dir, "android_$name.png"))
            writePng(hstack(panels.map { zoom(it, pose) }), File(dir, "android_${name}_zoom.png"))
            sheet += row
            ParticleSystem.lightAt(cfg, t, 0L, pose, w, h)?.let { light ->
                val glow = AndroidParticleMath.glowFor(light, 1f) ?: return@let
                val gpuLit = ExportEmulator.gpuPremultiplied(AndroidParticleFrame(w, h, opaqueLayers, glow, pose), bg, w, h)
                val previewLit = ExportEmulator.software(straightLayers, glow, bg, w, h)
                writePng(hstack(listOf(Img(w, h, desk), Img(w, h, gpuLit), Img(w, h, previewLit))), File(dir, "android_${name}_luz.png"))
            }
        }
        writePng(vstack(sheet.map { half(it) }), File(dir, "android_contact_sheet.png"))
    }

    // ---------------------------------------------------------------------------------------------
    // 8-bit emulation of the Android export
    // ---------------------------------------------------------------------------------------------

    /**
     * The export's overlay canvas is an Android ARGB_8888 bitmap (premultiplied 8-bit).
     * - GPU video path: particles go into the canvas memory with [AndroidParticleMath.compositeRawPremultiplied]
     *   (the production code), and PremultipliedOverlayEffect's shader mixes `overlay.rgb + video * (1 - a)`.
     * - Fallback (HDR): the Canvas path on a transparent canvas, read back with getPixels (straight alpha) and
     *   mixed by Media3's overlay shader `overlay.rgb * overlay.a + video * (1 - overlay.a)`.
     * - Software main path, and the preview: the Canvas path on an opaque canvas. setPixels premultiplies; the
     *   normal layer goes SrcOver, the light glow and the glow layer ADD (Compose Plus in the preview).
     */
    private object ExportEmulator {
        fun gpuPremultiplied(frame: AndroidParticleFrame, video: IntArray, w: Int, h: Int): IntArray {
            val canvas = IntArray(w * h)
            AndroidParticleMath.compositeRawPremultiplied(canvas, w, h, frame)
            return IntArray(w * h) { i -> premultipliedMix(canvas[i], video[i]) }
        }

        fun gpuStraight(layers: ParticleLayers?, glow: ParticleGlow?, video: IntArray, w: Int, h: Int): IntArray {
            val canvas = IntArray(w * h)
            draw(canvas, layers, glow, w, h)
            return IntArray(w * h) { i -> media3Mix(unpremultiply(canvas[i]), video[i]) }
        }

        fun software(layers: ParticleLayers?, glow: ParticleGlow?, frame: IntArray, w: Int, h: Int): IntArray {
            val canvas = frame.copyOf()
            draw(canvas, layers, glow, w, h)
            return canvas
        }

        private fun draw(canvas: IntArray, layers: ParticleLayers?, glow: ParticleGlow?, w: Int, h: Int) {
            if (glow != null) {
                for (y in 0 until h) for (x in 0 until w) {
                    val d = hypot(x + 0.5f - glow.x, y + 0.5f - glow.y)
                    if (d >= glow.radius) continue
                    val a = (AndroidParticleMath.glowAlphaAt(glow, d) * 255f).roundToInt()
                    if (a <= 0) continue
                    val s = premultiply((a shl 24) or glow.rgb)
                    val i = y * w + x
                    canvas[i] = add(s, canvas[i])
                }
            }
            if (layers == null) return
            val lw = layers.width
            for (y in 0 until layers.height) for (x in 0 until lw) {
                val i = (layers.top + y) * w + layers.left + x
                layers.normal?.let { canvas[i] = srcOver(premultiply(it[y * lw + x]), canvas[i]) }
                layers.additive?.let { canvas[i] = add(premultiply(it[y * lw + x]), canvas[i]) }
            }
        }

        fun srcOver(s: Int, d: Int): Int {
            val inv = 255 - (s ushr 24)
            return pack { c -> ch8(s, c) + mulDiv255Round(ch8(d, c), inv) }
        }

        fun add(s: Int, d: Int): Int = pack { c -> min(255, ch8(s, c) + ch8(d, c)) }

        /** Bitmap.getPixels: premultiplied storage to straight ARGB. */
        fun unpremultiply(p: Int): Int {
            val a = p ushr 24
            if (a == 0) return 0
            if (a == 255) return p
            return (a shl 24) or (unp(ch8(p, 0), a) shl 16) or (unp(ch8(p, 1), a) shl 8) or unp(ch8(p, 2), a)
        }

        private fun unp(c: Int, a: Int): Int = min(255, (c * 255 + a / 2) / a)

        /** Media3 1.5.1 overlay shader (getMixColor), in float, back to 8 bits. */
        fun media3Mix(overlay: Int, video: Int): Int {
            val a = (overlay ushr 24) / 255f
            return pack(alpha = 255) { c -> ((ch8(overlay, c) / 255f * a + ch8(video, c) / 255f * (1f - a)) * 255f).roundToInt() }
        }

        /** PremultipliedOverlayEffect's shader, in float, back to 8 bits: [overlay] is raw canvas memory. */
        fun premultipliedMix(overlay: Int, video: Int): Int {
            val a = (overlay ushr 24) / 255f
            return pack(alpha = 255) { c ->
                (min(1f, rawCh(overlay, c) / 255f + ch8(video, c) / 255f * (1f - a)) * 255f).roundToInt()
            }
        }

        /** [f] gets channel 0 = red, 1 = green, 2 = blue, 3 = alpha. */
        private inline fun pack(alpha: Int = -1, f: (Int) -> Int): Int {
            val a = if (alpha >= 0) alpha else f(3).coerceIn(0, 255)
            return (a shl 24) or (f(0).coerceIn(0, 255) shl 16) or (f(1).coerceIn(0, 255) shl 8) or f(2).coerceIn(0, 255)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private class Diff(val max: Int, val mean: Double) {
        override fun toString(): String = String.format(Locale.US, "max %d, mean %.3f", max, mean)
    }

    private fun diff(a: IntArray, b: IntArray): Diff {
        var m = 0
        var sum = 0L
        for (i in a.indices) for (c in 0..2) {
            val d = abs(ch8(a[i], c) - ch8(b[i], c))
            m = max(m, d)
            sum += d
        }
        return Diff(m, sum / (a.size * 3.0))
    }

    /**
     * Pixels that got darker than the video in every channel although no normal particle covers them: the
     * dark fringe of a wrongly premultiplied or covering overlay. With [layers] null every pixel is checked.
     */
    private fun darkFringe(before: IntArray, after: IntArray, layers: ParticleLayers?, canvasW: Int): Int {
        var n = 0
        for (i in before.indices) {
            if (layers != null) {
                val x = i % canvasW - layers.left
                val y = i / canvasW - layers.top
                if (x in 0 until layers.width && y in 0 until layers.height) {
                    if ((layers.normal?.get(y * layers.width + x) ?: 0) ushr 24 != 0) continue
                }
            }
            if ((0..2).all { c -> ch8(after[i], c) < ch8(before[i], c) - 2 }) n++
        }
        return n
    }

    /** The frame's layers twice: light layer as the renderer gives it (opaque), and in straight alpha. */
    private fun layerPair(frame: ParticleFrame): Pair<ParticleLayers?, ParticleLayers?> {
        val opaque = ParticleRenderer.renderLayers(frame) ?: return null to null
        val straight = opaque.copy(additive = opaque.additive?.copyOf()?.also {
            AndroidParticleMath.additiveToStraightAlpha(it, opaque.width * opaque.height)
        })
        return opaque to straight
    }

    /**
     * Median ms per frame of the Android renderer for [type] on a [w] x [h] canvas, over [frames] frames 33 ms
     * apart; with [rawMix] the light-above-alpha composite into a transparent canvas is timed too.
     */
    private fun timeRenderer(type: ParticleType, w: Int, h: Int, frames: Int = 16, rawMix: Boolean = false): Double {
        val item = particleItem(type).copy(offsetX = 0.61f, offsetY = -0.064f)
        val state = projectWith(item)
        val r = AndroidParticleRenderer()
        val canvas = if (rawMix) IntArray(w * h) else null
        repeat(2) { r.render(state, item, 3000L + it * 33L, w, h, straightAdditive = !rawMix) }
        val times = DoubleArray(frames)
        for (k in 0 until frames) {
            val t0 = System.nanoTime()
            val f = r.render(state, item, 3200L + k * 33L, w, h, straightAdditive = !rawMix)
            if (canvas != null && f != null) {
                canvas.fill(0)
                AndroidParticleMath.compositeRawPremultiplied(canvas, w, h, f)
            }
            times[k] = (System.nanoTime() - t0) / 1e6
        }
        times.sort()
        return (times[(frames - 1) / 2] + times[frames / 2]) / 2.0
    }

    private fun configFor(type: ParticleType) = ParticleEmitterConfig(type = type, seed = 7)

    private fun particleItem(type: ParticleType) = OverlayItem(
        type = OverlayType.PARTICLES,
        displayName = type.label,
        startMs = 0L,
        sourceDurationMs = 600_000L,
        trimStartMs = 0L,
        trimEndMs = 10_000L,
        particles = configFor(type)
    )

    private fun projectWith(item: OverlayItem) = ProjectState(
        overlayTracks = listOf(OverlayTrack(id = "layer-test", name = "Camada 1", items = listOf(item)))
    )

    private fun poseFor(type: ParticleType, w: Int, h: Int, anchor: List<Float> = listOf(0.5f, 0.55f)): ParticleEmitterPose {
        val (fx, fy) = when (type) {
            ParticleType.SNOW -> 0.5f to 0.5f
            ParticleType.CONFETTI -> 0.5f to 0.76f
            else -> anchor[0] to anchor[1]
        }
        return ParticleEmitterPose(x = fx * w, y = fy * h)
    }

    private fun simulate(type: ParticleType, w: Int, h: Int, tMs: Long): ParticleFrame {
        val pose = poseFor(type, w, h)
        return ParticleSystem.simulate(configFor(type), tMs, 0L, w, h) { pose }
    }

    /** A representative instant, as in the shared showcase: a lightning flash, confetti and sparks in flight. */
    private fun pickTime(type: ParticleType, w: Int, h: Int, anchor: List<Float> = listOf(0.5f, 0.55f)): Long {
        val cfg = configFor(type)
        val pose = poseFor(type, w, h, anchor)
        fun count(t: Long) = ParticleSystem.simulate(cfg, t, 0L, 270, 480) { ParticleEmitterPose(pose.x * 270f / w, pose.y * 480f / h) }.particleCount
        return when (type) {
            ParticleType.LIGHTNING -> (3000L..6000L step 8L).maxBy { ParticleSystem.lightAt(cfg, it, 0L, pose, w, h)?.intensity ?: 0f }
            ParticleType.CONFETTI -> (3000L..7000L step 20L).maxBy { count(it) } + 750L
            ParticleType.SPARKS -> (3000L..6000L step 10L).maxBy { count(it) } + 250L
            else -> 3200L
        }
    }

    private fun showcaseDir(): File? =
        System.getenv("EDIPRO_SHOWCASE_DIR")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }

    /** An RGB image as packed 0xAARRGGBB pixels. */
    private class Img(val w: Int, val h: Int, val px: IntArray)

    /**
     * The photo in EDIPRO_SHOWCASE_BG (binary PPM), cropped to the frame around EDIPRO_SHOWCASE_BG_FOCUS_X and
     * darkened like an unlit shot; a dark gradient without it.
     */
    private fun background(w: Int, h: Int): IntArray {
        val src = System.getenv("EDIPRO_SHOWCASE_BG")?.takeIf { it.isNotBlank() }
            ?.let { runCatching { readPpm(File(it)) }.getOrNull() }
            ?: return IntArray(w * h) { i -> opaqueGrey(38 + 30 * (i / w) / h) }
        val focus = System.getenv("EDIPRO_SHOWCASE_BG_FOCUS_X")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.7f
        val scale = max(w.toFloat() / src.w, h.toFloat() / src.h)
        val ox = ((w - src.w * scale) * focus).coerceIn(w - src.w * scale, 0f)
        val oy = (h - src.h * scale) / 2f
        return IntArray(w * h) { i ->
            val p = bilinear(src, ((i % w) + 0.5f - ox) / scale - 0.5f, ((i / w) + 0.5f - oy) / scale - 0.5f)
            val r = (((p shr 16) and 0xFF) * 0.65f).roundToInt()
            val g = (((p shr 8) and 0xFF) * 0.65f).roundToInt()
            val b = ((p and 0xFF) * 0.65f).roundToInt()
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun readPpm(f: File): Img {
        val bytes = f.readBytes()
        var pos = 0
        fun token(): String {
            while (pos < bytes.size) {
                val c = bytes[pos].toInt().toChar()
                if (c == '#') while (pos < bytes.size && bytes[pos].toInt() != '\n'.code) pos++
                else if (c.isWhitespace()) pos++
                else break
            }
            val start = pos
            while (pos < bytes.size && !bytes[pos].toInt().toChar().isWhitespace()) pos++
            return String(bytes, start, pos - start)
        }
        require(token() == "P6") { "binary PPM expected" }
        val w = token().toInt()
        val h = token().toInt()
        require(token().toInt() == 255)
        pos++
        return Img(w, h, IntArray(w * h) { i ->
            val k = pos + i * 3
            (0xFF shl 24) or ((bytes[k].toInt() and 0xFF) shl 16) or ((bytes[k + 1].toInt() and 0xFF) shl 8) or
                (bytes[k + 2].toInt() and 0xFF)
        })
    }

    private fun bilinear(src: Img, x: Float, y: Float): Int {
        val fx = x.coerceIn(0f, src.w - 1f)
        val fy = y.coerceIn(0f, src.h - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = min(x0 + 1, src.w - 1)
        val y1 = min(y0 + 1, src.h - 1)
        val tx = fx - x0
        val ty = fy - y0
        fun mix(c: Int): Int {
            val a = ch8(src.px[y0 * src.w + x0], c) * (1 - tx) + ch8(src.px[y0 * src.w + x1], c) * tx
            val b = ch8(src.px[y1 * src.w + x0], c) * (1 - tx) + ch8(src.px[y1 * src.w + x1], c) * tx
            return (a * (1 - ty) + b * ty).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (mix(0) shl 16) or (mix(1) shl 8) or mix(2)
    }

    private fun hstack(list: List<Img>): Img {
        val gap = 6
        val w = list.sumOf { it.w } + gap * (list.size - 1)
        val h = list.maxOf { it.h }
        val out = IntArray(w * h) { 0xFF000000.toInt() }
        var x0 = 0
        for (img in list) {
            for (y in 0 until img.h) System.arraycopy(img.px, y * img.w, out, y * w + x0, img.w)
            x0 += img.w + gap
        }
        return Img(w, h, out)
    }

    private fun vstack(list: List<Img>): Img {
        val gap = 6
        val w = list.maxOf { it.w }
        val h = list.sumOf { it.h } + gap * (list.size - 1)
        val out = IntArray(w * h) { 0xFF000000.toInt() }
        var y0 = 0
        for (img in list) {
            for (y in 0 until img.h) System.arraycopy(img.px, y * img.w, out, (y0 + y) * w, img.w)
            y0 += img.h + gap
        }
        return Img(w, h, out)
    }

    /** Half size (2x2 box filter). */
    private fun half(img: Img): Img {
        val w = img.w / 2
        val h = img.h / 2
        return Img(w, h, IntArray(w * h) { i ->
            val x = (i % w) * 2
            val y = (i / w) * 2
            fun avg(c: Int) = (ch8(img.px[y * img.w + x], c) + ch8(img.px[y * img.w + x + 1], c) +
                ch8(img.px[(y + 1) * img.w + x], c) + ch8(img.px[(y + 1) * img.w + x + 1], c) + 2) / 4
            (0xFF shl 24) or (avg(0) shl 16) or (avg(1) shl 8) or avg(2)
        })
    }

    /** 2x close-up (nearest neighbour, so fringes stay visible) of the area around the emitter. */
    private fun zoom(img: Img, pose: ParticleEmitterPose): Img {
        val cw = 220
        val ch = 300
        val x0 = (pose.x - cw / 2f).roundToInt().coerceIn(0, img.w - cw)
        val y0 = (pose.y - ch * 0.62f).roundToInt().coerceIn(0, img.h - ch)
        return Img(cw * 2, ch * 2, IntArray(cw * ch * 4) { i ->
            val x = x0 + (i % (cw * 2)) / 2
            val y = y0 + (i / (cw * 2)) / 2
            img.px[y * img.w + x]
        })
    }

    private fun writePng(img: Img, file: File) {
        val raw = ByteArrayOutputStream()
        DeflaterOutputStream(raw, Deflater(6)).use { z ->
            val row = ByteArray(1 + img.w * 3)
            for (y in 0 until img.h) {
                row[0] = 0
                for (x in 0 until img.w) {
                    val p = img.px[y * img.w + x]
                    row[1 + x * 3] = (p shr 16).toByte()
                    row[2 + x * 3] = (p shr 8).toByte()
                    row[3 + x * 3] = p.toByte()
                }
                z.write(row)
            }
        }
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            fun chunk(type: String, data: ByteArray) {
                out.writeInt(data.size)
                val tb = type.toByteArray(Charsets.US_ASCII)
                out.write(tb)
                out.write(data)
                val crc = CRC32()
                crc.update(tb)
                crc.update(data)
                out.writeInt(crc.value.toInt())
            }
            val ihdr = ByteArrayOutputStream()
            DataOutputStream(ihdr).use {
                it.writeInt(img.w)
                it.writeInt(img.h)
                it.write(byteArrayOf(8, 2, 0, 0, 0))
            }
            chunk("IHDR", ihdr.toByteArray())
            chunk("IDAT", raw.toByteArray())
            chunk("IEND", ByteArray(0))
        }
    }

    private fun assertNotNullGlow(g: ParticleGlow?): ParticleGlow {
        assertNotNull(g)
        return g!!
    }

    private fun assertNotNullFrame(f: AndroidParticleFrame?): AndroidParticleFrame {
        assertNotNull(f)
        return f!!
    }

    private fun assertNotNullLayers(l: ParticleLayers?): ParticleLayers {
        assertNotNull(l)
        return l!!
    }

    private companion object {
        /** Channel [c] (0 = red, 1 = green, 2 = blue, 3 = alpha) of an ARGB int. */
        fun ch8(p: Int, c: Int): Int = when (c) {
            0 -> (p ushr 16) and 0xFF
            1 -> (p ushr 8) and 0xFF
            2 -> p and 0xFF
            else -> p ushr 24
        }

        /** Skia's SkMulDiv255Round: round(a * b / 255), what Android uses to premultiply. */
        fun mulDiv255Round(a: Int, b: Int): Int {
            val prod = a * b + 128
            return (prod + (prod shr 8)) shr 8
        }

        /** Android's premultiply of a straight ARGB colour (Bitmap.setPixels). */
        fun premultiply(p: Int): Int {
            val a = p ushr 24
            return (a shl 24) or (mulDiv255Round(ch8(p, 0), a) shl 16) or (mulDiv255Round(ch8(p, 1), a) shl 8) or
                mulDiv255Round(ch8(p, 2), a)
        }

        fun opaqueGrey(v: Int): Int = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

        /** Raw canvas memory pixel (bytes R, G, B, A read as a little-endian int). */
        fun raw(r: Int, g: Int, b: Int, a: Int): Int = (a shl 24) or (b shl 16) or (g shl 8) or r

        fun rawR(p: Int): Int = p and 0xFF
        fun rawG(p: Int): Int = (p ushr 8) and 0xFF
        fun rawB(p: Int): Int = (p ushr 16) and 0xFF

        /** Channel [c] (0 = red, 1 = green, 2 = blue, 3 = alpha) of a raw memory pixel. */
        fun rawCh(p: Int, c: Int): Int = when (c) {
            0 -> rawR(p)
            1 -> rawG(p)
            2 -> rawB(p)
            else -> p ushr 24
        }

        fun argbToRaw(p: Int): Int = raw(ch8(p, 0), ch8(p, 1), ch8(p, 2), p ushr 24)

        fun rawToArgb(p: Int): Int = ((p ushr 24) shl 24) or (rawR(p) shl 16) or (rawG(p) shl 8) or rawB(p)

        /** Premultiplied [src] (ARGB) over raw [dst], colour allowed above alpha; raw result. */
        fun premultipliedOver(src: Int, dst: Int): Int {
            val inv = 255 - (src ushr 24)
            fun ch(s: Int, d: Int) = min(255, s + mulDiv255Round(d, inv))
            return raw(
                ch(ch8(src, 0), rawR(dst)), ch(ch8(src, 1), rawG(dst)), ch(ch8(src, 2), rawB(dst)),
                ch(src ushr 24, dst ushr 24)
            )
        }

        /** Straight-alpha SrcOver of straight ARGB pixels (what a getPixels/setPixels blend does). */
        fun straightOver(src: Int, dst: Int): Int {
            val sa = (src ushr 24) / 255f
            val da = (dst ushr 24) / 255f
            val oa = sa + da * (1f - sa)
            if (oa <= 0f) return 0
            fun ch(c: Int) = ((ch8(src, c) * sa + ch8(dst, c) * da * (1f - sa)) / oa).roundToInt().coerceIn(0, 255)
            return ((oa * 255f).roundToInt() shl 24) or (ch(0) shl 16) or (ch(1) shl 8) or ch(2)
        }

        fun assertEquals(expected: Int, actual: Int, tolerance: Int) {
            assertTrue("expected $expected±$tolerance, was $actual", abs(expected - actual) <= tolerance)
        }

        fun assertEquals(message: String, expected: Int, actual: Int, tolerance: Int) {
            assertTrue("$message: expected $expected±$tolerance, was $actual", abs(expected - actual) <= tolerance)
        }
    }
}
