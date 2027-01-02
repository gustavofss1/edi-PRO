package com.edipro.desktop.media

import com.edipro.desktop.fonts.DesktopFontCatalog
import com.edipro.videoeditor.ai.AutoReframeMath
import com.edipro.videoeditor.ai.EnhanceImageMath
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.model.Affine2D
import com.edipro.videoeditor.model.ClipPlacement
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.ColorManagementConfig
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.model.ExportOptionsMath
import com.edipro.videoeditor.model.ExportTimeRange
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeCameraPose
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.ReversePlaybackMath
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEnhanceData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.BufferedOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * FFmpeg filter that turns the compositor's RGB frames into limited-range BT.709 YUV, matching the bt709 tags the
 * export writes (without it swscale converts with BT.601 and a BT.709 player shifts every colour).
 */
internal const val RGB_TO_BT709_YUV = "scale=out_color_matrix=bt709:out_range=tv"

/**
 * Pixel-accurate frame-by-frame compositing helper & FFmpeg MP4 exporter for Zorin OS Desktop.
 * Supports every EdiPRO effect identically to Android:
 *  - Cutout (transparent/chroma/custom scenario/blur)
 *  - RIFE 30/60/120fps frames
 *  - AI 3D Relight (Depth Anything V2 surface normal lighting + keyframes)
 *  - Color Studio (4x5 matrix + 3x3 Unsharp Mask sharpening + cinematic vignette) + AI Super-Resolution
 *  - AI Auto-Reframe gimbal focus crop (zero black bars)
 *  - Dynamic Layer Overlays (Video, Photo, Styled Text / Auto Captions with all 90 Google Fonts)
 *  - Full 48 kHz stereo mixed audio (3-level volume keyframes, SCNet 4 stems, Voice FX, MossFormer2)
 *  - Automatic Intel Quick Sync VA-API (`h264_vaapi`) with graceful fallback to `libx264`
 */
object DesktopFrameCompositor {

    /**
     * 3D relight of one (already oriented) frame. The depth comes from [depthRequest] (frame pair + orientation) or,
     * for older callers, from [depthPngPath] as-is; without a readable depth a synthetic portrait depth is used so the
     * lights still respond, or, with [flatDepthWithoutMap], a flat surface (the light falls off evenly around its
     * position, whatever the picture shows). [lightsOnly] only adds the lights' light (no ambient change, never
     * darker, eased on bright pixels such as a sky), for lights that come from outside the clip's own Luz 3D
     * (particle emitters); with [lightsOnlyWorkingHeight] (> 0) that light is computed at about that many rows when the
     * picture is much larger (a photo shown small) and added back at full resolution. Depth fields are cached and the
     * lighting runs on every core.
     */
    fun renderRelitBufferedImage(
        src: BufferedImage,
        depthPngPath: String?,
        config: RelightData,
        localOutputTimeMs: Long,
        depthRequest: RelightDepthRequest? = null,
        lightsOnly: Boolean = false,
        flatDepthWithoutMap: Boolean = false,
        lightsOnlyWorkingHeight: Int = 0
    ): BufferedImage {
        val argbSrc = DesktopMediaEngine.toArgb(src)
        val w = argbSrc.width
        val h = argbSrc.height
        // The picture's own pixels when it is a plain ARGB image (read only, never written), else a copy.
        val srcPixels = DesktopParticleCompositor.directArgbPixels(argbSrc)
            ?: IntArray(w * h).also { argbSrc.getRGB(0, 0, w, h, it, 0, w) }

        val request = depthRequest ?: depthPngPath?.takeIf { it.isNotBlank() }?.let { RelightDepthRequest(pathA = it) }
        val outPixels = if (lightsOnly && DesktopParticleCompositor.useReducedLight(h, lightsOnlyWorkingHeight)) {
            DesktopParticleCompositor.relightLightsOnlyReduced(
                srcPixels = srcPixels,
                width = w,
                height = h,
                workingHeight = lightsOnlyWorkingHeight,
                request = request,
                flatDepthWithoutMap = flatDepthWithoutMap,
                config = config,
                localOutputTimeMs = localOutputTimeMs
            )
        } else {
            val field = if (request == null && flatDepthWithoutMap) {
                Relight3DRenderer.flatDepthField(w, h)
            } else {
                DesktopRelightDepth.preparedField(
                    request = request,
                    guidePixels = srcPixels,
                    width = w,
                    height = h,
                    reliefStrength = config.reliefStrength
                )
            }
            DesktopRelightDepth.relightParallel(
                srcPixels = srcPixels,
                width = w,
                height = h,
                field = field,
                config = config,
                localOutputTimeMs = localOutputTimeMs,
                lightsOnly = lightsOnly
            ).also { lit ->
                if (lightsOnly) DesktopParticleCompositor.guardHighlights(srcPixels, lit, w, h, flatSurface = request == null)
            }
        }
        return DesktopParticleCompositor.wrapArgb(outPixels, w, h)
    }

    fun renderEnhancedBufferedImage(src: BufferedImage, config: VideoEnhanceData): BufferedImage {
        if (!config.hasColorAdjustments()) return DesktopMediaEngine.toArgb(src)
        val argbSrc = DesktopMediaEngine.toArgb(src)
        val w = argbSrc.width
        val h = argbSrc.height
        val srcPixels = IntArray(w * h)
        argbSrc.getRGB(0, 0, w, h, srcPixels, 0, w)
        val graded = EnhanceImageMath.applyColorGradeAndSharpenPixels(srcPixels, w, h, config)
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        out.setRGB(0, 0, w, h, graded, 0, w)
        return out
    }

    fun applyMaskBufferedImage(src: BufferedImage, mask: MaskConfig): BufferedImage {
        if (!mask.isActive()) return DesktopMediaEngine.toArgb(src)
        val argb = DesktopMediaEngine.toArgb(src)
        val w = argb.width
        val h = argb.height
        val px = IntArray(w * h)
        argb.getRGB(0, 0, w, h, px, 0, w)
        val masked = VisualFxProcessor.applyMaskPixels(px, w, h, mask)
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        out.setRGB(0, 0, w, h, masked, 0, w)
        return out
    }

    fun applyVisualFxBufferedImage(
        src: BufferedImage,
        chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
        relight: RelightData? = null,
        relightDepthPath: String? = null,
        enhance: VideoEnhanceData? = null,
        videoEffect: VideoEffectConfig = VideoEffectConfig(),
        mask: MaskConfig = MaskConfig(),
        localTimeMs: Long = 0L,
        colorManagement: ColorManagementConfig = ColorManagementConfig(),
        relightDepthRequest: RelightDepthRequest? = null,
        relightLightsOnly: Boolean = false,
        relightFlatDepth: Boolean = false,
        relightWorkingHeight: Int = 0
    ): BufferedImage {
        var working = DesktopMediaEngine.toArgb(src)
        // LOG/HDR → Rec.709 + LUT first, so keying, relight and grading all see display-ready color.
        DesktopLutLibrary.prepared(colorManagement)?.let { prep ->
            val w = working.width
            val h = working.height
            val px = IntArray(w * h)
            working.getRGB(0, 0, w, h, px, 0, w)
            val next = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            next.setRGB(0, 0, w, h, prep.apply(px), 0, w)
            working = next
        }
        if (chromaKey.isActive()) {
            val w = working.width
            val h = working.height
            val px = IntArray(w * h)
            working.getRGB(0, 0, w, h, px, 0, w)
            val keyed = VisualFxProcessor.applyChromaKeyPixels(px, w, h, chromaKey)
            val next = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            next.setRGB(0, 0, w, h, keyed, 0, w)
            working = next
        }
        if (relight != null && relight.enabled) {
            working = renderRelitBufferedImage(
                src = working,
                depthPngPath = relightDepthPath,
                config = relight,
                localOutputTimeMs = localTimeMs,
                depthRequest = relightDepthRequest,
                lightsOnly = relightLightsOnly,
                flatDepthWithoutMap = relightFlatDepth,
                lightsOnlyWorkingHeight = relightWorkingHeight
            )
        }
        if (enhance != null && enhance.hasColorAdjustments()) {
            working = renderEnhancedBufferedImage(working, enhance)
        }
        if (videoEffect.isActive() || mask.isActive()) {
            val w = working.width
            val h = working.height
            var px = IntArray(w * h)
            working.getRGB(0, 0, w, h, px, 0, w)
            if (videoEffect.isActive()) {
                px = VisualFxProcessor.applyVideoEffectPixels(px, w, h, videoEffect, localTimeMs)
            }
            if (mask.isActive()) {
                px = VisualFxProcessor.applyMaskPixels(px, w, h, mask)
            }
            val next = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            next.setRGB(0, 0, w, h, px, 0, w)
            working = next
        }
        return working
    }

