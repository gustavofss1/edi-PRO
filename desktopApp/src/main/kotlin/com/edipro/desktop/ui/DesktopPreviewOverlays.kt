package com.edipro.desktop.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.media.RenderedLayerPlacement
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.ParticleCanvasHand
import com.edipro.desktop.state.ParticleEmitterHandle
import com.edipro.desktop.state.ParticleHandDetectUiState
import com.edipro.desktop.state.ParticleHandHover
import com.edipro.desktop.state.ParticlePickUiState
import com.edipro.desktop.state.ParticleTrackUiState
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.VirtualLight3D
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.jetbrains.skia.BlendMode as SkBlendMode
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PaintStrokeCap
import org.jetbrains.skia.PaintStrokeJoin

/*
 * What the preview draws over the rendered frame: particle emitter handles and the tracked path (Partículas tool),
 * the pick mode of "Travar em mão ou objeto" with the hands the AI found, the tracking progress, and the Luz 3D bulbs.
 *
 * Everything is placed in canvas px of the frame on screen (the bitmap `renderPreviewFrame` drew) and mapped to the
 * frame box with [PreviewFrameGeometry]. Sizes are in dp divided by the preview zoom, so rings and labels keep their
 * size on screen when the frame is zoomed. Pointer handlers are keyed on Unit and read what changes during a gesture
 * through `rememberUpdatedState`, so a drag never restarts halfway.
 */

/** Detected hands: the particle teal, brightened so it reads over any footage. */
private val HandGlow = Color(0xFF8CEBDD)
private val Shade = Color.Black

private const val HANDLE_HIT_DP = 18f
private const val DRAG_SLOP_DP = 3f
private const val BULB_HIT_DP = 26f

/**
 * Maps between the preview frame box (view px: pointer positions and drawing) and the render canvas (canvas px of
 * the bitmap on screen). The bitmap is drawn with ContentScale.Fit and centred, so it can be letterboxed by a pixel
 * or two (its size is rounded to even numbers); the offset is rounded like Compose's centre alignment.
 */
internal data class PreviewFrameGeometry(val viewW: Float, val viewH: Float, val canvasW: Int, val canvasH: Int) {
    /** View px per canvas px. */
    val scale: Float = run {
        val s = min(viewW / canvasW.coerceAtLeast(1), viewH / canvasH.coerceAtLeast(1))
        if (s.isFinite() && s > 0f) s else 1f
    }
    val left: Float = ((viewW.roundToInt() - (canvasW * scale).roundToInt()) / 2f).roundToInt().toFloat()
    val top: Float = ((viewH.roundToInt() - (canvasH * scale).roundToInt()) / 2f).roundToInt().toFloat()

    val isUsable: Boolean get() = viewW >= 2f && viewH >= 2f && canvasW > 0 && canvasH > 0

    fun toCanvas(view: Offset): Offset = Offset((view.x - left) / scale, (view.y - top) / scale)

    fun toView(canvasX: Float, canvasY: Float): Offset = Offset(left + canvasX * scale, top + canvasY * scale)

    /** Position on the canvas as 0..1 (clamped), what the pick click takes. */
    fun toNormalized(view: Offset): Offset {
        val c = toCanvas(view)
        return Offset((c.x / canvasW.coerceAtLeast(1)).coerceIn(0f, 1f), (c.y / canvasH.coerceAtLeast(1)).coerceIn(0f, 1f))
    }
}

/** The frame on screen, with the canvas it was drawn on, its project time and where the compositor put each layer. */
internal class PreviewFrameSnapshot(
    val image: ImageBitmap,
    val canvasW: Int,
    val canvasH: Int,
    val timeMs: Long,
    val placements: List<RenderedLayerPlacement>
)

/**
 * The compositor's placements when they belong to a [canvasW]×[canvasH] render (the snapshot is of the most recent
 * preview render, which may be another one of a different size); otherwise none, and the helpers fall back to the
 * shared placement maths.
 */
internal fun placementsForFrame(placements: List<RenderedLayerPlacement>, canvasW: Int, canvasH: Int): List<RenderedLayerPlacement> =
    if (placements.all { it.placement.canvasW == canvasW && it.placement.canvasH == canvasH }) placements else emptyList()

// -----------------------------------------------------------------------------------------------------------------
// Particle emitters (Partículas tool open)
// -----------------------------------------------------------------------------------------------------------------

/**
 * The particle emitters on screen: the tracked path of the selected emitter (dashed), its emission cone, one handle
 * per emitter (click selects, drag moves; a tracked emitter gets a nudge from its tracked spot) and the progress ring
 * of a running tracking job. [state] is the project at the time of the frame on screen. [trackSeed] is where the
 * running job was clicked (canvas px), when that click belongs to the frame on screen: the progress ring sits there,
 * linked to the emitter that will move to it; otherwise the ring goes around the emitter. With [interactive] false
 * the handles are only drawn (pick mode sits on top).
 */
