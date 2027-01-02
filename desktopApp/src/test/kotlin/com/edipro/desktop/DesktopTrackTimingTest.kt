package com.edipro.desktop

import com.edipro.desktop.ai.DesktopModelManager
import com.edipro.desktop.ai.DesktopParticleTrackEngine
import com.edipro.desktop.ai.ParticleTrackModeHint
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SpeedAutomation
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max

/**
 * XSEAM-1: a tracked emitter must sit on the frame the compositor shows. Every desktop decode is `ffmpeg -ss T`, which
 * shows the first frame at or after T; the track is read at that frame's time ([ParticleTrackData.shownSampleTimeMs])
 * instead of being interpolated at T, which drew the emitter up to one frame behind a moving target.
 *
 * Clip: 30 fps, 640x360, a red 40x40 box whose centre moves 8 px per frame. Each case compares where the resolver puts
 * the emitter with the red centroid of the frame the compositor renders at the same project time.
 */
class DesktopTrackTimingTest {

    companion object {
        private lateinit var dir: File
        private lateinit var clip: File
        private const val FPS = 30
        private const val STEP_PX = 8.0
        private const val FRAMES = 72

        private fun boxCentreX(n: Int): Double = 40.0 + STEP_PX * n

        @JvmStatic
        @BeforeClass
        fun setUp() {
            assertTrue("FFmpeg needed", DesktopMediaEngine.isFfmpegAvailable)
            dir = Files.createTempDirectory("track-timing").toFile()
            clip = File(dir, "redbox30.mp4")
            ffmpeg(
                "-f", "lavfi", "-i", "color=c=black:s=640x360:r=30:d=2.4",
                "-f", "lavfi", "-i", "color=c=red:s=40x40:r=30:d=2.4",
                "-filter_complex", "[0:v][1:v]overlay=x='20+240*t':y=160:eval=frame,format=yuv420p",
                "-c:v", "libx264", "-preset", "ultrafast", "-crf", "8", "-g", "30", clip.absolutePath
            )
        }

        @JvmStatic
        @AfterClass
        fun tearDown() {
            dir.deleteRecursively()
        }

        private fun ffmpeg(vararg args: String) {
            val p = ProcessBuilder(listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y") + args)
                .redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            assertEquals("ffmpeg: $log", 0, p.waitFor())
        }
    }

    private val engine = DesktopVideoExportEngine()

    private fun redCentroidX(img: BufferedImage): Double? {
        var sw = 0.0
        var sx = 0.0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val c = img.getRGB(x, y)
            val wgt = (((c ushr 16) and 0xFF) - max((c ushr 8) and 0xFF, c and 0xFF)).toDouble()
            if (wgt > 60) {
                sw += wgt
                sx += (x + 0.5) * wgt
            }
        }
        return if (sw > 0) sx / sw else null
    }

    /** What the tracker stores: one point per frame at floor(pts ms), the exact box centre, and the frame interval. */
    private fun idealTrack(clipId: String, uri: String, frameMs: Float = 1000f / FPS) = ParticleTrackData(
        targetClipId = clipId,
        targetUri = uri,
        frameWidth = 640,
        frameHeight = 360,
        mode = ParticleTrackMode.OBJECT,
        anchor = ParticleAnchor.POINT,
        referenceSize = 0.11f,
        points = (0 until FRAMES).map { n ->
            ParticleTrackPoint(n * 1000L / FPS, (boxCentreX(n) / 640.0).toFloat(), 0.5f, 0.11f, 0f, if (n == 30) 1f else 0.95f)
        },
        followScale = false,
        sourceFrameMs = frameMs
    )

    private fun boxClip(reversed: Boolean = false, trimStartMs: Long = 0L, trimEndMs: Long = 2400L, speed: Float = 1f) = MainClip(
        uriString = clip.absolutePath, displayName = "box", kind = MediaKind.VIDEO, sourceDurationMs = 2400L,
        trimStartMs = trimStartMs, trimEndMs = trimEndMs, reversed = reversed,
        speedAutomation = SpeedAutomation(baseSpeed = speed)
    )

    private fun emitter(track: ParticleTrackData, startMs: Long, durMs: Long) = OverlayItem(
        type = OverlayType.PARTICLES,
        displayName = "Energia",
        startMs = startMs,
        sourceDurationMs = 600_000L,
        trimStartMs = 0L,
        trimEndMs = durMs,
        particles = ParticleEmitterConfig(type = ParticleType.ENERGY, seed = 7, tracking = track)
    )

    /** Emitter x (resolver) minus the shown box centre (compositor frame) at project time [t], in canvas px. */
    private fun errorAt(bare: ProjectState, item: OverlayItem, t: Long): Double {
        val full = bare.copy(overlayTracks = listOf(OverlayTrack(name = "Camada 1", items = listOf(item))))
        val img = engine.renderPreviewFrame(bare, t, 640)
        val shown = redCentroidX(img)
        assertNotNull("caixa não encontrada em $t ms", shown)
        val anchor = ParticleTrackResolver.resolve(full, item, item.particles!!.tracking!!, t, img.width, img.height, pixelSnap = true)
        assertNotNull("emissor fora do alvo em $t ms", anchor)
        return anchor!!.x - shown!!
    }

    private fun worstError(bare: ProjectState, item: OverlayItem, times: List<Long>): Pair<Double, Double> {
        val errs = times.map { errorAt(bare, item, it) }
        return errs.maxOf { abs(it) } to errs.map { abs(it) }.average()
    }

