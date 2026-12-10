package com.edipro.videoeditor.export

import android.graphics.Bitmap
import android.graphics.Canvas
import com.edipro.videoeditor.ai.Relight3DEngine
import com.edipro.videoeditor.ai.SuperResolutionEngine
import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEnhanceData

/**
 * Android pixel-level Phase 2 Visual FX bridge wrapping `:shared-core`'s pure Kotlin [VisualFxProcessor]:
 * Chroma Key -> 3D Relight -> Color Studio Enhance -> Video Effects -> Geometric Masks -> Blend Modes.
 */
object AndroidVisualFxHelper {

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
        recycleInput: Boolean = false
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
                localOutputTimeMs = localTimeMs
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
