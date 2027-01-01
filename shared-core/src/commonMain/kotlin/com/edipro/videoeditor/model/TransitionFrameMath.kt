package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One main-clip frame of a transition, as the compositor lays it over the canvas. During a transition each clip is
 * first rendered full-canvas with its own [ClipPlacement] (clip A = outgoing, clip B = incoming); the transition then
 * pushes, slides, zooms, spins, flips, slices or reveals those frames. Frame px and canvas px have the same size, so
 * a point of the clip lands at `map(placement.canvasPxOfSourceUv(u, v))`.
 *
 * Built by [ClipPlacementMath.transitionFrames], which follows `DesktopFrameCompositor.drawTransition` and
 * `DesktopTransitionFx` (pixelSnap = true) and the android export `drawAndroidTransition` and
 * `AndroidTransitionRenderer` (pixelSnap = false), which draw the same geometry from the same [TransitionMath].
 * Where a transition smears the picture (the zoom blur of CROSS_ZOOM, the blur passes of WHIP and BLUR_DISSOLVE,
 * which run on a shrunk copy), the frame follows where the smeared picture sits on average; the faint lagging copy
 * of SHAKE_CUT and the mosaic of PIXELATE do not move it.
 */
class TransitionFrame internal constructor(
    /** True for the incoming clip (B), false for the outgoing clip (A). */
    val incoming: Boolean,
    /**
     * The renderer draws this frame during this part of the transition. A frame that is fading, zooming, sliding or
     * being revealed in or out counts for that whole part, also on the instants where its opacity or visible area is
     * momentarily 0, so whatever follows it does not jump for one frame. A frame the renderer does not draw at all at
     * this progress (the other half of FADE_BLACK, ZOOM, SPIN or SHAKE_CUT, FILM_BURN and PIXELATE before the swap,
     * the back side of FLIP_3D, the other clip of GLITCH_RGB while the glitch is off) is not drawn.
     */
    val drawn: Boolean,
    /** Drawn after (above) the other frame. */
    val onTop: Boolean,
    private val warp: TransitionWarp,
    private val alpha: Float,
    private val reveal: ((Double, Double) -> Float)?
) {
    /**
     * Frame px -> canvas px when the whole frame moves rigidly (every type but FLIP_3D, BLINDS, GLITCH_RGB and the
     * outgoing halves of SPLIT_REVEAL, which warp it piecewise); null otherwise. `placement.then(affine)` is then the placement
     * of the clip on the final canvas.
     */
    val affine: Affine2D?
        get() = (warp as? TransitionWarp.Rigid)?.m

    /** Frame px -> canvas px. */
    fun map(x: Double, y: Double): Pair<Double, Double> = warp.map(x, y)

    /** Canvas px -> frame px; null where none of this frame's pixels is drawn at that canvas point. */
    fun unmap(x: Double, y: Double): Pair<Double, Double>? = if (drawn) warp.unmap(x, y) else null

    /** A small displacement ([dx], [dy]) at frame px ([x], [y]) as it appears on the canvas (local linear part). */
    fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double> = warp.mapVector(x, y, dx, dy)

    /** On-screen size factor at frame px ([x], [y]): the square root of the local area scale. */
    fun localScale(x: Double, y: Double): Double {
        val (ax, ay) = mapVector(x, y, 1.0, 0.0)
        val (bx, by) = mapVector(x, y, 0.0, 1.0)
        return sqrt(abs(ax * by - ay * bx))
    }

    /** How opaque this frame is at canvas point ([x], [y]) by itself (0 where it is not drawn), 0..1. */
    fun opacityAt(x: Double, y: Double): Float {
        if (!drawn || alpha <= 0f) return 0f
        if (warp.unmap(x, y) == null) return 0f
        val r = reveal?.invoke(x, y) ?: 1f
        return (alpha * r).coerceIn(0f, 1f)
    }
}

/** Both main-clip frames of a transition at one instant (see [ClipPlacementMath.transitionFrames]). */
class TransitionFrames internal constructor(val outgoing: TransitionFrame, val incoming: TransitionFrame) {

    fun frame(incoming: Boolean): TransitionFrame = if (incoming) this.incoming else outgoing

