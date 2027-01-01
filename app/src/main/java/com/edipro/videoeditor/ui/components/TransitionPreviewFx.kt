package com.edipro.videoeditor.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import com.edipro.videoeditor.ai.TransitionPixelFx
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.TransitionMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/*
 * Live-preview approximations of the extended transitions (Dissolver Luma ... Tremor).
 * The phone preview shows a single clip at a time — the outgoing clip before the cut and the
 * incoming one after it — so each look is reproduced with cheap layer transforms plus a light
 * Canvas overlay. The export renderer (AndroidTransitionRenderer) draws the exact frames.
 */

/** Same curtain tint the legacy wipe preview uses for the part of the frame owned by the other clip. */
private val PreviewCurtain = Color(0xFF0A0F18).copy(alpha = 0.72f)

private val previewHeartOutline: FloatArray by lazy { TransitionMath.heartOutline(120) }
private var previewHeartCoverKey = 0L
private var previewHeartCover = 1f

private fun heartCoverFor(width: Int, height: Int): Float {
    val key = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
    if (key != previewHeartCoverKey) {
        previewHeartCover = TransitionMath.heartCoverScale(width, height, previewHeartOutline)
        previewHeartCoverKey = key
    }
    return previewHeartCover
}

private fun rampColor(ramp: IntArray, index: Int): Color = Color(ramp[index.coerceIn(0, 255)] or (0xFF shl 24))

/** Layer transform of the visible clip for the extended transitions; other types are left untouched. */
internal fun GraphicsLayerScope.applyExtendedTransitionLayer(
    type: ClipTransitionType,
    progress: Float,
    ease: Float,
    onOutgoing: Boolean,
    widthPx: Float,
    heightPx: Float
) {
    val p = progress.coerceIn(0f, 1f)
    when (type) {
        ClipTransitionType.LUMA_DISSOLVE,
        ClipTransitionType.BLUR_DISSOLVE,
        ClipTransitionType.PIXELATE -> {
            alpha *= if (onOutgoing) 1f - ease * 0.65f else 0.35f + ease * 0.65f
        }
        ClipTransitionType.CROSS_ZOOM -> {
            val s = TransitionMath.crossZoomLayer(p, incoming = !onOutgoing).scale
            scaleX *= s
            scaleY *= s
        }
        ClipTransitionType.WHIP_LEFT, ClipTransitionType.WHIP_RIGHT -> {
            val dir = if (type == ClipTransitionType.WHIP_LEFT) -1f else 1f
            val pos = TransitionMath.whipPosition(p)
            translationX += if (onOutgoing) dir * pos * widthPx else -dir * (1f - pos) * widthPx
        }
        ClipTransitionType.FLIP_3D -> {
            val theta = MotionMath.easeInOutCubic(p) * 180f
            rotationY = if (onOutgoing) theta.coerceAtMost(90f) else (theta - 180f).coerceAtLeast(-90f)
            cameraDistance = 12f * density
            val recede = 1f - 0.08f * sin(abs(rotationY) * PI.toFloat() / 180f)
            scaleX *= recede
            scaleY *= recede
        }
        ClipTransitionType.SHAKE_CUT -> {
            val pose = TransitionMath.shake(p)
            translationX += pose.offsetX * widthPx
            translationY += pose.offsetY * heightPx
            rotationZ += pose.rotationDeg
            scaleX *= pose.scale
            scaleY *= pose.scale
        }
        ClipTransitionType.SPLIT_REVEAL -> {
            if (!onOutgoing) {
                val s = TransitionMath.splitIncomingScale(p)
                scaleX *= s
                scaleY *= s
            }
        }
        else -> Unit
    }
}