@Composable
internal fun ParticleEmitterOverlay(
    controller: DesktopEditorController,
    state: ProjectState,
    geometry: PreviewFrameGeometry,
    zoom: Float,
    job: ParticleTrackUiState,
    interactive: Boolean,
    trackSeed: Offset? = null
) {
    if (!geometry.isUsable) return
    val handles = remember(state, geometry) { controller.particleEmitterHandles(geometry.canvasW, geometry.canvasH, state) }
    val path = remember(state, geometry) { controller.selectedEmitterTrackedPath(geometry.canvasW, geometry.canvasH, state) }
    val selectedItem = remember(state) { controller.selectedParticleEmitter(state)?.second }
    val selectedHandle = handles.firstOrNull { it.selected }
    // The tracked spot itself (without the nudge), to show how far the emitter was pulled off it.
    val trackedSpot = remember(state, geometry, selectedHandle?.itemId) {
        val item = selectedItem ?: return@remember null
        val tracking = item.particles?.tracking?.takeIf { it.isUsable() } ?: return@remember null
        ParticleTrackResolver.resolve(state, item, tracking, state.playheadMs, geometry.canvasW, geometry.canvasH, pixelSnap = true)
            ?.let { Offset(it.x, it.y) }
    }
    val measurer = rememberTextMeasurer()
    var hoverId by remember { mutableStateOf<String?>(null) }
    var dragId by remember { mutableStateOf<String?>(null) }
    val u = 1f / zoom.coerceIn(0.25f, 4f)

    Canvas(Modifier.fillMaxSize()) {
        drawTrackedPath(path, geometry, u)
        val sel = selectedHandle
        if (sel != null) {
            trackedSpot?.let { drawNudgeLink(geometry.toView(it.x, it.y), geometry.toView(sel.x, sel.y), u) }
            selectedItem?.particles?.let { cfg ->
                if (cfg.spreadDeg < 300f && cfg.emitterRadius < 0.3f) {
                    drawEmissionCone(geometry.toView(sel.x, sel.y), cfg.directionDeg + sel.rotationDeg, cfg.spreadDeg, u)
                }
            }
            val areaView = sel.areaRadiusPx * geometry.scale
            val ringView = 12.dp.toPx() * u
            if (areaView > ringView + 8.dp.toPx() * u && areaView < 0.45f * min(size.width, size.height)) {
                drawCircle(
                    ZorinColors.Signal.copy(alpha = 0.5f),
                    radius = areaView,
                    center = geometry.toView(sel.x, sel.y),
                    style = Stroke(1.2.dp.toPx() * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx() * u, 4.dp.toPx() * u)))
                )
            }
        }
        val active = hoverId ?: dragId
        val trackedNow = if (job.isTracking) job.emitterId else null
        val seedView = trackSeed?.takeIf { trackedNow != null }?.let { geometry.toView(it.x, it.y) }
        for (h in handles.sortedBy { it.selected }) {
            val beingTracked = h.itemId == trackedNow
            val c = geometry.toView(h.x, h.y)
            if (beingTracked && seedView != null) drawPendingLink(c, seedView, u)
            drawEmitterHandle(
                h,
                c,
                u,
                hovered = h.itemId == active,
                progress = if (beingTracked && seedView == null) trackProgress(job) else null,
                dimmed = beingTracked && seedView != null
            )
        }
        // The spot the particle will stick to once the job ends, filling up with its progress.
        if (seedView != null) drawTrackingSeed(seedView, trackProgress(job), u)
        val labelled = handles.firstOrNull { it.itemId == active }
        if (labelled != null) {
            val item = state.overlayTracks.firstNotNullOfOrNull { tr -> tr.items.firstOrNull { it.id == labelled.itemId } }
            val name = item?.displayName
            if (!name.isNullOrBlank()) {
                val c = geometry.toView(labelled.x, labelled.y)
                val mode = item.particles?.tracking?.takeIf { labelled.tracked }?.mode
                drawTag(
                    measurer,
                    when (mode) {
                        ParticleTrackMode.HAND -> "$name · na mão"
                        ParticleTrackMode.OBJECT -> "$name · no objeto"
                        null -> name
                    },
                    Offset(c.x, c.y + 24.dp.toPx() * u),
                    TagPlacement.BELOW,
                    ZorinColors.BgPanel.copy(alpha = 0.92f),
                    ZorinColors.TextPrimary,
                    u
                )
            }
        }
    }

    if (!interactive) return
    val handlesNow by rememberUpdatedState(handles)
    val geometryNow by rememberUpdatedState(geometry)
    val zoomNow by rememberUpdatedState(zoom)
    Box(
        Modifier
            .fillMaxSize()
            .pointerHoverIcon(if (hoverId != null || dragId != null) PointerIcon.Hand else PointerIcon.Default)
            .pointerInput(Unit) {
                fun hit(p: Offset): ParticleEmitterHandle? {
                    val g = geometryNow
                    if (!g.isUsable) return null
                    val c = g.toCanvas(p)
                    val radiusView = HANDLE_HIT_DP.dp.toPx() / zoomNow.coerceIn(0.25f, 4f)
                    return controller.particleEmitterHandleAt(c.x, c.y, handlesNow, radiusView / g.scale)
                }
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull() ?: continue
                        when (ev.type) {
                            PointerEventType.Enter, PointerEventType.Move -> if (!ch.pressed) hoverId = hit(ch.position)?.itemId
                            PointerEventType.Exit -> hoverId = null
                            PointerEventType.Press -> {
                                if (!ev.buttons.isPrimaryPressed) continue
                                // Not on a handle: the frame's own drag (move the selected layer, pan) takes it.
                                val grabbed = hit(ch.position) ?: continue
                                ch.consume()
                                if (controller.projectState.value.isPlaying) controller.stopPlayback()
                                if (!grabbed.selected) controller.selectParticleEmitter(grabbed.itemId)
                                dragId = grabbed.itemId
                                hoverId = null
                                // Keep the grab point under the pointer instead of snapping the centre to it.
                                val grab = geometryNow.toView(grabbed.x, grabbed.y) - ch.position
                                val slop = DRAG_SLOP_DP.dp.toPx() / zoomNow.coerceIn(0.25f, 4f)
                                var travel = Offset.Zero
                                var moving = false
                                var last = ch.position
                                while (true) {
                                    val e = awaitPointerEvent()
                                    val c = e.changes.firstOrNull { it.id == ch.id } ?: break
                                    last = c.position
                                    if (!c.pressed) {
                                        c.consume()
                                        break
                                    }
                                    travel += c.positionChange()
                                    if (!moving && travel.getDistance() > slop) moving = true
                                    if (moving) {
                                        val g = geometryNow
                                        val target = g.toCanvas(c.position + grab)
                                        controller.moveParticleEmitterTo(grabbed.itemId, target.x, target.y, g.canvasW, g.canvasH)
                                    }
                                    c.consume()
                                }
                                dragId = null
                                hoverId = hit(last)?.itemId
                            }
                            else -> Unit
                        }
                    }
                }
            }
    )
}

private fun DrawScope.drawTrackedPath(path: List<FloatArray>, g: PreviewFrameGeometry, u: Float) {
    if (path.isEmpty()) return
    val under = Stroke(width = 3.6.dp.toPx() * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val dash = Stroke(
        width = 1.7.dp.toPx() * u,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx() * u, 4.dp.toPx() * u))
    )
    val minExtent = 3.dp.toPx() * u
    for (seg in path) {
        if (seg.size < 4) continue
        // A target that never moves (a photo) gives a path of one point: nothing to show.
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var k = 0
        while (k + 1 < seg.size) {
            minX = min(minX, seg[k]); maxX = maxOf(maxX, seg[k])
            minY = min(minY, seg[k + 1]); maxY = maxOf(maxY, seg[k + 1])
            k += 2
        }
        if (maxOf(maxX - minX, maxY - minY) * g.scale < minExtent) continue
        val p = Path()
        var i = 0
        while (i + 1 < seg.size) {
            val v = g.toView(seg[i], seg[i + 1])
            if (i == 0) p.moveTo(v.x, v.y) else p.lineTo(v.x, v.y)
            i += 2
        }
        drawPath(p, Shade.copy(alpha = 0.42f), style = under)
        drawPath(p, Color.White.copy(alpha = 0.88f), style = dash)
        val start = g.toView(seg[0], seg[1])
        val end = g.toView(seg[seg.size - 2], seg[seg.size - 1])
        for (pt in listOf(start, end)) {
            drawCircle(Shade.copy(alpha = 0.45f), radius = 3.6.dp.toPx() * u, center = pt)
            drawCircle(Color.White.copy(alpha = 0.9f), radius = 2.4.dp.toPx() * u, center = pt)
        }
    }
}

private fun DrawScope.drawNudgeLink(spot: Offset, emitter: Offset, u: Float) {
    if ((emitter - spot).getDistance() < 7.dp.toPx() * u) return
    drawLine(
        Color.White.copy(alpha = 0.7f),
        spot,
        emitter,
        strokeWidth = 1.2.dp.toPx() * u,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx() * u, 3.dp.toPx() * u))
    )
    drawCircle(Shade.copy(alpha = 0.4f), radius = 4.4.dp.toPx() * u, center = spot, style = Stroke(3.dp.toPx() * u))
    drawCircle(Color.White, radius = 4.4.dp.toPx() * u, center = spot, style = Stroke(1.4.dp.toPx() * u))
}

/** The emission direction and opening of the selected emitter, as a soft wedge. */
private fun DrawScope.drawEmissionCone(c: Offset, directionDeg: Float, spreadDeg: Float, u: Float) {
    val r = 54.dp.toPx() * u
    val sweep = spreadDeg.coerceIn(10f, 300f)
    drawArc(
        brush = Brush.radialGradient(
            listOf(ZorinColors.Signal.copy(alpha = 0.42f), ZorinColors.Signal.copy(alpha = 0.16f), Color.Transparent),
            center = c,
            radius = r
        ),
        startAngle = directionDeg - sweep / 2f,
        sweepAngle = sweep,
        useCenter = true,
        topLeft = Offset(c.x - r, c.y - r),
        size = Size(2f * r, 2f * r)
    )
    val rad = directionDeg * PI.toFloat() / 180f
    val dir = Offset(cos(rad), sin(rad))
    val from = c + dir * (16.dp.toPx() * u)
    val to = c + dir * (r * 0.92f)
    drawLine(ZorinColors.Signal.copy(alpha = 0.85f), from, to, strokeWidth = 1.6.dp.toPx() * u, cap = StrokeCap.Round)
    val head = 5.dp.toPx() * u
    val side = Offset(-dir.y, dir.x)
    drawLine(ZorinColors.Signal.copy(alpha = 0.85f), to, to - dir * head + side * (head * 0.7f), strokeWidth = 1.6.dp.toPx() * u, cap = StrokeCap.Round)
    drawLine(ZorinColors.Signal.copy(alpha = 0.85f), to, to - dir * head - side * (head * 0.7f), strokeWidth = 1.6.dp.toPx() * u, cap = StrokeCap.Round)
}

