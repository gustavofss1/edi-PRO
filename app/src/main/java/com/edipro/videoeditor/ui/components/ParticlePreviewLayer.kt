package com.edipro.videoeditor.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.edipro.videoeditor.ai.AndroidParticleMath
import com.edipro.videoeditor.ai.AndroidParticleRenderer
import com.edipro.videoeditor.ai.ParticleGlow
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.ui.theme.EdiColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Short side of the particle render while playing (smooth) and while paused (sharper stills). */
private const val PLAYING_SHORT_SIDE = 540
private const val PAUSED_SHORT_SIDE = 720

/**
 * Live particle layer of the preview, covering the whole canvas and taking no touches (the emitter handle,
 * [ParticleEmitterHandle], is separate).
 *
 * The emitter is simulated and rendered on [Dispatchers.Default], always for the newest state (conflated, so a
 * slow frame never queues work), into a small pool of bitmaps; the main thread only draws the last finished frame.
 * Normal particles draw SrcOver; the glow layer (straight alpha, see AndroidParticleRendering.kt) draws Plus, so it
 * adds light to the video exactly like the desktop; the emitter's light draws as a soft glow underneath, also
 * Plus (the export adds it the same way). Android has no 3D relight for particle light: this 2D glow stands in.
 */
@Composable
internal fun ParticleLayerPreview(
    state: ProjectState,
    item: OverlayItem,
    itemLocalMs: Long,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    modifier: Modifier = Modifier
) {
    val shortSide = if (state.isPlaying) PLAYING_SHORT_SIDE else PAUSED_SHORT_SIDE
    val (renderW, renderH) = AndroidParticleMath.renderSize(canvasWidthPx, canvasHeightPx, shortSide)
    val request by rememberUpdatedState(ParticlePreviewRequest(state, item, itemLocalMs, renderW, renderH))
    val renderer = remember(item.id) { AndroidParticleRenderer() }
    val pool = remember(item.id) { ParticleBitmapPool() }
    var shown by remember(item.id) { mutableStateOf<ParticlePreviewFrame?>(null) }

    LaunchedEffect(item.id) {
        snapshotFlow { request }
            .conflate()
            .collect { req ->
                shown = withContext(Dispatchers.Default) { renderPreviewFrame(renderer, pool, req) }
            }
    }

    Canvas(modifier = modifier) {
        val f = shown ?: return@Canvas
        val sx = size.width / f.renderW
        val sy = size.height / f.renderH
        f.glow?.let { g ->
            val center = Offset(g.x * sx, g.y * sy)
            val radius = g.radius * (sx + sy) * 0.5f
            drawCircle(
                brush = Brush.radialGradient(*f.glowStops, center = center, radius = radius),
                radius = radius,
                center = center,
                blendMode = BlendMode.Plus
            )
        }
        if (f.normal == null && f.additive == null) return@Canvas
        val x0 = (f.left * sx).roundToInt()
        val y0 = (f.top * sy).roundToInt()
        val dstOffset = IntOffset(x0, y0)
        val dstSize = IntSize(
            ((f.left + f.width) * sx).roundToInt() - x0,
            ((f.top + f.height) * sy).roundToInt() - y0
        )
        val srcSize = IntSize(f.width, f.height)
        f.normal?.let {
            drawImage(
                image = it,
                srcOffset = IntOffset.Zero,
                srcSize = srcSize,
                dstOffset = dstOffset,
                dstSize = dstSize,
                filterQuality = FilterQuality.Low
            )
        }
        f.additive?.let {
            drawImage(
                image = it,
                srcOffset = IntOffset.Zero,
                srcSize = srcSize,
                dstOffset = dstOffset,
                dstSize = dstSize,
                blendMode = BlendMode.Plus,
                filterQuality = FilterQuality.Low
            )
        }
    }
}

/**
 * Drag handle of the selected emitter: sits where the particles are emitted (following the tracked object when
 * the emitter has desktop tracking, where a drag moves the offset from the object). A drag reports canvas-relative
 * offsets (dx / (W / 2), the unit of the layer offset).
 */
