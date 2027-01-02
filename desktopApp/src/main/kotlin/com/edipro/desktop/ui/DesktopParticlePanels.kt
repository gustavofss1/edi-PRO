package com.edipro.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.ai.ParticleRenderer
import com.edipro.videoeditor.ai.ParticleSystem
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.exp
import kotlin.math.ln

/*
 * Efeitos especiais · Partículas: the inspector panel, and the controller entry points the preview uses.
 *
 * Preview hand-off (all on DesktopEditorController; canvas = the preview render canvas, i.e.
 * `renderer.lastRenderedCanvasSize()`, and `placements` = `renderer.lastRenderedPlacements()`; both may be empty
 * before the first render, the helpers then fall back to the shared placement maths with the frame sizes of
 * `mediaFrameSizes`, probed in the background on first use; collect it so the preview re-places when one arrives):
 *
 * - Emitters: `particleEmitterHandles(canvasW, canvasH)` gives the emitters on screen at the playhead (position,
 *   type colour, emission radius, tracked/onTarget/selected). `particleEmitterHandleAt(x, y, handles, radius)` hit
 *   tests them, `selectParticleEmitter(itemId)` selects one and `moveParticleEmitterTo(itemId, x, y, canvasW,
 *   canvasH)` drags it (a tracked emitter gets a nudge from its tracked spot; one drag = one undo step).
 * - Tracked path: `selectedEmitterTrackedPath(canvasW, canvasH)`: polylines (x0, y0, x1, y1, …) of the selected
 *   emitter over its layer, one per stretch where the object is on screen (cached).
 * - Pick mode: `particlePick` (active, itemId, resolving, missNote). `beginParticleTargetPick()` opens it (the panel
 *   button), `cancelParticleTargetPick()` closes it (Esc, the pill), `completeParticleTargetPick(nx, ny, placements,
 *   canvasW, canvasH)` is the click, nx/ny = 0..1 on the preview frame. It cancels itself on tool, selection,
 *   delete, undo/redo and project changes.
 * - Hands: `particleHands` (searching, layers, handCount, message) updates while pick mode is open (again when the
 *   frame at the playhead changes; paused during playback). `particleHandsOnCanvas(canvasW, canvasH, placements)`
 *   maps them to canvas px (21 landmarks, palm centre, size); `particleHandHoverAt(x, y, hands)` names the fingertip
 *   or palm under the pointer (`ParticleHandHover.label`: "ponta do indicador", "palma").
 * - Tracking job: `particleTrack` (isTracking, progress, stage, emitterId, lastError, lastResult).
 * - Luz 3D bulbs: `relightLightCanvasPx(lightX, lightY, canvasW, canvasH, placements)` and
 *   `relightLightFromCanvas(x, y, canvasW, canvasH, placements)` map a light through the target's oriented image;
 *   the top-level `relightLightToCanvasPx` / `relightLightFromCanvasPx` do it for one `RenderedLayerPlacement`.
 * - Labels: `overlayItemKindLabel(item)` = "Partícula" / "Texto" / "Camada" (delete pill).
 */

private val PtBr: Locale = Locale.forLanguageTag("pt-BR")

/** The same light colours the Luz 3D panel offers. */
private val LightSwatches = listOf(0xFFFFE5C8L, 0xFFFFA53BL, 0xFF00E5FFL, 0xFF3898FFL, 0xFF8B3DFFL, 0xFFFF2EA8L, 0xFF00E676L)

/** The layer lengths the controller accepts: the slider covers all of them, so touching it never cuts a long layer. */
private const val DURATION_MIN_MS = DesktopEditorController.PARTICLE_MIN_DURATION_MS
private const val DURATION_MAX_MS = DesktopEditorController.PARTICLE_SOURCE_DURATION_MS

/**
 * Layer length slider: logarithmic, so short effects (the common case) get most of the travel (5 s sits at about
 * 40%, 1 min at 70%), in 0,1 s steps up to 1 min and whole seconds after.
 */
internal fun durationToSlider(ms: Long): Float {
    val c = ms.coerceIn(DURATION_MIN_MS, DURATION_MAX_MS).toDouble()
    return (ln(c / DURATION_MIN_MS) / ln(DURATION_MAX_MS.toDouble() / DURATION_MIN_MS)).toFloat()
}

