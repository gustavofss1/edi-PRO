package com.edipro.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.edipro.desktop.ai.DetectedHand
import com.edipro.desktop.ai.ParticleTrackModeHint
import com.edipro.desktop.ai.ParticleTrackRequest
import com.edipro.desktop.media.RenderedLayerPlacement
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.ParticleCanvasHand
import com.edipro.desktop.state.ParticleEmitterHandle
import com.edipro.desktop.state.ParticleHandDetectUiState
import com.edipro.desktop.state.ParticlePickUiState
import com.edipro.desktop.state.ParticleTrackingService
import com.edipro.desktop.ui.ParticleEmitterOverlay
import com.edipro.desktop.ui.ParticlePickOverlay
import com.edipro.desktop.ui.PickHintTone
import com.edipro.desktop.ui.PickPointer
import com.edipro.desktop.ui.PickTarget
import com.edipro.desktop.ui.PreviewFrameGeometry
import com.edipro.desktop.ui.RelightBulbOverlay
import com.edipro.desktop.ui.frameRectOnStage
import com.edipro.desktop.ui.pickHint
import com.edipro.desktop.ui.pickTargetAt
import com.edipro.desktop.ui.deletePillCorner
import com.edipro.desktop.ui.pillBesideFrame
import com.edipro.desktop.ui.pillFitsOutsideFrame
import com.edipro.desktop.ui.pillPlacement
import com.edipro.desktop.ui.roomBesideFrame
import com.edipro.desktop.ui.trackingPillStage
import com.edipro.desktop.ui.placementsForFrame
import com.edipro.desktop.ui.quietEmitterHandle
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.math.hypot

/**
 * The preview's interactive layers, driven with real pointer events through a Compose scene: emitter drag, Luz 3D
 * bulb drag and the pick click. Each gesture changes the project on every move (so the layers recompose mid-gesture),
 * which is exactly what used to stop drags halfway.
 */
class DesktopPreviewInteractionTest {

    private class FakeTracking : ParticleTrackingService {
        @Volatile var hands: List<DetectedHand> = emptyList()
        val gate = CompletableDeferred<Unit>()
        val requests = CopyOnWriteArrayList<ParticleTrackRequest>()

        override suspend fun track(req: ParticleTrackRequest, onProgress: (Float, String) -> Unit): Result<ParticleTrackData> {
            requests += req
            gate.await()
            return Result.failure(IllegalStateException("não usado"))
        }

        override suspend fun detectHands(sourceFilePath: String, isVideo: Boolean, sourceMs: Long): Result<List<DetectedHand>> =
            Result.success(hands)
    }

    // View 800×450 showing a 640×360 canvas: 1,25 view px per canvas px.
    private val viewW = 800
    private val viewH = 450
    private val canvasW = 640
    private val canvasH = 360
    private val geometry = PreviewFrameGeometry(viewW.toFloat(), viewH.toFloat(), canvasW, canvasH)

