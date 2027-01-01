package com.edipro.desktop.media

import com.edipro.desktop.fonts.DesktopFontCatalog
import com.edipro.videoeditor.ai.OverlayFxPixels
import com.edipro.videoeditor.model.EvaluatedOverlayAnim
import com.edipro.videoeditor.model.OverlayAnimFxMath
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.needsPixelFx
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Desktop (Java2D) renderer for the extended overlay animations and the neon text glow:
 * blur in/out, wipe reveal, letter-by-letter pop, RGB split glitch and rainbow hue.
 * Preview and MP4 export both go through here, so what you see is what gets exported.
 */
object DesktopOverlayFx {

    private const val TEXT_BLUR_PER_FONT_PX = 0.3f
    private const val TEXT_SPLIT_PER_FONT_PX = 0.12f
    private const val GLOW_WIDE_PER_FONT_PX = 0.32f
    private const val GLOW_TIGHT_PER_FONT_PX = 0.09f
    private const val MEDIA_BLUR_PER_LONG_EDGE = 0.05f
    private const val MEDIA_SPLIT_PER_WIDTH = 0.02f

    /** Same metrics and block geometry as [DesktopFrameCompositor.drawStyledText]. */
    private class TextBlock(
        val font: Font,
        val fm: FontMetrics,
        val lines: List<String>,
        val lineHeight: Int,
        val maxLineW: Int,
        val totalH: Int,
        val padH: Int,
        val padV: Int
    ) {
        val fontPx: Float get() = font.size2D
        val blockW: Int get() = maxLineW + padH * 2
        val blockH: Int get() = totalH + padV * 2

        fun lineX(line: String, alignment: TextAlignOption): Float {
            val lw = fm.stringWidth(line)
            return when (alignment) {
                TextAlignOption.LEFT -> -maxLineW / 2f
                TextAlignOption.CENTER -> -lw / 2f
                TextAlignOption.RIGHT -> maxLineW / 2f - lw
            }
        }

        fun lineBaseline(index: Int): Float = -totalH / 2f + fm.ascent + index * lineHeight
    }

    private fun measure(g: Graphics2D, style: TextStyleConfig, canvasW: Int): TextBlock {
        val scaleFactor = (canvasW / 360f).coerceAtLeast(1f)
        val font = DesktopFontCatalog.getAwtFont(style.fontId, style.fontSizeSp * scaleFactor, style.isBold, style.isItalic)
        val fm = g.getFontMetrics(font)
        val lines = style.text.ifBlank { " " }.split("\n")
        val maxLineW = lines.maxOfOrNull { fm.stringWidth(it) } ?: 10
        return TextBlock(
            font = font,
            fm = fm,
            lines = lines,
            lineHeight = fm.height,
            maxLineW = maxLineW,
            totalH = fm.height * lines.size,
            padH = (12f * scaleFactor).roundToInt(),
            padV = (7f * scaleFactor).roundToInt()
        )
    }

    private fun newSprite(w: Int, h: Int): Pair<BufferedImage, Graphics2D> {
        val img = BufferedImage(w.coerceAtLeast(1), h.coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB_PRE)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        return img to g
    }

    private fun pixels(img: BufferedImage): IntArray = (img.raster.dataBuffer as DataBufferInt).data

    /**
     * Blurs a premultiplied sprite. Big radii are blurred on a downscaled copy (the blur removes
     * that detail anyway), so the returned image may be smaller: always draw it into the original bounds.
     */
    private fun blurred(src: BufferedImage, radiusPx: Float): BufferedImage {
        if (radiusPx < 0.6f) return src
        val factor = if (radiusPx > 6f) (6f / radiusPx).coerceAtLeast(0.15f) else 1f
        val work = if (factor < 1f) {
            val (small, sg) = newSprite(
                (src.width * factor).roundToInt().coerceAtLeast(1),
                (src.height * factor).roundToInt().coerceAtLeast(1)
            )
            sg.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            sg.drawImage(src, 0, 0, small.width, small.height, null)
            sg.dispose()
            small
        } else src
        val r = (radiusPx * factor).roundToInt().coerceAtLeast(1)
        OverlayFxPixels.boxBlurPremultiplied(pixels(work), work.width, work.height, r)
        return work
    }