/** Overlay drawn above the visible clip for the extended transitions; other types draw nothing. */
internal fun DrawScope.drawExtendedTransitionOverlay(
    type: ClipTransitionType,
    progress: Float,
    onOutgoing: Boolean
) {
    val w = size.width
    val h = size.height
    if (w < 1f || h < 1f) return
    val p = progress.coerceIn(0f, 1f)
    val wi = w.toInt().coerceAtLeast(1)
    val hi = h.toInt().coerceAtLeast(1)
    when (type) {
        ClipTransitionType.WIPE_DIAGONAL -> {
            val diag = hypot(w, h)
            val dx = w / diag
            val dy = h / diag
            val edge = TransitionMath.diagonalEdge(p, wi, hi)
            val ex = dx * edge
            val ey = dy * edge
            val len = diag * 2f
            // Before the cut darken the side already owned by the next clip, after it the side still owned by the last one.
            val side = if (onOutgoing) -1f else 1f
            val path = Path().apply {
                moveTo(ex - dy * len, ey + dx * len)
                lineTo(ex + dy * len, ey - dx * len)
                lineTo(ex + dy * len + side * dx * len, ey - dx * len + side * dy * len)
                lineTo(ex - dy * len + side * dx * len, ey + dx * len + side * dy * len)
                close()
            }
            clipRect { drawPath(path, PreviewCurtain) }
        }
        ClipTransitionType.CLOCK_WIPE -> {
            val sweep = TransitionMath.clockSweepDegrees(p)
            val r = hypot(w, h)
            val topLeft = Offset(w * 0.5f - r, h * 0.5f - r)
            val arcSize = Size(r * 2f, r * 2f)
            clipRect {
                if (onOutgoing) {
                    if (sweep > 0.05f) drawArc(PreviewCurtain, -90f, sweep, true, topLeft, arcSize)
                } else if (sweep < 359.95f) {
                    drawArc(PreviewCurtain, -90f + sweep, 360f - sweep, true, topLeft, arcSize)
                }
            }
        }
        ClipTransitionType.HEART_IRIS -> {
            val scale = TransitionMath.heartScale(p, heartCoverFor(wi, hi))
            if (scale < 0.5f) {
                if (!onOutgoing) drawRect(PreviewCurtain)
                return
            }
            val outline = previewHeartOutline
            val cx = w * 0.5f
            val cy = h * 0.5f
            val heart = Path().apply {
                moveTo(cx + outline[0] * scale, cy + outline[1] * scale)
                var i = 2
                while (i < outline.size) {
                    lineTo(cx + outline[i] * scale, cy + outline[i + 1] * scale)
                    i += 2
                }
                close()
            }
            clipRect {
                if (onOutgoing) drawPath(heart, PreviewCurtain)
                else clipPath(heart, clipOp = ClipOp.Difference) { drawRect(PreviewCurtain) }
            }
        }
        ClipTransitionType.BLINDS -> {
            val n = TransitionMath.blindsSlatCount(wi, hi)
            for (i in 0 until n) {
                val t = TransitionMath.blindsSlatProgress(i, n, p)
                val y0 = i * h / n
                val y1 = (i + 1) * h / n
                val visible = (y1 - y0) * (1f - t)
                if (onOutgoing) {
                    val gap = (y1 - y0 - visible) * 0.5f
                    if (gap > 0.5f) {
                        drawRect(PreviewCurtain, Offset(0f, y0), Size(w, gap))
                        drawRect(PreviewCurtain, Offset(0f, y1 - gap), Size(w, gap))
                    }
                } else if (visible > 0.5f) {
                    drawRect(PreviewCurtain, Offset(0f, (y0 + y1) * 0.5f - visible * 0.5f), Size(w, visible))
                }
            }
        }
        ClipTransitionType.SPLIT_REVEAL -> {
            val off = TransitionMath.splitOffset(p) * w * 0.5f
            if (onOutgoing) {
                if (off > 0.5f) drawRect(PreviewCurtain, Offset(w * 0.5f - off, 0f), Size(off * 2f, h))
            } else {
                val remaining = w * 0.5f - off
                if (remaining > 0.5f) {
                    drawRect(PreviewCurtain, Offset(0f, 0f), Size(remaining, h))
                    drawRect(PreviewCurtain, Offset(w - remaining, 0f), Size(remaining, h))
                }
            }
        }
        ClipTransitionType.FILM_BURN -> {
            val peak = TransitionMath.cutBell(p)
            if (peak > 0.02f) {
                val hot = rampColor(TransitionPixelFx.burnRamp, 255)
                val warm = rampColor(TransitionPixelFx.burnRamp, 150)
                drawRect(
                    brush = Brush.radialGradient(
                        0f to hot.copy(alpha = peak),
                        0.55f to warm.copy(alpha = peak * 0.8f),
                        1f to warm.copy(alpha = 0f),
                        center = Offset(w * 1.08f, h * 0.38f),
                        radius = hypot(w, h) * (0.35f + 0.9f * peak)
                    )
                )
            }
        }
        ClipTransitionType.LIGHT_LEAK -> {
            val env = sin(PI.toFloat() * p)
            if (env > 0.02f) {
                val amber = rampColor(TransitionPixelFx.leakRamp, 255)
                val rose = rampColor(TransitionPixelFx.leakRamp, 170)
                val big = max(w, h)
                drawRect(
                    brush = Brush.radialGradient(
                        0f to amber.copy(alpha = 0.75f * env),
                        1f to amber.copy(alpha = 0f),
                        center = Offset(w * (-0.35f + 1.7f * p), h * (0.12f + 0.22f * p)),
                        radius = big * 0.55f
                    )
                )
                drawRect(
                    brush = Brush.radialGradient(
                        0f to rose.copy(alpha = 0.55f * env),
                        1f to rose.copy(alpha = 0f),
                        center = Offset(w * (1.25f - 1.5f * p), h * (0.92f - 0.2f * p)),
                        radius = big * 0.4f
                    )
                )
            }
        }
        ClipTransitionType.SHAKE_CUT -> {
            val flash = TransitionMath.shake(p).flash
            if (flash > 0.01f) drawRect(Color.White.copy(alpha = flash.coerceIn(0f, 1f)))
        }
        else -> Unit
    }
}