    private fun waitUntil(what: String, timeoutMs: Long = 15_000L, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Tempo esgotado esperando: $what")
            Thread.sleep(20L)
        }
    }

    private fun withController(
        fake: FakeTracking = FakeTracking(),
        imageW: Int = 320,
        imageH: Int = 180,
        fit: Boolean = false,
        body: (DesktopEditorController, MainClip) -> Unit
    ) {
        val dir = createTempDirectory("edipro-preview-test").toFile()
        val repo = DesktopProjectRepository(projectsDir = File(dir, "projects"))
        val controller = DesktopEditorController(repository = repo, particleTracking = fake)
        try {
            val png = File(dir, "quadro.png")
            val img = BufferedImage(imageW, imageH, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.color = Color(40, 60, 90)
            g.fillRect(0, 0, imageW, imageH)
            g.dispose()
            ImageIO.write(img, "png", png)
            val clip = MainClip(
                uriString = png.absolutePath,
                displayName = "Quadro",
                kind = MediaKind.IMAGE,
                sourceDurationMs = 6_000L,
                trimStartMs = 0L,
                trimEndMs = 6_000L
            )
            val st = ProjectState(
                projectName = "Prévia",
                aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
                mainClips = listOf(clip),
                canvasBackground = if (fit) CanvasBackgroundConfig(fitMode = MainClipFitMode.FIT) else CanvasBackgroundConfig()
            )
            repo.saveProject(st)
            controller.openProject(st.projectId)
            waitUntil("projeto aberto") { controller.projectState.value.projectId == st.projectId }
            body(controller, clip)
        } finally {
            controller.shutdown()
            dir.deleteRecursively()
        }
    }

    private var clock = 0L

    private fun ImageComposeScene.frame() {
        Snapshot.sendApplyNotifications()
        clock += 16_000_000L
        render(clock)
    }

    private fun ImageComposeScene.press(p: Offset) {
        sendPointerEvent(PointerEventType.Press, p, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        frame()
    }

    private fun ImageComposeScene.moveTo(p: Offset, pressed: Boolean) {
        sendPointerEvent(PointerEventType.Move, p, buttons = PointerButtons(isPrimaryPressed = pressed))
        frame()
    }

    private fun ImageComposeScene.release(p: Offset) {
        sendPointerEvent(PointerEventType.Release, p, buttons = PointerButtons(), button = PointerButton.Primary)
        frame()
    }

    private fun DesktopEditorController.particleItems(): List<OverlayItem> =
        projectState.value.overlayTracks.flatMap { it.items }.filter { it.type == OverlayType.PARTICLES }

    /** A right hand in raw source uv (MediaPipe order), fingers up, a bit right of the frame centre. */
    private fun syntheticHand(): DetectedHand {
        val pts = listOf(
            0.50f to 0.75f,
            0.45f to 0.70f, 0.41f to 0.65f, 0.38f to 0.61f, 0.35f to 0.57f,
            0.46f to 0.55f, 0.455f to 0.48f, 0.45f to 0.44f, 0.445f to 0.40f,
            0.50f to 0.54f, 0.50f to 0.46f, 0.50f to 0.42f, 0.50f to 0.38f,
            0.54f to 0.55f, 0.545f to 0.48f, 0.55f to 0.44f, 0.555f to 0.41f,
            0.58f to 0.57f, 0.59f to 0.52f, 0.595f to 0.49f, 0.60f to 0.46f
        )
        val lm = FloatArray(42)
        pts.forEachIndexed { i, (u, v) ->
            lm[2 * i] = u
            lm[2 * i + 1] = v
        }
        return DetectedHand(score = 0.93f, landmarksUv = lm, isRight = true)
    }

    private fun canvasHand(): ParticleCanvasHand {
        val uv = syntheticHand().landmarksUv
        val px = FloatArray(uv.size) { i -> if (i % 2 == 0) uv[i] * canvasW else uv[i] * canvasH }
        val f = HandTrackMath.handFrame(px)
        return ParticleCanvasHand("c", false, 0.9f, true, px, f.centerX, f.centerY, f.size)
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `geometria do quadro leva do ponteiro ao canvas e de volta, com a faixa centralizada`() {
        // 1000×600 showing 640×360: fit by width (1,5625), 562,5 px tall, centred like Compose (rounded offset).
        val g = PreviewFrameGeometry(1000f, 600f, 640, 360)
        assertEquals(1.5625f, g.scale, 1e-6f)
        assertEquals(0f, g.left, 0f)
        assertEquals(19f, g.top, 0f)
        val v = g.toView(320f, 180f)
        assertEquals(500f, v.x, 1e-3f)
        assertEquals(19f + 180f * 1.5625f, v.y, 1e-3f)
        val back = g.toCanvas(v)
        assertEquals(320f, back.x, 1e-3f)
        assertEquals(180f, back.y, 1e-3f)
        // Outside the picture the pick position is clamped to the frame.
        val n = g.toNormalized(Offset(-50f, 5f))
        assertEquals(0f, n.x, 0f)
        assertEquals(0f, n.y, 0f)
        assertEquals(1f, g.toNormalized(Offset(2000f, 900f)).x, 0f)
        assertFalse(PreviewFrameGeometry(1f, 1f, 640, 360).isUsable)
    }

    @Test
    fun `posições do compositor só valem para o canvas em que foram medidas`() {
        val clip = MainClip(uriString = "/tmp/x.png", displayName = "x", kind = MediaKind.IMAGE, sourceDurationMs = 1_000L, trimStartMs = 0L, trimEndMs = 1_000L)
        val st = ProjectState(projectName = "p", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(clip))
        fun layer(w: Int, h: Int) = RenderedLayerPlacement(
            clip.id, false, clip.uriString, 320, 180,
            ParticleTrackResolver.mainClipPlacement(st, clip, 0L, 0L, 320, 180, w, h, pixelSnap = true)!!
        )
        val same = listOf(layer(640, 360))
        assertEquals(same, placementsForFrame(same, 640, 360))
        assertTrue(placementsForFrame(listOf(layer(640, 360), layer(1280, 720)), 640, 360).isEmpty())
        assertTrue(placementsForFrame(emptyList(), 640, 360).isEmpty())
    }

    @Test
    fun `frase do modo de escolha acompanha a busca, as mãos achadas e os avisos`() {
        val pick = ParticlePickUiState(active = true, trackId = "t", itemId = "p")
        fun layer(vararg hands: DetectedHand) =
            ParticleHandDetectUiState(layers = listOf(com.edipro.desktop.state.ParticleLayerHands("c", false, "u", 0L, hands.toList())))
        val oneHand = layer(syntheticHand())
        assertEquals("Procurando mãos neste quadro…", pickHint(pick, ParticleHandDetectUiState(searching = true)).text)
        assertEquals(PickHintTone.BUSY, pickHint(pick.copy(resolving = true), oneHand).tone)
        val found = pickHint(pick, oneHand)
        assertEquals("Mão detectada", found.text)
        assertEquals("Clique nela ou em um objeto", found.detail)
        assertEquals("2 mãos detectadas", pickHint(pick, layer(syntheticHand(), syntheticHand())).text)
        // A message of the search becomes a bold first sentence over a quiet rest.
        val none = pickHint(pick, ParticleHandDetectUiState(message = "Não achei a mão sozinho. Clique na ponta do dedo ou no objeto."))
        assertEquals("Não achei a mão sozinho", none.text)
        assertEquals("Clique na ponta do dedo ou no objeto", none.detail)
        val miss = pickHint(pick.copy(missNote = "Aqui não há vídeo nem foto para seguir. Clique sobre a pessoa ou o objeto."), oneHand)
        assertEquals(PickHintTone.WARNING, miss.tone)
        assertEquals("Aqui não há vídeo nem foto para seguir", miss.text)
        assertEquals("Clique sobre a pessoa ou o objeto", miss.detail)
        assertNull(pickHint(pick, ParticleHandDetectUiState(message = "Sem mãos.")).detail)
    }

    /** E2E-8: a 9:16 frame as tall as the stage, with room beside it: the pills go beside it, not on the picture. */
    @Test
    fun `pílula vai ao lado do quadro em pé quando o palco tem espaço dos lados`() {
        val stage = Rect(0f, 0f, 1300f, 700f)
        val margin = 8f
        val zoomControl = Rect(4f, 4f, 150f, 44f)
        val tall = Rect(453f, 0f, 847f, 700f)
        assertFalse(pillFitsOutsideFrame(tall, stage, 44f, preferBottom = false, margin = margin))
        assertFalse(pillFitsOutsideFrame(tall, stage, 40f, preferBottom = true, margin = margin))
        assertEquals(1300f - 847f - 16f, roomBesideFrame(tall, stage, margin), 0.01f)
        val beside = assertNotNullPlacement(pillBesideFrame(tall, stage, 320f, 52f, margin, zoomControl))
        assertEquals(tall.right + margin, beside.x, 0.01f)
        assertEquals(tall.top + margin, beside.y, 0.01f)
        assertFalse("sobre o quadro", Rect(beside, Size(320f, 52f)).overlaps(tall))
        // No room on the right (frame pushed right): the left side, below the zoom control when they would meet.
        val right = Rect(850f, 0f, 1244f, 700f)
        val left = assertNotNullPlacement(pillBesideFrame(right, stage, 320f, 52f, margin, zoomControl))
        assertEquals(right.left - margin - 320f, left.x, 0.01f)
        assertFalse(Rect(left, Size(320f, 52f)).overlaps(zoomControl))
        // A 16:9 frame with room above keeps the margin above it; a stage with no room on the sides has no side spot.
        assertTrue(pillFitsOutsideFrame(Rect(50f, 130f, 950f, 570f), Rect(0f, 0f, 1000f, 700f), 44f, false, margin))
        assertNull(pillBesideFrame(Rect(303f, 0f, 697f, 700f), Rect(0f, 0f, 1000f, 700f), 320f, 52f, margin, zoomControl))
    }

    /** E2E-7 (nit): the tracking pill shows the percentage, so the worker's frame count leaves its label. */
    @Test
    fun `pílula do rastreamento não repete a contagem de quadros`() {
        assertEquals("Rastreando a mão", trackingPillStage("Rastreando a mão 41/125"))
        assertEquals("Lendo o vídeo…", trackingPillStage("Lendo o vídeo… 12/125"))
        assertEquals("Suavizando o trajeto…", trackingPillStage("Suavizando o trajeto…"))
        assertEquals("Rastreando…", trackingPillStage(""))
    }

    /** E2E-3: the delete pill no longer sits on a fire held up high on the right: it takes the corner away from it. */
    @Test
    fun `pílula de excluir vai para o canto longe da partícula`() {
        assertEquals(Alignment.TopEnd, deletePillCorner(null))
        assertEquals(Alignment.BottomStart, deletePillCorner(Offset(0.7f, 0.15f)))
        assertEquals(Alignment.BottomEnd, deletePillCorner(Offset(0.3f, 0.15f)))
        assertEquals(Alignment.TopStart, deletePillCorner(Offset(0.8f, 0.6f)))
        assertEquals(Alignment.TopEnd, deletePillCorner(Offset(0.2f, 0.7f)))
    }

    /** E2E-3: a tracked emitter on its target gets the light handle, so the fire on the fingertip stays visible. */
    @Test
    fun `alça leve na partícula presa ao alvo`() {
        val h = ParticleEmitterHandle(
            trackId = "t", itemId = "p", type = ParticleType.FIRE, colorArgb = 0xFFFF8800, x = 10f, y = 10f, scale = 1f,
            rotationDeg = 0f, areaRadiusPx = 4f, tracked = true, onTarget = true, selected = true
        )
        assertTrue(quietEmitterHandle(h, hovered = false, dimmed = false, progress = null))
        // Full handle while it is hovered or dragged, during a track, off its target, or when it is not tracked.
        assertFalse(quietEmitterHandle(h, hovered = true, dimmed = false, progress = null))
        assertFalse(quietEmitterHandle(h, hovered = false, dimmed = true, progress = null))
        assertFalse(quietEmitterHandle(h, hovered = false, dimmed = false, progress = 0.4f))
        assertFalse(quietEmitterHandle(h.copy(onTarget = false), hovered = false, dimmed = false, progress = null))
        assertFalse(quietEmitterHandle(h.copy(tracked = false, onTarget = false), hovered = false, dimmed = false, progress = null))
    }

    private fun assertNotNullPlacement(o: Offset?): Offset {
        assertNotNull(o)
        return o!!
    }

    @Test
    fun `pílula fica na margem do palco quando cabe, senão na borda do quadro que cobre menos as mãos`() {
        val stage = Rect(0f, 0f, 1000f, 700f)
        val margin = 8f
        val clearance = 20f
        val zoomControl = Rect(4f, 4f, 150f, 44f)
        // 16:9 frame with room above and below: the pick hint goes above the frame, the progress below it.
        val wide = Rect(50f, 130f, 950f, 570f)
        val above = pillPlacement(wide, stage, 400f, 44f, preferBottom = false, avoid = zoomControl, keepClear = emptyList(), margin = margin, clearance = clearance)
        assertEquals(wide.center.x - 200f, above.x, 0.01f)
        assertTrue("acima do quadro: $above", above.y + 44f <= wide.top)
        val below = pillPlacement(wide, stage, 300f, 40f, preferBottom = true, avoid = zoomControl, keepClear = emptyList(), margin = margin, clearance = clearance)
        assertTrue("abaixo do quadro: $below", below.y >= wide.bottom)

        // 9:16 frame as tall as the stage: on the frame, at the top unless the hands are up there.
        val tall = Rect(303f, 0f, 697f, 700f)
        val handsUp = List(10) { Offset(500f, 60f) }
        val handsDown = List(10) { Offset(500f, 640f) }
        val pillW = 460f // wider than the frame: centred on it
        val topPick = pillPlacement(tall, stage, pillW, 44f, false, zoomControl, handsDown, margin, clearance)
        assertEquals(tall.center.x - pillW / 2f, topPick.x, 0.01f)
        assertEquals(tall.top + margin, topPick.y, 0.01f)
        val bottomPick = pillPlacement(tall, stage, pillW, 44f, false, zoomControl, handsUp, margin, clearance)
        assertEquals(tall.bottom - margin - 44f, bottomPick.y, 0.01f)
        // A tie keeps the top; the progress always takes the bottom.
        assertEquals(tall.top + margin, pillPlacement(tall, stage, pillW, 44f, false, zoomControl, handsUp + handsDown, margin, clearance).y, 0.01f)
        assertEquals(tall.bottom - margin - 40f, pillPlacement(tall, stage, 300f, 40f, true, zoomControl, handsDown, margin, clearance).y, 0.01f)

        // Zoomed in (frame larger than the stage) on a narrow stage: the pill slides right of the zoom control.
        val narrow = Rect(0f, 0f, 520f, 700f)
        val zoomed = Rect(-400f, -300f, 900f, 1000f)
        val slid = pillPlacement(zoomed, narrow, 330f, 44f, false, zoomControl, emptyList(), margin, clearance)
        assertFalse("sobre o controle de zoom: $slid", Rect(slid, Size(330f, 44f)).overlaps(zoomControl))
        assertTrue(slid.x + 330f <= narrow.right - margin + 0.01f)
    }

    @Test
    fun `ponteiro sobre a mão mira ponta do dedo, palma, ponto da mão ou objeto`() = withController { c, _ ->
        val hand = canvasHand()
        val hands = listOf(hand)
        val tip = pickTargetAt(c, hand.landmarksPx[16] + 1f, hand.landmarksPx[17] - 1f, hands)
        assertTrue("ponta do indicador: $tip", tip is PickTarget.Anchor && tip.hover.anchor == ParticleAnchor.INDEX_TIP)
        val palm = pickTargetAt(c, hand.palmX, hand.palmY, hands)
        assertTrue("palma: $palm", palm is PickTarget.Anchor && palm.hover.anchor == ParticleAnchor.PALM_CENTER)
        val spot = pickTargetAt(c, hand.palmX + 0.42f * hand.sizePx, hand.palmY + 0.2f * hand.sizePx, hands)
        assertTrue("ponto da mão: $spot", spot is PickTarget.HandSpot)
        val obj = pickTargetAt(c, 20f, 20f, hands)
        assertTrue("objeto: $obj", obj is PickTarget.ObjectSpot)
    }

    @Test
    fun `arrastar o emissor segue o ponteiro até soltar e vira um só passo de desfazer`() = withController { c, _ ->
        c.addParticleOverlay(ParticleType.FIRE)
        val id = c.particleItems().single().id
        val scene = ImageComposeScene(viewW, viewH, Density(1f)) {
            val st by c.projectState.collectAsState()
            val job by c.particleTrack.collectAsState()
            Box(Modifier.fillMaxSize()) {
                ParticleEmitterOverlay(c, st, geometry, zoom = 1f, job = job, interactive = true)
            }
        }
        try {
            scene.frame()
            val start = c.particleEmitterHandles(canvasW, canvasH).single { it.itemId == id }
            val grab = Offset(4f, -3f) // pressed a little off the centre: the handle must not jump to the pointer
            val down = geometry.toView(start.x, start.y) + grab
            scene.press(down)
            val travel = Offset(180f, -90f)
            val steps = 12
            for (i in 1..steps) {
                val p = down + travel * (i.toFloat() / steps)
                scene.moveTo(p, pressed = true)
                val h = c.particleEmitterHandles(canvasW, canvasH).single { it.itemId == id }
                val want = geometry.toCanvas(p - grab)
                assertTrue(
                    "passo $i: emissor em (${h.x}, ${h.y}), ponteiro em (${want.x}, ${want.y})",
                    hypot(h.x - want.x, h.y - want.y) <= 1.5f
                )
            }
            scene.release(down + travel)
            val end = c.particleEmitterHandles(canvasW, canvasH).single { it.itemId == id }
            assertTrue(hypot(end.x - start.x, end.y - start.y) > 100f)
            // After the release, moving the pointer does not drag any more.
            scene.moveTo(down + travel + Offset(60f, 60f), pressed = false)
            val still = c.particleEmitterHandles(canvasW, canvasH).single { it.itemId == id }
            assertEquals(end.x, still.x, 0.01f)
            assertEquals(end.y, still.y, 0.01f)
            // The whole drag is one undo step.
            c.undo()
            val undone = c.particleEmitterHandles(canvasW, canvasH).single { it.itemId == id }
            assertEquals(start.x, undone.x, 1f)
            assertEquals(start.y, undone.y, 1f)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `clique fora dos emissores não é tomado pela camada de alças`() = withController { c, _ ->
        c.addParticleOverlay(ParticleType.SNOW)
        val id = c.particleItems().single().id
        var parentSawPress = false
        val scene = ImageComposeScene(viewW, viewH, Density(1f)) {
            val st by c.projectState.collectAsState()
            val job by c.particleTrack.collectAsState()
            Box(Modifier.fillMaxSize().pressProbe { parentSawPress = true }) {
                ParticleEmitterOverlay(c, st, geometry, zoom = 1f, job = job, interactive = true)
            }
        }
        try {
            scene.frame()
            val h = c.particleEmitterHandles(canvasW, canvasH).single { it.itemId == id }
            val far = geometry.toView(h.x, h.y) + Offset(150f, 120f)
            scene.press(far)
            scene.release(far)
            assertTrue("o quadro recebe o clique (mover a camada, arrastar o zoom)", parentSawPress)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `lâmpada da Luz 3D fica sob o ponteiro durante todo o arraste`() = withController { c, clip ->
        c.setSelection(SelectionTarget.MainClipTarget(clip.id))
        c.addRelightLight()
        val lightId = c.relightState.value.selectedLightId!!
        val light = c.resolveActiveRelightData()!!.lights.single { it.id == lightId }
        val scene = ImageComposeScene(viewW, viewH, Density(1f)) {
            val st by c.projectState.collectAsState()
            val sizes by c.mediaFrameSizes.collectAsState()
            val relight = c.resolveActiveRelightData(st)
            RelightBulbOverlay(
                controller = c,
                state = st,
                lights = relight?.lights ?: emptyList(),
                localMs = c.resolveActiveVisualLocalMs(st),
                selectedId = light.id,
                geometry = geometry,
                placements = emptyList(),
                frameSizes = sizes,
                zoom = 1f
            )
        }
        fun bulbCanvas(): Offset {
            val l = c.resolveActiveRelightData()!!.lights.single { it.id == lightId }
            val (x, y) = c.relightLightCanvasPx(l.x, l.y, canvasW, canvasH)!!
            return Offset(x, y)
        }
        try {
            scene.frame()
            val start = bulbCanvas()
            val grab = Offset(-5f, 6f)
            val down = geometry.toView(start.x, start.y) + grab
            scene.press(down)
            val travel = Offset(-220f, 110f)
            val steps = 10
            for (i in 1..steps) {
                val p = down + travel * (i.toFloat() / steps)
                scene.moveTo(p, pressed = true)
                val b = bulbCanvas()
                val want = geometry.toCanvas(p - grab)
                assertTrue("passo $i: lâmpada em $b, ponteiro em $want", hypot(b.x - want.x, b.y - want.y) <= 1.5f)
            }
            scene.release(down + travel)
            c.undo()
            val undone = bulbCanvas()
            assertEquals(start.x, undone.x, 0.5f)
            assertEquals(start.y, undone.y, 0.5f)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `arrastar longe das lâmpadas traz a mais próxima até o ponteiro`() = withController { c, clip ->
        c.setSelection(SelectionTarget.MainClipTarget(clip.id))
        c.addRelightLight()
        val scene = ImageComposeScene(viewW, viewH, Density(1f)) {
            val st by c.projectState.collectAsState()
            val sizes by c.mediaFrameSizes.collectAsState()
            val relight = c.resolveActiveRelightData(st)
            RelightBulbOverlay(
                controller = c,
                state = st,
                lights = relight?.lights ?: emptyList(),
                localMs = c.resolveActiveVisualLocalMs(st),
                selectedId = null,
                geometry = geometry,
                placements = emptyList(),
                frameSizes = sizes,
                zoom = 1f
            )
        }
        fun bulbsCanvas(): Map<String, Offset> = c.resolveActiveRelightData()!!.lights.filter { it.enabled }.associate { l ->
            val (x, y) = c.relightLightCanvasPx(l.x, l.y, canvasW, canvasH)!!
            l.id to Offset(x, y)
        }
        try {
            scene.frame()
            val before = bulbsCanvas()
            assertTrue(before.isNotEmpty())
            // A spot well away from every bulb (more than the 26 px grab radius).
            val down = listOf(Offset(60f, 60f), Offset(740f, 60f), Offset(60f, 390f), Offset(740f, 390f))
                .maxBy { p -> before.values.minOf { (geometry.toView(it.x, it.y) - p).getDistance() } }
            val nearestId = before.minBy { (geometry.toView(it.value.x, it.value.y) - down).getDistance() }.key
            scene.press(down)
            scene.moveTo(down + Offset(2f, 1f), pressed = true) // inside the slop: nothing moves yet
            assertEquals(before, bulbsCanvas())
            val end = down + Offset(40f, -30f)
            scene.moveTo(down + Offset(20f, -15f), pressed = true)
            scene.moveTo(end, pressed = true)
            scene.release(end)
            val after = bulbsCanvas()
            val want = geometry.toCanvas(end)
            val moved = after.getValue(nearestId)
            assertTrue("lâmpada em $moved, ponteiro em $want", (moved - want).getDistance() <= 1.5f)
            assertEquals(nearestId, c.relightState.value.selectedLightId)
            before.keys.filter { it != nearestId }.forEach { assertEquals(before.getValue(it), after.getValue(it)) }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `no modo de escolha, arrastar não escolhe e clicar na ponta do indicador pede rastreamento de mão`() {
        val fake = FakeTracking().apply { hands = listOf(syntheticHand()) }
        withController(fake) { c, _ ->
            c.addParticleOverlay(ParticleType.FIRE)
            val id = c.particleItems().single().id
            c.beginParticleTargetPick()
            waitUntil("mão encontrada") { c.particleHands.value.handCount == 1 }
            val pointer = PickPointer()
            val scene = ImageComposeScene(viewW, viewH, Density(1f)) {
                val st by c.projectState.collectAsState()
                val pick by c.particlePick.collectAsState()
                val handsUi by c.particleHands.collectAsState()
                val hands = remember(handsUi, st) { c.particleHandsOnCanvas(canvasW, canvasH, emptyList(), st) }
                if (pick.active) {
                    ParticlePickOverlay(
                        controller = c,
                        pick = pick,
                        handsUi = handsUi,
                        hands = hands,
                        emitter = null,
                        geometry = geometry,
                        placements = emptyList(),
                        zoom = 1f,
                        pointer = pointer
                    )
                }
            }
            try {
                scene.frame()
                val hand = c.particleHandsOnCanvas(canvasW, canvasH).single()
                val tipView = geometry.toView(hand.landmarksPx[16], hand.landmarksPx[17])
                scene.moveTo(tipView, pressed = false)
                assertNotNull("o ponteiro fica registrado para a mira e a frase", pointer.hover)

                // A drag is not a click.
                scene.press(tipView)
                scene.moveTo(tipView + Offset(30f, 20f), pressed = true)
                scene.moveTo(tipView + Offset(60f, 40f), pressed = true)
                scene.release(tipView + Offset(60f, 40f))
                Thread.sleep(150L)
                assertTrue(c.particlePick.value.active)
                assertFalse(c.particlePick.value.resolving)
                assertTrue(fake.requests.isEmpty())

                // A click on the index tip: hand tracking of that emitter.
                scene.moveTo(tipView, pressed = false)
                scene.press(tipView)
                scene.release(tipView)
                waitUntil("rastreamento pedido") { fake.requests.isNotEmpty() }
                val req = fake.requests.single()
                assertEquals(ParticleTrackModeHint.HAND, req.modeHint)
                assertFalse(c.particlePick.value.active)
                assertEquals(id, c.particleTrack.value.emitterId)
                assertNull(c.particlePick.value.itemId)
            } finally {
                fake.gate.complete(Unit)
                scene.close()
            }
        }
    }

    @Test
    fun `mãos seguem as posições do compositor quando ele as publica`() {
        val fake = FakeTracking().apply { hands = listOf(syntheticHand()) }
        withController(fake) { c, clip ->
            c.addParticleOverlay(ParticleType.FIRE)
            c.beginParticleTargetPick()
            waitUntil("mão encontrada") { c.particleHands.value.handCount == 1 }
            val st = c.projectState.value
            // The compositor drew the clip smaller and off centre (say, mid keyframe): its snapshot wins.
            val drawn = movedClipSnapshot(st, clip, canvasW, canvasH)
            val uv = syntheticHand().landmarksUv
            val viaSnapshot = c.particleHandsOnCanvas(canvasW, canvasH, listOf(drawn), st).single()
            val viaMaths = c.particleHandsOnCanvas(canvasW, canvasH, emptyList(), st).single()
            for (i in 0 until HandTrackMath.LANDMARK_COUNT) {
                val (x, y) = drawn.placement.canvasPxOfSourceUv(uv[2 * i].toDouble(), uv[2 * i + 1].toDouble())
                assertEquals(x.toFloat(), viaSnapshot.landmarksPx[2 * i], 0.01f)
                assertEquals(y.toFloat(), viaSnapshot.landmarksPx[2 * i + 1], 0.01f)
            }
            assertTrue(
                "sem posições publicadas, as contas do projeto",
                hypot(viaMaths.palmX - viaSnapshot.palmX, viaMaths.palmY - viaSnapshot.palmY) > 20f
            )
            // A snapshot measured on a canvas twice as big is scaled to the one on screen.
            val big = movedClipSnapshot(st, clip, canvasW * 2, canvasH * 2)
            val scaled = c.particleHandsOnCanvas(canvasW, canvasH, listOf(big), st).single()
            assertEquals(viaSnapshot.landmarksPx[16], scaled.landmarksPx[16], 0.6f)
            assertEquals(viaSnapshot.landmarksPx[17], scaled.landmarksPx[17], 0.6f)
        }
    }

    @Test
    fun `lâmpada da Luz 3D fica sob o ponteiro também com as posições do compositor`() = withController { c, clip ->
        c.setSelection(SelectionTarget.MainClipTarget(clip.id))
        c.addRelightLight()
        val lightId = c.relightState.value.selectedLightId!!
        val snapshot = listOf(movedClipSnapshot(c.projectState.value, clip, canvasW, canvasH))
        val scene = ImageComposeScene(viewW, viewH, Density(1f)) {
            val st by c.projectState.collectAsState()
            val sizes by c.mediaFrameSizes.collectAsState()
            val relight = c.resolveActiveRelightData(st)
            RelightBulbOverlay(
                controller = c,
                state = st,
                lights = relight?.lights ?: emptyList(),
                localMs = c.resolveActiveVisualLocalMs(st),
                selectedId = lightId,
                geometry = geometry,
                placements = snapshot,
                frameSizes = sizes,
                zoom = 1f
            )
        }
        fun bulb(placements: List<RenderedLayerPlacement>): Offset {
            val l = c.resolveActiveRelightData()!!.lights.single { it.id == lightId }
            val (x, y) = c.relightLightCanvasPx(l.x, l.y, canvasW, canvasH, placements)!!
            return Offset(x, y)
        }
        try {
            scene.frame()
            val start = bulb(snapshot)
            assertTrue("a lâmpada está onde o compositor desenhou a camada", (start - bulb(emptyList())).getDistance() > 20f)
            val down = geometry.toView(start.x, start.y)
            scene.press(down)
            val travel = Offset(150f, 70f)
            for (i in 1..8) {
                val p = down + travel * (i / 8f)
                scene.moveTo(p, pressed = true)
                val b = bulb(snapshot)
                val want = geometry.toCanvas(p)
                assertTrue("passo $i: lâmpada em $b, ponteiro em $want", (b - want).getDistance() <= 1.5f)
            }
            scene.release(down + travel)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `clique na ponta do indicador com zoom de 200 por cento, arrastado e com faixas, semeia no dedo`() {
        val fake = FakeTracking().apply { hands = listOf(syntheticHand()) }
        // A portrait photo in "Ajustar" on the 16:9 canvas: bars left and right of the picture.
        withController(fake, imageW = 180, imageH = 320, fit = true) { c, clip ->
            c.addParticleOverlay(ParticleType.FIRE)
            val id = c.particleItems().single().id
            c.beginParticleTargetPick()
            waitUntil("mão encontrada") { c.particleHands.value.handCount == 1 }
            val st = c.projectState.value
            // What the compositor would publish for this frame (the decoded size is 180×320).
            val snapshot = listOf(
                RenderedLayerPlacement(
                    clip.id, false, clip.uriString, 180, 320,
                    ParticleTrackResolver.mainClipPlacement(st, clip, 0L, st.playheadMs, 180, 320, canvasW, canvasH, pixelSnap = true)!!
                )
            )
            val zoom = 2f
            val panX = -150f
            val panY = 60f
            val sceneW = 1000
            val sceneH = 700
            val pointer = PickPointer()
            val scene = ImageComposeScene(sceneW, sceneH, Density(1f)) {
                val now by c.projectState.collectAsState()
                val pick by c.particlePick.collectAsState()
                val handsUi by c.particleHands.collectAsState()
                val hands = remember(handsUi, now) { c.particleHandsOnCanvas(canvasW, canvasH, snapshot, now) }
                // The frame box as the viewport lays it out: centred, zoomed about its centre, then panned.
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = panX, translationY = panY)
                            .size(viewW.dp, viewH.dp)
                    ) {
                        if (pick.active) {
                            ParticlePickOverlay(c, pick, handsUi, hands, null, geometry, snapshot, zoom, pointer)
                        }
                    }
                }
            }
            try {
                scene.frame()
                val hand = c.particleHandsOnCanvas(canvasW, canvasH, snapshot).single()
                val tip = Offset(hand.landmarksPx[16], hand.landmarksPx[17])
                // The tip is on the photo, between the bars.
                val photo = snapshot.single().placement
                val (left, _) = photo.canvasPxOfSourceUv(0.0, 0.5)
                val (right, _) = photo.canvasPxOfSourceUv(1.0, 0.5)
                assertTrue(left > 150.0 && right < 490.0)
                assertTrue(tip.x > left && tip.x < right)
                // Where the stage shows it: through the frame's rectangle on the stage (what the pills use).
                val frame = frameRectOnStage(sceneW.toFloat(), sceneH.toFloat(), viewW.toFloat(), viewH.toFloat(), zoom, panX, panY)
                val local = geometry.toView(tip.x, tip.y)
                val onScreen = Offset(frame.left + local.x * zoom, frame.top + local.y * zoom)
                scene.moveTo(onScreen, pressed = false)
                val hover = pointer.hover
                assertNotNull(hover)
                assertTrue("ponteiro no quadro em $hover, ponta em $local", (hover!! - local).getDistance() <= 0.75f)

                scene.press(onScreen)
                scene.release(onScreen)
                waitUntil("rastreamento pedido") { fake.requests.isNotEmpty() }
                val req = fake.requests.single()
                assertEquals(ParticleTrackModeHint.HAND, req.modeHint)
                val uv = syntheticHand().landmarksUv
                assertEquals(uv[16], req.seedU, 0.01f)
                assertEquals(uv[17], req.seedV, 0.01f)
                assertEquals(id, c.particleTrack.value.emitterId)
            } finally {
                fake.gate.complete(Unit)
                scene.close()
            }
        }
    }

    /** The main clip as the compositor might have drawn it: smaller and off centre (not where the project's maths put it). */
    private fun movedClipSnapshot(st: ProjectState, clip: MainClip, w: Int, h: Int): RenderedLayerPlacement {
        val moved = clip.copy(transform = clip.transform.copy(baseScale = 0.7f, baseOffsetX = 0.2f, baseOffsetY = -0.1f))
        val movedState = st.copy(mainClips = st.mainClips.map { if (it.id == clip.id) moved else it })
        return RenderedLayerPlacement(
            clip.id, false, clip.uriString, 320, 180,
            ParticleTrackResolver.mainClipPlacement(movedState, moved, 0L, st.playheadMs, 320, 180, w, h, pixelSnap = true)!!
        )
    }
}

/** Records that a press reached this node unconsumed (the frame box under the overlay layers). */
private fun Modifier.pressProbe(onPress: () -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.type == PointerEventType.Press && ev.changes.none { it.isConsumed }) onPress()
        }
    }
}