internal fun sliderToDuration(v: Float): Long {
    if (v <= 0f) return DURATION_MIN_MS
    if (v >= 1f) return DURATION_MAX_MS
    val ms = DURATION_MIN_MS * exp(v * ln(DURATION_MAX_MS.toDouble() / DURATION_MIN_MS))
    val step = if (ms < 60_000.0) 100.0 else 1_000.0
    return ((ms / step).roundToLong() * step.toLong()).coerceIn(DURATION_MIN_MS, DURATION_MAX_MS)
}

/** "4,5 s", or "2 min 30 s" from a minute up. */
internal fun formatLayerLength(ms: Long): String {
    if (ms < 60_000L) return String.format(PtBr, "%.1f s", ms / 1000.0)
    val totalS = (ms + 500L) / 1000L
    val m = totalS / 60L
    val s = totalS % 60L
    return if (s == 0L) "$m min" else "$m min $s s"
}

private fun percent(v: Float): String = "${(v * 100f).roundToInt()}%"

/**
 * Label of the size slider. An emitter locked to a hand takes its base size from the hand on screen
 * (`ParticleEmitterConfig.sizesByHand`, `ParticleTrackData.handBaseScale`), so there the slider is a multiplier of that:
 * 100% = in proportion to the hand. Snow fills the frame and keeps its own size, so its slider stays plain.
 */
internal fun particleSizeLabel(cfg: ParticleEmitterConfig): String =
    if (cfg.sizesByHand()) "Tamanho (em relação à mão)" else "Tamanho"

@Composable
fun ParticlesInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val selected = controller.selectedParticleEmitter(state)
    val item = selected?.second
    val cfg = item?.let { it.particles ?: ParticleEmitterConfig() }

    ParticleTypeCard(controller, state, cfg)

    if (item == null || cfg == null) {
        ParticleLayersCard(controller, state)
        return
    }

    // The emitter's next step, "Travar em mão ou objeto", comes right under the (compact) type strip, so it is in
    // view as soon as an emitter is added or selected.
    ParticleTrackingCard(controller, state, item, cfg)
    ParticleColorCard(controller, cfg)
    ParticleLightCard(controller, cfg)
    ParticleTuningCard(controller, item, cfg)
    ParticleLayersCard(controller, state)
}

// -----------------------------------------------------------------------------------------------------------------
// Type grid with live previews
// -----------------------------------------------------------------------------------------------------------------

/**
 * "Tipo". Without a selected emitter it is the catalogue: two columns of live tiles with a line about each, and a
 * click adds that type at the playhead. With one selected it shrinks to a strip of small tiles (the selected and the
 * hovered one move, the others show their still), so the emitter's own controls stay in view; the line under the
 * strip names the hovered or selected type.
 */
