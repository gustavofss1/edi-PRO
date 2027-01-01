package com.edipro.videoeditor.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.edipro.videoeditor.ai.Relight3DEngine
import com.edipro.videoeditor.ai.SuperResolutionEngine
import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEnhanceData

/**
 * Android pixel-level Phase 2 & Phase 3 Visual FX bridge wrapping `:shared-core`'s pure Kotlin [VisualFxProcessor]:
 * Crop/Flip/Rotate -> Chroma Key -> 3D Relight -> Color Studio Enhance -> Video Effects -> Geometric Masks -> Blend Modes + Canvas Backdrop.
 */
object AndroidVisualFxHelper {

    fun applyCropFlipRotateBitmap(
        src: Bitmap,
        crop: CropRectConfig = CropRectConfig(),
        flipH: Boolean = false,
        flipV: Boolean = false,
        rotateQuarterTurns: Int = 0,
        recycleInput: Boolean = false
    ): Bitmap {
        val turns = ((rotateQuarterTurns % 4) + 4) % 4
        if (!crop.isCropped() && !flipH && !flipV && turns == 0) {
            return if (recycleInput || src.config == Bitmap.Config.ARGB_8888) src
            else src.copy(Bitmap.Config.ARGB_8888, false)
        }
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val argb = if (src.config == Bitmap.Config.ARGB_8888) src else src.copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(w * h)
        argb.getPixels(px, 0, w, 0, 0, w, h)
        if (argb !== src) argb.recycle()
        if (recycleInput) src.recycle()
        val res = VisualFxProcessor.cropAndFlipPixels(
            srcArgb = px,
            srcW = w,
            srcH = h,
            crop = crop,
            flipH = flipH,
            flipV = flipV,
            rotateQuarterTurns = turns
        )
        return Bitmap.createBitmap(res.pixels, res.width, res.height, Bitmap.Config.ARGB_8888)
    }

    fun drawCanvasBackground(
        canvas: Canvas,
        w: Int,
        h: Int,
        bg: CanvasBackgroundConfig,
        sourceFrameForBlur: Bitmap? = null
    ) {
        when (bg.mode) {
            CanvasBackgroundMode.BLACK -> canvas.drawColor(Color.BLACK)
            CanvasBackgroundMode.COLOR -> canvas.drawColor(bg.solidColorArgb.toInt() or -0x1000000)
            CanvasBackgroundMode.GRADIENT -> {
                val smallW = minOf(256, maxOf(48, w / 4))
                val smallH = minOf(256, maxOf(48, h / 4))
                val gradPx = VisualFxProcessor.renderGradientBackgroundPixels(
                    width = smallW,
                    height = smallH,
                    startColorArgb = bg.gradientStartArgb,
                    endColorArgb = bg.gradientEndArgb,
                    angleDeg = bg.gradientAngleDeg
                )
                val bmp = Bitmap.createBitmap(gradPx, smallW, smallH, Bitmap.Config.ARGB_8888)
                try {
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    canvas.drawBitmap(bmp, null, Rect(0, 0, w, h), paint)
                } finally {
                    bmp.recycle()
                }
            }
            CanvasBackgroundMode.BLUR -> {
                if (sourceFrameForBlur != null && !sourceFrameForBlur.isRecycled) {
                    val sw0 = sourceFrameForBlur.width.coerceAtLeast(1)
                    val sh0 = sourceFrameForBlur.height.coerceAtLeast(1)
                    val scale = 220f / maxOf(sw0, sh0).toFloat()
                    val dw = if (scale < 1f) (sw0 * scale).toInt().coerceAtLeast(16) else sw0
                    val dh = if (scale < 1f) (sh0 * scale).toInt().coerceAtLeast(16) else sh0
                    val scaled = if (dw != sw0 || dh != sh0) {
                        Bitmap.createScaledBitmap(sourceFrameForBlur, dw, dh, true)
                    } else null
                    val sampleTarget = scaled ?: sourceFrameForBlur
                    val argb = if (sampleTarget.config == Bitmap.Config.ARGB_8888) sampleTarget
                    else sampleTarget.copy(Bitmap.Config.ARGB_8888, false)
                    var blurBmp: Bitmap? = null
                    try {
                        val sPx = IntArray(argb.width * argb.height)
                        argb.getPixels(sPx, 0, argb.width, 0, 0, argb.width, argb.height)
                        val blurBuf = VisualFxProcessor.renderSoftBlurSmall(
                            srcArgb = sPx,
                            srcW = argb.width,
                            srcH = argb.height,
                            targetW = w,
                            targetH = h,
                            blurIntensity = bg.blurIntensity
                        )
                        blurBmp = Bitmap.createBitmap(blurBuf.pixels, blurBuf.width, blurBuf.height, Bitmap.Config.ARGB_8888)
                        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                        canvas.drawBitmap(blurBmp, null, Rect(0, 0, w, h), paint)
                    } finally {
                        blurBmp?.recycle()
                        if (argb !== sampleTarget) argb.recycle()
                        scaled?.recycle()
                    }
                } else {
                    canvas.drawColor(Color.rgb(20, 25, 35))
                }
            }
        }
    }

