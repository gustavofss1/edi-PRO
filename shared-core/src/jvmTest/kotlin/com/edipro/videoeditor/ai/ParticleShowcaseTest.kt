package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleType
import org.junit.Assume
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Visual showcase of every particle preset, for art review. Runs only when EDIPRO_SHOWCASE_DIR is set:
 *
 *   EDIPRO_SHOWCASE_DIR=/some/dir [EDIPRO_SHOWCASE_BG=photo.jpg] [EDIPRO_SHOWCASE_BG_FOCUS_X=0.55]
 *   [EDIPRO_SHOWCASE_ANCHOR=0.82,0.47] [EDIPRO_SHOWCASE_TYPES=FIRE,EMBERS]
 *   ./gradlew :shared-core:jvmTest --tests '*ParticleShowcaseTest*'
 *
 * Writes one 1080x1920 frame per type plus a 1:1 close-up crop around the emitter, a 5x2 contact sheet
 * rendered natively at 540x960 per tile, 6-frame time strips for the animated types, and a timing table.
 * The background photo is scaled to fill, centred on BG_FOCUS_X (fraction of its width) and darkened;
 * without one a neutral gradient is used. ANCHOR is where hand-held effects are placed, as fractions of
 * the canvas. TYPES limits the run to some presets (singles, crops and strips only) for quick iteration.
 */
class ParticleShowcaseTest {

    private val outDir: File? = System.getenv("EDIPRO_SHOWCASE_DIR")?.takeIf { it.isNotBlank() }?.let(::File)