    private fun exportTimes(fps: Int, fromMs: Long, toMs: Long): List<Long> =
        generateSequence(0L) { it + 1 }.map { j -> j * 1000L / fps }.takeWhile { it < toMs }.filter { it >= fromMs }.toList()

    private fun label(name: String, r: Pair<Double, Double>) =
        String.format(Locale.US, "%s: erro máx %.2f px (%.2f quadro), médio %.2f px", name, r.first, r.first / STEP_PX, r.second)

    @Test
    fun aPausedPreviewBetweenTwoFramesShowsTheEmitterOnTheShownFrame() {
        val c = boxClip()
        val bare = ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(c))
        val times = (1000L until 2000L step 23L).toList()
        val fixed = worstError(bare, emitter(idealTrack(c.id, c.uriString), 0L, 2400L), times)
        assertTrue(label("prévia pausada", fixed), fixed.first <= 0.25 * STEP_PX)
        // A track stored before the frame interval was recorded reads at the asked time, as before (up to a frame behind).
        val legacy = worstError(bare, emitter(idealTrack(c.id, c.uriString, frameMs = 0f), 0L, 2400L), times)
        assertTrue(label("trilha antiga", legacy), legacy.first > 0.5 * STEP_PX)
    }

    @Test
    fun exportsOfTrimmedSlowAndLaterClipsKeepTheEmitterOnTheBox() {
        val cases = ArrayList<String>()
        fun check(name: String, bare: ProjectState, item: OverlayItem, times: List<Long>) {
            val r = worstError(bare, item, times)
            cases += label(name, r)
            assertTrue(cases.joinToString("\n"), r.first <= 0.25 * STEP_PX)
        }
        val trimmed = boxClip(trimStartMs = 410L, trimEndMs = 2300L)
        check(
            "30 fps, corte em 410 ms",
            ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(trimmed)),
            emitter(idealTrack(trimmed.id, trimmed.uriString), 0L, 1890L), exportTimes(30, 0L, 1800L).filter { it % 3L == 0L }
        )
        val plain = boxClip()
        val plainProject = ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(plain))
        check("24 fps", plainProject, emitter(idealTrack(plain.id, plain.uriString), 0L, 2400L), exportTimes(24, 300L, 2000L).filter { it % 2L == 0L })
        val slow = boxClip(speed = 0.5f)
        check(
            "30 fps, câmera lenta 0,5x",
            ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(slow)),
            emitter(idealTrack(slow.id, slow.uriString), 0L, 4800L), exportTimes(30, 600L, 4000L).filter { it % 3L == 0L }
        )
        val reversed = boxClip(reversed = true)
        check(
            "30 fps, invertido",
            ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(reversed)),
            emitter(idealTrack(reversed.id, reversed.uriString), 0L, 2400L), exportTimes(30, 200L, 2000L).filter { it % 2L == 0L }
        )
        // The box clip after a 1010 ms photo: clip starts fall on arbitrary ms.
        val photo = File(dir, "lead.png").also { if (!it.isFile) ImageIO.write(BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB), "png", it) }
        val lead = MainClip(uriString = photo.absolutePath, displayName = "lead", kind = MediaKind.IMAGE, sourceDurationMs = 1010L)
        val second = boxClip()
        check(
            "30 fps, segundo clipe em 1010 ms",
            ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(lead, second)),
            emitter(idealTrack(second.id, second.uriString), 1010L, 2400L), exportTimes(30, 1400L, 3300L).filter { it % 2L == 0L }
        )
        println(cases.joinToString("\n"))
    }

    /** The whole chain: the real tracker follows a click made while the preview rests between two frames. */
    @Test
    fun aRealTrackStartsOnTheClickedBox() = runBlocking {
        val tmp = Files.createTempDirectory("track-timing-real").toFile()
        try {
            val tracker = DesktopParticleTrackEngine(DesktopModelManager(File(tmp, "models")), workRoot = File(tmp, "work"))
            val c = boxClip()
            val bare = ProjectState(projectName = "t", aspectRatio = AspectRatioPreset.LANDSCAPE_16_9, mainClips = listOf(c))
            val rows = ArrayList<String>()
            for (clickMs in listOf(1001L, 1012L, 1034L, 1045L, 1060L)) {
                val shownX = redCentroidX(engine.renderPreviewFrame(bare, clickMs, 640))!!
                val data = tracker.track(
                    DesktopParticleTrackEngine.TrackRequest(
                        sourceFile = clip, isVideo = true, rangeStartMs = 0L, rangeEndMs = 2400L,
                        seedSourceMs = clickMs, seedU = (shownX / 640.0).toFloat(), seedV = 0.5f,
                        modeHint = ParticleTrackModeHint.OBJECT, targetClipId = c.id, targetUri = c.uriString
                    )
                ) { _, _ -> }.getOrThrow().data
                val item = emitter(data, 0L, 2400L)
                val full = bare.copy(overlayTracks = listOf(OverlayTrack(name = "Camada 1", items = listOf(item))))
                val atClick = ParticleTrackResolver.resolve(full, item, data, clickMs, 640, 360, pixelSnap = true)!!
                val err = atClick.x - shownX
                rows += String.format(Locale.US, "clique em %d ms na caixa x=%.1f: emissor em x=%.1f (%.2f quadro)", clickMs, shownX, atClick.x, err / STEP_PX)
                assertTrue(rows.joinToString("\n"), abs(err) <= 0.25 * STEP_PX)
            }
        } finally {
            tmp.deleteRecursively()
        }
    }
}