@Composable
internal fun ParticleEmitterHandle(
    state: ProjectState,
    item: OverlayItem,
    itemLocalMs: Long,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    onSelect: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (dxNorm: Float, dyNorm: Float) -> Unit
) {
    val cfg = item.particles ?: return
    val pose = ParticleTrackResolver.emitterPoseAt(
        project = state,
        item = item,
        config = cfg,
        localMs = itemLocalMs,
        canvasW = canvasWidthPx.roundToInt().coerceAtLeast(1),
        canvasH = canvasHeightPx.roundToInt().coerceAtLeast(1),
        pixelSnap = false
    )
    val sizeDp = 44.dp
    val halfPx = with(LocalDensity.current) { sizeDp.toPx() } / 2f
    val latestW by rememberUpdatedState(canvasWidthPx)
    val latestH by rememberUpdatedState(canvasHeightPx)
    val latestSelect by rememberUpdatedState(onSelect)
    val latestDragStart by rememberUpdatedState(onDragStart)
    val latestDrag by rememberUpdatedState(onDrag)
    val accent = if (cfg.isTracked()) EdiColors.AccentCyan else EdiColors.AccentAmber
    Box(
        modifier = Modifier
            .offset { IntOffset((pose.x - halfPx).roundToInt(), (pose.y - halfPx).roundToInt()) }
            .size(sizeDp)
            .semantics { contentDescription = "Mover emissor de partículas" }
            .pointerInput(item.id) {
                detectTapGestures(onTap = { latestSelect() })
            }
            .pointerInput(item.id) {
                detectDragGestures(
                    onDragStart = { latestDragStart() },
                    onDrag = { change, amount ->
                        change.consume()
                        latestDrag(amount.x / (latestW / 2f), amount.y / (latestH / 2f))
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f))
                .border(2.dp, Color.White.copy(alpha = 0.92f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
        }
    }
}

/** What to render: identity of the state and item (a new state is a new frame), time and render size. */
private class ParticlePreviewRequest(
    val state: ProjectState,
    val item: OverlayItem,
    val localMs: Long,
    val renderW: Int,
    val renderH: Int
) {
    override fun equals(other: Any?): Boolean =
        other is ParticlePreviewRequest && other.state === state && other.item === item &&
            other.localMs == localMs && other.renderW == renderW && other.renderH == renderH

    override fun hashCode(): Int =
        ((System.identityHashCode(state) * 31 + System.identityHashCode(item)) * 31 + localMs.hashCode()) * 31 +
            renderW * 7919 + renderH
}

/** A finished frame: layer bitmaps hold the layer at (0, 0); it belongs at ([left], [top]) of the render canvas. */
private class ParticlePreviewFrame(
    val renderW: Int,
    val renderH: Int,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val normal: ImageBitmap?,
    val additive: ImageBitmap?,
    val glow: ParticleGlow?,
    val glowStops: Array<Pair<Float, Color>>
)

/**
 * Bitmaps the background renderer writes into, rotating through [SLOTS] slots so it never writes a bitmap the
 * screen may still be drawing. Each slot keeps one bitmap per layer kind, grown as needed (never shrunk).
 */
private class ParticleBitmapPool {
    private val bitmaps = arrayOfNulls<Bitmap>(SLOTS * 2)
    private var slot = 0

    fun nextSlot() {
        slot = (slot + 1) % SLOTS
    }

    /** Bitmap of at least [w] x [h] for layer [kind] (0 = normal, 1 = glow) in the current slot. */
    fun bitmap(kind: Int, w: Int, h: Int): Bitmap {
        val i = slot * 2 + kind
        val cur = bitmaps[i]
        if (cur != null && cur.width >= w && cur.height >= h) return cur
        val nw = maxOf(cur?.width ?: 0, roundUp32(w))
        val nh = maxOf(cur?.height ?: 0, roundUp32(h))
        // The old bitmap may still be on screen: leave it to the garbage collector instead of recycling it.
        return Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888).also { bitmaps[i] = it }
    }

    private fun roundUp32(v: Int): Int = (v + 31) and 31.inv()

    private companion object {
        const val SLOTS = 3
    }
}

private fun renderPreviewFrame(
    renderer: AndroidParticleRenderer,
    pool: ParticleBitmapPool,
    req: ParticlePreviewRequest
): ParticlePreviewFrame? {
    val frame = renderer.render(req.state, req.item, req.localMs, req.renderW, req.renderH) ?: return null
    val layers = frame.layers
    var normal: ImageBitmap? = null
    var additive: ImageBitmap? = null
    if (layers != null) {
        pool.nextSlot()
        val w = layers.width
        val h = layers.height
        layers.normal?.let { px ->
            val bmp = pool.bitmap(0, w, h)
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            normal = bmp.asImageBitmap()
        }
        layers.additive?.let { px ->
            val bmp = pool.bitmap(1, w, h)
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            additive = bmp.asImageBitmap()
        }
    }
    val glow = frame.glow
    val stops = if (glow != null) {
        Array(glow.positions.size) { i -> glow.positions[i] to Color(glow.argbAt(i)) }
    } else emptyArray()
    return ParticlePreviewFrame(
        renderW = req.renderW,
        renderH = req.renderH,
        left = layers?.left ?: 0,
        top = layers?.top ?: 0,
        width = layers?.width ?: 0,
        height = layers?.height ?: 0,
        normal = normal,
        additive = additive,
        glow = glow,
        glowStops = stops
    )
}
