package com.edipro.desktop.media

import com.edipro.videoeditor.ai.TransitionPixelFx
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.TransitionMath
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RadialGradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Arc2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.awt.image.DataBufferInt
import java.awt.image.SinglePixelPackedSampleModel
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Java2D renderer for the extended clip transitions. Reached through
 * [DesktopFrameCompositor.drawTransition], so preview and MP4 export draw exactly the same.
 * Pixel-based looks (luma, blur, light, mosaic, whip) run the shared [TransitionPixelFx]
 * kernels; shape and motion looks use Java2D with [TransitionMath] geometry.
 */
internal object DesktopTransitionFx {

    private class Scratch {
        val fx = TransitionPixelFx.Scratch()
        private var out: BufferedImage? = null
        private var mask: BufferedImage? = null
        private var half: BufferedImage? = null
        private var halfSrc: BufferedImage? = null
        private var flip: TransitionMath.FlipLayout? = null
        val heartOutline: FloatArray by lazy { TransitionMath.heartOutline(120) }
        private var heartW = 0
        private var heartH = 0
        private var heartCover = 0f

        private fun sized(cur: BufferedImage?, w: Int, h: Int, type: Int): BufferedImage =
            if (cur != null && cur.width == w && cur.height == h && cur.type == type) cur else BufferedImage(w, h, type)

        fun outImage(w: Int, h: Int) = sized(out, w, h, BufferedImage.TYPE_INT_ARGB).also { out = it }
        fun maskImage(w: Int, h: Int) = sized(mask, w, h, BufferedImage.TYPE_BYTE_GRAY).also { mask = it }
        // Opaque: the zoom-blur source is always laid on black first.
        fun halfImage(w: Int, h: Int) = sized(half, w, h, BufferedImage.TYPE_INT_RGB).also { half = it }
        fun halfSrcImage(w: Int, h: Int) = sized(halfSrc, w, h, BufferedImage.TYPE_INT_RGB).also { halfSrc = it }

        fun flipLayout(strips: Int): TransitionMath.FlipLayout {
            val cur = flip
            if (cur != null && cur.stripCount == strips) return cur
            return TransitionMath.FlipLayout(strips).also { flip = it }
        }

        fun heartCoverScale(w: Int, h: Int): Float {
            if (w != heartW || h != heartH) {
                heartCover = TransitionMath.heartCoverScale(w, h, heartOutline)
                heartW = w
                heartH = h
            }
            return heartCover
        }
    }

    private val scratch = ThreadLocal.withInitial { Scratch() }

