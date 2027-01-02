package com.edipro.desktop.ai

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.videoeditor.model.ParticleTrackMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [DesktopParticleTracker] through the real isolated worker JVM: end to end results, the quick hand detection, and
 * cancellation killing the worker and its FFmpeg.
 */
class DesktopParticleTrackerWorkerTest {

    private lateinit var tmp: File
    private lateinit var tracker: DesktopParticleTracker

    @Before
    fun setUp() {
        assertTrue("O FFmpeg precisa estar instalado para os testes de rastreamento", DesktopMediaEngine.isFfmpegAvailable)
        tmp = Files.createTempDirectory("edipro-tracker-worker").toFile()
        tracker = DesktopParticleTracker(DesktopModelManager(File(tmp, "models")))
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    @Test
    fun detectHandsRunsInAQuickWorker() = runBlocking {
        val photo = resourceFile("hands/pointing_up.jpg")
        val t0 = System.nanoTime()
        val hands = tracker.detectHands(photo.absolutePath, isVideo = false, sourceMs = 0L).getOrThrow()
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("detectHands no processo isolado (com a partida da JVM): $ms ms")
        assertEquals(1, hands.size)
        val hand = hands.single()
        assertEquals(true, hand.isRight)
        assertTrue(hand.score > 0.9f)
        assertEquals(42, hand.landmarksUv.size)
        assertEquals(170.65f / 358f, hand.landmarksUv[16], 3f / 358f)
        assertEquals(73.76f / 376f, hand.landmarksUv[17], 3f / 376f)
        assertTrue("detecção lenta demais: $ms ms", ms < 15_000)

        val missing = tracker.detectHands(File(tmp, "nao_existe.jpg").absolutePath, isVideo = false, sourceMs = 0L)
        assertTrue(missing.isFailure)
    }

    @Test
    fun trackRunsEndToEndInTheWorker() = runBlocking {
        val clip = File(tmp, "box.mp4")
        ffmpeg(
            "-f", "lavfi", "-i", "color=c=black:s=640x360:r=30:d=3",
            "-f", "lavfi", "-i", "color=c=white:s=60x60:r=30:d=3",
            "-filter_complex", "[0:v][1:v]overlay=x='40+150*t':y=150:eval=frame,format=yuv420p",
            "-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", "-g", "30", clip.absolutePath
        )
        val stages = ArrayList<String>()
        val data = tracker.track(
            ParticleTrackRequest(
                sourceFilePath = "file://${clip.absolutePath}",
                isVideo = true,
                targetClipId = "clip-1",
                targetUri = "file://${clip.absolutePath}",
                targetIsOverlay = true,
                rangeStartMs = 1_000L,
                rangeEndMs = 2_500L,
                seedSourceMs = 1_500L,
                seedU = (70f + 150f * 1.5f) / 640f,
                seedV = 0.5f
            )
        ) { _, stage -> synchronized(stages) { stages.add(stage) } }.getOrThrow()
        assertEquals(ParticleTrackMode.OBJECT, data.mode)
        assertEquals("clip-1", data.targetClipId)
        assertEquals("file://${clip.absolutePath}", data.targetUri)
        assertTrue(data.targetIsOverlay)
        assertEquals(640, data.frameWidth)
        assertEquals(360, data.frameHeight)
        assertEquals(45, data.points.size)
        assertEquals(1_000L, data.points.first().sourceTimeMs)
        assertEquals(2_467L, data.points.last().sourceTimeMs)
        assertEquals(1_500L, data.points.single { it.confidence == 1f }.sourceTimeMs)
        for (p in data.points) {
            assertEquals(70f + 150f * p.sourceTimeMs / 1000f, p.x * 640f, 0.03f * 640f)
        }
        assertTrue(synchronized(stages) { stages.any { it.startsWith("Rastreando objeto…") } })
    }

    @Test
    fun cancellingATrackJobKillsTheWorkerAndItsFfmpeg() = runBlocking {
        val clip = File(tmp, "long.mp4")
        ffmpeg(
            "-f", "lavfi", "-i", "testsrc2=size=480x270:rate=30:duration=40",
            "-c:v", "libx264", "-preset", "ultrafast", "-crf", "30", "-g", "60", clip.absolutePath
        )
        val tracking = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            tracker.track(
                ParticleTrackRequest(
                    sourceFilePath = clip.absolutePath,
                    isVideo = true,
                    targetClipId = "long",
                    targetUri = "file://${clip.absolutePath}",
                    targetIsOverlay = false,
                    rangeStartMs = 0L,
                    rangeEndMs = 40_000L,
                    seedSourceMs = 500L,
                    seedU = 0.5f,
                    seedV = 0.5f,
                    modeHint = ParticleTrackModeHint.OBJECT
                )
            ) { _, stage -> if (stage.startsWith("Rastreando")) tracking.complete(Unit) }
        }
        withTimeout(60_000L) { tracking.await() }

        // The command line itself is cut at 4 KB by the OS view (the class path is long): look for the java executable.
        val worker = ProcessHandle.current().children()
            .filter { it.info().command().orElse("").endsWith("/java") }
            .findFirst().orElse(null)
        assertNotNull("o rastreamento deve rodar num processo isolado", worker)
        val tree = listOf(worker!!) + worker.descendants().toList()
        assertTrue("o processo isolado lê o vídeo com o FFmpeg", tree.any { it.info().command().orElse("").endsWith("ffmpeg") })

        val t0 = System.nanoTime()
        job.cancelAndJoin()
        val cancelMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("o cancelamento demorou $cancelMs ms", cancelMs < 2_000)

        val deadline = System.nanoTime() + 2_000_000_000L
        while (tree.any { it.isAlive } && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue("processos vivos após cancelar: ${tree.filter { it.isAlive }.map { it.info().command().orElse("?") }}", tree.none { it.isAlive })
    }

    private fun resourceFile(path: String): File {
        val out = File(tmp, path.substringAfterLast('/'))
        if (!out.isFile) {
            val stream = javaClass.classLoader.getResourceAsStream(path)
            assertNotNull("recurso de teste ausente: $path", stream)
            stream!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        return out
    }

    private fun ffmpeg(vararg args: String) {
        val p = ProcessBuilder(listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y") + args)
            .redirectErrorStream(true)
            .start()
        val log = p.inputStream.bufferedReader().readText()
        assertEquals("ffmpeg falhou: $log", 0, p.waitFor())
    }
}