/**
 * A tracked emitter sitting on its target is drawn light (thin ring and ticks, a small point instead of the filled dot,
 * no glow), so the particles at the fingertip stay visible (E2E-3: the full handle hid a fire on a fingertip at 1366x720).
 * Hovering or dragging it, or a running track, shows the full handle.
 */
internal fun quietEmitterHandle(h: ParticleEmitterHandle, hovered: Boolean, dimmed: Boolean, progress: Float?): Boolean =
    h.tracked && h.onTarget && !hovered && !dimmed && progress == null

private fun DrawScope.drawEmitterHandle(
    h: ParticleEmitterHandle,
    c: Offset,
    u: Float,
    hovered: Boolean,
    progress: Float?,
    dimmed: Boolean = false
) {
    val sel = h.selected
    val quiet = quietEmitterHandle(h, hovered, dimmed, progress)
    val fade = if (dimmed) 0.5f else 1f
    val shade = if (quiet) 0.25f else 0.45f
    val ring = (if (sel) 12f else 9.5f).dp.toPx() * u
    val stroke = (if (quiet) 1.4f else 2f).dp.toPx() * u
    val dotR = (if (sel) 5f else 4.2f).dp.toPx() * u
    if ((sel || hovered) && !dimmed && !quiet) {
        val glow = if (sel) ZorinColors.Signal else Color.White
        drawCircle(
            Brush.radialGradient(listOf(glow.copy(alpha = if (sel) 0.32f else 0.22f), glow.copy(alpha = 0f)), center = c, radius = ring * 2.2f),
            radius = ring * 2.2f,
            center = c
        )
    }
    val ringColor = when {
        sel -> ZorinColors.Signal
        hovered -> Color.White
        else -> Color.White.copy(alpha = 0.85f)
    }.let { it.copy(alpha = it.alpha * fade * if (quiet) 0.8f else 1f) }
    drawCircle(Shade.copy(alpha = shade * fade), radius = ring, center = c, style = Stroke(stroke * 2.3f))
    drawCircle(ringColor, radius = ring, center = c, style = Stroke(stroke))
    if (quiet) {
        // Just the anchor point: the particles themselves show the emitter's colour.
        drawCircle(Shade.copy(alpha = shade), radius = 2.6.dp.toPx() * u, center = c)
        drawCircle(ringColor, radius = 1.6.dp.toPx() * u, center = c)
    } else {
        drawCircle(Shade.copy(alpha = 0.4f * fade), radius = dotR + 1.6.dp.toPx() * u, center = c)
        drawCircle(Color(h.colorArgb).copy(alpha = fade), radius = dotR, center = c)
        drawCircle(Color.White.copy(alpha = 0.92f * fade), radius = dotR, center = c, style = Stroke(1.2.dp.toPx() * u))
    }
    if (h.tracked) {
        // Reticle ticks = locked on a hand or object; faint while that object is off screen.
        val tickColor = if (h.onTarget) ringColor else ringColor.copy(alpha = ringColor.alpha * 0.4f)
        val r0 = ring + 2.5.dp.toPx() * u
        val r1 = ring + 7.dp.toPx() * u
        for (k in 0 until 4) {
            val a = k * PI.toFloat() / 2f
            val d = Offset(cos(a), sin(a))
            drawLine(Shade.copy(alpha = shade * fade), c + d * r0, c + d * r1, strokeWidth = stroke * 2.2f, cap = StrokeCap.Round)
            drawLine(tickColor, c + d * r0, c + d * r1, strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
    if (progress != null) drawProgressRing(c, ring + 11.dp.toPx() * u, progress, u)
}

/** A progress ring (0..1) of radius [r] around [c]. */
private fun DrawScope.drawProgressRing(c: Offset, r: Float, progress: Float, u: Float) {
    val w = 3.dp.toPx() * u
    drawCircle(Shade.copy(alpha = 0.45f), radius = r, center = c, style = Stroke(w + 2.dp.toPx() * u))
    drawCircle(Color.White.copy(alpha = 0.25f), radius = r, center = c, style = Stroke(w))
    drawArc(
        ZorinColors.Signal,
        startAngle = -90f,
        sweepAngle = 360f * progress.coerceIn(0.02f, 1f),
        useCenter = false,
        topLeft = Offset(c.x - r, c.y - r),
        size = Size(2f * r, 2f * r),
        style = Stroke(w, cap = StrokeCap.Round)
    )
}

/** Dashed line from an emitter to the spot it is being locked on (while the tracking job runs). */
private fun DrawScope.drawPendingLink(emitter: Offset, seed: Offset, u: Float) {
    val gap = 18.dp.toPx() * u
    val d = seed - emitter
    val len = d.getDistance()
    if (len < 2f * gap) return
    val dir = d / len
    drawLine(
        Color.White.copy(alpha = 0.75f),
        emitter + dir * gap,
        seed - dir * gap,
        strokeWidth = 1.4.dp.toPx() * u,
        cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx() * u, 4.dp.toPx() * u))
    )
}

/** The clicked spot of a running tracking job: a target dot inside a ring that fills with the job's progress. */
private fun DrawScope.drawTrackingSeed(c: Offset, progress: Float, u: Float) {
    drawCircle(
        Brush.radialGradient(listOf(ZorinColors.Signal.copy(alpha = 0.3f), Color.Transparent), center = c, radius = 30.dp.toPx() * u),
        radius = 30.dp.toPx() * u,
        center = c
    )
    drawProgressRing(c, 14.dp.toPx() * u, progress, u)
    drawCircle(Shade.copy(alpha = 0.45f), radius = 5.dp.toPx() * u, center = c)
    drawCircle(ZorinColors.Signal, radius = 3.8.dp.toPx() * u, center = c)
}

private enum class TagPlacement { BELOW, ABOVE, RIGHT, LEFT }

private const val TAG_PAD_X_DP = 7
private const val TAG_PAD_Y_DP = 3

private fun tagLayout(measurer: TextMeasurer, text: String, ink: Color) = measurer.measure(
    text,
    style = TextStyle(color = ink, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FigtreeFamily),
    maxLines = 1,
    overflow = TextOverflow.Ellipsis
)

/** Size on screen (px at zoom 100 %) of a tag showing [text]. */
private fun DrawScope.tagSize(measurer: TextMeasurer, text: String, ink: Color = ZorinColors.OnSignal): Size {
    val layout = tagLayout(measurer, text, ink)
    return Size(layout.size.width + 2 * TAG_PAD_X_DP.dp.toPx(), layout.size.height + 2 * TAG_PAD_Y_DP.dp.toPx())
}

/** A small rounded label at [anchor], kept at the same size on screen whatever the zoom ([u] = 1 / zoom). */
private fun DrawScope.drawTag(
    measurer: TextMeasurer,
    text: String,
    anchor: Offset,
    placement: TagPlacement,
    background: Color,
    ink: Color,
    u: Float,
    border: Color? = null
) {
    val layout = tagLayout(measurer, text, ink)
    val padX = TAG_PAD_X_DP.dp.toPx()
    val padY = TAG_PAD_Y_DP.dp.toPx()
    val w = layout.size.width + 2 * padX
    val h = layout.size.height + 2 * padY
    scale(u, pivot = anchor) {
        var left = when (placement) {
            TagPlacement.BELOW, TagPlacement.ABOVE -> anchor.x - w / 2f
            TagPlacement.RIGHT -> anchor.x
            TagPlacement.LEFT -> anchor.x - w
        }
        var top = when (placement) {
            TagPlacement.BELOW -> anchor.y
            TagPlacement.ABOVE -> anchor.y - h
            TagPlacement.RIGHT, TagPlacement.LEFT -> anchor.y - h / 2f
        }
        // Keep the tag inside the frame (in the scaled space the frame spans anchor ± (edge - anchor) / u).
        val minX = anchor.x - anchor.x / u
        val maxX = anchor.x + (size.width - anchor.x) / u
        val minY = anchor.y - anchor.y / u
        val maxY = anchor.y + (size.height - anchor.y) / u
        left = left.coerceIn(minX + 2f, (maxX - w - 2f).coerceAtLeast(minX + 2f))
        top = top.coerceIn(minY + 2f, (maxY - h - 2f).coerceAtLeast(minY + 2f))
        val corner = CornerRadius(h / 2f, h / 2f)
        drawRoundRect(Shade.copy(alpha = 0.35f), Offset(left, top + 1.dp.toPx()), Size(w, h), corner)
        drawRoundRect(background, Offset(left, top), Size(w, h), corner)
        if (border != null) drawRoundRect(border, Offset(left, top), Size(w, h), corner, style = Stroke(1.dp.toPx()))
        drawText(layout, topLeft = Offset(left + padX, top + padY))
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Pick mode: "Clique na mão ou no objeto que a partícula vai seguir"
// -----------------------------------------------------------------------------------------------------------------

/** Pointer state of pick mode (view px of the frame): where it is, for the aim and the tag, and where it clicked. */
@Stable
internal class PickPointer {
    var hover by mutableStateOf<Offset?>(null)
    /** Where the last click landed (on the fingertip it snapped to, if any), for the "got it" pulse. */
    var clicked by mutableStateOf<Offset?>(null)
}

/** What a click at the pointer will follow. Canvas px. */
internal sealed interface PickTarget {
    val x: Float
    val y: Float

    /** A fingertip or the palm of a detected hand. */
    data class Anchor(val hover: ParticleHandHover) : PickTarget {
        override val x: Float get() = hover.x
        override val y: Float get() = hover.y
    }

    /** Elsewhere on a detected hand: the spot is followed on the hand. */
    data class HandSpot(override val x: Float, override val y: Float) : PickTarget

    /** Not on a detected hand: object tracking (or a hand the quick search did not see). */
    data class ObjectSpot(override val x: Float, override val y: Float) : PickTarget
}

internal fun pickTargetAt(controller: DesktopEditorController, canvasX: Float, canvasY: Float, hands: List<ParticleCanvasHand>): PickTarget {
    controller.particleHandHoverAt(canvasX, canvasY, hands)?.let { return PickTarget.Anchor(it) }
    return if (controller.particlePickOnHand(canvasX, canvasY, hands)) PickTarget.HandSpot(canvasX, canvasY)
    else PickTarget.ObjectSpot(canvasX, canvasY)
}

internal enum class PickHintTone { NORMAL, BUSY, WARNING }

/** The pick-mode pill: a short bold [text] and, when useful, a quieter [detail] line. */
internal data class PickHint(val text: String, val tone: PickHintTone, val detail: String? = null)

/**
 * The pill of pick mode for the current state (pt-BR). It does not follow the pointer: the tag on the frame names what
 * is under it, so the pill stays still while the pointer moves.
 */
internal fun pickHint(pick: ParticlePickUiState, hands: ParticleHandDetectUiState, queuedBehindTrack: Boolean = false): PickHint {
    pick.missNote?.let { return sentencePair(it, PickHintTone.WARNING) }
    if (pick.resolving) return PickHint("Preparando o rastreamento…", PickHintTone.BUSY)
    if (hands.searching) return PickHint("Procurando mãos neste quadro…", PickHintTone.BUSY)
    val n = hands.handCount
    val hint = when {
        n == 1 -> PickHint("Mão detectada", PickHintTone.NORMAL, "Clique nela ou em um objeto")
        n > 1 -> PickHint("$n mãos detectadas", PickHintTone.NORMAL, "Clique na que a partícula vai seguir")
        hands.message != null -> sentencePair(hands.message, PickHintTone.NORMAL)
        else -> PickHint("Clique na mão ou no objeto", PickHintTone.NORMAL, "A partícula vai seguir o ponto clicado")
    }
    // Another emitter is being tracked: the click does not stop it, this track waits for it.
    return if (queuedBehindTrack && hint.tone == PickHintTone.NORMAL) hint.copy(detail = PICK_QUEUED_DETAIL) else hint
}

internal const val PICK_QUEUED_DETAIL = "Outra partícula está sendo rastreada: esta começa depois"

/** "Primeira frase. O resto." → bold "Primeira frase" over a quiet "O resto" (no final periods). */
private fun sentencePair(text: String, tone: PickHintTone): PickHint {
    val cut = text.indexOf(". ")
    if (cut <= 0) return PickHint(text.trim().trimEnd('.'), tone)
    val detail = text.substring(cut + 2).trim().trimEnd('.')
    return PickHint(text.substring(0, cut).trim(), tone, detail.takeIf { it.isNotBlank() })
}

/** MediaPipe hand skeleton (landmark index pairs): the spotlight follows it. */
private val HandBones: IntArray = intArrayOf(
    0, 1, 1, 2, 2, 3, 3, 4,
    0, 5, 5, 6, 6, 7, 7, 8,
    5, 9, 9, 10, 10, 11, 11, 12,
    9, 13, 13, 14, 14, 15, 15, 16,
    13, 17, 17, 18, 18, 19, 19, 20,
    0, 17
)
private val FingertipIndices = intArrayOf(4, 8, 12, 16, 20)

/** Finger chains from their base out (MediaPipe indices); the thumb starts at its base joint. */
private val FingerChains: Array<IntArray> = arrayOf(
    intArrayOf(1, 2, 3, 4),
    intArrayOf(5, 6, 7, 8),
    intArrayOf(9, 10, 11, 12),
    intArrayOf(13, 14, 15, 16),
    intArrayOf(17, 18, 19, 20)
)

/** The knuckles, index to little finger: a faint bar that joins the lines of neighbouring extended fingers. */
private val KnuckleBar = intArrayOf(5, 9, 13, 17)

/** Veil over the frame in pick mode: light while no hand is shown, darker once hands stand out of it. */
private const val VEIL_ALPHA = 0.26f
private const val VEIL_ALPHA_HANDS = 0.44f

/*
 * Spotlight of a detected hand, as shares of the hand size: the veil is cleared along the bones with a stroke of
 * [SPOT_WIDTH] and over the palm with a disc of [SPOT_PALM], both with a gaussian edge of [SPOT_BLUR]; a teal glow
 * reaches [AURA_REACH] further out, fading over [AURA_BLUR].
 */
private const val SPOT_WIDTH = 0.17f
private const val SPOT_PALM = 0.25f
private const val SPOT_BLUR = 0.04f
private const val AURA_REACH = 0.03f
private const val AURA_BLUR = 0.045f

/**
 * The top-most layer of pick mode: a soft veil, a scan while the AI looks for hands, each detected hand lit in the
 * veil with its fingers traced and a dot on every fingertip it can stick to, the anchor under the pointer named, and a
 * dashed line from the emitter to what it will follow. A click picks (on a hand: hand tracking from that fingertip,
 * the palm or that spot; elsewhere: object tracking) and reports, through [onPicked], the canvas point (0..1) the
 * particle will stick to; a drag pans a zoomed preview. Every pointer event is consumed, so nothing under it reacts.
 */
@Composable
internal fun ParticlePickOverlay(
    controller: DesktopEditorController,
    pick: ParticlePickUiState,
    handsUi: ParticleHandDetectUiState,
    hands: List<ParticleCanvasHand>,
    emitter: ParticleEmitterHandle?,
    geometry: PreviewFrameGeometry,
    placements: List<RenderedLayerPlacement>,
    zoom: Float,
    pointer: PickPointer,
    onPicked: (nx: Float, ny: Float) -> Unit = { _, _ -> }
) {
    val measurer = rememberTextMeasurer()
    val u = 1f / zoom.coerceIn(0.25f, 4f)
    val pulse = rememberInfiniteTransition(label = "pick")
    val breath by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val ripple by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "ripple")
    val scan by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "scan")
    val handsAlpha by animateFloatAsState(if (hands.isNotEmpty()) 1f else 0f, tween(380), label = "hands")
    val searching = handsUi.searching

    val handsNow by rememberUpdatedState(hands)
    val geometryNow by rememberUpdatedState(geometry)
    val placementsNow by rememberUpdatedState(placements)
    val zoomNow by rememberUpdatedState(zoom)
    val resolvingNow by rememberUpdatedState(pick.resolving)
    val onPickedNow by rememberUpdatedState(onPicked)

    // What the pointer aims at; the hand under it (the veil redraws only when that hand changes, not on every move).
    val target by remember(controller, pointer) {
        derivedStateOf {
            val hover = pointer.hover
            val g = geometryNow
            if (hover == null || resolvingNow || !g.isUsable) null
            else g.toCanvas(hover).let { c -> pickTargetAt(controller, c.x, c.y, handsNow) }
        }
    }
    val hoveredHand by remember(controller, pointer) {
        derivedStateOf {
            when (val t = target) {
                is PickTarget.Anchor -> t.hover.handIndex
                is PickTarget.HandSpot -> nearestHandIndex(handsNow, t.x, t.y)
                else -> null
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerHoverIcon(PointerIcon.Crosshair)
            // Keyed only on objects that live as long as pick mode: nothing that changes during a gesture.
            .pointerInput(controller, pointer) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull() ?: continue
                        when (ev.type) {
                            PointerEventType.Enter, PointerEventType.Move -> if (!ch.pressed) pointer.hover = ch.position
                            PointerEventType.Exit -> pointer.hover = null
                            PointerEventType.Press -> {
                                ch.consume()
                                if (!ev.buttons.isPrimaryPressed) continue
                                val down = ch.position
                                val slop = DRAG_SLOP_DP.dp.toPx() * 2f / zoomNow.coerceIn(0.25f, 4f)
                                var travel = Offset.Zero
                                var dragged = false
                                while (true) {
                                    val e = awaitPointerEvent()
                                    val c = e.changes.firstOrNull { it.id == ch.id } ?: break
                                    // Read the movement before consuming: a consumed change reports no movement.
                                    val d = c.positionChange()
                                    c.consume()
                                    if (!c.pressed) break
                                    travel += d
                                    if (!dragged && travel.getDistance() > slop) dragged = true
                                    // A drag is not a click: it pans a zoomed-in preview (to reach a small hand).
                                    if (dragged) controller.panPreviewBy(d.x * zoomNow, d.y * zoomNow)
                                }
                                if (dragged || resolvingNow) continue
                                val g = geometryNow
                                if (!g.isUsable) continue
                                val c = g.toCanvas(down)
                                val picked = pickTargetAt(controller, c.x, c.y, handsNow)
                                pointer.clicked = if (picked is PickTarget.Anchor) g.toView(picked.x, picked.y) else down
                                val n = g.toNormalized(down)
                                val stick = if (picked is PickTarget.Anchor) Offset(picked.x / g.canvasW, picked.y / g.canvasH) else n
                                onPickedNow(stick.x, stick.y)
                                controller.completeParticleTargetPick(n.x, n.y, placementsNow, g.canvasW, g.canvasH)
                            }
                            else -> Unit
                        }
                    }
                }
            }
    ) {
        // The veil with each hand the AI found lit in it. Its own layer, so the cut-outs clear the veil and not the
        // video; it reads no animation clock, so it is not redrawn on every frame.
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            if (!geometry.isUsable) return@Canvas
            drawRect(Shade.copy(alpha = VEIL_ALPHA + (VEIL_ALPHA_HANDS - VEIL_ALPHA) * handsAlpha))
            val lit = hoveredHand
            hands.forEachIndexed { i, hand -> drawHandSpotlight(hand, geometry, handsAlpha, highlighted = i == lit) }
        }
        Canvas(Modifier.fillMaxSize()) {
            if (!geometry.isUsable) return@Canvas
            val aim = target
            val lit = hoveredHand
            if (searching) drawScan(scan, u)
            hands.forEachIndexed { i, hand -> drawDetectedHand(hand, geometry, u, handsAlpha, breath, highlighted = i == lit) }

            // The emitter that will follow, as its handle looks in the Partículas tool, linked to what the click picks.
            val emitterView = emitter?.let { geometry.toView(it.x, it.y) }
            if (emitter != null && emitterView != null) {
                drawEmitterHandle(emitter.copy(selected = false), emitterView, u, hovered = false, progress = null)
            }
            if (aim != null) {
                val tv = geometry.toView(aim.x, aim.y)
                if (emitterView != null && (tv - emitterView).getDistance() > 30.dp.toPx() * u) {
                    val dir = (tv - emitterView) / (tv - emitterView).getDistance()
                    drawLine(
                        ZorinColors.Signal.copy(alpha = 0.8f),
                        emitterView + dir * (14.dp.toPx() * u),
                        tv - dir * (14.dp.toPx() * u),
                        strokeWidth = 1.6.dp.toPx() * u,
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx() * u, 5.dp.toPx() * u), phase = -ripple * 10.dp.toPx() * u)
                    )
                }
                when (aim) {
                    is PickTarget.Anchor -> {
                        drawAimRing(tv, u, ripple, ZorinColors.Signal)
                        drawSideTag(measurer, aim.hover.anchor.label, tv, emitterView, u)
                    }
                    is PickTarget.HandSpot -> {
                        drawReticle(tv, u, ZorinColors.Signal)
                        drawTag(measurer, "Ponto da mão", Offset(tv.x, tv.y + 22.dp.toPx() * u), TagPlacement.BELOW, ZorinColors.Signal, ZorinColors.OnSignal, u)
                    }
                    is PickTarget.ObjectSpot -> {
                        drawReticle(tv, u, Color.White)
                        if (!searching) {
                            drawTag(measurer, "Objeto", Offset(tv.x, tv.y + 22.dp.toPx() * u), TagPlacement.BELOW, ZorinColors.BgPanel.copy(alpha = 0.92f), ZorinColors.TextPrimary, u)
                        }
                    }
                }
            }

            val clickedAt = pointer.clicked
            if (pick.resolving && clickedAt != null) {
                // The click was taken: a pulse while the clicked spot is read.
                val r = (10f + 22f * ripple).dp.toPx() * u
                drawCircle(ZorinColors.Signal.copy(alpha = 0.85f * (1f - ripple)), radius = r, center = clickedAt, style = Stroke(2.4.dp.toPx() * u))
                drawCircle(ZorinColors.Signal, radius = 5.dp.toPx() * u, center = clickedAt)
            }
        }
    }
}

