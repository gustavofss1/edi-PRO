package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Timing curves and geometry for the extended clip transitions (Zoom Desfocado, Chicote,
 * Giro 3D, Relógio, Persianas, Íris Coração, Tremor...). Desktop (Java2D) and Android (Canvas)
 * both read these so the two renderers draw the same motion.
 */
object TransitionMath {

    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Triangle that is 0 at both ends of the transition and 1 at the cut (p = 0.5). */
    fun cutBump(p: Float): Float = 1f - abs(2f * p.coerceIn(0f, 1f) - 1f)

    /** Smooth bell (0 at the ends, 1 at the cut) with zero slope at both ends. */
    fun cutBell(p: Float): Float = smoothstep(0f, 1f, cutBump(p))

    // ---------------------------------------------------------------- Chicote (whip pan)

    /** Fraction of the frame width travelled: slow, very fast through the cut, slow (quintic). */
    fun whipPosition(p: Float): Float {
        val x = p.coerceIn(0f, 1f)
        return if (x < 0.5f) {
            16f * x * x * x * x * x
        } else {
            val u = -2f * x + 2f
            1f - (u * u * u * u * u) / 2f
        }
    }

    /** Speed of [whipPosition] normalized to 1 at the cut. */
    fun whipVelocity(p: Float): Float {
        val x = p.coerceIn(0f, 1f)
        val u = if (x < 0.5f) 2f * x else 2f - 2f * x
        return u * u * u * u
    }

    /** Horizontal motion blur radius in pixels for a frame [width] pixels wide. */
    fun whipBlurRadiusPx(p: Float, width: Int): Float = whipVelocity(p) * width * 0.12f

    // ---------------------------------------------------------------- Zoom Desfocado

    data class ZoomLayer(val scale: Float, val blur: Float)

    /**
     * Outgoing clip zooms in while a zoom blur builds up; incoming clip starts zoomed in and
     * blurred, then settles. [incoming] picks which side of the cut to evaluate.
     */
    fun crossZoomLayer(p: Float, incoming: Boolean): ZoomLayer {
        val x = p.coerceIn(0f, 1f)
        val t = if (incoming) 2f * (1f - x) else 2f * x
        val k = (t * t).coerceAtMost(1.4f)
        return ZoomLayer(scale = 1f + 0.9f * k, blur = k.coerceAtMost(1f))
    }

    /** Opacity of the incoming layer; the swap happens inside the strongest blur. */
    fun crossZoomMix(p: Float): Float = smoothstep(0.4f, 0.6f, p)

    /** Scale spread of the zoom-blur stack at full blur (last copy is this much larger). */
    const val ZOOM_BLUR_SPREAD = 0.28f

    // ---------------------------------------------------------------- Giro 3D

    /**
     * Card flip around the vertical axis with real perspective, drawn as vertical strips.
     * Strip `i` spans `edgeX[i]..edgeX[i + 1]`; `halfHeight` is the projected half height at
     * each edge (the silhouette is the trapezoid through those points).
     */
    class FlipLayout(val stripCount: Int) {
        val edgeX = FloatArray(stripCount + 1)
        val halfHeight = FloatArray(stripCount + 1)
        val shade = FloatArray(stripCount)
        var showIncoming: Boolean = false
        var visible: Boolean = true
    }

    fun flipStripCount(width: Int): Int = (width / 16).coerceIn(24, 96)