@Composable
private fun ParticleTypeCard(controller: DesktopEditorController, state: ProjectState, cfg: ParticleEmitterConfig?) {
    StudioSectionCard("Tipo") {
        Text(
            if (cfg != null) "Trocar o tipo restaura a cor e os ajustes."
            else "Clique em um tipo para colocá-lo no cursor da linha do tempo.",
            color = ZorinColors.TextMuted,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
        // Live tiles pause while the window is in the background and during playback (the preview needs the CPU).
        val animate = LocalWindowInfo.current.isWindowFocused && !state.isPlaying
        if (cfg != null) {
            var hovered by remember { mutableStateOf<ParticleType?>(null) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ParticleType.entries.chunked(COMPACT_COLUMNS).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        row.forEach { type ->
                            ParticleTypeMiniTile(
                                type = type,
                                selected = cfg.type == type,
                                animate = animate,
                                onHover = { over -> hovered = if (over) type else hovered.takeIf { it != type } },
                                onClick = { controller.setSelectedParticleType(type) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(COMPACT_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            val shown = hovered ?: cfg.type
            Text(
                "${shown.label} · ${shown.description}",
                color = if (shown == cfg.type) ZorinColors.TextSecondary else ZorinColors.TextPrimary,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ParticleType.entries.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        pair.forEach { type ->
                            ParticleTypeTile(
                                type = type,
                                selected = false,
                                animate = animate,
                                onClick = { controller.addParticleOverlay(type) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        val addType = controller.preferredParticleType(state)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(ZorinColors.Signal)
                .clickable { controller.addParticleOverlay(addType) }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            Icon(Icons.Default.Add, null, tint = ZorinColors.OnSignal, modifier = Modifier.size(18.dp))
            CapsLabel("Adicionar partícula no cursor", color = ZorinColors.OnSignal, fontSize = 13.sp)
        }
        Text(
            "Adiciona ${addType.label.lowercase(PtBr)} em ${formatShortDuration(state.playheadMs)}, por 5 s.",
            color = ZorinColors.TextMuted,
            fontSize = 10.sp,
            lineHeight = 13.sp
        )
    }
}

@Composable
private fun ParticleTypeTile(
    type: ParticleType,
    selected: Boolean,
    animate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(ZorinColors.BgElevated)
            .border(if (selected) 1.5.dp else 0.dp, if (selected) ZorinColors.Signal else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ParticleTilePreview(
            type = type,
            animate = animate,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(TILE_W_DP / TILE_H_DP)
                .clip(RoundedCornerShape(7.dp))
                .background(TilePreviewBg)
        )
        CapsLabel(type.label, color = if (selected) ZorinColors.Signal else ZorinColors.TextPrimary, fontSize = 11.sp)
        Text(
            type.description,
            color = ZorinColors.TextMuted,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * A small tile of the compact type strip: the type's still (live while selected or under the pointer) and the first
 * word of its name.
 */
@Composable
private fun ParticleTypeMiniTile(
    type: ParticleType,
    selected: Boolean,
    animate: Boolean,
    onHover: (Boolean) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) { onHover(hovered) }
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (hovered && !selected) ZorinColors.BgCard else ZorinColors.BgElevated)
            .border(if (selected) 1.5.dp else 0.dp, if (selected) ZorinColors.Signal else Color.Transparent, shape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ParticleTilePreview(
            type = type,
            animate = animate && (selected || hovered),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(TILE_W_DP / TILE_H_DP)
                .clip(RoundedCornerShape(5.dp))
                .background(TilePreviewBg)
        )
        CapsLabel(
            type.label.substringBefore(' '),
            color = if (selected) ZorinColors.Signal else ZorinColors.TextSecondary,
            fontSize = 9.sp
        )
    }
}

private const val COMPACT_COLUMNS = 5
private const val TILE_W_DP = 120f
private const val TILE_H_DP = 84f
private const val TILE_FRAME_MS = 83L
private const val TILE_LOOP_MS = 600_000L
private val TilePreviewBg = Color(0xFF0E0C0A)

/**
 * A live miniature of [type] drawn by the shared particle system (the same simulation and renderer as the export),
 * about 12 frames per second while [animate] and on screen. Frames are rendered off the UI thread. A paused tile
 * shows the type's still, a lively moment chosen per type (a paused lightning tile would otherwise often keep a
 * frame between two strikes, i.e. an empty box), and the animation starts again from it.
 */
@Composable
private fun ParticleTilePreview(type: ParticleType, animate: Boolean, modifier: Modifier = Modifier) {
    // About 120×84 px at 1x; capped at 1.5x on HiDPI screens so ten live tiles stay cheap.
    val density = LocalDensity.current.density.coerceIn(1f, 1.5f)
    val renderer = remember(type, density) {
        TilePreviewRenderer(type, (TILE_W_DP * density).roundToInt(), (TILE_H_DP * density).roundToInt())
    }
    var frame by remember(renderer) { mutableStateOf<ImageBitmap?>(null) }
    // Animation time; every pause puts the tile back on its still.
    val clock = remember(renderer) { longArrayOf(renderer.stillMs) }
    var showingStill by remember(renderer) { mutableStateOf(false) }
    var onScreen by remember { mutableStateOf(true) }
    Box(
        modifier = modifier.onGloballyPositioned { c ->
            val b = c.boundsInWindow()
            onScreen = b.width >= 2f && b.height >= 2f
        }
    ) {
        frame?.let { Image(bitmap = it, contentDescription = type.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
    LaunchedEffect(renderer, animate, onScreen) {
        if (!animate || !onScreen) {
            clock[0] = renderer.stillMs
            if (frame == null || !showingStill) {
                frame = withContext(Dispatchers.Default) { renderer.render(renderer.stillMs) }
                showingStill = true
            }
            return@LaunchedEffect
        }
        if (frame == null) frame = withContext(Dispatchers.Default) { renderer.render(clock[0]) }
        showingStill = false
        var lastNs = System.nanoTime()
        var waitMs = TILE_FRAME_MS
        while (isActive) {
            delay(waitMs)
            val t0 = System.nanoTime()
            clock[0] += (t0 - lastNs) / 1_000_000L
            lastNs = t0
            // Start over after a long run, before the simulation clock gets large.
            if (clock[0] - renderer.stillMs > TILE_LOOP_MS) clock[0] = renderer.stillMs
            val timeMs = clock[0]
            frame = withContext(Dispatchers.Default) { renderer.render(timeMs) }
            val spentMs = (System.nanoTime() - t0) / 1_000_000L
            // A slow frame never turns into back-to-back rendering: at least a third of the frame time is left idle.
            waitMs = (TILE_FRAME_MS - spentMs).coerceAtLeast(TILE_FRAME_MS / 3)
        }
    }
}

/**
 * How a tile frames its type: [zoom] magnifies the default look (a bigger simulated canvas, cropped), [emitterY]
 * places the emitter, and [stillMs] is the moment of the still frame (a lively one: a bolt of lightning, a fresh
 * burst of confetti), from which the animation then runs. The simulation is seeded, so the moment is stable.
 */
private class TileLook(val zoom: Float, val emitterY: Float, val stillMs: Long)

private fun tileLook(type: ParticleType): TileLook = when (type) {
    ParticleType.SMOKE -> TileLook(1.4f, 0.86f, 4_700L)
    ParticleType.FIRE -> TileLook(1.8f, 0.86f, 2_500L)
    ParticleType.LIGHTNING -> TileLook(1.4f, 0.5f, 3_300L)
    ParticleType.ENERGY -> TileLook(2.0f, 0.5f, 1_000L)
    ParticleType.SPARKS -> TileLook(1.2f, 0.45f, 1_700L)
    ParticleType.MAGIC_DUST -> TileLook(1.6f, 0.5f, 4_100L)
    ParticleType.EMBERS -> TileLook(1.8f, 0.9f, 4_700L)
    ParticleType.SNOW -> TileLook(1.4f, 0.3f, 5_100L)
    ParticleType.CONFETTI -> TileLook(1.0f, 0.7f, 900L)
    ParticleType.BUBBLES -> TileLook(1.5f, 0.9f, 3_800L)
}

/**
 * Renders one type's default look over a dark backdrop, magnified per [tileLook] (the particle system sizes
 * everything from the canvas, so simulating a larger canvas and drawing its top-left window zooms in without
 * blurring). Pixel buffers are reused between frames.
 */
private class TilePreviewRenderer(type: ParticleType, private val w: Int, private val h: Int) {
    private val config = ParticleEmitterConfig(type = type, seed = 11 + type.ordinal * 7)
    private val look = tileLook(type)
    private val simW = (w * look.zoom).roundToInt()
    private val simH = (h * look.zoom).roundToInt()
    private val pose = ParticleEmitterPose(x = w * 0.5f, y = h * look.emitterY, scale = 1f)
    private val pixels = IntArray(w * h)
    private val backdrop = IntArray(w * h).also { buf ->
        // A soft vertical gradient so smoke, snow and bubbles read against it as well as the glowing types.
        for (y in 0 until h) {
            val f = y / (h - 1f).coerceAtLeast(1f)
            val r = (14 + 14 * (1f - f)).toInt()
            val g = (12 + 12 * (1f - f)).toInt()
            val b = (10 + 11 * (1f - f)).toInt()
            val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            for (x in 0 until w) buf[y * w + x] = argb
        }
    }
    private val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)

    /** Moment shown by the still frame; the animation starts from it. */
    val stillMs: Long = look.stillMs

    /** Synchronized: a restarted animation can overlap the last frame of the previous one on the shared buffers. */
    @Synchronized
    fun render(timeMs: Long): ImageBitmap {
        paint(timeMs)
        image.setRGB(0, 0, w, h, pixels, 0, w)
        return image.toComposeImageBitmap()
    }

    private fun paint(timeMs: Long) {
        System.arraycopy(backdrop, 0, pixels, 0, pixels.size)
        runCatching {
            val frame = ParticleSystem.simulate(config, timeMs, 0L, simW, simH) { pose }
            ParticleRenderer.compositeInto(frame, pixels, w, h)
        }
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Colour
// -----------------------------------------------------------------------------------------------------------------

@Composable
private fun ParticleColorCard(controller: DesktopEditorController, cfg: ParticleEmitterConfig) {
    StudioSectionCard("Cor") {
        ParticleEmitterConfig.PALETTE.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                row.forEach { (main, highlight) ->
                    val isSel = cfg.colorArgb == main && cfg.secondaryColorArgb == highlight
                    ColorPairSwatch(
                        main = main,
                        highlight = highlight,
                        selected = isSel,
                        onClick = { controller.updateSelectedParticles { it.copy(colorArgb = main, secondaryColorArgb = highlight) } }
                    )
                }
            }
        }
    }
}

@Composable
private fun ColorPairSwatch(main: Long, highlight: Long, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .border(if (selected) 2.dp else 1.dp, if (selected) ZorinColors.Signal else ZorinColors.Border, CircleShape)
            .clickable(onClick = onClick)
            .padding(4.dp)
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f
            drawCircle(Color(main), radius = r)
            drawCircle(Color(highlight), radius = r * 0.42f, center = Offset(center.x + r * 0.22f, center.y - r * 0.22f))
        }
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Travar em mão/objeto
// -----------------------------------------------------------------------------------------------------------------

@Composable
private fun ParticleTrackingCard(
    controller: DesktopEditorController,
    state: ProjectState,
    item: OverlayItem,
    cfg: ParticleEmitterConfig
) {
    val job by controller.particleTrack.collectAsState()
    val queue by controller.particleTrackQueue.collectAsState()
    val pick by controller.particlePick.collectAsState()
    val hands by controller.particleHands.collectAsState()
    val tracking = cfg.tracking
    val jobHere = job.emitterId == item.id

    StudioSectionCard("Travar em mão ou objeto") {
        when {
            job.isTracking && jobHere -> {
                AiWorkingProgressCard(job.progress, job.stage, ZorinColors.TrackParticles) { controller.cancelParticleTracking() }
            }
            item.id in queue -> {
                Text(
                    "Na fila: o rastreamento começa quando o da outra partícula terminar.",
                    color = ZorinColors.TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                OutlinedButton(
                    onClick = { controller.dropQueuedParticleTrack(item.id) },
                    border = BorderStroke(1.dp, ZorinColors.Border),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(34.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Tirar da fila", color = ZorinColors.TextSecondary, fontSize = 11.sp)
                }
            }
            pick.active && pick.itemId == item.id -> {
                PickModeStatus(
                    resolving = pick.resolving,
                    missNote = pick.missNote,
                    searching = hands.searching,
                    handCount = hands.handCount,
                    message = hands.message,
                    queuedBehindTrack = job.isTracking && !jobHere,
                    mediaPlace = controller.particlePickMediaPlace()
                )
                OutlinedButton(
                    onClick = { controller.cancelParticleTargetPick() },
                    border = BorderStroke(1.dp, ZorinColors.Border),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(34.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Cancelar (Esc)", color = ZorinColors.TextSecondary, fontSize = 11.sp)
                }
            }
            tracking != null -> {
                val summary = controller.particleTrackSummary(tracking)
                TrackStatusChip(
                    isHand = tracking.mode == ParticleTrackMode.HAND,
                    title = summary.title,
                    detail = summary.detail,
                    enabled = tracking.isUsable()
                )
                if (!targetStillInProject(state, tracking.targetClipId, tracking.targetUri)) {
                    Text(
                        "O vídeo seguido não está mais no projeto: a partícula fica parada na posição dela.",
                        color = ZorinColors.AccentAmber,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
                SwitchRow(
                    title = "Acompanhar tamanho",
                    hint = "Cresce quando o objeto se aproxima da câmera.",
                    checked = tracking.followScale,
                    onCheckedChange = { controller.setSelectedParticleTrackingOptions(followScale = it) }
                )
                SwitchRow(
                    title = "Girar junto",
                    hint = "A direção das partículas gira com a mão ou o objeto.",
                    checked = tracking.followRotation,
                    onCheckedChange = { controller.setSelectedParticleTrackingOptions(followRotation = it) }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { controller.beginParticleTargetPick() },
                        border = BorderStroke(1.dp, ZorinColors.Border),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("Refazer rastreamento", color = ZorinColors.TextPrimary, fontSize = 11.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { controller.removeParticleTracking() },
                        border = BorderStroke(1.dp, ZorinColors.Border),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("Remover rastreamento", color = ZorinColors.AccentRed, fontSize = 11.sp, maxLines = 1)
                    }
                }
                Text(
                    "Arraste o ponto da partícula na prévia para afastá-la um pouco do ponto seguido.",
                    color = ZorinColors.TextMuted,
                    fontSize = 10.sp,
                    lineHeight = 13.sp
                )
            }
            else -> {
                Text(
                    "Clique em uma mão ou objeto ${controller.particlePickMediaPlace()}: a partícula acompanha o movimento enquanto aparece.",
                    color = ZorinColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                Button(
                    onClick = { controller.beginParticleTargetPick() },
                    colors = ButtonDefaults.buttonColors(containerColor = ZorinColors.TextPrimary),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Icon(Icons.Default.PanTool, null, tint = ZorinColors.OnSignal, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Clique na mão ou objeto", color = ZorinColors.OnSignal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (jobHere && !job.isTracking) {
            job.lastError?.let { Text(it, color = ZorinColors.AccentRed, fontSize = 11.sp, lineHeight = 15.sp) }
        }
    }
}

private fun targetStillInProject(state: ProjectState, clipId: String, uri: String?): Boolean =
    state.mainClips.any { it.id == clipId || (uri != null && it.uriString == uri) } ||
        state.overlayTracks.any { tr -> tr.items.any { it.id == clipId || (uri != null && it.uriString == uri) } }

@Composable
private fun PickModeStatus(
    resolving: Boolean,
    missNote: String?,
    searching: Boolean,
    handCount: Int,
    message: String?,
    queuedBehindTrack: Boolean = false,
    mediaPlace: String = "no vídeo"
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.BgElevated)
            .border(1.dp, ZorinColors.Signal.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.PanTool, null, tint = ZorinColors.Signal, modifier = Modifier.size(15.dp))
            Text(
                if (resolving) "Preparando o rastreamento…" else "Clique na mão ou no objeto $mediaPlace",
                color = ZorinColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        val line = when {
            missNote != null -> missNote
            searching -> "Procurando mãos neste quadro…"
            handCount == 1 -> "Mão detectada. Clique nela ou em um objeto."
            handCount > 1 -> "$handCount mãos detectadas. Clique na que a partícula vai seguir."
            message != null -> message
            else -> "Você pode mudar de quadro na linha do tempo antes de clicar."
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (searching && missNote == null) {
                CircularProgressIndicator(color = ZorinColors.Signal, strokeWidth = 2.dp, modifier = Modifier.size(12.dp))
            }
            Text(line, color = if (missNote != null) ZorinColors.AccentAmber else ZorinColors.TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
        if (queuedBehindTrack) {
            Text("$PICK_QUEUED_DETAIL.", color = ZorinColors.TextMuted, fontSize = 10.sp, lineHeight = 13.sp)
        }
    }
}

@Composable
private fun TrackStatusChip(isHand: Boolean, title: String, detail: String, enabled: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.TrackParticlesFill)
            .border(1.dp, ZorinColors.TrackParticles.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier.size(28.dp).clip(CircleShape).background(ZorinColors.TrackParticles.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (isHand) Icons.Default.PanTool else Icons.Default.TrackChanges,
                null,
                tint = ZorinColors.TrackParticles,
                modifier = Modifier.size(15.dp)
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = ZorinColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (enabled) detail else "Rastreamento desligado",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = ZorinColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            if (hint != null) Text(hint, color = ZorinColors.TextMuted, fontSize = 10.sp, lineHeight = 13.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = ZorinColors.OnSignal, checkedTrackColor = ZorinColors.Signal)
        )
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Luz artificial
// -----------------------------------------------------------------------------------------------------------------

@Composable
private fun ParticleLightCard(controller: DesktopEditorController, cfg: ParticleEmitterConfig) {
    val light = cfg.light
    StudioSectionCard("Luz artificial") {
        SwitchRow(
            title = "Iluminar a cena",
            hint = "A partícula ilumina a pessoa e o cenário em 3D (melhor com a Luz 3D analisada).",
            checked = light.enabled,
            onCheckedChange = { on -> controller.updateSelectedParticles { it.copy(light = it.light.copy(enabled = on)) } }
        )
        if (light.enabled) {
            StudioSliderRow(
                label = "Intensidade da luz",
                valueText = percent(light.intensity),
                value = light.intensity,
                range = 0f..2.5f,
                onValueChange = { v -> controller.updateSelectedParticles(coalesceKey = "light.intensity") { it.copy(light = it.light.copy(intensity = v)) } }
            )
            StudioSliderRow(
                label = "Alcance",
                valueText = percent(light.radius),
                value = light.radius,
                range = 0.1f..1.6f,
                onValueChange = { v -> controller.updateSelectedParticles(coalesceKey = "light.radius") { it.copy(light = it.light.copy(radius = v)) } }
            )
            StudioSliderRow(
                label = "Tremulação",
                valueText = percent(light.flicker),
                value = light.flicker,
                range = 0f..1f,
                onValueChange = { v -> controller.updateSelectedParticles(coalesceKey = "light.flicker") { it.copy(light = it.light.copy(flicker = v)) } }
            )
            CapsLabel("Cor da luz")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                StudioChip(
                    label = "Auto",
                    selected = light.colorArgb == null,
                    onClick = { controller.updateSelectedParticles { it.copy(light = it.light.copy(colorArgb = null)) } }
                )
                LightSwatches.forEach { col ->
                    val isSel = light.colorArgb == col
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(col))
                            .border(if (isSel) 2.dp else 1.dp, if (isSel) ZorinColors.Signal else ZorinColors.Border, CircleShape)
                            .clickable { controller.updateSelectedParticles { it.copy(light = it.light.copy(colorArgb = col)) } }
                    )
                }
            }
            if (light.colorArgb == null) {
                Text("Auto usa a cor da partícula.", color = ZorinColors.TextMuted, fontSize = 10.sp)
            }
        }
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Ajustes
// -----------------------------------------------------------------------------------------------------------------

@Composable
private fun ParticleTuningCard(controller: DesktopEditorController, item: OverlayItem, cfg: ParticleEmitterConfig) {
    fun set(key: String, fn: (ParticleEmitterConfig) -> ParticleEmitterConfig) =
        controller.updateSelectedParticles(coalesceKey = key, transform = fn)

    StudioSectionCard("Ajustes") {
        StudioSliderRow("Quantidade", percent(cfg.amount), cfg.amount, 0.1f..3f, { v -> set("amount") { it.copy(amount = v) } })
        StudioSliderRow(particleSizeLabel(cfg), percent(cfg.size), cfg.size, 0.2f..3f, { v -> set("size") { it.copy(size = v) } })
        StudioSliderRow("Brilho", percent(cfg.intensity), cfg.intensity, 0f..2f, { v -> set("intensity") { it.copy(intensity = v) } })
        StudioSliderRow("Velocidade", percent(cfg.speed), cfg.speed, 0.1f..3f, { v -> set("speed") { it.copy(speed = v) } })
        DirectionSliderRow(cfg.directionDeg) { v -> set("direction") { it.copy(directionDeg = v) } }
        StudioSliderRow("Abertura", "${cfg.spreadDeg.roundToInt()}°", cfg.spreadDeg, 0f..360f, { v -> set("spread") { it.copy(spreadDeg = v) } })
        StudioSliderRow("Gravidade", percent(cfg.gravity), cfg.gravity, 0f..3f, { v -> set("gravity") { it.copy(gravity = v) } })
        StudioSliderRow("Turbulência", percent(cfg.turbulence), cfg.turbulence, 0f..3f, { v -> set("turbulence") { it.copy(turbulence = v) } })
        StudioSliderRow("Vida", percent(cfg.lifetime), cfg.lifetime, 0.2f..3f, { v -> set("lifetime") { it.copy(lifetime = v) } })
        StudioSliderRow("Área", percent(cfg.emitterRadius), cfg.emitterRadius, 0f..1f, { v -> set("area") { it.copy(emitterRadius = v) } })
        val durationMs = (item.trimEndMs - item.trimStartMs).coerceAtLeast(0L)
        StudioSliderRow(
            label = "Duração",
            valueText = formatLayerLength(durationMs),
            value = durationToSlider(durationMs),
            range = 0f..1f,
            onValueChange = { controller.setSelectedParticleDurationMs(sliderToDuration(it)) }
        )
        SwitchRow(
            title = "Começar cheio",
            hint = "As partículas já aparecem espalhadas no primeiro quadro.",
            checked = cfg.prewarm,
            onCheckedChange = { on -> controller.updateSelectedParticles { it.copy(prewarm = on) } }
        )
        OutlinedButton(
            onClick = { controller.updateSelectedParticles { it.withType(it.type) } },
            border = BorderStroke(1.dp, ZorinColors.Border),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().height(32.dp),
            contentPadding = PaddingValues(0.dp)
        ) {
            Icon(Icons.Default.RestartAlt, null, tint = ZorinColors.TextSecondary, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            Text("Voltar ao padrão de ${cfg.type.label.lowercase(PtBr)}", color = ZorinColors.TextSecondary, fontSize = 11.sp)
        }
    }
}

/** "Direção": a slider from -180° to 180° with a small dial showing where the particles go (0° = right, 90° = down). */
@Composable
private fun DirectionSliderRow(directionDeg: Float, onChange: (Float) -> Unit) {
    val deg = ((directionDeg + 540f) % 360f) - 180f
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CapsLabel("Direção", modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Canvas(Modifier.size(16.dp)) {
                    val r = size.minDimension / 2f
                    drawCircle(ZorinColors.Border, radius = r - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
                    val a = Math.toRadians(deg.toDouble())
                    val tip = Offset(center.x + cos(a).toFloat() * (r - 2.dp.toPx()), center.y + sin(a).toFloat() * (r - 2.dp.toPx()))
                    drawLine(ZorinColors.Signal, center, tip, strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(ZorinColors.Signal, radius = 1.6.dp.toPx(), center = tip)
                }
                Text("${deg.roundToInt()}°", color = ZorinColors.TextPrimary, fontSize = 12.sp, fontFamily = TimecodeFamily)
            }
        }
        Slider(
            value = deg,
            onValueChange = onChange,
            valueRange = -180f..180f,
            colors = SliderDefaults.colors(
                thumbColor = ZorinColors.TextPrimary,
                activeTrackColor = ZorinColors.TextPrimary,
                inactiveTrackColor = ZorinColors.BgElevated
            ),
            modifier = Modifier.height(30.dp)
        )
    }
}

// -----------------------------------------------------------------------------------------------------------------
// Layers
// -----------------------------------------------------------------------------------------------------------------

@Composable
private fun ParticleLayersCard(controller: DesktopEditorController, state: ProjectState) {
    val layers = controller.particleEmitters(state)
    val selectedId = (state.selection as? SelectionTarget.OverlayItemTarget)?.itemId
    if (layers.isEmpty()) {
        StudioSectionCard("Camadas de partículas") {
            Text(
                "Nenhuma partícula no projeto ainda. Escolha um tipo acima ou use o botão Partículas da linha do tempo.",
                color = ZorinColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
        return
    }
    StudioSectionCard("Camadas de partículas (${layers.size})") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            layers.forEach { (track, item) ->
                ParticleLayerRow(controller, state, track, item, selected = item.id == selectedId)
            }
        }
    }
}

@Composable
private fun ParticleLayerRow(
    controller: DesktopEditorController,
    state: ProjectState,
    track: OverlayTrack,
    item: OverlayItem,
    selected: Boolean
) {
    val cfg = item.particles ?: ParticleEmitterConfig()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) ZorinColors.Signal.copy(alpha = 0.16f) else Color.Transparent)
            .clickable { controller.selectParticleEmitter(item.id, revealAtPlayhead = true) }
            .padding(start = 8.dp, end = 2.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(Color(cfg.colorArgb)).border(1.dp, ZorinColors.Border, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(
                item.displayName,
                color = if (selected) ZorinColors.Signal else ZorinColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val extras = buildList {
                add(track.name)
                if (cfg.isTracked()) add(if (cfg.tracking?.mode == ParticleTrackMode.HAND) "na mão" else "no objeto")
                if (cfg.light.enabled) add("com luz")
            }.joinToString(" · ")
            Text(
                "${formatShortDuration(item.startMs)}–${formatShortDuration(state.effectiveEndMs(item))} · $extras",
                color = ZorinColors.TextMuted,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = { controller.deleteOverlayItem(track.id, item.id) }, modifier = Modifier.size(26.dp)) {
            Icon(Icons.Default.DeleteOutline, "Excluir partícula", tint = ZorinColors.TextMuted, modifier = Modifier.size(15.dp))
        }
    }
}
