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

    /** Shape of the halo: everything except its colour and strength. */
    private data class GlowShapeKey(
        val lines: List<String>,
        val fontName: String,
        val fontStyle: Int,
        val fontPx: Float,
        val alignment: TextAlignOption,
        val strokePx: Float
    )

    private data class GlowTintKey(val shape: GlowShapeKey, val glowArgb: Long)

    /**
     * White (colour-independent) blurred coverage before gain, already at sprite size, one alpha byte
     * per pixel. Blur is linear, so tinting it afterwards gives the same halo as blurring coloured
     * glyphs: the Rainbow loop only re-tints (one pass), it never re-rasterizes, re-blurs or re-scales.
     */
    private class GlowCoverage(val wideA: ByteArray, val tightA: ByteArray, val w: Int, val h: Int) {
        val bytes: Long get() = wideA.size.toLong() + tightA.size.toLong()
    }

    private class GlowSprite(val image: BufferedImage, val originX: Int, val originY: Int) {
        val bytes: Long get() = image.width.toLong() * image.height * 4L
    }

    /** LRU bounded by pixel bytes (not entry count), so 4K titles can't pin hundreds of MB. */
    /** Bumped once per composed frame (preview or export) by [beginFrame]. */
    private val frameGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Call at the start of every composed frame. Sprites used by the frame being drawn are never evicted to
     * make room for another sprite of the same frame, so several big titles on screen don't push each
     * other out and get rebuilt every frame.
     */
    fun beginFrame() {
        frameGeneration.incrementAndGet()
    }

    /**
     * LRU cache bounded by bytes. An entry used in the current frame is never evicted for a newcomer; a
     * newcomer that doesn't fit next to them is simply not cached (recomputed next frame, as before).
     */
    private class ByteBoundedLru<K : Any, V : Any>(
        private val budgetBytes: Long,
        private val generation: java.util.concurrent.atomic.AtomicLong,
        private val sizeOf: (V) -> Long
    ) {
        private class Entry<V>(val value: V, val bytes: Long, var lastUsedGen: Long)
        private val map = LinkedHashMap<K, Entry<V>>(32, 0.75f, true)
        private var totalBytes = 0L

        @Synchronized
        fun get(key: K): V? = map[key]?.let { e ->
            e.lastUsedGen = generation.get()
            e.value
        }

        @Synchronized
        fun put(key: K, value: V) {
            val size = sizeOf(value)
            if (size > budgetBytes) return // larger than the whole budget: never pinned
            val gen = generation.get()
            map.remove(key)?.let { totalBytes -= it.bytes }
            // Give up before evicting anything if the newcomer can't fit next to this frame's entries:
            // otherwise it would throw out entries the rest of this frame is about to draw, for nothing.
            val pinnedBytes = map.values.sumOf { if (it.lastUsedGen == gen) it.bytes else 0L }
            if (pinnedBytes + size > budgetBytes) return
            val it = map.entries.iterator() // least recently used first
            while (totalBytes + size > budgetBytes && it.hasNext()) {
                val e = it.next()
                if (e.value.lastUsedGen == gen) continue // drawn in this frame: keep it
                totalBytes -= e.value.bytes
                it.remove()
            }
            map[key] = Entry(value, size, gen)
            totalBytes += size
        }
    }

    // At 4K a 2-line 72 sp title is a ~25 MB tinted sprite and a 3-line 110 sp one ~75 MB; coverage is
    // half that. One big static title stays a single drawImage per frame, and a second one that doesn't fit
    // next to it is re-tinted from its cached coverage instead of evicting the first.
    private val glowShapeCache = ByteBoundedLru<GlowShapeKey, GlowCoverage>(128L * 1024 * 1024, frameGeneration) { it.bytes }
    private val glowTintCache = ByteBoundedLru<GlowTintKey, GlowSprite>(96L * 1024 * 1024, frameGeneration) { it.bytes }

    /**
     * Draws the blurred neon halo behind the letters, in the current transform/composite of [g].
     * The blurred shape is cached per text/font and the tinted halo per colour, so animated text
     * (including the Rainbow loop, which changes the colour every frame) stays cheap. Pass
     * [cacheTint] = false when the colour changes every frame: that tint would never be reused.
     */
    fun drawTextGlow(
        g: Graphics2D,
        style: TextStyleConfig,
        font: Font,
        fm: FontMetrics,
        lines: List<String>,
        maxLineW: Int,
        totalH: Int,
        strokePx: Float,
        cacheTint: Boolean = true
    ) {
        val glowA = ((style.glowColorArgb ushr 24) and 0xFF).toInt()
        if (glowA <= 0) return
        val shapeKey = GlowShapeKey(lines, font.fontName, font.style, font.size2D, style.alignment, strokePx)
        val tintKey = GlowTintKey(shapeKey, style.glowColorArgb)
        val sprite = glowTintCache.get(tintKey) ?: run {
            val coverage = glowShapeCache.get(shapeKey)
                ?: buildGlowCoverage(style.alignment, font, fm, lines, maxLineW, totalH, strokePx).also { glowShapeCache.put(shapeKey, it) }
            tintGlow(coverage, style.glowColorArgb).also { if (cacheTint) glowTintCache.put(tintKey, it) }
        }
        g.drawImage(sprite.image, -sprite.originX, -sprite.originY, null)
    }

    private fun buildGlowCoverage(
        alignment: TextAlignOption,
        font: Font,
        fm: FontMetrics,
        lines: List<String>,
        maxLineW: Int,
        totalH: Int,
        strokePx: Float
    ): GlowCoverage {
        val fontPx = font.size2D
        val rWide = max(2f, fontPx * GLOW_WIDE_PER_FONT_PX)
        val rTight = max(1f, fontPx * GLOW_TIGHT_PER_FONT_PX)
        val margin = ceil(rWide * 2.2f + strokePx).toInt() + 2
        val w = maxLineW + margin * 2
        val h = totalH + margin * 2

        val (shape, sg) = newSprite(w, h)
        sg.translate(w / 2.0, h / 2.0)
        sg.font = font
        sg.color = Color.WHITE
        val frc = sg.fontRenderContext
        val ascent = fm.ascent
        val lineHeight = fm.height
        lines.forEachIndexed { i, line ->
            val lw = fm.stringWidth(line)
            val x = when (alignment) {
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
        return GlowCoverage(alphaAtSize(wide, w, h), alphaAtSize(tight, w, h), w, h)
    }

    /** Scales a (possibly downscaled) white premultiplied sprite back to [w]x[h] and keeps only alpha. */
    private fun alphaAtSize(src: BufferedImage, w: Int, h: Int): ByteArray {
        val full = if (src.width == w && src.height == h) src else {
            val (img, g) = newSprite(w, h)
            g.drawImage(src, 0, 0, w, h, null)
            g.dispose()
            img
        }
        val px = pixels(full)
        return ByteArray(w * h) { i -> (px[i] ushr 24).toByte() }
    }

    /**
     * Tints both halo layers with the glow colour, applies the same saturating gain as
     * [OverlayFxPixels.gainPremultiplied] (wide x1.5, tight x2.2, times the glow strength) and
     * composites tight over wide, all in one pass into a new premultiplied sprite.
     */
    private fun tintGlow(coverage: GlowCoverage, glowArgb: Long): GlowSprite {
        val strength = ((glowArgb ushr 24) and 0xFF).toInt() / 255f
        val r = ((glowArgb ushr 16) and 0xFF).toInt()
        val gr = ((glowArgb ushr 8) and 0xFF).toInt()
        val b = (glowArgb and 0xFF).toInt()
        val gainWide = (1.5f * strength * 256f).roundToInt().coerceAtLeast(0)
        val gainTight = (2.2f * strength * 256f).roundToInt().coerceAtLeast(0)
        val w = coverage.w
        val h = coverage.h
        // The tinted, gained colour of each layer depends only on its coverage byte: 256-entry tables.
        val lutWide = IntArray(256) { c -> tintedGained(c, r, gr, b, gainWide) }
        val lutTight = IntArray(256) { c -> tintedGained(c, r, gr, b, gainTight) }
        val (out, og) = newSprite(w, h)
        og.dispose()
        val dp = pixels(out)
        val wideA = coverage.wideA
        val tightA = coverage.tightA
        for (i in 0 until w * h) {
            val aw = wideA[i].toInt() and 0xFF
            val at = tightA[i].toInt() and 0xFF
            if (at == 0) {
                if (aw != 0) dp[i] = lutWide[aw]
                continue
            }
            val t = lutTight[at]
            val ta = t ushr 24
            if (aw == 0 || ta == 255) {
                dp[i] = t
                continue
            }
            // tight SRC_OVER wide (premultiplied)
            val wv = lutWide[aw]
            val inv = 255 - ta
            val oa = ta + div255((wv ushr 24) * inv)
            val orr = ((t shr 16) and 0xFF) + div255(((wv shr 16) and 0xFF) * inv)
            val ogg = ((t shr 8) and 0xFF) + div255(((wv shr 8) and 0xFF) * inv)
            val obb = (t and 0xFF) + div255((wv and 0xFF) * inv)
            dp[i] = (oa shl 24) or (orr shl 16) or (ogg shl 8) or obb
        }
        return GlowSprite(out, w / 2, h / 2)
    }

    /** White coverage [c] tinted with (r, g, b) then gained like [OverlayFxPixels.gainPremultiplied]. */
    private fun tintedGained(c: Int, r: Int, g: Int, b: Int, gain256: Int): Int {
        if (c == 0) return 0
        val a = min(255, (c * gain256) shr 8)
        val cr = min(a, (div255(c * r) * gain256) shr 8)
        val cg = min(a, (div255(c * g) * gain256) shr 8)
        val cb = min(a, (div255(c * b) * gain256) shr 8)
        return (a shl 24) or (cr shl 16) or (cg shl 8) or cb
    }

    /** Rounded v / 255 for v in 0..65025. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun div255(v: Int): Int {
        val t = v + 128
        return (t + (t shr 8)) shr 8
    }

    private fun copyOf(src: BufferedImage): BufferedImage {
        val (dst, g) = newSprite(src.width, src.height)
        g.drawImage(src, 0, 0, null)
        g.dispose()
        return dst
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
            drawTextContent(g, colored, canvasW, alpha, anim.letterPopRatio, cacheGlowTint = anim.hueShiftDeg == 0f)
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
        drawTextContent(sg, colored, canvasW, 1f, anim.letterPopRatio, cacheGlowTint = anim.hueShiftDeg == 0f)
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
    private fun drawTextContent(
        g: Graphics2D,
        style: TextStyleConfig,
        canvasW: Int,
        alpha: Float,
        letterPop: Float,
        cacheGlowTint: Boolean = true
    ) {
        if (letterPop >= 0.999f) {
            DesktopFrameCompositor.drawStyledText(g, style, canvasW, alpha, cacheGlowTint)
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
                            alpha * OverlayAnimFxMath.letterPopAlpha(p),
                            cacheGlowTint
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
