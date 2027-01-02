package com.edipro.desktop

import com.edipro.desktop.ai.DetectedHand
import com.edipro.desktop.ai.ParticleTrackModeHint
import com.edipro.desktop.ai.ParticleTrackRequest
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.desktop.state.ParticleTrackingService
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.*
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import kotlin.math.abs

/** The track the fake worker returns: an object (or the index tip) moving left to right over 4,8 s. */
private fun trackFor(req: ParticleTrackRequest) = ParticleTrackData(
    targetClipId = req.targetClipId,
    targetIsOverlay = req.targetIsOverlay,
    targetUri = req.targetUri,
    frameWidth = 320,
    frameHeight = 180,
    mode = if (req.modeHint == ParticleTrackModeHint.HAND) ParticleTrackMode.HAND else ParticleTrackMode.OBJECT,
    anchor = if (req.modeHint == ParticleTrackModeHint.HAND) ParticleAnchor.INDEX_TIP else ParticleAnchor.POINT,
    referenceSize = 0.1f,
    points = listOf(
        ParticleTrackPoint(0L, 0.25f, 0.5f, 0.1f, 0f, 0.9f),
        ParticleTrackPoint(4_800L, 0.75f, 0.5f, 0.1f, 0f, 0.8f)
    ),
    followScale = true,
    followRotation = false
)

class DesktopParticleControllerTest {

    /** Stands in for the AI worker: returns [hands] and a track built from the request; [gate] holds `track` open. */
    private class FakeTracking : ParticleTrackingService {
        @Volatile var hands: List<DetectedHand> = emptyList()
        @Volatile var gate: CompletableDeferred<Unit>? = null
        @Volatile var failWith: String? = null
        /** Hands per clip file (absolute path); files not listed get [hands]. */
        @Volatile var handsByFile: Map<String, List<DetectedHand>> = emptyMap()
        @Volatile var detectFailWith: String? = null
        val requests = CopyOnWriteArrayList<ParticleTrackRequest>()
        val detectCalls = CopyOnWriteArrayList<String>()

        override suspend fun track(req: ParticleTrackRequest, onProgress: (Float, String) -> Unit): Result<ParticleTrackData> {
            requests += req
            onProgress(0.4f, "Seguindo o ponto...")
            gate?.await()
            failWith?.let { return Result.failure(IllegalStateException(it)) }
            return Result.success(trackFor(req))
        }

        override suspend fun detectHands(sourceFilePath: String, isVideo: Boolean, sourceMs: Long): Result<List<DetectedHand>> {
            detectCalls += sourceFilePath
            detectFailWith?.let { return Result.failure(IllegalStateException(it)) }
            return Result.success(handsByFile[sourceFilePath] ?: hands)
        }
    }