    fun layoutFlip(p: Float, width: Int, height: Int, out: FlipLayout) {
        val e = MotionMath.easeInOutCubic(p.coerceIn(0f, 1f))
        val theta = e * PI.toFloat()
        val incoming = theta > PI.toFloat() * 0.5f
        val phi = if (incoming) theta - PI.toFloat() else theta
        val sinA = sin(phi)
        val cosA = cos(phi)
        out.showIncoming = incoming
        out.visible = cosA > 0.004f

        val w = width.toFloat()
        val h = height.toFloat()
        val halfW = w * 0.5f
        val cx = halfW
        val distance = 2.2f * max(w, h)
        // The card recedes a little while it is edge-on.
        val recede = 1f - 0.08f * abs(sinA)
        val n = out.stripCount
        for (i in 0..n) {
            val x = -halfW + w * i / n
            val z = x * sinA
            val persp = distance / (distance + z)
            out.edgeX[i] = cx + x * cosA * persp * recede
            out.halfHeight[i] = h * 0.5f * persp * recede
        }
        val turn = 1f - cosA
        for (i in 0 until n) {
            val xc = -halfW + w * (i + 0.5f) / n
            val depth = (xc * sinA / halfW).coerceIn(-1f, 1f)
            out.shade[i] = (turn * (0.45f + 0.35f * depth)).coerceIn(0f, 0.85f)
        }
    }

    // ---------------------------------------------------------------- Tremor (shake cut)

    data class ShakePose(
        val offsetX: Float,
        val offsetY: Float,
        val rotationDeg: Float,
        val scale: Float,
        val flash: Float
    )

    /** Offsets are fractions of the frame width / height; scale always covers the frame. */
    fun shake(p: Float): ShakePose {
        val x = p.coerceIn(0f, 1f)
        val env = cutBell(x)
        val n1 = 0.6f * sin(x * 61.3f + 0.4f) + 0.4f * sin(x * 127.1f + 1.9f)
        val n2 = 0.6f * sin(x * 73.7f + 2.2f) + 0.4f * sin(x * 151.9f + 0.7f)
        val n3 = sin(x * 47.9f + 1.1f)
        val flash = smoothstep(0.38f, 0.5f, x) * (1f - smoothstep(0.5f, 0.66f, x))
        return ShakePose(
            offsetX = 0.05f * env * n1,
            offsetY = 0.035f * env * n2,
            rotationDeg = 2.5f * env * n3,
            scale = 1f + 0.24f * env,
            flash = 0.35f * flash
        )
    }

    /** Progress used for the motion-blur ghost copy drawn behind the current pose. */
    fun shakeGhostProgress(p: Float): Float = (p - 0.03f).coerceAtLeast(0f)

    // ---------------------------------------------------------------- Relógio

    /** Clockwise sweep from 12 o'clock, in degrees (0..360). */
    fun clockSweepDegrees(p: Float): Float = 360f * MotionMath.easeInOutCubic(p)

    // ---------------------------------------------------------------- Cortina Diagonal

    /** Softness of the diagonal edge as a fraction of the frame diagonal. */
    const val DIAGONAL_FEATHER = 0.08f

    /**
     * Position of the soft edge centre along the top-left → bottom-right diagonal, in pixels
     * of projection onto the unit diagonal. Nothing is revealed at p = 0, everything at p = 1.
     */
    fun diagonalEdge(p: Float, width: Int, height: Int): Float {
        val diag = hypot(width.toFloat(), height.toFloat())
        val feather = diag * DIAGONAL_FEATHER
        return -feather * 0.5f + MotionMath.easeInOutCubic(p) * (diag + feather)
    }

    // ---------------------------------------------------------------- Persianas

    fun blindsSlatCount(width: Int, height: Int): Int {
        val minSide = min(width, height).coerceAtLeast(1).toFloat()
        return (height / (minSide * 0.2f)).roundToInt().coerceIn(6, 14)
    }

    /** How far slat [index] has turned (0 = closed over the outgoing clip, 1 = gone). */
    fun blindsSlatProgress(index: Int, count: Int, p: Float): Float {
        val n = count.coerceAtLeast(1)
        val stagger = 0.35f / n
        val span = 1f - stagger * (n - 1)
        val local = ((p.coerceIn(0f, 1f) - index * stagger) / span).coerceIn(0f, 1f)
        return MotionMath.easeInOutCubic(local)
    }

    // ---------------------------------------------------------------- Abrir ao Meio

    /** Each half of the outgoing clip slides this fraction of the half width outwards. */
    fun splitOffset(p: Float): Float = MotionMath.easeInOutCubic(p)