    /**
     * Share of the final canvas pixel at ([x], [y]) that comes from the frame of the incoming ([incoming] = true) or
     * outgoing clip: the top frame over the bottom one. The rest is the backdrop (black, white or a flash colour).
     */
    fun shareAt(x: Double, y: Double, incoming: Boolean): Float {
        val top = if (this.incoming.onTop) this.incoming else outgoing
        val bottom = if (top === this.incoming) outgoing else this.incoming
        val cTop = top.opacityAt(x, y)
        return if (frame(incoming) === top) cTop else (1f - cTop) * bottom.opacityAt(x, y)
    }
}

/** Canvas warp of a transition frame (frame px <-> canvas px). */
internal sealed class TransitionWarp {
    abstract fun map(x: Double, y: Double): Pair<Double, Double>
    abstract fun unmap(x: Double, y: Double): Pair<Double, Double>?
    abstract fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double>

    /** The whole frame through one affine transform; [unmap] is null outside the frame rectangle. */
    class Rigid(val m: Affine2D, private val frameW: Int, private val frameH: Int) : TransitionWarp() {
        private val inv = m.inverse()

        override fun map(x: Double, y: Double): Pair<Double, Double> = m.map(x, y)

        override fun unmap(x: Double, y: Double): Pair<Double, Double>? {
            val p = inv?.map(x, y) ?: return null
            val eps = 1e-6
            if (p.first < -eps || p.first > frameW + eps || p.second < -eps || p.second > frameH + eps) return null
            return p
        }

        override fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double> = m.mapVector(dx, dy)
    }

    /**
     * "Giro 3D": the card is drawn as vertical strips, strip `i` copying frame columns `[sx1, sx2)` into canvas
     * `[x1, x2) x [y1, y2)`; the slanted top and bottom edges are restored by repainting the backdrop outside the
     * trapezoid through the card corners.
     */
    class Strips(
        private val frameW: Int,
        private val frameH: Int,
        private val visible: Boolean,
        private val x1: IntArray,
        private val x2: IntArray,
        private val sx1: IntArray,
        private val sx2: IntArray,
        private val y1: IntArray,
        private val y2: IntArray,
        private val cy: Double,
        private val left: Double,
        private val right: Double,
        private val halfLeft: Double,
        private val halfRight: Double,
        private val wedges: Boolean
    ) : TransitionWarp() {
        private val n = x1.size

        private fun stripOfFrameX(x: Double): Int {
            var i = floor(x * n / frameW.coerceAtLeast(1)).toInt().coerceIn(0, n - 1)
            while (i > 0 && x < sx1[i]) i--
            while (i < n - 1 && x >= sx2[i]) i++
            return i
        }

        override fun map(x: Double, y: Double): Pair<Double, Double> {
            val i = stripOfFrameX(x)
            val sw = (sx2[i] - sx1[i]).toDouble()
            val cx = if (sw > 0.0) x1[i] + (x - sx1[i]) * (x2[i] - x1[i]) / sw else x1[i].toDouble()
            val cyy = y1[i] + y * (y2[i] - y1[i]) / frameH.coerceAtLeast(1)
            return Pair(cx, cyy)
        }

        override fun unmap(x: Double, y: Double): Pair<Double, Double>? {
            if (!visible) return null
            for (i in 0 until n) {
                if (x2[i] <= x1[i] || x < x1[i] || x >= x2[i]) continue
                if (y < y1[i] || y >= y2[i]) return null
                if (wedges && right > left) {
                    val f = ((x - left) / (right - left)).coerceIn(0.0, 1.0)
                    val half = halfLeft + (halfRight - halfLeft) * f
                    if (abs(y - cy) > half) return null
                }
                val fx = sx1[i] + (x - x1[i]) * (sx2[i] - sx1[i]) / (x2[i] - x1[i]).toDouble()
                val fy = (y - y1[i]) * frameH / (y2[i] - y1[i]).toDouble()
                return Pair(fx, fy)
            }
            return null
        }

        override fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double> {
            val i = stripOfFrameX(x)
            val sw = (sx2[i] - sx1[i]).toDouble()
            val kx = if (sw > 0.0) (x2[i] - x1[i]) / sw else 0.0
            val ky = (y2[i] - y1[i]).toDouble() / frameH.coerceAtLeast(1)
            return Pair(dx * kx, dy * ky)
        }
    }