    private fun waitUntil(what: String, timeoutMs: Long = 15_000L, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Tempo esgotado esperando: $what")
            Thread.sleep(20L)
        }
    }

    private fun withController(
        fake: FakeTracking = FakeTracking(),
        withImage: Boolean = false,
        body: (DesktopEditorController, File, MainClip?) -> Unit
    ) {
        val dir = createTempDirectory("edipro-particles-ui-test").toFile()
        val repo = DesktopProjectRepository(projectsDir = File(dir, "projects"))
        val controller = DesktopEditorController(repository = repo, particleTracking = fake)
        try {
            var clip: MainClip? = null
            if (withImage) {
                val png = File(dir, "quadro.png")
                val img = BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB)
                val g = img.createGraphics()
                g.color = Color(40, 60, 90)
                g.fillRect(0, 0, 320, 180)
                g.color = Color(230, 190, 150)
                g.fillOval(130, 60, 60, 60)
                g.dispose()
                ImageIO.write(img, "png", png)
                clip = MainClip(
                    uriString = png.absolutePath,
                    displayName = "Quadro",
                    kind = MediaKind.IMAGE,
                    sourceDurationMs = 6_000L,
                    trimStartMs = 0L,
                    trimEndMs = 6_000L
                )
                val st = ProjectState(projectName = "Partículas", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(clip))
                repo.saveProject(st)
                controller.openProject(st.projectId)
                waitUntil("projeto aberto") { controller.projectState.value.projectId == st.projectId }
            }
            body(controller, dir, clip)
        } finally {
            controller.shutdown()
            dir.deleteRecursively()
        }
    }

    private fun DesktopEditorController.particleItems(): List<OverlayItem> =
        projectState.value.overlayTracks.flatMap { it.items }.filter { it.type == OverlayType.PARTICLES }

    private fun DesktopEditorController.item(id: String): OverlayItem =
        projectState.value.overlayTracks.flatMap { it.items }.single { it.id == id }

    /** A right hand in raw source uv (MediaPipe order), fingers up, centred a bit right of the frame centre. */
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

    @Test
    fun addParticleOverlayPlacesAFiveSecondEmitterSelectsItAndOpensTheTool() = withController { c, _, _ ->
        c.selectTool(DesktopToolTab.MEDIA)
        c.addParticleOverlay(ParticleType.FIRE)

        val st = c.projectState.value
        val track = st.overlayTracks.single { tr -> tr.items.any { it.type == OverlayType.PARTICLES } }
        val item = track.items.single()
        assertEquals("layer-default-1", track.id)
        assertEquals(OverlayType.PARTICLES, item.type)
        assertNull(item.uriString)
        assertEquals("Fogo", item.displayName)
        assertEquals(st.playheadMs, item.startMs)
        assertEquals(DesktopEditorController.PARTICLE_SOURCE_DURATION_MS, item.sourceDurationMs)
        assertEquals(5_000L, st.effectiveDurationMs(item))
        assertEquals(ParticleType.FIRE, item.particles?.type)
        assertNotEquals(0, item.particles?.seed)
        assertEquals(SelectionTarget.OverlayItemTarget(track.id, item.id), st.selection)
        assertEquals(DesktopToolTab.PARTICLES, c.activeTool.value)
        assertEquals(ParticleType.FIRE, c.preferredParticleType())
        assertEquals("Partícula", c.overlayItemKindLabel(item))

        // A hidden selected track is skipped: the emitter goes to a visible one (a new track here).
        c.toggleOverlayTrackVisibility(track.id)
        c.addParticleOverlay(ParticleType.SNOW)
        val second = c.particleItems().single { it.particles?.type == ParticleType.SNOW }
        val secondTrack = c.projectState.value.overlayTracks.single { tr -> tr.items.any { it.id == second.id } }
        assertNotEquals(track.id, secondTrack.id)
        assertTrue(secondTrack.isVisible)

        c.undo()
        assertEquals(1, c.particleItems().size)
        c.undo()
        assertTrue(c.projectState.value.overlayTracks.single { it.id == track.id }.isVisible)
        c.undo()
        assertTrue(c.particleItems().isEmpty())
    }

    @Test
    fun typeSwitchKeepsSeedAndTimingRenamesTheDefaultNameAndUndoes() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.ENERGY)
        val id = c.particleItems().single().id
        val seed = c.item(id).particles!!.seed
        c.updateSelectedParticles { it.copy(timeOffsetMs = 700L, amount = 2.4f) }

        c.setSelectedParticleType(ParticleType.SMOKE)
        val smoke = c.item(id)
        assertEquals(ParticleType.SMOKE, smoke.particles?.type)
        assertEquals(seed, smoke.particles?.seed)
        assertEquals(700L, smoke.particles?.timeOffsetMs)
        assertEquals("Look resets to the type's default", ParticleEmitterConfig().withType(ParticleType.SMOKE).amount, smoke.particles!!.amount, 1e-6f)
        assertEquals("Fumaça", smoke.displayName)
        assertEquals(ParticleType.SMOKE, c.preferredParticleType())

        c.undo()
        assertEquals(ParticleType.ENERGY, c.item(id).particles?.type)
        assertEquals("Energia", c.item(id).displayName)
        assertEquals(2.4f, c.item(id).particles!!.amount, 1e-6f)
    }

    @Test
    fun durationIsClampedAndOneDragIsOneUndoStep() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.SPARKS)
        val id = c.particleItems().single().id

        c.setSelectedParticleDurationMs(1_000L)
        c.setSelectedParticleDurationMs(2_000L)
        c.setSelectedParticleDurationMs(3_000L)
        assertEquals(3_000L, c.item(id).trimEndMs - c.item(id).trimStartMs)
        c.undo()
        assertEquals("The whole drag is one step", 5_000L, c.item(id).trimEndMs - c.item(id).trimStartMs)

        Thread.sleep(950L)
        c.setSelectedParticleDurationMs(10L)
        assertEquals(DesktopEditorController.PARTICLE_MIN_DURATION_MS, c.item(id).trimEndMs - c.item(id).trimStartMs)
        Thread.sleep(950L)
        c.setSelectedParticleDurationMs(10_000_000L)
        assertEquals(DesktopEditorController.PARTICLE_SOURCE_DURATION_MS, c.item(id).trimEndMs - c.item(id).trimStartMs)

        // Slider edits of the look coalesce per key too.
        Thread.sleep(950L)
        val before = c.item(id).particles!!.gravity
        c.updateSelectedParticles(coalesceKey = "gravity") { it.copy(gravity = 1.1f) }
        c.updateSelectedParticles(coalesceKey = "gravity") { it.copy(gravity = 1.7f) }
        c.updateSelectedParticles(coalesceKey = "gravity") { it.copy(gravity = 2.2f) }
        c.undo()
        assertEquals(before, c.item(id).particles!!.gravity, 1e-6f)
    }

    @Test
    fun pickModeEndsOnToolChangeSelectionChangeDeleteAndUndo() = withController { c, _, _ ->
        c.beginParticleTargetPick()
        assertFalse("Needs a selected emitter", c.particlePick.value.active)
        assertEquals("Selecione uma camada de partículas primeiro.", c.statusBanner.value)

        c.addParticleOverlay(ParticleType.MAGIC_DUST)
        val id = c.particleItems().single().id
        c.beginParticleTargetPick()
        assertTrue(c.particlePick.value.active)
        assertEquals(id, c.particlePick.value.itemId)

        c.selectTool(DesktopToolTab.PARTICLES)
        assertTrue("Staying on the tab keeps it", c.particlePick.value.active)
        c.selectTool(DesktopToolTab.TRANSFORM)
        assertFalse(c.particlePick.value.active)

        c.beginParticleTargetPick()
        assertEquals(DesktopToolTab.PARTICLES, c.activeTool.value)
        c.setSelection(SelectionTarget.None)
        assertFalse(c.particlePick.value.active)

        c.selectParticleEmitter(id)
        c.beginParticleTargetPick()
        c.deleteSelected()
        assertFalse(c.particlePick.value.active)
        assertEquals("Partícula excluída.", c.statusBanner.value)

        c.undo()
        c.selectParticleEmitter(id)
        c.beginParticleTargetPick()
        assertTrue(c.particlePick.value.active)
        c.undo()
        assertFalse(c.particlePick.value.active)

        c.redo()
        c.selectParticleEmitter(id)
        c.beginParticleTargetPick()
        c.cancelParticleTargetPick()
        assertFalse(c.particlePick.value.active)
        assertEquals(0, c.particleHands.value.handCount)
    }

    @Test
    fun aClickOnNothingKeepsPickModeOpenWithANote() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.ENERGY)
        c.beginParticleTargetPick()
        waitUntil("busca de mãos terminar") { !c.particleHands.value.searching }
        assertEquals("Não há vídeo nem foto na agulha para procurar mãos.", c.particleHands.value.message)

        c.completeParticleTargetPick(0.5f, 0.5f)
        waitUntil("clique resolvido") { !c.particlePick.value.resolving && c.particlePick.value.missNote != null }
        assertTrue(c.particlePick.value.active)
        assertEquals("Aqui não há vídeo nem foto para seguir. Clique sobre a pessoa ou o objeto.", c.particlePick.value.missNote)
    }

    @Test
    fun duplicateGivesTheCopyItsOwnSeed() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.CONFETTI)
        c.duplicateSelected()
        val items = c.particleItems()
        assertEquals(2, items.size)
        assertNotEquals(items[0].id, items[1].id)
        assertNotEquals(items[0].particles!!.seed, items[1].particles!!.seed)
        assertEquals(items[0].particles!!.copy(seed = 0), items[1].particles!!.copy(seed = 0))
    }

    @Test
    fun colorManagementNeverTargetsParticles() = withController(withImage = true) { c, _, clip ->
        c.addParticleOverlay(ParticleType.EMBERS)
        val id = c.particleItems().single().id
        val target = c.resolveColorTarget()
        assertNotNull(target)
        assertFalse("A selected emitter falls back to the main clip", target!!.isOverlay)

        val graded = ColorManagementConfig().copy(lutName = "Teste", lutPath = "/tmp/nao-existe.cube")
        c.setSelectedColorManagement(graded)
        assertEquals(ColorManagementConfig(), c.item(id).colorManagement)
        assertEquals(graded, c.projectState.value.mainClips.single { it.id == clip!!.id }.colorManagement)
    }

    @Test
    fun pickThenTrackStoresTheResultOnTheClickedEmitterWithOffsetsCleared() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, _, clip ->
            c.addParticleOverlay(ParticleType.ENERGY)
            val emitter = c.particleItems().single()
            val trackId = c.projectState.value.overlayTracks.single { tr -> tr.items.any { it.id == emitter.id } }.id
            c.updateOverlayTransform(trackId, emitter.id, offsetX = 0.3f, offsetY = -0.2f, recordUndo = true)
            c.addParticleOverlay(ParticleType.SNOW)
            val other = c.particleItems().single { it.id != emitter.id }
            c.selectParticleEmitter(emitter.id)

            fake.gate = CompletableDeferred()
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            assertEquals("Nenhuma mão neste quadro. Clique no objeto que a partícula vai seguir.", c.particleHands.value.message)
            assertEquals(320 to 180, c.mediaFrameSizes.value[clip!!.uriString])

            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("rastreamento começar") { c.particleTrack.value.isTracking && fake.requests.isNotEmpty() }
            assertFalse("Pick mode ends once the job starts", c.particlePick.value.active)
            val req = fake.requests.single()
            assertEquals(clip.id, req.targetClipId)
            assertFalse(req.targetIsOverlay)
            assertFalse(req.isVideo)
            assertEquals(clip.uriString, req.targetUri)
            assertEquals(File(clip.uriString).absolutePath, req.sourceFilePath)
            assertEquals(0L, req.rangeStartMs)
            assertEquals(6_000L, req.rangeEndMs)
            assertEquals(0.5f, req.seedU, 0.01f)
            assertEquals(0.5f, req.seedV, 0.01f)
            assertEquals(ParticleTrackModeHint.AUTO, req.modeHint)
            assertEquals(emitter.id, c.particleTrack.value.emitterId)

            // The user moves on to another emitter while the job runs: the result still lands on the clicked one.
            c.selectParticleEmitter(other.id)
            fake.gate!!.complete(Unit)
            waitUntil("rastreamento terminar") { !c.particleTrack.value.isTracking && c.particleTrack.value.lastResult != null }

            val tracked = c.item(emitter.id)
            assertNotNull(tracked.particles?.tracking)
            assertEquals(clip.id, tracked.particles!!.tracking!!.targetClipId)
            assertEquals(0f, tracked.offsetX, 0f)
            assertEquals(0f, tracked.offsetY, 0f)
            assertEquals(0f, tracked.resolvedTransform().evaluateAt(0L).offsetX, 0f)
            assertEquals(0f, tracked.resolvedTransform().evaluateAt(0L).offsetY, 0f)
            assertNull(c.item(other.id).particles?.tracking)
            assertEquals("Preso no objeto", c.particleTrack.value.lastResult)
            assertEquals("Partícula presa no objeto.", c.statusBanner.value)

            // The emitter sits on the tracked point (canvas px = source uv of the 16:9 photo on the 16:9 canvas).
            c.seekTo(0L)
            val handles = c.particleEmitterHandles(1920, 1080)
            val h = handles.single { it.itemId == emitter.id }
            assertTrue(h.tracked)
            assertTrue(h.onTarget)
            assertEquals(0.25f * 1920, h.x, 3f)
            assertEquals(0.5f * 1080, h.y, 3f)

            // Redo the track: the follow options the user chose are kept.
            c.selectParticleEmitter(emitter.id)
            c.setSelectedParticleTrackingOptions(followScale = false, followRotation = true)
            fake.gate = null
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.6f, 0.4f)
            waitUntil("segundo rastreamento") { fake.requests.size == 2 && !c.particleTrack.value.isTracking && c.particleTrack.value.lastResult != null }
            val redone = c.item(emitter.id).particles!!.tracking!!
            assertFalse(redone.followScale)
            assertTrue(redone.followRotation)

            // One undo step per stored track.
            c.undo()
            assertTrue(c.item(emitter.id).particles!!.tracking!!.followScale.not())
        }
    }

    @Test
    fun aClickOnADetectedHandAsksForAHandTrack() {
        val fake = FakeTracking().apply { hands = listOf(syntheticHand()) }
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.LIGHTNING)
            c.beginParticleTargetPick()
            waitUntil("mão encontrada") { c.particleHands.value.handCount == 1 && !c.particleHands.value.searching }
            assertTrue(fake.detectCalls.isNotEmpty())

            val hands = c.particleHandsOnCanvas(1920, 1080)
            assertEquals(1, hands.size)
            val hand = hands.single()
            // Landmark 8 (index tip) at uv (0.445, 0.40) on a photo that fills the 16:9 canvas.
            assertEquals(0.445f * 1920, hand.landmarksPx[16], 2f)
            assertEquals(0.40f * 1080, hand.landmarksPx[17], 2f)

            val hover = c.particleHandHoverAt(hand.landmarksPx[16], hand.landmarksPx[17], hands)
            assertEquals(ParticleAnchor.INDEX_TIP, hover?.anchor)
            assertEquals("ponta do indicador", hover?.label)
            assertNull("Far from the hand", c.particleHandHoverAt(50f, 50f, hands))

            c.completeParticleTargetPick(hand.palmX / 1920f, hand.palmY / 1080f, canvasW = 1920, canvasH = 1080)
            waitUntil("rastreamento terminar") { fake.requests.isNotEmpty() && c.particleTrack.value.lastResult != null }
            assertEquals(ParticleTrackModeHint.HAND, fake.requests.single().modeHint)
            assertEquals("Preso na mão · ponta do indicador", c.particleTrack.value.lastResult)

            // Cancelling some other AI job leaves the finished track as it is.
            c.cancelActiveAiJob()
            assertEquals("Preso na mão · ponta do indicador", c.particleTrack.value.lastResult)
            assertNotEquals("Cancelado", c.particleTrack.value.stage)
        }
    }

    @Test
    fun aTrackForADeletedEmitterIsDiscardedAndCancelStopsTheJob() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.FIRE)
            val id = c.particleItems().single().id

            fake.gate = CompletableDeferred()
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("rastreamento começar") { c.particleTrack.value.isTracking }
            c.deleteSelected()
            // The job stops at once (no worker kept busy for a result nobody can use).
            assertFalse(c.particleTrack.value.isTracking)
            assertEquals(DesktopEditorController.TRACK_EMITTER_REMOVED, c.particleTrack.value.lastError)
            assertEquals(id, c.particleTrack.value.emitterId)
            assertEquals("Partícula excluída. O rastreamento foi cancelado.", c.statusBanner.value)
            fake.gate!!.complete(Unit)
            Thread.sleep(200L)
            assertEquals(DesktopEditorController.TRACK_EMITTER_REMOVED, c.particleTrack.value.lastError)
            assertTrue(c.particleItems().isEmpty())

            // Cancel while the job runs: a late result is ignored.
            c.undo()
            c.selectParticleEmitter(id)
            fake.gate = CompletableDeferred()
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("rastreamento começar") { c.particleTrack.value.isTracking && fake.requests.size == 2 }
            c.cancelActiveAiJob()
            assertFalse(c.particleTrack.value.isTracking)
            fake.gate!!.complete(Unit)
            Thread.sleep(300L)
            assertNull(c.item(id).particles?.tracking)

            // A failing job reports its message.
            fake.gate = null
            fake.failWith = "O vídeo não pôde ser lido."
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("erro") { c.particleTrack.value.lastError != null && !c.particleTrack.value.isTracking }
            assertEquals("O vídeo não pôde ser lido.", c.particleTrack.value.lastError)
            assertEquals(id, c.particleTrack.value.emitterId)
        }
    }

    @Test
    fun draggingAnEmitterMovesItAndOneDragIsOneUndoStep() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.BUBBLES)
        val id = c.particleItems().single().id
        val (w, h) = c.projectCanvasSize()
        val start = c.particleEmitterHandles(w, h).single()
        assertEquals(w / 2f, start.x, 1f)
        assertEquals(h / 2f, start.y, 1f)
        assertTrue(start.selected)
        assertFalse(start.tracked)
        assertEquals(c.item(id).particles!!.emitterRadius * minOf(w, h), start.areaRadiusPx, 0.5f)
        assertEquals(start.itemId, c.particleEmitterHandleAt(start.x + 5f, start.y - 5f, listOf(start), 24f)?.itemId)
        assertNull(c.particleEmitterHandleAt(start.x + 60f, start.y, listOf(start), 24f))

        c.moveParticleEmitterTo(id, w * 0.6f, h * 0.4f, w, h)
        c.moveParticleEmitterTo(id, w * 0.75f, h * 0.25f, w, h)
        val moved = c.particleEmitterHandles(w, h).single()
        assertEquals(w * 0.75f, moved.x, 1.5f)
        assertEquals(h * 0.25f, moved.y, 1.5f)
        val pose = c.item(id).resolvedTransform().evaluateAt(0L)
        assertEquals(0.5f, pose.offsetX, 0.01f)
        assertEquals(-0.5f, pose.offsetY, 0.01f)

        c.undo()
        val back = c.particleEmitterHandles(w, h).single()
        assertEquals(w / 2f, back.x, 1f)
        assertEquals(h / 2f, back.y, 1f)
    }

    @Test
    fun aParticleLayerTakesOnlyTheFadePresetAndKeepsItsSpot() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.FIRE)
        val id = c.particleItems().single().id
        val (w, h) = c.projectCanvasSize()
        c.moveParticleEmitterTo(id, w * 0.2f, h * 0.15f, w, h)
        assertEquals(listOf(KenBurnsPreset.FADE_IN), c.kenBurnsPresetsFor(c.resolveTransformTarget()!!))

        // A zoom or a pan keys offsets from the frame centre: on an emitter it would throw it there. Refused.
        val before = c.item(id)
        c.applyKenBurnsPreset(KenBurnsPreset.ZOOM_IN)
        c.applyKenBurnsPreset(KenBurnsPreset.PAN_LEFT_TO_RIGHT)
        assertEquals(before, c.item(id))

        // The fade keys the opacity only, where the emitter is.
        val spot = before.resolvedTransform()
        c.applyKenBurnsPreset(KenBurnsPreset.FADE_IN)
        val faded = c.item(id).resolvedTransform()
        assertEquals(2, faded.keyframes.size)
        faded.keyframes.forEach { k ->
            assertEquals(spot.baseOffsetX, k.offsetX, 1e-4f)
            assertEquals(spot.baseOffsetY, k.offsetY, 1e-4f)
            assertEquals(spot.baseScale, k.scale, 1e-4f)
        }
        assertEquals(0f, faded.evaluateAt(0L).opacity, 1e-3f)
        assertEquals(1f, faded.evaluateAt(faded.keyframes.last().timeMs).opacity, 1e-3f)
    }

    @Test
    fun removingTheTrackKeepsTheEmitterWhereItIsAndThePathFollowsTheObject() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.SPARKS)
            val id = c.particleItems().single().id
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.25f, 0.5f)
            waitUntil("rastreamento terminar") { c.particleTrack.value.lastResult != null }

            val path = c.selectedEmitterTrackedPath(1920, 1080)
            assertEquals(1, path.size)
            assertTrue(path.single().size >= 4)
            assertEquals(0.25f * 1920, path.single()[0], 3f)
            assertEquals(0.5f * 1080, path.single()[1], 3f)
            assertTrue("Cached between calls", path === c.selectedEmitterTrackedPath(1920, 1080))

            val (w, h) = c.projectCanvasSize()
            val before = c.particleEmitterHandles(w, h).single()
            c.removeParticleTracking()
            assertNull(c.item(id).particles?.tracking)
            val after = c.particleEmitterHandles(w, h).single()
            assertEquals(before.x, after.x, 1.5f)
            assertEquals(before.y, after.y, 1.5f)
            assertFalse(after.tracked)
            assertEquals("Rastreamento removido.", c.statusBanner.value)
            assertTrue(c.selectedEmitterTrackedPath(1920, 1080).isEmpty())

            c.undo()
            assertNotNull(c.item(id).particles?.tracking)
        }
    }

    @Test
    fun trackSummaryIsShortPortuguese() = withController { c, _, _ ->
        val hand = ParticleTrackData(
            targetClipId = "c",
            mode = ParticleTrackMode.HAND,
            anchor = ParticleAnchor.INDEX_TIP,
            points = listOf(
                ParticleTrackPoint(1_000L, 0.5f, 0.5f, 0.1f, 0f, 0.9f),
                ParticleTrackPoint(5_800L, 0.5f, 0.5f, 0.1f, 0f, 0.8f)
            )
        )
        val s = c.particleTrackSummary(hand)
        assertEquals("Preso na mão · ponta do indicador", s.title)
        assertEquals("Confiança 85% · 4,8 s seguidos", s.detail)

        val still = c.particleTrackSummary(hand.copy(mode = ParticleTrackMode.OBJECT, points = hand.points.take(1)))
        assertEquals("Preso no objeto", still.title)
        assertEquals("Confiança 90% · quadro parado", still.detail)
    }

    @Test
    fun relightLightHelpersRoundTripThroughTheMainClip() = withController(withImage = true) { c, _, _ ->
        c.seekTo(1_000L)
        val px = c.relightLightCanvasPx(0.3f, 0.6f, 1920, 1080)
        assertNotNull(px)
        val back = c.relightLightFromCanvas(px!!.first, px.second, 1920, 1080)
        assertNotNull(back)
        assertEquals(0.3f, back!!.first, 1e-3f)
        assertEquals(0.6f, back.second, 1e-3f)
        // The pose-free placement of a photo that fills the canvas is the identity up to scale.
        val mid = c.relightLightCanvasPx(0.5f, 0.5f, 1920, 1080)!!
        assertTrue(abs(mid.first - 960f) < 2f && abs(mid.second - 540f) < 2f)
    }

    @Test
    fun resolverAgreesWithTheHandlesForAStaticEmitter() = withController { c, _, _ ->
        c.addParticleOverlay(ParticleType.ENERGY)
        val (track, item) = c.selectedParticleEmitter()!!
        c.updateOverlayTransform(track.id, item.id, offsetX = -0.4f, offsetY = 0.2f, recordUndo = true)
        val st = c.projectState.value
        val now = st.overlayTracks.flatMap { it.items }.single { it.id == item.id }
        val pose = ParticleTrackResolver.emitterPoseAt(st, now, now.particles!!, 0L, 1280, 720, pixelSnap = true)
        val h = c.particleEmitterHandles(1280, 720).single()
        assertEquals(pose.x, h.x, 1e-3f)
        assertEquals(pose.y, h.y, 1e-3f)
    }

    /** A [w]×[h] opaque PNG in [dir]. */
    private fun photo(dir: File, name: String, w: Int = 320, h: Int = 180, rgb: Color = Color(40, 60, 90)): File {
        val f = File(dir, name)
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = rgb
        g.fillRect(0, 0, w, h)
        g.dispose()
        ImageIO.write(img, "png", f)
        return f
    }

    private fun DesktopEditorController.openWith(st: ProjectState) {
        repository.saveProject(st)
        openProject(st.projectId)
        waitUntil("projeto aberto") {
            val now = projectState.value
            now.projectId == st.projectId && now.mainClips.map { it.id } == st.mainClips.map { it.id } &&
                now.overlayTracks.map { it.id } == st.overlayTracks.map { it.id }
        }
    }

    @Test
    fun undoingTheEmitterAwayStopsItsTrackingJob() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.FIRE)
            val id = c.particleItems().single().id
            fake.gate = CompletableDeferred()
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("rastreamento começar") { c.particleTrack.value.isTracking && fake.requests.isNotEmpty() }

            c.undo() // takes the emitter away
            assertTrue(c.particleItems().isEmpty())
            assertFalse(c.particleTrack.value.isTracking)
            assertEquals(DesktopEditorController.TRACK_EMITTER_REMOVED, c.particleTrack.value.lastError)
            assertEquals("Rastreamento cancelado: a camada de partículas saiu do projeto.", c.statusBanner.value)

            // Back with redo: untracked, and its panel can say why.
            c.redo()
            assertNull(c.item(id).particles?.tracking)
            fake.gate!!.complete(Unit)
            Thread.sleep(200L)
            assertNull("The stopped job never lands", c.item(id).particles?.tracking)
            assertEquals(id, c.particleTrack.value.emitterId)
        }
    }

    @Test
    fun aHandOfAClipHiddenUnderAnotherAsksForAnObjectTrackOnTheClipOnTop() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, dir, clip ->
            val cover = photo(dir, "cobre.png", rgb = Color(200, 40, 40))
            // The hand is in the main clip only; an opaque photo covers the whole frame above it.
            fake.handsByFile = mapOf(File(clip!!.uriString).absolutePath to listOf(syntheticHand()))
            val st = c.projectState.value
            c.openWith(
                st.copy(
                    overlayTracks = listOf(
                        OverlayTrack(
                            id = "capa", name = "Camada 1",
                            items = listOf(
                                OverlayItem(
                                    id = "foto", type = OverlayType.IMAGE, uriString = cover.absolutePath, displayName = "Capa",
                                    startMs = 0L, sourceDurationMs = 6_000L, trimStartMs = 0L, trimEndMs = 6_000L, scale = 1f
                                )
                            )
                        )
                    )
                )
            )
            c.addParticleOverlay(ParticleType.ENERGY)
            c.beginParticleTargetPick()
            waitUntil("mão encontrada") { c.particleHands.value.handCount == 1 && !c.particleHands.value.searching }
            val hand = c.particleHandsOnCanvas(1920, 1080).single()
            assertEquals(clip.id, hand.layerId)
            assertTrue("The pointer is on that hand", c.particlePickOnHand(hand.palmX, hand.palmY, listOf(hand)))

            c.completeParticleTargetPick(hand.palmX / 1920f, hand.palmY / 1080f, canvasW = 1920, canvasH = 1080)
            waitUntil("rastreamento terminar") { fake.requests.isNotEmpty() && !c.particleTrack.value.isTracking }
            val req = fake.requests.single()
            assertEquals("foto", req.targetClipId)
            assertTrue(req.targetIsOverlay)
            assertEquals(ParticleTrackModeHint.AUTO, req.modeHint)
        }
    }

    @Test
    fun steppingThroughFramesInPickModeDoesNotStartAWorkerPerFrameAndSearchedFramesComeBackAtOnce() {
        val fake = FakeTracking().apply { hands = listOf(syntheticHand()) }
        withController(fake) { c, dir, _ ->
            val clips = listOf("a", "b", "c").map { n ->
                MainClip(
                    id = n, uriString = photo(dir, "$n.png").absolutePath, displayName = n, kind = MediaKind.IMAGE,
                    sourceDurationMs = 2_000L, trimStartMs = 0L, trimEndMs = 2_000L
                )
            }
            c.openWith(ProjectState(projectName = "Quadros", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = clips, playheadMs = 500L))
            c.addParticleOverlay(ParticleType.SPARKS)
            c.beginParticleTargetPick()
            waitUntil("primeira busca") { c.particleHands.value.handCount == 1 && !c.particleHands.value.searching }
            assertEquals("The frame on screen is searched at once", 1, fake.detectCalls.size)

            // Quick steps between the clips (about 4 a second): nothing is searched until the playhead rests.
            for (t in listOf(2_500L, 4_500L, 2_600L, 4_600L, 2_700L)) {
                c.seekTo(t)
                Thread.sleep(250L)
            }
            waitUntil("busca no quadro final") { fake.detectCalls.size >= 2 && !c.particleHands.value.searching }
            Thread.sleep(600L)
            assertEquals(listOf(clips[0].uriString, clips[1].uriString).map { File(it).absolutePath }, fake.detectCalls.toList())
            assertEquals(1, c.particleHands.value.handCount)

            // A frame searched before shows its hands without a new search.
            c.seekTo(600L)
            waitUntil("mãos do primeiro quadro") { c.particleHands.value.projectTimeMs == 600L && !c.particleHands.value.searching }
            assertEquals(1, c.particleHands.value.handCount)
            assertEquals(2, fake.detectCalls.size)
        }
    }

    @Test
    fun workerCrashReportsReachTheUserAsPlainPortuguese() {
        val crash = "Falha ao executar processo isolado de IA (Exception in thread \"main\" java.lang.IllegalStateException: x | \tat a.B.c(B.kt:1))."
        val fake = FakeTracking().apply { detectFailWith = crash }
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.FIRE)
            c.beginParticleTargetPick()
            waitUntil("busca de mãos falhar") { !c.particleHands.value.searching && c.particleHands.value.message != null }
            assertEquals("Não deu para procurar mãos agora. Clique na mão ou no objeto mesmo assim.", c.particleHands.value.message)

            fake.failWith = crash
            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("erro") { c.particleTrack.value.lastError != null && !c.particleTrack.value.isTracking }
            assertEquals("O rastreamento falhou. Tente de novo ou clique em outro ponto.", c.particleTrack.value.lastError)

            fake.failWith = "O sistema interrompeu o processo da IA por falta de memória RAM livre (código 137). " +
                "Feche abas do navegador ou use um modelo mais leve — seu projeto continua intacto!"
            c.beginParticleTargetPick()
            waitUntil("busca de mãos falhar") { !c.particleHands.value.searching && c.particleHands.value.message != null }
            c.completeParticleTargetPick(0.5f, 0.5f)
            waitUntil("erro de memória") { c.particleTrack.value.lastError?.startsWith("Faltou memória") == true }
            assertEquals("Faltou memória para rastrear. Feche outros programas e tente de novo.", c.particleTrack.value.lastError)

            // The tracker's own sentences pass through.
            fake.detectFailWith = "Os modelos de mãos não foram encontrados nesta instalação. Reinstale o EdiPRO Studio."
            c.beginParticleTargetPick()
            waitUntil("aviso dos modelos") { c.particleHands.value.message?.startsWith("Os modelos") == true }
        }
    }

    @Test
    fun removingTheTrackOfAKeyedEmitterKeepsEveryKeyWhereItWas() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.ENERGY)
            val id = c.particleItems().single().id
            c.beginParticleTargetPick()
            waitUntil("busca de mãos terminar") { !c.particleHands.value.searching && c.particleHands.value.projectTimeMs >= 0 }
            c.completeParticleTargetPick(0.25f, 0.5f)
            waitUntil("rastreamento terminar") { c.particleTrack.value.lastResult != null }
            val start = c.item(id).startMs
            val (w, h) = c.projectCanvasSize()

            // Keys at 1 s (no nudge) and 3 s (nudged 60 px to the right of the tracked object).
            c.seekTo(start + 1_000L)
            c.toggleTransformKeyframeAtPlayhead()
            c.seekTo(start + 3_000L)
            c.toggleTransformKeyframeAtPlayhead()
            val at3 = c.particleEmitterHandles(w, h).single()
            c.moveParticleEmitterTo(id, at3.x + 60f, at3.y, w, h)
            assertEquals(2, c.item(id).transform.keyframes.size)

            fun spotAt(t: Long): Pair<Float, Float> {
                c.seekTo(start + t)
                return c.particleEmitterHandles(w, h).single().let { it.x to it.y }
            }
            val before = listOf(1_000L, 3_000L).map { spotAt(it) }
            c.selectParticleEmitter(id)
            c.removeParticleTracking()
            assertNull(c.item(id).particles?.tracking)
            val after = listOf(1_000L, 3_000L).map { spotAt(it) }
            for (i in before.indices) {
                assertEquals(before[i].first, after[i].first, 1.5f)
                assertEquals(before[i].second, after[i].second, 1.5f)
            }
        }
    }

    @Test
    fun theDurationSliderCoversEveryLengthTheLayerAccepts() {
        val min = DesktopEditorController.PARTICLE_MIN_DURATION_MS
        val max = DesktopEditorController.PARTICLE_SOURCE_DURATION_MS
        assertEquals(min, com.edipro.desktop.ui.sliderToDuration(0f))
        assertEquals(max, com.edipro.desktop.ui.sliderToDuration(1f))
        // A long layer (3 min) is not cut when the slider is touched where it stands.
        val long = 180_000L
        assertEquals(long, com.edipro.desktop.ui.sliderToDuration(com.edipro.desktop.ui.durationToSlider(long)))
        assertEquals(5_000L, com.edipro.desktop.ui.sliderToDuration(com.edipro.desktop.ui.durationToSlider(5_000L)))
        assertTrue("Short effects get most of the travel", com.edipro.desktop.ui.durationToSlider(5_000L) in 0.3f..0.5f)
        assertEquals("4,5 s", com.edipro.desktop.ui.formatLayerLength(4_500L))
        assertEquals("2 min 30 s", com.edipro.desktop.ui.formatLayerLength(150_000L))
        assertEquals("10 min", com.edipro.desktop.ui.formatLayerLength(600_000L))
    }
}