    // ---------------------------------------------------------------------------------------
    // Neon glow (TextStyleConfig.glowColorArgb), hooked into DesktopFrameCompositor.drawStyledText
    // ---------------------------------------------------------------------------------------

    private data class GlowKey(
        val lines: List<String>,
        val fontName: String,
        val fontStyle: Int,
        val fontPx: Float,
        val alignment: TextAlignOption,
        val strokePx: Float,
        val glowArgb: Long
    )

    private class GlowSprite(val image: BufferedImage, val originX: Int, val originY: Int)

    private const val GLOW_CACHE_MAX = 24
    private val glowCache = object : LinkedHashMap<GlowKey, GlowSprite>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<GlowKey, GlowSprite>?): Boolean = size > GLOW_CACHE_MAX
    }

    /**
     * Draws the blurred neon halo behind the letters, in the current transform/composite of [g].
     * The halo is rasterized once per text/style and cached, so animated text stays cheap.
     */
    fun drawTextGlow(
        g: Graphics2D,
        style: TextStyleConfig,
        font: Font,
        fm: FontMetrics,
        lines: List<String>,
        maxLineW: Int,
        totalH: Int,
        strokePx: Float
    ) {
        val glowA = ((style.glowColorArgb ushr 24) and 0xFF).toInt()
        if (glowA <= 0) return
        val key = GlowKey(lines, font.fontName, font.style, font.size2D, style.alignment, strokePx, style.glowColorArgb)
        val sprite = synchronized(glowCache) { glowCache[key] } ?: buildGlow(style, font, fm, lines, maxLineW, totalH, strokePx).also {
            synchronized(glowCache) { glowCache[key] = it }
        }
        g.drawImage(sprite.image, -sprite.originX, -sprite.originY, null)
    }

    private fun buildGlow(
        style: TextStyleConfig,
        font: Font,
        fm: FontMetrics,
        lines: List<String>,
        maxLineW: Int,
        totalH: Int,
        strokePx: Float
    ): GlowSprite {
        val fontPx = font.size2D
        val rWide = max(2f, fontPx * GLOW_WIDE_PER_FONT_PX)
        val rTight = max(1f, fontPx * GLOW_TIGHT_PER_FONT_PX)
        val margin = ceil(rWide * 2.2f + strokePx).toInt() + 2
        val w = maxLineW + margin * 2
        val h = totalH + margin * 2
        val glowA = ((style.glowColorArgb ushr 24) and 0xFF).toInt()
        val glowColor = Color(
            ((style.glowColorArgb ushr 16) and 0xFF).toInt(),
            ((style.glowColorArgb ushr 8) and 0xFF).toInt(),
            (style.glowColorArgb and 0xFF).toInt()
        )

        val (shape, sg) = newSprite(w, h)
        sg.translate(w / 2.0, h / 2.0)
        sg.font = font
        sg.color = glowColor
        val frc = sg.fontRenderContext
        val ascent = fm.ascent
        val lineHeight = fm.height
        lines.forEachIndexed { i, line ->
            val lw = fm.stringWidth(line)
            val x = when (style.alignment) {
                TextAlignOption.LEFT -> -maxLineW / 2f
                TextAlignOption.CENTER -> -lw / 2f
                TextAlignOption.RIGHT -> maxLineW / 2f - lw
            }
            val y = -totalH / 2f + ascent + i * lineHeight
            sg.drawString(line, x, y)
            if (strokePx > 0.1f) {
                sg.stroke = BasicStroke(strokePx, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                sg.draw(font.createGlyphVector(frc, line).getOutline(x, y))
            }
        }
        sg.dispose()

        val wide = blurred(copyOf(shape), rWide)
        val tight = blurred(shape, rTight)
        val strength = glowA / 255f
        gainImage(wide, 1.5f * strength)
        gainImage(tight, 2.2f * strength)

        val (out, og) = newSprite(w, h)
        og.drawImage(wide, 0, 0, w, h, null)
        og.drawImage(tight, 0, 0, w, h, null)
        og.dispose()
        return GlowSprite(out, w / 2, h / 2)
    }

    private fun copyOf(src: BufferedImage): BufferedImage {
        val (dst, g) = newSprite(src.width, src.height)
        g.drawImage(src, 0, 0, null)
        g.dispose()
        return dst
    }

    private fun gainImage(img: BufferedImage, gain: Float) {
        OverlayFxPixels.gainPremultiplied(pixels(img), img.width * img.height, gain)
    }

    // ---------------------------------------------------------------------------------------
    // Animated text
    // ---------------------------------------------------------------------------------------

    /**
     * Draws a text overlay centered at the origin of [g] with every animation property applied.
     * Falls back to the plain [DesktopFrameCompositor.drawStyledText] path when nothing extra is active.
     */
    fun drawAnimatedText(
        g: Graphics2D,
        style: TextStyleConfig,
        canvasW: Int,
        alpha: Float,
        anim: EvaluatedOverlayAnim
    ) {
        val colored = if (anim.hueShiftDeg != 0f) {
            style.copy(
                textColorArgb = OverlayFxPixels.rainbowizeArgb(style.textColorArgb, anim.hueShiftDeg),
                glowColorArgb = if (((style.glowColorArgb ushr 24) and 0xFF) > 0L) {
                    OverlayFxPixels.rainbowizeArgb(style.glowColorArgb, anim.hueShiftDeg)
                } else style.glowColorArgb
            )
        } else style

        if (!anim.needsPixelFx) {
            drawTextContent(g, colored, canvasW, alpha, anim.letterPopRatio)
            return
        }

        val block = measure(g, colored, canvasW)
        val fontPx = block.fontPx
        val blurPx = anim.blurAmount * fontPx * TEXT_BLUR_PER_FONT_PX
        val splitPx = (anim.rgbSplit * fontPx * TEXT_SPLIT_PER_FONT_PX).roundToInt()
        val scaleFactor = (canvasW / 360f).coerceAtLeast(1f)
        val glowMargin = if (((colored.glowColorArgb ushr 24) and 0xFF) > 0L) fontPx * GLOW_WIDE_PER_FONT_PX * 2.2f else 0f
        val margin = ceil(blurPx * 2f + glowMargin + colored.strokeWidthDp * scaleFactor * 1.4f + 3f * scaleFactor).toInt() + splitPx + 2
        val w = block.blockW + margin * 2
        val h = block.blockH + margin * 2

        val (sprite, sg) = newSprite(w, h)
        sg.translate(w / 2.0, h / 2.0)
        drawTextContent(sg, colored, canvasW, 1f, anim.letterPopRatio)
        sg.dispose()

        var working = sprite
        if (splitPx > 0) {
            val (split, splitG) = newSprite(w, h)
            splitG.dispose()
            OverlayFxPixels.rgbSplitPremultiplied(pixels(working), pixels(split), w, h, splitPx)
            working = split
        }
        if (anim.revealFraction < 0.999f) {
            val feather = max(2, (block.blockW * 0.08f).roundToInt())
            OverlayFxPixels.revealFromLeftPremultiplied(
                pixels(working), w, h, anim.revealFraction, feather,
                x0 = margin, x1 = w - margin
            )
        }
        val finalImg = blurred(working, blurPx)

        val oldComp = g.composite
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
        g.drawImage(finalImg, -w / 2, -h / 2, w, h, null)
        g.composite = oldComp
    }

    /** Plain text or the letter-by-letter pop, drawn directly into [g]. */
    private fun drawTextContent(g: Graphics2D, style: TextStyleConfig, canvasW: Int, alpha: Float, letterPop: Float) {
        if (letterPop >= 0.999f) {
            DesktopFrameCompositor.drawStyledText(g, style, canvasW, alpha)
            return
        }
        if (letterPop <= 0.001f) return
        val block = measure(g, style, canvasW)

        if (((style.backgroundColorArgb ushr 24) and 0xFF) > 0L) {
            // Only the background pill: transparent ink, no stroke, shadow or glow.
            DesktopFrameCompositor.drawStyledText(
                g,
                style.copy(textColorArgb = 0L, strokeWidthDp = 0f, shadowEnabled = false, glowColorArgb = 0L),
                canvasW,
                alpha * min(1f, letterPop * 4f)
            )
        }

        val count = block.lines.sumOf { line -> line.codePointCount(0, line.length) }
        val letterStyle = style.copy(backgroundColorArgb = 0L, alignment = TextAlignOption.CENTER)
        val saved = AffineTransform(g.transform)
        var letterIndex = 0
        block.lines.forEachIndexed { li, line ->
            val x0 = block.lineX(line, style.alignment)
            val centerY = -block.totalH / 2f + li * block.lineHeight + block.lineHeight / 2f
            var i = 0
            while (i < line.length) {
                val cpLen = Character.charCount(line.codePointAt(i))
                val glyph = line.substring(i, i + cpLen)
                val p = OverlayAnimFxMath.letterPopProgress(letterPop, letterIndex, count)
                letterIndex++
                if (p > 0f && glyph.isNotBlank()) {
                    val prefixW = block.fm.stringWidth(line.substring(0, i))
                    val cw = block.fm.stringWidth(glyph)
                    val s = OverlayAnimFxMath.letterPopScale(p).toDouble()
                    if (s > 0.01) {
                        g.translate((x0 + prefixW + cw / 2f).toDouble(), centerY.toDouble())
                        g.scale(s, s)
                        DesktopFrameCompositor.drawStyledText(
                            g,
                            letterStyle.copy(text = glyph),
                            canvasW,
                            alpha * OverlayAnimFxMath.letterPopAlpha(p)
                        )
                        g.transform = saved
                    }
                }
                i += cpLen
            }
        }
        g.transform = saved
    }

    // ---------------------------------------------------------------------------------------
    // Animated photo / video overlays
    // ---------------------------------------------------------------------------------------

    fun mediaNeedsFx(anim: EvaluatedOverlayAnim): Boolean = anim.needsPixelFx || anim.hueShiftDeg != 0f

    /**
     * Draws [src] centered at the origin into a [dw] x [dh] box with blur / RGB split / wipe / hue.
     * [displayScale] is the absolute on-canvas scale so the work is done at display resolution only.
     */
    fun drawAnimatedMedia(
        g: Graphics2D,
        src: BufferedImage,
        dw: Int,
        dh: Int,
        alpha: Float,
        anim: EvaluatedOverlayAnim,
        displayScale: Float
    ) {
        val scale = displayScale.coerceIn(0.05f, 4f)
        val targetW = min(src.width, max(8, (dw * scale).roundToInt()))
        val targetH = min(src.height, max(8, (dh * scale).roundToInt()))
        val longEdge = max(targetW, targetH)
        val blurPx = anim.blurAmount * longEdge * MEDIA_BLUR_PER_LONG_EDGE
        val splitPx = (anim.rgbSplit * targetW * MEDIA_SPLIT_PER_WIDTH).roundToInt()
        val margin = ceil(blurPx * 2f).toInt() + splitPx
        val w = targetW + margin * 2
        val h = targetH + margin * 2

        val (sprite, sg) = newSprite(w, h)
        sg.drawImage(src, margin, margin, targetW, targetH, null)
        sg.dispose()

        var working = sprite
        if (anim.hueShiftDeg != 0f) {
            OverlayFxPixels.hueRotateInPlace(pixels(working), w * h, anim.hueShiftDeg)
        }
        if (splitPx > 0) {
            val (split, splitG) = newSprite(w, h)
            splitG.dispose()
            OverlayFxPixels.rgbSplitPremultiplied(pixels(working), pixels(split), w, h, splitPx)
            working = split
        }
        if (anim.revealFraction < 0.999f) {
            val feather = max(2, (targetW * 0.08f).roundToInt())
            OverlayFxPixels.revealFromLeftPremultiplied(
                pixels(working), w, h, anim.revealFraction, feather,
                x0 = margin, x1 = w - margin
            )
        }
        val finalImg = blurred(working, blurPx)

        // Margins are expressed in sprite pixels; convert them back to the dw x dh box.
        val kx = dw.toDouble() / targetW
        val ky = dh.toDouble() / targetH
        val outW = (w * kx).roundToInt()
        val outH = (h * ky).roundToInt()
        val oldComp = g.composite
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
        g.drawImage(finalImg, -outW / 2, -outH / 2, outW, outH, null)
        g.composite = oldComp
    }

    /** True when an on-canvas axis scale is so small that Java2D would get a singular transform. */
    fun isCollapsed(sx: Double, sy: Double): Boolean = abs(sx) < 0.004 || abs(sy) < 0.004
}