    /**
     * "Persianas": slat `i` of the outgoing frame (frame rows `[sy1, sy2)`) is squeezed into canvas rows
     * `[dy1, dy2)` around its middle while it turns; a slat that has turned away is not drawn (its rows then follow
     * the squeeze towards the middle line, which is where they vanished).
     */
    class Slats(
        private val frameW: Int,
        private val frameH: Int,
        private val sy1: IntArray,
        private val sy2: IntArray,
        private val dy1: IntArray,
        private val dy2: IntArray,
        private val drawnSlat: BooleanArray,
        private val mid: FloatArray,
        private val keep: FloatArray
    ) : TransitionWarp() {
        private val n = sy1.size

        private fun slatOfFrameY(y: Double): Int {
            var i = floor(y * n / frameH.coerceAtLeast(1)).toInt().coerceIn(0, n - 1)
            while (i > 0 && y < sy1[i]) i--
            while (i < n - 1 && y >= sy2[i]) i++
            return i
        }

        private fun ratio(i: Int): Double {
            val sh = (sy2[i] - sy1[i]).toDouble()
            return if (drawnSlat[i] && sh > 0.0) (dy2[i] - dy1[i]) / sh else keep[i].toDouble()
        }

        override fun map(x: Double, y: Double): Pair<Double, Double> {
            val i = slatOfFrameY(y)
            val cy = if (drawnSlat[i]) {
                dy1[i] + (y - sy1[i]) * ratio(i)
            } else {
                mid[i] + (y - (sy1[i] + sy2[i]) * 0.5) * keep[i]
            }
            return Pair(x, cy)
        }

        override fun unmap(x: Double, y: Double): Pair<Double, Double>? {
            if (x < 0.0 || x > frameW) return null
            for (i in 0 until n) {
                if (!drawnSlat[i] || y < dy1[i] || y >= dy2[i]) continue
                return Pair(x, sy1[i] + (y - dy1[i]) / ratio(i))
            }
            return null
        }

        override fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double> =
            Pair(dx, dy * ratio(slatOfFrameY(y)))
    }

    /**
     * "Glitch RGB": the base clip at its place, with five horizontal bands (canvas rows `[s*bandH, (s+1)*bandH)`)
     * repainted at 85 % by one clip or the other shifted sideways by `shift[s]` px. [showsSelf] marks the bands
     * that repaint this frame; the base frame also shows (faintly, or fully outside the bands) at its place.
     */
    class Bands(
        private val frameW: Int,
        private val frameH: Int,
        private val ox: Double,
        private val oy: Double,
        private val bandH: Double,
        private val shift: DoubleArray,
        private val showsSelf: BooleanArray,
        private val isBase: Boolean
    ) : TransitionWarp() {
        private fun bandOfCanvasY(y: Double): Int {
            if (shift.isEmpty() || y < 0.0 || bandH <= 0.0) return -1
            val b = floor(y / bandH).toInt()
            return if (b < shift.size) b else -1
        }

        private fun inside(fx: Double, fy: Double): Boolean {
            val eps = 1e-6
            return fx >= -eps && fx <= frameW + eps && fy >= -eps && fy <= frameH + eps
        }

        override fun map(x: Double, y: Double): Pair<Double, Double> {
            val band = bandOfCanvasY(y + oy)
            return if (band >= 0 && showsSelf[band]) Pair(x + ox + shift[band], y + oy) else Pair(x + ox, y + oy)
        }

        override fun unmap(x: Double, y: Double): Pair<Double, Double>? {
            val band = bandOfCanvasY(y)
            if (band >= 0 && showsSelf[band]) {
                val fx = x - ox - shift[band]
                val fy = y - oy
                if (inside(fx, fy)) return Pair(fx, fy)
            }
            if (isBase) {
                val fx = x - ox
                val fy = y - oy
                if (inside(fx, fy)) return Pair(fx, fy)
            }
            return null
        }

        override fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double> = Pair(dx, dy)
    }

    /** "Abrir ao Meio": the outgoing frame's left half slides left by [off] px, its right half right. */
    class Halves(private val frameW: Int, private val frameH: Int, private val half: Int, private val off: Int) : TransitionWarp() {
        override fun map(x: Double, y: Double): Pair<Double, Double> =
            if (x < half) Pair(x - off, y) else Pair(x + off, y)

        override fun unmap(x: Double, y: Double): Pair<Double, Double>? {
            if (off >= half || y < 0.0 || y > frameH) return null
            return when {
                x >= -off && x < half - off -> Pair(x + off, y)
                x >= half + off && x < frameW + off -> Pair(x - off, y)
                else -> null
            }
        }