    fun compositeBlendedFullCanvas(
        dstCanvas: BufferedImage,
        mode: BlendModeType,
        opacity: Float,
        videoEffect: VideoEffectConfig = VideoEffectConfig(),
        mask: MaskConfig = MaskConfig(),
        localTimeMs: Long = 0L,
        drawLayer: (Graphics2D) -> Unit
    ) {
        val w = dstCanvas.width
        val h = dstCanvas.height
        val layerBuf = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val lg = layerBuf.createGraphics()
        try {
            lg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            lg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            lg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            drawLayer(lg)
        } finally {
            lg.dispose()
        }
        var srcPx = IntArray(w * h)
        layerBuf.getRGB(0, 0, w, h, srcPx, 0, w)
        if (videoEffect.isActive()) {
            srcPx = VisualFxProcessor.applyVideoEffectPixels(srcPx, w, h, videoEffect, localTimeMs)
        }
        if (mask.isActive()) {
            srcPx = VisualFxProcessor.applyMaskPixels(srcPx, w, h, mask)
        }
        val dstPx = IntArray(w * h)
        dstCanvas.getRGB(0, 0, w, h, dstPx, 0, w)
        VisualFxProcessor.blendRegionInPlace(dstPx, srcPx, dstPx.size, mode, opacity)
        dstCanvas.setRGB(0, 0, w, h, dstPx, 0, w)
    }

    fun applyCropFlipRotateBufferedImage(
        src: BufferedImage,
        crop: CropRectConfig = CropRectConfig(),
        flipH: Boolean = false,
        flipV: Boolean = false,
        quarterTurns: Int = 0
    ): BufferedImage {
        val turns = ((quarterTurns % 4) + 4) % 4
        if (!crop.isCropped() && !flipH && !flipV && turns == 0) {
            return src
        }
        val argb = DesktopMediaEngine.toArgb(src)
        val w = argb.width.coerceAtLeast(1)
        val h = argb.height.coerceAtLeast(1)
        val px = IntArray(w * h)
        argb.getRGB(0, 0, w, h, px, 0, w)
        val res = VisualFxProcessor.cropAndFlipPixels(
            srcArgb = px,
            srcW = w,
            srcH = h,
            crop = crop,
            flipH = flipH,
            flipV = flipV,
            rotateQuarterTurns = turns
        )
        val out = BufferedImage(res.width, res.height, BufferedImage.TYPE_INT_ARGB)
        out.setRGB(0, 0, res.width, res.height, res.pixels, 0, res.width)
        return out
    }

    fun drawCanvasBackground(
        g: Graphics2D,
        w: Int,
        h: Int,
        bg: CanvasBackgroundConfig,
        sourceFrameForBlur: BufferedImage? = null
    ) {
        when (bg.mode) {
            CanvasBackgroundMode.BLACK -> {
                g.color = Color.BLACK
                g.fillRect(0, 0, w, h)
            }
            CanvasBackgroundMode.COLOR -> {
                g.color = Color(bg.solidColorArgb.toInt(), false)
                g.fillRect(0, 0, w, h)
            }
            CanvasBackgroundMode.GRADIENT -> {
                val smallW = min(256, max(48, w / 4))
                val smallH = min(256, max(48, h / 4))
                val gradPx = VisualFxProcessor.renderGradientBackgroundPixels(
                    width = smallW,
                    height = smallH,
                    startColorArgb = bg.gradientStartArgb,
                    endColorArgb = bg.gradientEndArgb,
                    angleDeg = bg.gradientAngleDeg
                )
                val smallImg = BufferedImage(smallW, smallH, BufferedImage.TYPE_INT_ARGB)
                smallImg.setRGB(0, 0, smallW, smallH, gradPx, 0, smallW)
                g.drawImage(smallImg, 0, 0, w, h, null)
            }
            CanvasBackgroundMode.BLUR -> {
                if (sourceFrameForBlur != null) {
                    val smallSrc = DesktopMediaEngine.downscaleToArgb(sourceFrameForBlur, 220)
                    val sw = smallSrc.width.coerceAtLeast(1)
                    val sh = smallSrc.height.coerceAtLeast(1)
                    val sPx = IntArray(sw * sh)
                    smallSrc.getRGB(0, 0, sw, sh, sPx, 0, sw)
                    val blurBuf = VisualFxProcessor.renderSoftBlurSmall(
                        srcArgb = sPx,
                        srcW = sw,
                        srcH = sh,
                        targetW = w,
                        targetH = h,
                        blurIntensity = bg.blurIntensity
                    )
                    val blurImg = BufferedImage(blurBuf.width, blurBuf.height, BufferedImage.TYPE_INT_ARGB)
                    blurImg.setRGB(0, 0, blurBuf.width, blurBuf.height, blurBuf.pixels, 0, blurBuf.width)
                    g.drawImage(blurImg, 0, 0, w, h, null)
                } else {
                    g.color = Color(20, 25, 35)
                    g.fillRect(0, 0, w, h)
                }
            }
        }
    }

    fun drawCenterCrop(
        g: Graphics2D,
        img: BufferedImage,
        canvasW: Int,
        canvasH: Int,
        reframePose: ReframeCameraPose? = null,
        fitMode: MainClipFitMode = MainClipFitMode.FILL,
        fitPaddingFraction: Float = 0f
    ) {
        val bw = img.width.coerceAtLeast(1).toFloat()
        val bh = img.height.coerceAtLeast(1).toFloat()
        if (reframePose != null) {
            val b = AutoReframeMath.computeFocusDrawBounds(
                srcW = bw,
                srcH = bh,
                dstW = canvasW.toFloat(),
                dstH = canvasH.toFloat(),
                focusX = reframePose.focusX,
                focusY = reframePose.focusY,
                zoom = reframePose.zoom
            )
            g.drawImage(
                img,
                b.left.roundToInt(),
                b.top.roundToInt(),
                (b.right - b.left).roundToInt().coerceAtLeast(1),
                (b.bottom - b.top).roundToInt().coerceAtLeast(1),
                null
            )
        } else if (fitMode == MainClipFitMode.FIT) {
            val pad = fitPaddingFraction.coerceIn(0f, 0.25f)
            val availW = (canvasW * (1f - pad * 2f)).coerceAtLeast(8f)
            val availH = (canvasH * (1f - pad * 2f)).coerceAtLeast(8f)
            val scale = min(availW / bw, availH / bh)
            val drawW = (bw * scale).roundToInt().coerceAtLeast(1)
            val drawH = (bh * scale).roundToInt().coerceAtLeast(1)
            val left = (canvasW - drawW) / 2
            val top = (canvasH - drawH) / 2
            g.drawImage(img, left, top, drawW, drawH, null)
        } else {
            val scale = max(canvasW / bw, canvasH / bh)
            val drawW = (bw * scale).roundToInt()
            val drawH = (bh * scale).roundToInt()
            val left = (canvasW - drawW) / 2
            val top = (canvasH - drawH) / 2
            g.drawImage(img, left, top, drawW, drawH, null)
        }
    }

