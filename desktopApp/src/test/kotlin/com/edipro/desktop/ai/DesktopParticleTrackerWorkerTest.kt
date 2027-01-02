package com.edipro.desktop.ai

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.videoeditor.model.ParticleTrackMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [DesktopParticleTracker] through the real isolated worker JVMs: end to end results, the warm hand-detection worker,
 * cancellation killing the worker and its FFmpeg, and workers ending when the app that started them dies.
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
        runBlocking { DesktopParticleTracker.warmHands.stop() }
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

        // The next call goes to the same warm worker: no JVM start, no model loading.
        val t1 = System.nanoTime()
        val again = tracker.detectHands(photo.absolutePath, isVideo = false, sourceMs = 0L).getOrThrow()
        val warmMs = (System.nanoTime() - t1) / 1_000_000
        println("detectHands no processo já aquecido: $warmMs ms")
        assertEquals(1, again.size)
        assertEquals(hand.landmarksUv[16], again.single().landmarksUv[16], 1e-6f)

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
        // Frame 74 is at 2466.67 ms: times are whole milliseconds rounded down, like the export's frame times.
        assertEquals(2_466L, data.points.last().sourceTimeMs)
        assertEquals(1_500L, data.points.single { it.confidence == 1f }.sourceTimeMs)
        for (p in data.points) {
            assertEquals(70f + 150f * p.sourceTimeMs / 1000f, p.x * 640f, 0.03f * 640f)
        }
        assertTrue(synchronized(stages) { stages.any { it.startsWith("Rastreando objeto…") } })
    }

    @Test
    fun cancellingATrackJobKillsTheWorkerAndItsFfmpeg() = runBlocking {
        val clip = longClip()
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

        // The command line itself is cut at 4 KB by the OS view (the class path is long): look for the java executable
        // that reads the video with FFmpeg (the warm hand-detection worker of another test may be running too).
        val worker = ProcessHandle.current().children()
            .filter { it.info().command().orElse("").endsWith("/java") }
            .filter { w -> w.descendants().anyMatch { it.info().command().orElse("").endsWith("ffmpeg") } }
            .findFirst().orElse(null)
        assertNotNull("o rastreamento deve rodar num processo isolado que lê o vídeo com o FFmpeg", worker)
        val tree = listOf(worker!!) + worker.descendants().toList()

        val t0 = System.nanoTime()
        job.cancelAndJoin()
        val cancelMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("o cancelamento demorou $cancelMs ms", cancelMs < 2_000)

        val deadline = System.nanoTime() + 2_000_000_000L
        while (tree.any { it.isAlive } && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue("processos vivos após cancelar: ${tree.filter { it.isAlive }.map { it.info().command().orElse("?") }}", tree.none { it.isAlive })
    }

    @Test
    fun theWarmHandWorkerIsReusedAndNeverMixesUpAnswers() = runBlocking {
        val warm = WarmAiWorker(DesktopAiWorkerMain.JOB_HANDS_SERVER, 512, emptyList(), idleExitMs = 1_500L)
        try {
            fun request(file: File) = AiWorkerRequest(
                jobType = DesktopAiWorkerMain.JOB_DETECT_HANDS,
                resultFilePath = "",
                sourceFilePath = file.absolutePath,
                isVideo = false,
                trackSeedSourceMs = 0L
            )
            fun since(t0: Long) = (System.nanoTime() - t0) / 1_000_000
            val oneHand = resourceFile("hands/pointing_up.jpg")
            val twoHands = resourceFile("hands/right_hands.jpg")

            var t0 = System.nanoTime()
            val first = warm.run(request(oneHand), 30_000L)!!.getOrThrow()
            val coldMs = since(t0)
            val pid = warm.workerPid()
            assertNotNull(pid)
            assertEquals(1, first.handScores.size)
            t0 = System.nanoTime()
            val second = warm.run(request(twoHands), 30_000L)!!.getOrThrow()
            val warmMs = since(t0)
            println("processo de mãos aquecido: primeira chamada $coldMs ms, a seguinte $warmMs ms")
            assertEquals(2, second.handScores.size)
            assertEquals(720, second.handFrameW)
            assertEquals("o mesmo processo atende as chamadas seguintes", pid, warm.workerPid())
            assertTrue("a chamada seguinte pula a partida da JVM ($warmMs ms, a primeira $coldMs ms)", warmMs < coldMs)

            // A cancelled call returns at once, and its late answer never reaches the next call.
            val cancelled = launch(Dispatchers.Default) { warm.run(request(twoHands), 30_000L) }
            delay(20L)
            t0 = System.nanoTime()
            cancelled.cancelAndJoin()
            assertTrue("o cancelamento demorou ${since(t0)} ms", since(t0) < 500L)
            val third = warm.run(request(oneHand), 30_000L)!!.getOrThrow()
            assertEquals(1, third.handScores.size)
            assertEquals(358, third.handFrameW)
            assertEquals(pid, warm.workerPid())

            // A request it does not serve gets a clear answer, and the worker stays.
            val wrong = warm.run(request(oneHand).copy(jobType = DesktopAiWorkerMain.JOB_TRACK), 30_000L)!!
            assertEquals("Pedido inválido para a busca de mãos.", wrong.exceptionOrNull()?.message)
            assertEquals(pid, warm.workerPid())

            // Without calls it leaves by itself; the next call starts a new one.
            val handle = ProcessHandle.of(pid!!).orElse(null)
            val deadline = System.nanoTime() + 10_000_000_000L
            while (handle != null && handle.isAlive && System.nanoTime() < deadline) Thread.sleep(50L)
            assertFalse("o processo aquecido deve sair depois de um tempo sem chamadas", handle?.isAlive == true)
            val again = warm.run(request(oneHand), 30_000L)!!.getOrThrow()
            assertEquals(1, again.handScores.size)
            assertNotEquals(pid, warm.workerPid())
        } finally {
            warm.stop()
        }
    }

    @Test
    fun aWorkerEndsWithItsFfmpegWhenTheAppThatStartedItDies() {
        // A long tracking job whose app is killed (a crash): the worker and its FFmpeg must not keep running on their own.
        val clip = longClip()
        val job = File(tmp, "job.json")
        val request = AiWorkerRequest(
            jobType = DesktopAiWorkerMain.JOB_TRACK,
            resultFilePath = File(tmp, "result.json").absolutePath,
            clipId = "long",
            sourceFilePath = clip.absolutePath,
            trimStartMs = 0L,
            trimEndMs = 40_000L,
            trackModeHintName = ParticleTrackModeHint.OBJECT.name,
            trackSeedSourceMs = 500L
        )
        job.writeText(DesktopAiWorkerMain.json.encodeToString(AiWorkerRequest.serializer(), request))
        val cmd = DesktopAiWorkerClient.workerCommand(job, 1024, emptyList())
        assertNotNull(cmd)
        // The "app": a shell that starts the worker and waits for it.
        val app = ProcessBuilder(listOf("bash", "-c", "\"\$@\" & wait", "bash") + cmd!!)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        var tree: List<ProcessHandle> = emptyList()
        try {
            val deadline = System.nanoTime() + 60_000_000_000L
            while (tree.isEmpty() && System.nanoTime() < deadline) {
                val worker = app.toHandle().children()
                    .filter { it.info().command().orElse("").endsWith("/java") }
                    .findFirst().orElse(null)
                if (worker != null) {
                    val all = listOf(worker) + worker.descendants().toList()
                    if (all.any { it.info().command().orElse("").endsWith("ffmpeg") }) tree = all
                }
                if (tree.isEmpty()) Thread.sleep(50L)
            }
            assertTrue("o processo isolado não começou a ler o vídeo", tree.isNotEmpty())

            app.destroyForcibly()
            val gone = System.nanoTime() + 5_000_000_000L
            while (tree.any { it.isAlive } && System.nanoTime() < gone) Thread.sleep(50L)
            assertTrue(
                "processos vivos depois que o app morreu: ${tree.filter { it.isAlive }.map { it.info().command().orElse("?") }}",
                tree.none { it.isAlive }
            )
        } finally {
            app.destroyForcibly()
            tree.forEach { it.destroyForcibly() }
        }
    }

    /** 40 s of FFmpeg's moving test pattern (480x270, 30 fps). */
    private fun longClip(): File {
        val clip = File(tmp, "long.mp4")
        if (!clip.isFile) {
            ffmpeg(
                "-f", "lavfi", "-i", "testsrc2=size=480x270:rate=30:duration=40",
                "-c:v", "libx264", "-preset", "ultrafast", "-crf", "30", "-g", "60", clip.absolutePath
            )
        }
        return clip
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