        override fun mapVector(x: Double, y: Double, dx: Double, dy: Double): Pair<Double, Double> = Pair(dx, dy)
    }
}

/** The per-type transition geometry behind [ClipPlacementMath.transitionFrames]. */
internal object TransitionFrameMath {

    private val heartOutline: FloatArray by lazy { TransitionMath.heartOutline(120) }

    private class HeartCover(val w: Int, val h: Int, val scale: Float)

    private var heartCover: HeartCover? = null

    /** [TransitionMath.heartCoverScale] for the renderers' 120-point outline (slow: cached for the last canvas size). */
    private fun heartCoverScale(w: Int, h: Int): Float {
        val cached = heartCover
        if (cached != null && cached.w == w && cached.h == h) return cached.scale
        val s = TransitionMath.heartCoverScale(w, h, heartOutline)
        heartCover = HeartCover(w, h, s)
        return s
    }

    fun frames(type: ClipTransitionType, progress: Float, canvasW: Int, canvasH: Int, pixelSnap: Boolean): TransitionFrames {
        val w = canvasW.coerceAtLeast(1)
        val h = canvasH.coerceAtLeast(1)
        val fw = w.toDouble()
        val fh = h.toDouble()
        val p = progress.coerceIn(0f, 1f)
        val e = MotionMath.easeInOutCubic(p).toDouble()
        val identity = TransitionWarp.Rigid(Affine2D.IDENTITY, w, h)

        fun rigid(m: Affine2D): TransitionWarp = TransitionWarp.Rigid(m, w, h)

        // drawTransition's drawImg (desktop: drawImage at the Int -w/2, -h/2) and drawAndroidTransition's drawTransformed.
        fun moved(dx: Double = 0.0, dy: Double = 0.0, scale: Double = 1.0, rotDeg: Double = 0.0): TransitionWarp {
            val ox = if (pixelSnap) (-(w / 2)).toDouble() else -fw * 0.5
            val oy = if (pixelSnap) (-(h / 2)).toDouble() else -fh * 0.5
            var m = Affine2D.translate(ox, oy)
            if (scale != 1.0) m = m.then(Affine2D.scale(scale, scale))
            if (rotDeg != 0.0) m = m.then(Affine2D.rotate(rotDeg * PI / 180.0))
            return rigid(m.then(Affine2D.translate(fw * 0.5 + dx, fh * 0.5 + dy)))
        }

        // DesktopTransitionFx.drawScaled / AndroidTransitionRenderer.drawScaled: scale about the canvas centre.
        fun scaled(s: Double): TransitionWarp =
            if (s == 1.0) identity
            else rigid(Affine2D.translate(-fw * 0.5, -fh * 0.5).then(Affine2D.scale(s, s)).then(Affine2D.translate(fw * 0.5, fh * 0.5)))

        fun frame(
            incoming: Boolean,
            drawn: Boolean,
            onTop: Boolean = incoming,
            warp: TransitionWarp = identity,
            alpha: Float = 1f,
            reveal: ((Double, Double) -> Float)? = null
        ) = TransitionFrame(incoming, drawn, onTop, warp, if (drawn) alpha.coerceIn(0f, 1f) else 0f, reveal)

        // drawTransition's drawImg centres every frame with the Int -w/2 (half a pixel off on an odd size).
        val placed = moved()

        fun swapAtCut(): TransitionFrames {
            val showB = p >= 0.5f
            return TransitionFrames(frame(false, !showB, warp = placed), frame(true, showB, warp = placed))
        }

        return when (type) {
            ClipTransitionType.NONE, ClipTransitionType.FLASH -> swapAtCut()
            ClipTransitionType.GLITCH_RGB -> glitch(p, w, h, pixelSnap)
            ClipTransitionType.DISSOLVE -> TransitionFrames(frame(false, true, warp = placed), frame(true, true, warp = placed, alpha = e.toFloat()))
            ClipTransitionType.FADE_BLACK, ClipTransitionType.FADE_WHITE ->
                if (p < 0.5f) {
                    TransitionFrames(frame(false, true, warp = placed, alpha = 1f - p * 2f), frame(true, false, warp = placed))
                } else {
                    TransitionFrames(frame(false, false, warp = placed), frame(true, true, warp = placed, alpha = (p - 0.5f) * 2f))
                }
            ClipTransitionType.SLIDE_LEFT -> TransitionFrames(frame(false, true, warp = placed), frame(true, true, warp = moved(dx = fw * (1.0 - e))))
            ClipTransitionType.SLIDE_RIGHT -> TransitionFrames(frame(false, true, warp = placed), frame(true, true, warp = moved(dx = -fw * (1.0 - e))))
            ClipTransitionType.SLIDE_UP -> TransitionFrames(frame(false, true, warp = placed), frame(true, true, warp = moved(dy = fh * (1.0 - e))))
            ClipTransitionType.SLIDE_DOWN -> TransitionFrames(frame(false, true, warp = placed), frame(true, true, warp = moved(dy = -fh * (1.0 - e))))
            ClipTransitionType.PUSH_LEFT -> TransitionFrames(
                frame(false, true, warp = moved(dx = -fw * e)),
                frame(true, true, warp = moved(dx = fw * (1.0 - e)))
            )
            ClipTransitionType.ZOOM_IN ->
                if (p < 0.5f) {
                    val t = p * 2f
                    TransitionFrames(frame(false, true, warp = moved(scale = 1.0 + t * 0.55), alpha = 1f - t * 0.4f), frame(true, false, warp = placed))
                } else {
                    val t = (p - 0.5f) * 2f
                    val s = 0.72 + 0.28 * MotionMath.easeOutCubic(t)
                    TransitionFrames(frame(false, false, warp = placed), frame(true, true, warp = moved(scale = s), alpha = 0.6f + t * 0.4f))
                }
            ClipTransitionType.ZOOM_OUT ->
                if (p < 0.5f) {
                    val t = p * 2f
                    val s = (1.0 - t * 0.32).coerceAtLeast(0.2)
                    TransitionFrames(frame(false, true, warp = moved(scale = s), alpha = 1f - t * 0.4f), frame(true, false, warp = placed))
                } else {
                    val t = (p - 0.5f) * 2f
                    val s = 1.45 - 0.45 * MotionMath.easeOutCubic(t)
                    TransitionFrames(frame(false, false, warp = placed), frame(true, true, warp = moved(scale = s), alpha = 0.6f + t * 0.4f))
                }
            ClipTransitionType.SPIN ->
                if (p < 0.5f) {
                    val t = MotionMath.easeInOutCubic(p * 2f).toDouble()
                    TransitionFrames(
                        frame(false, true, warp = moved(scale = 1.0 + t * 0.4, rotDeg = t * 90.0), alpha = (1.0 - t).toFloat()),
                        frame(true, false, warp = placed)
                    )
                } else {
                    val t = MotionMath.easeOutCubic((p - 0.5f) * 2f).toDouble()
                    TransitionFrames(
                        frame(false, false, warp = placed),
                        frame(true, true, warp = moved(scale = 0.75 + t * 0.25, rotDeg = -90.0 * (1.0 - t)), alpha = t.toFloat())
                    )
                }
            ClipTransitionType.WIPE_LEFT -> {
                val revealW = (fw * e).coerceIn(0.0, fw)
                TransitionFrames(frame(false, true, warp = placed), frame(true, true, warp = placed, reveal = { x, _ -> if (x < revealW) 1f else 0f }))
            }
            ClipTransitionType.WIPE_CIRCLE -> {
                val r = hypot(fw * 0.5, fh * 0.5) * e
                TransitionFrames(
                    frame(false, true, warp = placed),
                    frame(true, true, warp = placed, reveal = { x, y -> if (hypot(x - fw * 0.5, y - fh * 0.5) < r) 1f else 0f })
                )
            }
            ClipTransitionType.LUMA_DISSOLVE -> {
                // The incoming clip shows through the outgoing clip's darks first; a mid-grey pixel is the average.
                val soft = 0.22f
                val mid = ((p * (1f + soft) - 0.5f) / soft).coerceIn(0f, 1f)
                TransitionFrames(frame(false, true), frame(true, true, alpha = mid))
            }
            ClipTransitionType.CROSS_ZOOM -> {
                val mix = TransitionMath.crossZoomMix(p)
                val la = TransitionMath.crossZoomLayer(p, incoming = false)
                val lb = TransitionMath.crossZoomLayer(p, incoming = true)
                // The zoom blur is an equal-weight stack of copies scaled 1 .. 1 + spread * blur about the centre,
                // laid over the sharp frames with blurWeight: the smeared picture sits, on average, this much further out.
                val blur = la.blur * (1f - mix) + lb.blur * mix
                val blurWeight = (blur / 0.3f).coerceIn(0f, 1f)
                val smear = if (blur < 0.02f || blurWeight <= 0.004f) 1.0 else 1.0 + blurWeight * TransitionMath.ZOOM_BLUR_SPREAD * blur * 0.5
                TransitionFrames(
                    frame(false, mix < 1f, warp = scaled(la.scale * smear)),
                    frame(true, mix > 0f, warp = scaled(lb.scale * smear), alpha = mix)
                )
            }
            ClipTransitionType.WHIP_LEFT, ClipTransitionType.WHIP_RIGHT -> {
                // TransitionPixelFx.whipPan: a side-by-side push by a whole number of pixels, then a motion blur run
                // on a copy shrunk fx times across, which stretches the picture slightly toward the left edge.
                val shift = (TransitionMath.whipPosition(p) * w).roundToInt().toDouble()
                val radius = TransitionMath.whipBlurRadiusPx(p, w)
                val kx = if (radius >= 1.5f && w >= 4) resampleStretch(w, (radius / 5f).toInt().coerceIn(2, 16)) else 1.0
                val blur = Affine2D.scale(kx, 1.0)
                if (type == ClipTransitionType.WHIP_LEFT) {
                    TransitionFrames(
                        frame(false, true, warp = rigid(Affine2D.translate(-shift, 0.0).then(blur))),
                        frame(true, true, warp = rigid(Affine2D.translate(fw - shift, 0.0).then(blur)))
                    )
                } else {
                    TransitionFrames(
                        frame(false, true, warp = rigid(Affine2D.translate(shift, 0.0).then(blur))),
                        frame(true, true, warp = rigid(Affine2D.translate(shift - fw, 0.0).then(blur)))
                    )
                }
            }
            ClipTransitionType.FLIP_3D -> flip3d(p, w, h)
            ClipTransitionType.WIPE_DIAGONAL -> {
                val diag = hypot(w.toFloat(), h.toFloat()).coerceAtLeast(1f)
                val dirX = (w / diag).toDouble()
                val dirY = (h / diag).toDouble()
                val f = (diag * TransitionMath.DIAGONAL_FEATHER).coerceAtLeast(0.5f).toDouble()
                val start = TransitionMath.diagonalEdge(p, w, h) + f * 0.5
                TransitionFrames(
                    frame(false, true),
                    frame(true, true, reveal = { x, y ->
                        // TransitionPixelFx.linearWipe weights pixel (ix, iy) by (start - ix*dirX - iy*dirY) / feather.
                        ((start - (x - 0.5) * dirX - (y - 0.5) * dirY) / f).toFloat().coerceIn(0f, 1f)
                    })
                )
            }
            ClipTransitionType.CLOCK_WIPE -> {
                val sweep = TransitionMath.clockSweepDegrees(p).toDouble()
                TransitionFrames(
                    frame(false, true),
                    frame(true, true, reveal = { x, y ->
                        when {
                            sweep <= 0.05 -> 0f
                            sweep >= 359.95 -> 1f
                            else -> {
                                // Clockwise from 12 o'clock (y grows downwards).
                                var a = atan2(x - fw * 0.5, fh * 0.5 - y) * 180.0 / PI
                                if (a < 0.0) a += 360.0
                                if (a < sweep) 1f else 0f
                            }
                        }
                    })
                )
            }
            ClipTransitionType.BLINDS -> blinds(p, w, h, identity)
            ClipTransitionType.HEART_IRIS -> TransitionFrames(
                frame(false, true),
                frame(true, true, reveal = { x, y ->
                    if (p >= 1f) {
                        1f
                    } else {
                        val scale = TransitionMath.heartScale(p, heartCoverScale(w, h))
                        if (scale < 0.5f) {
                            0f
                        } else if (TransitionMath.pointInPolygon(
                                ((x - fw * 0.5) / scale).toFloat(), ((y - fh * 0.5) / scale).toFloat(), heartOutline
                            )
                        ) 1f else 0f
                    }
                })
            )
            ClipTransitionType.SPLIT_REVEAL -> {
                val half = w / 2
                val off = (TransitionMath.splitOffset(p) * half).roundToInt()
                TransitionFrames(
                    frame(false, true, onTop = true, warp = TransitionWarp.Halves(w, h, half, off)),
                    frame(true, true, onTop = false, warp = scaled(TransitionMath.splitIncomingScale(p).toDouble()))
                )
            }
            ClipTransitionType.FILM_BURN -> {
                val mix = TransitionMath.filmBurnMix(p)
                TransitionFrames(frame(false, mix < 1f), frame(true, mix > 0f, alpha = mix))
            }
            ClipTransitionType.LIGHT_LEAK -> TransitionFrames(frame(false, true), frame(true, true, alpha = e.toFloat()))
            ClipTransitionType.PIXELATE -> {
                val mix = TransitionMath.pixelateMix(p)
                TransitionFrames(frame(false, mix < 1f), frame(true, mix > 0f, alpha = mix))
            }
            ClipTransitionType.BLUR_DISSOLVE -> {
                // TransitionPixelFx.blurDissolve: the crossfade blurred on a copy shrunk f times, blended over the
                // sharp one by radius / 3; the shrink and enlarge stretch the blurred picture toward the top left.
                val radius = TransitionMath.blurDissolveRadiusPx(p, w, h)
                val warp = if (radius >= 0.6f) {
                    val f = (radius / 3f).toInt().coerceIn(2, 16)
                    val blend = (radius / 3f).coerceIn(0f, 1f).toDouble()
                    val sx = 1.0 + blend * (resampleStretch(w, f) - 1.0)
                    val sy = 1.0 + blend * (resampleStretch(h, f) - 1.0)
                    if (sx == 1.0 && sy == 1.0) identity else rigid(Affine2D.scale(sx, sy))
                } else {
                    identity
                }
                TransitionFrames(frame(false, true, warp = warp), frame(true, true, warp = warp, alpha = e.toFloat()))
            }
            ClipTransitionType.SHAKE_CUT -> {
                // The base frame in its shake pose; the faint motion-blur ghost does not move it.
                val pose = TransitionMath.shake(p)
                val s = pose.scale.toDouble()
                val m = Affine2D.translate(-fw * 0.5, -fh * 0.5)
                    .then(Affine2D.scale(s, s))
                    .then(Affine2D.rotate(pose.rotationDeg.toDouble() * PI / 180.0))
                    .then(Affine2D.translate(fw * (0.5 + pose.offsetX), fh * (0.5 + pose.offsetY)))
                val showB = p >= 0.5f
                TransitionFrames(frame(false, !showB, warp = rigid(m)), frame(true, showB, warp = rigid(m)))
            }
        }
    }

