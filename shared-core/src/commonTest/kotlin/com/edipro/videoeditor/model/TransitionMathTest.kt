package com.edipro.videoeditor.model

import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransitionMathTest {

    private val sizes = listOf(1080 to 1920, 1920 to 1080, 1080 to 1080, 540 to 960)

    @Test
    fun newTransitionsAreAppendedAndGroupedInPortugueseCategories() {
        val extended = ClipTransitionType.entries.drop(ClipTransitionType.LUMA_DISSOLVE.ordinal)
        assertEquals(15, extended.size)
        assertEquals(ClipTransitionType.WIPE_CIRCLE.ordinal + 1, ClipTransitionType.LUMA_DISSOLVE.ordinal)
        assertEquals("Luz & Efeito", TransitionCategory.LUZ_EFEITO.label)
        for (cat in TransitionCategory.entries) {
            assertTrue(ClipTransitionType.entries.any { it.category == cat && it != ClipTransitionType.NONE }, "categoria vazia: $cat")
        }
        assertEquals(ClipTransitionType.entries.size, ClipTransitionType.entries.map { it.label }.toSet().size, "rótulos repetidos")
    }

    @Test
    fun serializerRoundTripsEveryNewTransitionType() {
        val extended = ClipTransitionType.entries.drop(ClipTransitionType.LUMA_DISSOLVE.ordinal)
        val clips = extended.mapIndexed { i, type ->
            MainClip(
                id = "c$i",
                uriString = "file:///tmp/c$i.mp4",
                displayName = "c$i",
                kind = MediaKind.VIDEO,
                sourceDurationMs = 4_000L,
                trimStartMs = 0L,
                trimEndMs = 4_000L,
                transitionOut = ClipTransition(type, 900L)
            )
        } + MainClip(
            id = "last",
            uriString = "file:///tmp/last.mp4",
            displayName = "last",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 4_000L,
            trimStartMs = 0L,
            trimEndMs = 4_000L
        )
        val decoded = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(ProjectState(mainClips = clips)))
        extended.forEachIndexed { i, type ->
            assertEquals(type, decoded.mainClips[i].transitionOut?.type)
            assertEquals(900L, decoded.mainClips[i].transitionOut?.durationMs)
        }
    }

    @Test
    fun whipPanIsSlowFastSlowWithPeakVelocityAtTheCut() {
        assertEquals(0f, TransitionMath.whipPosition(0f), 1e-6f)
        assertEquals(1f, TransitionMath.whipPosition(1f), 1e-6f)
        assertEquals(0.5f, TransitionMath.whipPosition(0.5f), 1e-6f)
        var prev = -1f
        for (i in 0..100) {
            val x = TransitionMath.whipPosition(i / 100f)
            assertTrue(x >= prev - 1e-6f)
            prev = x
        }
        assertEquals(1f, TransitionMath.whipVelocity(0.5f), 1e-6f)
        assertEquals(0f, TransitionMath.whipVelocity(0f), 1e-6f)
        assertEquals(0f, TransitionMath.whipVelocity(1f), 1e-6f)
        // Velocity matches the numeric derivative of the position (normalized by 5 at the cut).
        val h = 1e-3f
        for (p in listOf(0.2f, 0.4f, 0.6f, 0.8f)) {
            val numeric = (TransitionMath.whipPosition(p + h) - TransitionMath.whipPosition(p - h)) / (2 * h) / 5f
            assertEquals(numeric, TransitionMath.whipVelocity(p), 0.01f)
        }
        assertEquals(1080 * 0.12f, TransitionMath.whipBlurRadiusPx(0.5f, 1080), 1e-3f)
    }

    @Test
    fun crossZoomStartsAndEndsSharpAndSwapsInsideTheBlur() {
        val a0 = TransitionMath.crossZoomLayer(0f, incoming = false)
        assertEquals(1f, a0.scale, 1e-6f)
        assertEquals(0f, a0.blur, 1e-6f)
        val b1 = TransitionMath.crossZoomLayer(1f, incoming = true)
        assertEquals(1f, b1.scale, 1e-6f)
        assertEquals(0f, b1.blur, 1e-6f)
        assertEquals(1f, TransitionMath.crossZoomLayer(0.5f, incoming = false).blur, 1e-6f)
        assertEquals(1f, TransitionMath.crossZoomLayer(0.5f, incoming = true).blur, 1e-6f)
        assertEquals(0f, TransitionMath.crossZoomMix(0.3f), 1e-6f)
        assertEquals(1f, TransitionMath.crossZoomMix(0.7f), 1e-6f)
        assertEquals(0.5f, TransitionMath.crossZoomMix(0.5f), 1e-6f)
    }

    @Test
    fun flipLayoutIsFlatAtTheEndsEdgeOnAtTheCutAndInPerspectiveBetween() {
        val (w, h) = 1080 to 1920
        val layout = TransitionMath.FlipLayout(TransitionMath.flipStripCount(w))
        val n = layout.stripCount

        TransitionMath.layoutFlip(0f, w, h, layout)
        assertFalse(layout.showIncoming)
        assertTrue(layout.visible)
        assertEquals(0f, layout.edgeX[0], 0.01f)
        assertEquals(w.toFloat(), layout.edgeX[n], 0.01f)
        assertEquals(h / 2f, layout.halfHeight[0], 0.01f)
        assertEquals(0f, layout.shade.max(), 1e-5f)

        TransitionMath.layoutFlip(1f, w, h, layout)
        assertTrue(layout.showIncoming)
        assertEquals(w.toFloat(), layout.edgeX[n] - layout.edgeX[0], 0.05f)

        TransitionMath.layoutFlip(0.5f, w, h, layout)
        assertTrue(layout.edgeX[n] - layout.edgeX[0] < 2f)

        TransitionMath.layoutFlip(0.3f, w, h, layout)
        assertFalse(layout.showIncoming)
        val span = layout.edgeX[n] - layout.edgeX[0]
        assertTrue(span in 100f..(w - 10f), "span=$span")
        // The right edge turns away from the camera: it gets shorter and darker.
        assertTrue(layout.halfHeight[n] < layout.halfHeight[0])
        assertTrue(layout.shade[n - 1] > layout.shade[0])
        for (i in 0 until n) assertTrue(layout.edgeX[i + 1] >= layout.edgeX[i])

        TransitionMath.layoutFlip(0.7f, w, h, layout)
        assertTrue(layout.showIncoming)
        assertTrue(layout.halfHeight[n] > layout.halfHeight[0])
    }

    @Test
    fun shakeIsCalmAtTheEndsAndAlwaysCoversTheFrame() {
        val start = TransitionMath.shake(0f)
        val end = TransitionMath.shake(1f)
        for (pose in listOf(start, end)) {
            assertEquals(0f, pose.offsetX, 1e-6f)
            assertEquals(0f, pose.offsetY, 1e-6f)
            assertEquals(0f, pose.rotationDeg, 1e-6f)
            assertEquals(1f, pose.scale, 1e-6f)
            assertEquals(0f, pose.flash, 1e-6f)
        }
        assertTrue(TransitionMath.shake(0.5f).flash > 0.3f)
        for ((w, h) in sizes) {
            for (i in 0..200) {
                val pose = TransitionMath.shake(i / 200f)
                val rad = pose.rotationDeg.toDouble() * PI / 180.0
                val cx = w * pose.offsetX.toDouble()
                val cy = h * pose.offsetY.toDouble()
                // Every output corner must map back inside the source frame.
                for ((px, py) in listOf(-w / 2.0 to -h / 2.0, w / 2.0 to -h / 2.0, w / 2.0 to h / 2.0, -w / 2.0 to h / 2.0)) {
                    val dx = px - cx
                    val dy = py - cy
                    val sx = (dx * cos(-rad) - dy * sin(-rad)) / pose.scale
                    val sy = (dx * sin(-rad) + dy * cos(-rad)) / pose.scale
                    assertTrue(abs(sx) <= w / 2.0 + 0.5 && abs(sy) <= h / 2.0 + 0.5, "borda exposta em p=${i / 200f} ${w}x$h")
                }
            }
        }
    }

    @Test
    fun clockDiagonalBlindsAndSplitCoverTheirFullRange() {
        assertEquals(0f, TransitionMath.clockSweepDegrees(0f), 1e-4f)
        assertEquals(360f, TransitionMath.clockSweepDegrees(1f), 1e-4f)
        assertEquals(180f, TransitionMath.clockSweepDegrees(0.5f), 1e-3f)

        for ((w, h) in sizes) {
            val diag = hypot(w.toFloat(), h.toFloat())
            val feather = diag * TransitionMath.DIAGONAL_FEATHER
            assertTrue(TransitionMath.diagonalEdge(0f, w, h) + feather / 2f <= 0.01f)
            assertTrue(TransitionMath.diagonalEdge(1f, w, h) - feather / 2f >= diag - 0.01f)

            val n = TransitionMath.blindsSlatCount(w, h)
            assertTrue(n in 6..14)
            for (i in 0 until n) {
                assertEquals(0f, TransitionMath.blindsSlatProgress(i, n, 0f), 1e-6f)
                assertEquals(1f, TransitionMath.blindsSlatProgress(i, n, 1f), 1e-6f)
            }
            assertTrue(TransitionMath.blindsSlatProgress(0, n, 0.4f) > TransitionMath.blindsSlatProgress(n - 1, n, 0.4f))
        }
        assertEquals(0f, TransitionMath.splitOffset(0f), 1e-6f)
        assertEquals(1f, TransitionMath.splitOffset(1f), 1e-6f)
        assertEquals(1f, TransitionMath.splitIncomingScale(1f), 1e-6f)
    }

    @Test
    fun heartIrisGrowsFromNothingToCoverTheWholeFrame() {
        val outline = TransitionMath.heartOutline(120)
        var maxAbs = 0f
        for (v in outline) maxAbs = max(maxAbs, abs(v))
        assertEquals(1f, maxAbs, 1e-4f)
        assertTrue(TransitionMath.pointInPolygon(0f, 0f, outline))
        // Top notch sits between the lobes: the point straight above the notch is outside.
        assertFalse(TransitionMath.pointInPolygon(0f, -0.8f, outline))

        for ((w, h) in sizes) {
            val cover = TransitionMath.heartCoverScale(w, h, outline)
            assertEquals(0f, TransitionMath.heartScale(0f, cover), 1e-6f)
            assertEquals(cover, TransitionMath.heartScale(1f, cover), 1e-3f)
            for (gy in 0..20) {
                for (gx in 0..20) {
                    val x = -w / 2f + w * gx / 20f
                    val y = -h / 2f + h * gy / 20f
                    assertTrue(TransitionMath.pointInPolygon(x / cover, y / cover, outline), "ponto fora em ${w}x$h ($gx,$gy)")
                }
            }
            val half = cover * 0.5f
            val corners = listOf(-w / 2f to -h / 2f, w / 2f to -h / 2f, w / 2f to h / 2f, -w / 2f to h / 2f)
            assertTrue(corners.any { (x, y) -> !TransitionMath.pointInPolygon(x / half, y / half, outline) })
        }
    }

    @Test
    fun pixelateAndBlurPeakAtTheCutAndVanishAtTheEnds() {
        for ((w, h) in sizes) {
            assertEquals(1, TransitionMath.pixelateBlockSize(0f, w, h))
            assertEquals(1, TransitionMath.pixelateBlockSize(1f, w, h))
            assertEquals((max(w, h) / 16f).roundToInt(), TransitionMath.pixelateBlockSize(0.5f, w, h))
            assertEquals(0f, TransitionMath.blurDissolveRadiusPx(0f, w, h), 1e-6f)
            assertEquals(0f, TransitionMath.blurDissolveRadiusPx(1f, w, h), 1e-6f)
            assertEquals(max(w, h) * 0.025f, TransitionMath.blurDissolveRadiusPx(0.5f, w, h), 1e-3f)
        }
        assertEquals(0f, TransitionMath.pixelateMix(0.4f), 1e-6f)
        assertEquals(1f, TransitionMath.pixelateMix(0.6f), 1e-6f)
        assertEquals(0f, TransitionMath.filmBurnMix(0.4f), 1e-6f)
        assertEquals(1f, TransitionMath.filmBurnMix(0.6f), 1e-6f)
    }
}