    fun drawStyledText(
        g: Graphics2D,
        style: TextStyleConfig,
        canvasW: Int,
        alpha: Float,
        cacheGlowTint: Boolean = true
    ) {
        val scaleFactor = (canvasW / 360f).coerceAtLeast(1f)
        val fontPx = style.fontSizeSp * scaleFactor
        val font = DesktopFontCatalog.getAwtFont(style.fontId, fontPx, style.isBold, style.isItalic)
        g.font = font
        val fm = g.fontMetrics
        val lines = style.text.ifBlank { " " }.split("\n")
        val lineHeight = fm.height
        val maxLineW = lines.maxOfOrNull { fm.stringWidth(it) } ?: 10
        val totalH = lineHeight * lines.size
        val padH = (12f * scaleFactor).roundToInt()
        val padV = (7f * scaleFactor).roundToInt()

        val oldComp = g.composite
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))

        // Background pill
        val bgAlpha = ((style.backgroundColorArgb ushr 24) and 0xFF).toInt()
        if (bgAlpha > 0) {
            val r = ((style.backgroundColorArgb ushr 16) and 0xFF).toInt()
            val gr = ((style.backgroundColorArgb ushr 8) and 0xFF).toInt()
            val b = (style.backgroundColorArgb and 0xFF).toInt()
            g.color = Color(r, gr, b, bgAlpha)
            val pill = RoundRectangle2D.Float(
                -maxLineW / 2f - padH,
                -totalH / 2f - padV,
                (maxLineW + padH * 2).toFloat(),
                (totalH + padV * 2).toFloat(),
                10f * scaleFactor,
                10f * scaleFactor
            )
            g.fill(pill)
        }

        val textA = ((style.textColorArgb ushr 24) and 0xFF).toInt()
        val textR = ((style.textColorArgb ushr 16) and 0xFF).toInt()
        val textG = ((style.textColorArgb ushr 8) and 0xFF).toInt()
        val textB = (style.textColorArgb and 0xFF).toInt()
        val textColor = Color(textR, textG, textB, textA)

        val strokeA = ((style.strokeColorArgb ushr 24) and 0xFF).toInt()
        val strokeColor = Color(
            ((style.strokeColorArgb ushr 16) and 0xFF).toInt(),
            ((style.strokeColorArgb ushr 8) and 0xFF).toInt(),
            (style.strokeColorArgb and 0xFF).toInt(),
            strokeA
        )

        if (((style.glowColorArgb ushr 24) and 0xFF) > 0L) {
            val glowStrokePx = if (style.strokeWidthDp > 0.1f && strokeA > 0) style.strokeWidthDp * scaleFactor * 1.4f else 0f
            DesktopOverlayFx.drawTextGlow(g, style, font, fm, lines, maxLineW, totalH, glowStrokePx, cacheGlowTint)
        }

        val frc = g.fontRenderContext
        lines.forEachIndexed { i, line ->
            val lw = fm.stringWidth(line)
            val x = when (style.alignment) {
                TextAlignOption.LEFT -> -maxLineW / 2f
                TextAlignOption.CENTER -> -lw / 2f
                TextAlignOption.RIGHT -> maxLineW / 2f - lw
            }
            val y = -totalH / 2f + fm.ascent + i * lineHeight

            if (style.shadowEnabled) {
                g.color = Color(0, 0, 0, 170)
                g.drawString(line, x + 2.5f * scaleFactor, y + 2.5f * scaleFactor)
            }
            if (style.strokeWidthDp > 0.1f && strokeA > 0) {
                val gv = font.createGlyphVector(frc, line)
                val outline = gv.getOutline(x, y)
                g.color = strokeColor
                g.stroke = BasicStroke(style.strokeWidthDp * scaleFactor * 1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.draw(outline)
            }
            g.color = textColor
            g.drawString(line, x, y)
        }
        g.composite = oldComp
    }

    /**
     * Renders any [ClipTransitionType] blending [frameA] (outgoing) and [frameB] (incoming)
     * across normalized progress [progress] in `0f..1f`.
     */
    fun drawTransition(
        g: Graphics2D,
        frameA: BufferedImage,
        frameB: BufferedImage,
        w: Int,
        h: Int,
        type: ClipTransitionType,
        progress: Float
    ) {
        val p = progress.coerceIn(0f, 1f)
        val e = MotionMath.easeInOutCubic(p)
        val oldComp = g.composite
        val oldClip = g.clip
        val oldTx = AffineTransform(g.transform)

        fun drawImg(img: BufferedImage, alpha: Float = 1f, dx: Double = 0.0, dy: Double = 0.0, scale: Double = 1.0, rotDeg: Double = 0.0) {
            val a = alpha.coerceIn(0f, 1f)
            if (a <= 0.004f) return
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a)
            val tx = AffineTransform(oldTx)
            tx.translate(w * 0.5 + dx, h * 0.5 + dy)
            if (rotDeg != 0.0) tx.rotate(Math.toRadians(rotDeg))
            if (scale != 1.0) tx.scale(scale, scale)
            g.transform = tx
            g.drawImage(img, -w / 2, -h / 2, w, h, null)
            g.transform = oldTx
        }

        try {
            when (type) {
                ClipTransitionType.NONE -> {
                    drawImg(if (p < 0.5f) frameA else frameB, alpha = 1f)
                }
                ClipTransitionType.DISSOLVE -> {
                    drawImg(frameA, alpha = 1f)
                    drawImg(frameB, alpha = e)
                }
                ClipTransitionType.FADE_BLACK -> {
                    g.color = Color.BLACK
                    g.fillRect(0, 0, w, h)
                    if (p < 0.5f) {
                        drawImg(frameA, alpha = 1f - (p * 2f))
                    } else {
                        drawImg(frameB, alpha = (p - 0.5f) * 2f)
                    }
                }
                ClipTransitionType.FADE_WHITE -> {
                    g.color = Color.WHITE
                    g.fillRect(0, 0, w, h)
                    if (p < 0.5f) {
                        drawImg(frameA, alpha = 1f - (p * 2f))
                    } else {
                        drawImg(frameB, alpha = (p - 0.5f) * 2f)
                    }
                }
                ClipTransitionType.SLIDE_LEFT -> {
                    drawImg(frameA, alpha = 1f)
                    drawImg(frameB, alpha = 1f, dx = w * (1.0 - e))
                }
                ClipTransitionType.SLIDE_RIGHT -> {
                    drawImg(frameA, alpha = 1f)
                    drawImg(frameB, alpha = 1f, dx = -w * (1.0 - e))
                }
                ClipTransitionType.SLIDE_UP -> {
                    drawImg(frameA, alpha = 1f)
                    drawImg(frameB, alpha = 1f, dy = h * (1.0 - e))
                }
                ClipTransitionType.SLIDE_DOWN -> {
                    drawImg(frameA, alpha = 1f)
                    drawImg(frameB, alpha = 1f, dy = -h * (1.0 - e))
                }
                ClipTransitionType.PUSH_LEFT -> {
                    drawImg(frameA, alpha = 1f, dx = (-w * e).toDouble())
                    drawImg(frameB, alpha = 1f, dx = w * (1.0 - e))
                }
                ClipTransitionType.ZOOM_IN -> {
                    if (p < 0.5f) {
                        val t = p * 2f
                        drawImg(frameA, alpha = 1f - t * 0.4f, scale = 1.0 + t * 0.55)
                    } else {
                        val t = (p - 0.5f) * 2f
                        drawImg(frameB, alpha = 0.6f + t * 0.4f, scale = 0.72 + 0.28 * MotionMath.easeOutCubic(t))
                    }
                }
                ClipTransitionType.ZOOM_OUT -> {
                    if (p < 0.5f) {
                        val t = p * 2f
                        drawImg(frameA, alpha = 1f - t * 0.4f, scale = (1.0 - t * 0.32).coerceAtLeast(0.2))
                    } else {
                        val t = (p - 0.5f) * 2f
                        drawImg(frameB, alpha = 0.6f + t * 0.4f, scale = 1.45 - 0.45 * MotionMath.easeOutCubic(t))
                    }
                }
                ClipTransitionType.SPIN -> {
                    if (p < 0.5f) {
                        val t = MotionMath.easeInOutCubic(p * 2f).toDouble()
                        drawImg(frameA, alpha = (1.0 - t).toFloat(), scale = 1.0 + t * 0.4, rotDeg = t * 90.0)
                    } else {
                        val t = MotionMath.easeOutCubic((p - 0.5f) * 2f).toDouble()
                        drawImg(frameB, alpha = t.toFloat(), scale = 0.75 + t * 0.25, rotDeg = -90.0 * (1.0 - t))
                    }
                }
                ClipTransitionType.FLASH -> {
                    drawImg(if (p < 0.5f) frameA else frameB, alpha = 1f)
                    val intensity = sin(p * PI).toFloat().coerceIn(0f, 1f)
                    if (intensity > 0.01f) {
                        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, intensity * 0.92f)
                        g.color = Color.WHITE
                        g.fillRect(0, 0, w, h)
                    }
                }
                ClipTransitionType.GLITCH_RGB -> {
                    val base = if (p < 0.5f) frameA else frameB
                    val other = if (p < 0.5f) frameB else frameA
                    val glitchAmp = sin(p * PI).toFloat().coerceIn(0f, 1f)
                    val shiftPx = (w * 0.035f * glitchAmp).roundToInt()
                    drawImg(base, alpha = 1f)
                    if (glitchAmp > 0.08f) {
                        val slices = 5
                        val bandH = (h / slices).coerceAtLeast(8)
                        for (s in 0 until slices) {
                            val dir = if (s % 2 == 0) 1 else -1
                            val sx = dir * shiftPx * ((s % 3) + 1) / 2
                            val sy = s * bandH
                            g.clip = Rectangle2D.Float(0f, sy.toFloat(), w.toFloat(), bandH.toFloat())
                            val chosen = if ((s + (p * 10).toInt()) % 2 == 0) other else base
                            drawImg(chosen, alpha = 0.85f, dx = sx.toDouble())
                        }
                        g.clip = oldClip
                        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, glitchAmp * 0.28f)
                        g.color = if (p < 0.5f) Color(0, 255, 240) else Color(255, 0, 128)
                        g.fillRect(0, 0, w, bandH / 2)
                        g.fillRect(0, h - bandH, w, bandH / 2)
                    }
                }
                ClipTransitionType.WIPE_LEFT -> {
                    drawImg(frameA, alpha = 1f)
                    val revealW = (w * e).coerceIn(0f, w.toFloat())
                    if (revealW > 0.5f) {
                        g.clip = Rectangle2D.Float(0f, 0f, revealW, h.toFloat())
                        drawImg(frameB, alpha = 1f)
                        g.clip = oldClip
                    }
                }
                ClipTransitionType.WIPE_CIRCLE -> {
                    drawImg(frameA, alpha = 1f)
                    val maxR = hypot(w * 0.5, h * 0.5)
                    val r = maxR * e
                    if (r > 0.5) {
                        g.clip = Ellipse2D.Double(w * 0.5 - r, h * 0.5 - r, r * 2.0, r * 2.0)
                        drawImg(frameB, alpha = 1f)
                        g.clip = oldClip
                    }
                }
                ClipTransitionType.LUMA_DISSOLVE,
                ClipTransitionType.CROSS_ZOOM,
                ClipTransitionType.WHIP_LEFT,
                ClipTransitionType.WHIP_RIGHT,
                ClipTransitionType.FLIP_3D,
                ClipTransitionType.WIPE_DIAGONAL,
                ClipTransitionType.CLOCK_WIPE,
                ClipTransitionType.BLINDS,
                ClipTransitionType.HEART_IRIS,
                ClipTransitionType.SPLIT_REVEAL,
                ClipTransitionType.FILM_BURN,
                ClipTransitionType.LIGHT_LEAK,
                ClipTransitionType.PIXELATE,
                ClipTransitionType.BLUR_DISSOLVE,
                ClipTransitionType.SHAKE_CUT -> {
                    DesktopTransitionFx.draw(g, frameA, frameB, w, h, type, p)
                }
            }
        } finally {
            g.clip = oldClip
            g.transform = oldTx
            g.composite = oldComp
        }
    }
}