    /**
     * "Glitch RGB" (drawTransition / drawAndroidTransition): the base clip (A before the cut, B after), then five
     * bands repainted at 85 % by the other clip or the base, shifted sideways (integer pixels on the desktop).
     */
    private fun glitch(p: Float, w: Int, h: Int, pixelSnap: Boolean): TransitionFrames {
        val baseIsB = p >= 0.5f
        val ox = if (pixelSnap) w * 0.5 - (w / 2) else 0.0
        val oy = if (pixelSnap) h * 0.5 - (h / 2) else 0.0
        val amp = sin(p * PI).toFloat().coerceIn(0f, 1f)
        val on = amp > 0.08f
        val bands = if (on) 5 else 0
        val shift = DoubleArray(bands)
        val showsOther = BooleanArray(bands)
        val bandH: Double
        if (pixelSnap) {
            val shiftPx = (w * 0.035f * amp).roundToInt()
            bandH = (h / 5).coerceAtLeast(8).toDouble()
            for (s in 0 until bands) {
                val dir = if (s % 2 == 0) 1 else -1
                shift[s] = (dir * shiftPx * ((s % 3) + 1) / 2).toDouble()
            }
        } else {
            val shiftPx = w * 0.035f * amp
            bandH = (h / 5f).coerceAtLeast(8f).toDouble()
            for (s in 0 until bands) {
                val dir = if (s % 2 == 0) 1f else -1f
                shift[s] = (dir * shiftPx * ((s % 3) + 1) * 0.5f).toDouble()
            }
        }
        for (s in 0 until bands) showsOther[s] = (s + (p * 10).toInt()) % 2 == 0
        val showsBase = BooleanArray(bands) { !showsOther[it] }
        val base = TransitionFrame(
            baseIsB, true, false,
            TransitionWarp.Bands(w, h, ox, oy, bandH, shift, showsBase, isBase = true), 1f, null
        )
        val other = TransitionFrame(
            !baseIsB, on, true,
            TransitionWarp.Bands(w, h, ox, oy, bandH, shift, showsOther, isBase = false), if (on) 0.85f else 0f, null
        )
        return if (baseIsB) TransitionFrames(other, base) else TransitionFrames(base, other)
    }

