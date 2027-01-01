package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransitionFrameMathTest {

    private fun near(expected: Double, actual: Double, tol: Double, what: String) {
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected, got $actual (tol $tol)")
    }

    private fun frames(type: ClipTransitionType, p: Float, w: Int = 360, h: Int = 640, snap: Boolean = true) =
        ClipPlacementMath.transitionFrames(type, p, w, h, snap)

    /** drawTransition's drawImg: translate(w/2 + dx, h/2 + dy), rotate, scale, drawImage at the Int (-w/2, -h/2). */
    private fun drawImg(w: Int, h: Int, dx: Double = 0.0, dy: Double = 0.0, scale: Double = 1.0, rotDeg: Double = 0.0, snap: Boolean = true): Affine2D {
        val ox = if (snap) (-(w / 2)).toDouble() else -w * 0.5
        val oy = if (snap) (-(h / 2)).toDouble() else -h * 0.5
        return Affine2D.translate(ox, oy)
            .then(Affine2D.scale(scale, scale))
            .then(Affine2D.rotate(rotDeg * PI / 180.0))
            .then(Affine2D.translate(w * 0.5 + dx, h * 0.5 + dy))
    }

    private fun assertSameAffine(expected: Affine2D, actual: Affine2D?, what: String) {
        assertNotNull(actual, "$what: rigid")
        for ((x, y) in listOf(0.0 to 0.0, 100.0 to 0.0, 0.0 to 100.0, 37.0 to 211.0)) {
            val e = expected.map(x, y)
            val a = actual.map(x, y)
            near(e.first, a.first, 1e-6, "$what x($x, $y)")
            near(e.second, a.second, 1e-6, "$what y($x, $y)")
        }
    }

    @Test
    fun movesMatchTheDesktopAndAndroidDrawCalls() {
        // Odd size: the desktop centres the frame on the Int w/2 (half a pixel off), android on the float w/2.
        for (snap in listOf(true, false)) {
            val w = 361
            val h = 641
            val p = 0.3f
            val e = MotionMath.easeInOutCubic(p).toDouble()
            val push = frames(ClipTransitionType.PUSH_LEFT, p, w, h, snap)
            assertSameAffine(drawImg(w, h, dx = -w * e, snap = snap), push.outgoing.affine, "push A snap=$snap")
            assertSameAffine(drawImg(w, h, dx = w * (1.0 - e), snap = snap), push.incoming.affine, "push B snap=$snap")
            val slide = frames(ClipTransitionType.SLIDE_UP, p, w, h, snap)
            assertSameAffine(drawImg(w, h, snap = snap), slide.outgoing.affine, "slide A snap=$snap")
            assertSameAffine(drawImg(w, h, dy = h * (1.0 - e), snap = snap), slide.incoming.affine, "slide B snap=$snap")
            val zoom = frames(ClipTransitionType.ZOOM_OUT, 0.8f, w, h, snap)
            val t = (0.8f - 0.5f) * 2f
            assertSameAffine(drawImg(w, h, scale = 1.45 - 0.45 * MotionMath.easeOutCubic(t), snap = snap), zoom.incoming.affine, "zoom B")
            val spin = frames(ClipTransitionType.SPIN, 0.2f, w, h, snap)
            val ts = MotionMath.easeInOutCubic(0.4f).toDouble()
            assertSameAffine(drawImg(w, h, scale = 1.0 + ts * 0.4, rotDeg = ts * 90.0, snap = snap), spin.outgoing.affine, "spin A")
        }
        // Whip: a side-by-side push by whole pixels.
        val whip = frames(ClipTransitionType.WHIP_LEFT, 0.4f)
        val shift = (TransitionMath.whipPosition(0.4f) * 360).roundToInt().toDouble()
        assertSameAffine(Affine2D.translate(-shift, 0.0), whip.outgoing.affine, "whip A")
        assertSameAffine(Affine2D.translate(360.0 - shift, 0.0), whip.incoming.affine, "whip B")
        val whipR = frames(ClipTransitionType.WHIP_RIGHT, 0.4f)
        assertSameAffine(Affine2D.translate(shift, 0.0), whipR.outgoing.affine, "whip right A")
        assertSameAffine(Affine2D.translate(shift - 360.0, 0.0), whipR.incoming.affine, "whip right B")
        // At full speed the whip blur runs on a copy shrunk 4x (314 px = 79 cells, the last one partial): the picture
        // comes back stretched by 314 / 316 (the 560 px preview of a 9:16 project).
        val fast = frames(ClipTransitionType.WHIP_LEFT, 0.45f, 314, 560)
        val fastShift = (TransitionMath.whipPosition(0.45f) * 314).roundToInt().toDouble()
        assertEquals(4, (TransitionMath.whipBlurRadiusPx(0.45f, 314) / 5f).toInt())
        assertSameAffine(Affine2D.translate(-fastShift, 0.0).then(Affine2D.scale(314.0 / 316.0, 1.0)), fast.outgoing.affine, "fast whip A")
        near(1.0, TransitionFrameMath.resampleStretch(360, 3), 1e-12, "exact cells")
        near(559.0 / 560.0, TransitionFrameMath.resampleStretch(559, 4), 1e-12, "partial last cell")
        // Shake: the base frame in its shake pose.
        val pose = TransitionMath.shake(0.3f)
        val shake = Affine2D.translate(-180.0, -320.0)
            .then(Affine2D.scale(pose.scale.toDouble(), pose.scale.toDouble()))
            .then(Affine2D.rotate(pose.rotationDeg * PI / 180.0))
            .then(Affine2D.translate(360 * (0.5 + pose.offsetX), 640 * (0.5 + pose.offsetY)))
        assertSameAffine(shake, frames(ClipTransitionType.SHAKE_CUT, 0.3f).outgoing.affine, "shake A")
        // Cross zoom: the layer zoom times the zoom-blur smear (copies 1 .. 1 + spread * blur, equal weights).
        val cz = frames(ClipTransitionType.CROSS_ZOOM, 0.3f)
        val la = TransitionMath.crossZoomLayer(0.3f, incoming = false)
        val blurWeight = (la.blur / 0.3f).coerceIn(0f, 1f)
        val s = la.scale * (1.0 + blurWeight * TransitionMath.ZOOM_BLUR_SPREAD * la.blur * 0.5)
        val czA = Affine2D.translate(-180.0, -320.0).then(Affine2D.scale(s, s)).then(Affine2D.translate(180.0, 320.0))
        assertSameAffine(czA, cz.outgoing.affine, "cross zoom A")
        // Pixel kernels and masked reveals do not move the frames.
        for (type in listOf(ClipTransitionType.LUMA_DISSOLVE, ClipTransitionType.WIPE_DIAGONAL, ClipTransitionType.CLOCK_WIPE, ClipTransitionType.HEART_IRIS)) {
            assertSameAffine(Affine2D.IDENTITY, frames(type, 0.4f).outgoing.affine, "$type A")
            assertSameAffine(Affine2D.IDENTITY, frames(type, 0.4f).incoming.affine, "$type B")
        }
    }

    @Test
    fun drawnFramesFollowTheRenderer() {
        fun drawn(type: ClipTransitionType, p: Float): Pair<Boolean, Boolean> = frames(type, p).let { it.outgoing.drawn to it.incoming.drawn }
        for (type in listOf(
            ClipTransitionType.NONE, ClipTransitionType.FADE_BLACK, ClipTransitionType.FADE_WHITE, ClipTransitionType.FLASH,
            ClipTransitionType.ZOOM_IN, ClipTransitionType.ZOOM_OUT, ClipTransitionType.SPIN, ClipTransitionType.SHAKE_CUT,
            ClipTransitionType.FLIP_3D
        )) {
            assertEquals(true to false, drawn(type, 0.3f), "$type before the cut")
            assertEquals(false to true, drawn(type, 0.7f), "$type after the cut")
        }
        // A fading frame counts for its whole half, also where its alpha is 0 (FADE_BLACK at the cut).
        assertEquals(false to true, drawn(ClipTransitionType.FADE_BLACK, 0.5f))
        assertEquals(0f, frames(ClipTransitionType.FADE_BLACK, 0.5f).incoming.opacityAt(10.0, 10.0))
        for (type in listOf(
            ClipTransitionType.DISSOLVE, ClipTransitionType.SLIDE_LEFT, ClipTransitionType.PUSH_LEFT, ClipTransitionType.WIPE_LEFT,
            ClipTransitionType.WIPE_CIRCLE, ClipTransitionType.LUMA_DISSOLVE, ClipTransitionType.WHIP_LEFT, ClipTransitionType.WIPE_DIAGONAL,
            ClipTransitionType.CLOCK_WIPE, ClipTransitionType.BLINDS, ClipTransitionType.HEART_IRIS, ClipTransitionType.SPLIT_REVEAL,
            ClipTransitionType.LIGHT_LEAK, ClipTransitionType.BLUR_DISSOLVE
        )) {
            for (p in listOf(0.05f, 0.5f, 0.95f)) assertEquals(true to true, drawn(type, p), "$type at $p")
        }
        // Swaps hidden inside a burn, a mosaic or the zoom blur: both only around the cut.
        for (type in listOf(ClipTransitionType.FILM_BURN, ClipTransitionType.PIXELATE, ClipTransitionType.CROSS_ZOOM)) {
            assertEquals(true to false, drawn(type, 0.2f), "$type early")
            assertEquals(true to true, drawn(type, 0.5f), "$type at the cut")
            assertEquals(false to true, drawn(type, 0.8f), "$type late")
        }
        // Glitch: the other clip shows in some bands while the glitch runs.
        assertEquals(true to true, drawn(ClipTransitionType.GLITCH_RGB, 0.3f))
        assertEquals(true to false, drawn(ClipTransitionType.GLITCH_RGB, 0.01f))
    }

    @Test
    fun unmapInvertsMapWhereTheFrameIsShown() {
        val types = ClipTransitionType.values().filter { it != ClipTransitionType.GLITCH_RGB }
        var total = 0
        for (type in types) for (p in listOf(0.1f, 0.35f, 0.5f, 0.65f, 0.9f)) for (snap in listOf(true, false)) {
            val f = frames(type, p, 361, 640, snap)
            for (frame in listOf(f.outgoing, f.incoming)) {
                var checked = 0
                for (gy in 0..16) for (gx in 0..9) {
                    val x = gx * 40.0 + 0.37
                    val y = gy * 40.0 + 0.61
                    val fp = frame.unmap(x, y) ?: continue
                    val back = frame.map(fp.first, fp.second)
                    near(x, back.first, 1e-6, "$type p=$p snap=$snap incoming=${frame.incoming} x")
                    near(y, back.second, 1e-6, "$type p=$p snap=$snap incoming=${frame.incoming} y")
                    checked++
                }
                if (!frame.drawn) assertEquals(0, checked, "$type p=$p: an undrawn frame shows nowhere")
                total += checked
            }
        }
        assertTrue(total > 20_000, "points checked: $total")
    }

    @Test
    fun sharesSplitEachPixelBetweenTheClips() {
        for (type in ClipTransitionType.values()) for (p in listOf(0.2f, 0.5f, 0.8f)) {
            val f = frames(type, p)
            for ((x, y) in listOf(5.0 to 5.0, 180.0 to 320.0, 300.0 to 600.0, 90.0 to 500.0)) {
                val a = f.shareAt(x, y, incoming = false)
                val b = f.shareAt(x, y, incoming = true)
                assertTrue(a >= 0f && b >= 0f && a + b <= 1.0001f, "$type p=$p ($x, $y): $a + $b")
            }
        }
        // Wipe left: the incoming clip left of the edge, the outgoing one right of it.
        val wipe = frames(ClipTransitionType.WIPE_LEFT, 0.5f)
        assertEquals(1f, wipe.shareAt(170.0, 300.0, incoming = true))
        assertEquals(1f, wipe.shareAt(190.0, 300.0, incoming = false))
        // Clock wipe at half way: the right half has been swept.
        val clock = frames(ClipTransitionType.CLOCK_WIPE, 0.5f)
        assertEquals(1f, clock.shareAt(300.0, 320.0, incoming = true))
        assertEquals(1f, clock.shareAt(60.0, 320.0, incoming = false))
        // Dissolve: the eased mix.
        val e = MotionMath.easeInOutCubic(0.3f)
        val dissolve = frames(ClipTransitionType.DISSOLVE, 0.3f)
        near(e.toDouble(), dissolve.shareAt(100.0, 100.0, incoming = true).toDouble(), 1e-6, "dissolve B")
        near(1.0 - e, dissolve.shareAt(100.0, 100.0, incoming = false).toDouble(), 1e-6, "dissolve A")
        // Fade to black at its darkest: neither clip.
        val fade = frames(ClipTransitionType.FADE_BLACK, 0.5f)
        assertEquals(0f, fade.shareAt(100.0, 100.0, incoming = false) + fade.shareAt(100.0, 100.0, incoming = true))
        // Diagonal wipe: swept corner first.
        val diag = frames(ClipTransitionType.WIPE_DIAGONAL, 0.5f)
        assertEquals(1f, diag.shareAt(2.0, 2.0, incoming = true))
        assertEquals(1f, diag.shareAt(358.0, 638.0, incoming = false))
    }

    @Test
    fun blindsSplitAndFlipSliceTheFrames() {
        val w = 360
        val h = 640
        // Blinds: slat i of the outgoing clip squeezed around its middle; the incoming clip behind.
        val p = 0.5f
        val f = frames(ClipTransitionType.BLINDS, p, w, h)
        val n = TransitionMath.blindsSlatCount(w, h)
        val i = 2
        val t = TransitionMath.blindsSlatProgress(i, n, p)
        val y0 = i * h / n
        val y1 = (i + 1) * h / n
        val mid = (y0 + y1) * 0.5f
        val vis = (y1 - y0) * (1f - t)
        val dy1 = (mid - vis * 0.5f).roundToInt()
        val dy2 = (mid + vis * 0.5f).roundToInt()
        assertTrue(dy2 > dy1)
        val top = f.outgoing.map(100.0, y0.toDouble())
        near(dy1.toDouble(), top.second, 1e-9, "slat top")
        near(100.0, top.first, 1e-9, "slat x")
        val bottom = f.outgoing.map(100.0, y1 - 1e-9)
        near(dy2.toDouble(), bottom.second, 1e-6, "slat bottom")
        assertTrue(dy1 > y0)
        assertNull(f.outgoing.unmap(100.0, dy1 - 0.5), "the gap the turning slat leaves")
        assertEquals(1f, f.shareAt(100.0, (dy1 + dy2) * 0.5, incoming = false))
        assertNull(frames(ClipTransitionType.BLINDS, 0.999f, w, h).outgoing.unmap(100.0, 100.0), "all slats turned away")

        // Split: the halves slide apart by the eased offset; the incoming clip settles from a slight zoom.
        val sp = frames(ClipTransitionType.SPLIT_REVEAL, 0.4f, w, h)
        val off = (TransitionMath.splitOffset(0.4f) * (w / 2)).roundToInt()
        near(50.0 - off, sp.outgoing.map(50.0, 10.0).first, 1e-9, "left half")
        near(300.0 + off, sp.outgoing.map(300.0, 10.0).first, 1e-9, "right half")
        assertNull(sp.outgoing.unmap(180.0, 300.0), "the gap between the halves")
        assertEquals(1f, sp.shareAt(180.0, 300.0, incoming = true))
        assertTrue(sp.outgoing.onTop)

        // Flip: each strip copies its source columns into the projected card, the slanted edges cut off.
        val fl = frames(ClipTransitionType.FLIP_3D, 0.3f, w, h)
        val layout = TransitionMath.FlipLayout(TransitionMath.flipStripCount(w))
        TransitionMath.layoutFlip(0.3f, w, h, layout)
        val nStrips = layout.stripCount
        val k = nStrips / 3
        val sx1 = (k * w / nStrips.toFloat()).roundToInt()
        val x1 = layout.edgeX[k].roundToInt()
        val half = maxOf(layout.halfHeight[k], layout.halfHeight[k + 1])
        val cy = h * 0.5f
        val yTop = kotlin.math.floor(cy - half).toDouble()
        val m = fl.outgoing.map(sx1.toDouble(), 0.0)
        near(x1.toDouble(), m.first, 1e-9, "strip left edge")
        near(yTop, m.second, 1e-9, "strip top")
        assertNull(fl.outgoing.affine)
        assertTrue(fl.outgoing.localScale(180.0, 320.0) < 1.0, "the turning card looks smaller")
        assertNull(fl.outgoing.unmap(2.0, 320.0), "outside the card")
    }

    @Test
    fun glitchBandsShiftTheClips() {
        val w = 360
        val h = 640
        val p = 0.3f
        val f = frames(ClipTransitionType.GLITCH_RGB, p, w, h, snap = true)
        val amp = kotlin.math.sin(p * PI).toFloat()
        val shiftPx = (w * 0.035f * amp).roundToInt()
        val bandH = h / 5
        for (s in 0 until 5) {
            val dir = if (s % 2 == 0) 1 else -1
            val sx = (dir * shiftPx * ((s % 3) + 1) / 2).toDouble()
            val showsOther = (s + (p * 10).toInt()) % 2 == 0
            val y = s * bandH + bandH * 0.5
            val x = 180.0
            if (showsOther) {
                val fp = f.incoming.unmap(x, y)
                assertNotNull(fp, "band $s shows B")
                near(x - sx, fp.first, 1e-9, "band $s B x")
                near(0.85, f.shareAt(x, y, incoming = true).toDouble(), 1e-6, "band $s B share")
                near(0.15, f.shareAt(x, y, incoming = false).toDouble(), 1e-6, "band $s A below")
                near(x, f.outgoing.unmap(x, y)!!.first, 1e-9, "A stays in place under the band")
            } else {
                assertNull(f.incoming.unmap(x, y), "band $s does not show B")
                near(x - sx, f.outgoing.unmap(x, y)!!.first, 1e-9, "band $s shifts A")
                assertEquals(1f, f.shareAt(x, y, incoming = false))
            }
        }
        assertFalse(frames(ClipTransitionType.GLITCH_RGB, 0.02f).incoming.drawn)
    }

    @Test
    fun placementThenFrameIsTheClipOnTheFinalCanvas() {
        val pose = ClipTransformData(baseScale = 1.2f, baseRotationDeg = 8f).evaluateAt(0L)
        val placement = ClipPlacementMath.mainClip(1080, 1920, 360, 640, pose, null, MainClipFitMode.FILL, 0f, true)
        val frame = frames(ClipTransitionType.SPIN, 0.3f).outgoing
        val moved = placement.then(frame.affine!!)
        for ((u, v) in listOf(0.2 to 0.3, 0.5 to 0.5, 0.8 to 0.9)) {
            val p = placement.canvasPxOfSourceUv(u, v)
            val expected = frame.map(p.first, p.second)
            val got = moved.canvasPxOfSourceUv(u, v)
            near(expected.first, got.first, 1e-9, "x of ($u, $v)")
            near(expected.second, got.second, 1e-9, "y of ($u, $v)")
            val back = moved.canvasPxToSourceUv(got.first, got.second)
            assertNotNull(back)
            near(u, back.first, 1e-9, "u back")
            near(v, back.second, 1e-9, "v back")
        }
        near(placement.canvasPxPerSourcePx() * frame.localScale(0.0, 0.0), moved.canvasPxPerSourcePx(), 1e-9, "zoom")
    }

    @Test
    fun localScaleIsTheAreaZoom() {
        val z = frames(ClipTransitionType.ZOOM_IN, 0.2f)
        near(1.0 + 0.4 * 0.55, z.outgoing.localScale(10.0, 10.0), 1e-6, "zoom in")
        val fl = frames(ClipTransitionType.FLIP_3D, 0.0f)
        near(1.0, fl.outgoing.localScale(180.0, 320.0), 0.02, "flat card")
        val b = frames(ClipTransitionType.BLINDS, 0.5f)
        val n = TransitionMath.blindsSlatCount(360, 640)
        val i = n - 1
        val t = TransitionMath.blindsSlatProgress(i, n, 0.5f)
        val y0 = i * 640 / n
        val y1 = (i + 1) * 640 / n
        val mid = (y0 + y1) * 0.5f
        val vis = (y1 - y0) * (1f - t)
        val dy1 = (mid - vis * 0.5f).roundToInt()
        val dy2 = (mid + vis * 0.5f).roundToInt()
        near(sqrt((dy2 - dy1).toDouble() / (y1 - y0)), b.outgoing.localScale(10.0, y0 + 2.0), 1e-9, "slat squeeze")
    }
}