/**
 * The anchor's name beside the aim ring, on the side away from the emitter's dashed line (so the two never cross),
 * or on the side with room when that side has none.
 */
private fun DrawScope.drawSideTag(measurer: TextMeasurer, text: String, at: Offset, emitter: Offset?, u: Float) {
    val gap = 18.dp.toPx() * u
    val need = tagSize(measurer, text).width * u + 4.dp.toPx() * u
    val roomRight = size.width - (at.x + gap) >= need
    val roomLeft = at.x - gap >= need
    val toLeft = when {
        emitter != null && emitter.x < at.x -> !roomRight && roomLeft
        emitter != null -> roomLeft || !roomRight
        else -> !roomRight && roomLeft
    }
    drawTag(
        measurer,
        text,
        Offset(if (toLeft) at.x - gap else at.x + gap, at.y),
        if (toLeft) TagPlacement.LEFT else TagPlacement.RIGHT,
        ZorinColors.Signal,
        ZorinColors.OnSignal,
        u
    )
}

/** A soft band of teal light sweeping over the frame while the AI looks for hands ([phase] 0..1, back and forth). */
private fun DrawScope.drawScan(phase: Float, u: Float) {
    val half = size.height * 0.11f
    val y = -half * 0.5f + (size.height + half) * phase
    drawRect(
        Brush.verticalGradient(
            listOf(Color.Transparent, HandGlow.copy(alpha = 0.2f), Color.Transparent),
            startY = y - half,
            endY = y + half
        ),
        topLeft = Offset(0f, y - half),
        size = Size(size.width, 2f * half)
    )
    drawLine(HandGlow.copy(alpha = 0.65f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.3.dp.toPx() * u)
}

private fun nearestHandIndex(hands: List<ParticleCanvasHand>, x: Float, y: Float): Int? =
    hands.indices.minByOrNull { hypot(hands[it].palmX - x, hands[it].palmY - y) }

private fun isExtendedFingertip(hand: ParticleCanvasHand, index: Int): Boolean {
    val dx = hand.landmarksPx[2 * index] - hand.palmX
    val dy = hand.landmarksPx[2 * index + 1] - hand.palmY
    return hypot(dx, dy) >= HandTrackMath.MIN_EXTENDED_FINGERTIP * hand.sizePx
}

private fun handPoints(hand: ParticleCanvasHand, g: PreviewFrameGeometry): Array<Offset> {
    val lm = hand.landmarksPx
    return Array(HandTrackMath.LANDMARK_COUNT) { i -> g.toView(lm[2 * i], lm[2 * i + 1]) }
}

/**
 * Clears the veil over a detected hand, in the shape of its bones and palm with a gaussian edge, and lays a faint teal
 * glow just outside it. Must be drawn in the veil's offscreen layer, after the veil.
 */
private fun DrawScope.drawHandSpotlight(hand: ParticleCanvasHand, g: PreviewFrameGeometry, alpha: Float, highlighted: Boolean) {
    if (alpha <= 0.01f) return
    val pts = handPoints(hand, g)
    // One path for all bones: its stroke is one silhouette, so overlapping bones do not stack up.
    val bones = Path()
    var b = 0
    while (b + 1 < HandBones.size) {
        val p0 = pts[HandBones[b]]
        val p1 = pts[HandBones[b + 1]]
        bones.moveTo(p0.x, p0.y)
        bones.lineTo(p1.x, p1.y)
        b += 2
    }
    val size = hand.sizePx * g.scale
    if (size <= 1f) return
    val palm = g.toView(hand.palmX, hand.palmY)
    val path = bones.asSkiaPath()
    val glowBlur = MaskFilter.makeBlur(FilterBlurMode.NORMAL, size * AURA_BLUR)
    val edgeBlur = MaskFilter.makeBlur(FilterBlurMode.NORMAL, size * SPOT_BLUR)
    drawIntoCanvas { canvas ->
        val sk = canvas.nativeCanvas
        SkPaint().use { p ->
            p.isAntiAlias = true
            p.strokeCap = PaintStrokeCap.ROUND
            p.strokeJoin = PaintStrokeJoin.ROUND
            // The glow first: the cut-out below keeps only its outer rim.
            p.maskFilter = glowBlur
            p.color = HandGlow.copy(alpha = (if (highlighted) 0.26f else 0.15f) * alpha).toArgb()
            p.mode = PaintMode.STROKE
            p.strokeWidth = size * (SPOT_WIDTH + 2f * AURA_REACH)
            sk.drawPath(path, p)
            p.mode = PaintMode.FILL
            sk.drawCircle(palm.x, palm.y, size * (SPOT_PALM + AURA_REACH), p)
            // The veil cleared in the hand's shape; the hand under the pointer a little more.
            p.maskFilter = edgeBlur
            p.blendMode = SkBlendMode.DST_OUT
            p.color = Shade.copy(alpha = (if (highlighted) 1f else 0.88f) * alpha).toArgb()
            p.mode = PaintMode.STROKE
            p.strokeWidth = size * SPOT_WIDTH
            sk.drawPath(path, p)
            p.mode = PaintMode.FILL
            sk.drawCircle(palm.x, palm.y, size * SPOT_PALM, p)
        }
    }
    glowBlur.close()
    edgeBlur.close()
}

/**
 * A detected hand over its spotlight: a line along each extended finger (the ones the particle can stick to), a faint
 * knuckle bar between neighbouring ones, the palm anchor and a breathing dot on every extended fingertip. Curled
 * fingers get no line: nothing to click there. The hand under the pointer brightens.
 */
private fun DrawScope.drawDetectedHand(
    hand: ParticleCanvasHand,
    g: PreviewFrameGeometry,
    u: Float,
    alpha: Float,
    breath: Float,
    highlighted: Boolean
) {
    if (alpha <= 0.01f) return
    val pts = handPoints(hand, g)
    val palm = g.toView(hand.palmX, hand.palmY)
    val round = fun(w: Float) = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val fingers = Path()
    for (chain in FingerChains) {
        if (!isExtendedFingertip(hand, chain.last())) continue
        fingers.moveTo(pts[chain[0]].x, pts[chain[0]].y)
        for (k in 1 until chain.size) fingers.lineTo(pts[chain[k]].x, pts[chain[k]].y)
    }
    val knuckles = Path()
    for (k in 0 until KnuckleBar.size - 1) {
        val a = KnuckleBar[k]
        val b = KnuckleBar[k + 1]
        // Each knuckle's fingertip is three joints further out.
        if (!isExtendedFingertip(hand, a + 3) || !isExtendedFingertip(hand, b + 3)) continue
        knuckles.moveTo(pts[a].x, pts[a].y)
        knuckles.lineTo(pts[b].x, pts[b].y)
    }
    val w = (if (highlighted) 1.8f else 1.4f).dp.toPx() * u
    val lineA = (if (highlighted) 1f else 0.8f) * alpha
    // A faint dark edge keeps the lines readable over bright footage.
    drawPath(fingers, Shade.copy(alpha = 0.22f * alpha), style = round(w * 2.6f))
    drawPath(knuckles, HandGlow.copy(alpha = 0.42f * lineA), style = round(w * 0.9f))
    drawPath(fingers, HandGlow.copy(alpha = 0.95f * lineA), style = round(w))
    // Palm centre: the "palma" anchor.
    drawCircle(Shade.copy(alpha = 0.3f * alpha), radius = 5.dp.toPx() * u, center = palm, style = Stroke(3.dp.toPx() * u))
    drawCircle(HandGlow.copy(alpha = lineA), radius = 5.dp.toPx() * u, center = palm, style = Stroke(1.4.dp.toPx() * u))
    drawCircle(HandGlow.copy(alpha = lineA), radius = 1.6.dp.toPx() * u, center = palm)
    // Fingertips the particle can stick to: dots that breathe.
    for (i in FingertipIndices) {
        if (!isExtendedFingertip(hand, i)) continue
        val p = pts[i]
        val halo = (11f + 5f * breath).dp.toPx() * u
        drawCircle(
            Brush.radialGradient(listOf(HandGlow.copy(alpha = (if (highlighted) 0.6f else 0.45f) * alpha), Color.Transparent), center = p, radius = halo),
            radius = halo,
            center = p
        )
        drawCircle(Shade.copy(alpha = 0.35f * alpha), radius = 6.dp.toPx() * u, center = p, style = Stroke(3.2.dp.toPx() * u))
        drawCircle(HandGlow.copy(alpha = alpha), radius = 6.dp.toPx() * u, center = p, style = Stroke(1.7.dp.toPx() * u))
        drawCircle(Color.White.copy(alpha = alpha), radius = 3.2.dp.toPx() * u, center = p)
    }
}

/** Ring on the fingertip or palm under the pointer, with a ripple. */
private fun DrawScope.drawAimRing(c: Offset, u: Float, ripple: Float, color: Color) {
    val r = 11.dp.toPx() * u
    drawCircle(color.copy(alpha = 0.7f * (1f - ripple)), radius = r + 14.dp.toPx() * u * ripple, center = c, style = Stroke(2.dp.toPx() * u))
    drawCircle(Shade.copy(alpha = 0.45f), radius = r, center = c, style = Stroke(5.dp.toPx() * u))
    drawCircle(color, radius = r, center = c, style = Stroke(2.6.dp.toPx() * u))
    drawCircle(color, radius = 3.dp.toPx() * u, center = c)
}

/** Crosshair reticle at the pointer. */
private fun DrawScope.drawReticle(c: Offset, u: Float, color: Color) {
    val r = 13.dp.toPx() * u
    val w = 1.6.dp.toPx() * u
    drawCircle(Shade.copy(alpha = 0.45f), radius = r, center = c, style = Stroke(w * 2.6f))
    drawCircle(color, radius = r, center = c, style = Stroke(w))
    val t0 = r + 3.dp.toPx() * u
    val t1 = r + 9.dp.toPx() * u
    for (k in 0 until 4) {
        val a = k * PI.toFloat() / 2f
        val d = Offset(cos(a), sin(a))
        drawLine(Shade.copy(alpha = 0.45f), c + d * t0, c + d * t1, strokeWidth = w * 2.6f, cap = StrokeCap.Round)
        drawLine(color, c + d * t0, c + d * t1, strokeWidth = w, cap = StrokeCap.Round)
    }
    drawCircle(color, radius = 1.8.dp.toPx() * u, center = c)
}

// -----------------------------------------------------------------------------------------------------------------
// Pills over the frame (pick hint, tracking progress)
// -----------------------------------------------------------------------------------------------------------------

/**
 * Where the frame box is on the stage, in px of the stage's content box (inside its padding): the box
 * ([boxW]×[boxH]) is centred there, then scaled by [zoom] about its centre and moved by the pan.
 */
internal fun frameRectOnStage(contentW: Float, contentH: Float, boxW: Float, boxH: Float, zoom: Float, panX: Float, panY: Float): Rect {
    val cx = contentW / 2f + panX
    val cy = contentH / 2f + panY
    val w = boxW * zoom
    val h = boxH * zoom
    return Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
}

/**
 * Top-left of a [w]×[h] pill for the frame on screen ([frame] clipped to [bounds], the stage; all px of one layout).
 * The pill is centred on the visible frame and goes, in order: into the stage margin just above the frame (below it
 * when [preferBottom]), where it covers nothing of the picture; else inside the frame's top or bottom edge, whichever
 * covers fewer of [keepClear] (points the user may want to click, with [clearance] around the pill), the top on a tie
 * ([preferBottom]: always the bottom). It never covers [avoid] (the zoom control): it slides right of it, or below it.
 */
internal fun pillPlacement(
    frame: Rect,
    bounds: Rect,
    w: Float,
    h: Float,
    preferBottom: Boolean,
    avoid: Rect?,
    keepClear: List<Offset>,
    margin: Float,
    clearance: Float
): Offset {
    val visible = if (frame.overlaps(bounds)) frame.intersect(bounds) else bounds
    val minX = bounds.left + margin
    val maxX = (bounds.right - margin - w).coerceAtLeast(minX)
    val minY = bounds.top + margin / 2f
    val maxY = (bounds.bottom - margin / 2f - h).coerceAtLeast(minY)
    val centred = (visible.center.x - w / 2f).coerceIn(minX, maxX)
    fun rect(x: Float, y: Float) = Rect(x, y, x + w, y + h)
    fun covers(r: Rect) = avoid != null && r.overlaps(avoid)
    // Clear of the zoom control: as is, slid right of it, or null.
    fun clearX(y: Float): Float? = when {
        !covers(rect(centred, y)) -> centred
        avoid != null && avoid.right + margin <= maxX -> avoid.right + margin
        else -> null
    }

    val outside = if (preferBottom) visible.bottom + margin else visible.top - margin - h
    if (outside in minY..maxY) clearX(outside)?.let { return Offset(it, outside) }

    val top = (visible.top + margin).coerceIn(minY, maxY)
    val bottom = (visible.bottom - margin - h).coerceIn(minY, maxY)
    val y = if (preferBottom) bottom else {
        fun hits(y: Float): Int {
            val r = rect(centred, y).inflate(clearance)
            return keepClear.count { r.contains(it) }
        }
        if (hits(bottom) < hits(top)) bottom else top
    }
    clearX(y)?.let { return Offset(it, y) }
    // No room beside the zoom control: below it.
    return Offset(centred, ((avoid?.bottom ?: y) + margin / 2f).coerceIn(minY, maxY))
}

/**
 * Top-left of a [w]×[h] pill in the stage margin BESIDE the visible frame, at the height of its top edge: the right
 * side when it is wide enough, else the left one (below the zoom control [avoid] if they would meet); null when
 * neither side has [w] + 2 × [margin] of room. Used when the margin above and below the frame is too thin (a portrait
 * frame as tall as the stage), so the pill never sits on the picture while the stage has room beside it.
 */
internal fun pillBesideFrame(frame: Rect, bounds: Rect, w: Float, h: Float, margin: Float, avoid: Rect?): Offset? {
    val visible = if (frame.overlaps(bounds)) frame.intersect(bounds) else return null
    val x = when {
        bounds.right - visible.right >= w + 2f * margin -> visible.right + margin
        visible.left - bounds.left >= w + 2f * margin -> visible.left - margin - w
        else -> return null
    }
    val minY = bounds.top + margin / 2f
    val maxY = (bounds.bottom - margin / 2f - h).coerceAtLeast(minY)
    var y = (visible.top + margin).coerceIn(minY, maxY)
    if (avoid != null && Rect(x, y, x + w, y + h).overlaps(avoid)) y = (avoid.bottom + margin / 2f).coerceIn(minY, maxY)
    return Offset(x, y)
}

/** Room for a pill beside the visible frame (the wider side), px, less the margins on both sides of the pill. */
internal fun roomBesideFrame(frame: Rect, bounds: Rect, margin: Float): Float {
    if (!frame.overlaps(bounds)) return 0f
    val visible = frame.intersect(bounds)
    return (maxOf(bounds.right - visible.right, visible.left - bounds.left) - 2f * margin).coerceAtLeast(0f)
}

/** Whether a pill of height [h] fits in the stage margin just above the frame (below it when [preferBottom]). */
internal fun pillFitsOutsideFrame(frame: Rect, bounds: Rect, h: Float, preferBottom: Boolean, margin: Float): Boolean {
    val visible = if (frame.overlaps(bounds)) frame.intersect(bounds) else bounds
    val minY = bounds.top + margin / 2f
    val maxY = bounds.bottom - margin / 2f - h
    val outside = if (preferBottom) visible.bottom + margin else visible.top - margin - h
    return maxY >= minY && outside in minY..maxY
}

/**
 * Lays one pill over the frame on screen: in the stage margin above or below the frame when it fits there, else
 * beside the frame when the stage has room on a side ([pillBesideFrame], narrower if need be: its text wraps), else on
 * the frame with [pillPlacement]. [frame], [bounds] and [avoid] in px of this layout. On the frame, the pill may be
 * wider than a narrow (portrait) frame: it keeps its text on one line rather than squeeze it.
 */
@Composable
internal fun PillOverFrame(
    frame: Rect,
    bounds: Rect,
    preferBottom: Boolean,
    avoid: Rect?,
    keepClear: List<Offset> = emptyList(),
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
        val margin = 8.dp.toPx()
        val maxW = (bounds.width - 2f * margin).coerceAtMost(PILL_MAX_WIDTH_DP.dp.toPx()).coerceAtLeast(1f)
        val m = measurables.first()
        val naturalW = min(m.maxIntrinsicWidth(constraints.maxHeight).toFloat(), maxW)
        if (!pillFitsOutsideFrame(frame, bounds, m.minIntrinsicHeight(naturalW.roundToInt()).toFloat(), preferBottom, margin)) {
            val sideW = min(naturalW, roomBesideFrame(frame, bounds, margin))
            if (sideW >= PILL_MIN_SIDE_WIDTH_DP.dp.toPx()) {
                val pill = m.measure(Constraints(maxWidth = sideW.roundToInt()))
                val beside = pillBesideFrame(frame, bounds, pill.width.toFloat(), pill.height.toFloat(), margin, avoid)
                if (beside != null) {
                    return@Layout layout(constraints.maxWidth, constraints.maxHeight) {
                        pill.place(beside.x.roundToInt(), beside.y.roundToInt())
                    }
                }
                return@Layout layout(constraints.maxWidth, constraints.maxHeight) {
                    val at = pillPlacement(
                        frame, bounds, pill.width.toFloat(), pill.height.toFloat(), preferBottom, avoid, keepClear,
                        margin = margin,
                        clearance = 20.dp.toPx()
                    )
                    pill.place(at.x.roundToInt(), at.y.roundToInt())
                }
            }
        }
        val pill = m.measure(Constraints(maxWidth = maxW.roundToInt()))
        val at = pillPlacement(
            frame, bounds, pill.width.toFloat(), pill.height.toFloat(), preferBottom, avoid, keepClear,
            margin = margin,
            clearance = 20.dp.toPx()
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            pill.place(at.x.roundToInt(), at.y.roundToInt())
        }
    }
}

