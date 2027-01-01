package com.edipro.desktop

import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.videoeditor.ai.ParticleTrackResolver
import com.edipro.videoeditor.model.Affine2D
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.ClipTransition
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.TransitionMath
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * The tracked emitter and the click-to-track pick during transitions, against the real desktop compositor: a green
 * marker on clip A (zoomed and turned by its own transform) or clip B is rendered through `renderPreviewFrame` in the
 * middle of each transition, and the resolver must put the emitter on the drawn marker (within a pixel) through the
 * transition's move, zoom, spin, whip (and its blur), zoom blur, card flip, blinds, split and glitch bands; the pick
 * at the drawn marker must find the clip and the marked spot.
 */
class TransitionTrackingParityTest {

    companion object {
        private val dir: File = createTempDirectory("edipro-transition-parity").toFile()

        @JvmStatic
        @AfterClass
        fun cleanup() {
            dir.deleteRecursively()
        }

        private const val TOLERANCE_PX = 1.0
        private const val SRC_W = 1080
        private const val SRC_H = 1920
        private const val PREVIEW = 560
        private val MARK_A = 0.37 to 0.44
        private val MARK_B = 0.62 to 0.58
    }

    private val engine = DesktopVideoExportEngine()

    private val emitter = OverlayItem(
        id = "emitter", type = OverlayType.TEXT, displayName = "Partículas", startMs = 0L,
        sourceDurationMs = 60_000L, trimEndMs = 60_000L
    )

    private fun source(grey: Int, marker: Pair<Double, Double>?, name: String): File {
        val f = File(dir, "$name.png")
        if (f.exists()) return f
        val img = BufferedImage(SRC_W, SRC_H, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(grey, grey, grey)
        g.fillRect(0, 0, SRC_W, SRC_H)
        g.color = Color(40, 40, 160)
        g.fillRect(0, 0, SRC_W / 5, SRC_H / 7)
        if (marker != null) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(0, 255, 0)
            val r = 26.0
            g.fill(Ellipse2D.Double(marker.first * SRC_W - r, marker.second * SRC_H - r, 2 * r, 2 * r))
        }
        g.dispose()
        ImageIO.write(img, "png", f)
        return f
    }