/**
 * One layer as the most recent preview render placed it on the canvas. The UI uses it to turn a click into a
 * source point (pick to track), to draw emitter handles and tracked paths, and to place the Luz 3D bulbs.
 *
 * @property layerId [com.edipro.videoeditor.model.MainClip.id] or [com.edipro.videoeditor.model.OverlayItem.id].
 * @property sourceW raw decoded (auto-rotated) frame width of that layer.
 * @property sourceH raw decoded (auto-rotated) frame height of that layer.
 * @property placement the exact forward/inverse mapping used for this frame.
 */
data class RenderedLayerPlacement(
    val layerId: String,
    val isOverlay: Boolean,
    val uri: String?,
    val sourceW: Int,
    val sourceH: Int,
    val placement: ClipPlacement
)

class DesktopVideoExportEngine {

    /** What the most recent preview render drew: canvas size and layer placements, published together. */
    private class PreviewSnapshot(
        val sequence: Long,
        val canvasW: Int,
        val canvasH: Int,
        val placements: List<RenderedLayerPlacement>
    )

    /** Start order of the preview renders: a render that started earlier never replaces a newer snapshot. */
    private val previewSequence = AtomicLong(0L)

    private val snapshotLock = Any()

    @Volatile
    private var lastPreview = PreviewSnapshot(0L, 0, 0, emptyList())

    /**
     * Placements of the layers drawn by the most recent [renderPreviewFrame] (an immutable snapshot, thread-safe): the
     * main clip (both clips during a transition, through the transition's move when it moves the whole frame) and the
     * video/photo overlays, bottom to top. Exports never change it.
     */
    fun lastRenderedPlacements(): List<RenderedLayerPlacement> = lastPreview.placements

    /** Canvas size (px) of the most recent [renderPreviewFrame]; (0, 0) before the first render. */
    fun lastRenderedCanvasSize(): Pair<Int, Int> = lastPreview.let { it.canvasW to it.canvasH }

    private fun publishPreview(sequence: Long, canvasW: Int, canvasH: Int, placements: List<RenderedLayerPlacement>) {
        val snapshot = PreviewSnapshot(sequence, canvasW, canvasH, java.util.Collections.unmodifiableList(ArrayList(placements)))
        synchronized(snapshotLock) {
            if (sequence > lastPreview.sequence) lastPreview = snapshot
        }
    }

