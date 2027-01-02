package com.edipro.videoeditor.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import com.edipro.videoeditor.ai.AndroidParticleMath
import com.edipro.videoeditor.ai.AndroidParticleRenderer
import com.edipro.videoeditor.ai.ParticleGlow
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.ProjectState
import java.nio.IntBuffer

/**
 * Draws PARTICLES items into the export's overlay canvas (see AndroidParticleRendering.kt for the layer model).
 *
 * Order, the same as the preview: the light glow, the normal particle layer (SrcOver), the glow layer.
 *
 * Two ways to draw, picked per call:
 * - light above alpha (transparent canvas that goes to [PremultipliedOverlayEffect]): the emitter is
 *   composited straight into the canvas memory, light added to the colour channels only, so the GPU mix adds
 *   it to the video exactly like the desktop compositor;
 * - Canvas (opaque canvas, or Media3's straight-alpha overlay mix): glow and glow layer with ADD (true additive
 *   light over opaque pixels), normal layer SrcOver.
 *
 * Not thread-safe: one drawer per export, used from the overlay's getBitmap thread.
 */
internal class ParticleOverlayDrawer(
    private val canvasWidth: Int,
    private val canvasHeight: Int
) {
    private val renderer = AndroidParticleRenderer()
    private var scratch: Bitmap? = null
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val addPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }

    /** The canvas memory (little-endian RGBA ints), for the light-above-alpha path. */
    private var raw: IntArray? = null
    private var saved: IntArray? = null

    /** True when the current frame's canvas holds light above alpha; cleared by [startFrame]. */
    var holdsLightAboveAlpha = false
        private set

    /** Call before drawing a new frame into the canvas. */
    fun startFrame() {
        holdsLightAboveAlpha = false
    }

    /**
     * Draws emitter [item] at item-local [localMs] into [canvas], which draws into [target] (the full canvas).
     * [lightAboveAlpha] picks the path described on the class.
     */
    fun draw(
        canvas: Canvas,
        target: Bitmap,
        project: ProjectState,
        item: OverlayItem,
        localMs: Long,
        lightAboveAlpha: Boolean
    ) {
        if (lightAboveAlpha && target.width == canvasWidth && target.height == canvasHeight) {
            drawIntoMemory(target, project, item, localMs)
        } else {
            drawWithCanvas(canvas, project, item, localMs)
        }
    }

    private fun drawIntoMemory(target: Bitmap, project: ProjectState, item: OverlayItem, localMs: Long) {
        val frame = renderer.render(project, item, localMs, canvasWidth, canvasHeight, straightAdditive = false)
            ?: return
        if (frame.isEmpty()) return
        val px = rawArray()
        val buffer = IntBuffer.wrap(px)
        // A software Canvas draws immediately, so the memory already holds every layer below this one.
        target.copyPixelsToBuffer(buffer)
        if (AndroidParticleMath.compositeRawPremultiplied(px, canvasWidth, canvasHeight, frame)) {
            holdsLightAboveAlpha = true
        }
        buffer.rewind()
        target.copyPixelsFromBuffer(buffer)
    }

    private fun drawWithCanvas(canvas: Canvas, project: ProjectState, item: OverlayItem, localMs: Long) {
        val frame = renderer.render(project, item, localMs, canvasWidth, canvasHeight) ?: return
        frame.glow?.let { drawGlow(canvas, it) }
        val layers = frame.layers ?: return
        val w = layers.width
        val h = layers.height
        if (w <= 0 || h <= 0) return
        val bmp = scratchFor(w, h)
        srcRect.set(0, 0, w, h)
        dstRect.set(layers.left, layers.top, layers.left + w, layers.top + h)
        // The software canvas draws synchronously, so one scratch bitmap serves both layers in turn.
        layers.normal?.let { px ->
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            canvas.drawBitmap(bmp, srcRect, dstRect, null)
        }
        layers.additive?.let { px ->
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            canvas.drawBitmap(bmp, srcRect, dstRect, addPaint)
        }
    }

    /**
     * Runs [block], which rewrites [target] through straight-alpha pixels (getPixels/setPixels would drop the
     * light stored above alpha), and puts that light back afterwards, dimmed by whatever [block] drew over it.
     */
    fun keepingLightAboveAlpha(target: Bitmap, block: () -> Unit) {
        if (!holdsLightAboveAlpha || target.width != canvasWidth || target.height != canvasHeight) {
            block()
            return
        }
        val n = canvasWidth * canvasHeight
        val px = rawArray()
        val keep = saved?.takeIf { it.size >= n } ?: IntArray(n).also { saved = it }
        val buffer = IntBuffer.wrap(px)
        target.copyPixelsToBuffer(buffer)
        if (!AndroidParticleMath.splitLightAboveAlpha(px, keep, n)) {
            block()
            return
        }
        buffer.rewind()
        target.copyPixelsFromBuffer(buffer)
        block()
        buffer.rewind()
        target.copyPixelsToBuffer(buffer)
        AndroidParticleMath.restoreLightAboveAlpha(px, keep, n)
        buffer.rewind()
        target.copyPixelsFromBuffer(buffer)
    }

    private fun rawArray(): IntArray {
        val n = canvasWidth * canvasHeight
        return raw?.takeIf { it.size >= n } ?: IntArray(n).also { raw = it }
    }

    private fun drawGlow(canvas: Canvas, glow: ParticleGlow) {
        val colors = IntArray(glow.positions.size) { glow.argbAt(it) }
        glowPaint.shader = RadialGradient(glow.x, glow.y, glow.radius, colors, glow.positions, Shader.TileMode.CLAMP)
        canvas.drawCircle(glow.x, glow.y, glow.radius, glowPaint)
        glowPaint.shader = null
    }

    /** A mutable bitmap of at least [w] x [h] (grows in 64 px steps up to the canvas size, never shrinks). */
    private fun scratchFor(w: Int, h: Int): Bitmap {
        val cur = scratch
        if (cur != null && !cur.isRecycled && cur.width >= w && cur.height >= h) return cur
        val nw = maxOf(cur?.width ?: 0, roundUp64(w)).coerceAtMost(canvasWidth).coerceAtLeast(w)
        val nh = maxOf(cur?.height ?: 0, roundUp64(h)).coerceAtMost(canvasHeight).coerceAtLeast(h)
        cur?.recycle()
        return Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888).also { scratch = it }
    }

    private fun roundUp64(v: Int): Int = (v + 63) and 63.inv()

    fun release() {
        scratch?.recycle()
        scratch = null
        raw = null
        saved = null
        holdsLightAboveAlpha = false
    }
}
