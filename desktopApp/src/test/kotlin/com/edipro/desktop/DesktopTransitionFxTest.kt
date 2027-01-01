package com.edipro.desktop

import com.edipro.desktop.media.DesktopFrameCompositor
import com.edipro.videoeditor.model.ClipTransitionType
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.abs

class DesktopTransitionFxTest {

    private val extended = ClipTransitionType.entries.drop(ClipTransitionType.LUMA_DISSOLVE.ordinal)

    /** Gradient + stripes "photo" so that scaling, blurs and masks change pixels. */
    private fun frame(w: Int, h: Int, seed: Int): BufferedImage {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until h) for (x in 0 until w) {
            val stripe = if (((x / 9) + (y / 13) + seed) % 2 == 0) 50 else 0
            val r = (x * 200 / w + stripe + seed * 30) % 256
            val g = (y * 200 / h + seed * 70) % 256
            val b = (stripe * 2 + seed * 110) % 256
            img.setRGB(x, y, (0xFF shl 24) or (r shl 16) or (g shl 8) or b)
        }
        return img
    }

    private fun render(a: BufferedImage, b: BufferedImage, type: ClipTransitionType, p: Float): BufferedImage {
        val w = a.width
        val h = a.height
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.color = Color.BLACK
        g.fillRect(0, 0, w, h)
        DesktopFrameCompositor.drawTransition(g, a, b, w, h, type, p)
        g.dispose()
        return out
    }

    /** Mean absolute channel difference (0..255). */
    private fun meanDiff(x: BufferedImage, y: BufferedImage): Double {
        var sum = 0L
        for (j in 0 until x.height) for (i in 0 until x.width) {
            val c1 = x.getRGB(i, j)
            val c2 = y.getRGB(i, j)
            sum += abs(((c1 shr 16) and 0xFF) - ((c2 shr 16) and 0xFF)) +
                abs(((c1 shr 8) and 0xFF) - ((c2 shr 8) and 0xFF)) +
                abs((c1 and 0xFF) - (c2 and 0xFF))
        }
        return sum / (3.0 * x.width * x.height)
    }

    @Test
    fun everyNewTransitionStartsOnClipAEndsOnClipBAndMixesInBetween() {
        for ((w, h) in listOf(90 to 160, 161 to 91)) {
            val a = frame(w, h, 0)
            val b = frame(w, h, 3)
            val gap = meanDiff(a, b)
            for (type in extended) {
                val start = meanDiff(render(a, b, type, 0f), a)
                val end = meanDiff(render(a, b, type, 1f), b)
                assertTrue("$type em 0% deve mostrar o clipe A (${w}x$h): $start", start < 0.75)
                assertTrue("$type em 100% deve mostrar o clipe B (${w}x$h): $end", end < 0.75)
                val mid = render(a, b, type, 0.5f)
                val toA = meanDiff(mid, a)
                val toB = meanDiff(mid, b)
                assertTrue("$type em 50% não pode ser idêntico a um dos clipes ($toA / $toB)", toA > gap * 0.05 && toB > gap * 0.05)
            }
        }
    }

    @Test
    fun newTransitionsLeaveNoHolesInTheFrame() {
        val w = 120
        val h = 200
        val a = frame(w, h, 1)
        val b = frame(w, h, 2)
        for (type in extended) {
            for (p in listOf(0.1f, 0.25f, 0.4f, 0.6f, 0.75f, 0.9f)) {
                val out = render(a, b, type, p)
                for (y in 0 until h) for (x in 0 until w) {
                    val alpha = (out.getRGB(x, y) ushr 24) and 0xFF
                    assertTrue("$type em ${(p * 100).toInt()}% deixou pixel transparente em ($x,$y)", alpha == 255)
                }
            }
        }
    }
}