    /**
     * The pixel kernels blur on a copy shrunk [factor] times (box-averaged cells, the last one partial) and enlarge it
     * back pixel-centre aligned over the whole size: the picture comes out scaled by this about the top-left corner.
     */
    internal fun resampleStretch(size: Int, factor: Int): Double {
        val f = factor.coerceAtLeast(1)
        val small = (size + f - 1) / f
        return if (size <= 0) 1.0 else size.toDouble() / (f.toDouble() * small)
    }

    private fun flip3d(p: Float, w: Int, h: Int): TransitionFrames {
        val layout = TransitionMath.FlipLayout(TransitionMath.flipStripCount(w))
        TransitionMath.layoutFlip(p, w, h, layout)
        val n = layout.stripCount
        val x1 = IntArray(n)
        val x2 = IntArray(n)
        val sx1 = IntArray(n)
        val sx2 = IntArray(n)
        val y1 = IntArray(n)
        val y2 = IntArray(n)
        val cy = h * 0.5f
        var maxHalf = 0f
        for (i in 0 until n) {
            x1[i] = layout.edgeX[i].roundToInt()
            x2[i] = layout.edgeX[i + 1].roundToInt()
            sx1[i] = (i * w / n.toFloat()).roundToInt()
            sx2[i] = ((i + 1) * w / n.toFloat()).roundToInt()
            val half = max(layout.halfHeight[i], layout.halfHeight[i + 1])
            if (x2[i] > x1[i] && half > maxHalf) maxHalf = half
            y1[i] = floor(cy - half).toInt()
            y2[i] = ceil(cy + half).toInt()
        }
        val left = layout.edgeX[0].roundToInt().toDouble()
        val right = layout.edgeX[n].roundToInt().toDouble()
        val warp = TransitionWarp.Strips(
            frameW = w,
            frameH = h,
            visible = layout.visible,
            x1 = x1,
            x2 = x2,
            sx1 = sx1,
            sx2 = sx2,
            y1 = y1,
            y2 = y2,
            cy = cy.toDouble(),
            left = left,
            right = right,
            halfLeft = layout.halfHeight[0].toDouble(),
            halfRight = layout.halfHeight[n].toDouble(),
            wedges = right > left && abs(layout.halfHeight[0] - layout.halfHeight[n]) > 0.25f
        )
        val showB = layout.showIncoming
        // Edge-on (not visible) the card is a vertical line for an instant: the shown side still counts as drawn.
        return TransitionFrames(
            TransitionFrame(false, !showB, !showB, warp, if (!showB) 1f else 0f, null),
            TransitionFrame(true, showB, showB, warp, if (showB) 1f else 0f, null)
        )
    }