    /** Centroid of the green marker (weights g - max(r, b) above 40). */
    private fun greenCentroid(img: BufferedImage): Pair<Double, Double>? {
        var sw = 0.0
        var sx = 0.0
        var sy = 0.0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val c = img.getRGB(x, y)
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val wgt = (g - max(r, b)).toDouble()
            if (wgt > 40) {
                sw += wgt
                sx += (x + 0.5) * wgt
                sy += (y + 0.5) * wgt
            }
        }
        return if (sw > 0) (sx / sw) to (sy / sw) else null
    }

    private inner class Setup(type: ClipTransitionType, val target: String) {
        val clipA = MainClip(
            id = "A", uriString = source(100, if (target == "A") MARK_A else null, if (target == "A") "a_mark" else "a_plain").absolutePath,
            displayName = "A", kind = MediaKind.IMAGE, sourceDurationMs = 4000L, trimEndMs = 4000L,
            transitionOut = ClipTransition(type, 1000L),
            transform = ClipTransformData(baseScale = 1.1f, baseRotationDeg = 6f)
        )
        val clipB = MainClip(
            id = "B", uriString = source(160, if (target == "B") MARK_B else null, if (target == "B") "b_mark" else "b_plain").absolutePath,
            displayName = "B", kind = MediaKind.IMAGE, sourceDurationMs = 4000L, trimEndMs = 4000L
        )
        val project = ProjectState(aspectRatio = AspectRatioPreset.PORTRAIT_9_16, mainClips = listOf(clipA, clipB))
        val mark = if (target == "A") MARK_A else MARK_B
        val track = ParticleTrackData(
            targetClipId = target, targetUri = if (target == "A") clipA.uriString else clipB.uriString,
            frameWidth = SRC_W, frameHeight = SRC_H, referenceSize = 0.05f,
            points = listOf(ParticleTrackPoint(0L, mark.first.toFloat(), mark.second.toFloat(), 0.05f))
        )

        fun timeAt(progress: Double): Long = 3500L + (progress * 1000).toLong()
    }

    @Test
    fun emitterAndPickFollowTheTransitionsOnScreen() {
        val cases = listOf(
            Triple(ClipTransitionType.PUSH_LEFT, "A", 0.30), Triple(ClipTransitionType.PUSH_LEFT, "B", 0.70),
            Triple(ClipTransitionType.SLIDE_UP, "B", 0.70),
            Triple(ClipTransitionType.ZOOM_IN, "A", 0.30), Triple(ClipTransitionType.ZOOM_OUT, "B", 0.55),
            Triple(ClipTransitionType.SPIN, "A", 0.12), Triple(ClipTransitionType.SPIN, "B", 0.70),
            Triple(ClipTransitionType.WHIP_LEFT, "A", 0.45), Triple(ClipTransitionType.WHIP_RIGHT, "B", 0.55),
            Triple(ClipTransitionType.CROSS_ZOOM, "A", 0.30), Triple(ClipTransitionType.CROSS_ZOOM, "B", 0.70),
            Triple(ClipTransitionType.FLIP_3D, "A", 0.45), Triple(ClipTransitionType.FLIP_3D, "B", 0.55),
            Triple(ClipTransitionType.BLINDS, "A", 0.45),
            Triple(ClipTransitionType.SPLIT_REVEAL, "A", 0.45), Triple(ClipTransitionType.SPLIT_REVEAL, "B", 0.45),
            Triple(ClipTransitionType.GLITCH_RGB, "A", 0.30), Triple(ClipTransitionType.GLITCH_RGB, "B", 0.45),
            Triple(ClipTransitionType.BLUR_DISSOLVE, "A", 0.30)
        )
        for ((type, target, progress) in cases) {
            val s = Setup(type, target)
            val t = s.timeAt(progress)
            val img = engine.renderPreviewFrame(s.project, t, PREVIEW)
            val name = "$type $target p=$progress"
            val drawn = greenCentroid(img)
            assertNotNull("$name: marker drawn", drawn)
            val anchor = ParticleTrackResolver.resolve(s.project, emitter, s.track, t, img.width, img.height, true)
            assertNotNull("$name: emitter on screen", anchor)
            val err = hypot(anchor!!.x - drawn!!.first, anchor.y - drawn.second)
            assertTrue("$name: emitter at (${anchor.x}, ${anchor.y}), marker drawn at $drawn (error $err px)", err <= TOLERANCE_PX)

            val picked = ParticleTrackResolver.pickTarget(
                s.project, t, drawn.first.toFloat(), drawn.second.toFloat(), img.width, img.height, true
            ) { SRC_W to SRC_H }
            assertNotNull("$name: pick", picked)
            assertEquals("$name: picked clip", target, picked!!.clipId)
            assertTrue(
                "$name: picked uv (${picked.sourceU}, ${picked.sourceV}) vs marker ${s.mark}",
                abs(picked.sourceU - s.mark.first) <= 0.004 && abs(picked.sourceV - s.mark.second) <= 0.004
            )
        }
    }

    @Test
    fun shakeCutKeepsTheEmitterOnTheSharpPicture() {
        // "Tremor": the picture shakes, with a faint copy a moment behind (motion blur). The emitter follows the
        // sharp picture; the drawn marker's centroid lies between it and the faint copy, nearer the sharp one.
        for ((target, progress) in listOf("A" to 0.30, "B" to 0.70)) {
            val s = Setup(ClipTransitionType.SHAKE_CUT, target)
            val t = s.timeAt(progress)
            val img = engine.renderPreviewFrame(s.project, t, PREVIEW)
            val drawn = greenCentroid(img)!!
            val anchor = ParticleTrackResolver.resolve(s.project, emitter, s.track, t, img.width, img.height, true)!!
            val clip = if (target == "A") s.clipA else s.clipB
            val start = if (target == "A") 0L else 4000L
            val placement = ParticleTrackResolver.mainClipPlacement(
                s.project, clip, start, (t - start).coerceIn(0L, 3999L), SRC_W, SRC_H, img.width, img.height, true
            )
            val p0 = placement.canvasPxOfSourceUv(s.mark.first, s.mark.second)
            val ghostPose = TransitionMath.shake(TransitionMath.shakeGhostProgress(progress.toFloat()))
            val fw = img.width.toDouble()
            val fh = img.height.toDouble()
            val ghost = Affine2D.translate(-fw * 0.5, -fh * 0.5)
                .then(Affine2D.scale(ghostPose.scale.toDouble(), ghostPose.scale.toDouble()))
                .then(Affine2D.rotate(Math.toRadians(ghostPose.rotationDeg.toDouble())))
                .then(Affine2D.translate(fw * (0.5 + ghostPose.offsetX), fh * (0.5 + ghostPose.offsetY)))
                .map(p0.first, p0.second)
            val gx = ghost.first - anchor.x
            val gy = ghost.second - anchor.y
            val len2 = gx * gx + gy * gy
            assertTrue("$target: the copy is apart from the sharp picture", len2 > 4.0)
            val lambda = ((drawn.first - anchor.x) * gx + (drawn.second - anchor.y) * gy) / len2
            val perp = hypot(anchor.x + lambda * gx - drawn.first, anchor.y + lambda * gy - drawn.second)
            assertTrue("$target p=$progress: off the sharp-to-copy line by $perp px", perp <= 0.5)
            assertTrue("$target p=$progress: centroid at $lambda of the way to the copy", lambda in 0.05..0.5)
        }
    }
}