    suspend fun exportProjectToMp4(
        state: ProjectState,
        outputMp4: File,
        range: ExportTimeRange? = null,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.Default) {
        if (!DesktopMediaEngine.isFfmpegAvailable) {
            return@withContext Result.failure(IllegalStateException("FFmpeg não encontrado no sistema. Instale com: sudo apt install ffmpeg"))
        }
        val totalDurationMs = state.totalDurationMs()
        if (totalDurationMs < 100L) {
            return@withContext Result.failure(IllegalStateException("Adicione pelo menos um vídeo, foto ou texto antes de exportar."))
        }

        val span = ExportOptionsMath.clampRange(range, totalDurationMs)
        if (span.durationMs < ExportOptionsMath.MIN_RANGE_MS) {
            return@withContext Result.failure(IllegalStateException("O trecho escolhido é curto demais para exportar."))
        }

        val (outW, outH) = computeExportDimensions(state)
        val fps = resolveExportFps(state)
        val totalFrames = ceil((span.durationMs / 1000.0) * fps).toInt().coerceAtLeast(1)
        val tempWav = File(outputMp4.parentFile ?: File("/tmp"), ".edipro_mix_${UUID.randomUUID()}.wav")
        val imageCache = LinkedHashMap<String, BufferedImage>(24, 0.75f, true)

        fun loadCachedImage(pathOrUri: String): BufferedImage? {
            imageCache[pathOrUri]?.let { return it }
            val f = DesktopMediaEngine.resolveLocalFile(pathOrUri)
            if (!f.exists()) return null
            val loaded = runCatching { ImageIO.read(f) }.getOrNull()?.let { DesktopMediaEngine.toArgb(it) } ?: return null
            if (imageCache.size > 24) imageCache.remove(imageCache.keys.first())
            imageCache[pathOrUri] = loaded
            return loaded
        }

        try {
            outputMp4.parentFile?.mkdirs()

            // 1. Mix full 48 kHz stereo audio into temporary WAV
            onProgress(0.04f, "Mixando áudio multi-faixa (48 kHz)...")
            val stereoPcm = DesktopMediaEngine.mixProjectAudio48kStereo(state, span.startMs, span.endMs) { p ->
                onProgress(0.04f + p * 0.14f, "Mixando áudio (${(p * 100).roundToInt()}%)...")
            }
            DesktopMediaEngine.writeStereoWav48k(stereoPcm, tempWav)

            // 2. Start FFmpeg encoder (Intel VA-API if verified functional on this Zorin PC, else libx264)
            val useVaapi = DesktopMediaEngine.isIntelVaapiFunctional
            val codecLabel = if (useVaapi) "Intel VA-API (Hardware)" else "x264 (CPU)"
            onProgress(0.20f, "Iniciando codificador $codecLabel (${outW}×${outH} @ ${fps}fps)...")

            val cmd = buildList {
                addAll(listOf("ffmpeg", "-y", "-hide_banner", "-loglevel", "error"))
                if (useVaapi) {
                    addAll(listOf("-vaapi_device", "/dev/dri/renderD128"))
                }
                addAll(
                    listOf(
                        "-f", "rawvideo",
                        "-pix_fmt", "rgb24",
                        "-s", "${outW}x${outH}",
                        "-r", fps.toString(),
                        "-i", "pipe:0",
                        "-i", tempWav.absolutePath,
                        "-map", "0:v:0",
                        "-map", "1:a:0"
                    )
                )
                // Frames leave the compositor as display-referred Rec.709 (LOG/HDR already converted). The RGB -> YUV
                // conversion must use the BT.709 matrix the file is tagged with (swscale defaults to BT.601, which
                // shifts every colour once a player decodes with BT.709), in limited range.
                if (useVaapi) {
                    addAll(listOf("-vf", "$RGB_TO_BT709_YUV,format=nv12,hwupload", "-c:v", "h264_vaapi", "-qp", "20"))
                } else {
                    addAll(listOf("-vf", RGB_TO_BT709_YUV, "-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p"))
                }
                addAll(listOf("-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-color_range", "tv"))
                addAll(
                    listOf(
                        "-c:a", "aac", "-b:a", "192k",
                        "-shortest",
                        "-movflags", "+faststart",
                        outputMp4.absolutePath
                    )
                )
            }

            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val errBuf = StringBuilder()
            val errReader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { errBuf.appendLine(it) }
                }
            }.apply { isDaemon = true; start() }

