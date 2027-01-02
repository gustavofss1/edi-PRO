package com.edipro.desktop.ai

import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.videoeditor.ai.HandTrackMath
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Particle tracking ("Travar em mão/objeto") run in-process: worker protocol, the FFmpeg frame stream, OBJECT and HAND
 * tracking on synthetic clips with a known motion, and hand detection on real photos (MediaPipe test images).
 */
class DesktopParticleTrackingTest {

    private lateinit var tmp: File
    private lateinit var engine: DesktopParticleTrackEngine

    @Before
    fun setUp() {
        assertTrue("O FFmpeg precisa estar instalado para os testes de rastreamento", DesktopMediaEngine.isFfmpegAvailable)
        tmp = Files.createTempDirectory("edipro-track-test").toFile()
        engine = DesktopParticleTrackEngine(DesktopModelManager(File(tmp, "models")), workRoot = File(tmp, "work"))
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    // ------------------------------------------------------------------------------------------------
    // Protocol
    // ------------------------------------------------------------------------------------------------

    @Test
    fun trackAndHandsProtocolRoundTripsThroughJson() {
        val json = DesktopAiWorkerMain.json
        val req = AiWorkerRequest(
            jobType = DesktopAiWorkerMain.JOB_TRACK,
            resultFilePath = "/tmp/res.json",
            clipId = "clip-7",
            sourceFilePath = "/videos/mão.mp4",
            isVideo = true,
            trimStartMs = 1_250L,
            trimEndMs = 9_875L,
            trackModeHintName = ParticleTrackModeHint.HAND.name,
            trackSeedU = 0.3125f,
            trackSeedV = 0.6875f,
            trackSeedSourceMs = 4_321L,
            trackTargetUri = "file:///videos/mão.mp4",
            trackTargetIsOverlay = true,
            trackMaxFps = 24,
            trackMaxFrames = 900,
            trackMaxDim = 480
        )
        assertEquals(req, json.decodeFromString(AiWorkerRequest.serializer(), json.encodeToString(AiWorkerRequest.serializer(), req)))

        // A job file written before these fields existed still decodes, with the defaults.
        val old = json.decodeFromString(AiWorkerRequest.serializer(), """{"jobType":"TRACK","resultFilePath":"/r.json","clipId":"c"}""")
        assertEquals("AUTO", old.trackModeHintName)
        assertEquals(-1L, old.trackSeedSourceMs)
        assertEquals(DesktopParticleTrackEngine.DEFAULT_MAX_FPS, old.trackMaxFps)
        assertEquals(DesktopParticleTrackEngine.DEFAULT_MAX_FRAMES, old.trackMaxFrames)
        assertEquals(DesktopParticleTrackEngine.DEFAULT_MAX_DIM, old.trackMaxDim)

        val data = ParticleTrackData(
            targetClipId = "clip-7",
            targetIsOverlay = true,
            targetUri = "file:///videos/mão.mp4",
            frameWidth = 640,
            frameHeight = 360,
            mode = ParticleTrackMode.HAND,
            anchor = ParticleAnchor.INDEX_TIP,
            referenceSize = 0.4375f,
            points = listOf(
                ParticleTrackPoint(1_250L, 0.1f, 0.2f, 0.43f, -12.5f, 0.75f),
                ParticleTrackPoint(1_283L, 0.11f, 0.21f, 0.4375f, -11f, 1f),
                ParticleTrackPoint(1_317L, 0.125f, 0.23f, 0.44f, 170f, 0f)
            ),
            followScale = true,
            followRotation = false
        )
        val resp = DesktopAiWorkerMain.trackResponse(data, foundFrames = 2, totalFrames = 3)
        val respBack = json.decodeFromString(AiWorkerResponse.serializer(), json.encodeToString(AiWorkerResponse.serializer(), resp))
        assertEquals(2, respBack.trackFoundFrames)
        assertEquals(3, respBack.trackTotalFrames)
        assertEquals(data, DesktopAiWorkerClient.toParticleTrackData(respBack))

        // Unsorted and uneven lists: sorted by time and cut to the shortest list; unknown enum names fall back.
        val messy = AiWorkerResponse(
            success = true,
            trackTargetClipId = "c",
            trackModeName = "???",
            trackAnchorName = "",
            trackTimesMs = listOf(300L, 100L, 200L, 400L),
            trackX = listOf(0.3f, 0.1f, 0.2f),
            trackY = listOf(0.5f, 0.5f, 0.5f),
            trackSize = listOf(0.1f, 0.1f, 0.1f),
            trackAngleDeg = listOf(0f, 0f, 0f),
            trackConf = listOf(1f, 0.5f, 0.5f)
        )
        val messyData = DesktopAiWorkerClient.toParticleTrackData(messy)
        assertEquals(listOf(100L, 200L, 300L), messyData.points.map { it.sourceTimeMs })
        assertEquals(ParticleTrackMode.OBJECT, messyData.mode)
        assertEquals(ParticleAnchor.POINT, messyData.anchor)
        assertNull(messyData.targetUri)

        val lm1 = FloatArray(42) { it / 100f }
        val lm2 = FloatArray(42) { 1f - it / 100f }
        val hands = AiWorkerResponse(
            success = true,
            handFrameW = 960,
            handFrameH = 540,
            handScores = listOf(0.98f, 0.61f, 0.7f),
            handRightProbs = listOf(0.93f, 0.5f, 0.05f),
            handLandmarksUv = (lm1.toList() + lm2.toList() + lm1.toList()).plus(0.5f)
        )
        val handsBack = json.decodeFromString(AiWorkerResponse.serializer(), json.encodeToString(AiWorkerResponse.serializer(), hands))
        val detected = DesktopAiWorkerClient.toDetectedHands(handsBack)
        assertEquals(3, detected.size)
        assertEquals(0.98f, detected[0].score, 0f)
        assertEquals(true, detected[0].isRight)
        assertNull("50% is not a handedness", detected[1].isRight)
        assertEquals(false, detected[2].isRight)
        assertTrue(lm1.contentEquals(detected[0].landmarksUv))
        assertTrue(lm2.contentEquals(detected[1].landmarksUv))

        // Fields a newer worker might add are ignored.
        val future = json.decodeFromString(AiWorkerResponse.serializer(), """{"success":true,"trackX":[0.5],"somethingNew":42}""")
        assertEquals(listOf(0.5f), future.trackX)
    }

    // ------------------------------------------------------------------------------------------------
    // Frames
    // ------------------------------------------------------------------------------------------------

    @Test
    fun frameStreamReportsTheExactTimeOfEveryFrame() {
        // Each frame carries its own index in its brightness: 16 + 7 * (n mod 30).
        for ((srcFps, maxFps) in listOf(24 to 30, 60 to 30, 30 to 12)) {
            val clip = File(tmp, "index_$srcFps.mp4")
            ffmpeg(
                "-f", "lavfi", "-i", "color=c=black:s=160x90:r=$srcFps:d=4,format=yuv420p,geq=lum='16+7*mod(N\\,30)':cb=128:cr=128",
                "-c:v", "libx264", "-qp", "0", "-g", "48", clip.absolutePath
            )
            val frames = ArrayList<AnalysisFrame>()
            val startMs = 1_230L
            val code = FfmpegFrameStream.open(clip, startMs, 1_800L, maxFps, 640).use { stream ->
                while (true) frames.add(stream.next() ?: break)
                stream.finish()
            }
            assertEquals("FFmpeg ($srcFps fps) terminou com erro", 0, code)
            // Source frames kept: the first one at or after the start, then each at least 0.85 / maxFps s after the last.
            val kept = ArrayList<Long>()
            for (k in 0 until 4 * srcFps) {
                val t = k * 1000.0 / srcFps
                if (t < startMs - 0.5 || t >= startMs + 1_800.0) continue
                // Times are whole milliseconds rounded down from the exact presentation time.
                if (kept.isEmpty() || t - kept.last() >= 850.0 / maxFps) kept.add(k * 1000L / srcFps)
            }
            // FFmpeg counts the duration from the first kept frame, so one more source frame may follow the window.
            val inWindow = frames.filter { it.timeMs < startMs + 1_800L }
            assertEquals("tempos dos quadros ($srcFps fps, no máximo $maxFps)", kept, inWindow.map { it.timeMs })
            assertTrue(frames.size - inWindow.size <= 1)
            frames.drop(inWindow.size).forEach { assertTrue(it.timeMs < startMs + 1_800L + 1_000L / srcFps + 1) }
            for (f in frames) {
                val red = (f.argb[45 * 160 + 80] shr 16) and 0xFF
                val contentIndex = (red / (7f * 255f / 219f)).roundToInt() % 30
                val timeIndex = (f.timeMs * srcFps / 1000.0).roundToInt() % 30
                assertEquals("o quadro de ${f.timeMs} ms ($srcFps fps) é outro", timeIndex, contentIndex)
            }
        }
    }

    @Test
    fun frameTimesUseExactTimeBaseArithmetic() {
        val tb15360 = longArrayOf(1L, 15_360L)
        assertEquals(33L, FfmpegFrameStream.ticksToFloorMs(512L, tb15360))
        // 30 fps past 1000 s: the pts_time FFmpeg prints (6 significant digits) would say 1000.07 s.
        assertEquals(1_000_066L, FfmpegFrameStream.ticksToFloorMs(30_002L * 512L, tb15360))
        // Phone videos (1/600 s ticks): FFmpeg rounds a time to the nearest tick.
        val tb600 = longArrayOf(1L, 600L)
        assertEquals(920L, FfmpegFrameStream.msToNearestTicks(1_534L, tb600))
        assertEquals(921L, FfmpegFrameStream.msToNearestTicks(1_535L, tb600))
        assertEquals(740L, FfmpegFrameStream.rangeStartTicks(1_234L, tb600))
        assertEquals(742L, FfmpegFrameStream.rangeStartTicks(1_236L, tb600))
        val ntsc = longArrayOf(1_001L, 30_000L)
        assertEquals(30L, FfmpegFrameStream.msToNearestTicks(1_000L, ntsc))
        assertEquals(1_001L, FfmpegFrameStream.ticksToFloorMs(30L, ntsc))
    }

    @Test
    fun theStreamFindsTheFrameTheEditorShowsAtATime() {
        // 30 fps in 1/600 s ticks, like phone videos: which frame a time shows depends on FFmpeg's rounding to the tick,
        // of the time and of the range start. Each frame carries its index in its brightness.
        val clip = File(tmp, "tb600.mp4")
        ffmpeg(
            "-f", "lavfi", "-i", "color=c=black:s=160x90:r=30:d=3,format=yuv420p,geq=lum='16+7*mod(N\\,30)':cb=128:cr=128",
            "-c:v", "libx264", "-qp", "0", "-g", "30", "-video_track_timescale", "600", clip.absolutePath
        )
        fun indexOf(rgb: Int): Int = (((rgb shr 16) and 0xFF) / (7f * 255f / 219f)).roundToInt() % 30
        val times = listOf(1_499L, 1_500L, 1_501L, 1_533L, 1_534L, 1_535L, 1_566L, 1_567L, 1_600L, 1_601L, 2_000L, 2_001L)
        val shown = times.associateWith { t ->
            val image = DesktopMediaEngine.extractVideoFrame(clip, t, 160)
            assertNotNull("o editor não leu o quadro de $t ms", image)
            indexOf(image!!.getRGB(image.width / 2, image.height / 2))
        }
        for (startMs in listOf(1_234L, 1_236L)) {
            val frames = ArrayList<AnalysisFrame>()
            FfmpegFrameStream.open(clip, startMs, 1_200L, 30, 640).use { stream ->
                while (true) frames.add(stream.next() ?: break)
                assertEquals(0, stream.finish())
                for (t in times) {
                    val picked = frames.first { stream.isAtOrAfter(it, t) }
                    assertEquals("início em $startMs ms, quadro mostrado em $t ms", shown[t], indexOf(picked.argb[45 * 160 + 80]))
                }
            }
        }
    }

    @Test
    fun theClickedFrameIsTheFrameTheEditorShows() = runBlocking {
        // A textured 80x80 box (black border) slides 8 px per frame at 30 fps, or 4 px per frame at 60 fps with one tick
        // per frame (there the frame shown is often before the click time). Each click lands on the box where the editor
        // shows it, with an analysis rate below the clip's: the track must start on that very frame.
        val texture = BufferedImage(80, 80, BufferedImage.TYPE_INT_RGB)
        val rnd = java.util.Random(7)
        for (by in 0 until 20) for (bx in 0 until 20) {
            val v = if (rnd.nextBoolean()) 30 + rnd.nextInt(60) else 170 + rnd.nextInt(80)
            for (y in 0 until 4) for (x in 0 until 4) texture.setRGB(bx * 4 + x, by * 4 + y, (v shl 16) or (v shl 8) or v)
        }
        for (i in 0 until 80) for (e in listOf(0, 1, 78, 79)) {
            texture.setRGB(i, e, 0)
            texture.setRGB(e, i, 0)
        }
        val png = File(tmp, "texture.png").also { ImageIO.write(texture, "png", it) }
        fun slidingBox(name: String, fps: Int, step: Int, extra: List<String>): File {
            val clip = File(tmp, name)
            ffmpeg(
                *(listOf(
                    "-f", "lavfi", "-i", "color=c=gray:s=640x360:r=$fps:d=2",
                    "-loop", "1", "-framerate", "$fps", "-i", png.absolutePath,
                    "-filter_complex", "[0:v][1:v]overlay=x='40+$step*n':y=140:shortest=1,format=yuv420p",
                    "-c:v", "libx264", "-preset", "ultrafast", "-qp", "0"
                ) + extra + clip.absolutePath).toTypedArray()
            )
            return clip
        }
        val box30 = slidingBox("box30.mp4", 30, 8, emptyList())
        val box60 = slidingBox("box60.mp4", 60, 4, listOf("-bf", "0", "-video_track_timescale", "60"))
        class Case(val clip: File, val fps: Int, val step: Int, val clickMs: Long, val maxFps: Int)
        val cases = listOf(
            Case(box30, 30, 8, 976L, 12), Case(box30, 30, 8, 1_010L, 12), Case(box30, 30, 8, 1_010L, 30),
            Case(box60, 60, 4, 1_005L, 12), Case(box60, 60, 4, 1_024L, 12)
        )
        // Centre of the box in the frame the editor shows at a time (the same decode the preview uses).
        fun boxShownAt(clip: File, ms: Long): Float {
            val shown = DesktopMediaEngine.extractVideoFrame(clip, ms, 640)
            assertNotNull("o editor não leu o quadro de $ms ms", shown)
            val xs = (0 until shown!!.width).filter { x -> kotlin.math.abs(((shown.getRGB(x, 180) shr 8) and 0xFF) - 128) > 24 }
            return (xs.first() + xs.last() + 1) / 2f
        }
        val firstBox = mapOf(box30 to boxShownAt(box30, 0L), box60 to boxShownAt(box60, 0L))
        for (c in cases) {
            val x0 = firstBox.getValue(c.clip)
            val boxX = boxShownAt(c.clip, c.clickMs)
            val k = ((boxX - x0) / c.step).roundToInt()
            assertEquals("caixa mostrada em ${c.clickMs} ms", x0 + c.step * k, boxX, 0.75f)
            val data = engine.track(
                DesktopParticleTrackEngine.TrackRequest(
                    sourceFile = c.clip,
                    isVideo = true,
                    rangeStartMs = 0L,
                    rangeEndMs = 2_000L,
                    seedSourceMs = c.clickMs,
                    seedU = boxX / 640f,
                    seedV = 0.5f,
                    modeHint = ParticleTrackModeHint.OBJECT,
                    maxFps = c.maxFps
                )
            ) { _, _ -> }.getOrThrow().data
            val label = "${c.fps} fps, clique em ${c.clickMs} ms, análise a ${c.maxFps} fps"
            assertEquals("quadro do clique ($label)", k * 1000L / c.fps, data.points.single { it.confidence == 1f }.sourceTimeMs)
            for (p in data.points) {
                val frame = (p.sourceTimeMs * c.fps / 1000.0).roundToInt()
                assertEquals("x em ${p.sourceTimeMs} ms ($label)", x0 + c.step * frame, p.x * 640f, 1.5f)
            }
        }
    }

    // ------------------------------------------------------------------------------------------------
    // OBJECT
    // ------------------------------------------------------------------------------------------------

    @Test
    fun objectModeFollowsAMovingWhiteBox() = runBlocking {
        val clip = whiteBoxClip()
        val stages = ArrayList<String>()
        val result = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                sourceFile = clip,
                isVideo = true,
                rangeStartMs = 0L,
                rangeEndMs = 3_000L,
                seedSourceMs = 500L,
                seedU = 145f / 640f,
                seedV = 0.5f,
                targetClipId = "clip-box",
                targetUri = "file://${clip.absolutePath}"
            )
        ) { _, stage -> stages.add(stage) }.getOrThrow()
        val data = result.data
        assertEquals(ParticleTrackMode.OBJECT, data.mode)
        assertEquals(ParticleAnchor.POINT, data.anchor)
        assertEquals("clip-box", data.targetClipId)
        assertEquals("file://${clip.absolutePath}", data.targetUri)
        assertFalse(data.targetIsOverlay)
        assertEquals(640, data.frameWidth)
        assertEquals(360, data.frameHeight)
        assertTrue("tamanho de referência ${data.referenceSize}", data.referenceSize in 0.05f..0.4f)
        assertEquals(90, data.points.size)
        assertEquals(90, result.totalFrames)