    /** Incoming clip gently settles from a slight zoom while the halves open. */
    fun splitIncomingScale(p: Float): Float = 1.08f - 0.08f * MotionMath.easeOutCubic(p)

    // ---------------------------------------------------------------- Íris Coração

    /**
     * Heart outline as (x, y) pairs, y pointing down, centred on its bounding box and scaled
     * so the larger half extent is 1.
     */
    fun heartOutline(points: Int = 120): FloatArray {
        val n = points.coerceAtLeast(16)
        val raw = FloatArray(n * 2)
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until n) {
            val t = 2.0 * PI * i / n
            val s = sin(t)
            val x = (16.0 * s * s * s).toFloat()
            val y = -(13.0 * cos(t) - 5.0 * cos(2 * t) - 2.0 * cos(3 * t) - cos(4 * t)).toFloat()
            raw[i * 2] = x
            raw[i * 2 + 1] = y
            minX = min(minX, x); maxX = max(maxX, x)
            minY = min(minY, y); maxY = max(maxY, y)
        }
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val half = max(maxX - minX, maxY - minY) * 0.5f
        for (i in 0 until n) {
            raw[i * 2] = (raw[i * 2] - cx) / half
            raw[i * 2 + 1] = (raw[i * 2 + 1] - cy) / half
        }
        return raw
    }

    fun pointInPolygon(px: Float, py: Float, poly: FloatArray): Boolean {
        val n = poly.size / 2
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[i * 2]
            val yi = poly[i * 2 + 1]
            val xj = poly[j * 2]
            val yj = poly[j * 2 + 1]
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * Smallest scale (pixels per unit of [heartOutline]) at which the heart centred on the
     * frame covers the whole frame. Sampling the frame border is enough: the heart is a
     * simply connected region, so containing the border means containing the inside.
     */
    fun heartCoverScale(width: Int, height: Int, outline: FloatArray): Float {
        val w = width.toFloat()
        val h = height.toFloat()
        val samples = 24
        val border = FloatArray(samples * 4 * 2)
        var k = 0
        for (i in 0 until samples) {
            val f = i.toFloat() / samples
            border[k++] = -w / 2 + w * f; border[k++] = -h / 2
            border[k++] = w / 2; border[k++] = -h / 2 + h * f
            border[k++] = w / 2 - w * f; border[k++] = h / 2
            border[k++] = -w / 2; border[k++] = h / 2 - h * f
        }
        fun covers(scale: Float): Boolean {
            var i = 0
            while (i < border.size) {
                if (!pointInPolygon(border[i] / scale, border[i + 1] / scale, outline)) return false
                i += 2
            }
            return true
        }
        var lo = hypot(w, h) * 0.25f
        var hi = hypot(w, h) * 8f
        repeat(32) {
            val mid = (lo + hi) * 0.5f
            if (covers(mid)) hi = mid else lo = mid
        }
        return hi * 1.04f
    }

    /** Heart size (pixels per outline unit) for progress [p]. */
    fun heartScale(p: Float, coverScale: Float): Float = coverScale * MotionMath.easeInOutCubic(p)

    // ---------------------------------------------------------------- Pixelizar

    /** Mosaic block size in pixels: grows towards the cut, shrinks back on the incoming clip. */
    fun pixelateBlockSize(p: Float, width: Int, height: Int): Int {
        val b = cutBump(p)
        val maxBlock = max(width, height) / 16f
        return (1f + (maxBlock - 1f) * b * b).roundToInt().coerceAtLeast(1)
    }

    fun pixelateMix(p: Float): Float = smoothstep(0.42f, 0.58f, p)

    // ---------------------------------------------------------------- Desfoque

    fun blurDissolveRadiusPx(p: Float, width: Int, height: Int): Float =
        max(width, height) * 0.025f * cutBell(p)

    // ---------------------------------------------------------------- Queima de Filme / Vazamento de Luz

    /** Outgoing → incoming swap hidden inside the brightest part of the burn. */
    fun filmBurnMix(p: Float): Float = smoothstep(0.42f, 0.58f, p)
}
