package com.edipro.desktop

import com.edipro.desktop.ai.AiWorkerRequest
import com.edipro.desktop.ai.AiWorkerResponse
import com.edipro.desktop.ai.DetectedHand
import com.edipro.desktop.ai.ParticleTrackModeHint
import com.edipro.desktop.ai.ParticleTrackRequest
import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.desktop.state.AiFeature
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopToolTab
import com.edipro.desktop.state.ParticleEmitterHandle
import com.edipro.desktop.state.ParticleTrackingService
import com.edipro.desktop.state.particleTrackSourceRange
import com.edipro.videoeditor.ai.PickedTarget
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.*
import com.edipro.desktop.ui.PICK_QUEUED_DETAIL
import com.edipro.desktop.ui.pickHint
import com.edipro.desktop.state.ParticleHandDetectUiState
import com.edipro.desktop.state.ParticlePickUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import kotlin.math.hypot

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
        aiWorker: (suspend (AiWorkerRequest, Int, (Float, String) -> Unit) -> Result<AiWorkerResponse>)? = null,
        body: (DesktopEditorController, File, MainClip?) -> Unit
    ) {
        val dir = createTempDirectory("edipro-particles-ui-test").toFile()
        val repo = DesktopProjectRepository(projectsDir = File(dir, "projects"))
        val controller = DesktopEditorController(repository = repo, particleTracking = fake, aiWorker = aiWorker)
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
    fun aNewEmitterEndsWithTheVideoAndNeverStacksOnABusyTrack() = withController(withImage = true) { c, _, _ ->
        // 6 s photo clip: at 4 s only 2 s of video are left, so the emitter is 2 s long.
        c.seekTo(4_000L)
        c.addParticleOverlay(ParticleType.FIRE)
        val first = c.particleItems().single()
        assertEquals(4_000L, first.startMs)
        assertEquals(2_000L, c.projectState.value.effectiveDurationMs(first))
        // Same spot again: the first track is busy there, so the second emitter gets a track of its own.
        c.addParticleOverlay(ParticleType.SMOKE)
        val second = c.particleItems().single { it.id != first.id }
        fun trackOf(id: String) = c.projectState.value.overlayTracks.single { tr -> tr.items.any { it.id == id } }.id
        assertNotEquals(trackOf(first.id), trackOf(second.id))
        // Earlier, a full 5 s emitter would run into both: it gets a third track.
        c.seekTo(500L)
        c.addParticleOverlay(ParticleType.SPARKS)
        val third = c.particleItems().single { it.id != first.id && it.id != second.id }
        assertEquals(5_000L, c.projectState.value.effectiveDurationMs(third))
        assertEquals(3, setOf(trackOf(first.id), trackOf(second.id), trackOf(third.id)).size)
        // After the first one ends its track is free again: a new emitter there shares it.
        c.selectParticleEmitter(first.id)
        c.seekTo(6_000L)
        c.addParticleOverlay(ParticleType.EMBERS)
        val fourth = c.particleItems().single { it.id !in setOf(first.id, second.id, third.id) }
        assertEquals(trackOf(first.id), trackOf(fourth.id))
        // Past the end of the video (nothing to fit in) it keeps the usual 5 s.
        assertEquals(5_000L, c.newParticleDurationMs(c.projectState.value, 6_000L))
        assertEquals(5_000L, c.newParticleDurationMs(c.projectState.value.copy(mainClips = emptyList()), 0L))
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
            assertEquals("Não achei a mão sozinho. Clique na ponta do dedo ou no objeto.", c.particleHands.value.message)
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

            // Quick steps between the clips (about 8 a second): nothing is searched until the playhead rests.
            for (t in listOf(2_500L, 4_500L, 2_600L, 4_600L, 2_700L)) {
                c.seekTo(t)
                Thread.sleep(120L)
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

    /** Every status-bar message while [body] runs (the bar itself only keeps the last one). */
    private fun withBanners(c: DesktopEditorController, body: (List<String>) -> Unit) {
        val banners = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        scope.launch { c.statusBanner.collect { if (it != null) banners += it } }
        try {
            body(banners)
        } finally {
            scope.cancel()
        }
    }

    private fun pickAndClick(c: DesktopEditorController, nx: Float, ny: Float) {
        c.beginParticleTargetPick()
        waitUntil("modo de escolha") { c.particlePick.value.active }
        c.completeParticleTargetPick(nx, ny)
    }

    /**
     * XSEAM-2: while emitter A is tracked, a click for emitter B used to cancel A's job without a word. B now waits in
     * the queue (its card and the banner say so) and starts when A ends; both end up tracked.
     */
    @Test
    fun aSecondPickWaitsForTheRunningTrackInsteadOfDroppingIt() {
        val fake = FakeTracking()
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.FIRE)
            val a = c.particleItems().single().id
            fake.gate = CompletableDeferred()
            pickAndClick(c, 0.3f, 0.5f)
            waitUntil("rastreamento de A") { c.particleTrack.value.isTracking && fake.requests.size == 1 }

            c.addParticleOverlay(ParticleType.FIRE)
            val b = c.particleItems().single { it.id != a }.id
            c.selectParticleEmitter(b)
            c.beginParticleTargetPick()
            waitUntil("modo de escolha de B") { c.particlePick.value.active && c.particlePick.value.itemId == b }
            // The pick hint tells that this click will not stop the running track.
            val hint = pickHint(c.particlePick.value, ParticleHandDetectUiState(), queuedBehindTrack = true)
            assertEquals(PICK_QUEUED_DETAIL, hint.detail)
            assertNull(pickHint(ParticlePickUiState(active = true), ParticleHandDetectUiState()).detail?.takeIf { it == PICK_QUEUED_DETAIL })
            c.completeParticleTargetPick(0.7f, 0.5f)
            waitUntil("B na fila") { c.particleTrackQueue.value == listOf(b) }
            assertEquals(DesktopEditorController.TRACK_QUEUED, c.statusBanner.value)
            assertTrue("A keeps running", c.particleTrack.value.isTracking)
            assertEquals(a, c.particleTrack.value.emitterId)
            assertEquals(1, fake.requests.size)

            fake.gate!!.complete(Unit)
            waitUntil("B rastreada") { c.item(b).particles?.tracking != null && !c.particleTrack.value.isTracking }
            assertNotNull("A kept its track", c.item(a).particles?.tracking)
            assertEquals(2, fake.requests.size)
            assertEquals(0.7f, fake.requests[1].seedU, 0.01f)
            assertTrue(c.particleTrackQueue.value.isEmpty())

            // A queued emitter can leave the queue, and a deleted one never starts.
            fake.gate = CompletableDeferred()
            c.selectParticleEmitter(a)
            pickAndClick(c, 0.4f, 0.5f)
            waitUntil("A de novo") { c.particleTrack.value.isTracking && fake.requests.size == 3 }
            c.selectParticleEmitter(b)
            pickAndClick(c, 0.6f, 0.5f)
            waitUntil("B na fila de novo") { c.particleTrackQueue.value == listOf(b) }
            c.dropQueuedParticleTrack(b)
            assertTrue(c.particleTrackQueue.value.isEmpty())
            fake.gate!!.complete(Unit)
            waitUntil("A terminou") { !c.particleTrack.value.isTracking }
            Thread.sleep(300L)
            assertEquals("B left the queue: no request", 3, fake.requests.size)
        }
    }

    /**
     * XSEAM-3 and XSEAM-2 with another AI feature: a pick click stops the Luz 3D analysis, whose panel used to stay
     * "analysing" forever; its Cancelar then killed the particle track. Now the stopped panel leaves the busy state,
     * each Cancelar stops its own job, and Luz 3D starting over a track says the track stopped.
     */
    @Test
    fun aiJobsStoppedByAnotherOneLeaveTheirPanelsAndSayWhy() {
        val fake = FakeTracking()
        val workerGate = CompletableDeferred<Unit>()
        val workerJobs = CopyOnWriteArrayList<String>()
        val worker: suspend (AiWorkerRequest, Int, (Float, String) -> Unit) -> Result<AiWorkerResponse> = { req, _, progress ->
            workerJobs += req.jobType
            progress(0.1f, "Analisando…")
            workerGate.await()
            Result.failure(IllegalStateException("sem modelo"))
        }
        withController(fake, withImage = true, aiWorker = worker) { c, _, clip ->
            withBanners(c) { banners ->
                c.setSelection(SelectionTarget.MainClipTarget(clip!!.id))
                c.runRelightDepthAnalysis()
                waitUntil("Luz 3D analisando") { c.relightState.value.isAnalyzing && workerJobs.size == 1 }

                c.addParticleOverlay(ParticleType.FIRE)
                val a = c.particleItems().single().id
                fake.gate = CompletableDeferred()
                pickAndClick(c, 0.3f, 0.5f)
                waitUntil("rastreamento") { c.particleTrack.value.isTracking && fake.requests.size == 1 }
                waitUntil("painel da Luz 3D livre") { !c.relightState.value.isAnalyzing }
                assertEquals("Interrompido", c.relightState.value.stageText)
                assertTrue(banners.toString(), banners.any { it == "Análise da Luz 3D: parou porque outra IA começou." })

                // The Luz 3D card's Cancelar only concerns Luz 3D: the track keeps running.
                c.cancelAiJob(AiFeature.RELIGHT)
                Thread.sleep(150L)
                assertTrue(c.particleTrack.value.isTracking)

                // Luz 3D started over a running track: the track stops and says so.
                c.runRelightDepthAnalysis()
                waitUntil("Luz 3D de novo") { c.relightState.value.isAnalyzing && workerJobs.size == 2 }
                assertFalse(c.particleTrack.value.isTracking)
                assertEquals(DesktopEditorController.TRACK_INTERRUPTED, c.particleTrack.value.lastError)
                assertEquals(a, c.particleTrack.value.emitterId)
                assertTrue(banners.toString(), banners.any { it == "Rastreamento da partícula interrompido: outra IA começou." })
                fake.gate!!.complete(Unit)
                Thread.sleep(200L)
                assertNull(c.item(a).particles?.tracking)

                // Its own Cancelar stops Luz 3D; the ending job does not overwrite "Cancelado".
                c.cancelAiJob(AiFeature.RELIGHT)
                assertFalse(c.relightState.value.isAnalyzing)
                Thread.sleep(200L)
                assertEquals("Cancelado", c.relightState.value.stageText)

                // Re-running the same feature replaces its job without leaving the panel idle.
                c.runRelightDepthAnalysis()
                waitUntil("terceira análise") { workerJobs.size == 3 && c.relightState.value.isAnalyzing }
                c.runRelightDepthAnalysis()
                waitUntil("quarta análise") { workerJobs.size == 4 }
                Thread.sleep(200L)
                assertTrue("the newer analysis owns the panel", c.relightState.value.isAnalyzing)
                workerGate.complete(Unit)
                waitUntil("fim") { !c.relightState.value.isAnalyzing }
                assertEquals("sem modelo", c.relightState.value.lastError)
            }
        }
    }

    /**
     * XSEAM-5: a 5 s emitter on a 3-minute clip made the tracker read the whole clip at 10 fps. On a long clip the job
     * now covers the emitter's window (plus slack and the clicked frame) at full rate; a short clip is tracked whole.
     */
    @Test
    fun aLongClipIsTrackedAroundTheEmitterOnly() {
        fun video(durMs: Long) = MainClip(
            uriString = "/tmp/longo.mp4", displayName = "Longo", kind = MediaKind.VIDEO,
            sourceDurationMs = durMs, trimStartMs = 0L, trimEndMs = durMs
        )
        fun emitter(startMs: Long, durMs: Long) = OverlayItem(
            type = OverlayType.PARTICLES, displayName = "Fogo", startMs = startMs,
            sourceDurationMs = durMs, trimStartMs = 0L, trimEndMs = durMs
        )
        fun picked(clip: MainClip, seedMs: Long) = PickedTarget(
            clipId = clip.id, isOverlay = false, uri = clip.uriString, sourceU = 0.5f, sourceV = 0.5f,
            sourceTimeMs = seedMs, trimStartMs = clip.trimStartMs, trimEndMs = clip.trimEndMs
        )
        val long = video(180_000L)
        val st = ProjectState(projectName = "longo", mainClips = listOf(long))
        assertEquals(57_000L to 68_000L, particleTrackSourceRange(st, emitter(60_000L, 5_000L), picked(long, 61_000L)))
        // The clicked frame is always inside, even away from the emitter.
        assertEquals(55_000L to 75_000L, particleTrackSourceRange(st, emitter(60_000L, 5_000L), picked(long, 70_000L)))
        // A long emitter gets half its span of slack on each side, within the clip.
        assertEquals(0L to 110_000L, particleTrackSourceRange(st, emitter(20_000L, 60_000L), picked(long, 30_000L)))
        // A trimmed clip later on the timeline maps project time to its own media time.
        val cut = long.copy(trimStartMs = 100_000L, trimEndMs = 180_000L)
        val intro = video(10_000L)
        val two = ProjectState(projectName = "dois", mainClips = listOf(intro, cut))
        assertEquals(117_000L to 128_000L, particleTrackSourceRange(two, emitter(30_000L, 5_000L), picked(cut, 121_000L)))
        // Up to a minute, the whole clip (the tracker keeps its full rate there).
        val short = video(TRACK_FULL_RATE_MAX_MS_FOR_TEST)
        val st2 = ProjectState(projectName = "curto", mainClips = listOf(short))
        assertEquals(0L to TRACK_FULL_RATE_MAX_MS_FOR_TEST, particleTrackSourceRange(st2, emitter(10_000L, 5_000L), picked(short, 11_000L)))
    }

    /** E2E-7: adding an emitter searches the frame on screen in the background, so pick mode shows the hand at once. */
    @Test
    fun aNewEmitterPrefetchesTheHandsOfTheFrameOnScreen() {
        val fake = FakeTracking().apply { hands = listOf(syntheticHand()) }
        withController(fake, withImage = true) { c, _, _ ->
            c.addParticleOverlay(ParticleType.FIRE)
            waitUntil("busca em segundo plano") { fake.detectCalls.size == 1 }
            Thread.sleep(100L)
            c.beginParticleTargetPick()
            waitUntil("mão na escolha") { c.particleHands.value.handCount == 1 && !c.particleHands.value.searching }
            assertEquals("the pick reused the background search", 1, fake.detectCalls.size)
        }
    }


    /**
     * XSEAM-4: the handle (and the compositor, same pose) jumped to the canvas centre as soon as the tracked clip left
     * the screen: when the next clip starts, after the tracked clip is deleted, and for a copy placed past the clip.
     * It now waits where the object was last seen.
     */
    @Test
    fun aTrackedEmitterStaysWhereItsClipLeftTheScreen() {
        val fake = FakeTracking()
        withController(fake) { c, dir, _ ->
            val clips = listOf(3_000L to Color(30, 30, 38), 4_000L to Color(38, 30, 30)).mapIndexed { i, (d, rgb) ->
                MainClip(
                    uriString = photo(dir, "clip$i.png", rgb = rgb).absolutePath, displayName = "Clipe $i", kind = MediaKind.IMAGE,
                    sourceDurationMs = d, trimStartMs = 0L, trimEndMs = d
                )
            }
            c.openWith(ProjectState(projectName = "Fora", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = clips))
            c.seekTo(1_000L)
            c.addParticleOverlay(ParticleType.ENERGY)
            val id = c.particleItems().single().id
            pickAndClick(c, 0.25f, 0.5f)
            waitUntil("rastreado") { !c.particleTrack.value.isTracking && c.item(id).particles?.tracking != null }
            fun handleAt(t: Long, itemId: String = id): ParticleEmitterHandle {
                c.seekTo(t)
                return c.particleEmitterHandles(1920, 1080).single { it.itemId == itemId }
            }
            val before = handleAt(2_950L)
            assertTrue(before.onTarget)
            val after = handleAt(3_050L)
            assertFalse(after.onTarget)
            assertTrue("salto de ${hypot(after.x - before.x, after.y - before.y)} px", hypot(after.x - before.x, after.y - before.y) < 60f)

            // A copy placed right after the emitter (past clip A) holds the same spot.
            c.selectParticleEmitter(id)
            c.duplicateSelected()
            val copy = c.particleItems().single { it.id != id }
            val held = handleAt(c.projectState.value.effectiveEndMs(copy) - 100L, copy.id)
            assertTrue("cópia em (${held.x}, ${held.y})", hypot(held.x - after.x, held.y - after.y) < 60f)

            // Clip A deleted: "a partícula fica parada na posição dela", not at the canvas centre.
            c.setSelection(SelectionTarget.MainClipTarget(clips[0].id))
            c.deleteSelected()
            val gone = handleAt(1_500L)
            assertFalse(gone.onTarget)
            assertTrue("após apagar o clipe: (${gone.x}, ${gone.y})", hypot(gone.x - 960f, gone.y - 540f) > 200f)
        }
    }


    /** E2E-9: the arrow keys stepped 33 ms on a 25 fps clip; they now step one real frame (40 ms). */
    @Test
    fun arrowStepsFollowTheClipFrameRate() = withController { c, dir, _ ->
        val clip25 = File(dir, "c25.mp4")
        val p = ProcessBuilder(
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-f", "lavfi", "-i", "color=c=gray:s=160x90:r=25:d=1",
            "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", clip25.absolutePath
        ).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        assertEquals(0, p.waitFor())
        val clip = MainClip(uriString = clip25.absolutePath, displayName = "c25", kind = MediaKind.VIDEO, sourceDurationMs = 1_000L, trimStartMs = 0L, trimEndMs = 1_000L)
        c.openWith(ProjectState(projectName = "Passos", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(clip)))
        c.frameStepMsAt(c.projectState.value, 0L)
        waitUntil("taxa de quadros medida") { abs(c.frameStepMsAt(c.projectState.value, 0L) - 40.0) < 0.5 }
        c.seekTo(200L)
        c.stepFrame(1)
        assertEquals(240L, c.projectState.value.playheadMs)
        c.stepFrame(-2)
        assertEquals(160L, c.projectState.value.playheadMs)
    }

}

private const val TRACK_FULL_RATE_MAX_MS_FOR_TEST = 60_000L