            val frameCanvas = BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB)
            val argbBuf = IntArray(outW * outH)
            val rgb24 = ByteArray(outW * outH * 3)

            try {
                BufferedOutputStream(proc.outputStream, 256 * 1024).use { pipe ->
                    for (frameIdx in 0 until totalFrames) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val timeMs = span.startMs + (frameIdx * 1000L) / fps
                        renderCompositeFrame(
                            canvas = frameCanvas,
                            state = state,
                            timeMs = timeMs,
                            loadImage = ::loadCachedImage
                        )
                        frameCanvas.getRGB(0, 0, outW, outH, argbBuf, 0, outW)
                        var bOff = 0
                        for (px in argbBuf) {
                            rgb24[bOff++] = ((px ushr 16) and 0xFF).toByte()
                            rgb24[bOff++] = ((px ushr 8) and 0xFF).toByte()
                            rgb24[bOff++] = (px and 0xFF).toByte()
                        }
                        pipe.write(rgb24)

                        if (frameIdx % max(1, fps / 3) == 0 || frameIdx == totalFrames - 1) {
                            val p = 0.22f + 0.74f * ((frameIdx + 1).toFloat() / totalFrames.toFloat())
                            onProgress(p, "Renderizando $codecLabel: quadro ${frameIdx + 1}/$totalFrames...")
                        }
                    }
                    pipe.flush()
                }

                onProgress(0.97f, "Finalizando arquivo MP4...")
                val exit = proc.waitFor()
                errReader.join(1500L)
                if (exit != 0 || !outputMp4.exists() || outputMp4.length() < 1024L) {
                    throw IllegalStateException("FFmpeg falhou (código $exit): ${errBuf.toString().take(300)}")
                }
            } finally {
                if (proc.isAlive) proc.destroyForcibly()
            }

            onProgress(1f, "Vídeo salvo em ${outputMp4.absolutePath}")
            Result.success(outputMp4)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            if (outputMp4.exists()) outputMp4.delete()
            throw ce
        } catch (t: Throwable) {
            if (outputMp4.exists()) outputMp4.delete()
            Result.failure(IllegalStateException(t.message ?: "Erro ao exportar MP4."))
        } finally {
            if (tempWav.exists()) tempWav.delete()
            // The Luz 3D fields of every exported frame would otherwise stay in the heap (regress E2E-4).
            DesktopRelightDepth.clearCaches()
        }
    }

    fun renderPreviewFrame(
        state: ProjectState,
        timeMs: Long,
        longEdgePx: Int = 540,
        compareOriginalEnhance: Boolean = false
    ): BufferedImage {
        val arW = state.aspectRatio.widthRatio
        val arH = state.aspectRatio.heightRatio
        val (w, h) = if (arW >= arH) {
            longEdgePx to ((longEdgePx * arH) / arW)
        } else {
            ((longEdgePx * arW) / arH) to longEdgePx
        }
        val safeW = (w and 1.inv()).coerceAtLeast(64)
        val safeH = (h and 1.inv()).coerceAtLeast(64)
        val canvas = BufferedImage(safeW, safeH, BufferedImage.TYPE_INT_ARGB)
        val sequence = previewSequence.incrementAndGet()
        val placements = ArrayList<RenderedLayerPlacement>(4)
        renderCompositeFrame(
            canvas = canvas,
            state = state,
            timeMs = timeMs,
            loadImage = { p ->
                val f = DesktopMediaEngine.resolveLocalFile(p)
                if (f.exists()) runCatching { ImageIO.read(f) }.getOrNull()?.let { DesktopMediaEngine.toArgb(it) } else null
            },
            compareOriginalEnhance = compareOriginalEnhance,
            drawCheckerboardForTransparent = true,
            placementSink = placements
        )
        publishPreview(sequence, safeW, safeH, placements)
        return canvas
    }

    /**
     * Draws the frame at project time [timeMs] onto [canvas] (the preview and every export). [placementSink] collects
     * the placement of each video/photo layer as drawn (preview only, see [lastRenderedPlacements]).
     */
    internal fun renderCompositeFrame(
        canvas: BufferedImage,
        state: ProjectState,
        timeMs: Long,
        loadImage: (String) -> BufferedImage?,
        compareOriginalEnhance: Boolean = false,
        drawCheckerboardForTransparent: Boolean = false,
        placementSink: MutableList<RenderedLayerPlacement>? = null
    ) {
        val w = canvas.width
        val h = canvas.height
        DesktopOverlayFx.beginFrame()
        val overlays = state.activeOverlaysAt(timeMs)
        // Light of the particle emitters of this frame (canvas px): it relights the layers drawn below each emitter.
        val particleLights = DesktopParticleCompositor.lightsAt(state, overlays.map { it.second }, timeMs, w, h)
        val g = canvas.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.color = Color.BLACK
            g.fillRect(0, 0, w, h)

            // 1. Main Track clip or active transition between adjacent clips
            val activeTrans = state.activeTransitionAt(timeMs)
            if (activeTrans != null) {
                val localA = (timeMs - activeTrans.fromClipStartMs).coerceIn(0L, (activeTrans.fromClipDurationMs - 1L).coerceAtLeast(0L))
                val localB = (timeMs - activeTrans.toClipStartMs).coerceIn(0L, (activeTrans.toClipDurationMs - 1L).coerceAtLeast(0L))
                // Where the transition puts each clip's frame: lights and recorded placements follow a frame that moves
                // as a whole (push, slide, zoom, spin...); a frame cut into strips or slices keeps its own placement.
                val frames = if (particleLights.isNotEmpty() || placementSink != null) {
                    ClipPlacementMath.transitionFrames(activeTrans.transition.type, activeTrans.progress, w, h, pixelSnap = true)
                } else null
                val frameA = renderMainClipBufferedImage(
                    clip = activeTrans.fromClip,
                    clipStartMs = activeTrans.fromClipStartMs,
                    localMs = localA,
                    w = w,
                    h = h,
                    state = state,
                    loadImage = loadImage,
                    compareOriginalEnhance = compareOriginalEnhance,
                    drawCheckerboardForTransparent = drawCheckerboardForTransparent,
                    particleLights = if (frames?.outgoing?.drawn == false) emptyList() else particleLights,
                    frameToCanvas = frames?.outgoing?.affine,
                    placementSink = placementSink?.takeIf { frames?.outgoing?.drawn == true }
                )
                val frameB = renderMainClipBufferedImage(
                    clip = activeTrans.toClip,
                    clipStartMs = activeTrans.toClipStartMs,
                    localMs = localB,
                    w = w,
                    h = h,
                    state = state,
                    loadImage = loadImage,
                    compareOriginalEnhance = compareOriginalEnhance,
                    drawCheckerboardForTransparent = drawCheckerboardForTransparent,
                    particleLights = if (frames?.incoming?.drawn == false) emptyList() else particleLights,
                    frameToCanvas = frames?.incoming?.affine,
                    placementSink = placementSink?.takeIf { frames?.incoming?.drawn == true }
                )
                DesktopFrameCompositor.drawTransition(
                    g = g,
                    frameA = frameA,
                    frameB = frameB,
                    w = w,
                    h = h,
                    type = activeTrans.transition.type,
                    progress = activeTrans.progress
                )
            } else {
                val activeMain = state.activeMainClipAt(timeMs)
                if (activeMain != null) {
                    val clip = activeMain.first
                    val localMs = (timeMs - activeMain.second).coerceAtLeast(0L)
                    val rendered = renderMainClipBufferedImage(
                        clip = clip,
                        clipStartMs = activeMain.second,
                        localMs = localMs,
                        w = w,
                        h = h,
                        state = state,
                        loadImage = loadImage,
                        compareOriginalEnhance = compareOriginalEnhance,
                        drawCheckerboardForTransparent = drawCheckerboardForTransparent,
                        particleLights = particleLights,
                        placementSink = placementSink
                    )
                    g.drawImage(rendered, 0, 0, null)
                } else if (state.canvasBackground.mode != CanvasBackgroundMode.BLACK) {
                    DesktopFrameCompositor.drawCanvasBackground(g, w, h, state.canvasBackground, null)
                }
            }

            // 2. Layer Overlays (Video, Photo, Styled Text / Auto Captions, particle emitters) with animations, Blend
            // Modes & Visual FX. A video/photo layer is lit by the emitters drawn above it.
            for ((index, entry) in overlays.withIndex()) {
                val lightsAbove = if (particleLights.isEmpty()) particleLights else particleLights.filter { it.drawIndex > index }
                drawOverlay(canvas, g, state, entry.second, timeMs, w, h, loadImage, lightsAbove, placementSink)
            }
        } finally {
            g.dispose()
        }
    }

    private fun drawCheckerboard(g: Graphics2D, w: Int, h: Int) {
        val cell = 16
        for (cy in 0 until h step cell) {
            for (cx in 0 until w step cell) {
                g.color = if (((cx / cell) + (cy / cell)) % 2 == 0) Color(42, 48, 60) else Color(28, 32, 42)
                g.fillRect(cx, cy, cell, cell)
            }
        }
    }

    /**
     * One main clip, full canvas. [particleLights] (canvas px) light the clip's picture; [frameToCanvas] is where a
     * transition moves this frame on the final canvas (null = in place), so lights and the recorded placement match
     * what ends up on screen; [placementSink] receives the clip's placement when the picture is drawn.
     */
    private fun renderMainClipBufferedImage(
        clip: MainClip,
        clipStartMs: Long,
        localMs: Long,
        w: Int,
        h: Int,
        state: ProjectState,
        loadImage: (String) -> BufferedImage?,
        compareOriginalEnhance: Boolean,
        drawCheckerboardForTransparent: Boolean,
        particleLights: List<DesktopParticleCompositor.CanvasLight> = emptyList(),
        frameToCanvas: Affine2D? = null,
        placementSink: MutableList<RenderedLayerPlacement>? = null
    ): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)

            val srcOffsetMs = if (clip.kind == MediaKind.VIDEO) {
                ReversePlaybackMath.sourceOffsetMs(
                    state.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs),
                    clip.rawTrimDurationMs,
                    clip.reversed
                )
            } else 0L

            val pose = clip.evaluateTransformAt(localMs)
            val cutout = clip.cutout
            val relight = clip.relight?.takeIf { it.enabled }
            val enhance = if (compareOriginalEnhance) null else clip.enhance?.takeIf { !it.isIdentity() }
            // Auto-Reframe keyframes are keyed by the forward output time of each source frame, so a
            // reversed clip looks up the frame it is actually showing (exact with speed ramps too).
            val reframePose = clip.reframe?.takeIf { it.isMeaningful() }?.evaluateAt(
                ReversePlaybackMath.reframeLookupMs(state, clip, clipStartMs, localMs)
            )

            // The analysed depth also shapes the particle light when the clip's Luz 3D is turned off.
            val depthRelight = relight ?: clip.relight?.takeIf { particleLights.isNotEmpty() && it.hasAiDepthMap }
            val depthRequest = depthRelight?.let { rl ->
                val lookup = if (clip.kind == MediaKind.VIDEO && rl.isVideoSequence) {
                    (clip.trimStartMs + srcOffsetMs - rl.sourceTrimStartMs).coerceAtLeast(0L)
                } else 0L
                rl.resolveDepthRequest(lookup)
            }
            val upscalePath = enhance?.takeIf { it.hasUpscaledMedia() }?.let { en ->
                val lookup = if (clip.kind == MediaKind.VIDEO && en.isVideoSequence) {
                    (clip.trimStartMs + srcOffsetMs - en.sourceTrimStartMs).coerceAtLeast(0L)
                } else 0L
                en.resolveUpscaledFramePath(lookup)
            }

            val cLookup = if (cutout != null && clip.kind == MediaKind.VIDEO && cutout.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - cutout.sourceTrimStartMs).coerceAtLeast(0L)
            } else localMs

            val baseImg: BufferedImage? = if (cutout != null) {
                cutout.resolveCutoutFramePath(cLookup)?.let(loadImage)
            } else {
                when {
                    !upscalePath.isNullOrBlank() -> loadImage(upscalePath)
                    clip.rifeFrames != null -> clip.rifeFrames!!.let { rife ->
                        rife.resolveFramePath(
                            ReversePlaybackMath.rifeLookupMs(
                                state, rife, clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs, clip.reversed
                            )
                        )
                    }?.let(loadImage)
                    clip.kind == MediaKind.IMAGE -> loadImage(clip.uriString)
                    else -> {
                        val exactMs = ReversePlaybackMath.frameSampleTimeMs(clip.trimStartMs, clip.trimEndMs, srcOffsetMs, clip.reversed)
                        DesktopClipPlaybackFx.extractClipFrame(DesktopMediaEngine.resolveLocalFile(clip.uriString), exactMs, clip.trimStartMs, max(w, h))
                    }
                }
            }

            if (state.canvasBackground.mode != CanvasBackgroundMode.BLACK) {
                DesktopFrameCompositor.drawCanvasBackground(g, w, h, state.canvasBackground, baseImg)
            } else if (drawCheckerboardForTransparent && (clip.chromaKey.isActive() || clip.mask.isActive())) {
                drawCheckerboard(g, w, h)
            } else {
                g.color = Color.BLACK
                g.fillRect(0, 0, w, h)
            }

            if (pose.opacity <= 0.005f || pose.scale <= 0.01f) {
                return DesktopClipPlaybackFx.applyMainClipVideoFade(out, clip, clipStartMs, localMs, state)
            }

            val contentTarget: BufferedImage
            val contentG: Graphics2D
            if (clip.mask.isActive()) {
                contentTarget = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                contentG = contentTarget.createGraphics().apply {
                    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                }
            } else {
                contentTarget = out
                contentG = g
            }

            fun processAndDraw(rawImg: BufferedImage) {
                val oriented = DesktopFrameCompositor.applyCropFlipRotateBufferedImage(
                    src = rawImg,
                    crop = pose.crop,
                    flipH = pose.flipHorizontal,
                    flipV = pose.flipVertical,
                    quarterTurns = pose.rotateQuarterTurns
                )
                // Exact placement of this picture on the final canvas (same maths as the drawing below).
                val placement = if (particleLights.isNotEmpty() || placementSink != null) {
                    ParticleTrackResolver.mainClipPlacement(
                        state, clip, clipStartMs, localMs, rawImg.width, rawImg.height, w, h, pixelSnap = true
                    ).let { p -> if (frameToCanvas != null) p.then(frameToCanvas) else p }
                } else null
                if (placement != null && placementSink != null) {
                    placementSink.add(RenderedLayerPlacement(clip.id, false, clip.uriString, rawImg.width, rawImg.height, placement))
                }
                val lit = DesktopParticleCompositor.layerRelight(clip.relight, particleLights, placement, oriented.width, oriented.height) {
                    DesktopParticleCompositor.depthReadable(depthRequest)
                }
                val working = DesktopFrameCompositor.applyVisualFxBufferedImage(
                    src = oriented,
                    chromaKey = clip.chromaKey,
                    relight = lit.config,
                    enhance = enhance,
                    videoEffect = clip.videoEffect,
                    mask = MaskConfig(),
                    localTimeMs = localMs,
                    colorManagement = clip.colorManagement,
                    // Same crop / flip / quarter turns as the picture, so the relief stays on the person.
                    relightDepthRequest = depthRequest?.takeIf { lit.depthSource != null }?.oriented(
                        crop = pose.crop,
                        flipHorizontal = pose.flipHorizontal,
                        flipVertical = pose.flipVertical,
                        rotateQuarterTurns = pose.rotateQuarterTurns,
                        sourceWidth = rawImg.width,
                        sourceHeight = rawImg.height
                    ),
                    relightLightsOnly = lit.lightsOnly,
                    relightFlatDepth = lit.flatDepth,
                    relightWorkingHeight = lit.workingHeight
                )
                val savedTx = AffineTransform(contentG.transform)
                val savedComp = contentG.composite
                try {
                    val cx = w * 0.5 + pose.offsetX * w * 0.5
                    val cy = h * 0.5 + pose.offsetY * h * 0.5
                    val tx = AffineTransform(savedTx)
                    tx.translate(cx, cy)
                    if (kotlin.math.abs(pose.rotationDeg) > 0.01f) {
                        tx.rotate(Math.toRadians(pose.rotationDeg.toDouble()))
                    }
                    if (kotlin.math.abs(pose.scale - 1f) > 0.001f) {
                        tx.scale(pose.scale.toDouble(), pose.scale.toDouble())
                    }
                    tx.translate(-w * 0.5, -h * 0.5)
                    contentG.transform = tx
                    contentG.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, pose.opacity.coerceIn(0f, 1f))
                    DesktopFrameCompositor.drawCenterCrop(
                        g = contentG,
                        img = working,
                        canvasW = w,
                        canvasH = h,
                        reframePose = reframePose,
                        fitMode = state.canvasBackground.fitMode,
                        fitPaddingFraction = state.canvasBackground.fitPaddingFraction
                    )
                } finally {
                    contentG.composite = savedComp
                    contentG.transform = savedTx
                }
            }

            try {
                if (cutout != null) {
                    when (cutout.bgMode) {
                        CutoutBackgroundMode.TRANSPARENT -> {
                            if (state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                                if (drawCheckerboardForTransparent) drawCheckerboard(contentG, w, h)
                                else {
                                    contentG.color = Color.BLACK; contentG.fillRect(0, 0, w, h)
                                }
                            }
                        }
                        CutoutBackgroundMode.SOLID_COLOR -> {
                            contentG.color = Color(cutout.bgColorArgb.toInt(), false)
                            contentG.fillRect(0, 0, w, h)
                        }
                        CutoutBackgroundMode.BLUR -> {
                            cutout.resolveBlurredFramePath(cLookup)?.let(loadImage)?.let {
                                DesktopFrameCompositor.drawCenterCrop(contentG, it, w, h, reframePose)
                            }
                        }
                        CutoutBackgroundMode.CUSTOM_IMAGE -> {
                            cutout.bgImageUriString?.let(loadImage)?.let {
                                DesktopFrameCompositor.drawCenterCrop(contentG, it, w, h, null)
                            }
                        }
                    }
                    baseImg?.let(::processAndDraw)
                } else if (baseImg != null) {
                    processAndDraw(baseImg)
                }
            } finally {
                if (clip.mask.isActive()) {
                    contentG.dispose()
                }
            }

            if (clip.mask.isActive()) {
                val masked = DesktopFrameCompositor.applyMaskBufferedImage(contentTarget, clip.mask)
                g.drawImage(masked, 0, 0, null)
            }
        } finally {
            g.dispose()
        }
        return DesktopClipPlaybackFx.applyMainClipVideoFade(out, clip, clipStartMs, localMs, state)
    }

    /**
     * One overlay layer. [particleLights] are the lights of the emitters drawn above this layer (canvas px): they
     * relight a video/photo layer. [placementSink] receives the placement of a video/photo layer when it is drawn.
     */
    private fun drawOverlay(
        canvas: BufferedImage,
        g: Graphics2D,
        state: ProjectState,
        item: OverlayItem,
        projectTimeMs: Long,
        canvasW: Int,
        canvasH: Int,
        loadImage: (String) -> BufferedImage?,
        particleLights: List<DesktopParticleCompositor.CanvasLight> = emptyList(),
        placementSink: MutableList<RenderedLayerPlacement>? = null
    ) {
        val localMs = (projectTimeMs - item.startMs).coerceAtLeast(0L)
        val effDurMs = state.effectiveDurationMs(item)
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, effDurMs)
        val fadeAlpha = ClipFadeMath.videoFadeAlpha(localMs, effDurMs, item.videoFadeInMs, item.videoFadeOutMs)
        if (item.type == OverlayType.PARTICLES) {
            // Particles sit where the emitter pose puts them (tracked object or the layer's own position); the pose
            // opacity is applied by the simulation, the in/out animation and the fades here. The animation's scale and
            // offsets would move or hide the emitter, so only its alpha is used.
            DesktopParticleCompositor.drawEmitter(canvas, state, item, localMs, (anim.alphaMul * fadeAlpha).coerceIn(0f, 1f))
            return
        }
        val pose = item.evaluateTransformAt(localMs)
        val alpha = (pose.opacity * anim.alphaMul * fadeAlpha).coerceIn(0f, 1f)
        val effScale = (pose.scale * anim.scaleMul).coerceIn(0.01f, 8f)
        if (alpha <= 0.005f || effScale <= 0.015f) return

        val srcOff = if (item.type == OverlayType.VIDEO) {
            ReversePlaybackMath.sourceOffsetMs(
                state.mapOutputToSourceOffsetMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs, localMs),
                item.rawTrimDurationMs,
                item.reversed
            )
        } else localMs

        var mediaPlacement: RenderedLayerPlacement? = null
        val preloadedMedia: BufferedImage? = if (item.type == OverlayType.TEXT) {
            null
        } else {
            val cutoutLookup = if (item.type == OverlayType.VIDEO && item.cutout?.isVideoSequence == true) {
                (item.trimStartMs + srcOff - item.cutout!!.sourceTrimStartMs).coerceAtLeast(0L)
            } else localMs
            val cutoutPath = item.cutout?.resolveCutoutFramePath(cutoutLookup)
            val enhance = item.enhance?.takeIf { !it.isIdentity() }
            val upscalePath = enhance?.takeIf { it.hasUpscaledMedia() }?.let { en ->
                val l = if (item.type == OverlayType.VIDEO && en.isVideoSequence) {
                    (item.trimStartMs + srcOff - en.sourceTrimStartMs).coerceAtLeast(0L)
                } else 0L
                en.resolveUpscaledFramePath(l)
            }

            val rawImg: BufferedImage? = when {
                !cutoutPath.isNullOrBlank() -> loadImage(cutoutPath)
                !upscalePath.isNullOrBlank() -> loadImage(upscalePath)
                item.rifeFrames != null -> item.rifeFrames!!.let { rife ->
                    rife.resolveFramePath(
                        ReversePlaybackMath.rifeLookupMs(
                            state, rife, item.speedAutomation, item.rawTrimDurationMs, item.startMs, localMs,
                            item.reversed && item.type == OverlayType.VIDEO
                        )
                    )
                }?.let(loadImage)
                item.type == OverlayType.IMAGE -> item.uriString?.let(loadImage)
                else -> item.uriString?.let { uri ->
                    val exactMs = ReversePlaybackMath.frameSampleTimeMs(item.trimStartMs, item.trimEndMs, srcOff, item.reversed)
                    DesktopClipPlaybackFx.extractClipFrame(DesktopMediaEngine.resolveLocalFile(uri), exactMs, item.trimStartMs, max(canvasW, canvasH) / 2)
                }
            }

            if (rawImg != null) {
                val oriented = DesktopFrameCompositor.applyCropFlipRotateBufferedImage(
                    src = rawImg,
                    crop = pose.crop,
                    flipH = pose.flipHorizontal,
                    flipV = pose.flipVertical,
                    quarterTurns = pose.rotateQuarterTurns
                )
                // Exact placement of this layer on the canvas (same maths as the drawing below).
                val placement = if (particleLights.isNotEmpty() || placementSink != null) {
                    ParticleTrackResolver.overlayPlacement(state, item, localMs, rawImg.width, rawImg.height, canvasW, canvasH, pixelSnap = true)
                } else null
                if (placement != null && placementSink != null) {
                    mediaPlacement = RenderedLayerPlacement(item.id, true, item.uriString, rawImg.width, rawImg.height, placement)
                }
                fun depthLookup(rl: RelightData): Long = if (item.type == OverlayType.VIDEO && rl.isVideoSequence) {
                    (item.trimStartMs + srcOff - rl.sourceTrimStartMs).coerceAtLeast(0L)
                } else 0L
                val lit = DesktopParticleCompositor.layerRelight(item.relight, particleLights, placement, oriented.width, oriented.height) { rl ->
                    DesktopParticleCompositor.depthReadable(rl.resolveDepthRequest(depthLookup(rl)))
                }
                val depthRelight = lit.depthSource
                val dLookup = depthRelight?.let(::depthLookup) ?: 0L
                DesktopFrameCompositor.applyVisualFxBufferedImage(
                    src = oriented,
                    chromaKey = item.chromaKey,
                    relight = lit.config,
                    enhance = enhance,
                    videoEffect = item.videoEffect,
                    mask = item.mask,
                    localTimeMs = localMs,
                    colorManagement = item.colorManagement,
                    relightDepthRequest = depthRelight?.resolveDepthRequest(dLookup)?.oriented(
                        crop = pose.crop,
                        flipHorizontal = pose.flipHorizontal,
                        flipVertical = pose.flipVertical,
                        rotateQuarterTurns = pose.rotateQuarterTurns,
                        sourceWidth = rawImg.width,
                        sourceHeight = rawImg.height
                    ),
                    relightLightsOnly = lit.lightsOnly,
                    relightFlatDepth = lit.flatDepth,
                    relightWorkingHeight = lit.workingHeight
                )
            } else null
        }

        val cx = canvasW * (0.5 + (pose.offsetX + anim.offsetXDelta) * 0.5)
        val cy = canvasH * (0.5 + (pose.offsetY + anim.offsetYDelta) * 0.5)
        val totalRotDeg = if (item.type == OverlayType.TEXT) pose.totalRotationDeg() else pose.rotationDeg
        val rotRad = Math.toRadians((totalRotDeg + anim.rotationDeltaDeg).toDouble())
        val sx = if (item.type == OverlayType.TEXT && pose.flipHorizontal) -effScale.toDouble() else effScale.toDouble()
        val sy = if (item.type == OverlayType.TEXT && pose.flipVertical) -effScale.toDouble() else effScale.toDouble()
        val animSx = sx * anim.scaleXMul
        val animSy = sy * anim.scaleYMul
        if (DesktopOverlayFx.isCollapsed(animSx, animSy)) return
        if (placementSink != null && preloadedMedia != null) mediaPlacement?.let(placementSink::add)

        fun drawTransformedContent(targetG: Graphics2D, drawAlpha: Float) {
            val savedTx = AffineTransform(targetG.transform)
            targetG.translate(cx, cy)
            targetG.rotate(rotRad)
            targetG.scale(animSx, animSy)
            try {
                when (item.type) {
                    OverlayType.TEXT -> {
                        val rawStyle = item.textStyle ?: TextStyleConfig()
                        val effStyle = rawStyle.copy(text = MotionMath.applyTypewriterText(rawStyle.text, anim.textVisibleRatio))
                        DesktopOverlayFx.drawAnimatedText(targetG, effStyle, canvasW, drawAlpha, anim)
                    }
                    OverlayType.IMAGE, OverlayType.VIDEO -> {
                        val working = preloadedMedia ?: return
                        val maxW = canvasW * 0.45f
                        val maxH = canvasH * 0.45f
                        val ratio = min(maxW / working.width.coerceAtLeast(1), maxH / working.height.coerceAtLeast(1))
                        val dw = (working.width * ratio).roundToInt().coerceAtLeast(1)
                        val dh = (working.height * ratio).roundToInt().coerceAtLeast(1)
                        if (DesktopOverlayFx.mediaNeedsFx(anim)) {
                            val displayScale = max(kotlin.math.abs(animSx), kotlin.math.abs(animSy)).toFloat()
                            DesktopOverlayFx.drawAnimatedMedia(targetG, working, dw, dh, drawAlpha, anim, displayScale)
                            return
                        }
                        val oldComp = targetG.composite
                        targetG.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, drawAlpha)
                        targetG.drawImage(working, -dw / 2, -dh / 2, dw, dh, null)
                        targetG.composite = oldComp
                    }
                    // Emitters are drawn by DesktopParticleCompositor (see the start of drawOverlay).
                    OverlayType.PARTICLES -> Unit
                }
            } finally {
                targetG.transform = savedTx
            }
        }

        val needsOffscreenTextFx = item.type == OverlayType.TEXT && (item.videoEffect.isActive() || item.mask.isActive())
        if (item.blendMode != BlendModeType.NORMAL || needsOffscreenTextFx) {
            DesktopFrameCompositor.compositeBlendedFullCanvas(
                dstCanvas = canvas,
                mode = item.blendMode,
                opacity = alpha,
                videoEffect = if (item.type == OverlayType.TEXT) item.videoEffect else VideoEffectConfig(),
                mask = if (item.type == OverlayType.TEXT) item.mask else MaskConfig(),
                localTimeMs = localMs
            ) { lg ->
                drawTransformedContent(lg, 1f)
            }
        } else {
            drawTransformedContent(g, alpha)
        }
    }

    internal fun computeExportDimensions(state: ProjectState): Pair<Int, Int> {
        val shortEdge = state.exportResolution.shortEdgePx
        val arW = state.aspectRatio.widthRatio
        val arH = state.aspectRatio.heightRatio
        val (w, h) = if (arW <= arH) {
            shortEdge to ((shortEdge * arH) / arW)
        } else {
            ((shortEdge * arW) / arH) to shortEdge
        }
        return (w and 1.inv()).coerceAtLeast(16) to (h and 1.inv()).coerceAtLeast(16)
    }

    internal fun resolveExportFps(state: ProjectState): Int = ExportOptionsMath.resolveExportFps(state)
}