        val times = data.points.map { it.sourceTimeMs }
        assertTrue("tempos crescentes", times.zipWithNext().all { (a, b) -> b > a })
        assertTrue("tempos dentro do trecho: ${times.first()}..${times.last()}", times.first() >= 0L && times.last() <= 3_000L)
        val seed = data.points.single { it.confidence == 1f }
        assertEquals(500L, seed.sourceTimeMs)
        // The real frame interval is stored, so the editor can read the track on the frame it shows.
        assertEquals(1000f / 30f, data.sourceFrameMs, 0.01f)

        val good = data.points.count { p ->
            val ex = 70f + 150f * p.sourceTimeMs / 1000f
            hypot(p.x * 640f - ex, p.y * 360f - 180f) / 640f < 0.03f
        }
        assertTrue("$good de ${data.points.size} quadros perto da caixa", good >= 0.9 * data.points.size)
        assertTrue(stages.any { it.startsWith("Rastreando objeto… ") && it.endsWith("/90") })
    }

    @Test
    fun objectModeFollowsAFineTextureThatSlidesAndTurns() = runBlocking {
        val photo = resourceFile("hands/pointing_up.jpg")
        val clip = File(tmp, "wall_turn.mp4")
        // The photo (a hand in front of a finely textured wall), scaled to 200x210, turns up to 0.25 rad around its centre
        // while it slides right 100 px/s: the 290x290 turned canvas sits at (60 + 100 t, 35).
        ffmpeg(
            "-f", "lavfi", "-i", "color=c=0x7a7a78:s=640x360:r=30:d=2.5",
            "-loop", "1", "-framerate", "30", "-i", photo.absolutePath,
            "-filter_complex",
            "[1:v]scale=200:210,setsar=1,format=rgba,rotate=a='0.25*sin(2*PI*t/2.5)':ow=290:oh=290:c=none[h];" +
                "[0:v][h]overlay=x='60+100*t':y=35:eval=frame:shortest=1,format=yuv420p",
            "-t", "2.5", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "12", "-g", "30", clip.absolutePath
        )
        // A spot of bare wall up and left of the raised finger: (45, 45) from the photo's corner, (-55, -60) from its centre.
        fun expected(ms: Long): Pair<Float, Float> {
            val a = 0.25 * sin(2 * PI * ms / 2_500.0)
            val cx = 60.0 + 100.0 * ms / 1_000.0 + 145.0
            val cy = 35.0 + 145.0
            return (cx - 55.0 * cos(a) + 60.0 * sin(a)).toFloat() to (cy - 55.0 * sin(a) - 60.0 * cos(a)).toFloat()
        }
        val (seedX, seedY) = expected(1_000L)
        val result = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                sourceFile = clip,
                isVideo = true,
                rangeStartMs = 0L,
                rangeEndMs = 2_500L,
                seedSourceMs = 1_000L,
                seedU = seedX / 640f,
                seedV = seedY / 360f,
                modeHint = ParticleTrackModeHint.OBJECT
            )
        ) { _, _ -> }.getOrThrow()
        val data = result.data
        assertEquals(ParticleTrackMode.OBJECT, data.mode)
        assertEquals(75, data.points.size)
        assertTrue("tempos crescentes", data.points.zipWithNext().all { (a, b) -> b.sourceTimeMs > a.sourceTimeMs })
        val errors = data.points.map { p ->
            val (ex, ey) = expected(p.sourceTimeMs)
            hypot(p.x * 640f - ex, p.y * 360f - ey) / 640f
        }
        assertTrue("erro máximo ${errors.max()}", errors.count { it < 0.03f } >= 0.9 * errors.size)
        assertTrue("quadros seguidos: ${result.foundFrames}", result.foundFrames >= 68)
    }

    @Test
    fun aClickOnAPlainSurfaceFailsWithAClearMessage() = runBlocking {
        val clip = whiteBoxClip()
        // Bottom right of the black frame: no hand and nothing to follow, whatever box size.
        val auto = engine.track(
            DesktopParticleTrackEngine.TrackRequest(clip, true, 0L, 3_000L, 500L, 0.9f, 0.85f)
        ) { _, _ -> }
        assertEquals(
            "Não encontrei uma mão nem detalhes para seguir neste ponto. Clique sobre a mão ou sobre um objeto com contraste.",
            auto.exceptionOrNull()?.message
        )
        val objectOnly = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                clip, true, 0L, 3_000L, 500L, 0.9f, 0.85f, modeHint = ParticleTrackModeHint.OBJECT
            )
        ) { _, _ -> }
        assertEquals("Não há detalhes para seguir neste ponto. Clique sobre um objeto com contraste.", objectOnly.exceptionOrNull()?.message)
        assertTrue("sem quadros esquecidos no disco", File(tmp, "work").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun forcedHandModeWithoutAHandFailsWithAClearMessage() = runBlocking {
        val clip = whiteBoxClip()
        val result = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                sourceFile = clip,
                isVideo = true,
                rangeStartMs = 0L,
                rangeEndMs = 3_000L,
                seedSourceMs = 500L,
                seedU = 145f / 640f,
                seedV = 0.5f,
                modeHint = ParticleTrackModeHint.HAND
            )
        ) { _, _ -> }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().startsWith("Nenhuma mão foi encontrada"))
        assertTrue("sem quadros esquecidos no disco", File(tmp, "work").listFiles().orEmpty().isEmpty())

        val missing = engine.track(
            DesktopParticleTrackEngine.TrackRequest(File(tmp, "nao_existe.mp4"), true, 0L, 1_000L, 0L, 0.5f, 0.5f)
        ) { _, _ -> }
        assertTrue(missing.exceptionOrNull()?.message.orEmpty().startsWith("O arquivo do clipe não foi encontrado"))
    }

    // ------------------------------------------------------------------------------------------------
    // HAND
    // ------------------------------------------------------------------------------------------------

    @Test
    fun handModeFollowsTheIndexFingertipOfAPannedHandPhoto() = runBlocking {
        val photo = resourceFile("hands/pointing_up.jpg")
        val clip = File(tmp, "hand_pan.mp4")
        // The 358x376 photo, scaled to 286x300, slides right 120 px/s and down 8 px/s over a grey frame.
        ffmpeg(
            "-f", "lavfi", "-i", "color=c=0x7a7a78:s=640x360:r=30:d=2.5",
            "-loop", "1", "-framerate", "30", "-i", photo.absolutePath,
            "-filter_complex", "[1:v]scale=286:300,setsar=1[h];[0:v][h]overlay=x='40+120*t':y='20+8*t':eval=frame:shortest=1,format=yuv420p",
            "-t", "2.5", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "12", "-g", "30", clip.absolutePath
        )
        val found = engine.detectHands(clip, isVideo = true, sourceMs = 1_000L) { _, _ -> }.getOrThrow()
        assertEquals(1, found.hands.size)
        val tipX = found.hands[0].landmarksUv[2 * 8] * found.frameWidth
        val tipY = found.hands[0].landmarksUv[2 * 8 + 1] * found.frameHeight
        // The reference pipeline puts this fingertip at (170.65, 73.76) on the photo: mapped through the scale and pan.
        val refX = 170.65f * 286f / 358f + 40f + 120f
        val refY = 73.76f * 300f / 376f + 20f + 8f
        assertTrue("ponta do indicador em ($tipX, $tipY), referência ($refX, $refY)", hypot(tipX - refX, tipY - refY) < 5f)

        val stages = ArrayList<String>()
        val result = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                sourceFile = clip,
                isVideo = true,
                rangeStartMs = 0L,
                rangeEndMs = 2_500L,
                seedSourceMs = 1_000L,
                seedU = tipX / 640f,
                seedV = tipY / 360f,
                targetClipId = "clip-hand"
            )
        ) { _, stage -> stages.add(stage) }.getOrThrow()
        val data = result.data
        assertEquals(ParticleTrackMode.HAND, data.mode)
        assertEquals(ParticleAnchor.INDEX_TIP, data.anchor)
        assertEquals(75, data.points.size)
        assertTrue("tamanho da mão ${data.referenceSize}", data.referenceSize in 0.25f..0.75f)
        val errors = data.points.map { p ->
            val s = (p.sourceTimeMs - 1_000L) / 1000f
            hypot(p.x * 640f - (tipX + 120f * s), p.y * 360f - (tipY + 8f * s)) / 640f
        }
        assertTrue("erro máximo ${errors.max()}", errors.count { it < 0.04f } >= 0.95 * errors.size && errors.max() < 0.06f)
        assertTrue(result.foundFrames >= 72)
        assertTrue(stages.any { it.startsWith("Rastreando mão… ") && it.endsWith("/75") })
    }

    /**
     * E2E-5: a hand sliding out of the picture used to keep a confident track that drifted past the border (the emitter
     * then waited outside the canvas). Border frames now count as lost and the point waits where the fingertip was
     * last fully in frame.
     */
    @Test
    fun aHandLeavingThePictureWaitsInsideTheFrame() = runBlocking {
        val photo = resourceFile("hands/pointing_up.jpg")
        val clip = File(tmp, "hand_exit.mp4")
        // The photo (286x300) slides right 260 px/s: the index tip reaches the right border at about 1.2 s.
        ffmpeg(
            "-f", "lavfi", "-i", "color=c=0x7a7a78:s=640x360:r=30:d=2.5",
            "-loop", "1", "-framerate", "30", "-i", photo.absolutePath,
            "-filter_complex", "[1:v]scale=286:300,setsar=1[h];[0:v][h]overlay=x='180+260*t':y=30:eval=frame:shortest=1,format=yuv420p",
            "-t", "2.5", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "12", "-g", "30", clip.absolutePath
        )
        val found = engine.detectHands(clip, isVideo = true, sourceMs = 300L) { _, _ -> }.getOrThrow()
        assertEquals(1, found.hands.size)
        val tipX = found.hands[0].landmarksUv[2 * 8] * found.frameWidth
        val tipY = found.hands[0].landmarksUv[2 * 8 + 1] * found.frameHeight
        val result = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                sourceFile = clip,
                isVideo = true,
                rangeStartMs = 0L,
                rangeEndMs = 2_500L,
                seedSourceMs = 300L,
                seedU = tipX / 640f,
                seedV = tipY / 360f,
                targetClipId = "clip-hand"
            )
        ) { _, _ -> }.getOrThrow()
        val data = result.data
        assertEquals(ParticleAnchor.INDEX_TIP, data.anchor)
        fun trueX(ms: Long) = tipX + 260f * (ms - 300L) / 1000f
        // Every point stays in the frame, and every point the track trusts is on the real fingertip.
        for (p in data.points) {
            assertTrue("ponto fora do quadro em ${p.sourceTimeMs} ms: (${p.x * 640f}, ${p.y * 360f})", p.x in 0f..1f && p.y in 0f..1f)
            if (p.confidence > 0f) {
                val err = hypot(p.x * 640f - trueX(p.sourceTimeMs), p.y * 360f - tipY)
                assertTrue("erro $err px com confiança ${p.confidence} em ${p.sourceTimeMs} ms", err < 0.04f * 640f)
            }
        }
        // After the hand left, the emitter waits near where the fingertip went out (right border, its height).
        val last = data.points.last()
        assertEquals("a mão saiu: ${data.points.takeLast(3)}", 0f, last.confidence, 0f)
        assertTrue("espera em (${last.x * 640f}, ${last.y * 360f})", last.x * 640f > 640f - 0.12f * 640f && abs(last.y * 360f - tipY) < 0.05f * 360f)
    }

    @Test
    fun aClickOnAPhotoGivesOneHandSample() = runBlocking {
        val photo = resourceFile("hands/pointing_up.jpg")
        // A little off the palm centre, far from every fingertip: stays on that spot of the hand.
        val result = engine.track(
            DesktopParticleTrackEngine.TrackRequest(
                sourceFile = photo,
                isVideo = false,
                rangeStartMs = 0L,
                rangeEndMs = 4_000L,
                seedSourceMs = 0L,
                seedU = 150f / 358f,
                seedV = 250f / 376f,
                targetClipId = "photo"
            )
        ) { _, _ -> }.getOrThrow()
        val data = result.data
        assertEquals(ParticleTrackMode.HAND, data.mode)
        assertEquals(358, data.frameWidth)
        assertEquals(376, data.frameHeight)
        assertEquals(1, data.points.size)
        val p = data.points.single()
        assertEquals(1f, p.confidence, 0f)
        if (data.anchor == ParticleAnchor.POINT) {
            assertEquals(150f / 358f, p.x, 1e-3f)
            assertEquals(250f / 376f, p.y, 1e-3f)
        } else {
            assertEquals(ParticleAnchor.PALM_CENTER, data.anchor)
        }

        val onTip = engine.track(
            DesktopParticleTrackEngine.TrackRequest(photo, false, 0L, 4_000L, 0L, 172f / 358f, 80f / 376f)
        ) { _, _ -> }.getOrThrow().data
        assertEquals(ParticleAnchor.INDEX_TIP, onTip.anchor)
        assertEquals(170.65f / 358f, onTip.points.single().x, 4f / 358f)
        assertEquals(73.76f / 376f, onTip.points.single().y, 4f / 376f)
    }

    @Test
    fun aClickOnTheWallBesideAHandFollowsTheWall() = runBlocking {
        // The pick mode shows a hand as the hand's own outline: a click on the wall a little away from it (a quarter to
        // half of the hand's size) follows the wall. On the hand, or right next to a finger, the hand is followed.
        val photo = resourceFile("hands/pointing_up.jpg")
        suspend fun trackAt(x: Float, y: Float, hint: ParticleTrackModeHint = ParticleTrackModeHint.AUTO): ParticleTrackData =
            engine.track(
                DesktopParticleTrackEngine.TrackRequest(photo, false, 0L, 4_000L, 0L, x / 358f, y / 376f, modeHint = hint)
            ) { _, _ -> }.getOrThrow().data
        for ((x, y) in listOf(276.6f to 85.5f, 260f to 120f, 250f to 60f, 90f to 120f)) {
            assertEquals("clique na parede em ($x, $y)", ParticleTrackMode.OBJECT, trackAt(x, y).mode)
        }
        assertEquals(ParticleTrackMode.HAND, trackAt(197f, 98f).mode)
        assertEquals(ParticleAnchor.INDEX_TIP, trackAt(172f, 80f).anchor)
        // Asked for a hand ("Mão"), the same click on the wall takes the hand next to it.
        assertEquals(ParticleTrackMode.HAND, trackAt(260f, 120f, ParticleTrackModeHint.HAND).mode)
    }

    @Test
    fun theEmitterWaitsWhereTheTargetLeftThePicture() {
        fun p(t: Long, x: Float, c: Float) = ParticleTrackPoint(t, x, 0.5f, 0.2f, 0f, c)
        // Found moving right until it leaves at the right border, lost for a second (the smoother sweeps it back across
        // the picture), found again at the left border.
        val left = listOf(
            p(0L, 0.80f, 0.9f), p(100L, 0.95f, 0.9f), p(200L, 0.99f, 0f), p(600L, 0.6f, 0f), p(1_000L, 0.2f, 0f),
            p(1_100L, 0.05f, 0.9f), p(1_200L, 0.1f, 0.9f)
        )
        val held = DesktopParticleTrackEngine.holdWhereTheTargetLeft(left, 640, 360)
        assertEquals(listOf(0L, 100L, 200L, 600L, 1_000L, 1_099L, 1_100L, 1_200L), held.map { it.sourceTimeMs })
        for (q in held.filter { it.sourceTimeMs in 200L..1_099L }) {
            assertEquals(0.95f, q.x, 0f)
            assertEquals(0f, q.confidence, 0f)
        }
        assertEquals(left.last(), held.last())
        assertEquals(0.05f, held[6].x, 0f)
        // Lost in the middle of the picture (behind something): the smoother's bridge stays.
        val hidden = listOf(p(0L, 0.4f, 0.9f), p(100L, 0.45f, 0f), p(500L, 0.5f, 0f), p(600L, 0.55f, 0.9f))
        assertEquals(hidden, DesktopParticleTrackEngine.holdWhereTheTargetLeft(hidden, 640, 360))
        // A short loss at the border (motion blur): the bridge stays too.
        val blur = listOf(p(0L, 0.97f, 0.9f), p(33L, 0.98f, 0f), p(66L, 0.98f, 0.9f))
        assertEquals(blur, DesktopParticleTrackEngine.holdWhereTheTargetLeft(blur, 640, 360))
    }

    // ------------------------------------------------------------------------------------------------
    // detectHands
    // ------------------------------------------------------------------------------------------------

    @Test
    fun detectHandsFindsTheHandsInRealPhotos() = runBlocking {
        val pointing = engine.detectHands(resourceFile("hands/pointing_up.jpg"), isVideo = false, sourceMs = 0L) { _, _ -> }.getOrThrow()
        assertEquals(358, pointing.frameWidth)
        assertEquals(376, pointing.frameHeight)
        assertEquals(1, pointing.hands.size)
        val hand = pointing.hands.single()
        assertTrue(hand.presence > 0.9f)
        assertTrue("mão direita: ${hand.handedness}", hand.handedness > 0.9f)
        // Reference pipeline (same models, numpy): wrist (170.18, 280.57), index fingertip (170.65, 73.76).
        assertNear(hand.landmarksUv, 0, 170.18f, 280.57f, 358, 376, 3f)
        assertNear(hand.landmarksUv, 8, 170.65f, 73.76f, 358, 376, 3f)

        val twoRight = engine.detectHands(resourceFile("hands/right_hands.jpg"), isVideo = false, sourceMs = 0L) { _, _ -> }.getOrThrow()
        assertEquals(2, twoRight.hands.size)
        assertTrue(twoRight.hands.all { it.handedness > 0.7f && it.presence > 0.9f })
        val tips = twoRight.hands.map { it.landmarksUv[16] * 720f to it.landmarksUv[17] * 382f }.sortedBy { it.first }
        assertEquals(259.03f, tips[0].first, 3f)
        assertEquals(329.73f, tips[0].second, 3f)
        assertEquals(462.73f, tips[1].first, 3f)
        assertEquals(51.27f, tips[1].second, 3f)

        // The same photo mirrored shows two left hands.
        val src = ImageIO.read(resourceFile("hands/right_hands.jpg"))
        val mirrored = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until src.height) for (x in 0 until src.width) mirrored.setRGB(src.width - 1 - x, y, src.getRGB(x, y))
        val mirroredFile = File(tmp, "left_hands.png").also { ImageIO.write(mirrored, "png", it) }
        val twoLeft = engine.detectHands(mirroredFile, isVideo = false, sourceMs = 0L) { _, _ -> }.getOrThrow()
        assertEquals(2, twoLeft.hands.size)
        assertTrue(twoLeft.hands.all { it.handedness < 0.3f })

        val noHands = engine.detectHands(whiteBoxClip(), isVideo = true, sourceMs = 1_000L) { _, _ -> }.getOrThrow()
        assertTrue(noHands.hands.isEmpty())
        assertEquals(640, noHands.frameWidth)
    }

    /**
     * E2E-4: two small hands in a big frame (about 75 px tall on 960x540) were missed by the whole-frame palm pass
     * (192 px input: a few pixels per hand). The closer look over tiles finds both.
     */
    @Test
    fun detectHandsFindsSmallHandsInABigFrame() = runBlocking {
        val hand = ImageIO.read(resourceFile("hands/pointing_up.jpg"))
        val frame = BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB)
        val g = frame.createGraphics()
        g.color = java.awt.Color(122, 122, 120)
        g.fillRect(0, 0, 960, 540)
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(hand, 140, 330, 72, 76, null)
        g.drawImage(hand, 760, 110, 72, 76, null)
        g.dispose()
        val file = File(tmp, "small_hands.png").also { ImageIO.write(frame, "png", it) }
        val found = engine.detectHands(file, isVideo = false, sourceMs = 0L) { _, _ -> }.getOrThrow()
        assertEquals(960, found.frameWidth)
        val tips = found.hands.map { it.landmarksUv[16] * 960f to it.landmarksUv[17] * 540f }.sortedBy { it.first }
        assertEquals("mãos achadas: $tips", 2, tips.size)
        // Index tips of the photo (170.65, 73.76) scaled into each copy.
        assertEquals(140f + 170.65f * 72f / 358f, tips[0].first, 4f)
        assertEquals(330f + 73.76f * 76f / 376f, tips[0].second, 4f)
        assertEquals(760f + 170.65f * 72f / 358f, tips[1].first, 4f)
        assertEquals(110f + 73.76f * 76f / 376f, tips[1].second, 4f)
    }

    /**
     * A tile that cuts a big hand sees part of it as a small palm (score 0.54 at (323,187)-(374,238) on the hand-exit clip,
     * tile 0..360), and its landmarks made a second hand inside the real one. Palms touching an inner tile edge are skipped;
     * palms on the frame border and palms well inside the tile are kept.
     */
    @Test
    fun tilePalmsCutByTheTileEdgeAreSkipped() {
        fun palm(x0: Float, y0: Float, x1: Float, y1: Float) =
            HandTrackMath.PalmDetection(0.9f, x0 / 640f, y0 / 360f, x1 / 640f, y1 / 360f, FloatArray(14))
        val left = PixelRect(0, 0, 360, 360)
        val middle = PixelRect(270, 0, 360, 360)
        val right = PixelRect(280, 0, 360, 360)
        assertTrue(palmCutByTileEdge(palm(323f, 187f, 374f, 238f), left, 640, 360))
        assertTrue(palmCutByTileEdge(palm(300f, 150f, 356f, 200f), left, 640, 360))
        assertTrue(palmCutByTileEdge(palm(272f, 150f, 330f, 200f), middle, 640, 360))
        assertFalse(palmCutByTileEdge(palm(338f, 170f, 424f, 255f), middle, 640, 360))
        assertFalse(palmCutByTileEdge(palm(0f, 150f, 50f, 200f), left, 640, 360))
        assertFalse(palmCutByTileEdge(palm(590f, 310f, 640f, 360f), right, 640, 360))
    }

    @Test
    fun detectionTilesCoverBigFramesOnly() {
        assertTrue(detectionTiles(576, 324).isEmpty())
        assertTrue(detectionTiles(358, 376).isEmpty())
        for ((w, h) in listOf(960 to 540, 540 to 960, 960 to 960, 1920 to 1080)) {
            val tiles = detectionTiles(w, h)
            assertTrue("$w x $h: ${tiles.size} recortes", tiles.size in 2..MAX_DETECTION_TILES)
            for (t in tiles) {
                assertTrue("recorte dentro do quadro", t.x >= 0 && t.y >= 0 && t.x + t.w <= w && t.y + t.h <= h)
                assertTrue("recorte de ${t.w} px", t.w >= 384 || t.w == min(w, h))
            }
            // Every pixel is in a tile, and neighbours overlap.
            for (y in 0 until h step 7) for (x in 0 until w step 7) {
                assertTrue("($x, $y) de $w x $h", tiles.any { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h })
            }
        }
    }

    // ------------------------------------------------------------------------------------------------

    private fun assertNear(uv: FloatArray, landmark: Int, x: Float, y: Float, w: Int, h: Int, tolPx: Float) {
        val dx = uv[2 * landmark] * w - x
        val dy = uv[2 * landmark + 1] * h - y
        assertTrue("ponto $landmark a ${hypot(dx, dy)} px da referência", hypot(dx, dy) <= tolPx)
    }

    private fun whiteBoxClip(): File {
        val clip = File(tmp, "box.mp4")
        if (clip.isFile) return clip
        // A 60x60 white box moving right at 150 px/s on black: centre (70 + 150 t, 180).
        ffmpeg(
            "-f", "lavfi", "-i", "color=c=black:s=640x360:r=30:d=3",
            "-f", "lavfi", "-i", "color=c=white:s=60x60:r=30:d=3",
            "-filter_complex", "[0:v][1:v]overlay=x='40+150*t':y=150:eval=frame,format=yuv420p",
            "-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", "-g", "30", clip.absolutePath
        )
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