    fun applyMaskToBitmap(
        src: Bitmap,
        mask: MaskConfig,
        recycleInput: Boolean
    ): Bitmap {
        if (!mask.isActive()) {
            return if (recycleInput && src.config == Bitmap.Config.ARGB_8888) src
            else src.copy(Bitmap.Config.ARGB_8888, false).also { if (recycleInput) src.recycle() }
        }
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val argbSrc = if (src.config == Bitmap.Config.ARGB_8888) src else src.copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(w * h)
        argbSrc.getPixels(px, 0, w, 0, 0, w, h)
        if (argbSrc !== src) argbSrc.recycle()
        if (recycleInput) src.recycle()
        val masked = VisualFxProcessor.applyMaskPixels(px, w, h, mask)
        return Bitmap.createBitmap(masked, w, h, Bitmap.Config.ARGB_8888)
    }

    fun applyClipVisualFx(
        src: Bitmap,
        chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
        relight: RelightData? = null,
        relightDepthPath: String? = null,
        enhance: VideoEnhanceData? = null,
        videoEffect: VideoEffectConfig = VideoEffectConfig(),
        mask: MaskConfig = MaskConfig(),
        localTimeMs: Long = 0L,
        recycleInput: Boolean = false,
        relightDepthRequest: RelightDepthRequest? = null
    ): Bitmap {
        var working = src
        var ownWorking = recycleInput

        fun ensureArgb(bmp: Bitmap, own: Boolean): Pair<Bitmap, Boolean> {
            if (bmp.config == Bitmap.Config.ARGB_8888) return bmp to own
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
            if (own) bmp.recycle()
            return copy to true
        }

        if (chromaKey.isActive()) {
            val (argb, ownArgb) = ensureArgb(working, ownWorking)
            val w = argb.width.coerceAtLeast(1)
            val h = argb.height.coerceAtLeast(1)
            val px = IntArray(w * h)
            argb.getPixels(px, 0, w, 0, 0, w, h)
            if (ownArgb) argb.recycle()
            val keyed = VisualFxProcessor.applyChromaKeyPixels(px, w, h, chromaKey)
            working = Bitmap.createBitmap(keyed, w, h, Bitmap.Config.ARGB_8888)
            ownWorking = true
        }

        if (relight != null && relight.enabled) {
            val lit = Relight3DEngine.renderRelitBitmap(
                sourceBitmap = working,
                depthPngPath = relightDepthPath,
                config = relight,
                localOutputTimeMs = localTimeMs,
                depthRequest = relightDepthRequest
            )
            if (ownWorking) working.recycle()
            working = lit
            ownWorking = true
        }

        if (enhance != null && enhance.hasColorAdjustments()) {
            val graded = SuperResolutionEngine.renderEnhancedBitmap(working, enhance)
            if (ownWorking) working.recycle()
            working = graded
            ownWorking = true
        }

        if (videoEffect.isActive() || mask.isActive()) {
            val (argb, ownArgb) = ensureArgb(working, ownWorking)
            val w = argb.width.coerceAtLeast(1)
            val h = argb.height.coerceAtLeast(1)
            var px = IntArray(w * h)
            argb.getPixels(px, 0, w, 0, 0, w, h)
            if (ownArgb) argb.recycle()
            if (videoEffect.isActive()) {
                px = VisualFxProcessor.applyVideoEffectPixels(px, w, h, videoEffect, localTimeMs)
            }
            if (mask.isActive()) {
                px = VisualFxProcessor.applyMaskPixels(px, w, h, mask)
            }
            working = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            ownWorking = true
        }

        if (!ownWorking) {
            working = working.copy(Bitmap.Config.ARGB_8888, false)
        }
        return working
    }

    fun compositeBlendedFullCanvas(
        dstBitmap: Bitmap,
        mode: BlendModeType,
        opacity: Float,
        videoEffect: VideoEffectConfig = VideoEffectConfig(),
        mask: MaskConfig = MaskConfig(),
        localTimeMs: Long = 0L,
        drawContent: (Canvas) -> Unit
    ) {
        val w = dstBitmap.width.coerceAtLeast(1)
        val h = dstBitmap.height.coerceAtLeast(1)
        val layerBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val layerCanvas = Canvas(layerBmp)
            drawContent(layerCanvas)

            var srcPx = IntArray(w * h)
            layerBmp.getPixels(srcPx, 0, w, 0, 0, w, h)
            if (videoEffect.isActive()) {
                srcPx = VisualFxProcessor.applyVideoEffectPixels(srcPx, w, h, videoEffect, localTimeMs)
            }
            if (mask.isActive()) {
                srcPx = VisualFxProcessor.applyMaskPixels(srcPx, w, h, mask)
            }
            val dstPx = IntArray(w * h)
            dstBitmap.getPixels(dstPx, 0, w, 0, 0, w, h)
            VisualFxProcessor.blendRegionInPlace(dstPx, srcPx, dstPx.size, mode, opacity)
            dstBitmap.setPixels(dstPx, 0, w, 0, 0, w, h)
        } finally {
            layerBmp.recycle()
        }
    }
}
