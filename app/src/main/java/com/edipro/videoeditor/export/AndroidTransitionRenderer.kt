package com.edipro.videoeditor.export

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.edipro.videoeditor.ai.TransitionPixelFx
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.TransitionMath
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * android.graphics renderer for the extended clip transitions (Dissolver Luma, Zoom Desfocado,
 * Chicote, Giro 3D, Relógio, Persianas, Íris Coração, Queima de Filme...), mirroring the desktop
 * compositor: pixel looks run the shared [TransitionPixelFx] kernels on `getPixels` arrays,
 * shape and motion looks use Canvas with [TransitionMath] geometry.
 */
internal class AndroidTransitionRenderer(private val width: Int, private val height: Int) {

    private val count = width * height
    private val scratch = TransitionPixelFx.Scratch()
    private val pixA: IntArray by lazy { IntArray(count) }
    private val pixB: IntArray by lazy { IntArray(count) }
    private val pixOut: IntArray by lazy { IntArray(count) }
    private val outBitmap: Bitmap by lazy { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
    private var halfSrc: Bitmap? = null
    private var halfAcc: Bitmap? = null
    private var flipLayout: TransitionMath.FlipLayout? = null
    private val heartOutline: FloatArray by lazy { TransitionMath.heartOutline(120) }
    private val heartCover: Float by lazy { TransitionMath.heartCoverScale(width, height, heartOutline) }
    private val sampleGrid = IntArray(16 * 16)
    private val fullRect = RectF(0f, 0f, width.toFloat(), height.toFloat())
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val copyPaint = Paint()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, type: ClipTransitionType, progress: Float) {
        if (width <= 0 || height <= 0) return
        val p = progress.coerceIn(0f, 1f)
        when (type) {
            ClipTransitionType.LUMA_DISSOLVE -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.lumaDissolve(a, b, out, count, p)
            }
            ClipTransitionType.WHIP_LEFT -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.whipPan(a, b, out, width, height, p, -1, scratch)
            }
            ClipTransitionType.WHIP_RIGHT -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.whipPan(a, b, out, width, height, p, 1, scratch)
            }
            ClipTransitionType.WIPE_DIAGONAL -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.diagonalWipe(a, b, out, width, height, p)
            }
            ClipTransitionType.FILM_BURN -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.filmBurn(a, b, out, width, height, p, scratch)
            }
            ClipTransitionType.LIGHT_LEAK -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.lightLeak(a, b, out, width, height, p, scratch)
            }
            ClipTransitionType.PIXELATE -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.pixelateTransition(a, b, out, width, height, p, scratch)
            }
            ClipTransitionType.BLUR_DISSOLVE -> pixelPass(canvas, frameA, frameB) { a, b, out ->
                TransitionPixelFx.blurTransition(a, b, out, width, height, p, scratch)
            }
            ClipTransitionType.CROSS_ZOOM -> crossZoom(canvas, frameA, frameB, p)
            ClipTransitionType.FLIP_3D -> flip3d(canvas, frameA, frameB, p)
            ClipTransitionType.SHAKE_CUT -> shakeCut(canvas, frameA, frameB, p)
            ClipTransitionType.CLOCK_WIPE -> clockWipe(canvas, frameA, frameB, p)
            ClipTransitionType.HEART_IRIS -> heartIris(canvas, frameA, frameB, p)
            ClipTransitionType.BLINDS -> blinds(canvas, frameA, frameB, p)
            ClipTransitionType.SPLIT_REVEAL -> splitReveal(canvas, frameA, frameB, p)
            else -> drawScaled(canvas, if (p < 0.5f) frameA else frameB, 1f, 1f)
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun readPixels(src: Bitmap, dst: IntArray) {
        if (src.width == width && src.height == height) {
            src.getPixels(dst, 0, width, 0, 0, width, height)
        } else {
            val fitted = Bitmap.createScaledBitmap(src, width, height, true)
            fitted.getPixels(dst, 0, width, 0, 0, width, height)
            if (fitted !== src) fitted.recycle()
        }
    }

    private inline fun pixelPass(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, kernel: (IntArray, IntArray, IntArray) -> Unit) {
        val a = pixA
        val b = pixB
        val out = pixOut
        readPixels(frameA, a)
        readPixels(frameB, b)
        kernel(a, b, out)
        outBitmap.setPixels(out, 0, width, 0, 0, width, height)
        canvas.drawBitmap(outBitmap, 0f, 0f, null)
    }

    private fun drawScaled(
        canvas: Canvas,
        bmp: Bitmap,
        scale: Float,
        alpha: Float,
        targetW: Float = width.toFloat(),
        targetH: Float = height.toFloat()
    ) {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        if (a <= 1) return
        bitmapPaint.alpha = a
        canvas.save()
        canvas.translate(targetW * 0.5f, targetH * 0.5f)
        if (scale != 1f) canvas.scale(scale, scale)
        canvas.drawBitmap(bmp, null, RectF(-targetW * 0.5f, -targetH * 0.5f, targetW * 0.5f, targetH * 0.5f), bitmapPaint)
        canvas.restore()
        bitmapPaint.alpha = 255
    }

    /** Paint that fills any shape with [bmp] mapped onto the full frame (anti-aliased edges). */
    private fun textured(bmp: Bitmap): Paint {
        val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        if (bmp.width != width || bmp.height != height) {
            val m = Matrix()
            m.setScale(width.toFloat() / bmp.width.coerceAtLeast(1), height.toFloat() / bmp.height.coerceAtLeast(1))
            shader.setLocalMatrix(m)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = shader
        return paint
    }

    private fun reusable(cur: Bitmap?, w: Int, h: Int): Bitmap =
        if (cur != null && !cur.isRecycled && cur.width == w && cur.height == h) cur
        else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    private fun sampleAverage(bmp: Bitmap): Int {
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) return Color.BLACK
        for (j in 0 until 16) {
            val y = ((j + 0.5f) * bh / 16f).toInt().coerceIn(0, bh - 1)
            for (i in 0 until 16) {
                val x = ((i + 0.5f) * bw / 16f).toInt().coerceIn(0, bw - 1)
                sampleGrid[j * 16 + i] = bmp.getPixel(x, y)
            }
        }
        return TransitionPixelFx.averageColor(sampleGrid, 16, 16)
    }

    // ------------------------------------------------------------------ Zoom Desfocado

    private fun crossZoom(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        val mix = TransitionMath.crossZoomMix(p)
        val la = TransitionMath.crossZoomLayer(p, incoming = false)
        val lb = TransitionMath.crossZoomLayer(p, incoming = true)
        val blur = la.blur * (1f - mix) + lb.blur * mix
        val blurWeight = (blur / 0.3f).coerceIn(0f, 1f)
        if (blurWeight < 1f) {
            if (mix < 1f) drawScaled(canvas, frameA, la.scale, 1f)
            if (mix > 0f) drawScaled(canvas, frameB, lb.scale, mix)
        }
        if (blur < 0.02f) return

        val hw = max(1, width / 2)
        val hh = max(1, height / 2)
        val src = reusable(halfSrc, hw, hh).also { halfSrc = it }
        val acc = reusable(halfAcc, hw, hh).also { halfAcc = it }
        val srcCanvas = Canvas(src)
        srcCanvas.drawColor(Color.BLACK)
        if (mix < 1f) drawScaled(srcCanvas, frameA, la.scale, 1f, hw.toFloat(), hh.toFloat())
        if (mix > 0f) drawScaled(srcCanvas, frameB, lb.scale, mix, hw.toFloat(), hh.toFloat())

        val accCanvas = Canvas(acc)
        val copies = 3 + (5f * (blur / 0.5f).coerceIn(0f, 1f)).roundToInt()
        for (i in 0 until copies) {
            val sc = 1f + TransitionMath.ZOOM_BLUR_SPREAD * blur * i / (copies - 1)
            copyPaint.alpha = (255f / (i + 1)).roundToInt().coerceIn(1, 255)
            accCanvas.save()
            accCanvas.translate(hw * 0.5f, hh * 0.5f)
            accCanvas.scale(sc, sc)
            accCanvas.drawBitmap(src, -hw * 0.5f, -hh * 0.5f, copyPaint)
            accCanvas.restore()
        }
        copyPaint.alpha = 255
        bitmapPaint.alpha = (blurWeight * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(acc, null, fullRect, bitmapPaint)
        bitmapPaint.alpha = 255
    }

    // ------------------------------------------------------------------ Giro 3D

    private fun flip3d(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        val strips = TransitionMath.flipStripCount(width)
        val layout = flipLayout?.takeIf { it.stripCount == strips } ?: TransitionMath.FlipLayout(strips).also { flipLayout = it }
        TransitionMath.layoutFlip(p, width, height, layout)

        val tint = TransitionPixelFx.flipBackdropColors(sampleAverage(frameA), sampleAverage(frameB), p)
        val radius = max(1f, hypot(width.toFloat(), height.toFloat()) * 0.5f)
        val backdrop = Paint(Paint.ANTI_ALIAS_FLAG)
        backdrop.shader = RadialGradient(width * 0.5f, height * 0.5f, radius, tint[0], tint[1], Shader.TileMode.CLAMP)
        canvas.drawRect(fullRect, backdrop)
        if (!layout.visible) return

        val img = if (layout.showIncoming) frameB else frameA
        val n = layout.stripCount
        val cy = height * 0.5f
        // Strips are drawn unclipped, then the thin backdrop wedges above and below the slanted
        // card edges are repainted (anti-aliased), exactly like the desktop compositor.
        val iw = img.width
        val ih = img.height
        val srcRect = Rect()
        val dstRect = RectF()
        var maxHalf = 0f
        var prevX = layout.edgeX[0].roundToInt()
        for (i in 0 until n) {
            val x1 = prevX
            val x2 = layout.edgeX[i + 1].roundToInt()
            prevX = x2
            if (x2 <= x1) continue
            val half = max(layout.halfHeight[i], layout.halfHeight[i + 1])
            if (half > maxHalf) maxHalf = half
            srcRect.set((i * iw / n.toFloat()).roundToInt(), 0, ((i + 1) * iw / n.toFloat()).roundToInt(), ih)
            dstRect.set(x1.toFloat(), floor(cy - half), x2.toFloat(), ceil(cy + half))
            canvas.drawBitmap(img, srcRect, dstRect, bitmapPaint)
            val shade = (layout.shade[i] * 255f).roundToInt()
            if (shade > 2) {
                fillPaint.color = Color.argb(min(shade, 255), 0, 0, 0)
                canvas.drawRect(dstRect, fillPaint)
            }
        }
        val left = layout.edgeX[0].roundToInt().toFloat()
        val right = layout.edgeX[n].roundToInt().toFloat()
        val outer = maxHalf + 2f
        if (right > left && abs(layout.halfHeight[0] - layout.halfHeight[n]) > 0.25f) {
            val wedges = Path()
            wedges.moveTo(left, cy - outer)
            wedges.lineTo(right, cy - outer)
            wedges.lineTo(right, cy - layout.halfHeight[n])
            wedges.lineTo(left, cy - layout.halfHeight[0])
            wedges.close()
            wedges.moveTo(left, cy + outer)
            wedges.lineTo(right, cy + outer)
            wedges.lineTo(right, cy + layout.halfHeight[n])
            wedges.lineTo(left, cy + layout.halfHeight[0])
            wedges.close()
            canvas.drawPath(wedges, backdrop)
        }
    }

    // ------------------------------------------------------------------ Tremor

    private fun shakeCut(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        val pose = TransitionMath.shake(p)
        drawShakePose(canvas, if (p < 0.5f) frameA else frameB, pose, 1f)
        val env = TransitionMath.cutBell(p)
        if (env > 0.05f) {
            val gp = TransitionMath.shakeGhostProgress(p)
            drawShakePose(canvas, if (gp < 0.5f) frameA else frameB, TransitionMath.shake(gp), 0.38f * env)
        }
        if (pose.flash > 0.01f) {
            canvas.drawColor(Color.argb((pose.flash * 255f).roundToInt().coerceIn(0, 255), 255, 255, 255))
        }
    }

    private fun drawShakePose(canvas: Canvas, bmp: Bitmap, pose: TransitionMath.ShakePose, alpha: Float) {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        if (a <= 1) return
        bitmapPaint.alpha = a
        canvas.save()
        canvas.translate(width * (0.5f + pose.offsetX), height * (0.5f + pose.offsetY))
        canvas.rotate(pose.rotationDeg)
        canvas.scale(pose.scale, pose.scale)
        canvas.drawBitmap(bmp, null, RectF(-width * 0.5f, -height * 0.5f, width * 0.5f, height * 0.5f), bitmapPaint)
        canvas.restore()
        bitmapPaint.alpha = 255
    }

    // ------------------------------------------------------------------ Relógio / Íris Coração

    private fun clockWipe(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        val sweep = TransitionMath.clockSweepDegrees(p)
        if (sweep >= 359.95f) {
            drawScaled(canvas, frameB, 1f, 1f)
            return
        }
        drawScaled(canvas, frameA, 1f, 1f)
        if (sweep <= 0.05f) return
        val r = hypot(width.toFloat(), height.toFloat())
        val cx = width * 0.5f
        val cy = height * 0.5f
        // drawArc with useCenter = true draws the pie wedge; -90 degrees is 12 o'clock.
        canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, sweep, true, textured(frameB))
    }

    private fun heartIris(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        if (p >= 1f) {
            drawScaled(canvas, frameB, 1f, 1f)
            return
        }
        drawScaled(canvas, frameA, 1f, 1f)
        val scale = TransitionMath.heartScale(p, heartCover)
        if (scale < 0.5f) return
        val outline = heartOutline
        val cx = width * 0.5f
        val cy = height * 0.5f
        val path = Path()
        path.moveTo(cx + outline[0] * scale, cy + outline[1] * scale)
        var i = 2
        while (i < outline.size) {
            path.lineTo(cx + outline[i] * scale, cy + outline[i + 1] * scale)
            i += 2
        }
        path.close()
        canvas.drawPath(path, textured(frameB))
    }

    // ------------------------------------------------------------------ Persianas

    private fun blinds(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        drawScaled(canvas, frameB, 1f, 1f)
        val n = TransitionMath.blindsSlatCount(width, height)
        val iw = frameA.width
        val ih = frameA.height
        val srcRect = Rect()
        val dstRect = RectF()
        for (i in 0 until n) {
            val t = TransitionMath.blindsSlatProgress(i, n, p)
            if (t >= 0.999f) continue
            val y0 = i * height / n
            val y1 = (i + 1) * height / n
            val visible = (y1 - y0) * (1f - t)
            val mid = (y0 + y1) * 0.5f
            val dy1 = (mid - visible * 0.5f).roundToInt()
            val dy2 = (mid + visible * 0.5f).roundToInt()
            if (dy2 <= dy1) continue
            srcRect.set(0, i * ih / n, iw, (i + 1) * ih / n)
            dstRect.set(0f, dy1.toFloat(), width.toFloat(), dy2.toFloat())
            canvas.drawBitmap(frameA, srcRect, dstRect, bitmapPaint)
            val shade = (t * 0.55f * 255f).roundToInt()
            if (shade > 2) {
                fillPaint.color = Color.argb(min(shade, 255), 0, 0, 0)
                canvas.drawRect(dstRect, fillPaint)
            }
        }
    }

    // ------------------------------------------------------------------ Abrir ao Meio

    private fun splitReveal(canvas: Canvas, frameA: Bitmap, frameB: Bitmap, p: Float) {
        drawScaled(canvas, frameB, TransitionMath.splitIncomingScale(p), 1f)
        val half = width / 2
        val off = (TransitionMath.splitOffset(p) * half).roundToInt()
        if (off >= half) return
        val iw = frameA.width
        val ih = frameA.height
        canvas.drawBitmap(frameA, Rect(0, 0, iw / 2, ih), RectF((-off).toFloat(), 0f, (half - off).toFloat(), height.toFloat()), bitmapPaint)
        canvas.drawBitmap(frameA, Rect(iw / 2, 0, iw, ih), RectF((half + off).toFloat(), 0f, (width + off).toFloat(), height.toFloat()), bitmapPaint)

        val shadowAlpha = (0.6f * (1f - TransitionMath.smoothstep(0.75f, 1f, p)) * 255f).roundToInt()
        if (off > 0 && shadowAlpha > 2) {
            val shadowW = max(2f, width * 0.06f)
            val dark = Color.argb(shadowAlpha, 0, 0, 0)
            val clear = Color.argb(0, 0, 0, 0)
            val leftEdge = (half - off).toFloat()
            val rightEdge = (half + off).toFloat()
            fillPaint.color = Color.BLACK
            fillPaint.shader = LinearGradient(leftEdge, 0f, leftEdge + shadowW, 0f, dark, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(leftEdge, 0f, min(leftEdge + shadowW, rightEdge), height.toFloat(), fillPaint)
            fillPaint.shader = LinearGradient(rightEdge, 0f, rightEdge - shadowW, 0f, dark, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(max(leftEdge, rightEdge - shadowW), 0f, rightEdge, height.toFloat(), fillPaint)
            fillPaint.shader = null
        }
    }
}