    private fun blinds(p: Float, w: Int, h: Int, identity: TransitionWarp): TransitionFrames {
        val n = TransitionMath.blindsSlatCount(w, h)
        val sy1 = IntArray(n)
        val sy2 = IntArray(n)
        val dy1 = IntArray(n)
        val dy2 = IntArray(n)
        val drawnSlat = BooleanArray(n)
        val mid = FloatArray(n)
        val keep = FloatArray(n)
        for (i in 0 until n) {
            val t = TransitionMath.blindsSlatProgress(i, n, p)
            val y0 = i * h / n
            val y1 = (i + 1) * h / n
            // Frames are canvas-sized, so the source rows of slat i are its canvas rows.
            sy1[i] = y0
            sy2[i] = y1
            val visible = (y1 - y0) * (1f - t)
            mid[i] = (y0 + y1) * 0.5f
            keep[i] = 1f - t
            dy1[i] = (mid[i] - visible * 0.5f).roundToInt()
            dy2[i] = (mid[i] + visible * 0.5f).roundToInt()
            drawnSlat[i] = t < 0.999f && dy2[i] > dy1[i]
        }
        return TransitionFrames(
            TransitionFrame(false, true, true, TransitionWarp.Slats(w, h, sy1, sy2, dy1, dy2, drawnSlat, mid, keep), 1f, null),
            TransitionFrame(true, true, false, identity, 1f, null)
        )
    }
}