    @Test
    fun renderShowcase() {
        Assume.assumeTrue("EDIPRO_SHOWCASE_DIR not set", outDir != null)
        val dir = outDir!!
        dir.mkdirs()
        val anchor = System.getenv("EDIPRO_SHOWCASE_ANCHOR")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }
            ?.takeIf { it.size == 2 } ?: listOf(0.805f, 0.468f)
        val only = System.getenv("EDIPRO_SHOWCASE_TYPES")?.split(',')
            ?.mapNotNull { name -> ParticleType.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } }
            ?.takeIf { it.isNotEmpty() }
        val selected = only ?: ParticleType.entries

        val full = Canvas(1080, 1920)
        val tile = Canvas(540, 960)
        val times = selected.associateWith { pickTime(it, anchor) }

        // Singles at export resolution, and a 1:1 close-up around the emitter.
        for (type in selected) {
            val img = render(type, full, anchor, times.getValue(type))
            ImageIO.write(img, "png", File(dir, "particles_${type.name.lowercase()}.png"))
            ImageIO.write(crop(img, poseFor(type, full, anchor)), "png", File(dir, "particles_${type.name.lowercase()}_crop.png"))
        }

        if (only == null) {
            // Contact sheet (5 x 2), each tile rendered natively at 540x960 (preview-like resolution).
            val sheet = BufferedImage(tile.w * 5, tile.h * 2, BufferedImage.TYPE_INT_RGB)
            val g = sheet.createGraphics()
            ParticleType.entries.forEachIndexed { i, type ->
                val img = render(type, tile, anchor, times.getValue(type))
                label(img, type.label)
                g.drawImage(img, (i % 5) * tile.w, (i / 5) * tile.h, null)
            }
            g.dispose()
            ImageIO.write(sheet, "png", File(dir, "particles_contact_sheet.png"))
        }

        // Time strips.
        val strips = mapOf(
            ParticleType.LIGHTNING to 1000L / 30L,
            ParticleType.FIRE to 1000L / 12L,
            ParticleType.ENERGY to 100L,
            ParticleType.SMOKE to 600L
        ).filterKeys { it in selected }
        for ((type, stepMs) in strips) {
            val strip = BufferedImage(tile.w * 6, tile.h, BufferedImage.TYPE_INT_RGB)
            val sg = strip.createGraphics()
            val t0 = times.getValue(type) - if (type == ParticleType.LIGHTNING) stepMs else 0L
            for (k in 0 until 6) {
                val t = t0 + k * stepMs
                val img = render(type, tile, anchor, t)
                label(img, "${type.label}  t=${"%.3f".format(t / 1000.0)} s")
                sg.drawImage(img, k * tile.w, 0, null)
            }
            sg.dispose()
            ImageIO.write(strip, "png", File(dir, "particles_strip_${type.name.lowercase()}.png"))
        }

        if (only != null) return

        // Timings (simulate + composite), export and preview sizes.
        val report = StringBuilder(
            "type          export 1080x1920: total (sim + draw) ms   preview 560x996: total (sim + draw) ms   particles\n"
        )
        val preview = Canvas(560, 996)
        // Warm the JIT up on every code path first so the table shows steady-state cost.
        repeat(3) {
            for (type in ParticleType.entries) {
                timeIt(type, preview, anchor, times.getValue(type))
                timeIt(type, full, anchor, times.getValue(type))
            }
        }
        for (type in ParticleType.entries) {
            val f = timeIt(type, full, anchor, times.getValue(type))
            val p = timeIt(type, preview, anchor, times.getValue(type))
            report.append(
                "%-13s %12.2f (%5.2f + %5.2f) %24.2f (%5.2f + %5.2f) %12d\n".format(
                    type.name, f.sim + f.draw, f.sim, f.draw, p.sim + p.draw, p.sim, p.draw, f.count
                )
            )
        }
        File(dir, "particles_timings.txt").writeText(report.toString())
        println(report)
    }

    // ---------------------------------------------------------------------------------------------

    private class Canvas(val w: Int, val h: Int) {
        val background: IntArray = loadBackground(w, h)
    }

    private fun configFor(type: ParticleType) = ParticleEmitterConfig(type = type, seed = 7)

    /**
     * Where each preset sits on the 9:16 frame (canvas fractions) and its emitter scale: hand-held effects
     * at the raised hand; snow keeps its default centred area, which fills the frame; confetti bursts up
     * from low in the frame.
     */
    private fun placement(type: ParticleType, anchor: List<Float>): Triple<Float, Float, Float> = when (type) {
        ParticleType.SNOW -> Triple(0.5f, 0.5f, 1f)
        ParticleType.CONFETTI -> Triple(0.5f, 0.76f, 1f)
        else -> Triple(anchor[0], anchor[1], 1f)
    }

    /** 1:1 close-up (720x960) around the emitter, biased upwards where most effects go. */
    private fun crop(img: BufferedImage, pose: ParticleEmitterPose): BufferedImage {
        val cw = 720
        val ch = 960
        val x0 = (pose.x - cw / 2f).roundToInt().coerceIn(0, img.width - cw)
        val y0 = (pose.y - ch * 0.62f).roundToInt().coerceIn(0, img.height - ch)
        val out = BufferedImage(cw, ch, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.drawImage(img.getSubimage(x0, y0, cw, ch), 0, 0, null)
        g.dispose()
        return out
    }

    private fun poseFor(type: ParticleType, c: Canvas, anchor: List<Float>): ParticleEmitterPose {
        val (fx, fy, s) = placement(type, anchor)
        return ParticleEmitterPose(x = fx * c.w, y = fy * c.h, scale = s)
    }

    private fun frame(type: ParticleType, c: Canvas, anchor: List<Float>, tMs: Long): ParticleFrame {
        val pose = poseFor(type, c, anchor)
        return ParticleSystem.simulate(configFor(type), tMs, 0L, c.w, c.h) { pose }
    }

    private fun render(type: ParticleType, c: Canvas, anchor: List<Float>, tMs: Long): BufferedImage {
        val px = c.background.copyOf()
        ParticleRenderer.compositeInto(frame(type, c, anchor, tMs), px, c.w, c.h)
        val img = BufferedImage(c.w, c.h, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, c.w, c.h, px, 0, c.w)
        return img
    }

    /** A representative instant: a lightning flash, confetti in flight, sparks just after a burst. */
    private fun pickTime(type: ParticleType, anchor: List<Float>): Long {
        val c = Canvas(270, 480)
        val cfg = configFor(type)
        val pose = poseFor(type, c, anchor)
        return when (type) {
            ParticleType.LIGHTNING -> (3000L..6000L step 8L).maxBy {
                ParticleSystem.lightAt(cfg, it, 0L, pose, c.w, c.h)?.intensity ?: 0f
            }
            ParticleType.CONFETTI -> (3000L..7000L step 20L).maxBy { frame(type, c, anchor, it).particleCount } + 750L
            ParticleType.SPARKS -> (3000L..6000L step 10L).maxBy { frame(type, c, anchor, it).particleCount } + 250L
            else -> 3200L
        }
    }

    private class Timing(val sim: Double, val draw: Double, val count: Int)

    private fun timeIt(type: ParticleType, c: Canvas, anchor: List<Float>, tMs: Long): Timing {
        val px = c.background.copyOf()
        val n = 12
        var sim = 0L
        var draw = 0L
        var count = 0
        for (k in 0 until n) {
            c.background.copyInto(px)
            val t0 = System.nanoTime()
            val f = frame(type, c, anchor, tMs + k * 33L)
            val t1 = System.nanoTime()
            ParticleRenderer.compositeInto(f, px, c.w, c.h)
            val t2 = System.nanoTime()
            sim += t1 - t0
            draw += t2 - t1
            count = max(count, f.particleCount)
        }
        return Timing(sim / n / 1e6, draw / n / 1e6, count)
    }

    private fun label(img: BufferedImage, text: String) {
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, (img.width / 22).coerceAtLeast(12))
        g.color = Color(0, 0, 0, 150)
        g.fillRect(0, 0, img.width, g.fontMetrics.height + 12)
        g.color = Color.WHITE
        g.drawString(text, 10, g.fontMetrics.ascent + 6)
        g.dispose()
    }

    private companion object {
        private val sourceImage: BufferedImage? by lazy {
            System.getenv("EDIPRO_SHOWCASE_BG")?.takeIf { it.isNotBlank() }?.let { path ->
                runCatching { ImageIO.read(File(path)) }.getOrNull()
            }
        }

        fun loadBackground(w: Int, h: Int): IntArray {
            val src = sourceImage ?: return gradient(w, h)
            val focus = System.getenv("EDIPRO_SHOWCASE_BG_FOCUS_X")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
            val scale = max(w.toFloat() / src.width, h.toFloat() / src.height)
            val sw = src.width * scale
            val sh = src.height * scale
            val ox = ((w - sw) * focus).coerceIn(w - sw, 0f)
            val oy = (h - sh) / 2f
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(src, ox.roundToInt(), oy.roundToInt(), sw.roundToInt(), sh.roundToInt(), null)
            g.dispose()
            val px = IntArray(w * h)
            img.getRGB(0, 0, w, h, px, 0, w)
            // Darken ~35% so the effects read like they would over a real, unlit shot.
            for (i in px.indices) {
                val p = px[i]
                val r = (((p shr 16) and 0xFF) * 0.65f).roundToInt()
                val gg = (((p shr 8) and 0xFF) * 0.65f).roundToInt()
                val b = ((p and 0xFF) * 0.65f).roundToInt()
                px[i] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
            }
            return px
        }

        private fun gradient(w: Int, h: Int): IntArray = IntArray(w * h) { i ->
            val y = i / w
            val x = i % w
            val v = (38 + 30 * y / h + 10 * x / w).coerceIn(0, 255)
            (0xFF shl 24) or ((v * 0.9f).toInt() shl 16) or ((v * 0.95f).toInt() shl 8) or v
        }
    }
}