    fun draw(
        g: Graphics2D,
        frameA: BufferedImage,
        frameB: BufferedImage,
        w: Int,
        h: Int,
        type: ClipTransitionType,
        progress: Float
    ) {
        if (w <= 0 || h <= 0) return
        val p = progress.coerceIn(0f, 1f)
        val s = scratch.get()
        val oldComp = g.composite
        val oldPaint = g.paint
        val oldClip = g.clip
        val oldTx = AffineTransform(g.transform)
        try {
            when (type) {
                ClipTransitionType.LUMA_DISSOLVE -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.lumaDissolve(a, b, out, w * h, p)
                }
                ClipTransitionType.WHIP_LEFT -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.whipPan(a, b, out, w, h, p, -1, s.fx)
                }
                ClipTransitionType.WHIP_RIGHT -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.whipPan(a, b, out, w, h, p, 1, s.fx)
                }
                ClipTransitionType.WIPE_DIAGONAL -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.diagonalWipe(a, b, out, w, h, p)
                }
                ClipTransitionType.FILM_BURN -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.filmBurn(a, b, out, w, h, p, s.fx)
                }
                ClipTransitionType.LIGHT_LEAK -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.lightLeak(a, b, out, w, h, p, s.fx)
                }
                ClipTransitionType.PIXELATE -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.pixelateTransition(a, b, out, w, h, p, s.fx)
                }
                ClipTransitionType.BLUR_DISSOLVE -> pixelPass(g, s, frameA, frameB, w, h) { a, b, out ->
                    TransitionPixelFx.blurTransition(a, b, out, w, h, p, s.fx)
                }
                ClipTransitionType.CROSS_ZOOM -> crossZoom(g, s, frameA, frameB, w, h, p)
                ClipTransitionType.FLIP_3D -> flip3d(g, s, frameA, frameB, w, h, p)
                ClipTransitionType.SHAKE_CUT -> shakeCut(g, frameA, frameB, w, h, p)
                ClipTransitionType.CLOCK_WIPE -> clockWipe(g, s, frameA, frameB, w, h, p)
                ClipTransitionType.HEART_IRIS -> heartIris(g, s, frameA, frameB, w, h, p)
                ClipTransitionType.BLINDS -> blinds(g, frameA, frameB, w, h, p)
                ClipTransitionType.SPLIT_REVEAL -> splitReveal(g, frameA, frameB, w, h, p)
                else -> drawScaled(g, if (p < 0.5f) frameA else frameB, w, h, 1f, 1f)
            }
        } finally {
            g.transform = oldTx
            g.clip = oldClip
            g.paint = oldPaint
            g.composite = oldComp
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Direct view of a w x h TYPE_INT_ARGB image's pixels, or a copy into [slot]. */
    private fun argbPixels(img: BufferedImage, w: Int, h: Int, s: Scratch, slot: Int): IntArray {
        var src = img
        if (img.width != w || img.height != h) {
            val fitted = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val fg = fitted.createGraphics()
            try {
                fg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                fg.drawImage(img, 0, 0, w, h, null)
            } finally {
                fg.dispose()
            }
            src = fitted
        }
        if (src.type == BufferedImage.TYPE_INT_ARGB) {
            val raster = src.raster
            val sm = raster.sampleModel
            val db = raster.dataBuffer
            if (db is DataBufferInt && db.numBanks == 1 && db.offset == 0 && raster.parent == null &&
                raster.sampleModelTranslateX == 0 && raster.sampleModelTranslateY == 0 &&
                sm is SinglePixelPackedSampleModel && sm.scanlineStride == w && db.data.size >= w * h
            ) {
                return db.data
            }
        }
        val copy = s.fx.ints(slot, w * h)
        src.getRGB(0, 0, w, h, copy, 0, w)
        return copy
    }

    private inline fun pixelPass(
        g: Graphics2D,
        s: Scratch,
        frameA: BufferedImage,
        frameB: BufferedImage,
        w: Int,
        h: Int,
        kernel: (IntArray, IntArray, IntArray) -> Unit
    ) {
        val a = argbPixels(frameA, w, h, s, 3)
        val b = argbPixels(frameB, w, h, s, 4)
        val outImg = s.outImage(w, h)
        val out = (outImg.raster.dataBuffer as DataBufferInt).data
        kernel(a, b, out)
        g.composite = AlphaComposite.SrcOver
        g.drawImage(outImg, 0, 0, null)
    }

    private fun drawScaled(g: Graphics2D, img: BufferedImage, w: Int, h: Int, scale: Float, alpha: Float) {
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.004f) return
        val base = g.transform
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a)
        if (scale != 1f) {
            g.translate(w * 0.5, h * 0.5)
            g.scale(scale.toDouble(), scale.toDouble())
            g.translate(-w * 0.5, -h * 0.5)
        }
        g.drawImage(img, 0, 0, w, h, null)
        g.transform = base
    }

    /** Blends [frameB] over [frameA] through the anti-aliased coverage of [shape]. */
    private fun maskedReveal(g: Graphics2D, s: Scratch, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, shape: Shape) {
        val mask = s.maskImage(w, h)
        val mg = mask.createGraphics()
        try {
            mg.composite = AlphaComposite.Src
            mg.color = Color.BLACK
            mg.fillRect(0, 0, w, h)
            mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            mg.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            mg.color = Color.WHITE
            mg.fill(shape)
        } finally {
            mg.dispose()
        }
        val m = (mask.raster.dataBuffer as DataBufferByte).data
        pixelPass(g, s, frameA, frameB, w, h) { a, b, out -> TransitionPixelFx.maskBlend(a, b, m, out, w * h) }
    }

    // ------------------------------------------------------------------ Zoom Desfocado

    /**
     * Zoom blur as an equal-weight stack of progressively larger copies. Both clips are first
     * placed (zoomed, and crossfaded during the swap) into one half-resolution source, the
     * stack is accumulated there with cheap nearest-neighbour copies (the averaging hides the
     * sampling) and the result fades in over the sharp frame while the blur builds up.
     */
    private fun crossZoom(g: Graphics2D, s: Scratch, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        val mix = TransitionMath.crossZoomMix(p)
        val la = TransitionMath.crossZoomLayer(p, incoming = false)
        val lb = TransitionMath.crossZoomLayer(p, incoming = true)
        val blur = la.blur * (1f - mix) + lb.blur * mix
        val blurWeight = (blur / 0.3f).coerceIn(0f, 1f)
        if (blurWeight < 1f) {
            if (mix < 1f) drawScaled(g, frameA, w, h, la.scale, 1f)
            if (mix > 0f) drawScaled(g, frameB, w, h, lb.scale, mix)
        }
        if (blur < 0.02f) return

        val hw = max(1, w / 2)
        val hh = max(1, h / 2)
        val src = s.halfSrcImage(hw, hh)
        val sg = src.createGraphics()
        try {
            sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            sg.composite = AlphaComposite.Src
            sg.color = Color.BLACK
            sg.fillRect(0, 0, hw, hh)
            if (mix < 1f) drawScaled(sg, frameA, hw, hh, la.scale, 1f)
            if (mix > 0f) {
                drawScaled(sg, frameB, hw, hh, lb.scale, mix)
            }
        } finally {
            sg.dispose()
        }
        val acc = s.halfImage(hw, hh)
        val ag = acc.createGraphics()
        try {
            ag.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            val copies = 3 + (5f * (blur / 0.5f).coerceIn(0f, 1f)).roundToInt()
            for (i in 0 until copies) {
                val sc = (1f + TransitionMath.ZOOM_BLUR_SPREAD * blur * i / (copies - 1)).toDouble()
                ag.composite = if (i == 0) AlphaComposite.Src else AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1f / (i + 1))
                if (i == 0) {
                    ag.drawImage(src, 0, 0, null)
                } else {
                    val tx = AffineTransform()
                    tx.translate(hw * 0.5, hh * 0.5)
                    tx.scale(sc, sc)
                    tx.translate(-hw * 0.5, -hh * 0.5)
                    ag.drawImage(src, tx, null)
                }
            }
        } finally {
            ag.dispose()
        }
        if (blurWeight > 0.004f) {
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, blurWeight)
            g.drawImage(acc, 0, 0, w, h, null)
        }
    }

    // ------------------------------------------------------------------ Giro 3D

    private fun flip3d(g: Graphics2D, s: Scratch, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        val layout = s.flipLayout(TransitionMath.flipStripCount(w))
        TransitionMath.layoutFlip(p, w, h, layout)
        val tint = TransitionPixelFx.flipBackdropColors(
            TransitionPixelFx.averageColor(argbPixels(frameA, w, h, s, 3), w, h),
            TransitionPixelFx.averageColor(argbPixels(frameB, w, h, s, 4), w, h),
            p
        )
        val backdrop = RadialGradientPaint(
            w * 0.5f, h * 0.5f, max(1f, hypot(w.toFloat(), h.toFloat()) * 0.5f),
            floatArrayOf(0f, 1f),
            arrayOf(Color(tint[0], true), Color(tint[1], true))
        )
        g.composite = AlphaComposite.Src
        g.paint = backdrop
        g.fillRect(0, 0, w, h)
        if (!layout.visible) return
        val img = if (layout.showIncoming) frameB else frameA
        val n = layout.stripCount
        val cy = h * 0.5f
        // Strips and their shading are drawn unclipped (a shape clip makes every strip fill several
        // times slower); the slanted top and bottom edges are then restored by repainting the thin
        // backdrop wedges above and below the card with anti-aliasing.
        g.composite = AlphaComposite.SrcOver
        val iw = img.width
        val ih = img.height
        var maxHalf = 0f
        var prevX = layout.edgeX[0].roundToInt()
        for (i in 0 until n) {
            val x1 = prevX
            val x2 = layout.edgeX[i + 1].roundToInt()
            prevX = x2
            if (x2 <= x1) continue
            val half = max(layout.halfHeight[i], layout.halfHeight[i + 1])
            if (half > maxHalf) maxHalf = half
            val y1 = floor(cy - half).toInt()
            val y2 = ceil(cy + half).toInt()
            // Source columns use the same rounding as the destination, so a flat card is an exact copy.
            val sx1 = (i * iw / n.toFloat()).roundToInt()
            val sx2 = ((i + 1) * iw / n.toFloat()).roundToInt()
            g.drawImage(img, x1, y1, x2, y2, sx1, 0, sx2, ih, null)
            val shade = (layout.shade[i] * 255f).roundToInt()
            if (shade > 2) {
                g.color = Color(0, 0, 0, shade.coerceAtMost(255))
                g.fillRect(x1, y1, x2 - x1, y2 - y1)
            }
        }
        val left = layout.edgeX[0].roundToInt().toFloat()
        val right = layout.edgeX[n].roundToInt().toFloat()
        val outer = maxHalf + 2f
        if (right > left && abs(layout.halfHeight[0] - layout.halfHeight[n]) > 0.25f) {
            val wedges = Path2D.Float().apply {
                moveTo(left, cy - outer)
                lineTo(right, cy - outer)
                lineTo(right, cy - layout.halfHeight[n])
                lineTo(left, cy - layout.halfHeight[0])
                closePath()
                moveTo(left, cy + outer)
                lineTo(right, cy + outer)
                lineTo(right, cy + layout.halfHeight[n])
                lineTo(left, cy + layout.halfHeight[0])
                closePath()
            }
            val oldAa = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.paint = backdrop
            g.fill(wedges)
            if (oldAa != null) g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAa)
        }
    }

    // ------------------------------------------------------------------ Tremor

    private fun shakeCut(g: Graphics2D, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        val pose = TransitionMath.shake(p)
        drawShakePose(g, if (p < 0.5f) frameA else frameB, w, h, pose, 1f)
        val env = TransitionMath.cutBell(p)
        if (env > 0.05f) {
            // The faint motion-blur ghost does not need bilinear filtering.
            val oldInterp = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            val gp = TransitionMath.shakeGhostProgress(p)
            drawShakePose(g, if (gp < 0.5f) frameA else frameB, w, h, TransitionMath.shake(gp), 0.38f * env)
            if (oldInterp != null) g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterp)
        }
        if (pose.flash > 0.01f) {
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, pose.flash.coerceIn(0f, 1f))
            g.color = Color.WHITE
            g.fillRect(0, 0, w, h)
        }
    }

    private fun drawShakePose(g: Graphics2D, img: BufferedImage, w: Int, h: Int, pose: TransitionMath.ShakePose, alpha: Float) {
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.004f) return
        val base = g.transform
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a)
        g.translate(w * (0.5 + pose.offsetX), h * (0.5 + pose.offsetY))
        g.rotate(Math.toRadians(pose.rotationDeg.toDouble()))
        g.scale(pose.scale.toDouble(), pose.scale.toDouble())
        g.translate(-w * 0.5, -h * 0.5)
        g.drawImage(img, 0, 0, w, h, null)
        g.transform = base
    }

    // ------------------------------------------------------------------ Relógio / Íris Coração

    private fun clockWipe(g: Graphics2D, s: Scratch, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        val sweep = TransitionMath.clockSweepDegrees(p)
        when {
            sweep <= 0.05f -> drawScaled(g, frameA, w, h, 1f, 1f)
            sweep >= 359.95f -> drawScaled(g, frameB, w, h, 1f, 1f)
            else -> {
                val r = hypot(w.toDouble(), h.toDouble())
                val arc = Arc2D.Double(w * 0.5 - r, h * 0.5 - r, r * 2.0, r * 2.0, 90.0, -sweep.toDouble(), Arc2D.PIE)
                maskedReveal(g, s, frameA, frameB, w, h, arc)
            }
        }
    }

    private fun heartIris(g: Graphics2D, s: Scratch, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        val scale = TransitionMath.heartScale(p, s.heartCoverScale(w, h))
        if (scale < 0.5f) {
            drawScaled(g, frameA, w, h, 1f, 1f)
            return
        }
        if (p >= 1f) {
            drawScaled(g, frameB, w, h, 1f, 1f)
            return
        }
        val outline = s.heartOutline
        val cx = w * 0.5f
        val cy = h * 0.5f
        val path = Path2D.Float()
        path.moveTo(cx + outline[0] * scale, cy + outline[1] * scale)
        var i = 2
        while (i < outline.size) {
            path.lineTo(cx + outline[i] * scale, cy + outline[i + 1] * scale)
            i += 2
        }
        path.closePath()
        maskedReveal(g, s, frameA, frameB, w, h, path)
    }

    // ------------------------------------------------------------------ Persianas

    private fun blinds(g: Graphics2D, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        drawScaled(g, frameB, w, h, 1f, 1f)
        g.composite = AlphaComposite.SrcOver
        val n = TransitionMath.blindsSlatCount(w, h)
        val iw = frameA.width
        val ih = frameA.height
        for (i in 0 until n) {
            val t = TransitionMath.blindsSlatProgress(i, n, p)
            if (t >= 0.999f) continue
            val y0 = i * h / n
            val y1 = (i + 1) * h / n
            val visible = (y1 - y0) * (1f - t)
            val mid = (y0 + y1) * 0.5f
            val dy1 = (mid - visible * 0.5f).roundToInt()
            val dy2 = (mid + visible * 0.5f).roundToInt()
            if (dy2 <= dy1) continue
            g.drawImage(frameA, 0, dy1, w, dy2, 0, i * ih / n, iw, (i + 1) * ih / n, null)
            val shade = (t * 0.55f * 255f).roundToInt()
            if (shade > 2) {
                g.color = Color(0, 0, 0, shade.coerceAtMost(255))
                g.fillRect(0, dy1, w, dy2 - dy1)
            }
        }
    }

    // ------------------------------------------------------------------ Abrir ao Meio

    private fun splitReveal(g: Graphics2D, frameA: BufferedImage, frameB: BufferedImage, w: Int, h: Int, p: Float) {
        drawScaled(g, frameB, w, h, TransitionMath.splitIncomingScale(p), 1f)
        val half = w / 2
        val off = (TransitionMath.splitOffset(p) * half).roundToInt()
        if (off >= half) return
        g.composite = AlphaComposite.SrcOver
        val iw = frameA.width
        val ih = frameA.height
        g.drawImage(frameA, -off, 0, half - off, h, 0, 0, iw / 2, ih, null)
        g.drawImage(frameA, half + off, 0, w + off, h, iw / 2, 0, iw, ih, null)

        val shadowAlpha = (0.6f * (1f - TransitionMath.smoothstep(0.75f, 1f, p)) * 255f).roundToInt()
        val shadowW = max(2f, w * 0.06f)
        if (off > 0 && shadowAlpha > 2) {
            val dark = Color(0, 0, 0, shadowAlpha)
            val clear = Color(0, 0, 0, 0)
            val leftEdge = (half - off).toFloat()
            val rightEdge = (half + off).toFloat()
            g.paint = GradientPaint(leftEdge, 0f, dark, leftEdge + shadowW, 0f, clear)
            g.fill(java.awt.geom.Rectangle2D.Float(leftEdge, 0f, minOf(shadowW, rightEdge - leftEdge), h.toFloat()))
            g.paint = GradientPaint(rightEdge, 0f, dark, rightEdge - shadowW, 0f, clear)
            val start = maxOf(leftEdge, rightEdge - shadowW)
            g.fill(java.awt.geom.Rectangle2D.Float(start, 0f, rightEdge - start, h.toFloat()))
        }
    }
}