private const val PILL_MAX_WIDTH_DP = 520
/** Narrowest pill worth putting beside the frame (its text wraps to two lines there). */
private const val PILL_MIN_SIDE_WIDTH_DP = 200

/** Hint pill of pick mode (stage level, so it keeps its size when the frame is zoomed). */
@Composable
internal fun ParticlePickHintPill(
    controller: DesktopEditorController,
    pick: ParticlePickUiState,
    handsUi: ParticleHandDetectUiState,
    modifier: Modifier = Modifier,
    queuedBehindTrack: Boolean = false
) {
    val hint = pickHint(pick, handsUi, queuedBehindTrack)
    val warning = hint.tone == PickHintTone.WARNING
    StagePill(modifier, border = if (warning) ZorinColors.AccentAmber else ZorinColors.Signal) {
        when (hint.tone) {
            PickHintTone.BUSY -> CircularProgressIndicator(color = ZorinColors.Signal, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
            PickHintTone.WARNING -> Icon(Icons.Default.WarningAmber, null, tint = ZorinColors.AccentAmber, modifier = Modifier.size(16.dp))
            PickHintTone.NORMAL -> Icon(Icons.Default.PanTool, null, tint = ZorinColors.Signal, modifier = Modifier.size(15.dp))
        }
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                hint.text,
                color = if (warning) ZorinColors.AccentAmber else ZorinColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            hint.detail?.let {
                Text(it, color = ZorinColors.TextSecondary, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        PillDivider()
        PillAction("Cancelar", onClick = { controller.cancelParticleTargetPick() })
        KeyCap("Esc")
    }
}

/** Progress of the tracking job on the preview, with its cancel (the inspector shows the same job in full). */
@Composable
internal fun ParticleTrackingPill(job: ParticleTrackUiState, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val progress = trackProgress(job)
    StagePill(modifier, border = ZorinColors.Signal) {
        CircularProgressIndicator(
            progress = { progress },
            color = ZorinColors.Signal,
            trackColor = ZorinColors.BgElevated,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(18.dp)
        )
        Text(
            trackingPillStage(job.stage),
            color = ZorinColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Text(
            "${(progress * 100f).roundToInt()}%",
            color = ZorinColors.TextSecondary,
            fontSize = 12.sp,
            fontFamily = TimecodeFamily
        )
        PillDivider()
        PillAction("Cancelar", onClick = onCancel)
    }
}

/** The stage of a tracking job for the pill, which shows the percentage: without the worker's "41/125" frame count. */
internal fun trackingPillStage(stage: String): String =
    stage.replace(Regex("""\s*\d+\s*/\s*\d+\s*$"""), "").trim().ifBlank { "Rastreando…" }

/** Progress of a tracking job as 0..1 (a worker that reports nothing sensible counts as 0). */
private fun trackProgress(job: ParticleTrackUiState): Float = job.progress.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f

@Composable
private fun StagePill(modifier: Modifier, border: Color, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .widthIn(max = PILL_MAX_WIDTH_DP.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.BgPanel)
            .border(1.dp, border.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        content = content
    )
}

@Composable
private fun PillDivider() {
    Box(Modifier.width(1.dp).height(16.dp).background(ZorinColors.Border))
}

@Composable
private fun PillAction(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = ZorinColors.TextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.dp)
    )
}

@Composable
private fun KeyCap(label: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(ZorinColors.BgElevated)
            .border(1.dp, ZorinColors.Border, RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(label, color = ZorinColors.TextMuted, fontSize = 10.sp, fontFamily = TimecodeFamily)
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Luz 3D bulbs
// -----------------------------------------------------------------------------------------------------------------

/**
 * The lights of the Luz 3D target, drawn where the renderer puts them: light x/y are coordinates of the clip's
 * oriented picture, sent through the clip's placement (crop, mirror, turns, fit, pose) to the canvas. A drag maps the
 * pointer back the same way, so the bulb stays under the pointer for the whole drag. Pressing near a bulb grabs it;
 * dragging elsewhere brings the nearest bulb to the pointer.
 */
@Composable
internal fun RelightBulbOverlay(
    controller: DesktopEditorController,
    state: ProjectState,
    lights: List<VirtualLight3D>,
    localMs: Long,
    selectedId: String?,
    geometry: PreviewFrameGeometry,
    placements: List<RenderedLayerPlacement>,
    frameSizes: Map<String, Pair<Int, Int>>,
    zoom: Float
) {
    if (!geometry.isUsable) return
    val bulbs: List<Pair<VirtualLight3D, Offset>> = remember(state, lights, localMs, geometry, placements, frameSizes) {
        lights.filter { it.enabled }.mapNotNull { light ->
            val pose = light.evaluateAt(localMs)
            controller.relightLightCanvasPx(pose.x, pose.y, geometry.canvasW, geometry.canvasH, placements)
                ?.let { (x, y) -> light to geometry.toView(x, y) }
        }
    }
    val effectiveSelected = selectedId ?: lights.firstOrNull()?.id
    val u = 1f / zoom.coerceIn(0.25f, 4f)

    Canvas(Modifier.fillMaxSize()) {
        for ((light, c) in bulbs.sortedBy { it.first.id == effectiveSelected }) {
            val color = Color(light.colorArgb)
            val sel = light.id == effectiveSelected
            drawCircle(color.copy(alpha = 0.22f), radius = (if (sel) 28f else 20f).dp.toPx() * u, center = c)
            drawCircle(Shade.copy(alpha = 0.35f), radius = (if (sel) 12.5f else 9.5f).dp.toPx() * u, center = c)
            drawCircle(Color.White, radius = (if (sel) 11f else 8f).dp.toPx() * u, center = c)
            drawCircle(color, radius = (if (sel) 8f else 6f).dp.toPx() * u, center = c)
        }
    }

    val bulbsNow by rememberUpdatedState(bulbs)
    val geometryNow by rememberUpdatedState(geometry)
    val placementsNow by rememberUpdatedState(placements)
    val zoomNow by rememberUpdatedState(zoom)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.type != PointerEventType.Press || !ev.buttons.isPrimaryPressed) continue
                        val ch = ev.changes.firstOrNull() ?: continue
                        val nearest = bulbsNow.minByOrNull { (it.second - ch.position).getDistance() } ?: continue
                        val z = zoomNow.coerceIn(0.25f, 4f)
                        val near = (nearest.second - ch.position).getDistance() <= BULB_HIT_DP.dp.toPx() / z
                        val lightId = nearest.first.id
                        // Grabbed near its centre: keep that offset; grabbed elsewhere: the bulb comes to the pointer.
                        val grab = if (near) nearest.second - ch.position else Offset.Zero
                        if (near) controller.selectRelightLight(lightId)
                        ch.consume()
                        val slop = DRAG_SLOP_DP.dp.toPx() / z
                        var travel = Offset.Zero
                        var dragging = near
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull { it.id == ch.id } ?: break
                            val d = c.positionChange()
                            c.consume()
                            if (!c.pressed) break
                            travel += d
                            if (!dragging && travel.getDistance() > slop) {
                                dragging = true
                                controller.selectRelightLight(lightId)
                            }
                            if (!dragging) continue
                            val g = geometryNow
                            val p = g.toCanvas(c.position + grab)
                            controller.relightLightFromCanvas(p.x, p.y, g.canvasW, g.canvasH, placementsNow)?.let { (lx, ly) ->
                                if (lx.isFinite() && ly.isFinite()) controller.moveRelightLight(lightId, lx, ly)
                            }
                        }
                    }
                }
            }
    )
}

